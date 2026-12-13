package eclipsectlmcp.mcp.services;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;

import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunchManager;
import org.eclipse.debug.core.Launch;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import eclipsectlmcp.mcp.services.LaunchLogService.TerminationResult;

/** Launch logs driven by real {@link Launch} events, with processes that need no JVM. */
@Timeout(60)
public class LaunchLogRegistryTest {

    private final LaunchLogRegistry registry = LaunchLogRegistry.getInstance();
    private final ILaunchManager manager = DebugPlugin.getDefault().getLaunchManager();
    private final List<Launch> launches = new ArrayList<>();
    private Path directory;

    @BeforeEach void createDirectory() throws Exception {
        directory = Files.createTempDirectory("launch-logs-");
    }

    @AfterEach void cleanup() throws Exception {
        registry.setNoProcessGraceMillis(LaunchLogRegistry.NO_PROCESS_GRACE_MILLIS);
        for (Launch launch : launches) {
            if (manager.isRegistered(launch)) {
                manager.removeLaunch(launch);
            }
        }
        try (var paths = Files.walk(directory)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(path);
            }
        }
    }

    @Test void logsBufferedAndLiveOutputOfEveryProcessThenClosesOnTermination() throws Exception {
        Launch launch = launch();
        FakeProcess first = FakeProcess.addTo(launch);
        first.out.append("early\n");
        Path file = start(launch, "Multi");
        first.out.append("live\n");
        first.err.append("oops\n");
        FakeProcess second = FakeProcess.addTo(launch); // added while running: attached through launchesChanged
        second.out.append("second\n");
        first.exit(0);
        assertTrue(registry.isLogging(launch), "One process is still running");
        second.exit(3);

        TerminationResult result = registry.result(launch).get(10, TimeUnit.SECONDS);
        assertEquals(0, result.getExitCode());
        assertEquals("0 (2 processes: 0, 3)", result.getExitCodeText());
        assertFalse(registry.isLogging(launch));
        assertEquals(0, first.out.logListenerCount() + first.err.logListenerCount() + second.out.logListenerCount()
                + second.err.logListenerCount(), "Every stream listener is removed");
        first.out.append("after the end\n");

        String log = read(file);
        assertTrue(log.startsWith("=== Launch: Multi | Mode: run | ID: " + LaunchHistory.id(launch)), log);
        assertTrue(log.contains("early\nlive\n[STDERR] oops\nsecond\n"), log);
        assertTrue(log.contains("=== Terminated | Exit code: 0 (2 processes: 0, 3) | Duration: "), log);
        assertFalse(log.contains("after the end"), log);
        assertEquals(file.toString(), launch.getAttribute(LaunchHistory.LOG_PATH));
    }

    @Test void aLaunchEndedBeforeLoggingStartsIsLoggedAndClosedWithItsRealDuration() throws Exception {
        Launch launch = launch();
        FakeProcess process = FakeProcess.addTo(launch);
        process.out.append("fast output\n");
        process.endSilently(5);
        launch.setAttribute(DebugPlugin.ATTR_LAUNCH_TIMESTAMP, "1000");
        launch.setAttribute(DebugPlugin.ATTR_TERMINATE_TIMESTAMP, "2500");

        Path file = start(launch, "Fast");

        assertFalse(registry.isLogging(launch), "Closed at once");
        TerminationResult result = new LaunchLogService().waitForTermination(launch, 1_000);
        assertEquals(5, result.getExitCode());
        assertEquals("1.5s", result.getDurationFormatted(), "Not zero although the log already ended");
        String log = read(file);
        assertTrue(log.contains("fast output\n"), log);
        assertTrue(log.contains("=== Terminated | Exit code: 5 | Duration: 1.5s ==="), log);
        assertEquals(file, Path.of(new LaunchLogService().startLogging(launch, "Fast", "run")),
                "Logging an ended launch again returns its log");
    }

    @Test void successiveLaunchesGetTheirOwnClosedLogsWithoutWatcherThreads() throws Exception {
        Set<Path> files = new HashSet<>();
        for (int i = 0; i < 8; i++) {
            Launch launch = launch();
            FakeProcess process = FakeProcess.addTo(launch);
            Path file = start(launch, "Repeat");
            process.out.append("run " + i + "\n");
            process.exit(i);
            assertEquals(i, registry.result(launch).get(10, TimeUnit.SECONDS).getExitCode());
            assertTrue(read(file).contains("run " + i + "\n\n=== Terminated | Exit code: " + i), read(file));
            files.add(file);
        }
        assertEquals(8, files.size());
        long watchers = Thread.getAllStackTraces().keySet().stream()
                .filter(thread -> thread.getName().startsWith("LaunchLog-Watcher")).count();
        assertEquals(0, watchers, "No thread per launch");
    }

    @Test void aLaunchWithoutProcessEndsAfterTheGracePeriod() throws Exception {
        registry.setNoProcessGraceMillis(200);
        Launch launch = launch();
        Path file = start(launch, "Empty");

        TerminationResult result = new LaunchLogService().waitForTermination(launch, 10_000);

        assertNotNull(result);
        assertEquals("unavailable (no process)", result.getExitCodeText());
        assertFalse(registry.isLogging(launch));
        assertTrue(read(file).contains("=== Ended without a process | Exit code: unavailable (no process)"),
                read(file));
    }

    @Test void aTimedOutWaitLeavesTheLogOpenUntilTheLaunchTerminates() throws Exception {
        Launch launch = launch();
        FakeProcess process = FakeProcess.addTo(launch);
        Path file = start(launch, "Slow");

        assertNull(new LaunchLogService().waitForTermination(launch, 200));
        assertTrue(registry.isLogging(launch));
        process.out.append("still logged\n");
        process.exit(0);

        assertNotNull(new LaunchLogService().waitForTermination(launch, 10_000));
        String log = read(file);
        assertTrue(log.contains("still logged\n"), log);
        assertTrue(log.contains("=== Terminated | Exit code: 0"), log);
    }

    @Test void anInterruptedWaitKeepsTheInterruptAndTheLogIsStillClosed() throws Exception {
        Launch launch = launch();
        FakeProcess process = FakeProcess.addTo(launch);
        Path file = start(launch, "Interrupted");

        Thread.currentThread().interrupt();
        assertNull(new LaunchLogService().waitForTermination(launch, 10_000));
        assertTrue(Thread.interrupted(), "The interrupt is restored");

        process.exit(1);
        assertEquals(1, registry.result(launch).get(10, TimeUnit.SECONDS).getExitCode());
        assertTrue(read(file).contains("=== Terminated | Exit code: 1"), read(file));
    }

    @Test void aCapturedLaunchIsLoggedFromItsFirstOutputEvenWithoutBuffer() throws Exception {
        Launch[] created = new Launch[1];
        Launch launch = registry.capture("Captured", "debug", directory, () -> {
            created[0] = new Launch(null, ILaunchManager.DEBUG_MODE, null);
            launches.add(created[0]);
            manager.addLaunch(created[0]);
            // The console reads and disables the buffer: only a listener attached on addProcess sees this.
            FakeProcess process = new FakeProcess(created[0], false);
            created[0].addProcess(process);
            process.out.append("first line\n");
            return created[0];
        });
        assertTrue(registry.isLogging(launch));
        Path file = registry.start(launch, "Captured", "debug", directory);
        assertEquals(Path.of(launch.getAttribute(LaunchHistory.LOG_PATH)), file);

        ((FakeProcess) launch.getProcesses()[0]).exit(0);
        registry.result(launch).get(10, TimeUnit.SECONDS);
        String log = read(file);
        assertTrue(log.startsWith("=== Launch: Captured | Mode: debug | ID: "), log);
        assertTrue(log.contains("first line\n"), log);
        try (var files = Files.list(directory)) {
            assertEquals(1, files.count(), "One log per launch");
        }
    }

    @Test void aRemovedLaunchClosesItsLog() throws Exception {
        Launch launch = launch();
        FakeProcess.addTo(launch);
        Path file = start(launch, "Removed");

        manager.removeLaunch(launch);

        assertFalse(registry.isLogging(launch));
        assertTrue(read(file).contains("=== Launch removed before it terminated"), read(file));
    }

    @Test void shutdownClosesOpenLogsAndTheRegistryCanBeUsedAgain() throws Exception {
        Launch launch = launch();
        FakeProcess process = FakeProcess.addTo(launch);
        Path file = start(launch, "Stopped");
        var result = registry.result(launch);
        assertEquals(1, process.out.logListenerCount());

        registry.shutdown();

        assertTrue(read(file).contains("=== Logging stopped: EclipseCtl MCP plug-in stopped"), read(file));
        assertThrows(CancellationException.class, result::join);
        assertEquals(0, process.out.logListenerCount());
        assertNull(new LaunchLogService().waitForTermination(launch, 100));

        Launch next = launch();
        FakeProcess nextProcess = FakeProcess.addTo(next);
        Path nextFile = start(next, "Restarted");
        nextProcess.exit(0);
        registry.result(next).get(10, TimeUnit.SECONDS);
        assertTrue(read(nextFile).contains("=== Terminated | Exit code: 0"), read(nextFile));
    }

    /** A registered launch: Eclipse only reports the changes and termination of registered launches. */
    private Launch launch() {
        Launch launch = new Launch(null, ILaunchManager.RUN_MODE, null);
        launches.add(launch);
        manager.addLaunch(launch);
        return launch;
    }

    private Path start(Launch launch, String name) throws Exception {
        return registry.start(launch, name, launch.getLaunchMode(), directory);
    }

    private static String read(Path file) throws Exception {
        return Files.readString(file, Charset.defaultCharset()).replace("\r\n", "\n");
    }
}

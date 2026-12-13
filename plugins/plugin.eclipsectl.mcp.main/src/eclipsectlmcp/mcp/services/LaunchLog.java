package eclipsectlmcp.mcp.services;

import java.io.FileWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.IStreamListener;
import org.eclipse.debug.core.model.IProcess;
import org.eclipse.debug.core.model.IStreamMonitor;
import org.eclipse.debug.core.model.IStreamsProxy;

import eclipsectlmcp.mcp.services.LaunchLogService.TerminationResult;

/**
 * The log file of one launch: stdout and stderr of each of its processes, from the buffered output to the
 * footer written when the launch ends. Driven by launch events ({@link LaunchLogRegistry}): no thread of
 * its own. {@link #finish} removes every stream listener and closes the file exactly once.
 */
final class LaunchLog {

    /** Why logging ended. */
    enum End {
        TERMINATED, NO_PROCESS, REMOVED, STOPPED
    }

    private static final String STDERR_PREFIX = "[STDERR] ";

    private final ILaunch launch;
    private final Path file;
    private final Instant start;

    private final Object writeLock = new Object();
    private final PrintWriter writer; // guarded by writeLock
    private boolean closed; // guarded by writeLock

    private final Set<IProcess> processes = new HashSet<>(); // guarded by this
    private final Map<IStreamMonitor, IStreamListener> listeners = new LinkedHashMap<>(); // guarded by this
    private boolean finished; // guarded by this

    private final CompletableFuture<TerminationResult> done = new CompletableFuture<>();

    private LaunchLog(ILaunch launch, Path file, Instant start, PrintWriter writer) {
        this.launch = launch;
        this.file = file;
        this.start = start;
        this.writer = writer;
    }

    /** Creates the log file of {@code launch} and writes its header. */
    static LaunchLog open(ILaunch launch, Path directory, String configName, String mode) throws IOException {
        Instant start = Instant.now();
        Path file = LaunchLogService.createLogFile(directory, configName, start);
        PrintWriter writer = new PrintWriter(new FileWriter(file.toFile(), true));
        LaunchLog log = new LaunchLog(launch, file, start, writer);
        launch.setAttribute(LaunchHistory.LOG_PATH, file.toString());
        log.write("=== Launch: " + configName + " | Mode: " + mode + " | ID: " + LaunchHistory.id(launch)
                + " | Started: " + start + " ===" + System.lineSeparator() + System.lineSeparator());
        return log;
    }

    ILaunch launch() {
        return launch;
    }

    Path file() {
        return file;
    }

    /** Completed with the result when the launch ends, cancelled when logging is stopped. */
    CompletableFuture<TerminationResult> done() {
        return done;
    }

    synchronized boolean isFinished() {
        return finished;
    }

    /** Starts copying the output of the processes not followed yet; processes may be added at any time. */
    void attachProcesses() {
        for (IProcess process : launch.getProcesses()) {
            synchronized (this) {
                if (finished || !processes.add(process)) {
                    continue;
                }
            }
            IStreamsProxy proxy = process.getStreamsProxy();
            if (proxy != null) {
                follow(proxy.getOutputStreamMonitor(), "");
                follow(proxy.getErrorStreamMonitor(), STDERR_PREFIX);
            }
        }
    }

    private void follow(IStreamMonitor monitor, String prefix) {
        if (monitor == null) {
            return;
        }
        IStreamListener listener = (text, source) -> write(prefix, text);
        // The Eclipse stream monitor appends to its buffer and notifies its listeners while holding its own
        // lock: holding it here makes the buffered contents and the listener contiguous, so no output is lost
        // or written twice. Lock order is always monitor, then writeLock.
        synchronized (monitor) {
            write(prefix, monitor.getContents());
            monitor.addListener(listener);
        }
        boolean late;
        synchronized (this) {
            late = finished;
            if (!late) {
                listeners.put(monitor, listener);
            }
        }
        if (late) {
            monitor.removeListener(listener);
        }
    }

    private void write(String prefix, String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        write(prefix + text);
    }

    private void write(String text) {
        synchronized (writeLock) {
            if (!closed) {
                writer.print(text);
                writer.flush();
            }
        }
    }

    /**
     * Ends logging once: removes the stream listeners, writes the footer, closes the file and completes
     * {@link #done()}. Later calls do nothing.
     */
    void finish(End end) {
        List<Map.Entry<IStreamMonitor, IStreamListener>> registered;
        synchronized (this) {
            if (finished) {
                return;
            }
            finished = true;
            registered = new ArrayList<>(listeners.entrySet());
            listeners.clear();
        }
        // Outside our locks: a monitor notifies its listeners while holding its own lock.
        for (Map.Entry<IStreamMonitor, IStreamListener> entry : registered) {
            entry.getKey().removeListener(entry.getValue());
        }
        TerminationResult result = TerminationResult.of(launch, start, Instant.now());
        synchronized (writeLock) {
            if (!closed) {
                writer.println();
                writer.println(footer(end, result));
                writer.close();
                closed = true;
            }
        }
        if (end == End.STOPPED) {
            done.cancel(false);
        } else {
            done.complete(result);
        }
    }

    private static String footer(End end, TerminationResult result) {
        String duration = " | Duration: " + result.getDurationFormatted() + " ===";
        return switch (end) {
            case TERMINATED -> "=== Terminated | Exit code: " + result.getExitCodeText() + duration;
            case NO_PROCESS -> "=== Ended without a process | Exit code: " + result.getExitCodeText() + duration;
            case REMOVED -> "=== Launch removed before it terminated | Exit code: " + result.getExitCodeText()
                    + duration;
            case STOPPED -> "=== Logging stopped: EclipseCtl MCP plug-in stopped" + duration;
        };
    }
}

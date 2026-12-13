package eclipsectlmcp.mcp.services;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import org.eclipse.core.runtime.ILog;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchManager;
import org.eclipse.debug.core.ILaunchesListener2;

import eclipsectlmcp.mcp.services.LaunchLogService.TerminationResult;

/**
 * The launch logs of the plug-in, shared by every {@link LaunchLogService}. One launch listener follows the
 * processes added to a launch and ends its log when the launch terminates or is removed; a single
 * scheduler thread ends the log of a launch that never started a process. {@link #shutdown()} closes every
 * log when the plug-in stops.
 */
public final class LaunchLogRegistry implements ILaunchesListener2 {

    /** Time a returned launch may take to add its first process or debug target. */
    static final long NO_PROCESS_GRACE_MILLIS = 5_000;

    private static final LaunchLogRegistry INSTANCE = new LaunchLogRegistry();

    private final Map<ILaunch, LaunchLog> active = new ConcurrentHashMap<>();
    /** Ended logs, so a late wait still gets the real exit code and duration. Values never hold the launch. */
    private final Map<ILaunch, Ended> ended =
            Collections.synchronizedMap(new WeakHashMap<>());
    private final ThreadLocal<Capture> capture = new ThreadLocal<>();

    private ILaunchManager manager; // guarded by this
    private ScheduledThreadPoolExecutor scheduler; // guarded by this
    private long noProcessGraceMillis = NO_PROCESS_GRACE_MILLIS;

    private LaunchLogRegistry() {
    }

    public static LaunchLogRegistry getInstance() {
        return INSTANCE;
    }

    private record Ended(Path file, CompletableFuture<TerminationResult> done) {
    }

    /** The launch to log, configured before it exists. */
    private static final class Capture {
        final String configName;
        final String mode;
        final Path directory;
        boolean bound;

        Capture(String configName, String mode, Path directory) {
            this.configName = configName;
            this.mode = mode;
            this.directory = directory;
        }
    }

    /**
     * Runs {@code launcher} on the current thread and starts logging the first launch it adds, from its
     * creation: the Eclipse launch manager notifies listeners on the launching thread, so the stream
     * listeners are attached as each process is added, before the console takes over the buffered output.
     */
    <T> T capture(String configName, String mode, Path directory, Callable<T> launcher) throws Exception {
        listen();
        Capture previous = capture.get();
        capture.set(new Capture(configName, mode, directory));
        try {
            return launcher.call();
        } finally {
            if (previous == null) {
                capture.remove();
            } else {
                capture.set(previous);
            }
        }
    }

    /**
     * Logs a launch that {@code launch()} returned, unless it is already logged, and returns its log file.
     * Ends the log at once if the launch already terminated, or after a grace period if it has no process
     * or debug target.
     */
    Path start(ILaunch launch, String configName, String mode, Path directory) throws IOException {
        Path file;
        synchronized (this) {
            Ended previous = ended.get(launch);
            if (previous != null) {
                return previous.file();
            }
            file = open(launch, configName, mode, directory).file();
        }
        if (launch.isTerminated()) {
            end(launch, LaunchLog.End.TERMINATED);
        } else if (!launch.hasChildren()) {
            schedule(() -> {
                if (!launch.hasChildren()) {
                    end(launch, LaunchLog.End.NO_PROCESS);
                } else if (launch.isTerminated()) {
                    end(launch, LaunchLog.End.TERMINATED);
                }
            }, noProcessGraceMillis);
        }
        return file;
    }

    private synchronized LaunchLog open(ILaunch launch, String configName, String mode, Path directory)
            throws IOException {
        listen();
        LaunchLog log = active.get(launch);
        if (log != null) {
            return log;
        }
        log = LaunchLog.open(launch, directory, configName, mode);
        active.put(launch, log);
        // Registered before reading the processes: a process added meanwhile is attached by launchesChanged.
        log.attachProcesses();
        return log;
    }

    /** The result of the launch log, or {@code null} if the launch is not logged. */
    synchronized CompletableFuture<TerminationResult> result(ILaunch launch) {
        LaunchLog log = active.get(launch);
        if (log != null) {
            return log.done();
        }
        Ended previous = ended.get(launch);
        return previous == null ? null : previous.done();
    }

    boolean isLogging(ILaunch launch) {
        return active.containsKey(launch);
    }

    long noProcessGraceMillis() {
        return noProcessGraceMillis;
    }

    /** For tests: a shorter grace period for launches without process. */
    void setNoProcessGraceMillis(long millis) {
        noProcessGraceMillis = millis;
    }

    /** Called on plug-in stop: stops listening and closes every open log with a footer. */
    public void shutdown() {
        synchronized (this) {
            if (manager != null) {
                manager.removeLaunchListener(this);
                manager = null;
            }
            if (scheduler != null) {
                scheduler.shutdownNow();
                scheduler = null;
            }
        }
        for (ILaunch launch : List.copyOf(active.keySet())) {
            end(launch, LaunchLog.End.STOPPED);
        }
    }

    private void end(ILaunch launch, LaunchLog.End end) {
        LaunchLog log;
        synchronized (this) {
            log = active.remove(launch);
            if (log != null) {
                ended.put(launch, new Ended(log.file(), log.done()));
            }
        }
        if (log != null) {
            log.finish(end);
        }
    }

    private synchronized void listen() {
        if (manager == null) {
            manager = DebugPlugin.getDefault().getLaunchManager();
            manager.addLaunchListener(this);
        }
    }

    private synchronized void schedule(Runnable task, long delayMillis) {
        if (scheduler == null) {
            scheduler = new ScheduledThreadPoolExecutor(1, runnable -> {
                Thread thread = new Thread(runnable, "eclipsectl-launch-log");
                thread.setDaemon(true);
                return thread;
            });
            scheduler.setRemoveOnCancelPolicy(true);
            scheduler.setKeepAliveTime(30, TimeUnit.SECONDS);
            scheduler.allowCoreThreadTimeOut(true);
        }
        scheduler.schedule(task, delayMillis, TimeUnit.MILLISECONDS);
    }

    @Override
    public void launchesAdded(ILaunch[] launches) {
        Capture pending = capture.get();
        if (pending == null || pending.bound || launches.length == 0) {
            return;
        }
        pending.bound = true;
        try {
            open(launches[0], pending.configName, pending.mode, pending.directory);
        } catch (IOException | RuntimeException e) {
            ILog.of(LaunchLogRegistry.class).error("Unable to create the launch log in " + pending.directory, e);
        }
    }

    @Override
    public void launchesChanged(ILaunch[] launches) {
        for (ILaunch launch : launches) {
            LaunchLog log = active.get(launch);
            if (log != null) {
                log.attachProcesses();
            }
        }
    }

    @Override
    public void launchesTerminated(ILaunch[] launches) {
        for (ILaunch launch : launches) {
            end(launch, LaunchLog.End.TERMINATED);
        }
    }

    @Override
    public void launchesRemoved(ILaunch[] launches) {
        for (ILaunch launch : launches) {
            end(launch, launch.isTerminated() ? LaunchLog.End.TERMINATED : LaunchLog.End.REMOVED);
        }
    }
}

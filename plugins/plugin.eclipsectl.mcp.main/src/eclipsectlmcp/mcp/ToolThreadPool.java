package eclipsectlmcp.mcp;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Plugin-owned executor for MCP tool invocations.
 * <p>
 * Tools may block for minutes (tests, Maven and workspace builds, launches, debug waits), so they must not
 * run on the shared common ForkJoinPool. Threads are daemon threads named {@code eclipsectl-mcp-tool-N}.
 * At most {@link #MAX_THREADS} tools run at once: a tool that ignores the interruption sent on timeout keeps
 * its thread, so an unbounded pool would grow with every retried call. Further invocations wait in the queue
 * (their wait counts towards their time limit, and a queued invocation that is cancelled never starts). Idle
 * threads end after {@link #KEEP_ALIVE_SECONDS} seconds. The pool is created lazily and recreated after
 * {@link #shutdown()}, so an HTTP server rebuild keeps working.
 */
public final class ToolThreadPool
{
    public static final int MAX_THREADS = 64;
    static final long KEEP_ALIVE_SECONDS = 60;
    private static final AtomicInteger THREAD_COUNTER = new AtomicInteger();
    private static ThreadPoolExecutor executor;

    private ToolThreadPool() { }

    public static synchronized ExecutorService get()
    {
        if (executor == null || executor.isShutdown())
        {
            executor = new ThreadPoolExecutor(MAX_THREADS, MAX_THREADS, KEEP_ALIVE_SECONDS, TimeUnit.SECONDS,
                    new LinkedBlockingQueue<>(), threadFactory());
            executor.allowCoreThreadTimeOut(true);
        }
        return executor;
    }

    /** Interrupts running tool invocations and releases the pool; called when the plugin stops. */
    public static synchronized void shutdown()
    {
        if (executor != null)
            executor.shutdownNow();
        executor = null;
    }

    private static ThreadFactory threadFactory()
    {
        return runnable -> daemon(runnable, "eclipsectl-mcp-tool-" + THREAD_COUNTER.incrementAndGet());
    }

    /**
     * A daemon thread for work that outlives one HTTP request. It would otherwise inherit the context class loader of
     * the web application whose request created it, which fails to load anything once the HTTP server is restarted.
     */
    static Thread daemon(Runnable runnable, String name)
    {
        Thread thread = new Thread(runnable, name);
        thread.setDaemon(true);
        thread.setContextClassLoader(ToolThreadPool.class.getClassLoader());
        return thread;
    }
}

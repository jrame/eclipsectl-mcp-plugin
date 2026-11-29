package eclipsectlmcp.mcp;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Plugin-owned executor for MCP tool invocations.
 * <p>
 * Tools may block for minutes (tests, Maven and workspace builds, launches, debug waits), so they must not
 * run on the shared common ForkJoinPool. Threads are daemon threads named {@code eclipsectl-mcp-tool-N};
 * concurrency is naturally bounded by the HTTP request threads that wait for each result. The pool is
 * created lazily and recreated after {@link #shutdown()}, so an HTTP server rebuild keeps working.
 */
public final class ToolThreadPool
{
    private static final AtomicInteger THREAD_COUNTER = new AtomicInteger();
    private static ExecutorService executor;

    private ToolThreadPool() { }

    public static synchronized ExecutorService get()
    {
        if (executor == null || executor.isShutdown())
            executor = Executors.newCachedThreadPool(threadFactory());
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
        return runnable -> {
            Thread thread = new Thread(runnable, "eclipsectl-mcp-tool-" + THREAD_COUNTER.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }
}

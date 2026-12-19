package eclipsectlmcp.tests.mcp;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Method;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.e4.ui.di.UISynchronize;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import eclipsectlmcp.mcp.McpServerFactory;
import eclipsectlmcp.mcp.ToolExecution;
import eclipsectlmcp.mcp.ToolExecutor;
import eclipsectlmcp.mcp.ToolThreadPool;
import eclipsectlmcp.mcp.annotations.Tool;
import eclipsectlmcp.tools.UISynchronizeCallable;
import io.modelcontextprotocol.spec.McpSchema;

/** Cancellation of tool invocations once their MCP time limit elapses, and the bounded tool thread pool. */
@Timeout(30)
public class ToolCancellationTest
{
    public static class Tools
    {
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch monitorCancelled = new CountDownLatch(1);
        final AtomicInteger quickCalls = new AtomicInteger();

        /** Ignores interruption, like an Eclipse operation that only polls its progress monitor. */
        @Tool(name = "polling", description = "Runs until its progress monitor is cancelled")
        public String polling()
        {
            IProgressMonitor monitor = ToolExecution.monitor();
            started.countDown();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            while (!monitor.isCanceled() && System.nanoTime() < deadline)
            {
                try
                {
                    Thread.sleep(10);
                }
                catch (InterruptedException e)
                {
                    // Keep polling: only the monitor ends this operation.
                }
            }
            if (monitor.isCanceled())
                monitorCancelled.countDown();
            return "stopped";
        }

        @Tool(name = "quick", description = "Returns immediately")
        public String quick()
        {
            quickCalls.incrementAndGet();
            return "done";
        }
    }

    private static McpSchema.CallToolResult invoke(ToolExecutor executor, String name, Duration timeout) throws Exception
    {
        McpServerFactory factory = new McpServerFactory();
        Method extract = McpServerFactory.class.getDeclaredMethod("extractAnnotatedTools", Method[].class);
        extract.setAccessible(true);
        @SuppressWarnings("unchecked")
        var definitions = (List<McpSchema.Tool>) extract.invoke(factory, (Object) executor.getFunctions());
        McpSchema.Tool tool = definitions.stream().filter(t -> t.name().equals(name)).findFirst().orElseThrow();
        Method call = McpServerFactory.class.getDeclaredMethod("executeCallTool",
                ToolExecutor.class, McpSchema.Tool.class, Map.class, Duration.class);
        call.setAccessible(true);
        return (McpSchema.CallToolResult) call.invoke(factory, executor, tool, Map.of(), timeout);
    }

    /** A UI thread simulated by a single-thread executor. */
    private static UISynchronizeCallable sync(ExecutorService ui)
    {
        UISynchronizeCallable sync = new UISynchronizeCallable();
        sync.uiSync = new UISynchronize() {
            @Override public void syncExec(Runnable task) {
                try { ui.submit(task).get(); }
                catch (Exception e) { throw new RuntimeException(e); }
            }
            @Override public void asyncExec(Runnable task) { ui.submit(task); }
            @Override public boolean isUIThread(Thread thread) { return false; }
            @Override public void showBusyWhile(Runnable task) { syncExec(task); }
            @Override public boolean dispatchEvents() { return false; }
        };
        return sync;
    }

    @Test
    public void timeoutCancelsTheProgressMonitorOfTheInvocation() throws Exception
    {
        Tools tools = new Tools();
        var result = invoke(new ToolExecutor(tools), "polling", Duration.ofMillis(300));
        assertTrue(result.isError());
        assertTrue(tools.started.await(5, TimeUnit.SECONDS));
        assertTrue(tools.monitorCancelled.await(5, TimeUnit.SECONDS),
                "an operation polling its progress monitor must stop once the time limit elapses");
    }

    @Test
    public void monitorOutsideAnInvocationIsOnlyCancelledExplicitly() throws Exception
    {
        IProgressMonitor outside = ToolExecution.monitor();
        assertFalse(outside.isCanceled());
        outside.setCanceled(true);
        assertTrue(outside.isCanceled());
        assertFalse(ToolExecution.isCancelled());
        ToolExecution.checkCancelled();

        var cancellation = new ToolExecution.Cancellation();
        ToolExecution.capture(cancellation, () -> {
            IProgressMonitor inside = ToolExecution.monitor();
            assertFalse(inside.isCanceled());
            cancellation.cancel();
            assertTrue(inside.isCanceled());
            assertThrows(OperationCanceledException.class, ToolExecution::checkCancelled);
            return null;
        });
        assertFalse(ToolExecution.isCancelled(), "the cancellation must not leak out of its invocation");
    }

    @Test
    public void uiWorkOfACancelledInvocationNeverStarts() throws Exception
    {
        ExecutorService ui = Executors.newSingleThreadExecutor();
        try
        {
            UISynchronizeCallable sync = sync(ui);
            AtomicBoolean ran = new AtomicBoolean();
            var cancelled = new ToolExecution.Cancellation();
            cancelled.cancel();
            assertThrows(OperationCanceledException.class,
                    () -> ToolExecution.capture(cancelled, () -> sync.syncCall(() -> ran.getAndSet(true))));
            assertThrows(OperationCanceledException.class,
                    () -> ToolExecution.capture(cancelled, () -> { sync.syncExec(() -> ran.set(true)); return null; }));

            // Cancelled while waiting for the busy UI thread: the queued work is skipped.
            CountDownLatch busy = new CountDownLatch(1);
            ui.submit(() -> { busy.await(); return null; });
            var cancellation = new ToolExecution.Cancellation();
            ExecutorService tool = Executors.newSingleThreadExecutor();
            try
            {
                Future<ToolExecution.Result> waiting = tool.submit(
                        () -> ToolExecution.capture(cancellation, () -> sync.syncCall(() -> ran.getAndSet(true))));
                CountDownLatch asyncDone = new CountDownLatch(1);
                ToolExecution.capture(cancellation, () -> {
                    sync.asyncExec(() -> ran.set(true));
                    return null;
                });
                ui.submit(asyncDone::countDown);
                Thread.sleep(100);
                cancellation.cancel();
                busy.countDown();
                var failure = assertThrows(java.util.concurrent.ExecutionException.class, () -> waiting.get(5, TimeUnit.SECONDS));
                assertInstanceOf(OperationCanceledException.class, failure.getCause());
                assertTrue(asyncDone.await(5, TimeUnit.SECONDS));
                assertFalse(ran.get(), "UI work of a cancelled invocation must not run");
            }
            finally
            {
                tool.shutdownNow();
            }

            // Not cancelled: runs normally.
            assertEquals("ok", ToolExecution.capture(() -> sync.syncCall(() -> "ok")).value());
        }
        finally
        {
            ui.shutdownNow();
        }
    }

    @Test
    public void toolThreadPoolIsBoundedAndCancelledQueuedInvocationsNeverStart() throws Exception
    {
        var pool = assertInstanceOf(ThreadPoolExecutor.class, ToolThreadPool.get());
        assertEquals(ToolThreadPool.MAX_THREADS, pool.getMaximumPoolSize());
        assertTrue(pool.allowsCoreThreadTimeOut(), "idle tool threads must end");

        CountDownLatch release = new CountDownLatch(1);
        List<Future<?>> blockers = new ArrayList<>();
        Tools tools = new Tools();
        try
        {
            for (int i = 0; i < ToolThreadPool.MAX_THREADS; i++)
                blockers.add(pool.submit(() -> { release.await(); return null; }));
            Future<Object> queued = new ToolExecutor(tools).call("quick", Map.of());
            Thread.sleep(100);
            assertEquals(0, tools.quickCalls.get(), "the pool must not grow beyond its limit");
            assertTrue(queued.cancel(true));
        }
        finally
        {
            release.countDown();
        }
        for (Future<?> blocker : blockers)
            blocker.get(10, TimeUnit.SECONDS);
        Future<Object> next = new ToolExecutor(tools).call("quick", Map.of());
        assertEquals("done", ((ToolExecution.Result) next.get(10, TimeUnit.SECONDS)).value());
        assertEquals(1, tools.quickCalls.get(), "the cancelled queued invocation must never start");
    }
}

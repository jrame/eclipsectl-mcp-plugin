package eclipsectlmcp.tests.mcp;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Method;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import eclipsectlmcp.mcp.McpServerFactory;
import eclipsectlmcp.mcp.ToolExecution;
import eclipsectlmcp.mcp.ToolExecutor;
import eclipsectlmcp.mcp.ToolTimeoutPolicy;
import eclipsectlmcp.mcp.annotations.Tool;
import eclipsectlmcp.mcp.annotations.ToolParam;
import io.modelcontextprotocol.spec.McpSchema;

@Timeout(30)
public class ToolTimeoutTest
{
    public static class Tools
    {
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch interrupted = new CountDownLatch(1);
        final AtomicReference<String> threadName = new AtomicReference<>();

        @Tool(name = "slow", description = "Blocks until interrupted")
        public String slow() throws InterruptedException
        {
            started.countDown();
            try
            {
                Thread.sleep(60_000);
                return "finished";
            }
            catch (InterruptedException e)
            {
                interrupted.countDown();
                throw e;
            }
        }

        @Tool(name = "quick", description = "Returns immediately")
        public String quick()
        {
            threadName.set(Thread.currentThread().getName());
            return "done";
        }

        @Tool(name = "failing", description = "Business failure")
        public String failing() { return ToolExecution.error("Error: business failure"); }

        @Tool(name = "waits", description = "Has its own timeout")
        public String waits(@ToolParam(name = "timeout", description = "seconds") String timeout) { return "ok"; }

        @Tool(name = "waitsTyped", description = "Has its own typed timeout")
        public String waitsTyped(@ToolParam(name = "timeoutSeconds", description = "seconds", type = "integer") Integer timeoutSeconds) { return "ok"; }
    }

    private Tools tools;
    private ToolExecutor executor;
    private McpServerFactory factory;
    private List<McpSchema.Tool> definitions;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() throws Exception
    {
        tools = new Tools();
        executor = new ToolExecutor(tools);
        factory = new McpServerFactory();
        Method extract = McpServerFactory.class.getDeclaredMethod("extractAnnotatedTools", Method[].class);
        extract.setAccessible(true);
        definitions = (List<McpSchema.Tool>) extract.invoke(factory, (Object) executor.getFunctions());
    }

    private McpSchema.CallToolResult invoke(String name, Duration timeout) throws Exception
    {
        McpSchema.Tool tool = definitions.stream().filter(t -> t.name().equals(name)).findFirst().orElseThrow();
        Method call = McpServerFactory.class.getDeclaredMethod("executeCallTool",
                ToolExecutor.class, McpSchema.Tool.class, Map.class, Duration.class);
        call.setAccessible(true);
        return (McpSchema.CallToolResult) call.invoke(factory, executor, tool, Map.of(), timeout);
    }

    private static String text(McpSchema.CallToolResult result)
    {
        return ((McpSchema.TextContent) result.content().getFirst()).text();
    }

    @Test
    public void timeoutReturnsReadableErrorAndInterruptsWorker() throws Exception
    {
        long start = System.nanoTime();
        var result = invoke("slow", Duration.ofMillis(300));
        long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

        assertTrue(result.isError());
        assertEquals("Error: tool 'slow' timed out after 300 ms", text(result));
        assertTrue(elapsedMillis < 10_000, "timed out too late: " + elapsedMillis + " ms");
        assertTrue(tools.started.await(5, TimeUnit.SECONDS));
        assertTrue(tools.interrupted.await(5, TimeUnit.SECONDS), "worker thread was not interrupted");
    }

    @Test
    public void wholeSecondTimeoutsAreReportedInSeconds() throws Exception
    {
        var result = invoke("slow", Duration.ofSeconds(1));
        assertTrue(result.isError());
        assertEquals("Error: tool 'slow' timed out after 1 s", text(result));
    }

    @Test
    public void normalCallRunsOnDedicatedToolThread() throws Exception
    {
        var result = invoke("quick", Duration.ofSeconds(10));
        assertFalse(result.isError());
        assertEquals("done", text(result));
        assertTrue(tools.threadName.get().startsWith("eclipsectl-mcp-tool-"), tools.threadName.get());

        var unlimited = invoke("quick", Duration.ZERO);
        assertFalse(unlimited.isError());
        assertEquals("done", text(unlimited));
    }

    @Test
    public void businessErrorStatusIsPropagatedFromToolThread() throws Exception
    {
        var result = invoke("failing", Duration.ofSeconds(10));
        assertTrue(result.isError());
        assertEquals("Error: business failure", text(result));
        assertFalse(invoke("quick", Duration.ofSeconds(10)).isError());
    }

    @Test
    public void toolOwnTimeoutParameterExtendsButNeverShortensTheLimit() throws Exception
    {
        Method waits = executor.getFunctionCallbackByName("waits").orElseThrow();
        Method typed = executor.getFunctionCallbackByName("waitsTyped").orElseThrow();
        Method quick = executor.getFunctionCallbackByName("quick").orElseThrow();
        Duration base = Duration.ofSeconds(600);

        assertEquals(base, ToolTimeoutPolicy.effectiveTimeout(quick, Map.of(), base));
        assertEquals(base, ToolTimeoutPolicy.effectiveTimeout(waits, Map.of(), base));
        assertEquals(base, ToolTimeoutPolicy.effectiveTimeout(waits, Map.of("timeout", "60"), base));
        assertEquals(Duration.ofSeconds(3630), ToolTimeoutPolicy.effectiveTimeout(waits, Map.of("timeout", "3600"), base));
        assertEquals(Duration.ofSeconds(1830), ToolTimeoutPolicy.effectiveTimeout(typed, Map.of("timeoutSeconds", 1800), base));
        assertEquals(Duration.ZERO, ToolTimeoutPolicy.effectiveTimeout(waits, Map.of("timeout", "0"), base));
        assertEquals(base, ToolTimeoutPolicy.effectiveTimeout(waits, Map.of("timeout", "abc"), base));
        assertEquals(Duration.ZERO, ToolTimeoutPolicy.effectiveTimeout(waits, Map.of("timeout", "60"), Duration.ZERO));
    }

    @Test
    public void toolLookupIsCachedAndStable()
    {
        assertSame(executor.getFunctionCallbackByName("quick").orElseThrow(),
                executor.getFunctionCallbackByName("quick").orElseThrow());
        assertEquals(5, executor.getFunctions().length);
        assertTrue(executor.getFunctionCallbackByName("missing").isEmpty());
    }

    @Test
    public void defaultTimeoutIsPositiveByDefault()
    {
        Duration timeout = ToolTimeoutPolicy.defaultTimeout();
        assertFalse(timeout.isNegative());
        assertEquals(Duration.ofSeconds(ToolTimeoutPolicy.DEFAULT_TIMEOUT_SECONDS), timeout);
    }
}

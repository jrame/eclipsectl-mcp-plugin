package eclipsectlmcp.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import eclipsectlmcp.mcp.annotations.McpServer;
import eclipsectlmcp.mcp.annotations.Tool;
import eclipsectlmcp.tests.mcp.transport.TypedToolHttpTest;
import io.modelcontextprotocol.spec.McpSchema;

/** What a client learns when it connects, and while a long tool runs, through the production HTTP transport. */
@Timeout(30)
public class ServerPresentationHttpTest
{
    @McpServer(name = "slow", description = "Slow fixture.")
    public static class SlowTools
    {
        @Tool(name = "slow", description = "Takes a while")
        public String slow() throws InterruptedException
        {
            Thread.sleep(1200);
            return "finished";
        }
    }

    private static final Duration INTERVAL = Duration.ofMillis(200);

    @Test
    public void clientsReceiveInstructionsAndOnlyRealCapabilities() throws Exception
    {
        TypedToolHttpTest.withClient(new McpServerFactory(), new SlowTools(), "/mcp/slow", progress -> { }, client -> {
            String instructions = client.getServerInstructions();
            assertTrue(instructions.startsWith("Slow fixture.\n\nThese tools act on"), instructions);
            var capabilities = client.getServerCapabilities();
            assertNotNull(capabilities.tools());
            assertNull(capabilities.prompts());
            assertNull(capabilities.resources());
        });
    }

    @Test
    public void everyBuiltinServerDescribesItself()
    {
        for (Class<?> server : McpServerBuiltins.BUILT_IN_MCP_SERVERS)
            assertFalse(server.getAnnotation(McpServer.class).description().isBlank(), server.getSimpleName());
    }

    @Test
    public void longCallsReportProgressOnlyWhenTheClientAskedForIt() throws Exception
    {
        List<McpSchema.ProgressNotification> received = new CopyOnWriteArrayList<>();
        TypedToolHttpTest.withClient(new McpServerFactory(INTERVAL), new SlowTools(), "/mcp/slow", received::add, client -> {
            assertEquals("finished", text(client.callTool(McpSchema.CallToolRequest.builder("slow").arguments(Map.of()).build())));
            assertEquals(List.of(), received);

            assertEquals("finished", text(client.callTool(McpSchema.CallToolRequest.builder("slow").arguments(Map.of())
                    .progressToken("call-1").build())));
            assertTrue(received.size() >= 2, "progress notifications: " + received);
            assertTrue(received.stream().allMatch(progress -> "call-1".equals(progress.progressToken())), received.toString());
            assertTrue(received.getFirst().message().startsWith("slow is still running ("), received.toString());
        });
    }

    private static String text(McpSchema.CallToolResult result)
    {
        return ((McpSchema.TextContent) result.content().getFirst()).text();
    }
}

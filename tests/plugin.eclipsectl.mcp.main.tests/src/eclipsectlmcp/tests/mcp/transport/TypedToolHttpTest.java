package eclipsectlmcp.tests.mcp.transport;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.time.Duration;
import java.util.Map;
import java.util.function.Consumer;

import org.apache.catalina.startup.Tomcat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import eclipsectlmcp.Activator;
import eclipsectlmcp.mcp.McpServerFactory;
import eclipsectlmcp.mcp.http.HttpMcpServletConfiguration;
import eclipsectlmcp.mcp.annotations.McpServer;
import eclipsectlmcp.mcp.annotations.Tool;
import eclipsectlmcp.mcp.annotations.ToolParam;
import eclipsectlmcp.mcp.servers.EclipseDebugMcpServer;
import eclipsectlmcp.mcp.servers.EclipseIntegrationsMcpServer;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema;

@Timeout(30)
public class TypedToolHttpTest
{
    @McpServer(name="typed")
    public static class TypedTools {
        @Tool(name="inspect", description="Scalar HTTP fixture")
        public String inspect(@ToolParam(name="line", description="Line", type="integer") int line,
                @ToolParam(name="limit", description="Limit", type="integer", required=false) Integer limit,
                @ToolParam(name="enabled", description="Enabled", type="boolean", required=false) Boolean enabled) {
            return "Line: " + line + "; limit: " + limit + "; enabled: " + enabled;
        }
    }

    @Test
    public void jsonScalarsReachAnnotatedJavaMethodsThroughTheRealHttpTransport() throws Exception
    {
        withClient(new TypedTools(), "/mcp/typed", client -> {
            var schema = client.listTools().tools().getFirst().inputSchema();
            assertEquals("integer", ((Map<?, ?>) ((Map<?, ?>) schema.get("properties")).get("line")).get("type"));
            assertEquals("boolean", ((Map<?, ?>) ((Map<?, ?>) schema.get("properties")).get("enabled")).get("type"));
            for (var args : java.util.List.of(Map.<String, Object>of("line", 7, "limit", 10, "enabled", false),
                    Map.<String, Object>of("line", "7", "limit", "10", "enabled", "false"))) {
                var result = call(client, "inspect", args);
                assertFalse(result.isError());
                assertEquals("Line: 7; limit: 10; enabled: false", text(result));
            }
            var omitted = call(client, "inspect", Map.of("line", 7));
            assertFalse(omitted.isError());
            assertEquals("Line: 7; limit: null; enabled: null", text(omitted));
            var invalid = call(client, "inspect", Map.of("line", 2147483648L));
            assertTrue(invalid.isError());
            assertTrue(text(invalid).contains("32-bit integer"));
        });
    }

    @McpServer(name="hinted")
    public static class HintedTools {
        @Tool(name="search", description="Read-only union fixture", readOnly=true)
        public String search(@ToolParam(name="patterns", description="Patterns", type="string|array") Object patterns) {
            return patterns.getClass().getSimpleName() + ": " + patterns;
        }

        @Tool(name="launch", title="Launch", description="Non-destructive open-world fixture", destructive=false, openWorld=true)
        public String launch() { return "launched"; }
    }

    @Test
    public void toolAnnotationsAndUnionTypesReachClientsThroughTheRealHttpTransport() throws Exception
    {
        withClient(new HintedTools(), "/mcp/hinted", client -> {
            var tools = new java.util.HashMap<String, McpSchema.Tool>();
            for (var tool : client.listTools().tools()) tools.put(tool.name(), tool);
            assertEquals(new McpSchema.ToolAnnotations("search", true, false, true, false, null), tools.get("search").annotations());
            assertEquals("Launch", tools.get("launch").title());
            assertEquals(new McpSchema.ToolAnnotations("Launch", false, false, false, true, null), tools.get("launch").annotations());
            var patterns = (Map<?, ?>) ((Map<?, ?>) tools.get("search").inputSchema().get("properties")).get("patterns");
            assertEquals(java.util.List.of("string", "array"), patterns.get("type"));
            assertEquals(Map.of("type", "string"), patterns.get("items"));
            assertEquals("String: *.java", text(call(client, "search", Map.of("patterns", "*.java"))));
            assertEquals("ArrayList: [*.java, 7]", text(call(client, "search", Map.of("patterns", java.util.List.of("*.java", 7)))));
            var invalid = call(client, "search", Map.of("patterns", Map.of("glob", "*.java")));
            assertTrue(invalid.isError());
            assertEquals("Error: argument 'patterns' for tool 'search' must be a string or an array of strings, got an object", text(invalid));
        });
    }

    @Test
    public void advertisedSchemaIsEnforcedOverHttpWithoutRejectingRequestMetadata() throws Exception
    {
        withClient(new TypedTools(), "/mcp/typed", client -> {
            var unknown = call(client, "inspect", Map.of("line", 7, "Limit", 10));
            assertTrue(unknown.isError());
            assertEquals("Error: unknown argument 'Limit' for tool 'inspect'. Did you mean 'limit' instead of 'Limit'? "
                    + "Accepted arguments: line, limit, enabled", text(unknown));
            var missing = call(client, "inspect", Map.of("limit", 10));
            assertTrue(missing.isError());
            assertEquals("Error: missing required argument 'line' for tool 'inspect'", text(missing));
            var mismatch = call(client, "inspect", Map.of("line", Map.of("value", 7)));
            assertTrue(mismatch.isError());
            assertEquals("Error: argument 'line' for tool 'inspect' must be a 32-bit integer, got an object", text(mismatch));
            // Request metadata travels in params._meta, beside the arguments, and must not be rejected.
            var withMeta = client.callTool(McpSchema.CallToolRequest.builder().name("inspect")
                    .arguments(Map.of("line", 7)).meta(new java.util.HashMap<>(Map.of("client", "test"))).progressToken("progress-1").build());
            assertFalse(withMeta.isError(), text(withMeta));
            assertEquals("Line: 7; limit: null; enabled: null", text(withMeta));
        });
    }

    @Test
    public void launchHistoryToolsAreCallableOverHttp() throws Exception {
        withClient(Activator.getDefault().make(EclipseDebugMcpServer.class), "/mcp/eclipse-debug", client -> {
            assertFalse(call(client, "listLaunches", Map.of("limit", 1)).isError());
            var missingStatus = call(client, "getLaunchStatus", Map.of("launchId", "missing-launch"));
            assertTrue(missingStatus.isError());
            assertTrue(text(missingStatus).contains("Launch 'missing-launch' was not found"));
            var missingConsole = call(client, "getLaunchConsoleOutput", Map.of("launchId", "missing-launch", "maxLines", 10));
            assertTrue(missingConsole.isError());
            assertTrue(text(missingConsole).contains("Launch 'missing-launch' was not found"));
        });
    }

    @Test
    public void junitHistoryToolsAreCallableOverHttp() throws Exception {
        withClient(Activator.getDefault().make(EclipseIntegrationsMcpServer.class), "/mcp/eclipse-ide", client -> {
            assertFalse(call(client, "listTestSessions", Map.of("limit", 1)).isError());
            var missing = call(client, "getTestSession", Map.of("sessionId", "missing-session", "maxFailures", 5));
            assertTrue(missing.isError());
            assertTrue(text(missing).contains("No JUnit session found for 'missing-session'"));
        });
    }

    @Test
    public void javaSourceMethodSelectorsReachTheToolOverHttp() throws Exception {
        withClient(Activator.getDefault().make(EclipseIntegrationsMcpServer.class), "/mcp/eclipse-ide", client -> {
            var result = call(client, "getSource", Map.of("fullyQualifiedClassName", "com.example.Foo::bar/"));
            assertTrue(result.isError());
            assertTrue(text(result).contains("Invalid method selector"));
        });
    }

    static McpSchema.CallToolResult call(McpSyncClient client, String tool, Map<String, Object> args) {
        return client.callTool(McpSchema.CallToolRequest.builder().name(tool).arguments(args).build());
    }

    static String text(McpSchema.CallToolResult result) {
        return ((McpSchema.TextContent) result.content().getFirst()).text();
    }

    static void withClient(Object tools, String endpoint, Consumer<McpSyncClient> assertions) throws Exception {
        withClient(new McpServerFactory(), tools, endpoint, progress -> { }, assertions);
    }

    /** Also used by tests of other packages, with their own factory and progress listener. */
    public static void withClient(McpServerFactory factory, Object tools, String endpoint,
            Consumer<McpSchema.ProgressNotification> progress, Consumer<McpSyncClient> assertions) throws Exception {
        var temp = Files.createTempDirectory("eclipsectl-typed-http-");
        var tomcat = new Tomcat();
        tomcat.setBaseDir(temp.toString());
        tomcat.setPort(0);
        tomcat.getConnector().setProperty("address", "127.0.0.1");
        var context = tomcat.addContext("", temp.toString());
        var provider = HttpMcpServletConfiguration.createTransport(endpoint.substring("/mcp/".length()));
        var server = factory.createSyncServer(tools, provider);
        Tomcat.addServlet(context, "mcp", provider);
        context.addServletMappingDecoded(endpoint, "mcp");
        try {
            tomcat.start();
            var transport = HttpClientStreamableHttpTransport.builder("http://127.0.0.1:" + tomcat.getConnector().getLocalPort())
                    .endpoint(endpoint).build();
            var client = McpClient.sync(transport).requestTimeout(Duration.ofSeconds(10)).progressConsumer(progress).build();
            try {
                client.initialize();
                assertions.accept(client);
            } finally { client.close(); }
        } finally {
            server.close();
            tomcat.stop();
            tomcat.destroy();
            // This fresh temporary directory contains only this test's embedded Tomcat files.
            try (var paths = Files.walk(temp)) {
                for (var path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(path);
            }
        }
    }
}

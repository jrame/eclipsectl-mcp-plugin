package eclipsectlmcp.tests.mcp.transport;

import static eclipsectlmcp.tests.mcp.transport.TypedToolHttpTest.call;
import static eclipsectlmcp.tests.mcp.transport.TypedToolHttpTest.text;
import static eclipsectlmcp.tests.mcp.transport.TypedToolHttpTest.withClient;
import static org.junit.jupiter.api.Assertions.*;

import java.util.Map;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import eclipsectlmcp.Activator;
import eclipsectlmcp.mcp.servers.EclipseIntegrationsMcpServer;
import eclipsectlmcp.mcp.servers.EclipseMcpServer;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;

/**
 * Business failures of the builtin tools reach MCP clients with {@code isError=true} through the real HTTP transport,
 * and numeric parameters accept native JSON integers as well as the legacy numeric strings.
 */
@Timeout(60)
public class ToolContractHttpTest
{
    @Test
    public void eclipseServerFlagsBusinessFailuresAndAcceptsBothIntegerForms() throws Exception {
        withClient(Activator.getDefault().make(EclipseMcpServer.class), "/mcp/eclipse", client -> {
            assertError(client, "run", Map.of("configuration", "no-such-launch-configuration-4711"), "not found");
            for (Object maxResults : new Object[] {5, "5"}) {
                var problems = call(client, "problems", Map.of("severity", "all", "maxResults", maxResults));
                assertFalse(problems.isError(), text(problems));
            }
            assertError(client, "problems", Map.of("maxResults", "five"), "32-bit integer");
            assertError(client, "problems", Map.of("severity", "fatal"), "Unknown severity");
            assertError(client, "findReferences", Map.of("elementType", "lambda", "elementName", "java.lang.String"),
                    "Unknown element type");
            assertError(client, "findReferences", Map.of("elementType", "type", "elementName", "java.lang.String", "scope", "project"),
                    "requires projectName");
            assertError(client, "findReferences", Map.of("elementType", "type", "elementName", "java.lang.String",
                    "projectName", "NoSuchProject4711"), "not found");
            assertError(client, "getTypeHierarchy", Map.of("fullyQualifiedClassName", "com.nowhere.Missing4711"), "not found");
            assertError(client, "getImplementations", Map.of("fullyQualifiedClassName", "com.nowhere.Missing4711"), "not found");
            assertError(client, "call_hierarchy", Map.of("fullyQualifiedClassName", "com.nowhere.Missing4711", "methodName", "run"),
                    "not found");
            assertError(client, "open_type", Map.of("name", " "), "empty");
            assertError(client, "getMarkers", Map.of("filePath", "/NoSuchProject4711/src/Missing.java"), "not found");
            assertError(client, "refresh", Map.of("path", "/NoSuchProject4711/missing.txt"), "Not found");
            assertError(client, "refreshAndSave", Map.of("paths", "/NoSuchProject4711/Missing.java"), "File not found");
            assertError(client, "getQuickFixes", Map.of("filePath", "/NoSuchProject4711/Missing.java", "lineNumber", "3"), "not found");
        });
    }

    @Test
    public void ideServerFlagsBusinessFailures() throws Exception {
        withClient(Activator.getDefault().make(EclipseIntegrationsMcpServer.class), "/mcp/eclipse-ide", client -> {
            assertError(client, "getConsoleOutput", Map.of("consoleName", "no-such-console-4711", "maxLines", 10),
                    "No console found");
            assertError(client, "getConsoleOutput", Map.of("maxLines", "ten"), "32-bit integer");
            assertError(client, "getJavaDoc", Map.of("fullyQualifiedName", "com.nowhere.Missing4711"), "not found");
            assertError(client, "getProjectLayout", Map.of("projectName", "NoSuchProject4711"), "not found");
            assertError(client, "getCompilationErrors", Map.of("severity", "FATAL"), "Unknown severity");
            assertError(client, "getMethodCallHierarchy", Map.of("fullyQualifiedClassName", "com.nowhere.Missing4711",
                    "methodName", "run"), "not found");
            assertError(client, "runClassTests", Map.of("className", "com.nowhere.Missing4711", "timeout", "soon"), "32-bit integer");
            for (Object maxResults : new Object[] {3, "3"}) {
                var files = call(client, "findFiles", Map.of("fileNamePatterns", "*.nothing-matches-4711", "maxResults", maxResults));
                assertFalse(files.isError(), text(files));
            }
        });
    }

    @Test
    public void readProjectResourceAcceptsWorkspaceAbsolutePaths() throws Exception {
        IProject project = ResourcesPlugin.getWorkspace().getRoot().getProject("ToolContractHttpProject");
        try {
            project.create(null);
            project.open(null);
            var file = project.getFile("notes.txt");
            file.create(new java.io.ByteArrayInputStream("contract".getBytes(java.nio.charset.StandardCharsets.UTF_8)), true, null);
            withClient(Activator.getDefault().make(EclipseIntegrationsMcpServer.class), "/mcp/eclipse-ide", client -> {
                for (String path : new String[] {"notes.txt", "/ToolContractHttpProject/notes.txt"}) {
                    var result = call(client, "readProjectResource", Map.of("projectName", "ToolContractHttpProject", "resourcePath", path));
                    assertFalse(result.isError(), text(result));
                    assertTrue(text(result).contains("contract"), text(result));
                }
            });
        } finally {
            project.delete(true, true, null);
        }
    }

    private static void assertError(McpSyncClient client, String tool, Map<String, Object> args, String expected) {
        McpSchema.CallToolResult result = call(client, tool, args);
        assertTrue(result.isError(), tool + " " + args + " should report isError: " + text(result));
        assertTrue(text(result).contains(expected), tool + ": expected '" + expected + "' in: " + text(result));
    }
}

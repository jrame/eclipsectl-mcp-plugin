package eclipsectlmcp.tests.mcp;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import eclipsectlmcp.mcp.McpServerFactory;
import eclipsectlmcp.mcp.ToolArgumentException;
import eclipsectlmcp.mcp.ToolContract;
import eclipsectlmcp.mcp.ToolExecutor;
import eclipsectlmcp.mcp.annotations.Tool;
import eclipsectlmcp.mcp.annotations.ToolParam;
import eclipsectlmcp.mcp.servers.EclipseIntegrationsMcpServer;
import io.modelcontextprotocol.spec.McpSchema;

/** {@code @ToolParam(type = "string|array")}: advertised schema, contract check and argument enforcement. */
@Timeout(15)
public class UnionParameterTypeTest
{
    public static class UnionTools {
        @Tool(name="patterns", description="String or array of strings")
        public String patterns(@ToolParam(name="fileNamePatterns", description="Patterns", required=false, type="string|array") Object patterns) {
            if (patterns instanceof List<?> list) return "List" + list;
            return patterns == null ? "null" : patterns.getClass().getSimpleName() + "[" + patterns + "]";
        }
    }

    public static class BrokenUnions {
        @Tool(name="broken", description="Invalid union declarations")
        public String broken(@ToolParam(name="text", description="Text", type="string|array") String text,
                @ToolParam(name="number", description="Number", type="string|number", required=false) Object number,
                @ToolParam(name="twice", description="Twice", type="string|string", required=false) Object twice,
                @ToolParam(name="ints", description="Ints", type="string|array", items="integer", required=false) Object ints) {
            return "unused";
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void unionIsAdvertisedAsJsonTypeArrayWithItems() throws Exception
    {
        Method extract = McpServerFactory.class.getDeclaredMethod("extractAnnotatedTools", Method[].class);
        extract.setAccessible(true);
        var executor = new ToolExecutor(new EclipseIntegrationsMcpServer());
        var tools = (List<McpSchema.Tool>) extract.invoke(new McpServerFactory(), (Object) executor.getFunctions());
        int checked = 0;
        for (var tool : tools) {
            var property = (Map<?, ?>) ((Map<?, ?>) tool.inputSchema().get("properties")).get("fileNamePatterns");
            if (property == null) continue;
            assertEquals(List.of("string", "array"), property.get("type"), tool.name());
            assertEquals(Map.of("type", "string"), property.get("items"), tool.name());
            assertNotNull(property.get("description"), tool.name());
            checked++;
        }
        assertEquals(3, checked, "searchText, findFiles and searchAndReplace");
        // The SDK serializes the properties map as is, so a client receives "type": ["string", "array"].
        var json = new io.modelcontextprotocol.json.jackson2.JacksonMcpJsonMapperSupplier().get()
                .writeValueAsString(tools.stream().filter(t -> t.name().equals("searchText")).findFirst().orElseThrow());
        assertTrue(json.contains("\"fileNamePatterns\":{\"type\":[\"string\",\"array\"],\"items\":{\"type\":\"string\"}"), json);
    }

    @Test
    public void contractAcceptsObjectUnionsAndReportsInvalidOnes()
    {
        assertEquals(List.of(), ToolContract.violations(new ToolExecutor(new UnionTools())));
        assertEquals(List.of("string", "array"), ToolContract.schemaTypes("string|array"));
        assertEquals(List.of("string"), ToolContract.schemaTypes("string"));
        assertEquals(List.of(
                "tool 'broken', parameter 'text': union schema type 'string|array' requires Java type Object, not String",
                "tool 'broken', parameter 'number': unsupported schema type 'string|number'",
                "tool 'broken', parameter 'twice': unsupported schema type 'string|string'",
                "tool 'broken', parameter 'ints': unsupported array items type 'integer' (only 'string' elements are enforced)"),
                ToolContract.violations(new ToolExecutor(new BrokenUnions())));
    }

    @Test
    public void stringsAndArraysOfStringsAreAcceptedAndCoerced() throws Exception
    {
        assertEquals("String[*.java,*.xml]", call(Map.of("fileNamePatterns", "*.java,*.xml")));
        assertEquals("List[*.java, pom.xml]", call(Map.of("fileNamePatterns", List.of("*.java", "pom.xml"))));
        // Like String parameters, scalars are passed in their text form, also inside arrays.
        assertEquals("String[7]", call(Map.of("fileNamePatterns", 7)));
        assertEquals("List[7, true, null]", call(Map.of("fileNamePatterns", new ArrayList<>(Arrays.asList(7, true, null)))));
        var omitted = new HashMap<String, Object>();
        omitted.put("fileNamePatterns", null);
        assertEquals("null", call(omitted));
        assertEquals("null", call(Map.of()));
    }

    @Test
    public void otherJsonShapesAreRejectedBeforeTheToolRuns()
    {
        var executor = new ToolExecutor(new UnionTools());
        Method method = executor.getFunctions()[0];
        var object = assertThrows(ToolArgumentException.class,
                () -> executor.mapArguments(method, Map.of("fileNamePatterns", Map.of("glob", "*.java"))));
        assertEquals("argument 'fileNamePatterns' for tool 'patterns' must be a string or an array of strings, got an object",
                object.getMessage());
        var nested = assertThrows(ToolArgumentException.class,
                () -> executor.mapArguments(method, Map.of("fileNamePatterns", List.of(List.of("*.java")))));
        assertEquals("argument 'fileNamePatterns' for tool 'patterns' must be a string or an array of strings, got an array",
                nested.getMessage());
    }

    private static String call(Map<String, Object> args) throws Exception
    {
        var tools = new UnionTools();
        var executor = new ToolExecutor(tools);
        Method method = executor.getFunctions()[0];
        return (String) method.invoke(tools, executor.mapArguments(method, args));
    }
}

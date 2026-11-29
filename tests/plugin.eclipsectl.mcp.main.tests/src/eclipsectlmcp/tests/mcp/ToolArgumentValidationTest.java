package eclipsectlmcp.tests.mcp;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import eclipsectlmcp.mcp.McpServerFactory;
import eclipsectlmcp.mcp.ToolArgumentException;
import eclipsectlmcp.mcp.ToolExecutor;
import eclipsectlmcp.mcp.annotations.Tool;
import eclipsectlmcp.mcp.annotations.ToolParam;
import io.modelcontextprotocol.spec.McpSchema;

/** Server-side enforcement of the advertised input schema, before the tool method is invoked. */
@Timeout(15)
public class ToolArgumentValidationTest
{
    public static class Tools
    {
        final AtomicInteger invocations = new AtomicInteger();

        @Tool(name = "getProblems", description = "Required and optional strings")
        public String getProblems(
                @ToolParam(name = "projectName", description = "Project", required = false) String projectName,
                @ToolParam(name = "filePath", description = "File") String filePath)
        {
            invocations.incrementAndGet();
            return "project=" + projectName + "; file=[" + filePath + "]";
        }

        @Tool(name = "noArgs", description = "No parameters")
        public String noArgs() { invocations.incrementAndGet(); return "ok"; }

        @Tool(name = "typed", description = "Scalars")
        public String typed(
                @ToolParam(name = "line", description = "Line", type = "integer") int line,
                @ToolParam(name = "enabled", description = "Enabled", type = "boolean", required = false) Boolean enabled)
        {
            invocations.incrementAndGet();
            return line + "/" + enabled;
        }

        @Tool(name = "structured", description = "Object and array")
        public String structured(
                @ToolParam(name = "env", description = "Env", type = "object", required = false) Map<String, String> env,
                @ToolParam(name = "names", description = "Names", type = "array", required = false) List<String> names,
                @ToolParam(name = "patterns", description = "String or array", required = false) Object patterns)
        {
            invocations.incrementAndGet();
            // Iterating with the declared element types proves that values really are strings.
            StringBuilder out = new StringBuilder();
            if (env != null) env.forEach((key, value) -> out.append(key).append('=').append(value == null ? null : value.length()).append(';'));
            if (names != null) for (String name : names) out.append(name).append(',');
            if (patterns != null) out.append(patterns.getClass().getSimpleName());
            return out.toString();
        }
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

    private McpSchema.CallToolResult invoke(String name, Map<String, Object> args) throws Exception
    {
        McpSchema.Tool tool = definitions.stream().filter(t -> t.name().equals(name)).findFirst().orElseThrow();
        Method call = McpServerFactory.class.getDeclaredMethod("executeCallTool",
                ToolExecutor.class, McpSchema.Tool.class, Map.class, Duration.class);
        call.setAccessible(true);
        return (McpSchema.CallToolResult) call.invoke(factory, executor, tool, args, Duration.ofSeconds(10));
    }

    private static String text(McpSchema.CallToolResult result)
    {
        return ((McpSchema.TextContent) result.content().getFirst()).text();
    }

    private void assertRejected(String expected, String tool, Map<String, Object> args) throws Exception
    {
        var result = invoke(tool, args);
        assertTrue(result.isError(), text(result));
        assertEquals(expected, text(result));
        assertEquals(0, tools.invocations.get(), "tool must not run with invalid arguments");
    }

    @Test
    public void unknownArgumentIsRejectedWithAcceptedNamesAndSuggestion() throws Exception
    {
        assertRejected("Error: unknown argument 'projectname' for tool 'getProblems'. "
                + "Did you mean 'projectName' instead of 'projectname'? Accepted arguments: projectName, filePath",
                "getProblems", Map.of("projectname", "app", "filePath", "src/A.java"));
    }

    @Test
    public void severalUnknownArgumentsAndToolsWithoutParameters() throws Exception
    {
        assertRejected("Error: unknown arguments 'other', 'path' for tool 'getProblems'. Accepted arguments: projectName, filePath",
                "getProblems", Map.of("path", "a", "other", 1, "filePath", "b"));
        assertRejected("Error: unknown argument 'x' for tool 'noArgs'. Accepted arguments: none", "noArgs", Map.of("x", 1));
    }

    @Test
    public void reservedMetaKeyIsTolerated() throws Exception
    {
        var result = invoke("noArgs", Map.of("_meta", Map.of("progressToken", "t1")));
        assertFalse(result.isError(), text(result));
        assertEquals("ok", text(result));
    }

    @Test
    public void missingRequiredArgumentIsRejected() throws Exception
    {
        assertRejected("Error: missing required argument 'filePath' for tool 'getProblems'",
                "getProblems", Map.of("projectName", "app"));
        assertRejected("Error: missing required argument 'line' for tool 'typed'", "typed", Map.of());
    }

    @Test
    public void nullRequiredArgumentIsRejected() throws Exception
    {
        var args = new HashMap<String, Object>();
        args.put("filePath", null);
        assertRejected("Error: missing required argument 'filePath' for tool 'getProblems'", "getProblems", args);
    }

    @Test
    public void emptyStringForRequiredArgumentIsPassedToTheTool() throws Exception
    {
        // Tools report their own message for blank values, and some (e.g. replacementText) accept "".
        var result = invoke("getProblems", Map.of("filePath", ""));
        assertFalse(result.isError(), text(result));
        assertEquals("project=null; file=[]", text(result));
    }

    @Test
    public void nullOptionalArgumentIsAccepted() throws Exception
    {
        var args = new HashMap<String, Object>();
        args.put("projectName", null);
        args.put("filePath", "A.java");
        assertEquals("project=null; file=[A.java]", text(invoke("getProblems", args)));
    }

    @Test
    public void scalarsAreCoercedToStringParameters() throws Exception
    {
        assertEquals("project=42; file=[true]", text(invoke("getProblems", Map.of("projectName", 42, "filePath", true))));
        assertEquals("project=1.5; file=[1000]", text(invoke("getProblems", Map.of("projectName", 1.5, "filePath", new BigDecimal("1E+3")))));
        assertEquals("project=9007199254740993; file=[x]", text(invoke("getProblems", Map.of("projectName", 9007199254740993L, "filePath", "x"))));
    }

    @Test
    public void objectsAndArraysAreRejectedForStringParameters() throws Exception
    {
        assertRejected("Error: argument 'filePath' for tool 'getProblems' must be a string, got an object",
                "getProblems", Map.of("filePath", Map.of("secret", "value")));
        assertRejected("Error: argument 'filePath' for tool 'getProblems' must be a string, got an array",
                "getProblems", Map.of("filePath", List.of("a")));
    }

    @Test
    public void scalarTypeMismatchesKeepStrictConversionAndHideValues() throws Exception
    {
        assertRejected("Error: argument 'line' for tool 'typed' must be a 32-bit integer, got a string",
                "typed", Map.of("line", "secret-text"));
        assertRejected("Error: argument 'line' for tool 'typed' must be a 32-bit integer, got a decimal number",
                "typed", Map.of("line", 1.5));
        assertRejected("Error: argument 'line' for tool 'typed' must be a 32-bit integer, got an integer outside the 32-bit range",
                "typed", Map.of("line", 2147483648L));
        assertRejected("Error: argument 'enabled' for tool 'typed' must be a boolean, got an integer",
                "typed", Map.of("line", 1, "enabled", 1));
        assertRejected("Error: argument 'line' for tool 'typed' must be a 32-bit integer, got a boolean",
                "typed", Map.of("line", true));
    }

    @Test
    public void validCallsAreUnaffected() throws Exception
    {
        assertEquals("7/true", text(invoke("typed", Map.of("line", 7, "enabled", true))));
        assertEquals("7/false", text(invoke("typed", Map.of("line", "7", "enabled", "FALSE"))));
        assertEquals("7/null", text(invoke("typed", Map.of("line", 7L))));
        var result = invoke("getProblems", Map.of("projectName", "app", "filePath", "src/A.java"));
        assertFalse(result.isError());
        assertEquals("project=app; file=[src/A.java]", text(result));
        assertEquals("ok", text(invoke("noArgs", Map.of())));
        assertEquals("ok", text(invoke("noArgs", null)));
        assertEquals(6, tools.invocations.get());
    }

    @Test
    public void objectAndArrayParametersRequireMatchingJsonShapes() throws Exception
    {
        var env = new LinkedHashMap<String, Object>();
        env.put("PORT", 8080);
        env.put("DEBUG", true);
        env.put("REMOVED", null);
        var result = invoke("structured", Map.of("env", env, "names", List.of("a", 2, false), "patterns", new java.util.ArrayList<>(List.of("*.java"))));
        assertFalse(result.isError(), text(result));
        assertEquals("PORT=4;DEBUG=4;REMOVED=null;a,2,false,ArrayList", text(result));
        assertEquals("String", text(invoke("structured", Map.of("patterns", "*.java"))));

        tools.invocations.set(0);
        assertRejected("Error: argument 'env' for tool 'structured' must be an object, got a string",
                "structured", Map.of("env", "PORT=1"));
        assertRejected("Error: argument 'names' for tool 'structured' must be an array, got a string",
                "structured", Map.of("names", "a"));
        assertRejected("Error: argument 'env' for tool 'structured' must be an object with string values, got an object",
                "structured", Map.of("env", Map.of("NESTED", Map.of("x", "y"))));
        assertRejected("Error: argument 'names' for tool 'structured' must be an array of strings, got an array",
                "structured", Map.of("names", List.of(List.of("a"))));
    }

    @Test
    public void mapArgumentsThrowsTheDedicatedException()
    {
        Method method = executor.getFunctionCallbackByName("getProblems").orElseThrow();
        var e = assertThrows(ToolArgumentException.class, () -> executor.mapArguments(method, Map.of("bogus", 1)));
        assertTrue(e.getMessage().startsWith("unknown argument 'bogus'"), e.getMessage());
        assertInstanceOf(IllegalArgumentException.class, e);
    }
}

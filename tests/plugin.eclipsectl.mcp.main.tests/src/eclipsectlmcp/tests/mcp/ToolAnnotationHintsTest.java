package eclipsectlmcp.tests.mcp;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import eclipsectlmcp.mcp.McpServerBuiltins;
import eclipsectlmcp.mcp.McpServerFactory;
import eclipsectlmcp.mcp.ToolExecutor;
import eclipsectlmcp.mcp.annotations.Tool;
import io.modelcontextprotocol.spec.McpSchema;

/** The MCP behaviour hints (tool annotations) advertised for every builtin tool. */
@Timeout(15)
public class ToolAnnotationHintsTest
{
    /** Prefixes of tools that change, overwrite or delete workspace or program state: never read-only. */
    private static final List<String> MUTATING_PREFIXES = List.of("add", "apply", "build", "create", "delete",
            "formatFile", "generate", "implement", "import", "move", "organize", "refactor", "refresh", "remove",
            "rename", "replace", "reset", "resume", "run", "searchAndReplace", "select", "set", "step", "suspend", "terminate", "update", "write");
    /** Prefixes of tools that overwrite, delete or rewrite existing content: always destructive. */
    private static final List<String> DESTRUCTIVE_PREFIXES = List.of("apply", "delete", "move", "organize", "refactor",
            "remove", "rename", "replace", "searchAndReplace", "terminate", "update", "write", "formatFile", "refreshAndSave");
    /** Reviewed exceptions to the prefix rules above. */
    private static final Set<String> READ_ONLY_EXCEPTIONS = Set.of("refactorGetPreview");

    private static Map<String, McpSchema.Tool> tools;

    @BeforeAll
    @SuppressWarnings("unchecked")
    static void advertiseBuiltins() throws Exception
    {
        var factory = new McpServerFactory();
        Method extract = McpServerFactory.class.getDeclaredMethod("extractAnnotatedTools", Method[].class);
        extract.setAccessible(true);
        tools = new LinkedHashMap<>();
        for (Class<?> serverType : McpServerBuiltins.BUILT_IN_MCP_SERVERS) {
            var executor = new ToolExecutor(serverType.getConstructor().newInstance());
            for (var tool : (List<McpSchema.Tool>) extract.invoke(factory, (Object) executor.getFunctions()))
                assertNull(tools.put(tool.name(), tool), "duplicate tool " + tool.name());
        }
        assertEquals(90, tools.size());
        for (String name : tools.keySet())
            assertTrue(name.matches("[a-z]+([A-Z][a-z]+)*"), "tool names are lowerCamelCase verbs: " + name);
    }

    @Test
    public void everyBuiltinToolAdvertisesCompleteAnnotations()
    {
        for (var tool : tools.values()) {
            var hints = tool.annotations();
            assertNotNull(hints, tool.name());
            assertEquals(tool.name(), tool.title(), "builtin tools declare no separate title: " + tool.name());
            assertEquals(tool.title(), hints.title(), tool.name());
            assertNotNull(hints.readOnlyHint(), tool.name());
            assertNotNull(hints.destructiveHint(), tool.name());
            assertNotNull(hints.idempotentHint(), tool.name());
            assertNotNull(hints.openWorldHint(), tool.name());
            assertNull(hints.returnDirect(), tool.name());
        }
    }

    @Test
    public void readOnlyToolsAreAdvertisedAsNonDestructiveAndIdempotent()
    {
        int readOnly = 0;
        for (var tool : tools.values()) {
            var hints = tool.annotations();
            if (!hints.readOnlyHint()) continue;
            readOnly++;
            assertFalse(hints.destructiveHint(), tool.name());
            assertTrue(hints.idempotentHint(), tool.name());
        }
        assertTrue(readOnly > 0);
        for (String name : List.of("listProjects", "searchText", "readJava", "formatCode", "getSource", "refactorGetPreview",
                "getVariables", "listBreakpoints"))
            assertTrue(tools.get(name).annotations().readOnlyHint(), name);
    }

    @Test
    public void mutatingToolNamesAreNeverAdvertisedAsReadOnly()
    {
        var violations = new ArrayList<String>();
        for (var tool : tools.values()) {
            String name = tool.name();
            if (READ_ONLY_EXCEPTIONS.contains(name)) continue;
            if (startsWithAny(name, MUTATING_PREFIXES) && tool.annotations().readOnlyHint())
                violations.add(name + " is advertised as read-only");
            if (startsWithAny(name, DESTRUCTIVE_PREFIXES) && !tool.annotations().destructiveHint())
                violations.add(name + " is advertised as non-destructive");
        }
        assertEquals(List.of(), violations);
    }

    @Test
    public void toolsThatRunProjectCodeAreOpenWorld()
    {
        for (var tool : tools.values())
            if (tool.name().startsWith("run"))
                assertTrue(tool.annotations().openWorldHint(), tool.name());
        for (String name : List.of("runLaunchConfiguration", "runTests", "runCoverage", "runMavenBuild", "resume", "step"))
            assertTrue(tools.get(name).annotations().openWorldHint(), name);
        assertFalse(tools.get("listProjects").annotations().openWorldHint());
    }

    @Test
    public void reviewedWritesKeepTheirClassification()
    {
        // Non-destructive writes: they add or start something without losing existing state.
        for (String name : List.of("addBreakpoint", "createJavaProject", "createDirectories", "generateGettersSetters",
                "runTests", "buildProjects", "step", "setBreakpointEnabled", "resume"))
            assertFalse(tools.get(name).annotations().destructiveHint(), name);
        // Destructive: preview creation lives in the same tool as direct application (preview=false).
        for (String name : List.of("refactorRenameMethod", "refactorApplyPreview", "applyQuickFix", "removeLines",
                "runMavenBuild", "updateLaunchEnvironment", "terminate"))
            assertTrue(tools.get(name).annotations().destructiveHint(), name);
        assertTrue(tools.get("removeBreakpoint").annotations().idempotentHint());
        assertFalse(tools.get("removeLines").annotations().idempotentHint());
    }

    public static class Defaults {
        @Tool(name="plain", description="No hints declared")
        public String plain() { return ""; }

        @Tool(name="inconsistent", title="Inconsistent read", description="Read-only wins", readOnly=true,
                destructive=true, idempotent=false, openWorld=true)
        public String inconsistent() { return ""; }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void defaultsAreCautiousAndReadOnlyOverridesOtherHints() throws Exception
    {
        Method extract = McpServerFactory.class.getDeclaredMethod("extractAnnotatedTools", Method[].class);
        extract.setAccessible(true);
        var executor = new ToolExecutor(new Defaults());
        var byName = new LinkedHashMap<String, McpSchema.Tool>();
        for (var tool : (List<McpSchema.Tool>) extract.invoke(new McpServerFactory(), (Object) executor.getFunctions()))
            byName.put(tool.name(), tool);
        assertEquals(new McpSchema.ToolAnnotations("plain", false, true, false, false, null), byName.get("plain").annotations());
        assertEquals("Inconsistent read", byName.get("inconsistent").title());
        assertEquals(new McpSchema.ToolAnnotations("Inconsistent read", true, false, true, true, null),
                byName.get("inconsistent").annotations());
    }

    private static boolean startsWithAny(String name, List<String> prefixes)
    {
        return prefixes.stream().anyMatch(name::startsWith);
    }
}

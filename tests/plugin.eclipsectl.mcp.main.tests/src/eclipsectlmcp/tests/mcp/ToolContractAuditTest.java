package eclipsectlmcp.tests.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

import eclipsectlmcp.mcp.McpServerBuiltins;
import eclipsectlmcp.mcp.annotations.Tool;
import eclipsectlmcp.mcp.annotations.ToolParam;

/**
 * Static audit of the builtin tool declarations: what the catalogue advertises must be usable as written.
 */
public class ToolContractAuditTest
{
    /** Parameter names that denote a count, a position or a delay: they must be JSON integers, never strings. */
    private static final Pattern NUMERIC_NAME = Pattern.compile(
            "max[A-Z]\\w*|timeout(Seconds)?|lineNumber|startLine|endLine|offset|length|limit|\\w*Index|hitCount");

    /** Words that look like tool names: a known verb followed by a capitalised word. */
    private static final Pattern TOOL_LIKE = Pattern.compile(
            "\\b(?:list|get|run|find|apply|create|delete|set|add|remove|open|step|evaluate|launch|stop|terminate|resume|select)[A-Z]\\w*\\b");

    /** Java method names quoted as examples of element names, not tool names. */
    private static final Set<String> JAVA_EXAMPLES = Set.of("getName", "setName", "getData");

    @Test
    public void numericParametersAreDeclaredAsIntegers() {
        List<String> violations = new ArrayList<>();
        for (Method method : toolMethods()) {
            for (Parameter parameter : method.getParameters()) {
                ToolParam param = parameter.getAnnotation(ToolParam.class);
                if (NUMERIC_NAME.matcher(param.name()).matches()
                        && (!param.type().equals("integer") || (parameter.getType() != Integer.class && parameter.getType() != int.class))) {
                    violations.add(toolName(method) + "." + param.name() + " is " + param.type() + " " + parameter.getType().getSimpleName());
                }
            }
        }
        assertEquals(List.of(), violations);
    }

    @Test
    public void descriptionsAreNotPlaceholders() {
        List<String> violations = new ArrayList<>();
        for (Method method : toolMethods()) {
            Tool tool = method.getAnnotation(Tool.class);
            if (tool.description().strip().length() < 20) violations.add(tool.name() + ": " + tool.description());
            for (Parameter parameter : method.getParameters()) {
                ToolParam param = parameter.getAnnotation(ToolParam.class);
                String bare = param.description().replaceAll("[^A-Za-z0-9]", "");
                if (param.description().strip().length() < 10 || bare.equalsIgnoreCase(param.name())) {
                    violations.add(tool.name() + "." + param.name() + ": " + param.description());
                }
            }
        }
        assertEquals(List.of(), violations);
    }

    @Test
    public void descriptionsOnlyReferenceExistingTools() {
        Set<String> tools = new TreeSet<>();
        toolMethods().forEach(method -> tools.add(toolName(method)));
        Set<String> unknown = new TreeSet<>();
        for (Method method : toolMethods()) {
            List<String> texts = new ArrayList<>(List.of(method.getAnnotation(Tool.class).description()));
            for (Parameter parameter : method.getParameters()) texts.add(parameter.getAnnotation(ToolParam.class).description());
            for (String text : texts) {
                Matcher matcher = TOOL_LIKE.matcher(text);
                while (matcher.find()) {
                    if (!tools.contains(matcher.group()) && !JAVA_EXAMPLES.contains(matcher.group())) {
                        unknown.add(toolName(method) + " -> " + matcher.group());
                    }
                }
            }
        }
        assertEquals(Set.of(), unknown);
    }

    private static List<Method> toolMethods() {
        List<Method> methods = new ArrayList<>();
        for (Class<?> server : McpServerBuiltins.BUILT_IN_MCP_SERVERS) {
            for (Method method : server.getMethods()) {
                if (method.isAnnotationPresent(Tool.class)) methods.add(method);
            }
        }
        assertEquals(90, methods.size(), "builtin tool count");
        return methods;
    }

    private static String toolName(Method method) {
        return method.getAnnotation(Tool.class).name();
    }
}

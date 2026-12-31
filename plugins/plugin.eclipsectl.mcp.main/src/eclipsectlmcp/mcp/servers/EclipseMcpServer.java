package eclipsectlmcp.mcp.servers;

import org.eclipse.e4.core.di.annotations.Creatable;

import eclipsectlmcp.mcp.annotations.McpServer;
import eclipsectlmcp.mcp.annotations.Tool;
import eclipsectlmcp.mcp.annotations.ToolParam;
import eclipsectlmcp.mcp.services.CodeAnalysisService;
import eclipsectlmcp.mcp.services.FileUtilityService;
import eclipsectlmcp.mcp.services.EclipseProblemService;
import eclipsectlmcp.mcp.services.EclipseSearchService;
import eclipsectlmcp.mcp.services.EditorService;
import eclipsectlmcp.mcp.services.QuickFixService;
import jakarta.inject.Inject;

@Creatable
@McpServer(name = "eclipse", description = "Java navigation (types, references, implementations, hierarchies), compilation errors and other Eclipse problems, Quick Fixes, file refresh and editor navigation.")
public class EclipseMcpServer
{
    @Inject
    private FileUtilityService codeEditingService;

    @Inject
    private CodeAnalysisService codeAnalysisService;

    @Inject
    private EclipseProblemService eclipseProblemService;

    @Inject
    private QuickFixService quickFixService;

    @Inject
    private EditorService editorService;

    @Tool(name="findType", description="Find workspace and library types whose simple name contains the text "
            + "or matches it as a camel case abbreviation (e.g. 'NPE' finds NullPointerException). Returns 'simple name - qualified name - path', one type per line, at most 500 types.", type="object", readOnly=true)
    public String findType(@ToolParam(name="name", description="Type name text (substring, case-sensitive), camel case abbreviation, or wildcard pattern with * and ?", required=true) String typeName)
    {
        return EclipseSearchService.openType(typeName);
    }

    @Tool(name="getCallHierarchy", description="Returns the callers of a method, over maxDepth levels, and the methods it calls directly, with their locations. "
            + "An overloaded method name without methodSignature is reported as an error listing the overloads.", type="object", readOnly=true)
    public String getCallHierarchy(
            @ToolParam(name="fullyQualifiedClassName", description="The fully qualified name of the class containing the method", required=true) String fullyQualifiedClassName,
            @ToolParam(name="methodName", description="The name of the method to analyze", required=true) String methodName,
            @ToolParam(name="methodSignature", description="Comma-separated parameter types selecting one overload, simple or qualified (e.g. 'String,int'; '()' for no parameters). Required if the method is overloaded", required=false) String methodSignature,
            @ToolParam(name="maxDepth", description="Number of caller levels: 1 (default) for the direct callers, at most 10", required=false, type="integer") Integer maxDepth)
    {
        return codeAnalysisService.getCallHierarchy(fullyQualifiedClassName, methodName, methodSignature, maxDepth);
    }

	@Tool(name="findReferences", description="Find all references (usages) of a Java element across the workspace or one project. This is essential for understanding the impact of changes before refactoring or modifying code. Returns locations with 1-based line numbers and code context; the search stops after 1000 references.", type="object", readOnly=true)
    public String findReferences(
            @ToolParam(name="elementType", description="The type of element to search for: 'type' (also 'class', 'interface', 'enum'), 'method', 'field', 'package' or 'constructor'", required=true) String elementType,
            @ToolParam(name="elementName", description="The name of the element. For types: fully qualified name (e.g., 'com.example.User'). For methods/fields: simple name (e.g., 'getName') or, for an exact result, qualified name (e.g., 'com.example.User.getName'). Add the parameter types to select one overload (e.g., 'com.example.User.setName(String)')", required=true) String elementName,
            @ToolParam(name="projectName", description="Optional project to search. When given, only this project is searched unless scope is 'workspace'.", required=false) String projectName,
            @ToolParam(name="scope", description="Search scope: 'project' (default when projectName is given, requires it) or 'workspace' (default otherwise)", required=false) String scope,
            @ToolParam(name="includeSubtypes", description="For type searches, also include references to the subtypes of the type. Defaults to false.", required=false, type="boolean") Boolean includeSubtypes)
    {
        return EclipseSearchService.findReferences(
            elementType,
            elementName,
            projectName,
            scope,
            includeSubtypes != null ? includeSubtypes : false
        );
    }

    @Tool(name="getProblems", description="Get the errors, warnings, infos and tasks that Eclipse reports for a file or folder, a project, or all open projects, errors first, each with its source line. "
            + "Lists only the errors by default, but always counts every severity. Use it after a build or an edit to check that the code compiles.", type="object", readOnly=true)
    public String getProblems(
            @ToolParam(name="projectName", description="Project to check, or the project containing filePath. Omit for all open projects", required=false) String projectName,
            @ToolParam(name="filePath", description="File or folder to check, relative to the project root or starting with /projectName/. Omit for the whole project", required=false) String filePath,
            @ToolParam(name="severity", description="Severity to list: 'error' (default), 'warning', 'info' (with the tasks) or 'all'", required=false) String severity,
            @ToolParam(name="maxResults", description="Maximum number of problems to list (default: 50, at most 500)", required=false, type="integer") Integer maxResults,
            @ToolParam(name="skipUnknownLocation", description="If true, leave out the problems without a line number (default: false)", required=false, type="boolean") Boolean skipUnknownLocation)
    {
        return eclipseProblemService.getProblems(projectName, filePath, severity, maxResults, Boolean.TRUE.equals(skipUnknownLocation));
    }

	@Tool(name="getQuickFixes", description="Get available Quick Fixes (marker resolutions) for problems in a file. This lists all the automatic fixes Eclipse can apply to resolve compilation errors, warnings, and other issues. "
			+ "Fixes are numbered per line, so a fix is applied with applyQuickFix and the same line number and index. Use this after identifying problems with getProblems.", type="object", readOnly=true)
    public String getQuickFixes(
    		@ToolParam(name="projectName", description="The name of the project containing the file. Optional if file path is unique across projects or starts with /projectName/", required=false) String projectName,
            @ToolParam(name="filePath", description="The path to the file relative to the project root (e.g., 'src/com/example/Main.java') or absolute path starting with /projectName/", required=true) String filePath,
            @ToolParam(name="lineNumber", description="Optional line number to filter problems at a specific line (1-based index)", required=false, type="integer") Integer lineNumber,
            @ToolParam(name="problemId", description="Optional problem (marker) ID shown in the getQuickFixes output, to filter a specific problem", required=false) String problemId)
    {
        return quickFixService.getQuickFixes(projectName, filePath, lineNumber, problemId);
    }

	@Tool(name="applyQuickFix", description="Apply a specific Quick Fix to resolve a problem. Use the line number and fix index from the 'getQuickFixes' output to identify which fix to apply. This will automatically modify the code to resolve the issue.", type="object")
    public String applyQuickFix(
    		@ToolParam(name="projectName", description="The name of the project containing the file. Optional if file path is unique across projects or starts with /projectName/", required=false) String projectName,
            @ToolParam(name="filePath", description="The path to the file relative to the project root (e.g., 'src/com/example/Main.java') or absolute path starting with /projectName/", required=true) String filePath,
            @ToolParam(name="lineNumber", description="The line number where the problem is located (1-based index)", required=true, type="integer") int lineNumber,
            @ToolParam(name="fixIndex", description="The index of the Quick Fix to apply at that line (1-based, from getQuickFixes output)", required=true, type="integer") int fixIndex)
    {
        return quickFixService.applyQuickFix(projectName, filePath, lineNumber, fixIndex);
    }

	@Tool(name="getTypeHierarchy", description="Get the type hierarchy (superclasses, subclasses, interfaces) of a Java class or interface. At most 500 subtypes are listed.", type="object", readOnly=true)
    public String getTypeHierarchy(
            @ToolParam(name="fullyQualifiedClassName", description="The fully qualified name of the class or interface (e.g., 'com.example.MyClass')", required=true) String fullyQualifiedClassName)
    {
        return EclipseSearchService.getTypeHierarchy(fullyQualifiedClassName);
    }

	@Tool(name="getImplementations", description="Find all implementations of an interface or abstract class/method. At most 500 are listed.", type="object", readOnly=true)
    public String getImplementations(
            @ToolParam(name="fullyQualifiedClassName", description="The fully qualified name of the interface or abstract class", required=true) String fullyQualifiedClassName,
            @ToolParam(name="methodName", description="Optional method name to find concrete implementations of a specific method", required=false) String methodName)
    {
        return EclipseSearchService.getImplementations(fullyQualifiedClassName, methodName);
    }

	@Tool(name="refresh", description="Refresh Eclipse files or directories from the file system, including files created, changed or deleted outside Eclipse. "
			+ "A path that exists neither in the workspace nor on disk is reported as an error.", type="object", destructive=false, idempotent=true)
    public String refresh(
    		@ToolParam(name="path", description="Comma-separated paths of files or directories: relative to a project root (searched in every open project), absolute starting with /projectName/, or native absolute paths", required=true) String path)
    {
        return codeEditingService.refresh(path);
    }

	@Tool(name="refreshAndSave", description="Refresh files from disk and save them in Eclipse, triggering configured save actions (format on save, organize imports, etc.). Use this after modifying files externally to apply Eclipse formatting preferences automatically. "
			+ "A file that is not found or cannot be saved is reported as an error.", type="object")
    public String refreshAndSave(
    		@ToolParam(name="paths", description="Comma-separated list of file paths relative to a project root, or absolute starting with /projectName/", required=true) String paths)
    {
        return codeEditingService.refreshAndSave(paths);
    }

	@Tool(name="openFile", description="Open a file in the Eclipse editor, optionally navigating to a specific line.", type="object", destructive=false, idempotent=true)
    public String openFile(
    		@ToolParam(name="filePath", description="File path relative to project root (e.g., 'src/Main.java') or absolute path starting with /ProjectName/", required=true) String filePath,
        @ToolParam(name="lineNumber", description="Line number to navigate to (1-based). Optional; values below 1 are ignored and a line past the end of the file selects the last line.", required=false, type="integer") Integer lineNumber,
    		@ToolParam(name="projectName", description="Project name to help resolve relative paths. Optional.", required=false) String projectName)
    {
        return editorService.openFile(filePath, lineNumber, projectName);
    }

}

package eclipsectlmcp.mcp.servers;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.e4.core.di.annotations.Creatable;

import eclipsectlmcp.mcp.annotations.McpServer;
import eclipsectlmcp.mcp.annotations.Tool;
import eclipsectlmcp.mcp.annotations.ToolParam;
import eclipsectlmcp.mcp.services.CodeAnalysisService;
import eclipsectlmcp.mcp.services.FileCreationService;
import eclipsectlmcp.mcp.services.SourceEditingService;
import eclipsectlmcp.mcp.services.ConsoleService;
import eclipsectlmcp.mcp.services.EditorService;
import eclipsectlmcp.mcp.services.JavaDocService;
import eclipsectlmcp.mcp.services.JUnitSessionService;
import eclipsectlmcp.mcp.services.MavenService;
import eclipsectlmcp.mcp.services.ProjectService;
import eclipsectlmcp.mcp.services.WorkspaceStateService;
import eclipsectlmcp.mcp.services.WorkspaceBuildService;
import eclipsectlmcp.mcp.services.ResourceService;
import eclipsectlmcp.mcp.services.SearchReplaceService;
import eclipsectlmcp.mcp.services.SearchService;
import eclipsectlmcp.mcp.services.UnitTestService;
import jakarta.inject.Inject;

@Creatable
@McpServer(name = "eclipse-ide")
public class EclipseIntegrationsMcpServer
{
    @Inject
    private JavaDocService javaDocService;

    @Inject
    private ProjectService projectService;

    @Inject
    private ResourceService resourceService;

    @Inject
    private SearchService searchService;

    @Inject
    private SearchReplaceService searchReplaceService;

    @Inject
    private EditorService editorService;

    @Inject
    private ConsoleService consoleService;

    @Inject
    private SourceEditingService codeEditingService;

    @Inject
    private UnitTestService unitTestService;

    @Inject
    private JUnitSessionService junitSessionService;

    @Inject
    private MavenService mavenService;

    @Inject
    private CodeAnalysisService codeAnalysisService;

    @Inject
    private FileCreationService fileCreationService;

    @Tool(name = "formatCode", description = "Formats code according to the current Eclipse formatter settings.", type = "object", readOnly = true)
    public String formatCode(
            @ToolParam(name = "code", description = "The code to be formatted", required = true) String code,
            @ToolParam(name = "projectName", description = "Optional project name to use project-specific formatter settings", required = false) String projectName)
    {
        return codeEditingService.formatCode(code, projectName);
    }

    @Tool(name = "getJavaDoc", description = "Get the JavaDoc of a type and its members, from the source or the attached Javadoc (which may be fetched from a remote location). "
            + "For example, a class B declared as a member type of a class A in package x.y has the fully qualified name \"x.y.A.B\". "
            + "A type that is not found in any open Java project is reported as an error.", type = "object", readOnly = true, openWorld = true)
    public String getJavaDoc(
            @ToolParam(name = "fullyQualifiedName", description = "The fully qualified name of the type (e.g. 'java.util.List' or 'x.y.A.B')", required = true) String fullyQualifiedClassName)
    {
        return javaDocService.getJavaDoc(fullyQualifiedClassName);
    }

    @Tool(name = "getSource", description = "Read a Java class or one declared method from workspace or attached source. Use Class:: to list declared members and signatures. For binary classes without source, use Enhanced Class Decompiler with the engine configured in Eclipse (requires ECD).", type = "object", readOnly = true)
    public String getSource(
            @ToolParam(name = "fullyQualifiedClassName", description = "Fully qualified class name, optionally followed by :: to list members, ::method for a unique method, ::method/0 for a method with no parameters, or ::method/Type1,Type2 to select a signature.", required = true) String fullyQualifiedClassName)
    {
        return javaDocService.getSource(fullyQualifiedClassName);
    }

    @Tool(name = "getProjectProperties", description = "Retrieves the properties and configuration of a specified project.", type = "object", readOnly = true)
    public String getProjectProperties(
            @ToolParam(name = "projectName", description = "The name of the project to analyze", required = true) String projectName)
    {
        return projectService.getProjectProperties(projectName);
    }

    @Tool(name = "getProjectLayout", description = "Get the file and folder structure of a specified project in a hierarchical format suitable for LLM processing.", type = "object", readOnly = true)
    public String getProjectLayout(
            @ToolParam(name = "projectName", description = "The name of the project to analyze", required = true) String projectName)
    {
        return projectService.getProjectLayout(projectName);
    }

    @Tool(name = "readProjectResource", description = "Read the content of a text resource from a specified project.", type = "object", readOnly = true)
    public String readProjectResource(
            @ToolParam(name = "projectName", description = "The name of the project containing the resource", required = true) String projectName,
            @ToolParam(name = "resourcePath", description = "The path to the resource relative to the project root, or absolute starting with /projectName/", required = true) String resourcePath)
    {
        return resourceService.readProjectResource(projectName, resourcePath);
    }

    @Tool(name = "listProjects", description = "List all available projects in the workspace with their detected natures (Java, C/C++, etc.).", type = "object", readOnly = true)
    public String listProjects()
    {
        return projectService.listProjects();
    }

    @Tool(name = "createJavaProject", description = "Create and open a new Java project using Eclipse JDT. Requires a nonexistent target and an existing parent directory. Uses the configured default JRE unless javaVersion is supplied; never downloads a JDK or overwrites files. Optional JUnit 5 uses test -> bin-test.", type = "object", destructive = false)
    public String createJavaProject(
            @ToolParam(name = "projectPath", description = "Absolute project path on a supported filesystem; target must not exist", required = true) String projectPath,
            @ToolParam(name = "projectName", description = "Optional project name, defaults to directory name", required = false) String projectName,
            @ToolParam(name = "javaVersion", description = "Optional Java feature version (8 or newer); requires a compatible installed JRE", required = false, type = "integer") Integer javaVersion,
            @ToolParam(name = "junitVersion", description = "Optional JUnit version: 5; omitted means no tests or dependency", required = false) String junitVersion)
    {
        return projectService.createJavaProject(projectPath, projectName, javaVersion, junitVersion);
    }
    @Tool(name = "importProject", description = "Import a project from a directory into the Eclipse workspace. Automatically detects project type (Eclipse project with .project file, Maven project with pom.xml, or generic project).", type = "object", destructive = false, openWorld = true)
    public String importProject(
            @ToolParam(name = "projectPath", description = "The absolute path to the project directory to import", required = true) String projectPath,
            @ToolParam(name = "projectName", description = "Optional custom name for the project. If not specified, uses the directory name.", required = false) String projectName)
    {
        return projectService.importProject(projectPath, projectName);
    }

    @Tool(name = "getCurrentlyOpenedFile", description = "Gets information about the currently active file in the Eclipse editor.", type = "object", readOnly = true)
    public String getCurrentlyOpenedFile()
    {
        return editorService.getCurrentlyOpenedFileContent();
    }

    @Tool(name = "getEditorSelection", description = "Gets the currently selected text or lines in the active editor.", type = "object", readOnly = true)
    public String getEditorSelection()
    {
        return editorService.getEditorSelection();
    }

    @Tool(name = "getConsoleOutput", description = "Retrieves the recent output from Eclipse console(s).", type = "object", readOnly = true)
    public String getConsoleOutput(
            @ToolParam(name = "consoleName", description = "Optional text contained in the names of the consoles to retrieve; no matching console is an error. Leave empty for the most recent console (or all consoles with includeAllConsoles)", required = false) String consoleName,
            @ToolParam(name = "maxLines", description = "Maximum number of recent lines to retrieve per console (default: 100)", required = false, type = "integer") Integer maxLines,
            @ToolParam(name = "includeAllConsoles", description = "Whether to include output from all available consoles (default: false)", required = false, type="boolean") Boolean includeAllConsoles)
    {
        return consoleService.getConsoleOutput(consoleName,
                maxLines, includeAllConsoles);
    }

    // Unit Test Service Tools

    @Tool(name = "listTestSessions", description = "List recent JUnit sessions from Eclipse's test history, newest first, with IDs, states, and test counts.", readOnly = true)
    public String listTestSessions(
            @ToolParam(name = "limit", description = "Maximum number of JUnit sessions to show. Default: 10.", required = false, type = "integer") Integer limit) {
        return junitSessionService.listTestSessions(limit);
    }

    @Tool(name = "getTestSession", description = "Get one JUnit session's test counts and the names and stack traces of its failures and errors.", readOnly = true)
    public String getTestSession(
            @ToolParam(name = "sessionId", description = "Session ID from listTestSessions, or the launch ID for a JUnit execution.", required = true) String sessionId,
            @ToolParam(name = "maxFailures", description = "Maximum number of failures and errors to show with traces. Default: 20.", required = false, type = "integer") Integer maxFailures) {
        return junitSessionService.getTestSession(sessionId, maxFailures);
    }

    @Tool(name = "runAllTests", description = "Runs all tests in the workspace or in a specified project if projectName is provided.", type = "object", destructive = false, openWorld = true)
    public String runAllTests(
            @ToolParam(name = "projectName", description = "Optional project name to run tests from. If not specified, runs tests from all projects in the workspace.", required = false) String projectName,
            @ToolParam(name = "timeout", description = "Maximum time in seconds to wait for each test launch (default: 60; 0 or less uses the default). A timeout is reported as an error", required = false, type = "integer") Integer timeout)
    {
        return unitTestService.runAllTests(projectName, timeout);
    }

    @Tool(name = "runPackageTests", description = "Runs the tests of a package, in every source folder that declares it (e.g. src/main/java and src/test/java), and returns the results. As in Eclipse, a JUnit 5 package run also includes the subpackages.", type = "object", destructive = false, openWorld = true)
    public String runPackageTests(
            @ToolParam(name = "projectName", description = "Optional project containing the tests. If not specified, the open Java projects of the workspace are searched and an ambiguous match is reported.", required = false) String projectName,
            @ToolParam(name = "packageName", description = "The fully qualified package name containing the tests", required = true) String packageName,
            @ToolParam(name = "timeout", description = "Maximum time in seconds to wait for each test launch (default: 60; 0 or less uses the default). A timeout is reported as an error", required = false, type = "integer") Integer timeout,
            @ToolParam(name = "type", description = "Test framework: 'auto' (default, detected from annotations and imports), 'junit4', 'junit5' or 'testng'. TestNG runs include the classes and methods required by dependsOnGroups and dependsOnMethods, transitively.", required = false) String type,
            @ToolParam(name = "debug", description = "Launch in debug mode so breakpoints suspend the tests (default: false)", required = false, type = "boolean") Boolean debug)
    {
        return unitTestService.runPackageTests(projectName, packageName,
                timeout, type, debug);
    }

    @Tool(name = "runClassTests", description = "Runs tests for a class (or several comma-separated TestNG classes) and returns the results.", type = "object", destructive = false, openWorld = true)
    public String runClassTests(
            @ToolParam(name = "projectName", description = "Optional project containing the tests. If not specified, the open Java projects of the workspace are searched and an ambiguous match is reported.", required = false) String projectName,
            @ToolParam(name = "className", description = "Simple or fully qualified name of the test class (e.g. FooTest or com.example.FooTest); several comma-separated classes for TestNG", required = true) String className,
            @ToolParam(name = "timeout", description = "Maximum time in seconds to wait for each test launch (default: 60; 0 or less uses the default). A timeout is reported as an error", required = false, type = "integer") Integer timeout,
            @ToolParam(name = "type", description = "Test framework: 'auto' (default, detected from annotations and imports), 'junit4', 'junit5' or 'testng'. TestNG runs include the classes and methods required by dependsOnGroups and dependsOnMethods, transitively.", required = false) String type,
            @ToolParam(name = "debug", description = "Launch in debug mode so breakpoints suspend the tests (default: false)", required = false, type = "boolean") Boolean debug)
    {
        return unitTestService.runClassTests(projectName, className,
                timeout, type, debug);
    }

    @Tool(name = "runTestMethod", description = "Runs a specific test method and returns the results.", type = "object", destructive = false, openWorld = true)
    public String runTestMethod(
            @ToolParam(name = "projectName", description = "Optional project containing the tests. If not specified, the open Java projects of the workspace are searched and an ambiguous match is reported.", required = false) String projectName,
            @ToolParam(name = "className", description = "Simple or fully qualified name of the test class (e.g. FooTest or com.example.FooTest)", required = true) String className,
            @ToolParam(name = "methodName", description = "The name of the test method to run. For an overloaded method, add its parameter types (simple or qualified names), e.g. check(int) or check(String, int).", required = true) String methodName,
            @ToolParam(name = "timeout", description = "Maximum time in seconds to wait for each test launch (default: 60; 0 or less uses the default). A timeout is reported as an error", required = false, type = "integer") Integer timeout,
            @ToolParam(name = "type", description = "Test framework: 'auto' (default, detected from annotations and imports), 'junit4', 'junit5' or 'testng'. TestNG runs include the classes and methods required by dependsOnGroups and dependsOnMethods, transitively.", required = false) String type,
            @ToolParam(name = "debug", description = "Launch in debug mode so breakpoints suspend the tests (default: false)", required = false, type = "boolean") Boolean debug)
    {
        return unitTestService.runTestMethod(projectName, className, methodName,
                timeout, type, debug);
    }

    @Tool(name = "findTestClasses", description = "Finds all test classes in a project.", type = "object", readOnly = true)
    public String findTestClasses(
            @ToolParam(name = "projectName", description = "The name of the project to search", required = true) String projectName)
    {
        return unitTestService.findTestClasses(projectName);
    }

    // Maven Service Tools

    @Tool(name = "runMavenBuild", description = "Runs Maven goals on a project with the embedded M2E Maven and waits for the result. "
            + "Returns the outcome (SUCCESS or FAILED), duration, per-project results and the relevant errors; failures, "
            + "cancellations and timeouts are reported as errors. Maven builds run one at a time; the full output is in the "
            + "\"Maven Console\" (getConsoleOutput).", type = "object", openWorld = true)
    public String runMavenBuild(
            @ToolParam(name = "projectName", description = "The name of the project to build", required = true) String projectName,
            @ToolParam(name = "goals", description = "The Maven goals to execute (e.g., \"clean install\")", required = true) String goals,
            @ToolParam(name = "profiles", description = "Optional comma-separated Maven profiles to activate", required = false) String profiles,
            @ToolParam(name = "timeout", description = "Maximum time in seconds to wait for the build, including the wait for another Maven build "
                    + "(0 for no timeout; default: 0, bounded by the global tool timeout). On expiry the build is cancelled.",
                    required = false, type = "integer") Integer timeout)
    {
        return mavenService.runMavenBuild(projectName, goals, profiles, timeout);
    }

    @Tool(name = "getEffectivePom", description = "Gets the effective POM for a Maven project.", type = "object", readOnly = true, openWorld = true)
    public String getEffectivePom(
            @ToolParam(name = "projectName", description = "The name of the Maven project", required = true) String projectName)
    {
        return mavenService.getEffectivePom(projectName);
    }

    @Tool(name = "listMavenProjects", description = "Lists all available Maven projects in the workspace.", type = "object", readOnly = true)
    public String listMavenProjects()
    {
        return mavenService.listMavenProjects();
    }

    @Tool(name = "getProjectDependencies", description = "Gets Maven project dependencies.", type = "object", readOnly = true, openWorld = true)
    public String getProjectDependencies(
            @ToolParam(name = "projectName", description = "The name of the Maven project", required = true) String projectName)
    {
        return mavenService.getProjectDependencies(projectName);
    }

    // Search Service Tools

    @Tool(name = "fileSearch", description = "Searches for a plain substring in workspace files using Eclipse's text search engine. The search stops after 1000 matching lines.", type = "object", readOnly = true)
    public String fileSearch(
            @ToolParam(name = "containingText", description = "Text that must be contained in a line (plain substring, not regex)", required = true) String containingText,
            @ToolParam(name = "fileNamePatterns", description = "Optional file name patterns. Accepts either an array (e.g. [\"*.java\", \"*.xml\"]) or a string (e.g. \"*.java,*.xml\"). If omitted, all files are searched.", required = false, type = "string|array") Object fileNamePatterns)
    {
        String[] patterns = normalizeFileNamePatterns(fileNamePatterns);
        return SearchService.formatSearchResults(searchService.fileSearch(containingText, patterns), containingText);
    }

    @Tool(name = "fileSearchRegExp", description = "Searches workspace files using a Java regular expression via Eclipse's text search engine. The search stops after 1000 matching lines.", type = "object", readOnly = true)
    public String fileSearchRegExp(
            @ToolParam(name = "pattern", description = "Java regular expression", required = true) String pattern,
            @ToolParam(name = "fileNamePatterns", description = "Optional file name patterns. Accepts either an array (e.g. [\"*.java\", \"*.xml\"]) or a string (e.g. \"*.java,*.xml\"). If omitted, all files are searched.", required = false, type = "string|array") Object fileNamePatterns)
    {
        String[] patterns = normalizeFileNamePatterns(fileNamePatterns);
        return SearchService.formatSearchResults(searchService.fileSearchRegExp(pattern, patterns), pattern);
    }

    @Tool(name = "findFiles", description = "Finds workspace files matching the given glob patterns.", type = "object", readOnly = true)
    public String findFiles(
            @ToolParam(name = "fileNamePatterns", description = "Glob patterns. Accepts either an array (e.g. [\"*.java\", \"pom.xml\"]) or a string (e.g. \"*.java, pom.xml\"). If omitted, defaults to '*'", required = false, type = "string|array") Object fileNamePatterns,
            @ToolParam(name = "maxResults", description = "Maximum number of results to return (default: 200; 0 or less uses the default)", required = false, type = "integer") Integer maxResults)
    {
        String[] patterns = normalizeFileNamePatterns(fileNamePatterns);
        int limit = maxResults != null ? maxResults : 0;
        List<String> files = resourceService.findFiles(patterns, limit);

        if (files.isEmpty())
        {
            return "No files found";
        }

        StringBuilder sb = new StringBuilder();
        sb.append("Found ").append(files.size()).append(" file");
        if (files.size() != 1)
        {
            sb.append("s");
        }
        sb.append(":\n\n");

        for (String file : files)
        {
            sb.append(file).append("\n");
        }

        return sb.toString();
    }

    private static String[] normalizeFileNamePatterns(Object fileNamePatterns)
    {
        if (fileNamePatterns == null)
        {
            return new String[0];
        }

        if (fileNamePatterns instanceof String[])
        {
            return (String[]) fileNamePatterns;
        }

        if (fileNamePatterns instanceof List)
        {
            @SuppressWarnings("rawtypes")
            List list = (List) fileNamePatterns;
            List<String> out = new ArrayList<>();
            for (Object o : list)
            {
                if (o != null)
                {
                    String s = String.valueOf(o).trim();
                    if (!s.isEmpty())
                    {
                        out.add(s);
                    }
                }
            }
            return out.toArray(String[]::new);
        }

        if (fileNamePatterns instanceof String)
        {
            String s = ((String) fileNamePatterns).trim();
            if (s.isEmpty())
            {
                return new String[0];
            }

            // allow comma-separated patterns: "*.java, *.xml, test.http"
            return s.split("\\s*,\\s*");
        }

        // Fallback: accept any scalar and treat it as a single pattern
        String s = String.valueOf(fileNamePatterns).trim();
        return s.isEmpty() ? new String[0] : new String[] { s };
    }

    @Tool(name = "getMethodCallHierarchy",
          description = "Retrieves the call hierarchy for a specified method, showing which methods call this method (callers) and which methods this method calls (callees). "
                  + "An unknown type or method, or an overloaded method name without methodSignature, is reported as an error.",
          type = "object", readOnly = true)
    public String getMethodCallHierarchy(
            @ToolParam(name = "fullyQualifiedClassName", description = "The fully qualified name of the class containing the method", required = true) String fullyQualifiedClassName,
            @ToolParam(name = "methodName", description = "The name of the method to analyze", required = true) String methodName,
            @ToolParam(name = "methodSignature", description = "Comma-separated parameter types selecting one overload, simple or qualified (e.g. 'String,int'; '()' for no parameters). Required if the method is overloaded", required = false) String methodSignature,
            @ToolParam(name = "maxDepth", description = "Maximum depth of the call hierarchy to retrieve (default: 3; values below 1 use the default)", required = false, type="integer") Integer maxDepth)
    {
        return codeAnalysisService.getMethodCallHierarchy(fullyQualifiedClassName, methodName, methodSignature, maxDepth);
    }

    @Tool(name = "getCompilationErrors",
          description = "Retrieves compilation errors and problems from the workspace or a specific project. Can filter by severity level.",
          type = "object", readOnly = true)
    public String getCompilationErrors(
            @ToolParam(name = "projectName", description = "The name of the project to check (optional, if not specified checks all projects)", required = false) String projectName,
            @ToolParam(name = "severity", description = "Filter by severity level, case-insensitive: 'ERROR', 'WARNING', 'INFO' or 'ALL' (default: 'ALL')", required = false) String severity,
            @ToolParam(name = "maxResults", description = "Maximum number of problems to return (default: 50; values below 1 use the default)", required = false, type = "integer") Integer maxResults)
    {
        return codeAnalysisService.getCompilationErrors(projectName, severity, maxResults);
    }

    // Workspace Info

    @Inject
    private WorkspaceBuildService workspaceBuildService;

    @Tool(name = "buildProjects", description = "Run an Eclipse incremental or full build and wait for completion. Builds requested projects and their dependencies, plus dependent projects by default. Returns per-project error/warning counts and problem locations. Timeout includes scheduling wait and requests cancellation; incomplete builds are errors. Compiles saved resources, not unsaved editor changes.", type = "object", destructive = false, idempotent = true)
    public String buildProjects(
            @ToolParam(name = "projectNames", description = "Comma-separated project names; omitted builds all open projects", required = false) String projectNames,
            @ToolParam(name = "buildKind", description = "incremental (default) or full", required = false) String buildKind,
            @ToolParam(name = "includeDependents", description = "Also build projects transitively referencing the requested projects (default: true)", required = false, type = "boolean") Boolean includeDependents,
            @ToolParam(name = "timeoutSeconds", description = "Maximum wait including scheduling, from 1 to 3600 seconds (default: 120)", required = false, type = "integer") Integer timeoutSeconds,
            @ToolParam(name = "maxProblems", description = "Maximum problem details, from 1 to 500 (default: 100); totals are always complete", required = false, type = "integer") Integer maxProblems) {
        return workspaceBuildService.buildProjects(projectNames, buildKind, includeDependents, timeoutSeconds, maxProblems);
    }

    @Inject
    private WorkspaceStateService workspaceStateService;

    @Tool(name = "getWorkspaceState", description = "Read workspace and auto/manual build job state. Includes running/waiting jobs and delayed builds; excludes unrelated sleeping maintenance jobs. Does not start a build.", type = "object", readOnly = true)
    public String getWorkspaceState() {
        return workspaceStateService.getWorkspaceState();
    }
    @Tool(name = "getWorkspaceInfo",
          description = "Gets workspace information including location, project counts, Java version, and Eclipse product info.",
          type = "object", readOnly = true)
    public String getWorkspaceInfo()
    {
        return projectService.getWorkspaceInfo();
    }

    // Editor Tools

    @Tool(name = "getOpenEditors",
          description = "Lists all open editors in Eclipse, marking the active editor with *. Shows file paths and modified (unsaved) status.",
          type = "object", readOnly = true)
    public String getOpenEditors()
    {
        return editorService.getOpenEditors();
    }

    @Tool(name = "createDirectories",
          description = "Creates a directory (and any missing parent directories) within a project. Useful for creating package structures or resource folders.",
          type = "object", destructive = false, idempotent = true)
    public String createDirectories(
            @ToolParam(name = "projectName", description = "The name of the project where directories will be created", required = true) String projectName,
            @ToolParam(name = "directoryPath", description = "The directory path relative to the project root (e.g., 'src/com/example/newpackage')", required = true) String directoryPath)
    {
        return fileCreationService.createDirectories(projectName, directoryPath);
    }

    @Tool(name = "searchAndReplace",
          description = "Replaces every occurrence of a plain text string in workspace files (all open projects, or one project). "
                  + "Every matched file is checked before anything is written: files with unsaved editor changes, unrefreshed external changes, "
                  + "read-only files and text the file charset cannot encode refuse the whole call. Writes keep Eclipse local history and preserve "
                  + "charset, BOM and line endings; derived resources are never modified. Reports matches and replacements per file; "
                  + "a write failure is reported per file as a partial failure. Use preview=true to get the diff and a one-use previewId "
                  + "(15 minutes), then repeat the call with the same arguments and previewId to apply exactly the previewed changes "
                  + "(refused if a previewed file changed).",
          type = "object")
    public String searchAndReplace(
            @ToolParam(name = "containingText", description = "The text to search for (plain substring, not regex)", required = true) String containingText,
            @ToolParam(name = "replacementText", description = "The replacement text", required = true) String replacementText,
            @ToolParam(name = "fileNamePatterns", description = "Optional file name patterns. Accepts either an array (e.g. [\"*.java\", \"*.xml\"]) or a string (e.g. \"*.java,*.xml\"). If omitted, all files are searched.", required = false, type = "string|array") Object fileNamePatterns,
            @ToolParam(name = "projectName", description = "Optional project to limit the search to (default: all open projects)", required = false) String projectName,
            @ToolParam(name = "preview", description = "If true, writes nothing and returns per-file counts, the unified diff and a one-use previewId (default: false)", required = false, type = "boolean") Boolean preview,
            @ToolParam(name = "previewId", description = "Optional previewId returned by preview=true: applies exactly the previewed changes. The other arguments must be identical to the preview call", required = false) String previewId)
    {
        String[] patterns = normalizeFileNamePatterns(fileNamePatterns);
        return searchReplaceService.searchAndReplace(containingText, replacementText, patterns, projectName, preview, previewId);
    }
}

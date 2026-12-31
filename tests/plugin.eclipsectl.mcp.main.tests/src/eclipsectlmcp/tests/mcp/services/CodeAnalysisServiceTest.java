
package eclipsectlmcp.tests.mcp.services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;

import org.eclipse.core.resources.ICommand;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IMarker;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.IncrementalProjectBuilder;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.ILog;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.Path;
import org.eclipse.e4.core.contexts.ContextInjectionFactory;
import org.eclipse.e4.core.contexts.EclipseContextFactory;
import org.eclipse.e4.core.contexts.IEclipseContext;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.launching.JavaRuntime;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.osgi.framework.BundleContext;
import org.osgi.framework.FrameworkUtil;
import org.osgi.util.tracker.ServiceTracker;

import eclipsectlmcp.Activator;
import eclipsectlmcp.mcp.ToolExecution;
import eclipsectlmcp.mcp.services.CodeAnalysisService;
import eclipsectlmcp.mcp.services.EclipseProblemService;

public class CodeAnalysisServiceTest {

    private static final String TEST_PROJECT_NAME = "CodeAnalysisTestProject";
    private IProject project;
    private IJavaProject javaProject;
    private CodeAnalysisService service;
    private EclipseProblemService problems;
    private NullProgressMonitor monitor = new NullProgressMonitor();
    
    @BeforeEach
    public void beforeEach() throws CoreException, IOException, InterruptedException {
        // Get workspace through OSGi service tracker
        BundleContext bundleContext = FrameworkUtil.getBundle(CodeAnalysisServiceTest.class).getBundleContext();
        ServiceTracker<IWorkspace, IWorkspace> workspaceTracker = new ServiceTracker<>(bundleContext, IWorkspace.class, null);
        
        workspaceTracker.open();
        IWorkspace workspace = workspaceTracker.getService();
        IWorkspaceRoot root = workspace.getRoot();
        
        // Delete the project if it exists
        project = root.getProject(TEST_PROJECT_NAME);
        if (project.exists()) {
            project.delete(true, true, monitor);
        }
        
        // Create a test project
        project = root.getProject(TEST_PROJECT_NAME);
        IProjectDescription desc = project.getWorkspace().newProjectDescription(project.getName());
        desc.setNatureIds(new String[] {JavaCore.NATURE_ID}); // set Java nature
        project.create(desc, monitor);
        project.open(monitor);

        // A nature given at creation does not add its builder, and problems come from the builder
        IProjectDescription built = project.getDescription();
        ICommand javaBuilder = built.newCommand();
        javaBuilder.setBuilderName(JavaCore.BUILDER_ID);
        built.setBuildSpec(new ICommand[] {javaBuilder});
        project.setDescription(built, monitor);

        // Set up Java project
        javaProject = JavaCore.create(project);
        
        // Create output folder (bin)
        IFolder binFolder = project.getFolder("bin");
        if (!binFolder.exists()) {
            binFolder.create(true, true, monitor);
        }
        
        // Set output location
        javaProject.setOutputLocation(binFolder.getFullPath(), monitor);
        
        // Create source folder
        IFolder srcFolder = project.getFolder("src");
        if (!srcFolder.exists()) {
            srcFolder.create(IResource.NONE, true, monitor);
        }
        
        // Set classpath with source folder and JRE
        javaProject.setRawClasspath(
                new org.eclipse.jdt.core.IClasspathEntry[] {
                        JavaCore.newSourceEntry(project.getFullPath().append("src")),
                        JavaRuntime.getDefaultJREContainerEntry()
                }, 
                monitor);
        
        // Create package structure
        createPackageStructure();
        
        // Create test classes
        createTestClasses();
        
        // Force a full build of the project
        project.build(IncrementalProjectBuilder.FULL_BUILD, monitor);
        
        // Wait a moment for the build to complete and for Eclipse to process markers
        Thread.sleep(1000);
        
        // Initialize service with DI context
        IEclipseContext context = EclipseContextFactory.create();
        context.set(ILog.class, Activator.getDefault().getLog());
        service = ContextInjectionFactory.make(CodeAnalysisService.class, context);
        problems = ContextInjectionFactory.make(EclipseProblemService.class, context);
    }
    
    @AfterEach
    public void afterEach() throws CoreException, InterruptedException {
        // Clean up the test project
        if (project != null && project.exists()) {
            // Refresh the project to ensure all resources are synchronized
            project.refreshLocal(IResource.DEPTH_INFINITE, monitor);

            // Wait a bit to ensure all streams are released
            Thread.sleep(500);

            // Force delete with both flags set to true
            project.delete(IResource.FORCE | IResource.ALWAYS_DELETE_PROJECT_CONTENT, monitor);
        }
    }
    
    @Test
    public void callHierarchyListsTheDirectCallersAndCallees() throws CoreException {
        String result = service.getCallHierarchy("com.example.Callee", "calleeMethod", "", null);
        String[] parts = result.split("\n\n");
        assertEquals(3, parts.length, result);
        assertTrue(parts[0].contains("calleeMethod"), result);
        assertTrue(parts[1].startsWith("Callers: 1\n"), result);
        assertTrue(parts[1].contains("callerMethod"), result);
        assertTrue(parts[2].startsWith("Methods called: 1\n") && parts[2].contains("println"), result);

        String unused = service.getCallHierarchy("com.example.Caller", "callerMethod", null, 1);
        assertTrue(unused.contains("Callers: none found"), unused);
        assertTrue(unused.contains("calleeMethod"), unused);
    }

    @Test
    public void callHierarchyFollowsTheCallersUpToTheRequestedDepthAndStopsAtRecursion() throws CoreException {
        createFile("src/com/example/Outer.java", """
                package com.example;
                public class Outer {
                    public void outerMethod() { new Caller().callerMethod(); }
                    public void first(int n) { if (n > 0) second(n - 1); }
                    public void second(int n) { first(n); }
                }
                """);
        assertFalse(service.getCallHierarchy("com.example.Callee", "calleeMethod", null, 1).contains("outerMethod"));
        String two = service.getCallHierarchy("com.example.Callee", "calleeMethod", null, 2);
        assertTrue(two.contains("Callers (up to 2 levels): 2\n"), two);
        assertTrue(two.indexOf("callerMethod") < two.indexOf("outerMethod"), two);

        String recursive = service.getCallHierarchy("com.example.Outer", "first", null, 10);
        assertTrue(recursive.contains("Callers (up to 10 levels): 2\n"), recursive);
    }

    @Test
    public void callHierarchyReportsUnknownElements() throws Exception {
        for (String[] target : new String[][] {{"com.example.Missing", "run"}, {"com.example.Caller", "missing"}}) {
            var result = ToolExecution.capture(() -> service.getCallHierarchy(target[0], target[1], null, 3));
            assertTrue(result.isError());
            assertTrue(result.value().toString().contains("not found"), result.value().toString());
        }
    }

    @Test
    public void problemsAreReadPerProjectFileAndFolder() throws CoreException {
        createClassWithErrors();
        createClassWithWarnings();
        project.build(IncrementalProjectBuilder.FULL_BUILD, monitor);
        int errors = 0;
        for (IMarker marker : project.findMarkers(IMarker.PROBLEM, true, IResource.DEPTH_INFINITE)) {
            if (marker.getAttribute(IMarker.SEVERITY, -1) == IMarker.SEVERITY_ERROR) errors++;
        }
        assertEquals(1, errors);

        // Each marker is counted once, and the errors are the default.
        String inProject = problems.getProblems(TEST_PROJECT_NAME, null, null, null, false);
        assertTrue(inProject.startsWith("Problems in /" + TEST_PROJECT_NAME + ": 1 errors, "), inProject);
        assertEquals(1, inProject.split("ERROR /", -1).length - 1, inProject);
        assertTrue(inProject.contains("ERROR /" + TEST_PROJECT_NAME + "/src/com/example/ErrorClass.java:6 - undefinedVariable"), inProject);
        assertTrue(inProject.contains("\n    > System.out.println(undefinedVariable);\n"), inProject);
        assertFalse(inProject.contains("WARNING /"), inProject);

        String inFile = problems.getProblems(TEST_PROJECT_NAME, "src/com/example/WarningClass.java", "error", 5, false);
        assertTrue(inFile.contains(": 0 errors, ") && inFile.endsWith("No problem matches severity 'error'."), inFile);
        String warnings = problems.getProblems(null, "/" + TEST_PROJECT_NAME + "/src/com/example/WarningClass.java", "WARNING", 5, false);
        assertTrue(warnings.contains("WARNING /" + TEST_PROJECT_NAME + "/src/com/example/WarningClass.java:6 - "), warnings);
        String inFolder = problems.getProblems(TEST_PROJECT_NAME, "src/com", "all", 1, false);
        assertTrue(inFolder.contains("Showing 1 of ") && inFolder.contains("ERROR /"), inFolder);
        assertTrue(problems.getProblems(null, null, null, 500, true).contains("ErrorClass.java:6"));
    }

    @Test
    public void unknownProblemScopesAreErrors() throws Exception {
        assertProblemError("Error: File not found in project '" + TEST_PROJECT_NAME + "': src/Missing.java", TEST_PROJECT_NAME, "src/Missing.java", null);
        assertProblemError("Error: Project 'NoSuchProject4711' not found.", "NoSuchProject4711", null, null);
        assertProblemError("Error: Unknown severity 'fatal'. Use 'error', 'warning', 'info' or 'all'.", null, null, "fatal");
        project.close(monitor);
        assertProblemError("Error: Project '" + TEST_PROJECT_NAME + "' is closed.", TEST_PROJECT_NAME, null, null);
        project.open(monitor);
    }

    @Test
    public void problemsOfAnotherProjectAreNotReadThroughProjectName() throws Exception {
        createClassWithErrors();
        project.build(IncrementalProjectBuilder.FULL_BUILD, monitor);
        IProject other = project.getWorkspace().getRoot().getProject("OtherProblemsProject");
        other.create(monitor);
        try {
            other.open(monitor);
            String file = "/" + TEST_PROJECT_NAME + "/src/com/example/ErrorClass.java";
            String relative = file.substring(TEST_PROJECT_NAME.length() + 2);
            for (String path : new String[] { file, "/" + TEST_PROJECT_NAME + "/src", relative, "../" + TEST_PROJECT_NAME + "/src",
                    "ErrorClass.java", project.getFile(relative).getLocation().toOSString() }) {
                assertProblemError("Error: File not found in project '" + other.getName() + "': " + path, other.getName(), path, null);
            }
            assertProblemError("Error: Project 'NoSuchProject4711' not found.", "NoSuchProject4711", file, null);

            // The same paths are read when the project matches or is omitted.
            for (String name : new String[] { TEST_PROJECT_NAME, " " + TEST_PROJECT_NAME + " ", null }) {
                assertTrue(problems.getProblems(name, file, null, null, false).startsWith("Problems in " + file + ": 1 errors, "), name);
            }
            assertTrue(problems.getProblems(null, "/", null, null, false).startsWith("Problems in all open projects: "));
            assertTrue(problems.getProblems(TEST_PROJECT_NAME, "/", null, null, false).startsWith("Problems in /" + TEST_PROJECT_NAME + ": "));
        } finally {
            other.delete(true, true, monitor);
        }
    }

    private void assertProblemError(String expected, String projectName, String filePath, String severity) throws Exception {
        var result = ToolExecution.capture(() -> problems.getProblems(projectName, filePath, severity, null, false));
        assertTrue(result.isError(), String.valueOf(result.value()));
        assertEquals(expected, result.value());
    }

    private void createPackageStructure() throws CoreException {
        // Create package folders
        IFolder comFolder = project.getFolder("src/com");
        if (!comFolder.exists()) {
            comFolder.create(IResource.NONE, true, monitor);
        }
        
        IFolder exampleFolder = project.getFolder("src/com/example");
        if (!exampleFolder.exists()) {
            exampleFolder.create(IResource.NONE, true, monitor);
        }
    }
    
    private void createTestClasses() throws CoreException {
        // Create a class that calls another class's method
        String callerSource = 
                "package com.example;\n\n" +
                "public class Caller {\n" +
                "    public void callerMethod() {\n" +
                "        Callee callee = new Callee();\n" +
                "        callee.calleeMethod();\n" +
                "    }\n" +
                "}\n";
        
        createFile("src/com/example/Caller.java", callerSource);
        
        // Create the class being called
        String calleeSource = 
                "package com.example;\n\n" +
                "public class Callee {\n" +
                "    public void calleeMethod() {\n" +
                "        System.out.println(\"Called method\");\n" +
                "    }\n" +
                "}\n";
        
        createFile("src/com/example/Callee.java", calleeSource);
    }
    
    private void createClassWithErrors() throws CoreException {
        // Create a class with compilation errors (undefined variable)
        String errorSource = 
                "package com.example;\n\n" +
                "public class ErrorClass {\n" +
                "    public void methodWithError() {\n" +
                "        // This will cause a compilation error\n" +
                "        System.out.println(undefinedVariable);\n" +
                "    }\n" +
                "}\n";
        
        createFile("src/com/example/ErrorClass.java", errorSource);
    }
    
    private void createClassWithWarnings() throws CoreException {
        // Create a class with warnings (unused variable)
        String warningSource = 
                "package com.example;\n\n" +
                "public class WarningClass {\n" +
                "    public void methodWithWarning() {\n" +
                "        // This will cause a warning (unused variable)\n" +
                "        int unusedVariable = 10;\n" +
                "        // Just to avoid optimization\n" +
                "        System.out.println(\"Warning test\");\n" +
                "    }\n" +
                "}\n";
        
        createFile("src/com/example/WarningClass.java", warningSource);
    }
    
    private IFile createFile(String path, String content) throws CoreException {
        IFile file = project.getFile(new Path(path));
        ByteArrayInputStream source = new ByteArrayInputStream(content.getBytes());
        
        if (file.exists()) {
            file.setContents(source, true, true, monitor);
        } else {
            file.create(source, true, monitor);
        }
        
        return file;
    }
}

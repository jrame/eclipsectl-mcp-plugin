
package eclipsectlmcp.tests.mcp.services;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.IncrementalProjectBuilder;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.ILog;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.Path;
import org.eclipse.e4.core.contexts.EclipseContextFactory;
import org.eclipse.e4.core.contexts.IEclipseContext;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IPackageFragment;
import org.eclipse.jdt.core.IPackageFragmentRoot;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.launching.JavaRuntime;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.osgi.framework.BundleContext;
import org.osgi.framework.FrameworkUtil;
import org.osgi.util.tracker.ServiceTracker;

import eclipsectlmcp.Activator;
import eclipsectlmcp.mcp.services.EclipseSearchService;

public class EclipseSearchServiceTest {

	private static final String TEST_PROJECT_NAME = "EclipseTestProject";
	private IProject project;
	private IJavaProject javaProject;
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
//        service = ContextInjectionFactory.make(CodeAnalysisService.class, context);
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

//	@BeforeEach
//	public void setUp() throws Exception {
//		try {
//			// Créer un projet de test
//			IWorkspaceRoot root = ResourcesPlugin.getWorkspace().getRoot();
//			IProject project = root.getProject(TEST_PROJECT_NAME);
//
//			if (!project.exists()) {
//				project.create(null);
//			}
//			project.open(null);
//
//			// Configurer comme projet Java
//			IProjectDescription desc = project.getDescription();
//			desc.setNatureIds(new String[] { JavaCore.NATURE_ID });
//			project.setDescription(desc, null);
//
//			IJavaProject javaProject = JavaCore.create(project);
//
//			// Créer structure source
//			IFolder srcFolder = project.getFolder("src");
//			if (!srcFolder.exists()) {
//				srcFolder.create(true, true, null);
//			}
//
//			// Configurer classpath
//			javaProject.setRawClasspath(new IClasspathEntry[] { JavaCore.newSourceEntry(srcFolder.getFullPath()) },
//					null);
//		} catch (Exception e) {
//			e.printStackTrace();
//		}
//	}

//	@Test
//	public void testGetMethodCallHierarchy() throws Exception {
//		// Créer une classe de test
////		createTestClass("com.example", "TestClass");
//
//		// Test getting call hierarchy for Caller class
//		String result = EclipseSearchService.openType("Cal*");
//
//		// Verify the result contains expected information
//		assertTrue(result.contains("# Call Hierarchy for Method: callerMethod"));
//	}

    
	private void createTestClass(String packageName, String className) throws Exception {
		IProject project = ResourcesPlugin.getWorkspace().getRoot().getProject("TestProject");
		IJavaProject javaProject = JavaCore.create(project);

		IPackageFragmentRoot srcRoot = javaProject.getPackageFragmentRoot("src");
		IPackageFragment pkg = srcRoot.createPackageFragment(packageName, false, null);

		String source = "package " + packageName + ";\n" + "public class " + className + " {\n" + "}";

		pkg.createCompilationUnit(className + ".java", source, false, null);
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
		String callerSource = "package com.example;\n\n" + "public class Caller {\n"
				+ "    public void callerMethod() {\n" + "        Callee callee = new Callee();\n"
				+ "        callee.calleeMethod();\n" + "    }\n" + "}\n";

		createFile("src/com/example/Caller.java", callerSource);

		// Create the class being called
		String calleeSource = "package com.example;\n\n" + "public class Callee {\n"
				+ "    public void calleeMethod() {\n" + "        System.out.println(\"Called method\");\n" + "    }\n"
				+ "}\n";

		createFile("src/com/example/Callee.java", calleeSource);
	}

	private void createClassWithErrors() throws CoreException {
		// Create a class with compilation errors (undefined variable)
		String errorSource = "package com.example;\n\n" + "public class ErrorClass {\n"
				+ "    public void methodWithError() {\n" + "        // This will cause a compilation error\n"
				+ "        System.out.println(undefinedVariable);\n" + "    }\n" + "}\n";

		createFile("src/com/example/ErrorClass.java", errorSource);
	}

	private void createClassWithWarnings() throws CoreException {
		// Create a class with warnings (unused variable)
		String warningSource = "package com.example;\n\n" + "public class WarningClass {\n"
				+ "    public void methodWithWarning() {\n" + "        // This will cause a warning (unused variable)\n"
				+ "        int unusedVariable = 10;\n" + "        // Just to avoid optimization\n"
				+ "        System.out.println(\"Warning test\");\n" + "    }\n" + "}\n";

		createFile("src/com/example/WarningClass.java", warningSource);
	}

	@Test
	public void findReferencesStopsAtTheLimitAndSaysSo() throws Exception {
		int calls = EclipseSearchService.MAX_REFERENCES + 100;
		StringBuilder source = new StringBuilder("package com.example;\n\npublic class ManyCalls {\n    void run(Callee callee) {\n");
		for (int i = 0; i < calls; i++) {
			source.append("        callee.calleeMethod();\n");
		}
		source.append("    }\n}\n");
		createFile("src/com/example/ManyCalls.java", source.toString());

		String result = EclipseSearchService.findReferences("method", "com.example.Callee.calleeMethod", TEST_PROJECT_NAME, null, false);
		assertTrue(result.startsWith("References Found: " + EclipseSearchService.MAX_REFERENCES + " (search stopped"),
				result.substring(0, Math.min(300, result.length())));
		long listed = result.lines().filter(line -> line.startsWith("  Line ")).count();
		assertTrue(listed == EclipseSearchService.MAX_REFERENCES, "listed " + listed);
		assertTrue(result.contains("Line 5: callee.calleeMethod();"), "line numbers and context must be kept");
	}

	@Test
	public void qualifiedMethodReferencesExcludeOverloadsAndHomonyms() throws Exception {
		// The JDK has many compute methods: they must not appear either.
		createFile("src/com/example/Price.java", "package com.example;\n\npublic interface Price {\n    long compute(String order);\n}\n");
		createFile("src/com/example/Shop.java", """
				package com.example;

				public class Shop implements Price {
				    public int count;
				    public long compute(String order) { return 1; }
				    public long compute(long amount, int percent) { return 2; }
				}
				""");
		createFile("src/com/example/Other.java",
				"package com.example;\n\npublic class Other {\n    int count;\n    long compute(String order) { return count; }\n}\n");
		createFile("src/com/example/Uses.java", """
				package com.example;

				public class Uses {
				    Object a(Price price) { return price.compute("direct"); }
				    Object b(Shop shop) { return shop.compute(3L, 4); }
				    Object c(Other other) { return other.compute("homonym"); }
				    java.util.function.ToLongFunction<String> d(Price price) { return price::compute; }
				    int e(Shop shop) { return shop.count; }
				}
				""");

		String declared = references("method", "com.example.Price.compute");
		assertTrue(declared.startsWith("References Found: 2\n"), declared);
		assertTrue(declared.contains("price.compute(\"direct\")") && declared.contains("price::compute"), declared);
		assertTrue(references("method", "com.example.Shop.compute(long, int)").startsWith("References Found: 1\n"));

		String overloads = references("method", "com.example.Shop.compute");
		assertTrue(overloads.contains("(2 overloads; add the parameter types, e.g. compute(String), to select one)"), overloads);
		assertTrue(overloads.contains("shop.compute(3L, 4)") && !overloads.contains("homonym"), overloads);
		assertTrue(references("field", "com.example.Shop.count").startsWith("References Found: 1\n"));

		var unknown = eclipsectlmcp.mcp.ToolExecution.capture(() -> references("method", "com.example.Shop.compute(boolean)"));
		assertTrue(unknown.isError());
		assertTrue(unknown.value().toString().contains("declares: compute(String); compute(long, int)"), unknown.value().toString());
	}

	@Test
	public void qualifiedParameterTypesSelectOneOverload() throws Exception {
		createFile("src/com/example/Dates.java", """
				package com.example;

				import java.sql.Date;
				import java.util.Map.Entry;

				public class Dates {
				    void call(java.util.Date date) {}
				    void call(Date date) {}
				    void all(java.util.Date[] dates) {}
				    void all(Date... dates) {}
				    void entry(Entry<String, String> entry) {}
				}
				""");
		createFile("src/com/example/DateUses.java", """
				package com.example;

				public class DateUses {
				    void a(Dates dates, java.util.Date date) { dates.call(date); }
				    void b(Dates dates, java.sql.Date sqlDate) { dates.call(sqlDate); }
				    void c(Dates dates, java.util.Date[] array) { dates.all(array); }
				    void d(Dates dates, java.sql.Date[] sqlArray) { dates.all(sqlArray); }
				    void e(Dates dates) { dates.entry(null); }
				}
				""");

		assertOnlyReference("com.example.Dates.call(java.util.Date)", "dates.call(date)");
		assertOnlyReference("com.example.Dates.call(java.sql.Date)", "dates.call(sqlDate)");
		assertOnlyReference("com.example.Dates.all(java.util.Date[])", "dates.all(array)");
		assertOnlyReference("com.example.Dates.all(java.sql.Date...)", "dates.all(sqlArray)");
		assertOnlyReference("com.example.Dates.entry(java.util.Map.Entry<String, String>)", "dates.entry(null)");
		assertOnlyReference("com.example.Dates.entry(Map.Entry)", "dates.entry(null)");
		// A simple name does not tell the package.
		String simple = references("method", "com.example.Dates.call(Date)");
		assertTrue(simple.startsWith("References Found: 2\n"), simple);

		var unknown = eclipsectlmcp.mcp.ToolExecution.capture(() -> references("method", "com.example.Dates.call(other.Date)"));
		assertTrue(unknown.isError(), unknown.value().toString());
		// Library methods have resolved signatures.
		String library = references("method", "java.sql.Date.valueOf(java.time.LocalDate)");
		assertTrue(!library.startsWith("Error"), library.substring(0, Math.min(300, library.length())));
		var wrongPackage = eclipsectlmcp.mcp.ToolExecution.capture(() -> references("method", "java.sql.Date.valueOf(other.LocalDate)"));
		assertTrue(wrongPackage.isError(), "java.time.LocalDate is not other.LocalDate");
	}

	@Test
	public void inheritedMethodsAreFoundThroughTheSubtype() throws Exception {
		createFile("src/com/example/Saver.java", "package com.example;\n\npublic interface Saver {\n    default void save(long id) {}\n}\n");
		createFile("src/com/example/BaseSaver.java",
				"package com.example;\n\npublic interface BaseSaver extends Saver {\n    default void save(long id) {}\n}\n");
		createFile("src/com/example/Parent.java", """
				package com.example;

				public class Parent {
				    void save(int x) {}
				    private void save(boolean secret) {}
				}
				""");
		createFile("src/com/example/Child.java",
				"package com.example;\n\npublic class Child extends Parent implements BaseSaver {\n    void save(String s) {}\n}\n");
		createFile("src/com/example/SaveUses.java", """
				package com.example;

				public class SaveUses {
				    void a(Child child) { child.save(1); }
				    void b(Child child) { child.save("text"); }
				    void c(Child child) { child.save(2L); }
				}
				""");

		String inherited = assertOnlyReference("com.example.Child.save(int)", "child.save(1)");
		assertTrue(inherited.contains("(inherited from com.example.Parent, "), inherited);
		String own = assertOnlyReference("com.example.Child.save(String)", "child.save(\"text\")");
		assertTrue(!own.contains("inherited from"), own);
		String fromInterface = assertOnlyReference("com.example.Child.save(long)", "child.save(2L)");
		assertTrue(fromInterface.contains("(inherited from com.example.BaseSaver, "), fromInterface);

		// Private methods are not inherited.
		var unknown = eclipsectlmcp.mcp.ToolExecution.capture(() -> references("method", "com.example.Child.save(boolean)"));
		assertTrue(unknown.isError(), unknown.value().toString());
		assertTrue(unknown.value().toString().contains("declares: save(String). It inherits: save(int); save(long)"), unknown.value().toString());
	}

	private static String assertOnlyReference(String method, String expected) {
		String result = references("method", method);
		assertTrue(result.startsWith("References Found: 1\n") && result.contains(expected), method + ":\n" + result);
		return result;
	}

	private static String references(String elementType, String elementName) {
		return EclipseSearchService.findReferences(elementType, elementName, TEST_PROJECT_NAME, null, false);
	}

	@Test
	public void libraryReferencesNameTheClassAndMember() throws Exception {
		String result = EclipseSearchService.findReferences("method", "java.lang.String.isBlank", TEST_PROJECT_NAME, null, false);
		assertTrue(result.contains("\nLibrary "), result.substring(0, Math.min(600, result.length())));
		assertTrue(result.lines().anyMatch(line -> line.startsWith("  In java.")), result.substring(0, Math.min(600, result.length())));
		assertTrue(!result.contains("context unavailable"), result.substring(0, Math.min(600, result.length())));
	}

	@Test
	public void cancelledReferenceSearchIsReportedAsAnError() throws Exception {
		var cancellation = new eclipsectlmcp.mcp.ToolExecution.Cancellation();
		cancellation.cancel();
		var result = eclipsectlmcp.mcp.ToolExecution.capture(cancellation,
				() -> EclipseSearchService.findReferences("method", "com.example.Callee.calleeMethod", TEST_PROJECT_NAME, null, false));
		assertTrue(result.isError(), String.valueOf(result.value()));
	}

	@Test
	public void openTypeListsAtMostTheTypeLimit() throws Exception {
		String result = EclipseSearchService.openType("a");
		assertTrue(result.contains("[Showing the first " + EclipseSearchService.MAX_TYPES + " types"), result.substring(0, Math.min(300, result.length())));
		assertTrue(result.lines().filter(line -> line.contains(" - ")).count() <= EclipseSearchService.MAX_TYPES);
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

package eclipsectlmcp.mcp.services;

import eclipsectlmcp.mcp.ToolExecution;
import eclipsectlmcp.tools.UISynchronizeCallable;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.ILog;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchManager;
import org.eclipse.e4.core.di.annotations.Creatable;
import org.eclipse.jdt.core.IAnnotation;
import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.IJavaElement;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IMethod;
import org.eclipse.jdt.core.IPackageFragment;
import org.eclipse.jdt.core.IPackageFragmentRoot;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.core.JavaModelException;
import org.eclipse.jdt.internal.junit.model.TestRunSession;
import org.eclipse.jdt.junit.JUnitCore;
import org.eclipse.jdt.junit.TestRunListener;
import org.eclipse.jdt.junit.model.ITestCaseElement;
import org.eclipse.jdt.junit.model.ITestElement.Result;
import org.eclipse.jdt.junit.model.ITestRunSession;

import jakarta.inject.Inject;

@Creatable
public class UnitTestService {

    private static final Pattern SUMMARY = Pattern.compile(
            "Summary: Total: (\\d+), Passed: (\\d+), Failed: (\\d+), Errors: (\\d+)");

    private final JavaLaunchTargetResolver targetResolver = new JavaLaunchTargetResolver();
    
    @Inject
    ILog logger;
    
    @Inject
    UISynchronizeCallable uiSync;
    
    /**
     * Represents a test result with details about the test execution
     */
    public record TestResult (String className, String testName, String status, String message, double executionTime) {
        
        @Override
        public String toString() {
            StringBuilder sb = new StringBuilder();
            sb.append(className).append("#").append(testName)
              .append(" [").append(status).append("] - ")
              .append(executionTime).append("s");
            
            if (message != null && !message.isEmpty()) {
                sb.append("\n  Message: ").append(message);
            }
            
            return sb.toString();
        }
    }
    
    /**
     * Represents the results of a test run with summary information
     */
    public static class TestRunResult {
        private String testRunName;
        private int totalCount;
        private int passedCount;
        private int failedCount;
        private int errorCount;
        private int skippedCount;
        private double totalTime;
        private List<TestResult> testResults;
        
        public TestRunResult(String testRunName) {
            this.testRunName = testRunName;
            this.testResults = new ArrayList<>();
            this.totalCount = 0;
            this.passedCount = 0;
            this.failedCount = 0;
            this.errorCount = 0;
            this.skippedCount = 0;
            this.totalTime = 0.0;
        }
        
        public void addTestResult(TestResult result) {
            testResults.add(result);
            totalCount++;
            
            switch (result.status) {
                case String s when s.equals(Result.OK.toString()) -> passedCount++;
                case String s when s.equals(Result.FAILURE.toString()) -> failedCount++;
                case String s when s.equals(Result.ERROR.toString()) -> errorCount++;
                case String s when s.equals(Result.IGNORED.toString()) -> skippedCount++;
                case String s when s.equals(Result.UNDEFINED.toString()) -> skippedCount++;
                default -> throw new IllegalArgumentException( "Unexpected value: " + result.status );
            }
            
            totalTime += result.executionTime;
        }
        
        @Override
        public String toString() {
            StringBuilder sb = new StringBuilder();
            sb.append("Test Run: ").append(testRunName).append("\n");
            sb.append("Summary: Total: ").append(totalCount)
              .append(", Passed: ").append(passedCount)
              .append(", Failed: ").append(failedCount)
              .append(", Errors: ").append(errorCount)
              .append(", Skipped: ").append(skippedCount)
              .append(", Time: ").append(String.format("%.2f", totalTime)).append("s\n\n");
            
            if (failedCount > 0 || errorCount > 0) {
                sb.append("Failed Tests:\n");
                testResults.stream()
                    .filter(r -> Result.FAILURE.toString().equals(r.status) || Result.ERROR.toString().equals(r.status))
                    .forEach(r -> sb.append("  ").append(r.toString()).append("\n"));
                sb.append("\n");
            }
            
            sb.append("All Tests:\n");
            testResults.forEach(r -> sb.append("  ").append(r.toString()).append("\n"));
            
            return sb.toString();
        }
    }
    
    /**
     * Runs all tests in a specific project.
     * 
     * @param projectName The name of the project containing the tests
     * @param timeout Maximum time in seconds to wait for test completion
     * @return A formatted string with test results
     */
    public String runAllTests(String projectName, Integer timeout) {
        if (timeout == null || timeout <= 0) {
            timeout = 60; // Default timeout of 60 seconds
        }

        try {
            // If no project name specified, run tests from all Java projects
            if (projectName == null || projectName.isEmpty()) {
                return runTestsInAllProjects(timeout);
            }

            // Run tests for specified project
            IJavaProject javaProject = getJavaProject(projectName);
            return launchJUnitTests(javaProject, timeout);

        } catch (CoreException e) {
            throw new RuntimeException("Error running tests: " + e.getMessage(), e);
        }
    }

    /**
     * Runs tests in all Java projects in the workspace.
     *
     * @param timeout Maximum time in seconds to wait for test completion
     * @return A formatted string with test results from all projects
     */
    private String runTestsInAllProjects(Integer timeout) throws CoreException {
        IProject[] projects = ResourcesPlugin.getWorkspace().getRoot().getProjects();
        List<IJavaProject> javaProjects = new ArrayList<>();

        // Collect all open Java projects
        for (IProject project : projects) {
            if (project.isOpen() && project.hasNature(JavaCore.NATURE_ID)) {
                javaProjects.add(JavaCore.create(project));
            }
        }

        if (javaProjects.isEmpty()) {
            return "No Java projects found in workspace.";
        }

        // If only one project, run tests directly
        if (javaProjects.size() == 1) {
            return launchJUnitTests(javaProjects.get(0), timeout);
        }

        // Multiple projects: run tests for each and aggregate results
        StringBuilder results = new StringBuilder();
        results.append("Running tests in ").append(javaProjects.size()).append(" Java projects:\n\n");

        int totalTests = 0;
        int totalPassed = 0;
        int totalFailed = 0;

        for (IJavaProject javaProject : javaProjects) {
            results.append("=== Project: ").append(javaProject.getElementName()).append(" ===\n");
            try {
                String projectResult = launchJUnitTests(javaProject, timeout);
                results.append(projectResult).append("\n\n");

                // Sum the counters of the "Summary: Total: n, Passed: n, Failed: n, Errors: n" line.
                Matcher summary = SUMMARY.matcher(projectResult);
                if (summary.find()) {
                    totalTests += Integer.parseInt(summary.group(1));
                    totalPassed += Integer.parseInt(summary.group(2));
                    totalFailed += Integer.parseInt(summary.group(3)) + Integer.parseInt(summary.group(4));
                }
            } catch (Exception e) {
                results.append(ToolExecution.error("Error: ")).append(e.getMessage()).append("\n\n");
            }
        }

        results.append("=== Overall Summary ===\n");
        results.append("Total tests: ").append(totalTests).append("\n");
        results.append("Passed: ").append(totalPassed).append("\n");
        results.append("Failed: ").append(totalFailed).append("\n");

        return results.toString();
    }
    
    /** Runs tests in a package with the auto-detected framework, in run mode. */
    public String runPackageTests(String projectName, String packageName, Integer timeout) {
        return runPackageTests(projectName, packageName, timeout, null, null);
    }

    /**
     * Runs tests in a specific package.
     *
     * @param projectName Optional project containing the package; searched across open Java projects when omitted
     * @param packageName The fully qualified package name containing the tests
     * @param timeout Maximum time in seconds to wait for test completion
     * @param type auto (default), junit4, junit5 or testng
     * @param debug Launch in debug mode so breakpoints suspend the tests
     * @return A formatted string with test results
     */
    public String runPackageTests(String projectName, String packageName, Integer timeout, String type, Boolean debug) {
        requireText(packageName, "Package name");
        try {
            List<IPackageFragment> fragments = JavaTestTargets.resolvePackageFragments(projectName, packageName);
            IJavaProject project = fragments.get(0).getJavaProject();
            List<IType> types = new ArrayList<>();
            for (IPackageFragment fragment : fragments) {
                for (ICompilationUnit unit : fragment.getCompilationUnits()) {
                    types.addAll(List.of(unit.getTypes()));
                }
            }
            LaunchConfigurationKind kind = testKind(type, types, true);
            if (kind == LaunchConfigurationKind.TESTNG) {
                List<IType> testNgTypes = new ArrayList<>();
                for (IType candidate : types) {
                    if (detect(candidate) == LaunchConfigurationKind.TESTNG) {
                        testNgTypes.add(candidate);
                    }
                }
                return TestNgTestLauncher.run(uiSync, project,
                        TestNgDependencies.forClasses(project, testNgTypes), false, mode(debug),
                        defaultTimeout(timeout));
            }
            return launchJUnitTests(junitContainer(packageName, fragments, kind), defaultTimeout(timeout), kind,
                    mode(debug));
        } catch (Exception e) {
            return failure(e);
        }
    }

    /** Runs tests for a class with the auto-detected framework, in run mode. */
    public String runClassTests(String projectName, String className, Integer timeout) {
        return runClassTests(projectName, className, timeout, null, null);
    }

    /**
     * Runs tests for one class, or several comma-separated TestNG classes. TestNG runs also
     * include the classes providing the groups and methods they depend on, transitively.
     *
     * @param projectName Optional project containing the class; searched across open Java projects when omitted
     * @param className Simple or fully qualified class name; comma-separated names for TestNG
     * @param timeout Maximum time in seconds to wait for test completion
     * @param type auto (default), junit4, junit5 or testng
     * @param debug Launch in debug mode so breakpoints suspend the tests
     * @return A formatted string with test results
     */
    public String runClassTests(String projectName, String className, Integer timeout, String type, Boolean debug) {
        requireText(className, "Class name");
        try {
            List<IType> types = new ArrayList<>();
            for (String name : className.split(",")) {
                if (!name.isBlank()) {
                    types.add(JavaTestTargets.resolveType(projectName, name.trim()));
                }
            }
            IJavaProject project = types.get(0).getJavaProject();
            TestNgTestLauncher.sameProject(project, types);
            LaunchConfigurationKind kind = testKind(type, types, false);
            if (kind == LaunchConfigurationKind.TESTNG) {
                return TestNgTestLauncher.run(uiSync, project, TestNgDependencies.forClasses(project, types), false,
                        mode(debug), defaultTimeout(timeout));
            }
            if (types.size() > 1) {
                throw new IllegalArgumentException("Error: A JUnit launch runs one class. Run the classes "
                        + "separately or use runPackageTests.");
            }
            return launchJUnitTests(types.get(0), defaultTimeout(timeout), kind, mode(debug));
        } catch (Exception e) {
            return failure(e);
        }
    }

    /** Runs one test method with the auto-detected framework, in run mode. */
    public String runTestMethod(String projectName, String className, String methodName, Integer timeout) {
        return runTestMethod(projectName, className, methodName, timeout, null, null);
    }

    /**
     * Runs a specific test method. A TestNG run also includes the methods it depends on
     * through dependsOnMethods and dependsOnGroups, transitively.
     *
     * @param projectName Optional project containing the class; searched across open Java projects when omitted
     * @param className Simple or fully qualified name of the test class
     * @param methodName The name of the test method, with its parameter types for an overload, e.g. check(int)
     * @param timeout Maximum time in seconds to wait for test completion
     * @param type auto (default), junit4, junit5 or testng
     * @param debug Launch in debug mode so breakpoints suspend the tests
     * @return A formatted string with test results
     */
    public String runTestMethod(String projectName, String className, String methodName, Integer timeout,
            String type, Boolean debug) {
        requireText(className, "Class name");
        requireText(methodName, "Method name");
        try {
            IType testClass = JavaTestTargets.resolveType(projectName, className);
            IMethod method = JavaTestTargets.resolveMethod(testClass, methodName);
            IJavaProject project = testClass.getJavaProject();
            LaunchConfigurationKind kind = testKind(type, List.of(testClass), false);
            if (kind == LaunchConfigurationKind.TESTNG) {
                return TestNgTestLauncher.run(uiSync, project,
                        TestNgDependencies.forMethod(project, testClass, method.getElementName()), true, mode(debug),
                        defaultTimeout(timeout));
            }
            // The launch selects the method with its parameter types, so an overload runs alone.
            return launchJUnitTests(method, defaultTimeout(timeout), kind, mode(debug));
        } catch (Exception e) {
            return failure(e);
        }
    }

    /** Forced type, or the single framework detected in the given classes. */
    private LaunchConfigurationKind testKind(String type, List<IType> types, boolean ignoreNonTests)
            throws CoreException {
        LaunchConfigurationKind requested = type == null || type.isBlank()
                ? LaunchConfigurationKind.AUTO : LaunchConfigurationKind.parse(type);
        if (requested == LaunchConfigurationKind.JAVA) {
            throw new IllegalArgumentException("Error: type must be auto, junit4, junit5 or testng.");
        }
        if (requested != LaunchConfigurationKind.AUTO) {
            return requested;
        }
        Set<LaunchConfigurationKind> kinds = new LinkedHashSet<>();
        for (IType candidate : types) {
            LaunchConfigurationKind kind = ignoreNonTests ? detect(candidate) : targetResolver.detectKind(candidate);
            if (kind == LaunchConfigurationKind.JAVA && !ignoreNonTests) {
                throw new IllegalArgumentException("Error: '" + candidate.getFullyQualifiedName('.')
                        + "' is not a JUnit or TestNG test class.");
            }
            if (kind != null && kind != LaunchConfigurationKind.JAVA) {
                kinds.add(kind);
            }
        }
        if (kinds.size() > 1) {
            throw new IllegalArgumentException("Error: Several test frameworks were detected (" + kinds.stream()
                    .map(LaunchConfigurationKind::value).toList() + "). Pass type explicitly.");
        }
        // Without detectable tests, Eclipse chooses the JUnit runner from the project classpath.
        return kinds.isEmpty() ? null : kinds.iterator().next();
    }

    /**
     * The fragment to launch for a package: the JUnit delegate only searches the source folder of the
     * fragment it is given, so a package split between src/main/java and src/test/java must be launched
     * through the folder holding the tests. A JUnit 5 run selects the package by name, so it also runs the
     * tests of the package found in the other source folders.
     */
    private IPackageFragment junitContainer(String packageName, List<IPackageFragment> fragments,
            LaunchConfigurationKind kind) throws JavaModelException {
        List<IPackageFragment> withTests = new ArrayList<>();
        for (IPackageFragment fragment : fragments) {
            if (containsJUnitTests(fragment)) {
                withTests.add(fragment);
            }
        }
        if (withTests.isEmpty()) {
            return fragments.get(0);
        }
        if (withTests.size() > 1 && kind == LaunchConfigurationKind.JUNIT4) {
            List<String> folders = new ArrayList<>();
            for (IPackageFragment fragment : withTests) {
                folders.add(fragment.getParent().getPath().toString());
            }
            throw new IllegalArgumentException("Error: Package '" + packageName + "' has JUnit 4 tests in several "
                    + "source folders (" + String.join(", ", folders) + "). A JUnit 4 package launch covers one "
                    + "source folder: run the classes separately or use runAllTests.");
        }
        return withTests.get(0);
    }

    private boolean containsJUnitTests(IPackageFragment fragment) throws JavaModelException {
        for (ICompilationUnit unit : fragment.getCompilationUnits()) {
            for (IType candidate : unit.getTypes()) {
                LaunchConfigurationKind kind = detect(candidate);
                if (kind == LaunchConfigurationKind.JUNIT4 || kind == LaunchConfigurationKind.JUNIT5) {
                    return true;
                }
            }
        }
        return false;
    }

    private LaunchConfigurationKind detect(IType type) {
        try {
            return targetResolver.detectKind(type);
        } catch (CoreException | RuntimeException e) {
            return null;
        }
    }

    private static String mode(Boolean debug) {
        return Boolean.TRUE.equals(debug) ? ILaunchManager.DEBUG_MODE : ILaunchManager.RUN_MODE;
    }

    private String failure(Exception e) {
        if (e instanceof IllegalArgumentException) {
            throw (IllegalArgumentException) e;
        }
        if (e instanceof InterruptedException) {
            Thread.currentThread().interrupt();
        }
        logger.error("Error running tests", e);
        return ToolExecution.error("Error running tests: " + e.getMessage());
    }

    private static void requireText(String value, String label) {
        Objects.requireNonNull(value, label + " cannot be null");
        if (value.isBlank()) {
            throw new IllegalArgumentException("Error: " + label + " cannot be empty.");
        }
    }
    
    private static int defaultTimeout(Integer timeout) {
        return timeout == null || timeout <= 0 ? 60 : timeout;
    }
    
    /** Launches the tests of a project, with the JUnit runner Eclipse detects from its classpath. */
    private String launchJUnitTests(IJavaProject javaProject, int timeout) {
        return launchJUnitTests(javaProject, timeout, null, ILaunchManager.RUN_MODE);
    }
    
    /**
     * Launches the JUnit tests of a project, package, class or single method and waits for their results.
     *
     * @param kind JUnit 4 or JUnit 5, or {@code null} to let Eclipse detect the runner from the classpath
     */
    @SuppressWarnings("restriction")
    private String launchJUnitTests(IJavaElement target, int timeout, LaunchConfigurationKind kind, String mode) {
        var results = new ConcurrentHashMap<ILaunch, CompletableFuture<TestRunResult>>();
        
        try {
            ILaunchConfiguration configuration = JUnitLaunchConfigurations.create(target, kind);
            // Register a test run listener to collect results
            TestRunListener listener = new TestRunListener() {
                private final ConcurrentHashMap<ITestRunSession, TestRunResult> activeRuns = new ConcurrentHashMap<>();

                private ILaunch matchingLaunch(ITestRunSession session) {
                    if (session instanceof TestRunSession junit && junit.getLaunch() != null
                            && configuration.equals(junit.getLaunch().getLaunchConfiguration())) {
                        return junit.getLaunch();
                    }
                    return null;
                }
                
                @Override
                public void sessionStarted(ITestRunSession session) {
                    if (matchingLaunch(session) != null) {
                        activeRuns.put(session, new TestRunResult(session.getTestRunName()));
                    }
                }
                
                @Override
                public void sessionFinished(ITestRunSession session) {
                    ILaunch launch = matchingLaunch(session);
                    if (launch != null) {
                        results.computeIfAbsent(launch, ignored -> new CompletableFuture<>())
                                .complete(activeRuns.remove(session));
                    }
                }
                
                @Override
                public void testCaseFinished(ITestCaseElement testCaseElement) {
                    TestRunResult currentRun = activeRuns.get(testCaseElement.getTestRunSession());
                    if (currentRun != null) {
                        String className = testCaseElement.getTestClassName();
                        String testName = testCaseElement.getTestMethodName();
                        String status = testCaseElement.getTestResult(true).toString();
                        String message = testCaseElement.getFailureTrace() != null ? 
                                         testCaseElement.getFailureTrace().getTrace() : "";
                        double time = testCaseElement.getElapsedTimeInSeconds();
                        
                        currentRun.addTestResult(new TestResult(className, testName, status, message, time));
                    }
                }
            };
            
            JUnitCore.addTestRunListener(listener);
            
            try {
                ILaunch launch = uiSync.syncCall(() -> configuration.launch(mode, new NullProgressMonitor()));
                if (launch == null) {
                    return ToolExecution.error("Error: The JUnit launch did not start.");
                }

                String launchIdLine = LaunchHistory.idLine(launch);
                TestRunResult testRunResult;
                try {
                    // A short test can finish before configuration.launch returns the ILaunch.
                    testRunResult = results.computeIfAbsent(launch, ignored -> new CompletableFuture<>())
                            .get(timeout, TimeUnit.SECONDS);
                } catch (TimeoutException e) {
                    return ToolExecution.error("Error: Test execution timed out after " + timeout + " seconds.\n" + launchIdLine);
                }
                
                if (testRunResult == null) {
                    return ToolExecution.error("Error: No test results collected. The test run may have failed to start.\n" + launchIdLine);
                }
                
                return launchIdLine + testRunResult;
                
            } finally {
                JUnitCore.removeTestRunListener(listener);
            }
            
        } catch (Exception e) {
            logger.error("Error running tests", e);
            return ToolExecution.error("Error running tests: " + e.getMessage());
        }
    }

    /**
     * Finds all test classes in a project.
     * 
     * @param projectName The name of the project to search
     * @return A list of fully qualified class names of test classes
     */
    public String findTestClasses(String projectName) {
        Objects.requireNonNull(projectName, "Project name cannot be null");
        
        if (projectName.isEmpty()) {
            throw new IllegalArgumentException("Error: Project name cannot be empty.");
        }
        
        try {
            IJavaProject javaProject = getJavaProject( projectName );
            
            // Find test classes
            List<String> testClasses = new ArrayList<>();
            
            for (IPackageFragmentRoot root : javaProject.getPackageFragmentRoots()) {
                if (root.getKind() == IPackageFragmentRoot.K_SOURCE) {
                    for (IJavaElement child : root.getChildren()) {
                        if (child instanceof IPackageFragment) {
                            IPackageFragment pkg = (IPackageFragment) child;
                            for (ICompilationUnit unit : pkg.getCompilationUnits()) {
                                for (IType type : unit.getAllTypes()) {
                                    if (isTestClass(type)) {
                                        testClasses.add(type.getFullyQualifiedName());
                                    }
                                }
                            }
                        }
                    }
                }
            }
            
            if (testClasses.isEmpty()) {
                return "No test classes found in project '" + projectName + "'.";
            }
            
            StringBuilder result = new StringBuilder();
            result.append("Found ").append(testClasses.size()).append(" test classes in project '")
                  .append(projectName).append("':\n\n");
            
            for (String className : testClasses) {
                result.append("- ").append(className).append("\n");
            }
            
            return result.toString();
            
        } catch (CoreException e) {
            throw new RuntimeException("Error finding test classes: " + e.getMessage(), e);
        }
    }

    private IJavaProject getJavaProject( String projectName ) throws CoreException
    {
        // Get the project
        IProject project = ResourcesPlugin.getWorkspace().getRoot().getProject(projectName);
        
        if (!project.exists()) {
            throw new RuntimeException("Error: Project '" + projectName + "' does not exist.");
        }
        
        if (!project.isOpen()) {
            throw new RuntimeException("Error: Project '" + projectName + "' is closed.");
        }
        
        // Check if it's a Java project
        if (!project.hasNature(JavaCore.NATURE_ID)) {
            throw new RuntimeException("Error: Project '" + projectName + "' is not a Java project.");
        }
        
        IJavaProject javaProject = JavaCore.create(project);
        return javaProject;
    }
    
    /**
     * Determines if a class is a test class by checking for test annotations
     * or methods following test naming conventions.
     */
    private boolean isTestClass(IType type) throws JavaModelException {
        // Check if class name ends with Test
        if (type.getElementName().endsWith("Test")) {
            return true;
        }
        
        // Check for test methods
        for (IMethod method : type.getMethods()) {
            String methodName = method.getElementName();
            
            // Check for JUnit 4/5 annotations
            for (IAnnotation annotation : method.getAnnotations()) {
                String annotationName = annotation.getElementName();
                if (annotationName.contains("Test") || annotationName.contains("ParameterizedTest")) {
                    return true;
                }
            }
            
            // Check for test naming convention (testXXX)
            if (methodName.startsWith("test") && Character.isUpperCase(methodName.charAt(4))) {
                return true;
            }
        }
        
        return false;
    }
}

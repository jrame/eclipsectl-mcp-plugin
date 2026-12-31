package eclipsectlmcp.mcp.services;

import eclipsectlmcp.mcp.ToolExecution;
import eclipsectlmcp.tools.UISynchronizeCallable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.ILog;
import org.eclipse.debug.core.ILaunchManager;
import org.eclipse.e4.core.di.annotations.Creatable;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IMethod;
import org.eclipse.jdt.core.IPackageFragment;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.JavaCore;

import jakarta.inject.Inject;

/**
 * Test tools: resolves the targets, chooses the framework ({@link TestKindSelector}), launches through
 * {@link JUnitTestLauncher} or {@link TestNgTestLauncher}, aggregates typed reports
 * ({@link TestRunAggregate}) and formats them ({@link TestReportFormatter}).
 */
@Creatable
public class UnitTestService {

    @Inject
    ILog logger;

    @Inject
    UISynchronizeCallable uiSync;

    /**
     * Runs the tests of a method, a class, a package, a project or the whole workspace: the most precise target given.
     *
     * @param projectName Project containing the tests; blank to search every open Java project
     * @param packageName Package to run; excludes className
     * @param className Class to run, or several comma-separated TestNG classes
     * @param methodName Method of className to run
     * @param timeout Maximum time in seconds to wait for each launch
     * @param type auto (default), junit4, junit5 or testng; needs a package or class
     * @param debug Launch in debug mode; needs a package or class
     * @return A formatted string with test results
     */
    public String runTests(String projectName, String packageName, String className, String methodName,
            Integer timeout, String type, Boolean debug) {
        boolean inPackage = packageName != null && !packageName.isBlank();
        boolean inClass = className != null && !className.isBlank();
        if (inPackage && inClass) {
            return ToolExecution.error("Error: Give either packageName or className, not both"
                    + " (className accepts a fully qualified name).");
        }
        if (methodName != null && !methodName.isBlank()) {
            return inClass ? runTestMethod(projectName, className, methodName, timeout, type, debug)
                    : ToolExecution.error("Error: methodName requires className.");
        }
        if (inClass) {
            return runClassTests(projectName, className, timeout, type, debug);
        }
        if (inPackage) {
            return runPackageTests(projectName, packageName, timeout, type, debug);
        }
        if (Boolean.TRUE.equals(debug) || type != null && !type.isBlank() && !type.strip().equalsIgnoreCase("auto")) {
            return ToolExecution.error("Error: type and debug apply to one package, class or method: add packageName or className.");
        }
        return runAllTests(projectName, timeout);
    }

    /**
     * Runs all tests in a specific project, or in every open Java project of the workspace.
     *
     * @param projectName The project containing the tests; blank for the whole workspace
     * @param timeout Maximum time in seconds to wait for each launch
     * @return A formatted string with test results
     */
    private String runAllTests(String projectName, Integer timeout) {
        try {
            if (projectName == null || projectName.isBlank()) {
                List<IJavaProject> projects = openJavaProjects();
                if (projects.isEmpty()) {
                    return "No Java projects found in workspace.";
                }
                return runProjects(projects, defaultTimeout(timeout));
            }
            return runProjects(List.of(JavaTestTargets.javaProject(projectName.trim())), defaultTimeout(timeout));
        } catch (Exception e) {
            return failure(e);
        }
    }

    /**
     * Runs the tests of each project and aggregates the typed results. A single launch is reported as is,
     * so a one-project run keeps the plain launch output.
     */
    String runProjects(List<IJavaProject> projects, int timeout) {
        boolean explicit = projects.size() == 1;
        List<TestRunAggregate.Entry> entries = new ArrayList<>();
        boolean interrupted = false;
        for (IJavaProject project : projects) {
            String name = project.getElementName();
            if (interrupted) {
                entries.add(new TestRunAggregate.Entry(name, TestRunReport.problem("", TestRunReport.Status.INTERRUPTED,
                        "", "Not run: the test run was interrupted.")));
                continue;
            }
            for (TestRunReport report : runProject(project, timeout)) {
                entries.add(new TestRunAggregate.Entry(name, report));
                interrupted |= report.status() == TestRunReport.Status.INTERRUPTED;
            }
        }
        if (entries.size() == 1) {
            TestRunReport report = entries.get(0).report();
            if (report.status() == TestRunReport.Status.SKIPPED) {
                String message = "No tests run in project '" + entries.get(0).projectName() + "': " + report.message();
                return explicit ? ToolExecution.error("Error: " + message) : message;
            }
            return respond(report);
        }
        TestRunAggregate aggregate = new TestRunAggregate(entries);
        String text = TestReportFormatter.format(aggregate);
        return aggregate.isError() ? ToolExecution.error(text) : text;
    }

    /**
     * The launches a project needs: JUnit as Eclipse would run the project, plus TestNG for the TestNG
     * classes, unless the JUnit Platform TestNG engine already runs them (which would count them twice).
     */
    private List<TestRunReport> runProject(IJavaProject project, int timeout) {
        try {
            ProjectTestScan scan = ProjectTestScan.of(project, new TestFrameworkDetector());
            boolean testNg = !scan.testNgClasses().isEmpty();
            boolean junit = testNg ? !scan.junitClasses().isEmpty() : scan.junitLibrary();
            if (!junit && !testNg) {
                return List.of(TestRunReport.skipped(scan.testNgLibrary() ? "no test classes found."
                        : "no JUnit or TestNG library on the classpath."));
            }
            List<TestRunReport> reports = new ArrayList<>();
            if (junit) {
                reports.add(JUnitTestLauncher.run(uiSync, project, null, ILaunchManager.RUN_MODE, timeout));
            }
            if (testNg && !Thread.currentThread().isInterrupted()) {
                reports.add(TestNgTestLauncher.run(uiSync, project,
                        TestNgDependencies.forClasses(project, scan.testNgClasses()), false, ILaunchManager.RUN_MODE,
                        timeout));
            }
            return reports;
        } catch (Exception e) {
            if (!(e instanceof IllegalArgumentException)) {
                logger.error("Error running tests in " + project.getElementName(), e);
            }
            String message = e instanceof IllegalArgumentException ? e.getMessage()
                    : "Error running tests: " + e.getMessage();
            return List.of(TestRunReport.problem("", TestRunReport.Status.NOT_STARTED, "", message));
        }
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
    private String runPackageTests(String projectName, String packageName, Integer timeout, String type, Boolean debug) {
        requireText(packageName, "Package name");
        try {
            List<IPackageFragment> fragments = JavaTestTargets.resolvePackageFragments(projectName, packageName);
            IJavaProject project = fragments.get(0).getJavaProject();
            List<IType> classes = TestKindSelector.classesOf(fragments);
            TestKindSelector selector = new TestKindSelector();
            LaunchConfigurationKind kind = selector.forPackage(type, classes);
            if (kind == LaunchConfigurationKind.TESTNG) {
                List<IType> testNgClasses = selector.testClasses(classes, LaunchConfigurationKind.TESTNG);
                if (testNgClasses.isEmpty()) {
                    throw new IllegalArgumentException("Error: Package '" + packageName + "' has no TestNG test class.");
                }
                return respond(TestNgTestLauncher.run(uiSync, project,
                        TestNgDependencies.forClasses(project, testNgClasses), false, mode(debug),
                        defaultTimeout(timeout)));
            }
            return respond(JUnitTestLauncher.run(uiSync, selector.junitContainer(packageName, fragments, kind), kind,
                    mode(debug), defaultTimeout(timeout)));
        } catch (Exception e) {
            return failure(e);
        }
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
    private String runClassTests(String projectName, String className, Integer timeout, String type, Boolean debug) {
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
            LaunchConfigurationKind kind = new TestKindSelector().forClasses(type, types);
            if (kind == LaunchConfigurationKind.TESTNG) {
                return respond(TestNgTestLauncher.run(uiSync, project, TestNgDependencies.forClasses(project, types),
                        false, mode(debug), defaultTimeout(timeout)));
            }
            if (types.size() > 1) {
                throw new IllegalArgumentException("Error: A JUnit launch runs one class. Run the classes "
                        + "separately or run their package with packageName.");
            }
            return respond(JUnitTestLauncher.run(uiSync, types.get(0), kind, mode(debug), defaultTimeout(timeout)));
        } catch (Exception e) {
            return failure(e);
        }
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
    private String runTestMethod(String projectName, String className, String methodName, Integer timeout,
            String type, Boolean debug) {
        requireText(className, "Class name");
        requireText(methodName, "Method name");
        try {
            IType testClass = JavaTestTargets.resolveType(projectName, className);
            IMethod method = JavaTestTargets.resolveMethod(testClass, methodName);
            IJavaProject project = testClass.getJavaProject();
            LaunchConfigurationKind kind = new TestKindSelector().forClasses(type, List.of(testClass));
            if (kind == LaunchConfigurationKind.TESTNG) {
                return respond(TestNgTestLauncher.run(uiSync, project,
                        TestNgDependencies.forMethod(project, testClass, method.getElementName()), true, mode(debug),
                        defaultTimeout(timeout)));
            }
            // The launch selects the method with its parameter types, so an overload runs alone.
            return respond(JUnitTestLauncher.run(uiSync, method, kind, mode(debug), defaultTimeout(timeout)));
        } catch (Exception e) {
            return failure(e);
        }
    }

    /**
     * Finds the concrete test classes of a project: classes declaring or inheriting JUnit or TestNG tests.
     *
     * @param projectName The name of the project to search
     * @return The fully qualified names of the test classes
     */
    public String findTestClasses(String projectName) {
        requireText(projectName, "Project name");
        try {
            IJavaProject javaProject = JavaTestTargets.javaProject(projectName);
            List<IType> tests = ProjectTestScan.testClasses(javaProject, new TestFrameworkDetector());
            if (tests.isEmpty()) {
                return "No test classes found in project '" + projectName + "'.";
            }
            StringBuilder result = new StringBuilder();
            result.append("Found ").append(tests.size()).append(" test classes in project '")
                    .append(projectName).append("':\n\n");
            for (IType test : tests) {
                result.append("- ").append(test.getFullyQualifiedName()).append("\n");
            }
            return result.toString();
        } catch (Exception e) {
            return failure(e);
        }
    }

    private static String respond(TestRunReport report) {
        String text = TestReportFormatter.format(report);
        return report.isError() ? ToolExecution.error(text) : text;
    }

    private static List<IJavaProject> openJavaProjects() throws CoreException {
        List<IJavaProject> projects = new ArrayList<>();
        for (IProject project : ResourcesPlugin.getWorkspace().getRoot().getProjects()) {
            if (project.isOpen() && project.hasNature(JavaCore.NATURE_ID)) {
                projects.add(JavaCore.create(project));
            }
        }
        return projects;
    }

    private static String mode(Boolean debug) {
        return Boolean.TRUE.equals(debug) ? ILaunchManager.DEBUG_MODE : ILaunchManager.RUN_MODE;
    }

    private String failure(Exception e) {
        if (e instanceof IllegalArgumentException illegal) {
            throw illegal;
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
}

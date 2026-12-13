package eclipsectlmcp.mcp.services;

import eclipsectlmcp.tools.UISynchronizeCallable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchConfigurationType;
import org.eclipse.debug.core.ILaunchConfigurationWorkingCopy;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.launching.IJavaLaunchConfigurationConstants;

/** Runs TestNG classes or one method with the dependencies computed by {@link TestNgDependencies}. */
final class TestNgTestLauncher {

    private static final String LAUNCH_TYPE = "org.testng.eclipse.launchconfig";
    private static final String PREFIX = "org.testng.eclipse.";
    /** TestNGLaunchConfigurationConstants.LaunchType ordinals of the TestNG Eclipse plugin. */
    private static final int TYPE_CLASS = 1;
    private static final int TYPE_METHOD = 4;
    private static final String FRAMEWORK = "TestNG";
    private static final long POLL_MILLIS = 100;

    private TestNgTestLauncher() {
    }

    static TestRunReport run(UISynchronizeCallable uiSync, IJavaProject project, TestNgDependencies.Selection selection,
            boolean methodLaunch, String mode, int timeout) throws CoreException {
        var manager = DebugPlugin.getDefault().getLaunchManager();
        ILaunchConfigurationType type = manager.getLaunchConfigurationType(LAUNCH_TYPE);
        if (type == null) {
            return TestRunReport.problem(FRAMEWORK, TestRunReport.Status.NOT_STARTED, "",
                    "Error: TestNG launch configuration type is not available. "
                            + "Install the TestNG Eclipse plugin and restart Eclipse.");
        }
        ILaunchConfigurationWorkingCopy copy = type.newInstance(null, TemporaryLaunchConfigurations.newName());
        copy.setAttribute(IJavaLaunchConfigurationConstants.ATTR_PROJECT_NAME, project.getElementName());
        copy.setAttribute(IJavaLaunchConfigurationConstants.ATTR_MAIN_TYPE_NAME, "org.testng.remote.RemoteTestNG");
        copy.setAttribute(PREFIX + "CLASS_TEST_LIST", selection.classNames());
        copy.setAttribute(PREFIX + "PACKAGE_TEST_LIST", List.<String>of());
        Map<String, String> classMethods = new LinkedHashMap<>();
        selection.methods().forEach((testClass, methods) -> classMethods.put(testClass.getFullyQualifiedName('.'),
                methods.stream().map(method -> method + ";").reduce("", String::concat)));
        copy.setAttribute(PREFIX + "ALL_CLASS_METHODS", classMethods);
        if (methodLaunch) {
            copy.setAttribute(PREFIX + "METHOD_TEST_LIST", selection.methods().values().stream()
                    .flatMap(Set::stream).distinct().toList());
            copy.setAttribute(PREFIX + "TYPE", TYPE_METHOD);
        } else {
            copy.setAttribute(PREFIX + "METHOD_TEST_LIST", List.<String>of());
            copy.setAttribute(PREFIX + "TYPE", TYPE_CLASS);
        }
        copy.setAttribute(PREFIX + "LOG_LEVEL", "2");
        TemporaryLaunchConfigurations.mark(copy);
        ILaunchConfiguration configuration = copy.doSave();
        try {
            return launch(uiSync, configuration, selection, mode, timeout);
        } finally {
            // Deleted now, or once the launch terminates if it is still running (timeout, interruption).
            TemporaryLaunchConfigurations.getInstance().release(configuration);
        }
    }

    private static TestRunReport launch(UISynchronizeCallable uiSync, ILaunchConfiguration configuration,
            TestNgDependencies.Selection selection, String mode, int timeout) {
        ILaunch launch = uiSync.syncCall(() -> configuration.launch(mode, new NullProgressMonitor()));
        if (launch == null) {
            return TestRunReport.problem(FRAMEWORK, TestRunReport.Status.NOT_STARTED, "",
                    "Error: The TestNG launch did not start.");
        }
        String launchIdLine = LaunchHistory.idLine(launch);
        String header = describe(selection, mode);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeout);
        try {
            while (!launch.isTerminated()) {
                if (System.nanoTime() - deadline > 0) {
                    return TestRunReport.problem(FRAMEWORK, TestRunReport.Status.TIMED_OUT, launchIdLine,
                            "Error: Test execution timed out after " + timeout + " seconds.\n" + launchIdLine + header
                                    + "The launch is still running; use its Launch ID to inspect or terminate it.\n");
                }
                Thread.sleep(POLL_MILLIS);
            }
            Optional<TestNgResults.Counts> counts = finalCounts(launch);
            return TestRunReport.testNg(launchIdLine, header + LaunchHistory.exitCodes(launch),
                    counts.map(TestNgTestLauncher::toCounts).orElse(null),
                    counts.map(TestNgResults.Counts::complete).orElse(false));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return TestRunReport.problem(FRAMEWORK, TestRunReport.Status.INTERRUPTED, launchIdLine,
                    "Error: Interrupted while waiting for the test results.\n" + launchIdLine + header);
        }
    }

    /** The results view is updated asynchronously: give it a moment to record the end of the run. */
    private static Optional<TestNgResults.Counts> finalCounts(ILaunch launch) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        Optional<TestNgResults.Counts> counts = TestNgResults.find(launch);
        while (counts.map(found -> !found.complete()).orElse(true) && System.nanoTime() - deadline < 0) {
            Thread.sleep(POLL_MILLIS);
            counts = TestNgResults.find(launch);
        }
        return counts;
    }

    /** TestNG reports errors as failures and may not expose passed tests: those stay unknown. */
    static TestCounts toCounts(TestNgResults.Counts counts) {
        Integer passed = counts.passed() == null ? null : Math.toIntExact(counts.passed());
        return new TestCounts(Math.toIntExact(counts.run()), passed, Math.toIntExact(counts.failed()), null,
                Math.toIntExact(counts.skipped()), 0);
    }

    private static String describe(TestNgDependencies.Selection selection, String mode) {
        StringBuilder sb = new StringBuilder("Framework: TestNG (").append(mode).append(" mode)\n");
        sb.append("Classes: ").append(String.join(", ", selection.classNames())).append('\n');
        selection.methods().forEach((type, methods) -> {
            if (!methods.isEmpty()) {
                sb.append("Methods of ").append(type.getElementName()).append(": ")
                        .append(String.join(", ", methods)).append('\n');
            }
        });
        if (!selection.added().isEmpty()) {
            sb.append("Added for TestNG dependencies:\n");
            selection.added().forEach(line -> sb.append("  ").append(line).append('\n'));
        }
        if (!selection.warnings().isEmpty()) {
            sb.append("Dependency warnings:\n");
            selection.warnings().forEach(line -> sb.append("  ").append(line).append('\n'));
        }
        return sb.toString();
    }


    static List<IType> sameProject(IJavaProject project, List<IType> types) throws CoreException {
        for (IType type : types) {
            if (!project.equals(type.getJavaProject())) {
                throw new IllegalArgumentException("Error: Classes '" + types.get(0).getFullyQualifiedName('.')
                        + "' and '" + type.getFullyQualifiedName('.') + "' belong to different projects.");
            }
        }
        return types;
    }
}

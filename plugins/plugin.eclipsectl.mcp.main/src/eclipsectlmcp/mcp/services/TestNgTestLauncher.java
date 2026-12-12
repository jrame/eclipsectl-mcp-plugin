package eclipsectlmcp.mcp.services;

import eclipsectlmcp.mcp.ToolExecution;
import eclipsectlmcp.tools.UISynchronizeCallable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.debug.core.DebugException;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchConfigurationType;
import org.eclipse.debug.core.ILaunchConfigurationWorkingCopy;
import org.eclipse.debug.core.model.IProcess;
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

    private TestNgTestLauncher() {
    }

    static String run(UISynchronizeCallable uiSync, IJavaProject project, TestNgDependencies.Selection selection,
            boolean methodLaunch, String mode, int timeout) throws Exception {
        var manager = DebugPlugin.getDefault().getLaunchManager();
        ILaunchConfigurationType type = manager.getLaunchConfigurationType(LAUNCH_TYPE);
        if (type == null) {
            return ToolExecution.error("Error: TestNG launch configuration type is not available. "
                    + "Install the TestNG Eclipse plugin and restart Eclipse.");
        }
        ILaunchConfigurationWorkingCopy copy = type.newInstance(null, "UnitTestService-" + UUID.randomUUID());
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
        ILaunchConfiguration configuration = copy.doSave();

        ILaunch launch = uiSync.syncCall(() -> configuration.launch(mode, new NullProgressMonitor()));
        if (launch == null) {
            return ToolExecution.error("Error: The TestNG launch did not start.");
        }
        String header = LaunchHistory.idLine(launch) + describe(selection, mode);
        long deadline = System.nanoTime() + timeout * 1_000_000_000L;
        while (!launch.isTerminated()) {
            if (System.nanoTime() > deadline) {
                return ToolExecution.error("Error: Test execution timed out after " + timeout + " seconds.\n" + header);
            }
            Thread.sleep(100);
        }
        return header + exitCodes(launch) + LaunchTestSummary.describe(launch);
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

    private static String exitCodes(ILaunch launch) {
        StringBuilder sb = new StringBuilder();
        for (IProcess process : launch.getProcesses()) {
            try {
                sb.append("Exit code: ").append(process.getExitValue()).append('\n');
            } catch (DebugException e) {
                sb.append("Exit code: unavailable\n");
            }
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

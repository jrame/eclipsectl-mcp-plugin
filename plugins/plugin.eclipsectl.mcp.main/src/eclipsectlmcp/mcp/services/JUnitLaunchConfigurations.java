package eclipsectlmcp.mcp.services;

import java.util.UUID;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchConfigurationWorkingCopy;
import org.eclipse.jdt.core.IJavaElement;
import org.eclipse.jdt.junit.launcher.JUnitLaunchShortcut;

/**
 * Builds JUnit launch configurations through Eclipse's public {@link JUnitLaunchShortcut}, so the
 * attributes are exactly the ones the JUnit launch delegate reads: the container as a JDT handle
 * identifier, the main type with '.' for nested classes, and the test name followed by the method's
 * parameter types for a single method.
 */
final class JUnitLaunchConfigurations extends JUnitLaunchShortcut {

    /** Name prefix of the configurations created by the test tools. */
    static final String NAME_PREFIX = "UnitTestService-";

    /** Test kind attribute and loader ids: the JUnit plug-in has no public constants for them. */
    static final String TEST_KIND_ATTRIBUTE = "org.eclipse.jdt.junit.TEST_KIND";
    static final String JUNIT4_TEST_KIND = "org.eclipse.jdt.junit.loader.junit4";
    static final String JUNIT5_TEST_KIND = "org.eclipse.jdt.junit.loader.junit5";

    private JUnitLaunchConfigurations() {
    }

    /**
     * Creates and saves a configuration running {@code element}: a Java project, a package fragment,
     * a type or a method.
     *
     * @param kind JUnit 4 or JUnit 5 to force the runner; {@code null} keeps Eclipse's detection from
     *            the project classpath
     */
    static ILaunchConfiguration create(IJavaElement element, LaunchConfigurationKind kind) throws CoreException {
        ILaunchConfigurationWorkingCopy copy = new JUnitLaunchConfigurations().createLaunchConfiguration(element);
        if (kind == LaunchConfigurationKind.JUNIT4) {
            copy.setAttribute(TEST_KIND_ATTRIBUTE, JUNIT4_TEST_KIND);
        } else if (kind == LaunchConfigurationKind.JUNIT5) {
            copy.setAttribute(TEST_KIND_ATTRIBUTE, JUNIT5_TEST_KIND);
        } else if (kind != null) {
            throw new IllegalArgumentException("Error: " + kind.displayName() + " is not a JUnit test kind.");
        }
        return copy.doSave();
    }

    @Override
    protected String suggestLaunchConfigurationName(IJavaElement element, String fullTestName) {
        return NAME_PREFIX + UUID.randomUUID();
    }
}

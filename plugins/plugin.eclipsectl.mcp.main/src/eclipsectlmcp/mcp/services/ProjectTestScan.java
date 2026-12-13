package eclipsectlmcp.mcp.services;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.IJavaElement;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IPackageFragment;
import org.eclipse.jdt.core.IPackageFragmentRoot;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.JavaModelException;

/**
 * The test frameworks available to a project and, when needed, its concrete test classes by framework.
 * Libraries are checked on the classpath, which is cheap; the sources are scanned once, and only when the
 * project can contain TestNG tests, since JUnit launches find their tests themselves.
 *
 * @param junitLibrary JUnit 3, 4 or 5 is on the classpath
 * @param testNgLibrary TestNG is on the classpath
 * @param testNgEngine the JUnit Platform TestNG engine is on the classpath: a JUnit launch already runs
 *            the TestNG classes
 * @param junitClasses concrete JUnit test classes, empty when the sources were not scanned
 * @param testNgClasses concrete TestNG test classes, empty when the sources were not scanned
 */
record ProjectTestScan(boolean junitLibrary, boolean testNgLibrary, boolean testNgEngine, List<IType> junitClasses,
        List<IType> testNgClasses) {

    private static final List<String> JUNIT_MARKERS = List.of("org.junit.jupiter.api.Test", "org.junit.Test",
            "junit.framework.TestCase", "org.junit.platform.suite.api.Suite");
    private static final String TESTNG_MARKER = "org.testng.annotations.Test";
    private static final String TESTNG_ENGINE = "org.junit.support.testng.engine.TestNGTestEngine";

    static ProjectTestScan of(IJavaProject project, TestFrameworkDetector detector) throws CoreException {
        boolean junit = false;
        for (String marker : JUNIT_MARKERS) {
            junit |= project.findType(marker) != null;
        }
        boolean testNg = project.findType(TESTNG_MARKER) != null;
        boolean engine = junit && testNg && project.findType(TESTNG_ENGINE) != null;
        List<IType> junitClasses = new ArrayList<>();
        List<IType> testNgClasses = new ArrayList<>();
        if (testNg && !engine) {
            for (IType type : sourceClasses(project)) {
                Set<LaunchConfigurationKind> kinds = frameworks(detector, type);
                if (kinds.contains(LaunchConfigurationKind.TESTNG)) {
                    testNgClasses.add(type);
                }
                if (kinds.contains(LaunchConfigurationKind.JUNIT4) || kinds.contains(LaunchConfigurationKind.JUNIT5)) {
                    junitClasses.add(type);
                }
            }
        }
        return new ProjectTestScan(junit, testNg, engine, junitClasses, testNgClasses);
    }

    /** Concrete classes of the project's own source folders declaring or inheriting test methods. */
    static List<IType> testClasses(IJavaProject project, TestFrameworkDetector detector) throws CoreException {
        List<IType> tests = new ArrayList<>();
        for (IType type : sourceClasses(project)) {
            if (!frameworks(detector, type).isEmpty()) {
                tests.add(type);
            }
        }
        return tests;
    }

    private static Set<LaunchConfigurationKind> frameworks(TestFrameworkDetector detector, IType type) {
        try {
            return detector.testFrameworks(type);
        } catch (JavaModelException | RuntimeException e) {
            // An unreadable type is not reported as a test.
            return Set.of();
        }
    }

    private static List<IType> sourceClasses(IJavaProject project) throws JavaModelException {
        List<IType> classes = new ArrayList<>();
        for (IPackageFragmentRoot root : project.getPackageFragmentRoots()) {
            if (root.getKind() != IPackageFragmentRoot.K_SOURCE || !project.equals(root.getJavaProject())) {
                continue;
            }
            for (IJavaElement child : root.getChildren()) {
                if (child instanceof IPackageFragment fragment) {
                    for (ICompilationUnit unit : fragment.getCompilationUnits()) {
                        for (IType type : unit.getAllTypes()) {
                            if (TestFrameworkDetector.isRunnableClass(type)) {
                                classes.add(type);
                            }
                        }
                    }
                }
            }
        }
        return classes;
    }
}

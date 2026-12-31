package eclipsectlmcp.mcp.services;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.IPackageFragment;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.JavaModelException;

/**
 * Chooses the test framework of a run: the requested type, or the single framework detected in the
 * targeted classes. One instance per tool call, so detection results are cached but never stale.
 */
final class TestKindSelector {

    private final JavaLaunchTargetResolver resolver = new JavaLaunchTargetResolver();
    private final TestFrameworkDetector detector = new TestFrameworkDetector();

    /** AUTO for a blank type, otherwise a test kind; JAVA is refused. */
    static LaunchConfigurationKind requested(String type) {
        LaunchConfigurationKind requested = type == null || type.isBlank()
                ? LaunchConfigurationKind.AUTO : LaunchConfigurationKind.parse(type);
        if (requested == LaunchConfigurationKind.JAVA) {
            throw new IllegalArgumentException("Error: type must be auto, junit4, junit5 or testng.");
        }
        return requested;
    }

    /** Explicitly named classes: each must be a test class, and all of the same framework. */
    LaunchConfigurationKind forClasses(String type, List<IType> classes) throws CoreException {
        LaunchConfigurationKind requested = requested(type);
        if (requested != LaunchConfigurationKind.AUTO) {
            return requested;
        }
        Set<LaunchConfigurationKind> kinds = EnumSet.noneOf(LaunchConfigurationKind.class);
        for (IType candidate : classes) {
            LaunchConfigurationKind kind = resolver.detectKind(candidate, detector);
            if (kind == LaunchConfigurationKind.JAVA) {
                throw new IllegalArgumentException("Error: '" + candidate.getFullyQualifiedName('.')
                        + "' is not a JUnit or TestNG test class.");
            }
            kinds.add(kind);
        }
        return single(kinds);
    }

    /**
     * The classes of a package: only classes declaring or inheriting test methods count, so helpers that
     * merely import a framework do not make the package ambiguous. {@code null} when no test was detected:
     * Eclipse then chooses the JUnit runner from the project classpath.
     */
    LaunchConfigurationKind forPackage(String type, List<IType> classes) {
        LaunchConfigurationKind requested = requested(type);
        if (requested != LaunchConfigurationKind.AUTO) {
            return requested;
        }
        Set<LaunchConfigurationKind> kinds = EnumSet.noneOf(LaunchConfigurationKind.class);
        for (IType candidate : classes) {
            kinds.addAll(frameworks(candidate));
        }
        return kinds.isEmpty() ? null : single(kinds);
    }

    /** The concrete classes among {@code classes} that have tests of {@code kind}. */
    List<IType> testClasses(List<IType> classes, LaunchConfigurationKind kind) throws JavaModelException {
        List<IType> tests = new ArrayList<>();
        for (IType candidate : classes) {
            if (TestFrameworkDetector.isRunnableClass(candidate) && frameworks(candidate).contains(kind)) {
                tests.add(candidate);
            }
        }
        return tests;
    }

    /**
     * The fragment to launch for a package: the JUnit delegate only searches the source folder of the
     * fragment it is given, so a package split between src/main/java and src/test/java must be launched
     * through the folder holding the tests. A JUnit 5 run selects the package by name, so it also runs the
     * tests of the package found in the other source folders.
     */
    IPackageFragment junitContainer(String packageName, List<IPackageFragment> fragments,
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
                    + "source folder: run the classes separately or the whole project.");
        }
        return withTests.get(0);
    }

    /** Every class of the given package fragments, nested classes included. */
    static List<IType> classesOf(List<IPackageFragment> fragments) throws JavaModelException {
        List<IType> types = new ArrayList<>();
        for (IPackageFragment fragment : fragments) {
            for (ICompilationUnit unit : fragment.getCompilationUnits()) {
                types.addAll(List.of(unit.getAllTypes()));
            }
        }
        return types;
    }

    private boolean containsJUnitTests(IPackageFragment fragment) throws JavaModelException {
        for (ICompilationUnit unit : fragment.getCompilationUnits()) {
            for (IType candidate : unit.getAllTypes()) {
                Set<LaunchConfigurationKind> kinds = frameworks(candidate);
                if (kinds.contains(LaunchConfigurationKind.JUNIT4) || kinds.contains(LaunchConfigurationKind.JUNIT5)) {
                    return true;
                }
            }
        }
        return false;
    }

    private Set<LaunchConfigurationKind> frameworks(IType type) {
        try {
            return detector.testFrameworks(type);
        } catch (JavaModelException | RuntimeException e) {
            return Set.of();
        }
    }

    private static LaunchConfigurationKind single(Set<LaunchConfigurationKind> kinds) {
        if (kinds.size() > 1) {
            throw new IllegalArgumentException("Error: Several test frameworks were detected (" + kinds.stream()
                    .map(LaunchConfigurationKind::value).toList() + "). Pass type explicitly.");
        }
        return kinds.iterator().next();
    }
}

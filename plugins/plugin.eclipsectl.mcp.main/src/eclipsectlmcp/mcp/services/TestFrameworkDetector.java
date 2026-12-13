package eclipsectlmcp.mcp.services;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.jdt.core.Flags;
import org.eclipse.jdt.core.IAnnotation;
import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.IImportDeclaration;
import org.eclipse.jdt.core.IMethod;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.JavaModelException;

/**
 * Detects test frameworks from the annotations a type really uses, resolved like the compiler does
 * (resolved name first, then single-type imports, wildcard imports only for unresolved framework names),
 * and from the test methods it inherits. One instance caches its lookups: create one per operation.
 */
final class TestFrameworkDetector {

    /** Annotations that make a class runnable as a test, by framework. */
    private static final Map<String, LaunchConfigurationKind> TEST_MARKERS = Map.ofEntries(
            Map.entry("org.junit.jupiter.api.Test", LaunchConfigurationKind.JUNIT5),
            Map.entry("org.junit.jupiter.api.RepeatedTest", LaunchConfigurationKind.JUNIT5),
            Map.entry("org.junit.jupiter.api.TestFactory", LaunchConfigurationKind.JUNIT5),
            Map.entry("org.junit.jupiter.api.TestTemplate", LaunchConfigurationKind.JUNIT5),
            Map.entry("org.junit.jupiter.params.ParameterizedTest", LaunchConfigurationKind.JUNIT5),
            Map.entry("org.junit.platform.suite.api.Suite", LaunchConfigurationKind.JUNIT5),
            Map.entry("org.junit.Test", LaunchConfigurationKind.JUNIT4),
            Map.entry("org.junit.runner.RunWith", LaunchConfigurationKind.JUNIT4),
            Map.entry("org.testng.annotations.Test", LaunchConfigurationKind.TESTNG),
            Map.entry("org.testng.annotations.Factory", LaunchConfigurationKind.TESTNG));

    /** Simple names of framework annotations, the only ones resolved through wildcard imports. */
    private static final Set<String> FRAMEWORK_SIMPLE_NAMES = Set.of("Test", "RepeatedTest", "TestFactory",
            "TestTemplate", "ParameterizedTest", "Suite", "RunWith", "Factory", "Nested", "Disabled", "Ignore",
            "BeforeEach", "AfterEach", "BeforeAll", "AfterAll", "Before", "After", "BeforeClass", "AfterClass",
            "BeforeMethod", "AfterMethod", "BeforeTest", "AfterTest", "BeforeSuite", "AfterSuite", "BeforeGroups",
            "AfterGroups", "DataProvider", "ExtendWith", "Tag", "DisplayName", "Rule", "ClassRule");

    private static final String JUNIT3_TEST_CASE = "junit.framework.TestCase";
    private static final int MAX_SUPERTYPES = 32;

    private final Map<String, List<String>> resolvedAnnotations = new HashMap<>();
    private final Map<String, Set<LaunchConfigurationKind>> inheritedByType = new HashMap<>();

    /** The framework a qualified type name belongs to, or {@code null}. */
    static LaunchConfigurationKind frameworkKind(String qualifiedName) {
        if (qualifiedName.startsWith("org.junit.jupiter.") || qualifiedName.startsWith("org.junit.platform.")) {
            return LaunchConfigurationKind.JUNIT5;
        }
        if (qualifiedName.startsWith("org.junit.") || qualifiedName.startsWith("junit.framework.")) {
            return LaunchConfigurationKind.JUNIT4;
        }
        if (qualifiedName.startsWith("org.testng.")) {
            return LaunchConfigurationKind.TESTNG;
        }
        return null;
    }

    /**
     * Frameworks whose test markers the type declares on itself or its methods, or else inherits from its
     * superclasses and interfaces (abstract base tests, JUnit 3 {@code TestCase}). Empty for non-tests.
     */
    Set<LaunchConfigurationKind> testFrameworks(IType type) throws JavaModelException {
        Set<LaunchConfigurationKind> own = declaredFrameworks(type, true);
        return own.isEmpty() ? inheritedFrameworks(type) : own;
    }

    /** Frameworks of every framework annotation the type declares on itself or its methods. */
    Set<LaunchConfigurationKind> annotationFrameworks(IType type) throws JavaModelException {
        return declaredFrameworks(type, false);
    }

    /** Frameworks of the test markers inherited from the supertypes of {@code type}. */
    Set<LaunchConfigurationKind> inheritedFrameworks(IType type) throws JavaModelException {
        Set<LaunchConfigurationKind> cached = inheritedByType.get(type.getHandleIdentifier());
        if (cached != null) {
            return cached;
        }
        Set<LaunchConfigurationKind> kinds = EnumSet.noneOf(LaunchConfigurationKind.class);
        Set<String> visited = new HashSet<>();
        List<IType> pending = new ArrayList<>(supertypes(type));
        while (!pending.isEmpty() && visited.size() < MAX_SUPERTYPES) {
            IType supertype = pending.remove(0);
            if (!visited.add(supertype.getHandleIdentifier())) {
                continue;
            }
            if (JUNIT3_TEST_CASE.equals(supertype.getFullyQualifiedName('.'))) {
                kinds.add(LaunchConfigurationKind.JUNIT4);
                continue;
            }
            Set<LaunchConfigurationKind> declared = declaredFrameworks(supertype, true);
            if (declared.isEmpty()) {
                pending.addAll(supertypes(supertype));
            } else {
                kinds.addAll(declared);
            }
        }
        inheritedByType.put(type.getHandleIdentifier(), kinds);
        return kinds;
    }

    /** A concrete class that a test runner can instantiate. */
    static boolean isRunnableClass(IType type) throws JavaModelException {
        return type.isClass() && !Flags.isAbstract(type.getFlags()) && !type.isAnonymous() && !type.isLocal();
    }

    private Set<LaunchConfigurationKind> declaredFrameworks(IType type, boolean markersOnly) throws JavaModelException {
        Set<LaunchConfigurationKind> kinds = EnumSet.noneOf(LaunchConfigurationKind.class);
        addAnnotationKinds(type, type.getAnnotations(), markersOnly, kinds);
        for (IMethod method : type.getMethods()) {
            addAnnotationKinds(type, method.getAnnotations(), markersOnly, kinds);
        }
        return kinds;
    }

    private void addAnnotationKinds(IType type, IAnnotation[] annotations, boolean markersOnly,
            Set<LaunchConfigurationKind> kinds) throws JavaModelException {
        for (IAnnotation annotation : annotations) {
            for (String qualifiedName : qualifiedNames(type, annotation.getElementName())) {
                LaunchConfigurationKind kind = markersOnly ? TEST_MARKERS.get(qualifiedName)
                        : frameworkKind(qualifiedName);
                if (kind != null) {
                    kinds.add(kind);
                }
            }
        }
    }

    /** The qualified names an annotation reference may denote; usually exactly one. */
    private List<String> qualifiedNames(IType type, String name) throws JavaModelException {
        if (type.isBinary()) {
            return List.of(name);
        }
        ICompilationUnit unit = type.getCompilationUnit();
        String key = (unit == null ? type.getHandleIdentifier() : unit.getHandleIdentifier()) + '#' + name;
        List<String> cached = resolvedAnnotations.get(key);
        if (cached == null) {
            cached = resolveAnnotation(type, unit, name);
            resolvedAnnotations.put(key, cached);
        }
        return cached;
    }

    private static List<String> resolveAnnotation(IType type, ICompilationUnit unit, String name)
            throws JavaModelException {
        String[][] resolved = type.resolveType(name);
        if (resolved != null) {
            List<String> names = new ArrayList<>();
            for (String[] parts : resolved) {
                names.add(parts[0].isEmpty() ? parts[1] : parts[0] + '.' + parts[1]);
            }
            return names;
        }
        if (name.indexOf('.') >= 0) {
            return List.of(name);
        }
        // Unresolved (incomplete classpath): rely on the imports, as the compiler would.
        List<String> exact = new ArrayList<>();
        List<String> wildcard = new ArrayList<>();
        if (unit != null) {
            for (IImportDeclaration declaration : unit.getImports()) {
                if (Flags.isStatic(declaration.getFlags())) {
                    continue;
                }
                String imported = declaration.getElementName();
                if (imported.endsWith(".*")) {
                    if (FRAMEWORK_SIMPLE_NAMES.contains(name)) {
                        wildcard.add(imported.substring(0, imported.length() - 1) + name);
                    }
                } else if (imported.endsWith('.' + name)) {
                    exact.add(imported);
                }
            }
        }
        return exact.isEmpty() ? wildcard : exact;
    }

    /** Superclass first, then interfaces, resolved in the context of {@code type}. */
    private static List<IType> supertypes(IType type) throws JavaModelException {
        List<String> names = new ArrayList<>();
        if (type.getSuperclassName() != null) {
            names.add(type.getSuperclassName());
        }
        names.addAll(List.of(type.getSuperInterfaceNames()));
        List<IType> supertypes = new ArrayList<>();
        for (String name : names) {
            IType supertype = resolveType(type, erase(name));
            if (supertype != null && !supertype.getFullyQualifiedName('.').startsWith("java.")) {
                supertypes.add(supertype);
            }
        }
        return supertypes;
    }

    private static IType resolveType(IType context, String name) throws JavaModelException {
        if (context.isBinary()) {
            return context.getJavaProject().findType(name.replace('$', '.'));
        }
        String[][] resolved = context.resolveType(name);
        if (resolved != null && resolved.length == 1) {
            return context.getJavaProject().findType(resolved[0][0], resolved[0][1].replace('$', '.'));
        }
        return name.indexOf('.') >= 0 ? context.getJavaProject().findType(name) : null;
    }

    private static String erase(String typeName) {
        int generic = typeName.indexOf('<');
        return (generic < 0 ? typeName : typeName.substring(0, generic)).trim();
    }
}

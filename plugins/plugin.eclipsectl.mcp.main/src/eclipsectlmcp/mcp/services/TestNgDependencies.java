package eclipsectlmcp.mcp.services;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.jdt.core.Flags;
import org.eclipse.jdt.core.IAnnotatable;
import org.eclipse.jdt.core.IAnnotation;
import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.IField;
import org.eclipse.jdt.core.IImportDeclaration;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IMemberValuePair;
import org.eclipse.jdt.core.IMethod;
import org.eclipse.jdt.core.IPackageFragment;
import org.eclipse.jdt.core.IPackageFragmentRoot;
import org.eclipse.jdt.core.IType;

/**
 * Computes which TestNG classes and methods a run needs, from the {@code groups},
 * {@code dependsOnGroups} and {@code dependsOnMethods} attributes in the project's sources,
 * like "Run As &gt; TestNG" does, but without UI. Class-level attributes apply to every method of the
 * declaring class. Inherited test methods belong to each concrete subclass, which is the class TestNG
 * runs: abstract classes never provide a group by themselves.
 */
final class TestNgDependencies {

    private static final String ANNOTATIONS = "org.testng.annotations.";
    private static final Set<String> TESTNG_ANNOTATIONS = Set.of("Test", "BeforeGroups", "AfterGroups",
            "BeforeMethod", "AfterMethod", "BeforeClass", "AfterClass", "BeforeTest", "AfterTest",
            "BeforeSuite", "AfterSuite");
    private static final int MAX_SUPERCLASSES = 32;

    /** Methods of one class to run; an empty set means the whole class. */
    record Selection(Map<IType, Set<String>> methods, List<String> added, List<String> warnings) {
        List<String> classNames() {
            return methods.keySet().stream().map(type -> type.getFullyQualifiedName('.')).toList();
        }
    }

    /** A class-level declaration ({@code method == null}) or a test/configuration method run by {@code type}. */
    private record Node(IType type, IMethod method, Set<String> groups, Set<String> dependsOnGroups,
            Set<String> dependsOnMethods) { }

    /** What a type declares itself, shared by every subclass inheriting its methods. */
    private record Declared(Node classLevel, List<Node> methods) { }

    private final IJavaProject project;
    private final Map<IType, List<Node>> nodesByType = new LinkedHashMap<>();
    private final Map<String, List<Node>> methodsByOwner = new HashMap<>();
    private final List<Node> groupMembers = new ArrayList<>();
    private final Map<String, List<Node>> providersByGroup = new HashMap<>();
    private final Map<String, Declared> declaredByType = new HashMap<>();
    private final List<String> warnings = new ArrayList<>();

    private TestNgDependencies(IJavaProject project) {
        this.project = project;
    }

    /** Whole classes, plus every class providing a group or method they depend on, transitively. */
    static Selection forClasses(IJavaProject project, List<IType> roots) throws CoreException {
        TestNgDependencies index = index(project);
        Map<IType, Set<String>> selected = new LinkedHashMap<>();
        List<String> added = new ArrayList<>();
        Deque<IType> queue = new ArrayDeque<>(roots);
        roots.forEach(type -> selected.put(type, Set.of()));
        while (!queue.isEmpty()) {
            IType type = queue.pop();
            for (Node node : index.nodesOf(type)) {
                for (Node dependency : index.dependencies(node)) {
                    if (selected.putIfAbsent(dependency.type(), Set.of()) == null) {
                        queue.add(dependency.type());
                        added.add(dependency.type().getFullyQualifiedName('.') + " (" + index.reason(node, dependency) + ")");
                    }
                }
            }
        }
        return new Selection(selected, added, index.warnings);
    }

    /** One test method plus the methods it depends on, transitively, across classes. */
    static Selection forMethod(IJavaProject project, IType type, String methodName) throws CoreException {
        TestNgDependencies index = index(project);
        List<Node> start = index.nodesOf(type).stream()
                .filter(node -> node.method() != null && node.method().getElementName().equals(methodName))
                .toList();
        Map<IType, Set<String>> selected = new LinkedHashMap<>();
        selected.put(type, new LinkedHashSet<>(Set.of(methodName)));
        List<String> added = new ArrayList<>();
        Set<Node> seen = new LinkedHashSet<>(start);
        Deque<Node> queue = new ArrayDeque<>(start);
        while (!queue.isEmpty()) {
            Node node = queue.pop();
            for (Node dependency : index.dependencies(node)) {
                if (dependency.method() == null || !seen.add(dependency)) {
                    continue;
                }
                queue.add(dependency);
                if (selected.computeIfAbsent(dependency.type(), ignored -> new LinkedHashSet<>())
                        .add(dependency.method().getElementName())) {
                    added.add(dependency.type().getFullyQualifiedName('.') + "#" + dependency.method().getElementName()
                            + " (" + index.reason(node, dependency) + ")");
                }
            }
        }
        return new Selection(selected, added, index.warnings);
    }

    /**
     * Indexes the classes of the project's own source folders that use TestNG, then the classes that only
     * inherit from them. Units are read through the Java model once; their text is never loaded.
     */
    private static TestNgDependencies index(IJavaProject project) throws CoreException {
        TestNgDependencies index = new TestNgDependencies(project);
        List<IType> others = new ArrayList<>();
        Set<String> indexedNames = new HashSet<>();
        for (IPackageFragmentRoot root : project.getPackageFragmentRoots()) {
            if (root.getKind() != IPackageFragmentRoot.K_SOURCE || !project.equals(root.getJavaProject())) {
                continue;
            }
            for (var child : root.getChildren()) {
                if (child instanceof IPackageFragment fragment) {
                    for (ICompilationUnit unit : fragment.getCompilationUnits()) {
                        boolean testNg = usesTestNg(unit);
                        for (IType type : unit.getAllTypes()) {
                            if (!type.isClass()) {
                                continue;
                            }
                            if (testNg) {
                                index.nodesOf(type);
                                indexedNames.add(type.getElementName());
                            } else if (type.getSuperclassName() != null) {
                                others.add(type);
                            }
                        }
                    }
                }
            }
        }
        index.addSubclasses(others, indexedNames);
        return index;
    }

    /** Classes without TestNG annotations that inherit test methods from indexed classes, transitively. */
    private void addSubclasses(List<IType> candidates, Set<String> indexedNames) throws CoreException {
        boolean added = true;
        while (added) {
            added = false;
            for (var iterator = candidates.iterator(); iterator.hasNext();) {
                IType type = iterator.next();
                // Cheap name check first: only resolve superclasses named like an indexed class.
                if (indexedNames.contains(simpleName(type.getSuperclassName()))) {
                    IType superclass = superclass(type);
                    if (superclass != null && nodesByType.containsKey(superclass)) {
                        nodesOf(type);
                        indexedNames.add(type.getElementName());
                        iterator.remove();
                        added = true;
                    }
                }
            }
        }
    }

    /** The nodes run by {@code type}: its own, then the methods it inherits and does not override. */
    private List<Node> nodesOf(IType type) throws CoreException {
        List<Node> existing = nodesByType.get(type);
        if (existing != null) {
            return existing;
        }
        Declared own = declared(type);
        List<Node> nodes = new ArrayList<>();
        nodes.add(own.classLevel());
        nodes.addAll(own.methods());
        Set<String> names = new HashSet<>();
        for (IMethod method : type.getMethods()) {
            names.add(method.getElementName());
        }
        IType current = superclass(type);
        for (int depth = 0; current != null && depth < MAX_SUPERCLASSES; depth++) {
            for (Node inherited : declared(current).methods()) {
                if (!names.contains(inherited.method().getElementName())) {
                    nodes.add(new Node(type, inherited.method(), inherited.groups(), inherited.dependsOnGroups(),
                            inherited.dependsOnMethods()));
                }
            }
            for (IMethod method : current.getMethods()) {
                names.add(method.getElementName());
            }
            current = superclass(current);
        }
        nodesByType.put(type, nodes);
        boolean concrete = TestFrameworkDetector.isRunnableClass(type);
        for (Node node : nodes) {
            if (node.method() != null) {
                methodsByOwner.computeIfAbsent(type.getFullyQualifiedName('.'), ignored -> new ArrayList<>()).add(node);
                if (concrete && !node.groups().isEmpty()) {
                    groupMembers.add(node);
                }
            }
        }
        providersByGroup.clear();
        return nodes;
    }

    /** Class-level attributes and the TestNG methods declared by {@code type}, cached per type. */
    private Declared declared(IType type) throws CoreException {
        Declared cached = declaredByType.get(type.getHandleIdentifier());
        if (cached != null) {
            return cached;
        }
        ICompilationUnit unit = type.getCompilationUnit();
        Node classLevel = node(unit, type, null, type);
        boolean classTest = hasTestNgAnnotation(unit, type, true);
        List<Node> methods = new ArrayList<>();
        for (IMethod method : type.getMethods()) {
            // A class-level @Test turns the public methods into tests; other methods need their own annotation.
            boolean test = hasTestNgAnnotation(unit, method, false)
                    || (classTest && Flags.isPublic(method.getFlags()) && !method.isConstructor());
            if (!test) {
                continue;
            }
            Node own = node(unit, type, method, method);
            Set<String> groups = new LinkedHashSet<>(own.groups());
            groups.addAll(classLevel.groups());
            Set<String> dependsOnGroups = new LinkedHashSet<>(own.dependsOnGroups());
            dependsOnGroups.addAll(classLevel.dependsOnGroups());
            Set<String> dependsOnMethods = new LinkedHashSet<>(own.dependsOnMethods());
            dependsOnMethods.addAll(classLevel.dependsOnMethods());
            methods.add(new Node(type, method, groups, dependsOnGroups, dependsOnMethods));
        }
        Declared declared = new Declared(classLevel, methods);
        declaredByType.put(type.getHandleIdentifier(), declared);
        return declared;
    }

    private Node node(ICompilationUnit unit, IType type, IMethod method, IAnnotatable annotated) throws CoreException {
        Set<String> groups = new LinkedHashSet<>();
        Set<String> dependsOnGroups = new LinkedHashSet<>();
        Set<String> dependsOnMethods = new LinkedHashSet<>();
        for (IAnnotation annotation : annotated.getAnnotations()) {
            if (!isTestNg(unit, annotation.getElementName())) {
                continue;
            }
            for (IMemberValuePair pair : annotation.getMemberValuePairs()) {
                Set<String> target = switch (pair.getMemberName()) {
                    case "groups" -> groups;
                    case "dependsOnGroups" -> dependsOnGroups;
                    case "dependsOnMethods" -> dependsOnMethods;
                    default -> null;
                };
                if (target != null) {
                    target.addAll(strings(type, pair));
                }
            }
        }
        return new Node(type, method, groups, dependsOnGroups, dependsOnMethods);
    }

    private List<Node> dependencies(Node node) throws CoreException {
        List<Node> found = new ArrayList<>();
        for (String group : node.dependsOnGroups()) {
            List<Node> providers = providersByGroup.computeIfAbsent(group, expression -> groupMembers.stream()
                    .filter(candidate -> matchesGroup(candidate.groups(), expression)).toList());
            if (providers.isEmpty()) {
                warn("No source method in group '" + group + "' required by " + describe(node));
            }
            found.addAll(providers);
        }
        for (String name : node.dependsOnMethods()) {
            int dot = name.lastIndexOf('.');
            String owner = dot < 0 ? node.type().getFullyQualifiedName('.') : name.substring(0, dot);
            String method = name.substring(dot + 1);
            List<Node> providers = methodsOf(owner).stream()
                    .filter(candidate -> candidate.method().getElementName().matches(globToRegex(method)))
                    .toList();
            if (providers.isEmpty()) {
                warn("Method '" + name + "' required by " + describe(node) + " was not found in the sources");
            }
            found.addAll(providers);
        }
        return found;
    }

    /** Method nodes of a class named in dependsOnMethods, indexing it on demand. */
    private List<Node> methodsOf(String owner) throws CoreException {
        List<Node> methods = methodsByOwner.get(owner);
        if (methods == null) {
            IType type = project.findType(owner);
            if (type != null && !type.isBinary() && project.equals(type.getJavaProject())) {
                nodesOf(type);
                methods = methodsByOwner.get(owner);
            }
        }
        return methods == null ? List.of() : methods;
    }

    private String reason(Node from, Node to) {
        for (String group : from.dependsOnGroups()) {
            if (matchesGroup(to.groups(), group)) {
                return "group '" + group + "' required by " + describe(from);
            }
        }
        return "method required by " + describe(from);
    }

    private static String describe(Node node) {
        String type = node.type().getFullyQualifiedName('.');
        return node.method() == null ? type : type + "#" + node.method().getElementName();
    }

    /** TestNG accepts regular expressions in dependsOnGroups (e.g. "init.*"). */
    private static boolean matchesGroup(Set<String> groups, String expression) {
        for (String group : groups) {
            if (group.equals(expression) || safeMatches(group, expression)) {
                return true;
            }
        }
        return false;
    }

    private static boolean safeMatches(String value, String regex) {
        try {
            return value.matches(regex);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static String globToRegex(String name) {
        return java.util.regex.Pattern.quote(name).replace("*", "\\E.*\\Q");
    }

    private List<String> strings(IType type, IMemberValuePair pair) throws CoreException {
        Object value = pair.getValue();
        Object[] values = value instanceof Object[] array ? array : new Object[] { value };
        List<String> result = new ArrayList<>();
        for (Object item : values) {
            if (item == null) {
                continue;
            }
            if (pair.getValueKind() == IMemberValuePair.K_STRING && item instanceof String text) {
                result.add(text);
                continue;
            }
            String constant = constant(type, item.toString());
            if (constant != null) {
                result.add(constant);
            } else {
                warn("Could not resolve " + pair.getMemberName() + " value '" + item + "' in "
                        + type.getFullyQualifiedName('.'));
            }
        }
        return result;
    }

    /** Resolves {@code NAME} or {@code Type.NAME} to a String constant declared in the sources. */
    private static String constant(IType type, String reference) throws CoreException {
        int dot = reference.lastIndexOf('.');
        IType owner = type;
        if (dot >= 0) {
            String[][] resolved = type.resolveType(reference.substring(0, dot));
            owner = resolved == null || resolved.length != 1 ? null
                    : type.getJavaProject().findType(resolved[0][0], resolved[0][1].replace('$', '.'));
        }
        if (owner == null) {
            return null;
        }
        IField field = owner.getField(reference.substring(dot + 1));
        Object constant = field.exists() ? field.getConstant() : null;
        if (constant instanceof String literal && literal.length() >= 2 && literal.startsWith("\"")
                && literal.endsWith("\"")) {
            return literal.substring(1, literal.length() - 1);
        }
        return null;
    }

    private static IType superclass(IType type) throws CoreException {
        String name = type.getSuperclassName();
        if (name == null) {
            return null;
        }
        int generic = name.indexOf('<');
        name = (generic < 0 ? name : name.substring(0, generic)).trim();
        IType superclass;
        if (type.isBinary()) {
            superclass = type.getJavaProject().findType(name.replace('$', '.'));
        } else {
            String[][] resolved = type.resolveType(name);
            superclass = resolved == null || resolved.length != 1 ? null
                    : type.getJavaProject().findType(resolved[0][0], resolved[0][1].replace('$', '.'));
        }
        return superclass == null || superclass.getFullyQualifiedName('.').startsWith("java.") ? null : superclass;
    }

    private static String simpleName(String typeName) {
        int generic = typeName.indexOf('<');
        String erased = (generic < 0 ? typeName : typeName.substring(0, generic)).trim();
        return erased.substring(erased.lastIndexOf('.') + 1);
    }

    /** Imports TestNG, or uses a fully qualified TestNG annotation; read from the unit's structure. */
    private static boolean usesTestNg(ICompilationUnit unit) throws CoreException {
        for (IImportDeclaration declaration : unit.getImports()) {
            if (declaration.getElementName().startsWith("org.testng.")) {
                return true;
            }
        }
        for (IType type : unit.getAllTypes()) {
            if (hasQualifiedTestNgAnnotation(type)) {
                return true;
            }
            for (IMethod method : type.getMethods()) {
                if (hasQualifiedTestNgAnnotation(method)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean hasQualifiedTestNgAnnotation(IAnnotatable annotated) throws CoreException {
        for (IAnnotation annotation : annotated.getAnnotations()) {
            if (annotation.getElementName().startsWith(ANNOTATIONS)) {
                return true;
            }
        }
        return false;
    }

    /** A TestNG annotation, or with {@code testOnly} the TestNG {@code @Test} annotation. */
    private static boolean hasTestNgAnnotation(ICompilationUnit unit, IAnnotatable annotated, boolean testOnly)
            throws CoreException {
        for (IAnnotation annotation : annotated.getAnnotations()) {
            String name = annotation.getElementName();
            if (isTestNg(unit, name) && (!testOnly || name.equals("Test") || name.equals(ANNOTATIONS + "Test"))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isTestNg(ICompilationUnit unit, String annotationName) throws CoreException {
        if (annotationName.startsWith(ANNOTATIONS)) {
            return TESTNG_ANNOTATIONS.contains(annotationName.substring(ANNOTATIONS.length()));
        }
        if (unit == null || !TESTNG_ANNOTATIONS.contains(annotationName)) {
            return false;
        }
        for (IImportDeclaration declaration : unit.getImports()) {
            String name = declaration.getElementName();
            if (name.equals(ANNOTATIONS + annotationName) || name.equals(ANNOTATIONS + "*")) {
                return true;
            }
        }
        return false;
    }

    private void warn(String message) {
        if (!warnings.contains(message)) {
            warnings.add(message);
        }
    }
}

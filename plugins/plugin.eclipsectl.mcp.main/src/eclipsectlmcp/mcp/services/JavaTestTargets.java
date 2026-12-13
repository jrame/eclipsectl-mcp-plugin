package eclipsectlmcp.mcp.services;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.jdt.core.IAnnotation;
import org.eclipse.jdt.core.IJavaElement;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IMethod;
import org.eclipse.jdt.core.IPackageFragment;
import org.eclipse.jdt.core.IPackageFragmentRoot;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.core.JavaModelException;
import org.eclipse.jdt.core.Signature;
import org.eclipse.jdt.core.search.IJavaSearchConstants;
import org.eclipse.jdt.core.search.IJavaSearchScope;
import org.eclipse.jdt.core.search.SearchEngine;
import org.eclipse.jdt.core.search.SearchPattern;
import org.eclipse.jdt.core.search.TypeNameMatch;
import org.eclipse.jdt.core.search.TypeNameMatchRequestor;

/**
 * Resolves test classes, methods and packages from a simple or fully qualified name, in one project
 * or across the open Java projects of the workspace. Only source elements are considered,
 * so a class reached through another project's classpath or a JAR is never selected.
 */
final class JavaTestTargets {

    private static final int MAX_LISTED = 10;
    private static final Set<String> TEST_ANNOTATIONS = Set.of("Test", "ParameterizedTest", "RepeatedTest",
            "TestFactory", "TestTemplate");

    private JavaTestTargets() {
    }

    /** Returns the single source type matching {@code className}, or throws a readable error. */
    static IType resolveType(String projectName, String className) throws CoreException {
        IJavaProject project = isBlank(projectName) ? null : javaProject(projectName);
        String where = project == null ? "the workspace" : "project '" + projectName + "'";
        List<IType> matches = searchSourceTypes(project, className);
        if (matches.isEmpty() && className.contains(".")) {
            // Nested types such as Outer.Inner are not split correctly into package and type name.
            for (IJavaProject candidate : project == null ? openJavaProjects() : List.of(project)) {
                IType type = candidate.findType(className);
                if (isSourceIn(type, candidate)) {
                    matches.add(type);
                }
            }
        }
        if (matches.isEmpty()) {
            throw new IllegalArgumentException("Error: Class '" + className + "' not found in " + where + ".");
        }
        if (matches.size() > 1) {
            List<String> names = new ArrayList<>();
            for (IType type : matches) {
                names.add(type.getFullyQualifiedName('.') + " (project " + type.getJavaProject().getElementName() + ")");
            }
            throw new IllegalArgumentException(ambiguous("class '" + className + "'", where, names,
                    "Pass the fully qualified class name or the project name."));
        }
        return matches.get(0);
    }

    /**
     * Returns every source folder's fragment of the package named {@code packageName}, in classpath
     * order, from the single project that declares it, or throws a readable error. A package split
     * across several source folders (src/main/java and src/test/java) yields one fragment per folder.
     */
    static List<IPackageFragment> resolvePackageFragments(String projectName, String packageName) throws CoreException {
        IJavaProject project = isBlank(projectName) ? null : javaProject(projectName);
        String where = project == null ? "the workspace" : "project '" + projectName + "'";
        Map<IJavaProject, List<IPackageFragment>> found = new LinkedHashMap<>();
        for (IJavaProject candidate : project == null ? openJavaProjects() : List.of(project)) {
            List<IPackageFragment> fragments = sourcePackages(candidate, packageName);
            if (!fragments.isEmpty()) {
                found.put(candidate, fragments);
            }
        }
        if (found.isEmpty()) {
            throw new IllegalArgumentException("Error: Package '" + packageName + "' not found in " + where + ".");
        }
        if (found.size() > 1) {
            List<String> names = new ArrayList<>();
            for (IJavaProject candidate : found.keySet()) {
                names.add(candidate.getElementName());
            }
            throw new IllegalArgumentException(ambiguous("package '" + packageName + "'", where, names,
                    "Pass the project name."));
        }
        return found.values().iterator().next();
    }

    /**
     * Returns the single method of {@code type} matching {@code spec}: a method name, or a name followed
     * by its parameter types such as {@code check(int, String)} (simple or qualified names, generics
     * ignored). An overloaded name without parameter types resolves only when exactly one overload is
     * annotated as a test.
     */
    static IMethod resolveMethod(IType type, String spec) throws JavaModelException {
        String text = spec.trim();
        int open = text.indexOf('(');
        if (open == 0 || (open > 0 && !text.endsWith(")"))) {
            throw new IllegalArgumentException("Error: Invalid method '" + spec
                    + "'. Use a method name, or a name with parameter types such as check(int, String).");
        }
        String name = open < 0 ? text : text.substring(0, open).trim();
        List<String> wanted = open < 0 ? null : parameterNames(text.substring(open + 1, text.length() - 1));
        String owner = "class '" + type.getFullyQualifiedName('.') + "'";
        List<IMethod> named = new ArrayList<>();
        for (IMethod method : type.getMethods()) {
            if (method.getElementName().equals(name) && !method.isConstructor()) {
                named.add(method);
            }
        }
        List<IMethod> candidates = new ArrayList<>();
        for (IMethod method : named) {
            if (wanted == null || wanted.equals(simpleParameterTypes(method))) {
                candidates.add(method);
            }
        }
        if (wanted == null && candidates.size() > 1) {
            List<IMethod> tests = candidates.stream().filter(JavaTestTargets::hasTestAnnotation).toList();
            if (tests.size() == 1) {
                candidates = tests;
            }
        }
        if (candidates.size() == 1) {
            return candidates.get(0);
        }
        List<String> signatures = new ArrayList<>();
        for (IMethod method : candidates.isEmpty() ? named : candidates) {
            signatures.add(signature(method));
        }
        if (candidates.isEmpty()) {
            String available = signatures.isEmpty() ? "" : " Available: " + String.join(", ", signatures) + ".";
            throw new IllegalArgumentException("Error: Method '" + text + "' not found in " + owner + "." + available);
        }
        throw new IllegalArgumentException(ambiguous("method '" + name + "'", owner, signatures,
                "Pass the parameter types, e.g. " + signatures.get(0) + "."));
    }

    /** Returns an open Java project, or throws a readable error. */
    static IJavaProject javaProject(String projectName) throws CoreException {
        IProject project = ResourcesPlugin.getWorkspace().getRoot().getProject(projectName);
        if (!project.exists()) {
            throw new IllegalArgumentException("Error: Project '" + projectName + "' does not exist.");
        }
        if (!project.isOpen()) {
            throw new IllegalArgumentException("Error: Project '" + projectName + "' is closed.");
        }
        if (!project.hasNature(JavaCore.NATURE_ID)) {
            throw new IllegalArgumentException("Error: Project '" + projectName + "' is not a Java project.");
        }
        return JavaCore.create(project);
    }

    private static List<IType> searchSourceTypes(IJavaProject project, String className) throws JavaModelException {
        int dot = className.lastIndexOf('.');
        char[] packageName = dot < 0 ? null : className.substring(0, dot).toCharArray();
        char[] typeName = className.substring(dot + 1).toCharArray();
        IJavaSearchScope scope = project == null
                ? SearchEngine.createWorkspaceScope()
                : SearchEngine.createJavaSearchScope(new IJavaElement[] { project }, IJavaSearchScope.SOURCES);
        Map<String, IType> matches = new LinkedHashMap<>();
        new SearchEngine().searchAllTypeNames(
                packageName, SearchPattern.R_EXACT_MATCH | SearchPattern.R_CASE_SENSITIVE,
                typeName, SearchPattern.R_EXACT_MATCH | SearchPattern.R_CASE_SENSITIVE,
                IJavaSearchConstants.CLASS, scope,
                new TypeNameMatchRequestor() {
                    @Override
                    public void acceptTypeNameMatch(TypeNameMatch match) {
                        IType type = match.getType();
                        if (type != null && !type.isBinary() && (project == null || isSourceIn(type, project))) {
                            matches.putIfAbsent(type.getHandleIdentifier(), type);
                        }
                    }
                },
                IJavaSearchConstants.WAIT_UNTIL_READY_TO_SEARCH, new NullProgressMonitor());
        return new ArrayList<>(matches.values());
    }

    private static boolean isSourceIn(IType type, IJavaProject project) {
        return type != null && type.exists() && !type.isBinary() && project.equals(type.getJavaProject());
    }

    private static List<IPackageFragment> sourcePackages(IJavaProject project, String packageName)
            throws JavaModelException {
        List<IPackageFragment> fragments = new ArrayList<>();
        for (IPackageFragmentRoot root : project.getPackageFragmentRoots()) {
            if (root.getKind() == IPackageFragmentRoot.K_SOURCE && project.equals(root.getJavaProject())) {
                IPackageFragment pkg = root.getPackageFragment(packageName);
                if (pkg.exists()) {
                    fragments.add(pkg);
                }
            }
        }
        return fragments;
    }

    private static List<String> parameterNames(String list) {
        // Generic arguments may contain commas: drop them before splitting.
        StringBuilder erased = new StringBuilder();
        int depth = 0;
        for (char c : list.toCharArray()) {
            if (c == '<') {
                depth++;
            } else if (c == '>') {
                depth--;
            } else if (depth == 0) {
                erased.append(c);
            }
        }
        List<String> names = new ArrayList<>();
        if (!erased.toString().isBlank()) {
            for (String part : erased.toString().split(",")) {
                names.add(simpleTypeName(part));
            }
        }
        return names;
    }

    private static List<String> simpleParameterTypes(IMethod method) {
        List<String> names = new ArrayList<>();
        for (String parameter : method.getParameterTypes()) {
            names.add(simpleTypeName(Signature.toString(Signature.getTypeErasure(parameter))));
        }
        return names;
    }

    /** {@code java.util.Map.Entry[]} and {@code Entry...} both become {@code Entry[]}. */
    private static String simpleTypeName(String typeName) {
        String name = typeName.replaceAll("\\s+", "").replace("...", "[]");
        int dims = name.indexOf('[');
        String base = dims < 0 ? name : name.substring(0, dims);
        return base.substring(base.lastIndexOf('.') + 1) + (dims < 0 ? "" : name.substring(dims));
    }

    private static String signature(IMethod method) {
        return method.getElementName() + "(" + String.join(", ", simpleParameterTypes(method)) + ")";
    }

    private static boolean hasTestAnnotation(IMethod method) {
        try {
            for (IAnnotation annotation : method.getAnnotations()) {
                String name = annotation.getElementName();
                if (TEST_ANNOTATIONS.contains(name.substring(name.lastIndexOf('.') + 1))) {
                    return true;
                }
            }
        } catch (JavaModelException e) {
            // An unreadable method is not considered a test.
        }
        return false;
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

    private static String ambiguous(String what, String where, List<String> names, String hint) {
        StringBuilder sb = new StringBuilder("Error: ").append(names.size()).append(" matches for ")
                .append(what).append(" in ").append(where).append(". ").append(hint).append('\n');
        for (String name : names.subList(0, Math.min(names.size(), MAX_LISTED))) {
            sb.append("  ").append(name).append('\n');
        }
        if (names.size() > MAX_LISTED) {
            sb.append("  ... and ").append(names.size() - MAX_LISTED).append(" more\n");
        }
        return sb.toString();
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}

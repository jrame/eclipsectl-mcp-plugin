package eclipsectlmcp.mcp.services;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.jdt.core.IJavaElement;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IPackageFragment;
import org.eclipse.jdt.core.IPackageFragmentRoot;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.core.JavaModelException;
import org.eclipse.jdt.core.search.IJavaSearchConstants;
import org.eclipse.jdt.core.search.IJavaSearchScope;
import org.eclipse.jdt.core.search.SearchEngine;
import org.eclipse.jdt.core.search.SearchPattern;
import org.eclipse.jdt.core.search.TypeNameMatch;
import org.eclipse.jdt.core.search.TypeNameMatchRequestor;

/**
 * Resolves test classes and packages from a simple or fully qualified name, in one project
 * or across the open Java projects of the workspace. Only source elements are considered,
 * so a class reached through another project's classpath or a JAR is never selected.
 */
final class JavaTestTargets {

    private static final int MAX_LISTED = 10;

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

    /** Returns the single source package named {@code packageName}, or throws a readable error. */
    static IPackageFragment resolvePackage(String projectName, String packageName) throws CoreException {
        IJavaProject project = isBlank(projectName) ? null : javaProject(projectName);
        String where = project == null ? "the workspace" : "project '" + projectName + "'";
        Map<IJavaProject, IPackageFragment> found = new LinkedHashMap<>();
        for (IJavaProject candidate : project == null ? openJavaProjects() : List.of(project)) {
            IPackageFragment pkg = sourcePackage(candidate, packageName);
            if (pkg != null) {
                found.put(candidate, pkg);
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

    private static IPackageFragment sourcePackage(IJavaProject project, String packageName) throws JavaModelException {
        for (IPackageFragmentRoot root : project.getPackageFragmentRoots()) {
            if (root.getKind() == IPackageFragmentRoot.K_SOURCE && project.equals(root.getJavaProject())) {
                IPackageFragment pkg = root.getPackageFragment(packageName);
                if (pkg.exists()) {
                    return pkg;
                }
            }
        }
        return null;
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

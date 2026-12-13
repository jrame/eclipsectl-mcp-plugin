package eclipsectlmcp.mcp.services;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.jdt.core.Flags;
import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.IImportDeclaration;
import org.eclipse.jdt.core.IJavaElement;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IMethod;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.core.search.IJavaSearchConstants;
import org.eclipse.jdt.core.search.IJavaSearchScope;
import org.eclipse.jdt.core.search.SearchEngine;
import org.eclipse.jdt.core.search.SearchPattern;
import org.eclipse.jdt.core.search.TypeNameMatch;
import org.eclipse.jdt.core.search.TypeNameMatchRequestor;

/**
 * Resolves Java types and detects their launch kind from the test annotations they declare or inherit,
 * with import-based detection only as a fallback for classes that look like tests.
 */
final class JavaLaunchTargetResolver {

	LaunchTarget resolve(String className, String projectName, boolean requireMain) throws CoreException {
		String normalizedClass = className.endsWith(".java")
				? className.substring(0, className.length() - ".java".length())
				: className;
		List<IJavaProject> candidates = candidateProjects(projectName);
		Map<String, LaunchTarget> matches = new LinkedHashMap<>();
		for (IJavaProject javaProject : candidates) {
			// Qualified names, nested types written Outer.Inner and binary types of the classpath.
			IType directMatch = javaProject.findType(normalizedClass);
			if (isUsableMatch(directMatch, requireMain)) {
				IJavaProject owner = directMatch.isBinary() ? javaProject : directMatch.getJavaProject();
				matches.putIfAbsent(directMatch.getHandleIdentifier(), new LaunchTarget(owner, directMatch));
			}
		}
		// Source types by simple or qualified name, from the search index instead of walking every unit.
		for (IType type : searchSourceTypes(candidates, normalizedClass)) {
			if (matchesTypeName(type, normalizedClass) && isUsableMatch(type, requireMain)) {
				matches.putIfAbsent(type.getHandleIdentifier(), new LaunchTarget(type.getJavaProject(), type));
			}
		}

		if (matches.isEmpty()) {
			String scope = isBlank(projectName) ? "the workspace" : "project '" + projectName.trim() + "'";
			String targetDescription = requireMain ? "runnable main class" : "Java class";
			throw new IllegalArgumentException("No " + targetDescription + " '" + className + "' found in "
					+ scope + ".");
		}
		if (matches.size() > 1) {
			List<LaunchTarget> sortedMatches = new ArrayList<>(matches.values());
			sortedMatches.sort(Comparator.comparing((LaunchTarget match) -> match.type().getFullyQualifiedName('.'))
					.thenComparing(match -> match.project().getElementName()));
			StringBuilder message = new StringBuilder("Class '").append(className)
					.append("' is ambiguous. Matching classes:\n");
			for (LaunchTarget match : sortedMatches) {
				message.append("- ").append(match.type().getFullyQualifiedName('.'))
						.append(" (project: ").append(match.project().getElementName()).append(")\n");
			}
			message.append("Specify projectName or a fully qualified className.");
			throw new IllegalArgumentException(message.toString());
		}
		return matches.values().iterator().next();
	}

	/**
	 * The launch kind of a class: the frameworks of the annotations it declares, else of the test methods
	 * it inherits, else (for classes named or shaped like tests) of its imports, else Java for a main class.
	 */
	LaunchConfigurationKind detectKind(IType type) throws CoreException {
		return detectKind(type, new TestFrameworkDetector());
	}

	LaunchConfigurationKind detectKind(IType type, TestFrameworkDetector detector) throws CoreException {
		Set<LaunchConfigurationKind> annotationKinds = detector.annotationFrameworks(type);
		if (annotationKinds.isEmpty()) {
			annotationKinds = detector.inheritedFrameworks(type);
		}
		if (annotationKinds.size() == 1) {
			return annotationKinds.iterator().next();
		}
		if (annotationKinds.size() > 1) {
			throw ambiguousFrameworks(type, annotationKinds);
		}

		Set<LaunchConfigurationKind> importKinds = new LinkedHashSet<>();
		ICompilationUnit unit = type.getCompilationUnit();
		if (unit != null && looksLikeTest(type)) {
			for (IImportDeclaration declaration : unit.getImports()) {
				LaunchConfigurationKind kind = Flags.isStatic(declaration.getFlags()) ? null
						: TestFrameworkDetector.frameworkKind(declaration.getElementName());
				if (kind != null) {
					importKinds.add(kind);
				}
			}
			if (importKinds.size() == 1) {
				return importKinds.iterator().next();
			}
			if (importKinds.size() > 1) {
				throw ambiguousFrameworks(type, importKinds);
			}
		}
		if (hasMainMethod(type)) {
			return LaunchConfigurationKind.JAVA;
		}
		throw new IllegalArgumentException("Cannot auto-detect the launch configuration type for class '"
				+ type.getFullyQualifiedName('.')
				+ "'. Specify type explicitly: java, junit4, junit5, or testng.");
	}

	boolean hasMainMethod(IType type) throws CoreException {
		for (IMethod method : type.getMethods()) {
			if (method.isMainMethod()) {
				return true;
			}
		}
		return false;
	}

	/** Named like a test class, or declaring a method named like a JUnit 3 test (test, testX, test_x). */
	private boolean looksLikeTest(IType type) throws CoreException {
		String typeName = type.getElementName();
		if (typeName.endsWith("Test") || typeName.endsWith("Tests") || typeName.endsWith("TestCase")
				|| typeName.endsWith("IT")) {
			return true;
		}
		for (IMethod method : type.getMethods()) {
			String name = method.getElementName();
			if (name.equals("test") || (name.startsWith("test") && !Character.isLowerCase(name.charAt(4)))) {
				return true;
			}
		}
		return false;
	}

	private IllegalArgumentException ambiguousFrameworks(IType type, Set<LaunchConfigurationKind> kinds) {
		return new IllegalArgumentException("Multiple test frameworks were detected for class '"
				+ type.getFullyQualifiedName('.') + "': "
				+ kinds.stream().map(LaunchConfigurationKind::displayName).sorted().toList()
				+ ". Specify type explicitly.");
	}

	private List<IJavaProject> candidateProjects(String projectName) throws CoreException {
		if (!isBlank(projectName)) {
			IProject project = ResourcesPlugin.getWorkspace().getRoot().getProject(projectName.trim());
			if (!project.isAccessible()) {
				throw new IllegalArgumentException("Project '" + projectName.trim()
						+ "' does not exist or is closed.");
			}
			if (!project.hasNature(JavaCore.NATURE_ID)) {
				throw new IllegalArgumentException("Project '" + projectName.trim() + "' is not a Java project.");
			}
			return List.of(JavaCore.create(project));
		}

		List<IJavaProject> projects = new ArrayList<>();
		for (IProject project : ResourcesPlugin.getWorkspace().getRoot().getProjects()) {
			if (project.isAccessible() && project.hasNature(JavaCore.NATURE_ID)) {
				projects.add(JavaCore.create(project));
			}
		}
		return projects;
	}

	private static List<IType> searchSourceTypes(List<IJavaProject> projects, String className)
			throws CoreException {
		int dot = className.lastIndexOf('.');
		char[] packageName = dot < 0 ? null : className.substring(0, dot).toCharArray();
		char[] typeName = className.substring(dot + 1).toCharArray();
		IJavaSearchScope scope = SearchEngine.createJavaSearchScope(projects.toArray(IJavaElement[]::new),
				IJavaSearchScope.SOURCES);
		List<IType> types = new ArrayList<>();
		new SearchEngine().searchAllTypeNames(packageName, SearchPattern.R_EXACT_MATCH | SearchPattern.R_CASE_SENSITIVE,
				typeName, SearchPattern.R_EXACT_MATCH | SearchPattern.R_CASE_SENSITIVE, IJavaSearchConstants.TYPE,
				scope, new TypeNameMatchRequestor() {
					@Override
					public void acceptTypeNameMatch(TypeNameMatch match) {
						IType type = match.getType();
						if (type != null && type.exists() && !type.isBinary()
								&& projects.contains(type.getJavaProject())) {
							types.add(type);
						}
					}
				}, IJavaSearchConstants.WAIT_UNTIL_READY_TO_SEARCH, new NullProgressMonitor());
		return types;
	}

	private boolean isUsableMatch(IType type, boolean requireMain) throws CoreException {
		return type != null && (!requireMain || hasMainMethod(type));
	}

	private boolean matchesTypeName(IType type, String requestedName) {
		return requestedName.equals(type.getElementName())
				|| requestedName.equals(type.getFullyQualifiedName('.'));
	}

	private boolean isBlank(String value) {
		return value == null || value.trim().isEmpty();
	}

	record LaunchTarget(IJavaProject project, IType type) {
	}
}

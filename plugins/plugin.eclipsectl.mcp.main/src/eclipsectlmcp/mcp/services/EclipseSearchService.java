package eclipsectlmcp.mcp.services;

import eclipsectlmcp.mcp.ToolExecution;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.ILog;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.core.runtime.Platform;
import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.IJavaElement;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IMethod;
import org.eclipse.jdt.core.IPackageFragmentRoot;
import org.eclipse.jdt.core.ISourceRange;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.ITypeHierarchy;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.core.JavaModelException;
import org.eclipse.jdt.core.Signature;
import org.eclipse.jdt.core.search.IJavaSearchConstants;
import org.eclipse.jdt.core.search.IJavaSearchScope;
import org.eclipse.jdt.core.search.SearchEngine;
import org.eclipse.jdt.core.search.SearchPattern;
import org.eclipse.jdt.core.search.TypeNameMatch;
import org.eclipse.jdt.core.search.TypeNameMatchRequestor;
import org.eclipse.jdt.internal.corext.callhierarchy.CallHierarchy;
import org.eclipse.jdt.internal.corext.callhierarchy.MethodWrapper;
import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.Document;
import org.eclipse.jface.text.IDocument;

public class EclipseSearchService {
	private static ILog logger = Platform.getLog(EclipseSearchService.class);

	/** Most types listed by {@link #openType} and in subtype lists; a short name can match most of the JDK. */
	public static final int MAX_TYPES = 500;
	/** Most references collected by {@link #findReferences}; the search stops once the limit is reached. */
	public static final int MAX_REFERENCES = 1000;

	public static String openType(String typeName) {
	    try {
	        if (typeName == null || typeName.isBlank()) {
	            return ToolExecution.error("Error: Type name cannot be empty.");
	        }
	        Set<String> results = new LinkedHashSet<>();
	        String text = typeName.strip();
	        boolean wildcard = text.contains("*") || text.contains("?");
	        // Like the Open Type dialog: a plain text matches anywhere in the name, and as a camel case abbreviation.
	        boolean truncated = searchTypeNames(wildcard ? text : "*" + text + "*", SearchPattern.R_PATTERN_MATCH | SearchPattern.R_CASE_SENSITIVE, results);
	        if (!wildcard && !truncated) {
	            truncated = searchTypeNames(text, SearchPattern.R_CAMELCASE_MATCH, results);
	        }
	        if (results.isEmpty()) {
	        	return "No types found for: " + typeName;
	        }
	        String listing = String.join("\n", results);
	        return truncated ? listing + "\n\n[Showing the first " + MAX_TYPES + " types. Refine the name to see the others.]" : listing;
	    }
	    catch (Exception e) {
            logger.error(e.getMessage(), e);
	        return ToolExecution.error("Error in open type: " + e.getMessage());
	    }
	}

	/** Adds matching types to {@code results}; returns {@code true} when the search stopped at {@link #MAX_TYPES}. */
	private static boolean searchTypeNames(String pattern, int matchRule, Set<String> results) throws JavaModelException {
	    IProgressMonitor monitor = ToolExecution.monitor();
	    boolean[] full = { false };
	    try {
	        new SearchEngine().searchAllTypeNames(
	            null, // every package
	            SearchPattern.R_EXACT_MATCH,
	            pattern.toCharArray(),
	            matchRule,
	            IJavaSearchConstants.TYPE,
	            SearchEngine.createWorkspaceScope(),
	            new TypeNameMatchRequestor() {
	                @Override
	                public void acceptTypeNameMatch(TypeNameMatch match) {
	                    String filePath;
	                    try {
	                        IResource resource = match.getType().getResource();
	                        if (resource != null) {
	                            filePath = resource.getFullPath().toString();
	                        } else {
	                            IPackageFragmentRoot root = (IPackageFragmentRoot) match.getType()
	                                    .getAncestor(IJavaElement.PACKAGE_FRAGMENT_ROOT);
	                            filePath = root.getPath().toString();
	                        }
	                    } catch (Exception e) {
	                        filePath = "N/A";
	                    }
	                    String line = match.getSimpleTypeName() + " - " + match.getFullyQualifiedName() + " - " + filePath;
	                    if (results.size() >= MAX_TYPES && !results.contains(line)) {
	                        full[0] = true;
	                        monitor.setCanceled(true);
	                        return;
	                    }
	                    results.add(line);
	                }
	            },
	            IJavaSearchConstants.WAIT_UNTIL_READY_TO_SEARCH,
	            monitor);
	    } catch (OperationCanceledException e) {
	        if (!full[0]) throw e;
	    }
	    if (!full[0]) {
	        ToolExecution.checkCancelled();
	    }
	    return full[0];
	}

	/**
     * Retrieves the call hierarchy for a specified method.
     * 
     * @param fullyQualifiedClassName The fully qualified name of the class containing the method
     * @param methodName The name of the method to analyze
     * @param methodSignature The signature of the method (optional)
     * @param maxDepth Maximum depth of the call hierarchy to retrieve
     * @return A formatted string containing the call hierarchy
     */
    public static String callHierarchy(String fullyQualifiedClassName, 
                                  String methodName, 
                                  String methodSignature)
    {
        int maxDepth = 1;
        try {
            IType type = findType(fullyQualifiedClassName);
            if (type == null) {
                return ToolExecution.error("Error: Type not found: " + fullyQualifiedClassName);
            }
            IMethod targetMethod = JavaMethodLookup.find(type, methodName, methodSignature);
            if (targetMethod == null) {
                return ToolExecution.error("Error: Method not found: " + fullyQualifiedClassName + "." + methodName
                        + (methodSignature == null || methodSignature.isBlank() ? "" : " with parameters (" + methodSignature + ")"));
            }
            
            List<String> results = new ArrayList<>();
            
            results.add(formatMethodInfo(targetMethod, 0));
            
            CallHierarchy callHierarchy = CallHierarchy.getDefault();
            
            results.add("Caller Hierarchy:");
            MethodWrapper[] callerRoots = callHierarchy.getCallerRoots(new IMethod[] {targetMethod});
            collectCallers(callerRoots, 0, maxDepth, results);
            
            results.add("Callee Hierarchy:");
            MethodWrapper[] calleeRoots = callHierarchy.getCalleeRoots(new IMethod[] {targetMethod});
            collectCallees(calleeRoots, 0, maxDepth, results);
            
            return results.isEmpty() ? "No references found" : String.join("\n", results);
            
        } catch (IllegalArgumentException e) {
            return ToolExecution.error(e.getMessage());
        } catch (Exception e) {
            logger.error(e.getMessage(), e);
            return ToolExecution.error("Error: " + e.getMessage());
        }
    }
    
	private static IJavaProject[] getAvailableJavaProjects() {
        try {
            IWorkspaceRoot root = ResourcesPlugin.getWorkspace().getRoot();
            IProject[] projects = root.getProjects();
            
            List<IJavaProject> javaProjects = new ArrayList<>();
            for (IProject project : projects) {
                if (project.isOpen() && project.hasNature(JavaCore.NATURE_ID)) {
                    javaProjects.add(JavaCore.create(project));
                }
            }
            
            return javaProjects.toArray(new IJavaProject[0]);
        } catch (Exception e) {
            return new IJavaProject[0];
        }
    }
    /** The type with this fully qualified name in the first open Java project that knows it, or {@code null}. */
    static IType findType(String fullyQualifiedClassName) throws JavaModelException {
        if (fullyQualifiedClassName == null || fullyQualifiedClassName.isBlank()) {
            return null;
        }
        for (IJavaProject project : getAvailableJavaProjects()) {
            IType type = project.findType(fullyQualifiedClassName.strip());
            if (type != null && type.exists()) {
                return type;
            }
        }
        return null;
    }

	private static void collectCallers(MethodWrapper[] wrappers, int currentDepth, int maxDepth, List<String> results) {
        if (wrappers == null) return;
        
		for (MethodWrapper wrapper : wrappers) {
			if (wrapper.getMember() instanceof IMethod method) {
				if (currentDepth > 0) {
					String info = formatMethodInfo(method, currentDepth);
					results.add(info);
				}
				if (currentDepth < maxDepth) {
					// R�cursion pour les niveaux suivants
					MethodWrapper[] callers = wrapper.getCalls(ToolExecution.monitor());
					collectCallers(callers, currentDepth + 1, maxDepth, results);
				}
			}
		}
	}

    private static void collectCallees(MethodWrapper[] wrappers, int currentDepth, int maxDepth, List<String> results) {
        if (wrappers == null) return;
        
        for (MethodWrapper wrapper : wrappers) {
            if (wrapper.getMember() instanceof IMethod method){
            	if (currentDepth > 0) {
					String info = formatMethodInfo(method, currentDepth);
					results.add(info);
				}
            	if (currentDepth < maxDepth) {
	                // R�cursion pour les niveaux suivants
	                MethodWrapper[] callees = wrapper.getCalls(ToolExecution.monitor());
	                collectCallees(callees, currentDepth + 1, maxDepth, results);
            	}
            }
        }
    }

    private static String formatMethodInfo(IMethod method, int depth) {
        try {
            String indent = "  ".repeat(depth);
            String className = method.getDeclaringType().getFullyQualifiedName();
            String methodName = method.getElementName();
            String signature = getMethodSignature(method);
            String returnType;
            try {
            	returnType = Signature.toString(method.getReturnType());
	    	} catch (JavaModelException e) {
	    		returnType = "";
	    	}
            
            int startLine = -1;
            int endLine = -1;
            IPath filepath=null;
            
            ICompilationUnit compilationUnit = method.getCompilationUnit();
            if (compilationUnit != null) {
                try {
	                ISourceRange sourceRange = method.getSourceRange();
	                IDocument document = new Document(compilationUnit.getSource());
                    startLine = document.getLineOfOffset(sourceRange.getOffset()) + 1;
                    endLine = document.getLineOfOffset(sourceRange.getOffset() + sourceRange.getLength()) + 1;
                    
                    if(compilationUnit.getResource() instanceof IFile file) {
                    	filepath = file.getProjectRelativePath();
                    }
                    
                } catch (BadLocationException | JavaModelException e) {
                    e.printStackTrace();
                }
            }
            
            String info =  indent + className + "." + methodName + signature+" : "+returnType;
            if(filepath!=null) {
            	info+=" "+filepath+":"+startLine+"-"+endLine;
            }
            return info;
        } 
        catch (Exception e) {
            return "ERROR_FORMATTING_METHOD";
        }
    }
    
    private static String getMethodSignature(IMethod method) {
        try {
            String[] paramTypes = method.getParameterTypes();
            StringBuilder sig = new StringBuilder("(");
            
            for (int i = 0; i < paramTypes.length; i++) {
                if (i > 0) sig.append(",");
                
                // Convertir signature JDT en nom lisible
                String paramType = Signature.toString(paramTypes[i]);
                sig.append(paramType);
            }
            
            sig.append(")");
            return sig.toString();
        } catch (Exception e) {
            return "()";
        }
    }

    /**
     * Finds all references (usages) of a Java element across the workspace.
     *
     * @param elementType The type of element: "type", "method", "field", "package", "constructor"
     * @param elementName The name of the element (fully qualified for types, simple or qualified for methods/fields)
     * @param projectName Optional project name to limit search scope
     * @param scope Search scope: "workspace" (default) or "project"
     * @param includeSubtypes For type searches, include references to subtypes
     * @return Formatted string containing all references with line numbers and context
     */
    public static String findReferences(String elementType, String elementName,
                                         String projectName, String scope,
                                         boolean includeSubtypes) {
        try {
            if (elementName == null || elementName.isBlank()) {
                return ToolExecution.error("Error: Element name cannot be empty.");
            }
            Integer searchFor = parseElementType(elementType);
            if (searchFor == null) {
                return ToolExecution.error("Error: Unknown element type '" + elementType
                        + "'. Use 'type', 'method', 'field', 'package' or 'constructor'.");
            }
            boolean hasProject = projectName != null && !projectName.isBlank();
            String effectiveScope = scope == null || scope.isBlank()
                    ? (hasProject ? "project" : "workspace") : scope.strip().toLowerCase(Locale.ROOT);
            IJavaSearchScope searchScope;
            String scopeLabel;
            if (effectiveScope.equals("workspace")) {
                searchScope = SearchEngine.createWorkspaceScope();
                scopeLabel = "Workspace";
            } else if (effectiveScope.equals("project")) {
                if (!hasProject) {
                    return ToolExecution.error("Error: scope 'project' requires projectName.");
                }
                IJavaProject project = findJavaProject(projectName.strip());
                if (project == null) {
                    return ToolExecution.error("Error: Java project '" + projectName + "' not found or closed.");
                }
                searchScope = SearchEngine.createJavaSearchScope(new IJavaElement[] { project });
                scopeLabel = "Project " + project.getElementName();
            } else {
                return ToolExecution.error("Error: Unknown scope '" + scope + "'. Use 'project' or 'workspace'.");
            }

            SearchPattern pattern = SearchPattern.createPattern(elementName.strip(), searchFor,
                    IJavaSearchConstants.REFERENCES, SearchPattern.R_EXACT_MATCH);
            if (pattern == null) {
                return ToolExecution.error("Error: Could not create search pattern for element: " + elementName);
            }
            if (includeSubtypes && searchFor == IJavaSearchConstants.TYPE) {
                IType type = findType(elementName);
                if (type == null) {
                    return ToolExecution.error("Error: Type not found: " + elementName
                            + " (includeSubtypes requires the fully qualified name of a workspace or library type)");
                }
                for (IType subtype : type.newTypeHierarchy(ToolExecution.monitor()).getAllSubtypes(type)) {
                    pattern = SearchPattern.createOrPattern(pattern,
                            SearchPattern.createPattern(subtype, IJavaSearchConstants.REFERENCES));
                }
            }

            // Collect results
            List<ReferenceMatch> matches = new ArrayList<>();
            // One document per file: building it per match made large files quadratic.
            Map<IFile, IDocument> documents = new HashMap<>();
            IProgressMonitor monitor = ToolExecution.monitor();
            boolean[] truncated = { false };
            org.eclipse.jdt.core.search.SearchRequestor requestor = new org.eclipse.jdt.core.search.SearchRequestor() {
                @Override
                public void acceptSearchMatch(org.eclipse.jdt.core.search.SearchMatch match) {
                    if (matches.size() >= MAX_REFERENCES) {
                        truncated[0] = true;
                        monitor.setCanceled(true);
                        return;
                    }
                    try {
                        ReferenceMatch ref = createReferenceMatch(match, documents);
                        if (ref != null) {
                            matches.add(ref);
                        }
                    } catch (Exception e) {
                        logger.error("Error processing search match: " + e.getMessage(), e);
                    }
                }
            };

            try {
                new SearchEngine().search(pattern,
                        new org.eclipse.jdt.core.search.SearchParticipant[] { SearchEngine.getDefaultSearchParticipant() },
                        searchScope, requestor, monitor);
            } catch (OperationCanceledException e) {
                if (!truncated[0]) throw e;
            }
            if (!truncated[0]) {
                ToolExecution.checkCancelled();
            }

            return formatReferencesOutput(elementType, elementName, scopeLabel, matches, truncated[0]);

        } catch (Exception e) {
            logger.error("Error finding references", e);
            return ToolExecution.error("Error finding references: " + e.getMessage());
        }
    }

    /**
     * Parses element type string to Eclipse search constant; {@code null} for an unknown type.
     */
    private static Integer parseElementType(String elementType) {
        if (elementType == null) {
            return null;
        }
        return switch (elementType.strip().toLowerCase(Locale.ROOT)) {
            case "type", "class", "interface", "enum" -> IJavaSearchConstants.TYPE;
            case "method" -> IJavaSearchConstants.METHOD;
            case "field" -> IJavaSearchConstants.FIELD;
            case "package" -> IJavaSearchConstants.PACKAGE;
            case "constructor" -> IJavaSearchConstants.CONSTRUCTOR;
            default -> null;
        };
    }

    private static IJavaProject findJavaProject(String projectName) {
        for (IJavaProject project : getAvailableJavaProjects()) {
            if (project.getElementName().equals(projectName)) {
                return project;
            }
        }
        return null;
    }

    /**
     * Creates a reference match object from a search match.
     */
    private static ReferenceMatch createReferenceMatch(org.eclipse.jdt.core.search.SearchMatch match,
            Map<IFile, IDocument> documents) {
        try {
            ReferenceMatch ref = new ReferenceMatch();
            ref.resource = match.getResource().getFullPath().toString();
            ref.offset = match.getOffset();
            ref.length = match.getLength();

            // Get line number and context
            if (match.getResource() instanceof IFile file) {
                try {
                    IDocument doc = documents.containsKey(file) ? documents.get(file) : readDocument(file);
                    documents.put(file, doc);
                    if (doc != null) {
                        ref.lineNumber = doc.getLineOfOffset(match.getOffset()) + 1;

                        // Extract line context
                        int lineStart = doc.getLineOffset(ref.lineNumber - 1);
                        int lineEnd = lineStart + doc.getLineLength(ref.lineNumber - 1);
                        ref.context = doc.get(lineStart, lineEnd - lineStart).trim();
                    }
                } catch (Exception e) {
                    // Ignore if context extraction fails
                }
            }

            return ref;
        } catch (Exception e) {
            return null;
        }
    }

    /** The saved source of a Java file as a document, or {@code null} when it is not a compilation unit. */
    private static IDocument readDocument(IFile file) throws JavaModelException {
        ICompilationUnit cu = JavaCore.createCompilationUnitFrom(file);
        return cu != null && cu.exists() ? new Document(cu.getSource()) : null;
    }

    /**
     * Formats references output as a readable string.
     */
    private static String formatReferencesOutput(String elementType, String elementName, String scopeLabel,
            List<ReferenceMatch> matches, boolean truncated) {
        if (matches.isEmpty()) {
            return "No references found for " + elementType + ": " + elementName + " (scope: " + scopeLabel + ")";
        }

        StringBuilder result = new StringBuilder();
        result.append("References Found: ").append(matches.size());
        if (truncated) {
            result.append(" (search stopped at the limit of ").append(MAX_REFERENCES)
                  .append(" references; narrow the scope or the element to see the others)");
        }
        result.append("\n\n");
        result.append("Element: ").append(elementName).append("\n");
        result.append("Type: ").append(elementType).append("\n");
        result.append("Scope: ").append(scopeLabel).append("\n\n");
        result.append("References by file:\n\n");

        // Group by file
        java.util.Map<String, List<ReferenceMatch>> byFile = new java.util.HashMap<>();
        for (ReferenceMatch match : matches) {
            byFile.computeIfAbsent(match.resource, k -> new ArrayList<>()).add(match);
        }

        // Sort files alphabetically
        List<String> sortedFiles = new ArrayList<>(byFile.keySet());
        sortedFiles.sort(String::compareTo);

        for (String file : sortedFiles) {
            List<ReferenceMatch> fileMatches = byFile.get(file);

            result.append(file).append(" (").append(fileMatches.size()).append(" reference");
            if (fileMatches.size() > 1) result.append("s");
            result.append("):\n");

            for (ReferenceMatch match : fileMatches) {
                result.append("  Line ").append(match.lineNumber > 0 ? String.valueOf(match.lineNumber) : "?").append(": ");
                result.append(match.context != null ? match.context : "(context unavailable)");
                result.append("\n");
            }

            result.append("\n");
        }

        return result.toString();
    }

    /**
     * Retrieves the type hierarchy (superclasses, subclasses, interfaces) for a Java type.
     */
    public static String getTypeHierarchy(String fullyQualifiedClassName) {
        try {
            IType type = findType(fullyQualifiedClassName);
            if (type == null) {
                return ToolExecution.error("Error: Type not found: " + fullyQualifiedClassName);
            }

            ITypeHierarchy hierarchy = type.newTypeHierarchy(ToolExecution.monitor());
            List<String> results = new ArrayList<>();

            results.add("Type Hierarchy for: " + fullyQualifiedClassName);
            results.add("");

            // Superclasses
            IType[] superclasses = hierarchy.getAllSuperclasses(type);
            results.add("Superclasses:");
            if (superclasses.length == 0) {
                results.add("  (none)");
            } else {
                for (IType sup : superclasses) {
                    results.add("  " + sup.getFullyQualifiedName() + formatTypePath(sup));
                }
            }

            // Interfaces
            IType[] interfaces = hierarchy.getAllSuperInterfaces(type);
            results.add("");
            results.add("Implemented/Extended Interfaces:");
            if (interfaces.length == 0) {
                results.add("  (none)");
            } else {
                for (IType iface : interfaces) {
                    results.add("  " + iface.getFullyQualifiedName() + formatTypePath(iface));
                }
            }

            // Subclasses
            IType[] subtypes = hierarchy.getAllSubtypes(type);
            results.add("");
            results.add("Subtypes:");
            if (subtypes.length == 0) {
                results.add("  (none)");
            } else {
                for (int i = 0; i < Math.min(subtypes.length, MAX_TYPES); i++) {
                    results.add("  " + subtypes[i].getFullyQualifiedName() + formatTypePath(subtypes[i]));
                }
                addOmitted(results, subtypes.length);
            }

            return String.join("\n", results);
        } catch (Exception e) {
            logger.error("Error getting type hierarchy", e);
            return ToolExecution.error("Error getting type hierarchy: " + e.getMessage());
        }
    }

    /** Notes the subtypes left out of a list capped at {@link #MAX_TYPES}. */
    private static void addOmitted(List<String> results, int total) {
        if (total > MAX_TYPES) {
            results.add("  ... and " + (total - MAX_TYPES) + " more (" + total + " subtypes in total)");
        }
    }

    private static String formatTypePath(IType type) {
        try {
            IResource resource = type.getResource();
            if (resource != null) {
                return " (" + resource.getFullPath().toString() + ")";
            }
            IPackageFragmentRoot root = (IPackageFragmentRoot) type.getAncestor(IJavaElement.PACKAGE_FRAGMENT_ROOT);
            if (root != null) {
                return " (" + root.getPath().toString() + ")";
            }
        } catch (Exception e) {
            // ignore
        }
        return "";
    }

    /**
     * Finds all implementations of an interface or abstract class, optionally filtering by method name.
     */
    public static String getImplementations(String fullyQualifiedClassName, String methodName) {
        try {
            IType type = findType(fullyQualifiedClassName);
            if (type == null) {
                return ToolExecution.error("Error: Type not found: " + fullyQualifiedClassName);
            }

            // Find all implementing types using type hierarchy
            ITypeHierarchy hierarchy = type.newTypeHierarchy(ToolExecution.monitor());
            IType[] subtypes = hierarchy.getAllSubtypes(type);

            if (subtypes.length == 0) {
                return "No implementations found for: " + fullyQualifiedClassName;
            }

            List<String> results = new ArrayList<>();
            boolean filterByMethod = methodName != null && !methodName.isEmpty();

            if (filterByMethod) {
                results.add("Implementations of " + fullyQualifiedClassName + "." + methodName + ":");
            } else {
                results.add("Implementations of " + fullyQualifiedClassName + ":");
            }
            results.add("");

            int listed = 0;
            for (IType subtype : subtypes) {
                if (listed >= MAX_TYPES) {
                    results.add("  ... (search stopped at " + MAX_TYPES + " implementations; " + subtypes.length
                            + " subtypes in total)");
                    break;
                }
                ToolExecution.checkCancelled();
                if (filterByMethod) {
                    // Find matching methods in this subtype
                    for (IMethod method : subtype.getMethods()) {
                        if (method.getElementName().equals(methodName)) {
                            String info = formatMethodInfo(method, 0);
                            results.add("  " + info);
                            listed++;
                        }
                    }
                } else {
                    results.add("  " + subtype.getFullyQualifiedName() + formatTypePath(subtype));
                    listed++;
                }
            }

            if (results.size() <= 2) {
                return filterByMethod
                    ? "No implementations of method '" + methodName + "' found in subtypes of " + fullyQualifiedClassName
                    : "No implementations found for: " + fullyQualifiedClassName;
            }

            return String.join("\n", results);
        } catch (Exception e) {
            logger.error("Error finding implementations", e);
            return ToolExecution.error("Error finding implementations: " + e.getMessage());
        }
    }

    /**
     * Internal class to represent a reference match.
     */
    private static class ReferenceMatch {
        String resource;
        int offset;
        int length;
        int lineNumber;
        String context;
    }
}

package eclipsectlmcp.mcp.services;

import eclipsectlmcp.mcp.ToolExecution;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.ILog;
import org.eclipse.e4.core.di.annotations.Creatable;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IMethod;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.core.JavaModelException;
import org.eclipse.jdt.internal.corext.callhierarchy.CallHierarchy;
import org.eclipse.jdt.internal.corext.callhierarchy.MethodWrapper;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

/** Call hierarchy of Java methods, and lookup of the open Java projects. */
@Creatable
@Singleton
public class CodeAnalysisService
{
    /** The deepest caller level a client may ask for. */
    static final int MAX_DEPTH = 10;
    /** Callers of widely used methods grow quickly with the depth: stop there and say so. */
    static final int MAX_METHODS = 500;

    @Inject
    ILog logger;

    /**
     * Retrieves the callers of a method, over several levels, and the methods it calls directly.
     *
     * @param fullyQualifiedClassName The fully qualified name of the class containing the method
     * @param methodName The name of the method to analyze
     * @param methodSignature The parameter types selecting one overload (optional)
     * @param maxDepth Number of caller levels; 1 when omitted or lower than 1, at most {@link #MAX_DEPTH}
     * @return A formatted string containing the call hierarchy
     */
    public String getCallHierarchy(String fullyQualifiedClassName, String methodName, String methodSignature, Integer maxDepth)
    {
        int depth = maxDepth == null || maxDepth < 1 ? 1 : Math.min(maxDepth, MAX_DEPTH);
        try
        {
            IType type = EclipseSearchService.findType(fullyQualifiedClassName);
            if (type == null)
            {
                return ToolExecution.error("Error: Type '" + fullyQualifiedClassName + "' not found in the open Java projects.");
            }
            IMethod target = JavaMethodLookup.find(type, methodName, methodSignature);
            if (target == null || !target.exists())
            {
                return ToolExecution.error("Error: Method '" + methodName + "' not found in class '" + fullyQualifiedClassName + "'"
                        + (methodSignature == null || methodSignature.isBlank() ? "." : " with parameters (" + methodSignature + ")."));
            }

            IMethod[] targets = {target};
            CallHierarchy hierarchy = CallHierarchy.getDefault();
            List<String> callers = new ArrayList<>();
            boolean allCallers = collect(hierarchy.getCallerRoots(targets), 0, depth, callers);
            List<String> callees = new ArrayList<>();
            boolean allCallees = collect(hierarchy.getCalleeRoots(targets), 0, 1, callees);

            StringBuilder result = new StringBuilder(EclipseSearchService.formatMethodInfo(target, 0));
            append(result, depth == 1 ? "Callers" : "Callers (up to " + depth + " levels)", callers, allCallers);
            append(result, "Methods called", callees, allCallees);
            return result.toString();
        }
        catch (IllegalArgumentException e)
        {
            return ToolExecution.error(e.getMessage());
        }
        catch (JavaModelException e)
        {
            logger.error(e.getMessage(), e);
            return ToolExecution.error("Error retrieving call hierarchy: " + e.getMessage());
        }
    }

    private static void append(StringBuilder result, String title, List<String> methods, boolean complete)
    {
        result.append("\n\n").append(title).append(": ");
        if (methods.isEmpty())
        {
            result.append("none found");
            return;
        }
        result.append(methods.size());
        if (!complete)
        {
            result.append(" (stopped at this limit, there are more)");
        }
        methods.forEach(method -> result.append('\n').append(method));
    }

    /**
     * Adds the methods below the roots, indented by level. The roots are the analyzed method itself.
     *
     * @return {@code false} when the listing stopped at {@link #MAX_METHODS}
     */
    private static boolean collect(MethodWrapper[] wrappers, int level, int maxDepth, List<String> methods)
    {
        if (wrappers == null)
        {
            return true;
        }
        for (MethodWrapper wrapper : wrappers)
        {
            if (!(wrapper.getMember() instanceof IMethod method))
            {
                continue;
            }
            if (level > 0)
            {
                if (methods.size() == MAX_METHODS)
                {
                    return false;
                }
                methods.add(EclipseSearchService.formatMethodInfo(method, level));
            }
            // A recursive call is listed, not followed again.
            if (level < maxDepth && !wrapper.isRecursive()
                    && !collect(wrapper.getCalls(ToolExecution.monitor()), level + 1, maxDepth, methods))
            {
                return false;
            }
        }
        return true;
    }

    /**
     * Retrieves a list of all available Java projects in the current workspace.
     * It filters out non-Java projects and only includes projects that are open and have the Java nature.
     *
     * @return A list of {@link IJavaProject} representing the available Java projects.
     * @throws RuntimeException if an error occurs while accessing project information.
     */
    public static List<IJavaProject> getAvailableJavaProjects()
    {
        List<IJavaProject> javaProjects = new ArrayList<>();

        try
        {
            // Get all projects in the workspace
            IProject[] projects = ResourcesPlugin.getWorkspace().getRoot().getProjects();

            // Filter out the Java projects
            for ( IProject project : projects )
            {
                if ( project.isOpen() && project.hasNature( JavaCore.NATURE_ID ) )
                {
                    IJavaProject javaProject = JavaCore.create( project );
                    javaProjects.add( javaProject );
                }
            }
        }
        catch ( CoreException e )
        {
            throw new RuntimeException( e );
        }

        return javaProjects;
    }
    
}

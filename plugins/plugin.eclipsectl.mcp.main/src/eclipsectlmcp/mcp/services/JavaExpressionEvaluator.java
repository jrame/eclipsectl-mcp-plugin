package eclipsectlmcp.mcp.services;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.debug.core.DebugEvent;
import org.eclipse.debug.core.DebugException;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.model.ISourceLocator;
import org.eclipse.jdt.core.IJavaElement;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.debug.core.IJavaArray;
import org.eclipse.jdt.debug.core.IJavaDebugTarget;
import org.eclipse.jdt.debug.core.IJavaStackFrame;
import org.eclipse.jdt.debug.core.IJavaValue;
import org.eclipse.jdt.debug.eval.EvaluationManager;
import org.eclipse.jdt.debug.eval.IAstEvaluationEngine;
import org.eclipse.jdt.debug.eval.IEvaluationResult;
import org.eclipse.jdt.launching.JavaRuntime;

/**
 * Evaluates a Java expression in a suspended stack frame with the JDT AST evaluation engine, the engine behind the
 * Display and Expressions views. Must not be called on the UI thread: it waits for the evaluation thread.
 */
final class JavaExpressionEvaluator
{
    /** Outcome of one evaluation: the text to return and whether it is a business failure. */
    record Outcome(String text, boolean error) {}

    static final long TIMEOUT_SECONDS = 30;

    private JavaExpressionEvaluator() { }

    static Outcome evaluate(IJavaStackFrame frame, String expression) throws Exception
    {
        IJavaProject project = javaProject(frame);
        if (project == null)
            return new Outcome("Error: Cannot evaluate '" + expression + "': no Java project found for the frame of "
                    + frame.getDeclaringTypeName() + ".", true);
        if (!(frame.getDebugTarget() instanceof IJavaDebugTarget target))
            return new Outcome("Error: Expression evaluation is only supported for Java debug sessions.", true);

        IAstEvaluationEngine engine = EvaluationManager.newAstEvaluationEngine(project, target);
        try
        {
            CompletableFuture<IEvaluationResult> done = new CompletableFuture<>();
            engine.evaluate(expression, frame, done::complete, DebugEvent.EVALUATION_IMPLICIT, false);
            IEvaluationResult result;
            try
            {
                result = done.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            }
            catch (TimeoutException e)
            {
                return new Outcome("Error: Evaluation of '" + expression + "' did not complete within " + TIMEOUT_SECONDS
                        + " seconds.", true);
            }
            return describe(expression, result);
        }
        finally
        {
            engine.dispose();
        }
    }

    static Outcome describe(String expression, IEvaluationResult result) throws DebugException
    {
        if (result.hasErrors())
        {
            StringBuilder text = new StringBuilder("Error: Evaluation of '").append(expression).append("' failed:");
            for (String message : result.getErrorMessages())
                text.append("\n  ").append(message);
            DebugException exception = result.getException();
            if (exception != null)
                text.append("\n  ").append(exception.getStatus().getMessage());
            return new Outcome(text.toString(), true);
        }
        IJavaValue value = result.getValue();
        if (value == null)
            return new Outcome(expression + " = (no value)", false);
        String text = value instanceof IJavaArray array
                ? "length " + array.getLength() + " " + value.getValueString().strip()
                : value.getValueString();
        return new Outcome(String.format("%s = %s (%s)", expression, text, value.getReferenceTypeName()), false);
    }

    /** The project whose class path compiles the expression: the frame's source, else the launched project. */
    private static IJavaProject javaProject(IJavaStackFrame frame) throws Exception
    {
        ILaunch launch = frame.getLaunch();
        ISourceLocator locator = launch == null ? null : launch.getSourceLocator();
        Object source = locator == null ? null : locator.getSourceElement(frame);
        if (source instanceof IJavaElement element && element.getJavaProject() != null)
            return element.getJavaProject();
        if (source instanceof IResource resource && resource.getProject() != null && resource.getProject().isOpen())
        {
            IJavaProject project = JavaCore.create(resource.getProject());
            if (project.exists())
                return project;
        }
        if (launch != null && launch.getLaunchConfiguration() != null)
        {
            IJavaProject project = JavaRuntime.getJavaProject(launch.getLaunchConfiguration());
            if (project != null && project.exists())
                return project;
        }
        for (IJavaProject project : JavaCore.create(ResourcesPlugin.getWorkspace().getRoot()).getJavaProjects())
        {
            if (project.getProject().isOpen() && project.findType(frame.getDeclaringTypeName().replace('$', '.')) != null)
                return project;
        }
        return null;
    }
}

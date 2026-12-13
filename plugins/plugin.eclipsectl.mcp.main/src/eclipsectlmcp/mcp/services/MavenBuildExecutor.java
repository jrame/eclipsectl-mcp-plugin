package eclipsectlmcp.mcp.services;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CancellationException;

import org.apache.maven.execution.BuildFailure;
import org.apache.maven.execution.BuildSummary;
import org.apache.maven.execution.MavenExecutionRequest;
import org.apache.maven.execution.MavenExecutionResult;
import org.apache.maven.project.MavenProject;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.core.runtime.Status;
import org.eclipse.e4.core.di.annotations.Creatable;
import org.eclipse.m2e.core.MavenPlugin;
import org.eclipse.m2e.core.embedder.IMavenExecutionContext;
import org.eclipse.m2e.core.project.IMavenProjectFacade;

import jakarta.inject.Inject;

/**
 * Executes Maven goals through the M2E embedded Maven and reports the real build outcome.
 * <p>
 * Output is forwarded to the {@value #CONSOLE_NAME}. Cancellation of the progress monitor stops Maven before its
 * next project or mojo and is reported as {@link OperationCanceledException}.
 */
@Creatable
public class MavenBuildExecutor
{
    public static final String CONSOLE_NAME = "Maven Console";

    /** Outcome of a completed Maven execution; the build failed when {@code errors} is not empty. */
    public record Outcome(List<String> projects, List<String> errors)
    {
        public Outcome
        {
            projects = List.copyOf(projects);
            errors = List.copyOf(errors);
        }

        public boolean failed()
        {
            return !errors.isEmpty();
        }
    }

    @Inject
    ConsoleService consoleService;

    public Outcome execute(IMavenProjectFacade facade, List<String> goals, List<String> profiles,
            IProgressMonitor monitor) throws CoreException
    {
        IMavenExecutionContext context = MavenPlugin.getMaven().createExecutionContext();
        MavenExecutionRequest request = context.getExecutionRequest();
        request.setActiveProfiles(profiles);
        request.setGoals(goals);
        request.setExecutionListener(new CustomMavenExecutionListener(monitor, CONSOLE_NAME, consoleService));
        // getMavenProject() is only a cache and may be null; the POM location is always known.
        request.setBaseDirectory(facade.getPomFile().getParentFile());
        request.setPom(facade.getPomFile());

        MavenExecutionResult result;
        try
        {
            result = context.execute(request);
        }
        catch (CancellationException e)
        {
            throw new OperationCanceledException();
        }
        if (monitor.isCanceled() || result.getExceptions().stream().anyMatch(MavenBuildExecutor::isCancellation))
            throw new OperationCanceledException();

        Outcome outcome = new Outcome(projectResults(result), errorMessages(result.getExceptions()));
        if (outcome.failed())
        {
            for (String error : outcome.errors())
                consoleService.println(CONSOLE_NAME, "Maven build failed: " + error);
            return outcome;
        }
        try
        {
            MavenPlugin.getProjectConfigurationManager().updateProjectConfiguration(facade.getProject(), monitor);
        }
        catch (CoreException e)
        {
            throw new CoreException(Status.error("Maven build succeeded, but updating the Eclipse project configuration failed: "
                    + e.getMessage(), e));
        }
        return outcome;
    }

    private static List<String> projectResults(MavenExecutionResult result)
    {
        List<String> lines = new ArrayList<>();
        List<MavenProject> projects = result.getTopologicallySortedProjects();
        if (projects == null)
            return lines;
        for (MavenProject project : projects)
        {
            BuildSummary summary = result.getBuildSummary(project);
            String name = project.getName() != null ? project.getName() : project.getArtifactId();
            String state = summary == null ? "SKIPPED"
                    : (summary instanceof BuildFailure ? "FAILURE" : "SUCCESS") + " (" + formatMillis(summary.getTime()) + ")";
            lines.add(name + " " + project.getVersion() + ": " + state);
        }
        return lines;
    }

    /** Distinct exception messages, each followed by its root cause when that adds information. */
    static List<String> errorMessages(List<Throwable> exceptions)
    {
        Set<String> messages = new LinkedHashSet<>();
        for (Throwable exception : exceptions)
        {
            String message = message(exception);
            Throwable root = exception;
            while (root.getCause() != null && root.getCause() != root)
                root = root.getCause();
            String rootMessage = message(root);
            if (root != exception && !message.contains(rootMessage))
                message += " (caused by: " + rootMessage + ")";
            messages.add(message);
        }
        return new ArrayList<>(messages);
    }

    private static String message(Throwable throwable)
    {
        String message = throwable.getMessage();
        return message == null || message.isBlank() ? throwable.getClass().getSimpleName() : message.strip();
    }

    private static boolean isCancellation(Throwable exception)
    {
        for (Throwable t = exception; t != null; t = t.getCause() == t ? null : t.getCause())
            if (t instanceof CancellationException || t instanceof OperationCanceledException)
                return true;
        return false;
    }

    static String formatMillis(long millis)
    {
        return String.format(Locale.ROOT, "%.1f s", millis / 1000.0);
    }
}

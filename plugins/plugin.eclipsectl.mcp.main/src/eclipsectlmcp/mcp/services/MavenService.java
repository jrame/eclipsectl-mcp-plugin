package eclipsectlmcp.mcp.services;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import org.apache.maven.project.MavenProject;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.ILog;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.e4.core.di.annotations.Creatable;
import org.eclipse.m2e.core.MavenPlugin;
import org.eclipse.m2e.core.embedder.ICallable;
import org.eclipse.m2e.core.embedder.IMaven;
import org.eclipse.m2e.core.embedder.IMavenExecutionContext;
import org.eclipse.m2e.core.internal.IMavenConstants;
import org.eclipse.m2e.core.project.IMavenProjectFacade;
import org.eclipse.m2e.core.project.IMavenProjectRegistry;
import org.eclipse.swt.widgets.Display;

import eclipsectlmcp.mcp.ToolExecution;

import jakarta.inject.Inject;

@SuppressWarnings( "restriction" ) // For using M2E internal classes
@Creatable
public class MavenService
{

    /** Job family of the Maven builds started by {@link #runMavenBuild}. */
    public static final Object MAVEN_BUILD_FAMILY = new Object();

    private static final String CONSOLE_HINT = "Build output: getConsoleOutput(consoleName=\""
            + MavenBuildExecutor.CONSOLE_NAME + "\", maxLines=200)";

    private static final int MAX_ERRORS = 10;

    /** One Maven build at a time: results and the shared Maven console must not mix. */
    private static final Semaphore BUILD_SLOT = new Semaphore( 1 );

    @Inject
    ILog               logger;

    @Inject
    ConsoleService     consoleService;

    @Inject
    MavenBuildExecutor buildExecutor;

    /**
     * Safely logs an error message, handling cases where the logger bundle is null (e.g., in tests).
     */
    private void safeLogError(String message, Throwable e) {
        try {
            if (logger != null && logger.getBundle() != null) {
                logger.error(message, e);
            } else {
                System.err.println(message);
                if (e != null) {
                    e.printStackTrace();
                }
            }
        } catch (Exception logEx) {
            System.err.println(message);
            if (e != null) {
                e.printStackTrace();
            }
        }
    }

    /**
     * Runs a Maven build with the specified goals on a project and waits for its outcome.
     * <p>
     * Builds are serialized so that results and the shared {@value MavenBuildExecutor#CONSOLE_NAME} never mix.
     * The timeout includes the wait for a previous Maven build; when it expires, or when the waiting thread is
     * interrupted, cancellation of the build is requested and an error is returned.
     *
     * @param timeout maximum time in seconds to wait for completion; {@code null} or 0 waits without limit (the
     *            caller's own tool timeout still applies)
     * @return a human-readable summary; failures, cancellations and timeouts are reported through
     *         {@link ToolExecution#error(String)}
     */
    public String runMavenBuild( String projectName, String goals, String profiles, Integer timeout )
    {
        Objects.requireNonNull( projectName, "Project name cannot be null" );
        Objects.requireNonNull( goals, "Maven goals cannot be null" );
        if ( projectName.isEmpty() )
            throw new IllegalArgumentException( "Error: Project name cannot be empty." );
        final List<String> goalList = parseGoals( goals );
        if ( goalList.isEmpty() )
            throw new IllegalArgumentException( "Error: Maven goals cannot be empty." );
        final int timeoutSeconds = timeout == null ? 0 : timeout;
        if ( timeoutSeconds < 0 )
            throw new IllegalArgumentException( "Error: timeout must be 0 (no limit) or a positive number of seconds." );
        if ( Display.getCurrent() != null )
            throw new IllegalStateException( "Maven build waiting must run outside the Eclipse UI thread." );
        final List<String> profileList = parseProfiles( profiles );
        IMavenProjectFacade facade = mavenFacade( projectName );

        String header = "Project: " + projectName + "\nGoals: " + String.join( " ", goalList ) + "\n"
                + ( profileList.isEmpty() ? "" : "Profiles: " + String.join( ", ", profileList ) + "\n" );
        AtomicReference<MavenBuildExecutor.Outcome> outcome = new AtomicReference<>();
        AtomicLong buildMillis = new AtomicLong();
        Job job = new Job( "Maven build: " + String.join( " ", goalList ) + " on " + projectName )
        {
            @Override
            public boolean belongsTo( Object family )
            {
                return family == MAVEN_BUILD_FAMILY;
            }

            @Override
            protected IStatus run( IProgressMonitor monitor )
            {
                if ( !acquireBuildSlot( monitor ) )
                    return Status.CANCEL_STATUS;
                try
                {
                    long start = System.nanoTime();
                    consoleService.clear( MavenBuildExecutor.CONSOLE_NAME );
                    MavenBuildExecutor.Outcome completed = buildExecutor.execute( facade, goalList, profileList, monitor );
                    buildMillis.set( TimeUnit.NANOSECONDS.toMillis( System.nanoTime() - start ) );
                    outcome.set( completed );
                    return Status.OK_STATUS;
                }
                catch ( OperationCanceledException e )
                {
                    return Status.CANCEL_STATUS;
                }
                catch ( Exception e )
                {
                    safeLogError( "Error executing Maven build", e );
                    return Status.error( e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(), e );
                }
                finally
                {
                    BUILD_SLOT.release();
                }
            }
        };
        job.schedule();
        try
        {
            if ( !job.join( TimeUnit.SECONDS.toMillis( timeoutSeconds ), new NullProgressMonitor() ) )
            {
                job.cancel();
                return ToolExecution.error( "Maven build TIMED OUT after " + timeoutSeconds
                        + " seconds (including the wait for other Maven builds).\n" + header
                        + "Cancellation requested; Maven stops before its next project or mojo, so the build result is incomplete.\n"
                        + CONSOLE_HINT );
            }
        }
        catch ( InterruptedException e )
        {
            job.cancel();
            Thread.currentThread().interrupt();
            return ToolExecution.error( "Maven build wait INTERRUPTED.\n" + header
                    + "Cancellation requested; the build result is incomplete.\n" + CONSOLE_HINT );
        }
        IStatus status = job.getResult();
        if ( status == null )
            return ToolExecution.error( "Maven build ended without a result.\n" + header + CONSOLE_HINT );
        if ( status.getSeverity() == IStatus.CANCEL )
            return ToolExecution.error( "Maven build CANCELLED before completion.\n" + header
                    + "The build result is incomplete.\n" + CONSOLE_HINT );
        if ( !status.isOK() )
            return ToolExecution.error( "Maven build ERROR: " + status.getMessage() + "\n" + header + CONSOLE_HINT );
        MavenBuildExecutor.Outcome completed = outcome.get();
        if ( completed == null )
            return ToolExecution.error( "Maven build ended without a report.\n" + header + CONSOLE_HINT );
        String summary = formatOutcome( completed, header, buildMillis.get() );
        return completed.failed() ? ToolExecution.error( summary ) : summary;
    }

    private static String formatOutcome( MavenBuildExecutor.Outcome outcome, String header, long millis )
    {
        StringBuilder text = new StringBuilder( "Maven build " ).append( outcome.failed() ? "FAILED" : "SUCCESS" )
                .append( "\n" ).append( header ).append( "Duration: " ).append( MavenBuildExecutor.formatMillis( millis ) )
                .append( "\n" );
        if ( !outcome.projects().isEmpty() )
        {
            text.append( "Projects:\n" );
            outcome.projects().forEach( line -> text.append( "  " ).append( line ).append( "\n" ) );
        }
        if ( outcome.failed() )
        {
            List<String> errors = outcome.errors();
            int shown = Math.min( MAX_ERRORS, errors.size() );
            text.append( "Errors (showing " ).append( shown ).append( " of " ).append( errors.size() ).append( "):\n" );
            for ( String error : errors.subList( 0, shown ) )
                text.append( "  - " ).append( error.replace( "\n", "\n    " ) ).append( "\n" );
        }
        return text.append( CONSOLE_HINT ).toString();
    }

    /** Waits for the build slot while honouring cancellation; returns false when cancelled first. */
    private static boolean acquireBuildSlot( IProgressMonitor monitor )
    {
        try
        {
            while ( !BUILD_SLOT.tryAcquire( 100, TimeUnit.MILLISECONDS ) )
                if ( monitor.isCanceled() )
                    return false;
            if ( monitor.isCanceled() )
            {
                BUILD_SLOT.release();
                return false;
            }
            return true;
        }
        catch ( InterruptedException e )
        {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static IMavenProjectFacade mavenFacade( String projectName )
    {
        IProject project = ResourcesPlugin.getWorkspace().getRoot().getProject( projectName );
        if ( !project.exists() )
            throw new RuntimeException( "Error: Project '" + projectName + "' does not exist." );
        if ( !project.isOpen() )
            throw new RuntimeException( "Error: Project '" + projectName + "' is closed." );
        try
        {
            if ( !project.hasNature( IMavenConstants.NATURE_ID ) )
                throw new RuntimeException( "Error: Project '" + projectName + "' is not a Maven project." );
        }
        catch ( CoreException e )
        {
            throw new RuntimeException( "Error reading project '" + projectName + "': " + e.getMessage(), e );
        }
        IMavenProjectFacade facade = MavenPlugin.getMavenProjectRegistry().getProject( project );
        if ( facade == null )
            throw new RuntimeException( "Error: Could not find Maven configuration for project '" + projectName + "'." );
        return facade;
    }

    /**
     * Gets the effective POM for a Maven project.
     * 
     * @param projectName
     *            The name of the Maven project
     * @return The effective POM as XML
     */
    public String getEffectivePom( String projectName )
    {
        Objects.requireNonNull( projectName, "Project name cannot be null" );

        if ( projectName.isEmpty() )
        {
            throw new IllegalArgumentException( "Error: Project name cannot be empty." );
        }

        IMavenProjectFacade facade = mavenFacade( projectName );

        // Get the effective POM
        final IMaven maven = MavenPlugin.getMaven();
        final IMavenExecutionContext context = maven.createExecutionContext();

        try
        {
            // Use ICallable to get the effective POM XML
            String effectivePom = context.execute( new ICallable<String>()
            {
                @Override
                public String call( IMavenExecutionContext context, IProgressMonitor monitor ) throws CoreException
                {
                    try
                    {
                        // Read the project using the available API
                        MavenProject mavenProject = maven.readProject( facade.getPomFile(), monitor );

                        // Convert the model to XML
                        try (ByteArrayOutputStream out = new ByteArrayOutputStream())
                        {
                            maven.writeModel( mavenProject.getModel(), out );
                            return out.toString();
                        }
                    }
                    catch ( Exception e )
                    {
                        throw new CoreException( org.eclipse.core.runtime.Status.error( "Failed to get effective POM", e ) );
                    }
                }
            }, new NullProgressMonitor() );

            return effectivePom;
        }
        catch ( CoreException e )
        {
            throw new RuntimeException( "Failed to get effective POM: " + e.getMessage(), e );
        }
    }

    /**
     * Lists all available Maven projects in the workspace.
     * 
     * @return A list of Maven projects with their details
     */
    public String listMavenProjects()
    {
        try
        {
            IMavenProjectRegistry projectRegistry = MavenPlugin.getMavenProjectRegistry();
            List<IMavenProjectFacade> facades = projectRegistry.getProjects();

            if ( facades.isEmpty() )
            {
                return "No Maven projects found in the workspace.";
            }

            StringBuilder result = new StringBuilder();
            result.append( "Maven projects in the workspace:\n\n" );

            for ( IMavenProjectFacade facade : facades )
            {
                IProject project = facade.getProject();
                String groupId = facade.getArtifactKey().groupId();
                String artifactId = facade.getArtifactKey().artifactId();
                String version = facade.getArtifactKey().version();
                String packaging = facade.getPackaging();

                result.append( "- Project: " ).append( project.getName() ).append( "\n" );
                result.append( "  GroupId: " ).append( groupId ).append( "\n" );
                result.append( "  ArtifactId: " ).append( artifactId ).append( "\n" );
                result.append( "  Version: " ).append( version ).append( "\n" );
                result.append( "  Packaging: " ).append( packaging ).append( "\n" );
                result.append( "\n" );
            }

            return result.toString();

        }
        catch ( Exception e )
        {
            throw new RuntimeException( "Error listing Maven projects: " + e.getMessage(), e );
        }
    }

    /**
     * Gets Maven project dependencies.
     * 
     * @param projectName
     *            The name of the Maven project
     * @return A list of dependencies with their details
     */
    public String getProjectDependencies( String projectName )
    {
        Objects.requireNonNull( projectName, "Project name cannot be null" );

        if ( projectName.isEmpty() )
        {
            throw new IllegalArgumentException( "Error: Project name cannot be empty." );
        }

        IMavenProjectFacade facade = mavenFacade( projectName );

        // Get dependencies
        final StringBuilder result = new StringBuilder();
        result.append( "Dependencies for project '" ).append( projectName ).append( "':\n\n" );

        final IMaven maven = MavenPlugin.getMaven();
        final IMavenExecutionContext context = maven.createExecutionContext();

        try
        {
            // Execute in Maven context to get dependencies
            context.execute( new ICallable<Void>()
            {
                @Override
                public Void call( IMavenExecutionContext context, IProgressMonitor monitor ) throws CoreException
                {
                    try
                    {
                        // Read the project using the available API
                        MavenProject mavenProject = maven.readProject( facade.getPomFile(), monitor );

                        // Add note about dependency extraction method
                        result.append( "Note: Showing dependencies from the Maven project model.\n\n" );

                        // Get the dependencies from the model
                        List<org.apache.maven.model.Dependency> dependencies = mavenProject.getModel().getDependencies();

                        if ( dependencies.isEmpty() )
                        {
                            result.append( "No dependencies found in this project.\n" );
                        }
                        else
                        {
                            for ( org.apache.maven.model.Dependency dependency : dependencies )
                            {
                                result.append( "- GroupId: " ).append( dependency.getGroupId() ).append( "\n" );
                                result.append( "  ArtifactId: " ).append( dependency.getArtifactId() ).append( "\n" );
                                result.append( "  Version: " ).append( dependency.getVersion() ).append( "\n" );
                                result.append( "  Scope: " ).append( dependency.getScope() != null ? dependency.getScope() : "compile" ).append( "\n" );
                                result.append( "\n" );
                            }
                        }

                        return null;
                    }
                    catch ( Exception e )
                    {
                        throw new CoreException( org.eclipse.core.runtime.Status.error( "Error analyzing dependencies", e ) );
                    }
                }
            }, new NullProgressMonitor() );

            return result.toString();

        }
        catch ( CoreException e )
        {
            throw new RuntimeException( "Error retrieving project dependencies: " + e.getMessage(), e );
        }
    }

    /**
     * Parses Maven goals from a space-separated string.
     */
    private List<String> parseGoals( String goals )
    {
        List<String> goalList = new ArrayList<>();
        if ( goals != null && !goals.trim().isEmpty() )
        {
            for ( String goal : goals.split( "\\s+" ) )
            {
                if ( !goal.trim().isEmpty() )
                {
                    goalList.add( goal.trim() );
                }
            }
        }
        return goalList;
    }

    /**
     * Parses Maven profiles from a comma-separated string.
     */
    private List<String> parseProfiles( String profiles )
    {
        List<String> profileList = new ArrayList<>();
        if ( profiles != null && !profiles.trim().isEmpty() )
        {
            for ( String profile : profiles.split( "," ) )
            {
                if ( !profile.trim().isEmpty() )
                {
                    profileList.add( profile.trim() );
                }
            }
        }
        return profileList;
    }
}

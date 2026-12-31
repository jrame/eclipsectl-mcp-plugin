package eclipsectlmcp.mcp;

import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Tells a client that asked for progress that its tool call is still running, by reporting the elapsed seconds.
 * Builds, tests and Maven goals can stay silent for minutes, and clients may otherwise give up on them.
 * <p>
 * Sending blocks while the client does not read its connection, until the write timeout of Tomcat. Reports are
 * therefore sent from a few threads, one report at a time per call, so a stuck client delays neither the other calls nor
 * its tool. When all these threads are blocked, reports are dropped rather than queued: the next one replaces them.
 */
public final class ToolProgress implements AutoCloseable
{
    static final Duration INTERVAL = Duration.ofSeconds(5);

    /** How long a finished call waits for a report being sent. */
    static final Duration CLOSE_WAIT = Duration.ofSeconds( 1 );

    /** Reports sent at once. Sending is short unless the client is stuck, so this is plenty for {@link ToolThreadPool}. */
    static final int MAX_SENDERS = 16;

    /** Only hands the reports over to {@link #senders}: it is shared by all calls and must never block. */
    private static ScheduledExecutorService scheduler;

    /** Without a queue: refuses a report when no thread is free. Idle threads end after a minute. */
    private static ExecutorService senders;

    private final Consumer<Long> report;
    private final long start = System.nanoTime();
    private final ScheduledFuture<?> schedule;
    /** Held while a report is handed over and sent. */
    private final Semaphore sending = new Semaphore( 1 );
    private volatile boolean closed;

    private ToolProgress( Consumer<Long> report, Duration interval )
    {
        this.report = report;
        this.schedule = schedule( this::tick, interval );
    }

    /** Calls {@code report} with the elapsed seconds at each interval until closed. */
    static ToolProgress start( Duration interval, Consumer<Long> report )
    {
        return new ToolProgress( report, interval );
    }

    /** The executors are created on first use, and again after {@link #shutdown()}, as those of {@link ToolThreadPool}. */
    private static synchronized ScheduledFuture<?> schedule( Runnable tick, Duration interval )
    {
        if ( scheduler == null )
        {
            scheduler = Executors.newSingleThreadScheduledExecutor( task -> ToolThreadPool.daemon( task, "eclipsectl-mcp-progress" ) );
            senders = new ThreadPoolExecutor( 0, MAX_SENDERS, 60, TimeUnit.SECONDS, new SynchronousQueue<>(),
                    task -> ToolThreadPool.daemon( task, "eclipsectl-mcp-progress-sender" ) );
        }
        return scheduler.scheduleWithFixedDelay( tick, interval.toMillis(), interval.toMillis(), TimeUnit.MILLISECONDS );
    }

    private static synchronized void execute( Runnable send )
    {
        if ( senders == null )
        {
            throw new RejectedExecutionException( "stopped" );
        }
        senders.execute( send );
    }

    /** Stops all reports and interrupts those being sent; called when the plugin stops. */
    public static synchronized void shutdown()
    {
        if ( scheduler != null )
        {
            scheduler.shutdownNow();
            senders.shutdownNow();
        }
        scheduler = null;
        senders = null;
    }

    private void tick()
    {
        if ( !closed && sending.tryAcquire() ) // Otherwise the previous report is still being sent: skip this one.
        {
            try
            {
                execute( this::send );
            }
            catch ( RejectedExecutionException e )
            {
                sending.release(); // All senders are busy: drop this report, the next one tells the same.
            }
        }
    }

    private void send()
    {
        try
        {
            if ( !closed )
            {
                report.accept( TimeUnit.NANOSECONDS.toSeconds( System.nanoTime() - start ) );
            }
        }
        catch ( RuntimeException e )
        {
            // The client is gone or does not listen: progress is optional and must not affect the tool.
            stop();
        }
        finally
        {
            sending.release();
        }
    }

    private void stop()
    {
        closed = true;
        schedule.cancel( false );
    }

    /**
     * No report starts after this. Waits for one being sent, so that it does not follow the tool result, but not longer
     * than {@link #CLOSE_WAIT}: the result must not depend on it.
     */
    @Override
    public void close()
    {
        stop();
        try
        {
            sending.tryAcquire( CLOSE_WAIT.toMillis(), TimeUnit.MILLISECONDS );
        }
        catch ( InterruptedException e )
        {
            Thread.currentThread().interrupt();
        }
    }
}

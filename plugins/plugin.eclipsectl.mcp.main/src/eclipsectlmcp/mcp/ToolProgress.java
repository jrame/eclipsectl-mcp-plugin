package eclipsectlmcp.mcp;

import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Tells a client that asked for progress that its tool call is still running, by reporting the elapsed seconds.
 * Builds, tests and Maven goals can stay silent for minutes, and clients may otherwise give up on them.
 * <p>
 * Sending blocks while the client does not read its connection, until the write timeout of Tomcat. Each call therefore
 * sends from a thread of its own, one report at a time, so a stuck client delays neither the other calls nor its tool.
 */
final class ToolProgress implements AutoCloseable
{
    static final Duration INTERVAL = Duration.ofSeconds(5);

    /** How long a finished call waits for a report being sent. */
    static final Duration CLOSE_WAIT = Duration.ofSeconds( 1 );

    /** Only hands the reports over to {@link #SENDERS}: it is shared by all calls and must never block. */
    private static final ScheduledExecutorService SCHEDULER = Executors.newSingleThreadScheduledExecutor(
            task -> ToolThreadPool.daemon( task, "eclipsectl-mcp-progress" ) );

    /** At most one thread per call in progress; idle threads end after a minute. */
    private static final ExecutorService SENDERS = Executors.newCachedThreadPool(
            task -> ToolThreadPool.daemon( task, "eclipsectl-mcp-progress-sender" ) );

    private final Consumer<Long> report;
    private final long start = System.nanoTime();
    private final ScheduledFuture<?> schedule;
    /** Held while a report is handed over and sent. */
    private final Semaphore sending = new Semaphore( 1 );
    private volatile boolean closed;

    private ToolProgress( Consumer<Long> report, Duration interval )
    {
        this.report = report;
        this.schedule = SCHEDULER.scheduleWithFixedDelay( this::tick, interval.toMillis(), interval.toMillis(), TimeUnit.MILLISECONDS );
    }

    /** Calls {@code report} with the elapsed seconds at each interval until closed. */
    static ToolProgress start( Duration interval, Consumer<Long> report )
    {
        return new ToolProgress( report, interval );
    }

    private void tick()
    {
        if ( !closed && sending.tryAcquire() ) // Otherwise the previous report is still being sent: skip this one.
        {
            SENDERS.execute( this::send );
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

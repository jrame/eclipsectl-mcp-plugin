package eclipsectlmcp.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URL;
import java.net.URLClassLoader;
import java.time.Duration;
import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(30)
public class ToolProgressTest
{
    private static final Duration INTERVAL = Duration.ofMillis(20);

    @Test
    public void aBlockedReportDelaysNeitherOtherCallsNorItsOwnResult() throws Exception
    {
        var blocked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var blockedReports = new AtomicInteger();
        try
        {
            var stuck = ToolProgress.start(INTERVAL, seconds -> {
                blockedReports.incrementAndGet();
                blocked.countDown();
                await(release);
            });
            assertTrue(blocked.await(5, TimeUnit.SECONDS));

            var others = new CountDownLatch(3);
            try (var other = ToolProgress.start(INTERVAL, seconds -> others.countDown()))
            {
                assertTrue(others.await(5, TimeUnit.SECONDS), "another call must still report its progress");
            }

            long start = System.nanoTime();
            stuck.close();
            var waited = Duration.ofNanos(System.nanoTime() - start);
            assertTrue(waited.compareTo(ToolProgress.CLOSE_WAIT.plusSeconds(2)) < 0, "close waited " + waited);
        }
        finally
        {
            release.countDown();
        }
        Thread.sleep(INTERVAL.toMillis() * 5);
        assertEquals(1, blockedReports.get(), "one report at a time, and none after the call");
    }

    @Test
    public void blockedClientsShareALimitedNumberOfThreads() throws Exception
    {
        int calls = ToolProgress.MAX_SENDERS * 3;
        var blocked = new CountDownLatch(ToolProgress.MAX_SENDERS);
        var release = new CountDownLatch(1);
        var sending = new AtomicInteger();
        var reported = new CountDownLatch(calls);
        var progresses = new ArrayList<ToolProgress>();
        try
        {
            for (int i = 0; i < calls; i++)
            {
                var first = new AtomicBoolean(true);
                progresses.add(ToolProgress.start(INTERVAL, seconds -> {
                    sending.incrementAndGet();
                    blocked.countDown();
                    await(release);
                    if (first.getAndSet(false))
                        reported.countDown();
                }));
            }
            assertTrue(blocked.await(5, TimeUnit.SECONDS));
            Thread.sleep(INTERVAL.toMillis() * 10);
            assertEquals(ToolProgress.MAX_SENDERS, sending.get(), "the other reports are dropped");
            assertEquals(ToolProgress.MAX_SENDERS, threads("eclipsectl-mcp-progress-sender"));

            release.countDown();
            assertTrue(reported.await(10, TimeUnit.SECONDS), "a call whose reports were dropped must report again");
        }
        finally
        {
            release.countDown();
            progresses.forEach(ToolProgress::close);
        }
    }

    @Test
    public void shutdownEndsTheThreadsAndALaterCallStartsThemAgain() throws Exception
    {
        var blocked = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        try (var progress = ToolProgress.start(INTERVAL, seconds -> {
            blocked.countDown();
            try
            {
                new CountDownLatch(1).await();
            }
            catch (InterruptedException e)
            {
                interrupted.countDown();
            }
        }))
        {
            assertTrue(blocked.await(5, TimeUnit.SECONDS));
            ToolProgress.shutdown();
            assertTrue(interrupted.await(5, TimeUnit.SECONDS));
            for (int i = 0; i < 100 && threads("eclipsectl-mcp-progress") > 0; i++)
                Thread.sleep(50);
            assertEquals(0, threads("eclipsectl-mcp-progress"));
        }

        var reported = new CountDownLatch(1);
        try (var progress = ToolProgress.start(INTERVAL, seconds -> reported.countDown()))
        {
            assertTrue(reported.await(5, TimeUnit.SECONDS));
        }
    }

    private static long threads(String prefix)
    {
        return Thread.getAllStackTraces().keySet().stream().filter(thread -> thread.getName().startsWith(prefix)).count();
    }

    @Test
    public void closeWaitsForAReportBeingSent() throws Exception
    {
        var sending = new CountDownLatch(1);
        var sent = new AtomicBoolean();
        var progress = ToolProgress.start(INTERVAL, seconds -> {
            sending.countDown();
            pause(200);
            sent.set(true);
        });
        assertTrue(sending.await(5, TimeUnit.SECONDS));
        progress.close();
        assertTrue(sent.get(), "the report must not follow the tool result");
    }

    @Test
    public void aFailedReportStopsTheNextOnes() throws Exception
    {
        var reports = new AtomicInteger();
        try (var progress = ToolProgress.start(INTERVAL, seconds -> {
            reports.incrementAndGet();
            throw new IllegalStateException("client gone");
        }))
        {
            Thread.sleep(INTERVAL.toMillis() * 15);
            assertEquals(1, reports.get());
        }
    }

    @Test
    public void threadsDoNotKeepTheClassLoaderOfTheRequest() throws Exception
    {
        var thread = Thread.currentThread();
        var original = thread.getContextClassLoader();
        var expected = ToolThreadPool.class.getClassLoader();
        try (var webApplication = new URLClassLoader(new URL[0], original))
        {
            thread.setContextClassLoader(webApplication);
            assertSame(expected, ToolThreadPool.get().submit(() -> Thread.currentThread().getContextClassLoader()).get());

            var sender = new CompletableFuture<ClassLoader>();
            try (var progress = ToolProgress.start(INTERVAL, seconds -> sender.complete(Thread.currentThread().getContextClassLoader())))
            {
                assertSame(expected, sender.get(5, TimeUnit.SECONDS));
            }
        }
        finally
        {
            thread.setContextClassLoader(original);
        }
    }

    private static void await(CountDownLatch latch)
    {
        try
        {
            latch.await();
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
        }
    }

    private static void pause(long millis)
    {
        try
        {
            Thread.sleep(millis);
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
        }
    }
}

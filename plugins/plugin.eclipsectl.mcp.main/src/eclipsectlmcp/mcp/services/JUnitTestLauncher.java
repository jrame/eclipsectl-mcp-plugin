package eclipsectlmcp.mcp.services;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.jdt.core.IJavaElement;
import org.eclipse.jdt.internal.junit.model.TestRunSession;
import org.eclipse.jdt.junit.JUnitCore;
import org.eclipse.jdt.junit.TestRunListener;
import org.eclipse.jdt.junit.model.ITestRunSession;

import eclipsectlmcp.tools.UISynchronizeCallable;

/**
 * Launches the JUnit tests of a project, package, class or method and waits for the session of that
 * launch. The launch is identified by its configuration, which is created for this run only and deleted
 * once the launch has terminated.
 */
@SuppressWarnings("restriction")
final class JUnitTestLauncher {

    private static final String FRAMEWORK = "JUnit";
    /** Delay after the launch terminated for the JUnit model to deliver the end of its session. */
    private static final long TERMINATION_GRACE_NANOS = TimeUnit.SECONDS.toNanos(3);
    private static final long POLL_MILLIS = 200;

    private JUnitTestLauncher() {
    }

    /**
     * @param kind JUnit 4 or JUnit 5, or {@code null} to let Eclipse detect the runner from the classpath
     */
    static TestRunReport run(UISynchronizeCallable uiSync, IJavaElement target, LaunchConfigurationKind kind,
            String mode, int timeout) throws Exception {
        ILaunchConfiguration configuration = JUnitLaunchConfigurations.create(target, kind);
        CompletableFuture<ITestRunSession> finished = new CompletableFuture<>();
        TestRunListener listener = new TestRunListener() {
            @Override
            public void sessionFinished(ITestRunSession session) {
                if (session instanceof TestRunSession junit && junit.getLaunch() != null
                        && configuration.equals(junit.getLaunch().getLaunchConfiguration())) {
                    finished.complete(session);
                }
            }
        };
        // Registered before the launch: a short test can finish before configuration.launch returns.
        JUnitCore.addTestRunListener(listener);
        try {
            ILaunch launch = uiSync.syncCall(() -> configuration.launch(mode, new NullProgressMonitor()));
            if (launch == null) {
                return TestRunReport.problem(FRAMEWORK, TestRunReport.Status.NOT_STARTED, "",
                        "Error: The JUnit launch did not start.");
            }
            return await(launch, finished, timeout);
        } finally {
            JUnitCore.removeTestRunListener(listener);
            // Deleted now, or once the launch terminates if it is still running (timeout, interruption).
            TemporaryLaunchConfigurations.getInstance().release(configuration);
        }
    }

    private static TestRunReport await(ILaunch launch, CompletableFuture<ITestRunSession> finished, int timeout)
            throws ExecutionException {
        String launchIdLine = LaunchHistory.idLine(launch);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeout);
        long terminatedAt = 0;
        try {
            while (true) {
                try {
                    return JUnitResultCollector.collect(launchIdLine, finished.get(POLL_MILLIS, TimeUnit.MILLISECONDS));
                } catch (TimeoutException e) {
                    // Keep waiting below.
                }
                long now = System.nanoTime();
                if (launch.isTerminated()) {
                    if (terminatedAt == 0) {
                        terminatedAt = now;
                    } else if (now - terminatedAt > TERMINATION_GRACE_NANOS) {
                        // Stopped, crashed or never-started runs may end without a finished session.
                        return endedWithoutFinishedSession(launch, launchIdLine);
                    }
                }
                if (now - deadline > 0) {
                    return TestRunReport.problem(FRAMEWORK, TestRunReport.Status.TIMED_OUT, launchIdLine,
                            "Error: Test execution timed out after " + timeout + " seconds.\n" + launchIdLine
                                    + partialCounts(launch)
                                    + "The launch is still running; use its Launch ID to inspect or terminate it.\n");
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return TestRunReport.problem(FRAMEWORK, TestRunReport.Status.INTERRUPTED, launchIdLine,
                    "Error: Interrupted while waiting for the test results.\n" + launchIdLine + partialCounts(launch));
        }
    }

    private static TestRunReport endedWithoutFinishedSession(ILaunch launch, String launchIdLine) {
        TestRunSession session = JUnitSessionService.find(launch);
        if (session != null && session.getStartTime() != 0) {
            return JUnitResultCollector.collect(launchIdLine, session);
        }
        return TestRunReport.problem(FRAMEWORK, TestRunReport.Status.NO_RESULTS, launchIdLine,
                "Error: No test results collected. The test run may have failed to start.\n" + launchIdLine
                        + LaunchHistory.exitCodes(launch));
    }

    private static String partialCounts(ILaunch launch) {
        TestRunSession session = JUnitSessionService.find(launch);
        return session == null ? "" : "Results so far: " + JUnitSessionService.counts(session) + "\n";
    }
}

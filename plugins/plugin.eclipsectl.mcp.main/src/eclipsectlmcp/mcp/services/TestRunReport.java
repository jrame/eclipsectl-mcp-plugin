package eclipsectlmcp.mcp.services;

import java.util.List;

/**
 * Typed outcome of one test launch. Counters are always read from the framework's model, never parsed
 * from text; {@link TestReportFormatter} turns the report into the MCP response.
 *
 * @param framework display name of the framework, e.g. "JUnit" or "TestNG"
 * @param launchIdLine "Launch ID: ...\n" when a launch was started, otherwise empty
 * @param runName name of the JUnit test run, or {@code null}
 * @param details framework-specific header lines (TestNG selection, exit codes), possibly empty
 * @param counts counters, or {@code null} when the framework model does not hold them
 * @param countsFinal {@code false} when the counters only cover part of the run
 * @param cases individual test results, empty when the framework model does not expose them
 * @param containerFailures failures of test containers themselves (class initialization, @AfterAll...)
 * @param message explanation for every status but {@link Status#COMPLETED}, or a note about the counters
 */
record TestRunReport(String framework, Status status, String launchIdLine, String runName, String details,
        TestCounts counts, boolean countsFinal, List<TestCaseResult> cases, List<TestCaseResult> containerFailures,
        String message) {

    enum Status {
        /** The framework reported the end of the run. */
        COMPLETED,
        /** The run ended before completion: stopped, aborted or its JVM exited. */
        STOPPED,
        /** The run did not end within the timeout; the launch keeps running. */
        TIMED_OUT,
        /** The launch ended without the framework reporting any result. */
        NO_RESULTS,
        /** The launch could not be started. */
        NOT_STARTED,
        /** The calling thread was interrupted while waiting for the results. */
        INTERRUPTED,
        /** No launch was needed: nothing to run. */
        SKIPPED
    }

    TestRunReport {
        launchIdLine = launchIdLine == null ? "" : launchIdLine;
        details = details == null ? "" : details;
        cases = cases == null ? List.of() : List.copyOf(cases);
        containerFailures = containerFailures == null ? List.of() : List.copyOf(containerFailures);
        message = message == null ? "" : message;
    }

    /** A JUnit session read from the Eclipse JUnit model. */
    static TestRunReport junit(String launchIdLine, String runName, List<TestCaseResult> cases,
            List<TestCaseResult> containerFailures, boolean completed) {
        return new TestRunReport("JUnit", completed ? Status.COMPLETED : Status.STOPPED, launchIdLine, runName, "",
                TestCounts.of(cases), completed, cases, containerFailures,
                completed ? "" : "The test run ended before completion; the counters cover the tests that ran.");
    }

    /** A terminated TestNG launch, with the counters of the TestNG results view when it holds the run. */
    static TestRunReport testNg(String launchIdLine, String details, TestCounts counts, boolean countsFinal) {
        return new TestRunReport("TestNG", Status.COMPLETED, launchIdLine, null, details, counts,
                counts != null && countsFinal, List.of(), List.of(), counts == null
                        ? "Counts unavailable: the TestNG results view does not hold this run."
                        : countsFinal ? "" : "The TestNG results view had not recorded the whole run yet.");
    }

    /** A launch that produced no usable result; {@code message} is the complete error text. */
    static TestRunReport problem(String framework, Status status, String launchIdLine, String message) {
        return new TestRunReport(framework, status, launchIdLine, null, "", null, false, List.of(), List.of(),
                message);
    }

    /** Nothing was launched, e.g. a project without any test framework on its classpath. */
    static TestRunReport skipped(String message) {
        return new TestRunReport("", Status.SKIPPED, "", null, "", null, false, List.of(), List.of(), message);
    }

    /** The counters to add to an overall summary, or {@code null} when they are missing or partial. */
    TestCounts finalCounts() {
        return status == Status.COMPLETED && countsFinal ? counts : null;
    }

    /** Failing tests are a normal result; only a run that could not deliver its results is an MCP error. */
    boolean isError() {
        return status != Status.COMPLETED && status != Status.SKIPPED;
    }
}

package eclipsectlmcp.mcp.services;

import java.util.List;

/**
 * Test counters of one or several runs. {@code passed} and {@code errors} are {@code null} when the
 * framework does not report them (TestNG counts errors as failures): an unknown counter is never
 * replaced by zero or by a value derived from the others.
 */
record TestCounts(int total, Integer passed, int failed, Integer errors, int skipped, int notRun) {

    static final TestCounts NONE = new TestCounts(0, 0, 0, 0, 0, 0);

    /** Counters of individually known test cases: every counter is known. */
    static TestCounts of(List<TestCaseResult> cases) {
        int passed = 0;
        int failed = 0;
        int errors = 0;
        int skipped = 0;
        int notRun = 0;
        for (TestCaseResult result : cases) {
            switch (result.outcome()) {
                case PASSED -> passed++;
                case FAILED -> failed++;
                case ERROR -> errors++;
                case SKIPPED -> skipped++;
                case NOT_RUN -> notRun++;
            }
        }
        return new TestCounts(cases.size(), passed, failed, errors, skipped, notRun);
    }

    /** Sum of two independent runs; a counter unknown on either side stays unknown. */
    TestCounts plus(TestCounts other) {
        return new TestCounts(total + other.total, sum(passed, other.passed), failed + other.failed,
                sum(errors, other.errors), skipped + other.skipped, notRun + other.notRun);
    }

    boolean hasFailures() {
        return failed > 0 || (errors != null && errors > 0);
    }

    /** "Total: n, Passed: n, Failed: n, Errors: n, Skipped: n", plus "Not run: n" when tests did not run. */
    String describe() {
        return "Total: " + total + ", Passed: " + known(passed) + ", Failed: " + failed + ", Errors: "
                + known(errors) + ", Skipped: " + skipped + (notRun > 0 ? ", Not run: " + notRun : "");
    }

    static String known(Integer value) {
        return value == null ? "unavailable" : value.toString();
    }

    private static Integer sum(Integer left, Integer right) {
        return left == null || right == null ? null : left + right;
    }
}

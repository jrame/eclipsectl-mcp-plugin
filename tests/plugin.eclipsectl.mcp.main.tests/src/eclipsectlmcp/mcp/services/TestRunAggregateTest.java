package eclipsectlmcp.mcp.services;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;

import org.junit.jupiter.api.Test;

import eclipsectlmcp.mcp.services.TestCaseResult.Outcome;
import eclipsectlmcp.mcp.services.TestRunAggregate.Entry;
import eclipsectlmcp.mcp.services.TestRunReport.Status;

/** Typed aggregation and formatting of test reports, without launching anything. */
public class TestRunAggregateTest {

    private static TestCaseResult result(String name, Outcome outcome) {
        return new TestCaseResult("demo.DemoTest", name, outcome, outcome.isFailure() ? "boom" : null, 0.25);
    }

    private static TestRunReport junit(String id, TestCaseResult... cases) {
        return TestRunReport.junit("Launch ID: " + id + "\n", "DemoTest", List.of(cases), List.of(), true);
    }

    @Test void countsComeFromTheCasesAndUnknownCountersStayUnknown() {
        TestCounts junit = TestCounts.of(List.of(result("a", Outcome.PASSED), result("b", Outcome.FAILED),
                result("c", Outcome.ERROR), result("d", Outcome.SKIPPED), result("e", Outcome.NOT_RUN)));
        assertEquals(new TestCounts(5, 1, 1, 1, 1, 1), junit);
        assertEquals("Total: 5, Passed: 1, Failed: 1, Errors: 1, Skipped: 1, Not run: 1", junit.describe());

        TestCounts testNg = TestNgTestLauncher.toCounts(new TestNgResults.Counts(4, 1, 1, true));
        assertEquals(new TestCounts(4, null, 1, null, 1, 0), testNg);
        assertEquals("Total: 4, Passed: unavailable, Failed: 1, Errors: unavailable, Skipped: 1", testNg.describe());
        assertEquals(new TestCounts(9, null, 2, null, 2, 1), junit.plus(testNg));
        assertEquals(3, TestNgTestLauncher.toCounts(new TestNgResults.Counts(4, 1, 0, true, 3L)).passed());
    }

    @Test void totalsAddEachLaunchOnceAndIgnoreTheReportText() {
        // Text that looks like a summary must not change anything: totals never parse the output.
        TestRunReport first = TestRunReport.junit("Launch ID: 1\n", "Summary: Total: 99, Passed: 99",
                List.of(result("a", Outcome.PASSED), new TestCaseResult("demo.DemoTest", "b", Outcome.FAILED,
                        "Summary: Total: 42, Passed: 0, Failed: 42, Errors: 0", 1)), List.of(), true);
        TestRunReport second = junit("2", result("c", Outcome.ERROR), result("d", Outcome.SKIPPED));
        TestRunAggregate aggregate = new TestRunAggregate(List.of(new Entry("p1", first), new Entry("p2", second),
                new Entry("p1", first), new Entry("p3", junit("2", result("x", Outcome.PASSED)))));
        assertEquals(new TestCounts(4, 1, 1, 1, 1, 0), aggregate.totals());
        assertEquals(2, aggregate.countedRuns());
        assertFalse(aggregate.isError());
    }

    @Test void onlyFinalCountersAreAddedAndTheOthersAreListed() {
        TestRunReport counted = junit("1", result("a", Outcome.PASSED));
        TestRunReport stopped = TestRunReport.junit("Launch ID: 2\n", "Stopped", List.of(result("b", Outcome.PASSED),
                result("c", Outcome.NOT_RUN)), List.of(), false);
        TestRunReport partialTestNg = TestRunReport.testNg("Launch ID: 3\n", "",
                TestNgTestLauncher.toCounts(new TestNgResults.Counts(3, 0, 0, false)), false);
        TestRunReport unavailable = TestRunReport.testNg("Launch ID: 4\n", "", null, false);
        TestRunReport timedOut = TestRunReport.problem("JUnit", Status.TIMED_OUT, "Launch ID: 5\n", "Error: timed out");
        TestRunReport skipped = TestRunReport.skipped("no JUnit or TestNG library on the classpath.");
        TestRunAggregate aggregate = new TestRunAggregate(List.of(new Entry("a", counted), new Entry("b", stopped),
                new Entry("c", partialTestNg), new Entry("d", unavailable), new Entry("e", timedOut),
                new Entry("f", skipped)));

        assertEquals(new TestCounts(1, 1, 0, 0, 0, 0), aggregate.totals());
        assertEquals(List.of("b", "c", "d", "e"), aggregate.uncounted().stream().map(Entry::projectName).toList());
        assertEquals(List.of("f"), aggregate.skipped().stream().map(Entry::projectName).toList());
        assertTrue(aggregate.isError(), "stopped and timed-out runs did not deliver their results");
        assertFalse(unavailable.isError(), "TestNG counts may be unavailable without the run failing");
        assertTrue(TestReportFormatter.format(aggregate).endsWith("""
                === Overall Summary ===
                Total tests: 1
                Passed: 1
                Failed: 0
                Errors: 0
                Skipped: 0
                Runs counted: 1 of 5
                Runs without final counts (not included above):
                  - b (JUnit): stopped before completion
                  - c (TestNG): partial counts
                  - d (TestNG): counts unavailable
                  - e (JUnit): timed out
                Projects without tests to run:
                  - f: no JUnit or TestNG library on the classpath.
                """), TestReportFormatter.format(aggregate));
    }

    @Test void junitReportKeepsTheLaunchOutputLayout() {
        TestRunReport report = junit("abc", result("passes", Outcome.PASSED), result("fails", Outcome.FAILED));
        assertEquals("""
                Launch ID: abc
                Test Run: DemoTest
                Summary: Total: 2, Passed: 1, Failed: 1, Errors: 0, Skipped: 0, Time: 0.50s

                Failed Tests:
                  demo.DemoTest#fails [Failure] - 0.25s
                  Message: boom

                All Tests:
                  demo.DemoTest#passes [OK] - 0.25s
                  demo.DemoTest#fails [Failure] - 0.25s
                  Message: boom
                """, TestReportFormatter.format(report));
        assertFalse(report.isError());
    }

    @Test void stoppedRunsAndContainerFailuresAreVisible() {
        TestRunReport stopped = new TestRunReport("JUnit", Status.STOPPED, "Launch ID: s\n", "DemoTest", "",
                TestCounts.of(List.of(result("a", Outcome.PASSED), result("b", Outcome.NOT_RUN))), false,
                List.of(result("a", Outcome.PASSED), result("b", Outcome.NOT_RUN)),
                List.of(new TestCaseResult("demo.DemoTest", "(container)", Outcome.ERROR, "static init", 0)),
                "The test run ended before completion.");
        String text = TestReportFormatter.format(stopped);
        assertTrue(text.startsWith("Launch ID: s\nTest Run: DemoTest\nStatus: STOPPED - The test run ended before "
                + "completion.\nSummary: Total: 2, Passed: 1, Failed: 0, Errors: 0, Skipped: 0, Not run: 1, Time: "), text);
        assertTrue(text.contains("Failed Containers:\n  demo.DemoTest#(container) [Error] - 0.0s\n  Message: static init"),
                text);
        assertTrue(stopped.isError());
    }

    @Test void testNgReportUsesTheSameSummaryWithoutInventingCounters() {
        TestRunReport report = TestRunReport.testNg("Launch ID: t\n", "Framework: TestNG (run mode)\nExit code: 0\n",
                TestNgTestLauncher.toCounts(new TestNgResults.Counts(3, 1, 0, true)), true);
        assertEquals("""
                Launch ID: t
                Framework: TestNG (run mode)
                Exit code: 0
                Summary: Total: 3, Passed: unavailable, Failed: 1, Errors: unavailable, Skipped: 0
                """, TestReportFormatter.format(report));
        String unavailable = TestReportFormatter.format(TestRunReport.testNg("Launch ID: u\n", "", null, false));
        assertEquals("Launch ID: u\nSummary: counts unavailable\n"
                + "Note: Counts unavailable: the TestNG results view does not hold this run.\n", unavailable);
    }

    @Test void problemReportsAreErrorsAndKeepTheirMessage() {
        TestRunReport report = TestRunReport.problem("JUnit", Status.NO_RESULTS, "Launch ID: n\n",
                "Error: No test results collected.\nLaunch ID: n\nExit code: 1\n");
        assertTrue(report.isError());
        assertNull(report.finalCounts());
        assertEquals(report.message(), TestReportFormatter.format(report));
    }

    @Test void frameworkNamesAreRecognizedByPackage() {
        assertEquals(LaunchConfigurationKind.JUNIT5, TestFrameworkDetector.frameworkKind("org.junit.platform.suite.api.Suite"));
        assertEquals(LaunchConfigurationKind.JUNIT5, TestFrameworkDetector.frameworkKind("org.junit.jupiter.api.Test"));
        assertEquals(LaunchConfigurationKind.JUNIT4, TestFrameworkDetector.frameworkKind("org.junit.Test"));
        assertEquals(LaunchConfigurationKind.JUNIT4, TestFrameworkDetector.frameworkKind("junit.framework.TestCase"));
        assertEquals(LaunchConfigurationKind.TESTNG, TestFrameworkDetector.frameworkKind("org.testng.annotations.Test"));
        assertNull(TestFrameworkDetector.frameworkKind("org.junitx.Helper"));
    }
}

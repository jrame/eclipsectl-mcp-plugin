package eclipsectlmcp.mcp.services;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Human-readable MCP text of test reports. The text is presentation only: nothing parses it back. */
final class TestReportFormatter {

    private TestReportFormatter() {
    }

    static String format(TestRunReport report) {
        return switch (report.status()) {
            case COMPLETED, STOPPED -> report.runName() != null ? junit(report) : testNg(report);
            default -> report.message();
        };
    }

    /** "Launch ID", "Test Run", "Summary", then the failed tests and every executed test. */
    private static String junit(TestRunReport report) {
        StringBuilder sb = new StringBuilder(report.launchIdLine());
        sb.append("Test Run: ").append(report.runName()).append('\n');
        if (report.status() == TestRunReport.Status.STOPPED) {
            sb.append("Status: STOPPED - ").append(report.message()).append('\n');
        }
        double seconds = report.cases().stream().mapToDouble(TestCaseResult::seconds).sum();
        sb.append("Summary: ").append(report.counts().describe()).append(", Time: ")
                .append(String.format(Locale.ROOT, "%.2f", seconds)).append("s\n\n");
        List<TestCaseResult> failed = report.cases().stream().filter(r -> r.outcome().isFailure()).toList();
        appendSection(sb, "Failed Tests", failed);
        appendSection(sb, "Failed Containers", report.containerFailures());
        sb.append("All Tests:\n");
        report.cases().forEach(r -> sb.append("  ").append(r).append('\n'));
        return sb.toString();
    }

    private static void appendSection(StringBuilder sb, String title, List<TestCaseResult> results) {
        if (!results.isEmpty()) {
            sb.append(title).append(":\n");
            results.forEach(r -> sb.append("  ").append(r).append('\n'));
            sb.append('\n');
        }
    }

    /** "Launch ID", the TestNG selection and exit codes, then the counters of the TestNG model. */
    private static String testNg(TestRunReport report) {
        StringBuilder sb = new StringBuilder(report.launchIdLine()).append(report.details());
        sb.append("Summary: ").append(report.counts() == null ? "counts unavailable" : report.counts().describe())
                .append('\n');
        if (!report.message().isEmpty()) {
            sb.append("Note: ").append(report.message()).append('\n');
        }
        return sb.toString();
    }

    static String format(TestRunAggregate aggregate) {
        Set<String> projects = new LinkedHashSet<>();
        aggregate.entries().forEach(entry -> projects.add(entry.projectName()));
        StringBuilder sb = new StringBuilder("Running tests in ").append(projects.size())
                .append(projects.size() == 1 ? " Java project:\n\n" : " Java projects:\n\n");
        boolean labelFrameworks = aggregate.severalRunsPerProject();
        for (TestRunAggregate.Entry entry : aggregate.entries()) {
            sb.append("=== Project: ").append(entry.projectName());
            if (labelFrameworks && !entry.report().framework().isEmpty()) {
                sb.append(" (").append(entry.report().framework()).append(')');
            }
            sb.append(" ===\n").append(format(entry.report()).stripTrailing()).append("\n\n");
        }

        TestCounts totals = aggregate.totals();
        sb.append("=== Overall Summary ===\n");
        sb.append("Total tests: ").append(totals.total()).append('\n');
        sb.append("Passed: ").append(TestCounts.known(totals.passed())).append('\n');
        sb.append("Failed: ").append(totals.failed()).append('\n');
        sb.append("Errors: ").append(TestCounts.known(totals.errors())).append('\n');
        sb.append("Skipped: ").append(totals.skipped()).append('\n');
        if (totals.notRun() > 0) {
            sb.append("Not run: ").append(totals.notRun()).append('\n');
        }
        List<TestRunAggregate.Entry> uncounted = aggregate.uncounted();
        sb.append("Runs counted: ").append(aggregate.countedRuns()).append(" of ")
                .append(aggregate.countedRuns() + uncounted.size()).append('\n');
        if (!uncounted.isEmpty()) {
            sb.append("Runs without final counts (not included above):\n");
            for (TestRunAggregate.Entry entry : uncounted) {
                sb.append("  - ").append(entry.projectName()).append(" (").append(entry.report().framework())
                        .append("): ").append(reason(entry.report())).append('\n');
            }
        }
        List<TestRunAggregate.Entry> skipped = aggregate.skipped();
        if (!skipped.isEmpty()) {
            sb.append("Projects without tests to run:\n");
            skipped.forEach(entry -> sb.append("  - ").append(entry.projectName()).append(": ")
                    .append(entry.report().message()).append('\n'));
        }
        return sb.toString();
    }

    private static String reason(TestRunReport report) {
        return switch (report.status()) {
            case COMPLETED -> report.counts() == null ? "counts unavailable" : "partial counts";
            case STOPPED -> "stopped before completion";
            case TIMED_OUT -> "timed out";
            case NO_RESULTS -> "no results collected";
            case NOT_STARTED -> "launch failed";
            case INTERRUPTED -> "interrupted";
            case SKIPPED -> "skipped";
        };
    }
}

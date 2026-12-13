package eclipsectlmcp.mcp.services;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * Test runs of several projects (or of several frameworks in one project). Totals are computed from the
 * typed counters of each launch, counted once even if a launch is listed twice, and only from launches
 * whose counters are final: partial or unavailable counters are listed instead of being guessed.
 */
record TestRunAggregate(List<Entry> entries) {

    record Entry(String projectName, TestRunReport report) {
    }

    TestRunAggregate {
        entries = List.copyOf(entries);
    }

    /** Sum of the final counters of each distinct launch. */
    TestCounts totals() {
        TestCounts totals = TestCounts.NONE;
        for (Entry entry : distinctLaunches()) {
            TestCounts counts = entry.report().finalCounts();
            if (counts != null) {
                totals = totals.plus(counts);
            }
        }
        return totals;
    }

    /** Distinct launches with final counters. */
    int countedRuns() {
        int count = 0;
        for (Entry entry : distinctLaunches()) {
            if (entry.report().finalCounts() != null) {
                count++;
            }
        }
        return count;
    }

    /** Launches without final counters: errors, timeouts, interrupted or partial runs. */
    List<Entry> uncounted() {
        List<Entry> result = new ArrayList<>();
        for (Entry entry : distinctLaunches()) {
            if (entry.report().status() != TestRunReport.Status.SKIPPED && entry.report().finalCounts() == null) {
                result.add(entry);
            }
        }
        return result;
    }

    /** Projects where nothing was launched. */
    List<Entry> skipped() {
        return entries.stream().filter(entry -> entry.report().status() == TestRunReport.Status.SKIPPED).toList();
    }

    boolean isError() {
        return entries.stream().anyMatch(entry -> entry.report().isError());
    }

    /** True when a project contributes several launches, so each section names its framework. */
    boolean severalRunsPerProject() {
        Set<String> projects = new HashSet<>();
        for (Entry entry : entries) {
            if (entry.report().status() != TestRunReport.Status.SKIPPED && !projects.add(entry.projectName())) {
                return true;
            }
        }
        return false;
    }

    private List<Entry> distinctLaunches() {
        Set<TestRunReport> reports = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<String> launchIds = new HashSet<>();
        List<Entry> result = new ArrayList<>();
        for (Entry entry : entries) {
            TestRunReport report = entry.report();
            String launchId = report.launchIdLine();
            if (reports.add(report) && (launchId.isEmpty() || launchIds.add(launchId))) {
                result.add(entry);
            }
        }
        return result;
    }
}

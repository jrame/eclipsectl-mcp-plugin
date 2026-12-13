package eclipsectlmcp.mcp.services;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.jdt.internal.junit.model.TestElement;
import org.eclipse.jdt.internal.junit.model.TestSuiteElement;
import org.eclipse.jdt.junit.model.ITestCaseElement;
import org.eclipse.jdt.junit.model.ITestElement;
import org.eclipse.jdt.junit.model.ITestElement.ProgressState;
import org.eclipse.jdt.junit.model.ITestElement.Result;
import org.eclipse.jdt.junit.model.ITestElementContainer;
import org.eclipse.jdt.junit.model.ITestRunSession;
import org.eclipse.jdt.junit.model.ITestSuiteElement;

/**
 * Reads the final state of a JUnit session from its test tree. Each test case element is read once, in
 * its final state, so a test reported several times (re-runs, late events) is never counted twice.
 */
@SuppressWarnings("restriction")
final class JUnitResultCollector {

    private final List<TestCaseResult> cases = new ArrayList<>();
    private final List<TestCaseResult> containerFailures = new ArrayList<>();

    private JUnitResultCollector() {
    }

    static TestRunReport collect(String launchIdLine, ITestRunSession session) {
        JUnitResultCollector collector = new JUnitResultCollector();
        collector.visit(session);
        boolean completed = session.getProgressState() == ProgressState.COMPLETED;
        return TestRunReport.junit(launchIdLine, session.getTestRunName(), collector.cases,
                collector.containerFailures, completed);
    }

    private void visit(ITestElementContainer container) {
        for (ITestElement child : container.getChildren()) {
            if (child instanceof ITestCaseElement test) {
                cases.add(new TestCaseResult(test.getTestClassName(), test.getTestMethodName(), outcome(test),
                        trace(test), test.getElapsedTimeInSeconds()));
            } else if (child instanceof ITestSuiteElement suite) {
                recordContainerFailure(suite);
                visit(suite);
            } else if (child instanceof ITestElementContainer other) {
                visit(other);
            }
        }
    }

    /** A container's own failure, e.g. a failing static initializer or @AfterAll, not its children's. */
    private void recordContainerFailure(ITestSuiteElement suite) {
        if (!(suite instanceof TestSuiteElement element)) {
            return;
        }
        Result own = element.getSuiteStatus().convertToResult();
        if (own == Result.FAILURE || own == Result.ERROR) {
            containerFailures.add(new TestCaseResult(suite.getSuiteTypeName(), "(container)",
                    own == Result.ERROR ? TestCaseResult.Outcome.ERROR : TestCaseResult.Outcome.FAILED,
                    trace(suite), suite.getElapsedTimeInSeconds()));
        }
    }

    private static TestCaseResult.Outcome outcome(ITestCaseElement test) {
        if (test instanceof TestElement element && element.isAssumptionFailure()) {
            return TestCaseResult.Outcome.SKIPPED;
        }
        Result result = test.getTestResult(false);
        if (result == Result.OK) {
            return TestCaseResult.Outcome.PASSED;
        }
        if (result == Result.FAILURE) {
            return TestCaseResult.Outcome.FAILED;
        }
        if (result == Result.ERROR) {
            return TestCaseResult.Outcome.ERROR;
        }
        if (result == Result.IGNORED) {
            return TestCaseResult.Outcome.SKIPPED;
        }
        return TestCaseResult.Outcome.NOT_RUN;
    }

    private static String trace(ITestElement element) {
        return element.getFailureTrace() == null ? "" : element.getFailureTrace().getTrace();
    }
}

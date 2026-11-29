package eclipsectlmcp.mcp.services;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;

import org.eclipse.core.runtime.ILog;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.e4.core.di.annotations.Creatable;
import org.eclipse.jdt.internal.junit.JUnitCorePlugin;
import org.eclipse.jdt.internal.junit.model.TestElement;
import org.eclipse.jdt.internal.junit.model.TestRunSession;
import org.eclipse.jdt.internal.junit.model.TestSuiteElement;
import org.eclipse.jdt.junit.model.ITestCaseElement;
import org.eclipse.jdt.junit.model.ITestElement.Result;

import eclipsectlmcp.mcp.ToolExecution;
import jakarta.inject.Inject;

@Creatable
@SuppressWarnings("restriction")
public class JUnitSessionService {
	private static final Map<TestRunSession, String> IMPORTED_IDS = new WeakHashMap<>();

	@Inject
	private ILog logger;

	public String listTestSessions(Integer limit) {
		try {
			List<TestRunSession> sessions = sessions().stream()
					.limit(limit == null ? 10 : Math.max(1, limit)).toList();
			if (sessions.isEmpty()) {
				return "No JUnit sessions found in Eclipse's test history.";
			}
			StringBuilder result = new StringBuilder("JUnit sessions (").append(sessions.size()).append("):\n");
			for (TestRunSession session : sessions) {
				result.append("- ").append(id(session)).append(" - ").append(name(session))
						.append(" [").append(status(session)).append("] - ").append(counts(session)).append('\n');
			}
			return result.toString();
		} catch (RuntimeException e) {
			logger.error("Error listing JUnit sessions", e);
			return ToolExecution.error("Error listing JUnit sessions: " + e.getMessage());
		}
	}

	public String getTestSession(String sessionId, Integer maxFailures) {
		if (sessionId == null || sessionId.isBlank()) {
			return ToolExecution.error("A session ID is required. Use listTestSessions to find one.");
		}
		try {
			for (TestRunSession session : sessions()) {
				if (id(session).equals(sessionId.trim())) {
					return describe(session, maxFailures == null ? 20 : Math.max(1, maxFailures));
				}
			}
			return ToolExecution.error("No JUnit session found for '" + sessionId
					+ "'. Use listTestSessions to see available sessions.");
		} catch (RuntimeException e) {
			logger.error("Error reading JUnit session", e);
			return ToolExecution.error("Error reading JUnit session: " + e.getMessage());
		}
	}

	static TestRunSession find(ILaunch launch) {
		return sessions().stream().filter(session -> session.getLaunch() == launch).findFirst().orElse(null);
	}

	static String counts(TestRunSession session) {
		return "run: " + session.getStartedCount()
				+ ", failed: " + (session.getFailureCount() + session.getErrorCount())
				+ ", skipped: " + (session.getIgnoredCount() + session.getAssumptionFailureCount());
	}

	private static List<TestRunSession> sessions() {
		return JUnitCorePlugin.getModel().getTestRunSessions();
	}

	private static String id(TestRunSession session) {
		ILaunch launch = session.getLaunch();
		if (launch != null) {
			return LaunchHistory.id(launch);
		}
		synchronized (IMPORTED_IDS) {
			return IMPORTED_IDS.computeIfAbsent(session, ignored -> UUID.randomUUID().toString());
		}
	}

	private static String name(TestRunSession session) {
		var project = session.getLaunchedProject();
		return session.getTestRunName() + (project == null ? "" : " (project " + project.getElementName() + ")");
	}

	private static String status(TestRunSession session) {
		if (session.isStarting()) {
			return "STARTING";
		}
		if (session.isRunning()) {
			return "RUNNING";
		}
		if (session.isStopped()) {
			return "STOPPED";
		}
		return session.getLaunch() != null && session.getStartTime() == 0 ? "NO RESULTS" : "COMPLETED";
	}

	private static String describe(TestRunSession session, int maxFailures) {
		StringBuilder result = new StringBuilder("JUnit session: ").append(name(session))
				.append("\nSession ID: ").append(id(session));
		if (session.getLaunch() != null) {
			result.append("\nLaunch ID: ").append(id(session));
		}
		result.append("\nStatus: ").append(status(session)).append("\nTests (JUnit): ").append(counts(session));

		List<TestElement> failures = Arrays.stream(session.getAllFailedTestElements())
				.filter(element -> isFailure(ownResult(element))).toList();
		if (failures.isEmpty()) {
			return result.append("\nNo test failures recorded.").toString();
		}
		result.append("\n\nJUnit failures (").append(failures.size()).append("):");
		for (TestElement failure : failures.stream().limit(maxFailures).toList()) {
			String testName = failure instanceof ITestCaseElement test
					? test.getTestClassName() + "#" + test.getTestMethodName() : failure.getTestName();
			String displayName = failure.getDisplayName();
			result.append("\n- ").append(testName);
			if (displayName != null && !displayName.isBlank() && !displayName.equals(failure.getTestName())) {
				result.append(" (\"").append(displayName).append("\")");
			}
			result.append(ownResult(failure) == Result.ERROR ? " [ERROR]" : " [FAILURE]");
			String trace = failure.getTrace();
			result.append('\n').append(trace == null || trace.isBlank() ? "Trace unavailable." : trace.stripTrailing());
		}
		if (failures.size() > maxFailures) {
			result.append("\n\n").append(failures.size() - maxFailures)
					.append(" additional failures omitted. Increase maxFailures to see them.");
		}
		return result.toString();
	}

	private static boolean isFailure(Result result) {
		return result == Result.ERROR || result == Result.FAILURE;
	}

	private static Result ownResult(TestElement element) {
		if (element.isAssumptionFailure()) {
			return Result.IGNORED;
		}
		// Suite results normally include child failures. Keep actual suite errors such as @AfterAll.
		return element instanceof TestSuiteElement suite
				? suite.getSuiteStatus().convertToResult() : element.getTestResult(false);
	}
}

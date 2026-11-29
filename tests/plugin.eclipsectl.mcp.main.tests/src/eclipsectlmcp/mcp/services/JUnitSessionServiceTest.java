package eclipsectlmcp.mcp.services;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;

import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchManager;
import org.eclipse.debug.core.Launch;
import org.eclipse.jdt.internal.junit.JUnitCorePlugin;
import org.eclipse.jdt.internal.junit.model.TestElement.Status;
import org.eclipse.jdt.internal.junit.model.TestRunSession;
import org.eclipse.jdt.internal.junit.model.TestSuiteElement;
import org.junit.jupiter.api.Test;

@SuppressWarnings("restriction")
public class JUnitSessionServiceTest {
	@Test
	public void reportsOnlyTheRequestedLaunchAndShowsTestAndSuiteFailures() {
		ILaunchConfiguration configuration = (ILaunchConfiguration) Proxy.newProxyInstance(
				ILaunchConfiguration.class.getClassLoader(), new Class<?>[] { ILaunchConfiguration.class },
				(proxy, method, args) -> method.getName().equals("getName") ? "Same tests" : null);
		ILaunch first = new Launch(configuration, ILaunchManager.RUN_MODE, null);
		ILaunch second = new Launch(configuration, ILaunchManager.RUN_MODE, null);
		TestRunSession older = session(first, "oldFailure");
		TestRunSession newer = session(second, "newFailure");
		TestSuiteElement brokenSuite = (TestSuiteElement) newer.createTestElement(newer.getTestRoot(),
				"broken-suite", "example.BrokenSuite", true, 0, false, null, null, null);
		newer.registerTestFailureStatus(brokenSuite, Status.ERROR, "suite setup trace", null, null);

		var model = JUnitCorePlugin.getModel();
		model.addTestRunSession(older);
		model.addTestRunSession(newer);
		try {
			var service = new JUnitSessionService();
			String firstId = LaunchHistory.id(first);
			String secondId = LaunchHistory.id(second);
			String sessions = service.listTestSessions(null);
			assertTrue(sessions.indexOf(secondId) >= 0 && sessions.indexOf(firstId) > sessions.indexOf(secondId), sessions);
			assertFalse(service.listTestSessions(1).contains(firstId));

			String details = service.getTestSession(secondId, null);
			assertTrue(details.contains("Launch ID: " + secondId), details);
			assertTrue(details.contains("run: 1, failed: 2, skipped: 0"), details);
			assertTrue(details.contains("example.Sample#newFailure (\"parameterized example\") [FAILURE]"), details);
			assertTrue(details.contains("at example.Sample.newFailure(Sample.java:42)"), details);
			assertTrue(details.contains("example.BrokenSuite [ERROR]\nsuite setup trace"), details);
			assertFalse(details.contains("oldFailure"), details);
			assertTrue(service.getTestSession(secondId, 1).contains("1 additional failures omitted"));
			assertTrue(service.getTestSession(firstId, null).contains("oldFailure"));
		} finally {
			model.removeTestRunSession(newer);
			model.removeTestRunSession(older);
		}
	}

	private static TestRunSession session(ILaunch launch, String method) {
		TestRunSession session = new TestRunSession("Same tests", null) {
			@Override public ILaunch getLaunch() { return launch; }
			@Override public long getStartTime() { return 1L; }
		};
		var suite = (TestSuiteElement) session.createTestElement(session.getTestRoot(),
				"suite", "example.Sample", true, 0, false, null, null, null);
		var test = session.createTestElement(suite, "test", method + "(example.Sample)",
				false, 0, false, "parameterized example", null, null);
		session.registerTestFailureStatus(test, Status.FAILURE,
				"java.lang.AssertionError\n\tat example.Sample." + method + "(Sample.java:42)", null, null);
		session.registerTestEnded(test, true);
		return session;
	}
}

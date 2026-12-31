package eclipsectlmcp.mcp.services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchManager;
import org.eclipse.debug.core.Launch;
import org.eclipse.debug.ui.DebugUITools;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.console.TextConsole;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import eclipsectlmcp.Activator;

public class LaunchExecutionServiceTest {
	@Test
	public void repeatedExecutionsKeepDistinctIdsAndRemainInHistoryAfterRemoval() {
		var history = new LaunchHistory();
		ILaunch first = new Launch(null, ILaunchManager.RUN_MODE, null);
		ILaunch second = new Launch(null, ILaunchManager.RUN_MODE, null);
		history.launchesAdded(new ILaunch[] { first, second });

		String firstId = LaunchHistory.id(first);
		String secondId = LaunchHistory.id(second);
		assertNotEquals(firstId, secondId);
		assertEquals(List.of(second, first), history.launches(new ILaunch[] { first, second }));

		history.launchesRemoved(new ILaunch[] { first });
		assertEquals(List.of(second, first), history.launches(new ILaunch[] { second }));
		assertEquals(firstId, LaunchHistory.id(first));
	}

	@Test
	public void historyIsBoundedAndOlderVisibleLaunchesKeepTheirIds() {
		var history = new LaunchHistory();
		ILaunch oldest = new Launch(null, ILaunchManager.RUN_MODE, null);
		history.launchesAdded(new ILaunch[] { oldest });
		String id = LaunchHistory.id(oldest);
		for (int i = 0; i < LaunchHistory.RECENT_LIMIT; i++) {
			history.launchesAdded(new ILaunch[] { new Launch(null, ILaunchManager.RUN_MODE, null) });
		}

		List<ILaunch> recent = history.launches(new ILaunch[0]);
		assertEquals(LaunchHistory.RECENT_LIMIT, recent.size());
		assertFalse(recent.contains(oldest));
		assertTrue(history.launches(new ILaunch[] { oldest }).contains(oldest));
		assertEquals(id, LaunchHistory.id(oldest));
	}

	@Test
	public void launchLogTailReturnsTheRequestedLines() throws Exception {
		Path log = Files.createTempFile("eclipsectl-launch-", ".log");
		try {
			Files.writeString(log, "one\r\ntwo\r\nthree\r\n");
			assertEquals("two\nthree", LaunchExecutionService.tailLog(log, 2));
		} finally {
			Files.deleteIfExists(log);
		}
	}

	@Test
	@Timeout(30)
	public void resolvesEclipseProcessConsolesForTwoLaunchesWithTheSameName() throws Exception {
		PlatformUI.getWorkbench().getDisplay().syncExec(DebugUITools::getLaunchGroups);
		var manager = DebugPlugin.getDefault().getLaunchManager();
		var configuration = manager.getLaunchConfigurationType("org.eclipse.jdt.launching.localJavaApplication")
				.newInstance(null, "Same console configuration");
		ILaunch first = new Launch(configuration, ILaunchManager.RUN_MODE, null);
		ILaunch second = new Launch(configuration, ILaunchManager.RUN_MODE, null);
		Path directory = Files.createTempDirectory("eclipsectl-console-test-");
		Path source = directory.resolve("Echo.java");
		Path log = directory.resolve("first.log");
		Process firstProcess = null;
		Process secondProcess = null;
		try {
			Files.writeString(source, """
					class Echo {
					    public static void main(String[] args) throws Exception {
					        System.in.read();
					    }
					}
					""");
			String java = ProcessHandle.current().info().command().orElseThrow();
			firstProcess = new ProcessBuilder(java, source.toString()).start();
			secondProcess = new ProcessBuilder(java, source.toString()).start();
			manager.addLaunch(first);
			manager.addLaunch(second);
			var firstRuntime = DebugPlugin.newProcess(first, firstProcess, "same process name");
			var secondRuntime = DebugPlugin.newProcess(second, secondProcess, "same process name");
			var service = Activator.getDefault().make(LaunchExecutionService.class);
			String firstId = LaunchHistory.id(first);
			String secondId = LaunchHistory.id(second);
			awaitOutput(service, firstId, "Console: ");
			awaitOutput(service, secondId, "Console: ");
			String active = service.listLaunches(null, true);
			assertTrue(active.startsWith("Active launches ("), active);
			assertTrue(active.contains("- " + firstId + " - Same console configuration [run, RUNNING]\n    same process name [running]\n"), active);
			assertTrue(active.contains(secondId), active);
			PlatformUI.getWorkbench().getDisplay().syncExec(() -> {
				((TextConsole) DebugUITools.getConsole(firstRuntime)).getDocument().set("output-from-first\n");
				((TextConsole) DebugUITools.getConsole(secondRuntime)).getDocument().set("output-from-second\n");
			});
			String firstOutput = awaitOutput(service, firstId, "output-from-first");
			String secondOutput = awaitOutput(service, secondId, "output-from-second");
			assertFalse(firstOutput.contains("output-from-second"), firstOutput);
			assertFalse(secondOutput.contains("output-from-first"), secondOutput);
			firstProcess.getOutputStream().close();
			secondProcess.getOutputStream().close();
			assertTrue(firstProcess.waitFor(10, TimeUnit.SECONDS));
			assertTrue(secondProcess.waitFor(10, TimeUnit.SECONDS));
			// Eclipse notices the end of a process in its own thread, a little later.
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
			while (!(first.isTerminated() && second.isTerminated()) && System.nanoTime() < deadline) {
				Thread.sleep(20);
			}

			Files.writeString(log, "output-from-first-log\n");
			first.setAttribute(LaunchHistory.LOG_PATH, log.toString());
			manager.removeLaunch(first);
			assertTrue(awaitOutput(service, firstId, "output-from-first-log").contains("Log: " + log));
			assertTrue(service.getLaunchStatus(secondId).contains("terminated, exit: 0"));
			assertFalse(service.listLaunches(null, true).contains(secondId), "a terminated launch is not active");
			assertTrue(service.listLaunches(null, false).contains(secondId + " - Same console configuration [run, TERMINATED]"));
		} finally {
			if (firstProcess != null) {
				firstProcess.destroyForcibly();
			}
			if (secondProcess != null) {
				secondProcess.destroyForcibly();
			}
			manager.removeLaunches(new ILaunch[] { first, second });
			Files.deleteIfExists(log);
			Files.deleteIfExists(source);
			Files.delete(directory);
		}
	}

	private static String awaitOutput(LaunchExecutionService service, String launchId, String expected)
			throws InterruptedException {
		String output = service.getLaunchConsoleOutput(launchId, 10);
		for (int i = 0; i < 50 && !output.contains(expected); i++) {
			Thread.sleep(100);
			output = service.getLaunchConsoleOutput(launchId, 10);
		}
		assertTrue(output.contains(expected), output);
		return output;
	}
}

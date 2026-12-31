package eclipsectlmcp.mcp.services;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.PlatformUI;
import org.junit.jupiter.api.Test;

import eclipsectlmcp.tools.UISynchronizeCallable;

public class DebugLaunchWaitTest {
	@Test
	public void completionWaitLeavesTheUiAvailableForTestNgReceiver() {
		ILaunch launch = (ILaunch) Proxy.newProxyInstance(ILaunch.class.getClassLoader(),
				new Class<?>[] { ILaunch.class }, (proxy, method, args) -> null);
		ILaunchConfiguration configuration = (ILaunchConfiguration) Proxy.newProxyInstance(
				ILaunchConfiguration.class.getClassLoader(), new Class<?>[] { ILaunchConfiguration.class },
				(proxy, method, args) -> switch (method.getName()) {
					case "getName" -> "TestNG test";
					case "supportsMode" -> true;
					default -> null;
				});
		var service = new EclipseRunService() {
			@Override ILaunchConfiguration findLaunchConfiguration(String name) {
				return configuration;
			}
			@Override ILaunch launch(ILaunchConfiguration actual, String mode) {
				assertSame(configuration, actual);
				assertEquals("debug", mode);
				assertNotNull(Display.getCurrent(), "Launching stays on the UI thread");
				return launch;
			}
		};
		service.sync = new UISynchronizeCallable() {
			@Override public <T> T syncCall(Callable<T> callable) {
				var result = new AtomicReference<T>();
				PlatformUI.getWorkbench().getDisplay().syncExec(() -> {
					try { result.set(callable.call()); }
					catch (Exception e) { throw new RuntimeException(e); }
				});
				return result.get();
			}
		};
		service.launchLogService = new LaunchLogService() {
			@Override public String startLogging(ILaunch actual, String name, String mode) { return "test.log"; }
			@Override public TerminationResult waitForTermination(ILaunch actual, long timeout) {
				assertSame(launch, actual);
				assertNull(Display.getCurrent(), "Waiting must not block TestNG's async UI connection");
				var receiverConnected = new AtomicReference<>(false);
				PlatformUI.getWorkbench().getDisplay().syncExec(() -> receiverConnected.set(true));
				assertTrue(receiverConnected.get());
				return new TerminationResult(0, Duration.ZERO);
			}
		};
		assertTrue(service.runConfiguration("TestNG test", "debug", true).contains("completed (debug mode)"));
	}
}

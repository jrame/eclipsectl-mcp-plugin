package eclipsectlmcp.mcp.services;

import eclipsectlmcp.mcp.ToolExecution;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchManager;
import org.eclipse.debug.core.model.IDebugTarget;
import org.eclipse.debug.core.model.IThread;
import org.eclipse.e4.core.di.annotations.Creatable;

/**
 * Service for controlling debug sessions.
 * Handles stepping, resuming, suspending, and terminating debug sessions.
 */
@Creatable
public class DebugSessionControlService extends DebugServiceBase {

	/**
	 * List all available run/launch configurations.
	 *
	 * @return Formatted list of run configurations
	 */
	public String listLaunchConfigurations() {
		try {
			return uiSync.syncCall(() -> {
				ILaunchManager launchManager = DebugPlugin.getDefault().getLaunchManager();
				List<ILaunchConfiguration> configs =
						TemporaryLaunchConfigurations.visible(launchManager.getLaunchConfigurations());

				if (configs.isEmpty()) {
					return "No launch configurations found.";
				}

				StringBuilder sb = new StringBuilder();
				sb.append(configs.size()).append(" launch configuration(s):\n\n");

				for (ILaunchConfiguration config : configs) {
					sb.append("- ").append(config.getName());
					sb.append(" (").append(config.getType().getName()).append(")");

					// Show supported modes
					List<String> modes = new ArrayList<>();
					if (config.supportsMode(ILaunchManager.RUN_MODE)) {
						modes.add("run");
					}
					if (config.supportsMode(ILaunchManager.DEBUG_MODE)) {
						modes.add("debug");
					}
					if (config.supportsMode("coverage")) {
						modes.add("coverage");
					}
					if (!modes.isEmpty()) {
						sb.append(" [").append(String.join(", ", modes)).append("]");
					}
					sb.append("\n");
				}

				return sb.toString();
			});
		} catch (Exception e) {
			logger.error("Error listing launch configurations", e);
			return ToolExecution.error("Error: " + e.getMessage());
		}
	}

	/**
	 * Step in the suspended thread: into the next call (F5), over the current line (F6) or out of the method (F7).
	 *
	 * @param kind "into", "over" or "return"
	 * @return Success or error message
	 */
	public String step(String kind) {
		String wanted = kind == null ? "" : kind.strip().toLowerCase(Locale.ROOT);
		if (!List.of("into", "over", "return").contains(wanted)) {
			return ToolExecution.error("Error: Unknown step kind '" + kind + "'. Use 'into', 'over' or 'return'.");
		}
		try {
			return uiSync.syncCall(() -> {
				IDebugTarget debugTarget = getActiveDebugTarget();
				if (debugTarget == null) {
					return ToolExecution.error("Error: No active debug session. Please launch a debug configuration first.");
				}
				IThread thread = getSuspendedThread(debugTarget);
				if (thread == null) {
					return ToolExecution.error("Error: Debug session is not suspended. Set a breakpoint or suspend execution first.");
				}
				boolean possible = switch (wanted) {
					case "into" -> thread.canStepInto();
					case "over" -> thread.canStepOver();
					default -> thread.canStepReturn();
				};
				if (!possible) {
					return ToolExecution.error("Error: Cannot step " + wanted + " at current location.");
				}
				switch (wanted) {
					case "into" -> thread.stepInto();
					case "over" -> thread.stepOver();
					default -> thread.stepReturn();
				}
				return switch (wanted) {
					case "into" -> "Stepping into method...";
					case "over" -> "Stepping over line...";
					default -> "Stepping out of method...";
				};
			});
		} catch (Exception e) {
			logger.error("Error stepping " + wanted, e);
			return ToolExecution.error("Error: " + e.getMessage());
		}
	}


	/**
	 * Resume execution (F8).
	 *
	 * @return Success or error message
	 */
	public String resume() {
		try {
			return uiSync.syncCall(() -> {
				IDebugTarget debugTarget = getActiveDebugTarget();
				if (debugTarget == null) {
					return ToolExecution.error("Error: No active debug session. Please launch a debug configuration first.");
				}

				if (!debugTarget.canResume()) {
					return ToolExecution.error("Error: Debug session cannot be resumed (may already be running).");
				}

				debugTarget.resume();
				return "Execution resumed.";
			});
		} catch (Exception e) {
			logger.error("Error resuming", e);
			return ToolExecution.error("Error: " + e.getMessage());
		}
	}

	/**
	 * Suspend the current debug session.
	 *
	 * @return Success or error message
	 */
	public String suspend() {
		try {
			return uiSync.syncCall(() -> {
				IDebugTarget debugTarget = getActiveDebugTarget();
				if (debugTarget == null) {
					return ToolExecution.error("Error: No active debug session. Please launch a debug configuration first.");
				}

				if (!debugTarget.canSuspend()) {
					return ToolExecution.error("Error: Debug session cannot be suspended (may already be suspended).");
				}

				debugTarget.suspend();
				return "Execution suspended.";
			});
		} catch (Exception e) {
			logger.error("Error suspending", e);
			return ToolExecution.error("Error: " + e.getMessage());
		}
	}

	/**
	 * Terminate the current debug session.
	 *
	 * @return Success or error message
	 */
	public String terminate() {
		try {
			return uiSync.syncCall(() -> {
				IDebugTarget debugTarget = getActiveDebugTarget();
				if (debugTarget == null) {
					return ToolExecution.error("Error: No active debug session to terminate.");
				}

				ILaunch activeLaunch = debugTarget.getLaunch();
				if (activeLaunch == null || !activeLaunch.canTerminate()) {
					return ToolExecution.error("Error: Debug session cannot be terminated.");
				}

				String sessionName = activeLaunch.getLaunchConfiguration() != null ?
						activeLaunch.getLaunchConfiguration().getName() : "Unknown";

				activeLaunch.terminate();
				return "Debug session '" + sessionName + "' terminated.";
			});
		} catch (Exception e) {
			logger.error("Error terminating", e);
			return ToolExecution.error("Error: " + e.getMessage());
		}
	}
}

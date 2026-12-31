package eclipsectlmcp.mcp.services;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.function.Function;

import org.eclipse.core.runtime.ILog;
import org.eclipse.debug.core.DebugException;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.model.IProcess;
import org.eclipse.debug.ui.DebugUITools;
import org.eclipse.e4.core.di.annotations.Creatable;
import org.eclipse.ui.console.TextConsole;

import eclipsectlmcp.mcp.ToolExecution;
import eclipsectlmcp.tools.UISynchronizeCallable;
import jakarta.inject.Inject;

@Creatable
public class LaunchExecutionService {

	@Inject
	private UISynchronizeCallable uiSync;
	@Inject
	private ILog logger;

	/**
	 * Lists recent executions, newest first.
	 *
	 * @param limit Maximum number of launches (default 20)
	 * @param activeOnly If true, lists only the launches that are still running
	 */
	public String listLaunches(Integer limit, boolean activeOnly) {
		try {
			return uiSync.syncCall(() -> {
				List<ILaunch> launches = launches().stream()
						.filter(launch -> !activeOnly || !launch.isTerminated())
						.limit(limit == null ? 20 : Math.max(1, limit)).toList();
				if (launches.isEmpty()) {
					return activeOnly ? "No active launches found." : "No launch executions found.";
				}
				StringBuilder result = new StringBuilder(activeOnly ? "Active launches (" : "Launch executions (").append(launches.size()).append("):\n");
				for (ILaunch launch : launches) {
					result.append("- ").append(LaunchHistory.id(launch)).append(" - ")
							.append(LaunchHistory.name(launch)).append(" [").append(launch.getLaunchMode())
							.append(", ").append(status(launch)).append("]\n");
					if (!launch.isTerminated()) {
						for (IProcess process : launch.getProcesses()) {
							result.append("    ").append(process.getLabel()).append(" [").append(processStatus(process)).append("]\n");
						}
					}
				}
				return result.toString();
			});
		} catch (RuntimeException e) {
			logger.error("Error listing launches", e);
			return ToolExecution.error("Error listing launches: " + e.getMessage());
		}
	}

	public String getLaunchStatus(String launchId) {
		return withLaunch(launchId, launch -> uiSync.syncCall(() -> {
			StringBuilder result = new StringBuilder(LaunchHistory.idLine(launch))
					.append("Configuration: ").append(LaunchHistory.name(launch)).append('\n')
					.append("Mode: ").append(launch.getLaunchMode()).append('\n')
					.append("Status: ").append(status(launch));
			String logPath = launch.getAttribute(LaunchHistory.LOG_PATH);
			if (logPath != null) {
				result.append("\nLog: ").append(logPath);
			}
			for (IProcess process : launch.getProcesses()) {
				result.append("\n- ").append(process.getLabel()).append(" [").append(processStatus(process)).append(']');
			}
			return result.toString();
		}) + LaunchTestSummary.describe(launch));
	}

	public String getLaunchConsoleOutput(String launchId, Integer maxLines) {
		int lines = maxLines == null || maxLines < 1 ? 100 : maxLines;
		return withLaunch(launchId, launch -> {
			String header = LaunchHistory.idLine(launch);
			String liveOutput = uiSync.syncCall(() -> processConsoleOutput(launch, lines));
			if (liveOutput != null) {
				return header + liveOutput;
			}
			String logPath = launch.getAttribute(LaunchHistory.LOG_PATH);
			if (logPath != null) {
				try {
					return header + "Log: " + logPath + "\n\n" + tailLog(Path.of(logPath), lines);
				} catch (IOException e) {
					return ToolExecution.error(header + "Unable to read launch log: " + e.getMessage());
				}
			}
			return header + "No process console or log is available for this launch.";
		});
	}

	private static String processConsoleOutput(ILaunch launch, int maxLines) {
		StringBuilder result = new StringBuilder();
		for (IProcess process : launch.getProcesses()) {
			if (DebugUITools.getConsole(process) instanceof TextConsole console) {
				String output = ConsoleService.getTextConsoleContent(console, maxLines);
				result.append("Console: ").append(console.getName()).append("\n\n")
						.append(output.isBlank() ? "No output in this console.\n" : output).append('\n');
			}
		}
		return result.isEmpty() ? null : result.toString();
	}

	static String tailLog(Path path, int maxLines) throws IOException {
		var lines = new ArrayDeque<String>();
		try (var reader = Files.newBufferedReader(path, Charset.defaultCharset())) {
			String line;
			while ((line = reader.readLine()) != null) {
				if (lines.size() == maxLines) {
					lines.removeFirst();
				}
				lines.addLast(line);
			}
		}
		return lines.isEmpty() ? "No output in this log." : String.join("\n", lines);
	}

	private String withLaunch(String launchId, Function<ILaunch, String> action) {
		if (launchId == null || launchId.isBlank()) {
			return ToolExecution.error("A launch ID is required. Use listLaunches to find one.");
		}
		try {
			for (ILaunch launch : launches()) {
				if (LaunchHistory.id(launch).equals(launchId.trim())) {
					return action.apply(launch);
				}
			}
			return ToolExecution.error("Launch '" + launchId + "' was not found. Use listLaunches to see available executions.");
		} catch (RuntimeException e) {
			logger.error("Error reading launch", e);
			return ToolExecution.error("Error reading launch: " + e.getMessage());
		}
	}

	private static List<ILaunch> launches() {
		return LaunchHistory.getInstance().launches(DebugPlugin.getDefault().getLaunchManager().getLaunches());
	}

	private static String status(ILaunch launch) {
		return launch.isTerminated() ? "TERMINATED" : "RUNNING";
	}

	private static String processStatus(IProcess process) {
		if (!process.isTerminated()) {
			return "running";
		}
		try {
			return "terminated, exit: " + process.getExitValue();
		} catch (DebugException e) {
			return "terminated, exit unavailable";
		}
	}
}

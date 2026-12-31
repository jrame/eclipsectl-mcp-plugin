package eclipsectlmcp.mcp.services;

import eclipsectlmcp.mcp.ToolExecution;
import eclipsectlmcp.tools.UISynchronizeCallable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.ILog;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchManager;
import org.eclipse.e4.core.di.annotations.Creatable;

import jakarta.inject.Inject;

/**
 * Service for running Eclipse launch configurations, in run or debug mode.
 * All launches are async by default with file logging.
 * Use waitForCompletion=true to wait for the process to finish.
 */
@Creatable
public class EclipseRunService {

    @Inject
    ILog logger;

    @Inject
    UISynchronizeCallable sync;

    @Inject
    LaunchLogService launchLogService;

    /**
     * Runs or debugs a launch configuration.
     *
     * @param configName Exact, case-insensitive or unique partial name of the configuration
     * @param mode "run" (default) or "debug"
     * @param waitForCompletion If true, waits for the process to terminate (max 120s)
     * @return Launch status with log path
     */
    public String runConfiguration(String configName, String mode, boolean waitForCompletion) {
        String launchMode = mode == null || mode.isBlank() ? ILaunchManager.RUN_MODE : mode.strip().toLowerCase(Locale.ROOT);
        if (!launchMode.equals(ILaunchManager.RUN_MODE) && !launchMode.equals(ILaunchManager.DEBUG_MODE)) {
            return ToolExecution.error("Error: Unknown mode '" + mode.strip() + "'. Use 'run' or 'debug'"
                    + " (coverage: runCoverage of the eclipse-coverage server).");
        }
        if (configName == null || configName.isBlank()) {
            return ToolExecution.error("Error: Configuration name cannot be empty. Use listLaunchConfigurations to see available configurations.");
        }
        String requested = configName.strip();
        try {
            ILaunchConfiguration config = findLaunchConfiguration(requested);
            if (config == null) {
                return ToolExecution.error("Error: Launch configuration '" + requested + "' not found.\n"
                        + "Use listLaunchConfigurations to see available configurations.");
            }
            String name = config.getName();
            if (!config.supportsMode(launchMode)) {
                return ToolExecution.error("Error: Launch configuration '" + name + "' does not support " + launchMode + " mode.");
            }

            // Launch on the UI thread, but wait outside of it: TestNG connects its result receiver
            // through UI work queued after the launch.
            ILaunch launch = sync.syncCall(() -> launchLogService.capture(name, launchMode, () -> launch(config, launchMode)));
            if (launch == null) {
                return ToolExecution.error("Error: Failed to launch configuration '" + name + "'.");
            }
            String title = "Launch '" + name + "' ";
            String details = " (" + launchMode + " mode)";
            String log = LaunchHistory.idLine(launch) + "Log: " + launchLogService.startLogging(launch, name, launchMode) + "\n";
            if (!waitForCompletion) {
                return title + "started" + details + ".\n" + log + "Status: RUNNING\n"
                        + (launchMode.equals(ILaunchManager.DEBUG_MODE) ? "Use getDebugStatus to check session status."
                                : "Use getLaunchStatus to check completion.")
                        + LaunchTestSummary.describe(launch);
            }
            LaunchLogService.TerminationResult result = launchLogService.waitForTermination(launch, 120_000);
            if (result == null) {
                // The caller asked for the outcome and did not get it: report the wait as failed.
                return ToolExecution.error("Error: " + title + "timed out after 120s" + details + ".\n" + log
                        + "Status: STILL RUNNING" + LaunchTestSummary.describe(launch));
            }
            return title + "completed" + details + ".\n" + log + "Exit code: " + result.getExitCodeText() + "\n"
                    + "Duration: " + result.getDurationFormatted() + LaunchTestSummary.describe(launch);
        } catch (IllegalArgumentException e) {
            return ToolExecution.error(e.getMessage());
        } catch (Exception e) {
            logger.error("Error executing launch configuration: " + requested, e);
            return ToolExecution.error("Error executing launch configuration '" + requested + "': " + e.getMessage());
        }
    }

    /** Overridden by tests. */
    ILaunch launch(ILaunchConfiguration config, String mode) throws CoreException {
        return config.launch(mode, new NullProgressMonitor());
    }

    /**
     * Finds a launch configuration by exact name, then case-insensitive or partial name.
     * Ambiguous fallback matches are rejected before launching anything.
     */
    ILaunchConfiguration findLaunchConfiguration(String configurationName) throws CoreException {
        ILaunchManager launchManager = DebugPlugin.getDefault().getLaunchManager();
        // Temporary test configurations are not offered: they would also make partial names ambiguous.
        return findLaunchConfiguration(configurationName, TemporaryLaunchConfigurations.visible(
                launchManager.getLaunchConfigurations()).toArray(ILaunchConfiguration[]::new));
    }

    static ILaunchConfiguration findLaunchConfiguration(String configurationName,
            ILaunchConfiguration[] configurations) {

        // First try exact match
        for (ILaunchConfiguration config : configurations) {
            if (config.getName().equals(configurationName)) {
                return config;
            }
        }

        // Then try case-insensitive match
        List<ILaunchConfiguration> matches = new ArrayList<>();
        for (ILaunchConfiguration config : configurations) {
            if (config.getName().equalsIgnoreCase(configurationName)) {
                matches.add(config);
            }
        }

        // Finally try partial match (contains)
        if (matches.isEmpty()) {
            String partialName = configurationName.toLowerCase(Locale.ROOT);
            for (ILaunchConfiguration config : configurations) {
                if (config.getName().toLowerCase(Locale.ROOT).contains(partialName)) {
                    matches.add(config);
                }
            }
        }

        if (matches.size() > 1) {
            StringBuilder message = new StringBuilder("Error: Multiple launch configurations match '")
                    .append(configurationName).append("' (").append(matches.size()).append("):\n\n");
            matches.stream().map(ILaunchConfiguration::getName).sorted()
                    .forEach(name -> message.append("  ").append(name).append("\n"));
            message.append("\nUse an exact configuration name to run it.");
            throw new IllegalArgumentException(message.toString());
        }

        return matches.isEmpty() ? null : matches.get(0);
    }
}

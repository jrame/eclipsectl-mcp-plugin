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
 * Service for managing Eclipse launch configurations and executions.
 * All launches are async by default with file logging.
 * Use waitForCompletion=true to wait for the process to finish.
 */
@Creatable
public class EclipseRunService {

    @Inject
    private ILog logger;

    @Inject
    private UISynchronizeCallable sync;

    @Inject
    private LaunchLogService launchLogService;

    /**
     * Runs a launch configuration or lists all available configurations.
     *
     * @param configuration Name of the configuration to run. If empty or null,
     *                     returns all configuration names.
     * @param waitForCompletion If true, waits for the process to terminate (max 120s)
     * @return Launch status with log path, or list of configuration names
     */
    public String run(String configuration, boolean waitForCompletion) {
        if (configuration == null || configuration.trim().isEmpty()) {
            return listAllConfigurations();
        }
        return executeLaunchConfiguration(configuration.trim(), waitForCompletion);
    }

    /**
     * Lists all available launch configurations in the workspace.
     */
    private String listAllConfigurations() {
        try {
            ILaunchManager launchManager = DebugPlugin.getDefault().getLaunchManager();
            List<ILaunchConfiguration> configurations =
                    TemporaryLaunchConfigurations.visible(launchManager.getLaunchConfigurations());

            if (configurations.isEmpty()) {
                return "No launch configurations found in the workspace.";
            }

            List<String> javaConfigurations = new ArrayList<>();
            List<String> testConfigurations = new ArrayList<>();
            List<String> otherConfigurations = new ArrayList<>();

            for (ILaunchConfiguration config : configurations) {
                String name = config.getName();
                String typeName = config.getType().getName();

                if (typeName.contains("Java Application")) {
                    javaConfigurations.add("  " + name);
                } else if (typeName.contains("JUnit")) {
                    testConfigurations.add("  " + name);
                } else {
                    otherConfigurations.add("  " + name + " (" + typeName + ")");
                }
            }

            StringBuilder result = new StringBuilder();
            result.append("Available Launch Configurations:\n");

            if (!javaConfigurations.isEmpty()) {
                result.append("Java Applications:\n");
                javaConfigurations.forEach(config -> result.append(config).append("\n"));
                result.append("\n");
            }

            if (!testConfigurations.isEmpty()) {
                result.append("JUnit Tests:\n");
                testConfigurations.forEach(config -> result.append(config).append("\n"));
                result.append("\n");
            }

            if (!otherConfigurations.isEmpty()) {
                result.append("Other Configurations:\n");
                otherConfigurations.forEach(config -> result.append(config).append("\n"));
            }

            return result.toString().trim();

        } catch (CoreException e) {
            logger.error("Error listing launch configurations", e);
            return ToolExecution.error("Error listing launch configurations: " + e.getMessage());
        }
    }

    /**
     * Executes a specific launch configuration by name.
     */
    private String executeLaunchConfiguration(String configurationName, boolean waitForCompletion) {
        try {
            ILaunchConfiguration config = findLaunchConfiguration(configurationName);
            if (config == null) {
                return ToolExecution.error("Error: Launch configuration '" + configurationName + "' not found.\n" +
                       "Use run without a configuration to see available configurations.");
            }

            // Launch in run mode on the UI thread
            ILaunch[] launchHolder = new ILaunch[1];
            Exception[] launchFailure = new Exception[1];
            sync.syncExec(() -> {
                try {
                    launchHolder[0] = launchLogService.capture(configurationName, "run",
                            () -> config.launch(ILaunchManager.RUN_MODE, new NullProgressMonitor()));
                } catch (Exception e) {
                    logger.error("Error launching configuration: " + configurationName, e);
                    launchFailure[0] = e;
                }
            });

            ILaunch launch = launchHolder[0];
            if (launch == null) {
                return ToolExecution.error("Error: Failed to launch configuration '" + configurationName + "'"
                        + (launchFailure[0] != null ? ": " + launchFailure[0].getMessage() : "."));
            }

            // Start file logging
            String launchIdLine = LaunchHistory.idLine(launch);
            String logPath = launchLogService.startLogging(launch, configurationName, "run");

            if (waitForCompletion) {
                LaunchLogService.TerminationResult result = launchLogService.waitForTermination(launch, 120_000);
                if (result != null) {
                    return "Launch '" + configurationName + "' completed (run mode).\n" +
                           launchIdLine + "Log: " + logPath + "\n" +
                           "Exit code: " + result.getExitCodeText() + "\n" +
                           "Duration: " + result.getDurationFormatted() + LaunchTestSummary.describe(launch);
                } else {
                    // The caller asked for the outcome and did not get it: report the wait as failed.
                    return ToolExecution.error("Error: Launch '" + configurationName + "' timed out after 120s (run mode).\n" +
                           launchIdLine + "Log: " + logPath + "\n" +
                           "Status: STILL RUNNING" + LaunchTestSummary.describe(launch));
                }
            } else {
                return "Launch '" + configurationName + "' started (run mode).\n" +
                       launchIdLine + "Log: " + logPath + "\n" +
                       "Status: RUNNING\n" +
                       "Use getLaunchStatus to check completion." + LaunchTestSummary.describe(launch);
            }

        } catch (IllegalArgumentException e) {
            return ToolExecution.error(e.getMessage());
        } catch (Exception e) {
            logger.error("Error executing launch configuration: " + configurationName, e);
            return ToolExecution.error("Error executing launch configuration '" + configurationName + "': " + e.getMessage());
        }
    }

    /**
     * Finds a launch configuration by exact name, then case-insensitive or partial name.
     * Ambiguous fallback matches are rejected before launching anything.
     */
    private ILaunchConfiguration findLaunchConfiguration(String configurationName) throws CoreException {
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

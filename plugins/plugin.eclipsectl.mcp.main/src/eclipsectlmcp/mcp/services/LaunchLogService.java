package eclipsectlmcp.mcp.services;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.ILog;
import org.eclipse.debug.core.DebugException;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.model.IProcess;
import org.eclipse.e4.core.di.annotations.Creatable;

import jakarta.inject.Inject;

/**
 * Logs launch output (stdout/stderr) to files in a .logs/eclipsectl/ directory at the workspace root and
 * waits for launches to end. The logs themselves live in the shared {@link LaunchLogRegistry}, which is
 * driven by Eclipse launch events and closed when the plug-in stops.
 */
@Creatable
public class LaunchLogService {

	private static final long POLL_INTERVAL_MS = 200;

	@Inject
	private ILog logger;

	/**
	 * Runs {@code launcher}, which launches a configuration on the current thread, so that the launch it
	 * adds is logged from its first output. Call {@link #startLogging} with the returned launch afterwards.
	 */
	public <T> T capture(String configName, String mode, Callable<T> launcher) throws Exception {
		return LaunchLogRegistry.getInstance().capture(configName, mode, getLogDirectory(), launcher);
	}

	/**
	 * Start logging output from a launch to a file, or return the log file of a launch already captured.
	 *
	 * @param launch     The ILaunch to monitor
	 * @param configName Name of the launch configuration
	 * @param mode       Launch mode (run, debug, coverage)
	 * @return Absolute path to the log file, or {@code null} if it could not be created
	 */
	public String startLogging(ILaunch launch, String configName, String mode) {
		Path directory = getLogDirectory();
		try {
			return LaunchLogRegistry.getInstance().start(launch, configName, mode, directory).toString();
		} catch (IOException | RuntimeException e) {
			if (logger != null) {
				logger.error("Failed to create launch log file in " + directory, e);
			}
			return null;
		}
	}

	/**
	 * Creates an empty, uniquely named log file {@code <timestamp>[-N]_<config>.log}
	 * (see {@link LogFileTimestamps}, e.g. {@code 2026-12-10T19h38m01Z_MyApp.log}).
	 * The timestamp comes first so files sort chronologically; a {@code -1}, {@code -2}... suffix
	 * is added when several launches start in the same second.
	 */
	static Path createLogFile(Path directory, String configName, Instant time) throws IOException {
		Files.createDirectories(directory);
		String safeConfigName = configName.replaceAll("[^a-zA-Z0-9._-]", "_");
		if (safeConfigName.isEmpty()) {
			safeConfigName = "launch";
		}
		if (safeConfigName.length() > 128) {
			safeConfigName = safeConfigName.substring(0, 128);
		}
		String timestamp = LogFileTimestamps.format(time);
		for (int attempt = 0; ; attempt++) {
			String suffix = attempt == 0 ? "" : "-" + attempt;
			Path file = directory.resolve(timestamp + suffix + "_" + safeConfigName + ".log").toAbsolutePath();
			try {
				return Files.createFile(file);
			} catch (FileAlreadyExistsException e) {
				// Another launch started in the same second: try the next suffix.
			}
		}
	}

	/**
	 * Wait for a launch to end, up to the given timeout. A launch ends when all its processes and debug
	 * targets terminated, when it is removed, or when it started no process within
	 * {@link LaunchLogRegistry#NO_PROCESS_GRACE_MILLIS}.
	 *
	 * @param launch    The launch to wait for
	 * @param timeoutMs Maximum wait time in milliseconds
	 * @return A TerminationResult with exit code and duration, or null if timed out or interrupted
	 */
	public TerminationResult waitForTermination(ILaunch launch, long timeoutMs) {
		CompletableFuture<TerminationResult> result = LaunchLogRegistry.getInstance().result(launch);
		try {
			if (result != null) {
				return result.get(Math.max(0, timeoutMs), TimeUnit.MILLISECONDS);
			}
			return pollTermination(launch, timeoutMs);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return null;
		} catch (TimeoutException | CancellationException | ExecutionException e) {
			return null;
		}
	}

	/** For a launch that is not logged, for instance because its log file could not be created. */
	private static TerminationResult pollTermination(ILaunch launch, long timeoutMs) throws InterruptedException {
		Instant start = Instant.now();
		long begin = System.nanoTime();
		long timeout = TimeUnit.MILLISECONDS.toNanos(Math.max(0, timeoutMs));
		long grace = TimeUnit.MILLISECONDS.toNanos(LaunchLogRegistry.getInstance().noProcessGraceMillis());
		while (true) {
			long elapsed = System.nanoTime() - begin;
			if (launch.isTerminated() || (!launch.hasChildren() && elapsed >= grace)) {
				return TerminationResult.of(launch, start, Instant.now());
			}
			if (elapsed >= timeout) {
				return null;
			}
			Thread.sleep(Math.min(POLL_INTERVAL_MS, Math.max(1, TimeUnit.NANOSECONDS.toMillis(timeout - elapsed))));
		}
	}

	private Path getLogDirectory() {
		return ResourcesPlugin.getWorkspace().getRoot().getLocation().toFile().toPath().resolve(".logs/eclipsectl");
	}

	static String formatDuration(Duration duration) {
		long totalSeconds = duration.getSeconds();
		long millis = duration.toMillis() % 1000;

		if (totalSeconds < 60) {
			return String.format("%d.%ds", totalSeconds, millis / 100);
		} else if (totalSeconds < 3600) {
			return String.format("%dm %ds", totalSeconds / 60, totalSeconds % 60);
		} else {
			return String.format("%dh %dm %ds", totalSeconds / 3600,
					(totalSeconds % 3600) / 60, totalSeconds % 60);
		}
	}

	/**
	 * Result of waiting for a launch to end.
	 */
	public static class TerminationResult {
		private final int exitCode;
		private final String exitCodeText;
		private final Duration duration;

		public TerminationResult(int exitCode, Duration duration) {
			this(exitCode, String.valueOf(exitCode), duration);
		}

		private TerminationResult(int exitCode, String exitCodeText, Duration duration) {
			this.exitCode = exitCode;
			this.exitCodeText = exitCodeText;
			this.duration = duration;
		}

		/**
		 * The result of an ended launch. The duration runs from the launch timestamp Eclipse records to its
		 * termination timestamp, so it does not depend on when the end was observed; the fallbacks are used
		 * when Eclipse recorded no timestamp (launch not started by a configuration, or without process).
		 */
		static TerminationResult of(ILaunch launch, Instant fallbackStart, Instant fallbackEnd) {
			Instant start = timestamp(launch, DebugPlugin.ATTR_LAUNCH_TIMESTAMP, fallbackStart);
			Instant end = timestamp(launch, DebugPlugin.ATTR_TERMINATE_TIMESTAMP, fallbackEnd);
			Duration duration = end.isBefore(start) ? Duration.ZERO : Duration.between(start, end);
			IProcess[] processes = launch.getProcesses();
			if (processes.length == 0) {
				return new TerminationResult(-1, "unavailable (no process)", duration);
			}
			List<String> codes = new ArrayList<>();
			int first = -1;
			for (int i = 0; i < processes.length; i++) {
				Integer code = exitValue(processes[i]);
				if (i == 0 && code != null) {
					first = code;
				}
				codes.add(code == null ? "unavailable" : code.toString());
			}
			String text = processes.length == 1 ? codes.get(0)
					: codes.get(0) + " (" + processes.length + " processes: " + String.join(", ", codes) + ")";
			return new TerminationResult(first, text, duration);
		}

		private static Integer exitValue(IProcess process) {
			if (!process.isTerminated()) {
				return null;
			}
			try {
				return process.getExitValue();
			} catch (DebugException | RuntimeException e) {
				return null;
			}
		}

		private static Instant timestamp(ILaunch launch, String attribute, Instant fallback) {
			String value = launch.getAttribute(attribute);
			if (value != null) {
				try {
					return Instant.ofEpochMilli(Long.parseLong(value));
				} catch (NumberFormatException e) {
					// Use the fallback.
				}
			}
			return fallback;
		}

		/** Exit code of the first process, or -1 when it is unavailable. */
		public int getExitCode() {
			return exitCode;
		}

		/** Exit code for display: unavailable, or one code per process for a multi-process launch. */
		public String getExitCodeText() {
			return exitCodeText;
		}

		public Duration getDuration() {
			return duration;
		}

		public String getDurationFormatted() {
			return LaunchLogService.formatDuration(duration);
		}
	}
}

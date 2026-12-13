package eclipsectlmcp.mcp.services;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.debug.core.DebugException;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchManager;
import org.eclipse.debug.core.ILaunchesListener;
import org.eclipse.debug.core.model.IProcess;

/** Tracks recent executions even when Eclipse clears terminated launches from the Debug view. */
public final class LaunchHistory implements ILaunchesListener {

	static final int RECENT_LIMIT = 50;
	static final String LOG_PATH = "eclipsectlmcp.launchLogPath";
	/** Name and type of the configuration, kept when a temporary configuration is deleted after its run. */
	static final String CONFIGURATION_NAME = "eclipsectlmcp.configurationName";
	static final String CONFIGURATION_TYPE = "eclipsectlmcp.configurationType";
	private static final String ID = "eclipsectlmcp.launchId";
	private static final LaunchHistory HISTORY = new LaunchHistory();

	private final Deque<ILaunch> recent = new ArrayDeque<>();

	public static LaunchHistory getInstance() {
		return HISTORY;
	}

	public synchronized void start(ILaunchManager manager) {
		manager.addLaunchListener(this);
		launchesAdded(manager.getLaunches());
	}

	public synchronized void stop(ILaunchManager manager) {
		manager.removeLaunchListener(this);
		recent.clear();
	}

	static synchronized String id(ILaunch launch) {
		String id = launch.getAttribute(ID);
		if (id == null) {
			id = UUID.randomUUID().toString();
			launch.setAttribute(ID, id);
		}
		return id;
	}

	static String idLine(ILaunch launch) {
		return "Launch ID: " + id(launch) + "\n";
	}

	/** One "Exit code: n" line per process of a terminated launch. */
	static String exitCodes(ILaunch launch) {
		StringBuilder sb = new StringBuilder();
		for (IProcess process : launch.getProcesses()) {
			try {
				sb.append("Exit code: ").append(process.getExitValue()).append('\n');
			} catch (DebugException e) {
				sb.append("Exit code: unavailable\n");
			}
		}
		return sb.toString();
	}

	static String name(ILaunch launch) {
		var configuration = launch.getLaunchConfiguration();
		if (configuration != null) {
			return configuration.getName();
		}
		String remembered = launch.getAttribute(CONFIGURATION_NAME);
		return remembered == null ? "Unnamed launch" : remembered;
	}

	/** The configuration type identifier, or {@code null} when it is unknown. */
	static String typeId(ILaunch launch) {
		var configuration = launch.getLaunchConfiguration();
		if (configuration != null) {
			try {
				return configuration.getType().getIdentifier();
			} catch (CoreException e) {
				// Fall back to the remembered type.
			}
		}
		return launch.getAttribute(CONFIGURATION_TYPE);
	}

	/** Records the configuration name and type on the launch, so they outlive the configuration. */
	static void remember(ILaunch launch) {
		var configuration = launch.getLaunchConfiguration();
		if (configuration == null) {
			return;
		}
		if (launch.getAttribute(CONFIGURATION_NAME) == null) {
			launch.setAttribute(CONFIGURATION_NAME, configuration.getName());
		}
		if (launch.getAttribute(CONFIGURATION_TYPE) == null) {
			try {
				launch.setAttribute(CONFIGURATION_TYPE, configuration.getType().getIdentifier());
			} catch (CoreException e) {
				// The type stays unknown.
			}
		}
	}

	@Override
	public synchronized void launchesAdded(ILaunch[] launches) {
		for (ILaunch launch : launches) {
			remember(launch);
			recent.removeIf(previous -> previous == launch);
			recent.addFirst(launch);
			if (recent.size() > RECENT_LIMIT) {
				recent.removeLast();
			}
		}
	}

	@Override public void launchesChanged(ILaunch[] launches) { }
	@Override public void launchesRemoved(ILaunch[] launches) { }

	synchronized List<ILaunch> launches(ILaunch[] visible) {
		var byId = new LinkedHashMap<String, ILaunch>();
		for (ILaunch launch : recent) {
			byId.put(id(launch), launch);
		}
		for (int i = visible.length - 1; i >= 0; i--) {
			ILaunch launch = visible[i];
			byId.putIfAbsent(id(launch), launch);
		}
		return List.copyOf(byId.values());
	}
}

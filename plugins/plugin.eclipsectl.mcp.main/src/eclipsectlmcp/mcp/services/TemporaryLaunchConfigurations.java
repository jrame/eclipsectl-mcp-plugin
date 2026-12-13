package eclipsectlmcp.mcp.services;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.ILog;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchConfigurationWorkingCopy;
import org.eclipse.debug.core.ILaunchManager;
import org.eclipse.debug.core.ILaunchesListener2;
import org.eclipse.debug.ui.IDebugUIConstants;

/**
 * Launch configurations the test tools create for one run. The JUnit and TestNG delegates read a saved
 * configuration, so it is saved, marked, hidden from the launch dialog and history, and deleted as soon as
 * no running launch uses it. Only configurations carrying both the generated name and the marker are ever
 * deleted: a configuration created or renamed by the user is never touched.
 */
public final class TemporaryLaunchConfigurations implements ILaunchesListener2 {

    /** Name prefix of the configurations created by the test tools. */
    static final String NAME_PREFIX = "UnitTestService-";
    /** Boolean attribute marking a configuration created by the test tools. */
    static final String MARKER = "eclipsectlmcp.temporaryConfiguration";

    private static final Pattern GENERATED_NAME = Pattern.compile(Pattern.quote(NAME_PREFIX)
            + "\\p{XDigit}{8}-\\p{XDigit}{4}-\\p{XDigit}{4}-\\p{XDigit}{4}-\\p{XDigit}{12}");
    private static final TemporaryLaunchConfigurations INSTANCE = new TemporaryLaunchConfigurations();

    /** Released configurations still used by a running launch. */
    private final Set<ILaunchConfiguration> pending = new HashSet<>();
    /** Names created by this session: the startup purge must not delete a configuration about to launch. */
    private final Set<String> createdThisSession = ConcurrentHashMap.newKeySet();
    private final Job cleanup = Job.create("Delete temporary test launch configurations", monitor -> {
        deleteUnused();
        return Status.OK_STATUS;
    });
    private ILaunchManager listeningTo;

    private TemporaryLaunchConfigurations() {
        cleanup.setSystem(true);
    }

    public static TemporaryLaunchConfigurations getInstance() {
        return INSTANCE;
    }

    static String newName() {
        return NAME_PREFIX + UUID.randomUUID();
    }

    /** Marks a working copy named by {@link #newName()} as temporary, before it is saved. */
    static void mark(ILaunchConfigurationWorkingCopy copy) {
        copy.setAttribute(MARKER, true);
        copy.setAttribute(IDebugUIConstants.ATTR_PRIVATE, true);
        INSTANCE.createdThisSession.add(copy.getName());
    }

    static boolean isTemporary(ILaunchConfiguration configuration) {
        if (configuration == null || configuration.isWorkingCopy()
                || !GENERATED_NAME.matcher(configuration.getName()).matches()) {
            return false;
        }
        try {
            return configuration.getAttribute(MARKER, false);
        } catch (CoreException e) {
            return false;
        }
    }

    /** The configurations a user can choose: temporary ones are left out. */
    static List<ILaunchConfiguration> visible(ILaunchConfiguration[] configurations) {
        List<ILaunchConfiguration> visible = new ArrayList<>(configurations.length);
        for (ILaunchConfiguration configuration : configurations) {
            if (!isTemporary(configuration)) {
                visible.add(configuration);
            }
        }
        return visible;
    }

    /**
     * Deletes a temporary configuration now if no running launch uses it, otherwise as soon as they have all
     * terminated (or been removed). Has no effect on any other configuration.
     */
    void release(ILaunchConfiguration configuration) {
        if (!isTemporary(configuration)) {
            return;
        }
        synchronized (this) {
            pending.add(configuration);
            listen();
        }
        deleteUnused();
    }

    /** Called on plug-in start: deletes the temporary configurations an earlier session left behind. */
    public void start() {
        Job purge = Job.create("Delete leftover temporary test launch configurations", monitor -> {
            purge(true);
            return Status.OK_STATUS;
        });
        purge.setSystem(true);
        purge.schedule();
    }

    /**
     * Called on plug-in stop: stops listening and deletes every temporary configuration no running launch
     * uses. Those still running are deleted by the next session.
     */
    public void stop() {
        synchronized (this) {
            pending.clear();
            if (listeningTo != null) {
                listeningTo.removeLaunchListener(this);
                listeningTo = null;
            }
        }
        cleanup.cancel();
        purge(false);
    }

    /** Waits for the cleanup scheduled by launch events; for tests. */
    void awaitCleanup() throws InterruptedException {
        cleanup.join();
    }

    synchronized boolean isPending(ILaunchConfiguration configuration) {
        return pending.contains(configuration);
    }

    private void purge(boolean keepThisSession) {
        try {
            for (ILaunchConfiguration configuration : manager().getLaunchConfigurations()) {
                if (isTemporary(configuration) && !(keepThisSession
                        && createdThisSession.contains(configuration.getName())) && !inUse(configuration)) {
                    delete(configuration);
                }
            }
        } catch (CoreException | RuntimeException e) {
            log().warn("Unable to delete temporary test launch configurations: " + e.getMessage(), e);
        }
    }

    private void deleteUnused() {
        List<ILaunchConfiguration> unused = new ArrayList<>();
        synchronized (this) {
            for (Iterator<ILaunchConfiguration> it = pending.iterator(); it.hasNext();) {
                ILaunchConfiguration configuration = it.next();
                if (!inUse(configuration)) {
                    it.remove();
                    unused.add(configuration);
                }
            }
            if (pending.isEmpty() && listeningTo != null) {
                listeningTo.removeLaunchListener(this);
                listeningTo = null;
            }
        }
        unused.forEach(this::delete);
    }

    private static boolean inUse(ILaunchConfiguration configuration) {
        for (ILaunch launch : manager().getLaunches()) {
            // A launch without process or debug target has nothing left to run once launch() returned.
            if (configuration.equals(launch.getLaunchConfiguration()) && launch.hasChildren()
                    && !launch.isTerminated()) {
                return true;
            }
        }
        return false;
    }

    private void delete(ILaunchConfiguration configuration) {
        // Deleting the configuration clears it from its launches: keep their name and type for the history.
        for (ILaunch launch : LaunchHistory.getInstance().launches(manager().getLaunches())) {
            if (configuration.equals(launch.getLaunchConfiguration())) {
                LaunchHistory.remember(launch);
            }
        }
        try {
            if (configuration.exists()) {
                configuration.delete();
            }
            createdThisSession.remove(configuration.getName());
        } catch (CoreException e) {
            log().warn("Unable to delete temporary launch configuration " + configuration.getName(), e);
        }
    }

    private void listen() {
        if (listeningTo == null) {
            listeningTo = manager();
            listeningTo.addLaunchListener(this);
        }
    }

    private static ILaunchManager manager() {
        return DebugPlugin.getDefault().getLaunchManager();
    }

    private static ILog log() {
        return ILog.of(TemporaryLaunchConfigurations.class);
    }

    @Override
    public void launchesTerminated(ILaunch[] launches) {
        cleanup.schedule();
    }

    @Override
    public void launchesRemoved(ILaunch[] launches) {
        cleanup.schedule();
    }

    @Override
    public void launchesAdded(ILaunch[] launches) {
    }

    @Override
    public void launchesChanged(ILaunch[] launches) {
    }
}

package eclipsectlmcp.mcp.services;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchConfigurationWorkingCopy;
import org.eclipse.debug.core.ILaunchManager;
import org.eclipse.debug.core.Launch;
import org.eclipse.debug.ui.IDebugUIConstants;
import org.eclipse.jdt.launching.IJavaLaunchConfigurationConstants;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Temporary test configurations are deleted once unused; any other configuration is left alone. */
@Timeout(60)
public class TemporaryLaunchConfigurationsTest {

    private final ILaunchManager manager = DebugPlugin.getDefault().getLaunchManager();
    private final TemporaryLaunchConfigurations temporary = TemporaryLaunchConfigurations.getInstance();
    private final List<ILaunchConfiguration> configurations = new ArrayList<>();
    private final List<Launch> launches = new ArrayList<>();

    @AfterEach void cleanup() throws Exception {
        for (Launch launch : launches) {
            if (manager.isRegistered(launch)) {
                manager.removeLaunch(launch);
            }
        }
        for (ILaunchConfiguration configuration : configurations) {
            if (configuration.exists()) {
                configuration.delete();
            }
        }
    }

    @Test void anUnusedTemporaryConfigurationIsDeletedAtOnceAndHiddenMeanwhile() throws Exception {
        ILaunchConfiguration configuration = create(TemporaryLaunchConfigurations.newName(), true);
        assertTrue(configuration.getAttribute(IDebugUIConstants.ATTR_PRIVATE, false), "Hidden from the dialogs");
        assertFalse(TemporaryLaunchConfigurations.visible(manager.getLaunchConfigurations()).contains(configuration));

        temporary.release(configuration);

        assertFalse(configuration.exists());
    }

    @Test void userConfigurationsAreNeverDeleted() throws Exception {
        ILaunchConfiguration lookalike = create(TemporaryLaunchConfigurations.newName(), false);
        ILaunchConfiguration renamed = create(TemporaryLaunchConfigurations.NAME_PREFIX + "my-tests", true);

        temporary.release(lookalike);
        temporary.release(renamed);

        assertTrue(lookalike.exists(), "Generated name without the marker");
        assertTrue(renamed.exists(), "Marker without the generated name");
        List<ILaunchConfiguration> visible = TemporaryLaunchConfigurations.visible(manager.getLaunchConfigurations());
        assertTrue(visible.contains(lookalike) && visible.contains(renamed));
    }

    @Test void aConfigurationInUseIsDeletedWhenItsLaunchTerminatesAndTheHistoryKeepsItsName() throws Exception {
        String name = TemporaryLaunchConfigurations.newName();
        ILaunchConfiguration configuration = create(name, true);
        Launch launch = new Launch(configuration, ILaunchManager.RUN_MODE, null);
        launches.add(launch);
        manager.addLaunch(launch);
        FakeProcess process = FakeProcess.addTo(launch);

        temporary.release(configuration);

        assertTrue(configuration.exists(), "The launch is still running");
        assertTrue(temporary.isPending(configuration));
        process.exit(0);
        for (int i = 0; i < 100 && configuration.exists(); i++) {
            Thread.sleep(50);
            temporary.awaitCleanup();
        }
        assertFalse(configuration.exists());
        assertFalse(temporary.isPending(configuration));
        assertNull(launch.getLaunchConfiguration(), "Eclipse clears the deleted configuration from the launch");
        assertEquals(name, LaunchHistory.name(launch));
        assertEquals(IJavaLaunchConfigurationConstants.ID_JAVA_APPLICATION, LaunchHistory.typeId(launch));
    }

    @Test void aLaunchWithoutProcessDoesNotKeepItsConfiguration() throws Exception {
        ILaunchConfiguration configuration = create(TemporaryLaunchConfigurations.newName(), true);
        Launch launch = new Launch(configuration, ILaunchManager.RUN_MODE, null);
        launches.add(launch);
        manager.addLaunch(launch);

        temporary.release(configuration);

        assertFalse(configuration.exists());
    }

    private ILaunchConfiguration create(String name, boolean marked) throws Exception {
        ILaunchConfigurationWorkingCopy copy = manager
                .getLaunchConfigurationType(IJavaLaunchConfigurationConstants.ID_JAVA_APPLICATION)
                .newInstance(null, name);
        if (marked) {
            TemporaryLaunchConfigurations.mark(copy);
        }
        ILaunchConfiguration configuration = copy.doSave();
        configurations.add(configuration);
        return configuration;
    }
}

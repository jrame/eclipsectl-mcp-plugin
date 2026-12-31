package eclipsectlmcp.mcp.services;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.junit.jupiter.api.Test;

import eclipsectlmcp.mcp.ToolExecution;

public class RunConfigurationResolutionTest {
    @Test
    public void exactNameWinsOverFallbackMatches() {
        var exact = configuration("App");
        assertSame(exact, resolve("App", configuration("APP"), configuration("App tests"), exact));
    }

    @Test
    public void uniqueCaseInsensitiveNameWinsOverPartialMatches() {
        var match = configuration("App");
        assertSame(match, resolve("app", configuration("App tests"), match));
    }

    @Test
    public void uniquePartialNameIsAcceptedIgnoringCase() {
        var match = configuration("MyApp tests");
        assertSame(match, resolve("APP", configuration("Other"), match));
    }

    @Test
    public void missingNameReturnsNoConfiguration() {
        assertNull(resolve("Missing", configuration("App")));
        assertNull(resolve("Missing"));
    }

    @Test
    public void ambiguousPartialNameListsAllMatchesOnly() {
        var error = assertThrows(IllegalArgumentException.class,
                () -> resolve("app", configuration("App tests"), configuration("Other"), configuration("App main")));
        assertEquals("Error: Multiple launch configurations match 'app' (2):\n\n"
                + "  App main\n  App tests\n\nUse an exact configuration name to run it.", error.getMessage());
    }

    @Test
    public void ambiguousCaseInsensitiveNameIsRejected() {
        var error = assertThrows(IllegalArgumentException.class,
                () -> resolve("app", configuration("APP"), configuration("App")));
        assertTrue(error.getMessage().contains("  APP\n  App\n"));
    }

    @Test
    public void runReportsAmbiguityAsMcpErrorBeforeLaunching() throws Exception {
        var manager = DebugPlugin.getDefault().getLaunchManager();
        var type = manager.getLaunchConfigurationType("org.eclipse.jdt.launching.localJavaApplication");
        String prefix = "RunResolution-" + UUID.randomUUID();
        List<ILaunchConfiguration> saved = new ArrayList<>();
        try {
            saved.add(type.newInstance(null, prefix + " main").doSave());
            saved.add(type.newInstance(null, prefix + " tests").doSave());
            for (boolean wait : new boolean[] { false, true }) {
                // No UI or logging services: ambiguity must be handled before either is used.
                var result = ToolExecution.capture(() -> new EclipseRunService().runConfiguration(" " + prefix + " ", null, wait));
                assertTrue(result.isError());
                String message = (String) result.value();
                assertTrue(message.contains("Multiple launch configurations match"), message);
                for (var config : saved) {
                    assertTrue(message.contains("  " + config.getName() + "\n"), message);
                }
            }
        } finally {
            for (var config : saved) {
                config.delete();
            }
        }
    }

    private ILaunchConfiguration resolve(String name, ILaunchConfiguration... configurations) {
        return EclipseRunService.findLaunchConfiguration(name, configurations);
    }

    private ILaunchConfiguration configuration(String name) {
        return (ILaunchConfiguration) Proxy.newProxyInstance(ILaunchConfiguration.class.getClassLoader(),
                new Class<?>[] { ILaunchConfiguration.class }, (proxy, method, args) -> {
                    if (method.getName().equals("getName")) {
                        return name;
                    }
                    throw new AssertionError("Unexpected call: " + method.getName());
                });
    }
}

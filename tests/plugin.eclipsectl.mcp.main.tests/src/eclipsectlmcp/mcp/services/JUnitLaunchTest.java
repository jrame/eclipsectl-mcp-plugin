package eclipsectlmcp.mcp.services;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.ILaunch;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchListener;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.junit.JUnitCore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import eclipsectlmcp.Activator;
import eclipsectlmcp.mcp.ToolExecution;

/**
 * Real JUnit launches through UnitTestService in disposable projects: the tests check the counters, the
 * launch ID and the methods the Eclipse JUnit runner actually executed.
 */
@Timeout(240)
public class JUnitLaunchTest {
    private static final Pattern EXECUTED = Pattern.compile("^  (\\S+)#(\\S+) \\[(\\w+)\\] - ", Pattern.MULTILINE);
    private static final Pattern LAUNCH_ID = Pattern.compile("\\ALaunch ID: (\\S+)\\n");

    private final JavaTestProjects projects = new JavaTestProjects();
    private final UnitTestService service = Activator.getDefault().make(UnitTestService.class);
    /** The configuration of each launch, recorded when added: temporary configurations are deleted after the run. */
    private final Map<ILaunch, ILaunchConfiguration> configurations = new ConcurrentHashMap<>();
    private final Map<ILaunch, String> testKinds = new ConcurrentHashMap<>();
    private final Map<ILaunch, Boolean> temporary = new ConcurrentHashMap<>();
    private final ILaunchListener recorder = new ILaunchListener() {
        @Override public void launchAdded(ILaunch launch) {
            ILaunchConfiguration configuration = launch.getLaunchConfiguration();
            if (configuration != null) {
                configurations.put(launch, configuration);
                temporary.put(launch, TemporaryLaunchConfigurations.isTemporary(configuration));
                try {
                    testKinds.put(launch, configuration.getAttribute(JUnitLaunchConfigurations.TEST_KIND_ATTRIBUTE, ""));
                } catch (CoreException e) {
                    throw new IllegalStateException(e);
                }
            }
        }
        @Override public void launchChanged(ILaunch launch) { }
        @Override public void launchRemoved(ILaunch launch) { }
    };

    private static final String CALC_TEST = """
            package calc;
            import org.junit.jupiter.api.Test;
            import static org.junit.jupiter.api.Assertions.*;
            public class CalcTest {
                @Test void passes() { assertEquals(4, 2 + 2); }
                @Test void fails() { fail("intentional failure marker"); }
                @Test void alsoPasses() { assertTrue(true); }
            }
            """;

    private static final String OVERLOAD_TEST = """
            package calc;
            import org.junit.jupiter.api.Nested;
            import org.junit.jupiter.api.Test;
            import org.junit.jupiter.params.ParameterizedTest;
            import org.junit.jupiter.params.provider.ValueSource;
            import static org.junit.jupiter.api.Assertions.*;
            public class OverloadTest {
                @Test void check() { }
                @ParameterizedTest @ValueSource(ints = { 1, 2 }) void check(int value) { assertTrue(value > 0); }
                @Test void other() { }
                void helper(String text) { }
                @Nested class Inner {
                    @Test void innerOk() { }
                    @Test void innerOther() { }
                }
            }
            """;

    @BeforeEach void record() {
        DebugPlugin.getDefault().getLaunchManager().addLaunchListener(recorder);
    }

    @AfterEach void cleanup() throws Exception {
        DebugPlugin.getDefault().getLaunchManager().removeLaunchListener(recorder);
        projects.dispose();
    }

    @Test void classRunExecutesEveryMethodAndCountsTheFailure() throws Exception {
        String name = project(JUnitCore.JUNIT5_CONTAINER_PATH, "src", Map.of("src/calc/CalcTest.java", CALC_TEST));
        String output = run(() -> service.runTests(name, null, "CalcTest", null, 60, null, null));
        assertSummary(output, 3, 2, 1);
        assertEquals(List.of("calc.CalcTest#alsoPasses", "calc.CalcTest#fails", "calc.CalcTest#passes"),
                executed(output));
        String details = new JUnitSessionService().getTestSession(launchId(output), null);
        assertTrue(details.contains("CalcTest#fails"), details);
        assertTrue(details.contains("intentional failure marker"), details);
    }

    @Test void methodRunExecutesOnlyTheRequestedMethod() throws Exception {
        String name = project(JUnitCore.JUNIT5_CONTAINER_PATH, "src", Map.of("src/calc/CalcTest.java", CALC_TEST));
        String passing = run(() -> service.runTests(name, null, "calc.CalcTest", "passes", 60, null, null));
        assertSummary(passing, 1, 1, 0);
        assertEquals(List.of("calc.CalcTest#passes"), executed(passing));

        String failing = run(() -> service.runTests(null, null, "CalcTest", "fails", 60, "junit5", false));
        assertSummary(failing, 1, 0, 1);
        assertEquals(List.of("calc.CalcTest#fails"), executed(failing));
        assertNotEquals(launchId(passing), launchId(failing));
        assertTrue(failing.contains("intentional failure marker"), failing);
    }

    @Test void overloadsNeedParameterTypesAndNestedClassesRun() throws Exception {
        String name = project(JUnitCore.JUNIT5_CONTAINER_PATH, "src",
                Map.of("src/calc/OverloadTest.java", OVERLOAD_TEST));
        var ambiguous = assertThrows(IllegalArgumentException.class,
                () -> service.runTests(name, null, "OverloadTest", "check", 60, null, null));
        assertTrue(ambiguous.getMessage().contains("check()") && ambiguous.getMessage().contains("check(int)"),
                ambiguous.getMessage());
        var missing = assertThrows(IllegalArgumentException.class,
                () -> service.runTests(name, null, "OverloadTest", "check(String)", 60, null, null));
        assertTrue(missing.getMessage().contains("Available: check(), check(int)"), missing.getMessage());

        String parameterized = run(() -> service.runTests(name, null, "OverloadTest", "check(int)", 60, null, null));
        assertSummary(parameterized, 2, 2, 0);
        assertFalse(parameterized.contains("#other"), parameterized);

        String noArgument = run(() -> service.runTests(name, null, "OverloadTest", "check()", 60, null, null));
        assertSummary(noArgument, 1, 1, 0);

        String nestedMethod = run(() -> service.runTests(name, null, "calc.OverloadTest.Inner", "innerOk", 60, null, null));
        assertSummary(nestedMethod, 1, 1, 0);
        assertEquals(List.of("calc.OverloadTest.Inner#innerOk"), executed(nestedMethod));

        String nestedClass = run(() -> service.runTests(name, null, "calc.OverloadTest.Inner", null, 60, null, null));
        assertSummary(nestedClass, 2, 2, 0);
        assertEquals(List.of("calc.OverloadTest.Inner#innerOk", "calc.OverloadTest.Inner#innerOther"),
                executed(nestedClass));
    }

    @Test void packageSplitAcrossSourceFoldersRunsItsTestsOnly() throws Exception {
        String name = project(JUnitCore.JUNIT5_CONTAINER_PATH, "src/main/java,src/test/java", Map.of(
                "src/main/java/shop/Price.java", "package shop; public class Price { public static int of(int n) { return n * 2; } }",
                "src/test/java/shop/PriceTest.java", """
                        package shop;
                        import org.junit.jupiter.api.Test;
                        import static org.junit.jupiter.api.Assertions.*;
                        public class PriceTest {
                            @Test void doubles() { assertEquals(4, Price.of(2)); }
                            @Test void wrong() { assertEquals(5, Price.of(2)); }
                        }
                        """,
                "src/test/java/shop/TaxTest.java",
                "package shop; public class TaxTest { @org.junit.jupiter.api.Test void taxed() { } }",
                "src/test/java/shop/sub/SubTest.java",
                "package shop.sub; public class SubTest { @org.junit.jupiter.api.Test void nested() { } }",
                "src/test/java/other/OtherTest.java",
                "package other; public class OtherTest { @org.junit.jupiter.api.Test void elsewhere() { } }"));
        String output = run(() -> service.runTests(name, "shop", null, null, 60, null, null));
        assertSummary(output, 4, 3, 1);
        assertEquals(List.of("shop.PriceTest#doubles", "shop.PriceTest#wrong", "shop.TaxTest#taxed",
                "shop.sub.SubTest#nested"), executed(output));

        String project = run(() -> service.runTests(name, null, null, null, 60, null, null));
        assertSummary(project, 5, 4, 1);
        assertEquals(List.of("other.OtherTest#elsewhere", "shop.PriceTest#doubles", "shop.PriceTest#wrong",
                "shop.TaxTest#taxed", "shop.sub.SubTest#nested"), executed(project));
        assertNotEquals(launchId(output), launchId(project));
    }

    @Test void junit4PackageClassAndMethodLaunchesUseTheJUnit4Runner() throws Exception {
        String name = project(JUnitCore.JUNIT4_CONTAINER_PATH, "src/main/java,src/test/java", Map.of(
                "src/main/java/legacy/Legacy.java", "package legacy; public class Legacy { public static int one() { return 1; } }",
                "src/test/java/legacy/LegacyTest.java", """
                        package legacy;
                        import org.junit.Test;
                        import static org.junit.Assert.*;
                        public class LegacyTest {
                            @Test public void one() { assertEquals(1, Legacy.one()); }
                            @Test public void broken() { fail("junit4 failure marker"); }
                        }
                        """));
        String pkg = run(() -> service.runTests(name, "legacy", null, null, 60, null, null));
        assertSummary(pkg, 2, 1, 1);
        assertEquals(List.of("legacy.LegacyTest#broken", "legacy.LegacyTest#one"), executed(pkg));
        assertEquals(JUnitLaunchConfigurations.JUNIT4_TEST_KIND, testKind(pkg));

        String method = run(() -> service.runTests(name, null, "LegacyTest", "one", 60, "junit4", false));
        assertSummary(method, 1, 1, 0);
        assertEquals(List.of("legacy.LegacyTest#one"), executed(method));
        assertEquals(JUnitLaunchConfigurations.JUNIT4_TEST_KIND, testKind(method));

        String project = run(() -> service.runTests(name, null, null, null, 60, null, null));
        assertSummary(project, 2, 1, 1);
        assertEquals(JUnitLaunchConfigurations.JUNIT4_TEST_KIND, testKind(project));
    }

    private static final String LEGACY_TEST = """
            package legacy;
            import org.junit.Test;
            import static org.junit.Assert.*;
            public class LegacyTest {
                @Test public void one() { assertEquals(1, 1); }
                @Test public void broken() { fail("junit4 failure marker"); }
            }
            """;

    @Test void workspaceRunAddsTypedCountersOnceAndSkipsProjectsWithoutTests() throws Exception {
        IJavaProject calc = projects.create("src", Map.of("src/calc/CalcTest.java", CALC_TEST),
                JUnitCore.JUNIT5_CONTAINER_PATH);
        IJavaProject legacy = projects.create("src", Map.of("src/legacy/LegacyTest.java", LEGACY_TEST),
                JUnitCore.JUNIT4_CONTAINER_PATH);
        IJavaProject plain = projects.create("src", Map.of("src/app/App.java", "package app; public class App { }"));
        String output = run(() -> service.runProjects(List.of(calc, legacy, plain), 60));
        assertTrue(output.startsWith("Running tests in 3 Java projects:\n\n=== Project: " + calc.getElementName()
                + " ===\nLaunch ID: "), output);
        assertEquals("""
                === Overall Summary ===
                Total tests: 5
                Passed: 3
                Failed: 2
                Errors: 0
                Skipped: 0
                Runs counted: 2 of 2
                Projects without tests to run:
                  - %s: no JUnit or TestNG library on the classpath.
                """.formatted(plain.getElementName()), output.substring(output.indexOf("=== Overall Summary ===")));
        assertEquals(List.of("calc.CalcTest#alsoPasses", "calc.CalcTest#fails", "calc.CalcTest#passes",
                "legacy.LegacyTest#broken", "legacy.LegacyTest#one"), executed(output));
    }

    @Test void incompleteOrContradictoryTargetsAreRefusedBeforeLaunching() throws Exception {
        refused("Error: Give either packageName or className, not both", null, "shop", "PriceTest", null, null, null);
        refused("Error: methodName requires className.", null, "shop", null, "doubles", null, null);
        refused("Error: type and debug apply to one package, class or method", "app", null, null, null, "junit5", null);
        refused("Error: type and debug apply to one package, class or method", null, null, " ", null, "auto", true);
        assertTrue(configurations.isEmpty(), "nothing was launched");
    }

    private void refused(String expected, String project, String packageName, String className, String method,
            String type, Boolean debug) throws Exception {
        var result = ToolExecution.capture(
                () -> service.runTests(project, packageName, className, method, 30, type, debug));
        assertTrue(result.isError(), String.valueOf(result.value()));
        assertTrue(String.valueOf(result.value()).startsWith(expected), String.valueOf(result.value()));
    }

    @Test void aProjectWithoutTestFrameworkIsAnExplicitError() throws Exception {
        IJavaProject plain = projects.create("src", Map.of("src/app/App.java", "package app; public class App { }"));
        var result = ToolExecution.capture(() -> service.runTests(plain.getElementName(), null, null, null, 30, null, null));
        assertTrue(result.isError(), String.valueOf(result.value()));
        assertEquals("Error: No tests run in project '" + plain.getElementName()
                + "': no JUnit or TestNG library on the classpath.", result.value());
    }

    @Test void aRunEndedByItsJvmIsStoppedAndReportsTheTestsThatRan() throws Exception {
        String name = project(JUnitCore.JUNIT5_CONTAINER_PATH, "src", Map.of("src/stop/ExitTest.java", """
                package stop;
                import org.junit.jupiter.api.MethodOrderer;
                import org.junit.jupiter.api.Test;
                import org.junit.jupiter.api.TestMethodOrder;
                @TestMethodOrder(MethodOrderer.MethodName.class)
                public class ExitTest {
                    @Test void a_passes() { }
                    @Test void b_exits() { System.exit(3); }
                    @Test void c_neverRuns() { }
                }
                """));
        var result = ToolExecution.capture(() -> service.runTests(name, null, "ExitTest", null, 60, null, null));
        String output = String.valueOf(result.value());
        assertTrue(result.isError(), output);
        launchId(output);
        assertTrue(output.contains("Status: STOPPED - "), output);
        assertTrue(output.contains("stop.ExitTest#a_passes [OK]"), output);
        assertFalse(output.contains("c_neverRuns [OK]"), output);
    }

    @Test void aTimeoutIsAnErrorThatKeepsTheLaunchId() throws Exception {
        String name = project(JUnitCore.JUNIT5_CONTAINER_PATH, "src", Map.of("src/slow/SlowTest.java", """
                package slow;
                public class SlowTest {
                    @org.junit.jupiter.api.Test void sleeps() throws Exception { Thread.sleep(120_000); }
                }
                """));
        var result = ToolExecution.capture(() -> service.runTests(name, null, "SlowTest", null, 3, null, null));
        String output = String.valueOf(result.value());
        assertTrue(result.isError(), output);
        assertTrue(output.startsWith("Error: Test execution timed out after 3 seconds.\nLaunch ID: "), output);
        assertTrue(output.contains("The launch is still running"), output);
    }

    @Test void successiveRunsDeleteTheirTemporaryConfigurationsAndKeepTheirHistory() throws Exception {
        String name = project(JUnitCore.JUNIT5_CONTAINER_PATH, "src", Map.of("src/calc/CalcTest.java", CALC_TEST));
        List<String> outputs = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            outputs.add(run(() -> service.runTests(name, null, "calc.CalcTest", "passes", 60, null, null)));
        }
        outputs.add(run(() -> service.runTests(name, null, "CalcTest", null, 60, null, null)));
        for (String output : outputs) {
            ILaunch launch = launch(launchId(output));
            ILaunchConfiguration configuration = configurations.get(launch);
            assertTrue(temporary.get(launch), configuration.getName());
            awaitDeleted(configuration);
            assertEquals(configuration.getName(), LaunchHistory.name(launch));
            assertTrue(LaunchTestSummary.describe(launch).startsWith("\nTests (JUnit): run: "),
                    LaunchTestSummary.describe(launch));
        }
        assertEquals(4, outputs.stream().map(JUnitLaunchTest::launchId).distinct().count());
        String details = new JUnitSessionService().getTestSession(launchId(outputs.get(3)), null);
        assertTrue(details.contains("intentional failure marker"), details);
    }

    @Test void aTimedOutRunKeepsItsConfigurationUntilTheLaunchIsTerminated() throws Exception {
        String name = project(JUnitCore.JUNIT5_CONTAINER_PATH, "src", Map.of("src/slow/SlowTest.java", """
                package slow;
                public class SlowTest {
                    @org.junit.jupiter.api.Test void sleeps() throws Exception { Thread.sleep(120_000); }
                }
                """));
        String output = String.valueOf(ToolExecution.capture(() -> service.runTests(name, null, "SlowTest", null, 3, null, null)).value());
        Matcher id = Pattern.compile("^Launch ID: (\\S+)$", Pattern.MULTILINE).matcher(output);
        assertTrue(id.find(), output);
        ILaunch launch = launch(id.group(1));
        assertTrue(temporary.get(launch), output);
        ILaunchConfiguration configuration = configurations.get(launch);
        assertFalse(launch.isTerminated(), output);
        assertTrue(configuration.exists(), "The running launch keeps its configuration");

        launch.terminate();

        awaitDeleted(configuration);
        assertEquals(configuration.getName(), LaunchHistory.name(launch));
    }

    private static void awaitDeleted(ILaunchConfiguration configuration) throws Exception {
        for (int i = 0; i < 200 && configuration.exists(); i++) {
            TemporaryLaunchConfigurations.getInstance().awaitCleanup();
            Thread.sleep(50);
        }
        assertFalse(configuration.exists(), configuration.getName() + " is deleted");
    }

    private static ILaunch launch(String id) {
        for (ILaunch launch : LaunchHistory.getInstance().launches(DebugPlugin.getDefault().getLaunchManager().getLaunches())) {
            if (id.equals(LaunchHistory.id(launch))) {
                return launch;
            }
        }
        throw new AssertionError("No launch for " + id);
    }

    /** Creates, builds and tracks a Java project with the given source folders and files. */
    private String project(IPath junitContainer, String sourceFolders, Map<String, String> files) throws Exception {
        return projects.create(sourceFolders, files, junitContainer).getElementName();
    }

    private static String run(java.util.concurrent.Callable<String> action) throws Exception {
        ToolExecution.Result result = ToolExecution.capture(action);
        String output = String.valueOf(result.value());
        assertFalse(result.isError(), output);
        return output;
    }

    private static void assertSummary(String output, int total, int passed, int failed) {
        assertTrue(output.contains("Summary: Total: " + total + ", Passed: " + passed + ", Failed: " + failed
                + ", Errors: 0, Skipped: 0"), output);
    }

    /**
     * The class#method of each executed test, read from every "All Tests" section (one per launch), sorted,
     * nested classes written Outer.Inner.
     */
    private static List<String> executed(String output) {
        List<String> names = new ArrayList<>();
        for (int start = output.indexOf("All Tests:"); start >= 0; start = output.indexOf("All Tests:", start + 1)) {
            int end = output.indexOf("\n=== ", start);
            Matcher matcher = EXECUTED.matcher(output.substring(start, end < 0 ? output.length() : end));
            while (matcher.find()) {
                // The runner reports a nested class as Outer$Inner or Outer.Inner depending on the launch.
                names.add(matcher.group(1).replace('$', '.') + "#" + matcher.group(2));
            }
        }
        return names.stream().sorted().toList();
    }

    private static String launchId(String output) {
        Matcher matcher = LAUNCH_ID.matcher(output);
        assertTrue(matcher.find(), output);
        UUID.fromString(matcher.group(1));
        return matcher.group(1);
    }

    /** The test kind of the configuration behind the launch reported in {@code output}. */
    private String testKind(String output) {
        return testKinds.get(launch(launchId(output)));
    }
}

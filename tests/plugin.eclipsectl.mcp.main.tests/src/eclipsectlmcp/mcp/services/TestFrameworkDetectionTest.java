package eclipsectlmcp.mcp.services;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.junit.JUnitCore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import eclipsectlmcp.Activator;

/** Framework detection and class resolution on real, compiled sources: false positives and inheritance. */
@Timeout(180)
public class TestFrameworkDetectionTest {

    private final JavaTestProjects projects = new JavaTestProjects();
    private final JavaLaunchTargetResolver resolver = new JavaLaunchTargetResolver();
    private IJavaProject project;

    @BeforeEach void setup() throws Exception {
        project = projects.create("src", Map.of(
                "src/det/AbstractBase.java", """
                        package det;
                        import org.junit.jupiter.api.Test;
                        public abstract class AbstractBase { @Test void inherited() { } }
                        """,
                "src/det/InheritsTest.java", "package det; public class InheritsTest extends AbstractBase { }",
                "src/det/Helper.java", """
                        package det;
                        import org.junit.jupiter.api.*;
                        public class Helper {
                            @Override public String toString() { return "helper"; }
                            @Deprecated public void old() { }
                        }
                        """,
                "src/det/FixtureTest.java", "package det; public class FixtureTest { public static final int SIZE = 3; }",
                "src/det/Outer.java", """
                        package det;
                        public class Outer { public static class Inner { @org.junit.jupiter.api.Test void t() { } } }
                        """,
                "src/det/LegacyCase.java",
                "package det; public class LegacyCase extends junit.framework.TestCase { public void testOne() { } }",
                "src/mix/RealTest.java", "package mix; public class RealTest { @org.junit.jupiter.api.Test void ok() { } }",
                "src/mix/SupportTests.java", """
                        package mix;
                        import org.junit.Assume;
                        public class SupportTests { public static void need(boolean b) { Assume.assumeTrue(b); } }
                        """,
                "src/app/Main.java", "package app; public class Main { public static void main(String[] args) { } }"),
                JUnitCore.JUNIT5_CONTAINER_PATH, JUnitCore.JUNIT4_CONTAINER_PATH);
    }

    @AfterEach void cleanup() throws Exception {
        projects.dispose();
    }

    private IType type(String name) throws Exception {
        IType type = project.findType(name);
        assertNotNull(type, name);
        return type;
    }

    @Test void inheritedAndJUnit3TestsAreDetected() throws Exception {
        assertEquals(LaunchConfigurationKind.JUNIT5, resolver.detectKind(type("det.InheritsTest")));
        assertEquals(LaunchConfigurationKind.JUNIT4, resolver.detectKind(type("det.LegacyCase")));
        assertEquals(LaunchConfigurationKind.JUNIT5, resolver.detectKind(type("det.Outer.Inner")));
        assertEquals(LaunchConfigurationKind.JAVA, resolver.detectKind(type("app.Main")));
    }

    @Test void wildcardImportsAndTestLikeNamesAreNotTests() throws Exception {
        TestFrameworkDetector detector = new TestFrameworkDetector();
        assertTrue(detector.testFrameworks(type("det.Helper")).isEmpty());
        assertTrue(detector.annotationFrameworks(type("det.Helper")).isEmpty(), "@Override is java.lang.Override");
        assertTrue(detector.testFrameworks(type("det.FixtureTest")).isEmpty());
        var helper = assertThrows(IllegalArgumentException.class, () -> resolver.detectKind(type("det.Helper")));
        assertTrue(helper.getMessage().contains("Cannot auto-detect"), helper.getMessage());

        String found = Activator.getDefault().make(UnitTestService.class).findTestClasses(project.getElementName());
        List<String> names = Arrays.stream(found.split("\n")).filter(line -> line.startsWith("- "))
                .map(line -> line.substring(2)).sorted().toList();
        assertEquals(List.of("det.InheritsTest", "det.LegacyCase", "det.Outer$Inner", "mix.RealTest"), names, found);
    }

    @Test void helpersImportingAnotherFrameworkDoNotMakeAPackageAmbiguous() throws Exception {
        var fragments = JavaTestTargets.resolvePackageFragments(project.getElementName(), "mix");
        assertEquals(LaunchConfigurationKind.JUNIT5,
                new TestKindSelector().forPackage(null, TestKindSelector.classesOf(fragments)));
    }

    @Test void classesAreResolvedFromTheSearchIndex() throws Exception {
        String name = project.getElementName();
        assertEquals("det.Outer.Inner", resolver.resolve("Inner", name, false).type().getFullyQualifiedName('.'));
        assertEquals("det.Outer.Inner", resolver.resolve("det.Outer.Inner", name, false).type()
                .getFullyQualifiedName('.'));
        assertEquals("det.InheritsTest", resolver.resolve("InheritsTest.java", name, false).type()
                .getFullyQualifiedName('.'));
        var target = resolver.resolve("app.Main", null, true);
        assertEquals(project, target.project());
        var missing = assertThrows(IllegalArgumentException.class, () -> resolver.resolve("Missing", name, false));
        assertTrue(missing.getMessage().contains("No Java class 'Missing' found in project"), missing.getMessage());

        IJavaProject other = projects.create("src", Map.of("src/x/InheritsTest.java",
                "package x; public class InheritsTest { public static void main(String[] args) { } }"));
        var ambiguous = assertThrows(IllegalArgumentException.class, () -> resolver.resolve("InheritsTest", null, false));
        assertTrue(ambiguous.getMessage().contains("det.InheritsTest (project: " + name + ")")
                && ambiguous.getMessage().contains("x.InheritsTest (project: " + other.getElementName() + ")"),
                ambiguous.getMessage());
        assertEquals(other, resolver.resolve("InheritsTest", null, true).project(), "only one has a main method");
    }
}

package eclipsectlmcp.mcp.services;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.JavaCore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import eclipsectlmcp.mcp.ToolExecution;

/** TestNG group/method dependency closure read from sources in a disposable project. */
@Timeout(120)
public class TestNgDependenciesTest {
    private Path temp;
    private IProject project;
    private IJavaProject javaProject;
    private final String pkg = "deps" + UUID.randomUUID().toString().replace("-", "");

    private static final String IMPORT = "import org.testng.annotations.Test;\n";

    private void source(String name, String body) throws Exception {
        Path file = temp.resolve(project.getName()).resolve("test").resolve(pkg).resolve(name + ".java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "package " + pkg + ";\n" + body);
    }

    @BeforeEach void setup() throws Exception {
        temp = Files.createTempDirectory("eclipsectl-testng-");
        String name = "TestNg_" + UUID.randomUUID().toString().replace("-", "");
        project = ResourcesPlugin.getWorkspace().getRoot().getProject(name);
        var created = ToolExecution.capture(() -> new ProjectCreationService()
                .createJavaProject(temp.resolve(name).toString(), name, null, "5"));
        assertFalse(created.isError(), created.value().toString());
        source("Consts", "public final class Consts { public static final String DB = \"db\"; }\n");
        source("Setup", IMPORT + "public class Setup { @Test(groups = \"init\") public void start() {} }\n");
        source("Db", IMPORT + "public class Db {\n"
                + "  @Test(groups = Consts.DB, dependsOnGroups = \"init\") public void connect() {}\n"
                + "  @Test public void unrelated() {}\n}\n");
        source("Main", IMPORT + "@Test(dependsOnGroups = {\"db\"})\npublic class Main {\n"
                + "  @Test public void b() {}\n"
                + "  @Test(dependsOnMethods = \"b\") public void c() {}\n}\n");
        source("Regex", IMPORT + "public class Regex { @Test(dependsOnGroups = \"ini.*\") public void r() {} }\n");
        source("Other", IMPORT + "public class Other { @Test(groups = \"other\") public void o() {} }\n");
        source("Missing", IMPORT + "public class Missing { @Test(dependsOnGroups = \"nope\") public void m() {} }\n");
        source("Base", IMPORT + "public abstract class Base {\n"
                + "  @Test(groups = \"base\") public void baseCheck() {}\n  public void helper() {}\n}\n");
        source("Child", "public class Child extends Base { }\n");
        source("GrandChild", "public class GrandChild extends Child { @Override public void baseCheck() {} }\n");
        source("NeedsBase", IMPORT + "public class NeedsBase { @Test(dependsOnGroups = \"base\") public void n() {} }\n");
        source("UsesInherited", IMPORT + "public class UsesInherited extends Base {\n"
                + "  @Test(dependsOnMethods = \"baseCheck\") public void after() {}\n}\n");
        source("ClassLevel", IMPORT + "@Test(groups = \"cls\")\npublic class ClassLevel {\n"
                + "  public void pub() {}\n  private void priv() {}\n}\n");
        source("NeedsCls", IMPORT + "public class NeedsCls { @Test(dependsOnGroups = \"cls\") public void d() {} }\n");
        project.refreshLocal(IResource.DEPTH_INFINITE, null);
        javaProject = JavaCore.create(project);
    }

    @AfterEach void cleanup() throws Exception {
        if (project != null && project.exists()) project.delete(true, true, null);
        if (temp != null) try (var paths = Files.walk(temp)) {
            for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(path);
        }
    }

    private IType type(String simple) throws Exception {
        IType type = javaProject.findType(pkg + "." + simple);
        assertNotNull(type, simple);
        return type;
    }

    private Map<String, Set<String>> byName(TestNgDependencies.Selection selection) {
        Map<String, Set<String>> result = new TreeMap<>();
        selection.methods().forEach((type, methods) -> result.put(type.getElementName(), Set.copyOf(methods)));
        return result;
    }

    @Test void classRunAddsGroupProvidersTransitivelyButNothingElse() throws Exception {
        var selection = TestNgDependencies.forClasses(javaProject, List.of(type("Main")));
        assertEquals(Set.of("Main", "Db", "Setup"), byName(selection).keySet(), selection.toString());
        String added = String.join("\n", selection.added());
        assertTrue(added.contains("group 'db'") && added.contains("group 'init'"), added);
        assertTrue(selection.warnings().isEmpty(), selection.warnings().toString());
    }

    @Test void methodRunSelectsOnlyRequiredMethods() throws Exception {
        var selection = TestNgDependencies.forMethod(javaProject, type("Main"), "c");
        assertEquals(Map.of("Main", Set.of("c", "b"), "Db", Set.of("connect"), "Setup", Set.of("start")),
                byName(selection));
    }

    @Test void regexGroupsAndMissingGroupsAreHandled() throws Exception {
        assertEquals(Set.of("Regex", "Setup"),
                byName(TestNgDependencies.forClasses(javaProject, List.of(type("Regex")))).keySet());
        var missing = TestNgDependencies.forClasses(javaProject, List.of(type("Missing")));
        assertEquals(Set.of("Missing"), byName(missing).keySet());
        assertTrue(missing.warnings().stream().anyMatch(w -> w.contains("'nope'")), missing.warnings().toString());
    }

    @Test void inheritedMethodsBelongToConcreteSubclassesOnly() throws Exception {
        var selection = TestNgDependencies.forClasses(javaProject, List.of(type("NeedsBase")));
        // Base is abstract: its group is provided by the subclasses that inherit baseCheck. GrandChild
        // overrides it without annotation, so it is not a TestNG test there.
        assertEquals(Set.of("NeedsBase", "Child", "UsesInherited"), byName(selection).keySet(), selection.toString());
        assertTrue(selection.warnings().isEmpty(), selection.warnings().toString());

        var method = TestNgDependencies.forMethod(javaProject, type("UsesInherited"), "after");
        assertEquals(Map.of("UsesInherited", Set.of("after", "baseCheck")), byName(method));
        assertTrue(method.warnings().isEmpty(), method.warnings().toString());
    }

    @Test void classLevelGroupsOnlyCoverPublicMethods() throws Exception {
        var selection = TestNgDependencies.forMethod(javaProject, type("NeedsCls"), "d");
        assertEquals(Map.of("NeedsCls", Set.of("d"), "ClassLevel", Set.of("pub")), byName(selection));
    }
}

package eclipsectlmcp.mcp.services;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourcesPlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import eclipsectlmcp.mcp.ToolExecution;

/** Test class and package resolution with and without a project, in disposable projects. */
@Timeout(120)
public class JavaTestTargetsTest {
    private Path temp;
    private final List<IProject> projects = new ArrayList<>();
    private final String id = UUID.randomUUID().toString().replace("-", "");
    private final String shared = "shared" + id;
    private final String unique = "unique" + id;

    private IProject project(String name, String... sources) throws Exception {
        IProject project = ResourcesPlugin.getWorkspace().getRoot().getProject(name);
        projects.add(project);
        Path path = temp.resolve(name);
        var result = ToolExecution.capture(() -> new ProjectCreationService()
                .createJavaProject(path.toString(), name, null, "5"));
        assertFalse(result.isError(), result.value().toString());
        for (int i = 0; i < sources.length; i += 2) {
            Path file = path.resolve("test").resolve(sources[i]);
            Files.createDirectories(file.getParent());
            Files.writeString(file, sources[i + 1]);
        }
        project.refreshLocal(IResource.DEPTH_INFINITE, null);
        return project;
    }

    private static String testClass(String pkg, String name) {
        return "package " + pkg + ";\npublic class " + name + " { @org.junit.jupiter.api.Test void ok() {} }\n";
    }

    @BeforeEach void setup() throws Exception {
        temp = Files.createTempDirectory("eclipsectl-targets-");
        project("TargetsA_" + id,
                shared + "/SharedTest.java", testClass(shared, "SharedTest"),
                unique + "/Unique" + id + "Test.java", testClass(unique, "Unique" + id + "Test"));
        project("TargetsB_" + id,
                shared + "/SharedTest.java", testClass(shared, "SharedTest"));
    }

    @AfterEach void cleanup() throws Exception {
        for (IProject project : projects.reversed()) if (project.exists()) project.delete(true, true, null);
        if (temp != null) try (var paths = Files.walk(temp)) {
            for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(path);
        }
    }

    @Test void simpleAndQualifiedNamesResolveWithoutProject() throws Exception {
        String simple = "Unique" + id + "Test";
        var bySimple = JavaTestTargets.resolveType(null, simple);
        assertEquals(unique + "." + simple, bySimple.getFullyQualifiedName('.'));
        assertEquals("TargetsA_" + id, bySimple.getJavaProject().getElementName());
        var byQualified = JavaTestTargets.resolveType("", unique + "." + simple);
        assertEquals(bySimple, byQualified);
        assertEquals("TargetsA_" + id, JavaTestTargets.resolvePackageFragments(null, unique).get(0).getJavaProject().getElementName());
    }

    @Test void ambiguousNamesListCandidatesUnlessProjectIsGiven() throws Exception {
        var error = assertThrows(IllegalArgumentException.class,
                () -> JavaTestTargets.resolveType(null, shared + ".SharedTest"));
        assertTrue(error.getMessage().contains("2 matches"), error.getMessage());
        assertTrue(error.getMessage().contains("TargetsA_" + id) && error.getMessage().contains("TargetsB_" + id));
        assertEquals("TargetsB_" + id,
                JavaTestTargets.resolveType("TargetsB_" + id, "SharedTest").getJavaProject().getElementName());
        var pkgError = assertThrows(IllegalArgumentException.class,
                () -> JavaTestTargets.resolvePackageFragments(null, shared));
        assertTrue(pkgError.getMessage().contains("2 matches"), pkgError.getMessage());
        assertEquals("TargetsA_" + id,
                JavaTestTargets.resolvePackageFragments("TargetsA_" + id, shared).get(0).getJavaProject().getElementName());
    }

    @Test void missingClassAndProjectAreReported() {
        var missing = assertThrows(IllegalArgumentException.class,
                () -> JavaTestTargets.resolveType(null, "Missing" + id + "Test"));
        assertTrue(missing.getMessage().contains("not found in the workspace"), missing.getMessage());
        var noProject = assertThrows(IllegalArgumentException.class,
                () -> JavaTestTargets.resolveType("NoSuch" + id, "SharedTest"));
        assertTrue(noProject.getMessage().contains("does not exist"), noProject.getMessage());
    }
}

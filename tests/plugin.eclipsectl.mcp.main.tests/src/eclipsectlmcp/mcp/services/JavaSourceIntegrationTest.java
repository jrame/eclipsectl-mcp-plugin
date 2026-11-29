package eclipsectlmcp.mcp.services;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.ArrayList;
import java.util.UUID;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.Platform;
import org.eclipse.jdt.core.IClasspathEntry;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.JavaCore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledIfEnvironmentVariable;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.osgi.framework.FrameworkUtil;
import org.osgi.framework.Bundle;
import org.osgi.framework.wiring.FrameworkWiring;

import eclipsectlmcp.mcp.ToolExecution;
import eclipsectlmcp.tests.fixtures.SourceLibraryFixture;

public class JavaSourceIntegrationTest {
    private static final String CLASS_NAME = SourceLibraryFixture.class.getName();
    private static final String ENTRY = CLASS_NAME.replace('.', '/');
    private static final String SOURCE = "package eclipsectlmcp.tests.fixtures;\n"
            + "// original-source-marker\npublic class SourceLibraryFixture {\n"
            + " public String value() { return \"library-value\"; }\n"
            + " public String value(int count) { return \"int-value\"; }\n"
            + " public String value(String text) { return \"string-value\"; }\n"
            + " public static class Nested { public int answer() { return 42; } }\n}\n";
    private IProject project;
    private IJavaProject javaProject;
    private IFile library;

    @BeforeAll
    public static void installOptionalEcdForIntegrationTests() throws Exception {
        // Opt-in only: install local ECD bundles in the isolated PDE test runtime.
        // The normal build neither downloads ECD nor requires it in the target.
        String directory = System.getenv("ECLIPSECTL_ECD_TEST_BUNDLES");
        if (directory == null || directory.isBlank()) return;
        var context = FrameworkUtil.getBundle(JavaSourceIntegrationTest.class).getBundleContext();
        var installed = new ArrayList<Bundle>();
        try (var paths = Files.list(Path.of(directory))) {
            for (Path path : paths.filter(p -> p.getFileName().toString().startsWith("org.sf.feeling.decompiler")
                    && p.getFileName().toString().endsWith(".jar")).sorted().toList()) {
                installed.add(context.installBundle(path.toUri().toString()));
            }
        }
        assertFalse(installed.isEmpty(), "No ECD bundles found in " + directory);
        assertTrue(context.getBundle(0).adapt(FrameworkWiring.class).resolveBundles(installed),
                "Could not resolve the local ECD bundles in the test runtime");
    }

    @BeforeEach
    public void createLibraryProject() throws Exception {
        project = ResourcesPlugin.getWorkspace().getRoot().getProject("SourceLibrary-" + UUID.randomUUID());
        project.create(null);
        project.open(null);
        var description = project.getDescription();
        description.setNatureIds(new String[] { JavaCore.NATURE_ID });
        project.setDescription(description, null);
        javaProject = JavaCore.create(project);
        var bytes = new ByteArrayOutputStream();
        try (var jar = new JarOutputStream(bytes)) {
            for (String name : new String[] { ENTRY + ".class", ENTRY + "$Nested.class" }) {
                jar.putNextEntry(new JarEntry(name));
                try (var input = SourceLibraryFixture.class.getResourceAsStream("/" + name)) {
                    assertNotNull(input, name);
                    input.transferTo(jar);
                }
                jar.closeEntry();
            }
        }
        library = project.getFile("library.jar");
        library.create(new ByteArrayInputStream(bytes.toByteArray()), true, null);
        javaProject.setRawClasspath(new IClasspathEntry[] {
                JavaCore.newLibraryEntry(library.getFullPath(), null, null)
        }, null);
        assertNotNull(javaProject.findType(CLASS_NAME));
    }

    @AfterEach
    public void deleteProject() throws Exception {
        if (project != null && project.exists()) project.delete(true, true, null);
    }

    @Test
    public void readsAttachedSourcesFromJarIncludingNestedTypes() throws Exception {
        var bytes = new ByteArrayOutputStream();
        try (var jar = new JarOutputStream(bytes)) {
            jar.putNextEntry(new JarEntry(ENTRY + ".java"));
            jar.write(SOURCE.getBytes(StandardCharsets.UTF_8));
            jar.closeEntry();
        }
        IFile sources = project.getFile("sources.jar");
        sources.create(new ByteArrayInputStream(bytes.toByteArray()), true, null);
        javaProject.setRawClasspath(new IClasspathEntry[] {
                JavaCore.newLibraryEntry(library.getFullPath(), sources.getFullPath(), null)
        }, null);
        var service = new JavaSourceService() {
            @Override String decompile(org.eclipse.jdt.core.IType type) {
                throw new AssertionError("Attached source must take priority");
            }
        };
        for (String name : new String[] { CLASS_NAME, CLASS_NAME + ".Nested" }) {
            assertEquals(SOURCE, service.getSource(name, () -> List.of(javaProject)));
        }
        assertEquals("public String value() { return \"library-value\"; }",
                service.getSource(CLASS_NAME + "::value/0", () -> List.of(javaProject)).strip());
        assertEquals("public String value(int count) { return \"int-value\"; }",
                service.getSource(CLASS_NAME + "::value/int", () -> List.of(javaProject)).strip());
        assertEquals("public String value(String text) { return \"string-value\"; }",
                service.getSource(CLASS_NAME + "::value/java.lang.String", () -> List.of(javaProject)).strip());
        assertEquals("public int answer() { return 42; }",
                service.getSource(CLASS_NAME + ".Nested::answer", () -> List.of(javaProject)).strip());

        var ambiguous = ToolExecution.capture(() -> service.getSource(CLASS_NAME + "::value", () -> List.of(javaProject)));
        assertTrue(ambiguous.isError());
        assertTrue(ambiguous.value().toString().contains("value(java.lang.String)"), ambiguous.value().toString());
        var missing = ToolExecution.capture(() -> service.getSource(CLASS_NAME + "::missing", () -> List.of(javaProject)));
        assertTrue(missing.isError());
    }

    @Test
    public void listsMembersFromBinaryOnlyJarWithoutDecompiling() {
        String members = new JavaSourceService().getSource(CLASS_NAME + "::", () -> List.of(javaProject));
        assertTrue(members.contains("[::value/0]"), members);
        assertTrue(members.contains("[::value/int]"), members);
        assertTrue(members.contains("[::value/java.lang.String]"), members);
        assertTrue(members.contains("Nested (nested type)"), members);
    }

    @Test
    public void extractsTheSelectedMethodFromDecompiledSource() {
        var service = new JavaSourceService() {
            @Override String decompile(org.eclipse.jdt.core.IType type) {
                return "// Decompiled by Enhanced Class Decompiler (test)\n" + SOURCE;
            }
        };
        assertEquals("// Decompiled by Enhanced Class Decompiler (test)\n"
                + "public String value(String text) { return \"string-value\"; }",
                service.getSource(CLASS_NAME + "::value/java.lang.String", () -> List.of(javaProject)));
        assertEquals("// Decompiled by Enhanced Class Decompiler (test)\npublic int answer() { return 42; }",
                service.getSource(CLASS_NAME + ".Nested::answer", () -> List.of(javaProject)));
    }

    @Test
    @DisabledIfEnvironmentVariable(named = "ECLIPSECTL_ECD_TEST_BUNDLES", matches = ".+")
    public void missingEcdHasFriendlyErrorForBinaryOnlyJar() throws Exception {
        assertNull(Platform.getBundle("org.sf.feeling.decompiler"));
        var result = ToolExecution.capture(() -> new JavaSourceService().getSource(CLASS_NAME,
                () -> List.of(javaProject)));
        assertTrue(result.isError());
        assertTrue(result.value().toString().contains("Enhanced Class Decompiler is not installed"));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "ECLIPSECTL_ECD_TEST_BUNDLES", matches = ".+")
    public void decompilesBinaryJarWithConfiguredEcdEngineWhenInstalled() throws Exception {
        assertNotNull(Platform.getBundle("org.sf.feeling.decompiler"));
        for (String name : new String[] { CLASS_NAME, CLASS_NAME + ".Nested" }) {
            var result = ToolExecution.capture(() -> new JavaSourceService().getSource(name,
                    () -> List.of(javaProject)));
            assertFalse(result.isError(), result.value().toString());
            String source = result.value().toString();
            assertTrue(source.startsWith("// Decompiled by Enhanced Class Decompiler ("), source);
            assertTrue(source.contains(name.endsWith("Nested") ? "42" : "library-value"), source);
        }
        String method = new JavaSourceService().getSource(CLASS_NAME + "::value/int", () -> List.of(javaProject));
        assertTrue(method.startsWith("// Decompiled by Enhanced Class Decompiler ("), method);
        assertTrue(method.contains("int-value"), method);
        assertFalse(method.contains("library-value"), method);
    }
}

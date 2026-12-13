package eclipsectlmcp.mcp.services;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.ILog;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.e4.core.contexts.ContextInjectionFactory;
import org.eclipse.e4.core.contexts.EclipseContextFactory;
import org.eclipse.e4.core.contexts.IEclipseContext;
import org.eclipse.e4.ui.di.UISynchronize;
import org.eclipse.jdt.core.IClasspathEntry;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.launching.JavaRuntime;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import eclipsectlmcp.Activator;

/** removeJava and removeLines end to end: exact file bytes, line endings, encoding, refusals and the returned diff. */
public class JavaMemberRemoveTest
{
    private static final String PROJECT = "JavaMemberRemoveTestProject";
    private final NullProgressMonitor monitor = new NullProgressMonitor();
    private IProject project;
    private SourceEditingService service;

    @BeforeEach
    void createProject() throws Exception
    {
        project = ResourcesPlugin.getWorkspace().getRoot().getProject(PROJECT);
        if (project.exists())
            project.delete(true, true, monitor);
        IProjectDescription description = project.getWorkspace().newProjectDescription(PROJECT);
        description.setNatureIds(new String[] { JavaCore.NATURE_ID });
        project.create(description, monitor);
        project.open(monitor);
        IFolder src = project.getFolder("src");
        src.create(true, true, monitor);
        src.getFolder("com").create(true, true, monitor);
        src.getFolder("com/example").create(true, true, monitor);
        IJavaProject javaProject = JavaCore.create(project);
        javaProject.setRawClasspath(new IClasspathEntry[] { JavaCore.newSourceEntry(src.getFullPath()),
                JavaRuntime.getDefaultJREContainerEntry() }, project.getFullPath().append("bin"), monitor);

        IEclipseContext context = EclipseContextFactory.create();
        context.set(ILog.class, Activator.getDefault().getLog());
        // No editors: the tools only need the file and its compilation unit.
        context.set(UISynchronize.class, new UISynchronize()
        {
            @Override
            public void syncExec(Runnable runnable)
            {
            }

            @Override
            public void asyncExec(Runnable runnable)
            {
            }

            @Override
            protected boolean isUIThread(Thread thread)
            {
                return true;
            }

            @Override
            protected void showBusyWhile(Runnable runnable)
            {
                runnable.run();
            }

            @Override
            protected boolean dispatchEvents()
            {
                return false;
            }
        });
        service = ContextInjectionFactory.make(SourceEditingService.class, context);
    }

    @AfterEach
    void deleteProject() throws Exception
    {
        if (project != null && project.exists())
            project.delete(IResource.FORCE | IResource.ALWAYS_DELETE_PROJECT_CONTENT, monitor);
    }

    private static String lines(String... lines)
    {
        return String.join("\n", lines) + "\n";
    }

    private IFile createJava(String name, String content, Charset charset) throws Exception
    {
        IFile file = project.getFile("src/com/example/" + name + ".java");
        file.create(new ByteArrayInputStream(content.getBytes(charset)), true, monitor);
        file.setCharset(charset.name(), monitor);
        return file;
    }

    private IFile createJava(String name, String content) throws Exception
    {
        return createJava(name, content, StandardCharsets.UTF_8);
    }

    private String path(IFile file)
    {
        String path = file.getProjectRelativePath().toString();
        service.readJava(PROJECT, path, null);
        return path;
    }

    private static byte[] bytes(IFile file) throws Exception
    {
        try (InputStream input = file.getContents(true))
        {
            return input.readAllBytes();
        }
    }

    private static String content(IFile file) throws Exception
    {
        return new String(bytes(file), StandardCharsets.UTF_8);
    }

    private static final String STORE = lines("package com.example;", "", "import java.util.List;", "",
            "public class Store {", "", "    public void save(int value) {", "        System.out.println(value);", "    }", "",
            "    public void save(List<String> values) {", "        System.out.println(values);", "    }", "}");

    @Test
    void overloadedNameIsRefusedAndSignatureRemovesOneOverloadWithItsImport() throws Exception
    {
        IFile file = createJava("Store", STORE);
        String path = path(file);

        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> service.removeJava(PROJECT, path, null, "save"));
        assertTrue(refused.getMessage().contains("'save' is overloaded"), refused.getMessage());
        assertEquals(STORE, content(file));

        String result = service.removeJava(PROJECT, path, null, "save(List<String>)");
        assertEquals(lines("package com.example;", "", "public class Store {", "", "    public void save(int value) {",
                "        System.out.println(value);", "    }", "}"), content(file));
        assertTrue(result.startsWith("Success in com.example.Store:\nRemoved method 'save(List<String>)'\n"), result);
        assertTrue(result.contains("--- /" + PROJECT + "/src/com/example/Store.java"), result);
        assertTrue(result.contains("\n-import java.util.List;\n"), result);
        assertTrue(result.contains("\n-    public void save(List<String> values) {\n"), result);
        assertTrue(!result.contains("Compilation errors"), result);
    }

    @Test
    void severalMembersAreRemovedInOneWrite() throws Exception
    {
        IFile file = createJava("Store", STORE);
        String result = service.removeJava(PROJECT, path(file), "Store", "save(int), save(java.util.List)");
        assertEquals(lines("package com.example;", "", "public class Store {", "}"), content(file));
        assertTrue(result.contains("Removed method 'save(int)'\nRemoved method 'save(List<String>)'\n"), result);
    }

    @Test
    void unknownMemberLeavesTheFileUnchanged() throws Exception
    {
        IFile file = createJava("Store", STORE);
        String path = path(file);
        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> service.removeJava(PROJECT, path, null, "save(int),missing"));
        assertTrue(refused.getMessage().contains("Member 'missing' not found in Store"), refused.getMessage());
        assertEquals(STORE, content(file));
    }

    @Test
    void removeJavaKeepsCrlfAndAMissingFinalNewline() throws Exception
    {
        String source = STORE.replace("\n", "\r\n").stripTrailing();
        IFile file = createJava("Store", source);
        service.removeJava(PROJECT, path(file), null, "save(List)");
        assertEquals("package com.example;\r\n\r\npublic class Store {\r\n\r\n    public void save(int value) {\r\n"
                + "        System.out.println(value);\r\n    }\r\n}", content(file));
    }

    private static final String LINES = lines("package com.example;", "", "public class Lines {", "    // one", "    // two",
            "    // three", "    // four", "    // five", "    int keep;", "}");

    @Test
    void overlappingRangesRemoveOnlyTheirLines() throws Exception
    {
        IFile file = createJava("Lines", LINES);
        String result = service.removeLines(PROJECT, path(file), "5-7,7-8,6");
        assertEquals(lines("package com.example;", "", "public class Lines {", "    // one", "    int keep;", "}"),
                content(file));
        assertTrue(result.startsWith("Success: Removed 4 lines (5-8) from /" + PROJECT + "/src/com/example/Lines.java.\n"),
                result);
        assertTrue(result.contains("\n-    // two\n-    // three\n-    // four\n-    // five\n"), result);
    }

    @Test
    void invalidOrOutOfRangeLinesLeaveTheFileUnchanged() throws Exception
    {
        IFile file = createJava("Lines", LINES);
        String path = path(file);
        IllegalArgumentException beyond = assertThrows(IllegalArgumentException.class,
                () -> service.removeLines(PROJECT, path, "4,9-11"));
        assertTrue(beyond.getMessage().contains("Line range '9-11' is beyond the end of the file (10 lines)"),
                beyond.getMessage());
        assertThrows(IllegalArgumentException.class, () -> service.removeLines(PROJECT, path, "4,0"));
        assertThrows(IllegalArgumentException.class, () -> service.removeLines(PROJECT, path, "4,x"));
        assertEquals(LINES, content(file));
    }

    @Test
    void removeLinesKeepsCrlf() throws Exception
    {
        IFile file = createJava("Lines", LINES.replace("\n", "\r\n"));
        service.removeLines(PROJECT, path(file), "4,8");
        assertEquals(lines("package com.example;", "", "public class Lines {", "    // two", "    // three", "    // four",
                "    int keep;", "}").replace("\n", "\r\n"), content(file));
    }

    @Test
    void removeLinesKeepsAMissingFinalNewline() throws Exception
    {
        IFile file = createJava("Lines", LINES.stripTrailing());
        service.removeLines(PROJECT, path(file), "4-9");
        assertEquals("package com.example;\n\npublic class Lines {\n}", content(file));
    }

    @Test
    void removeLinesKeepsTheFileEncoding() throws Exception
    {
        Charset latin1 = StandardCharsets.ISO_8859_1;
        String source = LINES.replace("// one", "// café").replace("// five", "// naïve");
        IFile file = createJava("Lines", source, latin1);
        service.removeLines(PROJECT, path(file), "5-7");
        assertEquals("ISO-8859-1", file.getCharset());
        assertArrayEquals(lines("package com.example;", "", "public class Lines {", "    // café", "    // naïve",
                "    int keep;", "}").getBytes(latin1), bytes(file));
    }
}

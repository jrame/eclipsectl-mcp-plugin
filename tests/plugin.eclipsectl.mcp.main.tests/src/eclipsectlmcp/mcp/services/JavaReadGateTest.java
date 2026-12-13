package eclipsectlmcp.mcp.services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;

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
import eclipsectlmcp.mcp.services.LineRangeRemover.Range;

/** readJava output (structure, real line numbers, className, outline) and the version-bound read gate. */
public class JavaReadGateTest
{
    private static final String PROJECT = "JavaReadGateTestProject";
    private static final String PATH = "src/com/example/Sample.java";
    private static final String ABSOLUTE = "/" + PROJECT + "/" + PATH;
    private final NullProgressMonitor monitor = new NullProgressMonitor();
    private IProject project;
    private SourceEditingService service;

    private static final String SAMPLE = lines("package com.example;", "", "import java.util.List;",
            "import java.util.ArrayList;", "", "/** A sample. */", "public class Sample {", "",
            "    private final List<String> items = new ArrayList<>();", "", "    public Sample(String first) {",
            "        items.add(first);", "    }", "", "    public int size() {", "        return items.size();", "    }", "",
            "    static class Inner {", "        void run(int times, String... names) {", "            System.out.println(times);",
            "        }", "    }", "", "    enum Color { RED, GREEN }", "}");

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

    private IFile createJava(String name, String content) throws Exception
    {
        IFile file = project.getFile("src/com/example/" + name + ".java");
        file.create(new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)), true, monitor);
        file.setCharset("UTF-8", monitor);
        return file;
    }

    private static String content(IFile file) throws Exception
    {
        try (InputStream input = file.getContents(true))
        {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static String version(IFile file) throws Exception
    {
        try (InputStream input = file.getContents(true))
        {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input.readAllBytes())).substring(0, 12);
        }
    }

    /** Line as readJava numbers it: right-aligned number, " |" and the text (no trailing space on empty lines). */
    private static String numbered(int number, int width, String text)
    {
        String prefix = " ".repeat(width - Integer.toString(number).length()) + number + " |";
        return text.isEmpty() ? prefix + "\n" : prefix + " " + text + "\n";
    }

    @Test
    void readShowsImportsStructureAndEveryLineWithItsRealNumber() throws Exception
    {
        IFile file = createJava("Sample", SAMPLE);
        String result = service.readJava(PROJECT, PATH, null);

        assertTrue(result.startsWith("File: " + ABSOLUTE + "\nVersion: " + version(file) + " (26 lines, UTF-8)\n"
                + "Package: com.example\nImports: 2 (lines 3-4)\n"), result);
        for (String expected : List.of("  public class Sample (lines 6-26)\n",
                "    field private final List<String> items (line 9)\n",
                "    constructor public Sample(String first) (lines 11-13)\n", "    method public int size() (lines 15-17)\n",
                "    static class Inner (lines 19-23)\n", "      method void run(int times, String... names) (lines 20-22)\n",
                "    enum Color (line 25)\n", "      constant RED (line 25)\n"))
            assertTrue(result.contains(expected), expected + " in\n" + result);
        String[] source = SAMPLE.split("\n", -1);
        for (int i = 0; i < 26; i++)
            assertTrue(result.contains(numbered(i + 1, 2, source[i])), "line " + (i + 1) + " in\n" + result);
        assertTrue(result.endsWith(numbered(26, 2, "}")), result);
    }

    @Test
    void classNameSelectsAMemberTypeWithTheImportsAndOnlyItsLines() throws Exception
    {
        createJava("Sample", SAMPLE);
        String result = service.readJava(PROJECT, PATH, "Sample.Inner");

        assertTrue(result.contains("Type: com.example.Sample.Inner\n"), result);
        assertTrue(result.contains("\nStructure:\n  static class Inner (lines 19-23)\n"
                + "    method void run(int times, String... names) (lines 20-22)\n\n"), result);
        assertTrue(result.contains(numbered(3, 2, "import java.util.List;") + numbered(4, 2, "import java.util.ArrayList;")
                + "   | ...\n" + numbered(19, 2, "    static class Inner {")), result);
        assertTrue(result.endsWith(numbered(23, 2, "    }")), result);
        assertFalse(result.contains("size()"), result);

        assertEquals(result, service.readJava(PROJECT, PATH, "com.example.Sample$Inner"));
        IllegalArgumentException unknown = assertThrows(IllegalArgumentException.class,
                () -> service.readJava(PROJECT, PATH, "Inner"));
        assertTrue(unknown.getMessage().contains("Types in this file: com.example.Sample, com.example.Sample.Inner, "
                + "com.example.Sample.Color"), unknown.getMessage());
    }

    @Test
    void outlineOmitsTheSourceAndAuthorizesMemberWritesButNotLineRemoval() throws Exception
    {
        IFile file = createJava("Sample", SAMPLE);
        String outline = service.readJava(PROJECT, PATH, null, "outline");
        assertTrue(outline.contains("    method public int size() (lines 15-17)\n"), outline);
        assertTrue(outline.contains("Source omitted (outline mode)"), outline);
        assertFalse(outline.contains(" 1 | package"), outline);

        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> service.removeLines(PROJECT, PATH, "16"));
        assertTrue(refused.getMessage().contains("not shown by the last readJava"), refused.getMessage());
        assertEquals(SAMPLE, content(file));

        String result = service.removeJava(PROJECT, PATH, null, "size");
        assertTrue(result.contains("New version: " + version(file)), result);
        assertThrows(IllegalArgumentException.class, () -> service.readJava(PROJECT, PATH, null, "tiny"));
    }

    @Test
    void removeLinesNeedsTheLinesShownForTheSelectedType() throws Exception
    {
        IFile file = createJava("Sample", SAMPLE);
        service.readJava(PROJECT, PATH, "Sample.Inner");
        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> service.removeLines(PROJECT, PATH, "16"));
        assertTrue(refused.getMessage().contains("showed lines 3-4, 19-23"), refused.getMessage());
        service.removeLines(PROJECT, PATH, "21");
        assertFalse(content(file).contains("println"));
    }

    @Test
    void crlfLineNumbersMatchRemoveLines() throws Exception
    {
        String source = lines("package com.example;", "", "public class Lines {", "    // one", "    // two", "    int keep;", "}")
                .replace("\n", "\r\n");
        IFile file = createJava("Lines", source);
        String result = service.readJava(PROJECT, "src/com/example/Lines.java", null);
        assertTrue(result.contains("5 |     // two\n6 |     int keep;\n"), result);
        assertFalse(result.contains("\r"), result);
        service.removeLines(PROJECT, "src/com/example/Lines.java", "5");
        assertEquals(source.replace("    // two\r\n", ""), content(file));
    }

    @Test
    void aReadIsRefusedOnceTheFileChanged() throws Exception
    {
        IFile file = createJava("Sample", SAMPLE);
        service.readJava(PROJECT, PATH, null);
        String changed = SAMPLE.replace("return items.size();", "return 0;");
        file.setContents(new ByteArrayInputStream(changed.getBytes(StandardCharsets.UTF_8)), IResource.KEEP_HISTORY, monitor);

        IllegalStateException stale = assertThrows(IllegalStateException.class,
                () -> service.writeJava(PROJECT, PATH, null, "public int twice() {\n    return 2;\n}"));
        assertTrue(stale.getMessage().contains("changed since the last readJava"), stale.getMessage());
        assertTrue(stale.getMessage().contains("current version " + version(file)), stale.getMessage());
        assertEquals(changed, content(file));

        service.readJava(PROJECT, PATH, null);
        assertTrue(service.writeJava(PROJECT, PATH, null, "public int twice() {\n    return 2;\n}").startsWith("Success"));
    }

    @Test
    void relativeAndAbsolutePathsShareOneRead() throws Exception
    {
        createJava("Sample", SAMPLE);
        service.readJava(PROJECT, PATH, null);
        assertTrue(service.writeJava(null, ABSOLUTE, null, "public int one() {\n    return 1;\n}").startsWith("Success"));

        assertEquals("Gate reset for file: " + ABSOLUTE + " (read record cleared).", service.resetReadGate(null, ABSOLUTE));
        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> service.writeJava(PROJECT, PATH, null, "public int two() {\n    return 2;\n}"));
        assertTrue(refused.getMessage().contains("readJava"), refused.getMessage());
        assertEquals("Gate reset for file: " + ABSOLUTE + " (it had no read record).", service.resetReadGate(PROJECT, PATH));
    }

    @Test
    void successiveWritesKeepTheReadButLineRemovalNeedsANewRead() throws Exception
    {
        IFile file = createJava("Sample", SAMPLE);
        service.readJava(PROJECT, PATH, null);
        service.writeJava(PROJECT, PATH, null, "public int one() {\n    return 1;\n}");
        service.writeJava(PROJECT, PATH, null, "public int two() {\n    return 2;\n}");
        service.removeJava(PROJECT, PATH, null, "one");
        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> service.removeLines(PROJECT, PATH, "16"));
        assertTrue(refused.getMessage().contains("only the diff of a write"), refused.getMessage());

        String read = service.readJava(PROJECT, PATH, null);
        assertTrue(read.contains("Version: " + version(file)), read);
        service.removeLines(PROJECT, PATH, "6");
        assertFalse(content(file).contains("A sample"));
    }

    @Test
    void aReadOfAMemberTypeDoesNotAuthorizeWritingItsOuterType() throws Exception
    {
        createJava("Sample", SAMPLE);
        service.readJava(PROJECT, PATH, "Sample.Inner");
        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> service.writeJava(PROJECT, PATH, null, "public int one() {\n    return 1;\n}"));
        assertTrue(refused.getMessage().contains("showed com.example.Sample.Inner, not com.example.Sample"),
                refused.getMessage());
        assertTrue(service.writeJava(PROJECT, PATH, "Sample.Inner", "void stop() {\n}").startsWith("Success"));
    }

    @Test
    void expectedVersionReplacesTheGateAndRejectsAnOldVersion() throws Exception
    {
        IFile file = createJava("Sample", SAMPLE);
        String first = version(file);
        String result = service.writeJava(PROJECT, PATH, null, "public int one() {\n    return 1;\n}", first);
        assertTrue(result.contains("New version: " + version(file)), result);

        IllegalStateException stale = assertThrows(IllegalStateException.class,
                () -> service.removeJava(PROJECT, PATH, null, "one", first));
        assertTrue(stale.getMessage().contains("is at version " + version(file) + ", not " + first), stale.getMessage());
        // A token-checked write does not record a read for other clients.
        assertThrows(IllegalStateException.class, () -> service.removeJava(PROJECT, PATH, null, "one"));
        service.removeLines(PROJECT, PATH, "6", version(file).toUpperCase());
        assertFalse(content(file).contains("A sample"));
    }

    @Test
    void theGateIsBoundedAndChecksShownLines() throws Exception
    {
        JavaReadGate gate = new JavaReadGate();
        for (int i = 0; i < JavaReadGate.MAX_ENTRIES + 50; i++)
            gate.recordRead(project.getFile("F" + i + ".java"), new byte[32], null, List.of());
        assertEquals(JavaReadGate.MAX_ENTRIES, gate.size());
        assertFalse(gate.reset("/" + PROJECT + "/F0.java"));
        assertTrue(gate.reset("/" + PROJECT + "/F" + (JavaReadGate.MAX_ENTRIES + 49) + ".java"));

        IFile file = project.getFile("F.java");
        JavaReadGate.Read read = new JavaReadGate.Read(new byte[32], null, List.of(new Range(3, 4), new Range(5, 9),
                new Range(19, 23)));
        JavaReadGate.requireLines(read, file, List.of(new Range(3, 9), new Range(20, 20)));
        assertThrows(IllegalStateException.class, () -> JavaReadGate.requireLines(read, file, List.of(new Range(9, 10))));
        assertThrows(IllegalStateException.class, () -> JavaReadGate.requireLines(read, file, List.of(new Range(1, 1))));
    }
}

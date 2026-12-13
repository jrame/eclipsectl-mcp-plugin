package eclipsectlmcp.mcp.services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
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

/** writeJava end to end: exact file contents after each call, overloads, refusals and the returned diff. */
public class JavaMemberWriteTest
{
    private static final String PROJECT = "JavaMemberWriteTestProject";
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
        // No editors: writeJava only needs the file and its compilation unit.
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
        return file;
    }

    private String write(IFile file, String className, String newSource)
    {
        String path = file.getProjectRelativePath().toString();
        service.readJava(PROJECT, path, className);
        return service.writeJava(PROJECT, path, className, newSource);
    }

    private static String content(IFile file) throws Exception
    {
        try (InputStream input = file.getContents(true))
        {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static final String STORE = lines("package com.example;", "", "public class Store {", "",
            "    public void save(int value) {", "        System.out.println(value);", "    }", "}");

    @Test
    void addingAnOverloadOfTheSameArityKeepsTheExistingMethod() throws Exception
    {
        IFile file = createJava("Store", STORE);
        String result = write(file, null, "public void save(String value) {\n    System.out.println(value.trim());\n}");

        assertEquals(lines("package com.example;", "", "public class Store {", "", "    public void save(int value) {",
                "        System.out.println(value);", "    }", "", "    public void save(String value) {",
                "        System.out.println(value.trim());", "    }", "}"), content(file));
        assertTrue(result.startsWith("Success in com.example.Store:\nAdded method 'save(String)'\n"), result);
        // The diff promised by the tool contract.
        assertTrue(result.contains("\nDiff:\n--- /" + PROJECT + "/src/com/example/Store.java\n+++ /" + PROJECT
                + "/src/com/example/Store.java\n@@ "), result);
        assertTrue(result.contains("\n+    public void save(String value) {\n+        System.out.println(value.trim());\n"),
                result);
        assertEquals(1, file.getHistory(monitor).length, "the merge and the imports must be written at once");
    }

    @Test
    void replacingOneOverloadLeavesTheOtherUntouched() throws Exception
    {
        IFile file = createJava("Store", lines("package com.example;", "", "public class Store {", "",
                "    public void save(int value) {", "    }", "", "    public void save(String value) {", "    }", "}"));
        String result = write(file, null, "public void save(String value) {\n    value.trim();\n}");

        assertEquals(lines("package com.example;", "", "public class Store {", "", "    public void save(int value) {",
                "    }", "", "    public void save(String value) {", "        value.trim();", "    }", "}"), content(file));
        assertTrue(result.contains("Replaced method 'save(String)'"), result);
    }

    @Test
    void genericParametersMatchOnTheirErasure() throws Exception
    {
        IFile file = createJava("Generic", lines("package com.example;", "", "import java.util.List;", "",
                "public class Generic<T extends Number> {", "", "    public void put(List<String> items) {", "    }", "",
                "    public <E> void accept(E value) {", "    }", "", "    public void take(T value) {", "    }", "}"));
        String result = write(file, null, lines("public void put(List<Integer> items) {", "    items.clear();", "}", "",
                "public void accept(Object value) {", "    value.hashCode();", "}", "",
                "public void take(Number value) {", "    value.intValue();", "}", "", "public void take(Integer value) {",
                "}"));

        assertEquals(lines("package com.example;", "", "import java.util.List;", "",
                "public class Generic<T extends Number> {", "", "    public void put(List<Integer> items) {",
                "        items.clear();", "    }", "", "    public void accept(Object value) {", "        value.hashCode();",
                "    }", "", "    public void take(Number value) {", "        value.intValue();", "    }", "",
                "    public void take(Integer value) {", "    }", "}"), content(file));
        assertTrue(result.contains("Replaced method 'put(List<Integer>)'\nReplaced method 'accept(Object)'\n"
                + "Replaced method 'take(Number)'\nAdded method 'take(Integer)'\n"), result);
    }

    @Test
    void varargsAndArrayDimensionsAreEquivalent() throws Exception
    {
        IFile file = createJava("Varargs", lines("package com.example;", "", "public class Varargs {", "",
                "    public void log(String... parts) {", "    }", "", "    public void grid(int[][] cells) {", "    }", "}"));
        write(file, null, lines("public void log(String[] parts) {", "    parts.clone();", "}",
                "public void grid(int[] cells[]) {", "}", "public void log(String part) {", "}"));

        assertEquals(lines("package com.example;", "", "public class Varargs {", "", "    public void log(String[] parts) {",
                "        parts.clone();", "    }", "", "    public void grid(int[] cells[]) {", "    }", "",
                "    public void log(String part) {", "    }", "}"), content(file));
    }

    @Test
    void ambiguousOverloadIsRefusedWithoutWriting() throws Exception
    {
        String original = lines("package com.example;", "", "public class Lists {", "",
                "    public void open(java.util.List<?> items) {", "    }", "", "    public void open(java.awt.List items) {",
                "    }", "}");
        IFile file = createJava("Lists", original);

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> write(file, null, "public void extra() {\n}\n\npublic void open(List items) {\n}"));
        assertTrue(error.getMessage().contains("matches several declarations"), error.getMessage());
        assertTrue(error.getMessage().contains("No changes were written"), error.getMessage());
        assertEquals(original, content(file));
        assertEquals(0, file.getHistory(monitor).length);
    }

    @Test
    void invalidNewSourceIsRefusedWithoutWriting() throws Exception
    {
        IFile file = createJava("Store", STORE);
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> write(file, null, "public void ok() {\n}\n\npublic void broken( {\n}"));
        assertTrue(error.getMessage().contains("not valid Java member source"), error.getMessage());
        assertEquals(STORE, content(file));
    }

    @Test
    void replacingOneVariableSplitsAMultiVariableField() throws Exception
    {
        IFile file = createJava("Fields", lines("package com.example;", "", "public class Fields {", "",
                "    private int a = 1, b = 2;", "", "    private String name;", "}"));
        String result = write(file, null, "private long a = 5L;");

        assertEquals(lines("package com.example;", "", "public class Fields {", "", "    private int b = 2;",
                "    private long a = 5L;", "", "    private String name;", "}"), content(file));
        assertTrue(result.contains("Replaced field 'a'"), result);
    }

    @Test
    void innerClassMembersAreMergedByTargetAndByDeclaration() throws Exception
    {
        IFile file = createJava("Outer", lines("package com.example;", "", "public class Outer {", "",
                "    public void save(int value) {", "    }", "", "    static class Inner {", "",
                "        void save(int value) {", "        }", "    }", "}"));
        write(file, "Outer.Inner", "void save(long value) {\n}");
        String result = write(file, null, "static class Inner {\n    void save(int value) {\n        value++;\n    }\n}");

        assertEquals(lines("package com.example;", "", "public class Outer {", "", "    public void save(int value) {",
                "    }", "", "    static class Inner {", "", "        void save(int value) {", "            value++;",
                "        }", "", "        void save(long value) {", "        }", "    }", "}"), content(file));
        assertTrue(result.contains("Replaced method 'Inner.save(int)'"), result);
    }

    @Test
    void headerWithBracesInJavadocAndAnnotationsIsReplaced() throws Exception
    {
        IFile file = createJava("Annotated", lines("package com.example;", "", "/**",
                " * Uses {@link Object} and {@code a { b }}.", " */", "@SuppressWarnings({ \"unused\" })",
                "public class Annotated {", "", "    private int count;", "}"));
        String result = write(file, null, lines("/**", " * Now uses {@link String}.", " */",
                "@SuppressWarnings({ \"rawtypes\", \"unused\" })", "public class Annotated implements Runnable {", "",
                "    public void run() {", "    }", "}"));

        assertEquals(lines("package com.example;", "", "/**", " * Now uses {@link String}.", " */",
                "@SuppressWarnings({ \"rawtypes\", \"unused\" })", "public class Annotated implements Runnable {", "",
                "    private int count;", "", "    public void run() {", "    }", "}"), content(file));
        assertTrue(result.contains("Updated header of 'Annotated'\nAdded method 'run()'\n"), result);
    }

    @Test
    void importsAreOrganizedInTheSameWrite() throws Exception
    {
        IFile file = createJava("Counter", lines("package com.example;", "", "public class Counter {", "}"));
        write(file, null, "public AtomicInteger counter() {\n    return new AtomicInteger();\n}");

        String text = content(file);
        assertTrue(text.contains("import java.util.concurrent.atomic.AtomicInteger;"), text);
        assertTrue(text.endsWith("public class Counter {\n\tpublic AtomicInteger counter() {\n"
                + "\t\treturn new AtomicInteger();\n\t}\n}\n"), text);
        assertEquals(1, file.getHistory(monitor).length);
    }

    @Test
    void identicalMembersLeaveTheFileUntouched() throws Exception
    {
        IFile file = createJava("Store", STORE);
        String result = write(file, null, "public void save(int value) {\n    System.out.println(value);\n}");

        assertTrue(result.startsWith("No changes in com.example.Store"), result);
        assertTrue(result.contains("Unchanged method 'save(int)'"), result);
        assertEquals(STORE, content(file));
        assertEquals(0, file.getHistory(monitor).length);
    }
}

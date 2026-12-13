package eclipsectlmcp.mcp.services;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.attribute.FileTime;
import java.util.Arrays;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.filebuffers.FileBuffers;
import org.eclipse.core.filebuffers.LocationKind;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.ILog;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.e4.core.contexts.ContextInjectionFactory;
import org.eclipse.e4.core.contexts.EclipseContextFactory;
import org.eclipse.e4.core.contexts.IEclipseContext;
import org.eclipse.e4.ui.di.UISynchronize;
import org.eclipse.jdt.core.IClasspathEntry;
import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.launching.JavaRuntime;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.ide.IDE;
import org.eclipse.ui.texteditor.ITextEditor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import eclipsectlmcp.Activator;
import eclipsectlmcp.mcp.ToolExecution;

/** Conflicts, unsaved editors/buffers/working copies, concurrent changes, local history and encodings. */
public class SafeFileWriterTest
{
    private static final String PROJECT = "SafeFileWriterTestProject";
    private final NullProgressMonitor monitor = new NullProgressMonitor();
    private final SafeFileWriter writer = new SafeFileWriter();
    private IProject project;
    private IEclipseContext context;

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
        IJavaProject javaProject = JavaCore.create(project);
        javaProject.setRawClasspath(new IClasspathEntry[] { JavaCore.newSourceEntry(src.getFullPath()),
                JavaRuntime.getDefaultJREContainerEntry() }, project.getFullPath().append("bin"), monitor);
        context = EclipseContextFactory.create();
        context.set(ILog.class, Activator.getDefault().getLog());
        context.set(UISynchronize.class, new DisplaySynchronize());
    }

    @AfterEach
    void deleteProject() throws Exception
    {
        ui(() -> {
            page().closeAllEditors(false);
            return null;
        });
        project.delete(IResource.FORCE | IResource.ALWAYS_DELETE_PROJECT_CONTENT, monitor);
        context.dispose();
    }

    @Test
    void writeRejectsConcurrentWorkspaceChangeAfterCapture() throws Exception
    {
        IFile file = create("src/race.txt", "original");
        FileSnapshot snapshot = writer.capture(file);
        file.setContents(new ByteArrayInputStream("concurrent".getBytes()), IResource.KEEP_HISTORY, monitor);
        var error = assertThrows(IllegalStateException.class, () -> writer.write(snapshot, "mine"));
        assertTrue(error.getMessage().contains("changed since it was read"), error.getMessage());
        assertEquals("concurrent", read(file));
    }

    @Test
    void writeRejectsExternalChangeRefreshedAfterCapture() throws Exception
    {
        IFile file = create("src/external.txt", "original");
        FileSnapshot snapshot = writer.capture(file);
        var disk = file.getLocation().toFile().toPath();
        Files.writeString(disk, "external");
        Files.setLastModifiedTime(disk, FileTime.fromMillis(file.getLocalTimeStamp() + 2000));
        file.refreshLocal(IResource.DEPTH_ZERO, monitor);
        assertThrows(IllegalStateException.class, () -> writer.write(snapshot, "mine"));
        assertEquals("external", Files.readString(disk));
    }

    @Test
    void captureRejectsUnrefreshedExternalChange() throws Exception
    {
        IFile file = create("src/unrefreshed.txt", "original");
        var disk = file.getLocation().toFile().toPath();
        // Keep background auto-refresh from synchronizing away the conflict under test.
        Job.getJobManager().beginRule(file, monitor);
        try
        {
            Files.writeString(disk, "external");
            Files.setLastModifiedTime(disk, FileTime.fromMillis(file.getLocalTimeStamp() + 2000));
            assertFalse(file.isSynchronized(IResource.DEPTH_ZERO));
            var error = assertThrows(IllegalStateException.class, () -> writer.capture(file));
            assertTrue(error.getMessage().contains("external changes"), error.getMessage());
            assertEquals("external", Files.readString(disk));
        }
        finally
        {
            Job.getJobManager().endRule(file);
        }
    }

    @Test
    void writeRejectsBufferDirtiedAfterCaptureAndKeepsTyping() throws Exception
    {
        IFile file = create("src/buffer.txt", "original");
        FileSnapshot snapshot = writer.capture(file);
        var manager = FileBuffers.getTextFileBufferManager();
        manager.connect(file.getFullPath(), LocationKind.IFILE, monitor);
        try
        {
            var buffer = manager.getTextFileBuffer(file.getFullPath(), LocationKind.IFILE);
            buffer.getDocument().set("unsaved typing");
            var error = assertThrows(IllegalStateException.class, () -> writer.write(snapshot, "mine"));
            assertTrue(error.getMessage().contains("unsaved"), error.getMessage());
            assertEquals("unsaved typing", buffer.getDocument().get());
            assertEquals("original", read(file));
        }
        finally
        {
            manager.disconnect(file.getFullPath(), LocationKind.IFILE, monitor);
        }
    }

    @Test
    void dirtyEditorIsRefusedAndCleanEditorIsReloaded() throws Exception
    {
        IFile file = create("src/editor.txt", "original");
        IEditorPart editor = ui(() -> IDE.openEditor(page(), file, "org.eclipse.ui.DefaultTextEditor"));
        FileSnapshot snapshot = writer.capture(file);
        writer.write(snapshot, "written");
        assertEquals("written", ui(() -> document(editor)));

        ui(() -> {
            ((ITextEditor) editor).getDocumentProvider().getDocument(editor.getEditorInput()).set("typing");
            return null;
        });
        assertTrue(ui(editor::isDirty));
        assertThrows(IllegalStateException.class, () -> writer.capture(file));
        var service = ContextInjectionFactory.make(FileTextEditService.class, context);
        assertThrows(IllegalStateException.class, () -> service.replaceFileContent(PROJECT, "src/editor.txt", "x"));
        assertThrows(IllegalStateException.class, () -> writer.delete(snapshot));
        assertEquals("typing", ui(() -> document(editor)));
        assertEquals("written", read(file));
        assertTrue(file.exists());
    }

    @Test
    void writesKeepLocalHistoryAndUndoRestoresExactBytes() throws Exception
    {
        IFile file = create("src/history.txt", "first\r\n");
        var service = ContextInjectionFactory.make(FileTextEditService.class, context);
        service.replaceFileContent(PROJECT, "src/history.txt", "second\r\n");
        var history = file.getHistory(monitor);
        assertTrue(history.length > 0, "Writes must keep local history");
        try (var input = history[0].getContents())
        {
            assertEquals("first\r\n", new String(input.readAllBytes(), StandardCharsets.UTF_8));
        }
        var utility = ContextInjectionFactory.make(FileUtilityService.class, context);
        utility.undoEdit(PROJECT, "src/history.txt");
        assertEquals("first\r\n", read(file));
        // The undone content is itself kept, so the undo can be undone.
        try (var input = file.getHistory(monitor)[0].getContents())
        {
            assertEquals("second\r\n", new String(input.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    @Test
    void preservesUtf8BomAndLineEndings() throws Exception
    {
        IFile file = project.getFile("src/bom.txt");
        byte[] bom = { (byte) 0xEF, (byte) 0xBB, (byte) 0xBF };
        file.create(new ByteArrayInputStream(concat(bom, "alpha\r\nbeta\r\n".getBytes(StandardCharsets.UTF_8))), true,
                monitor);
        file.setCharset("UTF-8", monitor);
        FileSnapshot snapshot = writer.capture(file);
        assertTrue(snapshot.hasBom());
        assertEquals("alpha\r\nbeta\r\n", snapshot.text());
        var service = ContextInjectionFactory.make(FileTextEditService.class, context);
        service.replaceStringInFile(PROJECT, "src/bom.txt", "beta", "gamma", null, null);
        assertArrayEquals(concat(bom, "alpha\r\ngamma\r\n".getBytes(StandardCharsets.UTF_8)), bytes(file));
    }

    @Test
    void preservesCharsetAndRefusesUnencodableText() throws Exception
    {
        IFile file = project.getFile("src/latin1.txt");
        file.create(new ByteArrayInputStream("café".getBytes(StandardCharsets.ISO_8859_1)), true, monitor);
        file.setCharset("ISO-8859-1", monitor);
        writer.write(writer.capture(file), "café crème");
        assertArrayEquals("café crème".getBytes(StandardCharsets.ISO_8859_1), bytes(file));
        FileSnapshot snapshot = writer.capture(file);
        assertThrows(IllegalStateException.class, () -> writer.write(snapshot, "中文"));
        assertArrayEquals("café crème".getBytes(StandardCharsets.ISO_8859_1), bytes(file));
    }

    @Test
    void refusesTextEditsOfBytesInvalidForTheCharset() throws Exception
    {
        IFile file = project.getFile("src/invalid.txt");
        file.create(new ByteArrayInputStream(new byte[] { 'a', (byte) 0xC3, '(' }), true, monitor);
        file.setCharset("UTF-8", monitor);
        assertThrows(IllegalStateException.class, () -> writer.capture(file));
        assertNotNull(writer.captureVersion(file));
    }

    @Test
    void deleteRefusesDirtyBufferAndKeepsHistory() throws Exception
    {
        IFile file = create("src/delete.txt", "keep me");
        var manager = FileBuffers.getTextFileBufferManager();
        manager.connect(file.getFullPath(), LocationKind.IFILE, monitor);
        try
        {
            manager.getTextFileBuffer(file.getFullPath(), LocationKind.IFILE).getDocument().set("typing");
            assertThrows(IllegalStateException.class, () -> writer.delete(writer.captureVersion(file)));
            assertTrue(file.exists());
        }
        finally
        {
            manager.disconnect(file.getFullPath(), LocationKind.IFILE, monitor);
        }
        writer.delete(writer.captureVersion(file));
        assertFalse(file.exists());
        IFile[] deleted = project.findDeletedMembersWithHistory(IResource.DEPTH_INFINITE, monitor);
        assertTrue(Arrays.asList(deleted).contains(file), "Deleted file must remain in local history");
    }

    @Test
    void createNeverOverwritesUnrefreshedDiskFile() throws Exception
    {
        IFile file = project.getFile("src/ondisk.txt");
        var disk = project.getLocation().append("src/ondisk.txt").toFile().toPath();
        Files.writeString(disk, "disk content");
        assertFalse(file.exists());
        assertThrows(IllegalStateException.class, () -> writer.create(file, "new", "UTF-8"));
        assertEquals("disk content", Files.readString(disk));
    }

    @Test
    void javaEditsUsePrivateWorkingCopyAndLeaveNoPartialChange() throws Exception
    {
        IFile file = create("src/Sample.java", "public class Sample {\n}\n");
        var unit = (ICompilationUnit) JavaCore.create(file);
        FileSnapshot snapshot = writer.capture(file);
        assertThrows(IllegalStateException.class, () -> writer.editJava(snapshot, copy -> {
            copy.getTypes()[0].createField("int value;", null, false, monitor);
            throw new IllegalStateException("edit failed");
        }));
        assertFalse(unit.isWorkingCopy());
        assertEquals("public class Sample {\n}\n", read(file));

        var edit = writer.editJava(snapshot, copy -> copy.getTypes()[0].createField("int value;", null, false, monitor));
        assertEquals("public class Sample {\n}\n", read(file), "editJava itself must not write");
        assertTrue(writer.write(snapshot, edit.source()));
        assertTrue(read(file).contains("int value;"));
        assertFalse(unit.isWorkingCopy());
    }

    @Test
    void unsavedJavaWorkingCopyIsRefusedByJavaServices() throws Exception
    {
        IFile file = create("src/Pojo.java", "public class Pojo {\n    private int value;\n}\n");
        var unit = (ICompilationUnit) JavaCore.create(file);
        unit.becomeWorkingCopy(monitor);
        try
        {
            unit.getBuffer().setContents(unit.getSource() + "// working copy\n");
            assertTrue(unit.hasUnsavedChanges());
            assertThrows(IllegalStateException.class, () -> writer.capture(file));
            var formatting = ContextInjectionFactory.make(CodeFormattingService.class, context);
            assertThrows(RuntimeException.class, () -> formatting.formatFile(PROJECT, "src/Pojo.java"));
            var generation = ContextInjectionFactory.make(CodeGenerationService.class, context);
            var result = ToolExecution.capture(() -> generation.generateGettersSetters(PROJECT, "src/Pojo.java", null,
                    null, true, true, null));
            assertTrue(result.isError(), String.valueOf(result.value()));
            assertTrue(unit.getSource().contains("// working copy"));
            assertEquals("public class Pojo {\n    private int value;\n}\n", read(file));
        }
        finally
        {
            unit.discardWorkingCopy();
        }
        var generation = ContextInjectionFactory.make(CodeGenerationService.class, context);
        generation.generateGettersSetters(PROJECT, "src/Pojo.java", null, null, true, false, null);
        assertTrue(read(file).contains("getValue"));
        assertTrue(file.getHistory(monitor).length > 0, "Generated code must keep local history");
    }

    private IFile create(String path, String content) throws Exception
    {
        IFile file = project.getFile(path);
        file.create(new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)), true, monitor);
        file.setCharset("UTF-8", monitor);
        return file;
    }

    private static String read(IFile file) throws Exception
    {
        return new String(bytes(file), StandardCharsets.UTF_8);
    }

    private static byte[] bytes(IFile file) throws Exception
    {
        try (var input = file.getContents(true))
        {
            return input.readAllBytes();
        }
    }

    private static byte[] concat(byte[] first, byte[] second)
    {
        byte[] result = Arrays.copyOf(first, first.length + second.length);
        System.arraycopy(second, 0, result, first.length, second.length);
        return result;
    }

    private static IWorkbenchPage page()
    {
        var window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
        return (window != null ? window : PlatformUI.getWorkbench().getWorkbenchWindows()[0]).getActivePage();
    }

    private static String document(IEditorPart editor)
    {
        return ((ITextEditor) editor).getDocumentProvider().getDocument(editor.getEditorInput()).get();
    }

    private static <T> T ui(Callable<T> action) throws Exception
    {
        AtomicReference<T> result = new AtomicReference<>();
        AtomicReference<Exception> failure = new AtomicReference<>();
        Display.getDefault().syncExec(() -> {
            try
            {
                result.set(action.call());
            }
            catch (Exception e)
            {
                failure.set(e);
            }
        });
        if (failure.get() != null)
            throw failure.get();
        return result.get();
    }

    /** Real UI-thread synchronizer: editor checks must see the workbench as in production. */
    private static final class DisplaySynchronize extends UISynchronize
    {
        @Override
        public void syncExec(Runnable runnable)
        {
            Display.getDefault().syncExec(runnable);
        }

        @Override
        public void asyncExec(Runnable runnable)
        {
            Display.getDefault().asyncExec(runnable);
        }

        @Override
        protected boolean isUIThread(Thread thread)
        {
            return Display.getDefault().getThread() == thread;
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
    }
}

package eclipsectlmcp.mcp.services;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.attribute.FileTime;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.core.filebuffers.FileBuffers;
import org.eclipse.core.filebuffers.LocationKind;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourceAttributes;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.ILog;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.e4.core.contexts.ContextInjectionFactory;
import org.eclipse.e4.core.contexts.EclipseContextFactory;
import org.eclipse.e4.core.contexts.IEclipseContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import eclipsectlmcp.Activator;
import eclipsectlmcp.mcp.ToolExecution;

/** Multi-file replacement, project scope, derived resources, refusals, previews, stale previews, partial failures. */
public class SearchReplaceServiceTest
{
    private static final String A = "SearchReplaceTestA";
    private static final String B = "SearchReplaceTestB";
    private static final byte[] UTF8_BOM = { (byte) 0xEF, (byte) 0xBB, (byte) 0xBF };
    private final NullProgressMonitor monitor = new NullProgressMonitor();
    private IProject projectA;
    private IProject projectB;
    private IEclipseContext context;
    private SearchReplaceService service;
    /** Unique per test so files of other test projects never match. */
    private String token;

    @BeforeEach
    void createProjects() throws Exception
    {
        projectA = project(A);
        projectB = project(B);
        context = EclipseContextFactory.create();
        context.set(ILog.class, Activator.getDefault().getLog());
        service = ContextInjectionFactory.make(SearchReplaceService.class, context);
        token = "Tok" + UUID.randomUUID().toString().replace("-", "");
    }

    @AfterEach
    void deleteProjects() throws Exception
    {
        for (IProject project : new IProject[] { projectA, projectB })
            project.delete(IResource.FORCE | IResource.ALWAYS_DELETE_PROJECT_CONTENT, monitor);
        context.dispose();
    }

    @Test
    void replacesInSeveralFilesKeepingEncodingBomLineEndingsAndHistory() throws Exception
    {
        IFile bom = create(projectA, "bom.txt", concat(UTF8_BOM, ("x " + token + "\r\n" + token + " y\r\n").getBytes(
                StandardCharsets.UTF_8)), "UTF-8");
        IFile latin = create(projectA, "latin.txt", ("é " + token + "\nfin").getBytes(StandardCharsets.ISO_8859_1),
                "ISO-8859-1");
        IFile other = create(projectA, "other.txt", "nothing here\n".getBytes(StandardCharsets.UTF_8), "UTF-8");

        var result = run(token, "NEW", null, A, null, null);

        assertFalse(result.isError(), text(result));
        assertTrue(text(result).startsWith("Modified 2 files (3 matches, 3 replacements):"), text(result));
        assertTrue(text(result).contains(A + "/bom.txt - 2 matches, 2 replacements"), text(result));
        assertTrue(text(result).contains(A + "/latin.txt - 1 matches, 1 replacements"), text(result));
        assertArrayEquals(concat(UTF8_BOM, "x NEW\r\nNEW y\r\n".getBytes(StandardCharsets.UTF_8)), bytes(bom));
        assertArrayEquals("é NEW\nfin".getBytes(StandardCharsets.ISO_8859_1), bytes(latin));
        assertEquals("nothing here\n", new String(bytes(other), StandardCharsets.UTF_8));
        assertTrue(bom.getHistory(monitor).length > 0, "local history must keep the previous content");
        assertTrue(latin.getHistory(monitor).length > 0, "local history must keep the previous content");
    }

    @Test
    void projectNameLimitsTheScope() throws Exception
    {
        IFile inA = create(projectA, "a.txt", token);
        IFile inB = create(projectB, "b.txt", token);

        var scoped = run(token, "NEW", "*.txt", A, null, null);
        assertFalse(scoped.isError(), text(scoped));
        assertEquals("NEW", read(inA));
        assertEquals(token, read(inB));

        var unknown = run(token, "NEW", null, "NoSuchProject" + token, null, null);
        assertTrue(unknown.isError());
        assertTrue(text(unknown).contains("does not exist"), text(unknown));

        var everywhere = run(token, "ALL", null, null, null, null);
        assertFalse(everywhere.isError(), text(everywhere));
        assertEquals("ALL", read(inB));
    }

    @Test
    void derivedResourcesAreReportedButNeverModified() throws Exception
    {
        IFolder generated = projectA.getFolder("generated");
        generated.create(true, true, monitor);
        generated.setDerived(true, monitor);
        IFile derived = create(projectA, "generated/copy.txt", token);
        IFile source = create(projectA, "source.txt", token);

        var result = run(token, "NEW", null, A, null, null);

        assertFalse(result.isError(), text(result));
        assertEquals("NEW", read(source));
        assertEquals(token, read(derived));
        assertTrue(text(result).contains("Skipped derived resources"), text(result));
        assertTrue(text(result).contains(A + "/generated/copy.txt - 1 matches"), text(result));
    }

    @Test
    void unsavedBufferRefusesTheWholeCall() throws Exception
    {
        IFile clean = create(projectA, "clean.txt", token);
        IFile dirty = create(projectA, "dirty.txt", token);
        var manager = FileBuffers.getTextFileBufferManager();
        manager.connect(dirty.getFullPath(), LocationKind.IFILE, monitor);
        try
        {
            manager.getTextFileBuffer(dirty.getFullPath(), LocationKind.IFILE).getDocument()
                    .set(token + " unsaved typing");

            var result = run(token, "NEW", null, A, null, null);

            assertTrue(result.isError(), text(result));
            assertTrue(text(result).contains("No files were changed"), text(result));
            assertTrue(text(result).contains(A + "/dirty.txt - "), text(result));
            assertTrue(text(result).contains("Ready but not written:\n" + A + "/clean.txt"), text(result));
            assertEquals(token, read(clean));
            assertEquals(token, read(dirty));
        }
        finally
        {
            manager.disconnect(dirty.getFullPath(), LocationKind.IFILE, monitor);
        }
    }

    @Test
    void unencodableReplacementRefusesTheWholeCall() throws Exception
    {
        IFile utf8 = create(projectA, "utf8.txt", token);
        IFile latin = create(projectA, "latin.txt", token.getBytes(StandardCharsets.ISO_8859_1), "ISO-8859-1");

        var result = run(token, "€", null, A, null, null);

        assertTrue(result.isError(), text(result));
        assertTrue(text(result).contains("cannot be encoded in ISO-8859-1"), text(result));
        assertEquals(token, read(utf8));
        assertArrayEquals(token.getBytes(StandardCharsets.ISO_8859_1), bytes(latin));
    }

    @Test
    void previewWritesNothingAndItsIdAppliesExactlyOnce() throws Exception
    {
        IFile first = create(projectA, "first.txt", "x " + token + "\n");
        IFile second = create(projectA, "second.txt", token + token);

        var preview = run(token, "NEW", "*.txt", A, true, null);

        assertFalse(preview.isError(), text(preview));
        assertTrue(text(preview).startsWith("Preview: 2 files would be modified (3 matches, 3 replacements)."),
                text(preview));
        assertTrue(text(preview).contains("-x " + token), text(preview));
        assertTrue(text(preview).contains("+x NEW"), text(preview));
        assertEquals("x " + token + "\n", read(first));
        assertEquals(token + token, read(second));
        assertEquals(1, service.previewCount());

        String id = previewId(preview);
        var applied = run(token, "NEW", "*.txt", A, null, id);
        assertFalse(applied.isError(), text(applied));
        assertTrue(text(applied).contains("Applied preview " + id + " exactly as previewed."), text(applied));
        assertTrue(text(applied).contains("Modified 2 files (3 matches, 3 replacements)"), text(applied));
        assertEquals("x NEW\n", read(first));
        assertEquals("NEWNEW", read(second));

        var reused = run(token, "NEW", "*.txt", A, null, id);
        assertTrue(reused.isError());
        assertTrue(text(reused).contains("already used"), text(reused));
    }

    @Test
    void previewIdWithDifferentArgumentsIsRefusedAndKept() throws Exception
    {
        IFile file = create(projectA, "file.txt", token);
        String id = previewId(run(token, "NEW", null, A, true, null));

        var mismatch = run(token, "OTHER", null, A, null, id);
        assertTrue(mismatch.isError());
        assertTrue(text(mismatch).contains("different arguments"), text(mismatch));
        assertEquals(token, read(file));
        assertEquals(1, service.previewCount());

        var both = run(token, "NEW", null, A, true, id);
        assertTrue(both.isError());

        assertFalse(run(token, "NEW", null, A, null, id).isError());
        assertEquals("NEW", read(file));
    }

    @Test
    void previewIsStaleAfterAWorkspaceChangeAndNothingIsWritten() throws Exception
    {
        IFile untouched = create(projectA, "a.txt", token);
        IFile changed = create(projectA, "b.txt", token);
        String id = previewId(run(token, "NEW", null, A, true, null));

        changed.setContents(new ByteArrayInputStream((token + " edited").getBytes(StandardCharsets.UTF_8)),
                IResource.KEEP_HISTORY, monitor);
        var result = run(token, "NEW", null, A, null, id);

        assertTrue(result.isError(), text(result));
        assertTrue(text(result).contains("is stale"), text(result));
        assertTrue(text(result).contains(A + "/b.txt - changed since the preview."), text(result));
        assertEquals(token, read(untouched));
        assertEquals(token + " edited", read(changed));
    }

    @Test
    void previewIsStaleAfterAnExternalDiskChange() throws Exception
    {
        IFile file = create(projectA, "external.txt", token);
        String id = previewId(run(token, "NEW", null, A, true, null));

        var disk = file.getLocation().toFile().toPath();
        Files.writeString(disk, token + " external");
        Files.setLastModifiedTime(disk, FileTime.fromMillis(file.getLocalTimeStamp() + 2000));
        file.refreshLocal(IResource.DEPTH_ZERO, monitor);
        var result = run(token, "NEW", null, A, null, id);

        assertTrue(result.isError(), text(result));
        assertTrue(text(result).contains("is stale"), text(result));
        assertEquals(token + " external", Files.readString(disk));
    }

    @Test
    void writeFailureIsReportedAsPartialFailure() throws Exception
    {
        IFile first = create(projectA, "a.txt", token);
        IFile locked = create(projectA, "b.txt", token);
        String id = previewId(run(token, "NEW", null, A, true, null));

        setReadOnly(locked, true);
        try
        {
            var result = run(token, "NEW", null, A, null, id);

            assertTrue(result.isError(), text(result));
            String report = text(result);
            assertTrue(report.contains("partially applied: 1 of 2 files modified, 1 failed"), report);
            assertTrue(report.contains("Failed (not modified):\n" + A + "/b.txt - "), report);
            assertEquals("NEW", read(first));
            assertEquals(token, read(locked));
        }
        finally
        {
            setReadOnly(locked, false);
        }
    }

    @Test
    void readOnlyFileRefusesTheDirectCall() throws Exception
    {
        IFile writable = create(projectA, "a.txt", token);
        IFile locked = create(projectA, "b.txt", token);
        setReadOnly(locked, true);
        try
        {
            var result = run(token, "NEW", null, A, null, null);

            assertTrue(result.isError(), text(result));
            assertTrue(text(result).contains(A + "/b.txt - is read-only"), text(result));
            assertEquals(token, read(writable));
        }
        finally
        {
            setReadOnly(locked, false);
        }
    }

    @Test
    void invalidArgumentsAndMissingMatchesAreReported() throws Exception
    {
        create(projectA, "a.txt", token);
        assertTrue(run("  ", "x", null, A, null, null).isError());
        assertTrue(run(token, token, null, A, null, null).isError());
        assertTrue(run(token, "x", null, A, null, "unknown-id").isError());

        var none = run(token + "Missing", "x", null, A, true, null);
        assertFalse(none.isError(), text(none));
        assertTrue(text(none).startsWith("No files modified"), text(none));
        assertEquals(0, service.previewCount());
    }

    private ToolExecution.Result run(String text, String replacement, String patterns, String project, Boolean preview,
            String previewId) throws Exception
    {
        String[] globs = patterns == null ? null : patterns.split(",");
        return ToolExecution.capture(
                () -> service.searchAndReplace(text, replacement, globs, project, preview, previewId));
    }

    private static String text(ToolExecution.Result result)
    {
        return String.valueOf(result.value());
    }

    private static String previewId(ToolExecution.Result preview)
    {
        Matcher matcher = Pattern.compile("Preview ID: (\\S+)").matcher(text(preview));
        assertTrue(matcher.find(), text(preview));
        return matcher.group(1);
    }

    private IProject project(String name) throws Exception
    {
        IProject project = ResourcesPlugin.getWorkspace().getRoot().getProject(name);
        if (project.exists())
            project.delete(IResource.FORCE | IResource.ALWAYS_DELETE_PROJECT_CONTENT, monitor);
        project.create(monitor);
        project.open(monitor);
        return project;
    }

    private IFile create(IProject project, String path, String content) throws Exception
    {
        return create(project, path, content.getBytes(StandardCharsets.UTF_8), "UTF-8");
    }

    private IFile create(IProject project, String path, byte[] content, String charset) throws Exception
    {
        IFile file = project.getFile(path);
        file.create(new ByteArrayInputStream(content), true, monitor);
        file.setCharset(charset, monitor);
        return file;
    }

    private void setReadOnly(IFile file, boolean readOnly) throws Exception
    {
        ResourceAttributes attributes = file.getResourceAttributes();
        attributes.setReadOnly(readOnly);
        file.setResourceAttributes(attributes);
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
        byte[] result = new byte[first.length + second.length];
        System.arraycopy(first, 0, result, 0, first.length);
        System.arraycopy(second, 0, result, first.length, second.length);
        return result;
    }
}

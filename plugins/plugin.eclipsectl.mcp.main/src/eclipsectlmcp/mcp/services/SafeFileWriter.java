package eclipsectlmcp.mcp.services;

import java.io.ByteArrayInputStream;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IResourceRuleFactory;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.IWorkspaceRunnable;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.jobs.ISchedulingRule;
import org.eclipse.e4.core.di.annotations.Creatable;
import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.core.WorkingCopyOwner;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.PlatformUI;

/**
 * Single entry point for tool writes to workspace files.
 * <ul>
 * <li>{@link #capture} refuses unsaved editors, buffers and JDT working copies, unrefreshed external changes and
 * content that cannot be re-encoded exactly;</li>
 * <li>writes re-check the captured version (stamp, location, charset, SHA-256) under the file's scheduling rule, on
 * the UI thread, so neither a concurrent writer nor user typing can slip in between the check and the write;</li>
 * <li>writes keep local history, never use {@link IResource#FORCE}, preserve charset and BOM, and refuse
 * characters the charset cannot encode;</li>
 * <li>Java edits run on a private working copy discarded in a {@code finally}, so editors never see half-done
 * changes.</li>
 * </ul>
 */
@Creatable
public class SafeFileWriter
{
    /** A JDT edit applied to a private working copy initialised with the snapshot text. */
    @FunctionalInterface
    public interface JavaEdit<T>
    {
        T apply(ICompilationUnit workingCopy) throws Exception;
    }

    /** Source computed on a private working copy and the edit's own result. */
    public record JavaEditResult<T>(String source, T value)
    {
    }

    /** Snapshot of a file whose text may be edited: no unsaved changes, in sync with disk, exactly re-encodable. */
    public FileSnapshot capture(IFile file)
    {
        return capture(file, true);
    }

    /**
     * Snapshot of a file that may be replaced as bytes ({@link #writeBytes}) or deleted: no unsaved changes and in
     * sync with disk; the current bytes need not be valid text.
     */
    public FileSnapshot captureVersion(IFile file)
    {
        return capture(file, false);
    }

    private FileSnapshot capture(IFile file, boolean editText)
    {
        Objects.requireNonNull(file, "file");
        return onUiThread(() -> {
            requireEditable(file);
            UnsavedChangesGuard.requireNoUnsavedChanges(file);
            FileSnapshot snapshot = FileSnapshot.read(file);
            if (editText && !snapshot.exact())
                throw new IllegalStateException("Error: '" + file.getFullPath() + "' is not valid " + snapshot.charset()
                        + " text; editing it would alter bytes. No changes were written.");
            if (editText)
                UnsavedChangesGuard.requireBuffersMatch(file, snapshot.text());
            return snapshot;
        });
    }

    /**
     * Writes new text if the file is still exactly the captured version.
     *
     * @return {@code false} when the text is unchanged and nothing was written
     */
    public boolean write(FileSnapshot snapshot, String newText)
    {
        Objects.requireNonNull(newText, "newText");
        if (newText.equals(snapshot.text()))
            return false;
        writeBytes(snapshot, snapshot.encode(newText));
        return true;
    }

    /** Writes raw bytes (for example a local history state) if the file is still exactly the captured version. */
    public void writeBytes(FileSnapshot snapshot, byte[] bytes)
    {
        IFile file = snapshot.file();
        validateEdit(file);
        IResourceRuleFactory rules = file.getWorkspace().getRuleFactory();
        runLocked(file.getWorkspace(), rules.modifyRule(file), monitor -> {
            requireUnchanged(snapshot);
            // KEEP_HISTORY without FORCE: Eclipse also rejects out-of-sync files on its own.
            file.setContents(new ByteArrayInputStream(bytes), IResource.KEEP_HISTORY, monitor);
        });
        onUiThread(() -> {
            UnsavedChangesGuard.refreshCleanEditors(file);
            return null;
        });
    }

    /** Deletes the file, keeping its contents in local history, if it is still exactly the captured version. */
    public void delete(FileSnapshot snapshot)
    {
        IFile file = snapshot.file();
        IResourceRuleFactory rules = file.getWorkspace().getRuleFactory();
        runLocked(file.getWorkspace(), rules.deleteRule(file), monitor -> {
            requireUnchanged(snapshot);
            UnsavedChangesGuard.closeCleanEditors(file);
            file.delete(IResource.KEEP_HISTORY, monitor);
        });
    }

    /** Creates a new file. Never replaces an existing resource or an unrefreshed file already on disk. */
    public void create(IFile file, String text, String charset)
    {
        byte[] bytes;
        try
        {
            bytes = FileTextCodec.of(charset, new byte[0]).encode(text);
        }
        catch (java.nio.charset.CharacterCodingException e)
        {
            throw new IllegalStateException("Error: The content of '" + file.getFullPath()
                    + "' contains characters that cannot be encoded in " + charset + ". No file was created.", e);
        }
        IResourceRuleFactory rules = file.getWorkspace().getRuleFactory();
        runLocked(file.getWorkspace(), rules.createRule(file), monitor -> {
            if (file.exists())
                throw new IllegalStateException("Error: File '" + file.getFullPath() + "' already exists.");
            // No FORCE: creation fails instead of overwriting a file that exists on disk but not in the workspace.
            file.create(new ByteArrayInputStream(bytes), IResource.NONE, monitor);
        });
    }

    /**
     * Applies a JDT edit to a private working copy of the snapshot and returns the resulting source.
     * Nothing is written; pass the source to {@link #write}. The working copy is always discarded.
     */
    public <T> JavaEditResult<T> editJava(FileSnapshot snapshot, JavaEdit<T> edit) throws Exception
    {
        if (!(JavaCore.create(snapshot.file()) instanceof ICompilationUnit unit) || !unit.exists())
            throw new IllegalArgumentException("Error: '" + snapshot.file().getFullPath()
                    + "' is not a Java compilation unit on the build path.");
        // A private owner keeps editors and the shared primary working copy untouched.
        ICompilationUnit copy = unit.getWorkingCopy(new WorkingCopyOwner()
        {
        }, new NullProgressMonitor());
        try
        {
            copy.getBuffer().setContents(snapshot.text());
            copy.makeConsistent(new NullProgressMonitor());
            T value = edit.apply(copy);
            return new JavaEditResult<>(copy.getSource(), value);
        }
        finally
        {
            copy.discardWorkingCopy();
        }
    }

    /** Must run under the file's scheduling rule; on the UI thread so the editor check cannot race with typing. */
    static void requireUnchanged(FileSnapshot snapshot)
    {
        IFile file = snapshot.file();
        if (!file.exists())
            throw new IllegalStateException("Error: File '" + file.getFullPath()
                    + "' was deleted or moved since it was read. No changes were written.");
        requireSynchronized(file);
        UnsavedChangesGuard.requireNoUnsavedChanges(file);
        FileSnapshot current;
        try
        {
            current = FileSnapshot.read(file);
        }
        catch (CoreException e)
        {
            throw new IllegalStateException("Error: Cannot read '" + file.getFullPath() + "' before writing: "
                    + e.getMessage(), e);
        }
        if (!snapshot.sameVersion(current))
            throw new IllegalStateException("Error: File '" + file.getFullPath()
                    + "' changed since it was read. Read it again and retry. No changes were written.");
    }

    private static void requireEditable(IFile file)
    {
        if (!file.exists())
            throw new IllegalStateException("Error: File '" + file.getFullPath() + "' does not exist.");
        requireSynchronized(file);
    }

    private static void requireSynchronized(IFile file)
    {
        if (!file.isSynchronized(IResource.DEPTH_ZERO))
            throw new IllegalStateException("Error: File '" + file.getFullPath()
                    + "' has external changes. Refresh and review them before retrying. No changes were written.");
    }

    /** Lets team providers check out read-only files; never prompts and never clears the read-only flag itself. */
    private static void validateEdit(IFile file)
    {
        IStatus status = file.getWorkspace().validateEdit(new IFile[] { file }, null);
        if (!status.isOK())
            throw new IllegalStateException("Error: File '" + file.getFullPath() + "' cannot be modified: "
                    + status.getMessage() + ". No changes were written.");
    }

    /** Runs the operation under the scheduling rule, on the UI thread (see {@link #requireUnchanged}). */
    private void runLocked(IWorkspace workspace, ISchedulingRule rule, IWorkspaceRunnable operation)
    {
        onUiThread(() -> {
            workspace.run(operation, rule, 0, new NullProgressMonitor());
            return null;
        });
    }

    /** Runs on the UI thread when a workbench is running, rethrowing the original exception on the caller. */
    <T> T onUiThread(Callable<T> action)
    {
        Display display = PlatformUI.isWorkbenchRunning() ? PlatformUI.getWorkbench().getDisplay() : null;
        if (display == null || display.isDisposed() || display.getThread() == Thread.currentThread())
            return call(action);
        AtomicReference<T> result = new AtomicReference<>();
        AtomicReference<RuntimeException> failure = new AtomicReference<>();
        display.syncExec(() -> {
            try
            {
                result.set(call(action));
            }
            catch (RuntimeException e)
            {
                failure.set(e);
            }
        });
        if (failure.get() != null)
            throw failure.get();
        return result.get();
    }

    private static <T> T call(Callable<T> action)
    {
        try
        {
            return action.call();
        }
        catch (RuntimeException e)
        {
            throw e;
        }
        catch (Exception e)
        {
            throw new IllegalStateException("Error: " + e.getMessage(), e);
        }
    }
}

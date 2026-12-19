package eclipsectlmcp.mcp.services;

import java.util.function.Consumer;

import org.eclipse.core.resources.IFile;

/**
 * Saved source of a file taking part in a refactoring, built on the common {@link FileSnapshot}: disk contents are
 * checked as well as Eclipse buffers, because resource timestamps alone miss external edits.
 * <p>
 * {@link #capture} and {@link #validate} check editors through {@code cleanEditors}: call them on the UI thread.
 */
record RefactoringSourceSnapshot(FileSnapshot snapshot)
{
    static RefactoringSourceSnapshot capture(IFile file, Consumer<IFile> cleanEditors) throws Exception
    {
        cleanEditors.accept(file);
        FileSnapshot snapshot = FileSnapshot.read(file);
        try
        {
            UnsavedChangesGuard.requireBuffersMatch(file, snapshot.text());
        }
        catch (IllegalStateException e)
        {
            throw new IllegalStateException(e.getMessage() + " Create a new preview.", e);
        }
        return new RefactoringSourceSnapshot(snapshot);
    }

    IFile file()
    {
        return snapshot.file();
    }

    String source()
    {
        return snapshot.text();
    }

    void validate(Consumer<IFile> cleanEditors) throws Exception
    {
        validate(cleanEditors, true);
    }

    /**
     * Refuses a file that was deleted, whose saved contents changed, or that has unsaved changes.
     *
     * @param preview whether the change is applied from a preview (affects the wording of the refusal only)
     */
    void validate(Consumer<IFile> cleanEditors, boolean preview) throws Exception
    {
        IFile file = file();
        if (!file.exists() || !file.isAccessible())
            throw stale(file, preview);
        var current = capture(file, cleanEditors);
        if (!snapshot.sameVersion(current.snapshot) || !source().equals(current.source()))
            throw stale(file, preview);
    }

    /**
     * The refusal for a file that changed since the change was computed.
     *
     * @param preview {@code true} when applying a stored preview, {@code false} for a direct application
     */
    static IllegalStateException stale(IFile file, boolean preview)
    {
        return new IllegalStateException(preview
                ? "Preview is stale: " + file.getFullPath() + " changed since preview. No files were changed; create a new preview."
                : "Source changed while preparing the refactoring: " + file.getFullPath() + ". No files were changed; retry.");
    }
}

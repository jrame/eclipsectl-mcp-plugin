package eclipsectlmcp.mcp.services;

import java.util.function.Consumer;

import org.eclipse.core.resources.IFile;

/**
 * Saved source of a file taking part in a refactoring, built on the common {@link FileSnapshot}: disk contents are
 * checked as well as Eclipse buffers, because resource timestamps alone miss external edits.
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
        IFile file = file();
        if (!file.exists() || !file.isAccessible())
            throw changed();
        var current = capture(file, cleanEditors);
        if (!snapshot.sameVersion(current.snapshot) || !source().equals(current.source()))
            throw changed();
    }

    private IllegalStateException changed()
    {
        return new IllegalStateException("Preview is stale: " + file().getFullPath()
                + " changed since preview. No files were changed; create a new preview.");
    }
}

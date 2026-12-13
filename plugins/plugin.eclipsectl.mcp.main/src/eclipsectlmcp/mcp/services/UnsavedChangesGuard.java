package eclipsectlmcp.mcp.services;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.core.filebuffers.FileBuffers;
import org.eclipse.core.filebuffers.ITextFileBuffer;
import org.eclipse.core.filebuffers.ITextFileBufferManager;
import org.eclipse.core.filebuffers.LocationKind;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.core.JavaModelException;
import org.eclipse.ui.IEditorInput;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IFileEditorInput;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.texteditor.ITextEditor;

/**
 * Detects unsaved user input for a file in editors, connected text file buffers and JDT working copies.
 * Editor parts are UI objects: call {@link #requireNoUnsavedChanges} and the editor helpers on the UI thread.
 */
public final class UnsavedChangesGuard
{
    private UnsavedChangesGuard()
    {
    }

    /** Refuses the file when any editor, text file buffer or primary JDT working copy holds unsaved changes. */
    public static void requireNoUnsavedChanges(IFile file)
    {
        for (ITextFileBuffer buffer : connectedBuffers(file))
        {
            if (buffer.isDirty())
                throw unsaved(file, "buffer");
        }
        if (JavaCore.create(file) instanceof ICompilationUnit unit && unit.isWorkingCopy() && hasUnsavedChanges(unit))
            throw unsaved(file, "Java working-copy");
        for (IEditorPart editor : editors(file))
        {
            if (editor.isDirty())
                throw unsaved(file, "editor");
        }
    }

    /**
     * Refuses the file when an Eclipse buffer or the Java model shows a source other than the saved text,
     * for example a working copy that missed an external change.
     */
    public static void requireBuffersMatch(IFile file, String savedText)
    {
        try
        {
            if (JavaCore.create(file) instanceof ICompilationUnit unit && unit.exists())
            {
                if (unit.isWorkingCopy() && unit.hasUnsavedChanges())
                    throw unsaved(file, "Java working-copy");
                if (!savedText.equals(unit.getSource()))
                    throw inconsistent(file);
            }
        }
        catch (JavaModelException e)
        {
            throw new IllegalStateException("Error: Cannot read the Java model of '" + file.getFullPath() + "': "
                    + e.getMessage(), e);
        }
        for (ITextFileBuffer buffer : connectedBuffers(file))
        {
            if (!savedText.equals(buffer.getDocument().get()))
                throw inconsistent(file);
        }
    }

    /** Reloads clean editors from disk. Never resets a document containing unsaved user input. */
    public static void refreshCleanEditors(IFile file)
    {
        for (IEditorPart editor : editors(file))
        {
            if (editor instanceof ITextEditor textEditor && !editor.isDirty())
            {
                try
                {
                    textEditor.getDocumentProvider().resetDocument(editor.getEditorInput());
                }
                catch (CoreException e)
                {
                    // The file buffer reloads clean documents from resource deltas anyway.
                }
            }
        }
    }

    /** Closes the clean editors showing the file. Refuses dirty editors instead of discarding their input. */
    public static void closeCleanEditors(IFile file)
    {
        requireNoUnsavedChanges(file);
        if (!PlatformUI.isWorkbenchRunning())
            return;
        for (IWorkbenchWindow window : PlatformUI.getWorkbench().getWorkbenchWindows())
        {
            for (IWorkbenchPage page : window.getPages())
            {
                for (var reference : page.getEditorReferences())
                {
                    IEditorPart editor = reference.getEditor(false);
                    if (editor != null && displaysFile(editor, file))
                        page.closeEditor(editor, false);
                }
            }
        }
    }

    static List<IEditorPart> editors(IFile file)
    {
        List<IEditorPart> editors = new ArrayList<>();
        if (!PlatformUI.isWorkbenchRunning())
            return editors;
        for (IWorkbenchWindow window : PlatformUI.getWorkbench().getWorkbenchWindows())
        {
            for (IWorkbenchPage page : window.getPages())
            {
                for (var reference : page.getEditorReferences())
                {
                    IEditorPart editor = reference.getEditor(false);
                    if (editor != null && displaysFile(editor, file))
                        editors.add(editor);
                }
            }
        }
        return editors;
    }

    private static List<ITextFileBuffer> connectedBuffers(IFile file)
    {
        ITextFileBufferManager manager = FileBuffers.getTextFileBufferManager();
        List<ITextFileBuffer> buffers = new ArrayList<>(2);
        ITextFileBuffer byResource = manager.getTextFileBuffer(file.getFullPath(), LocationKind.IFILE);
        if (byResource != null)
            buffers.add(byResource);
        if (file.getLocation() != null)
        {
            ITextFileBuffer byLocation = manager.getTextFileBuffer(file.getLocation(), LocationKind.LOCATION);
            if (byLocation != null && byLocation != byResource)
                buffers.add(byLocation);
        }
        return buffers;
    }

    private static boolean hasUnsavedChanges(ICompilationUnit unit)
    {
        try
        {
            return unit.hasUnsavedChanges();
        }
        catch (JavaModelException e)
        {
            return true;
        }
    }

    private static boolean displaysFile(IEditorPart editor, IFile file)
    {
        IEditorInput input = editor.getEditorInput();
        return input instanceof IFileEditorInput fileInput && file.equals(fileInput.getFile());
    }

    private static IllegalStateException unsaved(IFile file, String kind)
    {
        return new IllegalStateException("Error: File '" + file.getFullPath() + "' has unsaved " + kind
                + " changes. Save or discard them before retrying. No changes were written.");
    }

    private static IllegalStateException inconsistent(IFile file)
    {
        return new IllegalStateException("Error: Saved source and Eclipse buffer differ for '" + file.getFullPath()
                + "'. Refresh the file and retry. No changes were written.");
    }
}

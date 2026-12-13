package eclipsectlmcp.mcp.services;

import eclipsectlmcp.mcp.ToolExecution;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.eclipse.core.resources.IContainer;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFileState;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.e4.core.di.annotations.Creatable;

import eclipsectlmcp.tools.ResourceUtilities;

@Creatable
public class FileUtilityService extends CodeEditingServiceBase
{
	public String undoEdit(String projectName, String filePath)
	{
	    Objects.requireNonNull(projectName);
	    Objects.requireNonNull(filePath);

	    if (projectName.isEmpty())
	    {
	        throw new IllegalArgumentException("Error: Project name cannot be empty.");
	    }
	    if (filePath.isEmpty())
	    {
	        throw new IllegalArgumentException("Error: File path cannot be empty.");
	    }

	    try
	    {
	        IWorkspaceRoot root = ResourcesPlugin.getWorkspace().getRoot();
	        IProject project = root.getProject(projectName);

	        if (!project.exists())
	        {
	            throw new RuntimeException("Error: Project '" + projectName + "' does not exist.");
	        }
	        if (!project.isOpen())
	        {
	            project.open(null);
	        }

	        IFile file = resolveFile(project, filePath);
	        sync.syncExec(() ->
	        {
	            safeOpenEditor(file);
	            refreshEditor(file);
	        });

	        IFileState[] history = file.getHistory(null);
	        if (history == null || history.length == 0)
	        {
	            throw new RuntimeException("Error: No edit history found for file '" + filePath + "'.");
	        }

	        IFileState previousState = history[0];
	        byte[] previousContent;
	        try (var input = previousState.getContents())
	        {
	            previousContent = input.readAllBytes();
	        }

	        // Restores the exact bytes (charset, BOM, line endings). The replaced content goes to local history too,
	        // so an undo can itself be undone; unsaved editors and concurrent changes are refused.
	        writer.writeBytes(writer.captureVersion(file), previousContent);

	        return "Success: Undid last edit in file '" + filePath + "' in project '" + projectName + "'." +
	        	   "Updated file content:\n```" + ResourceUtilities.readFileContent(file) + "\n```";
	    }
	    catch (CoreException | IOException e)
	    {
	        throw new RuntimeException(e);
	    }
	}

	/**
	 * Refreshes workspace resources from the file system. Paths that are not (yet) in the workspace but exist on
	 * disk are picked up by refreshing their nearest workspace ancestor. Unknown paths and refresh failures are
	 * reported as errors, after the other paths were refreshed.
	 */
	public String refresh(String paths) {
		if (paths == null || paths.isBlank()) {
			return ToolExecution.error("Error: path cannot be empty.");
		}
		StringBuilder refreshedLines = new StringBuilder();
		List<String> failures = new ArrayList<>();
		int refreshedCount = 0;

		for (String rawPath : paths.split(",")) {
			String filePath = rawPath.trim();
			if (filePath.isEmpty()) continue;

			List<IResource> targets = refreshTargets(filePath);
			if (targets.isEmpty()) {
				failures.add("Not found: " + filePath);
				continue;
			}
			for (IResource resource : targets) {
				try {
					refreshResource(resource);
					refreshedCount++;
					String type = (resource instanceof IContainer) ? "folder" : "file";
					refreshedLines.append("Refreshed ").append(type).append(": ").append(resource.getProject().getName())
						.append("/").append(resource.getProjectRelativePath())
						.append(resource.exists() ? "" : " (not on disk: removed from the workspace)").append("\n");
				} catch (Exception e) {
					failures.add("Error refreshing " + filePath + " in " + resource.getProject().getName() + ": " + e.getMessage());
				}
			}
		}

		if (refreshedCount == 0 && failures.isEmpty()) {
			return ToolExecution.error("Error: path cannot be empty.");
		}
		StringBuilder result = new StringBuilder();
		result.append("Refreshed ").append(refreshedCount).append(" resource(s)").append(refreshedCount > 0 ? ":\n" : ".\n")
			.append(refreshedLines);
		if (failures.isEmpty()) {
			return result.toString().trim();
		}
		failures.forEach(failure -> result.append(failure).append("\n"));
		return ToolExecution.error(result.toString().trim());
	}

	/** Workspace resources designated by a path; handles of resources still missing from the workspace are included if they exist on disk. */
	private List<IResource> refreshTargets(String filePath) {
		IWorkspaceRoot root = ResourcesPlugin.getWorkspace().getRoot();
		List<IResource> targets = new ArrayList<>();
		boolean nativeAbsolute = filePath.matches("^[A-Za-z]:[\\\\/].*") || filePath.startsWith("\\\\");
		if (filePath.startsWith("/") && !nativeAbsolute) {
			IPath path = IPath.fromPortableString(filePath);
			IProject project = path.segmentCount() > 0 ? root.getProject(path.segment(0)) : null;
			if (project != null && project.isOpen()) {
				IResource member = root.findMember(path);
				if (member != null) return List.of(member);
				IResource onDisk = handleOnDisk(project, path.removeFirstSegments(1));
				if (onDisk != null) return List.of(onDisk);
			}
		}
		if (nativeAbsolute || filePath.startsWith("/")) {
			java.net.URI location = IPath.fromOSString(filePath).toFile().toURI();
			for (IResource resource : root.findContainersForLocationURI(location)) {
				if (!(resource instanceof IWorkspaceRoot) && resource.getProject().isOpen()) targets.add(resource);
			}
			for (IResource resource : root.findFilesForLocationURI(location)) {
				if (resource.getProject().isOpen()) targets.add(resource);
			}
			targets.removeIf(resource -> !resource.exists()
					&& (resource.getLocation() == null || !resource.getLocation().toFile().exists()));
			if (!targets.isEmpty()) return targets;
		}
		for (IProject project : root.getProjects()) {
			if (!project.isOpen()) continue;
			IResource resource = findResourceInProject(project, filePath);
			if (resource == null && !nativeAbsolute && !filePath.startsWith("/")) {
				resource = handleOnDisk(project, IPath.fromPortableString(filePath.replace('\\', '/')));
			}
			if (resource != null) targets.add(resource);
		}
		return targets;
	}

	/** A file or folder handle for a project-relative path that exists on disk, or {@code null}. */
	private static IResource handleOnDisk(IProject project, IPath relative) {
		if (relative.isEmpty() || project.getLocation() == null) return null;
		java.io.File file = project.getLocation().append(relative).toFile();
		if (!file.exists()) return null;
		return file.isDirectory() ? project.getFolder(relative) : project.getFile(relative);
	}

	private static void refreshResource(IResource resource) throws CoreException {
		if (!resource.exists()) {
			// New on disk: refresh the nearest ancestor known to the workspace so that the whole new subtree is added.
			IContainer ancestor = resource.getParent();
			while (ancestor != null && !ancestor.exists()) ancestor = ancestor.getParent();
			if (ancestor != null) ancestor.refreshLocal(IResource.DEPTH_INFINITE, null);
			return;
		}
		int depth = (resource instanceof IContainer) ? IResource.DEPTH_INFINITE : IResource.DEPTH_ZERO;
		resource.refreshLocal(depth, null);
		if (resource instanceof IFile && resource.exists()) {
			IContainer parent = resource.getParent();
			while (parent != null && !(parent instanceof IWorkspaceRoot)) {
				parent.refreshLocal(IResource.DEPTH_ONE, null);
				parent = parent.getParent();
			}
			if (ResourcesPlugin.getWorkspace().isAutoBuilding()) {
				resource.touch(null);
			}
		}
	}

    public String refreshAndSave(String paths) {
        if (paths == null || paths.isBlank()) {
            return ToolExecution.error("Error: paths cannot be empty.");
        }
        StringBuilder result = new StringBuilder();
        boolean failed = false;
        for (String filePath : paths.split(",")) {
            filePath = filePath.trim();
            if (filePath.isEmpty()) continue;
            try {
                IFile file = ResourceUtilities.findFile(null, filePath);
                if (file == null) {
                    file = findFileInProjects(filePath);
                }
                if (file == null || !file.exists()) {
                    result.append("File not found: ").append(filePath).append("\n");
                    failed = true;
                    continue;
                }

                final IFile theFile = file;
                final String thePath = filePath;
                String[] outcome = new String[1];
                sync.syncExec(() -> {
                    try {
                        // Resetting the document from disk would discard unsaved typing: refuse instead.
                        UnsavedChangesGuard.requireNoUnsavedChanges(theFile);
                        theFile.refreshLocal(IResource.DEPTH_ZERO, null);
                        org.eclipse.ui.IWorkbenchWindow window = org.eclipse.ui.PlatformUI.getWorkbench().getActiveWorkbenchWindow();
                        org.eclipse.ui.IWorkbenchPage page = window == null ? null : window.getActivePage();
                        if (page == null) {
                            outcome[0] = "Error saving " + thePath + ": no active workbench page";
                            return;
                        }

                        org.eclipse.ui.IEditorPart editor = org.eclipse.ui.ide.IDE.openEditor(page, theFile);
                        if (editor == null) {
                            outcome[0] = "Error saving " + thePath + ": no editor could be opened";
                            return;
                        }
                        if (editor instanceof org.eclipse.ui.texteditor.ITextEditor textEditor) {
                            textEditor.getDocumentProvider().resetDocument(editor.getEditorInput());
                        }
                        editor.doSave(new NullProgressMonitor());
                    } catch (Exception e) {
                        outcome[0] = "Error saving " + thePath + ": " + e.getMessage();
                    }
                });
                if (outcome[0] != null) {
                    result.append(outcome[0]).append("\n");
                    failed = true;
                } else {
                    result.append("OK: ").append(thePath).append("\n");
                }
            } catch (Exception e) {
                result.append("Error: ").append(filePath).append(": ").append(e.getMessage()).append("\n");
                failed = true;
            }
        }
        if (result.length() == 0) {
            return ToolExecution.error("Error: paths cannot be empty.");
        }
        return failed ? ToolExecution.error(result.toString()) : result.toString();
    }
}

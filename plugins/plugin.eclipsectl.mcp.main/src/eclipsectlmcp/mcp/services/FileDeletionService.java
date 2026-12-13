package eclipsectlmcp.mcp.services;

import java.util.Objects;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.e4.core.di.annotations.Creatable;

@Creatable
public class FileDeletionService extends CodeEditingServiceBase
{
	public String deleteFile(String projectName, String filePath)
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

	    IWorkspaceRoot root = ResourcesPlugin.getWorkspace().getRoot();
	    IProject project = root.getProject(projectName);

	    if (!project.exists())
	    {
	        throw new RuntimeException("Error: Project '" + projectName + "' does not exist.");
	    }
	    if (!project.isOpen())
	    {
	        throw new RuntimeException("Error: Project '" + projectName + "' is closed.");
	    }

	    IFile file = resolveFile(project, filePath);

	    // Closes clean editors only, refuses unsaved or concurrent changes, keeps the contents in local history.
	    writer.delete(writer.captureVersion(file));

	    return "Success: File '" + filePath + "' deleted from project '" + projectName + "'.";
	}

	public String deleteLinesInFile(String projectName, String filePath, int startLine, int endLine)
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
	    if (startLine < 1)
	    {
	        throw new IllegalArgumentException("Error: Start line must be at least 1.");
	    }
	    if (endLine < startLine)
	    {
	        throw new IllegalArgumentException("Error: End line must be greater than or equal to start line.");
	    }

	    IWorkspaceRoot root = ResourcesPlugin.getWorkspace().getRoot();
	    IProject project = root.getProject(projectName);

	    if (!project.exists())
	    {
	        throw new RuntimeException("Error: Project '" + projectName + "' does not exist.");
	    }
	    if (!project.isOpen())
	    {
	        throw new RuntimeException("Error: Project '" + projectName + "' is closed.");
	    }

	    IFile file = resolveFile(project, filePath);

	    FileSnapshot snapshot = writer.capture(file);
	    // Offset-based deletion keeps the charset, BOM and the delimiters of the remaining lines.
	    writer.write(snapshot, new LineTextEdits(snapshot.text()).replaceLines("", startLine, endLine));

	    sync.asyncExec(() ->
	    {
	        safeOpenEditor(file);
	        refreshEditor(file);
	    });

	    int deletedCount = endLine - startLine + 1;
	    return "Success: Deleted " + deletedCount + " line(s) (lines " + startLine + " to " + endLine + ") from file '" + filePath + "' in project '" + projectName + "'.";
	}
}

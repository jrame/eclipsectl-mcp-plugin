package eclipsectlmcp.mcp.services;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.function.UnaryOperator;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.e4.core.di.annotations.Creatable;
import org.eclipse.jgit.diff.DiffFormatter;
import org.eclipse.jgit.diff.RawText;
import org.eclipse.jgit.diff.RawTextComparator;

@Creatable
public class FileTextEditService extends CodeEditingServiceBase {

    public String replaceStringInFile(String projectName, String filePath, String oldString, String newString,
            Integer startLine, Integer endLine) {
        Objects.requireNonNull(oldString);
        String replacement = Objects.requireNonNullElse(newString, "");
        return edit(projectName, filePath,
                text -> new LineTextEdits(text).replaceString(oldString, replacement, startLine, endLine), "String replaced in file");
    }

    public String insertIntoFile(String projectName, String filePath, String content, int atLine) {
        String insertion = Objects.requireNonNullElse(content, "");
        return edit(projectName, filePath, text -> new LineTextEdits(text).insert(insertion, atLine));
    }

    public String replaceLines(String projectName, String filePath, String replacementContent, int startLine, int endLine) {
        String replacement = Objects.requireNonNullElse(replacementContent, "");
        return edit(projectName, filePath, text -> new LineTextEdits(text).replaceLines(replacement, startLine, endLine));
    }

    public String replaceFileContent(String projectName, String filePath, String content) {
        Objects.requireNonNull(content);
        return edit(projectName, filePath, text -> content);
    }

    private String edit(String projectName, String filePath, UnaryOperator<String> change) {
        return edit(projectName, filePath, change, "file");
    }

    private String edit(String projectName, String filePath, UnaryOperator<String> change, String successLabel) {
        Objects.requireNonNull(projectName);
        Objects.requireNonNull(filePath);
        if (projectName.isEmpty() || filePath.isEmpty()) {
            throw new IllegalArgumentException("Error: Project name and file path cannot be empty.");
        }
        IProject project = ResourcesPlugin.getWorkspace().getRoot().getProject(projectName);
        if (!project.exists() || !project.isOpen()) {
            throw new IllegalArgumentException("Error: Project '" + projectName + "' must exist and be open.");
        }
        IFile file = resolveFile(project, filePath);
        // No refresh first: that would hide an external modification conflict.
        FileSnapshot snapshot = writer.capture(file);
        String proposed = change.apply(snapshot.text());
        String diff;
        try {
            diff = generateDiff(filePath, snapshot.text(), proposed);
        } catch (IOException e) {
            throw new IllegalStateException("Error: File could not be edited: " + e.getMessage(), e);
        }
        writer.write(snapshot, proposed);
        return "Success: " + successLabel + " '" + filePath + "' in project '" + projectName
                + "' was updated.\nChanges:\n```diff\n" + diff + "\n```";
    }

    private static String generateDiff(String path, String original, String proposed) throws IOException {
        var output = new ByteArrayOutputStream();
        try (var formatter = new DiffFormatter(output)) {
            formatter.setContext(3);
            formatter.setDiffComparator(RawTextComparator.DEFAULT);
            RawText before = new RawText(original.getBytes(StandardCharsets.UTF_8));
            RawText after = new RawText(proposed.getBytes(StandardCharsets.UTF_8));
            formatter.format(new org.eclipse.jgit.diff.HistogramDiff().diff(RawTextComparator.DEFAULT, before, after), before, after);
        }
        return "--- /" + path + "\n+++ /" + path + "\n" + output.toString(StandardCharsets.UTF_8);
    }
}

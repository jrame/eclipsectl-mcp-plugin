package eclipsectlmcp.mcp.services;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.apache.commons.lang3.exception.ExceptionUtils;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.e4.core.di.annotations.Creatable;
import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.core.dom.CompilationUnit;

import jakarta.inject.Inject;

/**
 * Service for structured editing of Java class members (read, write, remove).
 * <p>Implements a read gate ({@link JavaReadGate}): a file can only be modified once {@code readJava} showed its
 * current version, or when the caller passes the version token it read as {@code expectedVersion}.</p>
 */
@Creatable
public class JavaMemberEditService extends CodeEditingServiceBase {

    private final JavaReadGate readGate = new JavaReadGate();

    @Inject
    private OrganizeImportsService organizeImportsService;

    public String readJava(String projectName, String filePath, String className) {
        return readJava(projectName, filePath, className, null);
    }

    /**
     * Shows the structure and, unless {@code mode} is {@code outline}, the numbered source lines of a Java file or of
     * one of its types, and records the version that was read in the gate.
     */
    public String readJava(String projectName, String filePath, String className, String mode) {
        requireText(filePath, "File path");
        JavaReadView.Mode readMode = JavaReadView.Mode.parse(mode);
        try {
            IProject project = resolveProject(projectName, filePath);
            IFile file = resolveFile(project, filePath);
            IJavaProject javaProject = requireCompilationUnit(project, file, filePath);

            FileSnapshot snapshot = FileSnapshot.read(file);
            CompilationUnit unit = JavaDeclarationUtilities.parse(snapshot.text(), javaProject.getOptions(true));
            JavaReadView.Rendered view = JavaReadView.render(snapshot, unit, className, readMode, readWarnings(snapshot));
            readGate.recordRead(file, snapshot.digest(), view.types(), view.lines());
            return view.text();
        } catch (CoreException e) {
            throw new RuntimeException("Error in readJava: " + ExceptionUtils.getRootCauseMessage(e), e);
        }
    }

    /** Conditions under which the write tools will refuse the file, reported up front. */
    private List<String> readWarnings(FileSnapshot snapshot) {
        IFile file = snapshot.file();
        List<String> warnings = new ArrayList<>();
        if (!file.isSynchronized(IResource.DEPTH_ZERO)) {
            warnings.add("the file has external changes not refreshed in Eclipse; this is the content on disk, "
                    + "and writes are refused until the file is refreshed.");
        }
        if (!snapshot.exact()) {
            warnings.add("the file is not valid " + snapshot.charset() + " text; writes are refused.");
        }
        Boolean unsaved = writer.onUiThread(() -> {
            try {
                UnsavedChangesGuard.requireNoUnsavedChanges(file);
                return false;
            } catch (IllegalStateException e) {
                return true;
            }
        });
        if (Boolean.TRUE.equals(unsaved)) {
            warnings.add("an editor has unsaved changes; this is the saved content, and writes are refused until "
                    + "the editor is saved or reverted.");
        }
        return warnings;
    }

    public String writeJava(String projectName, String filePath, String className, String newSource) {
        return writeJava(projectName, filePath, className, newSource, null);
    }

    public String writeJava(String projectName, String filePath, String className, String newSource,
            String expectedVersion) {
        requireText(filePath, "File path");
        Objects.requireNonNull(newSource, "newSource is required");
        if (newSource.trim().isEmpty()) {
            throw new IllegalArgumentException("Error: newSource cannot be empty.");
        }

        try {
            IProject project = resolveProject(projectName, filePath);
            IFile file = resolveFile(project, filePath);
            IJavaProject javaProject = requireCompilationUnit(project, file, filePath);

            // The merge is computed from one parse of the validated snapshot; imports are organized on a private
            // working copy of the merged text, and the result is written once (or not at all on error).
            FileSnapshot snapshot = writer.capture(file);
            JavaReadGate.Read read = readGate.require(snapshot, expectedVersion);
            JavaMemberMerger.Result merged = JavaMemberMerger.merge(snapshot.text(), className, newSource,
                    javaProject.getOptions(true), filePath);
            JavaReadGate.requireType(read, file, merged.typeName());
            if (merged.source().equals(snapshot.text())) {
                return "No changes in " + merged.typeName() + ": the file already contains these members.\n"
                        + String.join("\n", merged.actions()) + "\n";
            }
            String newText = organizeImports(snapshot, merged.source());
            byte[] newDigest = write(snapshot, newText, read);

            StringBuilder result = new StringBuilder();
            result.append("Success in ").append(merged.typeName()).append(":\n");
            merged.actions().forEach(action -> result.append(action).append("\n"));
            return appendDiffAndErrors(result, file, snapshot.text(), newText, newDigest);

        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException("Error in writeJava: " + ExceptionUtils.getRootCauseMessage(e), e);
        }
    }

    public String removeJava(String projectName, String filePath, String className, String members) {
        return removeJava(projectName, filePath, className, members, null);
    }

    public String removeJava(String projectName, String filePath, String className, String members,
            String expectedVersion) {
        requireText(filePath, "File path");
        Objects.requireNonNull(members, "members is required");
        if (members.trim().isEmpty()) {
            throw new IllegalArgumentException("Error: members cannot be empty.");
        }

        try {
            IProject project = resolveProject(projectName, filePath);
            IFile file = resolveFile(project, filePath);
            IJavaProject javaProject = requireCompilationUnit(project, file, filePath);

            // Every member is resolved and every removal computed on one parse of the validated snapshot; imports are
            // organized on a private working copy of the result, and the file is written once (or not at all).
            FileSnapshot snapshot = writer.capture(file);
            JavaReadGate.Read read = readGate.require(snapshot, expectedVersion);
            JavaMemberRemover.Result removed = JavaMemberRemover.remove(snapshot.text(), className, members,
                    javaProject.getOptions(true), filePath);
            JavaReadGate.requireType(read, file, removed.typeName());
            String newText = organizeImports(snapshot, removed.source());
            byte[] newDigest = write(snapshot, newText, read);

            StringBuilder result = new StringBuilder();
            result.append("Success in ").append(removed.typeName()).append(":\n");
            removed.actions().forEach(action -> result.append(action).append("\n"));
            return appendDiffAndErrors(result, file, snapshot.text(), newText, newDigest);

        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException("Error in removeJava: " + ExceptionUtils.getRootCauseMessage(e), e);
        }
    }

    public String removeLines(String projectName, String filePath, String lines) {
        return removeLines(projectName, filePath, lines, null);
    }

    public String removeLines(String projectName, String filePath, String lines, String expectedVersion) {
        requireText(filePath, "File path");
        Objects.requireNonNull(lines, "lines is required");
        if (lines.trim().isEmpty()) {
            throw new IllegalArgumentException("Error: lines cannot be empty.");
        }

        try {
            IProject project = resolveProject(projectName, filePath);
            IFile file = resolveFile(project, filePath);
            requireCompilationUnit(project, file, filePath);

            // The ranges are validated and merged, then removed from the snapshot text in one pass.
            FileSnapshot snapshot = writer.capture(file);
            JavaReadGate.Read read = readGate.require(snapshot, expectedVersion);
            LineRangeRemover.Result removed = LineRangeRemover.remove(snapshot.text(), lines);
            JavaReadGate.requireLines(read, file, removed.removed());
            String newText = organizeImports(snapshot, removed.source());
            byte[] newDigest = write(snapshot, newText, read);

            StringBuilder result = new StringBuilder();
            result.append("Success: Removed ").append(removed.describe()).append(" from ")
                  .append(file.getFullPath()).append(".\n");
            return appendDiffAndErrors(result, file, snapshot.text(), newText, newDigest);

        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException("Error in removeLines: " + ExceptionUtils.getRootCauseMessage(e), e);
        }
    }

    private static void requireText(String value, String label) {
        Objects.requireNonNull(value, "filePath is required");
        if (value.isEmpty()) {
            throw new IllegalArgumentException("Error: " + label + " cannot be empty.");
        }
    }

    private IJavaProject requireCompilationUnit(IProject project, IFile file, String filePath) {
        IJavaProject javaProject = JavaCore.create(project);
        if (javaProject == null || !javaProject.exists()) {
            throw new RuntimeException("Error: Project '" + project.getName() + "' is not a Java project.");
        }
        if (!(JavaCore.create(file) instanceof ICompilationUnit)) {
            throw new RuntimeException("Error: Could not resolve Java compilation unit for '" + filePath + "'.");
        }
        return javaProject;
    }

    /** Organizes imports of {@code source} on a private working copy of the snapshot; nothing is written here. */
    private String organizeImports(FileSnapshot snapshot, String source) throws Exception {
        return writer.editJava(snapshot, copy -> {
            copy.getBuffer().setContents(source);
            copy.makeConsistent(new NullProgressMonitor());
            organizeImportsService.organize(copy);
            return null;
        }).source();
    }

    /** Writes the new text and moves the read that authorized it to the written version. */
    private byte[] write(FileSnapshot snapshot, String newText, JavaReadGate.Read read) {
        byte[] newDigest = FileSnapshot.sha256(snapshot.encode(newText));
        if (writer.write(snapshot, newText)) {
            readGate.recordWrite(snapshot.file(), read, newDigest);
        }
        return newDigest;
    }

    private String appendDiffAndErrors(StringBuilder result, IFile file, String oldText, String newText,
            byte[] newDigest) {
        sync.syncExec(() -> {
            safeOpenEditor(file);
            refreshEditor(file);
        });
        String errors = JavaMemberEditHelper.getCompilationErrors(file);
        result.append("New version: ").append(JavaReadGate.token(newDigest))
              .append(" (line numbers may have shifted: call readJava again before removeLines)\n");
        result.append("\nDiff:\n").append(JavaMemberEditHelper.formatDiff(file.getFullPath().toString(), oldText, newText));
        if (!errors.isEmpty()) {
            result.append("\nCompilation errors:\n").append(errors);
        }
        return result.toString();
    }

    /**
     * Forgets the read of one file (by its canonical Eclipse path), or of every file when {@code filePath} is
     * blank, so the next write requires a new readJava.
     */
    public String resetReadGate(String projectName, String filePath) {
        if (filePath == null || filePath.trim().isEmpty()) {
            int count = readGate.resetAll();
            return "Gate reset for all files (" + count + " entries cleared).";
        }
        String path = canonicalPath(projectName, filePath.trim());
        boolean removed = readGate.reset(path);
        return "Gate reset for file: " + path + (removed ? " (read record cleared)." : " (it had no read record).");
    }

    /** Canonical Eclipse path of the file, or a best-effort path when it no longer exists (deleted or moved). */
    private String canonicalPath(String projectName, String filePath) {
        try {
            return JavaReadGate.key(resolveFile(resolveProject(projectName, filePath), filePath));
        } catch (RuntimeException e) {
            String relative = filePath.replace('\\', '/');
            if (projectName != null && !projectName.isBlank()) {
                String prefix = "/" + projectName.trim() + "/";
                return relative.startsWith(prefix) ? relative : prefix + relative.replaceFirst("^/+", "");
            }
            if (relative.startsWith("/")) {
                return relative;
            }
            throw e;
        }
    }
}

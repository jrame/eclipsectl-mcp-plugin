package eclipsectlmcp.mcp.services;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

import org.apache.commons.lang3.exception.ExceptionUtils;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.e4.core.di.annotations.Creatable;
import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.IField;
import org.eclipse.jdt.core.IJavaElement;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IMember;
import org.eclipse.jdt.core.IMethod;
import org.eclipse.jdt.core.ISourceRange;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.core.JavaModelException;
import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.Document;
import org.eclipse.jface.text.IDocument;

import jakarta.inject.Inject;

/**
 * Service for structured editing of Java class members (read, write, remove).
 * Implements a read-gate pattern to ensure files are inspected before modification.
 */
@Creatable
public class JavaMemberEditService extends CodeEditingServiceBase {

    private final Set<String> readFiles = ConcurrentHashMap.newKeySet();

    @Inject
    private OrganizeImportsService organizeImportsService;

    private String fileKey(String projectName, String filePath) {
        String project = projectName != null ? projectName.trim() : "";
        String file = filePath.trim();
        if (file.startsWith("/")) {
            String[] parts = file.substring(1).split("/", 2);
            if (parts.length > 1 && project.isEmpty()) {
                project = parts[0];
                file = parts[1];
            }
        }
        return project + ":" + file;
    }

    private void requireRead(String projectName, String filePath) {
        String key = fileKey(projectName, filePath);
        if (!readFiles.contains(key)) {
            throw new RuntimeException("Error: You must call readJava on this file before modifying it. " +
                    "Call readJava('" + filePath + "') first to inspect the class structure.");
        }
    }

    public String readJava(String projectName, String filePath, String className) {
        Objects.requireNonNull(filePath, "filePath is required");

        if (filePath.isEmpty()) {
            throw new IllegalArgumentException("Error: File path cannot be empty.");
        }

        try {
            IProject project = resolveProject(projectName, filePath);
            IFile file = resolveFile(project, filePath);

            IJavaProject javaProject = JavaCore.create(project);
            if (javaProject == null || !javaProject.exists()) {
                throw new RuntimeException("Error: Project '" + project.getName() + "' is not a Java project.");
            }

            IJavaElement javaElement = JavaCore.create(file);
            if (!(javaElement instanceof ICompilationUnit)) {
                throw new RuntimeException("Error: Could not resolve Java compilation unit for '" + filePath + "'.");
            }

            ICompilationUnit cu = (ICompilationUnit) javaElement;
            String source = cu.getSource();

            // Strip import lines
            StringBuilder result = new StringBuilder();
            for (String line : source.split("\n")) {
                if (!line.matches("^(//\\s*)?import\\s+.*;\\s*$")) {
                    result.append(line).append("\n");
                }
            }

            // Register the file as read
            readFiles.add(fileKey(project.getName(), filePath));

            return result.toString().strip();

        } catch (CoreException e) {
            throw new RuntimeException("Error in readJava: " + ExceptionUtils.getRootCauseMessage(e), e);
        }
    }

    public String writeJava(String projectName, String filePath, String className, String newSource) {
        Objects.requireNonNull(filePath, "filePath is required");
        Objects.requireNonNull(newSource, "newSource is required");

        if (filePath.isEmpty()) {
            throw new IllegalArgumentException("Error: File path cannot be empty.");
        }
        if (newSource.trim().isEmpty()) {
            throw new IllegalArgumentException("Error: newSource cannot be empty.");
        }

        try {
            IProject project = resolveProject(projectName, filePath);
            requireRead(project.getName(), filePath);
            IFile file = resolveFile(project, filePath);

            IJavaProject javaProject = JavaCore.create(project);
            if (javaProject == null || !javaProject.exists()) {
                throw new RuntimeException("Error: Project '" + project.getName() + "' is not a Java project.");
            }

            IJavaElement javaElement = JavaCore.create(file);
            if (!(javaElement instanceof ICompilationUnit)) {
                throw new RuntimeException("Error: Could not resolve Java compilation unit for '" + filePath + "'.");
            }

            // The merge is computed from one parse of the validated snapshot; imports are organized on a private
            // working copy of the merged text, and the result is written once (or not at all on error).
            FileSnapshot snapshot = writer.capture(file);
            JavaMemberMerger.Result merged = JavaMemberMerger.merge(snapshot.text(), className, newSource,
                    javaProject.getOptions(true), filePath);
            if (merged.source().equals(snapshot.text())) {
                return "No changes in " + merged.typeName() + ": the file already contains these members.\n"
                        + String.join("\n", merged.actions()) + "\n";
            }
            String newText = writer.editJava(snapshot, copy -> {
                copy.getBuffer().setContents(merged.source());
                copy.makeConsistent(new NullProgressMonitor());
                organizeImportsService.organize(copy);
                return null;
            }).source();
            writer.write(snapshot, newText);

            sync.syncExec(() -> {
                safeOpenEditor(file);
                refreshEditor(file);
            });

            String errors = JavaMemberEditHelper.getCompilationErrors(file);

            StringBuilder result = new StringBuilder();
            result.append("Success in ").append(merged.typeName()).append(":\n");
            merged.actions().forEach(action -> result.append(action).append("\n"));
            result.append("\nDiff:\n")
                  .append(JavaMemberEditHelper.formatDiff(file.getFullPath().toString(), snapshot.text(), newText));

            if (!errors.isEmpty()) {
                result.append("\nCompilation errors:\n").append(errors);
            }

            return result.toString();

        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException("Error in writeJava: " + ExceptionUtils.getRootCauseMessage(e), e);
        }
    }

    public String removeJava(String projectName, String filePath, String className, String members) {
        Objects.requireNonNull(filePath, "filePath is required");
        Objects.requireNonNull(members, "members is required");

        if (filePath.isEmpty()) {
            throw new IllegalArgumentException("Error: File path cannot be empty.");
        }
        if (members.trim().isEmpty()) {
            throw new IllegalArgumentException("Error: members cannot be empty.");
        }

        try {
            IProject project = resolveProject(projectName, filePath);
            requireRead(project.getName(), filePath);
            IFile file = resolveFile(project, filePath);

            IJavaProject javaProject = JavaCore.create(project);
            if (javaProject == null || !javaProject.exists()) {
                throw new RuntimeException("Error: Project '" + project.getName() + "' is not a Java project.");
            }

            IJavaElement javaElement = JavaCore.create(file);
            if (!(javaElement instanceof ICompilationUnit)) {
                throw new RuntimeException("Error: Could not resolve Java compilation unit for '" + filePath + "'.");
            }

            // Ranges come from a private working copy of the validated snapshot; the result is written once.
            FileSnapshot snapshot = writer.capture(file);
            List<String> removed = new ArrayList<>();
            var edit = writer.editJava(snapshot, cu -> {
                IType targetType = resolveTargetType(cu, className);
                if (targetType == null) {
                    throw new RuntimeException("Error: Could not find class" +
                            (className != null ? " '" + className + "'" : "") + " in '" + filePath + "'.");
                }

                String[] memberNames = members.split(",");
                List<ISourceRange> ranges = new ArrayList<>();
                for (String memberName : memberNames) {
                    String name = memberName.trim();
                    if (name.isEmpty()) continue;

                    IMember found = JavaMemberEditHelper.findMemberByName(targetType, name);
                    if (found == null) {
                        throw new RuntimeException("Error: Member '" + name + "' not found in " +
                                targetType.getElementName() + ".");
                    }

                    ranges.add(found.getSourceRange());
                    removed.add(name);
                }

                IDocument doc = new Document(cu.getSource());
                ranges.sort((left, right) -> Integer.compare(right.getOffset(), left.getOffset()));
                for (ISourceRange range : ranges) {
                    doc.replace(range.getOffset(), range.getLength(), "");
                }
                cu.getBuffer().setContents(doc.get());
                return null;
            });
            writer.write(snapshot, edit.source());

            organizeImportsService.organizeImports(projectName, filePath);

            sync.syncExec(() -> {
                safeOpenEditor(file);
                refreshEditor(file);
            });

            String errors = JavaMemberEditHelper.getCompilationErrors(file);

            StringBuilder result = new StringBuilder();
            result.append("Success: Removed ").append(String.join(", ", removed)).append(".\n");

            if (!errors.isEmpty()) {
                result.append("\nCompilation errors:\n").append(errors);
            }

            return result.toString();

        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException("Error in removeJava: " + ExceptionUtils.getRootCauseMessage(e), e);
        }
    }

    public String removeLines(String projectName, String filePath, String lines) {
        Objects.requireNonNull(filePath, "filePath is required");
        Objects.requireNonNull(lines, "lines is required");

        if (filePath.isEmpty()) {
            throw new IllegalArgumentException("Error: File path cannot be empty.");
        }
        if (lines.trim().isEmpty()) {
            throw new IllegalArgumentException("Error: lines cannot be empty.");
        }

        try {
            IProject project = resolveProject(projectName, filePath);
            requireRead(project.getName(), filePath);
            IFile file = resolveFile(project, filePath);

            IJavaProject javaProject = JavaCore.create(project);
            if (javaProject == null || !javaProject.exists()) {
                throw new RuntimeException("Error: Project '" + project.getName() + "' is not a Java project.");
            }

            IJavaElement javaElement = JavaCore.create(file);
            if (!(javaElement instanceof ICompilationUnit)) {
                throw new RuntimeException("Error: Could not resolve Java compilation unit for '" + filePath + "'.");
            }

            FileSnapshot snapshot = writer.capture(file);

            List<int[]> ranges = JavaMemberEditHelper.parseLineRanges(lines);
            ranges.sort((a, b) -> b[0] - a[0]);

            IDocument doc = new Document(snapshot.text());
            List<String> removed = new ArrayList<>();

            for (int[] range : ranges) {
                int startLine = range[0];
                int endLine = range[1];
                int totalLines = doc.getNumberOfLines();

                if (startLine > totalLines) continue;
                if (endLine > totalLines) endLine = totalLines;

                int startOffset = doc.getLineOffset(startLine - 1);
                int endOffset;
                if (endLine >= totalLines) {
                    endOffset = doc.getLength();
                } else {
                    endOffset = doc.getLineOffset(endLine);
                }

                doc.replace(startOffset, endOffset - startOffset, "");
                removed.add("lines " + range[0] + "-" + range[1]);
            }

            writer.write(snapshot, doc.get());

            organizeImportsService.organizeImports(projectName, filePath);

            sync.syncExec(() -> {
                safeOpenEditor(file);
                refreshEditor(file);
            });

            String errors = JavaMemberEditHelper.getCompilationErrors(file);

            StringBuilder result = new StringBuilder();
            result.append("Success: Removed ").append(String.join(", ", removed)).append(".\n");

            if (!errors.isEmpty()) {
                result.append("\nCompilation errors:\n").append(errors);
            }

            return result.toString();

        } catch (BadLocationException e) {
            throw new RuntimeException("Error in removeLines: " + ExceptionUtils.getRootCauseMessage(e), e);
        }
    }

    public String resetReadGate(String projectName, String filePath) {
        if (filePath != null && !filePath.trim().isEmpty()) {
            String key = fileKey(projectName, filePath);
            readFiles.remove(key);
            return "Gate reset for file: " + filePath;
        }
        int count = readFiles.size();
        readFiles.clear();
        return "Gate reset for all files (" + count + " entries cleared).";
    }

    private IType resolveTargetType(ICompilationUnit cu, String className) throws JavaModelException {
        if (className == null || className.trim().isEmpty()) {
            IType[] types = cu.getTypes();
            return types.length > 0 ? types[0] : null;
        }

        String[] parts = className.split("\\.");
        IType current = null;

        for (IType t : cu.getTypes()) {
            if (t.getElementName().equals(parts[0])) {
                current = t;
                break;
            }
        }
        if (current == null) return null;

        for (int i = 1; i < parts.length; i++) {
            current = current.getType(parts[i]);
            if (current == null || !current.exists()) return null;
        }
        return current;
    }

    private void appendTypeInfo(StringBuilder sb, IType type, IDocument doc, String indent)
            throws JavaModelException, BadLocationException {

        // Class javadoc + declaration (everything up to and including the opening brace)
        String typeSource = type.getSource();
        if (typeSource != null) {
            int braceIdx = typeSource.indexOf('{');
            if (braceIdx >= 0) {
                sb.append(typeSource, 0, braceIdx + 1).append("\n\n");
            }
        }

        // Fields
        for (IField field : type.getFields()) {
            appendMemberSource(sb, field);
        }

        // Methods
        for (IMethod method : type.getMethods()) {
            appendMemberSource(sb, method);
        }

        // Inner types
        for (IType inner : type.getTypes()) {
            sb.append("\n");
            appendTypeInfo(sb, inner, doc, indent + "  ");
        }

        sb.append("}\n");
    }

    private void appendMemberSource(StringBuilder sb, IMember member) throws JavaModelException {
        String src = member.getSource();
        if (src != null) {
            sb.append(src).append("\n\n");
        }
    }

    private int[] getLineRange(IMember member, IDocument doc) throws JavaModelException, BadLocationException {
        ISourceRange range = member.getSourceRange();
        int startLine = doc.getLineOfOffset(range.getOffset()) + 1;
        int endLine = doc.getLineOfOffset(range.getOffset() + range.getLength() - 1) + 1;
        return new int[] { startLine, endLine };
    }
}

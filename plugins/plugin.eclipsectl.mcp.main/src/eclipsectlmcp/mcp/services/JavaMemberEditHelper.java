package eclipsectlmcp.mcp.services;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IMarker;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.jdt.core.IField;
import org.eclipse.jdt.core.IMember;
import org.eclipse.jdt.core.IMethod;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.JavaModelException;
import org.eclipse.jgit.diff.DiffFormatter;
import org.eclipse.jgit.diff.EditList;
import org.eclipse.jgit.diff.HistogramDiff;
import org.eclipse.jgit.diff.RawText;
import org.eclipse.jgit.diff.RawTextComparator;

/**
 * Helpers for structured Java member edits: diffs, compilation errors, member lookup by name and line ranges.
 */
public class JavaMemberEditHelper {

    /**
     * Unified diff between two versions of a file, with {@code ---}/{@code +++} headers; line endings are normalized
     * so the diff reads the same for CRLF files. Returns "(no changes)" when the texts are equal.
     */
    public static String formatDiff(String path, String oldSource, String newSource) {
        String diff = computeUnifiedDiff(normalizeLineEndings(oldSource), normalizeLineEndings(newSource));
        if (diff.isEmpty()) return "(no changes)\n";
        return "--- " + path + "\n+++ " + path + "\n" + diff;
    }

    private static String normalizeLineEndings(String text) {
        return text.replace("\r\n", "\n").replace('\r', '\n');
    }

    public static String computeUnifiedDiff(String oldSource, String newSource) {
        try {
            RawText oldText = new RawText(oldSource.getBytes(StandardCharsets.UTF_8));
            RawText newText = new RawText(newSource.getBytes(StandardCharsets.UTF_8));
            EditList edits = new HistogramDiff().diff(RawTextComparator.DEFAULT, oldText, newText);

            if (edits.isEmpty()) return "";

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (DiffFormatter formatter = new DiffFormatter(out)) {
                formatter.format(edits, oldText, newText);
            }
            return out.toString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "(diff unavailable: " + e.getMessage() + ")";
        }
    }

    public static String getCompilationErrors(IFile file) {
        try {
            file.getProject().build(org.eclipse.core.resources.IncrementalProjectBuilder.INCREMENTAL_BUILD,
                    new NullProgressMonitor());

            IMarker[] markers = file.findMarkers(IMarker.PROBLEM, true, IResource.DEPTH_ZERO);
            StringBuilder sb = new StringBuilder();
            for (IMarker marker : markers) {
                int severity = marker.getAttribute(IMarker.SEVERITY, -1);
                if (severity == IMarker.SEVERITY_ERROR) {
                    int line = marker.getAttribute(IMarker.LINE_NUMBER, -1);
                    String msg = marker.getAttribute(IMarker.MESSAGE, "");
                    sb.append("  Line ").append(line).append(": ").append(msg).append("\n");
                }
            }
            return sb.toString();
        } catch (CoreException e) {
            return "(could not retrieve compilation errors: " + e.getMessage() + ")";
        }
    }

    public static IMember findMemberByName(IType type, String name) throws JavaModelException {
        IField field = type.getField(name);
        if (field.exists()) return field;

        for (IMethod method : type.getMethods()) {
            if (method.getElementName().equals(name)) return method;
        }

        IType inner = type.getType(name);
        if (inner.exists()) return inner;

        return null;
    }

    public static List<int[]> parseLineRanges(String spec) {
        List<int[]> ranges = new ArrayList<>();
        for (String part : spec.split(",")) {
            part = part.trim();
            if (part.contains("-")) {
                String[] bounds = part.split("-", 2);
                int start = Integer.parseInt(bounds[0].trim());
                int end = Integer.parseInt(bounds[1].trim());
                if (start < 1 || end < start) {
                    throw new IllegalArgumentException("Error: Invalid line range '" + part + "'.");
                }
                ranges.add(new int[] { start, end });
            } else {
                int line = Integer.parseInt(part);
                if (line < 1) {
                    throw new IllegalArgumentException("Error: Invalid line number '" + part + "'.");
                }
                ranges.add(new int[] { line, line });
            }
        }
        return ranges;
    }
}

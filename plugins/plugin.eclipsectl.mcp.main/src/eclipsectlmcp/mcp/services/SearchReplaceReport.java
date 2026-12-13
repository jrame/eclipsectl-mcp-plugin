package eclipsectlmcp.mcp.services;

import java.util.List;

import org.eclipse.core.resources.IFile;

import eclipsectlmcp.mcp.services.SearchReplacePlan.Change;
import eclipsectlmcp.mcp.services.SearchReplacePlan.FileIssue;
import eclipsectlmcp.mcp.services.SearchReplacePlan.Skipped;

/** Human-readable reports of {@code searchAndReplace}: one file per line, with counts and reasons. */
final class SearchReplaceReport
{
    /** Diff characters shown in a preview; the per-file counts always cover every file. */
    static final int MAX_DIFF_CHARS = 100_000;

    private SearchReplaceReport()
    {
    }

    static String noMatches(SearchReplacePlan plan)
    {
        StringBuilder sb = new StringBuilder("No files modified: \"").append(plan.request().containingText())
                .append("\" was not found in ").append(plan.request().scope()).append(".\n");
        appendSkipped(sb, plan.skippedDerived());
        return sb.toString();
    }

    static String refused(SearchReplacePlan plan)
    {
        int matched = plan.changes().size() + plan.refused().size();
        StringBuilder sb = new StringBuilder("Error: searchAndReplace refused ").append(plan.refused().size())
                .append(" of ").append(matched).append(" matched file").append(matched == 1 ? "" : "s")
                .append(". No files were changed.\nScope: ").append(plan.request().scope()).append("\n\nRefused:\n");
        appendIssues(sb, plan.refused());
        if (!plan.changes().isEmpty())
        {
            sb.append("\nReady but not written:\n");
            appendChanges(sb, plan.changes());
        }
        appendSkipped(sb, plan.skippedDerived());
        sb.append("\nFix the refused files (save or discard unsaved changes, refresh external changes, make them"
                + " writable) or narrow fileNamePatterns/projectName, then retry.\n");
        return sb.toString();
    }

    static String preview(SearchReplacePlan plan, String previewId)
    {
        StringBuilder sb = new StringBuilder("Preview: ").append(plan.changes().size()).append(" file")
                .append(plan.changes().size() == 1 ? "" : "s").append(" would be modified (")
                .append(plan.totalMatches()).append(" matches, ").append(plan.totalReplacements())
                .append(" replacements). No files were changed.\n");
        sb.append("Scope: ").append(plan.request().scope()).append("\n");
        sb.append("Preview ID: ").append(previewId).append("\n");
        sb.append("To apply exactly these changes, call searchAndReplace again with the same containingText,"
                + " replacementText, fileNamePatterns and projectName and previewId=").append(previewId)
                .append(". One use; expires in 15 minutes; refused without writing anything if a listed file has"
                        + " changed.\n\nFiles:\n");
        appendChanges(sb, plan.changes());
        appendSkipped(sb, plan.skippedDerived());
        sb.append("\nDiff:\n");
        int shown = 0;
        for (Change change : plan.changes())
        {
            String diff = JavaMemberEditHelper.formatDiff(change.file().getFullPath().toString(),
                    change.snapshot().text(), change.newText());
            if (shown > 0 && sb.length() + diff.length() > MAX_DIFF_CHARS)
            {
                sb.append("[Diff truncated: ").append(plan.changes().size() - shown).append(" more file")
                        .append(plan.changes().size() - shown == 1 ? "" : "s")
                        .append(" not shown. Narrow fileNamePatterns or projectName to review every diff.]\n");
                break;
            }
            sb.append(diff);
            if (!diff.endsWith("\n"))
                sb.append("\n");
            shown++;
        }
        return sb.toString();
    }

    static String stale(String previewId, List<FileIssue> stale)
    {
        StringBuilder sb = new StringBuilder("Error: Preview ").append(previewId).append(" is stale: ")
                .append(stale.size()).append(" file").append(stale.size() == 1 ? "" : "s")
                .append(" changed or cannot be written since the preview. No files were changed.\n\n");
        appendIssues(sb, stale);
        sb.append("\nCreate a new preview with preview=true and review it again.\n");
        return sb.toString();
    }

    /** Success when {@code failed} is empty, otherwise a partial-failure report. */
    static String applied(SearchReplacePlan plan, List<Change> written, List<FileIssue> failed, String previewId)
    {
        StringBuilder sb = new StringBuilder();
        if (!failed.isEmpty())
            sb.append("Error: searchAndReplace partially applied: ").append(written.size()).append(" of ")
                    .append(written.size() + failed.size()).append(" files modified, ").append(failed.size())
                    .append(" failed. Modified files keep their previous content in Eclipse local history.\n");
        if (previewId != null)
            sb.append("Applied preview ").append(previewId).append(" exactly as previewed.\n");
        int matches = written.stream().mapToInt(Change::matchesFound).sum();
        int replacements = written.stream().mapToInt(Change::replacements).sum();
        sb.append("Modified ").append(written.size()).append(" file").append(written.size() == 1 ? "" : "s")
                .append(" (").append(matches).append(" matches, ").append(replacements).append(" replacements):\n\n");
        appendChanges(sb, written);
        if (!failed.isEmpty())
        {
            sb.append("\nFailed (not modified):\n");
            appendIssues(sb, failed);
        }
        appendSkipped(sb, plan.skippedDerived());
        return sb.toString();
    }

    static String path(IFile file)
    {
        String path = file.getFullPath().toString();
        return path.startsWith("/") ? path.substring(1) : path;
    }

    /** Drops the "Error: " prefix of a writer message so it reads well after a file path. */
    static String reason(Throwable e)
    {
        String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        return message.startsWith("Error: ") ? message.substring("Error: ".length()) : message;
    }

    private static void appendChanges(StringBuilder sb, List<Change> changes)
    {
        for (Change change : changes)
        {
            sb.append(path(change.file())).append(" - ").append(change.matchesFound()).append(" matches, ")
                    .append(change.replacements()).append(" replacements\n");
        }
    }

    private static void appendIssues(StringBuilder sb, List<FileIssue> issues)
    {
        for (FileIssue issue : issues)
            sb.append(path(issue.file())).append(" - ").append(issue.reason()).append("\n");
    }

    private static void appendSkipped(StringBuilder sb, List<Skipped> skipped)
    {
        if (skipped.isEmpty())
            return;
        sb.append("\nSkipped derived resources (never modified):\n");
        for (Skipped file : skipped)
            sb.append(path(file.file())).append(" - ").append(file.matchesFound()).append(" matches\n");
    }
}

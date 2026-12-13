package eclipsectlmcp.mcp.services;

import java.util.List;

import org.eclipse.core.resources.IFile;

/**
 * Validated plan of a workspace search and replace: the exact new text of every file to change, computed from a
 * {@link FileSnapshot}, plus the files refused or skipped. Nothing is written by building a plan.
 */
public record SearchReplacePlan(Request request, List<Change> changes, List<FileIssue> refused,
        List<Skipped> skippedDerived)
{
    public SearchReplacePlan
    {
        changes = List.copyOf(changes);
        refused = List.copyOf(refused);
        skippedDerived = List.copyOf(skippedDerived);
    }

    /** Normalized tool arguments; a preview is only applied with equal arguments. */
    public record Request(String containingText, String replacementText, List<String> fileNamePatterns,
            String projectName)
    {
        public Request
        {
            fileNamePatterns = List.copyOf(fileNamePatterns);
        }

        /** Human-readable search scope, e.g. "project 'P', files *.java". */
        public String scope()
        {
            String projects = projectName == null ? "all open projects" : "project '" + projectName + "'";
            String files = fileNamePatterns.isEmpty() ? "all files" : "files " + String.join(", ", fileNamePatterns);
            return projects + ", " + files + " (derived resources excluded)";
        }
    }

    /** One file to rewrite: the snapshot it was computed from and the exact new text. */
    public record Change(FileSnapshot snapshot, String newText, int matchesFound, int replacements)
    {
        public IFile file()
        {
            return snapshot.file();
        }
    }

    /** A file that cannot be changed, or whose write failed, with the reason. */
    public record FileIssue(IFile file, String reason)
    {
    }

    /** A derived resource that contains the text and was deliberately left untouched. */
    public record Skipped(IFile file, int matchesFound)
    {
    }

    public int totalMatches()
    {
        return changes.stream().mapToInt(Change::matchesFound).sum();
    }

    public int totalReplacements()
    {
        return changes.stream().mapToInt(Change::replacements).sum();
    }
}

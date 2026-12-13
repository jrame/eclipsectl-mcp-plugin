package eclipsectlmcp.mcp.services;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourceAttributes;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.ILog;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.e4.core.di.annotations.Creatable;
import org.eclipse.search.core.text.TextSearchEngine;
import org.eclipse.search.core.text.TextSearchMatchAccess;
import org.eclipse.search.core.text.TextSearchRequestor;
import org.eclipse.search.core.text.TextSearchScope;

import eclipsectlmcp.mcp.ToolExecution;
import eclipsectlmcp.mcp.services.SearchReplacePlan.Change;
import eclipsectlmcp.mcp.services.SearchReplacePlan.FileIssue;
import eclipsectlmcp.mcp.services.SearchReplacePlan.Request;
import eclipsectlmcp.mcp.services.SearchReplacePlan.Skipped;
import eclipsectlmcp.tools.ResourceUtilities;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

/**
 * Plain-text search and replace across the workspace.
 * <ol>
 * <li>{@link TextSearchEngine} finds the candidate files; any search error or cancellation aborts the call.</li>
 * <li>Every matched file is captured with {@link SafeFileWriter#capture} (unsaved editors and buffers, external
 * changes, invalid or unencodable text and read-only files are refused) and its new text computed. If any file is
 * refused, nothing is written.</li>
 * <li>Files are written one by one through {@link SafeFileWriter#write}: version re-checked atomically, local history
 * kept, charset, BOM and line endings preserved. A failure at this stage is reported per file.</li>
 * </ol>
 * Derived resources are never modified. {@code preview=true} stores the plan under a one-use ID instead of writing;
 * applying it writes exactly the previewed text and refuses the whole call if a previewed file changed meanwhile.
 */
@Creatable
@Singleton
public class SearchReplaceService
{
    @Inject
    private ILog logger;

    @Inject
    private SafeFileWriter writer;

    private final SearchReplacePreviewStore previews = new SearchReplacePreviewStore();

    /** Files written and files whose write failed. */
    record Outcome(List<Change> written, List<FileIssue> failed)
    {
    }

    /**
     * Tool entry point. Returns a human-readable report; refusals and partial failures go through
     * {@link ToolExecution#error}.
     */
    public String searchAndReplace(String containingText, String replacementText, String[] fileNamePatterns,
            String projectName, Boolean preview, String previewId)
    {
        try
        {
            Request request = request(containingText, replacementText, fileNamePatterns, projectName);
            if (previewId != null && !previewId.isBlank())
            {
                if (Boolean.TRUE.equals(preview))
                    return ToolExecution.error("Error: Pass either preview=true or previewId, not both."
                            + " No files were changed.");
                return applyPreview(request, previewId.trim());
            }
            SearchReplacePlan plan = plan(request);
            if (!plan.refused().isEmpty())
                return ToolExecution.error(SearchReplaceReport.refused(plan));
            if (plan.changes().isEmpty())
                return SearchReplaceReport.noMatches(plan);
            if (Boolean.TRUE.equals(preview))
                return SearchReplaceReport.preview(plan, previews.add(plan));
            return report(plan, write(plan.changes()), null);
        }
        catch (IllegalArgumentException | IllegalStateException e)
        {
            return ToolExecution.error(e.getMessage());
        }
        catch (RuntimeException e)
        {
            logger.error(e.getMessage(), e);
            return ToolExecution.error("Error: searchAndReplace failed: " + SearchReplaceReport.reason(e));
        }
    }

    /**
     * Direct replacement for Java callers: same checks, throws {@link IllegalStateException} with the report when a
     * file is refused or a write fails.
     */
    public List<Change> replaceAll(String containingText, String replacementText, String... fileNamePatterns)
    {
        SearchReplacePlan plan = plan(request(containingText, replacementText, fileNamePatterns, null));
        if (!plan.refused().isEmpty())
            throw new IllegalStateException(SearchReplaceReport.refused(plan));
        Outcome outcome = write(plan.changes());
        if (!outcome.failed().isEmpty())
            throw new IllegalStateException(SearchReplaceReport.applied(plan, outcome.written(), outcome.failed(), null));
        return outcome.written();
    }

    /** Number of previews currently stored (for tests and diagnostics). */
    int previewCount()
    {
        return previews.size();
    }

    static Request request(String containingText, String replacementText, String[] fileNamePatterns,
            String projectName)
    {
        if (containingText == null || containingText.isBlank())
            throw new IllegalArgumentException("Error: containingText must not be empty or blank. No files were changed.");
        if (replacementText == null)
            throw new IllegalArgumentException("Error: replacementText must not be null. No files were changed.");
        if (containingText.equals(replacementText))
            throw new IllegalArgumentException("Error: containingText and replacementText are identical; there is"
                    + " nothing to replace. No files were changed.");
        List<String> patterns = fileNamePatterns == null ? List.of()
                : Arrays.stream(fileNamePatterns).filter(Objects::nonNull).map(String::trim)
                        .filter(p -> !p.isEmpty()).toList();
        String project = projectName == null || projectName.isBlank() ? null : projectName.trim();
        return new Request(containingText, replacementText, patterns, project);
    }

    /** Searches, captures and computes every change; writes nothing. */
    SearchReplacePlan plan(Request request)
    {
        Map<IFile, Integer> matches = new HashMap<>();
        Map<IFile, Integer> derived = new HashMap<>();
        IResource[] roots = roots(request.projectName());
        if (roots.length > 0)
            search(request, roots, matches, derived);

        List<Change> changes = new ArrayList<>();
        List<FileIssue> refused = new ArrayList<>();
        for (IFile file : sorted(matches.keySet()))
        {
            try
            {
                changes.add(change(file, request, matches.get(file)));
            }
            catch (RuntimeException e)
            {
                refused.add(new FileIssue(file, SearchReplaceReport.reason(e)));
            }
        }
        List<Skipped> skipped = sorted(derived.keySet()).stream().map(f -> new Skipped(f, derived.get(f))).toList();
        return new SearchReplacePlan(request, changes, refused, skipped);
    }

    private String applyPreview(Request request, String previewId)
    {
        SearchReplacePlan plan = previews.take(previewId, request);
        List<FileIssue> stale = new ArrayList<>();
        for (Change change : plan.changes())
        {
            try
            {
                if (!writer.capture(change.file()).sameVersion(change.snapshot()))
                    stale.add(new FileIssue(change.file(), "changed since the preview."));
            }
            catch (RuntimeException e)
            {
                stale.add(new FileIssue(change.file(), SearchReplaceReport.reason(e)));
            }
        }
        if (!stale.isEmpty())
            return ToolExecution.error(SearchReplaceReport.stale(previewId, stale));
        return report(plan, write(plan.changes()), previewId);
    }

    private static String report(SearchReplacePlan plan, Outcome outcome, String previewId)
    {
        String report = SearchReplaceReport.applied(plan, outcome.written(), outcome.failed(), previewId);
        return outcome.failed().isEmpty() ? report : ToolExecution.error(report);
    }

    /** Each write re-checks its file's captured version; one failure does not stop the others. */
    private Outcome write(List<Change> changes)
    {
        List<Change> written = new ArrayList<>();
        List<FileIssue> failed = new ArrayList<>();
        for (Change change : changes)
        {
            try
            {
                writer.write(change.snapshot(), change.newText());
                written.add(change);
            }
            catch (RuntimeException e)
            {
                failed.add(new FileIssue(change.file(), SearchReplaceReport.reason(e)));
            }
        }
        return new Outcome(written, failed);
    }

    private Change change(IFile file, Request request, int matchesFound)
    {
        ResourceAttributes attributes = file.getResourceAttributes();
        if (attributes != null && attributes.isReadOnly())
            throw new IllegalStateException("is read-only. Make it writable before retrying.");
        FileSnapshot snapshot = writer.capture(file);
        int replacements = countOccurrences(snapshot.text(), request.containingText());
        if (replacements == 0)
            throw new IllegalStateException("matched during the search but its saved content no longer contains"
                    + " the text (it changed meanwhile). Retry the call.");
        String newText = snapshot.text().replace(request.containingText(), request.replacementText());
        snapshot.encode(newText); // refuses characters the file's charset cannot represent, before any write
        return new Change(snapshot, newText, matchesFound, replacements);
    }

    private void search(Request request, IResource[] roots, Map<IFile, Integer> matches, Map<IFile, Integer> derived)
    {
        Pattern fileNamePattern = ResourceUtilities.globPatternsToRegex(
                request.fileNamePatterns().toArray(String[]::new));
        // Derived resources are visited only to be reported as skipped.
        TextSearchScope scope = TextSearchScope.newSearchScope(roots, fileNamePattern, true);
        TextSearchRequestor requestor = new TextSearchRequestor()
        {
            @Override
            public boolean acceptFile(IFile file)
            {
                return file != null && file.isAccessible();
            }

            @Override
            public boolean acceptPatternMatch(TextSearchMatchAccess access)
            {
                IFile file = access.getFile();
                // The requestor may be called from several threads.
                synchronized (matches)
                {
                    (file.isDerived(IResource.CHECK_ANCESTORS) ? derived : matches).merge(file, 1, Integer::sum);
                }
                return true;
            }
        };
        IStatus status = TextSearchEngine.createDefault().search(scope, requestor,
                Pattern.compile(Pattern.quote(request.containingText())), new NullProgressMonitor());
        if (status != null && status.matches(IStatus.ERROR | IStatus.CANCEL))
            throw new IllegalStateException("Error: The text search did not complete, so the replacement could be"
                    + " incomplete. No files were changed.\n" + describe(status));
    }

    private static String describe(IStatus status)
    {
        StringBuilder sb = new StringBuilder();
        IStatus[] children = status.isMultiStatus() ? status.getChildren() : new IStatus[0];
        if (children.length == 0)
            children = new IStatus[] { status };
        for (IStatus child : children)
            if (child.matches(IStatus.ERROR | IStatus.CANCEL))
                sb.append("  - ").append(child.getMessage()).append("\n");
        return sb.toString();
    }

    private static IResource[] roots(String projectName)
    {
        if (projectName != null)
        {
            IProject project = ResourcesPlugin.getWorkspace().getRoot().getProject(projectName);
            if (!project.exists())
                throw new IllegalArgumentException("Error: Project '" + projectName + "' does not exist."
                        + " No files were changed.");
            if (!project.isOpen())
                throw new IllegalArgumentException("Error: Project '" + projectName + "' is closed."
                        + " No files were changed.");
            return new IResource[] { project };
        }
        return Arrays.stream(ResourcesPlugin.getWorkspace().getRoot().getProjects())
                .filter(p -> p.exists() && p.isOpen()).toArray(IResource[]::new);
    }

    private static List<IFile> sorted(java.util.Collection<IFile> files)
    {
        return files.stream().sorted(Comparator.comparing(f -> f.getFullPath().toString())).toList();
    }

    static int countOccurrences(String text, String needle)
    {
        int count = 0;
        for (int index = text.indexOf(needle); index >= 0; index = text.indexOf(needle, index + needle.length()))
            count++;
        return count;
    }
}

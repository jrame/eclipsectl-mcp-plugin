package eclipsectlmcp.mcp.services;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

import org.apache.commons.lang3.exception.ExceptionUtils;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.ILog;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.e4.core.di.annotations.Creatable;
import org.eclipse.search.core.text.TextSearchEngine;
import org.eclipse.search.core.text.TextSearchMatchAccess;
import org.eclipse.search.core.text.TextSearchRequestor;
import org.eclipse.search.core.text.TextSearchScope;

import eclipsectlmcp.mcp.ToolExecution;
import eclipsectlmcp.tools.ResourceUtilities;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

/**
 * Workspace file search based on Eclipse's {@link TextSearchEngine}.
 */
@Creatable
@Singleton
public class SearchService
{
    /**
     * Most results reported by a file search. The search stops once it has found one more, so a result list longer
     * than this limit means that the search was cut short (the extra result is not reported).
     */
    public static final int MAX_RESULTS = 1000;

    @Inject
    private ILog logger;

    @Inject
    private SearchReplaceService searchReplaceService;

    public record SearchResult(IFile file, int lineNumber, String lineContent)
    {
        /**
         * Returns a human-readable format: path:line - content
         * Example: HelloWorld/src/Main.java:42 - public static void main
         */
        @Override
        public String toString()
        {
            String path = file != null ? file.getFullPath().toString() : "<unknown>";
            // Remove leading slash from workspace-relative path
            if (path.startsWith("L/"))
            {
                path = path.substring(2);
            }
            else if (path.startsWith("/"))
            {
                path = path.substring(1);
            }

            return String.format("%s:%d - %s", path, lineNumber, lineContent.trim());
        }
    }

    public record SearchAndReplaceResult(IFile file, int matchesFound, int replacementsMade)
    {
        /**
         * Returns a human-readable format: path - N matches, N replacements
         */
        @Override
        public String toString()
        {
            String path = file != null ? file.getFullPath().toString() : "<unknown>";
            // Remove leading slash from workspace-relative path
            if (path.startsWith("L/"))
            {
                path = path.substring(2);
            }
            else if (path.startsWith("/"))
            {
                path = path.substring(1);
            }

            return String.format("%s - %d matches, %d replacements", path, matchesFound, replacementsMade);
        }
    }

    public SearchService()
    {
    }

    /**
     * Formats search results for human-readable CLI output.
     * Returns empty message if no results, or formatted list with summary. A list longer than
     * {@link #MAX_RESULTS} is reported as a search stopped at the limit, and only the first results are listed.
     */
    public static String formatSearchResults(List<SearchResult> results, String searchPattern)
    {
        if (results == null || results.isEmpty())
        {
            return "No results found for: " + searchPattern;
        }

        StringBuilder sb = new StringBuilder();
        boolean truncated = results.size() > MAX_RESULTS;
        if (truncated)
        {
            sb.append("Found more than ").append(MAX_RESULTS).append(" results for \"").append(searchPattern)
              .append("\" (search stopped; showing the first ").append(MAX_RESULTS)
              .append(". Narrow the text or the file name patterns to see the others):\n\n");
        }
        else
        {
            sb.append("Found ").append(results.size()).append(" result");
            if (results.size() != 1)
            {
                sb.append("s");
            }
            sb.append(" for \"").append(searchPattern).append("\":\n\n");
        }

        for (SearchResult result : truncated ? results.subList(0, MAX_RESULTS) : results)
        {
            sb.append(result.toString()).append("\n");
        }

        return sb.toString();
    }

    /**
     * Formats search and replace results for human-readable CLI output.
     */
    public static String formatReplaceResults(List<SearchAndReplaceResult> results)
    {
        if (results == null || results.isEmpty())
        {
            return "No files modified";
        }

        StringBuilder sb = new StringBuilder();
        int totalMatches = results.stream().mapToInt(SearchAndReplaceResult::matchesFound).sum();
        int totalReplacements = results.stream().mapToInt(SearchAndReplaceResult::replacementsMade).sum();

        sb.append("Modified ").append(results.size()).append(" file");
        if (results.size() != 1)
        {
            sb.append("s");
        }
        sb.append(" (").append(totalMatches).append(" matches, ");
        sb.append(totalReplacements).append(" replacements):\n\n");

        for (SearchAndReplaceResult result : results)
        {
            sb.append(result.toString()).append("\n");
        }

        return sb.toString();
    }

    /**
     * Plain substring search (not regex).
     */
    public List<SearchResult> fileSearch(String containingText, String... fileNamePatterns)
    {
        if (containingText == null || containingText.isBlank())
        {
            throw new IllegalArgumentException("containingText must not be null/blank");
        }

        return search(Pattern.compile(Pattern.quote(containingText)), fileNamePatterns);
    }

    /**
     * Regex search using Java {@link Pattern} syntax.
     */
    public List<SearchResult> fileSearchRegExp(String pattern, String... fileNamePatterns)
    {
        if (pattern == null || pattern.isBlank())
        {
            throw new IllegalArgumentException("pattern must not be null/blank");
        }

        return search(Pattern.compile(pattern), fileNamePatterns);
    }

    /**
     * Search and replace across all open projects (plain substring, every occurrence), delegated to
     * {@link SearchReplaceService}: every matched file is validated before anything is written, writes are guarded
     * and keep local history, derived resources are skipped.
     *
     * @param containingText Plain text to find
     * @param replacementText Replacement (can be empty but not null)
     * @param fileNamePatterns Optional glob patterns like "*.java" (empty => all files)
     * @throws IllegalStateException with a per-file report when a file is refused or a write fails
     */
    public List<SearchAndReplaceResult> searchAndReplace(String containingText, String replacementText,
            String... fileNamePatterns)
    {
        if (containingText == null || containingText.isBlank())
        {
            throw new IllegalArgumentException("containingText must not be null/blank");
        }
        return searchReplaceService.replaceAll(containingText, replacementText, fileNamePatterns).stream()
                .map(change -> new SearchAndReplaceResult(change.file(), change.matchesFound(), change.replacements()))
                .toList();
    }

    private List<SearchResult> search(Pattern pattern, String... fileNamePatterns)
    {
        Objects.requireNonNull(pattern, "pattern");

        IResource[] roots = getOpenProjectsAsRoots();
        if (roots.length == 0)
        {
            return List.of();
        }

        // Use core TextSearchScope to avoid UI bundle dependency.
        // In this Eclipse version TextSearchScope.newSearchScope expects a regex Pattern.
        Pattern fileNamePattern = ResourceUtilities.globPatternsToRegex(fileNamePatterns);
        TextSearchScope scope = TextSearchScope.newSearchScope(roots, fileNamePattern, true);
        TextSearchEngine engine = TextSearchEngine.createDefault();

        List<SearchResult> results = new ArrayList<>();
        SearchTextSnapshot.Cache<IFile> snapshots = new SearchTextSnapshot.Cache<>();
        // Stops at the MCP time limit, and once more than MAX_RESULTS were found (this bounds the cached texts too).
        IProgressMonitor monitor = ToolExecution.monitor();

        TextSearchRequestor requestor = new TextSearchRequestor()
        {
            @Override
            public boolean acceptFile(IFile file) throws CoreException
            {
                return file != null && file.isAccessible();
            }

            @Override
            public boolean acceptPatternMatch(TextSearchMatchAccess matchAccess) throws CoreException
            {
                IFile file = matchAccess.getFile();

                // Capture the engine's exact UTF-16 content once per file, not a later disk version.
                SearchTextSnapshot snapshot = snapshots.get(file,
                        () -> matchAccess.getFileContent(0, matchAccess.getFileContentLength()));
                SearchTextSnapshot.LineInfo lineInfo = snapshot.lineAt(matchAccess.getMatchOffset());
                synchronized (results)
                {
                    if (results.size() > MAX_RESULTS)
                    {
                        return false;
                    }
                    results.add(new SearchResult(file, lineInfo.lineNumber(), lineInfo.lineContent()));
                    if (results.size() > MAX_RESULTS)
                    {
                        monitor.setCanceled(true);
                        return false;
                    }
                }
                return true;
            }
        };

        try
        {
            engine.search(scope, requestor, pattern, monitor);
            synchronized (results)
            {
                // An engine that returns instead of throwing on cancellation leaves partial results.
                if (results.size() <= MAX_RESULTS)
                {
                    ToolExecution.checkCancelled();
                }
            }
            return results;
        }
        catch (OperationCanceledException e)
        {
            synchronized (results)
            {
                if (results.size() > MAX_RESULTS)
                {
                    return results;
                }
            }
            throw e;
        }
        catch (Exception e)
        {
            logger.error(e.getMessage(), e);
            throw new RuntimeException("Error searching files: " + ExceptionUtils.getRootCauseMessage(e), e);
        }
    }

    private static IResource[] getOpenProjectsAsRoots()
    {
        IProject[] projects = ResourcesPlugin.getWorkspace().getRoot().getProjects();
        List<IResource> roots = new ArrayList<>();
        for (IProject project : projects)
        {
            if (project != null && project.exists() && project.isOpen())
            {
                roots.add(project);
            }
        }
        return roots.toArray(IResource[]::new);
    }
}

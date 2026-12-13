package eclipsectlmcp.mcp.services;

import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.UUID;

/**
 * Bounded, thread-safe cache of search-and-replace previews, with the same rules as the refactoring previews
 * ({@link RefactoringPreviewStore}): at most 20 previews, 15 minutes, one use per token.
 */
public final class SearchReplacePreviewStore
{
    static final int MAX_PREVIEWS = 20;
    static final Duration LIFETIME = Duration.ofMinutes(15);

    private record Entry(SearchReplacePlan plan, long expires)
    {
    }

    private final Clock clock;
    private final LinkedHashMap<String, Entry> previews = new LinkedHashMap<>();

    public SearchReplacePreviewStore()
    {
        this(Clock.systemUTC());
    }

    public SearchReplacePreviewStore(Clock clock)
    {
        this.clock = clock;
    }

    /** Stores a plan and returns its one-use preview ID, evicting the oldest preview when full. */
    public synchronized String add(SearchReplacePlan plan)
    {
        expire();
        while (previews.size() >= MAX_PREVIEWS)
            previews.pollFirstEntry();
        String id = UUID.randomUUID().toString();
        previews.put(id, new Entry(plan, clock.millis() + LIFETIME.toMillis()));
        return id;
    }

    /**
     * Removes and returns the plan of a preview created with the same arguments. A preview whose arguments differ is
     * refused and kept, so the caller can retry with the original arguments.
     */
    public synchronized SearchReplacePlan take(String id, SearchReplacePlan.Request request)
    {
        expire();
        Entry entry = previews.get(id);
        if (entry == null)
            throw new IllegalArgumentException("Error: Unknown, expired or already used previewId '" + id
                    + "'. Create a new preview with preview=true. No files were changed.");
        SearchReplacePlan.Request previewed = entry.plan().request();
        if (!previewed.equals(request))
            throw new IllegalArgumentException("Error: previewId '" + id
                    + "' was created with different arguments (containingText, replacementText, fileNamePatterns or"
                    + " projectName). Pass exactly the previewed arguments: " + describe(previewed)
                    + ". No files were changed.");
        previews.remove(id);
        return entry.plan();
    }

    public synchronized int size()
    {
        expire();
        return previews.size();
    }

    public synchronized void clear()
    {
        previews.clear();
    }

    private void expire()
    {
        long now = clock.millis();
        previews.values().removeIf(entry -> entry.expires() <= now);
    }

    private static String describe(SearchReplacePlan.Request request)
    {
        return "containingText=\"" + request.containingText() + "\", replacementText=\"" + request.replacementText()
                + "\", " + request.scope();
    }
}

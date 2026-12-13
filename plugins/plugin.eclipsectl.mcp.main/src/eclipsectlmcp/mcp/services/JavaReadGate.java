package eclipsectlmcp.mcp.services;

import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.resources.IFile;

import eclipsectlmcp.mcp.services.LineRangeRemover.Range;

/**
 * Records which version of a Java file {@code readJava} showed, so that {@code writeJava}, {@code removeJava} and
 * {@code removeLines} only modify a file whose current content was read.
 * <ul>
 * <li>Files are keyed by their canonical Eclipse path ({@code /Project/src/...}), whatever path form the tools got.</li>
 * <li>A read is bound to the SHA-256 of the file bytes: once the file changes, by any tool, editor or external
 * program, the read no longer authorizes a write.</li>
 * <li>A read remembers the types whose structure was shown and the source lines that were shown, so a write is
 * refused for a type or lines the client never saw.</li>
 * <li>A successful write authorized by a read moves the read to the written version (the client saw the diff); line
 * numbers may have shifted, so it keeps no visible lines.</li>
 * <li>At most {@link #MAX_ENTRIES} files are remembered (least recently used first out); only digests, type names
 * and line ranges are kept, never file contents.</li>
 * </ul>
 * <p>The gate is shared by all clients of one MCP server. Clients that need isolation pass the version token printed
 * by {@code readJava} as {@code expectedVersion}: that check is stateless and does not use the gate.</p>
 */
final class JavaReadGate
{
    static final int MAX_ENTRIES = 256;
    /** Minimum number of hex digits accepted in an {@code expectedVersion} token. */
    static final int TOKEN_LENGTH = 12;

    /**
     * What a read showed: the version digest, the qualified names of the types whose structure was shown
     * ({@code null} for every type of the file) and the 1-based source line ranges shown.
     */
    record Read(byte[] digest, Set<String> types, List<Range> lines)
    {
        Read
        {
            digest = digest.clone();
            types = types == null ? null : Set.copyOf(types);
            lines = List.copyOf(lines);
        }

        boolean covers(String typeName)
        {
            return types == null || types.stream().anyMatch(type -> typeName.equals(type) || typeName.startsWith(type + "."));
        }
    }

    private final Map<String, Read> reads = new LinkedHashMap<>(16, 0.75f, true)
    {
        private static final long serialVersionUID = 1L;

        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Read> eldest)
        {
            return size() > MAX_ENTRIES;
        }
    };

    /** Short version token of a digest, as printed by readJava and the write tools. */
    static String token(byte[] digest)
    {
        return HexFormat.of().formatHex(digest, 0, TOKEN_LENGTH / 2);
    }

    static String key(IFile file)
    {
        return file.getFullPath().toString();
    }

    synchronized void recordRead(IFile file, byte[] digest, Set<String> types, List<Range> lines)
    {
        reads.put(key(file), new Read(digest, types, lines));
    }

    /**
     * Moves a read to the version a write produced. Only call it for a write that {@code read} authorized: a write
     * checked by {@code expectedVersion} leaves the gate alone, so other reads of the old version become stale.
     */
    synchronized void recordWrite(IFile file, Read read, byte[] newDigest)
    {
        if (read != null)
            reads.put(key(file), new Read(newDigest, read.types(), List.of()));
    }

    /**
     * Checks that the snapshot is the version the client read.
     *
     * @return the read that authorizes the write, or {@code null} when {@code expectedVersion} was given and matches
     * @throws IllegalStateException when the file was not read, or changed since it was read
     */
    synchronized Read require(FileSnapshot snapshot, String expectedVersion)
    {
        IFile file = snapshot.file();
        String path = key(file);
        String current = HexFormat.of().formatHex(snapshot.digest());
        if (expectedVersion != null && !expectedVersion.isBlank())
        {
            String expected = expectedVersion.trim().toLowerCase(Locale.ROOT);
            if (expected.length() < TOKEN_LENGTH || !current.startsWith(expected))
                throw new IllegalStateException("Error: '" + path + "' is at version " + current.substring(0, TOKEN_LENGTH)
                        + ", not " + expectedVersion.trim() + ": it changed since that version was read (or the token is "
                        + "invalid). Call readJava again and retry. No changes were written.");
            return null;
        }
        Read read = reads.get(path);
        if (read == null)
            throw new IllegalStateException("Error: You must call readJava on this file before modifying it. Call readJava('"
                    + path + "') first to inspect the class structure. No changes were written.");
        if (!Arrays.equals(read.digest(), snapshot.digest()))
            throw new IllegalStateException("Error: '" + path + "' changed since the last readJava (read version "
                    + token(read.digest()) + ", current version " + current.substring(0, TOKEN_LENGTH)
                    + "). Call readJava again before modifying it. No changes were written.");
        return read;
    }

    /** Refuses a write to a type whose structure the read did not show; {@code read == null} skips the check. */
    static void requireType(Read read, IFile file, String typeName)
    {
        if (read != null && !read.covers(typeName))
            throw new IllegalStateException("Error: The last readJava of '" + key(file) + "' showed "
                    + String.join(", ", read.types().stream().sorted().toList()) + ", not " + typeName
                    + ". Call readJava for that type (or the whole file) first. No changes were written.");
    }

    /** Refuses to remove lines that the read did not show; {@code read == null} skips the check. */
    static void requireLines(Read read, IFile file, List<Range> ranges)
    {
        if (read == null)
            return;
        for (Range range : ranges)
            if (!covered(read.lines(), range))
            {
                String shown = read.lines().isEmpty() ? "no source lines (outline mode, or only the diff of a write)"
                        : "lines " + String.join(", ", read.lines().stream().map(Range::toString).toList());
                throw new IllegalStateException("Error: Line" + (range.start() == range.end() ? " " : "s ") + range
                        + " of '" + key(file) + "' " + (range.start() == range.end() ? "was" : "were")
                        + " not shown by the last readJava of the current version, which showed " + shown
                        + ". Call readJava without mode=outline (with the right className, or none) before removeLines. "
                        + "No changes were written.");
            }
    }

    private static boolean covered(List<Range> shown, Range range)
    {
        int next = range.start();
        // Shown ranges are sorted and merged, so one forward pass is enough.
        for (Range candidate : shown)
            if (candidate.start() <= next && candidate.end() >= next)
                next = candidate.end() + 1;
        return next > range.end();
    }

    /** @return {@code true} if a read was recorded for this canonical path */
    synchronized boolean reset(String path)
    {
        return reads.remove(path) != null;
    }

    synchronized int resetAll()
    {
        int count = reads.size();
        reads.clear();
        return count;
    }

    synchronized int size()
    {
        return reads.size();
    }
}

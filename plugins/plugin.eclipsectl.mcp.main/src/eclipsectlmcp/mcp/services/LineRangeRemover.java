package eclipsectlmcp.mcp.services;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Removes 1-based, inclusive line ranges from a text for {@code removeLines}.
 * <p>The specification ({@code "1-5,65,100-105"}) is fully validated against the text before anything is removed:
 * malformed items, line 0 and lines past the end of the text are refused. Duplicate, overlapping, nested and adjacent
 * ranges are merged, and every range is removed from the original text, so one range never shifts another. Each
 * removed line takes its own line delimiter with it; the remaining delimiters are untouched, and a text without a
 * final delimiter still has none afterwards.</p>
 */
final class LineRangeRemover
{
    /** Inclusive, 1-based line range. */
    record Range(int start, int end)
    {
        @Override
        public String toString()
        {
            return start == end ? Integer.toString(start) : start + "-" + end;
        }
    }

    /** Text after removal and the merged ranges that were removed, in ascending order. */
    record Result(String source, List<Range> removed)
    {
        String describe()
        {
            int count = removed.stream().mapToInt(range -> range.end() - range.start() + 1).sum();
            return count + (count == 1 ? " line" : " lines") + " ("
                    + String.join(", ", removed.stream().map(Range::toString).toList()) + ")";
        }
    }

    private LineRangeRemover()
    {
    }

    /**
     * @throws IllegalArgumentException with a readable message when the specification is invalid or refers to lines
     *         that the text does not have; nothing is removed then
     */
    static Result remove(String text, String spec)
    {
        List<int[]> lines = lines(text);
        List<Range> ranges = parse(spec);
        for (Range range : ranges)
            if (range.end() > lines.size())
                throw new IllegalArgumentException("Error: Line " + (range.start() == range.end() ? "" : "range ")
                        + "'" + range + "' is beyond the end of the file (" + lines.size()
                        + (lines.size() == 1 ? " line" : " lines") + "). No changes were written.");
        List<Range> merged = merge(ranges);

        StringBuilder result = new StringBuilder(text.length());
        int copied = 0;
        for (Range range : merged)
        {
            int from = lines.get(range.start() - 1)[0];
            int to = lines.get(range.end() - 1)[2];
            boolean lastLineWithoutDelimiter = range.end() == lines.size() && lines.get(range.end() - 1)[1] == to;
            if (lastLineWithoutDelimiter && range.start() > 1)
                // Also drop the delimiter of the kept line before, so the text still has no final delimiter.
                from = lines.get(range.start() - 2)[1];
            result.append(text, copied, from);
            copied = to;
        }
        result.append(text, copied, text.length());
        return new Result(result.toString(), merged);
    }

    /** Parses and validates the specification; the ranges are returned as written (not merged). */
    static List<Range> parse(String spec)
    {
        if (spec == null || spec.isBlank())
            throw new IllegalArgumentException("Error: lines cannot be empty. No changes were written.");
        List<Range> ranges = new ArrayList<>();
        for (String item : spec.split(",", -1))
        {
            String part = item.trim();
            int dash = part.indexOf('-');
            int start = dash < 0 ? number(part, spec) : number(part.substring(0, dash), spec);
            int end = dash < 0 ? start : number(part.substring(dash + 1), spec);
            if (end < start)
                throw new IllegalArgumentException("Error: Invalid line range '" + part + "' in '" + spec
                        + "': the end is before the start. No changes were written.");
            ranges.add(new Range(start, end));
        }
        return ranges;
    }

    /** Sorts the ranges and merges duplicate, overlapping, nested and adjacent ones. */
    static List<Range> merge(List<Range> ranges)
    {
        List<Range> sorted = new ArrayList<>(ranges);
        sorted.sort(Comparator.comparingInt(Range::start).thenComparingInt(Range::end));
        List<Range> merged = new ArrayList<>();
        for (Range range : sorted)
        {
            Range previous = merged.isEmpty() ? null : merged.get(merged.size() - 1);
            if (previous != null && range.start() <= previous.end() + 1)
                merged.set(merged.size() - 1, new Range(previous.start(), Math.max(previous.end(), range.end())));
            else
                merged.add(range);
        }
        return merged;
    }

    private static int number(String value, String spec)
    {
        String trimmed = value.trim();
        int number;
        try
        {
            number = trimmed.chars().allMatch(Character::isDigit) ? Integer.parseInt(trimmed) : -1;
        }
        catch (NumberFormatException e)
        {
            number = -1;
        }
        if (number < 1)
            throw new IllegalArgumentException("Error: Invalid line number '" + trimmed + "' in '" + spec
                    + "'. Lines are 1-based, e.g. '1-5,65,100-105'. No changes were written.");
        return number;
    }

    /**
     * Lines of the text as {start, end of content, start of next line} offsets, for CRLF, LF and CR delimiters.
     * A final delimiter does not start an extra line; an empty text has no line.
     */
    static List<int[]> lines(String text)
    {
        List<int[]> lines = new ArrayList<>();
        int start = 0;
        int length = text.length();
        for (int i = 0; i < length; i++)
        {
            char c = text.charAt(i);
            if (c != '\n' && c != '\r')
                continue;
            int next = c == '\r' && i + 1 < length && text.charAt(i + 1) == '\n' ? i + 2 : i + 1;
            lines.add(new int[] { start, i, next });
            start = next;
            i = next - 1;
        }
        if (start < length)
            lines.add(new int[] { start, length, length });
        return lines;
    }
}

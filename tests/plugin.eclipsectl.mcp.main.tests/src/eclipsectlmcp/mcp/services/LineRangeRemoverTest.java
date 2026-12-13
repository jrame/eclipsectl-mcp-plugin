package eclipsectlmcp.mcp.services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import eclipsectlmcp.mcp.services.LineRangeRemover.Range;

/** Validation, merging and exact results of {@link LineRangeRemover}. */
public class LineRangeRemoverTest
{
    private static final String SIX = "1\n2\n3\n4\n5\n6\n";

    private static String remove(String text, String spec)
    {
        return LineRangeRemover.remove(text, spec).source();
    }

    private static void assertRefused(String text, String spec, String expected)
    {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> LineRangeRemover.remove(text, spec));
        assertTrue(error.getMessage().contains(expected), error.getMessage());
        assertTrue(error.getMessage().contains("No changes were written"), error.getMessage());
    }

    @Test
    void overlappingRangesAreMergedAndKeepTheFollowingLine()
    {
        LineRangeRemover.Result result = LineRangeRemover.remove(SIX, "2-4,4-5");
        assertEquals("1\n6\n", result.source());
        assertEquals(List.of(new Range(2, 5)), result.removed());
        assertEquals("4 lines (2-5)", result.describe());
    }

    @Test
    void duplicateNestedAndAdjacentRangesAreMerged()
    {
        assertEquals("1\n3\n4\n5\n6\n", remove(SIX, "2,2,2-2"));
        assertEquals("1\n6\n", remove(SIX, "2-5,3-4"));
        assertEquals("1\n6\n", remove(SIX, "2-3,4-5"));
        assertEquals(List.of(new Range(1, 2), new Range(4, 6)),
                LineRangeRemover.merge(LineRangeRemover.parse("5-6, 4 ,1-2,2")));
    }

    @Test
    void rangesReferToTheOriginalLinesInAnyOrder()
    {
        LineRangeRemover.Result result = LineRangeRemover.remove(SIX, "5,1,3");
        assertEquals("2\n4\n6\n", result.source());
        assertEquals("3 lines (1, 3, 5)", result.describe());
    }

    @Test
    void whitespaceAroundNumbersIsAccepted()
    {
        assertEquals("1\n5\n6\n", remove(SIX, " 2 - 4 "));
    }

    @Test
    void invalidSpecificationsAreRefused()
    {
        assertRefused(SIX, "0", "Invalid line number '0'");
        assertRefused(SIX, "-1", "Invalid line number ''");
        assertRefused(SIX, "a", "Invalid line number 'a'");
        assertRefused(SIX, "1-", "Invalid line number ''");
        assertRefused(SIX, "1,,2", "Invalid line number ''");
        assertRefused(SIX, "2,", "Invalid line number ''");
        assertRefused(SIX, "1-2-3", "Invalid line number '2-3'");
        assertRefused(SIX, "99999999999", "Invalid line number '99999999999'");
        assertRefused(SIX, "4-2", "the end is before the start");
        assertRefused(SIX, " ", "lines cannot be empty");
    }

    @Test
    void linesPastTheEndAreRefusedInsteadOfTruncated()
    {
        assertRefused(SIX, "5-7", "Line range '5-7' is beyond the end of the file (6 lines)");
        assertRefused(SIX, "1,7", "Line '7' is beyond the end of the file (6 lines)");
        // The final line delimiter does not start a 7th line.
        assertRefused(SIX, "7", "(6 lines)");
        assertRefused("", "1", "(0 lines)");
        assertRefused("only", "2", "(1 line)");
    }

    @Test
    void crlfDelimitersArePreserved()
    {
        assertEquals("a\r\nd\r\n", remove("a\r\nb\r\nc\r\nd\r\n", "2-3"));
        assertEquals("a\r\nb\r\n", remove("a\r\nb\r\nc\r\n", "3"));
    }

    @Test
    void mixedAndCarriageReturnDelimitersArePreserved()
    {
        assertEquals("a\rc", remove("a\rb\rc", "2"));
        assertEquals("a\r\nc\rd\n", remove("a\r\nb\nc\rd\n", "2"));
    }

    @Test
    void textWithoutFinalDelimiterStillHasNone()
    {
        assertEquals("a\nb", remove("a\nb\nc", "3"));
        assertEquals("a", remove("a\nb\nc", "2-3"));
        assertEquals("a\r\nb", remove("a\r\nb\r\nc", "3"));
        assertEquals("b\nc", remove("a\nb\nc", "1"));
        assertEquals("a\nc", remove("a\nb\nc", "2"));
        assertEquals("", remove("a\nb\nc", "1-3"));
        assertEquals("b", remove("a\nb\nc", "1,3"));
    }

    @Test
    void textWithFinalDelimiterKeepsIt()
    {
        assertEquals("a\n", remove("a\nb\n", "2"));
        assertEquals("", remove("a\nb\n", "1-2"));
    }

    @Test
    void blankLinesAreLines()
    {
        assertEquals("a\n\nc\n", remove("a\n\n\nc\n", "2"));
        assertEquals("a\nc\n", remove("a\n\n\nc\n", "2-3"));
    }
}

package eclipsectlmcp.mcp.services;

import java.util.List;
import java.util.Map;

import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.core.ToolFactory;
import org.eclipse.jdt.core.compiler.IScanner;
import org.eclipse.jdt.core.compiler.ITerminalSymbols;
import org.eclipse.jdt.core.compiler.InvalidInputException;
import org.eclipse.jdt.core.dom.ASTNode;
import org.eclipse.jdt.core.dom.AbstractTypeDeclaration;
import org.eclipse.jdt.core.dom.Comment;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.EnumDeclaration;
import org.eclipse.jdt.core.dom.StructuralPropertyDescriptor;
import org.eclipse.jdt.core.formatter.DefaultCodeFormatterConstants;

/**
 * Positions and layout of a parsed Java source: type braces found with the JDT scanner (so braces in Javadoc,
 * comments, annotations or strings are never mistaken for the body), line indentation, line delimiter and
 * re-indentation of inserted code.
 */
final class JavaSourceLayout
{
    final String source;
    final CompilationUnit unit;
    final String delimiter;
    private final char[] chars;

    JavaSourceLayout(String source, CompilationUnit unit)
    {
        this.source = source;
        this.unit = unit;
        this.chars = source.toCharArray();
        this.delimiter = delimiter(source);
    }

    static String delimiter(String text)
    {
        for (int i = 0; i < text.length(); i++)
        {
            char c = text.charAt(i);
            if (c == '\n')
                return "\n";
            if (c == '\r')
                return i + 1 < text.length() && text.charAt(i + 1) == '\n' ? "\r\n" : "\r";
        }
        return System.lineSeparator();
    }

    /** Formatter indentation settings: tabs or spaces, tab width and one indentation level. */
    record IndentStyle(boolean tabs, int tabWidth, String unit)
    {
        static IndentStyle of(Map<String, String> options)
        {
            boolean tabs = JavaCore.TAB.equals(options.get(DefaultCodeFormatterConstants.FORMATTER_TAB_CHAR));
            int tabWidth = number(options.get(DefaultCodeFormatterConstants.FORMATTER_TAB_SIZE), 4);
            int indentWidth = number(options.get(DefaultCodeFormatterConstants.FORMATTER_INDENTATION_SIZE), tabWidth);
            return new IndentStyle(tabs, tabWidth, tabs ? "\t" : " ".repeat(indentWidth));
        }

        /** Tabs when the indentation receiving the code uses tabs, or is empty and the formatter uses tabs. */
        boolean tabsFor(String indent)
        {
            return indent.isEmpty() ? tabs : indent.indexOf('\t') >= 0;
        }

        private static int number(String value, int fallback)
        {
            try
            {
                int number = Integer.parseInt(value);
                return number > 0 ? number : fallback;
            }
            catch (NumberFormatException e)
            {
                return fallback;
            }
        }
    }

    static int end(ASTNode node)
    {
        return node.getStartPosition() + node.getLength();
    }

    /** Whitespace before {@code offset} on its line, or {@code null} when other text precedes it. */
    String lineIndentAt(int offset)
    {
        int start = offset;
        while (start > 0 && (chars[start - 1] == ' ' || chars[start - 1] == '\t'))
            start--;
        if (start > 0 && chars[start - 1] != '\n' && chars[start - 1] != '\r')
            return null;
        return source.substring(start, offset);
    }

    /** Offset of the '{' opening the body of {@code type}, found after its last header element. */
    int openingBrace(AbstractTypeDeclaration type)
    {
        int from = end(type.getName());
        for (Object item : type.structuralPropertiesForType())
        {
            StructuralPropertyDescriptor property = (StructuralPropertyDescriptor) item;
            if (property == type.getBodyDeclarationsProperty() || property == type.getJavadocProperty()
                    || property == EnumDeclaration.ENUM_CONSTANTS_PROPERTY)
                continue;
            Object value = type.getStructuralProperty(property);
            if (value instanceof ASTNode node)
                from = Math.max(from, end(node));
            else if (value instanceof List<?> nodes)
                for (Object child : nodes)
                    if (child instanceof ASTNode node)
                        from = Math.max(from, end(node));
        }
        int brace = findToken(from, end(type), ITerminalSymbols.TokenNameLBRACE);
        if (brace < 0)
            throw new IllegalArgumentException("Error: Could not find the opening brace of type '"
                    + type.getName().getIdentifier() + "'. Fix its syntax errors first. No changes were written.");
        return brace;
    }

    /** Offset of the '}' closing {@code type}. */
    int closingBrace(AbstractTypeDeclaration type)
    {
        int close = end(type) - 1;
        if (close < 0 || close >= chars.length || chars[close] != '}')
            throw new IllegalArgumentException("Error: Type '" + type.getName().getIdentifier()
                    + "' has no closing brace. Fix its syntax errors first. No changes were written.");
        return close;
    }

    /** Start offset of the first token of the given kind in [from, to), ignoring comments; -1 if none. */
    int findToken(int from, int to, int tokenKind)
    {
        String level = JavaCore.latestSupportedJavaVersion();
        IScanner scanner = ToolFactory.createScanner(false, false, false, level, level);
        scanner.setSource(chars);
        scanner.resetTo(from, to - 1);
        try
        {
            for (int token = scanner.getNextToken(); token != ITerminalSymbols.TokenNameEOF;
                    token = scanner.getNextToken())
                if (token == tokenKind)
                    return scanner.getCurrentTokenStartPosition();
        }
        catch (InvalidInputException e)
        {
            return -1;
        }
        return -1;
    }

    /** End of a comment that follows {@code offset} on the same line, or {@code offset} when there is none. */
    int sameLineCommentEnd(int offset)
    {
        for (Object item : unit.getCommentList())
        {
            Comment comment = (Comment) item;
            int start = comment.getStartPosition();
            if (start < offset)
                continue;
            for (int i = offset; i < start; i++)
                if (chars[i] != ' ' && chars[i] != '\t')
                    return offset;
            return end(comment);
        }
        return offset;
    }

    /** Range [start, end) of a declaration with its same-line trailing comment. */
    int[] declarationRange(ASTNode node)
    {
        return new int[] { node.getStartPosition(), sameLineCommentEnd(end(node)) };
    }

    /**
     * Range [start, end) of a declaration with its same-line trailing comment and the comments just above it: each
     * starts its own line and no blank line separates it from what follows.
     */
    int[] extendedRange(ASTNode node)
    {
        int start = node.getStartPosition();
        List<?> comments = unit.getCommentList();
        for (int i = comments.size() - 1; i >= 0; i--)
        {
            Comment comment = (Comment) comments.get(i);
            if (end(comment) > start)
                continue;
            int lineBreaks = 0;
            for (int k = end(comment); k < start; k++)
            {
                char c = chars[k];
                if (c == '\n' || c == '\r' && (k + 1 >= start || chars[k + 1] != '\n'))
                    lineBreaks++;
                else if (c != ' ' && c != '\t' && c != '\r')
                    lineBreaks = Integer.MAX_VALUE;
                if (lineBreaks > 1)
                    break;
            }
            if (lineBreaks > 1 || lineIndentAt(comment.getStartPosition()) == null)
                break;
            start = comment.getStartPosition();
        }
        return new int[] { start, sameLineCommentEnd(end(node)) };
    }

    /** Text of [start, end) re-indented for the target text: see {@link #reindent}. */
    String text(int start, int end, String indent, IndentStyle style, String targetDelimiter)
    {
        return reindent(source.substring(start, end), lineIndentAt(start), indent, style.tabsFor(indent),
                style.tabWidth(), targetDelimiter);
    }

    /**
     * Re-indents code whose first line starts at a known column: each following line keeps its indentation relative
     * to {@code base} (measured in columns, then written with tabs or spaces like the target) after {@code indent}.
     * The first line is returned unindented (callers place it). When {@code base} is unknown and the code ends with a
     * closing brace line, that line's indentation is used as the base. Line delimiters become
     * {@code targetDelimiter}; blank lines become empty.
     */
    static String reindent(String code, String base, String indent, boolean tabs, int tabWidth,
            String targetDelimiter)
    {
        String[] lines = code.split("\r\n|\r|\n", -1);
        if ((base == null || base.isEmpty()) && lines.length > 1 && lines[lines.length - 1].strip().startsWith("}"))
            base = leadingWhitespace(lines[lines.length - 1]);
        int baseWidth = width(base == null ? "" : base, tabWidth);
        StringBuilder out = new StringBuilder(lines[0]);
        for (int i = 1; i < lines.length; i++)
        {
            out.append(targetDelimiter);
            String line = lines[i];
            if (line.isBlank())
                continue;
            String leading = leadingWhitespace(line);
            int relative = Math.max(0, width(leading, tabWidth) - baseWidth);
            out.append(indent)
                    .append(tabs ? "\t".repeat(relative / tabWidth) + " ".repeat(relative % tabWidth) : " ".repeat(relative))
                    .append(line, leading.length(), line.length());
        }
        return out.toString();
    }

    private static int width(String whitespace, int tabWidth)
    {
        int width = 0;
        for (int i = 0; i < whitespace.length(); i++)
            width = whitespace.charAt(i) == '\t' ? width + tabWidth - width % tabWidth : width + 1;
        return width;
    }

    private static String leadingWhitespace(String line)
    {
        int i = 0;
        while (i < line.length() && (line.charAt(i) == ' ' || line.charAt(i) == '\t'))
            i++;
        return line.substring(0, i);
    }
}

package eclipsectlmcp.mcp.services;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.eclipse.jdt.core.compiler.IProblem;
import org.eclipse.jdt.core.dom.AbstractTypeDeclaration;
import org.eclipse.jdt.core.dom.BodyDeclaration;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.ImportDeclaration;

import eclipsectlmcp.mcp.services.LineRangeRemover.Range;

/**
 * Text returned by {@code readJava}: a header (canonical path, version token, line count, package, imports, syntax
 * errors and warnings), the structure of the selected types and the source lines with their real 1-based numbers.
 * <p>Line numbers and source lines come from the very text that was read and parsed, so they match the file and the
 * line numbers that {@code removeLines} and the other line-based tools expect (CRLF, LF and CR delimiters).</p>
 */
final class JavaReadView
{
    private static final int MAX_PROBLEMS = 3;

    /** {@code full}: structure and source lines; {@code outline}: structure only, to save tokens on large files. */
    enum Mode
    {
        FULL, OUTLINE;

        static Mode parse(String mode)
        {
            if (mode == null || mode.isBlank())
                return FULL;
            return switch (mode.trim().toLowerCase(Locale.ROOT))
            {
                case "full", "source" -> FULL;
                case "outline", "summary", "structure" -> OUTLINE;
                default -> throw new IllegalArgumentException("Error: Unknown readJava mode '" + mode
                        + "'. Use 'full' (default) or 'outline'.");
            };
        }
    }

    /**
     * Rendered text, the qualified names of the types whose structure was shown ({@code null} for all types of the
     * file) and the merged line ranges whose source was shown.
     */
    record Rendered(String text, Set<String> types, List<Range> lines)
    {
    }

    private JavaReadView()
    {
    }

    static Rendered render(FileSnapshot snapshot, CompilationUnit unit, String className, Mode mode, List<String> warnings)
    {
        String text = snapshot.text();
        List<int[]> lines = LineRangeRemover.lines(text);
        JavaStructureFormatter formatter = new JavaStructureFormatter(unit);
        AbstractTypeDeclaration selected = null;
        if (className != null && !className.isBlank())
        {
            selected = JavaDeclarationUtilities.findType(unit, className);
            if (selected == null)
                throw new IllegalArgumentException("Error: Type '" + className.trim() + "' not found in '"
                        + snapshot.file().getFullPath() + "'. Types in this file: " + describeTypes(unit)
                        + ". Use dotted notation for member types (e.g. 'Outer.Inner').");
        }

        StringBuilder out = new StringBuilder();
        out.append("File: ").append(snapshot.file().getFullPath()).append('\n');
        out.append("Version: ").append(JavaReadGate.token(snapshot.digest())).append(" (").append(lines.size())
           .append(lines.size() == 1 ? " line, " : " lines, ").append(snapshot.charset()).append(")\n");
        if (unit.getPackage() != null)
            out.append("Package: ").append(unit.getPackage().getName().getFullyQualifiedName()).append('\n');
        Range imports = importRange(unit, formatter);
        out.append("Imports: ").append(imports == null ? "none" : unit.imports().size() + " " + describe(imports)).append('\n');
        if (selected != null)
            out.append("Type: ").append(JavaDeclarationUtilities.qualifiedName(unit, selected)).append('\n');
        appendProblems(out, unit);
        warnings.forEach(warning -> out.append("Warning: ").append(warning).append('\n'));

        out.append("\nStructure:\n");
        if (selected != null)
            formatter.appendType(out, selected, "  ");
        else if (unit.types().isEmpty())
            out.append("  No types declared.\n");
        else
            for (Object type : unit.types())
                formatter.appendType(out, (AbstractTypeDeclaration) type, "  ");

        List<Range> shown = new ArrayList<>();
        if (mode == Mode.FULL && !lines.isEmpty())
        {
            if (selected == null)
                shown.add(new Range(1, lines.size()));
            else
            {
                if (imports != null)
                    shown.add(imports);
                int start = Math.max(1, formatter.startLine(selected));
                shown.add(new Range(start, Math.max(start, Math.min(lines.size(), formatter.endLine(selected)))));
            }
            shown = LineRangeRemover.merge(shown);
        }
        if (mode == Mode.OUTLINE)
            out.append("\nSource omitted (outline mode). Call readJava with className for the source of one type, ")
               .append("or without mode for the whole file; removeLines needs the lines to have been shown.\n");
        else if (lines.isEmpty())
            out.append("\nSource: empty file.\n");
        else
            appendSource(out, text, lines, shown,
                    selected == null ? "Source:" : imports == null ? "Source (selected type):" : "Source (imports and selected type):");

        Set<String> types = selected == null ? null : Set.of(JavaDeclarationUtilities.qualifiedName(unit, selected));
        return new Rendered(out.toString(), types, shown);
    }

    private static Range importRange(CompilationUnit unit, JavaStructureFormatter formatter)
    {
        List<?> imports = unit.imports();
        if (imports.isEmpty())
            return null;
        return new Range(formatter.startLine((ImportDeclaration) imports.get(0)),
                formatter.endLine((ImportDeclaration) imports.get(imports.size() - 1)));
    }

    private static String describe(Range range)
    {
        return range.start() == range.end() ? "(line " + range.start() + ")" : "(lines " + range + ")";
    }

    private static void appendProblems(StringBuilder out, CompilationUnit unit)
    {
        List<IProblem> errors = new ArrayList<>();
        for (IProblem problem : unit.getProblems())
            if (problem.isError())
                errors.add(problem);
        if (errors.isEmpty())
            return;
        out.append("Syntax errors: ").append(errors.size()).append('\n');
        for (IProblem problem : errors.subList(0, Math.min(MAX_PROBLEMS, errors.size())))
            out.append("  line ").append(problem.getSourceLineNumber()).append(": ").append(problem.getMessage()).append('\n');
    }

    /** Numbered source lines; a {@code ...} line marks the lines left out between two shown ranges. */
    private static void appendSource(StringBuilder out, String text, List<int[]> lines, List<Range> shown, String title)
    {
        out.append('\n').append(title).append('\n');
        int width = Integer.toString(shown.get(shown.size() - 1).end()).length();
        for (int i = 0; i < shown.size(); i++)
        {
            if (i > 0)
                out.append(" ".repeat(width)).append(" | ...\n");
            Range range = shown.get(i);
            for (int line = range.start(); line <= range.end(); line++)
            {
                int[] bounds = lines.get(line - 1);
                String number = Integer.toString(line);
                out.append(" ".repeat(width - number.length())).append(number).append(" |");
                if (bounds[1] > bounds[0])
                    out.append(' ').append(text, bounds[0], bounds[1]);
                out.append('\n');
            }
        }
    }

    private static String describeTypes(CompilationUnit unit)
    {
        Set<String> names = new LinkedHashSet<>();
        for (Object type : unit.types())
            collectTypes(unit, (AbstractTypeDeclaration) type, names);
        return names.isEmpty() ? "none" : String.join(", ", names);
    }

    private static void collectTypes(CompilationUnit unit, AbstractTypeDeclaration type, Set<String> names)
    {
        names.add(JavaDeclarationUtilities.qualifiedName(unit, type));
        for (BodyDeclaration member : JavaDeclarationUtilities.bodyDeclarations(type))
            if (member instanceof AbstractTypeDeclaration nested)
                collectTypes(unit, nested, names);
    }
}

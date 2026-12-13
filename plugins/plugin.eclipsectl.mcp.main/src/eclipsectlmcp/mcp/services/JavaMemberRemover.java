package eclipsectlmcp.mcp.services;

import static eclipsectlmcp.mcp.services.JavaDeclarationUtilities.bodyDeclarations;
import static eclipsectlmcp.mcp.services.JavaDeclarationUtilities.fieldNames;
import static eclipsectlmcp.mcp.services.JavaDeclarationUtilities.findType;
import static eclipsectlmcp.mcp.services.JavaDeclarationUtilities.parse;
import static eclipsectlmcp.mcp.services.JavaDeclarationUtilities.qualifiedName;
import static eclipsectlmcp.mcp.services.JavaDeclarationUtilities.wrapperHeader;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.eclipse.jdt.core.dom.ASTNode;
import org.eclipse.jdt.core.dom.AbstractTypeDeclaration;
import org.eclipse.jdt.core.dom.AnnotationTypeMemberDeclaration;
import org.eclipse.jdt.core.dom.BodyDeclaration;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.FieldDeclaration;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.Type;
import org.eclipse.jdt.core.dom.VariableDeclarationFragment;

import eclipsectlmcp.mcp.services.JavaMemberSignatures.MethodKey;

/**
 * Removes members from a Java type for {@code removeJava}.
 * <p>The source is parsed once; every member is resolved and every edit computed against that parse, then all edits
 * are applied at once, so an unknown or ambiguous member leaves the source untouched.</p>
 * <ul>
 * <li>{@code name(Type, ...)} selects the method or constructor with these erased parameter types
 * ({@link JavaMemberSignatures}); {@code name()} selects the one without parameters;</li>
 * <li>a plain {@code name} selects the field variable or member type with that name; when there is none, the method
 * or constructor with that name, refused when the name is overloaded;</li>
 * <li>removing some variables of a multi-variable field declaration keeps the others; a member selected twice is
 * removed once.</li>
 * </ul>
 */
final class JavaMemberRemover
{
    /** Source after removal, qualified name of the target type and one line per removed member. */
    record Result(String source, String typeName, List<String> actions)
    {
    }

    private record Edit(int start, int end, String text)
    {
    }

    private record Method(MethodKey key, BodyDeclaration node)
    {
    }

    private final JavaSourceLayout layout;
    private final AbstractTypeDeclaration type;
    private final Map<String, String> options;
    private final JavaMemberSignatures signatures;
    private final List<Method> methods = new ArrayList<>();
    private final Map<String, FieldDeclaration> fields = new LinkedHashMap<>();
    private final Map<String, AbstractTypeDeclaration> types = new LinkedHashMap<>();
    /** Selected declarations in selection order, with the variables removed from each field declaration. */
    private final Map<BodyDeclaration, Set<String>> selected = new LinkedHashMap<>();
    private final List<String> actions = new ArrayList<>();

    private JavaMemberRemover(JavaSourceLayout layout, AbstractTypeDeclaration type, Map<String, String> options)
    {
        this.layout = layout;
        this.type = type;
        this.options = options;
        this.signatures = new JavaMemberSignatures(layout.unit);
        for (BodyDeclaration declaration : bodyDeclarations(type))
        {
            if (declaration instanceof MethodDeclaration method)
                methods.add(new Method(signatures.methodKey(method,
                        JavaMemberSignatures.typeVariables(type, null, Map.of())), method));
            else if (declaration instanceof AnnotationTypeMemberDeclaration member)
                methods.add(new Method(signatures.annotationMemberKey(member), member));
            else if (declaration instanceof FieldDeclaration field)
                for (String name : fieldNames(field))
                    fields.putIfAbsent(name, field);
            else if (declaration instanceof AbstractTypeDeclaration inner)
                types.putIfAbsent(inner.getName().getIdentifier(), inner);
        }
    }

    /**
     * @param className dotted type name ({@code Outer.Inner}); the primary type if blank
     * @param members comma-separated member names or signatures; commas inside parentheses or angle brackets
     *        separate parameters
     * @throws IllegalArgumentException with a readable message when a member is unknown, ambiguous or malformed
     */
    static Result remove(String source, String className, String members, Map<String, String> options,
            String fileLabel)
    {
        CompilationUnit unit = parse(source, options);
        AbstractTypeDeclaration type = findType(unit, className);
        if (type == null)
            throw new IllegalArgumentException("Error: Could not find class"
                    + (className != null && !className.isBlank() ? " '" + className + "'" : "") + " in '" + fileLabel
                    + "'.");
        JavaMemberRemover remover = new JavaMemberRemover(new JavaSourceLayout(source, unit), type, options);
        List<String> specs = splitMembers(members);
        if (specs.isEmpty())
            throw new IllegalArgumentException("Error: members cannot be empty. No changes were written.");
        for (String spec : specs)
            remover.select(spec);
        return new Result(remover.apply(), qualifiedName(unit, type), List.copyOf(remover.actions));
    }

    /** Splits on commas outside parentheses and angle brackets; blank items are dropped. */
    static List<String> splitMembers(String members)
    {
        List<String> specs = new ArrayList<>();
        int depth = 0;
        StringBuilder current = new StringBuilder();
        for (char c : members.toCharArray())
        {
            if (c == '(' || c == '<')
                depth++;
            else if ((c == ')' || c == '>') && depth > 0)
                depth--;
            if (c == ',' && depth == 0)
            {
                specs.add(current.toString().trim());
                current.setLength(0);
            }
            else
                current.append(c);
        }
        specs.add(current.toString().trim());
        specs.removeIf(String::isEmpty);
        return specs;
    }

    private String typeLabel()
    {
        return type.getName().getIdentifier();
    }

    private void select(String spec)
    {
        int paren = spec.indexOf('(');
        if (paren >= 0)
        {
            selectMethod(spec, paren);
            return;
        }
        if (!isIdentifier(spec))
            throw new IllegalArgumentException("Error: Invalid member '" + spec + "'. Use a name ('value') or a method "
                    + "signature ('save(int, String)'). No changes were written.");
        FieldDeclaration field = fields.get(spec);
        AbstractTypeDeclaration inner = types.get(spec);
        if (field != null && inner != null)
            throw new IllegalArgumentException("Error: '" + spec + "' matches both field '" + spec + "' (line "
                    + line(field) + ") and member type '" + spec + "' (line " + line(inner) + ") in " + typeLabel()
                    + ". No changes were written.");
        if (field != null)
        {
            requireWellFormed(field, "field '" + spec + "'");
            if (selected.computeIfAbsent(field, key -> new LinkedHashSet<>()).add(spec))
                actions.add("Removed field '" + spec + "'");
            return;
        }
        if (inner != null)
        {
            choose(inner, JavaDeclarationUtilities.kind(inner) + " '" + spec + "'");
            return;
        }
        List<Method> matches = methods.stream().filter(method -> method.key().name().equals(spec)).toList();
        if (matches.isEmpty())
            throw new IllegalArgumentException("Error: Member '" + spec + "' not found in " + typeLabel()
                    + ". No changes were written.");
        if (matches.size() > 1)
            throw ambiguous("'" + spec + "' is overloaded", matches, "Give the parameter types to select one, e.g. '"
                    + matches.get(0).key().display() + "'.");
        choose(matches.get(0).node(), label(matches.get(0).key()));
    }

    private void selectMethod(String spec, int paren)
    {
        String name = spec.substring(0, paren).trim();
        if (!isIdentifier(name) || !spec.endsWith(")"))
            throw new IllegalArgumentException("Error: Invalid method signature '" + spec + "'. Use 'name(Type, ...)', "
                    + "e.g. 'save(int, String)' or 'reset()'. No changes were written.");
        List<String> parameters = splitMembers(spec.substring(paren + 1, spec.length() - 1));
        MethodDeclaration requested = parameters.isEmpty() ? null : parseSignature(name, parameters, spec);
        List<Method> sameName = methods.stream().filter(method -> method.key().name().equals(name)).toList();
        List<Method> matches = sameName.stream().filter(method -> matches(method, requested)).toList();
        if (matches.isEmpty())
            throw new IllegalArgumentException("Error: Method '" + spec + "' not found in " + typeLabel()
                    + (sameName.isEmpty() ? "" : ". Declarations named '" + name + "': " + describe(sameName))
                    + ". No changes were written.");
        if (matches.size() > 1)
            throw ambiguous("'" + spec + "' matches several declarations", matches,
                    "Use fully qualified parameter types to select one.");
        choose(matches.get(0).node(), label(matches.get(0).key()));
    }

    /**
     * Whether the declaration has the requested erased parameter types ({@code null}: no parameter). The requested
     * types are erased with the type variables visible from the declaration, so {@code put(T)} matches
     * {@code <T> void put(T value)}.
     */
    private boolean matches(Method method, MethodDeclaration requested)
    {
        List<JavaMemberSignatures.TypeKey> existing = method.key().parameters();
        if (requested == null)
            return existing.isEmpty();
        if (existing.size() != requested.parameters().size())
            return false;
        Map<String, Type> variables = JavaMemberSignatures.typeVariables(method.node(), null, Map.of());
        List<JavaMemberSignatures.TypeKey> wanted = signatures.methodKey(requested, variables).parameters();
        for (int i = 0; i < existing.size(); i++)
            if (!existing.get(i).sameErasure(wanted.get(i)))
                return false;
        return true;
    }

    /**
     * Requested signature parsed as a declaration of a type of the same kind and name as the target. Parameters may
     * be given as types only or with their names.
     */
    private MethodDeclaration parseSignature(String name, List<String> items, String spec)
    {
        String prefix = name.equals(typeLabel()) ? "" : "void ";
        List<String> named = new ArrayList<>();
        for (int i = 0; i < items.size(); i++)
            named.add(items.get(i) + " p" + i + "$");
        for (String list : List.of(String.join(", ", named), String.join(", ", items)))
        {
            String wrapped = wrapperHeader(type) + "\n" + prefix + name + "(" + list + ") {}\n}";
            CompilationUnit unit = parse(wrapped, options);
            if (hasSyntaxErrors(unit) || unit.types().size() != 1)
                continue;
            for (BodyDeclaration declaration : bodyDeclarations((AbstractTypeDeclaration) unit.types().get(0)))
                if (declaration instanceof MethodDeclaration method && method.parameters().size() == items.size())
                    return method;
        }
        throw new IllegalArgumentException("Error: Invalid method signature '" + spec + "': the parameter types could "
                + "not be parsed. Use 'name(Type, ...)', e.g. 'save(int, java.util.List<String>)'. "
                + "No changes were written.");
    }

    private static boolean hasSyntaxErrors(CompilationUnit unit)
    {
        // Only syntax matters here: unresolved types are expected without bindings.
        for (var problem : unit.getProblems())
            if (problem.isError() && (problem.getID() & org.eclipse.jdt.core.compiler.IProblem.Syntax) != 0)
                return true;
        return false;
    }

    private void choose(BodyDeclaration node, String label)
    {
        requireWellFormed(node, label);
        if (selected.putIfAbsent(node, Set.of()) == null)
            actions.add("Removed " + label);
    }

    private String label(MethodKey key)
    {
        return key.kind() + " '" + key.display() + "'";
    }

    private IllegalArgumentException ambiguous(String what, List<Method> matches, String hint)
    {
        return new IllegalArgumentException("Error: " + what + " in " + typeLabel() + ": " + describe(matches) + ". "
                + hint + " No changes were written.");
    }

    private String describe(List<Method> matches)
    {
        return matches.stream().map(match -> match.key().display() + " (line " + line(match.node()) + ")")
                .collect(Collectors.joining(", "));
    }

    /** Line of the declared name (after Javadoc and annotations), or of the first variable of a field. */
    private int line(ASTNode node)
    {
        ASTNode anchor = node;
        if (node instanceof MethodDeclaration method)
            anchor = method.getName();
        else if (node instanceof AnnotationTypeMemberDeclaration member)
            anchor = member.getName();
        else if (node instanceof AbstractTypeDeclaration declaration)
            anchor = declaration.getName();
        else if (node instanceof FieldDeclaration field && !field.fragments().isEmpty())
            anchor = (ASTNode) field.fragments().get(0);
        return layout.unit.getLineNumber(anchor.getStartPosition());
    }

    private void requireWellFormed(ASTNode node, String label)
    {
        if ((node.getFlags() & (ASTNode.MALFORMED | ASTNode.RECOVERED)) != 0)
            throw new IllegalArgumentException("Error: The declaration of " + label + " (line " + line(node)
                    + ") has syntax errors; fix them before removing it. No changes were written.");
    }

    private static boolean isIdentifier(String text)
    {
        if (text.isEmpty() || !Character.isJavaIdentifierStart(text.charAt(0)))
            return false;
        return text.chars().skip(1).allMatch(Character::isJavaIdentifierPart);
    }

    private String apply()
    {
        List<Edit> edits = new ArrayList<>();
        for (Map.Entry<BodyDeclaration, Set<String>> entry : selected.entrySet())
        {
            int[] range = layout.declarationRange(entry.getKey());
            if (entry.getKey() instanceof FieldDeclaration field && entry.getValue().size() < field.fragments().size())
                edits.add(new Edit(range[0], range[1], declarationWithout(field, entry.getValue(), range[1])));
            else
                edits.add(deletion(range));
        }
        edits.sort(Comparator.comparingInt(Edit::start).thenComparingInt(Edit::end));
        // Deletions of neighbouring members may share the whitespace between them: merge them.
        List<Edit> merged = new ArrayList<>();
        for (Edit edit : edits)
        {
            Edit previous = merged.isEmpty() ? null : merged.get(merged.size() - 1);
            if (previous != null && edit.start() < previous.end())
            {
                if (!previous.text().isEmpty() || !edit.text().isEmpty())
                    throw new IllegalStateException("Error: Overlapping member removals. No changes were written.");
                merged.set(merged.size() - 1, new Edit(previous.start(), Math.max(previous.end(), edit.end()), ""));
            }
            else
                merged.add(edit);
        }
        StringBuilder result = new StringBuilder(layout.source);
        for (int i = merged.size() - 1; i >= 0; i--)
        {
            Edit edit = merged.get(i);
            result.replace(edit.start(), edit.end(), edit.text());
        }
        return result.toString();
    }

    /** The field declaration without the removed variables (modifiers, type and trailing comment kept). */
    private String declarationWithout(FieldDeclaration field, Set<String> removed, int rangeEnd)
    {
        String source = layout.source;
        List<String> remaining = new ArrayList<>();
        for (Object item : field.fragments())
        {
            VariableDeclarationFragment fragment = (VariableDeclarationFragment) item;
            if (!removed.contains(fragment.getName().getIdentifier()))
                remaining.add(source.substring(fragment.getStartPosition(), JavaSourceLayout.end(fragment)));
        }
        return source.substring(field.getStartPosition(), JavaSourceLayout.end(field.getType())) + " "
                + String.join(", ", remaining) + ";" + source.substring(JavaSourceLayout.end(field), rangeEnd);
    }

    /**
     * Removes a declaration. When it is alone on its lines, its lines go too, with the blank lines before it: the
     * following line keeps its own leading separation and the file keeps its delimiters.
     */
    private Edit deletion(int[] range)
    {
        String source = layout.source;
        int start = range[0];
        int end = range[1];
        int lineEnd = end;
        while (lineEnd < source.length() && (source.charAt(lineEnd) == ' ' || source.charAt(lineEnd) == '\t'))
            lineEnd++;
        boolean ownLine = layout.lineIndentAt(start) != null && (lineEnd == source.length()
                || source.charAt(lineEnd) == '\n' || source.charAt(lineEnd) == '\r');
        if (ownLine)
        {
            while (start > 0 && Character.isWhitespace(source.charAt(start - 1)))
                start--;
            end = lineEnd;
        }
        return new Edit(start, end, "");
    }
}

package eclipsectlmcp.mcp.services;

import static eclipsectlmcp.mcp.services.JavaDeclarationUtilities.bodyDeclarations;
import static eclipsectlmcp.mcp.services.JavaDeclarationUtilities.fieldNames;
import static eclipsectlmcp.mcp.services.JavaDeclarationUtilities.findType;
import static eclipsectlmcp.mcp.services.JavaDeclarationUtilities.kind;
import static eclipsectlmcp.mcp.services.JavaDeclarationUtilities.orDefault;
import static eclipsectlmcp.mcp.services.JavaDeclarationUtilities.parse;
import static eclipsectlmcp.mcp.services.JavaDeclarationUtilities.qualifiedName;
import static eclipsectlmcp.mcp.services.JavaDeclarationUtilities.requireValid;
import static eclipsectlmcp.mcp.services.JavaDeclarationUtilities.requireWellFormed;
import static eclipsectlmcp.mcp.services.JavaDeclarationUtilities.wrapperHeader;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.eclipse.jdt.core.compiler.ITerminalSymbols;
import org.eclipse.jdt.core.dom.ASTNode;
import org.eclipse.jdt.core.dom.AbstractTypeDeclaration;
import org.eclipse.jdt.core.dom.AnnotationTypeMemberDeclaration;
import org.eclipse.jdt.core.dom.BodyDeclaration;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.EnumDeclaration;
import org.eclipse.jdt.core.dom.FieldDeclaration;
import org.eclipse.jdt.core.dom.Initializer;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.Type;
import org.eclipse.jdt.core.dom.VariableDeclarationFragment;

import eclipsectlmcp.mcp.services.JavaMemberSignatures.MethodKey;

/**
 * Merges member declarations into an existing Java type for {@code writeJava}.
 * <p>Both sources are parsed with DOM ASTs. Every edit is computed against a single parse of the original text and
 * all edits are applied at once, so a refused member (ambiguous or duplicate signature, syntax error, unsupported
 * declaration) leaves the source untouched.</p>
 * <ul>
 * <li>methods and constructors match on their erased parameter types ({@link JavaMemberSignatures}): an overload
 * with another signature is added, never replaced; several matching declarations are refused as ambiguous;</li>
 * <li>fields match on variable names; replacing some variables of a multi-variable declaration splits it;</li>
 * <li>member types match on their name: their header (found with the scanner, after annotations and type
 * parameters) is replaced and their body merged recursively. A type named like the target type merges into it.</li>
 * </ul>
 */
final class JavaMemberMerger
{
    /** Merged source, qualified name of the target type and one line per member handled. */
    record Result(String source, String typeName, List<String> actions)
    {
    }

    private record Edit(int offset, int length, String text)
    {
    }

    private record ExistingMethod(MethodKey key, BodyDeclaration node)
    {
    }

    /** Variables removed from an existing field declaration and new declarations written in its place. */
    private static final class FieldPlan
    {
        final Set<String> removed = new HashSet<>();
        final List<FieldDeclaration> anchored = new ArrayList<>();
    }

    private final JavaSourceLayout target;
    private final JavaMemberSignatures signatures;
    private final JavaSourceLayout.IndentStyle style;
    private final List<Edit> edits = new ArrayList<>();
    private final List<String> actions = new ArrayList<>();
    private JavaSourceLayout incoming;
    private AbstractTypeDeclaration wrapper;
    private Map<String, Type> outerVariables;

    private JavaMemberMerger(JavaSourceLayout target, Map<String, String> options)
    {
        this.target = target;
        this.signatures = new JavaMemberSignatures(target.unit);
        this.style = JavaSourceLayout.IndentStyle.of(options);
    }

    /**
     * @param className dotted type name ({@code Outer.Inner}, optionally package-qualified); the primary type if blank
     * @throws IllegalArgumentException with a readable message when the merge is refused
     */
    static Result merge(String source, String className, String newSource, Map<String, String> options,
            String fileLabel)
    {
        CompilationUnit unit = parse(source, options);
        AbstractTypeDeclaration type = findType(unit, className);
        if (type == null)
            throw new IllegalArgumentException("Error: Could not find class"
                    + (className != null && !className.isBlank() ? " '" + className + "'" : "") + " in '" + fileLabel
                    + "'.");
        JavaMemberMerger merger = new JavaMemberMerger(new JavaSourceLayout(source, unit), options);
        merger.mergeInto(type, newSource, options);
        return new Result(merger.apply(), qualifiedName(unit, type), List.copyOf(merger.actions));
    }

    private void mergeInto(AbstractTypeDeclaration type, String newSource, Map<String, String> options)
    {
        // The wrapper has the target's kind and name, so constructors and interface members parse as such.
        String wrapped = wrapperHeader(type) + "\n" + newSource + "\n}";
        CompilationUnit unit = parse(wrapped, options);
        requireValid(unit);
        wrapper = (AbstractTypeDeclaration) unit.types().get(0);
        incoming = new JavaSourceLayout(wrapped, unit);
        outerVariables = JavaMemberSignatures.typeVariables(type, null, Map.of());

        List<BodyDeclaration> members = new ArrayList<>(bodyDeclarations(wrapper));
        if (members.isEmpty())
            throw new IllegalArgumentException(
                    "Error: newSource does not contain any class member. No changes were written.");
        String name = type.getName().getIdentifier();
        if (members.get(0) instanceof AbstractTypeDeclaration first && first.getName().getIdentifier().equals(name))
        {
            // newSource wraps its members in the target type declaration: update its header, merge its body.
            members.remove(0);
            mergeHeader(type, first, name);
            members.addAll(0, bodyDeclarations(first));
        }
        mergeMembers(type, members, "");
    }

    private void mergeHeader(AbstractTypeDeclaration existing, AbstractTypeDeclaration declared, String label)
    {
        if (existing.getNodeType() != declared.getNodeType())
            throw new IllegalArgumentException("Error: Cannot merge " + kind(declared) + " '" + label
                    + "' into the existing " + kind(existing) + ". No changes were written.");
        requireWellFormed(existing, label);
        int start = existing.getStartPosition();
        int end = target.openingBrace(existing) + 1;
        String text = incoming.text(declared.getStartPosition(), incoming.openingBrace(declared) + 1,
                orDefault(target.lineIndentAt(start), ""), style, target.delimiter);
        if (!text.equals(target.source.substring(start, end)))
        {
            edits.add(new Edit(start, end - start, text));
            actions.add("Updated header of '" + label + "'");
        }
        if (declared instanceof EnumDeclaration declaredEnum && !declaredEnum.enumConstants().isEmpty())
            mergeConstants((EnumDeclaration) existing, declaredEnum, label);
    }

    private void mergeConstants(EnumDeclaration existing, EnumDeclaration declared, String label)
    {
        List<?> current = existing.enumConstants();
        if (current.isEmpty())
            throw new IllegalArgumentException("Error: Enum '" + label + "' has no constants to replace; add them "
                    + "by editing the file text. No changes were written.");
        List<?> constants = declared.enumConstants();
        int start = ((ASTNode) current.get(0)).getStartPosition();
        int end = JavaSourceLayout.end((ASTNode) current.get(current.size() - 1));
        String text = incoming.text(((ASTNode) constants.get(0)).getStartPosition(),
                JavaSourceLayout.end((ASTNode) constants.get(constants.size() - 1)),
                orDefault(target.lineIndentAt(start), memberIndent(existing)), style, target.delimiter);
        if (!text.equals(target.source.substring(start, end)))
        {
            edits.add(new Edit(start, end - start, text));
            actions.add("Updated constants of enum '" + label + "'");
        }
    }

    private void mergeMembers(AbstractTypeDeclaration type, List<BodyDeclaration> members, String path)
    {
        requireWellFormed(type, path + type.getName().getIdentifier());
        List<ExistingMethod> methods = new ArrayList<>();
        List<FieldDeclaration> fields = new ArrayList<>();
        Map<String, AbstractTypeDeclaration> types = new HashMap<>();
        for (BodyDeclaration declaration : bodyDeclarations(type))
        {
            if (declaration instanceof MethodDeclaration method)
                methods.add(new ExistingMethod(signatures.methodKey(method,
                        JavaMemberSignatures.typeVariables(method.getParent(), null, Map.of())), method));
            else if (declaration instanceof AnnotationTypeMemberDeclaration member)
                methods.add(new ExistingMethod(signatures.annotationMemberKey(member), member));
            else if (declaration instanceof FieldDeclaration field)
                fields.add(field);
            else if (declaration instanceof AbstractTypeDeclaration inner)
                types.putIfAbsent(inner.getName().getIdentifier(), inner);
        }

        String indent = memberIndent(type);
        List<MethodKey> declaredMethods = new ArrayList<>();
        Set<String> declaredFields = new HashSet<>();
        Set<String> declaredTypes = new HashSet<>();
        Map<FieldDeclaration, FieldPlan> plans = new LinkedHashMap<>();
        List<String> appended = new ArrayList<>();
        for (BodyDeclaration member : members)
        {
            if (member instanceof MethodDeclaration method && !method.isConstructor()
                    && method.getReturnType2() == null)
                throw new IllegalArgumentException("Error: Method '" + method.getName().getIdentifier()
                        + "' in newSource has no return type and its name does not match type '"
                        + type.getName().getIdentifier() + "'. No changes were written.");
            else if (member instanceof MethodDeclaration method)
                mergeMethod(type, method, signatures.methodKey(method,
                        JavaMemberSignatures.typeVariables(method.getParent(), wrapper, outerVariables)), methods,
                        declaredMethods, appended, indent, path);
            else if (member instanceof AnnotationTypeMemberDeclaration annotationMember)
                mergeMethod(type, annotationMember, signatures.annotationMemberKey(annotationMember), methods,
                        declaredMethods, appended, indent, path);
            else if (member instanceof FieldDeclaration field)
                planField(field, fields, plans, declaredFields, appended, indent, path);
            else if (member instanceof AbstractTypeDeclaration inner)
            {
                String name = inner.getName().getIdentifier();
                if (!declaredTypes.add(name))
                    throw new IllegalArgumentException("Error: newSource declares type '" + path + name
                            + "' more than once. No changes were written.");
                AbstractTypeDeclaration existing = types.get(name);
                if (existing == null)
                {
                    appended.add(incomingText(inner, indent));
                    actions.add("Added type '" + path + name + "'");
                }
                else
                {
                    mergeHeader(existing, inner, path + name);
                    mergeMembers(existing, bodyDeclarations(inner), path + name + ".");
                }
            }
            else
                throw new IllegalArgumentException("Error: Unsupported declaration in newSource ("
                        + (member instanceof Initializer ? "initializer block" : member.getClass().getSimpleName())
                        + "). Only methods, constructors, fields and member types can be written. "
                        + "No changes were written.");
        }
        applyFieldPlans(plans, indent);
        if (!appended.isEmpty())
            edits.add(appendEdit(type, appended, indent));
    }

    private void mergeMethod(AbstractTypeDeclaration type, BodyDeclaration member, MethodKey key,
            List<ExistingMethod> methods, List<MethodKey> declared, List<String> appended, String indent, String path)
    {
        String typeName = type.getName().getIdentifier();
        String label = key.kind() + " '" + path + key.display() + "'";
        if (key.isConstructor() && !key.name().equals(typeName))
            throw new IllegalArgumentException("Error: '" + key.display() + "' has no return type and its name does "
                    + "not match type '" + typeName + "'. Declare a return type for a method. No changes were written.");
        for (MethodKey other : declared)
            if (other.sameSignature(key))
                throw new IllegalArgumentException("Error: newSource declares " + label + " more than once (same "
                        + "erased signature as '" + other.display() + "'). No changes were written.");
        declared.add(key);

        List<ExistingMethod> matches = methods.stream().filter(method -> method.key().sameSignature(key)).toList();
        if (matches.size() > 1)
            throw new IllegalArgumentException("Error: " + label + " matches several declarations in '" + path
                    + typeName + "': " + matches.stream()
                            .map(match -> match.key().display() + " (line "
                                    + target.unit.getLineNumber(match.node().getStartPosition()) + ")")
                            .collect(Collectors.joining(", "))
                    + ". Use fully qualified parameter types to select one. No changes were written.");
        if (matches.isEmpty())
        {
            appended.add(incomingText(member, indent));
            actions.add("Added " + label);
            return;
        }
        BodyDeclaration existing = matches.get(0).node();
        requireWellFormed(existing, path + key.display());
        int[] range = target.declarationRange(existing);
        String text = incomingText(member, orDefault(target.lineIndentAt(range[0]), indent));
        boolean changed = !text.equals(target.source.substring(range[0], range[1]));
        if (changed)
            edits.add(new Edit(range[0], range[1] - range[0], text));
        actions.add((changed ? "Replaced " : "Unchanged ") + label);
    }

    private void planField(FieldDeclaration field, List<FieldDeclaration> fields, Map<FieldDeclaration, FieldPlan> plans,
            Set<String> declared, List<String> appended, String indent, String path)
    {
        List<String> names = fieldNames(field);
        for (String name : names)
            if (!declared.add(name))
                throw new IllegalArgumentException("Error: newSource declares field '" + path + name
                        + "' more than once. No changes were written.");
        String label = "field '" + path + String.join(", ", names) + "'";
        List<FieldDeclaration> matched = fields.stream()
                .filter(existing -> fieldNames(existing).stream().anyMatch(names::contains)).toList();
        if (matched.isEmpty())
        {
            appended.add(incomingText(field, indent));
            actions.add("Added " + label);
            return;
        }
        // The new declaration takes the place of the first declaration it overlaps.
        FieldDeclaration anchor = matched.get(0);
        plans.computeIfAbsent(anchor, key -> new FieldPlan()).anchored.add(field);
        for (FieldDeclaration existing : matched)
        {
            requireWellFormed(existing, path + String.join(", ", fieldNames(existing)));
            FieldPlan plan = plans.computeIfAbsent(existing, key -> new FieldPlan());
            for (String name : fieldNames(existing))
                if (names.contains(name))
                    plan.removed.add(name);
        }
        int[] range = target.declarationRange(anchor);
        boolean unchanged = matched.size() == 1 && fieldNames(anchor).equals(names)
                && incomingText(field, orDefault(target.lineIndentAt(range[0]), indent))
                        .equals(target.source.substring(range[0], range[1]));
        actions.add((unchanged ? "Unchanged " : "Replaced ") + label);
    }

    private void applyFieldPlans(Map<FieldDeclaration, FieldPlan> plans, String defaultIndent)
    {
        for (Map.Entry<FieldDeclaration, FieldPlan> entry : plans.entrySet())
        {
            FieldDeclaration field = entry.getKey();
            FieldPlan plan = entry.getValue();
            int[] range = target.declarationRange(field);
            String indent = orDefault(target.lineIndentAt(range[0]), defaultIndent);
            List<VariableDeclarationFragment> remaining = new ArrayList<>();
            for (Object item : field.fragments())
            {
                VariableDeclarationFragment fragment = (VariableDeclarationFragment) item;
                if (!plan.removed.contains(fragment.getName().getIdentifier()))
                    remaining.add(fragment);
            }
            List<String> parts = new ArrayList<>();
            if (!remaining.isEmpty())
                parts.add(declarationWith(field, remaining, range[1]));
            for (FieldDeclaration declared : plan.anchored)
                parts.add(incomingText(declared, indent));
            if (parts.isEmpty())
                edits.add(deletion(range));
            else
            {
                String text = String.join(target.delimiter + indent, parts);
                if (!text.equals(target.source.substring(range[0], range[1])))
                    edits.add(new Edit(range[0], range[1] - range[0], text));
            }
        }
    }

    /** The declaration restricted to some of its variables (modifiers, type and trailing comment kept). */
    private String declarationWith(FieldDeclaration field, List<VariableDeclarationFragment> remaining, int rangeEnd)
    {
        String source = target.source;
        if (remaining.size() == field.fragments().size())
            return source.substring(field.getStartPosition(), rangeEnd);
        return source.substring(field.getStartPosition(), JavaSourceLayout.end(field.getType())) + " "
                + remaining.stream()
                        .map(fragment -> source.substring(fragment.getStartPosition(), JavaSourceLayout.end(fragment)))
                        .collect(Collectors.joining(", "))
                + ";" + source.substring(JavaSourceLayout.end(field), rangeEnd);
    }

    /** Removes a declaration, with its line and the blank lines before it when it is alone on its line. */
    private Edit deletion(int[] range)
    {
        String source = target.source;
        int start = range[0];
        int end = range[1];
        String before = target.lineIndentAt(start);
        int lineEnd = end;
        while (lineEnd < source.length() && (source.charAt(lineEnd) == ' ' || source.charAt(lineEnd) == '\t'))
            lineEnd++;
        if (before != null && (lineEnd == source.length() || source.charAt(lineEnd) == '\n'
                || source.charAt(lineEnd) == '\r'))
        {
            // Also drop the blank lines before it: the next line keeps its own leading separation.
            while (start > 0 && Character.isWhitespace(source.charAt(start - 1)))
                start--;
            end = lineEnd;
        }
        return new Edit(start, end - start, "");
    }

    /** Inserts members after the last member of the type (and its trailing comment), one blank line apart. */
    private Edit appendEdit(AbstractTypeDeclaration type, List<String> texts, String indent)
    {
        int close = target.closingBrace(type);
        List<BodyDeclaration> declarations = bodyDeclarations(type);
        int anchor;
        boolean separate = true;
        String prefix = "";
        if (!declarations.isEmpty())
            anchor = target.declarationRange(declarations.get(declarations.size() - 1))[1];
        else if (type instanceof EnumDeclaration enumType)
        {
            // Members of an enum must follow the ';' ending its constants.
            List<?> constants = enumType.enumConstants();
            int open = target.openingBrace(type);
            int afterConstants = constants.isEmpty() ? open + 1
                    : JavaSourceLayout.end((ASTNode) constants.get(constants.size() - 1));
            int semicolon = target.findToken(afterConstants, close, ITerminalSymbols.TokenNameSEMICOLON);
            if (semicolon >= 0)
                anchor = semicolon + 1;
            else if (constants.isEmpty())
            {
                anchor = open + 1;
                prefix = target.delimiter + indent + ";";
            }
            else
            {
                int comma = target.findToken(afterConstants, close, ITerminalSymbols.TokenNameCOMMA);
                anchor = comma >= 0 ? comma + 1 : afterConstants;
                prefix = ";";
            }
        }
        else
        {
            anchor = target.openingBrace(type) + 1;
            separate = false;
        }
        StringBuilder text = new StringBuilder(prefix);
        for (int i = 0; i < texts.size(); i++)
        {
            text.append(target.delimiter);
            if (i > 0 || separate)
                text.append(target.delimiter);
            text.append(indent).append(texts.get(i));
        }
        String between = target.source.substring(anchor, close);
        if (between.isBlank() && between.indexOf('\n') < 0 && between.indexOf('\r') < 0)
        {
            // The closing brace shares the anchor's line: move it to its own line.
            text.append(target.delimiter).append(orDefault(target.lineIndentAt(type.getStartPosition()), ""));
            return new Edit(anchor, close - anchor, text.toString());
        }
        return new Edit(anchor, 0, text.toString());
    }

    /** Indentation of the type's members: that of its first member, else the type's plus one level. */
    private String memberIndent(AbstractTypeDeclaration type)
    {
        for (BodyDeclaration declaration : bodyDeclarations(type))
        {
            String indent = target.lineIndentAt(declaration.getStartPosition());
            if (indent != null)
                return indent;
        }
        if (type instanceof EnumDeclaration enumType)
            for (Object constant : enumType.enumConstants())
            {
                String indent = target.lineIndentAt(((ASTNode) constant).getStartPosition());
                if (indent != null)
                    return indent;
            }
        return orDefault(target.lineIndentAt(type.getStartPosition()), "") + style.unit();
    }

    /** Declared member with its comments, first line unindented, following lines indented for the target. */
    private String incomingText(BodyDeclaration member, String indent)
    {
        int[] range = incoming.extendedRange(member);
        return incoming.text(range[0], range[1], indent, style, target.delimiter);
    }

    private String apply()
    {
        List<Edit> sorted = new ArrayList<>(edits);
        sorted.sort(Comparator.comparingInt(Edit::offset).thenComparingInt(Edit::length));
        for (int i = 1; i < sorted.size(); i++)
        {
            Edit previous = sorted.get(i - 1);
            if (previous.offset() + previous.length() > sorted.get(i).offset())
                throw new IllegalArgumentException("Error: newSource replaces overlapping declarations. "
                        + "No changes were written.");
        }
        StringBuilder result = new StringBuilder(target.source);
        for (int i = sorted.size() - 1; i >= 0; i--)
        {
            Edit edit = sorted.get(i);
            result.replace(edit.offset(), edit.offset() + edit.length(), edit.text());
        }
        return result.toString();
    }
}

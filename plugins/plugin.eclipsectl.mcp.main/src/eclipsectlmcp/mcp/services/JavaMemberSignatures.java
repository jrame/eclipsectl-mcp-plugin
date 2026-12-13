package eclipsectlmcp.mcp.services;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.jdt.core.dom.ASTNode;
import org.eclipse.jdt.core.dom.AnnotationTypeMemberDeclaration;
import org.eclipse.jdt.core.dom.ArrayType;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.ImportDeclaration;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.NameQualifiedType;
import org.eclipse.jdt.core.dom.ParameterizedType;
import org.eclipse.jdt.core.dom.PrimitiveType;
import org.eclipse.jdt.core.dom.QualifiedType;
import org.eclipse.jdt.core.dom.RecordDeclaration;
import org.eclipse.jdt.core.dom.SimpleType;
import org.eclipse.jdt.core.dom.SingleVariableDeclaration;
import org.eclipse.jdt.core.dom.Type;
import org.eclipse.jdt.core.dom.TypeDeclaration;
import org.eclipse.jdt.core.dom.TypeParameter;

/**
 * Erased signatures of method and constructor declarations, computed from DOM syntax only so that a member whose
 * types are not imported yet still matches its existing counterpart.
 * <p>Following the Java erasure rules, type arguments are dropped, type variables erase to the erasure of their first
 * bound ({@code Object} when unbounded), and varargs and C-style dimensions count as array dimensions. Simple names
 * are qualified through the single-type imports of the edited file; a name that cannot be qualified matches any type
 * with the same simple name, which callers must treat as ambiguous when several declarations match.</p>
 */
final class JavaMemberSignatures
{
    private static final int MAX_BOUND_DEPTH = 16;
    private static final TypeKey OBJECT = new TypeKey("java.lang.Object", "Object", 0);

    /** Erased type: fully qualified name when known ({@code null} otherwise), simple name and array dimensions. */
    record TypeKey(String qualifiedName, String simpleName, int dimensions)
    {
        boolean sameErasure(TypeKey other)
        {
            return simpleName.equals(other.simpleName) && dimensions == other.dimensions
                    && (qualifiedName == null || other.qualifiedName == null || qualifiedName.equals(other.qualifiedName));
        }

        TypeKey withDimensions(int extra)
        {
            return extra == 0 ? this : new TypeKey(qualifiedName, simpleName, dimensions + extra);
        }
    }

    /** Kind (method, constructor or compact constructor), name, erased parameters and the signature as written. */
    record MethodKey(String kind, String name, List<TypeKey> parameters, String display)
    {
        boolean sameSignature(MethodKey other)
        {
            if (!kind.equals(other.kind) || !name.equals(other.name) || parameters.size() != other.parameters.size())
                return false;
            for (int i = 0; i < parameters.size(); i++)
                if (!parameters.get(i).sameErasure(other.parameters.get(i)))
                    return false;
            return true;
        }

        boolean isConstructor()
        {
            return !"method".equals(kind);
        }
    }

    private final Map<String, String> imports = new HashMap<>();

    /** @param unit the edited compilation unit, whose single-type imports qualify simple names */
    JavaMemberSignatures(CompilationUnit unit)
    {
        for (Object item : unit.imports())
        {
            ImportDeclaration declaration = (ImportDeclaration) item;
            if (declaration.isStatic() || declaration.isOnDemand())
                continue;
            String name = declaration.getName().getFullyQualifiedName();
            imports.put(name.substring(name.lastIndexOf('.') + 1), name);
        }
    }

    MethodKey methodKey(MethodDeclaration method, Map<String, Type> typeVariables)
    {
        String kind = method.isCompactConstructor() ? "compact constructor"
                : method.isConstructor() ? "constructor" : "method";
        Map<String, Type> variables = new HashMap<>(typeVariables);
        addTypeParameters(variables, method.typeParameters());
        List<TypeKey> parameters = new ArrayList<>();
        List<String> written = new ArrayList<>();
        for (Object item : method.parameters())
        {
            SingleVariableDeclaration parameter = (SingleVariableDeclaration) item;
            int extra = parameter.getExtraDimensions() + (parameter.isVarargs() ? 1 : 0);
            parameters.add(erase(parameter.getType(), variables, 0).withDimensions(extra));
            written.add(parameter.getType() + "[]".repeat(parameter.getExtraDimensions())
                    + (parameter.isVarargs() ? "..." : ""));
        }
        String name = method.getName().getIdentifier();
        return new MethodKey(kind, name, parameters, name + "(" + String.join(", ", written) + ")");
    }

    MethodKey annotationMemberKey(AnnotationTypeMemberDeclaration member)
    {
        String name = member.getName().getIdentifier();
        return new MethodKey("method", name, List.of(), name + "()");
    }

    /**
     * Type variables visible from {@code node} (enclosing methods and types up to, excluding, {@code stop}), on top
     * of {@code outer}; inner declarations shadow outer ones. Values are the first bounds, {@code null} if unbounded.
     */
    static Map<String, Type> typeVariables(ASTNode node, ASTNode stop, Map<String, Type> outer)
    {
        Deque<List<?>> scopes = new ArrayDeque<>();
        for (ASTNode current = node; current != null && current != stop; current = current.getParent())
        {
            if (current instanceof MethodDeclaration method)
                scopes.push(method.typeParameters());
            else if (current instanceof TypeDeclaration type)
                scopes.push(type.typeParameters());
            else if (current instanceof RecordDeclaration record)
                scopes.push(record.typeParameters());
        }
        Map<String, Type> variables = new HashMap<>(outer);
        while (!scopes.isEmpty())
            addTypeParameters(variables, scopes.pop());
        return variables;
    }

    private static void addTypeParameters(Map<String, Type> variables, List<?> parameters)
    {
        for (Object item : parameters)
        {
            TypeParameter parameter = (TypeParameter) item;
            List<?> bounds = parameter.typeBounds();
            variables.put(parameter.getName().getIdentifier(), bounds.isEmpty() ? null : (Type) bounds.get(0));
        }
    }

    private TypeKey erase(Type type, Map<String, Type> variables, int depth)
    {
        if (type instanceof PrimitiveType primitive)
        {
            String name = primitive.getPrimitiveTypeCode().toString();
            return new TypeKey(name, name, 0);
        }
        if (type instanceof ArrayType array)
            return erase(array.getElementType(), variables, depth).withDimensions(array.getDimensions());
        if (type instanceof ParameterizedType parameterized)
            return erase(parameterized.getType(), variables, depth);
        List<String> segments = segments(type);
        if (segments == null)
            return new TypeKey(null, type.toString(), 0);
        if (segments.size() == 1 && variables.containsKey(segments.get(0)))
        {
            Type bound = variables.get(segments.get(0));
            return bound == null || depth >= MAX_BOUND_DEPTH ? OBJECT : erase(bound, variables, depth + 1);
        }
        return resolve(segments);
    }

    /** Name segments of a class or interface type, or {@code null} for other types (wildcards, unions...). */
    private static List<String> segments(Type type)
    {
        if (type instanceof SimpleType simple)
            return new ArrayList<>(Arrays.asList(simple.getName().getFullyQualifiedName().split("\\.")));
        if (type instanceof ParameterizedType parameterized)
            return segments(parameterized.getType());
        if (type instanceof QualifiedType qualified)
        {
            List<String> segments = segments(qualified.getQualifier());
            if (segments != null)
                segments.add(qualified.getName().getIdentifier());
            return segments;
        }
        if (type instanceof NameQualifiedType nameQualified)
        {
            List<String> segments = new ArrayList<>(
                    Arrays.asList(nameQualified.getQualifier().getFullyQualifiedName().split("\\.")));
            segments.add(nameQualified.getName().getIdentifier());
            return segments;
        }
        return null;
    }

    private TypeKey resolve(List<String> segments)
    {
        String first = segments.get(0);
        String simple = segments.get(segments.size() - 1);
        String imported = imports.get(first);
        if (imported != null)
        {
            List<String> rest = segments.subList(1, segments.size());
            return new TypeKey(rest.isEmpty() ? imported : imported + "." + String.join(".", rest), simple, 0);
        }
        // A lower-case first segment is a package name: the type is fully qualified as written.
        if (segments.size() > 1 && Character.isLowerCase(first.charAt(0)))
            return new TypeKey(String.join(".", segments), simple, 0);
        return new TypeKey(null, simple, 0);
    }
}

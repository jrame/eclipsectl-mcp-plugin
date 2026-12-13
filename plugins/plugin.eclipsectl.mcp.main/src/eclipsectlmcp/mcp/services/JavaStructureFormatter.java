package eclipsectlmcp.mcp.services;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.jdt.core.dom.ASTNode;
import org.eclipse.jdt.core.dom.AbstractTypeDeclaration;
import org.eclipse.jdt.core.dom.AnnotationTypeDeclaration;
import org.eclipse.jdt.core.dom.AnnotationTypeMemberDeclaration;
import org.eclipse.jdt.core.dom.BodyDeclaration;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.EnumConstantDeclaration;
import org.eclipse.jdt.core.dom.EnumDeclaration;
import org.eclipse.jdt.core.dom.FieldDeclaration;
import org.eclipse.jdt.core.dom.Initializer;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.Modifier;
import org.eclipse.jdt.core.dom.RecordDeclaration;
import org.eclipse.jdt.core.dom.SingleVariableDeclaration;
import org.eclipse.jdt.core.dom.TypeDeclaration;
import org.eclipse.jdt.core.dom.VariableDeclarationFragment;

/**
 * Structure of Java types for {@code readJava}, one declaration per line with its 1-based line range (javadoc and
 * annotations included), computed from a JDT DOM tree of the text that was read.
 * <p>Signatures are rebuilt from the tree: modifiers are kept, annotations and bodies are left out, so the
 * structure stays short even for heavily annotated code.</p>
 */
final class JavaStructureFormatter
{
    private final CompilationUnit unit;

    JavaStructureFormatter(CompilationUnit unit)
    {
        this.unit = unit;
    }

    /** Appends the type, its members and, recursively, its member types. */
    void appendType(StringBuilder out, AbstractTypeDeclaration type, String indent)
    {
        out.append(indent).append(typeHeader(type)).append(' ').append(lines(type)).append('\n');
        String inner = indent + "  ";
        if (type instanceof EnumDeclaration enumeration)
            for (Object constant : enumeration.enumConstants())
                out.append(inner).append("constant ").append(((EnumConstantDeclaration) constant).getName().getIdentifier())
                   .append(' ').append(lines((ASTNode) constant)).append('\n');
        for (BodyDeclaration member : JavaDeclarationUtilities.bodyDeclarations(type))
        {
            if (member instanceof AbstractTypeDeclaration nested)
                appendType(out, nested, inner);
            else
                out.append(inner).append(member(member)).append(' ').append(lines(member)).append('\n');
        }
    }

    /** {@code (line 5)} or {@code (lines 5-9)} for the whole node, javadoc and annotations included. */
    String lines(ASTNode node)
    {
        int start = startLine(node);
        int end = endLine(node);
        return start == end ? "(line " + start + ")" : "(lines " + start + "-" + end + ")";
    }

    int startLine(ASTNode node)
    {
        return unit.getLineNumber(node.getStartPosition());
    }

    int endLine(ASTNode node)
    {
        return unit.getLineNumber(node.getStartPosition() + Math.max(0, node.getLength() - 1));
    }

    static String typeHeader(AbstractTypeDeclaration type)
    {
        StringBuilder header = new StringBuilder(modifiers(type.modifiers()));
        String name = type.getName().getIdentifier();
        if (type instanceof TypeDeclaration declaration)
        {
            header.append(declaration.isInterface() ? "interface " : "class ").append(name)
                  .append(typeParameters(declaration.typeParameters()));
            if (declaration.getSuperclassType() != null)
                header.append(" extends ").append(declaration.getSuperclassType());
            appendList(header, declaration.isInterface() ? " extends " : " implements ", declaration.superInterfaceTypes());
            appendList(header, " permits ", declaration.permittedTypes());
        }
        else if (type instanceof EnumDeclaration declaration)
        {
            header.append("enum ").append(name);
            appendList(header, " implements ", declaration.superInterfaceTypes());
        }
        else if (type instanceof RecordDeclaration declaration)
        {
            header.append("record ").append(name).append(typeParameters(declaration.typeParameters())).append('(')
                  .append(parameters(declaration.recordComponents())).append(')');
            appendList(header, " implements ", declaration.superInterfaceTypes());
        }
        else if (type instanceof AnnotationTypeDeclaration)
            header.append("@interface ").append(name);
        return header.toString();
    }

    static String member(BodyDeclaration member)
    {
        if (member instanceof FieldDeclaration field)
        {
            List<String> names = new ArrayList<>();
            for (Object fragment : field.fragments())
            {
                VariableDeclarationFragment variable = (VariableDeclarationFragment) fragment;
                names.add(variable.getName().getIdentifier() + "[]".repeat(variable.getExtraDimensions()));
            }
            return "field " + modifiers(field.modifiers()) + field.getType() + " " + String.join(", ", names);
        }
        if (member instanceof MethodDeclaration method)
            return method.isCompactConstructor() ? "compact constructor " + modifiers(method.modifiers())
                    + method.getName().getIdentifier()
                    : (method.isConstructor() ? "constructor " : "method ") + methodSignature(method);
        if (member instanceof Initializer initializer)
            return Modifier.isStatic(initializer.getModifiers()) ? "static initializer" : "initializer";
        if (member instanceof AnnotationTypeMemberDeclaration annotationMember)
            return "member " + annotationMember.getType() + " " + annotationMember.getName().getIdentifier() + "()"
                    + (annotationMember.getDefault() != null ? " default " + annotationMember.getDefault() : "");
        return member.getClass().getSimpleName();
    }

    static String methodSignature(MethodDeclaration method)
    {
        StringBuilder signature = new StringBuilder(modifiers(method.modifiers()));
        String typeParameters = typeParameters(method.typeParameters());
        if (!typeParameters.isEmpty())
            signature.append(typeParameters).append(' ');
        if (!method.isConstructor() && method.getReturnType2() != null)
            signature.append(method.getReturnType2()).append("[]".repeat(method.getExtraDimensions())).append(' ');
        signature.append(method.getName().getIdentifier()).append('(').append(parameters(method.parameters())).append(')');
        appendList(signature, " throws ", method.thrownExceptionTypes());
        return signature.toString();
    }

    /** Modifier keywords followed by a space ({@code "public static "}), without annotations. */
    private static String modifiers(List<?> modifiers)
    {
        StringBuilder keywords = new StringBuilder();
        for (Object modifier : modifiers)
            if (modifier instanceof Modifier keyword)
                keywords.append(keyword.getKeyword()).append(' ');
        return keywords.toString();
    }

    private static String typeParameters(List<?> parameters)
    {
        if (parameters.isEmpty())
            return "";
        List<String> names = new ArrayList<>();
        for (Object parameter : parameters)
            names.add(parameter.toString());
        return "<" + String.join(", ", names) + ">";
    }

    private static String parameters(List<?> parameters)
    {
        List<String> written = new ArrayList<>();
        for (Object item : parameters)
        {
            SingleVariableDeclaration parameter = (SingleVariableDeclaration) item;
            written.add(parameter.getType() + (parameter.isVarargs() ? "..." : "") + " "
                    + parameter.getName().getIdentifier() + "[]".repeat(parameter.getExtraDimensions()));
        }
        return String.join(", ", written);
    }

    private static void appendList(StringBuilder out, String keyword, List<?> items)
    {
        if (items.isEmpty())
            return;
        List<String> names = new ArrayList<>();
        for (Object item : items)
            names.add(item.toString());
        out.append(keyword).append(String.join(", ", names));
    }
}

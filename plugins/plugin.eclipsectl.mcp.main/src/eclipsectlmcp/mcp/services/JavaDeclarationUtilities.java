package eclipsectlmcp.mcp.services;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;

import org.eclipse.jdt.core.compiler.CategorizedProblem;
import org.eclipse.jdt.core.compiler.IProblem;
import org.eclipse.jdt.core.dom.AST;
import org.eclipse.jdt.core.dom.ASTNode;
import org.eclipse.jdt.core.dom.ASTParser;
import org.eclipse.jdt.core.dom.AbstractTypeDeclaration;
import org.eclipse.jdt.core.dom.AnnotationTypeDeclaration;
import org.eclipse.jdt.core.dom.BodyDeclaration;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.EnumDeclaration;
import org.eclipse.jdt.core.dom.FieldDeclaration;
import org.eclipse.jdt.core.dom.RecordDeclaration;
import org.eclipse.jdt.core.dom.TypeDeclaration;
import org.eclipse.jdt.core.dom.VariableDeclarationFragment;

/** DOM helpers for {@link JavaMemberMerger}: parsing, type lookup, validation and naming of declarations. */
final class JavaDeclarationUtilities
{
    private JavaDeclarationUtilities()
    {
    }

    static AbstractTypeDeclaration findType(CompilationUnit unit, String className)
    {
        List<?> candidates = unit.types();
        if (className == null || className.isBlank())
            return candidates.isEmpty() ? null : (AbstractTypeDeclaration) candidates.get(0);
        String name = className.trim().replace('$', '.');
        if (unit.getPackage() != null)
        {
            String packagePrefix = unit.getPackage().getName().getFullyQualifiedName() + ".";
            if (name.startsWith(packagePrefix))
                name = name.substring(packagePrefix.length());
        }
        AbstractTypeDeclaration current = null;
        for (String part : name.split("\\."))
        {
            current = null;
            for (Object item : candidates)
                if (item instanceof AbstractTypeDeclaration type && type.getName().getIdentifier().equals(part))
                {
                    current = type;
                    break;
                }
            if (current == null)
                return null;
            candidates = current.bodyDeclarations();
        }
        return current;
    }

    static CompilationUnit parse(String source, Map<String, String> options)
    {
        ASTParser parser = ASTParser.newParser(AST.getJLSLatest());
        parser.setKind(ASTParser.K_COMPILATION_UNIT);
        parser.setCompilerOptions(options);
        parser.setSource(source.toCharArray());
        return (CompilationUnit) parser.createAST(null);
    }

    static String wrapperHeader(AbstractTypeDeclaration type)
    {
        String name = type.getName().getIdentifier();
        if (type instanceof EnumDeclaration)
            return "enum " + name + " {;";
        if (type instanceof RecordDeclaration)
            return "record " + name + "() {";
        if (type instanceof AnnotationTypeDeclaration)
            return "@interface " + name + " {";
        if (type instanceof TypeDeclaration declaration && declaration.isInterface())
            return "interface " + name + " {";
        return "class " + name + " {";
    }

    static void requireValid(CompilationUnit unit)
    {
        List<String> errors = new ArrayList<>();
        for (IProblem problem : unit.getProblems())
        {
            if (!problem.isError() || problem instanceof CategorizedProblem categorized
                    && categorized.getCategoryID() == CategorizedProblem.CAT_JAVADOC)
                continue;
            // Line 1 is the wrapper header.
            errors.add("  Line " + Math.max(1, problem.getSourceLineNumber() - 1) + ": " + problem.getMessage());
        }
        if (!errors.isEmpty())
            throw new IllegalArgumentException("Error: newSource is not valid Java member source:\n"
                    + String.join("\n", errors.subList(0, Math.min(5, errors.size())))
                    + "\nNo changes were written.");
        if (unit.types().size() != 1)
            throw new IllegalArgumentException("Error: newSource has unbalanced braces: it must only contain class "
                    + "members. No changes were written.");
    }

    static void requireWellFormed(ASTNode node, String label)
    {
        if ((node.getFlags() & (ASTNode.MALFORMED | ASTNode.RECOVERED)) != 0)
            throw new IllegalArgumentException("Error: The existing declaration of '" + label
                    + "' has syntax errors; fix them before writing it. No changes were written.");
    }

    static List<String> fieldNames(FieldDeclaration field)
    {
        List<String> names = new ArrayList<>();
        for (Object fragment : field.fragments())
            names.add(((VariableDeclarationFragment) fragment).getName().getIdentifier());
        return names;
    }

    @SuppressWarnings("unchecked")
    static List<BodyDeclaration> bodyDeclarations(AbstractTypeDeclaration type)
    {
        return type.bodyDeclarations();
    }

    static String kind(AbstractTypeDeclaration type)
    {
        if (type instanceof EnumDeclaration)
            return "enum";
        if (type instanceof RecordDeclaration)
            return "record";
        if (type instanceof AnnotationTypeDeclaration)
            return "annotation type";
        return type instanceof TypeDeclaration declaration && declaration.isInterface() ? "interface" : "class";
    }

    static String qualifiedName(CompilationUnit unit, AbstractTypeDeclaration type)
    {
        Deque<String> names = new ArrayDeque<>();
        for (ASTNode node = type; node instanceof AbstractTypeDeclaration declaration; node = node.getParent())
            names.push(declaration.getName().getIdentifier());
        String packageName = unit.getPackage() == null ? "" : unit.getPackage().getName().getFullyQualifiedName() + ".";
        return packageName + String.join(".", names);
    }

    static String orDefault(String value, String fallback)
    {
        return value != null ? value : fallback;
    }
}

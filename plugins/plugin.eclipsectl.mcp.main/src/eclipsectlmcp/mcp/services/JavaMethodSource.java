package eclipsectlmcp.mcp.services;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

import org.eclipse.jdt.core.Flags;
import org.eclipse.jdt.core.IMethod;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.core.JavaModelException;
import org.eclipse.jdt.core.Signature;
import org.eclipse.jdt.core.dom.AST;
import org.eclipse.jdt.core.dom.ASTParser;
import org.eclipse.jdt.core.dom.AbstractTypeDeclaration;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.ImportDeclaration;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.SingleVariableDeclaration;

/** Selects a declared method by name and, optionally, its erased parameter types. */
record JavaMethodSource(String name, List<String> parameterTypes) {
    private static final String IDENTIFIER = "\\p{javaJavaIdentifierStart}\\p{javaJavaIdentifierPart}*";
    private static final String QUALIFIED_NAME = IDENTIFIER + "(?:\\." + IDENTIFIER + ")*";
    private static final Pattern CLASS_NAME = Pattern.compile(QUALIFIED_NAME);
    private static final Pattern METHOD_NAME = Pattern.compile(IDENTIFIER);
    private static final Pattern PARAMETER_TYPE = Pattern.compile(QUALIFIED_NAME + "(?:\\[\\])*");

    static JavaMethodSource parse(String className, String selector) {
        validateClassName(className);
        String[] parts = selector.split("/", 2);
        if (METHOD_NAME.matcher(parts[0]).matches()) {
            if (parts.length == 1) return new JavaMethodSource(parts[0], null);
            if (parts[1].equals("0")) return new JavaMethodSource(parts[0], List.of());

            var types = Arrays.stream(parts[1].split(",", -1))
                    .map(type -> type.strip().replace("...", "[]"))
                    .toList();
            if (types.stream().allMatch(type -> PARAMETER_TYPE.matcher(type).matches())) {
                return new JavaMethodSource(parts[0], types);
            }
        }
        throw new IllegalArgumentException("Invalid method selector. Use Class::method, Class::method/0, "
                + "or Class::method/Type1,Type2.");
    }

    static void validateClassName(String className) {
        if (!CLASS_NAME.matcher(className).matches()) {
            throw new IllegalArgumentException("Invalid Java class name. Use a fully qualified class name.");
        }
    }

    static String listMembers(IType type) throws JavaModelException {
        var members = new ArrayList<String>();
        for (var field : type.getFields()) {
            if (!Flags.isSynthetic(field.getFlags())) {
                members.add("- " + Signature.toString(field.getTypeSignature()) + " " + field.getElementName());
            }
        }
        for (IMethod method : type.getMethods()) {
            if (Flags.isSynthetic(method.getFlags()) || Flags.isBridge(method.getFlags())) continue;
            var parameters = parameterNames(method, type);
            String signature = signature(method, parameters);
            if (method.isConstructor()) {
                members.add("- " + signature + " (constructor)");
            } else {
                String selector = method.getElementName() + "/" + (parameters.isEmpty() ? "0" : String.join(",", parameters));
                members.add("- " + Signature.toString(method.getReturnType()) + " " + signature + "  [::" + selector + "]");
            }
        }
        for (IType nested : type.getTypes()) {
            members.add("- " + nested.getElementName() + " (nested type)");
        }
        String className = type.getFullyQualifiedName('.');
        if (members.isEmpty()) return "No declared members in " + className + ".";
        return "Declared members of " + className + " (" + members.size() + ")\n"
                + "Append a method selector in brackets to the class name to read its source.\n\n"
                + String.join("\n", members);
    }

    IMethod find(IType type) throws JavaModelException {
        var matches = new ArrayList<IMethod>();
        for (IMethod method : type.getMethods()) {
            if (method.getElementName().equals(name) && !method.isConstructor()
                    && !Flags.isBridge(method.getFlags()) && !Flags.isSynthetic(method.getFlags())
                    && matchesParameters(method, type)) {
                matches.add(method);
            }
        }
        if (matches.size() > 1) {
            var choices = new ArrayList<String>();
            for (IMethod method : matches) {
                choices.add(signature(method, parameterNames(method, type)));
            }
            choices.sort(String::compareTo);
            throw new IllegalArgumentException("Method '" + name + "' is ambiguous. Specify /0 or /Type1,Type2."
                    + "\n- " + String.join("\n- ", choices));
        }
        return matches.isEmpty() ? null : matches.getFirst();
    }

    private boolean matchesParameters(IMethod method, IType type) throws JavaModelException {
        if (parameterTypes == null) return true;
        String[] signatures = method.getParameterTypes();
        if (signatures.length != parameterTypes.size()) return false;
        for (int i = 0; i < signatures.length; i++) {
            String expected = parameterTypes.get(i);
            String actual = parameterName(signatures[i]);
            if (expected.equals(actual) || expected.equals(simpleName(actual))) continue;
            if (!expected.contains(".") || !expected.equals(qualifiedParameterName(signatures[i], type))) return false;
        }
        return true;
    }

    private static String signature(IMethod method, List<String> parameters) {
        return method.getElementName() + "(" + String.join(", ", parameters) + ")";
    }

    private static List<String> parameterNames(IMethod method, IType type) throws JavaModelException {
        var names = new ArrayList<String>();
        for (String signature : method.getParameterTypes()) {
            names.add(qualifiedParameterName(signature, type));
        }
        return names;
    }

    private static String qualifiedParameterName(String signature, IType type) throws JavaModelException {
        String element = Signature.getElementType(Signature.getTypeErasure(signature));
        if (element.charAt(0) == Signature.C_UNRESOLVED) {
            String[][] resolved = type.resolveType(Signature.toString(element));
            if (resolved != null && resolved.length == 1) {
                String qualified = resolved[0][0].isEmpty() ? resolved[0][1] : resolved[0][0] + "." + resolved[0][1];
                return qualified.replace('$', '.') + "[]".repeat(Signature.getArrayCount(signature));
            }
        }
        return parameterName(signature);
    }

    private static String parameterName(String signature) {
        return Signature.toString(Signature.getTypeErasure(signature)).replace('$', '.');
    }

    static String fromDecompiled(String source, IMethod method) {
        var parser = ASTParser.newParser(AST.getJLSLatest());
        var options = JavaCore.getOptions();
        JavaCore.setComplianceOptions(JavaCore.latestSupportedJavaVersion(), options);
        parser.setCompilerOptions(options);
        parser.setSource(source.toCharArray());
        var unit = (CompilationUnit) parser.createAST(null);
        var typeNames = new ArrayList<String>();
        for (IType type = method.getDeclaringType(); type != null; type = type.getDeclaringType()) {
            typeNames.addFirst(type.getElementName());
        }
        AbstractTypeDeclaration declaration = findType(unit.types(), typeNames.getFirst());
        for (int i = 1; i < typeNames.size() && declaration != null; i++) {
            declaration = findType(declaration.bodyDeclarations(), typeNames.get(i));
        }
        if (declaration == null && typeNames.size() > 1) {
            declaration = findType(unit.types(), String.join("$", typeNames));
            if (declaration == null) declaration = findType(unit.types(), typeNames.getLast());
        }
        var matches = new ArrayList<MethodDeclaration>();
        if (declaration != null) {
            var expected = Arrays.stream(method.getParameterTypes()).map(JavaMethodSource::parameterName).toList();
            for (Object member : declaration.bodyDeclarations()) {
                if (member instanceof MethodDeclaration candidate && !candidate.isConstructor()
                        && candidate.getName().getIdentifier().equals(method.getElementName())
                        && matchesDecompiledParameters(unit, candidate, expected)) {
                    matches.add(candidate);
                }
            }
        }
        if (matches.size() != 1) {
            throw new IllegalStateException("Could not identify the requested method in the decompiled source.");
        }
        var match = matches.getFirst();
        String result = source.substring(match.getStartPosition(), match.getStartPosition() + match.getLength());
        return source.startsWith("// Decompiled by Enhanced Class Decompiler (")
                ? source.substring(0, source.indexOf('\n') + 1) + result : result;
    }

    private static AbstractTypeDeclaration findType(List<?> declarations, String name) {
        for (Object declaration : declarations) {
            if (declaration instanceof AbstractTypeDeclaration type && type.getName().getIdentifier().equals(name)) {
                return type;
            }
        }
        return null;
    }

    private static boolean matchesDecompiledParameters(CompilationUnit unit, MethodDeclaration method,
            List<String> expected) {
        if (method.parameters().size() != expected.size()) return false;
        for (int i = 0; i < expected.size(); i++) {
            var param = (SingleVariableDeclaration) method.parameters().get(i);
            int extraDimensions = param.getExtraDimensions() + (param.isVarargs() ? 1 : 0);
            String signature = Signature.createTypeSignature(param.getType().toString(), false);
            String actual = parameterName(signature) + "[]".repeat(extraDimensions);
            String qualified = qualifyImport(unit, actual);
            String desired = expected.get(i);
            if (!desired.equals(qualified) && !desired.endsWith("." + qualified)) return false;
        }
        return true;
    }

    private static String qualifyImport(CompilationUnit unit, String type) {
        int end = type.indexOf('.');
        if (end < 0) end = type.indexOf('[');
        if (end < 0) end = type.length();
        String firstSegment = type.substring(0, end);
        for (Object item : unit.imports()) {
            var declaration = (ImportDeclaration) item;
            String qualified = declaration.getName().getFullyQualifiedName();
            if (!declaration.isOnDemand() && simpleName(qualified).equals(firstSegment)) {
                return qualified + type.substring(end);
            }
        }
        return type;
    }

    private static String simpleName(String type) {
        return type.substring(type.lastIndexOf('.') + 1);
    }
}

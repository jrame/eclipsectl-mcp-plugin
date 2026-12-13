package eclipsectlmcp.mcp.services;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.jdt.core.IMethod;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.JavaModelException;
import org.eclipse.jdt.core.Signature;

/**
 * Selects one method of a type from its name and an optional, human-readable parameter list such as
 * {@code "String, int"}, {@code "(java.util.List<String>)"} or {@code "()"}. JDT type signatures
 * ({@code "QString;,I"}) are still accepted. Parameter types match on their erasure, by qualified or simple name.
 */
public final class JavaMethodLookup
{
    private JavaMethodLookup() { }

    /**
     * The selected method, or {@code null} when no method matches.
     *
     * @throws IllegalArgumentException when several overloads match: the message lists them
     */
    public static IMethod find(IType type, String methodName, String parameterTypes) throws JavaModelException
    {
        List<String> requested = parseParameterTypes(parameterTypes);
        if (requested != null && !requested.isEmpty())
        {
            try
            {
                IMethod exact = type.getMethod(methodName, requested.toArray(String[]::new));
                if (exact.exists())
                    return exact; // JDT type signatures, as accepted before.
            }
            catch (IllegalArgumentException e)
            {
                // Not a JDT signature: matched by readable type names below.
            }
        }
        List<IMethod> candidates = new ArrayList<>();
        for (IMethod method : type.getMethods())
        {
            if (method.getElementName().equals(methodName) && (requested == null || matches(method, requested)))
                candidates.add(method);
        }
        if (candidates.size() > 1)
        {
            StringBuilder message = new StringBuilder("Error: Method '").append(methodName).append("' of ")
                    .append(type.getFullyQualifiedName()).append(" is ambiguous (").append(candidates.size())
                    .append(" overloads):\n");
            for (IMethod candidate : candidates)
                message.append("  ").append(describe(candidate)).append("\n");
            message.append("Give methodSignature with the parameter types, e.g. 'String,int' or '()'.");
            throw new IllegalArgumentException(message.toString());
        }
        return candidates.isEmpty() ? null : candidates.get(0);
    }

    /** Readable form of a method, e.g. {@code save(String, int)}. */
    public static String describe(IMethod method)
    {
        List<String> types = new ArrayList<>();
        for (String parameter : method.getParameterTypes())
            types.add(Signature.toString(parameter));
        return method.getElementName() + "(" + String.join(", ", types) + ")";
    }

    /**
     * Requested parameter types in order; {@code null} when no signature is given or it is blank (any overload,
     * as clients that send empty optional arguments expect), an empty list for {@code "()"}.
     */
    static List<String> parseParameterTypes(String signature)
    {
        if (signature == null || signature.isBlank())
            return null;
        String text = signature.strip();
        if (text.startsWith("(") && text.endsWith(")"))
            text = text.substring(1, text.length() - 1).strip();
        List<String> types = new ArrayList<>();
        if (text.isEmpty())
            return types;
        int depth = 0;
        int start = 0;
        for (int i = 0; i < text.length(); i++)
        {
            char c = text.charAt(i);
            if (c == '<')
                depth++;
            else if (c == '>')
                depth--;
            else if (c == ',' && depth == 0)
            {
                types.add(text.substring(start, i).strip());
                start = i + 1;
            }
        }
        types.add(text.substring(start).strip());
        return types;
    }

    private static boolean matches(IMethod method, List<String> requested)
    {
        String[] actual = method.getParameterTypes();
        if (actual.length != requested.size())
            return false;
        for (int i = 0; i < actual.length; i++)
        {
            String declared = normalize(Signature.toString(Signature.getTypeErasure(actual[i])));
            String wanted = normalize(requested.get(i));
            if (!declared.equals(wanted) && !simpleName(declared).equals(simpleName(wanted)))
                return false;
        }
        return true;
    }

    /** Erasure without blanks; varargs as arrays; a trailing parameter name ("String name") is dropped. */
    static String normalize(String type)
    {
        StringBuilder erased = new StringBuilder();
        int depth = 0;
        for (char c : type.toCharArray())
        {
            if (c == '<')
                depth++;
            else if (c == '>')
                depth--;
            else if (depth == 0)
                erased.append(c);
        }
        String text = erased.toString().strip();
        int space = text.lastIndexOf(' ');
        if (space > 0 && Character.isJavaIdentifierStart(text.charAt(space + 1)))
            text = text.substring(0, space);
        return text.replaceAll("\\s+", "").replace("...", "[]").replace('$', '.');
    }

    private static String simpleName(String type)
    {
        int brackets = type.indexOf('[');
        String base = brackets < 0 ? type : type.substring(0, brackets);
        String suffix = brackets < 0 ? "" : type.substring(brackets);
        return base.substring(base.lastIndexOf('.') + 1) + suffix;
    }
}

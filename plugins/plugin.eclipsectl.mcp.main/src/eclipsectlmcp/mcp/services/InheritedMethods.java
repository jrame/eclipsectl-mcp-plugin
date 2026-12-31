package eclipsectlmcp.mcp.services;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.eclipse.jdt.core.IJavaElement;
import org.eclipse.jdt.core.IMethod;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.JavaModelException;
import org.eclipse.jdt.core.dom.AST;
import org.eclipse.jdt.core.dom.ASTParser;
import org.eclipse.jdt.core.dom.IMethodBinding;
import org.eclipse.jdt.core.dom.ITypeBinding;
import org.eclipse.jdt.core.dom.Modifier;

import eclipsectlmcp.mcp.ToolExecution;
import eclipsectlmcp.mcp.services.JavaMethodLookup.TypeName;

/**
 * Finds the methods that a type inherits. It reads the bindings of the compiler, which replace the type parameters of a
 * supertype: with {@code class Child extends Parent<String>}, {@code save(T)} of Parent is {@code save(String)} in Child.
 */
final class InheritedMethods
{
    /**
     * @param method the declaration in the supertype
     * @param signature its erased parameter types as the subtype sees them: the same for the unrelated interfaces that
     *        declare one method, different for overloads
     */
    record Inherited(IMethod method, String signature) { }

    private InheritedMethods() { }

    /**
     * The inherited methods with these parameter types: several when unrelated interfaces declare the method, or when
     * simple type names stand for several types.
     *
     * @param others receives the inherited methods with this name but other parameter types
     */
    static List<Inherited> find(IType type, String name, List<String> parameters, Set<String> others) throws JavaModelException
    {
        ITypeBinding binding = binding(type);
        if (binding == null)
            return List.of();
        List<Inherited> found = new ArrayList<>();
        for (IMethodBinding inherited : inheritedMethods(binding, name))
        {
            IMethod method = element(inherited);
            if (method == null)
                continue;
            // The type parameters of the declaration are accepted too, as in the declaring type.
            if (matches(inherited, parameters) || JavaMethodLookup.matches(method, parameters))
                found.add(new Inherited(method, signature(inherited)));
            else
                others.add(name + Arrays.stream(inherited.getParameterTypes()).map(ITypeBinding::getName)
                        .collect(Collectors.joining(", ", "(", ")")));
        }
        return found;
    }

    private static ITypeBinding binding(IType type)
    {
        ASTParser parser = ASTParser.newParser(AST.getJLSLatest());
        parser.setProject(type.getJavaProject());
        parser.setBindingsRecovery(true);
        parser.setIgnoreMethodBodies(true);
        return parser.createBindings(new IJavaElement[] { type }, ToolExecution.monitor())[0] instanceof ITypeBinding binding
                ? binding : null;
    }

    /** The methods with this name in the supertypes, without those that are private, out of reach or overridden. */
    private static List<IMethodBinding> inheritedMethods(ITypeBinding type, String name)
    {
        List<IMethodBinding> own = methods(type, name);
        List<IMethodBinding> inherited = new ArrayList<>();
        // A method without modifier is only inherited from class to class within its package.
        Set<String> packages = new HashSet<>(Set.of(packageName(type)));
        for (ITypeBinding superclass = type.getSuperclass(); superclass != null; superclass = superclass.getSuperclass())
        {
            boolean samePackage = packages.equals(Set.of(packageName(superclass)));
            for (IMethodBinding method : methods(superclass, name))
            {
                int modifiers = method.getModifiers();
                if (Modifier.isPublic(modifiers) || Modifier.isProtected(modifiers) || !Modifier.isPrivate(modifiers) && samePackage)
                    inherited.add(method);
            }
            packages.add(packageName(superclass));
        }
        for (ITypeBinding supertype : supertypes(type).values())
        {
            if (!supertype.isInterface())
                continue;
            for (IMethodBinding method : methods(supertype, name))
            {
                if (!Modifier.isStatic(method.getModifiers()) && !Modifier.isPrivate(method.getModifiers()))
                    inherited.add(method);
            }
        }
        List<IMethodBinding> all = new ArrayList<>(own);
        all.addAll(inherited);
        return inherited.stream().filter(method -> all.stream().noneMatch(other -> other != method && hides(other, method))).toList();
    }

    /** Whether the declaration {@code method} replaces {@code other} in the types that inherit both. */
    private static boolean hides(IMethodBinding method, IMethodBinding other)
    {
        ITypeBinding declaring = method.getDeclaringClass();
        ITypeBinding otherDeclaring = other.getDeclaringClass();
        boolean classFirst = !declaring.isInterface() && otherDeclaring.isInterface();
        return (classFirst || supertypes(declaring).containsKey(key(otherDeclaring))) && method.isSubsignature(other);
    }

    private static List<IMethodBinding> methods(ITypeBinding type, String name)
    {
        return Arrays.stream(type.getDeclaredMethods()).filter(method -> !method.isConstructor() && method.getName().equals(name)).toList();
    }

    /** All supertypes with their type arguments, the nearest superclass first, by the key of their erasure. */
    private static Map<String, ITypeBinding> supertypes(ITypeBinding type)
    {
        Map<String, ITypeBinding> supertypes = new LinkedHashMap<>();
        addSupertypes(type, supertypes);
        return supertypes;
    }

    private static void addSupertypes(ITypeBinding type, Map<String, ITypeBinding> supertypes)
    {
        List<ITypeBinding> direct = new ArrayList<>(Arrays.asList(type.getInterfaces()));
        if (type.getSuperclass() != null)
            direct.add(0, type.getSuperclass());
        for (ITypeBinding supertype : direct)
        {
            if (supertypes.putIfAbsent(key(supertype), supertype) == null)
                addSupertypes(supertype, supertypes);
        }
    }

    private static String key(ITypeBinding type)
    {
        return type.getErasure().getKey();
    }

    private static String packageName(ITypeBinding type)
    {
        return type.getPackage() == null ? "" : type.getPackage().getName();
    }

    private static boolean matches(IMethodBinding method, List<String> parameters)
    {
        ITypeBinding[] types = method.getParameterTypes();
        if (types.length != parameters.size())
            return false;
        for (int i = 0; i < types.length; i++)
        {
            if (!typeName(types[i]).matches(JavaMethodLookup.normalize(parameters.get(i))))
                return false;
        }
        return true;
    }

    private static String signature(IMethodBinding method)
    {
        return Arrays.stream(method.getParameterTypes()).map(type -> typeName(type).qualified()).collect(Collectors.joining(","));
    }

    private static TypeName typeName(ITypeBinding type)
    {
        ITypeBinding erasure = type.getErasure();
        String name = JavaMethodLookup.normalize(erasure.getQualifiedName());
        String packageName = packageName(erasure.isArray() ? erasure.getElementType() : erasure);
        return packageName.isEmpty() || !name.startsWith(packageName + ".") ? new TypeName("", name)
                : new TypeName(packageName, name.substring(packageName.length() + 1));
    }

    /** The declaration in the Java model, as its type lists it: the element of a binding also carries type arguments. */
    private static IMethod element(IMethodBinding binding) throws JavaModelException
    {
        if (!(binding.getMethodDeclaration().getJavaElement() instanceof IMethod element))
            return null;
        for (IMethod method : element.getDeclaringType().getMethods())
        {
            if (method.equals(element))
                return method;
        }
        return null;
    }
}

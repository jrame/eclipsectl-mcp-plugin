package eclipsectlmcp.mcp.services;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.core.runtime.IPath;
import org.eclipse.jdt.core.Flags;
import org.eclipse.jdt.core.IField;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IMember;
import org.eclipse.jdt.core.IMethod;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.ITypeHierarchy;
import org.eclipse.jdt.core.JavaModelException;
import org.eclipse.jdt.core.search.IJavaSearchConstants;
import org.eclipse.jdt.core.search.SearchPattern;
import org.eclipse.jdt.internal.core.search.matching.MethodPattern;

import eclipsectlmcp.mcp.ToolExecution;

/**
 * The methods or fields that a qualified name such as {@code com.example.User.save(String)} designates. Searching for
 * these elements is exact, whereas a search by name also returns the homonyms and overloads JDT cannot rule out.
 *
 * @param members every declaration found, one per project or library that declares the type
 * @param overloads the methods selected in one type; more than one when the name has no parameter types
 * @param inheritedFrom the types that declare the method, when the type in the name only inherits it
 */
record ReferenceTarget(List<IMember> members, int overloads, Set<String> inheritedFrom)
{
    /** As the search of the Java editor does: a use of {@code List<String>} is a use of {@code List}. */
    private static final int MATCH_RULE = SearchPattern.R_EXACT_MATCH | SearchPattern.R_CASE_SENSITIVE | SearchPattern.R_ERASURE_MATCH;

    /**
     * Resolves a qualified method or field name. A method given with its parameter types may also be inherited.
     *
     * @return {@code null} when the name is not qualified, or when its type is unknown or has no such member of its own:
     *         the caller then searches by name
     * @throws IllegalArgumentException when the type has methods with this name but neither declares nor inherits one
     *         with these parameter types
     */
    static ReferenceTarget resolve(IJavaProject[] projects, String name, boolean method) throws JavaModelException
    {
        int parenthesis = method ? name.indexOf('(') : -1;
        String qualified = parenthesis < 0 ? name : name.substring(0, parenthesis).strip();
        List<String> parameters = parenthesis < 0 ? null : JavaMethodLookup.parseParameterTypes(name.substring(parenthesis));
        int dot = qualified.lastIndexOf('.');
        if (dot <= 0 || dot == qualified.length() - 1)
            return null;

        List<IMember> members = new ArrayList<>();
        Set<IPath> declarations = new HashSet<>();
        Set<String> others = new LinkedHashSet<>();
        Set<String> inheritable = new LinkedHashSet<>();
        Set<String> inheritedFrom = new LinkedHashSet<>();
        int overloads = 0;
        for (IJavaProject project : projects)
        {
            IType type = project.findType(qualified.substring(0, dot));
            if (type == null || !type.exists() || !declarations.add(type.getPath()))
                continue;
            String member = qualified.substring(dot + 1);
            if (method)
            {
                int selected = 0;
                for (IMethod candidate : type.getMethods())
                {
                    if (!candidate.getElementName().equals(member))
                        continue;
                    if (parameters == null || JavaMethodLookup.matches(candidate, parameters))
                    {
                        members.add(candidate);
                        selected++;
                    }
                    else
                        others.add(JavaMethodLookup.describe(candidate));
                }
                if (selected == 0 && parameters != null)
                {
                    for (IMethod inherited : inheritedMethods(type, member, parameters, inheritable))
                    {
                        // Several projects can declare subtypes of the same type.
                        if (!members.contains(inherited))
                            members.add(inherited);
                        inheritedFrom.add(inherited.getDeclaringType().getFullyQualifiedName('.'));
                    }
                }
                overloads = Math.max(overloads, selected);
            }
            else
            {
                IField field = type.getField(member);
                if (field.exists())
                    members.add(field);
            }
        }
        if (members.isEmpty() && !others.isEmpty())
            throw new IllegalArgumentException("Error: No method '" + name + "'. " + qualified.substring(0, dot) + " declares: "
                    + String.join("; ", others) + (inheritable.isEmpty() ? "" : ". It inherits: " + String.join("; ", inheritable)));
        return members.isEmpty() ? null : new ReferenceTarget(members, overloads, inheritedFrom);
    }

    /**
     * The inherited method that a call with these parameter types designates: that of the nearest superclass, else those
     * of the interfaces, which can be several when unrelated interfaces declare it.
     *
     * @param others receives the inherited methods with this name but other parameter types
     */
    private static List<IMethod> inheritedMethods(IType type, String name, List<String> parameters, Set<String> others)
            throws JavaModelException
    {
        ITypeHierarchy hierarchy = type.newSupertypeHierarchy(ToolExecution.monitor());
        for (IType superclass : hierarchy.getAllSuperclasses(type)) // Nearest first.
        {
            IMethod method = inheritedMethod(type, superclass, name, parameters, others);
            if (method != null)
                return List.of(method);
        }
        List<IMethod> methods = new ArrayList<>();
        for (IType superinterface : hierarchy.getAllSuperInterfaces(type))
        {
            IMethod method = inheritedMethod(type, superinterface, name, parameters, others);
            if (method != null)
                methods.add(method);
        }
        // An interface that redeclares the method hides the declaration of the interfaces it extends.
        Set<IType> hidden = new HashSet<>();
        for (IMethod method : methods)
            hidden.addAll(List.of(hierarchy.getAllSuperInterfaces(method.getDeclaringType())));
        methods.removeIf(method -> hidden.contains(method.getDeclaringType()));
        return methods;
    }

    private static IMethod inheritedMethod(IType type, IType supertype, String name, List<String> parameters, Set<String> others)
            throws JavaModelException
    {
        for (IMethod candidate : supertype.getMethods())
        {
            if (!candidate.getElementName().equals(name) || candidate.isConstructor() || !isInherited(candidate, type))
                continue;
            if (JavaMethodLookup.matches(candidate, parameters))
                return candidate;
            others.add(JavaMethodLookup.describe(candidate));
        }
        return null;
    }

    private static boolean isInherited(IMethod method, IType type) throws JavaModelException
    {
        int flags = method.getFlags();
        if (Flags.isPrivate(flags))
            return false;
        if (method.getDeclaringType().isInterface())
            return !Flags.isStatic(flags);
        return Flags.isPublic(flags) || Flags.isProtected(flags) || method.getDeclaringType().getPackageFragment().getElementName()
                .equals(type.getPackageFragment().getElementName());
    }

    SearchPattern references() throws JavaModelException
    {
        SearchPattern pattern = null;
        for (IMember member : members)
        {
            SearchPattern one = SearchPattern.createPattern(member, IJavaSearchConstants.REFERENCES, MATCH_RULE);
            if (one instanceof MethodPattern methodPattern && member instanceof IMethod method)
                qualifyParameters(methodPattern, method);
            if (one != null)
                pattern = pattern == null ? one : SearchPattern.createOrPattern(pattern, one);
        }
        return pattern;
    }

    /**
     * JDT only compares the simple names of the parameter types that the source does not qualify, so it takes the calls of
     * {@code call(java.util.Date)} for calls of {@code call(Date)}, with an imported {@code java.sql.Date}. This gives it
     * the packages, only for such overloads. Generic types are left out: JDT would then also compare their arguments.
     */
    private static void qualifyParameters(MethodPattern pattern, IMethod method) throws JavaModelException
    {
        boolean ambiguous = false;
        for (IMethod other : method.getDeclaringType().getMethods())
            ambiguous |= !other.equals(method) && JavaMethodLookup.sameSimpleNames(method, other);
        if (!ambiguous)
            return;
        String[] types = method.getParameterTypes();
        for (int i = 0; i < types.length; i++)
        {
            if (pattern.parameterQualifications[i] != null || types[i].indexOf('<') >= 0)
                continue;
            List<String> names = JavaMethodLookup.resolvedNames(method.getDeclaringType(), types[i]);
            int dot = names.size() == 1 ? names.get(0).lastIndexOf('.') : -1;
            if (dot > 0)
                pattern.parameterQualifications[i] = names.get(0).substring(0, dot).toCharArray();
        }
    }
}

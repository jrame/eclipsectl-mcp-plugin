package eclipsectlmcp.mcp.services;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.Supplier;

import org.eclipse.e4.core.di.annotations.Creatable;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IMethod;
import org.eclipse.jdt.core.IType;

import eclipsectlmcp.mcp.ToolExecution;

/** Reads Java source from the workspace, attached sources, or optional binary decompilation. */
@Creatable
public class JavaSourceService {

    public String getSource(String target, Supplier<List<IJavaProject>> projects) {
        if (target == null || target.isBlank()) {
            return ToolExecution.error("Error: Fully qualified class name cannot be null or blank.");
        }
        target = target.trim();
        int separator = target.indexOf("::");
        String className = separator < 0 ? target : target.substring(0, separator);
        boolean listMembers = separator >= 0 && separator + 2 == target.length();
        JavaMethodSource selector;
        try {
            if (listMembers) JavaMethodSource.validateClassName(className);
            selector = separator < 0 || listMembers ? null
                    : JavaMethodSource.parse(className, target.substring(separator + 2));
        } catch (IllegalArgumentException e) {
            return ToolExecution.error(e.getMessage());
        }

        var binaries = new LinkedHashSet<BinarySource>();
        var errors = new ArrayList<String>();
        try {
            // Search every project for original sources before decompiling any copy.
            for (IJavaProject project : projects.get()) {
                try {
                    IType type = project.findType(className);
                    if (type == null) continue;
                    if (listMembers) return JavaMethodSource.listMembers(type);
                    IMethod method = selector == null ? null : selector.find(type);
                    if (selector != null && method == null) continue;
                    if (type.isBinary()) binaries.add(new BinarySource(type, method));
                    String source = method == null ? classSource(type) : method.getSource();
                    if (source != null && !source.isBlank()) return source;
                } catch (Exception e) {
                    errors.add(project.getElementName() + ": " + message(e));
                }
            }
            for (BinarySource binary : binaries) {
                try {
                    String source = decompile(binary.type());
                    return binary.method() == null ? source : JavaMethodSource.fromDecompiled(source, binary.method());
                } catch (Exception | LinkageError e) {
                    errors.add("Enhanced Class Decompiler: " + message(e));
                }
            }
        } catch (Exception e) {
            errors.add(message(e));
        }
        String unavailable = listMembers ? "Java class not found: " + className : "Source is not available for " + target;
        if (errors.isEmpty()) {
            return separator < 0 ? unavailable : ToolExecution.error(unavailable);
        }
        return ToolExecution.error(unavailable + "\n\n" + String.join("\n", new LinkedHashSet<>(errors)));
    }

    private static String classSource(IType type) throws Exception {
        return type.isBinary() ? type.getClassFile().getSource() : type.getCompilationUnit().getSource();
    }

    String decompile(IType type) throws Exception {
        return EnhancedClassDecompiler.decompile(type);
    }

    private static String message(Throwable error) {
        while (error.getCause() != null && error.getCause() != error) error = error.getCause();
        return error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
    }

    private record BinarySource(IType type, IMethod method) { }
}

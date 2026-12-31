
package eclipsectlmcp.mcp.servers;

import org.eclipse.e4.core.di.annotations.Creatable;

import eclipsectlmcp.mcp.ToolExecution;
import eclipsectlmcp.mcp.annotations.McpServer;
import eclipsectlmcp.mcp.annotations.Tool;
import eclipsectlmcp.mcp.annotations.ToolParam;
import eclipsectlmcp.mcp.services.SourceEditingService;
import jakarta.inject.Inject;

@Creatable
@McpServer(name = "eclipse-source", description = "Safe edits of Java files by class member. Call readJava first; each write checks that the file has not changed since, organizes the imports and returns the diff and any compilation errors.")
public class EclipseSourceMcpServer
{
    @Inject
    private SourceEditingService codeEditingService;

    @Tool(name="organizeImports", description="Organizes the imports of one Java file (filePath) or of all Java files of a package (packageName) according to the project settings: removes unused imports, adds missing ones and sorts them. Equivalent to pressing Ctrl+Shift+O in Eclipse.", type="object", idempotent=true)
    public String organizeImports(
        @ToolParam(name="projectName", description="The name of the project containing the file or package. Optional if it is unique across projects or if the file path starts with /projectName/", required=false) String projectName,
        @ToolParam(name="filePath", description="The path to the Java file relative to the project root (e.g., 'src/com/example/MyClass.java') or absolute path starting with /projectName/. Give either filePath or packageName", required=false) String filePath,
        @ToolParam(name="packageName", description="The fully qualified package name (e.g., 'com.example.mypackage'), without its subpackages", required=false) String packageName)
    {
        boolean inFile = filePath != null && !filePath.isBlank();
        boolean inPackage = packageName != null && !packageName.isBlank();
        if (inFile == inPackage) {
            return ToolExecution.error("Error: Give either filePath or packageName" + (inFile ? ", not both." : "."));
        }
        return inFile ? codeEditingService.organizeImports(projectName, filePath)
                : codeEditingService.organizeImportsInPackage(projectName, packageName);
    }

    @Tool(name="formatFile", description="Formats a Java file using Eclipse's formatter settings. This applies proper indentation, spacing, line breaks, and code style according to project-specific or workspace formatter preferences. Equivalent to pressing Ctrl+Shift+F in Eclipse.", type="object", idempotent=true)
    public String formatFile(
        @ToolParam(name="projectName", description="The name of the project containing the Java file. Optional if file path is unique across projects or starts with /projectName/", required=false) String projectName,
        @ToolParam(name="filePath", description="The path to the Java file relative to the project root (e.g., 'src/com/example/MyClass.java') or absolute path starting with /projectName/", required=true) String filePath,
        @ToolParam(name="lines", description="Line ranges to format (e.g., '10-20,105,150-190'). If omitted, formats entire file.", required=false) String lines)
    {
        if (lines != null && !lines.isBlank()) {
            return codeEditingService.formatFileRanges(projectName, filePath, lines);
        }
        return codeEditingService.formatFile(projectName, filePath);
    }

    @Tool(name="readJava", description="Reads a Java file through the JDT DOM and records the version that was read. "
        + "Returns the canonical Eclipse path, a version token, the line count, the package, the imports, any syntax errors, "
        + "the structure (types, fields, constructors, methods, enum constants and member types with their modifiers, "
        + "signatures and real line ranges, javadoc and annotations included) and the source with its real 1-based line numbers. "
        + "With className only that type is shown (its structure, the import lines and its own lines). "
        + "mode='outline' omits the source to save tokens on large files. "
        + "MUST be called before writeJava, removeJava or removeLines: a write is refused when the file changed since it was read, "
        + "when the target type was not shown, or (removeLines) when the removed lines were not shown.", type="object", readOnly=true)
    public String readJava(
        @ToolParam(name="projectName", description="The name of the project. Optional if file path is unique or starts with /projectName/", required=false) String projectName,
        @ToolParam(name="filePath", description="Path to the Java file (e.g., 'src/com/example/MyClass.java')", required=true) String filePath,
        @ToolParam(name="className", description="Target type within the file: simple, dotted (e.g., 'Outer.Inner') or fully qualified name. Shows every type of the file if omitted.", required=false) String className,
        @ToolParam(name="mode", description="'full' (default): structure and numbered source lines. 'outline': structure with line ranges only, no source (enough for writeJava/removeJava, not for removeLines).", required=false) String mode)
    {
        return codeEditingService.readJava(projectName, filePath, className, mode);
    }

    @Tool(name="writeJava", description="Writes code members (methods, constructors, fields, member types) into a Java class. "
        + "Parses the provided source via AST: a method or constructor replaces the declaration with the same erased parameter types "
        + "(overloads with other parameter types are added, ambiguous matches are refused), a field replaces the variables with the same names "
        + "(splitting multi-variable declarations), a member type is merged recursively, anything else is appended. "
        + "A declaration of the target class itself updates its header and merges its body. Nothing is written if any member is refused. "
        + "Organizes imports in the same write. Returns the actions, the new version token, a unified diff and any compilation errors. "
        + "REQUIRES readJava to be called first on the current version of the target file (or expectedVersion).", type="object")
    public String writeJava(
        @ToolParam(name="projectName", description="The name of the project. Optional if file path is unique or starts with /projectName/", required=false) String projectName,
        @ToolParam(name="filePath", description="Path to the Java file (e.g., 'src/com/example/MyClass.java')", required=true) String filePath,
        @ToolParam(name="className", description="Target class name within the file. Use dotted notation for inner classes (e.g., 'Outer.Inner'). Defaults to the primary type if omitted.", required=false) String className,
        @ToolParam(name="newSource", description="Complete source code of the member to write. Must be a valid Java class member: method, constructor, field, or inner type declaration.", required=true) String newSource,
        @ToolParam(name="expectedVersion", description="Optional version token printed by readJava or by a previous write. When given, the call is refused unless the file still has exactly this version, and no readJava recorded by this server is needed: use it when several clients share the server.", required=false) String expectedVersion)
    {
        return codeEditingService.writeJava(projectName, filePath, className, newSource, expectedVersion);
    }

    @Tool(name="removeJava", description="Removes members (fields, methods, constructors, member types) from a Java class. "
        + "A plain name selects the field variable or member type with that name, otherwise the method or constructor with that name; "
        + "an overloaded name is refused: give the erased parameter types instead (e.g. 'save(int)', 'save(java.util.List<String>)', 'reset()'). "
        + "Removing some variables of a multi-variable field keeps the others. Nothing is written if any member is unknown or ambiguous. "
        + "Organizes imports in the same write. Returns the removed members, the new version token, a unified diff and any compilation errors. "
        + "REQUIRES readJava to be called first on the current version of the target file (or expectedVersion).", type="object", idempotent=true)
    public String removeJava(
        @ToolParam(name="projectName", description="The name of the project. Optional if file path is unique or starts with /projectName/", required=false) String projectName,
        @ToolParam(name="filePath", description="Path to the Java file (e.g., 'src/com/example/MyClass.java')", required=true) String filePath,
        @ToolParam(name="className", description="Target class name for member removal. Use dotted notation for inner classes. Defaults to the primary type if omitted.", required=false) String className,
        @ToolParam(name="members", description="Comma-separated member names or method signatures to remove (e.g., 'myField,getData,save(int, String)'). Commas inside parentheses separate parameter types.", required=true) String members,
        @ToolParam(name="expectedVersion", description="Optional version token printed by readJava or by a previous write. When given, the call is refused unless the file still has exactly this version, and no readJava recorded by this server is needed: use it when several clients share the server.", required=false) String expectedVersion)
    {
        return codeEditingService.removeJava(projectName, filePath, className, members, expectedVersion);
    }

    @Tool(name="removeLines", description="Removes line ranges from a Java file. "
        + "Duplicate, overlapping and adjacent ranges are merged and all ranges refer to the current file; a range past the end of the file "
        + "or an invalid line number is refused before anything is written. Line endings are preserved. "
        + "Organizes imports in the same write. Returns the removed lines, the new version token, a unified diff and any compilation errors. "
        + "REQUIRES readJava (not in outline mode) to have shown the removed lines of the current version of the file, "
        + "or expectedVersion; after any write, call readJava again since line numbers may have shifted.", type="object")
    public String removeLines(
        @ToolParam(name="projectName", description="The name of the project. Optional if file path is unique or starts with /projectName/", required=false) String projectName,
        @ToolParam(name="filePath", description="Path to the Java file (e.g., 'src/com/example/MyClass.java')", required=true) String filePath,
        @ToolParam(name="lines", description="Line ranges to remove (e.g., '1-5,65,100-105'). Lines are 1-based and ranges inclusive.", required=true) String lines,
        @ToolParam(name="expectedVersion", description="Optional version token printed by readJava or by a previous write. When given, the call is refused unless the file still has exactly this version, and no readJava recorded by this server is needed: use it when several clients share the server.", required=false) String expectedVersion)
    {
        return codeEditingService.removeLines(projectName, filePath, lines, expectedVersion);
    }

    @Tool(name="resetReadGate", description="Forgets the versions recorded by readJava. If a filePath is provided, forgets only that file "
        + "(relative and absolute paths designate the same file). If no filePath is provided, forgets all files. "
        + "Use this to force re-reading a file before write/remove operations.", type="object", destructive=false, idempotent=true)
    public String resetReadGate(
        @ToolParam(name="projectName", description="The name of the project. Optional.", required=false) String projectName,
        @ToolParam(name="filePath", description="Path to a specific file to reset, or omit to reset all files.", required=false) String filePath)
    {
        return codeEditingService.resetReadGate(projectName, filePath);
    }

}

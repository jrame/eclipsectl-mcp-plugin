package eclipsectlmcp.mcp.annotations;

import static java.lang.annotation.ElementType.METHOD;
import static java.lang.annotation.RetentionPolicy.RUNTIME;

import java.lang.annotation.Retention;
import java.lang.annotation.Target;

/**
 * Declares an MCP tool. The hint attributes are advertised as MCP {@code ToolAnnotations}; they are hints
 * for clients (for example to auto-approve read-only tools or to confirm destructive ones), not guarantees.
 * <p>
 * The defaults describe the most cautious kind of tool, so a forgotten hint never makes a tool look safer
 * than it is: it may modify the workspace ({@code readOnly=false}), may overwrite or delete existing state
 * ({@code destructive=true}) and repeating it may have further effects ({@code idempotent=false}).
 * {@code openWorld} defaults to {@code false} because tools operate on the local Eclipse workspace, a closed
 * domain; tools whose effects reach beyond it (running project code, Maven remote repositories) opt in.
 */
@Retention( RUNTIME )
@Target( METHOD )
public @interface Tool
{
    public String name() default "";
    public String description();
    public String type() default "object";

    /** Optional human-readable title; the tool name is advertised when empty. */
    public String title() default "";

    /** The tool does not modify the workspace, the IDE or any running program (MCP readOnlyHint). */
    public boolean readOnly() default false;

    /**
     * The tool may overwrite, delete or otherwise lose existing state rather than only add to it
     * (MCP destructiveHint). Ignored for read-only tools, which are advertised as non-destructive.
     */
    public boolean destructive() default true;

    /**
     * Repeating a call with the same arguments has no further effect (MCP idempotentHint). Ignored for
     * read-only tools, which are advertised as idempotent.
     */
    public boolean idempotent() default false;

    /** The tool may interact with entities outside the local workspace (MCP openWorldHint). */
    public boolean openWorld() default false;
}

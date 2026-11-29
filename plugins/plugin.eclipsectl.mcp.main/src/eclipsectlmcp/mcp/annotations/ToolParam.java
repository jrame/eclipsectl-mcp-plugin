package eclipsectlmcp.mcp.annotations;

import static java.lang.annotation.ElementType.PARAMETER;
import static java.lang.annotation.RetentionPolicy.RUNTIME;

import java.lang.annotation.Retention;
import java.lang.annotation.Target;

@Retention( RUNTIME )
@Target( PARAMETER )
public @interface ToolParam
{
    public String name() default "";
    public String description();
    public boolean required() default true;

    /**
     * JSON schema type: string, integer, boolean, object or array. An {@code Object} parameter that accepts
     * several shapes may declare a union separated by {@code |}, e.g. {@code "string|array"}; it is advertised
     * as {@code "type": ["string", "array"]} and enforced before the tool runs.
     */
    public String type() default "string";

    /**
     * Element schema type advertised as {@code items} when {@link #type()} includes {@code array}. Only
     * {@code string} elements are currently enforced, so {@code ToolContract} reports any other value.
     */
    public String items() default "string";

}

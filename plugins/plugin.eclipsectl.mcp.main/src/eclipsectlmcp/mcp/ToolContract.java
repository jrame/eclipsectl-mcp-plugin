package eclipsectlmcp.mcp;

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import eclipsectlmcp.mcp.annotations.ToolParam;

/**
 * Checks that the input schema advertised by {@link ToolParam} annotations agrees with the Java signature
 * of a tool method, so that {@link ToolArgumentValidator} enforces exactly what clients are told.
 */
public final class ToolContract
{
    private static final Set<String> SCHEMA_TYPES = Set.of( "string", "integer", "boolean", "object", "array" );

    /** Array element types the validator enforces: elements of {@code List<String>} and union arrays are strings. */
    private static final Set<String> ARRAY_ITEM_TYPES = Set.of( "string" );

    private ToolContract() { }

    /**
     * The JSON schema types of a {@link ToolParam#type()} declaration: one type, or the members of a union
     * such as {@code "string|array"} in declaration order. Surrounding blanks are ignored.
     */
    public static List<String> schemaTypes( String declared )
    {
        List<String> types = new ArrayList<>();
        for ( String type : declared.split( "\\|", -1 ) )
            types.add( type.strip() );
        return List.copyOf( types );
    }

    /** Human-readable contract violations of one tool method; empty when the declaration is consistent. */
    public static List<String> violations( Method method )
    {
        List<String> problems = new ArrayList<>();
        Set<String> names = new HashSet<>();
        String tool = ToolExecutor.toFunctionName( method );
        for ( Parameter parameter : method.getParameters() )
        {
            String name = ToolExecutor.toParamName( parameter );
            String where = "tool '" + tool + "', parameter '" + name + "'";
            if ( !names.add( name ) )
                problems.add( where + ": duplicate parameter name" );
            ToolParam annotation = parameter.getAnnotation( ToolParam.class );
            if ( annotation == null )
            {
                problems.add( where + ": missing @ToolParam annotation" );
                continue;
            }
            String declared = annotation.type();
            String expected = expectedSchemaType( parameter.getType() );
            List<String> union = schemaTypes( declared );
            if ( union.size() > 1 )
            {
                if ( !union.stream().allMatch( SCHEMA_TYPES::contains ) || new HashSet<>( union ).size() != union.size() )
                    problems.add( where + ": unsupported schema type '" + declared + "'" );
                else if ( parameter.getType() != Object.class )
                    problems.add( where + ": union schema type '" + declared + "' requires Java type Object, not "
                            + parameter.getType().getSimpleName() );
            }
            else if ( !SCHEMA_TYPES.contains( declared ) )
                problems.add( where + ": unsupported schema type '" + declared + "'" );
            else if ( expected == null )
                problems.add( where + ": unsupported Java type " + parameter.getType().getSimpleName() );
            else if ( !expected.equals( "*" ) && !expected.equals( declared ) )
                problems.add( where + ": schema type '" + declared + "' does not match Java type "
                        + parameter.getType().getSimpleName() + " (expected '" + expected + "')" );
            if ( union.contains( "array" ) && !ARRAY_ITEM_TYPES.contains( annotation.items() ) )
                problems.add( where + ": unsupported array items type '" + annotation.items()
                        + "' (only 'string' elements are enforced)" );
            if ( parameter.getType().isPrimitive() && !annotation.required() )
                problems.add( where + ": primitive " + parameter.getType().getSimpleName()
                        + " must be required (use the wrapper type for an optional parameter)" );
        }
        return problems;
    }

    /** Violations of every tool declared by {@code executor}. */
    public static List<String> violations( ToolExecutor executor )
    {
        List<String> problems = new ArrayList<>();
        for ( Method method : executor.getFunctions() )
            problems.addAll( violations( method ) );
        return problems;
    }

    /** Schema type for a Java parameter type, {@code "*"} for {@code Object}, {@code null} if unsupported. */
    static String expectedSchemaType( Class<?> type )
    {
        if ( type == String.class )
            return "string";
        if ( type == int.class || type == Integer.class )
            return "integer";
        if ( type == boolean.class || type == Boolean.class )
            return "boolean";
        if ( type == Map.class )
            return "object"; // Exactly Map/List: the validator passes JSON objects and arrays as such.
        if ( type == List.class )
            return "array";
        if ( type == Object.class )
            return "*"; // The tool interprets several JSON shapes itself, e.g. a string or an array.
        return null;
    }
}

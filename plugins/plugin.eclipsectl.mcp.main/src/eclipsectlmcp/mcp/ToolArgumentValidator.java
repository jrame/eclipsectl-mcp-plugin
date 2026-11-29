package eclipsectlmcp.mcp;

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import eclipsectlmcp.mcp.annotations.ToolParam;

/**
 * Enforces a tool's advertised input schema before the tool method is invoked by reflection.
 * <ul>
 * <li>Argument names that are not declared parameters are rejected (except the reserved MCP key
 * {@value #META_KEY}).</li>
 * <li>Required parameters that are absent or JSON {@code null} are rejected. Empty strings are passed
 * through: some tools accept them legitimately (e.g. an empty replacement text) and the others report
 * a tool-specific message such as "File path cannot be empty.".</li>
 * <li>{@code String} parameters accept strings and coerce JSON numbers and booleans to their text form;
 * objects and arrays are rejected. {@code int}/{@code Integer} and {@code boolean}/{@code Boolean}
 * parameters keep the strict conversion (native JSON value or its exact string form).</li>
 * <li>{@code Map} parameters require a JSON object, {@code List} parameters a JSON array; scalar
 * elements are coerced to strings for {@code String} element types.</li>
 * <li>{@code Object} parameters declared with a union such as {@code "string|array"} require one of the
 * declared JSON kinds, with the same coercions (array elements follow {@link ToolParam#items()}); other
 * {@code Object} parameters are passed through and interpreted by the tool.</li>
 * </ul>
 * Messages never echo argument values, which may contain secrets (e.g. environment variables).
 */
public final class ToolArgumentValidator
{
    /** Reserved MCP metadata key; never a tool parameter, so tolerated if a client nests it in arguments. */
    public static final String META_KEY = "_meta";

    private ToolArgumentValidator() { }

    /**
     * Validates {@code args} against the parameters of {@code method} and converts them to the values
     * passed to the method, in declaration order.
     *
     * @throws ToolArgumentException when an argument does not match the schema
     */
    public static Object[] map( String toolName, Method method, Map<String, Object> args )
    {
        Map<String, Object> arguments = args == null ? Map.of() : args;
        Parameter[] parameters = method.getParameters();
        rejectUnknown( toolName, parameters, arguments );
        rejectMissing( toolName, parameters, arguments );
        Object[] values = new Object[parameters.length];
        for ( int i = 0; i < parameters.length; i++ )
        {
            Parameter parameter = parameters[i];
            values[i] = convert( toolName, parameter, arguments.get( ToolExecutor.toParamName( parameter ) ) );
        }
        return values;
    }

    private static void rejectUnknown( String toolName, Parameter[] parameters, Map<String, Object> arguments )
    {
        Set<String> accepted = new LinkedHashSet<>();
        for ( Parameter parameter : parameters )
            accepted.add( ToolExecutor.toParamName( parameter ) );
        List<String> unknown = arguments.keySet().stream()
                .filter( key -> !accepted.contains( key ) && !META_KEY.equals( key ) )
                .sorted()
                .toList();
        if ( unknown.isEmpty() )
            return;
        StringBuilder message = new StringBuilder( unknown.size() == 1 ? "unknown argument " : "unknown arguments " )
                .append( quoted( unknown ) )
                .append( " for tool '" ).append( toolName ).append( "'." );
        List<String> suggestions = new ArrayList<>();
        for ( String key : unknown )
        {
            accepted.stream().filter( name -> name.equalsIgnoreCase( key ) ).findFirst()
                    .ifPresent( name -> suggestions.add( "'" + name + "' instead of '" + key + "'" ) );
        }
        if ( !suggestions.isEmpty() )
            message.append( " Did you mean " ).append( String.join( ", ", suggestions ) ).append( "?" );
        message.append( " Accepted arguments: " )
               .append( accepted.isEmpty() ? "none" : String.join( ", ", accepted ) );
        throw new ToolArgumentException( message.toString() );
    }

    private static void rejectMissing( String toolName, Parameter[] parameters, Map<String, Object> arguments )
    {
        List<String> missing = new ArrayList<>();
        for ( Parameter parameter : parameters )
        {
            String name = ToolExecutor.toParamName( parameter );
            if ( isRequired( parameter ) && arguments.get( name ) == null )
                missing.add( name );
        }
        if ( missing.isEmpty() )
            return;
        throw new ToolArgumentException( ( missing.size() == 1 ? "missing required argument " : "missing required arguments " )
                + quoted( missing ) + " for tool '" + toolName + "'" );
    }

    /** Parameters without {@link ToolParam} are not advertised as required, but primitives cannot be null. */
    static boolean isRequired( Parameter parameter )
    {
        ToolParam annotation = parameter.getAnnotation( ToolParam.class );
        return parameter.getType().isPrimitive() || ( annotation != null && annotation.required() );
    }

    private static Object convert( String toolName, Parameter parameter, Object value )
    {
        if ( value == null )
            return null; // Required parameters were checked before.
        Class<?> type = parameter.getType();
        String name = ToolExecutor.toParamName( parameter );
        if ( type == Integer.class || type == int.class )
            return toInteger( toolName, name, value );
        if ( type == Boolean.class || type == boolean.class )
            return toBoolean( toolName, name, value );
        if ( type == String.class )
            return toText( value ).orElseThrow( () -> mismatch( toolName, name, "a string", value ) );
        if ( Map.class.isAssignableFrom( type ) )
            return toMap( toolName, name, parameter.getParameterizedType(), value );
        if ( List.class.isAssignableFrom( type ) )
            return toList( toolName, name, parameter.getParameterizedType(), value );
        ToolParam annotation = parameter.getAnnotation( ToolParam.class );
        if ( type == Object.class && annotation != null && ToolContract.schemaTypes( annotation.type() ).size() > 1 )
            return toUnion( toolName, name, ToolContract.schemaTypes( annotation.type() ), annotation.items(), value );
        if ( type.isInstance( value ) )
            return value; // Object parameters accept several JSON shapes and are interpreted by the tool.
        throw mismatch( toolName, name, "a value of type " + type.getSimpleName(), value );
    }

    private static Integer toInteger( String toolName, String name, Object value )
    {
        if ( value instanceof Integer integer )
            return integer;
        if ( value instanceof Number || value instanceof String )
        {
            try
            {
                return new BigDecimal( value.toString() ).intValueExact();
            }
            catch ( NumberFormatException | ArithmeticException e )
            {
                // Reported below without the argument value.
            }
        }
        if ( value instanceof Number number && isWholeNumber( number ) )
            throw described( toolName, name, "a 32-bit integer", "an integer outside the 32-bit range" );
        throw mismatch( toolName, name, "a 32-bit integer", value );
    }

    private static Boolean toBoolean( String toolName, String name, Object value )
    {
        if ( value instanceof Boolean bool )
            return bool;
        if ( value instanceof String text && ( text.equalsIgnoreCase( "true" ) || text.equalsIgnoreCase( "false" ) ) )
            return Boolean.valueOf( text );
        throw mismatch( toolName, name, "a boolean", value );
    }

    /** Strings as-is; JSON numbers and booleans in their textual form; objects and arrays are not text. */
    private static Optional<String> toText( Object value )
    {
        if ( value instanceof String text )
            return Optional.of( text );
        if ( value instanceof BigDecimal decimal )
            return Optional.of( decimal.toPlainString() );
        if ( value instanceof Number || value instanceof Boolean || value instanceof Character )
            return Optional.of( value.toString() );
        return Optional.empty();
    }

    private static Map<?, ?> toMap( String toolName, String name, Type declared, Object value )
    {
        if ( !( value instanceof Map<?, ?> map ) )
            throw mismatch( toolName, name, "an object", value );
        if ( typeArgument( declared, 1 ) != String.class )
            return map;
        Map<Object, Object> converted = new LinkedHashMap<>();
        for ( Map.Entry<?, ?> entry : map.entrySet() )
        {
            Object element = entry.getValue();
            converted.put( entry.getKey(), element == null ? null : toText( element )
                    .orElseThrow( () -> mismatch( toolName, name, "an object with string values", element ) ) );
        }
        return converted;
    }

    private static List<?> toList( String toolName, String name, Type declared, Object value )
    {
        if ( !( value instanceof List<?> list ) )
            throw mismatch( toolName, name, "an array", value );
        if ( typeArgument( declared, 0 ) != String.class )
            return list;
        List<Object> converted = new ArrayList<>( list.size() );
        for ( Object element : list )
        {
            converted.add( element == null ? null : toText( element )
                    .orElseThrow( () -> mismatch( toolName, name, "an array of strings", element ) ) );
        }
        return converted;
    }

    /**
     * Converts the value of an {@code Object} parameter declared with a union such as {@code "string|array"}.
     * The value must have one of the declared JSON kinds. As for {@code String} parameters, a number or boolean
     * is accepted in its text form when the union includes {@code string}; array elements follow {@code items}.
     */
    private static Object toUnion( String toolName, String name, List<String> types, String items, Object value )
    {
        String expected = types.stream().map( type -> describe( type, items ) ).collect( Collectors.joining( " or " ) );
        if ( value instanceof List<?> list && types.contains( "array" ) )
        {
            if ( !"string".equals( items ) )
                return list;
            List<Object> converted = new ArrayList<>( list.size() );
            for ( Object element : list )
            {
                converted.add( element == null ? null : toText( element )
                        .orElseThrow( () -> mismatch( toolName, name, expected, element ) ) );
            }
            return converted;
        }
        if ( value instanceof Map<?, ?> && types.contains( "object" ) )
            return value;
        if ( value instanceof Boolean && types.contains( "boolean" ) )
            return value;
        if ( value instanceof Number number && isWholeNumber( number ) && types.contains( "integer" ) )
            return toInteger( toolName, name, value );
        if ( types.contains( "string" ) )
        {
            Optional<String> text = toText( value );
            if ( text.isPresent() )
                return text.get();
        }
        throw mismatch( toolName, name, expected, value );
    }

    private static String describe( String type, String items )
    {
        return switch ( type )
        {
            case "string" -> "a string";
            case "integer" -> "a 32-bit integer";
            case "boolean" -> "a boolean";
            case "object" -> "an object";
            case "array" -> "an array of " + items + "s";
            default -> "a value of type " + type;
        };
    }

    private static Type typeArgument( Type declared, int index )
    {
        if ( declared instanceof ParameterizedType parameterized && parameterized.getActualTypeArguments().length > index )
            return parameterized.getActualTypeArguments()[index];
        return Object.class;
    }

    private static ToolArgumentException mismatch( String toolName, String name, String expected, Object value )
    {
        return described( toolName, name, expected, jsonKind( value ) );
    }

    private static ToolArgumentException described( String toolName, String name, String expected, String actual )
    {
        return new ToolArgumentException( "argument '" + name + "' for tool '" + toolName + "' must be "
                + expected + ", got " + actual );
    }

    /** Describes the JSON kind of a value without revealing it. */
    static String jsonKind( Object value )
    {
        if ( value instanceof String )
            return "a string";
        if ( value instanceof Boolean )
            return "a boolean";
        if ( value instanceof Number number )
            return isWholeNumber( number ) ? "an integer" : "a decimal number";
        if ( value instanceof Map )
            return "an object";
        if ( value instanceof List || value != null && value.getClass().isArray() )
            return "an array";
        return value == null ? "null" : "a value of type " + value.getClass().getSimpleName();
    }

    private static boolean isWholeNumber( Number number )
    {
        try
        {
            new BigDecimal( number.toString() ).toBigIntegerExact();
            return true;
        }
        catch ( NumberFormatException | ArithmeticException e )
        {
            return false;
        }
    }

    static String quoted( List<String> names )
    {
        return names.stream().map( name -> "'" + name + "'" ).collect( Collectors.joining( ", " ) );
    }
}

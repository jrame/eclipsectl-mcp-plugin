package eclipsectlmcp.mcp;

/**
 * A tool call whose arguments do not match the advertised input schema (unknown name, missing required
 * value or wrong JSON type). The message is human-readable and is returned to the client as
 * {@code "Error: " + message} without an exception class prefix.
 */
public class ToolArgumentException extends IllegalArgumentException
{
    private static final long serialVersionUID = 1L;

    public ToolArgumentException( String message )
    {
        super( message );
    }
}

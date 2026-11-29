package eclipsectlmcp.mcp;

import java.time.Duration;

/** Raised when a tool invocation exceeds its time limit; the worker has already been cancelled. */
public class ToolTimeoutException extends Exception
{
    private static final long serialVersionUID = 1L;

    public ToolTimeoutException(String toolName, Duration timeout)
    {
        super("tool '" + toolName + "' timed out after " + format(timeout));
    }

    private static String format(Duration timeout)
    {
        long millis = timeout.toMillis();
        return millis % 1000 == 0 ? (millis / 1000) + " s" : millis + " ms";
    }
}

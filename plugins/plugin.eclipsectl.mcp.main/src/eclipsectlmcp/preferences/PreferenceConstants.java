package eclipsectlmcp.preferences;

/**
 * Constant definitions for MCP plug-in preferences
 */
public class PreferenceConstants
{
    // MCP Server preferences
    public static final String ECLIPSECTL_DEFINED_MCP_SERVERS = "EclipseCtlDefinedMCPServers";
    public static final String ECLIPSECTL_SELECTED_MCP_SERVER = "EclipseCtlSelectedMCPServer";

    // Tmux preferences
    public static final String ECLIPSECTL_TMUX_SESSION_NAME = "EclipseCtlTmuxSessionName";
    public static final String ECLIPSECTL_TMUX_COMMAND_TEMPLATE = "EclipseCtlTmuxCommandTemplate";
    public static final String ECLIPSECTL_COPY_SELECTION_TO_CLIPBOARD = "EclipseCtlCopySelectionToClipboard";
    public static final String ECLIPSECTL_SEND_SELECTION_TO_TMUX = "EclipseCtlSendSelectionToTmux";

    // MCP HTTP Server preferences
    public static final String ECLIPSECTL_MCP_HTTP_HOSTNAME = "EclipseCtlMcpHttpHostname";
    public static final String ECLIPSECTL_MCP_HTTP_PORT = "EclipseCtlMcpHttpPort";
    public static final String ECLIPSECTL_MCP_HTTP_AUTH_TOKEN = "EclipseCtlMcpHttpToken";
    public static final String ECLIPSECTL_MCP_HTTP_ENABLED = "EclipseCtlMcpHttpEnabled";

    // MCP tool execution: global time limit in seconds for one tool call (0 = no limit)
    public static final String ECLIPSECTL_MCP_TOOL_TIMEOUT_SECONDS = "EclipseCtlMcpToolTimeoutSeconds";
}

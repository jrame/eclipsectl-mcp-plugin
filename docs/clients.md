# Client configuration

[Back to the README](../README.md)

Enable the server and copy its token first: *Window > Preferences > EclipseCtl MCP*.

## Endpoints

Each server has its own endpoint, `http://localhost:8124/mcp/<server>`, using streamable HTTP. The hostname and port can be changed in the preferences, where the enabled endpoints are listed. See the [server list](mcp-tools.md).

Every request to `/mcp/*` requires `Authorization: Bearer <token>`, including session creation, streaming and session deletion. A missing or wrong token gets HTTP 401. An empty token disables the endpoints (HTTP 503).

## Clients that support HTTP servers

Give the client the endpoint URL and the `Authorization` header. The [README](../README.md#3-connect-your-client) has the Claude Code and Codex configurations.

## Claude Desktop, and clients that only launch commands

Use the `mcp-remote` bridge, which requires Node.js. Edit the Claude Desktop configuration file:

- Windows: `%APPDATA%\Claude\claude_desktop_config.json`
- macOS: `~/Library/Application Support/Claude/claude_desktop_config.json`

```json
{
  "mcpServers": {
    "eclipse-ide": {
      "command": "npx",
      "args": [
        "-y", "mcp-remote",
        "http://localhost:8124/mcp/eclipse-ide",
        "--allow-http",
        "--header", "Authorization: Bearer YOUR_TOKEN"
      ]
    }
  }
}
```

Add one entry per server, then restart Claude Desktop. If Node.js is only installed in WSL, use `"command": "wsl"` and add `"npx"` as the first argument.

## Troubleshooting

| Symptom | Cause |
| --- | --- |
| Connection refused | The server is not enabled, Eclipse is closed, or the port differs from the preferences. |
| HTTP 401 | The token is missing or differs from the one in the preferences. |
| HTTP 403 | The request comes from a web page that is not served by this computer. |
| HTTP 503 | The token is empty in the preferences: generate one and apply. |
| The server does not start | Another program uses the port. AssistAI and a second Eclipse instance also use 8124 by default: choose another port. |

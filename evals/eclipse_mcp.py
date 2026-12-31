#!/usr/bin/env python3
"""Calls the EclipseCtl MCP tools from a command line, for agents that have no MCP client. See evals/README.md.

  eclipse_mcp.py WORK SERVER                    lists the tools of a server with their parameters
  eclipse_mcp.py WORK SERVER TOOL '{"a": "b"}'  calls a tool and prints its text; exit code 1 when the tool reports an error

WORK is the directory made by "run.py prepare"; its config.json names the server address and the token file.
"""
import json
import sys
import urllib.request
from pathlib import Path


class ToolError(RuntimeError):
    pass


class Mcp:
    """One MCP session over streamable HTTP."""

    def __init__(self, work: Path, server: str):
        config = json.loads((work / "config.json").read_text(encoding="utf-8"))
        self.url, self.session, self.id = f"{config['url']}/mcp/{server}", None, 0
        self.token = Path(config["tokenFile"]).read_text(encoding="utf-8").strip()
        self.request("initialize", {"protocolVersion": "2025-06-18", "capabilities": {}, "clientInfo": {"name": "evals", "version": "1"}})
        self.request("notifications/initialized", None, notify=True)

    def request(self, method: str, params, notify: bool = False):
        self.id += 1
        body = {"jsonrpc": "2.0", "method": method, **({"params": params} if params else {}), **({} if notify else {"id": self.id})}
        headers = {"Authorization": f"Bearer {self.token}", "Content-Type": "application/json", "Accept": "application/json, text/event-stream"}
        if self.session:
            headers["Mcp-Session-Id"] = self.session
        with urllib.request.urlopen(urllib.request.Request(self.url, json.dumps(body).encode(), headers), timeout=180) as response:
            self.session = response.headers.get("Mcp-Session-Id") or self.session
            text = response.read().decode()
        if notify:
            return None
        data = [line[5:] for line in text.splitlines() if line.startswith("data:")]
        answer = json.loads(data[-1] if data else text)
        if "error" in answer:
            raise ToolError(answer["error"]["message"])
        return answer["result"]

    def call(self, tool: str, **arguments) -> str:
        result = self.request("tools/call", {"name": tool, "arguments": arguments})
        text = result["content"][0]["text"]
        if result.get("isError"):
            raise ToolError(text)
        return text

    def describe(self) -> str:
        lines = []
        for tool in self.request("tools/list", None)["tools"]:
            schema = tool["inputSchema"]
            lines.append(f"{tool['name']}: {tool['description']}")
            for name, parameter in schema.get("properties", {}).items():
                need = "required" if name in schema.get("required", []) else "optional"
                lines.append(f"    {name} ({parameter.get('type')}, {need}): {parameter.get('description', '')}")
        return "\n".join(lines)


def main() -> None:
    if len(sys.argv) not in (3, 4, 5):
        raise SystemExit(__doc__)
    sys.stdout.reconfigure(encoding="utf-8")
    try:
        client = Mcp(Path(sys.argv[1]), sys.argv[2])
        print(client.describe() if len(sys.argv) == 3 else client.call(sys.argv[3], **json.loads(sys.argv[4] if len(sys.argv) == 5 else "{}")))
    except ToolError as error:
        print(error)
        raise SystemExit(1)


if __name__ == "__main__":
    main()

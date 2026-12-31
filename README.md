# EclipseCtl MCP

**Let AI agents use your running Eclipse IDE: real JDT refactorings, builds, tests, debugger and Quick Fixes, over the Model Context Protocol.**

[![Build](https://github.com/jrame/eclipsectl-mcp-plugin/actions/workflows/build.yml/badge.svg)](https://github.com/jrame/eclipsectl-mcp-plugin/actions/workflows/build.yml)
[![Release](https://img.shields.io/github/v/release/jrame/eclipsectl-mcp-plugin)](https://github.com/jrame/eclipsectl-mcp-plugin/releases/latest)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)

EclipseCtl MCP is an Eclipse plugin that serves your workspace to Claude Code, Codex, Claude Desktop or any other MCP client. The agent works on the same projects, classpaths and launch configurations as you do, instead of guessing from text files.

![A method rename previewed, applied and compiled by Eclipse from the command line](docs/images/demo.gif)

## Why this one

- **Edits you can trust.** Every write goes through one guarded path: files with unsaved editor changes or unseen external changes are refused, charset and line endings are kept, and Eclipse local history can undo it. See [text edit safety](docs/tool-behavior.md#text-edit-safety).
- **Refactorings you can preview.** Get the exact cross-project diff first, then apply that same change with its preview ID. A file changed in between cancels the whole operation.
- **A complete debugger.** Breakpoints, stepping, threads, stack traces, variables and expression evaluation.
- **Real test results.** JUnit 4/5 and TestNG counters come from Eclipse's own test sessions, not from parsed console text.
- **Private by default.** Off until you enable it, bound to `localhost`, and no request is accepted without the bearer token.

## Quick start

### 1. Install the plugin

Requires Eclipse 2025-09 or newer running on Java 21 or newer.

1. In Eclipse, open *Help > Install New Software... > Add*.
2. Enter the location `https://jrame.github.io/eclipsectl-mcp-plugin/`, select **EclipseCtl MCP** and finish the wizard.
3. Restart Eclipse.

### 2. Start the server

Open *Window > Preferences > EclipseCtl MCP*, check **Enable HTTP MCP Server**, copy the token and click **Apply**. The status line then reads "HTTP Server is running".

### 3. Connect your client

**Claude Code**, one command per [server](#mcp-servers) you want:

```bash
claude mcp add --transport http eclipse-ide http://localhost:8124/mcp/eclipse-ide --header "Authorization: Bearer YOUR_TOKEN"
```

To share the configuration with a team without sharing the token, commit this `.mcp.json` at the project root and set `ECLIPSE_TOKEN` in your environment:

```json
{
  "mcpServers": {
    "eclipse-ide": {
      "type": "http",
      "url": "http://localhost:8124/mcp/eclipse-ide",
      "headers": { "Authorization": "Bearer ${ECLIPSE_TOKEN}" }
    }
  }
}
```

**Codex**, in `~/.codex/config.toml`:

```toml
[mcp_servers.eclipse-ide]
url = "http://localhost:8124/mcp/eclipse-ide"
bearer_token_env_var = "ECLIPSE_TOKEN"
```

**Claude Desktop** and other clients: see [client configuration](docs/clients.md).

**Command line**: [eclipsectl](https://github.com/jrame/eclipsectl-cli) is the companion CLI. It calls the same tools from a terminal or a script, without an MCP client:

```bash
eclipsectl test class com.example.MainTest
```

### 4. Try it

> Rename `OrderService.compute` to `computeTotal`. Show me the preview first, then apply it, build the projects and run the tests that use it.

## MCP servers

<!-- BEGIN GENERATED MCP COUNT -->
EclipseCtl MCP exposes **90 MCP tools** across 7 servers.
<!-- END GENERATED MCP COUNT -->

<!-- BEGIN GENERATED MCP SERVERS -->
| Server | Tools | Purpose |
| --- | ---: | --- |
| [eclipse](docs/mcp-tools/eclipse.md) | 11 | Java navigation (types, references, implementations, hierarchies), compilation errors and other Eclipse problems, Quick Fixes, file refresh and editor navigation. |
| [eclipse-codegen](docs/mcp-tools/eclipse-codegen.md) | 3 | Generates Java members with Eclipse: getters and setters, toString/equals/hashCode, and overrides of inherited methods. |
| [eclipse-coverage](docs/mcp-tools/eclipse-coverage.md) | 3 | Test coverage with EclEmma, which must be installed in Eclipse: run tests with coverage, then read the results by project or class. |
| [eclipse-debug](docs/mcp-tools/eclipse-debug.md) | 22 | Launch configurations (run or debug) and their output, and the Eclipse debugger: breakpoints, stepping, threads, stack traces, variables and expression evaluation. |
| [eclipse-ide](docs/mcp-tools/eclipse-ide.md) | 28 | Main Eclipse server: explore the workspace and Java sources (including libraries), search text and files, build, and run tests and Maven. |
| [eclipse-refactor](docs/mcp-tools/eclipse-refactor.md) | 16 | Eclipse refactorings that update every reference: rename, move, extract, inline and change signature. Where the preview parameter exists, preview=true returns the exact changes, which refactorApplyPreview then applies. |
| [eclipse-source](docs/mcp-tools/eclipse-source.md) | 7 | Safe edits of Java files by class member. Call readJava first; each write checks that the file has not changed since, organizes the imports and returns the diff and any compilation errors. |
<!-- END GENERATED MCP SERVERS -->

Every enabled server adds its tool descriptions to your agent's context. Connect only those you need: `eclipse-ide` and `eclipse-source` cover most coding tasks. Servers can also be turned off in *Preferences > EclipseCtl MCP > MCP Servers*.

Optional Eclipse plugins extend some tools: EclEmma for coverage, TestNG for Eclipse for TestNG launches, and Enhanced Class Decompiler for classes without source.

## Documentation

- [Tool catalogue](docs/mcp-tools.md): every tool with its parameters
- [Tool behaviour reference](docs/tool-behavior.md): previews, edit safety, launches, test results, coverage exports
- [Client configuration](docs/clients.md)
- [Development](docs/development.md): build, tests and releases
- [Evaluations](evals/README.md): an agent with and without the plugin
- [Changelog](CHANGELOG.md)

## Security

- **An authenticated client has the full power of the tools.** It can change and delete files, and run builds, tests and launch configurations, which execute your projects' code. Keep your work under version control.
- **Authentication is always required.** Requests without the right token get HTTP 401, and web pages from other sites get HTTP 403. An empty token disables the endpoints (HTTP 503); it never opens them.
- **Keep the server on `localhost`.** The traffic is plain HTTP. If you must expose it, put an HTTPS reverse proxy in front of it.

## Compatibility

Built and tested against Eclipse 2025-09 on Linux x86_64 (CI) and Windows x86_64, and against Eclipse 2026-12 with Java 25 on Windows x86_64. macOS and other platforms are unverified.

## Contributing

Issues and pull requests are welcome. See [Development](docs/development.md).

## License and credits

[MIT](LICENSE). This project started as a fork of [AssistAI](https://github.com/gradusnikov/eclipse-chatgpt-plugin) by Wojciech Gradkowski, which offers an AI chat view inside Eclipse as well as MCP servers. EclipseCtl MCP keeps only the MCP server part and focuses on external agents.

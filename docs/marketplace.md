# Eclipse Marketplace listing

Text and settings for the listing at <https://marketplace.eclipse.org/>. Creating it needs an Eclipse Foundation account
(*Add content*), and an Eclipse Foundation reviewer approves it.

| Field | Value |
| --- | --- |
| Name | EclipseCtl MCP |
| Categories | Tools, IDE, General Purpose Tools |
| License | MIT |
| Support URL | <https://github.com/jrame/eclipsectl-mcp-plugin/issues> |
| Source URL | <https://github.com/jrame/eclipsectl-mcp-plugin> |
| Update site | <https://jrame.github.io/eclipsectl-mcp-plugin/> |
| Feature ID | `eclipsectlmcp` |
| Minimum Java version | 21 |
| Eclipse versions | Those of the CI matrix, see [compatibility](../README.md#compatibility) |
| Tags | mcp, ai, agent, claude, codex, refactoring, debugger, junit |

**Short description**

> Lets AI agents such as Claude Code and Codex use your running Eclipse: JDT refactorings, builds, tests, debugger and Quick Fixes, over the Model Context Protocol.

**Full description**

> EclipseCtl MCP serves your Eclipse workspace to any MCP client. The agent works on the same projects, classpaths and launch configurations as you do, instead of guessing from text files.
>
> - Navigate types, references and call hierarchies with the JDT index, including in libraries.
> - Rename, move, extract and inline with Eclipse refactorings, with an exact preview before anything changes.
> - Edit Java by class member. Files with unsaved or external changes are never overwritten, and Eclipse local history can undo each write.
> - Build, apply Quick Fixes, run JUnit and TestNG tests, and read their real results.
> - Debug: breakpoints, stepping, variables and expression evaluation.
>
> The server is off until you enable it, listens on localhost only by default, and requires a token.

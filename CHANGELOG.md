# Changelog

Notable changes to EclipseCtl MCP. Versions follow [Semantic Versioning](https://semver.org/).

## 2.0.0 - 2026-12-31

This version merges and renames tools, so it needs a matching version of the eclipsectl CLI: commands of CLI 0.2.x that use a removed tool fail.

### Breaking changes

The 103 tools become 90. Parameters that are not mentioned keep their names.

| Before | Now |
| --- | --- |
| `open_type` | `findType` |
| `call_hierarchy`, `getMethodCallHierarchy` (`eclipse-ide`) | `getCallHierarchy` (`eclipse`), with `maxDepth` (default 1) |
| `problems`, `getMarkers`, `getCompilationErrors` (`eclipse-ide`) | `getProblems` (`eclipse`), with `projectName`, `filePath`, `severity` (default `error`), `maxResults` (default 50) and `skipUnknownLocation` |
| `run` (`eclipse`), `runDebug` | `runLaunchConfiguration` (`eclipse-debug`), with `configName` and `mode` (`run` or `debug`) |
| `run` without a configuration, `listRunConfigurations` | `listLaunchConfigurations` |
| `listProcesses` | `listLaunches` with `activeOnly=true` |
| `enableBreakpoint`, `disableBreakpoint` | `setBreakpointEnabled`, with `enabled` |
| `stepInto`, `stepOver`, `stepReturn` | `step`, with `kind` (`into`, `over` or `return`) |
| `fileSearch`, `fileSearchRegExp` | `searchText`, with `text` and `regex` |
| `runAllTests`, `runPackageTests`, `runClassTests`, `runTestMethod` | `runTests`, with `packageName`, `className` and `methodName` |
| `organizeImportsInPackage` | `organizeImports`, with `packageName` |
| `refactorRenameJavaType`, `refactorMoveJavaType` | `refactorRenameType`, `refactorMoveType` |

### Added

- Clients that ask for progress are told every five seconds that a long tool call is still running.
- Each server now describes itself and gives the agent its usage rules when it connects.
- A comparison of an agent with and without the plugin, in `evals/`.

### Changed

- MCP Java SDK 2.2.1, Tomcat 10.1.63 and Jackson 2.21.9. The SDK no longer accepts the 2024-11-05 protocol version over streamable HTTP.
- The servers no longer announce prompts and resources, which they never provided.
- A tool that times out is now cancelled, along with the Eclipse operation it started, and tool threads are bounded.
- Java refactorings are computed outside the UI thread, so Eclipse stays responsive.
- Workspace searches are bounded and can be cancelled.
- EGit is no longer required.
- New README, with the reference material moved to `docs/`. The preference page is now named "EclipseCtl MCP".

### Security

- Requests sent by a web page that is not on this computer are refused (HTTP 403), even with a valid token.

### Fixed

- Problems reported by the Java compiler are no longer counted twice.
- Debug launches refuse an ambiguous configuration name, as run launches do.
- `findReferences` returns only the uses of the method or field given by a qualified name, without its overloads and homonyms, and accepts parameter types: `com.example.User.setName(String)`. Qualified parameter types select one overload (`java.sql.Date` is not `java.util.Date`), and a method given with its parameter types may be inherited, including from a generic supertype.
- Tools no longer fail with "this web application instance has been stopped already" just after the HTTP server is restarted.
- `getProblems` no longer reads a file of another project than `projectName`.
- Reference searches name the class and member of matches in libraries, instead of "Line ?", and mark uncertain matches.
- Tool contracts match their implementations, and business errors set `isError=true`.

## 1.0.4 - 2026-12-13

### Added

- `readJava` shows real line numbers and the structure of the file, and ties each read to a file version.
- Exact previews for `searchAndReplace`, checked before anything is written.
- Test framework detection, and TestNG runs with their dependencies.
- Test classes and packages can be found without a project name.

### Changed

- All file writes share one guarded path that refuses unsaved or externally changed files.
- JUnit tests start through Eclipse's public launch shortcut, and results come from typed reports.
- Run logs are named by UTC timestamp first.

### Fixed

- `removeJava` and `removeLines` refuse ambiguous or invalid requests instead of guessing.
- `writeJava` matches members on their erased signatures.
- `runMavenBuild` waits for the real outcome, with timeouts in seconds and cancellation.
- Temporary test launch configurations are cleaned up.

## 1.0.3 - 2026-11-29

- Tool timeouts and argument validation.
- Embedded dependency lists generated from one source.

## 1.0.2 - 2026-11-01

- Typed MCP contracts, Java project creation and coverage exports.

## 1.0.1 - 2026-10-25

- Refactoring previews, workspace builds and mandatory HTTP authentication.
- Automated build, tests and update site.

## 1.0.0 - 2026-08-16

- First release.

# EclipseCtl MCP - Model Context Protocol Server for Eclipse IDE

EclipseCtl MCP is an Eclipse IDE plugin that exposes Eclipse functionality as a Model Context Protocol (MCP) server. This allows AI assistants like Claude Desktop, Claude Code, or Cursor to interact directly with Eclipse projects through standardized MCP tools.

## Origin

This project is a fork of [AssistAI](https://github.com/gradusnikov/eclipse-chatgpt-plugin) by Wojciech Gradkowski. The original project provided both an AI chat interface within Eclipse and MCP server capabilities. This fork has removed the AI chat interface and focuses exclusively on providing a standalone MCP server that exposes Eclipse IDE functionality to external AI clients.

## Features

<!-- BEGIN GENERATED MCP COUNT -->
EclipseCtl MCP exposes **103 MCP tools** across 7 main servers, allowing AI assistants to:
<!-- END GENERATED MCP COUNT -->

- **Workspace State**: `getWorkspaceState` reports `Workspace status: idle|busy` and `Build status: idle|busy` for bounded client polling. Build state covers Eclipse auto/manual builds (including delayed builds); unrelated sleeping maintenance jobs do not prevent idle. This is a snapshot and does not start a build or track external Maven processes.
- **Eclipse Builds**: `buildProjects` runs an incremental or full Eclipse build, waits for completion (default: 120 seconds), and reports error/warning totals and problem locations per project. It includes dependencies and, by default, transitive dependent projects. Timeouts request cancellation and return an incomplete-result error.
- **Manage Projects**: List projects, import new projects, read project properties and structure
- **Code Analysis**: Search types, find references, get type hierarchies, analyze call hierarchies
- **Code Generation**: Generate getters/setters, toString/equals/hashCode, implement interfaces
- **Refactoring**: Rename types/packages/methods/fields/local variables, change signatures, move classes, extract methods/variables/constants, inline methods/variables
- **Testing**: Run JUnit tests (all, package, class, or specific methods), find test classes
- **Debugging**: Create and inspect Java, JUnit 4/5, and TestNG launch configurations, manage launch environments and breakpoints, control debug sessions, inspect variables, evaluate expressions
- **Code Coverage**: Launch tests with coverage analysis, get coverage reports (requires EclEmma)
- **Maven**: Run Maven builds, get effective POM, list dependencies
- **Source Operations**: Organize imports, format code
- **Java Sources**: `getSource` finds a fully qualified class on workspace Java project classpaths. It can list declared members or read the source of a class or one method, including from attached sources. For binary classes without source, it uses the optional Enhanced Class Decompiler (ECD) plugin and the engine selected in **Preferences > Java > Decompiler**.
- **Search**: Full-text search, regex search, file pattern matching
- **Quick Fixes**: Get and apply Eclipse Quick Fixes for compilation errors
- **Editor Access**: Get current file, selection, console output
- **Editor Selection Sharing**: Use the "Share Editor Selection" command (F9) to optionally copy formatted selections to the clipboard, send them to tmux, or both

Tool calls preserve human-readable text and set MCP `isError=true` for reported execution or validation failures, including test timeouts and partial failures in batch operations. File and console content beginning with `Error:` remains successful content.

## MCP Servers

<!-- BEGIN GENERATED MCP SERVERS -->
| Server | Tools |
| --- | ---: |
| [eclipse](docs/mcp-tools/eclipse.md) | 13 |
| [eclipse-codegen](docs/mcp-tools/eclipse-codegen.md) | 3 |
| [eclipse-coverage](docs/mcp-tools/eclipse-coverage.md) | 3 |
| [eclipse-debug](docs/mcp-tools/eclipse-debug.md) | 26 |
| [eclipse-ide](docs/mcp-tools/eclipse-ide.md) | 34 |
| [eclipse-refactor](docs/mcp-tools/eclipse-refactor.md) | 16 |
| [eclipse-source](docs/mcp-tools/eclipse-source.md) | 8 |
<!-- END GENERATED MCP SERVERS -->

[Full tool catalogue](docs/mcp-tools.md) includes descriptions, schema types, Java types, and required parameters.

Regenerate or verify documentation using JDK 21 from the repository root:

```bash
java scripts/GenerateToolCatalog.java
java scripts/GenerateToolCatalog.java --check
java scripts/TestToolCatalog.java
```

The catalogue reads the builtin registry and annotations directly from Java syntax trees, including annotation defaults. CI checks for documentation drift before downloading dependencies.

The generator rejects schema types that disagree with Java parameters and exports [the machine-readable contract](docs/mcp-tool-contract.json). Copy that generated file into the CLI repository as `tests/plugin-tool-contract.json` after API changes. `ToolParameterContractTest` checks all builtin signatures by reflection, and `TypedToolHttpTest` verifies scalar arguments through the real HTTP transport and reflective executor. These checks cover native JSON values, legacy string clients, omitted nullable arguments and invalid scalar values.

### Java source by symbol

Use `eclipsectl code source` to read Java source by class or method:

```sh
eclipsectl code source com.example.Foo
eclipsectl code source com.example.Foo::
eclipsectl code source com.example.Foo::bar
eclipsectl code source com.example.Foo::bar/0
eclipsectl code source com.example.Foo::bar/java.lang.String,int
```

The trailing `::` lists declared members and their signatures. Use `::bar` when the method name is unique, `/0` for the zero-parameter overload, or a comma-separated list of parameter types without generic arguments for any other overload. In MCP, pass the same value to `eclipse-ide/getSource` as `fullyQualifiedClassName`.

### Launches and test sessions

Java/JUnit/TestNG launch configuration creation, inspection, and environment updates are available in `eclipse-debug`. `createJavaLaunchConfiguration` accepts `type=java|junit4|junit5|testng|auto`; the default remains `java`, and TestNG requires the TestNG Eclipse plugin.

`run` resolves an exact configuration name first, then a case-insensitive name, then a partial name. If a fallback matches multiple configurations, it returns an error listing the matching names and launches nothing. Retry with an exact name.

Run and debug responses include `Tests (JUnit|TestNG): run: N, failed: N, skipped: N` for test launch configurations. JUnit counters come from the matching Eclipse test session (failures include errors; skips include ignored tests and failed assumptions). TestNG counters come directly from the matching native Eclipse SuiteRunInfo in the TestNG view/history; console output can be disabled. The optional adapter reads TestNG's internal model reflectively; incompatible versions report unavailable counts. Use `waitForCompletion=true` (CLI: `--wait`) to wait for termination. Running launches report partial counts or `results pending`; missing session/model results report `counts unavailable` instead of zero.

Run, debug, coverage, and JUnit test tools return a `Launch ID` for each execution. `listProcesses` also shows it for active processes. Use `listLaunches` to find a recent execution, `getLaunchStatus(launchId=...)` to inspect its state and exit codes, and `getLaunchConsoleOutput(launchId=...)` to read its process consoles. The console tool falls back to the per-launch log when Eclipse has removed the console and a log exists. The plugin tracks the last 50 launches observed in the current IDE session, along with any older launches still visible in Eclipse.

Use `listTestSessions` to browse Eclipse's JUnit history and `getTestSession(sessionId=...)` to read counts, failing test names, and stack traces for one session. JUnit sessions started by Eclipse use their launch ID. Imported JUnit sessions have a session ID of their own. Eclipse's JUnit history preference controls how many completed sessions remain available.

## Installation

### From Update Site

1. In Eclipse IDE, open *Help > Install new software*
2. Click *Add* button
3. Enter:
   - Name: `EclipseCtl MCP`
   - Location: `https://jrame.github.io/eclipsectl-mcp-plugin/`
4. Click *Add*
5. Select "EclipseCtl MCP" from the plugin list
6. Click *Next* and follow the installation wizard
7. Accept certificate warnings if prompted
8. Restart Eclipse when prompted

### From Source

#### Building in Eclipse

The existing Eclipse PDE workflow remains available. Import the projects into an
Eclipse installation with PDE and JDK 21, open `site/site.xml`, then click
**Build All** in the update-site editor. This builds the update site under `site/`.
Keep `site/site.xml` in Git; its generated plugin JARs and p2 metadata are ignored.
After changing the version in `features/feature.eclipsectl.mcp/feature.xml`, update
the feature entry in `site/site.xml` too (both `version` and the JAR filename).
For example, version `1.0.3.qualifier` uses
`features/eclipsectlmcp_1.0.3.qualifier.jar`. A reference to an older feature
version can prevent **Build** and **Build All** from exporting the current projects.

On a fresh clone, first download the embedded dependencies using the bootstrap
command below, then refresh the projects in Eclipse. The Maven/Tycho build is an
additional option for automated builds and tests; it is not required for each
manual PDE build once the dependencies are available.

#### Automated build and tests from a fresh clone

Install JDK 21. The checked-in Maven Wrapper downloads Maven 3.9.9.

Windows PowerShell, from the repository root:

```powershell
.\mvnw.cmd -B -f build/dependencies/pom.xml validate
.\mvnw.cmd -B clean verify
```

Linux GTK x86_64, with Xvfb installed:

```bash
bash ./mvnw -B -f build/dependencies/pom.xml validate
xvfb-run -a bash ./mvnw -B clean verify
```

The bootstrap downloads the explicitly versioned published libraries listed in
`build/dependencies/pom.xml` before Tycho reads the bundle classpath.
The reactor compiles both bundles, runs the entire JUnit 5 PDE suite, and builds
the feature and p2 update site in `repository/target/repository/`.
Install this directory with Eclipse **Help > Install New Software > Add > Local**.
The target is the dated Eclipse 2025-09 repository. Supported build and test
platforms are Windows x86_64 and Linux GTK x86_64; other platforms are unverified.

The build uses source and fixed dependency versions; it does not use precompiled
`bin/`, `site/plugins/`, or an existing Eclipse installation.
Generated p2 qualifiers contain build time so subsequent installations can update.
The PDE workbench uses Tycho's isolated workspace under
`tests/plugin.eclipsectl.mcp.main.tests/target/work/data/`.
Never point the test runtime at your development workspace. Test reports are under
the test module's `target/surefire-reports/`.
EclEmma remains optional for the installed plugin. The test bundle requires it
for coverage export tests, including JaCoCo binary round trips.

`JavaSourceIntegrationTest` checks attached JAR sources and missing ECD. To also
exercise native decompilation, set `ECLIPSECTL_ECD_TEST_BUNDLES` to a local directory
containing the installed `org.sf.feeling.decompiler*.jar` bundles before running
the tests. This activates the `ecd-integration` Maven profile, which also includes
ECD's Eclipse Help dependency. ECD is loaded only into the isolated PDE runtime;
otherwise the native ECD test is skipped.

GitHub Actions runs the same bootstrap and `clean verify` for pull requests
and main pushes. Publishing waits for success and uploads the generated p2
repository and static homepage. Pull requests have read-only repository
permission and cannot publish Pages.

#### Releasing

Releases are created by pushing a `v*` tag; do not create the GitHub release by hand.

1. Bump the version everywhere (`X.Y.Z-SNAPSHOT` in every `pom.xml`, `X.Y.Z.qualifier`
   in `feature.xml`, the three `MANIFEST.MF` files and `site/site.xml`) and commit it.
2. Tag that commit and push it:
   ```bash
   git tag vX.Y.Z
   git push origin main vX.Y.Z
   ```

The tag build first checks that the tag matches the versions of the root `pom.xml`,
`feature.xml` and both plugin manifests, and fails otherwise, so a release can no
longer ship JARs with the previous version. It then runs the bootstrap and full
verification, and creates the release (title `EclipseCtl MCP X.Y.Z`, generated
notes, pre-release for tags containing `-`) with the two
`eclipsectlmcp.plugin.dependencies_X.Y.Z.*.jar` and `eclipsectlmcp.plugin.main_X.Y.Z.*.jar`
files. The release job alone has write access to the repository contents; tag
builds do not deploy Pages.

To rebuild an existing tag, run **Build and publish Eclipse update site** manually
and set `release_tag` to it. The selected tag is built, rather than the current
`main` code; the release is created if missing, otherwise its JARs are replaced.

## Coverage session export

`eclipsectl coverage run FooNgTest --wait` exports the new EclEmma session once
that launch completes. Files are written under the **Eclipse workspace root**:

```text
.logs/eclipsectl/2026-10-26T21h15m30Z_FooNgTest.exec
```

The timestamp is in UTC (`yyyy-MM-ddTHHhmmmssZ`, the same format as the run logs
in that folder); a `-1`, `-2`... suffix is added when two exports share the same
second. The launch configuration name is made filename-safe and truncated to 32 characters.
Existing exports are never overwritten. The file contains JaCoCo binary execution
data in the standard `.exec` format, importable in
EclEmma. The response includes `Coverage session: <absolute path>`; the CLI also
preserves this text in its JSON output. Like run/debug, coverage output includes
the native JUnit/TestNG test counts (run, failed, skipped), when available. Pending
or unavailable results are indicated explicitly rather than reported as zero.

The export waits up to 15 additional seconds for EclEmma to publish the new session,
outside the UI thread. Existing sessions and sessions for other configurations are
excluded. Missing or ambiguous sessions and file errors produce a tool error while
preserving the launch completion summary. Asynchronous calls and launches that
time out after 120 seconds do not export a session.

## Configuration

### Enabling the HTTP MCP Server

1. **Open Preferences**
   Navigate to *Window > Preferences > EclipseCtl MCP > HTTP MCP Server*

2. **Configure Server**
   - Check **Enable HTTP MCP Server**
   - Set **Hostname** (default: `localhost`)
   - Set **Port** (default: `8124`)
   - Click **Generate** to create an authentication token
   - Click **Apply** to start the server

Every request to `/mcp/*` requires `Authorization: Bearer <token>`, including
session creation, streaming, and session deletion. Missing or incorrect credentials
receive HTTP 401 with a Bearer challenge. An empty or whitespace-only token disables
access to MCP endpoints (HTTP 503); generate a token and apply the preferences to
restore access. Leaving the token empty never enables anonymous access.

3. **Verify Status**
   The status section will show "HTTP Server is running" when active

4. **Available Endpoints**
   - `http://localhost:8124/mcp/eclipse-ide`
   - `http://localhost:8124/mcp/eclipse`
   - `http://localhost:8124/mcp/eclipse-codegen`
   - `http://localhost:8124/mcp/eclipse-refactor`
   - `http://localhost:8124/mcp/eclipse-source`
   - `http://localhost:8124/mcp/eclipse-debug`
   - `http://localhost:8124/mcp/eclipse-coverage`


## Integration with AI Clients

### Claude Desktop

Edit your Claude Desktop configuration file:

**Windows**: `%APPDATA%\Roaming\Claude\claude_desktop_config.json`
**macOS**: `~/Library/Application Support/Claude/claude_desktop_config.json`
**Linux**: `~/.config/Claude/claude_desktop_config.json`

Add MCP server entries:

```json
{
  "mcpServers": {
    "eclipse-ide": {
      "command": "npx",
      "args": [
        "-y", "mcp-remote",
        "http://localhost:8124/mcp/eclipse-ide",
        "--allow-http",
        "--header", "Authorization: Bearer YOUR_TOKEN_HERE"
      ]
    },
    "eclipse-codegen": {
      "command": "npx",
      "args": [
        "-y", "mcp-remote",
        "http://localhost:8124/mcp/eclipse-codegen",
        "--allow-http",
        "--header", "Authorization: Bearer YOUR_TOKEN_HERE"
      ]
    }
  }
}
```

**Windows WSL Users**: Use `"command": "wsl"` and add `"npx"` as the first arg.

Replace `YOUR_TOKEN_HERE` with the token from Eclipse preferences.

Restart Claude Desktop after making changes.

### Claude Code (CLI)

Create or edit `~/.config/claude-code/mcp_settings.json`:

```json
{
  "mcpServers": {
    "eclipse-ide": {
      "command": "npx",
      "args": [
        "-y", "mcp-remote",
        "http://localhost:8124/mcp/eclipse-ide",
        "--allow-http",
        "--header", "Authorization: Bearer YOUR_TOKEN_HERE"
      ]
    }
  }
}
```

### Cursor

Cursor can connect to MCP servers via the same mcp-remote approach. Configure in Cursor's settings.

## Use Cases

With EclipseCtl MCP, AI assistants can:

- **Understand your codebase**: Search for types, find references, analyze call hierarchies
- **Write code**: Generate boilerplate, implement interfaces, create tests
- **Refactor safely**: Use Eclipse JDT to rename symbols, change signatures, extract or inline code, and update references. The additional position-based refactorings use zero-based UTF-16 offsets in saved Java source; save pending changes and recompute positions after each edit. See [the refactoring tool schemas](docs/mcp-tools/eclipse-refactor.md).
- **Fix bugs**: Read compilation errors, apply Quick Fixes, run tests
- **Debug issues**: Set breakpoints, inspect variables, evaluate expressions
- **Analyze coverage**: Run tests with coverage, identify untested code
- **Build projects**: Run Eclipse builds with completion and problem reports, or Maven goals

All within your existing Eclipse environment, preserving your project history, configurations, and workspace state.

### Preview, refactor, and verify compilation

`refactorRenameVariable` accepts `oldName` with a 1-based `lineNumber` and/or an
enclosing `methodName`, instead of an `offset`. JDT resolves declarations and
references to a single local variable or parameter; comments and string literals
are ignored. Repeated uses of the same variable count as one target, while
different bindings (including overloaded methods or separate blocks) are refused
until the selection is narrowed. Named selection accepts a Java file path or a
unique simple class name such as `FooTest`; duplicate files require an explicit
path/project. `offset` and `lineNumber` use JSON integers. Offset selection is
exclusive with all named selectors. Selection, validation and change creation
share the workspace lock and support the same frozen preview/apply lifecycle.

The position-based tools (`refactorRenameMethod`, `refactorRenameField`,
`refactorRenameVariable`, `refactorChangeSignature`, `refactorExtractVariable`,
`refactorExtractConstant`, `refactorInlineMethod`, `refactorInlineVariable`) accept
`preview=true`. This validates saved source and returns affected projects, files,
a unified diff, and a `Preview ID` without applying the change. Call
`refactorApplyPreview` with that `previewId` to apply the retained Eclipse change
exactly as previewed, including its reference edits across files and projects.
All affected files and the selected source are checked before any writes: changed
disk contents (including external edits), unsaved editors/buffers, and unsaved Java
working copies reject the entire apply attempt. Eclipse refactoring undo is preserved.
The token identifies the operation and its arguments; no selection or reference
search is repeated during apply. References introduced later in other files are
not added to the frozen change, so build afterward and create a new preview when
the workspace changes.

Tokens are local to this running service, expire after 15 minutes, and are consumed
on an apply attempt, including a stale-source failure. At most 20 previews are
retained; older previews are evicted. Unknown, expired, or used tokens require a
new preview. Reports larger than 100,000 characters are paged without losing diff
content. Follow `refactorGetPreview(previewId, offset)` using each returned next
offset; applying is refused until all report pages have been returned in order.
Diff line numbers are 1-based; report character offsets are zero-based.

For compatibility, omitting `preview` or setting it to `false` still applies a newly
calculated refactoring directly against current source. Its output explicitly says
that it is not bound to a preview. Use `refactorApplyPreview` for preview protection.

For example, to rename a method, inspect its references, and verify compilation:

1. Call `eclipse-refactor.refactorRenameMethod` with `projectName="MyApp"`,
   `filePath="src/example/Service.java"`, `offset=<UTF-16 name offset>`,
   `newName="calculate"`, and `preview=true`.
2. Inspect the returned diff (follow any remaining report pages), then call
   `eclipse-refactor.refactorApplyPreview` with the returned `previewId`.
3. Call `eclipse-ide.buildProjects` with `projectNames="MyApp"` (or the comma-separated
   affected project names from the report), `buildKind="incremental"`, and
   `timeoutSeconds=120`. Dependencies and dependent projects are included by default;
   use `includeDependents=false` to omit dependents. Omit `projectNames` to build all
   open projects. Use `buildKind="full"` to force full builds.

Builds refresh files from disk and compile saved resources through Eclipse builders;
they do not save unsaved editors or run Maven goals. The timeout includes waiting
for the workspace scheduling rule. A completed build with error markers returns
MCP `isError=true`; warnings alone do not. `maxProblems` limits displayed details
(default: 100, maximum: 500), while totals include all error and warning markers.

`eclipse-ide.runMavenBuild` runs Maven goals with the embedded M2E Maven and waits for
the real outcome: `SUCCESS` or `FAILED`, duration, per-project results and the first
errors. Failed, cancelled and timed-out builds return MCP `isError=true`. Maven builds
run one at a time, so results and the "Maven Console" (full output, read with
`getConsoleOutput`) never mix. `timeout` is in seconds and includes the wait for a
previous Maven build; `0` (the default) waits without its own limit, bounded only by
the global tool timeout. On expiry or interruption, cancellation is requested and Maven
stops before its next project or mojo.

## Security Considerations

- **Local Network Only**: By default, binds to `localhost`. Only expose externally if necessary.
- **Authentication Required**: Always use an authentication token when exposing beyond localhost.
- **Firewall Protection**: Ensure firewall allows connections only from trusted sources.
- **Full Access**: AI clients have full access to all exposed MCP tools - they can read, modify, and delete files.
- **No Undo**: Some operations (refactoring, file deletion) cannot be easily reversed - use version control.
- **HTTPS**: Consider using a reverse proxy with HTTPS for production use.

## Development

See [AGENTS.md](AGENTS.md) for development guidelines and architecture documentation.

## License

MIT License

Copyright (c) 2026 jrame
Based on Copyright (c) 2023 Wojciech Gradkowski (original AssistAI project, kept only MCP structure + HTTP)

Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation files (the "Software"), to deal in the Software without restriction, including without limitation the rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.

## Credits

This project is based on [AssistAI](https://github.com/gradusnikov/eclipse-chatgpt-plugin) by Wojciech Gradkowski, which originally provided both an AI chat interface and MCP server capabilities for Eclipse. This fork focuses exclusively on the MCP server functionality.

## Contributing

Contributions are welcome! Please feel free to submit issues or pull requests.

## Resources

- [Model Context Protocol](https://modelcontextprotocol.io/)
- [Original AssistAI Project](https://github.com/gradusnikov/eclipse-chatgpt-plugin)
- [Eclipse JDT](https://www.eclipse.org/jdt/)

### Text edit safety

Text replacements preserve untouched CRLF, LF and mixed line endings and do not add a final newline. Line replacement and insertion use the adjacent delimiter when a separator is needed; supplied content keeps its own delimiters. Line ranges are 1-based and inclusive and must be within the file; insertion accepts lines 1 through line-count + 1 (append). An empty file has one editable line.

Text edits, `writeJava`/`removeJava`/`removeLines`, formatting, organize imports, code generation, `searchAndReplace`, file and line deletion, local-history undo and file creation share one guarded write path (Java refactorings use the same file snapshots, see their preview/apply checks above):

- Files with unsaved changes in an editor, a connected text buffer or a JDT working copy are refused; save or discard those changes before retrying. `refreshAndSave` reports such files instead of discarding the unsaved text.
- Files with unrefreshed external changes, or changed since the tool read them (modification stamp, location, charset or SHA-256 of the bytes), are refused; refresh and review them before retrying. The check and the write happen atomically under the file's Eclipse scheduling rule.
- Writes keep Eclipse local history (deletions too) and never force overwrites; read-only files go through Eclipse's `validateEdit`. An undo is itself kept in history, so it can be undone. File creation never replaces an unrefreshed file already on disk.
- The file charset and byte order mark are preserved. Text that the charset cannot encode, and files whose bytes are not valid in their charset, are refused instead of being altered.
- Java tools compute their changes on a private JDT working copy, always discarded, so editors never see intermediate states and a failed edit leaves the file unchanged. Editor reloads skip unsaved documents.

### Workspace search and replace

- `searchAndReplace` replaces every occurrence of a plain substring in all open projects, or only in `projectName`, optionally filtered by `fileNamePatterns`. Derived resources (build outputs, generated folders) are never modified; files that contain the text there are listed as skipped.
- Every matched file is checked before anything is written. A file with unsaved changes, unrefreshed external changes, bytes that are not valid in its charset, a read-only flag, or a replacement its charset cannot encode refuses the whole call: nothing is written and the report lists the refused and the ready files. A search error or cancellation reported by Eclipse's text search engine also aborts the call.
- Writes use the guarded write path above (local history, charset, BOM and line endings kept). The result lists the matches and replacements per file. If a write still fails (for example a file changed in the meantime), the other files are written and the result is an error listing the modified and the failed files.
- `preview=true` writes nothing and returns the per-file counts, the unified diff (shown up to 100,000 characters; the counts always cover every file) and a one-use `previewId` valid for 15 minutes (20 previews at most). Repeating the call with the same `containingText`, `replacementText`, `fileNamePatterns` and `projectName` plus `previewId` writes exactly the previewed text; it is refused, without writing anything, if any previewed file changed since the preview. Files that start matching after the preview are not included. A `previewId` passed with different arguments is refused and stays usable.
- CLI impact: existing calls keep their parameters and their `Modified N files (...)` summary. Calls that previously modified some files and silently skipped others (or failed half-way) now refuse up front, and blank or identical search/replacement texts are reported as errors.

### Reading Java files and the read gate

- `readJava` parses the file with the JDT DOM and returns its canonical Eclipse path, a version token (first 12 hex digits of the SHA-256 of the file bytes), the line count and charset, the package, the imports, any syntax errors, the structure (types, fields, constructors, methods, enum constants and member types with modifiers, signatures and line ranges, javadoc and annotations included) and the source with its real 1-based line numbers (CRLF, LF and CR count as line ends, exactly like `removeLines`). Imports are kept.
- `className` selects one type (`Outer.Inner`, a fully qualified name or `Outer$Inner`): only its structure, the import lines and its own lines are shown; an unknown name is refused with the list of types in the file. `mode=outline` omits the source to save tokens on large files.
- `writeJava`, `removeJava` and `removeLines` require a read of the file's current version: a read becomes stale as soon as the file changes (any tool, editor or external program), and relative, absolute and `/Project/...` paths designate the same file. A read of `className=Outer.Inner` does not authorize writing `Outer`. `removeLines` also requires the removed lines to have been shown, so an outline read or a read of another type is not enough.
- A successful write moves the read to the written version, so successive `writeJava`/`removeJava` calls work without re-reading; line numbers may have shifted, so `removeLines` then needs a new `readJava`. Write results print the `New version` token. `resetReadGate` forgets one file or all files.
- The gate keeps at most 256 files (least recently used first out) and only stores digests, type names and line ranges. It is shared by all clients of one MCP server, which keeps clients that open one MCP session per command (such as the CLI) working. Clients that share the server and need isolation pass the token they read as `expectedVersion` to the write tools: the call is then checked against that version only, statelessly, and does not use or update the shared gate.
- CLI impact: `readJava` output changed from raw source without imports to the format above; scripts that parsed it must read the `Source:` section and strip the line-number prefixes. `readJava` gained the optional `mode` parameter and the write tools the optional `expectedVersion` parameter; existing calls are unchanged.

### Removing Java members and lines

- `removeJava` takes comma-separated member names or method signatures (`members`). A plain name selects the field variable or member type with that name, otherwise the method or constructor with that name. An overloaded name is refused with the candidate signatures and lines: give the erased parameter types instead, e.g. `save(int)`, `save(java.util.List<String>)`, `Store(int)` for a constructor or `value()` for a method named like a field. Parameter types may be simple, imported or fully qualified names, with or without parameter names; commas inside parentheses and angle brackets separate parameters, not members. Removing some variables of `int a, b;` keeps the others; a member listed twice is removed once.
- `removeLines` takes 1-based, inclusive ranges (`1-5,65,100-105`) that all refer to the current file: duplicate, overlapping and adjacent ranges are merged, so `2-4,4-5` removes lines 2 to 5 only. Line `0`, malformed items and lines past the end of the file are refused instead of being skipped or truncated.
- Both tools resolve everything before writing: an unknown, ambiguous or invalid item refuses the whole call and leaves the file unchanged. Removed lines take their own delimiter with them; CRLF/LF and a missing final newline are kept. Imports are organized in the same single write, and the result lists what was removed followed by a unified diff.
- CLI impact: scripts that passed an overloaded method name to `removeJava` now get an error listing the overloads and must pass a signature; scripts that relied on out-of-range line numbers being ignored must pass ranges within the file. The tool names and parameters are unchanged.

### JUnit test launches

- `runTestMethod`, `runClassTests`, `runPackageTests` and `runAllTests` create their JUnit launch configurations through Eclipse's public `JUnitLaunchShortcut`, like *Run As > JUnit Test*: the container is a JDT handle, nested classes are accepted (`Outer.Inner`), and a single method is selected with its parameter types, so only that method runs.
- An overloaded method name is refused with the candidate signatures, unless exactly one overload is annotated as a test: pass the parameter types instead, e.g. `check(int)` or `check()` (simple or qualified names, generic arguments ignored).
- `runPackageTests` covers every source folder that declares the package (`src/main/java` and `src/test/java`). As in Eclipse, a JUnit 5 package run includes the subpackages. A JUnit 4 package whose tests are spread over several source folders is refused: run its classes or the whole project.
- `type=junit4|junit5` forces the runner; `auto` uses the annotations of the classes, or Eclipse's detection from the project classpath when a package has no detectable test. `runAllTests` always uses Eclipse's detection for JUnit. TestNG runs are unchanged.
- CLI impact: tool names and parameters are unchanged. `runTestMethod` now runs only the requested method (the whole class could run before), and the multi-project summary of `runAllTests` sums the real counters of each project.

### Launch logs and temporary test configurations

- Run, debug and coverage launches log stdout/stderr of every process of the launch (including processes added later) to `.logs/eclipsectl/<timestamp>_<config>.log` under the workspace root. Logging follows the Eclipse launch events from the launch's creation, without a thread per launch; the file is closed with an `=== Terminated | Exit code: ... | Duration: ... ===` footer when the launch terminates, is removed, ends without starting a process (after 5 seconds), or when the plugin stops. A multi-process launch reports `Exit code: <first> (N processes: a, b)`; a launch without process reports `unavailable (no process)`. The duration is measured from Eclipse's launch and termination timestamps.
- The test tools create hidden launch configurations named `UnitTestService-<UUID>` and marked as temporary. Each one is deleted as soon as its launch has terminated (a timed-out run keeps it until it is terminated); leftovers of a previous session are deleted at startup. Configurations without the marker, including ones created before this version, are never deleted. Launch IDs, `listLaunches`, test counters and JUnit sessions stay available after the deletion.

### Test results and framework detection

- Results are read from the framework's model, never from the text of a response: the JUnit test tree of the launch (each test once, in its final state) or the TestNG results view. JUnit and TestNG runs share the `Summary: Total: N, Passed: N, Failed: N, Errors: N, Skipped: N` line; TestNG does not separate errors from failures and may not expose passed tests, so those counters read `unavailable` instead of a guessed value. Tests that never ran add `, Not run: N`; failures of test containers themselves (static initializer, `@AfterAll`) are listed under `Failed Containers`.
- A run whose JVM ends before the end of the session (e.g. `System.exit`) is reported as `Status: STOPPED` with the tests that ran; a launch that ends without any result, a timeout and an interrupted wait are MCP errors that keep the `Launch ID` (a timed-out launch keeps running). Failing tests are not MCP errors.
- `runAllTests` skips projects without a JUnit or TestNG library on their classpath, runs the TestNG classes of a project with the TestNG launcher (alongside the JUnit launch when the project also has JUnit tests, unless the JUnit Platform TestNG engine already runs them), and ends with an `Overall Summary` computed from the typed counters of each launch. Runs without final counters (stopped, timed out, TestNG counts unavailable or partial) are listed instead of being added.
- Automatic detection uses the test annotations a class declares (resolved like the compiler, so `@Override` next to a wildcard JUnit import is not a test) or inherits (abstract base test classes, JUnit 3 `TestCase`). `findTestClasses` lists concrete classes with tests: classes merely named `*Test`, helpers importing a framework and abstract bases are no longer listed. Helpers importing another framework no longer make a package ambiguous.
- TestNG dependencies: inherited test methods belong to each concrete subclass (abstract classes never provide a group by themselves), `dependsOnMethods` finds inherited methods, and a class-level `@Test` only covers public methods.

## Create Java projects

The `eclipse-ide/createJavaProject` tool creates and opens a new JDT project.
Parameters: required absolute `projectPath`, optional `projectName` (directory
name by default), optional integer `javaVersion` (Java feature version, at least
8), and optional string `junitVersion` (`5` only). The CLI binding is:

```powershell
eclipsectl project create B:\dev\example --java --project Example --java-version 21 --junit 5
```

The parent must exist and the target must not exist, even as an empty directory.
Eclipse project names, workspace name/location conflicts and the runtime are
validated before reservation. Creation uses Eclipse resource/JDT APIs, Java
nature and builder, explicit UTF-8, and `src` -> `bin`. With JUnit 5, the Eclipse
JUnit container is added with test scope and `test` -> `bin-test` uses its own
output folder. No source files, build-tool files or launch configurations are
generated. JUnit is omitted by default.

Without `javaVersion`, the configured default Eclipse JRE and its version are
used. An explicit version must have a supported `JavaSE-*` execution environment
and a compatible installed JRE with available libraries. No JDK is downloaded
and workspace JRE defaults are not changed. WSL Linux filesystem paths are
unsupported. The CLI normalizes Windows/WSL Windows-drive paths before transport.

Existing content is never overwritten. Filesystem reservation is atomic and
workspace changes hold the workspace scheduling rule. A failure after reservation
is a tool error reporting the partial path and project registration state;
created files are retained for inspection. There is no automatic recursive
cleanup or force option. `importProject` is unchanged. Regenerate the catalogue
with `java scripts/GenerateToolCatalog.java` after changing the tool signature.

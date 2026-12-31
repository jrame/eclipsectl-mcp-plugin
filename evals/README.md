# Evaluations

These scripts measure whether the plugin helps an agent. Each task runs in a fresh copy of a generated Java project, once with ordinary file
tools only and once with the EclipseCtl MCP tools added. A script then checks the resulting files or answer.

| Task | What it checks |
| --- | --- |
| `rename-method` | One interface method is renamed, with its implementation, calls and method references. Homonyms must not change. |
| `find-callers` | The exact callers of one method, among calls to homonyms whose receiver type is not visible on the line. |
| `rename-method-large`, `find-callers-large` | The same two tasks in 270 files, where accessor names do not tell which `compute` is called. |
| `fix-compilation` | Four compilation errors are fixed and the program prints the expected values. |

## Results

30 runs on 2026-12-31: Claude Sonnet as a Claude Code subagent, three runs per task and setup, Eclipse 2026-12 on Windows. The figures are medians.

| Task | Setup | Success | Tool calls | Tokens | Time (s) |
| --- | --- | ---: | ---: | ---: | ---: |
| `rename-method` | Files only | 3/3 | 5 | 165694 | 39 |
| `rename-method` | EclipseCtl MCP | 3/3 | 6 | 172455 | 30 |
| `find-callers` | Files only | 3/3 | 4 | 164108 | 27 |
| `find-callers` | EclipseCtl MCP | 3/3 | 4 | 168778 | 30 |
| `fix-compilation` | Files only | 3/3 | 4 | 165012 | 38 |
| `fix-compilation` | EclipseCtl MCP | 3/3 | 6 | 170104 | 34 |
| `rename-method-large` | Files only | 3/3 | 5 | 177071 | 65 |
| `rename-method-large` | EclipseCtl MCP | 3/3 | 6 | 180205 | 42 |
| `find-callers-large` | Files only | 3/3 | 5 | 173870 | 49 |
| `find-callers-large` | EclipseCtl MCP | 3/3 | 7 | 180617 | 56 |

**These tasks do not show that the plugin makes an agent more reliable.** Every run succeeded, with or without it, and the plugin runs used 2 to 4% more
tokens. On the small project the agents read every file. On the large one, those without the plugin analysed the types with the JDK itself (its compiler API or `javap`).
Renames were faster with the plugin, where Eclipse does the whole edit, but the times are only indicative: up to 12 agents ran at once, and the large renames
without the plugin ran on a busier machine than those with it.

Other limits:

- The projects are generated, compile with `javac` alone and have no dependency. Builds with Maven, tests, the debugger and library sources are not measured.
- The large tasks were added after the small ones had shown no difference.
- The check of the `find-callers` answers was made stricter after these runs, as it ignored wrong names that were not reports. All 12 answers pass it.
- The token counts are mostly the agent's own instructions: the shortest runs already cost 164,000 tokens.
- Two of the three `find-callers` plugin runs only listed the Eclipse tools and then read the files. The third found that `findReferences` mixed overloads. This was
  fixed before the large runs, whose plugin runs all used the tools.

## Running

The scripts prepare the projects and the prompts, and check the results. They start no agent, so any agent that can read files and run
commands can be measured. You need Python 3.11+, a JDK 21 on the `PATH`, and Eclipse with the plugin on a **new, empty workspace**.
Save the token of the server in a file.

```bash
python evals/run.py self-test                                     # checks the project and the checkers, without any agent
python evals/run.py prepare WORK --token-file TOKEN_FILE          # 3 repetitions of each task, with and without the plugin
python evals/run.py open WORK rename-method-plugin-1              # plugin runs only: opens the project in Eclipse
#   give WORK/prompts/rename-method-plugin-1.txt to a new agent and wait for its end
python evals/run.py check WORK rename-method-plugin-1 --tokens 0 --tool-calls 0 --seconds 0   # with the values the agent reports
python evals/run.py report WORK
```

Start each run with a new agent that knows nothing about the others. Plugin runs must be done one after the other: their projects share a
workspace, and `check` empties each one so that the next agent does not find its types.
To go faster, prepare several directories with `--repetitions 1`, each with its own Eclipse (`--url`), and pass them all to `report`.

The agents of plugin runs call the tools through `eclipse_mcp.py`, a small command-line MCP client. An agent with its own MCP client sees the
tool list from the start and needs fewer calls.

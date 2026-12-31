#!/usr/bin/env python3
"""Compares an agent with and without the EclipseCtl MCP servers. See evals/README.md."""
import argparse
import functools
import json
import re
import statistics
import subprocess
import tempfile
from pathlib import Path

import fixture
from eclipse_mcp import Mcp

SERVERS = ["eclipse-ide", "eclipse-source", "eclipse-refactor", "eclipse"]


def compile_and_run(root: Path) -> tuple[bool, str]:
    with tempfile.TemporaryDirectory() as out:
        # An argument file: hundreds of paths exceed the longest command line of Windows.
        files = Path(out) / "files.txt"
        files.write_text("\n".join(f'"{p.as_posix()}"' for p in (root / "src").rglob("*.java")), encoding="utf-8")
        built = subprocess.run(["javac", "-d", out, f"@{files}"], capture_output=True, text=True)
        if built.returncode:
            return False, built.stderr[:400]
        ran = subprocess.run(["java", "-cp", out, "shop.Main"], capture_output=True, text=True)
        return ran.returncode == 0, ran.stdout


@functools.cache
def reference_output(large: bool) -> str:
    with tempfile.TemporaryDirectory() as directory:
        fixture.create(Path(directory), "reference", large=large)
        ok, output = compile_and_run(Path(directory))
        assert ok, output
        return output


def renamed_sources(large: bool) -> dict[str, str]:
    """The only correct result of the rename task."""
    expected = {}
    for path, text in (fixture.large_sources() if large else fixture.sources()).items():
        if path == "shop/Pricing.java":
            text = text.replace("compute(", "totalInCents(")
        elif path == "shop/OrderService.java":
            text = text.replace("compute(Order", "totalInCents(Order")
        elif Path(path).stem in fixture.callers_of_pricing(large):
            text = re.sub(r"(\.|::)compute\b", r"\1totalInCents", text)
        expected[path] = text
    return expected


def check_rename(root: Path, answer: str, large: bool) -> str | None:
    ok, output = compile_and_run(root)
    if not ok or output != reference_output(large):
        return "does not compile or changed behaviour: " + output
    for path, text in renamed_sources(large).items():
        if re.sub(r"\s+", "", (root / "src" / path).read_text(encoding="utf-8")) != re.sub(r"\s+", "", text):
            return "unexpected content: " + path
    return None


def check_callers(root: Path, answer: str, large: bool) -> str | None:
    _, marker, last = answer.rpartition("ANSWER:")
    if not marker:
        return "no ANSWER line"
    # Every name counts, whatever it looks like. Only the Markdown around the names is ignored.
    found = {name.strip(" `*.") for name in last.strip("* ").partition("\n")[0].split(",")} - {""}
    wanted = fixture.callers_of_pricing(large)
    return None if found == wanted else f"missing {sorted(wanted - found)}, wrong {sorted(found - wanted)}"


def check_fixed(root: Path, answer: str, large: bool) -> str | None:
    ok, output = compile_and_run(root)
    if not ok:
        return "does not compile: " + output
    return None if output == reference_output(large) else "wrong program output: " + output


RENAME = ("Rename the method compute(Order) of the interface shop.Pricing to totalInCents, everywhere it is needed. "
          "Change nothing else: other methods that happen to be called compute must keep their name.")
CALLERS = ("Which classes {where} call shop.Pricing.compute(Order), directly or through a method reference? "
           "Classes that call another method named compute do not count. Do not change any file. "
           "End with one line: ANSWER: followed by the simple class names separated by commas.")

# name: (options of the project, checker, prompt)
TASKS = {
    "rename-method": ({}, check_rename, RENAME),
    "find-callers": ({}, check_callers, CALLERS.format(where="of the package shop.reports")),
    "fix-compilation": ({"errors": True}, check_fixed,
        "This project no longer compiles. Fix every compilation error with the smallest change that restores the intent of "
        "each class. A percentage report must compute 20 percent of 100."),
    "rename-method-large": ({"large": True}, check_rename, RENAME),
    "find-callers-large": ({"large": True}, check_callers, CALLERS.format(where="of this project")),
}


RULES = """

Work alone, in the project directory {root} only, whose sources are in src/. You may read, edit and search its files, and run javac \
(outside src/, e.g. -d into a temporary directory), java, grep, find, ls and cat there. {tools} Do not start other agents, do not use \
skills, the web or any other program, and do not look at other directories.
When you are done, write your final answer (a short summary, or the ANSWER line if one was asked for) to {answer}."""

BASELINE_TOOLS = "Do not use Eclipse."
PLUGIN_TOOLS = """The project is also open in a running Eclipse IDE as '{name}'. Prefer the Eclipse tools where they fit; call them with:
  python "{client}" "{work}" SERVER                     (lists the tools of a server with their parameters)
  python "{client}" "{work}" SERVER TOOL '{{"param": "value"}}'
SERVER is one of: {servers}."""


def runs(work: Path) -> dict[str, dict]:
    return json.loads((work / "runs.json").read_text(encoding="utf-8"))


def prepare(args) -> None:
    """Creates one project and one prompt per run."""
    work = args.work.resolve()
    (work / "prompts").mkdir(parents=True)
    (work / "answers").mkdir()
    (work / "config.json").write_text(json.dumps({"url": args.url, "tokenFile": str(args.token_file.resolve())}), encoding="utf-8")
    planned = {}
    for repetition in range(1, args.repetitions + 1):
        for task in args.tasks:
            for plugin in (False, True):
                options, _, prompt = TASKS[task]
                name = f"{task}-{'plugin' if plugin else 'baseline'}-{repetition}"
                root = work / name
                fixture.create(root, name, **options)
                tools = PLUGIN_TOOLS.format(name=name, client=Path(__file__).with_name("eclipse_mcp.py").resolve().as_posix(),
                                            work=work.as_posix(), servers=", ".join(SERVERS)) if plugin else BASELINE_TOOLS
                text = prompt + RULES.format(root=root.as_posix(), tools=tools, answer=(work / "answers" / f"{name}.txt").as_posix())
                (work / "prompts" / f"{name}.txt").write_text(text, encoding="utf-8")
                planned[name] = {"task": task, "plugin": plugin}
    (work / "runs.json").write_text(json.dumps(planned, indent=2), encoding="utf-8")
    print("\n".join(planned))


def open_project(args) -> None:
    """Imports the project of a plugin run into Eclipse, just before its agent starts."""
    print(Mcp(args.work, "eclipse-ide").call("importProject", projectPath=str((args.work / args.run).resolve())))


def check(args) -> None:
    """Checks one finished run and records its result. A plugin project is then emptied: the projects share one
    workspace, and the next agent must not find the types of this one."""
    run = runs(args.work)[args.run]
    root = args.work / args.run
    answer = args.work / "answers" / f"{args.run}.txt"
    options, checker, _ = TASKS[run["task"]]
    reason = checker(root, answer.read_text(encoding="utf-8"), options.get("large", False)) if answer.exists() else "no answer was written"
    path = args.work / "results.json"
    results = json.loads(path.read_text(encoding="utf-8")) if path.exists() else {}
    results[args.run] = {**run, "ok": reason is None, "reason": reason, "tokens": args.tokens, "tool_calls": args.tool_calls, "seconds": args.seconds}
    path.write_text(json.dumps(results, indent=2), encoding="utf-8")
    print(args.run, "passed" if reason is None else f"FAILED: {reason}")
    if run["plugin"]:
        (root / "src").rename(root / ".." / f"{args.run}-result")
        Mcp(args.work, "eclipse").call("refresh", path=f"/{args.run}")


def report(args) -> None:
    """Prints the results of one or more directories as a table, with medians."""
    results = [r for work in args.works for r in json.loads((work / "results.json").read_text(encoding="utf-8")).values()]
    print("| Task | Setup | Success | Tool calls | Tokens | Time (s) |\n| --- | --- | ---: | ---: | ---: | ---: |")
    for task in TASKS:
        for plugin in (False, True):
            rows = [r for r in results if r["task"] == task and r["plugin"] == plugin]
            if not rows:
                continue

            def median(key):
                values = [r[key] for r in rows if r.get(key) is not None]
                return f"{statistics.median(values):.0f}" if values else "-"

            print(f"| `{task}` | {'EclipseCtl MCP' if plugin else 'Files only'} | {sum(r['ok'] for r in rows)}/{len(rows)} "
                  f"| {median('tool_calls')} | {median('tokens')} | {median('seconds')} |")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(required=True)

    def command(name, action, *arguments):
        sub = commands.add_parser(name, help=action.__doc__)
        sub.set_defaults(action=action)
        if name not in ("self-test", "report"):
            sub.add_argument("work", type=Path, help="directory of the projects, prompts and results")
        for flag, options in arguments:
            sub.add_argument(flag, **options)

    command("self-test", self_test)
    command("prepare", prepare, ("--token-file", dict(type=Path, required=True)), ("--url", dict(default="http://localhost:8124")),
            ("--repetitions", dict(type=int, default=3)), ("--tasks", dict(nargs="*", default=list(TASKS), choices=list(TASKS))))
    command("open", open_project, ("run", {}))
    command("check", check, ("run", {}), ("--tokens", dict(type=int)), ("--tool-calls", dict(type=int)), ("--seconds", dict(type=float)))
    command("report", report, ("works", dict(type=Path, nargs="+")))
    args = parser.parse_args()
    args.action(args)


def self_test(args) -> None:
    """Checks the projects and the checkers, without any agent."""
    with tempfile.TemporaryDirectory() as directory:
        broken = Path(directory) / "broken"
        fixture.create(broken, "broken", errors=True)
        assert check_fixed(broken, "", False), "the broken project must not pass"
        for large in (False, True):
            root = Path(directory) / f"clean-{large}"
            fixture.create(root, "clean", large=large)
            assert check_fixed(root, "", large) is None
            assert check_rename(root, "", large), "an unchanged project must not pass the rename check"
            renamed = Path(directory) / f"renamed-{large}"
            fixture.create(renamed, "renamed", large=large)
            for path, text in renamed_sources(large).items():
                fixture.write(renamed / "src", path, text)
            assert check_rename(renamed, "", large) is None, "a correct rename must pass"
            for path in (root / "src").rglob("*.java"):
                path.write_text(path.read_text().replace("compute", "totalInCents"))
            assert check_rename(root, "", large), "a textual rename must not pass"
            callers = sorted(fixture.callers_of_pricing(large))
            assert check_callers(root, "Report01 is not one.\nANSWER: " + ", ".join(callers), large) is None
            assert check_callers(root, "**ANSWER:** " + ",".join(f"`{name}`" for name in callers) + ".\n", large) is None
            assert check_callers(root, ", ".join(callers), large), "the ANSWER line is required"
            assert check_callers(root, "ANSWER: " + ", ".join(callers[1:]), large), "a missing caller must not pass"
            for wrong in ("Report01", "Report001", "Main", "Area01", "OrderService", "report00", callers[0] + "Test"):
                assert check_callers(root, "ANSWER: " + ", ".join([*callers, wrong]), large), f"{wrong} must not pass"
    print("Evaluation self-test passed.")


if __name__ == "__main__":
    main()

# Changelog

Notable changes to EclipseCtl MCP. Versions follow [Semantic Versioning](https://semver.org/).

## Unreleased

### Changed

- A tool that times out is now cancelled, along with the Eclipse operation it started, and tool threads are bounded.
- Java refactorings and the staged Git diff are computed outside the UI thread, so Eclipse stays responsive.
- Workspace searches are bounded and can be cancelled.
- New README, with the reference material moved to `docs/`. The preference page is now named "EclipseCtl MCP".

### Fixed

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

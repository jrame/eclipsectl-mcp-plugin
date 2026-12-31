# Development

[Back to the README](../README.md)

## Building in Eclipse

The existing Eclipse PDE workflow remains available. Import the projects into an
Eclipse installation with PDE and JDK 21, open `site/site.xml`, then click
**Build All** in the update-site editor. This builds the update site under `site/`.
Keep `site/site.xml` in Git; its generated plugin JARs and p2 metadata are ignored.
After changing the version in `features/feature.eclipsectl.mcp/feature.xml`, update
the feature entry in `site/site.xml` too (both `version` and the JAR filename).
For example, version `2.0.0.qualifier` uses
`features/eclipsectlmcp_2.0.0.qualifier.jar`. A reference to an older feature
version can prevent **Build** and **Build All** from exporting the current projects.

On a fresh clone, first download the embedded dependencies using the bootstrap
command below, then refresh the projects in Eclipse. The Maven/Tycho build is an
additional option for automated builds and tests; it is not required for each
manual PDE build once the dependencies are available.

## Automated build and tests from a fresh clone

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
The default target is the dated Eclipse 2025-09 repository, the oldest supported
release. To test against another one, add for example
`-Declipse.release=2026-12/202612091000`. Releases that need Java 25 also need
that JDK, `-Declipse.checkJava=false`, `"-Dbuild.java.versions=[25,26)"` and the
`MAVEN_OPTS` of the workflow. CI also runs the suite on Windows, on
macOS and with a recent Eclipse; see the `compatibility` job of the workflow.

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
and main pushes. Pushes also run the tests on Windows, macOS and the newest
Eclipse. Publishing waits for success and uploads the generated p2
repository and static homepage. Pull requests have read-only repository
permission and cannot publish Pages.

## Updating the embedded libraries

Change the versions in `build/dependencies/pom.xml`, then regenerate the bundle lists. CI fails
when they do not match:

```bash
java scripts/SyncDependencyClasspath.java
```

## Tool catalogue

Regenerate or verify documentation using JDK 21 from the repository root:

```bash
java scripts/GenerateToolCatalog.java
java scripts/GenerateToolCatalog.java --check
java scripts/TestToolCatalog.java
```

The catalogue reads the builtin registry and annotations directly from Java syntax trees, including annotation defaults. CI checks for documentation drift before downloading dependencies.

The generator rejects schema types that disagree with Java parameters and exports [the machine-readable contract](mcp-tool-contract.json). Copy that generated file into the CLI repository as `tests/plugin-tool-contract.json` after API changes. `ToolParameterContractTest` checks all builtin signatures by reflection, and `TypedToolHttpTest` verifies scalar arguments through the real HTTP transport and reflective executor. These checks cover native JSON values, legacy string clients, omitted nullable arguments and invalid scalar values.

## Releasing

Releases are created by pushing a `v*` tag; do not create the GitHub release by hand.

1. Bump the version everywhere (`X.Y.Z-SNAPSHOT` in every `pom.xml`, `X.Y.Z.qualifier`
   in `feature.xml`, the three `MANIFEST.MF` files and `site/site.xml`), rename the
   "Unreleased" section of `CHANGELOG.md` to the version and its date, and commit it.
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

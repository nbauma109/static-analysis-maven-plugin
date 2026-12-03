# Static Analysis Maven Plugin

[![Maven Central](https://img.shields.io/maven-central/v/io.github.nbauma109/static-analysis-maven-plugin.svg)](https://central.sonatype.com/artifact/io.github.nbauma109/static-analysis-maven-plugin)

Local Java static analysis for Maven with Checkstyle-like warnings, using the standalone SonarJava engine. Optional Eclipse cleanup analysis runs in a separate, report-only process.

## Status

The initial release is [0.1.0](https://github.com/nbauma109/static-analysis-maven-plugin/releases/tag/0.1.0). The plugin reports Java diagnostics locally during Maven builds. Its default `priority` profile selects eight rules; the broader `sonar-way` profile below selects 395 eligible, locally supported rules, including three symbolic reliability checks. The analyzer is pinned to an older SonarJava release, so parity with current SonarCloud analysis is not claimed. Eclipse cleanup analysis remains experimental and opt-in.

## Build and test

Requires Maven 3.9.9 and Java 17 or later to run the plugin. The consuming project may target an older Java release.

```sh
mvn clean install
bash scripts/integration-test.sh
```

The integration scripts resolve the plugin version from the root `pom.xml` so
that release builds and development snapshots test the artifact built from the
current checkout. To run an individual Maven fixture, source
`scripts/fixture-maven.sh` from the repository root and use `fixture_maven`
in place of `mvn` after installing the plugin locally.

The script verifies source-located findings on Java 8 fixtures, offline execution, optional build failure, configurable complexity threshold, the priority and Sonar Way profiles, rule selection and unsupported-rule rejection.

## Use in a Maven build

Add this plugin inside `<build><plugins>` of the consuming project's
`pom.xml`. **Enable the broadest verified built-in rule selection and fail the
build on violations** without enumerating hundreds of rule identifiers:

```xml
<plugin>
    <groupId>io.github.nbauma109</groupId>
    <artifactId>static-analysis-maven-plugin</artifactId>
    <version>0.1.0</version>
    <configuration>
        <profile>sonar-way</profile>
        <failOnViolation>true</failOnViolation>
    </configuration>
    <executions>
        <execution>
            <goals>
                <goal>check</goal>
            </goals>
        </execution>
    </executions>
</plugin>
```

Run a normal Maven build:

```sh
mvn package
```

For the fastest local check **before committing or pushing**, run
`mvn process-test-classes`. This compiles production Java sources and runs the
strict static analysis goal immediately, without waiting for tests or
packaging. Fix any reported violations and rerun the command before
sending changes to GitHub.

The `check` goal is **automatically bound to `process-test-classes`**, after
`compile` and before tests and packaging. Its Maven goal descriptor already
declares that phase, so there is no need to repeat a `<phase>` element in the
plugin configuration. This binding runs analysis during `mvn test`,
`mvn package`, `mvn verify` and `mvn install`; `mvn compile` alone stops
before the analysis phase.

The `sonar-way` profile selects **395 local Java rules**: 392 supported rules
from the pinned Sonar Way snapshot plus three reviewed symbolic checks for
resource leaks, null dereferences and unsafe `Optional.get()` calls. It is
the broadest stable built-in profile, **not** every SonarJava rule and not a live
SonarCloud quality profile. Omitting `<configuration>` uses the lighter
eight-rule `priority` default.

Violations appear as source-located **Maven warnings**. The recommended
`<failOnViolation>true</failOnViolation>` setting **fails the build as soon
as the `check` goal finds violations at `process-test-classes`**, before later
lifecycle phases run. This gives developers and automated coding agents a
clear failure to investigate and fix, rather than allowing the build to
succeed with unresolved findings. The plugin's underlying default remains
`false` when this setting is omitted.

No rule list, report server, credentials or external Eclipse installation is
needed for the local SonarJava analysis. Only production Java sources are
analyzed, using the compiled classes and resolved compile classpath. The
plugin requires Maven 3.9.9 and Java 17 or later to run, although projects
may target earlier Java versions.

For a one-off invocation outside the lifecycle binding, compile first:

```sh
mvn compile io.github.nbauma109:static-analysis-maven-plugin:0.1.0:check -DstaticAnalysis.profile=sonar-way
```

If the initial release has not yet appeared in the configured Maven plugin
repositories, use the [0.1.0 GitHub Release](https://github.com/nbauma109/static-analysis-maven-plugin/releases/tag/0.1.0)
or install the plugin locally; Maven Central indexing may lag behind the
release workflow. The [release procedure](docs/maven-central-release.md)
documents publishing. The same release version is used for the Gradle adapter and Maven plugin; both are published to Maven Central.

### Development preview: detect more SonarCloud findings

The unreleased `0.1.1-SNAPSHOT` development version includes independent
Java compiler-tree checks for cases missed by the pinned SonarJava engine.
Install that version locally from this repository using `mvn clean install`,
then use the following configuration in a consuming project's
`<build><plugins>` section:

```xml
<plugin>
    <groupId>io.github.nbauma109</groupId>
    <artifactId>static-analysis-maven-plugin</artifactId>
    <version>0.1.1-SNAPSHOT</version>
    <configuration>
        <profile>sonar-way</profile>
        <failOnViolation>true</failOnViolation>
    </configuration>
    <executions>
        <execution>
            <goals>
                <goal>check</goal>
            </goals>
        </execution>
        <execution>
            <goals>
                <goal>check-tests</goal>
            </goals>
        </execution>
    </executions>
</plugin>
```

No explicit phase is needed: both goals run at `process-test-classes`,
after test compilation and before tests execute. The `check` goal analyzes
production sources by default; `check-tests` analyzes test sources separately.
For combined analysis through `check` alone, set `staticAnalysis.includeTests=true`
and do not invoke `check-tests` separately. For an advisory run, the explicit
command-line property `-DstaticAnalysis.failOnViolation=false` overrides a
configured strict value for either goal. Do not replace the published `0.1.0` version
with this development version unless it has been installed locally.

The supplemental production checks cover selected `S3398` record
method-placement cases, `S9398` interface-nested classes, `S9438`
private fields eligible for `final`, `S7467` unused catch variables,
`S8786` high-cost unanchored whitespace regular-expression replacements,
and a conservative `S2259` null dereference pattern involving
null-tolerant helper methods. The test goal checks eligible native test-source rules and the supported
supplemental test rules, not production-only rules.

If the optional Eclipse cleanup engine is configured with
`cleanup.make_variable_declarations_final` and
`cleanup.make_private_fields_final`, matching Eclipse finality
suggestions are preferred over duplicate supplemental `S9438`
warnings. The local `S9438` detector stays enabled for ordinary Maven
builds with no Eclipse installation and for fields Eclipse does not flag.
The [real Eclipse comparison](scripts/real-eclipse-modern-sonar-comparison.sh)
covers all eight pinned `S9438` cases.

A [pinned parity regression](.github/workflows/transformer-api-parity.yml)
verifies that the local engine reproduces the exact 26 open SonarCloud
findings from `transformer-api` master at commit
`fdc55663e6c9d5836db57e6369fd08d6bc4651cd`, without a SonarCloud
service connection. The additional checks are purposefully conservative
and **do not promise complete rule-by-rule parity** with the current
SonarCloud analyzer. See the [rule coverage policy](docs/sonar-way-versioning-and-value.md).

### Optional configuration

| Property | Default | Purpose |
| --- | --- | --- |
| `staticAnalysis.skip` | `false` | Skip analysis |
| `staticAnalysis.failOnViolation` | `false` | Fail if any violation is reported; an explicit command-line value overrides plugin configuration | 
| `staticAnalysis.includeTests` | `false` | Include test sources in `check` for combined analysis; leave disabled when using `check-tests` |
| `staticAnalysis.cognitiveComplexityThreshold` | `15` | Maximum allowed cognitive complexity |
| `staticAnalysis.profile` | `priority` | `priority`, `complexity`, `sonar-way`, `sonar-way-standard`, `sonar-way-beta`, `reliability`, `sonar-way-reliability` or `none` |
| `staticAnalysis.enabledRules` | empty | Comma-separated additional rule keys |
| `staticAnalysis.disabledRules` | empty | Comma-separated exclusions, taking precedence |
| `staticAnalysis.eclipseEnabled` | `false` | Enable Eclipse cleanup analysis, embedded unless an executable is set |
| `staticAnalysis.eclipseExecutable` | empty | Eclipse executable or launcher wrapper |
| `staticAnalysis.eclipseCleanupProfile` | empty | Exported Eclipse cleanup profile |
| `staticAnalysis.eclipseDuplicatePolicy` | `prefer-sonar` | Suppress verified overlapping Sonar findings, or `none` |
| `staticAnalysis.eclipseTimeoutSeconds` | `600` | Eclipse process timeout in seconds |

Normal Maven dependency downloads may occur on the first build. Once
dependencies are cached, Maven offline mode (`-o`) is supported.

## Pinned Sonar Way membership

The Java Sonar Way selection is versioned in
[`sonar-way-java-8.6.0.37351.rules`](src/main/resources/io/github/nbauma109/staticanalysis/sonar-way-java-8.6.0.37351.rules).
It contains 491 upstream Java rule identifiers; 392 qualify for our local
standalone production analyzer after scope, status, security, and template
restrictions. The analyzer checks the resource against the actual pinned Java
plugin archive and fails if its membership or eligible rule count changes.
Maven and Gradle use the same snapshot.

**Profile migration:** previously, `sonar-way` selected 392 standard rules. It now selects
395 including the three verified symbolic checks. To retain the exact previous rule
selection, use `sonar-way-standard`. The default `priority` profile is unchanged.

The separate [21 symbolic Sonar Way rules](docs/sonar-way-symbolic-java-8.6.0.37351.rules)
are recorded independently. The opt-in `sonar-way` profile includes the 392 eligible
standard rules **plus three reviewed symbolic correctness checks** for resource leaks,
null dereferences and unsafe `Optional` access (395 total). The `sonar-way-standard`
profile retains the original 392-rule baseline, and `reliability` runs just those
three symbolic checks. The other 18 remain unimplemented locally. We do not automatically
promote cosmetic rules such as uppercase literal suffixes or wholesale increment
rewriting. See [the rule selection policy](docs/sonar-way-versioning-and-value.md).

## Rule profiles

The optional beta profile enables S6539 (Monster Class), S6541 (Brain Method)
and S6548 (Singleton pattern) in production sources only. To review findings
without failing the build, run:

```sh
mvn process-test-classes -DstaticAnalysis.profile=sonar-way-beta -DstaticAnalysis.failOnViolation=false
```

Individual beta rules can also be selected explicitly with
`-DstaticAnalysis.enabledRules=java:S6539,java:S6541,java:S6548`, or excluded
with `staticAnalysis.disabledRules`. See the
[standalone parity limitations](docs/standalone-parity-limitations.md) for
the pinned beta status, upstream deprecations and reporting differences.

- `priority`: S100, S107, S112, S1128, S1192, S1066, S1481 and S3776.
- `complexity`: S3776 only.
- `sonar-way`: the 392 eligible standard Java rules **plus** three verified symbolic correctness checks (395 total); this opt-in profile is not equivalent to a server profile.
- `sonar-way-beta`: opt-in `sonar-way` plus three native experimental design rules (398 native production rules). Beta findings obey the existing `failOnViolation` setting; use report-only mode for architectural review. The stable profiles are unchanged.
- `sonar-way-standard`: 392 eligible standard Java rules, without the symbolic analyzer, for comparisons and explicit opt-out.
- `reliability`: opt-in symbolic execution checks for unclosed resources (`S2095`), null dereferences (`S2259`) and unsafe `Optional.get()` (`S3655`); requires the separately packaged matching symbolic analyzer.
- `sonar-way-reliability`: backward-compatible alias for the 395-rule `sonar-way` profile.
- `none`: select rules explicitly.

Example:

```sh
mvn process-test-classes -DstaticAnalysis.profile=none -DstaticAnalysis.enabledRules=java:S100,java:S3776
```

Per-rule properties can also be supplied in the plugin configuration:

```xml
<configuration>
    <profile>none</profile>
    <enabledRules>java:S3776</enabledRules>
    <ruleParameters>
        <rule>
            <key>java:S3776</key>
            <properties>
                <Threshold>20</Threshold>
            </properties>
        </rule>
    </ruleParameters>
</configuration>
```

Property names are case-sensitive. Explicit property overrides take precedence over the dedicated complexity threshold. Unknown, test-only, template, symbolic and server-only rules cannot be explicitly enabled. Security hotspot and vulnerability reporting is deliberately deferred. Metadata alone does not establish that a rule will emit findings; see the [capability catalog](docs/rule-catalog.csv).

## Limitations

The `check` goal analyzes production and test Java sources using the selected SonarJava profile after test compilation. Three reviewed symbolic execution rules are available through `sonar-way`, `reliability` and the compatibility alias `sonar-way-reliability`. Test-source analysis, security review reporting, complete rule parameter validation, reactor tests, modern language compatibility, and XML reporting are not yet implemented. The older analyzer and engine still warrant a security and compatibility review before being treated as substitutes for current Sonar analysis.

See [the design](docs/design.md) and [licensing considerations](docs/licensing.md).

## Generated sources

Maven and Gradle exclude Java sources inside the configured build directory
(`project.build.directory` or `layout.buildDirectory`) from local findings.
This applies to both production and test sources, including sources registered
by code generators. Additional source roots outside that directory are retained,
even if their names contain "generated". Compiled generated classes remain on
the classpath for semantic analysis. Generated files stored outside the build
directory are not automatically recognized by this path-based policy.

## Gradle support (experimental)

A separate Gradle binary plugin is maintained in [gradle-plugin](gradle-plugin/README.md),
using the same offline SonarJava rule catalog, embedded JDT cleanups and external Eclipse report
importer as this Maven plugin. Its identifier is `io.github.nbauma109.static-analysis` and it provides the
`staticAnalysis` task, also attached to the Java `check` lifecycle. The Gradle adapter is published through Maven Central rather than the Gradle Plugin Portal; see its README for configuration and local development with Gradle 9.9.2.

## License

Our original project code is licensed under the [GNU General Public License version 3](LICENSE) (GPL-3.0-only). Third-party components retain their respective licenses. This project is independent of SonarSource and is not endorsed by it.

## Project name

The descriptive name **Static Analysis Maven Plugin** refers to this independent project, not an official SonarSource or Eclipse Foundation product. Our rule implementation still uses the pinned SonarJava and SonarLint Core upstream libraries. We use their names only to describe compatibility and dependencies.

## Bundled Eclipse JDT cleanup analysis (experimental)

The Maven and Gradle plugins include Eclipse JDT Core and Core Manipulation dependencies. **No Eclipse IDE,
separate CLI installation, graphical display or `xvfb-run` is required** for the
embedded cleanups. Enable them inside the normal plugin
configuration:

```xml
<configuration>
    <profile>sonar-way</profile>
    <failOnViolation>true</failOnViolation>
    <eclipseEnabled>true</eclipseEnabled>
</configuration>
```

The bundled integration is covered by a narrowly scoped [GPLv3 section 7 Eclipse JDT linking exception](ECLIPSE-JDT-LINKING-EXCEPTION.md). The project's GPL-3.0-only license remains otherwise unchanged, and Eclipse dependencies retain EPL-2.0. The exception must be included in release artifacts alongside the unchanged GPL license and third-party notices.

The embedded engine runs at `process-test-classes` with the existing `check` goal.
It calls the genuine Eclipse `VariableDeclarationFixCore` visitor to identify
safe `final` modifiers; it does not rewrite source files or require an Eclipse
workspace. Without a profile, only **private-field finality** runs. A supplied
`eclipseCleanupProfile` selects finality (both
`cleanup.make_variable_declarations_final` and
`cleanup.make_private_fields_final`) and/or these opt-in cleanups:
`cleanup.array_with_curly`, `cleanup.return_expression`,
`cleanup.do_while_rather_than_while`,
`cleanup.one_if_rather_than_duplicate_blocks_that_fall_through` and
`cleanup.invert_equals`. With the default `prefer-sonar` policy, a
declaration that `S1488` already reports is not repeated by
`cleanup.return_expression`. Other enabled cleanup
options are rejected explicitly rather than silently ignored. See the
[embedded engine description](docs/eclipse-cleanup-integration.md#embedded-engine-compatibility).
The Gradle adapter uses the same engine when no executable is configured, as
described in its [README](gradle-plugin/README.md).

The embedded backend runs on our supported Java 17 baseline. It uses
`org.eclipse.jdt.core:3.47.0` and
`org.eclipse.jdt.core.manipulation:1.21.0`, with their resolved transitive
dependencies. It is new in unreleased `0.1.1-SNAPSHOT`, and requires
third-party licensing review before publication. When Eclipse and the local
supplemental analyzer report the same `S9438` location, the warning appears
once; without Eclipse enabled, the local `S9438` check still works.

## External Eclipse cleanup warnings (legacy, broader coverage)

For the broader collection of Eclipse cleanups that need workspace-backed
refactoring services, the existing external executable option remains available.
It requires an Eclipse installation with a version of
[refactoring-cli](https://github.com/nbauma109/refactoring-cli) supporting
`--report` and `--source-root`. The previously released 2.0.0 CLI cannot
produce these reports. The external process is used only when
`eclipseExecutable` is explicitly configured; otherwise the embedded backend
is selected.

```xml
<configuration>
    <eclipseEnabled>true</eclipseEnabled>
    <eclipseExecutable>/path/to/eclipse/eclipse</eclipseExecutable>
    <eclipseCleanupProfile>${project.basedir}/eclipse-cleanups.xml</eclipseCleanupProfile>
    <eclipseDuplicatePolicy>prefer-sonar</eclipseDuplicatePolicy>
</configuration>
```

For the external mode on Linux build agents without a display, configure
`eclipseExecutable` to an executable wrapper using `xvfb-run`. That
mode requires a separately installed Eclipse runtime and compatible refactoring
CLI. Its separate process writes structured diagnostics under
`target/static-analysis/eclipse`. Invalid profiles and failed external
processes fail the Maven build instead of silently succeeding.

Duplicate suppression is conservative and source-range aware. Five mappings are enabled for exact Eclipse cleanup identifiers: unused imports (`S1128`), unnecessary casts (`S1905`), unused local variables (`S1481`), missing `@Override` (`S1161`) and try-with-resources (`S2093`). Real Eclipse and Sonar integration tests verify the latter two using a concrete overridden method and a `java.io.Closeable` resource. The Eclipse CLI groups related refactoring text edits so one cleanup opportunity produces one warning. We retain Eclipse findings when no matching Sonar issue is reported, and ambiguous cleanup modules remain visible. Other potential overlaps require rule-by-rule verification.

The Eclipse report-only CLI currently rejects profiles enabling its custom `cleanup.instanceof` fallback; create a reporting profile with that option disabled until a safe preview mechanism is available. The separate Java 25 Eclipse process is not covered by the Maven plugin's Java 17 minimum runtime. See the [integration design](docs/eclipse-cleanup-integration.md).

## Five complementary Eclipse warnings

We also provide an opt-in profile for five system-property modernization cleanups
that are not mapped to Sonar rule duplicates. The same profile works with Maven and
Gradle without source modifications. See [the complementary Eclipse rule guide](docs/eclipse-complementary-system-properties.md)
and [the example profile](src/it/complementary-eclipse/eclipse-cleanups.xml).

## Broader complementary Eclipse cleanup profile

A [Java 25 complementary profile](docs/eclipse-complementary-broad.md) enables 13 Eclipse
cleanup options (eight added in the latest batch, plus five system-property cleanups).
Both Maven and Gradle can use the [XML profile](src/it/broad-complementary/eclipse-cleanups.xml)
with `eclipseEnabled` enabled and the configured external Eclipse runtime. These options
remain opt-in because cleanup suggestions may have compatibility implications.

## Overlap review and signal quality

Our [Eclipse–Sonar overlap audit](docs/eclipse-overlap-audit.md) distinguishes the five
verified exact-duplicate mappings from the many catalog entries still requiring
confirmation. We prioritize correctness and maintainability over cosmetic rewrites.
A change between `i++` and `++i` by itself is not a useful build warning.
The `reliability` and `sonar-way-reliability` profiles use real symbolic execution,
and [CI records a representative runtime comparison](docs/symbolic-performance.md).

## Signal-first Eclipse recommendation

For low-noise Eclipse maintainability warnings, use
[`eclipse-cleanups-recommended.xml`](src/it/broad-complementary/eclipse-cleanups-recommended.xml):
it enables assignment extraction, needless nesting reduction, and collection `addAll` conversion.
For cosmetic preferences, explicitly select the separate
[`eclipse-cleanups-aesthetics.xml`](src/it/broad-complementary/eclipse-cleanups-aesthetics.xml).
It enables array-initializer simplification and redundant-modifier cleanup only when selected;
additional `final`, type-inference, parentheses and formatting preferences are present as
individually switchable settings, initially `false`. No profile is loaded automatically:
`staticAnalysis.eclipseEnabled` defaults to `false`.
The broader 13-option modernization profile stays available without aesthetic warnings.
Sonar Way still contains its own versioned rules, including `java:S1124` and
`java:S1155`; those are not duplicated by Eclipse's aesthetic profile.
Our [rule-value review](docs/eclipse-rule-value-review.md) ranks the current picks,
the next eight substantive candidates and the trivial/style-only options we would
usually omit. Neither profile changes source code automatically.

## Opt-in high-signal Eclipse cleanup

For a substantive Eclipse diagnostic not included in the versioned Sonar Way
profile, see [non-static nested-class review](docs/eclipse-high-signal-comparison.md)
and the [high-signal Eclipse XML profile](src/it/high-signal-eclipse/eclipse-cleanups-high-signal.xml).
It reports an inner class that needlessly retains its enclosing instance.
When Sonar `S2694` is explicitly enabled, the same class declaration is
reported only once after exact-range matching. Regex precompilation remains
an experimental option until auxiliary edits can be attributed precisely.

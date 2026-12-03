# Complementary Eclipse cleanup warnings

## Goal

Provide both standalone Sonar warnings and nonredundant Eclipse Java Development Tools (JDT) cleanup warnings in one Maven build. Check mode must not modify sources, create commits, require a network connection for analysis, or open pull requests.

The existing projects are [refactoring-cleanup-action](https://github.com/nbauma109/refactoring-cleanup-action) and [refactoring-cli](https://github.com/nbauma109/refactoring-cli). The action currently uses an Eclipse installation and a Java 25 runtime in Docker, with a virtual display on Linux. The CLI uses workspace projects, linked sources, JDT cleanup registry, refactoring validation and TextEdit objects. Reuse the cleanup engine rather than recreating Eclipse transformations. A direct JDT Core dependency alone does not provide the full JDT UI cleanup registry.

## Embedded engine compatibility

The development plugin `0.1.1-SNAPSHOT` now bundles JDT Core
`3.47.0` and JDT Core Manipulation `1.21.0`. This pairing was
chosen because the newer manipulation `1.25.0` requires Java 21 bytecode,
while Maven plugin consumers still run Java 17. A standalone Maven
probe demonstrated that the genuine
`VariableDeclarationFixCore.VariableDeclarationFinder` can identify a
private-field finality edit without any Eclipse workbench. Calling
`createChange()` is not workspace-free, so the embedded engine extracts
the cleanup visitor's findings instead of applying the resulting change.

The embedded mode implements these cleanups:

| Profile settings | JDT visitor | Without a profile |
| --- | --- | --- |
| `cleanup.make_variable_declarations_final` and `cleanup.make_private_fields_final` | `VariableDeclarationFixCore.VariableDeclarationFinder` | enabled |
| `cleanup.array_with_curly` | `ArrayWithCurlyFixCore.ArrayWithCurlyFinder` | disabled (aesthetic opt-in) |
| `cleanup.return_expression` | `ReturnExpressionFixCore.ReturnExpressionFinder` | disabled (opt-in) |
| `cleanup.do_while_rather_than_while` | `DoWhileRatherThanWhileFixCore.DoWhileRatherThanWhileFinder` | disabled (opt-in) |
| `cleanup.one_if_rather_than_duplicate_blocks_that_fall_through` | `OneIfRatherThanDuplicateBlocksThatFallThroughFixCore.OneIfRatherThanDuplicateBlocksThatFallThroughFinder` | disabled (opt-in) |
| `cleanup.invert_equals` | `InvertEqualsFixCore.InvertEqualsFinder` | disabled (opt-in) |

The array cleanup reports a declaration or field whose `new T[] {...}` creation
can be written as the initializer alone. As in Eclipse, it also reports
zero-length creations such as `new int[0]` (written `{}`), and leaves `var`
declarations, assignments, arguments, returned values and creations whose array
type differs from the declared type unchanged. SonarCloud's newer rule `S9439`,
which the pinned SonarJava 8.6.0.37351 does not contain, covers the creations with
an explicit initializer. On [Procyon](https://github.com/nbauma109/procyon) at
`d7658621`, the JDT visitor reported all 48 SonarCloud `S9439` findings on the
same file and line, plus 30 zero-length creations that `S9439` did not report.

### Embedded rewrite cleanups

The last four finders produce rewrite operations that do not expose their nodes.
Each operation is applied to its own in-memory `CompilationUnitRewrite`, and the
resulting text edit gives the reported range. Nothing is written to the sources.

| Cleanup | Reported | Limits |
| --- | --- | --- |
| `cleanup.return_expression` | A local variable declared or assigned immediately before it is returned | One finding per block in a run, as in a single Eclipse pass |
| `cleanup.do_while_rather_than_while` | A `while` loop whose condition is known to be true on entry, including `while (true)` | See the parentheses limitation below |
| `cleanup.one_if_rather_than_duplicate_blocks_that_fall_through` | Successive `if` statements without `else` whose identical blocks return, throw, break or continue | |
| `cleanup.invert_equals` | `equals` or `equalsIgnoreCase` with a constant, enum constant, `this` or string concatenation as argument | Inverting changes behavior if the receiver is `null` |

JDT Core Manipulation 1.21.0 loops forever in the do-while finder when it traces
the value of a condition through code that reads a variable in parentheses, such
as `(index) + 1`. A loop with a non-constant condition is therefore not examined
when its enclosing member contains a parenthesized variable.

On Procyon at `4826ad2e`, with source level 8 and only JUnit on the classpath,
the four cleanups reported:

| Cleanup | Findings (files) | SonarCloud comparison |
| --- | --- | --- |
| `cleanup.return_expression` | 36 (25) | The only open `S1488` finding is matched on the same line. Of the 35 others, 23 are an assignment followed by a return and 12 are annotated declarations |
| `cleanup.do_while_rather_than_while` | 24 (12) | No equivalent rule identified |
| `cleanup.one_if_rather_than_duplicate_blocks_that_fall_through` | 66 (44) | None of the 76 open `S1871` findings is on the same file and line |
| `cleanup.invert_equals` | 11 (5) | `S1132` is not active in the project's quality profile, so there is nothing to compare |

These counts have not been compared with a real Eclipse run.

With the default `prefer-sonar` duplicate policy, a `return_expression` finding
is suppressed when an active `S1488` reports the initializer of the same
declaration, so that declaration is warned about once. Assignments, annotated
declarations and every finding without a matching Sonar report remain. No
duplicate suppression is configured for the other three cleanups.

The Maven goal and the Gradle `staticAnalysis` task use the embedded engine for
production sources whenever no Eclipse executable is configured. The Gradle
`staticAnalysisTests` task also applies it to test sources.
The original external CLI remains necessary for broader cleanup profiles.
Unsupported enabled options in an embedded profile fail validation.
Neither engine modifies Java sources.

The embedded dependencies are Eclipse Public License 2.0 components.
Check the complete transitive dependency inventory and upstream secondary
license notices before publishing a combined GPL-3.0-only artifact.

## Initial option inventory

[eclipse-cleanup-catalog.csv](eclipse-cleanup-catalog.csv) inventories 147 input options declared in the action. The example profile is the existing [jd-core-v0 workflow](https://github.com/nbauma109/jd-core-v0/blob/master/.github/workflows/refactor.yml), with the actual true/false settings when present. This is an initial triage, not an exhaustive equivalence test. Categories: SONAR_OVERLAP means a known candidate for duplicate or partial coverage; ECLIPSE_CANDIDATE means potentially complementary, not proven unique; ECLIPSE_AESTHETIC means a verified complementary but cosmetic cleanup selected only in the opt-in aesthetics profile; STYLE_POLICY means a preference exposed as an initially disabled aesthetic option or left to the configured formatter/Checkstyle; REVIEW means we have not established coverage. Options can be parent switches, subordinate choices or mutually exclusive settings, not one warning each.

Sonar candidates are compared with the pinned SonarJava 8.6.0.37351 metadata, not an assumed current cloud profile. Rule IDs in the mapping are deliberately separate from runtime activation. Do not suppress Eclipse findings simply because a Sonar rule exists.

## Architecture

1. Run Sonar locally once with the selected rules, collecting rule IDs and source locations before rendering warnings.
2. Load existing Eclipse exported cleanup XML with the exact Maven source level, source roots, encoding and compilation classpath. Derive complementary settings without modifying the original profile.
3. For the initial private-field finality cleanup, run the bundled Eclipse JDT Core and Core Manipulation visitor in the Maven process, without an Eclipse distribution or workspace. The embedded mode uses the compiled production classpath, returns only diagnostics and never edits source. For other workspace-backed cleanups, retain the existing optional external Eclipse process and its isolated workspace; it is selected only when an executable is configured.
4. Add a report-only mode to the CLI: after creating and validating each Change, inspect its effective TextEdits against original source. Record cleanup option/module, source path, original line/column or range, description and proposed edit. Do not invoke change.perform or write through linked resources. Audit any fallbacks (including the instanceof fallback) for write operations. Use copies for any transformations that cannot safely be previewed. Failed or skipped cleanups must be diagnosable, not silently reported as a clean result.
5. Merge warnings using stable identifiers and deterministic sorting. Keep the existing Maven failure policy explicit. No GitHub action, Docker daemon or external server is required by the eventual user-facing Maven goal; the current Eclipse distribution may still need a platform-specific runtime and display until a truly headless route is verified.

## Duplicate policy

Prefer Sonar for a proven equivalent finding when its rule is active, supports the relevant source scope, and reports the same underlying problem. If equivalence is verified for the full cleanup, it may be pruned at configuration time for performance. Otherwise compare findings using normalized original source file, overlapping edit/report ranges (including multiple related ranges where available) and the explicit rule mapping. For example S1128 is the proposed equivalent for unused imports; S1905 for redundant casts; S1604 for anonymous-class-to-lambda. A matching rule key alone or a shared line alone is insufficient for partial overlaps. Preserve Eclipse coverage when an overlapping Sonar rule is disabled, unavailable, fails to report or covers a different case. Do not enable a known server-only rule solely for deduplication. Never hide unrelated findings.

Group related text edits into one issue per cleanup opportunity rather than one warning per edit. Keep the cleanup option ID distinct from a cleanup module that may serve multiple options. When needed, isolate option groups with prerequisite flags or produce a conservative module-level diagnostic until the option can be attributed. Do not claim per-option coverage without tests. Evaluate against original source rather than sequentially rewritten files.

## Implemented opt-in configuration

```xml
<configuration>
    <profile>sonar-way</profile>
    <failOnViolation>false</failOnViolation>
    <eclipseEnabled>true</eclipseEnabled>
    <eclipseExecutable>/path/to/eclipse/executable</eclipseExecutable>
    <eclipseCleanupProfile>${project.basedir}/eclipse-cleanups.xml</eclipseCleanupProfile>
    <eclipseDuplicatePolicy>prefer-sonar</eclipseDuplicatePolicy>
</configuration>
```

The existing goal now supports this opt-in configuration. Keep warning output distinct, for example `[java:S1128]` and `[eclipse:cleanup.pull_up_assignment]`, with original file and line. Consider a neutral artifact name only after the combined feature works.

## Acceptance tests

- Both engines report a genuine overlapping unused import; only the Sonar warning reaches the console.
- Disable S1128 and verify the Eclipse warning remains.
- Verify a source-located Eclipse-only cleanup against a fixture and confirm it is not flagged by the chosen Sonar profile.
- Test partial overlaps and unrelated warnings on the same line.
- Assert exact source bytes and repository status are unchanged after check mode, including fallback transformations.
- Validate profile parent/subordinate options, source level, Maven dependency classpath and separate analyzer runtime.
- Validate no false clean output on engine failure, invalid profile or unresolved classpath.
- Verify repeated Maven offline runs with all required artifacts and runtime cached; measure execution cost.
- Keep the existing Sonar-only tests green. Add representative positive and negative cleanup fixtures before replacing the GitHub pull-request workflow.

## Implementation order

First extend refactoring-cli with a tested, structured report-only mode. Then integrate its pinned runtime through a Maven adapter and implement the overlap policy. Next validate the option catalog and select the complementary default profile. Keep the current pull-request action intact until the new path has passed tests.

## References

- [Action inputs](https://github.com/nbauma109/refactoring-cleanup-action/blob/master/action.yml)
- [Action runtime](https://github.com/nbauma109/refactoring-cleanup-action/blob/master/Dockerfile)
- [Existing CleanupRunner](https://github.com/nbauma109/refactoring-cli/blob/master/src/main/java/io/github/nbauma109/refactoring/cli/CleanupRunner.java)
- [Pinned Sonar rule metadata](https://github.com/SonarSource/sonar-java/tree/8.6.0.37351/sonar-java-plugin/src/main/resources/org/sonar/l10n/java/rules/java)

## GPLv3 project licensing

The Maven plugin is now published as GNU GPL version 3 only. Our separately maintained refactoring CLI is also GPLv3, which can simplify reuse of our original CLI implementation. Eclipse Public License 2.0 is not automatically GPLv3-compatible: verify the particular Eclipse components' secondary-license notices and other distribution terms before any direct linking or bundling. The isolated process architecture remains the default pending that review.

## Current implementation status

The integration is implemented in [EclipseCleanupRunner.java](../src/main/java/io/github/nbauma109/staticanalysis/EclipseCleanupRunner.java). It requires a separately installed Eclipse executable with the updated `refactoring-cli` plugin that understands `--report` and `--source-root`. The adapter passes only Maven production source roots and the resolved compilation classpath, launches the application in a separate process, refuses missing or malformed reports, and emits Eclipse warnings. On Linux without a graphical display, use a launcher wrapper with `xvfb-run`.

The duplicate policy checks exact cleanup identifiers for unused imports (`cleanup.remove_unused_imports` / `java:S1128`), unnecessary casts (`cleanup.remove_unnecessary_casts` / `java:S1905`), unused local variables (`cleanup.remove_unused_local_variables` / `java:S1481`), missing override annotations (`cleanup.add_missing_override_annotations` / `java:S1161`), and try-with-resources (`cleanup.try_with_resource` / `java:S2093`). A finding is suppressed only when the corresponding Sonar issue actually exists in the same file and the Eclipse edit refers to that source opportunity. For insertion edits, the matcher verifies the target method signature; for try-with-resources, it checks the reported `try` token. Other matches require source-range overlap. The remaining overlap mappings in the CSV are proposed candidates, not active suppression rules. The test script supplies a deterministic stub Eclipse report to exercise the Maven adapter without requiring an Eclipse installation on Java 17/21 agents. The actual `refactoring-cli` GitHub workflow uses an Eclipse Java 25 distribution and independently verifies report-only execution and source immutability. A separate combined real-engine integration workflow verifies actual Sonar and Eclipse findings for unused imports, missing override annotations, and try-with-resources.

The Eclipse CLI does not yet safely preview its custom `cleanup.instanceof` fallback, so report-only mode rejects profiles that enable it. It reports exact cleanup option identifiers where the option-to-step and text-edit attribution is unambiguous; otherwise it falls back to the cleanup module class. The remaining ambiguous cases require further work before claiming complete Eclipse coverage.

The refactoring CLI now emits a concrete `cleanup.*` option identifier when exactly one enabled option controls a module's declared cleanup steps. The importer applies conservative duplicate suppression to five explicitly mapped cleanup option keys. Missing override insertion edits are matched to the specific method signature, while try-with-resources rewrites must contain the Sonar-reported try keyword. Other findings use overlapping source ranges. Ambiguous module-level diagnostics remain visible rather than being hidden by a related Sonar rule. The report may include a separate `module` key for provenance.

### Verified source-range matching

The Maven integration suite uses a compiled Java fixture with genuine Sonar findings for S1128, S1481 and S1905 and a deterministic Eclipse diagnostic mock. It verifies all three positive mappings, disabled-rule fallback, unrelated edits on the same line, and the opt-out policy. This establishes the matching behavior but does not yet establish full detection equivalence between those Eclipse cleanups and their Sonar counterparts. Real Eclipse end-to-end comparisons remain necessary before broadening the approved mappings.

## Combined real-engine duplicate regression

The [real Eclipse integration workflow](../.github/workflows/real-eclipse-integration.yml) builds the Maven plugin, installs the pinned Java 25 Eclipse distribution and a pinned GPLv3 refactoring CLI, then analyzes one compiled Java fixture using both engines in the same Maven goal. It asserts that `S1128`, `S1161` and `S2093` each produce exactly one Sonar warning and zero duplicate Eclipse warnings, including the same original source range. It also reruns with deduplication disabled and demands one Sonar plus one Eclipse warning for every issue, proving that the missing duplicate in the default mode was intentionally suppressed. A third run with only the unused-import Sonar rule enabled demands exactly one Eclipse fallback warning for each of the other two cleanups. Source bytes must remain unchanged.

Missing `@Override` cleanup requires both `cleanup.add_missing_annotations` and `cleanup.add_missing_override_annotations` enabled. Eclipse's try-with-resources conversion is narrower than Sonar's rule: the reproducible fixture uses `java.io.Closeable`, not merely `AutoCloseable`. Eclipse can generate multiple text edits for a single try-with-resources conversion; the CLI groups those refactoring edits into one diagnostic opportunity before the plugin filters by the matching Sonar issue. These are targeted verified overlaps, not a guarantee of identical detection on all Java programs.

## Gradle real-engine duplicate regression

The [same real-engine integration workflow](../.github/workflows/real-eclipse-integration.yml) also executes the Gradle adapter against the same compiled Java fixture, Eclipse distribution and cleanup profile. Gradle resolves the plugin through an included build rather than Maven. The assertions verify three mappings (S1128, S1161 and S2093): with deduplication active, each problem produces one Sonar warning and no Eclipse warning; with it disabled, both engines emit one warning; when the matching Sonar rule is inactive, Eclipse's warning is retained. Original sources must remain byte-for-byte unchanged. The Gradle fixture is at [src/it/real-eclipse/build.gradle](../src/it/real-eclipse/build.gradle).

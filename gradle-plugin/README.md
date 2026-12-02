# Static Analysis Gradle Plugin

The Gradle adapter uses the same Java rule discovery, pinned offline SonarJava analyzer and
Eclipse cleanup diagnostic importer as the Maven plugin. Its own Gradle plugin identifier is
`io.github.nbauma109.static-analysis`. The implementation shares the neutral Java analyzer
sources with the Maven artifact; it does not invoke Maven or start a SonarQube server.

## Development

Requires Gradle 9.9.2 and Java 17 or newer:

```sh
gradle -p gradle-plugin build
gradle -p gradle-plugin publishToMavenLocal
```

The separate Gradle plugin artifact is
`io.github.nbauma109:static-analysis-gradle-plugin`. Its version is read from the root Maven project descriptor, so the two plugins always use the same release and snapshot version.

For the first coordinated release (0.1.5), use the following repositories in a Java project's `settings.gradle` once the artifacts are published. For local development, use the exact snapshot version from the root `pom.xml` instead:

```groovy
pluginManagement {
    repositories {
        mavenLocal() // Local development only; omit for published releases.
        mavenCentral()
        gradlePluginPortal()
    }
}
```

Then configure `build.gradle`:

```groovy
plugins {
    id 'java'
    id 'io.github.nbauma109.static-analysis' version '0.1.5'
}

repositories {
    mavenCentral()
}

staticAnalysis {
    profile = 'priority'
    failOnViolation = false
    cognitiveComplexityThreshold = 15
    enabledRules = ''
    disabledRules = ''
}
```

Run `gradle staticAnalysis`. The task is also attached to the Java project's `check`
lifecycle and runs after `classes`. For additional analysis, set
`profile = 'sonar-way'` (395 standard and reviewed symbolic checks). To use only
the standard 392-rule baseline, select `profile = 'sonar-way-standard'`. To opt into
all three native beta design rules in addition to Sonar Way, select
`profile = 'sonar-way-beta'` (398 native production rules). Beta rules are off
by default and follow `failOnViolation`; use `false` for advisory review. For explicit
rules, set `profile = 'none'` and
`enabledRules = 'java:S3776,java:S100'`. The `ruleParameters` property accepts
a nested map of case-sensitive upstream parameter names.

Eclipse cleanup support is also opt-in. Without `eclipseExecutable`, the bundled JDT engine
runs inside Gradle on production sources (`staticAnalysis`) and test sources
(`staticAnalysisTests`). No Eclipse installation is needed:

```groovy
staticAnalysis {
    eclipseEnabled = true
    // Optional; without a profile only private-field finality is checked.
    eclipseCleanupProfile = file('eclipse-cleanups.xml')
}
```

The embedded engine accepts the settings listed in the
[integration guide](../docs/eclipse-cleanup-integration.md#embedded-engine-compatibility)
and rejects any other enabled setting. For broader profiles, configure the external runtime:

```groovy
staticAnalysis {
    eclipseEnabled = true
    eclipseExecutable = file('/path/to/eclipse/eclipse')
    eclipseCleanupProfile = file('eclipse-cleanups.xml')
    eclipseDuplicatePolicy = 'prefer-sonar'
    eclipseTimeoutSeconds = 600
}
```

The Eclipse runtime must contain the updated separate `refactoring-cli` plugin. On headless
Linux, provide a launcher executable wrapping Eclipse with `xvfb-run`.

This plugin is distributed via Maven Central, including its Gradle plugin marker, rather than the Gradle Plugin Portal. The shared analysis code is currently compiled into both plugin
artifacts, allowing a minimal change to the existing Maven build. See the [coordinated release procedure](../docs/maven-central-release.md) for publication and validation.

All original source code is GPL-3.0-only; see the root [LICENSE](../LICENSE) and
[third-party notices](../THIRD_PARTY_NOTICES.md).

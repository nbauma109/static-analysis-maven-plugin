#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/.."
export STATIC_ANALYSIS_STAGING_REPOSITORY="$(pwd)/gradle-plugin/build/central-staging"
export STATIC_ANALYSIS_VERSION="$(python3 scripts/gradle-release-bundle.py --print-version)"
fixture="$(mktemp -d)"
trap 'rm -rf "$fixture"' EXIT
mkdir -p "$fixture/src/main/java/example"
cat > "$fixture/settings.gradle" <<'GRADLE'
pluginManagement {
    repositories {
        maven {
            url = uri(System.getenv('STATIC_ANALYSIS_STAGING_REPOSITORY'))
            content {
                includeGroup('io.github.nbauma109')
                includeGroup('io.github.nbauma109.static-analysis')
            }
        }
        mavenCentral()
    }
}
rootProject.name = 'published-plugin-consumer'
GRADLE

cat > "$fixture/build.gradle" <<GRADLE
plugins {
    id 'java'
    id 'io.github.nbauma109.static-analysis' version '$STATIC_ANALYSIS_VERSION'
}
repositories {
    mavenCentral()
}
staticAnalysis {
    profile = 'none'
    enabledRules = 'java:S1128'
    failOnViolation = false
}
GRADLE

cat > "$fixture/src/main/java/example/Example.java" <<'JAVA'
package example;

import java.util.List;

public class Example {
}
JAVA

gradle --no-daemon --console=plain -p "$fixture" staticAnalysis 2>&1 | tee "$fixture/analysis.log"
grep -F '[java:S1128]' "$fixture/analysis.log"

cat > "$fixture/procyon.init.gradle" <<'GRADLE'
initscript {
    repositories {
        maven {
            url = uri(System.getenv('STATIC_ANALYSIS_STAGING_REPOSITORY'))
            content {
                includeGroup('io.github.nbauma109')
            }
        }
        mavenCentral()
    }
    dependencies {
        classpath "io.github.nbauma109:static-analysis-gradle-plugin:${System.getenv('STATIC_ANALYSIS_VERSION')}"
    }
}
gradle.beforeProject { project ->
    if (project != project.rootProject) {
        project.pluginManager.withPlugin('java') {
            project.pluginManager.apply(io.github.nbauma109.staticanalysis.StaticAnalysisGradlePlugin)
            def analysis = project.extensions.getByName('staticAnalysis')
            analysis.setProfile('sonar-way')
            analysis.setFailOnViolation(false)
        }
    }
}
GRADLE

cd procyon-consumer
./gradlew --no-daemon --console=plain --max-workers=2 --no-parallel \
    '-Dorg.gradle.jvmargs=-Xmx4g -XX:MaxMetaspaceSize=1g -XX:+ExitOnOutOfMemoryError' \
    --init-script "$fixture/procyon.init.gradle" staticAnalysis staticAnalysisTests \
    2>&1 | tee "$fixture/procyon.log"
for module in Procyon.Core Procyon.Reflection Procyon.Expressions Procyon.CompilerTools Procyon.Decompiler; do
    grep -Ex "> Task :$module:staticAnalysis" "$fixture/procyon.log"
    grep -Ex "> Task :$module:staticAnalysisTests" "$fixture/procyon.log"
done

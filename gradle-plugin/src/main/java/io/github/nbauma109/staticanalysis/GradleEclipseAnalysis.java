// Additional GPLv3 section 7 permission for Eclipse JDT linking:
// See ECLIPSE-JDT-LINKING-EXCEPTION.md in the distribution.
package io.github.nbauma109.staticanalysis;

import java.io.File;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.gradle.api.Project;
import org.gradle.api.tasks.SourceSet;
import org.gradle.api.tasks.compile.JavaCompile;
import org.sonarsource.sonarlint.core.analysis.api.Issue;

/**
 * Applies the bundled JDT cleanup engine to a Gradle source set.
 */
final class GradleEclipseAnalysis {

    private GradleEclipseAnalysis() {
    }

    static EclipseCleanupRunner.Result embedded(Project project, SourceSet sourceSet,
            StaticAnalysisExtension extension, List<Issue> sonarIssues) throws IOException {
        Path base = project.getProjectDir().toPath().toAbsolutePath().normalize();
        SourceAnalysisScope scope = new SourceAnalysisScope(base,
                project.getLayout().getBuildDirectory().get().getAsFile().toPath());
        List<String> sources = new ArrayList<>();
        for (File directory : sourceSet.getAllJava().getSrcDirs()) {
            sources.add(directory.toPath().toAbsolutePath().normalize().toString());
        }
        List<String> roots = scope.sourceRoots(sources);
        if (roots.isEmpty()) {
            return new EclipseCleanupRunner.Result(List.of(), 0);
        }
        // The source set's include and exclude patterns apply to its files, not its directories.
        Set<Path> selected = new HashSet<>();
        for (File file : sourceSet.getAllJava().getFiles()) {
            selected.add(file.toPath().toAbsolutePath().normalize());
        }
        Set<String> classpath = new LinkedHashSet<>();
        addExisting(classpath, sourceSet.getOutput().getClassesDirs().getFiles());
        addExisting(classpath, sourceSet.getCompileClasspath().getFiles());
        JavaCompile compiler = (JavaCompile) project.getTasks()
                .getByName(sourceSet.getCompileJavaTaskName());
        Charset encoding = Optional.ofNullable(compiler.getOptions().getEncoding())
                .map(Charset::forName)
                .orElse(StandardCharsets.UTF_8);
        File profile = extension.getEclipseCleanupProfile();
        project.getLogger().lifecycle("Running embedded Eclipse JDT cleanup analysis without an IDE.");
        EclipseCleanupRunner.Result result = scope.retainFindings(EmbeddedEclipseCleanupRunner.run(base,
                new EmbeddedEclipseCleanupRunner.Sources(roots, selected::contains),
                List.copyOf(classpath), GradleSourceVersion.release(project, sourceSet), encoding,
                profile == null ? null : profile.toPath(), extension.getEclipseDuplicatePolicy()));
        return EclipseDuplicateFilter.apply(result, extension.getEclipseDuplicatePolicy(),
                sonarIssues, base, encoding);
    }

    static void report(Project project, EclipseCleanupRunner.Result result) {
        for (EclipseCleanupRunner.Diagnostic finding : result.findings()) {
            project.getLogger().warn(finding.file() + ":" + finding.line() + ":" + finding.column()
                    + " [eclipse:" + finding.cleanup() + "] " + finding.message());
        }
        project.getLogger().lifecycle(
                "Eclipse cleanup analysis: " + result.findings().size() + " violation(s).");
        project.getLogger().lifecycle(
                "Duplicate Eclipse findings suppressed: " + result.suppressed() + ".");
    }

    private static void addExisting(Set<String> classpath, Iterable<File> files) {
        for (File file : files) {
            if (Files.exists(file.toPath())) {
                classpath.add(file.getAbsolutePath());
            }
        }
    }
}

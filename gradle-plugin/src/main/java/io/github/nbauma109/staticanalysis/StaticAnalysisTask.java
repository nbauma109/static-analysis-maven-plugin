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
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.SourceSet;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;
import org.sonarsource.sonarlint.core.analysis.api.ActiveRule;
import org.sonarsource.sonarlint.core.analysis.api.AnalysisConfiguration;
import org.sonarsource.sonarlint.core.analysis.api.ClientInputFile;
import org.sonarsource.sonarlint.core.analysis.api.Issue;
import org.sonarsource.sonarlint.core.commons.api.TextRange;

/**
 * Analyses compiled production Java code using the shared standalone analyzer.
 */
@DisableCachingByDefault(because = "Reports build diagnostics and may invoke an external Eclipse process.")
public abstract class StaticAnalysisTask extends DefaultTask {

    private StaticAnalysisExtension extension;
    private SourceSet sourceSet;
    private Configuration analyzerConfiguration;
    private Configuration symbolicAnalyzerConfiguration;

    @Internal
    public StaticAnalysisExtension getAnalysisExtension() {
        return extension;
    }

    public void setAnalysisExtension(StaticAnalysisExtension extension) {
        this.extension = extension;
    }

    @Internal
    public SourceSet getSourceSet() {
        return sourceSet;
    }

    public void setSourceSet(SourceSet sourceSet) {
        this.sourceSet = sourceSet;
    }

    @Internal
    public Configuration getAnalyzerConfiguration() {
        return analyzerConfiguration;
    }

    public void setAnalyzerConfiguration(Configuration analyzerConfiguration) {
        this.analyzerConfiguration = analyzerConfiguration;
    }

    @Internal
    public Configuration getSymbolicAnalyzerConfiguration() {
        return symbolicAnalyzerConfiguration;
    }

    public void setSymbolicAnalyzerConfiguration(Configuration symbolicAnalyzerConfiguration) {
        this.symbolicAnalyzerConfiguration = symbolicAnalyzerConfiguration;
    }

    @TaskAction
    public void analyse() {
        if (extension.isSkip()) {
            getLogger().lifecycle("Skipping static analysis.");
            return;
        }
        if (extension.getCognitiveComplexityThreshold() < 0) {
            throw new GradleException("Cognitive complexity threshold must not be negative.");
        }
        Path project = getProject().getProjectDir().toPath().toAbsolutePath().normalize();
        Path work = getProject().getLayout().getBuildDirectory().get().getAsFile().toPath()
                .resolve("static-analysis").toAbsolutePath().normalize();
        try {
            List<JavaSourceFile> files = collectSources(project);
            if (files.isEmpty()) {
                getLogger().lifecycle("No Java production sources to analyze.");
                return;
            }
            List<Issue> sonar = runSonar(project, work, files);
            EclipseCleanupRunner.Result eclipse = runEclipse(project, work, sonar);
            List<SupplementalAnalyzer.Finding> supplemental = runSupplemental(project, files, sonar);
            List<SupplementalAnalyzer.Finding> distinct = EclipseDuplicateFilter
                    .withoutFieldFinalityDuplicates(supplemental, eclipse.findings());
            if (distinct.size() < supplemental.size()) {
                getLogger().lifecycle("Equivalent private-field findings provided by Eclipse: "
                        + (supplemental.size() - distinct.size()) + ".");
            }
            supplemental = distinct;
            report(sonar, eclipse);
            GradleSupplementalAnalysis.report(getLogger(), supplemental);
            int violations = sonar.size() + eclipse.findings().size() + supplemental.size();
            if (extension.isFailOnViolation() && violations > 0) {
                throw new GradleException("Static analysis found " + violations + " violation(s).");
            }
        } catch (IOException | IllegalArgumentException exception) {
            throw new GradleException("Local static analysis failed: " + exception.getMessage(), exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new GradleException("Eclipse cleanup analysis was interrupted.", exception);
        }
    }

    private SourceAnalysisScope sourceScope(Path project) {
        return new SourceAnalysisScope(project,
                getProject().getLayout().getBuildDirectory().get().getAsFile().toPath());
    }

    private List<JavaSourceFile> collectSources(Path project) throws IOException {
        SourceAnalysisScope scope = sourceScope(project);
        Charset charset = StandardCharsets.UTF_8;
        List<JavaSourceFile> result = new ArrayList<>();
        List<File> candidates = sourceSet.getAllJava().getFiles().stream()
                .filter(file -> file.getName().endsWith(".java"))
                .sorted(Comparator.comparing(File::getAbsolutePath))
                .toList();
        for (File candidate : candidates) {
            Path sourceFile = candidate.toPath().toAbsolutePath().normalize();
            if (!scope.includes(sourceFile)) {
                continue;
            }
            if (!sourceFile.startsWith(project)) {
                throw new IOException("A Java source file is outside the project directory: " + sourceFile);
            }
            if (Files.isRegularFile(sourceFile)) {
                result.add(new JavaSourceFile(project, sourceFile, charset));
            }
        }
        return result;
    }

    private List<Issue> runSonar(Path project, Path work, List<JavaSourceFile> files)
            throws IOException {
        Path analyzer = analyzerConfiguration.getSingleFile().toPath();
        boolean useSymbolicAnalyzer = "reliability".equals(extension.getProfile())
                || "sonar-way".equals(extension.getProfile())
                || "sonar-way-reliability".equals(extension.getProfile())
                || "sonar-way-beta".equals(extension.getProfile());
        Path symbolicAnalyzer = null;
        RuleCatalog catalog;
        if (useSymbolicAnalyzer) {
            symbolicAnalyzer = symbolicAnalyzerConfiguration.getSingleFile().toPath();
            catalog = RuleCatalog.load(analyzer, symbolicAnalyzer);
        } else {
            catalog = RuleCatalog.load(analyzer);
        }
        List<RuleParameters> overrides = new ArrayList<>();
        for (Map.Entry<String, Map<String, String>> entry : extension.getRuleParameters().entrySet()) {
            RuleParameters parameter = new RuleParameters();
            parameter.setKey(entry.getKey());
            parameter.setProperties(entry.getValue());
            overrides.add(parameter);
        }
        List<ActiveRule> active = catalog.select(extension.getProfile(), extension.getEnabledRules(),
                extension.getDisabledRules(), extension.getCognitiveComplexityThreshold(), overrides);
        if (active.isEmpty()) {
            getLogger().lifecycle("No local Sonar rules selected.");
            return List.of();
        }
        AnalysisConfiguration configuration = AnalysisConfiguration.builder()
                .setBaseDir(project)
                .addInputFiles(files)
                .putAllExtraProperties(analysisProperties())
                .addActiveRules(active)
                .build();
        getLogger().lifecycle("Activated " + active.size() + " local Java rule(s).");
        if (useSymbolicAnalyzer) {
            return new StandaloneAnalyzer(analyzer, symbolicAnalyzer, work.resolve("sonar"),
                    new GradleLogOutput(getLogger())).analyze(configuration);
        }
        return new StandaloneAnalyzer(analyzer, work.resolve("sonar"),
                new GradleLogOutput(getLogger())).analyze(configuration);
    }

    private List<SupplementalAnalyzer.Finding> runSupplemental(Path project,
            List<JavaSourceFile> files, List<Issue> sonar) throws IOException {
        Set<String> selected = RuleCatalog.supplementalRules(extension.getProfile(),
                extension.getEnabledRules(), extension.getDisabledRules());
        List<Path> paths = new ArrayList<>();
        for (JavaSourceFile file : files) {
            paths.add(Path.of(file.getPath()));
        }
        List<SupplementalAnalyzer.Finding> findings = GradleSupplementalAnalysis.analyze(
                getProject(), sourceSet, project, paths, selected);
        List<String> reported = new ArrayList<>();
        for (Issue issue : sonar) {
            reported.add(location(issue) + ":" + issue.getRuleKey());
        }
        return SupplementalAnalyzer.withoutNativeDuplicates(findings, reported);
    }

    private Map<String, String> analysisProperties() throws IOException {
        Map<String, String> properties = new TreeMap<>();
        List<String> binaries = paths(sourceSet.getOutput().getClassesDirs().getFiles(), true);
        if (binaries.isEmpty()) {
            throw new IOException("Compiled Java classes are missing. Run the Gradle classes task first.");
        }
        properties.put("sonar.java.binaries", String.join(",", binaries));
        List<String> libraries = paths(sourceSet.getCompileClasspath().getFiles(), false);
        libraries.removeAll(binaries);
        if (!libraries.isEmpty()) {
            properties.put("sonar.java.libraries", String.join(",", libraries));
        }
        properties.put("sonar.java.source", GradleSourceVersion.release(getProject(), sourceSet));
        return properties;
    }

    private static List<String> paths(Iterable<File> files, boolean directoriesOnly) {
        List<String> result = new ArrayList<>();
        for (File file : files) {
            Path path = file.toPath().toAbsolutePath().normalize();
            if (Files.exists(path) && (!directoriesOnly || Files.isDirectory(path))) {
                result.add(path.toString());
            }
        }
        result.sort(String::compareTo);
        return result;
    }

    private EclipseCleanupRunner.Result runEclipse(Path project, Path work, List<Issue> sonar)
            throws IOException, InterruptedException {
        if (!extension.isEclipseEnabled()) {
            return new EclipseCleanupRunner.Result(List.of(), 0);
        }
        if (extension.getEclipseExecutable() == null) {
            return GradleEclipseAnalysis.embedded(getProject(), sourceSet, extension, sonar);
        }
        if (extension.getEclipseCleanupProfile() == null) {
            throw new IOException("External Eclipse analysis requires eclipseCleanupProfile.");
        }
        if (extension.getEclipseTimeoutSeconds() <= 0) {
            throw new IOException("The Eclipse analysis timeout must be positive.");
        }
        SourceAnalysisScope scope = sourceScope(project);
        List<String> roots = scope.sourceRoots(paths(sourceSet.getJava().getSrcDirs(), true));
        if (roots.isEmpty()) {
            return new EclipseCleanupRunner.Result(List.of(), 0);
        }
        List<String> libraries = paths(sourceSet.getCompileClasspath().getFiles(), false);
        String release = analysisProperties().get("sonar.java.source");
        return scope.retainFindings(EclipseCleanupRunner.run(extension.getEclipseExecutable().toPath(),
                extension.getEclipseCleanupProfile().toPath(), project, work.resolve("eclipse"),
                release, roots, libraries, extension.getEclipseTimeoutSeconds(),
                extension.getEclipseDuplicatePolicy(), sonar, getLogger()::lifecycle));
    }

    private void report(List<Issue> sonar, EclipseCleanupRunner.Result eclipse) {
        List<Issue> sorted = new ArrayList<>(sonar);
        sorted.sort(Comparator.comparing(StaticAnalysisTask::location)
                .thenComparing(Issue::getRuleKey)
                .thenComparing(issue -> Optional.ofNullable(issue.getMessage()).orElse("")));
        for (Issue issue : sorted) {
            getLogger().warn(location(issue) + " [" + issue.getRuleKey() + "] " + issue.getMessage());
        }
        getLogger().lifecycle("Sonar analysis: " + sonar.size() + " violation(s).");
        if (extension.isEclipseEnabled()) {
            GradleEclipseAnalysis.report(getProject(), eclipse);
        }
    }

    private static String location(Issue issue) {
        String file = Optional.ofNullable(issue.getInputFile())
                .map(ClientInputFile::relativePath).orElse("<project>");
        return Optional.ofNullable(issue.getTextRange()).map(TextRange::getStartLine)
                .map(line -> file + ":" + line).orElse(file);
    }
}

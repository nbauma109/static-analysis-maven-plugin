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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.apache.maven.artifact.Artifact;
import org.apache.maven.artifact.DependencyResolutionRequiredException;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.plugins.annotations.ResolutionScope;
import org.apache.maven.project.MavenProject;
import org.sonarsource.sonarlint.core.analysis.api.ActiveRule;
import org.sonarsource.sonarlint.core.analysis.api.AnalysisConfiguration;
import org.sonarsource.sonarlint.core.analysis.api.ClientInputFile;
import org.sonarsource.sonarlint.core.analysis.api.Issue;
import org.sonarsource.sonarlint.core.commons.api.TextRange;

/**
 * Performs local Java static analysis after compilation.
 */
@Mojo(name = "check", defaultPhase = LifecyclePhase.PROCESS_TEST_CLASSES,
        requiresDependencyResolution = ResolutionScope.TEST)
public final class CheckMojo extends AbstractMojo {

    @Parameter(defaultValue = "${project}", readonly = true, required = true)
    private MavenProject project;

    @Parameter(defaultValue = "${session}", readonly = true, required = true)
    private MavenSession session;

    @Parameter(defaultValue = "${plugin.artifacts}", readonly = true, required = true)
    private List<Artifact> pluginArtifacts;

    /** Skip local analysis. */
    @Parameter(property = "staticAnalysis.skip", defaultValue = "false")
    private boolean skip;

    /** Fail the build when violations are found. */
    @Parameter(property = "staticAnalysis.failOnViolation", defaultValue = "false")
    private boolean failOnViolation;

    /** Include test sources for combined analysis instead of invoking check-tests separately. */
    @Parameter(property = "staticAnalysis.includeTests", defaultValue = "false")
    private boolean includeTests;

    /** Maximum cognitive complexity allowed for a method. */
    @Parameter(property = "staticAnalysis.cognitiveComplexityThreshold", defaultValue = "15")
    private int cognitiveComplexityThreshold;

    /** Default rule profile: priority, complexity, sonar-way, sonar-way-standard, sonar-way-beta, reliability or none. */
    @Parameter(property = "staticAnalysis.profile", defaultValue = "priority")
    private String profile;

    /** Comma-separated additional Java rule keys. */
    @Parameter(property = "staticAnalysis.enabledRules", defaultValue = "")
    private String enabledRules;

    /** Comma-separated Java rule keys to disable, taking precedence over activation. */
    @Parameter(property = "staticAnalysis.disabledRules", defaultValue = "")
    private String disabledRules;

    /** Explicit per-rule parameter overrides using exact upstream parameter names. */
    @Parameter
    private List<RuleParameters> ruleParameters;

    /** Enable bundled JDT cleanup analysis or an explicitly configured external Eclipse runner. */
    @Parameter(property = "staticAnalysis.eclipseEnabled", defaultValue = "false")
    private boolean eclipseEnabled;

    /** Optional executable or wrapper for the legacy external Eclipse application. */
    @Parameter(property = "staticAnalysis.eclipseExecutable")
    private File eclipseExecutable;

    /** Existing exported Eclipse cleanup profile. */
    @Parameter(property = "staticAnalysis.eclipseCleanupProfile")
    private File eclipseCleanupProfile;

    /** Maximum runtime for the external Eclipse cleanup process. */
    @Parameter(property = "staticAnalysis.eclipseTimeoutSeconds", defaultValue = "600")
    private long eclipseTimeoutSeconds;

    /** Duplicate handling: prefer-sonar or none. */
    @Parameter(property = "staticAnalysis.eclipseDuplicatePolicy", defaultValue = "prefer-sonar")
    private String eclipseDuplicatePolicy;

    /** Source encoding; defaults to UTF-8 when not specified by the project. */
    @Parameter(defaultValue = "${project.build.sourceEncoding}")
    private String encoding;

    /** Java source release used for analysis. */
    @Parameter(defaultValue = "${maven.compiler.release}")
    private String release;

    /** Java source level if the compiler release is not specified. */
    @Parameter(defaultValue = "${maven.compiler.source}")
    private String source;

    @Parameter(defaultValue = "${maven.compiler.testRelease}")
    private String testRelease;

    @Parameter(defaultValue = "${maven.compiler.testSource}")
    private String testSource;

    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        if (skip || "pom".equals(project.getPackaging())) {
            getLog().info("Skipping local Sonar analysis.");
            return;
        }
        if (cognitiveComplexityThreshold < 0) {
            throw new MojoExecutionException("Cognitive complexity threshold must not be negative.");
        }
        ProjectAnalysis analysis = analyzeProject();
        EclipseCleanupRunner.Result eclipse = analyzeEclipse(analysis.sonarIssues());
        List<SupplementalAnalyzer.Finding> supplementalIssues = preferEclipseFieldFinality(
                analysis.additionalIssues(), eclipse.findings());
        reportIssues(analysis.sonarIssues());
        reportSupplementalIssues(supplementalIssues);
        reportEclipseIssues(eclipse);
        int total = analysis.sonarIssues().size() + supplementalIssues.size()
                + eclipse.findings().size();
        if (shouldFailOnViolation() && total > 0) {
            if (eclipseEnabled) {
                throw new MojoFailureException("Static analysis found " + total + " violation(s).");
            }
            throw new MojoFailureException("Sonar found " + total + " violation(s).");
        }
    }


    private boolean shouldFailOnViolation() {
        return Optional.ofNullable(session)
                .map(MavenSession::getUserProperties)
                .map(properties -> properties.getProperty("staticAnalysis.failOnViolation"))
                .map(Boolean::parseBoolean)
                .orElse(failOnViolation);
    }

    private List<SupplementalAnalyzer.Finding> preferEclipseFieldFinality(
            List<SupplementalAnalyzer.Finding> supplemental,
            List<EclipseCleanupRunner.Diagnostic> eclipse) {
        if (supplemental.isEmpty() || eclipse.isEmpty()) {
            return supplemental;
        }
        Set<String> eclipseFields = new LinkedHashSet<>();
        for (EclipseCleanupRunner.Diagnostic finding : eclipse) {
            if (isPrivateFieldFinality(finding)) {
                eclipseFields.add(finding.file() + ":" + finding.line());
            }
        }
        List<SupplementalAnalyzer.Finding> retained = new ArrayList<>();
        for (SupplementalAnalyzer.Finding finding : supplemental) {
            if ("java:S9438".equals(finding.rule())
                    && eclipseFields.contains(finding.file() + ":" + finding.line())) {
                continue;
            }
            retained.add(finding);
        }
        int replaced = supplemental.size() - retained.size();
        if (replaced > 0) {
            getLog().info("Equivalent private-field findings provided by Eclipse: "
                    + replaced + ".");
        }
        return List.copyOf(retained);
    }

    private static boolean isPrivateFieldFinality(EclipseCleanupRunner.Diagnostic finding) {
        return finding.startOffset() == finding.endOffset()
                && ("VariableDeclarationCleanUpCore".equals(finding.cleanup())
                || "cleanup.make_private_fields_final".equals(finding.cleanup()));
    }

    private EclipseCleanupRunner.Result analyzeEclipse(List<Issue> sonarIssues)
            throws MojoExecutionException {
        if (!eclipseEnabled) {
            return new EclipseCleanupRunner.Result(List.of(), 0);
        }
        if (eclipseExecutable == null) {
            try {
                Path baseDirectory = project.getBasedir().toPath().toAbsolutePath().normalize();
                String javaSource = Optional.ofNullable(release).filter(value -> !value.isBlank())
                        .or(() -> Optional.ofNullable(source).filter(value -> !value.isBlank()))
                        .orElse("17");
                Charset sourceEncoding = Optional.ofNullable(encoding)
                        .filter(value -> !value.isBlank() && !value.startsWith("${"))
                        .map(Charset::forName)
                        .orElse(StandardCharsets.UTF_8);
                SourceAnalysisScope scope = sourceScope(baseDirectory);
                List<String> roots = scope.sourceRoots(project.getCompileSourceRoots());
                if (roots.isEmpty()) {
                    return new EclipseCleanupRunner.Result(List.of(), 0);
                }
                EclipseCleanupRunner.Result result = EmbeddedEclipseCleanupRunner.run(baseDirectory,
                        roots, project.getCompileClasspathElements(),
                        javaSource, sourceEncoding,
                        Optional.ofNullable(eclipseCleanupProfile).map(File::toPath).orElse(null),
                        eclipseDuplicatePolicy);
                getLog().info("Running embedded Eclipse JDT cleanup analysis without an IDE.");
                return scope.retainFindings(result);
            } catch (IOException | DependencyResolutionRequiredException | RuntimeException exception) {
                throw new MojoExecutionException("Embedded Eclipse cleanup analysis failed: "
                        + exception.getMessage(), exception);
            }
        }
        if (eclipseCleanupProfile == null) {
            throw new MojoExecutionException("External Eclipse analysis requires eclipseCleanupProfile.");
        }
        if (eclipseTimeoutSeconds <= 0) {
            throw new MojoExecutionException("The Eclipse analysis timeout must be positive.");
        }
        try {
            Path baseDirectory = project.getBasedir().toPath().toAbsolutePath().normalize();
            Path workDirectory = Path.of(project.getBuild().getDirectory(), "static-analysis", "eclipse")
                    .toAbsolutePath().normalize();
            String javaSource = Optional.ofNullable(release).filter(value -> !value.isBlank())
                    .or(() -> Optional.ofNullable(source).filter(value -> !value.isBlank()))
                    .orElse("17");
            SourceAnalysisScope scope = sourceScope(baseDirectory);
            List<String> roots = scope.sourceRoots(project.getCompileSourceRoots());
            if (roots.isEmpty()) {
                return new EclipseCleanupRunner.Result(List.of(), 0);
            }
            return scope.retainFindings(EclipseCleanupRunner.run(
                    eclipseExecutable.toPath(), eclipseCleanupProfile.toPath(),
                    baseDirectory, workDirectory, javaSource, roots,
                    project.getCompileClasspathElements(), eclipseTimeoutSeconds,
                    eclipseDuplicatePolicy, sonarIssues, getLog()::info));
        } catch (IOException | DependencyResolutionRequiredException | RuntimeException exception) {
            throw new MojoExecutionException("Eclipse cleanup analysis failed: " + exception.getMessage(), exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new MojoExecutionException("Eclipse cleanup analysis was interrupted.", exception);
        }
    }

    private void reportSupplementalIssues(List<SupplementalAnalyzer.Finding> issues) {
        List<SupplementalAnalyzer.Finding> sorted = new ArrayList<>(issues);
        sorted.sort(Comparator.comparing(SupplementalAnalyzer.Finding::file)
                .thenComparingLong(SupplementalAnalyzer.Finding::line)
                .thenComparing(SupplementalAnalyzer.Finding::rule));
        for (SupplementalAnalyzer.Finding issue : sorted) {
            getLog().warn(issue.file() + ":" + issue.line()
                    + " [" + issue.rule() + "] " + issue.message());
        }
        if (!issues.isEmpty()) {
            getLog().info("Supplemental Java analysis: " + issues.size() + " violation(s).");
        }
    }

    private void reportEclipseIssues(EclipseCleanupRunner.Result result) {
        for (EclipseCleanupRunner.Diagnostic finding : result.findings()) {
            getLog().warn(finding.file() + ":" + finding.line() + ":" + finding.column()
                    + " [eclipse:" + finding.cleanup() + "] " + finding.message());
        }
        if (eclipseEnabled) {
            getLog().info("Eclipse cleanup analysis: " + result.findings().size() + " violation(s).");
            getLog().info("Duplicate Eclipse findings suppressed: " + result.suppressed() + ".");
        }
    }

    private ProjectAnalysis analyzeProject() throws MojoExecutionException {
        try {
            Path baseDirectory = project.getBasedir().toPath().toAbsolutePath().normalize();
            List<JavaSourceFile> files = collectSources(baseDirectory);
            if (files.isEmpty()) {
                getLog().info("No Java sources to analyze.");
                return new ProjectAnalysis(List.of(), List.of());
            }
            Path binaries = Path.of(project.getBuild().getOutputDirectory()).toAbsolutePath().normalize();
            if (!Files.isDirectory(binaries)) {
                throw new MojoExecutionException("Compiled classes are missing. Run Maven compile first.");
            }
            Path workDirectory = Path.of(project.getBuild().getDirectory(), "static-analysis").toAbsolutePath();
            Path analyzer = findAnalyzer();
            boolean useSymbolicAnalyzer = "reliability".equals(profile)
                    || "sonar-way".equals(profile)
                    || "sonar-way-reliability".equals(profile)
                    || "sonar-way-beta".equals(profile);
            Path symbolicAnalyzer = null;
            RuleCatalog catalog;
            if (useSymbolicAnalyzer) {
                symbolicAnalyzer = findAnalyzer("sonar-java-symbolic-execution-plugin");
                catalog = RuleCatalog.load(analyzer, symbolicAnalyzer);
            } else {
                catalog = RuleCatalog.load(analyzer);
            }
            var activeRules = catalog.select(profile, enabledRules, disabledRules,
                    cognitiveComplexityThreshold, Optional.ofNullable(ruleParameters).orElse(List.of()));
            List<ActiveRule> testRules = catalog.selectForTests(profile, enabledRules, disabledRules,
                    cognitiveComplexityThreshold, Optional.ofNullable(ruleParameters).orElse(List.of()));
            Set<String> supplementalRules = RuleCatalog.supplementalRules(profile, enabledRules, disabledRules);
            if (activeRules.isEmpty() && testRules.isEmpty() && supplementalRules.isEmpty()) {
                getLog().info("No local Java rules selected.");
                return new ProjectAnalysis(List.of(), List.of());
            }
            Map<Integer, List<JavaSourceFile>> groups = groupByRelease(files);
            List<Issue> sonarIssues = analyzeSonar(baseDirectory, workDirectory, binaries,
                    analyzer, symbolicAnalyzer, activeRules, testRules, groups);
            Map<Integer, List<Path>> sourcePaths = new TreeMap<>();
            for (Map.Entry<Integer, List<JavaSourceFile>> group : groups.entrySet()) {
                List<Path> paths = new ArrayList<>();
                for (JavaSourceFile file : group.getValue()) {
                    paths.add(Path.of(file.getPath()));
                }
                sourcePaths.put(group.getKey(), paths);
            }
            List<SupplementalAnalyzer.Finding> additionalIssues = SupplementalAnalyzer.analyzeByRelease(
                    baseDirectory, sourcePaths, project.getTestClasspathElements(), supplementalRules);
            return new ProjectAnalysis(sonarIssues, removeDuplicateIssues(sonarIssues, additionalIssues));
        } catch (IOException | DependencyResolutionRequiredException | RuntimeException exception) {
            throw new MojoExecutionException("Local Sonar analysis could not complete: " + exception.getMessage(), exception);
        }
    }

    private Map<Integer, List<JavaSourceFile>> groupByRelease(List<JavaSourceFile> files) {
        MavenSourceVersion versions = new MavenSourceVersion(project, release, source,
                testRelease, testSource);
        Map<Integer, List<JavaSourceFile>> groups = new TreeMap<>();
        for (JavaSourceFile file : files) {
            int version = versions.release(Path.of(file.getPath()), file.isTest());
            groups.computeIfAbsent(version, ignored -> new ArrayList<>()).add(file);
        }
        return groups;
    }

    private List<Issue> analyzeSonar(Path baseDirectory, Path workDirectory, Path binaries,
            Path analyzer, Path symbolicAnalyzer, List<ActiveRule> activeRules,
            List<ActiveRule> testRules, Map<Integer, List<JavaSourceFile>> groups)
            throws IOException, DependencyResolutionRequiredException {
        if (activeRules.isEmpty() && testRules.isEmpty()) {
            return List.of();
        }
        getLog().info("Activated " + activeRules.size() + " local Java rule(s).");
        if (!testRules.isEmpty()) {
            getLog().info("Selected " + testRules.size() + " native test-source Java rule(s).");
        }
        List<Issue> issues = new ArrayList<>();
        for (Map.Entry<Integer, List<JavaSourceFile>> group : groups.entrySet()) {
            Map<String, String> properties = analysisProperties(binaries);
            properties.put("sonar.java.source", Integer.toString(group.getKey()));
            List<ActiveRule> selected = new ArrayList<>(activeRules);
            if (group.getValue().stream().anyMatch(JavaSourceFile::isTest)) {
                Set<String> keys = new LinkedHashSet<>();
                for (ActiveRule rule : activeRules) {
                    keys.add(rule.getRuleKey());
                }
                for (ActiveRule rule : testRules) {
                    if (keys.add(rule.getRuleKey())) {
                        selected.add(rule);
                    }
                }
            }
            if (selected.isEmpty()) {
                continue;
            }
            AnalysisConfiguration configuration = AnalysisConfiguration.builder()
                    .setBaseDir(baseDirectory)
                    .addInputFiles(group.getValue())
                    .putAllExtraProperties(properties)
                    .addActiveRules(selected)
                    .build();
            getLog().info("Analyzing " + group.getValue().size()
                    + " Java source file(s) locally at release " + group.getKey() + ".");
            Path work = workDirectory.resolve("java-" + group.getKey());
            StandaloneAnalyzer engine = new StandaloneAnalyzer(analyzer, work, new MavenLogOutput(getLog()));
            if (symbolicAnalyzer != null) {
                engine = new StandaloneAnalyzer(analyzer, symbolicAnalyzer, work, new MavenLogOutput(getLog()));
            }
            issues.addAll(engine.analyze(configuration));
        }
        return List.copyOf(issues);
    }

    private static List<SupplementalAnalyzer.Finding> removeDuplicateIssues(
            List<Issue> sonarIssues, List<SupplementalAnalyzer.Finding> additionalIssues) {
        List<String> reported = new ArrayList<>();
        for (Issue issue : sonarIssues) {
            reported.add(location(issue) + ":" + issue.getRuleKey());
        }
        return SupplementalAnalyzer.withoutNativeDuplicates(additionalIssues, reported);
    }

    private List<JavaSourceFile> collectSources(Path baseDirectory) throws IOException {
        Charset charset = Charset.forName(Optional.ofNullable(encoding)
                .filter(value -> !value.isBlank()).orElse("UTF-8"));
        Map<Path, Boolean> paths = new TreeMap<>();
        SourceAnalysisScope scope = sourceScope(baseDirectory);
        for (Path file : scope.javaFiles(project.getCompileSourceRoots())) {
            paths.putIfAbsent(file, false);
        }
        if (includeTests) {
            for (Path file : scope.javaFiles(project.getTestCompileSourceRoots())) {
                paths.putIfAbsent(file, true);
            }
        }
        List<JavaSourceFile> files = new ArrayList<>();
        for (Map.Entry<Path, Boolean> entry : paths.entrySet()) {
            files.add(new JavaSourceFile(baseDirectory, entry.getKey(), charset, entry.getValue()));
        }
        return files;
    }

    private SourceAnalysisScope sourceScope(Path baseDirectory) {
        return new SourceAnalysisScope(baseDirectory, Path.of(project.getBuild().getDirectory()));
    }

    private Map<String, String> analysisProperties(Path binaries)
            throws DependencyResolutionRequiredException {
        Map<String, String> properties = new TreeMap<>();
        properties.put("sonar.java.binaries", binaries.toString());
        Path testBinaries = Path.of(project.getBuild().getTestOutputDirectory())
                .toAbsolutePath().normalize();
        if (Files.isDirectory(testBinaries)) {
            properties.put("sonar.java.test.binaries", testBinaries.toString());
        }
        List<String> libraries = new ArrayList<>();
        for (String element : project.getTestClasspathElements()) {
            Path path = Path.of(element).toAbsolutePath().normalize();
            if (!path.equals(binaries) && !path.equals(testBinaries) && Files.exists(path)) {
                libraries.add(path.toString());
            }
        }
        if (!libraries.isEmpty()) {
            properties.put("sonar.java.libraries", String.join(",", libraries));
        }
        List<String> testLibraries = new ArrayList<>();
        if (Files.isDirectory(binaries)) {
            testLibraries.add(binaries.toString());
        }
        testLibraries.addAll(libraries);
        if (!testLibraries.isEmpty()) {
            properties.put("sonar.java.test.libraries", String.join(",", testLibraries));
        }
        Optional.ofNullable(release).filter(value -> !value.isBlank())
                .or(() -> Optional.ofNullable(source).filter(value -> !value.isBlank()))
                .ifPresent(value -> properties.put("sonar.java.source", value));
        return properties;
    }

    private Path findAnalyzer() throws MojoExecutionException {
        return findAnalyzer("sonar-java-plugin");
    }

    private Path findAnalyzer(String artifactId) throws MojoExecutionException {
        for (Artifact artifact : pluginArtifacts) {
            if ("org.sonarsource.java".equals(artifact.getGroupId())
                    && artifactId.equals(artifact.getArtifactId())
                    && artifact.getFile() != null && artifact.getFile().isFile()) {
                return artifact.getFile().toPath();
            }
        }
        throw new MojoExecutionException("The Sonar analyzer dependency was not resolved: " + artifactId);
    }

    private void reportIssues(List<Issue> issues) {
        List<Issue> sorted = new ArrayList<>(issues);
        sorted.sort(Comparator.comparing(CheckMojo::location)
                .thenComparing(Issue::getRuleKey)
                .thenComparing(issue -> Optional.ofNullable(issue.getMessage()).orElse("")));
        for (Issue issue : sorted) {
            getLog().warn(location(issue) + " [" + issue.getRuleKey() + "] " + issue.getMessage());
        }
        getLog().info("Sonar analysis: " + issues.size() + " violation(s).");
    }

    private record ProjectAnalysis(List<Issue> sonarIssues,
            List<SupplementalAnalyzer.Finding> additionalIssues) {
    }

    private static String location(Issue issue) {
        String file = Optional.ofNullable(issue.getInputFile())
                .map(ClientInputFile::relativePath).orElse("<project>");
        return Optional.ofNullable(issue.getTextRange()).map(TextRange::getStartLine)
                .map(line -> file + ":" + line).orElse(file);
    }
}

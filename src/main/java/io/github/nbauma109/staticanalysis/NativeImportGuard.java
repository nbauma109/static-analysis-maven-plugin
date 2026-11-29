package io.github.nbauma109.staticanalysis;

import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.ImportTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.lang.model.element.Element;
import javax.lang.model.element.TypeElement;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import org.sonarsource.sonarlint.core.analysis.api.AnalysisConfiguration;
import org.sonarsource.sonarlint.core.analysis.api.ClientInputFile;
import org.sonarsource.sonarlint.core.analysis.api.Issue;
import org.sonarsource.sonarlint.core.commons.api.TextRange;
import org.sonarsource.sonarlint.core.commons.log.LogOutput;

/**
 * Retains explicit java.lang imports required to disambiguate package-local types.
 * Unresolved or unsupported cases retain the original analyzer finding.
 */
final class NativeImportGuard {

    private static final String RULE = "java:S1128";

    private NativeImportGuard() {
    }

    static List<Issue> retainUnproven(AnalysisConfiguration configuration, List<Issue> issues,
            LogOutput logger) {
        List<Issue> retained = new ArrayList<>();
        for (Issue issue : issues) {
            if (isRequiredImport(configuration, issue, logger)) {
                logger.log("Verified necessary java.lang import at " + issue.getInputFile().relativePath()
                        + ":" + issue.getTextRange().getStartLine() + " [" + RULE + "]",
                        LogOutput.Level.INFO, null);
            } else {
                retained.add(issue);
            }
        }
        return List.copyOf(retained);
    }

    private static boolean isRequiredImport(AnalysisConfiguration configuration, Issue issue,
            LogOutput logger) {
        ClientInputFile file = issue.getInputFile();
        TextRange range = issue.getTextRange();
        if (!RULE.equals(issue.getRuleKey()) || file == null || range == null) {
            return false;
        }
        try {
            return verify(configuration, file, range);
        } catch (IOException | RuntimeException exception) {
            logger.log("Import verification unavailable: " + exception.getMessage(), LogOutput.Level.DEBUG, null);
            return false;
        }
    }

    private static boolean verify(AnalysisConfiguration configuration, ClientInputFile file, TextRange range)
            throws IOException {
        String source = file.contents();
        List<String> lines = source.lines().toList();
        int line = range.getStartLine();
        if (line < 1 || line > lines.size() || !lines.get(line - 1).contains("java.lang.")) {
            return false;
        }
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            return false;
        }
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        try (StandardJavaFileManager files = compiler.getStandardFileManager(diagnostics, null, file.getCharset())) {
            JavacTask task = (JavacTask) compiler.getTask(null, files, diagnostics,
                    compilerOptions(configuration.extraProperties()), null,
                    files.getJavaFileObjectsFromPaths(List.of(Path.of(file.uri()))));
            CompilationUnitTree unit = task.parse().iterator().next();
            task.analyze();
            for (Diagnostic<? extends JavaFileObject> diagnostic : diagnostics.getDiagnostics()) {
                if (diagnostic.getKind() == Diagnostic.Kind.ERROR) {
                    return false;
                }
            }
            return requiredImport(task, unit, range);
        }
    }

    private static boolean requiredImport(JavacTask task, CompilationUnitTree unit, TextRange range) {
        if (unit.getPackageName() == null) {
            return false;
        }
        Trees trees = Trees.instance(task);
        for (ImportTree declaration : unit.getImports()) {
            if (matches(trees, unit, declaration, range)
                    && requiredImport(task, trees, unit, declaration)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matches(Trees trees, CompilationUnitTree unit, ImportTree declaration, TextRange range) {
        long start = trees.getSourcePositions().getStartPosition(unit, declaration);
        long end = trees.getSourcePositions().getEndPosition(unit, declaration);
        if (start < 0 || end <= start || declaration.isStatic()) {
            return false;
        }
        long issueStart = unit.getLineMap().getPosition(range.getStartLine(), range.getStartLineOffset() + 1L);
        long issueEnd = unit.getLineMap().getPosition(range.getEndLine(), range.getEndLineOffset() + 1L);
        return issueStart >= start && issueEnd <= end && issueEnd > issueStart;
    }

    private static boolean requiredImport(JavacTask task, Trees trees, CompilationUnitTree unit,
            ImportTree declaration) {
        String qualified = declaration.getQualifiedIdentifier().toString();
        if (!qualified.startsWith("java.lang.")) {
            return false;
        }
        String name = qualified.substring("java.lang.".length());
        if (name.isEmpty() || name.contains(".") || name.equals("*")) {
            return false;
        }
        if (hasDuplicate(unit, declaration, qualified)) {
            return false;
        }
        TypeElement imported = task.getElements().getTypeElement(qualified);
        TypeElement local = task.getElements().getTypeElement(unit.getPackageName() + "." + name);
        if (imported == null || local == null || imported.equals(local)) {
            return false;
        }
        ReferenceScanner scanner = new ReferenceScanner(trees, imported);
        scanner.scan(unit, null);
        return scanner.referenced;
    }

    private static boolean hasDuplicate(CompilationUnitTree unit, ImportTree declaration, String qualified) {
        for (ImportTree other : unit.getImports()) {
            if (other != declaration && !other.isStatic()
                    && qualified.equals(other.getQualifiedIdentifier().toString())) {
                return true;
            }
        }
        return false;
    }

    private static List<String> compilerOptions(Map<String, String> properties) {
        List<String> options = new ArrayList<>(List.of("-proc:none", "-implicit:none"));
        Set<String> classpath = new LinkedHashSet<>();
        for (String property : List.of("sonar.java.binaries", "sonar.java.test.binaries",
                "sonar.java.libraries", "sonar.java.test.libraries")) {
            for (String entry : properties.getOrDefault(property, "").split(",")) {
                if (!entry.isBlank()) {
                    classpath.add(entry);
                }
            }
        }
        if (!classpath.isEmpty()) {
            options.add("-classpath");
            options.add(String.join(File.pathSeparator, classpath));
        }
        String release = properties.getOrDefault("sonar.java.source", "");
        if (!release.isBlank()) {
            options.add("--release");
            options.add(Integer.toString(RuleJavaVersion.parse(release)));
        }
        return options;
    }

    private static final class ReferenceScanner extends TreePathScanner<Void, Void> {

        private final Trees trees;
        private final TypeElement imported;
        private boolean referenced;

        ReferenceScanner(Trees trees, TypeElement imported) {
            this.trees = trees;
            this.imported = imported;
        }

        @Override
        public Void visitImport(ImportTree tree, Void unused) {
            return null;
        }

        @Override
        public Void visitIdentifier(IdentifierTree tree, Void unused) {
            Element element = trees.getElement(getCurrentPath());
            if (imported.equals(element)) {
                referenced = true;
            }
            return super.visitIdentifier(tree, unused);
        }
    }
}

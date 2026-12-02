// Additional GPLv3 section 7 permission for Eclipse JDT linking:
// See ECLIPSE-JDT-LINKING-EXCEPTION.md in the distribution.
package io.github.nbauma109.staticanalysis;

import java.io.File;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Stream;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.core.dom.AST;
import org.eclipse.jdt.core.dom.ASTParser;
import org.eclipse.jdt.core.dom.ASTNode;
import org.eclipse.jdt.core.dom.ASTVisitor;
import org.eclipse.jdt.core.dom.ArrayCreation;
import org.eclipse.jdt.core.dom.BodyDeclaration;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.FieldDeclaration;
import org.eclipse.jdt.core.dom.IBinding;
import org.eclipse.jdt.core.dom.IVariableBinding;
import org.eclipse.jdt.core.dom.ParenthesizedExpression;
import org.eclipse.jdt.core.dom.SimpleName;
import org.eclipse.jdt.core.dom.WhileStatement;
import org.eclipse.jdt.internal.corext.fix.ArrayWithCurlyFixCore.ArrayWithCurlyFinder;
import org.eclipse.jdt.internal.corext.fix.ArrayWithCurlyFixCore.ArrayWithCurlyFixOperation;
import org.eclipse.jdt.internal.corext.fix.CompilationUnitRewriteOperationsFixCore.CompilationUnitRewriteOperation;
import org.eclipse.jdt.internal.corext.fix.DoWhileRatherThanWhileFixCore.DoWhileRatherThanWhileFinder;
import org.eclipse.jdt.internal.corext.fix.InvertEqualsFixCore.InvertEqualsFinder;
import org.eclipse.jdt.internal.corext.fix.InvertEqualsFixCore.InvertEqualsFixOperation;
import org.eclipse.jdt.internal.corext.fix.LinkedProposalModelCore;
import org.eclipse.jdt.internal.corext.fix.OneIfRatherThanDuplicateBlocksThatFallThroughFixCore.OneIfRatherThanDuplicateBlocksThatFallThroughFinder;
import org.eclipse.jdt.internal.corext.fix.ReturnExpressionFixCore.ReturnExpressionFinder;
import org.eclipse.jdt.internal.corext.fix.VariableDeclarationFixCore.ModifierChangeOperation;
import org.eclipse.jdt.internal.corext.fix.VariableDeclarationFixCore.VariableDeclarationFinder;
import org.eclipse.jdt.internal.corext.fix.VariableDeclarationFixCore.WrittenNamesFinder;
import org.eclipse.jdt.internal.corext.refactoring.structure.CompilationUnitRewrite;
import org.eclipse.jface.text.Document;
import org.eclipse.text.edits.TextEdit;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;

/**
 * Runs genuine JDT cleanups without an Eclipse workspace. The analysis uses the
 * cleanups' own visitors and never applies edits to sources.
 */
final class EmbeddedEclipseCleanupRunner {

    private static final String FINAL_DECLARATIONS = "cleanup.make_variable_declarations_final";
    private static final String FINAL_PRIVATE_FIELDS = "cleanup.make_private_fields_final";
    private static final String CLEANUP = "VariableDeclarationCleanUpCore";
    private static final String ARRAY_WITH_CURLY = "cleanup.array_with_curly";

    private EmbeddedEclipseCleanupRunner() {
    }

    static EclipseCleanupRunner.Result run(Path project, List<String> roots,
            List<String> classpath, String sourceLevel, Charset encoding, Path profile,
            String duplicatePolicy) throws IOException {
        return run(project, new Sources(roots, file -> true), classpath, sourceLevel, encoding,
                profile, duplicatePolicy);
    }

    /** Only the selected files are analyzed; the whole roots still resolve bindings. */
    static EclipseCleanupRunner.Result run(Path project, Sources sources,
            List<String> classpath, String sourceLevel, Charset encoding, Path profile,
            String duplicatePolicy) throws IOException {
        if (!Set.of("prefer-sonar", "none").contains(duplicatePolicy)) {
            throw new IOException("Unsupported Eclipse duplicate policy: " + duplicatePolicy);
        }
        Cleanups cleanups = readCleanups(profile);
        if (cleanups.isEmpty()) {
            return new EclipseCleanupRunner.Result(List.of(), 0);
        }

        List<Path> sourceDirectories = existingSourceRoots(project, sources.roots());
        List<EclipseCleanupRunner.Diagnostic> findings = new ArrayList<>();
        String[] sourcePaths = sourceDirectories.stream().map(Path::toString).toArray(String[]::new);
        String[] encodings = new String[sourcePaths.length];
        Arrays.fill(encodings, encoding.name());
        String[] classpathEntries = classpath.toArray(new String[0]);

        for (Path root : sourceDirectories) {
            try (Stream<Path> files = Files.walk(root)) {
                for (Path file : files.filter(path -> Files.isRegularFile(path)
                        && path.toString().endsWith(".java") && sources.selected().test(path))
                        .toList()) {
                    String contents = Files.readString(file, encoding);
                    CompilationUnit unit = parse(file, contents, sourceLevel, encoding,
                            sourcePaths, encodings, classpathEntries);
                    Source source = new Source(project, file, contents, unit);
                    if (cleanups.privateFinality()) {
                        findPrivateFinality(source, findings);
                    }
                    if (cleanups.arrayWithCurly()) {
                        findArraysWithCurly(source, findings);
                    }
                    for (RewriteCleanup cleanup : cleanups.rewrites()) {
                        findRewrites(source, cleanup, findings);
                    }
                }
            }
        }

        findings.sort(Comparator.comparing(EclipseCleanupRunner.Diagnostic::file)
                .thenComparingInt(EclipseCleanupRunner.Diagnostic::line)
                .thenComparingInt(EclipseCleanupRunner.Diagnostic::column));
        return new EclipseCleanupRunner.Result(List.copyOf(findings), 0);
    }

    private static List<Path> existingSourceRoots(Path project, List<String> roots) {
        List<Path> available = new ArrayList<>();
        for (String root : roots) {
            Path directory = project.resolve(root).toAbsolutePath().normalize();
            if (Files.isDirectory(directory)) {
                available.add(directory);
            }
        }
        return available;
    }

    private static CompilationUnit parse(Path file, String contents, String sourceLevel,
            Charset encoding, String[] sourceRoots, String[] rootEncodings, String[] classpath)
            throws IOException {
        ASTParser parser = ASTParser.newParser(AST.getJLSLatest());
        parser.setKind(ASTParser.K_COMPILATION_UNIT);
        parser.setSource(contents.toCharArray());
        parser.setUnitName(file.getFileName().toString());
        parser.setResolveBindings(true);
        parser.setEnvironment(classpath, sourceRoots, rootEncodings, true);
        Map<String, String> compilerOptions = JavaCore.getOptions();
        String compliance = sourceLevel.matches("[5-8]") ? "1." + sourceLevel : sourceLevel;
        JavaCore.setComplianceOptions(compliance, compilerOptions);
        parser.setCompilerOptions(compilerOptions);

        try {
            return (CompilationUnit) parser.createAST(null);
        } catch (RuntimeException exception) {
            throw new IOException("Unable to parse Java source with JDT: " + file, exception);
        }
    }

    private static void findPrivateFinality(Source source,
            List<EclipseCleanupRunner.Diagnostic> findings) throws IOException {
        HashMap<IBinding, List<SimpleName>> writtenNames = new HashMap<>();
        try {
            source.unit().accept(new WrittenNamesFinder(writtenNames));
            source.unit().accept(new ASTVisitor() {
                @Override
                public boolean visit(FieldDeclaration declaration) {
                    if (declaration.fragments().size() != 1) {
                        return false;
                    }
                    List<ModifierChangeOperation> operations = new ArrayList<>();
                    declaration.accept(new VariableDeclarationFinder(
                            true, false, false, operations, writtenNames));
                    if (!operations.isEmpty()) {
                        addDiagnostic(source, declaration.getStartPosition(),
                                declaration.getStartPosition(), CLEANUP,
                                "Make this private field final.", findings);
                    }
                    return false;
                }
            });
        } catch (RuntimeException exception) {
            throw new IOException("Unable to evaluate JDT private-field cleanup: " + source.file(), exception);
        }
    }

    private static void findArraysWithCurly(Source source,
            List<EclipseCleanupRunner.Diagnostic> findings) throws IOException {
        List<ArrayWithCurlyFixOperation> operations = new ArrayList<>();
        ArrayWithCurlyFinder finder = new ArrayWithCurlyFinder(operations);
        try {
            source.unit().accept(new ASTVisitor() {
                @Override
                public boolean visit(ArrayCreation creation) {
                    // The operation does not expose its node, so the finder is
                    // consulted one array creation at a time.
                    int found = operations.size();
                    boolean visitChildren = finder.visit(creation);
                    if (operations.size() > found) {
                        int start = creation.getStartPosition();
                        addDiagnostic(source, start, start + creation.getLength(),
                                ARRAY_WITH_CURLY,
                                "Replace this array creation with an array initializer.", findings);
                    }
                    return visitChildren;
                }
            });
        } catch (RuntimeException exception) {
            throw new IOException("Unable to evaluate JDT array initializer cleanup: "
                    + source.file(), exception);
        }
    }

    /**
     * These operations do not expose their nodes, so each one is applied to a
     * separate in-memory rewrite whose edit locates the finding.
     */
    private static void findRewrites(Source source, RewriteCleanup cleanup,
            List<EclipseCleanupRunner.Diagnostic> findings) throws IOException {
        Document document = new Document(source.contents());
        try {
            for (CompilationUnitRewriteOperation operation : cleanup.finder.apply(source.unit())) {
                CompilationUnitRewrite rewrite = new CompilationUnitRewrite(null, source.unit());
                operation.rewriteAST(rewrite, new LinkedProposalModelCore());
                TextEdit edit = rewrite.getASTRewrite().rewriteAST(document, JavaCore.getOptions());
                addDiagnostic(source, edit.getOffset(), edit.getExclusiveEnd(), cleanup.id,
                        cleanup.message, findings);
            }
        } catch (CoreException | RuntimeException exception) {
            throw new IOException("Unable to evaluate JDT " + cleanup.id + ": " + source.file(),
                    exception);
        }
    }

    private static List<CompilationUnitRewriteOperation> returnExpressions(CompilationUnit unit) {
        List<CompilationUnitRewriteOperation> operations = new ArrayList<>();
        unit.accept(new ReturnExpressionFinder(operations));
        return operations;
    }

    private static List<CompilationUnitRewriteOperation> doWhileLoops(CompilationUnit unit) {
        List<CompilationUnitRewriteOperation> operations = new ArrayList<>();
        DoWhileRatherThanWhileFinder finder = new DoWhileRatherThanWhileFinder(operations);
        unit.accept(new ASTVisitor() {
            @Override
            public boolean visit(WhileStatement loop) {
                return hangsDoWhileFinder(loop) || finder.visit(loop);
            }
        });
        return operations;
    }

    /**
     * JDT Core Manipulation 1.21.0 never returns when it traces the value of a
     * condition through code that reads a variable in parentheses, so such loops
     * are not submitted to it. A constant condition is not traced.
     */
    private static boolean hangsDoWhileFinder(WhileStatement loop) {
        if (loop.getExpression().resolveConstantExpressionValue() != null) {
            return false;
        }
        ASTNode body = loop;
        while (!(body instanceof BodyDeclaration) && body.getParent() != null) {
            body = body.getParent();
        }
        AtomicBoolean parenthesizedVariable = new AtomicBoolean();
        body.accept(new ASTVisitor() {
            @Override
            public boolean visit(ParenthesizedExpression parentheses) {
                if (parentheses.getExpression() instanceof SimpleName name
                        && name.resolveBinding() instanceof IVariableBinding) {
                    parenthesizedVariable.set(true);
                }
                return true;
            }
        });
        return parenthesizedVariable.get();
    }

    private static List<CompilationUnitRewriteOperation> duplicateIfBlocks(CompilationUnit unit) {
        List<CompilationUnitRewriteOperation> operations = new ArrayList<>();
        unit.accept(new OneIfRatherThanDuplicateBlocksThatFallThroughFinder(operations));
        return operations;
    }

    private static List<CompilationUnitRewriteOperation> invertibleEquals(CompilationUnit unit) {
        List<InvertEqualsFixOperation> operations = new ArrayList<>();
        unit.accept(new InvertEqualsFinder(operations));
        return List.copyOf(operations);
    }

    private static void addDiagnostic(Source source, int start, int end, String cleanup,
            String message, List<EclipseCleanupRunner.Diagnostic> findings) {
        if (start < 0) {
            return;
        }
        String name = source.project().relativize(source.file()).toString()
                .replace(File.separatorChar, '/');
        findings.add(new EclipseCleanupRunner.Diagnostic(name, source.unit().getLineNumber(start),
                source.unit().getColumnNumber(start) + 1, cleanup, message, start, end));
    }

    /** Without a profile, only private-field finality runs; style cleanups are opt-in. */
    private static Cleanups readCleanups(Path profile) throws IOException {
        if (profile == null) {
            return new Cleanups(true, false, Set.of());
        }
        if (!Files.isRegularFile(profile)) {
            throw new IOException("Eclipse cleanup profile does not exist: " + profile);
        }
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setExpandEntityReferences(false);
            org.w3c.dom.Document document = factory.newDocumentBuilder().parse(profile.toFile());
            NodeList settings = document.getElementsByTagName("setting");
            boolean finalDeclarations = false;
            boolean finalPrivate = false;
            boolean arrayWithCurly = false;
            Set<RewriteCleanup> rewrites = EnumSet.noneOf(RewriteCleanup.class);
            for (int index = 0; index < settings.getLength(); index++) {
                Element element = (Element) settings.item(index);
                String key = element.getAttribute("id");
                if (!Boolean.parseBoolean(element.getAttribute("value"))) {
                    continue;
                }
                if (FINAL_DECLARATIONS.equals(key)) {
                    finalDeclarations = true;
                } else if (FINAL_PRIVATE_FIELDS.equals(key)) {
                    finalPrivate = true;
                } else if (ARRAY_WITH_CURLY.equals(key)) {
                    arrayWithCurly = true;
                } else {
                    rewrites.add(RewriteCleanup.of(key));
                }
            }
            return new Cleanups(finalDeclarations && finalPrivate, arrayWithCurly, rewrites);
        } catch (IOException exception) {
            throw exception;
        } catch (SAXException | ParserConfigurationException exception) {
            throw new IOException("Unable to read Eclipse cleanup profile: " + profile, exception);
        }
    }

    record Sources(List<String> roots, Predicate<Path> selected) {
    }

    private record Source(Path project, Path file, String contents, CompilationUnit unit) {
    }

    private record Cleanups(boolean privateFinality, boolean arrayWithCurly,
            Set<RewriteCleanup> rewrites) {

        boolean isEmpty() {
            return !privateFinality && !arrayWithCurly && rewrites.isEmpty();
        }
    }

    /** Opt-in cleanups whose JDT finders produce rewrite operations. */
    private enum RewriteCleanup {
        RETURN_EXPRESSION("cleanup.return_expression",
                "Return this expression directly instead of assigning it to a local variable first.",
                EmbeddedEclipseCleanupRunner::returnExpressions),
        DO_WHILE("cleanup.do_while_rather_than_while",
                "Replace this while loop with a do-while loop, as its condition is true on entry.",
                EmbeddedEclipseCleanupRunner::doWhileLoops),
        ONE_IF("cleanup.one_if_rather_than_duplicate_blocks_that_fall_through",
                "Merge these successive if statements with identical blocks into one.",
                EmbeddedEclipseCleanupRunner::duplicateIfBlocks),
        INVERT_EQUALS("cleanup.invert_equals",
                "Invert this comparison to call it on the operand that cannot be null.",
                EmbeddedEclipseCleanupRunner::invertibleEquals);

        private final String id;
        private final String message;
        private final Function<CompilationUnit, List<CompilationUnitRewriteOperation>> finder;

        RewriteCleanup(String id, String message,
                Function<CompilationUnit, List<CompilationUnitRewriteOperation>> finder) {
            this.id = id;
            this.message = message;
            this.finder = finder;
        }

        static RewriteCleanup of(String key) throws IOException {
            for (RewriteCleanup cleanup : values()) {
                if (cleanup.id.equals(key)) {
                    return cleanup;
                }
            }
            throw new IOException("The embedded Eclipse engine does not support cleanup: " + key);
        }
    }
}

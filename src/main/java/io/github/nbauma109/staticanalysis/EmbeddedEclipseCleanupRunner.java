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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Stream;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.core.dom.AST;
import org.eclipse.jdt.core.dom.ASTParser;
import org.eclipse.jdt.core.dom.ASTVisitor;
import org.eclipse.jdt.core.dom.ArrayCreation;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.FieldDeclaration;
import org.eclipse.jdt.core.dom.IBinding;
import org.eclipse.jdt.core.dom.SimpleName;
import org.eclipse.jdt.internal.corext.fix.ArrayWithCurlyFixCore.ArrayWithCurlyFinder;
import org.eclipse.jdt.internal.corext.fix.ArrayWithCurlyFixCore.ArrayWithCurlyFixOperation;
import org.eclipse.jdt.internal.corext.fix.VariableDeclarationFixCore.ModifierChangeOperation;
import org.eclipse.jdt.internal.corext.fix.VariableDeclarationFixCore.VariableDeclarationFinder;
import org.eclipse.jdt.internal.corext.fix.VariableDeclarationFixCore.WrittenNamesFinder;
import org.w3c.dom.Document;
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
        if (!cleanups.privateFinality() && !cleanups.arrayWithCurly()) {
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
                    CompilationUnit unit = parse(file, sourceLevel, encoding, sourcePaths,
                            encodings, classpathEntries);
                    Source source = new Source(project, file, unit);
                    if (cleanups.privateFinality()) {
                        findPrivateFinality(source, findings);
                    }
                    if (cleanups.arrayWithCurly()) {
                        findArraysWithCurly(source, findings);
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

    private static CompilationUnit parse(Path file, String sourceLevel, Charset encoding,
            String[] sourceRoots, String[] rootEncodings, String[] classpath) throws IOException {
        String contents = Files.readString(file, encoding);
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
            return new Cleanups(true, false);
        }
        if (!Files.isRegularFile(profile)) {
            throw new IOException("Eclipse cleanup profile does not exist: " + profile);
        }
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setExpandEntityReferences(false);
            Document document = factory.newDocumentBuilder().parse(profile.toFile());
            NodeList settings = document.getElementsByTagName("setting");
            boolean finalDeclarations = false;
            boolean finalPrivate = false;
            boolean arrayWithCurly = false;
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
                    throw new IOException("The embedded Eclipse engine does not support cleanup: " + key);
                }
            }
            return new Cleanups(finalDeclarations && finalPrivate, arrayWithCurly);
        } catch (IOException exception) {
            throw exception;
        } catch (SAXException | ParserConfigurationException exception) {
            throw new IOException("Unable to read Eclipse cleanup profile: " + profile, exception);
        }
    }

    record Sources(List<String> roots, Predicate<Path> selected) {
    }

    private record Source(Path project, Path file, CompilationUnit unit) {
    }

    private record Cleanups(boolean privateFinality, boolean arrayWithCurly) {
    }
}

package io.github.nbauma109.staticanalysis;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.sonarsource.sonarlint.core.analysis.api.ClientInputFile;
import org.sonarsource.sonarlint.core.analysis.api.Issue;
import org.sonarsource.sonarlint.core.commons.api.TextRange;

/**
 * Suppresses Eclipse diagnostics only for equivalent Sonar findings whose
 * source locations overlap an actual cleanup edit.
 */
final class EclipseDuplicateFilter {

    private static final Map<String, String> EQUIVALENTS = Map.ofEntries(
            Map.entry("cleanup.remove_unused_imports", "java:S1128"),
            Map.entry("cleanup.remove_unnecessary_casts", "java:S1905"),
            Map.entry("cleanup.remove_unused_local_variables", "java:S1481"),
            Map.entry("cleanup.add_missing_override_annotations", "java:S1161"),
            Map.entry("cleanup.try_with_resource", "java:S2093"),
            Map.entry("cleanup.no_string_creation", "java:S2129"),
            Map.entry("cleanup.remove_redundant_type_arguments", "java:S2293"),
            Map.entry("cleanup.remove_unnecessary_array_creation", "java:S3878"),
            Map.entry("cleanup.useless_return", "java:S3626"),
            Map.entry("cleanup.static_inner_class", "java:S2694"),
            Map.entry("cleanup.remove_unused_private_fields", "java:S1068"),
            Map.entry("cleanup.remove_unused_private_methods", "java:S1144"),
            Map.entry("cleanup.return_expression", "java:S1488"));

    private EclipseDuplicateFilter() {
    }

    /** Counts and removes duplicated findings when the policy prefers Sonar. */
    static EclipseCleanupRunner.Result apply(EclipseCleanupRunner.Result result,
            String duplicatePolicy, List<Issue> sonarIssues, Path project, Charset encoding)
            throws IOException {
        if (!"prefer-sonar".equals(duplicatePolicy)) {
            return result;
        }
        List<EclipseCleanupRunner.Diagnostic> retained = new ArrayList<>();
        int suppressed = result.suppressed();
        for (EclipseCleanupRunner.Diagnostic finding : result.findings()) {
            if (isDuplicate(finding, sonarIssues, project, encoding)) {
                suppressed++;
            } else {
                retained.add(finding);
            }
        }
        return new EclipseCleanupRunner.Result(List.copyOf(retained), suppressed);
    }

    static boolean isDuplicate(EclipseCleanupRunner.Diagnostic finding, List<Issue> sonarIssues,
            Path project) throws IOException {
        return isDuplicate(finding, sonarIssues, project, StandardCharsets.UTF_8);
    }

    private static boolean isDuplicate(EclipseCleanupRunner.Diagnostic finding,
            List<Issue> sonarIssues, Path project, Charset encoding) throws IOException {
        String ruleKey = EQUIVALENTS.get(finding.cleanup());
        if (ruleKey == null || finding.endOffset() < finding.startOffset()) {
            return false;
        }
        Path sourceFile = project.resolve(finding.file());
        String source = Files.readString(sourceFile, encoding);
        if (finding.endOffset() > source.length()) {
            return false;
        }
        if ("java:S1128".equals(ruleKey) && !isImportEdit(source, finding)) {
            return false;
        }
        for (Issue issue : sonarIssues) {
            if (matchesIssue(issue, finding, ruleKey, source)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isImportEdit(String source, EclipseCleanupRunner.Diagnostic finding) {
        String editedSource = source.substring(finding.startOffset(), finding.endOffset());
        for (String line : editedSource.split("\\R")) {
            String statement = line.stripLeading();
            if (statement.startsWith("import ") && !statement.startsWith("import module ")) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesIssue(Issue issue, EclipseCleanupRunner.Diagnostic finding,
            String expectedRule, String source) {
        if (!expectedRule.equals(issue.getRuleKey())) {
            return false;
        }
        String file = Optional.ofNullable(issue.getInputFile())
                .map(ClientInputFile::relativePath).orElse("");
        TextRange range = issue.getTextRange();
        if (!finding.file().equals(file) || range == null) {
            return false;
        }
        List<Integer> starts = lineStarts(source);
        int start = absoluteOffset(starts, range.getStartLine(), range.getStartLineOffset(), source.length());
        int end = absoluteOffset(starts, range.getEndLine(), range.getEndLineOffset(), source.length());
        if (start < 0 || end <= start) {
            return false;
        }
        if ("java:S1161".equals(expectedRule)) {
            return matchesOverrideInsertion(finding, source, start, end);
        }
        if ("java:S2093".equals(expectedRule)) {
            return matchesTryRewrite(finding, source, start, end);
        }
        if ("java:S2694".equals(expectedRule)) {
            return matchesStaticNestedClassInsertion(finding, source, start, end);
        }
        if ("java:S1488".equals(expectedRule)) {
            return matchesReturnedInitializer(finding, source, start, end);
        }
        return finding.endOffset() > finding.startOffset()
                && finding.startOffset() < end && finding.endOffset() > start;
    }


    /**
     * The reported expression must initialize the declaration that starts the
     * edit. An edit can also enclose a finding nested in a lambda or class body,
     * and Eclipse additionally reports assignments, which this rule ignores.
     */
    private static boolean matchesReturnedInitializer(EclipseCleanupRunner.Diagnostic finding,
            String source, int sonarStart, int sonarEnd) {
        if (finding.startOffset() > sonarStart || finding.endOffset() < sonarEnd) {
            return false;
        }
        String head = source.substring(finding.startOffset(), sonarStart).stripTrailing();
        return head.endsWith("=") && head.chars().noneMatch(character -> ";{}".indexOf(character) >= 0);
    }

    private static boolean matchesStaticNestedClassInsertion(
            EclipseCleanupRunner.Diagnostic finding, String source, int sonarStart, int sonarEnd) {
        if (finding.startOffset() != finding.endOffset()) {
            return false;
        }
        int insertion = finding.startOffset();
        int keyword = insertion;
        while (keyword < source.length()
                && keyword - insertion <= 8
                && (source.charAt(keyword) == ' ' || source.charAt(keyword) == '\t')) {
            keyword++;
        }
        if (keyword - insertion > 8 || !source.startsWith("class ", keyword)) {
            return false;
        }
        int nameStart = keyword + "class ".length();
        int nameEnd = nameStart;
        while (nameEnd < source.length()
                && Character.isJavaIdentifierPart(source.charAt(nameEnd))) {
            nameEnd++;
        }
        if (nameEnd == nameStart) {
            return false;
        }
        return sonarStart < nameEnd && sonarEnd > nameStart;
    }

    private static boolean matchesOverrideInsertion(EclipseCleanupRunner.Diagnostic finding,
            String source, int methodNameStart, int methodNameEnd) {
        if (finding.startOffset() != finding.endOffset() || finding.startOffset() > methodNameStart
                || methodNameStart - finding.startOffset() > 180) {
            return false;
        }
        if (!source.substring(methodNameStart, methodNameEnd).matches("[a-zA-Z_$][a-zA-Z0-9_$]*")) {
            return false;
        }
        String between = source.substring(finding.startOffset(), methodNameStart);
        int lineBreaks = 0;
        for (int index = 0; index < between.length(); index++) {
            char character = between.charAt(index);
            if (character == '\n') {
                lineBreaks++;
            }
            if (";{}()".indexOf(character) >= 0) {
                return false;
            }
        }
        return lineBreaks <= 1;
    }

    private static boolean matchesTryRewrite(EclipseCleanupRunner.Diagnostic finding,
            String source, int tryStart, int tryEnd) {
        if (tryEnd - tryStart != 3 || !source.startsWith("try", tryStart)) {
            return false;
        }
        if (finding.endOffset() > finding.startOffset()) {
            return finding.startOffset() < tryEnd && finding.endOffset() > tryStart;
        }
        return finding.startOffset() >= tryStart && finding.startOffset() <= tryEnd;
    }

    private static int absoluteOffset(List<Integer> starts, int line, int column, int length) {
        if (line < 1 || line > starts.size() || column < 0) {
            return -1;
        }
        int offset = starts.get(line - 1) + column;
        if (offset > length) {
            return -1;
        }
        if (line < starts.size() && offset > starts.get(line)) {
            return -1;
        }
        return offset;
    }

    private static List<Integer> lineStarts(String source) {
        List<Integer> starts = new ArrayList<>();
        starts.add(0);
        for (int index = 0; index < source.length(); index++) {
            char character = source.charAt(index);
            if (character == '\r') {
                if (index + 1 < source.length() && source.charAt(index + 1) == '\n') {
                    index++;
                }
                starts.add(index + 1);
            } else if (character == '\n') {
                starts.add(index + 1);
            }
        }
        return starts;
    }

    /** Drops supplemental field-finality findings that Eclipse reports on the same line. */
    static List<SupplementalAnalyzer.Finding> withoutFieldFinalityDuplicates(
            List<SupplementalAnalyzer.Finding> supplemental,
            List<EclipseCleanupRunner.Diagnostic> eclipse) {
        Set<String> eclipseFields = new HashSet<>();
        for (EclipseCleanupRunner.Diagnostic finding : eclipse) {
            if (isPrivateFieldFinality(finding)) {
                eclipseFields.add(finding.file() + ":" + finding.line());
            }
        }
        List<SupplementalAnalyzer.Finding> retained = new ArrayList<>();
        for (SupplementalAnalyzer.Finding finding : supplemental) {
            if (!"java:S9438".equals(finding.rule())
                    || !eclipseFields.contains(finding.file() + ":" + finding.line())) {
                retained.add(finding);
            }
        }
        return List.copyOf(retained);
    }

    private static boolean isPrivateFieldFinality(EclipseCleanupRunner.Diagnostic finding) {
        return finding.startOffset() == finding.endOffset()
                && ("VariableDeclarationCleanUpCore".equals(finding.cleanup())
                || "cleanup.make_private_fields_final".equals(finding.cleanup()));
    }
}

package io.github.nbauma109.staticanalysis;

import static org.junit.Assert.assertEquals;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.Test;

public class SupplementalFieldFinalityTest {

    @Test
    public void excludesVolatileAnnotatedAndStaticFieldsWhileRetainingOrdinaryCandidates() throws Exception {
        Path fixture = Path.of("src/it/field-finality-exclusions").toAbsolutePath();
        Path source = fixture.resolve("src/main/java/example/FieldFinalityExclusions.java");
        List<SupplementalAnalyzer.Finding> findings = SupplementalAnalyzer.analyze(
                fixture, List.of(source), List.of(), "8", Set.of("java:S9438"));

        Set<Long> lines = new HashSet<>();
        for (SupplementalAnalyzer.Finding finding : findings) {
            assertEquals("java:S9438", finding.rule());
            assertEquals("src/main/java/example/FieldFinalityExclusions.java", finding.file());
            lines.add(finding.line());
        }
        assertEquals("Only ordinary instance fields can be candidates: " + findings, 2, findings.size());
        assertEquals(Set.of(19L, 20L), lines);
    }
}

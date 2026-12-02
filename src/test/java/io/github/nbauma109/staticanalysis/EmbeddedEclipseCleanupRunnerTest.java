package io.github.nbauma109.staticanalysis;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class EmbeddedEclipseCleanupRunnerTest {

    private static final String SOURCE = "src/main/java/example/ArrayInitializers.java";

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private final Path fixture = Path.of("src/it/embedded-eclipse-arrays").toAbsolutePath();

    @Test
    public void reportsArrayCreationsReplaceableByAnInitializer() throws IOException {
        String before = Files.readString(fixture.resolve(SOURCE), StandardCharsets.UTF_8);

        List<EclipseCleanupRunner.Diagnostic> findings =
                run(fixture.resolve("eclipse-array-with-curly.xml"));

        List<Integer> lines = new ArrayList<>();
        for (EclipseCleanupRunner.Diagnostic finding : findings) {
            assertEquals(SOURCE, finding.file());
            assertEquals("cleanup.array_with_curly", finding.cleanup());
            assertTrue(before.substring(finding.startOffset(), finding.endOffset()).startsWith("new "));
            lines.add(finding.line());
        }
        assertEquals(List.of(10, 12, 21, 21, 22), lines);
        assertEquals(before, Files.readString(fixture.resolve(SOURCE), StandardCharsets.UTF_8));
    }

    @Test
    public void leavesArrayInitializersAloneWithoutAProfile() throws IOException {
        for (EclipseCleanupRunner.Diagnostic finding : run(null)) {
            assertEquals("VariableDeclarationCleanUpCore", finding.cleanup());
        }
    }

    @Test
    public void rejectsUnsupportedCleanups() throws IOException {
        Path profile = folder.newFile("unsupported.xml").toPath();
        Files.writeString(profile, "<profiles><profile>"
                + "<setting id=\"cleanup.arrays_fill\" value=\"true\"/></profile></profiles>");

        IOException failure = assertThrows(IOException.class, () -> run(profile));

        assertTrue(failure.getMessage().contains("cleanup.arrays_fill"));
    }

    private List<EclipseCleanupRunner.Diagnostic> run(Path profile) throws IOException {
        return EmbeddedEclipseCleanupRunner.run(fixture, List.of("src/main/java"), List.of(), "8",
                StandardCharsets.UTF_8, profile, "prefer-sonar").findings();
    }
}

package io.github.nbauma109.staticanalysis;

import static org.junit.Assert.assertEquals;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.tools.ToolProvider;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.apache.maven.plugin.logging.SystemStreamLog;
import org.sonarsource.sonarlint.core.analysis.api.AnalysisConfiguration;
import org.sonarsource.sonarlint.core.analysis.api.Issue;
import org.sonarsource.sonarlint.core.commons.api.TextRange;

public class NativeImportGuardTest {

    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void preservesDuplicateImportFindings() throws Exception {
        Path directory = temporary.getRoot().toPath();
        Path local = directory.resolve("Error.java");
        Files.writeString(local, "package example; final class Error {}");
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null,
                "-d", directory.toString(), local.toString()));

        Path source = directory.resolve("Collision.java");
        Files.writeString(source, """
                package example;
                import java.lang.Error;
                import java.lang.Error;
                public class Collision {
                    Class<Error> type = java.lang.Error.class;
                }
                """);
        JavaSourceFile input = new JavaSourceFile(directory, source, StandardCharsets.UTF_8);
        AnalysisConfiguration configuration = AnalysisConfiguration.builder()
                .setBaseDir(directory).addInputFiles(input)
                .putExtraProperty("sonar.java.binaries", directory.toString())
                .putExtraProperty("sonar.java.source", "8").build();
        Issue duplicate = new Issue("java:S1128", "Remove this duplicated import.",
                Map.of(), new TextRange(3, 0, 3, 23), input,
                List.of(), List.of(), Optional.empty());
        assertEquals(List.of(duplicate), NativeImportGuard.retainUnproven(
                configuration, List.of(duplicate), new MavenLogOutput(new SystemStreamLog())));
    }
}

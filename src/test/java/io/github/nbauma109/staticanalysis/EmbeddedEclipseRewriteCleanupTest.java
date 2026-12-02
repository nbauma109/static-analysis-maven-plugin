package io.github.nbauma109.staticanalysis;

import static org.junit.Assert.assertEquals;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class EmbeddedEclipseRewriteCleanupTest {

    private static final String SOURCE = "src/main/java/example/Sample.java";

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void reportsLocalVariablesThatAreImmediatelyReturned() throws IOException {
        List<String> findings = analyze("cleanup.return_expression", """
                package example;

                class Sample {
                    private int field;

                    int declared(int value) {
                        int result = value + 1;
                        return result;
                    }

                    String assigned(String value) {
                        String text = null;
                        text = value.trim();
                        return text;
                    }

                    int[] array() {
                        int[] values = {1};
                        return values;
                    }

                    int stored(int value) {
                        field = value;
                        return field;
                    }

                    int used(int value) {
                        int result = value;
                        result++;
                        return result;
                    }
                }
                """);

        assertEquals(List.of("7: int result = value + 1;", "13: text = value.trim();",
                "18: int[] values = {1};"), findings);
    }

    @Test
    public void reportsLoopsThatAreAlwaysEntered() throws IOException {
        List<String> findings = analyze("cleanup.do_while_rather_than_while", """
                package example;

                class Sample {
                    void counting() {
                        int index = 0;
                        while (index < 10) {
                            index++;
                        }
                    }

                    void endless(int value) {
                        while (true) {
                            if (value-- < 0) {
                                break;
                            }
                        }
                    }

                    void unknown(int index) {
                        while (index < 10) {
                            index++;
                        }
                    }

                    void skipped() {
                        int index = 20;
                        while (index < 10) {
                            index++;
                        }
                    }
                }
                """);

        assertEquals(List.of("6: while (index < 10) {", "12: while (true) {"), findings);
    }

    @Test(timeout = 60_000)
    public void completesWhenAConditionVariableIsReadInParentheses() throws IOException {
        List<String> findings = analyze("cleanup.do_while_rather_than_while", """
                package example;

                class Sample {
                    void copied() {
                        int index = 0;
                        int copy = (index) + 1;
                        while (index < copy) {
                            index++;
                        }
                        while (true) {
                            break;
                        }
                    }
                }
                """);

        assertEquals(List.of("10: while (true) {"), findings);
    }

    @Test
    public void reportsSuccessiveIfStatementsWithTheSameBlockThatFallsThrough() throws IOException {
        List<String> findings = analyze("cleanup.one_if_rather_than_duplicate_blocks_that_fall_through", """
                package example;

                class Sample {
                    private int count;

                    int merged(int a, int b) {
                        if (a > 0) {
                            return 1;
                        }
                        if (b > 0) {
                            return 1;
                        }
                        return 0;
                    }

                    void notFallingThrough(int a, int b) {
                        if (a > 0) {
                            count++;
                        }
                        if (b > 0) {
                            count++;
                        }
                    }

                    int differentBlocks(int a, int b) {
                        if (a > 0) {
                            return 1;
                        }
                        if (b > 0) {
                            return 2;
                        }
                        return 0;
                    }
                }
                """);

        assertEquals(List.of("7: if (a > 0) {"), findings);
    }

    @Test
    public void reportsComparisonsThatCanBeCalledOnTheNonNullOperand() throws IOException {
        List<String> findings = analyze("cleanup.invert_equals", """
                package example;

                class Sample {
                    private static final String NAME = "name";

                    enum Kind {
                        FIRST
                    }

                    boolean literal(String value) {
                        return value.equals("a");
                    }

                    boolean constant(String value) {
                        return value.equalsIgnoreCase(NAME);
                    }

                    boolean enumeration(Object value) {
                        return value.equals(Kind.FIRST);
                    }

                    boolean self(Object value) {
                        return value.equals(this);
                    }

                    boolean alreadyInverted(String value) {
                        return "a".equals(value);
                    }

                    boolean unknown(String left, String right) {
                        return left.equals(right);
                    }
                }
                """);

        assertEquals(List.of("11: value.equals(\"a\"", "15: value.equalsIgnoreCase(NAME",
                "19: value.equals(Kind.FIRST", "23: value.equals(this"), findings);
    }

    /** Each finding is rendered as its line and the first line of the code it covers. */
    private List<String> analyze(String cleanup, String contents) throws IOException {
        Path project = folder.getRoot().toPath();
        Path file = project.resolve(SOURCE);
        Files.createDirectories(file.getParent());
        Files.writeString(file, contents, StandardCharsets.UTF_8);
        Path profile = project.resolve("cleanups.xml");
        Files.writeString(profile, "<profiles><profile><setting id=\"" + cleanup
                + "\" value=\"true\"/></profile></profiles>", StandardCharsets.UTF_8);

        List<String> rendered = new ArrayList<>();
        for (EclipseCleanupRunner.Diagnostic finding : EmbeddedEclipseCleanupRunner.run(project,
                List.of("src/main/java"), List.of(), "8", StandardCharsets.UTF_8, profile,
                "prefer-sonar").findings()) {
            assertEquals(SOURCE, finding.file());
            assertEquals(cleanup, finding.cleanup());
            String covered = contents.substring(finding.startOffset(), finding.endOffset());
            rendered.add(finding.line() + ": " + covered.lines().findFirst().orElse(""));
        }
        assertEquals(contents, Files.readString(file, StandardCharsets.UTF_8));
        return rendered;
    }
}

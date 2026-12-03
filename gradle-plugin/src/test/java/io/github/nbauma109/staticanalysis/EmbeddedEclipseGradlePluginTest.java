package io.github.nbauma109.staticanalysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EmbeddedEclipseGradlePluginTest {

    @TempDir
    Path projectDirectory;

    @Test
    void reportsEmbeddedCleanupsForProductionAndTestSourcesWithoutEclipse() throws IOException {
        Path main = write("src/main/java/example/Main.java", """
                package example;

                public class Main {
                    public static String[] names() {
                        String[] names = new String[] {"a"};
                        return names;
                    }
                }
                """);
        write("src/test/java/example/MainCheck.java", """
                package example;

                class MainCheck {
                    String[][] expected = new String[][] {Main.names()};
                }
                """);
        write("src/main/java/example/Excluded.java", """
                package example;

                class Excluded {
                    int[] values = new int[] {1};
                }
                """);
        write("settings.gradle", "rootProject.name = 'embedded-eclipse-fixture'\n");
        write("eclipse-cleanups.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <profiles version="2">
                    <profile kind="CleanUpProfile" name="arrays" version="2">
                        <setting id="cleanup.array_with_curly" value="true"/>
                    </profile>
                </profiles>
                """);
        write("build.gradle", """
                plugins {
                    id 'java'
                    id 'io.github.nbauma109.static-analysis'
                }
                repositories {
                    mavenCentral()
                }
                java {
                    sourceCompatibility = JavaVersion.VERSION_1_8
                    targetCompatibility = JavaVersion.VERSION_1_8
                }
                sourceSets {
                    main {
                        java {
                            exclude '**/Excluded.java'
                        }
                    }
                }
                staticAnalysis {
                    profile = 'none'
                    eclipseEnabled = true
                    eclipseCleanupProfile = file('eclipse-cleanups.xml')
                }
                """);
        String before = Files.readString(main, StandardCharsets.UTF_8);

        BuildResult result = GradleRunner.create()
                .withProjectDir(projectDirectory.toFile())
                .withArguments("staticAnalysis", "staticAnalysisTests", "--stacktrace")
                .withPluginClasspath()
                .build();

        String output = result.getOutput();
        assertTrue(output.contains("src/main/java/example/Main.java:5:26 [eclipse:cleanup.array_with_curly]"),
                output);
        assertTrue(output.contains(
                "src/test/java/example/MainCheck.java:4:27 [eclipse:cleanup.array_with_curly]"), output);
        assertFalse(output.contains("Excluded.java"), output);
        assertEquals(before, Files.readString(main, StandardCharsets.UTF_8));
    }

    @Test
    void reportsRewriteCleanupsSelectedByTheProfile() throws IOException {
        Path main = write("src/main/java/example/Main.java", """
                package example;

                public class Main {
                    public static int sum(int count) {
                        int index = 0;
                        while (index < 10) {
                            index++;
                        }
                        int result = index + count;
                        return result;
                    }

                    public static int sign(int a, int b) {
                        if (a > 0) {
                            return 1;
                        }
                        if (b > 0) {
                            return 1;
                        }
                        return 0;
                    }
                }
                """);
        write("src/test/java/example/MainCheck.java", """
                package example;

                class MainCheck {
                    boolean named(String name) {
                        return name.equals("main");
                    }
                }
                """);
        write("settings.gradle", "rootProject.name = 'embedded-eclipse-rewrites'\n");
        write("eclipse-cleanups.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <profiles version="2">
                    <profile kind="CleanUpProfile" name="rewrites" version="2">
                        <setting id="cleanup.return_expression" value="true"/>
                        <setting id="cleanup.do_while_rather_than_while" value="true"/>
                        <setting id="cleanup.one_if_rather_than_duplicate_blocks_that_fall_through" value="true"/>
                        <setting id="cleanup.invert_equals" value="true"/>
                    </profile>
                </profiles>
                """);
        write("build.gradle", """
                plugins {
                    id 'java'
                    id 'io.github.nbauma109.static-analysis'
                }
                repositories {
                    mavenCentral()
                }
                java {
                    sourceCompatibility = JavaVersion.VERSION_1_8
                    targetCompatibility = JavaVersion.VERSION_1_8
                }
                staticAnalysis {
                    profile = 'none'
                    eclipseEnabled = true
                    eclipseCleanupProfile = file('eclipse-cleanups.xml')
                }
                """);
        String before = Files.readString(main, StandardCharsets.UTF_8);

        BuildResult result = GradleRunner.create()
                .withProjectDir(projectDirectory.toFile())
                .withArguments("staticAnalysis", "staticAnalysisTests", "--stacktrace")
                .withPluginClasspath()
                .build();

        String output = result.getOutput();
        for (String expected : List.of(
                "src/main/java/example/Main.java:6:9 [eclipse:cleanup.do_while_rather_than_while]",
                "src/main/java/example/Main.java:9:9 [eclipse:cleanup.return_expression]",
                "src/main/java/example/Main.java:14:9 "
                        + "[eclipse:cleanup.one_if_rather_than_duplicate_blocks_that_fall_through]",
                "src/test/java/example/MainCheck.java:5:16 [eclipse:cleanup.invert_equals]")) {
            assertTrue(output.contains(expected), output);
        }
        assertEquals(before, Files.readString(main, StandardCharsets.UTF_8));
    }

    @Test
    void reportsAnImmediatelyReturnedVariableOnceWhenSonarAlsoReportsIt() throws IOException {
        write("src/main/java/example/Main.java", """
                package example;

                public class Main {
                    public static int declared(int value) {
                        int result = value + 1;
                        return result;
                    }

                    public static String assigned(String value) {
                        String text = "";
                        text = value.trim();
                        return text;
                    }
                }
                """);
        write("settings.gradle", "rootProject.name = 'embedded-eclipse-returns'\n");
        write("eclipse-cleanups.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <profiles version="2">
                    <profile kind="CleanUpProfile" name="returns" version="2">
                        <setting id="cleanup.return_expression" value="true"/>
                    </profile>
                </profiles>
                """);
        String build = """
                plugins {
                    id 'java'
                    id 'io.github.nbauma109.static-analysis'
                }
                repositories {
                    mavenCentral()
                }
                staticAnalysis {
                    profile = 'none'
                    enabledRules = '%s'
                    eclipseEnabled = true
                    eclipseDuplicatePolicy = '%s'
                    eclipseCleanupProfile = file('eclipse-cleanups.xml')
                }
                """;
        String declared = "src/main/java/example/Main.java:5:9 [eclipse:cleanup.return_expression]";
        String assigned = "src/main/java/example/Main.java:11:9 [eclipse:cleanup.return_expression]";

        String preferred = analyzeReturns(build.formatted("java:S1488", "prefer-sonar"));
        assertTrue(preferred.contains("[java:S1488]"), preferred);
        assertFalse(preferred.contains(declared), preferred);
        assertTrue(preferred.contains(assigned), preferred);
        assertTrue(preferred.contains("Duplicate Eclipse findings suppressed: 1."), preferred);

        String both = analyzeReturns(build.formatted("java:S1488", "none"));
        assertTrue(both.contains("[java:S1488]"), both);
        assertTrue(both.contains(declared), both);
        assertTrue(both.contains("Duplicate Eclipse findings suppressed: 0."), both);

        String eclipseOnly = analyzeReturns(build.formatted("", "prefer-sonar"));
        assertFalse(eclipseOnly.contains("[java:S1488]"), eclipseOnly);
        assertTrue(eclipseOnly.contains(declared), eclipseOnly);
        assertTrue(eclipseOnly.contains("Duplicate Eclipse findings suppressed: 0."), eclipseOnly);
    }

    private String analyzeReturns(String build) throws IOException {
        write("build.gradle", build);
        return GradleRunner.create()
                .withProjectDir(projectDirectory.toFile())
                .withArguments("staticAnalysis", "--stacktrace")
                .withPluginClasspath()
                .build()
                .getOutput();
    }

    private Path write(String name, String contents) throws IOException {
        Path file = projectDirectory.resolve(name);
        Files.createDirectories(file.getParent());
        Files.writeString(file, contents, StandardCharsets.UTF_8);
        return file;
    }
}

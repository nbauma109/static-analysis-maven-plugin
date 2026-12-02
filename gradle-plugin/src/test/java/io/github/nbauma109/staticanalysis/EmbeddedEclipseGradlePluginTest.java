package io.github.nbauma109.staticanalysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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

    private Path write(String name, String contents) throws IOException {
        Path file = projectDirectory.resolve(name);
        Files.createDirectories(file.getParent());
        Files.writeString(file, contents, StandardCharsets.UTF_8);
        return file;
    }
}

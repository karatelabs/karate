package io.karatelabs.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The CLI in a Gradle and a Maven layout: a {@code karate-pom.json} holding only the reserved
 * {@code xplorer} key resolves the same report dir as no file, and a bare {@code karate} prints help.
 */
class PomLayoutTest {

    @ParameterizedTest
    @ValueSource(strings = {"build.gradle", "pom.xml"})
    void aPomHoldingOnlyXplorerBehavesAsNoFile(String buildFile, @TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve(buildFile), "");
        String buildDir = buildFile.equals("pom.xml") ? "target" : "build";
        Path reports = dir.resolve(buildDir).resolve("karate-reports");
        Files.writeString(dir.resolve("t.feature"), """
                Feature: t
                Scenario: one
                * def x = 1
                """);
        Path pom = dir.resolve("karate-pom.json");
        Files.writeString(pom, """
                { "xplorer": { "collections": ["api.postman_collection.json"] } }
                """);

        String ran = karate(dir, "run", "t.feature");
        assertTrue(Files.exists(reports.resolve("karate-summary.html")), buildDir + " with the pom: " + ran);
        String cleaned = karate(dir, "clean");
        assertFalse(Files.exists(reports), "cleaned " + buildDir + ": " + cleaned);
        assertTrue(cleaned.contains("Cleaned: karate-reports"), cleaned);
        String bare = karate(dir);
        assertTrue(bare.contains("Usage:"), "a bare karate prints help: " + bare);
        assertFalse(bare.contains("No test paths specified"), bare);

        Files.delete(pom);
        String ranWithout = karate(dir, "run", "t.feature");
        assertTrue(Files.exists(reports.resolve("karate-summary.html")), buildDir + " without the pom: " + ranWithout);
        String bareWithout = karate(dir);
        assertTrue(bareWithout.contains("Usage:"), bareWithout);
    }

    private static Path file(Path path) throws Exception {
        Files.createDirectories(path.getParent());
        return Files.writeString(path, "x");
    }

    private static void feature(Path path) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, "Feature: f\nScenario: s\n* def a = 1\n");
    }

    @Test
    void cleanDeletesTheDirTheReportsAreWrittenTo(@TempDir Path dir) throws Exception {
        feature(dir.resolve("project/checks/one.feature"));
        Path stale = file(dir.resolve("reports/stale.txt"));
        Path besideTheFeatures = file(dir.resolve("project/reports/keep.txt"));
        String ran = karate(dir, "run", "-w", "project", "--clean", "-B", "false", "-o", "reports", "checks");
        assertFalse(Files.exists(stale), ran);
        assertTrue(Files.exists(dir.resolve("reports/karate-summary.html")), ran);
        assertTrue(Files.exists(besideTheFeatures), ran);

        // karate.options has the last word on the output dir
        stale = file(dir.resolve("actual/stale.txt"));
        Path notTheOutput = file(dir.resolve("reports/keep.txt"));
        ran = karate(dir, Map.of("KARATE_OPTIONS", "-o actual"),
                "run", "-w", "project", "--clean", "-B", "false", "-o", "reports", "checks");
        assertFalse(Files.exists(stale), ran);
        assertTrue(Files.exists(dir.resolve("actual/karate-summary.html")), ran);
        assertTrue(Files.exists(notTheOutput), ran);
    }

    @Test
    void cleanLeavesTheReportsWhenThereIsNothingToRun(@TempDir Path dir) throws Exception {
        Path last = file(dir.resolve("reports/last.txt"));
        String ran = karate(dir, "run", "--clean", "-o", "reports", "misspelled");
        assertTrue(Files.exists(last), ran);
    }

    @ParameterizedTest
    @ValueSource(strings = {"run --clean -B false one.feature -o", "clean -o"})
    @DisabledOnOs(OS.WINDOWS)
    void cleanDoesNotFollowLinksNorDeleteAFile(String command, @TempDir Path dir) throws Exception {
        feature(dir.resolve("one.feature"));
        Path outside = file(dir.resolve("outside/keep.txt"));
        Path nested = file(dir.resolve("reports/nested/stale.txt")).resolveSibling("link");
        Files.createSymbolicLink(nested, outside.getParent());
        Files.createSymbolicLink(dir.resolve("linked"), outside.getParent());
        Path notes = file(dir.resolve("notes.txt"));

        String ran = karate(dir, (command + " reports").split(" "));
        assertFalse(Files.exists(nested), ran);
        assertTrue(Files.exists(outside), ran);
        ran = karate(dir, (command + " linked/.").split(" "));
        assertTrue(Files.exists(outside), ran);
        // link/.. is the parent of what the link points at
        Files.createDirectories(dir.resolve("elsewhere/deep"));
        Files.createSymbolicLink(dir.resolve("link"), dir.resolve("elsewhere/deep"));
        Path meant = file(dir.resolve("elsewhere/reports/stale.txt"));
        Path notMeant = file(dir.resolve("reports/keep.txt"));
        ran = karate(dir, (command + " link/../reports").split(" "));
        assertFalse(Files.exists(meant), ran);
        assertTrue(Files.exists(notMeant), ran);
        ran = karate(dir, (command + " linked").split(" "));
        assertTrue(Files.exists(outside), ran);
        ran = karate(dir, (command + " notes.txt").split(" "));
        assertTrue(Files.isRegularFile(notes), ran);
    }

    @ParameterizedTest
    @ValueSource(strings = {"run --clean -B false one.feature -o", "clean -o"})
    void cleanRefusesADirThatHoldsTheProject(String command, @TempDir Path temp) throws Exception {
        Path dir = Files.createDirectories(temp.resolve("parent/project"));
        feature(dir.resolve("one.feature"));
        Files.createDirectories(dir.resolve("sub"));
        Path beside = file(temp.resolve("parent/keep.txt"));
        for (String output : List.of(".", "..", "sub/..", dir.toString())) {
            String ran = karate(dir, (command + " " + output).split(" "));
            assertTrue(Files.exists(dir.resolve("one.feature")), output + ": " + ran);
            assertTrue(Files.exists(beside), output + ": " + ran);
            assertTrue(ran.contains("holds the project"), output + ": " + ran);
        }
    }

    @Test
    void cleanRefusesTheWorkingDir(@TempDir Path dir) throws Exception {
        feature(dir.resolve("project/checks/one.feature"));
        karate(dir, "run", "-w", "project", "--clean", "-B", "false", "-o", "project", "checks");
        assertTrue(Files.exists(dir.resolve("project/checks/one.feature")));
        karate(dir, "clean", "-w", "project", "-o", "project");
        assertTrue(Files.exists(dir.resolve("project/checks/one.feature")));
    }

    @Test
    void cleanRefusesABackupOrTempDirThatHoldsTheProject(@TempDir Path temp) throws Exception {
        for (String name : List.of("project_backup", "karate-temp")) {
            Path source = file(temp.resolve(name).resolve("keep.txt"));
            String ran = karate(source.getParent(), "clean", "-o", temp.resolve("project").toString());
            assertTrue(Files.exists(source), ran);
        }
    }

    @Test
    void cleanWithAPomThatCannotBeReadDeletesNothing(@TempDir Path dir) throws Exception {
        Path report = file(dir.resolve("target/karate-reports/keep.txt"));
        Files.writeString(dir.resolve("karate-pom.json"), "{ \"output\": ");
        String ran = karate(dir, "clean");
        assertTrue(Files.exists(report), ran);
        assertTrue(ran.contains("--no-pom"), ran);
        ran = karate(dir, "clean", "--no-pom", "-p", "ignored.json");
        assertFalse(Files.exists(report), ran);
        report = file(report);
        Files.delete(dir.resolve("karate-pom.json"));
        ran = karate(dir, "clean", "-p", "misspelled.json");
        assertTrue(Files.exists(report), ran);
    }

    /** Runs the CLI in its own JVM with {@code dir} as the working dir and returns its combined output. */
    private static String karate(Path dir, String... args) throws Exception {
        return karate(dir, Map.of(), args);
    }

    private static String karate(Path dir, Map<String, String> env, String... args) throws Exception {
        String javaBin = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classPath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        List<String> command = new ArrayList<>(List.of(javaBin, "-cp", classPath, "io.karatelabs.Main"));
        command.addAll(List.of(args));
        ProcessBuilder builder = new ProcessBuilder(command);
        // settings of the machine the tests run on must not choose what --clean deletes
        builder.environment().keySet().removeIf(name -> List.of("KARATE_OPTIONS", "KARATE_ENV", "KARATE_CONFIG_DIR",
                "JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS").contains(name.toUpperCase(Locale.ROOT)));
        builder.environment().putAll(env);
        Process process = builder
                .directory(dir.toFile())
                .redirectErrorStream(true)
                .redirectOutput(new File(dir.toFile(), "out.txt"))
                .start();
        assertTrue(process.waitFor(60, TimeUnit.SECONDS), "the CLI exited");
        return Files.readString(dir.resolve("out.txt"));
    }

}

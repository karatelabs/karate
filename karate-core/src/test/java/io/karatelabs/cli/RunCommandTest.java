/*
 * The MIT License
 *
 * Copyright 2025 Karate Labs Inc.
 */
package io.karatelabs.cli;

import io.karatelabs.common.ResourceNotFoundException;
import io.karatelabs.common.FileUtils;
import io.karatelabs.core.RunEvent;
import io.karatelabs.core.RunListener;
import io.karatelabs.core.Suite;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RunCommandTest {

    @Test
    void testRepeatablePathOption() {
        RunCommand cmd = new RunCommand();
        new CommandLine(cmd).parseArgs(
                "-P", "classpath:com/comp/commission",
                "-P", "classpath:com/comp/statement"
        );
        assertEquals(2, cmd.pathOptions.size());
        assertEquals("classpath:com/comp/commission", cmd.pathOptions.get(0));
        assertEquals("classpath:com/comp/statement", cmd.pathOptions.get(1));
        assertNull(cmd.paths);
    }

    @Test
    void testLongFormPathOption() {
        RunCommand cmd = new RunCommand();
        new CommandLine(cmd).parseArgs(
                "--path", "features/a",
                "--path", "features/b",
                "--path", "features/c"
        );
        assertEquals(3, cmd.pathOptions.size());
    }

    @Test
    void testPositionalAndPathOptionMerge() throws Exception {
        RunCommand cmd = new RunCommand();
        new CommandLine(cmd).parseArgs(
                "-P", "classpath:com/comp/commission",
                "features/positional"
        );
        assertEquals(1, cmd.pathOptions.size());
        assertEquals(1, cmd.paths.size());

        java.lang.reflect.Method m = RunCommand.class.getDeclaredMethod("resolvePaths");
        m.setAccessible(true);
        @SuppressWarnings("unchecked")
        java.util.List<String> merged = (java.util.List<String>) m.invoke(cmd);
        assertEquals(2, merged.size());
        assertEquals("features/positional", merged.get(0));
        assertEquals("classpath:com/comp/commission", merged.get(1));
    }

    @Test
    void testPathOptionsNullWhenNotProvided() {
        RunCommand cmd = new RunCommand();
        new CommandLine(cmd).parseArgs("features/");
        assertNull(cmd.pathOptions);
        assertEquals(1, cmd.paths.size());
    }

    @Test
    void testCommaSeparatedPathOption() {
        RunCommand cmd = new RunCommand();
        new CommandLine(cmd).parseArgs(
                "--path", "classpath:com/comp/commission,classpath:com/comp/statement"
        );
        assertEquals(2, cmd.pathOptions.size());
        assertEquals("classpath:com/comp/commission", cmd.pathOptions.get(0));
        assertEquals("classpath:com/comp/statement", cmd.pathOptions.get(1));
    }

    @Test
    void testMixedRepeatedAndCommaSeparated() {
        RunCommand cmd = new RunCommand();
        new CommandLine(cmd).parseArgs(
                "-P", "a,b",
                "-P", "c"
        );
        assertEquals(3, cmd.pathOptions.size());
        assertEquals("a", cmd.pathOptions.get(0));
        assertEquals("b", cmd.pathOptions.get(1));
        assertEquals("c", cmd.pathOptions.get(2));
    }

    public static class NoopListener implements RunListener {
        @Override
        public boolean onEvent(RunEvent event) {
            return true;
        }
    }

    private static Path writeFeature(Path dir, String name) throws Exception {
        return Files.writeString(dir.resolve(name), """
            Feature: minimal

            Scenario: one
              * def x = 1
              * match x == 1
            """);
    }

    private static String json(Path path) {
        return path.toString().replace("\\", "\\\\");
    }

    @Test
    void testPomPathsAndListenersRegisteredOnce(@TempDir Path dir) throws Exception {
        Path feature = writeFeature(dir, "minimal.feature");
        Files.writeString(dir.resolve(RunCommand.DEFAULT_POM_FILE), """
            {
              "paths": ["%s"],
              "listeners": ["%s"]
            }
            """.formatted(json(feature), NoopListener.class.getName()));
        RunCommand cmd = new RunCommand();
        new CommandLine(cmd).parseArgs("-w", dir.toString());
        cmd.loadPom();
        Suite suite = cmd.toBuilder().buildSuite();
        assertEquals(1, suite.features.size());
        assertEquals(1, suite.listeners.size());
    }

    @Test
    void testCliPathsReplacePomPaths(@TempDir Path dir) throws Exception {
        Path fromPom = writeFeature(dir, "from-pom.feature");
        Path fromCli = writeFeature(dir, "from-cli.feature");
        Files.writeString(dir.resolve(RunCommand.DEFAULT_POM_FILE), """
            {
              "paths": ["%s"]
            }
            """.formatted(json(fromPom)));
        RunCommand cmd = new RunCommand();
        new CommandLine(cmd).parseArgs("-w", dir.toString(), fromCli.toString());
        cmd.loadPom();
        Suite suite = cmd.toBuilder().buildSuite();
        assertEquals(1, suite.features.size());
        assertEquals(fromCli, suite.features.get(0).getResource().getPath());
    }

    private static RunCommand parsed(String... args) {
        RunCommand cmd = new RunCommand();
        new CommandLine(cmd).parseArgs(args);
        cmd.loadPom();
        return cmd;
    }

    private static Path writePom(Path dir, String json) throws Exception {
        return Files.writeString(dir.resolve("my-pom.json"), json);
    }

    @Test
    void testPomPathsFoundBesideThePomRunAsIfItsDirWasTheWorkingDir(@TempDir Path dir) throws Exception {
        writeFeature(Files.createDirectories(dir.resolve("pom-checks")), "one.feature");
        Files.writeString(dir.resolve("karate-config.js"), "function fn(){ return { a: 1 } }");
        for (String path : List.of("pom-checks", "pom-checks/one.feature:3")) {
            Path pom = writePom(dir, "{ \"paths\": [\"" + path + "\"] }");
            Suite suite = parsed("-p", pom.toString()).toBuilder().buildSuite();
            assertEquals(1, suite.features.size(), path);
            assertEquals(dir.toRealPath(), suite.getWorkingDir(), path);
        }
        // the config beside the pom is the one in use
        Files.writeString(dir.resolve("pom-checks/one.feature"), "Feature: f\nScenario: s\n* match a == 1\n");
        Path pom = writePom(dir, "{ \"paths\": [\"pom-checks\"] }");
        assertEquals(0, new CommandLine(new RunCommand()).execute("-p", pom.toString(), "-o", dir.resolve("out").toString()));
    }

    @Test
    void testPomDirIsNotTheWorkingDirWhenThePomPathsAreFoundWithoutIt(@TempDir Path dir) throws Exception {
        // karate run -p ci/pom.json from the project root: karate-config.js is still the project root's
        writeFeature(dir, "one.feature");
        Path absolute = writeFeature(dir, "two.feature");
        Path cwd = FileUtils.WORKING_DIR.toPath();
        Files.createDirectories(dir.resolve("src/main"));
        for (String path : List.of("src/main", json(absolute))) {
            Path pom = writePom(dir, "{ \"paths\": [\"" + path + "\"] }");
            assertEquals(cwd, parsed("-p", pom.toString()).toBuilder().buildSuite().getWorkingDir(), path);
        }
        Path pom = writePom(dir, "{ \"paths\": [\"one.feature\"] }");
        assertEquals(cwd, parsed("-p", pom.toString(), absolute.toString()).toBuilder().buildSuite().getWorkingDir(), "paths from the CLI");
        Path declared = writePom(dir, "{ \"paths\": [\"one.feature\"], \"workingDir\": \"src\" }");
        assertThrows(ResourceNotFoundException.class, () -> parsed("-p", declared.toString()).toBuilder().buildSuite(), "the declared workingDir wins");
    }

    @Test
    void testAbsolutePomPathHasNoSayInWhetherThePomDirIsTheWorkingDir(@TempDir Path dir) throws Exception {
        String absolute = json(writeFeature(dir, "shared.feature"));
        Path project = Files.createDirectories(dir.resolve("project"));
        writeFeature(Files.createDirectories(project.resolve("pom-checks")), "one.feature");
        for (String paths : List.of("\"" + absolute + "\", \"pom-checks\"", "\"pom-checks\", \"" + absolute + "\"")) {
            Path pom = writePom(project, "{ \"paths\": [" + paths + "] }");
            Suite suite = parsed("-p", pom.toString()).toBuilder().buildSuite();
            assertEquals(2, suite.features.size(), paths);
            assertEquals(project.toRealPath(), suite.getWorkingDir(), paths);
        }
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void testPomDirIsTheOneThePomWasReadFrom(@TempDir Path dir) throws Exception {
        // link/.. is the parent of what the link points at, not the folder the link is in
        Path project = Files.createDirectories(dir.resolve("project"));
        writeFeature(Files.createDirectories(project.resolve("pom-checks")), "one.feature");
        writePom(project, "{ \"paths\": [\"pom-checks\"] }");
        Path link = Files.createSymbolicLink(Files.createDirectories(dir.resolve("work")).resolve("link"),
                Files.createDirectories(project.resolve("sub")));
        Suite suite = parsed("-p", link + "/../my-pom.json").toBuilder().buildSuite();
        assertEquals(project.toRealPath(), suite.getWorkingDir());
    }

    @Test
    void testPomNamedOnTheCommandLineThatCannotBeReadIsAConfigurationError(@TempDir Path dir) throws Exception {
        Path broken = writePom(dir, "{ \"paths\": [");
        String feature = writeFeature(dir, "one.feature").toString();
        for (String pom : List.of(dir.resolve("nope.json").toString(), broken.toString())) {
            assertEquals(2, new CommandLine(new RunCommand()).execute("-p", pom));
            assertEquals(2, new CommandLine(new RunCommand()).execute("-p", pom, feature));
        }
    }

    @Test
    void testUnreadablePomThatWasNotNamedIsAConfigurationErrorToo(@TempDir Path dir) throws Exception {
        String feature = writeFeature(dir, "one.feature").toString();
        String out = dir.resolve("out").toString();
        Files.writeString(dir.resolve(RunCommand.DEFAULT_POM_FILE), "{ \"paths\": [");
        assertEquals(2, new CommandLine(new RunCommand()).execute("-w", dir.toString()));
        assertEquals(2, new CommandLine(new RunCommand()).execute("-w", dir.toString(), "-o", out, feature));
        assertEquals(0, new CommandLine(new RunCommand()).execute("-w", dir.toString(), "-o", out, "--no-pom", feature));
    }

}

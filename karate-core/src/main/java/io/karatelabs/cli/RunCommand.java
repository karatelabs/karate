/*
 * The MIT License
 *
 * Copyright 2025 Karate Labs Inc.
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in
 * all copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
 * THE SOFTWARE.
 */
package io.karatelabs.cli;

import io.karatelabs.output.Console;
import io.karatelabs.output.LogContext;
import io.karatelabs.core.Globals;
import io.karatelabs.core.KaratePom;
import io.karatelabs.core.Runner;
import io.karatelabs.core.SuiteResult;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

/**
 * The 'run' subcommand for executing Karate tests.
 * <p>
 * Usage examples:
 * <pre>
 * # Run all tests (uses karate-pom.json if present)
 * karate run
 *
 * # Run specific paths (inherits other settings from karate-pom.json)
 * karate run src/test/resources
 *
 * # Run with specific tags and environment
 * karate run -t @smoke -e dev src/test/resources
 *
 * # Run with custom pom file
 * karate run -p custom-pom.json
 *
 * # Run ignoring karate-pom.json
 * karate run --no-pom src/test/resources
 * </pre>
 */
@Command(
        name = "run",
        mixinStandardHelpOptions = true,
        description = "Run Karate tests"
)
public class RunCommand implements Callable<Integer> {

    public static final String DEFAULT_POM_FILE = "karate-pom.json";

    @Parameters(
            description = "Feature files or directories to run",
            arity = "0..*"
    )
    List<String> paths;

    @Option(
            names = {"-P", "--path"},
            split = ",",
            description = "Feature file or directory to run. Repeatable and/or comma-separated. "
                    + "Combines with any positional paths. "
                    + "For paths containing commas, use the repeated form."
    )
    List<String> pathOptions;

    @Option(
            names = {"-t", "--tags"},
            description = "Tag expression to filter scenarios (e.g., '@smoke', '~@slow')"
    )
    List<String> tags;

    @Option(
            names = {"-T", "--threads"},
            description = "Number of parallel threads (default: 1)"
    )
    Integer threads;

    @Option(
            names = {"-e", "--env"},
            description = "Value of 'karate.env'"
    )
    String env;

    @Option(
            names = {"-n", "--name"},
            description = "Scenario name filter (exact match, leading/trailing whitespace ignored). "
                    + "Bypasses tag filters so @ignore/@env do not exclude the match."
    )
    String scenarioName;

    @Option(
            names = {"-o", "--output"},
            description = "Output directory for reports (default: target/karate-reports)"
    )
    String outputDir;

    @Option(
            names = {"-g", "--configdir"},
            description = "Directory containing karate-config.js"
    )
    String configDir;

    @Option(
            names = {"-w", "--workdir"},
            description = "Working directory for relative path resolution (default: current directory)"
    )
    String workingDir;

    @Option(
            names = {"-C", "--clean"},
            description = "Clean output directory before running"
    )
    Boolean clean;

    @Option(
            names = {"-B", "--backup-reportdir"},
            defaultValue = "true",
            fallbackValue = "true",
            arity = "0..1",
            description = "Backup report directory before running tests (default: true)"
    )
    Boolean backup;

    @Option(
            names = {"-D", "--dryrun"},
            description = "Dry run mode (parse but don't execute)"
    )
    Boolean dryRun;

    @Option(
            names = {"-p", "--pom"},
            description = "Path to project file (default: karate-pom.json)"
    )
    String pomFile;

    @Option(
            names = {"--no-pom"},
            description = "Ignore karate-pom.json even if present"
    )
    boolean noPom;

    @Option(
            names = {"--log-report"},
            description = "Threshold for what gets captured into reports (HTML/JSONL/etc): "
                    + "trace, debug, info, warn, error (default: debug)"
    )
    String logReport;

    @Option(
            names = {"--log-console"},
            description = "Threshold for SLF4J/console output via Logback: "
                    + "trace, debug, info, warn, error, off/none (default: info)"
    )
    String logConsole;

    @Option(
            names = {"-f", "--format"},
            split = ",",
            description = "Comma-separated output formats. Use ~ to disable. "
                    + "e.g. '-f ~html,cucumber:json' "
                    + "Formats: html (default), cucumber:json, junit:xml, karate:jsonl"
    )
    List<String> formats;

    @Option(
            names = {"--listener"},
            split = ",",
            description = "Comma-separated RunListener class names (must have no-arg constructor)"
    )
    List<String> listeners;

    @Option(
            names = {"--listener-factory"},
            split = ",",
            description = "Comma-separated RunListenerFactory class names (must have no-arg constructor). "
                    + "Creates per-thread listener instances."
    )
    List<String> listenerFactories;

    // Loaded pom config
    private KaratePom pom;

    @Override
    public Integer call() {
        // Set console (SLF4J) log level early so Logback respects it for any subsequent logging.
        if (logConsole != null) {
            LogContext.setRuntimeLogLevel(logConsole);
        }

        // Load pom file (unless --no-pom)
        if (!noPom) {
            loadPom();
            if (pomFile != null && pom == null) {
                // named on the command line: running without it would run something else, or nothing
                return 2;
            }
        }

        // Resolve effective values (CLI overrides pom)
        List<String> effectivePaths = resolvePaths();
        String effectiveOutputDir = resolveOutputDir();
        String effectiveWorkingDir = resolveWorkingDir();
        int effectiveThreads = resolveThreads();
        boolean effectiveClean = resolveClean();

        // Clean output directory if requested
        if (effectiveClean) {
            cleanOutputDir(effectiveOutputDir, effectiveWorkingDir);
        }

        // Check if paths are provided
        if (effectivePaths == null || effectivePaths.isEmpty()) {
            Console.println(Console.yellow("No test paths specified."));
            Console.println("Usage: karate run [options] <paths...>");
            Console.println("       karate run -p karate-pom.json");
            Console.println("Run 'karate run --help' for more information.");
            return 0;
        }

        // Build and run
        try {
            SuiteResult result = toBuilder().parallel(effectiveThreads);
            return result.isFailed() ? 1 : 0;
        } catch (Exception e) {
            Console.println(Console.fail("Error: " + e.getMessage()));
            e.printStackTrace();
            return 3;
        }
    }

    /**
     * The merged CLI + pom configuration, every field resolved here with the CLI value winning.
     * The pom is deliberately not applied wholesale via KaratePom.applyTo first: path() and
     * listenerFactory() accumulate, so a pom path or listener would then be registered twice.
     */
    Runner.Builder toBuilder() {
        Runner.Builder builder = Runner.builder();
        builder.path(resolvePaths());
        builder.outputDir(resolveOutputDir());

        if (resolveDryRun()) {
            builder.dryRun(true);
        }

        if (env != null) {
            builder.karateEnv(env);
        } else if (pom != null && pom.getEnv() != null) {
            builder.karateEnv(pom.getEnv());
        }

        if (tags != null && !tags.isEmpty()) {
            builder.tags(tags.toArray(new String[0]));
        } else if (pom != null && !pom.getTags().isEmpty()) {
            builder.tags(pom.getTags().toArray(new String[0]));
        }

        if (scenarioName != null) {
            builder.scenarioName(scenarioName);
        } else if (pom != null && pom.getScenarioName() != null) {
            builder.scenarioName(pom.getScenarioName());
        }

        if (configDir != null) {
            builder.configDir(configDir);
        } else if (pom != null && pom.getConfigDir() != null) {
            builder.configDir(pom.getConfigDir());
        }

        String effectiveWorkingDir = resolveWorkingDir();
        if (effectiveWorkingDir != null) {
            builder.workingDir(effectiveWorkingDir);
        } else {
            builder.workingDirForPaths(pomDirIfItHoldsThePomPaths());
        }

        builder.backupOutputDir(resolveBackup());

        // Log levels (CLI overrides pom)
        String effectiveLogReport = resolveLogReport();
        if (effectiveLogReport != null) {
            builder.logLevel(effectiveLogReport);
        }
        String effectiveLogConsole = resolveLogConsole();
        if (effectiveLogConsole != null) {
            builder.consoleLevel(effectiveLogConsole);
        }

        // Output formats (HTML is default on, others default off)
        // CLI -f flag overrides pom settings
        if (formats != null) {
            builder.outputHtmlReport(isFormatEnabled("html", true));
            builder.outputCucumberJson(isFormatEnabled("cucumber:json", false));
            builder.outputJunitXml(isFormatEnabled("junit:xml", false));
            builder.outputJsonLines(isFormatEnabled("karate:jsonl", false));
        } else if (pom != null) {
            KaratePom.OutputPom output = pom.getOutput();
            builder.outputHtmlReport(output.isHtml());
            builder.outputCucumberJson(output.isCucumberJson());
            builder.outputJunitXml(output.isJunitXml());
            builder.outputJsonLines(output.isJsonLines());
        }

        // Listeners (CLI overrides pom)
        List<String> effectiveListeners = resolveListeners();
        if (effectiveListeners != null) {
            for (String className : effectiveListeners) {
                builder.listenerFactory(className);  // handles both RunListener and RunListenerFactory
            }
        }

        List<String> effectiveListenerFactories = resolveListenerFactories();
        if (effectiveListenerFactories != null) {
            for (String className : effectiveListenerFactories) {
                builder.listenerFactory(className);
            }
        }

        return builder;
    }

    void loadPom() {
        String file = pomFile != null ? pomFile : DEFAULT_POM_FILE;
        Path pomPath;

        // If workdir specified, look for pom there
        if (workingDir != null) {
            pomPath = Path.of(workingDir).resolve(file);
        } else {
            pomPath = Path.of(file);
        }

        if (Files.exists(pomPath)) {
            try {
                pom = KaratePom.load(pomPath);
                Console.println(Console.info(pomPath.getFileName() + " loaded"));
            } catch (Exception e) {
                Console.println(Console.warn("Failed to load pom: " + e.getMessage()));
            }
        } else if (pomFile != null) {
            Console.println(Console.fail("Error: cannot find project file: " + pomPath));
        }
    }

    private List<String> resolvePaths() {
        List<String> combined = new ArrayList<>();
        if (paths != null) {
            combined.addAll(paths);
        }
        if (pathOptions != null) {
            combined.addAll(pathOptions);
        }
        if (!combined.isEmpty()) {
            return combined;
        }
        if (pom != null && !pom.getPaths().isEmpty()) {
            return pom.getPaths();
        }
        return null;
    }

    private String resolveOutputDir() {
        if (outputDir != null) {
            return outputDir;
        }
        if (pom != null && pom.getOutput().getDir() != null) {
            return pom.getOutput().getDir();
        }
        // Default: detect build tool (Gradle uses "build", Maven uses "target")
        return io.karatelabs.common.FileUtils.getBuildDir() + "/karate-reports";
    }

    private String resolveWorkingDir() {
        if (workingDir != null) {
            return workingDir;
        }
        if (pom != null && pom.getWorkingDir() != null) {
            return pom.getWorkingDir();
        }
        return null;
    }

    /**
     * The dir of the {@code --pom} file, when the relative paths in it exist there and none exists in
     * the process directory: {@code -p other/karate-pom.json} then runs as {@code -w other} does, with
     * that project's karate-config.js. Null in every other case, so a pom kept in a sub-folder
     * ({@code -p ci/pom.json}) with paths relative to the process directory keeps its config there.
     */
    private Path pomDirIfItHoldsThePomPaths() {
        if (pomFile == null || pom == null || resolvePaths() != pom.getPaths()) {
            return null;
        }
        Path pomDir;
        try {
            // as the file system sees it: normalize() would take link/.. for the folder the link is in
            pomDir = Path.of(pomFile).toAbsolutePath().getParent().toRealPath();
        } catch (IOException e) {
            return null;
        }
        boolean found = false;
        for (String path : pom.getPaths()) {
            if (path.isEmpty() || path.startsWith("classpath:")) {
                continue;
            }
            File file = new File(path.replaceFirst("(\\.feature)(:\\d+)+$", "$1"));
            if (file.isAbsolute()) {
                continue;
            }
            if (file.exists()) {
                return null;
            }
            found = found || new File(pomDir.toFile(), file.getPath()).exists();
        }
        return found ? pomDir : null;
    }

    private int resolveThreads() {
        if (threads != null) {
            return threads;
        }
        if (pom != null && pom.getThreads() > 0) {
            return pom.getThreads();
        }
        return 1;
    }

    private boolean resolveClean() {
        if (clean != null) {
            return clean;
        }
        if (pom != null) {
            return pom.isClean();
        }
        return false;
    }

    private boolean resolveDryRun() {
        if (dryRun != null) {
            return dryRun;
        }
        if (pom != null) {
            return pom.isDryRun();
        }
        return false;
    }

    private boolean resolveBackup() {
        if (backup != null) {
            return backup;
        }
        // Note: KaratePom doesn't support backup yet
        // Default is true (matches v1 behavior)
        return true;
    }

    private String resolveLogReport() {
        if (logReport != null) {
            return logReport;
        }
        if (pom != null && pom.getLogging() != null && pom.getLogging().getReport() != null) {
            return pom.getLogging().getReport();
        }
        return null; // Use default (DEBUG)
    }

    private String resolveLogConsole() {
        if (logConsole != null) {
            return logConsole;
        }
        if (pom != null && pom.getLogging() != null && pom.getLogging().getConsole() != null) {
            return pom.getLogging().getConsole();
        }
        return null; // Inherit from logback.xml (typically INFO)
    }

    private List<String> resolveListeners() {
        if (listeners != null && !listeners.isEmpty()) {
            return listeners;
        }
        if (pom != null && !pom.getListeners().isEmpty()) {
            return pom.getListeners();
        }
        return null;
    }

    private List<String> resolveListenerFactories() {
        if (listenerFactories != null && !listenerFactories.isEmpty()) {
            return listenerFactories;
        }
        if (pom != null && !pom.getListenerFactories().isEmpty()) {
            return pom.getListenerFactories();
        }
        return null;
    }

    private boolean isFormatEnabled(String format, boolean defaultValue) {
        return isFormatEnabled(formats, format, defaultValue);
    }

    /**
     * Check if a format is enabled based on the -f/--format flag.
     * Supports negation with ~ prefix (e.g., ~html disables html).
     * Reused by {@link io.karatelabs.core.KarateOptionsHandler} when parsing
     * the {@code karate.options} system property.
     *
     * @param formats      the parsed formats list (may be null)
     * @param format       the format name (e.g., "html", "cucumber:json")
     * @param defaultValue the default value if format not mentioned
     * @return true if format is enabled
     */
    public static boolean isFormatEnabled(List<String> formats, String format, boolean defaultValue) {
        if (formats == null) {
            return defaultValue;
        }
        if (formats.contains("~" + format)) {
            return false;
        }
        if (formats.contains(format)) {
            return true;
        }
        return defaultValue;
    }

    /**
     * Run with paths provided externally (for legacy command handling).
     *
     * @param legacyPaths paths from legacy command invocation
     * @return exit code
     */
    public Integer runWithPaths(List<String> legacyPaths) {
        this.paths = legacyPaths;
        return call();
    }

    private void cleanOutputDir(String dir, String workDir) {
        Path output;
        if (workDir != null) {
            output = Path.of(workDir).resolve(dir);
        } else {
            output = Path.of(dir);
        }

        if (Files.exists(output)) {
            try {
                deleteDirectory(output.toFile());
                Console.println(Console.info("Cleaned: " + output));
            } catch (Exception e) {
                Console.println(Console.warn("Failed to clean output directory: " + e.getMessage()));
            }
        }
    }

    private void deleteDirectory(File dir) {
        File[] files = dir.listFiles();
        if (files != null) {
            for (File file : files) {
                if (file.isDirectory()) {
                    deleteDirectory(file);
                } else {
                    file.delete();
                }
            }
        }
        dir.delete();
    }

    // ========== Getters for programmatic access ==========

    public List<String> getPaths() {
        return paths;
    }

    public List<String> getTags() {
        return tags;
    }

    public Integer getThreads() {
        return threads;
    }

    public String getEnv() {
        return env;
    }

    public String getScenarioName() {
        return scenarioName;
    }

    public String getOutputDir() {
        return outputDir;
    }

    public String getConfigDir() {
        return configDir;
    }

    public Boolean isDryRun() {
        return dryRun;
    }

    public String getPomFile() {
        return pomFile;
    }

    public String getWorkingDir() {
        return workingDir;
    }

    public List<String> getPathOptions() {
        return pathOptions;
    }

    public List<String> getFormats() {
        return formats;
    }

    public String getLogReport() {
        return logReport;
    }

    public String getLogConsole() {
        return logConsole;
    }

}

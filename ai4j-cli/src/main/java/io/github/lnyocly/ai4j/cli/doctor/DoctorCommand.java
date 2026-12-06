package io.github.lnyocly.ai4j.cli.doctor;

import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.tui.TerminalIO;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * CLI handler for {@code ai4j doctor [--json] [--export <path>] [--workspace <dir>]}.
 */
public final class DoctorCommand {

    private final Map<String, String> env;
    private final Properties properties;
    private final Path currentDirectory;

    public DoctorCommand(Map<String, String> env, Properties properties, Path currentDirectory) {
        this.env = env;
        this.properties = properties;
        this.currentDirectory = currentDirectory == null
                ? Paths.get(".").toAbsolutePath().normalize()
                : currentDirectory.toAbsolutePath().normalize();
    }

    public int run(List<String> args, TerminalIO terminal) {
        boolean jsonMode = false;
        boolean help = false;
        String exportPathRaw = null;
        String workspaceRaw = null;

        try {
            if (args != null) {
                for (int i = 0; i < args.size(); i++) {
                    String arg = args.get(i);
                    if ("-h".equals(arg) || "--help".equals(arg)) {
                        help = true;
                        continue;
                    }
                    if ("--json".equals(arg)) {
                        jsonMode = true;
                        continue;
                    }
                    if ("--export".equals(arg)) {
                        if (i + 1 >= args.size()) {
                            throw new IllegalArgumentException("Missing path after --export");
                        }
                        exportPathRaw = args.get(++i);
                        continue;
                    }
                    if (arg.startsWith("--export=")) {
                        exportPathRaw = arg.substring("--export=".length());
                        continue;
                    }
                    if ("--workspace".equals(arg)) {
                        if (i + 1 >= args.size()) {
                            throw new IllegalArgumentException("Missing directory after --workspace");
                        }
                        workspaceRaw = args.get(++i);
                        continue;
                    }
                    if (arg.startsWith("--workspace=")) {
                        workspaceRaw = arg.substring("--workspace=".length());
                        continue;
                    }
                    throw new IllegalArgumentException("Unsupported doctor argument: " + arg);
                }
            }

            if (help) {
                printHelp(terminal);
                return 0;
            }

            Path workspace = (workspaceRaw == null || workspaceRaw.trim().isEmpty())
                    ? currentDirectory
                    : Paths.get(workspaceRaw.trim()).toAbsolutePath().normalize();

            Ai4jDoctorService doctorService = new Ai4jDoctorService();
            if (exportPathRaw != null && !exportPathRaw.trim().isEmpty()) {
                Path exportTarget = Paths.get(exportPathRaw.trim()).toAbsolutePath().normalize();
                Map<String, Object> exported = doctorService.exportRedactedBundle(
                        exportTarget, workspace, env, properties);
                if (jsonMode) {
                    terminal.println(CliJson.toPrettyJson(exported));
                } else {
                    terminal.println("Redacted diagnostic bundle saved to: " + exported.get("path")
                            + " (" + exported.get("sizeBytes") + " bytes)");
                }
                return 0;
            }

            Map<String, Object> report = doctorService.runChecks(workspace, env, properties);
            if (jsonMode) {
                terminal.println(CliJson.toPrettyJson(report));
            } else {
                terminal.println(Ai4jDoctorService.formatHumanReport(report));
            }
            return Ai4jDoctorService.STATUS_FAIL.equals(report.get("overallStatus")) ? 1 : 0;
        } catch (IllegalArgumentException ex) {
            terminal.errorln("Argument error: " + ex.getMessage());
            printHelp(terminal);
            return 2;
        } catch (Exception ex) {
            terminal.errorln("Doctor failed: " + (ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage()));
            return 1;
        }
    }

    private void printHelp(TerminalIO terminal) {
        terminal.println("ai4j-cli doctor");
        terminal.println("  Run local environment & Knowledge Base diagnostics and optionally export a secret-redacted bundle.");
        terminal.println("");
        terminal.println("Usage:");
        terminal.println("  ai4j-cli doctor [--workspace <dir>] [--json] [--export <path.zip>]");
    }
}

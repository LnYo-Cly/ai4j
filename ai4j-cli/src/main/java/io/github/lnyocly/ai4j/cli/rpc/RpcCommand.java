package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.cli.ApprovalMode;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * CLI entry point for {@code ai4j-cli rpc}, exposing the coding session runtime as a clean
 * newline-delimited JSON (NDJSON) bridge over STDIO for external TUI frontends such as {@code ai4j-tui}.
 */
public class RpcCommand {

    private final Map<String, String> env;
    private final Properties properties;
    private final Path currentDirectory;

    public RpcCommand(Map<String, String> env, Properties properties, Path currentDirectory) {
        this.env = env;
        this.properties = properties;
        this.currentDirectory = currentDirectory == null
                ? Paths.get(".").toAbsolutePath().normalize()
                : currentDirectory.toAbsolutePath().normalize();
    }

    public int run(List<String> args, InputStream in, OutputStream out, OutputStream err) {
        boolean help = false;
        boolean noSession = false;
        boolean verbose = false;
        Map<String, String> values = new LinkedHashMap<String, String>();

        try {
            if (args != null) {
                for (int i = 0; i < args.size(); i++) {
                    String arg = args.get(i);
                    if ("-h".equals(arg) || "--help".equals(arg)) {
                        help = true;
                        continue;
                    }
                    if (!arg.startsWith("--")) {
                        throw new IllegalArgumentException("Unsupported argument: " + arg);
                    }
                    String option = arg.substring(2);
                    String value = null;
                    int eq = option.indexOf('=');
                    if (eq >= 0) {
                        value = option.substring(eq + 1);
                        option = option.substring(0, eq);
                    }
                    if ("no-session".equals(option)) {
                        noSession = value == null || Boolean.parseBoolean(value);
                        continue;
                    }
                    if ("verbose".equals(option)) {
                        verbose = value == null || Boolean.parseBoolean(value);
                        continue;
                    }
                    if (value == null) {
                        if (i + 1 >= args.size() || args.get(i + 1).startsWith("--")) {
                            throw new IllegalArgumentException("Missing value for --" + option);
                        }
                        value = args.get(++i);
                    }
                    values.put(option, value);
                }
            }
            if (help) {
                printHelp(err);
                return 0;
            }

            String workspaceRaw = firstNonBlank(
                    values.get("workspace"),
                    envValue("AI4J_WORKSPACE"),
                    propertyValue("ai4j.workspace"),
                    currentDirectory.toString()
            );
            Path workspacePath = Paths.get(workspaceRaw).toAbsolutePath().normalize();
            ApprovalMode approvalMode = ApprovalMode.parse(firstNonBlank(
                    values.get("approval"),
                    envValue("AI4J_APPROVAL"),
                    propertyValue("ai4j.approval"),
                    ApprovalMode.SAFE.getValue()
            ));

            // Protect the NDJSON stdout stream when running on real System.out by redirecting
            // System.out to System.err so accidental library prints never corrupt protocol frames.
            PrintStream originalOut = System.out;
            boolean redirected = (out == System.out);
            if (redirected) {
                System.setOut(System.err);
            }
            try (TuiBridgeService service = new TuiBridgeService(
                    workspacePath,
                    env,
                    properties,
                    values.get("provider"),
                    values.get("protocol"),
                    values.get("model"),
                    values.get("api-key"),
                    values.get("base-url"),
                    approvalMode,
                    noSession,
                    verbose);
                 RpcStdioServer server = new RpcStdioServer(in, out, err, service)) {
                return server.run();
            } finally {
                if (redirected) {
                    System.setOut(originalOut);
                }
            }
        } catch (IllegalArgumentException ex) {
            writeLine(err, "Argument error: " + ex.getMessage());
            printHelp(err);
            return 2;
        } catch (Exception ex) {
            writeLine(err, "RPC failed: " + safeMessage(ex));
            return 1;
        }
    }

    private void printHelp(OutputStream err) {
        writeLine(err, "ai4j-cli rpc");
        writeLine(err, "  Start the coding agent as a newline-delimited JSON (NDJSON) STDIO bridge for OpenTUI frontends.");
        writeLine(err, "");
        writeLine(err, "Usage:");
        writeLine(err, "  ai4j-cli rpc [--workspace <dir>] [--provider <name>] [--model <model>] [--approval safe|auto|manual]");
        writeLine(err, "");
        writeLine(err, "Notes:");
        writeLine(err, "  Starts cleanly even when no model provider is configured yet; configure via `config.saveProvider`.");
        writeLine(err, "  Protocol frames are written to stdout; diagnostics are written to stderr.");
    }

    private String envValue(String key) {
        return env == null ? null : env.get(key);
    }

    private String propertyValue(String key) {
        return properties == null ? null : properties.getProperty(key);
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            if (value != null && !value.trim().isEmpty()) {
                return value.trim();
            }
        }
        return null;
    }

    private static void writeLine(OutputStream stream, String line) {
        try {
            stream.write((line + System.lineSeparator()).getBytes(StandardCharsets.UTF_8));
            stream.flush();
        } catch (IOException ignored) {
            // Stream already closed by peer
        }
    }

    private static String safeMessage(Throwable ex) {
        if (ex == null) {
            return "unknown error";
        }
        String msg = ex.getMessage();
        return msg == null || msg.trim().isEmpty() ? ex.getClass().getSimpleName() : msg.trim();
    }
}

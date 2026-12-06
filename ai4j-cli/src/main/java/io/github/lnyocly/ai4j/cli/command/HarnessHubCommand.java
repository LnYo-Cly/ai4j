package io.github.lnyocly.ai4j.cli.command;

import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.rpc.HarnessHubProcessManager;
import io.github.lnyocly.ai4j.tui.TerminalIO;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * CLI command surface for Scenario 2 local {@code ai4j-harness-hub} lifecycle management:
 *
 * <pre>
 *   ai4j-cli hub status [--data-dir &lt;dir&gt;] [--jar &lt;path&gt;] [--json]
 *   ai4j-cli hub start  [--port &lt;port&gt;] [--data-dir &lt;dir&gt;] [--jar &lt;path&gt;] [--no-ui] [--json]
 *   ai4j-cli hub stop   [--data-dir &lt;dir&gt;] [--json]
 * </pre>
 */
public final class HarnessHubCommand {

    private final Map<String, String> env;
    private final Path currentDirectory;
    private final HarnessHubProcessManager injectedManager;

    public HarnessHubCommand(Map<String, String> env, Path currentDirectory) {
        this.env = env == null
                ? Collections.<String, String>emptyMap()
                : new java.util.LinkedHashMap<String, String>(env);
        this.currentDirectory = currentDirectory == null
                ? Paths.get(".").toAbsolutePath().normalize()
                : currentDirectory.toAbsolutePath().normalize();
        this.injectedManager = null;
    }

    public HarnessHubCommand(HarnessHubProcessManager manager) {
        if (manager == null) {
            throw new IllegalArgumentException("manager must not be null");
        }
        this.env = Collections.emptyMap();
        this.currentDirectory = Paths.get(".").toAbsolutePath().normalize();
        this.injectedManager = manager;
    }

    private HarnessHubProcessManager resolveManager(ParsedOptions opts) {
        if (injectedManager != null) {
            return injectedManager;
        }
        Map<String, String> effectiveEnv = new java.util.LinkedHashMap<String, String>(env);
        if (opts.dataDir != null && !opts.dataDir.trim().isEmpty()) {
            effectiveEnv.put(HarnessHubProcessManager.ENV_HUB_DATA_DIR, opts.dataDir.trim());
        }
        if (opts.jarPath != null && !opts.jarPath.trim().isEmpty()) {
            effectiveEnv.put(HarnessHubProcessManager.ENV_HUB_JAR, opts.jarPath.trim());
        }
        if (opts.port != null) {
            effectiveEnv.put(HarnessHubProcessManager.ENV_HUB_PORT, String.valueOf(opts.port));
        }
        return new HarnessHubProcessManager(effectiveEnv, currentDirectory);
    }

    public int run(List<String> args, TerminalIO terminal) {
        if (args == null || args.isEmpty()) {
            printHelp(terminal);
            return 2;
        }
        String sub = args.get(0);
        if ("help".equalsIgnoreCase(sub) || "-h".equals(sub) || "--help".equals(sub)) {
            printHelp(terminal);
            return 0;
        }
        List<String> rest = args.subList(1, args.size());
        if ("status".equalsIgnoreCase(sub)) {
            return runStatus(rest, terminal);
        }
        if ("start".equalsIgnoreCase(sub)) {
            return runStart(rest, terminal);
        }
        if ("stop".equalsIgnoreCase(sub)) {
            return runStop(rest, terminal);
        }
        if ("agent".equalsIgnoreCase(sub)) {
            return new HarnessPackageCliSupport(env, currentDirectory).runAgent(rest, terminal);
        }
        if ("squad".equalsIgnoreCase(sub)) {
            return new HarnessPackageCliSupport(env, currentDirectory).runSquad(rest, terminal);
        }
        if ("dispatch".equalsIgnoreCase(sub)) {
            return new HarnessPackageCliSupport(env, currentDirectory).runDispatch(rest, terminal);
        }
        if ("dispatch-review".equalsIgnoreCase(sub)) {
            return new HarnessPackageCliSupport(env, currentDirectory).runDispatchReview(rest, terminal);
        }
        if ("recover-dispatch".equalsIgnoreCase(sub)) {
            return new HarnessPackageCliSupport(env, currentDirectory).runRecoverDispatch(rest, terminal);
        }
        terminal.errorln("Unknown hub subcommand: " + sub);
        printHelp(terminal);
        return 2;
    }

    private int runStatus(List<String> args, TerminalIO terminal) {
        ParsedOptions opts;
        try {
            opts = parseOptions(args);
        } catch (IllegalArgumentException ex) {
            terminal.errorln("Error: " + ex.getMessage());
            printHelp(terminal);
            return 2;
        }
        if (opts.help) {
            printHelp(terminal);
            return 0;
        }
        HarnessHubProcessManager.HubStatus status = resolveManager(opts).status();
        renderStatus(terminal, status, opts.json);
        return 0;
    }

    private int runStart(List<String> args, TerminalIO terminal) {
        ParsedOptions opts;
        try {
            opts = parseOptions(args);
        } catch (IllegalArgumentException ex) {
            terminal.errorln("Error: " + ex.getMessage());
            printHelp(terminal);
            return 2;
        }
        if (opts.help) {
            printHelp(terminal);
            return 0;
        }
        HarnessHubProcessManager.HubStatus status = resolveManager(opts).start(
                new HarnessHubProcessManager.StartRequest(
                        opts.port, opts.dataDir, opts.noUi, opts.jarPath, Boolean.TRUE));
        renderStatus(terminal, status, opts.json);
        return status.getState() == HarnessHubProcessManager.HubState.RUNNING ? 0 : 1;
    }

    private int runStop(List<String> args, TerminalIO terminal) {
        ParsedOptions opts;
        try {
            opts = parseOptions(args);
        } catch (IllegalArgumentException ex) {
            terminal.errorln("Error: " + ex.getMessage());
            printHelp(terminal);
            return 2;
        }
        if (opts.help) {
            printHelp(terminal);
            return 0;
        }
        HarnessHubProcessManager.HubStatus status = resolveManager(opts).stop();
        renderStatus(terminal, status, opts.json);
        return 0;
    }

    private static void renderStatus(TerminalIO terminal,
                                     HarnessHubProcessManager.HubStatus status,
                                     boolean json) {
        if (json) {
            terminal.println(CliJson.toJson(status.toMap()));
            return;
        }
        terminal.println("AI4J Harness Hub Status");
        terminal.println("  state:       " + status.getState().name());
        terminal.println("  installed:   " + status.isInstalled());
        terminal.println("  healthy:     " + status.isHealthy());
        terminal.println("  port:        " + status.getPort());
        terminal.println("  hubUrl:      " + status.getHubUrl());
        if (status.getLanUrl() != null) {
            terminal.println("  lanUrl:      " + status.getLanUrl());
        }
        if (status.getDataDir() != null) {
            terminal.println("  dataDir:     " + status.getDataDir());
        }
        if (status.getJarPath() != null) {
            terminal.println("  jarPath:     " + status.getJarPath());
        }
        if (status.getPid() != null) {
            terminal.println("  pid:         " + status.getPid());
        }
        if (status.getReadinessEndpoint() != null) {
            terminal.println("  readiness:   " + status.getReadinessEndpoint());
        }
        if (status.getMessage() != null) {
            terminal.println("  message:     " + status.getMessage());
        }
        if (status.getInstallGuidance() != null) {
            terminal.println("  guidance:    " + status.getInstallGuidance());
        }
        if (status.isRunning()) {
            terminal.println("  localEdge:   " + status.getLocalEdgeCommand());
            terminal.println("  peerJoin:    " + status.getPeerJoinCommand());
        }
    }

    private static ParsedOptions parseOptions(List<String> args) {
        ParsedOptions opts = new ParsedOptions();
        if (args == null) {
            return opts;
        }
        for (int i = 0; i < args.size(); i++) {
            String arg = args.get(i);
            if ("-h".equals(arg) || "--help".equals(arg)) {
                opts.help = true;
                continue;
            }
            if ("--json".equals(arg)) {
                opts.json = true;
                continue;
            }
            if ("--no-ui".equals(arg)) {
                opts.noUi = Boolean.TRUE;
                continue;
            }
            if (arg.startsWith("--port=")) {
                opts.port = parsePort(arg.substring("--port=".length()));
                continue;
            }
            if ("--port".equals(arg)) {
                if (i + 1 >= args.size()) {
                    throw new IllegalArgumentException("--port requires a port number");
                }
                opts.port = parsePort(args.get(++i));
                continue;
            }
            if (arg.startsWith("--data-dir=")) {
                opts.dataDir = arg.substring("--data-dir=".length());
                continue;
            }
            if ("--data-dir".equals(arg)) {
                if (i + 1 >= args.size()) {
                    throw new IllegalArgumentException("--data-dir requires a directory path");
                }
                opts.dataDir = args.get(++i);
                continue;
            }
            if (arg.startsWith("--jar=")) {
                opts.jarPath = arg.substring("--jar=".length());
                continue;
            }
            if ("--jar".equals(arg)) {
                if (i + 1 >= args.size()) {
                    throw new IllegalArgumentException("--jar requires a JAR path");
                }
                opts.jarPath = args.get(++i);
                continue;
            }
            throw new IllegalArgumentException("Unknown option: " + arg);
        }
        return opts;
    }

    private static Integer parsePort(String raw) {
        try {
            int port = Integer.parseInt(raw.trim());
            if (port < 1 || port > 65535) {
                throw new IllegalArgumentException("port must be between 1 and 65535, got: " + port);
            }
            return Integer.valueOf(port);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Invalid port: " + raw);
        }
    }

    private static void printHelp(TerminalIO terminal) {
        terminal.println("Usage:");
        terminal.println("  ai4j-cli hub status [--json]");
        terminal.println("  ai4j-cli hub start  [--port 8080] [--data-dir <dir>] [--jar <path>] [--no-ui] [--json]");
        terminal.println("  ai4j-cli hub stop   [--json]");
        terminal.println("  ai4j-cli hub agent <validate|install|list|inspect> [options]");
        terminal.println("  ai4j-cli hub squad <validate|install|list|inspect> [options]");
        terminal.println("  ai4j-cli hub dispatch --task <taskId> [options]");
        terminal.println("  ai4j-cli hub dispatch-review <taskId> [options]");
        terminal.println("  ai4j-cli hub recover-dispatch [<executionId>] [options]");
    }

    private static final class ParsedOptions {
        boolean help;
        boolean json;
        Integer port;
        String dataDir;
        String jarPath;
        Boolean noUi;
    }
}

package io.github.lnyocly.ai4j.cli;

import io.github.lnyocly.ai4j.cli.acp.AcpCommand;
import io.github.lnyocly.ai4j.cli.command.A2aCommand;
import io.github.lnyocly.ai4j.cli.command.AgentBlueprintRunCommand;
import io.github.lnyocly.ai4j.cli.command.CliExtensionCommand;
import io.github.lnyocly.ai4j.cli.command.CliPluginCommand;
import io.github.lnyocly.ai4j.cli.command.CodeCommand;
import io.github.lnyocly.ai4j.cli.command.HarnessCommand;
import io.github.lnyocly.ai4j.cli.command.HarnessHubCommand;
import io.github.lnyocly.ai4j.cli.command.TrustCommand;
import io.github.lnyocly.ai4j.cli.doctor.DoctorCommand;
import io.github.lnyocly.ai4j.cli.factory.CodingCliAgentFactory;
import io.github.lnyocly.ai4j.cli.factory.DefaultCodingCliAgentFactory;
import io.github.lnyocly.ai4j.cli.rpc.RpcCommand;
import io.github.lnyocly.ai4j.cli.rpc.ServeCommand;
import io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeMcpStdioBridge;

import io.github.lnyocly.ai4j.tui.JlineTerminalIO;
import io.github.lnyocly.ai4j.tui.StreamsTerminalIO;
import io.github.lnyocly.ai4j.tui.TerminalIO;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Properties;

public class Ai4jCli {

    private final CodingCliAgentFactory agentFactory;
    private final Path currentDirectory;

    public Ai4jCli() {
        this(new DefaultCodingCliAgentFactory(), Paths.get(".").toAbsolutePath().normalize());
    }

    Ai4jCli(CodingCliAgentFactory agentFactory, Path currentDirectory) {
        this.agentFactory = agentFactory;
        this.currentDirectory = currentDirectory;
    }

    public int run(String[] args, InputStream in, OutputStream out, OutputStream err) {
        return run(args, in, out, err, System.getenv(), System.getProperties());
    }

    int run(String[] args,
            InputStream in,
            OutputStream out,
            OutputStream err,
            Map<String, String> env,
            Properties properties) {
        TerminalIO terminal = createTerminal(in, out, err);
        try {
            List<String> arguments = args == null ? Collections.<String>emptyList() : Arrays.asList(args);
            CodeCommand codeCommand = new CodeCommand(
                    agentFactory,
                    env,
                    properties,
                    currentDirectory
            );
            AcpCommand acpCommand = new AcpCommand(env, properties, currentDirectory);
            RpcCommand rpcCommand = new RpcCommand(env, properties, currentDirectory);
            ServeCommand serveCommand = new ServeCommand(env, properties, currentDirectory);
            CliExtensionCommand extensionCommand = new CliExtensionCommand(currentDirectory);
            CliPluginCommand pluginCommand = new CliPluginCommand(currentDirectory);
            AgentBlueprintRunCommand runCommand = new AgentBlueprintRunCommand(env, properties, currentDirectory);
            TrustCommand trustCommand = new TrustCommand();
            DoctorCommand doctorCommand = new DoctorCommand(env, properties, currentDirectory);
            HarnessCommand harnessCommand = new HarnessCommand(env, currentDirectory);

            if (arguments.isEmpty()) {
                return codeCommand.run(Collections.<String>emptyList(), terminal);
            }

            String first = arguments.get(0);
            if ("help".equalsIgnoreCase(first) || "-h".equals(first) || "--help".equals(first)) {
                printHelp(terminal);
                return 0;
            }
            if ("code".equalsIgnoreCase(first)) {
                return codeCommand.run(arguments.subList(1, arguments.size()), terminal);
            }
            if ("tui".equalsIgnoreCase(first)) {
                return codeCommand.run(asTuiArguments(arguments.subList(1, arguments.size())), terminal);
            }
            if ("acp".equalsIgnoreCase(first)) {
                closeQuietly(terminal);
                return acpCommand.run(arguments.subList(1, arguments.size()), in, out, err);
            }
            if ("a2a".equalsIgnoreCase(first)) {
                return new A2aCommand(agentFactory, env, properties, currentDirectory)
                        .run(arguments.subList(1, arguments.size()), terminal);
            }
            if ("rpc".equalsIgnoreCase(first)) {
                closeQuietly(terminal);
                return rpcCommand.run(arguments.subList(1, arguments.size()), in, out, err);
            }
            if ("serve".equalsIgnoreCase(first)) {
                closeQuietly(terminal);
                return serveCommand.run(arguments.subList(1, arguments.size()), out, err);
            }
            if ("kb-mcp".equalsIgnoreCase(first)) {
                closeQuietly(terminal);
                return new KnowledgeMcpStdioBridge(env).run(arguments.subList(1, arguments.size()), in, out, err);
            }
            if ("desktop".equalsIgnoreCase(first) || "web".equalsIgnoreCase(first)) {
                closeQuietly(terminal);
                List<String> desktopArgs = new ArrayList<String>();
                desktopArgs.add("--open");
                desktopArgs.addAll(arguments.subList(1, arguments.size()));
                return serveCommand.run(desktopArgs, out, err);
            }
            if ("run".equalsIgnoreCase(first)) {
                return runCommand.run(arguments.subList(1, arguments.size()), terminal);
            }
            if ("trust".equalsIgnoreCase(first)) {
                return trustCommand.run(arguments.subList(1, arguments.size()), terminal);
            }
            if ("doctor".equalsIgnoreCase(first)) {
                return doctorCommand.run(arguments.subList(1, arguments.size()), terminal);
            }
            if ("harness".equalsIgnoreCase(first)) {
                return harnessCommand.run(arguments.subList(1, arguments.size()), terminal);
            }
            if ("hub".equalsIgnoreCase(first)) {
                return new HarnessHubCommand(env, currentDirectory).run(arguments.subList(1, arguments.size()), terminal);
            }
            if ("extension".equalsIgnoreCase(first) || "extensions".equalsIgnoreCase(first)) {
                return extensionCommand.run(arguments.subList(1, arguments.size()), terminal);
            }
            if ("plugin".equalsIgnoreCase(first) || "plugins".equalsIgnoreCase(first)) {
                return pluginCommand.run(arguments.subList(1, arguments.size()), terminal);
            }
            if (first.startsWith("--")) {
                return codeCommand.run(arguments, terminal);
            }

            terminal.errorln("Unknown command: " + first);
            printHelp(terminal);
            return 2;
        } finally {
            closeQuietly(terminal);
        }
    }

    private void printHelp(TerminalIO terminal) {
        terminal.println("ai4j-cli");
        terminal.println("  AI4J command-line entry for coding sessions and extension inspection.\n");
        terminal.println("Usage:");
        terminal.println("  ai4j-cli code --model <model> [options]");
        terminal.println("  ai4j-cli run <agent.yaml> --input <task> [options]");
        terminal.println("  ai4j-cli tui --model <model> [options]");
        terminal.println("  ai4j-cli acp --model <model> [options]");
        terminal.println("  ai4j-cli a2a <discover|send|serve> [options]");
        terminal.println("  ai4j-cli rpc [--workspace <dir>] [options]");
        terminal.println("  ai4j-cli serve [--host 127.0.0.1] [--port 0] [--open] [--web-dir <dir>] [options]");
        terminal.println("  ai4j-cli kb-mcp [--url <daemonUrl>] [--token-env <ENV>] [--session-id <sid>]");
        terminal.println("  ai4j-cli desktop [--port 0] [--workspace <dir>]   # one-command daemon + Web/Desktop UI");
        terminal.println("  ai4j-cli plugin install <github-url|owner/repo|catalog-id|dir>");
        terminal.println("  ai4j-cli plugin list | search | enable | disable | reload | update | remove");
        terminal.println("  ai4j-cli extension list");
        terminal.println("  ai4j-cli extension init <directory> --id <extension-id> --package <java-package> [options]");
        terminal.println("  ai4j-cli extension validate <extension-id>|--all");
        terminal.println("  ai4j-cli extension check <extension-id> --enable [activation options]");
        terminal.println("  ai4j-cli extension run --enable <extension-id> <command> [arguments...]");
        terminal.println("  ai4j-cli trust --dir <path> | --revoke <path> | --list");
        terminal.println("  ai4j-cli doctor [--json] [--export <path.zip>] [--workspace <dir>]");
        terminal.println("  ai4j-cli harness migrate --from <dir> --to-jdbc <url> [--tenant <id>] [--dry-run]");
        terminal.println("  ai4j-cli hub status | start [--port 8080] [--data-dir <dir>] [--no-ui] | stop");
        terminal.println("  ai4j-cli --model <model> [options]   # handled as the code command by default\n");
        terminal.println("Commands:");
        terminal.println("  code      Start a coding session in one-shot or interactive REPL mode\n");
        terminal.println("  run       Run a single-agent Agent Blueprint YAML once\n");
        terminal.println("  tui       Start the same coding session with a richer text UI shell\n");
        terminal.println("  acp       Start the coding session as an ACP stdio server\n");
        terminal.println("  rpc       Start the coding session as an NDJSON stdio bridge for OpenTUI\n");
        terminal.println("  serve     Start a shared multi-workspace HTTP REST + SSE daemon (OpenCode-style)\n");
        terminal.println("  kb-mcp    Start the read-only Knowledge Base stdio MCP bridge for external clients\n");
        terminal.println("  doctor    Run local environment and Knowledge Base diagnostics (storage, manifest, ragModels, Ollama, MinerU)\n");
        terminal.println("  extension Inspect AI4J extension packages on the current classpath\n");
        terminal.println("  trust     Manage trusted workspace directories for hooks\n");
        terminal.println("Examples:");
        terminal.println("  ai4j-cli code --provider zhipu --protocol chat --model glm-4.7 --base-url https://open.bigmodel.cn/api/coding/paas/v4 --workspace .");
        terminal.println("  ai4j-cli run agent.yaml --input \"结合知识库回答\" --provider openai --protocol responses");
        terminal.println("  ai4j-cli tui --provider zhipu --protocol chat --model glm-4.7 --base-url https://open.bigmodel.cn/api/coding/paas/v4 --workspace .");
        terminal.println("  ai4j-cli acp --provider openai --protocol responses --model gpt-5-mini --workspace .");
        terminal.println("  ai4j-cli code --provider openai --protocol responses --model gpt-5-mini --prompt \"Investigate why tests fail in this workspace\"");
        terminal.println("  ai4j-cli code --provider openai --base-url https://api.deepseek.com --protocol chat --model deepseek-chat\n");
        terminal.println("Tip:");
        terminal.println("  Run `ai4j-cli code --help` for the full code command reference.");
    }

    private List<String> asTuiArguments(List<String> arguments) {
        List<String> tuiArguments = new ArrayList<String>();
        tuiArguments.add("--ui");
        tuiArguments.add(CliUiMode.TUI.getValue());
        if (arguments != null) {
            tuiArguments.addAll(arguments);
        }
        return tuiArguments;
    }

    private TerminalIO createTerminal(InputStream in, OutputStream out, OutputStream err) {
        if (in == System.in && out == System.out && err == System.err) {
            try {
                return JlineTerminalIO.openSystem(err);
            } catch (Exception ignored) {
            }
        }
        return new StreamsTerminalIO(in, out, err);
    }

    private void closeQuietly(TerminalIO terminal) {
        if (terminal == null) {
            return;
        }
        try {
            terminal.close();
        } catch (Exception ignored) {
        }
    }
}

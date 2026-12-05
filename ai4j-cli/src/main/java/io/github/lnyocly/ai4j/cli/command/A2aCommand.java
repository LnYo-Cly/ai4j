package io.github.lnyocly.ai4j.cli.command;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.agent.Agent;
import io.github.lnyocly.ai4j.agent.AgentContext;
import io.github.lnyocly.ai4j.agent.AgentRequest;
import io.github.lnyocly.ai4j.agent.AgentResult;
import io.github.lnyocly.ai4j.agent.AgentRuntime;
import io.github.lnyocly.ai4j.agent.a2a.A2AClient;
import io.github.lnyocly.ai4j.agent.a2a.A2AJson;
import io.github.lnyocly.ai4j.agent.a2a.A2AServer;
import io.github.lnyocly.ai4j.agent.a2a.AgentCard;
import io.github.lnyocly.ai4j.agent.event.AgentEvent;
import io.github.lnyocly.ai4j.agent.event.AgentEventType;
import io.github.lnyocly.ai4j.agent.event.AgentListener;
import io.github.lnyocly.ai4j.agent.memory.AgentMemory;
import io.github.lnyocly.ai4j.agent.memory.InMemoryAgentMemory;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.factory.CodingCliAgentFactory;
import io.github.lnyocly.ai4j.coding.CodingAgent;
import io.github.lnyocly.ai4j.coding.CodingAgentRequest;
import io.github.lnyocly.ai4j.coding.CodingAgentResult;
import io.github.lnyocly.ai4j.tui.TerminalIO;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CountDownLatch;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * CLI entry point for A2A 1.0 operations backed directly by {@code ai4j-a2a}:
 * <ul>
 *   <li>{@code ai4j-cli a2a discover <baseUrl>} — discover an A2A 1.0 AgentCard</li>
 *   <li>{@code ai4j-cli a2a send <baseUrl> <message> [--stream]} — invoke a remote A2A peer</li>
 *   <li>{@code ai4j-cli a2a serve [--port <p>] [--name <n>] [--model <m>]} — expose workspace as A2A 1.0 server</li>
 * </ul>
 */
public final class A2aCommand {

    private final CodingCliAgentFactory agentFactory;
    private final Map<String, String> env;
    private final Properties properties;
    private final Path currentDirectory;

    public A2aCommand(CodingCliAgentFactory agentFactory,
                      Map<String, String> env,
                      Properties properties,
                      Path currentDirectory) {
        this.agentFactory = agentFactory;
        this.env = env;
        this.properties = properties;
        this.currentDirectory = currentDirectory;
    }

    public int run(List<String> args, TerminalIO terminal) {
        if (args == null || args.isEmpty() || isHelp(args.get(0))) {
            printUsage(terminal);
            return 0;
        }
        String sub = args.get(0);
        List<String> rest = args.subList(1, args.size());
        try {
            if ("discover".equalsIgnoreCase(sub)) {
                return runDiscover(rest, terminal);
            }
            if ("send".equalsIgnoreCase(sub)) {
                return runSend(rest, terminal);
            }
            if ("serve".equalsIgnoreCase(sub)) {
                return runServe(rest, terminal);
            }
            terminal.errorln("Unknown a2a subcommand: " + sub);
            printUsage(terminal);
            return 2;
        } catch (Exception ex) {
            terminal.errorln("a2a " + sub + " failed: " + ex.getMessage());
            return 1;
        }
    }

    private int runDiscover(List<String> args, TerminalIO terminal) throws Exception {
        String baseUrl = null;
        String token = null;
        String apiKey = null;
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            if ("--token".equals(a) && i + 1 < args.size()) {
                token = args.get(++i);
            } else if ("--api-key".equals(a) && i + 1 < args.size()) {
                apiKey = args.get(++i);
            } else if (!a.startsWith("--") && baseUrl == null) {
                baseUrl = a;
            }
        }
        if (baseUrl == null) {
            terminal.errorln("Usage: ai4j-cli a2a discover <baseUrl> [--token <token>] [--api-key <key>]");
            return 2;
        }
        A2AClient client = buildClient(token, apiKey);
        AgentCard card = client.discover(baseUrl);
        terminal.println(CliJson.toJson(card));
        return 0;
    }

    private int runSend(List<String> args, final TerminalIO terminal) throws Exception {
        String baseUrl = null;
        StringBuilder message = new StringBuilder();
        String token = null;
        String apiKey = null;
        boolean stream = false;
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            if ("--token".equals(a) && i + 1 < args.size()) {
                token = args.get(++i);
            } else if ("--api-key".equals(a) && i + 1 < args.size()) {
                apiKey = args.get(++i);
            } else if ("--stream".equals(a)) {
                stream = true;
            } else if (!a.startsWith("--")) {
                if (baseUrl == null) {
                    baseUrl = a;
                } else {
                    if (message.length() > 0) message.append(' ');
                    message.append(a);
                }
            }
        }
        if (baseUrl == null || message.length() == 0) {
            terminal.errorln("Usage: ai4j-cli a2a send <baseUrl> <message> [--stream] [--token <token>] [--api-key <key>]");
            return 2;
        }
        A2AClient client = buildClient(token, apiKey);
        if (stream) {
            client.sendStreamingTask(baseUrl, message.toString(), new Consumer<ObjectNode>() {
                @Override
                public void accept(ObjectNode event) {
                    terminal.println(A2AJson.toJson(event));
                }
            });
            return 0;
        }
        String reply = client.sendTask(baseUrl, message.toString());
        terminal.println(reply);
        return 0;
    }

    private int runServe(List<String> args, TerminalIO terminal) throws Exception {
        String host = "127.0.0.1";
        int port = 0;
        String name = null;
        String description = null;
        String authMode = null;
        String token = null;
        String apiKey = null;
        boolean a2ui = true;
        List<String> codeArgs = new ArrayList<String>();

        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            if ("--host".equals(a) && i + 1 < args.size()) {
                host = args.get(++i);
            } else if ("--port".equals(a) && i + 1 < args.size()) {
                port = Integer.parseInt(args.get(++i));
            } else if ("--name".equals(a) && i + 1 < args.size()) {
                name = args.get(++i);
            } else if ("--description".equals(a) && i + 1 < args.size()) {
                description = args.get(++i);
            } else if ("--auth-mode".equals(a) && i + 1 < args.size()) {
                authMode = args.get(++i);
            } else if (("--token".equals(a) || "--bearer-token".equals(a)) && i + 1 < args.size()) {
                token = args.get(++i);
            } else if ("--api-key".equals(a) && i + 1 < args.size()) {
                apiKey = args.get(++i);
            } else if ("--no-a2ui".equals(a)) {
                a2ui = false;
            } else {
                codeArgs.add(a);
            }
        }

        String effectiveHost = host != null && !host.trim().isEmpty() ? host.trim() : "127.0.0.1";
        String trimmedToken = token != null && !token.trim().isEmpty() ? token.trim() : null;
        String trimmedApiKey = apiKey != null && !apiKey.trim().isEmpty() ? apiKey.trim() : null;
        String effectiveAuth = authMode != null && !authMode.trim().isEmpty()
                ? authMode.trim().toLowerCase(java.util.Locale.ROOT)
                : (trimmedToken != null ? "bearer" : (trimmedApiKey != null ? "api-key" : "none"));
        String secret;
        if ("none".equals(effectiveAuth)) {
            secret = null;
        } else if ("bearer".equals(effectiveAuth)) {
            secret = trimmedToken != null ? trimmedToken : trimmedApiKey;
            if (secret == null) {
                throw new IllegalArgumentException("--auth-mode bearer requires --token <secret>");
            }
        } else if ("api-key".equals(effectiveAuth)) {
            secret = trimmedApiKey != null ? trimmedApiKey : trimmedToken;
            if (secret == null) {
                throw new IllegalArgumentException("--auth-mode api-key requires --api-key <key>");
            }
        } else {
            throw new IllegalArgumentException("Unsupported --auth-mode: " + effectiveAuth + " (expected none, bearer, or api-key)");
        }

        CodeCommandOptions parsed = new CodeCommandOptionsParser().parse(codeArgs, env, properties, currentDirectory);
        Path workspace = parsed.getWorkspace() == null
                ? currentDirectory
                : Paths.get(parsed.getWorkspace()).toAbsolutePath().normalize();
        Path wsFileName = workspace == null ? null : workspace.getFileName();
        String wsLabel = wsFileName == null ? "agent" : wsFileName.toString();
        String effectiveName = name != null && !name.trim().isEmpty()
                ? name.trim()
                : ("ai4j-cli-" + wsLabel);
        String effectiveDesc = description != null && !description.trim().isEmpty()
                ? description.trim()
                : ("AI4J CLI A2A 1.0 server for workspace " + wsLabel);

        CodingCliAgentFactory.PreparedCodingAgent prepared = agentFactory.prepare(parsed);
        Agent adapter = wrapCodingAgent(prepared.getAgent(), effectiveName);

        final A2AServer server = new A2AServer(adapter, effectiveHost, port, effectiveName, effectiveDesc, secret);
        if (secret != null && "bearer".equals(effectiveAuth)) {
            server.withBearerAuthentication(server.getBaseUrl());
        }
        server.withCapabilities("coding", "workspace", "streaming");
        server.withSkill("workspace-coding", "Inspect, edit, and run commands in the bound workspace");
        if (a2ui) {
            server.withA2uiSupport();
        }

        terminal.println("A2A 1.0 Server listening on " + server.getBaseUrl());
        terminal.println("AgentCard: " + server.getBaseUrl() + "/.well-known/agent-card.json");
        final CountDownLatch stopLatch = new CountDownLatch(1);
        Runtime.getRuntime().addShutdownHook(new Thread(new Runnable() {
            @Override
            public void run() {
                server.close();
                stopLatch.countDown();
            }
        }, "ai4j-a2a-shutdown"));
        try {
            stopLatch.await();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } finally {
            server.close();
        }
        return 0;
    }

    static Agent wrapCodingAgent(final CodingAgent codingAgent, final String name) {
        AgentRuntime runtime = new AgentRuntime() {
            @Override
            public AgentResult run(AgentContext context, AgentRequest request) throws Exception {
                return execute(request, null);
            }

            @Override
            public void runStream(AgentContext context, AgentRequest request, AgentListener listener) throws Exception {
                execute(request, listener);
            }

            @Override
            public AgentResult runStreamResult(AgentContext context, AgentRequest request, AgentListener listener) throws Exception {
                return execute(request, listener);
            }

            private AgentResult execute(AgentRequest request, AgentListener listener) throws Exception {
                String input = request == null || request.getInput() == null ? "" : String.valueOf(request.getInput());
                CodingAgentResult res = codingAgent.run(CodingAgentRequest.builder().input(input).build());
                String out = res == null || res.getOutputText() == null ? "" : res.getOutputText();
                if (listener != null) {
                    listener.onEvent(AgentEvent.builder()
                            .type(AgentEventType.MODEL_RESPONSE)
                            .step(1)
                            .message(out)
                            .build());
                    listener.onEvent(AgentEvent.builder()
                            .type(AgentEventType.FINAL_OUTPUT)
                            .step(1)
                            .message(out)
                            .build());
                }
                return AgentResult.builder().outputText(out).steps(res == null ? 1 : res.getSteps()).build();
            }
        };
        AgentContext ctx = AgentContext.builder()
                .memory(new InMemoryAgentMemory())
                .systemPrompt("AI4J CLI A2A Agent: " + name)
                .build();
        return new Agent(runtime, ctx, new Supplier<AgentMemory>() {
            @Override
            public AgentMemory get() {
                return new InMemoryAgentMemory();
            }
        });
    }

    private static A2AClient buildClient(String token, String apiKey) {
        if (token != null && !token.trim().isEmpty()) {
            return A2AClient.bearerToken(token.trim());
        }
        if (apiKey != null && !apiKey.trim().isEmpty()) {
            return new A2AClient(apiKey.trim());
        }
        return new A2AClient();
    }

    private static boolean isHelp(String arg) {
        return "help".equalsIgnoreCase(arg) || "-h".equals(arg) || "--help".equals(arg);
    }

    private static void printUsage(TerminalIO terminal) {
        terminal.println("Usage:");
        terminal.println("  ai4j-cli a2a discover <baseUrl> [--token <token>] [--api-key <key>]");
        terminal.println("  ai4j-cli a2a send <baseUrl> <message> [--stream] [--token <token>] [--api-key <key>]");
        terminal.println("  ai4j-cli a2a serve [--host 127.0.0.1] [--port <p>] [--name <n>] [--auth-mode <none|bearer|api-key>] [--token <t> | --api-key <k>] [--model <m>] [--workspace <dir>]");
    }
}

package io.github.lnyocly.ai4j.cli.command;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.plugin.PluginManagerService;
import io.github.lnyocly.ai4j.tui.TerminalIO;

import java.io.IOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * DeepSeek Harness-style global plugin CLI:
 * {@code ai4j-cli plugin install <github-url|owner/repo|catalog-id|local-path>}
 * plus {@code list}, {@code search}, {@code enable}, {@code disable}, {@code reload}, {@code update}, {@code remove}.
 */
public final class CliPluginCommand {

    private final Path currentDirectory;
    private final Path ai4jHome;

    public CliPluginCommand(Path currentDirectory) {
        this(currentDirectory, null);
    }

    public CliPluginCommand(Path currentDirectory, Path ai4jHome) {
        this.currentDirectory = currentDirectory == null
                ? Paths.get(".").toAbsolutePath().normalize()
                : currentDirectory.toAbsolutePath().normalize();
        this.ai4jHome = ai4jHome;
    }

    public int run(List<String> args, TerminalIO terminal) {
        List<String> arguments = args == null ? Collections.<String>emptyList() : args;
        if (arguments.isEmpty() || isHelp(arguments.get(0))) {
            printHelp(terminal);
            return 0;
        }
        String sub = arguments.get(0).trim().toLowerCase(Locale.ROOT);
        try (PluginManagerService manager = ai4jHome == null
                ? new PluginManagerService()
                : new PluginManagerService(ai4jHome)) {
            manager.initializeAndLoadEnabled();
            if ("install".equals(sub) || "add".equals(sub)) {
                if (arguments.size() < 2) {
                    terminal.errorln("Usage: ai4j-cli plugin install <github-url | owner/repo | catalog-id | local-path>");
                    return 2;
                }
                String source = arguments.get(1);
                Map<String, Object> installed = manager.install(source, currentDirectory);
                notifyRunningDaemonReload();
                terminal.println("Installed plugin: " + installed.get("id")
                        + " (" + installed.get("name") + " v" + installed.get("version") + ")");
                terminal.println("  status=" + installed.get("status")
                        + " capabilities=" + installed.get("capabilities")
                        + " dir=" + installed.get("directory"));
                return 0;
            }
            if ("list".equals(sub) || "ls".equals(sub)) {
                List<Map<String, Object>> list = manager.listInstalledSnapshots();
                terminal.println("Installed plugins (" + list.size() + ") in " + manager.getPluginsDir() + ":");
                for (Map<String, Object> item : list) {
                    terminal.println("- " + item.get("id")
                            + " [" + item.get("status") + "]"
                            + " v" + item.get("version")
                            + " caps=" + item.get("capabilities")
                            + " source=" + item.get("source"));
                }
                return 0;
            }
            if ("search".equals(sub) || "marketplace".equals(sub) || "catalog".equals(sub)) {
                String query = arguments.size() >= 2 ? arguments.get(1).trim().toLowerCase(Locale.ROOT) : "";
                List<Map<String, Object>> catalog = manager.listMarketplaceCatalog();
                terminal.println("AI4J Plugin Marketplace:");
                for (Map<String, Object> item : catalog) {
                    String blob = (String.valueOf(item.get("id")) + " " + item.get("name") + " " + item.get("description")).toLowerCase(Locale.ROOT);
                    if (!query.isEmpty() && !blob.contains(query)) {
                        continue;
                    }
                    boolean installed = Boolean.TRUE.equals(item.get("installed"));
                    terminal.println("- " + item.get("id")
                            + (installed ? " [installed]" : "")
                            + " · " + item.get("name")
                            + " (" + item.get("capabilities") + ")");
                    terminal.println("    " + item.get("description"));
                }
                terminal.println("\nInstall with: ai4j-cli plugin install <id | owner/repo | https://github.com/owner/repo>");
                return 0;
            }
            if ("enable".equals(sub)) {
                if (arguments.size() < 2) {
                    terminal.errorln("Usage: ai4j-cli plugin enable <plugin-id>");
                    return 2;
                }
                Map<String, Object> res = manager.setEnabled(arguments.get(1), true);
                notifyRunningDaemonReload();
                terminal.println("Enabled plugin: " + res.get("id") + " [" + res.get("status") + "]");
                return 0;
            }
            if ("disable".equals(sub)) {
                if (arguments.size() < 2) {
                    terminal.errorln("Usage: ai4j-cli plugin disable <plugin-id>");
                    return 2;
                }
                Map<String, Object> res = manager.setEnabled(arguments.get(1), false);
                notifyRunningDaemonReload();
                terminal.println("Disabled plugin: " + res.get("id") + " [" + res.get("status") + "]");
                return 0;
            }
            if ("reload".equals(sub)) {
                if (arguments.size() >= 2) {
                    Map<String, Object> res = manager.reloadPlugin(arguments.get(1));
                    notifyRunningDaemonReload();
                    terminal.println("Reloaded plugin: " + res.get("id") + " [" + res.get("status") + "]");
                } else {
                    List<Map<String, Object>> all = manager.reloadAll();
                    notifyRunningDaemonReload();
                    terminal.println("Reloaded " + all.size() + " plugin(s).");
                }
                return 0;
            }
            if ("update".equals(sub)) {
                if (arguments.size() < 2) {
                    terminal.errorln("Usage: ai4j-cli plugin update <plugin-id | --all>");
                    return 2;
                }
                String target = arguments.get(1);
                if ("--all".equalsIgnoreCase(target)) {
                    for (Map<String, Object> item : manager.listInstalledSnapshots()) {
                        String id = String.valueOf(item.get("id"));
                        Map<String, Object> updated = manager.updatePlugin(id);
                        terminal.println("Updated: " + updated.get("id") + " [" + updated.get("status") + "]");
                    }
                } else {
                    Map<String, Object> updated = manager.updatePlugin(target);
                    terminal.println("Updated: " + updated.get("id") + " [" + updated.get("status") + "]");
                }
                notifyRunningDaemonReload();
                return 0;
            }
            if ("remove".equals(sub) || "uninstall".equals(sub) || "rm".equals(sub)) {
                if (arguments.size() < 2) {
                    terminal.errorln("Usage: ai4j-cli plugin remove <plugin-id>");
                    return 2;
                }
                String id = arguments.get(1);
                manager.removePlugin(id);
                notifyRunningDaemonReload();
                terminal.println("Removed plugin: " + id);
                return 0;
            }
            terminal.errorln("Unknown plugin subcommand: " + sub);
            printHelp(terminal);
            return 2;
        } catch (IllegalArgumentException ex) {
            terminal.errorln("Plugin argument error: " + ex.getMessage());
            return 2;
        } catch (Exception ex) {
            terminal.errorln("Plugin command failed: " + (ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage()));
            return 1;
        }
    }

    private void notifyRunningDaemonReload() {
        try {
            Path home = ai4jHome == null ? PluginManagerService.resolveDefaultAi4jHome() : ai4jHome;
            Path daemonFile = home.resolve("daemon.json");
            if (!Files.isRegularFile(daemonFile)) {
                return;
            }
            ObjectNode info = CliJson.parseObjectOrNull(new String(Files.readAllBytes(daemonFile), StandardCharsets.UTF_8));
            if (info == null) {
                return;
            }
            String url = CliJson.getString(info, "url");
            String token = CliJson.getString(info, "token");
            if (url == null || url.trim().isEmpty()) {
                return;
            }
            HttpURLConnection conn = (HttpURLConnection) new URL(url + "/plugins/reload").openConnection(Proxy.NO_PROXY);
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(1500);
            conn.setReadTimeout(3000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            if (token != null && !token.isEmpty()) {
                conn.setRequestProperty("Authorization", "Bearer " + token);
            }
            try (OutputStream out = conn.getOutputStream()) {
                out.write("{}".getBytes(StandardCharsets.UTF_8));
            }
            conn.getResponseCode();
            conn.disconnect();
        } catch (IOException ignored) {
            // Best-effort hot-reload notification to any live daemon
        }
    }

    private static boolean isHelp(String arg) {
        return "help".equalsIgnoreCase(arg) || "-h".equalsIgnoreCase(arg) || "--help".equalsIgnoreCase(arg);
    }

    private static void printHelp(TerminalIO terminal) {
        terminal.println("ai4j-cli plugin — Global Cordis Plugin Manager (~/.ai4j/plugins/)\n");
        terminal.println("Usage:");
        terminal.println("  ai4j-cli plugin install <github-url | owner/repo[#ref][:subdir] | catalog-id | local-dir>");
        terminal.println("  ai4j-cli plugin list");
        terminal.println("  ai4j-cli plugin search [keyword]");
        terminal.println("  ai4j-cli plugin enable <plugin-id>");
        terminal.println("  ai4j-cli plugin disable <plugin-id>");
        terminal.println("  ai4j-cli plugin reload [plugin-id]");
        terminal.println("  ai4j-cli plugin update <plugin-id | --all>");
        terminal.println("  ai4j-cli plugin remove <plugin-id>");
    }
}

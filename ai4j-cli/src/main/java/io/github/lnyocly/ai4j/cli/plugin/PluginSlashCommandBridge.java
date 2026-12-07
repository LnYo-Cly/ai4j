package io.github.lnyocly.ai4j.cli.plugin;

import io.github.lnyocly.ai4j.extension.ExtensionRuntimeSnapshot;
import io.github.lnyocly.ai4j.extension.command.ExtensionCommandHandler;
import io.github.lnyocly.ai4j.extension.command.ExtensionCommandRequest;
import io.github.lnyocly.ai4j.extension.command.ExtensionCommandSpec;
import io.github.lnyocly.ai4j.extension.runtime.ExtensionRuntimeState;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Bridges both markdown prompt slash commands ({@code commands/*.md}) and live Java
 * {@link ExtensionCommandSpec}/{@link ExtensionCommandHandler} commands into Studio and CLI.
 */
final class PluginSlashCommandBridge {

    static final class ResolvedExtensionCommand {
        final String pluginId;
        final String commandName;
        final ExtensionCommandHandler handler;

        ResolvedExtensionCommand(String pluginId, String commandName, ExtensionCommandHandler handler) {
            this.pluginId = pluginId;
            this.commandName = commandName;
            this.handler = handler;
        }
    }

    private PluginSlashCommandBridge() {
    }

    static List<Map<String, Object>> listActiveSlashCommands(
            Path pluginsDir,
            Map<String, PluginPackageSpec> installedSpecs,
            Map<String, List<String>> activePluginCommands,
            ExtensionRuntimeState runtimeState) {
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        Set<String> seenCommands = new LinkedHashSet<String>();
        for (PluginPackageSpec spec : installedSpecs.values()) {
            if (!spec.isEnabled()) {
                continue;
            }
            Path dir = pluginsDir.resolve(spec.getId());
            for (String cmdRel : spec.getCommands()) {
                Path cmdFile = dir.resolve(cmdRel).normalize();
                if (cmdFile.startsWith(dir) && Files.isRegularFile(cmdFile)) {
                    Path fileNamePath = cmdFile.getFileName();
                    String fileName = fileNamePath == null ? "" : fileNamePath.toString();
                    String cmdName = fileName.endsWith(".md") ? fileName.substring(0, fileName.length() - 3) : fileName;
                    try {
                        String promptText = new String(Files.readAllBytes(cmdFile), StandardCharsets.UTF_8).trim();
                        String slash = "/" + cmdName;
                        Map<String, Object> item = new LinkedHashMap<String, Object>();
                        item.put("command", slash);
                        item.put("pluginId", spec.getId());
                        item.put("description", firstLineSummary(promptText, spec.getDescription()));
                        item.put("prompt", promptText);
                        item.put("kind", "prompt");
                        result.add(item);
                        seenCommands.add(slash.toLowerCase(Locale.ROOT));
                    } catch (IOException ignored) {
                    }
                }
            }
        }
        Map<String, ExtensionCommandSpec> specsByName = new LinkedHashMap<String, ExtensionCommandSpec>();
        for (ExtensionCommandSpec cmdSpec : runtimeState.inspectionSnapshot().getCommands()) {
            if (cmdSpec != null && !isBlank(cmdSpec.getName())) {
                specsByName.put(cmdSpec.getName(), cmdSpec);
            }
        }
        for (Map.Entry<String, List<String>> entry : activePluginCommands.entrySet()) {
            PluginPackageSpec spec = installedSpecs.get(entry.getKey());
            for (String registeredName : entry.getValue()) {
                ExtensionCommandSpec cmdSpec = specsByName.get(registeredName);
                if (cmdSpec == null) {
                    continue;
                }
                String slash = "/" + cmdSpec.getName();
                if (!seenCommands.add(slash.toLowerCase(Locale.ROOT))) {
                    continue;
                }
                Map<String, Object> item = new LinkedHashMap<String, Object>();
                item.put("command", slash);
                item.put("pluginId", entry.getKey());
                item.put("description", firstNonBlank(
                        cmdSpec.getDescription(),
                        spec == null ? null : spec.getDescription(),
                        "Plugin extension command"
                ));
                if (!isBlank(cmdSpec.getUsage())) {
                    item.put("usage", cmdSpec.getUsage());
                }
                item.put("kind", "extension");
                result.add(item);
            }
        }
        return result;
    }

    static String resolvePromptTemplate(List<Map<String, Object>> activeSlashCommands, String slashCommand) {
        if (isBlank(slashCommand)) {
            return null;
        }
        String normalized = slashCommand.trim().toLowerCase(Locale.ROOT);
        if (!normalized.startsWith("/")) {
            normalized = "/" + normalized;
        }
        for (Map<String, Object> item : activeSlashCommands) {
            String cmd = String.valueOf(item.get("command")).toLowerCase(Locale.ROOT);
            if (cmd.equals(normalized)) {
                Object prompt = item.get("prompt");
                return prompt == null ? null : String.valueOf(prompt);
            }
        }
        return null;
    }

    static Set<String> inspectAllRegisteredCommandNames(ExtensionRuntimeState runtimeState) {
        Set<String> names = new LinkedHashSet<String>();
        for (ExtensionCommandSpec command : runtimeState.inspectionSnapshot().getCommands()) {
            if (command != null && !isBlank(command.getName())) {
                names.add(command.getName());
            }
        }
        return names;
    }

    static ResolvedExtensionCommand resolveHandler(
            String slashCommand,
            Map<String, List<String>> activePluginCommands,
            ExtensionRuntimeSnapshot snapshot) {
        if (isBlank(slashCommand)) {
            return null;
        }
        String normalized = slashCommand.trim();
        if (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        if (isBlank(normalized)) {
            return null;
        }
        String targetLower = normalized.toLowerCase(Locale.ROOT);
        Map<String, ExtensionCommandHandler> handlers = snapshot.getCommandHandlers();
        for (Map.Entry<String, List<String>> entry : activePluginCommands.entrySet()) {
            for (String cmdName : entry.getValue()) {
                if (cmdName != null && cmdName.toLowerCase(Locale.ROOT).equals(targetLower)) {
                    ExtensionCommandHandler handler = handlers.get(cmdName);
                    if (handler != null) {
                        return new ResolvedExtensionCommand(entry.getKey(), cmdName, handler);
                    }
                }
            }
        }
        return null;
    }

    static String executeResolved(ResolvedExtensionCommand resolved,
                                  String rawArguments,
                                  Path workspacePath) throws Exception {
        Map<String, Object> attributes = new LinkedHashMap<String, Object>();
        attributes.put("pluginId", resolved.pluginId);
        if (workspacePath != null) {
            attributes.put("workspacePath", workspacePath.toAbsolutePath().normalize().toString());
        }
        ExtensionCommandRequest request = new ExtensionCommandRequest(
                resolved.commandName,
                rawArguments == null ? "" : rawArguments.trim(),
                attributes
        );
        String output = resolved.handler.handle(request);
        return output == null ? "" : output;
    }

    static String firstLineSummary(String text, String fallback) {
        if (!isBlank(text)) {
            for (String line : text.split("\\r?\\n")) {
                String t = line.trim().replaceFirst("^#+\\s*", "");
                if (!t.isEmpty()) {
                    return t.length() > 110 ? t.substring(0, 110) + "..." : t;
                }
            }
        }
        return firstNonBlank(fallback, "Plugin command");
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (!isBlank(v)) {
                return v.trim();
            }
        }
        return "";
    }
}

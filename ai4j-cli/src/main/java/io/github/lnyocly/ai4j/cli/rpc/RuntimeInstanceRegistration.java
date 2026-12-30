package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Idempotent registration for runtime pool instances.
 *
 * <p>A repeated create resolves to the record that already exists (same explicit id, or for ACP
 * the same preset kind + isolation mode + name + Base URL) instead of inserting a duplicate, so a
 * retried setup turn can neither spawn a second instance nor silently overwrite stored
 * credentials. Explicit changes go through {@code updateRuntimeInstance}.</p>
 */
final class RuntimeInstanceRegistration {

    static final class Result {
        final Map<String, Object> entry;
        final boolean existed;

        Result(Map<String, Object> entry, boolean existed) {
            this.entry = entry;
            this.existed = existed;
        }
    }

    private RuntimeInstanceRegistration() {
    }

    /**
     * Resolves an existing instance or atomically inserts a new one. The registry list doubles as
     * the monitor so two concurrent creates of the same registration cannot both insert.
     * Finish the initial probe before publishing the mutable entry to retries and list readers.
     */
    static Result findOrBuild(ObjectNode params,
                              List<Map<String, Object>> stored,
                              RuntimeSecretVault secretVault,
                              List<Map<String, Object>> acpPresets,
                              Consumer<Map<String, Object>> initialize) {
        ObjectNode effective = withAcpPresetDefaults(params, acpPresets);
        synchronized (stored) {
            Map<String, Object> draft = HarnessRuntimePoolRoutes.buildRuntimeEntryDraft(effective);
            Map<String, Object> existing = findExisting(draft, stored);
            if (existing != null) {
                return new Result(existing, true);
            }
            HarnessRuntimePoolRoutes.storeCreatedRuntimeSecrets(draft, effective, secretVault);
            initialize.accept(draft);
            stored.add(draft);
            return new Result(draft, false);
        }
    }

    static Map<String, Object> result(Map<String, Object> runtimeView, boolean existed) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("runtime", runtimeView);
        out.put("existed", Boolean.valueOf(existed));
        return out;
    }

    private static Map<String, Object> findExisting(Map<String, Object> draft, List<Map<String, Object>> stored) {
        String id = String.valueOf(draft.get("id"));
        for (Map<String, Object> entry : stored) {
            if (id.equals(entry.get("id"))) {
                return entry;
            }
        }
        if (!HarnessRuntimeOrchestrator.RUNTIME_ACP.equals(draft.get("runtimeType"))) {
            return null;
        }
        String key = presetKey(draft);
        for (Map<String, Object> entry : stored) {
            if (key.equals(presetKey(entry)) && sameBaseUrl(draft.get("baseUrl"), entry.get("baseUrl"))) {
                return entry;
            }
        }
        return null;
    }

    private static String presetKey(Map<String, Object> entry) {
        return lower(entry.get("runtimeType")) + '|' + resolveKind(entry) + '|' + resolveIsolation(entry) + '|'
                + lower(entry.get("name"));
    }

    private static String resolveKind(Map<String, Object> entry) {
        String kind = AcpClientCatalog.normalizeKind(AcpClientCatalog.str(entry.get("clientKind")));
        if (kind == null) {
            kind = AcpClientCatalog.inferClientKind(AcpClientCatalog.str(entry.get("command")),
                    AcpClientCatalog.str(entry.get("runtimeType")),
                    AcpClientCatalog.str(entry.get("providerId")),
                    AcpClientCatalog.str(entry.get("id")),
                    AcpClientCatalog.str(entry.get("name")));
        }
        return kind == null ? "" : kind;
    }

    private static String resolveIsolation(Map<String, Object> entry) {
        String raw = AcpClientCatalog.str(entry.get("isolationMode"));
        if (AcpProcessIsolationSupport.MODE_SHARED.equalsIgnoreCase(raw)) {
            return AcpProcessIsolationSupport.MODE_SHARED;
        }
        if (AcpProcessIsolationSupport.MODE_ISOLATED.equalsIgnoreCase(raw)) {
            return AcpProcessIsolationSupport.MODE_ISOLATED;
        }
        return AcpProcessIsolationSupport.defaultIsolationMode(entry);
    }

    /**
     * Fills the launch command (and arguments) of a known ACP preset when the caller omitted them,
     * so onboarding a detected CLI needs no hand-typed {@code kimi acp}-style invocation.
     */
    private static ObjectNode withAcpPresetDefaults(ObjectNode params, List<Map<String, Object>> acpPresets) {
        if (params == null || acpPresets == null || acpPresets.isEmpty()) {
            return params;
        }
        String runtimeType = text(params, "runtimeType");
        if (runtimeType == null) {
            runtimeType = text(params, "type");
        }
        if (!HarnessRuntimeOrchestrator.RUNTIME_ACP.equalsIgnoreCase(runtimeType)) {
            return params;
        }
        String command = text(params, "command");
        boolean hasArgs = params.has("args") && params.get("args").isArray();
        if (command != null && hasArgs) {
            return params;
        }
        String kind = AcpClientCatalog.normalizeKind(text(params, "clientKind"));
        if (kind == null) {
            kind = AcpClientCatalog.inferClientKind(command, runtimeType, text(params, "providerId"),
                    text(params, "id"), text(params, "name"));
        }
        Map<String, Object> preset = findPreset(acpPresets, kind);
        if (preset == null) {
            return params;
        }
        String presetCommand = AcpClientCatalog.str(preset.get("command"));
        if (command == null && presetCommand == null) {
            return params;
        }
        if (command != null && !matchesPresetCommand(command, preset)) {
            return params;
        }
        ObjectNode copy = params.deepCopy();
        if (command == null) {
            copy.put("command", presetCommand);
        }
        if (!hasArgs) {
            ArrayNode args = copy.putArray("args");
            Object rawArgs = preset.get("args");
            if (rawArgs instanceof List) {
                for (Object arg : (List<?>) rawArgs) {
                    args.add(String.valueOf(arg));
                }
            }
        }
        return copy;
    }

    private static Map<String, Object> findPreset(List<Map<String, Object>> acpPresets, String kind) {
        if (kind == null) {
            return null;
        }
        for (Map<String, Object> preset : acpPresets) {
            if (kind.equals(AcpClientCatalog.normalizeKind(AcpClientCatalog.str(preset.get("clientKind"))))) {
                return preset;
            }
        }
        return null;
    }

    private static boolean matchesPresetCommand(String command, Map<String, Object> preset) {
        String base = AcpClientCatalog.extractCommandBaseName(command);
        if (base == null) {
            return false;
        }
        for (String key : new String[]{"command", "cliCommand", "detectedCommand"}) {
            if (base.equalsIgnoreCase(AcpClientCatalog.extractCommandBaseName(AcpClientCatalog.str(preset.get(key))))) {
                return true;
            }
        }
        return false;
    }

    private static String text(ObjectNode params, String key) {
        if (params == null || !params.has(key) || params.get(key).isNull()) {
            return null;
        }
        String value = params.get(key).asText("").trim();
        return value.isEmpty() ? null : value;
    }

    private static String lower(Object value) {
        String text = AcpClientCatalog.str(value);
        return text == null ? "" : text.toLowerCase(Locale.ROOT);
    }

    private static boolean sameBaseUrl(Object first, Object second) {
        String left = trimBaseUrl(first);
        String right = trimBaseUrl(second);
        if (left.equals(right)) return true;
        try {
            // URI equality ignores scheme and host case but preserves case-sensitive relay paths.
            return new URI(left).equals(new URI(right));
        } catch (URISyntaxException invalid) {
            return false;
        }
    }

    private static String trimBaseUrl(Object value) {
        String url = AcpClientCatalog.str(value);
        if (url == null) return "";
        if (url.indexOf('?') >= 0 || url.indexOf('#') >= 0) return url;
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        return url;
    }
}

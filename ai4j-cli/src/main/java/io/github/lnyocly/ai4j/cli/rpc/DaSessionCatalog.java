package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Discovers active workspace {@code da session}s via {@code da --output json session list}
 * with a read-only fallback scan of {@code .da/sessions/<id>} metadata files.
 */
final class DaSessionCatalog {

    private static final int LIST_TIMEOUT_SECONDS = 15;

    private DaSessionCatalog() {
    }

    static List<Map<String, Object>> loadSessions(Path ws,
                                                  DoAnythingRunner.CommandExecutor commandExecutor,
                                                  String binaryOverride) {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        String bin = DoAnythingRunner.resolveBinary(binaryOverride);
        List<String> command = Arrays.asList(bin, "--output", "json", "session", "list");
        DoAnythingRunner.CommandOutcome outcome = commandExecutor.execute(
                command, ws, Collections.<String, String>emptyMap(), LIST_TIMEOUT_SECONDS);
        boolean parsed = false;
        if (outcome != null && !outcome.timedOut && outcome.exitCode == 0) {
            String trimmed = DaSessionBridgeSupport.trimToNull(outcome.output);
            if (trimmed != null && (trimmed.indexOf('[') >= 0 || trimmed.indexOf('{') >= 0)) {
                parsed = true;
            }
            for (ObjectNode node : extractSessionNodes(outcome.output)) {
                Map<String, Object> rec = normalizeSessionNode(node, ws, null);
                if (rec != null) {
                    out.add(rec);
                }
            }
        }
        if (!parsed) {
            out.addAll(scanSessionFiles(ws));
        }
        return out;
    }

    private static List<ObjectNode> extractSessionNodes(String output) {
        List<ObjectNode> nodes = new ArrayList<ObjectNode>();
        String trimmed = DaSessionBridgeSupport.trimToNull(output);
        if (trimmed == null) {
            return nodes;
        }
        int firstBracket = trimmed.indexOf('[');
        int firstBrace = trimmed.indexOf('{');
        if (firstBracket >= 0 && (firstBrace < 0 || firstBracket < firstBrace)) {
            int lastBracket = trimmed.lastIndexOf(']');
            ArrayNode array = lastBracket > firstBracket
                    ? CliJson.parseArrayOrNull(trimmed.substring(firstBracket, lastBracket + 1)) : null;
            if (array != null) {
                for (JsonNode item : array) {
                    if (item != null && item.isObject()) {
                        nodes.add((ObjectNode) item);
                    }
                }
                return nodes;
            }
        }
        int lastBrace = trimmed.lastIndexOf('}');
        ObjectNode root = firstBrace >= 0 && lastBrace > firstBrace
                ? CliJson.parseObjectOrNull(trimmed.substring(firstBrace, lastBrace + 1)) : null;
        if (root == null) {
            return nodes;
        }
        for (String field : new String[]{"sessions", "data", "items", "results"}) {
            JsonNode child = root.get(field);
            if (child != null && child.isArray()) {
                for (JsonNode item : child) {
                    if (item != null && item.isObject()) {
                        nodes.add((ObjectNode) item);
                    }
                }
                return nodes;
            }
            if (child != null && child.isObject()) {
                JsonNode inner = child.get("sessions");
                if (inner != null && inner.isArray()) {
                    for (JsonNode item : inner) {
                        if (item != null && item.isObject()) {
                            nodes.add((ObjectNode) item);
                        }
                    }
                    return nodes;
                }
            }
        }
        if (root.has("session_id") || root.has("sessionId")) {
            nodes.add(root);
        }
        return nodes;
    }

    private static Map<String, Object> normalizeSessionNode(ObjectNode node, Path ws, String fallbackId) {
        if (node == null) {
            return null;
        }
        String id = DaSessionBridgeSupport.firstText(node, "session_id", "sessionId", "id");
        if (id == null) {
            id = fallbackId;
        }
        if (id == null || !DaSessionBridgeSupport.isValidSessionId(id)) {
            return null;
        }
        Map<String, Object> rec = new LinkedHashMap<String, Object>();
        rec.put("session_id", id);
        rec.put("url", DaSessionBridgeSupport.firstText(node, "url", "current_url", "currentUrl",
                "page_url", "pageUrl", "current_page_url", "currentPageUrl"));
        String title = DaSessionBridgeSupport.firstText(node, "title", "name", "case_name", "caseName");
        if (title != null) {
            rec.put("title", title);
        }
        Boolean paused = DaSessionBridgeSupport.firstBoolean(node, "paused_for_human", "pausedForHuman",
                "paused", "human_paused", "humanPaused");
        rec.put("paused_for_human", paused == null ? Boolean.FALSE : paused);
        Boolean attached = DaSessionBridgeSupport.firstBoolean(node, "bridge_attached", "bridgeAttached",
                "preview_bridge", "previewBridge");
        if (attached == null || !attached.booleanValue()) {
            JsonNode bridgeNode = node.get("bridge");
            if (bridgeNode != null && !bridgeNode.isNull()
                    && !(bridgeNode.isBoolean() && !bridgeNode.asBoolean())) {
                attached = Boolean.TRUE;
            }
        }
        rec.put("bridge_attached", attached == null ? Boolean.FALSE : attached);
        rec.put("bridge_ready", Boolean.FALSE);
        rec.put("managed", Boolean.FALSE);
        rec.put("preview_available", Boolean.valueOf(DaSessionPreviewStore.hasPreviewPng(ws, id)));
        return rec;
    }

    private static List<Map<String, Object>> scanSessionFiles(Path ws) {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        Path sessionsDir = ws.resolve(".da").resolve("sessions");
        if (!Files.isDirectory(sessionsDir)) {
            return out;
        }
        List<Path> dirs = new ArrayList<Path>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(sessionsDir)) {
            for (Path path : stream) {
                if (Files.isDirectory(path)) {
                    dirs.add(path);
                }
            }
        } catch (IOException ex) {
            return out;
        }
        Collections.sort(dirs, new Comparator<Path>() {
            @Override
            public int compare(Path left, Path right) {
                return String.valueOf(left.getFileName()).compareTo(String.valueOf(right.getFileName()));
            }
        });
        for (Path dir : dirs) {
            Path fileName = dir.getFileName();
            if (fileName == null) {
                continue;
            }
            String name = fileName.toString();
            if (!DaSessionBridgeSupport.isValidSessionId(name)) {
                continue;
            }
            ObjectNode node = DaSessionBridgeSupport.readFirstJsonObject(dir,
                    new String[]{"session.json", "state.json", "meta.json", "preview.json"});
            Map<String, Object> rec = normalizeSessionNode(
                    node == null ? CliJson.newObject() : node, ws, name);
            if (rec != null) {
                out.add(rec);
            }
        }
        return out;
    }
}

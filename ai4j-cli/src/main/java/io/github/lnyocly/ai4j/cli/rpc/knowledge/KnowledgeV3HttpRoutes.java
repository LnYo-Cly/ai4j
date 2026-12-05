package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Dedicated REST and SSE route layer for Knowledge Base V3 endpoints:
 * <ul>
 *   <li>{@code GET /knowledge/models/discover}</li>
 *   <li>{@code POST /knowledge/models/apply}</li>
 *   <li>{@code GET /knowledge/datasets/{id}/wiki/index}</li>
 *   <li>{@code GET /knowledge/datasets/{id}/wiki/pages}</li>
 *   <li>{@code GET|PUT /knowledge/datasets/{id}/wiki/pages/{slug}}</li>
 *   <li>{@code POST /knowledge/datasets/{id}/wiki/estimate}</li>
 *   <li>{@code POST /knowledge/datasets/{id}/wiki/compile} (SSE by default; {@code ?stream=false} JSON)</li>
 *   <li>{@code POST /knowledge/datasets/{id}/wiki/{runId}/cancel}</li>
 *   <li>{@code POST /knowledge/datasets/{id}/wiki/mirror/sync}</li>
 * </ul>
 * All routes inherit Daemon Token 401 enforcement from {@code Ai4jHttpDaemonServer}.
 */
public final class KnowledgeV3HttpRoutes {

    private KnowledgeV3HttpRoutes() {
    }

    public static boolean handle(String method,
                                 String path,
                                 Map<String, String> query,
                                 Map<String, String> headers,
                                 ObjectNode body,
                                 KnowledgeBaseService knowledgeService,
                                 KnowledgeHttpRoutes.HttpResponder responder) throws Exception {
        if (path == null) {
            return false;
        }
        String m = method == null ? "GET" : method.toUpperCase(Locale.ROOT);

        // GET /knowledge/models/discover
        if ("GET".equals(m) && "/knowledge/models/discover".equals(path)) {
            Map<String, Object> discovered = knowledgeService.getModelDiscoveryService()
                    .discover(knowledgeService.getRagModelsConfig());
            responder.writeJson(200, "OK", discovered);
            return true;
        }

        // POST /knowledge/models/apply
        if ("POST".equals(m) && "/knowledge/models/apply".equals(path)) {
            Map<String, Object> payload = body == null
                    ? new LinkedHashMap<String, Object>()
                    : CliJson.toPlainMap(body);
            responder.writeJson(200, "OK", knowledgeService.applyDiscoveredModels(payload));
            return true;
        }

        if (!path.startsWith("/knowledge/datasets/")) {
            return false;
        }
        String suffix = path.substring("/knowledge/datasets/".length());
        String[] parts = suffix.split("/");
        if (parts.length < 3 || isBlank(parts[0]) || !"wiki".equals(parts[1])) {
            return false;
        }
        final String datasetId = urlDecode(parts[0]);
        final KnowledgeWikiService wiki = knowledgeService.getWikiService();

        // GET /knowledge/datasets/{id}/wiki/index
        if (parts.length == 3 && "index".equals(parts[2]) && "GET".equals(m)) {
            responder.writeJson(200, "OK", wiki.getIndex(datasetId));
            return true;
        }

        // GET /knowledge/datasets/{id}/wiki/pages
        if (parts.length == 3 && "pages".equals(parts[2]) && "GET".equals(m)) {
            responder.writeJson(200, "OK", wiki.listPages(datasetId));
            return true;
        }

        // GET|PUT /knowledge/datasets/{id}/wiki/pages/{slug}
        if (parts.length == 4 && "pages".equals(parts[2])) {
            String slug = urlDecode(parts[3]);
            if ("GET".equals(m)) {
                boolean includeNeighbors = query == null || !"false".equalsIgnoreCase(query.get("includeNeighbors"));
                Map<String, Object> page = wiki.getPage(datasetId, slug, includeNeighbors);
                if (page == null) {
                    responder.writeError(404, "Not Found", "Wiki page not found: " + slug);
                } else {
                    responder.writeJson(200, "OK", page);
                }
                return true;
            }
            if ("PUT".equals(m)) {
                Map<String, Object> payload = body == null
                        ? new LinkedHashMap<String, Object>()
                        : CliJson.toPlainMap(body);
                responder.writeJson(200, "OK", wiki.updatePage(datasetId, slug, payload));
                return true;
            }
        }

        // POST /knowledge/datasets/{id}/wiki/estimate
        if (parts.length == 3 && "estimate".equals(parts[2]) && "POST".equals(m)) {
            boolean incremental = body == null || !body.has("incremental") || body.get("incremental").asBoolean(true);
            responder.writeJson(200, "OK", wiki.estimateCompile(datasetId, incremental));
            return true;
        }

        // POST /knowledge/datasets/{id}/wiki/compile (SSE by default; ?stream=false returns JSON)
        if (parts.length == 3 && "compile".equals(parts[2]) && "POST".equals(m)) {
            final boolean incremental = body == null || !body.has("incremental") || body.get("incremental").asBoolean(true);
            final String language = body == null ? null : CliJson.getString(body, "language");
            wiki.validateBeforeCompile(datasetId);

            boolean stream = shouldStreamCompile(query, headers);
            final AtomicBoolean disconnected = new AtomicBoolean(false);
            if (!stream) {
                responder.writeJson(200, "OK", wiki.compile(datasetId, incremental, language, null, disconnected));
                return true;
            }
            streamCompile(datasetId, incremental, language, wiki, responder, disconnected);
            return true;
        }

        // POST /knowledge/datasets/{id}/wiki/mirror/sync
        if (parts.length == 4 && "mirror".equals(parts[2]) && "sync".equals(parts[3]) && "POST".equals(m)) {
            String mirrorDir = body == null ? null : CliJson.getString(body, "wikiMirrorDir");
            responder.writeJson(200, "OK", wiki.syncMirror(datasetId, mirrorDir));
            return true;
        }

        // POST /knowledge/datasets/{id}/wiki/{runId}/cancel
        if (parts.length == 4 && "cancel".equals(parts[3]) && "POST".equals(m)) {
            String runId = urlDecode(parts[2]);
            boolean cancelled = wiki.cancel(datasetId, runId);
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("datasetId", datasetId);
            out.put("runId", runId);
            out.put("cancelled", Boolean.valueOf(cancelled));
            responder.writeJson(200, "OK", out);
            return true;
        }

        return false;
    }

    private static void streamCompile(String datasetId,
                                      boolean incremental,
                                      String language,
                                      KnowledgeWikiService wiki,
                                      KnowledgeHttpRoutes.HttpResponder responder,
                                      final AtomicBoolean disconnected) throws IOException {
        final OutputStream out = responder.beginSseStream();
        try {
            Map<String, Object> result = wiki.compile(
                    datasetId,
                    incremental,
                    language,
                    new Consumer<Map<String, Object>>() {
                        @Override
                        public void accept(Map<String, Object> ev) {
                            writeSseFrameQuietly(out, "progress", ev, disconnected);
                        }
                    },
                    disconnected);
            if (Boolean.TRUE.equals(result.get("cancelled"))) {
                Map<String, Object> cancelPayload = new LinkedHashMap<String, Object>();
                cancelPayload.put("phase", "CANCELLED");
                cancelPayload.put("cancelled", Boolean.TRUE);
                cancelPayload.put("result", result);
                writeSseFrameQuietly(out, "cancelled", cancelPayload, disconnected);
            } else {
                Map<String, Object> donePayload = new LinkedHashMap<String, Object>();
                donePayload.put("phase", "DONE");
                donePayload.put("progressPercent", Integer.valueOf(100));
                donePayload.put("result", result);
                writeSseFrameQuietly(out, "done", donePayload, disconnected);
            }
        } catch (Exception ex) {
            Map<String, Object> err = new LinkedHashMap<String, Object>();
            err.put("phase", "FAILED");
            err.put("error", ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
            writeSseFrameQuietly(out, "error", err, disconnected);
        }
    }

    private static void writeSseFrameQuietly(OutputStream out, String eventName, Object data, AtomicBoolean disconnected) {
        String frame = "event: " + eventName + "\ndata: " + CliJson.toJson(data) + "\n\n";
        synchronized (out) {
            try {
                out.write(frame.getBytes(StandardCharsets.UTF_8));
                out.flush();
            } catch (IOException ignored) {
                if (disconnected != null) {
                    disconnected.set(true);
                }
            }
        }
    }

    private static boolean shouldStreamCompile(Map<String, String> query, Map<String, String> headers) {
        if (query != null) {
            String streamParam = query.get("stream");
            if ("false".equalsIgnoreCase(streamParam) || "0".equals(streamParam)) {
                return false;
            }
            if ("true".equalsIgnoreCase(streamParam) || "1".equals(streamParam)) {
                return true;
            }
        }
        String accept = headers == null ? null : headers.get("accept");
        if (accept != null && accept.toLowerCase(Locale.ROOT).contains("application/json")
                && !accept.toLowerCase(Locale.ROOT).contains("text/event-stream")) {
            return false;
        }
        return true;
    }

    private static String urlDecode(String raw) {
        try {
            return URLDecoder.decode(raw, "UTF-8");
        } catch (Exception ignored) {
            return raw;
        }
    }

    private static boolean isBlank(String v) {
        return v == null || v.trim().isEmpty();
    }
}

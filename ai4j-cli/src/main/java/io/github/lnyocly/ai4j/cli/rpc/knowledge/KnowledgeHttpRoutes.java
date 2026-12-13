package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.rag.RagPipelineProfile;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionResult;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * REST and SSE route handler for all {@code /knowledge/**} (and {@code /api/knowledge/**})
 * endpoints in {@code Ai4jHttpDaemonServer}.
 */
public final class KnowledgeHttpRoutes {

    private KnowledgeHttpRoutes() {
    }

    public interface HttpResponder {
        void writeJson(int status, String reason, Object payload) throws IOException;
        void writeError(int status, String reason, String message) throws IOException;
        void writeBinary(int status, String reason, String contentType, byte[] bytes) throws IOException;
        OutputStream beginSseStream() throws IOException;
    }

    public static boolean handle(String method,
                                 String path,
                                 Map<String, String> query,
                                 Map<String, String> headers,
                                 ObjectNode body,
                                 KnowledgeBaseService knowledgeService,
                                 KnowledgeSessionBinder sessionBinder,
                                 HttpResponder responder) throws Exception {
        return handle(method, path, query, headers, body, knowledgeService, sessionBinder, responder, true);
    }

    public static boolean handle(String method,
                                 String path,
                                 Map<String, String> query,
                                 Map<String, String> headers,
                                 ObjectNode body,
                                 KnowledgeBaseService knowledgeService,
                                 KnowledgeSessionBinder sessionBinder,
                                 HttpResponder responder,
                                 boolean loopbackClient) throws Exception {
        if (path == null || (!"/knowledge".equals(path) && !path.startsWith("/knowledge/"))) {
            return false;
        }
        String m = method == null ? "GET" : method.toUpperCase(Locale.ROOT);
        Map<String, String> q = query == null ? new LinkedHashMap<String, String>() : query;
        Map<String, String> h = headers == null ? new LinkedHashMap<String, String>() : headers;

        if ("GET".equals(m) && "/knowledge/presets".equals(path)) {
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("presets", knowledgeService.listPresets());
            responder.writeJson(200, "OK", out);
            return true;
        }

        if ("POST".equals(m) && "/knowledge/paths/inspect".equals(path)) {
            if (!loopbackClient) {
                responder.writeError(403, "Forbidden", "Path inspection is restricted to loopback requests");
                return true;
            }
            JsonNode pathsNode = body == null ? null : body.get("paths");
            if (pathsNode == null || !pathsNode.isArray()) {
                responder.writeError(400, "Bad Request", "paths array is required");
                return true;
            }
            List<String> rawPaths = new ArrayList<String>();
            ArrayNode arr = (ArrayNode) pathsNode;
            for (int i = 0; i < arr.size(); i++) {
                JsonNode elem = arr.get(i);
                rawPaths.add(elem == null || elem.isNull() ? "" : elem.asText(""));
            }
            responder.writeJson(200, "OK", KnowledgeLocalPathSupport.inspectPaths(rawPaths));
            return true;
        }

        if ("POST".equals(m) && "/knowledge/search".equals(path)) {
            KnowledgeDatasetModels.SearchRequest req = parseSearchRequest(body);
            try {
                if (req.datasetIds != null) {
                    for (String dsId : req.datasetIds) {
                        knowledgeService.getVersionService().enforceAllowed("search", dsId, null);
                    }
                } else {
                    knowledgeService.getVersionService().enforceAllowed("search", null, null);
                }
                KnowledgeDatasetModels.SearchResponse searchResp = knowledgeService.search(req);
                if (searchResp != null && searchResp.hits != null && !searchResp.hits.isEmpty()) {
                    List<KnowledgeDatasetModels.SearchHitView> allowedHits = new ArrayList<KnowledgeDatasetModels.SearchHitView>(searchResp.hits.size());
                    for (KnowledgeDatasetModels.SearchHitView hit : searchResp.hits) {
                        if (hit != null && knowledgeService.getVersionService().isAllowed("read_document", hit.datasetId, hit.documentId)) {
                            io.github.lnyocly.ai4j.rag.version.DocumentVersionSnapshot snap =
                                    knowledgeService.getVersionService().getLatestSnapshot(hit.scope, hit.datasetId, hit.documentId);
                            if (snap != null && snap.getVersion() > 0) {
                                hit.documentVersion = Integer.valueOf(snap.getVersion());
                                hit.indexStatus = snap.getIndexStatus().getWireValue();
                            }
                            allowedHits.add(hit);
                        }
                    }
                    searchResp.hits = allowedHits;
                }
                responder.writeJson(200, "OK", searchResp);
            } catch (KnowledgeDocumentVersionService.KnowledgeAccessDeniedException denied) {
                responder.writeJson(403, "Forbidden", KnowledgeDocumentVersionService.buildForbiddenPayload(denied));
            }
            return true;
        }

        if ("POST".equals(m) && "/knowledge/manifest/validate".equals(path)) {
            String rawJson = body == null ? null : CliJson.getString(body, "rawJson");
            if (isBlank(rawJson) && body != null) {
                rawJson = body.toString();
            }
            WorkspaceKnowledgeManifest.validateRawManifestJson(rawJson);
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("valid", Boolean.TRUE);
            responder.writeJson(200, "OK", out);
            return true;
        }

        // /knowledge/datasets
        if ("/knowledge/datasets".equals(path)) {
            if ("GET".equals(m)) {
                String scopeRaw = q.get("scope");
                KnowledgeDatasetModels.DatasetScope scope = isBlank(scopeRaw)
                        ? null : KnowledgeDatasetModels.DatasetScope.fromValue(scopeRaw);
                Map<String, Object> out = new LinkedHashMap<String, Object>();
                out.put("datasets", knowledgeService.listDatasets(scope));
                responder.writeJson(200, "OK", out);
                return true;
            }
            if ("POST".equals(m)) {
                KnowledgeBaseService.CreateDatasetRequest req = parseCreateDatasetRequest(body);
                KnowledgeDatasetModels.DatasetView created = knowledgeService.createDataset(req);
                responder.writeJson(201, "Created", created);
                return true;
            }
        }

        // /knowledge/assets/{datasetId}/{assetId}
        if ("GET".equals(m) && path.startsWith("/knowledge/assets/")) {
            String rest = path.substring("/knowledge/assets/".length());
            int slash = rest.indexOf('/');
            if (slash > 0 && slash + 1 < rest.length()) {
                String datasetId = urlDecode(rest.substring(0, slash));
                String assetId = urlDecode(rest.substring(slash + 1));
                RemoteRagConnector.RemoteAsset asset = knowledgeService.loadAsset(datasetId, assetId);
                if (asset == null) {
                    responder.writeError(404, "Not Found", "Asset not found: " + assetId);
                } else {
                    responder.writeBinary(200, "OK", asset.contentType, asset.bytes);
                }
                return true;
            }
        }

        // /knowledge/sessions/{sessionId}/mount
        if (path.startsWith("/knowledge/sessions/") && path.endsWith("/mount")) {
            String sessionId = urlDecode(path.substring("/knowledge/sessions/".length(), path.length() - "/mount".length()));
            if ("GET".equals(m)) {
                responder.writeJson(200, "OK", sessionBinder.getMount(sessionId));
                return true;
            }
            if ("PUT".equals(m) || "POST".equals(m)) {
                List<String> dsIds = parseStringList(body == null ? null : body.get("mountedDatasetIds"));
                String modeStr = body == null ? null : CliJson.getString(body, "retrievalMode");
                KnowledgeDatasetModels.SessionRetrievalMode mode = isBlank(modeStr)
                        ? KnowledgeDatasetModels.SessionRetrievalMode.TOOL_AUTO
                        : KnowledgeDatasetModels.SessionRetrievalMode.fromValue(modeStr);
                responder.writeJson(200, "OK", sessionBinder.setMount(sessionId, dsIds, mode));
                return true;
            }
        }

        // V2 routes (/knowledge/mcp*, /knowledge/distill/*, and /knowledge/datasets/{id}/eval-dataset|auto-tune*)
        if (KnowledgeV2HttpRoutes.handle(m, path, q, h, body, knowledgeService, sessionBinder, responder)) {
            return true;
        }

        // V3 routes (/knowledge/models/*, /knowledge/datasets/{id}/wiki/*)
        if (KnowledgeV3HttpRoutes.handle(m, path, q, h, body, knowledgeService, responder)) {
            return true;
        }

        // W11 versioned citation routes (/knowledge/datasets/{id}/documents/{docId}/versions[/{version}])
        if (KnowledgeVersionedHttpRoutes.handle(m, path, q, knowledgeService, responder)) {
            return true;
        }

        // /knowledge/datasets/{id}...
        if (path.startsWith("/knowledge/datasets/")) {
            return handleDatasetSubRoute(m, path.substring("/knowledge/datasets/".length()),
                    q, h, body, knowledgeService, responder, loopbackClient);
        }

        responder.writeError(404, "Not Found", "Unknown knowledge route: " + m + " " + path);
        return true;
    }

    private static boolean handleDatasetSubRoute(String method,
                                                 String suffix,
                                                 Map<String, String> query,
                                                 Map<String, String> headers,
                                                 ObjectNode body,
                                                 KnowledgeBaseService service,
                                                 HttpResponder responder,
                                                 boolean loopbackClient) throws Exception {
        String[] parts = suffix.split("/");
        if (parts.length == 0 || isBlank(parts[0])) {
            responder.writeError(400, "Bad Request", "datasetId is required");
            return true;
        }
        final String datasetId = urlDecode(parts[0]);

        // /knowledge/datasets/{id}
        if (parts.length == 1) {
            if ("GET".equals(method)) {
                responder.writeJson(200, "OK", service.getDataset(datasetId));
                return true;
            }
            if ("PATCH".equals(method) || "PUT".equals(method)) {
                responder.writeJson(200, "OK", service.updateDataset(datasetId, parseUpdateDatasetRequest(body)));
                return true;
            }
            if ("DELETE".equals(method)) {
                boolean deleted = service.deleteDataset(datasetId);
                Map<String, Object> out = new LinkedHashMap<String, Object>();
                out.put("datasetId", datasetId);
                out.put("deleted", Boolean.valueOf(deleted));
                responder.writeJson(200, "OK", out);
                return true;
            }
        }

        // /knowledge/datasets/{id}/documents
        if (parts.length == 2 && "documents".equals(parts[1]) && "GET".equals(method)) {
            try {
                KnowledgeDatasetModels.DatasetRecord rec = service.findDatasetRecord(datasetId);
                Map<String, Object> out = new LinkedHashMap<String, Object>();
                out.put("datasetId", datasetId);
                if (rec != null) {
                    out.put("documents", service.getVersionService().enrichDocumentSummaries(rec, service.listDocuments(datasetId)));
                } else {
                    out.put("documents", service.listDocuments(datasetId));
                }
                responder.writeJson(200, "OK", out);
            } catch (KnowledgeDocumentVersionService.KnowledgeAccessDeniedException denied) {
                responder.writeJson(403, "Forbidden", KnowledgeDocumentVersionService.buildForbiddenPayload(denied));
            }
            return true;
        }

        // /knowledge/datasets/{id}/documents/upload
        if (parts.length == 3 && "documents".equals(parts[1]) && "upload".equals(parts[2]) && "POST".equals(method)) {
            String fileName = body == null ? null : firstNonBlank(CliJson.getString(body, "fileName"), CliJson.getString(body, "name"));
            String title = body == null ? null : CliJson.getString(body, "title");
            String docId = body == null ? null : CliJson.getString(body, "documentId");
            String content = body == null ? null : CliJson.getString(body, "content");
            String contentBase64 = body == null ? null : CliJson.getString(body, "contentBase64");
            String localFilePath = body == null ? null : CliJson.getString(body, "localFilePath");
            String mimeType = body == null ? null : CliJson.getString(body, "mimeType");
            try {
                if (!isBlank(localFilePath)) {
                    if (!loopbackClient) {
                        responder.writeError(403, "Forbidden", "localFilePath upload is restricted to loopback requests");
                        return true;
                    }
                    if (content != null || !isBlank(contentBase64)) {
                        responder.writeError(400, "Bad Request",
                                "localFilePath is mutually exclusive with content and contentBase64");
                        return true;
                    }
                    IngestionResult res = service.uploadLocalFileDocument(
                            datasetId, localFilePath, fileName, title, docId, mimeType);
                    responder.writeJson(200, "OK", res);
                    return true;
                }
                IngestionResult res = service.uploadDocument(datasetId, fileName, title, docId, content, contentBase64, mimeType);
                responder.writeJson(200, "OK", res);
            } catch (KnowledgeLocalPathSupport.PayloadTooLargeException ex) {
                responder.writeError(413, "Payload Too Large", ex.getMessage());
            }
            return true;
        }

        // /knowledge/datasets/{id}/documents/{docId}
        if (parts.length == 3 && "documents".equals(parts[1])) {
            String docId = urlDecode(parts[2]);
            if ("GET".equals(method)) {
                try {
                    KnowledgeDatasetModels.DatasetRecord rec = service.findDatasetRecord(datasetId);
                    if (rec != null) {
                        service.getVersionService().enforceAllowed("read_document", datasetId, docId);
                    }
                    Map<String, Object> detail = service.getDocumentDetail(datasetId, docId);
                    if (detail == null) {
                        responder.writeError(404, "Not Found", "Document not found: " + docId);
                    } else {
                        if (rec != null) {
                            service.getVersionService().enrichDocumentDetail(rec, docId, detail);
                        }
                        responder.writeJson(200, "OK", detail);
                    }
                } catch (KnowledgeDocumentVersionService.KnowledgeAccessDeniedException denied) {
                    responder.writeJson(403, "Forbidden", KnowledgeDocumentVersionService.buildForbiddenPayload(denied));
                }
                return true;
            }
            if ("DELETE".equals(method)) {
                boolean deleted = service.deleteDocument(datasetId, docId);
                Map<String, Object> out = new LinkedHashMap<String, Object>();
                out.put("datasetId", datasetId);
                out.put("documentId", docId);
                out.put("deleted", Boolean.valueOf(deleted));
                responder.writeJson(200, "OK", out);
                return true;
            }
        }

        // /knowledge/datasets/{id}/notes
        if (parts.length == 2 && "notes".equals(parts[1]) && "POST".equals(method)) {
            String docId = body == null ? null : CliJson.getString(body, "documentId");
            String title = body == null ? null : CliJson.getString(body, "title");
            String content = body == null ? null : CliJson.getString(body, "content");
            List<String> tags = parseStringList(body == null ? null : body.get("tags"));
            IngestionResult res = service.upsertInlineNote(datasetId, docId, title, content, tags);
            responder.writeJson(201, "Created", res);
            return true;
        }

        // /knowledge/datasets/{id}/notes/{docId}
        if (parts.length == 3 && "notes".equals(parts[1]) && "PUT".equals(method)) {
            String docId = urlDecode(parts[2]);
            String title = body == null ? null : CliJson.getString(body, "title");
            String content = body == null ? null : CliJson.getString(body, "content");
            List<String> tags = parseStringList(body == null ? null : body.get("tags"));
            IngestionResult res = service.upsertInlineNote(datasetId, docId, title, content, tags);
            responder.writeJson(200, "OK", res);
            return true;
        }

        // /knowledge/datasets/{id}/preview
        if (parts.length == 2 && "preview".equals(parts[1]) && "POST".equals(method)) {
            String docId = body == null ? null : CliJson.getString(body, "documentId");
            String fileName = body == null ? null : CliJson.getString(body, "fileName");
            String content = body == null ? null : CliJson.getString(body, "content");
            String contentBase64 = body == null ? null : CliJson.getString(body, "contentBase64");
            RagPipelineProfile.Preset preset = parsePreset(body == null ? null : CliJson.getString(body, "preset"));
            RagPipelineProfile profile = parseProfile(body == null ? null : body.get("profile"));
            responder.writeJson(200, "OK", service.previewDocumentChunks(
                    datasetId, docId, fileName, content, contentBase64, preset, profile));
            return true;
        }

        // /knowledge/datasets/{id}/sync/status
        if (parts.length == 3 && "sync".equals(parts[1]) && "status".equals(parts[2]) && "GET".equals(method)) {
            responder.writeJson(200, "OK", service.getSyncStatus(datasetId));
            return true;
        }

        // /knowledge/datasets/{id}/sync (JSON or SSE)
        if (parts.length == 2 && "sync".equals(parts[1]) && "POST".equals(method)) {
            KnowledgeDatasetModels.DatasetRecord rec = service.findDatasetRecord(datasetId);
            if (rec == null) {
                responder.writeError(404, "Not Found", "Knowledge dataset not found: " + datasetId);
                return true;
            }
            if (rec.scope == KnowledgeDatasetModels.DatasetScope.REMOTE || isBlank(rec.linkedFolderPath)) {
                responder.writeError(400, "Bad Request", "Dataset does not have a local linked folder: " + rec.id);
                return true;
            }
            final AtomicBoolean cancelled = new AtomicBoolean(false);
            if (wantsSse(query, headers)) {
                streamProgressOperation(responder, cancelled, new ProgressOperation() {
                    @Override
                    public Object run(Consumer<KnowledgeDatasetModels.ProgressEvent> sink) throws Exception {
                        return service.syncLinkedFolder(datasetId, sink, cancelled);
                    }
                });
            } else {
                responder.writeJson(200, "OK", service.syncLinkedFolder(datasetId, null, cancelled));
            }
            return true;
        }

        // /knowledge/datasets/{id}/reindex (JSON or SSE)
        if (parts.length == 2 && "reindex".equals(parts[1]) && "POST".equals(method)) {
            KnowledgeDatasetModels.DatasetRecord rec = service.findDatasetRecord(datasetId);
            if (rec == null) {
                responder.writeError(404, "Not Found", "Knowledge dataset not found: " + datasetId);
                return true;
            }
            if (rec.scope == KnowledgeDatasetModels.DatasetScope.REMOTE) {
                responder.writeError(400, "Bad Request", "Shadow reindex is only applicable to local datasets: " + rec.id);
                return true;
            }
            final AtomicBoolean cancelled = new AtomicBoolean(false);
            if (wantsSse(query, headers)) {
                streamProgressOperation(responder, cancelled, new ProgressOperation() {
                    @Override
                    public Object run(Consumer<KnowledgeDatasetModels.ProgressEvent> sink) throws Exception {
                        return service.reindexDatasetShadow(datasetId, sink, cancelled);
                    }
                });
            } else {
                responder.writeJson(200, "OK", service.reindexDatasetShadow(datasetId, null, cancelled));
            }
            return true;
        }

        responder.writeError(404, "Not Found", "Unknown dataset route: " + method + " /knowledge/datasets/" + suffix);
        return true;
    }

    private interface ProgressOperation {
        Object run(Consumer<KnowledgeDatasetModels.ProgressEvent> sink) throws Exception;
    }

    private static void streamProgressOperation(HttpResponder responder,
                                                final AtomicBoolean cancelled,
                                                ProgressOperation operation) throws IOException {
        final OutputStream out = responder.beginSseStream();
        try {
            Object finalResult = operation.run(new Consumer<KnowledgeDatasetModels.ProgressEvent>() {
                @Override
                public void accept(KnowledgeDatasetModels.ProgressEvent ev) {
                    writeSseFrameQuietly(out, "progress", ev, cancelled);
                }
            });
            writeSseFrameQuietly(out, "done", finalResult, cancelled);
        } catch (Exception ex) {
            Map<String, Object> err = new LinkedHashMap<String, Object>();
            err.put("error", ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
            writeSseFrameQuietly(out, "error", err, cancelled);
        }
    }

    private static void writeSseFrameQuietly(OutputStream out, String eventName, Object data, AtomicBoolean cancelled) {
        String frame = "event: " + eventName + "\ndata: " + CliJson.toJson(data) + "\n\n";
        synchronized (out) {
            try {
                out.write(frame.getBytes(StandardCharsets.UTF_8));
                out.flush();
            } catch (IOException ignored) {
                if (cancelled != null) {
                    cancelled.set(true);
                }
            }
        }
    }

    private static boolean wantsSse(Map<String, String> query, Map<String, String> headers) {
        if (query != null && ("true".equalsIgnoreCase(query.get("stream")) || "1".equals(query.get("stream")))) {
            return true;
        }
        String accept = headers == null ? null : headers.get("accept");
        return accept != null && accept.toLowerCase(Locale.ROOT).contains("text/event-stream");
    }

    private static KnowledgeBaseService.CreateDatasetRequest parseCreateDatasetRequest(ObjectNode body) {
        if (body == null) {
            throw new IllegalArgumentException("Request body is required");
        }
        KnowledgeBaseService.CreateDatasetRequest req = new KnowledgeBaseService.CreateDatasetRequest();
        req.id = CliJson.getString(body, "id");
        req.name = CliJson.getString(body, "name");
        req.description = CliJson.getString(body, "description");
        String scopeRaw = CliJson.getString(body, "scope");
        if (!isBlank(scopeRaw)) {
            req.scope = KnowledgeDatasetModels.DatasetScope.fromValue(scopeRaw);
        }
        String stRaw = CliJson.getString(body, "sourceType");
        if (!isBlank(stRaw)) {
            req.sourceType = KnowledgeDatasetModels.DatasetSourceType.fromValue(stRaw);
        }
        req.preset = parsePreset(CliJson.getString(body, "preset"));
        req.profile = parseProfile(body.get("profile"));
        req.linkedFolderPath = CliJson.getString(body, "linkedFolderPath");
        req.manifestRelativePath = firstNonBlank(CliJson.getString(body, "manifestRelativePath"), CliJson.getString(body, "relativePath"));
        req.persistToManifest = body.has("persistToManifest") && body.get("persistToManifest").asBoolean(false);
        req.autoSync = body.has("autoSync") && body.get("autoSync").asBoolean(false);
        req.wikiMirrorDir = CliJson.getString(body, "wikiMirrorDir");
        req.autoCompileWikiOnSync = body.has("autoCompileWikiOnSync") && body.get("autoCompileWikiOnSync").asBoolean(false);
        req.autoMountWorkspace = body.has("autoMountWorkspace") && body.get("autoMountWorkspace").asBoolean(false);
        req.readOnly = body.has("readOnly") && body.get("readOnly").asBoolean(false);
        req.remote = parseRemoteConfig(body.get("remote"));
        req.remoteBearerToken = firstNonBlank(CliJson.getString(body, "remoteBearerToken"), CliJson.getString(body, "bearerToken"));
        return req;
    }

    private static KnowledgeBaseService.UpdateDatasetRequest parseUpdateDatasetRequest(ObjectNode body) {
        KnowledgeBaseService.UpdateDatasetRequest req = new KnowledgeBaseService.UpdateDatasetRequest();
        if (body == null) {
            return req;
        }
        req.name = CliJson.getString(body, "name");
        if (body.has("description")) req.description = CliJson.getString(body, "description");
        req.preset = parsePreset(CliJson.getString(body, "preset"));
        req.profile = parseProfile(body.get("profile"));
        if (body.has("linkedFolderPath")) req.linkedFolderPath = CliJson.getString(body, "linkedFolderPath");
        if (body.has("manifestRelativePath") || body.has("relativePath")) {
            req.manifestRelativePath = firstNonBlank(CliJson.getString(body, "manifestRelativePath"), CliJson.getString(body, "relativePath"));
        }
        if (body.has("persistToManifest")) req.persistToManifest = Boolean.valueOf(body.get("persistToManifest").asBoolean(false));
        if (body.has("autoSync")) req.autoSync = Boolean.valueOf(body.get("autoSync").asBoolean(false));
        if (body.has("wikiMirrorDir")) req.wikiMirrorDir = body.get("wikiMirrorDir").isNull() ? "" : body.get("wikiMirrorDir").asText("");
        if (body.has("autoCompileWikiOnSync")) req.autoCompileWikiOnSync = Boolean.valueOf(body.get("autoCompileWikiOnSync").asBoolean(false));
        if (body.has("autoMountWorkspace")) req.autoMountWorkspace = Boolean.valueOf(body.get("autoMountWorkspace").asBoolean(false));
        if (body.has("readOnly")) req.readOnly = Boolean.valueOf(body.get("readOnly").asBoolean(false));
        if (body.has("remote")) req.remote = parseRemoteConfig(body.get("remote"));
        if (body.has("remoteBearerToken") || body.has("bearerToken")) {
            req.remoteBearerToken = firstNonBlank(CliJson.getString(body, "remoteBearerToken"), CliJson.getString(body, "bearerToken"));
        }
        return req;
    }

    private static KnowledgeDatasetModels.SearchRequest parseSearchRequest(ObjectNode body) {
        if (body == null) {
            throw new IllegalArgumentException("Search request body is required");
        }
        KnowledgeDatasetModels.SearchRequest req = new KnowledgeDatasetModels.SearchRequest();
        req.query = CliJson.getString(body, "query");
        req.datasetIds = parseStringList(body.get("datasetIds"));
        if (req.datasetIds.isEmpty()) {
            String single = CliJson.getString(body, "datasetId");
            if (!isBlank(single)) {
                req.datasetIds = new ArrayList<String>();
                req.datasetIds.add(single.trim());
            }
        }
        if (body.has("topK") && body.get("topK").isNumber()) {
            req.topK = Integer.valueOf(body.get("topK").asInt());
        }
        if (body.has("minScore") && body.get("minScore").isNumber()) {
            req.minScore = Float.valueOf((float) body.get("minScore").asDouble());
        }
        if (body.has("confidenceThreshold") && body.get("confidenceThreshold").isNumber()) {
            req.confidenceThreshold = Float.valueOf((float) body.get("confidenceThreshold").asDouble());
        }
        if (body.has("includeTrace") && !body.get("includeTrace").isNull()) {
            req.includeTrace = Boolean.valueOf(body.get("includeTrace").asBoolean(true));
        }
        req.overrideProfile = parseProfile(body.has("overrideProfile") ? body.get("overrideProfile") : body.get("profile"));
        return req;
    }

    private static KnowledgeDatasetModels.RemoteConfig parseRemoteConfig(JsonNode node) {
        if (node == null || !node.isObject()) {
            return null;
        }
        return JsonCodec.treeToValue(node, KnowledgeDatasetModels.RemoteConfig.class);
    }

    private static RagPipelineProfile parseProfile(JsonNode node) {
        if (node == null || !node.isObject()) {
            return null;
        }
        return JsonCodec.treeToValue(node, RagPipelineProfile.class);
    }

    private static RagPipelineProfile.Preset parsePreset(String raw) {
        return isBlank(raw) ? null : RagPipelineProfile.Preset.fromValue(raw);
    }

    private static List<String> parseStringList(JsonNode node) {
        if (node == null || !node.isArray()) {
            return new ArrayList<String>();
        }
        List<String> out = new ArrayList<String>();
        ArrayNode arr = (ArrayNode) node;
        for (int i = 0; i < arr.size(); i++) {
            String item = CliJson.getString(arr, i);
            if (!isBlank(item)) {
                out.add(item.trim());
            }
        }
        return out;
    }

    private static String urlDecode(String raw) {
        try {
            return URLDecoder.decode(raw, "UTF-8");
        } catch (Exception ignored) {
            return raw;
        }
    }

    private static String firstNonBlank(String a, String b) {
        if (!isBlank(a)) return a.trim();
        if (!isBlank(b)) return b.trim();
        return null;
    }

    private static boolean isBlank(String v) {
        return v == null || v.trim().isEmpty();
    }
}

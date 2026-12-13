package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import java.net.URLDecoder;
import java.util.Locale;
import java.util.Map;

/**
 * Dedicated route handler for versioned document inspection endpoints in {@code ai4j-cli}:
 * <ul>
 *   <li>{@code GET /knowledge/datasets/{id}/documents/{docId}/versions}</li>
 *   <li>{@code GET /knowledge/datasets/{id}/documents/{docId}/versions/{version}}</li>
 * </ul>
 */
public final class KnowledgeVersionedHttpRoutes {

    private KnowledgeVersionedHttpRoutes() {
    }

    public static boolean handle(String method,
                                 String path,
                                 Map<String, String> query,
                                 KnowledgeBaseService knowledgeService,
                                 KnowledgeHttpRoutes.HttpResponder responder) throws Exception {
        if (path == null || !path.startsWith("/knowledge/datasets/")) {
            return false;
        }
        String m = method == null ? "GET" : method.toUpperCase(Locale.ROOT);
        if (!"GET".equals(m)) {
            return false;
        }
        String suffix = path.substring("/knowledge/datasets/".length());
        String[] parts = suffix.split("/");
        if (parts.length < 4 || !"documents".equals(parts[1]) || !"versions".equals(parts[3])) {
            return false;
        }
        String datasetId = urlDecode(parts[0]);
        String docId = urlDecode(parts[2]);

        try {
            KnowledgeDatasetModels.DatasetRecord rec = knowledgeService.findDatasetRecord(datasetId);
            if (rec == null) {
                responder.writeError(404, "Not Found", "Knowledge dataset not found: " + datasetId);
                return true;
            }
            if (parts.length == 4) {
                Map<String, Object> versions = knowledgeService.getVersionService().listDocumentVersions(rec, docId);
                if (versions == null) {
                    responder.writeError(404, "Not Found", "Document versions not found: " + docId);
                } else {
                    responder.writeJson(200, "OK", versions);
                }
                return true;
            }
            if (parts.length == 5) {
                int version;
                try {
                    version = Integer.parseInt(parts[4].trim());
                } catch (NumberFormatException ex) {
                    responder.writeError(400, "Bad Request", "Invalid document version: " + parts[4]);
                    return true;
                }
                String passageId = query == null ? null : query.get("passageId");
                Map<String, Object> snap = knowledgeService.getVersionService()
                        .getDocumentVersion(rec, docId, version, passageId);
                if (snap == null) {
                    responder.writeError(404, "Not Found", "Document version not found: " + docId + " v" + version);
                } else {
                    responder.writeJson(200, "OK", snap);
                }
                return true;
            }
            return false;
        } catch (KnowledgeDocumentVersionService.KnowledgeAccessDeniedException denied) {
            responder.writeJson(403, "Forbidden", KnowledgeDocumentVersionService.buildForbiddenPayload(denied));
            return true;
        }
    }

    private static String urlDecode(String raw) {
        try {
            return URLDecoder.decode(raw, "UTF-8");
        } catch (Exception ignored) {
            return raw;
        }
    }
}

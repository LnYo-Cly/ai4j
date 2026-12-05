package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.agent.rag.KnowledgeGrepDataSource;
import io.github.lnyocly.ai4j.agent.rag.KnowledgeGrepTool;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.rag.ingestion.LocalFileDocumentChunkStore;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Package-private {@code kb_grep} execution helper for {@link KnowledgeMcpHandler}.
 */
final class KnowledgeMcpGrepSupport {

    private KnowledgeMcpGrepSupport() {
    }

    static Map<String, Object> executeGrep(ObjectNode args,
                                           String sessionId,
                                           KnowledgeBaseService knowledgeService,
                                           KnowledgeSessionBinder sessionBinder) {
        String pattern = CliJson.getString(args, "pattern");
        if (isBlank(pattern)) {
            throw new IllegalArgumentException("Invalid params: 'pattern' is required");
        }
        List<String> datasetIds = KnowledgeMcpHandler.parseStringList(args.get("datasetIds"));
        if (datasetIds.isEmpty()) {
            String singleId = CliJson.getString(args, "datasetId");
            if (!isBlank(singleId)) {
                datasetIds = Collections.singletonList(singleId.trim());
            }
        }
        if (datasetIds.isEmpty() && sessionBinder != null && !isBlank(sessionId)) {
            KnowledgeDatasetModels.SessionMountConfig mount = sessionBinder.getMount(sessionId);
            if (mount != null && mount.mountedDatasetIds != null && !mount.mountedDatasetIds.isEmpty()) {
                datasetIds = new ArrayList<String>(mount.mountedDatasetIds);
            }
        }
        if (datasetIds.isEmpty()) {
            List<KnowledgeDatasetModels.DatasetView> all = knowledgeService.listDatasets(null);
            for (KnowledgeDatasetModels.DatasetView ds : all) {
                if (ds != null && ds.scope != KnowledgeDatasetModels.DatasetScope.REMOTE && !isBlank(ds.id)) {
                    datasetIds.add(ds.id);
                }
            }
        }

        String documentId = CliJson.getString(args, "documentId");
        boolean caseInsensitive = args.has("caseInsensitive") && args.get("caseInsensitive").asBoolean(false);
        boolean fixedStrings = args.has("fixedStrings") && args.get("fixedStrings").asBoolean(false);
        int contextLines = args.has("contextLines") && args.get("contextLines").isNumber()
                ? clamp(args.get("contextLines").asInt(1), 0, KnowledgeGrepTool.MAX_CONTEXT_LINES)
                : KnowledgeGrepTool.DEFAULT_CONTEXT_LINES;
        String outputMode = CliJson.getString(args, "outputMode");
        int maxResults = args.has("maxResults") && args.get("maxResults").isNumber()
                ? clamp(args.get("maxResults").asInt(KnowledgeGrepTool.DEFAULT_MAX_RESULTS), 1, KnowledgeGrepTool.MAX_ALLOWED_RESULTS)
                : KnowledgeGrepTool.DEFAULT_MAX_RESULTS;

        List<LocalFileDocumentChunkStore.StoredDocument> stored = knowledgeService.loadAllStoredDocuments(datasetIds);
        List<KnowledgeGrepDataSource.KnowledgeDocumentText> docs = new ArrayList<KnowledgeGrepDataSource.KnowledgeDocumentText>();
        if (stored != null) {
            for (LocalFileDocumentChunkStore.StoredDocument doc : stored) {
                if (doc == null || isBlank(doc.getNormalizedContent())) {
                    continue;
                }
                docs.add(KnowledgeGrepDataSource.KnowledgeDocumentText.builder()
                        .datasetId(doc.getDataset())
                        .documentId(doc.getDocumentId())
                        .sourceName(firstNonBlank(doc.getSourceName(), doc.getTitle(), doc.getDocumentId()))
                        .title(doc.getTitle())
                        .content(doc.getNormalizedContent())
                        .metadata(doc.getMetadata())
                        .build());
            }
        }

        KnowledgeGrepTool.GrepOutcome outcome = KnowledgeGrepTool.grepDocuments(
                docs, pattern.trim(), documentId, caseInsensitive, fixedStrings,
                contextLines, outputMode, maxResults, null);
        Map<String, Object> structured = outcome.toStructuredMap();
        structured.put("searchedDatasetIds", datasetIds);
        if (!isBlank(sessionId)) {
            structured.put("sessionId", sessionId);
        }
        return KnowledgeMcpHandler.buildToolResult(KnowledgeGrepTool.formatOutcomeText(outcome), structured, false);
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static String firstNonBlank(String... vals) {
        if (vals == null) {
            return null;
        }
        for (String v : vals) {
            if (!isBlank(v)) {
                return v.trim();
            }
        }
        return null;
    }

    private static boolean isBlank(String v) {
        return v == null || v.trim().isEmpty();
    }
}

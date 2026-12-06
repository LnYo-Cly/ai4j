package io.github.lnyocly.ai4j.rag;

import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletionResponse;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.Choice;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.Content;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Shared LLM-facing RAG tool formatting, document chunk window fetching, and Markdown table
 * rendering helpers reused across {@code ai4j-agent} and {@code ai4j-mcp} to keep tool output
 * contracts consistent without cross-module code duplication.
 */
public final class RagToolFormattingSupport {

    private RagToolFormattingSupport() {
    }

    /**
     * Formats a {@link RagResult} into concise LLM-facing context text with confidence tags,
     * {@code [S1]} citations, and {@code [IMG:assetId]} visual hints (never dumping raw PDF
     * bounding boxes or full media URLs into LLM context tokens).
     */
    public static String formatLlmSearchContext(RagResult result) {
        if (result == null) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        RagConfidenceStatus status = result.getConfidenceStatus();
        if (status == RagConfidenceStatus.LOW_CONFIDENCE) {
            out.append("[CONFIDENCE: LOW_CONFIDENCE]");
        } else if (status == RagConfidenceStatus.AMBIGUOUS_ENTITIES) {
            String candidates = joinNonBlank(result.getCandidateEntities());
            if (!candidates.isEmpty()) {
                out.append("[CONFIDENCE: AMBIGUOUS_ENTITIES | candidates: ").append(candidates).append(']');
            } else {
                out.append("[CONFIDENCE: AMBIGUOUS_ENTITIES]");
            }
        }

        String contextBody = result.getContext();
        if (isBlank(contextBody) && result.getCitations() != null && !result.getCitations().isEmpty()) {
            contextBody = synthesizeContextFromCitations(result.getCitations());
        }

        StringBuilder body = new StringBuilder();
        if (contextBody != null && !contextBody.isEmpty()) {
            body.append(contextBody);
        }

        appendMissingMediaHints(body, result);

        if (body.length() > 0) {
            if (out.length() > 0) {
                out.append('\n');
            }
            out.append(body);
        }
        return out.toString();
    }

    /**
     * Fetches candidate chunks for a document by page window, section title, or full document,
     * deduplicating overlapping page chunks while preserving order.
     */
    public static List<RagChunk> fetchDocumentChunks(DocumentChunkStore chunkStore,
                                                     String dataset,
                                                     String documentId,
                                                     Integer pageNumber,
                                                     Integer pageWindow,
                                                     String sectionTitle) throws Exception {
        if (chunkStore == null || isBlank(documentId)) {
            return Collections.emptyList();
        }
        if (pageNumber != null && pageNumber.intValue() > 0) {
            int window = pageWindow == null ? 0 : Math.max(0, Math.min(3, pageWindow.intValue()));
            int startPage = Math.max(1, pageNumber.intValue() - window);
            int endPage = pageNumber.intValue() + window;
            Map<String, RagChunk> dedup = new LinkedHashMap<String, RagChunk>();
            int anonCounter = 0;
            for (int p = startPage; p <= endPage; p++) {
                List<RagChunk> pageChunks = chunkStore.listByDocumentAndPage(dataset, documentId, p);
                if (pageChunks == null) {
                    continue;
                }
                for (RagChunk chunk : pageChunks) {
                    if (chunk == null) {
                        continue;
                    }
                    String key = isBlank(chunk.getChunkId()) ? ("anon-" + (anonCounter++)) : chunk.getChunkId().trim();
                    if (!dedup.containsKey(key)) {
                        dedup.put(key, chunk);
                    }
                }
            }
            return new ArrayList<RagChunk>(dedup.values());
        }
        if (!isBlank(sectionTitle)) {
            List<RagChunk> sectionChunks = chunkStore.listByDocumentAndSection(dataset, documentId, sectionTitle.trim());
            return sectionChunks == null ? Collections.<RagChunk>emptyList() : sectionChunks;
        }
        List<RagChunk> allChunks = chunkStore.listByDocument(dataset, documentId);
        return allChunks == null ? Collections.<RagChunk>emptyList() : allChunks;
    }

    /**
     * Renders authorized document chunks for {@code knowledge_read_more}, enforcing a maximum
     * character budget and appending deduplicated {@code [IMG:assetId]} visual hints.
     */
    public static String formatReadMoreChunks(String documentId, List<RagChunk> chunks, int maxChars) {
        if (chunks == null || chunks.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        Set<String> seenMedia = new LinkedHashSet<String>();
        boolean truncated = false;
        for (RagChunk chunk : chunks) {
            if (chunk == null) {
                continue;
            }
            String text = trimToNull(chunk.getDisplayContent());
            if (text == null) {
                text = trimToNull(chunk.getContent());
            }
            if (text == null) {
                continue;
            }
            StringBuilder segment = new StringBuilder();
            if (out.length() > 0) {
                segment.append("\n\n");
            }
            segment.append('[').append(documentId);
            if (chunk.getPageNumber() != null) {
                segment.append(" / p.").append(chunk.getPageNumber());
            }
            if (!isBlank(chunk.getSectionTitle())) {
                segment.append(" / ").append(chunk.getSectionTitle().trim());
            }
            segment.append("]\n").append(text);

            if (chunk.getMediaRefs() != null) {
                for (RagMediaRef ref : chunk.getMediaRefs()) {
                    if (ref == null || isBlank(ref.getAssetId())) {
                        continue;
                    }
                    String assetId = ref.getAssetId().trim();
                    if (seenMedia.add(assetId)) {
                        segment.append("\n[IMG:").append(assetId).append(']');
                        if (!isBlank(ref.getCaption())) {
                            segment.append(' ').append(ref.getCaption().trim());
                        }
                    }
                }
            }

            if (maxChars > 0 && out.length() + segment.length() > maxChars) {
                int remaining = maxChars - out.length();
                if (remaining > 0) {
                    out.append(segment.substring(0, remaining));
                }
                truncated = true;
                break;
            }
            out.append(segment);
        }
        if (truncated) {
            out.append("\n...[truncated]");
        }
        return out.toString();
    }

    /**
     * Resolves table column names from declared columns or inferred row keys.
     */
    public static List<String> resolveTabularColumns(List<String> declaredColumns,
                                                     List<Map<String, Object>> rows) {
        if (declaredColumns != null && !declaredColumns.isEmpty()) {
            return declaredColumns;
        }
        if (rows == null || rows.isEmpty()) {
            return Collections.emptyList();
        }
        Set<String> inferred = new LinkedHashSet<String>();
        for (Map<String, Object> row : rows) {
            if (row != null) {
                inferred.addAll(row.keySet());
            }
        }
        return new ArrayList<String>(inferred);
    }

    /**
     * Appends a Markdown pipe table (or {@code \n(0 rows)} when empty) onto {@code sb}.
     */
    public static void appendMarkdownTable(StringBuilder sb,
                                           List<String> columns,
                                           List<Map<String, Object>> rows) {
        if (columns == null || columns.isEmpty() || rows == null || rows.isEmpty()) {
            sb.append("\n(0 rows)");
            return;
        }
        sb.append("\n|");
        for (String col : columns) {
            sb.append(' ').append(escapeMarkdownCell(col == null ? "" : col)).append(" |");
        }
        sb.append("\n|");
        for (int i = 0; i < columns.size(); i++) {
            sb.append(" --- |");
        }
        for (Map<String, Object> row : rows) {
            sb.append("\n|");
            for (String col : columns) {
                Object value = row == null ? null : row.get(col);
                sb.append(' ').append(escapeMarkdownCell(value == null ? "" : String.valueOf(value))).append(" |");
            }
        }
    }

    /**
     * Formats tabular query results into a standard header + optional summary + Markdown table.
     */
    public static String formatTabularMarkdown(String tableName,
                                               List<String> columns,
                                               List<Map<String, Object>> rows,
                                               int totalRowCount,
                                               boolean truncated,
                                               String summary) {
        List<Map<String, Object>> safeRows = rows == null
                ? Collections.<Map<String, Object>>emptyList()
                : rows;
        List<String> resolvedColumns = resolveTabularColumns(columns, safeRows);
        StringBuilder sb = new StringBuilder();
        sb.append("Table: ").append(tableName)
                .append(" (returned=").append(safeRows.size())
                .append('/').append(totalRowCount);
        if (truncated) {
            sb.append(", truncated=true");
        }
        sb.append(')');
        if (!isBlank(summary)) {
            sb.append('\n').append(summary.trim());
        }
        appendMarkdownTable(sb, resolvedColumns, safeRows);
        return sb.toString();
    }

    public static String escapeMarkdownCell(String text) {
        if (text == null) {
            return "";
        }
        return text.replace("|", "\\|").replace("\r\n", " ").replace('\n', ' ').replace('\r', ' ');
    }

    public static void collectUniqueMediaRefs(List<RagMediaRef> source,
                                              List<RagMediaRef> target,
                                              Set<String> seenIds) {
        if (source == null || source.isEmpty() || target == null) {
            return;
        }
        for (RagMediaRef ref : source) {
            if (ref == null) {
                continue;
            }
            String key = trimToNull(ref.getAssetId());
            if (key == null) {
                target.add(ref);
            } else if (seenIds == null || seenIds.add(key)) {
                target.add(ref);
            }
        }
    }

    public static String extractChatCompletionText(ChatCompletionResponse response) {
        if (response == null || response.getChoices() == null || response.getChoices().isEmpty()) {
            return null;
        }
        Choice choice = response.getChoices().get(0);
        if (choice == null || choice.getMessage() == null || choice.getMessage().getContent() == null) {
            return null;
        }
        Content content = choice.getMessage().getContent();
        if (!isBlank(content.getText())) {
            return content.getText();
        }
        if (content.getMultiModals() != null) {
            StringBuilder sb = new StringBuilder();
            for (Content.MultiModal part : content.getMultiModals()) {
                if (part != null && !isBlank(part.getText())) {
                    if (sb.length() > 0) {
                        sb.append('\n');
                    }
                    sb.append(part.getText().trim());
                }
            }
            return sb.length() == 0 ? null : sb.toString();
        }
        return null;
    }

    private static String synthesizeContextFromCitations(List<RagCitation> citations) {
        StringBuilder sb = new StringBuilder();
        int idx = 1;
        for (RagCitation citation : citations) {
            if (citation == null) {
                continue;
            }
            String snippet = trimToNull(citation.getSnippet());
            if (snippet == null) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append("\n\n");
            }
            String cid = trimToNull(citation.getCitationId());
            sb.append('[').append(cid != null ? cid : ("S" + idx)).append("] ");
            String source = trimToNull(citation.getSourceName());
            if (source == null) {
                source = trimToNull(citation.getDocumentId());
            }
            sb.append(source != null ? source : "source");
            if (citation.getPageNumber() != null) {
                sb.append(" / p.").append(citation.getPageNumber());
            }
            String section = trimToNull(citation.getSectionTitle());
            if (section != null) {
                sb.append(" / ").append(section);
            }
            String entity = trimToNull(citation.getEntityLabel());
            if (entity != null) {
                sb.append(" / ").append(entity);
            }
            sb.append('\n').append(snippet);
            idx++;
        }
        return sb.toString();
    }

    private static void appendMissingMediaHints(StringBuilder body, RagResult result) {
        Set<String> seenAssetIds = new LinkedHashSet<String>();
        String existing = body.toString();
        collectMissingMediaHints(body, existing, result.getMediaRefs(), seenAssetIds);
        if (result.getCitations() != null) {
            for (RagCitation citation : result.getCitations()) {
                if (citation != null) {
                    collectMissingMediaHints(body, existing, citation.getMediaRefs(), seenAssetIds);
                }
            }
        }
    }

    private static void collectMissingMediaHints(StringBuilder body,
                                                 String existing,
                                                 List<RagMediaRef> refs,
                                                 Set<String> seenAssetIds) {
        if (refs == null || refs.isEmpty()) {
            return;
        }
        for (RagMediaRef ref : refs) {
            if (ref == null) {
                continue;
            }
            String assetId = trimToNull(ref.getAssetId());
            if (assetId == null || !seenAssetIds.add(assetId)) {
                continue;
            }
            String token = "[IMG:" + assetId + "]";
            if (existing.contains(token)) {
                continue;
            }
            if (body.length() > 0) {
                body.append('\n');
            }
            body.append(token);
            String caption = trimToNull(ref.getCaption());
            if (caption != null) {
                body.append(' ').append(caption);
            }
        }
    }

    private static String joinNonBlank(List<String> values) {
        if (values == null || values.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (String v : values) {
            String trimmed = trimToNull(v);
            if (trimmed == null) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(trimmed);
        }
        return sb.toString();
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}

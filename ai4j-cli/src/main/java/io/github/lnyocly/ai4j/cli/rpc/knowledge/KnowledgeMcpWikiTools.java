package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Read-only Knowledge Wiki MCP tool implementations ({@code kb_get_index} and
 * {@code kb_get_wiki_page}) shared by {@link KnowledgeMcpHandler} (external ACP / Claude Code /
 * Codex / Cursor) and {@link KnowledgeWikiSessionSupport} (native Java agent sessions).
 */
public final class KnowledgeMcpWikiTools {

    public static final String TOOL_GET_INDEX = "kb_get_index";
    public static final String TOOL_GET_WIKI_PAGE = "kb_get_wiki_page";

    private static final int DEFAULT_MAX_CHARS = 12000;
    private static final int MIN_MAX_CHARS = 200;
    private static final int MAX_MAX_CHARS = 100000;

    private KnowledgeMcpWikiTools() {
    }

    static List<Map<String, Object>> buildWikiToolSchemas() {
        List<Map<String, Object>> tools = new ArrayList<Map<String, Object>>(2);

        Map<String, Object> indexProps = new LinkedHashMap<String, Object>();
        indexProps.put("datasetId", prop("string",
                "Optional dataset ID. Defaults to the single mounted session dataset (or sole local dataset)."));
        indexProps.put("maxChars", prop("integer",
                "Maximum characters of INDEX.md / direct-context digest to return (default 12000, max 100000)."));
        tools.add(toolSchema(
                TOOL_GET_INDEX,
                "Read the compact Knowledge Wiki INDEX.md (and small-corpus DIRECT_CONTEXT digest when totalChars <= 30,000) without mutating System Prompt.",
                indexProps,
                Collections.<String>emptyList()));

        Map<String, Object> pageProps = new LinkedHashMap<String, Object>();
        pageProps.put("datasetId", prop("string",
                "Dataset ID containing the Wiki page (optional if only one dataset is mounted)."));
        pageProps.put("slug", prop("string",
                "Wiki page slug, title, or alias from INDEX.md or [[wikilinks]]."));
        pageProps.put("includeNeighbors", prop("boolean",
                "Whether to include 1-hop outbound links, backlinks, and neighbor page summaries (default true)."));
        pageProps.put("maxChars", prop("integer",
                "Maximum characters of page Markdown to return (default 12000, max 100000)."));
        tools.add(toolSchema(
                TOOL_GET_WIKI_PAGE,
                "Read a single Knowledge Wiki page with frontmatter, conflicts, Layer 1 [S1] citations, and 1-hop [[wikilink]] neighbors.",
                pageProps,
                Collections.singletonList("slug")));

        return tools;
    }

    static Map<String, Object> executeGetIndex(ObjectNode args,
                                               String sessionId,
                                               KnowledgeBaseService knowledgeService,
                                               KnowledgeSessionBinder sessionBinder) throws IOException {
        String datasetId = resolveTargetDatasetId(args, sessionId, knowledgeService, sessionBinder);
        if (isBlank(datasetId)) {
            throw new IllegalArgumentException(
                    "Invalid params: 'datasetId' is required when multiple datasets exist (call kb_list_datasets first)");
        }
        int maxChars = args != null && args.has("maxChars") && args.get("maxChars").isNumber()
                ? clamp(args.get("maxChars").asInt(DEFAULT_MAX_CHARS), MIN_MAX_CHARS, MAX_MAX_CHARS)
                : DEFAULT_MAX_CHARS;

        KnowledgeDatasetModels.DatasetRecord rec = knowledgeService.findDatasetRecord(datasetId);
        if (rec == null) {
            return KnowledgeMcpHandler.buildToolResult("Dataset not found: " + datasetId, null, true);
        }
        if (rec.scope == KnowledgeDatasetModels.DatasetScope.REMOTE) {
            return KnowledgeMcpHandler.buildToolResult(
                    "Knowledge Wiki index is unavailable for REMOTE dataset '" + rec.id + "'; use kb_search instead.",
                    null, true);
        }

        Map<String, Object> indexData = knowledgeService.getWikiService().getIndex(rec.id);
        String indexMd = indexData.get("indexMarkdown") == null ? "" : String.valueOf(indexData.get("indexMarkdown"));
        String directDigest = indexData.get("directContextDigest") == null
                ? null : String.valueOf(indexData.get("directContextDigest"));

        StringBuilder full = new StringBuilder();
        full.append("Knowledge Wiki Index for ").append(rec.name)
                .append(" (datasetId=").append(rec.id)
                .append(", wikiRevision=").append(indexData.get("wikiRevision"))
                .append(", strategy=").append(indexData.get("recommendedStrategy"))
                .append(", totalChars=").append(indexData.get("totalChars"))
                .append(", pages=").append(indexData.get("pageCount")).append(")\n\n");
        full.append(indexMd);
        if (!isBlank(directDigest)) {
            full.append("\n\n--- Direct Context Digest (<= 30,000 chars) ---\n\n").append(directDigest);
        }

        String text = full.toString();
        boolean truncated = text.length() > maxChars;
        if (truncated) {
            text = text.substring(0, maxChars) + "\n\n[Truncated at maxChars=" + maxChars + ".]";
        }

        Map<String, Object> structured = new LinkedHashMap<String, Object>(indexData);
        structured.put("truncated", Boolean.valueOf(truncated));
        if (indexMd.length() > maxChars) {
            structured.put("indexMarkdown", indexMd.substring(0, maxChars));
        }
        if (!isBlank(directDigest) && directDigest.length() > maxChars) {
            structured.put("directContextDigest", directDigest.substring(0, maxChars));
        }
        return KnowledgeMcpHandler.buildToolResult(text, structured, false);
    }

    static Map<String, Object> executeGetWikiPage(ObjectNode args,
                                                  String sessionId,
                                                  KnowledgeBaseService knowledgeService,
                                                  KnowledgeSessionBinder sessionBinder) throws IOException {
        String slug = args == null ? null : CliJson.getString(args, "slug");
        if (isBlank(slug)) {
            throw new IllegalArgumentException("Invalid params: 'slug' is required");
        }
        String datasetId = resolveTargetDatasetId(args, sessionId, knowledgeService, sessionBinder);
        if (isBlank(datasetId)) {
            throw new IllegalArgumentException(
                    "Invalid params: 'datasetId' is required when multiple datasets exist");
        }
        boolean includeNeighbors = args == null || !args.has("includeNeighbors") || args.get("includeNeighbors").asBoolean(true);
        int maxChars = args != null && args.has("maxChars") && args.get("maxChars").isNumber()
                ? clamp(args.get("maxChars").asInt(DEFAULT_MAX_CHARS), MIN_MAX_CHARS, MAX_MAX_CHARS)
                : DEFAULT_MAX_CHARS;

        KnowledgeDatasetModels.DatasetRecord rec = knowledgeService.findDatasetRecord(datasetId);
        if (rec == null) {
            return KnowledgeMcpHandler.buildToolResult("Dataset not found: " + datasetId, null, true);
        }
        if (rec.scope == KnowledgeDatasetModels.DatasetScope.REMOTE) {
            return KnowledgeMcpHandler.buildToolResult(
                    "Knowledge Wiki pages are unavailable for REMOTE dataset '" + rec.id + "'; use kb_search instead.",
                    null, true);
        }

        Map<String, Object> page = knowledgeService.getWikiService().getPage(rec.id, slug.trim(), includeNeighbors);
        if (page == null) {
            return KnowledgeMcpHandler.buildToolResult(
                    "Wiki page not found: '" + slug.trim() + "' in dataset " + rec.id, null, true);
        }

        String rendered = page.get("renderedMarkdown") == null ? "" : String.valueOf(page.get("renderedMarkdown"));
        boolean truncated = rendered.length() > maxChars;
        String slice = truncated ? rendered.substring(0, maxChars) : rendered;

        StringBuilder text = new StringBuilder();
        text.append("Wiki Page: ").append(page.get("title"))
                .append(" (datasetId=").append(rec.id)
                .append(", slug=").append(page.get("slug"))
                .append(", wikiRevision=").append(page.get("wikiRevision"))
                .append(", humanEdited=").append(page.get("humanEdited"))
                .append(")\n\n")
                .append(slice);
        if (truncated) {
            text.append("\n\n[Truncated at maxChars=").append(maxChars).append(".]");
        }
        if (includeNeighbors && page.get("neighbors") instanceof List) {
            List<?> neighbors = (List<?>) page.get("neighbors");
            if (!neighbors.isEmpty()) {
                text.append("\n\n--- 1-Hop Neighbors ---");
                for (Object item : neighbors) {
                    if (item instanceof Map) {
                        Map<?, ?> nm = (Map<?, ?>) item;
                        text.append("\n- [[").append(nm.get("slug")).append("]] (")
                                .append(nm.get("relation")).append("): ").append(nm.get("title"));
                    }
                }
            }
        }

        Map<String, Object> structured = new LinkedHashMap<String, Object>(page);
        structured.put("truncated", Boolean.valueOf(truncated));
        if (truncated) {
            structured.put("renderedMarkdown", slice);
        }
        return KnowledgeMcpHandler.buildToolResult(text.toString(), structured, false);
    }

    static String resolveTargetDatasetId(ObjectNode args,
                                         String sessionId,
                                         KnowledgeBaseService knowledgeService,
                                         KnowledgeSessionBinder sessionBinder) {
        String explicit = args == null ? null : CliJson.getString(args, "datasetId");
        if (!isBlank(explicit)) {
            return explicit.trim();
        }
        if (sessionBinder != null && !isBlank(sessionId)) {
            KnowledgeDatasetModels.SessionMountConfig mount = sessionBinder.getMount(sessionId);
            if (mount != null && mount.mountedDatasetIds != null && !mount.mountedDatasetIds.isEmpty()) {
                List<String> localMounted = new ArrayList<String>();
                for (String id : mount.mountedDatasetIds) {
                    KnowledgeDatasetModels.DatasetRecord rec = knowledgeService.findDatasetRecord(id);
                    if (rec != null && rec.scope != KnowledgeDatasetModels.DatasetScope.REMOTE) {
                        localMounted.add(rec.id);
                    }
                }
                if (localMounted.size() == 1) {
                    return localMounted.get(0);
                }
            }
        }
        List<KnowledgeDatasetModels.DatasetRecord> allLocal = new ArrayList<KnowledgeDatasetModels.DatasetRecord>();
        for (KnowledgeDatasetModels.DatasetRecord rec : knowledgeService.getRegistry().snapshotAll()) {
            if (rec != null && rec.scope != KnowledgeDatasetModels.DatasetScope.REMOTE) {
                allLocal.add(rec);
            }
        }
        if (allLocal.size() == 1) {
            return allLocal.get(0).id;
        }
        return null;
    }

    private static Map<String, Object> toolSchema(String name,
                                                  String description,
                                                  Map<String, Object> properties,
                                                  List<String> required) {
        Map<String, Object> inputSchema = new LinkedHashMap<String, Object>();
        inputSchema.put("type", "object");
        inputSchema.put("properties", properties);
        inputSchema.put("required", required);
        inputSchema.put("additionalProperties", Boolean.FALSE);

        Map<String, Object> annotations = new LinkedHashMap<String, Object>();
        annotations.put("readOnlyHint", Boolean.TRUE);
        annotations.put("destructiveHint", Boolean.FALSE);
        annotations.put("idempotentHint", Boolean.TRUE);
        annotations.put("openWorldHint", Boolean.FALSE);

        Map<String, Object> tool = new LinkedHashMap<String, Object>();
        tool.put("name", name);
        tool.put("description", description);
        tool.put("inputSchema", inputSchema);
        tool.put("annotations", annotations);
        return tool;
    }

    private static Map<String, Object> prop(String type, String description) {
        Map<String, Object> p = new LinkedHashMap<String, Object>();
        p.put("type", type);
        p.put("description", description);
        return p;
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static boolean isBlank(String v) {
        return v == null || v.trim().isEmpty();
    }
}

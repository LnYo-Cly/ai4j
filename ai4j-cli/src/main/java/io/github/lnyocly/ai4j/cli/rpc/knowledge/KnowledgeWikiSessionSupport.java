package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.agent.rag.VisionInspectTool;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.platform.openai.tool.Tool;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * V3 session support companion for {@link KnowledgeSessionBinder}:
 * <ul>
 *   <li>Exposes native read-only Wiki tools ({@code kb_get_index}, {@code kb_get_wiki_page})
 *       alongside {@code inspect_image} for parity with external ACP MCP.</li>
 *   <li>Resolves {@code autoMountWorkspace=true} default datasets for sessions without an explicit mount.</li>
 *   <li>Enforces the <strong>KV-Cache-Safe Append-Only Delta Protocol</strong>: tracks per-session
 *       {@code datasetId -> wikiRevision} observations and emits a 1-2 line turn-tail
 *       {@code <system-reminder>} ONLY when a mounted dataset's Wiki revision advances, never mutating
 *       System Prompt.</li>
 * </ul>
 */
public final class KnowledgeWikiSessionSupport {

    private final ConcurrentHashMap<String, ConcurrentHashMap<String, Integer>> lastObservedWikiRevisions =
            new ConcurrentHashMap<String, ConcurrentHashMap<String, Integer>>();

    public static boolean isWikiToolName(String toolName) {
        return KnowledgeMcpWikiTools.TOOL_GET_INDEX.equals(toolName)
                || KnowledgeMcpWikiTools.TOOL_GET_WIKI_PAGE.equals(toolName);
    }

    public static List<Object> buildNativeExtraTools() {
        List<Object> tools = new ArrayList<Object>(3);
        tools.add(buildInspectImageFallbackTool());
        tools.add(buildGetIndexTool());
        tools.add(buildGetWikiPageTool());
        return tools;
    }

    public String executeNativeWikiTool(AgentToolCall call,
                                        Supplier<String> sessionIdSupplier,
                                        KnowledgeBaseService knowledgeService,
                                        KnowledgeSessionBinder sessionBinder) throws Exception {
        String name = call == null ? null : call.getName();
        ObjectNode args = call == null || isBlank(call.getArguments())
                ? CliJson.newObject()
                : CliJson.parseObjectOrNull(call.getArguments());
        if (args == null) {
            args = CliJson.newObject();
        }
        String sid = sessionIdSupplier == null
                ? KnowledgeSessionBinder.DEFAULT_SESSION_KEY
                : sessionIdSupplier.get();
        Map<String, Object> mcpRes;
        if (KnowledgeMcpWikiTools.TOOL_GET_INDEX.equals(name)) {
            mcpRes = KnowledgeMcpWikiTools.executeGetIndex(args, sid, knowledgeService, sessionBinder);
        } else if (KnowledgeMcpWikiTools.TOOL_GET_WIKI_PAGE.equals(name)) {
            mcpRes = KnowledgeMcpWikiTools.executeGetWikiPage(args, sid, knowledgeService, sessionBinder);
        } else {
            return "TOOL_ERROR: Unknown wiki tool: " + name;
        }
        return extractMcpText(mcpRes);
    }

    /**
     * Resolves auto-mounted dataset IDs for a session with no explicit saved mount override:
     * <ol>
     *   <li>If any dataset has {@code autoMountWorkspace=true}, returns those dataset IDs.</li>
     *   <li>Otherwise, if {@code fallbackMountAllWhenGloballyEnabled} is true, returns all available
     *       dataset IDs (preserving V2 default-enable behavior).</li>
     *   <li>Otherwise returns empty list.</li>
     * </ol>
     */
    public List<String> resolveAutoMountedDatasetIds(KnowledgeBaseService knowledgeService,
                                                     boolean fallbackMountAllWhenGloballyEnabled) {
        if (knowledgeService == null) {
            return Collections.emptyList();
        }
        List<KnowledgeDatasetModels.DatasetRecord> all = knowledgeService.getRegistry().snapshotAll();
        List<String> autoMountExplicit = new ArrayList<String>();
        List<String> allIds = new ArrayList<String>();
        for (KnowledgeDatasetModels.DatasetRecord rec : all) {
            if (rec == null || isBlank(rec.id)) {
                continue;
            }
            allIds.add(rec.id);
            if (rec.autoMountWorkspace) {
                autoMountExplicit.add(rec.id);
            }
        }
        if (!autoMountExplicit.isEmpty()) {
            return autoMountExplicit;
        }
        return fallbackMountAllWhenGloballyEnabled ? allIds : Collections.<String>emptyList();
    }

    /**
     * Returns a 1-2 line Append-Only {@code <system-reminder>} Delta ONLY when one or more mounted
     * datasets have a Wiki revision higher than (or different from) this session's last observed
     * revision. Returns {@code null} when nothing changed so repeat turns incur zero extra tokens.
     */
    public String buildTurnTailWikiDelta(String sessionId,
                                         List<String> mountedDatasetIds,
                                         KnowledgeBaseService knowledgeService) {
        if (knowledgeService == null || mountedDatasetIds == null || mountedDatasetIds.isEmpty()) {
            return null;
        }
        String sid = isBlank(sessionId) ? KnowledgeSessionBinder.DEFAULT_SESSION_KEY : sessionId.trim();
        ConcurrentHashMap<String, Integer> seen = lastObservedWikiRevisions.get(sid);
        if (seen == null) {
            ConcurrentHashMap<String, Integer> created = new ConcurrentHashMap<String, Integer>();
            ConcurrentHashMap<String, Integer> prev = lastObservedWikiRevisions.putIfAbsent(sid, created);
            seen = prev != null ? prev : created;
        }

        List<String> updates = new ArrayList<String>();
        for (String dsId : mountedDatasetIds) {
            if (isBlank(dsId)) {
                continue;
            }
            String cleanId = dsId.trim();
            KnowledgeDatasetModels.DatasetRecord rec = knowledgeService.findDatasetRecord(cleanId);
            if (rec == null || rec.scope == KnowledgeDatasetModels.DatasetScope.REMOTE) {
                continue;
            }
            int currentRev = knowledgeService.getWikiService().getCurrentWikiRevision(cleanId);
            if (currentRev <= 0) {
                continue;
            }
            Integer prevRev = seen.get(cleanId);
            if (prevRev == null || prevRev.intValue() != currentRev) {
                seen.put(cleanId, Integer.valueOf(currentRev));
                String verb = prevRev == null ? "available" : "updated";
                updates.add(cleanId + " (" + verb + ", rev " + currentRev + ")");
            }
        }
        if (updates.isEmpty()) {
            return null;
        }
        StringBuilder joined = new StringBuilder();
        for (int i = 0; i < updates.size(); i++) {
            if (i > 0) {
                joined.append(", ");
            }
            joined.append(updates.get(i));
        }
        return "<system-reminder>Knowledge Wiki " + joined.toString()
                + "; call kb_get_index or kb_get_wiki_page if needed.</system-reminder>";
    }

    public void appendTurnTailWikiDelta(String sessionId,
                                        List<String> mountedDatasetIds,
                                        KnowledgeBaseService knowledgeService,
                                        StringBuilder promptBuilder) {
        if (promptBuilder == null) {
            return;
        }
        String delta = buildTurnTailWikiDelta(sessionId, mountedDatasetIds, knowledgeService);
        if (delta == null) {
            return;
        }
        if (promptBuilder.length() > 0 && promptBuilder.charAt(promptBuilder.length() - 1) != '\n') {
            promptBuilder.append("\n\n");
        }
        promptBuilder.append(delta).append("\n");
    }

    public String appendTurnTailWikiDelta(String sessionId,
                                          List<String> mountedDatasetIds,
                                          KnowledgeBaseService knowledgeService,
                                          String rawPrompt) {
        if (isBlank(rawPrompt)) {
            return rawPrompt;
        }
        String delta = buildTurnTailWikiDelta(sessionId, mountedDatasetIds, knowledgeService);
        if (delta == null) {
            return rawPrompt;
        }
        return rawPrompt + "\n\n" + delta;
    }

    public void resetSessionObservations(String sessionId) {
        if (!isBlank(sessionId)) {
            lastObservedWikiRevisions.remove(sessionId.trim());
        }
    }

    public void removeDatasetObservations(String datasetId) {
        if (isBlank(datasetId)) {
            return;
        }
        String clean = datasetId.trim();
        for (ConcurrentHashMap<String, Integer> seen : lastObservedWikiRevisions.values()) {
            if (seen != null) {
                seen.remove(clean);
            }
        }
    }

    private static String extractMcpText(Map<String, Object> mcpRes) {
        if (mcpRes == null) {
            return "";
        }
        Object contentObj = mcpRes.get("content");
        if (contentObj instanceof List) {
            List<?> items = (List<?>) contentObj;
            if (!items.isEmpty() && items.get(0) instanceof Map) {
                Object text = ((Map<?, ?>) items.get(0)).get("text");
                if (text != null) {
                    return String.valueOf(text);
                }
            }
        }
        return CliJson.toJson(mcpRes);
    }

    private static Tool buildInspectImageFallbackTool() {
        Tool.Function fn = new Tool.Function();
        fn.setName(VisionInspectTool.DEFAULT_TOOL_NAME);
        fn.setDescription(VisionInspectTool.DEFAULT_DESCRIPTION);
        Tool.Function.Parameter param = new Tool.Function.Parameter();
        param.setType("object");
        Map<String, Tool.Function.Property> props = new LinkedHashMap<String, Tool.Function.Property>();
        props.put("asset_id", prop("string", "The media asset ID from a [IMG:assetId] reference in retrieved context."));
        props.put("question", prop("string", "The specific question to answer by visually inspecting the image."));
        param.setProperties(props);
        param.setRequired(Arrays.asList("asset_id", "question"));
        fn.setParameters(param);
        return new Tool("function", fn);
    }

    private static Tool buildGetIndexTool() {
        Tool.Function fn = new Tool.Function();
        fn.setName(KnowledgeMcpWikiTools.TOOL_GET_INDEX);
        fn.setDescription("Read the compact Knowledge Wiki INDEX.md (and small-corpus DIRECT_CONTEXT digest when <= 30,000 chars).");
        Tool.Function.Parameter param = new Tool.Function.Parameter();
        param.setType("object");
        Map<String, Tool.Function.Property> props = new LinkedHashMap<String, Tool.Function.Property>();
        props.put("datasetId", prop("string", "Optional dataset ID (defaults to sole mounted/local dataset)."));
        props.put("maxChars", prop("integer", "Optional max characters to return (default 12000)."));
        param.setProperties(props);
        param.setRequired(Collections.<String>emptyList());
        fn.setParameters(param);
        return new Tool("function", fn);
    }

    private static Tool buildGetWikiPageTool() {
        Tool.Function fn = new Tool.Function();
        fn.setName(KnowledgeMcpWikiTools.TOOL_GET_WIKI_PAGE);
        fn.setDescription("Read a Knowledge Wiki page with frontmatter, conflicts, Layer 1 [S1] citations, and 1-hop [[wikilink]] neighbors.");
        Tool.Function.Parameter param = new Tool.Function.Parameter();
        param.setType("object");
        Map<String, Tool.Function.Property> props = new LinkedHashMap<String, Tool.Function.Property>();
        props.put("datasetId", prop("string", "Optional dataset ID (defaults to sole mounted/local dataset)."));
        props.put("slug", prop("string", "Wiki page slug, title, or alias from INDEX.md."));
        props.put("includeNeighbors", prop("boolean", "Include 1-hop outbound links, backlinks, and neighbors (default true)."));
        props.put("maxChars", prop("integer", "Optional max characters to return (default 12000)."));
        param.setProperties(props);
        param.setRequired(Collections.singletonList("slug"));
        fn.setParameters(param);
        return new Tool("function", fn);
    }

    private static Tool.Function.Property prop(String type, String description) {
        Tool.Function.Property p = new Tool.Function.Property();
        p.setType(type);
        p.setDescription(description);
        return p;
    }

    private static boolean isBlank(String v) {
        return v == null || v.trim().isEmpty();
    }
}

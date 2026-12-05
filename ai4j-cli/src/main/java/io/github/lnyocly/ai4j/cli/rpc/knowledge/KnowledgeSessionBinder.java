package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.agent.rag.InMemoryTabularDataSource;
import io.github.lnyocly.ai4j.agent.rag.KnowledgeGrepDataSource;
import io.github.lnyocly.ai4j.agent.rag.KnowledgeGrepTool;
import io.github.lnyocly.ai4j.agent.rag.RagTool;
import io.github.lnyocly.ai4j.agent.rag.RagToolset;
import io.github.lnyocly.ai4j.agent.rag.TabularDataSource;
import io.github.lnyocly.ai4j.agent.rag.TabularQueryTool;
import io.github.lnyocly.ai4j.agent.rag.VisionInspectTool;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.agent.tool.AgentToolRegistry;
import io.github.lnyocly.ai4j.agent.tool.StaticToolRegistry;
import io.github.lnyocly.ai4j.agent.tool.ToolExecutor;
import io.github.lnyocly.ai4j.agent.tool.TraceableToolExecutor;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.platform.openai.tool.Tool;
import io.github.lnyocly.ai4j.rag.DocumentChunkStore;
import io.github.lnyocly.ai4j.rag.RagChunk;
import io.github.lnyocly.ai4j.rag.RagConfidenceStatus;
import io.github.lnyocly.ai4j.rag.RagQuery;
import io.github.lnyocly.ai4j.rag.RagResult;
import io.github.lnyocly.ai4j.rag.RagService;
import io.github.lnyocly.ai4j.rag.RagTrace;
import io.github.lnyocly.ai4j.rag.ingestion.LocalFileDocumentChunkStore;
import io.github.lnyocly.ai4j.rag.ingestion.MediaAsset;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

/**
 * Dual-track session knowledge binder for {@code ai4j-cli}:
 * <ul>
 *   <li><strong>Native Java sessions</strong>: defaults to {@link RagToolset} ({@code knowledge_search},
 *       {@code knowledge_read_more}, {@code tabular_query}, {@code inspect_image}) in {@code TOOL_AUTO} mode,
 *       and switches seamlessly to pre-retrieval context injection in {@code PRE_RETRIEVE} mode.</li>
 *   <li><strong>External ACP sessions</strong> (Claude Code / Codex / etc.): automatically performs
 *       pre-retrieval context injection and emits structured {@code [S1]} citation metadata to stream events
 *       for GUI/TUI citation hover and RightDock source navigation.</li>
 * </ul>
 */
public final class KnowledgeSessionBinder {

    public static final String DEFAULT_SESSION_KEY = "_default";
    public static final String EVENT_KNOWLEDGE_CITATIONS = "knowledge.citations";

    public static final Set<String> KNOWLEDGE_TOOL_NAMES = Collections.unmodifiableSet(
            new HashSet<String>(Arrays.asList(
                    RagTool.DEFAULT_TOOL_NAME,
                    RagToolset.READ_MORE_TOOL_NAME,
                    KnowledgeGrepTool.DEFAULT_TOOL_NAME,
                    TabularQueryTool.DEFAULT_TOOL_NAME,
                    VisionInspectTool.DEFAULT_TOOL_NAME
            ))
    );

    private static final TypeReference<LinkedHashMap<String, KnowledgeDatasetModels.SessionMountConfig>> MOUNTS_TYPE =
            new TypeReference<LinkedHashMap<String, KnowledgeDatasetModels.SessionMountConfig>>() {
            };

    private final KnowledgeBaseService knowledgeService;
    private final Path mountsFile;
    private final Object lock = new Object();
    private final Map<String, KnowledgeDatasetModels.SessionMountConfig> mounts =
            new LinkedHashMap<String, KnowledgeDatasetModels.SessionMountConfig>();
    private volatile BiConsumer<String, Map<String, Object>> eventEmitter;
    private volatile Supplier<String> localDaemonUrlSupplier;
    private volatile String localDaemonAuthToken;
    private volatile Supplier<Boolean> defaultEnabledSupplier;
    private volatile Supplier<KnowledgeDatasetModels.SessionRetrievalMode> defaultRetrievalModeSupplier;

    public KnowledgeSessionBinder(KnowledgeBaseService knowledgeService) {
        if (knowledgeService == null) {
            throw new IllegalArgumentException("knowledgeService is required");
        }
        this.knowledgeService = knowledgeService;
        this.mountsFile = knowledgeService.getStorage().getSessionMountsFile();
        loadFromDisk();
    }

    public void setEventEmitter(BiConsumer<String, Map<String, Object>> eventEmitter) {
        this.eventEmitter = eventEmitter;
    }

    public void setDefaultKnowledgePolicySuppliers(
            Supplier<Boolean> enabledSupplier,
            Supplier<KnowledgeDatasetModels.SessionRetrievalMode> retrievalModeSupplier) {
        this.defaultEnabledSupplier = enabledSupplier;
        this.defaultRetrievalModeSupplier = retrievalModeSupplier;
    }

    private boolean isKnowledgeGloballyEnabled() {
        Supplier<Boolean> sup = this.defaultEnabledSupplier;
        if (sup == null) {
            return true;
        }
        Boolean val = sup.get();
        return val == null || val.booleanValue();
    }

    private KnowledgeDatasetModels.SessionRetrievalMode resolveDefaultRetrievalMode() {
        Supplier<KnowledgeDatasetModels.SessionRetrievalMode> sup = this.defaultRetrievalModeSupplier;
        KnowledgeDatasetModels.SessionRetrievalMode mode = sup == null ? null : sup.get();
        return mode == null ? KnowledgeDatasetModels.SessionRetrievalMode.TOOL_AUTO : mode;
    }

    public void bindLocalDaemonEndpoint(Supplier<String> daemonUrlSupplier, String daemonAuthToken) {
        this.localDaemonUrlSupplier = daemonUrlSupplier;
        this.localDaemonAuthToken = trimToNull(daemonAuthToken);
    }

    public String resolveLocalDaemonUrl() {
        Supplier<String> supplier = this.localDaemonUrlSupplier;
        if (supplier == null) {
            return null;
        }
        String raw = trimToNull(supplier.get());
        if (raw == null) {
            return null;
        }
        while (raw.endsWith("/")) {
            raw = raw.substring(0, raw.length() - 1);
        }
        return raw.isEmpty() ? null : raw;
    }

    public boolean isLocalDaemonAuthRequired() {
        return !isBlank(this.localDaemonAuthToken);
    }

    public String resolveWorkspacePath() {
        Path ws = knowledgeService.getStorage().getWorkspacePath();
        return ws == null ? null : ws.toString();
    }

    public void emitMcpSearchCitations(String sessionId,
                                       String query,
                                       KnowledgeDatasetModels.SearchResponse response) {
        BiConsumer<String, Map<String, Object>> emitter = this.eventEmitter;
        if (emitter == null || isBlank(sessionId) || response == null
                || response.hits == null || response.hits.isEmpty()) {
            return;
        }
        Map<String, Object> payload = buildCitationEventPayload(
                normalizeSessionKey(sessionId),
                query == null ? "" : query.trim(),
                true,
                response);
        payload.put("mode", "ACP_MCP");
        emitter.accept(EVENT_KNOWLEDGE_CITATIONS, payload);
    }

    public List<Map<String, Object>> buildExternalAcpMcpServers(String sessionId) {
        if (!isToolAutoActive(sessionId)) {
            return Collections.emptyList();
        }
        String daemonUrl = resolveLocalDaemonUrl();
        if (isBlank(daemonUrl)) {
            return Collections.emptyList();
        }
        String sid = normalizeSessionKey(sessionId);
        String workspacePath = resolveWorkspacePath();
        String encodedWorkspace = isBlank(workspacePath) ? null : KnowledgeMcpHandler.encodePercentUtf8(workspacePath);
        String endpointUrl = daemonUrl + "/api/knowledge/mcp?sessionId=" + KnowledgeMcpHandler.encodePercentUtf8(sid);
        if (!isBlank(encodedWorkspace)) {
            endpointUrl = endpointUrl + "&workspace=" + encodedWorkspace;
        }
        List<Map<String, Object>> headers = new ArrayList<Map<String, Object>>();
        Map<String, Object> sessionHeader = new LinkedHashMap<String, Object>();
        sessionHeader.put("name", "X-AI4J-Session-Id");
        sessionHeader.put("value", sid);
        headers.add(sessionHeader);
        if (!isBlank(encodedWorkspace)) {
            Map<String, Object> workspaceHeader = new LinkedHashMap<String, Object>();
            workspaceHeader.put("name", "X-AI4J-Workspace-Utf8");
            workspaceHeader.put("value", encodedWorkspace);
            headers.add(workspaceHeader);
        }
        String token = this.localDaemonAuthToken;
        if (!isBlank(token)) {
            Map<String, Object> tokenHeader = new LinkedHashMap<String, Object>();
            tokenHeader.put("name", "X-AI4J-Token");
            tokenHeader.put("value", token);
            headers.add(tokenHeader);
        }
        Map<String, Object> server = new LinkedHashMap<String, Object>();
        server.put("name", KnowledgeMcpHandler.SERVER_NAME);
        server.put("type", "http");
        server.put("url", endpointUrl);
        server.put("headers", headers);
        return Collections.singletonList(server);
    }

    public KnowledgeDatasetModels.SessionMountConfig getMount(String sessionId) {
        String key = normalizeSessionKey(sessionId);
        if (!isKnowledgeGloballyEnabled()) {
            KnowledgeDatasetModels.SessionMountConfig disabled = new KnowledgeDatasetModels.SessionMountConfig();
            disabled.sessionId = key;
            disabled.retrievalMode = resolveDefaultRetrievalMode();
            return disabled;
        }
        synchronized (lock) {
            KnowledgeDatasetModels.SessionMountConfig cfg = mounts.get(key);
            if (cfg == null && !DEFAULT_SESSION_KEY.equals(key)) {
                cfg = mounts.get(DEFAULT_SESSION_KEY);
            }
            if (cfg == null) {
                KnowledgeDatasetModels.SessionMountConfig auto = new KnowledgeDatasetModels.SessionMountConfig();
                auto.sessionId = key;
                auto.retrievalMode = resolveDefaultRetrievalMode();
                if (this.defaultEnabledSupplier != null) {
                    try {
                        for (KnowledgeDatasetModels.DatasetView ds : knowledgeService.listDatasets(null)) {
                            if (ds != null && !isBlank(ds.id)) {
                                auto.mountedDatasetIds.add(ds.id);
                            }
                        }
                    } catch (RuntimeException ignored) {
                    }
                }
                return auto;
            }
            KnowledgeDatasetModels.SessionMountConfig copy = cfg.copy();
            copy.sessionId = key;
            return copy;
        }
    }

    public KnowledgeDatasetModels.SessionMountConfig setMount(String sessionId,
                                                              List<String> mountedDatasetIds,
                                                              KnowledgeDatasetModels.SessionRetrievalMode retrievalMode) {
        String key = normalizeSessionKey(sessionId);
        List<String> cleanIds = KnowledgeDatasetModels.normalizeStringList(mountedDatasetIds);
        KnowledgeDatasetModels.SessionRetrievalMode mode = retrievalMode == null
                ? KnowledgeDatasetModels.SessionRetrievalMode.TOOL_AUTO
                : retrievalMode;
        synchronized (lock) {
            KnowledgeDatasetModels.SessionMountConfig cfg = new KnowledgeDatasetModels.SessionMountConfig();
            cfg.sessionId = key;
            cfg.mountedDatasetIds = new ArrayList<String>(cleanIds);
            cfg.retrievalMode = mode;
            cfg.updatedAt = System.currentTimeMillis();
            mounts.put(key, cfg);
            saveToDiskLocked();
            return cfg.copy();
        }
    }

    public boolean isToolAutoActive(String sessionId) {
        KnowledgeDatasetModels.SessionMountConfig mount = getMount(sessionId);
        return mount.mountedDatasetIds != null
                && !mount.mountedDatasetIds.isEmpty()
                && mount.retrievalMode == KnowledgeDatasetModels.SessionRetrievalMode.TOOL_AUTO;
    }

    public boolean isPreRetrieveActive(String sessionId, boolean isExternalAcp, List<String> adHocDatasetIds) {
        List<String> effectiveIds = resolveEffectiveDatasetIds(sessionId, adHocDatasetIds);
        if (effectiveIds.isEmpty()) {
            return false;
        }
        if (isExternalAcp) {
            return true;
        }
        if (adHocDatasetIds != null && !adHocDatasetIds.isEmpty()) {
            return true;
        }
        KnowledgeDatasetModels.SessionMountConfig mount = getMount(sessionId);
        return mount.retrievalMode == KnowledgeDatasetModels.SessionRetrievalMode.PRE_RETRIEVE;
    }

    public AgentToolRegistry createToolRegistry(final Supplier<String> sessionIdSupplier) {
        RagToolset toolset = buildRagToolset(sessionIdSupplier, null);
        List<Object> allTools = new ArrayList<Object>(toolset.tools());
        allTools.add(buildInspectImageFallbackTool());
        return new StaticToolRegistry(allTools);
    }

    public ToolExecutor createToolExecutor(final Supplier<String> sessionIdSupplier,
                                           final BiConsumer<String, Map<String, Object>> eventEmitter) {
        final RagToolset toolset = buildRagToolset(sessionIdSupplier, eventEmitter);
        final TraceableToolExecutor ragExecutor = toolset.executor();
        return new ToolExecutor() {
            @Override
            public String execute(AgentToolCall call) throws Exception {
                if (call == null || isBlank(call.getName())) {
                    return "TOOL_ERROR: tool name is required";
                }
                if (VisionInspectTool.DEFAULT_TOOL_NAME.equals(call.getName())) {
                    return executeInspectImageFallback(call, sessionIdSupplier);
                }
                return ragExecutor.execute(call);
            }
        };
    }

    public PreRetrievalResult preparePreRetrieval(String sessionId,
                                                  String userQuery,
                                                  boolean isExternalAcp,
                                                  List<String> adHocDatasetIds) {
        if (isBlank(userQuery)) {
            return PreRetrievalResult.empty();
        }
        List<String> effectiveIds = resolveEffectiveDatasetIds(sessionId, adHocDatasetIds);
        if (effectiveIds.isEmpty()) {
            return PreRetrievalResult.empty();
        }
        if (!isExternalAcp && (adHocDatasetIds == null || adHocDatasetIds.isEmpty())) {
            KnowledgeDatasetModels.SessionMountConfig mount = getMount(sessionId);
            if (mount.retrievalMode != KnowledgeDatasetModels.SessionRetrievalMode.PRE_RETRIEVE) {
                return PreRetrievalResult.empty();
            }
        }

        KnowledgeDatasetModels.SearchRequest req = new KnowledgeDatasetModels.SearchRequest();
        req.query = userQuery.trim();
        req.datasetIds = effectiveIds;
        req.topK = Integer.valueOf(6);
        req.includeTrace = Boolean.TRUE;

        KnowledgeDatasetModels.SearchResponse response = knowledgeService.search(req);
        if (response == null || response.hits == null || response.hits.isEmpty()) {
            return PreRetrievalResult.empty();
        }

        StringBuilder xml = new StringBuilder();
        xml.append("<knowledge_context mode=\"")
                .append(isExternalAcp ? "acp_pre_retrieve" : "pre_retrieve")
                .append("\" datasets=\"")
                .append(joinIds(effectiveIds))
                .append("\">\n");
        xml.append("Use the following retrieved knowledge snippets to ground your answer. ")
                .append("Cite supporting facts inline using [S1], [S2], etc.\n\n");
        for (KnowledgeDatasetModels.SearchHitView hit : response.hits) {
            xml.append('[').append(hit.citationId).append("] ")
                    .append(firstNonBlank(hit.sourceName, hit.documentId, hit.datasetName));
            if (hit.pageNumber != null) {
                xml.append(" (p.").append(hit.pageNumber).append(')');
            }
            if (!isBlank(hit.sectionTitle)) {
                xml.append(" — ").append(hit.sectionTitle);
            }
            xml.append('\n')
                    .append(isBlank(hit.displayContent) ? hit.content : hit.displayContent)
                    .append("\n\n");
        }
        xml.append("</knowledge_context>");

        Map<String, Object> eventPayload = buildCitationEventPayload(
                normalizeSessionKey(sessionId), userQuery.trim(), isExternalAcp, response);
        return new PreRetrievalResult(true, xml.toString(), response, eventPayload);
    }

    /**
     * Convenience hook for external ACP runtimes (Claude Code, Codex, etc.): performs automatic
     * pre-retrieval against mounted datasets, emits {@code knowledge.citations} metadata for GUI/TUI
     * citation rendering, and prepends the grounded {@code <knowledge_context>} block with {@code [S1]}
     * citations to the outgoing ACP prompt.
     */
    public void appendPreRetrievalContext(String sessionId,
                                          String userQuery,
                                          StringBuilder promptBuilder,
                                          BiConsumer<String, Map<String, Object>> eventEmitter) {
        PreRetrievalResult pre = preparePreRetrieval(sessionId, userQuery, false, null);
        if (pre.injected && !isBlank(pre.promptPrefix) && promptBuilder != null) {
            promptBuilder.append(pre.promptPrefix).append("\n\n");
            if (eventEmitter != null && pre.citationsEventPayload != null) {
                eventEmitter.accept(EVENT_KNOWLEDGE_CITATIONS, pre.citationsEventPayload);
            }
        }
    }

    public String enrichExternalAcpPrompt(String sessionId,
                                          String rawPrompt,
                                          BiConsumer<String, Map<String, Object>> eventEmitter) {
        if (isBlank(rawPrompt)) {
            return rawPrompt;
        }
        PreRetrievalResult pre = preparePreRetrieval(sessionId, rawPrompt, true, null);
        if (!pre.injected || isBlank(pre.promptPrefix)) {
            return rawPrompt;
        }
        if (eventEmitter != null && pre.citationsEventPayload != null) {
            eventEmitter.accept(EVENT_KNOWLEDGE_CITATIONS, pre.citationsEventPayload);
        }
        return pre.promptPrefix + "\n\n" + rawPrompt;
    }

    private RagToolset buildRagToolset(final Supplier<String> sessionIdSupplier,
                                       final BiConsumer<String, Map<String, Object>> eventEmitter) {
        RagService mountedRagService = new RagService() {
            @Override
            public RagResult search(RagQuery query) {
                String sid = sessionIdSupplier == null ? DEFAULT_SESSION_KEY : sessionIdSupplier.get();
                List<String> dsIds = resolveEffectiveDatasetIds(sid, null);
                if (dsIds.isEmpty()) {
                    return RagResult.builder()
                            .query(query == null ? "" : query.getQuery())
                            .context("No knowledge bases are mounted in this session.")
                            .confidenceStatus(RagConfidenceStatus.LOW_CONFIDENCE)
                            .build();
                }
                KnowledgeDatasetModels.SearchRequest req = new KnowledgeDatasetModels.SearchRequest();
                req.query = query == null ? "" : query.getQuery();
                req.datasetIds = dsIds;
                req.topK = query == null || query.getTopK() == null ? Integer.valueOf(6) : query.getTopK();
                req.confidenceThreshold = query == null ? null : query.getConfidenceThreshold();
                req.includeTrace = Boolean.TRUE;

                KnowledgeDatasetModels.SearchResponse res = knowledgeService.search(req);
                if (eventEmitter != null && res != null && res.hits != null && !res.hits.isEmpty()) {
                    eventEmitter.accept(EVENT_KNOWLEDGE_CITATIONS,
                            buildCitationEventPayload(normalizeSessionKey(sid), req.query, false, res));
                }
                return RagResult.builder()
                        .query(res.query)
                        .context(res.context)
                        .citations(res.citations)
                        .sources(res.citations)
                        .mediaRefs(res.mediaRefs)
                        .confidenceStatus(res.confidenceStatus == null ? RagConfidenceStatus.SUFFICIENT : res.confidenceStatus)
                        .candidateEntities(res.candidateEntities)
                        .trace(res.trace)
                        .build();
            }
        };

        DocumentChunkStore multiDatasetChunkStore = new MountedChunkStore(sessionIdSupplier);
        TabularDataSource multiDatasetTabularSource = new MountedTabularDataSource(sessionIdSupplier);
        KnowledgeGrepDataSource multiDatasetGrepSource = new MountedGrepDataSource(sessionIdSupplier);

        return RagToolset.builder(mountedRagService)
                .dataset("mounted")
                .embeddingModel("auto-bm25-or-hybrid")
                .topK(6)
                .documentChunkStore(multiDatasetChunkStore)
                .tabularDataSource(multiDatasetTabularSource)
                .knowledgeGrepDataSource(multiDatasetGrepSource)
                .build();
    }

    private String executeInspectImageFallback(AgentToolCall call, Supplier<String> sessionIdSupplier) throws Exception {
        ObjectNode args = call == null || isBlank(call.getArguments())
                ? null : CliJson.parseObjectOrNull(call.getArguments());
        String assetId = args == null ? null : trimToNull(CliJson.getString(args, "asset_id"));
        String question = args == null ? null : trimToNull(CliJson.getString(args, "question"));
        if (assetId == null) {
            return "TOOL_ERROR: asset_id is required";
        }
        String sid = sessionIdSupplier == null ? DEFAULT_SESSION_KEY : sessionIdSupplier.get();
        List<String> dsIds = resolveEffectiveDatasetIds(sid, null);
        for (String dsId : dsIds) {
            KnowledgeDatasetModels.DatasetRecord rec = knowledgeService.findDatasetRecord(dsId);
            if (rec == null) {
                continue;
            }
            if (rec.scope != KnowledgeDatasetModels.DatasetScope.REMOTE) {
                MediaAsset asset = knowledgeService.getStorage().storesFor(rec.scope).mediaStore.load(assetId);
                if (asset != null && (isBlank(asset.getDataset()) || dsId.equals(asset.getDataset()))) {
                    Map<String, Object> out = new LinkedHashMap<String, Object>();
                    out.put("datasetId", dsId);
                    out.put("assetId", asset.getAssetId());
                    out.put("documentId", asset.getDocumentId());
                    out.put("mimeType", asset.getMimeType());
                    out.put("caption", asset.getCaption());
                    out.put("visualDescription", asset.getVisualDescription());
                    out.put("pageNumber", asset.getPageNumber());
                    out.put("url", "/api/knowledge/assets/" + dsId + "/" + asset.getAssetId());
                    if (question != null) {
                        out.put("question", question);
                    }
                    return CliJson.toJson(out);
                }
            } else {
                RemoteRagConnector.RemoteAsset remoteAsset = knowledgeService.loadAsset(dsId, assetId);
                if (remoteAsset != null) {
                    Map<String, Object> out = new LinkedHashMap<String, Object>();
                    out.put("datasetId", dsId);
                    out.put("assetId", assetId);
                    out.put("mimeType", remoteAsset.contentType);
                    out.put("sizeBytes", Integer.valueOf(remoteAsset.bytes.length));
                    out.put("url", "/api/knowledge/assets/" + dsId + "/" + assetId);
                    return CliJson.toJson(out);
                }
            }
        }
        return "TOOL_ERROR: Media asset not found in mounted datasets: " + assetId;
    }

    private static Tool buildInspectImageFallbackTool() {
        Tool.Function fn = new Tool.Function();
        fn.setName(VisionInspectTool.DEFAULT_TOOL_NAME);
        fn.setDescription(VisionInspectTool.DEFAULT_DESCRIPTION);
        Tool.Function.Parameter param = new Tool.Function.Parameter();
        param.setType("object");
        Map<String, Tool.Function.Property> props = new LinkedHashMap<String, Tool.Function.Property>();
        Tool.Function.Property assetProp = new Tool.Function.Property();
        assetProp.setType("string");
        assetProp.setDescription("The media asset ID from a [IMG:assetId] reference in retrieved context.");
        props.put("asset_id", assetProp);
        Tool.Function.Property qProp = new Tool.Function.Property();
        qProp.setType("string");
        qProp.setDescription("The specific question to answer by visually inspecting the image.");
        props.put("question", qProp);
        param.setProperties(props);
        param.setRequired(Arrays.asList("asset_id", "question"));
        fn.setParameters(param);
        return new Tool("function", fn);
    }

    private List<String> resolveEffectiveDatasetIds(String sessionId, List<String> adHocDatasetIds) {
        List<String> out = new ArrayList<String>();
        KnowledgeDatasetModels.SessionMountConfig mount = getMount(sessionId);
        if (mount.mountedDatasetIds != null) {
            for (String id : mount.mountedDatasetIds) {
                if (!isBlank(id) && !out.contains(id.trim())) {
                    out.add(id.trim());
                }
            }
        }
        if (adHocDatasetIds != null) {
            for (String id : adHocDatasetIds) {
                if (!isBlank(id) && !out.contains(id.trim())) {
                    out.add(id.trim());
                }
            }
        }
        return out;
    }

    private static Map<String, Object> buildCitationEventPayload(String sessionId,
                                                                 String query,
                                                                 boolean externalAcp,
                                                                 KnowledgeDatasetModels.SearchResponse response) {
        List<Map<String, Object>> citationRows = new ArrayList<Map<String, Object>>();
        for (KnowledgeDatasetModels.SearchHitView hit : response.hits) {
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("citationId", hit.citationId);
            row.put("datasetId", hit.datasetId);
            row.put("datasetName", hit.datasetName);
            row.put("scope", hit.scope == null ? null : hit.scope.name());
            row.put("documentId", hit.documentId);
            row.put("chunkId", hit.chunkId);
            row.put("sourceName", hit.sourceName);
            row.put("sourcePath", hit.sourcePath);
            row.put("sectionTitle", hit.sectionTitle);
            row.put("pageNumber", hit.pageNumber);
            row.put("startOffset", hit.startOffset);
            row.put("endOffset", hit.endOffset);
            row.put("score", hit.score);
            String txt = isBlank(hit.displayContent) ? hit.content : hit.displayContent;
            row.put("snippet", txt == null ? "" : (txt.length() > 360 ? txt.substring(0, 360) + "..." : txt));
            if (hit.mediaRefs != null && !hit.mediaRefs.isEmpty()) {
                row.put("mediaRefs", hit.mediaRefs);
            }
            citationRows.add(row);
        }
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("sessionId", sessionId);
        payload.put("query", query);
        payload.put("externalAcp", Boolean.valueOf(externalAcp));
        payload.put("mode", externalAcp ? "ACP_PRE_RETRIEVE" : "KNOWLEDGE_RETRIEVAL");
        payload.put("confidenceStatus", response.confidenceStatus == null ? null : response.confidenceStatus.name());
        payload.put("degradedToLexical", Boolean.valueOf(response.degradedToLexical));
        payload.put("citations", citationRows);
        if (response.trace != null) {
            payload.put("trace", response.trace);
        }
        payload.put("timestamp", Long.valueOf(System.currentTimeMillis()));
        return payload;
    }

    private void loadFromDisk() {
        if (mountsFile == null || !Files.isRegularFile(mountsFile)) {
            return;
        }
        synchronized (lock) {
            try {
                String json = new String(Files.readAllBytes(mountsFile), StandardCharsets.UTF_8);
                if (json.trim().isEmpty()) {
                    return;
                }
                Map<String, KnowledgeDatasetModels.SessionMountConfig> loaded = JsonCodec.fromJson(json, MOUNTS_TYPE);
                if (loaded != null) {
                    mounts.clear();
                    mounts.putAll(loaded);
                }
            } catch (IOException | RuntimeException ignored) {
            }
        }
    }

    private void saveToDiskLocked() {
        if (mountsFile == null) {
            return;
        }
        try {
            Path parent = mountsFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.write(mountsFile, CliJson.toPrettyJsonBytes(mounts));
        } catch (IOException ignored) {
        }
    }

    private static String normalizeSessionKey(String sessionId) {
        return isBlank(sessionId) ? DEFAULT_SESSION_KEY : sessionId.trim();
    }

    private static String joinIds(List<String> ids) {
        StringBuilder sb = new StringBuilder();
        for (String id : ids) {
            if (sb.length() > 0) sb.append(',');
            sb.append(id);
        }
        return sb.toString();
    }

    private static String firstNonBlank(String... vals) {
        if (vals == null) return null;
        for (String v : vals) {
            if (!isBlank(v)) return v.trim();
        }
        return null;
    }

    private static String trimToNull(String v) {
        return isBlank(v) ? null : v.trim();
    }

    private static boolean isBlank(String v) {
        return v == null || v.trim().isEmpty();
    }

    public static final class PreRetrievalResult {
        public final boolean injected;
        public final String promptPrefix;
        public final KnowledgeDatasetModels.SearchResponse searchResponse;
        public final Map<String, Object> citationsEventPayload;

        public PreRetrievalResult(boolean injected,
                                  String promptPrefix,
                                  KnowledgeDatasetModels.SearchResponse searchResponse,
                                  Map<String, Object> citationsEventPayload) {
            this.injected = injected;
            this.promptPrefix = promptPrefix;
            this.searchResponse = searchResponse;
            this.citationsEventPayload = citationsEventPayload;
        }

        public static PreRetrievalResult empty() {
            return new PreRetrievalResult(false, null, null, null);
        }
    }

    private final class MountedChunkStore implements DocumentChunkStore {
        private final Supplier<String> sessionIdSupplier;

        MountedChunkStore(Supplier<String> sessionIdSupplier) {
            this.sessionIdSupplier = sessionIdSupplier;
        }

        @Override
        public void save(String dataset, List<RagChunk> chunks) {
            // Read-only facade for agent tools.
        }

        @Override
        public RagChunk getById(String dataset, String chunkId) throws IOException {
            for (KnowledgeDatasetModels.DatasetRecord rec : mountedLocalRecords()) {
                RagChunk found = knowledgeService.getStorage().storesFor(rec.scope).chunkStore.getById(rec.id, chunkId);
                if (found != null) return found;
            }
            return null;
        }

        @Override
        public List<RagChunk> getByIds(String dataset, List<String> chunkIds) throws IOException {
            List<RagChunk> out = new ArrayList<RagChunk>();
            for (KnowledgeDatasetModels.DatasetRecord rec : mountedLocalRecords()) {
                out.addAll(knowledgeService.getStorage().storesFor(rec.scope).chunkStore.getByIds(rec.id, chunkIds));
            }
            return out;
        }

        @Override
        public List<RagChunk> listByDocument(String dataset, String documentId) throws IOException {
            for (KnowledgeDatasetModels.DatasetRecord rec : mountedLocalRecords()) {
                List<RagChunk> list = knowledgeService.getStorage().storesFor(rec.scope).chunkStore.listByDocument(rec.id, documentId);
                if (list != null && !list.isEmpty()) return list;
            }
            return Collections.emptyList();
        }

        @Override
        public List<RagChunk> listByDocumentAndPage(String dataset, String documentId, int pageNumber) throws IOException {
            for (KnowledgeDatasetModels.DatasetRecord rec : mountedLocalRecords()) {
                List<RagChunk> list = knowledgeService.getStorage().storesFor(rec.scope)
                        .chunkStore.listByDocumentAndPage(rec.id, documentId, pageNumber);
                if (list != null && !list.isEmpty()) return list;
            }
            return Collections.emptyList();
        }

        @Override
        public List<RagChunk> listByDocumentAndSection(String dataset, String documentId, String sectionTitle) throws IOException {
            for (KnowledgeDatasetModels.DatasetRecord rec : mountedLocalRecords()) {
                List<RagChunk> list = knowledgeService.getStorage().storesFor(rec.scope)
                        .chunkStore.listByDocumentAndSection(rec.id, documentId, sectionTitle);
                if (list != null && !list.isEmpty()) return list;
            }
            return Collections.emptyList();
        }

        @Override
        public boolean deleteByDocument(String dataset, String documentId) {
            return false;
        }

        private List<KnowledgeDatasetModels.DatasetRecord> mountedLocalRecords() {
            String sid = sessionIdSupplier == null ? DEFAULT_SESSION_KEY : sessionIdSupplier.get();
            List<KnowledgeDatasetModels.DatasetRecord> out = new ArrayList<KnowledgeDatasetModels.DatasetRecord>();
            for (String id : resolveEffectiveDatasetIds(sid, null)) {
                KnowledgeDatasetModels.DatasetRecord rec = knowledgeService.findDatasetRecord(id);
                if (rec != null && rec.scope != KnowledgeDatasetModels.DatasetScope.REMOTE) {
                    out.add(rec);
                }
            }
            return out;
        }
    }

    private final class MountedTabularDataSource implements TabularDataSource {
        private final Supplier<String> sessionIdSupplier;

        MountedTabularDataSource(Supplier<String> sessionIdSupplier) {
            this.sessionIdSupplier = sessionIdSupplier;
        }

        private InMemoryTabularDataSource materialize() {
            InMemoryTabularDataSource ds = new InMemoryTabularDataSource();
            String sid = sessionIdSupplier == null ? DEFAULT_SESSION_KEY : sessionIdSupplier.get();
            List<String> ids = resolveEffectiveDatasetIds(sid, null);
            if (ids.isEmpty()) {
                return ds;
            }
            for (LocalFileDocumentChunkStore.StoredDocument doc : knowledgeService.loadAllStoredDocuments(ids)) {
                if (doc == null || isBlank(doc.getNormalizedContent())) {
                    continue;
                }
                String name = firstNonBlank(doc.getSourceName(), doc.getDocumentId());
                String ext = DocumentParserLoaderAdapter.extractExtension(name).toLowerCase(Locale.ROOT);
                String tableName = name.replaceAll("[^A-Za-z0-9._-]", "_");
                if ("csv".equals(ext)) {
                    ds.registerCsv(tableName, doc.getNormalizedContent(), doc.getTitle());
                } else if ("tsv".equals(ext)) {
                    ds.registerTsv(tableName, doc.getNormalizedContent(), doc.getTitle());
                } else if (doc.getNormalizedContent().contains("|") && doc.getNormalizedContent().contains("---")) {
                    ds.registerMarkdownTable(tableName, doc.getNormalizedContent(), doc.getTitle());
                }
            }
            return ds;
        }

        @Override
        public List<String> listTables() {
            return materialize().listTables();
        }

        @Override
        public TableSchema getSchema(String tableName) {
            return materialize().getSchema(tableName);
        }

        @Override
        public TabularQueryResult query(TabularQuery query) {
            return materialize().query(query);
        }
    }

    private final class MountedGrepDataSource implements KnowledgeGrepDataSource {
        private final Supplier<String> sessionIdSupplier;

        MountedGrepDataSource(Supplier<String> sessionIdSupplier) {
            this.sessionIdSupplier = sessionIdSupplier;
        }

        @Override
        public List<KnowledgeDocumentText> listDocuments() {
            String sid = sessionIdSupplier == null ? DEFAULT_SESSION_KEY : sessionIdSupplier.get();
            List<String> ids = resolveEffectiveDatasetIds(sid, null);
            if (ids.isEmpty()) {
                return Collections.emptyList();
            }
            List<LocalFileDocumentChunkStore.StoredDocument> stored = knowledgeService.loadAllStoredDocuments(ids);
            if (stored == null || stored.isEmpty()) {
                return Collections.emptyList();
            }
            List<KnowledgeDocumentText> out = new ArrayList<KnowledgeDocumentText>(stored.size());
            for (LocalFileDocumentChunkStore.StoredDocument doc : stored) {
                if (doc == null || isBlank(doc.getNormalizedContent())) {
                    continue;
                }
                out.add(KnowledgeDocumentText.builder()
                        .datasetId(doc.getDataset())
                        .documentId(doc.getDocumentId())
                        .sourceName(firstNonBlank(doc.getSourceName(), doc.getTitle(), doc.getDocumentId()))
                        .title(doc.getTitle())
                        .content(doc.getNormalizedContent())
                        .metadata(doc.getMetadata())
                        .build());
            }
            return out;
        }
    }
}

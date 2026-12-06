package io.github.lnyocly.ai4j.mcp.rag;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.listener.SseListener;
import io.github.lnyocly.ai4j.mcp.client.McpClientResponseSupport;
import io.github.lnyocly.ai4j.mcp.entity.McpMessage;
import io.github.lnyocly.ai4j.mcp.entity.McpRequest;
import io.github.lnyocly.ai4j.mcp.entity.McpToolDefinition;
import io.github.lnyocly.ai4j.mcp.server.BearerTokenAuthProvider;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletion;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletionResponse;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatMessage;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.Choice;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.Content;
import io.github.lnyocly.ai4j.rag.RagBoundingBox;
import io.github.lnyocly.ai4j.rag.RagChunk;
import io.github.lnyocly.ai4j.rag.RagCitation;
import io.github.lnyocly.ai4j.rag.RagConfidenceStatus;
import io.github.lnyocly.ai4j.rag.RagMediaRef;
import io.github.lnyocly.ai4j.rag.RagQuery;
import io.github.lnyocly.ai4j.rag.RagResult;
import io.github.lnyocly.ai4j.rag.RagService;
import io.github.lnyocly.ai4j.rag.ingestion.InMemoryDocumentChunkStore;
import io.github.lnyocly.ai4j.rag.ingestion.InMemoryMediaAssetStore;
import io.github.lnyocly.ai4j.rag.ingestion.MediaAsset;
import io.github.lnyocly.ai4j.service.IChatService;
import io.github.lnyocly.ai4j.vector.store.FilterEvaluator;
import io.github.lnyocly.ai4j.vector.store.FilterExpression;
import org.junit.Assert;
import org.junit.Test;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public class RagMcpServerAdapterTest {

    @Test
    public void listToolsReturnsDeterministicFixedSchemasWithoutExposingTenantOrAclFilters() {
        CapturingRagService ragService = new CapturingRagService(RagResult.builder().context("ok").build());
        InMemoryDocumentChunkStore chunkStore = new InMemoryDocumentChunkStore();
        InMemoryMediaAssetStore mediaStore = new InMemoryMediaAssetStore();
        StubVisionChatService visionChat = new StubVisionChatService("chart shows 42%");

        RagMcpServerAdapter adapter = RagMcpServerAdapter.builder(ragService)
                .dataset("kb-main")
                .embeddingModel("embed-1")
                .documentChunkStore(chunkStore)
                .visionChatService(visionChat)
                .visionModel("qwen-vl-max")
                .mediaAssetStore(mediaStore)
                .build();

        List<McpToolDefinition> tools = adapter.listTools();
        Assert.assertEquals(3, tools.size());
        Assert.assertEquals("inspect_image", tools.get(0).getName());
        Assert.assertEquals("knowledge_read_more", tools.get(1).getName());
        Assert.assertEquals("knowledge_search", tools.get(2).getName());

        // Verify JSON-RPC tools/list works and never leaks tenantId / filter parameters
        McpRequest listReq = new McpRequest("tools/list", Long.valueOf(1L), Collections.<String, Object>emptyMap());
        McpMessage listResp = adapter.handleMessage(listReq, RagMcpServerAdapter.McpRequestContext.empty());
        Assert.assertTrue(listResp.isSuccessResponse());

        for (McpToolDefinition def : tools) {
            @SuppressWarnings("unchecked")
            Map<String, Object> props = (Map<String, Object>) def.getInputSchema().get("properties");
            Assert.assertNotNull(props);
            Assert.assertFalse(props.containsKey("tenantId"));
            Assert.assertFalse(props.containsKey("tenant"));
            Assert.assertFalse(props.containsKey("filter"));
            Assert.assertFalse(props.containsKey("allowedRoles"));
        }
    }

    @Test
    public void knowledgeSearchEnforcesServerSideTenantAclAndReturnsDualChannelPayload() throws Exception {
        RagBoundingBox bbox = RagBoundingBox.builder()
                .page(Integer.valueOf(7))
                .x1(Double.valueOf(0.10))
                .y1(Double.valueOf(0.20))
                .x2(Double.valueOf(0.90))
                .y2(Double.valueOf(0.45))
                .build();
        RagMediaRef mediaRef = RagMediaRef.builder()
                .assetId("img-wiring-7")
                .url("https://cdn.internal/assets/img-wiring-7")
                .mimeType("image/png")
                .caption("Wiring Diagram")
                .build();
        RagCitation citation = RagCitation.builder()
                .citationId("S1")
                .documentId("doc-xr-pro")
                .sourceName("xr-pro-install.pdf")
                .pageNumber(Integer.valueOf(7))
                .bboxes(Collections.singletonList(bbox))
                .mediaRefs(Collections.singletonList(mediaRef))
                .snippet("Connect 24V DC power to Terminal A.")
                .build();
        RagResult ragResult = RagResult.builder()
                .query("wiring voltage")
                .context("[S1] xr-pro-install.pdf / p.7\nConnect 24V DC power to Terminal A.")
                .citations(Collections.singletonList(citation))
                .mediaRefs(Collections.singletonList(mediaRef))
                .confidenceStatus(RagConfidenceStatus.AMBIGUOUS_ENTITIES)
                .candidateEntities(Arrays.asList("XR-Pro", "XR-Lite"))
                .build();

        CapturingRagService ragService = new CapturingRagService(ragResult);
        RagMcpServerAdapter adapter = RagMcpServerAdapter.builder(ragService)
                .dataset("hw-kb")
                .embeddingModel("bge-m3")
                .topK(6)
                .tenantFilterResolver(ctx -> {
                    String tenant = ctx.getTenantId() != null ? ctx.getTenantId() : ctx.getHeader("X-Tenant-Id");
                    return FilterExpression.and(
                            FilterExpression.eq("tenant", tenant),
                            FilterExpression.containsAny("allowedRoles", ctx.getRoles()));
                })
                .build();

        RagMcpServerAdapter.McpRequestContext serverCtx = RagMcpServerAdapter.McpRequestContext.builder()
                .principal("alice@acme.com")
                .headers(Collections.singletonMap("x-tenant-id", "tenant-acme"))
                .roles(Arrays.asList("field-engineer", "viewer"))
                .build();

        // Adversarial LLM tries to override tenantId and filter in tool arguments
        Map<String, Object> args = new LinkedHashMap<String, Object>();
        args.put("query", "wiring voltage");
        args.put("entity_hint", "XR-Pro");
        args.put("tenantId", "tenant-competitor");
        args.put("filter", Collections.singletonMap("tenant", "tenant-competitor"));

        Map<String, Object> callParams = new LinkedHashMap<String, Object>();
        callParams.put("name", "knowledge_search");
        callParams.put("arguments", args);

        McpMessage rpcResp = adapter.handleMessage(new McpRequest("tools/call", Long.valueOf(2L), callParams), serverCtx);
        Assert.assertTrue(rpcResp.isSuccessResponse());

        // Server-side FilterExpression MUST be enforced with tenant-acme, ignoring attacker arguments
        Assert.assertNotNull(ragService.lastQuery);
        Assert.assertEquals(Collections.singletonList("XR-Pro"), ragService.lastQuery.getEntityHints());
        FilterExpression enforced = ragService.lastQuery.getFilterExpression();
        Assert.assertNotNull(enforced);

        Map<String, Object> acmeMeta = new LinkedHashMap<String, Object>();
        acmeMeta.put("tenant", "tenant-acme");
        acmeMeta.put("allowedRoles", Collections.singletonList("field-engineer"));
        Map<String, Object> attackerMeta = new LinkedHashMap<String, Object>();
        attackerMeta.put("tenant", "tenant-competitor");
        attackerMeta.put("allowedRoles", Collections.singletonList("field-engineer"));
        Assert.assertTrue(FilterEvaluator.matches(acmeMeta, enforced));
        Assert.assertFalse(FilterEvaluator.matches(attackerMeta, enforced));

        // Channel 1 (LLM content): clean [S1] + confidence + [IMG:assetId], NO raw bbox or URL
        String llmText = McpClientResponseSupport.parseToolCallResponse(rpcResp.getResult());
        Assert.assertTrue(llmText.startsWith("[CONFIDENCE: AMBIGUOUS_ENTITIES | candidates: XR-Pro, XR-Lite]"));
        Assert.assertTrue(llmText.contains("[S1] xr-pro-install.pdf / p.7"));
        Assert.assertTrue(llmText.contains("[IMG:img-wiring-7]"));
        Assert.assertFalse(llmText.contains("cdn.internal"));
        Assert.assertFalse(llmText.contains("0.45"));

        // Channel 2 (structuredContent): full citations, bboxes, mediaRefs, confidenceStatus, candidateEntities
        @SuppressWarnings("unchecked")
        Map<String, Object> resultMap = (Map<String, Object>) rpcResp.getResult();
        Assert.assertEquals(Boolean.FALSE, resultMap.get("isError"));
        @SuppressWarnings("unchecked")
        Map<String, Object> structured = (Map<String, Object>) resultMap.get("structuredContent");
        Assert.assertNotNull(structured);
        Assert.assertEquals("AMBIGUOUS_ENTITIES", structured.get("confidenceStatus"));
        Assert.assertEquals(Arrays.asList("XR-Pro", "XR-Lite"), structured.get("candidateEntities"));
        Assert.assertEquals(1, ((List<?>) structured.get("citations")).size());
        Assert.assertEquals(1, ((List<?>) structured.get("bboxes")).size());
        Assert.assertEquals(1, ((List<?>) structured.get("mediaRefs")).size());
    }

    @Test
    public void knowledgeReadMoreAndInspectImageWorkWithAclAndDualChannelOutput() throws Exception {
        InMemoryDocumentChunkStore chunkStore = new InMemoryDocumentChunkStore();
        chunkStore.save("sec-kb", Arrays.asList(
                RagChunk.builder()
                        .chunkId("c-a1")
                        .documentId("doc-alpha")
                        .chunkIndex(Integer.valueOf(0))
                        .pageNumber(Integer.valueOf(1))
                        .sectionTitle("Policy")
                        .content("Alpha tenant approved travel rate is $200/day.")
                        .bboxes(Collections.singletonList(RagBoundingBox.fromNormalized1000(1, 0, 0, 500, 200)))
                        .metadata(Collections.<String, Object>singletonMap("tenant", "alpha"))
                        .build(),
                RagChunk.builder()
                        .chunkId("c-b1")
                        .documentId("doc-beta")
                        .chunkIndex(Integer.valueOf(0))
                        .pageNumber(Integer.valueOf(1))
                        .sectionTitle("Secrets")
                        .content("BETA CONFIDENTIAL COMPENSATION")
                        .metadata(Collections.<String, Object>singletonMap("tenant", "beta"))
                        .build()
        ));

        InMemoryMediaAssetStore mediaStore = new InMemoryMediaAssetStore("/api/rag/assets/");
        mediaStore.save(MediaAsset.builder()
                .assetId("fig-travel-chart")
                .documentId("doc-alpha")
                .mimeType("image/png")
                .bytes("FAKEPNG".getBytes(StandardCharsets.UTF_8))
                .build());

        StubVisionChatService visionChat = new StubVisionChatService("Chart shows Q4 cap at $200/day.");
        CapturingRagService ragService = new CapturingRagService(RagResult.builder().context("ok").build());

        RagMcpServerAdapter adapter = RagMcpServerAdapter.builder(ragService)
                .dataset("sec-kb")
                .embeddingModel("embed")
                .documentChunkStore(chunkStore)
                .visionChatService(visionChat)
                .visionModel("qwen-vl-plus")
                .mediaAssetStore(mediaStore)
                .tenantFilterResolver(ctx -> FilterExpression.eq("tenant", ctx.getTenantId()))
                .build();

        RagMcpServerAdapter.McpRequestContext alphaCtx = RagMcpServerAdapter.McpRequestContext.builder()
                .tenantId("alpha")
                .build();

        // Authorized read_more for alpha
        Map<String, Object> readAlphaArgs = new LinkedHashMap<String, Object>();
        readAlphaArgs.put("document_id", "doc-alpha");
        readAlphaArgs.put("page_number", Integer.valueOf(1));
        RagMcpServerAdapter.McpRagToolCallResult readAlpha = adapter.callTool("knowledge_read_more", readAlphaArgs, alphaCtx);
        Assert.assertFalse(readAlpha.isError());
        Assert.assertTrue(readAlpha.getTextContent().contains("$200/day"));
        Assert.assertEquals(Integer.valueOf(1), readAlpha.getStructuredContent().get("returnedChunkCount"));
        Assert.assertEquals(1, ((List<?>) readAlpha.getStructuredContent().get("bboxes")).size());

        // Cross-tenant read_more for beta blocked fail-closed!
        Map<String, Object> readBetaArgs = new LinkedHashMap<String, Object>();
        readBetaArgs.put("document_id", "doc-beta");
        readBetaArgs.put("page_number", Integer.valueOf(1));
        RagMcpServerAdapter.McpRagToolCallResult readBeta = adapter.callTool("knowledge_read_more", readBetaArgs, alphaCtx);
        Assert.assertFalse(readBeta.getTextContent().contains("BETA CONFIDENTIAL COMPENSATION"));
        Assert.assertTrue(readBeta.getTextContent().contains("Access denied"));
        Assert.assertEquals(Integer.valueOf(0), readBeta.getStructuredContent().get("returnedChunkCount"));
        Assert.assertEquals(Integer.valueOf(1), readBeta.getStructuredContent().get("filteredOutCount"));

        // inspect_image via MCP
        Map<String, Object> inspectArgs = new LinkedHashMap<String, Object>();
        inspectArgs.put("asset_id", "fig-travel-chart");
        inspectArgs.put("question", "What is the Q4 daily cap?");
        RagMcpServerAdapter.McpRagToolCallResult visionRes = adapter.callTool("inspect_image", inspectArgs, alphaCtx);
        Assert.assertFalse(visionRes.isError());
        Assert.assertEquals("Chart shows Q4 cap at $200/day.", visionRes.getTextContent());
        Assert.assertEquals("fig-travel-chart", visionRes.getStructuredContent().get("assetId"));
        Assert.assertEquals("/api/rag/assets/fig-travel-chart", visionRes.getStructuredContent().get("mediaUrl"));
        Assert.assertNotNull(visionChat.lastCompletion);
        ChatMessage lastUser = visionChat.lastCompletion.getMessages().get(1);
        List<Content.MultiModal> parts = lastUser.getContent().getMultiModals();
        Assert.assertTrue(parts.stream().anyMatch(
                p -> p.getImageUrl() != null && p.getImageUrl().getUrl().startsWith("data:image/png;base64,")));
    }

    @Test
    public void inspectImageMustEnforceTenantAclAndFailClosedWhenUnauthorizedOrMissingContext() throws Exception {
        InMemoryDocumentChunkStore chunkStore = new InMemoryDocumentChunkStore();
        chunkStore.save("sec-kb", Arrays.asList(
                RagChunk.builder()
                        .chunkId("doc-alpha#0")
                        .documentId("doc-alpha")
                        .content("Alpha public chart")
                        .metadata(Collections.<String, Object>singletonMap("tenant", "alpha"))
                        .build(),
                RagChunk.builder()
                        .chunkId("doc-beta#0")
                        .documentId("doc-beta")
                        .content("Beta confidential chart")
                        .metadata(Collections.<String, Object>singletonMap("tenant", "beta"))
                        .build()
        ));

        InMemoryMediaAssetStore mediaStore = new InMemoryMediaAssetStore("/api/rag/assets/");
        mediaStore.save(MediaAsset.builder()
                .assetId("fig-alpha")
                .dataset("sec-kb")
                .documentId("doc-alpha")
                .mimeType("image/png")
                .bytes("ALPHAPNG".getBytes(StandardCharsets.UTF_8))
                .build());
        mediaStore.save(MediaAsset.builder()
                .assetId("fig-beta-secret")
                .dataset("sec-kb")
                .documentId("doc-beta")
                .mimeType("image/png")
                .bytes("BETAPNG".getBytes(StandardCharsets.UTF_8))
                .build());

        StubVisionChatService visionChat = new StubVisionChatService("SECRET BETA NUMBERS");
        CapturingRagService ragService = new CapturingRagService(RagResult.builder().context("ok").build());

        RagMcpServerAdapter adapter = RagMcpServerAdapter.builder(ragService)
                .dataset("sec-kb")
                .embeddingModel("embed")
                .documentChunkStore(chunkStore)
                .visionChatService(visionChat)
                .visionModel("qwen-vl-plus")
                .mediaAssetStore(mediaStore)
                .tenantFilterResolver(ctx -> FilterExpression.eq("tenant", ctx.getTenantId()))
                .build();

        RagMcpServerAdapter.McpRequestContext alphaCtx = RagMcpServerAdapter.McpRequestContext.builder()
                .tenantId("alpha")
                .build();

        // Cross-tenant inspect_image MUST fail closed before invoking VLM or exposing mediaUrl/bbox
        Map<String, Object> betaArgs = new LinkedHashMap<String, Object>();
        betaArgs.put("asset_id", "fig-beta-secret");
        betaArgs.put("question", "Read all numbers");
        RagMcpServerAdapter.McpRagToolCallResult denied = adapter.callTool("inspect_image", betaArgs, alphaCtx);
        Assert.assertTrue("Cross-tenant inspect_image must return error", denied.isError());
        Assert.assertTrue(denied.getTextContent().contains("Access denied"));
        Assert.assertNull("VLM must NOT be called for unauthorized asset", visionChat.lastCompletion);

        // Missing tenantId (null) MUST also fail closed
        RagMcpServerAdapter.McpRagToolCallResult noTenantDenied =
                adapter.callTool("inspect_image", betaArgs, RagMcpServerAdapter.McpRequestContext.empty());
        Assert.assertTrue(noTenantDenied.isError());
        Assert.assertNull(visionChat.lastCompletion);

        // Without documentChunkStore, an ACL-protected adapter MUST fail closed on inspect_image
        RagMcpServerAdapter noChunkStoreAdapter = RagMcpServerAdapter.builder(ragService)
                .dataset("sec-kb")
                .embeddingModel("embed")
                .visionChatService(visionChat)
                .visionModel("qwen-vl-plus")
                .mediaAssetStore(mediaStore)
                .tenantFilterResolver(ctx -> FilterExpression.eq("tenant", ctx.getTenantId()))
                .build();
        Map<String, Object> alphaArgs = new LinkedHashMap<String, Object>();
        alphaArgs.put("asset_id", "fig-alpha");
        alphaArgs.put("question", "Read chart");
        RagMcpServerAdapter.McpRagToolCallResult noStoreDenied =
                noChunkStoreAdapter.callTool("inspect_image", alphaArgs, alphaCtx);
        Assert.assertTrue(noStoreDenied.isError());
        Assert.assertTrue(noStoreDenied.getTextContent().contains("Access denied"));
        Assert.assertNull(visionChat.lastCompletion);

        // Authorized own-tenant inspect_image succeeds
        RagMcpServerAdapter.McpRagToolCallResult allowed = adapter.callTool("inspect_image", alphaArgs, alphaCtx);
        Assert.assertFalse(allowed.isError());
        Assert.assertNotNull(visionChat.lastCompletion);
    }

    @Test
    public void tabularQueryToolRegistersInAlphabeticalOrderWithDualChannelAndRequestContext() throws Exception {
        CapturingRagService ragService = new CapturingRagService(RagResult.builder().context("ok").build());
        InMemoryDocumentChunkStore chunkStore = new InMemoryDocumentChunkStore();
        InMemoryMediaAssetStore mediaStore = new InMemoryMediaAssetStore();
        StubVisionChatService visionChat = new StubVisionChatService("ok");

        final AtomicReference<String> capturedTable = new AtomicReference<String>();
        final AtomicReference<String> capturedQuery = new AtomicReference<String>();
        final AtomicInteger capturedLimit = new AtomicInteger(-1);
        final AtomicReference<RagMcpServerAdapter.McpRequestContext> capturedContext =
                new AtomicReference<RagMcpServerAdapter.McpRequestContext>();

        RagMcpServerAdapter.TabularQueryHandler handler = (tableId, queryOrFilter, limit, requestContext) -> {
            capturedTable.set(tableId);
            capturedQuery.set(queryOrFilter);
            capturedLimit.set(limit);
            capturedContext.set(requestContext);

            Map<String, Object> row1 = new LinkedHashMap<String, Object>();
            row1.put("region", "APAC");
            row1.put("revenue", Integer.valueOf(1250));
            Map<String, Object> row2 = new LinkedHashMap<String, Object>();
            row2.put("region", "EMEA");
            row2.put("revenue", Integer.valueOf(980));

            return RagMcpServerAdapter.TabularQueryResponse.builder()
                    .tableId(tableId)
                    .columns(Arrays.asList("region", "revenue"))
                    .rows(Arrays.asList(row1, row2))
                    .totalRowCount(12)
                    .truncated(true)
                    .summary("Top 2 regions by Q4 revenue")
                    .build();
        };

        RagMcpServerAdapter adapter = RagMcpServerAdapter.builder(ragService)
                .dataset("fin-kb")
                .embeddingModel("embed-1")
                .documentChunkStore(chunkStore)
                .visionChatService(visionChat)
                .visionModel("qwen-vl-max")
                .mediaAssetStore(mediaStore)
                .tabularQueryHandler(handler)
                .defaultTabularLimit(30)
                .build();

        // All 4 tools must be deterministically sorted in alphabetical order
        List<McpToolDefinition> tools = adapter.listTools();
        Assert.assertEquals(4, tools.size());
        Assert.assertEquals("inspect_image", tools.get(0).getName());
        Assert.assertEquals("knowledge_read_more", tools.get(1).getName());
        Assert.assertEquals("knowledge_search", tools.get(2).getName());
        Assert.assertEquals("tabular_query", tools.get(3).getName());

        // Verify tabular_query schema properties are alphabetically sorted and never expose ACL/tenant filters
        McpToolDefinition tabularDef = tools.get(3);
        @SuppressWarnings("unchecked")
        Map<String, Object> props = (Map<String, Object>) tabularDef.getInputSchema().get("properties");
        Assert.assertEquals(Arrays.asList("limit", "query", "table_id"), new ArrayList<String>(props.keySet()));
        Assert.assertEquals(Arrays.asList("table_id", "query"), tabularDef.getInputSchema().get("required"));
        Assert.assertFalse(props.containsKey("tenantId"));
        Assert.assertFalse(props.containsKey("tenant"));
        Assert.assertFalse(props.containsKey("filter"));
        Assert.assertFalse(props.containsKey("allowedRoles"));

        // Execute tabular_query with McpRequestContext propagation (default limit used when omitted)
        RagMcpServerAdapter.McpRequestContext ctx = RagMcpServerAdapter.McpRequestContext.builder()
                .principal("cfo@acme.com")
                .tenantId("tenant-acme")
                .roles(Arrays.asList("finance", "exec"))
                .build();

        Map<String, Object> args = new LinkedHashMap<String, Object>();
        args.put("table_id", "q4_revenue");
        args.put("query", "GROUP BY region ORDER BY revenue DESC");
        RagMcpServerAdapter.McpRagToolCallResult result = adapter.callTool(
                RagMcpServerAdapter.TOOL_TABULAR_QUERY, args, ctx);

        Assert.assertFalse(result.isError());
        Assert.assertEquals("q4_revenue", capturedTable.get());
        Assert.assertEquals("GROUP BY region ORDER BY revenue DESC", capturedQuery.get());
        Assert.assertEquals(30, capturedLimit.get());
        Assert.assertNotNull(capturedContext.get());
        Assert.assertEquals("tenant-acme", capturedContext.get().getTenantId());
        Assert.assertEquals("cfo@acme.com", capturedContext.get().getPrincipal());
        Assert.assertEquals(Arrays.asList("finance", "exec"), capturedContext.get().getRoles());

        // Channel 1 (LLM content): concise markdown table + summary
        Assert.assertTrue(result.getTextContent().contains("Table: q4_revenue"));
        Assert.assertTrue(result.getTextContent().contains("truncated=true"));
        Assert.assertTrue(result.getTextContent().contains("Top 2 regions by Q4 revenue"));
        Assert.assertTrue(result.getTextContent().contains("| region | revenue |"));
        Assert.assertTrue(result.getTextContent().contains("| APAC | 1250 |"));

        // Channel 2 (structuredContent): full structured fields
        Map<String, Object> structured = result.getStructuredContent();
        Assert.assertEquals("q4_revenue", structured.get("tableId"));
        Assert.assertEquals(Arrays.asList("region", "revenue"), structured.get("columns"));
        Assert.assertEquals(2, ((List<?>) structured.get("rows")).size());
        Assert.assertEquals(Integer.valueOf(12), structured.get("totalRowCount"));
        Assert.assertEquals(Boolean.TRUE, structured.get("truncated"));
        Assert.assertEquals("Top 2 regions by Q4 revenue", structured.get("summary"));

        // Verify limit clamping at MAX_TABULAR_LIMIT (200)
        args.put("limit", Integer.valueOf(999));
        adapter.callTool(RagMcpServerAdapter.TOOL_TABULAR_QUERY, args, ctx);
        Assert.assertEquals(RagMcpServerAdapter.MAX_TABULAR_LIMIT, capturedLimit.get());
    }

    @Test
    public void ragMcpServerJsonRpcRoundTripWithAuthAndHeaderContextExtraction() throws Exception {
        RagResult ragResult = RagResult.builder()
                .query("sla")
                .context("[S1] sla.pdf / p.1\n99.95% uptime SLA.")
                .confidenceStatus(RagConfidenceStatus.SUFFICIENT)
                .build();
        CapturingRagService ragService = new CapturingRagService(ragResult);
        final AtomicReference<RagMcpServerAdapter.McpRequestContext> tabularCtx =
                new AtomicReference<RagMcpServerAdapter.McpRequestContext>();

        RagMcpServerAdapter adapter = RagMcpServerAdapter.builder(ragService)
                .serverName("enterprise-rag-mcp")
                .serverVersion("2.1.0")
                .dataset("corp-kb")
                .embeddingModel("bge-m3")
                .tenantFilterResolver(ctx -> FilterExpression.and(
                        FilterExpression.eq("tenant", ctx.getTenantId()),
                        FilterExpression.containsAny("allowedRoles", ctx.getRoles())))
                .tabularQueryHandler((tableId, queryOrFilter, limit, requestContext) -> {
                    tabularCtx.set(requestContext);
                    return RagMcpServerAdapter.TabularQueryResponse.builder()
                            .tableId(tableId)
                            .columns(Collections.singletonList("metric"))
                            .rows(Collections.singletonList(
                                    Collections.<String, Object>singletonMap("metric", "99.95%")))
                            .totalRowCount(1)
                            .truncated(false)
                            .build();
                })
                .build();

        // Convenience helper fromHeaders extracts tenant & comma-separated roles case-insensitively
        Map<String, String> sampleHeaders = new LinkedHashMap<String, String>();
        sampleHeaders.put("x-tenant-id", "tenant-north");
        sampleHeaders.put("x-roles", "analyst, viewer , analyst");
        RagMcpServerAdapter.McpRequestContext extracted =
                RagMcpServer.fromHeaders(sampleHeaders, "X-Tenant-Id", "X-Roles");
        Assert.assertEquals("tenant-north", extracted.getTenantId());
        Assert.assertEquals(Arrays.asList("analyst", "viewer"), extracted.getRoles());

        BearerTokenAuthProvider authProvider = new BearerTokenAuthProvider("secret-rag-token");
        // Default secure mode: authProvider enabled without trustIdentityHeaders(true) MUST NOT trust spoofed headers!
        RagMcpServer secureServer = RagMcpServer.builder(adapter)
                .authProvider(authProvider)
                .build();

        Map<String, String> spoofedHeaders = new LinkedHashMap<String, String>();
        spoofedHeaders.put("Authorization", "Bearer secret-rag-token");
        spoofedHeaders.put("X-Tenant-Id", "spoofed-tenant");
        spoofedHeaders.put("X-Roles", "superadmin");
        spoofedHeaders.put("X-Principal", "attacker@evil.io");

        String spoofedTabularReq = "{\"jsonrpc\":\"2.0\",\"id\":40,\"method\":\"tools/call\","
                + "\"params\":{\"name\":\"tabular_query\",\"arguments\":{\"table_id\":\"sla_tbl\",\"query\":\"SELECT *\"}}}";
        JsonNode spoofedResp = JsonCodec.readTree(secureServer.handleJsonRpc(spoofedTabularReq, spoofedHeaders));
        Assert.assertFalse(spoofedResp.get("result").get("isError").asBoolean());
        Assert.assertNotNull(tabularCtx.get());
        Assert.assertEquals("authenticated", tabularCtx.get().getPrincipal());
        Assert.assertNull("Raw X-Tenant-Id header must be ignored by default when authProvider is enabled",
                tabularCtx.get().getTenantId());
        Assert.assertTrue("Raw X-Roles header must be ignored by default when authProvider is enabled",
                tabularCtx.get().getRoles().isEmpty());
        Assert.assertNull("Spoofed X-Tenant-Id must be stripped from context headers",
                tabularCtx.get().getHeader("X-Tenant-Id"));
        Assert.assertNull("Spoofed X-Roles must be stripped from context headers",
                tabularCtx.get().getHeader("X-Roles"));

        // Authenticated principal/tenant/roles set by McpAuthProvider on exchange attributes ARE trusted
        io.github.lnyocly.ai4j.mcp.server.McpAuthProvider principalAuth =
                new io.github.lnyocly.ai4j.mcp.server.McpAuthProvider() {
                    @Override
                    public boolean authenticate(com.sun.net.httpserver.HttpExchange exchange) {
                        String auth = exchange.getRequestHeaders().getFirst("Authorization");
                        if (!"Bearer secret-rag-token".equals(auth)) {
                            return false;
                        }
                        exchange.setAttribute(RagMcpServer.ATTR_AUTHENTICATED_PRINCIPAL, "alice@verified.io");
                        exchange.setAttribute(RagMcpServer.ATTR_AUTHENTICATED_TENANT_ID, "tenant-verified");
                        exchange.setAttribute(RagMcpServer.ATTR_AUTHENTICATED_ROLES, Arrays.asList("reader", "ops"));
                        return true;
                    }

                    @Override
                    public String describe() {
                        return "Principal Bearer token";
                    }
                };
        RagMcpServer attrServer = RagMcpServer.builder(adapter)
                .authProvider(principalAuth)
                .build();
        attrServer.handleJsonRpc(spoofedTabularReq, spoofedHeaders);
        Assert.assertEquals("alice@verified.io", tabularCtx.get().getPrincipal());
        Assert.assertEquals("tenant-verified", tabularCtx.get().getTenantId());
        Assert.assertEquals(Arrays.asList("reader", "ops"), tabularCtx.get().getRoles());

        // Explicit opt-in trustIdentityHeaders(true) for trusted authenticating reverse-proxy deployments
        RagMcpServer server = RagMcpServer.builder(adapter)
                .authProvider(authProvider)
                .trustIdentityHeaders(true)
                .build();

        Assert.assertFalse(server.isRunning());
        server.start().join();
        Assert.assertTrue(server.isRunning());
        Assert.assertEquals("enterprise-rag-mcp", server.getServerName());
        Assert.assertEquals("2.1.0", server.getServerVersion());
        Assert.assertTrue(server.getServerInfo().contains("enterprise-rag-mcp"));

        // 1) Unauthorized request rejected with JSON-RPC error -32001
        String initReq = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{}}";
        String unauthResp = server.handleJsonRpc(initReq, Collections.<String, String>emptyMap());
        JsonNode unauthNode = JsonCodec.readTree(unauthResp);
        Assert.assertEquals(1, unauthNode.get("id").asInt());
        Assert.assertEquals(RagMcpServer.JSON_RPC_UNAUTHORIZED_CODE, unauthNode.get("error").get("code").asInt());

        String wrongTokenResp = server.handleJsonRpc(
                initReq, Collections.singletonMap("Authorization", "Bearer wrong-token"));
        Assert.assertEquals(-32001, JsonCodec.readTree(wrongTokenResp).get("error").get("code").asInt());

        // 2) Authorized initialize -> tools/list -> tools/call (knowledge_search + tabular_query)
        Map<String, String> authHeaders = new LinkedHashMap<String, String>();
        authHeaders.put("Authorization", "Bearer secret-rag-token");
        authHeaders.put("X-Tenant-Id", "tenant-north");
        authHeaders.put("X-Roles", "analyst,ops");
        authHeaders.put("X-Principal", "bob@north.io");

        JsonNode initNode = JsonCodec.readTree(server.handleJsonRpc(initReq, authHeaders));
        Assert.assertEquals("enterprise-rag-mcp", initNode.get("result").get("serverInfo").get("name").asText());
        Assert.assertEquals("2.1.0", initNode.get("result").get("serverInfo").get("version").asText());

        String listReq = "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\",\"params\":{}}";
        JsonNode listNode = JsonCodec.readTree(server.handleJsonRpc(listReq, authHeaders));
        Assert.assertEquals(2, listNode.get("result").get("tools").size());
        Assert.assertEquals("knowledge_search", listNode.get("result").get("tools").get(0).get("name").asText());
        Assert.assertEquals("tabular_query", listNode.get("result").get("tools").get(1).get("name").asText());

        String searchCallReq = "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\","
                + "\"params\":{\"name\":\"knowledge_search\",\"arguments\":{\"query\":\"sla\"}}}";
        JsonNode searchNode = JsonCodec.readTree(server.handleJsonRpc(searchCallReq, authHeaders));
        Assert.assertFalse(searchNode.get("result").get("isError").asBoolean());
        Assert.assertTrue(searchNode.get("result").get("content").get(0).get("text").asText().contains("99.95%"));
        Assert.assertNotNull(ragService.lastQuery);
        Map<String, Object> allowedMeta = new LinkedHashMap<String, Object>();
        allowedMeta.put("tenant", "tenant-north");
        allowedMeta.put("allowedRoles", Collections.singletonList("ops"));
        Map<String, Object> deniedMeta = new LinkedHashMap<String, Object>();
        deniedMeta.put("tenant", "tenant-south");
        deniedMeta.put("allowedRoles", Collections.singletonList("ops"));
        Assert.assertTrue(FilterEvaluator.matches(allowedMeta, ragService.lastQuery.getFilterExpression()));
        Assert.assertFalse(FilterEvaluator.matches(deniedMeta, ragService.lastQuery.getFilterExpression()));

        String tabularCallReq = "{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"tools/call\","
                + "\"params\":{\"name\":\"tabular_query\",\"arguments\":{\"table_id\":\"sla_tbl\",\"query\":\"SELECT *\"}}}";
        JsonNode tabularNode = JsonCodec.readTree(server.handleJsonRpc(tabularCallReq, authHeaders));
        Assert.assertFalse(tabularNode.get("result").get("isError").asBoolean());
        Assert.assertEquals("sla_tbl", tabularNode.get("result").get("structuredContent").get("tableId").asText());
        Assert.assertNotNull(tabularCtx.get());
        Assert.assertEquals("bob@north.io", tabularCtx.get().getPrincipal());
        Assert.assertEquals("tenant-north", tabularCtx.get().getTenantId());
        Assert.assertEquals(Arrays.asList("analyst", "ops"), tabularCtx.get().getRoles());
        Assert.assertEquals("Bearer secret-rag-token", tabularCtx.get().getHeader("authorization"));

        // 3) Notification produces no response; invalid JSON returns -32700
        String notifReq = "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}";
        Assert.assertNull(server.handleJsonRpc(notifReq, authHeaders));

        JsonNode parseErr = JsonCodec.readTree(server.handleJsonRpc("{bad-json", authHeaders));
        Assert.assertEquals(-32700, parseErr.get("error").get("code").asInt());

        server.stop().join();
        Assert.assertFalse(server.isRunning());
    }

    @Test
    public void knowledgeGrepToolEnforcesServerAclAndReturnsDualChannelOutput() throws Exception {
        CapturingRagService ragService = new CapturingRagService(RagResult.builder().context("ctx").build());
        final List<io.github.lnyocly.ai4j.rag.RagGrepSupport.GrepDocument> docs = Arrays.asList(
                io.github.lnyocly.ai4j.rag.RagGrepSupport.GrepDocument.builder()
                        .datasetId("kb")
                        .documentId("doc-a")
                        .sourceName("alpha-errors.md")
                        .content("Line 1\nERR_AUTH_401 invalid token\nLine 3\nERR_AUTH_401 expired\n")
                        .metadata(Collections.<String, Object>singletonMap("tenant", "tenant-a"))
                        .build(),
                io.github.lnyocly.ai4j.rag.RagGrepSupport.GrepDocument.builder()
                        .datasetId("kb")
                        .documentId("doc-b")
                        .sourceName("beta-secret.md")
                        .content("ERR_AUTH_401 secret beta log\n")
                        .metadata(Collections.<String, Object>singletonMap("tenant", "tenant-b"))
                        .build()
        );

        RagMcpServerAdapter adapter = RagMcpServerAdapter.builder(ragService)
                .dataset("kb")
                .tenantFilterResolver(new RagMcpServerAdapter.TenantFilterResolver() {
                    @Override
                    public FilterExpression resolve(RagMcpServerAdapter.McpRequestContext ctx) {
                        return ctx.getTenantId() == null ? null : FilterExpression.eq("tenant", ctx.getTenantId());
                    }
                })
                .knowledgeGrepDocumentProvider(new RagMcpServerAdapter.KnowledgeGrepDocumentProvider() {
                    @Override
                    public List<io.github.lnyocly.ai4j.rag.RagGrepSupport.GrepDocument> listDocuments(
                            RagMcpServerAdapter.McpRequestContext requestContext) {
                        return docs;
                    }
                })
                .build();

        List<McpToolDefinition> tools = adapter.listTools();
        Assert.assertEquals(2, tools.size());
        Assert.assertEquals(RagMcpServerAdapter.TOOL_KNOWLEDGE_GREP, tools.get(0).getName());
        Assert.assertEquals(RagMcpServerAdapter.TOOL_KNOWLEDGE_SEARCH, tools.get(1).getName());

        Map<String, Object> args = new LinkedHashMap<String, Object>();
        args.put("pattern", "ERR_AUTH_401");
        args.put("fixed_strings", Boolean.TRUE);
        args.put("max_results", Integer.valueOf(1));
        RagMcpServerAdapter.McpRequestContext tenantACtx = RagMcpServerAdapter.McpRequestContext.builder()
                .tenantId("tenant-a")
                .build();

        RagMcpServerAdapter.McpRagToolCallResult result =
                adapter.callTool(RagMcpServerAdapter.TOOL_KNOWLEDGE_GREP, args, tenantACtx);
        Assert.assertFalse(result.isError());
        Assert.assertTrue(result.getTextContent().contains("alpha-errors.md"));
        Assert.assertFalse("Server ACL must block tenant-b documents", result.getTextContent().contains("beta-secret.md"));
        Assert.assertEquals(Boolean.TRUE, result.getStructuredContent().get("truncated"));
        Assert.assertEquals(Integer.valueOf(1), result.getStructuredContent().get("totalMatches"));
        Assert.assertEquals(Integer.valueOf(1), result.getStructuredContent().get("documentsMatched"));
    }

    @Test
    public void ragMcpServerEmbeddedHttpAndStdioTransportsWorkEndToEnd() throws Exception {
        CapturingRagService ragService = new CapturingRagService(
                RagResult.builder().context("[S1] doc\nhello world").build());
        RagMcpServerAdapter adapter = RagMcpServerAdapter.builder(ragService)
                .dataset("kb-transport")
                .embeddingModel("embed-1")
                .build();

        // 1) Stdio transport round-trip
        RagMcpServer stdioServer = RagMcpServer.builder(adapter).build();
        String stdioInput = "{\"jsonrpc\":\"2.0\",\"id\":10,\"method\":\"ping\",\"params\":{}}\n"
                + "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}\n"
                + "{\"jsonrpc\":\"2.0\",\"id\":11,\"method\":\"tools/list\",\"params\":{}}\n";
        ByteArrayOutputStream stdioOut = new ByteArrayOutputStream();
        stdioServer.serveStdio(
                new ByteArrayInputStream(stdioInput.getBytes(StandardCharsets.UTF_8)),
                stdioOut,
                RagMcpServerAdapter.McpRequestContext.empty());
        String[] lines = new String(stdioOut.toByteArray(), StandardCharsets.UTF_8).trim().split("\\r?\\n");
        Assert.assertEquals(2, lines.length);
        Assert.assertEquals("pong", JsonCodec.readTree(lines[0]).get("result").get("status").asText());
        Assert.assertEquals(1, JsonCodec.readTree(lines[1]).get("result").get("tools").size());

        // 2) Embedded HTTP server transport round-trip with BearerTokenAuthProvider
        RagMcpServer httpServer = RagMcpServer.builder(adapter)
                .authProvider(new BearerTokenAuthProvider("http-secret"))
                .http("127.0.0.1", 0)
                .build();
        httpServer.start().join();
        try {
            int port = httpServer.getBoundPort();
            Assert.assertTrue(port > 0);
            Assert.assertTrue(httpServer.isRunning());

            URL url = new URL("http://127.0.0.1:" + port + "/mcp");
            byte[] payload = "{\"jsonrpc\":\"2.0\",\"id\":20,\"method\":\"tools/list\",\"params\":{}}"
                    .getBytes(StandardCharsets.UTF_8);

            // Missing auth -> HTTP 401
            HttpURLConnection unauthConn = (HttpURLConnection) url.openConnection();
            unauthConn.setRequestMethod("POST");
            unauthConn.setDoOutput(true);
            unauthConn.setRequestProperty("Content-Type", "application/json");
            OutputStream unauthOs = unauthConn.getOutputStream();
            try {
                unauthOs.write(payload);
            } finally {
                unauthOs.close();
            }
            Assert.assertEquals(401, unauthConn.getResponseCode());
            unauthConn.disconnect();

            // Valid auth -> HTTP 200 with JSON-RPC result
            HttpURLConnection authConn = (HttpURLConnection) url.openConnection();
            authConn.setRequestMethod("POST");
            authConn.setDoOutput(true);
            authConn.setRequestProperty("Content-Type", "application/json");
            authConn.setRequestProperty("Authorization", "Bearer http-secret");
            authConn.setRequestProperty("X-Tenant-Id", "tenant-http");
            OutputStream authOs = authConn.getOutputStream();
            try {
                authOs.write(payload);
            } finally {
                authOs.close();
            }
            Assert.assertEquals(200, authConn.getResponseCode());
            BufferedReader br = new BufferedReader(
                    new InputStreamReader(authConn.getInputStream(), StandardCharsets.UTF_8));
            StringBuilder respBody = new StringBuilder();
            try {
                String line;
                while ((line = br.readLine()) != null) {
                    respBody.append(line);
                }
            } finally {
                br.close();
                authConn.disconnect();
            }
            JsonNode respJson = JsonCodec.readTree(respBody.toString());
            Assert.assertEquals(20, respJson.get("id").asInt());
            Assert.assertEquals("knowledge_search", respJson.get("result").get("tools").get(0).get("name").asText());
        } finally {
            httpServer.stop().join();
            Assert.assertFalse(httpServer.isRunning());
        }
    }

    @Test
    public void knowledgeSearchWorksWithoutEmbeddingModelForPureBm25() throws Exception {
        CapturingRagService ragService = new CapturingRagService(RagResult.builder()
                .query("bm25 only")
                .context("[S1] pure lexical match")
                .confidenceStatus(RagConfidenceStatus.SUFFICIENT)
                .build());
        RagMcpServerAdapter adapter = RagMcpServerAdapter.builder(ragService)
                .dataset("lexical-kb")
                .build();

        Map<String, Object> args = new LinkedHashMap<String, Object>();
        args.put("query", "bm25 only");
        RagMcpServerAdapter.McpRagToolCallResult result = adapter.callTool(
                RagMcpServerAdapter.TOOL_KNOWLEDGE_SEARCH, args, RagMcpServerAdapter.McpRequestContext.empty());
        Assert.assertFalse(result.isError());
        Assert.assertTrue(result.getTextContent().contains("pure lexical match"));
        Assert.assertNotNull(ragService.lastQuery);
        Assert.assertNull("Null embeddingModel must pass through without default placeholder",
                ragService.lastQuery.getEmbeddingModel());
    }

    private static final class CapturingRagService implements RagService {
        private final RagResult result;
        RagQuery lastQuery;

        CapturingRagService(RagResult result) {
            this.result = result;
        }

        @Override
        public RagResult search(RagQuery query) {
            this.lastQuery = query;
            return result;
        }
    }

    private static final class StubVisionChatService implements IChatService {
        private final String answer;
        ChatCompletion lastCompletion;

        StubVisionChatService(String answer) {
            this.answer = answer;
        }

        @Override
        public ChatCompletionResponse chatCompletion(String baseUrl, String apiKey, ChatCompletion chatCompletion) {
            return chatCompletion(chatCompletion);
        }

        @Override
        public ChatCompletionResponse chatCompletion(ChatCompletion chatCompletion) {
            this.lastCompletion = chatCompletion;
            Choice choice = new Choice();
            choice.setIndex(0);
            choice.setMessage(ChatMessage.withAssistant(answer));
            ChatCompletionResponse resp = new ChatCompletionResponse();
            resp.setChoices(Collections.singletonList(choice));
            return resp;
        }

        @Override
        public void chatCompletionStream(String baseUrl, String apiKey, ChatCompletion chatCompletion, SseListener listener) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void chatCompletionStream(ChatCompletion chatCompletion, SseListener listener) {
            throw new UnsupportedOperationException();
        }
    }
}

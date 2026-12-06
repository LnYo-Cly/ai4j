package io.github.lnyocly.ai4j.agent.rag;

import io.github.lnyocly.ai4j.agent.Agent;
import io.github.lnyocly.ai4j.agent.AgentContext;
import io.github.lnyocly.ai4j.agent.AgentResult;
import io.github.lnyocly.ai4j.agent.Agents;
import io.github.lnyocly.ai4j.agent.interceptor.PromptDecision;
import io.github.lnyocly.ai4j.agent.model.AgentModelClient;
import io.github.lnyocly.ai4j.agent.model.AgentModelResult;
import io.github.lnyocly.ai4j.agent.model.AgentModelStreamListener;
import io.github.lnyocly.ai4j.agent.model.AgentPrompt;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.agent.tool.TraceableToolExecutor;
import io.github.lnyocly.ai4j.agent.util.AgentInputItem;
import io.github.lnyocly.ai4j.agent.util.AgentJson;
import io.github.lnyocly.ai4j.listener.SseListener;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletion;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletionResponse;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatMessage;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.Choice;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.Content;
import io.github.lnyocly.ai4j.platform.openai.tool.Tool;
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

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Supplier;

public class RagToolsetAndMultimodalTest {

    @Test
    public void ragToolsetGuaranteesDeterministicKvCacheSafeToolOrderAndSchemas() {
        StubRagService ragService = new StubRagService(RagResult.builder().context("ok").build());
        InMemoryDocumentChunkStore chunkStore = new InMemoryDocumentChunkStore();
        InMemoryMediaAssetStore mediaStore = new InMemoryMediaAssetStore();
        StubVisionChatService visionChat = new StubVisionChatService("vision-ok");
        InMemoryTabularDataSource tabular = new InMemoryTabularDataSource()
                .registerCsv("sales", "region,revenue\nAPAC,100\nEMEA,200\n");

        RagToolset set1 = RagToolset.builder(ragService)
                .dataset("enterprise-kb")
                .embeddingModel("embed-v1")
                .filterExpression(FilterExpression.eq("tenant", "tenant-a"))
                .documentChunkStore(chunkStore)
                .visionChatService(visionChat)
                .visionModel("qwen-vl-max")
                .mediaAssetStore(mediaStore)
                .tabularDataSource(tabular)
                .build();

        RagToolset set2 = RagToolset.builder(ragService)
                .dataset("enterprise-kb")
                .embeddingModel("embed-v1")
                .filterExpression(FilterExpression.eq("tenant", "tenant-a"))
                .documentChunkStore(chunkStore)
                .visionChatService(visionChat)
                .visionModel("qwen-vl-max")
                .mediaAssetStore(mediaStore)
                .tabularDataSource(tabular)
                .build();

        List<Tool> tools = set1.tools();
        Assert.assertEquals(4, tools.size());
        Assert.assertEquals("inspect_image", tools.get(0).getFunction().getName());
        Assert.assertEquals("knowledge_read_more", tools.get(1).getFunction().getName());
        Assert.assertEquals("knowledge_search", tools.get(2).getFunction().getName());
        Assert.assertEquals("tabular_query", tools.get(3).getFunction().getName());

        // Byte-identical JSON schemas across instances -> zero KV-cache invalidation
        String json1 = AgentJson.toJson(set1.tools());
        String json2 = AgentJson.toJson(set2.tools());
        Assert.assertEquals(json1, json2);

        // Server-side filters must never leak into tool schemas
        Assert.assertFalse(json1.contains("tenant-a"));
        Assert.assertFalse(tools.get(1).getFunction().getParameters().getProperties().containsKey("filter"));
        Assert.assertFalse(tools.get(2).getFunction().getParameters().getProperties().containsKey("filter"));
        Assert.assertTrue(tools.get(2).getFunction().getParameters().getProperties().containsKey("entity_hint"));
    }

    @Test
    public void ragToolFormatsConfidenceEntityHintsAndKeepsBboxesOutOfLlmTokens() throws Exception {
        RagBoundingBox bbox = RagBoundingBox.builder()
                .page(Integer.valueOf(4))
                .x1(Double.valueOf(0.12))
                .y1(Double.valueOf(0.24))
                .x2(Double.valueOf(0.88))
                .y2(Double.valueOf(0.56))
                .build();
        RagMediaRef mediaRef = RagMediaRef.builder()
                .assetId("fig-xr3000-power")
                .url("https://internal.example.com/api/rag/assets/fig-xr3000-power?token=secret")
                .caption("XR-3000 Pro Power Module Diagram")
                .mimeType("image/png")
                .build();
        RagCitation citation = RagCitation.builder()
                .citationId("S1")
                .documentId("doc-xr3000")
                .sourceName("xr3000-manual.pdf")
                .pageNumber(Integer.valueOf(4))
                .bboxes(Collections.singletonList(bbox))
                .mediaRefs(Collections.singletonList(mediaRef))
                .snippet("Rated power is 750W.")
                .build();
        RagResult ambiguousResult = RagResult.builder()
                .query("power rating")
                .context("[S1] xr3000-manual.pdf / p.4\nRated power is 750W.")
                .citations(Collections.singletonList(citation))
                .mediaRefs(Collections.singletonList(mediaRef))
                .confidenceStatus(RagConfidenceStatus.AMBIGUOUS_ENTITIES)
                .candidateEntities(Arrays.asList("XR-3000", "XR-3000 Pro"))
                .build();

        StubRagService ragService = new StubRagService(ambiguousResult);
        FilterExpression aclExpr = FilterExpression.and(
                FilterExpression.eq("tenant", "acme"),
                FilterExpression.containsAny("allowedRoles", Arrays.asList("engineer", "admin")));

        RagTool ragTool = RagTool.builder(ragService)
                .dataset("manuals")
                .embeddingModel("bge-m3")
                .topK(4)
                .filterExpression(aclExpr)
                .minRerankScore(Float.valueOf(0.65f))
                .confidenceThreshold(Float.valueOf(0.55f))
                .build();

        TraceableToolExecutor exec = ragTool.traceableExecutor();
        String output = exec.execute(AgentToolCall.builder()
                .name("knowledge_search")
                .arguments("{\"query\":\"power rating\",\"entity_hint\":\"XR-3000 Pro\",\"tenant\":\"evil\"}")
                .build());

        Assert.assertTrue(output.startsWith("[CONFIDENCE: AMBIGUOUS_ENTITIES | candidates: XR-3000, XR-3000 Pro]"));
        Assert.assertTrue(output.contains("[S1] xr3000-manual.pdf / p.4"));
        Assert.assertTrue(output.contains("[IMG:fig-xr3000-power]"));
        // Never dump raw bboxes or full URLs into LLM tokens
        Assert.assertFalse(output.contains("0.12"));
        Assert.assertFalse(output.contains("internal.example.com"));
        Assert.assertFalse(output.contains("token=secret"));

        // Verify query parameters and server-side ACL binding
        Assert.assertNotNull(ragService.lastQuery);
        Assert.assertEquals(Collections.singletonList("XR-3000 Pro"), ragService.lastQuery.getEntityHints());
        Assert.assertEquals(Float.valueOf(0.65f), ragService.lastQuery.getMinRerankScore());
        Assert.assertEquals(Float.valueOf(0.55f), ragService.lastQuery.getConfidenceThreshold());
        Assert.assertSame(aclExpr, ragService.lastQuery.getFilterExpression());

        // Full RagResult with bboxes and media URL stays in side-channel trace
        Assert.assertTrue(exec.lastTrace() instanceof RagResult);
        RagResult traced = (RagResult) exec.lastTrace();
        Assert.assertEquals(1, traced.getCitations().get(0).getBboxes().size());
        Assert.assertEquals(mediaRef.getUrl(), traced.getMediaRefs().get(0).getUrl());

        // Also check LOW_CONFIDENCE formatting
        ragService.resultToReturn = RagResult.builder()
                .query("unknown")
                .context("")
                .confidenceStatus(RagConfidenceStatus.LOW_CONFIDENCE)
                .build();
        String lowConfOut = exec.execute(AgentToolCall.builder()
                .name("knowledge_search")
                .arguments("{\"query\":\"unknown\"}")
                .build());
        Assert.assertEquals("[CONFIDENCE: LOW_CONFIDENCE]", lowConfOut);
    }

    @Test
    public void knowledgeReadMoreEnforcesServerSideAclAndSupportsAdjacentPagesAndSections() throws Exception {
        InMemoryDocumentChunkStore chunkStore = new InMemoryDocumentChunkStore();

        Map<String, Object> tenantAMeta = new LinkedHashMap<String, Object>();
        tenantAMeta.put("tenant", "tenant-a");
        tenantAMeta.put("allowedRoles", Arrays.asList("finance", "admin"));

        Map<String, Object> tenantBMeta = new LinkedHashMap<String, Object>();
        tenantBMeta.put("tenant", "tenant-b");
        tenantBMeta.put("allowedRoles", Collections.singletonList("finance"));

        chunkStore.save("corp-kb", Arrays.asList(
                RagChunk.builder()
                        .chunkId("c1")
                        .documentId("doc-a")
                        .chunkIndex(Integer.valueOf(0))
                        .pageNumber(Integer.valueOf(1))
                        .sectionTitle("Overview")
                        .content("Page 1 tenant-a overview")
                        .metadata(tenantAMeta)
                        .build(),
                RagChunk.builder()
                        .chunkId("c2")
                        .documentId("doc-a")
                        .chunkIndex(Integer.valueOf(1))
                        .pageNumber(Integer.valueOf(2))
                        .sectionTitle("Limits")
                        .content("Page 2 tenant-a reimbursement limit is $500.")
                        .mediaRefs(Collections.singletonList(RagMediaRef.builder()
                                .assetId("asset-chart-2")
                                .url("https://secret.local/assets/2")
                                .caption("Limit Chart")
                                .build()))
                        .metadata(tenantAMeta)
                        .build(),
                RagChunk.builder()
                        .chunkId("c3")
                        .documentId("doc-secret-b")
                        .chunkIndex(Integer.valueOf(0))
                        .pageNumber(Integer.valueOf(1))
                        .sectionTitle("Confidential")
                        .content("TOP SECRET TENANT B PAYROLL")
                        .metadata(tenantBMeta)
                        .build()
        ));

        StubRagService ragService = new StubRagService(RagResult.builder().context("search-ok").build());
        RagToolset tenantAToolset = RagToolset.builder(ragService)
                .dataset("corp-kb")
                .embeddingModel("embed")
                .filterExpression(FilterExpression.and(
                        FilterExpression.eq("tenant", "tenant-a"),
                        FilterExpression.containsAny("allowedRoles", Collections.singletonList("finance"))))
                .documentChunkStore(chunkStore)
                .build();

        TraceableToolExecutor executor = tenantAToolset.executor();

        // Authorized page_window read returns page 1 and page 2, with [IMG:...] hint and no raw URL
        String pageRead = executor.execute(AgentToolCall.builder()
                .name("knowledge_read_more")
                .arguments("{\"document_id\":\"doc-a\",\"page_number\":1,\"page_window\":1}")
                .build());
        Assert.assertTrue(pageRead.contains("Page 1 tenant-a overview"));
        Assert.assertTrue(pageRead.contains("Page 2 tenant-a reimbursement limit is $500."));
        Assert.assertTrue(pageRead.contains("[IMG:asset-chart-2]"));
        Assert.assertFalse(pageRead.contains("secret.local"));

        // Cross-tenant read attempt MUST be blocked fail-closed!
        String crossTenant = executor.execute(AgentToolCall.builder()
                .name("knowledge_read_more")
                .arguments("{\"document_id\":\"doc-secret-b\",\"page_number\":1}")
                .build());
        Assert.assertFalse(crossTenant.contains("TOP SECRET TENANT B PAYROLL"));
        Assert.assertTrue(crossTenant.contains("Access denied"));
        RagToolset.ReadMoreTrace trace = (RagToolset.ReadMoreTrace) executor.lastTrace();
        Assert.assertEquals(0, trace.getReturnedChunkCount());
        Assert.assertEquals(1, trace.getFilteredOutCount());

        // Section read works for authorized document
        String sectionRead = executor.execute(AgentToolCall.builder()
                .name("knowledge_read_more")
                .arguments("{\"document_id\":\"doc-a\",\"section_title\":\"Limits\"}")
                .build());
        Assert.assertTrue(sectionRead.contains("reimbursement limit is $500."));
    }

    @Test
    public void visionInspectToolLoadsBytesAsBase64DataUriInvokesVlmAndRecordsTrace() throws Exception {
        InMemoryMediaAssetStore mediaStore = new InMemoryMediaAssetStore("/api/rag/assets/");
        byte[] fakePng = "PNGDATA123".getBytes(StandardCharsets.UTF_8);
        mediaStore.save(MediaAsset.builder()
                .assetId("fig-arch-1")
                .documentId("doc-arch")
                .mimeType("image/png")
                .caption("System Architecture")
                .bytes(fakePng)
                .build());

        StubVisionChatService visionChat = new StubVisionChatService("API Gateway routes traffic to AuthService and OrderService.");
        VisionInspectTool visionTool = VisionInspectTool.builder(visionChat)
                .visionModel("qwen2.5-vl-72b")
                .mediaAssetStore(mediaStore)
                .build();

        TraceableToolExecutor exec = visionTool.executor();
        String answer = exec.execute(AgentToolCall.builder()
                .name("inspect_image")
                .arguments("{\"asset_id\":\"fig-arch-1\",\"question\":\"Which services connect to API Gateway?\"}")
                .build());

        Assert.assertEquals("API Gateway routes traffic to AuthService and OrderService.", answer);
        Assert.assertNotNull(visionChat.lastCompletion);
        Assert.assertEquals("qwen2.5-vl-72b", visionChat.lastCompletion.getModel());

        // Verify multimodal message carries base64 data URI
        ChatMessage userMsg = visionChat.lastCompletion.getMessages().get(visionChat.lastCompletion.getMessages().size() - 1);
        List<Content.MultiModal> parts = userMsg.getContent().getMultiModals();
        Assert.assertNotNull(parts);
        boolean foundDataUri = false;
        for (Content.MultiModal part : parts) {
            if (part.getImageUrl() != null && part.getImageUrl().getUrl() != null
                    && part.getImageUrl().getUrl().startsWith("data:image/png;base64,")) {
                foundDataUri = true;
            }
        }
        Assert.assertTrue("VLM request must include data:image/png;base64 URI", foundDataUri);

        // Verify trace carries assetId, question, answer, mediaUrl
        Assert.assertTrue(exec.lastTrace() instanceof VisionInspectTool.VisionInspectTrace);
        VisionInspectTool.VisionInspectTrace trace = (VisionInspectTool.VisionInspectTrace) exec.lastTrace();
        Assert.assertEquals("fig-arch-1", trace.getAssetId());
        Assert.assertEquals("Which services connect to API Gateway?", trace.getQuestion());
        Assert.assertEquals(answer, trace.getAnswer());
        Assert.assertEquals("/api/rag/assets/fig-arch-1", trace.getMediaUrl());

        // Missing asset returns clean TOOL_ERROR
        String missing = exec.execute(AgentToolCall.builder()
                .name("inspect_image")
                .arguments("{\"asset_id\":\"does-not-exist\",\"question\":\"What is this?\"}")
                .build());
        Assert.assertTrue(missing.startsWith("TOOL_ERROR:"));
    }

    @Test
    public void tabularQueryToolExecutesExactFilterGroupByAggregateAndSortOnCsvAndMarkdown() throws Exception {
        InMemoryTabularDataSource dataSource = new InMemoryTabularDataSource();
        dataSource.registerCsv("orders",
                "order_id,region,category,amount,status\n"
                        + "1,APAC,Cloud,\"1,200.50\",paid\n"
                        + "2,APAC,Cloud,800.50,paid\n"
                        + "3,APAC,Support,300,refunded\n"
                        + "4,EMEA,Cloud,2500,paid\n"
                        + "5,EMEA,Hardware,500,paid\n",
                "Q4 enterprise orders");

        dataSource.registerMarkdownTable("sla_tiers",
                "| tier | response_minutes | uptime |\n"
                        + "| --- | ---: | ---: |\n"
                        + "| Gold | 15 | 99.99 |\n"
                        + "| Silver | 60 | 99.9 |\n"
                        + "| Bronze | 240 | 99.5 |\n");

        TabularQueryTool tool = TabularQueryTool.builder(dataSource).build();
        TraceableToolExecutor exec = tool.executor();

        // list_tables
        String listOut = exec.execute(AgentToolCall.builder()
                .name("tabular_query")
                .arguments("{\"action\":\"list_tables\"}")
                .build());
        Assert.assertTrue(listOut.contains("orders"));
        Assert.assertTrue(listOut.contains("sla_tiers"));

        // Exact CSV query: filter status=paid & amount>=500, group by region, sum/avg/min/max/count, sort desc
        String aggOut = exec.execute(AgentToolCall.builder()
                .name("tabular_query")
                .arguments("{"
                        + "\"action\":\"query\","
                        + "\"table\":\"orders\","
                        + "\"filters\":[{\"column\":\"status\",\"op\":\"eq\",\"value\":\"paid\"},{\"column\":\"amount\",\"op\":\"gte\",\"value\":500}],"
                        + "\"group_by\":[\"region\"],"
                        + "\"aggregations\":["
                        + "{\"op\":\"count\",\"column\":\"*\",\"alias\":\"cnt\"},"
                        + "{\"op\":\"sum\",\"column\":\"amount\",\"alias\":\"total_amount\"},"
                        + "{\"op\":\"avg\",\"column\":\"amount\",\"alias\":\"avg_amount\"},"
                        + "{\"op\":\"min\",\"column\":\"amount\",\"alias\":\"min_amount\"},"
                        + "{\"op\":\"max\",\"column\":\"amount\",\"alias\":\"max_amount\"}"
                        + "],"
                        + "\"sort_by\":\"total_amount\","
                        + "\"descending\":true"
                        + "}")
                .build());

        Assert.assertTrue(aggOut.contains("EMEA"));
        Assert.assertTrue(aggOut.contains("APAC"));
        TabularDataSource.TabularQueryResult result = (TabularDataSource.TabularQueryResult) exec.lastTrace();
        Assert.assertEquals(4, result.getMatchedRowCount());
        Assert.assertEquals(2, result.getRows().size());

        // EMEA: 2500 + 500 = 3000 (sorted first)
        Map<String, Object> row0 = result.getRows().get(0);
        Assert.assertEquals("EMEA", row0.get("region"));
        Assert.assertEquals(2L, ((Number) row0.get("cnt")).longValue());
        Assert.assertEquals(3000.0d, ((Number) row0.get("total_amount")).doubleValue(), 0.001d);
        Assert.assertEquals(1500.0d, ((Number) row0.get("avg_amount")).doubleValue(), 0.001d);
        Assert.assertEquals(500.0d, ((Number) row0.get("min_amount")).doubleValue(), 0.001d);
        Assert.assertEquals(2500.0d, ((Number) row0.get("max_amount")).doubleValue(), 0.001d);

        // APAC: 1200.50 + 800.50 = 2001
        Map<String, Object> row1 = result.getRows().get(1);
        Assert.assertEquals("APAC", row1.get("region"));
        Assert.assertEquals(2001.0d, ((Number) row1.get("total_amount")).doubleValue(), 0.001d);

        // Markdown pipe table query with contains & lt & limit
        String mdOut = exec.execute(AgentToolCall.builder()
                .name("tabular_query")
                .arguments("{"
                        + "\"table\":\"sla_tiers\","
                        + "\"filters\":[{\"column\":\"response_minutes\",\"op\":\"lt\",\"value\":100}],"
                        + "\"sort_by\":\"response_minutes\","
                        + "\"limit\":1"
                        + "}")
                .build());
        Assert.assertTrue(mdOut.contains("Gold"));
        Assert.assertFalse(mdOut.contains("Silver"));
        TabularDataSource.TabularQueryResult mdRes = (TabularDataSource.TabularQueryResult) exec.lastTrace();
        Assert.assertTrue(mdRes.isTruncated());
        Assert.assertEquals(1, mdRes.getRows().size());
    }

    @Test
    public void ragPreRetrievalHookAppendsToLatestUserMessageWithoutMutatingSystemPrompt() throws Exception {
        RagCitation cit = RagCitation.builder()
                .citationId("S1")
                .documentId("doc-sla")
                .sourceName("sla.pdf")
                .pageNumber(Integer.valueOf(2))
                .bboxes(Collections.singletonList(RagBoundingBox.fromNormalized1000(2, 100, 100, 500, 300)))
                .snippet("Gold SLA response time is 15 minutes.")
                .build();
        RagResult ragResult = RagResult.builder()
                .query("What is Gold SLA response time?")
                .context("[S1] sla.pdf / p.2\nGold SLA response time is 15 minutes.")
                .citations(Collections.singletonList(cit))
                .confidenceStatus(RagConfidenceStatus.SUFFICIENT)
                .build();
        StubRagService ragService = new StubRagService(ragResult);

        RagPreRetrievalHook hook = RagPreRetrievalHook.builder(ragService)
                .dataset("sla-kb")
                .embeddingModel("embed")
                .filterExpression(FilterExpression.eq("tenant", "acme"))
                .build();

        String staticSystemPrompt = "You are a strict enterprise support assistant. Always cite [S1].";
        AgentPrompt original = AgentPrompt.builder()
                .model("deepseek-chat")
                .systemPrompt(staticSystemPrompt)
                .items(Collections.<Object>singletonList(AgentInputItem.userMessage("What is Gold SLA response time?")))
                .build();

        RagPreRetrievalHook.EnrichedPromptResult enriched = hook.enrichPrompt(original);
        // System prompt MUST remain byte-identical (KV-cache safe!)
        Assert.assertEquals(staticSystemPrompt, enriched.getPrompt().getSystemPrompt());
        Assert.assertEquals(1, enriched.getPrompt().getItems().size());
        String promptJson = AgentJson.toJson(enriched.getPrompt().getItems().get(0));
        Assert.assertTrue(promptJson.contains("What is Gold SLA response time?"));
        Assert.assertTrue(promptJson.contains("<retrieved_context>"));
        Assert.assertTrue(promptJson.contains("Gold SLA response time is 15 minutes."));
        // Side-channel RagResult carries full citations + bboxes
        Assert.assertSame(ragResult, enriched.getPreRetrievalResult().getRagResult());
        Assert.assertEquals(1, enriched.getPreRetrievalResult().getRagResult().getCitations().get(0).getBboxes().size());

        // Also works directly as a PromptInterceptor inside Agents.react() without mutating systemPrompt
        final List<AgentPrompt> seenPrompts = new ArrayList<AgentPrompt>();
        AgentModelClient recordingModel = new AgentModelClient() {
            @Override
            public AgentModelResult create(AgentPrompt prompt) {
                seenPrompts.add(prompt);
                return AgentModelResult.builder().outputText("15 minutes [S1]").build();
            }

            @Override
            public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener listener) {
                return create(prompt);
            }
        };

        Agent agent = Agents.react()
                .modelClient(recordingModel)
                .model("deepseek-chat")
                .systemPrompt(staticSystemPrompt)
                .promptInterceptor(hook)
                .build();

        AgentResult runResult1 = agent.newSession().run("What is Gold SLA response time?");
        Assert.assertEquals("15 minutes [S1]", runResult1.getOutputText());
        AgentResult runResult2 = agent.newSession().run("What is Silver SLA response time?");
        Assert.assertEquals("15 minutes [S1]", runResult2.getOutputText());

        Assert.assertEquals(2, seenPrompts.size());
        // System prompt must stay byte-identical across turns and never contain dynamic retrieved context
        Assert.assertEquals(seenPrompts.get(0).getSystemPrompt(), seenPrompts.get(1).getSystemPrompt());
        Assert.assertTrue(seenPrompts.get(0).getSystemPrompt().startsWith(staticSystemPrompt));
        Assert.assertFalse(seenPrompts.get(0).getSystemPrompt().contains("<retrieved_context>"));
        Assert.assertFalse(seenPrompts.get(0).getSystemPrompt().contains("Gold SLA response time is 15 minutes."));
        Assert.assertTrue(AgentJson.toJson(seenPrompts.get(0).getItems()).contains("<retrieved_context>"));
        Assert.assertSame(ragResult, hook.lastResult());
    }

    @Test
    public void singletonRagToolsetIsolatesTenantsDynamicallyAcrossSearchAndReadMore() throws Exception {
        final InMemoryDocumentChunkStore chunkStore = new InMemoryDocumentChunkStore();

        Map<String, Object> tenantAMeta = new LinkedHashMap<String, Object>();
        tenantAMeta.put("tenant", "tenant-a");
        tenantAMeta.put("env", "prod-cluster-acl");
        tenantAMeta.put("allowedRoles", Collections.singletonList("finance"));

        Map<String, Object> tenantBMeta = new LinkedHashMap<String, Object>();
        tenantBMeta.put("tenant", "tenant-b");
        tenantBMeta.put("env", "prod-cluster-acl");
        tenantBMeta.put("allowedRoles", Collections.singletonList("hr"));

        chunkStore.save("shared-kb", Arrays.asList(
                RagChunk.builder()
                        .chunkId("c-a1")
                        .documentId("doc-tenant-a")
                        .chunkIndex(Integer.valueOf(0))
                        .pageNumber(Integer.valueOf(1))
                        .sectionTitle("Policy")
                        .content("TENANT-A SECRET BUDGET 900K")
                        .metadata(tenantAMeta)
                        .build(),
                RagChunk.builder()
                        .chunkId("c-b1")
                        .documentId("doc-tenant-b")
                        .chunkIndex(Integer.valueOf(0))
                        .pageNumber(Integer.valueOf(1))
                        .sectionTitle("Policy")
                        .content("TENANT-B SECRET SALARY BAND")
                        .metadata(tenantBMeta)
                        .build()
        ));

        final ThreadLocal<String> currentTenant = new ThreadLocal<String>();
        final Supplier<FilterExpression> tenantFilterSupplier = new Supplier<FilterExpression>() {
            @Override
            public FilterExpression get() {
                String tenant = currentTenant.get();
                return tenant == null ? null : FilterExpression.eq("tenant", tenant);
            }
        };

        final List<RagChunk> allSearchChunks = Arrays.asList(
                chunkStore.listByDocument("shared-kb", "doc-tenant-a").get(0),
                chunkStore.listByDocument("shared-kb", "doc-tenant-b").get(0)
        );
        RagService aclAwareRagService = new RagService() {
            @Override
            public RagResult search(RagQuery query) {
                StringBuilder ctx = new StringBuilder();
                for (RagChunk chunk : allSearchChunks) {
                    if (FilterEvaluator.matches(chunk.getMetadata(), query.getFilterExpression(), query.getFilter())) {
                        if (ctx.length() > 0) {
                            ctx.append('\n');
                        }
                        ctx.append(chunk.getContent());
                    }
                }
                return RagResult.builder()
                        .query(query.getQuery())
                        .context(ctx.toString())
                        .build();
            }
        };

        // Single shared RagToolset built ONCE with static env=prod-cluster-acl + dynamic ThreadLocal tenant ACL
        final RagToolset sharedToolset = RagToolset.builder(aclAwareRagService)
                .dataset("shared-kb")
                .embeddingModel("embed-v1")
                .filterExpression(FilterExpression.eq("env", "prod-cluster-acl"))
                .filterExpressionSupplier(tenantFilterSupplier)
                .documentChunkStore(chunkStore)
                .build();

        // Tool schema must stay free of any tenant or filter leakage
        String schemaJson = AgentJson.toJson(sharedToolset.tools());
        Assert.assertFalse(schemaJson.contains("tenant"));
        Assert.assertFalse(schemaJson.contains("prod-cluster-acl"));
        Assert.assertFalse(schemaJson.contains("filter"));

        final TraceableToolExecutor sharedExecutor = sharedToolset.executor();

        // 1) Sequential isolation on the same singleton toolset
        try {
            currentTenant.set("tenant-a");
            String searchA = sharedExecutor.execute(AgentToolCall.builder()
                    .name("knowledge_search")
                    .arguments("{\"query\":\"policy\"}")
                    .build());
            Assert.assertTrue(searchA.contains("TENANT-A SECRET BUDGET 900K"));
            Assert.assertFalse(searchA.contains("TENANT-B"));

            String readOwnA = sharedExecutor.execute(AgentToolCall.builder()
                    .name("knowledge_read_more")
                    .arguments("{\"document_id\":\"doc-tenant-a\",\"page_number\":1}")
                    .build());
            Assert.assertTrue(readOwnA.contains("TENANT-A SECRET BUDGET 900K"));

            String readOtherA = sharedExecutor.execute(AgentToolCall.builder()
                    .name("knowledge_read_more")
                    .arguments("{\"document_id\":\"doc-tenant-b\",\"page_number\":1}")
                    .build());
            Assert.assertTrue(readOtherA.contains("Access denied"));
            Assert.assertFalse(readOtherA.contains("TENANT-B"));

            // Switch to Tenant B on the EXACT SAME RagToolset & executor
            currentTenant.set("tenant-b");
            String searchB = sharedExecutor.execute(AgentToolCall.builder()
                    .name("knowledge_search")
                    .arguments("{\"query\":\"policy\"}")
                    .build());
            Assert.assertTrue(searchB.contains("TENANT-B SECRET SALARY BAND"));
            Assert.assertFalse(searchB.contains("TENANT-A"));

            String readDeniedB = sharedExecutor.execute(AgentToolCall.builder()
                    .name("knowledge_read_more")
                    .arguments("{\"document_id\":\"doc-tenant-a\",\"page_number\":1}")
                    .build());
            Assert.assertTrue(readDeniedB.contains("Access denied"));
            Assert.assertFalse(readDeniedB.contains("TENANT-A"));
            RagToolset.ReadMoreTrace deniedTrace = (RagToolset.ReadMoreTrace) sharedExecutor.lastTrace();
            Assert.assertEquals(0, deniedTrace.getReturnedChunkCount());
            Assert.assertEquals(1, deniedTrace.getFilteredOutCount());

            String readOwnB = sharedExecutor.execute(AgentToolCall.builder()
                    .name("knowledge_read_more")
                    .arguments("{\"document_id\":\"doc-tenant-b\",\"page_number\":1}")
                    .build());
            Assert.assertTrue(readOwnB.contains("TENANT-B SECRET SALARY BAND"));
        } finally {
            currentTenant.remove();
        }

        // 2) Concurrent isolation across two threads hitting the same singleton executor
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            final CountDownLatch ready = new CountDownLatch(2);
            final CountDownLatch go = new CountDownLatch(1);
            Future<String> futureA = pool.submit(new Callable<String>() {
                @Override
                public String call() throws Exception {
                    currentTenant.set("tenant-a");
                    try {
                        ready.countDown();
                        go.await(5, TimeUnit.SECONDS);
                        String search = sharedExecutor.execute(AgentToolCall.builder()
                                .name("knowledge_search")
                                .arguments("{\"query\":\"policy\"}")
                                .build());
                        String denied = sharedExecutor.execute(AgentToolCall.builder()
                                .name("knowledge_read_more")
                                .arguments("{\"document_id\":\"doc-tenant-b\",\"page_number\":1}")
                                .build());
                        return search + "||" + denied;
                    } finally {
                        currentTenant.remove();
                    }
                }
            });
            Future<String> futureB = pool.submit(new Callable<String>() {
                @Override
                public String call() throws Exception {
                    currentTenant.set("tenant-b");
                    try {
                        ready.countDown();
                        go.await(5, TimeUnit.SECONDS);
                        String search = sharedExecutor.execute(AgentToolCall.builder()
                                .name("knowledge_search")
                                .arguments("{\"query\":\"policy\"}")
                                .build());
                        String denied = sharedExecutor.execute(AgentToolCall.builder()
                                .name("knowledge_read_more")
                                .arguments("{\"document_id\":\"doc-tenant-a\",\"page_number\":1}")
                                .build());
                        return search + "||" + denied;
                    } finally {
                        currentTenant.remove();
                    }
                }
            });
            Assert.assertTrue(ready.await(5, TimeUnit.SECONDS));
            go.countDown();
            String resA = futureA.get(5, TimeUnit.SECONDS);
            String resB = futureB.get(5, TimeUnit.SECONDS);

            Assert.assertTrue(resA.contains("TENANT-A SECRET BUDGET 900K"));
            Assert.assertTrue(resA.contains("Access denied"));
            Assert.assertFalse(resA.contains("TENANT-B"));

            Assert.assertTrue(resB.contains("TENANT-B SECRET SALARY BAND"));
            Assert.assertTrue(resB.contains("Access denied"));
            Assert.assertFalse(resB.contains("TENANT-A"));
        } finally {
            pool.shutdownNow();
        }

        // 3) Inheriting filterExpressionSupplier from an explicitly supplied custom RagTool
        RagTool customRagTool = RagTool.builder(aclAwareRagService)
                .dataset("shared-kb")
                .embeddingModel("embed-v1")
                .filterExpression(FilterExpression.eq("env", "prod-cluster-acl"))
                .filterExpressionSupplier(tenantFilterSupplier)
                .build();
        Assert.assertSame(tenantFilterSupplier, customRagTool.getFilterExpressionSupplier());

        RagToolset inheritedToolset = RagToolset.builder()
                .ragTool(customRagTool)
                .documentChunkStore(chunkStore)
                .build();
        TraceableToolExecutor inheritedExec = inheritedToolset.executor();
        try {
            currentTenant.set("tenant-b");
            String inheritedDenied = inheritedExec.execute(AgentToolCall.builder()
                    .name("knowledge_read_more")
                    .arguments("{\"document_id\":\"doc-tenant-a\",\"page_number\":1}")
                    .build());
            Assert.assertTrue(inheritedDenied.contains("Access denied"));
            Assert.assertFalse(inheritedDenied.contains("TENANT-A"));

            String inheritedAllowed = inheritedExec.execute(AgentToolCall.builder()
                    .name("knowledge_read_more")
                    .arguments("{\"document_id\":\"doc-tenant-b\",\"page_number\":1}")
                    .build());
            Assert.assertTrue(inheritedAllowed.contains("TENANT-B SECRET SALARY BAND"));
        } finally {
            currentTenant.remove();
        }
    }

    @Test
    public void ragPreRetrievalHookResolvesDynamicAclViaContextResolverAndSupplierWithoutMutatingSystemPrompt() throws Exception {
        final List<RagQuery> capturedQueries = new ArrayList<RagQuery>();
        RagService recordingRagService = new RagService() {
            @Override
            public RagResult search(RagQuery query) {
                capturedQueries.add(query);
                return RagResult.builder()
                        .query(query.getQuery())
                        .context("[S1] policy.pdf / p.1\nScoped answer for query.")
                        .confidenceStatus(RagConfidenceStatus.SUFFICIENT)
                        .build();
            }
        };

        final ThreadLocal<String> currentRole = new ThreadLocal<String>();
        RagPreRetrievalHook hook = RagPreRetrievalHook.builder(recordingRagService)
                .dataset("corp-kb")
                .embeddingModel("embed-v1")
                .filterExpression(FilterExpression.eq("env", "prod"))
                .filterExpressionSupplier(new Supplier<FilterExpression>() {
                    @Override
                    public FilterExpression get() {
                        String role = currentRole.get();
                        return role == null ? null : FilterExpression.containsAny("allowedRoles", Collections.singletonList(role));
                    }
                })
                .contextFilterResolver(new Function<AgentContext, FilterExpression>() {
                    @Override
                    public FilterExpression apply(AgentContext context) {
                        if (context == null || context.getUser() == null) {
                            return null;
                        }
                        return FilterExpression.eq("tenant", context.getUser());
                    }
                })
                .build();

        // 1) Direct beforePrompt verification with both contextFilterResolver & filterExpressionSupplier
        try {
            currentRole.set("finance");
            PromptDecision decision = hook.beforePrompt(
                    "What is the reimbursement limit?",
                    AgentContext.builder().user("tenant-a").build());
            Assert.assertEquals(PromptDecision.Type.MODIFY, decision.getType());
            Assert.assertTrue(decision.getModifiedInput().contains("<retrieved_context>"));
            Assert.assertEquals(1, capturedQueries.size());

            FilterExpression effective = capturedQueries.get(0).getFilterExpression();
            Assert.assertNotNull(effective);

            Map<String, Object> matchingMeta = new LinkedHashMap<String, Object>();
            matchingMeta.put("env", "prod");
            matchingMeta.put("tenant", "tenant-a");
            matchingMeta.put("allowedRoles", Arrays.asList("finance", "admin"));
            Assert.assertTrue(FilterEvaluator.matches(matchingMeta, effective));

            Map<String, Object> wrongTenantMeta = new LinkedHashMap<String, Object>(matchingMeta);
            wrongTenantMeta.put("tenant", "tenant-b");
            Assert.assertFalse(FilterEvaluator.matches(wrongTenantMeta, effective));

            Map<String, Object> wrongRoleMeta = new LinkedHashMap<String, Object>(matchingMeta);
            wrongRoleMeta.put("allowedRoles", Collections.singletonList("hr"));
            Assert.assertFalse(FilterEvaluator.matches(wrongRoleMeta, effective));

            Map<String, Object> wrongEnvMeta = new LinkedHashMap<String, Object>(matchingMeta);
            wrongEnvMeta.put("env", "staging");
            Assert.assertFalse(FilterEvaluator.matches(wrongEnvMeta, effective));
        } finally {
            currentRole.remove();
        }

        // 2) End-to-end inside Agents.react(): dynamic per-request ACL without mutating System Prompt
        capturedQueries.clear();
        final String staticSystemPrompt = "You are a multi-tenant enterprise assistant. Never leak cross-tenant data.";
        final List<AgentPrompt> seenPrompts = new ArrayList<AgentPrompt>();
        AgentModelClient recordingModel = new AgentModelClient() {
            @Override
            public AgentModelResult create(AgentPrompt prompt) {
                seenPrompts.add(prompt);
                return AgentModelResult.builder().outputText("OK [S1]").build();
            }

            @Override
            public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener listener) {
                return create(prompt);
            }
        };

        Agent agentTenantA = Agents.react()
                .modelClient(recordingModel)
                .model("deepseek-chat")
                .systemPrompt(staticSystemPrompt)
                .user("tenant-a")
                .promptInterceptor(hook)
                .build();
        Agent agentTenantB = Agents.react()
                .modelClient(recordingModel)
                .model("deepseek-chat")
                .systemPrompt(staticSystemPrompt)
                .user("tenant-b")
                .promptInterceptor(hook)
                .build();

        try {
            currentRole.set("finance");
            agentTenantA.newSession().run("Q1 for A");

            currentRole.set("hr");
            agentTenantB.newSession().run("Q2 for B");
        } finally {
            currentRole.remove();
        }

        Assert.assertEquals(2, capturedQueries.size());
        Assert.assertEquals(2, seenPrompts.size());

        // System Prompt must stay byte-identical and clean of retrieved context or tenant filters
        Assert.assertEquals(seenPrompts.get(0).getSystemPrompt(), seenPrompts.get(1).getSystemPrompt());
        Assert.assertTrue(seenPrompts.get(0).getSystemPrompt().startsWith(staticSystemPrompt));
        Assert.assertFalse(seenPrompts.get(0).getSystemPrompt().contains("<retrieved_context>"));
        Assert.assertFalse(seenPrompts.get(0).getSystemPrompt().contains("tenant-a"));
        Assert.assertFalse(seenPrompts.get(1).getSystemPrompt().contains("tenant-b"));

        // Verify distinct per-request ACLs were sent to RagService
        Map<String, Object> docA = new LinkedHashMap<String, Object>();
        docA.put("env", "prod");
        docA.put("tenant", "tenant-a");
        docA.put("allowedRoles", Collections.singletonList("finance"));

        Map<String, Object> docB = new LinkedHashMap<String, Object>();
        docB.put("env", "prod");
        docB.put("tenant", "tenant-b");
        docB.put("allowedRoles", Collections.singletonList("hr"));

        Assert.assertTrue(FilterEvaluator.matches(docA, capturedQueries.get(0).getFilterExpression()));
        Assert.assertFalse(FilterEvaluator.matches(docB, capturedQueries.get(0).getFilterExpression()));

        Assert.assertTrue(FilterEvaluator.matches(docB, capturedQueries.get(1).getFilterExpression()));
        Assert.assertFalse(FilterEvaluator.matches(docA, capturedQueries.get(1).getFilterExpression()));
    }

    @Test
    public void ragToolsetEnforcesAclOnInspectImageAndCombinesFiltersConsistentlyWithPreBuiltRagTool() throws Exception {
        InMemoryDocumentChunkStore chunkStore = new InMemoryDocumentChunkStore();
        chunkStore.save("kb-acl", Arrays.asList(
                RagChunk.builder()
                        .chunkId("doc-ok#0")
                        .documentId("doc-ok")
                        .content("Tenant A prod chart")
                        .metadata(mapOf("tenant", "tenant-a", "env", "prod"))
                        .build(),
                RagChunk.builder()
                        .chunkId("doc-staging#0")
                        .documentId("doc-staging")
                        .content("Tenant A staging secret")
                        .metadata(mapOf("tenant", "tenant-a", "env", "staging"))
                        .build(),
                RagChunk.builder()
                        .chunkId("doc-other#0")
                        .documentId("doc-other")
                        .content("Tenant B prod secret")
                        .metadata(mapOf("tenant", "tenant-b", "env", "prod"))
                        .build()
        ));

        InMemoryMediaAssetStore mediaStore = new InMemoryMediaAssetStore("/api/rag/assets/");
        mediaStore.save(MediaAsset.builder()
                .assetId("img-ok")
                .dataset("kb-acl")
                .documentId("doc-ok")
                .mimeType("image/png")
                .bytes("OK".getBytes(StandardCharsets.UTF_8))
                .build());
        mediaStore.save(MediaAsset.builder()
                .assetId("img-staging")
                .dataset("kb-acl")
                .documentId("doc-staging")
                .mimeType("image/png")
                .bytes("STG".getBytes(StandardCharsets.UTF_8))
                .build());
        mediaStore.save(MediaAsset.builder()
                .assetId("img-other")
                .dataset("kb-acl")
                .documentId("doc-other")
                .mimeType("image/png")
                .bytes("OTHER".getBytes(StandardCharsets.UTF_8))
                .build());

        StubRagService ragService = new StubRagService(RagResult.builder().context("ok").build());
        StubVisionChatService visionChat = new StubVisionChatService("Visible chart details");

        RagTool preBuiltRagTool = RagTool.builder(ragService)
                .dataset("kb-acl")
                .embeddingModel("embed-v1")
                .filterExpression(FilterExpression.eq("tenant", "tenant-a"))
                .build();

        VisionInspectTool preBuiltVisionTool = VisionInspectTool.builder(visionChat)
                .visionModel("qwen-vl-max")
                .mediaAssetStore(mediaStore)
                .build();

        // Combine pre-built RagTool (tenant=tenant-a) + builder filter (env=prod) + pre-built VisionInspectTool
        RagToolset toolset = RagToolset.builder()
                .ragTool(preBuiltRagTool)
                .filterExpression(FilterExpression.eq("env", "prod"))
                .documentChunkStore(chunkStore)
                .visionInspectTool(preBuiltVisionTool)
                .build();

        // 1. knowledge_search MUST enforce AND(tenant=tenant-a, env=prod)
        toolset.executor().execute(AgentToolCall.builder()
                .name("knowledge_search")
                .arguments("{\"query\":\"chart\"}")
                .build());
        FilterExpression searchFilter = ragService.lastQuery.getFilterExpression();
        Assert.assertNotNull(searchFilter);
        Assert.assertTrue(FilterEvaluator.matches(mapOf("tenant", "tenant-a", "env", "prod"), searchFilter));
        Assert.assertFalse("Builder filter env=prod must not be ignored on pre-built RagTool",
                FilterEvaluator.matches(mapOf("tenant", "tenant-a", "env", "staging"), searchFilter));
        Assert.assertFalse("Pre-built RagTool filter tenant=tenant-a must not be lost",
                FilterEvaluator.matches(mapOf("tenant", "tenant-b", "env", "prod"), searchFilter));

        // 2. knowledge_read_more MUST enforce AND(tenant=tenant-a, env=prod)
        String readOk = toolset.executor().execute(AgentToolCall.builder()
                .name("knowledge_read_more")
                .arguments("{\"document_id\":\"doc-ok\"}")
                .build());
        Assert.assertTrue(readOk.contains("Tenant A prod chart"));

        String readStaging = toolset.executor().execute(AgentToolCall.builder()
                .name("knowledge_read_more")
                .arguments("{\"document_id\":\"doc-staging\"}")
                .build());
        Assert.assertTrue(readStaging.contains("Access denied"));

        String readOther = toolset.executor().execute(AgentToolCall.builder()
                .name("knowledge_read_more")
                .arguments("{\"document_id\":\"doc-other\"}")
                .build());
        Assert.assertTrue(readOther.contains("Access denied"));

        // 3. inspect_image MUST enforce AND(tenant=tenant-a, env=prod) even on pre-built VisionInspectTool
        String inspectOther = toolset.executor().execute(AgentToolCall.builder()
                .name("inspect_image")
                .arguments("{\"asset_id\":\"img-other\",\"question\":\"Describe\"}")
                .build());
        Assert.assertTrue(inspectOther.contains("Access denied"));
        Assert.assertNull("VLM must NOT be called for cross-tenant asset", visionChat.lastCompletion);

        String inspectStaging = toolset.executor().execute(AgentToolCall.builder()
                .name("inspect_image")
                .arguments("{\"asset_id\":\"img-staging\",\"question\":\"Describe\"}")
                .build());
        Assert.assertTrue(inspectStaging.contains("Access denied"));
        Assert.assertNull("VLM must NOT be called for staging asset", visionChat.lastCompletion);

        String inspectOk = toolset.executor().execute(AgentToolCall.builder()
                .name("inspect_image")
                .arguments("{\"asset_id\":\"img-ok\",\"question\":\"Describe\"}")
                .build());
        Assert.assertEquals("Visible chart details", inspectOk);
        Assert.assertNotNull(visionChat.lastCompletion);
    }

    @Test
    public void inMemoryTabularDataSourceHandlesMixedNumericAndStringColumnsWithTotalOrderWithoutTimSortCrash() {
        StringBuilder csv = new StringBuilder("id,metric\n");
        String[] pattern = new String[]{"10", "15x", "2", "N/A", "100", "-", "3.5", "0"};
        for (int i = 0; i < 64; i++) {
            csv.append("row-").append(i).append(',').append(pattern[i % pattern.length]).append('\n');
        }

        InMemoryTabularDataSource ds = new InMemoryTabularDataSource().registerCsv("mixed", csv.toString());

        // Sorting 64 rows (>= 32 triggers TimSort) MUST NOT throw IllegalArgumentException
        TabularDataSource.TabularQueryResult sorted = ds.query(TabularDataSource.TabularQuery.builder()
                .table("mixed")
                .sortBy("metric")
                .build());
        Assert.assertEquals(64, sorted.getRows().size());
        // Numeric values are strictly ordered before non-numeric strings: 0, 2, 3.5, 10, 100, then "-", "15x", "N/A"
        Assert.assertEquals("0", String.valueOf(sorted.getRows().get(0).get("metric")));
        Assert.assertEquals("N/A", String.valueOf(sorted.getRows().get(63).get("metric")));

        // Range filter metric > 5 must match only numeric rows > 5 (10 and 100), NOT "N/A" or "15x"
        TabularDataSource.TabularQueryResult gt5 = ds.query(TabularDataSource.TabularQuery.builder()
                .table("mixed")
                .filters(Collections.singletonList(TabularDataSource.FilterCondition.builder()
                        .column("metric")
                        .op("gt")
                        .value(Integer.valueOf(5))
                        .build()))
                .build());
        Assert.assertEquals(16, gt5.getRows().size());
        for (Map<String, Object> row : gt5.getRows()) {
            String v = String.valueOf(row.get("metric"));
            Assert.assertTrue("Expected numeric value 10 or 100 but got " + v, "10".equals(v) || "100".equals(v));
        }

        // min / max must be order-independent across permutations
        InMemoryTabularDataSource ds1 = new InMemoryTabularDataSource()
                .registerCsv("p1", "v\n10\n15x\n2\n");
        InMemoryTabularDataSource ds2 = new InMemoryTabularDataSource()
                .registerCsv("p2", "v\n2\n10\n15x\n");
        TabularDataSource.TabularQueryResult agg1 = ds1.query(TabularDataSource.TabularQuery.builder()
                .table("p1")
                .aggregations(Arrays.asList(
                        TabularDataSource.AggregationSpec.builder().op("min").column("v").alias("mn").build(),
                        TabularDataSource.AggregationSpec.builder().op("max").column("v").alias("mx").build()))
                .build());
        TabularDataSource.TabularQueryResult agg2 = ds2.query(TabularDataSource.TabularQuery.builder()
                .table("p2")
                .aggregations(Arrays.asList(
                        TabularDataSource.AggregationSpec.builder().op("min").column("v").alias("mn").build(),
                        TabularDataSource.AggregationSpec.builder().op("max").column("v").alias("mx").build()))
                .build());
        Assert.assertEquals(agg1.getRows().get(0).get("mn"), agg2.getRows().get(0).get("mn"));
        Assert.assertEquals(agg1.getRows().get(0).get("mx"), agg2.getRows().get(0).get("mx"));
    }

    @Test
    public void ragToolAndPreRetrievalHookSupportNullEmbeddingPreserveMultimodalAndEnforceTabularAcl() throws Exception {
        // 1. RagTool & RagPreRetrievalHook allow null/blank embeddingModel (pure BM25 mode)
        StubRagService ragService = new StubRagService(RagResult.builder()
                .query("inspect schematic")
                .context("[S1] Schematic note: Pin 4 is 24V DC.")
                .confidenceStatus(RagConfidenceStatus.SUFFICIENT)
                .build());
        RagTool bm25Tool = RagTool.builder(ragService)
                .dataset("bm25-kb")
                .build();
        String toolOut = bm25Tool.traceableExecutor().execute(AgentToolCall.builder()
                .name("knowledge_search")
                .arguments("{\"query\":\"Pin 4 voltage\"}")
                .build());
        Assert.assertTrue(toolOut.contains("Pin 4 is 24V DC."));
        Assert.assertNull(ragService.lastQuery.getEmbeddingModel());

        // 2. RagPreRetrievalHook.enrichPrompt preserves multimodal image/file parts while appending <retrieved_context>
        RagPreRetrievalHook hook = RagPreRetrievalHook.builder(ragService)
                .dataset("bm25-kb")
                .build();
        Map<String, Object> imagePart = new LinkedHashMap<String, Object>();
        imagePart.put("type", "input_image");
        imagePart.put("image_url", "data:image/png;base64,AAAA");
        Map<String, Object> filePart = new LinkedHashMap<String, Object>();
        filePart.put("type", "input_file");
        filePart.put("filename", "board.pdf");
        Map<String, Object> multimodalUserMsg = new LinkedHashMap<String, Object>();
        multimodalUserMsg.put("type", "message");
        multimodalUserMsg.put("role", "user");
        multimodalUserMsg.put("content", Arrays.<Object>asList(
                AgentInputItem.inputText("Check Pin 4 in this diagram"),
                imagePart,
                filePart));
        AgentPrompt multimodalPrompt = AgentPrompt.builder()
                .model("gpt-4o")
                .systemPrompt("Static system prompt")
                .items(Collections.<Object>singletonList(multimodalUserMsg))
                .build();

        RagPreRetrievalHook.EnrichedPromptResult enriched = hook.enrichPrompt(multimodalPrompt);
        Assert.assertEquals("Static system prompt", enriched.getPrompt().getSystemPrompt());
        @SuppressWarnings("unchecked")
        Map<String, Object> enrichedItem = (Map<String, Object>) enriched.getPrompt().getItems().get(0);
        @SuppressWarnings("unchecked")
        List<Object> parts = (List<Object>) enrichedItem.get("content");
        Assert.assertEquals("Original 3 parts + appended retrieved_context text part", 4, parts.size());
        String enrichedJson = AgentJson.toJson(parts);
        Assert.assertTrue("Image part must be preserved", enrichedJson.contains("data:image/png;base64,AAAA"));
        Assert.assertTrue("File part must be preserved", enrichedJson.contains("board.pdf"));
        Assert.assertTrue("Retrieved context must be appended", enrichedJson.contains("<retrieved_context>"));
        Assert.assertTrue(enrichedJson.contains("Pin 4 is 24V DC."));
        Assert.assertNull(ragService.lastQuery.getEmbeddingModel());

        // 3. RagPreRetrievalHook.beforePrompt degrades gracefully when retrieval throws
        RagService throwingService = new RagService() {
            @Override
            public RagResult search(RagQuery query) {
                throw new RuntimeException("retrieval backend down");
            }
        };
        RagPreRetrievalHook failingHook = RagPreRetrievalHook.builder(throwingService).dataset("bm25-kb").build();
        PromptDecision decision = failingHook.beforePrompt("What is Pin 4?", null);
        Assert.assertNotNull(decision);
        Assert.assertEquals(PromptDecision.Type.ALLOW, decision.getType());
        Assert.assertNull(failingHook.lastResult());

        // 4. RagToolset propagates static + dynamic ACL FilterExpression into TabularQueryTool
        InMemoryTabularDataSource tabular = new InMemoryTabularDataSource()
                .registerCsv("alpha_sales", "region,revenue\nAPAC,100\n")
                .registerCsv("beta_sales", "region,revenue\nEMEA,999\n");
        tabular.setTableMetadata("alpha_sales", mapOf("env", "prod", "tenant", "tenant-a"));
        tabular.setTableMetadata("beta_sales", mapOf("env", "prod", "tenant", "tenant-b"));

        final ThreadLocal<String> currentTenant = new ThreadLocal<String>();
        RagToolset aclToolset = RagToolset.builder(ragService)
                .dataset("bm25-kb")
                .filterExpression(FilterExpression.eq("env", "prod"))
                .filterExpressionSupplier(new Supplier<FilterExpression>() {
                    @Override
                    public FilterExpression get() {
                        String t = currentTenant.get();
                        return t == null ? null : FilterExpression.eq("tenant", t);
                    }
                })
                .tabularDataSource(tabular)
                .build();
        TraceableToolExecutor exec = aclToolset.executor();
        try {
            currentTenant.set("tenant-a");
            String listA = exec.execute(AgentToolCall.builder()
                    .name("tabular_query")
                    .arguments("{\"action\":\"list_tables\"}")
                    .build());
            Assert.assertTrue(listA.contains("alpha_sales"));
            Assert.assertFalse("Unauthorized table must be hidden from list_tables", listA.contains("beta_sales"));

            String schemaDenied = exec.execute(AgentToolCall.builder()
                    .name("tabular_query")
                    .arguments("{\"action\":\"get_schema\",\"table\":\"beta_sales\"}")
                    .build());
            Assert.assertTrue(schemaDenied.contains("Access denied"));

            String queryDenied = exec.execute(AgentToolCall.builder()
                    .name("tabular_query")
                    .arguments("{\"action\":\"query\",\"table\":\"beta_sales\"}")
                    .build());
            Assert.assertTrue(queryDenied.contains("Access denied"));
            Assert.assertFalse(queryDenied.contains("999"));

            String queryAllowed = exec.execute(AgentToolCall.builder()
                    .name("tabular_query")
                    .arguments("{\"action\":\"query\",\"table\":\"alpha_sales\"}")
                    .build());
            Assert.assertTrue(queryAllowed.contains("100"));

            // Switch tenant dynamically on the same RagToolset instance
            currentTenant.set("tenant-b");
            String queryB = exec.execute(AgentToolCall.builder()
                    .name("tabular_query")
                    .arguments("{\"action\":\"query\",\"table\":\"beta_sales\"}")
                    .build());
            Assert.assertTrue(queryB.contains("999"));
        } finally {
            currentTenant.remove();
        }
    }

    private static Map<String, Object> mapOf(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        return m;
    }

    private static final class StubRagService implements RagService {
        RagResult resultToReturn;
        RagQuery lastQuery;

        StubRagService(RagResult resultToReturn) {
            this.resultToReturn = resultToReturn;
        }

        @Override
        public RagResult search(RagQuery query) {
            this.lastQuery = query;
            return resultToReturn;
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
            ChatMessage msg = ChatMessage.withAssistant(answer);
            Choice choice = new Choice();
            choice.setIndex(0);
            choice.setMessage(msg);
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

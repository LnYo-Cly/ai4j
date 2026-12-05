package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.rpc.DocumentParserService;
import io.github.lnyocly.ai4j.listener.SseListener;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletion;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletionResponse;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatMessage;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.Choice;
import io.github.lnyocly.ai4j.rag.RagPipelineProfile;
import io.github.lnyocly.ai4j.rag.RagQueryVariant;
import io.github.lnyocly.ai4j.rag.RagQueryVariantType;
import io.github.lnyocly.ai4j.service.IChatService;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Unit &amp; integration tests for Slice 2 Knowledge Wiki runtime:
 * Obsidian Vault detection, {@code .obsidian}/{@code .trash} exclusion, BM25F alias ranking boost,
 * zero-LLM structural {@code INDEX.md}, cost estimation, incremental SHA-256 LLM compilation with
 * SSE progress &amp; cooperative cancellation, {@code humanEdited=true} non-overwrite protection,
 * {@code LEXICAL_EXPANSION} query planner wiring, and V3 REST/SSE routes.
 */
public class KnowledgeWikiServiceTest {

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void testObsidianVaultDetectionExclusionBm25fAliasBoostAndStructuralIndex() throws Exception {
        Path kbHome = temp.newFolder("kb-vault-home").toPath();
        Path workspace = temp.newFolder("ws-vault").toPath();
        Path vaultDir = temp.newFolder("my-obsidian-vault").toPath();

        // Populate .obsidian/ and .trash/ (MUST be detected as vault & ignored during sync)
        Files.createDirectories(vaultDir.resolve(".obsidian"));
        Files.write(vaultDir.resolve(".obsidian").resolve("workspace.json"),
                "{\"secretPluginSetting\":\"DO_NOT_INDEX_OBSIDIAN\"}".getBytes(StandardCharsets.UTF_8));
        Files.createDirectories(vaultDir.resolve(".trash"));
        Files.write(vaultDir.resolve(".trash").resolve("deleted-note.md"),
                "# Trashed Note\n\nDO_NOT_INDEX_TRASH".getBytes(StandardCharsets.UTF_8));

        // Populate real Obsidian notes with YAML frontmatter aliases, tags, and [[wikilinks]]
        Files.write(vaultDir.resolve("auth-gateway.md"), (
                "---\n"
                        + "title: OAuth2 Gateway Architecture\n"
                        + "aliases: [AuthZ Proxy, Token Broker]\n"
                        + "tags: [security, gateway]\n"
                        + "---\n\n"
                        + "# OAuth2 Gateway Architecture\n\n"
                        + "## Token Exchange Flow\n"
                        + "Handles JWT minting and delegates session revocation to [[rate-limiter]].\n"
        ).getBytes(StandardCharsets.UTF_8));

        Files.write(vaultDir.resolve("rate-limiter.md"), (
                "---\n"
                        + "title: Rate Limiter Policy\n"
                        + "tags: [resilience]\n"
                        + "---\n\n"
                        + "# Rate Limiter Policy\n\n"
                        + "The token broker occasionally calls this service for sliding window quota checks.\n"
        ).getBytes(StandardCharsets.UTF_8));

        KnowledgeStorageContext storage = new KnowledgeStorageContext(kbHome, workspace);
        try (KnowledgeBaseService kb = new KnowledgeBaseService(
                storage, new DocumentParserService(workspace), Collections.<String, String>emptyMap())) {
            KnowledgeBaseService.CreateDatasetRequest req = new KnowledgeBaseService.CreateDatasetRequest();
            req.name = "Engineering Vault";
            req.scope = KnowledgeDatasetModels.DatasetScope.PERSONAL;
            req.linkedFolderPath = vaultDir.toString();
            KnowledgeDatasetModels.DatasetView created = kb.createDataset(req);

            assertTrue("Vault with .obsidian/ must be auto-detected", created.obsidianVault);

            Map<String, Object> syncOut = kb.syncLinkedFolder(created.id, null);
            assertEquals(Integer.valueOf(2), syncOut.get("indexedCount"));
            assertEquals(Boolean.TRUE, syncOut.get("obsidianVault"));

            // Negative control: .obsidian/ and .trash/ MUST NOT be indexed
            KnowledgeDatasetModels.SearchRequest obsSearch = new KnowledgeDatasetModels.SearchRequest();
            obsSearch.query = "DO_NOT_INDEX_OBSIDIAN DO_NOT_INDEX_TRASH";
            obsSearch.datasetIds = Collections.singletonList(created.id);
            KnowledgeDatasetModels.SearchResponse obsRes = kb.search(obsSearch);
            assertTrue("Files under .obsidian/ and .trash/ must be excluded", obsRes.hits.isEmpty());

            // BM25F alias boost: query matching alias "Token Broker" ranks auth-gateway.md #1
            KnowledgeDatasetModels.SearchRequest aliasSearch = new KnowledgeDatasetModels.SearchRequest();
            aliasSearch.query = "Token Broker";
            aliasSearch.datasetIds = Collections.singletonList(created.id);
            KnowledgeDatasetModels.SearchResponse aliasRes = kb.search(aliasSearch);
            assertFalse(aliasRes.hits.isEmpty());
            assertEquals("auth-gateway.md", aliasRes.hits.get(0).sourceName);

            // Zero-LLM structural INDEX.md + DatasetView V3 summary fields
            KnowledgeDatasetModels.DatasetView view = kb.getDataset(created.id);
            assertTrue(view.obsidianVault);
            assertTrue(view.hasWiki);
            assertEquals(1, view.wikiRevision);
            assertEquals(2, view.wikiPageCount);
            assertTrue(view.totalChars > 0L);
            assertEquals("DIRECT_CONTEXT", view.recommendedStrategy);
            assertNotNull(view.starterQuestions);
            assertFalse("Zero-cost starter questions should be generated from headings", view.starterQuestions.isEmpty());

            Map<String, Object> index = kb.getWikiService().getIndex(created.id);
            assertTrue(String.valueOf(index.get("indexMarkdown")).contains("OAuth2 Gateway Architecture"));
            assertTrue(String.valueOf(index.get("directContextDigest")).contains("JWT minting"));
        }
    }

    @Test
    public void testEstimateIncrementalCompileHumanEditProtectionCancellationAndDeleteCleanup() throws Exception {
        Path kbHome = temp.newFolder("kb-wiki-compile").toPath();
        Path workspace = temp.newFolder("ws-wiki-compile").toPath();
        KnowledgeStorageContext storage = new KnowledgeStorageContext(kbHome, workspace);

        final AtomicInteger llmCalls = new AtomicInteger(0);
        final List<String> modelsSeen = new ArrayList<String>();
        IChatService mockChat = new MockChatService() {
            @Override
            public ChatCompletionResponse chatCompletion(ChatCompletion req) {
                llmCalls.incrementAndGet();
                modelsSeen.add(req.getModel());
                String json = "{\"pages\":[{\"slug\":\"retry-policy\",\"title\":\"Retry Policy\","
                        + "\"aliases\":[\"Backoff\"],\"tags\":[\"ops\"],\"summary\":\"Circuit breaker & retry rules.\","
                        + "\"markdownBody\":\"## Overview\\n\\nCompiled rule: retry 3 times with backoff [S1]. See [[sla-guide]].\","
                        + "\"outboundLinks\":[\"sla-guide\"],\"sourceDocIds\":[\"doc-1\"],"
                        + "\"conflicts\":[\"Draft mentions 60s cooldown vs 30s in production.\"]}]}";
                return wrapChatResponse(req.getModel(), json);
            }
        };

        try (KnowledgeBaseService kb = new KnowledgeBaseService(
                storage, new DocumentParserService(workspace), Collections.<String, String>emptyMap())) {
            kb.setChatServiceOverride(mockChat, "gpt-4o-mini");

            // Also verify ragModels.wikiCompilerModel override is honored
            Map<String, Object> ragSec = RagModelsConfig.createDefaultSectionMap();
            ragSec.put("wikiCompilerModel", "qwen-turbo-wiki");
            kb.updateRagModelsConfig(ragSec);

            KnowledgeBaseService.CreateDatasetRequest createReq = new KnowledgeBaseService.CreateDatasetRequest();
            createReq.id = "ops-kb";
            createReq.name = "Ops Wiki";
            createReq.scope = KnowledgeDatasetModels.DatasetScope.PERSONAL;
            KnowledgeDatasetModels.DatasetView ds = kb.createDataset(createReq);

            kb.upsertInlineNote(ds.id, "doc-1", "Retry Guide",
                    "# Retry Guide\n\nCircuit breaker opens after 5 consecutive timeouts and cools down for 30 seconds.", null);

            // 1. Cost estimate before LLM compile
            Map<String, Object> est1 = kb.getWikiService().estimateCompile(ds.id, true);
            assertEquals(Integer.valueOf(1), est1.get("docsToProcess"));
            assertEquals(Integer.valueOf(0), est1.get("docsSkipped"));
            assertEquals("qwen-turbo-wiki", est1.get("compilerModel"));
            assertEquals(Boolean.TRUE, est1.get("llmAvailable"));

            // 2. First incremental LLM compile -> invokes mock LLM with wikiCompilerModel & emits progress
            final List<Map<String, Object>> progressEvents = new ArrayList<Map<String, Object>>();
            Map<String, Object> compiled1 = kb.getWikiService().compile(
                    ds.id, true, "en", progressEvents::add, new AtomicBoolean(false));
            assertEquals(1, llmCalls.get());
            assertEquals("qwen-turbo-wiki", modelsSeen.get(0));
            assertEquals(Boolean.FALSE, compiled1.get("cancelled"));
            assertFalse(progressEvents.isEmpty());
            int revAfterCompile1 = ((Number) compiled1.get("wikiRevision")).intValue();
            assertTrue(revAfterCompile1 >= 2);

            // 3. Second incremental compile with unchanged sources -> ZERO LLM calls!
            Map<String, Object> est2 = kb.getWikiService().estimateCompile(ds.id, true);
            assertEquals(Integer.valueOf(0), est2.get("docsToProcess"));
            assertEquals(Integer.valueOf(1), est2.get("docsSkipped"));

            Map<String, Object> compiled2 = kb.getWikiService().compile(
                    ds.id, true, "en", null, new AtomicBoolean(false));
            assertEquals("Unchanged sources must skip LLM calls", 1, llmCalls.get());
            assertEquals(Integer.valueOf(0), compiled2.get("processedDocCount"));
            assertEquals(Integer.valueOf(1), compiled2.get("skippedDocCount"));

            // 4. Direct human edit forces humanEdited=true and bumps wikiRevision
            Map<String, Object> editPayload = new LinkedHashMap<String, Object>();
            editPayload.put("title", "Retry Policy");
            editPayload.put("markdownBody", "## Human Curated Rules\n\nNever retry non-idempotent POST payments.");
            Map<String, Object> edited = kb.getWikiService().updatePage(ds.id, "retry-policy", editPayload);
            assertEquals(Boolean.TRUE, edited.get("humanEdited"));
            int revAfterEdit = ((Number) edited.get("wikiRevision")).intValue();
            assertTrue(revAfterEdit > revAfterCompile1);

            // 5. Full recompile (incremental=false) MUST preserve human-edited prose!
            Map<String, Object> recompiled = kb.getWikiService().compile(
                    ds.id, false, "en", null, new AtomicBoolean(false));
            assertEquals(2, llmCalls.get());
            assertEquals(Integer.valueOf(1), recompiled.get("preservedHumanPageCount"));

            Map<String, Object> afterRecompilePage = kb.getWikiService().getPage(ds.id, "retry-policy", true);
            assertEquals(Boolean.TRUE, afterRecompilePage.get("humanEdited"));
            String bodyAfter = String.valueOf(afterRecompilePage.get("markdownBody"));
            assertTrue("Human prose must be preserved untouched", bodyAfter.contains("Never retry non-idempotent POST payments."));

            // 6. Cooperative cancellation stops before invoking LLM
            AtomicBoolean alreadyCancelled = new AtomicBoolean(true);
            Map<String, Object> cancelledRes = kb.getWikiService().compile(
                    ds.id, false, "en", null, alreadyCancelled);
            assertEquals(Boolean.TRUE, cancelledRes.get("cancelled"));
            assertEquals("Cancelled compile must not call LLM", 2, llmCalls.get());

            // 7. Path traversal guard in KnowledgeWikiStore
            try {
                kb.getWikiService().getStore().resolvePageFile(ds.id, "../escape");
                fail("Expected path traversal slug to be rejected");
            } catch (IllegalArgumentException expected) {
                assertTrue(expected.getMessage().contains("Invalid wiki page slug"));
            }

            // 8. Delete dataset cleans up ~/.ai4j/knowledge/<id>/wiki/
            Path wikiDir = kb.getWikiService().getStore().resolveWikiDir(ds.id);
            assertTrue(Files.isDirectory(wikiDir));
            assertTrue(kb.deleteDataset(ds.id));
            assertFalse("Deleting dataset must remove wiki artifacts", Files.exists(wikiDir));
        }
    }

    @Test
    public void testLexicalExpansionActivatesOnDegradedBm25SearchAndV3HttpRoutes() throws Exception {
        Path kbHome = temp.newFolder("kb-v3-routes").toPath();
        Path workspace = temp.newFolder("ws-v3-routes").toPath();
        KnowledgeStorageContext storage = new KnowledgeStorageContext(kbHome, workspace);

        IChatService plannerAndWikiMock = new MockChatService() {
            @Override
            public ChatCompletionResponse chatCompletion(ChatCompletion req) {
                String userMsg = req.getMessages().get(req.getMessages().size() - 1).getContent().getText();
                if (userMsg != null && userMsg.contains("Original query:")) {
                    return wrapChatResponse(req.getModel(),
                            "{\"rewrite\":\"circuit breaker cooldown\",\"lexicalExpansions\":[\"熔断器 冷却时间\",\"circuit breaker timeout 30s\"]}");
                }
                return wrapChatResponse(req.getModel(),
                        "{\"pages\":[{\"slug\":\"breaker\",\"title\":\"Circuit Breaker\",\"summary\":\"30s cooldown\","
                                + "\"markdownBody\":\"Cooldown is 30s [S1].\",\"outboundLinks\":[],\"sourceDocIds\":[\"doc-cb\"]}]}");
            }
        };

        try (KnowledgeBaseService kb = new KnowledgeBaseService(
                storage, new DocumentParserService(workspace), Collections.<String, String>emptyMap())) {
            kb.setChatServiceOverride(plannerAndWikiMock, "gpt-4o-mini");

            KnowledgeBaseService.CreateDatasetRequest req = new KnowledgeBaseService.CreateDatasetRequest();
            req.id = "v3-http-ds";
            req.name = "V3 HTTP DS";
            req.scope = KnowledgeDatasetModels.DatasetScope.PERSONAL;
            req.preset = RagPipelineProfile.Preset.TECH_DOC; // enableQueryPlanner=true
            kb.createDataset(req);

            kb.upsertInlineNote("v3-http-ds", "doc-cb", "熔断器规范",
                    "# 熔断器规范\n\n服务熔断器触发后冷却时间为 30 秒，超时阈值 5 次。", null);

            // Search in English with zero Embedding configured -> degradedToLexical=true + LEXICAL_EXPANSION triggers!
            KnowledgeDatasetModels.SearchRequest sr = new KnowledgeDatasetModels.SearchRequest();
            sr.query = "resilience cooldown";
            sr.datasetIds = Collections.singletonList("v3-http-ds");
            sr.includeTrace = Boolean.TRUE;
            KnowledgeDatasetModels.SearchResponse searchRes = kb.search(sr);
            assertTrue(searchRes.degradedToLexical);
            assertNotNull(searchRes.trace);
            assertNotNull(searchRes.trace.getQueryPlan());
            boolean hasLexicalVariant = false;
            for (RagQueryVariant v : searchRes.trace.getQueryPlan().getVariants()) {
                if (v.getType() == RagQueryVariantType.LEXICAL_EXPANSION) {
                    hasLexicalVariant = true;
                    break;
                }
            }
            assertTrue("Degraded BM25F search with query planner must emit LEXICAL_EXPANSION variants", hasLexicalVariant);
            assertFalse("Bilingual lexical expansion should recall Chinese document", searchRes.hits.isEmpty());

            // Exercise KnowledgeHttpRoutes -> KnowledgeV3HttpRoutes SSE compile & JSON endpoints
            RecordingResponder sseResp = new RecordingResponder();
            assertTrue(KnowledgeHttpRoutes.handle("POST", "/knowledge/datasets/v3-http-ds/wiki/compile",
                    Collections.<String, String>emptyMap(), Collections.<String, String>emptyMap(),
                    CliJson.parseObjectOrNull("{\"incremental\":true}"), kb, null, sseResp));
            String sseText = sseResp.sseText();
            assertTrue("Expected SSE progress frame: " + sseText, sseText.contains("event: progress"));
            assertTrue("Expected SSE done frame: " + sseText, sseText.contains("event: done"));

            RecordingResponder indexResp = new RecordingResponder();
            assertTrue(KnowledgeHttpRoutes.handle("GET", "/knowledge/datasets/v3-http-ds/wiki/index",
                    Collections.<String, String>emptyMap(), Collections.<String, String>emptyMap(),
                    null, kb, null, indexResp));
            assertEquals(200, indexResp.status);
            assertTrue(indexResp.jsonBody.contains("Circuit Breaker"));

            RecordingResponder pageResp = new RecordingResponder();
            assertTrue(KnowledgeHttpRoutes.handle("GET", "/knowledge/datasets/v3-http-ds/wiki/pages/breaker",
                    Collections.<String, String>emptyMap(), Collections.<String, String>emptyMap(),
                    null, kb, null, pageResp));
            assertEquals(200, pageResp.status);
            assertTrue(pageResp.jsonBody.contains("Cooldown is 30s"));

            RecordingResponder missingResp = new RecordingResponder();
            assertTrue(KnowledgeHttpRoutes.handle("GET", "/knowledge/datasets/v3-http-ds/wiki/pages/no-such-page",
                    Collections.<String, String>emptyMap(), Collections.<String, String>emptyMap(),
                    null, kb, null, missingResp));
            assertEquals(404, missingResp.status);

            RecordingResponder cancelResp = new RecordingResponder();
            assertTrue(KnowledgeHttpRoutes.handle("POST", "/knowledge/datasets/v3-http-ds/wiki/wiki-unknown/cancel",
                    Collections.<String, String>emptyMap(), Collections.<String, String>emptyMap(),
                    CliJson.newObject(), kb, null, cancelResp));
            assertEquals(200, cancelResp.status);
            assertTrue(cancelResp.jsonBody.contains("\"cancelled\":false"));
        }
    }

    @Test
    public void testDeletingLastDocumentClearsStaleStructuralWiki() throws Exception {
        Path kbHome = temp.newFolder("kb-n3-empty").toPath();
        Path workspace = temp.newFolder("ws-n3-empty").toPath();
        KnowledgeStorageContext storage = new KnowledgeStorageContext(kbHome, workspace);

        try (KnowledgeBaseService kb = new KnowledgeBaseService(
                storage, new DocumentParserService(workspace), Collections.<String, String>emptyMap())) {
            KnowledgeBaseService.CreateDatasetRequest req = new KnowledgeBaseService.CreateDatasetRequest();
            req.id = "empty-structural-ds";
            req.name = "Empty Structural DS";
            req.scope = KnowledgeDatasetModels.DatasetScope.PERSONAL;
            kb.createDataset(req);

            kb.upsertInlineNote("empty-structural-ds", "doc-only", "Only Doc",
                    "# Only Doc\n\nTemporary specification content.", null);
            KnowledgeDatasetModels.DatasetView beforeDelete = kb.getDataset("empty-structural-ds");
            assertTrue(beforeDelete.hasWiki);
            assertEquals(1, beforeDelete.wikiPageCount);
            assertTrue(kb.getWikiService().getStore().exists("empty-structural-ds"));

            assertTrue(kb.deleteDocument("empty-structural-ds", "doc-only"));

            KnowledgeDatasetModels.DatasetView afterDelete = kb.getDataset("empty-structural-ds");
            assertFalse("Deleting the last document must clear purely structural Wiki", afterDelete.hasWiki);
            assertEquals(0, afterDelete.wikiPageCount);
            assertEquals(0, afterDelete.wikiRevision);
            assertFalse("Stale structural Wiki artifacts must be removed from disk",
                    kb.getWikiService().getStore().exists("empty-structural-ds"));
        }
    }

    static ChatCompletionResponse wrapChatResponse(String model, String text) {
        Choice choice = new Choice();
        choice.setIndex(Integer.valueOf(0));
        choice.setMessage(ChatMessage.withAssistant(text));
        choice.setFinishReason("stop");
        ChatCompletionResponse resp = new ChatCompletionResponse();
        resp.setModel(model);
        resp.setChoices(Collections.singletonList(choice));
        return resp;
    }

    abstract static class MockChatService implements IChatService {
        @Override
        public ChatCompletionResponse chatCompletion(String baseUrl, String apiKey, ChatCompletion req) throws Exception {
            return chatCompletion(req);
        }

        @Override
        public void chatCompletionStream(String baseUrl, String apiKey, ChatCompletion req, SseListener listener) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void chatCompletionStream(ChatCompletion req, SseListener listener) {
            throw new UnsupportedOperationException();
        }
    }

    static final class RecordingResponder implements KnowledgeHttpRoutes.HttpResponder {
        int status;
        String jsonBody;
        final ByteArrayOutputStream sseOut = new ByteArrayOutputStream();

        @Override
        public void writeJson(int status, String reason, Object payload) {
            this.status = status;
            this.jsonBody = CliJson.toJson(payload);
        }

        @Override
        public void writeError(int status, String reason, String message) {
            this.status = status;
            this.jsonBody = message;
        }

        @Override
        public void writeBinary(int status, String reason, String contentType, byte[] bytes) {
            this.status = status;
        }

        @Override
        public OutputStream beginSseStream() {
            this.status = 200;
            return sseOut;
        }

        String sseText() {
            return new String(sseOut.toByteArray(), StandardCharsets.UTF_8);
        }

        ObjectNode jsonNode() {
            return CliJson.parseObjectOrNull(jsonBody);
        }
    }
}

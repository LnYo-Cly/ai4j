package io.github.lnyocly.ai4j.rag;

import io.github.lnyocly.ai4j.extension.ExtensionManifest;
import io.github.lnyocly.ai4j.listener.SseListener;
import io.github.lnyocly.ai4j.model.Message;
import io.github.lnyocly.ai4j.model.MessageRole;
import io.github.lnyocly.ai4j.model.ModelRequest;
import io.github.lnyocly.ai4j.model.Protocol;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletion;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatCompletionResponse;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.ChatMessage;
import io.github.lnyocly.ai4j.platform.openai.chat.entity.Choice;
import io.github.lnyocly.ai4j.protocol.Endpoint;
import io.github.lnyocly.ai4j.rag.distill.KnowledgeCandidate;
import io.github.lnyocly.ai4j.rag.distill.KnowledgeDistiller;
import io.github.lnyocly.ai4j.rag.distill.KnowledgeLayer;
import io.github.lnyocly.ai4j.rag.eval.AnnotationCase;
import io.github.lnyocly.ai4j.rag.eval.SyntheticQaGenerator;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiPrompts;
import io.github.lnyocly.ai4j.service.IChatService;
import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;

public class RagSearchAndEntityFixesTest {

    @Test
    public void knowledgeWikiPromptsDoesNotTreatSDocIdsAsCitationIdsAndAcceptsStrictSNumber() {
        List<KnowledgeWikiModels.WikiSourceDoc> batch = new ArrayList<KnowledgeWikiModels.WikiSourceDoc>();
        batch.add(KnowledgeWikiModels.WikiSourceDoc.builder()
                .documentId("spec-auth")
                .sourceName("spec-auth.md")
                .content("OAuth2 PKCE authentication specification.")
                .build());
        batch.add(KnowledgeWikiModels.WikiSourceDoc.builder()
                .documentId("summary-1")
                .sourceName("summary-1.md")
                .content("Executive summary of session token rotation.")
                .build());
        for (int i = 3; i <= 12; i++) {
            batch.add(KnowledgeWikiModels.WikiSourceDoc.builder()
                    .documentId("doc-" + i)
                    .sourceName("doc-" + i + ".md")
                    .content("Reference document number " + i)
                    .build());
        }

        String rawJson = "{\"pages\":[{\"slug\":\"auth-overview\",\"title\":\"Auth Overview\","
                + "\"summary\":\"Auth summary\",\"markdownBody\":\"See [S12] for details.\","
                + "\"sourceRefs\":[\"spec-auth\",\"summary-1\",\"S12\"]}]}";

        List<KnowledgeWikiModels.WikiPage> pages = KnowledgeWikiPrompts.parseCompileResponse(rawJson, batch);
        Assert.assertEquals(1, pages.size());
        List<KnowledgeWikiModels.WikiSourceCitation> citations = pages.get(0).getCitations();
        Assert.assertEquals(3, citations.size());

        // Negative controls: documentIds starting with 'S' must map to S1 / S2, NEVER SPEC-AUTH / SUMMARY-1
        Assert.assertEquals("S1", citations.get(0).getCitationId());
        Assert.assertEquals("spec-auth", citations.get(0).getDocumentId());
        Assert.assertEquals("S2", citations.get(1).getCitationId());
        Assert.assertEquals("summary-1", citations.get(1).getDocumentId());

        // Positive control: strict ^S\d+$ citation id S12 is preserved
        Assert.assertEquals("S12", citations.get(2).getCitationId());
        Assert.assertEquals("doc-12", citations.get(2).getDocumentId());
    }

    @Test
    public void modelClientRagQueryPlannerSupportsStepBackDatasetAndIncludeOriginalFalse() {
        ModelClientRagQueryPlannerTest.RecordingModelClient client =
                new ModelClientRagQueryPlannerTest.RecordingModelClient(
                        Endpoint.builder(Protocol.CHAT_COMPLETIONS).baseUrl("https://api.example.com").build(),
                        "{\"rewrite\":\"XR-3000 Pro battery warranty\",\"stepBack\":\"XR-3000 product warranty overview\"}");

        ModelClientRagQueryPlanner planner = ModelClientRagQueryPlanner.builder()
                .modelClient(client)
                .model("gpt-4o-mini")
                .rewriteEnabled(true)
                .stepBackEnabled(true)
                .includeOriginal(false)
                .maxVariants(4)
                .build();

        RagQueryPlan plan = planner.plan(RagQuery.builder()
                .dataset("hardware-kb")
                .query("What about its battery warranty?")
                .build());

        Assert.assertFalse(plan.isFallback());
        Assert.assertEquals(2, plan.getVariants().size());
        Assert.assertEquals(RagQueryVariantType.REWRITE, plan.getVariants().get(0).getType());
        Assert.assertEquals(RagQueryVariantType.STEP_BACK, plan.getVariants().get(1).getType());

        String userPrompt = ((Message) client.lastRequest().getItems().get(1)).textContent();
        Assert.assertTrue("Dataset context should be included in planner user prompt",
                userPrompt.contains("Dataset: hardware-kb"));
        Assert.assertTrue("stepBack strategy should be declared in prompt",
                userPrompt.contains("stepBack"));
    }

    @Test
    public void ragContextProjectorDefaultsToKvCacheFriendlyUserAppendMode() {
        RagContextProjector defaultProjector = new RagContextProjector();
        ModelRequest original = ModelRequest.builder()
                .model("gpt-4o-mini")
                .message(Message.system().text("Immutable system prompt.").build())
                .message(Message.user().text("What is the refund window?").build())
                .build();

        RagResult result = RagResult.builder()
                .query("What is the refund window?")
                .context("[S1] Refunds are allowed within 30 days.")
                .hits(Collections.singletonList(RagHit.builder().id("h1").content("30 days").build()))
                .build();

        ModelRequest projected = defaultProjector.project(original, result);
        Assert.assertEquals(3, projected.getItems().size());
        // System prompt stays untouched at index 0 for KV-cache hit
        Assert.assertEquals(MessageRole.SYSTEM, ((Message) projected.getItems().get(0)).getRole());
        Assert.assertEquals("Immutable system prompt.", ((Message) projected.getItems().get(0)).textContent());
        // Projected context is appended as USER message right before latest user query
        Assert.assertEquals(MessageRole.USER, ((Message) projected.getItems().get(1)).getRole());
        Assert.assertTrue(((Message) projected.getItems().get(1)).textContent().contains("30 days"));
        Assert.assertEquals("What is the refund window?", ((Message) projected.getItems().get(2)).textContent());
    }

    @Test
    public void ragExtensionDeclaresSearchAndReadDocumentPermissions() {
        ExtensionManifest manifest = new RagExtension().manifest();
        Assert.assertTrue(manifest.getPermissions().contains("rag.search"));
        Assert.assertTrue(manifest.getPermissions().contains("rag.read_document"));
    }

    @Test
    public void syntheticQaGeneratorDetectsChineseFigureOrTableIndependently() throws Exception {
        final List<String> prompts = new ArrayList<String>();
        IChatService fakeChat = new IChatService() {
            @Override
            public ChatCompletionResponse chatCompletion(String b, String k, ChatCompletion c) {
                return chatCompletion(c);
            }

            @Override
            public ChatCompletionResponse chatCompletion(ChatCompletion c) {
                prompts.add(c.getMessages().get(1).getContent().getText());
                ChatCompletionResponse resp = new ChatCompletionResponse();
                Choice choice = new Choice();
                choice.setMessage(ChatMessage.withAssistant(
                        "[{\"query\":\"该内容说明了什么核心参数？\",\"referenceAnswer\":\"展示了延迟和吞吐量。\",\"difficulty\":\"medium\"}]"));
                resp.setChoices(Collections.singletonList(choice));
                return resp;
            }

            @Override
            public void chatCompletionStream(String b, String k, ChatCompletion c, SseListener l) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void chatCompletionStream(ChatCompletion c, SseListener l) {
                throw new UnsupportedOperationException();
            }
        };

        List<RagChunk> chunks = Arrays.asList(
                RagChunk.builder().chunkId("fig-only").documentId("d1")
                        .content("如图1所示，系统采用双轨异步检索流水线，端到端延迟降低40%。").build(),
                RagChunk.builder().chunkId("tbl-only").documentId("d2")
                        .content("表2列出了各型号的功耗与散热指标，峰值功耗为65W。").build(),
                RagChunk.builder().chunkId("plain-text").documentId("d3")
                        .content("系统默认支持标准 REST 接口和异步回调通知。").build());

        SyntheticQaGenerator generator = SyntheticQaGenerator.builder()
                .chatService(fakeChat)
                .model("gpt-4o-mini")
                .generateComparisonCases(false)
                .build();

        List<AnnotationCase> cases = generator.generate(chunks, "cn-chart-test");
        Assert.assertEquals(3, cases.size());
        Assert.assertTrue("Pure-'图' chunk must be tagged table-figure-qa",
                cases.get(0).getEvalCase().getTags().contains("table-figure-qa"));
        Assert.assertTrue("Pure-'表' chunk must be tagged table-figure-qa",
                cases.get(1).getEvalCase().getTags().contains("table-figure-qa"));
        Assert.assertTrue("Plain Chinese prose without 图/表 must remain single-fact-qa",
                cases.get(2).getEvalCase().getTags().contains("single-fact-qa"));
        Assert.assertTrue(prompts.get(0).contains("Chunk type: table/figure"));
        Assert.assertTrue(prompts.get(1).contains("Chunk type: table/figure"));
        Assert.assertTrue(prompts.get(2).contains("Chunk type: text"));
    }

    @Test
    public void knowledgeDistillerFiltersChineseStopCharsToPreventFalseConflicts() throws Exception {
        // Two completely unrelated Chinese topics sharing only grammatical stop characters ("的/是/在/了/可以/和/等/需要/进行")
        KnowledgeCandidate candidate = KnowledgeCandidate.builder()
                .candidateId("kc-stop")
                .status(KnowledgeCandidate.Status.PENDING_REVIEW)
                .question("员工的差旅报销是如何进行和审批的？")
                .canonicalAnswer("需要在系统里提交发票并等待审批。")
                .build();

        RagService unrelatedOfficialDocService = new RagService() {
            @Override
            public RagResult search(RagQuery query) {
                return RagResult.builder()
                        .query(query.getQuery())
                        .hits(Collections.singletonList(RagHit.builder()
                                .id("off-1")
                                .documentId("doc-gpu")
                                .score(0.20f)
                                .retrievalScore(0.20f)
                                .knowledgeLayer(KnowledgeLayer.OFFICIAL_DOC.name())
                                .content("服务器的显卡是如何安装和散热的？需要在机柜里固定螺栓并检查风道。")
                                .build()))
                        .build();
            }
        };

        KnowledgeDistiller distiller = KnowledgeDistiller.builder()
                .conflictScoreThreshold(0.75f)
                .lexicalOverlapThreshold(0.50d)
                .build();

        KnowledgeCandidate checkedUnrelated = distiller.checkConflicts(candidate, unrelatedOfficialDocService, "kb");
        Assert.assertEquals("Unrelated Chinese sentences sharing only stop chars must NOT trigger CONFLICT_DETECTED",
                KnowledgeCandidate.Status.PENDING_REVIEW, checkedUnrelated.getStatus());

        // Positive control: genuinely overlapping Chinese domain policy STILL triggers CONFLICT_DETECTED
        RagService overlappingOfficialDocService = new RagService() {
            @Override
            public RagResult search(RagQuery query) {
                return RagResult.builder()
                        .query(query.getQuery())
                        .hits(Collections.singletonList(RagHit.builder()
                                .id("off-2")
                                .documentId("doc-travel")
                                .score(0.40f)
                                .retrievalScore(0.40f)
                                .knowledgeLayer(KnowledgeLayer.OFFICIAL_DOC.name())
                                .content("员工差旅报销审批规则：必须提交电子发票并在财务系统完成审批。")
                                .build()))
                        .build();
            }
        };
        KnowledgeCandidate checkedConflict = distiller.checkConflicts(candidate, overlappingOfficialDocService, "kb");
        Assert.assertEquals("Overlapping Chinese domain clause must still trigger CONFLICT_DETECTED",
                KnowledgeCandidate.Status.CONFLICT_DETECTED, checkedConflict.getStatus());
    }
}

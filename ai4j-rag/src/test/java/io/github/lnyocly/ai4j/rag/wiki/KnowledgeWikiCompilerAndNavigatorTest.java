package io.github.lnyocly.ai4j.rag.wiki;

import io.github.lnyocly.ai4j.client.ModelCall;
import io.github.lnyocly.ai4j.client.ModelClient;
import io.github.lnyocly.ai4j.model.Message;
import io.github.lnyocly.ai4j.model.ModelEventListener;
import io.github.lnyocly.ai4j.model.ModelItem;
import io.github.lnyocly.ai4j.model.ModelRequest;
import io.github.lnyocly.ai4j.model.ModelResult;
import io.github.lnyocly.ai4j.model.Protocol;
import io.github.lnyocly.ai4j.protocol.Capabilities;
import io.github.lnyocly.ai4j.protocol.Capability;
import io.github.lnyocly.ai4j.protocol.Endpoint;
import io.github.lnyocly.ai4j.rag.distill.KnowledgeCandidate;
import io.github.lnyocly.ai4j.rag.distill.KnowledgeLayer;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.CompilePhase;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiCompileEstimate;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiCompileProgress;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiCompileRequest;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiCompileResult;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiDistillPatchResult;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiPage;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiSourceDoc;
import io.github.lnyocly.ai4j.rag.wiki.KnowledgeWikiModels.WikiStrategy;
import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

public class KnowledgeWikiCompilerAndNavigatorTest {

    @Test
    public void buildStructuralIndexShouldGenerateZeroTokenIndexAndLinkSkeleton() {
        KnowledgeWikiCompiler compiler = new KnowledgeWikiCompiler();
        List<WikiSourceDoc> docs = Arrays.asList(
                WikiSourceDoc.builder()
                        .documentId("doc-1")
                        .sourceName("circuit-breaker.md")
                        .content("---\n"
                                + "title: Circuit Breaker\n"
                                + "aliases: [熔断器]\n"
                                + "tags: [resilience]\n"
                                + "---\n"
                                + "# Circuit Breaker\n\n"
                                + "## Failure Thresholds\n"
                                + "See [[Rate Limiter|限流器]] for complementary protection.\n")
                        .build(),
                WikiSourceDoc.builder()
                        .documentId("doc-2")
                        .sourceName("rate-limiter.md")
                        .content("# Rate Limiter\n\n## Token Bucket\nWorks alongside [[Circuit Breaker]].\n")
                        .build()
        );

        WikiCompileResult result = compiler.buildStructuralIndex("kb-resilience", "Resilience Docs", docs, null);
        Assert.assertFalse(result.isCancelled());
        Assert.assertEquals(2, result.getProcessedDocCount());
        Assert.assertEquals(2, result.getPages().size());
        Assert.assertTrue(result.getPages().containsKey("circuit-breaker"));
        Assert.assertTrue(result.getPages().containsKey("rate-limiter"));
        Assert.assertTrue(result.getIndexMarkdown().contains("[[circuit-breaker|Circuit Breaker]]"));
        Assert.assertTrue(result.getIndexMarkdown().contains("[[rate-limiter|Rate Limiter]]"));
        Assert.assertEquals(Collections.singletonList("rate-limiter"),
                result.getPages().get("circuit-breaker").getOutboundLinks());
        Assert.assertNotNull(result.getManifest().getSourceSha256ByDocId().get("doc-1"));
        Assert.assertNotNull(result.getPages().get("circuit-breaker").getContentSha256());
    }

    @Test
    public void incrementalCompileShouldSkipUnchangedSha256PreserveHumanEditedPagesAndHonorCancellation() {
        KnowledgeWikiCompiler compiler = new KnowledgeWikiCompiler();
        WikiSourceDoc doc1 = WikiSourceDoc.builder()
                .documentId("doc-1")
                .sourceName("gateway-v1.md")
                .title("Gateway Timeout")
                .content("Gateway timeout is set to 3000ms for internal RPC calls.")
                .build();
        WikiSourceDoc doc2 = WikiSourceDoc.builder()
                .documentId("doc-2")
                .sourceName("gateway-v2.md")
                .title("Gateway Timeout Update")
                .content("Legacy doc claims 3000ms, while production config sets gateway timeout to 5000ms.")
                .build();

        String firstBatchJson = "{"
                + "\"pages\":[{"
                + "\"slug\":\"gateway-timeout\","
                + "\"title\":\"Gateway Timeout\","
                + "\"aliases\":[\"网关超时\"],"
                + "\"tags\":[\"gateway\"],"
                + "\"summary\":\"Timeout configuration and conflict notes for gateway RPCs.\","
                + "\"markdownBody\":\"Internal RPC calls default to 3000ms [S1], while production uses 5000ms [S2]. Related: [[retry-policy|Retry Policy]].\","
                + "\"outboundLinks\":[\"retry-policy\"],"
                + "\"sourceRefs\":[\"S1\",\"S2\"],"
                + "\"conflicts\":[\"doc-1 states 3000ms whereas doc-2 states 5000ms in production.\"]"
                + "}]}";

        ScriptedModelClient modelClient = new ScriptedModelClient(firstBatchJson);
        List<WikiCompileProgress> progressLog = new ArrayList<WikiCompileProgress>();

        WikiCompileResult firstRun = compiler.compile(
                modelClient,
                "gpt-4o-mini",
                WikiCompileRequest.builder()
                        .datasetId("kb-gw")
                        .datasetName("Gateway KB")
                        .sources(Arrays.asList(doc1, doc2))
                        .incremental(true)
                        .build(),
                null,
                null,
                new Consumer<WikiCompileProgress>() {
                    @Override
                    public void accept(WikiCompileProgress progress) {
                        progressLog.add(progress);
                    }
                },
                new AtomicBoolean(false));

        Assert.assertEquals(1, modelClient.callCount);
        Assert.assertFalse(firstRun.isCancelled());
        Assert.assertEquals(2, firstRun.getProcessedDocCount());
        Assert.assertEquals(0, firstRun.getSkippedDocCount());
        Assert.assertEquals(1, firstRun.getManifest().getWikiRevision());
        Assert.assertTrue(progressLog.get(progressLog.size() - 1).getPhase() == CompilePhase.DONE);

        WikiPage compiledPage = firstRun.getPages().get("gateway-timeout");
        Assert.assertNotNull(compiledPage);
        Assert.assertFalse(compiledPage.isHumanEdited());
        Assert.assertEquals(1, compiledPage.getConflicts().size());
        Assert.assertEquals(2, compiledPage.getCitations().size());

        String renderedMd = KnowledgeWikiMarkdownCodec.renderPageMarkdown(compiledPage);
        Assert.assertTrue(renderedMd.contains("> [!warning] Potential Conflict"));
        Assert.assertTrue(renderedMd.contains("## Sources"));
        Assert.assertTrue(renderedMd.contains("[S1]"));

        // Unmodified round-trip keeps humanEdited=false
        WikiPage roundTripped = KnowledgeWikiMarkdownCodec.parsePageMarkdown(
                "gateway-timeout", renderedMd, compiledPage.getContentSha256());
        Assert.assertFalse(roundTripped.isHumanEdited());

        // Negative control #1: Incremental estimate & compile with identical SHA-256 skips all docs (0 LLM calls)
        WikiCompileEstimate unchangedEstimate = compiler.estimateCompile(
                Arrays.asList(doc1, doc2), firstRun.getManifest(), true);
        Assert.assertEquals(0, unchangedEstimate.getDocsToProcess());
        Assert.assertEquals(2, unchangedEstimate.getDocsSkipped());
        Assert.assertEquals(0, unchangedEstimate.getEstimatedLlmCalls());

        WikiCompileResult skippedRun = compiler.compile(
                modelClient,
                "gpt-4o-mini",
                WikiCompileRequest.builder()
                        .datasetId("kb-gw")
                        .datasetName("Gateway KB")
                        .sources(Arrays.asList(doc1, doc2))
                        .incremental(true)
                        .build(),
                firstRun.getManifest(),
                firstRun.getPages(),
                null,
                new AtomicBoolean(false));
        Assert.assertEquals("Incremental compile with unchanged SHA-256 must make 0 additional LLM calls",
                1, modelClient.callCount);
        Assert.assertEquals(0, skippedRun.getProcessedDocCount());
        Assert.assertEquals(2, skippedRun.getSkippedDocCount());

        // Negative control #2: Human-edited page (detected by SHA-256 mismatch) is NEVER silently overwritten
        String humanEditedMd = renderedMd + "\n## Team Runbook Notes\nAlways verify downstream SLA before raising timeout.\n";
        WikiPage humanPage = KnowledgeWikiMarkdownCodec.parsePageMarkdown(
                "gateway-timeout", humanEditedMd, compiledPage.getContentSha256());
        Assert.assertTrue("Edited markdown must flip humanEdited=true via SHA-256 check", humanPage.isHumanEdited());

        WikiSourceDoc doc2Updated = doc2.toBuilder()
                .content("Updated production gateway timeout is now 6500ms after Q4 migration.")
                .contentSha256(null)
                .build();
        modelClient.nextResponse = "{"
                + "\"pages\":[{"
                + "\"slug\":\"gateway-timeout\","
                + "\"title\":\"Gateway Timeout\","
                + "\"summary\":\"Updated 6500ms timeout.\","
                + "\"markdownBody\":\"Production timeout is now 6500ms [S1].\","
                + "\"sourceRefs\":[\"S1\"],"
                + "\"conflicts\":[\"Production timeout increased from 5000ms to 6500ms.\"]"
                + "}]}";

        Map<String, WikiPage> pagesWithHumanEdit = new LinkedHashMap<String, WikiPage>();
        pagesWithHumanEdit.put("gateway-timeout", humanPage);

        WikiCompileResult secondRun = compiler.compile(
                modelClient,
                "gpt-4o-mini",
                WikiCompileRequest.builder()
                        .datasetId("kb-gw")
                        .datasetName("Gateway KB")
                        .sources(Arrays.asList(doc1, doc2Updated))
                        .incremental(true)
                        .build(),
                firstRun.getManifest(),
                pagesWithHumanEdit,
                null,
                new AtomicBoolean(false));

        Assert.assertEquals("Only changed doc2Updated should trigger 1 LLM call", 2, modelClient.callCount);
        Assert.assertEquals(1, secondRun.getProcessedDocCount());
        Assert.assertEquals(1, secondRun.getSkippedDocCount());
        Assert.assertEquals(1, secondRun.getPreservedHumanPageCount());

        WikiPage preserved = secondRun.getPages().get("gateway-timeout");
        Assert.assertTrue(preserved.isHumanEdited());
        Assert.assertTrue("Original human prose must remain intact",
                preserved.getMarkdownBody().contains("Always verify downstream SLA before raising timeout."));
        Assert.assertTrue("Proposed update must be demarcated non-destructively",
                preserved.getMarkdownBody().contains(KnowledgeWikiMarkdownCodec.PROPOSED_UPDATE_START));
        Assert.assertTrue(preserved.getMarkdownBody().contains("6500ms"));

        // Negative control #3: Pre-set cancellation flag stops cleanly with 0 additional LLM calls
        AtomicBoolean cancelled = new AtomicBoolean(true);
        List<WikiCompileProgress> cancelProgress = new ArrayList<WikiCompileProgress>();
        WikiCompileResult cancelledRun = compiler.compile(
                modelClient,
                "gpt-4o-mini",
                WikiCompileRequest.builder()
                        .datasetId("kb-gw")
                        .datasetName("Gateway KB")
                        .sources(Arrays.asList(doc1, doc2Updated))
                        .incremental(false)
                        .build(),
                secondRun.getManifest(),
                secondRun.getPages(),
                new Consumer<WikiCompileProgress>() {
                    @Override
                    public void accept(WikiCompileProgress progress) {
                        cancelProgress.add(progress);
                    }
                },
                cancelled);
        Assert.assertTrue(cancelledRun.isCancelled());
        Assert.assertEquals("Cancelled compile must not invoke ModelClient", 2, modelClient.callCount);
        Assert.assertEquals(CompilePhase.CANCELLED, cancelProgress.get(cancelProgress.size() - 1).getPhase());
    }

    @Test
    public void applyDistillPatchShouldMergeApprovedCandidatesAndRespectHumanEditedProtection() {
        KnowledgeWikiCompiler compiler = new KnowledgeWikiCompiler();
        WikiPage humanPage = WikiPage.builder()
                .slug("gateway-timeout")
                .title("Gateway Timeout")
                .aliases(Collections.singletonList("网关超时"))
                .markdownBody("Human curated note: keep retries idempotent.")
                .humanEdited(true)
                .wikiRevision(2)
                .build();
        WikiPage autoPage = WikiPage.builder()
                .slug("retry-policy")
                .title("Retry Policy")
                .markdownBody("Exponential backoff with jitter.")
                .humanEdited(false)
                .wikiRevision(2)
                .build();

        Map<String, WikiPage> existingPages = new LinkedHashMap<String, WikiPage>();
        existingPages.put(humanPage.getSlug(), humanPage);
        existingPages.put(autoPage.getSlug(), autoPage);

        KnowledgeWikiModels.WikiManifest manifest = KnowledgeWikiModels.WikiManifest.builder()
                .datasetId("kb-gw")
                .datasetName("Gateway KB")
                .wikiRevision(2)
                .build();

        KnowledgeCandidate approvedForHuman = KnowledgeCandidate.builder()
                .candidateId("kc-101")
                .status(KnowledgeCandidate.Status.APPROVED)
                .layer(KnowledgeLayer.VERIFIED_QA)
                .question("Should streaming endpoints use the 3000ms gateway timeout?")
                .canonicalAnswer("No, SSE streaming routes override the timeout to 60000ms.")
                .applicabilityEntities(Collections.singletonList("网关超时"))
                .approvedBy("alice")
                .build();
        KnowledgeCandidate approvedForNewTopic = KnowledgeCandidate.builder()
                .candidateId("kc-102")
                .status(KnowledgeCandidate.Status.APPROVED)
                .layer(KnowledgeLayer.EXPERIENCE)
                .question("How to inspect dead-letter queues?")
                .canonicalAnswer("Query the dlq_events table with trace_id.")
                .applicabilityEntities(Collections.singletonList("Dead Letter Queue"))
                .approvedBy("bob")
                .build();
        KnowledgeCandidate unapprovedPending = KnowledgeCandidate.builder()
                .candidateId("kc-103")
                .status(KnowledgeCandidate.Status.PENDING_REVIEW)
                .question("Unapproved draft")
                .canonicalAnswer("Must not be merged.")
                .applicabilityEntities(Collections.singletonList("Retry Policy"))
                .build();

        WikiDistillPatchResult patch = compiler.applyDistillPatch(
                manifest,
                existingPages,
                Arrays.asList(approvedForHuman, approvedForNewTopic, unapprovedPending));

        Assert.assertEquals(2, patch.getMergedCandidateCount());
        Assert.assertEquals(3, patch.getManifest().getWikiRevision());
        Assert.assertEquals(Collections.singletonList("gateway-timeout"), patch.getAppendedHumanPageSlugs());
        Assert.assertEquals(Collections.singletonList("dead-letter-queue"), patch.getCreatedPageSlugs());
        Assert.assertTrue(patch.getUpdatedPageSlugs().isEmpty());

        WikiPage patchedHuman = patch.getPages().get("gateway-timeout");
        Assert.assertTrue(patchedHuman.isHumanEdited());
        Assert.assertTrue(patchedHuman.getMarkdownBody().contains("Human curated note: keep retries idempotent."));
        Assert.assertTrue(patchedHuman.getMarkdownBody().contains("## Distilled Knowledge Updates ("));
        Assert.assertTrue(patchedHuman.getMarkdownBody().contains("60000ms"));

        Assert.assertFalse("Unapproved candidate must not be merged into Retry Policy",
                patch.getPages().get("retry-policy").getMarkdownBody().contains("Must not be merged."));
        Assert.assertTrue(patch.getIndexMarkdown().contains("[[dead-letter-queue|Dead Letter Queue]]"));
    }

    @Test
    public void wikiGraphNavigatorShouldTraverseOutboundAndBacklinksAndRouteAdaptiveStrategy() {
        WikiPage pageA = WikiPage.builder()
                .slug("gateway-timeout")
                .title("Gateway Timeout")
                .aliases(Collections.singletonList("GW Timeout"))
                .outboundLinks(Collections.singletonList("retry-policy"))
                .build();
        WikiPage pageB = WikiPage.builder()
                .slug("retry-policy")
                .title("Retry Policy")
                .markdownBody("Backoff pairs with [[circuit-breaker|Circuit Breaker]].")
                .build();
        WikiPage pageC = WikiPage.builder()
                .slug("circuit-breaker")
                .title("Circuit Breaker")
                .build();
        WikiPage pageD = WikiPage.builder()
                .slug("incident-runbook")
                .title("Incident Runbook")
                .markdownBody("Check [[GW Timeout]] first.")
                .build();

        WikiGraphNavigator navigator = WikiGraphNavigator.fromPages(Arrays.asList(pageA, pageB, pageC, pageD));

        Assert.assertEquals(Collections.singleton("retry-policy"), navigator.outbound("gateway-timeout"));
        Assert.assertEquals(Collections.singleton("incident-runbook"), navigator.backlinks("gateway-timeout"));

        // 1-hop neighbors of gateway-timeout: retry-policy (outbound) + incident-runbook (backlink), NOT 2-hop circuit-breaker
        List<String> oneHop = navigator.neighbors("gateway-timeout", 1);
        Assert.assertEquals(Arrays.asList("retry-policy", "incident-runbook"), oneHop);
        Assert.assertFalse(oneHop.contains("circuit-breaker"));

        // 2-hop neighbors include circuit-breaker
        List<String> twoHop = navigator.neighbors("gateway-timeout", 2);
        Assert.assertTrue(twoHop.contains("circuit-breaker"));

        // Adaptive strategy routing boundary tests (<= 30_000 vs > 30_000)
        Assert.assertEquals(WikiStrategy.DIRECT_CONTEXT,
                WikiGraphNavigator.recommendStrategy(0L, false, false));
        Assert.assertEquals(WikiStrategy.DIRECT_CONTEXT,
                WikiGraphNavigator.recommendStrategy(30_000L, true, true));
        Assert.assertEquals(WikiStrategy.WIKI_INDEX,
                WikiGraphNavigator.recommendStrategy(30_001L, true, false));
        Assert.assertEquals(WikiStrategy.HYBRID_OR_BM25,
                WikiGraphNavigator.recommendStrategy(30_001L, false, false));
        Assert.assertEquals(WikiStrategy.HYBRID_OR_BM25,
                WikiGraphNavigator.recommendStrategy(30_001L, false, true));
    }

    private static final class ScriptedModelClient implements ModelClient {
        private final Endpoint endpoint = Endpoint.builder(Protocol.CHAT_COMPLETIONS)
                .baseUrl("https://api.example.com").build();
        private String nextResponse;
        private int callCount;

        private ScriptedModelClient(String nextResponse) {
            this.nextResponse = nextResponse;
        }

        @Override
        public Endpoint endpoint() {
            return endpoint;
        }

        @Override
        public Capabilities capabilities() {
            return Capabilities.none(Protocol.CHAT_COMPLETIONS);
        }

        @Override
        public void require(Capability capability) {
        }

        @Override
        public ModelResult create(ModelRequest request) {
            callCount++;
            List<ModelItem> items = Collections.<ModelItem>singletonList(
                    Message.assistant().text(nextResponse).build());
            return ModelResult.builder().items(items).build();
        }

        @Override
        public ModelCall createStream(ModelRequest request, ModelEventListener listener) {
            throw new UnsupportedOperationException();
        }
    }
}

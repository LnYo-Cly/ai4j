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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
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
        Assert.assertTrue("Structural index must not stamp uncompiled docs into sourceSha256ByDocId",
                result.getManifest().getSourceSha256ByDocId().isEmpty());
        Assert.assertNotNull(result.getPages().get("circuit-breaker").getContentSha256());
    }

    @Test
    public void structuralIndexShouldLeaveDocsPendingForSubsequentIncrementalEstimateAndCompile() {
        KnowledgeWikiCompiler compiler = new KnowledgeWikiCompiler();
        WikiSourceDoc doc1 = WikiSourceDoc.builder()
                .documentId("doc-1")
                .sourceName("circuit-breaker.md")
                .content("---\ntitle: Circuit Breaker\naliases: [熔断器]\ntags: [resilience]\n---\n"
                        + "# Circuit Breaker\n\n## Failure Thresholds\nTrips after 5 consecutive timeouts.\n")
                .build();
        WikiSourceDoc doc2 = WikiSourceDoc.builder()
                .documentId("doc-2")
                .sourceName("rate-limiter.md")
                .content("# Rate Limiter\n\n## Token Bucket\nLimits bursts to 200 req/s.\n")
                .build();
        List<WikiSourceDoc> docs = Arrays.asList(doc1, doc2);

        WikiCompileResult structural = compiler.buildStructuralIndex("kb-res", "Resilience", docs, null);
        Assert.assertTrue(structural.getManifest().getSourceSha256ByDocId().isEmpty());

        WikiCompileEstimate estimate = compiler.estimateCompile(docs, structural.getManifest(), true);
        Assert.assertEquals(2, estimate.getDocsToProcess());
        Assert.assertEquals(0, estimate.getDocsSkipped());
        Assert.assertTrue(estimate.getEstimatedLlmCalls() >= 1);

        ScriptedModelClient modelClient = new ScriptedModelClient("{"
                + "\"pages\":[{"
                + "\"slug\":\"circuit-breaker\","
                + "\"title\":\"Circuit Breaker\","
                + "\"summary\":\"Trips after 5 consecutive timeouts.\","
                + "\"markdownBody\":\"The circuit breaker trips after 5 consecutive timeouts [S1].\","
                + "\"sourceRefs\":[\"S1\"]"
                + "},{"
                + "\"slug\":\"rate-limiter\","
                + "\"title\":\"Rate Limiter\","
                + "\"summary\":\"Token bucket burst control.\","
                + "\"markdownBody\":\"Token bucket caps traffic at 200 req/s [S2].\","
                + "\"sourceRefs\":[\"S2\"]"
                + "}]}");

        WikiCompileResult compiled = compiler.compile(
                modelClient,
                "gpt-4o-mini",
                WikiCompileRequest.builder()
                        .datasetId("kb-res")
                        .datasetName("Resilience")
                        .sources(docs)
                        .incremental(true)
                        .build(),
                structural.getManifest(),
                structural.getPages(),
                null,
                new AtomicBoolean(false));

        Assert.assertEquals("Incremental compile after structural index must invoke LLM", 1, modelClient.callCount);
        Assert.assertEquals(2, compiled.getProcessedDocCount());
        Assert.assertEquals(0, compiled.getSkippedDocCount());
        Assert.assertNotNull(compiled.getManifest().getSourceSha256ByDocId().get("doc-1"));
        Assert.assertNotNull(compiled.getManifest().getSourceSha256ByDocId().get("doc-2"));

        WikiPage cbPage = compiled.getPages().get("circuit-breaker");
        Assert.assertTrue(cbPage.getMarkdownBody().contains("trips after 5 consecutive timeouts [S1]"));
        Assert.assertFalse("Structural skeleton outline should be cleanly replaced by LLM prose",
                cbPage.getMarkdownBody().contains(KnowledgeWikiMarkdownCodec.STRUCTURAL_SKELETON_MARKER));
        Assert.assertTrue("Frontmatter aliases from structural index must be preserved",
                cbPage.getAliases().contains("熔断器"));

        // Re-running buildStructuralIndex with an already LLM-compiled manifest preserves existing compiled SHAs only
        WikiSourceDoc doc3 = WikiSourceDoc.builder()
                .documentId("doc-3")
                .sourceName("bulkhead.md")
                .content("# Bulkhead\nIsolates thread pools per upstream.\n")
                .build();
        WikiCompileResult structuralWithNewDoc = compiler.buildStructuralIndex(
                "kb-res", "Resilience", Arrays.asList(doc1, doc2, doc3), compiled.getManifest());
        Assert.assertEquals(2, structuralWithNewDoc.getManifest().getSourceSha256ByDocId().size());
        Assert.assertNull(structuralWithNewDoc.getManifest().getSourceSha256ByDocId().get("doc-3"));

        WikiCompileEstimate deltaEstimate = compiler.estimateCompile(
                Arrays.asList(doc1, doc2, doc3), structuralWithNewDoc.getManifest(), true);
        Assert.assertEquals(1, deltaEstimate.getDocsToProcess());
        Assert.assertEquals(2, deltaEstimate.getDocsSkipped());
    }

    @Test
    public void multiBatchSlugReuseShouldPreservePriorProseAndRemapInlineCitations() {
        KnowledgeWikiCompiler compiler = new KnowledgeWikiCompiler();
        String fillerA = repeat("Internal RPC timeout guideline details. ", 18); // > 700 chars
        String fillerB = repeat("Production edge timeout override details. ", 18); // > 700 chars
        WikiSourceDoc doc1 = WikiSourceDoc.builder()
                .documentId("doc-1")
                .sourceName("gateway-rpc.md")
                .title("Gateway RPC")
                .content(fillerA + "Internal RPC defaults to 3000ms.")
                .build();
        WikiSourceDoc doc2 = WikiSourceDoc.builder()
                .documentId("doc-2")
                .sourceName("gateway-edge.md")
                .title("Gateway Edge")
                .content(fillerB + "Production edge uses 5000ms.")
                .build();

        ScriptedModelClient modelClient = new ScriptedModelClient(Arrays.asList(
                "{\"pages\":[{"
                        + "\"slug\":\"gateway-timeout\","
                        + "\"title\":\"Gateway Timeout\","
                        + "\"summary\":\"Gateway timeout policies.\","
                        + "\"markdownBody\":\"Batch 1 baseline: internal RPC defaults to 3000ms [S1].\","
                        + "\"sourceRefs\":[\"S1\"]"
                        + "}]}",
                "{\"pages\":[{"
                        + "\"slug\":\"gateway-timeout\","
                        + "\"title\":\"Gateway Timeout\","
                        + "\"summary\":\"Gateway timeout policies with edge override.\","
                        + "\"markdownBody\":\"Batch 2 update: production edge uses 5000ms [S1].\","
                        + "\"sourceRefs\":[\"S1\"],"
                        + "\"conflicts\":[\"Edge timeout 5000ms [S1] differs from internal RPC default.\"]"
                        + "}]}"
        ));

        WikiCompileResult result = compiler.compile(
                modelClient,
                "gpt-4o-mini",
                WikiCompileRequest.builder()
                        .datasetId("kb-gw")
                        .datasetName("Gateway KB")
                        .sources(Arrays.asList(doc1, doc2))
                        .maxBatchChars(1000)
                        .incremental(true)
                        .build(),
                null,
                null,
                null,
                new AtomicBoolean(false));

        Assert.assertEquals(2, modelClient.callCount);
        Assert.assertEquals(2, result.getProcessedDocCount());
        WikiPage page = result.getPages().get("gateway-timeout");
        Assert.assertNotNull(page);
        Assert.assertTrue("Batch 1 prose must be preserved on slug reuse",
                page.getMarkdownBody().contains("Batch 1 baseline: internal RPC defaults to 3000ms [S1]."));
        Assert.assertTrue("Batch 2 prose must be preserved with inline [S1] remapped to [S2]",
                page.getMarkdownBody().contains("Batch 2 update: production edge uses 5000ms [S2]."));
        Assert.assertFalse("Batch 2 prose must not leave unremapped [S1] pointing to doc-1",
                page.getMarkdownBody().contains("production edge uses 5000ms [S1]"));
        Assert.assertEquals(1, page.getConflicts().size());
        Assert.assertTrue("Conflict text must also remap [S1] to [S2]",
                page.getConflicts().get(0).contains("[S2]"));

        Assert.assertEquals(2, page.getCitations().size());
        Assert.assertEquals("S1", page.getCitations().get(0).getCitationId());
        Assert.assertEquals("doc-1", page.getCitations().get(0).getDocumentId());
        Assert.assertEquals("S2", page.getCitations().get(1).getCitationId());
        Assert.assertEquals("doc-2", page.getCitations().get(1).getDocumentId());

        String rendered = KnowledgeWikiMarkdownCodec.renderPageMarkdown(page);
        Assert.assertTrue(rendered.contains("- [S1] `gateway-rpc.md` (doc: `doc-1`"));
        Assert.assertTrue(rendered.contains("- [S2] `gateway-edge.md` (doc: `doc-2`"));

        // Verify collision-free swap when incoming [S1]/[S2] map to existing [S2]/[S1] + new [S3]
        WikiPage incomingSwap = WikiPage.builder()
                .slug("gateway-timeout")
                .title("Gateway Timeout")
                .markdownBody("Cross-check: edge [S1], rpc [S2], and streaming [S3].")
                .citations(Arrays.asList(
                        KnowledgeWikiModels.WikiSourceCitation.builder().citationId("S1").documentId("doc-2").sourceName("gateway-edge.md").build(),
                        KnowledgeWikiModels.WikiSourceCitation.builder().citationId("S2").documentId("doc-1").sourceName("gateway-rpc.md").build(),
                        KnowledgeWikiModels.WikiSourceCitation.builder().citationId("S3").documentId("doc-3").sourceName("gateway-sse.md").build()
                ))
                .build();
        WikiPage swapped = KnowledgeWikiCompileSupport.mergeCompiledPage(page, incomingSwap, 2, System.currentTimeMillis());
        Assert.assertTrue("Swap remap must map [S1]->[S2] and [S2]->[S1] without collision",
                swapped.getMarkdownBody().contains("Cross-check: edge [S2], rpc [S1], and streaming [S3]."));
        Assert.assertEquals(3, swapped.getCitations().size());
        Assert.assertEquals("doc-3", swapped.getCitations().get(2).getDocumentId());
        Assert.assertEquals("S3", swapped.getCitations().get(2).getCitationId());
    }

    @Test
    public void reloadedHumanEditedPageShouldRetainExistingAndNewCitationsAcrossMarkdownRoundTrip() {
        KnowledgeWikiCompiler compiler = new KnowledgeWikiCompiler();
        WikiSourceDoc doc1 = WikiSourceDoc.builder()
                .documentId("doc-1")
                .sourceName("gateway-v1.md")
                .content("Internal RPC timeout is 3000ms.")
                .build();
        WikiSourceDoc doc2 = WikiSourceDoc.builder()
                .documentId("doc-2")
                .sourceName("gateway-v2.md")
                .content("Production edge timeout is 5000ms.")
                .build();

        ScriptedModelClient modelClient = new ScriptedModelClient(Arrays.asList(
                "{\"pages\":[{"
                        + "\"slug\":\"gateway-timeout\","
                        + "\"title\":\"Gateway Timeout\","
                        + "\"aliases\":[\"网关超时\"],"
                        + "\"summary\":\"Timeout configuration.\","
                        + "\"markdownBody\":\"RPC uses 3000ms [S1] and edge uses 5000ms [S2].\","
                        + "\"sourceRefs\":[\"S1\",\"S2\"]"
                        + "}]}",
                "{\"pages\":[{"
                        + "\"slug\":\"gateway-timeout\","
                        + "\"title\":\"Gateway Timeout\","
                        + "\"summary\":\"Streaming timeout added.\","
                        + "\"markdownBody\":\"Streaming SSE endpoints require 60000ms [S1].\","
                        + "\"sourceRefs\":[\"S1\"]"
                        + "}]}"
        ));

        WikiCompileResult first = compiler.compile(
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
                null,
                new AtomicBoolean(false));

        WikiPage compiled = first.getPages().get("gateway-timeout");
        String renderedV1 = KnowledgeWikiMarkdownCodec.renderPageMarkdown(compiled);
        String humanEditedMd = renderedV1 + "\n## Team Runbook Notes\nAlways verify downstream SLA before raising timeout.\n";
        WikiPage reloadedHuman = KnowledgeWikiMarkdownCodec.parsePageMarkdown(
                "gateway-timeout", humanEditedMd, compiled.getContentSha256());
        Assert.assertTrue(reloadedHuman.isHumanEdited());
        Assert.assertTrue(reloadedHuman.getMarkdownBody().contains("## Sources"));
        Assert.assertEquals(2, reloadedHuman.getCitations().size());

        // Incremental compile adds doc-3 -> proposed update should remap [S1] -> [S3] and persist S3 in ## Sources
        WikiSourceDoc doc3 = WikiSourceDoc.builder()
                .documentId("doc-3")
                .sourceName("gateway-v3.md")
                .content("Streaming SSE endpoints require 60000ms timeout.")
                .build();
        Map<String, WikiPage> pagesWithHuman = new LinkedHashMap<String, WikiPage>();
        pagesWithHuman.put("gateway-timeout", reloadedHuman);

        WikiCompileResult second = compiler.compile(
                modelClient,
                "gpt-4o-mini",
                WikiCompileRequest.builder()
                        .datasetId("kb-gw")
                        .datasetName("Gateway KB")
                        .sources(Arrays.asList(doc1, doc2, doc3))
                        .incremental(true)
                        .build(),
                first.getManifest(),
                pagesWithHuman,
                null,
                new AtomicBoolean(false));

        WikiPage preserved = second.getPages().get("gateway-timeout");
        Assert.assertTrue(preserved.isHumanEdited());
        Assert.assertTrue(preserved.getMarkdownBody().contains("Always verify downstream SLA before raising timeout."));
        Assert.assertTrue("Proposed update on humanEdited page must remap [S1] to [S3]",
                preserved.getMarkdownBody().contains("Streaming SSE endpoints require 60000ms [S3]."));
        Assert.assertEquals(3, preserved.getCitations().size());

        String renderedAfterCompile = KnowledgeWikiMarkdownCodec.renderPageMarkdown(preserved);
        Assert.assertTrue(renderedAfterCompile.contains("- [S1] `gateway-v1.md` (doc: `doc-1`"));
        Assert.assertTrue(renderedAfterCompile.contains("- [S2] `gateway-v2.md` (doc: `doc-2`"));
        Assert.assertTrue("Rendered ## Sources must persist newly added S3 citation on reloaded humanEdited page",
                renderedAfterCompile.contains("- [S3] `gateway-v3.md` (doc: `doc-3`"));

        WikiPage roundTrippedAfterCompile = KnowledgeWikiMarkdownCodec.parsePageMarkdown(
                "gateway-timeout", renderedAfterCompile, compiled.getContentSha256());
        Assert.assertTrue(roundTrippedAfterCompile.isHumanEdited());
        Assert.assertEquals(3, roundTrippedAfterCompile.getCitations().size());
        Assert.assertEquals("doc-3", roundTrippedAfterCompile.getCitations().get(2).getDocumentId());

        // Distill patch on reloaded humanEdited page also appends new citation S4 and survives render/parse round-trip
        KnowledgeCandidate approved = KnowledgeCandidate.builder()
                .candidateId("kc-201")
                .status(KnowledgeCandidate.Status.APPROVED)
                .layer(KnowledgeLayer.VERIFIED_QA)
                .question("What timeout applies to gRPC bidi streams?")
                .canonicalAnswer("Use 90000ms for gRPC bidirectional streams.")
                .applicabilityEntities(Collections.singletonList("网关超时"))
                .approvedBy("alice")
                .build();
        Map<String, WikiPage> pagesBeforeDistill = new LinkedHashMap<String, WikiPage>();
        pagesBeforeDistill.put("gateway-timeout", roundTrippedAfterCompile);

        WikiDistillPatchResult patch = compiler.applyDistillPatch(
                second.getManifest(), pagesBeforeDistill, Collections.singletonList(approved));
        WikiPage patched = patch.getPages().get("gateway-timeout");
        String renderedAfterDistill = KnowledgeWikiMarkdownCodec.renderPageMarkdown(patched);
        WikiPage roundTrippedAfterDistill = KnowledgeWikiMarkdownCodec.parsePageMarkdown(
                "gateway-timeout", renderedAfterDistill, compiled.getContentSha256());

        Assert.assertEquals(4, roundTrippedAfterDistill.getCitations().size());
        Assert.assertEquals("doc-1", roundTrippedAfterDistill.getCitations().get(0).getDocumentId());
        Assert.assertEquals("doc-2", roundTrippedAfterDistill.getCitations().get(1).getDocumentId());
        Assert.assertEquals("doc-3", roundTrippedAfterDistill.getCitations().get(2).getDocumentId());
        Assert.assertEquals("distill:kc-201", roundTrippedAfterDistill.getCitations().get(3).getDocumentId());
        Assert.assertEquals("S4", roundTrippedAfterDistill.getCitations().get(3).getCitationId());

        // Idempotent re-render must not duplicate citation lines
        String rerendered = KnowledgeWikiMarkdownCodec.renderPageMarkdown(roundTrippedAfterDistill);
        WikiPage reparsed = KnowledgeWikiMarkdownCodec.parsePageMarkdown(
                "gateway-timeout", rerendered, compiled.getContentSha256());
        Assert.assertEquals(4, reparsed.getCitations().size());
    }

    @Test
    public void failedOrUnparseableBatchShouldNotStampSourceShaAndShouldRetryIncrementally() {
        KnowledgeWikiCompiler compiler = new KnowledgeWikiCompiler();
        String fillerA = repeat("Auth token rotation details. ", 25); // > 700 chars
        String fillerB = repeat("Session revocation details. ", 25); // > 700 chars
        WikiSourceDoc doc1 = WikiSourceDoc.builder()
                .documentId("doc-1")
                .sourceName("auth-tokens.md")
                .content(fillerA + "JWT signing keys rotate every 24h.")
                .build();
        WikiSourceDoc doc2 = WikiSourceDoc.builder()
                .documentId("doc-2")
                .sourceName("session-revocation.md")
                .content(fillerB + "Revoked refresh tokens expire immediately in Redis.")
                .build();

        // Run 1: Batch 1 succeeds, Batch 2 returns unparseable JSON
        ScriptedModelClient modelClient = new ScriptedModelClient(Arrays.asList(
                "{\"pages\":[{"
                        + "\"slug\":\"auth-tokens\","
                        + "\"title\":\"Auth Tokens\","
                        + "\"summary\":\"JWT key rotation.\","
                        + "\"markdownBody\":\"JWT signing keys rotate every 24h [S1].\","
                        + "\"sourceRefs\":[\"S1\"]"
                        + "}]}",
                "NOT VALID JSON {{{ truncated response"
        ));

        WikiCompileResult firstRun = compiler.compile(
                modelClient,
                "gpt-4o-mini",
                WikiCompileRequest.builder()
                        .datasetId("kb-auth")
                        .datasetName("Auth KB")
                        .sources(Arrays.asList(doc1, doc2))
                        .maxBatchChars(1000)
                        .incremental(true)
                        .build(),
                null,
                null,
                null,
                new AtomicBoolean(false));

        Assert.assertEquals(2, modelClient.callCount);
        Assert.assertEquals(1, firstRun.getProcessedDocCount());
        Assert.assertFalse("Warning must be recorded for unparseable batch", firstRun.getWarnings().isEmpty());
        Assert.assertNotNull("Successful batch doc-1 should be stamped",
                firstRun.getManifest().getSourceSha256ByDocId().get("doc-1"));
        Assert.assertNull("Failed/unparseable batch doc-2 must NOT be stamped into sourceSha256ByDocId",
                firstRun.getManifest().getSourceSha256ByDocId().get("doc-2"));

        // Incremental estimate sees doc-2 as pending and doc-1 as skipped
        WikiCompileEstimate retryEstimate = compiler.estimateCompile(
                Arrays.asList(doc1, doc2), firstRun.getManifest(), true);
        Assert.assertEquals(1, retryEstimate.getDocsToProcess());
        Assert.assertEquals(1, retryEstimate.getDocsSkipped());

        // Run 2: Batch for doc-2 throws a transient RuntimeException -> still unstamped and warns
        modelClient.enqueueFailure(new RuntimeException("503 upstream timeout"));
        WikiCompileResult failedRetry = compiler.compile(
                modelClient,
                "gpt-4o-mini",
                WikiCompileRequest.builder()
                        .datasetId("kb-auth")
                        .datasetName("Auth KB")
                        .sources(Arrays.asList(doc1, doc2))
                        .maxBatchChars(1000)
                        .incremental(true)
                        .build(),
                firstRun.getManifest(),
                firstRun.getPages(),
                null,
                new AtomicBoolean(false));

        Assert.assertEquals(3, modelClient.callCount);
        Assert.assertEquals(0, failedRetry.getProcessedDocCount());
        Assert.assertEquals(1, failedRetry.getSkippedDocCount());
        Assert.assertFalse(failedRetry.getWarnings().isEmpty());
        Assert.assertNull("Throwing batch doc-2 must still remain unstamped for retry",
                failedRetry.getManifest().getSourceSha256ByDocId().get("doc-2"));

        // Run 3: Valid JSON succeeds for doc-2 and skips doc-1
        modelClient.enqueueResponse("{\"pages\":[{"
                + "\"slug\":\"session-revocation\","
                + "\"title\":\"Session Revocation\","
                + "\"summary\":\"Redis refresh token revocation.\","
                + "\"markdownBody\":\"Revoked refresh tokens expire immediately in Redis [S1].\","
                + "\"sourceRefs\":[\"S1\"]"
                + "}]}");

        WikiCompileResult thirdRun = compiler.compile(
                modelClient,
                "gpt-4o-mini",
                WikiCompileRequest.builder()
                        .datasetId("kb-auth")
                        .datasetName("Auth KB")
                        .sources(Arrays.asList(doc1, doc2))
                        .maxBatchChars(1000)
                        .incremental(true)
                        .build(),
                failedRetry.getManifest(),
                failedRetry.getPages(),
                null,
                new AtomicBoolean(false));

        Assert.assertEquals(4, modelClient.callCount);
        Assert.assertEquals(1, thirdRun.getProcessedDocCount());
        Assert.assertEquals(1, thirdRun.getSkippedDocCount());
        Assert.assertNotNull(thirdRun.getPages().get("auth-tokens"));
        Assert.assertNotNull(thirdRun.getPages().get("session-revocation"));
        Assert.assertNotNull(thirdRun.getManifest().getSourceSha256ByDocId().get("doc-2"));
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

    private static String repeat(String text, int count) {
        StringBuilder sb = new StringBuilder(text.length() * count);
        for (int i = 0; i < count; i++) {
            sb.append(text);
        }
        return sb.toString();
    }

    private static final class ScriptedModelClient implements ModelClient {
        private final Endpoint endpoint = Endpoint.builder(Protocol.CHAT_COMPLETIONS)
                .baseUrl("https://api.example.com").build();
        private final Queue<Object> scriptedQueue = new ArrayDeque<Object>();
        private String nextResponse;
        private int callCount;

        private ScriptedModelClient(String nextResponse) {
            this.nextResponse = nextResponse;
        }

        private ScriptedModelClient(List<String> responses) {
            if (responses != null) {
                this.scriptedQueue.addAll(responses);
            }
        }

        private void enqueueResponse(String response) {
            this.scriptedQueue.add(response);
        }

        private void enqueueFailure(RuntimeException exception) {
            this.scriptedQueue.add(exception);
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
            String responseText = nextResponse;
            if (!scriptedQueue.isEmpty()) {
                Object next = scriptedQueue.poll();
                if (next instanceof RuntimeException) {
                    throw (RuntimeException) next;
                }
                responseText = next == null ? null : String.valueOf(next);
            }
            List<ModelItem> items = Collections.<ModelItem>singletonList(
                    Message.assistant().text(responseText).build());
            return ModelResult.builder().items(items).build();
        }

        @Override
        public ModelCall createStream(ModelRequest request, ModelEventListener listener) {
            throw new UnsupportedOperationException();
        }
    }
}

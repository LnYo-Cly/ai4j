package io.github.lnyocly.ai4j.cli.rpc.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.agent.tool.AgentToolRegistry;
import io.github.lnyocly.ai4j.agent.tool.ToolExecutor;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.cli.rpc.DocumentParserService;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Tests {@link KnowledgeWikiSessionSupport}, {@link KnowledgeSessionBinder} V3 parity,
 * KV-Cache-Safe Append-Only {@code <system-reminder>} Delta emission, {@code autoMountWorkspace}
 * vs explicit empty mount override, and Distill-to-Wiki ({@code mergeToWiki=true}) with
 * {@code humanEdited=true} preservation.
 */
public class KnowledgeWikiSessionSupportTest {

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void testKvCacheSafeAppendOnlyDeltaNativeWikiToolsAndAutoMountOverride() throws Exception {
        Path kbHome = temp.newFolder("kb-sess-v3").toPath();
        Path workspace = temp.newFolder("ws-sess-v3").toPath();
        KnowledgeStorageContext storage = new KnowledgeStorageContext(kbHome, workspace);

        try (KnowledgeBaseService kb = new KnowledgeBaseService(
                storage, new DocumentParserService(workspace), Collections.<String, String>emptyMap())) {
            // Create Dataset A with autoMountWorkspace=true and Dataset B with autoMountWorkspace=false
            KnowledgeBaseService.CreateDatasetRequest reqA = new KnowledgeBaseService.CreateDatasetRequest();
            reqA.id = "ws-auto-kb";
            reqA.name = "Workspace Auto KB";
            reqA.scope = KnowledgeDatasetModels.DatasetScope.WORKSPACE;
            reqA.autoMountWorkspace = true;
            kb.createDataset(reqA);

            KnowledgeBaseService.CreateDatasetRequest reqB = new KnowledgeBaseService.CreateDatasetRequest();
            reqB.id = "personal-manual-kb";
            reqB.name = "Manual Personal KB";
            reqB.scope = KnowledgeDatasetModels.DatasetScope.PERSONAL;
            reqB.autoMountWorkspace = false;
            kb.createDataset(reqB);

            kb.upsertInlineNote("ws-auto-kb", "doc-arch", "System Architecture",
                    "# System Architecture\n\nServices communicate via gRPC with mTLS enabled.", null);

            KnowledgeSessionBinder binder = new KnowledgeSessionBinder(kb);

            // 1. autoMountWorkspace=true automatically mounts ws-auto-kb (and NOT personal-manual-kb)
            assertFalse(binder.hasExplicitMount("sess-new-1"));
            KnowledgeDatasetModels.SessionMountConfig autoMount = binder.getMount("sess-new-1");
            assertEquals(Collections.singletonList("ws-auto-kb"), autoMount.mountedDatasetIds);

            // Explicit empty override MUST NOT be overridden by autoMountWorkspace=true
            binder.setMount("sess-explicit-empty", Collections.<String>emptyList(),
                    KnowledgeDatasetModels.SessionRetrievalMode.TOOL_AUTO);
            assertTrue(binder.hasExplicitMount("sess-explicit-empty"));
            assertTrue(binder.getMount("sess-explicit-empty").mountedDatasetIds.isEmpty());

            // 2. Native session tool parity: kb_get_index & kb_get_wiki_page registered & executable
            assertTrue(KnowledgeSessionBinder.KNOWLEDGE_TOOL_NAMES.contains(KnowledgeMcpWikiTools.TOOL_GET_INDEX));
            assertTrue(KnowledgeSessionBinder.KNOWLEDGE_TOOL_NAMES.contains(KnowledgeMcpWikiTools.TOOL_GET_WIKI_PAGE));

            AgentToolRegistry reg = binder.createToolRegistry(() -> "sess-new-1");
            List<String> toolNames = new ArrayList<String>();
            for (Object obj : reg.getTools()) {
                JsonNode n = CliJson.parseObjectOrNull(CliJson.toJson(obj));
                if (n != null && n.has("function")) {
                    toolNames.add(n.get("function").get("name").asText());
                }
            }
            assertTrue(toolNames.contains("kb_get_index"));
            assertTrue(toolNames.contains("kb_get_wiki_page"));

            ToolExecutor exec = binder.createToolExecutor(() -> "sess-new-1", null);
            String idxText = exec.execute(AgentToolCall.builder().name("kb_get_index").arguments("{}").build());
            assertTrue("Native kb_get_index should return structural INDEX.md: " + idxText,
                    idxText.contains("System Architecture"));
            String pageText = exec.execute(AgentToolCall.builder()
                    .name("kb_get_wiki_page").arguments("{\"slug\":\"system-architecture\"}").build());
            assertTrue("Native kb_get_wiki_page should return page content: " + pageText,
                    pageText.contains("System Architecture"));

            // 3. KV-Cache-Safe Append-Only <system-reminder> Delta across turns
            final String staticSystemPrompt = "You are a helpful AI coding assistant.";
            String systemPromptSnapshot = staticSystemPrompt;

            // Turn 1: wiki is at rev 1 -> emits 1-2 line <system-reminder> with rev 1
            StringBuilder turn1 = new StringBuilder();
            binder.appendPreRetrievalContext("sess-new-1", "How do services communicate?", turn1, null);
            String t1Str = turn1.toString();
            assertTrue("Turn 1 must emit <system-reminder> for rev 1: " + t1Str,
                    t1Str.contains("<system-reminder>") && t1Str.contains("ws-auto-kb") && t1Str.contains("rev 1"));
            assertEquals("System prompt must stay 100% static", staticSystemPrompt, systemPromptSnapshot);

            // Turn 2: wiki revision unchanged (still rev 1) -> emits NOTHING!
            StringBuilder turn2 = new StringBuilder();
            binder.appendPreRetrievalContext("sess-new-1", "Follow-up question", turn2, null);
            assertFalse("Turn 2 with unchanged rev must NOT emit <system-reminder>: " + turn2.toString(),
                    turn2.toString().contains("<system-reminder>"));

            // Edit Wiki page -> bumps revision to rev 2
            Map<String, Object> edit = new LinkedHashMap<String, Object>();
            edit.put("title", "System Architecture");
            edit.put("markdownBody", "## Architecture\n\ngRPC with mTLS and Envoy sidecar proxies.");
            Map<String, Object> edited = kb.getWikiService().updatePage("ws-auto-kb", "system-architecture", edit);
            assertEquals(Integer.valueOf(2), edited.get("wikiRevision"));

            // Turn 3: wiki advanced to rev 2 -> emits Append-Only <system-reminder> Delta with rev 2!
            StringBuilder turn3 = new StringBuilder();
            binder.appendPreRetrievalContext("sess-new-1", "Check updated architecture", turn3, null);
            String t3Str = turn3.toString();
            assertTrue("Turn 3 must emit <system-reminder> for rev 2: " + t3Str,
                    t3Str.contains("<system-reminder>") && t3Str.contains("updated") && t3Str.contains("rev 2"));

            // Also verify External ACP MCP-attached turn-tail delta tracks independently per session
            String acpTurn1 = binder.appendExternalAcpWikiDelta("sess-acp-delta", "Explain mTLS");
            assertTrue(acpTurn1.startsWith("Explain mTLS"));
            assertTrue("ACP turn 1 appends delta at tail: " + acpTurn1,
                    acpTurn1.contains("<system-reminder>") && acpTurn1.contains("rev 2"));
            String acpTurn2 = binder.appendExternalAcpWikiDelta("sess-acp-delta", "Next question");
            assertEquals("ACP turn 2 with unchanged rev returns untouched prompt", "Next question", acpTurn2);
        }
    }

    @Test
    public void testDistillMergeToWikiUpdatesWikiAndProtectsHumanEditedPages() throws Exception {
        Path kbHome = temp.newFolder("kb-distill-wiki").toPath();
        Path workspace = temp.newFolder("ws-distill-wiki").toPath();
        KnowledgeStorageContext storage = new KnowledgeStorageContext(kbHome, workspace);

        try (KnowledgeBaseService kb = new KnowledgeBaseService(
                storage, new DocumentParserService(workspace), Collections.<String, String>emptyMap())) {
            KnowledgeBaseService.CreateDatasetRequest req = new KnowledgeBaseService.CreateDatasetRequest();
            req.id = "distill-kb";
            req.name = "Distill Wiki KB";
            req.scope = KnowledgeDatasetModels.DatasetScope.PERSONAL;
            kb.createDataset(req);

            // Seed a human-edited Wiki page "retry-policy"
            Map<String, Object> humanPage = new LinkedHashMap<String, Object>();
            humanPage.put("title", "Retry Policy");
            humanPage.put("aliases", Collections.singletonList("Circuit Breaker"));
            humanPage.put("markdownBody", "## Human Authored Section\n\nAlways honor Idempotency-Key header.");
            kb.getWikiService().updatePage("distill-kb", "retry-policy", humanPage);

            // Commit two approved Distill candidates with mergeToWiki=true:
            // 1) Matches existing human-edited page "Retry Policy" (must preserve human prose & append safely)
            // 2) Brand new topic "Maven UTF-8" (creates a new Wiki page)
            KnowledgeDistillModels.DistillCandidateView c1 = new KnowledgeDistillModels.DistillCandidateView();
            c1.candidateId = "kc-retry-1";
            c1.title = "Retry Policy";
            c1.question = "What backoff should Retry Policy use?";
            c1.canonicalAnswer = "Use exponential backoff starting at 200ms with full jitter.";
            c1.applicabilityEntities = Collections.singletonList("Retry Policy");
            c1.layer = "VERIFIED_QA";
            c1.selected = Boolean.TRUE;

            KnowledgeDistillModels.DistillCandidateView c2 = new KnowledgeDistillModels.DistillCandidateView();
            c2.candidateId = "kc-maven-1";
            c2.title = "Maven UTF-8";
            c2.question = "How to force UTF-8 in Maven javac?";
            c2.canonicalAnswer = "Configure project.build.sourceEncoding=UTF-8 in pom.xml.";
            c2.applicabilityEntities = Collections.singletonList("Maven UTF-8");
            c2.layer = "EXPERIENCE";
            c2.selected = Boolean.TRUE;

            KnowledgeDistillModels.DistillCommitRequest commitReq = new KnowledgeDistillModels.DistillCommitRequest();
            commitReq.datasetId = "distill-kb";
            commitReq.sourceSessionId = "sess-distill-v3";
            commitReq.mergeToWiki = true;
            commitReq.candidates = java.util.Arrays.asList(c1, c2);

            KnowledgeDistillModels.DistillCommitResponse resp = kb.getDistillService().commit(commitReq);
            assertEquals(2, resp.committedCount);
            assertTrue("Expected wikiMerged=true", resp.wikiMerged);
            assertNotNull(resp.wikiRevision);
            assertTrue(resp.wikiRevision.intValue() >= 2);
            assertNotNull(resp.touchedWikiSlugs);
            assertTrue(resp.touchedWikiSlugs.contains("retry-policy"));
            assertNotNull(resp.preservedHumanPages);
            assertTrue("Human-edited page must be tracked in preservedHumanPages",
                    resp.preservedHumanPages.contains("retry-policy"));

            Map<String, Object> retryAfter = kb.getWikiService().getPage("distill-kb", "retry-policy", false);
            assertEquals(Boolean.TRUE, retryAfter.get("humanEdited"));
            String body = String.valueOf(retryAfter.get("markdownBody"));
            assertTrue("Human prose must remain intact", body.contains("Always honor Idempotency-Key header."));
            assertTrue("Distilled knowledge should be appended safely", body.contains("exponential backoff starting at 200ms"));
        }
    }
}

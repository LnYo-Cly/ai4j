package io.github.lnyocly.ai4j.agent.rag;

import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.agent.tool.TraceableToolExecutor;
import io.github.lnyocly.ai4j.vector.store.FilterExpression;
import org.junit.Assert;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class KnowledgeGrepToolTest {

    @Test
    public void shouldGrepNormalizedDocumentsWithModesContextAndAclFiltering() throws Exception {
        final List<KnowledgeGrepDataSource.KnowledgeDocumentText> docs = Arrays.asList(
                KnowledgeGrepDataSource.KnowledgeDocumentText.builder()
                        .datasetId("ds-1")
                        .documentId("doc-auth")
                        .sourceName("auth-spec.pdf")
                        .title("Auth Spec")
                        .content("Section 1\nERR_TOKEN_EXPIRED (401) triggers refresh\nRetry once\nERR_TOKEN_EXPIRED logged\n")
                        .metadata(Collections.<String, Object>singletonMap("tenant", "alpha"))
                        .build(),
                KnowledgeGrepDataSource.KnowledgeDocumentText.builder()
                        .datasetId("ds-1")
                        .documentId("doc-secret")
                        .sourceName("beta-only.pdf")
                        .title("Beta Only")
                        .content("ERR_TOKEN_EXPIRED secret beta details\n")
                        .metadata(Collections.<String, Object>singletonMap("tenant", "beta"))
                        .build()
        );

        KnowledgeGrepDataSource source = new KnowledgeGrepDataSource() {
            @Override
            public List<KnowledgeDocumentText> listDocuments() {
                return docs;
            }
        };

        RagToolset toolset = RagToolset.builder()
                .knowledgeGrepDataSource(source)
                .filterExpression(FilterExpression.eq("tenant", "alpha"))
                .build();

        Assert.assertEquals(1, toolset.tools().size());
        Assert.assertEquals(KnowledgeGrepTool.DEFAULT_TOOL_NAME, toolset.tools().get(0).getFunction().getName());

        TraceableToolExecutor exec = toolset.executor();

        // 1. Content mode with fixed_strings + context_lines + ACL isolation
        String contentOut = exec.execute(AgentToolCall.builder()
                .name(KnowledgeGrepTool.DEFAULT_TOOL_NAME)
                .arguments("{\"pattern\":\"ERR_TOKEN_EXPIRED (401)\",\"fixed_strings\":true,\"context_lines\":1}")
                .build());
        Assert.assertTrue(contentOut.contains("[S1] auth-spec.pdf"));
        Assert.assertTrue(contentOut.contains("Section 1"));
        Assert.assertTrue(contentOut.contains("Retry once"));
        Assert.assertFalse("Beta tenant document must be filtered out", contentOut.contains("beta-only.pdf"));

        KnowledgeGrepTool.GrepTrace trace = (KnowledgeGrepTool.GrepTrace) exec.lastTrace();
        Assert.assertNotNull(trace);
        Assert.assertEquals(1, trace.getDocumentsSearched());
        Assert.assertEquals(1, trace.getTotalMatches());

        // 2. Count mode
        String countOut = exec.execute(AgentToolCall.builder()
                .name(KnowledgeGrepTool.DEFAULT_TOOL_NAME)
                .arguments("{\"pattern\":\"ERR_TOKEN_EXPIRED\",\"output_mode\":\"count\"}")
                .build());
        Assert.assertTrue(countOut.contains("count=2"));

        // 3. files_with_matches mode
        String filesOut = exec.execute(AgentToolCall.builder()
                .name(KnowledgeGrepTool.DEFAULT_TOOL_NAME)
                .arguments("{\"pattern\":\"err_token_expired\",\"case_insensitive\":true,\"output_mode\":\"files_with_matches\"}")
                .build());
        Assert.assertTrue(filesOut.contains("auth-spec.pdf"));
        Assert.assertFalse(filesOut.contains("beta-only.pdf"));
    }

    @Test
    public void shouldReportExactTruncationCountsWithoutOffByOneAcrossAllModes() {
        List<KnowledgeGrepDataSource.KnowledgeDocumentText> docs = Arrays.asList(
                KnowledgeGrepDataSource.KnowledgeDocumentText.builder()
                        .datasetId("ds").documentId("d1").sourceName("d1.txt")
                        .content("KEY_X a\nKEY_X b\nKEY_X c").build(),
                KnowledgeGrepDataSource.KnowledgeDocumentText.builder()
                        .datasetId("ds").documentId("d2").sourceName("d2.txt")
                        .content("KEY_X d\nKEY_X e").build(),
                KnowledgeGrepDataSource.KnowledgeDocumentText.builder()
                        .datasetId("ds").documentId("d3").sourceName("d3.txt")
                        .content("KEY_X f").build());

        KnowledgeGrepTool.GrepOutcome content = KnowledgeGrepTool.grepDocuments(
                docs, "KEY_X", null, false, true, 0, "content", 2, null);
        Assert.assertTrue(content.truncated);
        Assert.assertEquals(2, content.items.size());
        Assert.assertEquals(2, content.totalMatches);
        Assert.assertEquals(1, content.documentsMatched);

        KnowledgeGrepTool.GrepOutcome files = KnowledgeGrepTool.grepDocuments(
                docs, "KEY_X", null, false, true, 0, "files_with_matches", 2, null);
        Assert.assertTrue(files.truncated);
        Assert.assertEquals(2, files.items.size());
        Assert.assertEquals(2, files.documentsMatched);
        Assert.assertEquals(2, files.totalMatches);

        KnowledgeGrepTool.GrepOutcome counts = KnowledgeGrepTool.grepDocuments(
                docs, "KEY_X", null, false, true, 0, "count", 2, null);
        Assert.assertTrue(counts.truncated);
        Assert.assertEquals(2, counts.items.size());
        Assert.assertEquals(2, counts.documentsMatched);
        Assert.assertEquals(5, counts.totalMatches);
    }
}

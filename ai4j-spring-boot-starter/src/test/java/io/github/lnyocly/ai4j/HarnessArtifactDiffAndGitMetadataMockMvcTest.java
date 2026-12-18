package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessControlPlaneProtocol;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessSubmissionSpec;
import io.github.lnyocly.ai4j.harness.SubmissionRecord;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.auth.TenantRole;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MockMvc contract tests for PR/CI metadata on submissions/reviews and hard
 * {@code 2000 lines / 2MB} diff truncation plus binary artifact skipping.
 */
public class HarnessArtifactDiffAndGitMetadataMockMvcTest {

    private HarnessCollaborationTestFixture fixture;
    private String submitterToken;
    private String reviewerToken;
    private String ownerToken;

    @Before
    public void setUp() throws Exception {
        fixture = new HarnessCollaborationTestFixture();
        submitterToken = fixture.registerUser("tenant-a", "alice-dev", "user-alice-dev", TenantRole.WORK_OWNER);
        reviewerToken = fixture.registerUser("tenant-a", "bob-rev", "user-bob-rev", TenantRole.WORK_OWNER);
        ownerToken = fixture.registerUser("tenant-a", "carol-owner", "user-carol-owner", TenantRole.WORK_OWNER);
        fixture.createWorkAndTask("tenant-a", "work-diff-1", "task-diff-1", "repo/diff");
        fixture.createWorkAndTask("tenant-a", "work-diff-2", "task-diff-2", "repo/diff");
        fixture.createWorkAndTask("tenant-a", "work-diff-3", "task-diff-3", "repo/diff");
    }

    @After
    public void tearDown() throws Exception {
        if (fixture != null) {
            fixture.close();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void submissionAndReviewCarryPrCiMetadataAndTruncateOversizedDiffSafely() throws Exception {
        Map<String, Object> submitReq = new LinkedHashMap<String, Object>();
        submitReq.put("completionClaim", "Implemented downlink control and shared ledger");
        submitReq.put("verificationNotes", "mvn test passed");
        submitReq.put("commitSha", "1111111111111111111111111111111111111111");
        submitReq.put("diffText", "--- a/App.java\n+++ b/App.java\n+delta");
        submitReq.put("prUrl", "https://github.com/example/ai4j-sdk/pull/42");
        submitReq.put("headCommitSha", "1111111111111111111111111111111111111111");
        submitReq.put("baseCommitSha", "0000000000000000000000000000000000000000");
        submitReq.put("ciStatus", "PENDING");
        submitReq.put("mergeStateStatus", "BLOCKED");

        MvcResult submitRes = fixture.mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/tasks/task-diff-1/submit")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + submitterToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-diff-submit-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(submitReq)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> submitBody = fixture.json(submitRes);
        String submissionId = String.valueOf(submitBody.get("submissionId"));
        Assert.assertFalse(submissionId.isEmpty());
        Assert.assertEquals("https://github.com/example/ai4j-sdk/pull/42", submitBody.get("prUrl"));
        Assert.assertEquals("1111111111111111111111111111111111111111", submitBody.get("headCommitSha"));
        Assert.assertEquals("0000000000000000000000000000000000000000", submitBody.get("baseCommitSha"));
        Assert.assertEquals("PENDING", submitBody.get("ciStatus"));
        Assert.assertEquals("BLOCKED", submitBody.get("mergeStateStatus"));
        Map<String, Object> submitGitMeta = (Map<String, Object>) submitBody.get("gitMetadata");
        Assert.assertEquals("https://github.com/example/ai4j-sdk/pull/42", submitGitMeta.get("prUrl"));

        MvcResult detailRes = fixture.mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/submissions/" + submissionId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewerToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> detailBody = fixture.json(detailRes);
        Assert.assertEquals("https://github.com/example/ai4j-sdk/pull/42", detailBody.get("prUrl"));
        Assert.assertEquals("PENDING", detailBody.get("ciStatus"));
        Assert.assertEquals("BLOCKED", detailBody.get("mergeStateStatus"));

        // Review mutates CI/merge status and response still carries full PR/CI metadata.
        Map<String, Object> reviewReq = new LinkedHashMap<String, Object>();
        reviewReq.put("verdict", "APPROVED");
        reviewReq.put("summary", "Independent review passed");
        reviewReq.put("rationale", "Tests cover invariants");
        reviewReq.put("ciStatus", "SUCCESS");
        reviewReq.put("mergeStateStatus", "CLEAN");
        MvcResult reviewRes = fixture.mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/submissions/" + submissionId + "/reviews")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewerToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-diff-review-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(reviewReq)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> reviewBody = fixture.json(reviewRes);
        Assert.assertEquals("https://github.com/example/ai4j-sdk/pull/42", reviewBody.get("prUrl"));
        Assert.assertEquals("SUCCESS", reviewBody.get("ciStatus"));
        Assert.assertEquals("CLEAN", reviewBody.get("mergeStateStatus"));
        Map<String, Object> reviewGitMeta = (Map<String, Object>) reviewBody.get("gitMetadata");
        Assert.assertEquals("SUCCESS", reviewGitMeta.get("ciStatus"));

        // Oversized diff (>2000 lines AND >2MB) is hard-truncated without OOM.
        StringBuilder huge = new StringBuilder(2_600_000);
        String padding = repeat('x', 900);
        for (int i = 0; i < 2600; i++) {
            huge.append("+line-").append(i).append(' ').append(padding).append('\n');
        }
        String hugeDiffText = huge.toString();
        Assert.assertTrue(hugeDiffText.length() > HarnessSubmissionDiffSupport.MAX_DIFF_BYTES);
        String hugeSubmissionId;
        try (TenantContext.Scope ignored = TenantContext.open("tenant-a")) {
            SubmissionRecord hugeSubmission = fixture.gateway.submitTask("task-diff-2", null,
                    HarnessSubmissionSpec.builder()
                            .completionClaim("Huge diff submission")
                            .diffText(hugeDiffText)
                            .build(),
                    HarnessActor.owner("user-alice-dev"));
            hugeSubmissionId = hugeSubmission.getSubmissionId();
        }

        long before = System.currentTimeMillis();
        MvcResult hugeDiffRes = fixture.mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/submissions/" + hugeSubmissionId + "/diff")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewerToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        long elapsed = System.currentTimeMillis() - before;
        Map<String, Object> hugeDiffBody = fixture.json(hugeDiffRes);
        Assert.assertEquals(Boolean.TRUE, hugeDiffBody.get("truncated"));
        List<String> reasons = (List<String>) hugeDiffBody.get("truncationReasons");
        Assert.assertTrue(reasons.contains("LINES"));
        Assert.assertTrue(reasons.contains("BYTES"));
        String truncatedText = String.valueOf(hugeDiffBody.get("diffText"));
        Assert.assertTrue("returned byte count must be <= 2MB",
                ((Number) hugeDiffBody.get("returnedByteCount")).longValue()
                        <= HarnessSubmissionDiffSupport.MAX_DIFF_BYTES);
        Assert.assertTrue("diffText UTF-8 bytes must be <= 2MB",
                truncatedText.getBytes(StandardCharsets.UTF_8).length
                        <= HarnessSubmissionDiffSupport.MAX_DIFF_BYTES);
        Assert.assertTrue("returned line count must be <= 2000",
                ((Number) hugeDiffBody.get("returnedLineCount")).intValue()
                        <= HarnessSubmissionDiffSupport.MAX_DIFF_LINES);
        Assert.assertTrue(((Number) hugeDiffBody.get("originalLineCount")).intValue() > 2000);
        Assert.assertTrue(((Number) hugeDiffBody.get("originalByteCount")).longValue()
                > HarnessSubmissionDiffSupport.MAX_DIFF_BYTES);
        Assert.assertTrue("diff truncation should stay fast and not OOM; elapsed=" + elapsed,
                elapsed < 15_000L);

        // Line-only overflow is also truncated with LINES reason.
        StringBuilder lineOnly = new StringBuilder();
        for (int i = 0; i < 2400; i++) {
            lineOnly.append("+short-line-").append(i).append('\n');
        }
        String lineSubmissionId;
        try (TenantContext.Scope ignored = TenantContext.open("tenant-a")) {
            SubmissionRecord lineSubmission = fixture.gateway.submitTask("task-diff-3", null,
                    HarnessSubmissionSpec.builder()
                            .completionClaim("Line overflow submission")
                            .diffText(lineOnly.toString())
                            .build(),
                    HarnessActor.owner("user-alice-dev"));
            lineSubmissionId = lineSubmission.getSubmissionId();
        }
        MvcResult lineDiffRes = fixture.mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/submissions/" + lineSubmissionId + "/diff")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewerToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> lineDiffBody = fixture.json(lineDiffRes);
        Assert.assertEquals(Boolean.TRUE, lineDiffBody.get("truncated"));
        Assert.assertTrue(((List<String>) lineDiffBody.get("truncationReasons")).contains("LINES"));
        Assert.assertTrue(((Number) lineDiffBody.get("returnedLineCount")).intValue()
                <= HarnessSubmissionDiffSupport.MAX_DIFF_LINES);
        Assert.assertFalse(String.valueOf(lineDiffBody.get("diffText")).contains("+short-line-2399"));

        // Binary artifact is skipped from synthesized diff text and reported explicitly.
        String binSubmissionId;
        try (TenantContext.Scope ignored = TenantContext.open("tenant-a")) {
            SubmissionRecord binSubmission = fixture.gateway.submitTask("task-diff-2", null,
                    HarnessSubmissionSpec.builder()
                            .completionClaim("Binary artifact submission")
                            .build(),
                    HarnessActor.owner("user-alice-dev"));
            binSubmissionId = binSubmission.getSubmissionId();
        }
        byte[] pngBytes = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x01};
        Map<String, Object> uploadBin = new LinkedHashMap<String, Object>();
        uploadBin.put("artifactId", "art-bin-diff-1");
        uploadBin.put("taskId", "task-diff-2");
        uploadBin.put("submissionId", binSubmissionId);
        uploadBin.put("name", "diagram.png");
        uploadBin.put("contentType", "image/png");
        uploadBin.put("contentBase64", Base64.getEncoder().encodeToString(pngBytes));
        uploadBin.put("availabilityScope", "CENTER_PUBLISHED");
        fixture.mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/artifacts/upload")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + submitterToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(uploadBin)))
                .andExpect(MockMvcResultMatchers.status().isOk());

        Map<String, Object> uploadText = new LinkedHashMap<String, Object>();
        uploadText.put("artifactId", "art-text-diff-1");
        uploadText.put("taskId", "task-diff-2");
        uploadText.put("submissionId", binSubmissionId);
        uploadText.put("name", "notes.txt");
        uploadText.put("contentType", "text/plain");
        uploadText.put("contentBase64", Base64.getEncoder().encodeToString("hello diff".getBytes(StandardCharsets.UTF_8)));
        uploadText.put("availabilityScope", "CENTER_PUBLISHED");
        fixture.mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/artifacts/upload")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + submitterToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(uploadText)))
                .andExpect(MockMvcResultMatchers.status().isOk());

        MvcResult binDiffRes = fixture.mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/submissions/" + binSubmissionId + "/diff")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewerToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> binDiffBody = fixture.json(binDiffRes);
        Assert.assertEquals(Boolean.TRUE, binDiffBody.get("binarySkipped"));
        List<Map<String, Object>> binarySkipped =
                (List<Map<String, Object>>) binDiffBody.get("binaryArtifactsSkipped");
        Assert.assertEquals(1, binarySkipped.size());
        Assert.assertEquals("diagram.png", binarySkipped.get(0).get("name"));
        String binDiffText = String.valueOf(binDiffBody.get("diffText"));
        Assert.assertTrue("text artifact remains in synthesized diff text", binDiffText.contains("notes.txt"));
        Assert.assertFalse("binary artifact must be skipped from diff text", binDiffText.contains("diagram.png"));
    }

    private static String repeat(char ch, int count) {
        StringBuilder sb = new StringBuilder(count);
        for (int i = 0; i < count; i++) {
            sb.append(ch);
        }
        return sb.toString();
    }
}

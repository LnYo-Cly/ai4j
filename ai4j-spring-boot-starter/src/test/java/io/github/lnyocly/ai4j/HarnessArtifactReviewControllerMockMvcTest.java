package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.harness.ArtifactAvailabilityScope;
import io.github.lnyocly.ai4j.harness.ArtifactStoreService;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessBlobStore;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessContract;
import io.github.lnyocly.ai4j.harness.HarnessControlPlaneProtocol;
import io.github.lnyocly.ai4j.harness.HarnessExecutionOutcome;
import io.github.lnyocly.ai4j.harness.HarnessExecutionSpec;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessSqlDialect;
import io.github.lnyocly.ai4j.harness.HarnessTaskSpec;
import io.github.lnyocly.ai4j.harness.JdbcHarnessStore;
import io.github.lnyocly.ai4j.harness.LocalHarnessBlobStore;
import io.github.lnyocly.ai4j.harness.TaskRecord;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.VersionedGovernanceSupport;
import io.github.lnyocly.ai4j.harness.WitnessResult;
import io.github.lnyocly.ai4j.harness.WitnessRunSpec;
import io.github.lnyocly.ai4j.harness.auth.AuthCapabilityManifest;
import io.github.lnyocly.ai4j.harness.auth.AuthCredentials;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.AuthSession;
import io.github.lnyocly.ai4j.harness.auth.DirectoryResolver;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.IdentityProvider;
import io.github.lnyocly.ai4j.harness.auth.JdbcRbacAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.KernelGovernanceGuard;
import io.github.lnyocly.ai4j.harness.auth.TenantRole;
import io.github.lnyocly.ai4j.harness.fleet.FleetCenterService;
import io.github.lnyocly.ai4j.harness.fleet.JdbcNodeOnboardingStore;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Full MockMvc HTTP contract verification for W10 ({@code T11}, {@code T16}, {@code T17})
 * across {@link HarnessArtifactReviewController} and {@link HarnessCenterController}:
 * artifact upload/meta/content byte fidelity, {@code 409 ARTIFACT_LOCAL_ONLY},
 * {@code 403 SELF_REVIEW_FORBIDDEN}, {@code 409 STALE_SUBMISSION_VERSION} with v1 read preservation,
 * {@code 412 GATE_UNSATISFIED}, idempotent completion readback, and tenant/role isolation.
 */
public class HarnessArtifactReviewControllerMockMvcTest {

    private static final String TENANT_A = "tenant-a";
    private static final String TENANT_B = "tenant-b";

    private Path tempDir;
    private DataSource dataSource;
    private JdbcHarnessStore store;
    private HarnessCommandGateway gateway;
    private ArtifactStoreService artifactStoreService;
    private JdbcRbacAuthorizer rbac;
    private HarnessAuthorizer authorizer;
    private MockMvc mockMvc;
    private TestIdp idp;

    private String submitterToken;
    private String reviewerToken;
    private String ownerToken;
    private String observerToken;
    private String tenantBToken;

    @Before
    public void setUp() throws Exception {
        tempDir = Files.createTempDirectory("ai4j-w10-mvc-");
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:w10_mvc_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");
        this.dataSource = ds;

        AiHarnessProperties properties = new AiHarnessProperties();
        properties.setMode("center");
        properties.setHarnessId("center-w10");
        properties.setMultiTenant(true);
        properties.getWeb().setEnabled(true);
        properties.getWeb().setBasePath("/api/harness");

        HarnessContract contract = HarnessContract.builder()
                .requiresIndependentReview(true)
                .requiresApprovedReview(true)
                .requiresContentPinnedConsent(true)
                .requiresCompletionEvidence(false)
                .requiredWitnessGate("mvn-verify")
                .build();

        this.store = JdbcHarnessStore.multiTenant(dataSource, "center-w10");
        this.gateway = new HarnessCommandGateway(store, contract, HarnessActor.agent("center"));
        this.gateway.setBlobStore(new LocalHarnessBlobStore(tempDir.resolve("blobs")));
        this.artifactStoreService = new ArtifactStoreService(gateway);

        FleetCenterService fleetCenter = new FleetCenterService(gateway);
        this.rbac = new JdbcRbacAuthorizer(dataSource, HarnessSqlDialect.detect(dataSource), true, true);
        this.authorizer = KernelGovernanceGuard.wrap(rbac);
        JdbcNodeOnboardingStore onboardingStore = new JdbcNodeOnboardingStore(
                dataSource, HarnessSqlDialect.detect(dataSource), "center-w10", authorizer);
        HarnessCenterSseHub sseHub = new HarnessCenterSseHub(0L);
        this.idp = new TestIdp();

        HarnessCenterController centerController = new HarnessCenterController(
                gateway, fleetCenter, properties, sseHub, onboardingStore,
                authorizer, Collections.<IdentityProvider>singletonList(idp),
                Collections.<DirectoryResolver>emptyList(), null, null);
        HarnessArtifactReviewController artifactReviewController = new HarnessArtifactReviewController(
                gateway, fleetCenter, properties, sseHub, onboardingStore,
                authorizer, Collections.<IdentityProvider>singletonList(idp),
                Collections.<DirectoryResolver>emptyList(), null, null, artifactStoreService);

        this.mockMvc = MockMvcBuilders.standaloneSetup(centerController, artifactReviewController).build();

        this.submitterToken = registerUser(TENANT_A, "alice-dev", "Alice Dev", TenantRole.WORK_OWNER);
        this.reviewerToken = registerUser(TENANT_A, "bob-rev", "Bob Reviewer", TenantRole.WORK_OWNER);
        this.ownerToken = registerUser(TENANT_A, "carol-owner", "Carol Owner", TenantRole.WORK_OWNER);
        this.observerToken = registerUser(TENANT_A, "dave-obs", "Dave Observer", TenantRole.OBSERVER);
        this.tenantBToken = registerUser(TENANT_B, "eve-other", "Eve Other", TenantRole.TENANT_ADMIN);
    }

    @After
    public void tearDown() throws Exception {
        TenantContext.clear();
        if (tempDir != null && Files.exists(tempDir)) {
            Files.walk(tempDir)
                    .sorted(Comparator.reverseOrder())
                    .forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (Exception ignored) {
                            // Best-effort cleanup.
                        }
                    });
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void crossMachineArtifactUploadDownloadLocalOnlyGuardAndIsolation() throws Exception {
        byte[] rawPayload = "cross-machine-artifact-payload-\u5b8c\u6574\u6821\u9a8c".getBytes(StandardCharsets.UTF_8);

        // 1. JSON base64 upload (CENTER_PUBLISHED)
        Map<String, Object> uploadBody = new LinkedHashMap<String, Object>();
        uploadBody.put("artifactId", "art-hub-01");
        uploadBody.put("scopeKey", "repo-m2");
        uploadBody.put("name", "build-report.md");
        uploadBody.put("contentType", "text/markdown;charset=UTF-8");
        uploadBody.put("contentBase64", Base64.getEncoder().encodeToString(rawPayload));
        uploadBody.put("availabilityScope", "CENTER_PUBLISHED");

        MvcResult upRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/artifacts/upload")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + submitterToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(uploadBody)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> upMap = HarnessJson.parseMap(upRes.getResponse().getContentAsString());
        Assert.assertEquals("art-hub-01", upMap.get("artifactId"));
        Assert.assertEquals("CENTER_PUBLISHED", upMap.get("availabilityScope"));
        Assert.assertEquals(Boolean.TRUE, upMap.get("downloadable"));
        String expectedSha = String.valueOf(upMap.get("sha256"));
        Assert.assertEquals(64, expectedSha.length());

        // 2. Reviewer on another machine reads meta & downloads byte-identical content with ETag
        MvcResult metaRes = mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/artifacts/art-hub-01/meta")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewerToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> metaMap = HarnessJson.parseMap(metaRes.getResponse().getContentAsString());
        Assert.assertEquals(expectedSha, metaMap.get("sha256"));
        Assert.assertEquals(Boolean.TRUE, metaMap.get("downloadable"));

        MvcResult contentRes = mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/artifacts/art-hub-01/content")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewerToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andExpect(MockMvcResultMatchers.header().string(HttpHeaders.ETAG, "\"" + expectedSha + "\""))
                .andExpect(MockMvcResultMatchers.header().string("X-Ai4j-Artifact-Sha256", expectedSha))
                .andReturn();
        Assert.assertArrayEquals(rawPayload, contentRes.getResponse().getContentAsByteArray());

        // 3. Raw binary upload works too
        byte[] binBytes = new byte[]{0x01, 0x02, 0x7F, (byte) 0x80, (byte) 0xFF};
        MvcResult rawUpRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/artifacts/upload")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + submitterToken)
                        .param("artifactId", "art-bin-02")
                        .param("name", "trace.bin")
                        .param("scopeKey", "repo-m2")
                        .contentType(MediaType.APPLICATION_OCTET_STREAM)
                        .content(binBytes))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Assert.assertEquals("art-bin-02", HarnessJson.parseMap(rawUpRes.getResponse().getContentAsString()).get("artifactId"));
        MvcResult binDl = mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/artifacts/art-bin-02/content")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewerToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Assert.assertArrayEquals(binBytes, binDl.getResponse().getContentAsByteArray());

        // 4. LOCAL_ONLY artifact meta succeeds with downloadable=false + remediationHint; content returns 409 ARTIFACT_LOCAL_ONLY
        Map<String, Object> localBody = new LinkedHashMap<String, Object>();
        localBody.put("artifactId", "art-local-03");
        localBody.put("scopeKey", "repo-m2");
        localBody.put("name", "local-heap.hprof");
        localBody.put("sizeBytes", Long.valueOf(8192L));
        localBody.put("availabilityScope", "LOCAL_ONLY");
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/artifacts/upload")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + submitterToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(localBody)))
                .andExpect(MockMvcResultMatchers.status().isOk());

        MvcResult localMetaRes = mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/artifacts/art-local-03/meta")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewerToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> localMeta = HarnessJson.parseMap(localMetaRes.getResponse().getContentAsString());
        Assert.assertEquals("LOCAL_ONLY", localMeta.get("availabilityScope"));
        Assert.assertEquals(Boolean.FALSE, localMeta.get("downloadable"));
        Assert.assertNotNull(localMeta.get("remediationHint"));

        MvcResult localContentRes = mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/artifacts/art-local-03/content")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewerToken))
                .andExpect(MockMvcResultMatchers.status().isConflict())
                .andReturn();
        Map<String, Object> localErr = HarnessJson.parseMap(localContentRes.getResponse().getContentAsString());
        Map<String, Object> nestedErr = (Map<String, Object>) localErr.get("error");
        Assert.assertEquals(VersionedGovernanceSupport.ERROR_ARTIFACT_LOCAL_ONLY, nestedErr.get("code"));
        List<String> actions = (List<String>) nestedErr.get("remediationActions");
        Assert.assertTrue(actions.contains("upload"));
        Assert.assertTrue(actions.contains("push"));
        Assert.assertTrue(actions.contains("export_patch"));

        // 5. Security & isolation: unauthenticated 401, OBSERVER cannot upload 403, cross-tenant 403
        mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/artifacts/art-hub-01/meta"))
                .andExpect(MockMvcResultMatchers.status().isUnauthorized());
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/artifacts/upload")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + observerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(localBody)))
                .andExpect(MockMvcResultMatchers.status().isForbidden());
        mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/artifacts/art-hub-01/content")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tenantBToken)
                        .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, TENANT_A))
                .andExpect(MockMvcResultMatchers.status().isForbidden());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void versionedReviewSelfReviewBlockStaleVersionFenceAndGateWitnessedCompletion() throws Exception {
        final String taskId = "task-w10-e2e";
        final String execId = "exec-w10-e2e";
        try (TenantContext.Scope ignored = TenantContext.open(TENANT_A)) {
            TaskRecord t = gateway.createTask(HarnessTaskSpec.builder()
                    .taskId(taskId).scopeKey("repo-m2").title("Ship W10").build(), HarnessActor.human("alice-dev"));
            ExecutionRecord e = gateway.createExecution(HarnessExecutionSpec.builder()
                    .executionId(execId).taskId(t.getTaskId()).scopeKey("repo-m2").build());
            ExecutionRecord claimed = gateway.claimExecution(e.getExecutionId(), "worker-w10", 60_000L);
            gateway.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                    .executionId(claimed.getExecutionId())
                    .leaseId(claimed.getLeaseId())
                    .fencingToken(claimed.getFencingToken())
                    .status(ExecutionStatus.SUCCEEDED)
                    .outputText("patch ready")
                    .build());
        }

        // Upload v1 artifact & submit v1
        uploadTextArtifact("art-v1-a", taskId, "patch.diff", "v1 diff content", ArtifactAvailabilityScope.CENTER_PUBLISHED);
        Map<String, Object> subV1Req = new LinkedHashMap<String, Object>();
        subV1Req.put("executionId", execId);
        subV1Req.put("completionClaim", "v1 submission");
        subV1Req.put("artifactIds", Collections.singletonList("art-v1-a"));
        subV1Req.put("diffText", "--- a/app.ts\n+++ b/app.ts\n+v1");
        MvcResult subV1Res = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/tasks/" + taskId + "/submit")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + submitterToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-sub-v1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(subV1Req)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> v1Map = HarnessJson.parseMap(subV1Res.getResponse().getContentAsString());
        String v1Id = String.valueOf(v1Map.get("submissionId"));
        String v1Digest = String.valueOf(v1Map.get("submissionDigest"));
        Assert.assertEquals(1, ((Number) v1Map.get("submissionVersion")).intValue());

        // T16: Submitter self-review MUST fail with 403 and error.code == SELF_REVIEW_FORBIDDEN
        Map<String, Object> selfRevReq = new LinkedHashMap<String, Object>();
        selfRevReq.put("verdict", "APPROVED");
        selfRevReq.put("expectedSubmissionVersion", Integer.valueOf(1));
        selfRevReq.put("submissionDigest", v1Digest);
        selfRevReq.put("findingsSummary", "self approve attempt");
        MvcResult selfRevRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/submissions/" + v1Id + "/reviews")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + submitterToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-self-rev")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(selfRevReq)))
                .andExpect(MockMvcResultMatchers.status().isForbidden())
                .andReturn();
        Map<String, Object> selfRevErr = (Map<String, Object>) HarnessJson.parseMap(
                selfRevRes.getResponse().getContentAsString()).get("error");
        Assert.assertEquals(VersionedGovernanceSupport.ERROR_SELF_REVIEW_FORBIDDEN, selfRevErr.get("code"));

        Map<String, Object> acceptance = new LinkedHashMap<String, Object>();
        acceptance.put("checkId", "delivery");
        acceptance.put("status", "PASS");
        acceptance.put("summary", "Verified submitted evidence");
        acceptance.put("submissionDigest", v1Digest);
        String acceptanceUrl = "/api/harness/submissions/" + v1Id + "/acceptances";
        mockMvc.perform(MockMvcRequestBuilders.post(acceptanceUrl)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + submitterToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "self-acceptance")
                        .contentType(MediaType.APPLICATION_JSON).content(HarnessJson.toJson(acceptance)))
                .andExpect(MockMvcResultMatchers.status().isForbidden());
        String firstAcceptance = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            String response = mockMvc.perform(MockMvcRequestBuilders.post(acceptanceUrl)
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewerToken)
                            .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "acceptance-v1")
                            .contentType(MediaType.APPLICATION_JSON).content(HarnessJson.toJson(acceptance)))
                    .andExpect(MockMvcResultMatchers.status().isOk()).andReturn().getResponse().getContentAsString();
            Map<?, ?> recorded = (Map<?, ?>) HarnessJson.parseMap(response).get("acceptance");
            Assert.assertEquals(v1Id, recorded.get("submissionId"));
            Assert.assertEquals("PASS", recorded.get("status"));
            if (attempt == 0) firstAcceptance = (String) recorded.get("acceptanceId");
            Assert.assertNotNull(firstAcceptance);
            Assert.assertEquals(firstAcceptance, recorded.get("acceptanceId"));
        }

        // Independent reviewer requests changes on v1
        Map<String, Object> reqChanges = new LinkedHashMap<String, Object>();
        reqChanges.put("verdict", "CHANGES_REQUESTED");
        reqChanges.put("expectedSubmissionVersion", Integer.valueOf(1));
        reqChanges.put("submissionDigest", v1Digest);
        reqChanges.put("findingsSummary", "add null check");
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/submissions/" + v1Id + "/reviews")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewerToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-rev-v1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(reqChanges)))
                .andExpect(MockMvcResultMatchers.status().isOk());

        // Upload v2 artifact & submit v2
        uploadTextArtifact("art-v2-a", taskId, "patch.diff", "v2 diff content with null check",
                ArtifactAvailabilityScope.CENTER_PUBLISHED);
        uploadTextArtifact("art-v2-local", taskId, "local.log", null, ArtifactAvailabilityScope.LOCAL_ONLY);
        Map<String, Object> subV2Req = new LinkedHashMap<String, Object>();
        subV2Req.put("executionId", execId);
        subV2Req.put("completionClaim", "v2 submission with null check");
        subV2Req.put("artifactIds", Arrays.asList("art-v2-a", "art-v2-local"));
        subV2Req.put("diffText", "--- a/app.ts\n+++ b/app.ts\n-v1\n+v2");
        MvcResult subV2Res = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/tasks/" + taskId + "/submit")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + submitterToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-sub-v2")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(subV2Req)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> v2Map = HarnessJson.parseMap(subV2Res.getResponse().getContentAsString());
        String v2Id = String.valueOf(v2Map.get("submissionId"));
        String v2Digest = String.valueOf(v2Map.get("submissionDigest"));
        mockMvc.perform(MockMvcRequestBuilders.post(acceptanceUrl)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewerToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "acceptance-stale")
                        .contentType(MediaType.APPLICATION_JSON).content(HarnessJson.toJson(acceptance)))
                .andExpect(MockMvcResultMatchers.status().isConflict());
        Assert.assertEquals(2, ((Number) v2Map.get("submissionVersion")).intValue());
        Assert.assertEquals(v1Id, v2Map.get("previousSubmissionId"));

        // T16: Stale v1 review, consent, and complete MUST return 409 STALE_SUBMISSION_VERSION
        Map<String, Object> staleRev = new LinkedHashMap<String, Object>();
        staleRev.put("verdict", "APPROVED");
        staleRev.put("expectedSubmissionVersion", Integer.valueOf(1));
        staleRev.put("submissionDigest", v1Digest);
        MvcResult staleRevRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/submissions/" + v1Id + "/reviews")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewerToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-stale-rev")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(staleRev)))
                .andExpect(MockMvcResultMatchers.status().isConflict())
                .andReturn();
        Map<String, Object> staleErr = (Map<String, Object>) HarnessJson.parseMap(
                staleRevRes.getResponse().getContentAsString()).get("error");
        Assert.assertEquals(VersionedGovernanceSupport.ERROR_STALE_SUBMISSION_VERSION, staleErr.get("code"));
        Assert.assertEquals(1, ((Number) staleErr.get("submittedVersion")).intValue());
        Assert.assertEquals(2, ((Number) staleErr.get("currentVersion")).intValue());
        Assert.assertEquals(v2Id, staleErr.get("currentSubmissionId"));

        Map<String, Object> staleConsent = new LinkedHashMap<String, Object>();
        staleConsent.put("approved", Boolean.TRUE);
        staleConsent.put("submissionDigest", v1Digest);
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/submissions/" + v1Id + "/consents")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-stale-consent")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(staleConsent)))
                .andExpect(MockMvcResultMatchers.status().isConflict());

        Map<String, Object> staleComplete = new LinkedHashMap<String, Object>();
        staleComplete.put("submissionId", v1Id);
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/tasks/" + taskId + "/complete")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-stale-complete")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(staleComplete)))
                .andExpect(MockMvcResultMatchers.status().isConflict());

        // T16: v1 history & artifacts MUST stay readable after v2 supersedes v1; v2 diff works
        MvcResult v1DetailRes = mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/submissions/" + v1Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewerToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> v1Detail = HarnessJson.parseMap(v1DetailRes.getResponse().getContentAsString());
        Assert.assertEquals(Boolean.FALSE, v1Detail.get("isCurrentSubmission"));
        Assert.assertEquals(v2Id, v1Detail.get("supersededBySubmissionId"));

        MvcResult v1ArtsRes = mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/submissions/" + v1Id + "/artifacts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewerToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Assert.assertEquals(1, ((Number) HarnessJson.parseMap(v1ArtsRes.getResponse().getContentAsString()).get("count")).intValue());

        MvcResult v2DiffRes = mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/submissions/" + v2Id + "/diff")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewerToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> v2Diff = HarnessJson.parseMap(v2DiffRes.getResponse().getContentAsString());
        Assert.assertEquals(v1Id, v2Diff.get("fromSubmissionId"));
        Assert.assertEquals(v2Id, v2Diff.get("toSubmissionId"));
        Assert.assertTrue(String.valueOf(v2Diff.get("diffText")).contains("+v2"));

        // T17: Attempt complete on v2 before review/consent/witness -> 412 GATE_UNSATISFIED
        Map<String, Object> completeV2 = new LinkedHashMap<String, Object>();
        completeV2.put("submissionId", v2Id);
        completeV2.put("expectedSubmissionVersion", Integer.valueOf(2));
        completeV2.put("submissionDigest", v2Digest);
        MvcResult blockedRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/tasks/" + taskId + "/complete")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-complete-blocked")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(completeV2)))
                .andExpect(MockMvcResultMatchers.status().isPreconditionFailed())
                .andReturn();
        Map<String, Object> blockedErr = (Map<String, Object>) HarnessJson.parseMap(
                blockedRes.getResponse().getContentAsString()).get("error");
        Assert.assertEquals(VersionedGovernanceSupport.ERROR_GATE_UNSATISFIED, blockedErr.get("code"));
        List<String> missingGates = (List<String>) blockedErr.get("missingGates");
        Assert.assertTrue(missingGates.contains("independent_review"));
        Assert.assertTrue(missingGates.contains("owner_consent"));
        Assert.assertTrue(missingGates.contains("witness:mvn-verify"));

        // Satisfy independent review + owner consent + witness gate
        Map<String, Object> approveV2 = new LinkedHashMap<String, Object>();
        approveV2.put("verdict", "APPROVED");
        approveV2.put("expectedSubmissionVersion", Integer.valueOf(2));
        approveV2.put("submissionDigest", v2Digest);
        approveV2.put("findingsSummary", "v2 looks solid");
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/submissions/" + v2Id + "/reviews")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewerToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-rev-v2")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(approveV2)))
                .andExpect(MockMvcResultMatchers.status().isOk());

        Map<String, Object> consentV2 = new LinkedHashMap<String, Object>();
        consentV2.put("approved", Boolean.TRUE);
        consentV2.put("expectedSubmissionVersion", Integer.valueOf(2));
        consentV2.put("submissionDigest", v2Digest);
        consentV2.put("rationale", "owner consent granted");
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/submissions/" + v2Id + "/consents")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-consent-v2")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(consentV2)))
                .andExpect(MockMvcResultMatchers.status().isOk());

        try (TenantContext.Scope ignored = TenantContext.open(TENANT_A)) {
            gateway.witnessRerun(WitnessRunSpec.builder()
                    .taskId(taskId).executionId(execId).gateName("mvn-verify").command("mvn test").build(),
                    req -> WitnessResult.builder().passed(true).exitCode(0).output("mvn green").summary("mvn-verify passed").build(),
                    HarnessActor.system("ci-witness"));
        }

        // T17: Complete succeeds with authoritative status, autoMerged=false, autoPublished=false
        MvcResult okCompleteRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/tasks/" + taskId + "/complete")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-complete-ok")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(completeV2)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> okComplete = HarnessJson.parseMap(okCompleteRes.getResponse().getContentAsString());
        Assert.assertEquals("COMPLETED", okComplete.get("status"));
        Assert.assertEquals(Boolean.TRUE, okComplete.get("completed"));
        Assert.assertEquals(Boolean.FALSE, okComplete.get("autoMerged"));
        Assert.assertEquals(Boolean.FALSE, okComplete.get("autoPublished"));
        Assert.assertNotNull(okComplete.get("completedAtEpochMs"));

        // T17: Idempotent replay after delayed/dropped receipt returns identical COMPLETED result
        MvcResult replayCompleteRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/tasks/" + taskId + "/complete")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-complete-ok")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(completeV2)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> replayComplete = HarnessJson.parseMap(replayCompleteRes.getResponse().getContentAsString());
        Assert.assertEquals("COMPLETED", replayComplete.get("status"));
        Assert.assertEquals(Boolean.TRUE, replayComplete.get("idempotentReplay"));

        // Authoritative readback on GET /submissions/{v2} and GET /tasks/{taskId}
        MvcResult readSub = mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/submissions/" + v2Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> readSubMap = HarnessJson.parseMap(readSub.getResponse().getContentAsString());
        Assert.assertEquals(Boolean.TRUE, readSubMap.get("completed"));
        Assert.assertEquals("COMPLETED", readSubMap.get("status"));

        MvcResult readTask = mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/tasks/" + taskId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> readTaskMap = HarnessJson.parseMap(readTask.getResponse().getContentAsString());
        Assert.assertEquals("COMPLETED", readTaskMap.get("status"));
        Assert.assertEquals(Boolean.TRUE, readTaskMap.get("completed"));
    }

    @Test
    @SuppressWarnings("unchecked")
    public void postSubmissionArtifactUploadRecomputesDigestAndWireDtosMatchContract() throws Exception {
        final String taskId = "task-w10-f1-f2";
        final String execId = "exec-w10-f1-f2";
        try (TenantContext.Scope ignored = TenantContext.open(TENANT_A)) {
            TaskRecord t = gateway.createTask(HarnessTaskSpec.builder()
                    .taskId(taskId).scopeKey("repo-m2").title("F1/F2 Wire Test").build(), HarnessActor.human("alice-dev"));
            ExecutionRecord e = gateway.createExecution(HarnessExecutionSpec.builder()
                    .executionId(execId).taskId(t.getTaskId()).scopeKey("repo-m2").build());
            ExecutionRecord claimed = gateway.claimExecution(e.getExecutionId(), "worker-f1", 60_000L);
            gateway.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                    .executionId(claimed.getExecutionId())
                    .leaseId(claimed.getLeaseId())
                    .fencingToken(claimed.getFencingToken())
                    .status(ExecutionStatus.SUCCEEDED)
                    .outputText("ok")
                    .build());
        }

        // Submit v1 first with no artifacts
        Map<String, Object> subReq = new LinkedHashMap<String, Object>();
        subReq.put("executionId", execId);
        subReq.put("completionClaim", "v1 before post-upload");
        MvcResult subRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/tasks/" + taskId + "/submit")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + submitterToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-f1-sub")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(subReq)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> subMap = HarnessJson.parseMap(subRes.getResponse().getContentAsString());
        String subId = String.valueOf(subMap.get("submissionId"));
        String oldDigest = String.valueOf(subMap.get("submissionDigest"));

        // Upload artifact referencing submissionId AFTER submitTask
        Map<String, Object> lateUpload = new LinkedHashMap<String, Object>();
        lateUpload.put("artifactId", "art-f1-late");
        lateUpload.put("taskId", taskId);
        lateUpload.put("submissionId", subId);
        lateUpload.put("scopeKey", "repo-m2");
        lateUpload.put("name", "late-evidence.txt");
        lateUpload.put("contentType", "text/plain");
        lateUpload.put("availabilityScope", "CENTER_PUBLISHED");
        lateUpload.put("contentBase64", Base64.getEncoder().encodeToString("late-bytes".getBytes(StandardCharsets.UTF_8)));
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/artifacts/upload")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + submitterToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(lateUpload)))
                .andExpect(MockMvcResultMatchers.status().isOk());

        // GET /submissions/{subId} MUST return updated submissionDigest + exact Java wire DTO shapes (F2/N1)
        MvcResult detailRes = mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/submissions/" + subId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewerToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> detail = HarnessJson.parseMap(detailRes.getResponse().getContentAsString());
        String updatedDigest = String.valueOf(detail.get("submissionDigest"));
        Assert.assertNotEquals("Post-submit upload must recompute submissionDigest", oldDigest, updatedDigest);

        Map<String, Object> submitterObj = (Map<String, Object>) detail.get("submitter");
        Assert.assertNotNull(submitterObj.get("kind"));
        Map<String, Object> gateSummary = (Map<String, Object>) detail.get("gateSummary");
        List<Map<String, Object>> gates = (List<Map<String, Object>>) gateSummary.get("gates");
        Assert.assertFalse(gates.isEmpty());
        Assert.assertNotNull("GateCheckItem serializes 'name'", gates.get(0).get("name"));
        Assert.assertNotNull("GateCheckItem serializes 'reason'", gates.get(0).get("reason"));

        // Verify GET /submissions/{subId}/diff serializes ArtifactDiffItem fields
        MvcResult diffRes = mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/submissions/" + subId + "/diff")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewerToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> diffMap = HarnessJson.parseMap(diffRes.getResponse().getContentAsString());
        List<Map<String, Object>> added = (List<Map<String, Object>>) diffMap.get("addedArtifacts");
        Assert.assertEquals(1, added.size());
        Assert.assertEquals("ADDED", added.get(0).get("changeType"));
        Assert.assertEquals("art-f1-late", added.get(0).get("afterArtifactId"));
        Assert.assertEquals("CENTER_PUBLISHED", added.get(0).get("afterScope"));

        // Stale pre-upload digest MUST be rejected with 409 STALE_SUBMISSION_VERSION
        Map<String, Object> staleRevReq = new LinkedHashMap<String, Object>();
        staleRevReq.put("verdict", "APPROVED");
        staleRevReq.put("expectedSubmissionVersion", Integer.valueOf(1));
        staleRevReq.put("submissionDigest", oldDigest);
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/submissions/" + subId + "/reviews")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewerToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-f1-stale")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(staleRevReq)))
                .andExpect(MockMvcResultMatchers.status().isConflict());

        // Independent review + owner consent + witness + complete using updatedDigest MUST ALL SUCCEED!
        Map<String, Object> okRevReq = new LinkedHashMap<String, Object>();
        okRevReq.put("verdict", "APPROVED");
        okRevReq.put("expectedSubmissionVersion", Integer.valueOf(1));
        okRevReq.put("submissionDigest", updatedDigest);
        okRevReq.put("findingsSummary", "post-upload verified");
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/submissions/" + subId + "/reviews")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + reviewerToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-f1-rev")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(okRevReq)))
                .andExpect(MockMvcResultMatchers.status().isOk());

        Map<String, Object> okConsentReq = new LinkedHashMap<String, Object>();
        okConsentReq.put("approved", Boolean.TRUE);
        okConsentReq.put("expectedSubmissionVersion", Integer.valueOf(1));
        okConsentReq.put("submissionDigest", updatedDigest);
        okConsentReq.put("rationale", "owner approved updated digest");
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/submissions/" + subId + "/consents")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-f1-consent")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(okConsentReq)))
                .andExpect(MockMvcResultMatchers.status().isOk());

        // Verify ContentPinnedConsentRecord wire DTO fields (consenter / consentedAtEpochMs)
        MvcResult afterConsentRes = mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/submissions/" + subId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        List<Map<String, Object>> consents = (List<Map<String, Object>>) HarnessJson.parseMap(
                afterConsentRes.getResponse().getContentAsString()).get("consents");
        Assert.assertEquals(1, consents.size());
        Assert.assertNotNull("ContentPinnedConsentRecord serializes 'consenter'", consents.get(0).get("consenter"));
        Assert.assertNotNull("ContentPinnedConsentRecord serializes 'consentedAtEpochMs'", consents.get(0).get("consentedAtEpochMs"));

        // Post-consent artifact upload MUST be rejected with HTTP 409
        Map<String, Object> tamperUpload = new LinkedHashMap<String, Object>(lateUpload);
        tamperUpload.put("artifactId", "art-f1-tamper");
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/artifacts/upload")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + submitterToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(tamperUpload)))
                .andExpect(MockMvcResultMatchers.status().isConflict());

        try (TenantContext.Scope ignored = TenantContext.open(TENANT_A)) {
            gateway.witnessRerun(WitnessRunSpec.builder()
                    .taskId(taskId).executionId(execId).gateName("mvn-verify").command("mvn test").build(),
                    req -> WitnessResult.builder().passed(true).exitCode(0).output("ok").summary("ok").build(),
                    HarnessActor.system("ci-witness"));
        }

        Map<String, Object> completeReq = new LinkedHashMap<String, Object>();
        completeReq.put("submissionId", subId);
        completeReq.put("expectedSubmissionVersion", Integer.valueOf(1));
        completeReq.put("submissionDigest", updatedDigest);
        MvcResult completeRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/tasks/" + taskId + "/complete")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-f1-complete")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(completeReq)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Assert.assertEquals("COMPLETED", HarnessJson.parseMap(completeRes.getResponse().getContentAsString()).get("status"));
    }

    @Test
    public void springAutoConfigurationWiresBlobStoreArtifactServiceAndController() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        AiHarnessAutoConfiguration.class,
                        AiHarnessWebAutoConfiguration.class))
                .withPropertyValues(
                        "ai4j.harness.enabled=true",
                        "ai4j.harness.web.enabled=true",
                        "ai4j.harness.local-directory=" + tempDir.resolve("auto-store").toAbsolutePath(),
                        "ai4j.harness.blob.enabled=true",
                        "ai4j.harness.blob.type=local",
                        "ai4j.harness.blob.local-dir=" + tempDir.resolve("auto-blobs").toAbsolutePath())
                .run(ctx -> {
                    Assert.assertNotNull(ctx.getBean(HarnessBlobStore.class));
                    Assert.assertTrue(ctx.getBean(HarnessBlobStore.class) instanceof LocalHarnessBlobStore);
                    Assert.assertNotNull(ctx.getBean(ArtifactStoreService.class));
                    Assert.assertNotNull(ctx.getBean(HarnessArtifactReviewController.class));
                });
    }

    private void uploadTextArtifact(String artifactId, String taskId, String name,
                                    String text, ArtifactAvailabilityScope scope) throws Exception {
        Map<String, Object> req = new LinkedHashMap<String, Object>();
        req.put("artifactId", artifactId);
        req.put("taskId", taskId);
        req.put("scopeKey", "repo-m2");
        req.put("name", name);
        req.put("contentType", "text/plain");
        req.put("availabilityScope", scope.name());
        if (text != null) {
            req.put("contentBase64", Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8)));
        }
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/artifacts/upload")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + submitterToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(req)))
                .andExpect(MockMvcResultMatchers.status().isOk());
    }

    private String registerUser(String tenantId, String principalId, String displayName, TenantRole role) {
        String token = "tok-" + tenantId + "-" + principalId + "-" + UUID.randomUUID();
        AuthPrincipal principal = AuthPrincipal.builder()
                .principalId(principalId)
                .tenantId(tenantId)
                .displayName(displayName)
                .roles(Collections.singleton(role))
                .build();
        idp.register(token, principal);
        rbac.grantRole(tenantId, principalId, role, "bootstrap", "w10-test");
        return token;
    }

    private static final class TestIdp implements IdentityProvider {
        private final Map<String, AuthPrincipal> tokens = new ConcurrentHashMap<String, AuthPrincipal>();

        void register(String token, AuthPrincipal principal) {
            tokens.put(token, principal);
        }

        @Override
        public String providerId() {
            return "test-idp";
        }

        @Override
        public AuthCapabilityManifest capabilityManifest() {
            return AuthCapabilityManifest.builder().providerId("test-idp").build();
        }

        @Override
        public AuthSession authenticate(AuthCredentials credentials) {
            throw new UnsupportedOperationException();
        }

        @Override
        public AuthPrincipal verifyToken(String token) {
            AuthPrincipal p = token == null ? null : tokens.get(token);
            if (p == null) {
                throw new HarnessAuthorizationException(
                        HarnessAuthorizationException.ERROR_UNAUTHENTICATED, "invalid test token");
            }
            return p;
        }

        @Override
        public void revokeToken(String token) {
            if (token != null) {
                tokens.remove(token);
            }
        }

        @Override
        public void revokeSubjectSessions(String tenantId, String principalId, String deviceId) {
        }
    }
}

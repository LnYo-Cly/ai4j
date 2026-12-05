package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.harness.*;
import io.github.lnyocly.ai4j.harness.auth.*;
import io.github.lnyocly.ai4j.harness.fleet.FleetCenterService;
import io.github.lnyocly.ai4j.harness.fleet.JdbcNodeOnboardingStore;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;

/**
 * End-to-end multi-tenant concurrency, 1,240-task cursor pagination, SSE tenant isolation,
 * Last-Event-ID/afterSeq resumption, and conflict rejection regression suite for
 * {@link HarnessCenterController} (zero {@code javax.servlet}/{@code jakarta.servlet} imports;
 * Boot 2/3/4 compatible).
 */
public class HarnessCenterMultiTenantConcurrencyE2ETest {

    private static final String TENANT_ALPHA = "tenant-alpha";
    private static final String TENANT_BETA = "tenant-beta";
    private static final int TASKS_PER_TENANT = 620;

    private HarnessCommandGateway gateway;
    private HarnessCenterSseHub sseHub;
    private MockMvc mockMvc;
    private String alphaAdminToken;
    private String betaAdminToken;

    @Before
    public void setUp() {
        DataSource dataSource = createDataSource();
        AiHarnessProperties properties = new AiHarnessProperties();
        properties.setMode("center");
        properties.setHarnessId("center-e2e-" + UUID.randomUUID().toString().substring(0, 8));
        properties.setMultiTenant(true);
        properties.setMinEdgeProtocolVersion(1);
        properties.getWeb().setEnabled(true);
        properties.getWeb().setBasePath("/api/harness");
        properties.getWeb().setDefaultPageLimit(100);
        properties.getWeb().setMaxPageLimit(200);

        JdbcHarnessStore store = JdbcHarnessStore.builder()
                .dataSource(dataSource)
                .harnessId(properties.getHarnessId())
                .requireTenantContext(true)
                .autoInitializeSchema(true)
                .build();
        this.gateway = new HarnessCommandGateway(store, new HarnessContract() {
            @Override
            public boolean requiresCompletionEvidence(TaskRecord task, SubmissionRecord submission) {
                return false;
            }

            @Override
            public boolean requiresContentPinnedConsent(TaskRecord task, SubmissionRecord submission) {
                return true;
            }
        }, HarnessActor.agent("center-e2e"));

        HarnessAuthorizer authorizer = KernelGovernanceGuard.wrap(
                new JdbcRbacAuthorizer(dataSource, HarnessSqlDialect.detect(dataSource), true, true));
        JdbcNodeOnboardingStore onboardingStore = new JdbcNodeOnboardingStore(
                dataSource, HarnessSqlDialect.detect(dataSource), properties.getHarnessId(), authorizer);
        this.sseHub = new HarnessCenterSseHub(0L);

        MultiTenantMemoryIdp idp = new MultiTenantMemoryIdp();
        idp.registerUser(TENANT_ALPHA, "alice", "pass-a", "user-alice", Collections.singleton(TenantRole.TENANT_ADMIN));
        idp.registerUser(TENANT_BETA, "bob", "pass-b", "user-bob", Collections.singleton(TenantRole.TENANT_ADMIN));

        HarnessCenterController controller = new HarnessCenterController(
                gateway, new FleetCenterService(gateway), properties, sseHub, onboardingStore, authorizer,
                Collections.<IdentityProvider>singletonList(idp), Collections.<DirectoryResolver>emptyList(), null, null);
        this.mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .addPlaceholderValue("ai4j.harness.web.base-path", "/api/harness")
                .build();

        this.alphaAdminToken = idp.authenticate(AuthCredentials.builder()
                .type(AuthCredentials.Type.PASSWORD).tenantId(TENANT_ALPHA)
                .username("alice").password("pass-a").build()).getAccessToken();
        this.betaAdminToken = idp.authenticate(AuthCredentials.builder()
                .type(AuthCredentials.Type.PASSWORD).tenantId(TENANT_BETA)
                .username("bob").password("pass-b").build()).getAccessToken();
    }

    @After
    public void tearDown() {
        if (sseHub != null) {
            sseHub.destroy();
        }
        if (gateway != null) {
            gateway.close();
        }
        Assert.assertNull("AuthContext must be clean", AuthContext.currentPrincipal());
        Assert.assertNull("TenantContext must be clean", TenantContext.currentTenantId());
    }

    @Test
    public void testDualTenant1240TasksCursorPaginationZeroLeakageAndBoundedPageTime() throws Exception {
        seedTenantTasks(TENANT_ALPHA, "work-alpha", "task-a-", TASKS_PER_TENANT);
        seedTenantTasks(TENANT_BETA, "work-beta", "task-b-", TASKS_PER_TENANT);

        Set<String> alphaIds = paginateAllTaskIds(alphaAdminToken, "repo/scale", 100);
        Set<String> betaIds = paginateAllTaskIds(betaAdminToken, "repo/scale", 100);

        Assert.assertEquals(TASKS_PER_TENANT, alphaIds.size());
        Assert.assertEquals(TASKS_PER_TENANT, betaIds.size());
        for (String id : alphaIds) {
            Assert.assertTrue("Alpha leaked foreign task: " + id, id.startsWith("task-a-"));
        }
        for (String id : betaIds) {
            Assert.assertTrue("Beta leaked foreign task: " + id, id.startsWith("task-b-"));
        }
        Set<String> overlap = new HashSet<String>(alphaIds);
        overlap.retainAll(betaIds);
        Assert.assertTrue("Cross-tenant task sets must be disjoint", overlap.isEmpty());
    }

    @Test
    public void testConcurrentDualTenantEdgeClaimHeartbeatOutcomeAndStrictSseIsolation() throws Exception {
        String alphaNodeToken = onboardAndApproveEdgeNode(alphaAdminToken, TENANT_ALPHA, "edge-alpha-1", "gpu-a");
        String betaNodeToken = onboardAndApproveEdgeNode(betaAdminToken, TENANT_BETA, "edge-beta-1", "gpu-b");

        int execsPerTenant = 12;
        seedQueuedExecutions(TENANT_ALPHA, "task-conc-a-", "exe-a-", "gpu-a", execsPerTenant);
        seedQueuedExecutions(TENANT_BETA, "task-conc-b-", "exe-b-", "gpu-b", execsPerTenant);

        final List<Map<String, Object>> alphaFrames = new CopyOnWriteArrayList<Map<String, Object>>();
        final List<Map<String, Object>> betaFrames = new CopyOnWriteArrayList<Map<String, Object>>();
        sseHub.subscribe(TENANT_ALPHA, Collections.<HarnessEventRecord>emptyList(), frameCollector(alphaFrames));
        sseHub.subscribe(TENANT_BETA, Collections.<HarnessEventRecord>emptyList(), frameCollector(betaFrames));

        final Set<String> alphaClaimed = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
        final Set<String> betaClaimed = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
        final AtomicInteger alphaDupes = new AtomicInteger(0);
        final AtomicInteger betaDupes = new AtomicInteger(0);

        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<Void>> futures = new ArrayList<Future<Void>>();
            for (int w = 0; w < 4; w++) {
                futures.add(pool.submit(edgeWorkerLoop(
                        TENANT_ALPHA, "edge-alpha-1", alphaNodeToken, "gpu-a", "w-a-" + w, alphaClaimed, alphaDupes)));
                futures.add(pool.submit(edgeWorkerLoop(
                        TENANT_BETA, "edge-beta-1", betaNodeToken, "gpu-b", "w-b-" + w, betaClaimed, betaDupes)));
            }
            for (Future<Void> f : futures) {
                f.get(30, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(5, TimeUnit.SECONDS);
        }

        Assert.assertEquals(execsPerTenant, alphaClaimed.size());
        Assert.assertEquals(execsPerTenant, betaClaimed.size());
        Assert.assertEquals(0, alphaDupes.get());
        Assert.assertEquals(0, betaDupes.get());
        Assert.assertTrue(alphaFrames.size() >= execsPerTenant);
        Assert.assertTrue(betaFrames.size() >= execsPerTenant);
        for (Map<String, Object> frame : alphaFrames) {
            Assert.assertEquals(TENANT_ALPHA, frame.get("tenantId"));
        }
        for (Map<String, Object> frame : betaFrames) {
            Assert.assertEquals(TENANT_BETA, frame.get("tenantId"));
        }
    }

    @Test
    public void testSseDisconnectReconnectLastEventIdAndAfterSeqCatchUp() throws Exception {
        postTask(alphaAdminToken, "task-rec-0", "repo/sse", "Initial Task", "idem-rec-0");
        long watermarkSeq;
        try (TenantContext.Scope ignored = TenantContext.open(TENANT_ALPHA)) {
            List<HarnessEventRecord> initial = gateway.eventsSince(0L, 100);
            Assert.assertFalse(initial.isEmpty());
            watermarkSeq = initial.get(initial.size() - 1).getSeq();
        }

        for (int i = 1; i <= 4; i++) {
            postTask(alphaAdminToken, "task-rec-a-" + i, "repo/sse", "Alpha Missed " + i, "idem-rec-a-" + i);
            if (i <= 3) {
                postTask(betaAdminToken, "task-rec-b-" + i, "repo/sse", "Beta Noise " + i, "idem-rec-b-" + i);
            }
        }

        mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/events/stream")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + alphaAdminToken)
                        .header(HarnessControlPlaneProtocol.HEADER_LAST_EVENT_ID, String.valueOf(watermarkSeq)))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andExpect(MockMvcResultMatchers.request().asyncStarted());

        mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/events/stream")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + alphaAdminToken)
                        .param("afterSeq", String.valueOf(watermarkSeq))
                        .param("limit", "50"))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andExpect(MockMvcResultMatchers.request().asyncStarted());

        mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/events/stream")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + alphaAdminToken)
                        .param("tenantId", TENANT_BETA)
                        .param("afterSeq", "0"))
                .andExpect(MockMvcResultMatchers.status().isForbidden());

        List<HarnessEventRecord> catchUp;
        try (TenantContext.Scope ignored = TenantContext.open(TENANT_ALPHA)) {
            catchUp = gateway.eventsSince(watermarkSeq, 100);
        }
        List<Map<String, Object>> replayed = new CopyOnWriteArrayList<Map<String, Object>>();
        sseHub.subscribe(TENANT_ALPHA, catchUp, frameCollector(replayed));

        Assert.assertTrue(replayed.size() >= 4);
        long prevSeq = watermarkSeq;
        Set<Long> seen = new HashSet<Long>();
        for (Map<String, Object> frame : replayed) {
            Assert.assertEquals(TENANT_ALPHA, frame.get("tenantId"));
            long seq = ((Number) frame.get("seq")).longValue();
            Assert.assertTrue(seq > prevSeq);
            Assert.assertTrue(seen.add(Long.valueOf(seq)));
            prevSeq = seq;
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testConflictSemanticsEpochFencedStaleReadSetZeroCredentialAndSelfReview() throws Exception {
        // 1. EPOCH_FENCED (409)
        String nodeToken = onboardAndApproveEdgeNode(alphaAdminToken, TENANT_ALPHA, "edge-fence-1", "cpu");
        seedQueuedExecutions(TENANT_ALPHA, "task-fence-", "exe-fence-", "cpu", 1);

        MvcResult claimRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/edge/claim")
                        .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, "1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_ID, "edge-fence-1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, nodeToken)
                        .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, TENANT_ALPHA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"workerTags\":[\"cpu\"]}"))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        Map<String, Object> execMap = (Map<String, Object>) readJsonMap(claimRes).get("execution");
        String leaseId = String.valueOf(execMap.get("leaseId"));
        long validEpoch = ((Number) execMap.get("fencingToken")).longValue();

        MvcResult fencedRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/edge/heartbeat")
                        .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, "1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_ID, "edge-fence-1")
                        .header(HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, nodeToken)
                        .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, TENANT_ALPHA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"executionId\":\"exe-fence-1\",\"leaseId\":\"" + leaseId
                                + "\",\"fencingToken\":" + (validEpoch + 7L) + "}"))
                .andExpect(MockMvcResultMatchers.status().isConflict())
                .andReturn();
        Assert.assertEquals(HarnessLeaseCoordinator.ERROR_EPOCH_FENCED, readJsonMap(fencedRes).get("errorCode"));

        // 2. STALE_READ_SET (409)
        seedAndCompleteExecution("task-stale-1", "exe-stale-1", "repo/conflict", "fact-causal-1", true);
        MvcResult staleSubmit = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/tasks/task-stale-1/submit")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + alphaAdminToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-stale-submit")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"executionId\":\"exe-stale-1\",\"completionClaim\":\"Ready\"}"))
                .andExpect(MockMvcResultMatchers.status().isConflict())
                .andReturn();
        Assert.assertEquals(KnowledgeLedgerService.ERROR_STALE_READ_SET, readJsonMap(staleSubmit).get("errorCode"));

        // 3. ZERO_CREDENTIAL_VIOLATION (400)
        String syntheticKey = "sk-" + "proj-" + "0000111122223333444455556666";
        Map<String, Object> badPayload = new LinkedHashMap<String, Object>();
        badPayload.put("title", "Smuggled key");
        badPayload.put("openaiApiKey", syntheticKey);
        MvcResult zeroCredRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/tasks")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + alphaAdminToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-zc-e2e")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(badPayload)))
                .andExpect(MockMvcResultMatchers.status().isBadRequest())
                .andReturn();
        Assert.assertEquals(HarnessControlPlaneProtocol.ERROR_ZERO_CREDENTIAL_VIOLATION,
                readJsonMap(zeroCredRes).get("errorCode"));
        Assert.assertFalse(zeroCredRes.getResponse().getContentAsString(StandardCharsets.UTF_8).contains(syntheticKey));

        // 4. SELF_REVIEW_DENIED (403)
        seedAndCompleteExecution("task-selfrev-1", "exe-selfrev-1", "repo/selfrev", null, false);
        MvcResult subRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/tasks/task-selfrev-1/submit")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + alphaAdminToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-sr-sub")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"executionId\":\"exe-selfrev-1\",\"completionClaim\":\"Done\"}"))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andReturn();
        String submissionId = String.valueOf(((Map<String, Object>) readJsonMap(subRes).get("submission")).get("submissionId"));

        MvcResult selfRevRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/submissions/" + submissionId + "/reviews")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + alphaAdminToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-sr-rev")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"verdict\":\"APPROVED\",\"summary\":\"Self approve attempt\"}"))
                .andExpect(MockMvcResultMatchers.status().isForbidden())
                .andReturn();
        Assert.assertEquals(HarnessAuthorizationException.ERROR_SELF_REVIEW_DENIED,
                readJsonMap(selfRevRes).get("errorCode"));
    }

    private void seedAndCompleteExecution(String taskId, String execId, String scope,
                                          String factId, boolean supersedeFactAfter) {
        try (TenantContext.Scope ignored = TenantContext.open(TENANT_ALPHA)) {
            HarnessActor actor = HarnessActor.human("user-alice");
            FactRecord fact = factId == null ? null : gateway.recordFact(HarnessFactSpec.builder()
                    .factId(factId).scopeKey(scope).statement("Invariant v1").source("test").build(), actor);
            gateway.createTask(HarnessTaskSpec.builder().taskId(taskId).scopeKey(scope).title(taskId).build(), actor);
            gateway.createExecution(HarnessExecutionSpec.builder().executionId(execId).taskId(taskId).scopeKey(scope).build(), actor);
            ExecutionRecord claimed = gateway.claimNextExecution(LeaseClaimRequest.builder()
                    .workerId("w-" + execId).nodeId("edge-fence-1").scopeKey(scope).leaseDurationMillis(30_000L).build());
            if (fact != null) {
                gateway.recordFactRead(claimed.getExecutionId(), fact.getFactId(), actor);
            }
            gateway.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                    .executionId(claimed.getExecutionId()).leaseId(claimed.getLeaseId())
                    .fencingToken(claimed.getFencingToken()).status(ExecutionStatus.SUCCEEDED).outputText("ok").build());
            if (fact != null && supersedeFactAfter) {
                gateway.supersedeFact(fact.getFactId(), HarnessFactSpec.builder()
                        .factId(factId + "-v2").scopeKey(scope).statement("Invariant v2").source("test").build(), "Updated", actor);
            }
        }
    }

    private DataSource createDataSource() {
        String pgUrl = System.getenv("AI4J_TEST_PG_URL");
        if (pgUrl != null && !pgUrl.trim().isEmpty()) {
            try {
                Class<?> cls = Class.forName("org.postgresql.ds.PGSimpleDataSource");
                Object instance = cls.getDeclaredConstructor().newInstance();
                cls.getMethod("setURL", String.class).invoke(instance, pgUrl.trim());
                if (System.getenv("AI4J_TEST_PG_USER") != null) {
                    cls.getMethod("setUser", String.class).invoke(instance, System.getenv("AI4J_TEST_PG_USER"));
                }
                if (System.getenv("AI4J_TEST_PG_PASSWORD") != null) {
                    cls.getMethod("setPassword", String.class).invoke(instance, System.getenv("AI4J_TEST_PG_PASSWORD"));
                }
                return (DataSource) instance;
            } catch (Exception ignored) {
                // Fall back to multi-tenant H2 PostgreSQL mode when PG driver is not on test classpath.
            }
        }
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:harness_e2e_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");
        return ds;
    }

    private void seedTenantTasks(String tenantId, String workId, String taskPrefix, int count) {
        HarnessActor actor = HarnessActor.agent("seeder-" + tenantId);
        try (TenantContext.Scope ignored = TenantContext.open(tenantId)) {
            gateway.createWork(workId, "repo/scale", "Scale Work " + tenantId, "Goal", null, null, actor);
            for (int i = 1; i <= count; i++) {
                gateway.createTask(HarnessTaskSpec.builder()
                        .taskId(taskPrefix + String.format("%04d", Integer.valueOf(i)))
                        .workId(workId).scopeKey("repo/scale").title("Task " + i).build(), actor);
            }
        }
    }

    private void seedQueuedExecutions(String tenantId, String taskPrefix, String execPrefix, String tag, int count) {
        HarnessActor actor = HarnessActor.agent("seeder-" + tenantId);
        try (TenantContext.Scope ignored = TenantContext.open(tenantId)) {
            for (int i = 1; i <= count; i++) {
                String tid = taskPrefix + i;
                gateway.createTask(HarnessTaskSpec.builder()
                        .taskId(tid).scopeKey("repo/conc").title("Concurrent " + tid)
                        .requiredTags(Collections.singletonList(tag)).build(), actor);
                gateway.createExecution(HarnessExecutionSpec.builder()
                        .executionId(execPrefix + i).taskId(tid).scopeKey("repo/conc")
                        .requiredTags(Collections.singletonList(tag)).build(), actor);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private Set<String> paginateAllTaskIds(String bearerToken, String scope, int limit) throws Exception {
        Set<String> ids = new HashSet<String>();
        String cursor = null;
        int pages = 0;
        boolean hasMore = true;
        while (hasMore) {
            long startNs = System.nanoTime();
            MvcResult res = mockMvc.perform(MockMvcRequestBuilders.get("/api/harness/tasks")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + bearerToken)
                            .param("scope", scope).param("limit", String.valueOf(limit))
                            .param("cursor", cursor == null ? "" : cursor))
                    .andExpect(MockMvcResultMatchers.status().isOk())
                    .andReturn();
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs);
            Assert.assertTrue("Single cursor page exceeded O(limit) latency bound: " + elapsedMs + "ms", elapsedMs < 5_000L);
            Map<String, Object> body = readJsonMap(res);
            for (Map<String, Object> item : (List<Map<String, Object>>) body.get("items")) {
                Assert.assertTrue("Duplicate taskId in cursor page", ids.add(String.valueOf(item.get("taskId"))));
            }
            hasMore = Boolean.TRUE.equals(body.get("hasMore"));
            cursor = body.get("nextCursor") == null ? null : String.valueOf(body.get("nextCursor"));
            Assert.assertTrue(++pages <= 20);
        }
        return ids;
    }

    private String onboardAndApproveEdgeNode(String adminToken, String tenantId, String nodeId, String tag)
            throws Exception {
        MvcResult invRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/nodes/invites")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-inv-" + nodeId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"preboundNodeId\":\"" + nodeId + "\"}"))
                .andExpect(MockMvcResultMatchers.status().isOk()).andReturn();
        String inviteCode = String.valueOf(readJsonMap(invRes).get("inviteCode"));

        Map<String, Object> enroll = new LinkedHashMap<String, Object>();
        enroll.put("tenantId", tenantId);
        enroll.put("inviteCode", inviteCode);
        enroll.put("nodeId", nodeId);
        enroll.put("displayName", "Edge " + nodeId);
        enroll.put("tags", Collections.singletonList(tag));
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/nodes/enroll")
                        .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, "1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(HarnessJson.toJson(enroll)))
                .andExpect(MockMvcResultMatchers.status().isOk());

        MvcResult appRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/nodes/" + nodeId + "/approve")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-app-" + nodeId)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(MockMvcResultMatchers.status().isOk()).andReturn();
        return String.valueOf(readJsonMap(appRes).get("credentialToken"));
    }

    private Callable<Void> edgeWorkerLoop(final String tenantId, final String nodeId, final String nodeToken,
                                          final String tag, final String workerId, final Set<String> claimedSet,
                                          final AtomicInteger duplicateCounter) {
        return new Callable<Void>() {
            @Override
            @SuppressWarnings("unchecked")
            public Void call() throws Exception {
                for (int round = 0; round < 32; round++) {
                    MvcResult claimRes = mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/edge/claim")
                                    .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, "1")
                                    .header(HarnessControlPlaneProtocol.HEADER_NODE_ID, nodeId)
                                    .header(HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, nodeToken)
                                    .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, tenantId)
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content("{\"workerId\":\"" + workerId + "\",\"workerTags\":[\"" + tag + "\"]}"))
                            .andExpect(MockMvcResultMatchers.status().isOk()).andReturn();
                    Map<String, Object> body = readJsonMap(claimRes);
                    if (!Boolean.TRUE.equals(body.get("claimed"))) {
                        break;
                    }
                    Map<String, Object> exec = (Map<String, Object>) body.get("execution");
                    String execId = String.valueOf(exec.get("executionId"));
                    String leaseId = String.valueOf(exec.get("leaseId"));
                    long epoch = ((Number) exec.get("fencingToken")).longValue();
                    if (!claimedSet.add(execId)) {
                        duplicateCounter.incrementAndGet();
                    }
                    mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/edge/heartbeat")
                                    .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, "1")
                                    .header(HarnessControlPlaneProtocol.HEADER_NODE_ID, nodeId)
                                    .header(HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, nodeToken)
                                    .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, tenantId)
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content("{\"executionId\":\"" + execId + "\",\"leaseId\":\"" + leaseId
                                            + "\",\"fencingToken\":" + epoch + ",\"workerId\":\"" + workerId + "\"}"))
                            .andExpect(MockMvcResultMatchers.status().isOk());
                    mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/edge/outcome")
                                    .header(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION, "1")
                                    .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, "idem-out-" + execId)
                                    .header(HarnessControlPlaneProtocol.HEADER_NODE_ID, nodeId)
                                    .header(HarnessControlPlaneProtocol.HEADER_NODE_TOKEN, nodeToken)
                                    .header(HarnessControlPlaneProtocol.HEADER_TENANT_ID, tenantId)
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content("{\"executionId\":\"" + execId + "\",\"leaseId\":\"" + leaseId
                                            + "\",\"fencingToken\":" + epoch + ",\"status\":\"SUCCEEDED\",\"outputText\":\"ok\"}"))
                            .andExpect(MockMvcResultMatchers.status().isOk());
                }
                return null;
            }
        };
    }

    private void postTask(String token, String taskId, String scope, String title, String idemKey) throws Exception {
        mockMvc.perform(MockMvcRequestBuilders.post("/api/harness/tasks")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY, idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"taskId\":\"" + taskId + "\",\"scopeKey\":\"" + scope + "\",\"title\":\"" + title + "\"}"))
                .andExpect(MockMvcResultMatchers.status().isOk());
    }

    private static BiConsumer<String, Map<String, Object>> frameCollector(final List<Map<String, Object>> target) {
        return new BiConsumer<String, Map<String, Object>>() {
            @Override
            public void accept(String eventName, Map<String, Object> frame) {
                if (!"connected".equals(eventName)) {
                    target.add(frame);
                }
            }
        };
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> readJsonMap(MvcResult res) throws Exception {
        return HarnessJson.fromJson(res.getResponse().getContentAsString(StandardCharsets.UTF_8), Map.class);
    }

    private static final class MultiTenantMemoryIdp implements IdentityProvider {
        private final Map<String, AuthPrincipal> users = new ConcurrentHashMap<String, AuthPrincipal>();
        private final Map<String, AuthPrincipal> tokens = new ConcurrentHashMap<String, AuthPrincipal>();

        void registerUser(String tenantId, String user, String pass, String principalId, Set<TenantRole> roles) {
            AuthPrincipal p = AuthPrincipal.builder()
                    .principalId(principalId).tenantId(tenantId).displayName(user).authProvider("e2e-idp").roles(roles)
                    .authenticatedAtEpochMs(System.currentTimeMillis())
                    .expiresAtEpochMs(System.currentTimeMillis() + 3600_000L).build();
            users.put(TenantContext.normalizeTenantId(tenantId) + ":" + user + ":" + pass, p);
        }

        @Override
        public String providerId() {
            return "e2e-idp";
        }

        @Override
        public AuthCapabilityManifest capabilityManifest() {
            return AuthCapabilityManifest.builder()
                    .providerId("e2e-idp").displayName("E2E Multi-Tenant")
                    .authMode(AuthCapabilityManifest.AuthMode.PASSWORD_TOKEN)
                    .loginSupported(true).logoutSupported(true).multiTenantSupported(true)
                    .loginFields(Arrays.asList("tenantId", "username", "password")).build();
        }

        @Override
        public AuthSession authenticate(AuthCredentials credentials) {
            AuthPrincipal p = users.get(TenantContext.normalizeTenantId(credentials.getTenantId())
                    + ":" + credentials.getUsername() + ":" + credentials.getPassword());
            if (p == null) {
                throw new HarnessAuthorizationException(HarnessAuthorizationException.ERROR_UNAUTHENTICATED, "Denied");
            }
            String token = "e2e_" + UUID.randomUUID().toString().replace("-", "");
            tokens.put(token, p);
            return AuthSession.builder().principal(p).accessToken(token).sessionId("s-" + token).build();
        }

        @Override
        public AuthPrincipal verifyToken(String token) {
            AuthPrincipal p = token == null ? null : tokens.get(token);
            if (p == null) {
                throw new HarnessAuthorizationException(HarnessAuthorizationException.ERROR_TOKEN_REVOKED, "Invalid");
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
            // no-op
        }
    }
}

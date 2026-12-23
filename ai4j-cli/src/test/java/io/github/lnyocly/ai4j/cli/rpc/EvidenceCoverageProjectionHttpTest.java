package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.ApprovalMode;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.CoverageScope;
import io.github.lnyocly.ai4j.harness.GateRunRecord;
import io.github.lnyocly.ai4j.harness.HarnessActor;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessEvidenceSpec;
import io.github.lnyocly.ai4j.harness.HarnessExecutionSpec;
import io.github.lnyocly.ai4j.harness.HarnessSubmissionSpec;
import io.github.lnyocly.ai4j.harness.HarnessTaskSpec;
import io.github.lnyocly.ai4j.harness.SubmissionRecord;
import io.github.lnyocly.ai4j.harness.WitnessRequest;
import io.github.lnyocly.ai4j.harness.WitnessResult;
import io.github.lnyocly.ai4j.harness.WitnessRunSpec;
import io.github.lnyocly.ai4j.harness.WitnessRunner;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Real-HTTP verification that both evidence routes project gate-run coverage onto
 * {@code evidence[].da}: only the evidence a gate run references by exact evidenceId carries
 * {@code da}, and coverage keys appear only when the persisted run declares a coverage scope.
 */
public class EvidenceCoverageProjectionHttpTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private String originalUserHome;

    @Before
    public void setUp() throws Exception {
        originalUserHome = System.getProperty("user.home");
        Path isolatedHome = tempFolder.newFolder("ai4j-evidence-coverage-home").toPath();
        System.setProperty("user.home", isolatedHome.toString());
    }

    @After
    public void tearDown() {
        if (originalUserHome != null) {
            System.setProperty("user.home", originalUserHome);
        }
    }

    @Test
    public void evidenceRoutesCarryGateRunCoverageOnlyForBoundEvidence() throws Exception {
        Path ws = tempFolder.newFolder("ws-evidence-coverage").toPath();
        String partialEvidenceId;
        String fullEvidenceId;
        String legacyEvidenceId;

        // Seed through the real gateway write path, then close before the daemon opens the store.
        HarnessControlPlaneService seed = new HarnessControlPlaneService(ws, null, null, null);
        HarnessCommandGateway gateway = seed.getGateway();
        try {
            String scope = seed.getScopeKey();
            HarnessActor agent = HarnessActor.agent("agent-coder");
            HarnessActor witness = HarnessActor.system("ci-witness");
            gateway.createTask(HarnessTaskSpec.builder()
                    .taskId("task-coverage").scopeKey(scope).title("Coverage projection").build(), agent);
            gateway.createExecution(HarnessExecutionSpec.builder()
                    .executionId("exec-coverage").taskId("task-coverage").scopeKey(scope).build(), agent);
            gateway.claimExecution("exec-coverage", "worker-1", 60_000L);
            gateway.recordEvidence(HarnessEvidenceSpec.builder()
                    .evidenceId("ev-manual").taskId("task-coverage").executionId("exec-coverage").scopeKey(scope)
                    .kind("unit_test").location("target/surefire-reports").summary("unit tests passed")
                    .build(), agent);
            SubmissionRecord submission = gateway.submitTask("task-coverage", "exec-coverage",
                    HarnessSubmissionSpec.builder()
                            .completionClaim("ready")
                            .evidenceIds(Collections.singletonList("ev-manual"))
                            .build(), agent);

            GateRunRecord partial = gateway.witnessRerun(WitnessRunSpec.builder()
                    .gateRunId("gr-partial").taskId("task-coverage").executionId("exec-coverage")
                    .submissionId(submission.getSubmissionId()).gateName("da-partial").command("da run partial")
                    .coverageScope(CoverageScope.PARTIAL)
                    .coveredModules(Arrays.asList("ai4j-harness", "ai4j-cli", "ai4j-harness"))
                    .build(), witnessRunner(0, true, "da witness PASS `partial` (exit=0) 3/3 cases"), witness);
            GateRunRecord full = gateway.witnessRerun(WitnessRunSpec.builder()
                    .gateRunId("gr-full").taskId("task-coverage").executionId("exec-coverage")
                    .submissionId(submission.getSubmissionId()).gateName("da-full").command("da run full")
                    .coverageScope(CoverageScope.FULL)
                    .coveredModules(Arrays.asList("ai4j-harness", "ai4j-cli", "ai4j-desktop"))
                    .build(), witnessRunner(1, false, "da witness FAIL `full` (exit=1) 2/3 cases"), witness);
            GateRunRecord legacy = gateway.witnessRerun(WitnessRunSpec.builder()
                    .gateRunId("gr-legacy").taskId("task-coverage").executionId("exec-coverage")
                    .submissionId(submission.getSubmissionId()).gateName("legacy-gate").command("mvn test")
                    .build(), witnessRunner(0, true,
                    "legacy gate passed; plan mentions PARTIAL coverage of every module"), witness);

            partialEvidenceId = partial.getEvidenceId();
            fullEvidenceId = full.getEvidenceId();
            legacyEvidenceId = legacy.getEvidenceId();
        } finally {
            gateway.close();
        }

        String ownerToken = "owner-evidence-coverage-001";
        Ai4jHttpDaemonServer daemon = newDaemon(ws, ownerToken);
        daemon.start();
        try {
            String baseUrl = daemon.getUrl();
            ObjectNode byTaskJson = CliJson.parseObject(assertOk(request(
                    "GET", baseUrl + "/harness/projections/evidence?taskId=" + enc("task-coverage"), ownerToken, null)));
            assertEquals(4, byTaskJson.path("count").asInt());
            ObjectNode byScopeJson = CliJson.parseObject(assertOk(request(
                    "GET", baseUrl + "/harness/projections/evidence", ownerToken, null)));
            assertEquals(4, byScopeJson.path("count").asInt());
            ObjectNode overviewJson = CliJson.parseObject(assertOk(request(
                    "GET", baseUrl + "/harness/overview", ownerToken, null)));

            Map<String, JsonNode> byTask = indexEvidence(byTaskJson.path("evidence"));
            Map<String, JsonNode> byScope = indexEvidence(byScopeJson.path("evidence"));
            Map<String, JsonNode> overview = indexEvidence(overviewJson.path("evidence"));
            for (Map<String, JsonNode> evidence : Arrays.asList(byTask, byScope, overview)) {
                assertEquals(4, evidence.size());
                assertDaCoverage(evidence.get(partialEvidenceId), "PARTIAL",
                        Arrays.asList("ai4j-harness", "ai4j-cli"), 0);
                assertDaCoverage(evidence.get(fullEvidenceId), "FULL",
                        Arrays.asList("ai4j-harness", "ai4j-cli", "ai4j-desktop"), 1);

                JsonNode legacyDa = evidence.get(legacyEvidenceId).path("da");
                assertTrue("legacy run must still expose its exit code", legacyDa.isObject());
                assertEquals(0, legacyDa.path("exitCode").asInt(-1));
                assertFalse("absent coverage scope must not be projected", legacyDa.has("coverageScope"));
                assertFalse("absent coverage scope must not project modules", legacyDa.has("coveredModules"));

                assertFalse("evidence without a bound gate run must not carry da",
                        evidence.get("ev-manual").has("da"));
            }
        } finally {
            daemon.close();
        }
    }

    private static void assertDaCoverage(JsonNode evidence, String scope, java.util.List<String> modules, int exitCode) {
        assertNotNull("evidence must be present", evidence);
        JsonNode da = evidence.path("da");
        assertTrue("da details must be projected for bound evidence", da.isObject());
        assertEquals(scope, da.path("coverageScope").asText());
        assertEquals(exitCode, da.path("exitCode").asInt(-1));
        assertEquals(modules.size(), da.path("coveredModules").size());
        for (int i = 0; i < modules.size(); i++) {
            assertEquals(modules.get(i), da.path("coveredModules").get(i).asText());
        }
    }

    private static Map<String, JsonNode> indexEvidence(JsonNode array) {
        assertTrue("evidence must be an array", array.isArray());
        Map<String, JsonNode> map = new LinkedHashMap<String, JsonNode>();
        for (JsonNode item : array) {
            map.put(item.path("evidenceId").asText(), item);
        }
        return map;
    }

    private static WitnessRunner witnessRunner(final int exitCode, final boolean passed, final String summary) {
        return new WitnessRunner() {
            @Override
            public WitnessResult run(WitnessRequest request) {
                return WitnessResult.builder()
                        .exitCode(exitCode)
                        .passed(passed)
                        .output("output")
                        .summary(summary)
                        .build();
            }
        };
    }

    private Ai4jHttpDaemonServer newDaemon(Path ws, String ownerToken) throws Exception {
        Path daemonFile = tempFolder.newFolder("daemon-" + System.nanoTime()).toPath().resolve("daemon.json");
        return new Ai4jHttpDaemonServer(
                "127.0.0.1", 0, ownerToken, ws,
                Collections.<String, String>emptyMap(), new Properties(),
                "ollama", "chat", "qwen3.5:4b", null, "http://127.0.0.1:11434/",
                ApprovalMode.SAFE, true, false, true, daemonFile);
    }

    private static String assertOk(HttpRes res) {
        assertEquals("Expected HTTP 200 but got " + res.status + ": " + res.body, 200, res.status);
        return res.body;
    }

    private static String enc(String value) throws Exception {
        return URLEncoder.encode(value, "UTF-8");
    }

    private static HttpRes request(String method, String url, String bearerToken, String jsonBody) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(15000);
        if (bearerToken != null) {
            conn.setRequestProperty("Authorization", "Bearer " + bearerToken);
        }
        if (jsonBody != null) {
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            try (OutputStream out = conn.getOutputStream()) {
                out.write(jsonBody.getBytes(StandardCharsets.UTF_8));
            }
        }
        int status = conn.getResponseCode();
        InputStream in = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String body = in == null ? "" : new String(readAll(in), StandardCharsets.UTF_8);
        return new HttpRes(status, body);
    }

    private static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) >= 0) {
            baos.write(buf, 0, n);
        }
        return baos.toByteArray();
    }

    private static final class HttpRes {
        final int status;
        final String body;

        HttpRes(int status, String body) {
            this.status = status;
            this.body = body;
        }
    }
}

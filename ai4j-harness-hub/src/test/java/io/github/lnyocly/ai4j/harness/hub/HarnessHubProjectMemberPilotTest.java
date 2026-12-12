package io.github.lnyocly.ai4j.harness.hub;

import io.github.lnyocly.ai4j.HarnessProjectMemberController;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessSqlDialect;
import io.github.lnyocly.ai4j.harness.auth.JdbcProjectMemberStore;
import io.github.lnyocly.ai4j.harness.auth.ProjectMemberService;
import io.github.lnyocly.ai4j.harness.auth.ProjectMemberStore;
import org.junit.Assert;
import org.junit.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.mock.env.MockEnvironment;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * End-to-end Hub Pilot verification confirming:
 * <ul>
 *   <li>{@link HarnessHubApplication} auto-initializes {@link JdbcProjectMemberStore} on single-file H2,
 *       mounts {@link HarnessProjectMemberController}, and persists members &amp; binding specs across restarts.</li>
 *   <li>PostgreSQL pilot datasource configuration resolves dialect {@code POSTGRESQL} and
 *       {@link JdbcProjectMemberStore} emits idempotent PostgreSQL DDL with {@code FORCE ROW LEVEL SECURITY}.</li>
 * </ul>
 */
public class HarnessHubProjectMemberPilotTest {

    @Test
    @SuppressWarnings("unchecked")
    public void hubAutoWiresProjectMembersOverHttpAndPersistsAcrossRestart() throws Exception {
        Path tempRoot = Files.createTempDirectory("ai4j-hub-w07-");
        Path dataDir = tempRoot.resolve("data");
        String ownerToken = "hub-local-owner-tok-" + System.nanoTime();
        String projectId = "proj-pilot-m2";

        ConfigurableApplicationContext firstCtx = null;
        try {
            HarnessHubCliArgs cli = HarnessHubCliArgs.parse(new String[]{
                    "--server.port=0",
                    "--no-ui",
                    "--ai4j.harness.hub.data-dir=" + dataDir.toAbsolutePath(),
                    "--ai4j.harness.hub.auth.static-token=" + ownerToken
            });
            firstCtx = SpringApplication.run(HarnessHubApplication.class, cli.toSpringArgsArray());
            Assert.assertTrue(firstCtx.getBean(ProjectMemberStore.class) instanceof JdbcProjectMemberStore);
            Assert.assertNotNull(firstCtx.getBean(ProjectMemberService.class));
            Assert.assertNotNull(firstCtx.getBean(HarnessProjectMemberController.class));

            ProjectMemberService memberService = firstCtx.getBean(ProjectMemberService.class);
            memberService.configureBindingSpec(
                    "default", projectId, "hub-pilot-center",
                    Collections.singletonList("https://git.example.com/team/pilot.git"),
                    "sha256:pilot-repo-01", false);

            int port = Integer.parseInt(firstCtx.getEnvironment().getProperty("local.server.port"));
            String base = "http://127.0.0.1:" + port + "/api/harness";

            // 1. Unauthenticated invite creation rejected (401)
            HttpResult unauth = http("POST", base + "/projects/" + projectId + "/invites", null, "{\"role\":\"MEMBER\"}");
            Assert.assertEquals(401, unauth.status);

            // 2. Local owner creates invite via HTTP
            Map<String, Object> invPayload = new LinkedHashMap<String, Object>();
            invPayload.put("role", "PROJECT_LEAD");
            invPayload.put("targetPrincipalId", "local-owner");
            invPayload.put("ttlSeconds", Long.valueOf(300L));
            HttpResult invRes = http("POST", base + "/projects/" + projectId + "/invites",
                    ownerToken, HarnessJson.toJson(invPayload));
            Assert.assertEquals(200, invRes.status);
            String inviteToken = String.valueOf(HarnessJson.parseMap(invRes.body).get("token"));
            Assert.assertTrue(inviteToken.startsWith("pinv_"));

            // 3. Accept invite via HTTP
            HttpResult acceptRes = http("POST", base + "/projects/invites/" + inviteToken + "/accept",
                    ownerToken, "{}");
            Assert.assertEquals(200, acceptRes.status);
            Assert.assertEquals("ACTIVE", HarnessJson.parseMap(acceptRes.body).get("status"));

            // 4. Replay same invite -> 409 INVITE_USED
            HttpResult replayRes = http("POST", base + "/projects/invites/" + inviteToken + "/accept",
                    ownerToken, "{}");
            Assert.assertEquals(409, replayRes.status);
            Assert.assertEquals(ProjectMemberService.ERROR_INVITE_USED,
                    HarnessJson.parseMap(replayRes.body).get("errorCode"));

            // 5. GET binding-spec returns configured center/repo metadata
            HttpResult specRes = http("GET", base + "/projects/" + projectId + "/binding-spec", ownerToken, null);
            Assert.assertEquals(200, specRes.status);
            Map<String, Object> spec = HarnessJson.parseMap(specRes.body);
            Assert.assertEquals("hub-pilot-center", spec.get("centerId"));
            Assert.assertEquals("sha256:pilot-repo-01", spec.get("repoFingerprint"));
            Assert.assertEquals("ACTIVE", spec.get("memberStatus"));
            Assert.assertEquals("PROJECT_LEAD", spec.get("memberRole"));
        } finally {
            if (firstCtx != null) {
                firstCtx.close();
            }
        }

        // Restart Hub on the same H2 file and verify member & binding-spec persisted cleanly!
        ConfigurableApplicationContext secondCtx = null;
        try {
            HarnessHubCliArgs cli = HarnessHubCliArgs.parse(new String[]{
                    "--server.port=0",
                    "--no-ui",
                    "--ai4j.harness.hub.data-dir=" + dataDir.toAbsolutePath(),
                    "--ai4j.harness.hub.auth.static-token=" + ownerToken
            });
            secondCtx = SpringApplication.run(HarnessHubApplication.class, cli.toSpringArgsArray());
            int port = Integer.parseInt(secondCtx.getEnvironment().getProperty("local.server.port"));
            String base = "http://127.0.0.1:" + port + "/api/harness";

            HttpResult membersRes = http("GET", base + "/projects/" + projectId + "/members", ownerToken, null);
            Assert.assertEquals(200, membersRes.status);
            Map<String, Object> membersBody = HarnessJson.parseMap(membersRes.body);
            Assert.assertEquals(1, ((Number) membersBody.get("count")).intValue());
            List<Map<String, Object>> members = (List<Map<String, Object>>) membersBody.get("members");
            Assert.assertEquals("local-owner", members.get(0).get("principalId"));
            Assert.assertEquals("PROJECT_LEAD", members.get(0).get("role"));

            HttpResult specAfterRestart = http("GET", base + "/projects/" + projectId + "/binding-spec", ownerToken, null);
            Assert.assertEquals(200, specAfterRestart.status);
            Assert.assertEquals("sha256:pilot-repo-01", HarnessJson.parseMap(specAfterRestart.body).get("repoFingerprint"));
        } finally {
            if (secondCtx != null) {
                secondCtx.close();
            }
            deleteRecursively(tempRoot);
        }
    }

    @Test
    public void postgresPilotDataSourceInfoAndProjectMemberDdlCompatibility() {
        HarnessHubDataSourceConfiguration cfg = new HarnessHubDataSourceConfiguration();
        HarnessHubProperties props = new HarnessHubProperties();
        props.getDb().setUrl("jdbc:postgresql://pg-pilot.internal:5432/ai4j_hub?sslmode=require");
        MockEnvironment env = new MockEnvironment();

        HarnessHubStorageInfo info = cfg.harnessHubStorageInfo(props, env);
        Assert.assertEquals("postgresql", info.getMode());
        Assert.assertEquals("POSTGRESQL", info.getDialect());

        List<String> pgDdl = JdbcProjectMemberStore.schemaDdlStatements(HarnessSqlDialect.POSTGRESQL);
        Assert.assertFalse(pgDdl.isEmpty());
        StringBuilder sb = new StringBuilder();
        for (String stmt : pgDdl) {
            sb.append(stmt).append('\n');
        }
        String allPg = sb.toString();
        Assert.assertTrue(allPg.contains("ai4j_harness_project_members"));
        Assert.assertTrue(allPg.contains("ai4j_harness_project_invites"));
        Assert.assertTrue(allPg.contains("ai4j_harness_project_device_bindings"));
        Assert.assertTrue(allPg.contains("ai4j_harness_project_binding_specs"));
        Assert.assertTrue(allPg.contains("FORCE ROW LEVEL SECURITY"));
    }

    private static HttpResult http(String method, String urlStr, String bearerToken, String jsonBody) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(10000);
        if (bearerToken != null) {
            conn.setRequestProperty("Authorization", "Bearer " + bearerToken);
        }
        if (jsonBody != null) {
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json");
            byte[] bytes = jsonBody.getBytes(StandardCharsets.UTF_8);
            try (OutputStream out = conn.getOutputStream()) {
                out.write(bytes);
            }
        }
        int status = conn.getResponseCode();
        InputStream stream = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String body = stream == null ? "" : readAll(stream);
        conn.disconnect();
        return new HttpResult(status, body);
    }

    private static String readAll(InputStream in) throws IOException {
        try (InputStream closed = in; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = closed.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static void deleteRecursively(Path root) {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try (java.util.stream.Stream<Path> walk = Files.walk(root)) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // Best-effort cleanup.
                }
            });
        } catch (IOException ignored) {
            // Best-effort cleanup.
        }
    }

    private static final class HttpResult {
        final int status;
        final String body;

        HttpResult(int status, String body) {
            this.status = status;
            this.body = body;
        }
    }
}

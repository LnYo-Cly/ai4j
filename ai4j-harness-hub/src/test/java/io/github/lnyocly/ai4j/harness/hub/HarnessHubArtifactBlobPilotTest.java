package io.github.lnyocly.ai4j.harness.hub;

import io.github.lnyocly.ai4j.HarnessArtifactReviewController;
import io.github.lnyocly.ai4j.harness.ArtifactStoreService;
import io.github.lnyocly.ai4j.harness.HarnessBlobStore;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.LocalHarnessBlobStore;
import io.github.lnyocly.ai4j.harness.VersionedGovernanceSupport;
import org.junit.Assert;
import org.junit.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Full Spring Boot hub pilot verification for W10 confirming:
 * <ul>
 *   <li>{@link HarnessHubApplication} auto-wires {@link LocalHarnessBlobStore} under
 *       {@code <data-dir>/blobs}, {@link ArtifactStoreService}, and {@link HarnessArtifactReviewController}.</li>
 *   <li>Cross-machine artifact uploads persist in Hub blob storage across Hub restarts with
 *       byte-identical downloads and {@code ETag} matching.</li>
 *   <li>{@code LOCAL_ONLY} artifacts return {@code 409 ARTIFACT_LOCAL_ONLY} over real HTTP.</li>
 * </ul>
 */
public class HarnessHubArtifactBlobPilotTest {

    @Test
    @SuppressWarnings("unchecked")
    public void hubAutoWiresBlobStoreAndArtifactReviewControllerAndPersistsBlobsAcrossRestart() throws Exception {
        Path tempRoot = Files.createTempDirectory("ai4j-hub-w10-");
        Path dataDir = tempRoot.resolve("data");
        String ownerToken = "hub-w10-owner-tok-" + System.nanoTime();
        byte[] payload = "hub-cross-machine-artifact-bytes-v1".getBytes(StandardCharsets.UTF_8);

        String expectedSha;
        ConfigurableApplicationContext firstCtx = null;
        try {
            HarnessHubCliArgs cli = HarnessHubCliArgs.parse(new String[]{
                    "--server.port=0",
                    "--no-ui",
                    "--ai4j.harness.hub.data-dir=" + dataDir.toAbsolutePath(),
                    "--ai4j.harness.hub.auth.static-token=" + ownerToken
            });
            firstCtx = SpringApplication.run(HarnessHubApplication.class, cli.toSpringArgsArray());

            HarnessBlobStore blobStore = firstCtx.getBean(HarnessBlobStore.class);
            Assert.assertTrue(blobStore instanceof LocalHarnessBlobStore);
            Assert.assertNotNull(firstCtx.getBean(ArtifactStoreService.class));
            Assert.assertNotNull(firstCtx.getBean(HarnessArtifactReviewController.class));
            Assert.assertTrue("Hub blobs directory must be initialized under data-dir",
                    Files.isDirectory(dataDir.resolve("blobs")));

            int port = Integer.parseInt(firstCtx.getEnvironment().getProperty("local.server.port"));
            String base = "http://127.0.0.1:" + port + "/api/harness";

            // 1. Upload CENTER_PUBLISHED artifact
            Map<String, Object> upReq = new LinkedHashMap<String, Object>();
            upReq.put("artifactId", "hub-art-01");
            upReq.put("scopeKey", "hub-pilot");
            upReq.put("name", "pilot-output.txt");
            upReq.put("contentType", "text/plain");
            upReq.put("contentBase64", Base64.getEncoder().encodeToString(payload));
            upReq.put("availabilityScope", "CENTER_PUBLISHED");
            HttpResult upRes = http("POST", base + "/artifacts/upload", ownerToken, HarnessJson.toJson(upReq));
            Assert.assertEquals(200, upRes.status);
            Map<String, Object> upMap = HarnessJson.parseMap(upRes.bodyText());
            expectedSha = String.valueOf(upMap.get("sha256"));
            Assert.assertEquals("CENTER_PUBLISHED", upMap.get("availabilityScope"));
            Assert.assertEquals(Boolean.TRUE, upMap.get("downloadable"));

            // 2. Register LOCAL_ONLY artifact and verify 409 ARTIFACT_LOCAL_ONLY on content read
            Map<String, Object> localReq = new LinkedHashMap<String, Object>();
            localReq.put("artifactId", "hub-local-02");
            localReq.put("scopeKey", "hub-pilot");
            localReq.put("name", "edge-only.bin");
            localReq.put("availabilityScope", "LOCAL_ONLY");
            HttpResult localUp = http("POST", base + "/artifacts/upload", ownerToken, HarnessJson.toJson(localReq));
            Assert.assertEquals(200, localUp.status);

            HttpResult localDl = http("GET", base + "/artifacts/hub-local-02/content", ownerToken, null);
            Assert.assertEquals(409, localDl.status);
            Map<String, Object> localErr = (Map<String, Object>) HarnessJson.parseMap(localDl.bodyText()).get("error");
            Assert.assertEquals(VersionedGovernanceSupport.ERROR_ARTIFACT_LOCAL_ONLY, localErr.get("code"));
        } finally {
            if (firstCtx != null) {
                firstCtx.close();
            }
        }

        // 3. Restart Hub on same data-dir and confirm byte-identical download + ETag survive restart!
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

            HttpResult dlRes = http("GET", base + "/artifacts/hub-art-01/content", ownerToken, null);
            Assert.assertEquals(200, dlRes.status);
            Assert.assertEquals("\"" + expectedSha + "\"", dlRes.etag);
            Assert.assertArrayEquals(payload, dlRes.bodyBytes);
        } finally {
            if (secondCtx != null) {
                secondCtx.close();
            }
            deleteRecursively(tempRoot);
        }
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
            try (OutputStream out = conn.getOutputStream()) {
                out.write(jsonBody.getBytes(StandardCharsets.UTF_8));
            }
        }
        int status = conn.getResponseCode();
        String etag = conn.getHeaderField("ETag");
        InputStream stream = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
        byte[] bytes = stream == null ? new byte[0] : readAllBytes(stream);
        conn.disconnect();
        return new HttpResult(status, etag, bytes);
    }

    private static byte[] readAllBytes(InputStream in) throws IOException {
        try (InputStream closed = in; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = closed.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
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
        final String etag;
        final byte[] bodyBytes;

        HttpResult(int status, String etag, byte[] bodyBytes) {
            this.status = status;
            this.etag = etag;
            this.bodyBytes = bodyBytes;
        }

        String bodyText() {
            return new String(bodyBytes, StandardCharsets.UTF_8);
        }
    }
}

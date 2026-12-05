package io.github.lnyocly.ai4j.harness;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Tests for T2 Pillar 3: {@link HarnessBlobStore} SPI, {@link LocalHarnessBlobStore},
 * pure Java 8 SigV4 {@link S3HarnessBlobStore}, tenant isolation, path-traversal
 * rejection, and Claim-Check offload hooks for execution logs, evidence, and typed artifacts.
 */
public class HarnessBlobStoreTest {

    private Path tempDir;

    @Before
    public void setUp() throws Exception {
        tempDir = Files.createTempDirectory("ai4j-blob-test-");
    }

    @After
    public void tearDown() throws Exception {
        if (tempDir != null && Files.exists(tempDir)) {
            Files.walk(tempDir)
                    .sorted(Comparator.reverseOrder())
                    .forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (Exception ignored) {
                            // Best effort temp cleanup.
                        }
                    });
        }
    }

    @Test
    public void localBlobStoreDedupTenantIsolationAndPathTraversalDefense() {
        LocalHarnessBlobStore blobStore = new LocalHarnessBlobStore(tempDir.resolve("blobs"));
        byte[] payload = "large execution trace payload".getBytes(StandardCharsets.UTF_8);

        HarnessBlobRecord rec1 = blobStore.put("tenant-a", "harness-1", payload,
                "text/plain", "EXECUTION", "exe-1", "worker:w1", null);
        HarnessBlobRecord rec2 = blobStore.put("tenant-a", "harness-1", payload,
                "text/plain", "EXECUTION", "exe-2", "worker:w1", null);

        Assert.assertEquals(LocalHarnessBlobStore.BACKEND_ID, rec1.getStorageBackend());
        Assert.assertEquals(rec1.getSha256(), rec2.getSha256());
        Assert.assertEquals("tenant-a/harness-1/" + rec1.getSha256(), rec1.getStorageKey());
        Assert.assertEquals(rec1.getStorageKey(), rec2.getStorageKey());
        Assert.assertTrue(blobStore.exists("tenant-a", "harness-1", rec1.getSha256()));
        Assert.assertArrayEquals(payload, blobStore.get("tenant-a", rec1));

        // Cross-tenant read must fail with BLOB_TENANT_VIOLATION
        try {
            blobStore.get("tenant-b", rec1);
            Assert.fail("cross-tenant blob read must be denied");
        } catch (HarnessConflictException expected) {
            Assert.assertEquals(HarnessBlobKeys.ERROR_BLOB_TENANT_VIOLATION, expected.getErrorCode());
        }

        // Tenant B cannot see Tenant A's blob even with same sha256
        Assert.assertFalse(blobStore.exists("tenant-b", "harness-1", rec1.getSha256()));

        // Path traversal payloads must fail with BLOB_PATH_TRAVERSAL
        String[] badSegments = new String[]{"../etc", "a/b", "a\\b", ".hidden", "foo..bar"};
        for (String bad : badSegments) {
            try {
                blobStore.put(bad, "harness-1", payload, "text/plain", null, null, null, null);
                Assert.fail("expected BLOB_PATH_TRAVERSAL for tenant segment: " + bad);
            } catch (HarnessConflictException expected) {
                Assert.assertEquals(HarnessBlobKeys.ERROR_BLOB_PATH_TRAVERSAL, expected.getErrorCode());
            }
        }
        try {
            blobStore.get("tenant-a", "harness-1", "../" + rec1.getSha256());
            Assert.fail("expected BLOB_PATH_TRAVERSAL for malicious sha256");
        } catch (HarnessConflictException expected) {
            Assert.assertEquals(HarnessBlobKeys.ERROR_BLOB_PATH_TRAVERSAL, expected.getErrorCode());
        }

        // Delete works and subsequent get returns BLOB_NOT_FOUND
        Assert.assertTrue(blobStore.delete("tenant-a", "harness-1", rec1.getSha256()));
        Assert.assertFalse(blobStore.exists("tenant-a", "harness-1", rec1.getSha256()));
        try {
            blobStore.get("tenant-a", "harness-1", rec1.getSha256());
            Assert.fail("expected BLOB_NOT_FOUND after delete");
        } catch (HarnessConflictException expected) {
            Assert.assertEquals(HarnessBlobKeys.ERROR_BLOB_NOT_FOUND, expected.getErrorCode());
        }
    }

    @Test
    public void s3BlobStoreSigV4RoundTripDedupAndTenantIsolation() throws Exception {
        final Map<String, byte[]> objects = new ConcurrentHashMap<String, byte[]>();
        final AtomicInteger putCalls = new AtomicInteger();
        final AtomicInteger headCalls = new AtomicInteger();
        final Map<String, String> lastPutHeaders = new ConcurrentHashMap<String, String>();
        final java.util.List<String> serverTrace = java.util.Collections.synchronizedList(new java.util.ArrayList<String>());

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                try {
                    String method = exchange.getRequestMethod();
                    String path = exchange.getRequestURI().getRawPath();
                    String auth = exchange.getRequestHeaders().getFirst("Authorization");
                    String amzDate = exchange.getRequestHeaders().getFirst("x-amz-date");
                    String contentSha = exchange.getRequestHeaders().getFirst("x-amz-content-sha256");
                    serverTrace.add(method + " " + path + " auth=" + (auth != null) + " date=" + (amzDate != null));

                    if (auth == null || !auth.startsWith("AWS4-HMAC-SHA256 Credential=AKIA_TEST/")
                            || amzDate == null || contentSha == null) {
                        readAll(exchange.getRequestBody());
                        send(exchange, 403, "missing SigV4 headers".getBytes(StandardCharsets.UTF_8));
                        return;
                    }

                    if ("HEAD".equals(method)) {
                        headCalls.incrementAndGet();
                        byte[] existing = objects.get(path);
                        if (existing == null) {
                            exchange.sendResponseHeaders(404, -1);
                        } else {
                            exchange.getResponseHeaders().set("Content-Length", String.valueOf(existing.length));
                            exchange.sendResponseHeaders(200, -1);
                        }
                        exchange.close();
                        return;
                    }
                    if ("PUT".equals(method)) {
                        putCalls.incrementAndGet();
                        lastPutHeaders.put("Authorization", auth);
                        lastPutHeaders.put("x-amz-date", amzDate);
                        lastPutHeaders.put("x-amz-content-sha256", contentSha);
                        byte[] body = readAll(exchange.getRequestBody());
                        objects.put(path, body);
                        send(exchange, 200, "OK".getBytes(StandardCharsets.UTF_8));
                        return;
                    }
                    if ("GET".equals(method)) {
                        byte[] existing = objects.get(path);
                        if (existing == null) {
                            send(exchange, 404, "NoSuchKey".getBytes(StandardCharsets.UTF_8));
                        } else {
                            send(exchange, 200, existing);
                        }
                        return;
                    }
                    if ("DELETE".equals(method)) {
                        objects.remove(path);
                        exchange.sendResponseHeaders(204, -1);
                        exchange.close();
                        return;
                    }
                    send(exchange, 405, new byte[0]);
                } catch (Throwable t) {
                    serverTrace.add("ERR:" + t);
                    throw new IOException(t);
                }
            }
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            S3HarnessBlobStore s3 = S3HarnessBlobStore.builder()
                    .endpoint("http://127.0.0.1:" + port)
                    .bucket("ai4j-artifacts")
                    .region("us-east-1")
                    .accessKey("AKIA_TEST")
                    .secretKey("SECRET_TEST_KEY")
                    .keyPrefix("prod/blobs")
                    .pathStyleAccess(true)
                    .build();

            byte[] content = "s3 binary artifact content 12345".getBytes(StandardCharsets.UTF_8);
            HarnessBlobRecord rec1 = s3.put("tenant-s3", "h-s3", content,
                    "application/octet-stream", "EVIDENCE", "ev-1", "agent:a1", null);
            Assert.assertEquals(S3HarnessBlobStore.BACKEND_ID, rec1.getStorageBackend());
            Assert.assertEquals("tenant-s3/h-s3/" + rec1.getSha256(), rec1.getStorageKey());
            Assert.assertEquals(1, putCalls.get());
            Assert.assertEquals(rec1.getSha256(), lastPutHeaders.get("x-amz-content-sha256"));
            Assert.assertTrue(lastPutHeaders.get("Authorization").contains("/us-east-1/s3/aws4_request"));

            // Second put of identical bytes hits HEAD dedup and performs ZERO additional PUT
            HarnessBlobRecord rec2 = s3.put("tenant-s3", "h-s3", content,
                    "application/octet-stream", "EVIDENCE", "ev-2", "agent:a1", null);
            Assert.assertEquals(1, putCalls.get());
            Assert.assertTrue(headCalls.get() >= 2);
            Assert.assertEquals(rec1.getSha256(), rec2.getSha256());

            // GET round-trip
            Assert.assertArrayEquals(content, s3.get("tenant-s3", rec1));

            // Cross-tenant GET blocked locally before network call
            try {
                s3.get("tenant-other", rec1);
                Assert.fail("cross-tenant S3 blob read must fail");
            } catch (HarnessConflictException expected) {
                Assert.assertEquals(HarnessBlobKeys.ERROR_BLOB_TENANT_VIOLATION, expected.getErrorCode());
            }

            // DELETE + 404 verification
            Assert.assertTrue(s3.delete("tenant-s3", "h-s3", rec1.getSha256()));
            Assert.assertFalse(s3.exists("tenant-s3", "h-s3", rec1.getSha256()));
        } catch (Throwable t) {
            throw new AssertionError("S3 test failed; serverTrace=" + serverTrace, t);
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void gatewayOffloadsLargeExecutionLogsEvidenceAndTypedArtifactsToBlobIndex() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:blob_gw_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");

        JdbcHarnessStore store = JdbcHarnessStore.multiTenant(ds, "h-blob-gw");
        LocalHarnessBlobStore blobStore = new LocalHarnessBlobStore(tempDir.resolve("gw-blobs"));
        try {
            final HarnessCommandGateway gateway = new HarnessCommandGateway(store);
            gateway.setBlobStore(blobStore);
            gateway.setBlobOffloadThresholdBytes(128L);

            final StringBuilder bigLog = new StringBuilder();
            for (int i = 0; i < 40; i++) {
                bigLog.append("execution-log-line-").append(i).append("-payload-content\n");
            }
            final String fullOutput = bigLog.toString();

            final String[] capturedBlobId = new String[1];
            TenantContext.runWithTenant("tenant-alpha", new Runnable() {
                @Override
                public void run() {
                    HarnessActor human = HarnessActor.human("ops-blob");
                    gateway.createTask(HarnessTaskSpec.builder()
                            .taskId("task-blob-1").title("Blob offload task").build(), human);
                    ExecutionRecord exe = gateway.createExecution(HarnessExecutionSpec.builder()
                            .executionId("exe-blob-1").taskId("task-blob-1").build(), human);
                    ExecutionRecord claimed = gateway.claimExecution(exe.getExecutionId(), "worker-b1", 30_000L);

                    // 1) Large outputText automatically offloaded on persistExecutionOutcome
                    ExecutionRecord finished = gateway.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                            .executionId(exe.getExecutionId())
                            .leaseId(claimed.getLeaseId())
                            .fencingToken(claimed.getFencingToken())
                            .status(ExecutionStatus.SUCCEEDED)
                            .outputText(fullOutput)
                            .build());
                    Assert.assertNotNull(finished.getOutputBlobId());
                    Assert.assertTrue(finished.getOutputText().startsWith(HarnessBlobStore.BLOB_URI_PREFIX));
                    Assert.assertEquals(fullOutput, gateway.resolveOutputText(finished));
                    capturedBlobId[0] = finished.getOutputBlobId();

                    List<HarnessBlobRecord> execBlobs = gateway.listBlobsByEntity("EXECUTION", "exe-blob-1");
                    Assert.assertEquals(1, execBlobs.size());
                    Assert.assertEquals(finished.getOutputBlobId(), execBlobs.get(0).getBlobId());
                    Assert.assertNotNull(gateway.findBlobBySha256(execBlobs.get(0).getSha256()));

                    // 2) recordBlobEvidence offloads binary/text payload
                    byte[] evBytes = "raw junit xml report content ...".getBytes(StandardCharsets.UTF_8);
                    EvidenceRecord ev = gateway.recordBlobEvidence(HarnessEvidenceSpec.builder()
                            .evidenceId("ev-blob-1")
                            .taskId("task-blob-1")
                            .executionId("exe-blob-1")
                            .kind("junit-report")
                            .summary("Surefire report")
                            .build(), evBytes, "application/xml", human);
                    Assert.assertTrue(ev.getContentRef().startsWith(HarnessBlobStore.BLOB_URI_PREFIX));
                    List<HarnessBlobRecord> evBlobs = gateway.listBlobsByEntity("EVIDENCE", "ev-blob-1");
                    Assert.assertEquals(1, evBlobs.size());
                    Assert.assertArrayEquals(evBytes, gateway.readBlob(evBlobs.get(0).getBlobId()));

                    // 3) Large TypedArtifactRecord offloaded & transparently hydrated
                    VerticalKind<LargeReport> kind = VerticalKind.of("large-report", 1, LargeReport.class);
                    gateway.registerVerticalKind(kind);
                    TypedArtifactRecord art = gateway.recordTypedArtifact(
                            kind, "task-blob-1", "exe-blob-1", null,
                            new LargeReport("summary", fullOutput), human);
                    Assert.assertNull("offloaded artifact should not inline huge payloadJson", art.getPayloadJson());
                    Assert.assertNotNull(art.getBlobId());
                    Assert.assertTrue(art.getBlobStorageKey().startsWith("tenant-alpha/h-blob-gw/"));

                    LargeReport hydrated = gateway.readTypedArtifact(kind, art.getArtifactId());
                    Assert.assertEquals("summary", hydrated.getTitle());
                    Assert.assertEquals(fullOutput, hydrated.getBody());
                }
            });

            // Cross-tenant metadata & byte access from tenant-beta must see nothing / fail
            TenantContext.runWithTenant("tenant-beta", new Runnable() {
                @Override
                public void run() {
                    Assert.assertNull(gateway.getBlobRecord(capturedBlobId[0]));
                    try {
                        gateway.readBlob(capturedBlobId[0]);
                        Assert.fail("tenant-beta must not read tenant-alpha blob");
                    } catch (HarnessConflictException expected) {
                        Assert.assertEquals(HarnessBlobKeys.ERROR_BLOB_NOT_FOUND, expected.getErrorCode());
                    }
                }
            });
        } finally {
            store.close();
        }
    }

    @Test
    public void pinnedTenantDefaultJdbcAndFileStoresResolveBlobTenantSafely() throws Exception {
        Path blobRoot = tempDir.resolve("pinned-blobs");
        LocalHarnessBlobStore localBlobStore = new LocalHarnessBlobStore(blobRoot);

        // 1) JdbcHarnessStore.forTenant("tenant-pinned") works WITHOUT thread-local TenantContext
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:blob_pinned_" + UUID.randomUUID().toString().replace("-", "") + ";DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");
        JdbcHarnessStore pinnedStore = JdbcHarnessStore.forTenant(ds, "tenant-pinned", "h-pinned");
        try {
            final HarnessCommandGateway gateway = new HarnessCommandGateway(pinnedStore);
            gateway.setBlobStore(localBlobStore);
            gateway.setBlobOffloadThresholdBytes(32L);
            Assert.assertNull("precondition: TenantContext unbound", TenantContext.currentTenantId());

            HarnessActor human = HarnessActor.human("op-1");
            TaskRecord task = gateway.createTask(HarnessTaskSpec.builder()
                    .taskId("task-pinned").title("Pinned tenant blob test").build(), human);
            ExecutionRecord exec = gateway.createExecution(HarnessExecutionSpec.builder()
                    .executionId("exe-pinned").taskId(task.getTaskId()).build(), human);
            ExecutionRecord claimed = gateway.claimExecution(exec.getExecutionId(), "w-1", 30_000L);

            String hugeOut = "pinned-tenant-output-exceeding-32-bytes-threshold-0123456789";
            ExecutionRecord finished = gateway.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                    .executionId(claimed.getExecutionId())
                    .leaseId(claimed.getLeaseId())
                    .fencingToken(claimed.getFencingToken())
                    .status(ExecutionStatus.SUCCEEDED)
                    .outputText(hugeOut)
                    .build());
            Assert.assertTrue(finished.getOutputText().startsWith(HarnessBlobStore.BLOB_URI_PREFIX + "tenant-pinned/"));
            Assert.assertEquals(hugeOut, gateway.resolveOutputText(finished));

            byte[] evData = "pinned-evidence-bytes".getBytes(StandardCharsets.UTF_8);
            EvidenceRecord ev = gateway.recordBlobEvidence(HarnessEvidenceSpec.builder()
                    .evidenceId("ev-pinned").taskId(task.getTaskId()).executionId(exec.getExecutionId())
                    .kind("log").summary("pinned log").build(), evData, "text/plain", human);
            Assert.assertTrue(ev.getContentRef().startsWith(HarnessBlobStore.BLOB_URI_PREFIX + "tenant-pinned/"));
            HarnessBlobRecord evBlob = gateway.listBlobsByEntity("EVIDENCE", "ev-pinned").get(0);
            Assert.assertArrayEquals(evData, gateway.readBlob(evBlob.getBlobId()));
            Assert.assertArrayEquals(evData, gateway.readBlobBySha256(evBlob.getSha256()));

            VerticalKind<LargeReport> kind = VerticalKind.of("pinned-report", 1, LargeReport.class);
            gateway.registerVerticalKind(kind);
            TypedArtifactRecord art = gateway.recordTypedArtifact(
                    kind, task.getTaskId(), exec.getExecutionId(), null,
                    new LargeReport("pinned", hugeOut), human);
            Assert.assertEquals(hugeOut, gateway.readTypedArtifact(kind, art.getArtifactId()).getBody());

            // Mismatched thread-local TenantContext must fail closed BEFORE writing any orphaned bytes
            final String evSha = evBlob.getSha256();
            final ExecutionRecord finalFinished = finished;
            TenantContext.runWithTenant("tenant-other", new Runnable() {
                @Override
                public void run() {
                    try {
                        gateway.putBlob("orphan-attempt".getBytes(StandardCharsets.UTF_8),
                                "text/plain", "TASK", "task-pinned", null, human);
                        Assert.fail("mismatched thread tenant must fail closed with TENANT_MISMATCH");
                    } catch (HarnessConflictException expected) {
                        Assert.assertEquals(TenantContext.ERROR_TENANT_MISMATCH, expected.getErrorCode());
                    }
                    try {
                        gateway.readBlobBySha256(evSha);
                        Assert.fail("readBlobBySha256 must enforce pinned tenant fence");
                    } catch (HarnessConflictException expected) {
                        Assert.assertEquals(TenantContext.ERROR_TENANT_MISMATCH, expected.getErrorCode());
                    }
                    try {
                        gateway.resolveOutputText(finalFinished);
                        Assert.fail("resolveOutputText must enforce pinned tenant fence");
                    } catch (HarnessConflictException expected) {
                        Assert.assertEquals(TenantContext.ERROR_TENANT_MISMATCH, expected.getErrorCode());
                    }
                }
            });
            Assert.assertFalse("no orphaned blob directory must be written under tenant-other",
                    Files.exists(blobRoot.resolve("tenant-other")));
        } finally {
            pinnedStore.close();
        }

        // 2) FileHarnessStore WITHOUT thread-local TenantContext resolves to default tenant cleanly
        FileHarnessStore fileStore = new FileHarnessStore(
                new FileHarnessConfig(tempDir.resolve("file-harness-store"), "h-file"));
        HarnessCommandGateway fileGateway = new HarnessCommandGateway(fileStore);
        fileGateway.setBlobStore(localBlobStore);
        fileGateway.setBlobOffloadThresholdBytes(32L);
        Assert.assertNull(TenantContext.currentTenantId());
        HarnessActor human = HarnessActor.human("op-file");
        TaskRecord fileTask = fileGateway.createTask(HarnessTaskSpec.builder()
                .taskId("task-file").title("File store blob test").build(), human);
        ExecutionRecord fileExec = fileGateway.createExecution(HarnessExecutionSpec.builder()
                .executionId("exe-file").taskId(fileTask.getTaskId()).build(), human);
        ExecutionRecord fileClaimed = fileGateway.claimExecution(fileExec.getExecutionId(), "w-f", 30_000L);
        String fileOut = "file-harness-store-output-exceeding-32-bytes-threshold-9876543210";
        ExecutionRecord fileFinished = fileGateway.persistExecutionOutcome(HarnessExecutionOutcome.builder()
                .executionId(fileClaimed.getExecutionId())
                .leaseId(fileClaimed.getLeaseId())
                .fencingToken(fileClaimed.getFencingToken())
                .status(ExecutionStatus.SUCCEEDED)
                .outputText(fileOut)
                .build());
        Assert.assertTrue(fileFinished.getOutputText().startsWith(HarnessBlobStore.BLOB_URI_PREFIX + "default/"));
        Assert.assertEquals(fileOut, fileGateway.resolveOutputText(fileFinished));

        VerticalKind<LargeReport> fileKind = VerticalKind.of("file-report", 1, LargeReport.class);
        fileGateway.registerVerticalKind(fileKind);
        TypedArtifactRecord fileArt = fileGateway.recordTypedArtifact(
                fileKind, fileTask.getTaskId(), fileExec.getExecutionId(), null,
                new LargeReport("file", fileOut), human);
        Assert.assertEquals(fileOut, fileGateway.readTypedArtifact(fileKind, fileArt.getArtifactId()).getBody());
    }

    private static byte[] readAll(InputStream in) throws IOException {
        try (InputStream stream = in; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = stream.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    private static void send(HttpExchange exchange, int status, byte[] body) throws IOException {
        if (body == null || body.length == 0) {
            exchange.sendResponseHeaders(status, -1);
            exchange.close();
            return;
        }
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
        exchange.close();
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class LargeReport {
        private String title;
        private String body;
    }
}

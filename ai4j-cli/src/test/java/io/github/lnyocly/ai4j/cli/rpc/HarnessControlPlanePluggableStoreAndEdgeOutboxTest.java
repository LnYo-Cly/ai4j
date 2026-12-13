package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.ExecutionStatus;
import io.github.lnyocly.ai4j.harness.FileHarnessStore;
import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessControlPlaneProtocol;
import io.github.lnyocly.ai4j.harness.HarnessExecutionOutcome;
import io.github.lnyocly.ai4j.harness.HarnessJson;
import io.github.lnyocly.ai4j.harness.HarnessLeaseCoordinator;
import io.github.lnyocly.ai4j.harness.JdbcHarnessStore;
import io.github.lnyocly.ai4j.harness.LocalHarnessBlobStore;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Verifies {@link HarnessControlPlaneService} pluggable storage ({@link JdbcHarnessStore} /
 * {@link LocalHarnessBlobStore} + legacy {@link FileHarnessStore} parity),
 * {@link EdgeOutcomeOutbox} disk persistence &amp; FIFO backoff, and {@link FleetEdgeWorkerRunner}
 * center-restart idempotent replay, {@code EPOCH_FENCED} graceful cancellation preserving local
 * workspace, and {@code 426 PROTOCOL_VERSION_UNSUPPORTED} retry halt.
 */
public class HarnessControlPlanePluggableStoreAndEdgeOutboxTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void testHarnessControlPlaneServiceSupportsPluggableStoreAndBlobStoreWhilePreservingLegacyDefault() throws Exception {
        Path legacyWs = temporaryFolder.newFolder("legacy-ws").toPath();
        try (HarnessControlPlaneService sqliteDefault = new HarnessControlPlaneService(legacyWs, null, null, null)) {
            Assert.assertTrue("Default 4-arg constructor must now use embedded SQLite JdbcHarnessStore",
                    sqliteDefault.getStore() instanceof JdbcHarnessStore);
            Assert.assertEquals(io.github.lnyocly.ai4j.harness.HarnessSqlDialect.SQLITE,
                    ((JdbcHarnessStore) sqliteDefault.getStore()).getDialect());
            Assert.assertNull(sqliteDefault.getBlobStore());
        }
        String prevStoreMode = System.getProperty(LocalSqliteStoreBootstrap.SYS_PROP_STORE_MODE);
        System.setProperty(LocalSqliteStoreBootstrap.SYS_PROP_STORE_MODE, LocalSqliteStoreBootstrap.MODE_FILE);
        try (HarnessControlPlaneService legacy = new HarnessControlPlaneService(legacyWs, null, null, null)) {
            Assert.assertTrue("Explicit file mode override must still support FileHarnessStore",
                    legacy.getStore() instanceof FileHarnessStore);
            Assert.assertNull(legacy.getBlobStore());
        } finally {
            if (prevStoreMode == null) {
                System.clearProperty(LocalSqliteStoreBootstrap.SYS_PROP_STORE_MODE);
            } else {
                System.setProperty(LocalSqliteStoreBootstrap.SYS_PROP_STORE_MODE, prevStoreMode);
            }
        }

        // Pluggable store + LocalHarnessBlobStore via withStore(...)
        Path customWs = temporaryFolder.newFolder("custom-ws").toPath();
        Path customStoreDir = temporaryFolder.newFolder("external-store").toPath();
        Path blobDir = temporaryFolder.newFolder("blob-store").toPath();
        FileHarnessStore externalStore = new FileHarnessStore(
                io.github.lnyocly.ai4j.harness.FileHarnessConfig.builder()
                        .directory(customStoreDir)
                        .harnessId("external-harness")
                        .build());
        LocalHarnessBlobStore blobStore = new LocalHarnessBlobStore(blobDir);

        try (HarnessControlPlaneService plugged = HarnessControlPlaneService.withStore(
                customWs, externalStore, blobStore,
                () -> "sess-plugged", () -> "agent:plugged", null)) {
            Assert.assertSame(externalStore, plugged.getStore());
            Assert.assertSame(blobStore, plugged.getBlobStore());
            Assert.assertSame(blobStore, plugged.getGateway().getBlobStore());

            ObjectNode taskParams = CliJson.newObject();
            taskParams.put("title", "Pluggable Store Task");
            taskParams.put("goal", "Verify control plane writes through injected HarnessStore");
            Map<String, Object> created = plugged.createTask(taskParams);
            Assert.assertNotNull(created.get("task"));

            // Verify schedule mutation works via generic HarnessStore.update(...)
            ObjectNode schedParams = CliJson.newObject();
            schedParams.put("name", "Nightly check");
            schedParams.put("cronExpression", "0 0 * * *");
            schedParams.put("enabled", true);
            @SuppressWarnings("unchecked")
            Map<String, Object> schedMap = (Map<String, Object>) plugged.createSchedule(schedParams).get("schedule");
            String scheduleId = String.valueOf(schedMap.get("scheduleId"));

            ObjectNode toggleParams = CliJson.newObject();
            toggleParams.put("scheduleId", scheduleId);
            toggleParams.put("enabled", false);
            @SuppressWarnings("unchecked")
            Map<String, Object> toggled = (Map<String, Object>) plugged.toggleSchedule(toggleParams).get("schedule");
            Assert.assertEquals(Boolean.FALSE, toggled.get("enabled"));
        }

        // Pluggable JDBC store + LocalHarnessBlobStore via withJdbcStore(...) reusing caller DataSource!
        Path jdbcWs = temporaryFolder.newFolder("jdbc-ws").toPath();
        Path jdbcBlobDir = temporaryFolder.newFolder("jdbc-blob-store").toPath();
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:cli_cp_" + java.util.UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");
        LocalHarnessBlobStore jdbcBlobStore = new LocalHarnessBlobStore(jdbcBlobDir);

        try (HarnessControlPlaneService jdbcCp = HarnessControlPlaneService.withJdbcStore(
                jdbcWs, ds, "tenant-cli", jdbcBlobStore,
                () -> "sess-jdbc", () -> "agent:jdbc", null)) {
            Assert.assertTrue("withJdbcStore must wire JdbcHarnessStore",
                    jdbcCp.getStore() instanceof JdbcHarnessStore);
            Assert.assertSame(jdbcBlobStore, jdbcCp.getBlobStore());
            Assert.assertSame(jdbcBlobStore, jdbcCp.getGateway().getBlobStore());

            ObjectNode taskParams = CliJson.newObject();
            taskParams.put("title", "JDBC-Backed CLI Task");
            taskParams.put("goal", "Verify H2 JdbcHarnessStore works transparently in CLI control plane");
            Map<String, Object> created = jdbcCp.createTask(taskParams);
            Assert.assertNotNull(created.get("task"));
            Assert.assertEquals(1, jdbcCp.getGateway().listTasksPage(jdbcCp.getScopeKey(), null, null, 10).getItems().size());
        }
    }

    @Test
    public void testEdgeOutcomeOutboxPersistsAcrossRestartAndFlushesIdempotentlyInOrder() throws Exception {
        Path stateDir = temporaryFolder.newFolder("edge-outbox-restart").toPath();
        final AtomicLong now = new AtomicLong(1_000_000L);

        // Simulate center outage during initial execution, then edge process restart on the SAME stateDir!
        final AtomicBoolean centerUp = new AtomicBoolean(false);
        final List<String> deliveredKeys = new CopyOnWriteArrayList<String>();
        final Map<String, Integer> centerDedupeCounts = new LinkedHashMap<String, Integer>();

        final List<ExecutionRecord> queue = new CopyOnWriteArrayList<ExecutionRecord>();
        queue.add(ExecutionRecord.builder()
                .executionId("exe-1")
                .taskId("task-1")
                .leaseId("lease-1")
                .fencingToken(1L)
                .status(ExecutionStatus.RUNNING)
                .build());
        queue.add(ExecutionRecord.builder()
                .executionId("exe-2")
                .taskId("task-2")
                .leaseId("lease-2")
                .fencingToken(1L)
                .status(ExecutionStatus.RUNNING)
                .build());

        FleetEdgeWorkerRunner.EdgeCenterClient flakyClient = new FleetEdgeWorkerRunner.EdgeCenterClient() {
            @Override
            public boolean ensureReady() {
                return true;
            }

            @Override
            public List<ExecutionRecord> claimExecutions(String nodeId, String workerId, List<String> tags,
                                                         int maxCount, long leaseDurationMs, int protocolVersion) {
                if (queue.isEmpty()) {
                    return Collections.emptyList();
                }
                ExecutionRecord next = queue.remove(0);
                return Collections.singletonList(next);
            }

            @Override
            public void heartbeat(String nodeId, String executionId, String leaseId,
                                  long fencingToken, long leaseDurationMs, int protocolVersion) {
                // No-op for short synchronous execution
            }

            @Override
            public void reportOutcome(String nodeId, String idempotencyKey,
                                      HarnessExecutionOutcome outcome, int protocolVersion) throws IOException {
                if (!centerUp.get()) {
                    throw new IOException("Simulated center 503 during rolling restart");
                }
                deliveredKeys.add(idempotencyKey);
                synchronized (centerDedupeCounts) {
                    Integer prev = centerDedupeCounts.get(idempotencyKey);
                    centerDedupeCounts.put(idempotencyKey, Integer.valueOf(prev == null ? 1 : prev.intValue() + 1));
                }
            }

            @Override
            public void close() {
            }
        };

        // Run #1: center drops on outcome submission -> outbox persists exe-1 on disk!
        try (FleetEdgeWorkerRunner runner1 = new FleetEdgeWorkerRunner(
                "http://center.local", "edge-n1", "Edge N1", Collections.singletonList("coding"),
                50L, 60_000L, 5_000L, 1, stateDir, 100L, 1_000L,
                flakyClient,
                new FleetEdgeWorkerRunner.CancellableExecutionHandler() {
                    @Override
                    public FleetEdgeWorkerRunner.ExecutionOutput execute(
                            ExecutionRecord execution, FleetEdgeWorkerRunner.ExecutionContext context) {
                        return new FleetEdgeWorkerRunner.ExecutionOutput(
                                "done:" + execution.getExecutionId(), "summary", null);
                    }
                },
                now::get)) {
            Assert.assertEquals(1, runner1.pollOnce());
            Assert.assertEquals("Outcome must be durably persisted in outbox while center is down",
                    1, runner1.getOutbox().size());
            Assert.assertTrue(Files.isDirectory(stateDir.resolve("outbox")));
            Assert.assertEquals(1L, Files.list(stateDir.resolve("outbox")).count());
        }

        // Enqueue a second outcome directly while still offline to prove FIFO ordering across restart.
        EdgeOutcomeOutbox reloadedDirect = new EdgeOutcomeOutbox(stateDir, 100L, 1_000L);
        Assert.assertEquals(1, reloadedDirect.size());
        reloadedDirect.enqueue("edge-n1", HarnessExecutionOutcome.builder()
                .executionId("exe-2")
                .leaseId("lease-2")
                .fencingToken(1L)
                .status(ExecutionStatus.SUCCEEDED)
                .outputText("done:exe-2")
                .build(), now.get());
        Assert.assertEquals(2, reloadedDirect.size());

        // Advance clock past retry backoff, bring center back UP, and start a FRESH runner2 on same stateDir!
        now.addAndGet(500L);
        centerUp.set(true);

        try (FleetEdgeWorkerRunner runner2 = new FleetEdgeWorkerRunner(
                "http://center.local", "edge-n1", "Edge N1", Collections.singletonList("coding"),
                50L, 60_000L, 5_000L, 1, stateDir, 100L, 1_000L,
                flakyClient,
                new FleetEdgeWorkerRunner.CancellableExecutionHandler() {
                    @Override
                    public FleetEdgeWorkerRunner.ExecutionOutput execute(
                            ExecutionRecord execution, FleetEdgeWorkerRunner.ExecutionContext context) {
                        return new FleetEdgeWorkerRunner.ExecutionOutput("done", "summary", null);
                    }
                },
                now::get)) {
            Assert.assertEquals("Restarted edge runner must reload both disk outbox entries",
                    2, runner2.getOutbox().size());
            int delivered = runner2.flushOutboxOnce();
            Assert.assertEquals(2, delivered);
            Assert.assertEquals(0, runner2.getOutbox().size());
            Assert.assertEquals(0L, Files.list(stateDir.resolve("outbox")).count());
            Assert.assertEquals(2, deliveredKeys.size());
            Assert.assertTrue("FIFO order: exe-1 delivered first", deliveredKeys.get(0).contains(":exe-1:"));
            Assert.assertTrue("FIFO order: exe-2 delivered second", deliveredKeys.get(1).contains(":exe-2:"));
            // Subsequent flush produces zero duplicates.
            Assert.assertEquals(0, runner2.flushOutboxOnce());
            Assert.assertEquals(Integer.valueOf(1), centerDedupeCounts.get(deliveredKeys.get(0)));
            Assert.assertEquals(Integer.valueOf(1), centerDedupeCounts.get(deliveredKeys.get(1)));
        }
    }

    @Test
    public void testEpochFencedHeartbeatCancelsInFlightExecutionDropsOutboxAndPreservesLocalWorkspace() throws Exception {
        Path stateDir = temporaryFolder.newFolder("edge-fenced-state").toPath();
        Path workspaceDir = temporaryFolder.newFolder("edge-local-workspace").toPath();
        final Path workFile = workspaceDir.resolve("in-progress-work.txt");
        Files.write(workFile, "important local edits".getBytes(StandardCharsets.UTF_8));

        final CountDownLatch executionStarted = new CountDownLatch(1);
        final CountDownLatch cancelCallbackFired = new CountDownLatch(1);
        final AtomicBoolean sawContextFenced = new AtomicBoolean(false);
        final AtomicInteger reportOutcomeCalls = new AtomicInteger(0);
        final AtomicBoolean claimedOnce = new AtomicBoolean(false);

        FleetEdgeWorkerRunner.EdgeCenterClient fencingClient = new FleetEdgeWorkerRunner.EdgeCenterClient() {
            @Override
            public boolean ensureReady() {
                return true;
            }

            @Override
            public List<ExecutionRecord> claimExecutions(String nodeId, String workerId, List<String> tags,
                                                         int maxCount, long leaseDurationMs, int protocolVersion) {
                if (!claimedOnce.compareAndSet(false, true)) {
                    return Collections.emptyList();
                }
                return Collections.singletonList(ExecutionRecord.builder()
                        .executionId("exe-fenced-1")
                        .taskId("task-fenced-1")
                        .leaseId("lease-old")
                        .fencingToken(1L)
                        .status(ExecutionStatus.RUNNING)
                        .build());
            }

            @Override
            public void heartbeat(String nodeId, String executionId, String leaseId,
                                  long fencingToken, long leaseDurationMs, int protocolVersion) {
                throw new HarnessConflictException(
                        HarnessLeaseCoordinator.ERROR_EPOCH_FENCED,
                        "Lease taken over by another worker (epoch 2)");
            }

            @Override
            public void reportOutcome(String nodeId, String idempotencyKey,
                                      HarnessExecutionOutcome outcome, int protocolVersion) {
                reportOutcomeCalls.incrementAndGet();
            }

            @Override
            public void close() {
            }
        };

        try (FleetEdgeWorkerRunner runner = new FleetEdgeWorkerRunner(
                "http://center.local", "edge-f1", "Edge F1", Collections.singletonList("coding"),
                50L, 5_000L, 40L, 1, stateDir, 50L, 500L,
                fencingClient,
                new FleetEdgeWorkerRunner.CancellableExecutionHandler() {
                    @Override
                    public FleetEdgeWorkerRunner.ExecutionOutput execute(
                            ExecutionRecord execution, FleetEdgeWorkerRunner.ExecutionContext context) throws Exception {
                        context.registerCancelCallback(new Runnable() {
                            @Override
                            public void run() {
                                cancelCallbackFired.countDown();
                            }
                        });
                        executionStarted.countDown();
                        try {
                            Thread.sleep(5_000L);
                        } catch (InterruptedException interrupted) {
                            sawContextFenced.set(context.isFenced());
                            throw interrupted;
                        }
                        sawContextFenced.set(context.isFenced());
                        return new FleetEdgeWorkerRunner.ExecutionOutput("should-not-submit", "x", null);
                    }
                },
                System::currentTimeMillis)) {
            int processed = runner.pollOnce();
            Assert.assertEquals(1, processed);
            Assert.assertTrue("Cancellation callback must fire immediately on EPOCH_FENCED heartbeat",
                    cancelCallbackFired.await(2, TimeUnit.SECONDS));
            Assert.assertTrue("ExecutionContext must report fenced=true", sawContextFenced.get());
            Assert.assertEquals("Fenced execution must NOT report outcome to center", 0, reportOutcomeCalls.get());
            Assert.assertEquals("Fenced execution must NOT leave entries in outbox", 0, runner.getOutbox().size());
            Assert.assertEquals(Long.valueOf(1L), runner.statusSnapshot().get("fencedCount"));

            // Local workspace MUST be preserved completely untouched!
            Assert.assertTrue("Local workspace file must remain preserved", Files.exists(workFile));
            Assert.assertEquals("important local edits",
                    new String(Files.readAllBytes(workFile), StandardCharsets.UTF_8));
        }
    }

    @Test
    public void testHttpControlPlaneEdgeClientSendsProtocolHeaderAndHaltsOn426ProtocolUnsupported() throws Exception {
        final AtomicInteger requestCount = new AtomicInteger(0);
        final List<String> seenProtocolHeaders = new CopyOnWriteArrayList<String>();
        final List<String> seenIdempotencyHeaders = new CopyOnWriteArrayList<String>();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/harness/edge/", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                requestCount.incrementAndGet();
                String pv = exchange.getRequestHeaders().getFirst(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION);
                String ik = exchange.getRequestHeaders().getFirst(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY);
                if (pv != null) {
                    seenProtocolHeaders.add(pv);
                }
                if (ik != null) {
                    seenIdempotencyHeaders.add(ik);
                }
                Map<String, Object> err = new LinkedHashMap<String, Object>();
                err.put("errorCode", HarnessControlPlaneProtocol.ERROR_PROTOCOL_VERSION_UNSUPPORTED);
                err.put("minEdgeProtocolVersion", Integer.valueOf(2));
                err.put("upgradeGuidance", "Upgrade ai4j-cli edge worker to protocol version >= 2.");
                byte[] bytes = HarnessJson.toJson(err).getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(426, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
            }
        });
        server.start();

        Path stateDir = temporaryFolder.newFolder("edge-426-state").toPath();
        String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        try (FleetEdgeWorkerRunner runner = FleetEdgeWorkerRunner.forControlPlaneHttp(
                baseUrl, "/api/harness", "tenant-a", "edge-old", "tok-edge-old",
                Collections.singletonList("coding"),
                50L, 30_000L, 5_000L, 1, stateDir,
                new FleetEdgeWorkerRunner.CancellableExecutionHandler() {
                    @Override
                    public FleetEdgeWorkerRunner.ExecutionOutput execute(
                            ExecutionRecord execution, FleetEdgeWorkerRunner.ExecutionContext context) {
                        return new FleetEdgeWorkerRunner.ExecutionOutput("ok", "ok", null);
                    }
                })) {
            Assert.assertEquals(0, runner.pollOnce());
            Assert.assertTrue("Runner must latch protocolUnsupported=true on HTTP 426",
                    runner.isProtocolUnsupported());
            Assert.assertNotNull(runner.getProtocolUpgradeGuidance());
            Assert.assertTrue(runner.getProtocolUpgradeGuidance().contains("protocol version >= 2"));
            Assert.assertEquals(Collections.singletonList("1"), seenProtocolHeaders);

            int countAfterFirst426 = requestCount.get();
            Assert.assertEquals(1, countAfterFirst426);

            // Subsequent polls and outbox flushes MUST stop futile HTTP retries!
            Assert.assertEquals(0, runner.pollOnce());
            Assert.assertEquals(0, runner.pollOnce());
            Assert.assertEquals(0, runner.flushOutboxOnce());
            Assert.assertEquals("Must stop futile retries after 426", countAfterFirst426, requestCount.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void testHttpControlPlaneEdgeClientSendsIdempotencyKeyAndDropsFenced409Outcome() throws Exception {
        final List<String> outcomeIdempotencyKeys = new CopyOnWriteArrayList<String>();
        final AtomicBoolean return409OnOutcome = new AtomicBoolean(false);
        final AtomicInteger claimCounter = new AtomicInteger(0);

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/harness/edge/claim", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                int idx = claimCounter.incrementAndGet();
                Map<String, Object> resp = new LinkedHashMap<String, Object>();
                if (idx <= 2) {
                    resp.put("claimed", Boolean.TRUE);
                    resp.put("execution", ExecutionRecord.builder()
                            .executionId("exe-http-" + idx)
                            .taskId("task-http-" + idx)
                            .leaseId("lease-http-" + idx)
                            .fencingToken(idx)
                            .status(ExecutionStatus.RUNNING)
                            .build());
                } else {
                    resp.put("claimed", Boolean.FALSE);
                }
                byte[] bytes = HarnessJson.toJson(resp).getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
            }
        });
        server.createContext("/api/harness/edge/heartbeat", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                byte[] bytes = "{\"renewed\":true}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
            }
        });
        server.createContext("/api/harness/edge/outcome", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                String pv = exchange.getRequestHeaders().getFirst(HarnessControlPlaneProtocol.HEADER_PROTOCOL_VERSION);
                String ik = exchange.getRequestHeaders().getFirst(HarnessControlPlaneProtocol.HEADER_IDEMPOTENCY_KEY);
                String authHeader = exchange.getRequestHeaders().getFirst("Authorization");
                String fleetTokenHeader = exchange.getRequestHeaders().getFirst(HarnessControlPlaneProtocol.HEADER_NODE_TOKEN);
                Assert.assertEquals("1", pv);
                Assert.assertNotNull("Idempotency-Key header is required", ik);
                Assert.assertEquals("Bearer tok-http-1", authHeader);
                Assert.assertNull("HttpControlPlaneEdgeClient must not unconditionally mirror Bearer into X-Fleet-Token",
                        fleetTokenHeader);
                outcomeIdempotencyKeys.add(ik);

                int status = return409OnOutcome.get() ? 409 : 200;
                Map<String, Object> resp = new LinkedHashMap<String, Object>();
                if (status == 409) {
                    resp.put("errorCode", HarnessLeaseCoordinator.ERROR_EPOCH_FENCED);
                    resp.put("message", "Lease expired and taken over");
                } else {
                    resp.put("idempotentReplay", Boolean.FALSE);
                }
                byte[] bytes = HarnessJson.toJson(resp).getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
            }
        });
        server.start();

        Path stateDir = temporaryFolder.newFolder("edge-http-state").toPath();
        String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        try (FleetEdgeWorkerRunner runner = FleetEdgeWorkerRunner.forControlPlaneHttp(
                baseUrl, "/api/harness", "tenant-a", "edge-http-1", "tok-http-1",
                Collections.singletonList("coding"),
                50L, 30_000L, 5_000L, 1, stateDir,
                new FleetEdgeWorkerRunner.CancellableExecutionHandler() {
                    @Override
                    public FleetEdgeWorkerRunner.ExecutionOutput execute(
                            ExecutionRecord execution, FleetEdgeWorkerRunner.ExecutionContext context) {
                        return new FleetEdgeWorkerRunner.ExecutionOutput("ok:" + execution.getExecutionId(), "ok", null);
                    }
                })) {
            // 1. Happy path -> delivered, outbox empty
            Assert.assertEquals(1, runner.pollOnce());
            Assert.assertEquals(0, runner.getOutbox().size());
            Assert.assertEquals(1, outcomeIdempotencyKeys.size());
            Assert.assertTrue(outcomeIdempotencyKeys.get(0).contains("exe-http-1"));

            // 2. 409 EPOCH_FENCED on /edge/outcome -> drops outbox entry and increments fencedCount!
            return409OnOutcome.set(true);
            Assert.assertEquals(1, runner.pollOnce());
            Assert.assertEquals("409 EPOCH_FENCED outcome must be dropped from outbox", 0, runner.getOutbox().size());
            Assert.assertEquals(Long.valueOf(1L), runner.statusSnapshot().get("fencedCount"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void testOutboxPreservesStrictFifoOrderWhenHeadEntryIsInRetryBackoff() throws Exception {
        Path stateDir = temporaryFolder.newFolder("edge-fifo-backoff").toPath();
        final AtomicLong fakeClock = new AtomicLong(10_000L);
        final AtomicBoolean failFirstEntry = new AtomicBoolean(true);
        final AtomicInteger claimCalls = new AtomicInteger(0);
        final List<String> deliveredOrder = new CopyOnWriteArrayList<String>();

        FleetEdgeWorkerRunner.EdgeCenterClient client = new FleetEdgeWorkerRunner.EdgeCenterClient() {
            @Override
            public boolean ensureReady() {
                return true;
            }

            @Override
            public List<ExecutionRecord> claimExecutions(String nodeId, String workerId, List<String> tags,
                                                         int maxCount, long leaseDurationMs, int protocolVersion) {
                claimCalls.incrementAndGet();
                return Collections.singletonList(ExecutionRecord.builder()
                        .executionId("exe-fifo-new")
                        .taskId("task-fifo-new")
                        .leaseId("lease-fifo-new")
                        .fencingToken(99L)
                        .status(ExecutionStatus.RUNNING)
                        .build());
            }

            @Override
            public void heartbeat(String nodeId, String executionId, String leaseId,
                                  long fencingToken, long leaseDurationMs, int protocolVersion) {
            }

            @Override
            public void reportOutcome(String nodeId, String idempotencyKey,
                                      HarnessExecutionOutcome outcome, int protocolVersion) throws Exception {
                if ("exe-fifo-1".equals(outcome.getExecutionId()) && failFirstEntry.get()) {
                    throw new IOException("transient center error on head entry");
                }
                deliveredOrder.add(outcome.getExecutionId());
            }

            @Override
            public void close() {
            }
        };

        try (FleetEdgeWorkerRunner runner = new FleetEdgeWorkerRunner(
                "http://center.test", "edge-fifo", "Edge FIFO", Collections.<String>emptyList(),
                100L, 30_000L, 5_000L, 1, stateDir, 500L, 5_000L, client,
                new FleetEdgeWorkerRunner.CancellableExecutionHandler() {
                    @Override
                    public FleetEdgeWorkerRunner.ExecutionOutput execute(
                            ExecutionRecord execution, FleetEdgeWorkerRunner.ExecutionContext context) {
                        return new FleetEdgeWorkerRunner.ExecutionOutput("ok", "ok", null);
                    }
                },
                fakeClock::get)) {
            // Seed seq=1 and seq=2 both initially due at T=10_000L.
            runner.getOutbox().enqueue("edge-fifo", HarnessExecutionOutcome.builder()
                    .executionId("exe-fifo-1").leaseId("l1").fencingToken(1L)
                    .status(ExecutionStatus.SUCCEEDED).outputText("one").build(), fakeClock.get());
            runner.getOutbox().enqueue("edge-fifo", HarnessExecutionOutcome.builder()
                    .executionId("exe-fifo-2").leaseId("l2").fencingToken(2L)
                    .status(ExecutionStatus.SUCCEEDED).outputText("two").build(), fakeClock.get());

            // Tick 1 at T=10_000L: seq=1 fails transiently -> enters backoff until T=10_500L; seq=2 must NOT be sent.
            Assert.assertEquals(0, runner.pollOnce());
            Assert.assertTrue("No outcome should be delivered while head entry fails", deliveredOrder.isEmpty());
            Assert.assertEquals("Must not claim new execution while outbox head failed", 0, claimCalls.get());

            // Tick 2 at T=10_200L: seq=1 is in backoff (10_500L > 10_200L) while seq=2 is due (10_000L <= 10_200L).
            // Strict FIFO requires holding BOTH seq=2 and any new claim until seq=1 is delivered first!
            fakeClock.set(10_200L);
            Assert.assertEquals(0, runner.flushOutboxOnce());
            Assert.assertEquals(0, runner.pollOnce());
            Assert.assertTrue("seq=2 must NOT overtake backing-off seq=1", deliveredOrder.isEmpty());
            Assert.assertEquals("Must NOT claim new execution while seq=1 is in backoff", 0, claimCalls.get());

            // Tick 3 at T=10_500L: center recovers and seq=1 becomes due -> delivers seq=1 THEN seq=2 strictly in FIFO order!
            failFirstEntry.set(false);
            fakeClock.set(10_500L);
            Assert.assertEquals(2, runner.flushOutboxOnce());
            Assert.assertEquals(java.util.Arrays.asList("exe-fifo-1", "exe-fifo-2"), deliveredOrder);
            Assert.assertEquals(0, runner.getOutbox().size());
        }
    }
}

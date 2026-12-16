package io.github.lnyocly.ai4j;

import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessEventRecord;
import io.github.lnyocly.ai4j.harness.HarnessSqlDialect;
import io.github.lnyocly.ai4j.harness.JdbcHarnessStore;
import io.github.lnyocly.ai4j.harness.TenantContext;
import io.github.lnyocly.ai4j.harness.auth.AuthPrincipal;
import io.github.lnyocly.ai4j.harness.auth.HarnessAuthorizationException;
import io.github.lnyocly.ai4j.harness.auth.JdbcProjectMemberStore;
import io.github.lnyocly.ai4j.harness.auth.JdbcRbacAuthorizer;
import io.github.lnyocly.ai4j.harness.auth.KernelGovernanceGuard;
import io.github.lnyocly.ai4j.harness.auth.ProjectMemberRecord;
import io.github.lnyocly.ai4j.harness.auth.ProjectMemberRole;
import io.github.lnyocly.ai4j.harness.auth.ProjectMemberStatus;
import io.github.lnyocly.ai4j.harness.auth.TenantRole;
import io.github.lnyocly.ai4j.harness.fleet.FleetNodeRecord;
import io.github.lnyocly.ai4j.harness.fleet.FleetNodeStatus;
import io.github.lnyocly.ai4j.harness.fleet.JdbcNodeOnboardingStore;
import io.github.lnyocly.ai4j.harness.fleet.NodeApprovalResult;
import io.github.lnyocly.ai4j.harness.fleet.NodeEnrollmentRequest;
import io.github.lnyocly.ai4j.harness.fleet.NodeInviteIssueResult;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.Assert;
import org.junit.Test;

import javax.sql.DataSource;
import java.io.PrintWriter;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.function.Predicate;
import java.util.logging.Logger;

/**
 * Concurrency, multi-replica statelessness, L1 cache invalidation, and hot-path latency
 * tests for Hub high-scale operation (stateless SSE tickets, 1,000-subscriber SSE broadcast,
 * node token &amp; project member L1 caching, combined idempotency+headSeq reads, and async fanout).
 */
public class HarnessStatelessScaleAndPerfTest {

    @Test
    public void statelessCrossReplicaSseTicketConsumedAtomicallyUnder20ThreadRace() throws Exception {
        JdbcDataSource ds = newH2("sse_ticket_multi_replica");
        JdbcHarnessStore storeA = JdbcHarnessStore.builder()
                .dataSource(ds).harnessId("hub-scale").requireTenantContext(true).build();
        JdbcHarnessStore storeB = JdbcHarnessStore.builder()
                .dataSource(ds).harnessId("hub-scale").requireTenantContext(true).build();

        final HarnessSseTicketStore replicaA = new HarnessSseTicketStore(storeA, 30_000L);
        final HarnessSseTicketStore replicaB = new HarnessSseTicketStore(storeB, 30_000L);

        AuthPrincipal alice = AuthPrincipal.builder()
                .tenantId("tenant-a")
                .principalId("alice")
                .displayName("Alice")
                .email("alice@example.com")
                .authProvider("hub-managed")
                .roles(EnumSet.of(TenantRole.DEVELOPER))
                .build();

        final HarnessSseTicketStore.IssuedTicket issued = replicaA.issue(alice, "tenant-a", "proj-alpha");
        Assert.assertTrue("Ticket should carry stateless tenant prefix", issued.ticket.startsWith("sse_"));
        Assert.assertEquals("tenant-a", HarnessSseTicketStore.extractTenantFromTicket(issued.ticket));

        final int threads = 20;
        final CountDownLatch ready = new CountDownLatch(threads);
        final CountDownLatch start = new CountDownLatch(1);
        final CountDownLatch done = new CountDownLatch(threads);
        final AtomicInteger succeeded = new AtomicInteger(0);
        final AtomicInteger rejected = new AtomicInteger(0);
        final List<HarnessSseTicketStore.IssuedTicket> winners =
                new CopyOnWriteArrayList<HarnessSseTicketStore.IssuedTicket>();

        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            for (int i = 0; i < threads; i++) {
                final HarnessSseTicketStore targetReplica = (i % 2 == 0) ? replicaA : replicaB;
                pool.execute(new Runnable() {
                    @Override
                    public void run() {
                        ready.countDown();
                        try {
                            start.await(5L, TimeUnit.SECONDS);
                            HarnessSseTicketStore.IssuedTicket consumed = targetReplica.consume(issued.ticket);
                            winners.add(consumed);
                            succeeded.incrementAndGet();
                        } catch (HarnessAuthorizationException expected) {
                            rejected.incrementAndGet();
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                        } finally {
                            done.countDown();
                        }
                    }
                });
            }
            Assert.assertTrue(ready.await(5L, TimeUnit.SECONDS));
            start.countDown();
            Assert.assertTrue(done.await(15L, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }

        Assert.assertEquals("Exactly 1 cross-replica consumer must win the atomic CAS", 1, succeeded.get());
        Assert.assertEquals("All 19 concurrent replays must be rejected", threads - 1, rejected.get());
        Assert.assertEquals("alice", winners.get(0).principal.getPrincipalId());
        Assert.assertEquals("tenant-a", winners.get(0).tenantId);
        Assert.assertEquals("proj-alpha", winners.get(0).projectId);

        // Durable expiry enforcement across replicas
        HarnessSseTicketStore shortReplicaA = new HarnessSseTicketStore(storeA, 5L);
        HarnessSseTicketStore.IssuedTicket expiring = shortReplicaA.issue(alice, "tenant-a", null);
        Thread.sleep(25L);
        try {
            replicaB.consume(expiring.ticket);
            Assert.fail("Expired durable ticket must fail on peer replica");
        } catch (HarnessAuthorizationException ex) {
            Assert.assertEquals(HarnessAuthorizationException.ERROR_TOKEN_EXPIRED, ex.getErrorCode());
        }
    }

    @Test
    public void sseBroadcast1000SubscribersUsesL1MemberCacheAndCrossReplicaRevocationInvalidatesImmediately() {
        JdbcDataSource rawDs = newH2("sse_1000_sub_cache");
        CountingDataSource dsB = new CountingDataSource(rawDs);

        JdbcProjectMemberStore memberStoreA = new JdbcProjectMemberStore(rawDs, HarnessSqlDialect.H2, true);
        JdbcProjectMemberStore memberStoreB = new JdbcProjectMemberStore(dsB, HarnessSqlDialect.H2, false);
        JdbcRbacAuthorizer rbacB = new JdbcRbacAuthorizer(dsB, HarnessSqlDialect.H2, true, true);
        rbacB.setProjectMemberStore(memberStoreB);

        JdbcHarnessStore harnessStore = JdbcHarnessStore.builder()
                .dataSource(rawDs).harnessId("sse-scale").requireTenantContext(true).build();
        HarnessCommandGateway gateway = new HarnessCommandGateway(harnessStore);
        HarnessCenterSseHub hubB = new HarnessCenterSseHub(0L);
        HarnessCacheInvalidationBridge.attach(hubB, KernelGovernanceGuard.wrap(rbacB), null);

        try {
            final int memberCount = 100;
            final int subscribersPerMember = 10; // 1,000 concurrent SSE subscribers
            long now = System.currentTimeMillis();
            List<AuthPrincipal> principals = new ArrayList<AuthPrincipal>(memberCount);
            for (int i = 0; i < memberCount; i++) {
                String pid = "user-" + i;
                memberStoreA.saveMember(ProjectMemberRecord.builder()
                        .tenantId("tenant-a")
                        .projectId("proj-alpha")
                        .principalId(pid)
                        .displayName(pid)
                        .role(ProjectMemberRole.MEMBER)
                        .status(ProjectMemberStatus.ACTIVE)
                        .joinedAtEpochMs(now)
                        .updatedAtEpochMs(now)
                        .version(1L)
                        .build());
                principals.add(AuthPrincipal.builder()
                        .tenantId("tenant-a")
                        .principalId(pid)
                        .displayName(pid)
                        .roles(EnumSet.of(TenantRole.DEVELOPER))
                        .build());
            }

            final AtomicInteger user0Received = new AtomicInteger(0);
            final AtomicInteger user1Received = new AtomicInteger(0);
            final AtomicInteger totalDelivered = new AtomicInteger(0);

            for (int i = 0; i < memberCount; i++) {
                final int idx = i;
                AuthPrincipal p = principals.get(i);
                Predicate<HarnessEventRecord> filter = HarnessProjectScopeGuard.buildEventFilter(
                        KernelGovernanceGuard.wrap(rbacB), gateway, "tenant-a", p, "proj-alpha");
                for (int s = 0; s < subscribersPerMember; s++) {
                    hubB.subscribe("tenant-a", null, new BiConsumer<String, Map<String, Object>>() {
                        @Override
                        public void accept(String eventName, Map<String, Object> frame) {
                            if (!"connected".equals(eventName)) {
                                totalDelivered.incrementAndGet();
                                if (idx == 0) {
                                    user0Received.incrementAndGet();
                                } else if (idx == 1) {
                                    user1Received.incrementAndGet();
                                }
                            }
                        }
                    }, filter);
                }
            }
            Assert.assertEquals(1000, hubB.subscriberCount("tenant-a"));

            // Broadcast 1 warm-up event + 4 hot events (5,000 total subscriber filter evaluations).
            dsB.reset();
            for (int seq = 1; seq <= 5; seq++) {
                HarnessEventRecord ev = HarnessEventRecord.builder()
                        .seq(seq)
                        .eventId("evt_" + seq)
                        .entityType("TASK")
                        .entityId("task_" + seq)
                        .eventType("task.updated")
                        .payload(Collections.<String, Object>singletonMap("projectId", "proj-alpha"))
                        .build();
                hubB.publishEvents("tenant-a", Collections.singletonList(ev));
            }
            Assert.assertEquals(5000, totalDelivered.get());
            // Without L1 caching, 5,000 filter checks would open 10,000 DB connections (member + rbac).
            // With L1 caching, each of the 100 unique principals warms at most once (~200 connections total).
            int warmAndHotConnections = dsB.getCount();
            Assert.assertTrue("Expected L1 cache to absorb 5,000 SSE filter evaluations (opened "
                    + warmAndHotConnections + " connections)", warmAndHotConnections <= memberCount * 3);

            // Second wave of 5 events (5,000 more evaluations) must open ZERO DB connections!
            dsB.reset();
            for (int seq = 6; seq <= 10; seq++) {
                HarnessEventRecord ev = HarnessEventRecord.builder()
                        .seq(seq)
                        .eventId("evt_" + seq)
                        .entityType("TASK")
                        .entityId("task_" + seq)
                        .eventType("task.updated")
                        .payload(Collections.<String, Object>singletonMap("projectId", "proj-alpha"))
                        .build();
                hubB.publishEvents("tenant-a", Collections.singletonList(ev));
            }
            Assert.assertEquals(10_000, totalDelivered.get());
            Assert.assertEquals("Hot SSE broadcast over 1,000 subscribers must trigger 0 DB queries", 0, dsB.getCount());

            // Simulate Replica A revoking user-0 in DB while Replica B's L1 cache is still warm.
            memberStoreA.saveMember(ProjectMemberRecord.builder()
                    .tenantId("tenant-a")
                    .projectId("proj-alpha")
                    .principalId("user-0")
                    .displayName("user-0")
                    .role(ProjectMemberRole.MEMBER)
                    .status(ProjectMemberStatus.REVOKED)
                    .revokedAtEpochMs(System.currentTimeMillis())
                    .updatedAtEpochMs(System.currentTimeMillis())
                    .version(2L)
                    .build());

            // Peer fanout delivers project.member_revoked -> Replica B immediately evicts L1 cache!
            HarnessEventRecord revokeEvt = HarnessEventRecord.builder()
                    .seq(0L)
                    .eventId("evt_revoke_user0")
                    .entityType("PROJECT_MEMBER")
                    .entityId("user-0")
                    .eventType("project.member_revoked")
                    .payload(Collections.<String, Object>singletonMap("projectId", "proj-alpha"))
                    .build();
            hubB.deliverRemoteEvents("tenant-a", Collections.singletonList(revokeEvt));

            int user0Before = user0Received.get();
            int user1Before = user1Received.get();
            HarnessEventRecord postRevokeEvt = HarnessEventRecord.builder()
                    .seq(11L)
                    .eventId("evt_11")
                    .entityType("TASK")
                    .entityId("task_11")
                    .eventType("task.updated")
                    .payload(Collections.<String, Object>singletonMap("projectId", "proj-alpha"))
                    .build();
            hubB.publishEvents("tenant-a", Collections.singletonList(postRevokeEvt));

            Assert.assertEquals("Revoked member must immediately stop receiving SSE events",
                    user0Before, user0Received.get());
            Assert.assertEquals("Active member must continue receiving SSE events",
                    user1Before + subscribersPerMember, user1Received.get());
        } finally {
            hubB.destroy();
        }
    }

    @Test
    public void nodeTokenL1CacheEliminatesRepeatDbQueriesAndInvalidatesOnLocalAndRemoteRevocation() {
        JdbcDataSource rawDs = newH2("node_token_l1_cache");
        CountingDataSource dsB = new CountingDataSource(rawDs);
        JdbcHarnessStore.builder().dataSource(rawDs).harnessId("node-scale").requireTenantContext(true).build();

        JdbcNodeOnboardingStore storeA = new JdbcNodeOnboardingStore(rawDs, HarnessSqlDialect.H2, "node-scale", null);
        JdbcNodeOnboardingStore storeB = new JdbcNodeOnboardingStore(dsB, HarnessSqlDialect.H2, "node-scale", null);
        HarnessCenterSseHub hubB = new HarnessCenterSseHub(0L);
        HarnessCacheInvalidationBridge.attach(hubB, null, storeB);

        try {
            AuthPrincipal admin = AuthPrincipal.builder()
                    .tenantId("tenant-a")
                    .principalId("admin")
                    .roles(EnumSet.of(TenantRole.TENANT_ADMIN))
                    .build();

            NodeInviteIssueResult invite = storeA.issueInvite("tenant-a", "edge-01", admin);
            storeA.applyWithInvite("tenant-a", NodeEnrollmentRequest.builder()
                    .inviteCode(invite.getInviteCode())
                    .nodeId("edge-01")
                    .displayName("Edge 01")
                    .build());
            NodeApprovalResult approved = storeA.approveNode("tenant-a", "edge-01", admin);
            String rawToken = approved.getCredentialToken();

            // First auth on Replica B warms L1 cache (1 DB connection); next 499 auths hit L1 (0 DB connections).
            dsB.reset();
            for (int i = 0; i < 500; i++) {
                AuthPrincipal p = storeB.authenticateNodeToken("tenant-a", "edge-01", rawToken, false);
                Assert.assertEquals("edge-01", p.getNodeId());
            }
            Assert.assertEquals("500 repeated edge node auth checks should open exactly 1 DB connection",
                    1, dsB.getCount());

            // Replica A drains node -> remote fanout invalidates Replica B L1 immediately!
            FleetNodeRecord drained = storeA.drainNode("tenant-a", "edge-01", "maintenance", admin);
            Assert.assertEquals(FleetNodeStatus.DRAINING, drained.getStatus());
            hubB.deliverRemoteEvents("tenant-a", Collections.singletonList(
                    HarnessEventRecord.builder()
                            .seq(0L).eventId("evt_drain").entityType("FLEET_NODE")
                            .entityId("edge-01").eventType("fleet.node_draining").build()));
            try {
                storeB.authenticateNodeToken("tenant-a", "edge-01", rawToken, false);
                Assert.fail("Draining node must be rejected immediately for claims after cross-replica fanout");
            } catch (HarnessAuthorizationException ex) {
                Assert.assertEquals(JdbcNodeOnboardingStore.ERROR_NODE_DRAINING, ex.getErrorCode());
            }
            // allowDraining=true still succeeds (heartbeat / outcome reporting)
            Assert.assertEquals("edge-01",
                    storeB.authenticateNodeToken("tenant-a", "edge-01", rawToken, true).getNodeId());

            // Local revoke on Replica B evicts L1 immediately and rejects even allowDraining=true
            storeB.revokeNode("tenant-a", "edge-01", "compromised", admin);
            try {
                storeB.authenticateNodeToken("tenant-a", "edge-01", rawToken, true);
                Assert.fail("Revoked node must be rejected immediately");
            } catch (HarnessAuthorizationException ex) {
                Assert.assertEquals(HarnessAuthorizationException.ERROR_TOKEN_REVOKED, ex.getErrorCode());
            }
        } finally {
            hubB.destroy();
        }
    }

    @Test
    public void idempotencyFindWithHeadSeqCombinesReadsAndCachesPositiveReplays() {
        JdbcDataSource rawDs = newH2("idem_combined_read");
        CountingDataSource countingDs = new CountingDataSource(rawDs);
        JdbcHarnessStore store = JdbcHarnessStore.builder()
                .dataSource(countingDs).harnessId("idem-scale").requireTenantContext(true).build();
        HarnessCenterIdempotencyStore idemA = new HarnessCenterIdempotencyStore(store);

        try (TenantContext.Scope ignored = TenantContext.open("tenant-a")) {
            countingDs.reset();
            HarnessCenterIdempotencyStore.FindWithHeadSeqResult miss =
                    idemA.findWithHeadSeq("tenant-a", "work:create", "key-1", true);
            Assert.assertNull(miss.receipt);
            Assert.assertTrue(miss.headSeq >= 0L);
            Assert.assertEquals("Combined findWithHeadSeq miss must use exactly 1 DB transaction",
                    1, countingDs.getCount());

            idemA.save("tenant-a", "work:create", "key-1", "work_1", 200,
                    Collections.<String, Object>singletonMap("workId", "work_1"));

            // 100 replays on Replica A hit L1 cache with 0 DB queries!
            countingDs.reset();
            for (int i = 0; i < 100; i++) {
                HarnessCenterIdempotencyStore.FindWithHeadSeqResult hit =
                        idemA.findWithHeadSeq("tenant-a", "work:create", "key-1", true);
                Assert.assertNotNull(hit.receipt);
                Assert.assertEquals("work_1", hit.receipt.getTargetId());
            }
            Assert.assertEquals("Repeated idempotency replays must hit L1 with 0 DB queries",
                    0, countingDs.getCount());

            // Cold Replica B hits DB once and then caches in L1
            HarnessCenterIdempotencyStore idemB = new HarnessCenterIdempotencyStore(store);
            countingDs.reset();
            HarnessCenterIdempotencyStore.FindWithHeadSeqResult hit1 =
                    idemB.findWithHeadSeq("tenant-a", "work:create", "key-1", true);
            HarnessCenterIdempotencyStore.FindWithHeadSeqResult hit2 =
                    idemB.findWithHeadSeq("tenant-a", "work:create", "key-1", true);
            Assert.assertNotNull(hit1.receipt);
            Assert.assertNotNull(hit2.receipt);
            Assert.assertEquals(1, countingDs.getCount());
        }
    }

    @Test
    public void asyncSseFanoutDoesNotBlockPublisherThreadAndHasEventConsumersSkipsIdleReads() throws Exception {
        final CountDownLatch published = new CountDownLatch(1);
        HarnessSseFanoutBridge slowBridge = new HarnessSseFanoutBridge() {
            @Override
            public String getReplicaId() {
                return "hub_async_test";
            }

            @Override
            public String getMode() {
                return MODE_REDIS_PUBSUB;
            }

            @Override
            public void publish(String tenantId, List<HarnessEventRecord> events) {
                try {
                    Thread.sleep(150L);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } finally {
                    published.countDown();
                }
            }

            @Override
            public AutoCloseable subscribe(BiConsumer<String, List<HarnessEventRecord>> remoteEventConsumer) {
                return new AutoCloseable() {
                    @Override
                    public void close() {
                    }
                };
            }

            @Override
            public Map<String, Object> statusSnapshot() {
                return Collections.emptyMap();
            }
        };

        HarnessCenterSseHub localOnly = new HarnessCenterSseHub(0L);
        Assert.assertFalse(localOnly.hasEventConsumers("tenant-a"));
        localOnly.subscribe("tenant-a", null);
        Assert.assertTrue(localOnly.hasEventConsumers("tenant-a"));
        localOnly.destroy();

        HarnessCenterSseHub asyncHub = new HarnessCenterSseHub(0L, slowBridge, true);
        final AtomicInteger localCount = new AtomicInteger(0);
        try {
            Assert.assertTrue(asyncHub.hasEventConsumers("tenant-a"));
            asyncHub.subscribe("tenant-a", null, new BiConsumer<String, Map<String, Object>>() {
                @Override
                public void accept(String eventName, Map<String, Object> frame) {
                    if (!"connected".equals(eventName)) {
                        localCount.incrementAndGet();
                    }
                }
            });
            HarnessEventRecord ev = HarnessEventRecord.builder()
                    .seq(1L).eventId("evt_async_1").eventType("task.created").build();

            long t0 = System.nanoTime();
            int delivered = asyncHub.publishEvents("tenant-a", Collections.singletonList(ev));
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);

            Assert.assertEquals(1, delivered);
            Assert.assertEquals(1, localCount.get());
            Assert.assertTrue("Async fanout must not block write thread on 150ms Redis latency (took "
                    + elapsedMs + "ms)", elapsedMs < 100L);
            Assert.assertTrue("Async fanout worker must deliver to bridge",
                    published.await(3L, TimeUnit.SECONDS));
        } finally {
            asyncHub.destroy();
        }
    }

    private static JdbcDataSource newH2(String prefix) {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:" + prefix + "_" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");
        return ds;
    }

    private static final class CountingDataSource implements DataSource {
        private final DataSource delegate;
        private final AtomicInteger count = new AtomicInteger(0);

        CountingDataSource(DataSource delegate) {
            this.delegate = delegate;
        }

        void reset() {
            count.set(0);
        }

        int getCount() {
            return count.get();
        }

        @Override
        public Connection getConnection() throws SQLException {
            count.incrementAndGet();
            return delegate.getConnection();
        }

        @Override
        public Connection getConnection(String username, String password) throws SQLException {
            count.incrementAndGet();
            return delegate.getConnection(username, password);
        }

        @Override
        public PrintWriter getLogWriter() throws SQLException {
            return delegate.getLogWriter();
        }

        @Override
        public void setLogWriter(PrintWriter out) throws SQLException {
            delegate.setLogWriter(out);
        }

        @Override
        public void setLoginTimeout(int seconds) throws SQLException {
            delegate.setLoginTimeout(seconds);
        }

        @Override
        public int getLoginTimeout() throws SQLException {
            return delegate.getLoginTimeout();
        }

        @Override
        public Logger getParentLogger() throws SQLFeatureNotSupportedException {
            return delegate.getParentLogger();
        }

        @Override
        public <T> T unwrap(Class<T> iface) throws SQLException {
            return delegate.unwrap(iface);
        }

        @Override
        public boolean isWrapperFor(Class<?> iface) throws SQLException {
            return delegate.isWrapperFor(iface);
        }
    }
}

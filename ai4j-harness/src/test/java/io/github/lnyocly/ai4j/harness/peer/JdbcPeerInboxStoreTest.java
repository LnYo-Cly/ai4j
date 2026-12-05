package io.github.lnyocly.ai4j.harness.peer;

import io.github.lnyocly.ai4j.harness.CursorPage;
import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessControlPlaneProtocol;
import io.github.lnyocly.ai4j.harness.HarnessSqlDialect;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.TenantContext;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Unit tests for {@link JdbcPeerInboxStore} covering idempotency, keyset cursor pagination,
 * ack/reply correlation chaining, TTL expiration, fail-closed TenantContext, and zero-DDL mode.
 */
public class JdbcPeerInboxStoreTest {

    private JdbcDataSource h2;
    private JdbcPeerInboxStore store;

    @Before
    public void setUp() {
        h2 = new JdbcDataSource();
        h2.setURL("jdbc:h2:mem:peer_inbox_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        h2.setUser("sa");
        h2.setPassword("");
        store = new JdbcPeerInboxStore(h2, HarnessSqlDialect.H2, "center-1", true, null, true);
        Assert.assertTrue(store.isRlsEnforced());
    }

    @After
    public void tearDown() {
        TenantContext.clear();
    }

    @Test
    public void failClosedWithoutTenantContext() {
        try {
            store.send(PeerSendRequest.builder()
                    .senderActorId("ceo-a")
                    .recipientActorId("ceo-b")
                    .body("hello")
                    .build());
            Assert.fail("Expected TENANT_REQUIRED when TenantContext is unbound");
        } catch (HarnessValidationException ex) {
            Assert.assertEquals(TenantContext.ERROR_TENANT_REQUIRED, ex.getErrorCode());
        }

        try {
            store.queryInbox(PeerInboxQuery.builder().recipientActorId("ceo-b").build());
            Assert.fail("Expected TENANT_REQUIRED on queryInbox without TenantContext");
        } catch (HarnessValidationException ex) {
            Assert.assertEquals(TenantContext.ERROR_TENANT_REQUIRED, ex.getErrorCode());
        }
    }

    @Test
    public void idempotentSendAndConflictProtection() {
        TenantContext.runWithTenant("tenant-a", new Runnable() {
            @Override
            public void run() {
                PeerSendResult first = store.send(PeerSendRequest.builder()
                        .senderActorId("ceo-1")
                        .recipientActorId("worker-1")
                        .topic("handoff")
                        .body("Take over task T-9")
                        .payload(Collections.<String, Object>singletonMap("taskId", "T-9"))
                        .idempotencyKey("idem-handoff-1")
                        .build());
                Assert.assertFalse(first.isIdempotentReplay());
                Assert.assertEquals(PeerMessageStatus.UNREAD, first.getMessage().getStatus());
                Assert.assertEquals("tenant-a", first.getMessage().getTenantId());

                // Exact retry returns identical messageId with zero duplicate rows.
                PeerSendResult replay = store.send(PeerSendRequest.builder()
                        .senderActorId("ceo-1")
                        .recipientActorId("worker-1")
                        .topic("handoff")
                        .body("Take over task T-9")
                        .idempotencyKey("idem-handoff-1")
                        .build());
                Assert.assertTrue(replay.isIdempotentReplay());
                Assert.assertEquals(first.getMessage().getMessageId(), replay.getMessage().getMessageId());

                CursorPage<PeerMessageRecord> page = store.queryInbox(PeerInboxQuery.builder()
                        .recipientActorId("worker-1")
                        .limit(10)
                        .build());
                Assert.assertEquals(1, page.size());

                // Reusing same idempotencyKey for a different recipient conflicts with 409 semantics.
                try {
                    store.send(PeerSendRequest.builder()
                            .senderActorId("ceo-1")
                            .recipientActorId("worker-2")
                            .body("hijack key")
                            .idempotencyKey("idem-handoff-1")
                            .build());
                    Assert.fail("Expected IDEMPOTENCY_KEY_CONFLICT");
                } catch (HarnessConflictException ex) {
                    Assert.assertEquals(HarnessControlPlaneProtocol.ERROR_IDEMPOTENCY_KEY_CONFLICT, ex.getErrorCode());
                }
            }
        });
    }

    @Test
    public void cursorPaginationAckReplyAndTenantIsolation() {
        final List<String> sentIds = new ArrayList<String>();
        TenantContext.runWithTenant("tenant-a", new Runnable() {
            @Override
            public void run() {
                for (int i = 1; i <= 5; i++) {
                    PeerSendResult res = store.send(PeerSendRequest.builder()
                            .senderActorId("ceo-1")
                            .recipientActorId("ceo-2")
                            .topic("sync-" + i)
                            .body("msg-" + i)
                            .correlationId(i <= 2 ? "corr-alpha" : "corr-beta")
                            .build());
                    sentIds.add(res.getMessage().getMessageId());
                }

                // Paginate 2 at a time deterministically without duplicates or skips.
                List<String> collected = new ArrayList<String>();
                String cursor = null;
                int pages = 0;
                do {
                    CursorPage<PeerMessageRecord> page = store.queryInbox(PeerInboxQuery.builder()
                            .recipientActorId("ceo-2")
                            .status(PeerMessageStatus.UNREAD)
                            .cursor(cursor)
                            .limit(2)
                            .build());
                    for (PeerMessageRecord rec : page.getItems()) {
                        collected.add(rec.getMessageId());
                    }
                    cursor = page.getNextCursor();
                    pages++;
                    if (page.isHasMore()) {
                        Assert.assertNotNull(cursor);
                    }
                } while (cursor != null);
                Assert.assertEquals(3, pages);
                Assert.assertEquals(5, collected.size());
                Assert.assertEquals(sentIds.size(), new java.util.LinkedHashSet<String>(collected).size());

                // Correlation filter returns only matching thread.
                CursorPage<PeerMessageRecord> corrPage = store.queryInbox(PeerInboxQuery.builder()
                        .recipientActorId("ceo-2")
                        .correlationId("corr-alpha")
                        .limit(10)
                        .build());
                Assert.assertEquals(2, corrPage.size());

                // Malformed cursor fails fast.
                try {
                    store.queryInbox(PeerInboxQuery.builder()
                            .recipientActorId("ceo-2")
                            .cursor("not-a-valid-cursor")
                            .build());
                    Assert.fail("Expected PEER_INVALID_CURSOR");
                } catch (HarnessValidationException ex) {
                    Assert.assertEquals(JdbcPeerInboxStore.ERROR_INVALID_CURSOR, ex.getErrorCode());
                }

                // Acknowledge first message (idempotent on second ack).
                String firstId = sentIds.get(0);
                PeerMessageRecord acked = store.acknowledge(firstId, "ceo-2");
                Assert.assertEquals(PeerMessageStatus.ACKNOWLEDGED, acked.getStatus());
                Assert.assertEquals("ceo-2", acked.getAcknowledgedBy());
                Assert.assertNotNull(acked.getAcknowledgedAtEpochMs());
                PeerMessageRecord ackedAgain = store.acknowledge(firstId, "ceo-2");
                Assert.assertEquals(PeerMessageStatus.ACKNOWLEDGED, ackedAgain.getStatus());

                // Reply to second message: preserves correlationId, marks parent REPLIED, notifies original sender.
                String secondId = sentIds.get(1);
                PeerSendResult replyRes = store.reply(secondId, PeerSendRequest.builder()
                        .senderActorId("ceo-2")
                        .body("Acknowledged and took ownership")
                        .idempotencyKey("reply-idem-2")
                        .build());
                Assert.assertFalse(replyRes.isIdempotentReplay());
                PeerMessageRecord replyMsg = replyRes.getMessage();
                Assert.assertEquals("ceo-1", replyMsg.getRecipientActorId());
                Assert.assertEquals("corr-alpha", replyMsg.getCorrelationId());
                Assert.assertEquals(secondId, replyMsg.getReplyToMessageId());
                Assert.assertEquals("REPLY", replyMsg.getMessageType());

                PeerMessageRecord parentAfter = store.getMessage(secondId);
                Assert.assertEquals(PeerMessageStatus.REPLIED, parentAfter.getStatus());
                Assert.assertEquals(replyMsg.getMessageId(), parentAfter.getReplyMessageId());
                Assert.assertEquals("ceo-2", parentAfter.getRepliedBy());

                // Idempotent reply replay returns exact same reply messageId.
                PeerSendResult replyReplay = store.reply(secondId, PeerSendRequest.builder()
                        .senderActorId("ceo-2")
                        .body("Acknowledged and took ownership")
                        .idempotencyKey("reply-idem-2")
                        .build());
                Assert.assertTrue(replyReplay.isIdempotentReplay());
                Assert.assertEquals(replyMsg.getMessageId(), replyReplay.getMessage().getMessageId());
            }
        });

        // Tenant B cannot see or acknowledge Tenant A's messages.
        TenantContext.runWithTenant("tenant-b", new Runnable() {
            @Override
            public void run() {
                Assert.assertNull(store.getMessage(sentIds.get(0)));
                Assert.assertEquals(0, store.queryInbox(PeerInboxQuery.builder()
                        .recipientActorId("ceo-2")
                        .build()).size());
                try {
                    store.acknowledge(sentIds.get(2), "ceo-2");
                    Assert.fail("Cross-tenant acknowledge must fail with PEER_MESSAGE_NOT_FOUND");
                } catch (HarnessValidationException ex) {
                    Assert.assertEquals(JdbcPeerInboxStore.ERROR_MESSAGE_NOT_FOUND, ex.getErrorCode());
                }
            }
        });
    }

    @Test
    public void ttlExpirationHidesFromActiveInboxAndBlocksAck() {
        TenantContext.runWithTenant("tenant-a", new Runnable() {
            @Override
            public void run() {
                long pastDeadline = HarnessSupport.now() - 5_000L;
                PeerSendResult expired = store.send(PeerSendRequest.builder()
                        .senderActorId("ceo-1")
                        .recipientActorId("ceo-2")
                        .body("short-lived notice")
                        .expiresAtEpochMs(Long.valueOf(pastDeadline))
                        .build());
                PeerSendResult fresh = store.send(PeerSendRequest.builder()
                        .senderActorId("ceo-1")
                        .recipientActorId("ceo-2")
                        .body("active notice")
                        .ttlMillis(Long.valueOf(600_000L))
                        .build());

                // Active query skips expired message automatically.
                CursorPage<PeerMessageRecord> active = store.queryInbox(PeerInboxQuery.builder()
                        .recipientActorId("ceo-2")
                        .build());
                Assert.assertEquals(1, active.size());
                Assert.assertEquals(fresh.getMessage().getMessageId(), active.getItems().get(0).getMessageId());

                // Querying EXPIRED surfaces it with effective status EXPIRED.
                CursorPage<PeerMessageRecord> expPage = store.queryInbox(PeerInboxQuery.builder()
                        .recipientActorId("ceo-2")
                        .status(PeerMessageStatus.EXPIRED)
                        .build());
                Assert.assertEquals(1, expPage.size());
                Assert.assertEquals(PeerMessageStatus.EXPIRED, expPage.getItems().get(0).getStatus());

                // Acknowledging expired message fails with PEER_MESSAGE_EXPIRED.
                try {
                    store.acknowledge(expired.getMessage().getMessageId(), "ceo-2");
                    Assert.fail("Expected PEER_MESSAGE_EXPIRED");
                } catch (HarnessConflictException ex) {
                    Assert.assertEquals(JdbcPeerInboxStore.ERROR_MESSAGE_EXPIRED, ex.getErrorCode());
                }

                // Batch expiry sweeps both overdue messages cleanly; re-running sweeps 0.
                store.send(PeerSendRequest.builder()
                        .senderActorId("ceo-1")
                        .recipientActorId("ceo-2")
                        .body("batch sweep")
                        .expiresAtEpochMs(Long.valueOf(pastDeadline))
                        .build());
                Assert.assertEquals(2, store.expireOverdueMessages(HarnessSupport.now()));
                Assert.assertEquals(0, store.expireOverdueMessages(HarnessSupport.now()));
            }
        });
    }

    @Test
    public void acknowledgedAndRepliedTtlMessagesRemainVisibleAfterExpiry() throws Exception {
        final List<String> ids = new ArrayList<String>();
        TenantContext.runWithTenant("tenant-a", new Runnable() {
            @Override
            public void run() {
                PeerSendResult ackCandidate = store.send(PeerSendRequest.builder()
                        .senderActorId("ceo-1")
                        .recipientActorId("ceo-2")
                        .body("will be acknowledged before ttl")
                        .ttlMillis(Long.valueOf(60_000L))
                        .build());
                PeerSendResult replyCandidate = store.send(PeerSendRequest.builder()
                        .senderActorId("ceo-1")
                        .recipientActorId("ceo-2")
                        .body("will be replied before ttl")
                        .ttlMillis(Long.valueOf(60_000L))
                        .build());
                PeerSendResult unreadCandidate = store.send(PeerSendRequest.builder()
                        .senderActorId("ceo-1")
                        .recipientActorId("ceo-2")
                        .body("remains unread past ttl")
                        .ttlMillis(Long.valueOf(60_000L))
                        .build());

                PeerMessageRecord acked = store.acknowledge(ackCandidate.getMessage().getMessageId(), "ceo-2");
                Assert.assertEquals(PeerMessageStatus.ACKNOWLEDGED, acked.getStatus());

                PeerSendResult replyRes = store.reply(replyCandidate.getMessage().getMessageId(),
                        PeerSendRequest.builder()
                                .senderActorId("ceo-2")
                                .body("handled on time")
                                .build());
                Assert.assertEquals("ceo-1", replyRes.getMessage().getRecipientActorId());

                ids.add(ackCandidate.getMessage().getMessageId());
                ids.add(replyCandidate.getMessage().getMessageId());
                ids.add(unreadCandidate.getMessage().getMessageId());
            }
        });

        // Simulate original TTL elapsing on all three messages after ack/reply completed.
        long pastDeadline = HarnessSupport.now() - 5_000L;
        try (Connection conn = h2.getConnection();
             PreparedStatement st = conn.prepareStatement(
                     "UPDATE ai4j_harness_peer_inbox SET expires_at = ? WHERE message_id = ?")) {
            for (String id : ids) {
                st.setLong(1, pastDeadline);
                st.setString(2, id);
                Assert.assertEquals(1, st.executeUpdate());
            }
        }

        final String ackedId = ids.get(0);
        final String repliedId = ids.get(1);
        final String unreadExpiredId = ids.get(2);

        TenantContext.runWithTenant("tenant-a", new Runnable() {
            @Override
            public void run() {
                // Unfiltered recipient inbox (includeExpired=false) keeps ACKNOWLEDGED and REPLIED, hides overdue UNREAD.
                CursorPage<PeerMessageRecord> recipientDefault = store.queryInbox(PeerInboxQuery.builder()
                        .recipientActorId("ceo-2")
                        .limit(20)
                        .build());
                Set<String> recipientDefaultIds = collectIds(recipientDefault);
                Assert.assertEquals(2, recipientDefaultIds.size());
                Assert.assertTrue(recipientDefaultIds.contains(ackedId));
                Assert.assertTrue(recipientDefaultIds.contains(repliedId));
                Assert.assertFalse(recipientDefaultIds.contains(unreadExpiredId));

                // Status-filtered recipient queries keep ACKNOWLEDGED and REPLIED even after expires_at <= now.
                CursorPage<PeerMessageRecord> ackPage = store.queryInbox(PeerInboxQuery.builder()
                        .recipientActorId("ceo-2")
                        .status(PeerMessageStatus.ACKNOWLEDGED)
                        .limit(20)
                        .build());
                Assert.assertEquals(1, ackPage.size());
                Assert.assertEquals(ackedId, ackPage.getItems().get(0).getMessageId());
                Assert.assertEquals(PeerMessageStatus.ACKNOWLEDGED, ackPage.getItems().get(0).getStatus());

                CursorPage<PeerMessageRecord> replyPage = store.queryInbox(PeerInboxQuery.builder()
                        .recipientActorId("ceo-2")
                        .status(PeerMessageStatus.REPLIED)
                        .limit(20)
                        .build());
                Assert.assertEquals(1, replyPage.size());
                Assert.assertEquals(repliedId, replyPage.getItems().get(0).getMessageId());
                Assert.assertEquals(PeerMessageStatus.REPLIED, replyPage.getItems().get(0).getStatus());

                // UNREAD query never surfaces overdue UNREAD messages regardless of includeExpired.
                Assert.assertEquals(0, store.queryInbox(PeerInboxQuery.builder()
                        .recipientActorId("ceo-2")
                        .status(PeerMessageStatus.UNREAD)
                        .includeExpired(false)
                        .build()).size());
                Assert.assertEquals(0, store.queryInbox(PeerInboxQuery.builder()
                        .recipientActorId("ceo-2")
                        .status(PeerMessageStatus.UNREAD)
                        .includeExpired(true)
                        .build()).size());

                // EXPIRED query surfaces ONLY the overdue UNREAD row, never ACKNOWLEDGED/REPLIED.
                CursorPage<PeerMessageRecord> expiredPage = store.queryInbox(PeerInboxQuery.builder()
                        .recipientActorId("ceo-2")
                        .status(PeerMessageStatus.EXPIRED)
                        .limit(20)
                        .build());
                Assert.assertEquals(1, expiredPage.size());
                Assert.assertEquals(unreadExpiredId, expiredPage.getItems().get(0).getMessageId());
                Assert.assertEquals(PeerMessageStatus.EXPIRED, expiredPage.getItems().get(0).getStatus());

                // Tenant-wide unfiltered & status-filtered queries follow the same invariant.
                Set<String> tenantDefaultIds = collectIds(store.queryInbox(PeerInboxQuery.builder()
                        .limit(20)
                        .build()));
                Assert.assertTrue(tenantDefaultIds.contains(ackedId));
                Assert.assertTrue(tenantDefaultIds.contains(repliedId));
                Assert.assertFalse(tenantDefaultIds.contains(unreadExpiredId));

                Assert.assertEquals(1, store.queryInbox(PeerInboxQuery.builder()
                        .status(PeerMessageStatus.ACKNOWLEDGED)
                        .build()).size());
                Assert.assertEquals(1, store.queryInbox(PeerInboxQuery.builder()
                        .status(PeerMessageStatus.REPLIED)
                        .build()).size());

                // Sweeping overdue messages transitions ONLY the overdue UNREAD message, keeping acked/replied intact.
                Assert.assertEquals(1, store.expireOverdueMessages(HarnessSupport.now()));
                Assert.assertEquals(PeerMessageStatus.ACKNOWLEDGED, store.getMessage(ackedId).getStatus());
                Assert.assertEquals(PeerMessageStatus.REPLIED, store.getMessage(repliedId).getStatus());
                Assert.assertEquals(PeerMessageStatus.EXPIRED, store.getMessage(unreadExpiredId).getStatus());
            }
        });
    }

    private static Set<String> collectIds(CursorPage<PeerMessageRecord> page) {
        Set<String> out = new LinkedHashSet<String>();
        for (PeerMessageRecord rec : page.getItems()) {
            out.add(rec.getMessageId());
        }
        return out;
    }

    @Test
    public void autoInitializeSchemaFalseExecutesZeroDdl() throws Exception {
        JdbcDataSource cleanH2 = new JdbcDataSource();
        cleanH2.setURL("jdbc:h2:mem:peer_no_ddl_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        cleanH2.setUser("sa");
        cleanH2.setPassword("");

        JdbcPeerInboxStore noDdlStore = new JdbcPeerInboxStore(
                cleanH2, HarnessSqlDialect.H2, "center-noddl", true, null, false);
        Assert.assertNotNull(noDdlStore);
        try (Connection conn = cleanH2.getConnection()) {
            Assert.assertFalse("ai4j_harness_peer_inbox must not be created when autoInitializeSchema=false",
                    tableExists(conn, JdbcPeerInboxStore.TABLE_PEER_INBOX));
        }
    }

    private static boolean tableExists(Connection conn, String tableName) throws Exception {
        DatabaseMetaData meta = conn.getMetaData();
        for (String candidate : new String[]{tableName, tableName.toUpperCase(Locale.ROOT)}) {
            try (ResultSet rs = meta.getTables(null, null, candidate, new String[]{"TABLE"})) {
                if (rs.next()) {
                    return true;
                }
            }
        }
        return false;
    }
}

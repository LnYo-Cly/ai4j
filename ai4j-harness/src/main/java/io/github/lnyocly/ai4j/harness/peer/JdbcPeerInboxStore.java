package io.github.lnyocly.ai4j.harness.peer;

import io.github.lnyocly.ai4j.harness.CursorPage;
import io.github.lnyocly.ai4j.harness.HarnessConflictException;
import io.github.lnyocly.ai4j.harness.HarnessControlPlaneProtocol;
import io.github.lnyocly.ai4j.harness.HarnessSqlDialect;
import io.github.lnyocly.ai4j.harness.HarnessStoreException;
import io.github.lnyocly.ai4j.harness.HarnessSupport;
import io.github.lnyocly.ai4j.harness.HarnessValidationException;
import io.github.lnyocly.ai4j.harness.JdbcHarnessStore;
import io.github.lnyocly.ai4j.harness.TenantContext;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Multi-tenant JDBC implementation of {@link PeerInboxStore} backed by
 * {@code ai4j_harness_peer_inbox} with PostgreSQL {@code ENABLE + FORCE ROW LEVEL SECURITY}
 * and H2 compatibility.
 *
 * <p>Every read and write runs inside {@link TenantContext#executeInTransaction} with fail-closed
 * tenant resolution when {@code requireTenantContext=true}.</p>
 */
public final class JdbcPeerInboxStore implements PeerInboxStore {

    public static final String TABLE_PEER_INBOX = JdbcPeerInboxSql.TABLE_PEER_INBOX;
    public static final String POLICY_PEER_INBOX = JdbcPeerInboxSql.POLICY_PEER_INBOX;
    public static final String ERROR_MESSAGE_NOT_FOUND = "PEER_MESSAGE_NOT_FOUND";
    public static final String ERROR_MESSAGE_EXPIRED = "PEER_MESSAGE_EXPIRED";
    public static final String ERROR_INVALID_CURSOR = "PEER_INVALID_CURSOR";

    private static final String DEFAULT_MESSAGE_TYPE = "MESSAGE";
    private static final String DEFAULT_REPLY_TYPE = "REPLY";

    private final DataSource dataSource;
    private final HarnessSqlDialect dialect;
    private final String harnessId;
    private final boolean requireTenantContext;
    private final String pinnedTenantId;

    public JdbcPeerInboxStore(JdbcHarnessStore harnessStore) {
        this(harnessStore, true);
    }

    public JdbcPeerInboxStore(JdbcHarnessStore harnessStore, boolean autoInitializeSchema) {
        this(requireStore(harnessStore).getDataSource(),
                harnessStore.getDialect(),
                harnessStore.getHarnessId(),
                harnessStore.isRequireTenantContext(),
                harnessStore.getPinnedTenantId(),
                autoInitializeSchema);
    }

    public JdbcPeerInboxStore(DataSource dataSource, String harnessId) {
        this(dataSource, HarnessSqlDialect.detect(dataSource), harnessId, true, null, true);
    }

    public JdbcPeerInboxStore(DataSource dataSource,
                              HarnessSqlDialect dialect,
                              String harnessId,
                              boolean requireTenantContext,
                              String pinnedTenantId,
                              boolean autoInitializeSchema) {
        if (dataSource == null) {
            throw new IllegalArgumentException("dataSource is required");
        }
        if (dialect == null) {
            throw new IllegalArgumentException("sql dialect is required");
        }
        this.dataSource = dataSource;
        this.dialect = dialect;
        this.harnessId = HarnessSupport.trimToNull(harnessId) == null ? "default" : harnessId.trim();
        this.requireTenantContext = requireTenantContext;
        this.pinnedTenantId = pinnedTenantId == null ? null : TenantContext.normalizeTenantId(pinnedTenantId);
        if (autoInitializeSchema) {
            initializeSchema();
        } else {
            verifySchemaSecurity();
        }
    }

    private static JdbcHarnessStore requireStore(JdbcHarnessStore store) {
        if (store == null) {
            throw new IllegalArgumentException("JdbcHarnessStore is required");
        }
        return store;
    }

    public DataSource getDataSource() {
        return dataSource;
    }

    public HarnessSqlDialect getDialect() {
        return dialect;
    }

    public String getHarnessId() {
        return harnessId;
    }

    public static String getCreateTableDdl(HarnessSqlDialect targetDialect) {
        return JdbcPeerInboxSql.getCreateTableDdl(targetDialect);
    }

    public static List<String> getPostgresRlsDdlStatements() {
        return JdbcPeerInboxSql.getPostgresRlsDdlStatements();
    }

    /** Creates {@code ai4j_harness_peer_inbox}, its indexes, and PostgreSQL FORCE RLS idempotently. */
    public void initializeSchema() {
        try (Connection connection = dataSource.getConnection()) {
            boolean previousAutoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try (Statement st = connection.createStatement()) {
                st.executeUpdate(JdbcPeerInboxSql.getCreateTableDdl(dialect));
                st.executeUpdate(JdbcPeerInboxSql.getIdempotencyIndexDdl(dialect));
                st.executeUpdate(JdbcPeerInboxSql.IDX_PEER_RECIPIENT);
                st.executeUpdate(JdbcPeerInboxSql.IDX_PEER_CORRELATION);
                st.executeUpdate(JdbcPeerInboxSql.IDX_PEER_EXPIRES);
                if (dialect.supportsRowLevelSecurity()) {
                    st.execute(JdbcPeerInboxSql.RLS_ENABLE_PEER_INBOX);
                    st.execute(JdbcPeerInboxSql.RLS_FORCE_PEER_INBOX);
                    st.execute(JdbcPeerInboxSql.RLS_POLICY_PEER_INBOX);
                    if (!JdbcPeerInboxSql.checkPgRlsEnforced(connection)) {
                        throw new HarnessStoreException(
                                "PostgreSQL FORCE ROW LEVEL SECURITY verification failed for ai4j_harness_peer_inbox");
                    }
                }
                connection.commit();
            } catch (SQLException error) {
                JdbcPeerInboxSql.rollbackQuietly(connection);
                throw new HarnessStoreException("failed to initialize ai4j_harness_peer_inbox schema", error);
            } catch (RuntimeException error) {
                JdbcPeerInboxSql.rollbackQuietly(connection);
                throw error;
            } finally {
                JdbcPeerInboxSql.restoreAutoCommitQuietly(connection, previousAutoCommit);
            }
        } catch (SQLException error) {
            throw new HarnessStoreException("failed to initialize ai4j_harness_peer_inbox schema", error);
        }
    }

    @Override
    public boolean isRlsEnforced() {
        if (!dialect.supportsRowLevelSecurity()) {
            return true;
        }
        try (Connection connection = dataSource.getConnection()) {
            return JdbcPeerInboxSql.checkPgRlsEnforced(connection);
        } catch (SQLException error) {
            throw new HarnessStoreException("failed to verify RLS status on ai4j_harness_peer_inbox", error);
        }
    }

    private void verifySchemaSecurity() {
        if (dialect.supportsRowLevelSecurity() && !isRlsEnforced()) {
            throw new HarnessStoreException(
                    "ai4j_harness_peer_inbox lacks PostgreSQL FORCE ROW LEVEL SECURITY or tenant policy");
        }
    }

    public String resolveTenantId() {
        String threadTenant = TenantContext.currentTenantId();
        if (requireTenantContext) {
            String required = TenantContext.requireTenantId();
            if (pinnedTenantId != null && !pinnedTenantId.equals(required)) {
                throw new HarnessConflictException(TenantContext.ERROR_TENANT_MISMATCH,
                        "TenantContext mismatch: peer inbox pinned to " + pinnedTenantId
                                + " but context is " + required);
            }
            return required;
        }
        if (pinnedTenantId != null) {
            if (threadTenant != null && !threadTenant.trim().isEmpty()) {
                String normalized = TenantContext.normalizeTenantId(threadTenant);
                if (!pinnedTenantId.equals(normalized)) {
                    throw new HarnessConflictException(TenantContext.ERROR_TENANT_MISMATCH,
                            "TenantContext mismatch: peer inbox pinned to " + pinnedTenantId
                                    + " but context is " + normalized);
                }
            }
            return pinnedTenantId;
        }
        if (threadTenant != null && !threadTenant.trim().isEmpty()) {
            return TenantContext.normalizeTenantId(threadTenant);
        }
        return TenantContext.DEFAULT_TENANT_ID;
    }

    @Override
    public PeerSendResult send(final PeerSendRequest request) {
        if (request == null) {
            throw new HarnessValidationException("peer send request is required");
        }
        final String sender = HarnessSupport.requireText(request.getSenderActorId(), "senderActorId");
        final String recipient = HarnessSupport.requireText(request.getRecipientActorId(), "recipientActorId");
        PeerMessageRoutingGuard.assertSendAllowed(sender, recipient);
        final String body = HarnessSupport.trimToNull(request.getBody());
        final Map<String, Object> payload = copyMap(request.getPayload());
        if (body == null && payload.isEmpty()) {
            throw new HarnessValidationException("body or non-empty payload is required");
        }
        final long now = HarnessSupport.now();
        final Long expiresAt = resolveExpiresAt(request, now);
        final String idemKey = HarnessSupport.trimToNull(request.getIdempotencyKey());
        final String topic = HarnessSupport.trimToNull(request.getTopic());
        final String messageType = HarnessSupport.trimToNull(request.getMessageType()) == null
                ? DEFAULT_MESSAGE_TYPE : request.getMessageType().trim();
        final String replyToId = HarnessSupport.trimToNull(request.getReplyToMessageId());
        final Map<String, Object> metadata = copyMap(request.getMetadata());

        return TenantContext.executeInTransaction(dataSource, dialect, resolveTenantId(), false,
                "failed to send peer message",
                new TenantContext.TenantConnectionAction<PeerSendResult>() {
                    @Override
                    public PeerSendResult run(Connection connection, String tenantId) throws SQLException {
                        String messageId = "pmsg_" + UUID.randomUUID().toString().replace("-", "");
                        String correlationId = HarnessSupport.trimToNull(request.getCorrelationId());
                        if (correlationId == null) {
                            correlationId = messageId;
                        }
                        PeerMessageRecord record = PeerMessageRecord.builder()
                                .tenantId(tenantId)
                                .harnessId(harnessId)
                                .messageId(messageId)
                                .senderActorId(sender)
                                .recipientActorId(recipient)
                                .topic(topic)
                                .messageType(messageType)
                                .status(PeerMessageStatus.UNREAD)
                                .idempotencyKey(idemKey)
                                .correlationId(correlationId)
                                .replyToMessageId(replyToId)
                                .body(body)
                                .payload(payload)
                                .metadata(metadata)
                                .createdAtEpochMs(now)
                                .updatedAtEpochMs(now)
                                .expiresAtEpochMs(expiresAt)
                                .build();
                        return insertIdempotently(connection, record, now);
                    }
                });
    }

    @Override
    public PeerMessageRecord getMessage(final String messageId) {
        final String normalizedId = HarnessSupport.requireText(messageId, "messageId");
        final long now = HarnessSupport.now();
        return TenantContext.executeInTransaction(dataSource, dialect, resolveTenantId(), true,
                "failed to get peer message",
                new TenantContext.TenantConnectionAction<PeerMessageRecord>() {
                    @Override
                    public PeerMessageRecord run(Connection connection, String tenantId) throws SQLException {
                        return loadById(connection, tenantId, normalizedId, now);
                    }
                });
    }

    @Override
    public CursorPage<PeerMessageRecord> queryInbox(final PeerInboxQuery query) {
        final PeerInboxQuery effective = query == null ? PeerInboxQuery.builder().build() : query;
        final String recipient = HarnessSupport.trimToNull(effective.getRecipientActorId());
        final PeerMessageStatus status = effective.getStatus();
        final String correlation = HarnessSupport.trimToNull(effective.getCorrelationId());
        final boolean includeExpired = effective.isIncludeExpired() || status == PeerMessageStatus.EXPIRED;
        final int limit = resolveLimit(effective.getLimit());
        final CursorToken cursorToken = parseCursor(effective.getCursor());
        final long now = HarnessSupport.now();

        return TenantContext.executeInTransaction(dataSource, dialect, resolveTenantId(), true,
                "failed to query peer inbox",
                new TenantContext.TenantConnectionAction<CursorPage<PeerMessageRecord>>() {
                    @Override
                    public CursorPage<PeerMessageRecord> run(Connection connection, String tenantId) throws SQLException {
                        List<PeerMessageRecord> rows = executeInboxQuery(
                                connection, tenantId, recipient, status, correlation,
                                includeExpired, cursorToken, limit + 1, now);
                        boolean hasMore = rows.size() > limit;
                        if (hasMore) {
                            rows = new ArrayList<PeerMessageRecord>(rows.subList(0, limit));
                        }
                        String nextCursor = null;
                        if (hasMore && !rows.isEmpty()) {
                            PeerMessageRecord tail = rows.get(rows.size() - 1);
                            nextCursor = encodeCursor(tail.getCreatedAtEpochMs(), tail.getMessageId());
                        }
                        return new CursorPage<PeerMessageRecord>(rows, nextCursor, hasMore);
                    }
                });
    }

    @Override
    public PeerMessageRecord acknowledge(final String messageId, final String actorId) {
        final String normalizedId = HarnessSupport.requireText(messageId, "messageId");
        final String actor = HarnessSupport.requireText(actorId, "actorId");
        final long now = HarnessSupport.now();

        return TenantContext.executeInTransaction(dataSource, dialect, resolveTenantId(), false,
                "failed to acknowledge peer message",
                new TenantContext.TenantConnectionAction<PeerMessageRecord>() {
                    @Override
                    public PeerMessageRecord run(Connection connection, String tenantId) throws SQLException {
                        PeerMessageRecord existing = loadByIdRaw(connection, tenantId, normalizedId);
                        if (existing == null) {
                            throw new HarnessValidationException(ERROR_MESSAGE_NOT_FOUND,
                                    "peer message not found: " + normalizedId);
                        }
                        if (existing.getStatus() == PeerMessageStatus.EXPIRED
                                || (existing.getStatus() == PeerMessageStatus.UNREAD && existing.isExpiredAt(now))) {
                            throw new HarnessConflictException(ERROR_MESSAGE_EXPIRED,
                                    "peer message has expired: " + normalizedId);
                        }
                        if (existing.getStatus() == PeerMessageStatus.ACKNOWLEDGED
                                || existing.getStatus() == PeerMessageStatus.REPLIED) {
                            return existing;
                        }
                        try (PreparedStatement st = connection.prepareStatement(JdbcPeerInboxSql.SQL_MARK_ACKNOWLEDGED)) {
                            st.setLong(1, now);
                            st.setString(2, actor);
                            st.setLong(3, now);
                            st.setString(4, tenantId);
                            st.setString(5, harnessId);
                            st.setString(6, normalizedId);
                            st.executeUpdate();
                        }
                        return loadById(connection, tenantId, normalizedId, now);
                    }
                });
    }

    @Override
    public PeerSendResult reply(final String replyToMessageId, final PeerSendRequest replyRequest) {
        final String parentId = HarnessSupport.requireText(replyToMessageId, "replyToMessageId");
        if (replyRequest == null) {
            throw new HarnessValidationException("peer reply request is required");
        }
        final String sender = HarnessSupport.requireText(replyRequest.getSenderActorId(), "senderActorId");
        PeerMessageRoutingGuard.assertSendAllowed(sender,
                HarnessSupport.trimToNull(replyRequest.getRecipientActorId()));
        final String body = HarnessSupport.trimToNull(replyRequest.getBody());
        final Map<String, Object> payload = copyMap(replyRequest.getPayload());
        if (body == null && payload.isEmpty()) {
            throw new HarnessValidationException("reply body or non-empty payload is required");
        }
        final long now = HarnessSupport.now();
        final Long expiresAt = resolveExpiresAt(replyRequest, now);
        final String idemKey = HarnessSupport.trimToNull(replyRequest.getIdempotencyKey());
        final String explicitRecipient = HarnessSupport.trimToNull(replyRequest.getRecipientActorId());
        final String explicitTopic = HarnessSupport.trimToNull(replyRequest.getTopic());
        final String explicitType = HarnessSupport.trimToNull(replyRequest.getMessageType());
        final Map<String, Object> metadata = copyMap(replyRequest.getMetadata());

        return TenantContext.executeInTransaction(dataSource, dialect, resolveTenantId(), false,
                "failed to reply to peer message",
                new TenantContext.TenantConnectionAction<PeerSendResult>() {
                    @Override
                    public PeerSendResult run(Connection connection, String tenantId) throws SQLException {
                        PeerMessageRecord parent = loadByIdRaw(connection, tenantId, parentId);
                        if (parent == null) {
                            throw new HarnessValidationException(ERROR_MESSAGE_NOT_FOUND,
                                    "peer message not found: " + parentId);
                        }
                        if (parent.getStatus() == PeerMessageStatus.EXPIRED
                                || (parent.getStatus() == PeerMessageStatus.UNREAD && parent.isExpiredAt(now))) {
                            throw new HarnessConflictException(ERROR_MESSAGE_EXPIRED,
                                    "cannot reply to expired peer message: " + parentId);
                        }
                        String recipient = explicitRecipient != null ? explicitRecipient : parent.getSenderActorId();
                        String correlationId = HarnessSupport.trimToNull(replyRequest.getCorrelationId());
                        if (correlationId == null) {
                            correlationId = HarnessSupport.trimToNull(parent.getCorrelationId()) != null
                                    ? parent.getCorrelationId() : parent.getMessageId();
                        }
                        String topic = explicitTopic != null ? explicitTopic : parent.getTopic();
                        String messageType = explicitType != null ? explicitType : DEFAULT_REPLY_TYPE;
                        String replyMsgId = "pmsg_" + UUID.randomUUID().toString().replace("-", "");

                        PeerMessageRecord replyRecord = PeerMessageRecord.builder()
                                .tenantId(tenantId)
                                .harnessId(harnessId)
                                .messageId(replyMsgId)
                                .senderActorId(sender)
                                .recipientActorId(recipient)
                                .topic(topic)
                                .messageType(messageType)
                                .status(PeerMessageStatus.UNREAD)
                                .idempotencyKey(idemKey)
                                .correlationId(correlationId)
                                .replyToMessageId(parentId)
                                .body(body)
                                .payload(payload)
                                .metadata(metadata)
                                .createdAtEpochMs(now)
                                .updatedAtEpochMs(now)
                                .expiresAtEpochMs(expiresAt)
                                .build();

                        PeerSendResult sendResult = insertIdempotently(connection, replyRecord, now);
                        if (!sendResult.isIdempotentReplay()) {
                            try (PreparedStatement st = connection.prepareStatement(JdbcPeerInboxSql.SQL_MARK_REPLIED)) {
                                st.setLong(1, now);
                                st.setString(2, sender);
                                st.setString(3, sendResult.getMessage().getMessageId());
                                st.setLong(4, now);
                                st.setString(5, tenantId);
                                st.setString(6, harnessId);
                                st.setString(7, parentId);
                                st.executeUpdate();
                            }
                        }
                        return sendResult;
                    }
                });
    }

    @Override
    public int expireOverdueMessages(final long nowEpochMs) {
        final long effectiveNow = nowEpochMs > 0L ? nowEpochMs : HarnessSupport.now();
        return TenantContext.executeInTransaction(dataSource, dialect, resolveTenantId(), false,
                "failed to expire overdue peer messages",
                new TenantContext.TenantConnectionAction<Integer>() {
                    @Override
                    public Integer run(Connection connection, String tenantId) throws SQLException {
                        try (PreparedStatement st = connection.prepareStatement(JdbcPeerInboxSql.SQL_EXPIRE_OVERDUE)) {
                            st.setLong(1, effectiveNow);
                            st.setString(2, tenantId);
                            st.setString(3, harnessId);
                            st.setLong(4, effectiveNow);
                            return Integer.valueOf(st.executeUpdate());
                        }
                    }
                }).intValue();
    }

    private PeerSendResult insertIdempotently(Connection connection,
                                              PeerMessageRecord record,
                                              long nowEpochMs) throws SQLException {
        String idemKey = record.getIdempotencyKey();
        if (idemKey != null) {
            PeerMessageRecord existing = loadByIdempotencyKey(connection, record.getTenantId(), idemKey, nowEpochMs);
            if (existing != null) {
                verifyIdempotencyCompatible(existing, record);
                return PeerSendResult.builder().message(existing).idempotentReplay(true).build();
            }
        }
        if (dialect == HarnessSqlDialect.POSTGRESQL) {
            String sql = idemKey != null ? JdbcPeerInboxSql.PG_INSERT_MESSAGE_IDEM : JdbcPeerInboxSql.PG_INSERT_MESSAGE;
            int inserted;
            try (PreparedStatement st = connection.prepareStatement(sql)) {
                JdbcPeerInboxSql.bindInsert(st, record);
                inserted = st.executeUpdate();
            }
            if (inserted == 0 && idemKey != null) {
                PeerMessageRecord existing = loadByIdempotencyKey(connection, record.getTenantId(), idemKey, nowEpochMs);
                if (existing != null) {
                    verifyIdempotencyCompatible(existing, record);
                    return PeerSendResult.builder().message(existing).idempotentReplay(true).build();
                }
            }
            return PeerSendResult.builder().message(record).idempotentReplay(false).build();
        }
        try (PreparedStatement st = connection.prepareStatement(JdbcPeerInboxSql.H2_INSERT_MESSAGE)) {
            JdbcPeerInboxSql.bindInsert(st, record);
            st.executeUpdate();
            return PeerSendResult.builder().message(record).idempotentReplay(false).build();
        } catch (SQLException ex) {
            if (idemKey != null && ("23505".equals(ex.getSQLState()) || HarnessSqlDialect.isDuplicateKey(ex))) {
                PeerMessageRecord existing = loadByIdempotencyKey(connection, record.getTenantId(), idemKey, nowEpochMs);
                if (existing != null) {
                    verifyIdempotencyCompatible(existing, record);
                    return PeerSendResult.builder().message(existing).idempotentReplay(true).build();
                }
            }
            throw ex;
        }
    }

    private static void verifyIdempotencyCompatible(PeerMessageRecord existing, PeerMessageRecord incoming) {
        if (!existing.getSenderActorId().equals(incoming.getSenderActorId())
                || !existing.getRecipientActorId().equals(incoming.getRecipientActorId())) {
            throw new HarnessConflictException(
                    HarnessControlPlaneProtocol.ERROR_IDEMPOTENCY_KEY_CONFLICT,
                    "idempotencyKey already bound to a different sender/recipient pair");
        }
    }

    private List<PeerMessageRecord> executeInboxQuery(Connection connection,
                                                      String tenantId,
                                                      String recipient,
                                                      PeerMessageStatus status,
                                                      String correlation,
                                                      boolean includeExpired,
                                                      CursorToken cursor,
                                                      int fetchLimit,
                                                      long nowEpochMs) throws SQLException {
        String corrFilter = correlation == null ? "" : correlation;
        long cursorTs = cursor == null ? -1L : cursor.createdAtEpochMs;
        String cursorId = cursor == null ? "" : cursor.messageId;
        int incExpFlag = includeExpired ? 1 : 0;

        if (recipient != null && status == PeerMessageStatus.EXPIRED) {
            try (PreparedStatement st = connection.prepareStatement(JdbcPeerInboxSql.SQL_QUERY_BY_RECIPIENT_EXPIRED)) {
                int i = 1;
                st.setString(i++, tenantId);
                st.setString(i++, harnessId);
                st.setString(i++, recipient);
                st.setLong(i++, nowEpochMs);
                st.setString(i++, corrFilter);
                st.setString(i++, corrFilter);
                st.setLong(i++, cursorTs);
                st.setLong(i++, cursorTs);
                st.setString(i++, cursorId);
                st.setInt(i, fetchLimit);
                return JdbcPeerInboxSql.readList(st, nowEpochMs);
            }
        }
        if (recipient != null && status != null) {
            try (PreparedStatement st = connection.prepareStatement(JdbcPeerInboxSql.SQL_QUERY_BY_RECIPIENT_STATUS)) {
                int i = 1;
                st.setString(i++, tenantId);
                st.setString(i++, harnessId);
                st.setString(i++, recipient);
                st.setString(i++, status.name());
                st.setString(i++, corrFilter);
                st.setString(i++, corrFilter);
                st.setLong(i++, nowEpochMs);
                st.setLong(i++, cursorTs);
                st.setLong(i++, cursorTs);
                st.setString(i++, cursorId);
                st.setInt(i, fetchLimit);
                return JdbcPeerInboxSql.readList(st, nowEpochMs);
            }
        }
        if (recipient != null) {
            try (PreparedStatement st = connection.prepareStatement(JdbcPeerInboxSql.SQL_QUERY_BY_RECIPIENT)) {
                int i = 1;
                st.setString(i++, tenantId);
                st.setString(i++, harnessId);
                st.setString(i++, recipient);
                st.setString(i++, corrFilter);
                st.setString(i++, corrFilter);
                st.setInt(i++, incExpFlag);
                st.setLong(i++, nowEpochMs);
                st.setLong(i++, cursorTs);
                st.setLong(i++, cursorTs);
                st.setString(i++, cursorId);
                st.setInt(i, fetchLimit);
                return JdbcPeerInboxSql.readList(st, nowEpochMs);
            }
        }
        if (status == PeerMessageStatus.EXPIRED) {
            try (PreparedStatement st = connection.prepareStatement(JdbcPeerInboxSql.SQL_QUERY_TENANT_EXPIRED)) {
                int i = 1;
                st.setString(i++, tenantId);
                st.setString(i++, harnessId);
                st.setLong(i++, nowEpochMs);
                st.setString(i++, corrFilter);
                st.setString(i++, corrFilter);
                st.setLong(i++, cursorTs);
                st.setLong(i++, cursorTs);
                st.setString(i++, cursorId);
                st.setInt(i, fetchLimit);
                return JdbcPeerInboxSql.readList(st, nowEpochMs);
            }
        }
        if (status != null) {
            try (PreparedStatement st = connection.prepareStatement(JdbcPeerInboxSql.SQL_QUERY_TENANT_STATUS)) {
                int i = 1;
                st.setString(i++, tenantId);
                st.setString(i++, harnessId);
                st.setString(i++, status.name());
                st.setString(i++, corrFilter);
                st.setString(i++, corrFilter);
                st.setLong(i++, nowEpochMs);
                st.setLong(i++, cursorTs);
                st.setLong(i++, cursorTs);
                st.setString(i++, cursorId);
                st.setInt(i, fetchLimit);
                return JdbcPeerInboxSql.readList(st, nowEpochMs);
            }
        }
        try (PreparedStatement st = connection.prepareStatement(JdbcPeerInboxSql.SQL_QUERY_TENANT_ALL)) {
            int i = 1;
            st.setString(i++, tenantId);
            st.setString(i++, harnessId);
            st.setString(i++, corrFilter);
            st.setString(i++, corrFilter);
            st.setInt(i++, incExpFlag);
            st.setLong(i++, nowEpochMs);
            st.setLong(i++, cursorTs);
            st.setLong(i++, cursorTs);
            st.setString(i++, cursorId);
            st.setInt(i, fetchLimit);
            return JdbcPeerInboxSql.readList(st, nowEpochMs);
        }
    }

    private PeerMessageRecord loadById(Connection connection,
                                       String tenantId,
                                       String messageId,
                                       long nowEpochMs) throws SQLException {
        PeerMessageRecord raw = loadByIdRaw(connection, tenantId, messageId);
        return JdbcPeerInboxSql.applyEffectiveStatus(raw, nowEpochMs);
    }

    private PeerMessageRecord loadByIdRaw(Connection connection,
                                          String tenantId,
                                          String messageId) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(JdbcPeerInboxSql.SQL_GET_BY_ID)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            st.setString(3, messageId);
            try (ResultSet rs = st.executeQuery()) {
                return rs.next() ? JdbcPeerInboxSql.readRow(rs) : null;
            }
        }
    }

    private PeerMessageRecord loadByIdempotencyKey(Connection connection,
                                                   String tenantId,
                                                   String idemKey,
                                                   long nowEpochMs) throws SQLException {
        try (PreparedStatement st = connection.prepareStatement(JdbcPeerInboxSql.SQL_GET_BY_IDEM)) {
            st.setString(1, tenantId);
            st.setString(2, harnessId);
            st.setString(3, idemKey);
            try (ResultSet rs = st.executeQuery()) {
                return rs.next() ? JdbcPeerInboxSql.applyEffectiveStatus(JdbcPeerInboxSql.readRow(rs), nowEpochMs) : null;
            }
        }
    }

    private static Map<String, Object> copyMap(Map<String, Object> source) {
        return source == null ? new LinkedHashMap<String, Object>() : new LinkedHashMap<String, Object>(source);
    }

    private static Long resolveExpiresAt(PeerSendRequest request, long nowEpochMs) {
        if (request.getExpiresAtEpochMs() != null) {
            long explicit = request.getExpiresAtEpochMs().longValue();
            if (explicit <= 0L) {
                throw new HarnessValidationException("expiresAtEpochMs must be a positive epoch timestamp");
            }
            return Long.valueOf(explicit);
        }
        if (request.getTtlMillis() != null) {
            long ttl = request.getTtlMillis().longValue();
            if (ttl <= 0L) {
                throw new HarnessValidationException("ttlMillis must be positive");
            }
            if (ttl > Long.MAX_VALUE - nowEpochMs) {
                throw new HarnessValidationException("ttlMillis overflows epoch timestamp");
            }
            return Long.valueOf(nowEpochMs + ttl);
        }
        return null;
    }

    private static int resolveLimit(int requested) {
        if (requested <= 0) {
            return PeerInboxQuery.DEFAULT_LIMIT;
        }
        return Math.min(requested, PeerInboxQuery.MAX_LIMIT);
    }

    public static String encodeCursor(long createdAtEpochMs, String messageId) {
        return createdAtEpochMs + ":" + messageId;
    }

    private static CursorToken parseCursor(String rawCursor) {
        String trimmed = HarnessSupport.trimToNull(rawCursor);
        if (trimmed == null) {
            return null;
        }
        int sep = trimmed.indexOf(':');
        if (sep <= 0 || sep >= trimmed.length() - 1) {
            throw new HarnessValidationException(ERROR_INVALID_CURSOR,
                    "malformed peer inbox cursor: expected '<epochMs>:<messageId>'");
        }
        long ts;
        try {
            ts = Long.parseLong(trimmed.substring(0, sep));
        } catch (NumberFormatException ex) {
            throw new HarnessValidationException(ERROR_INVALID_CURSOR,
                    "malformed peer inbox cursor timestamp");
        }
        if (ts < 0L) {
            throw new HarnessValidationException(ERROR_INVALID_CURSOR,
                    "peer inbox cursor timestamp must be non-negative");
        }
        String msgId = HarnessSupport.trimToNull(trimmed.substring(sep + 1));
        if (msgId == null) {
            throw new HarnessValidationException(ERROR_INVALID_CURSOR,
                    "malformed peer inbox cursor messageId");
        }
        return new CursorToken(ts, msgId);
    }

    private static final class CursorToken {
        private final long createdAtEpochMs;
        private final String messageId;

        private CursorToken(long createdAtEpochMs, String messageId) {
            this.createdAtEpochMs = createdAtEpochMs;
            this.messageId = messageId;
        }
    }
}

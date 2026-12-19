package io.github.lnyocly.ai4j.harness;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Focused JDBC event-stream query helpers for {@link JdbcHarnessTableOps} and
 * {@link JdbcHarnessStore}, including bounded reverse-tail event queries.
 */
final class JdbcHarnessEventQueryOps {

    private static final String EVENT_COLS =
            "tenant_id, harness_id, seq, event_id, entity_type, entity_id, event_type, "
                    + "expected_version, entity_version, writer_epoch, actor, idempotency_key, "
                    + "timestamp_epoch_ms, payload_json, schema_version";

    private static final String SQL_EVENT_LIST_SINCE =
            "SELECT " + EVENT_COLS + " FROM ai4j_harness_events "
                    + "WHERE tenant_id = ? AND harness_id = ? AND seq > ? "
                    + "ORDER BY seq ASC LIMIT ?";

    private static final String SQL_EVENT_LIST_LATEST =
            "SELECT " + EVENT_COLS + " FROM ai4j_harness_events "
                    + "WHERE tenant_id = ? AND harness_id = ? "
                    + "ORDER BY seq DESC LIMIT ?";

    private static final String SQL_EVENT_LIST_ALL =
            "SELECT " + EVENT_COLS + " FROM ai4j_harness_events "
                    + "WHERE tenant_id = ? AND harness_id = ? ORDER BY seq ASC";

    private JdbcHarnessEventQueryOps() {
    }

    static List<HarnessEventRecord> listEventsSince(Connection connection,
                                                    String tenantId,
                                                    String harnessId,
                                                    long afterSeq,
                                                    int limit) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(SQL_EVENT_LIST_SINCE)) {
            statement.setString(1, tenantId);
            statement.setString(2, harnessId);
            statement.setLong(3, afterSeq);
            statement.setInt(4, limit);
            try (ResultSet rs = statement.executeQuery()) {
                List<HarnessEventRecord> result = new ArrayList<HarnessEventRecord>();
                while (rs.next()) {
                    result.add(JdbcHarnessTableOps.readEventRow(rs));
                }
                return result;
            }
        }
    }

    /**
     * Queries the newest {@code limit} events ({@code ORDER BY seq DESC LIMIT ?}) and
     * reverses them to ascending sequence order so callers always receive the live tail.
     */
    static List<HarnessEventRecord> listLatestEvents(Connection connection,
                                                     String tenantId,
                                                     String harnessId,
                                                     int limit) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(SQL_EVENT_LIST_LATEST)) {
            statement.setString(1, tenantId);
            statement.setString(2, harnessId);
            statement.setInt(3, limit);
            try (ResultSet rs = statement.executeQuery()) {
                List<HarnessEventRecord> result = new ArrayList<HarnessEventRecord>();
                while (rs.next()) {
                    result.add(JdbcHarnessTableOps.readEventRow(rs));
                }
                Collections.reverse(result);
                return result;
            }
        }
    }

    static List<HarnessEventRecord> listAllEvents(Connection connection,
                                                  String tenantId,
                                                  String harnessId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(SQL_EVENT_LIST_ALL)) {
            statement.setString(1, tenantId);
            statement.setString(2, harnessId);
            try (ResultSet rs = statement.executeQuery()) {
                List<HarnessEventRecord> result = new ArrayList<HarnessEventRecord>();
                while (rs.next()) {
                    result.add(JdbcHarnessTableOps.readEventRow(rs));
                }
                return result;
            }
        }
    }
}

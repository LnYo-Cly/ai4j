package io.github.lnyocly.ai4j.harness.hub;

import org.junit.Assert;
import org.junit.Test;

/**
 * Verifies that both official Harness hub data-movement paths carry the
 * {@code ai4j_harness_events.schema_version} column: the H2/SQLite to PostgreSQL
 * migration table spec and the disaster-recovery H2 insert statement.
 */
public class HarnessEventSchemaVersionMigrationTest {

    @Test
    public void migrationAndDisasterRecoveryEventSqlCarrySchemaVersionColumn() {
        H2ToPostgresMigrationSql.TableSpec events = null;
        for (H2ToPostgresMigrationSql.TableSpec spec : H2ToPostgresMigrationSql.ALL_TABLES) {
            if ("ai4j_harness_events".equals(spec.tableName)) {
                events = spec;
            }
        }
        Assert.assertNotNull("ai4j_harness_events TableSpec missing", events);
        Assert.assertTrue("select must project schema_version: " + events.selectRowsByTenantSql,
                events.selectRowsByTenantSql.contains("payload_json, schema_version"));
        Assert.assertTrue("upsert must insert schema_version: " + events.pgUpsertSql,
                events.pgUpsertSql.contains("payload_json, schema_version)"));
        Assert.assertTrue("upsert must refresh schema_version on conflict: " + events.pgUpsertSql,
                events.pgUpsertSql.contains("schema_version = EXCLUDED.schema_version"));
        Assert.assertEquals("event columnTypes must match the 15 selected columns",
                15, events.columnTypes.length);
        Assert.assertEquals(H2ToPostgresMigrationSql.ColumnType.INT,
                events.columnTypes[events.columnTypes.length - 1]);
        Assert.assertEquals("migration upsert placeholders must match 15 columns",
                15, countChar(events.pgUpsertSql, '?'));

        String h2Insert = HarnessDisasterRecoverySql.H2_INSERT_BY_TABLE.get("ai4j_harness_events");
        Assert.assertNotNull(h2Insert);
        Assert.assertTrue("DR insert must carry schema_version: " + h2Insert,
                h2Insert.contains("payload_json, schema_version)"));
        Assert.assertEquals("DR insert placeholders must match 15 columns",
                15, countChar(h2Insert, '?'));
    }

    private static int countChar(String text, char target) {
        int count = 0;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == target) {
                count++;
            }
        }
        return count;
    }
}
package io.github.lnyocly.ai4j.vector.store.pgvector;

import io.github.lnyocly.ai4j.config.PgVectorConfig;
import io.github.lnyocly.ai4j.vector.store.FilterExpression;
import io.github.lnyocly.ai4j.vector.store.VectorRecord;
import io.github.lnyocly.ai4j.vector.store.VectorSearchRequest;
import io.github.lnyocly.ai4j.vector.store.VectorSearchResult;
import io.github.lnyocly.ai4j.vector.store.VectorUpsertRequest;
import org.junit.Assert;
import org.junit.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class PgVectorStoreUnitTest {

    @Test
    public void shouldUseCompositeDatasetIdConflictKeyAndCreateTableDdl() throws Exception {
        final List<String> capturedSql = new ArrayList<String>();
        final List<Map<Integer, Object>> batches = new ArrayList<Map<Integer, Object>>();
        PgVectorConfig config = new PgVectorConfig();
        config.setTableName("ai4j_vectors");

        PgVectorStore store = createStubStore(config, capturedSql, batches, Collections.<Map<String, Object>>emptyList());
        String ddl = store.createTableSql(1536);
        Assert.assertTrue(ddl.contains("primary key (dataset, id)"));
        Assert.assertTrue(ddl.contains("vector(1536)"));

        int a = store.upsert(VectorUpsertRequest.builder()
                .dataset("ds-a")
                .records(Collections.singletonList(VectorRecord.builder()
                        .id("chunk-0")
                        .vector(Arrays.asList(0.1f, 0.2f))
                        .content("from A")
                        .build()))
                .build());
        int b = store.upsert(VectorUpsertRequest.builder()
                .dataset("ds-b")
                .records(Collections.singletonList(VectorRecord.builder()
                        .id("chunk-0")
                        .vector(Arrays.asList(0.3f, 0.4f))
                        .content("from B")
                        .build()))
                .build());

        Assert.assertEquals(1, a);
        Assert.assertEquals(1, b);
        Assert.assertEquals(2, capturedSql.size());
        Assert.assertTrue("Must use composite conflict target (dataset, id)",
                capturedSql.get(0).contains("on conflict (dataset, id) do update set"));
        Assert.assertFalse("Must not use single-column conflict target (id)",
                capturedSql.get(0).contains("on conflict (id)"));
        Assert.assertEquals("ds-a", batches.get(0).get(Integer.valueOf(2)));
        Assert.assertEquals("ds-b", batches.get(1).get(Integer.valueOf(2)));
    }

    @Test
    public void shouldConvertDistanceByOperatorAndSupportJsonbArrayEquality() throws Exception {
        Assert.assertEquals(0.9f, PgVectorStore.toSimilarityScore("<=>", 0.1f), 0.0001f);
        Assert.assertEquals(0.5f, PgVectorStore.toSimilarityScore("<->", 1.0f), 0.0001f);
        Assert.assertTrue("L2 closer vector must score higher than farther vector",
                PgVectorStore.toSimilarityScore("<->", 0.2f) > PgVectorStore.toSimilarityScore("<->", 2.0f));
        Assert.assertEquals(0.85f, PgVectorStore.toSimilarityScore("<#>", -0.85f), 0.0001f);

        final List<String> capturedSql = new ArrayList<String>();
        final List<Map<Integer, Object>> boundParams = new ArrayList<Map<Integer, Object>>();
        Map<String, Object> row = new LinkedHashMap<String, Object>();
        row.put("id", "chunk-1");
        row.put("content", "restricted policy");
        row.put("metadata_json", "{\"allowedRoles\":[\"admin\",\"hr\"]}");
        row.put("distance", Float.valueOf(-0.88f));

        PgVectorConfig config = new PgVectorConfig();
        config.setDistanceOperator("<#>");
        PgVectorStore store = createStubStore(config, capturedSql, boundParams, Collections.singletonList(row));

        List<VectorSearchResult> results = store.search(VectorSearchRequest.builder()
                .dataset("corp")
                .vector(Arrays.asList(1.0f, 0.0f))
                .topK(5)
                .filterExpression(FilterExpression.eq("allowedRoles", "admin"))
                .build());

        Assert.assertEquals(1, results.size());
        Assert.assertEquals(0.88f, results.get(0).getScore(), 0.0001f);
        String sql = capturedSql.get(0);
        Assert.assertTrue("Scalar EQ filter must also match JSONB array membership",
                sql.contains("jsonb_typeof(metadata -> 'allowedRoles') = 'array'"));
        Assert.assertTrue(sql.contains("@> cast(? as jsonb)"));
        Map<Integer, Object> params = boundParams.get(0);
        Assert.assertEquals("admin", params.get(Integer.valueOf(3)));
        Assert.assertEquals("[\"admin\"]", params.get(Integer.valueOf(4)));
    }

    private static PgVectorStore createStubStore(PgVectorConfig config,
                                                 final List<String> capturedSql,
                                                 final List<Map<Integer, Object>> capturedParams,
                                                 final List<Map<String, Object>> queryRows) {
        return new PgVectorStore(config) {
            @Override
            protected Connection connection() {
                return (Connection) Proxy.newProxyInstance(
                        Connection.class.getClassLoader(),
                        new Class<?>[]{Connection.class},
                        new InvocationHandler() {
                            @Override
                            public Object invoke(Object proxy, Method method, Object[] args) {
                                String name = method.getName();
                                if ("prepareStatement".equals(name)) {
                                    capturedSql.add((String) args[0]);
                                    return createPreparedStatement(capturedParams, queryRows);
                                }
                                if ("close".equals(name)) {
                                    return null;
                                }
                                return defaultReturn(method.getReturnType());
                            }
                        });
            }
        };
    }

    private static PreparedStatement createPreparedStatement(final List<Map<Integer, Object>> capturedParams,
                                                             final List<Map<String, Object>> queryRows) {
        final Map<Integer, Object> currentParams = new LinkedHashMap<Integer, Object>();
        return (PreparedStatement) Proxy.newProxyInstance(
                PreparedStatement.class.getClassLoader(),
                new Class<?>[]{PreparedStatement.class},
                new InvocationHandler() {
                    int batchCount = 0;

                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        String name = method.getName();
                        if ("setString".equals(name) || "setObject".equals(name)) {
                            currentParams.put((Integer) args[0], args[1]);
                            return null;
                        }
                        if ("setNull".equals(name)) {
                            currentParams.put((Integer) args[0], null);
                            return null;
                        }
                        if ("addBatch".equals(name)) {
                            capturedParams.add(new LinkedHashMap<Integer, Object>(currentParams));
                            currentParams.clear();
                            batchCount++;
                            return null;
                        }
                        if ("executeBatch".equals(name)) {
                            int[] res = new int[batchCount];
                            Arrays.fill(res, 1);
                            return res;
                        }
                        if ("executeQuery".equals(name)) {
                            capturedParams.add(new LinkedHashMap<Integer, Object>(currentParams));
                            return createResultSet(queryRows);
                        }
                        if ("executeUpdate".equals(name)) {
                            capturedParams.add(new LinkedHashMap<Integer, Object>(currentParams));
                            return Integer.valueOf(1);
                        }
                        if ("close".equals(name)) {
                            return null;
                        }
                        return defaultReturn(method.getReturnType());
                    }
                });
    }

    private static ResultSet createResultSet(final List<Map<String, Object>> rows) {
        return (ResultSet) Proxy.newProxyInstance(
                ResultSet.class.getClassLoader(),
                new Class<?>[]{ResultSet.class},
                new InvocationHandler() {
                    int cursor = -1;

                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        String name = method.getName();
                        if ("next".equals(name)) {
                            cursor++;
                            return Boolean.valueOf(cursor < rows.size());
                        }
                        if ("getString".equals(name)) {
                            Object val = rows.get(cursor).get(String.valueOf(args[0]));
                            return val == null ? null : String.valueOf(val);
                        }
                        if ("getFloat".equals(name)) {
                            Object val = rows.get(cursor).get(String.valueOf(args[0]));
                            return val instanceof Number ? Float.valueOf(((Number) val).floatValue()) : Float.valueOf(0f);
                        }
                        if ("close".equals(name)) {
                            return null;
                        }
                        return defaultReturn(method.getReturnType());
                    }
                });
    }

    private static Object defaultReturn(Class<?> type) {
        if (type == boolean.class) {
            return Boolean.FALSE;
        }
        if (type == int.class) {
            return Integer.valueOf(0);
        }
        if (type == long.class) {
            return Long.valueOf(0L);
        }
        if (type == float.class) {
            return Float.valueOf(0f);
        }
        return null;
    }
}

package io.github.lnyocly.ai4j.vector.store.pgvector;

import com.fasterxml.jackson.core.type.TypeReference;
import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.config.PgVectorConfig;
import io.github.lnyocly.ai4j.constant.Constants;
import io.github.lnyocly.ai4j.service.Configuration;
import io.github.lnyocly.ai4j.vector.store.FilterEvaluator;
import io.github.lnyocly.ai4j.vector.store.VectorDeleteRequest;
import io.github.lnyocly.ai4j.vector.store.VectorExistsRequest;
import io.github.lnyocly.ai4j.vector.store.VectorRecord;
import io.github.lnyocly.ai4j.vector.store.VectorSearchRequest;
import io.github.lnyocly.ai4j.vector.store.VectorSearchResult;
import io.github.lnyocly.ai4j.vector.store.VectorStore;
import io.github.lnyocly.ai4j.vector.store.VectorStoreCapabilities;
import io.github.lnyocly.ai4j.vector.store.VectorUpsertRequest;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class PgVectorStore implements VectorStore {

    private static final String[] DISTANCE_OPERATORS = {"<->", "<=>", "<#>", "<+>", "<~>", "<%>"};

    private final PgVectorConfig config;

    public PgVectorStore(Configuration configuration) {
        this(configuration == null ? null : configuration.getPgVectorConfig());
    }

    public PgVectorStore(PgVectorConfig config) {
        if (config == null) {
            throw new IllegalArgumentException("pgVectorConfig is required");
        }
        this.config = config;
    }

    @Override
    public int upsert(VectorUpsertRequest request) throws Exception {
        String dataset = requiredDataset(request == null ? null : request.getDataset());
        List<VectorRecord> records = request == null || request.getRecords() == null
                ? Collections.<VectorRecord>emptyList()
                : request.getRecords();
        if (records.isEmpty()) {
            return 0;
        }

        String sql = "insert into " + identifier(config.getTableName()) + " (" +
                identifier(config.getIdColumn()) + ", " +
                identifier(config.getDatasetColumn()) + ", " +
                identifier(config.getContentColumn()) + ", " +
                identifier(config.getMetadataColumn()) + ", " +
                identifier(config.getVectorColumn()) +
                ") values (?, ?, ?, cast(? as jsonb), cast(? as vector)) " +
                "on conflict (" + identifier(config.getDatasetColumn()) + ", " + identifier(config.getIdColumn()) + ") do update set " +
                identifier(config.getContentColumn()) + " = excluded." + identifier(config.getContentColumn()) + ", " +
                identifier(config.getMetadataColumn()) + " = excluded." + identifier(config.getMetadataColumn()) + ", " +
                identifier(config.getVectorColumn()) + " = excluded." + identifier(config.getVectorColumn());

        int total = 0;
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            int index = 0;
            for (VectorRecord record : records) {
                if (record == null || record.getVector() == null || record.getVector().isEmpty()) {
                    index++;
                    continue;
                }
                statement.setString(1, resolveId(record.getId(), index));
                statement.setString(2, dataset);
                statement.setString(3, record.getContent());
                String metadataJson = metadataJson(record);
                if (metadataJson == null) {
                    statement.setNull(4, Types.VARCHAR);
                } else {
                    statement.setString(4, metadataJson);
                }
                statement.setString(5, vectorLiteral(record.getVector()));
                statement.addBatch();
                index++;
            }
            int[] results = statement.executeBatch();
            for (int value : results) {
                total += value < 0 ? 1 : value;
            }
        }
        return total;
    }

    @Override
    public List<VectorSearchResult> search(VectorSearchRequest request) throws Exception {
        String dataset = requiredDataset(request == null ? null : request.getDataset());
        if (request == null || request.getVector() == null || request.getVector().isEmpty()) {
            return Collections.emptyList();
        }

        int topK = request.getTopK() == null || request.getTopK() <= 0 ? 10 : request.getTopK().intValue();
        boolean needPostFilter = FilterEvaluator.requiresPostFilter(request.getFilterExpression(), request.getFilter());
        int fetchTopK = needPostFilter ? FilterEvaluator.oversampledTopK(topK) : topK;
        Map<String, Object> pushdownFilter = FilterEvaluator.mergePushdownFilters(request.getFilterExpression(), request.getFilter());

        String operator = distanceOperator();
        StringBuilder sql = new StringBuilder();
        sql.append("select ")
                .append(identifier(config.getIdColumn())).append(", ")
                .append(identifier(config.getContentColumn())).append(", ")
                .append(identifier(config.getMetadataColumn())).append("::text as metadata_json, ")
                .append(identifier(config.getVectorColumn())).append(" ").append(operator).append(" cast(? as vector) as distance ")
                .append("from ").append(identifier(config.getTableName()))
                .append(" where ").append(identifier(config.getDatasetColumn())).append(" = ?");

        List<Object> parameters = new ArrayList<Object>();
        parameters.add(vectorLiteral(request.getVector()));
        parameters.add(dataset);
        appendMetadataFilters(sql, parameters, pushdownFilter);
        sql.append(" order by ").append(identifier(config.getVectorColumn()))
                .append(" ").append(operator).append(" cast(? as vector)")
                .append(" limit ?");
        parameters.add(vectorLiteral(request.getVector()));
        parameters.add(Integer.valueOf(fetchTopK));

        List<VectorSearchResult> results = new ArrayList<VectorSearchResult>();
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement(sql.toString())) {
            bindParameters(statement, parameters);
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    String metadataJson = resultSet.getString("metadata_json");
                    Map<String, Object> metadata = parseMetadata(metadataJson);
                    results.add(VectorSearchResult.builder()
                            .id(resultSet.getString(identifier(config.getIdColumn())))
                            .content(firstNonBlank(
                                    resultSet.getString(identifier(config.getContentColumn())),
                                    stringValue(metadata.get(Constants.METADATA_KEY))))
                            .metadata(metadata)
                            .score(toSimilarityScore(operator, resultSet.getFloat("distance")))
                            .build());
                }
            }
        }
        if (needPostFilter) {
            return FilterEvaluator.postFilter(results, request.getFilterExpression(), request.getFilter(), topK);
        }
        return results;
    }

    @Override
    public boolean exists(VectorExistsRequest request) throws Exception {
        String dataset = requiredDataset(request == null ? null : request.getDataset());
        if (request == null || request.getFilter() == null || request.getFilter().isEmpty()) {
            return false;
        }

        StringBuilder sql = new StringBuilder();
        sql.append("select 1 from ").append(identifier(config.getTableName()))
                .append(" where ").append(identifier(config.getDatasetColumn())).append(" = ?");
        List<Object> parameters = new ArrayList<Object>();
        parameters.add(dataset);
        appendMetadataFilters(sql, parameters, request.getFilter());
        sql.append(" limit 1");

        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement(sql.toString())) {
            bindParameters(statement, parameters);
            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next();
            }
        }
    }

    @Override
    public boolean delete(VectorDeleteRequest request) throws Exception {
        String dataset = requiredDataset(request == null ? null : request.getDataset());
        if (request == null) {
            return false;
        }

        StringBuilder sql = new StringBuilder();
        sql.append("delete from ").append(identifier(config.getTableName()))
                .append(" where ").append(identifier(config.getDatasetColumn())).append(" = ?");
        List<Object> parameters = new ArrayList<Object>();
        parameters.add(dataset);

        FilterEvaluator.requireFlatDeleteSupported("PgVectorStore", request);
        Map<String, Object> pushdownFilter = FilterEvaluator.mergePushdownFilters(request.getFilterExpression(), request.getFilter());
        if (request.getIds() != null && !request.getIds().isEmpty()) {
            sql.append(" and ").append(identifier(config.getIdColumn())).append(" in (");
            for (int i = 0; i < request.getIds().size(); i++) {
                if (i > 0) {
                    sql.append(", ");
                }
                sql.append("?");
                parameters.add(request.getIds().get(i));
            }
            sql.append(")");
        } else if (pushdownFilter != null && !pushdownFilter.isEmpty()) {
            appendMetadataFilters(sql, parameters, pushdownFilter);
        } else if (!request.isDeleteAll()) {
            return false;
        }

        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement(sql.toString())) {
            bindParameters(statement, parameters);
            statement.executeUpdate();
            return true;
        }
    }

    @Override
    public VectorStoreCapabilities capabilities() {
        return VectorStoreCapabilities.builder()
                .dataset(true)
                .metadataFilter(true)
                .metadataLookup(true)
                .deleteByFilter(true)
                .returnStoredVector(false)
                .build();
    }

    /**
     * Generates a recommended DDL statement for creating the backing pgvector table
     * with composite primary key {@code (dataset, id)} so multiple datasets can safely
     * coexist without cross-dataset overwrites.
     */
    public String createTableSql(int vectorDimensions) {
        if (vectorDimensions <= 0) {
            throw new IllegalArgumentException("vectorDimensions must be positive");
        }
        String dsCol = identifier(config.getDatasetColumn());
        String idCol = identifier(config.getIdColumn());
        return "create table if not exists " + identifier(config.getTableName()) + " ("
                + idCol + " text not null, "
                + dsCol + " text not null, "
                + identifier(config.getContentColumn()) + " text, "
                + identifier(config.getMetadataColumn()) + " jsonb, "
                + identifier(config.getVectorColumn()) + " vector(" + vectorDimensions + "), "
                + "primary key (" + dsCol + ", " + idCol + "))";
    }

    static float toSimilarityScore(String operator, float distance) {
        if ("<#>".equals(operator)) {
            return -distance;
        }
        if ("<->".equals(operator) || "<+>".equals(operator) || "<~>".equals(operator)) {
            return 1.0f / (1.0f + Math.max(0.0f, distance));
        }
        return 1.0f - distance;
    }

    private void appendMetadataFilters(StringBuilder sql, List<Object> parameters, Map<String, Object> filter) {
        if (filter == null || filter.isEmpty()) {
            return;
        }
        String metaCol = identifier(config.getMetadataColumn());
        for (Map.Entry<String, Object> entry : filter.entrySet()) {
            if (entry == null || safeMetadataKey(entry.getKey()) == null || entry.getValue() == null) {
                continue;
            }
            String key = safeMetadataKey(entry.getKey());
            Object value = entry.getValue();
            if (value instanceof Iterable) {
                List<Object> values = new ArrayList<Object>();
                for (Object item : (Iterable<?>) value) {
                    if (item != null) {
                        values.add(item);
                    }
                }
                if (values.isEmpty()) {
                    continue;
                }
                sql.append(" and (").append(metaCol).append(" ->> '").append(key).append("' in (");
                for (int i = 0; i < values.size(); i++) {
                    if (i > 0) {
                        sql.append(", ");
                    }
                    sql.append("?");
                    parameters.add(String.valueOf(values.get(i)));
                }
                sql.append(") or (jsonb_typeof(").append(metaCol).append(" -> '").append(key)
                        .append("') = 'array' and exists (select 1 from jsonb_array_elements_text(")
                        .append(metaCol).append(" -> '").append(key).append("') as elem where elem in (");
                for (int i = 0; i < values.size(); i++) {
                    if (i > 0) {
                        sql.append(", ");
                    }
                    sql.append("?");
                    parameters.add(String.valueOf(values.get(i)));
                }
                sql.append("))))");
            } else {
                sql.append(" and (").append(metaCol).append(" ->> '").append(key).append("' = ?")
                        .append(" or (jsonb_typeof(").append(metaCol).append(" -> '").append(key)
                        .append("') = 'array' and (").append(metaCol).append(" -> '").append(key)
                        .append("') @> cast(? as jsonb)))");
                parameters.add(String.valueOf(value));
                parameters.add(JsonCodec.toJson(Collections.singletonList(value)));
            }
        }
    }

    protected Connection connection() throws Exception {
        if (trimToNull(config.getUsername()) == null) {
            return DriverManager.getConnection(config.getJdbcUrl());
        }
        return DriverManager.getConnection(config.getJdbcUrl(), config.getUsername(), config.getPassword());
    }

    private void bindParameters(PreparedStatement statement, List<Object> parameters) throws Exception {
        for (int i = 0; i < parameters.size(); i++) {
            Object value = parameters.get(i);
            if (value == null) {
                statement.setNull(i + 1, Types.VARCHAR);
            } else {
                statement.setObject(i + 1, value);
            }
        }
    }

    private String metadataJson(VectorRecord record) {
        Map<String, Object> metadata = new LinkedHashMap<String, Object>();
        if (record.getMetadata() != null) {
            metadata.putAll(record.getMetadata());
        }
        if (trimToNull(record.getContent()) != null && !metadata.containsKey(Constants.METADATA_KEY)) {
            metadata.put(Constants.METADATA_KEY, record.getContent().trim());
        }
        return metadata.isEmpty() ? null : JsonCodec.toJson(metadata);
    }

    private Map<String, Object> parseMetadata(String metadataJson) {
        if (metadataJson == null || metadataJson.trim().isEmpty()) {
            return Collections.emptyMap();
        }
        return JsonCodec.fromJson(metadataJson, new TypeReference<LinkedHashMap<String, Object>>() {
        });
    }

    private String vectorLiteral(List<Float> vector) {
        StringBuilder builder = new StringBuilder();
        builder.append("[");
        for (int i = 0; i < vector.size(); i++) {
            if (i > 0) {
                builder.append(", ");
            }
            builder.append(vector.get(i));
        }
        builder.append("]");
        return builder.toString();
    }

    private String distanceOperator() {
        String operator = trimToNull(config.getDistanceOperator());
        if (operator == null) {
            return "<=>";
        }
        for (String allowed : DISTANCE_OPERATORS) {
            if (allowed.equals(operator)) {
                return operator;
            }
        }
        throw new IllegalArgumentException("Invalid distance operator: " + operator);
    }

    private String safeMetadataKey(String key) {
        String value = trimToNull(key);
        if (value == null) {
            return null;
        }
        if (!value.matches("[A-Za-z_][A-Za-z0-9_]*")) {
            throw new IllegalArgumentException("Invalid metadata key: " + key);
        }
        return value;
    }

    private String identifier(String identifier) {
        String value = trimToNull(identifier);
        if (value == null || !value.matches("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)?")) {
            throw new IllegalArgumentException("Invalid sql identifier: " + identifier);
        }
        return value;
    }

    private String requiredDataset(String dataset) {
        String value = trimToNull(dataset);
        if (value == null) {
            throw new IllegalArgumentException("dataset is required");
        }
        return value;
    }

    private String resolveId(String id, int index) {
        String value = trimToNull(id);
        return value == null ? "id_" + index : value;
    }

    private String firstNonBlank(String... values) {
        if (values == null) {
            return null;
        }
        for (String value : values) {
            if (value != null && !value.trim().isEmpty()) {
                return value.trim();
            }
        }
        return null;
    }

    private String stringValue(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}

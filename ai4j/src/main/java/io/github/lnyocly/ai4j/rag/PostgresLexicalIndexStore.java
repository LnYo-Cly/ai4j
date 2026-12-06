package io.github.lnyocly.ai4j.rag;

import com.fasterxml.jackson.core.type.TypeReference;
import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.config.PgVectorConfig;
import io.github.lnyocly.ai4j.vector.store.FilterEvaluator;
import io.github.lnyocly.ai4j.vector.store.FilterExpression;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * PostgreSQL-backed {@link LexicalIndexStore} using native {@code to_tsvector('simple', content)},
 * {@code plainto_tsquery('simple', ?)}, {@code ts_rank_cd}, strict {@code dataset}/{@code document_id}
 * columns, JSONB equality push-down ({@code metadata @> cast(? as jsonb)}), and fail-closed
 * {@link FilterEvaluator} evaluation for expressive {@link FilterExpression} trees.
 */
public class PostgresLexicalIndexStore implements LexicalIndexStore {

    public static final String TABLE_NAME = "ai4j_lexical_chunks";

    public static final String SQL_CREATE_TABLE =
            "create table if not exists ai4j_lexical_chunks ("
            + "dataset text not null, "
            + "id text not null, "
            + "document_id text, "
            + "parent_chunk_id text, "
            + "chunk_role text, "
            + "content text not null, "
            + "display_content text, "
            + "chunk_index integer, "
            + "page_number integer, "
            + "page_end integer, "
            + "section_title text, "
            + "char_start integer, "
            + "char_end integer, "
            + "metadata jsonb not null default '{}'::jsonb, "
            + "chunk_json jsonb, "
            + "primary key (dataset, id)"
            + ")";

    public static final String SQL_CREATE_FTS_INDEX =
            "create index if not exists idx_ai4j_lexical_chunks_fts "
            + "on ai4j_lexical_chunks using gin (to_tsvector('simple', content))";

    public static final String SQL_CREATE_METADATA_INDEX =
            "create index if not exists idx_ai4j_lexical_chunks_metadata "
            + "on ai4j_lexical_chunks using gin (metadata)";

    private static final String SQL_UPSERT =
            "insert into ai4j_lexical_chunks "
            + "(dataset, id, document_id, parent_chunk_id, chunk_role, content, display_content, "
            + "chunk_index, page_number, page_end, section_title, char_start, char_end, metadata, chunk_json) "
            + "values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, cast(? as jsonb), cast(? as jsonb)) "
            + "on conflict (dataset, id) do update set "
            + "document_id = excluded.document_id, "
            + "parent_chunk_id = excluded.parent_chunk_id, "
            + "chunk_role = excluded.chunk_role, "
            + "content = excluded.content, "
            + "display_content = excluded.display_content, "
            + "chunk_index = excluded.chunk_index, "
            + "page_number = excluded.page_number, "
            + "page_end = excluded.page_end, "
            + "section_title = excluded.section_title, "
            + "char_start = excluded.char_start, "
            + "char_end = excluded.char_end, "
            + "metadata = excluded.metadata, "
            + "chunk_json = excluded.chunk_json";

    private static final String SQL_DELETE_BY_DOCUMENT =
            "delete from ai4j_lexical_chunks where dataset = ? and document_id = ?";

    private static final String SQL_DELETE_BY_ID =
            "delete from ai4j_lexical_chunks where dataset = ? and id = ?";

    private static final String SQL_DELETE_DATASET =
            "delete from ai4j_lexical_chunks where dataset = ?";

    private static final String SQL_SEARCH =
            "select id, document_id, parent_chunk_id, chunk_role, content, display_content, "
            + "chunk_index, page_number, page_end, section_title, char_start, char_end, "
            + "metadata::text as metadata_json, chunk_json::text as chunk_payload, "
            + "ts_rank_cd(to_tsvector('simple', content), plainto_tsquery('simple', ?)) as rank_score "
            + "from ai4j_lexical_chunks "
            + "where dataset = ? "
            + "and to_tsvector('simple', content) @@ plainto_tsquery('simple', ?) "
            + "and (? = '{}' or metadata @> cast(? as jsonb)) "
            + "order by rank_score desc, id asc "
            + "limit ?";

    private static final TypeReference<LinkedHashMap<String, Object>> MAP_TYPE =
            new TypeReference<LinkedHashMap<String, Object>>() {
            };

    public interface ConnectionSupplier {
        Connection get() throws Exception;
    }

    private final ConnectionSupplier connectionSupplier;

    public PostgresLexicalIndexStore(final DataSource dataSource) {
        if (dataSource == null) {
            throw new IllegalArgumentException("dataSource is required");
        }
        this.connectionSupplier = new ConnectionSupplier() {
            @Override
            public Connection get() throws Exception {
                return dataSource.getConnection();
            }
        };
    }

    public PostgresLexicalIndexStore(ConnectionSupplier connectionSupplier) {
        if (connectionSupplier == null) {
            throw new IllegalArgumentException("connectionSupplier is required");
        }
        this.connectionSupplier = connectionSupplier;
    }

    public PostgresLexicalIndexStore(final PgVectorConfig config) {
        if (config == null) {
            throw new IllegalArgumentException("pgVectorConfig is required");
        }
        this.connectionSupplier = new ConnectionSupplier() {
            @Override
            public Connection get() throws Exception {
                if (isBlank(config.getUsername())) {
                    return DriverManager.getConnection(config.getJdbcUrl());
                }
                return DriverManager.getConnection(config.getJdbcUrl(), config.getUsername(), config.getPassword());
            }
        };
    }

    public void ensureSchema() throws Exception {
        try (Connection connection = connectionSupplier.get()) {
            try (PreparedStatement createTable = connection.prepareStatement(SQL_CREATE_TABLE)) {
                createTable.execute();
            }
            try (PreparedStatement createFts = connection.prepareStatement(SQL_CREATE_FTS_INDEX)) {
                createFts.execute();
            }
            try (PreparedStatement createMeta = connection.prepareStatement(SQL_CREATE_METADATA_INDEX)) {
                createMeta.execute();
            }
        }
    }

    @Override
    public int upsert(String dataset, List<RagChunk> chunks) throws Exception {
        String safeDataset = requiredDataset(dataset);
        if (chunks == null || chunks.isEmpty()) {
            return 0;
        }
        int total = 0;
        try (Connection connection = connectionSupplier.get();
             PreparedStatement statement = connection.prepareStatement(SQL_UPSERT)) {
            int queued = 0;
            for (RagChunk chunk : chunks) {
                if (chunk == null || isBlank(chunk.getContent())) {
                    continue;
                }
                String chunkId = resolveChunkId(chunk);
                Map<String, Object> metadata = RagHitSupport.effectiveMetadata(chunk, safeDataset);
                statement.setString(1, safeDataset);
                statement.setString(2, chunkId);
                setNullableString(statement, 3, chunk.getDocumentId());
                setNullableString(statement, 4, chunk.getParentChunkId());
                setNullableString(statement, 5, chunk.getChunkRole() == null ? null : chunk.getChunkRole().name());
                statement.setString(6, chunk.getContent());
                setNullableString(statement, 7, chunk.getDisplayContent());
                setNullableInt(statement, 8, chunk.getChunkIndex());
                setNullableInt(statement, 9, chunk.getPageNumber());
                setNullableInt(statement, 10, chunk.getPageEnd());
                setNullableString(statement, 11, chunk.getSectionTitle());
                setNullableInt(statement, 12, chunk.getCharStart());
                setNullableInt(statement, 13, chunk.getCharEnd());
                statement.setString(14, JsonCodec.toJson(metadata));
                statement.setString(15, JsonCodec.toJson(chunk.toBuilder().chunkId(chunkId).metadata(metadata).build()));
                statement.addBatch();
                queued++;
            }
            if (queued == 0) {
                return 0;
            }
            int[] results = statement.executeBatch();
            for (int value : results) {
                total += value < 0 ? 1 : value;
            }
        }
        return total;
    }

    @Override
    public boolean deleteByDocument(String dataset, String documentId) throws Exception {
        String safeDataset = requiredDataset(dataset);
        if (isBlank(documentId)) {
            return false;
        }
        try (Connection connection = connectionSupplier.get();
             PreparedStatement statement = connection.prepareStatement(SQL_DELETE_BY_DOCUMENT)) {
            statement.setString(1, safeDataset);
            statement.setString(2, documentId.trim());
            return statement.executeUpdate() > 0;
        }
    }

    @Override
    public boolean deleteByIds(String dataset, List<String> chunkIds) throws Exception {
        String safeDataset = requiredDataset(dataset);
        if (chunkIds == null || chunkIds.isEmpty()) {
            return false;
        }
        try (Connection connection = connectionSupplier.get();
             PreparedStatement statement = connection.prepareStatement(SQL_DELETE_BY_ID)) {
            int queued = 0;
            for (String chunkId : chunkIds) {
                if (isBlank(chunkId)) {
                    continue;
                }
                statement.setString(1, safeDataset);
                statement.setString(2, chunkId.trim());
                statement.addBatch();
                queued++;
            }
            if (queued == 0) {
                return false;
            }
            int[] results = statement.executeBatch();
            for (int value : results) {
                if (value > 0 || value == PreparedStatement.SUCCESS_NO_INFO) {
                    return true;
                }
            }
            return false;
        }
    }

    @Override
    public boolean deleteDataset(String dataset) throws Exception {
        String safeDataset = requiredDataset(dataset);
        try (Connection connection = connectionSupplier.get();
             PreparedStatement statement = connection.prepareStatement(SQL_DELETE_DATASET)) {
            statement.setString(1, safeDataset);
            return statement.executeUpdate() > 0;
        }
    }

    @Override
    public List<RagHit> search(RagQuery query) throws Exception {
        if (query == null || isBlank(query.getQuery())) {
            return Collections.emptyList();
        }
        String safeDataset = requiredDataset(query.getDataset());
        String queryText = query.getQuery().trim();
        int topK = query.getTopK() == null || query.getTopK() <= 0 ? 10 : query.getTopK().intValue();

        Map<String, Object> scalarPushdown = extractScalarPushdown(query.getFilterExpression(), query.getFilter());
        boolean hasCollectionExactFilter = hasCollectionValue(query.getFilter());
        boolean needPostFilter = hasCollectionExactFilter
                || FilterEvaluator.requiresPostFilter(query.getFilterExpression(), query.getFilter());
        int fetchTopK = needPostFilter ? FilterEvaluator.oversampledTopK(topK) : topK;
        String pushdownJson = scalarPushdown.isEmpty() ? "{}" : JsonCodec.toJson(scalarPushdown);
        FilterExpression combinedFilter = needPostFilter
                ? FilterExpression.combine(query.getFilterExpression(), query.getFilter())
                : null;
        Float minLexicalScore = query.getMinLexicalScore();

        List<RagHit> hits = new ArrayList<RagHit>();
        try (Connection connection = connectionSupplier.get();
             PreparedStatement statement = connection.prepareStatement(SQL_SEARCH)) {
            statement.setString(1, queryText);
            statement.setString(2, safeDataset);
            statement.setString(3, queryText);
            statement.setString(4, pushdownJson);
            statement.setString(5, pushdownJson);
            statement.setInt(6, fetchTopK);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    float score = rs.getFloat("rank_score");
                    if (minLexicalScore != null && score < minLexicalScore.floatValue()) {
                        continue;
                    }
                    RagHit hit = readHit(rs, Float.valueOf(score));
                    if (hit == null) {
                        continue;
                    }
                    if (needPostFilter && !FilterEvaluator.matches(RagHitSupport.effectiveMetadata(hit), combinedFilter)) {
                        continue;
                    }
                    hits.add(hit);
                    if (hits.size() >= topK) {
                        break;
                    }
                }
            }
        }
        return RagHitSupport.prepareRetrievedHits(hits, "bm25");
    }

    private RagHit readHit(ResultSet rs, Float score) throws Exception {
        String chunkPayload = rs.getString("chunk_payload");
        String metadataJson = rs.getString("metadata_json");
        Map<String, Object> metadata = isBlank(metadataJson)
                ? Collections.<String, Object>emptyMap()
                : JsonCodec.fromJson(metadataJson, MAP_TYPE);

        RagChunk chunk = null;
        if (!isBlank(chunkPayload)) {
            try {
                chunk = JsonCodec.fromJson(chunkPayload, RagChunk.class);
            } catch (Exception ignore) {
                chunk = null;
            }
        }
        if (chunk == null) {
            chunk = RagChunk.builder()
                    .chunkId(rs.getString("id"))
                    .documentId(rs.getString("document_id"))
                    .parentChunkId(rs.getString("parent_chunk_id"))
                    .chunkRole(RagHitSupport.parseChunkRole(rs.getString("chunk_role")))
                    .content(rs.getString("content"))
                    .displayContent(rs.getString("display_content"))
                    .chunkIndex(nullableInt(rs, "chunk_index"))
                    .pageNumber(nullableInt(rs, "page_number"))
                    .pageEnd(nullableInt(rs, "page_end"))
                    .sectionTitle(rs.getString("section_title"))
                    .charStart(nullableInt(rs, "char_start"))
                    .charEnd(nullableInt(rs, "char_end"))
                    .metadata(metadata)
                    .build();
        } else {
            RagChunk.RagChunkBuilder builder = chunk.toBuilder();
            if (isBlank(chunk.getChunkId())) {
                builder.chunkId(rs.getString("id"));
            }
            if (isBlank(chunk.getContent())) {
                builder.content(rs.getString("content"));
            }
            if ((chunk.getMetadata() == null || chunk.getMetadata().isEmpty()) && !metadata.isEmpty()) {
                builder.metadata(metadata);
            }
            chunk = builder.build();
        }
        return RagHitSupport.fromChunk(chunk, score);
    }

    private Map<String, Object> extractScalarPushdown(FilterExpression expression, Map<String, Object> exactFilters) {
        Map<String, Object> merged = FilterEvaluator.mergePushdownFilters(expression, exactFilters);
        if (merged == null || merged.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, Object> scalars = new LinkedHashMap<String, Object>();
        for (Map.Entry<String, Object> entry : merged.entrySet()) {
            if (entry == null || isBlank(entry.getKey()) || entry.getValue() == null) {
                continue;
            }
            Object val = entry.getValue();
            if (val instanceof Collection || val instanceof Object[]) {
                continue;
            }
            scalars.put(entry.getKey().trim(), val);
        }
        return scalars;
    }

    private boolean hasCollectionValue(Map<String, Object> filter) {
        if (filter == null || filter.isEmpty()) {
            return false;
        }
        for (Object value : filter.values()) {
            if (value instanceof Collection || value instanceof Object[]) {
                return true;
            }
        }
        return false;
    }

    private void setNullableString(PreparedStatement statement, int index, String value) throws Exception {
        if (value == null) {
            statement.setNull(index, Types.VARCHAR);
        } else {
            statement.setString(index, value);
        }
    }

    private void setNullableInt(PreparedStatement statement, int index, Integer value) throws Exception {
        if (value == null) {
            statement.setNull(index, Types.INTEGER);
        } else {
            statement.setInt(index, value.intValue());
        }
    }

    private Integer nullableInt(ResultSet rs, String column) throws Exception {
        int value = rs.getInt(column);
        return rs.wasNull() ? null : Integer.valueOf(value);
    }

    private String resolveChunkId(RagChunk chunk) {
        if (!isBlank(chunk.getChunkId())) {
            return chunk.getChunkId().trim();
        }
        if (!isBlank(chunk.getDocumentId()) && chunk.getChunkIndex() != null) {
            return chunk.getDocumentId().trim() + "#" + chunk.getChunkIndex();
        }
        return UUID.randomUUID().toString();
    }

    private String requiredDataset(String dataset) {
        if (isBlank(dataset)) {
            throw new IllegalArgumentException("dataset is required");
        }
        return dataset.trim();
    }

    private boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}

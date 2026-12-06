package io.github.lnyocly.ai4j.vector.store.redis;

import io.github.lnyocly.ai4j.config.RedisVectorConfig;
import io.github.lnyocly.ai4j.rag.RagMetadataKeys;
import io.github.lnyocly.ai4j.vector.store.FilterExpression;
import io.github.lnyocly.ai4j.vector.store.VectorRecord;
import org.junit.Assert;
import org.junit.Test;
import redis.clients.jedis.search.Document;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class RedisVectorStoreUnitTest {

    @Test
    public void shouldEscapeHyphensDotsSlashesColonsSpacesInRediSearchTags() {
        Assert.assertEquals("kb\\-main", RedisVectorStore.escapeTag("kb-main"));
        Assert.assertEquals("docs\\/v1\\.0\\:alpha\\ beta", RedisVectorStore.escapeTag("docs/v1.0:alpha beta"));
        Assert.assertEquals("user\\@acme\\.com", RedisVectorStore.escapeTag("user@acme.com"));
        Assert.assertEquals("a\\|b\\{c\\}\\[d\\]", RedisVectorStore.escapeTag("a|b{c}[d]"));

        RedisVectorConfig config = new RedisVectorConfig();
        config.setNumericFields(Collections.singletonList("pageNumber"));
        RedisVectorStore store = new RedisVectorStore(config);

        Map<String, Object> filter = new LinkedHashMap<String, Object>();
        filter.put("sourcePath", "docs/hr-policy.v2.md");
        filter.put("allowedRoles", Arrays.asList("dept-admin", "hr:lead"));
        filter.put("pageNumber", Integer.valueOf(3));

        String query = store.buildFilter("kb-corp:2026", filter);
        Assert.assertTrue(query.contains("@dataset:{kb\\-corp\\:2026}"));
        Assert.assertTrue(query.contains("@sourcePath:{docs\\/hr\\-policy\\.v2\\.md}"));
        Assert.assertTrue(query.contains("@allowedRoles:{dept\\-admin|hr\\:lead}"));
        Assert.assertTrue(query.contains("@pageNumber:[3.0 3.0]"));
    }

    @Test
    public void shouldPreserveFullRagMetadataAndStructuredListsWithoutStringValueOfCorruption() {
        RedisVectorConfig config = new RedisVectorConfig();
        config.setVectorDim(4);
        RedisVectorStore store = new RedisVectorStore(config);
        Assert.assertEquals(Integer.valueOf(4), store.vectorDimension("kb-main"));

        Map<String, Object> metadata = new LinkedHashMap<String, Object>();
        metadata.put(RagMetadataKeys.DOCUMENT_ID, "doc-42");
        metadata.put(RagMetadataKeys.SOURCE_NAME, "handbook.pdf");
        metadata.put(RagMetadataKeys.PAGE_NUMBER, Integer.valueOf(7));
        metadata.put(RagMetadataKeys.PARENT_CHUNK_ID, "doc-42#parent-1");
        metadata.put(RagMetadataKeys.ALLOWED_ROLES, Arrays.asList("admin", "hr"));
        metadata.put(RagMetadataKeys.ENTITY_KEYS, Arrays.asList("order-100", "sku-200"));
        metadata.put(RagMetadataKeys.BBOXES, Collections.singletonList(mapOf("page", 7, "x1", 10)));

        VectorRecord record = VectorRecord.builder()
                .id("doc-42#chunk-0")
                .vector(Arrays.asList(1f, 0f, 0f, 0f))
                .content("Policy text")
                .metadata(metadata)
                .build();

        Map<String, String> hashFields = store.buildHashFields("kb-main", record);
        Assert.assertEquals("admin,hr", hashFields.get(RagMetadataKeys.ALLOWED_ROLES));
        Assert.assertFalse("Must not serialize list with String.valueOf '[admin, hr]'",
                hashFields.get(RagMetadataKeys.ALLOWED_ROLES).startsWith("["));
        Assert.assertNotNull(hashFields.get(RedisVectorStore.METADATA_JSON_FIELD));

        // Simulate RediSearch Document returned by FT.SEARCH with returnFields containing METADATA_JSON_FIELD
        Map<String, Object> docProps = new LinkedHashMap<String, Object>();
        docProps.put(config.getContentField(), "Policy text");
        docProps.put("__vector_score", "0.12");
        docProps.put(RedisVectorStore.METADATA_JSON_FIELD, hashFields.get(RedisVectorStore.METADATA_JSON_FIELD));
        Document doc = new Document("ai4j:vector:kb-main:doc-42#chunk-0", docProps);

        Map<String, Object> restored = store.extractMetadata(doc);
        Assert.assertEquals("doc-42", restored.get(RagMetadataKeys.DOCUMENT_ID));
        Assert.assertEquals("handbook.pdf", restored.get(RagMetadataKeys.SOURCE_NAME));
        Assert.assertEquals(Integer.valueOf(7), restored.get(RagMetadataKeys.PAGE_NUMBER));
        Assert.assertEquals("doc-42#parent-1", restored.get(RagMetadataKeys.PARENT_CHUNK_ID));
        Assert.assertEquals(Arrays.asList("admin", "hr"), restored.get(RagMetadataKeys.ALLOWED_ROLES));
        Assert.assertEquals(Arrays.asList("order-100", "sku-200"), restored.get(RagMetadataKeys.ENTITY_KEYS));
        Assert.assertTrue(restored.get(RagMetadataKeys.BBOXES) instanceof List);
        Assert.assertTrue("Post-filter on restored list metadata must match",
                io.github.lnyocly.ai4j.vector.store.FilterEvaluator.matches(
                        restored, FilterExpression.eq(RagMetadataKeys.ALLOWED_ROLES, "admin")));
    }

    @Test
    public void shouldConvertRedisScoresForCosineIpAndL2() {
        Assert.assertEquals(0.88f, RedisVectorStore.toSimilarityScore("COSINE", 0.12f), 0.0001f);
        Assert.assertEquals(0.75f, RedisVectorStore.toSimilarityScore("IP", 0.25f), 0.0001f);
        Assert.assertEquals(0.5f, RedisVectorStore.toSimilarityScore("L2", 1.0f), 0.0001f);
    }

    private static Map<String, Object> mapOf(Object... kv) {
        Map<String, Object> map = new LinkedHashMap<String, Object>();
        for (int i = 0; i < kv.length; i += 2) {
            map.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        return map;
    }
}

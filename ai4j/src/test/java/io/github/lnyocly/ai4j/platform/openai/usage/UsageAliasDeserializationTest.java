package io.github.lnyocly.ai4j.platform.openai.usage;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.lnyocly.ai4j.codec.JsonCodec;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

public class UsageAliasDeserializationTest {

    private final ObjectMapper mapper = JsonCodec.mapper();

    @Test
    public void testDeserializesResponsesAndAnthropicSnakeCaseAliases() throws Exception {
        String json = "{\"input_tokens\": 1800, \"output_tokens\": 420, \"total_tokens\": 2220, "
                + "\"input_tokens_details\": {\"cached_tokens\": 600}, "
                + "\"output_tokens_details\": {\"reasoning_tokens\": 110}}";
        Usage usage = mapper.readValue(json, Usage.class);
        assertNotNull(usage);
        assertEquals(1800L, usage.getPromptTokens());
        assertEquals(420L, usage.getCompletionTokens());
        assertEquals(2220L, usage.getTotalTokens());
        assertEquals(Long.valueOf(600L), usage.getCachedTokens());
        assertEquals(Long.valueOf(110L), usage.getReasoningTokens());
    }

    @Test
    public void testDeserializesCamelCaseAliases() throws Exception {
        String json = "{\"inputTokens\": 1500, \"outputTokens\": 350, \"totalTokens\": 1850}";
        Usage usage = mapper.readValue(json, Usage.class);
        assertNotNull(usage);
        assertEquals(1500L, usage.getPromptTokens());
        assertEquals(350L, usage.getCompletionTokens());
        assertEquals(1850L, usage.getTotalTokens());
    }

    @Test
    public void testCanonicalOpenAiFieldsDeserializeAndSerializeCleanly() throws Exception {
        String json = "{\"prompt_tokens\": 2400, \"completion_tokens\": 512, \"total_tokens\": 2912, "
                + "\"prompt_tokens_details\": {\"cached_tokens\": 900}}";
        Usage usage = mapper.readValue(json, Usage.class);
        assertEquals(2400L, usage.getPromptTokens());
        assertEquals(512L, usage.getCompletionTokens());
        assertEquals(2912L, usage.getTotalTokens());
        assertEquals(Long.valueOf(900L), usage.getCachedTokens());

        JsonNode serialized = mapper.readTree(mapper.writeValueAsString(usage));
        assertEquals(2400L, serialized.path("prompt_tokens").asLong());
        assertEquals(512L, serialized.path("completion_tokens").asLong());
        assertEquals(2912L, serialized.path("total_tokens").asLong());
    }
}

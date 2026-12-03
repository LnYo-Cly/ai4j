package io.github.lnyocly.ai4j.plugin.askuser;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiEnvelope;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiJson;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiVersion;
import org.junit.Assert;
import org.junit.Test;

public class AskUserA2uiTest {

    @Test
    public void shouldPreserveLegacySingleQuestionPayloadWithoutA2uiSurface() throws Exception {
        String raw = "{\"question\":\"Continue?\",\"choices\":[\"Yes\",\"No\"]}";
        String out = AskUserPayloads.toolRequest(raw);
        JsonNode root = A2uiJson.mapper().readTree(out);
        Assert.assertEquals("ai4j.ask_user.request", root.get("type").asText());
        Assert.assertFalse("Legacy single-question payload must not emit a2uiSurface", root.has("a2uiSurface"));
    }

    @Test
    public void shouldBuildValidatedA2uiSurfaceFromMultiFieldDescriptor() throws Exception {
        String args = "{"
                + "\"surfaceId\":\"deploy_cfg\","
                + "\"question\":\"Configure Release\","
                + "\"reason\":\"Need deployment settings\","
                + "\"fields\":["
                + "  {\"name\":\"env\",\"label\":\"Environment\",\"type\":\"select\",\"options\":[\"staging\",\"prod\"],\"defaultValue\":\"staging\",\"required\":true},"
                + "  {\"name\":\"replicas\",\"label\":\"Replicas\",\"type\":\"slider\",\"min\":1,\"max\":10,\"defaultValue\":3},"
                + "  {\"name\":\"canary\",\"label\":\"Canary Rollout\",\"type\":\"boolean\",\"defaultValue\":true},"
                + "  {\"name\":\"releaseDate\",\"label\":\"Release Date\",\"type\":\"date\"},"
                + "  {\"name\":\"notes\",\"label\":\"Notes\",\"type\":\"text\",\"placeholder\":\"Optional\"}"
                + "]"
                + "}";
        String out = AskUserPayloads.toolRequest(args);
        JsonNode root = A2uiJson.mapper().readTree(out);
        Assert.assertTrue(root.has("a2uiSurface"));
        A2uiEnvelope env = A2uiJson.fromTree(root.get("a2uiSurface"));
        Assert.assertEquals(A2uiVersion.V1_0, env.getVersion());
        Assert.assertNotNull(env.getCreateSurface());
        Assert.assertEquals("deploy_cfg", env.getCreateSurface().getSurfaceId());
        Assert.assertEquals(Boolean.TRUE, env.getCreateSurface().getBlocking());
        Assert.assertEquals("staging", env.getCreateSurface().getDataModel().get("env"));
        Assert.assertEquals(Boolean.TRUE, env.getCreateSurface().getDataModel().get("canary"));
    }

    @Test
    public void shouldCompileExplicitA2uiExpressAndFallbackOnMalformedInput() {
        String validArgs = "{"
                + "\"surfaceId\":\"custom_form\","
                + "\"question\":\"Custom Form\","
                + "\"a2ui\":\"$/name = \\\"alice\\\"\\nroot = Card(Column(TextField(\\\"Name\\\", $/name), Button(\\\"Go\\\", \\\"primary\\\", @call(submitForm))))\""
                + "}";
        A2uiEnvelope env = AskUserA2uiBuilder.tryBuildFromArgumentsJson(validArgs);
        Assert.assertNotNull(env);
        Assert.assertEquals("custom_form", env.getCreateSurface().getSurfaceId());
        Assert.assertEquals("alice", env.getCreateSurface().getDataModel().get("name"));

        String badArgs = "{\"surfaceId\":\"bad_form\",\"question\":\"Fallback?\",\"a2ui\":\"root = EvilComponent(\\\"x\\\")\"}";
        A2uiEnvelope fallback = AskUserA2uiBuilder.tryBuildFromArgumentsJson(badArgs);
        Assert.assertNotNull("Malformed/disallowed A2UI should gracefully fall back to safe question form", fallback);
        Assert.assertEquals("bad_form", fallback.getCreateSurface().getSurfaceId());
        Assert.assertEquals(A2uiVersion.BASIC_CATALOG_ID, fallback.getCreateSurface().getCatalogId());
    }
}

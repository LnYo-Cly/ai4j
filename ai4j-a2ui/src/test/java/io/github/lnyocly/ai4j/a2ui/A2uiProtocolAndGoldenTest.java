package io.github.lnyocly.ai4j.a2ui;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.lnyocly.ai4j.a2ui.catalog.A2uiCatalogRegistry;
import io.github.lnyocly.ai4j.a2ui.catalog.A2uiValidator;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiDynamicValue;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiEnvelope;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiJson;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiSurfaceLifecycleState;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiSurfaceSnapshot;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiVersion;
import org.junit.Assert;
import org.junit.Test;

import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.Map;

public class A2uiProtocolAndGoldenTest {

    @Test
    public void shouldRoundTripAllGoldenV1WireFixturesAndNormalizeInboundAlias() throws Exception {
        JsonNode fixtures = loadGoldenFixtures();
        A2uiValidator validator = new A2uiValidator(A2uiCatalogRegistry.withStudioDefaults());

        A2uiEnvelope create = A2uiJson.fromTree(fixtures.get("singleMessageCreateSurface"));
        Assert.assertEquals(A2uiVersion.V1_0, create.getVersion());
        Assert.assertEquals("createSurface", create.operationKind());
        Assert.assertEquals("deploy_form_1", create.resolvedSurfaceId());
        Assert.assertTrue(validator.validate(create).isValid());

        // Strict v1.0 outbound serialization
        String createJson = A2uiJson.toJson(create);
        Assert.assertTrue(createJson.contains("\"version\":\"1.0\""));
        Assert.assertTrue(createJson.contains("\"@path\":\"/form/env\""));
        Assert.assertTrue(createJson.contains("\"@catalogId\":\"https://ai4j.dev/a2ui/catalogs/studio/v1.0\""));
        Assert.assertTrue(createJson.contains("\"@checks\""));

        // Inbound transition alias "v1.0" normalizes to canonical "1.0" outbound
        A2uiEnvelope alias = A2uiJson.fromTree(fixtures.get("inboundVersionAlias"));
        Assert.assertEquals(A2uiVersion.V1_0, alias.getVersion());
        Assert.assertEquals("success", alias.getUpdateDataModel().effectivePayload());
        Assert.assertTrue(A2uiJson.toJson(alias).contains("\"version\":\"1.0\""));

        // Apply incremental updates into a merged snapshot
        A2uiSurfaceSnapshot snapshot = new A2uiSurfaceSnapshot();
        snapshot.apply(create);
        snapshot.apply(A2uiJson.fromTree(fixtures.get("updateComponents")));
        snapshot.apply(A2uiJson.fromTree(fixtures.get("updateDataModel")));
        snapshot.apply(alias);

        Assert.assertEquals("Path verified in workspace",
                A2uiJson.resolvePointer(snapshot.getDataModel(), "/validation/message"));
        Assert.assertEquals("success",
                A2uiJson.resolvePointer(snapshot.getDataModel(), "/validation/tone"));
        Assert.assertEquals(A2uiSurfaceLifecycleState.ACTIVE, snapshot.getState());

        // D1 compact summary omits raw wire component JSON
        String summary = snapshot.toCompactSummary();
        Assert.assertTrue(summary.contains("deploy_form_1"));
        Assert.assertFalse(summary.contains("\"component\""));

        // Action & RPC fixtures
        A2uiEnvelope action = A2uiJson.fromTree(fixtures.get("actionEvent"));
        Assert.assertEquals("submitRelease", action.getAction().getName());
        A2uiEnvelope rpc = A2uiJson.fromTree(fixtures.get("callAgentFunction"));
        Assert.assertEquals("studio.validatePath", rpc.getCallAgentFunction().getName());
        A2uiEnvelope rpcResp = A2uiJson.fromTree(fixtures.get("agentFunctionResponse"));
        Assert.assertTrue(rpcResp.getAgentFunctionResponse().isOk());
        Assert.assertEquals(1, rpcResp.getAgentFunctionResponse().getDataModelUpdates().size());
        A2uiEnvelope delete = A2uiJson.fromTree(fixtures.get("deleteSurface"));
        Assert.assertEquals("deleteSurface", delete.operationKind());
    }

    @Test(expected = IllegalArgumentException.class)
    public void shouldRejectDeprecatedV08Version() {
        A2uiJson.parseEnvelope("{\"version\":\"0.8\",\"deleteSurface\":{\"surfaceId\":\"s1\"}}");
    }

    @Test
    public void shouldRecognizeCanonicalAndLegacyMimeTypes() {
        Assert.assertTrue(A2uiVersion.isA2uiMimeType("application/a2ui+json"));
        Assert.assertTrue(A2uiVersion.isA2uiMimeType("application/a2ui+json; charset=utf-8"));
        Assert.assertTrue(A2uiVersion.isA2uiMimeType("application/json+a2ui"));
        Assert.assertFalse(A2uiVersion.isA2uiMimeType("text/plain"));
    }

    @Test
    public void shouldReadAndWriteJsonPointersAndDirectives() {
        Map<String, Object> root = new LinkedHashMap<String, Object>();
        A2uiJson.setPointer(root, "/a/b/c", "hello");
        Assert.assertEquals("hello", A2uiJson.resolvePointer(root, "/a/b/c"));

        Map<String, Object> binding = A2uiDynamicValue.path("$/a/b/c");
        Assert.assertTrue(A2uiDynamicValue.isPathBinding(binding));
        Assert.assertEquals("/a/b/c", A2uiDynamicValue.extractPath(binding));
    }

    private static JsonNode loadGoldenFixtures() throws Exception {
        try (InputStream in = A2uiProtocolAndGoldenTest.class.getResourceAsStream("/a2ui-golden-v1.json")) {
            Assert.assertNotNull("Missing a2ui-golden-v1.json test resource", in);
            return A2uiJson.mapper().readTree(in);
        }
    }
}

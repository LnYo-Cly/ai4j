package io.github.lnyocly.ai4j.agent.a2a;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiEnvelope;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiOperations;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiVersion;
import io.github.lnyocly.ai4j.agent.Agent;
import io.github.lnyocly.ai4j.agent.Agents;
import io.github.lnyocly.ai4j.agent.model.AgentModelClient;
import io.github.lnyocly.ai4j.agent.model.AgentModelResult;
import io.github.lnyocly.ai4j.agent.model.AgentModelStreamListener;
import io.github.lnyocly.ai4j.agent.model.AgentPrompt;
import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

public class A2AA2uiExtensionTest {

    @Test
    public void shouldAdvertiseNegotiateStreamAndFallbackA2uiExtension() throws Exception {
        final AtomicReference<String> lastPrompt = new AtomicReference<String>();
        final String output = "Flight status ready.\n"
                + "<a2ui surface=\"flight_a2a\" title=\"Flight\">\n"
                + "$/gate = \"C7\"\n"
                + "root = Card(Text($/gate, \"h2\"))\n"
                + "</a2ui>";

        Agent fakeAgent = Agents.react()
                .modelClient(new AgentModelClient() {
                    @Override
                    public AgentModelResult create(AgentPrompt prompt) {
                        lastPrompt.set(String.valueOf(prompt.getItems()));
                        return AgentModelResult.builder().outputText(output).build();
                    }

                    @Override
                    public AgentModelResult createStream(AgentPrompt prompt, AgentModelStreamListener listener) {
                        lastPrompt.set(String.valueOf(prompt.getItems()));
                        AgentModelResult res = AgentModelResult.builder().outputText(output).build();
                        if (listener != null) {
                            listener.onDeltaText(output);
                            listener.onComplete(res);
                        }
                        return res;
                    }
                })
                .model("test-model")
                .build();

        try (A2AServer server = new A2AServer(fakeAgent, 0, "flight-agent", "A2UI Flight Agent").withA2uiSupport()) {
            A2AClient client = new A2AClient();
            AgentCard card = client.discover(server.getBaseUrl());
            Assert.assertTrue("AgentCard should advertise A2UI 1.0 extension", A2AA2uiSupport.supportsA2ui(card));
            Assert.assertTrue(card.getDefaultOutputModes().contains(A2uiVersion.MIME_TYPE));

            // 1. Negotiated A2UI peer receives structured application/a2ui+json DataPart
            ObjectNode syncRes = client.sendA2uiTaskResponse(
                    server.getBaseUrl(),
                    "Check gate",
                    Collections.singletonList(A2uiVersion.BASIC_CATALOG_ID));
            List<A2uiEnvelope> syncEnvs = A2AClient.extractA2uiEnvelopes(syncRes);
            Assert.assertEquals(1, syncEnvs.size());
            Assert.assertEquals("flight_a2a", syncEnvs.get(0).resolvedSurfaceId());
            Assert.assertEquals(A2uiVersion.V1_0, syncEnvs.get(0).getVersion());

            // 2. Streaming negotiated peer receives artifactUpdate containing A2UI DataPart
            final List<A2uiEnvelope> streamed = new ArrayList<A2uiEnvelope>();
            client.sendA2uiStreamingTask(
                    server.getBaseUrl(),
                    "Stream gate",
                    Collections.singletonList(A2uiVersion.BASIC_CATALOG_ID),
                    event -> streamed.addAll(A2AClient.extractA2uiEnvelopes(event)));
            Assert.assertFalse("Expected A2UI DataPart in streaming artifact updates", streamed.isEmpty());
            Assert.assertEquals("flight_a2a", streamed.get(0).resolvedSurfaceId());

            // 3. Non-A2UI standard peer receives graceful plain text only (no DataPart)
            ObjectNode plainRes = client.sendTaskResponse(server.getBaseUrl(), "Plain check", false);
            Assert.assertTrue("Non-A2UI peer must not receive raw A2UI DataParts",
                    A2AClient.extractA2uiEnvelopes(plainRes).isEmpty());
            String plainText = A2AClient.extractResponseText(A2AJson.toJson(plainRes));
            Assert.assertTrue(plainText.contains("Flight status ready."));
            Assert.assertFalse(plainText.contains("<a2ui"));

            // 4. Inbound A2UI action DataPart without text part succeeds end-to-end
            A2uiOperations.A2uiActionEvent act = new A2uiOperations.A2uiActionEvent();
            act.setSurfaceId("flight_a2a");
            act.setName("resendBoardingPass");
            act.setDataModel(Collections.<String, Object>singletonMap("seat", "14A"));
            ObjectNode actionRes = client.sendA2uiAction(
                    server.getBaseUrl(),
                    A2uiEnvelope.action(act),
                    Collections.singletonList(A2uiVersion.BASIC_CATALOG_ID));
            Assert.assertFalse(A2AClient.extractA2uiEnvelopes(actionRes).isEmpty());
            Assert.assertTrue(lastPrompt.get().contains("resendBoardingPass"));
            Assert.assertTrue(lastPrompt.get().contains("14A"));
        }
    }
}

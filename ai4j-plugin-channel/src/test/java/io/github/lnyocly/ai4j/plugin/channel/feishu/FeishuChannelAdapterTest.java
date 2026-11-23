package io.github.lnyocly.ai4j.plugin.channel.feishu;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.ambient.memory.TrustLevel;
import io.github.lnyocly.ai4j.ambient.channel.ChannelGateway;
import io.github.lnyocly.ai4j.ambient.channel.ChannelType;
import io.github.lnyocly.ai4j.ambient.channel.EscalationOptionCard;
import io.github.lnyocly.ai4j.ambient.channel.OutboundChannelMessage;
import io.github.lnyocly.ai4j.ambient.heartbeat.QuietHoursPolicy;
import io.github.lnyocly.ai4j.ambient.heartbeat.SupervisoryAgenda;
import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.harness.ExecutionRecord;
import io.github.lnyocly.ai4j.harness.FileHarnessConfig;
import io.github.lnyocly.ai4j.harness.FileHarnessStore;
import io.github.lnyocly.ai4j.harness.HarnessCommandGateway;
import io.github.lnyocly.ai4j.harness.HarnessExecutionSpec;
import io.github.lnyocly.ai4j.harness.WaitRecord;
import io.github.lnyocly.ai4j.harness.WaitStatus;
import io.github.lnyocly.ai4j.harness.WaitType;
import io.github.lnyocly.ai4j.plugin.channel.ChannelCryptoAndCodecTest;
import io.github.lnyocly.ai4j.plugin.channel.ChannelCryptoSupport;
import io.github.lnyocly.ai4j.plugin.channel.ChannelTransportException;
import io.github.lnyocly.ai4j.plugin.channel.WebhookRequest;
import io.github.lnyocly.ai4j.plugin.channel.WebhookResponse;
import okhttp3.OkHttpClient;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class FeishuChannelAdapterTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    private MockWebServer server;
    private AtomicLong clock;

    @Before
    public void setUp() throws Exception {
        server = new MockWebServer();
        server.start();
        clock = new AtomicLong(1_700_000_000_000L);
    }

    @After
    public void tearDown() throws Exception {
        server.shutdown();
    }

    @Test
    public void cachesAndRefreshesTenantTokenDeterministicallyAndSendsInteractiveCards() throws Exception {
        server.enqueue(jsonResponse("{\"code\":0,\"msg\":\"ok\",\"tenant_access_token\":\"tok-1\",\"expire\":120}"));
        server.enqueue(jsonResponse("{\"code\":0,\"msg\":\"success\",\"data\":{\"message_id\":\"om_1\"}}"));
        server.enqueue(jsonResponse("{\"code\":0,\"msg\":\"success\",\"data\":{\"message_id\":\"om_2\"}}"));
        server.enqueue(jsonResponse("{\"code\":0,\"msg\":\"ok\",\"tenant_access_token\":\"tok-2\",\"expire\":120}"));
        server.enqueue(jsonResponse("{\"code\":0,\"msg\":\"success\",\"data\":{\"message_id\":\"om_3\"}}"));

        FeishuChannelAdapter adapter = new FeishuChannelAdapter(
                FeishuChannelConfig.builder()
                        .endpointId("feishu-app")
                        .apiBaseUrl(server.url("/").toString())
                        .appId("cli_abc")
                        .appSecret("sec_xyz")
                        .defaultReceiveId("oc_default")
                        .tokenRefreshSkewMs(60_000L)
                        .build(),
                new OkHttpClient(),
                clock::get
        );

        adapter.sendMessage(OutboundChannelMessage.builder().recipientId("oc_1").text("hello 1").build());
        clock.addAndGet(30_000L);
        adapter.sendMessage(OutboundChannelMessage.builder().recipientId("oc_1").text("hello 2").build());

        clock.addAndGet(40_000L);
        adapter.sendEscalationCard(EscalationOptionCard.builder()
                .cardId("card_feishu_1")
                .waitId("wait_1")
                .title("Deploy Approval")
                .question("Approve release?")
                .reason("All checks green")
                .options(Arrays.asList(
                        EscalationOptionCard.EscalationOption.builder()
                                .optionId("approve")
                                .label("Approve")
                                .recommended(true)
                                .build(),
                        EscalationOptionCard.EscalationOption.builder()
                                .optionId("reject")
                                .label("Reject")
                                .build()
                ))
                .build());

        assertEquals(5, server.getRequestCount());

        RecordedRequest tok1Req = server.takeRequest();
        assertEquals("/open-apis/auth/v3/tenant_access_token/internal", tok1Req.getPath());

        RecordedRequest msg1Req = server.takeRequest();
        assertEquals("Bearer tok-1", msg1Req.getHeader("Authorization"));
        assertTrue(msg1Req.getPath().startsWith("/open-apis/im/v1/messages?receive_id_type=chat_id"));

        RecordedRequest msg2Req = server.takeRequest();
        assertEquals("Bearer tok-1", msg2Req.getHeader("Authorization"));

        RecordedRequest tok2Req = server.takeRequest();
        assertEquals("/open-apis/auth/v3/tenant_access_token/internal", tok2Req.getPath());

        RecordedRequest cardReq = server.takeRequest();
        assertEquals("Bearer tok-2", cardReq.getHeader("Authorization"));
        JsonNode outerBody = JsonCodec.readTree(cardReq.getBody().readUtf8());
        assertEquals("interactive", outerBody.path("msg_type").asText());
        JsonNode cardJson = JsonCodec.readTree(outerBody.path("content").asText());
        assertEquals("Deploy Approval", cardJson.path("header").path("title").path("content").asText());
        assertEquals("approve",
                cardJson.path("elements").get(1).path("actions").get(0).path("value").path("optionId").asText());
    }

    @Test
    public void sendsSignedCustomWebhookMessageAndThrowsOnProviderError() throws Exception {
        server.enqueue(jsonResponse("{\"StatusCode\":0,\"StatusMessage\":\"success\"}"));
        server.enqueue(jsonResponse("{\"code\":99991663,\"msg\":\"invalid token\"}"));

        FeishuChannelAdapter adapter = new FeishuChannelAdapter(
                FeishuChannelConfig.builder()
                        .endpointId("feishu-hook")
                        .webhookUrl(server.url("/hook/1").toString())
                        .webhookSecret("hook-secret-1")
                        .build(),
                new OkHttpClient(),
                clock::get
        );

        adapter.sendMessage(OutboundChannelMessage.builder().text("webhook hi").build());
        RecordedRequest req = server.takeRequest();
        JsonNode body = JsonCodec.readTree(req.getBody().readUtf8());
        String expectedSign = ChannelCryptoSupport.feishuWebhookSign(clock.get() / 1000L, "hook-secret-1");
        assertEquals(expectedSign, body.path("sign").asText());
        assertEquals("webhook hi", body.path("content").path("text").asText());

        boolean failed = false;
        try {
            adapter.sendMessage(OutboundChannelMessage.builder().text("should fail").build());
        } catch (ChannelTransportException ex) {
            failed = true;
            assertEquals("99991663", ex.getProviderCode());
        }
        assertTrue(failed);
    }

    @Test
    public void verifiesDecryptsAndRoutesWebhookChallengeInboundMessageAndEscalationCallback() throws Exception {
        server.enqueue(jsonResponse("{\"StatusCode\":0,\"StatusMessage\":\"success\"}"));

        Path harnessDir = temporaryFolder.newFolder("feishu-harness").toPath();
        try (FileHarnessStore store = new FileHarnessStore(FileHarnessConfig.builder().directory(harnessDir).build())) {
            HarnessCommandGateway harnessGateway = new HarnessCommandGateway(store);
            ChannelGateway gateway = new ChannelGateway(harnessGateway, new SupervisoryAgenda(), QuietHoursPolicy.disabled());
            gateway.authorizeOwner("ou_owner_1");

            FeishuChannelAdapter adapter = new FeishuChannelAdapter(
                    FeishuChannelConfig.builder()
                            .endpointId("feishu-main")
                            .webhookUrl(server.url("/hook/esc").toString())
                            .encryptKey("enc-key-123")
                            .verificationToken("verify-tok-1")
                            .trustedOwnerIds(Collections.singletonList("ou_owner_1"))
                            .replayWindowMs(300_000L)
                            .build(),
                    new OkHttpClient(),
                    clock::get
            );
            gateway.registerEndpoint(adapter.toChannelEndpoint());
            assertEquals(ChannelType.FEISHU, adapter.channelType());

            // 1. Encrypted url_verification challenge with valid X-Lark-Signature
            String challengeJson = "{\"challenge\":\"ch-xyz\",\"token\":\"verify-tok-1\",\"type\":\"url_verification\"}";
            String encrypted = ChannelCryptoAndCodecTest.encryptFeishuAesCbc("enc-key-123", challengeJson);
            String rawEnvelope = "{\"encrypt\":\"" + encrypted + "\"}";
            WebhookRequest challengeReq = signedFeishuRequest(rawEnvelope, clock.get(), "n1", "enc-key-123");
            WebhookResponse challengeResp = adapter.handleWebhook(challengeReq, gateway);
            assertEquals(200, challengeResp.getStatusCode());
            assertEquals(WebhookResponse.EventKind.CHALLENGE, challengeResp.getEventKind());
            assertEquals("ch-xyz", JsonCodec.readTree(challengeResp.getBody()).path("challenge").asText());

            // 2. Reject invalid signature and expired timestamp
            WebhookResponse badSigResp = adapter.handleWebhook(
                    challengeReq.toBuilder()
                            .headers(Collections.singletonMap("X-Lark-Signature", "deadbeef"))
                            .build(),
                    gateway
            );
            assertEquals(401, badSigResp.getStatusCode());
            assertEquals(WebhookResponse.EventKind.UNAUTHORIZED, badSigResp.getEventKind());

            WebhookRequest staleReq = signedFeishuRequest(rawEnvelope, clock.get() - 500_000L, "n2", "enc-key-123");
            WebhookResponse staleResp = adapter.handleWebhook(staleReq, gateway);
            assertEquals(401, staleResp.getStatusCode());

            // 3. Inbound text event from trusted owner and untrusted guest
            String msgEvent = buildFeishuTextEvent("verify-tok-1", "om_msg_1", "oc_chat_9", "ou_owner_1", "ship it");
            WebhookResponse inboundResp = adapter.handleWebhook(
                    signedFeishuRequest(msgEvent, clock.get(), "n3", "enc-key-123"),
                    gateway
            );
            assertEquals(WebhookResponse.EventKind.MESSAGE, inboundResp.getEventKind());
            assertEquals(TrustLevel.OWNER_DIRECT, inboundResp.getInboundResult().getResolvedTrustLevel());
            assertEquals("ship it", inboundResp.getInboundResult().getMessage().getText());

            String guestEvent = buildFeishuTextEvent("verify-tok-1", "om_msg_2", "oc_chat_9", "ou_guest_9", "hi");
            WebhookResponse guestResp = adapter.handleWebhook(
                    signedFeishuRequest(guestEvent, clock.get(), "n4", "enc-key-123"),
                    gateway
            );
            assertEquals(TrustLevel.EXTERNAL_UNTRUSTED, guestResp.getInboundResult().getResolvedTrustLevel());

            // 4. Escalation card callback resolves pending WaitRecord
            ExecutionRecord exec = harnessGateway.createExecution(
                    HarnessExecutionSpec.builder()
                            .scopeKey("feishu-scope")
                            .inputSummary("Deploy approval")
                            .build()
            );
            WaitRecord wait = harnessGateway.ensureWait(
                    exec.getExecutionId(),
                    null,
                    null,
                    WaitType.USER_INPUT,
                    "op-feishu-1",
                    "Need deploy choice",
                    Collections.<String, Object>singletonMap("env", "prod")
            );
            gateway.publishEscalationCard(EscalationOptionCard.builder()
                    .cardId("card_esc_feishu")
                    .waitId(wait.getWaitId())
                    .taskId(exec.getTaskId())
                    .executionId(exec.getExecutionId())
                    .scopeKey("feishu-scope")
                    .question("Deploy now?")
                    .options(Collections.singletonList(
                            EscalationOptionCard.EscalationOption.builder()
                                    .optionId("approve")
                                    .label("Approve")
                                    .build()
                    ))
                    .build());

            ObjectNode cardAction = JsonCodec.createObjectNode();
            cardAction.putObject("header")
                    .put("event_type", "card.action.trigger")
                    .put("token", "verify-tok-1");
            ObjectNode eventNode = cardAction.putObject("event");
            eventNode.putObject("operator").put("open_id", "ou_owner_1");
            ObjectNode actionNode = eventNode.putObject("action");
            ObjectNode valueNode = actionNode.putObject("value");
            valueNode.put("cardId", "card_esc_feishu");
            valueNode.put("waitId", wait.getWaitId());
            valueNode.put("optionId", "approve");
            actionNode.putObject("form_value").put("comment", "LGTM");

            WebhookResponse cbResp = adapter.handleWebhook(
                    signedFeishuRequest(JsonCodec.toJson(cardAction), clock.get(), "n5", "enc-key-123"),
                    gateway
            );
            assertEquals(200, cbResp.getStatusCode());
            assertEquals(WebhookResponse.EventKind.ESCALATION_CALLBACK, cbResp.getEventKind());
            assertEquals(ChannelGateway.EscalationCallbackResult.Status.APPLIED, cbResp.getCallbackResult().getStatus());
            assertEquals(WaitStatus.DELIVERED, harnessGateway.getWait(wait.getWaitId()).getStatus());
        }
    }

    private static WebhookRequest signedFeishuRequest(String rawBody, long tsMs, String nonce, String encryptKey) {
        String tsSec = String.valueOf(tsMs / 1000L);
        String sig = ChannelCryptoSupport.feishuEventSignature(tsSec, nonce, encryptKey, rawBody);
        Map<String, String> headers = new LinkedHashMap<String, String>();
        headers.put("X-Lark-Request-Timestamp", tsSec);
        headers.put("X-Lark-Request-Nonce", nonce);
        headers.put("X-Lark-Signature", sig);
        return WebhookRequest.builder()
                .headers(headers)
                .rawBody(rawBody)
                .build();
    }

    private static String buildFeishuTextEvent(String token, String messageId, String chatId, String openId, String text) {
        ObjectNode root = JsonCodec.createObjectNode();
        root.put("schema", "2.0");
        ObjectNode header = root.putObject("header");
        header.put("event_id", "ev_" + messageId);
        header.put("event_type", "im.message.receive_v1");
        header.put("token", token);
        ObjectNode event = root.putObject("event");
        event.putObject("sender").putObject("sender_id").put("open_id", openId);
        ObjectNode msg = event.putObject("message");
        msg.put("message_id", messageId);
        msg.put("chat_id", chatId);
        msg.put("message_type", "text");
        msg.put("content", JsonCodec.toJson(Collections.singletonMap("text", text)));
        return JsonCodec.toJson(root);
    }

    private static MockResponse jsonResponse(String json) {
        return new MockResponse()
                .addHeader("Content-Type", "application/json")
                .setBody(json);
    }
}

package io.github.lnyocly.ai4j.plugin.channel.dingtalk;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.lnyocly.ai4j.ambient.memory.TrustLevel;
import io.github.lnyocly.ai4j.ambient.channel.ChannelGateway;
import io.github.lnyocly.ai4j.ambient.channel.ChannelType;
import io.github.lnyocly.ai4j.ambient.channel.EscalationOptionCard;
import io.github.lnyocly.ai4j.ambient.channel.OutboundChannelMessage;
import io.github.lnyocly.ai4j.ambient.heartbeat.QuietHoursPolicy;
import io.github.lnyocly.ai4j.ambient.heartbeat.SupervisoryAgenda;
import io.github.lnyocly.ai4j.codec.JsonCodec;
import io.github.lnyocly.ai4j.plugin.channel.CardCallbackCodec;
import io.github.lnyocly.ai4j.plugin.channel.ChannelCryptoSupport;
import io.github.lnyocly.ai4j.plugin.channel.WebhookRequest;
import io.github.lnyocly.ai4j.plugin.channel.WebhookResponse;
import okhttp3.OkHttpClient;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class DingTalkChannelAdapterTest {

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
    public void cachesOauthTokenAndRoutesGroupAndBatchEnterpriseMessages() throws Exception {
        server.enqueue(jsonResponse("{\"accessToken\":\"ding-tok-1\",\"expireIn\":120}"));
        server.enqueue(jsonResponse("{\"processQueryKey\":\"pq-group\"}"));
        server.enqueue(jsonResponse("{\"processQueryKey\":\"pq-user\"}"));

        DingTalkChannelAdapter adapter = new DingTalkChannelAdapter(
                DingTalkChannelConfig.builder()
                        .endpointId("ding-app")
                        .apiBaseUrl(server.url("/").toString())
                        .appKey("app-k")
                        .appSecret("app-sec")
                        .robotCode("ding-robot-1")
                        .defaultOpenConversationId("cidGroup1")
                        .build(),
                new OkHttpClient(),
                clock::get
        );
        assertEquals(ChannelType.DINGTALK, adapter.channelType());

        adapter.sendMessage(OutboundChannelMessage.builder().recipientId("cidRoomA").text("group hi").build());
        adapter.sendMessage(OutboundChannelMessage.builder().recipientId("staff_42").text("dm hi").build());

        assertEquals(3, server.getRequestCount());
        RecordedRequest tokenReq = server.takeRequest();
        assertEquals("/v1.0/oauth2/accessToken", tokenReq.getPath());

        RecordedRequest groupReq = server.takeRequest();
        assertEquals("/v1.0/robot/groupMessages/send", groupReq.getPath());
        assertEquals("ding-tok-1", groupReq.getHeader("x-acs-dingtalk-access-token"));

        RecordedRequest dmReq = server.takeRequest();
        assertEquals("/v1.0/robot/oToMessages/batchSend", dmReq.getPath());
        JsonNode dmJson = JsonCodec.readTree(dmReq.getBody().readUtf8());
        assertEquals("staff_42", dmJson.path("userIds").get(0).asText());
    }

    @Test
    public void sendsSignedWebhookActionCardsAndVerifiesInboundAndCardCallbacks() throws Exception {
        server.enqueue(jsonResponse("{\"errcode\":0,\"errmsg\":\"ok\"}"));
        server.enqueue(jsonResponse("{\"errcode\":0,\"errmsg\":\"ok\"}"));

        CardCallbackCodec codec = new CardCallbackCodec();
        DingTalkChannelAdapter adapter = new DingTalkChannelAdapter(
                DingTalkChannelConfig.builder()
                        .endpointId("ding-hook")
                        .appSecret("app-sec-9")
                        .webhookUrl(server.url("/robot/send?access_token=abc").toString())
                        .webhookSecret("SEC_HOOK_1")
                        .trustedOwnerIds(Collections.singletonList("staff_owner"))
                        .replayWindowMs(300_000L)
                        .build(),
                new OkHttpClient(),
                clock::get,
                codec
        );

        adapter.sendMessage(OutboundChannelMessage.builder().text("ding text").build());
        adapter.sendEscalationCard(EscalationOptionCard.builder()
                .cardId("card_ding_1")
                .waitId("wait_d1")
                .title("Approve Migration")
                .question("Proceed with migration?")
                .options(Arrays.asList(
                        EscalationOptionCard.EscalationOption.builder().optionId("yes").label("Yes").build(),
                        EscalationOptionCard.EscalationOption.builder().optionId("no").label("No").build()
                ))
                .build());

        RecordedRequest hookTextReq = server.takeRequest();
        assertTrue(hookTextReq.getPath().contains("timestamp=" + clock.get()));
        assertTrue(hookTextReq.getPath().contains("sign="));

        RecordedRequest hookCardReq = server.takeRequest();
        JsonNode cardPayload = JsonCodec.readTree(hookCardReq.getBody().readUtf8());
        assertEquals("actionCard", cardPayload.path("msgtype").asText());
        assertEquals(2, cardPayload.path("actionCard").path("btns").size());

        ChannelGateway gateway = new ChannelGateway(null, new SupervisoryAgenda(), QuietHoursPolicy.disabled());
        gateway.authorizeOwner("staff_owner");
        gateway.registerEndpoint(adapter.toChannelEndpoint());
        server.enqueue(jsonResponse("{\"errcode\":0,\"errmsg\":\"ok\"}"));
        gateway.publishEscalationCard(EscalationOptionCard.builder()
                .cardId("card_ding_1")
                .question("Proceed?")
                .options(Collections.singletonList(
                        EscalationOptionCard.EscalationOption.builder().optionId("yes").label("Yes").build()
                ))
                .build());

        String msgJson = "{\"msgId\":\"dm1\",\"conversationId\":\"cid_1\",\"senderStaffId\":\"staff_owner\",\"text\":{\"content\":\"check status\"}}";
        WebhookResponse msgResp = adapter.handleWebhook(signedDingRequest(msgJson, clock.get(), "app-sec-9"), gateway);
        assertEquals(200, msgResp.getStatusCode());
        assertEquals(WebhookResponse.EventKind.MESSAGE, msgResp.getEventKind());
        assertEquals(TrustLevel.OWNER_DIRECT, msgResp.getInboundResult().getResolvedTrustLevel());

        // Reject invalid signature & expired replay
        WebhookResponse badResp = adapter.handleWebhook(
                WebhookRequest.builder()
                        .headers(mapOf("timestamp", String.valueOf(clock.get()), "sign", "bad"))
                        .rawBody(msgJson)
                        .build(),
                gateway
        );
        assertEquals(401, badResp.getStatusCode());

        WebhookResponse expiredResp = adapter.handleWebhook(
                signedDingRequest(msgJson, clock.get() - 500_000L, "app-sec-9"),
                gateway
        );
        assertEquals(401, expiredResp.getStatusCode());

        // Token-based callback message emitted from dtmd actionURL
        String token = codec.encode("card_ding_1", "yes");
        String tokenCallbackJson = "{\"msgId\":\"dm2\",\"conversationId\":\"cid_1\",\"senderStaffId\":\"staff_owner\",\"text\":{\"content\":\"" + token + "\"}}";
        WebhookResponse cbResp = adapter.handleWebhook(
                signedDingRequest(tokenCallbackJson, clock.get(), "app-sec-9"),
                gateway
        );
        assertEquals(200, cbResp.getStatusCode());
        assertEquals(WebhookResponse.EventKind.ESCALATION_CALLBACK, cbResp.getEventKind());
        assertNotNull(cbResp.getCallbackResult());
        assertEquals(ChannelGateway.EscalationCallbackResult.Status.APPLIED, cbResp.getCallbackResult().getStatus());
    }

    private static WebhookRequest signedDingRequest(String body, long tsMs, String secret) {
        Map<String, String> headers = new LinkedHashMap<String, String>();
        headers.put("timestamp", String.valueOf(tsMs));
        headers.put("sign", ChannelCryptoSupport.dingTalkSign(tsMs, secret));
        return WebhookRequest.builder().headers(headers).rawBody(body).build();
    }

    private static Map<String, String> mapOf(String k1, String v1, String k2, String v2) {
        Map<String, String> map = new LinkedHashMap<String, String>();
        map.put(k1, v1);
        map.put(k2, v2);
        return map;
    }

    private static MockResponse jsonResponse(String json) {
        return new MockResponse().addHeader("Content-Type", "application/json").setBody(json);
    }
}

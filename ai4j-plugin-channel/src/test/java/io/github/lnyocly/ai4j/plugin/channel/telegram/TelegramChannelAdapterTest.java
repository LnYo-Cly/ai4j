package io.github.lnyocly.ai4j.plugin.channel.telegram;

import com.fasterxml.jackson.databind.JsonNode;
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
import io.github.lnyocly.ai4j.plugin.channel.CardCallbackCodec;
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

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class TelegramChannelAdapterTest {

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
    public void enforces64ByteCallbackDataLimitAndHandlesWebhookAndPollingUpdates() throws Exception {
        server.enqueue(jsonResponse("{\"ok\":true,\"result\":{\"message_id\":101}}"));
        server.enqueue(jsonResponse("{\"ok\":true,\"result\":{\"message_id\":102}}"));

        CardCallbackCodec codec = new CardCallbackCodec();
        TelegramChannelAdapter adapter = new TelegramChannelAdapter(
                TelegramChannelConfig.builder()
                        .endpointId("tg-main")
                        .apiBaseUrl(server.url("/").toString())
                        .botToken("123:ABC")
                        .webhookSecretToken("tg-sec-1")
                        .defaultChatId("10001")
                        .allowedChatIds(Collections.singletonList("10001"))
                        .trustedOwnerIds(Collections.singletonList("777"))
                        .build(),
                new OkHttpClient(),
                clock::get,
                codec
        );
        assertEquals(ChannelType.TELEGRAM, adapter.channelType());

        // 1. Outbound sendMessage
        adapter.sendMessage(OutboundChannelMessage.builder().text("Hello Telegram").build());
        RecordedRequest sendReq = server.takeRequest();
        assertEquals("/bot123:ABC/sendMessage", sendReq.getPath());
        JsonNode sendBody = JsonCodec.readTree(sendReq.getBody().readUtf8());
        assertEquals("10001", sendBody.path("chat_id").asText());

        // 2. Escalation card with ultra-long IDs enforces <= 64 byte callback_data
        String longCardId = "card_long_identifier_0123456789_abcdefghijklmnopqrstuvwxyz";
        String longOptId = "option_long_identifier_0123456789_abcdefghijklmnopqrstuvwxyz";
        adapter.sendEscalationCard(EscalationOptionCard.builder()
                .cardId(longCardId)
                .question("Choose strategy")
                .options(Arrays.asList(
                        EscalationOptionCard.EscalationOption.builder().optionId(longOptId).label("Proceed").build(),
                        EscalationOptionCard.EscalationOption.builder().optionId("abort").label("Abort").build()
                ))
                .build());
        RecordedRequest cardReq = server.takeRequest();
        JsonNode cardBody = JsonCodec.readTree(cardReq.getBody().readUtf8());
        String callbackToken = cardBody.path("reply_markup").path("inline_keyboard").get(0).get(0).path("callback_data").asText();
        assertTrue(callbackToken.getBytes(StandardCharsets.UTF_8).length <= 64);

        server.shutdown();

        MockWebServer pollServer = new MockWebServer();
        pollServer.start();
        try {
            pollServer.enqueue(jsonResponse("{\"ok\":true,\"result\":{\"message_id\":201}}"));
            pollServer.enqueue(jsonResponse("{\"ok\":true,\"result\":["
                    + "{\"update_id\":501,\"message\":{\"message_id\":11,\"chat\":{\"id\":10001},\"from\":{\"id\":777,\"username\":\"owner\"},\"text\":\"ping agent\"}},"
                    + "{\"update_id\":502,\"callback_query\":{\"id\":\"cq_1\",\"from\":{\"id\":777},\"message\":{\"chat\":{\"id\":10001}},\"data\":\"" + callbackToken + "\"}}"
                    + "]}"));
            pollServer.enqueue(jsonResponse("{\"ok\":true,\"result\":true}"));

            Path harnessDir = temporaryFolder.newFolder("tg-harness").toPath();
            try (FileHarnessStore store = new FileHarnessStore(FileHarnessConfig.builder().directory(harnessDir).build())) {
                HarnessCommandGateway harnessGateway = new HarnessCommandGateway(store);
                ChannelGateway gateway = new ChannelGateway(harnessGateway, new SupervisoryAgenda(), QuietHoursPolicy.disabled());
                gateway.authorizeOwner("777");

                TelegramChannelAdapter pollAdapter = new TelegramChannelAdapter(
                        TelegramChannelConfig.builder()
                                .endpointId("tg-poll")
                                .apiBaseUrl(pollServer.url("/").toString())
                                .botToken("123:ABC")
                                .webhookSecretToken("tg-sec-1")
                                .defaultChatId("10001")
                                .allowedChatIds(Collections.singletonList("10001"))
                                .trustedOwnerIds(Collections.singletonList("777"))
                                .build(),
                        new OkHttpClient(),
                        clock::get,
                        codec
                );
                gateway.registerEndpoint(pollAdapter.toChannelEndpoint());

                ExecutionRecord exec = harnessGateway.createExecution(
                        HarnessExecutionSpec.builder()
                                .scopeKey("tg-scope")
                                .inputSummary("TG wait")
                                .build()
                );
                WaitRecord wait = harnessGateway.ensureWait(
                        exec.getExecutionId(),
                        null,
                        null,
                        WaitType.USER_INPUT,
                        "op-tg-1",
                        "Approve?",
                        Collections.<String, Object>singletonMap("env", "prod")
                );
                gateway.publishEscalationCard(EscalationOptionCard.builder()
                        .cardId(longCardId)
                        .waitId(wait.getWaitId())
                        .question("Choose strategy")
                        .options(Collections.singletonList(
                                EscalationOptionCard.EscalationOption.builder().optionId(longOptId).label("Proceed").build()
                        ))
                        .build());

                // Check webhook secret & disallowed chat rejection first
                WebhookResponse badSecret = pollAdapter.handleWebhook(
                        WebhookRequest.builder()
                                .headers(Collections.singletonMap("X-Telegram-Bot-Api-Secret-Token", "wrong"))
                                .rawBody("{\"update_id\":1}")
                                .build(),
                        gateway
                );
                assertEquals(401, badSecret.getStatusCode());

                WebhookResponse forbiddenChat = pollAdapter.handleWebhook(
                        WebhookRequest.builder()
                                .headers(Collections.singletonMap("X-Telegram-Bot-Api-Secret-Token", "tg-sec-1"))
                                .rawBody("{\"update_id\":2,\"message\":{\"message_id\":2,\"chat\":{\"id\":99999},\"from\":{\"id\":777},\"text\":\"hi\"}}")
                                .build(),
                        gateway
                );
                assertEquals(403, forbiddenChat.getStatusCode());

                List<WebhookResponse> polled = pollAdapter.pollOnce(gateway);
                assertEquals(2, polled.size());
                assertEquals(WebhookResponse.EventKind.MESSAGE, polled.get(0).getEventKind());
                assertEquals(TrustLevel.OWNER_DIRECT, polled.get(0).getInboundResult().getResolvedTrustLevel());
                assertEquals(WebhookResponse.EventKind.ESCALATION_CALLBACK, polled.get(1).getEventKind());
                assertEquals(ChannelGateway.EscalationCallbackResult.Status.APPLIED,
                        polled.get(1).getCallbackResult().getStatus());
                assertEquals(503L, pollAdapter.getNextUpdateOffset());
                assertEquals(WaitStatus.DELIVERED, harnessGateway.getWait(wait.getWaitId()).getStatus());

                RecordedRequest publishedCardReq = pollServer.takeRequest();
                assertEquals("/bot123:ABC/sendMessage", publishedCardReq.getPath());
                RecordedRequest getUpdatesReq = pollServer.takeRequest();
                assertTrue(getUpdatesReq.getPath().startsWith("/bot123:ABC/getUpdates"));
                RecordedRequest answerCbReq = pollServer.takeRequest();
                assertEquals("/bot123:ABC/answerCallbackQuery", answerCbReq.getPath());
            }
        } finally {
            pollServer.shutdown();
        }
    }

    private static MockResponse jsonResponse(String json) {
        return new MockResponse().addHeader("Content-Type", "application/json").setBody(json);
    }
}

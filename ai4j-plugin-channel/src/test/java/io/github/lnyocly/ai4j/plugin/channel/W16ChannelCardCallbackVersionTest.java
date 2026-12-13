package io.github.lnyocly.ai4j.plugin.channel;

import io.github.lnyocly.ai4j.ambient.channel.ChannelGateway;
import io.github.lnyocly.ai4j.ambient.channel.EscalationCallback;
import io.github.lnyocly.ai4j.ambient.channel.EscalationOptionCard;
import io.github.lnyocly.ai4j.plugin.channel.dingtalk.DingTalkChannelAdapter;
import io.github.lnyocly.ai4j.plugin.channel.dingtalk.DingTalkChannelConfig;
import io.github.lnyocly.ai4j.plugin.channel.feishu.FeishuChannelAdapter;
import io.github.lnyocly.ai4j.plugin.channel.feishu.FeishuChannelConfig;
import io.github.lnyocly.ai4j.plugin.channel.telegram.TelegramChannelAdapter;
import io.github.lnyocly.ai4j.plugin.channel.telegram.TelegramChannelConfig;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class W16ChannelCardCallbackVersionTest {

    @Test
    public void codecEncodesAndDecodesVersionAndOverrideScopeWithin64Bytes() {
        CardCallbackCodec codec = new CardCallbackCodec();

        String direct = codec.encode("c1", "approve", "esc-1", 3L, CardCallbackCodec.OverrideScope.ONE_SHOT_FIX);
        assertTrue(direct.getBytes(StandardCharsets.UTF_8).length <= 64);
        CardCallbackCodec.CardOptionBinding decoded = codec.decode(direct);
        assertNotNull(decoded);
        assertEquals("c1", decoded.getCardId());
        assertEquals("approve", decoded.getOptionId());
        assertEquals("esc-1", decoded.getEscalationId());
        assertEquals(3L, decoded.getExpectedVersion());
        assertEquals(CardCallbackCodec.OverrideScope.ONE_SHOT_FIX, decoded.getOverrideScope());

        // Long identifiers fall back to indexed k:<base36> strictly <= 64 bytes
        String compact = codec.encode(
                "card_long_identifier_1234567890_abcdefghijklmnopqrstuvwxyz",
                "approve_single_repair_fix_for_nightly_order_service_check",
                "escalation_long_id_9876543210",
                7L,
                CardCallbackCodec.OverrideScope.ONE_SHOT_FIX
        );
        assertTrue(compact.startsWith("k:"));
        assertTrue(compact.getBytes(StandardCharsets.UTF_8).length <= 64);
        CardCallbackCodec.CardOptionBinding decodedCompact = codec.decode(compact);
        assertNotNull(decodedCompact);
        assertEquals("escalation_long_id_9876543210", decodedCompact.getEscalationId());
        assertEquals(7L, decodedCompact.getExpectedVersion());
        assertEquals(CardCallbackCodec.OverrideScope.ONE_SHOT_FIX, decodedCompact.getOverrideScope());

        // Localized stale card invalidation messages
        String zh = CardCallbackCodec.formatStaleCardFeedback("feishu", "alice", "approve_once", Locale.CHINA);
        String en = CardCallbackCodec.formatStaleCardFeedback("feishu", "alice", "approve_once", Locale.ENGLISH);
        assertTrue(zh.contains("已由飞书处理"));
        assertTrue(zh.contains("当前卡片已失效"));
        assertTrue(en.contains("Feishu"));
        assertTrue(en.contains("invalidated"));
    }

    @Test
    public void feishuDingTalkAndTelegramReturnLocalizedStaleCardFeedbackOnDuplicateClick() {
        ChannelGateway gateway = new ChannelGateway();
        gateway.authorizeOwner("owner-1");

        CardCallbackCodec codec = new CardCallbackCodec();
        EscalationOptionCard card = EscalationOptionCard.builder()
                .cardId("card-w16-1")
                .escalationId("esc-w16-1")
                .expectedVersion(1L)
                .overrideScope("ONE_SHOT_FIX")
                .title("订单服务修复审批")
                .question("是否仅批准本次修复？")
                .options(Arrays.asList(
                        EscalationOptionCard.EscalationOption.builder()
                                .optionId("approve_once")
                                .label("仅批准本次修复（次日恢复只读）")
                                .overrideScope("ONE_SHOT_FIX")
                                .recommended(true)
                                .build(),
                        EscalationOptionCard.EscalationOption.builder()
                                .optionId("reject")
                                .label("拒绝")
                                .overrideScope("STANDARD")
                                .build()
                ))
                .build();
        EscalationOptionCard dingCard = card.toBuilder().cardId("card-w16-ding-2").build();
        gateway.publishEscalationCard(card);
        gateway.publishEscalationCard(dingCard);
        codec.registerCard(card);
        codec.registerCard(dingCard);
        String token = codec.encodeForCard(card, card.getOptions().get(0));
        String dingToken = codec.encodeForCard(dingCard, dingCard.getOptions().get(0));

        final AtomicReference<EscalationCallback> captured = new AtomicReference<EscalationCallback>();
        gateway.registerCallbackListener((c, cb, res) -> captured.set(cb));

        FeishuChannelAdapter feishu = new FeishuChannelAdapter(
                FeishuChannelConfig.builder()
                        .endpointId("ep-feishu")
                        .trustedOwnerIds(Collections.singletonList("owner-1"))
                        .build(),
                null,
                System::currentTimeMillis,
                codec
        );
        gateway.registerEndpoint(feishu.toChannelEndpoint());

        // 1. First click via Feishu succeeds and passes escalationId + expectedVersion + ONE_SHOT_FIX
        String feishuBody = "{\"header\":{\"event_type\":\"card.action.trigger\"},"
                + "\"event\":{\"operator\":{\"open_id\":\"owner-1\"},"
                + "\"action\":{\"value\":{\"token\":\"" + token + "\"}}}}";
        WebhookResponse first = feishu.handleWebhook(WebhookRequest.builder().rawBody(feishuBody).build(), gateway);
        assertEquals(200, first.getStatusCode());
        assertEquals(ChannelGateway.EscalationCallbackResult.Status.APPLIED, first.getCallbackResult().getStatus());
        assertNotNull(captured.get());
        assertEquals("esc-w16-1", captured.get().getEscalationId());
        assertEquals(1L, captured.get().getExpectedVersion());
        assertEquals("ONE_SHOT_FIX", captured.get().getOverrideScope());

        // 2. Stale click via Feishu returns localized cardInvalidated + ESCALATION_ALREADY_RESOLVED + true Feishu attribution
        WebhookResponse staleFeishu = feishu.handleWebhook(WebhookRequest.builder().rawBody(feishuBody).build(), gateway);
        assertEquals(ChannelGateway.EscalationCallbackResult.Status.IGNORED_DUPLICATE, staleFeishu.getCallbackResult().getStatus());
        assertTrue(staleFeishu.getBody().contains("ESCALATION_ALREADY_RESOLVED"));
        assertTrue(staleFeishu.getBody().contains("已由飞书处理"));
        assertTrue(staleFeishu.getBody().contains("当前卡片已失效"));

        // 3. Stale click via DingTalk (even on a separate card for the SAME escalationId) MUST cite 飞书, NOT 桌面端
        DingTalkChannelAdapter dingTalk = new DingTalkChannelAdapter(
                DingTalkChannelConfig.builder()
                        .endpointId("ep-dingtalk")
                        .trustedOwnerIds(Collections.singletonList("owner-1"))
                        .build(),
                null,
                System::currentTimeMillis,
                codec
        );
        gateway.registerEndpoint(dingTalk.toChannelEndpoint());
        String dingBody = "{\"senderStaffId\":\"owner-1\",\"text\":{\"content\":\"" + dingToken + "\"}}";
        WebhookResponse staleDing = dingTalk.handleWebhook(WebhookRequest.builder().rawBody(dingBody).build(), gateway);
        assertEquals(ChannelGateway.EscalationCallbackResult.Status.IGNORED_DUPLICATE, staleDing.getCallbackResult().getStatus());
        assertTrue(staleDing.getBody().contains("ESCALATION_ALREADY_RESOLVED"));
        assertTrue("DingTalk stale card must attribute Feishu: " + staleDing.getBody(), staleDing.getBody().contains("已由飞书处理"));
        assertTrue(staleDing.getBody().contains("当前卡片已失效"));

        // 4. Stale click via Telegram returns localized cardInvalidated + ESCALATION_ALREADY_RESOLVED citing 飞书
        TelegramChannelAdapter telegram = new TelegramChannelAdapter(
                TelegramChannelConfig.builder()
                        .endpointId("ep-telegram")
                        .botToken("123:test")
                        .answerCallbackQueries(false)
                        .trustedOwnerIds(Collections.singletonList("owner-1"))
                        .build(),
                null,
                System::currentTimeMillis,
                codec
        );
        gateway.registerEndpoint(telegram.toChannelEndpoint());
        String tgBody = "{\"callback_query\":{\"id\":\"q1\",\"from\":{\"id\":\"owner-1\"},\"message\":{\"chat\":{\"id\":\"100\"}},\"data\":\"" + token + "\"}}";
        WebhookResponse staleTg = telegram.handleWebhook(WebhookRequest.builder().rawBody(tgBody).build(), gateway);
        assertEquals(ChannelGateway.EscalationCallbackResult.Status.IGNORED_DUPLICATE, staleTg.getCallbackResult().getStatus());
        assertTrue(staleTg.getBody().contains("ESCALATION_ALREADY_RESOLVED"));
        assertTrue("Telegram stale card must attribute Feishu: " + staleTg.getBody(), staleTg.getBody().contains("已由飞书处理"));
        assertTrue(staleTg.getBody().contains("当前卡片已失效"));
    }
}

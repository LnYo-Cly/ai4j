package io.github.lnyocly.ai4j.plugin.channel;

import io.github.lnyocly.ai4j.ambient.channel.EscalationOptionCard;
import org.junit.Test;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class ChannelCryptoAndCodecTest {

    @Test
    public void constantTimeEqualsAndSignaturesBehaveDeterministically() {
        assertTrue(ChannelCryptoSupport.constantTimeEquals("secret-token", "secret-token"));
        assertFalse(ChannelCryptoSupport.constantTimeEquals("secret-token", "secret-tokeN"));
        assertFalse(ChannelCryptoSupport.constantTimeEquals("secret", null));
        assertFalse(ChannelCryptoSupport.constantTimeEquals(null, "secret"));

        String sig1 = ChannelCryptoSupport.feishuEventSignature("1700000000", "nonce1", "encKey", "{\"hello\":1}");
        String sig2 = ChannelCryptoSupport.feishuEventSignature("1700000000", "nonce1", "encKey", "{\"hello\":1}");
        assertEquals(64, sig1.length());
        assertEquals(sig1, sig2);

        String hookSign = ChannelCryptoSupport.feishuWebhookSign(1700000000L, "bot-secret");
        assertNotNull(hookSign);
        assertFalse(hookSign.isEmpty());

        String dingSign = ChannelCryptoSupport.dingTalkSign(1700000000123L, "SEC123");
        assertEquals(ChannelCryptoSupport.hmacSha256Base64("SEC123", "1700000000123\nSEC123"), dingSign);
    }

    @Test
    public void decryptsFeishuAesCbcPayload() throws Exception {
        String encryptKey = "my-feishu-encrypt-key";
        String plaintext = "{\"challenge\":\"abc-123\",\"type\":\"url_verification\",\"token\":\"vtok\"}";
        String encryptedBase64 = encryptFeishuAesCbc(encryptKey, plaintext);

        String decrypted = ChannelCryptoSupport.decryptFeishuAesCbc(encryptKey, encryptedBase64);
        assertEquals(plaintext, decrypted);
    }

    @Test
    public void cardCallbackCodecRespectsStrict64ByteLimitAndDecodesBothModes() {
        CardCallbackCodec codec = new CardCallbackCodec();

        String direct = codec.encode("card-1", "approve");
        assertTrue(direct.getBytes(StandardCharsets.UTF_8).length <= 64);
        CardCallbackCodec.CardOptionBinding directBinding = codec.decode(direct);
        assertNotNull(directBinding);
        assertEquals("card-1", directBinding.getCardId());
        assertEquals("approve", directBinding.getOptionId());

        String longCardId = "card_very_long_uuid_1234567890_abcdefghijklmnopqrstuvwxyz_0123456789";
        String longOptionId = "option_extremely_long_identifier_that_would_overflow_telegram_limit";
        String compact1 = codec.encode(longCardId, longOptionId);
        String compact2 = codec.encode(longCardId, longOptionId);
        assertEquals(compact1, compact2);
        assertTrue("Compact token must stay <= 64 bytes: " + compact1,
                compact1.getBytes(StandardCharsets.UTF_8).length <= 64);

        CardCallbackCodec.CardOptionBinding decodedCompact = codec.decode(compact1);
        assertNotNull(decodedCompact);
        assertEquals(longCardId, decodedCompact.getCardId());
        assertEquals(longOptionId, decodedCompact.getOptionId());

        EscalationOptionCard card = EscalationOptionCard.builder()
                .cardId(longCardId)
                .options(Arrays.asList(
                        EscalationOptionCard.EscalationOption.builder().optionId("opt_a").label("Option A").build(),
                        EscalationOptionCard.EscalationOption.builder().optionId("opt_b").label("Option B").build()
                ))
                .build();
        codec.registerCard(card);
        assertNull(codec.decode("   "));
        assertNull(codec.decode("unknown-prefix"));
    }

    @Test
    public void httpAndWebhookRequestHelpersWorkProperly() {
        Map<String, String> headers = new LinkedHashMap<String, String>();
        headers.put("X-Lark-Signature", "sig-val");
        WebhookRequest req = WebhookRequest.builder()
                .headers(headers)
                .queryParams(Collections.singletonMap("foo", "bar"))
                .rawBody("{}")
                .build();
        assertEquals("sig-val", req.header("x-lark-signature"));
        assertNull(req.header("missing"));
        assertEquals("bar", req.queryParam("foo"));
        assertEquals("https://open.feishu.cn", ChannelHttpSupport.stripTrailingSlashes("https://open.feishu.cn///"));
        assertNull(ChannelHttpSupport.trimToNull("   "));
        assertEquals("123", ChannelHttpSupport.stringMeta(Collections.<String, Object>singletonMap("k", 123), "k"));
    }

    public static String encryptFeishuAesCbc(String encryptKey, String plaintext) throws Exception {
        byte[] key = ChannelCryptoSupport.sha256Bytes(encryptKey);
        byte[] iv = new byte[]{1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16};
        Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
        byte[] encrypted = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
        byte[] combined = new byte[iv.length + encrypted.length];
        System.arraycopy(iv, 0, combined, 0, iv.length);
        System.arraycopy(encrypted, 0, combined, iv.length, encrypted.length);
        return Base64.getEncoder().encodeToString(combined);
    }
}

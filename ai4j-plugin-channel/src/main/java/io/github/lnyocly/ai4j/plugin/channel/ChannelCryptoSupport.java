package io.github.lnyocly.ai4j.plugin.channel;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;

/**
 * Shared JDK 8 cryptographic primitives for channel webhook verification and payload decryption.
 */
public final class ChannelCryptoSupport {

    private static final String HMAC_SHA256 = "HmacSHA256";
    private static final String SHA_256 = "SHA-256";
    private static final String AES = "AES";
    private static final String AES_CBC_PKCS5 = "AES/CBC/PKCS5Padding";
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private ChannelCryptoSupport() {
    }

    public static boolean constantTimeEquals(String expected, String actual) {
        if (expected == null || actual == null) {
            return false;
        }
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                actual.getBytes(StandardCharsets.UTF_8)
        );
    }

    public static String sha256Hex(String input) {
        String safe = input == null ? "" : input;
        try {
            MessageDigest digest = MessageDigest.getInstance(SHA_256);
            return toLowerHex(digest.digest(safe.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    public static byte[] sha256Bytes(String input) {
        String safe = input == null ? "" : input;
        try {
            MessageDigest digest = MessageDigest.getInstance(SHA_256);
            return digest.digest(safe.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    public static String hmacSha256Base64(String secret, String payload) {
        if (secret == null || secret.isEmpty()) {
            throw new IllegalArgumentException("secret must not be blank");
        }
        String safePayload = payload == null ? "" : payload;
        try {
            Mac mac = Mac.getInstance(HMAC_SHA256);
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), HMAC_SHA256));
            byte[] rawHmac = mac.doFinal(safePayload.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(rawHmac);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("HmacSHA256 calculation failed", ex);
        }
    }

    /**
     * Computes Feishu custom-bot webhook sign: Base64(HmacSHA256(key = timestamp + "\n" + secret, data = "")).
     */
    public static String feishuWebhookSign(long timestampSeconds, String secret) {
        if (secret == null || secret.isEmpty()) {
            throw new IllegalArgumentException("feishu webhook secret must not be blank");
        }
        String keyMaterial = timestampSeconds + "\n" + secret;
        try {
            Mac mac = Mac.getInstance(HMAC_SHA256);
            mac.init(new SecretKeySpec(keyMaterial.getBytes(StandardCharsets.UTF_8), HMAC_SHA256));
            byte[] rawHmac = mac.doFinal(new byte[0]);
            return Base64.getEncoder().encodeToString(rawHmac);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Feishu webhook sign failed", ex);
        }
    }

    /**
     * Computes Feishu event callback signature: SHA-256(timestamp + nonce + encryptKey + rawBody).
     */
    public static String feishuEventSignature(String timestamp, String nonce, String encryptKey, String rawBody) {
        StringBuilder sb = new StringBuilder();
        sb.append(timestamp == null ? "" : timestamp);
        sb.append(nonce == null ? "" : nonce);
        sb.append(encryptKey == null ? "" : encryptKey);
        sb.append(rawBody == null ? "" : rawBody);
        return sha256Hex(sb.toString());
    }

    /**
     * Decrypts a Feishu AES-256-CBC encrypted event payload where the first 16 decoded bytes are the IV.
     */
    public static String decryptFeishuAesCbc(String encryptKey, String encryptedBase64) {
        if (encryptKey == null || encryptKey.isEmpty()) {
            throw new IllegalArgumentException("encryptKey must not be blank");
        }
        if (encryptedBase64 == null || encryptedBase64.isEmpty()) {
            throw new IllegalArgumentException("encrypted payload must not be blank");
        }
        byte[] decoded = Base64.getDecoder().decode(encryptedBase64);
        if (decoded.length <= 16) {
            throw new IllegalArgumentException("encrypted Feishu payload is too short");
        }
        byte[] keyBytes = sha256Bytes(encryptKey);
        byte[] iv = Arrays.copyOfRange(decoded, 0, 16);
        byte[] cipherBytes = Arrays.copyOfRange(decoded, 16, decoded.length);
        try {
            Cipher cipher = Cipher.getInstance(AES_CBC_PKCS5);
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(keyBytes, AES), new IvParameterSpec(iv));
            return new String(cipher.doFinal(cipherBytes), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException ex) {
            throw new ChannelTransportException("Failed to decrypt Feishu webhook payload", ex);
        }
    }

    /**
     * Computes DingTalk timestamp-bound HMAC-SHA256 signature: Base64(HmacSHA256(secret, timestamp + "\n" + secret)).
     */
    public static String dingTalkSign(long timestampMillis, String secret) {
        return hmacSha256Base64(secret, timestampMillis + "\n" + secret);
    }

    public static String urlEncodeUtf8(String value) {
        if (value == null) {
            return "";
        }
        try {
            return URLEncoder.encode(value, "UTF-8");
        } catch (Exception ex) {
            throw new IllegalStateException("UTF-8 encoding unavailable", ex);
        }
    }

    public static String toLowerHex(byte[] bytes) {
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            out[i * 2] = HEX[v >>> 4];
            out[i * 2 + 1] = HEX[v & 0x0F];
        }
        return new String(out);
    }
}

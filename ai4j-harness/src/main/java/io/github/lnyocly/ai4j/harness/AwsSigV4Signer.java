package io.github.lnyocly.ai4j.harness;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.TreeMap;

/**
 * Pure Java 8 AWS Signature Version 4 ({@code AWS4-HMAC-SHA256}) request signer
 * for S3 / MinIO compatible object storage with zero external SDK dependencies.
 */
final class AwsSigV4Signer {

    private static final String ALGORITHM = "AWS4-HMAC-SHA256";
    private static final String HMAC_SHA256 = "HmacSHA256";
    private static final String SERVICE_S3 = "s3";
    private static final String TERMINATOR = "aws4_request";
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private AwsSigV4Signer() {
    }

    static Map<String, String> signHeaders(String method,
                                           String canonicalUri,
                                           String canonicalQuery,
                                           String hostHeader,
                                           String region,
                                           String accessKey,
                                           String secretKey,
                                           String sessionToken,
                                           String contentType,
                                           byte[] payload,
                                           long timestampEpochMs) {
        String amzDate = formatAmzDate(timestampEpochMs);
        String dateStamp = amzDate.substring(0, 8);
        String payloadHash = HarnessBlobKeys.sha256Hex(payload == null ? new byte[0] : payload);

        TreeMap<String, String> canonicalHeaders = new TreeMap<String, String>();
        canonicalHeaders.put("host", hostHeader.trim());
        canonicalHeaders.put("x-amz-content-sha256", payloadHash);
        canonicalHeaders.put("x-amz-date", amzDate);
        if (contentType != null && !contentType.trim().isEmpty()) {
            canonicalHeaders.put("content-type", contentType.trim());
        }
        if (sessionToken != null && !sessionToken.trim().isEmpty()) {
            canonicalHeaders.put("x-amz-security-token", sessionToken.trim());
        }

        StringBuilder canonicalHeaderStr = new StringBuilder();
        StringBuilder signedHeadersStr = new StringBuilder();
        for (Map.Entry<String, String> entry : canonicalHeaders.entrySet()) {
            if (signedHeadersStr.length() > 0) {
                signedHeadersStr.append(';');
            }
            signedHeadersStr.append(entry.getKey());
            canonicalHeaderStr.append(entry.getKey()).append(':')
                    .append(collapseSpaces(entry.getValue())).append('\n');
        }
        String signedHeaders = signedHeadersStr.toString();

        String encodedUri = encodeUriPath(canonicalUri);
        String query = canonicalQuery == null ? "" : canonicalQuery;
        String canonicalRequest = method.toUpperCase(Locale.ROOT) + '\n'
                + encodedUri + '\n'
                + query + '\n'
                + canonicalHeaderStr.toString() + '\n'
                + signedHeaders + '\n'
                + payloadHash;

        String credentialScope = dateStamp + "/" + region + "/" + SERVICE_S3 + "/" + TERMINATOR;
        String stringToSign = ALGORITHM + '\n'
                + amzDate + '\n'
                + credentialScope + '\n'
                + HarnessBlobKeys.sha256Hex(canonicalRequest.getBytes(StandardCharsets.UTF_8));

        byte[] signingKey = deriveSigningKey(secretKey, dateStamp, region, SERVICE_S3);
        String signature = toHex(hmacSha256(signingKey, stringToSign.getBytes(StandardCharsets.UTF_8)));

        String authorization = ALGORITHM
                + " Credential=" + accessKey + "/" + credentialScope
                + ", SignedHeaders=" + signedHeaders
                + ", Signature=" + signature;

        Map<String, String> headers = new LinkedHashMap<String, String>();
        headers.put("Host", hostHeader.trim());
        headers.put("x-amz-date", amzDate);
        headers.put("x-amz-content-sha256", payloadHash);
        if (contentType != null && !contentType.trim().isEmpty()) {
            headers.put("Content-Type", contentType.trim());
        }
        if (sessionToken != null && !sessionToken.trim().isEmpty()) {
            headers.put("x-amz-security-token", sessionToken.trim());
        }
        headers.put("Authorization", authorization);
        return headers;
    }

    static String encodeUriPath(String path) {
        if (path == null || path.isEmpty()) {
            return "/";
        }
        StringBuilder sb = new StringBuilder();
        byte[] utf8 = path.getBytes(StandardCharsets.UTF_8);
        for (int i = 0; i < utf8.length; i++) {
            int b = utf8[i] & 0xFF;
            if ((b >= 'A' && b <= 'Z') || (b >= 'a' && b <= 'z') || (b >= '0' && b <= '9')
                    || b == '-' || b == '_' || b == '.' || b == '~' || b == '/') {
                sb.append((char) b);
            } else {
                sb.append('%');
                sb.append(Character.toUpperCase(HEX[b >>> 4]));
                sb.append(Character.toUpperCase(HEX[b & 0x0F]));
            }
        }
        if (sb.length() == 0 || sb.charAt(0) != '/') {
            sb.insert(0, '/');
        }
        return sb.toString();
    }

    private static byte[] deriveSigningKey(String secretKey,
                                           String dateStamp,
                                           String region,
                                           String service) {
        byte[] kSecret = ("AWS4" + secretKey).getBytes(StandardCharsets.UTF_8);
        byte[] kDate = hmacSha256(kSecret, dateStamp.getBytes(StandardCharsets.UTF_8));
        byte[] kRegion = hmacSha256(kDate, region.getBytes(StandardCharsets.UTF_8));
        byte[] kService = hmacSha256(kRegion, service.getBytes(StandardCharsets.UTF_8));
        return hmacSha256(kService, TERMINATOR.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] hmacSha256(byte[] key, byte[] data) {
        try {
            Mac mac = Mac.getInstance(HMAC_SHA256);
            mac.init(new SecretKeySpec(key, HMAC_SHA256));
            return mac.doFinal(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 unavailable", e);
        }
    }

    private static String formatAmzDate(long timestampEpochMs) {
        SimpleDateFormat fmt = new SimpleDateFormat("yyyyMMdd'T'HHmmss'Z'", Locale.ROOT);
        fmt.setTimeZone(TimeZone.getTimeZone("UTC"));
        return fmt.format(new Date(timestampEpochMs));
    }

    private static String collapseSpaces(String value) {
        String trimmed = value.trim();
        StringBuilder sb = new StringBuilder(trimmed.length());
        boolean inSpace = false;
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c == ' ' || c == '\t') {
                if (!inSpace) {
                    sb.append(' ');
                    inSpace = true;
                }
            } else {
                sb.append(c);
                inSpace = false;
            }
        }
        return sb.toString();
    }

    private static String toHex(byte[] bytes) {
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            out[i * 2] = HEX[v >>> 4];
            out[i * 2 + 1] = HEX[v & 0x0F];
        }
        return new String(out);
    }
}

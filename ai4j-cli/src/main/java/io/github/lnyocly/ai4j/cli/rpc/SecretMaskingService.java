package io.github.lnyocly.ai4j.cli.rpc;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Built-in technical secret and optional PII masking service ({@code builtin-secret-mask}).
 *
 * <p>Masks captured tool outputs and persisted trajectory summaries while keeping the last 4
 * characters of matched tokens for debuggability (e.g. {@code sk-****abcd}). Never mutates
 * workspace files on disk.</p>
 */
public final class SecretMaskingService {

    // High-confidence technical secrets (enabled by default)
    private static final Pattern PEM_PRIVATE_KEY_PATTERN = Pattern.compile(
            "-----BEGIN ([A-Z0-9 ]*PRIVATE KEY)-----[\\s\\S]*?-----END \\1-----");
    private static final Pattern BEARER_JWT_PATTERN = Pattern.compile(
            "(?i)(Bearer\\s+)(eyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{4,})");
    private static final Pattern BEARER_GENERIC_PATTERN = Pattern.compile(
            "(?i)(Bearer\\s+)([A-Za-z0-9._~+/=-]{8,})");
    private static final Pattern SK_TOKEN_PATTERN = Pattern.compile(
            "(?<![A-Za-z0-9_-])(sk-(?:proj-|ant-|or-)?)[A-Za-z0-9_-]{12,}");
    private static final Pattern GITHUB_TOKEN_PATTERN = Pattern.compile(
            "(?<![A-Za-z0-9_])(ghp_|gho_|ghu_|ghs_|ghr_|github_pat_)[A-Za-z0-9_]{16,}");
    private static final Pattern AWS_KEY_PATTERN = Pattern.compile(
            "(?<![A-Za-z0-9])(AKIA)[0-9A-Z]{16}(?![A-Za-z0-9])");
    private static final Pattern AI4J_DEVICE_TOKEN_PATTERN = Pattern.compile(
            "(?<![A-Za-z0-9_-])(ai4j_(?:dev|pair)_)[A-Za-z0-9_-]{10,}");
    private static final Pattern KEY_VALUE_SECRET_PATTERN = Pattern.compile(
            "(?i)\\b((?:[A-Za-z0-9_.-]*[_-])?(?:password|passwd|pwd|api_?key|api-key|secret_?key|access_?token|auth_?token|client_?secret|device_?token|device-token|pairing_?token|pairing-token|bot_?token|app_?secret|webhook_?secret|encrypt_?key|bearer_?token|refresh_?token))(['\"]?\\s*[:=]\\s*)(['\"]?)([^\\s'\",;}{\\]\\)]{6,})\\3");

    // Optional PII patterns (disabled by default; active only when piiMaskEnabled == true)
    private static final Pattern CN_ID_CARD_PATTERN = Pattern.compile(
            "(?<![0-9A-Za-z])([1-9]\\d{5}(?:19|20)\\d{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\\d|3[01])\\d{3}[\\dXx])(?![0-9A-Za-z])");
    private static final Pattern BANK_CARD_PATTERN = Pattern.compile(
            "(?<!\\d)(\\d{16,19})(?!\\d)");
    private static final Pattern CN_MOBILE_PATTERN = Pattern.compile(
            "(?<!\\d)(1[3-9]\\d{9})(?!\\d)");
    private static final Pattern EMAIL_PATTERN = Pattern.compile(
            "(?<![A-Za-z0-9._%+-])([A-Za-z0-9._%+-]{1,64})@([A-Za-z0-9.-]+\\.[A-Za-z]{2,})(?![A-Za-z0-9.-])");

    private volatile boolean secretMaskEnabled = true;
    private volatile boolean piiMaskEnabled = false;

    public SecretMaskingService() {
    }

    public SecretMaskingService(boolean secretMaskEnabled, boolean piiMaskEnabled) {
        this.secretMaskEnabled = secretMaskEnabled;
        this.piiMaskEnabled = piiMaskEnabled;
    }

    public static String mask(String text, boolean maskPii) {
        return new SecretMaskingService(true, maskPii).mask(text);
    }

    public void configure(boolean secretMaskEnabled, boolean piiMaskEnabled) {
        this.secretMaskEnabled = secretMaskEnabled;
        this.piiMaskEnabled = piiMaskEnabled;
    }

    public boolean isSecretMaskEnabled() {
        return secretMaskEnabled;
    }

    public boolean isPiiMaskEnabled() {
        return piiMaskEnabled;
    }

    public String mask(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String result = text;
        if (secretMaskEnabled) {
            result = maskTechnicalSecrets(result);
        }
        if (piiMaskEnabled) {
            result = maskPii(result);
        }
        return result;
    }

    private static String maskTechnicalSecrets(String input) {
        String s = input;
        // 1. PEM private keys
        s = PEM_PRIVATE_KEY_PATTERN.matcher(s).replaceAll(
                "-----BEGIN $1-----\n****REDACTED****\n-----END $1-----");
        // 2. Bearer JWT
        s = replaceWithMask(BEARER_JWT_PATTERN, s, new MatchMasker() {
            @Override
            public String maskMatch(Matcher m) {
                return m.group(1) + "****" + last4(m.group(2));
            }
        });
        // 2b. Generic Bearer tokens (e.g. device tokens / API bearer credentials)
        s = replaceWithMask(BEARER_GENERIC_PATTERN, s, new MatchMasker() {
            @Override
            public String maskMatch(Matcher m) {
                String token = m.group(2);
                if (token == null || token.contains("****")) {
                    return m.group(0);
                }
                return m.group(1) + "****" + last4(token);
            }
        });
        // 3. sk-* API keys
        s = replaceWithMask(SK_TOKEN_PATTERN, s, new MatchMasker() {
            @Override
            public String maskMatch(Matcher m) {
                String full = m.group(0);
                if (full.contains("****")) {
                    return full;
                }
                return m.group(1) + "****" + last4(full);
            }
        });
        // 4. GitHub tokens
        s = replaceWithMask(GITHUB_TOKEN_PATTERN, s, new MatchMasker() {
            @Override
            public String maskMatch(Matcher m) {
                String full = m.group(0);
                if (full.contains("****")) {
                    return full;
                }
                return m.group(1) + "****" + last4(full);
            }
        });
        // 5. AWS Access Key IDs
        s = replaceWithMask(AWS_KEY_PATTERN, s, new MatchMasker() {
            @Override
            public String maskMatch(Matcher m) {
                String full = m.group(0);
                return m.group(1) + "****" + last4(full);
            }
        });
        // 5b. AI4J paired device / pairing tokens
        s = replaceWithMask(AI4J_DEVICE_TOKEN_PATTERN, s, new MatchMasker() {
            @Override
            public String maskMatch(Matcher m) {
                String full = m.group(0);
                if (full.contains("****")) {
                    return full;
                }
                return m.group(1) + "****" + last4(full);
            }
        });
        // 6. password=... / api_key=... / JSON secret fields
        s = replaceWithMask(KEY_VALUE_SECRET_PATTERN, s, new MatchMasker() {
            @Override
            public String maskMatch(Matcher m) {
                String val = m.group(4);
                if (val == null || val.contains("****") || val.startsWith("${") || val.startsWith("$")) {
                    return m.group(0);
                }
                return m.group(1) + m.group(2) + m.group(3) + "****" + last4(val) + m.group(3);
            }
        });
        return s;
    }

    private static String maskPii(String input) {
        String s = input;
        // 1. 18-digit CN ID card first (before 16-19 digit bank card)
        s = replaceWithMask(CN_ID_CARD_PATTERN, s, new MatchMasker() {
            @Override
            public String maskMatch(Matcher m) {
                return "**************" + last4(m.group(1));
            }
        });
        // 2. Bank card (16-19 digits)
        s = replaceWithMask(BANK_CARD_PATTERN, s, new MatchMasker() {
            @Override
            public String maskMatch(Matcher m) {
                return "****-****-****-" + last4(m.group(1));
            }
        });
        // 3. CN mobile number
        s = replaceWithMask(CN_MOBILE_PATTERN, s, new MatchMasker() {
            @Override
            public String maskMatch(Matcher m) {
                String num = m.group(1);
                return num.substring(0, 3) + "****" + last4(num);
            }
        });
        // 4. Email address
        s = replaceWithMask(EMAIL_PATTERN, s, new MatchMasker() {
            @Override
            public String maskMatch(Matcher m) {
                String local = m.group(1);
                String domain = m.group(2);
                String prefix = local.isEmpty() ? "" : local.substring(0, 1);
                return prefix + "***@" + domain;
            }
        });
        return s;
    }

    private static String last4(String value) {
        if (value == null || value.length() <= 4) {
            return value == null ? "" : value;
        }
        return value.substring(value.length() - 4);
    }

    private interface MatchMasker {
        String maskMatch(Matcher matcher);
    }

    private static String replaceWithMask(Pattern pattern, String input, MatchMasker masker) {
        Matcher matcher = pattern.matcher(input);
        StringBuffer sb = new StringBuffer();
        boolean found = false;
        while (matcher.find()) {
            found = true;
            matcher.appendReplacement(sb, Matcher.quoteReplacement(masker.maskMatch(matcher)));
        }
        if (!found) {
            return input;
        }
        matcher.appendTail(sb);
        return sb.toString();
    }
}

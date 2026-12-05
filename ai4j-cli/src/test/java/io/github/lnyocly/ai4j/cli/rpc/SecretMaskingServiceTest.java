package io.github.lnyocly.ai4j.cli.rpc;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class SecretMaskingServiceTest {

    @Test
    public void testMasksHighConfidenceTechnicalSecretsKeepingLast4() {
        SecretMaskingService masker = new SecretMaskingService();
        assertTrue(masker.isSecretMaskEnabled());
        assertFalse(masker.isPiiMaskEnabled());

        String sample = "OPENAI_KEY=sk-1234567890abcdefghijABCD\n"
                + "GH_TOKEN=ghp_0123456789abcdefghijklMNOP\n"
                + "AWS=AKIAIOSFODNN7EXAMPLE\n"
                + "Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.abcDEF123456WXYZ\n"
                + "db_password=superSecretPass9876\n"
                + "api_key: 'mySecretToken4321'\n"
                + "-----BEGIN RSA PRIVATE KEY-----\nMIIEpAIBAAKCAQEAtestkeydata\n-----END RSA PRIVATE KEY-----\n"
                + "contact=alice@example.com phone=13812345678";

        String masked = masker.mask(sample);

        assertTrue(masked.contains("sk-****ABCD"));
        assertFalse(masked.contains("1234567890abcdefghij"));
        assertTrue(masked.contains("ghp_****MNOP"));
        assertFalse(masked.contains("0123456789abcdefghijkl"));
        assertTrue(masked.contains("AKIA****MPLE"));
        assertFalse(masked.contains("IOSFODNN7EXA"));
        assertTrue(masked.contains("Bearer ****WXYZ"));
        assertFalse(masked.contains("eyJhbGciOiJIUzI1NiJ9"));
        assertTrue(masked.contains("password=****9876"));
        assertFalse(masked.contains("superSecretPass"));
        assertTrue(masked.contains("api_key: '****4321'"));
        assertTrue(masked.contains("****REDACTED****"));
        assertFalse(masked.contains("MIIEpAIBAAKCAQEAtestkeydata"));

        // PII must NOT be masked when piiMaskEnabled == false
        assertTrue(masked.contains("alice@example.com"));
        assertTrue(masked.contains("13812345678"));
    }

    @Test
    public void testOptionalPiiMaskingAndDisableToggle() {
        SecretMaskingService piiMasker = new SecretMaskingService(true, true);
        String piiSample = "phone=13812345678 id=110105199001011234 email=alice@example.com card=6222021234567890123";
        String masked = piiMasker.mask(piiSample);

        assertTrue(masked.contains("138****5678"));
        assertFalse(masked.contains("13812345678"));
        assertTrue(masked.contains("**************1234"));
        assertFalse(masked.contains("110105199001011234"));
        assertTrue(masked.contains("a***@example.com"));
        assertFalse(masked.contains("alice@example.com"));
        assertTrue(masked.contains("****-****-****-0123"));
        assertFalse(masked.contains("6222021234567890123"));

        // Disabling both leaves text unchanged
        SecretMaskingService disabled = new SecretMaskingService(false, false);
        String raw = "sk-1234567890abcdefghijABCD 13812345678";
        assertEquals(raw, disabled.mask(raw));
    }
}

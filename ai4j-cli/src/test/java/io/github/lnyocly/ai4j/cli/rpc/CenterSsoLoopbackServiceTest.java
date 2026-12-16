package io.github.lnyocly.ai4j.cli.rpc;

import org.junit.Assert;
import org.junit.Test;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.Map;

/**
 * Verifies ephemeral {@code 127.0.0.1} loopback SSO callback capture and state CSRF protection.
 */
public class CenterSsoLoopbackServiceTest {

    @Test
    public void loopbackCapturesValidSsoCodeAndRejectsStateMismatch() throws Exception {
        CenterSsoLoopbackService service = new CenterSsoLoopbackService(60_000L);
        try {
            // 1. State mismatch fails closed with 400 and ERROR status
            Map<String, Object> badFlow = service.startFlow(
                    "https://hub.example.internal", "/api/harness", "acme", "auth-hub-oidc");
            String badFlowId = String.valueOf(badFlow.get("flowId"));
            String badRedirect = String.valueOf(badFlow.get("redirectUri"));
            Assert.assertTrue(badRedirect.startsWith("http://127.0.0.1:"));
            Assert.assertEquals("PENDING", service.pollFlow(badFlowId).get("status"));

            int badStatus = httpGetStatus(badRedirect + "?code=sso_fake&state=wrong-state");
            Assert.assertEquals(400, badStatus);
            Map<String, Object> badPolled = service.pollFlow(badFlowId);
            Assert.assertEquals("ERROR", badPolled.get("status"));
            Assert.assertNull(badPolled.get("ssoCode"));

            // 2. Valid callback captures sso_code and transitions to COMPLETED
            Map<String, Object> goodFlow = service.startFlow(
                    "https://hub.example.internal", "/api/harness", "acme", "auth-hub-proxy");
            String goodFlowId = String.valueOf(goodFlow.get("flowId"));
            String goodState = String.valueOf(goodFlow.get("state"));
            String goodRedirect = String.valueOf(goodFlow.get("redirectUri"));
            String authorizeUrl = String.valueOf(goodFlow.get("authorizeUrl"));
            Assert.assertTrue("Proxy provider should target /auth/proxy/session",
                    authorizeUrl.contains("/api/harness/auth/proxy/session?client=desktop"));

            int okStatus = httpGetStatus(goodRedirect
                    + "?code=" + URLEncoder.encode("sso_valid_xyz", "UTF-8")
                    + "&state=" + URLEncoder.encode(goodState, "UTF-8"));
            Assert.assertEquals(200, okStatus);
            Map<String, Object> goodPolled = service.pollFlow(goodFlowId);
            Assert.assertEquals("COMPLETED", goodPolled.get("status"));
            Assert.assertEquals("sso_valid_xyz", goodPolled.get("ssoCode"));
        } finally {
            service.closeAll();
        }
    }

    private static int httpGetStatus(String url) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(3_000);
        conn.setReadTimeout(3_000);
        try {
            return conn.getResponseCode();
        } finally {
            conn.disconnect();
        }
    }
}

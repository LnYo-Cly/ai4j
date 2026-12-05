package io.github.lnyocly.ai4j.systemone;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.lnyocly.ai4j.exception.AiAuthException;
import io.github.lnyocly.ai4j.service.ISystemOneService;
import io.github.lnyocly.ai4j.systemone.entity.NoulCriteria;
import io.github.lnyocly.ai4j.systemone.entity.SystemOneRequest;
import io.github.lnyocly.ai4j.systemone.entity.SystemOneResponse;
import okhttp3.OkHttpClient;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Contract & adversarial tests for the 7-vendor SystemOne decision-model adapter layer,
 * strict JSON response validation, retry/timeout semantics, and unified {@code probe()}.
 */
public class SystemOneMultiVendorAdapterTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private MockWebServer server;
    private SystemOneServiceFactory factory;

    @Before
    public void setUp() throws Exception {
        server = new MockWebServer();
        server.start();
        factory = new SystemOneServiceFactory(new OkHttpClient());
    }

    @After
    public void tearDown() throws Exception {
        server.shutdown();
    }

    private static SystemOneRequest fullMixedRequest() {
        Map<String, Object> routeCriteria = new LinkedHashMap<String, Object>();
        routeCriteria.put("approve", "Safe to approve");
        routeCriteria.put("reject", "Unsafe to approve");

        return SystemOneRequest.builder()
                .state(Collections.singletonMap("change", "update README typo"))
                .choice("route", "Choose decision", routeCriteria)
                .score("quality", "Rate quality", Arrays.<Object>asList("low", "medium", "high"))
                .noul("is_risky", "Is this risky?", new NoulCriteria("Risky", "Safe"))
                .build();
    }

    private static String validAnswersJson() {
        return "{\"answers\":{"
                + "\"route\":{\"type\":\"choice\",\"choice\":\"approve\",\"confidence\":0.94,\"probabilities\":{\"approve\":0.94,\"reject\":0.06}},"
                + "\"quality\":{\"type\":\"score\",\"score\":2,\"confidence\":0.88},"
                + "\"is_risky\":{\"type\":\"noul\",\"noul\":0.08,\"confidence\":0.92}"
                + "}}";
    }

    @Test
    public void shouldSupportTypeSafeNativeVendorAndProbe() throws Exception {
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("{\"model\":\"jev-latest\"," + validAnswersJson().substring(1)));
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("{\"model\":\"jev-latest\",\"answers\":{\"health_check\":{\"type\":\"choice\",\"choice\":\"ok\",\"confidence\":0.99}}}"));

        SystemOneProviderSpec spec = SystemOneProviderSpec.builder()
                .vendor(DecisionsVendor.TYPESAFE)
                .baseUrl(server.url("/v1").toString())
                .apiKey("ts-demo-token-1234")
                .model("jev-latest")
                .build();

        SystemOneResponse response = factory.create(spec).evaluate(fullMixedRequest());
        Assert.assertEquals("approve", response.choice("route"));
        Assert.assertEquals(2.0, response.score("quality"), 1e-6);
        Assert.assertEquals(0.08, response.noul("is_risky"), 1e-6);

        RecordedRequest evalReq = server.takeRequest(1, TimeUnit.SECONDS);
        Assert.assertEquals("/v1/systemone", evalReq.getPath());
        Assert.assertEquals("Bearer ts-demo-token-1234", evalReq.getHeader("Authorization"));

        SystemOneProbeResult probe = factory.probe(spec);
        Assert.assertTrue(probe.isOk());
        Assert.assertEquals(DecisionsVendor.TYPESAFE, probe.getVendor());
        Assert.assertEquals(200, probe.getStatusCode());
        Assert.assertEquals("jev-latest", probe.getModel());
    }

    @Test
    public void shouldSupportDecisionsHttpVendorWithDefaultAndExplicitUrl() throws Exception {
        // Default /v1/decisions with HA "decisions" envelope alias
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("{\"model\":\"ha-decider-v1\",\"decisions\":{"
                        + "\"route\":{\"type\":\"choice\",\"choice\":\"approve\",\"confidence\":0.91},"
                        + "\"quality\":{\"type\":\"score\",\"score\":1,\"confidence\":0.82},"
                        + "\"is_risky\":{\"type\":\"noul\",\"noul\":0.15}"
                        + "},\"usage\":{\"input_tokens\":42,\"output_tokens\":18}}"));

        SystemOneProviderSpec spec = SystemOneProviderSpec.builder()
                .vendor(DecisionsVendor.DECISIONS_HTTP)
                .baseUrl(server.url("/").toString())
                .apiKey("dh-token-5678")
                .model("ha-decider-v1")
                .headers(Collections.singletonMap("X-Custom-Trace", "trace-1"))
                .build();

        SystemOneResponse response = factory.create(spec).evaluate(fullMixedRequest());
        Assert.assertEquals("ha-decider-v1", response.getModel());
        Assert.assertEquals("approve", response.choice("route"));
        Assert.assertEquals(1.0, response.score("quality"), 1e-6);
        Assert.assertEquals("medium", response.getAnswers().get("quality").getLegend().get("1"));
        Assert.assertEquals(0.85, response.confidence("is_risky"), 1e-6);
        Assert.assertEquals(Long.valueOf(42L), response.getUsage().getInputTokens());

        RecordedRequest recorded = server.takeRequest(1, TimeUnit.SECONDS);
        Assert.assertEquals("/v1/decisions", recorded.getPath());
        Assert.assertEquals("Bearer dh-token-5678", recorded.getHeader("Authorization"));
        Assert.assertEquals("trace-1", recorded.getHeader("X-Custom-Trace"));

        // Explicit custom full /custom/decisions endpoint
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("{\"answers\":{\"health_check\":{\"type\":\"choice\",\"choice\":\"ok\",\"confidence\":0.97}}}"));
        SystemOneProviderSpec customEndpointSpec = spec.toBuilder()
                .baseUrl(server.url("/custom/decisions").toString())
                .build();
        SystemOneProbeResult probe = factory.probe(customEndpointSpec);
        Assert.assertTrue(probe.isOk());
        RecordedRequest customReq = server.takeRequest(1, TimeUnit.SECONDS);
        Assert.assertEquals("/custom/decisions", customReq.getPath());

        // Parameterized decisions-http URL preserves query string without corrupting path
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("{\"answers\":{\"health_check\":{\"type\":\"choice\",\"choice\":\"ok\",\"confidence\":0.96}}}"));
        SystemOneProviderSpec queryEndpointSpec = spec.toBuilder()
                .baseUrl(server.url("/v1/decisions?tenant=alpha").toString())
                .build();
        SystemOneProbeResult queryProbe = factory.probe(queryEndpointSpec);
        Assert.assertTrue(queryProbe.isOk());
        RecordedRequest queryReq = server.takeRequest(1, TimeUnit.SECONDS);
        Assert.assertEquals("/v1/decisions?tenant=alpha", queryReq.getPath());
    }

    @Test
    public void shouldSupportOpenAiCompatibleOpenRouterAndPerplexityVendors() throws Exception {
        String openAiEnvelope = "{\"id\":\"chatcmpl-1\",\"model\":\"gpt-4o-mini\",\"choices\":[{\"index\":0,"
                + "\"message\":{\"role\":\"assistant\",\"content\":" + MAPPER.writeValueAsString(validAnswersJson()) + "},"
                + "\"finish_reason\":\"stop\"}],\"usage\":{\"prompt_tokens\":120,\"completion_tokens\":35,\"total_tokens\":155}}";

        // 1. OpenAI-Compatible (with trailing /v1 normalized cleanly)
        server.enqueue(new MockResponse().setHeader("Content-Type", "application/json").setBody(openAiEnvelope));
        SystemOneProviderSpec openAiSpec = SystemOneProviderSpec.builder()
                .vendor(DecisionsVendor.OPENAI_COMPATIBLE)
                .baseUrl(server.url("/v1").toString())
                .apiKey("oai-token-1111")
                .model("gpt-4o-mini")
                .build();
        SystemOneResponse openAiResp = factory.create(openAiSpec).evaluate(fullMixedRequest());
        Assert.assertEquals("approve", openAiResp.choice("route"));
        Assert.assertEquals(Long.valueOf(120L), openAiResp.getUsage().getInputTokens());
        RecordedRequest openAiReq = server.takeRequest(1, TimeUnit.SECONDS);
        Assert.assertEquals("/v1/chat/completions", openAiReq.getPath());
        Assert.assertEquals("Bearer oai-token-1111", openAiReq.getHeader("Authorization"));
        JsonNode openAiBody = MAPPER.readTree(openAiReq.getBody().readUtf8());
        Assert.assertEquals("json_object", openAiBody.path("response_format").path("type").asText());

        // 2. OpenRouter (with /api/v1 baseUrl normalized cleanly + custom headers)
        server.enqueue(new MockResponse().setHeader("Content-Type", "application/json").setBody(openAiEnvelope));
        SystemOneProviderSpec openRouterSpec = SystemOneProviderSpec.builder()
                .vendor(DecisionsVendor.OPENROUTER)
                .baseUrl(server.url("/api/v1").toString())
                .apiKey("or-token-2222")
                .model("openai/gpt-4o-mini")
                .headers(Collections.singletonMap("X-Title", "ai4j-harness"))
                .build();
        SystemOneResponse openRouterResp = factory.create(openRouterSpec).evaluate(fullMixedRequest());
        Assert.assertEquals("approve", openRouterResp.choice("route"));
        RecordedRequest openRouterReq = server.takeRequest(1, TimeUnit.SECONDS);
        Assert.assertEquals("/api/v1/chat/completions", openRouterReq.getPath());
        Assert.assertEquals("ai4j-harness", openRouterReq.getHeader("X-Title"));

        // 3. Perplexity (official endpoint rewrites /v1/chat/completions -> /chat/completions and omits response_format)
        server.enqueue(new MockResponse().setHeader("Content-Type", "application/json").setBody(openAiEnvelope));
        SystemOneProviderSpec perplexitySpec = SystemOneProviderSpec.builder()
                .vendor(DecisionsVendor.PERPLEXITY)
                .baseUrl(server.url("/").toString())
                .apiKey("pplx-token-3333")
                .model("sonar")
                .build();
        SystemOneResponse pplxResp = factory.create(perplexitySpec).evaluate(fullMixedRequest());
        Assert.assertEquals("approve", pplxResp.choice("route"));
        RecordedRequest pplxReq = server.takeRequest(1, TimeUnit.SECONDS);
        Assert.assertEquals("/chat/completions", pplxReq.getPath());
        JsonNode pplxBody = MAPPER.readTree(pplxReq.getBody().readUtf8());
        Assert.assertTrue(pplxBody.path("response_format").isMissingNode());
    }

    @Test
    public void shouldSupportAnthropicAndGoogleGeminiVendors() throws Exception {
        // 1. Anthropic Messages API (handles fenced JSON block cleanly)
        String fenced = "```json\n" + validAnswersJson() + "\n```";
        String anthropicRespJson = "{\"id\":\"msg_1\",\"type\":\"message\",\"role\":\"assistant\","
                + "\"model\":\"claude-3-5-haiku-latest\","
                + "\"content\":[{\"type\":\"text\",\"text\":" + MAPPER.writeValueAsString(fenced) + "}],"
                + "\"usage\":{\"input_tokens\":88,\"output_tokens\":29}}";
        server.enqueue(new MockResponse().setHeader("Content-Type", "application/json").setBody(anthropicRespJson));

        SystemOneProviderSpec anthropicSpec = SystemOneProviderSpec.builder()
                .vendor(DecisionsVendor.ANTHROPIC)
                .baseUrl(server.url("/v1").toString())
                .apiKey("anth-token-4444")
                .model("claude-3-5-haiku-latest")
                .build();
        SystemOneResponse anthResp = factory.create(anthropicSpec).evaluate(fullMixedRequest());
        Assert.assertEquals("approve", anthResp.choice("route"));
        Assert.assertEquals(Long.valueOf(88L), anthResp.getUsage().getInputTokens());
        RecordedRequest anthReq = server.takeRequest(1, TimeUnit.SECONDS);
        Assert.assertEquals("/v1/messages", anthReq.getPath());
        Assert.assertEquals("anth-token-4444", anthReq.getHeader("x-api-key"));

        // 2. Google Gemini API
        String geminiRespJson = "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":"
                + MAPPER.writeValueAsString(validAnswersJson())
                + "}]},\"finishReason\":\"STOP\"}],"
                + "\"usageMetadata\":{\"promptTokenCount\":77,\"candidatesTokenCount\":22}}";
        server.enqueue(new MockResponse().setHeader("Content-Type", "application/json").setBody(geminiRespJson));

        SystemOneProviderSpec googleSpec = SystemOneProviderSpec.builder()
                .vendor(DecisionsVendor.GOOGLE)
                .baseUrl(server.url("/v1beta").toString())
                .apiKey("goog-token-5555")
                .model("gemini-2.5-flash")
                .build();
        SystemOneResponse googleResp = factory.create(googleSpec).evaluate(fullMixedRequest());
        Assert.assertEquals("approve", googleResp.choice("route"));
        Assert.assertEquals(2.0, googleResp.score("quality"), 1e-6);
        Assert.assertEquals(Long.valueOf(77L), googleResp.getUsage().getInputTokens());
        RecordedRequest googleReq = server.takeRequest(1, TimeUnit.SECONDS);
        Assert.assertEquals("/v1beta/models/gemini-2.5-flash:generateContent", googleReq.getPath());
        Assert.assertEquals("goog-token-5555", googleReq.getHeader("x-goog-api-key"));
    }

    @Test
    public void shouldRejectDriftedChoiceOutOfRangeConfidenceAndMalformedJson() throws Exception {
        SystemOneProviderSpec spec = SystemOneProviderSpec.builder()
                .vendor(DecisionsVendor.OPENAI_COMPATIBLE)
                .baseUrl(server.url("/").toString())
                .apiKey("oai-token-bad")
                .model("gpt-4o-mini")
                .maxRetries(0)
                .build();
        ISystemOneService service = factory.create(spec);

        // Case 1: Drifted choice label not in criteria
        enqueueChatContent("{\"answers\":{\"route\":{\"type\":\"choice\",\"choice\":\"hallucinated_label\",\"confidence\":0.9},"
                + "\"quality\":{\"type\":\"score\",\"score\":1,\"confidence\":0.8},"
                + "\"is_risky\":{\"type\":\"noul\",\"noul\":0.1}}}");
        assertEvaluateThrowsIllegalState(service, fullMixedRequest(), "invalid option");

        // Case 2: Out-of-range confidence > 1.0
        enqueueChatContent("{\"answers\":{\"route\":{\"type\":\"choice\",\"choice\":\"approve\",\"confidence\":1.4},"
                + "\"quality\":{\"type\":\"score\",\"score\":1,\"confidence\":0.8},"
                + "\"is_risky\":{\"type\":\"noul\",\"noul\":0.1}}}");
        assertEvaluateThrowsIllegalState(service, fullMixedRequest(), "[0.0, 1.0]");

        // Case 3: Non-JSON prose
        enqueueChatContent("I think you should approve this with 90% confidence.");
        assertEvaluateThrowsIllegalState(service, fullMixedRequest(), "JSON object");
    }

    @Test
    public void shouldRetryTransientServerErrorsAndNotRetryAuthErrorsOrTimeout() throws Exception {
        // 503 followed by 200 succeeds when maxRetries = 1
        server.enqueue(new MockResponse().setResponseCode(503).setBody("{\"error\":\"temporary overload\"}"));
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("{\"model\":\"dec-1\"," + validAnswersJson().substring(1)));

        SystemOneProviderSpec retrySpec = SystemOneProviderSpec.builder()
                .vendor(DecisionsVendor.DECISIONS_HTTP)
                .baseUrl(server.url("/").toString())
                .apiKey("retry-secret-9999")
                .maxRetries(1)
                .requestTimeoutMs(2000)
                .build();
        SystemOneResponse recovered = factory.create(retrySpec).evaluate(fullMixedRequest());
        Assert.assertEquals("approve", recovered.choice("route"));
        Assert.assertEquals(2, server.getRequestCount());

        // 401 does NOT retry and probe redacts echoed secret
        server.enqueue(new MockResponse()
                .setResponseCode(401)
                .setBody("{\"error\":\"invalid bearer token retry-secret-9999\"}"));
        SystemOneProbeResult failedProbe = factory.probe(retrySpec);
        Assert.assertFalse(failedProbe.isOk());
        Assert.assertEquals(401, failedProbe.getStatusCode());
        Assert.assertFalse(failedProbe.getMessage().contains("retry-secret-9999"));
        Assert.assertEquals(3, server.getRequestCount());

        // Auth exception propagates directly without retry
        server.enqueue(new MockResponse().setResponseCode(401).setBody("{\"error\":\"denied\"}"));
        try {
            factory.create(retrySpec).evaluate(fullMixedRequest());
            Assert.fail("expected AiAuthException");
        } catch (AiAuthException expected) {
            Assert.assertEquals(401, expected.getStatusCode());
        }
        Assert.assertEquals(4, server.getRequestCount());

        // Timeout fails cleanly without hanging
        server.enqueue(new MockResponse()
                .setBodyDelay(800, TimeUnit.MILLISECONDS)
                .setResponseCode(200)
                .setBody("{\"answers\":{\"health_check\":{\"type\":\"choice\",\"choice\":\"ok\",\"confidence\":0.9}}}"));
        SystemOneProviderSpec fastTimeoutSpec = retrySpec.toBuilder()
                .requestTimeoutMs(150)
                .maxRetries(0)
                .build();
        SystemOneProbeResult timedOut = factory.probe(fastTimeoutSpec);
        Assert.assertFalse(timedOut.isOk());
        Assert.assertEquals(0, timedOut.getStatusCode());
    }

    @Test
    public void shouldParseVendorCodesAndRejectUnknownVendor() {
        Assert.assertEquals(DecisionsVendor.OPENAI_COMPATIBLE, DecisionsVendor.fromCode("openai-compatible"));
        Assert.assertEquals(DecisionsVendor.OPENAI_COMPATIBLE, DecisionsVendor.fromCode("OPENAI_COMPATIBLE"));
        Assert.assertEquals(DecisionsVendor.DECISIONS_HTTP, DecisionsVendor.fromCode("decisions-http"));
        Assert.assertEquals(DecisionsVendor.GOOGLE, DecisionsVendor.fromCode("google"));
        try {
            DecisionsVendor.fromCode("unknown-vendor");
            Assert.fail("expected IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            Assert.assertTrue(expected.getMessage().contains("unknown-vendor"));
        }
    }

    private void enqueueChatContent(String content) throws Exception {
        String body = "{\"id\":\"c1\",\"model\":\"gpt-4o-mini\",\"choices\":[{\"index\":0,"
                + "\"message\":{\"role\":\"assistant\",\"content\":" + MAPPER.writeValueAsString(content) + "},"
                + "\"finish_reason\":\"stop\"}]}";
        server.enqueue(new MockResponse().setHeader("Content-Type", "application/json").setBody(body));
    }

    private static void assertEvaluateThrowsIllegalState(ISystemOneService service,
                                                         SystemOneRequest request,
                                                         String expectedSubstring) throws Exception {
        try {
            service.evaluate(request);
            Assert.fail("expected IllegalStateException containing: " + expectedSubstring);
        } catch (IllegalStateException expected) {
            Assert.assertTrue("Actual message: " + expected.getMessage(),
                    expected.getMessage().contains(expectedSubstring));
        }
    }
}

package io.github.lnyocly.ai4j.agent.a2a;

import okhttp3.OkHttpClient;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Offline loopback {@link MockWebServer} tests for {@link A2ABridgeProtocol} and
 * {@link OkHttpA2ABridgeTransport}.
 */
public class A2ABridgeTransportTest {

    private MockWebServer server;
    private OkHttpClient client;
    private OkHttpA2ABridgeTransport transport;

    @Before
    public void setUp() throws Exception {
        server = new MockWebServer();
        server.start(InetAddress.getByName("127.0.0.1"), 0);
        client = new OkHttpClient.Builder()
                .connectTimeout(5L, TimeUnit.SECONDS)
                .readTimeout(5L, TimeUnit.SECONDS)
                .build();
        transport = new OkHttpA2ABridgeTransport(client);
    }

    @After
    public void tearDown() throws Exception {
        if (transport != null) {
            transport.close();
        }
        if (client != null) {
            client.dispatcher().executorService().shutdown();
            client.connectionPool().evictAll();
        }
        if (server != null) {
            server.shutdown();
        }
    }

    @Test
    public void protocolEncodeDecodeAndHttpSendRoundTrip() throws Exception {
        A2ABridgeProtocol.Envelope env = new A2ABridgeProtocol.Envelope(
                "tenant-a", "tenant-b", "ext-ceo-a", "ceo-b",
                "peer.handoff", "Q4-sync", "CROSS_TENANT_A2A",
                "Please review joint milestone",
                Collections.<String, Object>singletonMap("workId", "w-42"),
                "idem-a2a-1", "corr-42", Long.valueOf(60_000L));
        Map<String, Object> rpc = A2ABridgeProtocol.buildSendMessageRequest(env);

        A2ABridgeProtocol.ParsedRequest parsed = A2ABridgeProtocol.parseSendMessageRequest(rpc);
        Assert.assertEquals("tenant-a", parsed.getEnvelope().getSourceTenantId());
        Assert.assertEquals("tenant-b", parsed.getEnvelope().getTargetTenantId());
        Assert.assertEquals("peer.handoff", parsed.getEnvelope().getScope());
        Assert.assertEquals("w-42", parsed.getEnvelope().getPayload().get("workId"));

        Map<String, Object> responseMap = A2ABridgeProtocol.buildSuccessResponse(
                parsed.getRequestId(), "pmsg_99", "corr-42", "UNREAD", false);
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody(A2AJson.toJson(responseMap)));

        String endpoint = "http://127.0.0.1:" + server.getPort() + "/api/v1/harness/peers/a2a/inbound";
        Map<String, Object> actual = transport.sendJsonRpc(endpoint, "a2ab1.test.token", rpc);

        RecordedRequest recorded = server.takeRequest(5L, TimeUnit.SECONDS);
        Assert.assertNotNull(recorded);
        Assert.assertEquals("Bearer a2ab1.test.token", recorded.getHeader("Authorization"));
        Assert.assertEquals("1.0", recorded.getHeader(A2ABridgeProtocol.A2A_VERSION_HEADER));
        Assert.assertEquals(A2ABridgeProtocol.EXTENSION_URI, recorded.getHeader(A2ABridgeProtocol.A2A_EXTENSIONS_HEADER));

        Map<String, Object> receipt = A2ABridgeProtocol.extractReceipt(actual);
        Assert.assertEquals("pmsg_99", receipt.get("messageId"));
        Assert.assertEquals("corr-42", receipt.get("correlationId"));
        Assert.assertEquals("UNREAD", receipt.get("status"));
    }

    @Test
    public void rejectsNon2xxAndJsonRpcErrors() {
        server.enqueue(new MockResponse().setResponseCode(403).setBody("{\"errorCode\":\"A2A_BRIDGE_DENIED\"}"));
        String endpoint = "http://127.0.0.1:" + server.getPort() + "/api/v1/harness/peers/a2a/inbound";
        try {
            transport.sendJsonRpc(endpoint, "tok", Collections.<String, Object>singletonMap("jsonrpc", "2.0"));
            Assert.fail("Expected IOException on HTTP 403");
        } catch (IOException ex) {
            Assert.assertTrue(ex.getMessage().contains("403"));
        }

        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setBody("{\"jsonrpc\":\"2.0\",\"id\":\"1\",\"error\":{\"code\":-32600,\"message\":\"bad\"}}"));
        try {
            transport.sendJsonRpc(endpoint, "tok", Collections.<String, Object>singletonMap("jsonrpc", "2.0"));
            Assert.fail("Expected IOException on JSON-RPC error");
        } catch (IOException ex) {
            Assert.assertTrue(ex.getMessage().contains("JSON-RPC error"));
        }
    }
}

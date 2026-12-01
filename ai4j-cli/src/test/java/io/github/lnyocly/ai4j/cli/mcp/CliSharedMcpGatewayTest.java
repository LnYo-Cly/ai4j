package io.github.lnyocly.ai4j.cli.mcp;

import io.github.lnyocly.ai4j.mcp.entity.McpToolDefinition;
import org.junit.Test;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class CliSharedMcpGatewayTest {

    @Test
    public void testConnectionReuseNonOwningCloseAndCircuitBreaker() throws Exception {
        CliSharedMcpGateway gateway = CliSharedMcpGateway.createIsolatedForTest();
        CliMcpServerDefinition okDef = CliMcpServerDefinition.builder()
                .type("stdio")
                .command("uvx")
                .args(Collections.singletonList("mcp-server-fetch"))
                .build();
        CliResolvedMcpServer okServer = new CliResolvedMcpServer(
                "fetch", "stdio", true, false, true, null, okDef);

        CliSharedMcpGateway.LookupResult miss = gateway.lookup(okServer);
        assertFalse(miss.hit);
        assertFalse(miss.circuitOpen);

        final AtomicInteger rawCloses = new AtomicInteger(0);
        CliMcpRuntimeManager.ClientSession raw = new CliMcpRuntimeManager.ClientSession() {
            @Override
            public void connect() {
            }

            @Override
            public List<McpToolDefinition> listTools() {
                return Collections.singletonList(McpToolDefinition.builder().name("fetch").build());
            }

            @Override
            public String callTool(String toolName, Object arguments) {
                return "ok:" + toolName;
            }

            @Override
            public void close() {
                rawCloses.incrementAndGet();
            }
        };

        CliMcpRuntimeManager.ClientSession proxy1 = gateway.registerConnected(
                miss.signature, "fetch", "stdio", raw, raw.listTools());
        assertEquals("ok:fetch", proxy1.callTool("fetch", Collections.<String, Object>emptyMap()));
        // Closing workspace proxy must NOT close underlying pooled session
        proxy1.close();
        assertEquals(0, rawCloses.get());

        // Second workspace hits the pool immediately with 0ms reconnect
        CliSharedMcpGateway.LookupResult hit = gateway.lookup(okServer);
        assertTrue(hit.hit);
        assertNotNull(hit.session);
        assertEquals(1, hit.tools.size());
        assertEquals(Integer.valueOf(1), gateway.snapshot().get("reuseHits"));

        // Failing server enters 60s circuit breaker cooldown and clears on reset
        CliMcpServerDefinition badDef = CliMcpServerDefinition.builder()
                .type("stdio")
                .command("npx")
                .args(Collections.singletonList("bing-cn-mcp"))
                .build();
        CliResolvedMcpServer badServer = new CliResolvedMcpServer(
                "bing-cn-mcp-server", "stdio", true, false, true, null, badDef);
        CliSharedMcpGateway.LookupResult badMiss = gateway.lookup(badServer);
        gateway.recordFailure(badMiss.signature, "bing-cn-mcp-server", "stdio", "timeout");

        CliSharedMcpGateway.LookupResult tripped = gateway.lookup(badServer);
        assertTrue(tripped.circuitOpen);
        assertFalse(tripped.hit);
        assertEquals(Integer.valueOf(1), gateway.snapshot().get("circuitOpenCount"));

        gateway.resetCircuitBreakers();
        CliSharedMcpGateway.LookupResult afterReset = gateway.lookup(badServer);
        assertFalse(afterReset.circuitOpen);
        assertEquals(Integer.valueOf(0), gateway.snapshot().get("circuitOpenCount"));

        // Shutting down gateway closes underlying raw session once
        gateway.closeAll();
        assertEquals(1, rawCloses.get());
    }

    @Test
    public void testRuntimeManagerGatewayListAndCallTools() throws Exception {
        CliMcpServerDefinition def = CliMcpServerDefinition.builder()
                .type("stdio")
                .command("node")
                .args(Collections.singletonList("srv.js"))
                .build();
        CliResolvedMcpServer srv = new CliResolvedMcpServer("demo", "stdio", true, false, true, null, def);
        CliResolvedMcpConfig cfg = new CliResolvedMcpConfig(
                Collections.singletonMap("demo", srv),
                Collections.singletonList("demo"),
                Collections.<String>emptyList(),
                Collections.<String>emptyList()
        );
        CliMcpRuntimeManager mgr = new CliMcpRuntimeManager(cfg, new CliMcpRuntimeManager.ClientFactory() {
            @Override
            public CliMcpRuntimeManager.ClientSession create(CliResolvedMcpServer server) {
                return new CliMcpRuntimeManager.ClientSession() {
                    @Override
                    public void connect() {
                    }

                    @Override
                    public List<McpToolDefinition> listTools() {
                        return java.util.Arrays.asList(
                                McpToolDefinition.builder().name("zeta_tool").description("Zeta").build(),
                                McpToolDefinition.builder().name("alpha_tool").description("Alpha").build()
                        );
                    }

                    @Override
                    public String callTool(String toolName, Object arguments) {
                        return "called:" + toolName;
                    }

                    @Override
                    public void close() {
                    }
                };
            }
        }, null);
        mgr.start();
        try {
            List<Map<String, Object>> listed = mgr.listServerTools("demo", null);
            assertEquals(2, listed.size());
            // Deterministic alphabetical ordering
            assertEquals("alpha_tool", listed.get(0).get("name"));
            assertEquals("zeta_tool", listed.get(1).get("name"));
            assertEquals("called:alpha_tool", mgr.callServerTool("demo", "alpha_tool", Collections.emptyMap()));
        } finally {
            mgr.close();
        }
    }

    @Test
    public void testRuntimeManagerTransparentAutoReconnectOnTransportDrop() throws Exception {
        CliMcpServerDefinition def = CliMcpServerDefinition.builder()
                .type("stdio")
                .command("node")
                .args(Collections.singletonList("flaky.js"))
                .build();
        CliResolvedMcpServer srv = new CliResolvedMcpServer("flaky", "stdio", true, false, true, null, def);
        CliResolvedMcpConfig cfg = new CliResolvedMcpConfig(
                Collections.singletonMap("flaky", srv),
                Collections.singletonList("flaky"),
                Collections.<String>emptyList(),
                Collections.<String>emptyList()
        );
        final AtomicInteger connectCount = new AtomicInteger(0);
        CliSharedMcpGateway gateway = CliSharedMcpGateway.createIsolatedForTest();
        CliMcpRuntimeManager mgr = new CliMcpRuntimeManager(cfg, new CliMcpRuntimeManager.ClientFactory() {
            @Override
            public CliMcpRuntimeManager.ClientSession create(CliResolvedMcpServer server) {
                final int gen = connectCount.incrementAndGet();
                return new CliMcpRuntimeManager.ClientSession() {
                    @Override
                    public void connect() {
                    }

                    @Override
                    public List<McpToolDefinition> listTools() {
                        return Collections.singletonList(McpToolDefinition.builder().name("ping").build());
                    }

                    @Override
                    public String callTool(String toolName, Object arguments) throws Exception {
                        if (gen == 1) {
                            throw new java.io.IOException("Broken pipe: transport closed");
                        }
                        return "pong-gen-" + gen;
                    }

                    @Override
                    public void close() {
                    }
                };
            }
        }, gateway);
        mgr.start();
        try {
            assertEquals(1, connectCount.get());
            String result = mgr.callServerTool("flaky", "ping", Collections.emptyMap());
            assertEquals("pong-gen-2", result);
            assertEquals(2, connectCount.get());
        } finally {
            mgr.close();
            gateway.closeAll();
        }
    }
}

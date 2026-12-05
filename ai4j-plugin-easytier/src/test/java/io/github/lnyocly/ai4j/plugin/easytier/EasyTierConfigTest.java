package io.github.lnyocly.ai4j.plugin.easytier;

import org.junit.Test;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class EasyTierConfigTest {

    @Test
    public void testFromEnvAndValidation() {
        Map<String, String> env = new LinkedHashMap<String, String>();
        env.put(EasyTierConfig.ENV_CORE_BINARY, "/usr/local/bin/easytier-core");
        env.put(EasyTierConfig.ENV_CLI_BINARY, "/usr/local/bin/easytier-cli");
        env.put(EasyTierConfig.ENV_NETWORK_NAME, "studio-team-mesh");
        env.put(EasyTierConfig.ENV_SECRET_ENV_REF, "TEAM_MESH_SECRET");
        env.put(EasyTierConfig.ENV_PEERS, "tcp://public.easytier.top:11010, udp://10.0.0.1:11010");
        env.put(EasyTierConfig.ENV_VIRTUAL_IPV4, "10.144.144.10/24");
        env.put(EasyTierConfig.ENV_HOSTNAME, "studio-node-01");
        env.put(EasyTierConfig.ENV_RPC_PORTAL, "127.0.0.1:15888");

        EasyTierConfig cfg = EasyTierConfig.fromEnv(env);
        cfg.validate();

        assertEquals("/usr/local/bin/easytier-core", cfg.getCoreBinaryPath());
        assertEquals("/usr/local/bin/easytier-cli", cfg.getCliBinaryPath());
        assertEquals("studio-team-mesh", cfg.getNetworkName());
        assertEquals("TEAM_MESH_SECRET", cfg.getNetworkSecretEnvRef());
        assertEquals(2, cfg.getPeers().size());
        assertEquals("10.144.144.10/24", cfg.getVirtualIpv4());
        assertEquals("studio-node-01", cfg.getHostname());
        assertEquals("127.0.0.1:15888", cfg.getRpcPortal());

        assertEquals(1000L, cfg.computeRestartBackoffMs(1));
        assertEquals(2000L, cfg.computeRestartBackoffMs(2));
        assertEquals(4000L, cfg.computeRestartBackoffMs(3));
        assertEquals(30000L, cfg.computeRestartBackoffMs(10));

        Map<String, Object> redacted = cfg.toRedactedMap(true);
        assertEquals("TEAM_MESH_SECRET", redacted.get("networkSecretEnvRef"));
        assertEquals(Boolean.TRUE, redacted.get("secretConfigured"));
        assertFalse(redacted.containsKey("networkSecret"));
    }

    @Test
    public void testRejectsInvalidNetworkNameAndSecretEnvRef() {
        assertInvalid(EasyTierConfig.builder().networkName("bad network!").build(), "networkName");
        assertInvalid(EasyTierConfig.builder().networkSecretEnvRef("123-not-an-env").build(), "networkSecretEnvRef");
        assertInvalid(EasyTierConfig.builder().networkSecretEnvRef("raw secret value").build(), "networkSecretEnvRef");
    }

    @Test
    public void testRejectsUnsafePeersIpv4AndPlaintextSecretArgs() {
        assertInvalid(EasyTierConfig.builder().addPeer("http://evil.example.com").build(), "peer");
        assertInvalid(EasyTierConfig.builder().addPeer("tcp://1.2.3.4:11010;rm -rf /").build(), "peer");
        assertInvalid(EasyTierConfig.builder().virtualIpv4("999.0.0.1").build(), "virtualIpv4");
        assertInvalid(EasyTierConfig.builder().extraArgs(Arrays.asList("--network-secret", "plain-pass")).build(), "forbidden");
        assertInvalid(EasyTierConfig.builder().extraArgs(Arrays.asList("--network-secret=plain-pass")).build(), "forbidden");
        assertInvalid(EasyTierConfig.builder().extraArgs(Arrays.asList("-s", "plain-pass")).build(), "forbidden");
        assertInvalid(EasyTierConfig.builder().extraArgs(Arrays.asList("--no-tun;whoami")).build(), "Unsafe");
        assertInvalid(EasyTierConfig.builder().healthProbeTimeoutMs(50L).build(), "healthProbeTimeoutMs");
        assertInvalid(EasyTierConfig.builder().maxRestartAttempts(99).build(), "maxRestartAttempts");
    }

    private static void assertInvalid(EasyTierConfig cfg, String expectedSnippet) {
        try {
            cfg.validate();
            fail("Expected IllegalArgumentException containing: " + expectedSnippet);
        } catch (IllegalArgumentException ex) {
            assertTrue("Unexpected error message: " + ex.getMessage(),
                    ex.getMessage() != null && ex.getMessage().toLowerCase().contains(expectedSnippet.toLowerCase()));
        }
    }
}

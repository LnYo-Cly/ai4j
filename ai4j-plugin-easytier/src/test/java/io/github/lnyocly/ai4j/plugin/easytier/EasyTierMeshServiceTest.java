package io.github.lnyocly.ai4j.plugin.easytier;

import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class EasyTierMeshServiceTest {

    private static final String SAMPLE_NODE_JSON =
            "{\"ipv4_addr\":\"10.144.144.1\",\"hostname\":\"studio-alpha\",\"version\":\"2.2.4\"}";

    private static final String SAMPLE_PEERS_JSON =
            "[{\"id\":\"1001\",\"hostname\":\"studio-alpha\",\"ipv4\":\"10.144.144.1\",\"cost\":\"Local\",\"version\":\"2.2.4\"},"
                    + "{\"id\":\"1002\",\"hostname\":\"studio-beta\",\"ipv4\":\"10.144.144.2\",\"cost\":\"p2p\",\"lat_ms\":12.4,\"loss_rate\":0.0,\"rx_bytes\":4096,\"tx_bytes\":8192,\"tunnel_proto\":\"udp\",\"nat_type\":\"FullCone\",\"version\":\"2.2.4\"}]";

    @Test
    public void testUnavailableHostDegradesGracefully() {
        MockRunner runner = new MockRunner();
        runner.coreFound = false;
        runner.cliFound = false;

        EasyTierMeshService service = new EasyTierMeshService(runner, emptyEnv(), EasyTierConfig.builder().build());

        EasyTierInstallInfo install = service.detect();
        assertFalse(install.isAvailable());
        assertNotNull(install.getInstallGuidance());

        EasyTierStatus status = service.status();
        assertEquals(EasyTierState.UNAVAILABLE, status.getState());
        assertFalse(status.isInstalled());
        assertFalse(status.isEnabled());
        assertFalse(status.isHealthy());
        assertTrue(status.getPeers().isEmpty());

        EasyTierStatus started = service.start(EasyTierConfig.builder().networkName("team-mesh").build());
        assertEquals(EasyTierState.UNAVAILABLE, started.getState());
        assertEquals(0, runner.startCalls.get());
        assertFalse(service.healthCheck());
    }

    @Test
    public void testFullLifecycleIdempotencyAndSecretRedaction() {
        final String secretValue = "SUPER_TOP_SECRET_MESH_TOKEN_999";
        MockRunner runner = new MockRunner();
        runner.nodeJson = SAMPLE_NODE_JSON;
        runner.peersJson = SAMPLE_PEERS_JSON;

        Map<String, String> env = new LinkedHashMap<String, String>();
        env.put("CUSTOM_MESH_SECRET", secretValue);
        EasyTierConfig cfg = EasyTierConfig.builder()
                .networkName("ai4j-prod-mesh")
                .networkSecretEnvRef("CUSTOM_MESH_SECRET")
                .addPeer("tcp://public.easytier.top:11010")
                .virtualIpv4("10.144.144.1")
                .hostname("studio-alpha")
                .build();

        EasyTierMeshService service = new EasyTierMeshService(runner, mapEnv(env), cfg);

        EasyTierStatus initial = service.status();
        assertEquals(EasyTierState.STOPPED, initial.getState());
        assertTrue(initial.isInstalled());
        assertFalse(initial.isEnabled());

        EasyTierStatus running = service.start(cfg);
        assertEquals(EasyTierState.CONNECTED, running.getState());
        assertTrue(running.isEnabled());
        assertTrue(running.isHealthy());
        assertEquals("10.144.144.1", running.getVirtualIpv4());
        assertEquals("studio-alpha", running.getHostname());
        assertEquals(Long.valueOf(4242L), running.getPid());
        assertTrue(running.isSecretConfigured());
        assertEquals(2, running.getPeers().size());
        assertEquals("studio-beta", running.getPeers().get(1).getHostname());
        assertEquals(Double.valueOf(12.4), running.getPeers().get(1).getLatencyMs());
        assertEquals(1, runner.startCalls.get());

        // Secret passed only in subprocess env, never in args or serialized status
        assertEquals(secretValue, runner.lastExtraEnv.get("ET_NETWORK_SECRET"));
        for (String arg : runner.lastArgs) {
            assertFalse("Secret leaked into CLI arg", arg.contains(secretValue));
        }
        assertFalse("Secret leaked into status map", running.toMap().toString().contains(secretValue));
        assertFalse("Secret leaked into config toString", cfg.toString().contains(secretValue));

        // Repeated start with identical config is idempotent
        EasyTierStatus secondStart = service.start(cfg);
        assertEquals(EasyTierState.CONNECTED, secondStart.getState());
        assertEquals(1, runner.startCalls.get());
        assertTrue(service.healthCheck());
        assertEquals(2, service.listPeers().size());

        // Repeated stop is idempotent
        EasyTierStatus stopped = service.stop();
        assertEquals(EasyTierState.STOPPED, stopped.getState());
        assertFalse(stopped.isEnabled());
        assertFalse(stopped.isHealthy());
        assertTrue(stopped.getPeers().isEmpty());
        assertEquals(1, runner.stopCalls.get());

        EasyTierStatus stoppedAgain = service.stop();
        assertEquals(EasyTierState.STOPPED, stoppedAgain.getState());
        assertEquals(1, runner.stopCalls.get());
    }

    @Test
    public void testDegradedStateAndSecretScrubbingFromCliErrors() {
        final String secretValue = "LEAK_TEST_SECRET_ABC123";
        MockRunner runner = new MockRunner();
        runner.cliFails = true;
        runner.cliError = "rpc error with leaked token " + secretValue;

        Map<String, String> env = Collections.singletonMap("AI4J_EASYTIER_SECRET", secretValue);
        EasyTierConfig cfg = EasyTierConfig.builder().networkName("ai4j-degraded").build();
        EasyTierMeshService service = new EasyTierMeshService(runner, mapEnv(env), cfg);

        EasyTierStatus status = service.start(cfg);
        assertEquals(EasyTierState.DEGRADED, status.getState());
        assertTrue(status.isEnabled());
        assertFalse(status.isHealthy());
        assertNotNull(status.getMessage());
        assertFalse("Secret must be redacted from error message", status.getMessage().contains(secretValue));
        assertTrue(status.getMessage().contains("[REDACTED]"));
        assertFalse(status.toMap().toString().contains(secretValue));

        service.close();
    }

    @Test
    public void testUnexpectedExitTriggersBoundedRestartThenError() {
        MockRunner runner = new MockRunner();
        runner.nodeJson = SAMPLE_NODE_JSON;
        runner.peersJson = SAMPLE_PEERS_JSON;

        EasyTierConfig cfg = EasyTierConfig.builder()
                .networkName("ai4j-crash")
                .maxRestartAttempts(1)
                .restartBackoffInitialMs(100L)
                .restartBackoffMaxMs(200L)
                .build();
        EasyTierMeshService service = new EasyTierMeshService(runner, emptyEnv(), cfg);

        EasyTierStatus started = service.start(cfg);
        assertEquals(EasyTierState.CONNECTED, started.getState());
        assertEquals(1, runner.startCalls.get());

        // Crash first process -> status() restarts once
        runner.currentProcess.crash(137);
        EasyTierStatus recovered = service.status();
        assertEquals(EasyTierState.CONNECTED, recovered.getState());
        assertEquals(2, runner.startCalls.get());
        assertEquals(1, recovered.getRestartCount());

        // Crash second process -> exceeds maxRestartAttempts(1), moves to ERROR
        runner.currentProcess.crash(1);
        EasyTierStatus failed = service.status();
        assertEquals(EasyTierState.ERROR, failed.getState());
        assertFalse(failed.isEnabled());
        assertFalse(failed.isHealthy());
    }

    @Test
    public void testOutputParserHandlesObjectWrapperAndMalformedJson() {
        String wrapped = "{\"peers\":[{\"peer_id\":\"p1\",\"host_name\":\"edge-1\",\"ipv4_addr\":\"10.1.1.2\",\"cost\":\"relay\",\"latency_ms\":\"28.5ms\",\"loss_rate\":\"1.5%\"}]}";
        List<EasyTierPeerInfo> parsed = EasyTierOutputParser.parsePeers(wrapped);
        assertEquals(1, parsed.size());
        assertEquals("p1", parsed.get(0).getPeerId());
        assertEquals("edge-1", parsed.get(0).getHostname());
        assertEquals("10.1.1.2", parsed.get(0).getIpv4());
        assertEquals(Double.valueOf(28.5), parsed.get(0).getLatencyMs());
        assertEquals(Double.valueOf(1.5), parsed.get(0).getLossRate());

        assertTrue(EasyTierOutputParser.parsePeers("not valid json").isEmpty());
        assertEquals(null, EasyTierOutputParser.parseNode("{broken"));
    }

    private static Function<String, String> emptyEnv() {
        return mapEnv(Collections.<String, String>emptyMap());
    }

    private static Function<String, String> mapEnv(final Map<String, String> map) {
        return new Function<String, String>() {
            @Override
            public String apply(String key) {
                return map.get(key);
            }
        };
    }

    static final class MockRunner implements EasyTierProcessRunner {
        boolean coreFound = true;
        boolean cliFound = true;
        boolean cliFails = false;
        String cliError = "connection refused";
        String nodeJson = SAMPLE_NODE_JSON;
        String peersJson = SAMPLE_PEERS_JSON;
        final AtomicInteger startCalls = new AtomicInteger();
        final AtomicInteger stopCalls = new AtomicInteger();
        List<String> lastArgs = new ArrayList<String>();
        Map<String, String> lastExtraEnv = new LinkedHashMap<String, String>();
        MockProcess currentProcess;

        @Override
        public BinaryProbeResult probeBinary(String configuredPath, String defaultExecutableName, long timeoutMs) {
            if (EasyTierConfig.DEFAULT_CORE_BINARY.equals(defaultExecutableName)) {
                return coreFound
                        ? BinaryProbeResult.found("/mock/bin/easytier-core", "easytier-core 2.2.4")
                        : BinaryProbeResult.notFound("not found");
            }
            return cliFound
                    ? BinaryProbeResult.found("/mock/bin/easytier-cli", "easytier-cli 2.2.4")
                    : BinaryProbeResult.notFound("not found");
        }

        @Override
        public ManagedProcess startCore(String coreBinaryPath,
                                        List<String> commandArgs,
                                        Map<String, String> extraEnv) throws IOException {
            startCalls.incrementAndGet();
            lastArgs = new ArrayList<String>(commandArgs);
            lastExtraEnv = new LinkedHashMap<String, String>(extraEnv);
            currentProcess = new MockProcess(4242L, stopCalls);
            return currentProcess;
        }

        @Override
        public CommandOutput runCli(String cliBinaryPath, List<String> args, long timeoutMs) {
            if (cliFails) {
                return new CommandOutput(1, "", cliError, false);
            }
            String last = args.isEmpty() ? "" : args.get(args.size() - 1);
            if ("node".equals(last)) {
                return new CommandOutput(0, nodeJson, "", false);
            }
            if ("peer".equals(last)) {
                return new CommandOutput(0, peersJson, "", false);
            }
            return new CommandOutput(1, "", "unknown subcommand", false);
        }
    }

    static final class MockProcess implements EasyTierProcessRunner.ManagedProcess {
        private final long pid;
        private final AtomicInteger stopCounter;
        private final AtomicBoolean alive = new AtomicBoolean(true);
        private volatile Integer exitCode;

        MockProcess(long pid, AtomicInteger stopCounter) {
            this.pid = pid;
            this.stopCounter = stopCounter;
        }

        void crash(int code) {
            this.exitCode = Integer.valueOf(code);
            this.alive.set(false);
        }

        @Override
        public boolean isAlive() {
            return alive.get();
        }

        @Override
        public Long pid() {
            return Long.valueOf(pid);
        }

        @Override
        public Integer exitCode() {
            return exitCode;
        }

        @Override
        public void stopGracefully(long timeoutMs) {
            if (alive.compareAndSet(true, false)) {
                this.exitCode = Integer.valueOf(0);
                stopCounter.incrementAndGet();
            }
        }
    }
}

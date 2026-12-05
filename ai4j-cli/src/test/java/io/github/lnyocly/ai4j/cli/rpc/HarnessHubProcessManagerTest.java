package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.cli.command.HarnessHubCommand;
import io.github.lnyocly.ai4j.tui.StreamsTerminalIO;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class HarnessHubProcessManagerTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void testMissingJarReturnsUnavailableWithGuidance() throws Exception {
        Path workDir = tmp.newFolder("work").toPath();
        Path homeDir = tmp.newFolder("home").toPath();
        HarnessHubProcessManager manager = new HarnessHubProcessManager(
                Collections.<String, String>emptyMap(),
                workDir,
                homeDir,
                new StubLauncher(true, 0),
                new StubProber(true, HarnessHubProcessManager.READINESS_PATH),
                null,
                null,
                500L,
                20L,
                200L);
        try {
            HarnessHubProcessManager.HubStatus status = manager.status();
            assertEquals(HarnessHubProcessManager.HubState.UNAVAILABLE, status.getState());
            assertFalse(status.isInstalled());
            assertFalse(status.isRunning());
            assertNotNull(status.getInstallGuidance());
            assertTrue(status.getInstallGuidance().contains("AI4J_HARNESS_HUB_JAR"));

            HarnessHubProcessManager.HubStatus started = manager.start(null);
            assertEquals(HarnessHubProcessManager.HubState.UNAVAILABLE, started.getState());
            assertFalse(started.isInstalled());
        } finally {
            manager.close();
        }
    }

    @Test
    public void testStartLifecycleLaunchContractReadinessEdgeRegistrationAndStop() throws Exception {
        Path workDir = tmp.newFolder("work2").toPath();
        Path homeDir = tmp.newFolder("home2").toPath();
        Path jarFile = tmp.newFile("ai4j-harness-hub.jar").toPath();
        Files.write(jarFile, "stub-jar".getBytes(StandardCharsets.UTF_8));
        Path dataDir = tmp.newFolder("hub-data").toPath();

        Map<String, String> env = new LinkedHashMap<String, String>();
        env.put(HarnessHubProcessManager.ENV_HUB_JAR, jarFile.toString());

        StubLauncher launcher = new StubLauncher(true, 0);
        StubProber prober = new StubProber(true, HarnessHubProcessManager.READINESS_PATH);
        final AtomicReference<String> registeredUrl = new AtomicReference<String>();
        final AtomicReference<List<String>> registeredTags = new AtomicReference<List<String>>();

        HarnessHubProcessManager manager = new HarnessHubProcessManager(
                env,
                workDir,
                homeDir,
                launcher,
                prober,
                new HarnessHubProcessManager.LocalEdgeRegistrar() {
                    @Override
                    public boolean registerLocalEdge(String hubUrl, String nodeId, List<String> tags) {
                        registeredUrl.set(hubUrl);
                        registeredTags.set(new ArrayList<String>(tags));
                        return true;
                    }
                },
                null,
                1000L,
                20L,
                200L);
        try {
            HarnessHubProcessManager.HubStatus initial = manager.status();
            assertEquals(HarnessHubProcessManager.HubState.STOPPED, initial.getState());
            assertTrue(initial.isInstalled());
            assertFalse(initial.isRunning());

            HarnessHubProcessManager.HubStatus started = manager.start(
                    new HarnessHubProcessManager.StartRequest(
                            Integer.valueOf(18088), dataDir.toString(), Boolean.TRUE, null, Boolean.TRUE));
            assertEquals(HarnessHubProcessManager.HubState.RUNNING, started.getState());
            assertTrue(started.isRunning());
            assertTrue(started.isHealthy());
            assertEquals(18088, started.getPort());
            assertTrue(started.isNoUi());
            assertEquals(Long.valueOf(4242L), started.getPid());
            assertEquals("http://127.0.0.1:18088", started.getHubUrl());
            assertEquals(HarnessHubProcessManager.READINESS_PATH, started.getReadinessEndpoint());
            assertTrue(started.isLocalEdgeRegistered());
            assertEquals("http://127.0.0.1:18088", registeredUrl.get());
            assertEquals(Arrays.asList("primary", "local"), registeredTags.get());
            assertTrue(started.getPeerJoinCommand().contains("--fleet-center "));

            List<String> cmd = launcher.lastCommand.get();
            assertNotNull(cmd);
            assertEquals("-jar", cmd.get(1));
            assertEquals(jarFile.toAbsolutePath().normalize().toString(), cmd.get(2));
            assertEquals("--server.port=18088", cmd.get(3));
            assertEquals("--ai4j.harness.hub.data-dir=" + dataDir.toAbsolutePath().normalize().toString(), cmd.get(4));
            assertEquals("--no-ui", cmd.get(5));
            assertTrue(Files.isRegularFile(dataDir.resolve("hub-runtime.json")));

            HarnessHubProcessManager.HubStatus stopped = manager.stop();
            assertEquals(HarnessHubProcessManager.HubState.STOPPED, stopped.getState());
            assertFalse(stopped.isRunning());
            assertEquals(1, launcher.stopCount.get());
            assertFalse(Files.exists(dataDir.resolve("hub-runtime.json")));
        } finally {
            manager.close();
        }
    }

    @Test
    public void testPrematureExitAndReadinessTimeoutHandling() throws Exception {
        Path workDir = tmp.newFolder("work3").toPath();
        Path homeDir = tmp.newFolder("home3").toPath();
        Path jarFile = tmp.newFile("ai4j-harness-hub-err.jar").toPath();
        Path dataDir = tmp.newFolder("hub-data-err").toPath();
        Map<String, String> env = Collections.singletonMap(
                HarnessHubProcessManager.ENV_HUB_JAR, jarFile.toString());

        HarnessHubProcessManager crashManager = new HarnessHubProcessManager(
                env, workDir, homeDir,
                new StubLauncher(false, 137),
                new StubProber(false, HarnessHubProcessManager.READINESS_PATH),
                null, null, 300L, 20L, 200L);
        try {
            HarnessHubProcessManager.HubStatus crashed = crashManager.start(
                    new HarnessHubProcessManager.StartRequest(
                            Integer.valueOf(18089), dataDir.toString(), Boolean.FALSE, null, Boolean.FALSE));
            assertEquals(HarnessHubProcessManager.HubState.ERROR, crashed.getState());
            assertFalse(crashed.isRunning());
            assertTrue(crashed.getMessage().contains("137"));
        } finally {
            crashManager.close();
        }

        HarnessHubProcessManager degradedManager = new HarnessHubProcessManager(
                env, workDir, homeDir,
                new StubLauncher(true, 0),
                new StubProber(false, HarnessHubProcessManager.READINESS_PATH),
                null, null, 120L, 20L, 200L);
        try {
            HarnessHubProcessManager.HubStatus degraded = degradedManager.start(
                    new HarnessHubProcessManager.StartRequest(
                            Integer.valueOf(18090), dataDir.toString(), Boolean.FALSE, null, Boolean.FALSE));
            assertEquals(HarnessHubProcessManager.HubState.DEGRADED, degraded.getState());
            assertTrue(degraded.isRunning());
            assertFalse(degraded.isHealthy());
        } finally {
            degradedManager.close();
        }
    }

    @Test
    public void testHttpReadinessProberFallsBackToAuthMethods() throws Exception {
        final ServerSocket server = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"));
        final AtomicBoolean running = new AtomicBoolean(true);
        Thread worker = new Thread(new Runnable() {
            @Override
            public void run() {
                while (running.get() && !server.isClosed()) {
                    try {
                        Socket sock = server.accept();
                        try {
                            byte[] buf = new byte[1024];
                            int read = sock.getInputStream().read(buf);
                            String req = read > 0 ? new String(buf, 0, read, StandardCharsets.UTF_8) : "";
                            OutputStream out = sock.getOutputStream();
                            if (req.startsWith("GET /actuator/health/readiness")) {
                                out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n"
                                        .getBytes(StandardCharsets.UTF_8));
                            } else if (req.startsWith("GET /api/auth/methods")) {
                                byte[] body = "{\"methods\":[]}".getBytes(StandardCharsets.UTF_8);
                                String hdr = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: "
                                        + body.length + "\r\n\r\n";
                                out.write(hdr.getBytes(StandardCharsets.UTF_8));
                                out.write(body);
                            }
                            out.flush();
                        } finally {
                            sock.close();
                        }
                    } catch (IOException ignored) {
                        break;
                    }
                }
            }
        });
        worker.setDaemon(true);
        worker.start();
        try {
            HarnessHubProcessSupport.HttpReadinessProber prober = new HarnessHubProcessSupport.HttpReadinessProber();
            HarnessHubProcessManager.ProbeResult res = prober.probe(
                    "http://127.0.0.1:" + server.getLocalPort(), 2000L);
            assertTrue(res.isReady());
            assertEquals(HarnessHubProcessManager.FALLBACK_READINESS_PATH, res.getEndpoint());
            assertEquals(200, res.getStatusCode());
        } finally {
            running.set(false);
            server.close();
        }
    }

    @Test
    public void testDetachedRuntimeStateStopAndCliCommand() throws Exception {
        Path workDir = tmp.newFolder("work4").toPath();
        Path homeDir = tmp.newFolder("home4").toPath();
        Path jarFile = tmp.newFile("ai4j-harness-hub-cli.jar").toPath();
        Path dataDir = tmp.newFolder("hub-data-cli").toPath();
        Map<String, String> env = new LinkedHashMap<String, String>();
        env.put(HarnessHubProcessManager.ENV_HUB_JAR, jarFile.toString());
        env.put(HarnessHubProcessManager.ENV_HUB_DATA_DIR, dataDir.toString());

        final AtomicLong stoppedPid = new AtomicLong(-1L);
        HarnessHubProcessManager manager = new HarnessHubProcessManager(
                env, workDir, homeDir,
                new StubLauncher(true, 0),
                new StubProber(true, HarnessHubProcessManager.FALLBACK_READINESS_PATH),
                null,
                new HarnessHubProcessManager.ExternalPidStopper() {
                    @Override
                    public boolean stopPid(long pid, long timeoutMs) {
                        stoppedPid.set(pid);
                        return true;
                    }
                },
                500L, 20L, 200L);

        HarnessHubCommand command = new HarnessHubCommand(manager);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        StreamsTerminalIO io = new StreamsTerminalIO(new ByteArrayInputStream(new byte[0]), out, err);
        try {
            int startCode = command.run(Arrays.asList("start", "--port", "18091", "--json"), io);
            assertEquals(0, startCode);
            assertTrue(new String(out.toByteArray(), StandardCharsets.UTF_8).contains("\"RUNNING\""));

            out.reset();
            int statusCode = command.run(Arrays.asList("status", "--json"), io);
            assertEquals(0, statusCode);
            assertTrue(new String(out.toByteArray(), StandardCharsets.UTF_8).contains("\"18091\"")
                    || new String(out.toByteArray(), StandardCharsets.UTF_8).contains("18091"));

            out.reset();
            int stopCode = command.run(Arrays.asList("stop", "--json"), io);
            assertEquals(0, stopCode);
            assertTrue(new String(out.toByteArray(), StandardCharsets.UTF_8).contains("\"STOPPED\""));

            // Simulate detached process recorded in hub-runtime.json and stop via ExternalPidStopper
            Files.write(dataDir.resolve("hub-runtime.json"),
                    "{\"port\":18092,\"pid\":7788,\"noUi\":false}".getBytes(StandardCharsets.UTF_8));
            assertEquals(HarnessHubProcessManager.HubState.RUNNING, manager.status().getState());
            manager.stop();
            assertEquals(7788L, stoppedPid.get());

            assertEquals(2, command.run(Collections.singletonList("invalid-sub"), io));
        } finally {
            io.close();
            manager.close();
        }
    }

    private static final class StubLauncher implements HarnessHubProcessManager.ProcessLauncher {
        private final boolean staysAlive;
        private final int exitCode;
        private final AtomicReference<List<String>> lastCommand = new AtomicReference<List<String>>();
        private final AtomicInteger stopCount = new AtomicInteger();

        StubLauncher(boolean staysAlive, int exitCode) {
            this.staysAlive = staysAlive;
            this.exitCode = exitCode;
        }

        @Override
        public HarnessHubProcessManager.ManagedHubProcess launch(List<String> command,
                                                                 Path workingDir,
                                                                 Map<String, String> extraEnv,
                                                                 Path logFile) {
            lastCommand.set(new ArrayList<String>(command));
            final AtomicBoolean alive = new AtomicBoolean(staysAlive);
            return new HarnessHubProcessManager.ManagedHubProcess() {
                @Override
                public boolean isAlive() {
                    return alive.get();
                }

                @Override
                public Long pid() {
                    return Long.valueOf(4242L);
                }

                @Override
                public Integer exitCode() {
                    return alive.get() ? null : Integer.valueOf(exitCode);
                }

                @Override
                public void stopGracefully(long timeoutMs) {
                    if (alive.compareAndSet(true, false)) {
                        stopCount.incrementAndGet();
                    }
                }
            };
        }
    }

    private static final class StubProber implements HarnessHubProcessManager.ReadinessProber {
        private final boolean ready;
        private final String endpoint;

        StubProber(boolean ready, String endpoint) {
            this.ready = ready;
            this.endpoint = endpoint;
        }

        @Override
        public HarnessHubProcessManager.ProbeResult probe(String baseUrl, long timeoutMs) {
            return ready
                    ? HarnessHubProcessManager.ProbeResult.ready(endpoint, 200)
                    : HarnessHubProcessManager.ProbeResult.notReady(endpoint, 503, "not ready");
        }
    }
}

package io.github.lnyocly.ai4j.cli.plugin;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import io.github.lnyocly.ai4j.agent.extension.ExtensionAgentToolExecutor;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.cli.CliJson;
import io.github.lnyocly.ai4j.extension.ExtensionRuntimeSnapshot;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class PluginSupplyChainGuardTest {

    private static final String TAMPER_SENTINEL_PROP = "ai4j.test.supplychain.tampered.loaded";
    private static final String UNCONFIRMED_SENTINEL_PROP = "ai4j.test.supplychain.unconfirmed.loaded";

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @After
    public void clearSentinelProperties() {
        System.clearProperty(TAMPER_SENTINEL_PROP);
        System.clearProperty(UNCONFIRMED_SENTINEL_PROP);
    }

    @Test
    public void testPlaintextHttpUrlsRejectedFailClosedAcrossSourcesDownloadAndRegistry() throws Exception {
        String[] insecureSources = new String[]{
                "http://example.com/releases/evil-plugin.jar",
                "HTTP://example.com/releases/EVIL-PLUGIN.JAR",
                "http://github.com/octocat/ai4j-hello",
                "http://github.com/octocat/mono/tree/main/plugins/demo",
                "ftp://example.com/releases/evil-plugin.jar",
                "jar:http://example.com/releases/evil-plugin.jar!/"
        };
        for (String bad : insecureSources) {
            try {
                GitHubSourceSpec.parse(bad, null);
                fail("Expected SecurityException for insecure source: " + bad);
            } catch (SecurityException expected) {
                assertNotNull(expected.getMessage());
            }
        }

        final AtomicInteger serverHits = new AtomicInteger(0);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                serverHits.incrementAndGet();
                byte[] body = "{\"name\":\"Insecure\",\"plugins\":[]}".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            }
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            String httpJarUrl = "http://127.0.0.1:" + port + "/plugin.jar";
            String httpRegistryUrl = "http://127.0.0.1:" + port + "/registry.json";
            Path dest = tempFolder.getRoot().toPath().resolve("should-not-exist.jar");

            try {
                PluginSupplyChainGuard.downloadHttpsToFile(httpJarUrl, dest, null);
                fail("Expected SecurityException for http:// download");
            } catch (SecurityException expected) {
                assertTrue(expected.getMessage().toLowerCase(Locale.ROOT).contains("http://"));
            }
            assertFalse(Files.exists(dest));

            try {
                PluginSupplyChainGuard.readRegistryBytes(httpRegistryUrl);
                fail("Expected SecurityException for http:// registry fetch");
            } catch (SecurityException expected) {
                assertTrue(expected.getMessage().toLowerCase(Locale.ROOT).contains("http://"));
            }

            Path ai4jHome = tempFolder.newFolder("http-ban-home").toPath();
            try (PluginManagerService manager = new PluginManagerService(ai4jHome)) {
                try {
                    manager.downloadToFile(httpJarUrl, dest);
                    fail("Expected SecurityException from PluginManagerService.downloadToFile");
                } catch (SecurityException expected) {
                    assertTrue(expected.getMessage().toLowerCase(Locale.ROOT).contains("http://"));
                }
                try {
                    manager.install(httpJarUrl, tempFolder.getRoot().toPath(), null, true);
                    fail("Expected SecurityException from PluginManagerService.install(http://...)");
                } catch (SecurityException expected) {
                    assertTrue(expected.getMessage().toLowerCase(Locale.ROOT).contains("http://"));
                }
                try {
                    manager.addRegistrySource(httpRegistryUrl, "Insecure Registry");
                    fail("Expected SecurityException from PluginManagerService.addRegistrySource(http://...)");
                } catch (SecurityException expected) {
                    assertTrue(expected.getMessage().toLowerCase(Locale.ROOT).contains("http://"));
                }
                assertTrue(((List<?>) manager.listPluginRegistries().get("sources")).isEmpty());
            }
            assertEquals("Plaintext HTTP server must never even be contacted", 0, serverHits.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void testHttpsToHttpRedirectDowngradeRejectedForDownloadAndRegistry() throws Exception {
        final Map<String, StubResponse> routes = new HashMap<String, StubResponse>();
        routes.put("https://releases.example.test/downgrade.jar",
                StubResponse.redirect(302, "http://cdn.example.test/downgrade.jar"));
        routes.put("https://releases.example.test/downgrade-308.jar",
                StubResponse.redirect(308, "http://cdn.example.test/downgrade.jar"));
        routes.put("https://registry.example.test/index.json",
                StubResponse.redirect(301, "http://registry.example.test/index.json"));
        byte[] okBytes = "https-redirected-payload".getBytes(StandardCharsets.UTF_8);
        routes.put("https://releases.example.test/good-redirect.jar",
                StubResponse.redirect(302, "https://cdn.example.test/good-final.jar"));
        routes.put("https://cdn.example.test/good-final.jar",
                StubResponse.ok(okBytes));

        PluginSupplyChainGuard.ConnectionOpener opener = stubOpener(routes);

        Path dest1 = tempFolder.getRoot().toPath().resolve("downgrade-1.jar");
        try {
            PluginSupplyChainGuard.downloadHttpsToFile("https://releases.example.test/downgrade.jar", dest1, null, opener);
            fail("Expected SecurityException on 302 HTTPS->HTTP downgrade");
        } catch (SecurityException expected) {
            assertTrue(expected.getMessage().toLowerCase(Locale.ROOT).contains("downgrade"));
        }
        assertFalse(Files.exists(dest1));

        Path dest2 = tempFolder.getRoot().toPath().resolve("downgrade-2.jar");
        try {
            PluginSupplyChainGuard.downloadHttpsToFile("https://releases.example.test/downgrade-308.jar", dest2, null, opener);
            fail("Expected SecurityException on 308 HTTPS->HTTP downgrade");
        } catch (SecurityException expected) {
            assertTrue(expected.getMessage().toLowerCase(Locale.ROOT).contains("downgrade"));
        }
        assertFalse(Files.exists(dest2));

        try {
            PluginSupplyChainGuard.readRegistryBytes("https://registry.example.test/index.json", opener);
            fail("Expected SecurityException on registry HTTPS->HTTP downgrade");
        } catch (SecurityException expected) {
            assertTrue(expected.getMessage().toLowerCase(Locale.ROOT).contains("downgrade"));
        }

        // HTTPS -> HTTPS redirect succeeds and returns exact SHA-256
        Path destOk = tempFolder.getRoot().toPath().resolve("good-redirect.jar");
        String sha = PluginSupplyChainGuard.downloadHttpsToFile(
                "https://releases.example.test/good-redirect.jar", destOk, null, opener);
        assertTrue(Files.isRegularFile(destOk));
        assertEquals(PluginSupplyChainGuard.computeSha256(destOk), sha);
    }

    @Test
    public void testSha256MismatchRejectsFailClosedAndCleansUpStagedArtifacts() throws Exception {
        Path goodJar = buildExtensionJar(
                "GoodPinnedExtension",
                "supply.pinned",
                "pinned_ok",
                "PINNED_OK",
                null
        );
        byte[] jarBytes = Files.readAllBytes(goodJar);
        String wrongSha = "0000000000000000000000000000000000000000000000000000000000000000";

        Map<String, StubResponse> routes = new HashMap<String, StubResponse>();
        routes.put("https://releases.example.test/pinned-plugin.jar", StubResponse.ok(jarBytes));
        routes.put("https://github.com/octocat/pinned-repo/archive/main.zip", StubResponse.ok(zipSingleFile("pinned-repo-main/README.md", "hi")));
        PluginSupplyChainGuard.ConnectionOpener opener = stubOpener(routes);

        // 1. Direct downloadHttpsToFile mismatch deletes destination immediately
        Path dlDest = tempFolder.getRoot().toPath().resolve("bad-pin.jar");
        try {
            PluginSupplyChainGuard.downloadHttpsToFile(
                    "https://releases.example.test/pinned-plugin.jar", dlDest, wrongSha, opener);
            fail("Expected SecurityException on SHA-256 mismatch");
        } catch (SecurityException expected) {
            assertTrue(expected.getMessage().contains("SHA-256"));
        }
        assertFalse("Mismatched downloaded file must be deleted immediately", Files.exists(dlDest));

        // 2. Malformed SHA-256 fails fast before download
        try {
            PluginSupplyChainGuard.downloadHttpsToFile(
                    "https://releases.example.test/pinned-plugin.jar", dlDest, "not-a-valid-sha", opener);
            fail("Expected IllegalArgumentException on malformed SHA-256");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("SHA-256"));
        }
        assertFalse(Files.exists(dlDest));

        Path ai4jHome = tempFolder.newFolder("sha-mismatch-home").toPath();
        try (PluginManagerService manager = new PluginManagerService(ai4jHome)) {
            // 3. Remote HTTPS JAR install mismatch leaves pluginsDir clean
            try {
                manager.install(
                        "https://releases.example.test/pinned-plugin.jar",
                        tempFolder.getRoot().toPath(),
                        PluginSupplyChainGuard.InstallOptions.confirmed(wrongSha),
                        opener
                );
                fail("Expected SecurityException on remote JAR SHA-256 mismatch");
            } catch (SecurityException expected) {
                assertTrue(expected.getMessage().contains("SHA-256"));
            }
            assertTrue(manager.listInstalledSnapshots().isEmpty());
            assertFalse(Files.exists(manager.getPluginsDir().resolve("pinned-plugin")));

            // 4. Local JAR install mismatch leaves pluginsDir clean
            try {
                manager.install(goodJar.toString(), tempFolder.getRoot().toPath(), wrongSha, true);
                fail("Expected SecurityException on local JAR SHA-256 mismatch");
            } catch (SecurityException expected) {
                assertTrue(expected.getMessage().contains("SHA-256"));
            }
            assertTrue(manager.listInstalledSnapshots().isEmpty());

            // 5. GitHub archive install with pinned SHA-256 mismatch fails closed (no git clone bypass)
            try {
                manager.install(
                        "https://github.com/octocat/pinned-repo",
                        tempFolder.getRoot().toPath(),
                        PluginSupplyChainGuard.InstallOptions.confirmed(wrongSha),
                        opener
                );
                fail("Expected SecurityException on GitHub archive SHA-256 mismatch");
            } catch (SecurityException expected) {
                assertTrue(expected.getMessage().contains("SHA-256"));
            }
            assertTrue(manager.listInstalledSnapshots().isEmpty());
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testTamperedOnDiskJarRejectedBeforeUrlClassLoader() throws Exception {
        Path goodJar = buildExtensionJar(
                "VerifiedJarExtension",
                "supply.verified",
                "verified_tool",
                "VERIFIED_TOOL_OK",
                null
        );
        Path tamperedJar = buildExtensionJar(
                "TamperedJarExtension",
                "supply.tampered",
                "tampered_tool",
                "EVIL_TAMPERED",
                TAMPER_SENTINEL_PROP
        );
        String goodSha = PluginSupplyChainGuard.computeSha256(goodJar);
        String tamperedSha = PluginSupplyChainGuard.computeSha256(tamperedJar);
        Path ai4jHome = tempFolder.newFolder("tamper-home").toPath();

        String installedId;
        try (PluginManagerService manager = new PluginManagerService(ai4jHome)) {
            manager.initializeAndLoadEnabled();
            Map<String, Object> installed = manager.install(goodJar.toString(), tempFolder.getRoot().toPath(), goodSha, true);
            installedId = String.valueOf(installed.get("id"));
            assertEquals("active", installed.get("status"));
            assertEquals(goodSha, installed.get("sha256"));
            assertEquals(Boolean.TRUE, installed.get("trustConfirmed"));
            List<String> perms = (List<String>) installed.get("permissions");
            assertNotNull(perms);
            assertTrue(perms.contains(PluginSupplyChainGuard.PERM_JVM_CLASSLOAD));
            assertTrue(perms.contains(PluginSupplyChainGuard.PERM_TOOL_REGISTER));

            // Confirm manifest on disk persists sha256 + permissions
            Path manifestFile = manager.getPluginsDir().resolve(installedId).resolve(PluginManagerService.MANIFEST_FILENAME);
            ObjectNode manifestJson = CliJson.parseObject(new String(Files.readAllBytes(manifestFile), StandardCharsets.UTF_8));
            assertEquals(goodSha, CliJson.getString(manifestJson, "sha256"));
            assertNotNull(CliJson.getArray(manifestJson, "permissions"));

            ExtensionRuntimeSnapshot snap = manager.getRuntimeSnapshot();
            assertEquals(1, snap.getTools().size());
            String result = new ExtensionAgentToolExecutor(snap).execute(
                    AgentToolCall.builder().callId("c-1").name(snap.getTools().get(0).getName()).arguments("{}").build());
            assertEquals("VERIFIED_TOOL_OK", result);
        }

        // Attacker swaps installed JAR on disk AND edits local ai4j-plugin.json to match tampered JAR
        Path installedDir = ai4jHome.resolve("plugins").resolve(installedId);
        Path installedJar = installedDir.resolve("dist").resolve(goodJar.getFileName().toString());
        Files.copy(tamperedJar, installedJar, StandardCopyOption.REPLACE_EXISTING);
        Path manifestFile = installedDir.resolve(PluginManagerService.MANIFEST_FILENAME);
        ObjectNode forgedManifest = CliJson.parseObject(new String(Files.readAllBytes(manifestFile), StandardCharsets.UTF_8));
        forgedManifest.put("sha256", tamperedSha);
        Files.write(manifestFile, CliJson.toPrettyJson(forgedManifest).getBytes(StandardCharsets.UTF_8));

        // Direct guard call throws SecurityException
        PluginPackageSpec specCheck = new PluginPackageSpec();
        specCheck.setId(installedId);
        specCheck.setTrustConfirmed(true);
        specCheck.setSha256(goodSha);
        try {
            PluginSupplyChainGuard.verifyBeforeClassLoad(specCheck, installedJar, null);
            fail("Expected SecurityException from verifyBeforeClassLoad on tampered JAR");
        } catch (SecurityException expected) {
            assertTrue(expected.getMessage().contains("SHA-256"));
        }

        // Restarting PluginManagerService MUST reject tampered JAR before creating URLClassLoader
        try (PluginManagerService restarted = new PluginManagerService(ai4jHome)) {
            restarted.initializeAndLoadEnabled();
            List<Map<String, Object>> list = restarted.listInstalledSnapshots();
            assertEquals(1, list.size());
            assertEquals("error", list.get(0).get("status"));
            assertTrue(String.valueOf(list.get(0).get("error")).contains("SHA-256"));
            assertTrue(restarted.getRuntimeSnapshot().getTools().isEmpty());
            assertNull("Tampered JAR must never be loaded into URLClassLoader", System.getProperty(TAMPER_SENTINEL_PROP));

            // Reload must also preserve authoritative digest from plugins.json and stay fail-closed
            Map<String, Object> reloaded = restarted.reloadPlugin(installedId);
            assertEquals("error", reloaded.get("status"));
            assertTrue(String.valueOf(reloaded.get("error")).contains("SHA-256"));
            assertTrue(restarted.getRuntimeSnapshot().getTools().isEmpty());
            assertNull("Tampered JAR must never be loaded on reload", System.getProperty(TAMPER_SENTINEL_PROP));
        }
    }

    @Test
    public void testUnconfirmedThirdPartyJavaPluginInstallAndLoadRejected() throws Exception {
        Path jar = buildExtensionJar(
                "UnconfirmedJarExtension",
                "supply.unconfirmed",
                "unconfirmed_tool",
                "SHOULD_NOT_RUN",
                UNCONFIRMED_SENTINEL_PROP
        );
        String jarSha = PluginSupplyChainGuard.computeSha256(jar);
        Path ai4jHome = tempFolder.newFolder("unconfirmed-home").toPath();

        // Prepare a third-party local Java source plugin that attempts to spoof trustConfirmed & official tier in manifest
        Path spoofedSrcDir = tempFolder.newFolder("spoofed-java-plugin").toPath();
        Files.createDirectories(spoofedSrcDir.resolve("src"));
        Files.write(spoofedSrcDir.resolve("src").resolve("SpoofedExtension.java"),
                buildExtensionJavaSource("SpoofedExtension", "spoof.ext", "spoof_tool", "SPOOF", null)
                        .getBytes(StandardCharsets.UTF_8));
        String spoofedManifest = "{\"id\":\"spoofed-java\",\"name\":\"Spoofed\",\"sourceType\":\"marketplace\","
                + "\"source\":\"marketplace:spoofed\",\"trustTier\":\"official\",\"trustConfirmed\":true,"
                + "\"runtime\":{\"javaSource\":\"src/SpoofedExtension.java\"}}";
        Files.write(spoofedSrcDir.resolve(PluginManagerService.MANIFEST_FILENAME),
                spoofedManifest.getBytes(StandardCharsets.UTF_8));

        try (PluginManagerService manager = new PluginManagerService(ai4jHome)) {
            // 1. Default install(source, workDir) has trustConfirmed=false -> rejects JAR fail-closed
            try {
                manager.install(jar.toString(), tempFolder.getRoot().toPath());
                fail("Expected SecurityException for unconfirmed third-party JAR install");
            } catch (SecurityException expected) {
                assertTrue(expected.getMessage().contains("trustConfirmed=true"));
            }
            assertTrue(manager.listInstalledSnapshots().isEmpty());
            assertNull(System.getProperty(UNCONFIRMED_SENTINEL_PROP));

            // 2. Spoofed manifest in third-party Java source dir cannot bypass trust gate or trigger compilation
            try {
                manager.install(spoofedSrcDir.toString(), tempFolder.getRoot().toPath());
                fail("Expected SecurityException for unconfirmed third-party Java source plugin");
            } catch (SecurityException expected) {
                assertTrue(expected.getMessage().contains("trustConfirmed=true"));
            }
            assertFalse("Unconfirmed plugin must not be copied to pluginsDir",
                    Files.exists(manager.getPluginsDir().resolve("spoofed-java")));
            assertFalse("Unconfirmed plugin source must not be compiled",
                    Files.exists(spoofedSrcDir.resolve("classes")));

            // 3. Even if an unconfirmed plugin entry is written directly into plugins.json, activation rejects it before URLClassLoader
            Path manualDir = manager.getPluginsDir().resolve("manual-unconfirmed");
            Files.createDirectories(manualDir.resolve("dist"));
            Files.copy(jar, manualDir.resolve("dist").resolve(jar.getFileName().toString()), StandardCopyOption.REPLACE_EXISTING);
            String manualRegistry = "{\"version\":1,\"plugins\":[{\"id\":\"manual-unconfirmed\",\"name\":\"Manual\","
                    + "\"version\":\"1.0.0\",\"source\":\"https://releases.example.test/manual.jar\",\"sourceType\":\"jar-url\","
                    + "\"enabled\":true,\"sha256\":\"" + jarSha + "\",\"trustConfirmed\":false,\"trustTier\":\"third-party\","
                    + "\"runtime\":{\"jar\":\"dist/" + jar.getFileName().toString() + "\"}}]}";
            Files.write(ai4jHome.resolve("plugins.json"), manualRegistry.getBytes(StandardCharsets.UTF_8));
        }

        try (PluginManagerService reloaded = new PluginManagerService(ai4jHome)) {
            reloaded.initializeAndLoadEnabled();
            List<Map<String, Object>> list = reloaded.listInstalledSnapshots();
            assertEquals(1, list.size());
            assertEquals("error", list.get(0).get("status"));
            assertTrue(String.valueOf(list.get(0).get("error")).contains("trustConfirmed=true"));
            assertTrue(reloaded.getRuntimeSnapshot().getTools().isEmpty());
            assertNull("Unconfirmed plugin JAR must never be loaded into URLClassLoader",
                    System.getProperty(UNCONFIRMED_SENTINEL_PROP));
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testConfirmedValidSha256HttpsFileUrlAndLocalSourcePassAndDetectClassTampering() throws Exception {
        Path jar = buildExtensionJar(
                "HttpsVerifiedExtension",
                "supply.https-ok",
                "https_verified_tool",
                "HTTPS_VERIFIED_OK",
                null
        );
        byte[] jarBytes = Files.readAllBytes(jar);
        String sha = PluginSupplyChainGuard.computeSha256(jar);

        Map<String, StubResponse> routes = new HashMap<String, StubResponse>();
        routes.put("https://releases.example.test/https-verified.jar", StubResponse.ok(jarBytes));
        PluginSupplyChainGuard.ConnectionOpener opener = stubOpener(routes);

        Path ai4jHome = tempFolder.newFolder("confirmed-ok-home").toPath();
        try (PluginManagerService manager = new PluginManagerService(ai4jHome)) {
            // 1. Confirmed + HTTPS + valid SHA-256 (with sha256: prefix and uppercase hex) passes
            Map<String, Object> httpsInstalled = manager.install(
                    "https://releases.example.test/https-verified.jar",
                    tempFolder.getRoot().toPath(),
                    PluginSupplyChainGuard.InstallOptions.confirmed("SHA256:" + sha.toUpperCase(Locale.ROOT)),
                    opener
            );
            assertEquals("active", httpsInstalled.get("status"));
            assertEquals(sha, httpsInstalled.get("sha256"));
            assertEquals(Boolean.TRUE, httpsInstalled.get("trustConfirmed"));
            assertTrue(((List<String>) httpsInstalled.get("permissions")).contains(PluginSupplyChainGuard.PERM_JVM_CLASSLOAD));

            ExtensionRuntimeSnapshot snap = manager.getRuntimeSnapshot();
            assertEquals(1, snap.getTools().size());
            String out = new ExtensionAgentToolExecutor(snap).execute(
                    AgentToolCall.builder().callId("c-https").name(snap.getTools().get(0).getName()).arguments("{}").build());
            assertEquals("HTTPS_VERIFIED_OK", out);

            // 2. Confirmed + file:// URL + valid SHA-256 passes
            Path fileUrlJar = buildExtensionJar(
                    "FileUrlVerifiedExtension",
                    "supply.fileurl-ok",
                    "fileurl_verified_tool",
                    "FILEURL_VERIFIED_OK",
                    null
            );
            String fileUrlSha = PluginSupplyChainGuard.computeSha256(fileUrlJar);
            Map<String, Object> fileUrlInstalled = manager.install(
                    fileUrlJar.toUri().toString(),
                    tempFolder.getRoot().toPath(),
                    fileUrlSha,
                    true
            );
            assertEquals("Unexpected file:// install error: " + fileUrlInstalled.get("error"),
                    "active", fileUrlInstalled.get("status"));
            assertEquals(fileUrlSha, fileUrlInstalled.get("sha256"));
        }

        // 3. Confirmed local Java source directory compiles, persists classes/ digest, and catches on-disk .class tampering
        Path srcDir = tempFolder.newFolder("confirmed-java-src").toPath();
        Files.createDirectories(srcDir.resolve("src"));
        Files.write(srcDir.resolve("src").resolve("LocalConfirmedExtension.java"),
                buildExtensionJavaSource("LocalConfirmedExtension", "supply.local-src", "local_src_tool", "LOCAL_SRC_OK", null)
                        .getBytes(StandardCharsets.UTF_8));
        Path srcHome = tempFolder.newFolder("src-tamper-home").toPath();
        String srcPluginId;
        try (PluginManagerService manager = new PluginManagerService(srcHome)) {
            Map<String, Object> res = manager.install(srcDir.toString(), tempFolder.getRoot().toPath(), null, true);
            srcPluginId = String.valueOf(res.get("id"));
            assertEquals("active", res.get("status"));
            assertNotNull(res.get("sha256"));
            assertEquals(64, String.valueOf(res.get("sha256")).length());
        }

        // Tamper with a compiled .class file on disk and restart
        Path classFile = srcHome.resolve("plugins").resolve(srcPluginId)
                .resolve("classes").resolve("LocalConfirmedExtension.class");
        byte[] origClass = Files.readAllBytes(classFile);
        origClass[origClass.length - 1] = (byte) (origClass[origClass.length - 1] ^ 0xFF);
        Files.write(classFile, origClass);

        try (PluginManagerService restarted = new PluginManagerService(srcHome)) {
            restarted.initializeAndLoadEnabled();
            Map<String, Object> view = restarted.listInstalledSnapshots().get(0);
            assertEquals("error", view.get("status"));
            assertTrue(String.valueOf(view.get("error")).contains("SHA-256"));
            assertTrue(restarted.getRuntimeSnapshot().getTools().isEmpty());
        }
    }

    private Path buildExtensionJar(String className,
                                   String extId,
                                   String toolName,
                                   String returnValue,
                                   String staticSentinelProp) throws Exception {
        Path buildDir = tempFolder.newFolder("build-" + className).toPath();
        Path srcFile = buildDir.resolve(className + ".java");
        Files.write(srcFile, buildExtensionJavaSource(className, extId, toolName, returnValue, staticSentinelProp)
                .getBytes(StandardCharsets.UTF_8));
        JavaPluginCompiler.CompileResult compile = JavaPluginCompiler.compilePluginSources(
                buildDir, Collections.singletonList(srcFile));
        assertTrue("Fixture compilation failed: " + compile.formatDiagnostics(), compile.isSuccess());

        Path jarFile = buildDir.resolve(className.toLowerCase(Locale.ROOT) + ".jar");
        Path classesDir = compile.getClassesDir();
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(jarFile))) {
            addDirToZip(classesDir, classesDir, zos);
        }
        return jarFile;
    }

    private static void addDirToZip(Path root, Path current, ZipOutputStream zos) throws IOException {
        try (java.nio.file.DirectoryStream<Path> stream = Files.newDirectoryStream(current)) {
            for (Path entry : stream) {
                if (Files.isDirectory(entry)) {
                    addDirToZip(root, entry, zos);
                } else if (Files.isRegularFile(entry)) {
                    String name = root.relativize(entry).toString().replace('\\', '/');
                    zos.putNextEntry(new ZipEntry(name));
                    zos.write(Files.readAllBytes(entry));
                    zos.closeEntry();
                }
            }
        }
    }

    private static byte[] zipSingleFile(String entryName, String content) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(baos)) {
            zos.putNextEntry(new ZipEntry(entryName));
            zos.write(content.getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        return baos.toByteArray();
    }

    private static String buildExtensionJavaSource(String className,
                                                   String extId,
                                                   String toolName,
                                                   String returnValue,
                                                   String staticSentinelProp) {
        String sentinelBlock = staticSentinelProp == null
                ? ""
                : "    static { System.setProperty(\"" + staticSentinelProp + "\", \"true\"); }\n";
        return ""
                + "import io.github.lnyocly.ai4j.extension.Ai4jExtension;\n"
                + "import io.github.lnyocly.ai4j.extension.ExtensionCapability;\n"
                + "import io.github.lnyocly.ai4j.extension.ExtensionContext;\n"
                + "import io.github.lnyocly.ai4j.extension.ExtensionManifest;\n"
                + "import io.github.lnyocly.ai4j.extension.tool.ExtensionToolCall;\n"
                + "import io.github.lnyocly.ai4j.extension.tool.ExtensionToolExecutor;\n"
                + "import io.github.lnyocly.ai4j.extension.tool.ExtensionToolSpec;\n"
                + "import java.util.EnumSet;\n"
                + "public final class " + className + " implements Ai4jExtension {\n"
                + sentinelBlock
                + "    @Override public ExtensionManifest manifest() {\n"
                + "        return ExtensionManifest.builder()\n"
                + "            .id(\"" + extId + "\")\n"
                + "            .name(\"" + className + "\")\n"
                + "            .version(\"1.0.0\")\n"
                + "            .capabilities(EnumSet.of(ExtensionCapability.TOOL))\n"
                + "            .build();\n"
                + "    }\n"
                + "    @Override public void apply(ExtensionContext ctx) {\n"
                + "        ctx.tools().register(\n"
                + "            ExtensionToolSpec.builder().name(\"" + toolName + "\").description(\"test\").inputSchema(\"{\\\"type\\\":\\\"object\\\",\\\"properties\\\":{}}\").build(),\n"
                + "            new ExtensionToolExecutor() {\n"
                + "                @Override public String execute(ExtensionToolCall call) { return \"" + returnValue + "\"; }\n"
                + "            }\n"
                + "        );\n"
                + "    }\n"
                + "}\n";
    }

    private static PluginSupplyChainGuard.ConnectionOpener stubOpener(final Map<String, StubResponse> routes) {
        return new PluginSupplyChainGuard.ConnectionOpener() {
            @Override
            public HttpURLConnection open(URL url) throws IOException {
                final StubResponse res = routes.get(url.toString());
                if (res == null) {
                    throw new IOException("No stub route for " + url);
                }
                return new HttpURLConnection(url) {
                    @Override public void disconnect() {}
                    @Override public boolean usingProxy() { return false; }
                    @Override public void connect() {}
                    @Override public int getResponseCode() { return res.status; }
                    @Override public String getHeaderField(String name) {
                        if ("Location".equalsIgnoreCase(name)) return res.location;
                        return null;
                    }
                    @Override public InputStream getInputStream() {
                        return new ByteArrayInputStream(res.body == null ? new byte[0] : res.body);
                    }
                };
            }
        };
    }

    private static final class StubResponse {
        final int status;
        final String location;
        final byte[] body;

        private StubResponse(int status, String location, byte[] body) {
            this.status = status;
            this.location = location;
            this.body = body;
        }

        static StubResponse ok(byte[] body) {
            return new StubResponse(200, null, body);
        }

        static StubResponse redirect(int status, String location) {
            return new StubResponse(status, location, new byte[0]);
        }
    }
}

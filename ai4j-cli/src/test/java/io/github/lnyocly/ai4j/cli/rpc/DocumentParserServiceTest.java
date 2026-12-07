package io.github.lnyocly.ai4j.cli.rpc;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import io.github.lnyocly.ai4j.cli.ApprovalMode;
import io.github.lnyocly.ai4j.cli.rpc.knowledge.DocumentParserLoaderAdapter;
import io.github.lnyocly.ai4j.rag.ingestion.IngestionSource;
import io.github.lnyocly.ai4j.rag.ingestion.LoadedDocument;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class DocumentParserServiceTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private String originalUserHome;

    @Before
    public void setUp() throws Exception {
        originalUserHome = System.getProperty("user.home");
        Path isolatedHome = tempFolder.newFolder("home").toPath();
        System.setProperty("user.home", isolatedHome.toString());
    }

    @After
    public void tearDown() {
        if (originalUserHome != null) {
            System.setProperty("user.home", originalUserHome);
        }
    }

    @Test
    public void testDocxAndPdfFallbackParsingAndSha256Cache() throws Exception {
        Path ws = tempFolder.newFolder("ws-doc").toPath();
        DocumentParserService service = new DocumentParserService(ws);

        // 1. Minimal DOCX zip
        Path docx = ws.resolve("spec.docx");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(docx))) {
            zos.putNextEntry(new ZipEntry("word/document.xml"));
            String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                    + "<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\">"
                    + "<w:body>"
                    + "<w:p><w:pPr><w:pStyle w:val=\"Heading1\"/></w:pPr><w:r><w:t>Architecture</w:t></w:r></w:p>"
                    + "<w:p><w:r><w:t>AI4J Studio parses Office documents cleanly.</w:t></w:r></w:p>"
                    + "</w:body></w:document>";
            zos.write(xml.getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }

        Map<String, Object> first = service.parseDocument(docx);
        assertEquals("builtin", first.get("parser"));
        assertEquals(Boolean.FALSE, first.get("cached"));
        assertTrue(String.valueOf(first.get("markdown")).contains("## Architecture"));
        assertTrue(String.valueOf(first.get("markdown")).contains("AI4J Studio parses Office documents cleanly."));

        // Second parse hits SHA-256 disk cache
        Map<String, Object> second = service.parseDocument(docx);
        assertEquals("cache", second.get("parser"));
        assertEquals(Boolean.TRUE, second.get("cached"));
        assertEquals(first.get("sha256"), second.get("sha256"));

        // 2. Minimal PDF with uncompressed BT...ET text block
        Path pdf = ws.resolve("notes.pdf");
        String pdfRaw = "%PDF-1.4\n"
                + "1 0 obj << /Type /Page >> endobj\n"
                + "2 0 obj << /Length 44 >> stream\n"
                + "BT /F1 12 Tf (Hello AI4J PDF Parser!) Tj ET\n"
                + "endstream endobj\n%%EOF\n";
        Files.write(pdf, pdfRaw.getBytes(StandardCharsets.ISO_8859_1));

        Map<String, Object> pdfRes = service.parseDocument(pdf);
        assertEquals("builtin", pdfRes.get("parser"));
        assertTrue(String.valueOf(pdfRes.get("markdown")).contains("Hello AI4J PDF Parser!"));
        assertTrue(String.valueOf(pdfRes.get("markdown")).contains("Estimated Pages: 1"));

        // 3. Audio/Video structured metadata helper (never throws MalformedInputException)
        Path mp3 = ws.resolve("clip.mp3");
        Files.write(mp3, new byte[]{0x49, 0x44, 0x33, 0x03, 0x00, (byte) 0xFF, (byte) 0xFB});
        Map<String, Object> audioMeta = service.buildMediaMetadataResponse(mp3, "clip.mp3", Arrays.asList("text", "image"));
        assertEquals("audio", audioMeta.get("kind"));
        assertEquals(Boolean.FALSE, audioMeta.get("modelSupportsModality"));
        assertTrue(String.valueOf(audioMeta.get("hint")).contains("audio"));
    }

    @Test
    public void testMinerUTier1AndHttpUploadAndOpenInApp() throws Exception {
        final AtomicInteger mineruCalls = new AtomicInteger(0);
        HttpServer mineru = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mineru.createContext("/parse", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                mineruCalls.incrementAndGet();
                byte[] out = "{\"markdown\":\"# MinerU Parsed\\n\\nExact OCR output.\"}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, out.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(out);
                }
            }
        });
        mineru.start();

        Path ws = tempFolder.newFolder("ws-mineru").toPath();
        try {
            DocumentParserService parser = new DocumentParserService(ws);
            parser.configure(true, "http://127.0.0.1:" + mineru.getAddress().getPort() + "/parse", "mineru-key");

            Path pdf = ws.resolve("scan.pdf");
            Files.write(pdf, "%PDF-1.4\n%%EOF\n".getBytes(StandardCharsets.ISO_8859_1));

            Map<String, Object> res1 = parser.parseDocument(pdf);
            assertEquals("mineru", res1.get("parser"));
            assertTrue(String.valueOf(res1.get("markdown")).contains("Exact OCR output."));
            assertEquals(1, mineruCalls.get());

            // Cache prevents repeat MinerU call
            Map<String, Object> res2 = parser.parseDocument(pdf);
            assertEquals("cache", res2.get("parser"));
            assertEquals(1, mineruCalls.get());

            // Upload endpoint + OpenInApp path validation
            String token = "upload-token";
            Ai4jHttpDaemonServer daemon = new Ai4jHttpDaemonServer(
                    "127.0.0.1", 0, token, ws,
                    Collections.<String, String>emptyMap(), new Properties(),
                    null, null, null, null, null, ApprovalMode.SAFE, true, false, false, null);
            daemon.start();
            try {
                String b64 = Base64.getEncoder().encodeToString("hello upload".getBytes(StandardCharsets.UTF_8));
                String uploadJson = "{\"name\":\"report.txt\",\"mimeType\":\"text/plain\",\"contentBase64\":\"" + b64 + "\"}";
                String uploadResp = httpPost(daemon.getUrl() + "/files/upload", token, uploadJson);
                assertTrue(uploadResp.contains(".ai4j/attachments/"));
                assertTrue(uploadResp.contains("/files/raw?path="));
                assertTrue(uploadResp.contains("\"sizeBytes\":12"));
            } finally {
                daemon.close();
            }

            // OpenInAppService unit verification (command building + traversal guard)
            final List<List<String>> launched = new ArrayList<List<String>>();
            OpenInAppService openService = new OpenInAppService(new OpenInAppService.ProcessLauncher() {
                @Override
                public void launch(List<String> command, Path workingDir) {
                    launched.add(command);
                }
            }, "Windows 11");
            Path srcFile = ws.resolve("src/App.java");
            Files.createDirectories(srcFile.getParent());
            Files.write(srcFile, "class App {}\n".getBytes(StandardCharsets.UTF_8));

            Map<String, Object> okIdea = openService.openInApp(ws, null, "src/App.java", "idea", Integer.valueOf(42));
            assertEquals(Boolean.TRUE, okIdea.get("opened"));
            assertEquals(1, launched.size());
            assertEquals("idea64.exe", launched.get(0).get(0));
            assertEquals("--line", launched.get(0).get(1));
            assertEquals("42", launched.get(0).get(2));

            Map<String, Object> blockedTraversal = openService.openInApp(ws, null, "../../etc/passwd", "vscode", null);
            assertEquals(Boolean.FALSE, blockedTraversal.get("opened"));
            assertFalse(String.valueOf(blockedTraversal.get("error")).isEmpty());
        } finally {
            mineru.stop(0);
        }
    }

    @Test
    public void testCloudV4AndCloudLiteDualPathsAndEngineIsolatedCache() throws Exception {
        final AtomicInteger v4Calls = new AtomicInteger(0);
        final AtomicInteger liteCalls = new AtomicInteger(0);
        final AtomicReference<String> v4Auth = new AtomicReference<String>();
        final AtomicReference<String> liteAuth = new AtomicReference<String>("unset");
        final byte[] v4Zip = buildMinerUZip(
                "# V4 OCR Output\n\nScanned invoice total: 4200.",
                "[{\"type\":\"text\",\"text\":\"Scanned invoice total: 4200.\",\"page_idx\":1,\"bbox\":[100,150,800,350]},"
                        + "{\"type\":\"image\",\"img_path\":\"images/fig1.png\",\"img_caption\":[\"Invoice chart\"],\"page_idx\":1,\"bbox\":[100,400,600,700]}]",
                "images/fig1.png",
                new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A});

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        final String base = "http://127.0.0.1:" + server.getAddress().getPort();
        server.createContext("/api/v4/file-urls/batch", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                v4Calls.incrementAndGet();
                v4Auth.set(exchange.getRequestHeaders().getFirst("Authorization"));
                writeResponse(exchange, 200, "application/json",
                        ("{\"code\":0,\"data\":{\"batch_id\":\"b-1\",\"file_urls\":[\""
                                + base + "/oss/v4.pdf\"]},\"msg\":\"ok\"}").getBytes(StandardCharsets.UTF_8));
            }
        });
        server.createContext("/oss/v4.pdf", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                writeResponse(exchange, 200, "application/octet-stream", new byte[0]);
            }
        });
        server.createContext("/api/v4/extract-results/batch/b-1", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                writeResponse(exchange, 200, "application/json",
                        ("{\"code\":0,\"data\":{\"batch_id\":\"b-1\",\"extract_result\":["
                                + "{\"file_name\":\"scanned.pdf\",\"state\":\"done\",\"full_zip_url\":\""
                                + base + "/v4.zip\"}]},\"msg\":\"ok\"}").getBytes(StandardCharsets.UTF_8));
            }
        });
        server.createContext("/v4.zip", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                writeResponse(exchange, 200, "application/zip", v4Zip);
            }
        });
        server.createContext("/api/v1/agent/parse/file", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                liteCalls.incrementAndGet();
                liteAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
                writeResponse(exchange, 200, "application/json",
                        ("{\"code\":0,\"data\":{\"task_id\":\"lt-1\",\"file_url\":\""
                                + base + "/oss/lite.pdf\"},\"msg\":\"ok\"}").getBytes(StandardCharsets.UTF_8));
            }
        });
        server.createContext("/oss/lite.pdf", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                writeResponse(exchange, 200, "application/octet-stream", new byte[0]);
            }
        });
        server.createContext("/api/v1/agent/parse/lt-1", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                writeResponse(exchange, 200, "application/json",
                        ("{\"code\":0,\"data\":{\"task_id\":\"lt-1\",\"state\":\"done\",\"markdown_url\":\""
                                + base + "/lite.md\"},\"msg\":\"ok\"}").getBytes(StandardCharsets.UTF_8));
            }
        });
        server.createContext("/lite.md", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                writeResponse(exchange, 200, "text/markdown",
                        "# Lite OCR Output\n\nToken-free cloud lite markdown.".getBytes(StandardCharsets.UTF_8));
            }
        });
        server.createContext("/broken/parse/file", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                writeResponse(exchange, 500, "application/json", "{\"code\":-1}".getBytes(StandardCharsets.UTF_8));
            }
        });
        server.start();

        Path ws = tempFolder.newFolder("ws-mineru-dual").toPath();
        try {
            DocumentParserService service = new DocumentParserService(ws);
            Path pdf = ws.resolve("scanned.pdf");
            Files.write(pdf, "%PDF-1.4\n%%EOF\n".getBytes(StandardCharsets.ISO_8859_1));

            // 1. Parse with MinerU disabled -> writes builtin cache
            Map<String, Object> builtinRes = service.parseDocument(pdf);
            assertEquals("builtin", builtinRes.get("parser"));
            assertTrue(String.valueOf(builtinRes.get("markdown")).contains("No embedded text layer"));

            // 2. Enable cloud-lite (no API key, blank endpoint) -> MUST NOT be masked by builtin cache
            service.configure(new DocumentParserMinerUClient.Config(
                    true,
                    DocumentParserMinerUClient.MODE_AUTO,
                    base + "/api/v4",
                    base + "/api/v1/agent",
                    null,
                    null,
                    Collections.<String, String>emptyMap(),
                    10L,
                    5000L
            ));
            Map<String, Object> liteRes = service.parseDocument(pdf);
            assertEquals("mineru", liteRes.get("parser"));
            assertEquals("cloud-lite", liteRes.get("parserEngine"));
            assertTrue(String.valueOf(liteRes.get("markdown")).contains("Token-free cloud lite markdown."));
            assertEquals(1, liteCalls.get());
            assertNull("cloud-lite must NOT send Authorization header", liteAuth.get());

            // Second cloud-lite call hits cloud-lite cache
            Map<String, Object> liteCached = service.parseDocument(pdf);
            assertEquals("cache", liteCached.get("parser"));
            assertEquals("cloud-lite", liteCached.get("parserEngine"));
            assertEquals(1, liteCalls.get());

            // 3. Switch to cloud-v4 via MINERU_API_KEY env var -> MUST NOT be masked by builtin or lite cache
            service.configure(new DocumentParserMinerUClient.Config(
                    true,
                    DocumentParserMinerUClient.MODE_AUTO,
                    base + "/api/v4",
                    base + "/api/v1/agent",
                    null,
                    null,
                    Collections.singletonMap("MINERU_API_KEY", "test-v4-env-key"),
                    10L,
                    5000L
            ));
            Map<String, Object> v4Res = service.parseDocument(pdf);
            assertEquals("mineru", v4Res.get("parser"));
            assertEquals("cloud-v4", v4Res.get("parserEngine"));
            assertTrue(String.valueOf(v4Res.get("markdown")).contains("Scanned invoice total: 4200."));
            assertEquals(1, v4Calls.get());
            assertEquals("Bearer test-v4-env-key", v4Auth.get());

            // 4. DocumentParserLoaderAdapter preserves cloud-v4 layoutBlocks (page + bbox) and MediaAssets
            DocumentParserLoaderAdapter adapter = new DocumentParserLoaderAdapter(service);
            LoadedDocument loaded = adapter.load(IngestionSource.file(pdf.toFile()));
            assertEquals("mineru", loaded.getMetadata().get("parser"));
            assertEquals("cloud-v4", loaded.getMetadata().get("parserEngine"));
            assertEquals(2, loaded.getLayoutBlocks().size());
            assertEquals(Integer.valueOf(2), loaded.getLayoutBlocks().get(0).getPageNumber());
            assertNotNull(loaded.getLayoutBlocks().get(0).getBbox());
            assertEquals(1, loaded.getAssets().size());
            assertEquals("fig1.png", loaded.getAssets().get(0).getFileName());

            // 5. MinerU transient failure falls back to builtin WITHOUT poisoning MinerU cache
            Path pdf2 = ws.resolve("transient.pdf");
            Files.write(pdf2, "%PDF-1.4\n%transient\n%%EOF\n".getBytes(StandardCharsets.ISO_8859_1));
            service.configure(new DocumentParserMinerUClient.Config(
                    true,
                    DocumentParserMinerUClient.MODE_CLOUD,
                    base + "/api/v4",
                    base + "/broken",
                    null,
                    null,
                    Collections.<String, String>emptyMap(),
                    10L,
                    5000L
            ));
            Map<String, Object> fallback = service.parseDocument(pdf2);
            assertEquals("builtin", fallback.get("parser"));

            service.configure(new DocumentParserMinerUClient.Config(
                    true,
                    DocumentParserMinerUClient.MODE_CLOUD,
                    base + "/api/v4",
                    base + "/api/v1/agent",
                    null,
                    null,
                    Collections.<String, String>emptyMap(),
                    10L,
                    5000L
            ));
            Map<String, Object> recovered = service.parseDocument(pdf2);
            assertEquals("mineru", recovered.get("parser"));
            assertEquals("cloud-lite", recovered.get("parserEngine"));
            assertTrue(String.valueOf(recovered.get("markdown")).contains("Token-free cloud lite markdown."));
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void testSelfHostedMultipartFileParsePreservesLayoutBlocksAndAssets() throws Exception {
        final AtomicReference<String> contentTypeRef = new AtomicReference<String>();
        final String pngB64 = Base64.getEncoder().encodeToString(
                new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A});
        final String responseJson = "{\"results\":{\"report\":{\"md_content\":\"# Self-Hosted Report\\n\\nQuarterly metrics.\","
                + "\"content_list\":[{\"type\":\"text\",\"text\":\"Quarterly metrics.\",\"page_idx\":0,\"bbox\":[50,100,950,300]}],"
                + "\"images\":{\"images/chart.png\":\"data:image/png;base64," + pngB64 + "\"}}}}";

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/file_parse", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                contentTypeRef.set(exchange.getRequestHeaders().getFirst("Content-Type"));
                writeResponse(exchange, 200, "application/json", responseJson.getBytes(StandardCharsets.UTF_8));
            }
        });
        server.start();

        Path ws = tempFolder.newFolder("ws-mineru-self").toPath();
        try {
            DocumentParserService service = new DocumentParserService(ws);
            service.configure(true, "http://127.0.0.1:" + server.getAddress().getPort() + "/file_parse", null);
            assertEquals("self-hosted", service.getEffectiveMinerUStatus().getEffectiveMode());

            Path pdf = ws.resolve("report.pdf");
            Files.write(pdf, "%PDF-1.4\n%%EOF\n".getBytes(StandardCharsets.ISO_8859_1));

            DocumentParserLoaderAdapter adapter = new DocumentParserLoaderAdapter(service);
            LoadedDocument loaded = adapter.load(IngestionSource.file(pdf.toFile()));
            assertNotNull(contentTypeRef.get());
            assertTrue("Expected multipart upload to /file_parse", contentTypeRef.get().contains("multipart/form-data"));
            assertEquals("mineru", loaded.getMetadata().get("parser"));
            assertEquals("self-hosted", loaded.getMetadata().get("parserEngine"));
            assertTrue(loaded.getContent().contains("Quarterly metrics."));
            assertEquals(1, loaded.getLayoutBlocks().size());
            assertEquals(Integer.valueOf(1), loaded.getLayoutBlocks().get(0).getPageNumber());
            assertNotNull(loaded.getLayoutBlocks().get(0).getBbox());
            assertEquals(1, loaded.getAssets().size());
            assertEquals("chart.png", loaded.getAssets().get(0).getFileName());

            // Legacy Office formats are recognized by both DocumentParserService and DocumentParserLoaderAdapter
            assertTrue(DocumentParserService.isDocumentExtension("doc"));
            assertTrue(DocumentParserService.isDocumentExtension("ppt"));
            assertTrue(DocumentParserService.isDocumentExtension("xls"));
            assertTrue(DocumentParserLoaderAdapter.isSupportedExtension("doc"));
            assertTrue(DocumentParserLoaderAdapter.isSupportedExtension("ppt"));
            assertTrue(DocumentParserLoaderAdapter.isSupportedExtension("xls"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void testStructuredMinerUFailureViaLoaderAdapterDoesNotRetryTwice() throws Exception {
        final AtomicInteger failingSelfHostedHits = new AtomicInteger(0);
        final AtomicInteger failingV4Hits = new AtomicInteger(0);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        final String base = "http://127.0.0.1:" + server.getAddress().getPort();
        server.createContext("/file_parse", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                failingSelfHostedHits.incrementAndGet();
                writeResponse(exchange, 500, "application/json", "{\"error\":\"down\"}".getBytes(StandardCharsets.UTF_8));
            }
        });
        server.createContext("/api/v4/file-urls/batch", new HttpHandler() {
            @Override
            public void handle(HttpExchange exchange) throws IOException {
                failingV4Hits.incrementAndGet();
                writeResponse(exchange, 500, "application/json", "{\"code\":-1}".getBytes(StandardCharsets.UTF_8));
            }
        });
        server.start();

        Path ws = tempFolder.newFolder("ws-mineru-single-attempt").toPath();
        try {
            Path pdf = ws.resolve("broken.pdf");
            Files.write(pdf, "%PDF-1.4\n%%EOF\n".getBytes(StandardCharsets.ISO_8859_1));

            DocumentParserService service = new DocumentParserService(ws);
            DocumentParserLoaderAdapter adapter = new DocumentParserLoaderAdapter(service);

            // 1. Failing self-hosted endpoint hits server EXACTLY once then falls back to builtin
            service.configure(true, base + "/file_parse", null);
            LoadedDocument selfFallback = adapter.load(IngestionSource.builder()
                    .file(pdf.toFile())
                    .name("Display Title Without Extension")
                    .build());
            assertEquals("Failing self-hosted load must hit MinerU exactly once", 1, failingSelfHostedHits.get());
            assertEquals("builtin", selfFallback.getMetadata().get("parser"));
            assertEquals("builtin", selfFallback.getMetadata().get("parserEngine"));
            assertEquals("pdf", selfFallback.getMetadata().get("extension"));

            // 2. Failing cloud-v4 endpoint hits server EXACTLY once then falls back to builtin
            service.configure(new DocumentParserMinerUClient.Config(
                    true,
                    DocumentParserMinerUClient.MODE_CLOUD,
                    base + "/api/v4",
                    base + "/api/v1/agent",
                    null,
                    "v4-key",
                    Collections.<String, String>emptyMap(),
                    10L,
                    5000L
            ));
            LoadedDocument v4Fallback = adapter.load(IngestionSource.file(pdf.toFile()));
            assertEquals("Failing cloud-v4 load must hit MinerU exactly once", 1, failingV4Hits.get());
            assertEquals("builtin", v4Fallback.getMetadata().get("parser"));
            assertEquals("builtin", v4Fallback.getMetadata().get("parserEngine"));
        } finally {
            server.stop(0);
        }
    }

    private static void writeResponse(HttpExchange exchange, int status, String contentType, byte[] body) throws IOException {
        try (InputStream is = exchange.getRequestBody()) {
            byte[] buf = new byte[1024];
            while (is.read(buf) != -1) {
                // drain
            }
        }
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(body);
        }
    }

    private static byte[] buildMinerUZip(String markdown, String contentListJson, String imagePath, byte[] imageBytes) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(baos)) {
            zos.putNextEntry(new ZipEntry("full.md"));
            zos.write(markdown.getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
            if (contentListJson != null) {
                zos.putNextEntry(new ZipEntry("content_list.json"));
                zos.write(contentListJson.getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
            if (imagePath != null && imageBytes != null) {
                zos.putNextEntry(new ZipEntry(imagePath));
                zos.write(imageBytes);
                zos.closeEntry();
            }
        }
        return baos.toByteArray();
    }

    private static String httpPost(String url, String token, String jsonBody) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setRequestProperty("Authorization", "Bearer " + token);
        conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        try (OutputStream os = conn.getOutputStream()) {
            os.write(jsonBody.getBytes(StandardCharsets.UTF_8));
        }
        assertEquals(200, conn.getResponseCode());
        try (InputStream is = conn.getInputStream()) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) >= 0) {
                baos.write(buf, 0, n);
            }
            return new String(baos.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            conn.disconnect();
        }
    }
}

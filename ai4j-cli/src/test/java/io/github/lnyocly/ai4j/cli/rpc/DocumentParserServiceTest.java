package io.github.lnyocly.ai4j.cli.rpc;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import io.github.lnyocly.ai4j.cli.ApprovalMode;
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
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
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

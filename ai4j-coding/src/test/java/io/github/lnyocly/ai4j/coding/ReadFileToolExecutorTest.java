package io.github.lnyocly.ai4j.coding;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.coding.tool.CodingToolNames;
import io.github.lnyocly.ai4j.coding.tool.ReadFileToolExecutor;
import io.github.lnyocly.ai4j.coding.workspace.LocalWorkspaceFileService;
import io.github.lnyocly.ai4j.coding.workspace.WorkspaceBinaryFileHandler;
import io.github.lnyocly.ai4j.coding.workspace.WorkspaceContext;
import io.github.lnyocly.ai4j.coding.workspace.WorkspaceFileReadResult;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class ReadFileToolExecutorTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void shouldReadFileInsideWorkspace() throws Exception {
        Path workspaceRoot = temporaryFolder.newFolder("workspace-read").toPath();
        Files.write(workspaceRoot.resolve("demo.txt"), "alpha\nbeta".getBytes(StandardCharsets.UTF_8));

        ReadFileToolExecutor executor = new ReadFileToolExecutor(
                new LocalWorkspaceFileService(WorkspaceContext.builder().rootPath(workspaceRoot.toString()).build()),
                CodingAgentOptions.builder().build()
        );

        String raw = executor.execute(AgentToolCall.builder()
                .name(CodingToolNames.READ_FILE)
                .arguments("{\"path\":\"demo.txt\"}")
                .build());

        ObjectNode result = CodingJson.parseObject(raw);
        assertEquals("demo.txt", CodingJson.getString(result, "path"));
        assertEquals("alpha\nbeta", CodingJson.getString(result, "content"));
        assertFalse(CodingJson.getBooleanValue(result, "truncated"));
        assertFalse(CodingJson.getBooleanValue(result, "binary"));
        assertEquals("text", CodingJson.getString(result, "kind"));
    }

    @Test(expected = IllegalArgumentException.class)
    public void shouldRejectPathOutsideWorkspace() throws Exception {
        Path workspaceRoot = temporaryFolder.newFolder("workspace-read-escape").toPath();
        ReadFileToolExecutor executor = new ReadFileToolExecutor(
                new LocalWorkspaceFileService(WorkspaceContext.builder().rootPath(workspaceRoot.toString()).build()),
                CodingAgentOptions.builder().build()
        );

        executor.execute(AgentToolCall.builder()
                .name(CodingToolNames.READ_FILE)
                .arguments("{\"path\":\"../escape.txt\"}")
                .build());
    }

    @Test
    public void shouldReturnStructuredMetadataForImagesDocumentsAudioVideoAndGenericBinaries() throws Exception {
        Path workspaceRoot = temporaryFolder.newFolder("workspace-read-media").toPath();
        byte[] pngBytes = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, (byte) 0xFF, (byte) 0xFE, 0x00, 0x01};
        byte[] pdfBytes = new byte[]{0x25, 0x50, 0x44, 0x46, 0x2D, 0x31, 0x2E, 0x37, 0x0A, (byte) 0xFF, 0x00};
        byte[] mp3Bytes = new byte[]{0x49, 0x44, 0x33, 0x03, 0x00, (byte) 0xFF, (byte) 0xFB, 0x00};
        byte[] mp4Bytes = new byte[]{0x00, 0x00, 0x00, 0x18, 0x66, 0x74, 0x79, 0x70, 0x69, 0x73, 0x6F, 0x6D};
        byte[] rawBinaryNoExt = new byte[]{(byte) 0x80, (byte) 0xFF, (byte) 0xFE, (byte) 0xC0, (byte) 0xAF};
        byte[] nulBinaryNoExt = new byte[]{0x41, 0x42, 0x00, 0x43, 0x44};

        Files.write(workspaceRoot.resolve("diagram.png"), pngBytes);
        Files.write(workspaceRoot.resolve("spec.pdf"), pdfBytes);
        Files.write(workspaceRoot.resolve("report.docx"), new byte[]{0x50, 0x4B, 0x03, 0x04, 0x00});
        Files.write(workspaceRoot.resolve("clip.mp3"), mp3Bytes);
        Files.write(workspaceRoot.resolve("demo.mp4"), mp4Bytes);
        Files.write(workspaceRoot.resolve("mystery-png"), pngBytes);
        Files.write(workspaceRoot.resolve("invalid-utf8-blob"), rawBinaryNoExt);
        Files.write(workspaceRoot.resolve("nul-blob"), nulBinaryNoExt);

        ReadFileToolExecutor executor = new ReadFileToolExecutor(
                new LocalWorkspaceFileService(WorkspaceContext.builder().rootPath(workspaceRoot.toString()).build()),
                CodingAgentOptions.builder().build()
        );

        ObjectNode png = readJson(executor, "diagram.png");
        assertTrue(CodingJson.getBooleanValue(png, "binary"));
        assertEquals("image", CodingJson.getString(png, "kind"));
        assertEquals("image/png", CodingJson.getString(png, "mimeType"));
        assertEquals(pngBytes.length, CodingJson.getLongValue(png, "sizeBytes"));
        assertNotNull(CodingJson.getString(png, "note"));

        ObjectNode pdf = readJson(executor, "spec.pdf");
        assertTrue(CodingJson.getBooleanValue(pdf, "binary"));
        assertEquals("document", CodingJson.getString(pdf, "kind"));
        assertEquals("application/pdf", CodingJson.getString(pdf, "mimeType"));

        ObjectNode docx = readJson(executor, "report.docx");
        assertTrue(CodingJson.getBooleanValue(docx, "binary"));
        assertEquals("document", CodingJson.getString(docx, "kind"));
        assertTrue(CodingJson.getString(docx, "mimeType").contains("wordprocessingml"));

        ObjectNode mp3 = readJson(executor, "clip.mp3");
        assertTrue(CodingJson.getBooleanValue(mp3, "binary"));
        assertEquals("audio", CodingJson.getString(mp3, "kind"));
        assertEquals("audio/mpeg", CodingJson.getString(mp3, "mimeType"));

        ObjectNode mp4 = readJson(executor, "demo.mp4");
        assertTrue(CodingJson.getBooleanValue(mp4, "binary"));
        assertEquals("video", CodingJson.getString(mp4, "kind"));
        assertEquals("video/mp4", CodingJson.getString(mp4, "mimeType"));

        ObjectNode sniffedPng = readJson(executor, "mystery-png");
        assertTrue(CodingJson.getBooleanValue(sniffedPng, "binary"));
        assertEquals("image", CodingJson.getString(sniffedPng, "kind"));
        assertEquals("image/png", CodingJson.getString(sniffedPng, "mimeType"));

        ObjectNode invalidUtf8 = readJson(executor, "invalid-utf8-blob");
        assertTrue(CodingJson.getBooleanValue(invalidUtf8, "binary"));
        assertEquals("binary", CodingJson.getString(invalidUtf8, "kind"));
        assertEquals("application/octet-stream", CodingJson.getString(invalidUtf8, "mimeType"));

        ObjectNode nulBlob = readJson(executor, "nul-blob");
        assertTrue(CodingJson.getBooleanValue(nulBlob, "binary"));
        assertEquals("binary", CodingJson.getString(nulBlob, "kind"));
    }

    @Test
    public void shouldInvokeRegisteredBinaryFileHandlerAndFallBackWhenHandlerReturnsNull() throws Exception {
        Path workspaceRoot = temporaryFolder.newFolder("workspace-read-handler").toPath();
        Files.write(workspaceRoot.resolve("chart.png"), new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A});
        Files.write(workspaceRoot.resolve("notes.pdf"), "%PDF-1.4\n".getBytes(StandardCharsets.US_ASCII));

        final AtomicInteger invocations = new AtomicInteger();
        WorkspaceBinaryFileHandler handler = new WorkspaceBinaryFileHandler() {
            @Override
            public WorkspaceFileReadResult handle(Path file,
                                                  String relativePath,
                                                  String kind,
                                                  String mimeType,
                                                  long sizeBytes,
                                                  Integer startLine,
                                                  Integer endLine,
                                                  Integer maxChars) {
                invocations.incrementAndGet();
                if ("image".equals(kind)) {
                    return WorkspaceFileReadResult.builder()
                            .path(relativePath)
                            .content("CUSTOM-VISION-SUMMARY:" + mimeType)
                            .kind(kind)
                            .mimeType(mimeType)
                            .sizeBytes(Long.valueOf(sizeBytes))
                            .binary(true)
                            .build();
                }
                return null;
            }
        };

        ReadFileToolExecutor executor = new ReadFileToolExecutor(
                new LocalWorkspaceFileService(WorkspaceContext.builder().rootPath(workspaceRoot.toString()).build()),
                CodingAgentOptions.builder().build(),
                handler
        );

        ObjectNode imageResult = readJson(executor, "chart.png");
        assertEquals("CUSTOM-VISION-SUMMARY:image/png", CodingJson.getString(imageResult, "content"));
        assertEquals("image", CodingJson.getString(imageResult, "kind"));

        ObjectNode pdfFallback = readJson(executor, "notes.pdf");
        assertEquals("document", CodingJson.getString(pdfFallback, "kind"));
        assertEquals("application/pdf", CodingJson.getString(pdfFallback, "mimeType"));
        assertNotNull(CodingJson.getString(pdfFallback, "note"));
        assertEquals(2, invocations.get());
    }

    private static ObjectNode readJson(ReadFileToolExecutor executor, String path) throws Exception {
        String raw = executor.execute(AgentToolCall.builder()
                .name(CodingToolNames.READ_FILE)
                .arguments("{\"path\":\"" + path + "\"}")
                .build());
        return CodingJson.parseObject(raw);
    }
}

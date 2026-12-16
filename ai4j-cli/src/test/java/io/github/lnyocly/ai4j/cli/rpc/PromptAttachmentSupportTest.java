package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class PromptAttachmentSupportTest {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void resolveProfileNameNeverOverwritesSameWebsiteMultiKeyConnections() {
        Set<String> existing = new LinkedHashSet<String>();

        String first = PromptAttachmentSupport.resolveProfileName(
                null, "openai", "https://sub2api.example.com/v1", true, existing);
        assertEquals("sub2api", first);
        existing.add(first);

        String second = PromptAttachmentSupport.resolveProfileName(
                null, "openai", "https://sub2api.example.com/v1", true, existing);
        assertEquals("sub2api-2", second);
        existing.add(second);

        String third = PromptAttachmentSupport.resolveProfileName(
                "sub2api", "openai", "https://sub2api.example.com/v1", true, existing);
        assertEquals("sub2api-3", third);

        // Editing an existing profile keeps exact name when createNew=false
        String edited = PromptAttachmentSupport.resolveProfileName(
                "sub2api", "openai", "https://sub2api.example.com/v1", false, existing);
        assertEquals("sub2api", edited);
    }

    @Test
    public void extractVisionImagePartsSupportsInlineDataUrlAndLocalUploadedImageFallback() throws Exception {
        Path ws = tempFolder.newFolder("vision-ws").toPath();
        Path attachDir = ws.resolve(".ai4j").resolve("attachments");
        Files.createDirectories(attachDir);
        Path imgFile = attachDir.resolve("screenshot.png");
        byte[] pngHeader = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};
        Files.write(imgFile, pngHeader);

        Map<String, Object> inlineImg = new LinkedHashMap<String, Object>();
        inlineImg.put("type", "IMAGE");
        inlineImg.put("name", "inline.png");
        inlineImg.put("mimeType", "image/png");
        inlineImg.put("url", "data:image/png;base64,iVBORw0KGgo=");

        Map<String, Object> uploadedImg = new LinkedHashMap<String, Object>();
        uploadedImg.put("type", "IMAGE");
        uploadedImg.put("name", "screenshot.png");
        uploadedImg.put("mimeType", "image/png");
        uploadedImg.put("path", ".ai4j/attachments/screenshot.png");
        uploadedImg.put("url", "/files/raw?path=.ai4j%2Fattachments%2Fscreenshot.png");

        List<Map<String, Object>> parts = PromptAttachmentSupport.extractVisionImageParts(
                ws, Arrays.asList(inlineImg, uploadedImg));

        assertEquals(2, parts.size());
        assertEquals("input_image", parts.get(0).get("type"));
        assertEquals("data:image/png;base64,iVBORw0KGgo=", parts.get(0).get("image_url"));
        assertEquals("input_image", parts.get(1).get("type"));
        assertTrue(String.valueOf(parts.get(1).get("image_url")).startsWith("data:image/png;base64,"));
    }

    @Test
    public void attachmentOnlyPromptProvidesFallbackInstructionAndTitleHint() {
        ObjectNode params = CliJson.newObject();
        ArrayNode arr = params.putArray("attachments");
        ObjectNode att = arr.addObject();
        att.put("type", "IMAGE");
        att.put("name", "error-dialog.png");
        att.put("mimeType", "image/png");
        att.put("url", "data:image/png;base64,iVBORw0KGgo=");

        List<Map<String, Object>> parsed = PromptAttachmentSupport.parsePromptAttachments(params);
        assertEquals(1, parsed.size());
        assertTrue(PromptAttachmentSupport.buildAttachmentOnlyModelPrompt(parsed).contains("image"));
        assertEquals("error-dialog.png", PromptAttachmentSupport.resolveAttachmentTitleHint(parsed));

        Map<String, Object> doc = new LinkedHashMap<String, Object>();
        doc.put("type", "DOCUMENT");
        doc.put("name", "spec.pdf");
        doc.put("mimeType", "application/pdf");
        assertTrue(PromptAttachmentSupport.buildAttachmentOnlyModelPrompt(Collections.singletonList(doc)).contains("file"));
        assertFalse(PromptAttachmentSupport.buildAttachmentOnlyModelPrompt(Collections.<Map<String, Object>>emptyList()).length() > 0);
    }

    @Test
    public void materializeRejectsPathTraversalAndPersistsValidBase64Image() throws Exception {
        Path ws = tempFolder.newFolder("mat-ws").toPath();
        Map<String, Object> img = new LinkedHashMap<String, Object>();
        img.put("type", "IMAGE");
        img.put("name", "../escape.png");
        img.put("mimeType", "image/png");
        img.put("url", "data:image/png;base64," + java.util.Base64.getEncoder().encodeToString("pngdata".getBytes(StandardCharsets.UTF_8)));

        String formatted = PromptAttachmentSupport.materializeAndFormatAttachments(ws, Collections.singletonList(img));
        assertTrue(formatted.contains("<attachments>"));
        assertTrue(formatted.contains("localPath="));
        assertTrue(String.valueOf(img.get("savedPath")).startsWith(ws.resolve(".ai4j").resolve("attachments").toAbsolutePath().normalize().toString()));
    }
}

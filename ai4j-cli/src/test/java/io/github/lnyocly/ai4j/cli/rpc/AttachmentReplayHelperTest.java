package io.github.lnyocly.ai4j.cli.rpc;

import org.junit.Test;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class AttachmentReplayHelperTest {

    @Test
    public void shouldStripLegacyAttachmentsMarkupAndRecoverLocalPath() {
        String legacy = "<attachments>\n"
                + "- [IMAGE] name=image.png mimeType=image/png localPath=/Users/dev/app/.ai4j/attachments/1796435238116-image.png\n"
                + "</attachments>\n"
                + "这种情况是什么原因导致的呢？";

        AttachmentReplayHelper.ParsedUserMessage parsed =
                AttachmentReplayHelper.extractFromEventPayload(legacy, null);

        assertEquals("这种情况是什么原因导致的呢？", parsed.cleanText);
        assertEquals(1, parsed.attachments.size());
        Map<String, Object> att = parsed.attachments.get(0);
        assertEquals("IMAGE", att.get("type"));
        assertEquals("image.png", att.get("name"));
        assertEquals("image/png", att.get("mimeType"));
        assertEquals("/Users/dev/app/.ai4j/attachments/1796435238116-image.png", att.get("savedPath"));

        List<Map<String, Object>> blocks = AttachmentReplayHelper.buildUserReplayBlocks(parsed);
        assertEquals(2, blocks.size());
        assertEquals("TEXT", blocks.get(0).get("type"));
        assertEquals("IMAGE", blocks.get(1).get("type"));
    }

    @Test
    public void shouldSanitizeDataUrlsWhenPersistingStructuredAttachments() {
        Map<String, Object> raw = new LinkedHashMap<String, Object>();
        raw.put("type", "image");
        raw.put("name", "shot.png");
        raw.put("mimeType", "image/png");
        raw.put("savedPath", "/tmp/.ai4j/attachments/shot.png");
        raw.put("url", "data:image/png;base64,AAAA...");

        List<Map<String, Object>> sanitized =
                AttachmentReplayHelper.sanitizeListForPersistence(Collections.singletonList(raw));
        assertEquals(1, sanitized.size());
        assertEquals("IMAGE", sanitized.get(0).get("type"));
        assertEquals("/tmp/.ai4j/attachments/shot.png", sanitized.get(0).get("savedPath"));
        assertFalse(sanitized.get(0).containsKey("url"));

        AttachmentReplayHelper.ParsedUserMessage replayed =
                AttachmentReplayHelper.extractFromEventPayload("看看这张图", sanitized);
        assertEquals("看看这张图", replayed.cleanText);
        assertEquals(1, replayed.attachments.size());
        assertTrue("/tmp/.ai4j/attachments/shot.png".equals(replayed.attachments.get(0).get("path")));
    }
}

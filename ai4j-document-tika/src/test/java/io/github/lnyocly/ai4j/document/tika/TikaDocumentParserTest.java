package io.github.lnyocly.ai4j.document.tika;

import org.junit.Assert;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

public class TikaDocumentParserTest {

    @Test
    public void shouldParseDocumentLargerThan100KbWithoutTruncation() throws Exception {
        StringBuilder largeText = new StringBuilder(160000);
        for (int i = 0; i < 4000; i++) {
            largeText.append("Line ").append(i).append(": AI4J Tika unlimited parser check payload.\n");
        }
        String expectedTail = "FINAL_SENTINEL_MARKER_BEYOND_100KB";
        largeText.append(expectedTail);
        Assert.assertTrue("Input must exceed Tika's historical 100KB default cap", largeText.length() > 150000);

        TikaDocumentParser parser = new TikaDocumentParser();
        Assert.assertEquals(TikaDocumentParser.DEFAULT_WRITE_LIMIT, parser.getWriteLimit());

        byte[] bytes = largeText.toString().getBytes(StandardCharsets.UTF_8);
        String parsed = parser.parse(new ByteArrayInputStream(bytes), "large-manual.txt");
        Assert.assertNotNull(parsed);
        Assert.assertTrue("Parsed text length must exceed 150KB, actual=" + parsed.length(), parsed.length() > 150000);
        Assert.assertTrue("Tail marker beyond 100KB must be preserved", parsed.contains(expectedTail));
    }

    @Test
    public void shouldHonorExplicitWriteLimitWhenConfigured() {
        TikaDocumentParser limited = new TikaDocumentParser(32);
        Assert.assertEquals(32, limited.getWriteLimit());
        byte[] bytes = "01234567890123456789012345678901234567890123456789".getBytes(StandardCharsets.UTF_8);
        try {
            limited.parse(new ByteArrayInputStream(bytes), "short.txt");
            Assert.fail("Expected IOException when explicit writeLimit is exceeded");
        } catch (IOException expected) {
            Assert.assertNotNull(expected.getMessage());
        }
    }
}

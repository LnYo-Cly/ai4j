package io.github.lnyocly.ai4j.tui.ui.widgets;

import org.junit.Assert;
import org.junit.Test;

import java.util.Arrays;
import java.util.List;

public class TuiBrandMarkTest {

    @Test
    public void renderMarkLines_supportsPlainAndDualToneAnsi() {
        List<String> plain = TuiBrandMark.renderMarkLines("#161821", false);
        Assert.assertEquals(TuiBrandMark.HEIGHT, plain.size());
        for (String line : plain) {
            Assert.assertEquals(TuiBrandMark.WIDTH, line.length());
            Assert.assertFalse(line.contains("\u001b"));
        }
        Assert.assertTrue(plain.get(1).contains("\u28ff"));

        List<String> colored = TuiBrandMark.renderMarkLines("#161821", true);
        Assert.assertEquals(TuiBrandMark.HEIGHT, colored.size());
        String joined = String.join("\n", colored);
        Assert.assertTrue(joined.contains("38;2;155;148;242"));
        Assert.assertTrue(joined.contains("38;2;245;162;133"));
        Assert.assertTrue(joined.contains("48;2;22;24;33"));
    }

    @Test
    public void composeWithInfo_placesSideBySideOnWideAndStacksOnNarrow() {
        List<String> info = Arrays.asList("AI4J Coding Workspace", "Ready");
        List<String> wide = TuiBrandMark.composeWithInfo(80, info, "#161821", false);
        Assert.assertEquals(TuiBrandMark.HEIGHT, wide.size());
        Assert.assertTrue(String.join("\n", wide).contains("AI4J Coding Workspace"));

        List<String> narrow = TuiBrandMark.composeWithInfo(40, info, "#161821", false);
        Assert.assertEquals(2, narrow.size());
        Assert.assertEquals("AI4J Coding Workspace", narrow.get(0));
    }
}

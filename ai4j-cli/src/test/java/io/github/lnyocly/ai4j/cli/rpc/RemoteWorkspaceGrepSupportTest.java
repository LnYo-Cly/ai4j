package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;
import org.junit.Assert;
import org.junit.Test;

public class RemoteWorkspaceGrepSupportTest {

    @Test
    public void buildScriptPassesFilenameFlagForGrepLiteralQuotesTildeAndSplitsGlobs() {
        String script = RemoteWorkspaceGrepSupport.buildRemoteGrepScript(
                "/srv/repo/src/Main.java",
                "~/.ai4j/config",
                "*.{java,kt}, !*Test.java",
                "~custom",
                "content",
                true,
                true,
                50
        );

        // 1. POSIX grep fallback includes -H so single-file searches emit file:line:content
        Assert.assertTrue("grep fallback must pass -H", script.contains("grep -rnH -i -F"));
        // 2. Pattern/type/glob use literal single-quoting (never expanding ~ to $HOME)
        Assert.assertTrue("pattern must stay literal '~/.ai4j/config'", script.contains("-- '~/.ai4j/config'"));
        Assert.assertFalse("pattern must not expand $HOME", script.contains("$HOME/.ai4j"));
        Assert.assertTrue("type must stay literal", script.contains("-t '~custom'"));
        // 3. Comma-separated globs are split preserving brace groups, with negated globs mapped to --exclude=
        Assert.assertTrue("rg positive glob split", script.contains("-g '*.{java,kt}'"));
        Assert.assertTrue("rg negated glob split", script.contains("-g '!*Test.java'"));
        Assert.assertTrue("grep positive --include=", script.contains("--include='*.{java,kt}'"));
        Assert.assertTrue("grep negated --exclude=", script.contains("--exclude='*Test.java'"));
        Assert.assertFalse("grep must not pass !*Test.java to --include=", script.contains("--include='!*Test.java'"));
    }

    @Test
    public void parseOutputHandlesSingleFileWithFilenamePrefixAndCountAndFilesModes() {
        String contentRaw = "__AI4J_ENG__ssh-grep\n/srv/repo/src/Main.java:12:String path = \"~/.ai4j/bin\";\n";
        ObjectNode contentJson = CliJson.parseObject(RemoteWorkspaceGrepSupport.parseRemoteGrepOutput(
                contentRaw, "~/.ai4j", "src/Main.java", "/srv/repo", "content", 100));
        Assert.assertEquals("ssh-grep", contentJson.path("engine").asText());
        Assert.assertEquals(1, contentJson.path("totalMatches").asInt());
        Assert.assertEquals(1, contentJson.path("filesMatched").asInt());
        JsonNode row = contentJson.path("matches").get(0);
        Assert.assertEquals("src/Main.java", row.path("file").asText());
        Assert.assertEquals(12, row.path("line").asInt());
        Assert.assertTrue(row.path("content").asText().contains("~/.ai4j/bin"));

        String countRaw = "__AI4J_ENG__ssh-ripgrep\n/srv/repo/src/Main.java:3\n";
        ObjectNode countJson = CliJson.parseObject(RemoteWorkspaceGrepSupport.parseRemoteGrepOutput(
                countRaw, "Main", ".", "/srv/repo", "count", 100));
        Assert.assertEquals("ssh-ripgrep", countJson.path("engine").asText());
        Assert.assertEquals(3, countJson.path("totalMatches").asInt());
        Assert.assertEquals("src/Main.java", countJson.path("matches").get(0).path("file").asText());
        Assert.assertEquals(3, countJson.path("matches").get(0).path("count").asInt());

        String filesRaw = "__AI4J_ENG__ssh-ripgrep\n/srv/repo/a.java\n/srv/repo/b.java\n";
        ObjectNode filesJson = CliJson.parseObject(RemoteWorkspaceGrepSupport.parseRemoteGrepOutput(
                filesRaw, "foo", ".", "/srv/repo", "files_with_matches", 1));
        Assert.assertTrue(filesJson.path("truncated").asBoolean());
        Assert.assertEquals(1, filesJson.path("files").size());
        Assert.assertEquals("a.java", filesJson.path("files").get(0).asText());
    }

    @Test
    public void shellSingleQuoteEscapesEmbeddedSingleQuotes() {
        Assert.assertEquals("'foo'\"'\"'bar'", RemoteWorkspaceGrepSupport.shellSingleQuote("foo'bar"));
        Assert.assertEquals("'~'", RemoteWorkspaceGrepSupport.shellSingleQuote("~"));
    }
}

package io.github.lnyocly.ai4j.tool;

import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

public class RipgrepSearchEngineTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void shouldResolveBinaryByPriorityOrder() throws Exception {
        Path root = temporaryFolder.newFolder("rg-resolver").toPath();
        boolean windows = RipgrepBinaryResolver.isWindows();
        String binName = windows ? "rg.exe" : "rg";

        Path ai4jHome = root.resolve(".ai4j");
        Path bundledBin = ai4jHome.resolve("bin").resolve(binName);
        Files.createDirectories(bundledBin.getParent());
        Files.write(bundledBin, "stub".getBytes(StandardCharsets.UTF_8));
        bundledBin.toFile().setExecutable(true);

        Path envBin = root.resolve("env-dir").resolve(binName);
        Files.createDirectories(envBin.getParent());
        Files.write(envBin, "stub".getBytes(StandardCharsets.UTF_8));
        envBin.toFile().setExecutable(true);

        Path propBin = root.resolve("prop-dir").resolve(binName);
        Files.createDirectories(propBin.getParent());
        Files.write(propBin, "stub".getBytes(StandardCharsets.UTF_8));
        propBin.toFile().setExecutable(true);

        Path pathDir = root.resolve("sys-path");
        Path pathBin = pathDir.resolve(binName);
        Files.createDirectories(pathDir);
        Files.write(pathBin, "stub".getBytes(StandardCharsets.UTF_8));
        pathBin.toFile().setExecutable(true);

        Map<String, String> env = new HashMap<String, String>();
        env.put("PATH", pathDir.toString());
        Properties props = new Properties();

        // 1. Property beats env, bundled, and PATH
        props.setProperty(RipgrepBinaryResolver.PROP_RG_PATH, propBin.toString());
        env.put(RipgrepBinaryResolver.ENV_RG_PATH, envBin.toString());
        RipgrepBinaryResolver.Resolution r1 = RipgrepBinaryResolver.resolve(null, env, props, ai4jHome);
        Assert.assertTrue(r1.isAvailable());
        Assert.assertEquals("property", r1.getSource());
        Assert.assertEquals(propBin.toAbsolutePath().normalize(), r1.getBinaryPath());

        // 2. Env beats bundled and PATH
        props.clear();
        RipgrepBinaryResolver.Resolution r2 = RipgrepBinaryResolver.resolve(null, env, props, ai4jHome);
        Assert.assertEquals("env", r2.getSource());
        Assert.assertEquals(envBin.toAbsolutePath().normalize(), r2.getBinaryPath());

        // 3. Bundled ~/.ai4j/bin beats PATH
        env.remove(RipgrepBinaryResolver.ENV_RG_PATH);
        RipgrepBinaryResolver.Resolution r3 = RipgrepBinaryResolver.resolve(null, env, props, ai4jHome);
        Assert.assertEquals("bundled", r3.getSource());
        Assert.assertEquals(bundledBin.toAbsolutePath().normalize(), r3.getBinaryPath());

        // 4. PATH fallback when bundled absent
        Files.delete(bundledBin);
        RipgrepBinaryResolver.Resolution r4 = RipgrepBinaryResolver.resolve(null, env, props, ai4jHome);
        Assert.assertEquals("path", r4.getSource());
        Assert.assertEquals(pathBin.toAbsolutePath().normalize(), r4.getBinaryPath());

        // 5. Missing everywhere
        env.put("PATH", root.resolve("empty-path").toString());
        RipgrepBinaryResolver.Resolution r5 = RipgrepBinaryResolver.resolve(null, env, props, ai4jHome);
        Assert.assertFalse(r5.isAvailable());
        Assert.assertEquals("none", r5.getSource());
    }

    @Test
    public void shouldSupportGitIgnoreBinarySkipContextOutputModesFixedStringsAndTruncationInJavaFallback() throws Exception {
        Path ws = temporaryFolder.newFolder("rg-fallback").toPath();
        Files.write(ws.resolve(".gitignore"), ("ignored_dir/\n*.log\n!keep.log\n").getBytes(StandardCharsets.UTF_8));
        Files.createDirectories(ws.resolve("src"));
        Files.createDirectories(ws.resolve("ignored_dir"));

        Files.write(ws.resolve("src/App.java"), (
                "line1 header\n"
                        + "line2 List<String> items = foo(bar);\n"
                        + "line3 footer\n"
                        + "line4 List<String> second = foo(bar);\n"
                        + "line5 end\n"
        ).getBytes(StandardCharsets.UTF_8));
        Files.write(ws.resolve("src/notes.md"), "alpha\nbeta\ngamma\n".getBytes(StandardCharsets.UTF_8));
        Files.write(ws.resolve("ignored_dir/secret.java"), "List<String> hidden = foo(bar);\n".getBytes(StandardCharsets.UTF_8));
        Files.write(ws.resolve("debug.log"), "List<String> ignoredLog = foo(bar);\n".getBytes(StandardCharsets.UTF_8));
        Files.write(ws.resolve("keep.log"), "List<String> keptLog = foo(bar);\n".getBytes(StandardCharsets.UTF_8));

        // Binary file containing null byte AND matching ASCII text
        byte[] binaryBytes = new byte[]{'L', 'i', 's', 't', '<', 'S', 't', 'r', 'i', 'n', 'g', '>', 0, 1, 2, 3};
        Files.write(ws.resolve("src/blob.bin"), binaryBytes);

        // Very long minified line
        StringBuilder hugeLine = new StringBuilder("LONGTOKEN ");
        for (int i = 0; i < 600; i++) {
            hugeLine.append('x');
        }
        Files.write(ws.resolve("src/minified.js"), hugeLine.toString().getBytes(StandardCharsets.UTF_8));

        // 1. Fixed strings + gitignore + binary skip + context lines
        RipgrepSearchEngine.GrepResult contentRes = RipgrepSearchEngine.grep(
                RipgrepSearchEngine.GrepRequest.builder()
                        .workspaceRoot(ws)
                        .searchBase(ws)
                        .pattern("List<String>")
                        .fixedStrings(true)
                        .beforeContext(1)
                        .afterContext(1)
                        .forceJavaFallback(true)
                        .build()
        );
        Assert.assertEquals(RipgrepSearchEngine.ENGINE_JAVA_FALLBACK, contentRes.getEngine());
        Assert.assertEquals(3, contentRes.getTotalMatches());
        Assert.assertEquals(2, contentRes.getFilesMatched());
        Assert.assertTrue(contentRes.getFiles().contains("src/App.java"));
        Assert.assertTrue(contentRes.getFiles().contains("keep.log"));
        Assert.assertFalse(contentRes.getFiles().contains("debug.log"));
        Assert.assertFalse(contentRes.getFiles().contains("ignored_dir/secret.java"));
        Assert.assertFalse(contentRes.getFiles().contains("src/blob.bin"));

        Map<String, Object> firstMatch = contentRes.getMatches().get(0);
        if ("src/App.java".equals(firstMatch.get("file"))) {
            @SuppressWarnings("unchecked")
            List<String> before = (List<String>) firstMatch.get("before");
            @SuppressWarnings("unchecked")
            List<String> after = (List<String>) firstMatch.get("after");
            Assert.assertEquals(Collections.singletonList("line1 header"), before);
            Assert.assertEquals(Collections.singletonList("line3 footer"), after);
        }

        // 2. outputMode = files_with_matches + type filter
        RipgrepSearchEngine.GrepResult filesRes = RipgrepSearchEngine.grep(
                RipgrepSearchEngine.GrepRequest.builder()
                        .workspaceRoot(ws)
                        .searchBase(ws)
                        .pattern("List<String>")
                        .fixedStrings(true)
                        .type("java")
                        .outputMode(RipgrepSearchEngine.OUTPUT_FILES_WITH_MATCHES)
                        .forceJavaFallback(true)
                        .build()
        );
        Assert.assertEquals(Collections.singletonList("src/App.java"), filesRes.getFiles());
        Assert.assertEquals(1, filesRes.getFilesMatched());

        // 3. outputMode = count
        RipgrepSearchEngine.GrepResult countRes = RipgrepSearchEngine.grep(
                RipgrepSearchEngine.GrepRequest.builder()
                        .workspaceRoot(ws)
                        .searchBase(ws)
                        .pattern("List<String>")
                        .fixedStrings(true)
                        .type("java")
                        .outputMode(RipgrepSearchEngine.OUTPUT_COUNT)
                        .forceJavaFallback(true)
                        .build()
        );
        Assert.assertEquals(1, countRes.getMatches().size());
        Assert.assertEquals("src/App.java", countRes.getMatches().get(0).get("file"));
        Assert.assertEquals(Integer.valueOf(2), countRes.getMatches().get(0).get("count"));

        // 4. Multiline search
        RipgrepSearchEngine.GrepResult multiRes = RipgrepSearchEngine.grep(
                RipgrepSearchEngine.GrepRequest.builder()
                        .workspaceRoot(ws)
                        .searchBase(ws)
                        .pattern("alpha\\nbeta")
                        .multiline(true)
                        .forceJavaFallback(true)
                        .build()
        );
        Assert.assertEquals(1, multiRes.getTotalMatches());
        Assert.assertEquals("src/notes.md", multiRes.getMatches().get(0).get("file"));

        // 5. Per-line truncation
        RipgrepSearchEngine.GrepResult truncLineRes = RipgrepSearchEngine.grep(
                RipgrepSearchEngine.GrepRequest.builder()
                        .workspaceRoot(ws)
                        .searchBase(ws)
                        .pattern("LONGTOKEN")
                        .maxLineLength(60)
                        .forceJavaFallback(true)
                        .build()
        );
        Assert.assertEquals(1, truncLineRes.getTotalMatches());
        String content = String.valueOf(truncLineRes.getMatches().get(0).get("content"));
        Assert.assertTrue(content.endsWith("..."));
        Assert.assertEquals(63, content.length());

        // 6. Negated glob filter (!*.log)
        RipgrepSearchEngine.GrepResult negGlobRes = RipgrepSearchEngine.grep(
                RipgrepSearchEngine.GrepRequest.builder()
                        .workspaceRoot(ws)
                        .searchBase(ws)
                        .pattern("List<String>")
                        .fixedStrings(true)
                        .glob("!*.log")
                        .forceJavaFallback(true)
                        .build()
        );
        Assert.assertEquals(1, negGlobRes.getFilesMatched());
        Assert.assertEquals("src/App.java", negGlobRes.getFiles().get(0));

        // 7. Glob respects .gitignore in Java fallback
        RipgrepSearchEngine.GlobResult globRes = RipgrepSearchEngine.glob(
                RipgrepSearchEngine.GlobRequest.builder()
                        .workspaceRoot(ws)
                        .searchBase(ws)
                        .pattern("**/*.java")
                        .forceJavaFallback(true)
                        .build()
        );
        Assert.assertEquals(Collections.singletonList("src/App.java"), globRes.getMatches());
    }

    @Test
    public void shouldParseNativeRipgrepJsonAndFilesOutputViaStubBinary() throws Exception {
        Path ws = temporaryFolder.newFolder("rg-native-stub").toPath();
        Files.createDirectories(ws.resolve("src"));
        Files.write(ws.resolve("src/Hello.java"), "before\nmatch\nafter\n".getBytes(StandardCharsets.UTF_8));

        boolean windows = RipgrepBinaryResolver.isWindows();
        Path stubBin = ws.resolve(windows ? "fake-rg.cmd" : "fake-rg.sh");
        if (windows) {
            Files.write(stubBin, (
                    "@echo off\r\n"
                            + "if \"%1\"==\"--files\" (\r\n"
                            + "  echo src\\Hello.java\r\n"
                            + "  exit /b 0\r\n"
                            + ")\r\n"
                            + "echo {\"type\":\"begin\",\"data\":{\"path\":{\"text\":\"src/Hello.java\"}}}\r\n"
                            + "echo {\"type\":\"context\",\"data\":{\"path\":{\"text\":\"src/Hello.java\"},\"lines\":{\"text\":\"before\\n\"},\"line_number\":1}}\r\n"
                            + "echo {\"type\":\"match\",\"data\":{\"path\":{\"text\":\"src/Hello.java\"},\"lines\":{\"text\":\"match\\n\"},\"line_number\":2}}\r\n"
                            + "echo {\"type\":\"context\",\"data\":{\"path\":{\"text\":\"src/Hello.java\"},\"lines\":{\"text\":\"after\\n\"},\"line_number\":3}}\r\n"
                            + "echo {\"type\":\"end\",\"data\":{\"path\":{\"text\":\"src/Hello.java\"}}}\r\n"
                            + "echo {\"type\":\"summary\",\"data\":{\"stats\":{\"searches\":4}}}\r\n"
            ).getBytes(StandardCharsets.UTF_8));
        } else {
            Files.write(stubBin, (
                    "#!/bin/sh\n"
                            + "if [ \"$1\" = \"--files\" ]; then\n"
                            + "  echo 'src/Hello.java'\n"
                            + "  exit 0\n"
                            + "fi\n"
                            + "printf '%s\\n' '{\"type\":\"begin\",\"data\":{\"path\":{\"text\":\"src/Hello.java\"}}}'\n"
                            + "printf '%s\\n' '{\"type\":\"context\",\"data\":{\"path\":{\"text\":\"src/Hello.java\"},\"lines\":{\"text\":\"before\\n\"},\"line_number\":1}}'\n"
                            + "printf '%s\\n' '{\"type\":\"match\",\"data\":{\"path\":{\"text\":\"src/Hello.java\"},\"lines\":{\"text\":\"match\\n\"},\"line_number\":2}}'\n"
                            + "printf '%s\\n' '{\"type\":\"context\",\"data\":{\"path\":{\"text\":\"src/Hello.java\"},\"lines\":{\"text\":\"after\\n\"},\"line_number\":3}}'\n"
                            + "printf '%s\\n' '{\"type\":\"end\",\"data\":{\"path\":{\"text\":\"src/Hello.java\"}}}'\n"
                            + "printf '%s\\n' '{\"type\":\"summary\",\"data\":{\"stats\":{\"searches\":4}}}'\n"
            ).getBytes(StandardCharsets.UTF_8));
            stubBin.toFile().setExecutable(true);
        }

        RipgrepSearchEngine.GrepResult grepRes = RipgrepSearchEngine.grep(
                RipgrepSearchEngine.GrepRequest.builder()
                        .workspaceRoot(ws)
                        .searchBase(ws)
                        .pattern("match")
                        .beforeContext(1)
                        .afterContext(1)
                        .rgBinaryOverride(stubBin)
                        .build()
        );
        Assert.assertEquals(RipgrepSearchEngine.ENGINE_RIPGREP, grepRes.getEngine());
        Assert.assertEquals(4, grepRes.getFilesSearched());
        Assert.assertEquals(1, grepRes.getFilesMatched());
        Assert.assertEquals(1, grepRes.getTotalMatches());
        Assert.assertEquals("src/Hello.java", grepRes.getMatches().get(0).get("file"));
        Assert.assertEquals(Integer.valueOf(2), grepRes.getMatches().get(0).get("line"));
        Assert.assertEquals("match", grepRes.getMatches().get(0).get("content"));
        Assert.assertEquals(Collections.singletonList("before"), grepRes.getMatches().get(0).get("before"));
        Assert.assertEquals(Collections.singletonList("after"), grepRes.getMatches().get(0).get("after"));

        RipgrepSearchEngine.GlobResult globRes = RipgrepSearchEngine.glob(
                RipgrepSearchEngine.GlobRequest.builder()
                        .workspaceRoot(ws)
                        .searchBase(ws)
                        .pattern("**/*.java")
                        .rgBinaryOverride(stubBin)
                        .build()
        );
        Assert.assertEquals(RipgrepSearchEngine.ENGINE_RIPGREP, globRes.getEngine());
        Assert.assertEquals(Collections.singletonList("src/Hello.java"), globRes.getMatches());
    }

    @Test
    public void shouldMatchAndExcludeRootLevelFilesForDoubleStarGlobsInJavaFallback() throws Exception {
        Path ws = temporaryFolder.newFolder("rg-double-star-glob").toPath();
        Files.createDirectories(ws.resolve("src"));
        Files.createDirectories(ws.resolve("logs"));

        Files.write(ws.resolve("index.ts"), "export const TOKEN = 1;\n".getBytes(StandardCharsets.UTF_8));
        Files.write(ws.resolve("src/app.ts"), "export const TOKEN = 2;\n".getBytes(StandardCharsets.UTF_8));
        Files.write(ws.resolve("README.md"), "TOKEN in markdown\n".getBytes(StandardCharsets.UTF_8));
        Files.write(ws.resolve("root.log"), "TOKEN in root log\n".getBytes(StandardCharsets.UTF_8));
        Files.write(ws.resolve("logs/nested.log"), "TOKEN in nested log\n".getBytes(StandardCharsets.UTF_8));

        // Positive **/*.ts must match both root-level index.ts and nested src/app.ts
        RipgrepSearchEngine.GrepResult includeRes = RipgrepSearchEngine.grep(
                RipgrepSearchEngine.GrepRequest.builder()
                        .workspaceRoot(ws)
                        .searchBase(ws)
                        .pattern("TOKEN")
                        .glob("**/*.ts")
                        .outputMode(RipgrepSearchEngine.OUTPUT_FILES_WITH_MATCHES)
                        .forceJavaFallback(true)
                        .build()
        );
        Assert.assertEquals(2, includeRes.getFilesMatched());
        Assert.assertTrue(includeRes.getFiles().contains("index.ts"));
        Assert.assertTrue(includeRes.getFiles().contains("src/app.ts"));
        Assert.assertFalse(includeRes.getFiles().contains("README.md"));

        // Negated !**/*.log must exclude both root-level root.log and nested logs/nested.log
        RipgrepSearchEngine.GrepResult excludeRes = RipgrepSearchEngine.grep(
                RipgrepSearchEngine.GrepRequest.builder()
                        .workspaceRoot(ws)
                        .searchBase(ws)
                        .pattern("TOKEN")
                        .glob("!**/*.log")
                        .outputMode(RipgrepSearchEngine.OUTPUT_FILES_WITH_MATCHES)
                        .forceJavaFallback(true)
                        .build()
        );
        Assert.assertEquals(3, excludeRes.getFilesMatched());
        Assert.assertTrue(excludeRes.getFiles().contains("index.ts"));
        Assert.assertTrue(excludeRes.getFiles().contains("src/app.ts"));
        Assert.assertTrue(excludeRes.getFiles().contains("README.md"));
        Assert.assertFalse(excludeRes.getFiles().contains("root.log"));
        Assert.assertFalse(excludeRes.getFiles().contains("logs/nested.log"));
    }

    @Test
    public void shouldPreserveSharedContextLineBetweenAdjacentMatchesInNativeRipgrep() throws Exception {
        Path ws = temporaryFolder.newFolder("rg-adjacent-context").toPath();
        Files.createDirectories(ws.resolve("src"));
        Files.write(ws.resolve("src/Pair.java"), "l1\nmatch1\nshared\nmatch2\nl5\n".getBytes(StandardCharsets.UTF_8));

        boolean windows = RipgrepBinaryResolver.isWindows();
        Path stubBin = ws.resolve(windows ? "fake-rg-pair.cmd" : "fake-rg-pair.sh");
        if (windows) {
            Files.write(stubBin, (
                    "@echo off\r\n"
                            + "echo {\"type\":\"begin\",\"data\":{\"path\":{\"text\":\"src/Pair.java\"}}}\r\n"
                            + "echo {\"type\":\"context\",\"data\":{\"path\":{\"text\":\"src/Pair.java\"},\"lines\":{\"text\":\"l1\\n\"},\"line_number\":1}}\r\n"
                            + "echo {\"type\":\"match\",\"data\":{\"path\":{\"text\":\"src/Pair.java\"},\"lines\":{\"text\":\"match1\\n\"},\"line_number\":2}}\r\n"
                            + "echo {\"type\":\"context\",\"data\":{\"path\":{\"text\":\"src/Pair.java\"},\"lines\":{\"text\":\"shared\\n\"},\"line_number\":3}}\r\n"
                            + "echo {\"type\":\"match\",\"data\":{\"path\":{\"text\":\"src/Pair.java\"},\"lines\":{\"text\":\"match2\\n\"},\"line_number\":4}}\r\n"
                            + "echo {\"type\":\"context\",\"data\":{\"path\":{\"text\":\"src/Pair.java\"},\"lines\":{\"text\":\"l5\\n\"},\"line_number\":5}}\r\n"
                            + "echo {\"type\":\"end\",\"data\":{\"path\":{\"text\":\"src/Pair.java\"}}}\r\n"
            ).getBytes(StandardCharsets.UTF_8));
        } else {
            Files.write(stubBin, (
                    "#!/bin/sh\n"
                            + "printf '%s\\n' '{\"type\":\"begin\",\"data\":{\"path\":{\"text\":\"src/Pair.java\"}}}'\n"
                            + "printf '%s\\n' '{\"type\":\"context\",\"data\":{\"path\":{\"text\":\"src/Pair.java\"},\"lines\":{\"text\":\"l1\\n\"},\"line_number\":1}}'\n"
                            + "printf '%s\\n' '{\"type\":\"match\",\"data\":{\"path\":{\"text\":\"src/Pair.java\"},\"lines\":{\"text\":\"match1\\n\"},\"line_number\":2}}'\n"
                            + "printf '%s\\n' '{\"type\":\"context\",\"data\":{\"path\":{\"text\":\"src/Pair.java\"},\"lines\":{\"text\":\"shared\\n\"},\"line_number\":3}}'\n"
                            + "printf '%s\\n' '{\"type\":\"match\",\"data\":{\"path\":{\"text\":\"src/Pair.java\"},\"lines\":{\"text\":\"match2\\n\"},\"line_number\":4}}'\n"
                            + "printf '%s\\n' '{\"type\":\"context\",\"data\":{\"path\":{\"text\":\"src/Pair.java\"},\"lines\":{\"text\":\"l5\\n\"},\"line_number\":5}}'\n"
                            + "printf '%s\\n' '{\"type\":\"end\",\"data\":{\"path\":{\"text\":\"src/Pair.java\"}}}'\n"
            ).getBytes(StandardCharsets.UTF_8));
            stubBin.toFile().setExecutable(true);
        }

        RipgrepSearchEngine.GrepResult res = RipgrepSearchEngine.grep(
                RipgrepSearchEngine.GrepRequest.builder()
                        .workspaceRoot(ws)
                        .searchBase(ws)
                        .pattern("match")
                        .context(1)
                        .rgBinaryOverride(stubBin)
                        .build()
        );
        Assert.assertEquals(2, res.getMatches().size());
        Assert.assertEquals(Collections.singletonList("l1"), res.getMatches().get(0).get("before"));
        Assert.assertEquals(Collections.singletonList("shared"), res.getMatches().get(0).get("after"));
        Assert.assertEquals(Collections.singletonList("shared"), res.getMatches().get(1).get("before"));
        Assert.assertEquals(Collections.singletonList("l5"), res.getMatches().get(1).get("after"));
    }
}

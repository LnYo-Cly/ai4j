package io.github.lnyocly.ai4j.a2ui;

import io.github.lnyocly.ai4j.a2ui.catalog.A2uiCatalogRegistry;
import io.github.lnyocly.ai4j.a2ui.express.A2uiExpressStreamCompiler;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiEnvelope;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiJson;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiOperations;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiSurfaceSnapshot;
import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

public class A2uiExpressCompilerTest {

    @Test
    public void shouldCompileExpressDslAndMacrosAcrossOneCharChunks() {
        String stream = "Here is the status:\n"
                + "<a2ui surface=\"flight_1\" title=\"Flight Gate\">\n"
                + "$/flight/gate = \"B12\"\n"
                + "root = Card(\n"
                + "  Column(\n"
                + "    Text(\"Flight Status Update\", \"h2\"),\n"
                + "    Text($/flight/gate, \"caption\"),\n"
                + "    MetricSummary(\"On-Time\", \"98%\", \"last 30d\"),\n"
                + "    Button(\"Refresh\", \"primary\", @call(refreshFlight, gate=$/flight/gate))\n"
                + "  )\n"
                + ")\n"
                + "</a2ui>\n"
                + "Let me know if you want changes.";

        final StringBuilder plain = new StringBuilder();
        final List<A2uiEnvelope> envelopes = new ArrayList<A2uiEnvelope>();
        final List<A2uiOperations.A2uiErrorReport> errors = new ArrayList<A2uiOperations.A2uiErrorReport>();
        final StringBuilder fallback = new StringBuilder();

        A2uiExpressStreamCompiler compiler = new A2uiExpressStreamCompiler(
                A2uiCatalogRegistry.withStudioDefaults(),
                new A2uiExpressStreamCompiler.Sink() {
                    @Override
                    public void onTextDelta(String text) {
                        plain.append(text);
                    }

                    @Override
                    public void onA2uiEnvelope(A2uiEnvelope envelope, A2uiSurfaceSnapshot snapshot) {
                        envelopes.add(envelope);
                    }

                    @Override
                    public void onValidationError(A2uiOperations.A2uiErrorReport error) {
                        errors.add(error);
                    }

                    @Override
                    public void onFallbackText(String markdownFallback) {
                        fallback.append(markdownFallback);
                    }
                });

        // Feed 1 char at a time to verify boundary resilience
        for (int i = 0; i < stream.length(); i++) {
            compiler.feed(stream.substring(i, i + 1));
        }
        compiler.finish();

        Assert.assertTrue("Unexpected errors: " + errors, errors.isEmpty());
        Assert.assertEquals("", fallback.toString());
        Assert.assertEquals("Here is the status:\n\nLet me know if you want changes.", plain.toString());
        Assert.assertEquals(1, envelopes.size());

        A2uiEnvelope env = envelopes.get(0);
        Assert.assertEquals("flight_1", env.resolvedSurfaceId());
        Assert.assertEquals("Flight Gate", env.getCreateSurface().getTitle());
        Assert.assertEquals("B12", A2uiJson.resolvePointer(env.getCreateSurface().getDataModel(), "/flight/gate"));
        Assert.assertTrue(env.getCreateSurface().getComponents().size() >= 8);

        // D1 compact history keeps semantic summary, never raw wire component JSON
        String history = compiler.getCompactHistoryText();
        Assert.assertTrue(history.contains("[A2UI surface=flight_1"));
        Assert.assertFalse(history.contains("\"updateComponents\""));
        Assert.assertFalse(history.contains("\"component\""));
    }

    @Test
    public void shouldFallbackGracefullyOnMalformedExpressAndUnclosedTag() {
        final List<A2uiEnvelope> envelopes = new ArrayList<A2uiEnvelope>();
        final List<A2uiOperations.A2uiErrorReport> errors = new ArrayList<A2uiOperations.A2uiErrorReport>();
        final StringBuilder fallback = new StringBuilder();

        A2uiExpressStreamCompiler compiler = new A2uiExpressStreamCompiler(
                A2uiCatalogRegistry.withStudioDefaults(),
                new A2uiExpressStreamCompiler.Sink() {
                    @Override
                    public void onTextDelta(String text) {
                    }

                    @Override
                    public void onA2uiEnvelope(A2uiEnvelope envelope, A2uiSurfaceSnapshot snapshot) {
                        envelopes.add(envelope);
                    }

                    @Override
                    public void onValidationError(A2uiOperations.A2uiErrorReport error) {
                        errors.add(error);
                    }

                    @Override
                    public void onFallbackText(String markdownFallback) {
                        fallback.append(markdownFallback);
                    }
                });

        compiler.feed("Intro <a2ui>root = UnknownWidget(\"bad\")</a2ui> Middle <a2ui>root = Text(\"cut off\"");
        compiler.finish();

        Assert.assertTrue(envelopes.isEmpty());
        Assert.assertEquals(2, errors.size());
        Assert.assertTrue(fallback.toString().contains("UnknownWidget"));
        Assert.assertTrue(fallback.toString().contains("cut off"));

        // Direct parser truncated inputs raise ExpressSyntaxException (never StringIndexOutOfBoundsException)
        io.github.lnyocly.ai4j.a2ui.express.A2uiExpressParser parser =
                new io.github.lnyocly.ai4j.a2ui.express.A2uiExpressParser(A2uiCatalogRegistry.withStudioDefaults());
        for (String truncated : new String[]{"root = Button(\"Go\", \"primary\", @call(", "root = Button(\"Go\", \"primary\", @call(go,", "$/x = {"}) {
            try {
                parser.parse("s1", io.github.lnyocly.ai4j.a2ui.protocol.A2uiVersion.BASIC_CATALOG_ID, truncated);
                Assert.fail("Expected ExpressSyntaxException for: " + truncated);
            } catch (io.github.lnyocly.ai4j.a2ui.express.A2uiExpressParser.ExpressSyntaxException expected) {
                Assert.assertNotNull(expected.getMessage());
            }
        }
    }

    @Test
    public void shouldEmitStreamingStartOnOpenTagAndAbortOnInvalidOrUnclosedBlock() {
        final List<String> events = new ArrayList<String>();
        A2uiExpressStreamCompiler compiler = new A2uiExpressStreamCompiler(
                A2uiCatalogRegistry.withStudioDefaults(),
                new A2uiExpressStreamCompiler.Sink() {
                    @Override
                    public void onTextDelta(String text) {
                        events.add("text:" + text);
                    }

                    @Override
                    public void onA2uiStreamingStart(String surfaceId, String title) {
                        events.add("start:" + surfaceId + ":" + (title == null ? "" : title));
                    }

                    @Override
                    public void onA2uiEnvelope(A2uiEnvelope envelope, A2uiSurfaceSnapshot snapshot) {
                        events.add("envelope:" + envelope.resolvedSurfaceId());
                    }

                    @Override
                    public void onA2uiStreamingAbort(String surfaceId, String reason) {
                        events.add("abort:" + surfaceId);
                    }

                    @Override
                    public void onValidationError(A2uiOperations.A2uiErrorReport error) {
                        events.add("error:" + error.getCode());
                    }

                    @Override
                    public void onFallbackText(String markdownFallback) {
                        events.add("fallback");
                    }
                });

        // 1) Open tag fires streaming start BEFORE the closing tag arrives
        compiler.feed("Before\n<a2ui surface=\"gate_1\" title=\"Gate Matrix\">\nroot = Column(\n");
        Assert.assertTrue("Open tag must trigger onA2uiStreamingStart immediately",
                events.contains("start:gate_1:Gate Matrix"));
        Assert.assertFalse("Envelope must not emit before </a2ui>", events.contains("envelope:gate_1"));

        compiler.feed("  DataTable([\"Env\", \"Gate\"], [[\"dev\", \"PASS\"]], \"Local Gates\"),\n"
                + "  ProgressBar(\"Pass Rate\", 100, 100, \"success\", \"2/2\"),\n"
                + "  StatusBadge(\"PASS\", \"success\", \"all green\")\n"
                + ")\n</a2ui>\nAfter\n");
        Assert.assertTrue(events.contains("envelope:gate_1"));

        // 2) Invalid block emits start -> error -> abort -> fallback
        compiler.feed("<a2ui surface=\"bad_1\">root = UnknownWidget(\"x\")</a2ui>");
        Assert.assertTrue(events.contains("start:bad_1:"));
        Assert.assertTrue(events.contains("abort:bad_1"));

        // 3) Unclosed block emits start -> error -> abort -> fallback on finish()
        compiler.feed("<a2ui surface=\"cut_1\" title=\"Cut\">root = Text(\"incomplete\"");
        Assert.assertTrue(events.contains("start:cut_1:Cut"));
        Assert.assertFalse(events.contains("abort:cut_1"));
        compiler.finish();
        Assert.assertTrue(events.contains("abort:cut_1"));
    }

    @Test
    public void shouldCompileEveryEmbeddedA2uiBlockInStaticExpressPromptWithZeroErrors() {
        A2uiCatalogRegistry registry = A2uiCatalogRegistry.withStudioDefaults();
        String prompt = registry.buildStaticExpressPrompt(registry.registeredCatalogIds());

        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("(?is)<a2ui\\b[^>]*>.*?</a2ui>")
                .matcher(prompt);
        int blockCount = 0;
        while (matcher.find()) {
            String block = matcher.group();
            // Skip documentation placeholders like <a2ui title="...">...</a2ui> outside <example>
            if (block.contains("...</a2ui>")) {
                continue;
            }
            blockCount++;
            final List<A2uiEnvelope> envs = new ArrayList<A2uiEnvelope>();
            final List<A2uiOperations.A2uiErrorReport> errs = new ArrayList<A2uiOperations.A2uiErrorReport>();
            A2uiExpressStreamCompiler compiler = new A2uiExpressStreamCompiler(
                    registry,
                    new A2uiExpressStreamCompiler.Sink() {
                        @Override
                        public void onTextDelta(String text) {
                        }

                        @Override
                        public void onA2uiEnvelope(A2uiEnvelope envelope, A2uiSurfaceSnapshot snapshot) {
                            envs.add(envelope);
                        }

                        @Override
                        public void onValidationError(A2uiOperations.A2uiErrorReport error) {
                            errs.add(error);
                        }

                        @Override
                        public void onFallbackText(String markdownFallback) {
                            Assert.fail("Embedded prompt <a2ui> block fell back: " + markdownFallback);
                        }
                    });
            compiler.feed(block);
            compiler.finish();
            Assert.assertTrue("Validation errors for prompt block #" + blockCount + ": " + errs, errs.isEmpty());
            Assert.assertEquals("Expected 1 valid envelope for prompt block #" + blockCount, 1, envs.size());
        }
        Assert.assertTrue("Expected at least 2 concrete <a2ui> examples in Studio static prompt", blockCount >= 2);
    }

    @Test
    public void shouldNormalizeLocalizedDataTableHeadersWithEnglishObjectRowKeys() {
        String dsl = "<a2ui surface=\"arch_1\" title=\"架构总览\">\n"
                + "root = Column(\n"
                + "  DataTable(\n"
                + "    [\"层\", \"包\", \"职责\"],\n"
                + "    [\n"
                + "      { layer: \"接入\", pkg: \"httpapi\", role: \"路由与鉴权\" },\n"
                + "      { layer: \"核心\", pkg: \"runtime\", role: \"执行循环\" }\n"
                + "    ],\n"
                + "    \"核心模块\"\n"
                + "  )\n"
                + ")\n"
                + "</a2ui>";

        final List<A2uiSurfaceSnapshot> snapshots = new ArrayList<A2uiSurfaceSnapshot>();
        final List<A2uiOperations.A2uiErrorReport> errs = new ArrayList<A2uiOperations.A2uiErrorReport>();
        A2uiExpressStreamCompiler compiler = new A2uiExpressStreamCompiler(
                A2uiCatalogRegistry.withStudioDefaults(),
                new A2uiExpressStreamCompiler.Sink() {
                    @Override
                    public void onTextDelta(String text) {
                    }

                    @Override
                    public void onA2uiEnvelope(A2uiEnvelope envelope, A2uiSurfaceSnapshot snapshot) {
                        snapshots.add(snapshot);
                    }

                    @Override
                    public void onValidationError(A2uiOperations.A2uiErrorReport error) {
                        errs.add(error);
                    }

                    @Override
                    public void onFallbackText(String markdownFallback) {
                        Assert.fail("Unexpected fallback: " + markdownFallback);
                    }
                });
        compiler.feed(dsl);
        compiler.finish();

        Assert.assertTrue("Unexpected errors: " + errs, errs.isEmpty());
        Assert.assertEquals(1, snapshots.size());
        String md = io.github.lnyocly.ai4j.a2ui.protocol.A2uiMarkdownFormatter.toMarkdown(snapshots.get(0));
        Assert.assertTrue("Markdown must keep localized column headers: " + md, md.contains("| 层 | 包 | 职责 |"));
        Assert.assertTrue("Markdown must populate row 1 values: " + md, md.contains("| 接入 | httpapi | 路由与鉴权 |"));
        Assert.assertTrue("Markdown must populate row 2 values: " + md, md.contains("| 核心 | runtime | 执行循环 |"));

        // Verify malformed DataTable (empty columns) fails validation and triggers fallback
        final List<A2uiOperations.A2uiErrorReport> badErrs = new ArrayList<A2uiOperations.A2uiErrorReport>();
        final StringBuilder badFallback = new StringBuilder();
        A2uiExpressStreamCompiler badCompiler = new A2uiExpressStreamCompiler(
                A2uiCatalogRegistry.withStudioDefaults(),
                new A2uiExpressStreamCompiler.Sink() {
                    @Override
                    public void onTextDelta(String text) {
                    }

                    @Override
                    public void onA2uiEnvelope(A2uiEnvelope envelope, A2uiSurfaceSnapshot snapshot) {
                        Assert.fail("Malformed DataTable must not emit valid envelope");
                    }

                    @Override
                    public void onValidationError(A2uiOperations.A2uiErrorReport error) {
                        badErrs.add(error);
                    }

                    @Override
                    public void onFallbackText(String markdownFallback) {
                        badFallback.append(markdownFallback);
                    }
                });
        badCompiler.feed("<a2ui>root = DataTable([], [[\"a\"]], \"Bad\")</a2ui>");
        badCompiler.finish();
        Assert.assertEquals(1, badErrs.size());
        Assert.assertEquals("INVALID_TABLE_COLUMNS", badErrs.get(0).getCode());
        Assert.assertFalse(badFallback.toString().isEmpty());
    }
}

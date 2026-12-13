package io.github.lnyocly.ai4j.a2ui;

import io.github.lnyocly.ai4j.a2ui.catalog.A2uiCatalogRegistry;
import io.github.lnyocly.ai4j.a2ui.catalog.A2uiValidator;
import io.github.lnyocly.ai4j.a2ui.express.A2uiExpressStreamCompiler;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiComponent;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiConditionEvaluator;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiDiffSupport;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiEnvelope;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiJson;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiMarkdownFormatter;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiOperations;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiSurfaceSnapshot;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiVersion;
import org.junit.Assert;
import org.junit.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class A2uiExtendedProtocolTest {

    @Test
    public void shouldValidateWave2GoldenFixtureAndRejectMalformedWave2Payloads() throws Exception {
        InputStream in = getClass().getResourceAsStream("/a2ui-golden-v1.json");
        Assert.assertNotNull(in);
        com.fasterxml.jackson.databind.JsonNode golden = A2uiJson.mapper().readTree(in);
        A2uiEnvelope wave2 = A2uiJson.fromTree(golden.get("wave2RichSurface"));
        Assert.assertNotNull(wave2);

        A2uiValidator validator = new A2uiValidator(A2uiCatalogRegistry.withStudioDefaults());
        A2uiValidator.ValidationResult ok = validator.validate(wave2);
        Assert.assertTrue("Wave 2 golden surface must validate cleanly: " + ok.getErrors(), ok.isValid());

        // Reject unsupported chartType
        A2uiEnvelope badChartType = A2uiEnvelope.createSurface(
                "s-bad-chart",
                A2uiVersion.STUDIO_CATALOG_ID,
                Collections.singletonList(A2uiComponent.of("c1", "Chart")
                        .prop("chartType", "pie3d")
                        .prop("data", Arrays.<Object>asList(Integer.valueOf(1), Integer.valueOf(2)))),
                null);
        Assert.assertEquals("INVALID_CHART_TYPE", validator.validate(badChartType).getErrors().get(0).getCode());

        // Reject chart without series or data
        A2uiEnvelope emptyChart = A2uiEnvelope.createSurface(
                "s-empty-chart",
                A2uiVersion.STUDIO_CATALOG_ID,
                Collections.singletonList(A2uiComponent.of("c1", "Chart").prop("chartType", "bar")),
                null);
        Assert.assertEquals("MISSING_CHART_DATA", validator.validate(emptyChart).getErrors().get(0).getCode());

        // Reject DiffView with neither patch nor before/after
        A2uiEnvelope emptyDiff = A2uiEnvelope.createSurface(
                "s-empty-diff",
                A2uiVersion.STUDIO_CATALOG_ID,
                Collections.singletonList(A2uiComponent.of("d1", "DiffView").prop("filePath", "a.java")),
                null);
        Assert.assertEquals("MISSING_DIFF_CONTENT", validator.validate(emptyDiff).getErrors().get(0).getCode());

        // Reject malformed visibleWhen condition
        A2uiEnvelope badCondition = A2uiEnvelope.createSurface(
                "s-bad-cond",
                A2uiVersion.BASIC_CATALOG_ID,
                Collections.singletonList(A2uiComponent.of("t1", "Text")
                        .prop("text", "hi")
                        .prop("visibleWhen", Collections.singletonMap("path", ""))),
                null);
        Assert.assertEquals("INVALID_CONDITION", validator.validate(badCondition).getErrors().get(0).getCode());

        // Reject invalid rowActions entry lacking @call
        Map<String, Object> badRowAction = new LinkedHashMap<String, Object>();
        badRowAction.put("label", "Broken");
        A2uiEnvelope badRowActions = A2uiEnvelope.createSurface(
                "s-bad-rowact",
                A2uiVersion.STUDIO_CATALOG_ID,
                Collections.singletonList(A2uiComponent.of("tbl", "DataTable")
                        .prop("columns", Arrays.<Object>asList("Env"))
                        .prop("rows", Arrays.<Object>asList(Arrays.<Object>asList("dev")))
                        .prop("rowActions", Collections.<Object>singletonList(badRowAction))),
                null);
        Assert.assertEquals("INVALID_ACTION_CALL", validator.validate(badRowActions).getErrors().get(0).getCode());
    }

    @Test
    public void conditionEvaluatorShouldHandleOperatorsAndCombinators() {
        Map<String, Object> form = new LinkedHashMap<String, Object>();
        form.put("env", "prod");
        form.put("replicas", Integer.valueOf(4));
        form.put("enableTls", Boolean.TRUE);
        form.put("ticket", "");
        Map<String, Object> dm = new LinkedHashMap<String, Object>();
        dm.put("form", form);

        Map<String, Object> eqProd = new LinkedHashMap<String, Object>();
        eqProd.put("path", "/form/env");
        eqProd.put("eq", "prod");
        Assert.assertTrue(A2uiConditionEvaluator.evaluate(eqProd, dm));

        Map<String, Object> inSet = new LinkedHashMap<String, Object>();
        inSet.put("path", "$/form/env");
        inSet.put("in", Arrays.<Object>asList("staging", "prod"));
        Assert.assertTrue(A2uiConditionEvaluator.evaluate(inSet, dm));

        Map<String, Object> truthyTicket = new LinkedHashMap<String, Object>();
        truthyTicket.put("path", "/form/ticket");
        truthyTicket.put("truthy", Boolean.TRUE);
        Assert.assertFalse(A2uiConditionEvaluator.evaluate(truthyTicket, dm));

        Map<String, Object> falsyTicket = new LinkedHashMap<String, Object>();
        falsyTicket.put("path", "/form/ticket");
        falsyTicket.put("falsy", Boolean.TRUE);
        Assert.assertTrue(A2uiConditionEvaluator.evaluate(falsyTicket, dm));

        Map<String, Object> allRule = new LinkedHashMap<String, Object>();
        allRule.put("all", Arrays.<Object>asList(eqProd, Collections.singletonMap("not", truthyTicket)));
        Assert.assertTrue(A2uiConditionEvaluator.evaluate(allRule, dm));
    }

    @Test
    public void diffSupportAndMarkdownFormatterShouldRenderChartDiffAndRespectVisibleWhen() {
        String synthesized = A2uiDiffSupport.buildUnifiedDiff(
                "deploy/gateway.yaml",
                "replicas: 2\ntimeoutMs: 5000",
                "replicas: 4\ntimeoutMs: 3000");
        Assert.assertTrue(synthesized.contains("--- a/deploy/gateway.yaml"));
        Assert.assertTrue(synthesized.contains("+++ b/deploy/gateway.yaml"));
        Assert.assertTrue(synthesized.contains("-replicas: 2"));
        Assert.assertTrue(synthesized.contains("+replicas: 4"));

        Map<String, Object> s1 = new LinkedHashMap<String, Object>();
        s1.put("name", "Gateway");
        s1.put("data", Arrays.<Object>asList(Integer.valueOf(180), Integer.valueOf(118)));
        Map<String, Object> refLine = new LinkedHashMap<String, Object>();
        refLine.put("label", "SLA");
        refLine.put("value", Integer.valueOf(150));

        A2uiComponent chart = A2uiComponent.of("c1", "Chart")
                .withCatalogId(A2uiVersion.STUDIO_CATALOG_ID)
                .prop("chartType", "line")
                .prop("title", "Latency Trend")
                .prop("labels", Arrays.<Object>asList("v1.0", "v1.1"))
                .prop("series", Collections.<Object>singletonList(s1))
                .prop("referenceLine", refLine);

        A2uiComponent diff = A2uiComponent.of("d1", "DiffView")
                .withCatalogId(A2uiVersion.STUDIO_CATALOG_ID)
                .prop("filePath", "deploy/gateway.yaml")
                .prop("before", "replicas: 2")
                .prop("after", "replicas: 4");

        Map<String, Object> hideCond = new LinkedHashMap<String, Object>();
        hideCond.put("path", "/env");
        hideCond.put("eq", "prod");
        A2uiComponent hiddenNote = A2uiComponent.of("h1", "Text")
                .prop("text", "PROD ONLY SECRET NOTE")
                .prop("visibleWhen", hideCond);

        A2uiComponent root = A2uiComponent.of("root", "Column")
                .addChild("c1").addChild("d1").addChild("h1");

        Map<String, Object> dm = new LinkedHashMap<String, Object>();
        dm.put("env", "staging");
        A2uiSurfaceSnapshot snap = new A2uiSurfaceSnapshot("s-wave2-md", A2uiVersion.BASIC_CATALOG_ID);
        snap.apply(A2uiEnvelope.createSurface(
                "s-wave2-md",
                A2uiVersion.BASIC_CATALOG_ID,
                Arrays.asList(root, chart, diff, hiddenNote),
                dm));
        snap.setTitle("Wave 2 Export");

        String md = A2uiMarkdownFormatter.toMarkdown(snap);
        Assert.assertTrue(md.contains("**Latency Trend** (line)"));
        Assert.assertTrue(md.contains("| Label | Gateway |"));
        Assert.assertTrue(md.contains("| v1.1 | 118 |"));
        Assert.assertTrue(md.contains("_Target: SLA = 150_"));
        Assert.assertTrue(md.contains("**Diff: `deploy/gateway.yaml`**"));
        Assert.assertTrue(md.contains("```diff"));
        Assert.assertTrue(md.contains("+replicas: 4"));
        Assert.assertFalse("Hidden conditional component must be omitted from Markdown export",
                md.contains("PROD ONLY SECRET NOTE"));
    }

    @Test
    public void expressCompilerShouldCompileChartAndDiffViewInline() {
        String dsl = "Review below:\n"
                + "<a2ui surface=\"rev_1\" title=\"Perf & Patch\">\n"
                + "root = Column(\n"
                + "  Chart(\"bar\", [\"dev\", \"prod\"], [{name: \"Latency\", data: [90, 140]}], \"P95\"),\n"
                + "  DiffView(\"app.yaml\", before=\"timeout: 5s\", after=\"timeout: 3s\")\n"
                + ")\n"
                + "</a2ui>\n"
                + "Done.";

        final List<A2uiEnvelope> envs = new ArrayList<A2uiEnvelope>();
        final List<A2uiOperations.A2uiErrorReport> errs = new ArrayList<A2uiOperations.A2uiErrorReport>();
        A2uiExpressStreamCompiler compiler = new A2uiExpressStreamCompiler(
                A2uiCatalogRegistry.withStudioDefaults(),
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
                        Assert.fail("Unexpected fallback: " + markdownFallback);
                    }
                });
        compiler.feed(dsl);
        compiler.finish();

        Assert.assertTrue("Expected zero validation errors, got: " + errs, errs.isEmpty());
        Assert.assertEquals(1, envs.size());
        Assert.assertEquals("rev_1", envs.get(0).resolvedSurfaceId());
    }

    private static byte[] readAll(InputStream in) throws Exception {
        java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) >= 0) {
            baos.write(buf, 0, n);
        }
        return baos.toByteArray();
    }
}

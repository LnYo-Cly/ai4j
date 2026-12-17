package io.github.lnyocly.ai4j.a2ui;

import io.github.lnyocly.ai4j.a2ui.catalog.A2uiBasicCatalog;
import io.github.lnyocly.ai4j.a2ui.catalog.A2uiCatalogRegistry;
import io.github.lnyocly.ai4j.a2ui.catalog.A2uiValidator;
import io.github.lnyocly.ai4j.a2ui.express.A2uiExpressStreamCompiler;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiComponent;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiEnvelope;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiOperations;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiSurfaceSnapshot;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiVersion;
import org.junit.Assert;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class A2uiValidatorAndCatalogTest {

    @Test
    public void basicCatalogShouldDeclareAll18StandardPrimitivesAndStablePrompt() {
        Assert.assertEquals(18, A2uiBasicCatalog.instance().getComponents().size());
        A2uiCatalogRegistry registry = A2uiCatalogRegistry.withStudioDefaults();
        String p1 = registry.buildStaticExpressPrompt(
                Arrays.asList(A2uiVersion.BASIC_CATALOG_ID, A2uiVersion.STUDIO_CATALOG_ID));
        String p2 = registry.buildStaticExpressPrompt(
                Arrays.asList(A2uiVersion.BASIC_CATALOG_ID, A2uiVersion.STUDIO_CATALOG_ID));
        Assert.assertEquals("Static Express prompt must be byte-identical for KV-cache stability", p1, p2);
        Assert.assertTrue(p1.contains("<a2ui_interface>"));
        Assert.assertTrue(p1.contains("<when_to_use>"));
        Assert.assertTrue(p1.contains("<syntax>"));
        Assert.assertTrue(p1.contains("<catalogs>"));
        Assert.assertTrue(p1.contains("<example>"));
        Assert.assertTrue(p1.contains("Proactively emit"));
        Assert.assertTrue(p1.contains("Architecture overviews"));
        Assert.assertTrue(p1.contains("RagCitationCard"));
        Assert.assertTrue(p1.contains("ChoicePicker"));
        Assert.assertTrue(p1.contains("DataTable(columns, rows, caption)"));
        Assert.assertTrue(p1.contains("ProgressBar(label, value, max, tone, hint)"));
        Assert.assertTrue(p1.contains("StatusBadge(label, tone, detail)"));
        Assert.assertTrue(p1.contains("Chart(chartType, labels, series, title)"));
        Assert.assertTrue(p1.contains("DiffView(filePath, patch, before, after)"));

        // Verify every embedded <a2ui> block in the Studio system prompt compiles cleanly with zero errors
        int exStart = p1.indexOf("<example>") + "<example>".length();
        int exEnd = p1.indexOf("</example>");
        Assert.assertTrue("Prompt must embed a closed <example> block", exStart > 0 && exEnd > exStart);
        String exampleSnippet = p1.substring(exStart, exEnd).trim();
        final List<A2uiEnvelope> compiled = new ArrayList<A2uiEnvelope>();
        final List<A2uiOperations.A2uiErrorReport> errors = new ArrayList<A2uiOperations.A2uiErrorReport>();
        A2uiExpressStreamCompiler compiler = new A2uiExpressStreamCompiler(
                registry,
                new A2uiExpressStreamCompiler.Sink() {
                    @Override
                    public void onTextDelta(String text) {
                    }

                    @Override
                    public void onA2uiEnvelope(A2uiEnvelope envelope, A2uiSurfaceSnapshot snapshot) {
                        compiled.add(envelope);
                    }

                    @Override
                    public void onValidationError(A2uiOperations.A2uiErrorReport error) {
                        errors.add(error);
                    }

                    @Override
                    public void onFallbackText(String markdownFallback) {
                        Assert.fail("Prompt example should not fall back: " + markdownFallback);
                    }
                });
        compiler.feed(exampleSnippet);
        compiler.finish();
        Assert.assertEquals("Prompt examples must compile cleanly with zero errors: " + errors, 0, errors.size());
        Assert.assertEquals("Studio prompt must embed 2 valid createSurface examples (overview + form)", 2, compiled.size());

        // Basic-only catalog prompt must only embed Basic-catalog examples and compile cleanly
        String basicPrompt = new A2uiCatalogRegistry()
                .buildStaticExpressPrompt(Collections.singletonList(A2uiVersion.BASIC_CATALOG_ID));
        int bStart = basicPrompt.indexOf("<example>") + "<example>".length();
        int bEnd = basicPrompt.indexOf("</example>");
        String basicExample = basicPrompt.substring(bStart, bEnd).trim();
        final List<A2uiEnvelope> basicCompiled = new ArrayList<A2uiEnvelope>();
        final List<A2uiOperations.A2uiErrorReport> basicErrors = new ArrayList<A2uiOperations.A2uiErrorReport>();
        A2uiExpressStreamCompiler basicCompiler = new A2uiExpressStreamCompiler(
                new A2uiCatalogRegistry(),
                new A2uiExpressStreamCompiler.Sink() {
                    @Override
                    public void onTextDelta(String text) {
                    }

                    @Override
                    public void onA2uiEnvelope(A2uiEnvelope envelope, A2uiSurfaceSnapshot snapshot) {
                        basicCompiled.add(envelope);
                    }

                    @Override
                    public void onValidationError(A2uiOperations.A2uiErrorReport error) {
                        basicErrors.add(error);
                    }

                    @Override
                    public void onFallbackText(String markdownFallback) {
                        Assert.fail("Basic prompt example should not fall back: " + markdownFallback);
                    }
                });
        basicCompiler.feed(basicExample);
        basicCompiler.finish();
        Assert.assertEquals("Basic-only prompt example must compile with zero errors: " + basicErrors, 0, basicErrors.size());
        Assert.assertEquals(1, basicCompiled.size());
    }

    @Test
    public void shouldRejectUnknownComponentAndUnnegotiatedCatalog() {
        A2uiCatalogRegistry registry = A2uiCatalogRegistry.withStudioDefaults();
        A2uiValidator validator = new A2uiValidator(registry);

        A2uiEnvelope unknownComp = A2uiEnvelope.createSurface(
                "s1",
                A2uiVersion.BASIC_CATALOG_ID,
                Collections.singletonList(A2uiComponent.of("root", "RawHtmlScript")),
                null
        );
        A2uiValidator.ValidationResult r1 = validator.validate(unknownComp);
        Assert.assertFalse(r1.isValid());
        Assert.assertEquals("UNKNOWN_COMPONENT", r1.getErrors().get(0).getCode());

        // Studio component rejected when renderer only negotiated basic catalog
        A2uiComponent studioWidget = A2uiComponent.of("root", "FormStatusBanner")
                .withCatalogId(A2uiVersion.STUDIO_CATALOG_ID)
                .prop("message", "ok");
        A2uiEnvelope mixed = A2uiEnvelope.createSurface(
                "s2", A2uiVersion.BASIC_CATALOG_ID, Collections.singletonList(studioWidget), null);
        A2uiValidator.ValidationResult r2 = validator.validate(
                mixed, Collections.singleton(A2uiVersion.BASIC_CATALOG_ID));
        Assert.assertFalse(r2.isValid());
        Assert.assertEquals("UNALLOWED_CATALOG", r2.getErrors().get(0).getCode());
    }

    @Test
    public void shouldDetectComponentCyclesAndMissingChildren() {
        A2uiValidator validator = new A2uiValidator(new A2uiCatalogRegistry());

        A2uiComponent a = A2uiComponent.of("a", "Column").addChild("b");
        A2uiComponent b = A2uiComponent.of("b", "Column").addChild("a");
        A2uiEnvelope cycle = A2uiEnvelope.createSurface(
                "s-cycle", A2uiVersion.BASIC_CATALOG_ID, Arrays.asList(a, b), null);
        A2uiValidator.ValidationResult rCycle = validator.validate(cycle);
        Assert.assertFalse(rCycle.isValid());
        Assert.assertEquals("COMPONENT_CYCLE", rCycle.getErrors().get(0).getCode());

        A2uiComponent dangling = A2uiComponent.of("root", "Card").withChild("missing_child");
        A2uiEnvelope missing = A2uiEnvelope.createSurface(
                "s-missing", A2uiVersion.BASIC_CATALOG_ID, Collections.singletonList(dangling), null);
        A2uiValidator.ValidationResult rMissing = validator.validate(missing);
        Assert.assertFalse(rMissing.isValid());
        Assert.assertEquals("MISSING_CHILD_REFERENCE", rMissing.getErrors().get(0).getCode());
    }

    @Test
    public void shouldBlockUnsafeUrlsAndEnforceBounds() {
        A2uiValidator validator = new A2uiValidator(new A2uiCatalogRegistry(), 5, 3);

        A2uiEnvelope xss = A2uiEnvelope.createSurface(
                "s-xss",
                A2uiVersion.BASIC_CATALOG_ID,
                Collections.singletonList(A2uiComponent.of("img", "Image").prop("url", "javascript:alert(1)")),
                null
        );
        Assert.assertFalse(validator.validate(xss).isValid());

        A2uiEnvelope svgData = A2uiEnvelope.createSurface(
                "s-svg",
                A2uiVersion.BASIC_CATALOG_ID,
                Collections.singletonList(A2uiComponent.of("img", "Image").prop("url", "data:image/svg+xml,<svg/>")),
                null
        );
        Assert.assertFalse(validator.validate(svgData).isValid());

        A2uiEnvelope safePng = A2uiEnvelope.createSurface(
                "s-png",
                A2uiVersion.BASIC_CATALOG_ID,
                Collections.singletonList(A2uiComponent.of("img", "Image").prop("url", "data:image/png;base64,iVBORw0KGgo=")),
                null
        );
        Assert.assertTrue(validator.validate(safePng).isValid());

        A2uiValidator studioValidator = new A2uiValidator(A2uiCatalogRegistry.withStudioDefaults());
        A2uiEnvelope unsafeSourceUri = A2uiEnvelope.createSurface(
                "s-cit-xss",
                A2uiVersion.STUDIO_CATALOG_ID,
                Collections.singletonList(A2uiComponent.of("cit", "RagCitationCard")
                        .prop("sourceTitle", "Doc")
                        .prop("snippet", "text")
                        .prop("sourceUri", "javascript:alert(1)")),
                null
        );
        Assert.assertFalse("Unsafe sourceUri must be blocked server-side", studioValidator.validate(unsafeSourceUri).isValid());

        Map<String, Object> deep = new LinkedHashMap<String, Object>();
        Map<String, Object> l1 = new LinkedHashMap<String, Object>();
        Map<String, Object> l2 = new LinkedHashMap<String, Object>();
        Map<String, Object> l3 = new LinkedHashMap<String, Object>();
        l3.put("leaf", "too-deep");
        l2.put("l3", l3);
        l1.put("l2", l2);
        deep.put("l1", l1);
        A2uiEnvelope deepEnv = A2uiEnvelope.createSurface(
                "s-deep",
                A2uiVersion.BASIC_CATALOG_ID,
                Collections.singletonList(A2uiComponent.of("t", "Text").prop("text", "hi")),
                deep
        );
        A2uiValidator.ValidationResult rDeep = validator.validate(deepEnv);
        Assert.assertFalse(rDeep.isValid());
        Assert.assertEquals("MAX_DATA_DEPTH_EXCEEDED", rDeep.getErrors().get(0).getCode());
    }

    @Test
    public void studioCatalogShouldValidateDataTableProgressBarAndStatusBadge() {
        A2uiCatalogRegistry registry = A2uiCatalogRegistry.withStudioDefaults();
        Assert.assertEquals(9, io.github.lnyocly.ai4j.a2ui.catalog.A2uiStudioCatalog.instance().getComponents().size());
        A2uiValidator validator = new A2uiValidator(registry);

        List<Object> cols = Arrays.<Object>asList("Env", "Docs", "Gate");
        List<Object> rows = Arrays.<Object>asList(
                Arrays.<Object>asList("dev", "5", "PASS"),
                Arrays.<Object>asList("prod", "8", "PASS"));
        A2uiComponent table = A2uiComponent.of("t1", "DataTable")
                .withCatalogId(A2uiVersion.STUDIO_CATALOG_ID)
                .prop("columns", cols)
                .prop("rows", rows)
                .prop("caption", "Gate Results");
        A2uiComponent bar = A2uiComponent.of("p1", "ProgressBar")
                .withCatalogId(A2uiVersion.STUDIO_CATALOG_ID)
                .prop("label", "Coverage")
                .prop("value", Integer.valueOf(84))
                .prop("max", Integer.valueOf(100))
                .prop("tone", "success");
        A2uiComponent badge = A2uiComponent.of("b1", "StatusBadge")
                .withCatalogId(A2uiVersion.STUDIO_CATALOG_ID)
                .prop("label", "PASS")
                .prop("tone", "success")
                .prop("detail", "lint + validate");
        A2uiComponent root = A2uiComponent.of("root", "Column").addChild("t1").addChild("p1").addChild("b1");

        A2uiEnvelope validEnv = A2uiEnvelope.createSurface(
                "s-studio-3",
                A2uiVersion.BASIC_CATALOG_ID,
                Arrays.asList(root, table, bar, badge),
                null);
        A2uiValidator.ValidationResult ok = validator.validate(validEnv);
        Assert.assertTrue("Valid Studio primitives should pass validation: " + ok.getErrors(), ok.isValid());

        // Missing required props must be rejected
        A2uiEnvelope missingRows = A2uiEnvelope.createSurface(
                "s-bad-table",
                A2uiVersion.STUDIO_CATALOG_ID,
                Collections.singletonList(A2uiComponent.of("t1", "DataTable").prop("columns", cols)),
                null);
        A2uiValidator.ValidationResult rBadTable = validator.validate(missingRows);
        Assert.assertFalse(rBadTable.isValid());
        Assert.assertEquals("MISSING_REQUIRED_PROP", rBadTable.getErrors().get(0).getCode());

        A2uiEnvelope missingValue = A2uiEnvelope.createSurface(
                "s-bad-bar",
                A2uiVersion.STUDIO_CATALOG_ID,
                Collections.singletonList(A2uiComponent.of("p1", "ProgressBar").prop("label", "Build")),
                null);
        Assert.assertEquals("MISSING_REQUIRED_PROP", validator.validate(missingValue).getErrors().get(0).getCode());

        A2uiEnvelope missingLabel = A2uiEnvelope.createSurface(
                "s-bad-badge",
                A2uiVersion.STUDIO_CATALOG_ID,
                Collections.singletonList(A2uiComponent.of("b1", "StatusBadge").prop("tone", "success")),
                null);
        Assert.assertEquals("MISSING_REQUIRED_PROP", validator.validate(missingLabel).getErrors().get(0).getCode());
    }

    @Test
    public void dataTableValidatorShouldRejectMalformedColumnsAndRowsWhileAllowingValidShapes() {
        A2uiValidator validator = new A2uiValidator(A2uiCatalogRegistry.withStudioDefaults());

        // Non-list columns -> INVALID_TABLE_COLUMNS
        A2uiEnvelope nonListCols = A2uiEnvelope.createSurface(
                "s-dt-1",
                A2uiVersion.STUDIO_CATALOG_ID,
                Collections.singletonList(A2uiComponent.of("t1", "DataTable")
                        .prop("columns", "Layer,Package")
                        .prop("rows", Collections.emptyList())),
                null);
        A2uiValidator.ValidationResult r1 = validator.validate(nonListCols);
        Assert.assertFalse(r1.isValid());
        Assert.assertEquals("INVALID_TABLE_COLUMNS", r1.getErrors().get(0).getCode());

        // Empty columns -> INVALID_TABLE_COLUMNS
        A2uiEnvelope emptyCols = A2uiEnvelope.createSurface(
                "s-dt-2",
                A2uiVersion.STUDIO_CATALOG_ID,
                Collections.singletonList(A2uiComponent.of("t1", "DataTable")
                        .prop("columns", Collections.emptyList())
                        .prop("rows", Collections.emptyList())),
                null);
        A2uiValidator.ValidationResult r2 = validator.validate(emptyCols);
        Assert.assertFalse(r2.isValid());
        Assert.assertEquals("INVALID_TABLE_COLUMNS", r2.getErrors().get(0).getCode());

        // Blank column descriptor -> INVALID_TABLE_COLUMNS
        A2uiEnvelope blankCol = A2uiEnvelope.createSurface(
                "s-dt-3",
                A2uiVersion.STUDIO_CATALOG_ID,
                Collections.singletonList(A2uiComponent.of("t1", "DataTable")
                        .prop("columns", Arrays.<Object>asList("Layer", Collections.emptyMap()))
                        .prop("rows", Collections.emptyList())),
                null);
        A2uiValidator.ValidationResult r3 = validator.validate(blankCol);
        Assert.assertFalse(r3.isValid());
        Assert.assertEquals("INVALID_TABLE_COLUMNS", r3.getErrors().get(0).getCode());

        // Non-list rows -> INVALID_TABLE_ROWS
        A2uiEnvelope nonListRows = A2uiEnvelope.createSurface(
                "s-dt-4",
                A2uiVersion.STUDIO_CATALOG_ID,
                Collections.singletonList(A2uiComponent.of("t1", "DataTable")
                        .prop("columns", Arrays.<Object>asList("Layer", "Package"))
                        .prop("rows", "not-a-list")),
                null);
        A2uiValidator.ValidationResult r4 = validator.validate(nonListRows);
        Assert.assertFalse(r4.isValid());
        Assert.assertEquals("INVALID_TABLE_ROWS", r4.getErrors().get(0).getCode());

        // Scalar row in multi-column table -> INVALID_TABLE_ROWS
        A2uiEnvelope scalarMultiColRow = A2uiEnvelope.createSurface(
                "s-dt-5",
                A2uiVersion.STUDIO_CATALOG_ID,
                Collections.singletonList(A2uiComponent.of("t1", "DataTable")
                        .prop("columns", Arrays.<Object>asList("Layer", "Package"))
                        .prop("rows", Collections.<Object>singletonList("scalar-bad"))),
                null);
        A2uiValidator.ValidationResult r5 = validator.validate(scalarMultiColRow);
        Assert.assertFalse(r5.isValid());
        Assert.assertEquals("INVALID_TABLE_ROWS", r5.getErrors().get(0).getCode());

        // Empty rows list and @path-bound columns/rows remain valid
        A2uiEnvelope emptyRowsValid = A2uiEnvelope.createSurface(
                "s-dt-6",
                A2uiVersion.STUDIO_CATALOG_ID,
                Collections.singletonList(A2uiComponent.of("t1", "DataTable")
                        .prop("columns", Arrays.<Object>asList("Layer", "Package"))
                        .prop("rows", Collections.emptyList())),
                null);
        Assert.assertTrue(validator.validate(emptyRowsValid).isValid());

        A2uiEnvelope boundTableValid = A2uiEnvelope.createSurface(
                "s-dt-7",
                A2uiVersion.STUDIO_CATALOG_ID,
                Collections.singletonList(A2uiComponent.of("t1", "DataTable")
                        .prop("columns", Collections.singletonMap("@path", "/cols"))
                        .prop("rows", Collections.singletonMap("@path", "/rows"))),
                null);
        Assert.assertTrue(validator.validate(boundTableValid).isValid());
    }
}

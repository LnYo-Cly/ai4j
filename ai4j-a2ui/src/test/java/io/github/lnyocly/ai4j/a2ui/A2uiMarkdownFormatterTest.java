package io.github.lnyocly.ai4j.a2ui;

import io.github.lnyocly.ai4j.a2ui.catalog.A2uiCatalogRegistry;
import io.github.lnyocly.ai4j.a2ui.express.A2uiExpressParser;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiMarkdownFormatter;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiSurfaceLifecycleState;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiSurfaceSnapshot;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiVersion;
import org.junit.Assert;
import org.junit.Test;

public class A2uiMarkdownFormatterTest {

    @Test
    public void shouldFormatStudioPrimitivesAndDataModelIntoCleanMarkdown() {
        String express = ""
                + "$/env = \"prod\"\n"
                + "$/notes = \"ready to ship\"\n"
                + "root = Column(\n"
                + "  Text(\"Release Gate Summary\", \"h2\"),\n"
                + "  Row(\n"
                + "    KeyValueMetric(\"Templates\", \"10\", \"templates/\"),\n"
                + "    KeyValueMetric(\"Profiles\", \"4\", \"dev/staging/prod\")\n"
                + "  ),\n"
                + "  DataTable(\n"
                + "    [{key: \"env\", label: \"Env\"}, {key: \"docs\", label: \"Docs\", align: \"right\"}, {key: \"gate\", label: \"Gate\"}],\n"
                + "    [{env: \"dev\", docs: \"5\", gate: \"PASS\"}, {env: \"prod\", docs: \"8\", gate: \"PASS\"}],\n"
                + "    \"Local Gate Runs\"\n"
                + "  ),\n"
                + "  ProgressBar(\"Test Coverage\", 86, 100, \"success\", \"12/14 suites\"),\n"
                + "  StatusBadge(\"ALL PASS\", \"success\", \"lint + validate\"),\n"
                + "  ChoicePicker(\"Target\", [\"staging\", \"prod\"], $/env),\n"
                + "  CodePreviewCard(\"Helm Check\", \"bash\", \"helm lint ./chart\", \"scripts/test.sh\"),\n"
                + "  RagCitationCard(\"c1\", \"AGENTS.md\", \"Keep Java 8 compatibility\", \"0.97\")\n"
                + ")";

        A2uiExpressParser parser = new A2uiExpressParser(A2uiCatalogRegistry.withStudioDefaults());
        A2uiExpressParser.ParseOutput parsed = parser.parse("gate_s1", A2uiVersion.BASIC_CATALOG_ID, express);
        A2uiSurfaceSnapshot snapshot = new A2uiSurfaceSnapshot("gate_s1", A2uiVersion.BASIC_CATALOG_ID);
        snapshot.apply(parsed.getCreateSurfaceEnvelope());
        snapshot.setTitle("Repo Status");
        snapshot.setState(A2uiSurfaceLifecycleState.SUBMITTED);

        String md = A2uiMarkdownFormatter.toMarkdown(snapshot);
        Assert.assertTrue(md.contains("### Repo Status (submitted)"));
        Assert.assertTrue(md.contains("| Metric | Value | Detail |"));
        Assert.assertTrue(md.contains("| Templates | 10 | templates/ |"));
        Assert.assertTrue(md.contains("**Local Gate Runs**"));
        Assert.assertTrue(md.contains("| Env | Docs | Gate |"));
        Assert.assertTrue(md.contains("| --- | ---: | --- |"));
        Assert.assertTrue(md.contains("| prod | 8 | PASS |"));
        Assert.assertTrue(md.contains("**Test Coverage**: 86% — 12/14 suites"));
        Assert.assertTrue(md.contains("`ALL PASS` — lint + validate"));
        Assert.assertTrue(md.contains("- **Target**: prod"));
        Assert.assertTrue(md.contains("```bash\nhelm lint ./chart\n```"));
        Assert.assertTrue(md.contains("> **AGENTS.md** (score: 0.97)"));
        Assert.assertTrue(md.contains("`notes`: ready to ship"));
    }

    @Test
    public void shouldFallbackPositionallyWhenDirectWireDataTableMixesLocalizedHeadersAndEnglishRowKeys() {
        java.util.Map<String, Object> row1 = new java.util.LinkedHashMap<String, Object>();
        row1.put("layer", "接入");
        row1.put("pkg", "httpapi");
        row1.put("role", "路由与鉴权");
        java.util.Map<String, Object> row2 = new java.util.LinkedHashMap<String, Object>();
        row2.put("layer", "核心");
        row2.put("pkg", null);
        row2.put("role", "执行循环");

        io.github.lnyocly.ai4j.a2ui.protocol.A2uiComponent table =
                io.github.lnyocly.ai4j.a2ui.protocol.A2uiComponent.of("root", "DataTable")
                        .withCatalogId(A2uiVersion.STUDIO_CATALOG_ID)
                        .prop("columns", java.util.Arrays.<Object>asList("层", "包", "职责"))
                        .prop("rows", java.util.Arrays.<Object>asList(row1, row2))
                        .prop("caption", "系统分层");

        A2uiSurfaceSnapshot snapshot = new A2uiSurfaceSnapshot("arch_direct", A2uiVersion.BASIC_CATALOG_ID);
        snapshot.apply(io.github.lnyocly.ai4j.a2ui.protocol.A2uiEnvelope.createSurface(
                "arch_direct",
                A2uiVersion.BASIC_CATALOG_ID,
                java.util.Collections.singletonList(table),
                null));

        String md = A2uiMarkdownFormatter.toMarkdown(snapshot);
        Assert.assertTrue(md.contains("| 层 | 包 | 职责 |"));
        Assert.assertTrue(md.contains("| 接入 | httpapi | 路由与鉴权 |"));
        Assert.assertTrue(md.contains("| 核心 |  | 执行循环 |"));
    }
}

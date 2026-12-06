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
}

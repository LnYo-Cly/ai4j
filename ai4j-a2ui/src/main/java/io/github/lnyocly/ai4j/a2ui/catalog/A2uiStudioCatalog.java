package io.github.lnyocly.ai4j.a2ui.catalog;

import io.github.lnyocly.ai4j.a2ui.catalog.A2uiComponentSpec.Category;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiVersion;

/**
 * AI4J Studio domain catalog extending Basic Catalog via v1.0 multi-catalog mixing
 * ({@code @catalogId}).
 */
public final class A2uiStudioCatalog {

    private static final A2uiCatalog INSTANCE = buildCatalog();

    private A2uiStudioCatalog() {
    }

    public static A2uiCatalog instance() {
        return INSTANCE;
    }

    private static A2uiCatalog buildCatalog() {
        String id = A2uiVersion.STUDIO_CATALOG_ID;
        return A2uiCatalog.builder(id, "AI4J Studio Catalog")
                .version("1.0")
                .component(A2uiComponentSpec.builder(id, "RagCitationCard", Category.DOMAIN)
                        .positionalArgs("citationId", "sourceTitle", "snippet", "score")
                        .requiredProps("sourceTitle")
                        .description("Compact citation evidence card with source location, score, and snippet")
                        .build())
                .component(A2uiComponentSpec.builder(id, "FormStatusBanner", Category.DOMAIN)
                        .positionalArgs("tone", "message")
                        .requiredProps("message")
                        .description("Inline validation or submission status banner")
                        .build())
                .component(A2uiComponentSpec.builder(id, "KeyValueMetric", Category.DOMAIN)
                        .positionalArgs("label", "value", "hint", "tone")
                        .requiredProps("label", "value")
                        .description("Structured KPI / diagnostic metric row")
                        .build())
                .component(A2uiComponentSpec.builder(id, "CodePreviewCard", Category.DOMAIN)
                        .positionalArgs("title", "language", "code", "path")
                        .requiredProps("code")
                        .description("Read-only syntax-highlighted code or config preview block")
                        .build())
                .component(A2uiComponentSpec.builder(id, "DataTable", Category.DOMAIN)
                        .positionalArgs("columns", "rows", "caption")
                        .requiredProps("columns", "rows")
                        .description("Structured multi-column table for environment comparisons, gate matrices, or structured rows")
                        .build())
                .component(A2uiComponentSpec.builder(id, "ProgressBar", Category.DOMAIN)
                        .positionalArgs("label", "value", "max", "tone", "hint")
                        .requiredProps("value")
                        .description("Compact progress, quota, or test coverage bar with optional max target and semantic tone")
                        .build())
                .component(A2uiComponentSpec.builder(id, "StatusBadge", Category.DOMAIN)
                        .positionalArgs("label", "tone", "detail")
                        .requiredProps("label")
                        .description("Compact inline semantic status badge (success, warning, error, info, accent, neutral)")
                        .build())
                .function("studio.validatePath")
                .function("studio.validateForm")
                .function("studio.searchFiles")
                .build();
    }
}

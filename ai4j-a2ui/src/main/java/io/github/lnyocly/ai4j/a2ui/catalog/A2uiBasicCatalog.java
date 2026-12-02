package io.github.lnyocly.ai4j.a2ui.catalog;

import io.github.lnyocly.ai4j.a2ui.catalog.A2uiComponentSpec.Category;
import io.github.lnyocly.ai4j.a2ui.protocol.A2uiVersion;

/**
 * Built-in A2UI v1.0 Basic Catalog containing the 18 standard cross-platform primitives.
 */
public final class A2uiBasicCatalog {

    private static final A2uiCatalog INSTANCE = buildCatalog();

    private A2uiBasicCatalog() {
    }

    public static A2uiCatalog instance() {
        return INSTANCE;
    }

    private static A2uiCatalog buildCatalog() {
        String id = A2uiVersion.BASIC_CATALOG_ID;
        return A2uiCatalog.builder(id, "A2UI Basic Catalog")
                .version("1.0")
                // Layout & Containers (7)
                .component(A2uiComponentSpec.builder(id, "Column", Category.LAYOUT)
                        .positionalArgs("children", "gap", "align")
                        .supportsChildren(true)
                        .description("Vertical flex container")
                        .build())
                .component(A2uiComponentSpec.builder(id, "Row", Category.LAYOUT)
                        .positionalArgs("children", "gap", "align")
                        .supportsChildren(true)
                        .description("Horizontal flex container")
                        .build())
                .component(A2uiComponentSpec.builder(id, "List", Category.LAYOUT)
                        .positionalArgs("children", "items", "direction")
                        .supportsChildren(true)
                        .description("Scrollable/ordered list of children or bound items")
                        .build())
                .component(A2uiComponentSpec.builder(id, "Card", Category.LAYOUT)
                        .positionalArgs("children", "title", "subtitle")
                        .supportsChild(true)
                        .supportsChildren(true)
                        .description("Elevated surface card container")
                        .build())
                .component(A2uiComponentSpec.builder(id, "Modal", Category.LAYOUT)
                        .positionalArgs("title", "children", "open")
                        .supportsChild(true)
                        .supportsChildren(true)
                        .description("Dialog overlay triggered by state or action")
                        .build())
                .component(A2uiComponentSpec.builder(id, "Tabs", Category.LAYOUT)
                        .positionalArgs("tabs", "children", "activeTab")
                        .supportsChildren(true)
                        .description("Tabbed container switching views locally")
                        .build())
                .component(A2uiComponentSpec.builder(id, "Divider", Category.LAYOUT)
                        .positionalArgs("orientation")
                        .description("Visual separator rule")
                        .build())
                // Content & Media (5)
                .component(A2uiComponentSpec.builder(id, "Text", Category.CONTENT)
                        .positionalArgs("text", "variant")
                        .requiredProps("text")
                        .description("Formatted or markdown text block")
                        .build())
                .component(A2uiComponentSpec.builder(id, "Image", Category.CONTENT)
                        .positionalArgs("url", "alt", "fit")
                        .requiredProps("url")
                        .description("Image rendered from a safe URL")
                        .build())
                .component(A2uiComponentSpec.builder(id, "Icon", Category.CONTENT)
                        .positionalArgs("name", "tone", "size")
                        .requiredProps("name")
                        .description("Named UI icon from host icon set")
                        .build())
                .component(A2uiComponentSpec.builder(id, "Video", Category.CONTENT)
                        .positionalArgs("url", "poster")
                        .requiredProps("url")
                        .description("Video player bound to a safe media URL")
                        .build())
                .component(A2uiComponentSpec.builder(id, "AudioPlayer", Category.CONTENT)
                        .positionalArgs("url", "title")
                        .requiredProps("url")
                        .description("Audio playback control bound to a safe media URL")
                        .build())
                // Inputs & Interactive Elements (6)
                .component(A2uiComponentSpec.builder(id, "Button", Category.INPUT)
                        .positionalArgs("label", "variant", "action")
                        .requiredProps("label")
                        .description("Clickable button triggering an action or function call")
                        .build())
                .component(A2uiComponentSpec.builder(id, "TextField", Category.INPUT)
                        .positionalArgs("label", "value", "placeholder")
                        .description("Single-line or multi-line text input bound via @path")
                        .build())
                .component(A2uiComponentSpec.builder(id, "CheckBox", Category.INPUT)
                        .positionalArgs("label", "value")
                        .description("Boolean toggle checkbox bound via @path")
                        .build())
                .component(A2uiComponentSpec.builder(id, "ChoicePicker", Category.INPUT)
                        .positionalArgs("label", "options", "value", "multiple")
                        .description("Single or multi-select option picker bound via @path")
                        .build())
                .component(A2uiComponentSpec.builder(id, "Slider", Category.INPUT)
                        .positionalArgs("label", "value", "min", "max", "step")
                        .description("Numeric range slider bound via @path")
                        .build())
                .component(A2uiComponentSpec.builder(id, "DateTimeInput", Category.INPUT)
                        .positionalArgs("label", "value", "mode")
                        .description("Date/time picker bound via @path")
                        .build())
                .build();
    }
}

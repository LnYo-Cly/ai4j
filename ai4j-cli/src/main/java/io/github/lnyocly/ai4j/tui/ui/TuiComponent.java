package io.github.lnyocly.ai4j.tui.ui;

import java.util.List;

/**
 * Declarative width-constrained TUI building block inspired by {@code pi-tui}.
 */
public interface TuiComponent {

    /**
     * Renders lines fitted within {@code maxWidth} terminal columns.
     */
    List<String> renderLines(int maxWidth);
}

package io.github.lnyocly.ai4j.tui.ui;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Vertical stack layout container combining child components with optional blank row spacing.
 */
public class VStack implements TuiComponent {

    private final List<TuiComponent> children = new ArrayList<TuiComponent>();
    private final int gap;

    public VStack(int gap, TuiComponent... components) {
        this.gap = Math.max(0, gap);
        if (components != null) {
            this.children.addAll(Arrays.asList(components));
        }
    }

    public VStack add(TuiComponent component) {
        if (component != null) {
            children.add(component);
        }
        return this;
    }

    @Override
    public List<String> renderLines(int maxWidth) {
        List<String> out = new ArrayList<String>();
        boolean emittedAny = false;
        for (TuiComponent child : children) {
            if (child == null) {
                continue;
            }
            List<String> childLines = child.renderLines(maxWidth);
            if (childLines == null || childLines.isEmpty()) {
                continue;
            }
            if (emittedAny && gap > 0) {
                for (int i = 0; i < gap; i++) {
                    out.add("");
                }
            }
            out.addAll(childLines);
            emittedAny = true;
        }
        return out;
    }
}

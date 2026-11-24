package io.github.lnyocly.ai4j.tui.ui;

import io.github.lnyocly.ai4j.tui.TerminalIO;
import io.github.lnyocly.ai4j.tui.TuiKeyStroke;
import io.github.lnyocly.ai4j.tui.TuiRenderer;
import io.github.lnyocly.ai4j.tui.TuiRuntime;
import io.github.lnyocly.ai4j.tui.TuiScreenModel;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Flicker-free differential TUI runtime using DEC Mode 2026 synchronized output and line-level diff updates.
 */
public class DifferentialTuiRuntime implements TuiRuntime {

    public static final String SYNC_START = "\u001b[?2026h";
    public static final String SYNC_END = "\u001b[?2026l";

    private final TerminalIO terminal;
    private final TuiRenderer renderer;
    private final boolean useAlternateScreen;

    private List<String> previousLines = new ArrayList<String>();
    private int previousColumns = -1;
    private int previousRows = -1;

    public DifferentialTuiRuntime(TerminalIO terminal, TuiRenderer renderer, boolean useAlternateScreen) {
        this.terminal = terminal;
        this.renderer = renderer;
        this.useAlternateScreen = useAlternateScreen;
    }

    @Override
    public boolean supportsRawInput() {
        return terminal != null && terminal.supportsRawInput();
    }

    @Override
    public synchronized void enter() {
        if (terminal == null) {
            return;
        }
        resetFrameCache();
        if (useAlternateScreen) {
            terminal.enterAlternateScreen();
        }
        terminal.hideCursor();
    }

    @Override
    public synchronized void exit() {
        if (terminal == null) {
            return;
        }
        resetFrameCache();
        terminal.showCursor();
        if (useAlternateScreen) {
            terminal.exitAlternateScreen();
        }
    }

    @Override
    public TuiKeyStroke readKeyStroke(long timeoutMs) throws IOException {
        return terminal == null ? null : terminal.readKeyStroke(timeoutMs);
    }

    @Override
    public synchronized void render(TuiScreenModel screenModel) {
        if (terminal == null || renderer == null) {
            return;
        }
        String rendered = renderer.render(screenModel);
        if (rendered == null) {
            rendered = "";
        }
        List<String> nextLines = Arrays.asList(rendered.replace("\r", "").split("\n", -1));
        int cols = terminal.getTerminalColumns();
        int rows = terminal.getTerminalRows();

        if (nextLines.equals(previousLines) && cols == previousColumns && rows == previousRows) {
            return;
        }

        boolean ansi = terminal.supportsAnsi();
        if (!ansi) {
            previousLines = new ArrayList<String>(nextLines);
            previousColumns = cols;
            previousRows = rows;
            terminal.println(rendered);
            return;
        }

        StringBuilder batch = new StringBuilder();
        batch.append(SYNC_START);

        boolean resized = previousLines.isEmpty() || cols != previousColumns || rows != previousRows;
        if (resized) {
            batch.append("\u001b[H");
            for (int i = 0; i < nextLines.size(); i++) {
                if (i > 0) {
                    batch.append("\r\n");
                }
                batch.append("\u001b[2K").append(nextLines.get(i));
            }
            batch.append("\u001b[J");
        } else {
            int maxLines = Math.max(previousLines.size(), nextLines.size());
            for (int row = 0; row < maxLines; row++) {
                String prevLine = row < previousLines.size() ? previousLines.get(row) : null;
                String nextLine = row < nextLines.size() ? nextLines.get(row) : null;
                if (nextLine == null) {
                    batch.append("\u001b[").append(row + 1).append(";1H\u001b[2K");
                } else if (!nextLine.equals(prevLine)) {
                    batch.append("\u001b[").append(row + 1).append(";1H\u001b[2K").append(nextLine);
                }
            }
        }

        batch.append(SYNC_END);
        terminal.print(batch.toString());

        previousLines = new ArrayList<String>(nextLines);
        previousColumns = cols;
        previousRows = rows;
    }

    private synchronized void resetFrameCache() {
        previousLines = new ArrayList<String>();
        previousColumns = -1;
        previousRows = -1;
    }
}

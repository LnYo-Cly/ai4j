package io.github.lnyocly.ai4j.cli.factory;

import io.github.lnyocly.ai4j.cli.command.CodeCommandOptions;
import io.github.lnyocly.ai4j.cli.runtime.CodingCliTuiSupport;
import io.github.lnyocly.ai4j.tui.AnsiTuiRuntime;
import io.github.lnyocly.ai4j.tui.AppendOnlyTuiRuntime;
import io.github.lnyocly.ai4j.tui.JlineTerminalIO;
import io.github.lnyocly.ai4j.tui.TerminalIO;
import io.github.lnyocly.ai4j.tui.TuiConfig;
import io.github.lnyocly.ai4j.tui.TuiConfigManager;
import io.github.lnyocly.ai4j.tui.TuiRenderer;
import io.github.lnyocly.ai4j.tui.TuiRuntime;
import io.github.lnyocly.ai4j.tui.TuiSessionView;
import io.github.lnyocly.ai4j.tui.TuiTheme;
import io.github.lnyocly.ai4j.tui.ui.DifferentialTuiRuntime;
import io.github.lnyocly.ai4j.tui.ui.ModernTuiSessionRenderer;

import java.util.Locale;

public class DefaultCodingCliTuiFactory implements CodingCliTuiFactory {

    @Override
    public CodingCliTuiSupport create(CodeCommandOptions options,
                                      TerminalIO terminal,
                                      TuiConfigManager configManager) {
        TuiConfig config = configManager == null ? new TuiConfig() : configManager.load(options == null ? null : options.getTheme());
        TuiTheme theme = configManager == null ? new TuiTheme() : configManager.resolveTheme(config.getTheme());
        boolean ansi = terminal != null && terminal.supportsAnsi();
        boolean legacy = isLegacyRendererRequested();
        TuiRenderer renderer = legacy
                ? new TuiSessionView(config, theme, ansi)
                : new ModernTuiSessionRenderer(config, theme, ansi);
        boolean useAlternateScreen = config != null && config.isUseAlternateScreen();
        TuiRuntime runtime;
        if (!useAlternateScreen && terminal instanceof JlineTerminalIO) {
            runtime = new AppendOnlyTuiRuntime(terminal);
        } else {
            runtime = legacy
                    ? new AnsiTuiRuntime(terminal, renderer, useAlternateScreen)
                    : new DifferentialTuiRuntime(terminal, renderer, useAlternateScreen);
        }
        return new CodingCliTuiSupport(config, theme, renderer, runtime);
    }

    private boolean isLegacyRendererRequested() {
        String configured = System.getProperty("ai4j.tui.renderer");
        if (configured == null || configured.trim().isEmpty()) {
            configured = System.getenv("AI4J_TUI_RENDERER");
        }
        if (configured == null || configured.trim().isEmpty()) {
            return false;
        }
        return "legacy".equals(configured.trim().toLowerCase(Locale.ROOT));
    }
}


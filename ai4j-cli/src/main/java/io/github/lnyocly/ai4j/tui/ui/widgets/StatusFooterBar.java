package io.github.lnyocly.ai4j.tui.ui.widgets;

import io.github.lnyocly.ai4j.coding.CodingSessionSnapshot;
import io.github.lnyocly.ai4j.coding.session.CodingSessionDescriptor;
import io.github.lnyocly.ai4j.tui.TuiAssistantPhase;
import io.github.lnyocly.ai4j.tui.TuiAssistantViewModel;
import io.github.lnyocly.ai4j.tui.TuiRenderContext;
import io.github.lnyocly.ai4j.tui.TuiScreenModel;
import io.github.lnyocly.ai4j.tui.TuiTheme;
import io.github.lnyocly.ai4j.tui.ui.AnsiStyledText;
import io.github.lnyocly.ai4j.tui.ui.HStack;
import io.github.lnyocly.ai4j.tui.ui.TuiComponent;

import java.nio.file.Paths;
import java.util.List;

/**
 * Bidirectional single-line elevated status footer bar displaying provider/model/workspace pills
 * on the left and context/approval/phase status on the right.
 */
public class StatusFooterBar implements TuiComponent {

    private final TuiScreenModel screenModel;
    private final TuiTheme theme;
    private final boolean ansi;

    public StatusFooterBar(TuiScreenModel screenModel, TuiTheme theme, boolean ansi) {
        this.screenModel = screenModel;
        this.theme = theme == null ? new TuiTheme() : theme;
        this.ansi = ansi;
    }

    @Override
    public List<String> renderLines(int maxWidth) {
        CodingSessionDescriptor desc = screenModel == null ? null : screenModel.getDescriptor();
        CodingSessionSnapshot snap = screenModel == null ? null : screenModel.getSnapshot();
        TuiRenderContext ctx = screenModel == null ? null : screenModel.getRenderContext();
        TuiAssistantViewModel assistant = screenModel == null ? null : screenModel.getAssistantViewModel();

        String provider = firstNonBlank(desc == null ? null : desc.getProvider(), ctx == null ? null : ctx.getProvider(), "openai");
        String protocol = firstNonBlank(desc == null ? null : desc.getProtocol(), ctx == null ? null : ctx.getProtocol(), "chat");
        String model = firstNonBlank(desc == null ? null : desc.getModel(), ctx == null ? null : ctx.getModel(), "model");
        String workspace = lastSegment(firstNonBlank(desc == null ? null : desc.getWorkspace(), ctx == null ? null : ctx.getWorkspace(), "."));
        String approval = firstNonBlank(ctx == null ? null : ctx.getApprovalMode(), "safe");
        String themeName = firstNonBlank(theme.getName(), "obsidian");

        String bg = theme.getSurfaceElevated();
        StringBuilder left = new StringBuilder();
        left.append(AnsiStyledText.badge("AI4J", theme.getBadgeForeground(), theme.getBrand(), ansi));
        left.append(AnsiStyledText.style(" " + provider + "/" + protocol, theme.getAccent(), bg, false, false, ansi));
        left.append(AnsiStyledText.style(" \u00b7 ", theme.getMuted(), bg, false, false, ansi));
        left.append(AnsiStyledText.style(model, theme.getSuccess(), bg, true, false, ansi));
        left.append(AnsiStyledText.style(" \u00b7 " + workspace, theme.getMuted(), bg, false, false, ansi));

        if (snap != null && snap.getActiveProcessCount() > 0) {
            left.append(AnsiStyledText.style(" \u00b7 proc:" + snap.getActiveProcessCount(), theme.getWarning(), bg, false, false, ansi));
        }

        String phaseLabel = resolvePhaseLabel(assistant);
        String phaseHex = resolvePhaseHex(assistant);
        String harnessBadge = ctx == null ? null : firstNonBlank(ctx.getHarnessBadge());
        boolean harnessAttention = ctx != null && ctx.isHarnessAttention();
        StringBuilder right = new StringBuilder();
        if (!harnessBadge.isEmpty()) {
            right.append(AnsiStyledText.style(
                    harnessBadge,
                    harnessAttention ? theme.getWarning() : theme.getMuted(),
                    bg,
                    harnessAttention,
                    false,
                    ansi));
            right.append(AnsiStyledText.style(" \u00b7 ", theme.getMuted(), bg, false, false, ansi));
        }
        if (snap != null && snap.getEstimatedContextTokens() > 0) {
            right.append(AnsiStyledText.style("Ctx ~" + formatTokens(snap.getEstimatedContextTokens()), theme.getMuted(), bg, false, false, ansi));
            right.append(AnsiStyledText.style(" \u00b7 ", theme.getMuted(), bg, false, false, ansi));
        }
        right.append(AnsiStyledText.style(approval, theme.getMuted(), bg, false, false, ansi));
        right.append(AnsiStyledText.style(" \u00b7 ", theme.getMuted(), bg, false, false, ansi));
        right.append(AnsiStyledText.style(themeName, theme.getMuted(), bg, false, false, ansi));
        right.append(AnsiStyledText.style(" \u00b7 ", theme.getMuted(), bg, false, false, ansi));
        right.append(AnsiStyledText.style(phaseLabel, phaseHex, bg, true, false, ansi));

        return new HStack(left.toString(), right.toString(), bg, ansi).renderLines(maxWidth);
    }

    private String resolvePhaseLabel(TuiAssistantViewModel assistant) {
        if (assistant == null || assistant.getPhase() == null) {
            return "Ready";
        }
        TuiAssistantPhase phase = assistant.getPhase();
        switch (phase) {
            case THINKING:
                return "Thinking";
            case GENERATING:
                return "Streaming";
            case WAITING_TOOL_RESULT:
                return "Tool Running";
            case ERROR:
                return "Error";
            case COMPLETE:
            case IDLE:
            default:
                return "Ready";
        }
    }

    private String resolvePhaseHex(TuiAssistantViewModel assistant) {
        if (assistant == null || assistant.getPhase() == null) {
            return theme.getSuccess();
        }
        switch (assistant.getPhase()) {
            case THINKING:
            case WAITING_TOOL_RESULT:
                return theme.getAccent();
            case GENERATING:
                return theme.getBrand();
            case ERROR:
                return theme.getDanger();
            default:
                return theme.getSuccess();
        }
    }

    private static String formatTokens(int tokens) {
        if (tokens >= 1000) {
            return (tokens / 1000) + "k";
        }
        return String.valueOf(tokens);
    }

    private static String lastSegment(String path) {
        if (path == null || path.trim().isEmpty() || ".".equals(path.trim())) {
            return ".";
        }
        try {
            java.nio.file.Path name = Paths.get(path).getFileName();
            return name == null ? path : name.toString();
        } catch (Exception ex) {
            return path;
        }
    }

    private static String firstNonBlank(String... values) {
        if (values == null) {
            return "";
        }
        for (String val : values) {
            if (val != null && !val.trim().isEmpty()) {
                return val.trim();
            }
        }
        return "";
    }
}

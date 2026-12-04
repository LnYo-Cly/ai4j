package io.github.lnyocly.ai4j.rag.pipeline;

import io.github.lnyocly.ai4j.memory.ChatMemoryItem;
import io.github.lnyocly.ai4j.platform.openai.tool.ToolCall;
import io.github.lnyocly.ai4j.rag.TextRedactor;

import java.util.ArrayList;
import java.util.List;

/**
 * Package-private helper that applies {@link TextRedactor} across conversation history items
 * (text and tool-call arguments) before forwarding history to query planners or chat models.
 */
final class RagHistoryRedactor {

    private RagHistoryRedactor() {
    }

    static List<ChatMemoryItem> redactHistory(List<ChatMemoryItem> history, TextRedactor redactor) {
        if (history == null || history.isEmpty() || redactor == null) {
            return history;
        }
        List<ChatMemoryItem> out = new ArrayList<ChatMemoryItem>(history.size());
        for (ChatMemoryItem item : history) {
            out.add(redactItem(item, redactor));
        }
        return out;
    }

    static ChatMemoryItem redactItem(ChatMemoryItem item, TextRedactor redactor) {
        if (item == null || redactor == null) {
            return item;
        }
        String origText = item.getText();
        String redactedText = origText == null ? null : redactor.redact(origText);
        List<ToolCall> origCalls = item.getToolCalls();
        List<ToolCall> redactedCalls = origCalls;
        boolean callsChanged = false;
        if (origCalls != null && !origCalls.isEmpty()) {
            List<ToolCall> copied = new ArrayList<ToolCall>(origCalls.size());
            for (ToolCall tc : origCalls) {
                if (tc == null || tc.getFunction() == null || tc.getFunction().getArguments() == null) {
                    copied.add(tc);
                    continue;
                }
                String origArgs = tc.getFunction().getArguments();
                String cleanArgs = redactor.redact(origArgs);
                if (!origArgs.equals(cleanArgs)) {
                    callsChanged = true;
                    ToolCall.Function fn = new ToolCall.Function(tc.getFunction().getName(), cleanArgs);
                    ToolCall clone = new ToolCall(tc.getId(), tc.getType(), fn);
                    clone.setIndex(tc.getIndex());
                    copied.add(clone);
                } else {
                    copied.add(tc);
                }
            }
            if (callsChanged) {
                redactedCalls = copied;
            }
        }
        boolean textChanged = origText != null && !origText.equals(redactedText);
        if (!textChanged && !callsChanged) {
            return item;
        }
        return item.toBuilder()
                .text(redactedText)
                .toolCalls(redactedCalls)
                .build();
    }
}

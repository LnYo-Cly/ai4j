package io.github.lnyocly.ai4j.cli.core;

import io.github.lnyocly.ai4j.agent.tool.AgentToolCall;
import io.github.lnyocly.ai4j.agent.tool.AgentToolResult;
import io.github.lnyocly.ai4j.cli.runtime.HeadlessTurnObserver;
import io.github.lnyocly.ai4j.coding.session.ManagedCodingSession;
import io.github.lnyocly.ai4j.coding.session.SessionEvent;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Bridges {@link HeadlessTurnObserver} callbacks from headless session execution onto {@link CliUiEventBus}.
 */
public class HeadlessUiEventBridge implements HeadlessTurnObserver {

    private final CliUiEventBus eventBus;

    public HeadlessUiEventBridge(CliUiEventBus eventBus) {
        if (eventBus == null) {
            throw new IllegalArgumentException("eventBus must not be null");
        }
        this.eventBus = eventBus;
    }

    @Override
    public void onTurnStarted(ManagedCodingSession session, String turnId, String input) {
        eventBus.publish(CliUiEvent.builder(CliUiEvent.Type.TURN_STARTED)
                .sessionId(sessionIdOf(session))
                .turnId(turnId)
                .text(input)
                .build());
    }

    @Override
    public void onReasoningDelta(ManagedCodingSession session, String turnId, Integer step, String delta) {
        eventBus.publish(CliUiEvent.builder(CliUiEvent.Type.THINKING_DELTA)
                .sessionId(sessionIdOf(session))
                .turnId(turnId)
                .step(step)
                .text(delta)
                .build());
    }

    @Override
    public void onAssistantDelta(ManagedCodingSession session, String turnId, Integer step, String delta) {
        eventBus.publish(CliUiEvent.builder(CliUiEvent.Type.ASSISTANT_DELTA)
                .sessionId(sessionIdOf(session))
                .turnId(turnId)
                .step(step)
                .text(delta)
                .build());
    }

    @Override
    public void onToolCall(ManagedCodingSession session, String turnId, Integer step, AgentToolCall call) {
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        if (call != null) {
            if (call.getCallId() != null) {
                payload.put("callId", call.getCallId());
            }
            if (call.getName() != null) {
                payload.put("tool", call.getName());
            }
            if (call.getArguments() != null) {
                payload.put("arguments", call.getArguments());
            }
        }
        eventBus.publish(CliUiEvent.builder(CliUiEvent.Type.TOOL_STARTED)
                .sessionId(sessionIdOf(session))
                .turnId(turnId)
                .step(step)
                .title(call == null ? "tool" : call.getName())
                .detail(call == null ? null : call.getArguments())
                .payload(payload)
                .build());
    }

    @Override
    public void onToolResult(ManagedCodingSession session,
                             String turnId,
                             Integer step,
                             AgentToolCall call,
                             AgentToolResult result,
                             boolean failed) {
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        if (call != null) {
            payload.put("callId", call.getCallId());
            payload.put("tool", call.getName());
            payload.put("arguments", call.getArguments());
        }
        if (result != null && result.getOutput() != null) {
            payload.put("output", result.getOutput());
        }
        payload.put("failed", Boolean.valueOf(failed));
        eventBus.publish(CliUiEvent.builder(CliUiEvent.Type.TOOL_FINISHED)
                .sessionId(sessionIdOf(session))
                .turnId(turnId)
                .step(step)
                .title(call == null ? "tool" : call.getName())
                .detail(result == null ? null : result.getOutput())
                .error(failed)
                .payload(payload)
                .build());
    }

    @Override
    public void onTurnCompleted(ManagedCodingSession session, String turnId, String finalOutput, boolean cancelled) {
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("cancelled", Boolean.valueOf(cancelled));
        eventBus.publish(CliUiEvent.builder(CliUiEvent.Type.TURN_COMPLETED)
                .sessionId(sessionIdOf(session))
                .turnId(turnId)
                .text(finalOutput)
                .payload(payload)
                .build());
    }

    @Override
    public void onTurnError(ManagedCodingSession session, String turnId, Integer step, String message) {
        eventBus.publish(CliUiEvent.builder(CliUiEvent.Type.ERROR)
                .sessionId(sessionIdOf(session))
                .turnId(turnId)
                .step(step)
                .text(message)
                .error(true)
                .build());
    }

    @Override
    public void onSessionEvent(ManagedCodingSession session, SessionEvent event) {
        if (event == null || event.getType() == null) {
            return;
        }
        CliUiEvent.Type mapped = CliUiEvent.Type.SYSTEM_NOTE;
        switch (event.getType()) {
            case TEAM_MESSAGE:
            case TASK_UPDATED:
                mapped = CliUiEvent.Type.TEAM_UPDATED;
                break;
            case PROCESS_STARTED:
            case PROCESS_STOPPED:
                mapped = CliUiEvent.Type.PROCESS_UPDATED;
                break;
            case ERROR:
                mapped = CliUiEvent.Type.ERROR;
                break;
            default:
                mapped = CliUiEvent.Type.SYSTEM_NOTE;
                break;
        }
        eventBus.publish(CliUiEvent.builder(mapped)
                .sessionId(sessionIdOf(session))
                .turnId(event.getTurnId())
                .step(event.getStep())
                .title(event.getType().name())
                .text(event.getSummary())
                .error(mapped == CliUiEvent.Type.ERROR)
                .payload(event.getPayload())
                .build());
    }

    private static String sessionIdOf(ManagedCodingSession session) {
        return session == null ? null : session.getSessionId();
    }
}

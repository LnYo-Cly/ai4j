package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.cli.command.CodeCommandOptions;
import io.github.lnyocly.ai4j.cli.runtime.HeadlessCodingSessionRuntime;
import io.github.lnyocly.ai4j.cli.session.CodingSessionManager;
import io.github.lnyocly.ai4j.coding.session.ManagedCodingSession;
import io.github.lnyocly.ai4j.coding.session.SessionEvent;
import io.github.lnyocly.ai4j.coding.session.SessionEventType;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Package-private helper for structured per-turn token usage reconciliation, provider attribution,
 * trajectory metadata construction, session-event persistence/replay, and cancelled-turn terminal
 * payload synthesis on behalf of {@link TuiBridgeService} and {@link TrajectoryLedger}.
 */
final class TurnUsageTelemetrySupport {

    static final String EVENT_KIND_TURN_USAGE = "turn_usage";
    static final String USAGE_SCOPE_TURN = "turn";
    static final String USAGE_SCOPE_STEP_ESTIMATE = "step-estimate";

    private TurnUsageTelemetrySupport() {
    }

    static int estimateTextTokens(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        int cjk = 0;
        int other = 0;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch >= 0x4E00 && ch <= 0x9FFF) {
                cjk++;
            } else {
                other++;
            }
        }
        return Math.max(1, (int) Math.round(cjk / 1.5 + other / 3.8));
    }

    static String resolveProvider(Map<String, Object> turnData, CodeCommandOptions opts) {
        if (turnData != null) {
            String explicit = trimToNull(turnData.get("provider"));
            if (explicit != null) {
                return explicit;
            }
        }
        if (opts != null && opts.getProvider() != null) {
            String platform = trimToNull(opts.getProvider().getPlatform());
            if (platform != null) {
                return platform;
            }
        }
        return "openai";
    }

    static String resolveModel(Map<String, Object> turnData, CodeCommandOptions opts) {
        if (turnData != null) {
            String explicit = trimToNull(turnData.get("model"));
            if (explicit != null) {
                return explicit;
            }
        }
        return opts == null ? null : trimToNull(opts.getModel());
    }

    static Map<String, Object> buildPerTurnUsageMap(HeadlessCodingSessionRuntime.PromptResult promptResult,
                                                    int fallbackContextTokens,
                                                    String stepThinking,
                                                    String finalOutput) {
        long inputTokens = promptResult != null && promptResult.getInputTokens() != null
                ? Math.max(0L, promptResult.getInputTokens().longValue()) : 0L;
        long outputTokens = promptResult != null && promptResult.getOutputTokens() != null
                ? Math.max(0L, promptResult.getOutputTokens().longValue()) : 0L;
        long totalTokens = promptResult != null && promptResult.getTotalTokens() != null
                ? Math.max(0L, promptResult.getTotalTokens().longValue()) : 0L;
        long cacheReadTokens = promptResult != null && promptResult.getCacheReadInputTokens() != null
                ? Math.max(0L, promptResult.getCacheReadInputTokens().longValue()) : 0L;
        long reasoningTokens = promptResult != null && promptResult.getReasoningTokens() != null
                ? Math.max(0L, promptResult.getReasoningTokens().longValue()) : 0L;

        if (inputTokens <= 0L && outputTokens <= 0L) {
            long estInput = Math.max(0L, fallbackContextTokens);
            long estOutput = Math.max(reasoningTokens,
                    (long) estimateTextTokens(finalOutput) + (long) estimateTextTokens(stepThinking));
            if (totalTokens <= 0L) {
                inputTokens = estInput;
                outputTokens = estOutput;
                totalTokens = inputTokens + outputTokens;
            } else {
                // Provider returned totalTokens > 0 without prompt/completion buckets:
                // split totalTokens cleanly using fallback context/output estimates instead of emitting 0/0.
                long minInput = Math.min(totalTokens, cacheReadTokens);
                long maxOutput = Math.max(0L, totalTokens - minInput);
                if (estOutput > 0L && estInput > 0L) {
                    if (estOutput < maxOutput) {
                        outputTokens = estOutput;
                        inputTokens = totalTokens - outputTokens;
                    } else {
                        long propOut = Math.round(((double) totalTokens * (double) estOutput) / (double) (estInput + estOutput));
                        if (maxOutput > 1L) {
                            propOut = Math.max(1L, Math.min(maxOutput - 1L, propOut));
                        } else {
                            propOut = Math.min(maxOutput, propOut);
                        }
                        outputTokens = propOut;
                        inputTokens = Math.max(0L, totalTokens - outputTokens);
                    }
                } else if (estOutput > 0L) {
                    outputTokens = Math.min(maxOutput, estOutput);
                    inputTokens = Math.max(0L, totalTokens - outputTokens);
                } else if (estInput > 0L) {
                    inputTokens = Math.min(totalTokens, Math.max(estInput, cacheReadTokens));
                    outputTokens = Math.max(0L, totalTokens - inputTokens);
                } else if (cacheReadTokens > 0L) {
                    inputTokens = Math.min(totalTokens, cacheReadTokens);
                    outputTokens = Math.max(0L, totalTokens - inputTokens);
                }
            }
        } else {
            if (totalTokens <= 0L) {
                totalTokens = inputTokens + outputTokens;
            } else if (inputTokens > 0L && outputTokens <= 0L && totalTokens > inputTokens) {
                outputTokens = totalTokens - inputTokens;
            } else if (outputTokens > 0L && inputTokens <= 0L && totalTokens > outputTokens) {
                inputTokens = totalTokens - outputTokens;
            }
        }
        long uncachedInputTokens = Math.max(0L, inputTokens - cacheReadTokens);

        Map<String, Object> usage = new LinkedHashMap<String, Object>();
        usage.put("totalTokens", Long.valueOf(totalTokens));
        usage.put("inputTokens", Long.valueOf(inputTokens));
        usage.put("uncachedInputTokens", Long.valueOf(uncachedInputTokens));
        usage.put("cacheReadTokens", Long.valueOf(cacheReadTokens));
        usage.put("outputTokens", Long.valueOf(outputTokens));
        if (reasoningTokens > 0L) {
            usage.put("reasoningTokens", Long.valueOf(reasoningTokens));
        }
        return usage;
    }

    static void recordPromptResultUsageIfPresent(TrajectoryLedger ledger,
                                                 HeadlessCodingSessionRuntime.PromptResult promptResult,
                                                 Map<String, Object> reconciledUsage) {
        if (ledger == null || promptResult == null) {
            return;
        }
        long rawIn = promptResult.getInputTokens() == null ? 0L : Math.max(0L, promptResult.getInputTokens().longValue());
        long rawOut = promptResult.getOutputTokens() == null ? 0L : Math.max(0L, promptResult.getOutputTokens().longValue());
        long rawTotal = promptResult.getTotalTokens() == null ? 0L : Math.max(0L, promptResult.getTotalTokens().longValue());
        if (rawIn <= 0L && rawOut <= 0L && rawTotal <= 0L) {
            return;
        }
        Long inToRecord = promptResult.getInputTokens();
        Long outToRecord = promptResult.getOutputTokens();
        Long totalToRecord = promptResult.getTotalTokens();
        if (reconciledUsage != null && rawTotal > 0L && (rawIn <= 0L || rawOut <= 0L)) {
            long recIn = asLong(reconciledUsage.get("inputTokens"));
            long recOut = asLong(reconciledUsage.get("outputTokens"));
            if (recIn > 0L) {
                inToRecord = Long.valueOf(recIn);
            }
            if (recOut > 0L) {
                outToRecord = Long.valueOf(recOut);
            }
        }
        ledger.recordTurnUsage(
                inToRecord,
                outToRecord,
                totalToRecord,
                promptResult.getCacheReadInputTokens(),
                promptResult.getReasoningTokens()
        );
    }

    static Map<String, Object> buildCancelledTurnCompletedData(String turnId,
                                                               String partialOutput,
                                                               long startMs,
                                                               int contextTokens,
                                                               int contextLimit,
                                                               CodeCommandOptions opts) {
        long durationMs = Math.max(0L, System.currentTimeMillis() - startMs);
        Map<String, Object> data = new LinkedHashMap<String, Object>();
        data.put("turnId", turnId == null ? "" : turnId);
        data.put("output", partialOutput == null ? "" : partialOutput);
        data.put("cancelled", Boolean.TRUE);
        data.put("durationMs", Long.valueOf(durationMs));
        data.put("contextTokens", Integer.valueOf(Math.max(0, contextTokens)));
        data.put("contextLimit", Integer.valueOf(Math.max(0, contextLimit)));
        data.put("model", opts == null ? null : opts.getModel());
        data.put("provider", resolveProvider(null, opts));
        return data;
    }

    static Map<String, Object> buildAssistantStepSourceMeta(int requestNumber,
                                                            String provider,
                                                            String model,
                                                            boolean toolCallOnly,
                                                            long startedAtMs,
                                                            long ttftMs,
                                                            long genMs,
                                                            long durationMs) {
        Map<String, Object> sourceMeta = new LinkedHashMap<String, Object>();
        sourceMeta.put("kind", "model-request");
        sourceMeta.put("requestNumber", Integer.valueOf(requestNumber));
        String cleanProvider = trimToNull(provider);
        if (cleanProvider != null) {
            sourceMeta.put("provider", cleanProvider);
        }
        sourceMeta.put("model", model == null ? "unknown" : model);
        sourceMeta.put("toolCallOnly", Boolean.valueOf(toolCallOnly));
        sourceMeta.put("startedAtMs", Long.valueOf(startedAtMs));
        sourceMeta.put("durationMs", Long.valueOf(durationMs));
        sourceMeta.put("usageScope", USAGE_SCOPE_STEP_ESTIMATE);
        if (ttftMs >= 0L) {
            sourceMeta.put("ttftMs", Long.valueOf(ttftMs));
            sourceMeta.put("generationMs", Long.valueOf(genMs));
        }
        return sourceMeta;
    }

    static Map<String, Object> buildAssistantStepRaw(int requestNumber,
                                                     String provider,
                                                     String model,
                                                     String stepText,
                                                     boolean hasStepText,
                                                     boolean toolCallOnly,
                                                     long startedAtMs,
                                                     long ttftMs,
                                                     long genMs,
                                                     long durationMs) {
        Map<String, Object> raw = new LinkedHashMap<String, Object>();
        raw.put("requestNumber", Integer.valueOf(requestNumber));
        String cleanProvider = trimToNull(provider);
        if (cleanProvider != null) {
            raw.put("provider", cleanProvider);
        }
        raw.put("model", model);
        if (hasStepText) {
            raw.put("output", stepText);
        }
        raw.put("toolCallOnly", Boolean.valueOf(toolCallOnly));
        raw.put("startedAtMs", Long.valueOf(startedAtMs));
        raw.put("ttftMs", Long.valueOf(ttftMs));
        raw.put("generationMs", Long.valueOf(genMs));
        raw.put("durationMs", Long.valueOf(durationMs));
        return raw;
    }

    static Map<String, Object> buildAssistantCompletedSourceMeta(int requestNumber,
                                                                 String provider,
                                                                 String model,
                                                                 long startedAtMs,
                                                                 long ttftMs,
                                                                 long genMs,
                                                                 long durationMs,
                                                                 long turnDurationMs,
                                                                 long tokenCount,
                                                                 double tps,
                                                                 Map<String, Object> usage) {
        Map<String, Object> sourceMeta = new LinkedHashMap<String, Object>();
        sourceMeta.put("kind", "model-request");
        sourceMeta.put("requestNumber", Integer.valueOf(requestNumber));
        String cleanProvider = trimToNull(provider);
        if (cleanProvider != null) {
            sourceMeta.put("provider", cleanProvider);
        }
        sourceMeta.put("model", model == null ? "unknown" : model);
        sourceMeta.put("startedAtMs", Long.valueOf(startedAtMs));
        sourceMeta.put("durationMs", Long.valueOf(durationMs));
        if (turnDurationMs > 0L) {
            sourceMeta.put("turnDurationMs", Long.valueOf(turnDurationMs));
        }
        if (ttftMs >= 0L) {
            sourceMeta.put("ttftMs", Long.valueOf(ttftMs));
            sourceMeta.put("generationMs", Long.valueOf(genMs));
        }
        sourceMeta.put("tokenCount", Long.valueOf(tokenCount));
        sourceMeta.put("tokensPerSec", Double.valueOf(tps));
        if (usage != null && !usage.isEmpty()) {
            sourceMeta.put("usage", new LinkedHashMap<String, Object>(usage));
            sourceMeta.put("usageScope", USAGE_SCOPE_TURN);
        }
        return sourceMeta;
    }

    static Map<String, Object> buildAssistantCompletedRaw(int requestNumber,
                                                          String provider,
                                                          String model,
                                                          String output,
                                                          boolean cancelled,
                                                          long startedAtMs,
                                                          long ttftMs,
                                                          long genMs,
                                                          long durationMs,
                                                          long turnDurationMs,
                                                          long tokenCount,
                                                          double tps,
                                                          Map<String, Object> usage) {
        Map<String, Object> raw = new LinkedHashMap<String, Object>();
        raw.put("requestNumber", Integer.valueOf(requestNumber));
        String cleanProvider = trimToNull(provider);
        if (cleanProvider != null) {
            raw.put("provider", cleanProvider);
        }
        raw.put("model", model);
        raw.put("output", output);
        raw.put("cancelled", Boolean.valueOf(cancelled));
        raw.put("startedAtMs", Long.valueOf(startedAtMs));
        raw.put("ttftMs", Long.valueOf(ttftMs));
        raw.put("generationMs", Long.valueOf(genMs));
        raw.put("durationMs", Long.valueOf(durationMs));
        if (turnDurationMs > 0L) {
            raw.put("turnDurationMs", Long.valueOf(turnDurationMs));
        }
        raw.put("tokenCount", Long.valueOf(tokenCount));
        raw.put("tokensPerSec", Double.valueOf(tps));
        if (usage != null && !usage.isEmpty()) {
            raw.put("usage", new LinkedHashMap<String, Object>(usage));
        }
        return raw;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> attachTurnUsageToEntries(List<Map<String, Object>> entries,
                                                        String turnId,
                                                        String provider,
                                                        String model,
                                                        long turnDurationMs,
                                                        Map<String, Object> usage) {
        if (entries == null || entries.isEmpty() || usage == null || usage.isEmpty()) {
            return null;
        }
        String cleanTurnId = trimToNull(turnId);
        Map<String, Object> target = null;
        for (int i = entries.size() - 1; i >= 0; i--) {
            Map<String, Object> entry = entries.get(i);
            if (entry == null || !"assistant".equals(entry.get("kind"))) {
                continue;
            }
            if (cleanTurnId == null || cleanTurnId.equals(trimToNull(entry.get("turnId")))) {
                target = entry;
                break;
            }
        }
        if (target == null) {
            return null;
        }
        Map<String, Object> sourceMeta = target.get("sourceMeta") instanceof Map
                ? new LinkedHashMap<String, Object>((Map<String, Object>) target.get("sourceMeta"))
                : new LinkedHashMap<String, Object>();
        String cleanProvider = trimToNull(provider);
        String cleanModel = trimToNull(model);
        if (cleanProvider != null) {
            sourceMeta.put("provider", cleanProvider);
        }
        if (cleanModel != null && (sourceMeta.get("model") == null || "unknown".equals(String.valueOf(sourceMeta.get("model"))))) {
            sourceMeta.put("model", cleanModel);
        }
        if (turnDurationMs > 0L) {
            sourceMeta.put("turnDurationMs", Long.valueOf(turnDurationMs));
            if (asLong(target.get("durationMs")) <= 0L) {
                target.put("durationMs", Long.valueOf(turnDurationMs));
                sourceMeta.put("durationMs", Long.valueOf(turnDurationMs));
            }
        }
        Map<String, Object> usageCopy = new LinkedHashMap<String, Object>(usage);
        sourceMeta.put("usage", usageCopy);
        sourceMeta.put("usageScope", USAGE_SCOPE_TURN);
        target.put("sourceMeta", sourceMeta);

        long outTok = asLong(usageCopy.get("outputTokens"));
        if (outTok > 0L && asLong(target.get("tokenCount")) <= 0L) {
            target.put("tokenCount", Long.valueOf(outTok));
        }
        if (target.get("rawContent") instanceof Map) {
            Map<String, Object> raw = new LinkedHashMap<String, Object>((Map<String, Object>) target.get("rawContent"));
            if (cleanProvider != null) {
                raw.put("provider", cleanProvider);
            }
            if (cleanModel != null && raw.get("model") == null) {
                raw.put("model", cleanModel);
            }
            if (turnDurationMs > 0L) {
                raw.put("turnDurationMs", Long.valueOf(turnDurationMs));
            }
            raw.put("usage", new LinkedHashMap<String, Object>(usageCopy));
            target.put("rawContent", raw);
        }
        return new LinkedHashMap<String, Object>(target);
    }

    static void persistTurnUsageEvent(CodingSessionManager manager,
                                      ManagedCodingSession session,
                                      String turnId,
                                      String provider,
                                      String model,
                                      long durationMs,
                                      Map<String, Object> usage) {
        if (manager == null || session == null || usage == null || usage.isEmpty()) {
            return;
        }
        String sessionId = trimToNull(session.getSessionId());
        if (sessionId == null) {
            return;
        }
        long total = asLong(usage.get("totalTokens"));
        long inTok = asLong(usage.get("inputTokens"));
        long outTok = asLong(usage.get("outputTokens"));
        if (total <= 0L && inTok <= 0L && outTok <= 0L) {
            return;
        }
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("kind", EVENT_KIND_TURN_USAGE);
        String cleanProvider = trimToNull(provider);
        String cleanModel = trimToNull(model);
        if (cleanProvider != null) {
            payload.put("provider", cleanProvider);
        }
        if (cleanModel != null) {
            payload.put("model", cleanModel);
        }
        if (durationMs > 0L) {
            payload.put("durationMs", Long.valueOf(durationMs));
        }
        payload.put("usage", new LinkedHashMap<String, Object>(usage));
        try {
            manager.appendEvent(sessionId, SessionEvent.builder()
                    .eventId(UUID.randomUUID().toString())
                    .sessionId(sessionId)
                    .runId(trimToNull(session.getRunId()))
                    .turnId(trimToNull(turnId))
                    .type(SessionEventType.TASK_UPDATED)
                    .timestamp(System.currentTimeMillis())
                    .summary("turn usage " + total + " tokens")
                    .payload(payload)
                    .build());
        } catch (Exception ignored) {
        }
    }

    @SuppressWarnings("unchecked")
    static boolean replayTurnUsageEvent(List<Map<String, Object>> entries,
                                        TrajectoryLedger ledger,
                                        SessionEvent ev) {
        if (ev == null || ev.getType() != SessionEventType.TASK_UPDATED || ev.getPayload() == null) {
            return false;
        }
        Map<String, Object> payload = ev.getPayload();
        if (!EVENT_KIND_TURN_USAGE.equals(trimToNull(payload.get("kind")))) {
            return false;
        }
        Object rawUsage = payload.get("usage");
        if (!(rawUsage instanceof Map)) {
            return true;
        }
        Map<String, Object> usage = new LinkedHashMap<String, Object>((Map<String, Object>) rawUsage);
        String provider = trimToNull(payload.get("provider"));
        String model = trimToNull(payload.get("model"));
        long durationMs = asLong(payload.get("durationMs"));
        attachTurnUsageToEntries(entries, ev.getTurnId(), provider, model, durationMs, usage);
        if (ledger != null) {
            long inTok = asLong(usage.get("inputTokens"));
            long outTok = asLong(usage.get("outputTokens"));
            long totalTok = asLong(usage.get("totalTokens"));
            long cacheRead = asLong(usage.get("cacheReadTokens"));
            long reasoning = asLong(usage.get("reasoningTokens"));
            ledger.recordTurnUsage(
                    inTok > 0L ? Long.valueOf(inTok) : null,
                    outTok > 0L ? Long.valueOf(outTok) : null,
                    totalTok > 0L ? Long.valueOf(totalTok) : null,
                    cacheRead > 0L ? Long.valueOf(cacheRead) : null,
                    reasoning > 0L ? Long.valueOf(reasoning) : null
            );
        }
        return true;
    }

    static long asLong(Object value) {
        if (value instanceof Number) {
            return Math.max(0L, ((Number) value).longValue());
        }
        if (value != null) {
            try {
                return Math.max(0L, Long.parseLong(String.valueOf(value).trim()));
            } catch (NumberFormatException ignored) {
            }
        }
        return 0L;
    }

    private static String trimToNull(Object value) {
        if (value == null) {
            return null;
        }
        String s = String.valueOf(value).trim();
        return s.isEmpty() ? null : s;
    }
}

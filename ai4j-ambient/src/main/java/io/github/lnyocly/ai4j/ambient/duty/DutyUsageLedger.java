package io.github.lnyocly.ai4j.ambient.duty;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Thread-safe, optionally disk-persisted ledger tracking 24/7 Duty Agent daily usage
 * (runs, tokens, estimated cost USD), per-schedule circuit-breaker states, and structured
 * {@link DutyBriefingItem} summaries ready to roll up into the Needs You inbox.
 */
public class DutyUsageLedger {

    public static final int MAX_BRIEFING_ITEMS = 200;
    public static final int MAX_RETAINED_DAYS = 14;

    public enum ScheduleCircuitStatus {
        HEALTHY,
        PAUSED_CIRCUIT_OPEN
    }

    public enum BriefingSeverity {
        INFO,
        WARNING,
        CRITICAL
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class DailyUsage {
        private String dateKey;
        private int runs;
        private long tokens;
        private double costUsd;
        private long lastRecordedAtEpochMs;
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ScheduleCircuitState {
        private String scheduleId;
        private String scheduleName;
        @Builder.Default
        private ScheduleCircuitStatus status = ScheduleCircuitStatus.HEALTHY;
        private int consecutiveFailures;
        private long totalFailures;
        private long totalSuccesses;
        private String lastFailureReason;
        private long lastFailureAtEpochMs;
        private long openedAtEpochMs;
        private String lastResetBy;
        private long lastResetAtEpochMs;
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class DutyBriefingItem {
        private String itemId;
        private String scheduleId;
        private String scheduleName;
        @Builder.Default
        private BriefingSeverity severity = BriefingSeverity.INFO;
        private String code;
        private String title;
        private String summary;
        private boolean requiresHumanAction;
        private long occurredAtEpochMs;
        @Builder.Default
        private Map<String, Object> metadata = new LinkedHashMap<String, Object>();
    }

    @Data
    @NoArgsConstructor
    static class PersistedState {
        private DutyGuardrailPolicy policy;
        private Map<String, DailyUsage> globalUsageByDay = new LinkedHashMap<String, DailyUsage>();
        private Map<String, Map<String, DailyUsage>> scheduleUsageByDay = new LinkedHashMap<String, Map<String, DailyUsage>>();
        private Map<String, ScheduleCircuitState> circuits = new LinkedHashMap<String, ScheduleCircuitState>();
        private List<DutyBriefingItem> briefings = new ArrayList<DutyBriefingItem>();
    }

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
            .enable(SerializationFeature.INDENT_OUTPUT);

    private final Path stateFile;
    private final Map<String, DailyUsage> globalUsageByDay = new LinkedHashMap<String, DailyUsage>();
    private final Map<String, Map<String, DailyUsage>> scheduleUsageByDay =
            new LinkedHashMap<String, Map<String, DailyUsage>>();
    private final Map<String, ScheduleCircuitState> circuits = new LinkedHashMap<String, ScheduleCircuitState>();
    private final List<DutyBriefingItem> briefings = new ArrayList<DutyBriefingItem>();
    private DutyGuardrailPolicy persistedPolicy;

    public DutyUsageLedger() {
        this(null);
    }

    public DutyUsageLedger(Path stateFile) {
        this.stateFile = stateFile == null ? null : stateFile.toAbsolutePath().normalize();
        loadIfPresent();
    }

    public Path getStateFile() {
        return stateFile;
    }

    public synchronized DutyGuardrailPolicy getPersistedPolicy() {
        return persistedPolicy == null ? null : persistedPolicy.copy();
    }

    public synchronized void setPersistedPolicy(DutyGuardrailPolicy policy) {
        this.persistedPolicy = policy == null ? null : policy.copy();
        saveQuietly();
    }

    public synchronized DailyUsage getGlobalUsage(String dateKey) {
        DailyUsage u = globalUsageByDay.get(dateKey);
        return u == null
                ? DailyUsage.builder().dateKey(dateKey).build()
                : u.toBuilder().build();
    }

    public synchronized DailyUsage getScheduleUsage(String dateKey, String scheduleId) {
        Map<String, DailyUsage> bySchedule = scheduleUsageByDay.get(dateKey);
        DailyUsage u = bySchedule == null ? null : bySchedule.get(scheduleId);
        return u == null
                ? DailyUsage.builder().dateKey(dateKey).build()
                : u.toBuilder().build();
    }

    public synchronized Map<String, DailyUsage> getAllScheduleUsageForDay(String dateKey) {
        Map<String, DailyUsage> bySchedule = scheduleUsageByDay.get(dateKey);
        if (bySchedule == null || bySchedule.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, DailyUsage> copy = new LinkedHashMap<String, DailyUsage>();
        for (Map.Entry<String, DailyUsage> entry : bySchedule.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                copy.put(entry.getKey(), entry.getValue().toBuilder().build());
            }
        }
        return copy;
    }

    public synchronized DailyUsage recordUsage(String dateKey,
                                             String scheduleId,
                                             int runsDelta,
                                             long tokensDelta,
                                             double costUsdDelta,
                                             long nowEpochMs) {
        long safeTokens = Math.max(0L, tokensDelta);
        double safeCost = Math.max(0.0d, costUsdDelta);
        int safeRuns = Math.max(0, runsDelta);

        DailyUsage global = globalUsageByDay.get(dateKey);
        if (global == null) {
            global = DailyUsage.builder().dateKey(dateKey).build();
            globalUsageByDay.put(dateKey, global);
        }
        global.setRuns(global.getRuns() + safeRuns);
        global.setTokens(global.getTokens() + safeTokens);
        global.setCostUsd(global.getCostUsd() + safeCost);
        global.setLastRecordedAtEpochMs(nowEpochMs);

        Map<String, DailyUsage> bySchedule = scheduleUsageByDay.get(dateKey);
        if (bySchedule == null) {
            bySchedule = new LinkedHashMap<String, DailyUsage>();
            scheduleUsageByDay.put(dateKey, bySchedule);
        }
        DailyUsage sched = bySchedule.get(scheduleId);
        if (sched == null) {
            sched = DailyUsage.builder().dateKey(dateKey).build();
            bySchedule.put(scheduleId, sched);
        }
        sched.setRuns(sched.getRuns() + safeRuns);
        sched.setTokens(sched.getTokens() + safeTokens);
        sched.setCostUsd(sched.getCostUsd() + safeCost);
        sched.setLastRecordedAtEpochMs(nowEpochMs);

        pruneOldDaysLocked();
        saveQuietly();
        return sched.toBuilder().build();
    }

    public synchronized ScheduleCircuitState getCircuitState(String scheduleId) {
        ScheduleCircuitState st = circuits.get(scheduleId);
        if (st == null) {
            return ScheduleCircuitState.builder()
                    .scheduleId(scheduleId)
                    .status(ScheduleCircuitStatus.HEALTHY)
                    .build();
        }
        return st.toBuilder().build();
    }

    public synchronized Map<String, ScheduleCircuitState> listCircuitStates() {
        Map<String, ScheduleCircuitState> out = new LinkedHashMap<String, ScheduleCircuitState>();
        for (Map.Entry<String, ScheduleCircuitState> entry : circuits.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                out.put(entry.getKey(), entry.getValue().toBuilder().build());
            }
        }
        return out;
    }

    public synchronized ScheduleCircuitState saveCircuitState(ScheduleCircuitState state) {
        if (state == null || state.getScheduleId() == null) {
            throw new IllegalArgumentException("circuit state and scheduleId are required");
        }
        ScheduleCircuitState copy = state.toBuilder().build();
        circuits.put(copy.getScheduleId(), copy);
        saveQuietly();
        return copy.toBuilder().build();
    }

    public synchronized DutyBriefingItem appendBriefing(DutyBriefingItem item) {
        if (item == null) {
            return null;
        }
        DutyBriefingItem copy = item.toBuilder()
                .itemId(item.getItemId() == null || item.getItemId().trim().isEmpty()
                        ? "duty_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12)
                        : item.getItemId().trim())
                .metadata(item.getMetadata() == null
                        ? new LinkedHashMap<String, Object>()
                        : new LinkedHashMap<String, Object>(item.getMetadata()))
                .build();
        briefings.add(copy);
        while (briefings.size() > MAX_BRIEFING_ITEMS) {
            briefings.remove(0);
        }
        saveQuietly();
        return copy.toBuilder()
                .metadata(new LinkedHashMap<String, Object>(copy.getMetadata()))
                .build();
    }

    public synchronized List<DutyBriefingItem> listBriefings(boolean needsYouOnly) {
        List<DutyBriefingItem> out = new ArrayList<DutyBriefingItem>();
        for (int i = briefings.size() - 1; i >= 0; i--) {
            DutyBriefingItem item = briefings.get(i);
            if (needsYouOnly && !item.isRequiresHumanAction()) {
                continue;
            }
            out.add(item.toBuilder()
                    .metadata(item.getMetadata() == null
                            ? new LinkedHashMap<String, Object>()
                            : new LinkedHashMap<String, Object>(item.getMetadata()))
                    .build());
        }
        return out;
    }

    public synchronized void resolveNeedsYouForSchedule(String scheduleId, String code) {
        if (scheduleId == null) {
            return;
        }
        boolean changed = false;
        for (DutyBriefingItem item : briefings) {
            if (item == null || !item.isRequiresHumanAction()) {
                continue;
            }
            if (scheduleId.equals(item.getScheduleId())
                    && (code == null || code.equals(item.getCode()))) {
                item.setRequiresHumanAction(false);
                changed = true;
            }
        }
        if (changed) {
            saveQuietly();
        }
    }

    public synchronized void resolveGlobalPauseNeedsYou() {
        boolean changed = false;
        for (DutyBriefingItem item : briefings) {
            if (item != null && item.isRequiresHumanAction()
                    && DutyCircuitBreakerService.CODE_GLOBAL_DUTY_PAUSED.equals(item.getCode())) {
                item.setRequiresHumanAction(false);
                changed = true;
            }
        }
        if (changed) {
            saveQuietly();
        }
    }

    private void pruneOldDaysLocked() {
        while (globalUsageByDay.size() > MAX_RETAINED_DAYS) {
            String oldest = globalUsageByDay.keySet().iterator().next();
            globalUsageByDay.remove(oldest);
            scheduleUsageByDay.remove(oldest);
        }
    }

    private synchronized void loadIfPresent() {
        if (stateFile == null || !Files.isRegularFile(stateFile)) {
            return;
        }
        try {
            byte[] bytes = Files.readAllBytes(stateFile);
            if (bytes.length == 0) {
                return;
            }
            PersistedState loaded = MAPPER.readValue(new String(bytes, StandardCharsets.UTF_8), PersistedState.class);
            if (loaded == null) {
                return;
            }
            if (loaded.getPolicy() != null) {
                this.persistedPolicy = loaded.getPolicy().copy();
            }
            if (loaded.getGlobalUsageByDay() != null) {
                this.globalUsageByDay.putAll(loaded.getGlobalUsageByDay());
            }
            if (loaded.getScheduleUsageByDay() != null) {
                this.scheduleUsageByDay.putAll(loaded.getScheduleUsageByDay());
            }
            if (loaded.getCircuits() != null) {
                this.circuits.putAll(loaded.getCircuits());
            }
            if (loaded.getBriefings() != null) {
                this.briefings.addAll(loaded.getBriefings());
            }
        } catch (IOException | RuntimeException ignored) {
            // Preserve fail-closed empty defaults if persisted state is unreadable.
        }
    }

    private void saveQuietly() {
        if (stateFile == null) {
            return;
        }
        try {
            Path parent = stateFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            PersistedState snapshot = new PersistedState();
            snapshot.setPolicy(this.persistedPolicy == null ? null : this.persistedPolicy.copy());
            snapshot.setGlobalUsageByDay(new LinkedHashMap<String, DailyUsage>(this.globalUsageByDay));
            snapshot.setScheduleUsageByDay(new LinkedHashMap<String, Map<String, DailyUsage>>(this.scheduleUsageByDay));
            snapshot.setCircuits(new LinkedHashMap<String, ScheduleCircuitState>(this.circuits));
            snapshot.setBriefings(new ArrayList<DutyBriefingItem>(this.briefings));

            byte[] payload = MAPPER.writeValueAsBytes(snapshot);
            Path fileName = stateFile.getFileName();
            if (fileName == null) {
                return;
            }
            Path tmp = stateFile.resolveSibling(fileName.toString() + ".tmp");
            Files.write(tmp, payload);
            try {
                Files.move(tmp, stateFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicUnsupported) {
                Files.move(tmp, stateFile, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ignored) {
            // In-memory state stays authoritative; disk persistence is best-effort.
        }
    }
}

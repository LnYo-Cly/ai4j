package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Persistent daily &amp; rolling hourly token &amp; cost usage aggregator ({@code ~/.ai4j/stats/daily-usage.json})
 * powering {@code GET /stats/heatmap?days=371}.
 */
final class DailyUsageStatsStore {

    private static final DateTimeFormatter DAY_FMT = DateTimeFormatter.ISO_LOCAL_DATE;
    private static final DateTimeFormatter HOUR_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH");
    private static final int MAX_HEATMAP_DAYS = 371;
    private static final int RETAINED_HOURS = 72;

    static final class ModelBucket {
        long totalTokens;
        long inputTokens;
        long outputTokens;
        long cacheReadTokens;
        int turns;
        double estimatedCostUsd;

        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("totalTokens", Long.valueOf(totalTokens));
            m.put("inputTokens", Long.valueOf(inputTokens));
            m.put("outputTokens", Long.valueOf(outputTokens));
            m.put("cacheReadTokens", Long.valueOf(cacheReadTokens));
            m.put("turns", Integer.valueOf(turns));
            m.put("estimatedCostUsd", Double.valueOf(roundUsd(estimatedCostUsd)));
            return m;
        }
    }

    static final class DayBucket {
        final String date;
        long totalTokens;
        long inputTokens;
        long outputTokens;
        long cacheReadTokens;
        int turns;
        double estimatedCostUsd;
        final Map<String, ModelBucket> byModel = new LinkedHashMap<String, ModelBucket>();

        DayBucket(String date) {
            this.date = date;
        }

        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("date", date);
            m.put("totalTokens", Long.valueOf(totalTokens));
            m.put("inputTokens", Long.valueOf(inputTokens));
            m.put("outputTokens", Long.valueOf(outputTokens));
            m.put("cacheReadTokens", Long.valueOf(cacheReadTokens));
            m.put("turns", Integer.valueOf(turns));
            m.put("estimatedCostUsd", Double.valueOf(roundUsd(estimatedCostUsd)));
            Map<String, Object> modelsMap = new LinkedHashMap<String, Object>();
            for (Map.Entry<String, ModelBucket> e : byModel.entrySet()) {
                modelsMap.put(e.getKey(), e.getValue().toMap());
            }
            m.put("byModel", modelsMap);
            return m;
        }
    }

    private final Path statsFile;
    private final Object lock = new Object();
    private final Map<String, DayBucket> daysByDate = new TreeMap<String, DayBucket>();
    private final Map<String, DayBucket> hoursByKey = new TreeMap<String, DayBucket>();

    DailyUsageStatsStore() {
        this(Paths.get(System.getProperty("user.home", "."), ".ai4j", "stats", "daily-usage.json"));
    }

    DailyUsageStatsStore(Path statsFile) {
        this.statsFile = statsFile.toAbsolutePath().normalize();
        loadFromDisk();
    }

    void recordTurn(String modelId,
                    long inputTokens,
                    long outputTokens,
                    long cacheReadTokens,
                    double estimatedCostUsd) {
        recordTurn(LocalDateTime.now(), modelId, inputTokens, outputTokens, cacheReadTokens, estimatedCostUsd);
    }

    void recordTurn(LocalDate date,
                    String modelId,
                    long inputTokens,
                    long outputTokens,
                    long cacheReadTokens,
                    double estimatedCostUsd) {
        LocalDate effectiveDate = date == null ? LocalDate.now() : date;
        String dateKey = effectiveDate.format(DAY_FMT);
        synchronized (lock) {
            accumulateBucketLocked(daysByDate, dateKey, modelId, inputTokens, outputTokens, cacheReadTokens, estimatedCostUsd);
            saveToDiskLocked();
        }
    }

    void recordTurn(LocalDateTime timestamp,
                    String modelId,
                    long inputTokens,
                    long outputTokens,
                    long cacheReadTokens,
                    double estimatedCostUsd) {
        LocalDateTime effectiveTs = timestamp == null ? LocalDateTime.now() : timestamp;
        String dateKey = effectiveTs.toLocalDate().format(DAY_FMT);
        LocalDateTime hourSlot = effectiveTs.truncatedTo(ChronoUnit.HOURS);
        String hourKey = hourSlot.format(HOUR_FMT);
        String pruneBeforeKey = hourSlot.minusHours(RETAINED_HOURS).format(HOUR_FMT);

        synchronized (lock) {
            accumulateBucketLocked(daysByDate, dateKey, modelId, inputTokens, outputTokens, cacheReadTokens, estimatedCostUsd);
            accumulateBucketLocked(hoursByKey, hourKey, modelId, inputTokens, outputTokens, cacheReadTokens, estimatedCostUsd);
            pruneOldHoursLocked(pruneBeforeKey);
            saveToDiskLocked();
        }
    }

    private void accumulateBucketLocked(Map<String, DayBucket> targetMap,
                                        String key,
                                        String modelId,
                                        long inputTokens,
                                        long outputTokens,
                                        long cacheReadTokens,
                                        double estimatedCostUsd) {
        String safeModel = (modelId == null || modelId.trim().isEmpty()) ? "unknown" : modelId.trim();
        long safeIn = Math.max(0L, inputTokens);
        long safeOut = Math.max(0L, outputTokens);
        long safeCache = Math.max(0L, cacheReadTokens);
        long safeTotal = safeIn + safeOut;
        double safeCost = Math.max(0.0d, estimatedCostUsd);

        DayBucket bucket = targetMap.get(key);
        if (bucket == null) {
            bucket = new DayBucket(key);
            targetMap.put(key, bucket);
        }
        bucket.inputTokens += safeIn;
        bucket.outputTokens += safeOut;
        bucket.cacheReadTokens += safeCache;
        bucket.totalTokens += safeTotal;
        bucket.turns += 1;
        bucket.estimatedCostUsd += safeCost;

        ModelBucket mb = bucket.byModel.get(safeModel);
        if (mb == null) {
            mb = new ModelBucket();
            bucket.byModel.put(safeModel, mb);
        }
        mb.inputTokens += safeIn;
        mb.outputTokens += safeOut;
        mb.cacheReadTokens += safeCache;
        mb.totalTokens += safeTotal;
        mb.turns += 1;
        mb.estimatedCostUsd += safeCost;
    }

    private void pruneOldHoursLocked(String pruneBeforeKey) {
        Iterator<Map.Entry<String, DayBucket>> it = hoursByKey.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, DayBucket> e = it.next();
            if (e.getKey().compareTo(pruneBeforeKey) < 0) {
                it.remove();
            }
        }
    }

    Map<String, Object> buildHeatmap(int requestedDays) {
        return buildHeatmap(LocalDateTime.now(), requestedDays);
    }

    Map<String, Object> buildHeatmap(LocalDate today, int requestedDays) {
        LocalDate effectiveDate = today == null ? LocalDate.now() : today;
        return buildHeatmap(effectiveDate.atTime(23, 0), requestedDays);
    }

    Map<String, Object> buildHeatmap(LocalDateTime now, int requestedDays) {
        int daysCount = Math.max(1, Math.min(MAX_HEATMAP_DAYS, requestedDays <= 0 ? MAX_HEATMAP_DAYS : requestedDays));
        LocalDateTime effectiveNow = now == null ? LocalDateTime.now() : now;
        LocalDate endDate = effectiveNow.toLocalDate();
        LocalDate startDate = endDate.minusDays(daysCount - 1L);
        LocalDate start30d = endDate.minusDays(29L);

        synchronized (lock) {
            List<Map<String, Object>> daysList = new ArrayList<Map<String, Object>>(daysCount);
            String peakDate = null;
            long peakTokens = 0L;
            long totalTokens30d = 0L;
            double totalCost30dUsd = 0.0d;

            for (int i = 0; i < daysCount; i++) {
                LocalDate cur = startDate.plusDays(i);
                String key = cur.format(DAY_FMT);
                DayBucket existing = daysByDate.get(key);
                Map<String, Object> row;
                if (existing != null) {
                    row = existing.toMap();
                    if (existing.totalTokens > peakTokens) {
                        peakTokens = existing.totalTokens;
                        peakDate = key;
                    }
                    if (!cur.isBefore(start30d) && !cur.isAfter(endDate)) {
                        totalTokens30d += existing.totalTokens;
                        totalCost30dUsd += existing.estimatedCostUsd;
                    }
                } else {
                    row = new DayBucket(key).toMap();
                }
                daysList.add(row);
            }

            List<Map<String, Object>> allDaysList = new ArrayList<Map<String, Object>>();
            for (DayBucket bucket : daysByDate.values()) {
                if (bucket.totalTokens > 0L || bucket.turns > 0) {
                    allDaysList.add(bucket.toMap());
                }
            }

            Map<String, Object> rolling24h = buildRolling24hLocked(effectiveNow);
            int streakDays = computeStreakLocked(endDate);

            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("days", daysList);
            out.put("allDays", allDaysList);
            out.put("rolling24h", rolling24h);
            out.put("streakDays", Integer.valueOf(streakDays));
            out.put("peakDate", peakDate == null ? "" : peakDate);
            out.put("peakTokens", Long.valueOf(peakTokens));
            out.put("totalTokens30d", Long.valueOf(totalTokens30d));
            out.put("totalCost30dUsd", Double.valueOf(roundUsd(totalCost30dUsd)));
            return out;
        }
    }

    private Map<String, Object> buildRolling24hLocked(LocalDateTime now) {
        LocalDateTime endHour = now.truncatedTo(ChronoUnit.HOURS);
        LocalDateTime startHour = endHour.minusHours(23L);

        long totalTokens = 0L;
        long inputTokens = 0L;
        long outputTokens = 0L;
        long cacheReadTokens = 0L;
        int turns = 0;
        double estimatedCostUsd = 0.0d;
        Map<String, ModelBucket> mergedModels = new LinkedHashMap<String, ModelBucket>();
        List<Map<String, Object>> activeHours = new ArrayList<Map<String, Object>>();

        for (int i = 0; i < 24; i++) {
            String key = startHour.plusHours(i).format(HOUR_FMT);
            DayBucket hb = hoursByKey.get(key);
            if (hb == null || (hb.totalTokens <= 0L && hb.turns <= 0)) {
                continue;
            }
            totalTokens += hb.totalTokens;
            inputTokens += hb.inputTokens;
            outputTokens += hb.outputTokens;
            cacheReadTokens += hb.cacheReadTokens;
            turns += hb.turns;
            estimatedCostUsd += hb.estimatedCostUsd;

            for (Map.Entry<String, ModelBucket> me : hb.byModel.entrySet()) {
                ModelBucket src = me.getValue();
                ModelBucket dst = mergedModels.get(me.getKey());
                if (dst == null) {
                    dst = new ModelBucket();
                    mergedModels.put(me.getKey(), dst);
                }
                dst.totalTokens += src.totalTokens;
                dst.inputTokens += src.inputTokens;
                dst.outputTokens += src.outputTokens;
                dst.cacheReadTokens += src.cacheReadTokens;
                dst.turns += src.turns;
                dst.estimatedCostUsd += src.estimatedCostUsd;
            }

            Map<String, Object> hRow = hb.toMap();
            hRow.remove("date");
            hRow.put("hour", key);
            activeHours.add(hRow);
        }

        Map<String, Object> byModelOut = new LinkedHashMap<String, Object>();
        for (Map.Entry<String, ModelBucket> e : mergedModels.entrySet()) {
            byModelOut.put(e.getKey(), e.getValue().toMap());
        }

        Map<String, Object> rolling = new LinkedHashMap<String, Object>();
        rolling.put("totalTokens", Long.valueOf(totalTokens));
        rolling.put("inputTokens", Long.valueOf(inputTokens));
        rolling.put("outputTokens", Long.valueOf(outputTokens));
        rolling.put("cacheReadTokens", Long.valueOf(cacheReadTokens));
        rolling.put("turns", Integer.valueOf(turns));
        rolling.put("estimatedCostUsd", Double.valueOf(roundUsd(estimatedCostUsd)));
        rolling.put("byModel", byModelOut);
        rolling.put("hours", activeHours);
        rolling.put("hasHourlyData", Boolean.valueOf(!hoursByKey.isEmpty()));
        return rolling;
    }

    private int computeStreakLocked(LocalDate endDate) {
        LocalDate cursor = endDate;
        DayBucket todayBucket = daysByDate.get(cursor.format(DAY_FMT));
        if (todayBucket == null || (todayBucket.turns <= 0 && todayBucket.totalTokens <= 0L)) {
            // Allow streak to continue if user was active yesterday and hasn't sent a turn yet today
            cursor = cursor.minusDays(1L);
        }
        int streak = 0;
        while (streak < 3660) {
            DayBucket b = daysByDate.get(cursor.format(DAY_FMT));
            if (b == null || (b.turns <= 0 && b.totalTokens <= 0L)) {
                break;
            }
            streak++;
            cursor = cursor.minusDays(1L);
        }
        return streak;
    }

    private void loadFromDisk() {
        synchronized (lock) {
            if (!Files.isRegularFile(statsFile)) {
                return;
            }
            try {
                ObjectNode root = CliJson.parseObject(Files.readAllBytes(statsFile));
                if (root == null) {
                    return;
                }
                JsonNode daysNode = root.has("days") && root.get("days").isObject() ? root.get("days") : root;
                loadBucketMapLocked(daysNode, daysByDate);
                if (root.has("hours") && root.get("hours").isObject()) {
                    loadBucketMapLocked(root.get("hours"), hoursByKey);
                }
            } catch (IOException | RuntimeException ignored) {
            }
        }
    }

    private void loadBucketMapLocked(JsonNode mapNode, Map<String, DayBucket> target) {
        Iterator<Map.Entry<String, JsonNode>> it = mapNode.fields();
        while (it.hasNext()) {
            Map.Entry<String, JsonNode> e = it.next();
            if (!e.getValue().isObject()) {
                continue;
            }
            String key = e.getKey();
            ObjectNode obj = (ObjectNode) e.getValue();
            DayBucket b = new DayBucket(key);
            b.totalTokens = longVal(obj.get("totalTokens"));
            b.inputTokens = longVal(obj.get("inputTokens"));
            b.outputTokens = longVal(obj.get("outputTokens"));
            b.cacheReadTokens = longVal(obj.get("cacheReadTokens"));
            b.turns = intVal(obj.get("turns"));
            b.estimatedCostUsd = doubleVal(obj.get("estimatedCostUsd"));
            JsonNode byModelNode = obj.get("byModel");
            if (byModelNode != null && byModelNode.isObject()) {
                Iterator<Map.Entry<String, JsonNode>> mit = byModelNode.fields();
                while (mit.hasNext()) {
                    Map.Entry<String, JsonNode> me = mit.next();
                    if (!me.getValue().isObject()) {
                        continue;
                    }
                    ObjectNode mo = (ObjectNode) me.getValue();
                    ModelBucket mb = new ModelBucket();
                    mb.totalTokens = longVal(mo.get("totalTokens"));
                    mb.inputTokens = longVal(mo.get("inputTokens"));
                    mb.outputTokens = longVal(mo.get("outputTokens"));
                    mb.cacheReadTokens = longVal(mo.get("cacheReadTokens"));
                    mb.turns = intVal(mo.get("turns"));
                    mb.estimatedCostUsd = doubleVal(mo.get("estimatedCostUsd"));
                    b.byModel.put(me.getKey(), mb);
                }
            }
            target.put(key, b);
        }
    }

    private void saveToDiskLocked() {
        try {
            Path parent = statsFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Map<String, Object> daysPayload = new LinkedHashMap<String, Object>();
            for (Map.Entry<String, DayBucket> e : daysByDate.entrySet()) {
                daysPayload.put(e.getKey(), e.getValue().toMap());
            }
            Map<String, Object> hoursPayload = new LinkedHashMap<String, Object>();
            for (Map.Entry<String, DayBucket> e : hoursByKey.entrySet()) {
                hoursPayload.put(e.getKey(), e.getValue().toMap());
            }
            Map<String, Object> wrapper = new LinkedHashMap<String, Object>();
            wrapper.put("version", Integer.valueOf(1));
            wrapper.put("days", daysPayload);
            wrapper.put("hours", hoursPayload);
            Files.write(statsFile, CliJson.toPrettyJsonBytes(wrapper));
        } catch (IOException ignored) {
        }
    }

    private static long longVal(JsonNode n) {
        return n != null && n.isNumber() ? Math.max(0L, n.asLong(0L)) : 0L;
    }

    private static int intVal(JsonNode n) {
        return n != null && n.isNumber() ? Math.max(0, n.asInt(0)) : 0;
    }

    private static double doubleVal(JsonNode n) {
        return n != null && n.isNumber() ? Math.max(0.0d, n.asDouble(0.0d)) : 0.0d;
    }

    private static double roundUsd(double v) {
        return Math.round(v * 1_000_000.0d) / 1_000_000.0d;
    }
}

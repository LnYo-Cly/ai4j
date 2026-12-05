package io.github.lnyocly.ai4j.cli.rpc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.lnyocly.ai4j.cli.CliJson;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Persistent daily token &amp; cost usage aggregator ({@code ~/.ai4j/stats/daily-usage.json})
 * powering {@code GET /stats/heatmap?days=182}.
 */
final class DailyUsageStatsStore {

    private static final DateTimeFormatter DAY_FMT = DateTimeFormatter.ISO_LOCAL_DATE;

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
        recordTurn(LocalDate.now(), modelId, inputTokens, outputTokens, cacheReadTokens, estimatedCostUsd);
    }

    void recordTurn(LocalDate date,
                    String modelId,
                    long inputTokens,
                    long outputTokens,
                    long cacheReadTokens,
                    double estimatedCostUsd) {
        LocalDate effectiveDate = date == null ? LocalDate.now() : date;
        String dateKey = effectiveDate.format(DAY_FMT);
        String safeModel = (modelId == null || modelId.trim().isEmpty()) ? "unknown" : modelId.trim();
        long safeIn = Math.max(0L, inputTokens);
        long safeOut = Math.max(0L, outputTokens);
        long safeCache = Math.max(0L, cacheReadTokens);
        long safeTotal = safeIn + safeOut;
        double safeCost = Math.max(0.0d, estimatedCostUsd);

        synchronized (lock) {
            DayBucket bucket = daysByDate.get(dateKey);
            if (bucket == null) {
                bucket = new DayBucket(dateKey);
                daysByDate.put(dateKey, bucket);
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

            saveToDiskLocked();
        }
    }

    Map<String, Object> buildHeatmap(int requestedDays) {
        return buildHeatmap(LocalDate.now(), requestedDays);
    }

    Map<String, Object> buildHeatmap(LocalDate today, int requestedDays) {
        int daysCount = Math.max(1, Math.min(366, requestedDays <= 0 ? 182 : requestedDays));
        LocalDate endDate = today == null ? LocalDate.now() : today;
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

            int streakDays = computeStreakLocked(endDate);

            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("days", daysList);
            out.put("streakDays", Integer.valueOf(streakDays));
            out.put("peakDate", peakDate == null ? "" : peakDate);
            out.put("peakTokens", Long.valueOf(peakTokens));
            out.put("totalTokens30d", Long.valueOf(totalTokens30d));
            out.put("totalCost30dUsd", Double.valueOf(roundUsd(totalCost30dUsd)));
            return out;
        }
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
                Iterator<Map.Entry<String, JsonNode>> it = daysNode.fields();
                while (it.hasNext()) {
                    Map.Entry<String, JsonNode> e = it.next();
                    if (!e.getValue().isObject()) {
                        continue;
                    }
                    String dateKey = e.getKey();
                    ObjectNode obj = (ObjectNode) e.getValue();
                    DayBucket b = new DayBucket(dateKey);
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
                    daysByDate.put(dateKey, b);
                }
            } catch (IOException | RuntimeException ignored) {
            }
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
            Map<String, Object> wrapper = new LinkedHashMap<String, Object>();
            wrapper.put("version", Integer.valueOf(1));
            wrapper.put("days", daysPayload);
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

package io.github.lnyocly.ai4j.ambient.schedule;

import io.github.lnyocly.ai4j.ambient.support.AmbientSupport;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic natural-language schedule planner for Chinese and English intents.
 *
 * <p>Translates operator intents (for example, {@code "每天凌晨两点检查订单服务，失败时告诉我"})
 * into a structured read-only {@link SchedulePlanProposal} with IANA timezone, cron expression,
 * computed first-run timestamp, explicit host assignment (or {@link #UNASSIGNED_HOST} with
 * {@code canRun=false}), D22 non-monetary quotas, and an A2UI v1.0 suggestion card payload.</p>
 */
public class NaturalLanguageSchedulePlanner {

    public static final String UNASSIGNED_HOST = "UNASSIGNED_HOST";
    public static final String DEFAULT_TIME_ZONE = "Asia/Shanghai";
    public static final String A2UI_VERSION = "1.0";
    public static final String A2UI_STUDIO_CATALOG_ID = "https://ai4j.dev/a2ui/catalogs/studio/v1.0";

    public static final int DEFAULT_MAX_RUNS_PER_DAY = 12;
    public static final int DEFAULT_MAX_DURATION_SECONDS = 300;
    public static final int DEFAULT_MAX_CONCURRENCY = 1;

    private static final DateTimeFormatter ISO_OFFSET_FMT = DateTimeFormatter.ISO_OFFSET_DATE_TIME;

    private static final Pattern CN_EVERY_MINUTES = Pattern.compile("每(?:隔)?\\s*(\\d{1,3})\\s*分钟");
    private static final Pattern EN_EVERY_MINUTES = Pattern.compile("every\\s+(\\d{1,3})\\s*(?:min|mins|minute|minutes)", Pattern.CASE_INSENSITIVE);
    private static final Pattern CN_EVERY_HOURS = Pattern.compile("每(?:隔)?\\s*(\\d{1,2})\\s*小时");
    private static final Pattern EN_EVERY_HOURS = Pattern.compile("every\\s+(\\d{1,2})\\s*(?:hr|hrs|hour|hours)", Pattern.CASE_INSENSITIVE);
    private static final Pattern HH_MM_PATTERN = Pattern.compile("(?:at\\s+|在\\s*)?(\\d{1,2})\\s*[:：]\\s*(\\d{2})(?:\\s*(am|pm))?", Pattern.CASE_INSENSITIVE);
    private static final Pattern EN_HOUR_AMPM = Pattern.compile("\\bat\\s+(\\d{1,2})(?:\\s*(am|pm))\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern CN_TIME_PATTERN = Pattern.compile("(凌晨|早上|上午|中午|下午|晚上|晚间)?\\s*([零〇一二两三四五六七八九十\\d]{1,3})\\s*点(?:\\s*(半|[零〇一二三四五六七八九十\\d]{1,3}\\s*分?))?");
    private static final Pattern CN_TARGET_PATTERN = Pattern.compile("(?:检查|巡检|监控|验证|测试|排查|扫描)\\s*([\\u4e00-\\u9fa5A-Za-z0-9._-]{2,40})");
    private static final Pattern EN_TARGET_PATTERN = Pattern.compile("(?:check|inspect|monitor|verify|test|audit)\\s+([A-Za-z0-9._-]{2,40})", Pattern.CASE_INSENSITIVE);

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PlanningRequest {
        private String intent;
        private String projectId;
        private String timeZone;
        private List<String> availableHostIds;
        private String preferredHostId;
        private List<String> defaultNotifyTargets;
        private Integer maxRunsPerDay;
        private Integer maxDurationSeconds;
        private Integer maxConcurrency;
        private Instant now;
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SchedulePlanProposal {
        private String proposalId;
        private String name;
        private String originalIntent;
        private String projectId;
        private String timeZone;
        private String cronExpression;
        private String cadenceSummary;
        private String firstRunAt;
        private long firstRunAtEpochMs;
        @Builder.Default
        private List<String> nextRuns = new ArrayList<String>();
        @Builder.Default
        private String mode = "DETECT";
        @Builder.Default
        private List<String> allowedOperations = new ArrayList<String>();
        private boolean writeCapable;
        private String assignedHostId;
        private boolean canRun;
        private String hostWarning;
        private int maxRunsPerDay;
        private int maxDurationSeconds;
        private int maxConcurrency;
        @Builder.Default
        private List<String> notifyTargets = new ArrayList<String>();
        @Builder.Default
        private List<String> stopConditions = new ArrayList<String>();
        private String checkCommand;
        private Map<String, Object> a2uiSuggestionCard;
    }

    public SchedulePlanProposal plan(String naturalLanguageIntent,
                                     String projectId,
                                     String timeZone,
                                     List<String> availableHostIds) {
        return plan(PlanningRequest.builder()
                .intent(naturalLanguageIntent)
                .projectId(projectId)
                .timeZone(timeZone)
                .availableHostIds(availableHostIds)
                .build());
    }

    public SchedulePlanProposal plan(PlanningRequest request) {
        if (request == null || AmbientSupport.trimToNull(request.getIntent()) == null) {
            throw new IllegalArgumentException("Schedule natural-language intent must not be blank");
        }
        String intent = request.getIntent().trim();
        ZoneId zone = resolveZone(request.getTimeZone());
        Instant now = request.getNow() == null ? Instant.now() : request.getNow();

        ParsedCadence cadence = parseCadence(intent);
        List<ZonedDateTime> upcoming = computeUpcomingRuns(cadence, zone, now, 3);
        ZonedDateTime firstRun = upcoming.get(0);
        List<String> nextRunsIso = new ArrayList<String>();
        for (ZonedDateTime dt : upcoming) {
            nextRunsIso.add(ISO_OFFSET_FMT.format(dt));
        }

        String project = resolveProjectId(request.getProjectId(), intent);
        String name = buildPlanName(intent, project, cadence);

        // Default read-only operations boundary (writeCapable is strictly false for new proposals)
        List<String> allowedOps = resolveAllowedOperations(intent);
        String checkCommand = buildReadOnlyCheckCommand(project, intent);

        HostAssignment hostAssignment = resolveHost(request.getAvailableHostIds(), request.getPreferredHostId());

        int maxRunsPerDay = clampPositive(request.getMaxRunsPerDay(), DEFAULT_MAX_RUNS_PER_DAY, 1, 288);
        int maxDurationSeconds = clampPositive(request.getMaxDurationSeconds(), DEFAULT_MAX_DURATION_SECONDS, 10, 3600);
        int maxConcurrency = clampPositive(request.getMaxConcurrency(), DEFAULT_MAX_CONCURRENCY, 1, 8);

        List<String> notifyTargets = resolveNotifyTargets(intent, request.getDefaultNotifyTargets());
        List<String> stopConditions = buildStopConditions(intent, maxRunsPerDay, hostAssignment.canRun);
        String proposalId = "prop_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);

        SchedulePlanProposal proposal = SchedulePlanProposal.builder()
                .proposalId(proposalId)
                .name(name)
                .originalIntent(intent)
                .projectId(project)
                .timeZone(zone.getId())
                .cronExpression(cadence.cronExpression)
                .cadenceSummary(cadence.summary)
                .firstRunAt(ISO_OFFSET_FMT.format(firstRun))
                .firstRunAtEpochMs(firstRun.toInstant().toEpochMilli())
                .nextRuns(nextRunsIso)
                .mode("DETECT")
                .allowedOperations(allowedOps)
                .writeCapable(false)
                .assignedHostId(hostAssignment.hostId)
                .canRun(hostAssignment.canRun)
                .hostWarning(hostAssignment.warning)
                .maxRunsPerDay(maxRunsPerDay)
                .maxDurationSeconds(maxDurationSeconds)
                .maxConcurrency(maxConcurrency)
                .notifyTargets(notifyTargets)
                .stopConditions(stopConditions)
                .checkCommand(checkCommand)
                .build();
        proposal.setA2uiSuggestionCard(buildA2uiSuggestionCard(proposal));
        return proposal;
    }

    /**
     * Computes the next {@code count} trigger instants for a 5-field cron expression or {@code interval:<sec>}.
     */
    public static List<String> computeNextTriggerIso(String cronExpression, String timeZone, Instant now, int count) {
        ZoneId zone = resolveZone(timeZone);
        Instant base = now == null ? Instant.now() : now;
        int limit = Math.max(1, Math.min(10, count));
        List<String> out = new ArrayList<String>();
        String expr = AmbientSupport.trimToNull(cronExpression);
        if (expr == null) {
            expr = "0 2 * * *";
        }
        if (expr.startsWith("interval:")) {
            long secs = 1800L;
            try {
                secs = Math.max(60L, Long.parseLong(expr.substring("interval:".length()).trim()));
            } catch (NumberFormatException ignored) {
            }
            ZonedDateTime cursor = ZonedDateTime.ofInstant(base, zone);
            for (int i = 0; i < limit; i++) {
                cursor = cursor.plusSeconds(secs);
                out.add(ISO_OFFSET_FMT.format(cursor));
            }
            return out;
        }
        ParsedCadence parsed = parseCronExpression(expr);
        List<ZonedDateTime> runs = computeUpcomingRuns(parsed, zone, base, limit);
        for (ZonedDateTime dt : runs) {
            out.add(ISO_OFFSET_FMT.format(dt));
        }
        return out;
    }

    /**
     * Builds an A2UI v1.0 suggestion card envelope for interactive Desktop/Chat rendering.
     */
    public Map<String, Object> buildA2uiSuggestionCard(SchedulePlanProposal proposal) {
        String surfaceId = "schedule_proposal_" + proposal.getProposalId();
        List<Map<String, Object>> components = new ArrayList<Map<String, Object>>();

        Map<String, Object> root = new LinkedHashMap<String, Object>();
        root.put("id", "root");
        root.put("component", "Card");
        root.put("title", proposal.getName());
        root.put("children", Arrays.asList("meta_summary", "host_status", "quota_summary", "actions_row"));
        components.add(root);

        Map<String, Object> meta = new LinkedHashMap<String, Object>();
        meta.put("id", "meta_summary");
        meta.put("component", "Text");
        meta.put("text", "项目: " + proposal.getProjectId()
                + " | 时区: " + proposal.getTimeZone()
                + " | 首次运行: " + proposal.getFirstRunAt()
                + " | 权限: 只读 (" + String.join(", ", proposal.getAllowedOperations()) + ")");
        components.add(meta);

        Map<String, Object> host = new LinkedHashMap<String, Object>();
        host.put("id", "host_status");
        host.put("component", "Text");
        host.put("tone", proposal.isCanRun() ? "neutral" : "warning");
        host.put("text", proposal.isCanRun()
                ? "执行宿主: " + proposal.getAssignedHostId()
                : proposal.getHostWarning());
        components.add(host);

        Map<String, Object> quota = new LinkedHashMap<String, Object>();
        quota.put("id", "quota_summary");
        quota.put("component", "Text");
        quota.put("text", "配额上限: 每日 " + proposal.getMaxRunsPerDay()
                + " 次 · 单次最长 " + proposal.getMaxDurationSeconds() + " 秒");
        components.add(quota);

        Map<String, Object> actionsRow = new LinkedHashMap<String, Object>();
        actionsRow.put("id", "actions_row");
        actionsRow.put("component", "Row");
        actionsRow.put("children", Arrays.asList("btn_dry_run", "btn_modify", "btn_enable", "btn_cancel"));
        components.add(actionsRow);

        components.add(actionButton("btn_dry_run", "立即试跑 (Dry-Run)", "schedule.dry_run", "secondary"));
        components.add(actionButton("btn_modify", "修改", "schedule.modify", "ghost"));
        components.add(actionButton("btn_enable", "启用计划", "schedule.enable", "primary"));
        components.add(actionButton("btn_cancel", "取消", "schedule.cancel", "ghost"));

        Map<String, Object> dataModel = new LinkedHashMap<String, Object>();
        dataModel.put("proposalId", proposal.getProposalId());
        dataModel.put("name", proposal.getName());
        dataModel.put("projectId", proposal.getProjectId());
        dataModel.put("timeZone", proposal.getTimeZone());
        dataModel.put("cronExpression", proposal.getCronExpression());
        dataModel.put("firstRunAt", proposal.getFirstRunAt());
        dataModel.put("allowedOperations", proposal.getAllowedOperations());
        dataModel.put("writeCapable", Boolean.valueOf(proposal.isWriteCapable()));
        dataModel.put("assignedHostId", proposal.getAssignedHostId());
        dataModel.put("canRun", Boolean.valueOf(proposal.isCanRun()));
        dataModel.put("maxRunsPerDay", Integer.valueOf(proposal.getMaxRunsPerDay()));
        dataModel.put("maxDurationSeconds", Integer.valueOf(proposal.getMaxDurationSeconds()));
        dataModel.put("notifyTargets", proposal.getNotifyTargets());
        dataModel.put("stopConditions", proposal.getStopConditions());

        Map<String, Object> createSurface = new LinkedHashMap<String, Object>();
        createSurface.put("surfaceId", surfaceId);
        createSurface.put("catalogId", A2UI_STUDIO_CATALOG_ID);
        createSurface.put("rootId", "root");
        createSurface.put("title", proposal.getName());
        createSurface.put("components", components);
        createSurface.put("dataModel", dataModel);

        Map<String, Object> envelope = new LinkedHashMap<String, Object>();
        envelope.put("version", A2UI_VERSION);
        envelope.put("createSurface", createSurface);
        return envelope;
    }

    private static Map<String, Object> actionButton(String id, String label, String actionName, String variant) {
        Map<String, Object> btn = new LinkedHashMap<String, Object>();
        btn.put("id", id);
        btn.put("component", "Button");
        btn.put("label", label);
        btn.put("variant", variant);
        Map<String, Object> action = new LinkedHashMap<String, Object>();
        action.put("name", actionName);
        btn.put("action", action);
        return btn;
    }

    private static ZoneId resolveZone(String rawZone) {
        String trimmed = AmbientSupport.trimToNull(rawZone);
        if (trimmed != null) {
            try {
                return ZoneId.of(trimmed);
            } catch (Exception ignored) {
            }
        }
        return ZoneId.of(DEFAULT_TIME_ZONE);
    }

    private static HostAssignment resolveHost(List<String> availableHostIds, String preferredHostId) {
        List<String> valid = new ArrayList<String>();
        if (availableHostIds != null) {
            for (String h : availableHostIds) {
                String trimmed = AmbientSupport.trimToNull(h);
                if (trimmed != null && !UNASSIGNED_HOST.equalsIgnoreCase(trimmed)) {
                    valid.add(trimmed);
                }
            }
        }
        String preferred = AmbientSupport.trimToNull(preferredHostId);
        if (preferred != null && !UNASSIGNED_HOST.equalsIgnoreCase(preferred) && valid.contains(preferred)) {
            return new HostAssignment(preferred, true, null);
        }
        if (!valid.isEmpty()) {
            return new HostAssignment(valid.get(0), true, null);
        }
        return new HostAssignment(
                UNASSIGNED_HOST,
                false,
                "未分配可用宿主，保存后暂不会自动运行"
        );
    }

    private static String resolveProjectId(String explicitProjectId, String intent) {
        String trimmed = AmbientSupport.trimToNull(explicitProjectId);
        if (trimmed != null) {
            return trimmed;
        }
        Matcher cn = CN_TARGET_PATTERN.matcher(intent);
        if (cn.find()) {
            String raw = cn.group(1).replaceAll("[，。,；;].*$", "").trim();
            if (!raw.isEmpty()) {
                return raw;
            }
        }
        Matcher en = EN_TARGET_PATTERN.matcher(intent);
        if (en.find()) {
            String raw = en.group(1).trim();
            if (!raw.isEmpty()) {
                return raw;
            }
        }
        return "default-project";
    }

    private static String buildPlanName(String intent, String project, ParsedCadence cadence) {
        boolean hasCjk = containsCjk(intent);
        if (hasCjk) {
            return project + " 定时只读巡检 (" + cadence.summary + ")";
        }
        return project + " Scheduled Read-Only Check (" + cadence.summary + ")";
    }

    private static List<String> resolveAllowedOperations(String intent) {
        Set<String> ops = new LinkedHashSet<String>();
        ops.add("RUN_SPECIFIED_TESTS");
        ops.add("READ_LOGS");
        String lower = intent.toLowerCase(Locale.ROOT);
        if (lower.contains("health") || lower.contains("status") || intent.contains("健康") || intent.contains("状态")) {
            ops.add("CHECK_SERVICE_HEALTH");
        }
        if (lower.contains("metric") || intent.contains("指标") || intent.contains("延迟")) {
            ops.add("READ_METRICS");
        }
        return new ArrayList<String>(ops);
    }

    private static String buildReadOnlyCheckCommand(String project, String intent) {
        String safeProj = project.replaceAll("[^\\u4e00-\\u9fa5A-Za-z0-9._-]", "-");
        if (intent.toLowerCase(Locale.ROOT).contains("test") || intent.contains("测试") || intent.contains("回归")) {
            return "verify --readonly --project " + safeProj + " --tests";
        }
        return "inspect --readonly --project " + safeProj + " --logs";
    }

    private static List<String> resolveNotifyTargets(String intent, List<String> defaults) {
        Set<String> targets = new LinkedHashSet<String>();
        String lower = intent.toLowerCase(Locale.ROOT);
        if (intent.contains("飞书") || lower.contains("feishu") || lower.contains("lark")) {
            targets.add("feishu");
        }
        if (intent.contains("钉钉") || lower.contains("dingtalk")) {
            targets.add("dingtalk");
        }
        if (lower.contains("telegram") || intent.contains("电报")) {
            targets.add("telegram");
        }
        if (intent.contains("桌面") || lower.contains("desktop") || intent.contains("告诉我")
                || lower.contains("notify me") || lower.contains("tell me") || targets.isEmpty()) {
            targets.add("desktop");
        }
        if (defaults != null) {
            for (String d : defaults) {
                String t = AmbientSupport.trimToNull(d);
                if (t != null) {
                    targets.add(t.toLowerCase(Locale.ROOT));
                }
            }
        }
        return new ArrayList<String>(targets);
    }

    private static List<String> buildStopConditions(String intent, int maxRunsPerDay, boolean canRun) {
        List<String> out = new ArrayList<String>();
        out.add("STOP_ON_3_CONSECUTIVE_FAILURES");
        out.add("STOP_ON_DAILY_RUN_LIMIT:" + maxRunsPerDay);
        if (!canRun) {
            out.add("HOLD_UNTIL_HOST_ASSIGNED");
        }
        if (intent.contains("失败时") || intent.toLowerCase(Locale.ROOT).contains("on failure")) {
            out.add("ESCALATE_ON_FAILURE_WAIT_APPROVAL");
        }
        return out;
    }

    private static ParsedCadence parseCadence(String intent) {
        Matcher cnMin = CN_EVERY_MINUTES.matcher(intent);
        if (cnMin.find()) {
            int step = clampPositive(Integer.valueOf(Integer.parseInt(cnMin.group(1))), 30, 1, 59);
            return new ParsedCadence("*/" + step + " * * * *", "每 " + step + " 分钟", CadenceKind.EVERY_N_MINUTES, step, 0, 0, null);
        }
        Matcher enMin = EN_EVERY_MINUTES.matcher(intent);
        if (enMin.find()) {
            int step = clampPositive(Integer.valueOf(Integer.parseInt(enMin.group(1))), 30, 1, 59);
            return new ParsedCadence("*/" + step + " * * * *", "Every " + step + " min", CadenceKind.EVERY_N_MINUTES, step, 0, 0, null);
        }
        Matcher cnHr = CN_EVERY_HOURS.matcher(intent);
        if (cnHr.find()) {
            int step = clampPositive(Integer.valueOf(Integer.parseInt(cnHr.group(1))), 1, 1, 23);
            return new ParsedCadence("0 */" + step + " * * *", "每 " + step + " 小时", CadenceKind.EVERY_N_HOURS, step, 0, 0, null);
        }
        Matcher enHr = EN_EVERY_HOURS.matcher(intent);
        if (enHr.find()) {
            int step = clampPositive(Integer.valueOf(Integer.parseInt(enHr.group(1))), 1, 1, 23);
            return new ParsedCadence("0 */" + step + " * * *", "Every " + step + " hr", CadenceKind.EVERY_N_HOURS, step, 0, 0, null);
        }

        DayOfWeek dow = parseDayOfWeek(intent);
        int[] hm = parseHourMinute(intent);
        int hour = hm[0];
        int minute = hm[1];

        if (dow != null) {
            int cronDow = dow == DayOfWeek.SUNDAY ? 0 : dow.getValue();
            String cron = minute + " " + hour + " * * " + cronDow;
            String summary = containsCjk(intent)
                    ? ("每周" + cnDayLabel(dow) + " " + pad2(hour) + ":" + pad2(minute))
                    : ("Weekly " + dow.name() + " " + pad2(hour) + ":" + pad2(minute));
            return new ParsedCadence(cron, summary, CadenceKind.WEEKLY, 0, hour, minute, dow);
        }
        String cron = minute + " " + hour + " * * *";
        String summary = containsCjk(intent)
                ? ("每天 " + pad2(hour) + ":" + pad2(minute))
                : ("Daily " + pad2(hour) + ":" + pad2(minute));
        return new ParsedCadence(cron, summary, CadenceKind.DAILY, 0, hour, minute, null);
    }

    private static ParsedCadence parseCronExpression(String cron) {
        String[] parts = cron.trim().split("\\s+");
        if (parts.length != 5) {
            return new ParsedCadence("0 2 * * *", "Daily 02:00", CadenceKind.DAILY, 0, 2, 0, null);
        }
        if (parts[0].startsWith("*/")) {
            int step = parseSafeInt(parts[0].substring(2), 30);
            return new ParsedCadence(cron, "Every " + step + "m", CadenceKind.EVERY_N_MINUTES, Math.max(1, Math.min(59, step)), 0, 0, null);
        }
        if (parts[1].startsWith("*/")) {
            int step = parseSafeInt(parts[1].substring(2), 1);
            return new ParsedCadence(cron, "Every " + step + "h", CadenceKind.EVERY_N_HOURS, Math.max(1, Math.min(23, step)), 0, parseSafeInt(parts[0], 0), null);
        }
        int minute = Math.max(0, Math.min(59, parseSafeInt(parts[0], 0)));
        int hour = Math.max(0, Math.min(23, parseSafeInt(parts[1], 2)));
        if (!"*".equals(parts[4])) {
            int dowVal = parseSafeInt(parts[4], 1);
            DayOfWeek dow = dowVal == 0 || dowVal == 7 ? DayOfWeek.SUNDAY : DayOfWeek.of(Math.max(1, Math.min(7, dowVal)));
            return new ParsedCadence(cron, "Weekly " + dow.name(), CadenceKind.WEEKLY, 0, hour, minute, dow);
        }
        return new ParsedCadence(cron, "Daily " + pad2(hour) + ":" + pad2(minute), CadenceKind.DAILY, 0, hour, minute, null);
    }

    private static List<ZonedDateTime> computeUpcomingRuns(ParsedCadence cadence, ZoneId zone, Instant now, int count) {
        ZonedDateTime base = ZonedDateTime.ofInstant(now, zone).withSecond(0).withNano(0);
        List<ZonedDateTime> out = new ArrayList<ZonedDateTime>();
        if (cadence.kind == CadenceKind.EVERY_N_MINUTES) {
            int step = Math.max(1, cadence.step);
            int nextMin = ((base.getMinute() / step) + 1) * step;
            ZonedDateTime cursor = base.withMinute(0).plusMinutes(nextMin);
            for (int i = 0; i < count; i++) {
                out.add(cursor);
                cursor = cursor.plusMinutes(step);
            }
            return out;
        }
        if (cadence.kind == CadenceKind.EVERY_N_HOURS) {
            int step = Math.max(1, cadence.step);
            int nextHour = ((base.getHour() / step) + 1) * step;
            ZonedDateTime cursor = base.withHour(0).withMinute(cadence.minute).plusHours(nextHour);
            for (int i = 0; i < count; i++) {
                out.add(cursor);
                cursor = cursor.plusHours(step);
            }
            return out;
        }
        if (cadence.kind == CadenceKind.WEEKLY && cadence.dayOfWeek != null) {
            ZonedDateTime candidate = base.withHour(cadence.hour).withMinute(cadence.minute);
            int diff = cadence.dayOfWeek.getValue() - candidate.getDayOfWeek().getValue();
            if (diff < 0 || (diff == 0 && !candidate.toInstant().isAfter(now))) {
                diff += 7;
            }
            ZonedDateTime cursor = candidate.plusDays(diff);
            for (int i = 0; i < count; i++) {
                out.add(cursor);
                cursor = cursor.plusWeeks(1);
            }
            return out;
        }
        ZonedDateTime cursor = base.withHour(cadence.hour).withMinute(cadence.minute);
        if (!cursor.toInstant().isAfter(now)) {
            cursor = cursor.plusDays(1);
        }
        for (int i = 0; i < count; i++) {
            out.add(cursor);
            cursor = cursor.plusDays(1);
        }
        return out;
    }

    private static int[] parseHourMinute(String intent) {
        Matcher hm = HH_MM_PATTERN.matcher(intent);
        if (hm.find()) {
            int hour = Integer.parseInt(hm.group(1));
            int minute = Integer.parseInt(hm.group(2));
            String ampm = hm.group(3);
            hour = applyAmPm(hour, ampm);
            return new int[]{Math.max(0, Math.min(23, hour)), Math.max(0, Math.min(59, minute))};
        }
        Matcher enHr = EN_HOUR_AMPM.matcher(intent);
        if (enHr.find()) {
            int hour = applyAmPm(Integer.parseInt(enHr.group(1)), enHr.group(2));
            return new int[]{Math.max(0, Math.min(23, hour)), 0};
        }
        Matcher cn = CN_TIME_PATTERN.matcher(intent);
        if (cn.find()) {
            String period = cn.group(1);
            int hour = parseChineseOrDigitNumber(cn.group(2), 2);
            String minRaw = cn.group(3);
            int minute = 0;
            if (minRaw != null) {
                if ("半".equals(minRaw.trim())) {
                    minute = 30;
                } else {
                    minute = parseChineseOrDigitNumber(minRaw.replace("分", "").trim(), 0);
                }
            }
            if (("下午".equals(period) || "晚上".equals(period) || "晚间".equals(period)) && hour < 12) {
                hour += 12;
            } else if ("凌晨".equals(period) && hour == 12) {
                hour = 0;
            } else if ("中午".equals(period) && hour < 11) {
                hour += 12;
            }
            return new int[]{Math.max(0, Math.min(23, hour)), Math.max(0, Math.min(59, minute))};
        }
        return new int[]{2, 0};
    }

    private static int applyAmPm(int hour, String ampm) {
        if (ampm == null) {
            return hour;
        }
        String lower = ampm.toLowerCase(Locale.ROOT);
        if ("pm".equals(lower) && hour < 12) {
            return hour + 12;
        }
        if ("am".equals(lower) && hour == 12) {
            return 0;
        }
        return hour;
    }

    private static DayOfWeek parseDayOfWeek(String intent) {
        String lower = intent.toLowerCase(Locale.ROOT);
        if (intent.contains("周一") || intent.contains("星期一") || lower.contains("monday")) return DayOfWeek.MONDAY;
        if (intent.contains("周二") || intent.contains("星期二") || lower.contains("tuesday")) return DayOfWeek.TUESDAY;
        if (intent.contains("周三") || intent.contains("星期三") || lower.contains("wednesday")) return DayOfWeek.WEDNESDAY;
        if (intent.contains("周四") || intent.contains("星期四") || lower.contains("thursday")) return DayOfWeek.THURSDAY;
        if (intent.contains("周五") || intent.contains("星期五") || lower.contains("friday")) return DayOfWeek.FRIDAY;
        if (intent.contains("周六") || intent.contains("星期六") || lower.contains("saturday")) return DayOfWeek.SATURDAY;
        if (intent.contains("周日") || intent.contains("周天") || intent.contains("星期日") || intent.contains("星期天") || lower.contains("sunday")) {
            return DayOfWeek.SUNDAY;
        }
        return null;
    }

    private static int parseChineseOrDigitNumber(String raw, int fallback) {
        if (raw == null || raw.trim().isEmpty()) {
            return fallback;
        }
        String s = raw.trim();
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException ignored) {
        }
        if ("十".equals(s)) {
            return 10;
        }
        int total = 0;
        int idxTen = s.indexOf('十');
        if (idxTen >= 0) {
            String tensPart = s.substring(0, idxTen);
            String onesPart = s.substring(idxTen + 1);
            int tens = tensPart.isEmpty() ? 1 : cnDigit(tensPart.charAt(0));
            int ones = onesPart.isEmpty() ? 0 : cnDigit(onesPart.charAt(0));
            if (tens >= 0 && ones >= 0) {
                return tens * 10 + ones;
            }
        }
        if (s.length() == 1) {
            int d = cnDigit(s.charAt(0));
            return d >= 0 ? d : fallback;
        }
        for (int i = 0; i < s.length(); i++) {
            int d = cnDigit(s.charAt(i));
            if (d < 0) {
                return fallback;
            }
            total = total * 10 + d;
        }
        return total;
    }

    private static int cnDigit(char c) {
        switch (c) {
            case '零':
            case '〇':
                return 0;
            case '一':
                return 1;
            case '二':
            case '两':
                return 2;
            case '三':
                return 3;
            case '四':
                return 4;
            case '五':
                return 5;
            case '六':
                return 6;
            case '七':
                return 7;
            case '八':
                return 8;
            case '九':
                return 9;
            default:
                return -1;
        }
    }

    private static String cnDayLabel(DayOfWeek dow) {
        switch (dow) {
            case MONDAY: return "一";
            case TUESDAY: return "二";
            case WEDNESDAY: return "三";
            case THURSDAY: return "四";
            case FRIDAY: return "五";
            case SATURDAY: return "六";
            default: return "日";
        }
    }

    private static boolean containsCjk(String text) {
        if (text == null) {
            return false;
        }
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= '\u4e00' && c <= '\u9fff') {
                return true;
            }
        }
        return false;
    }

    private static int clampPositive(Integer val, int def, int min, int max) {
        if (val == null) {
            return def;
        }
        return Math.max(min, Math.min(max, val.intValue()));
    }

    private static int parseSafeInt(String raw, int def) {
        try {
            return Integer.parseInt(raw.trim());
        } catch (Exception ignored) {
            return def;
        }
    }

    private static String pad2(int v) {
        return v < 10 ? ("0" + v) : String.valueOf(v);
    }

    private enum CadenceKind {
        DAILY,
        WEEKLY,
        EVERY_N_MINUTES,
        EVERY_N_HOURS
    }

    private static final class ParsedCadence {
        final String cronExpression;
        final String summary;
        final CadenceKind kind;
        final int step;
        final int hour;
        final int minute;
        final DayOfWeek dayOfWeek;

        ParsedCadence(String cronExpression, String summary, CadenceKind kind, int step, int hour, int minute, DayOfWeek dayOfWeek) {
            this.cronExpression = cronExpression;
            this.summary = summary;
            this.kind = kind;
            this.step = step;
            this.hour = hour;
            this.minute = minute;
            this.dayOfWeek = dayOfWeek;
        }
    }

    private static final class HostAssignment {
        final String hostId;
        final boolean canRun;
        final String warning;

        HostAssignment(String hostId, boolean canRun, String warning) {
            this.hostId = hostId;
            this.canRun = canRun;
            this.warning = warning;
        }
    }
}

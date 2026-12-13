package io.github.lnyocly.ai4j.ambient.channel;

import io.github.lnyocly.ai4j.ambient.heartbeat.QuietHoursPolicy;
import io.github.lnyocly.ai4j.ambient.schedule.ExecutionOverrideGrant;
import io.github.lnyocly.ai4j.ambient.schedule.SchedulePermissionGuard;
import io.github.lnyocly.ai4j.ambient.support.AmbientSupport;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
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
import java.util.WeakHashMap;

/**
 * Authoritative cross-channel escalation state coordinator across Desktop, Feishu, DingTalk, and Telegram.
 *
 * <p>Uses optimistic compare-and-set on {@code expectedVersion}: the first valid approval/rejection
 * transitions the escalation, increments {@code version}, issues one-shot override grants when
 * {@code overrideScope=ONE_SHOT_FIX}, and produces invalidation notices for all other channels.
 * Any subsequent or concurrent click carrying a stale {@code expectedVersion} returns structured
 * {@code 409 ESCALATION_ALREADY_RESOLVED} and never double-approves.</p>
 *
 * <p>Also coordinates {@link QuietHoursPolicy} and daily digest deduplication: routine passing runs
 * stay silent, while anomalies, completed long runs, and pending decisions coalesce into deduplicated
 * daily digest entries with direct deep links.</p>
 */
public class CrossChannelEscalationCoordinator {

    public static final String ERROR_ALREADY_RESOLVED = "ESCALATION_ALREADY_RESOLVED";
    public static final String ERROR_NOT_FOUND = "ESCALATION_NOT_FOUND";
    public static final String ERROR_VERSION_CONFLICT = "ESCALATION_VERSION_CONFLICT";

    public static final String CHANNEL_DESKTOP = "desktop";
    public static final String CHANNEL_FEISHU = "feishu";
    public static final String CHANNEL_DINGTALK = "dingtalk";
    public static final String CHANNEL_TELEGRAM = "telegram";

    public static final List<String> DEFAULT_CHANNELS = Collections.unmodifiableList(
            Arrays.asList(CHANNEL_DESKTOP, CHANNEL_FEISHU, CHANNEL_DINGTALK, CHANNEL_TELEGRAM)
    );

    public enum Status {
        PENDING,
        APPROVED,
        REJECTED,
        EXPIRED
    }

    public enum OverrideScope {
        STANDARD,
        ONE_SHOT_FIX
    }

    public enum DigestCategory {
        ROUTINE_PASS,
        ANOMALY,
        LONG_RUN_COMPLETED,
        PENDING_DECISION
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class EscalationState {
        private String escalationId;
        private long version;
        private Status status;
        private String title;
        private String summary;
        private String scheduleId;
        private String runId;
        @Builder.Default
        private OverrideScope overrideScope = OverrideScope.STANDARD;
        private String resolvedBy;
        private String resolvedChannel;
        private String resolutionAction;
        private long resolvedAtEpochMs;
        private long createdAtEpochMs;
        private String consumedOverrideId;
        @Builder.Default
        private List<String> activeChannels = new ArrayList<String>(DEFAULT_CHANNELS);
        private String deepLink;
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ResolveRequest {
        private String escalationId;
        private long expectedVersion;
        private String action;
        private String actorId;
        private String channel;
        private OverrideScope overrideScope;
        private List<String> grantedOperations;
        private String reason;
        private long nowEpochMs;
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ChannelInvalidationNotice {
        private String targetChannel;
        private String escalationId;
        private long invalidatedVersion;
        private long authoritativeVersion;
        private String resolvedBy;
        private String resolvedChannel;
        private String resolutionAction;
        private String messageZh;
        private String messageEn;
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ResolutionResult {
        private boolean accepted;
        private int httpStatus;
        private String errorCode;
        private String localizedMessageZh;
        private String localizedMessageEn;
        private EscalationState escalation;
        private ExecutionOverrideGrant grantedOverride;
        @Builder.Default
        private List<ChannelInvalidationNotice> invalidations = new ArrayList<ChannelInvalidationNotice>();
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class DigestEvent {
        private String eventId;
        private DigestCategory category;
        private String entityId;
        private String scheduleId;
        private String title;
        private String summary;
        private String deepLink;
        private boolean critical;
        private long occurredAtEpochMs;
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class DailyDigestEntry {
        private String dedupeKey;
        private DigestCategory category;
        private String entityId;
        private String title;
        private String latestSummary;
        private String deepLink;
        private int occurrenceCount;
        private boolean critical;
        private long latestOccurredAtEpochMs;
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class DailyDigestReport {
        private String dateKey;
        private String timeZone;
        private boolean quietNow;
        private boolean deferredDuringQuietHours;
        private boolean bypassedForCritical;
        private int silentRoutinePassCount;
        private int rawEventCount;
        private int deduplicatedEntryCount;
        @Builder.Default
        private List<DailyDigestEntry> entries = new ArrayList<DailyDigestEntry>();
    }

    private static final Map<Object, CrossChannelEscalationCoordinator> GATEWAY_COORDINATORS =
            new WeakHashMap<Object, CrossChannelEscalationCoordinator>();

    private final Map<String, EscalationState> escalations = new LinkedHashMap<String, EscalationState>();
    private final List<DigestEvent> digestEvents = new ArrayList<DigestEvent>();
    private SchedulePermissionGuard permissionGuard;
    private QuietHoursPolicy quietHoursPolicy;

    public CrossChannelEscalationCoordinator() {
        this(null, QuietHoursPolicy.disabled());
    }

    public CrossChannelEscalationCoordinator(SchedulePermissionGuard permissionGuard,
                                             QuietHoursPolicy quietHoursPolicy) {
        this.permissionGuard = permissionGuard;
        this.quietHoursPolicy = quietHoursPolicy == null ? QuietHoursPolicy.disabled() : quietHoursPolicy;
    }

    /**
     * Returns the shared coordinator bound to a {@code HarnessCommandGateway} instance so
     * {@link ChannelGateway} and CLI/Desktop routes automatically share authoritative CAS state.
     */
    public static CrossChannelEscalationCoordinator forGateway(Object gateway) {
        if (gateway == null) {
            return new CrossChannelEscalationCoordinator(new SchedulePermissionGuard(), QuietHoursPolicy.disabled());
        }
        synchronized (GATEWAY_COORDINATORS) {
            CrossChannelEscalationCoordinator existing = GATEWAY_COORDINATORS.get(gateway);
            if (existing == null) {
                existing = new CrossChannelEscalationCoordinator(
                        new SchedulePermissionGuard(), QuietHoursPolicy.disabled());
                GATEWAY_COORDINATORS.put(gateway, existing);
            }
            return existing;
        }
    }

    public synchronized CrossChannelEscalationCoordinator bindPermissionGuard(SchedulePermissionGuard guard) {
        if (guard != null) {
            this.permissionGuard = guard;
        }
        return this;
    }

    public synchronized SchedulePermissionGuard getPermissionGuard() {
        return permissionGuard;
    }

    public synchronized void setQuietHoursPolicy(QuietHoursPolicy policy) {
        this.quietHoursPolicy = policy == null ? QuietHoursPolicy.disabled() : policy;
    }

    public synchronized QuietHoursPolicy getQuietHoursPolicy() {
        return quietHoursPolicy;
    }

    public synchronized EscalationState registerEscalation(String escalationId,
                                                           String title,
                                                           String summary,
                                                           String scheduleId,
                                                           String runId,
                                                           OverrideScope overrideScope,
                                                           List<String> channels) {
        String id = AmbientSupport.trimToNull(escalationId);
        if (id == null) {
            id = "esc_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        }
        EscalationState existing = escalations.get(id);
        if (existing != null) {
            return copyState(existing);
        }
        List<String> normalizedChannels = normalizeChannels(channels);
        long now = System.currentTimeMillis();
        EscalationState state = EscalationState.builder()
                .escalationId(id)
                .version(1L)
                .status(Status.PENDING)
                .title(AmbientSupport.trimToNull(title) == null ? ("Escalation " + id) : title.trim())
                .summary(AmbientSupport.trimToNull(summary) == null ? "" : summary.trim())
                .scheduleId(AmbientSupport.trimToNull(scheduleId))
                .runId(AmbientSupport.trimToNull(runId))
                .overrideScope(overrideScope == null ? OverrideScope.STANDARD : overrideScope)
                .createdAtEpochMs(now)
                .activeChannels(normalizedChannels)
                .deepLink("ai4j://harness/escalations/" + id)
                .build();
        escalations.put(id, state);
        return copyState(state);
    }

    public synchronized EscalationState getEscalation(String escalationId) {
        EscalationState s = escalations.get(AmbientSupport.trimToNull(escalationId));
        return s == null ? null : copyState(s);
    }

    public synchronized List<EscalationState> listEscalations() {
        List<EscalationState> out = new ArrayList<EscalationState>();
        for (EscalationState s : escalations.values()) {
            out.add(copyState(s));
        }
        return out;
    }

    /**
     * Atomically resolves an escalation iff {@code state.status == PENDING && state.version == expectedVersion}.
     * Subsequent/concurrent clicks with stale versions return {@code 409 ESCALATION_ALREADY_RESOLVED}.
     */
    public synchronized ResolutionResult resolve(ResolveRequest request) {
        if (request == null || AmbientSupport.trimToNull(request.getEscalationId()) == null) {
            throw new IllegalArgumentException("escalationId is required");
        }
        String id = request.getEscalationId().trim();
        EscalationState state = escalations.get(id);
        if (state == null) {
            return ResolutionResult.builder()
                    .accepted(false)
                    .httpStatus(404)
                    .errorCode(ERROR_NOT_FOUND)
                    .localizedMessageZh("未找到审批事项：" + id)
                    .localizedMessageEn("Escalation not found: " + id)
                    .build();
        }

        if (state.getStatus() != Status.PENDING) {
            String channelZh = channelLabelZh(state.getResolvedChannel());
            String channelEn = channelLabelEn(state.getResolvedChannel());
            return ResolutionResult.builder()
                    .accepted(false)
                    .httpStatus(409)
                    .errorCode(ERROR_ALREADY_RESOLVED)
                    .localizedMessageZh("已由" + channelZh + "处理，当前卡片已失效")
                    .localizedMessageEn("Already resolved via " + channelEn + "; this card is invalidated")
                    .escalation(copyState(state))
                    .build();
        }

        if (request.getExpectedVersion() != state.getVersion()) {
            return ResolutionResult.builder()
                    .accepted(false)
                    .httpStatus(409)
                    .errorCode(ERROR_VERSION_CONFLICT)
                    .localizedMessageZh("审批版本已变更（当前版本 v" + state.getVersion() + "），请刷新后重试")
                    .localizedMessageEn("Escalation version mismatch (current v" + state.getVersion() + "); refresh and retry")
                    .escalation(copyState(state))
                    .build();
        }

        String action = normalizeAction(request.getAction());
        String channel = normalizeChannel(request.getChannel());
        String actor = AmbientSupport.trimToNull(request.getActorId());
        if (actor == null) {
            actor = "owner";
        }
        long now = request.getNowEpochMs() > 0L ? request.getNowEpochMs() : System.currentTimeMillis();
        long priorVersion = state.getVersion();

        boolean isApprove = isApprovalAction(action);
        state.setStatus(isApprove ? Status.APPROVED : Status.REJECTED);
        state.setVersion(priorVersion + 1L);
        state.setResolvedBy(actor);
        state.setResolvedChannel(channel);
        state.setResolutionAction(action);
        state.setResolvedAtEpochMs(now);

        OverrideScope effectiveScope = request.getOverrideScope() != null
                ? request.getOverrideScope()
                : state.getOverrideScope();
        state.setOverrideScope(effectiveScope);

        ExecutionOverrideGrant grant = null;
        if (isApprove && effectiveScope == OverrideScope.ONE_SHOT_FIX
                && permissionGuard != null && state.getScheduleId() != null) {
            grant = permissionGuard.grantOneShotOverride(
                    state.getScheduleId(),
                    state.getRunId(),
                    request.getGrantedOperations(),
                    actor,
                    channel,
                    AmbientSupport.trimToNull(request.getReason()) != null
                            ? request.getReason().trim()
                            : ("One-shot fix approved via " + channel),
                    3600L,
                    now
            );
            state.setConsumedOverrideId(grant.getOverrideId());
        }

        String channelZh = channelLabelZh(channel);
        String channelEn = channelLabelEn(channel);
        List<ChannelInvalidationNotice> invalidations = new ArrayList<ChannelInvalidationNotice>();
        for (String target : state.getActiveChannels()) {
            if (!channel.equalsIgnoreCase(target)) {
                invalidations.add(ChannelInvalidationNotice.builder()
                        .targetChannel(target)
                        .escalationId(id)
                        .invalidatedVersion(priorVersion)
                        .authoritativeVersion(state.getVersion())
                        .resolvedBy(actor)
                        .resolvedChannel(channel)
                        .resolutionAction(action)
                        .messageZh("已由" + channelZh + "处理，当前卡片已失效")
                        .messageEn("Handled via " + channelEn + "; this card is invalidated")
                        .build());
            }
        }

        return ResolutionResult.builder()
                .accepted(true)
                .httpStatus(200)
                .errorCode(null)
                .localizedMessageZh(isApprove
                        ? (effectiveScope == OverrideScope.ONE_SHOT_FIX
                        ? "已批准本次修复（次日自动恢复只读）"
                        : "已通过" + channelZh + "批准")
                        : ("已通过" + channelZh + "拒绝"))
                .localizedMessageEn(isApprove
                        ? (effectiveScope == OverrideScope.ONE_SHOT_FIX
                        ? "Approved one-shot fix (reverts to read-only on next run)"
                        : "Approved via " + channelEn)
                        : ("Rejected via " + channelEn))
                .escalation(copyState(state))
                .grantedOverride(grant)
                .invalidations(invalidations)
                .build();
    }

    /**
     * Records an event for daily digest aggregation. Routine passing runs stay silent.
     */
    public synchronized void recordDigestEvent(DigestEvent event) {
        if (event == null || event.getCategory() == null) {
            return;
        }
        String eventId = AmbientSupport.trimToNull(event.getEventId());
        if (eventId == null) {
            eventId = "dig_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        }
        long ts = event.getOccurredAtEpochMs() > 0L ? event.getOccurredAtEpochMs() : System.currentTimeMillis();
        String entityId = AmbientSupport.trimToNull(event.getEntityId());
        if (entityId == null) {
            entityId = AmbientSupport.trimToNull(event.getScheduleId());
        }
        if (entityId == null) {
            entityId = eventId;
        }
        String deepLink = AmbientSupport.trimToNull(event.getDeepLink());
        if (deepLink == null) {
            if (event.getCategory() == DigestCategory.PENDING_DECISION) {
                deepLink = "ai4j://harness/escalations/" + entityId;
            } else if (event.getCategory() == DigestCategory.LONG_RUN_COMPLETED) {
                deepLink = "ai4j://harness/runs/" + entityId;
            } else {
                deepLink = "ai4j://harness/schedules/" + entityId;
            }
        }
        digestEvents.add(event.toBuilder()
                .eventId(eventId)
                .entityId(entityId)
                .deepLink(deepLink)
                .occurredAtEpochMs(ts)
                .build());
    }

    /**
     * Builds a deduplicated daily digest for {@code dateKey} (YYYY-MM-DD in {@code zoneId}),
     * keeping routine passes silent and honoring {@link QuietHoursPolicy}.
     */
    public synchronized DailyDigestReport buildDailyDigest(String dateKey,
                                                           String zoneId,
                                                           QuietHoursPolicy overrideQuietHours,
                                                           Instant now) {
        Instant effectiveNow = now == null ? Instant.now() : now;
        QuietHoursPolicy policy = overrideQuietHours != null ? overrideQuietHours : this.quietHoursPolicy;
        ZoneId zone = resolveZone(zoneId, policy);
        String targetDate = AmbientSupport.trimToNull(dateKey);
        if (targetDate == null) {
            targetDate = effectiveNow.atZone(zone).toLocalDate().toString();
        }

        int silentPasses = 0;
        int rawIncluded = 0;
        boolean hasCritical = false;
        Map<String, DailyDigestEntry> coalesced = new LinkedHashMap<String, DailyDigestEntry>();

        for (DigestEvent ev : digestEvents) {
            String evDate = Instant.ofEpochMilli(ev.getOccurredAtEpochMs()).atZone(zone).toLocalDate().toString();
            if (!targetDate.equals(evDate)) {
                continue;
            }
            if (ev.getCategory() == DigestCategory.ROUTINE_PASS) {
                silentPasses++;
                continue;
            }
            rawIncluded++;
            if (ev.isCritical()) {
                hasCritical = true;
            }
            String dedupeKey = targetDate + "|" + ev.getCategory().name() + "|" + ev.getEntityId();
            DailyDigestEntry existing = coalesced.get(dedupeKey);
            if (existing == null) {
                coalesced.put(dedupeKey, DailyDigestEntry.builder()
                        .dedupeKey(dedupeKey)
                        .category(ev.getCategory())
                        .entityId(ev.getEntityId())
                        .title(AmbientSupport.trimToNull(ev.getTitle()) == null ? ev.getEntityId() : ev.getTitle().trim())
                        .latestSummary(ev.getSummary() == null ? "" : ev.getSummary())
                        .deepLink(ev.getDeepLink())
                        .occurrenceCount(1)
                        .critical(ev.isCritical())
                        .latestOccurredAtEpochMs(ev.getOccurredAtEpochMs())
                        .build());
            } else {
                existing.setOccurrenceCount(existing.getOccurrenceCount() + 1);
                if (ev.isCritical()) {
                    existing.setCritical(true);
                }
                if (ev.getOccurredAtEpochMs() >= existing.getLatestOccurredAtEpochMs()) {
                    existing.setLatestOccurredAtEpochMs(ev.getOccurredAtEpochMs());
                    if (AmbientSupport.trimToNull(ev.getSummary()) != null) {
                        existing.setLatestSummary(ev.getSummary());
                    }
                    if (AmbientSupport.trimToNull(ev.getDeepLink()) != null) {
                        existing.setDeepLink(ev.getDeepLink());
                    }
                }
            }
        }

        // Include any still-pending escalations as deduplicated PENDING_DECISION entries
        for (EscalationState esc : escalations.values()) {
            if (esc.getStatus() != Status.PENDING) {
                continue;
            }
            String escDate = Instant.ofEpochMilli(esc.getCreatedAtEpochMs()).atZone(zone).toLocalDate().toString();
            if (!targetDate.equals(escDate)) {
                continue;
            }
            String dedupeKey = targetDate + "|" + DigestCategory.PENDING_DECISION.name() + "|" + esc.getEscalationId();
            if (!coalesced.containsKey(dedupeKey)) {
                rawIncluded++;
                coalesced.put(dedupeKey, DailyDigestEntry.builder()
                        .dedupeKey(dedupeKey)
                        .category(DigestCategory.PENDING_DECISION)
                        .entityId(esc.getEscalationId())
                        .title(esc.getTitle())
                        .latestSummary(esc.getSummary())
                        .deepLink(esc.getDeepLink())
                        .occurrenceCount(1)
                        .critical(false)
                        .latestOccurredAtEpochMs(esc.getCreatedAtEpochMs())
                        .build());
            }
        }

        boolean quietNow = policy != null && policy.isQuietAt(effectiveNow);
        boolean bypassed = quietNow && hasCritical && policy.isBypassForCritical();
        boolean deferred = quietNow && !bypassed;

        return DailyDigestReport.builder()
                .dateKey(targetDate)
                .timeZone(zone.getId())
                .quietNow(quietNow)
                .deferredDuringQuietHours(deferred)
                .bypassedForCritical(bypassed)
                .silentRoutinePassCount(silentPasses)
                .rawEventCount(rawIncluded)
                .deduplicatedEntryCount(coalesced.size())
                .entries(new ArrayList<DailyDigestEntry>(coalesced.values()))
                .build();
    }

    public static String channelLabelZh(String channel) {
        String c = normalizeChannel(channel);
        if (CHANNEL_FEISHU.equals(c)) return "飞书";
        if (CHANNEL_DINGTALK.equals(c)) return "钉钉";
        if (CHANNEL_TELEGRAM.equals(c)) return "Telegram";
        if (CHANNEL_DESKTOP.equals(c)) return "桌面端";
        return c;
    }

    public static String channelLabelEn(String channel) {
        String c = normalizeChannel(channel);
        if (CHANNEL_FEISHU.equals(c)) return "Feishu";
        if (CHANNEL_DINGTALK.equals(c)) return "DingTalk";
        if (CHANNEL_TELEGRAM.equals(c)) return "Telegram";
        if (CHANNEL_DESKTOP.equals(c)) return "Desktop";
        return c;
    }

    public static String normalizeChannel(String raw) {
        String s = AmbientSupport.trimToNull(raw);
        if (s == null) {
            return CHANNEL_DESKTOP;
        }
        String lower = s.toLowerCase(Locale.ROOT);
        if (lower.contains("feishu") || lower.contains("lark") || s.contains("飞书")) return CHANNEL_FEISHU;
        if (lower.contains("ding") || s.contains("钉钉")) return CHANNEL_DINGTALK;
        if (lower.contains("telegram") || lower.equals("tg")) return CHANNEL_TELEGRAM;
        if (lower.contains("desktop") || lower.contains("web") || s.contains("桌面")) return CHANNEL_DESKTOP;
        return lower;
    }

    private static List<String> normalizeChannels(List<String> channels) {
        Set<String> out = new LinkedHashSet<String>();
        if (channels == null || channels.isEmpty()) {
            out.addAll(DEFAULT_CHANNELS);
        } else {
            for (String ch : channels) {
                String n = normalizeChannel(ch);
                if (n != null && !n.isEmpty()) {
                    out.add(n);
                }
            }
        }
        return new ArrayList<String>(out);
    }

    private static String normalizeAction(String raw) {
        String s = AmbientSupport.trimToNull(raw);
        return s == null ? "approve" : s.toLowerCase(Locale.ROOT);
    }

    private static boolean isApprovalAction(String action) {
        return "approve".equals(action)
                || "approve_once".equals(action)
                || "approve_one_shot_fix".equals(action)
                || "accept".equals(action)
                || "allow".equals(action);
    }

    private static ZoneId resolveZone(String zoneId, QuietHoursPolicy policy) {
        String candidate = AmbientSupport.trimToNull(zoneId);
        if (candidate == null && policy != null) {
            candidate = AmbientSupport.trimToNull(policy.getZoneId());
        }
        if (candidate != null) {
            try {
                return ZoneId.of(candidate);
            } catch (Exception ignored) {
            }
        }
        return ZoneId.of("Asia/Shanghai");
    }

    private static EscalationState copyState(EscalationState s) {
        return s.toBuilder()
                .activeChannels(s.getActiveChannels() == null
                        ? new ArrayList<String>()
                        : new ArrayList<String>(s.getActiveChannels()))
                .build();
    }
}

import { AlertTriangle, Bell, Check, ExternalLink, Loader2, Moon, Pause, RefreshCw, ShieldCheck, Square, Trash2, X } from "lucide-react"
import { useEffect, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import {
  createDefaultScheduleAutomationClient,
  SCHEDULE_AUTOMATION_ERROR_CODES,
  ScheduleAutomationApiError,
  type ScheduleAutomationClient,
} from "@/api/scheduleAutomationClient"
import type {
  CrossChannelEscalationRecord,
  CrossChannelResolveResponse,
  DailyDigestEntry,
  DailyDigestReport,
  ScheduleLifecycleAction,
  ScheduleLifecycleResult,
} from "@/api/scheduleTypes"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog"
import { cn } from "@/lib/utils"

export interface ManagedScheduleSummary {
  scheduleId: string
  name: string
  enabled?: boolean
}

export interface CrossChannelEscalationPanelProps {
  automationClient?: ScheduleAutomationClient
  initialEscalations?: CrossChannelEscalationRecord[]
  initialDigest?: DailyDigestReport | null
  quietNow?: boolean
  schedules?: ManagedScheduleSummary[]
  onOpenDeepLink?: (deepLink: string) => void
  onLifecycleApplied?: (result: ScheduleLifecycleResult) => Promise<void> | void
  onToast?: (message: string) => void
  variant?: "card" | "flat"
  className?: string
}

const CHANNEL_KEY_MAP: Record<string, string> = {
  desktop: "harness.system.channelDesktop",
  feishu: "harness.system.channelFeishu",
  dingtalk: "harness.system.channelDingTalk",
  telegram: "harness.system.channelTelegram",
}

const DIGEST_CATEGORY_KEY: Record<DailyDigestEntry["category"], string> = {
  ANOMALY: "harness.system.digestCatAnomaly",
  LONG_RUN_COMPLETED: "harness.system.digestCatLongRun",
  PENDING_DECISION: "harness.system.digestCatPending",
  ROUTINE_PASS: "harness.system.digestCatPass",
}

const LIFECYCLE_OPTIONS: Array<{ action: ScheduleLifecycleAction; titleKey: string; impactKey: string; destructive: boolean }> = [
  { action: "PAUSE_FUTURE_TRIGGERS", titleKey: "harness.system.lifecyclePauseTitle", impactKey: "harness.system.lifecyclePauseImpact", destructive: false },
  { action: "STOP_CURRENT_RUN", titleKey: "harness.system.lifecycleStopTitle", impactKey: "harness.system.lifecycleStopImpact", destructive: false },
  { action: "DELETE_SCHEDULE", titleKey: "harness.system.lifecycleDeleteTitle", impactKey: "harness.system.lifecycleDeleteImpact", destructive: true },
]

export function CrossChannelEscalationPanel({
  automationClient,
  initialEscalations,
  initialDigest,
  quietNow,
  schedules = [],
  onOpenDeepLink,
  onLifecycleApplied,
  onToast,
  variant = "card",
  className,
}: CrossChannelEscalationPanelProps) {
  const flat = variant === "flat"
  const { t, i18n } = useTranslation()
  const isEn = i18n.language?.startsWith("en")
  const colon = isEn ? ": " : "："
  const clientRef = useRef<ScheduleAutomationClient | null>(automationClient ?? null)
  if (automationClient && clientRef.current !== automationClient) {
    clientRef.current = automationClient
  }
  const getClient = () => {
    if (!clientRef.current) {
      clientRef.current = createDefaultScheduleAutomationClient()
    }
    return clientRef.current
  }

  const [escalations, setEscalations] = useState<CrossChannelEscalationRecord[]>(initialEscalations ?? [])
  const [staleNoticeById, setStaleNoticeById] = useState<Record<string, string>>({})
  const [busyEscId, setBusyEscId] = useState<string | null>(null)
  const [digest, setDigest] = useState<DailyDigestReport | null>(initialDigest ?? null)
  const [refreshingDigest, setRefreshingDigest] = useState(false)
  const [lifecycleTarget, setLifecycleTarget] = useState<ManagedScheduleSummary | null>(null)
  const [selectedAction, setSelectedAction] = useState<ScheduleLifecycleAction>("PAUSE_FUTURE_TRIGGERS")
  const [lifecycleBusy, setLifecycleBusy] = useState(false)
  const [lifecycleBanner, setLifecycleBanner] = useState<string | null>(null)

  const hasSeededEscalations = initialEscalations !== undefined
  const hasSeededDigest = initialDigest !== undefined

  useEffect(() => {
    if (hasSeededEscalations && hasSeededDigest) return
    let cancelled = false
    const client = getClient()
    if (!hasSeededEscalations) {
      void client.listCrossChannelEscalations()
        .then((res) => { if (!cancelled && Array.isArray(res?.escalations)) setEscalations(res.escalations) })
        .catch(() => {})
    }
    if (!hasSeededDigest) {
      void client.fetchDailyDigest({})
        .then((res) => { if (!cancelled && res && typeof res === "object") setDigest(res) })
        .catch(() => {})
    }
    return () => { cancelled = true }
  }, [automationClient, hasSeededEscalations, hasSeededDigest])

  const effectiveQuiet = quietNow ?? digest?.quietNow ?? false

  const formatChannel = (ch: string) => {
    const key = CHANNEL_KEY_MAP[ch.toLowerCase()]
    return key ? t(key) : ch
  }

  const formatScope = (scope: CrossChannelEscalationRecord["overrideScope"]) =>
    scope === "ONE_SHOT_FIX" ? t("harness.system.scopeOneShotFix") : t("harness.system.scopeStandard")

  const applyResolveResult = (escId: string, resp: CrossChannelResolveResponse) => {
    if (resp.escalation) {
      setEscalations((prev) => prev.map((item) => (item.escalationId === escId ? resp.escalation! : item)))
    }
    const localized = (isEn ? resp.localizedMessageEn : resp.localizedMessageZh) || t("harness.system.escalationStaleFallback")
    if (!resp.ok || resp.status === 409 || resp.errorCode === SCHEDULE_AUTOMATION_ERROR_CODES.ESCALATION_ALREADY_RESOLVED) {
      setStaleNoticeById((prev) => ({ ...prev, [escId]: localized }))
      onToast?.(localized)
      return
    }
    onToast?.(localized)
  }

  const handleResolve = async (esc: CrossChannelEscalationRecord, action: "approve_once" | "reject") => {
    setBusyEscId(esc.escalationId)
    try {
      const resp = await getClient().resolveCrossChannelEscalation({
        escalationId: esc.escalationId,
        expectedVersion: esc.version,
        action,
        channel: "desktop",
        overrideScope: action === "approve_once" ? "ONE_SHOT_FIX" : "STANDARD",
        autoRegister: true,
        title: esc.title,
        summary: esc.summary,
        scheduleId: esc.scheduleId ?? undefined,
        channels: esc.activeChannels,
      })
      applyResolveResult(esc.escalationId, resp)
    } catch (err) {
      if (err instanceof ScheduleAutomationApiError && err.status === 409) {
        const msg = err.message || t("harness.system.escalationStaleFallback")
        setStaleNoticeById((prev) => ({ ...prev, [esc.escalationId]: msg }))
        onToast?.(msg)
      } else {
        onToast?.(err instanceof Error ? err.message : String(err))
      }
    } finally {
      setBusyEscId(null)
    }
  }

  const handleConfirmLifecycle = async () => {
    if (!lifecycleTarget) return
    setLifecycleBusy(true)
    try {
      const resp = await getClient().deleteOrPauseSchedule({
        scheduleId: lifecycleTarget.scheduleId,
        action: selectedAction,
        keepHistory: selectedAction === "PAUSE_FUTURE_TRIGGERS",
      })
      const impact = isEn ? resp.result.impactEn : resp.result.impactZh
      setLifecycleBanner(`${lifecycleTarget.name}${colon}${impact}`)
      await onLifecycleApplied?.(resp.result)
      onToast?.(impact)
      setLifecycleTarget(null)
    } catch (err) {
      onToast?.(err instanceof Error ? err.message : String(err))
    } finally {
      setLifecycleBusy(false)
    }
  }

  const handleRefreshDigest = async () => {
    setRefreshingDigest(true)
    try {
      const [escRes, digRes] = await Promise.allSettled([
        getClient().listCrossChannelEscalations(),
        getClient().fetchDailyDigest({}),
      ])
      if (escRes.status === "fulfilled" && Array.isArray(escRes.value?.escalations)) {
        setEscalations(escRes.value.escalations)
      }
      if (digRes.status === "fulfilled" && digRes.value) {
        setDigest(digRes.value)
      }
    } finally {
      setRefreshingDigest(false)
    }
  }

  const renderDigestEntries = (entries: DailyDigestEntry[]) => (
    <div className={flat ? "divide-y divide-[var(--ai4j-border-subtle)]" : "flex flex-col gap-2"}>
      {entries.map((entry) => (
        <div
          key={entry.dedupeKey}
          data-testid={`digest-entry-${entry.entityId}`}
          className={cn(
            "flex flex-wrap items-center justify-between gap-2 text-xs",
            flat ? "py-2 first:pt-0 last:pb-0" : "rounded-[var(--ai4j-radius-sm)] bg-[var(--ai4j-surface-elevated)] px-3 py-2",
          )}
        >
          <div className="min-w-0 flex-1">
            <div className="flex flex-wrap items-center gap-2">
              <span className="font-medium text-[var(--ai4j-text-primary)]">{entry.title}</span>
              <Badge variant={entry.category === "ANOMALY" ? "amber" : "blue"}>{t(DIGEST_CATEGORY_KEY[entry.category] ?? "harness.system.digestCatAnomaly")}</Badge>
              {entry.occurrenceCount > 1 && <span className="font-mono tabular-nums text-[var(--ai4j-text-muted)]">{entry.occurrenceCount} {t("harness.system.dailyDigestOccurrences")}</span>}
            </div>
            {entry.latestSummary && <div className="mt-0.5 truncate text-[var(--ai4j-text-secondary)]">{entry.latestSummary}</div>}
          </div>
          <Button type="button" variant="outline" size="sm" data-testid={`digest-deeplink-${entry.entityId}`} onClick={() => onOpenDeepLink ? onOpenDeepLink(entry.deepLink) : onToast?.(`${t("harness.system.deepLinkOpenedToast")}${colon}${entry.deepLink}`)}>
            <ExternalLink className="h-3 w-3" /><span>{t("harness.system.dailyDigestDeepLink")}</span>
          </Button>
        </div>
      ))}
    </div>
  )

  return (
    <section
      data-testid="cross-channel-escalation-panel"
      className={cn(
        flat
          ? "flex flex-col pt-1"
          : "flex flex-col gap-4 rounded-[var(--ai4j-radius-lg)] border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-4",
        className,
      )}
    >
      <div className={cn("flex flex-wrap items-center justify-between gap-2", flat ? "pb-2" : "border-b border-[var(--ai4j-border-subtle)] pb-3")}>
        <div className={cn("flex items-center gap-2", flat ? "text-xs font-medium text-[var(--ai4j-text-muted)]" : "text-[14px] font-semibold text-[var(--ai4j-text-primary)]")}>
          <Bell className={cn(flat ? "h-3.5 w-3.5" : "h-4 w-4", "text-[var(--ai4j-text-muted)]")} />
          <span>{t("harness.system.crossChannelTitle")}</span>
        </div>
        <div className="flex flex-wrap items-center gap-2">
          <div
            data-testid="cross-channel-quiet-hours"
            className={cn(
              "inline-flex items-center gap-1.5 text-xs",
              flat
                ? "text-[var(--ai4j-text-dim)]"
                : "rounded-[var(--ai4j-radius-sm)] border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-2.5 py-1 text-[var(--ai4j-text-secondary)]",
            )}
          >
            <Moon className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" />
            <span>{t(effectiveQuiet ? "harness.system.quietHoursActive" : "harness.system.quietHoursInactive")}</span>
          </div>
          {flat && (
            <Button type="button" variant="ghost" size="sm" data-testid="daily-digest-refresh-btn" disabled={refreshingDigest} onClick={() => void handleRefreshDigest()}>
              <RefreshCw className={cn("h-3.5 w-3.5", refreshingDigest && "animate-spin")} />
              <span>{digest?.dateKey || t("harness.system.dailyDigestRefresh")}</span>
            </Button>
          )}
        </div>
      </div>

      {/* Pending / Resolved Cross-Channel Escalations */}
      <div className={cn(flat ? "divide-y divide-[var(--ai4j-border-subtle)] border-t border-[var(--ai4j-border-subtle)]" : "flex flex-col gap-2.5")}>
        {escalations.length === 0 ? (
          <div className={cn(flat ? "px-3 py-3 text-xs text-[var(--ai4j-text-muted)]" : "rounded-[var(--ai4j-radius-md)] bg-[var(--ai4j-surface-1)] px-3.5 py-4 text-center text-xs text-[var(--ai4j-text-muted)]")}>
            {t("harness.system.escalationEmpty")}
          </div>
        ) : (
          escalations.map((esc) => {
            const staleNotice = staleNoticeById[esc.escalationId]
            const isResolvedOther =
              esc.status !== "PENDING" && esc.resolvedChannel && esc.resolvedChannel !== "desktop"
            const invalidationBanner =
              staleNotice ||
              (isResolvedOther
                ? isEn
                  ? `Already resolved via ${formatChannel(esc.resolvedChannel || "")}; this card is invalidated`
                  : `已由${formatChannel(esc.resolvedChannel || "")}处理，当前卡片已失效`
                : null)
            const locked = esc.status !== "PENDING" || Boolean(staleNotice)
            return (
              <div
                key={esc.escalationId}
                data-testid={`escalation-card-${esc.escalationId}`}
                className={cn(
                  "flex flex-col gap-2.5",
                  flat
                    ? "px-3 py-3"
                    : "rounded-[var(--ai4j-radius-md)] border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3.5",
                )}
              >
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <div className="flex min-w-0 flex-wrap items-center gap-2">
                    <span className="text-[14px] font-medium text-[var(--ai4j-text-primary)]">{esc.title}</span>
                    <Badge variant={esc.status === "PENDING" ? "amber" : esc.status === "APPROVED" ? "emerald" : "outline"}>
                      {t(
                        esc.status === "PENDING"
                          ? "harness.system.escalationPendingBadge"
                          : esc.status === "APPROVED"
                            ? "harness.system.escalationApprovedBadge"
                            : "harness.system.escalationRejectedBadge",
                      )}
                    </Badge>
                    <span
                      data-testid={`escalation-version-${esc.escalationId}`}
                      className="rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 font-mono text-xs tabular-nums text-[var(--ai4j-text-muted)]"
                    >
                      {t("harness.system.escalationVersionPrefix")} v{esc.version}
                    </span>
                  </div>
                  <div className="flex flex-wrap items-center gap-1.5">
                    {esc.activeChannels.map((ch) => (
                      <Badge key={ch} variant="outline" className="text-xs">
                        {formatChannel(ch)}
                      </Badge>
                    ))}
                  </div>
                </div>

                {esc.summary && (
                  <p className="text-xs leading-relaxed text-[var(--ai4j-text-secondary)]">{esc.summary}</p>
                )}

                {invalidationBanner && (
                  <div
                    data-testid="escalation-stale-banner"
                    role="status"
                    className="flex items-center gap-2 rounded-[var(--ai4j-radius-sm)] border border-[var(--ai4j-warning-border)] bg-[var(--ai4j-warning-soft)] px-3 py-2 text-xs text-[var(--ai4j-warning)]"
                  >
                    <AlertTriangle className="h-3.5 w-3.5 shrink-0" />
                    <span>{invalidationBanner}</span>
                  </div>
                )}

                <div className="flex flex-wrap items-center justify-between gap-2 pt-0.5">
                  <div className="flex items-center gap-1.5 text-xs text-[var(--ai4j-text-muted)]">
                    <ShieldCheck className="h-3.5 w-3.5" />
                    <span>{formatScope(esc.overrideScope)}</span>
                  </div>
                  <div className="flex flex-wrap items-center gap-2">
                    <Button type="button" variant="ghost" size="sm" data-testid="escalation-reject-btn" disabled={locked || busyEscId === esc.escalationId} onClick={() => void handleResolve(esc, "reject")}>
                      <X className="h-3.5 w-3.5" /><span>{t("harness.system.escalationRejectBtn")}</span>
                    </Button>
                    <Button type="button" variant="primary" size="sm" data-testid="escalation-approve-once-btn" disabled={locked || busyEscId === esc.escalationId} onClick={() => void handleResolve(esc, "approve_once")}>
                      {busyEscId === esc.escalationId ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Check className="h-3.5 w-3.5" />}
                      <span>{t("harness.system.escalationApproveOnceBtn")}</span>
                    </Button>
                  </div>
                </div>
              </div>
            )
          })
        )}

        {flat && (
          <div data-testid="daily-digest-section" className="px-3 py-3">
            {!digest || digest.entries.length === 0 ? (
              <div className="flex flex-wrap items-center justify-between gap-2 text-xs">
                <span className="font-medium text-[var(--ai4j-text-secondary)]">{t("harness.system.dailyDigestTitle")}</span>
                <span className="text-[var(--ai4j-text-muted)]">{t("harness.system.dailyDigestEmpty")}</span>
              </div>
            ) : (
              <div className="flex flex-col gap-2">
                <div className="flex items-center gap-2 text-xs font-medium text-[var(--ai4j-text-secondary)]">
                  <span>{t("harness.system.dailyDigestTitle")}</span>
                  {digest.silentRoutinePassCount > 0 && (
                    <span className="font-mono tabular-nums text-[var(--ai4j-text-muted)]">
                      {digest.silentRoutinePassCount} {t("harness.system.dailyDigestSilentPasses")}
                    </span>
                  )}
                </div>
                {renderDigestEntries(digest.entries)}
              </div>
            )}
          </div>
        )}
      </div>

      {/* Deduplicated Daily Digest (card variant) */}
      {!flat && (
      <div
        data-testid="daily-digest-section"
        className="flex flex-col gap-2 rounded-[var(--ai4j-radius-md)] border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3.5"
      >
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div className="flex items-center gap-2 text-[14px] font-medium text-[var(--ai4j-text-primary)]">
            <span>{t("harness.system.dailyDigestTitle")}</span>
            {digest && digest.silentRoutinePassCount > 0 && (
              <span className="font-mono text-xs tabular-nums text-[var(--ai4j-text-muted)]">
                {digest.silentRoutinePassCount} {t("harness.system.dailyDigestSilentPasses")}
              </span>
            )}
          </div>
          <Button type="button" variant="ghost" size="sm" data-testid="daily-digest-refresh-btn" disabled={refreshingDigest} onClick={() => void handleRefreshDigest()}>
            <RefreshCw className={cn("h-3.5 w-3.5", refreshingDigest && "animate-spin")} />
            <span>{digest?.dateKey || t("harness.system.dailyDigestRefresh")}</span>
          </Button>
        </div>
        {!digest || digest.entries.length === 0 ? (
          <div className="text-xs text-[var(--ai4j-text-muted)]">{t("harness.system.dailyDigestEmpty")}</div>
        ) : (
          renderDigestEntries(digest.entries)
        )}
      </div>
      )}

      {/* Destructive / Lifecycle Management Trigger Row */}
      {schedules.length > 0 && (
        <div className={cn("flex flex-col gap-2", flat && "border-t border-[var(--ai4j-border-subtle)] px-3 pt-3")}>
          {lifecycleBanner && (
            <div
              data-testid="schedule-lifecycle-result"
              className="rounded-[var(--ai4j-radius-sm)] border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-3 py-2 text-xs text-[var(--ai4j-text-secondary)]"
            >
              {lifecycleBanner}
            </div>
          )}
          <div className="flex flex-wrap items-center gap-2">
            {schedules.map((sc) => (
              <Button
                key={sc.scheduleId}
                type="button"
                variant="outline"
                size="sm"
                data-testid={`schedule-lifecycle-open-${sc.scheduleId}`}
                onClick={() => {
                  setSelectedAction("PAUSE_FUTURE_TRIGGERS")
                  setLifecycleTarget(sc)
                }}
              >
                <Pause className="h-3 w-3" />
                <span>
                  {sc.name} · {t("harness.system.lifecycleManageBtn")}
                </span>
              </Button>
            ))}
          </div>
        </div>
      )}

      {/* Radix Dialog separating Pause Future / Stop Current / Delete Schedule */}
      <Dialog open={Boolean(lifecycleTarget)} onOpenChange={(open) => { if (!open) setLifecycleTarget(null) }}>
        <DialogContent data-testid="schedule-lifecycle-dialog" className="max-w-md">
          <DialogHeader>
            <DialogTitle>{t("harness.system.lifecycleDialogTitle")}</DialogTitle>
            <DialogDescription>{lifecycleTarget?.name || ""}</DialogDescription>
          </DialogHeader>
          <ScheduleLifecycleDialogBody
            selectedAction={selectedAction}
            onSelectAction={setSelectedAction}
            busy={lifecycleBusy}
            onCancel={() => setLifecycleTarget(null)}
            onConfirm={() => void handleConfirmLifecycle()}
          />
        </DialogContent>
      </Dialog>
    </section>
  )
}

export function ScheduleLifecycleDialogBody({
  selectedAction,
  onSelectAction,
  busy = false,
  onCancel,
  onConfirm,
}: {
  selectedAction: ScheduleLifecycleAction
  onSelectAction: (action: ScheduleLifecycleAction) => void
  busy?: boolean
  onCancel: () => void
  onConfirm: () => void
}) {
  const { t } = useTranslation()
  return (
    <>
      <div className="flex flex-col gap-2 py-2">
        {LIFECYCLE_OPTIONS.map((opt) => {
          const active = selectedAction === opt.action
          return (
            <button
              key={opt.action}
              type="button"
              data-testid={`lifecycle-option-${opt.action}`}
              onClick={() => onSelectAction(opt.action)}
              className={cn(
                "flex cursor-pointer flex-col gap-1 rounded-[var(--ai4j-radius-md)] border p-3 text-left transition-colors",
                active
                  ? opt.destructive
                    ? "border-[var(--ai4j-danger-border)] bg-[var(--ai4j-danger-soft)]"
                    : "border-[var(--ai4j-accent-border)] bg-[var(--ai4j-accent-soft)]"
                  : "border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] hover:border-[var(--ai4j-border-strong)]",
              )}
            >
              <div className="flex items-center gap-2 text-[14px] font-medium text-[var(--ai4j-text-primary)]">
                {opt.action === "PAUSE_FUTURE_TRIGGERS" && <Pause className="h-3.5 w-3.5" />}
                {opt.action === "STOP_CURRENT_RUN" && <Square className="h-3.5 w-3.5" />}
                {opt.action === "DELETE_SCHEDULE" && <Trash2 className="h-3.5 w-3.5 text-[var(--ai4j-danger)]" />}
                <span>{t(opt.titleKey)}</span>
              </div>
              <span className="text-[12px] leading-relaxed text-[var(--ai4j-text-muted)]">
                {t(opt.impactKey)}
              </span>
            </button>
          )
        })}
      </div>
      <DialogFooter>
        <Button type="button" variant="ghost" size="sm" onClick={onCancel}>
          {t("common.cancel")}
        </Button>
        <Button
          type="button"
          variant={selectedAction === "DELETE_SCHEDULE" ? "destructive" : "primary"}
          size="sm"
          data-testid="schedule-lifecycle-confirm-btn"
          disabled={busy}
          onClick={onConfirm}
          className={cn(
            selectedAction === "DELETE_SCHEDULE" &&
              "border-transparent bg-[var(--radix-red-solid)] text-white hover:bg-[var(--radix-red-solid-hover)]",
          )}
        >
          {busy && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
          <span>{t("harness.system.lifecycleConfirmBtn")}</span>
        </Button>
      </DialogFooter>
    </>
  )
}

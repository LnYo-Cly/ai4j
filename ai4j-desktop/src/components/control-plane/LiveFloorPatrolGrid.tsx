import { AlertCircle, ArrowUp, Bot, CheckCircle2, Cpu, Eye, FileDiff, GitBranch, Loader2, MessageSquare, ShieldAlert, Users } from "lucide-react"
import { useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { RuntimeCliIcon } from "@/components/control-plane/AgentCliIcon"
import { EmptyState } from "@/components/control-plane/controlPlanePrimitives"
import { formatShortId } from "@/components/control-plane/harnessShared"
import { Badge } from "@/components/ui/badge"
import { cn, formatDuration, formatRelativeTime } from "@/lib/utils"
import {
  normalizeActivityQuadState,
  resolveAgentEntityKind,
  resolveWorkerExecution,
  resolveWorkerLockedModel,
  type UnifiedActivityState,
} from "@/lib/workerRouting"
import type { AgentActivityItem, HarnessOverview, RuntimeInstanceItem } from "@/types"

export function resolveActivityRuntime(
  act: AgentActivityItem,
  runtimes: RuntimeInstanceItem[],
): RuntimeInstanceItem | null {
  const instanceId = (act.runtimeInstanceId || "").trim()
  if (instanceId) {
    const byInstance = runtimes.find((r) => r.id === instanceId || r.name === instanceId)
    if (byInstance) return byInstance
  }
  const rtType = (act.runtimeType || "").trim()
  return rtType ? runtimes.find((r) => r.runtimeType === rtType) ?? null : null
}

export interface LiveFloorPatrolGridProps {
  client: Pick<DesktopDaemonClient, "steerExecution">
  overview: HarnessOverview | null
  activeModel?: string
  onInspectActivity: (activityId: string) => void
  onContinueInChat: (prompt: string) => void
  onOpenFile?: (path: string, opts?: { preferDiff?: boolean }) => void
  onToast: (msg: string) => void
}

type QuadFilter = "all" | UnifiedActivityState

const STATE_STYLE: Record<UnifiedActivityState, { dot: string; badge: "blue" | "amber" | "rose" | "emerald"; key: string }> = {
  working: { dot: "bg-[var(--radix-blue-9)]", badge: "blue", key: "harness.runtime.patrolWorking" },
  needs_you: { dot: "bg-[var(--radix-amber-9)]", badge: "amber", key: "harness.runtime.patrolNeedsYou" },
  blocked: { dot: "bg-[var(--radix-red-9)]", badge: "rose", key: "harness.runtime.patrolBlocked" },
  done: { dot: "bg-[var(--radix-green-9)]", badge: "emerald", key: "harness.runtime.patrolDone" },
}

export function LiveFloorPatrolGrid({
  client,
  overview,
  activeModel,
  onInspectActivity,
  onContinueInChat,
  onOpenFile,
  onToast,
}: LiveFloorPatrolGridProps) {
  const { t } = useTranslation()
  const activities = overview?.agents?.activities ?? []
  const runtimes = overview?.runtimes ?? []
  const [filter, setFilter] = useState<QuadFilter>("all")
  const [steerDrafts, setSteerDrafts] = useState<Record<string, string>>({})
  const [busyId, setBusyId] = useState<string | null>(null)

  const enriched = useMemo(
    () =>
      activities.map((act) => ({
        act,
        state: normalizeActivityQuadState(act, overview),
        entity: resolveAgentEntityKind(act),
        exec: resolveWorkerExecution(act, overview),
        locked: resolveWorkerLockedModel(act, runtimes, activeModel),
        runtime: resolveActivityRuntime(act, runtimes),
      })),
    [activities, overview, runtimes, activeModel],
  )

  const counts = useMemo(() => {
    const c: Record<QuadFilter, number> = { all: enriched.length, working: 0, needs_you: 0, blocked: 0, done: 0 }
    for (const row of enriched) c[row.state] += 1
    return c
  }, [enriched])

  const visible = useMemo(
    () => (filter === "all" ? enriched : enriched.filter((r) => r.state === filter)),
    [enriched, filter],
  )

  const handleQuickSteer = async (act: AgentActivityItem, executionId: string, version?: number) => {
    const text = (steerDrafts[act.id] || "").trim()
    if (!text || busyId) return
    setBusyId(act.id)
    try {
      await client.steerExecution(executionId, text, version)
      setSteerDrafts((prev) => ({ ...prev, [act.id]: "" }))
      onToast(t("harness.runtime.patrolSteerSent", { name: act.label || act.id }))
    } catch (err) {
      onToast(err instanceof Error ? err.message : String(err))
    } finally {
      setBusyId(null)
    }
  }

  return (
    <div data-testid="live-floor-patrol-grid" className="flex min-h-0 flex-1 flex-col overflow-hidden bg-[var(--ai4j-surface-0)]">
      <div className="flex shrink-0 flex-wrap items-center gap-1.5 border-b border-[var(--ai4j-border-subtle)] px-4 py-2 sm:px-6">
        {(
          [
            ["all", "harness.runtime.patrolAll"],
            ["working", "harness.runtime.patrolWorking"],
            ["needs_you", "harness.runtime.patrolNeedsYou"],
            ["blocked", "harness.runtime.patrolBlocked"],
            ["done", "harness.runtime.patrolDone"],
          ] as const
        ).map(([id, key]) => (
          <button
            key={id}
            type="button"
            data-testid={`patrol-filter-${id}`}
            onClick={() => setFilter(id)}
            className={cn(
              "inline-flex cursor-pointer items-center gap-1.5 rounded-full px-2.5 py-1 text-[12px] transition-colors",
              filter === id
                ? "bg-[var(--ai4j-accent-soft)] font-medium text-[var(--ai4j-accent)]"
                : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
            )}
          >
            {id !== "all" && <span className={cn("h-1.5 w-1.5 rounded-full", STATE_STYLE[id].dot)} />}
            <span>{t(key)}</span>
            <span className="font-mono text-[12px] opacity-75">{counts[id]}</span>
          </button>
        ))}
      </div>

      <div className="min-h-0 flex-1 overflow-y-auto p-4 sm:p-6">
        {visible.length === 0 ? (
          <EmptyState className="h-full" title={t("harness.runtime.patrolEmpty")} />
        ) : (
          <div className="grid grid-cols-1 gap-3 md:grid-cols-2 xl:grid-cols-3">
            {visible.map(({ act, state, entity, exec, locked, runtime }) => {
              const stMeta = STATE_STYLE[state]
              const latestStep = act.steps?.[act.steps.length - 1]
              const canSteer = state === "working" && Boolean(exec.executionId)
              const activityLine = latestStep
                ? `${latestStep.name || latestStep.kind}${latestStep.summary ? ` ${latestStep.summary}` : ""}`
                : (act.liveOutput || act.outputPreview || act.summary || t("harness.runtime.patrolStepIdle")).trim()
              return (
                <article
                  key={act.id}
                  data-testid={`patrol-card-${act.id}`}
                  data-quad-state={state}
                  data-entity-kind={entity.kind}
                  className="flex flex-col justify-between gap-3 rounded-[var(--ai4j-radius-lg)] border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-elevated)] p-3.5 transition-colors duration-250 ease-out hover:border-[var(--ai4j-border-strong)]"
                >
                  <div className="space-y-2">
                    <div className="flex items-start justify-between gap-2">
                      <div className="flex min-w-0 items-center gap-2">
                        {runtime ? (
                          <RuntimeCliIcon runtime={runtime} className="h-4 w-4 shrink-0" />
                        ) : entity.kind === "squad" ? (
                          <Users className="h-4 w-4 shrink-0 text-[var(--ai4j-accent)]" />
                        ) : entity.kind === "subagent" ? (
                          <Bot className="h-4 w-4 shrink-0 text-[var(--ai4j-skill)]" />
                        ) : (
                          <Cpu className="h-4 w-4 shrink-0 text-emerald-500" />
                        )}
                        <div className="min-w-0">
                          <h4 className="truncate text-[14px] font-semibold text-[var(--ai4j-text-primary)]">{act.label || act.role || act.id}</h4>
                          <div className="mt-0.5 flex flex-wrap items-center gap-1 font-mono text-[12px] text-[var(--ai4j-text-dim)]">
                            <span className="inline-flex items-center gap-0.5 rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 text-[var(--ai4j-text-secondary)]">
                              {entity.isolatedWorktree && <GitBranch className="h-2.5 w-2.5 shrink-0" />}
                              <span>{t(entity.labelKey)}</span>
                            </span>
                            {act.taskId && <span>{formatShortId(act.taskId)}</span>}
                            <span className="truncate">{locked.label}</span>
                          </div>
                        </div>
                      </div>
                      <Badge variant={stMeta.badge} className="shrink-0 gap-1">
                        {state === "working" ? <Loader2 className="h-2.5 w-2.5 animate-spin" /> : state === "needs_you" ? <ShieldAlert className="h-2.5 w-2.5" /> : state === "blocked" ? <AlertCircle className="h-2.5 w-2.5" /> : <CheckCircle2 className="h-2.5 w-2.5" />}
                        <span>{t(stMeta.key)}</span>
                      </Badge>
                    </div>

                    <div className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-2.5 py-2 font-mono text-[12px] leading-relaxed text-[var(--ai4j-text-secondary)]">
                      <div className="line-clamp-2 break-words">{activityLine}</div>
                      <div className="mt-1.5 flex flex-wrap items-center justify-between gap-2 text-[12px] text-[var(--ai4j-text-dim)]">
                        <span>
                          {act.changedFiles && act.changedFiles.length > 0 ? (
                            <button
                              type="button"
                              onClick={() => act.changedFiles?.[0] && onOpenFile?.(act.changedFiles[0], { preferDiff: true })}
                              className="inline-flex cursor-pointer items-center gap-1 text-[var(--ai4j-accent)] hover:underline"
                            >
                              <FileDiff className="h-3 w-3" />
                              <span>{t("harness.runtime.patrolChangedFiles", { count: act.changedFiles.length })}</span>
                            </button>
                          ) : (
                            <span>{t("overviewPanel.workerStepCount", { count: act.steps?.length ?? 0 })}</span>
                          )}
                        </span>
                        <span>
                          {act.durationMs && act.durationMs > 0
                            ? formatDuration(act.durationMs)
                            : act.startedAtEpochMs || act.startedAtMs
                              ? formatRelativeTime((act.startedAtEpochMs ?? act.startedAtMs)!)
                              : ""}
                        </span>
                      </div>
                    </div>
                  </div>

                  <div className="space-y-2">
                    {canSteer && exec.executionId && (
                      <div className="flex items-center gap-1.5 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2.5 py-1 focus-within:border-[var(--ai4j-accent)]">
                        <input
                          type="text"
                          data-testid={`patrol-steer-input-${act.id}`}
                          value={steerDrafts[act.id] || ""}
                          disabled={busyId === act.id}
                          onChange={(e) => setSteerDrafts((prev) => ({ ...prev, [act.id]: e.target.value }))}
                          onKeyDown={(e) => {
                            if (e.key === "Enter" && !e.shiftKey) {
                              e.preventDefault()
                              void handleQuickSteer(act, exec.executionId!, exec.version)
                            }
                          }}
                          placeholder={t("harness.runtime.patrolSteerPlaceholder")}
                          className="min-w-0 flex-1 bg-transparent text-[12px] text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] focus:outline-none"
                        />
                        <button
                          type="button"
                          data-testid={`patrol-steer-btn-${act.id}`}
                          disabled={busyId === act.id || !(steerDrafts[act.id] || "").trim()}
                          onClick={() => void handleQuickSteer(act, exec.executionId!, exec.version)}
                          aria-label={t("harness.runtime.patrolSteerSend")}
                          className="flex h-6 w-6 shrink-0 cursor-pointer items-center justify-center rounded-full bg-[var(--ai4j-accent)] text-[var(--ai4j-accent-fg)] disabled:cursor-not-allowed disabled:bg-[var(--ai4j-surface-2)] disabled:text-[var(--ai4j-text-dim)]"
                        >
                          {busyId === act.id ? <Loader2 className="h-3 w-3 animate-spin" /> : <ArrowUp className="h-3 w-3" />}
                        </button>
                      </div>
                    )}
                    <div className="flex items-center justify-between gap-2 pt-0.5">
                      <button
                        type="button"
                        data-testid={`patrol-inspect-${act.id}`}
                        onClick={() => onInspectActivity(act.id)}
                        className="inline-flex cursor-pointer items-center gap-1 rounded-lg px-2 py-1 text-[12px] font-medium text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]"
                      >
                        <Eye className="h-3.5 w-3.5" />
                        <span>{t("harness.runtime.patrolInspect")}</span>
                      </button>
                      <button
                        type="button"
                        onClick={() => onContinueInChat(act.label || act.id)}
                        className="inline-flex cursor-pointer items-center gap-1 rounded-lg px-2 py-1 text-[12px] font-medium text-[var(--ai4j-accent)] hover:bg-[var(--ai4j-accent-soft)]"
                      >
                        <MessageSquare className="h-3.5 w-3.5" />
                        <span>{t("harness.runtime.patrolContinueChat")}</span>
                      </button>
                    </div>
                  </div>
                </article>
              )
            })}
          </div>
        )}
      </div>
    </div>
  )
}

import {
  AlertCircle, CheckCircle2, ChevronDown, ChevronRight, FileCheck2, Fingerprint, GitCommit,
  Globe, Loader2, RefreshCw, Scale, Search, ShieldAlert, ShieldCheck, Sparkles, X,
} from "lucide-react"
import { useCallback, useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { traceHarnessPath } from "@/api/icebergClient"
import { SurfaceOverlapAdvisoryStrip } from "@/components/control-plane/SurfaceOverlapAdvisoryStrip"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog"
import { Input } from "@/components/ui/input"
import { SegmentedControl } from "@/components/ui/segmented-control"
import {
  executeOverlapDependsOn, executeOverlapSteer, OverlapNoActiveExecutionError,
} from "@/lib/surfaceOverlapActions"
import { cn, formatRelativeTime } from "@/lib/utils"
import type { HarnessOverview } from "@/types"
import type {
  IcebergEnrichedTask, IcebergLedgerSubTab, IcebergTaskInspectTarget, IcebergTraceResponse,
} from "@/types/iceberg"
import type { SurfaceOverlapAdvisory } from "@/types/surfaceOverlap"

export interface ProjectLedgerViewProps {
  client: DesktopDaemonClient
  overview: HarnessOverview | null
  activeWorkspacePath: string | null
  boundCenter?: { name: string; projectKey?: string | null } | null
  selectedTaskId?: string | null
  onSelectTask: (target: IcebergTaskInspectTarget) => void
  onRefresh: () => void | Promise<void>
  onApproveTask: (task: IcebergEnrichedTask) => Promise<void>
}

const ATTENTION = new Set(["IN_REVIEW", "BLOCKED", "WAITING"])

function attentionRank(status: string): number {
  const u = (status || "").toUpperCase()
  return u === "BLOCKED" ? 0 : u === "IN_REVIEW" ? 1 : u === "WAITING" ? 2 : u === "ACTIVE" ? 3 : 4
}

function statusVariant(status: string): "amber" | "rose" | "blue" | "emerald" | "default" {
  const u = (status || "").toUpperCase()
  return u === "BLOCKED" ? "rose" : u === "IN_REVIEW" || u === "WAITING" ? "amber" : u === "ACTIVE" ? "blue" : u === "DONE" ? "emerald" : "default"
}

export function ProjectLedgerView({
  client, overview, activeWorkspacePath, boundCenter, selectedTaskId, onSelectTask, onRefresh, onApproveTask,
}: ProjectLedgerViewProps) {
  const { t } = useTranslation()
  const [subTab, setSubTab] = useState<IcebergLedgerSubTab>("progress")
  const [completedOpen, setCompletedOpen] = useState(true)
  const [refreshing, setRefreshing] = useState(false)
  const [busyKey, setBusyKey] = useState<string | null>(null)
  const [actionError, setActionError] = useState<string | null>(null)
  const [actionNotice, setActionNotice] = useState<string | null>(null)
  const [approveTarget, setApproveTarget] = useState<IcebergEnrichedTask | null>(null)
  const [traceQuery, setTraceQuery] = useState("")
  const [traceResult, setTraceResult] = useState<IcebergTraceResponse | null>(null)
  const [traceLoading, setTraceLoading] = useState(false)
  const [traceError, setTraceError] = useState<string | null>(null)
  const traceAbortRef = useRef<AbortController | null>(null)

  // DEF-UI-11: reset trace input & results cleanly whenever workspace changes
  useEffect(() => {
    traceAbortRef.current?.abort(); traceAbortRef.current = null
    setTraceQuery(""); setTraceResult(null); setTraceError(null); setTraceLoading(false)
    setApproveTarget(null); setActionError(null); setActionNotice(null)
  }, [activeWorkspacePath])

  const executeTrace = useCallback(async (raw: string) => {
    const q = raw.trim()
    traceAbortRef.current?.abort()
    if (!q) { setTraceResult(null); setTraceError(null); setTraceLoading(false); return }
    const ctrl = new AbortController()
    traceAbortRef.current = ctrl
    setTraceLoading(true); setTraceError(null)
    try {
      const res = await traceHarnessPath(client, q, 50, ctrl.signal)
      if (!ctrl.signal.aborted) setTraceResult(res)
    } catch (err) {
      if (!ctrl.signal.aborted) setTraceError(err instanceof Error ? err.message : String(err))
    } finally {
      if (!ctrl.signal.aborted) setTraceLoading(false)
    }
  }, [client])

  useEffect(() => {
    if (subTab !== "consensus") return
    const q = traceQuery.trim()
    if (!q) { traceAbortRef.current?.abort(); setTraceResult(null); setTraceError(null); setTraceLoading(false); return }
    const timer = window.setTimeout(() => void executeTrace(q), 250)
    return () => window.clearTimeout(timer)
  }, [traceQuery, subTab, executeTrace])

  const { inProgressTasks, completedTasks, approvedSubIds } = useMemo(() => {
    const subs = new Map((overview?.submissions || []).map((s) => [s.submissionId, s]))
    const revs = new Map((overview?.executionReviews || []).map((r) => [r.submissionId, r]))
    const evByTask = new Map<string, number>()
    for (const ev of overview?.evidence || []) if (ev.taskId) evByTask.set(ev.taskId, (evByTask.get(ev.taskId) || 0) + 1)
    const approved = new Set((overview?.consents || []).filter((c) => c.approved && c.submissionId).map((c) => c.submissionId))

    const enriched: IcebergEnrichedTask[] = ((overview?.tasks || []) as IcebergEnrichedTask[]).map((task) => {
      const sub = task.submissionId ? subs.get(task.submissionId) : undefined
      const rev = task.submissionId ? revs.get(task.submissionId) : undefined
      return {
        ...task,
        submissionDigest: task.submissionDigest || sub?.submissionDigest || null,
        reviewVerdict: task.reviewVerdict || rev?.verdict || null,
        evidenceCount: typeof task.evidenceCount === "number" ? task.evidenceCount : (evByTask.get(task.taskId) ?? sub?.evidenceIds?.length ?? 0),
        blockingFindingsCount: typeof task.blockingFindingsCount === "number" ? task.blockingFindingsCount : (rev?.findings?.filter((f) => f?.blocking).length ?? 0),
      }
    })
    const active = enriched
      .filter((x) => { const u = (x.status || "").toUpperCase(); return u !== "DONE" && u !== "CANCELLED" })
      .sort((a, b) => (attentionRank(a.status) - attentionRank(b.status)) || ((b.updatedAtEpochMs || b.createdAtEpochMs || 0) - (a.updatedAtEpochMs || a.createdAtEpochMs || 0)))
    const done = enriched
      .filter((x) => (x.status || "").toUpperCase() === "DONE")
      .sort((a, b) => (b.updatedAtEpochMs || b.createdAtEpochMs || 0) - (a.updatedAtEpochMs || a.createdAtEpochMs || 0))
    return { inProgressTasks: active, completedTasks: done, approvedSubIds: approved }
  }, [overview])

  const { activeDecisions, rejectedDecisions, facts } = useMemo(() => {
    const all = overview?.decisions || []
    const isRejected = (s: string) => { const u = (s || "").toUpperCase(); return u === "REJECTED" || u === "FALSIFIED" }
    return {
      activeDecisions: all.filter((d) => !isRejected(d.status)),
      rejectedDecisions: all.filter((d) => isRejected(d.status)),
      facts: overview?.facts || [],
    }
  }, [overview])

  const surfaceOverlaps = useMemo(
    () => overview?.surfaceOverlaps ?? [],
    [overview?.surfaceOverlaps],
  )
  const overlapTaskIds = useMemo(() => {
    const set = new Set<string>()
    for (const ov of surfaceOverlaps) {
      if (ov.taskId) set.add(ov.taskId)
      if (ov.targetTaskId) set.add(ov.targetTaskId)
    }
    return set
  }, [surfaceOverlaps])

  const handleAddOverlapDependsOn = async (fromTaskId: string, toTaskId: string) => {
    setBusyKey(`dep:${fromTaskId}:${toTaskId}`); setActionError(null); setActionNotice(null)
    try {
      await executeOverlapDependsOn(client, fromTaskId, toTaskId)
      await onRefresh()
      setActionNotice(t("overlap.dependsOnAddedToast", { from: fromTaskId, to: toTaskId }))
    } catch (err) {
      setActionError(err instanceof Error ? err.message : String(err))
    } finally { setBusyKey(null) }
  }

  const handleSteerOverlap = async (ov: SurfaceOverlapAdvisory) => {
    setBusyKey(`steer:${ov.taskId}:${ov.targetTaskId}`); setActionError(null); setActionNotice(null)
    try {
      const instructions = t("overlap.steerInstruction", {
        peerId: ov.taskId,
        paths: (ov.paths ?? []).slice(0, 3).join(", ") || ov.title || ov.taskId,
      })
      const exec = await executeOverlapSteer(client, overview, ov, instructions)
      await onRefresh()
      setActionNotice(t("overlap.steerSentToast", { targetTaskId: ov.targetTaskId, executionId: exec.executionId }))
    } catch (err) {
      if (err instanceof OverlapNoActiveExecutionError) {
        setActionError(t("overlap.steerNoActiveExecution", { targetTaskId: err.targetTaskId }))
      } else {
        setActionError(err instanceof Error ? err.message : String(err))
      }
    } finally { setBusyKey(null) }
  }

  const handleRefresh = async () => {
    setRefreshing(true)
    try { await onRefresh() } finally { setRefreshing(false) }
  }

  const handleResolveDecision = async (decisionId: string, status: "ACCEPTED" | "REJECTED") => {
    setBusyKey(`dec-${decisionId}`); setActionError(null)
    try { await client.resolveHarnessDecision(decisionId, status); await onRefresh() }
    catch (err) { setActionError(err instanceof Error ? err.message : String(err)) }
    finally { setBusyKey(null) }
  }

  const handleConfirmApprove = async () => {
    if (!approveTarget) return
    setBusyKey(`approve-${approveTarget.taskId}`); setActionError(null)
    try { await onApproveTask(approveTarget); setApproveTarget(null) }
    catch (err) { setActionError(err instanceof Error ? err.message : String(err)) }
    finally { setBusyKey(null) }
  }

  return (
    <div data-testid="iceberg-project-ledger" className="flex h-full min-h-0 flex-1 flex-col bg-[var(--ai4j-surface-0)] text-[var(--ai4j-text-primary)]">
      <div className="flex shrink-0 flex-wrap items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] px-6 py-3">
        <SegmentedControl
          value={subTab}
          onValueChange={setSubTab}
          size="sm"
          options={[
            { value: "progress", label: t("iceberg.tabProgress"), count: inProgressTasks.length, testId: "ledger-subtab-progress" },
            { value: "consensus", label: t("iceberg.tabConsensus"), count: activeDecisions.length + rejectedDecisions.length + facts.length, testId: "ledger-subtab-consensus" },
          ]}
        />
        <Button size="sm" variant="outline" disabled={refreshing} onClick={() => void handleRefresh()}>
          <RefreshCw className={cn("h-3.5 w-3.5", refreshing && "animate-spin")} />{t("common.refresh")}
        </Button>
      </div>

      <div className="min-h-0 flex-1 overflow-y-auto px-6 py-5">
        <div className="mx-auto max-w-4xl space-y-5">
          {boundCenter?.projectKey && (
            <div className="flex items-center gap-2 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3.5 py-2 text-[12px] text-[var(--ai4j-text-secondary)]">
              <Globe className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" />
              <span>{t("iceberg.scopedCenterBanner", { center: boundCenter.name, projectKey: boundCenter.projectKey })}</span>
            </div>
          )}

          {actionError && (
            <div data-testid="ledger-action-error" className="rounded-xl border border-rose-500/30 bg-rose-500/10 px-3.5 py-2 text-[12px] text-rose-600 dark:text-rose-300">{actionError}</div>
          )}
          {actionNotice && (
            <div data-testid="ledger-action-notice" className="rounded-xl border border-emerald-500/30 bg-emerald-500/10 px-3.5 py-2 text-[12px] text-emerald-700 dark:text-emerald-300">{actionNotice}</div>
          )}

          {subTab === "progress" ? (
            <>
              <SurfaceOverlapAdvisoryStrip
                overlaps={surfaceOverlaps}
                truncated={overview?.surfaceOverlapsTruncated}
                onSelectTask={(tid) => onSelectTask({ taskId: tid, workspacePath: activeWorkspacePath })}
                onAddDependsOn={(fromId, toId) => handleAddOverlapDependsOn(fromId, toId)}
                onSteerOverlap={(ov) => handleSteerOverlap(ov)}
                busyKey={busyKey}
                testId="iceberg-surface-overlap-strip"
              />
              <section className="space-y-2.5">
                <h2 className="px-1 text-[12.5px] font-semibold uppercase tracking-wide text-[var(--ai4j-text-muted)]">
                  {t("iceberg.inProgressSection")} ({inProgressTasks.length})
                </h2>

                {inProgressTasks.length === 0 ? (
                  <div className="rounded-2xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-6 py-10 text-center">
                    <Sparkles className="mx-auto h-5 w-5 text-[var(--ai4j-text-dim)]" />
                    <div className="mt-3 text-[14px] font-medium">{t("iceberg.noActiveTasks")}</div>
                    <p className="mx-auto mt-1 max-w-md text-[12px] text-[var(--ai4j-text-muted)]">{t("iceberg.noActiveTasksHint")}</p>
                  </div>
                ) : (
                  <div className="space-y-2">
                    {inProgressTasks.map((task) => {
                      const u = (task.status || "").toUpperCase()
                      const needsAttention = ATTENTION.has(u)
                      const selected = task.taskId === selectedTaskId
                      const canApprove = u === "IN_REVIEW" && Boolean(task.submissionId) && !(task.submissionId && approvedSubIds.has(task.submissionId))
                      return (
                        <div
                          key={task.taskId}
                          role="button"
                          tabIndex={0}
                          data-testid={`ledger-task-row-${task.taskId}`}
                          onClick={() => onSelectTask({ taskId: task.taskId, workspacePath: activeWorkspacePath })}
                          onKeyDown={(e) => { if (e.key === "Enter" || e.key === " ") { e.preventDefault(); onSelectTask({ taskId: task.taskId, workspacePath: activeWorkspacePath }) } }}
                          className={cn(
                            "cursor-pointer rounded-2xl border p-4 transition-colors",
                            selected ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)]/35"
                              : needsAttention ? "border-amber-500/35 bg-[var(--ai4j-surface-elevated)] hover:border-amber-500/55"
                              : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] hover:border-[var(--ai4j-border-strong)]",
                          )}
                        >
                          <div className="flex flex-wrap items-start justify-between gap-2">
                            <div className="min-w-0 flex-1">
                              <div className="flex flex-wrap items-center gap-1.5">
                                {needsAttention && <Badge variant="amber"><AlertCircle className="h-3 w-3" />{t("iceberg.needsAttentionTag")}</Badge>}
                                {overlapTaskIds.has(task.taskId) && (
                                  <Badge variant="amber" data-testid={`ledger-task-overlap-${task.taskId}`}>{t("overlap.rowBadge")}</Badge>
                                )}
                                <Badge variant={statusVariant(task.status)}>{task.status}</Badge>
                                <span className="font-mono text-[11px] text-[var(--ai4j-text-dim)]">{task.taskId}</span>
                              </div>
                              <div className="mt-1.5 text-[14px] font-semibold">{task.title}</div>
                              {(task.blockedReason || task.goal) && (
                                <p className={cn("mt-1 line-clamp-2 text-[12px]", task.blockedReason ? "text-rose-600 dark:text-rose-300" : "text-[var(--ai4j-text-muted)]")}>
                                  {task.blockedReason || task.goal}
                                </p>
                              )}
                            </div>
                            {canApprove && (
                              <Button size="sm" variant="primary" onClick={(e) => { e.stopPropagation(); setApproveTarget(task) }}>
                                <ShieldCheck className="h-3.5 w-3.5" />{t("iceberg.approveAndSign")}
                              </Button>
                            )}
                          </div>
                          <div className="mt-2.5 flex flex-wrap items-center gap-1.5">
                            {task.commitSha && <Badge variant="outline" className="font-mono text-[10.5px]"><GitCommit className="h-3 w-3 text-[var(--ai4j-text-muted)]" />{task.commitSha.slice(0, 7)}</Badge>}
                            {task.reviewVerdict && <Badge variant={task.reviewVerdict === "APPROVED" ? "emerald" : task.reviewVerdict === "REJECTED" ? "rose" : "amber"}>{task.reviewVerdict}</Badge>}
                            {typeof task.evidenceCount === "number" && <Badge variant="default">{t("iceberg.evidenceCountLabel")}: {task.evidenceCount}</Badge>}
                            {(task.blockingFindingsCount ?? 0) > 0 && <Badge variant="rose">{t("iceberg.blockingFindings", { count: task.blockingFindingsCount })}</Badge>}
                            {task.updatedAtEpochMs && <span className="ml-auto text-[11px] text-[var(--ai4j-text-dim)]">{formatRelativeTime(task.updatedAtEpochMs)}</span>}
                          </div>
                        </div>
                      )
                    })}
                  </div>
                )}
              </section>

              <section className="space-y-2">
                <button
                  type="button"
                  onClick={() => setCompletedOpen((v) => !v)}
                  className="flex cursor-pointer items-center gap-1.5 px-1 text-[12.5px] font-semibold uppercase tracking-wide text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)]"
                >
                  {completedOpen ? <ChevronDown className="h-3.5 w-3.5" /> : <ChevronRight className="h-3.5 w-3.5" />}
                  <span>{t("iceberg.completedSection")} ({completedTasks.length})</span>
                </button>
                {completedOpen && (
                  completedTasks.length === 0 ? (
                    <div className="px-1 text-[12px] text-[var(--ai4j-text-dim)]">{t("iceberg.noCompletedTasks")}</div>
                  ) : (
                    <div className="divide-y divide-[var(--ai4j-border-subtle)] overflow-hidden rounded-2xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]">
                      {completedTasks.map((task) => (
                        <button
                          key={task.taskId}
                          type="button"
                          data-testid={`ledger-task-row-${task.taskId}`}
                          onClick={() => onSelectTask({ taskId: task.taskId, workspacePath: activeWorkspacePath })}
                          className={cn(
                            "flex w-full cursor-pointer items-center justify-between gap-3 px-4 py-2.5 text-left transition-colors hover:bg-[var(--ai4j-surface-2)]",
                            task.taskId === selectedTaskId && "bg-[var(--ai4j-accent-soft)]/35",
                          )}
                        >
                          <div className="flex min-w-0 items-center gap-2">
                            <CheckCircle2 className="h-3.5 w-3.5 shrink-0 text-emerald-600 dark:text-emerald-400" />
                            <span className="truncate text-[13px] font-medium">{task.title}</span>
                          </div>
                          <div className="flex shrink-0 items-center gap-1.5">
                            {task.commitSha && <Badge variant="outline" className="font-mono text-[10.5px]">{task.commitSha.slice(0, 7)}</Badge>}
                            {typeof task.evidenceCount === "number" && <Badge variant="default">{t("iceberg.evidenceCountLabel")}: {task.evidenceCount}</Badge>}
                          </div>
                        </button>
                      ))}
                    </div>
                  )
                )}
              </section>
            </>
          ) : (
            <div className="space-y-5">
              <div className="rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-3.5">
                <div className="relative flex items-center">
                  <Search className="pointer-events-none absolute left-3 h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" />
                  <Input
                    data-testid="ledger-trace-input"
                    value={traceQuery}
                    onChange={(e) => setTraceQuery(e.target.value)}
                    onKeyDown={(e) => { if (e.key === "Enter") { e.preventDefault(); void executeTrace(traceQuery) } }}
                    placeholder={t("iceberg.tracePlaceholder")}
                    className="h-9 pl-8 pr-20 text-[12.5px]"
                  />
                  {traceQuery && (
                    <button
                      type="button"
                      onClick={() => { setTraceQuery(""); setTraceResult(null); setTraceError(null) }}
                      className="absolute right-2.5 inline-flex cursor-pointer items-center gap-1 rounded-md px-1.5 py-0.5 text-[11px] text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-surface-2)] hover:text-[var(--ai4j-text-primary)]"
                    >
                      <X className="h-3 w-3" />{t("iceberg.traceClear")}
                    </button>
                  )}
                </div>
                {traceLoading && (
                  <div className="mt-2.5 flex items-center gap-1.5 text-[12px] text-[var(--ai4j-text-muted)]">
                    <Loader2 className="h-3.5 w-3.5 animate-spin" />{t("iceberg.traceSearching")}
                  </div>
                )}
                {traceError && (
                  <div className="mt-2.5 rounded-lg border border-rose-500/30 bg-rose-500/10 px-2.5 py-1.5 text-[11.5px] text-rose-600 dark:text-rose-300">{traceError}</div>
                )}
                {traceResult && !traceLoading && (
                  <div className="mt-3 space-y-2 border-t border-[var(--ai4j-border-subtle)] pt-3 text-[12px]">
                    <div className="font-medium text-[var(--ai4j-text-secondary)]">{t("iceberg.traceMatches", { count: traceResult.totalMatches })}</div>
                    {traceResult.decisions.map((d) => {
                      const rej = d.status === "REJECTED" || d.status === "FALSIFIED"
                      const whyNotText = (d.whyNot || d.rejectedReason || "").trim()
                      const detailText = (d.rationale || d.chosenOption || "").trim()
                      const extraAlts = (d.alternatives || []).filter((alt) => alt && !whyNotText.includes(alt))
                      return (
                        <div key={d.decisionId} className={cn("rounded-xl border p-2.5", rej ? "border-rose-500/30 bg-rose-500/[0.04]" : "border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-elevated)]")}>
                          <div className="flex items-center gap-1.5"><Badge variant={rej ? "rose" : "blue"}>{d.status}</Badge><span className="font-medium">{d.question}</span></div>
                          {detailText && (
                            <div className="mt-1 text-[11.5px] text-[var(--ai4j-text-muted)]">{detailText}</div>
                          )}
                          {whyNotText && whyNotText !== detailText && (
                            <div className="mt-1 flex flex-wrap items-center gap-1.5 text-[11.5px] text-rose-600 dark:text-rose-300">
                              <Badge variant="rose" className="text-[10px]">{t("iceberg.whyNotLabel")}</Badge>
                              <span>{whyNotText}</span>
                            </div>
                          )}
                          {extraAlts.length > 0 && (
                            <div className="mt-1 flex flex-wrap items-center gap-1 text-[11px] text-[var(--ai4j-text-dim)]">
                              {extraAlts.map((alt) => <Badge key={alt} variant="outline" className="text-[10px]">{alt}</Badge>)}
                            </div>
                          )}
                        </div>
                      )
                    })}
                    {traceResult.facts.map((f) => (
                      <div key={f.factId} className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-elevated)] p-2.5">
                        <div className="flex flex-wrap items-center gap-1.5">
                          <Badge variant="emerald">FACT</Badge>
                          {f.observedCommit && <Badge variant="outline" className="font-mono text-[10px]">{f.observedCommit.slice(0, 7)}</Badge>}
                          <span>{f.statement}</span>
                        </div>
                      </div>
                    ))}
                    {traceResult.tasks.map((tk) => (
                      <button
                        key={tk.taskId}
                        type="button"
                        onClick={() => onSelectTask({ taskId: tk.taskId, workspacePath: activeWorkspacePath })}
                        className="flex w-full cursor-pointer items-center justify-between rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-elevated)] p-2.5 text-left hover:border-[var(--ai4j-accent)]"
                      >
                        <div className="flex items-center gap-1.5"><Badge variant={statusVariant(tk.status)}>{tk.status}</Badge><span className="font-medium">{tk.title}</span></div>
                        {tk.commitSha && <Badge variant="outline" className="font-mono text-[10px]">{tk.commitSha.slice(0, 7)}</Badge>}
                      </button>
                    ))}
                    {traceResult.evidence.map((ev) => (
                      <div key={ev.evidenceId} className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-elevated)] p-2.5">
                        <div className="flex flex-wrap items-center gap-1.5">
                          <Badge variant="outline">{ev.kind || "EVIDENCE"}</Badge>
                          {ev.location && <span className="font-mono text-[11px] text-[var(--ai4j-text-muted)]">{ev.location}</span>}
                        </div>
                        {ev.summary && <div className="mt-1 text-[11.5px] text-[var(--ai4j-text-secondary)]">{ev.summary}</div>}
                      </div>
                    ))}
                    {traceResult.submissions.map((s) => (
                      <div key={s.submissionId} className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-elevated)] p-2.5">
                        <div className="flex flex-wrap items-center gap-1.5 font-mono text-[10.5px]">
                          <Badge variant="outline"><Fingerprint className="h-3 w-3" />{(s.submissionDigest || s.submissionId).slice(0, 12)}</Badge>
                          {s.commitSha && <Badge variant="outline">{s.commitSha.slice(0, 7)}</Badge>}
                        </div>
                        {s.completionClaim && <div className="mt-1 text-[11.5px]">{s.completionClaim}</div>}
                      </div>
                    ))}
                  </div>
                )}
              </div>

              {activeDecisions.length === 0 && rejectedDecisions.length === 0 && facts.length === 0 ? (
                <div className="rounded-2xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-6 py-10 text-center text-[13px] text-[var(--ai4j-text-muted)]">
                  {t("iceberg.noConsensusYet")}
                </div>
              ) : (
                <>
                  {activeDecisions.length > 0 && (
                    <section className="space-y-2">
                      <h2 className="flex items-center gap-1.5 px-1 text-[12.5px] font-semibold text-[var(--ai4j-text-muted)]">
                        <Scale className="h-3.5 w-3.5" />{t("iceberg.decisionsSection")} ({activeDecisions.length})
                      </h2>
                      {activeDecisions.map((dec) => (
                        <div key={dec.decisionId} className="rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-3.5">
                          <div className="flex flex-wrap items-start justify-between gap-2">
                            <div className="min-w-0 flex-1">
                              <div className="flex items-center gap-1.5">
                                <Badge variant={dec.status === "ACCEPTED" ? "emerald" : "amber"}>{dec.status}</Badge>
                                <span className="text-[13px] font-semibold">{dec.question}</span>
                              </div>
                              {dec.chosenOption && <div className="mt-1 text-[12px] text-[var(--ai4j-text-secondary)]">{dec.chosenOption}</div>}
                              {dec.rationale && <div className="mt-0.5 text-[11.5px] text-[var(--ai4j-text-muted)]">{dec.rationale}</div>}
                            </div>
                            {dec.status === "PROPOSED" && (
                              <div className="flex items-center gap-1.5">
                                <Button size="sm" variant="primary" disabled={busyKey === `dec-${dec.decisionId}`} onClick={() => void handleResolveDecision(dec.decisionId, "ACCEPTED")}>{t("iceberg.acceptDecision")}</Button>
                                <Button size="sm" variant="destructive" disabled={busyKey === `dec-${dec.decisionId}`} onClick={() => void handleResolveDecision(dec.decisionId, "REJECTED")}>{t("iceberg.rejectDecision")}</Button>
                              </div>
                            )}
                          </div>
                        </div>
                      ))}
                    </section>
                  )}

                  {rejectedDecisions.length > 0 && (
                    <section className="space-y-2">
                      <h2 className="flex items-center gap-1.5 px-1 text-[12.5px] font-semibold text-rose-600 dark:text-rose-400">
                        <ShieldAlert className="h-3.5 w-3.5" />{t("iceberg.redLinesSection")} ({rejectedDecisions.length})
                      </h2>
                      {rejectedDecisions.map((dec) => (
                        <div key={dec.decisionId} className="rounded-2xl border border-rose-500/30 bg-rose-500/[0.04] p-3.5">
                          <div className="flex items-center gap-1.5"><Badge variant="rose">{dec.status}</Badge><span className="text-[13px] font-semibold">{dec.question}</span></div>
                          {dec.chosenOption && <div className="mt-1 text-[12px] text-rose-700 dark:text-rose-300">{dec.chosenOption}</div>}
                          {dec.rationale && <div className="mt-0.5 text-[11.5px] text-[var(--ai4j-text-secondary)]">{dec.rationale}</div>}
                        </div>
                      ))}
                    </section>
                  )}

                  {facts.length > 0 && (
                    <section className="space-y-2">
                      <h2 className="flex items-center gap-1.5 px-1 text-[12.5px] font-semibold text-[var(--ai4j-text-muted)]">
                        <FileCheck2 className="h-3.5 w-3.5" />{t("iceberg.factsSection")} ({facts.length})
                      </h2>
                      <div className="space-y-1.5">
                        {facts.map((fact) => (
                          <div key={fact.factId} className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3.5 py-2.5 text-[12.5px]">
                            <div>{fact.statement}</div>
                            <div className="mt-1 flex flex-wrap items-center gap-1.5">
                              {fact.status && <Badge variant={fact.status === "ACTIVE" || fact.status === "VERIFIED" ? "emerald" : "default"}>{fact.status}</Badge>}
                              {fact.confidence && <Badge variant="outline">{fact.confidence}</Badge>}
                              {fact.source && <span className="font-mono text-[10.5px] text-[var(--ai4j-text-dim)]">{fact.source}</span>}
                            </div>
                          </div>
                        ))}
                      </div>
                    </section>
                  )}
                </>
              )}
            </div>
          )}
        </div>
      </div>

      <Dialog open={Boolean(approveTarget)} onOpenChange={(o) => !o && setApproveTarget(null)}>
        <DialogContent>
          <DialogHeader>
            <DialogTitle>{t("iceberg.approveConfirmTitle")}</DialogTitle>
            <DialogDescription>{t("iceberg.approveConfirmDesc")}</DialogDescription>
          </DialogHeader>
          {approveTarget && (
            <div className="mt-3 space-y-1.5 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3 text-[12px]">
              <div className="font-medium">{approveTarget.title}</div>
              <div className="font-mono text-[11px] text-[var(--ai4j-text-muted)]">
                <div>actor: human:owner</div>
                {approveTarget.submissionId && <div>submissionId: {approveTarget.submissionId}</div>}
                {approveTarget.submissionDigest && <div className="break-all">{t("iceberg.digestLabel")}: {approveTarget.submissionDigest}</div>}
                {approveTarget.commitSha && <div>{t("iceberg.commitLabel")}: {approveTarget.commitSha}</div>}
              </div>
            </div>
          )}
          <DialogFooter>
            <Button variant="outline" size="sm" onClick={() => setApproveTarget(null)}>{t("common.cancel")}</Button>
            <Button variant="primary" size="sm" disabled={!approveTarget || busyKey === `approve-${approveTarget.taskId}`} onClick={() => void handleConfirmApprove()}>
              {approveTarget && busyKey === `approve-${approveTarget.taskId}` && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
              {t("iceberg.approveAndSign")}
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </div>
  )
}

import {
  AlertTriangle, CheckCircle2, FileCode2, FileText, Fingerprint, GitBranch, GitCommit,
  Loader2, RefreshCw, Send, ShieldCheck, Square, XCircle,
} from "lucide-react"
import { useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { approveAndCompleteTaskAsOwner, cancelHarnessWorker, rejectTaskForRework } from "@/api/icebergClient"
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
import type {
  HarnessActorInfo, HarnessBlockerExplanation, HarnessBlockerNode, HarnessOverview, HarnessTaskDocsResponse,
} from "@/types"
import type { IcebergEnrichedTask } from "@/types/iceberg"
import type { SurfaceOverlapAdvisory } from "@/types/surfaceOverlap"

export interface TaskInspectDrawerPaneProps {
  client: DesktopDaemonClient
  overview: HarnessOverview | null
  selectedTaskId: string | null
  activeWorkspacePath: string | null
  initialTab?: "summary" | "evidence" | "docs" | "explain"
  onSelectTaskId: (taskId: string | null) => void
  onRefresh: () => void | Promise<void>
}

type DrawerTab = "summary" | "evidence" | "docs" | "explain"
const ACTIVE_EXEC_STATUSES = new Set(["RUNNING", "LEASED", "CLAIMED", "ACTIVE", "READY"])

const formatActor = (actor?: HarnessActorInfo | null) =>
  actor ? [actor.kind, actor.id].filter(Boolean).join(":") || "unknown" : "unknown"

function statusVariant(status: string): "amber" | "rose" | "blue" | "emerald" | "default" {
  const u = (status || "").toUpperCase()
  return u === "BLOCKED" ? "rose" : u === "IN_REVIEW" || u === "WAITING" ? "amber" : u === "ACTIVE" ? "blue" : u === "DONE" ? "emerald" : "default"
}

function BlockerNodeCard({ node, depth = 0 }: { node: HarnessBlockerNode; depth?: number }) {
  return (
    <div className={cn("rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-2.5 text-[11.5px]", depth > 0 && "ml-3 mt-1.5")}>
      <div className="flex flex-wrap items-center gap-1.5">
        {node.code && <Badge variant="rose" className="font-mono text-[10px]">{node.code}</Badge>}
        {node.entityType && <Badge variant="outline" className="font-mono text-[10px]">{node.entityType}:{node.entityId || ""}</Badge>}
        {node.status && <Badge variant="default">{node.status}</Badge>}
      </div>
      {node.message && <div className="mt-1">{node.message}</div>}
      {node.remediationHint && <div className="mt-1 text-[var(--ai4j-text-muted)]">{node.remediationHint}</div>}
      {node.children?.map((ch, idx) => <BlockerNodeCard key={`${ch.entityId || ch.code || idx}`} node={ch} depth={depth + 1} />)}
    </div>
  )
}

export function TaskInspectDrawerPane({
  client, overview, selectedTaskId, activeWorkspacePath, initialTab = "summary", onSelectTaskId, onRefresh,
}: TaskInspectDrawerPaneProps) {
  const { t } = useTranslation()
  const [innerTab, setInnerTab] = useState<DrawerTab>(initialTab)
  const [busy, setBusy] = useState<string | null>(null)
  const [actionError, setActionError] = useState<string | null>(null)
  const [actionNotice, setActionNotice] = useState<string | null>(null)
  const [steerInput, setSteerInput] = useState("")
  const [rejectOpen, setRejectOpen] = useState(false)
  const [rejectReason, setRejectReason] = useState("")
  const [approveDialogOpen, setApproveDialogOpen] = useState(false)
  const [approveRationale, setApproveRationale] = useState("")
  const [cancelDialogOpen, setCancelDialogOpen] = useState(false)
  const [docsData, setDocsData] = useState<HarnessTaskDocsResponse | null>(null)
  const [docsState, setDocsState] = useState<{ loading: boolean; error: string | null; selected: string | null }>({ loading: false, error: null, selected: null })
  const [explainData, setExplainData] = useState<HarnessBlockerExplanation | null>(null)
  const [explainState, setExplainState] = useState<{ loading: boolean; error: string | null }>({ loading: false, error: null })

  const tasks = useMemo(() => (overview?.tasks || []) as IcebergEnrichedTask[], [overview?.tasks])
  const activeTask = useMemo<IcebergEnrichedTask | null>(() => {
    if (tasks.length === 0) return null
    if (selectedTaskId) {
      const exact = tasks.find((tk) => tk.taskId === selectedTaskId)
      if (exact) return exact
    }
    return (
      tasks.find((tk) => ["IN_REVIEW", "BLOCKED", "WAITING"].includes((tk.status || "").toUpperCase())) ||
      tasks.find((tk) => (tk.status || "").toUpperCase() === "ACTIVE") ||
      tasks[0]
    )
  }, [tasks, selectedTaskId])

  const activeTaskId = activeTask?.taskId || null

  // DEF-UI-11: reset drafts & lazy-loaded state on workspace/task switch
  useEffect(() => { setInnerTab(initialTab) }, [activeWorkspacePath, initialTab])
  useEffect(() => {
    setDocsData(null); setDocsState({ loading: false, error: null, selected: null })
    setExplainData(null); setExplainState({ loading: false, error: null })
    setSteerInput(""); setRejectOpen(false); setRejectReason("")
    setApproveDialogOpen(false); setApproveRationale(""); setCancelDialogOpen(false)
    setActionError(null); setActionNotice(null)
  }, [activeWorkspacePath, activeTaskId])

  useEffect(() => {
    if (innerTab !== "docs" || !activeTaskId || docsData) return
    let cancelled = false
    setDocsState({ loading: true, error: null, selected: null })
    void client.getHarnessTaskDocs(activeTaskId)
      .then((res) => { if (!cancelled) { setDocsData(res); setDocsState({ loading: false, error: null, selected: res.docs?.[0]?.name || null }) } })
      .catch((err) => { if (!cancelled) setDocsState({ loading: false, error: err instanceof Error ? err.message : String(err), selected: null }) })
    return () => { cancelled = true }
  }, [innerTab, activeTaskId, docsData, client])

  useEffect(() => {
    if (innerTab !== "explain" || !activeTaskId || explainData) return
    let cancelled = false
    setExplainState({ loading: true, error: null })
    void client.explainEntity(`task:${activeTaskId}`)
      .then((res) => { if (!cancelled) { setExplainData(res.explanation ?? { blocked: false, summary: "No active blockers" }); setExplainState({ loading: false, error: null }) } })
      .catch((err) => { if (!cancelled) setExplainState({ loading: false, error: err instanceof Error ? err.message : String(err) }) })
    return () => { cancelled = true }
  }, [innerTab, activeTaskId, explainData, client])

  const ctx = useMemo(() => {
    if (!activeTask || !overview) return null
    const tid = activeTask.taskId
    const submissions = (overview.submissions || []).filter((s) => s.taskId === tid)
    const latestSubmission =
      (activeTask.submissionId ? submissions.find((s) => s.submissionId === activeTask.submissionId) : undefined) ||
      submissions[submissions.length - 1] || null
    const reviews = (overview.executionReviews || []).filter(
      (r) => r.taskId === tid || (latestSubmission && r.submissionId === latestSubmission.submissionId),
    )
    const consents = (overview.consents || []).filter(
      (c) => c.taskId === tid || (latestSubmission && c.submissionId === latestSubmission.submissionId),
    )
    const subEvIds = new Set(latestSubmission?.evidenceIds || [])
    const evidence = (overview.evidence || []).filter((ev) => ev.taskId === tid || subEvIds.has(ev.evidenceId))
    const runningExec = (overview.executions || []).find(
      (ex) => ex.taskId === tid && ACTIVE_EXEC_STATUSES.has((ex.status || "").toUpperCase()),
    ) || null
    const runningActivity = (overview.agents?.activities || []).find(
      (act) => act.taskId === tid && (act.status || "").toLowerCase() === "running",
    ) || null
    const hasApprovedConsent = Boolean(latestSubmission && consents.some((c) => c.approved && c.submissionId === latestSubmission.submissionId))
    const blockingFindingsCount =
      typeof activeTask.blockingFindingsCount === "number"
        ? activeTask.blockingFindingsCount
        : reviews.reduce((sum, r) => sum + (r.findings?.filter((f) => f?.blocking).length || 0), 0)
    return {
      latestSubmission, reviews, consents, evidence, runningExec, runningActivity, hasApprovedConsent, blockingFindingsCount,
      submissionDigest: activeTask.submissionDigest || latestSubmission?.submissionDigest || null,
      reviewVerdict: activeTask.reviewVerdict || reviews[reviews.length - 1]?.verdict || null,
      evidenceCount: typeof activeTask.evidenceCount === "number" ? activeTask.evidenceCount : evidence.length,
    }
  }, [activeTask, overview])

  const runControl = async (key: string, fn: () => Promise<string | void>) => {
    setBusy(key); setActionError(null); setActionNotice(null)
    try { const msg = await fn(); await onRefresh(); setActionNotice(msg || t("iceberg.actionSucceeded")) }
    catch (err) {
      if (err instanceof OverlapNoActiveExecutionError) {
        setActionError(t("overlap.steerNoActiveExecution", { targetTaskId: err.targetTaskId }))
      } else {
        setActionError(err instanceof Error ? err.message : String(err))
      }
    } finally { setBusy(null) }
  }

  const handleDrawerDependsOn = (fromId: string, toId: string) =>
    runControl(`dep:${fromId}:${toId}`, async () => {
      await executeOverlapDependsOn(client, fromId, toId)
      return t("overlap.dependsOnAddedToast", { from: fromId, to: toId })
    })

  const handleDrawerSteerOverlap = (ov: SurfaceOverlapAdvisory) =>
    runControl(`steer:${ov.taskId}:${ov.targetTaskId}`, async () => {
      const instructions = t("overlap.steerInstruction", {
        peerId: ov.taskId,
        paths: (ov.paths ?? []).slice(0, 3).join(", ") || ov.title || ov.taskId,
      })
      const exec = await executeOverlapSteer(client, overview, ov, instructions)
      return t("overlap.steerSentToast", { targetTaskId: ov.targetTaskId, executionId: exec.executionId })
    })

  if (!activeTask || !ctx) {
    return (
      <div data-testid="iceberg-task-drawer" className="flex h-full min-h-0 flex-1 flex-col items-center justify-center p-6 text-center">
        <ShieldCheck className="h-6 w-6 text-[var(--ai4j-text-dim)]" />
        <div className="mt-2.5 text-[13px] font-semibold">{t("iceberg.drawerTitle")}</div>
        <p className="mt-1 max-w-xs text-[12px] leading-relaxed text-[var(--ai4j-text-muted)]">{t("iceberg.drawerEmpty")}</p>
      </div>
    )
  }

  const canSignOff = (activeTask.status || "").toUpperCase() === "IN_REVIEW" && !ctx.hasApprovedConsent && Boolean(ctx.latestSubmission?.submissionId)
  const hasRunningWorker = Boolean(ctx.runningExec || ctx.runningActivity)
  const activeDoc = docsData?.docs?.find((d) => d.name === docsState.selected) || docsData?.docs?.[0] || null

  const submitSteer = () => {
    if (!ctx.runningExec || !steerInput.trim() || busy) return
    void runControl("steer", async () => {
      await client.steerExecution(ctx.runningExec!.executionId, steerInput.trim(), ctx.runningExec!.version)
      setSteerInput("")
    })
  }

  return (
    <div data-testid="iceberg-task-drawer" className="flex h-full min-h-0 flex-1 flex-col bg-[var(--ai4j-surface-0)] text-[var(--ai4j-text-primary)]">
      <div className="shrink-0 space-y-2.5 border-b border-[var(--ai4j-border-subtle)] p-3.5">
        <div className="flex items-center justify-between gap-2">
          <span className="text-[12px] font-semibold text-[var(--ai4j-text-secondary)]">{t("iceberg.drawerTitle")}</span>
          <Button size="icon-sm" variant="ghost" onClick={() => void onRefresh()} aria-label={t("common.refresh")}>
            <RefreshCw className="h-3.5 w-3.5" />
          </Button>
        </div>

        {tasks.length > 1 && (
          <select
            aria-label={t("iceberg.drawerTitle")}
            value={activeTask.taskId}
            onChange={(e) => onSelectTaskId(e.target.value)}
            className="h-8 w-full rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2.5 text-[12px] text-[var(--ai4j-text-primary)] focus:border-[var(--ai4j-accent)] focus:outline-none"
          >
            {tasks.map((tk) => <option key={tk.taskId} value={tk.taskId}>[{tk.status}] {tk.title}</option>)}
          </select>
        )}

        <div className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3">
          <div className="flex flex-wrap items-center gap-1.5">
            <Badge variant={statusVariant(activeTask.status)}>{activeTask.status}</Badge>
            <span className="font-mono text-[10.5px] text-[var(--ai4j-text-dim)]">{activeTask.taskId}</span>
          </div>
          <h3 className="mt-1.5 text-[13.5px] font-semibold leading-snug">{activeTask.title}</h3>
          <div className="mt-2 flex flex-wrap items-center gap-1.5">
            {activeTask.commitSha && <Badge variant="outline" className="font-mono text-[10px]"><GitCommit className="h-3 w-3" />{activeTask.commitSha.slice(0, 7)}</Badge>}
            {activeTask.treeHash && <Badge variant="outline" className="font-mono text-[10px]"><GitBranch className="h-3 w-3" />{activeTask.treeHash.slice(0, 7)}</Badge>}
            {ctx.submissionDigest && <Badge variant="outline" className="font-mono text-[10px]"><Fingerprint className="h-3 w-3" />{ctx.submissionDigest.slice(0, 12)}</Badge>}
            {ctx.reviewVerdict && <Badge variant={ctx.reviewVerdict === "APPROVED" ? "emerald" : ctx.reviewVerdict === "REJECTED" ? "rose" : "amber"}>{ctx.reviewVerdict}</Badge>}
            <Badge variant="default">{t("iceberg.evidenceCountLabel")}: {ctx.evidenceCount}</Badge>
            {ctx.blockingFindingsCount > 0 && <Badge variant="rose">{t("iceberg.blockingFindings", { count: ctx.blockingFindingsCount })}</Badge>}
            {activeTask.diffStat && <Badge variant="outline" className="font-mono text-[10px]"><FileCode2 className="h-3 w-3" />{activeTask.diffStat}</Badge>}
          </div>
        </div>

        {(canSignOff || hasRunningWorker) && (
          <div className="space-y-2">
            {canSignOff && (
              <div className="space-y-2">
                <div className="flex flex-wrap items-center gap-1.5">
                  <Button size="sm" variant="primary" disabled={Boolean(busy)} onClick={() => { setApproveRationale(""); setApproveDialogOpen(true) }}>
                    <ShieldCheck className="h-3.5 w-3.5" />{t("iceberg.approveAndSign")}
                  </Button>
                  <Button size="sm" variant="outline" disabled={Boolean(busy)} onClick={() => setRejectOpen((v) => !v)}>
                    <XCircle className="h-3.5 w-3.5" />{t("iceberg.rejectRework")}
                  </Button>
                </div>
                {rejectOpen && (
                  <div className="flex items-center gap-1.5">
                    <Input value={rejectReason} onChange={(e) => setRejectReason(e.target.value)} placeholder={t("iceberg.rejectPlaceholder")} className="h-8 text-[12px]" />
                    <Button size="sm" variant="destructive" disabled={Boolean(busy) || !rejectReason.trim()} onClick={() => void runControl("reject", async () => {
                      await rejectTaskForRework(client, { taskId: activeTask.taskId, submissionId: ctx.latestSubmission?.submissionId, submissionDigest: ctx.submissionDigest, reason: rejectReason.trim() })
                      setRejectReason(""); setRejectOpen(false)
                    })}>
                      {t("iceberg.rejectRework")}
                    </Button>
                  </div>
                )}
              </div>
            )}
            {hasRunningWorker && (
              <div className="flex flex-wrap items-center gap-1.5">
                {ctx.runningExec && (
                  <>
                    <Input value={steerInput} onChange={(e) => setSteerInput(e.target.value)} onKeyDown={(e) => { if (e.key === "Enter") { e.preventDefault(); submitSteer() } }} placeholder={t("iceberg.steerPlaceholder")} className="h-8 min-w-[140px] flex-1 text-[12px]" />
                    <Button size="sm" variant="outline" disabled={Boolean(busy) || !steerInput.trim()} onClick={submitSteer}>
                      <Send className="h-3 w-3" />{t("iceberg.steerSend")}
                    </Button>
                  </>
                )}
                <Button size="sm" variant="destructive" disabled={Boolean(busy)} onClick={() => setCancelDialogOpen(true)}>
                  <Square className="h-3 w-3" />{t("iceberg.cancelWorker")}
                </Button>
              </div>
            )}
          </div>
        )}

        {actionError && <div className="rounded-lg border border-rose-500/30 bg-rose-500/10 px-2.5 py-1.5 text-[11.5px] text-rose-600 dark:text-rose-300">{actionError}</div>}
        {actionNotice && <div className="rounded-lg border border-emerald-500/30 bg-emerald-500/10 px-2.5 py-1.5 text-[11.5px] text-emerald-700 dark:text-emerald-300">{actionNotice}</div>}

        <SegmentedControl
          value={innerTab}
          onValueChange={setInnerTab}
          size="xs"
          fullWidth
          options={[
            { value: "summary", label: t("iceberg.drawerSummary") },
            { value: "evidence", label: t("iceberg.drawerEvidence"), count: ctx.evidence.length },
            { value: "docs", label: t("iceberg.drawerDocs") },
            { value: "explain", label: t("iceberg.drawerExplain") },
          ]}
        />
      </div>

      <div className="min-h-0 flex-1 overflow-y-auto p-3.5 text-[12px]">
        {innerTab === "summary" && (
          <div className="space-y-3">
            <SurfaceOverlapAdvisoryStrip
              compact
              focusTaskId={activeTask.taskId}
              overlaps={overview?.surfaceOverlaps ?? []}
              onAddDependsOn={(fromId, toId) => handleDrawerDependsOn(fromId, toId)}
              onSteerOverlap={(ov) => handleDrawerSteerOverlap(ov)}
              busyKey={busy}
              testId="drawer-surface-overlap-strip"
            />
            {activeTask.blockedReason && (
              <div className="rounded-xl border border-rose-500/30 bg-rose-500/[0.06] p-3 text-rose-700 dark:text-rose-300">
                <div className="flex items-center gap-1.5 font-semibold"><AlertTriangle className="h-3.5 w-3.5" />Blocked</div>
                <p className="mt-1 leading-relaxed">{activeTask.blockedReason}</p>
              </div>
            )}
            {activeTask.goal && (
              <div className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3">
                <div className="text-[11px] font-semibold uppercase tracking-wide text-[var(--ai4j-text-dim)]">Goal</div>
                <p className="mt-1 whitespace-pre-wrap text-[var(--ai4j-text-secondary)]">{activeTask.goal}</p>
              </div>
            )}
            {activeTask.plan && (
              <div className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3">
                <div className="text-[11px] font-semibold uppercase tracking-wide text-[var(--ai4j-text-dim)]">Plan</div>
                <p className="mt-1 whitespace-pre-wrap text-[var(--ai4j-text-secondary)]">{activeTask.plan}</p>
              </div>
            )}
            {ctx.latestSubmission && (
              <div className="space-y-1.5 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-3">
                <div className="flex items-center justify-between">
                  <span className="text-[11px] font-semibold uppercase tracking-wide text-[var(--ai4j-text-dim)]">Submission</span>
                  <span className="font-mono text-[10.5px] text-[var(--ai4j-text-dim)]">{ctx.latestSubmission.submissionId}</span>
                </div>
                {ctx.latestSubmission.completionClaim && <p className="font-medium">{ctx.latestSubmission.completionClaim}</p>}
                {ctx.latestSubmission.verificationNotes && <p className="text-[var(--ai4j-text-muted)]">{ctx.latestSubmission.verificationNotes}</p>}
                {ctx.latestSubmission.deliverables && ctx.latestSubmission.deliverables.length > 0 && (
                  <ul className="list-disc space-y-0.5 pl-4 font-mono text-[11px] text-[var(--ai4j-text-secondary)]">
                    {ctx.latestSubmission.deliverables.map((d) => <li key={d}>{d}</li>)}
                  </ul>
                )}
              </div>
            )}
            {ctx.reviews.length > 0 && (
              <div className="space-y-1.5">
                <div className="text-[11px] font-semibold uppercase tracking-wide text-[var(--ai4j-text-dim)]">{t("iceberg.reviewVerdictLabel")}</div>
                {ctx.reviews.map((rev) => (
                  <div key={rev.reviewId} className="space-y-1.5 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3">
                    <div className="flex flex-wrap items-center gap-1.5">
                      <Badge variant={rev.verdict === "APPROVED" ? "emerald" : rev.verdict === "REJECTED" ? "rose" : "amber"}>{rev.verdict}</Badge>
                      <span className="font-mono text-[10.5px] text-[var(--ai4j-text-muted)]">{formatActor(rev.reviewer)}</span>
                    </div>
                    {(rev.findingsSummary || rev.rationale) && <p className="text-[var(--ai4j-text-secondary)]">{rev.findingsSummary || rev.rationale}</p>}
                    {rev.findings?.map((f, idx) => (
                      <div key={f.findingId || idx} className="rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] p-2 text-[11.5px]">
                        <div className="flex items-center gap-1.5">
                          {f.blocking && <Badge variant="rose">blocking</Badge>}
                          {f.severity && <Badge variant="outline">{f.severity}</Badge>}
                          {f.location && <span className="truncate font-mono text-[10px] text-[var(--ai4j-text-dim)]">{f.location}</span>}
                        </div>
                        {f.summary && <div className="mt-1">{f.summary}</div>}
                      </div>
                    ))}
                  </div>
                ))}
              </div>
            )}
            {ctx.consents.length > 0 && (
              <div className="space-y-1.5">
                <div className="text-[11px] font-semibold uppercase tracking-wide text-[var(--ai4j-text-dim)]">Consents</div>
                {ctx.consents.map((c) => (
                  <div key={c.consentId} className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-2.5">
                    <div className="flex flex-wrap items-center gap-1.5">
                      <Badge variant={c.approved ? "emerald" : "rose"}>{c.approved ? "APPROVED" : "REJECTED"}</Badge>
                      <span className="font-mono text-[10.5px]">{formatActor(c.consenter)}</span>
                      {c.submissionDigest && <span className="font-mono text-[10px] text-[var(--ai4j-text-dim)]">{c.submissionDigest.slice(0, 12)}</span>}
                    </div>
                    {c.rationale && <div className="mt-1 text-[11.5px] text-[var(--ai4j-text-muted)]">{c.rationale}</div>}
                  </div>
                ))}
              </div>
            )}
          </div>
        )}

        {innerTab === "evidence" && (
          <div className="space-y-2">
            {ctx.evidence.length === 0 ? (
              <div className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-6 text-center text-[var(--ai4j-text-muted)]">0 {t("iceberg.drawerEvidence")}</div>
            ) : (
              ctx.evidence.map((ev) => (
                <div key={ev.evidenceId} className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3">
                  <div className="flex flex-wrap items-center justify-between gap-1.5">
                    <Badge variant="outline">{ev.kind || "EVIDENCE"}</Badge>
                    {ev.createdAtEpochMs && <span className="text-[10.5px] text-[var(--ai4j-text-dim)]">{formatRelativeTime(ev.createdAtEpochMs)}</span>}
                  </div>
                  {ev.summary && <div className="mt-1.5">{ev.summary}</div>}
                  {ev.location && <div className="mt-1 break-all font-mono text-[10.5px] text-[var(--ai4j-text-muted)]">{ev.location}</div>}
                </div>
              ))
            )}
          </div>
        )}

        {innerTab === "docs" && (
          <div className="space-y-2.5">
            {docsState.loading && <div className="flex items-center gap-1.5 text-[var(--ai4j-text-muted)]"><Loader2 className="h-3.5 w-3.5 animate-spin" />Loading…</div>}
            {docsState.error && <div className="rounded-lg border border-rose-500/30 bg-rose-500/10 p-2.5 text-rose-600 dark:text-rose-300">{docsState.error}</div>}
            {!docsState.loading && docsData && docsData.docs.length === 0 && (
              <div className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-6 text-center text-[var(--ai4j-text-muted)]">No task docs</div>
            )}
            {docsData && docsData.docs.length > 0 && (
              <>
                <div className="flex flex-wrap gap-1.5">
                  {docsData.docs.map((doc) => (
                    <button
                      key={doc.name}
                      type="button"
                      onClick={() => setDocsState((s) => ({ ...s, selected: doc.name }))}
                      className={cn(
                        "inline-flex cursor-pointer items-center gap-1 rounded-lg border px-2 py-1 text-[11px] transition-colors",
                        activeDoc?.name === doc.name
                          ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]"
                          : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-secondary)]",
                      )}
                    >
                      <FileText className="h-3 w-3" /><span>{doc.relativePath || doc.name}</span>
                    </button>
                  ))}
                </div>
                {activeDoc && (
                  <pre className="max-h-[420px] overflow-auto whitespace-pre-wrap rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3 font-mono text-[11px] leading-relaxed text-[var(--ai4j-text-secondary)]">
                    {activeDoc.content}
                  </pre>
                )}
              </>
            )}
          </div>
        )}

        {innerTab === "explain" && (
          <div className="space-y-2.5">
            {explainState.loading && <div className="flex items-center gap-1.5 text-[var(--ai4j-text-muted)]"><Loader2 className="h-3.5 w-3.5 animate-spin" />Loading…</div>}
            {explainState.error && <div className="rounded-lg border border-rose-500/30 bg-rose-500/10 p-2.5 text-rose-600 dark:text-rose-300">{explainState.error}</div>}
            {explainData && !explainState.loading && (
              <div className="space-y-2">
                <div className="flex items-center gap-2">
                  <Badge variant={explainData.blocked ? "rose" : "emerald"}>
                    {explainData.blocked ? <AlertTriangle className="h-3 w-3" /> : <CheckCircle2 className="h-3 w-3" />}
                    {explainData.blocked ? "BLOCKED" : "CLEAR"}
                  </Badge>
                  {explainData.status && <Badge variant="outline">{explainData.status}</Badge>}
                </div>
                {explainData.summary && <p className="text-[var(--ai4j-text-secondary)]">{explainData.summary}</p>}
                {explainData.root && <BlockerNodeCard node={explainData.root} />}
                {(explainData.blockers || []).map((b, i) => <BlockerNodeCard key={`${b.entityId || b.code || i}`} node={b} />)}
              </div>
            )}
          </div>
        )}
      </div>

      <Dialog open={approveDialogOpen} onOpenChange={setApproveDialogOpen}>
        <DialogContent>
          <DialogHeader>
            <DialogTitle>{t("iceberg.approveConfirmTitle")}</DialogTitle>
            <DialogDescription>{t("iceberg.approveConfirmDesc")}</DialogDescription>
          </DialogHeader>
          <div className="mt-3 space-y-1.5 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3 text-[12px]">
            <div className="font-medium">{activeTask.title}</div>
            <div className="font-mono text-[11px] text-[var(--ai4j-text-muted)]">
              <div>actor: human:owner</div>
              {ctx.latestSubmission?.submissionId && <div>submissionId: {ctx.latestSubmission.submissionId}</div>}
              {ctx.submissionDigest && <div className="break-all">{t("iceberg.digestLabel")}: {ctx.submissionDigest}</div>}
              {activeTask.commitSha && <div>{t("iceberg.commitLabel")}: {activeTask.commitSha}</div>}
            </div>
            <Input value={approveRationale} onChange={(e) => setApproveRationale(e.target.value)} placeholder={t("iceberg.ownerBadge")} className="mt-2 h-8 text-[12px]" />
          </div>
          <DialogFooter>
            <Button variant="outline" size="sm" onClick={() => setApproveDialogOpen(false)}>{t("common.cancel")}</Button>
            <Button variant="primary" size="sm" disabled={busy === "approve" || !ctx.latestSubmission?.submissionId} onClick={() => void runControl("approve", async () => { await approveAndCompleteTaskAsOwner(client, { taskId: activeTask.taskId, submissionId: ctx.latestSubmission!.submissionId, submissionDigest: ctx.submissionDigest, rationale: approveRationale.trim() || undefined }); setApproveDialogOpen(false); setApproveRationale("") })}>
              {busy === "approve" && <Loader2 className="h-3.5 w-3.5 animate-spin" />}{t("iceberg.approveAndSign")}
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>

      <Dialog open={cancelDialogOpen} onOpenChange={setCancelDialogOpen}>
        <DialogContent>
          <DialogHeader>
            <DialogTitle>{t("iceberg.cancelWorkerTitle")}</DialogTitle>
            <DialogDescription>{t("iceberg.cancelWorkerDesc")}</DialogDescription>
          </DialogHeader>
          <DialogFooter>
            <Button variant="outline" size="sm" onClick={() => setCancelDialogOpen(false)}>{t("common.cancel")}</Button>
            <Button variant="destructive" size="sm" disabled={busy === "cancel"} onClick={() => void runControl("cancel", async () => { await cancelHarnessWorker(client, { executionId: ctx.runningExec?.executionId, activityId: ctx.runningActivity?.id, taskId: activeTask.taskId, reason: "Stopped by human:owner from Task Inspector" }); setCancelDialogOpen(false) })}>
              {t("iceberg.cancelWorker")}
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </div>
  )
}

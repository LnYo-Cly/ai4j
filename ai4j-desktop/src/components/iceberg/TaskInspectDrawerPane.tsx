import {
  AlertTriangle, Archive, CheckCircle2, FileCode2, FileText, Fingerprint, GitBranch, GitCommit,
  Loader2, Play, RefreshCw, Send, ShieldCheck, Square, XCircle,
} from "lucide-react"
import { type KeyboardEvent, type ReactNode, useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { approveAndCompleteTaskAsOwner, cancelHarnessWorker, rejectTaskForRework } from "@/api/icebergClient"
import { ArtifactDeliverableCard } from "@/components/ai/DeliverableCard"
import { SurfaceOverlapAdvisoryStrip } from "@/components/control-plane/SurfaceOverlapAdvisoryStrip"
import { DaEvidenceSummaryCard } from "@/components/iceberg/DaEvidenceSummaryCard"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog"
import { Input } from "@/components/ui/input"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { buildTaskResumePrompt, deriveTaskRecoveryContext } from "@/lib/sessionTaskRecovery"
import { isDaEvidence } from "@/lib/daEvidence"
import { executeOverlapDependsOn, executeOverlapSteer, OverlapNoActiveExecutionError } from "@/lib/surfaceOverlapActions"
import { cn, formatRelativeTime } from "@/lib/utils"
import type { DeliverableItem, HarnessActorInfo, HarnessBlockerExplanation, HarnessBlockerNode, HarnessOverview, HarnessTask, HarnessTaskDocsResponse, SessionListItem } from "@/types"
import type { IcebergEnrichedTask } from "@/types/iceberg"
import type { SurfaceOverlapAdvisory } from "@/types/surfaceOverlap"

type DrawerTab = "summary" | "evidence" | "docs" | "explain"
type BadgeTone = "amber" | "rose" | "blue" | "emerald" | "default"
export interface TaskInspectDrawerPaneProps {
  client: DesktopDaemonClient
  overview: HarnessOverview | null
  selectedTaskId: string | null
  activeWorkspacePath: string | null
  activeSessionId?: string | null
  sessions?: SessionListItem[]
  initialTab?: DrawerTab
  onSelectTaskId: (taskId: string | null) => void
  onRefresh: () => void | Promise<void>
  onResumeTaskInSession?: (task: HarnessTask, recoveryPrompt: string) => void | Promise<void>
  onSelectDeliverable?: (item: DeliverableItem) => void
  onOpenInLivePreview?: (target: string) => void
  onQuoteToComposer?: (text: string) => void
  onToast?: (msg: string) => void
  readOnlyRemoteActions?: boolean
  onOpenRemoteCenter?: (taskId: string) => void
}
const ACTIVE_EXEC = new Set(["RUNNING", "LEASED", "CLAIMED", "ACTIVE", "READY"])
const CARD = "rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3"
const LABEL = "text-[13px] font-medium text-[var(--ai4j-text-dim)]"
const STATUS_TONE: Record<string, BadgeTone> = { BLOCKED: "rose", IN_REVIEW: "amber", WAITING: "amber", ACTIVE: "blue", DONE: "emerald" }
const VERDICT_TONE: Record<string, BadgeTone> = { APPROVED: "emerald", REJECTED: "rose" }
const EMPTY_DRAFT = { steer: "", rejectOpen: false, rejectReason: "", dialog: null as "approve" | "cancel" | null, approveRationale: "", error: null as string | null, notice: null as string | null }
const EMPTY_TAB = {
  docs: { data: null as HarnessTaskDocsResponse | null, loading: false, error: null as string | null, docName: null as string | null },
  explain: { data: null as HarnessBlockerExplanation | null, loading: false, error: null as string | null },
}
const formatActor = (a?: HarnessActorInfo | null) => (a ? [a.kind, a.id].filter(Boolean).join(":") || "unknown" : "unknown")
const errMsg = (e: unknown) => (e instanceof Error ? e.message : String(e))

const BlockerNodeCard = ({ node, depth = 0 }: { node: HarnessBlockerNode; depth?: number }) => (
  <div className={cn("rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-2.5 text-[13px]", depth > 0 && "ml-3 mt-1.5")}>
    <div className="flex flex-wrap items-center gap-1.5">
      {node.code && <Badge variant="rose" className="font-mono">{node.code}</Badge>}
      {node.entityType && <Badge variant="outline" className="font-mono">{node.entityType}:{node.entityId || ""}</Badge>}
      {node.status && <Badge variant="default">{node.status}</Badge>}
    </div>
    {node.message && <div className="mt-1">{node.message}</div>}
    {node.remediationHint && <div className="mt-1 text-[var(--ai4j-text-muted)]">{node.remediationHint}</div>}
    {node.children?.map((ch, idx) => <BlockerNodeCard key={`${ch.entityId || ch.code || idx}`} node={ch} depth={depth + 1} />)}
  </div>
)

const ActionDialog = ({ open, onClose, title, desc, cancelLabel, confirmLabel, variant, disabled, loading, onConfirm, children }: { open: boolean; onClose: () => void; title: string; desc: string; cancelLabel: string; confirmLabel: string; variant: "primary" | "destructive"; disabled: boolean; loading?: boolean; onConfirm: () => void; children?: ReactNode }) => (
  <Dialog open={open} onOpenChange={(o) => !o && onClose()}>
    <DialogContent>
      <DialogHeader><DialogTitle>{title}</DialogTitle><DialogDescription>{desc}</DialogDescription></DialogHeader>
      {children}
      <DialogFooter>
        <Button variant="outline" size="sm" onClick={onClose}>{cancelLabel}</Button>
        <Button variant={variant} size="sm" disabled={disabled} onClick={onConfirm}>{loading && <Loader2 className="h-3.5 w-3.5 animate-spin" />}{confirmLabel}</Button>
      </DialogFooter>
    </DialogContent>
  </Dialog>
)

export function TaskInspectDrawerPane({
  client, overview, selectedTaskId, activeWorkspacePath, activeSessionId = null, sessions = [],
  initialTab = "summary", onSelectTaskId, onRefresh, onResumeTaskInSession, onSelectDeliverable, onOpenInLivePreview, onQuoteToComposer, onToast,
  readOnlyRemoteActions = false, onOpenRemoteCenter,
}: TaskInspectDrawerPaneProps) {
  const { t } = useTranslation()
  const [innerTab, setInnerTab] = useState<DrawerTab>(initialTab)
  const [busy, setBusy] = useState<string | null>(null)
  const [draft, setDraft] = useState(EMPTY_DRAFT)
  const [tabData, setTabData] = useState(EMPTY_TAB)
  const patchDraft = (p: Partial<typeof EMPTY_DRAFT>) => setDraft((prev) => ({ ...prev, ...p }))
  const tasks = useMemo(() => (overview?.tasks || []) as IcebergEnrichedTask[], [overview?.tasks])
  const activeTask = useMemo<IcebergEnrichedTask | null>(() => {
    if (!tasks.length) return null
    return (selectedTaskId && tasks.find((tk) => tk.taskId === selectedTaskId)) || tasks.find((tk) => ["IN_REVIEW", "BLOCKED", "WAITING"].includes((tk.status || "").toUpperCase())) || tasks.find((tk) => (tk.status || "").toUpperCase() === "ACTIVE") || tasks[0]
  }, [tasks, selectedTaskId])
  const activeTaskId = activeTask?.taskId || null

  useEffect(() => { setInnerTab(initialTab) }, [activeWorkspacePath, initialTab])
  useEffect(() => {
    setTabData(EMPTY_TAB)
    setDraft(EMPTY_DRAFT)
  }, [activeWorkspacePath, activeTaskId])
  useEffect(() => {
    if (innerTab !== "docs" || !activeTaskId || tabData.docs.data || tabData.docs.error) return
    let cancelled = false
    setTabData((s) => ({ ...s, docs: { ...s.docs, loading: true, error: null } }))
    void client.getHarnessTaskDocs(activeTaskId)
      .then((docs) => !cancelled && setTabData((s) => ({ ...s, docs: { data: docs, docName: docs.docs?.[0]?.name || null, loading: false, error: null } })))
      .catch((err) => !cancelled && setTabData((s) => ({ ...s, docs: { ...s.docs, loading: false, error: errMsg(err) } })))
    return () => {
      cancelled = true
      setTabData((s) => (s.docs.loading ? { ...s, docs: { ...s.docs, loading: false } } : s))
    }
  }, [innerTab, activeTaskId, tabData.docs.data, tabData.docs.error, client])

  useEffect(() => {
    if (innerTab !== "explain" || !activeTaskId || tabData.explain.data || tabData.explain.error) return
    let cancelled = false
    setTabData((s) => ({ ...s, explain: { ...s.explain, loading: true, error: null } }))
    void client.explainEntity(`task:${activeTaskId}`)
      .then((res) => !cancelled && setTabData((s) => ({ ...s, explain: { data: res.explanation ?? { blocked: false, summary: "No active blockers" }, loading: false, error: null } })))
      .catch((err) => !cancelled && setTabData((s) => ({ ...s, explain: { ...s.explain, loading: false, error: errMsg(err) } })))
    return () => {
      cancelled = true
      setTabData((s) => (s.explain.loading ? { ...s, explain: { ...s.explain, loading: false } } : s))
    }
  }, [innerTab, activeTaskId, tabData.explain.data, tabData.explain.error, client])

  const ctx = useMemo(() => {
    if (!activeTask || !overview) return null
    const tid = activeTask.taskId
    const subs = (overview.submissions || []).filter((s) => s.taskId === tid)
    const latestSubmission = (activeTask.submissionId ? subs.find((s) => s.submissionId === activeTask.submissionId) : undefined) || subs[subs.length - 1] || null
    const sid = latestSubmission?.submissionId
    const reviews = (overview.executionReviews || []).filter((r) => r.taskId === tid || (sid && r.submissionId === sid))
    const consents = (overview.consents || []).filter((c) => c.taskId === tid || (sid && c.submissionId === sid))
    const subEvIds = new Set(latestSubmission?.evidenceIds || [])
    const rawEvidence = (overview.evidence || []).filter((ev) => ev.taskId === tid || subEvIds.has(ev.evidenceId))
    const recovery = deriveTaskRecoveryContext(activeTask, overview, sessions)
    const evidence = rawEvidence.length > 0 ? rawEvidence : recovery.evidence
    return {
      latestSubmission, reviews, consents, evidence, recovery,
      runningExec: (overview.executions || []).find((ex) => ex.taskId === tid && ACTIVE_EXEC.has((ex.status || "").toUpperCase())) || null,
      runningActivity: (overview.agents?.activities || []).find((act) => act.taskId === tid && (act.status || "").toLowerCase() === "running") || null,
      hasApprovedConsent: Boolean(sid && consents.some((c) => c.approved && c.submissionId === sid)),
      blockingFindingsCount: typeof activeTask.blockingFindingsCount === "number" ? activeTask.blockingFindingsCount : reviews.reduce((sum, r) => sum + (r.findings?.filter((f) => f?.blocking).length || 0), 0),
      submissionDigest: activeTask.submissionDigest || latestSubmission?.submissionDigest || null,
      reviewVerdict: activeTask.reviewVerdict || reviews[reviews.length - 1]?.verdict || null,
      evidenceCount: typeof activeTask.evidenceCount === "number" ? activeTask.evidenceCount : Math.max(evidence.length, recovery.evidence.length),
    }
  }, [activeTask, overview, sessions])

  const runControl = async (key: string, fn: () => Promise<string | void>, reset?: Partial<typeof EMPTY_DRAFT>) => {
    setBusy(key)
    patchDraft({ error: null, notice: null })
    try {
      const msg = await fn()
      await onRefresh()
      patchDraft({ ...reset, notice: msg || t("iceberg.actionSucceeded") })
    } catch (err) {
      patchDraft({ error: err instanceof OverlapNoActiveExecutionError ? t("overlap.steerNoActiveExecution", { targetTaskId: err.targetTaskId }) : errMsg(err) })
    } finally {
      setBusy(null)
    }
  }

  if (!activeTask || !ctx) {
    return (
      <div data-testid="iceberg-task-drawer" className="flex h-full min-h-0 flex-1 flex-col items-center justify-center p-6 text-center">
        <ShieldCheck className="h-6 w-6 text-[var(--ai4j-text-dim)]" />
        <div className="mt-2.5 text-[14px] font-semibold">{t("iceberg.drawerTitle")}</div>
      </div>
    )
  }

  const isRemoteHub = Boolean(readOnlyRemoteActions || overview?.ledgerBackend === "center-hub")
  const hasPendingSubmission = (activeTask.status || "").toUpperCase() === "IN_REVIEW" && !ctx.hasApprovedConsent && Boolean(ctx.latestSubmission?.submissionId)
  const canSignOff = !isRemoteHub && hasPendingSubmission
  const hasRunningWorker = !isRemoteHub && Boolean(ctx.runningExec || ctx.runningActivity)
  const isCrossSessionOrigin = Boolean(
    ctx.recovery.originSessionArchived
    || (activeSessionId && ctx.recovery.originSessionId && ctx.recovery.originSessionId !== activeSessionId),
  )
  const handleResumeTask = () => {
    const prompt = buildTaskResumePrompt(ctx.recovery)
    void Promise.resolve(onResumeTaskInSession?.(activeTask, prompt))
    onToast?.(t("iceberg.resumeInSessionToast"))
  }
  const activeDoc = tabData.docs.data?.docs?.find((d) => d.name === tabData.docs.docName) || tabData.docs.data?.docs?.[0] || null
  const activeTabState = innerTab === "docs" ? tabData.docs : innerTab === "explain" ? tabData.explain : null
  const submitSteer = () => ctx.runningExec && draft.steer.trim() && !busy && void runControl("steer", () => client.steerExecution(ctx.runningExec!.executionId, draft.steer.trim(), ctx.runningExec!.version).then(() => undefined), { steer: "" })
  const onSteerKey = (e: KeyboardEvent) => {
    if (e.key !== "Enter") return
    e.preventDefault()
    submitSteer()
  }
  const metaBadges = [
    activeTask.commitSha && { key: "sha", icon: <GitCommit className="h-3 w-3" />, text: activeTask.commitSha.slice(0, 7) },
    activeTask.treeHash && { key: "tree", icon: <GitBranch className="h-3 w-3" />, text: activeTask.treeHash.slice(0, 7) },
    ctx.submissionDigest && { key: "dig", icon: <Fingerprint className="h-3 w-3" />, text: ctx.submissionDigest.slice(0, 12) },
    activeTask.diffStat && { key: "diff", icon: <FileCode2 className="h-3 w-3" />, text: activeTask.diffStat },
  ].filter(Boolean) as Array<{ key: string; icon: ReactNode; text: string }>

  return (
    <div data-testid="iceberg-task-drawer" className="flex h-full min-h-0 flex-1 flex-col bg-[var(--ai4j-surface-0)] text-[var(--ai4j-text-primary)]">
      <div className="shrink-0 space-y-2.5 border-b border-[var(--ai4j-border-subtle)] p-3.5 text-[13px]">
        <div className="flex items-center justify-between gap-2">
          <span className="text-[13px] font-semibold text-[var(--ai4j-text-secondary)]">{t("iceberg.drawerTitle")}</span>
          <Button size="icon-sm" variant="ghost" onClick={() => void onRefresh()} aria-label={t("common.refresh")}><RefreshCw className="h-3.5 w-3.5" /></Button>
        </div>
        {tasks.length > 1 && <select aria-label={t("iceberg.drawerTitle")} value={activeTask.taskId} onChange={(e) => onSelectTaskId(e.target.value)} className="h-8 w-full rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2.5 text-[var(--ai4j-text-primary)] focus:border-[var(--ai4j-accent)] focus:outline-none">{tasks.map((tk) => <option key={tk.taskId} value={tk.taskId}>[{tk.status}] {tk.title}</option>)}</select>}
        <div className={CARD}>
          <div className="flex flex-wrap items-center gap-1.5"><Badge variant={STATUS_TONE[(activeTask.status || "").toUpperCase()] ?? "default"}>{activeTask.status}</Badge><span className="font-mono text-[var(--ai4j-text-dim)]">{activeTask.taskId}</span></div>
          <h3 className="mt-1.5 text-[14px] font-semibold leading-snug">{activeTask.title}</h3>
          <div className="mt-2 flex flex-wrap items-center gap-1.5">
            {metaBadges.map((b) => <Badge key={b.key} variant="outline" className="font-mono">{b.icon}{b.text}</Badge>)}
            {ctx.reviewVerdict && <Badge variant={VERDICT_TONE[ctx.reviewVerdict] ?? "amber"}>{ctx.reviewVerdict}</Badge>}
            <Badge variant="default">{t("iceberg.evidenceCountLabel")}: {ctx.evidenceCount}</Badge>
            {ctx.blockingFindingsCount > 0 && <Badge variant="rose">{t("iceberg.blockingFindings", { count: ctx.blockingFindingsCount })}</Badge>}
          </div>
        </div>
        {(canSignOff || hasRunningWorker || (isRemoteHub && hasPendingSubmission && onOpenRemoteCenter)) && (
          <div className="space-y-2">
            {isRemoteHub && hasPendingSubmission && onOpenRemoteCenter && (
              <div className="flex flex-wrap items-center gap-1.5">
                <Button size="sm" variant="primary" data-testid="drawer-open-closeout-center" onClick={() => onOpenRemoteCenter(activeTask.taskId)}><ShieldCheck className="h-3.5 w-3.5" />{t("centerDispatch.tabLabel")}</Button>
              </div>
            )}
            {canSignOff && (
              <div className="space-y-2">
                <div className="flex flex-wrap items-center gap-1.5">
                  <Button size="sm" variant="primary" disabled={Boolean(busy)} onClick={() => patchDraft({ approveRationale: "", dialog: "approve" })}><ShieldCheck className="h-3.5 w-3.5" />{t("iceberg.approveAndSign")}</Button>
                  <Button size="sm" variant="outline" disabled={Boolean(busy)} onClick={() => patchDraft({ rejectOpen: !draft.rejectOpen })}><XCircle className="h-3.5 w-3.5" />{t("iceberg.rejectRework")}</Button>
                </div>
                {draft.rejectOpen && <div className="flex items-center gap-1.5"><Input value={draft.rejectReason} onChange={(e) => patchDraft({ rejectReason: e.target.value })} placeholder={t("iceberg.rejectPlaceholder")} className="h-8 text-[13px]" /><Button size="sm" variant="destructive" disabled={Boolean(busy) || !draft.rejectReason.trim()} onClick={() => void runControl("reject", () => rejectTaskForRework(client, { taskId: activeTask.taskId, submissionId: ctx.latestSubmission?.submissionId, submissionDigest: ctx.submissionDigest, reason: draft.rejectReason.trim() }).then(() => undefined), { rejectReason: "", rejectOpen: false })}>{t("iceberg.rejectRework")}</Button></div>}
              </div>
            )}
            {hasRunningWorker && <div className="flex flex-wrap items-center gap-1.5">{ctx.runningExec && <><Input value={draft.steer} onChange={(e) => patchDraft({ steer: e.target.value })} onKeyDown={onSteerKey} placeholder={t("iceberg.steerPlaceholder")} className="h-8 min-w-[140px] flex-1 text-[13px]" /><Button size="sm" variant="outline" disabled={Boolean(busy) || !draft.steer.trim()} onClick={submitSteer}><Send className="h-3 w-3" />{t("iceberg.steerSend")}</Button></>}<Button size="sm" variant="destructive" disabled={Boolean(busy)} onClick={() => patchDraft({ dialog: "cancel" })}><Square className="h-3 w-3" />{t("iceberg.cancelWorker")}</Button></div>}
          </div>
        )}
        {draft.error && <div className="rounded-lg border border-rose-500/30 bg-rose-500/10 px-2.5 py-1.5 text-rose-600 dark:text-rose-300">{draft.error}</div>}
        {draft.notice && <div className="rounded-lg border border-emerald-500/30 bg-emerald-500/10 px-2.5 py-1.5 text-emerald-700 dark:text-emerald-300">{draft.notice}</div>}
        <SegmentedControl value={innerTab} onValueChange={setInnerTab} size="xs" fullWidth testIdPrefix="task-drawer-tab" options={[{ value: "summary", label: t("iceberg.drawerSummary") }, { value: "evidence", label: t("iceberg.drawerEvidence"), count: ctx.evidence.length }, { value: "docs", label: t("iceberg.drawerDocs") }, { value: "explain", label: t("iceberg.drawerExplain") }]} />
      </div>

      <div className="min-h-0 flex-1 overflow-y-auto p-3.5 text-[13px]">
        {activeTabState?.loading && <div className="mb-2 flex items-center gap-1.5 text-[var(--ai4j-text-muted)]"><Loader2 className="h-3.5 w-3.5 animate-spin" />Loading…</div>}
        {activeTabState?.error && <div className="mb-2 rounded-lg border border-rose-500/30 bg-rose-500/10 p-2.5 text-rose-600 dark:text-rose-300">{activeTabState.error}</div>}
        {innerTab === "summary" && (
          <div className="flex flex-col gap-3">
            {isCrossSessionOrigin && (
              <div
                data-testid="task-cross-session-recovery"
                className="flex flex-wrap items-center justify-between gap-2 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-2)] px-3 py-2"
              >
                <div className="flex min-w-0 flex-1 items-center gap-2 text-[var(--ai4j-text-secondary)]">
                  <Archive className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-muted)]" />
                  <span className="leading-snug">
                    {t(ctx.recovery.originSessionArchived ? "iceberg.recoveryArchivedBanner" : "iceberg.recoveryCrossSessionBanner")}
                  </span>
                </div>
                {ctx.recovery.resumableAcrossSessions && onResumeTaskInSession && (
                  <Button size="sm" variant="outline" data-testid="task-resume-in-session-btn" onClick={handleResumeTask}>
                    <Play className="h-3 w-3" />
                    <span>{t("iceberg.resumeInSession")}</span>
                  </Button>
                )}
              </div>
            )}
            <SurfaceOverlapAdvisoryStrip
              compact focusTaskId={activeTask.taskId} overlaps={overview?.surfaceOverlaps ?? []} busyKey={busy} testId="drawer-surface-overlap-strip"
              onAddDependsOn={isRemoteHub ? undefined : (from, to) => runControl(`dep:${from}:${to}`, () => executeOverlapDependsOn(client, from, to).then(() => t("overlap.dependsOnAddedToast", { from, to })))}
              onSteerOverlap={isRemoteHub ? undefined : (ov: SurfaceOverlapAdvisory) => runControl(`steer:${ov.taskId}:${ov.targetTaskId}`, () => executeOverlapSteer(client, overview, ov, t("overlap.steerInstruction", { peerId: ov.taskId, paths: (ov.paths ?? []).slice(0, 3).join(", ") || ov.title || ov.taskId })).then((exec) => t("overlap.steerSentToast", { targetTaskId: ov.targetTaskId, executionId: exec.executionId })))}
            />
            {activeTask.blockedReason && <div className="rounded-xl border border-[var(--ai4j-danger-border)] bg-[var(--ai4j-danger-soft)]/55 p-3 text-[var(--ai4j-danger)]"><div className="flex items-center gap-1.5 font-semibold"><AlertTriangle className="h-3.5 w-3.5" />{t("iceberg.taskBlockedLabel")}</div><p className="mt-1 leading-relaxed">{activeTask.blockedReason}</p></div>}
            {([[t("iceberg.taskGoalLabel"), activeTask.goal], [t("iceberg.taskPlanLabel"), activeTask.plan]] as const).map(([label, text]) => text && <div key={label} className={CARD}><div className={LABEL}>{label}</div><p className="mt-1 whitespace-pre-wrap text-[var(--ai4j-text-secondary)]">{text}</p></div>)}
            {ctx.recovery.results.length > 0 && (
              <div data-testid="task-recovery-results" className={CARD}>
                <div className={LABEL}>{t("iceberg.recoveryResultsLabel")}</div>
                <ul className="mt-1.5 list-disc space-y-1 pl-4 text-[var(--ai4j-text-secondary)]">
                  {ctx.recovery.results.map((item) => <li key={item} className="leading-snug">{item}</li>)}
                </ul>
              </div>
            )}
            {ctx.recovery.constraints.length > 0 && (
              <div data-testid="task-recovery-constraints" className={CARD}>
                <div className={LABEL}>{t("iceberg.recoveryConstraintsLabel")}</div>
                <ul className="mt-1.5 list-disc space-y-1 pl-4 text-[var(--ai4j-text-secondary)]">
                  {ctx.recovery.constraints.map((item) => <li key={item} className="leading-snug">{item}</li>)}
                </ul>
              </div>
            )}
            {ctx.recovery.deliverables.length > 0 && (
              <div data-testid="task-recovery-deliverables" className="flex flex-col gap-2">
                <div className="flex items-center justify-between">
                  <span className={LABEL}>{t("iceberg.recoveryDeliverablesLabel")}</span>
                  <span className="font-mono tabular-nums text-[var(--ai4j-text-dim)]">{ctx.recovery.deliverables.length}</span>
                </div>
                {ctx.recovery.deliverables.map((deliv) => (
                  <ArtifactDeliverableCard
                    key={deliv.id}
                    deliverable={deliv}
                    resolveRawFileUrl={(fp, dl) => client.resolveRawFileUrl(fp, dl)}
                    onPreview={onSelectDeliverable}
                    onToast={onToast}
                  />
                ))}
              </div>
            )}
            {ctx.recovery.unfinishedItems.length > 0 && (
              <div data-testid="task-recovery-unfinished" className="rounded-xl border border-[var(--ai4j-warning-border)] bg-[var(--ai4j-warning-soft)]/50 p-3">
                <div className="flex items-center gap-1.5 font-medium text-[var(--ai4j-warning)]">
                  <AlertTriangle className="h-3.5 w-3.5 shrink-0" />
                  <span>{t("iceberg.recoveryUnfinishedLabel")}</span>
                  <span className="font-mono tabular-nums">{ctx.recovery.unfinishedItems.length}</span>
                </div>
                <ul className="mt-1.5 list-disc space-y-1 pl-4 text-[var(--ai4j-text-secondary)]">
                  {ctx.recovery.unfinishedItems.map((item) => <li key={item} className="leading-snug">{item}</li>)}
                </ul>
              </div>
            )}
            {ctx.latestSubmission && (
              <div className="flex flex-col gap-1.5 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-3">
                <div className="flex items-center justify-between gap-2">
                  <div className="flex items-center gap-1.5">
                    <span className={LABEL}>{t("iceberg.taskSubmissionLabel")}</span>
                    {ctx.recovery.latestSubmissionVersion && <Badge variant="outline" className="font-mono">{ctx.recovery.latestSubmissionVersion}</Badge>}
                  </div>
                  <span className="font-mono text-[var(--ai4j-text-dim)]">{ctx.latestSubmission.submissionId}</span>
                </div>
                {ctx.latestSubmission.completionClaim && <p className="font-medium">{ctx.latestSubmission.completionClaim}</p>}
                {ctx.latestSubmission.verificationNotes && <p className="text-[var(--ai4j-text-muted)]">{ctx.latestSubmission.verificationNotes}</p>}
              </div>
            )}
            {ctx.reviews.length > 0 && <div className="flex flex-col gap-1.5"><div className={LABEL}>{t("iceberg.reviewVerdictLabel")}</div>{ctx.reviews.map((rev) => <div key={rev.reviewId} className={cn("flex flex-col gap-1.5", CARD)}><div className="flex flex-wrap items-center gap-1.5"><Badge variant={VERDICT_TONE[rev.verdict] ?? "amber"}>{rev.verdict}</Badge><span className="font-mono text-[var(--ai4j-text-muted)]">{formatActor(rev.reviewer)}</span></div>{(rev.findingsSummary || rev.rationale) && <p className="text-[var(--ai4j-text-secondary)]">{rev.findingsSummary || rev.rationale}</p>}{rev.findings?.map((f, idx) => <div key={f.findingId || idx} className="rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] p-2"><div className="flex items-center gap-1.5">{f.blocking && <Badge variant="rose">blocking</Badge>}{f.severity && <Badge variant="outline">{f.severity}</Badge>}{f.location && <span className="truncate font-mono text-[var(--ai4j-text-dim)]">{f.location}</span>}</div>{f.summary && <div className="mt-1">{f.summary}</div>}</div>)}</div>)}</div>}
            {ctx.consents.length > 0 && <div className="flex flex-col gap-1.5"><div className={LABEL}>{t("iceberg.taskConsentsLabel")}</div>{ctx.consents.map((c) => <div key={c.consentId} className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-2.5"><div className="flex flex-wrap items-center gap-1.5"><Badge variant={c.approved ? "emerald" : "rose"}>{c.approved ? "APPROVED" : "REJECTED"}</Badge><span className="font-mono">{formatActor(c.consenter)}</span>{c.submissionDigest && <span className="font-mono text-[var(--ai4j-text-dim)]">{c.submissionDigest.slice(0, 12)}</span>}</div>{c.rationale && <div className="mt-1 text-[var(--ai4j-text-muted)]">{c.rationale}</div>}</div>)}</div>}
          </div>
        )}
        {innerTab === "evidence" && <div className="space-y-2">{ctx.evidence.length === 0 ? <div className={cn(CARD, "p-6 text-center text-[var(--ai4j-text-muted)]")}>0 {t("iceberg.drawerEvidence")}</div> : ctx.evidence.map((ev) => isDaEvidence(ev) ? <DaEvidenceSummaryCard key={ev.evidenceId} evidence={ev} onOpenInLivePreview={onOpenInLivePreview} onQuoteToComposer={onQuoteToComposer} /> : <div key={ev.evidenceId} className={CARD}><div className="flex flex-wrap items-center justify-between gap-1.5"><Badge variant="outline">{ev.kind || "EVIDENCE"}</Badge>{ev.createdAtEpochMs && <span className="text-[var(--ai4j-text-dim)]">{formatRelativeTime(ev.createdAtEpochMs)}</span>}</div>{ev.summary && <div className="mt-1.5">{ev.summary}</div>}{ev.location && <div className="mt-1 break-all font-mono text-[var(--ai4j-text-muted)]">{ev.location}</div>}</div>)}</div>}
        {innerTab === "docs" && tabData.docs.data && !tabData.docs.loading && <div className="space-y-2.5">{tabData.docs.data.docs.length === 0 ? <div className={cn(CARD, "p-6 text-center text-[var(--ai4j-text-muted)]")}>No task docs</div> : <><div className="flex flex-wrap gap-1.5">{tabData.docs.data.docs.map((doc) => <button key={doc.name} type="button" onClick={() => setTabData((s) => ({ ...s, docs: { ...s.docs, docName: doc.name } }))} className={cn("inline-flex cursor-pointer items-center gap-1 rounded-lg border px-2 py-1 transition-colors", activeDoc?.name === doc.name ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]" : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-secondary)]")}><FileText className="h-3 w-3" /><span>{doc.relativePath || doc.name}</span></button>)}</div>{activeDoc && <pre className={cn("max-h-[420px] overflow-auto whitespace-pre-wrap font-mono leading-relaxed text-[var(--ai4j-text-secondary)]", CARD)}>{activeDoc.content}</pre>}</>}</div>}
        {innerTab === "explain" && tabData.explain.data && !tabData.explain.loading && <div className="space-y-2"><div className="flex items-center gap-2"><Badge variant={tabData.explain.data.blocked ? "rose" : "emerald"}>{tabData.explain.data.blocked ? <AlertTriangle className="h-3 w-3" /> : <CheckCircle2 className="h-3 w-3" />}{tabData.explain.data.blocked ? "BLOCKED" : "CLEAR"}</Badge>{tabData.explain.data.status && <Badge variant="outline">{tabData.explain.data.status}</Badge>}</div>{tabData.explain.data.summary && <p className="text-[var(--ai4j-text-secondary)]">{tabData.explain.data.summary}</p>}{tabData.explain.data.root && <BlockerNodeCard node={tabData.explain.data.root} />}{(tabData.explain.data.blockers || []).map((b, i) => <BlockerNodeCard key={`${b.entityId || b.code || i}`} node={b} />)}</div>}
      </div>

      <ActionDialog open={draft.dialog === "approve"} onClose={() => patchDraft({ dialog: null })} title={t("iceberg.approveConfirmTitle")} desc={t("iceberg.approveConfirmDesc")} cancelLabel={t("common.cancel")} confirmLabel={t("iceberg.approveAndSign")} variant="primary" disabled={busy === "approve" || !ctx.latestSubmission?.submissionId} loading={busy === "approve"} onConfirm={() => void runControl("approve", () => approveAndCompleteTaskAsOwner(client, { taskId: activeTask.taskId, submissionId: ctx.latestSubmission!.submissionId, submissionDigest: ctx.submissionDigest, rationale: draft.approveRationale.trim() || undefined }).then(() => undefined), { dialog: null, approveRationale: "" })}>
        <div className={cn("mt-3 space-y-1.5 text-[13px]", CARD)}>
          <div className="font-medium">{activeTask.title}</div>
          <div className="font-mono text-[var(--ai4j-text-muted)]"><div>actor: human:owner</div>{ctx.latestSubmission?.submissionId && <div>submissionId: {ctx.latestSubmission.submissionId}</div>}{ctx.submissionDigest && <div className="break-all">{t("iceberg.digestLabel")}: {ctx.submissionDigest}</div>}{activeTask.commitSha && <div>{t("iceberg.commitLabel")}: {activeTask.commitSha}</div>}</div>
          <Input value={draft.approveRationale} onChange={(e) => patchDraft({ approveRationale: e.target.value })} placeholder={t("iceberg.ownerBadge")} className="mt-2 h-8 text-[13px]" />
        </div>
      </ActionDialog>
      <ActionDialog open={draft.dialog === "cancel"} onClose={() => patchDraft({ dialog: null })} title={t("iceberg.cancelWorkerTitle")} desc={t("iceberg.cancelWorkerDesc")} cancelLabel={t("common.cancel")} confirmLabel={t("iceberg.cancelWorker")} variant="destructive" disabled={busy === "cancel"} onConfirm={() => void runControl("cancel", () => cancelHarnessWorker(client, { executionId: ctx.runningExec?.executionId, activityId: ctx.runningActivity?.id, taskId: activeTask.taskId, reason: "Stopped by human:owner from Task Inspector" }).then(() => undefined), { dialog: null })} />
    </div>
  )
}

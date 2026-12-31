import { HubDeliveryReview } from "./HubDeliveryReview"
import { TaskDeliveryAction } from "./TaskDeliveryAction"
import { AlertOctagon, AlertTriangle, CheckCircle2, ChevronRight, GitBranch, Layers, Loader2, RefreshCw, Send, ShieldAlert, WifiOff, X, XCircle } from "lucide-react"
import { useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import type { CenterAgendaItem, CenterConflictAlert, CenterExecutionRecord, CenterSupervisoryAgenda, CenterTaskRecord, WorkBlockerTreeNode } from "@/api/centerTypes"
import { AlertBanner, DashedEmpty, filterAgendaByScope, scopeMatches, SelectBox } from "@/components/control-plane/centerPrimitives"
import { CP_CARD_CLASS } from "@/components/control-plane/controlPlanePrimitives"
import { statusMeta } from "@/components/control-plane/harnessShared"
import { SurfaceOverlapAdvisoryStrip } from "@/components/control-plane/SurfaceOverlapAdvisoryStrip"
import { ControlReceiptList } from "@/components/workbench/ControlReceiptList"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { ResizeHandle, useResizablePane } from "@/components/ui/resize-handle"
import { receiptsForExecution, type CenterControlReceipt } from "@/lib/centerControlReceipts"
import { formatHubLivenessParts, formatIdentityCard } from "@/lib/identityCard"
import {
  filterRecordsByProjectScope,
  isPrivateWorkRecord,
  type CenterConnectivityStatus,
  type ProjectScopeTuple,
} from "@/lib/centerIsolation"

const KNOWN_CODES = new Set([
  "STALE_READ_SET", "EPOCH_FENCED", "ZERO_CREDENTIAL_VIOLATION", "PROTOCOL_VERSION_UNSUPPORTED",
  "AUTH_SELF_REVIEW_DENIED", "SELF_REVIEW_DENIED", "IDEMPOTENCY_KEY_CONFLICT",
])
const STATUS_OPTS = [
  ["", "center.ledger.statusAll"], ["BLOCKED", "center.ledger.statusBlocked"],
  ["ACTIVE", "center.ledger.statusActive"], ["IN_REVIEW", "center.ledger.statusInReview"], ["DONE", "center.ledger.statusDone"],
] as const
const INITIAL_VISIBLE = 100
const EXPAND_STEP = 100

export function CenterConflictBanners({ conflicts, onRefresh, onDismiss }: { conflicts: CenterConflictAlert[], onRefresh: () => void, onDismiss: (id: string) => void }) {
  const { t } = useTranslation()
  if (conflicts.length === 0) return null
  return (
    <div className="space-y-2" role="region" aria-label="Conflict Alerts">
      {conflicts.slice(0, 3).map((alert) => {
        const isWarn = alert.severity === "warning"
        return (
          <AlertBanner key={alert.id} tone={isWarn ? "amber" : "rose"} className="flex flex-wrap items-start justify-between gap-2">
            <div className="min-w-0 flex-1 space-y-0.5">
              <div className="flex flex-wrap items-center gap-1.5 font-semibold">
                {isWarn ? <AlertTriangle className="h-3.5 w-3.5 shrink-0" /> : <AlertOctagon className="h-3.5 w-3.5 shrink-0" />}
                <span className="font-mono">{alert.code}</span>
                {alert.status && <Badge variant="outline">HTTP {alert.status}</Badge>}
                {alert.entityId && <Badge variant="outline">{alert.entityId}</Badge>}
              </div>
              <div>{KNOWN_CODES.has(alert.code) ? t(`center.conflicts.${alert.code}`) : t("center.conflicts.defaultHint")}</div>
              <div className="font-mono text-[12px] opacity-85">{alert.upgradeGuidance || alert.message}</div>
            </div>
            <div className="flex shrink-0 items-center gap-1">
              <Button size="sm" variant="outline" onClick={onRefresh}>{t("center.conflicts.refreshState")}</Button>
              <Button size="icon-sm" variant="ghost" aria-label={t("center.conflicts.dismiss")} onClick={() => onDismiss(alert.id)}><X className="h-3.5 w-3.5" /></Button>
            </div>
          </AlertBanner>
        )
      })}
    </div>
  )
}

export interface CenterLedgerPaneProps {
  blockerTree: WorkBlockerTreeNode[], loadedTaskCount: number, loadedPages: number, hasMoreTasks: boolean, loadingPage: boolean
  projectKey?: string | null, scopeFilter: string, statusFilter: string, hideScopeInput?: boolean
  activeScopeTuple?: ProjectScopeTuple | null
  centerConnectivity?: CenterConnectivityStatus
  accessRevoked?: { code: string; message?: string; purgedCount?: number } | null
  onRetryConnect?: () => void
  selectedTask: CenterTaskRecord | null, selectedTaskExecs: CenterExecutionRecord[], agenda: CenterSupervisoryAgenda | null, busyAction: string | null
  onScopeChange: (scope: string) => void, onStatusChange: (status: string) => void, onApplyFilters: () => void
  onSelectTask: (taskId: string) => void, onLoadMoreTasks: () => void, onSendSteer: (instructions: string) => Promise<void>
  onApproveSubmission: (item: CenterAgendaItem) => Promise<void>, onRequestChanges: (item: CenterAgendaItem) => Promise<void>
  onAnswerEscalation: (item: CenterAgendaItem, answer: string, selectedOption?: string) => Promise<void>
  delivery?: { client: import("@/api/centerClient").HarnessCenterClient; scope: string; scopeKey: string; refresh: () => Promise<unknown> }
  onAddDependsOn?: (fromTaskId: string, toTaskId: string) => Promise<void>
  controlReceipts?: ReadonlyArray<CenterControlReceipt>
}

export function CenterLedgerPane({
  blockerTree, loadedTaskCount, loadedPages, hasMoreTasks, loadingPage, projectKey = null,
  scopeFilter, statusFilter, hideScopeInput = false, activeScopeTuple = null, centerConnectivity, accessRevoked = null, onRetryConnect,
  selectedTask, selectedTaskExecs, agenda, busyAction,
  onScopeChange, onStatusChange, onApplyFilters, onSelectTask, onLoadMoreTasks,
  delivery, onSendSteer, onApproveSubmission, onRequestChanges, onAnswerEscalation, onAddDependsOn,
  controlReceipts = [],
}: CenterLedgerPaneProps) {
  const { t } = useTranslation()
  const createAction = delivery && (
    <TaskDeliveryAction key={delivery.scopeKey} disabled={!!busyAction} action={{
      kind: "create", requireScope: !delivery.scope, onConfirm: async (title, goal, scope) => {
        const { task } = await delivery.client.createTask({ title, goal, scopeKey: delivery.scope || scope })
        onSelectTask(task.taskId)
        await delivery.refresh()
      },
    }} />
  )
  const deliveryAction = delivery && (selectedTask?.status === "IN_REVIEW" && selectedTask.submissionId ? (
    <HubDeliveryReview key={`${delivery.scopeKey}:${selectedTask.submissionId}`} client={delivery.client}
      submissionId={selectedTask.submissionId} taskId={selectedTask.taskId} refresh={delivery.refresh} />
  ) : selectedTask?.status === "PLANNED" && !selectedTask.lastExecutionId ? (
    <TaskDeliveryAction key={selectedTask.taskId} disabled={!!busyAction} action={{
      kind: "start", onConfirm: async () => {
        await delivery.client.startTask(selectedTask.taskId)
        await delivery.refresh()
      },
    }} />
  ) : selectedTask?.status === "ACTIVE" && selectedTask.lastExecutionId &&
    selectedTaskExecs.some(ex => ex.executionId === selectedTask.lastExecutionId && ex.status === "SUCCEEDED") ? (
    <TaskDeliveryAction key={selectedTask.lastExecutionId} disabled={!!busyAction} action={{
      kind: "submit", onConfirm: async (location, claim) => {
        await delivery.client.submitVerifiedTask(selectedTask.taskId, selectedTask.lastExecutionId!, location, claim)
        await delivery.refresh()
      },
    }} />
  ) : null)
  const leftPane = useResizablePane("ai4j:pane:center-ops-left", 420, 280, 680)
  const [steerInput, setSteerInput] = useState("")
  const [escAnswers, setEscAnswers] = useState<Record<string, string>>({})
  const [visibleLimit, setVisibleLimit] = useState<Record<string, number>>({})
  const boundScope = (projectKey || "").trim()
  const prevBoundRef = useRef<string | null>(null)

  useEffect(() => {
    if (prevBoundRef.current === boundScope) return
    const isInitial = prevBoundRef.current === null
    prevBoundRef.current = boundScope
    if (isInitial ? (boundScope && !scopeFilter.trim()) : scopeFilter !== boundScope) onScopeChange(boundScope)
  }, [boundScope, onScopeChange, scopeFilter])

  const effectiveScope = (scopeFilter || boundScope).trim()
  const visibleTree = useMemo(
    () =>
      blockerTree
        .filter((n) => !isPrivateWorkRecord(n.work))
        .map((n) => {
          const teamOnly = n.tasks.filter((tn) => !isPrivateWorkRecord(tn.task))
          const scopedTasks = activeScopeTuple
            ? teamOnly.filter((tn) => filterRecordsByProjectScope([tn.task], activeScopeTuple, { excludePrivate: true }).length > 0)
            : !effectiveScope
              ? teamOnly
              : teamOnly.filter((tn) => scopeMatches(effectiveScope, tn.task.scopeKey))
          return {
            ...n,
            tasks: scopedTasks,
            totalTasks: scopedTasks.length,
            blockedCount: scopedTasks.filter((tn) => tn.isBlocked).length,
          }
        })
        .filter((n) => n.tasks.length > 0),
    [blockerTree, effectiveScope, activeScopeTuple],
  )
  const visibleAgenda = useMemo(() => {
    const scoped = filterAgendaByScope(agenda, effectiveScope)
    if (!scoped) return null
    return {
      ...scoped,
      awaitingRuling: (scoped.awaitingRuling ?? []).filter((item) => !isPrivateWorkRecord(item)),
      answeredPendingFollowUp: (scoped.answeredPendingFollowUp ?? []).filter((item) => !isPrivateWorkRecord(item)),
    }
  }, [agenda, effectiveScope])

  const submitSteer = async () => {
    if (!steerInput.trim()) return
    await onSendSteer(steerInput.trim())
    setSteerInput("")
  }
  const submitEsc = async (item: CenterAgendaItem, opt?: string) => {
    const escId = item.escalationId || item.itemId
    const answer = (opt || escAnswers[escId] || item.recommend || "").trim()
    if (!answer) return
    await onAnswerEscalation(item, answer, opt)
    setEscAnswers((prev) => ({ ...prev, [escId]: "" }))
  }
  const displayedCount = effectiveScope || activeScopeTuple ? visibleTree.reduce((sum, n) => sum + n.totalTasks, 0) : loadedTaskCount

  if (accessRevoked) {
    return (
      <div data-testid="center-ledger-revoked" className="flex min-h-0 flex-1 items-center justify-center p-6">
        <div className="max-w-md rounded-[var(--ai4j-radius-lg)] border border-[var(--ai4j-danger-border)] bg-[var(--ai4j-danger-soft)] p-5 text-[12px] text-[var(--ai4j-danger)]">
          <div className="flex items-center gap-2 text-[14px] font-semibold">
            <ShieldAlert className="h-4 w-4 shrink-0" aria-hidden="true" />
            <span>{t("centerW08.ledger.revokedTitle")}</span>
            <Badge variant="rose" className="font-mono">{accessRevoked.code}</Badge>
          </div>
          <p className="mt-2 leading-relaxed">{t("centerW08.ledger.revokedBody")}</p>
        </div>
      </div>
    )
  }

  if (centerConnectivity === "disconnected") {
    return (
      <div data-testid="center-ledger-disconnected" className="flex min-h-0 flex-1 items-center justify-center p-6">
        <div className="max-w-md rounded-[var(--ai4j-radius-lg)] border border-[var(--ai4j-danger-border)] bg-[var(--ai4j-danger-soft)] p-5 text-[12px] text-[var(--ai4j-danger)]">
          <div className="flex items-center gap-2 text-[14px] font-semibold">
            <WifiOff className="h-4 w-4 shrink-0" aria-hidden="true" />
            <span>{t("centerW08.ledger.disconnectedTitle")}</span>
          </div>
          <p className="mt-2 leading-relaxed">{t("centerW08.ledger.disconnectedBody")}</p>
          {onRetryConnect && (
            <div className="mt-3">
              <Button size="sm" variant="outline" data-testid="center-ledger-retry-connect" onClick={onRetryConnect}>
                <RefreshCw className="h-3.5 w-3.5" aria-hidden="true" />
                <span>{t("centerW08.ledger.retryBtn")}</span>
              </Button>
            </div>
          )}
        </div>
      </div>
    )
  }

  return (
    <div className="flex min-h-0 flex-1 overflow-hidden">
      <div style={{ width: leftPane.size }} className="flex min-h-0 shrink-0 flex-col border-r border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]">
        <div className="flex flex-wrap items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] p-3">
          {!hideScopeInput && (
            <Input value={scopeFilter} onChange={(e) => onScopeChange(e.target.value)} onKeyDown={(e) => e.key === "Enter" && onApplyFilters()} placeholder={boundScope || t("center.ledger.scopePlaceholder")} className="h-8 text-xs" />
          )}
          {boundScope && <Badge variant="blue" data-testid="center-bound-project-badge" className="shrink-0 font-mono">{boundScope}</Badge>}
          {delivery?.scope && <TaskDeliveryAction key={`bind:${delivery.scopeKey}`} disabled={!!busyAction} action={{
            kind: "bind", onConfirm: async (nodeId, owner) => {
              await delivery.client.bindProjectDevice(delivery.scope, nodeId, owner)
            },
          }} />}
          {createAction}
          <SelectBox value={statusFilter} onChange={onStatusChange} options={STATUS_OPTS.map(([value, key]) => ({ value, label: t(key) }))} className="h-8 min-w-[132px] px-2.5 text-xs" />
        </div>
        <div className="min-h-0 flex-1 space-y-3 overflow-y-auto p-3">
          <SurfaceOverlapAdvisoryStrip overlaps={agenda?.surfaceOverlaps ?? []} truncated={agenda?.surfaceOverlapsTruncated} onAddDependsOn={onAddDependsOn} onSelectTask={onSelectTask} busyKey={busyAction} testId="center-surface-overlap-strip" />
          <div className="flex items-center justify-between text-[12px] font-medium text-[var(--ai4j-text-muted)]">
            <span className="inline-flex items-center gap-1"><GitBranch className="h-3.5 w-3.5" /><span>{t("center.ledger.worksTitle")}</span></span>
            <span data-testid="center-ledger-summary" className="font-mono tabular-nums">{t("center.ledger.loadedSummary", { count: displayedCount, pages: Math.max(1, loadedPages) })}</span>
          </div>
          {visibleTree.length === 0 ? <DashedEmpty className="p-5">{t("center.ledger.noTasks")}</DashedEmpty> : visibleTree.map((workNode) => {
            const lim = visibleLimit[workNode.workId] ?? INITIAL_VISIBLE
            const slice = workNode.tasks.slice(0, lim)
            const remaining = workNode.tasks.length - slice.length
            return (
              <div key={workNode.workId} data-testid={`center-work-${workNode.workId}`} className="rounded-xl bg-[var(--ai4j-surface-elevated)] p-2.5 shadow-[var(--ai4j-shadow-sm)] ring-1 ring-black/[0.04] dark:ring-white/[0.06]">
                <div className="flex items-center justify-between gap-2 pb-1.5">
                  <div className="flex min-w-0 items-center gap-1.5"><Layers className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-muted)]" /><span className="truncate text-[12px] font-semibold text-[var(--ai4j-text-primary)]">{workNode.title}</span></div>
                  <div className="flex shrink-0 items-center gap-1">{workNode.blockedCount > 0 && <Badge variant="rose">{t("center.ledger.blockedBadge", { count: workNode.blockedCount })}</Badge>}<Badge variant="default">{workNode.totalTasks}</Badge></div>
                </div>
                <div className="space-y-1 pl-2">
                  {slice.map((tn) => {
                    const meta = statusMeta(tn.task.status)
                    const isSel = selectedTask?.taskId === tn.task.taskId
                    return (
                      <button key={tn.task.taskId} type="button" data-testid={`center-task-${tn.task.taskId}`} onClick={() => onSelectTask(tn.task.taskId)} className={`flex w-full flex-col gap-0.5 rounded-lg px-2 py-1.5 text-left transition-colors cursor-pointer ${isSel ? "bg-blue-50/85 ring-1 ring-blue-300 dark:bg-blue-500/15 dark:ring-blue-500/40" : "hover:bg-zinc-100/80 dark:hover:bg-zinc-800/70"}`}>
                        <div className="flex items-center justify-between gap-1.5">
                          <span className="flex min-w-0 items-center gap-1.5 text-[12px] font-medium text-zinc-800 dark:text-zinc-100"><ChevronRight className="h-3 w-3 shrink-0 text-zinc-400" /><span className="truncate">{tn.task.title}</span></span>
                          <div className="flex shrink-0 items-center gap-1">{tn.circuitBroken && <Badge variant="rose">{t("center.ledger.circuitBrokenBadge")}</Badge>}<Badge variant={meta.variant}>{meta.label}</Badge></div>
                        </div>
                        {tn.isBlocked && tn.blockerReason && <div className="truncate pl-4 text-[12px] text-rose-600 dark:text-rose-400">{tn.blockerReason}</div>}
                      </button>
                    )
                  })}
                  {remaining > 0 && (
                    <div className="flex items-center gap-1.5 pt-1">
                      <Button size="sm" variant="ghost" className="h-6 flex-1 text-[12px]" onClick={() => setVisibleLimit((p) => ({ ...p, [workNode.workId]: lim + EXPAND_STEP }))}>{t("center.ledger.showMoreWorkTasks", { step: Math.min(EXPAND_STEP, remaining), remaining })}</Button>
                      <Button size="sm" variant="outline" className="h-6 text-[12px]" onClick={() => setVisibleLimit((p) => ({ ...p, [workNode.workId]: workNode.tasks.length }))}>{t("center.ledger.showAllWorkTasks", { count: workNode.tasks.length })}</Button>
                    </div>
                  )}
                </div>
              </div>
            )
          })}
          {(hasMoreTasks || visibleTree.length > 0) && (
            <div className="pt-1 text-center">
              {hasMoreTasks ? (
                <Button size="sm" variant="outline" data-testid="center-ledger-load-more" disabled={loadingPage} onClick={onLoadMoreTasks} className="w-full">
                  {loadingPage && <Loader2 className="h-3.5 w-3.5 animate-spin" />}<span>{loadingPage ? t("center.ledger.loadingMore") : t("center.ledger.loadMore")}</span>
                </Button>
              ) : <span data-testid="center-ledger-end" className="text-xs text-[var(--ai4j-text-dim)]">{t("center.ledger.noMorePages")}</span>}
            </div>
          )}
        </div>
      </div>
      <ResizeHandle edge="grow-right" currentSize={leftPane.size} minSize={280} maxSize={680} onResize={leftPane.setSize} onReset={leftPane.resetSize} />
      <div className="min-h-0 flex-1 space-y-4 overflow-y-auto p-5">
        {selectedTask ? (
          <div data-testid="center-selected-task-card" className={`${CP_CARD_CLASS} p-4`}>
            <div className="flex items-center gap-2"><h3 className="text-[14px] font-semibold text-zinc-900 dark:text-zinc-100">{selectedTask.title}</h3><Badge data-testid="center-selected-task-status" variant={statusMeta(selectedTask.status).variant}>{selectedTask.status}</Badge></div>
            <div className="mt-1 font-mono text-[12px] text-zinc-500">{selectedTask.taskId}{selectedTask.scopeKey ? ` ${selectedTask.scopeKey}` : ""}{selectedTask.budgetUsage ? ` ${t("center.ledger.budgetTokens", { tokens: selectedTask.budgetUsage.totalTokens })}` : ""}</div>
            {deliveryAction}
            {selectedTask.blockedReason && <AlertBanner tone="rose" className="mt-2.5" icon={<ShieldAlert className="h-4 w-4 shrink-0" />}>{selectedTask.blockedReason}</AlertBanner>}
            {selectedTaskExecs.length > 0 && (
              <div className="mt-3 space-y-1.5">
                {selectedTaskExecs.slice(0, 4).map((ex) => (
                  <div key={ex.executionId} className="rounded-lg bg-zinc-50 px-2.5 py-1.5 text-xs dark:bg-zinc-950/60">
                    <div className="flex flex-wrap items-center justify-between gap-2">
                      <span className="font-mono font-medium text-zinc-800 dark:text-zinc-100">{ex.executionId}</span>
                      <div className="flex items-center gap-1.5">
                        {ex.agentId && <Badge variant="outline" title={formatIdentityCard({ agentName: ex.agentId, nodeName: ex.assignedNodeId }).label}>{formatIdentityCard({ agentName: ex.agentId, nodeName: ex.assignedNodeId }).label}</Badge>}
                        <Badge variant={statusMeta(ex.status).variant}>{ex.status}</Badge>
                      </div>
                    </div>
                    {(typeof ex.runningForMs === "number" || typeof ex.idleForMs === "number" || typeof ex.remainingMs === "number") && (
                      <div data-testid={`center-exec-liveness-${ex.executionId}`} className="mt-1 font-mono text-[11px] text-zinc-500">{formatHubLivenessParts(ex)}</div>
                    )}
                    <details className="mt-1 text-[11px] text-zinc-500">
                      <summary className="cursor-pointer select-none hover:text-zinc-700 dark:hover:text-zinc-300">
                        {t("center.ledger.technicalDetails")}
                      </summary>
                      <div className="mt-1 font-mono opacity-85">
                        {t("center.ledger.leaseInfo", { leaseId: ex.leaseId || "none", epoch: ex.fencingToken ?? 0 })}
                      </div>
                    </details>
                  </div>
                ))}
              </div>
            )}
            {(selectedTaskExecs.length > 0 || selectedTask.lastExecutionId) && (
              <div className="mt-3 flex items-center gap-2">
                <Input data-testid="center-steer-input" value={steerInput} onChange={(e) => setSteerInput(e.target.value)} onKeyDown={(e) => e.key === "Enter" && void submitSteer()} placeholder={t("center.ledger.steerPlaceholder")} className="h-8 text-[12px]" />
                <Button size="sm" variant="primary" data-testid="center-steer-send" disabled={!steerInput.trim() || Boolean(busyAction?.startsWith("steer:"))} onClick={() => void submitSteer()}><Send className="h-3.5 w-3.5" /><span>{t("center.ledger.steerSend")}</span></Button>
              </div>
            )}
            <ControlReceiptList receipts={receiptsForExecution(controlReceipts, selectedTaskExecs[0]?.executionId || selectedTask.lastExecutionId)} testIdPrefix="center-steer-receipt" compact className="mt-2" />
          </div>
        ) : <DashedEmpty className="rounded-2xl p-6 text-[12px]">{t("center.ledger.selectTaskHint")}</DashedEmpty>}

        <div data-testid="center-agenda-card" className={`${CP_CARD_CLASS} p-4`}>
          <div className="flex flex-wrap items-center justify-between gap-2 pb-3">
            <h3 className="whitespace-nowrap text-sm font-semibold text-[var(--ai4j-text-primary)]">{t("center.ledger.agendaTitle")}</h3>
            <div className="flex items-center gap-1.5">
              <Badge variant="amber">{t("center.ledger.awaitingRulingCount", { count: visibleAgenda?.awaitingRuling?.length ?? 0 })}</Badge>
              <Badge variant="blue">{t("center.ledger.pendingFollowUpCount", { count: visibleAgenda?.answeredPendingFollowUp?.length ?? 0 })}</Badge>
            </div>
          </div>
          {(visibleAgenda?.awaitingRuling?.length ?? 0) === 0 ? <div className="text-[12px] text-zinc-500">{t("center.ledger.noAgenda")}</div> : (
            <div className="space-y-3">
              {(visibleAgenda?.awaitingRuling ?? []).map((item) => {
                const escId = item.escalationId || item.itemId
                const isReview = Boolean(item.submissionId) && item.kind !== "ESCALATION"
                return (
                  <div key={item.itemId} data-testid={`center-agenda-item-${item.itemId}`} className="rounded-xl border border-zinc-200/80 bg-zinc-50/70 p-3 dark:border-zinc-800 dark:bg-zinc-950/60">
                    <div className="flex flex-wrap items-center justify-between gap-2">
                      <div className="flex items-center gap-1.5"><Badge variant={isReview ? "amber" : "rose"}>{item.kind}</Badge><span className="text-[12px] font-semibold text-zinc-900 dark:text-zinc-100">{item.title || item.question || item.itemId}</span></div>
                      {item.taskId && <span className="font-mono text-[12px] text-zinc-500">{item.taskId}</span>}
                    </div>
                    {item.reason && <p className="mt-1 text-[12px] text-zinc-600 dark:text-zinc-300">{item.reason}</p>}
                    {isReview ? (
                      <div className="mt-2.5 flex flex-wrap items-center gap-2">
                        <Button size="sm" variant="primary" data-testid={`center-agenda-approve-${item.submissionId}`} disabled={busyAction === `approve:${item.submissionId}`} onClick={() => void onApproveSubmission(item)}><CheckCircle2 className="h-3.5 w-3.5" /><span>{t("center.ledger.approveComplete")}</span></Button>
                        <Button size="sm" variant="destructive" disabled={busyAction === `rework:${item.submissionId}`} onClick={() => void onRequestChanges(item)}><XCircle className="h-3.5 w-3.5" /><span>{t("center.ledger.requestChanges")}</span></Button>
                      </div>
                    ) : (
                      <div className="mt-2.5 space-y-2">
                        {(item.options?.length ?? 0) > 0 && <div className="flex flex-wrap gap-1.5">{(item.options ?? []).map((opt) => <Button key={opt} size="sm" variant={opt === item.recommend ? "primary" : "outline"} onClick={() => void submitEsc(item, opt)}>{opt}</Button>)}</div>}
                        <div className="flex items-center gap-2">
                          <Input data-testid={`center-agenda-escalation-input-${escId}`} value={escAnswers[escId] ?? ""} onChange={(e) => setEscAnswers((p) => ({ ...p, [escId]: e.target.value }))} placeholder={t("center.ledger.escalationAnswerPlaceholder")} className="h-8 text-[12px]" />
                          <Button size="sm" variant="primary" data-testid={`center-agenda-escalation-submit-${escId}`} onClick={() => void submitEsc(item)}>{t("center.ledger.escalationSubmit")}</Button>
                        </div>
                      </div>
                    )}
                  </div>
                )
              })}
            </div>
          )}
        </div>
      </div>
    </div>
  )
}

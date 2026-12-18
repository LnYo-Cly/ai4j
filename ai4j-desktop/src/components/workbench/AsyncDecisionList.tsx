import { AlertTriangle, ArrowUpRight, Check, CheckCircle2, Eye, FolderGit2, Globe, HelpCircle, Loader2, MessageSquare, RefreshCw, Scale, Send, ShieldCheck, Square, XCircle } from "lucide-react"
import { type ReactNode, useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { SyncConflictCard } from "@/components/workbench/SyncConflictCard"
import { ControlReceiptList } from "@/components/workbench/ControlReceiptList"
import { ProposalApprovalCard } from "@/components/workbench/ProposalApprovalCard"
import type { HttpTransport } from "@/api/http"
import type { FencedDraftClient } from "@/lib/fencedDraftClient"
import { RESIDENT_CEO_PROPOSAL_CODE, type ResidentCeoPolicyMode, type ResidentCeoProposal } from "@/lib/residentCeoTypes"
import { receiptsForExecution, type CenterControlReceipt } from "@/lib/centerControlReceipts"
import { cn, formatRelativeTime } from "@/lib/utils"
import {
  inboxItemToSyncConflict,
  isSyncConflictInboxItem,
  matchesWorkspacePath,
  type AsyncSyncConflictItem,
  type ConflictResolutionOptions,
  type SyncConflictResolution,
  type SyncConflictResolutionResult,
  type SyncConflictState,
} from "@/lib/workbenchOverview"
import type { IcebergInboxCategory, IcebergInboxItem, IcebergTaskInspectTarget } from "@/types/iceberg"

export type AsyncDecisionScope = "workspace" | "all"
export interface AsyncDecisionListProps {
  items: IcebergInboxItem[]
  syncConflicts?: AsyncSyncConflictItem[]
  activeWorkspacePath: string | null
  hasRemoteCenter?: boolean
  defaultScope?: AsyncDecisionScope
  loading?: boolean
  onRefresh?: () => void | Promise<void>
  onSelectWorkspace?: (workspacePath: string) => void | Promise<void>
  onJumpToSession?: (sessionId: string, workspacePath?: string | null) => Promise<void> | void
  onInspectTask?: (target: IcebergTaskInspectTarget) => void
  onApproveItem: (item: IcebergInboxItem, rationale?: string) => Promise<void> | void
  onRejectItem: (item: IcebergInboxItem, reason: string) => Promise<void> | void
  onAnswerEscalation: (item: IcebergInboxItem, answer: string, selectedOption?: string) => Promise<void> | void
  onResolveDecision: (item: IcebergInboxItem, status: "ACCEPTED" | "REJECTED", rationale?: string) => Promise<void> | void
  onResolveConflict?: (
    conflict: AsyncSyncConflictItem,
    resolution: SyncConflictResolution,
    options?: ConflictResolutionOptions,
  ) => Promise<SyncConflictResolutionResult | void> | SyncConflictResolutionResult | void
  onSteerItem?: (item: IcebergInboxItem, instructions: string) => Promise<void> | void
  onCancelItem?: (item: IcebergInboxItem) => Promise<void> | void
  onOpenControlPlane?: () => void
  onOpenReviewDrawer?: (item: IcebergInboxItem) => void
  controlReceipts?: ReadonlyArray<CenterControlReceipt>
  daemonClient?: HttpTransport | null
  fencedDraftClient?: FencedDraftClient
  residentCeoPolicy?: ResidentCeoPolicyMode
  onApproveProposal?: (proposal: ResidentCeoProposal, input: { targetNodeId?: string; agentId?: string }) => Promise<void> | void
  onRejectProposal?: (proposal: ResidentCeoProposal, reason: string) => Promise<void> | void
  onAutoTrustSender?: (proposal: ResidentCeoProposal) => Promise<void> | void
  onFencedDiscarded?: (taskId: string) => void
}

const CAT_META: Record<IcebergInboxCategory, readonly ["emerald" | "amber" | "blue" | "rose", typeof ShieldCheck, string]> = {
  approval: ["emerald", ShieldCheck, "iceberg.catApproval"],
  escalation: ["amber", HelpCircle, "iceberg.catEscalation"],
  decision: ["blue", Scale, "iceberg.catDecision"],
  exception: ["rose", AlertTriangle, "iceberg.catException"],
}
const FOOT_BAR = "mt-2.5 flex flex-wrap items-center gap-1.5 border-t border-[var(--ai4j-border-subtle)] pt-2.5"
const FOOT_STACK = "mt-2.5 flex flex-col gap-2 border-t border-[var(--ai4j-border-subtle)] pt-2.5"

export function AsyncDecisionList(p: AsyncDecisionListProps) {
  const { items, syncConflicts = [], activeWorkspacePath, hasRemoteCenter = false, defaultScope = "workspace", loading = false, onRefresh, onSelectWorkspace, onJumpToSession, onInspectTask, onApproveItem, onRejectItem, onAnswerEscalation, onResolveDecision, onResolveConflict, onSteerItem, onCancelItem, onOpenControlPlane, onOpenReviewDrawer, controlReceipts = [], daemonClient, fencedDraftClient, residentCeoPolicy, onApproveProposal, onRejectProposal, onAutoTrustSender, onFencedDiscarded } = p
  const { t } = useTranslation()
  const inWs = (wsPath?: string | null) => !wsPath || matchesWorkspacePath(wsPath, activeWorkspacePath)
  const conflictIds = useMemo(() => new Set(syncConflicts.map((c) => c.id)), [syncConflicts])
  const dedupedItems = useMemo(() => items.filter((it) => !conflictIds.has(it.id)), [items, conflictIds])
  const workspaceItems = useMemo(() => dedupedItems.filter((it) => inWs(it.workspacePath)), [dedupedItems, activeWorkspacePath])
  const workspaceConflicts = useMemo(() => syncConflicts.filter((c) => inWs(c.workspacePath)), [syncConflicts, activeWorkspacePath])
  const wsTotal = workspaceItems.length + workspaceConflicts.length
  const allTotal = dedupedItems.length + syncConflicts.length
  const userPickedScopeRef = useRef(false)
  const [scope, setScope] = useState<AsyncDecisionScope>(() => (defaultScope === "all" || (wsTotal === 0 && allTotal > 0) ? "all" : defaultScope))
  const [busyId, setBusyId] = useState<string | null>(null)
  const [errors, setErrors] = useState<Record<string, string>>({})
  const [conflictStates, setConflictStates] = useState<Record<string, SyncConflictState>>({})
  const [drafts, setDrafts] = useState<Record<string, { text?: string; option?: string }>>({})

  useEffect(() => {
    if (defaultScope === "all") userPickedScopeRef.current = false
    if (defaultScope === "all" || (!userPickedScopeRef.current && wsTotal === 0 && allTotal > 0)) setScope("all")
  }, [defaultScope, wsTotal, allTotal])

  const visibleItems = scope === "workspace" ? workspaceItems : dedupedItems
  const visibleConflicts = scope === "workspace" ? workspaceConflicts : syncConflicts
  const showSyncSurface = Boolean(hasRemoteCenter || visibleConflicts.length > 0 || visibleItems.some((it) => it.source === "center" || isSyncConflictInboxItem(it)))
  const patchDraft = (id: string, patch: { text?: string; option?: string }) => setDrafts((prev) => ({ ...prev, [id]: { ...prev[id], ...patch } }))
  const pickScope = (next: AsyncDecisionScope) => {
    userPickedScopeRef.current = true
    setScope(next)
  }

  const runAction = async (id: string, fn: () => Promise<void> | void) => {
    setBusyId(id)
    setErrors((prev) => ({ ...prev, [id]: "" }))
    try {
      await fn()
    } catch (err) {
      setErrors((prev) => ({ ...prev, [id]: err instanceof Error ? err.message : String(err) }))
    } finally {
      setBusyId(null)
    }
  }

  const runConflictAction = async (
    conflict: AsyncSyncConflictItem,
    resolution: SyncConflictResolution,
    options?: ConflictResolutionOptions,
  ) => {
    if (!onResolveConflict) return
    setBusyId(conflict.id)
    setErrors((prev) => ({ ...prev, [conflict.id]: "" }))
    try {
      const result = await onResolveConflict(conflict, resolution, options)
      if (result && typeof result === "object") {
        if (result.status === "accepted_syncing") {
          setConflictStates((prev) => ({ ...prev, [conflict.id]: "accepted_syncing" }))
        } else if (!result.handled || result.status === "failed") {
          setConflictStates((prev) => ({ ...prev, [conflict.id]: "failed" }))
          setErrors((prev) => ({ ...prev, [conflict.id]: result.error || t("overviewPanel.conflictResolutionGenericError") }))
        } else {
          setConflictStates((prev) => ({ ...prev, [conflict.id]: "resolved" }))
        }
      }
    } catch (err) {
      setConflictStates((prev) => ({ ...prev, [conflict.id]: "failed" }))
      setErrors((prev) => ({ ...prev, [conflict.id]: err instanceof Error ? err.message : String(err) }))
    } finally {
      setBusyId(null)
    }
  }

  const answerEscalation = (item: IcebergInboxItem, answer: string, opt?: string) =>
    runAction(item.id, async () => {
      await onAnswerEscalation(item, answer, opt)
      patchDraft(item.id, { text: "" })
    })

  const draftInput = (id: string, placeholder: string) => (
    <Input value={drafts[id]?.text ?? ""} onChange={(e) => patchDraft(id, { text: e.target.value })} placeholder={placeholder} className="h-7 min-w-[120px] flex-1 text-[13px]" />
  )
  const cpBtn = (variant: "ghost" | "outline", testId?: string) =>
    onOpenControlPlane ? <Button size="sm" variant={variant} data-testid={testId} onClick={onOpenControlPlane}><Globe className="size-3" />{t("iceberg.openControlPlane")}</Button> : null
  const errBox = (id: string) =>
    errors[id] ? <div role="alert" className="mt-2 rounded-lg border border-[var(--ai4j-danger-border)] bg-[var(--ai4j-danger-soft)] px-2.5 py-1.5 text-[13px] text-[var(--ai4j-danger)]">{errors[id]}</div> : null
  const navActions = (id: string, sessionId: string | null | undefined, wsPath: string | null | undefined, taskId: string | null | undefined, source: "local" | "center", inspectTestId?: string, extra?: ReactNode) => (
    <div className="flex items-center gap-1">
      {sessionId && onJumpToSession && <Button size="sm" variant="outline" data-testid={`decision-jump-session-${id}`} onClick={() => void onJumpToSession(sessionId, wsPath)}><MessageSquare className="size-3" />{t("overviewPanel.jumpToSession")}</Button>}
      {extra}
      {taskId && onInspectTask && <Button size="sm" variant="outline" data-testid={inspectTestId} onClick={() => onInspectTask({ taskId, workspacePath: wsPath ?? null, source })}><Eye className="size-3" />{t("iceberg.openInspect")}</Button>}
    </div>
  )

  const renderConflictCard = (c: AsyncSyncConflictItem, source: "local" | "center" = "center") => (
    <SyncConflictCard
      key={c.id}
      conflict={c}
      busy={busyId === c.id}
      syncState={conflictStates[c.id] ?? c.syncState}
      error={errors[c.id] || c.error}
      canResolve={Boolean(onResolveConflict)}
      navSlot={navActions(c.id, c.primarySessionId, c.workspacePath, c.taskId, source, `conflict-inspect-${c.id}`, cpBtn("ghost", `conflict-control-plane-${c.id}`))}
      transport={daemonClient}
      fencedDraftClient={fencedDraftClient}
      onFencedDiscarded={onFencedDiscarded}
      onResolve={runConflictAction}
    />
  )

  return (
    <div data-testid="async-decision-list" className="flex h-full min-h-0 flex-1 flex-col bg-[var(--ai4j-surface-0)] text-[var(--ai4j-text-primary)]">
      <div className="flex shrink-0 flex-wrap items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] px-3 py-2">
        <div className="inline-flex items-center gap-1 rounded-lg bg-[var(--ai4j-surface-2)] p-0.5">
          {([["workspace", t("overviewPanel.scopeWorkspace"), wsTotal, "decisions-scope-workspace"], ["all", t("overviewPanel.scopeAll"), allTotal, "decisions-scope-all"]] as const).map(([key, label, count, testId]) => (
            <button key={key} type="button" data-testid={testId} onClick={() => pickScope(key)} className={cn("inline-flex cursor-pointer items-center gap-1 rounded-md px-2 py-1 text-[13px] transition-colors", scope === key ? "bg-[var(--ai4j-surface-elevated)] font-medium text-[var(--ai4j-text-primary)] shadow-2xs" : "text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)]")}>
              <span>{label}</span>
              <span className="font-mono tabular-nums text-[var(--ai4j-text-muted)]">{count}</span>
            </button>
          ))}
        </div>
        {onRefresh && <Button size="icon-sm" variant="ghost" disabled={loading} onClick={() => void onRefresh()} aria-label={t("common.refresh")}><RefreshCw className={cn("size-3.5", loading && "animate-spin")} /></Button>}
      </div>
      <div className="flex min-h-0 flex-1 flex-col gap-2.5 overflow-x-hidden overflow-y-auto p-3">
        {showSyncSurface && visibleConflicts.length > 0 && (
          <section data-testid="sync-conflict-section" className="flex flex-col gap-2.5">
            {visibleConflicts.map((c) => renderConflictCard(c, "center"))}
          </section>
        )}
        {visibleItems.length === 0 && visibleConflicts.length === 0 ? (
          <div className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-5 py-10 text-center">
            <CheckCircle2 className="mx-auto size-5 text-[var(--ai4j-success)]" />
            <div className="mt-2.5 text-[14px] font-semibold">{t("overviewPanel.emptyDecisionsTitle")}</div>
          </div>
        ) : visibleItems.map((item) => {
          if (showSyncSurface && isSyncConflictInboxItem(item)) {
            return renderConflictCard(inboxItemToSyncConflict(item), item.source)
          }
          if (item.proposal && item.code === RESIDENT_CEO_PROPOSAL_CODE) {
            const proposal = item.proposal
            const isBusy = busyId === item.id
            return (
              <ProposalApprovalCard
                key={item.id}
                proposal={proposal}
                policy={residentCeoPolicy}
                busy={isBusy}
                error={errors[item.id] || null}
                onApprove={(input) => runAction(item.id, () => (onApproveProposal ? onApproveProposal(proposal, input) : Promise.reject(new Error("Resident CEO proposal dispatch is unavailable"))) )}
                onReject={(reason) => runAction(item.id, () => (onRejectProposal ? onRejectProposal(proposal, reason) : Promise.reject(new Error("Resident CEO proposal rejection is unavailable"))) )}
                onAutoTrustSender={onAutoTrustSender ? () => runAction(item.id, () => onAutoTrustSender(proposal)) : undefined}
              />
            )
          }
          const [variant, Icon, catKey] = CAT_META[item.category]
          const isBusy = busyId === item.id
          const draftText = (drafts[item.id]?.text || "").trim()
          const chosenOpt = drafts[item.id]?.option ?? item.recommendedOption ?? ""
          const isOtherWs = Boolean(item.workspacePath && activeWorkspacePath && !matchesWorkspacePath(item.workspacePath, activeWorkspacePath))
          const relTime = formatRelativeTime(item.updatedAtEpochMs || item.createdAtEpochMs)
          return (
            <article key={item.id} data-testid={`decision-item-${item.id}`} className="min-w-0 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-3">
              <div className="flex flex-wrap items-center justify-between gap-1.5">
                <div className="flex flex-wrap items-center gap-1.5">
                  <Badge variant={variant}><Icon className="size-3" />{t(catKey)}</Badge>
                  {item.source === "center" && showSyncSurface
                    ? <Badge variant="outline" data-testid="decision-remote-badge"><Globe className="size-3" />{item.workspaceName}</Badge>
                    : <Badge variant="outline"><FolderGit2 className="size-3" /><span className="max-w-[140px] truncate">{item.workspaceName}</span></Badge>}
                  {relTime && <span className="text-xs text-[var(--ai4j-text-dim)]">{relTime}</span>}
                </div>
                {navActions(item.id, item.primarySessionId, item.workspacePath, item.taskId, item.source, undefined, <>
                  {item.source === "center" && onOpenReviewDrawer && (item.submissionId || item.taskId) && (
                    <Button size="sm" variant="outline" data-testid={`decision-review-${item.id}`} onClick={() => onOpenReviewDrawer(item)}><ShieldCheck className="size-3" />{t("transparentHub.needsYou.openReview")}</Button>
                  )}
                  {isOtherWs && item.workspacePath && onSelectWorkspace && <Button size="sm" variant="ghost" onClick={() => void onSelectWorkspace(item.workspacePath!)}><ArrowUpRight className="size-3" /></Button>}
                </>)}
              </div>
              <h3 className="mt-2 text-[14px] font-semibold leading-snug">{item.title}</h3>
              {(item.summary || item.completionClaim) && <p className="mt-1 text-[13px] leading-relaxed text-[var(--ai4j-text-secondary)]">{item.summary || item.completionClaim}</p>}
              {item.category === "approval" && (
                <div className={FOOT_BAR}>
                  {draftInput(item.id, t("iceberg.rejectPlaceholder"))}
                  <Button size="sm" variant="primary" data-testid={`decision-adopt-${item.id}`} disabled={isBusy || !item.submissionId} onClick={() => void runAction(item.id, () => onApproveItem(item, draftText || undefined))}>{isBusy ? <Loader2 className="size-3 animate-spin" /> : <ShieldCheck className="size-3" />}{t("iceberg.approveAndSign")}</Button>
                  <Button size="sm" variant="outline" data-testid={`decision-reject-${item.id}`} disabled={isBusy} onClick={() => void runAction(item.id, () => onRejectItem(item, draftText || t("iceberg.rejectRework")))}><XCircle className="size-3" />{t("iceberg.rejectRework")}</Button>
                </div>
              )}
              {item.category === "escalation" && (
                <div className={FOOT_STACK}>
                  {item.options && item.options.length > 0 && (
                    <div className="flex flex-wrap gap-1.5">
                      {item.options.map((opt) => (
                        <button key={opt} type="button" onClick={() => patchDraft(item.id, { option: opt })} className={cn("inline-flex cursor-pointer items-center gap-1 rounded-md border px-2 py-0.5 text-[13px] transition-colors", chosenOpt === opt ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent-text)]" : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-secondary)]")}>
                          {item.recommendedOption === opt && <Check className="size-3 text-[var(--ai4j-accent-text)]" />}
                          <span>{opt}</span>
                        </button>
                      ))}
                    </div>
                  )}
                  <div className="flex flex-wrap items-center gap-1.5">
                    {draftInput(item.id, t("iceberg.escalationPlaceholder"))}
                    <Button size="sm" variant="primary" data-testid={`decision-adopt-${item.id}`} disabled={isBusy || !(draftText || chosenOpt)} onClick={() => void answerEscalation(item, draftText || chosenOpt, chosenOpt || undefined)}>{isBusy ? <Loader2 className="size-3 animate-spin" /> : <Send className="size-3" />}{t("iceberg.answerEscalation")}</Button>
                  </div>
                </div>
              )}
              {item.category === "decision" && (
                <div className={FOOT_BAR}>
                  {item.source === "center" ? cpBtn("outline") : <>
                    {draftInput(item.id, item.chosenOption || item.rationale || t("iceberg.escalationPlaceholder"))}
                    <Button size="sm" variant="primary" data-testid={`decision-adopt-${item.id}`} disabled={isBusy} onClick={() => void runAction(item.id, () => onResolveDecision(item, "ACCEPTED", draftText || undefined))}>{t("iceberg.acceptDecision")}</Button>
                    <Button size="sm" variant="destructive" data-testid={`decision-reject-${item.id}`} disabled={isBusy} onClick={() => void runAction(item.id, () => onResolveDecision(item, "REJECTED", draftText || undefined))}>{t("iceberg.rejectDecision")}</Button>
                  </>}
                </div>
              )}
              {item.category === "exception" && (
                <div className={FOOT_STACK}>
                  {(item.blockedReason || item.error) && <div className="rounded-lg border border-[var(--ai4j-danger-border)] bg-[var(--ai4j-danger-soft)] px-2.5 py-1.5 text-[13px] text-[var(--ai4j-danger)]">{item.blockedReason || item.error}</div>}
                  <div className="flex flex-wrap items-center gap-1.5">
                    {onSteerItem && item.executionId && <><Input data-testid={`decision-steer-input-${item.id}`} value={drafts[item.id]?.text ?? ""} onChange={(e) => patchDraft(item.id, { text: e.target.value })} placeholder={t("iceberg.steerPlaceholder")} className="h-7 min-w-[120px] flex-1 text-[13px]" /><Button size="sm" variant="outline" data-testid={`decision-steer-send-${item.id}`} disabled={isBusy || !draftText} onClick={() => void runAction(item.id, () => onSteerItem(item, draftText))}>{t("iceberg.steerSend")}</Button></>}
                    {item.source === "center"
                      ? <>{onCancelItem && item.executionId && <Button size="sm" variant="destructive" data-testid={`decision-cancel-${item.id}`} disabled={isBusy} onClick={() => void runAction(item.id, () => onCancelItem(item))}><Square className="size-3" />{t("iceberg.cancelWorker")}</Button>}{cpBtn("outline")}</>
                      : onCancelItem && (item.executionId || item.taskId) ? <Button size="sm" variant="destructive" disabled={isBusy} onClick={() => void runAction(item.id, () => onCancelItem(item))}><Square className="size-3" />{t("iceberg.cancelWorker")}</Button> : null}
                  </div>
                </div>
              )}
              <ControlReceiptList receipts={receiptsForExecution(controlReceipts, item.executionId)} testIdPrefix={`decision-receipt-${item.id}`} compact className="mt-2" />
              {errBox(item.id)}
            </article>
          )
        })}
      </div>
    </div>
  )
}

import {
  AlertTriangle, ArrowUpRight, CheckCircle2, Eye, FolderGit2, GitBranch,
  Globe, HelpCircle, Loader2, MessageSquare, RefreshCw, Scale, Send, ShieldCheck, Sparkles, Square, XCircle,
} from "lucide-react"
import { useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { cn, formatRelativeTime } from "@/lib/utils"
import { isSyncConflictInboxItem, matchesWorkspacePath, type AsyncSyncConflictItem, type SyncConflictResolution } from "@/lib/workbenchOverview"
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
  onResolveConflict?: (conflict: AsyncSyncConflictItem, resolution: SyncConflictResolution) => Promise<void> | void
  onSteerItem?: (item: IcebergInboxItem, instructions: string) => Promise<void> | void
  onCancelItem?: (item: IcebergInboxItem) => Promise<void> | void
  onOpenControlPlane?: () => void
}

const CAT_META: Record<IcebergInboxCategory, { variant: "emerald" | "amber" | "blue" | "rose"; icon: typeof ShieldCheck }> = {
  approval: { variant: "emerald", icon: ShieldCheck },
  escalation: { variant: "amber", icon: HelpCircle },
  decision: { variant: "blue", icon: Scale },
  exception: { variant: "rose", icon: AlertTriangle },
}

export function AsyncDecisionList(props: AsyncDecisionListProps) {
  const {
    items, syncConflicts = [], activeWorkspacePath, hasRemoteCenter = false, defaultScope = "workspace",
    loading = false, onRefresh, onSelectWorkspace, onJumpToSession, onInspectTask, onApproveItem, onRejectItem,
    onAnswerEscalation, onResolveDecision, onResolveConflict, onSteerItem, onCancelItem, onOpenControlPlane,
  } = props
  const { t } = useTranslation()
  const inCurrentWs = (wsPath?: string | null) => !wsPath || matchesWorkspacePath(wsPath, activeWorkspacePath)
  const workspaceItems = useMemo(() => items.filter((it) => inCurrentWs(it.workspacePath)), [items, activeWorkspacePath])
  const workspaceConflicts = useMemo(() => syncConflicts.filter((c) => inCurrentWs(c.workspacePath)), [syncConflicts, activeWorkspacePath])
  const wsTotal = workspaceItems.length + workspaceConflicts.length
  const allTotal = items.length + syncConflicts.length

  const userPickedScopeRef = useRef(false)
  const [scope, setScope] = useState<AsyncDecisionScope>(() =>
    defaultScope === "all" || (wsTotal === 0 && allTotal > 0) ? "all" : defaultScope,
  )
  useEffect(() => {
    if (defaultScope === "all") { userPickedScopeRef.current = false; setScope("all"); return }
    if (!userPickedScopeRef.current && wsTotal === 0 && allTotal > 0) setScope("all")
  }, [defaultScope, wsTotal, allTotal])

  const [busyId, setBusyId] = useState<string | null>(null)
  const [errors, setErrors] = useState<Record<string, string>>({})
  const [drafts, setDrafts] = useState<Record<string, { text?: string; option?: string }>>({})

  const visibleItems = scope === "workspace" ? workspaceItems : items
  const visibleConflicts = scope === "workspace" ? workspaceConflicts : syncConflicts
  const showSyncSurface = Boolean(
    hasRemoteCenter || visibleConflicts.length > 0 || visibleItems.some((it) => it.source === "center" || isSyncConflictInboxItem(it)),
  )

  const patchDraft = (id: string, patch: { text?: string; option?: string }) =>
    setDrafts((p) => ({ ...p, [id]: { ...p[id], ...patch } }))

  const runAction = async (id: string, fn: () => Promise<void> | void) => {
    setBusyId(id); setErrors((p) => ({ ...p, [id]: "" }))
    try { await fn() } catch (err) { setErrors((p) => ({ ...p, [id]: err instanceof Error ? err.message : String(err) })) } finally { setBusyId(null) }
  }

  const catLabel = (cat: IcebergInboxCategory) =>
    t(cat === "approval" ? "iceberg.catApproval" : cat === "escalation" ? "iceberg.catEscalation" : cat === "decision" ? "iceberg.catDecision" : "iceberg.catException")

  const renderConflictCard = (c: AsyncSyncConflictItem, source: "local" | "center" = "center") => {
    const isBusy = busyId === c.id
    const canResolve = Boolean(onResolveConflict)
    return (
      <article key={c.id} data-testid={`sync-conflict-${c.id}`} className="rounded-xl border border-rose-500/35 bg-[var(--ai4j-surface-elevated)] p-3">
        <div className="flex flex-wrap items-center justify-between gap-1.5">
          <div className="flex flex-wrap items-center gap-1.5">
            <Badge variant="rose"><GitBranch className="h-3 w-3" />{c.code || "EPOCH_FENCED"}</Badge>
            <Badge variant="outline">{t("overviewPanel.syncConflictBadge")}</Badge>
            {c.centerName && <Badge variant="outline" data-testid="decision-remote-badge"><Globe className="h-3 w-3" />{c.centerName}</Badge>}
          </div>
          <div className="flex items-center gap-1">
            {c.primarySessionId && onJumpToSession && <Button size="sm" variant="outline" data-testid={`decision-jump-session-${c.id}`} onClick={() => void onJumpToSession(c.primarySessionId!, c.workspacePath)}><MessageSquare className="h-3 w-3" />{t("overviewPanel.jumpToSession")}</Button>}
            {c.taskId && onInspectTask && <Button size="sm" variant="outline" data-testid={`conflict-inspect-${c.id}`} onClick={() => onInspectTask({ taskId: c.taskId!, workspacePath: c.workspacePath ?? null, source })}><Eye className="h-3 w-3" />{t("iceberg.openInspect")}</Button>}
            {onOpenControlPlane && <Button size="sm" variant="ghost" data-testid={`conflict-control-plane-${c.id}`} onClick={onOpenControlPlane}><Globe className="h-3 w-3" />{t("iceberg.openControlPlane")}</Button>}
          </div>
        </div>
        <h3 className="mt-2 text-[13px] font-semibold text-[var(--ai4j-text-primary)]">{c.title}</h3>
        <p className="mt-1 text-[11.5px] leading-relaxed text-[var(--ai4j-text-muted)]">{c.summary || t("overviewPanel.conflictEpochHint")}</p>
        {(c.localBranch || c.remoteBranch) && (
          <div className="mt-1.5 flex flex-wrap gap-1.5 font-mono text-[10.5px] text-[var(--ai4j-text-dim)]">
            {c.localBranch && <span>{t("overviewPanel.localBranchLabel")}: {c.localBranch}</span>}
            {c.remoteBranch && <span>{t("overviewPanel.remoteBranchLabel")}: {c.remoteBranch}</span>}
          </div>
        )}
        <div className="mt-2.5 flex flex-wrap items-center gap-1.5 border-t border-[var(--ai4j-border-subtle)] pt-2.5">
          <Button size="sm" variant="primary" data-testid={`conflict-adopt-remote-${c.id}`} disabled={isBusy || !canResolve} onClick={() => void runAction(c.id, () => onResolveConflict?.(c, "adopt-remote"))}>{isBusy && <Loader2 className="h-3 w-3 animate-spin" />}{t("overviewPanel.conflictAdoptRemote")}</Button>
          <Button size="sm" variant="outline" data-testid={`conflict-keep-local-${c.id}`} disabled={isBusy || !canResolve} onClick={() => void runAction(c.id, () => onResolveConflict?.(c, "keep-local"))}>{t("overviewPanel.conflictKeepLocal")}</Button>
          <Button size="sm" variant="outline" data-testid={`conflict-branch-resolve-${c.id}`} disabled={isBusy || !canResolve} onClick={() => void runAction(c.id, () => onResolveConflict?.(c, "branch-resolve"))}><GitBranch className="h-3 w-3" />{t("overviewPanel.conflictBranchResolve")}</Button>
        </div>
        {errors[c.id] && <div className="mt-2 rounded-lg border border-rose-500/30 bg-rose-500/10 px-2.5 py-1 text-[11px] text-rose-600 dark:text-rose-300">{errors[c.id]}</div>}
      </article>
    )
  }

  return (
    <div data-testid="async-decision-list" className="flex h-full min-h-0 flex-1 flex-col bg-[var(--ai4j-surface-0)] text-[var(--ai4j-text-primary)]">
      <div className="flex shrink-0 flex-wrap items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] px-3 py-2">
        <div className="inline-flex items-center gap-1 rounded-lg bg-[var(--ai4j-surface-2)] p-0.5">
          {([
            ["workspace", t("overviewPanel.scopeWorkspace"), wsTotal, "decisions-scope-workspace"],
            ["all", t("overviewPanel.scopeAll"), allTotal, "decisions-scope-all"],
          ] as const).map(([key, label, count, testId]) => (
            <button key={key} type="button" data-testid={testId} onClick={() => { userPickedScopeRef.current = true; setScope(key) }} className={cn("inline-flex cursor-pointer items-center gap-1 rounded-md px-2 py-1 text-[11.5px] transition-colors", scope === key ? "bg-[var(--ai4j-surface-elevated)] font-medium text-[var(--ai4j-text-primary)] shadow-2xs" : "text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)]")}>
              <span>{label}</span><span className="font-mono text-[10.5px] tabular-nums opacity-75">{count}</span>
            </button>
          ))}
        </div>
        {onRefresh && <Button size="icon-sm" variant="ghost" disabled={loading} onClick={() => void onRefresh()} aria-label={t("common.refresh")}><RefreshCw className={cn("h-3.5 w-3.5", loading && "animate-spin")} /></Button>}
      </div>

      <div className="min-h-0 flex-1 space-y-2.5 overflow-y-auto p-3">
        {showSyncSurface && visibleConflicts.length > 0 && (
          <section data-testid="sync-conflict-section" className="space-y-2">{visibleConflicts.map((c) => renderConflictCard(c, "center"))}</section>
        )}

        {visibleItems.length === 0 && visibleConflicts.length === 0 ? (
          <div className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-5 py-10 text-center">
            <CheckCircle2 className="mx-auto h-5 w-5 text-emerald-500" />
            <div className="mt-2.5 text-[13px] font-semibold">{t("overviewPanel.emptyDecisionsTitle")}</div>
            <p className="mt-1 text-[11.5px] text-[var(--ai4j-text-muted)]">{t("overviewPanel.emptyDecisionsDesc")}</p>
          </div>
        ) : (
          visibleItems.map((item) => {
            if (showSyncSurface && isSyncConflictInboxItem(item)) {
              return renderConflictCard({
                id: item.id, code: "EPOCH_FENCED", title: item.title, summary: item.blockedReason || item.error || item.summary,
                workspacePath: item.workspacePath, workspaceName: item.workspaceName, taskId: item.taskId,
                primarySessionId: item.primarySessionId, centerName: item.centerName, occurredAtEpochMs: item.updatedAtEpochMs,
              }, item.source)
            }
            const { variant, icon: Icon } = CAT_META[item.category]
            const isBusy = busyId === item.id
            const draft = drafts[item.id] ?? {}
            const chosenOpt = draft.option ?? item.recommendedOption ?? ""
            const isOtherWs = Boolean(item.workspacePath && activeWorkspacePath && !matchesWorkspacePath(item.workspacePath, activeWorkspacePath))
            const relTime = formatRelativeTime(item.updatedAtEpochMs || item.createdAtEpochMs)

            return (
              <article key={item.id} data-testid={`decision-item-${item.id}`} className="rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-3">
                <div className="flex flex-wrap items-center justify-between gap-1.5">
                  <div className="flex flex-wrap items-center gap-1.5">
                    <Badge variant={variant}><Icon className="h-3 w-3" />{catLabel(item.category)}</Badge>
                    {item.source === "center" && showSyncSurface
                      ? <Badge variant="outline" data-testid="decision-remote-badge"><Globe className="h-3 w-3" />{item.workspaceName}</Badge>
                      : <Badge variant="outline"><FolderGit2 className="h-3 w-3" /><span className="max-w-[140px] truncate">{item.workspaceName}</span></Badge>}
                    {relTime && <span className="text-[10.5px] text-[var(--ai4j-text-dim)]">{relTime}</span>}
                  </div>
                  <div className="flex items-center gap-1">
                    {item.primarySessionId && onJumpToSession && <Button size="sm" variant="outline" data-testid={`decision-jump-session-${item.id}`} onClick={() => void onJumpToSession(item.primarySessionId!, item.workspacePath)}><MessageSquare className="h-3 w-3" />{t("overviewPanel.jumpToSession")}</Button>}
                    {isOtherWs && item.workspacePath && onSelectWorkspace && <Button size="sm" variant="ghost" onClick={() => void onSelectWorkspace(item.workspacePath!)}><ArrowUpRight className="h-3 w-3" /></Button>}
                    {item.taskId && onInspectTask && <Button size="sm" variant="outline" onClick={() => onInspectTask({ taskId: item.taskId!, workspacePath: item.workspacePath ?? null, source: item.source })}><Eye className="h-3 w-3" />{t("iceberg.openInspect")}</Button>}
                  </div>
                </div>
                <h3 className="mt-2 text-[13px] font-semibold leading-snug">{item.title}</h3>
                {(item.summary || item.completionClaim) && <p className="mt-1 text-[11.5px] leading-relaxed text-[var(--ai4j-text-secondary)]">{item.summary || item.completionClaim}</p>}

                {item.category === "approval" && (
                  <div className="mt-2.5 flex flex-wrap items-center gap-1.5 border-t border-[var(--ai4j-border-subtle)] pt-2.5">
                    <Input value={draft.text ?? ""} onChange={(e) => patchDraft(item.id, { text: e.target.value })} placeholder={t("iceberg.rejectPlaceholder")} className="h-7 min-w-[140px] flex-1 text-[11.5px]" />
                    <Button size="sm" variant="primary" data-testid={`decision-adopt-${item.id}`} disabled={isBusy || !item.submissionId} onClick={() => void runAction(item.id, () => onApproveItem(item, (draft.text || "").trim() || undefined))}>{isBusy ? <Loader2 className="h-3 w-3 animate-spin" /> : <ShieldCheck className="h-3 w-3" />}{t("iceberg.approveAndSign")}</Button>
                    <Button size="sm" variant="outline" data-testid={`decision-reject-${item.id}`} disabled={isBusy} onClick={() => void runAction(item.id, () => onRejectItem(item, (draft.text || "").trim() || t("iceberg.rejectRework")))}><XCircle className="h-3 w-3" />{t("iceberg.rejectRework")}</Button>
                  </div>
                )}

                {item.category === "escalation" && (
                  <div className="mt-2.5 space-y-2 border-t border-[var(--ai4j-border-subtle)] pt-2.5">
                    {item.options && item.options.length > 0 && (
                      <div className="flex flex-wrap gap-1">
                        {item.options.map((opt) => (
                          <button key={opt} type="button" onClick={() => patchDraft(item.id, { option: opt })} className={cn("inline-flex cursor-pointer items-center gap-1 rounded-md border px-2 py-0.5 text-[11px] transition-colors", chosenOpt === opt ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]" : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-secondary)]")}>
                            {item.recommendedOption === opt && <Sparkles className="h-3 w-3 text-amber-500" />}<span>{opt}</span>
                          </button>
                        ))}
                      </div>
                    )}
                    <div className="flex items-center gap-1.5">
                      <Input value={draft.text ?? ""} onChange={(e) => patchDraft(item.id, { text: e.target.value })} placeholder={t("iceberg.escalationPlaceholder")} className="h-7 flex-1 text-[11.5px]" />
                      <Button size="sm" variant="primary" data-testid={`decision-adopt-${item.id}`} disabled={isBusy || !((draft.text || "").trim() || chosenOpt)} onClick={() => void runAction(item.id, async () => { await onAnswerEscalation(item, (draft.text || "").trim() || chosenOpt, chosenOpt || undefined); patchDraft(item.id, { text: "" }) })}>{isBusy ? <Loader2 className="h-3 w-3 animate-spin" /> : <Send className="h-3 w-3" />}{t("iceberg.answerEscalation")}</Button>
                    </div>
                  </div>
                )}

                {item.category === "decision" && (
                  <div className="mt-2.5 flex flex-wrap items-center gap-1.5 border-t border-[var(--ai4j-border-subtle)] pt-2.5">
                    {item.source === "center" ? (
                      onOpenControlPlane && <Button size="sm" variant="outline" onClick={onOpenControlPlane}><Globe className="h-3 w-3" />{t("iceberg.openControlPlane")}</Button>
                    ) : (
                      <>
                        <Input value={draft.text ?? ""} onChange={(e) => patchDraft(item.id, { text: e.target.value })} placeholder={item.chosenOption || item.rationale || t("iceberg.escalationPlaceholder")} className="h-7 min-w-[140px] flex-1 text-[11.5px]" />
                        <Button size="sm" variant="primary" data-testid={`decision-adopt-${item.id}`} disabled={isBusy} onClick={() => void runAction(item.id, () => onResolveDecision(item, "ACCEPTED", (draft.text || "").trim() || undefined))}>{t("iceberg.acceptDecision")}</Button>
                        <Button size="sm" variant="destructive" data-testid={`decision-reject-${item.id}`} disabled={isBusy} onClick={() => void runAction(item.id, () => onResolveDecision(item, "REJECTED", (draft.text || "").trim() || undefined))}>{t("iceberg.rejectDecision")}</Button>
                      </>
                    )}
                  </div>
                )}

                {item.category === "exception" && (
                  <div className="mt-2.5 space-y-2 border-t border-[var(--ai4j-border-subtle)] pt-2.5">
                    {(item.blockedReason || item.error) && <div className="rounded-lg border border-rose-500/25 bg-rose-500/10 px-2.5 py-1.5 text-[11.5px] text-rose-700 dark:text-rose-300">{item.blockedReason || item.error}</div>}
                    <div className="flex flex-wrap items-center gap-1.5">
                      {onSteerItem && item.executionId && (
                        <>
                          <Input value={draft.text ?? ""} onChange={(e) => patchDraft(item.id, { text: e.target.value })} placeholder={t("iceberg.steerPlaceholder")} className="h-7 min-w-[140px] flex-1 text-[11.5px]" />
                          <Button size="sm" variant="outline" disabled={isBusy || !(draft.text || "").trim()} onClick={() => void runAction(item.id, () => onSteerItem(item, (draft.text || "").trim()))}>{t("iceberg.steerSend")}</Button>
                        </>
                      )}
                      {item.source === "center" ? (
                        onOpenControlPlane && <Button size="sm" variant="outline" onClick={onOpenControlPlane}><Globe className="h-3 w-3" />{t("iceberg.openControlPlane")}</Button>
                      ) : onCancelItem && (item.executionId || item.taskId) ? (
                        <Button size="sm" variant="destructive" disabled={isBusy} onClick={() => void runAction(item.id, () => onCancelItem(item))}><Square className="h-3 w-3" />{t("iceberg.cancelWorker")}</Button>
                      ) : null}
                    </div>
                  </div>
                )}
                {errors[item.id] && <div className="mt-2 rounded-lg border border-rose-500/30 bg-rose-500/10 px-2.5 py-1 text-[11px] text-rose-600 dark:text-rose-300">{errors[item.id]}</div>}
              </article>
            )
          })
        )}
      </div>
    </div>
  )
}

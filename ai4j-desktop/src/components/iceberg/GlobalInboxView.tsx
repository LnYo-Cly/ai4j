import {
  AlertTriangle, ArrowUpRight, CheckCircle2, Eye, FileCode2, Fingerprint, FolderGit2,
  GitCommit, Globe, HelpCircle, Loader2, RefreshCw, Scale, Send, ShieldCheck, Sparkles, Square, XCircle,
} from "lucide-react"
import { useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog"
import { Input } from "@/components/ui/input"
import { filterInboxItems } from "@/lib/icebergInbox"
import { cn, formatRelativeTime } from "@/lib/utils"
import type {
  IcebergGlobalInboxResponse, IcebergInboxCategory, IcebergInboxItem, IcebergTaskInspectTarget,
} from "@/types/iceberg"

export interface GlobalInboxViewProps {
  inbox: IcebergGlobalInboxResponse
  loading?: boolean
  activeWorkspacePath: string | null
  onRefresh: () => void | Promise<void>
  onSelectWorkspace: (workspacePath: string) => void | Promise<void>
  onInspectTask: (target: IcebergTaskInspectTarget) => void
  onApproveItem: (item: IcebergInboxItem, rationale?: string) => Promise<void>
  onRejectItem: (item: IcebergInboxItem, reason: string) => Promise<void>
  onAnswerEscalation: (item: IcebergInboxItem, answer: string, selectedOption?: string) => Promise<void>
  onResolveDecision: (item: IcebergInboxItem, status: "ACCEPTED" | "REJECTED", rationale?: string) => Promise<void>
  onSteerItem?: (item: IcebergInboxItem, instructions: string) => Promise<void>
  onCancelItem?: (item: IcebergInboxItem) => Promise<void>
  onOpenControlPlane?: () => void
}

type InboxFilter = "all" | IcebergInboxCategory
interface ItemDraft { text?: string; option?: string; rejectOpen?: boolean }

const CATEGORY_ORDER: readonly InboxFilter[] = ["all", "approval", "escalation", "decision", "exception"]
const CAT_META: Record<IcebergInboxCategory, { variant: "emerald" | "amber" | "blue" | "rose"; icon: typeof ShieldCheck }> = {
  approval: { variant: "emerald", icon: ShieldCheck },
  escalation: { variant: "amber", icon: HelpCircle },
  decision: { variant: "blue", icon: Scale },
  exception: { variant: "rose", icon: AlertTriangle },
}

function verdictVariant(verdict?: string | null): "emerald" | "rose" | "amber" {
  const u = (verdict || "").toUpperCase()
  return u === "APPROVED" || u === "PASS" ? "emerald" : u === "REJECTED" || u === "FAIL" ? "rose" : "amber"
}

export function GlobalInboxView(props: GlobalInboxViewProps) {
  const {
    inbox, loading = false, activeWorkspacePath, onRefresh, onSelectWorkspace, onInspectTask,
    onApproveItem, onRejectItem, onAnswerEscalation, onResolveDecision, onSteerItem, onCancelItem, onOpenControlPlane,
  } = props
  const { t } = useTranslation()
  const [filter, setFilter] = useState<InboxFilter>("all")
  const [busyId, setBusyId] = useState<string | null>(null)
  const [refreshing, setRefreshing] = useState(false)
  const [errors, setErrors] = useState<Record<string, string>>({})
  const [drafts, setDrafts] = useState<Record<string, ItemDraft>>({})
  const [approvalTarget, setApprovalTarget] = useState<IcebergInboxItem | null>(null)
  const [approvalRationale, setApprovalRationale] = useState("")
  const [cancelTarget, setCancelTarget] = useState<IcebergInboxItem | null>(null)

  const filteredItems = useMemo(() => filterInboxItems(inbox.items, filter), [inbox.items, filter])

  const patchDraft = (id: string, patch: Partial<ItemDraft>) =>
    setDrafts((prev) => ({ ...prev, [id]: { ...prev[id], ...patch } }))

  const catLabel = (cat: InboxFilter) =>
    t(
      cat === "all" ? "iceberg.catAll"
        : cat === "approval" ? "iceberg.catApproval"
        : cat === "escalation" ? "iceberg.catEscalation"
        : cat === "decision" ? "iceberg.catDecision"
        : "iceberg.catException",
    )

  const runAction = async (id: string, fn: () => Promise<void>) => {
    setBusyId(id)
    setErrors((p) => ({ ...p, [id]: "" }))
    try {
      await fn()
    } catch (err) {
      setErrors((p) => ({ ...p, [id]: err instanceof Error ? err.message : String(err) }))
    } finally {
      setBusyId(null)
    }
  }

  const handleRefresh = async () => {
    setRefreshing(true)
    try { await onRefresh() } finally { setRefreshing(false) }
  }

  const submitEscalation = (item: IcebergInboxItem, chosenOpt: string) => {
    const reply = (drafts[item.id]?.text || "").trim() || chosenOpt
    if (!reply) return
    void runAction(item.id, async () => {
      await onAnswerEscalation(item, reply, chosenOpt || undefined)
      patchDraft(item.id, { text: "" })
    })
  }

  return (
    <div data-testid="iceberg-global-inbox" className="flex h-full min-h-0 flex-1 flex-col bg-[var(--ai4j-surface-0)] text-[var(--ai4j-text-primary)]">
      <header className="shrink-0 border-b border-[var(--ai4j-border-subtle)] px-6 py-4">
        <div className="mx-auto flex max-w-4xl flex-wrap items-center justify-between gap-3">
          <div className="min-w-0">
            <div className="flex items-center gap-2">
              <h1 className="text-[16px] font-semibold tracking-tight">{t("iceberg.inboxNav")}</h1>
              <Badge variant="outline" className="font-mono text-[10.5px]">
                {t("iceberg.workspacesScanned", { count: inbox.workspacesScanned })}
              </Badge>
            </div>
            <p className="mt-0.5 text-[12px] text-[var(--ai4j-text-muted)]">{t("iceberg.inboxSubtitle")}</p>
          </div>
          <div className="flex items-center gap-2">
            {onOpenControlPlane && (
              <Button size="sm" variant="ghost" data-testid="inbox-open-control-plane" onClick={onOpenControlPlane}>
                <Globe className="h-3.5 w-3.5" />
                {t("iceberg.openControlPlane")}
              </Button>
            )}
            <Button size="sm" variant="outline" disabled={loading || refreshing} onClick={() => void handleRefresh()}>
              <RefreshCw className={cn("h-3.5 w-3.5", (loading || refreshing) && "animate-spin")} />
              {t("common.refresh")}
            </Button>
          </div>
        </div>

        <div className="mx-auto mt-3 flex max-w-4xl flex-wrap items-center gap-1.5">
          {CATEGORY_ORDER.map((cat) => {
            const active = filter === cat
            const count = cat === "all" ? inbox.totalCount : inbox.counts[cat]
            return (
              <button
                key={cat}
                type="button"
                data-testid={`inbox-filter-${cat}`}
                onClick={() => setFilter(cat)}
                className={cn(
                  "inline-flex cursor-pointer items-center gap-1.5 rounded-full border px-3 py-1 text-[12px] font-medium transition-colors",
                  active
                    ? "border-[var(--ai4j-text-primary)] bg-[var(--ai4j-text-primary)] text-[var(--ai4j-surface-0)]"
                    : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-surface-2)]",
                )}
              >
                <span>{catLabel(cat)}</span>
                <span className={cn("font-mono text-[11px]", active ? "opacity-80" : "text-[var(--ai4j-text-dim)]")}>{count}</span>
              </button>
            )
          })}
        </div>
      </header>

      <div className="min-h-0 flex-1 overflow-y-auto px-6 py-5">
        <div className="mx-auto max-w-4xl space-y-3">
          {filteredItems.length === 0 ? (
            <div className="rounded-2xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-8 py-12 text-center">
              <div className="mx-auto flex h-11 w-11 items-center justify-center rounded-2xl bg-emerald-500/10 text-emerald-600 dark:text-emerald-400">
                <CheckCircle2 className="h-5 w-5" />
              </div>
              <h2 className="mt-4 text-[14.5px] font-semibold">{t("iceberg.inboxEmptyTitle")}</h2>
              <p className="mx-auto mt-1.5 max-w-md text-[12.5px] leading-relaxed text-[var(--ai4j-text-muted)]">
                {t("iceberg.inboxEmptyDesc")}
              </p>
            </div>
          ) : (
            filteredItems.map((item) => {
              const { variant, icon: Icon } = CAT_META[item.category]
              const isBusy = busyId === item.id
              const draft = drafts[item.id] ?? {}
              const chosenOpt = draft.option ?? item.recommendedOption ?? ""
              const isOtherWs = Boolean(item.workspacePath && item.workspacePath !== activeWorkspacePath)
              const relTime = formatRelativeTime(item.updatedAtEpochMs || item.createdAtEpochMs)
              const hasMeta = Boolean(
                item.commitSha || item.submissionDigest || item.reviewVerdict ||
                typeof item.evidenceCount === "number" || (item.blockingFindingsCount ?? 0) > 0 || item.diffStat,
              )

              return (
                <article
                  key={item.id}
                  data-testid={`inbox-item-${item.id}`}
                  className={cn(
                    "rounded-2xl border bg-[var(--ai4j-surface-elevated)] p-4 transition-colors",
                    item.category === "exception" ? "border-rose-500/30"
                      : item.category === "escalation" ? "border-amber-500/30"
                      : "border-[var(--ai4j-border-default)]",
                  )}
                >
                  <div className="flex flex-wrap items-center justify-between gap-2">
                    <div className="flex flex-wrap items-center gap-1.5">
                      <Badge variant={variant}><Icon className="h-3 w-3" />{catLabel(item.category)}</Badge>
                      <Badge variant="outline" className="gap-1">
                        {item.source === "center" ? <Globe className="h-3 w-3" /> : <FolderGit2 className="h-3 w-3" />}
                        <span className="max-w-[180px] truncate">{item.workspaceName}</span>
                      </Badge>
                      {item.scopeKey && <Badge variant="default" className="font-mono text-[10.5px]">{item.scopeKey}</Badge>}
                      {relTime && <span className="text-[11px] text-[var(--ai4j-text-dim)]">{relTime}</span>}
                    </div>
                    <div className="flex items-center gap-1.5">
                      {isOtherWs && item.workspacePath && (
                        <Button size="sm" variant="ghost" onClick={() => void onSelectWorkspace(item.workspacePath!)}>
                          <ArrowUpRight className="h-3.5 w-3.5" />{t("iceberg.jumpWorkspace")}
                        </Button>
                      )}
                      {item.taskId && (
                        <Button size="sm" variant="outline" onClick={() => onInspectTask({ taskId: item.taskId!, workspacePath: item.workspacePath ?? null, source: item.source })}>
                          <Eye className="h-3.5 w-3.5" />{t("iceberg.openInspect")}
                        </Button>
                      )}
                    </div>
                  </div>

                  <div className="mt-2.5">
                    <h3 className="text-[14px] font-semibold leading-snug">{item.title}</h3>
                    {(item.summary || item.completionClaim) && (
                      <p className="mt-1 text-[12.5px] leading-relaxed text-[var(--ai4j-text-secondary)]">
                        {item.summary || item.completionClaim}
                      </p>
                    )}
                  </div>

                  {hasMeta && (
                    <div className="mt-2.5 flex flex-wrap items-center gap-1.5">
                      {item.commitSha && <Badge variant="outline" className="font-mono text-[10.5px]"><GitCommit className="h-3 w-3 text-[var(--ai4j-text-muted)]" />{item.commitSha.slice(0, 7)}</Badge>}
                      {item.submissionDigest && <Badge variant="outline" className="font-mono text-[10.5px]"><Fingerprint className="h-3 w-3 text-[var(--ai4j-text-muted)]" />{item.submissionDigest.slice(0, 12)}</Badge>}
                      {item.reviewVerdict && <Badge variant={verdictVariant(item.reviewVerdict)}>{item.reviewVerdict}</Badge>}
                      {typeof item.evidenceCount === "number" && <Badge variant="default">{t("iceberg.evidenceCountLabel")}: {item.evidenceCount}</Badge>}
                      {(item.blockingFindingsCount ?? 0) > 0 && <Badge variant="rose">{t("iceberg.blockingFindings", { count: item.blockingFindingsCount })}</Badge>}
                      {item.diffStat && <Badge variant="outline" className="font-mono text-[10.5px]"><FileCode2 className="h-3 w-3 text-[var(--ai4j-text-muted)]" />{item.diffStat}</Badge>}
                    </div>
                  )}

                  {item.category === "approval" && (
                    <div className="mt-3 space-y-2 border-t border-[var(--ai4j-border-subtle)] pt-3">
                      <div className="flex flex-wrap items-center gap-2">
                        <Button size="sm" variant="primary" disabled={isBusy || !item.submissionId} onClick={() => { setApprovalRationale(""); setApprovalTarget(item) }}>
                          {isBusy ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <ShieldCheck className="h-3.5 w-3.5" />}
                          {t("iceberg.approveAndSign")}
                        </Button>
                        <Button size="sm" variant="outline" disabled={isBusy} onClick={() => patchDraft(item.id, { rejectOpen: !draft.rejectOpen })}>
                          <XCircle className="h-3.5 w-3.5" />{t("iceberg.rejectRework")}
                        </Button>
                        <Badge variant="outline" className="ml-auto text-[10.5px] text-[var(--ai4j-text-muted)]">{t("iceberg.ownerBadge")}</Badge>
                      </div>
                      {draft.rejectOpen && (
                        <div className="flex items-center gap-2">
                          <Input value={draft.text ?? ""} onChange={(e) => patchDraft(item.id, { text: e.target.value })} placeholder={t("iceberg.rejectPlaceholder")} className="h-8 text-[12px]" />
                          <Button
                            size="sm"
                            variant="destructive"
                            disabled={isBusy || !(draft.text || "").trim()}
                            onClick={() => void runAction(item.id, async () => {
                              await onRejectItem(item, (draft.text || "").trim())
                              patchDraft(item.id, { text: "", rejectOpen: false })
                            })}
                          >
                            {t("iceberg.rejectRework")}
                          </Button>
                        </div>
                      )}
                    </div>
                  )}

                  {item.category === "escalation" && (
                    <div className="mt-3 space-y-2 border-t border-[var(--ai4j-border-subtle)] pt-3">
                      {item.options && item.options.length > 0 && (
                        <div className="flex flex-wrap gap-1.5">
                          {item.options.map((opt) => (
                            <button
                              key={opt}
                              type="button"
                              onClick={() => patchDraft(item.id, { option: opt })}
                              className={cn(
                                "inline-flex cursor-pointer items-center gap-1 rounded-lg border px-2.5 py-1 text-[11.5px] transition-colors",
                                chosenOpt === opt
                                  ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]"
                                  : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-surface-2)]",
                              )}
                            >
                              {item.recommendedOption === opt && <Sparkles className="h-3 w-3 text-amber-500" />}
                              <span>{opt}</span>
                            </button>
                          ))}
                        </div>
                      )}
                      <div className="flex items-center gap-2">
                        <Input
                          value={draft.text ?? ""}
                          onChange={(e) => patchDraft(item.id, { text: e.target.value })}
                          onKeyDown={(e) => { if (e.key === "Enter" && !isBusy) { e.preventDefault(); submitEscalation(item, chosenOpt) } }}
                          placeholder={t("iceberg.escalationPlaceholder")}
                          className="h-8 text-[12px]"
                        />
                        <Button size="sm" variant="primary" disabled={isBusy || !((draft.text || "").trim() || chosenOpt)} onClick={() => submitEscalation(item, chosenOpt)}>
                          {isBusy ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Send className="h-3.5 w-3.5" />}
                          {t("iceberg.answerEscalation")}
                        </Button>
                      </div>
                    </div>
                  )}

                  {item.category === "decision" && (
                    <div className="mt-3 flex flex-wrap items-center gap-2 border-t border-[var(--ai4j-border-subtle)] pt-3">
                      {item.source === "center" ? (
                        onOpenControlPlane && (
                          <Button size="sm" variant="outline" onClick={onOpenControlPlane}>
                            <Globe className="h-3.5 w-3.5" />{t("iceberg.openControlPlane")}
                          </Button>
                        )
                      ) : (
                        <>
                          <Input
                            value={draft.text ?? ""}
                            onChange={(e) => patchDraft(item.id, { text: e.target.value })}
                            placeholder={item.chosenOption || item.rationale || t("iceberg.escalationPlaceholder")}
                            className="h-8 min-w-[200px] flex-1 text-[12px]"
                          />
                          <Button size="sm" variant="primary" disabled={isBusy} onClick={() => void runAction(item.id, async () => {
                            await onResolveDecision(item, "ACCEPTED", (draft.text || "").trim() || undefined)
                            patchDraft(item.id, { text: "" })
                          })}>
                            {t("iceberg.acceptDecision")}
                          </Button>
                          <Button size="sm" variant="destructive" disabled={isBusy} onClick={() => void runAction(item.id, async () => {
                            await onResolveDecision(item, "REJECTED", (draft.text || "").trim() || undefined)
                            patchDraft(item.id, { text: "" })
                          })}>
                            {t("iceberg.rejectDecision")}
                          </Button>
                        </>
                      )}
                    </div>
                  )}

                  {item.category === "exception" && (
                    <div className="mt-3 space-y-2 border-t border-[var(--ai4j-border-subtle)] pt-3">
                      {(item.blockedReason || item.error) && (
                        <div className="rounded-xl border border-rose-500/25 bg-rose-500/[0.06] px-3 py-2 text-[12px] text-rose-700 dark:text-rose-300">
                          {item.blockedReason || item.error}
                        </div>
                      )}
                      <div className="flex flex-wrap items-center gap-2">
                        {onSteerItem && item.executionId && (
                          <>
                            <Input value={draft.text ?? ""} onChange={(e) => patchDraft(item.id, { text: e.target.value })} placeholder={t("iceberg.steerPlaceholder")} className="h-8 min-w-[200px] flex-1 text-[12px]" />
                            <Button size="sm" variant="outline" disabled={isBusy || !(draft.text || "").trim()} onClick={() => void runAction(item.id, async () => {
                              await onSteerItem(item, (draft.text || "").trim())
                              patchDraft(item.id, { text: "" })
                            })}>
                              {t("iceberg.steerSend")}
                            </Button>
                          </>
                        )}
                        {item.source === "center" ? (
                          onOpenControlPlane && (
                            <Button size="sm" variant="outline" onClick={onOpenControlPlane}>
                              <Globe className="h-3.5 w-3.5" />{t("iceberg.openControlPlane")}
                            </Button>
                          )
                        ) : (
                          onCancelItem && (item.executionId || item.taskId) && (
                            <Button size="sm" variant="destructive" disabled={isBusy} onClick={() => setCancelTarget(item)}>
                              <Square className="h-3 w-3" />{t("iceberg.cancelWorker")}
                            </Button>
                          )
                        )}
                      </div>
                    </div>
                  )}

                  {errors[item.id] && (
                    <div className="mt-2 rounded-lg border border-rose-500/30 bg-rose-500/10 px-2.5 py-1.5 text-[11.5px] text-rose-600 dark:text-rose-300">
                      {errors[item.id]}
                    </div>
                  )}
                </article>
              )
            })
          )}
        </div>
      </div>

      <Dialog open={Boolean(approvalTarget)} onOpenChange={(o) => !o && setApprovalTarget(null)}>
        <DialogContent>
          <DialogHeader>
            <DialogTitle>{t("iceberg.approveConfirmTitle")}</DialogTitle>
            <DialogDescription>{t("iceberg.approveConfirmDesc")}</DialogDescription>
          </DialogHeader>
          {approvalTarget && (
            <div className="mt-3 space-y-2 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3 text-[12px]">
              <div className="font-medium">{approvalTarget.title}</div>
              <div className="grid grid-cols-1 gap-1 font-mono text-[11px] text-[var(--ai4j-text-muted)]">
                <div>actor: human:owner</div>
                {approvalTarget.submissionId && <div>submissionId: {approvalTarget.submissionId}</div>}
                {approvalTarget.submissionDigest && <div className="break-all">{t("iceberg.digestLabel")}: {approvalTarget.submissionDigest}</div>}
                {approvalTarget.commitSha && <div>{t("iceberg.commitLabel")}: {approvalTarget.commitSha}</div>}
              </div>
              <Input value={approvalRationale} onChange={(e) => setApprovalRationale(e.target.value)} placeholder={t("iceberg.ownerBadge")} className="mt-2 h-8 text-[12px]" />
            </div>
          )}
          <DialogFooter>
            <Button variant="outline" size="sm" onClick={() => setApprovalTarget(null)}>{t("common.cancel")}</Button>
            <Button
              variant="primary"
              size="sm"
              disabled={!approvalTarget || busyId === approvalTarget.id}
              onClick={() => approvalTarget && void runAction(approvalTarget.id, async () => {
                await onApproveItem(approvalTarget, approvalRationale.trim() || undefined)
                setApprovalTarget(null)
                setApprovalRationale("")
              })}
            >
              {approvalTarget && busyId === approvalTarget.id && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
              {t("iceberg.approveAndSign")}
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>

      <Dialog open={Boolean(cancelTarget)} onOpenChange={(o) => !o && setCancelTarget(null)}>
        <DialogContent>
          <DialogHeader>
            <DialogTitle>{t("iceberg.cancelWorkerTitle")}</DialogTitle>
            <DialogDescription>{t("iceberg.cancelWorkerDesc")}</DialogDescription>
          </DialogHeader>
          <DialogFooter>
            <Button variant="outline" size="sm" onClick={() => setCancelTarget(null)}>{t("common.cancel")}</Button>
            <Button variant="destructive" size="sm" disabled={!cancelTarget || busyId === cancelTarget.id} onClick={() => cancelTarget && onCancelItem && void runAction(cancelTarget.id, async () => { await onCancelItem(cancelTarget); setCancelTarget(null) })}>
              {t("iceberg.cancelWorker")}
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </div>
  )
}

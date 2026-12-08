import {
  CheckCircle2, ChevronDown, ChevronUp, Eye, Fingerprint, GitCommit, HelpCircle,
  KeyRound, Loader2, Lock, Scale, Send, ShieldCheck, Sparkles, X, XCircle,
} from "lucide-react"
import { useEffect, useState } from "react"
import { useTranslation } from "react-i18next"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog"
import { Input } from "@/components/ui/input"
import { cn } from "@/lib/utils"
import type { IcebergInboxItem, IcebergSecretDraft, IcebergTaskInspectTarget } from "@/types/iceberg"

export interface InlineHarnessMicroCardsProps {
  items: IcebergInboxItem[]
  workspacePath: string | null
  showSecretEntry?: boolean
  onCloseSecretEntry?: () => void
  onApproveItem: (item: IcebergInboxItem, rationale?: string) => Promise<void>
  onRejectItem: (item: IcebergInboxItem, reason: string) => Promise<void>
  onAnswerEscalation: (item: IcebergInboxItem, answer: string, selectedOption?: string) => Promise<void>
  onResolveDecision: (item: IcebergInboxItem, status: "ACCEPTED" | "REJECTED", rationale?: string) => Promise<void>
  onSaveSecretLocally: (draft: IcebergSecretDraft) => Promise<void>
  onInspectTask: (target: IcebergTaskInspectTarget) => void
}

interface CardDraft { text?: string; option?: string; rejectOpen?: boolean }

export function InlineHarnessMicroCards({
  items, workspacePath, showSecretEntry = false, onCloseSecretEntry,
  onApproveItem, onRejectItem, onAnswerEscalation, onResolveDecision, onSaveSecretLocally, onInspectTask,
}: InlineHarnessMicroCardsProps) {
  const { t } = useTranslation()
  const [collapsed, setCollapsed] = useState(false)
  const [busyId, setBusyId] = useState<string | null>(null)
  const [errorMsg, setErrorMsg] = useState<string | null>(null)
  const [drafts, setDrafts] = useState<Record<string, CardDraft>>({})
  const [approvalTarget, setApprovalTarget] = useState<IcebergInboxItem | null>(null)
  const [approvalRationale, setApprovalRationale] = useState("")

  // Local-only encrypted vault secret draft (NEVER written to chat or LLM context)
  const [secretTarget, setSecretTarget] = useState<"runtime" | "provider">("runtime")
  const [secretName, setSecretName] = useState("")
  const [secretBaseUrl, setSecretBaseUrl] = useState("")
  const [secretModel, setSecretModel] = useState("")
  const [secretValue, setSecretValue] = useState("")
  const [secretSavedNotice, setSecretSavedNotice] = useState(false)

  // DEF-UI-11: reset all local drafts whenever active workspace changes
  useEffect(() => {
    setDrafts({}); setApprovalTarget(null); setApprovalRationale(""); setErrorMsg(null)
    setSecretName(""); setSecretBaseUrl(""); setSecretModel(""); setSecretValue(""); setSecretSavedNotice(false)
  }, [workspacePath])

  if (items.length === 0 && !showSecretEntry) return null

  const patchDraft = (id: string, patch: Partial<CardDraft>) =>
    setDrafts((p) => ({ ...p, [id]: { ...p[id], ...patch } }))

  const runAction = async (id: string, fn: () => Promise<void>) => {
    setBusyId(id); setErrorMsg(null)
    try { await fn() }
    catch (err) { setErrorMsg(err instanceof Error ? err.message : String(err)) }
    finally { setBusyId(null) }
  }

  const handleSaveSecret = () => {
    const trimmedName = secretName.trim()
    const trimmedSecret = secretValue.trim()
    if (!trimmedName || !trimmedSecret) return
    void runAction("secret-vault", async () => {
      await onSaveSecretLocally({
        target: secretTarget,
        name: trimmedName,
        baseUrl: secretBaseUrl.trim() || undefined,
        model: secretModel.trim() || undefined,
        secret: trimmedSecret,
      })
      // Immediately scrub sensitive value from component memory after vault persistence
      setSecretValue(""); setSecretName(""); setSecretBaseUrl(""); setSecretModel(""); setSecretSavedNotice(true)
    })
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
    <div
      data-testid="iceberg-inline-microcards"
      className="mb-2.5 w-full overflow-hidden rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] shadow-2xs"
    >
      <div className="flex items-center justify-between gap-2 px-3.5 py-2">
        <button
          type="button"
          onClick={() => setCollapsed((v) => !v)}
          className="flex min-w-0 flex-1 cursor-pointer items-center gap-2 text-left text-[12px] font-medium text-[var(--ai4j-text-secondary)] hover:text-[var(--ai4j-text-primary)]"
        >
          {items.length > 0 && (
            <Badge variant="amber">{t("iceberg.ambientPending", { count: items.length })}</Badge>
          )}
          {showSecretEntry && (
            <Badge variant="outline" className="gap-1">
              <Lock className="h-3 w-3 text-emerald-600 dark:text-emerald-400" />
              {t("iceberg.secretCardTitle")}
            </Badge>
          )}
          <span className="truncate text-[11.5px] text-[var(--ai4j-text-muted)]">{t("iceberg.inboxNav")}</span>
        </button>
        <button
          type="button"
          aria-label={collapsed ? "Expand" : "Collapse"}
          onClick={() => setCollapsed((v) => !v)}
          className="cursor-pointer rounded-md p-1 text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-surface-2)] hover:text-[var(--ai4j-text-primary)]"
        >
          {collapsed ? <ChevronUp className="h-3.5 w-3.5" /> : <ChevronDown className="h-3.5 w-3.5" />}
        </button>
      </div>

      {!collapsed && (
        <div className="max-h-72 space-y-2 overflow-y-auto border-t border-[var(--ai4j-border-subtle)] p-2.5">
          {errorMsg && (
            <div className="rounded-lg border border-rose-500/30 bg-rose-500/10 px-2.5 py-1.5 text-[11.5px] text-rose-600 dark:text-rose-300">
              {errorMsg}
            </div>
          )}

          {showSecretEntry && (
            <div
              data-testid="iceberg-secret-entry-card"
              className="rounded-xl border border-emerald-500/30 bg-[var(--ai4j-surface-elevated)] p-3"
            >
              <div className="flex items-start justify-between gap-2">
                <div className="flex items-center gap-1.5 text-[12.5px] font-semibold">
                  <KeyRound className="h-3.5 w-3.5 text-emerald-600 dark:text-emerald-400" />
                  <span>{t("iceberg.secretCardTitle")}</span>
                </div>
                {onCloseSecretEntry && (
                  <button
                    type="button"
                    aria-label={t("common.close")}
                    onClick={onCloseSecretEntry}
                    className="cursor-pointer rounded-md p-0.5 text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-surface-2)]"
                  >
                    <X className="h-3.5 w-3.5" />
                  </button>
                )}
              </div>
              <p className="mt-1 text-[11.5px] text-[var(--ai4j-text-muted)]">{t("iceberg.secretCardDesc")}</p>
              <div className="mt-2.5 flex flex-wrap items-center gap-1.5">
                {(["runtime", "provider"] as const).map((tgt) => (
                  <button
                    key={tgt}
                    type="button"
                    onClick={() => { setSecretTarget(tgt); setSecretSavedNotice(false) }}
                    className={cn(
                      "cursor-pointer rounded-md border px-2 py-0.5 text-[11px] font-medium transition-colors",
                      secretTarget === tgt
                        ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]"
                        : "border-[var(--ai4j-border-default)] text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)]",
                    )}
                  >
                    {tgt === "runtime" ? "Runtime Vault" : "Provider"}
                  </button>
                ))}
              </div>
              <div className="mt-2 grid grid-cols-1 gap-2 sm:grid-cols-2">
                <Input data-testid="secret-vault-name" value={secretName} onChange={(e) => { setSecretName(e.target.value); setSecretSavedNotice(false) }} placeholder={t("iceberg.secretNamePlaceholder")} autoComplete="off" className="h-8 text-[12px]" />
                <Input data-testid="secret-vault-value" type="password" value={secretValue} onChange={(e) => { setSecretValue(e.target.value); setSecretSavedNotice(false) }} onKeyDown={(e) => { if (e.key === "Enter") { e.preventDefault(); handleSaveSecret() } }} placeholder={t("iceberg.secretValuePlaceholder")} autoComplete="new-password" className="h-8 text-[12px]" />
                <Input value={secretBaseUrl} onChange={(e) => setSecretBaseUrl(e.target.value)} placeholder="Base URL (optional)" autoComplete="off" className="h-8 text-[12px]" />
                <Input value={secretModel} onChange={(e) => setSecretModel(e.target.value)} placeholder="Model (optional)" autoComplete="off" className="h-8 text-[12px]" />
              </div>
              <div className="mt-2.5 flex flex-wrap items-center justify-between gap-2">
                {secretSavedNotice ? (
                  <span data-testid="secret-vault-saved" className="inline-flex items-center gap-1 text-[11.5px] text-emerald-600 dark:text-emerald-400">
                    <CheckCircle2 className="h-3.5 w-3.5" />{t("iceberg.secretSavedNotice")}
                  </span>
                ) : (
                  <span />
                )}
                <Button
                  data-testid="secret-vault-save"
                  size="sm"
                  variant="primary"
                  disabled={busyId === "secret-vault" || !secretName.trim() || !secretValue.trim()}
                  onClick={handleSaveSecret}
                >
                  {busyId === "secret-vault" ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Lock className="h-3.5 w-3.5" />}
                  {t("iceberg.secretSaveLocal")}
                </Button>
              </div>
            </div>
          )}

          {items.map((item) => {
            const isBusy = busyId === item.id
            const draft = drafts[item.id] ?? {}
            const chosenOpt = draft.option ?? item.recommendedOption ?? ""

            return (
              <div
                key={item.id}
                data-testid={`microcard-${item.id}`}
                className="rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-3"
              >
                <div className="flex flex-wrap items-center justify-between gap-1.5">
                  <div className="flex min-w-0 items-center gap-1.5">
                    {item.category === "approval" ? (
                      <Badge variant="emerald"><ShieldCheck className="h-3 w-3" />{t("iceberg.catApproval")}</Badge>
                    ) : item.category === "escalation" ? (
                      <Badge variant="amber"><HelpCircle className="h-3 w-3" />{t("iceberg.catEscalation")}</Badge>
                    ) : (
                      <Badge variant="blue"><Scale className="h-3 w-3" />{t("iceberg.catDecision")}</Badge>
                    )}
                    <span className="truncate text-[12.5px] font-semibold">{item.title}</span>
                  </div>
                  {item.taskId && (
                    <Button size="sm" variant="ghost" onClick={() => onInspectTask({ taskId: item.taskId!, workspacePath })}>
                      <Eye className="h-3 w-3" />{t("iceberg.openInspect")}
                    </Button>
                  )}
                </div>

                {item.category === "approval" && (
                  <div className="mt-2 space-y-2">
                    <div className="flex flex-wrap items-center gap-1.5">
                      {item.commitSha && (
                        <Badge variant="outline" className="font-mono text-[10px]">
                          <GitCommit className="h-3 w-3" />{item.commitSha.slice(0, 7)}
                        </Badge>
                      )}
                      {item.submissionDigest && (
                        <Badge variant="outline" className="font-mono text-[10px]">
                          <Fingerprint className="h-3 w-3" />{item.submissionDigest.slice(0, 12)}
                        </Badge>
                      )}
                      <Badge variant="outline" className="text-[10px] text-[var(--ai4j-text-muted)]">{t("iceberg.ownerBadge")}</Badge>
                    </div>
                    <div className="flex flex-wrap items-center gap-1.5">
                      <Button size="sm" variant="primary" disabled={isBusy || !item.submissionId} onClick={() => { setApprovalRationale(""); setApprovalTarget(item) }}>
                        <ShieldCheck className="h-3.5 w-3.5" />{t("iceberg.approveAndSign")}
                      </Button>
                      <Button size="sm" variant="outline" disabled={isBusy} onClick={() => patchDraft(item.id, { rejectOpen: !draft.rejectOpen })}>
                        <XCircle className="h-3.5 w-3.5" />{t("iceberg.rejectRework")}
                      </Button>
                    </div>
                    {draft.rejectOpen && (
                      <div className="flex items-center gap-1.5">
                        <Input value={draft.text ?? ""} onChange={(e) => patchDraft(item.id, { text: e.target.value })} placeholder={t("iceberg.rejectPlaceholder")} className="h-8 text-[12px]" />
                        <Button size="sm" variant="destructive" disabled={isBusy || !(draft.text || "").trim()} onClick={() => void runAction(item.id, async () => {
                          await onRejectItem(item, (draft.text || "").trim())
                          patchDraft(item.id, { text: "", rejectOpen: false })
                        })}>
                          {t("iceberg.rejectRework")}
                        </Button>
                      </div>
                    )}
                  </div>
                )}

                {item.category === "escalation" && (
                  <div className="mt-2 space-y-2">
                    {item.options && item.options.length > 0 && (
                      <div className="flex flex-wrap gap-1.5">
                        {item.options.map((opt) => (
                          <button
                            key={opt}
                            type="button"
                            onClick={() => patchDraft(item.id, { option: opt })}
                            className={cn(
                              "inline-flex cursor-pointer items-center gap-1 rounded-lg border px-2 py-0.5 text-[11px] transition-colors",
                              chosenOpt === opt
                                ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]"
                                : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-secondary)]",
                            )}
                          >
                            {item.recommendedOption === opt && <Sparkles className="h-3 w-3 text-amber-500" />}
                            <span>{opt}</span>
                          </button>
                        ))}
                      </div>
                    )}
                    <div className="flex items-center gap-1.5">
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
                  <div className="mt-2 flex flex-wrap items-center justify-between gap-2">
                    <span className="text-[11.5px] text-[var(--ai4j-text-muted)]">{item.chosenOption || item.rationale || item.summary}</span>
                    <div className="flex items-center gap-1.5">
                      <Button size="sm" variant="primary" disabled={isBusy} onClick={() => void runAction(item.id, () => onResolveDecision(item, "ACCEPTED"))}>
                        {t("iceberg.acceptDecision")}
                      </Button>
                      <Button size="sm" variant="destructive" disabled={isBusy} onClick={() => void runAction(item.id, () => onResolveDecision(item, "REJECTED"))}>
                        {t("iceberg.rejectDecision")}
                      </Button>
                    </div>
                  </div>
                )}
              </div>
            )
          })}
        </div>
      )}

      <Dialog open={Boolean(approvalTarget)} onOpenChange={(o) => !o && setApprovalTarget(null)}>
        <DialogContent>
          <DialogHeader>
            <DialogTitle>{t("iceberg.approveConfirmTitle")}</DialogTitle>
            <DialogDescription>{t("iceberg.approveConfirmDesc")}</DialogDescription>
          </DialogHeader>
          {approvalTarget && (
            <div className="mt-3 space-y-1.5 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3 text-[12px]">
              <div className="font-medium">{approvalTarget.title}</div>
              <div className="font-mono text-[11px] text-[var(--ai4j-text-muted)]">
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
                setApprovalTarget(null); setApprovalRationale("")
              })}
            >
              {approvalTarget && busyId === approvalTarget.id && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
              {t("iceberg.approveAndSign")}
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </div>
  )
}

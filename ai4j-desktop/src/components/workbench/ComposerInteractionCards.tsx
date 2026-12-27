import { ArrowRight, Check, ChevronDown, ChevronUp, CornerDownLeft, Edit3, HelpCircle, Loader2, Redo2, ShieldAlert, ShieldCheck, Trash2 } from "lucide-react"
import type React from "react"
import { useEffect } from "react"
import { useTranslation } from "react-i18next"
import type { A2uiSurfaceState } from "@/a2ui/types"
import { A2uiSurfaceRenderer } from "@/components/a2ui/A2uiSurfaceRenderer"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { useImeGuard } from "@/hooks/useImeGuard"
import { isHighRiskApproval } from "@/lib/studioGuards"
import type { PendingApproval, PendingQuestion, QueuedPromptItem } from "@/types"

type HighRiskConfirm = { approvalId: string; decision: "allow" | "always" }
type A2uiForward = Pick<React.ComponentProps<typeof A2uiSurfaceRenderer>, "onOpenFile">
export interface ComposerInteractionCardsProps extends A2uiForward {
  queuedPrompts: QueuedPromptItem[]
  queuedTrayExpanded: boolean
  onToggleQueuedTray: () => void
  onSteerQueued: (item: QueuedPromptItem) => void
  onEditQueued: (item: QueuedPromptItem) => void
  onRemoveQueued: (item: QueuedPromptItem) => void
  activeApproval: PendingApproval | null
  approvalsCount: number
  isMobileViewport: boolean
  hasPairedDeviceToken: boolean
  pendingHighRiskApproval: HighRiskConfirm | null
  onSetPendingHighRisk: (next: HighRiskConfirm | null) => void
  onApprove: (approvalId: string, decision: "allow" | "always" | "reject") => void
  activeQuestion: PendingQuestion | null
  questionDraft: string
  onChangeQuestionDraft: (val: string) => void
  onAnswerQuestion: (questionId: string, answer: string) => void
  activeA2uiSurface?: A2uiSurfaceState | null
  a2uiBusyAction?: string | null
  onA2uiUpdatePath?: React.ComponentProps<typeof A2uiSurfaceRenderer>["onUpdatePath"]
  onA2uiAction?: React.ComponentProps<typeof A2uiSurfaceRenderer>["onAction"]
  onA2uiRpc?: React.ComponentProps<typeof A2uiSurfaceRenderer>["onRpc"]
  canRedo: boolean
  redoing: boolean
  busy: boolean
  onRedo: () => void
}

const APPROVAL_BUTTONS: ReadonlyArray<readonly ["allow" | "always" | "reject", "primary" | "outline" | "destructive", string]> = [
  ["allow", "primary", "tools.approvalAllowKey"],
  ["always", "outline", "tools.approvalAlwaysKey"],
  ["reject", "destructive", "tools.approvalDenyKey"],
]

export function ComposerInteractionCards(p: ComposerInteractionCardsProps) {
  const { t } = useTranslation()
  const questionIme = useImeGuard()
  const { activeApproval, activeQuestion, isMobileViewport, hasPairedDeviceToken, pendingHighRiskApproval, onSetPendingHighRisk, onApprove, onAnswerQuestion, onChangeQuestionDraft } = p
  const highRisk = activeApproval ? isHighRiskApproval(activeApproval) : false
  const twoStep = Boolean((isMobileViewport || hasPairedDeviceToken) && highRisk)

  const decide = (dec: "allow" | "always" | "reject") => {
    if (!activeApproval) return
    if (dec !== "reject" && twoStep) return onSetPendingHighRisk({ approvalId: activeApproval.approvalId, decision: dec })
    onSetPendingHighRisk(null)
    onApprove(activeApproval.approvalId, dec)
  }
  const confirmHighRisk = (c: HighRiskConfirm) => {
    onSetPendingHighRisk(null)
    onApprove(c.approvalId, c.decision)
  }
  const submitAnswer = (val: string) => {
    if (!activeQuestion || !val) return
    onAnswerQuestion(activeQuestion.questionId, val)
    onChangeQuestionDraft("")
  }

  useEffect(() => {
    if (isMobileViewport || (!activeApproval && !activeQuestion)) return
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.metaKey || e.ctrlKey || e.altKey) return
      const target = e.target as HTMLElement | null
      if (target && (["INPUT", "TEXTAREA", "SELECT"].includes(target.tagName) || target.isContentEditable)) return
      const key = e.key.toLowerCase()
      if (activeApproval && !pendingHighRiskApproval && (key === "y" || key === "a" || key === "n")) {
        e.preventDefault()
        decide(key === "y" ? "allow" : key === "a" ? "always" : "reject")
      } else if (!activeApproval && activeQuestion?.options?.length) {
        const num = Number.parseInt(e.key, 10)
        if (!Number.isNaN(num) && num >= 1 && num <= Math.min(9, activeQuestion.options.length)) {
          e.preventDefault()
          submitAnswer(activeQuestion.options[num - 1])
        }
      }
    }
    window.addEventListener("keydown", onKeyDown)
    return () => window.removeEventListener("keydown", onKeyDown)
  }, [isMobileViewport, activeApproval, activeQuestion, pendingHighRiskApproval, hasPairedDeviceToken, onSetPendingHighRisk, onApprove, onAnswerQuestion, onChangeQuestionDraft])

  const confirming = activeApproval && pendingHighRiskApproval?.approvalId === activeApproval.approvalId ? pendingHighRiskApproval : null
  const isWrite = Boolean(activeApproval && !highRisk && ["write", "edit", "patch", "bash", "shell", "run_code"].some((k) => (activeApproval.tool || "").toLowerCase().includes(k)))
  const queueActions = [
    [ArrowRight, "立即插话发送（注入当前回合）", "hover:bg-blue-50 hover:text-blue-600 dark:hover:bg-blue-500/16 dark:hover:text-blue-400", p.onSteerQueued],
    [Edit3, "放回输入框编辑", "hover:bg-zinc-100 hover:text-zinc-700 dark:hover:bg-zinc-800 dark:hover:text-zinc-200", p.onEditQueued],
    [Trash2, "删除此条排队消息", "hover:bg-rose-50 hover:text-rose-600 dark:hover:bg-rose-500/16 dark:hover:text-rose-400", p.onRemoveQueued],
  ] as const

  return (
    <>
      {p.queuedPrompts.length > 0 && (
        <div className="overflow-hidden rounded-2xl border border-zinc-200/85 bg-white/95 shadow-2xs dark:border-zinc-800 dark:bg-[#161619]/95">
          <button type="button" onClick={p.onToggleQueuedTray} className="flex w-full items-center justify-between gap-2 px-3.5 py-2 text-left transition-colors hover:bg-zinc-50/90 dark:hover:bg-zinc-800/50 cursor-pointer">
            <div className="flex min-w-0 items-center gap-2">
              <span className="shrink-0 text-[12px] font-semibold text-zinc-800 dark:text-zinc-100">待发送消息</span>
              <span className="inline-flex h-4 min-w-[16px] items-center justify-center rounded-full bg-zinc-200/85 px-1 font-mono text-[12px] font-semibold text-zinc-700 dark:bg-zinc-800 dark:text-zinc-200">{p.queuedPrompts.length}</span>
              <span className="truncate text-[12px] text-zinc-400">当前任务完成后自动发送</span>
            </div>
            {p.queuedTrayExpanded ? <ChevronDown className="h-3.5 w-3.5 shrink-0 text-zinc-400" /> : <ChevronUp className="h-3.5 w-3.5 shrink-0 text-zinc-400" />}
          </button>
          {p.queuedTrayExpanded && (
            <div className="divide-y divide-zinc-100 border-t border-zinc-100 dark:divide-zinc-800/80 dark:border-zinc-800">
              {p.queuedPrompts.map((item) => (
                <div key={item.id} className="flex items-center justify-between gap-2 px-3.5 py-2 text-[12px]">
                  <span className="min-w-0 flex-1 truncate text-zinc-700 dark:text-zinc-200">{item.input}</span>
                  <div className="flex shrink-0 items-center gap-0.5">{queueActions.map(([Icon, title, hoverCls, fn]) => <button key={title} type="button" onClick={() => fn(item)} title={title} className={`inline-flex h-6 w-6 items-center justify-center rounded-md text-zinc-400 cursor-pointer ${hoverCls}`}><Icon className="h-3.5 w-3.5" /></button>)}</div>
                </div>
              ))}
            </div>
          )}
        </div>
      )}
      {activeApproval && (confirming ? (
        <div data-testid="session-approval-card" className="rounded-xl border border-rose-300/90 bg-rose-50/85 px-3.5 py-3 shadow-xs dark:border-rose-800/70 dark:bg-rose-500/14">
          <div className="flex items-start gap-2.5">
            <ShieldAlert className="mt-0.5 h-4 w-4 shrink-0 text-rose-600 dark:text-rose-400" />
            <div className="min-w-0 flex-1 space-y-2">
              <div className="flex flex-wrap items-center gap-2"><span className="text-[12px] font-semibold text-rose-900 dark:text-rose-200">{t("approval.twoStepTitle")}</span><Badge variant="amber">{t(confirming.decision === "always" ? "approval.twoStepDecisionAlways" : "approval.twoStepDecisionAllow")}</Badge></div>
              <p className="text-[12px] leading-relaxed text-rose-800/90 dark:text-rose-200/85">{t("approval.twoStepDesc", { tool: activeApproval.tool })}</p>
              {activeApproval.command && <pre className="max-h-32 overflow-auto rounded-lg border border-rose-200/80 bg-white/90 px-2.5 py-1.5 font-mono text-[12px] whitespace-pre-wrap break-all text-zinc-800 dark:border-rose-900/50 dark:bg-zinc-950/75 dark:text-zinc-200">{activeApproval.command}</pre>}
              <div className="flex flex-wrap items-center justify-end gap-2 pt-0.5">
                <Button variant="outline" size="sm" onClick={() => onSetPendingHighRisk(null)}>{t("approval.twoStepCancel")}</Button>
                <Button variant="destructive" size="sm" onClick={() => confirmHighRisk(confirming)}><ShieldCheck className="h-3.5 w-3.5" /><span>{t("approval.twoStepConfirm")}</span></Button>
              </div>
            </div>
          </div>
        </div>
      ) : (
        <div data-testid="session-approval-card" className="rounded-xl border border-amber-200/90 bg-amber-50/75 px-3.5 py-2.5 shadow-2xs dark:border-amber-900/60 dark:bg-amber-500/12">
          <div className="flex flex-wrap items-center justify-between gap-2.5">
            <div className="flex min-w-0 flex-1 items-center gap-2">
              <ShieldAlert className="h-4 w-4 shrink-0 text-amber-600 dark:text-amber-400" />
              <span className="shrink-0 text-[12px] font-semibold text-amber-900 dark:text-amber-200">{t("approval.title", { tool: activeApproval.tool })}</span>
              <Badge variant={highRisk ? "rose" : isWrite ? "amber" : "default"}>{t(highRisk ? "tools.highRiskBadge" : isWrite ? "tools.writeRiskBadge" : "tools.readRiskBadge")}</Badge>
              {p.approvalsCount > 1 && <Badge variant="amber">{t("approval.queueBadge", { total: p.approvalsCount })}</Badge>}
              {activeApproval.command && !activeApproval.command.includes("\n") && <code className="min-w-0 truncate rounded-md bg-[var(--ai4j-surface-0)]/85 px-2 py-0.5 font-mono text-[12px] text-[var(--ai4j-text-secondary)]">{activeApproval.command}</code>}
            </div>
            <div className="flex shrink-0 items-center gap-1.5">{APPROVAL_BUTTONS.map(([dec, variant, labelKey]) => <Button key={dec} variant={variant} size="sm" onClick={() => decide(dec)}>{t(labelKey)}</Button>)}</div>
          </div>
          {activeApproval.command?.includes("\n") && <pre className="mt-2 max-h-28 overflow-auto rounded-lg bg-[var(--ai4j-surface-0)]/85 px-2.5 py-1.5 font-mono text-[12px] text-[var(--ai4j-text-secondary)]">{activeApproval.command}</pre>}
        </div>
      ))}
      {activeQuestion && (
        <div data-testid="session-question-card" className="rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-4 py-3.5 shadow-[var(--ai4j-shadow-sm)]">
          <div className="mb-2.5 flex items-start gap-2 text-[14px] font-medium leading-snug text-[var(--ai4j-text-primary)]">
            <HelpCircle className="mt-0.5 h-4 w-4 shrink-0 text-[var(--ai4j-accent)]" />
            <span>{activeQuestion.question}</span>
          </div>
          {activeQuestion.options && activeQuestion.options.length > 0 && (
            <div className="space-y-1">
              {activeQuestion.options.map((opt, idx) => (
                <button
                  key={opt}
                  type="button"
                  onClick={() => submitAnswer(opt)}
                  className="flex w-full items-center gap-2.5 rounded-xl border border-transparent px-3 py-2 text-left text-[13px] text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                >
                  <span className="flex h-5 w-5 shrink-0 items-center justify-center rounded-md border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] font-mono text-xs text-[var(--ai4j-text-muted)]">
                    {idx + 1}
                  </span>
                  <span className="min-w-0 flex-1 break-words leading-snug">
                    {idx === 0 && !/\(recommended\)|（推荐）|\[推荐\]/i.test(opt) && (
                      <span className="mr-1.5 rounded bg-[var(--ai4j-accent-soft)] px-1.5 py-0.5 text-xs font-medium text-[var(--ai4j-accent-text)]">推荐</span>
                    )}
                    {opt}
                  </span>
                  {idx === 0 && <Check className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)] opacity-70" />}
                </button>
              ))}
            </div>
          )}
          <div className="mt-1.5 flex items-center gap-2.5 rounded-xl px-3 py-1.5 hover:bg-[var(--ai4j-alpha-soft)]">
            <span className="flex h-5 w-5 shrink-0 items-center justify-center rounded-md border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] font-mono text-xs text-[var(--ai4j-text-muted)]">
              {(activeQuestion.options?.length ?? 0) + 1}
            </span>
            <input
              type="text"
              value={p.questionDraft}
              onChange={(e) => onChangeQuestionDraft(e.target.value)}
              {...questionIme.compositionProps}
              onKeyDown={(e) => !questionIme.shouldIgnoreKeyDown(e) && e.key === "Enter" && p.questionDraft.trim() && submitAnswer(p.questionDraft.trim())}
              placeholder="其他（输入自定义回答）…"
              className="h-7 flex-1 bg-transparent text-[13px] text-[var(--ai4j-text-primary)] outline-none placeholder:text-[var(--ai4j-text-dim)]"
            />
            <button
              type="button"
              disabled={!p.questionDraft.trim()}
              onClick={() => submitAnswer(p.questionDraft.trim())}
              className="inline-flex items-center gap-1 rounded-full bg-[var(--ai4j-accent)] px-3.5 py-1 text-xs font-medium text-[var(--ai4j-accent-fg)] transition-opacity hover:opacity-90 disabled:opacity-35 cursor-pointer"
            >
              <span>继续</span>
              <CornerDownLeft className="h-3 w-3" />
            </button>
          </div>
        </div>
      )}
      {p.activeA2uiSurface && p.onA2uiUpdatePath && p.onA2uiAction && <A2uiSurfaceRenderer surface={p.activeA2uiSurface} busyAction={p.a2uiBusyAction} onUpdatePath={p.onA2uiUpdatePath} onAction={p.onA2uiAction} onRpc={p.onA2uiRpc} onOpenFile={p.onOpenFile} />}
      {p.canRedo && (
        <div className="flex justify-center">
          <button type="button" disabled={p.redoing || p.busy} onClick={p.onRedo} className="inline-flex items-center gap-1.5 rounded-full border border-blue-200/90 bg-blue-50/85 px-3 py-1 text-[12px] font-medium text-blue-700 shadow-2xs transition-colors hover:bg-blue-100/80 disabled:opacity-50 dark:border-blue-800/70 dark:bg-blue-500/15 dark:text-blue-300 dark:hover:bg-blue-500/25 cursor-pointer">{p.redoing ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Redo2 className="h-3.5 w-3.5" />}<span>{t(p.redoing ? "chat.redoing" : "chat.redoBanner")}</span></button>
        </div>
      )}
    </>
  )
}

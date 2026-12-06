import {
  ArrowRight,
  ChevronDown,
  ChevronUp,
  Edit3,
  HelpCircle,
  Loader2,
  Redo2,
  ShieldAlert,
  ShieldCheck,
  Trash2,
} from "lucide-react"
import { useEffect } from "react"
import { useTranslation } from "react-i18next"
import type { A2uiSurfaceState } from "@/a2ui/types"
import { A2uiSurfaceRenderer } from "@/components/a2ui/A2uiSurfaceRenderer"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { useImeGuard } from "@/hooks/useImeGuard"
import { isHighRiskApproval } from "@/lib/studioGuards"
import type { PendingApproval, PendingQuestion, QueuedPromptItem } from "@/types"

interface ComposerInteractionCardsProps {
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
  pendingHighRiskApproval: { approvalId: string; decision: "allow" | "always" } | null
  onSetPendingHighRisk: (next: { approvalId: string; decision: "allow" | "always" } | null) => void
  onApprove: (approvalId: string, decision: "allow" | "always" | "reject") => void

  activeQuestion: PendingQuestion | null
  questionDraft: string
  onChangeQuestionDraft: (val: string) => void
  onAnswerQuestion: (questionId: string, answer: string) => void

  activeA2uiSurface?: A2uiSurfaceState | null
  a2uiBusyAction?: string | null
  onA2uiUpdatePath?: (surfaceId: string, pointer: string, value: unknown) => void
  onA2uiAction?: (surfaceId: string, name: string, sourceComponentId?: string, context?: Record<string, unknown>) => void
  onA2uiRpc?: (surfaceId: string, name: string, args?: Record<string, unknown>, sourceComponentId?: string, catalogId?: string) => void
  onOpenFile?: (path: string) => void

  canRedo: boolean
  redoing: boolean
  busy: boolean
  onRedo: () => void
}

export function ComposerInteractionCards({
  queuedPrompts,
  queuedTrayExpanded,
  onToggleQueuedTray,
  onSteerQueued,
  onEditQueued,
  onRemoveQueued,
  activeApproval,
  approvalsCount,
  isMobileViewport,
  hasPairedDeviceToken,
  pendingHighRiskApproval,
  onSetPendingHighRisk,
  onApprove,
  activeQuestion,
  questionDraft,
  onChangeQuestionDraft,
  onAnswerQuestion,
  activeA2uiSurface,
  a2uiBusyAction,
  onA2uiUpdatePath,
  onA2uiAction,
  onA2uiRpc,
  onOpenFile,
  canRedo,
  redoing,
  busy,
  onRedo,
}: ComposerInteractionCardsProps) {
  const { t } = useTranslation()
  const questionIme = useImeGuard()

  // Desktop keyboard accelerators: Y / A / N for active approval, 1-9 for clarification options
  useEffect(() => {
    if (isMobileViewport) return
    if (!activeApproval && !activeQuestion) return
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.metaKey || e.ctrlKey || e.altKey) return
      const target = e.target as HTMLElement | null
      if (
        target &&
        (target.tagName === "INPUT" ||
          target.tagName === "TEXTAREA" ||
          target.tagName === "SELECT" ||
          target.isContentEditable)
      ) {
        return
      }
      const key = e.key.toLowerCase()
      if (activeApproval && !pendingHighRiskApproval) {
        const needsTwoStep =
          (isMobileViewport || hasPairedDeviceToken) && isHighRiskApproval(activeApproval)
        if (key === "y") {
          e.preventDefault()
          if (needsTwoStep) {
            onSetPendingHighRisk({ approvalId: activeApproval.approvalId, decision: "allow" })
          } else {
            onApprove(activeApproval.approvalId, "allow")
          }
          return
        }
        if (key === "a") {
          e.preventDefault()
          if (needsTwoStep) {
            onSetPendingHighRisk({ approvalId: activeApproval.approvalId, decision: "always" })
          } else {
            onApprove(activeApproval.approvalId, "always")
          }
          return
        }
        if (key === "n") {
          e.preventDefault()
          onSetPendingHighRisk(null)
          onApprove(activeApproval.approvalId, "reject")
          return
        }
      }
      if (!activeApproval && activeQuestion && activeQuestion.options && activeQuestion.options.length > 0) {
        const num = Number.parseInt(e.key, 10)
        if (!Number.isNaN(num) && num >= 1 && num <= activeQuestion.options.length && num <= 9) {
          e.preventDefault()
          const opt = activeQuestion.options[num - 1]
          onAnswerQuestion(activeQuestion.questionId, opt)
          onChangeQuestionDraft("")
        }
      }
    }
    window.addEventListener("keydown", onKeyDown)
    return () => window.removeEventListener("keydown", onKeyDown)
  }, [
    isMobileViewport,
    activeApproval,
    activeQuestion,
    pendingHighRiskApproval,
    hasPairedDeviceToken,
    onSetPendingHighRisk,
    onApprove,
    onAnswerQuestion,
    onChangeQuestionDraft,
  ])

  return (
    <>
      {/* Queued Messages (`待发送消息`) Card above Composer */}
      {queuedPrompts.length > 0 && (
        <div className="overflow-hidden rounded-2xl border border-zinc-200/85 bg-white/95 shadow-2xs dark:border-zinc-800 dark:bg-[#161619]/95">
          <button
            type="button"
            onClick={onToggleQueuedTray}
            className="flex w-full items-center justify-between gap-2 px-3.5 py-2 text-left transition-colors hover:bg-zinc-50/90 dark:hover:bg-zinc-800/50 cursor-pointer"
          >
            <div className="flex min-w-0 items-center gap-2">
              <span className="shrink-0 text-[12px] font-semibold text-zinc-800 dark:text-zinc-100">
                待发送消息
              </span>
              <span className="inline-flex h-4 min-w-[16px] items-center justify-center rounded-full bg-zinc-200/85 px-1 font-mono text-[10.5px] font-semibold text-zinc-700 dark:bg-zinc-800 dark:text-zinc-200">
                {queuedPrompts.length}
              </span>
              <span className="truncate text-[11.5px] text-zinc-400">
                当前任务完成后自动发送
              </span>
            </div>
            {queuedTrayExpanded ? (
              <ChevronDown className="h-3.5 w-3.5 shrink-0 text-zinc-400" />
            ) : (
              <ChevronUp className="h-3.5 w-3.5 shrink-0 text-zinc-400" />
            )}
          </button>
          {queuedTrayExpanded && (
            <div className="divide-y divide-zinc-100 border-t border-zinc-100 dark:divide-zinc-800/80 dark:border-zinc-800">
              {queuedPrompts.map((item) => (
                <div
                  key={item.id}
                  className="flex items-center justify-between gap-2 px-3.5 py-2 text-[12.5px]"
                >
                  <span className="min-w-0 flex-1 truncate text-zinc-700 dark:text-zinc-200">
                    {item.input}
                  </span>
                  <div className="flex shrink-0 items-center gap-0.5">
                    <button
                      type="button"
                      onClick={() => onSteerQueued(item)}
                      title="立即插话发送（注入当前回合）"
                      className="inline-flex h-6 w-6 items-center justify-center rounded-md text-zinc-400 transition-colors hover:bg-blue-50 hover:text-blue-600 dark:hover:bg-blue-500/16 dark:hover:text-blue-400 cursor-pointer"
                    >
                      <ArrowRight className="h-3.5 w-3.5" />
                    </button>
                    <button
                      type="button"
                      onClick={() => onEditQueued(item)}
                      title="放回输入框编辑"
                      className="inline-flex h-6 w-6 items-center justify-center rounded-md text-zinc-400 transition-colors hover:bg-zinc-100 hover:text-zinc-700 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
                    >
                      <Edit3 className="h-3.5 w-3.5" />
                    </button>
                    <button
                      type="button"
                      onClick={() => onRemoveQueued(item)}
                      title="删除此条排队消息"
                      className="inline-flex h-6 w-6 items-center justify-center rounded-md text-zinc-400 transition-colors hover:bg-rose-50 hover:text-rose-600 dark:hover:bg-rose-500/16 dark:hover:text-rose-400 cursor-pointer"
                    >
                      <Trash2 className="h-3.5 w-3.5" />
                    </button>
                  </div>
                </div>
              ))}
            </div>
          )}
        </div>
      )}

      {/* Active Tool Approval Card (with Two-Step Remote/Mobile Confirmation) */}
      {activeApproval && (() => {
        const needsTwoStep =
          (isMobileViewport || hasPairedDeviceToken) && isHighRiskApproval(activeApproval)
        const confirmingStep =
          pendingHighRiskApproval &&
          pendingHighRiskApproval.approvalId === activeApproval.approvalId
            ? pendingHighRiskApproval
            : null

        const handleDecisionClick = (decision: "allow" | "always" | "reject") => {
          if (decision === "reject") {
            onSetPendingHighRisk(null)
            onApprove(activeApproval.approvalId, "reject")
            return
          }
          if (needsTwoStep) {
            onSetPendingHighRisk({
              approvalId: activeApproval.approvalId,
              decision,
            })
            return
          }
          onSetPendingHighRisk(null)
          onApprove(activeApproval.approvalId, decision)
        }

        if (confirmingStep) {
          return (
            <div className="rounded-xl border border-rose-300/90 bg-rose-50/85 px-3.5 py-3 shadow-xs dark:border-rose-800/70 dark:bg-rose-500/14">
              <div className="flex items-start gap-2.5">
                <ShieldAlert className="mt-0.5 h-4 w-4 shrink-0 text-rose-600 dark:text-rose-400" />
                <div className="min-w-0 flex-1 space-y-2">
                  <div className="flex flex-wrap items-center gap-2">
                    <span className="text-[12.5px] font-semibold text-rose-900 dark:text-rose-200">
                      {t("approval.twoStepTitle")}
                    </span>
                    <Badge variant="amber">
                      {confirmingStep.decision === "always"
                        ? t("approval.twoStepDecisionAlways")
                        : t("approval.twoStepDecisionAllow")}
                    </Badge>
                  </div>
                  <p className="text-[11.5px] leading-relaxed text-rose-800/90 dark:text-rose-200/85">
                    {t("approval.twoStepDesc", { tool: activeApproval.tool })}
                  </p>
                  {activeApproval.command && (
                    <pre className="max-h-32 overflow-auto rounded-lg border border-rose-200/80 bg-white/90 px-2.5 py-1.5 font-mono text-[11.5px] whitespace-pre-wrap break-all text-zinc-800 dark:border-rose-900/50 dark:bg-zinc-950/75 dark:text-zinc-200">
                      {activeApproval.command}
                    </pre>
                  )}
                  <div className="flex flex-wrap items-center justify-end gap-2 pt-0.5">
                    <Button variant="outline" size="sm" onClick={() => onSetPendingHighRisk(null)}>
                      {t("approval.twoStepCancel")}
                    </Button>
                    <Button
                      variant="destructive"
                      size="sm"
                      onClick={() => {
                        const targetId = confirmingStep.approvalId
                        const targetDecision = confirmingStep.decision
                        onSetPendingHighRisk(null)
                        onApprove(targetId, targetDecision)
                      }}
                    >
                      <ShieldCheck className="h-3.5 w-3.5" />
                      <span>{t("approval.twoStepConfirm")}</span>
                    </Button>
                  </div>
                </div>
              </div>
            </div>
          )
        }

        const highRisk = isHighRiskApproval(activeApproval)
        const lowerTool = (activeApproval.tool || "").toLowerCase()
        const isWriteRisk =
          !highRisk &&
          (lowerTool.includes("write") ||
            lowerTool.includes("edit") ||
            lowerTool.includes("patch") ||
            lowerTool.includes("bash") ||
            lowerTool.includes("shell") ||
            lowerTool.includes("run_code"))

        return (
          <div className="rounded-xl border border-amber-200/90 bg-amber-50/75 px-3.5 py-2.5 shadow-2xs dark:border-amber-900/60 dark:bg-amber-500/12">
            <div className="flex flex-wrap items-center justify-between gap-2.5">
              <div className="flex min-w-0 flex-1 items-center gap-2">
                <ShieldAlert className="h-4 w-4 shrink-0 text-amber-600 dark:text-amber-400" />
                <span className="shrink-0 text-[12.5px] font-semibold text-amber-900 dark:text-amber-200">
                  {t("approval.title", { tool: activeApproval.tool })}
                </span>
                <Badge variant={highRisk ? "rose" : isWriteRisk ? "amber" : "default"}>
                  {highRisk
                    ? t("tools.highRiskBadge")
                    : isWriteRisk
                      ? t("tools.writeRiskBadge")
                      : t("tools.readRiskBadge")}
                </Badge>
                {approvalsCount > 1 && (
                  <Badge variant="amber">
                    {t("approval.queueBadge", { total: approvalsCount })}
                  </Badge>
                )}
                {activeApproval.command && !activeApproval.command.includes("\n") && (
                  <code className="min-w-0 truncate rounded-md bg-[var(--ai4j-surface-0)]/85 px-2 py-0.5 font-mono text-[11.5px] text-[var(--ai4j-text-secondary)]">
                    {activeApproval.command}
                  </code>
                )}
              </div>
              <div className="flex shrink-0 items-center gap-1.5">
                <Button variant="primary" size="sm" onClick={() => handleDecisionClick("allow")}>
                  {t("tools.approvalAllowKey")}
                </Button>
                <Button variant="outline" size="sm" onClick={() => handleDecisionClick("always")}>
                  {t("tools.approvalAlwaysKey")}
                </Button>
                <Button
                  variant="destructive"
                  size="sm"
                  onClick={() => handleDecisionClick("reject")}
                >
                  {t("tools.approvalDenyKey")}
                </Button>
              </div>
            </div>
            {activeApproval.command && activeApproval.command.includes("\n") && (
              <pre className="mt-2 max-h-28 overflow-auto rounded-lg bg-[var(--ai4j-surface-0)]/85 px-2.5 py-1.5 font-mono text-[11.5px] text-[var(--ai4j-text-secondary)]">
                {activeApproval.command}
              </pre>
            )}
          </div>
        )
      })()}

      {/* Active User Clarification Question Card */}
      {activeQuestion && (
        <div className="rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-accent-soft)] px-4 py-3">
          <div className="flex items-center gap-1.5 text-[13px] font-semibold text-[var(--ai4j-text-primary)]">
            <HelpCircle className="h-4 w-4 text-[var(--ai4j-accent)]" />
            <span>{activeQuestion.question}</span>
          </div>
          {activeQuestion.options && activeQuestion.options.length > 0 && (
            <div className="mt-2 flex flex-wrap gap-1.5">
              {activeQuestion.options.map((opt, idx) => (
                <Button
                  key={opt}
                  variant="outline"
                  size="sm"
                  onClick={() => {
                    onAnswerQuestion(activeQuestion.questionId, opt)
                    onChangeQuestionDraft("")
                  }}
                >
                  {idx < 9 && (
                    <span className="mr-1 font-mono text-[10.5px] text-[var(--ai4j-text-dim)]">
                      {idx + 1}
                    </span>
                  )}
                  <span>{opt}</span>
                </Button>
              ))}
            </div>
          )}
          <div className="mt-2 flex items-center gap-2">
            <input
              type="text"
              value={questionDraft}
              onChange={(e) => onChangeQuestionDraft(e.target.value)}
              {...questionIme.compositionProps}
              onKeyDown={(e) => {
                if (questionIme.shouldIgnoreKeyDown(e)) return
                if (e.key === "Enter" && questionDraft.trim()) {
                  onAnswerQuestion(activeQuestion.questionId, questionDraft.trim())
                  onChangeQuestionDraft("")
                }
              }}
              placeholder="或直接输入自定义回复..."
              className="h-8 flex-1 rounded-lg border border-blue-200 bg-white px-3 text-[12.5px] focus:border-blue-400 focus:outline-none dark:border-blue-800 dark:bg-zinc-900"
            />
            <Button
              variant="primary"
              size="sm"
              disabled={!questionDraft.trim()}
              onClick={() => {
                onAnswerQuestion(activeQuestion.questionId, questionDraft.trim())
                onChangeQuestionDraft("")
              }}
            >
              提交
            </Button>
          </div>
        </div>
      )}

      {/* Active Blocking A2UI 1.0 Form Surface (never replaces host-owned Tool Approval above) */}
      {activeA2uiSurface && onA2uiUpdatePath && onA2uiAction && (
        <A2uiSurfaceRenderer
          surface={activeA2uiSurface}
          busyAction={a2uiBusyAction}
          onUpdatePath={onA2uiUpdatePath}
          onAction={onA2uiAction}
          onRpc={onA2uiRpc}
          onOpenFile={onOpenFile}
        />
      )}

      {/* Floating Redo Pill above Composer */}
      {canRedo && (
        <div className="flex justify-center">
          <button
            type="button"
            disabled={redoing || busy}
            onClick={onRedo}
            className="inline-flex items-center gap-1.5 rounded-full border border-blue-200/90 bg-blue-50/85 px-3 py-1 text-[12px] font-medium text-blue-700 shadow-2xs transition-colors hover:bg-blue-100/80 disabled:opacity-50 dark:border-blue-800/70 dark:bg-blue-500/15 dark:text-blue-300 dark:hover:bg-blue-500/25 cursor-pointer"
          >
            {redoing ? (
              <Loader2 className="h-3.5 w-3.5 animate-spin" />
            ) : (
              <Redo2 className="h-3.5 w-3.5" />
            )}
            <span>{redoing ? t("chat.redoing") : t("chat.redoBanner")}</span>
          </button>
        </div>
      )}
    </>
  )
}

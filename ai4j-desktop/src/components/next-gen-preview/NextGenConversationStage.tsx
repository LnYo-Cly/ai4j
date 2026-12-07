import {
  ArrowUp,
  CheckCircle2,
  ChevronDown,
  ChevronRight,
  Cpu,
  FileCode2,
  Mic,
  MicOff,
  RotateCcw,
  Sparkles,
  Terminal,
  Wrench,
} from "lucide-react"
import { useEffect, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { cn } from "@/lib/utils"
import type {
  ActionRailStep,
  DecisionEnvelope,
  PreviewConversationTurn,
  PreviewDiffFile,
  PreviewEvidenceArtifact,
} from "@/types/nextGenPreview"
import { NextGenDecisionCard } from "./NextGenDecisionCard"

interface NextGenConversationStageProps {
  turns: PreviewConversationTurn[]
  decisionsById: Record<string, DecisionEnvelope>
  composerDraft: string
  onComposerDraftChange: (value: string) => void
  onSendMessage: (text: string) => void
  onOpenEvidence: (artifact: PreviewEvidenceArtifact, all: PreviewEvidenceArtifact[]) => void
  onOpenCodeDiff: (files: PreviewDiffFile[]) => void
  onApproveDecision: (decision: DecisionEnvelope, opts?: { autoAllowPeerReadOnly?: boolean }) => void
  onRejectDecision: (decision: DecisionEnvelope) => void
  onFlywheelRework: (decision: DecisionEnvelope) => void
  onUndoL0Edit: (turnId: string) => void
  onPromoteL0ToTask: (turnId: string) => void
}

const ACTION_RAIL_LIMIT = 4

function actionIcon(kind: ActionRailStep["kind"]) {
  if (kind === "edit") return FileCode2
  if (kind === "command") return Terminal
  if (kind === "verify") return CheckCircle2
  if (kind === "delegate") return Cpu
  return Wrench
}

export function NextGenConversationStage({
  turns,
  decisionsById,
  composerDraft,
  onComposerDraftChange,
  onSendMessage,
  onOpenEvidence,
  onOpenCodeDiff,
  onApproveDecision,
  onRejectDecision,
  onFlywheelRework,
  onUndoL0Edit,
  onPromoteL0ToTask,
}: NextGenConversationStageProps) {
  const { t } = useTranslation()
  const [expandedTurns, setExpandedTurns] = useState<Record<string, boolean>>({})
  const [expandedSteps, setExpandedSteps] = useState<Record<string, boolean>>({})
  const [expandedRails, setExpandedRails] = useState<Record<string, boolean>>({})
  const [listeningVoice, setListeningVoice] = useState(false)
  const inputRef = useRef<HTMLTextAreaElement | null>(null)

  useEffect(() => {
    if (composerDraft && inputRef.current) {
      inputRef.current.focus()
    }
  }, [composerDraft])

  const submitDraft = () => {
    const trimmed = composerDraft.trim()
    if (!trimmed) return
    onSendMessage(trimmed)
    onComposerDraftChange("")
  }

  const toggleVoice = () => {
    if (listeningVoice) {
      setListeningVoice(false)
      if (!composerDraft.trim()) {
        onComposerDraftChange("检查当前待验收任务的回归覆盖率并给出结论")
      }
      return
    }
    setListeningVoice(true)
  }

  return (
    <div className="flex min-h-0 flex-1 flex-col overflow-hidden">
      <div className="min-h-0 flex-1 overflow-y-auto px-5 py-5 sm:px-8">
        <div className="mx-auto max-w-3xl space-y-4">
          {turns.length === 0 ? (
            <div className="mt-16 rounded-2xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-8 text-center">
              <div className="mx-auto flex h-10 w-10 items-center justify-center rounded-xl bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]">
                <Sparkles className="h-5 w-5" />
              </div>
              <h3 className="mt-3 text-[15px] font-semibold text-[var(--ai4j-text-primary)]">
                {t("nextGenPreview.chat.emptyTitle")}
              </h3>
              <p className="mx-auto mt-1.5 max-w-md text-[12.5px] leading-relaxed text-[var(--ai4j-text-muted)]">
                {t("nextGenPreview.chat.emptyDesc")}
              </p>
            </div>
          ) : (
            turns.map((turn) => {
              const isTurnCollapsed = turn.completed && !expandedTurns[turn.id]
              const stepsOpen = Boolean(expandedSteps[turn.id])
              const railOpen = Boolean(expandedRails[turn.id])
              const visibleActions = railOpen
                ? turn.actionRail
                : turn.actionRail.slice(0, ACTION_RAIL_LIMIT)
              const overflowCount = Math.max(0, turn.actionRail.length - ACTION_RAIL_LIMIT)
              const linkedDecision = turn.decisionId ? decisionsById[turn.decisionId] : undefined

              if (isTurnCollapsed) {
                return (
                  <button
                    key={turn.id}
                    type="button"
                    data-testid={`collapsed-turn-${turn.id}`}
                    onClick={() =>
                      setExpandedTurns((prev) => ({ ...prev, [turn.id]: true }))
                    }
                    className="flex w-full items-center justify-between gap-3 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3.5 py-2.5 text-left transition-colors hover:border-[var(--ai4j-border-strong)] cursor-pointer"
                  >
                    <div className="flex min-w-0 items-center gap-2">
                      <ChevronRight className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
                      <span className="truncate text-[12.5px] font-medium text-[var(--ai4j-text-primary)]">
                        {turn.userText}
                      </span>
                    </div>
                    <span className="shrink-0 font-mono text-[11px] text-[var(--ai4j-text-dim)]">
                      {t("nextGenPreview.chat.completedSummary", {
                        steps: turn.stepCount,
                        sec: turn.durationSec,
                      })}
                    </span>
                  </button>
                )
              }

              return (
                <article
                  key={turn.id}
                  data-testid={`expanded-turn-${turn.id}`}
                  className="space-y-3"
                >
                  {/* User Message */}
                  <div className="flex items-start justify-between gap-3 rounded-2xl bg-[var(--ai4j-surface-1)] px-4 py-3">
                    <p className="text-[13.5px] leading-relaxed text-[var(--ai4j-text-primary)]">
                      {turn.userText}
                    </p>
                    <div className="flex shrink-0 items-center gap-2">
                      {turn.timestamp && (
                        <span className="text-[11px] text-[var(--ai4j-text-dim)]">
                          {turn.timestamp}
                        </span>
                      )}
                      {turn.completed && (
                        <button
                          type="button"
                          onClick={() =>
                            setExpandedTurns((prev) => ({ ...prev, [turn.id]: false }))
                          }
                          className="text-[11px] text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                        >
                          {t("nextGenPreview.chat.collapseTurn")}
                        </button>
                      )}
                    </div>
                  </div>

                  {/* Collapsible 1-line execution steps pill */}
                  <div className="space-y-2 pl-1">
                    <button
                      type="button"
                      data-testid={`steps-pill-${turn.id}`}
                      onClick={() =>
                        setExpandedSteps((prev) => ({ ...prev, [turn.id]: !prev[turn.id] }))
                      }
                      className="inline-flex items-center gap-1.5 rounded-full border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-1 text-[11.5px] text-[var(--ai4j-text-muted)] transition-colors hover:border-[var(--ai4j-border-strong)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                    >
                      {stepsOpen ? (
                        <ChevronDown className="h-3 w-3" />
                      ) : (
                        <ChevronRight className="h-3 w-3" />
                      )}
                      <CheckCircle2 className="h-3 w-3 text-emerald-500" />
                      <span>
                        {t("nextGenPreview.chat.stepsPill", {
                          sec: turn.durationSec,
                          steps: turn.stepCount,
                        })}
                      </span>
                    </button>

                    {stepsOpen && turn.thinkingSummary && (
                      <div
                        data-testid={`steps-detail-${turn.id}`}
                        className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3.5 py-2.5 text-[12px] leading-relaxed text-[var(--ai4j-text-muted)]"
                      >
                        {turn.thinkingSummary}
                      </div>
                    )}

                    {/* Structured Action Rail (capped at <= 4 lines by default) */}
                    {turn.actionRail.length > 0 && (
                      <div className="space-y-1 border-l-2 border-[var(--ai4j-border-subtle)] pl-3">
                        {visibleActions.map((step, index) => {
                          const Icon = actionIcon(step.kind)
                          return (
                            <div
                              key={`${turn.id}-act-${index}`}
                              className="flex items-center gap-2 text-[12px]"
                            >
                              <Icon className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
                              <span className="font-medium text-[var(--ai4j-text-primary)]">
                                {step.label}
                              </span>
                              {step.detail && (
                                <span className="truncate text-[var(--ai4j-text-dim)]">
                                  · {step.detail}
                                </span>
                              )}
                            </div>
                          )
                        })}
                        {overflowCount > 0 && (
                          <button
                            type="button"
                            onClick={() =>
                              setExpandedRails((prev) => ({
                                ...prev,
                                [turn.id]: !prev[turn.id],
                              }))
                            }
                            className="inline-flex items-center gap-1 pt-0.5 text-[11.5px] font-medium text-[var(--ai4j-accent)] hover:underline cursor-pointer"
                          >
                            <span>
                              {railOpen
                                ? t("nextGenPreview.chat.hideActions")
                                : t("nextGenPreview.chat.moreActions", { count: overflowCount })}
                            </span>
                          </button>
                        )}
                      </div>
                    )}

                    {/* Concise Human Conclusion */}
                    {turn.conclusion && (
                      <div className="pt-1 text-[13.5px] leading-relaxed text-[var(--ai4j-text-primary)]">
                        {turn.conclusion}
                      </div>
                    )}

                    {/* L0 Quick Edit inline controls (zero forced Task) */}
                    {turn.l0QuickEdit && (
                      <div className="flex flex-wrap items-center justify-between gap-2 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-2 text-[12px]">
                        <div className="flex items-center gap-2">
                          <Badge variant="default">{t("nextGenPreview.chat.l0Badge")}</Badge>
                          <span className="font-mono text-[11.5px] text-[var(--ai4j-text-muted)]">
                            {turn.l0QuickEdit.fileSummary}
                          </span>
                        </div>
                        <div className="flex items-center gap-1.5">
                          <Button
                            size="sm"
                            variant="ghost"
                            disabled={turn.l0QuickEdit.undone}
                            onClick={() => onUndoL0Edit(turn.id)}
                          >
                            <RotateCcw className="h-3 w-3" />
                            <span>
                              {turn.l0QuickEdit.undone
                                ? t("nextGenPreview.chat.l0Undone")
                                : t("nextGenPreview.chat.l0Undo")}
                            </span>
                          </Button>
                          <Button
                            size="sm"
                            variant="outline"
                            disabled={Boolean(turn.l0QuickEdit.promotedTaskId)}
                            onClick={() => onPromoteL0ToTask(turn.id)}
                          >
                            <span>
                              {turn.l0QuickEdit.promotedTaskId
                                ? t("nextGenPreview.chat.l0Promoted", {
                                    id: turn.l0QuickEdit.promotedTaskId,
                                  })
                                : t("nextGenPreview.chat.l0Promote")}
                            </span>
                          </Button>
                        </div>
                      </div>
                    )}

                    {/* Inline Evidence-First Decision Card */}
                    {linkedDecision && (
                      <div className="pt-1">
                        <NextGenDecisionCard
                          decision={linkedDecision}
                          onOpenEvidence={onOpenEvidence}
                          onOpenCodeDiff={onOpenCodeDiff}
                          onApprove={onApproveDecision}
                          onReject={onRejectDecision}
                          onFlywheelRework={onFlywheelRework}
                        />
                      </div>
                    )}
                  </div>
                </article>
              )
            })
          )}
        </div>
      </div>

      {/* Bottom Typeless-ready Composer */}
      <div className="shrink-0 border-t border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] px-5 py-3 sm:px-8">
        <div className="mx-auto max-w-3xl">
          <div className="flex items-end gap-2 rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-3 py-2 focus-within:border-[var(--ai4j-accent)]">
            <button
              type="button"
              data-testid="nextgen-voice-btn"
              onClick={toggleVoice}
              title={
                listeningVoice
                  ? t("nextGenPreview.chat.voiceListening")
                  : t("nextGenPreview.chat.voiceHint")
              }
              className={cn(
                "flex h-8 w-8 shrink-0 items-center justify-center rounded-xl transition-colors cursor-pointer",
                listeningVoice
                  ? "bg-rose-500/15 text-rose-500"
                  : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
              )}
            >
              {listeningVoice ? <MicOff className="h-4 w-4" /> : <Mic className="h-4 w-4" />}
            </button>
            <textarea
              ref={inputRef}
              rows={2}
              data-testid="nextgen-composer-input"
              value={composerDraft}
              onChange={(e) => onComposerDraftChange(e.target.value)}
              onKeyDown={(e) => {
                if (e.key === "Enter" && !e.shiftKey) {
                  e.preventDefault()
                  submitDraft()
                }
              }}
              placeholder={
                listeningVoice
                  ? t("nextGenPreview.chat.voiceListening")
                  : t("nextGenPreview.chat.composerPlaceholder")
              }
              className="max-h-36 min-h-[40px] flex-1 resize-none bg-transparent py-1.5 text-[13px] leading-relaxed text-[var(--ai4j-text-primary)] outline-none placeholder:text-[var(--ai4j-text-dim)]"
            />
            <Button
              size="sm"
              data-testid="nextgen-composer-send"
              disabled={!composerDraft.trim()}
              onClick={submitDraft}
              className="h-8 rounded-xl px-3"
            >
              <ArrowUp className="h-3.5 w-3.5" />
              <span>{t("nextGenPreview.chat.send")}</span>
            </Button>
          </div>
        </div>
      </div>
    </div>
  )
}

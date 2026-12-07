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
  ShieldCheck,
  Sparkles,
  Terminal,
  Wrench,
} from "lucide-react"
import type React from "react"
import { useEffect, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import { MarkdownRenderer } from "@/components/ai/MarkdownRenderer"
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
  isLiveProject?: boolean
  liveChatCanvas?: React.ReactNode
  pendingProjectDecisions?: DecisionEnvelope[]
  turns: PreviewConversationTurn[]
  decisionsById: Record<string, DecisionEnvelope>
  composerDraft: string
  onComposerDraftChange: (value: string) => void
  onSendMessage: (text: string) => void
  onOpenEvidence: (artifact: PreviewEvidenceArtifact, all: PreviewEvidenceArtifact[]) => void
  onOpenCodeDiff: (files: PreviewDiffFile[]) => void
  onApproveDecision: (
    decision: DecisionEnvelope,
    opts?: { autoAllowPeerReadOnly?: boolean; replyText?: string },
  ) => void
  onRejectDecision: (decision: DecisionEnvelope) => void
  onFlywheelRework: (decision: DecisionEnvelope) => void
  onUndoL0Edit: (turnId: string) => void
  onPromoteL0ToTask: (turnId: string) => void
}

function actionIcon(kind: ActionRailStep["kind"]) {
  if (kind === "edit") return FileCode2
  if (kind === "command") return Terminal
  if (kind === "verify") return CheckCircle2
  if (kind === "delegate") return Cpu
  return Wrench
}

export function NextGenConversationStage({
  isLiveProject = false,
  liveChatCanvas,
  pendingProjectDecisions = [],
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
  const [liveDecisionsExpanded, setLiveDecisionsExpanded] = useState(false)
  const [listeningVoice, setListeningVoice] = useState(false)
  const inputRef = useRef<HTMLTextAreaElement | null>(null)

  useEffect(() => {
    if (composerDraft && inputRef.current) {
      inputRef.current.focus()
    }
  }, [composerDraft])

  // On live workspace projects, preserve 100% of Classic's beloved ChatMessageStream + Floating Composer
  if (isLiveProject && liveChatCanvas) {
    return (
      <div className="flex min-h-0 flex-1 flex-col overflow-hidden">
        {pendingProjectDecisions.length > 0 && (
          <div className="shrink-0 border-b border-[var(--ai4j-border-subtle)] px-6 py-2">
            <div className="mx-auto max-w-3xl">
              <button
                type="button"
                onClick={() => setLiveDecisionsExpanded((v) => !v)}
                className="flex w-full items-center justify-between gap-2 text-left text-[12px] text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
              >
                <span className="inline-flex items-center gap-2 font-medium text-[var(--ai4j-text-primary)]">
                  <ShieldCheck className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
                  <span>
                    {pendingProjectDecisions.length} 项待验收证据 / 决策
                  </span>
                </span>
                <span className="inline-flex items-center gap-1 text-[11.5px] text-[var(--ai4j-text-dim)]">
                  <span>{liveDecisionsExpanded ? t("nextGenPreview.chat.collapseTurn") : t("nextGenPreview.chat.expandTurn")}</span>
                  {liveDecisionsExpanded ? (
                    <ChevronDown className="h-3.5 w-3.5" />
                  ) : (
                    <ChevronRight className="h-3.5 w-3.5" />
                  )}
                </span>
              </button>
              {liveDecisionsExpanded && (
                <div className="mt-2 divide-y divide-[var(--ai4j-border-subtle)] border-t border-[var(--ai4j-border-subtle)]">
                  {pendingProjectDecisions.map((dec) => (
                    <NextGenDecisionCard
                      key={dec.id}
                      compact
                      surface="feed"
                      decision={dec}
                      onOpenEvidence={onOpenEvidence}
                      onOpenCodeDiff={onOpenCodeDiff}
                      onApprove={onApproveDecision}
                      onReject={onRejectDecision}
                      onFlywheelRework={onFlywheelRework}
                    />
                  ))}
                </div>
              )}
            </div>
          </div>
        )}
        {liveChatCanvas}
      </div>
    )
  }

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
      <div className="min-h-0 flex-1 overflow-y-auto px-6 py-6">
        <div className="mx-auto max-w-[760px] space-y-8">
          {turns.length === 0 ? (
            <div className="mt-20 text-center">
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
              const isAssistantCollapsed = turn.completed && !expandedTurns[turn.id]
              const stepsOpen = Boolean(expandedSteps[turn.id])
              const linkedDecision = turn.decisionId ? decisionsById[turn.decisionId] : undefined

              return (
                <article key={turn.id} className="space-y-4">
                  {/* Native Classic-style Right-Aligned User Bubble */}
                  <div className="flex flex-col items-end">
                    <div className="min-w-0 max-w-[82%] rounded-2xl bg-[var(--ai4j-surface-2)] px-4 py-2.5 text-[14px] leading-relaxed text-[var(--ai4j-text-primary)] whitespace-pre-wrap break-words">
                      {turn.userText}
                    </div>
                  </div>

                  {/* Older Completed Assistant Turn: Gentle 1-line Fold (click to expand full native prose) */}
                  {isAssistantCollapsed ? (
                    <button
                      type="button"
                      data-testid={`collapsed-turn-${turn.id}`}
                      onClick={() =>
                        setExpandedTurns((prev) => ({ ...prev, [turn.id]: true }))
                      }
                      className="group flex w-full items-center justify-between gap-3 rounded-xl px-2.5 py-1.5 text-left text-[12.5px] text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-surface-1)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                    >
                      <span className="flex min-w-0 items-center gap-2">
                        <ChevronRight className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)] transition-transform group-hover:translate-x-0.5" />
                        <span className="truncate">{turn.conclusion}</span>
                      </span>
                      <span className="shrink-0 font-mono text-[11px] text-[var(--ai4j-text-dim)]">
                        {t("nextGenPreview.chat.completedSummary", {
                          steps: turn.stepCount,
                          sec: turn.durationSec,
                        })}
                      </span>
                    </button>
                  ) : (
                    <div
                      data-testid={`expanded-turn-${turn.id}`}
                      className="space-y-3"
                    >
                      {/* Quiet Classic-style ThoughtChainGroup Chevron (thinking & tools folded cleanly by default) */}
                      <div className="flex items-center justify-between gap-2">
                        <button
                          type="button"
                          data-testid={`steps-pill-${turn.id}`}
                          onClick={() =>
                            setExpandedSteps((prev) => ({ ...prev, [turn.id]: !prev[turn.id] }))
                          }
                          className="inline-flex items-center gap-1.5 rounded-lg py-0.5 text-[12.5px] text-[var(--ai4j-text-muted)] transition-colors hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                        >
                          {stepsOpen ? (
                            <ChevronDown className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" />
                          ) : (
                            <ChevronRight className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" />
                          )}
                          <span>
                            {t("nextGenPreview.chat.stepsPill", {
                              sec: turn.durationSec,
                              steps: turn.stepCount,
                            })}
                          </span>
                        </button>
                        {turn.completed && (
                          <button
                            type="button"
                            onClick={() =>
                              setExpandedTurns((prev) => ({ ...prev, [turn.id]: false }))
                            }
                            className="text-[11px] text-[var(--ai4j-text-dim)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                          >
                            {t("nextGenPreview.chat.collapseTurn")}
                          </button>
                        )}
                      </div>

                      {stepsOpen && (
                        <div
                          data-testid={`steps-detail-${turn.id}`}
                          className="space-y-2 border-l-2 border-[var(--ai4j-border-subtle)] pl-3.5 text-[12.5px] text-[var(--ai4j-text-muted)]"
                        >
                          {turn.thinkingSummary && (
                            <p className="leading-relaxed">{turn.thinkingSummary}</p>
                          )}
                          {turn.actionRail.length > 0 && (
                            <div className="space-y-1">
                              {turn.actionRail.map((step, index) => {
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
                            </div>
                          )}
                        </div>
                      )}

                      {/* Native Open-Canvas Markdown Prose */}
                      {turn.conclusion && (
                        <div className="text-[14px] leading-[1.7] text-[var(--ai4j-text-primary)]">
                          <MarkdownRenderer content={turn.conclusion} />
                        </div>
                      )}

                      {/* L0 Quick Edit inline controls (slim hairline strip, no box) */}
                      {turn.l0QuickEdit && (
                        <div className="flex flex-wrap items-center justify-between gap-2 border-l-2 border-[var(--ai4j-border-strong)] py-0.5 pl-3 text-[12px]">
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
                  )}
                </article>
              )
            })
          )}
        </div>
      </div>

      {/* Native Floating Rounded-2xl Composer Card (matching Classic's borderless open bottom) */}
      <div className="shrink-0 px-4 pt-1 pb-4 sm:px-6">
        <div className="mx-auto max-w-[792px]">
          <div className="flex items-end gap-2 rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-3.5 py-2.5 shadow-[0_2px_12px_rgba(15,23,42,0.04)] transition-colors focus-within:border-[var(--ai4j-border-strong)]">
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
              className="max-h-36 min-h-[40px] flex-1 resize-none bg-transparent py-1.5 text-[13.5px] leading-relaxed text-[var(--ai4j-text-primary)] outline-none placeholder:text-[var(--ai4j-text-dim)]"
            />
            <Button
              size="sm"
              variant="default"
              data-testid="nextgen-composer-send"
              disabled={!composerDraft.trim()}
              onClick={submitDraft}
              className="h-8 w-8 rounded-xl p-0"
              title={t("nextGenPreview.chat.send")}
            >
              <ArrowUp className="h-4 w-4" />
            </Button>
          </div>
        </div>
      </div>
    </div>
  )
}

import {
  ArrowDown,
  ArrowUp,
  Check,
  Copy,
  CornerDownLeft,
  Edit3,
  MessageSquareQuote,
  RefreshCw,
  RotateCcw,
  Square,
  Trash2,
} from "lucide-react"
import { useEffect, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { MarkdownRenderer } from "@/components/ai/MarkdownRenderer"
import {
  QuoteChipList,
  QuotedTurnCard,
  SelectionQuoteToolbar,
  SIDE_QUESTION_SHORTCUT_LABEL,
} from "@/components/ai/SelectionQuoteToolbar"
import { Shimmer } from "@/components/ai/Shimmer"
import { useImeGuard } from "@/hooks/useImeGuard"
import { useSmartScrollPinning } from "@/hooks/useSmartScrollPinning"
import { cn, formatDuration } from "@/lib/utils"
import type { QuotedSnippet, SideQuestionTurn } from "@/types"

interface SideQuestionPanelProps {
  client: DesktopDaemonClient
  connected: boolean
  activeModel?: string
  turns: SideQuestionTurn[]
  onChangeTurns: (updater: (prev: SideQuestionTurn[]) => SideQuestionTurn[]) => void
  pendingQuote: QuotedSnippet | null
  onClearPendingQuote: () => void
  mainContextExcerpt: string
  onPromoteToMainChat: (text: string) => void
  onQuoteToMain?: (text: string) => void
  onQuoteToSide?: (text: string) => void
  onOpenFile?: (path: string, opts?: { startLine?: number; endLine?: number }) => void
  focusSignal?: number
}

function nowTime(): string {
  const d = new Date()
  return `${String(d.getHours()).padStart(2, "0")}:${String(d.getMinutes()).padStart(2, "0")}`
}

export function SideQuestionPanel({
  client,
  connected,
  activeModel,
  turns,
  onChangeTurns,
  pendingQuote,
  onClearPendingQuote,
  mainContextExcerpt,
  onPromoteToMainChat,
  onQuoteToMain,
  onQuoteToSide,
  onOpenFile,
  focusSignal = 0,
}: SideQuestionPanelProps) {
  const { t } = useTranslation()
  const [draft, setDraft] = useState("")
  const [loading, setLoading] = useState(false)
  const [copiedId, setCopiedId] = useState<string | null>(null)
  const {
    scrollRef,
    contentRef,
    isPinned,
    snapToBottomIfPinned,
    pinToBottom,
    scrollHandlers,
  } = useSmartScrollPinning()
  const draftIme = useImeGuard()
  const inputRef = useRef<HTMLTextAreaElement | null>(null)
  const abortRef = useRef<AbortController | null>(null)

  const lastTurnTextLen = turns[turns.length - 1]?.text.length ?? 0
  useEffect(() => {
    snapToBottomIfPinned()
  }, [turns.length, lastTurnTextLen, loading, snapToBottomIfPinned])

  useEffect(() => {
    if (focusSignal > 0 || pendingQuote) {
      window.requestAnimationFrame(() => {
        inputRef.current?.focus()
      })
    }
  }, [focusSignal, pendingQuote])

  useEffect(() => {
    return () => {
      abortRef.current?.abort()
    }
  }, [])

  useEffect(() => {
    const el = inputRef.current
    if (!el) return
    el.style.height = "auto"
    el.style.height = `${Math.min(el.scrollHeight, 128)}px`
  }, [draft])

  const handleCopy = (id: string, text: string) => {
    void navigator.clipboard?.writeText(text)
    setCopiedId(id)
    window.setTimeout(() => setCopiedId((cur) => (cur === id ? null : cur)), 1500)
  }

  const handleStopStreaming = () => {
    abortRef.current?.abort()
    abortRef.current = null
    setLoading(false)
    onChangeTurns((prev) =>
      prev.map((turnItem) =>
        turnItem.streaming
          ? {
              ...turnItem,
              streaming: false,
              text: turnItem.text || t("sideQuestion.stoppedText"),
            }
          : turnItem,
      ),
    )
  }

  const submitQuestion = async (
    overrideQuestion?: string,
    overrideQuote?: string,
    options?: { replaceTrailingAssistant?: boolean },
  ) => {
    const question = (overrideQuestion ?? draft).trim()
    if (!question || loading) return
    const activeQuote = overrideQuote !== undefined ? overrideQuote : pendingQuote?.text
    if (!overrideQuestion) {
      setDraft("")
      if (inputRef.current) {
        inputRef.current.value = ""
        inputRef.current.style.height = "auto"
      }
    }
    if (overrideQuote === undefined && pendingQuote) {
      onClearPendingQuote()
    }

    const baseTurns = options?.replaceTrailingAssistant
      ? turns.slice(0, Math.max(0, turns.length - 1))
      : turns
    const historyPayload = baseTurns
      .filter((turnItem) => !turnItem.error && !turnItem.streaming && turnItem.text.trim().length > 0)
      .slice(-10)
      .map((turnItem) => ({ role: turnItem.role, text: turnItem.text }))

    const stamp = nowTime()
    const assistantId = `sq-a-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`
    if (!options?.replaceTrailingAssistant) {
      const userTurnId = `sq-u-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`
      onChangeTurns((prev) => [
        ...prev,
        {
          id: userTurnId,
          role: "user",
          text: question,
          quote: activeQuote,
          createdAt: stamp,
        },
        {
          id: assistantId,
          role: "assistant",
          text: "",
          model: activeModel,
          streaming: true,
          createdAt: stamp,
        },
      ])
    } else {
      onChangeTurns(() => [
        ...baseTurns,
        {
          id: assistantId,
          role: "assistant",
          text: "",
          model: activeModel,
          streaming: true,
          createdAt: stamp,
        },
      ])
    }
    pinToBottom()

    if (!connected) {
      onChangeTurns((prev) =>
        prev.map((turnItem) =>
          turnItem.id === assistantId
            ? {
                ...turnItem,
                streaming: false,
                error: t("sideQuestion.disconnectedError"),
              }
            : turnItem,
        ),
      )
      return
    }

    const controller = new AbortController()
    abortRef.current = controller
    setLoading(true)
    try {
      const res = await client.askSideQuestionStream(
        {
          question,
          quote: activeQuote,
          contextExcerpt: mainContextExcerpt || undefined,
          history: historyPayload,
        },
        {
          onDelta: (chunk) => {
            if (!chunk) return
            onChangeTurns((prev) =>
              prev.map((turnItem) =>
                turnItem.id === assistantId ? { ...turnItem, text: turnItem.text + chunk } : turnItem,
              ),
            )
          },
        },
        controller.signal,
      )
      onChangeTurns((prev) =>
        prev.map((turnItem) =>
          turnItem.id === assistantId
            ? {
                ...turnItem,
                text: res.answer || turnItem.text || t("sideQuestion.emptyAnswer"),
                model: res.model || turnItem.model,
                durationMs: res.durationMs,
                inputTokens: res.inputTokens,
                outputTokens: res.outputTokens,
                streaming: false,
              }
            : turnItem,
        ),
      )
    } catch (err) {
      const isAbort = err instanceof DOMException && err.name === "AbortError"
      if (isAbort) {
        onChangeTurns((prev) =>
          prev.map((turnItem) =>
            turnItem.id === assistantId
              ? { ...turnItem, streaming: false, text: turnItem.text || t("sideQuestion.stoppedText") }
              : turnItem,
          ),
        )
      } else {
        onChangeTurns((prev) =>
          prev.map((turnItem) =>
            turnItem.id === assistantId
              ? {
                  ...turnItem,
                  streaming: false,
                  error: err instanceof Error ? err.message : String(err),
                }
              : turnItem,
          ),
        )
      }
    } finally {
      if (abortRef.current === controller) abortRef.current = null
      setLoading(false)
      window.requestAnimationFrame(() => inputRef.current?.focus())
    }
  }

  return (
    <div className="flex h-full min-h-0 flex-col bg-[var(--ai4j-surface-0)]">
      {/* Subtle Top Strip */}
      <div className="flex shrink-0 items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] px-4 py-2">
        <div className="flex min-w-0 items-center gap-2">
          <MessageSquareQuote className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" />
          <span className="truncate text-[12.5px] font-medium text-[var(--ai4j-text-primary)]">
            {t("sideQuestion.title")}
          </span>
          <span className="hidden rounded-full bg-[var(--ai4j-surface-2)] px-2 py-0.5 text-[10.5px] text-[var(--ai4j-text-muted)] sm:inline-block">
            {t("sideQuestion.notSavedBadge")}
          </span>
        </div>
        {turns.length > 0 && (
          <button
            type="button"
            onClick={() => {
              if (loading) handleStopStreaming()
              onChangeTurns(() => [])
            }}
            title={t("sideQuestion.clearTitle")}
            className="inline-flex shrink-0 items-center gap-1 rounded-md px-1.5 py-1 text-[11px] text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
          >
            <Trash2 className="h-3 w-3" />
            <span>{t("sideQuestion.clear")}</span>
          </button>
        )}
      </div>

      {(onQuoteToMain || onQuoteToSide) && (
        <SelectionQuoteToolbar
          containerRef={scrollRef}
          onQuote={(text) => onQuoteToMain?.(text)}
          onSideQuestion={(text) => onQuoteToSide?.(text)}
        />
      )}

      {/* Scrollable Transcript */}
      <div className="relative flex min-h-0 flex-1 flex-col">
        <div ref={scrollRef} {...scrollHandlers} className="min-h-0 flex-1 overflow-y-auto px-5 py-5">
          <div ref={contentRef} className={turns.length === 0 ? "h-full" : undefined}>
            {turns.length === 0 ? (
              <div className="flex h-full flex-col items-center justify-center px-3 py-8 text-center">
                <div className="mb-3 flex h-10 w-10 items-center justify-center rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] text-[var(--ai4j-accent)]">
                  <MessageSquareQuote className="h-4.5 w-4.5" />
                </div>
                <div className="text-[15px] font-semibold tracking-tight text-[var(--ai4j-text-primary)]">
                  {t("sideQuestion.title")}
                </div>
                <p className="mt-1.5 max-w-[310px] text-[12.5px] leading-relaxed text-[var(--ai4j-text-muted)]">
                  {t("sideQuestion.emptyDescPrefix")}
                  <kbd className="rounded border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-1 py-0.5 font-sans text-[10.5px] text-[var(--ai4j-text-secondary)]">
                    {SIDE_QUESTION_SHORTCUT_LABEL}
                  </kbd>
                  {t("sideQuestion.emptyDescSuffix")}
                </p>
                <div className="mt-4 flex flex-wrap justify-center gap-1.5">
                  {[t("sideQuestion.sample1"), t("sideQuestion.sample2")].map((sample) => (
                    <button
                      key={sample}
                      type="button"
                      onClick={() => void submitQuestion(sample)}
                      className="rounded-full border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-3 py-1 text-[11.5px] text-[var(--ai4j-text-secondary)] transition-colors hover:border-[var(--ai4j-border-strong)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                    >
                      {sample}
                    </button>
                  ))}
                </div>
              </div>
            ) : (
              <div className="space-y-6">
                {turns.map((turn, idx) => {
                  const copied = copiedId === turn.id

                  if (turn.role === "user") {
                    return (
                      <div key={turn.id} className="group flex flex-col items-end gap-1.5">
                        {turn.quote && <QuotedTurnCard quote={turn.quote} compact />}
                        <div className="min-w-0 max-w-[86%] rounded-2xl bg-[var(--ai4j-surface-2)] px-4 py-2.5 text-[13.5px] leading-relaxed text-[var(--ai4j-text-primary)] whitespace-pre-wrap break-words [overflow-wrap:anywhere]">
                          {turn.text}
                        </div>
                        <div className="flex items-center justify-end gap-1 opacity-0 transition-opacity group-hover:opacity-100 focus-within:opacity-100">
                          <button
                            type="button"
                            onClick={() => handleCopy(turn.id, turn.text)}
                            className="inline-flex items-center gap-1 rounded-md px-1.5 py-0.5 text-[11px] text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                          >
                            {copied ? <Check className="h-3 w-3 text-emerald-500" /> : <Copy className="h-3 w-3" />}
                            <span>{copied ? t("sideQuestion.copied") : t("sideQuestion.copy")}</span>
                          </button>
                          <button
                            type="button"
                            onClick={() => {
                              setDraft(turn.text)
                              window.requestAnimationFrame(() => inputRef.current?.focus())
                            }}
                            className="inline-flex items-center gap-1 rounded-md px-1.5 py-0.5 text-[11px] text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                          >
                            <Edit3 className="h-3 w-3" />
                            <span>{t("sideQuestion.editResend")}</span>
                          </button>
                        </div>
                      </div>
                    )
                  }

                  const prevUser = idx > 0 && turns[idx - 1]?.role === "user" ? turns[idx - 1] : null
                  const isLatestAssistant = idx === turns.length - 1

                  if (turn.error) {
                    return (
                      <div key={turn.id} className="space-y-2">
                        <div className="flex items-center gap-2 text-[12.5px] text-[var(--ai4j-danger)]">
                          <span className="leading-relaxed">{turn.error}</span>
                          {prevUser && (
                            <button
                              type="button"
                              onClick={() =>
                                void submitQuestion(prevUser.text, prevUser.quote, {
                                  replaceTrailingAssistant: isLatestAssistant,
                                })
                              }
                              className="inline-flex shrink-0 items-center gap-1 rounded-md border border-rose-500/30 bg-[var(--ai4j-danger-soft)] px-2 py-0.5 text-[11px] font-medium text-[var(--ai4j-danger)] hover:opacity-85 cursor-pointer"
                            >
                              <RotateCcw className="h-3 w-3" />
                              <span>{t("sideQuestion.retry")}</span>
                            </button>
                          )}
                        </div>
                      </div>
                    )
                  }

                  return (
                    <div key={turn.id} className="group space-y-2">
                      {turn.text ? (
                        <div className="text-[13.5px] text-[var(--ai4j-text-primary)]">
                          <MarkdownRenderer content={turn.text} onOpenFile={onOpenFile} />
                        </div>
                      ) : turn.streaming ? (
                        <div className="flex items-center gap-2 py-1 text-[13px] text-[var(--ai4j-text-muted)]">
                          <Shimmer duration={1.8}>{t("sideQuestion.thinking")}</Shimmer>
                        </div>
                      ) : null}

                      {!turn.streaming && turn.text && (
                        <div
                          className={cn(
                            "flex flex-wrap items-center justify-between gap-2 pt-0.5 text-[11px] text-[var(--ai4j-text-dim)] transition-opacity",
                            isLatestAssistant ? "opacity-100" : "opacity-70 group-hover:opacity-100",
                          )}
                        >
                          <div className="flex items-center gap-1">
                            <button
                              type="button"
                              onClick={() => handleCopy(turn.id, turn.text)}
                              title={t("sideQuestion.copyReply")}
                              className="inline-flex items-center gap-1 rounded-md px-1.5 py-0.5 text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                            >
                              {copied ? <Check className="h-3.5 w-3.5 text-emerald-500" /> : <Copy className="h-3.5 w-3.5" />}
                              <span>{copied ? t("sideQuestion.copied") : t("sideQuestion.copy")}</span>
                            </button>
                            {prevUser && isLatestAssistant && !loading && (
                              <button
                                type="button"
                                onClick={() =>
                                  void submitQuestion(prevUser.text, prevUser.quote, {
                                    replaceTrailingAssistant: true,
                                  })
                                }
                                title={t("sideQuestion.regenerate")}
                                className="inline-flex items-center gap-1 rounded-md px-1.5 py-0.5 text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                              >
                                <RefreshCw className="h-3 w-3" />
                                <span>{t("sideQuestion.retry")}</span>
                              </button>
                            )}
                            <button
                              type="button"
                              onClick={() => onPromoteToMainChat(turn.text)}
                              title={t("sideQuestion.promoteTitle")}
                              className="inline-flex items-center gap-1 rounded-md px-1.5 py-0.5 text-[var(--ai4j-accent)] transition-colors hover:bg-[var(--ai4j-accent-soft)] cursor-pointer"
                            >
                              <CornerDownLeft className="h-3 w-3" />
                              <span>{t("sideQuestion.promote")}</span>
                            </button>
                          </div>
                          <span className="truncate font-mono text-[10.5px] text-[var(--ai4j-text-dim)]">
                            {turn.model || activeModel || "side-chat"}
                            {turn.durationMs ? ` · ${formatDuration(turn.durationMs)}` : ""}
                          </span>
                        </div>
                      )}
                    </div>
                  )
                })}
              </div>
            )}
          </div>
        </div>
        {!isPinned && turns.length > 0 && (
          <button
            type="button"
            onClick={() => pinToBottom({ smooth: true })}
            title={t("sideQuestion.scrollToBottom")}
            className="absolute bottom-3 left-1/2 z-20 inline-flex -translate-x-1/2 items-center gap-1 rounded-full border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-overlay)] px-2.5 py-1 text-[11.5px] font-medium text-[var(--ai4j-text-secondary)] shadow-md backdrop-blur-xs transition hover:text-[var(--ai4j-text-primary)] cursor-pointer"
          >
            <ArrowDown className="h-3 w-3" />
            <span>{t("sideQuestion.scrollToBottom")}</span>
          </button>
        )}
      </div>

      {/* Elevated Composer Card */}
      <div className="shrink-0 bg-[var(--ai4j-surface-0)] px-4 pt-2 pb-3.5">
        <div className="relative w-full rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-3.5 pt-2.5 pb-2 shadow-[var(--ai4j-shadow-sm)] transition-all focus-within:border-[var(--ai4j-accent)] focus-within:ring-2 focus-within:ring-[var(--ai4j-accent-soft)]">
          {pendingQuote && (
            <QuoteChipList quotes={[pendingQuote]} onRemove={onClearPendingQuote} compact />
          )}
          <textarea
            ref={inputRef}
            rows={1}
            data-focus-ring="none"
            value={draft}
            onChange={(e) => {
              const next = e.target.value
              setDraft(next === "\n" && draft === "" ? "" : next)
            }}
            {...draftIme.compositionProps}
            onKeyDown={(e) => {
              if (draftIme.shouldIgnoreKeyDown(e)) return
              if (e.key === "Enter" && !e.shiftKey) {
                e.preventDefault()
                e.stopPropagation()
                void submitQuestion()
              } else if (e.key === "Escape" && !draft && pendingQuote) {
                e.preventDefault()
                onClearPendingQuote()
              }
            }}
            placeholder={
              pendingQuote
                ? t("sideQuestion.placeholderQuoted")
                : t("sideQuestion.placeholderDefault")
            }
            className="max-h-32 min-h-[24px] w-full resize-none bg-transparent text-[13.5px] leading-relaxed text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] focus:outline-none"
          />
          <div className="mt-2 flex items-center justify-between gap-2">
            <div className="flex min-w-0 items-center gap-2 text-[11px] text-[var(--ai4j-text-dim)]">
              <span className="inline-flex shrink-0 items-center gap-1 rounded-md bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 text-[10.5px] font-medium text-[var(--ai4j-text-muted)]">
                {t("sideQuestion.readOnlyBadge")}
              </span>
              {activeModel && (
                <span className="truncate font-mono text-[11px] text-[var(--ai4j-text-muted)]">
                  {activeModel}
                </span>
              )}
            </div>
            {loading ? (
              <button
                type="button"
                onClick={handleStopStreaming}
                title={t("sideQuestion.stopTitle")}
                className="flex h-7 w-7 shrink-0 items-center justify-center rounded-full bg-rose-500 text-white transition-colors hover:bg-rose-600 cursor-pointer"
              >
                <Square className="h-3 w-3 fill-current" />
              </button>
            ) : (
              <button
                type="button"
                disabled={!draft.trim()}
                onClick={() => void submitQuestion()}
                title={t("sideQuestion.sendTitle")}
                className={cn(
                  "flex h-7 w-7 shrink-0 items-center justify-center rounded-full transition-colors cursor-pointer",
                  draft.trim()
                    ? "bg-[var(--ai4j-accent)] text-[var(--ai4j-accent-fg)] hover:bg-[var(--ai4j-accent-hover)]"
                    : "bg-[var(--ai4j-surface-2)] text-[var(--ai4j-text-dim)] cursor-not-allowed",
                )}
              >
                <ArrowUp className="h-3.5 w-3.5" />
              </button>
            )}
          </div>
        </div>
      </div>
    </div>
  )
}

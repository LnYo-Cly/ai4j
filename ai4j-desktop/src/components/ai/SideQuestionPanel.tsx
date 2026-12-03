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

  // Auto-resize textarea just like main Composer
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
      prev.map((t) =>
        t.streaming
          ? {
              ...t,
              streaming: false,
              text: t.text || "（已手动停止生成）",
            }
          : t,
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
      .filter((t) => !t.error && !t.streaming && t.text.trim().length > 0)
      .slice(-10)
      .map((t) => ({ role: t.role, text: t.text }))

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
        prev.map((t) =>
          t.id === assistantId
            ? {
                ...t,
                streaming: false,
                error: "当前未连接本地 ai4j-cli Daemon，无法调用模型回答旁白提问。",
              }
            : t,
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
              prev.map((t) => (t.id === assistantId ? { ...t, text: t.text + chunk } : t)),
            )
          },
        },
        controller.signal,
      )
      onChangeTurns((prev) =>
        prev.map((t) =>
          t.id === assistantId
            ? {
                ...t,
                text: res.answer || t.text || "（无返回内容）",
                model: res.model || t.model,
                durationMs: res.durationMs,
                inputTokens: res.inputTokens,
                outputTokens: res.outputTokens,
                streaming: false,
              }
            : t,
        ),
      )
    } catch (err) {
      const isAbort = err instanceof DOMException && err.name === "AbortError"
      if (isAbort) {
        onChangeTurns((prev) =>
          prev.map((t) =>
            t.id === assistantId
              ? { ...t, streaming: false, text: t.text || "（已手动停止生成）" }
              : t,
          ),
        )
      } else {
        onChangeTurns((prev) =>
          prev.map((t) =>
            t.id === assistantId
              ? {
                  ...t,
                  streaming: false,
                  error: err instanceof Error ? err.message : String(err),
                }
              : t,
          ),
        )
      }
    } finally {
      if (abortRef.current === controller) {
        abortRef.current = null
      }
      setLoading(false)
      window.requestAnimationFrame(() => inputRef.current?.focus())
    }
  }

  return (
    <div className="flex h-full min-h-0 flex-col bg-white dark:bg-zinc-950">
      {/* Subtle Main-Chat-Style Top Strip */}
      <div className="flex shrink-0 items-center justify-between gap-2 border-b border-zinc-100 px-4 py-2 dark:border-zinc-800/80">
        <div className="flex min-w-0 items-center gap-2">
          <MessageSquareQuote className="h-3.5 w-3.5 shrink-0 text-blue-500" />
          <span className="truncate text-[12.5px] font-medium text-zinc-800 dark:text-zinc-100">
            旁白对话
          </span>
          <span className="hidden rounded-full bg-zinc-100 px-2 py-0.5 text-[10.5px] text-zinc-500 sm:inline-block dark:bg-zinc-800/90 dark:text-zinc-400">
            不写入主会话历史
          </span>
        </div>
        {turns.length > 0 && (
          <button
            type="button"
            onClick={() => {
              if (loading) handleStopStreaming()
              onChangeTurns(() => [])
            }}
            title="清空当前旁白对话"
            className="inline-flex shrink-0 items-center gap-1 rounded-md px-1.5 py-1 text-[11px] text-zinc-400 transition-colors hover:bg-zinc-100 hover:text-zinc-700 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
          >
            <Trash2 className="h-3 w-3" />
            <span>清空</span>
          </button>
        )}
      </div>

      {/* Selection Quote Toolbar inside Side Question transcript */}
      {(onQuoteToMain || onQuoteToSide) && (
        <SelectionQuoteToolbar
          containerRef={scrollRef}
          onQuote={(text) => onQuoteToMain?.(text)}
          onSideQuestion={(text) => onQuoteToSide?.(text)}
        />
      )}

      {/* Main-Chat-Aligned Scrollable Transcript */}
      <div className="relative flex min-h-0 flex-1 flex-col">
      <div ref={scrollRef} {...scrollHandlers} className="min-h-0 flex-1 overflow-y-auto px-5 py-5">
        <div ref={contentRef} className={turns.length === 0 ? "h-full" : undefined}>
        {turns.length === 0 ? (
          <div className="flex h-full flex-col items-center justify-center px-3 py-8 text-center">
            <div className="mb-3 flex h-10 w-10 items-center justify-center rounded-2xl border border-zinc-200/80 bg-zinc-50 text-blue-500 dark:border-zinc-800 dark:bg-zinc-900">
              <MessageSquareQuote className="h-4.5 w-4.5" />
            </div>
            <div className="text-[15px] font-semibold tracking-tight text-zinc-900 dark:text-zinc-100">
              旁白对话
            </div>
            <p className="mt-1.5 max-w-[310px] text-[12.5px] leading-relaxed text-zinc-500 dark:text-zinc-400">
              选中主对话或代码片段按{" "}
              <kbd className="rounded border border-zinc-200 bg-zinc-50 px-1 py-0.5 font-sans text-[10.5px] text-zinc-600 dark:border-zinc-700 dark:bg-zinc-800 dark:text-zinc-300">
                {SIDE_QUESTION_SHORTCUT_LABEL}
              </kbd>{" "}
              或直接提问；共享主对话只读上下文，不污染主线程历史与 KV Cache。
            </p>
            <div className="mt-4 flex flex-wrap justify-center gap-1.5">
              {[
                "通俗解释刚才提到的核心原理",
                "这个方案有哪些边界风险？",
              ].map((sample) => (
                <button
                  key={sample}
                  type="button"
                  onClick={() => void submitQuestion(sample)}
                  className="rounded-full border border-zinc-200/90 bg-white px-3 py-1 text-[11.5px] text-zinc-600 transition-colors hover:border-zinc-300 hover:bg-zinc-50 dark:hover:bg-white/[0.07] hover:text-zinc-900 dark:border-zinc-800 dark:bg-zinc-900 dark:text-zinc-300 dark:hover:border-zinc-700 dark:hover:text-zinc-100 cursor-pointer"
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
                    <div className="min-w-0 max-w-[86%] rounded-2xl bg-zinc-100/95 px-4 py-2.5 text-[13.5px] leading-relaxed text-zinc-900 whitespace-pre-wrap break-words [overflow-wrap:anywhere] dark:bg-zinc-800/90 dark:text-zinc-100">
                      {turn.text}
                    </div>
                    <div className="flex items-center justify-end gap-1 opacity-0 transition-opacity group-hover:opacity-100 focus-within:opacity-100">
                      <button
                        type="button"
                        onClick={() => handleCopy(turn.id, turn.text)}
                        className="inline-flex items-center gap-1 rounded-md px-1.5 py-0.5 text-[11px] text-zinc-400 transition-colors hover:bg-zinc-100 hover:text-zinc-700 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
                      >
                        {copied ? <Check className="h-3 w-3 text-emerald-500" /> : <Copy className="h-3 w-3" />}
                        <span>{copied ? "已复制" : "复制"}</span>
                      </button>
                      <button
                        type="button"
                        onClick={() => {
                          setDraft(turn.text)
                          window.requestAnimationFrame(() => inputRef.current?.focus())
                        }}
                        className="inline-flex items-center gap-1 rounded-md px-1.5 py-0.5 text-[11px] text-zinc-400 transition-colors hover:bg-zinc-100 hover:text-zinc-700 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
                      >
                        <Edit3 className="h-3 w-3" />
                        <span>编辑重发</span>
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
                    <div className="flex items-center gap-2 text-[12.5px] text-rose-600 dark:text-rose-400">
                      <span className="leading-relaxed">{turn.error}</span>
                      {prevUser && (
                        <button
                          type="button"
                          onClick={() =>
                            void submitQuestion(prevUser.text, prevUser.quote, {
                              replaceTrailingAssistant: isLatestAssistant,
                            })
                          }
                          className="inline-flex shrink-0 items-center gap-1 rounded-md border border-rose-200 bg-rose-50 px-2 py-0.5 text-[11px] font-medium text-rose-700 hover:bg-rose-100 dark:border-rose-900 dark:bg-rose-500/16 dark:text-rose-300 cursor-pointer"
                        >
                          <RotateCcw className="h-3 w-3" />
                          <span>重试</span>
                        </button>
                      )}
                    </div>
                  </div>
                )
              }

              // Unboxed editorial assistant message matching main conversation prose
              return (
                <div key={turn.id} className="group space-y-2">
                  {turn.text ? (
                    <div className="text-[13.5px] text-zinc-900 dark:text-zinc-100">
                      <MarkdownRenderer content={turn.text} onOpenFile={onOpenFile} />
                    </div>
                  ) : turn.streaming ? (
                    <div className="flex items-center gap-2 py-1 text-[13px] text-zinc-500 dark:text-zinc-400">
                      <Shimmer duration={1.8}>旁白思考中…</Shimmer>
                    </div>
                  ) : null}

                  {!turn.streaming && turn.text && (
                    <div
                      className={cn(
                        "flex flex-wrap items-center justify-between gap-2 pt-0.5 text-[11px] text-zinc-400 transition-opacity",
                        isLatestAssistant ? "opacity-100" : "opacity-70 group-hover:opacity-100",
                      )}
                    >
                      <div className="flex items-center gap-1">
                        <button
                          type="button"
                          onClick={() => handleCopy(turn.id, turn.text)}
                          title="复制回复"
                          className="inline-flex items-center gap-1 rounded-md px-1.5 py-0.5 text-zinc-400 transition-colors hover:bg-zinc-100 hover:text-zinc-700 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
                        >
                          {copied ? <Check className="h-3.5 w-3.5 text-emerald-500" /> : <Copy className="h-3.5 w-3.5" />}
                          <span>{copied ? "已复制" : "复制"}</span>
                        </button>
                        {prevUser && isLatestAssistant && !loading && (
                          <button
                            type="button"
                            onClick={() =>
                              void submitQuestion(prevUser.text, prevUser.quote, {
                                replaceTrailingAssistant: true,
                              })
                            }
                            title="重新生成"
                            className="inline-flex items-center gap-1 rounded-md px-1.5 py-0.5 text-zinc-400 transition-colors hover:bg-zinc-100 hover:text-zinc-700 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
                          >
                            <RefreshCw className="h-3 w-3" />
                            <span>重试</span>
                          </button>
                        )}
                        <button
                          type="button"
                          onClick={() => onPromoteToMainChat(turn.text)}
                          title="把这条结论带入主对话输入框"
                          className="inline-flex items-center gap-1 rounded-md px-1.5 py-0.5 text-blue-600 transition-colors hover:bg-blue-50 dark:text-blue-400 dark:hover:bg-blue-500/16 cursor-pointer"
                        >
                          <CornerDownLeft className="h-3 w-3" />
                          <span>带入主对话</span>
                        </button>
                      </div>
                      <span className="truncate font-mono text-[10.5px] text-zinc-400/90">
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
          title="回到底部"
          className="absolute bottom-3 left-1/2 z-20 inline-flex -translate-x-1/2 items-center gap-1 rounded-full border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-overlay)] px-2.5 py-1 text-[11.5px] font-medium text-[var(--ai4j-text-secondary)] shadow-md backdrop-blur-xs transition hover:text-[var(--ai4j-text-primary)] cursor-pointer"
        >
          <ArrowDown className="h-3 w-3" />
          <span>回到底部</span>
        </button>
      )}
      </div>

      {/* Main-Chat-Aligned Elevated Composer Card */}
      <div className="shrink-0 bg-white px-4 pt-2 pb-3.5 dark:bg-zinc-950">
        <div className="relative w-full rounded-2xl border border-zinc-200/90 bg-white px-3.5 pt-2.5 pb-2 shadow-[0_2px_16px_rgba(15,23,42,0.05)] transition-all focus-within:border-blue-400/75 focus-within:ring-4 focus-within:ring-blue-500/8 dark:border-zinc-800 dark:bg-[#161619] dark:shadow-none">
          {pendingQuote && (
            <QuoteChipList
              quotes={[pendingQuote]}
              onRemove={onClearPendingQuote}
              compact
            />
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
                ? "针对引用内容提出旁白问题… (Enter 发送)"
                : "输入旁白问题，不污染主对话… (Enter 发送)"
            }
            className="max-h-32 min-h-[24px] w-full resize-none bg-transparent text-[13.5px] leading-relaxed text-zinc-900 placeholder:text-zinc-400 focus:outline-none dark:text-zinc-100 dark:placeholder:text-zinc-500"
          />
          <div className="mt-2 flex items-center justify-between gap-2">
            <div className="flex min-w-0 items-center gap-2 text-[11px] text-zinc-400 dark:text-zinc-500">
              <span className="inline-flex shrink-0 items-center gap-1 rounded-md bg-zinc-100/90 px-1.5 py-0.5 text-[10.5px] font-medium text-zinc-500 dark:bg-zinc-800/80 dark:text-zinc-400">
                只读旁白
              </span>
              {activeModel && (
                <span className="truncate font-mono text-[11px] text-zinc-500 dark:text-zinc-400">
                  {activeModel}
                </span>
              )}
            </div>
            {loading ? (
              <button
                type="button"
                onClick={handleStopStreaming}
                title="停止生成"
                className="flex h-7 w-7 shrink-0 items-center justify-center rounded-full bg-rose-500 text-white transition-colors hover:bg-rose-600 cursor-pointer"
              >
                <Square className="h-3 w-3 fill-current" />
              </button>
            ) : (
              <button
                type="button"
                disabled={!draft.trim()}
                onClick={() => void submitQuestion()}
                title="发送旁白提问 (Enter)"
                className={cn(
                  "flex h-7 w-7 shrink-0 items-center justify-center rounded-full transition-colors cursor-pointer",
                  draft.trim()
                    ? "bg-zinc-900 text-white hover:bg-zinc-800 dark:bg-blue-500 dark:text-white dark:hover:bg-blue-400"
                    : "bg-zinc-100 text-zinc-400 dark:bg-white/[0.06] dark:text-zinc-600 cursor-not-allowed",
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

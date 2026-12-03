import { ArrowDown, Flag, RefreshCw, Terminal } from "lucide-react"
import React, { useCallback, useEffect, useMemo, useRef, useState } from "react"
import type { A2uiSurfaceState } from "@/a2ui/types"
import type { A2uiTurnCallbacks } from "@/components/a2ui/A2uiTurnSurfaces"
import { splitContextInjections, type ChatProcessMode } from "@/components/ai/AgentBlocks"
import type { LightboxImageInfo } from "@/components/ai/AssistantTimelineBlocks"
import {
  ConversationMinimap,
  type MinimapCompactBoundary,
  type MinimapTurnPair,
} from "@/components/ai/ConversationMinimap"
import { ArtifactDeliverableCard } from "@/components/ai/DeliverableCard"
import { SelectionQuoteToolbar } from "@/components/ai/SelectionQuoteToolbar"
import { Shimmer } from "@/components/ai/Shimmer"
import { ChatTurnItem } from "@/components/workbench/ChatTurnItem"
import { Kbd } from "@/components/ui/kbd"
import {
  filterDeliverablesForSession,
  selectUnattachedDeliverables,
} from "@/lib/deliverableScope"
import type { StreamingDeltaStore } from "@/lib/streamingDeltaBuffer"
import { cn } from "@/lib/utils"
import type { UiSlotRegistry } from "@/slots/UiSlotRegistry"
import type {
  ChatTurn,
  ContextInjectionItem,
  DeliverableItem,
  ExternalAppTarget,
  SkillItem,
} from "@/types"

export interface TurnRetryBannerState {
  turnId: string
  attempt: number
  maxRetries: number
  delayMs: number
  reason: string
  resetPartial: boolean
}

export interface ChatMessageStreamProps {
  turns: ChatTurn[]
  visibleTurnsWindow: number
  loadingOlderHistory: boolean
  activeSessionId: string | null
  readingMaxWidthPx: number
  streamingStore: StreamingDeltaStore
  deliverables: DeliverableItem[]
  minimapTurnPairs: MinimapTurnPair[]
  activeMinimapTurnId: string | null
  minimapCompactBoundaries: MinimapCompactBoundary[]
  expandedCompactIds: Record<string, boolean>
  copiedTurnId: string | null
  openTurnUsageId: string | null
  turnFeedback: Record<string, "up" | "down">
  busy: boolean
  busyElapsedSec: number
  compacting: boolean
  compactElapsedSec: number
  turnRetry: TurnRetryBannerState | null
  chatProcessMode: ChatProcessMode
  skillsByName: Map<string, SkillItem>
  slotRegistry: UiSlotRegistry
  sharedSlotProps: Record<string, unknown>
  chatScrollRef: React.RefObject<HTMLDivElement | null>
  chatBottomRef: React.RefObject<HTMLDivElement | null>
  isNearBottomRef: React.MutableRefObject<boolean>
  showScrollDown: boolean
  onShowScrollDownChange: (show: boolean) => void
  onLoadOlderHistory: (scrollHeight: number) => void
  onScheduleMinimapSync: () => void
  onJumpToTurn: (turnId: string, pairIndex: number, anchorId?: string) => void
  onQuoteSelection: (text: string) => void
  onOpenSideQuestion: (text: string) => void
  onToggleCompact: (turnId: string) => void
  onCopyTurnText: (turnId: string, text: string, toastMsg: string) => void
  onRequestRewind: (target: { turnId: string; rawTurnId: string; userText: string }) => void
  onRequestFork: (target: { turnId: string; rawTurnId: string; userText: string }) => void
  onEditResend: (text: string) => void
  onRegenerate: (prompt: string) => void
  onContinueErrorTurn: () => void
  onToggleFeedback: (turnId: string, value: "up" | "down") => void
  onToggleUsage: (turnId: string) => void
  onDisablePlugin: (pluginId: string) => void
  onOpenWorkspaceFile: (
    path: string,
    opts?: {
      startLine?: number
      endLine?: number
      diffPatch?: string
      preferDiff?: boolean
      preferDownload?: boolean
    },
  ) => void
  onOpenInApp: (filePath: string, app: ExternalAppTarget, line?: number) => void
  resolveRawFileUrl: (path: string, download?: boolean) => string
  onZoomImage: (img: LightboxImageInfo) => void
  onPreviewDeliverable: (item: DeliverableItem) => void
  a2uiInlineSurfacesByTurn?: Record<string, A2uiSurfaceState[]>
  a2uiCallbacks?: A2uiTurnCallbacks
}

const REATTACH_BOTTOM_PX = 24
const DETACH_BOTTOM_PX = 80
const EMPTY_CONTEXTS: ContextInjectionItem[] = []
const EMPTY_DELIVERABLES: DeliverableItem[] = []

/**
 * Isolated scrollable chat message list with smart sticky-bottom scroll protection.
 * Listens directly to `streamingStore` & `ResizeObserver` so active streaming smoothly
 * follows the bottom when attached, detaches immediately on upward user intent, and
 * never causes parent `App.tsx` re-renders per token.
 */
export const ChatMessageStream = React.memo(function ChatMessageStream({
  turns,
  visibleTurnsWindow,
  loadingOlderHistory,
  activeSessionId,
  readingMaxWidthPx,
  streamingStore,
  deliverables,
  minimapTurnPairs,
  activeMinimapTurnId,
  minimapCompactBoundaries,
  expandedCompactIds,
  copiedTurnId,
  openTurnUsageId,
  turnFeedback,
  busy,
  busyElapsedSec,
  compacting,
  compactElapsedSec,
  turnRetry,
  chatProcessMode,
  skillsByName,
  slotRegistry,
  sharedSlotProps,
  chatScrollRef,
  chatBottomRef,
  isNearBottomRef,
  showScrollDown,
  onShowScrollDownChange,
  onLoadOlderHistory,
  onScheduleMinimapSync,
  onJumpToTurn,
  onQuoteSelection,
  onOpenSideQuestion,
  onToggleCompact,
  onCopyTurnText,
  onRequestRewind,
  onRequestFork,
  onEditResend,
  onRegenerate,
  onContinueErrorTurn,
  onToggleFeedback,
  onToggleUsage,
  onDisablePlugin,
  onOpenWorkspaceFile,
  onOpenInApp,
  resolveRawFileUrl,
  onZoomImage,
  onPreviewDeliverable,
  a2uiInlineSurfacesByTurn,
  a2uiCallbacks,
}: ChatMessageStreamProps) {
  const [chatScrollEdge, setChatScrollEdge] = useState<{ top: boolean; bottom: boolean }>({
    top: false,
    bottom: false,
  })
  const contentRef = useRef<HTMLDivElement | null>(null)
  const prevScrollTopRef = useRef(0)
  const touchStartYRef = useRef<number | null>(null)
  const programmaticScrollRef = useRef(false)

  const snapToBottomIfSticky = useCallback(() => {
    const el = chatScrollRef.current
    if (!el || !isNearBottomRef.current) return
    programmaticScrollRef.current = true
    el.scrollTop = el.scrollHeight
    prevScrollTopRef.current = el.scrollTop
    window.requestAnimationFrame(() => {
      programmaticScrollRef.current = false
    })
  }, [chatScrollRef, isNearBottomRef])

  // Follow layout growth automatically during streaming without touching React state
  useEffect(() => {
    const contentEl = contentRef.current
    if (!contentEl || typeof ResizeObserver === "undefined") return
    const observer = new ResizeObserver(() => {
      if (isNearBottomRef.current) {
        snapToBottomIfSticky()
      }
    })
    observer.observe(contentEl)
    return () => observer.disconnect()
  }, [isNearBottomRef, snapToBottomIfSticky])

  // Also follow rAF streaming flush ticks when height grows within a single paint
  useEffect(() => {
    return streamingStore.subscribeAny(() => {
      if (!isNearBottomRef.current) return
      window.requestAnimationFrame(() => {
        snapToBottomIfSticky()
      })
    })
  }, [streamingStore, isNearBottomRef, snapToBottomIfSticky])

  // Follow structural turn additions / busy / compacting state changes when attached
  const lastTurn = turns[turns.length - 1]
  useEffect(() => {
    if (!isNearBottomRef.current) return
    snapToBottomIfSticky()
  }, [
    turns.length,
    lastTurn?.text.length,
    lastTurn?.thinking?.length,
    lastTurn?.tools?.length,
    busy,
    compacting,
    isNearBottomRef,
    snapToBottomIfSticky,
  ])

  const detachStickyScroll = useCallback(() => {
    const el = chatScrollRef.current
    if (!el) return
    const distFromBottom = el.scrollHeight - el.scrollTop - el.clientHeight
    if (distFromBottom > 4) {
      isNearBottomRef.current = false
      onShowScrollDownChange(true)
    }
  }, [chatScrollRef, isNearBottomRef, onShowScrollDownChange])

  const latestCompletedAssistantId = useMemo(() => {
    for (let i = turns.length - 1; i >= 0; i--) {
      if (turns[i].role === "assistant" && !turns[i].streaming) {
        return turns[i].id
      }
    }
    return null
  }, [turns])

  const sessionDeliverables = useMemo(
    () => filterDeliverablesForSession(deliverables, activeSessionId),
    [deliverables, activeSessionId],
  )

  const deliverablesByTurnId = useMemo(() => {
    const map = new Map<string, DeliverableItem[]>()
    for (const d of sessionDeliverables) {
      if (!d.turnId) continue
      const list = map.get(d.turnId)
      if (list) list.push(d)
      else map.set(d.turnId, [d])
    }
    return map
  }, [sessionDeliverables])

  const unattachedDeliverables = useMemo(
    () => selectUnattachedDeliverables(sessionDeliverables, turns, activeSessionId),
    [sessionDeliverables, turns, activeSessionId],
  )

  const visibleOffset = turns.length > visibleTurnsWindow ? turns.length - visibleTurnsWindow : 0
  const visibleTurns = useMemo(
    () => (visibleOffset > 0 ? turns.slice(visibleOffset) : turns),
    [turns, visibleOffset],
  )

  const assistantMetaByTurnId = useMemo(() => {
    const map = new Map<
      string,
      { precedingUserPrompt: string; inheritedContexts: ContextInjectionItem[] }
    >()
    let lastUserPrompt = ""
    for (let i = 0; i < turns.length; i++) {
      const t = turns[i]
      if (t.role === "user") {
        lastUserPrompt = splitContextInjections(t.text).cleanText.trim()
        continue
      }
      if (t.role !== "assistant") continue
      const prevTurn = i > 0 ? turns[i - 1] : null
      let inherited = EMPTY_CONTEXTS
      if (prevTurn && prevTurn.role === "user") {
        const { contexts: inlineCtxs } = splitContextInjections(prevTurn.text)
        const list: ContextInjectionItem[] = []
        for (const c of prevTurn.contexts || []) {
          list.push({ source: c.source, body: c.body, supersedes: Boolean(c.supersedes) })
        }
        for (const ic of inlineCtxs) {
          if (!list.some((c) => c.source.toLowerCase() === ic.source.toLowerCase())) {
            list.push(ic)
          }
        }
        if (list.length > 0) inherited = list
      }
      map.set(t.id, {
        precedingUserPrompt: lastUserPrompt,
        inheritedContexts: inherited,
      })
    }
    return map
  }, [turns])

  return (
    <div className="relative flex min-h-0 flex-1 flex-col">
      <ConversationMinimap
        turnPairs={minimapTurnPairs}
        activeTurnId={activeMinimapTurnId}
        compactBoundaries={minimapCompactBoundaries}
        onJumpToTurn={onJumpToTurn}
      />
      <SelectionQuoteToolbar
        containerRef={chatScrollRef}
        onQuote={onQuoteSelection}
        onSideQuestion={onOpenSideQuestion}
      />
      <div
        ref={chatScrollRef}
        onWheel={(e) => {
          if (e.deltaY < 0) {
            // Immediate user upward-scroll intent detaches sticky bottom before next rAF
            isNearBottomRef.current = false
            const el = e.currentTarget
            if (el.scrollHeight - el.clientHeight > 8) {
              onShowScrollDownChange(true)
            }
          }
        }}
        onTouchStart={(e) => {
          touchStartYRef.current = e.touches[0]?.clientY ?? null
        }}
        onTouchMove={(e) => {
          const startY = touchStartYRef.current
          const curY = e.touches[0]?.clientY
          if (startY !== null && curY !== undefined && curY - startY > 4) {
            detachStickyScroll()
          }
        }}
        onTouchEnd={() => {
          touchStartYRef.current = null
        }}
        onScroll={(e) => {
          const el = e.currentTarget
          const distFromBottom = el.scrollHeight - el.scrollTop - el.clientHeight
          const prevTop = prevScrollTopRef.current
          prevScrollTopRef.current = el.scrollTop

          if (!programmaticScrollRef.current) {
            if (el.scrollTop < prevTop - 2 && distFromBottom > REATTACH_BOTTOM_PX) {
              // User scrolled upward (scrollbar drag, keyboard, trackpad)
              isNearBottomRef.current = false
              onShowScrollDownChange(true)
            } else if (distFromBottom <= REATTACH_BOTTOM_PX) {
              // User reached the bottom -> re-engage sticky follow
              isNearBottomRef.current = true
              onShowScrollDownChange(false)
            } else if (distFromBottom > DETACH_BOTTOM_PX) {
              isNearBottomRef.current = false
              onShowScrollDownChange(true)
            }
          }

          const canUp = el.scrollTop > 12
          const canDown = distFromBottom > 12
          setChatScrollEdge((prev) =>
            prev.top === canUp && prev.bottom === canDown
              ? prev
              : { top: canUp, bottom: canDown },
          )
          onScheduleMinimapSync()

          if (el.scrollTop <= 80 && turns.length > visibleTurnsWindow && !loadingOlderHistory) {
            onLoadOlderHistory(el.scrollHeight)
          }
        }}
        className={cn(
          "min-h-0 flex-1 overflow-y-auto px-6 py-6",
          chatScrollEdge.top && chatScrollEdge.bottom
            ? "ai4j-scroll-fade-y"
            : chatScrollEdge.top
              ? "ai4j-scroll-fade-t"
              : chatScrollEdge.bottom
                ? "ai4j-scroll-fade-b"
                : undefined,
        )}
      >
        <div ref={contentRef} style={{ maxWidth: `${readingMaxWidthPx}px` }} className="mx-auto">
          {turns.length > 0 && (
            <>
              {loadingOlderHistory && (
                <div className="flex items-center justify-center gap-2 py-2 text-[12px] text-zinc-400">
                  <RefreshCw className="h-3.5 w-3.5 animate-spin" />
                  <span>正在加载更多历史记录...</span>
                </div>
              )}

              {visibleTurns.map((turn, vIdx) => {
                const prevVisible = vIdx > 0 ? visibleTurns[vIdx - 1] : null
                const turnSpacingClass =
                  vIdx === 0
                    ? ""
                    : prevVisible?.role === "user" && turn.role === "assistant"
                      ? "mt-4"
                      : turn.role === "compact"
                        ? "mt-8"
                        : "mt-10"
                const fullIdx = visibleOffset + vIdx
                const hasFollowingAssistant = turns[fullIdx + 1]?.role === "assistant"
                const rawTurnId = turn.id.endsWith("-a") ? turn.id.slice(0, -2) : turn.id
                const turnDeliverables =
                  turn.role === "assistant"
                    ? deliverablesByTurnId.get(rawTurnId) ?? EMPTY_DELIVERABLES
                    : EMPTY_DELIVERABLES

                const assistantMeta =
                  turn.role === "assistant" ? assistantMetaByTurnId.get(turn.id) : undefined
                const precedingUserPrompt = assistantMeta?.precedingUserPrompt ?? ""
                const inheritedContexts = assistantMeta?.inheritedContexts ?? EMPTY_CONTEXTS

                const fbKey = `${activeSessionId || "local"}:${turn.id}`

                return (
                  <ChatTurnItem
                    key={turn.id}
                    turn={turn}
                    turnSpacingClass={turnSpacingClass}
                    streamingStore={streamingStore}
                    hasFollowingAssistant={hasFollowingAssistant}
                    precedingUserPrompt={precedingUserPrompt}
                    inheritedContexts={inheritedContexts}
                    isLatestAssistant={turn.id === latestCompletedAssistantId}
                    turnDeliverables={turnDeliverables}
                    expandedCompact={Boolean(expandedCompactIds[turn.id])}
                    copied={copiedTurnId === turn.id}
                    usageOpen={openTurnUsageId === turn.id}
                    feedback={turnFeedback[fbKey]}
                    busy={busy}
                    chatProcessMode={chatProcessMode}
                    skillsByName={skillsByName}
                    slotRegistry={slotRegistry}
                    sharedSlotProps={sharedSlotProps}
                    onToggleCompact={onToggleCompact}
                    onCopyTurnText={onCopyTurnText}
                    onRequestRewind={onRequestRewind}
                    onRequestFork={onRequestFork}
                    onEditResend={onEditResend}
                    onRegenerate={onRegenerate}
                    onContinueErrorTurn={onContinueErrorTurn}
                    onToggleFeedback={onToggleFeedback}
                    onToggleUsage={onToggleUsage}
                    onDisablePlugin={onDisablePlugin}
                    onOpenWorkspaceFile={onOpenWorkspaceFile}
                    onOpenInApp={onOpenInApp}
                    resolveRawFileUrl={resolveRawFileUrl}
                    onZoomImage={onZoomImage}
                    onPreviewDeliverable={onPreviewDeliverable}
                    a2uiSurfaces={
                      turn.role === "assistant"
                        ? a2uiInlineSurfacesByTurn?.[turn.id] || a2uiInlineSurfacesByTurn?.[rawTurnId]
                        : undefined
                    }
                    a2uiCallbacks={a2uiCallbacks}
                  />
                )
              })}
            </>
          )}

          {/* Fallback Turn-Tail Deliverable Cards */}
          {unattachedDeliverables.length > 0 && (
            <div className="flex flex-wrap gap-2.5 pt-1">
              {unattachedDeliverables.slice(0, 6).map((d) => (
                <ArtifactDeliverableCard
                  key={d.id}
                  deliverable={d}
                  resolveRawFileUrl={resolveRawFileUrl}
                  onPreview={onPreviewDeliverable}
                />
              ))}
            </div>
          )}

          {turnRetry && (
            <div className="flex items-center gap-2 rounded-xl border border-amber-200/90 bg-amber-50/80 px-3 py-2 text-[12px] text-amber-900 dark:border-amber-900/70 dark:bg-amber-500/16 dark:text-amber-200">
              <RefreshCw className="h-3.5 w-3.5 shrink-0 animate-spin text-amber-600 dark:text-amber-400" />
              <div className="min-w-0 flex-1">
                <span className="font-medium">
                  Reconnecting · 模型自动重试中 ({turnRetry.attempt}/
                  {Math.max(turnRetry.attempt, turnRetry.maxRetries)})
                </span>
                {turnRetry.delayMs > 0 && (
                  <span className="ml-1.5 font-mono text-[11px] opacity-80">
                    等待 {(turnRetry.delayMs / 1000).toFixed(1)}s
                  </span>
                )}
                {turnRetry.resetPartial && (
                  <span className="ml-1.5 rounded bg-amber-200/60 px-1.5 py-0.5 text-[10.5px] dark:bg-amber-900/70">
                    断流重连
                  </span>
                )}
                {turnRetry.reason && (
                  <div className="mt-0.5 truncate text-[11px] opacity-75">{turnRetry.reason}</div>
                )}
              </div>
              <span className="inline-flex shrink-0 items-center gap-1 text-[10.5px] opacity-75">
                <span>双击</span>
                <Kbd size="xs">Esc</Kbd>
                <span>中止</span>
              </span>
            </div>
          )}

          {busy && !turnRetry && (
            <div className="flex items-center gap-2 pt-1 text-[12.5px] font-medium text-blue-600 dark:text-blue-400">
              <Flag className="h-3.5 w-3.5 animate-pulse" />
              <Shimmer variant="blue" duration={2.1}>
                深度求索与执行中，用时{" "}
                {busyElapsedSec >= 60
                  ? `${Math.floor(busyElapsedSec / 60)} 分 ${busyElapsedSec % 60} 秒`
                  : `${busyElapsedSec} 秒`}
                …
              </Shimmer>
            </div>
          )}

          {compacting && (
            <div className="flex items-center gap-2 py-1 text-[12.5px] text-zinc-500 dark:text-zinc-400">
              <Terminal className="h-3.5 w-3.5 shrink-0 text-zinc-400" />
              <span className="font-mono font-medium text-zinc-600 dark:text-zinc-300">compact</span>
              <span className="text-zinc-300 dark:text-zinc-600">·</span>
              <Shimmer duration={1.8}>正在压缩...</Shimmer>
              {compactElapsedSec > 0 && (
                <span className="font-mono text-[11px] text-zinc-400">{compactElapsedSec}s</span>
              )}
            </div>
          )}

          <div ref={chatBottomRef} />
        </div>
      </div>

      {/* Floating Pill Scroll-to-Bottom Button */}
      {showScrollDown && (
        <button
          type="button"
          onClick={() => {
            isNearBottomRef.current = true
            onShowScrollDownChange(false)
            chatBottomRef.current?.scrollIntoView({ behavior: "smooth" })
          }}
          title="回到底部"
          className="absolute bottom-3 left-1/2 z-20 inline-flex -translate-x-1/2 items-center gap-1.5 rounded-full border border-zinc-200/90 bg-white/95 px-3 py-1.5 text-[12px] font-medium text-zinc-700 shadow-md backdrop-blur-xs transition hover:bg-zinc-50 hover:text-zinc-950 dark:hover:text-zinc-100 dark:border-zinc-700 dark:bg-zinc-900/95 dark:text-zinc-200 dark:hover:bg-zinc-800 cursor-pointer"
        >
          {busy && <span className="h-1.5 w-1.5 animate-pulse rounded-full bg-blue-500" />}
          <ArrowDown className="h-3.5 w-3.5" />
          <span>回到底部</span>
        </button>
      )}
    </div>
  )
})

import { ArrowDown, ChevronRight, RefreshCw, Terminal } from "lucide-react"
import React, { useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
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
import { ActiveTurnStatusBar } from "@/components/workbench/ActiveTurnStatusBar"
import { ChatTurnItem } from "@/components/workbench/ChatTurnItem"
import { Kbd } from "@/components/ui/kbd"
import { useSmartScrollPinning } from "@/hooks/useSmartScrollPinning"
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
import type { KnowledgeCitationItem } from "@/types/knowledge"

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
  onReviewChanges?: () => void
  onOpenInApp: (filePath: string, app: ExternalAppTarget, line?: number) => void
  resolveRawFileUrl: (path: string, download?: boolean) => string
  onZoomImage: (img: LightboxImageInfo) => void
  onPreviewDeliverable: (item: DeliverableItem) => void
  a2uiInlineSurfacesByTurn?: Record<string, A2uiSurfaceState[]>
  a2uiCallbacks?: A2uiTurnCallbacks
  knowledgeCitationsByTurn?: Record<string, KnowledgeCitationItem[]>
  resolveKnowledgeMediaUrl?: (url: string) => string
  onOpenKnowledgeCitation?: (citation: KnowledgeCitationItem, all: KnowledgeCitationItem[]) => void
  /** When enabled (Next-Gen Preview), folds older completed assistant turns into 1-line expandable summaries while preserving native ChatTurnItem styling. */
  collapsibleHistory?: boolean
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
  onReviewChanges,
  onOpenInApp,
  resolveRawFileUrl,
  onZoomImage,
  onPreviewDeliverable,
  a2uiInlineSurfacesByTurn,
  a2uiCallbacks,
  knowledgeCitationsByTurn,
  resolveKnowledgeMediaUrl,
  onOpenKnowledgeCitation,
  collapsibleHistory = false,
}: ChatMessageStreamProps) {
  const { t } = useTranslation()
  const [expandedHistoryIds, setExpandedHistoryIds] = useState<Record<string, boolean>>({})
  const [chatScrollEdge, setChatScrollEdge] = useState<{ top: boolean; bottom: boolean }>({
    top: false,
    bottom: false,
  })

  useEffect(() => {
    setExpandedHistoryIds({})
  }, [activeSessionId])

  const latestExchangeStartIdx = useMemo(() => {
    for (let i = turns.length - 1; i >= 0; i--) {
      if (turns[i].role === "user") return i
    }
    return 0
  }, [turns])
  const { contentRef, snapToBottomIfPinned, pinToBottom, scrollHandlers } = useSmartScrollPinning({
    scrollRef: chatScrollRef,
    isPinnedRef: isNearBottomRef,
    reattachThresholdPx: REATTACH_BOTTOM_PX,
    detachThresholdPx: DETACH_BOTTOM_PX,
    onPinnedChange: (pinned) => onShowScrollDownChange(!pinned),
  })

  // Also follow rAF streaming flush ticks when height grows within a single paint
  useEffect(() => {
    return streamingStore.subscribeAny(() => {
      if (!isNearBottomRef.current) return
      window.requestAnimationFrame(() => {
        snapToBottomIfPinned()
      })
    })
  }, [streamingStore, isNearBottomRef, snapToBottomIfPinned])

  // Follow structural turn additions / timeline / busy / compacting state changes when attached
  const lastTurn = turns[turns.length - 1]
  useEffect(() => {
    if (!isNearBottomRef.current) return
    snapToBottomIfPinned()
    onScheduleMinimapSync()
  }, [
    turns.length,
    lastTurn?.text.length,
    lastTurn?.thinking?.length,
    lastTurn?.tools?.length,
    lastTurn?.timeline?.length,
    busy,
    compacting,
    isNearBottomRef,
    snapToBottomIfPinned,
    onScheduleMinimapSync,
  ])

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
        onWheel={scrollHandlers.onWheel}
        onTouchStart={scrollHandlers.onTouchStart}
        onTouchMove={scrollHandlers.onTouchMove}
        onTouchEnd={scrollHandlers.onTouchEnd}
        onScroll={(e) => {
          scrollHandlers.onScroll()
          const el = e.currentTarget
          const distFromBottom = el.scrollHeight - el.scrollTop - el.clientHeight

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
                const rawTurnId = turn.id.endsWith("-a")
                  ? turn.id.slice(0, -2)
                  : turn.id.startsWith("a-")
                    ? turn.id.slice(2)
                    : turn.id
                const turnDeliverables =
                  turn.role === "assistant"
                    ? deliverablesByTurnId.get(rawTurnId) ?? EMPTY_DELIVERABLES
                    : EMPTY_DELIVERABLES

                const assistantMeta =
                  turn.role === "assistant" ? assistantMetaByTurnId.get(turn.id) : undefined
                const precedingUserPrompt = assistantMeta?.precedingUserPrompt ?? ""
                const inheritedContexts = assistantMeta?.inheritedContexts ?? EMPTY_CONTEXTS

                const fbKey = `${activeSessionId || "local"}:${turn.id}`
                const isOlderCompletedAssistant =
                  collapsibleHistory &&
                  turn.role === "assistant" &&
                  !turn.streaming &&
                  fullIdx < latestExchangeStartIdx

                if (isOlderCompletedAssistant && !expandedHistoryIds[turn.id]) {
                  const previewLine =
                    (turn.text || "")
                      .replace(/[#*`>\n]+/g, " ")
                      .trim()
                      .slice(0, 92) || t("common.completed")
                  const toolCount = turn.tools?.length ?? 0
                  return (
                    <div key={turn.id} className={cn(turnSpacingClass)}>
                      <button
                        type="button"
                        data-testid={`folded-history-turn-${turn.id}`}
                        onClick={() =>
                          setExpandedHistoryIds((prev) => ({ ...prev, [turn.id]: true }))
                        }
                        className="group flex w-full items-center justify-between gap-3 rounded-xl px-2.5 py-1.5 text-left text-[12.5px] text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-surface-1)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                      >
                        <span className="flex min-w-0 items-center gap-2">
                          <ChevronRight className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)] transition-transform group-hover:translate-x-0.5" />
                          <span className="truncate">{previewLine}</span>
                        </span>
                        <span className="shrink-0 font-mono text-[11px] text-[var(--ai4j-text-dim)]">
                          {toolCount > 0 ? `${toolCount} 步 · ` : ""}
                          {t("nextGenPreview.chat.expandTurn")}
                        </span>
                      </button>
                    </div>
                  )
                }

                return (
                  <React.Fragment key={turn.id}>
                  {isOlderCompletedAssistant && (
                    <div className={cn(turnSpacingClass, "mb-1 flex justify-end")}>
                      <button
                        type="button"
                        onClick={() =>
                          setExpandedHistoryIds((prev) => ({ ...prev, [turn.id]: false }))
                        }
                        className="text-[11px] text-[var(--ai4j-text-dim)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                      >
                        {t("nextGenPreview.chat.collapseTurn")}
                      </button>
                    </div>
                  )}
                  <ChatTurnItem
                    turn={turn}
                    turnSpacingClass={isOlderCompletedAssistant ? "" : turnSpacingClass}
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
                    onReviewChanges={onReviewChanges}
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
                    knowledgeCitations={
                      turn.role === "assistant"
                        ? knowledgeCitationsByTurn?.[turn.id] ||
                          knowledgeCitationsByTurn?.[rawTurnId]
                        : undefined
                    }
                    resolveKnowledgeMediaUrl={resolveKnowledgeMediaUrl}
                    onOpenKnowledgeCitation={onOpenKnowledgeCitation}
                  />
                  </React.Fragment>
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
                <span>{t("chatModern.escTwiceAbort")}</span>
              </span>
            </div>
          )}

          <ActiveTurnStatusBar
            turns={turns}
            streamingStore={streamingStore}
            busy={busy}
            busyElapsedSec={busyElapsedSec}
            hasRetry={Boolean(turnRetry)}
          />

          {compacting && (
            <div className="flex items-center gap-2 py-1 text-[12.5px] text-[var(--ai4j-text-muted)]">
              <Terminal className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
              <span className="font-mono font-medium text-[var(--ai4j-text-secondary)]">compact</span>
              <span className="text-[var(--ai4j-text-dim)]">·</span>
              <Shimmer duration={1.8}>{t("chatModern.compactingNow")}</Shimmer>
              {compactElapsedSec > 0 && (
                <span className="font-mono text-[11px] tabular-nums text-[var(--ai4j-text-dim)]">{compactElapsedSec}s</span>
              )}
            </div>
          )}

          <div ref={chatBottomRef} />
        </div>
      </div>

      {/* Compact Circular Floating Scroll-to-Bottom Button */}
      {showScrollDown && (
        <button
          type="button"
          onClick={() => {
            pinToBottom({ smooth: true })
            onShowScrollDownChange(false)
          }}
          title={t("chatModern.scrollToBottom")}
          aria-label={t("chatModern.scrollToBottom")}
          className="absolute bottom-4 left-1/2 z-20 flex h-8 w-8 -translate-x-1/2 items-center justify-center rounded-full border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] text-[var(--ai4j-text-secondary)] shadow-[var(--ai4j-shadow-md)] backdrop-blur-xs transition hover:border-[var(--ai4j-border-strong)] hover:bg-[var(--ai4j-surface-2)] hover:text-[var(--ai4j-text-primary)] active:scale-95 cursor-pointer"
        >
          {busy && (
            <span className="absolute -top-0.5 -right-0.5 h-2 w-2 animate-pulse rounded-full bg-[var(--ai4j-accent)] ring-2 ring-[var(--ai4j-surface-0)]" />
          )}
          <ArrowDown className="h-3.5 w-3.5" />
        </button>
      )}
    </div>
  )
})

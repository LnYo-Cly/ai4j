import { ArrowDown, RefreshCw, Terminal } from "lucide-react"
import React, { useCallback, useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import type { A2uiSurfaceState } from "@/a2ui/types"
import { ConversationMinimap, type MinimapCompactBoundary, type MinimapTurnPair } from "@/components/ai/ConversationMinimap"
import { ArtifactDeliverableCard } from "@/components/ai/DeliverableCard"
import { SelectionQuoteToolbar } from "@/components/ai/SelectionQuoteToolbar"
import { Shimmer } from "@/components/ai/Shimmer"
import { ActiveTurnStatusBar } from "@/components/workbench/ActiveTurnStatusBar"
import { ChatTurnItem, type ChatTurnSharedProps } from "@/components/workbench/ChatTurnItem"
import { useLiveElapsedSec } from "@/hooks/useLiveElapsedSec"
import { useSmartScrollPinning } from "@/hooks/useSmartScrollPinning"
import { computeVirtualTurnWindow, DEFAULT_VIRTUAL_VIEWPORT_PX, estimateTurnOffset, VIRTUALIZATION_TURN_THRESHOLD } from "@/lib/chatVirtualization"
import { splitContextInjections } from "@/lib/contextInjections"
import { filterDeliverablesForSession, selectUnattachedDeliverables } from "@/lib/deliverableScope"
import { cn } from "@/lib/utils"
import type { ChatTurn, ContextInjectionItem, DeliverableItem, SentMessageSnapshot } from "@/types"
import type { KnowledgeCitationItem } from "@/types/knowledge"

export interface TurnRetryBannerState { turnId: string; attempt: number; maxRetries: number; delayMs: number; reason: string; resetPartial: boolean }

export interface ChatMessageStreamProps extends ChatTurnSharedProps {
  turns: ChatTurn[]
  visibleTurnsWindow: number
  loadingOlderHistory: boolean
  activeSessionId: string | null
  readingMaxWidthPx: number
  deliverables: DeliverableItem[]
  minimapTurnPairs: MinimapTurnPair[]
  activeMinimapTurnId: string | null
  minimapCompactBoundaries: MinimapCompactBoundary[]
  expandedCompactIds: Record<string, boolean>
  copiedTurnId: string | null
  openTurnUsageId: string | null
  turnFeedback: Record<string, "up" | "down">
  busyElapsedSec: number
  compacting: boolean
  compactElapsedSec: number
  turnRetry: TurnRetryBannerState | null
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
  onScrollPositionChange?: (metrics: { scrollTop: number; scrollHeight: number; clientHeight: number }) => void
  onStreamMounted?: () => void
  measuredHeightsRef?: React.MutableRefObject<Map<string, number>>
  a2uiInlineSurfacesByTurn?: Record<string, A2uiSurfaceState[]>
  knowledgeCitationsByTurn?: Record<string, KnowledgeCitationItem[]>
}

const EMPTY_CTX: ContextInjectionItem[] = []
const EMPTY_DELIV: DeliverableItem[] = []

const CompactElapsedLabel = React.memo(function CompactElapsedLabel({ active, overrideSec }: { active: boolean; overrideSec: number }) {
  const sec = useLiveElapsedSec(active, overrideSec)
  if (sec <= 0) return null
  return <span className="font-mono tabular-nums text-[var(--ai4j-text-dim)]">{sec}s</span>
})

export const ChatMessageStream = React.memo(function ChatMessageStream(p: ChatMessageStreamProps) {
  const { turns, busy, turnRetry, onScrollPositionChange, onStreamMounted } = p
  const { t } = useTranslation()
  const [scrollEdge, setScrollEdge] = useState({ top: false, bottom: false })
  const [virtualViewport, setVirtualViewport] = useState({ scrollTop: 0, viewportHeight: 0 })
  const internalMeasuredHeightsRef = useRef<Map<string, number>>(new Map())
  const measuredHeightsRef = p.measuredHeightsRef ?? internalMeasuredHeightsRef
  const prevSessionIdRef = useRef<string | null>(p.activeSessionId)
  if (prevSessionIdRef.current !== p.activeSessionId) {
    prevSessionIdRef.current = p.activeSessionId
    measuredHeightsRef.current.clear()
  }
  const virtualRafRef = useRef<number | null>(null)
  const { contentRef, snapToBottomIfPinned, pinToBottom, scrollHandlers } = useSmartScrollPinning({
    scrollRef: p.chatScrollRef, isPinnedRef: p.isNearBottomRef, reattachThresholdPx: 24, detachThresholdPx: 80,
    onPinnedChange: (pinned) => p.onShowScrollDownChange(!pinned),
  })

  useEffect(() => {
    measuredHeightsRef.current.clear()
    setVirtualViewport({
      scrollTop: Math.round(p.chatScrollRef.current?.scrollTop ?? 0),
      viewportHeight: Math.round(p.chatScrollRef.current?.clientHeight ?? 0),
    })
  }, [p.activeSessionId, p.chatScrollRef, measuredHeightsRef])

  useEffect(() => {
    onStreamMounted?.()
  }, [onStreamMounted])

  useEffect(() => () => {
    if (virtualRafRef.current !== null) {
      window.cancelAnimationFrame(virtualRafRef.current)
      virtualRafRef.current = null
    }
  }, [])

  const measureTurnNode = useCallback((turnId: string, node: HTMLDivElement | null) => {
    if (!node) return
    const h = node.offsetHeight
    if (h > 20) measuredHeightsRef.current.set(turnId, h)
  }, [measuredHeightsRef])

  const scrollRafRef = useRef<number | null>(null)
  useEffect(() => {
    const unsub = p.streamingStore.subscribeAny(() => {
      if (!p.isNearBottomRef.current || scrollRafRef.current !== null) return
      scrollRafRef.current = window.requestAnimationFrame(() => {
        scrollRafRef.current = null
        snapToBottomIfPinned()
      })
    })
    return () => {
      unsub()
      if (scrollRafRef.current !== null) {
        window.cancelAnimationFrame(scrollRafRef.current)
        scrollRafRef.current = null
      }
    }
  }, [p.streamingStore, p.isNearBottomRef, snapToBottomIfPinned])

  const lastTurn = turns[turns.length - 1]
  useEffect(() => {
    if (!p.isNearBottomRef.current) return
    snapToBottomIfPinned()
    p.onScheduleMinimapSync()
  }, [turns.length, lastTurn?.text.length, lastTurn?.thinking?.length, lastTurn?.tools?.length, lastTurn?.timeline?.length, busy, p.compacting, p.isNearBottomRef, snapToBottomIfPinned, p.onScheduleMinimapSync])

  const { latestCompletedId, hasStreamingAssistantTurn } = useMemo(() => {
    let latestId: string | null = null
    let streamingFound = false
    for (let i = turns.length - 1; i >= 0; i--) {
      const it = turns[i]
      if (it.role !== "assistant") continue
      if (it.streaming) streamingFound = true
      else if (latestId === null) latestId = it.id
      if (latestId !== null && streamingFound) break
    }
    return { latestCompletedId: latestId, hasStreamingAssistantTurn: streamingFound }
  }, [turns])
  const sessionDelivs = useMemo(() => filterDeliverablesForSession(p.deliverables, p.activeSessionId), [p.deliverables, p.activeSessionId])
  const delivsByTurn = useMemo(() => {
    const map = new Map<string, DeliverableItem[]>()
    for (const d of sessionDelivs) if (d.turnId) map.set(d.turnId, [...(map.get(d.turnId) ?? []), d])
    return map
  }, [sessionDelivs])
  const unattachedDelivs = useMemo(() => selectUnattachedDeliverables(sessionDelivs, turns, p.activeSessionId), [sessionDelivs, turns, p.activeSessionId])
  const virtualWindow = useMemo(
    () =>
      computeVirtualTurnWindow({
        turns,
        measuredHeights: measuredHeightsRef.current,
        scrollTop: virtualViewport.scrollTop,
        viewportHeight: virtualViewport.viewportHeight,
        pinnedAtBottom: p.isNearBottomRef.current,
        threshold: VIRTUALIZATION_TURN_THRESHOLD,
      }),
    [turns, virtualViewport.scrollTop, virtualViewport.viewportHeight, p.showScrollDown, p.isNearBottomRef, measuredHeightsRef],
  )
  const renderedTurns = virtualWindow.virtualized
    ? turns.slice(virtualWindow.startIndex, virtualWindow.endIndex)
    : turns

  const handleMinimapJump = useCallback((turnId: string, pairIndex: number, anchorId?: string) => {
    const scroller = p.chatScrollRef.current
    if (scroller && virtualWindow.virtualized) {
      const targetOffset = estimateTurnOffset(turns, turnId, measuredHeightsRef.current)
      if (targetOffset) {
        p.isNearBottomRef.current = false
        p.onShowScrollDownChange(true)
        const nextTop = Math.max(0, targetOffset.offsetPx)
        scroller.scrollTop = nextTop
        setVirtualViewport({
          scrollTop: nextTop,
          viewportHeight: Math.round(scroller.clientHeight || DEFAULT_VIRTUAL_VIEWPORT_PX),
        })
      }
    }
    p.onJumpToTurn(turnId, pairIndex, anchorId)
  }, [measuredHeightsRef, p.chatScrollRef, p.isNearBottomRef, p.onJumpToTurn, p.onShowScrollDownChange, turns, virtualWindow.virtualized])

  const assistantMeta = useMemo(() => {
    const map = new Map<string, { prompt: string; snapshot: SentMessageSnapshot | null; ctx: ContextInjectionItem[] }>()
    let lastPrompt = ""
    let lastSnapshot: SentMessageSnapshot | null = null
    turns.forEach((item, i) => {
      if (item.role === "user") {
        lastPrompt = splitContextInjections(item.text).cleanText.trim()
        lastSnapshot = item.sentSnapshot ?? null
      } else if (item.role === "assistant") {
        const prev = i > 0 ? turns[i - 1] : null
        const list: ContextInjectionItem[] = prev?.role === "user" ? (prev.contexts || []).map((c) => ({ source: c.source, body: c.body, supersedes: Boolean(c.supersedes) })) : []
        if (prev?.role === "user") for (const ic of splitContextInjections(prev.text).contexts) if (!list.some((c) => c.source.toLowerCase() === ic.source.toLowerCase())) list.push(ic)
        map.set(item.id, { prompt: lastPrompt, snapshot: item.sentSnapshot ?? (prev?.role === "user" ? prev.sentSnapshot ?? lastSnapshot : lastSnapshot), ctx: list.length ? list : EMPTY_CTX })
      }
    })
    return map
  }, [turns])

  const onScroll = (e: React.UIEvent<HTMLDivElement>) => {
    scrollHandlers.onScroll()
    const el = e.currentTarget
    const top = el.scrollTop > 12
    const bottom = el.scrollHeight - el.scrollTop - el.clientHeight > 12
    setScrollEdge((prev) => (prev.top === top && prev.bottom === bottom ? prev : { top, bottom }))
    onScrollPositionChange?.({ scrollTop: el.scrollTop, scrollHeight: el.scrollHeight, clientHeight: el.clientHeight })
    if (turns.length > VIRTUALIZATION_TURN_THRESHOLD) {
      const nextTop = Math.round(el.scrollTop)
      const nextH = Math.round(el.clientHeight)
      if (Math.abs(virtualViewport.scrollTop - nextTop) > 240) {
        if (virtualRafRef.current !== null) {
          window.cancelAnimationFrame(virtualRafRef.current)
          virtualRafRef.current = null
        }
        setVirtualViewport({ scrollTop: nextTop, viewportHeight: nextH })
      } else if (virtualRafRef.current === null) {
        virtualRafRef.current = window.requestAnimationFrame(() => {
          virtualRafRef.current = null
          const scroller = p.chatScrollRef.current
          if (!scroller) return
          const topPx = Math.round(scroller.scrollTop)
          const hPx = Math.round(scroller.clientHeight)
          setVirtualViewport((prev) => (Math.abs(prev.scrollTop - topPx) < 36 && prev.viewportHeight === hPx ? prev : { scrollTop: topPx, viewportHeight: hPx }))
        })
      }
    }
    p.onScheduleMinimapSync()
  }

  return (
    <div className="relative flex min-h-0 flex-1 flex-col">
      <div className="ai4j-overview-minimap-slot hidden md:block"><ConversationMinimap turnPairs={p.minimapTurnPairs} activeTurnId={p.activeMinimapTurnId} compactBoundaries={p.minimapCompactBoundaries} onJumpToTurn={handleMinimapJump} /></div>
      <SelectionQuoteToolbar containerRef={p.chatScrollRef} onQuote={p.onQuoteSelection} onSideQuestion={p.onOpenSideQuestion} />
      <div ref={p.chatScrollRef} data-testid="chat-message-scroll" data-virtualized={virtualWindow.virtualized ? "true" : "false"} data-mounted-turns={renderedTurns.length} data-total-turns={turns.length} data-virtual-total-height={virtualWindow.totalEstimatedHeightPx} onWheel={scrollHandlers.onWheel} onTouchStart={scrollHandlers.onTouchStart} onTouchMove={scrollHandlers.onTouchMove} onTouchEnd={scrollHandlers.onTouchEnd} onScroll={onScroll} className={cn("min-h-0 flex-1 overflow-y-auto px-3 py-4 sm:px-6 sm:py-6", scrollEdge.top && scrollEdge.bottom ? "ai4j-scroll-fade-y" : scrollEdge.top ? "ai4j-scroll-fade-t" : scrollEdge.bottom ? "ai4j-scroll-fade-b" : undefined)}>
        <div className="ai4j-overview-shift min-w-0">
          <div ref={contentRef} style={{ maxWidth: `${p.readingMaxWidthPx}px` }} className="mx-auto min-w-0">
          {p.loadingOlderHistory && <div className="flex items-center justify-center gap-2 py-2 text-[13px] text-[var(--ai4j-text-dim)]"><RefreshCw className="h-3.5 w-3.5 animate-spin" /><span>{t("chatModern.loadingOlderHistory")}</span></div>}
          {virtualWindow.virtualized && virtualWindow.topSpacerPx > 0 && <div aria-hidden="true" data-virtual-spacer="top" style={{ height: `${virtualWindow.topSpacerPx}px` }} />}
          {renderedTurns.map((turn, rIdx) => {
            const vIdx = virtualWindow.startIndex + rIdx
            const prev = vIdx > 0 ? turns[vIdx - 1] : null
            const spacing = vIdx === 0 ? "" : prev?.role === "user" && turn.role === "assistant" ? "mt-4" : turn.role === "compact" ? "mt-8" : "mt-10"
            const rawId = turn.id.endsWith("-a") ? turn.id.slice(0, -2) : turn.id.startsWith("a-") ? turn.id.slice(2) : turn.id
            const meta = turn.role === "assistant" ? assistantMeta.get(turn.id) : undefined
            const itemNode = (
              <ChatTurnItem
                key={turn.id}
                streamingStore={p.streamingStore}
                busy={busy}
                busyElapsedSec={turn.streaming ? p.busyElapsedSec : undefined}
                chatProcessMode={p.chatProcessMode}
                skillsByName={p.skillsByName}
                slotRegistry={p.slotRegistry}
                sharedSlotProps={p.sharedSlotProps}
                onToggleCompact={p.onToggleCompact}
                onCopyTurnText={p.onCopyTurnText}
                onRequestRewind={p.onRequestRewind}
                onRequestFork={p.onRequestFork}
                onEditResend={p.onEditResend}
                onRegenerate={p.onRegenerate}
                onContinueErrorTurn={p.onContinueErrorTurn}
                onRetrySnapshot={p.onRetrySnapshot}
                onEditSnapshot={p.onEditSnapshot}
                onReconcileTurn={p.onReconcileTurn}
                onToggleFeedback={p.onToggleFeedback}
                onToggleUsage={p.onToggleUsage}
                onDisablePlugin={p.onDisablePlugin}
                onOpenWorkspaceFile={p.onOpenWorkspaceFile}
                onOpenInLivePreview={p.onOpenInLivePreview}
                onReviewChanges={p.onReviewChanges}
                onOpenInApp={p.onOpenInApp}
                resolveRawFileUrl={p.resolveRawFileUrl}
                onZoomImage={p.onZoomImage}
                onPreviewDeliverable={p.onPreviewDeliverable}
                a2uiCallbacks={p.a2uiCallbacks}
                resolveKnowledgeMediaUrl={p.resolveKnowledgeMediaUrl}
                onOpenKnowledgeCitation={p.onOpenKnowledgeCitation}
                turn={turn}
                turnSpacingClass={spacing}
                hasFollowingAssistant={turns[vIdx + 1]?.role === "assistant"}
                precedingUserPrompt={meta?.prompt ?? ""}
                precedingSentSnapshot={meta?.snapshot ?? null}
                inheritedContexts={meta?.ctx ?? EMPTY_CTX}
                isLatestAssistant={turn.id === latestCompletedId}
                turnDeliverables={turn.role === "assistant" ? (delivsByTurn.get(rawId) ?? EMPTY_DELIV) : EMPTY_DELIV}
                expandedCompact={Boolean(p.expandedCompactIds[turn.id])}
                copied={p.copiedTurnId === turn.id}
                usageOpen={p.openTurnUsageId === turn.id}
                feedback={p.turnFeedback[`${p.activeSessionId || "local"}:${turn.id}`]}
                a2uiSurfaces={turn.role === "assistant" ? p.a2uiInlineSurfacesByTurn?.[turn.id] || p.a2uiInlineSurfacesByTurn?.[rawId] : undefined}
                knowledgeCitations={turn.role === "assistant" ? p.knowledgeCitationsByTurn?.[turn.id] || p.knowledgeCitationsByTurn?.[rawId] : undefined}
              />
            )
            return virtualWindow.virtualized ? <div key={turn.id} ref={(el) => measureTurnNode(turn.id, el)}>{itemNode}</div> : itemNode
          })}
          {virtualWindow.virtualized && virtualWindow.bottomSpacerPx > 0 && <div aria-hidden="true" data-virtual-spacer="bottom" style={{ height: `${virtualWindow.bottomSpacerPx}px` }} />}
          {unattachedDelivs.length > 0 && <div className="mt-3 flex flex-wrap gap-2.5 pt-1">{unattachedDelivs.slice(0, 6).map((d) => <ArtifactDeliverableCard key={d.id} deliverable={d} resolveRawFileUrl={p.resolveRawFileUrl} onPreview={p.onPreviewDeliverable} />)}</div>}
          {turnRetry && (
            <div className="ai4j-reveal-up mt-3 flex items-center gap-2 rounded-xl border border-amber-500/35 bg-amber-500/12 px-3 py-2 text-[13px] text-amber-800 dark:text-amber-200">
              <RefreshCw className="h-3.5 w-3.5 shrink-0 animate-spin text-amber-600 dark:text-amber-400" />
              <div className="min-w-0 flex-1">
                <span className="font-medium">{t("chatModern.reconnectingTitle", { attempt: turnRetry.attempt, max: Math.max(turnRetry.attempt, turnRetry.maxRetries) })}</span>
                {turnRetry.delayMs > 0 && <span className="ml-1.5 font-mono opacity-80">{t("chatModern.reconnectingWait", { sec: (turnRetry.delayMs / 1000).toFixed(1) })}</span>}
                {turnRetry.resetPartial && <span className="ml-1.5 rounded bg-amber-500/20 px-1.5 py-0.5">{t("chatModern.reconnectingResetPartial")}</span>}
                {turnRetry.reason && <div className="mt-0.5 truncate opacity-75">{turnRetry.reason}</div>}
              </div>
              <span className="hidden shrink-0 opacity-75 sm:inline">{t("chatModern.escTwiceAbort")}</span>
            </div>
          )}
          {busy && !hasStreamingAssistantTurn && !turnRetry && <ActiveTurnStatusBar turns={turns} streamingStore={p.streamingStore} busy={busy} busyElapsedSec={p.busyElapsedSec} hasRetry={false} />}
          {p.compacting && (
            <div className="flex items-center gap-2 py-1 text-[13px] text-[var(--ai4j-text-muted)]">
              <Terminal className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" /><span className="font-mono font-medium text-[var(--ai4j-text-secondary)]">compact</span>
              <Shimmer duration={1.8}>{t("chatModern.compactingNow")}</Shimmer>
              <CompactElapsedLabel active={p.compacting} overrideSec={p.compactElapsedSec} />
            </div>
          )}
          <div ref={p.chatBottomRef} />
          </div>
        </div>
      </div>
      {p.showScrollDown && (
        <button type="button" onClick={() => {
          pinToBottom({ smooth: true })
          p.onShowScrollDownChange(false)
        }} title={t("chatModern.scrollToBottom")} aria-label={t("chatModern.scrollToBottom")} className="ai4j-reveal-up ai4j-interactive ai4j-overview-center-shift absolute bottom-4 z-20 flex h-8 w-8 -translate-x-1/2 cursor-pointer items-center justify-center rounded-full border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] text-[var(--ai4j-text-secondary)] shadow-[var(--ai4j-shadow-md)] backdrop-blur-xs hover:border-[var(--ai4j-border-strong)] hover:bg-[var(--ai4j-surface-2)] hover:text-[var(--ai4j-text-primary)]">
          {busy && <span className="absolute -top-0.5 -right-0.5 h-2 w-2 animate-pulse rounded-full bg-[var(--ai4j-accent)] ring-2 ring-[var(--ai4j-surface-0)]" />}
          <ArrowDown className="h-3.5 w-3.5" />
        </button>
      )}
    </div>
  )
})

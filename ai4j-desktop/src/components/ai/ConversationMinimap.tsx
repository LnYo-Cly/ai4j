import { Wrench } from "lucide-react"
import { useCallback, useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import { cn } from "@/lib/utils"

export interface MinimapSubMessage {
  id: string
  text: string
  timestamp?: string
  anchorId?: string
  kind: "user" | "steer"
}

export interface MinimapTurnPair {
  id: string
  index: number
  userText: string
  assistantPreview: string
  timestamp?: string
  attachmentCount?: number
  toolCount: number
  steerCount?: number
  subMessages?: MinimapSubMessage[]
  hasError: boolean
}

export interface MinimapCompactBoundary {
  afterPairIndex: number
  label: string
}

type RailNode =
  | {
      kind: "single"
      key: string
      pair: MinimapTurnPair
      isLatest: boolean
    }
  | {
      kind: "steered"
      key: string
      pair: MinimapTurnPair
      isLatest: boolean
      rows: Array<{
        id: string
        turnId: string
        turnIndex: number
        anchorId?: string
        timestamp?: string
        text: string
        isSteer: boolean
      }>
      timeRange: string
    }
  | {
      kind: "group"
      key: string
      title: string
      isCompacted?: boolean
      turns: MinimapTurnPair[]
      hasError: boolean
      timeRange: string
      rows: Array<{
        id: string
        turnId: string
        turnIndex: number
        anchorId?: string
        timestamp?: string
        text: string
        isSteer: boolean
      }>
    }

interface ConversationMinimapProps {
  turnPairs: MinimapTurnPair[]
  activeTurnId: string | null
  compactedBeforeTurnIndex?: number
  compactBoundaries?: MinimapCompactBoundary[]
  onJumpToTurn: (turnId: string, index: number, anchorId?: string) => void
}

function buildTimeRange(timestamps: Array<string | undefined>): string {
  const valid = timestamps.filter((ts): ts is string => Boolean(ts && ts.trim()))
  if (valid.length === 0) return ""
  const first = valid[0]
  const last = valid[valid.length - 1]
  return first === last ? first : `${first} – ${last}`
}

export function ConversationMinimap({
  turnPairs,
  activeTurnId,
  compactedBeforeTurnIndex,
  compactBoundaries,
  onJumpToTurn,
}: ConversationMinimapProps) {
  const { t } = useTranslation()
  const railRef = useRef<HTMLDivElement | null>(null)
  const leaveTimerRef = useRef<number | null>(null)
  const [hovered, setHovered] = useState<{ nodeKey: string; topPx: number } | null>(null)

  const clearLeaveTimer = useCallback(() => {
    if (leaveTimerRef.current !== null) {
      window.clearTimeout(leaveTimerRef.current)
      leaveTimerRef.current = null
    }
  }, [])

  const scheduleClose = useCallback(() => {
    clearLeaveTimer()
    leaveTimerRef.current = window.setTimeout(() => {
      setHovered(null)
      leaveTimerRef.current = null
    }, 160)
  }, [clearLeaveTimer])

  useEffect(() => {
    return () => {
      clearLeaveTimer()
    }
  }, [clearLeaveTimer])

  const nodes = useMemo<RailNode[]>(() => {
    if (turnPairs.length === 0) return []

    const toIndividualNode = (pair: MinimapTurnPair): RailNode => {
      const isLatest = pair.index === turnPairs.length - 1
      const hasSteers = (pair.steerCount ?? 0) > 0 && Boolean(pair.subMessages && pair.subMessages.length > 1)
      if (hasSteers && pair.subMessages) {
        const rows = pair.subMessages.map((sub) => ({
          id: sub.id,
          turnId: pair.id,
          turnIndex: pair.index,
          anchorId: sub.anchorId,
          timestamp: sub.timestamp || pair.timestamp,
          text: sub.text || t("minimapWave3.emptyInput"),
          isSteer: sub.kind === "steer",
        }))
        return {
          kind: "steered",
          key: `steered:${pair.id}`,
          pair,
          isLatest,
          rows,
          timeRange: buildTimeRange(rows.map((r) => r.timestamp)),
        }
      }
      return {
        kind: "single",
        key: `single:${pair.id}`,
        pair,
        isLatest,
      }
    }

    const buildGroupNode = (
      chunk: MinimapTurnPair[],
      title: string,
      keyPrefix: string,
      isCompacted = false,
    ): RailNode => {
      const first = chunk[0]
      const last = chunk[chunk.length - 1]
      const rows: Array<{
        id: string
        turnId: string
        turnIndex: number
        anchorId?: string
        timestamp?: string
        text: string
        isSteer: boolean
      }> = []
      for (const p of chunk) {
        if (p.subMessages && p.subMessages.length > 1) {
          for (const sub of p.subMessages) {
            rows.push({
              id: sub.id,
              turnId: p.id,
              turnIndex: p.index,
              anchorId: sub.anchorId,
              timestamp: sub.timestamp || p.timestamp,
              text: sub.text || t("minimapWave3.emptyInput"),
              isSteer: sub.kind === "steer",
            })
          }
        } else {
          rows.push({
            id: p.id,
            turnId: p.id,
            turnIndex: p.index,
            timestamp: p.timestamp,
            text:
              p.userText +
              ((p.attachmentCount ?? 0) > 0
                ? ` ${t("minimapWave3.attachmentsCount", { count: p.attachmentCount })}`
                : ""),
            isSteer: false,
          })
        }
      }
      return {
        kind: "group",
        key: `${keyPrefix}:${first.id}-${last.id}`,
        title,
        isCompacted,
        turns: chunk,
        hasError: chunk.some((c) => c.hasError),
        timeRange: buildTimeRange(chunk.map((c) => c.timestamp)),
        rows,
      }
    }

    const normalizedBoundaries: MinimapCompactBoundary[] = []
    if (compactBoundaries && compactBoundaries.length > 0) {
      const sorted = [...compactBoundaries]
        .filter((b) => Number.isFinite(b.afterPairIndex) && b.afterPairIndex >= 0)
        .sort((a, b) => a.afterPairIndex - b.afterPairIndex)
      for (const b of sorted) {
        const clamped = Math.min(turnPairs.length - 1, Math.floor(b.afterPairIndex))
        const prev = normalizedBoundaries[normalizedBoundaries.length - 1]
        if (prev && prev.afterPairIndex === clamped) {
          prev.label = b.label || prev.label
        } else {
          normalizedBoundaries.push({ afterPairIndex: clamped, label: b.label })
        }
      }
    } else if (compactedBeforeTurnIndex && compactedBeforeTurnIndex > 0) {
      const clamped = Math.min(turnPairs.length - 1, Math.floor(compactedBeforeTurnIndex) - 1)
      if (clamped >= 0) {
        normalizedBoundaries.push({
          afterPairIndex: clamped,
          label: t("minimapWave3.compactedTurns", { count: clamped + 1 }),
        })
      }
    }

    // Suppress stray dot on short 1-3 turn chats
    if (normalizedBoundaries.length === 0 && turnPairs.length < 4) return []

    const result: RailNode[] = []
    let cursor = 0

    for (const boundary of normalizedBoundaries) {
      const endExclusive = Math.min(turnPairs.length, boundary.afterPairIndex + 1)
      if (endExclusive <= cursor) continue
      const chunk = turnPairs.slice(cursor, endExclusive)
      if (chunk.length > 0) {
        const label = boundary.label?.trim() || t("minimapWave3.compactedTurns", { count: chunk.length })
        result.push(buildGroupNode(chunk, label, "compact", true))
      }
      cursor = endExclusive
    }

    const uncompacted = turnPairs.slice(cursor)
    if (uncompacted.length > 20) {
      const recentCount = 12
      const older = uncompacted.slice(0, uncompacted.length - recentCount)
      const recent = uncompacted.slice(uncompacted.length - recentCount)
      for (let i = 0; i < older.length; i += 5) {
        const chunk = older.slice(i, i + 5)
        if (chunk.length === 1) {
          result.push(toIndividualNode(chunk[0]))
          continue
        }
        const first = chunk[0]
        const last = chunk[chunk.length - 1]
        result.push(
          buildGroupNode(
            chunk,
            t("minimapWave3.turnRange", { from: first.index + 1, to: last.index + 1 }),
            "group",
            false,
          ),
        )
      }
      for (const pair of recent) {
        result.push(toIndividualNode(pair))
      }
    } else {
      for (const pair of uncompacted) {
        result.push(toIndividualNode(pair))
      }
    }

    return result
  }, [compactBoundaries, compactedBeforeTurnIndex, t, turnPairs])

  const hoveredNode = useMemo(
    () => (hovered ? nodes.find((n) => n.key === hovered.nodeKey) ?? null : null),
    [hovered, nodes],
  )

  if (nodes.length === 0) return null

  const handleNodeEnter = (nodeKey: string, btnEl: HTMLButtonElement) => {
    clearLeaveTimer()
    const rail = railRef.current
    if (!rail) {
      setHovered({ nodeKey, topPx: 0 })
      return
    }
    const railRect = rail.getBoundingClientRect()
    const btnRect = btnEl.getBoundingClientRect()
    const centerY = btnRect.top - railRect.top + btnRect.height / 2
    const clampedTop = Math.max(28, Math.min(railRect.height - 28, centerY))
    setHovered({ nodeKey, topPx: clampedTop })
  }

  return (
    <div
      ref={railRef}
      onMouseLeave={scheduleClose}
      aria-label={t("minimapWave3.railAria")}
      className="pointer-events-auto absolute top-1/2 right-2.5 z-20 hidden max-h-[72%] w-6 -translate-y-1/2 flex-col items-center opacity-35 transition-opacity duration-200 hover:opacity-100 focus-within:opacity-100 md:flex"
    >
      <div className="flex max-h-full w-full flex-col items-center gap-1 overflow-y-auto py-2 [scrollbar-width:none] [&::-webkit-scrollbar]:hidden">
        {nodes.map((node) => {
          const isHovered = hovered?.nodeKey === node.key
          const isActive =
            node.kind === "group"
              ? node.turns.some((item) => item.id === activeTurnId)
              : node.pair.id === activeTurnId
          const hasError = node.kind === "group" ? node.hasError : node.pair.hasError
          const isLatest = node.kind !== "group" && node.isLatest
          const isCompactedPill = node.kind === "group" && Boolean(node.isCompacted)
          const isPill = node.kind === "steered" || node.kind === "group"
          const isDotHighlight = !isPill && (isActive || (isLatest && !activeTurnId))

          const primaryTurn = node.kind === "group" ? node.turns[0] : node.pair
          const ariaLabel =
            node.kind === "group"
              ? t("minimapWave3.jumpGroupAria", { title: node.title, count: node.turns.length })
              : t("minimapWave3.jumpTurnAria", {
                  index: node.pair.index + 1,
                  preview: node.pair.userText.slice(0, 40),
                })

          return (
            <button
              key={node.key}
              type="button"
              aria-label={ariaLabel}
              onMouseEnter={(e) => handleNodeEnter(node.key, e.currentTarget)}
              onFocus={(e) => handleNodeEnter(node.key, e.currentTarget)}
              onBlur={scheduleClose}
              onClick={() => onJumpToTurn(primaryTurn.id, primaryTurn.index)}
              className={cn(
                "group flex w-6 shrink-0 items-center justify-center rounded-md focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[var(--ai4j-accent)] focus-visible:ring-offset-1 focus-visible:ring-offset-[var(--ai4j-page-bg,var(--ai4j-surface-0))] cursor-pointer",
                isPill ? "h-5" : "h-3.5",
              )}
            >
              <span
                className={cn(
                  "rounded-full transition-all duration-150",
                  isCompactedPill
                    ? "h-[16px] w-[4px]"
                    : isPill
                      ? "h-[14px] w-[4px]"
                      : isDotHighlight
                        ? "h-[6px] w-[6px]"
                        : "h-[10px] w-[3px]",
                  hasError
                    ? isActive || isHovered
                      ? "bg-rose-500 ring-2 ring-rose-300/70 dark:bg-rose-400 dark:ring-rose-500/40"
                      : "bg-rose-400/85 group-hover:bg-rose-500 dark:bg-rose-500/85"
                    : isCompactedPill
                      ? isActive || isHovered
                        ? "bg-teal-600 ring-2 ring-teal-300/70 dark:bg-teal-400 dark:ring-teal-500/40"
                        : "bg-teal-500/70 group-hover:bg-teal-600 dark:bg-teal-400/75 dark:group-hover:bg-teal-300"
                      : isDotHighlight
                        ? "bg-[var(--ai4j-text-primary)] ring-2 ring-[var(--ai4j-border-strong)]"
                        : isHovered
                          ? "bg-[var(--ai4j-text-secondary)]"
                          : "bg-[var(--ai4j-border-strong)] group-hover:bg-[var(--ai4j-text-muted)]",
                )}
              />
            </button>
          )
        })}
      </div>

      {/* Hover Preview Card */}
      {hovered && hoveredNode && (
        <div
          onMouseEnter={clearLeaveTimer}
          onMouseLeave={scheduleClose}
          style={{ top: `${hovered.topPx}px` }}
          className={cn(
            "absolute right-7 z-30 -translate-y-1/2 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-overlay)] shadow-[var(--ai4j-shadow-md)] backdrop-blur-md",
            hoveredNode.kind === "single" ? "w-[270px] p-3" : "w-[310px] overflow-hidden",
          )}
        >
          {hoveredNode.kind === "single" ? (
            <button
              type="button"
              onClick={() => onJumpToTurn(hoveredNode.pair.id, hoveredNode.pair.index)}
              className="block w-full text-left cursor-pointer"
            >
              <div className="line-clamp-2 text-[12.5px] leading-snug font-medium text-[var(--ai4j-text-primary)]">
                {hoveredNode.pair.userText || t("minimapWave3.emptyInput")}
                {(hoveredNode.pair.attachmentCount ?? 0) > 0 && (
                  <span className="font-normal text-[var(--ai4j-text-dim)]">
                    {" "}
                    {t("minimapWave3.attachmentsCount", { count: hoveredNode.pair.attachmentCount })}
                  </span>
                )}
              </div>
              <div className="mt-1 line-clamp-3 text-[11.5px] leading-relaxed text-[var(--ai4j-text-muted)]">
                {hoveredNode.pair.assistantPreview || t("minimapWave3.waitingAssistant")}
              </div>
              <div className="mt-2 flex items-center justify-between gap-2 border-t border-[var(--ai4j-border-subtle)] pt-1.5 text-[11px] text-[var(--ai4j-text-dim)]">
                <div className="flex min-w-0 items-center gap-1.5">
                  <span className="font-mono text-[var(--ai4j-text-muted)]">
                    {hoveredNode.pair.index + 1} / {turnPairs.length}
                  </span>
                  {hoveredNode.pair.toolCount > 0 && (
                    <span className="inline-flex items-center gap-0.5 rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 font-mono text-[10px] text-[var(--ai4j-text-secondary)]">
                      <Wrench className="h-2.5 w-2.5" />
                      {t("minimapWave3.toolsCount", { count: hoveredNode.pair.toolCount })}
                    </span>
                  )}
                  {hoveredNode.pair.hasError && (
                    <span className="rounded bg-rose-500/15 px-1.5 py-0.5 text-[10px] font-medium text-rose-600 dark:text-rose-400">
                      {t("minimapWave3.errorBadge")}
                    </span>
                  )}
                </div>
                {hoveredNode.pair.timestamp && (
                  <span className="shrink-0 font-mono text-[10.5px] text-[var(--ai4j-text-dim)]">
                    {hoveredNode.pair.timestamp}
                  </span>
                )}
              </div>
            </button>
          ) : (
            <div>
              <div className="flex items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-2 text-[11.5px]">
                <span className="flex min-w-0 items-center gap-1.5 font-semibold text-[var(--ai4j-text-primary)]">
                  {hoveredNode.kind === "group" && hoveredNode.isCompacted && (
                    <span className="h-2 w-2 shrink-0 rounded-full bg-teal-500 dark:bg-teal-400" />
                  )}
                  <span className="truncate">
                    {hoveredNode.kind === "group"
                      ? hoveredNode.title
                      : t("minimapWave3.steeredTitle", { index: hoveredNode.pair.index + 1 })}
                  </span>
                </span>
                <span className="shrink-0 truncate font-mono text-[10.5px] text-[var(--ai4j-text-dim)]">
                  {hoveredNode.timeRange ? `${hoveredNode.timeRange} · ` : ""}
                  {hoveredNode.kind === "group"
                    ? t("minimapWave3.turnsCount", { count: hoveredNode.turns.length })
                    : t("minimapWave3.messagesCount", { count: hoveredNode.rows.length })}
                </span>
              </div>

              <div className="max-h-56 divide-y divide-[var(--ai4j-border-subtle)] overflow-y-auto p-1">
                {hoveredNode.rows.map((row) => {
                  const rowActive = activeTurnId === row.turnId && !row.isSteer
                  return (
                    <button
                      key={row.id}
                      type="button"
                      onClick={() => {
                        onJumpToTurn(row.turnId, row.turnIndex, row.anchorId)
                        setHovered(null)
                      }}
                      className={cn(
                        "flex w-full items-center gap-2 rounded-lg px-2 py-1.5 text-left transition-colors cursor-pointer",
                        rowActive
                          ? "bg-[var(--ai4j-alpha-soft)] text-[var(--ai4j-text-primary)]"
                          : "text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-subtle)]",
                      )}
                    >
                      <span className="w-9 shrink-0 font-mono text-[10.5px] text-[var(--ai4j-text-dim)]">
                        {row.timestamp || `#${row.turnIndex + 1}`}
                      </span>
                      {row.isSteer && (
                        <span className="shrink-0 rounded bg-[var(--ai4j-accent-soft)] px-1 py-0.5 text-[9.5px] font-medium text-[var(--ai4j-accent)]">
                          {t("minimapWave3.steerBadge")}
                        </span>
                      )}
                      <span className="min-w-0 flex-1 truncate text-[12px] leading-snug">
                        {row.text}
                      </span>
                    </button>
                  )
                })}
              </div>
            </div>
          )}
        </div>
      )}
    </div>
  )
}

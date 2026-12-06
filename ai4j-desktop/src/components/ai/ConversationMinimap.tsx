import { Wrench } from "lucide-react"
import { useCallback, useEffect, useMemo, useRef, useState } from "react"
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
  const valid = timestamps.filter((t): t is string => Boolean(t && t.trim()))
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
          text: sub.text || "(空输入)",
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
              text: sub.text || "(空输入)",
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
              ((p.attachmentCount ?? 0) > 0 ? ` (${p.attachmentCount} 附件)` : ""),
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

    // Resolve compact checkpoint boundaries (explicit array takes priority; fallback to compactedBeforeTurnIndex)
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
          label: `已压缩 · ${clamped + 1} 轮`,
        })
      }
    }

    // Suppress stray dot on short 1-3 turn chats (prevents floating visual clutter)
    if (normalizedBoundaries.length === 0 && turnPairs.length < 4) return []

    const result: RailNode[] = []
    let cursor = 0

    // Collapse turns before each compact checkpoint into dedicated vertical pills
    for (const boundary of normalizedBoundaries) {
      const endExclusive = Math.min(turnPairs.length, boundary.afterPairIndex + 1)
      if (endExclusive <= cursor) continue
      const chunk = turnPairs.slice(cursor, endExclusive)
      if (chunk.length > 0) {
        const label = boundary.label?.trim() || `已压缩 · ${chunk.length} 轮`
        result.push(buildGroupNode(chunk, label, "compact", true))
      }
      cursor = endExclusive
    }

    // Remaining active (uncompacted) turns after the latest compact checkpoint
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
        result.push(buildGroupNode(chunk, `第 ${first.index + 1}–${last.index + 1} 轮`, "group", false))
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
  }, [compactBoundaries, compactedBeforeTurnIndex, turnPairs])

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
      aria-label="Conversation turns minimap"
      className="pointer-events-auto absolute top-1/2 right-2.5 z-20 hidden max-h-[72%] w-6 -translate-y-1/2 flex-col items-center opacity-35 transition-opacity duration-200 hover:opacity-100 focus-within:opacity-100 md:flex"
    >
      <div className="flex max-h-full w-full flex-col items-center gap-1 overflow-y-auto py-2 [scrollbar-width:none] [&::-webkit-scrollbar]:hidden">
        {nodes.map((node) => {
          const isHovered = hovered?.nodeKey === node.key
          const isActive =
            node.kind === "group"
              ? node.turns.some((t) => t.id === activeTurnId)
              : node.pair.id === activeTurnId
          const hasError = node.kind === "group" ? node.hasError : node.pair.hasError
          const isLatest = node.kind !== "group" && node.isLatest
          const isCompactedPill = node.kind === "group" && Boolean(node.isCompacted)
          const isPill = node.kind === "steered" || node.kind === "group"
          const isDotHighlight = !isPill && (isActive || (isLatest && !activeTurnId))

          const primaryTurn = node.kind === "group" ? node.turns[0] : node.pair
          const ariaLabel =
            node.kind === "group"
              ? `跳转到 ${node.title}（${node.turns.length} 轮）`
              : `跳转到第 ${node.pair.index + 1} 轮：${node.pair.userText.slice(0, 40)}`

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
                isPill ? "h-5" : isDotHighlight ? "h-3.5" : "h-3.5",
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
                        ? "bg-zinc-800 ring-2 ring-zinc-300/60 dark:bg-zinc-100 dark:ring-zinc-600/60"
                        : isHovered
                          ? "bg-zinc-600 dark:bg-zinc-300"
                          : "bg-zinc-300/85 group-hover:bg-zinc-500 dark:bg-zinc-600/85 dark:group-hover:bg-zinc-400",
                )}
              />
            </button>
          )
        })}
      </div>

      {/* Hover Preview Card: Compact Card for Single Dot | Interactive Multi-Row List Card for Pill */}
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
              <div className="line-clamp-2 text-[12.5px] leading-snug font-medium text-zinc-900 dark:text-zinc-100">
                {hoveredNode.pair.userText || "(空输入)"}
                {(hoveredNode.pair.attachmentCount ?? 0) > 0 && (
                  <span className="font-normal text-zinc-400 dark:text-zinc-500">
                    {" "}
                    ({hoveredNode.pair.attachmentCount} 附件)
                  </span>
                )}
              </div>
              <div className="mt-1 line-clamp-3 text-[11.5px] leading-relaxed text-zinc-500 dark:text-zinc-400">
                {hoveredNode.pair.assistantPreview || "等待助手回复…"}
              </div>
              <div className="mt-2 flex items-center justify-between gap-2 border-t border-zinc-100 pt-1.5 text-[11px] text-zinc-400 dark:border-zinc-800">
                <div className="flex min-w-0 items-center gap-1.5">
                  <span className="font-mono text-zinc-500 dark:text-zinc-400">
                    {hoveredNode.pair.index + 1} / {turnPairs.length}
                  </span>
                  {hoveredNode.pair.toolCount > 0 && (
                    <span className="inline-flex items-center gap-0.5 rounded bg-zinc-100 px-1.5 py-0.5 font-mono text-[10px] text-zinc-600 dark:bg-zinc-800 dark:text-zinc-300">
                      <Wrench className="h-2.5 w-2.5" />
                      {hoveredNode.pair.toolCount} 工具
                    </span>
                  )}
                  {hoveredNode.pair.hasError && (
                    <span className="rounded bg-rose-50 px-1.5 py-0.5 text-[10px] font-medium text-rose-600 dark:bg-rose-500/16 dark:text-rose-400">
                      异常
                    </span>
                  )}
                </div>
                {hoveredNode.pair.timestamp && (
                  <span className="shrink-0 font-mono text-[10.5px] text-zinc-400">
                    {hoveredNode.pair.timestamp}
                  </span>
                )}
              </div>
            </button>
          ) : (
            <div>
              {/* Pill Multi-Row Header */}
              <div className="flex items-center justify-between gap-2 border-b border-zinc-100 bg-zinc-50/75 px-3 py-2 text-[11.5px] dark:border-zinc-800 dark:bg-[#0C0C0E]/80">
                <span className="flex min-w-0 items-center gap-1.5 font-semibold text-zinc-800 dark:text-zinc-100">
                  {hoveredNode.kind === "group" && hoveredNode.isCompacted && (
                    <span className="h-2 w-2 shrink-0 rounded-full bg-teal-500 dark:bg-teal-400" />
                  )}
                  <span className="truncate">
                    {hoveredNode.kind === "group"
                      ? hoveredNode.title
                      : `第 ${hoveredNode.pair.index + 1} 轮 · 含插话`}
                  </span>
                </span>
                <span className="shrink-0 truncate font-mono text-[10.5px] text-zinc-400">
                  {hoveredNode.timeRange ? `${hoveredNode.timeRange} · ` : ""}
                  {hoveredNode.kind === "group"
                    ? `${hoveredNode.turns.length} 轮`
                    : `含 ${hoveredNode.rows.length} 条消息`}
                </span>
              </div>

              {/* Clickable Compact Rows */}
              <div className="max-h-56 divide-y divide-zinc-100/80 overflow-y-auto p-1 dark:divide-zinc-800/70">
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
                          ? "bg-zinc-100 text-zinc-900 dark:bg-zinc-800 dark:text-zinc-100"
                          : "text-zinc-700 hover:bg-zinc-100/75 dark:text-zinc-200 dark:hover:bg-zinc-800/75",
                      )}
                    >
                      <span className="w-9 shrink-0 font-mono text-[10.5px] text-zinc-400">
                        {row.timestamp || `#${row.turnIndex + 1}`}
                      </span>
                      {row.isSteer && (
                        <span className="shrink-0 rounded bg-blue-50 px-1 py-0.5 text-[9.5px] font-medium text-blue-600 dark:bg-blue-500/16 dark:text-blue-300">
                          插话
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

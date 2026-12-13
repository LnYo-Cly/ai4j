import type { TFunction } from "i18next"
import { Wrench } from "lucide-react"
import { useCallback, useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import { cn } from "@/lib/utils"

export interface MinimapSubMessage { id: string; text: string; timestamp?: string; anchorId?: string; kind: "user" | "steer" }
export interface MinimapTurnPair { id: string; index: number; userText: string; assistantPreview: string; timestamp?: string; attachmentCount?: number; toolCount: number; steerCount?: number; subMessages?: MinimapSubMessage[]; hasError: boolean }
export interface MinimapCompactBoundary { afterPairIndex: number; label: string }

interface RailRow { id: string; turnId: string; turnIndex: number; anchorId?: string; timestamp?: string; text: string; isSteer: boolean }
type RailNode =
  | { kind: "single"; key: string; pair: MinimapTurnPair; isLatest: boolean }
  | { kind: "steered"; key: string; pair: MinimapTurnPair; isLatest: boolean; rows: RailRow[]; timeRange: string }
  | { kind: "group"; key: string; title: string; isCompacted?: boolean; turns: MinimapTurnPair[]; hasError: boolean; timeRange: string; rows: RailRow[] }

interface ConversationMinimapProps {
  turnPairs: MinimapTurnPair[]
  activeTurnId: string | null
  compactedBeforeTurnIndex?: number
  compactBoundaries?: MinimapCompactBoundary[]
  onJumpToTurn: (turnId: string, index: number, anchorId?: string) => void
}

function buildTimeRange(timestamps: Array<string | undefined>): string {
  const valid = timestamps.filter((ts): ts is string => Boolean(ts?.trim()))
  return valid.length === 0 ? "" : valid[0] === valid[valid.length - 1] ? valid[0] : `${valid[0]} – ${valid[valid.length - 1]}`
}

const toSubRow = (pair: MinimapTurnPair, sub: MinimapSubMessage, emptyLabel: string): RailRow => ({
  id: sub.id, turnId: pair.id, turnIndex: pair.index, anchorId: sub.anchorId, timestamp: sub.timestamp || pair.timestamp, text: sub.text || emptyLabel, isSteer: sub.kind === "steer",
})

function buildRailNodes(turnPairs: MinimapTurnPair[], compactBoundaries: MinimapCompactBoundary[] | undefined, compactedBeforeTurnIndex: number | undefined, t: TFunction): RailNode[] {
  if (turnPairs.length === 0) return []
  const emptyLabel = t("minimapWave3.emptyInput")

  const toIndividual = (pair: MinimapTurnPair): RailNode => {
    const isLatest = pair.index === turnPairs.length - 1
    if ((pair.steerCount ?? 0) > 0 && pair.subMessages && pair.subMessages.length > 1) {
      const rows = pair.subMessages.map((sub) => toSubRow(pair, sub, emptyLabel))
      return { kind: "steered", key: `steered:${pair.id}`, pair, isLatest, rows, timeRange: buildTimeRange(rows.map((r) => r.timestamp)) }
    }
    return { kind: "single", key: `single:${pair.id}`, pair, isLatest }
  }

  const toGroup = (chunk: MinimapTurnPair[], title: string, keyPrefix: string, isCompacted = false): RailNode => ({
    kind: "group",
    key: `${keyPrefix}:${chunk[0].id}-${chunk[chunk.length - 1].id}`,
    title,
    isCompacted,
    turns: chunk,
    hasError: chunk.some((c) => c.hasError),
    timeRange: buildTimeRange(chunk.map((c) => c.timestamp)),
    rows: chunk.flatMap((p) =>
      p.subMessages && p.subMessages.length > 1
        ? p.subMessages.map((sub) => toSubRow(p, sub, emptyLabel))
        : [{ id: p.id, turnId: p.id, turnIndex: p.index, timestamp: p.timestamp, text: p.userText + ((p.attachmentCount ?? 0) > 0 ? ` ${t("minimapWave3.attachmentsCount", { count: p.attachmentCount })}` : ""), isSteer: false }],
    ),
  })

  const normalized: MinimapCompactBoundary[] = []
  if (compactBoundaries?.length) {
    const sorted = [...compactBoundaries].filter((b) => Number.isFinite(b.afterPairIndex) && b.afterPairIndex >= 0).sort((a, b) => a.afterPairIndex - b.afterPairIndex)
    for (const b of sorted) {
      const clamped = Math.min(turnPairs.length - 1, Math.floor(b.afterPairIndex))
      const prev = normalized[normalized.length - 1]
      if (prev && prev.afterPairIndex === clamped) prev.label = b.label || prev.label
      else normalized.push({ afterPairIndex: clamped, label: b.label })
    }
  } else if (compactedBeforeTurnIndex && compactedBeforeTurnIndex > 0) {
    const clamped = Math.min(turnPairs.length - 1, Math.floor(compactedBeforeTurnIndex) - 1)
    if (clamped >= 0) normalized.push({ afterPairIndex: clamped, label: t("minimapWave3.compactedTurns", { count: clamped + 1 }) })
  }

  if (normalized.length === 0 && turnPairs.length < 4) return []

  const result: RailNode[] = []
  let cursor = 0
  for (const b of normalized) {
    const end = Math.min(turnPairs.length, b.afterPairIndex + 1)
    if (end <= cursor) continue
    const chunk = turnPairs.slice(cursor, end)
    result.push(toGroup(chunk, b.label?.trim() || t("minimapWave3.compactedTurns", { count: chunk.length }), "compact", true))
    cursor = end
  }

  const uncompacted = turnPairs.slice(cursor)
  const splitAt = uncompacted.length > 20 ? uncompacted.length - 12 : 0
  for (let i = 0; i < splitAt; i += 5) {
    const chunk = uncompacted.slice(i, Math.min(splitAt, i + 5))
    result.push(chunk.length === 1 ? toIndividual(chunk[0]) : toGroup(chunk, t("minimapWave3.turnRange", { from: chunk[0].index + 1, to: chunk[chunk.length - 1].index + 1 }), "group"))
  }
  for (const pair of uncompacted.slice(splitAt)) result.push(toIndividual(pair))
  return result
}

function getIndicatorTone(hasError: boolean, isCompacted: boolean, isDotHighlight: boolean, isActive: boolean, isHovered: boolean): string {
  if (hasError) return isActive || isHovered ? "bg-rose-500 ring-2 ring-rose-300/70 dark:bg-rose-400 dark:ring-rose-500/40" : "bg-rose-400/85 group-hover:bg-rose-500 dark:bg-rose-500/85"
  if (isCompacted) return isActive || isHovered ? "bg-teal-600 ring-2 ring-teal-300/70 dark:bg-teal-400 dark:ring-teal-500/40" : "bg-teal-500/70 group-hover:bg-teal-600 dark:bg-teal-400/75 dark:group-hover:bg-teal-300"
  if (isDotHighlight) return "bg-[var(--ai4j-text-primary)] ring-2 ring-[var(--ai4j-border-strong)]"
  return isHovered ? "bg-[var(--ai4j-text-secondary)]" : "bg-[var(--ai4j-border-strong)] group-hover:bg-[var(--ai4j-text-muted)]"
}

export function ConversationMinimap({ turnPairs, activeTurnId, compactedBeforeTurnIndex, compactBoundaries, onJumpToTurn }: ConversationMinimapProps) {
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

  useEffect(() => clearLeaveTimer, [clearLeaveTimer])
  const nodes = useMemo(() => buildRailNodes(turnPairs, compactBoundaries, compactedBeforeTurnIndex, t), [compactBoundaries, compactedBeforeTurnIndex, t, turnPairs])
  const hoveredNode = useMemo(() => (hovered ? nodes.find((n) => n.key === hovered.nodeKey) ?? null : null), [hovered, nodes])
  if (nodes.length === 0) return null

  const handleNodeEnter = (nodeKey: string, btnEl: HTMLButtonElement) => {
    clearLeaveTimer()
    const rail = railRef.current
    if (!rail) return setHovered({ nodeKey, topPx: 0 })
    const railRect = rail.getBoundingClientRect()
    const btnRect = btnEl.getBoundingClientRect()
    setHovered({ nodeKey, topPx: Math.max(28, Math.min(railRect.height - 28, btnRect.top - railRect.top + btnRect.height / 2)) })
  }

  return (
    <div ref={railRef} onMouseLeave={scheduleClose} aria-label={t("minimapWave3.railAria")} className="pointer-events-auto absolute top-1/2 right-2.5 z-20 hidden max-h-[72%] w-6 -translate-y-1/2 flex-col items-center opacity-35 transition-opacity duration-200 hover:opacity-100 focus-within:opacity-100 md:flex">
      <div className="flex max-h-full w-full flex-col items-center gap-1 overflow-y-auto py-2 [scrollbar-width:none] [&::-webkit-scrollbar]:hidden">
        {nodes.map((node) => {
          const isHovered = hovered?.nodeKey === node.key
          const isActive = node.kind === "group" ? node.turns.some((item) => item.id === activeTurnId) : node.pair.id === activeTurnId
          const hasError = node.kind === "group" ? node.hasError : node.pair.hasError
          const isCompactedPill = node.kind === "group" && Boolean(node.isCompacted)
          const isPill = node.kind !== "single"
          const isDotHighlight = !isPill && (isActive || (node.isLatest && !activeTurnId))
          const primaryTurn = node.kind === "group" ? node.turns[0] : node.pair
          const ariaLabel = node.kind === "group" ? t("minimapWave3.jumpGroupAria", { title: node.title, count: node.turns.length }) : t("minimapWave3.jumpTurnAria", { index: node.pair.index + 1, preview: node.pair.userText.slice(0, 40) })
          const sizeCls = isCompactedPill ? "h-[16px] w-[4px]" : isPill ? "h-[14px] w-[4px]" : isDotHighlight ? "h-[6px] w-[6px]" : "h-[10px] w-[3px]"
          return (
            <button key={node.key} type="button" data-minimap-turn={primaryTurn.id} aria-label={ariaLabel} onMouseEnter={(e) => handleNodeEnter(node.key, e.currentTarget)} onFocus={(e) => handleNodeEnter(node.key, e.currentTarget)} onBlur={scheduleClose} onClick={() => onJumpToTurn(primaryTurn.id, primaryTurn.index)} className={cn("group flex w-6 shrink-0 items-center justify-center rounded-md focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[var(--ai4j-accent)] focus-visible:ring-offset-1 focus-visible:ring-offset-[var(--ai4j-page-bg,var(--ai4j-surface-0))] cursor-pointer", isPill ? "h-5" : "h-3.5")}>
              <span className={cn("rounded-full transition-[background-color,opacity,transform] duration-150", sizeCls, getIndicatorTone(hasError, isCompactedPill, isDotHighlight, isActive, isHovered))} />
            </button>
          )
        })}
      </div>

      {hovered && hoveredNode && (
        <div onMouseEnter={clearLeaveTimer} onMouseLeave={scheduleClose} style={{ top: `${hovered.topPx}px` }} className={cn("absolute right-7 z-30 -translate-y-1/2 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-overlay)] shadow-[var(--ai4j-shadow-md)] backdrop-blur-md", hoveredNode.kind === "single" ? "w-[270px] p-3" : "w-[310px] overflow-hidden")}>
          {hoveredNode.kind === "single" ? (
            <button type="button" onClick={() => onJumpToTurn(hoveredNode.pair.id, hoveredNode.pair.index)} className="block w-full text-left cursor-pointer">
              <div className="line-clamp-2 text-[12px] leading-snug font-medium text-[var(--ai4j-text-primary)]">
                {hoveredNode.pair.userText || t("minimapWave3.emptyInput")}
                {(hoveredNode.pair.attachmentCount ?? 0) > 0 && <span className="font-normal text-[var(--ai4j-text-dim)]"> {t("minimapWave3.attachmentsCount", { count: hoveredNode.pair.attachmentCount })}</span>}
              </div>
              <div className="mt-1 line-clamp-3 text-[12px] leading-relaxed text-[var(--ai4j-text-muted)]">{hoveredNode.pair.assistantPreview || t("minimapWave3.waitingAssistant")}</div>
              <div className="mt-2 flex items-center justify-between gap-2 border-t border-[var(--ai4j-border-subtle)] pt-1.5 text-[12px] text-[var(--ai4j-text-dim)]">
                <div className="flex min-w-0 items-center gap-1.5">
                  <span className="font-mono text-[var(--ai4j-text-muted)]">{hoveredNode.pair.index + 1} / {turnPairs.length}</span>
                  {hoveredNode.pair.toolCount > 0 && <span className="inline-flex items-center gap-0.5 rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 font-mono text-[12px] text-[var(--ai4j-text-secondary)]"><Wrench className="h-2.5 w-2.5" />{t("minimapWave3.toolsCount", { count: hoveredNode.pair.toolCount })}</span>}
                  {hoveredNode.pair.hasError && <span className="rounded bg-rose-500/15 px-1.5 py-0.5 text-[12px] font-medium text-rose-600 dark:text-rose-400">{t("minimapWave3.errorBadge")}</span>}
                </div>
                {hoveredNode.pair.timestamp && <span className="shrink-0 font-mono text-[12px] text-[var(--ai4j-text-dim)]">{hoveredNode.pair.timestamp}</span>}
              </div>
            </button>
          ) : (
            <div>
              <div className="flex items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-2 text-[12px]">
                <span className="flex min-w-0 items-center gap-1.5 font-semibold text-[var(--ai4j-text-primary)]">
                  {hoveredNode.kind === "group" && hoveredNode.isCompacted && <span className="h-2 w-2 shrink-0 rounded-full bg-teal-500 dark:bg-teal-400" />}
                  <span className="truncate">{hoveredNode.kind === "group" ? hoveredNode.title : t("minimapWave3.steeredTitle", { index: hoveredNode.pair.index + 1 })}</span>
                </span>
                <span className="shrink-0 truncate font-mono text-[12px] text-[var(--ai4j-text-dim)]">
                  {hoveredNode.timeRange ? `${hoveredNode.timeRange} ` : ""}
                  {hoveredNode.kind === "group" ? t("minimapWave3.turnsCount", { count: hoveredNode.turns.length }) : t("minimapWave3.messagesCount", { count: hoveredNode.rows.length })}
                </span>
              </div>
              <div className="max-h-56 divide-y divide-[var(--ai4j-border-subtle)] overflow-y-auto p-1">
                {hoveredNode.rows.map((row) => (
                  <button
                    key={row.id}
                    type="button"
                    data-minimap-row={row.turnId}
                    onClick={() => {
                      onJumpToTurn(row.turnId, row.turnIndex, row.anchorId)
                      setHovered(null)
                    }}
                    className={cn("flex w-full items-center gap-2 rounded-lg px-2 py-1.5 text-left transition-colors cursor-pointer", activeTurnId === row.turnId && !row.isSteer ? "bg-[var(--ai4j-alpha-soft)] text-[var(--ai4j-text-primary)]" : "text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-subtle)]")}
                  >
                    <span className="w-9 shrink-0 font-mono text-[12px] text-[var(--ai4j-text-dim)]">{row.timestamp || `#${row.turnIndex + 1}`}</span>
                    {row.isSteer && <span className="shrink-0 rounded bg-[var(--ai4j-accent-soft)] px-1 py-0.5 text-[12px] font-medium text-[var(--ai4j-accent)]">{t("minimapWave3.steerBadge")}</span>}
                    <span className="min-w-0 flex-1 truncate text-[12px] leading-snug">{row.text}</span>
                  </button>
                ))}
              </div>
            </div>
          )}
        </div>
      )}
    </div>
  )
}

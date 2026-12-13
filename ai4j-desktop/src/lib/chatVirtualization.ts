import type { ChatTurn } from "@/types"

export const VIRTUALIZATION_TURN_THRESHOLD = 40
export const DEFAULT_VIRTUAL_OVERSCAN_PX = 640
export const DEFAULT_VIRTUAL_VIEWPORT_PX = 820
export const MIN_PINNED_TAIL_TURNS = 14

export interface VirtualWindowInput {
  turns: ReadonlyArray<ChatTurn>
  measuredHeights: ReadonlyMap<string, number>
  scrollTop: number
  viewportHeight: number
  pinnedAtBottom: boolean
  threshold?: number
  overscanPx?: number
}

export interface VirtualWindowRange {
  virtualized: boolean
  startIndex: number
  endIndex: number
  topSpacerPx: number
  bottomSpacerPx: number
  totalEstimatedHeightPx: number
}

export function estimateTurnHeightPx(turn: ChatTurn): number {
  if (turn.role === "compact") return 76
  const textLen = turn.text ? turn.text.length : 0
  const lines = Math.max(1, Math.ceil(textLen / 72) + (turn.text ? (turn.text.match(/\n/g)?.length ?? 0) : 0))
  if (turn.role === "user") {
    const attachmentExtra = (turn.attachments?.length ?? 0) * 44
    return Math.min(420, 64 + Math.min(lines, 12) * 22 + attachmentExtra)
  }
  const toolCount = turn.tools?.length ?? 0
  const timelineCount = turn.timeline?.length ?? 0
  const thinkingExtra = turn.thinking ? 44 : 0
  const base = 96 + Math.min(lines, 24) * 22 + Math.max(toolCount, Math.floor(timelineCount / 2)) * 42 + thinkingExtra
  return Math.min(720, Math.max(112, base))
}

export function resolveTurnHeightPx(
  turn: ChatTurn,
  measuredHeights?: ReadonlyMap<string, number>,
): number {
  const measured = measuredHeights?.get(turn.id)
  return measured && measured > 20 ? measured : estimateTurnHeightPx(turn)
}

export interface EstimatedTurnOffset {
  index: number
  offsetPx: number
  heightPx: number
  totalHeightPx: number
}

export function estimateTurnOffset(
  turns: ReadonlyArray<ChatTurn>,
  targetTurnId: string,
  measuredHeights?: ReadonlyMap<string, number>,
): EstimatedTurnOffset | null {
  let targetIndex = -1
  let targetOffset = 0
  let targetHeight = 0
  let running = 0
  for (let i = 0; i < turns.length; i++) {
    const h = resolveTurnHeightPx(turns[i], measuredHeights)
    if (turns[i].id === targetTurnId) {
      targetIndex = i
      targetOffset = running
      targetHeight = h
    }
    running += h
  }
  if (targetIndex < 0) return null
  return {
    index: targetIndex,
    offsetPx: Math.round(targetOffset),
    heightPx: Math.round(targetHeight),
    totalHeightPx: Math.round(running),
  }
}

export function computeVirtualTurnWindow(input: VirtualWindowInput): VirtualWindowRange {
  const { turns, measuredHeights } = input
  const count = turns.length
  const threshold = input.threshold ?? VIRTUALIZATION_TURN_THRESHOLD
  if (count <= threshold) {
    return {
      virtualized: false,
      startIndex: 0,
      endIndex: count,
      topSpacerPx: 0,
      bottomSpacerPx: 0,
      totalEstimatedHeightPx: 0,
    }
  }

  const overscanPx = Math.max(0, input.overscanPx ?? DEFAULT_VIRTUAL_OVERSCAN_PX)
  const viewportHeight = input.viewportHeight > 0 ? input.viewportHeight : DEFAULT_VIRTUAL_VIEWPORT_PX
  const heights = new Array<number>(count)
  const offsets = new Array<number>(count + 1)
  offsets[0] = 0
  for (let i = 0; i < count; i++) {
    const h = resolveTurnHeightPx(turns[i], measuredHeights)
    heights[i] = h
    offsets[i + 1] = offsets[i] + h
  }
  const totalHeight = offsets[count]

  let startIndex = 0
  let endIndex = count

  if (input.pinnedAtBottom) {
    const minTailStart = Math.max(0, count - MIN_PINNED_TAIL_TURNS)
    const targetTop = Math.max(0, totalHeight - viewportHeight - overscanPx)
    let lo = 0
    let hi = minTailStart
    while (lo < hi) {
      const mid = (lo + hi) >>> 1
      if (offsets[mid + 1] < targetTop) lo = mid + 1
      else hi = mid
    }
    startIndex = Math.min(lo, minTailStart)
    endIndex = count
  } else {
    const clampedTop = Math.max(0, Math.min(input.scrollTop, totalHeight))
    const viewTop = Math.max(0, clampedTop - overscanPx)
    const viewBottom = clampedTop + viewportHeight + overscanPx

    let lo = 0
    let hi = count - 1
    while (lo < hi) {
      const mid = (lo + hi) >>> 1
      if (offsets[mid + 1] < viewTop) lo = mid + 1
      else hi = mid
    }
    startIndex = lo

    lo = startIndex
    hi = count
    while (lo < hi) {
      const mid = (lo + hi) >>> 1
      if (offsets[mid] <= viewBottom) lo = mid + 1
      else hi = mid
    }
    endIndex = Math.min(count, Math.max(startIndex + 1, lo))

    // Always keep any active streaming turn mounted so streaming deltas never lose their anchor
    for (let i = count - 1; i >= 0; i--) {
      if (turns[i].streaming) {
        if (i >= endIndex) endIndex = i + 1
        if (i < startIndex) startIndex = i
        break
      }
    }
  }

  return {
    virtualized: true,
    startIndex,
    endIndex,
    topSpacerPx: Math.round(offsets[startIndex]),
    bottomSpacerPx: Math.round(totalHeight - offsets[endIndex]),
    totalEstimatedHeightPx: Math.round(totalHeight),
  }
}

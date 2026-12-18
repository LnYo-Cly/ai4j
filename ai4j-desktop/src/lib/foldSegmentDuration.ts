export interface FoldSegmentTiming {
  segmentIndex: number
  startedAtMs?: number
  completedAtMs?: number
  durationMs?: number
}

export interface ResolveFoldSegmentDurationInput {
  foldSegments?: FoldSegmentTiming[]
  foldOrdinal: number
  foldSegmentCount: number
  isFinalSeg: boolean
  streaming: boolean
  turnDurationMs?: number
}

function positiveTiming(entry: FoldSegmentTiming | undefined): number | undefined {
  if (!entry) return undefined
  if (typeof entry.durationMs === "number" && entry.durationMs > 0) return entry.durationMs
  if (typeof entry.startedAtMs === "number" && typeof entry.completedAtMs === "number") {
    const delta = entry.completedAtMs - entry.startedAtMs
    if (delta > 0) return delta
  }
  return undefined
}

/**
 * Resolves the elapsed time shown on one folded segment header.
 *
 * - Multi-segment turns (`foldSegmentCount > 1`): each fold segment uses its own persisted duration
 *   (matched by `segmentIndex` first, then array position), so interleaved replies display
 *   independent durations instead of the aggregate turn duration.
 * - Single-segment turns keep the legacy behavior: only the final fold of a settled turn falls back
 *   to the turn-level duration.
 */
export function resolveFoldSegmentDurationMs({
  foldSegments,
  foldOrdinal,
  foldSegmentCount,
  isFinalSeg,
  streaming,
  turnDurationMs,
}: ResolveFoldSegmentDurationInput): number | undefined {
  if (Array.isArray(foldSegments) && foldSegments.length > 0) {
    const byIndex = foldSegments.find((entry) => entry.segmentIndex === foldOrdinal)
    const byPosition = foldSegments[foldOrdinal]
    const own = positiveTiming(byIndex) ?? positiveTiming(byPosition)
    if (own !== undefined) return own
    if (foldSegmentCount > 1) return undefined
  }
  return !streaming && isFinalSeg && foldSegmentCount === 1 ? turnDurationMs : undefined
}

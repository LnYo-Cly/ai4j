/**
 * Pure active-turn resolution for the left conversation minimap rail.
 *
 * When the chat viewport is scrolled to (or pinned near) the bottom — such as right
 * after starting a brand-new turn whose bubble still sits near the bottom of the
 * viewport — the latest anchor must be highlighted rather than staying stuck on
 * the preceding turn whose top edge is still above the 110px header threshold.
 */

export interface MinimapAnchorMeasure {
  id: string
  topRelativeToContainer: number
}

export interface MinimapViewportMeasure {
  scrollTop: number
  clientHeight: number
  scrollHeight: number
  anchors: MinimapAnchorMeasure[]
  topThresholdPx?: number
  bottomTolerancePx?: number
}

export function resolveActiveMinimapTurnId({
  scrollTop,
  clientHeight,
  scrollHeight,
  anchors,
  topThresholdPx = 110,
  bottomTolerancePx = 28,
}: MinimapViewportMeasure): string | null {
  if (anchors.length === 0) return null

  const distFromBottom = scrollHeight - scrollTop - clientHeight
  if (distFromBottom <= bottomTolerancePx) {
    return anchors[anchors.length - 1].id
  }

  let bestId = anchors[0].id
  for (let i = 0; i < anchors.length; i++) {
    if (anchors[i].topRelativeToContainer <= topThresholdPx) {
      bestId = anchors[i].id
    } else {
      break
    }
  }
  return bestId
}

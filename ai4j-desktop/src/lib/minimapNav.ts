export interface MinimapAnchorMeasure { id: string; topRelativeToContainer: number }
export interface MinimapViewportMeasure {
  scrollTop: number; clientHeight: number; scrollHeight: number
  anchors: MinimapAnchorMeasure[]; topThresholdPx?: number; bottomTolerancePx?: number
}

export function resolveActiveMinimapTurnId({
  scrollTop, clientHeight, scrollHeight, anchors, topThresholdPx = 110, bottomTolerancePx = 28,
}: MinimapViewportMeasure): string | null {
  if (anchors.length === 0) return null
  if (scrollHeight - scrollTop - clientHeight <= bottomTolerancePx) return anchors[anchors.length - 1].id
  let bestId = anchors[0].id
  for (const anchor of anchors) {
    if (anchor.topRelativeToContainer > topThresholdPx) break
    bestId = anchor.id
  }
  return bestId
}

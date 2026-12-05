export const MIN_GUI_ZOOM = 80
export const MAX_GUI_ZOOM = 150
export const GUI_ZOOM_STEP = 10
export const DEFAULT_GUI_ZOOM = 100

export function clampZoomPercent(value: unknown, fallback = DEFAULT_GUI_ZOOM): number {
  const n = typeof value === "number" ? value : typeof value === "string" ? Number(value) : Number.NaN
  return Number.isFinite(n) ? Math.max(MIN_GUI_ZOOM, Math.min(MAX_GUI_ZOOM, Math.round(n))) : fallback
}

export function stepZoomPercent(current: number, direction: 1 | -1): number {
  const clamped = clampZoomPercent(current)
  const snapped = Math.round(clamped / GUI_ZOOM_STEP) * GUI_ZOOM_STEP
  return clampZoomPercent(snapped + direction * GUI_ZOOM_STEP)
}

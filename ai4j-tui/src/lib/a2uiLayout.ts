import type { A2uiCallDescriptor, A2uiComponent, A2uiSurfaceState } from "../client/a2uiTypes.js"
import type { ChatTurn, ChatTurnSegment } from "../data/demoSession.js"
import { resolveCallDirective, resolveDynamicValue } from "./a2uiStore.js"

export interface NormalizedChoiceOption {
  value: string
  label: string
}

export function normalizeChoiceOptions(raw: unknown): NormalizedChoiceOption[] {
  if (!Array.isArray(raw)) return []
  return raw
    .map((item): NormalizedChoiceOption | null => {
      if (typeof item === "string" || typeof item === "number") {
        const s = String(item)
        return { value: s, label: s }
      }
      if (item && typeof item === "object") {
        const rec = item as Record<string, unknown>
        const value = rec.value ?? rec.id ?? rec.label
        const label = rec.label ?? rec.title ?? rec.value
        if (value !== undefined) {
          return { value: String(value), label: String(label ?? value) }
        }
      }
      return null
    })
    .filter((x): x is NormalizedChoiceOption => x !== null)
}

export function isRpcCallDescriptor(call: A2uiCallDescriptor): boolean {
  return Boolean(call.catalogId) || call.name.includes(".")
}

export function resolveSurfaceEffectiveRootId(surface: A2uiSurfaceState): string {
  const root = surface.components[surface.rootId]
  if (root?.component === "Card") {
    const childId =
      typeof root.child === "string"
        ? root.child
        : Array.isArray(root.children) && root.children.length === 1
          ? root.children[0]
          : undefined
    if (childId && surface.components[childId]) return childId
  }
  return surface.rootId
}

/**
 * Suppresses a duplicate leading heading Text component when its text matches the
 * surface header title (common in ask_user generated forms).
 */
export function findDuplicateLeadingTitleId(surface: A2uiSurfaceState): string | null {
  const title = surface.title?.trim()
  if (!title) return null
  const normalizedTitle = title.toLowerCase()
  let cursor: A2uiComponent | undefined = surface.components[resolveSurfaceEffectiveRootId(surface)]
  const visited = new Set<string>()
  while (cursor && !visited.has(cursor.id)) {
    visited.add(cursor.id)
    if (cursor.component === "Text") {
      const txt = String(
        resolveDynamicValue(cursor.text ?? cursor.value ?? "", surface.dataModel) ?? "",
      ).trim()
      return txt.toLowerCase() === normalizedTitle ? cursor.id : null
    }
    if (cursor.component === "Column" || cursor.component === "Card") {
      const firstId: string | undefined =
        typeof cursor.child === "string"
          ? cursor.child
          : Array.isArray(cursor.children) && cursor.children.length > 0
            ? cursor.children[0]
            : undefined
      cursor = firstId ? surface.components[firstId] : undefined
      continue
    }
    break
  }
  return null
}

export interface SurfaceActionButtonRef {
  index: number
  componentId: string
  label: string
  variant: string
  call: A2uiCallDescriptor
}

const INTERACTIVE_TYPES = new Set([
  "TextField",
  "DateTimeInput",
  "ChoicePicker",
  "Slider",
  "CheckBox",
  "Button",
])

export function collectInteractiveControlIds(surface: A2uiSurfaceState): string[] {
  const out: string[] = []
  const visited = new Set<string>()
  const walk = (id: string) => {
    if (!id || visited.has(id)) return
    visited.add(id)
    const comp = surface.components[id]
    if (!comp) return
    if (INTERACTIVE_TYPES.has(comp.component)) {
      out.push(comp.id)
    }
    if (typeof comp.child === "string") walk(comp.child)
    if (Array.isArray(comp.children)) {
      for (const c of comp.children) {
        if (typeof c === "string") walk(c)
      }
    }
    if (Array.isArray(comp.tabs)) {
      for (const t of comp.tabs) {
        if (t && typeof t === "object" && typeof (t as Record<string, unknown>).child === "string") {
          walk(String((t as Record<string, unknown>).child))
        }
      }
    }
  }
  walk(resolveSurfaceEffectiveRootId(surface))
  return out
}

export function collectActiveActionButtons(surface: A2uiSurfaceState): SurfaceActionButtonRef[] {
  if (surface.state !== "active") return []
  const buttons: SurfaceActionButtonRef[] = []
  const ids = collectInteractiveControlIds(surface)
  for (const id of ids) {
    const comp = surface.components[id]
    if (!comp || comp.component !== "Button") continue
    const call = resolveCallDirective(comp.action ?? comp.onClick, surface.dataModel)
    if (!call) continue
    const label = String(
      resolveDynamicValue(comp.label ?? comp.text ?? "Submit", surface.dataModel) ?? "Submit",
    )
    const variant = String(comp.variant ?? "primary").toLowerCase()
    buttons.push({
      index: buttons.length + 1,
      componentId: comp.id,
      label,
      variant,
      call,
    })
  }
  return buttons
}

/** Appends streaming text delta to a turn while preserving chronological `segments`. */
export function appendTurnTextDelta(turn: ChatTurn, delta: string): ChatTurn {
  if (!delta) return turn
  const nextText = turn.text + delta
  if (!turn.segments || turn.segments.length === 0) {
    return { ...turn, text: nextText }
  }
  const segs: ChatTurnSegment[] = [...turn.segments]
  const last = segs[segs.length - 1]
  if (last && last.kind === "text") {
    segs[segs.length - 1] = { kind: "text", text: last.text + delta }
  } else {
    segs.push({ kind: "text", text: delta })
  }
  return { ...turn, text: nextText, segments: segs }
}

/** Inserts an inline A2UI surface chronologically right after any prose emitted so far. */
export function insertInlineA2uiSegment(turn: ChatTurn, surfaceId: string): ChatTurn {
  if (!surfaceId) return turn
  const existingSegs: ChatTurnSegment[] =
    turn.segments && turn.segments.length > 0
      ? [...turn.segments]
      : turn.text.length > 0
        ? [{ kind: "text", text: turn.text }]
        : []
  if (existingSegs.some((s) => s.kind === "a2ui" && s.surfaceId === surfaceId)) {
    return turn.segments ? turn : { ...turn, segments: existingSegs }
  }
  existingSegs.push({ kind: "a2ui", surfaceId })
  return { ...turn, segments: existingSegs }
}

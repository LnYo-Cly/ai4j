import type {
  A2uiCallDescriptor,
  A2uiComponent,
  A2uiEnvelope,
  A2uiLifecycleState,
  A2uiSurfaceRecord,
  A2uiSurfaceState,
} from "../client/a2uiTypes.js"
import type { ChatTurn, ChatTurnSegment } from "../data/demoSession.js"
import { resolveCallDirective, resolveDynamicValue } from "./a2uiStore.js"
import { isComponentDisabled, isComponentVisible } from "./a2uiDataHelpers.js"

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
    if (!comp || !isComponentVisible(comp, surface.dataModel)) return
    if (INTERACTIVE_TYPES.has(comp.component) && !isComponentDisabled(comp, surface.dataModel)) {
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
  const visited = new Set<string>()
  const walk = (id: string) => {
    if (!id || visited.has(id)) return
    visited.add(id)
    const comp = surface.components[id]
    if (!comp || !isComponentVisible(comp, surface.dataModel)) return
    if (comp.component === "Button" && !isComponentDisabled(comp, surface.dataModel)) {
      const call = resolveCallDirective(comp.action ?? comp.onClick, surface.dataModel)
      if (call) {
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
    } else if (comp.component === "DiffView" && !isComponentDisabled(comp, surface.dataModel) && Array.isArray(comp.actions)) {
      const filePath = String(resolveDynamicValue(comp.filePath ?? comp.path, surface.dataModel) ?? "").trim()
      comp.actions.forEach((rawAct, idx) => {
        if (!rawAct || typeof rawAct !== "object") return
        const rec = rawAct as Record<string, unknown>
        const call = resolveCallDirective(rec.action, surface.dataModel)
        if (!call) return
        const label = String(resolveDynamicValue(rec.label ?? "Action", surface.dataModel) ?? "Action")
        const variant = String(rec.variant ?? "primary").toLowerCase()
        const args = filePath && !(call.args && "filePath" in call.args)
          ? { ...(call.args || {}), filePath }
          : call.args
        buttons.push({
          index: buttons.length + 1,
          componentId: `${comp.id}:action:${idx}`,
          label,
          variant,
          call: { ...call, args },
        })
      })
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

/** Removes an inline A2UI segment (e.g. an aborted open-tag streaming placeholder). */
export function removeInlineA2uiSegment(turn: ChatTurn, surfaceId: string): ChatTurn {
  if (!surfaceId || !turn.segments || turn.segments.length === 0) return turn
  if (!turn.segments.some((s) => s.kind === "a2ui" && s.surfaceId === surfaceId)) return turn
  const merged: ChatTurnSegment[] = []
  for (const seg of turn.segments) {
    if (seg.kind === "a2ui" && seg.surfaceId === surfaceId) continue
    const prev = merged[merged.length - 1]
    if (seg.kind === "text" && prev && prev.kind === "text") {
      merged[merged.length - 1] = { kind: "text", text: prev.text + seg.text }
    } else {
      merged.push(seg)
    }
  }
  const hasA2ui = merged.some((s) => s.kind === "a2ui")
  return hasA2ui ? { ...turn, segments: merged } : { ...turn, segments: undefined }
}

const RAW_A2UI_TAG_RE = /<a2ui\b[^>]*>[\s\S]*?<\/a2ui>/gi
const UNCLOSED_A2UI_TAG_RE = /<a2ui\b[^>]*>[\s\S]*$/i

/** Strips residual raw `<a2ui>` protocol tags from persisted assistant prose. */
export function stripRawA2uiTags(raw: string): string {
  if (!raw || !raw.includes("<a2ui")) return raw
  return raw.replace(RAW_A2UI_TAG_RE, "").replace(UNCLOSED_A2UI_TAG_RE, "").replace(/\n{3,}/g, "\n\n").trim()
}

/** Produces a concise 1-line summary hint for a collapsed historical A2UI surface. */
export function buildCollapsedA2uiHint(surface: A2uiSurfaceState): string {
  let charts = 0
  let tables = 0
  let diffs = 0
  let metrics = 0
  let progress = 0
  let actions = 0
  for (const comp of Object.values(surface.components)) {
    if (!comp) continue
    if (comp.component === "Chart") charts += 1
    else if (comp.component === "DataTable") tables += 1
    else if (comp.component === "DiffView") diffs += 1
    else if (comp.component === "KeyValueMetric") metrics += 1
    else if (comp.component === "ProgressBar") progress += 1
    else if (comp.component === "Button") actions += 1
  }
  const parts: string[] = []
  if (charts > 0) parts.push(`${charts} ${charts === 1 ? "chart" : "charts"}`)
  if (tables > 0) parts.push(`${tables} ${tables === 1 ? "table" : "tables"}`)
  if (diffs > 0) parts.push(`${diffs} ${diffs === 1 ? "diff" : "diffs"}`)
  if (metrics > 0) parts.push(`${metrics} ${metrics === 1 ? "metric" : "metrics"}`)
  if (progress > 0) parts.push(`${progress} progress`)
  if (actions > 0) parts.push(`${actions} ${actions === 1 ? "action" : "actions"}`)
  return parts.join(" · ")
}

/**
 * Normalizes `/api/session/resume` (and rewind) turns containing Slice A `segments`
 * (`{ type: "text" | "a2ui", ... }`) into OpenTUI `ChatTurn[]` plus any embedded
 * `A2uiSurfaceRecord[]` so replay places surfaces at exact chronological positions
 * with zero flash or race against `/api/a2ui/surfaces`.
 */
export function normalizeReplayedTurnsAndSurfaces(rawTurns: unknown[]): {
  turns: ChatTurn[]
  seededSurfaces: A2uiSurfaceRecord[]
} {
  const seededSurfaces: A2uiSurfaceRecord[] = []
  const seenSurfaceIds = new Set<string>()
  const turns: ChatTurn[] = []

  for (const item of rawTurns) {
    if (!item || typeof item !== "object") continue
    const rec = item as Record<string, unknown>
    const baseTurn = item as ChatTurn
    const cleanText = stripRawA2uiTags(typeof rec.text === "string" ? rec.text : "")
    const rawSegs = Array.isArray(rec.segments) ? rec.segments : null
    if (!rawSegs || rawSegs.length === 0) {
      turns.push({ ...baseTurn, text: cleanText })
      continue
    }

    const mappedSegs: ChatTurnSegment[] = []
    let hasA2ui = false
    for (const rawSeg of rawSegs) {
      if (!rawSeg || typeof rawSeg !== "object") continue
      const s = rawSeg as Record<string, unknown>
      const kind = String(s.kind ?? s.type ?? "").toLowerCase()
      if (kind === "a2ui") {
        const sid = typeof s.surfaceId === "string" ? s.surfaceId.trim() : ""
        if (!sid) continue
        hasA2ui = true
        if (!mappedSegs.some((m) => m.kind === "a2ui" && m.surfaceId === sid)) {
          mappedSegs.push({ kind: "a2ui", surfaceId: sid })
        }
        if (s.envelope && typeof s.envelope === "object" && !seenSurfaceIds.has(sid)) {
          seenSurfaceIds.add(sid)
          const rawId = typeof rec.id === "string" ? rec.id : ""
          const fallbackTurnId = rawId.startsWith("a-")
            ? rawId.slice(2)
            : rawId.endsWith("-a")
              ? rawId.slice(0, -2)
              : rawId
          seededSurfaces.push({
            surfaceId: sid,
            title: typeof s.title === "string" ? s.title : undefined,
            turnId: typeof s.turnId === "string" ? s.turnId : fallbackTurnId || undefined,
            blocking: typeof s.blocking === "boolean" ? s.blocking : false,
            state:
              typeof s.state === "string" ? (s.state as A2uiLifecycleState) : "archived",
            envelope: s.envelope as A2uiEnvelope,
          })
        }
      } else if (kind === "text") {
        const segText = stripRawA2uiTags(typeof s.text === "string" ? s.text : "")
        if (segText) {
          const prev = mappedSegs[mappedSegs.length - 1]
          if (prev && prev.kind === "text") {
            mappedSegs[mappedSegs.length - 1] = { kind: "text", text: `${prev.text}\n\n${segText}` }
          } else {
            mappedSegs.push({ kind: "text", text: segText })
          }
        }
      }
    }

    turns.push({
      ...baseTurn,
      text: cleanText,
      segments: hasA2ui ? mappedSegs : undefined,
    })
  }

  return { turns, seededSurfaces }
}

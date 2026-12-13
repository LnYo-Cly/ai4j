import {
  A2UI_BASIC_CATALOG_ID,
  A2UI_VERSION_V1,
  type A2uiCallDescriptor,
  type A2uiCheckRule,
  type A2uiComponent,
  type A2uiEnvelope,
  type A2uiLifecycleState,
  type A2uiStoreState,
  type A2uiSurfaceEventMeta,
  type A2uiSurfaceState,
} from "../client/a2uiTypes.js"
import { isComponentVisible } from "./a2uiDataHelpers.js"

const VALID_INBOUND_VERSIONS = new Set(["1.0", "v1.0"])

export function createEmptyA2uiStore(): A2uiStoreState {
  return { surfaces: {}, order: [] }
}

/**
 * Strict D2 URL allowlist for A2UI Image/Video/Audio/Link props.
 * Permits only https:, http:, local /api/, and safe raster data:image/* (excluding SVG!).
 */
export function isSafeA2uiUrl(raw: unknown): boolean {
  if (typeof raw !== "string") return false
  const trimmed = raw.trim()
  if (!trimmed) return false
  const lower = trimmed.toLowerCase()
  if (lower.startsWith("https://") || lower.startsWith("http://")) return true
  if (lower.startsWith("/api/")) return true
  if (lower.startsWith("data:image/")) {
    if (lower.startsWith("data:image/svg")) return false
    return true
  }
  return false
}

export function normalizePointer(pointer: string): string {
  const trimmed = (pointer || "").trim()
  if (!trimmed || trimmed === "/") return "/"
  if (trimmed.startsWith("$/")) return trimmed.slice(1)
  if (trimmed.startsWith("$")) return `/${trimmed.slice(1)}`
  return trimmed.startsWith("/") ? trimmed : `/${trimmed}`
}

function splitPointer(pointer: string): string[] {
  const normalized = normalizePointer(pointer)
  if (normalized === "/") return []
  return normalized
    .slice(1)
    .split("/")
    .map((seg) => seg.replace(/~1/g, "/").replace(/~0/g, "~"))
}

export function resolvePointer(root: Record<string, unknown>, pointer: string): unknown {
  const segments = splitPointer(pointer)
  let current: unknown = root
  for (const seg of segments) {
    if (current == null) return undefined
    if (Array.isArray(current)) {
      const idx = Number.parseInt(seg, 10)
      if (Number.isNaN(idx) || idx < 0 || idx >= current.length) return undefined
      current = current[idx]
    } else if (typeof current === "object") {
      current = (current as Record<string, unknown>)[seg]
    } else {
      return undefined
    }
  }
  return current
}

export function setPointerImmutable(
  root: Record<string, unknown>,
  pointer: string,
  value: unknown,
): Record<string, unknown> {
  const segments = splitPointer(pointer)
  if (segments.length === 0) {
    if (value && typeof value === "object" && !Array.isArray(value)) {
      return { ...(value as Record<string, unknown>) }
    }
    return { ...root }
  }

  const cloneObj = (obj: unknown): Record<string, unknown> =>
    obj && typeof obj === "object" && !Array.isArray(obj)
      ? { ...(obj as Record<string, unknown>) }
      : {}

  const nextRoot = cloneObj(root)
  let cursor: Record<string, unknown> = nextRoot
  for (let i = 0; i < segments.length - 1; i++) {
    const seg = segments[i]
    const next = cloneObj(cursor[seg])
    cursor[seg] = next
    cursor = next
  }
  cursor[segments[segments.length - 1]] = value
  return nextRoot
}

export function isPathDirective(value: unknown): value is { "@path": string } {
  return (
    Boolean(value) &&
    typeof value === "object" &&
    !Array.isArray(value) &&
    typeof (value as Record<string, unknown>)["@path"] === "string"
  )
}

export function extractCallDirective(value: unknown): A2uiCallDescriptor | null {
  if (!value || typeof value !== "object" || Array.isArray(value)) return null
  const callObj = (value as Record<string, unknown>)["@call"]
  if (typeof callObj === "string" && callObj.trim()) {
    return { name: callObj.trim() }
  }
  if (callObj && typeof callObj === "object" && !Array.isArray(callObj)) {
    const rec = callObj as Record<string, unknown>
    if (typeof rec.name === "string" && rec.name.trim()) {
      return {
        name: rec.name.trim(),
        catalogId: typeof rec.catalogId === "string" ? rec.catalogId : undefined,
        args:
          rec.args && typeof rec.args === "object" && !Array.isArray(rec.args)
            ? (rec.args as Record<string, unknown>)
            : undefined,
      }
    }
  }
  return null
}

export function resolveCallDirective(
  value: unknown,
  dataModel: Record<string, unknown>,
): A2uiCallDescriptor | null {
  const call = extractCallDirective(value)
  if (!call) return null
  if (!call.args) return call
  const resolved = resolveDynamicValue(call.args, dataModel)
  return {
    ...call,
    args:
      resolved && typeof resolved === "object" && !Array.isArray(resolved)
        ? (resolved as Record<string, unknown>)
        : call.args,
  }
}

export function resolveDynamicValue(raw: unknown, dataModel: Record<string, unknown>): unknown {
  if (isPathDirective(raw)) {
    return resolvePointer(dataModel, raw["@path"])
  }
  if (Array.isArray(raw)) {
    return raw.map((item) => resolveDynamicValue(item, dataModel))
  }
  if (raw && typeof raw === "object") {
    const rec = raw as Record<string, unknown>
    if ("@call" in rec) return rec
    const out: Record<string, unknown> = {}
    for (const [k, v] of Object.entries(rec)) {
      out[k] = resolveDynamicValue(v, dataModel)
    }
    return out
  }
  return raw
}

export function isAcceptedA2uiVersion(version: unknown): boolean {
  return typeof version === "string" && VALID_INBOUND_VERSIONS.has(version.trim())
}

export function applyA2uiEnvelope(
  store: A2uiStoreState,
  envelope: A2uiEnvelope,
  meta?: A2uiSurfaceEventMeta,
): A2uiStoreState {
  if (!envelope || !isAcceptedA2uiVersion(envelope.version)) {
    return store
  }

  if (envelope.deleteSurface?.surfaceId) {
    const sid = envelope.deleteSurface.surfaceId
    if (!store.surfaces[sid]) return store
    const nextSurfaces = { ...store.surfaces }
    delete nextSurfaces[sid]
    return {
      surfaces: nextSurfaces,
      order: store.order.filter((id) => id !== sid),
    }
  }

  if (envelope.createSurface?.surfaceId) {
    const op = envelope.createSurface
    const sid = op.surfaceId
    const compMap: Record<string, A2uiComponent> = {}
    const compOrder: string[] = []
    for (const comp of op.components || []) {
      if (comp && comp.id) {
        compMap[comp.id] = comp
        if (!compOrder.includes(comp.id)) compOrder.push(comp.id)
      }
    }
    const existing = store.surfaces[sid]
    const nextSurface: A2uiSurfaceState = {
      surfaceId: sid,
      catalogId: op.catalogId || A2UI_BASIC_CATALOG_ID,
      rootId: op.rootId || (compMap.root ? "root" : compOrder[0] || "root"),
      title: op.title ?? existing?.title,
      blocking: Boolean(meta?.blocking ?? op.blocking ?? false),
      sendDataModel: op.sendDataModel !== false,
      state: meta?.state ?? "active",
      turnId: meta?.turnId ?? existing?.turnId,
      callId: meta?.callId ?? existing?.callId,
      components: compMap,
      componentOrder: compOrder,
      dataModel: op.dataModel ? { ...op.dataModel } : {},
      theme: op.theme ? { ...op.theme } : undefined,
      validationErrors: {},
      updatedAt: Date.now(),
    }
    const nextOrder = store.order.includes(sid) ? store.order : [...store.order, sid]
    return {
      surfaces: { ...store.surfaces, [sid]: nextSurface },
      order: nextOrder,
    }
  }

  if (envelope.updateComponents?.surfaceId) {
    const op = envelope.updateComponents
    const existing = store.surfaces[op.surfaceId]
    if (!existing) return store
    const nextComponents = { ...existing.components }
    const nextOrder = [...existing.componentOrder]
    for (const comp of op.components || []) {
      if (comp && comp.id) {
        nextComponents[comp.id] = comp
        if (!nextOrder.includes(comp.id)) nextOrder.push(comp.id)
      }
    }
    return {
      ...store,
      surfaces: {
        ...store.surfaces,
        [op.surfaceId]: {
          ...existing,
          components: nextComponents,
          componentOrder: nextOrder,
          updatedAt: Date.now(),
        },
      },
    }
  }

  if (envelope.updateDataModel?.surfaceId) {
    const op = envelope.updateDataModel
    const existing = store.surfaces[op.surfaceId]
    if (!existing) return store
    const payload = op.value !== undefined ? op.value : op.contents
    const nextDataModel = setPointerImmutable(existing.dataModel, op.path || "/", payload)
    return {
      ...store,
      surfaces: {
        ...store.surfaces,
        [op.surfaceId]: {
          ...existing,
          dataModel: nextDataModel,
          updatedAt: Date.now(),
        },
      },
    }
  }

  return store
}

export function updateSurfaceDataPath(
  store: A2uiStoreState,
  surfaceId: string,
  pointer: string,
  value: unknown,
): A2uiStoreState {
  const existing = store.surfaces[surfaceId]
  if (!existing || existing.state !== "active") return store
  const norm = normalizePointer(pointer)
  const prevVal = resolvePointer(existing.dataModel, norm)
  if (Object.is(prevVal, value) && !(norm in existing.validationErrors)) {
    return store
  }
  const nextDataModel = setPointerImmutable(existing.dataModel, norm, value)
  const nextErrors = { ...existing.validationErrors }
  delete nextErrors[norm]
  return {
    ...store,
    surfaces: {
      ...store.surfaces,
      [surfaceId]: {
        ...existing,
        dataModel: nextDataModel,
        validationErrors: nextErrors,
        updatedAt: Date.now(),
      },
    },
  }
}

export function setSurfaceLifecycleState(
  store: A2uiStoreState,
  surfaceId: string,
  nextState: A2uiLifecycleState,
): A2uiStoreState {
  const existing = store.surfaces[surfaceId]
  if (!existing) return store
  return {
    ...store,
    surfaces: {
      ...store.surfaces,
      [surfaceId]: {
        ...existing,
        state: nextState,
        updatedAt: Date.now(),
      },
    },
  }
}

/**
 * Registers an optimistic in-place `"streaming"` placeholder when `<a2ui>` opens.
 * Preserves any already-materialized surface with the same ID.
 */
export function startStreamingA2uiSurface(
  store: A2uiStoreState,
  surfaceId: string,
  meta?: { turnId?: string; title?: string; blocking?: boolean },
): A2uiStoreState {
  const sid = (surfaceId || "").trim()
  if (!sid) return store
  const existing = store.surfaces[sid]
  if (existing && existing.state !== "streaming") {
    return store
  }
  const placeholder: A2uiSurfaceState = {
    surfaceId: sid,
    catalogId: existing?.catalogId || A2UI_BASIC_CATALOG_ID,
    rootId: existing?.rootId || "root",
    title: meta?.title?.trim() || existing?.title,
    blocking: Boolean(meta?.blocking ?? existing?.blocking ?? false),
    sendDataModel: true,
    state: "streaming",
    turnId: meta?.turnId ?? existing?.turnId,
    callId: existing?.callId,
    components: existing?.components ?? {},
    componentOrder: existing?.componentOrder ?? [],
    dataModel: existing?.dataModel ?? {},
    theme: existing?.theme,
    validationErrors: {},
    updatedAt: Date.now(),
  }
  const nextOrder = store.order.includes(sid) ? store.order : [...store.order, sid]
  return {
    surfaces: { ...store.surfaces, [sid]: placeholder },
    order: nextOrder,
  }
}

/** Removes an unfinalized `"streaming"` placeholder if generation aborts or fails validation. */
export function abortStreamingA2uiSurface(
  store: A2uiStoreState,
  surfaceId: string,
): A2uiStoreState {
  const sid = (surfaceId || "").trim()
  const existing = sid ? store.surfaces[sid] : undefined
  if (!existing || existing.state !== "streaming") return store
  const nextSurfaces = { ...store.surfaces }
  delete nextSurfaces[sid]
  return {
    surfaces: nextSurfaces,
    order: store.order.filter((id) => id !== sid),
  }
}

export function setSurfaceValidationErrors(
  store: A2uiStoreState,
  surfaceId: string,
  errors: Record<string, string>,
): A2uiStoreState {
  const existing = store.surfaces[surfaceId]
  if (!existing) return store
  return {
    ...store,
    surfaces: {
      ...store.surfaces,
      [surfaceId]: {
        ...existing,
        validationErrors: { ...errors },
      },
    },
  }
}

export function validateSurfaceChecks(surface: A2uiSurfaceState): Record<string, string> {
  const errors: Record<string, string> = {}
  for (const comp of Object.values(surface.components)) {
    if (!isComponentVisible(comp, surface.dataModel)) continue
    const checks: A2uiCheckRule[] = Array.isArray(comp["@checks"]) ? comp["@checks"] : []
    for (const check of checks) {
      const targetPath =
        check.path || (isPathDirective(comp.value) ? comp.value["@path"] : undefined)
      if (!targetPath) continue
      const normPath = normalizePointer(targetPath)
      const val = resolvePointer(surface.dataModel, normPath)
      const kind = (check.rule || check.call || "required").toLowerCase()
      if (kind === "required") {
        if (val === undefined || val === null || String(val).trim() === "") {
          errors[normPath] = check.message || "This field is required"
        }
      } else if (kind === "regex" && check.regex) {
        try {
          const re = new RegExp(check.regex)
          if (!re.test(String(val ?? ""))) {
            errors[normPath] = check.message || "Value does not match required format"
          }
        } catch {
          // ignore malformed regex from model
        }
      } else if (kind === "range") {
        const num = Number(val)
        if (
          Number.isNaN(num) ||
          (check.min !== undefined && num < check.min) ||
          (check.max !== undefined && num > check.max)
        ) {
          errors[normPath] = check.message || "Value out of allowed range"
        }
      }
    }
  }
  return errors
}

export function buildOutboundActionEnvelope(
  surface: A2uiSurfaceState,
  name: string,
  sourceComponentId?: string,
  context?: Record<string, unknown>,
): A2uiEnvelope {
  return {
    version: A2UI_VERSION_V1,
    action: {
      surfaceId: surface.surfaceId,
      name,
      sourceComponentId,
      timestamp: new Date().toISOString(),
      context,
      dataModel: surface.sendDataModel ? { ...surface.dataModel } : undefined,
    },
  }
}

export function buildOutboundRpcEnvelope(
  callId: string,
  surface: A2uiSurfaceState,
  name: string,
  args?: Record<string, unknown>,
  sourceComponentId?: string,
  catalogId?: string,
): A2uiEnvelope {
  return {
    version: A2UI_VERSION_V1,
    callAgentFunction: {
      callId,
      surfaceId: surface.surfaceId,
      catalogId: catalogId || surface.catalogId,
      sourceComponentId,
      name,
      args,
      dataModel: surface.sendDataModel ? { ...surface.dataModel } : undefined,
    },
  }
}

export {
  appendTurnTextDelta,
  buildCollapsedA2uiHint,
  collectActiveActionButtons,
  collectInteractiveControlIds,
  findDuplicateLeadingTitleId,
  insertInlineA2uiSegment,
  isRpcCallDescriptor,
  normalizeChoiceOptions,
  normalizeReplayedTurnsAndSurfaces,
  removeInlineA2uiSegment,
  resolveSurfaceEffectiveRootId,
  stripRawA2uiTags,
  type NormalizedChoiceOption,
  type SurfaceActionButtonRef,
} from "./a2uiLayout.js"

import type { A2uiCallDescriptor, A2uiCheckRule, A2uiComponent, A2uiEnvelope, A2uiLifecycleState, A2uiStoreState, A2uiSurfaceEventMeta, A2uiSurfaceState } from "../a2ui/types"

const A2UI_VERSION_V1 = "1.0"
const A2UI_BASIC_CATALOG_ID = "https://a2ui.org/specification/v1_0/catalogs/basic/catalog.json"
const VALID_INBOUND_VERSIONS = new Set(["1.0", "v1.0"])
const isRecord = (v: unknown): v is Record<string, unknown> => Boolean(v) && typeof v === "object" && !Array.isArray(v)

export const createEmptyA2uiStore = (): A2uiStoreState => ({ surfaces: {}, order: [] })
export const isAcceptedA2uiVersion = (version: unknown): boolean => typeof version === "string" && VALID_INBOUND_VERSIONS.has(version.trim())
export const isPathDirective = (value: unknown): value is { "@path": string } => isRecord(value) && typeof value["@path"] === "string"

export function isSafeA2uiUrl(raw: unknown): boolean {
  if (typeof raw !== "string") return false
  const lower = raw.trim().toLowerCase()
  if (!lower) return false
  if (lower.startsWith("https://") || lower.startsWith("http://") || lower.startsWith("/api/")) return true
  return lower.startsWith("data:image/") && !lower.startsWith("data:image/svg")
}

export function normalizePointer(pointer: string): string {
  const trimmed = (pointer || "").trim()
  if (!trimmed || trimmed === "/") return "/"
  if (trimmed.startsWith("$/")) return trimmed.slice(1)
  if (trimmed.startsWith("$")) return `/${trimmed.slice(1)}`
  return trimmed.startsWith("/") ? trimmed : `/${trimmed}`
}

const splitPointer = (pointer: string): string[] => {
  const normalized = normalizePointer(pointer)
  return normalized === "/" ? [] : normalized.slice(1).split("/").map((seg) => seg.replace(/~1/g, "/").replace(/~0/g, "~"))
}

export function resolvePointer(root: Record<string, unknown>, pointer: string): unknown {
  let current: unknown = root
  for (const seg of splitPointer(pointer)) {
    if (current == null) return undefined
    if (Array.isArray(current)) {
      const idx = Number.parseInt(seg, 10)
      if (Number.isNaN(idx) || idx < 0 || idx >= current.length) return undefined
      current = current[idx]
    } else if (typeof current === "object") {
      current = (current as Record<string, unknown>)[seg]
    } else return undefined
  }
  return current
}

export function setPointerImmutable(root: Record<string, unknown>, pointer: string, value: unknown): Record<string, unknown> {
  const segments = splitPointer(pointer)
  if (!segments.length) return isRecord(value) ? { ...value } : { ...root }
  const cloneObj = (obj: unknown): Record<string, unknown> => (isRecord(obj) ? { ...obj } : {})
  const nextRoot = cloneObj(root)
  let cursor = nextRoot
  for (let i = 0; i < segments.length - 1; i++) cursor = cursor[segments[i]] = cloneObj(cursor[segments[i]])
  cursor[segments[segments.length - 1]] = value
  return nextRoot
}

export function extractCallDirective(value: unknown): A2uiCallDescriptor | null {
  if (!isRecord(value)) return null
  const callObj = value["@call"]
  if (typeof callObj === "string" && callObj.trim()) return { name: callObj.trim() }
  if (isRecord(callObj) && typeof callObj.name === "string" && callObj.name.trim()) {
    return {
      name: callObj.name.trim(),
      catalogId: typeof callObj.catalogId === "string" ? callObj.catalogId : undefined,
      args: isRecord(callObj.args) ? callObj.args : undefined,
    }
  }
  return null
}

export function resolveCallDirective(value: unknown, dataModel: Record<string, unknown>): A2uiCallDescriptor | null {
  const call = extractCallDirective(value)
  if (!call?.args) return call
  const resolved = resolveDynamicValue(call.args, dataModel)
  return { ...call, args: isRecord(resolved) ? resolved : call.args }
}

export function resolveDynamicValue(raw: unknown, dataModel: Record<string, unknown>): unknown {
  if (isPathDirective(raw)) return resolvePointer(dataModel, raw["@path"])
  if (Array.isArray(raw)) return raw.map((item) => resolveDynamicValue(item, dataModel))
  if (raw && typeof raw === "object") {
    const rec = raw as Record<string, unknown>
    if ("@call" in rec) return rec
    const out: Record<string, unknown> = {}
    for (const [k, v] of Object.entries(rec)) out[k] = resolveDynamicValue(v, dataModel)
    return out
  }
  return raw
}

const patchSurface = (store: A2uiStoreState, surfaceId: string, patch: Partial<A2uiSurfaceState>): A2uiStoreState => {
  const existing = store.surfaces[surfaceId]
  return existing ? { ...store, surfaces: { ...store.surfaces, [surfaceId]: { ...existing, ...patch } } } : store
}

const removeSurface = (store: A2uiStoreState, sid: string): A2uiStoreState => {
  if (!store.surfaces[sid]) return store
  const nextSurfaces = { ...store.surfaces }
  delete nextSurfaces[sid]
  return { surfaces: nextSurfaces, order: store.order.filter((id) => id !== sid) }
}

function mergeComponents(baseMap: Record<string, A2uiComponent>, baseOrder: string[], comps?: A2uiComponent[]) {
  const components = { ...baseMap }
  const componentOrder = [...baseOrder]
  for (const comp of comps || []) {
    if (comp?.id) {
      components[comp.id] = comp
      if (!componentOrder.includes(comp.id)) componentOrder.push(comp.id)
    }
  }
  return { components, componentOrder }
}

const makeSurface = (surfaceId: string, overrides: Partial<A2uiSurfaceState>): A2uiSurfaceState => ({
  surfaceId,
  catalogId: A2UI_BASIC_CATALOG_ID,
  rootId: "root",
  blocking: false,
  sendDataModel: true,
  state: "active",
  components: {},
  componentOrder: [],
  dataModel: {},
  validationErrors: {},
  updatedAt: Date.now(),
  ...overrides,
})

export function applyA2uiEnvelope(store: A2uiStoreState, envelope: A2uiEnvelope, meta?: A2uiSurfaceEventMeta): A2uiStoreState {
  if (!envelope || !isAcceptedA2uiVersion(envelope.version)) return store
  if (envelope.deleteSurface?.surfaceId) return removeSurface(store, envelope.deleteSurface.surfaceId)

  if (envelope.createSurface?.surfaceId) {
    const op = envelope.createSurface
    const sid = op.surfaceId
    const { components, componentOrder } = mergeComponents({}, [], op.components)
    const existing = store.surfaces[sid]
    const nextSurface = makeSurface(sid, {
      catalogId: op.catalogId || A2UI_BASIC_CATALOG_ID,
      rootId: op.rootId || (components.root ? "root" : componentOrder[0] || "root"),
      title: op.title ?? existing?.title,
      blocking: Boolean(meta?.blocking ?? op.blocking ?? false),
      sendDataModel: op.sendDataModel !== false,
      state: meta?.state ?? "active",
      turnId: meta?.turnId ?? existing?.turnId,
      callId: meta?.callId ?? existing?.callId,
      components,
      componentOrder,
      dataModel: op.dataModel ? { ...op.dataModel } : {},
      theme: op.theme ? { ...op.theme } : undefined,
    })
    return { surfaces: { ...store.surfaces, [sid]: nextSurface }, order: store.order.includes(sid) ? store.order : [...store.order, sid] }
  }

  if (envelope.updateComponents?.surfaceId) {
    const op = envelope.updateComponents
    const existing = store.surfaces[op.surfaceId]
    return existing ? patchSurface(store, op.surfaceId, { ...mergeComponents(existing.components, existing.componentOrder, op.components), updatedAt: Date.now() }) : store
  }

  if (envelope.updateDataModel?.surfaceId) {
    const op = envelope.updateDataModel
    const existing = store.surfaces[op.surfaceId]
    if (!existing) return store
    const payload = op.value !== undefined ? op.value : op.contents
    return patchSurface(store, op.surfaceId, { dataModel: setPointerImmutable(existing.dataModel, op.path || "/", payload), updatedAt: Date.now() })
  }

  return store
}

export function updateSurfaceDataPath(store: A2uiStoreState, surfaceId: string, pointer: string, value: unknown): A2uiStoreState {
  const existing = store.surfaces[surfaceId]
  if (!existing || existing.state !== "active") return store
  const validationErrors = { ...existing.validationErrors }
  delete validationErrors[normalizePointer(pointer)]
  return patchSurface(store, surfaceId, { dataModel: setPointerImmutable(existing.dataModel, pointer, value), validationErrors, updatedAt: Date.now() })
}

export const setSurfaceLifecycleState = (store: A2uiStoreState, surfaceId: string, nextState: A2uiLifecycleState): A2uiStoreState =>
  patchSurface(store, surfaceId, { state: nextState, updatedAt: Date.now() })

export function startStreamingA2uiSurface(store: A2uiStoreState, params: { surfaceId: string; turnId?: string; title?: string }): A2uiStoreState {
  const sid = (params.surfaceId || "").trim()
  if (!sid) return store
  const existing = store.surfaces[sid]
  if (existing && existing.state !== "streaming") return store
  const placeholder = makeSurface(sid, { title: params.title?.trim() || existing?.title, state: "streaming", turnId: params.turnId?.trim() || existing?.turnId })
  return { surfaces: { ...store.surfaces, [sid]: placeholder }, order: store.order.includes(sid) ? store.order : [...store.order, sid] }
}

export function abortStreamingA2uiSurface(store: A2uiStoreState, surfaceId: string): A2uiStoreState {
  const sid = (surfaceId || "").trim()
  return sid && store.surfaces[sid]?.state === "streaming" ? removeSurface(store, sid) : store
}

export const setSurfaceValidationErrors = (store: A2uiStoreState, surfaceId: string, errors: Record<string, string>): A2uiStoreState =>
  patchSurface(store, surfaceId, { validationErrors: { ...errors } })

function isTruthyCond(val: unknown): boolean {
  if (val == null) return false
  if (typeof val === "boolean") return val
  if (typeof val === "number") return Number.isFinite(val) && Math.abs(val) > 0
  if (typeof val === "string") return val.trim().length > 0
  if (Array.isArray(val)) return val.length > 0
  return typeof val === "object" ? Object.keys(val as Record<string, unknown>).length > 0 : true
}

const condEq = (a: unknown, b: unknown): boolean =>
  a === b ? true : a == null || b == null ? false : typeof a === "number" && typeof b === "number" ? Math.abs(a - b) < 1e-9 : String(a) === String(b)

function evalCondForChecks(pred: unknown, dm: Record<string, unknown>, depth = 0): boolean {
  if (pred == null || depth > 8) return true
  if (typeof pred === "boolean") return pred
  if (!isRecord(pred)) return isTruthyCond(pred)
  if (Array.isArray(pred.all) && pred.all.some((item) => !evalCondForChecks(item, dm, depth + 1))) return false
  if (Array.isArray(pred.any) && !pred.any.some((item) => evalCondForChecks(item, dm, depth + 1))) return false
  if ("not" in pred && evalCondForChecks(pred.not, dm, depth + 1)) return false
  if (typeof pred.path === "string" && pred.path.trim().length > 0) {
    const actual = resolvePointer(dm, pred.path)
    if (!["eq", "neq", "in", "notIn", "truthy", "falsy"].some((k) => k in pred)) return isTruthyCond(actual)
    if ("eq" in pred && !condEq(actual, pred.eq)) return false
    if ("neq" in pred && condEq(actual, pred.neq)) return false
    if ("in" in pred && (!Array.isArray(pred.in) || !pred.in.some((i) => condEq(actual, i)))) return false
    if ("notIn" in pred && Array.isArray(pred.notIn) && pred.notIn.some((i) => condEq(actual, i))) return false
    if ("truthy" in pred && isTruthyCond(actual) !== (pred.truthy === true)) return false
    if ("falsy" in pred && !isTruthyCond(actual) !== (pred.falsy === true)) return false
  }
  return true
}

export function validateSurfaceChecks(surface: A2uiSurfaceState): Record<string, string> {
  const errors: Record<string, string> = {}
  for (const comp of Object.values(surface.components)) {
    if (comp.visibleWhen != null && !evalCondForChecks(comp.visibleWhen, surface.dataModel)) continue
    const checks: A2uiCheckRule[] = Array.isArray(comp["@checks"]) ? comp["@checks"] : []
    for (const check of checks) {
      const targetPath = check.path || (isPathDirective(comp.value) ? comp.value["@path"] : undefined)
      if (!targetPath) continue
      const normPath = normalizePointer(targetPath)
      const val = resolvePointer(surface.dataModel, normPath)
      const kind = (check.rule || check.call || "required").toLowerCase()
      if (kind === "required" && (val == null || String(val).trim() === "")) {
        errors[normPath] = check.message || "This field is required"
      } else if (kind === "regex" && check.regex) {
        try {
          if (!new RegExp(check.regex).test(String(val ?? ""))) errors[normPath] = check.message || "Value does not match required format"
        } catch { /* ignore malformed regex from model */ }
      } else if (kind === "range") {
        const num = Number(val)
        if (Number.isNaN(num) || (check.min !== undefined && num < check.min) || (check.max !== undefined && num > check.max)) {
          errors[normPath] = check.message || "Value out of allowed range"
        }
      }
    }
  }
  return errors
}

export const buildOutboundActionEnvelope = (surface: A2uiSurfaceState, name: string, sourceComponentId?: string, context?: Record<string, unknown>): A2uiEnvelope => ({
  version: A2UI_VERSION_V1,
  action: {
    surfaceId: surface.surfaceId,
    name,
    sourceComponentId,
    timestamp: new Date().toISOString(),
    context,
    dataModel: surface.sendDataModel ? { ...surface.dataModel } : undefined,
  },
})

export const buildOutboundRpcEnvelope = (callId: string, surface: A2uiSurfaceState, name: string, args?: Record<string, unknown>, sourceComponentId?: string, catalogId?: string): A2uiEnvelope => ({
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
})

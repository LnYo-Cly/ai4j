import type { A2uiActionResponse, A2uiEnvelope, A2uiLifecycleState, A2uiRpcResponse } from "../a2ui/types"
import { HttpStatusError, type HttpTransport } from "./http"

export type A2uiHttpTransport = HttpTransport

export const A2UI_VERSION_CONFLICT_CODE = "A2UI_VERSION_CONFLICT" as const
export const A2UI_UNKNOWN_COMPONENT_ACTION_CODE = "A2UI_UNKNOWN_COMPONENT_ACTION" as const

export interface DaemonSurfaceRecord {
  surfaceId: string
  catalogId?: string
  rootId?: string
  title?: string
  blocking?: boolean
  state?: A2uiLifecycleState
  version?: number
  turnId?: string
  callId?: string
  envelope: A2uiEnvelope
}

export interface DaemonSurfacesResponse {
  version: string
  catalogIds: string[]
  surfaces: DaemonSurfaceRecord[]
}

export interface A2uiActionRequestOptions {
  idempotencyKey?: string
  expectedVersion?: number
  signal?: AbortSignal
}

export interface A2uiActionSubmissionResponse extends A2uiActionResponse {
  handled?: boolean
  idempotentReplay?: boolean
  autoApproved?: boolean
  currentVersion?: number
  surfaceVersion?: number
  expectedVersion?: number
  idempotencyKey?: string
}

let actionKeySeq = 0
const inFlightActionsByTransport = new WeakMap<
  A2uiHttpTransport,
  Map<string, Promise<A2uiActionSubmissionResponse>>
>()

export function generateA2uiIdempotencyKey(surfaceId: string, actionName: string, sourceComponentId?: string): string {
  actionKeySeq += 1
  const safeSurface = (surfaceId || "surface").replace(/[^A-Za-z0-9_-]/g, "_")
  const safeComp = (sourceComponentId || "root").replace(/[^A-Za-z0-9_-]/g, "_")
  const safeAct = (actionName || "action").replace(/[^A-Za-z0-9_-]/g, "_")
  return `a2ui_${safeSurface}_${safeComp}_${safeAct}_${Date.now().toString(36)}_${actionKeySeq}`
}

export function isA2uiVersionConflict(resp: Partial<A2uiActionSubmissionResponse> | null | undefined): boolean {
  return Boolean(resp && resp.ok === false && resp.errorCode === A2UI_VERSION_CONFLICT_CODE)
}

function getTransportFlightMap(transport: A2uiHttpTransport): Map<string, Promise<A2uiActionSubmissionResponse>> {
  let map = inFlightActionsByTransport.get(transport)
  if (!map) {
    map = new Map<string, Promise<A2uiActionSubmissionResponse>>()
    inFlightActionsByTransport.set(transport, map)
  }
  return map
}

function parseJsonRecord(raw: string): Record<string, unknown> | null {
  if (!raw || !raw.trim()) return null
  try {
    const parsed = JSON.parse(raw)
    return parsed && typeof parsed === "object" && !Array.isArray(parsed)
      ? (parsed as Record<string, unknown>)
      : null
  } catch {
    return null
  }
}

export function parseA2uiActionHttpError(
  err: unknown,
  fallbackSurfaceId?: string,
  expectedVersion?: number,
): A2uiActionSubmissionResponse | null {
  if (!(err instanceof HttpStatusError) || err.status !== 409) return null
  const parsed = parseJsonRecord(err.rawBody)
  const errorCode =
    typeof parsed?.errorCode === "string"
      ? parsed.errorCode
      : err.message.includes(A2UI_VERSION_CONFLICT_CODE)
        ? A2UI_VERSION_CONFLICT_CODE
        : undefined
  if (!errorCode) return null
  const currentVersion =
    typeof parsed?.currentVersion === "number"
      ? parsed.currentVersion
      : typeof parsed?.surfaceVersion === "number"
        ? parsed.surfaceVersion
        : undefined
  const errorMessage =
    typeof parsed?.errorMessage === "string"
      ? parsed.errorMessage
      : typeof parsed?.error === "string"
        ? parsed.error
        : err.message
  return {
    ok: false,
    handled: false,
    idempotentReplay: false,
    autoApproved: false,
    surfaceId: typeof parsed?.surfaceId === "string" ? parsed.surfaceId : fallbackSurfaceId,
    errorCode,
    errorMessage,
    expectedVersion: typeof parsed?.expectedVersion === "number" ? parsed.expectedVersion : expectedVersion,
    currentVersion,
  }
}

/**
 * Submits an A2UI action with stable `idempotencyKey` and optimistic `expectedVersion`,
 * deduplicating concurrent duplicate clicks via an in-flight lock and handling
 * `409 A2UI_VERSION_CONFLICT` honestly without ever faking approval.
 */
export function postA2uiAction(
  transport: A2uiHttpTransport,
  envelope: A2uiEnvelope,
  options?: A2uiActionRequestOptions,
): Promise<A2uiActionSubmissionResponse> {
  const actionObj = (envelope.action ?? {}) as unknown as Record<string, unknown>
  const surfaceId = typeof actionObj.surfaceId === "string" ? actionObj.surfaceId : ""
  const actionName = typeof actionObj.name === "string" ? actionObj.name : ""
  const sourceComponentId =
    typeof actionObj.sourceComponentId === "string" ? actionObj.sourceComponentId : undefined

  const existingKey =
    typeof options?.idempotencyKey === "string" && options.idempotencyKey.trim()
      ? options.idempotencyKey.trim()
      : typeof actionObj.idempotencyKey === "string" && actionObj.idempotencyKey.trim()
        ? actionObj.idempotencyKey.trim()
        : generateA2uiIdempotencyKey(surfaceId, actionName, sourceComponentId)

  const expectedVersion =
    typeof options?.expectedVersion === "number" && Number.isFinite(options.expectedVersion) && options.expectedVersion > 0
      ? Math.trunc(options.expectedVersion)
      : typeof actionObj.expectedVersion === "number" && Number.isFinite(actionObj.expectedVersion) && actionObj.expectedVersion > 0
        ? Math.trunc(actionObj.expectedVersion)
        : undefined

  const flightKey = `${surfaceId}::${sourceComponentId || "*"}::${actionName}`
  const flightMap = getTransportFlightMap(transport)
  const existingFlight = flightMap.get(flightKey)
  if (existingFlight) {
    return existingFlight
  }

  const enrichedEnvelope: Record<string, unknown> = {
    ...envelope,
    idempotencyKey: existingKey,
    ...(expectedVersion !== undefined ? { expectedVersion } : {}),
    action: {
      ...actionObj,
      idempotencyKey: existingKey,
      ...(expectedVersion !== undefined ? { expectedVersion } : {}),
    },
  }

  const reqPromise = transport
    .request<A2uiActionSubmissionResponse>("POST", "/a2ui/action", enrichedEnvelope, { signal: options?.signal })
    .then((resp) => ({
      ...resp,
      autoApproved: false,
      handled: typeof resp.handled === "boolean" ? resp.handled : Boolean(resp.ok),
      idempotentReplay: Boolean(resp.idempotentReplay),
      idempotencyKey: resp.idempotencyKey ?? existingKey,
    }))
    .catch((err) => {
      const conflictResp = parseA2uiActionHttpError(err, surfaceId, expectedVersion)
      if (conflictResp) return conflictResp
      throw err
    })
    .finally(() => {
      if (flightMap.get(flightKey) === reqPromise) {
        flightMap.delete(flightKey)
      }
    })

  flightMap.set(flightKey, reqPromise)
  return reqPromise
}

export const callA2uiAgentFunction = (transport: A2uiHttpTransport, envelope: A2uiEnvelope): Promise<A2uiRpcResponse> =>
  transport.request("POST", "/a2ui/rpc", envelope)

export const fetchA2uiSurfaces = (transport: A2uiHttpTransport): Promise<DaemonSurfacesResponse> =>
  transport.request("GET", "/a2ui/surfaces")

export interface A2uiSurfaceConflictNotice {
  surfaceId: string
  expectedVersion?: number
  currentVersion?: number
  message?: string
}

const activeConflictsBySurface = new Map<string, A2uiSurfaceConflictNotice>()
const conflictListeners = new Set<() => void>()
let activeSurfaceRefreshHandler: ((surfaceId: string) => void) | null = null

const notifyConflictListeners = () => {
  for (const listener of conflictListeners) listener()
}

export function subscribeA2uiSurfaceConflicts(listener: () => void): () => void {
  conflictListeners.add(listener)
  return () => { conflictListeners.delete(listener) }
}

export function getA2uiSurfaceConflict(surfaceId: string): A2uiSurfaceConflictNotice | null {
  return activeConflictsBySurface.get(surfaceId) ?? null
}

export function publishA2uiSurfaceConflict(notice: A2uiSurfaceConflictNotice): void {
  if (!notice.surfaceId) return
  activeConflictsBySurface.set(notice.surfaceId, notice)
  notifyConflictListeners()
}

export function clearA2uiSurfaceConflict(surfaceId: string): void {
  if (activeConflictsBySurface.delete(surfaceId)) notifyConflictListeners()
}

export function clearAllA2uiSurfaceConflicts(): void {
  if (activeConflictsBySurface.size > 0) {
    activeConflictsBySurface.clear()
    notifyConflictListeners()
  }
}

export function registerA2uiSurfaceRefreshHandler(handler: ((surfaceId: string) => void) | null): () => void {
  activeSurfaceRefreshHandler = handler
  return () => {
    if (activeSurfaceRefreshHandler === handler) activeSurfaceRefreshHandler = null
  }
}

export function hasA2uiSurfaceRefreshHandler(): boolean {
  return activeSurfaceRefreshHandler !== null
}

export function requestA2uiSurfaceRefresh(surfaceId: string): void {
  activeSurfaceRefreshHandler?.(surfaceId)
}

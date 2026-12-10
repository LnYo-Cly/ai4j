import { useCallback, useMemo, useRef, useState } from "react"
import type { A2uiEnvelope, A2uiLifecycleState, A2uiSurfaceState } from "@/a2ui/types"
import { type A2uiHttpTransport, callA2uiAgentFunction, fetchA2uiSurfaces, postA2uiAction } from "@/api/a2uiClient"
import { toErrMsg } from "@/hooks/hookUtils"
import {
  abortStreamingA2uiSurface, applyA2uiEnvelope, buildOutboundActionEnvelope, buildOutboundRpcEnvelope,
  createEmptyA2uiStore, isPathDirective, normalizePointer, setSurfaceLifecycleState,
  setSurfaceValidationErrors, startStreamingA2uiSurface, updateSurfaceDataPath, validateSurfaceChecks,
} from "@/lib/a2uiStore"
import { extractSurfacesFromResumeTurns } from "@/lib/a2uiTimeline"

export interface UseA2uiSurfacesOptions {
  transport: A2uiHttpTransport, onFollowupMessage?: (message: string) => void, onToast?: (message: string) => void
}
type A2uiStore = ReturnType<typeof createEmptyA2uiStore>
type SurfaceRecord = { envelope?: A2uiEnvelope, turnId?: string, callId?: string, state?: A2uiLifecycleState, blocking?: boolean }
const optStr = (v: unknown): string | undefined => (typeof v === "string" ? v : undefined)
const applyRecords = (base: A2uiStore, records: SurfaceRecord[]): A2uiStore =>
  records.reduce((acc, rec) => (rec?.envelope ? applyA2uiEnvelope(acc, rec.envelope, { turnId: rec.turnId, callId: rec.callId, state: rec.state, blocking: rec.blocking }) : acc), base)

function applyRpcResponse(
  prev: A2uiStore, surfaceId: string, resp: Awaited<ReturnType<typeof callA2uiAgentFunction>>,
  sourceComponentId?: string, args?: Record<string, unknown>,
): A2uiStore {
  let next = prev
  if (Array.isArray(resp.dataModelUpdates)) {
    for (const op of resp.dataModelUpdates) if (op?.path !== undefined) next = updateSurfaceDataPath(next, op.surfaceId || surfaceId, op.path, op.value !== undefined ? op.value : op.contents)
  } else if (resp.dataModelUpdates) {
    for (const [ptr, val] of Object.entries(resp.dataModelUpdates)) next = updateSurfaceDataPath(next, surfaceId, ptr, val)
  }
  const resObj = resp.result && typeof resp.result === "object" && !Array.isArray(resp.result) ? (resp.result as Record<string, unknown>) : null
  if (resObj && typeof resObj.valid === "boolean") {
    const surface = next.surfaces[surfaceId]
    const comp = sourceComponentId ? surface?.components[sourceComponentId] : undefined
    const boundPath = comp && isPathDirective(comp.value) ? normalizePointer(comp.value["@path"]) : typeof args?.field === "string" && args.field.trim() ? normalizePointer(args.field) : null
    if (surface && boundPath) {
      const nextErrors = { ...surface.validationErrors }
      if (resObj.valid) delete nextErrors[boundPath]
      else nextErrors[boundPath] = (Array.isArray(resObj.errors) ? optStr(resObj.errors[0])?.trim() : undefined) || optStr(resObj.message)?.trim() || resp.errorMessage || "Validation failed"
      next = setSurfaceValidationErrors(next, surfaceId, nextErrors)
    }
  }
  return next
}

export function useA2uiSurfaces({ transport, onFollowupMessage, onToast }: UseA2uiSurfacesOptions) {
  const [store, setStore] = useState(createEmptyA2uiStore)
  const [busyAction, setBusyAction] = useState<string | null>(null)
  const hydrationEpochRef = useRef(0)

  const handleA2uiSseEvent = useCallback((eventName: string, data: Record<string, unknown>): boolean => {
    const sid = optStr(data.surfaceId)?.trim() || ""
    if (eventName === "a2ui.streaming") {
      const st = optStr(data.state)?.trim().toLowerCase() || ""
      if (sid && st === "streaming") setStore((prev) => startStreamingA2uiSurface(prev, { surfaceId: sid, turnId: optStr(data.turnId), title: optStr(data.title) }))
      else if (sid && st === "aborted") setStore((prev) => abortStreamingA2uiSurface(prev, sid))
      return true
    }
    if (eventName === "a2ui.surface" || eventName === "a2ui.dataModel") {
      if (data.envelope) {
        const meta = eventName === "a2ui.surface" ? { turnId: optStr(data.turnId), callId: optStr(data.callId), state: optStr(data.state) as A2uiLifecycleState | undefined, blocking: typeof data.blocking === "boolean" ? data.blocking : undefined } : undefined
        setStore((prev) => applyA2uiEnvelope(prev, data.envelope as A2uiEnvelope, meta))
      }
      return true
    }
    if (eventName === "a2ui.state") {
      const st = optStr(data.state)
      if (sid && st) setStore((prev) => setSurfaceLifecycleState(prev, sid, st as A2uiLifecycleState))
      return true
    }
    return false
  }, [])
  const hydrateSurfaces = useCallback(async () => {
    const epoch = ++hydrationEpochRef.current
    try {
      const res = await fetchA2uiSurfaces(transport)
      if (hydrationEpochRef.current === epoch && res.surfaces?.length) setStore(applyRecords(createEmptyA2uiStore(), res.surfaces))
    } catch { /* ignore */ }
  }, [transport])
  const hydrateFromResumeTurns = useCallback((rawTurns: unknown) => {
    const records = extractSurfacesFromResumeTurns(rawTurns)
    if (records.length) setStore((prev) => applyRecords(prev, records))
  }, [])
  const resetSurfaces = useCallback(() => {
    hydrationEpochRef.current += 1
    setStore(createEmptyA2uiStore())
  }, [])
  const handleUpdatePath = useCallback((surfaceId: string, pointer: string, value: unknown) => setStore((prev) => updateSurfaceDataPath(prev, surfaceId, pointer, value)), [])

  const runSurfaceBusy = useCallback(async (
    surfaceId: string, name: string, sourceComponentId: string | undefined, fallbackErr: string,
    fn: (surface: A2uiSurfaceState) => Promise<void>, onError?: () => void,
  ) => {
    const surface = store.surfaces[surfaceId]
    if (!surface || surface.state !== "active") return
    setBusyAction(`${sourceComponentId || surfaceId}:${name}`)
    try { await fn(surface) } catch (err) {
      onToast?.(toErrMsg(err, fallbackErr))
      onError?.()
    } finally { setBusyAction(null) }
  }, [onToast, store.surfaces])
  const handleAction = useCallback(async (surfaceId: string, name: string, sourceComponentId?: string, context?: Record<string, unknown>) => {
    const surface = store.surfaces[surfaceId]
    if (!surface || surface.state !== "active") return
    const errors = validateSurfaceChecks(surface)
    if (Object.keys(errors).length > 0) return setStore((prev) => setSurfaceValidationErrors(prev, surfaceId, errors))
    await runSurfaceBusy(surfaceId, name, sourceComponentId, "Failed to submit A2UI action", async (active) => {
      const resp = await postA2uiAction(transport, buildOutboundActionEnvelope(active, name, sourceComponentId, context))
      if (resp.state) setStore((prev) => setSurfaceLifecycleState(prev, surfaceId, resp.state!))
      if (!resp.ok && resp.errorMessage) onToast?.(resp.errorMessage)
      else if (resp.followupMessage && !active.blocking) onFollowupMessage?.(resp.followupMessage)
    }, () => void hydrateSurfaces())
  }, [hydrateSurfaces, onFollowupMessage, onToast, runSurfaceBusy, store.surfaces, transport])
  const handleRpc = useCallback((surfaceId: string, name: string, args?: Record<string, unknown>, sourceComponentId?: string, catalogId?: string) =>
    runSurfaceBusy(surfaceId, name, sourceComponentId, "A2UI function call failed", async (active) => {
      const resp = await callA2uiAgentFunction(transport, buildOutboundRpcEnvelope(`rpc_${Date.now().toString(36)}`, active, name, args, sourceComponentId, catalogId))
      setStore((prev) => applyRpcResponse(prev, surfaceId, resp, sourceComponentId, args))
      if (!resp.ok && resp.errorMessage) onToast?.(resp.errorMessage)
    }), [onToast, runSurfaceBusy, transport])

  const { activeBlockingSurface, inlineSurfacesByTurn, orphanInlineSurfaces } = useMemo(() => {
    let blocking: A2uiSurfaceState | null = null
    const [byTurn, orphans] = [{} as Record<string, A2uiSurfaceState[]>, [] as A2uiSurfaceState[]]
    for (const id of store.order) {
      const s = store.surfaces[id]
      if (!s) continue
      if (s.blocking) { if (s.state === "active") blocking = s }
      else if (s.turnId) (byTurn[s.turnId] ??= []).push(s)
      else orphans.push(s)
    }
    return { activeBlockingSurface: blocking, inlineSurfacesByTurn: byTurn, orphanInlineSurfaces: orphans }
  }, [store])
  return {
    store, busyAction, activeBlockingSurface, inlineSurfacesByTurn, orphanInlineSurfaces,
    handleA2uiSseEvent, hydrateSurfaces, hydrateFromResumeTurns, resetSurfaces, handleUpdatePath, handleAction, handleRpc,
  }
}

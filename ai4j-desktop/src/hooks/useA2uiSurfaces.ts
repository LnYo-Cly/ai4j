import { useCallback, useEffect, useMemo, useRef, useState } from "react"
import type { A2uiEnvelope, A2uiLifecycleState, A2uiSurfaceState } from "@/a2ui/types"
import {
  type A2uiHttpTransport,
  callA2uiAgentFunction,
  clearA2uiSurfaceConflict,
  clearAllA2uiSurfaceConflicts,
  fetchA2uiSurfaces,
  generateA2uiIdempotencyKey,
  isA2uiVersionConflict,
  postA2uiAction,
  publishA2uiSurfaceConflict,
  registerA2uiSurfaceRefreshHandler,
} from "@/api/a2uiClient"
import { toErrMsg } from "@/hooks/hookUtils"
import {
  abortStreamingA2uiSurface, applyA2uiEnvelope, buildOutboundActionEnvelope, buildOutboundRpcEnvelope,
  createEmptyA2uiStore, isPathDirective, normalizePointer, setSurfaceLifecycleState,
  setSurfaceValidationErrors, startStreamingA2uiSurface, updateSurfaceDataPath, validateSurfaceChecks,
} from "@/lib/a2uiStore"
import { extractSurfacesFromResumeTurns } from "@/lib/a2uiTimeline"

export interface A2uiVersionConflictNotice {
  surfaceId: string
  expectedVersion?: number
  currentVersion?: number
  message: string
}

export interface UseA2uiSurfacesOptions {
  transport: A2uiHttpTransport
  onFollowupMessage?: (message: string) => void
  onToast?: (message: string) => void
}

const KNOWN_A2UI_COMPONENTS = new Set([
  "Text", "Button", "Card", "Row", "Column", "Divider", "Icon", "Image", "List", "Modal", "Tabs",
  "Video", "AudioPlayer", "FormStatusBanner",
  "TextField", "CheckBox", "ChoicePicker", "Slider", "DateTimeInput", "Select",
  "KeyValueMetric", "ProgressBar", "StatusBadge", "CodePreviewCard", "RagCitationCard",
  "DiffView", "DataTable", "Chart",
])

type A2uiStore = ReturnType<typeof createEmptyA2uiStore>
type SurfaceRecord = {
  envelope?: A2uiEnvelope
  turnId?: string
  callId?: string
  state?: A2uiLifecycleState
  blocking?: boolean
  version?: number
}
const optStr = (v: unknown): string | undefined => (typeof v === "string" ? v : undefined)
const optPosInt = (v: unknown): number | undefined =>
  typeof v === "number" && Number.isFinite(v) && v > 0 ? Math.trunc(v) : undefined
const applyRecords = (base: A2uiStore, records: SurfaceRecord[]): A2uiStore =>
  records.reduce(
    (acc, rec) =>
      rec?.envelope
        ? applyA2uiEnvelope(acc, rec.envelope, {
            turnId: rec.turnId,
            callId: rec.callId,
            state: rec.state,
            blocking: rec.blocking,
          })
        : acc,
    base,
  )

function applyRpcResponse(
  prev: A2uiStore,
  surfaceId: string,
  resp: Awaited<ReturnType<typeof callA2uiAgentFunction>>,
  sourceComponentId?: string,
  args?: Record<string, unknown>,
): A2uiStore {
  let next = prev
  if (Array.isArray(resp.dataModelUpdates)) {
    for (const op of resp.dataModelUpdates) {
      if (op?.path !== undefined) {
        next = updateSurfaceDataPath(next, op.surfaceId || surfaceId, op.path, op.value !== undefined ? op.value : op.contents)
      }
    }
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
  const [surfaceVersions, setSurfaceVersions] = useState<Record<string, number>>({})
  const [versionConflicts, setVersionConflicts] = useState<Record<string, A2uiVersionConflictNotice>>({})
  const hydrationEpochRef = useRef(0)
  const surfaceVersionsRef = useRef<Record<string, number>>({})
  const inFlightActionLockRef = useRef<Set<string>>(new Set())
  const attemptIdempotencyKeysRef = useRef<Map<string, string>>(new Map())

  const updateVersionMonotonic = useCallback((surfaceId: string, nextVersion?: number) => {
    if (!surfaceId) return
    const current = surfaceVersionsRef.current[surfaceId] ?? 0
    const resolved = nextVersion !== undefined ? Math.max(current, nextVersion) : Math.max(1, current)
    if (resolved !== current) {
      surfaceVersionsRef.current = { ...surfaceVersionsRef.current, [surfaceId]: resolved }
      setSurfaceVersions(surfaceVersionsRef.current)
    }
  }, [])

  const clearConflict = useCallback((surfaceId: string) => {
    clearA2uiSurfaceConflict(surfaceId)
    setVersionConflicts((prev) => {
      if (!prev[surfaceId]) return prev
      const next = { ...prev }
      delete next[surfaceId]
      return next
    })
  }, [])

  const handleA2uiSseEvent = useCallback((eventName: string, data: Record<string, unknown>): boolean => {
    const sid = optStr(data.surfaceId)?.trim() || ""
    const incomingVer = optPosInt(data.version) ?? optPosInt(data.surfaceVersion)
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
        if (sid) {
          const prevVer = surfaceVersionsRef.current[sid] ?? 0
          updateVersionMonotonic(sid, incomingVer ?? (prevVer > 0 ? prevVer + 1 : 1))
          clearConflict(sid)
        }
      }
      return true
    }
    if (eventName === "a2ui.state") {
      const st = optStr(data.state)
      if (sid && st) {
        setStore((prev) => setSurfaceLifecycleState(prev, sid, st as A2uiLifecycleState))
        const prevVer = surfaceVersionsRef.current[sid] ?? 1
        updateVersionMonotonic(sid, incomingVer ?? prevVer + 1)
      }
      return true
    }
    return false
  }, [clearConflict, updateVersionMonotonic])

  const hydrateSurfaces = useCallback(async () => {
    const epoch = ++hydrationEpochRef.current
    try {
      const res = await fetchA2uiSurfaces(transport)
      if (hydrationEpochRef.current === epoch && res.surfaces?.length) {
        setStore(applyRecords(createEmptyA2uiStore(), res.surfaces))
        const nextVers: Record<string, number> = { ...surfaceVersionsRef.current }
        for (const rec of res.surfaces) {
          const v = optPosInt(rec.version) ?? 1
          nextVers[rec.surfaceId] = Math.max(nextVers[rec.surfaceId] ?? 0, v)
        }
        surfaceVersionsRef.current = nextVers
        setSurfaceVersions(nextVers)
        clearAllA2uiSurfaceConflicts()
        setVersionConflicts({})
      }
    } catch { /* ignore */ }
  }, [transport])

  useEffect(() => registerA2uiSurfaceRefreshHandler(() => { void hydrateSurfaces() }), [hydrateSurfaces])

  const hydrateFromResumeTurns = useCallback((rawTurns: unknown) => {
    const records = extractSurfacesFromResumeTurns(rawTurns)
    if (records.length) setStore((prev) => applyRecords(prev, records))
  }, [])

  const resetSurfaces = useCallback(() => {
    hydrationEpochRef.current += 1
    surfaceVersionsRef.current = {}
    inFlightActionLockRef.current.clear()
    attemptIdempotencyKeysRef.current.clear()
    clearAllA2uiSurfaceConflicts()
    setSurfaceVersions({})
    setVersionConflicts({})
    setStore(createEmptyA2uiStore())
  }, [])

  const handleUpdatePath = useCallback((surfaceId: string, pointer: string, value: unknown) =>
    setStore((prev) => updateSurfaceDataPath(prev, surfaceId, pointer, value)), [])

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
    if (sourceComponentId) {
      const comp = surface.components[sourceComponentId]
      if (comp && !KNOWN_A2UI_COMPONENTS.has(comp.component)) {
        onToast?.(`Unsupported component '${comp.component}' cannot trigger actions.`)
        return
      }
    }
    const errors = validateSurfaceChecks(surface)
    if (Object.keys(errors).length > 0) return setStore((prev) => setSurfaceValidationErrors(prev, surfaceId, errors))

    const lockKey = `${surfaceId}:${sourceComponentId || "*"}:${name}`
    if (inFlightActionLockRef.current.has(lockKey)) return
    inFlightActionLockRef.current.add(lockKey)

    const expectedVersion = surfaceVersionsRef.current[surfaceId] ?? 1
    const attemptKeyId = `${lockKey}:v${expectedVersion}`
    let idempotencyKey = attemptIdempotencyKeysRef.current.get(attemptKeyId)
    if (!idempotencyKey) {
      idempotencyKey = generateA2uiIdempotencyKey(surfaceId, name, sourceComponentId)
      attemptIdempotencyKeysRef.current.set(attemptKeyId, idempotencyKey)
    }

    try {
      await runSurfaceBusy(surfaceId, name, sourceComponentId, "Failed to submit A2UI action", async (active) => {
        const resp = await postA2uiAction(
          transport,
          buildOutboundActionEnvelope(active, name, sourceComponentId, context),
          { idempotencyKey, expectedVersion },
        )
        if (isA2uiVersionConflict(resp)) {
          const message = resp.errorMessage || "Surface version changed; reloading authoritative state."
          const notice: A2uiVersionConflictNotice = {
            surfaceId,
            expectedVersion: resp.expectedVersion ?? expectedVersion,
            currentVersion: resp.currentVersion,
            message,
          }
          publishA2uiSurfaceConflict(notice)
          setVersionConflicts((prev) => ({
            ...prev,
            [surfaceId]: notice,
          }))
          if (typeof resp.currentVersion === "number") updateVersionMonotonic(surfaceId, resp.currentVersion)
          onToast?.(message)
          void hydrateSurfaces()
          return
        }
        if (resp.surfaceVersion || resp.currentVersion) {
          updateVersionMonotonic(surfaceId, resp.surfaceVersion ?? resp.currentVersion)
        }
        if (resp.state) setStore((prev) => setSurfaceLifecycleState(prev, surfaceId, resp.state!))
        if (!resp.ok && resp.errorMessage) {
          onToast?.(resp.errorMessage)
        } else if (resp.ok) {
          clearConflict(surfaceId)
          attemptIdempotencyKeysRef.current.delete(attemptKeyId)
          if (resp.followupMessage && !active.blocking && !resp.idempotentReplay) {
            onFollowupMessage?.(resp.followupMessage)
          }
        }
      }, () => void hydrateSurfaces())
    } finally {
      inFlightActionLockRef.current.delete(lockKey)
    }
  }, [clearConflict, hydrateSurfaces, onFollowupMessage, onToast, runSurfaceBusy, store.surfaces, transport, updateVersionMonotonic])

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
    store, busyAction, surfaceVersions, versionConflicts,
    activeBlockingSurface, inlineSurfacesByTurn, orphanInlineSurfaces,
    handleA2uiSseEvent, hydrateSurfaces, hydrateFromResumeTurns, resetSurfaces, handleUpdatePath, handleAction, handleRpc,
  }
}

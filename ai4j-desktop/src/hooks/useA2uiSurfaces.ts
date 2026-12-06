import { useCallback, useMemo, useRef, useState } from "react"
import type { A2uiEnvelope, A2uiLifecycleState, A2uiSurfaceState } from "@/a2ui/types"
import {
  type A2uiHttpTransport,
  callA2uiAgentFunction,
  fetchA2uiSurfaces,
  postA2uiAction,
} from "@/api/a2uiClient"
import {
  abortStreamingA2uiSurface,
  applyA2uiEnvelope,
  buildOutboundActionEnvelope,
  buildOutboundRpcEnvelope,
  createEmptyA2uiStore,
  isPathDirective,
  normalizePointer,
  setSurfaceLifecycleState,
  setSurfaceValidationErrors,
  startStreamingA2uiSurface,
  updateSurfaceDataPath,
  validateSurfaceChecks,
} from "@/lib/a2uiStore"
import { extractSurfacesFromResumeTurns } from "@/lib/a2uiTimeline"

export interface UseA2uiSurfacesOptions {
  transport: A2uiHttpTransport
  onFollowupMessage?: (message: string) => void
  onToast?: (message: string) => void
}

export function useA2uiSurfaces({
  transport,
  onFollowupMessage,
  onToast,
}: UseA2uiSurfacesOptions) {
  const [store, setStore] = useState(() => createEmptyA2uiStore())
  const [busyAction, setBusyAction] = useState<string | null>(null)
  const hydrationEpochRef = useRef(0)

  const handleA2uiSseEvent = useCallback((eventName: string, data: Record<string, unknown>): boolean => {
    if (eventName === "a2ui.streaming") {
      const sid = typeof data.surfaceId === "string" ? data.surfaceId.trim() : ""
      const streamState = typeof data.state === "string" ? data.state.trim().toLowerCase() : ""
      if (!sid) return true
      if (streamState === "streaming") {
        setStore((prev) =>
          startStreamingA2uiSurface(prev, {
            surfaceId: sid,
            turnId: typeof data.turnId === "string" ? data.turnId : undefined,
            title: typeof data.title === "string" ? data.title : undefined,
          }),
        )
      } else if (streamState === "aborted") {
        setStore((prev) => abortStreamingA2uiSurface(prev, sid))
      }
      return true
    }
    if (eventName === "a2ui.surface") {
      const envelope = data.envelope as A2uiEnvelope | undefined
      if (!envelope) return true
      setStore((prev) =>
        applyA2uiEnvelope(prev, envelope, {
          turnId: typeof data.turnId === "string" ? data.turnId : undefined,
          callId: typeof data.callId === "string" ? data.callId : undefined,
          state: typeof data.state === "string" ? (data.state as A2uiLifecycleState) : undefined,
          blocking: typeof data.blocking === "boolean" ? data.blocking : undefined,
        }),
      )
      return true
    }
    if (eventName === "a2ui.state") {
      const sid = typeof data.surfaceId === "string" ? data.surfaceId : ""
      const nextState = typeof data.state === "string" ? (data.state as A2uiLifecycleState) : null
      if (sid && nextState) {
        setStore((prev) => setSurfaceLifecycleState(prev, sid, nextState))
      }
      return true
    }
    if (eventName === "a2ui.dataModel") {
      const envelope = data.envelope as A2uiEnvelope | undefined
      if (envelope) {
        setStore((prev) => applyA2uiEnvelope(prev, envelope))
      }
      return true
    }
    return false
  }, [])

  const hydrateSurfaces = useCallback(async () => {
    const epoch = ++hydrationEpochRef.current
    try {
      const res = await fetchA2uiSurfaces(transport)
      if (hydrationEpochRef.current !== epoch) return
      const records = res.surfaces || []
      if (records.length === 0) return
      let next = createEmptyA2uiStore()
      for (const rec of records) {
        if (rec?.envelope) {
          next = applyA2uiEnvelope(next, rec.envelope, {
            turnId: rec.turnId,
            callId: rec.callId,
            state: rec.state,
            blocking: rec.blocking,
          })
        }
      }
      setStore(next)
    } catch {
      // ignore hydration errors on older daemons
    }
  }, [transport])

  const hydrateFromResumeTurns = useCallback((rawTurns: unknown) => {
    const records = extractSurfacesFromResumeTurns(rawTurns)
    if (records.length === 0) return
    setStore((prev) => {
      let next = prev
      for (const rec of records) {
        next = applyA2uiEnvelope(next, rec.envelope, {
          turnId: rec.turnId,
          callId: rec.callId,
          state: rec.state,
          blocking: rec.blocking,
        })
      }
      return next
    })
  }, [])

  const resetSurfaces = useCallback(() => {
    hydrationEpochRef.current += 1
    setStore(createEmptyA2uiStore())
  }, [])

  const handleUpdatePath = useCallback((surfaceId: string, pointer: string, value: unknown) => {
    setStore((prev) => updateSurfaceDataPath(prev, surfaceId, pointer, value))
  }, [])

  const handleAction = useCallback(
    async (
      surfaceId: string,
      name: string,
      sourceComponentId?: string,
      context?: Record<string, unknown>,
    ) => {
      const surface = store.surfaces[surfaceId]
      if (!surface || surface.state !== "active") return

      const errors = validateSurfaceChecks(surface)
      if (Object.keys(errors).length > 0) {
        setStore((prev) => setSurfaceValidationErrors(prev, surfaceId, errors))
        return
      }

      const key = `${sourceComponentId || surfaceId}:${name}`
      setBusyAction(key)
      try {
        const envelope = buildOutboundActionEnvelope(surface, name, sourceComponentId, context)
        const resp = await postA2uiAction(transport, envelope)
        if (resp.state) {
          setStore((prev) => setSurfaceLifecycleState(prev, surfaceId, resp.state!))
        }
        if (!resp.ok && resp.errorMessage) {
          onToast?.(resp.errorMessage)
        } else if (resp.followupMessage && !surface.blocking) {
          onFollowupMessage?.(resp.followupMessage)
        }
      } catch (err) {
        onToast?.(err instanceof Error ? err.message : "Failed to submit A2UI action")
        void hydrateSurfaces()
      } finally {
        setBusyAction(null)
      }
    },
    [hydrateSurfaces, onFollowupMessage, onToast, store.surfaces, transport],
  )

  const handleRpc = useCallback(
    async (
      surfaceId: string,
      name: string,
      args?: Record<string, unknown>,
      sourceComponentId?: string,
      catalogId?: string,
    ) => {
      const surface = store.surfaces[surfaceId]
      if (!surface || surface.state !== "active") return

      const callId = `rpc_${Date.now().toString(36)}`
      const key = `${sourceComponentId || surfaceId}:${name}`
      setBusyAction(key)
      try {
        const envelope = buildOutboundRpcEnvelope(
          callId,
          surface,
          name,
          args,
          sourceComponentId,
          catalogId,
        )
        const resp = await callA2uiAgentFunction(transport, envelope)
        setStore((prev) => {
          let next = prev
          if (resp.dataModelUpdates) {
            if (Array.isArray(resp.dataModelUpdates)) {
              for (const op of resp.dataModelUpdates) {
                if (op && op.path !== undefined) {
                  const targetSid = op.surfaceId || surfaceId
                  const payload = op.value !== undefined ? op.value : op.contents
                  next = updateSurfaceDataPath(next, targetSid, op.path, payload)
                }
              }
            } else {
              for (const [ptr, val] of Object.entries(resp.dataModelUpdates || {})) {
                next = updateSurfaceDataPath(next, surfaceId, ptr, val)
              }
            }
          }
          const resultObj =
            resp.result && typeof resp.result === "object" && !Array.isArray(resp.result)
              ? (resp.result as Record<string, unknown>)
              : null
          if (resultObj && typeof resultObj.valid === "boolean") {
            const latestSurface = next.surfaces[surfaceId]
            const srcComp = sourceComponentId ? latestSurface?.components[sourceComponentId] : undefined
            const boundPath =
              srcComp && isPathDirective(srcComp.value)
                ? normalizePointer(srcComp.value["@path"])
                : typeof args?.field === "string" && args.field.trim()
                  ? normalizePointer(args.field)
                  : null
            if (latestSurface && boundPath) {
              const nextErrors = { ...latestSurface.validationErrors }
              if (resultObj.valid) {
                delete nextErrors[boundPath]
              } else {
                const rawErrs = Array.isArray(resultObj.errors) ? resultObj.errors : []
                const msg =
                  (typeof rawErrs[0] === "string" && rawErrs[0].trim()) ||
                  (typeof resultObj.message === "string" && resultObj.message.trim()) ||
                  resp.errorMessage ||
                  "Validation failed"
                nextErrors[boundPath] = msg
              }
              next = setSurfaceValidationErrors(next, surfaceId, nextErrors)
            }
          }
          return next
        })
        if (!resp.ok && resp.errorMessage) {
          onToast?.(resp.errorMessage)
        }
      } catch (err) {
        onToast?.(err instanceof Error ? err.message : "A2UI function call failed")
      } finally {
        setBusyAction(null)
      }
    },
    [onToast, store.surfaces, transport],
  )

  const activeBlockingSurface = useMemo<A2uiSurfaceState | null>(() => {
    for (let i = store.order.length - 1; i >= 0; i--) {
      const s = store.surfaces[store.order[i]]
      if (s && s.blocking && s.state === "active") return s
    }
    return null
  }, [store])

  const inlineSurfacesByTurn = useMemo<Record<string, A2uiSurfaceState[]>>(() => {
    const map: Record<string, A2uiSurfaceState[]> = {}
    for (const id of store.order) {
      const s = store.surfaces[id]
      if (!s || s.blocking || !s.turnId) continue
      if (!map[s.turnId]) map[s.turnId] = []
      map[s.turnId].push(s)
    }
    return map
  }, [store])

  const orphanInlineSurfaces = useMemo<A2uiSurfaceState[]>(() => {
    const out: A2uiSurfaceState[] = []
    for (const id of store.order) {
      const s = store.surfaces[id]
      if (s && !s.blocking && !s.turnId) out.push(s)
    }
    return out
  }, [store])

  return {
    store,
    busyAction,
    activeBlockingSurface,
    inlineSurfacesByTurn,
    orphanInlineSurfaces,
    handleA2uiSseEvent,
    hydrateSurfaces,
    hydrateFromResumeTurns,
    resetSurfaces,
    handleUpdatePath,
    handleAction,
    handleRpc,
  }
}

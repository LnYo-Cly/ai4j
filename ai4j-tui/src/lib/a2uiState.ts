import { createMemo, createSignal, type Accessor, type Setter } from "solid-js"
import type { A2uiApiClient } from "../client/a2uiClient.js"
import type {
  A2uiCallDescriptor,
  A2uiEnvelope,
  A2uiLifecycleState,
  A2uiStoreState,
  A2uiSurfaceRecord,
  A2uiSurfaceState,
} from "../client/a2uiTypes.js"
import type { Ai4jBackendClient } from "../client/types.js"
import type { ChatTurn } from "../data/demoSession.js"
import type { ToastLevel } from "../components/ToastOverlay.js"
import { copyTextToClipboard, type CopyClipboardResult } from "../utils/clipboard.js"
import { createInitialFocusState, type A2uiFocusState } from "./a2uiFocusState.js"
import { serializeA2uiSurfaceToMarkdown } from "./a2uiMarkdown.js"
import {
  abortStreamingA2uiSurface,
  applyA2uiEnvelope,
  buildOutboundActionEnvelope,
  buildOutboundRpcEnvelope,
  collectActiveActionButtons,
  createEmptyA2uiStore,
  insertInlineA2uiSegment,
  isPathDirective,
  isRpcCallDescriptor,
  normalizePointer,
  removeInlineA2uiSegment,
  setSurfaceLifecycleState,
  setSurfaceValidationErrors,
  startStreamingA2uiSurface,
  updateSurfaceDataPath,
  validateSurfaceChecks,
} from "./a2uiStore.js"

export interface CreateTuiA2uiControllerOptions {
  client?: Ai4jBackendClient
  a2uiClient?: A2uiApiClient
  onCopyClipboard?: (text: string) => Promise<CopyClipboardResult>
  setTurns: Setter<ChatTurn[]>
  flushPendingDeltas: () => void
  ensureAssistantTurn: (turnId: string) => void
  onFollowupMessage: (message: string) => void
  showToast: (message: string, level?: ToastLevel) => void
  setLastNotice: (notice: string) => void
}

export function createTuiA2uiController(opts: CreateTuiA2uiControllerOptions) {
  const [store, setStore] = createSignal<A2uiStoreState>(createEmptyA2uiStore())
  const [busyAction, setBusyAction] = createSignal<string | null>(null)
  const [focusState, setFocusState] = createSignal<A2uiFocusState | null>(null)
  let hydrationEpoch = 0

  const resolveApiClient = (): A2uiApiClient | undefined =>
    opts.a2uiClient ?? opts.client?.a2uiClient

  const attachInlineSurfaceToTurn = (surfaceId: string, rawTurnId?: string) => {
    opts.flushPendingDeltas()
    if (rawTurnId) {
      opts.ensureAssistantTurn(rawTurnId)
    }
    const targetId = rawTurnId ? `a-${rawTurnId}` : null
    opts.setTurns((prev) => {
      if (targetId && prev.some((t) => t.id === targetId)) {
        return prev.map((t) => (t.id === targetId ? insertInlineA2uiSegment(t, surfaceId) : t))
      }
      for (let i = prev.length - 1; i >= 0; i--) {
        if (prev[i].role === "assistant") {
          const copy = [...prev]
          copy[i] = insertInlineA2uiSegment(copy[i], surfaceId)
          return copy
        }
      }
      return prev
    })
  }

  const handleBackendEvent = (eventName: string, data: Record<string, unknown>): boolean => {
    if (eventName === "a2ui.streaming") {
      const sid = typeof data.surfaceId === "string" ? data.surfaceId.trim() : ""
      if (!sid) return true
      const rawState = typeof data.state === "string" ? data.state.trim().toLowerCase() : "streaming"
      if (rawState === "aborted") {
        setStore((prev) => abortStreamingA2uiSurface(prev, sid))
        opts.setTurns((prev) => prev.map((t) => removeInlineA2uiSegment(t, sid)))
        return true
      }
      const turnId = typeof data.turnId === "string" ? data.turnId : undefined
      const title = typeof data.title === "string" ? data.title : undefined
      const blocking = typeof data.blocking === "boolean" ? data.blocking : false
      setStore((prev) => startStreamingA2uiSurface(prev, sid, { turnId, title, blocking }))
      if (!blocking) {
        attachInlineSurfaceToTurn(sid, turnId)
      }
      return true
    }

    if (eventName === "a2ui.surface") {
      const envelope = data.envelope as A2uiEnvelope | undefined
      if (!envelope) return true
      const turnId = typeof data.turnId === "string" ? data.turnId : undefined
      const callId = typeof data.callId === "string" ? data.callId : undefined
      const state = typeof data.state === "string" ? (data.state as A2uiLifecycleState) : undefined
      const blocking = typeof data.blocking === "boolean" ? data.blocking : undefined

      let createdSurface: A2uiSurfaceState | null = null
      setStore((prev) => {
        const next = applyA2uiEnvelope(prev, envelope, { turnId, callId, state, blocking })
        const sid =
          envelope.createSurface?.surfaceId ??
          envelope.updateComponents?.surfaceId ??
          envelope.updateDataModel?.surfaceId ??
          (typeof data.surfaceId === "string" ? data.surfaceId : undefined)
        if (sid && next.surfaces[sid]) {
          createdSurface = next.surfaces[sid]
        }
        return next
      })

      const surface = createdSurface as A2uiSurfaceState | null
      if (surface && !surface.blocking && envelope.createSurface?.surfaceId) {
        attachInlineSurfaceToTurn(surface.surfaceId, surface.turnId)
      } else if (surface && surface.blocking && surface.state === "active") {
        opts.setLastNotice("A2UI form awaiting input")
      }
      return true
    }

    if (eventName === "a2ui.state") {
      const sid = typeof data.surfaceId === "string" ? data.surfaceId : ""
      const nextState =
        typeof data.state === "string" ? (data.state as A2uiLifecycleState) : null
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
  }

  const hydrateFromRecords = (records: A2uiSurfaceRecord[]) => {
    if (!Array.isArray(records) || records.length === 0) return
    setStore((prev) => {
      let next = prev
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
      return next
    })
  }

  const hydrate = async () => {
    const api = resolveApiClient()
    if (!api) return
    const epoch = ++hydrationEpoch
    try {
      const res = await api.listSurfaces()
      if (hydrationEpoch !== epoch) return
      const records = res.surfaces || []
      if (records.length === 0) return
      setStore((prev) => {
        let next = prev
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
        return next
      })
    } catch {
      // Older daemons without /a2ui/surfaces degrade silently
    }
  }

  const reset = () => {
    hydrationEpoch += 1
    setStore(createEmptyA2uiStore())
    setBusyAction(null)
    setFocusState(null)
  }

  const updatePath = (surfaceId: string, pointer: string, value: unknown) => {
    setStore((prev) => updateSurfaceDataPath(prev, surfaceId, pointer, value))
  }

  const triggerAction = async (
    surfaceId: string,
    name: string,
    sourceComponentId?: string,
    context?: Record<string, unknown>,
  ) => {
    const surface = store().surfaces[surfaceId]
    if (!surface || surface.state !== "active") return
    const errors = validateSurfaceChecks(surface)
    if (Object.keys(errors).length > 0) {
      setStore((prev) => setSurfaceValidationErrors(prev, surfaceId, errors))
      const firstErr = Object.values(errors)[0]
      opts.showToast(firstErr || "Please check required form fields", "warning")
      return
    }
    const api = resolveApiClient()
    if (!api) {
      opts.showToast("A2UI client is not connected", "warning")
      return
    }
    const key = `${sourceComponentId || surfaceId}:${name}`
    setBusyAction(key)
    try {
      const envelope = buildOutboundActionEnvelope(surface, name, sourceComponentId, context)
      const resp = await api.postAction(envelope)
      if (resp.state) {
        setStore((prev) => setSurfaceLifecycleState(prev, surfaceId, resp.state!))
      }
      if (!resp.ok && resp.errorMessage) {
        opts.showToast(resp.errorMessage, "error")
      } else if (resp.followupMessage && !surface.blocking) {
        opts.onFollowupMessage(resp.followupMessage)
      } else if (surface.blocking && resp.ok) {
        opts.setLastNotice(`Submitted ${surface.title || surfaceId}`)
      }
    } catch (err) {
      opts.showToast(err instanceof Error ? err.message : "Failed to submit A2UI action", "error")
      void hydrate()
    } finally {
      setBusyAction(null)
    }
  }

  const triggerRpc = async (
    surfaceId: string,
    name: string,
    args?: Record<string, unknown>,
    sourceComponentId?: string,
    catalogId?: string,
  ) => {
    const surface = store().surfaces[surfaceId]
    if (!surface || surface.state !== "active") return
    const api = resolveApiClient()
    if (!api) {
      opts.showToast("A2UI client is not connected", "warning")
      return
    }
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
      const resp = await api.callRpc(envelope)
      if (resp.dataModelUpdates) {
        setStore((prev) => {
          let next = prev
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
          return next
        })
      }
      if (resp.result && typeof resp.result === "object" && !Array.isArray(resp.result)) {
        const rec = resp.result as Record<string, unknown>
        if (typeof rec.valid === "boolean") {
          const comp = sourceComponentId ? surface.components[sourceComponentId] : undefined
          const rawPtr =
            typeof args?.path === "string" && args.path.trim()
              ? args.path
              : comp && isPathDirective(comp.value)
                ? comp.value["@path"]
                : undefined
          if (rawPtr) {
            const normPtr = normalizePointer(rawPtr)
            setStore((prev) => {
              const cur = prev.surfaces[surfaceId]
              if (!cur) return prev
              const nextErrors = { ...cur.validationErrors }
              if (rec.valid === false) {
                const errs = Array.isArray(rec.errors) ? rec.errors.map(String).filter(Boolean) : []
                const msg =
                  errs[0] ||
                  (typeof rec.message === "string" && rec.message.trim()) ||
                  "Validation failed"
                nextErrors[normPtr] = msg
              } else {
                delete nextErrors[normPtr]
              }
              return setSurfaceValidationErrors(prev, surfaceId, nextErrors)
            })
          }
        }
      }
      if (!resp.ok && resp.errorMessage) {
        opts.showToast(resp.errorMessage, "error")
      }
    } catch (err) {
      opts.showToast(err instanceof Error ? err.message : "A2UI function call failed", "error")
    } finally {
      setBusyAction(null)
    }
  }

  const dispatchCall = (
    surfaceId: string,
    componentId: string,
    call: A2uiCallDescriptor,
  ) => {
    if (isRpcCallDescriptor(call)) {
      void triggerRpc(surfaceId, call.name, call.args, componentId, call.catalogId)
    } else {
      void triggerAction(surfaceId, call.name, componentId, call.args)
    }
  }

  const activeBlockingSurface: Accessor<A2uiSurfaceState | null> = createMemo(() => {
    const s = store()
    for (let i = s.order.length - 1; i >= 0; i--) {
      const surf = s.surfaces[s.order[i]]
      if (surf && surf.blocking && surf.state === "active") return surf
    }
    return null
  })

  const surfacesById: Accessor<Record<string, A2uiSurfaceState>> = createMemo(
    () => store().surfaces,
  )

  const focusedSurface: Accessor<A2uiSurfaceState | null> = createMemo(() => {
    const fs = focusState()
    if (!fs) return null
    const surf = store().surfaces[fs.surfaceId]
    return surf && surf.state !== "streaming" ? surf : null
  })

  const latestInlineSurface = (requireActionButtons: boolean): A2uiSurfaceState | null => {
    const s = store()
    for (let i = s.order.length - 1; i >= 0; i--) {
      const surf = s.surfaces[s.order[i]]
      if (!surf || surf.blocking || surf.state === "streaming") continue
      if (requireActionButtons) {
        if (surf.state === "active" && collectActiveActionButtons(surf).length > 0) return surf
      } else {
        return surf
      }
    }
    return null
  }

  const enterFocus = (surfaceId?: string) => {
    const s = store()
    const explicit = surfaceId ? s.surfaces[surfaceId] : undefined
    const target = explicit && explicit.state !== "streaming" ? explicit : latestInlineSurface(false)
    if (!target) {
      opts.showToast("No inline A2UI surface available to focus", "info")
      return
    }
    setFocusState(createInitialFocusState(target))
    opts.setLastNotice(`Focused A2UI: ${target.title || target.surfaceId}`)
  }

  const exitFocus = () => {
    if (focusState() !== null) setFocusState(null)
  }

  const copyLatestSurfaceMarkdown = async () => {
    const target = focusedSurface() ?? latestInlineSurface(false) ?? activeBlockingSurface()
    if (!target) {
      opts.showToast("No A2UI surface available to copy", "info")
      return
    }
    const md = serializeA2uiSurfaceToMarkdown(target)
    if (!md) {
      opts.showToast("A2UI surface has no exportable content", "info")
      return
    }
    const copyFn = opts.onCopyClipboard ?? copyTextToClipboard
    const res = await copyFn(md)
    if (res.ok) {
      opts.showToast(`Copied A2UI Markdown (${res.chars} chars)`, "success")
      opts.setLastNotice(`Copied A2UI Markdown (${res.chars} chars)`)
    } else {
      opts.showToast(res.error || "Failed to copy A2UI Markdown", "warning")
    }
  }

  const unplacedSurfacesForTurn = (
    rawTurnId: string,
    placedIds: Set<string>,
  ): A2uiSurfaceState[] => {
    const s = store()
    const cleanId = rawTurnId.startsWith("a-")
      ? rawTurnId.slice(2)
      : rawTurnId.endsWith("-a")
        ? rawTurnId.slice(0, -2)
        : rawTurnId
    const out: A2uiSurfaceState[] = []
    for (const sid of s.order) {
      if (placedIds.has(sid)) continue
      const surf = s.surfaces[sid]
      if (!surf || surf.blocking) continue
      if (surf.turnId === cleanId || surf.turnId === rawTurnId) {
        out.push(surf)
      }
    }
    return out
  }

  const tryDispatchSlashCommand = (rawInput: string): boolean => {
    const trimmed = rawInput.trim()
    if (!/^\/a2ui(?:\s|$)/i.test(trimmed)) return false
    const arg = trimmed.replace(/^\/a2ui\s*/i, "").trim()
    const lowerArg = arg.toLowerCase()
    if (lowerArg === "focus" || lowerArg.startsWith("focus ")) {
      enterFocus(arg.slice(5).trim() || undefined)
      return true
    }
    if (lowerArg === "copy") {
      void copyLatestSurfaceMarkdown()
      return true
    }
    const target = latestInlineSurface(true)
    if (!target) {
      opts.showToast("No active inline A2UI actions available", "info")
      return true
    }
    const buttons = collectActiveActionButtons(target)
    if (!arg) {
      const summary = buttons.map((b) => `/a2ui ${b.index} (${b.label})`).join(" · ")
      opts.showToast(`A2UI: ${summary}`, "info")
      opts.setLastNotice(`A2UI actions: ${summary}`)
      return true
    }
    const idx = Number.parseInt(arg, 10)
    const matched =
      !Number.isNaN(idx) && idx >= 1 && idx <= buttons.length
        ? buttons[idx - 1]
        : buttons.find(
            (b) =>
              b.call.name.toLowerCase() === lowerArg ||
              b.label.toLowerCase().includes(lowerArg),
          )
    if (!matched) {
      opts.showToast(`Unknown A2UI action "${arg}" (1..${buttons.length})`, "warning")
      return true
    }
    dispatchCall(target.surfaceId, matched.componentId, matched.call)
    return true
  }

  return {
    store,
    busyAction,
    focusState,
    setFocusState,
    focusedSurface,
    enterFocus,
    exitFocus,
    copyLatestSurfaceMarkdown,
    activeBlockingSurface,
    surfacesById,
    unplacedSurfacesForTurn,
    handleBackendEvent,
    hydrate,
    hydrateFromRecords,
    reset,
    updatePath,
    triggerAction,
    triggerRpc,
    dispatchCall,
    tryDispatchSlashCommand,
  }
}

export type TuiA2uiController = ReturnType<typeof createTuiA2uiController>

import { useEffect, useRef, useState, type MutableRefObject } from "react"
import type { DesktopDaemonClient } from "@/api/client"
import type { AppSessionState } from "@/hooks/useAppSessionState"
import { extractSessionPromptHistory, resetPromptHistory } from "@/lib/promptHistory"
import { mapResumeTurns, mergeHydratedAndLiveTurns } from "@/lib/sessionEventGuard"
import { extractCompactInfoFromRecord, findModelDescriptor, hydrateTurnsFromTrajectory } from "@/lib/trajectoryHydrator"
import type { HarnessOverview, ModelDescriptor } from "@/types"

type TauriInvoke = <T = unknown>(cmd: string, args?: Record<string, unknown>) => Promise<T>
export const getTauriInvoke = (): TauriInvoke | undefined => {
  const fn = typeof window === "undefined" ? undefined : (window as unknown as { __TAURI__?: { core?: { invoke?: TauriInvoke } } }).__TAURI__?.core?.invoke
  return typeof fn === "function" ? fn : undefined
}
export const toErrMsg = (err: unknown, fallback?: string): string => (err instanceof Error ? err.message : (fallback ?? String(err)))
export const isAbortError = (err: unknown, signal?: AbortSignal): boolean =>
  Boolean(signal?.aborted) || (typeof err === "object" && err !== null && (err as { name?: string }).name === "AbortError")
export const makeId = (prefix: string): string => `${prefix}-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`
export function clearTimerRef(ref: MutableRefObject<number | null>): void {
  if (ref.current !== null) {
    window.clearTimeout(ref.current)
    ref.current = null
  }
}
export function useLatestRef<T>(value: T): MutableRefObject<T> {
  const ref = useRef(value)
  ref.current = value
  return ref
}
export function useWindowListener<K extends keyof WindowEventMap>(type: K, handler: (ev: WindowEventMap[K]) => void, enabled = true): void {
  const handlerRef = useLatestRef(handler)
  useEffect(() => {
    if (!enabled || typeof window === "undefined") return
    const listener = (ev: WindowEventMap[K]) => handlerRef.current(ev)
    window.addEventListener(type, listener)
    return () => window.removeEventListener(type, listener)
  }, [type, enabled, handlerRef])
}
export function useMediaQuery(query: string, onChange?: (matches: boolean) => void): boolean {
  const onChangeRef = useLatestRef(onChange)
  const [matches, setMatches] = useState(() =>
    typeof window !== "undefined" && typeof window.matchMedia === "function" ? window.matchMedia(query).matches : false,
  )
  useEffect(() => {
    if (typeof window === "undefined" || typeof window.matchMedia !== "function") return
    const mq = window.matchMedia(query)
    setMatches(mq.matches)
    const handle = (ev: MediaQueryListEvent) => {
      setMatches(ev.matches)
      onChangeRef.current?.(ev.matches)
    }
    const useModern = typeof mq.addEventListener === "function"
    if (useModern) mq.addEventListener("change", handle)
    else mq.addListener(handle)
    return () => (useModern ? mq.removeEventListener("change", handle) : mq.removeListener(handle))
  }, [query, onChangeRef])
  return matches
}

const getStorage = (session?: boolean): Storage | null =>
  typeof window === "undefined" ? null : session ? window.sessionStorage : window.localStorage
export const readStorage = (key: string, session?: boolean): string | null => {
  try { return getStorage(session)?.getItem(key) ?? null } catch { return null }
}
export function writeStorage(key: string, value: string | null, session?: boolean): void {
  try {
    const store = getStorage(session)
    if (store) value === null ? store.removeItem(key) : store.setItem(key, value)
  } catch { /* ignore */ }
}
export function readStorageJson<T>(key: string, fallback: T, session?: boolean): T {
  const raw = readStorage(key, session)
  if (!raw) return fallback
  try { return JSON.parse(raw) as T } catch { return fallback }
}
export async function runWithToast<T>(fn: () => Promise<T>, onToast: (msg: string) => void, fallbackMsg?: string): Promise<T | undefined> {
  try { return await fn() } catch (err) {
    onToast(toErrMsg(err, fallbackMsg))
    return undefined
  }
}
export function applyHarnessOverview(ov: HarnessOverview, session: Pick<AppSessionState, "patchState">): void {
  session.patchState({
    harnessOverview: ov,
    ...(ov.activeGoal !== undefined ? { activeGoal: ov.activeGoal ?? null } : {}),
    ...(ov.agents ? { agentsSnapshot: ov.agents } : {}),
  })
}
export async function fetchAndSyncModelCatalog(
  client: DesktopDaemonClient, provider: string | undefined, baseUrl: string, targetModel: string | null | undefined,
  session: Pick<AppSessionState, "patchState">, isStale?: () => boolean,
): Promise<ModelDescriptor | null> {
  const res = await client.fetchModels({ provider, baseUrl })
  if (isStale?.() || !Array.isArray(res.items) || !res.items.length) return null
  const matched = findModelDescriptor(res.items, targetModel || undefined)
  session.patchState({ modelCatalog: res.items, ...(matched ? { activeModelMeta: matched } : {}) })
  return matched
}
export type StableSessionHandles = Pick<AppSessionState, "streamingStore" | "refs" | "set" | "patchState" | "applySnapshot">
export async function hydrateResumedSession(opts: {
  client: DesktopDaemonClient, session: StableSessionHandles, sessionId: string, isStale: () => boolean
  hydrateA2ui: (turns: unknown) => void, cleanText: (raw: string) => string, syncCheckpoints?: boolean
}): Promise<void> {
  const { client, session: { streamingStore, refs, set, patchState, applySnapshot }, sessionId, isStale, hydrateA2ui, cleanText, syncCheckpoints } = opts
  const res = await client.resumeSession(sessionId)
  if (isStale()) return
  streamingStore.resetEpoch()
  resetPromptHistory(refs.promptHistoryStateRef.current)
  patchState({ deliverables: [], selectedDeliverable: null, ...(res.session.interruptedTurn === undefined ? { interruptedTurn: null } : {}) })
  applySnapshot(res.session)
  void client.listSessions().then((list) => { if (!isStale()) set.setSessions(list) }).catch(() => {})
  if (syncCheckpoints) void client.listCheckpoints().then((cp) => { if (!isStale()) set.setCanRedo(Boolean(cp.canRedo)) }).catch(() => { if (!isStale()) set.setCanRedo(false) })
  const mapped = mapResumeTurns(res.turns, extractCompactInfoFromRecord)
  const traj = await client.getTrajectory().catch(() => null)
  if (isStale()) return
  hydrateA2ui(res.turns)
  const nextTurns = traj ? mergeHydratedAndLiveTurns(hydrateTurnsFromTrajectory(traj.entries || []), mapped, cleanText) : mapped
  patchState({ turns: nextTurns, ...(traj ? { trajectory: traj.entries || [], ...(traj.stats ? { stats: traj.stats } : {}) } : {}) })
  resetPromptHistory(refs.promptHistoryStateRef.current, extractSessionPromptHistory(nextTurns, cleanText))
}

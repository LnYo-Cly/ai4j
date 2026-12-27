import { Channel, invoke as tauriInvoke, isTauri as tauriIsTauri } from "@tauri-apps/api/core"
import { listen as tauriListen } from "@tauri-apps/api/event"

export { Channel }

export type TauriInvokeFn = <T = unknown>(cmd: string, args?: Record<string, unknown>) => Promise<T>
export type TauriUnlistenFn = () => void

export interface TauriEventEnvelope<T = unknown> {
  event?: string
  id?: number
  payload?: T
}

export type TauriEventListenFn = <T = unknown>(
  event: string,
  handler: (event: TauriEventEnvelope<T>) => void,
) => Promise<TauriUnlistenFn> | TauriUnlistenFn

export interface TauriBridgeAdapter {
  isTauri?: () => boolean
  invoke?: TauriInvokeFn | null
  listen?: TauriEventListenFn | null
}

export interface TauriBridgeHostLike {
  tauriBridge?: TauriBridgeAdapter | null
  isTauri?: boolean
}

let testBridgeOverride: TauriBridgeAdapter | null | undefined = undefined

const nativeInvoke: TauriInvokeFn = <T = unknown>(cmd: string, args?: Record<string, unknown>): Promise<T> =>
  tauriInvoke<T>(cmd, args)

const nativeListen: TauriEventListenFn = <T = unknown>(
  event: string,
  handler: (event: TauriEventEnvelope<T>) => void,
): Promise<TauriUnlistenFn> =>
  tauriListen<T>(event, (ev) => {
    handler({ event: ev.event, id: ev.id, payload: ev.payload })
  })

function extractHostOverride(host: unknown): TauriBridgeAdapter | null {
  if (!host || typeof host !== "object") return null
  const candidate = host as TauriBridgeHostLike
  if ("tauriBridge" in candidate) {
    return candidate.tauriBridge ?? null
  }
  if (candidate.isTauri === true) {
    return { isTauri: () => true }
  }
  return null
}

function adapterIndicatesTauri(adapter: TauriBridgeAdapter | null): boolean {
  if (!adapter) return false
  if (typeof adapter.isTauri === "function") return Boolean(adapter.isTauri())
  return typeof adapter.invoke === "function" || typeof adapter.listen === "function"
}

export function setTauriBridgeForTests(adapter: TauriBridgeAdapter | null): void {
  testBridgeOverride = adapter
}

export function resetTauriBridgeForTests(): void {
  testBridgeOverride = undefined
}

export function isTauriRuntime(host?: unknown): boolean {
  if (host !== undefined) {
    return adapterIndicatesTauri(extractHostOverride(host))
  }
  if (testBridgeOverride !== undefined) {
    return adapterIndicatesTauri(testBridgeOverride)
  }
  try {
    return Boolean(tauriIsTauri())
  } catch {
    return false
  }
}

export function getTauriInvoke(host?: unknown): TauriInvokeFn | null {
  if (host !== undefined) {
    const adapter = extractHostOverride(host)
    return typeof adapter?.invoke === "function" ? adapter.invoke : null
  }
  if (testBridgeOverride !== undefined) {
    return typeof testBridgeOverride?.invoke === "function" ? testBridgeOverride.invoke : null
  }
  return isTauriRuntime() ? nativeInvoke : null
}

export function getTauriEventListen(host?: unknown): TauriEventListenFn | null {
  if (host !== undefined) {
    const adapter = extractHostOverride(host)
    return typeof adapter?.listen === "function" ? adapter.listen : null
  }
  if (testBridgeOverride !== undefined) {
    return typeof testBridgeOverride?.listen === "function" ? testBridgeOverride.listen : null
  }
  return isTauriRuntime() ? nativeListen : null
}

export function hasTauriInvoke(host?: unknown): boolean {
  return getTauriInvoke(host) !== null
}

export function hasTauriEventListen(host?: unknown): boolean {
  return getTauriEventListen(host) !== null
}

export async function invokeTauri<T = unknown>(
  cmd: string,
  args?: Record<string, unknown>,
  host?: unknown,
): Promise<T> {
  const invoke = getTauriInvoke(host)
  if (!invoke) {
    throw new Error(`Tauri IPC invoke is unavailable for command '${cmd}'`)
  }
  return invoke<T>(cmd, args)
}

export function listenTauriEvent<T = unknown>(
  event: string,
  handler: (event: TauriEventEnvelope<T>) => void,
  host?: unknown,
): Promise<TauriUnlistenFn> | TauriUnlistenFn | null {
  const listen = getTauriEventListen(host)
  return listen ? listen<T>(event, handler) : null
}

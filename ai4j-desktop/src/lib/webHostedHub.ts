import type { BrowserLocationLike } from "@/api/centerClient"
import type { AuthMethodsDiscoveryResponse, PublicHarnessBoardResponse } from "@/api/centerTypes"
import { isTauriRuntime as isTauriBridgeRuntime, type TauriBridgeAdapter } from "@/lib/tauriBridge"

export interface RuntimeWindowLike {
  tauriBridge?: TauriBridgeAdapter | null
  isTauri?: boolean
  __AI4J_BOOTSTRAP__?: Record<string, unknown>
  location?: BrowserLocationLike & { search?: string }
}

export interface WebHostedHubProbeResult {
  isHubHost: boolean
  authDiscovery: AuthMethodsDiscoveryResponse | null
  publicBoard: PublicHarnessBoardResponse | null
}

const resolveWin = (win?: RuntimeWindowLike | null): RuntimeWindowLike | null =>
  win !== undefined ? win : typeof window !== "undefined" ? (window as unknown as RuntimeWindowLike) : null

export const isTauriRuntime = (win?: RuntimeWindowLike | null): boolean =>
  win !== undefined ? isTauriBridgeRuntime(win) : isTauriBridgeRuntime()

export function hasLocalCliBootstrap(win?: RuntimeWindowLike | null): boolean {
  const boot = resolveWin(win)?.__AI4J_BOOTSTRAP__
  return Boolean(boot && typeof boot === "object")
}

export function readRequestedShellMode(win?: RuntimeWindowLike | null): "hub" | "workbench" | null {
  const search = resolveWin(win)?.location?.search || ""
  if (!search) return null
  try {
    const mode = (new URLSearchParams(search).get("mode") || "").trim().toLowerCase()
    if (mode === "hub" || mode === "center") return "hub"
    if (mode === "workbench" || mode === "studio") return "workbench"
  } catch {
    // ignore malformed query strings
  }
  return null
}

export function isSameOriginWebHostedCandidate(win?: RuntimeWindowLike | null): boolean {
  const requested = readRequestedShellMode(win)
  if (requested) return requested === "hub"
  if (isTauriRuntime(win) || hasLocalCliBootstrap(win)) return false
  const loc = resolveWin(win)?.location
  const origin = loc?.origin || ""
  return Boolean(origin && origin !== "null" && /^https?:/i.test(loc?.protocol || origin))
}

export async function probeSameOriginHub(options?: {
  win?: RuntimeWindowLike | null
  fetchImpl?: typeof fetch
}): Promise<WebHostedHubProbeResult> {
  const win = options?.win
  if (!isSameOriginWebHostedCandidate(win)) return { isHubHost: false, authDiscovery: null, publicBoard: null }
  const requested = readRequestedShellMode(win)
  const origin = (resolveWin(win)?.location?.origin || "").replace(/\/+$/, "")
  const fetchFn = options?.fetchImpl ?? (typeof fetch === "function" ? fetch.bind(globalThis) : null)
  if (!fetchFn) return { isHubHost: requested === "hub", authDiscovery: null, publicBoard: null }

  const [authDiscovery, publicBoard] = await Promise.all([
    fetchJson<AuthMethodsDiscoveryResponse>(fetchFn, `${origin}/api/auth/methods`),
    fetchJson<PublicHarnessBoardResponse>(fetchFn, `${origin}/api/public/harness/board`),
  ])

  const hasValidAuth = Boolean(authDiscovery && Array.isArray(authDiscovery.methods))
  const hasValidPublicBoard = Boolean(publicBoard?.enabled === true)
  let hasLocalMeshDaemon = false
  if (requested !== "hub" && hasValidAuth && !hasValidPublicBoard) {
    const meshStatus = await fetchJson<Record<string, unknown>>(fetchFn, `${origin}/api/mesh/status`)
    hasLocalMeshDaemon = Boolean(meshStatus && typeof meshStatus === "object" && !meshStatus.errorCode)
  }
  return {
    isHubHost: requested === "hub" || hasValidPublicBoard || (hasValidAuth && !hasLocalMeshDaemon),
    authDiscovery: hasValidAuth ? authDiscovery : null,
    publicBoard: hasValidPublicBoard ? publicBoard : null,
  }
}

async function fetchJson<T>(fetchFn: typeof fetch, url: string): Promise<T | null> {
  try {
    const res = await fetchFn(url, { method: "GET", headers: { Accept: "application/json" } })
    if (!res.ok) return null
    const contentType = res.headers?.get("content-type") || ""
    const text = await res.text()
    if (!text || (contentType && !contentType.toLowerCase().includes("json") && text.trim().startsWith("<"))) return null
    return JSON.parse(text) as T
  } catch {
    return null
  }
}

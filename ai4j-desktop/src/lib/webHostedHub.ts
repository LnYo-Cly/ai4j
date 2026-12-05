/**
 * Same-origin Web-Hosted `ai4j-harness-hub` runtime detection and initial probe.
 *
 * Pure domain module: MUST NOT import `@/components/*` or `@/App`.
 */

import type { BrowserLocationLike } from "@/api/centerClient"
import type { AuthMethodsDiscoveryResponse, PublicHarnessBoardResponse } from "@/api/centerTypes"

export interface RuntimeWindowLike {
  __TAURI__?: { core?: { invoke?: unknown } }
  __AI4J_BOOTSTRAP__?: Record<string, unknown>
  location?: BrowserLocationLike & { search?: string }
}

export interface WebHostedHubProbeResult {
  isHubHost: boolean
  authDiscovery: AuthMethodsDiscoveryResponse | null
  publicBoard: PublicHarnessBoardResponse | null
}

export function isTauriRuntime(win?: RuntimeWindowLike | null): boolean {
  const target = win !== undefined ? win : typeof window !== "undefined" ? (window as unknown as RuntimeWindowLike) : null
  return typeof target?.__TAURI__?.core?.invoke === "function"
}

export function hasLocalCliBootstrap(win?: RuntimeWindowLike | null): boolean {
  const target = win !== undefined ? win : typeof window !== "undefined" ? (window as unknown as RuntimeWindowLike) : null
  return Boolean(target?.__AI4J_BOOTSTRAP__ && typeof target.__AI4J_BOOTSTRAP__ === "object")
}

export function readRequestedShellMode(win?: RuntimeWindowLike | null): "hub" | "workbench" | null {
  const target = win !== undefined ? win : typeof window !== "undefined" ? (window as unknown as RuntimeWindowLike) : null
  const search = target?.location?.search || ""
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
  if (requested === "workbench") return false
  if (requested === "hub") return true
  if (isTauriRuntime(win) || hasLocalCliBootstrap(win)) return false
  const target = win !== undefined ? win : typeof window !== "undefined" ? (window as unknown as RuntimeWindowLike) : null
  const origin = target?.location?.origin || ""
  const protocol = target?.location?.protocol || origin
  return Boolean(origin && origin !== "null" && /^https?:/i.test(protocol))
}

export async function probeSameOriginHub(options?: {
  win?: RuntimeWindowLike | null
  fetchImpl?: typeof fetch
}): Promise<WebHostedHubProbeResult> {
  const win = options?.win
  if (!isSameOriginWebHostedCandidate(win)) {
    return { isHubHost: false, authDiscovery: null, publicBoard: null }
  }
  const requested = readRequestedShellMode(win)
  const target = win !== undefined ? win : typeof window !== "undefined" ? (window as unknown as RuntimeWindowLike) : null
  const origin = (target?.location?.origin || "").replace(/\/+$/, "")
  const fetchFn = options?.fetchImpl ?? (typeof fetch === "function" ? fetch.bind(globalThis) : null)
  if (!fetchFn) {
    return { isHubHost: requested === "hub", authDiscovery: null, publicBoard: null }
  }

  const [authDiscovery, publicBoard] = await Promise.all([
    fetchJson<AuthMethodsDiscoveryResponse>(fetchFn, `${origin}/api/auth/methods`),
    fetchJson<PublicHarnessBoardResponse>(fetchFn, `${origin}/api/public/harness/board`),
  ])

  const hasValidAuth = Boolean(authDiscovery && Array.isArray(authDiscovery.methods))
  const hasValidPublicBoard = Boolean(publicBoard && publicBoard.enabled === true)
  let hasLocalMeshDaemon = false
  if (requested !== "hub" && hasValidAuth && !hasValidPublicBoard) {
    // Combined Studio workbench hosts (e.g. local daemon/E2E host serving /api/mesh/status)
    // should stay in the full Studio <App /> shell unless ?mode=hub is explicitly requested.
    const meshStatus = await fetchJson<Record<string, unknown>>(fetchFn, `${origin}/api/mesh/status`)
    hasLocalMeshDaemon = Boolean(meshStatus && typeof meshStatus === "object" && !meshStatus.errorCode)
  }
  const isHubHost =
    requested === "hub" || hasValidPublicBoard || (hasValidAuth && !hasLocalMeshDaemon)
  return {
    isHubHost,
    authDiscovery: hasValidAuth ? authDiscovery : null,
    publicBoard: hasValidPublicBoard ? publicBoard : null,
  }
}

async function fetchJson<T>(fetchFn: typeof fetch, url: string): Promise<T | null> {
  try {
    const res = await fetchFn(url, {
      method: "GET",
      headers: { Accept: "application/json" },
    })
    if (!res.ok) return null
    const contentType = res.headers?.get("content-type") || ""
    const text = await res.text()
    if (!text) return null
    if (contentType && !contentType.toLowerCase().includes("json") && text.trim().startsWith("<")) {
      return null
    }
    return JSON.parse(text) as T
  } catch {
    return null
  }
}

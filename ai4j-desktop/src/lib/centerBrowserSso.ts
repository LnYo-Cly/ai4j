import type { HarnessCenterClient } from "@/api/centerClient"
import type { AuthCapabilityManifest, CenterAuthSession } from "@/api/centerTypes"
import { openExternalUrl } from "@/lib/externalLinks"
import type { MeshHttpTransport } from "@/services/meshClient"

export interface UrlSsoCode {
  code: string
  tenantId?: string
}

/**
 * Reads and immediately strips `?sso_code=...` from the browser URL so one-time SSO
 * exchange codes are never left in history or referrer headers.
 */
export function consumeSsoCodeFromUrl(
  loc?: { search?: string; pathname?: string; hash?: string } | null,
  hist?: { replaceState?: (data: unknown, unused: string, url?: string | URL | null) => void } | null,
): UrlSsoCode | null {
  const effectiveLoc = loc !== undefined ? loc : typeof window !== "undefined" ? window.location : null
  const effectiveHist = hist !== undefined ? hist : typeof window !== "undefined" ? window.history : null
  if (!effectiveLoc?.search) return null
  const params = new URLSearchParams(effectiveLoc.search)
  const code = (params.get("sso_code") || "").trim()
  if (!code) return null
  const tenantId = (params.get("tenantId") || "").trim() || undefined
  params.delete("sso_code")
  params.delete("tenantId")
  const nextQuery = params.toString()
  const cleanUrl = `${effectiveLoc.pathname || "/"}${nextQuery ? `?${nextQuery}` : ""}${effectiveLoc.hash || ""}`
  try {
    effectiveHist?.replaceState?.({}, "", cleanUrl)
  } catch {
    // Ignore restricted history API in sandboxed environments.
  }
  return { code, tenantId }
}

export interface RunBrowserSsoOptions {
  client: HarnessCenterClient
  method: AuthCapabilityManifest
  tenantId?: string
  webHostedMode?: boolean
  daemonClient?: MeshHttpTransport
  openUrl?: (url: string) => Promise<boolean> | void
  navigateTo?: (url: string) => void
  pollIntervalMs?: number
  timeoutMs?: number
  signal?: AbortSignal
}

export interface BrowserSsoResult {
  session?: CenterAuthSession
  redirected?: boolean
  awaitingManualCode?: boolean
}

export async function runBrowserSsoFlow(opts: RunBrowserSsoOptions): Promise<BrowserSsoResult> {
  const { client, method, tenantId, webHostedMode = false, daemonClient } = opts
  const endpoint = client.getEndpoint()
  const isProxy = method.providerId.toLowerCase().includes("proxy")

  if (webHostedMode) {
    if (isProxy) {
      const session = await client.exchangeProxySession(tenantId)
      return { session }
    }
    const base = method.interactiveLoginUrl?.trim() || `${endpoint.apiBaseUrl}/auth/oidc/authorize`
    const sep = base.includes("?") ? "&" : "?"
    const params = new URLSearchParams({ client: "web" })
    if (tenantId?.trim()) params.set("tenantId", tenantId.trim())
    const target = `${base}${sep}${params.toString()}`
    if (opts.navigateTo) {
      opts.navigateTo(target)
    } else if (typeof window !== "undefined") {
      window.location.assign(target)
    }
    return { redirected: true }
  }

  const openFn = opts.openUrl ?? ((url: string) => openExternalUrl(url))
  if (daemonClient && typeof daemonClient.request === "function") {
    const startRes = await daemonClient.request<{
      ok?: boolean
      flowId?: string
      authorizeUrl?: string
      error?: string
    }>("POST", "/harness/center/sso/start", {
      centerUrl: endpoint.origin,
      basePath: endpoint.basePath,
      tenantId: tenantId?.trim() || undefined,
      providerId: method.providerId,
    })
    const flowId = startRes?.flowId?.trim()
    const authorizeUrl = startRes?.authorizeUrl?.trim()
    if (!flowId || !authorizeUrl) {
      throw new Error(startRes?.error || "Failed to initialize local Desktop SSO callback server")
    }
    await openFn(authorizeUrl)

    const pollInterval = Math.max(50, opts.pollIntervalMs ?? 600)
    const deadline = Date.now() + Math.max(5_000, opts.timeoutMs ?? 180_000)
    while (Date.now() < deadline) {
      if (opts.signal?.aborted) {
        throw new Error("SSO sign-in was cancelled")
      }
      await sleep(pollInterval)
      const pollRes = await daemonClient.request<{
        status?: string
        ssoCode?: string
        error?: string
      }>("GET", `/harness/center/sso/poll?flowId=${encodeURIComponent(flowId)}`)
      const status = (pollRes?.status || "").toUpperCase()
      if (status === "COMPLETED" && pollRes?.ssoCode) {
        const session = await client.exchangeSsoCode(pollRes.ssoCode)
        return { session }
      }
      if (status === "ERROR") {
        throw new Error(pollRes?.error || "SSO sign-in failed")
      }
      if (status === "EXPIRED") {
        throw new Error("SSO sign-in timed out. Please try again.")
      }
    }
    throw new Error("SSO sign-in timed out waiting for browser callback")
  }

  // Fallback when running outside local daemon: open Hub SSO page in desktop mode to obtain one-time code
  const fallbackBase = isProxy
    ? `${endpoint.apiBaseUrl}/auth/proxy/session`
    : method.interactiveLoginUrl?.trim() || `${endpoint.apiBaseUrl}/auth/oidc/authorize`
  const sep = fallbackBase.includes("?") ? "&" : "?"
  const params = new URLSearchParams({ client: "desktop" })
  if (tenantId?.trim()) params.set("tenantId", tenantId.trim())
  await openFn(`${fallbackBase}${sep}${params.toString()}`)
  return { awaitingManualCode: true }
}

function sleep(ms: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, ms))
}

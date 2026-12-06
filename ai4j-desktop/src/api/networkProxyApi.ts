export interface SavedProxyEntry {
  id: string
  name: string
  url: string
}

export type GlobalProxyMode = "auto" | "off" | "custom"
export type ScopeProxyMode = "inherit" | "direct" | "custom"

export interface NetworkProxyConfig {
  mode: GlobalProxyMode
  customProxyId: string
  customProxyUrl: string
  pluginDownloadMode: ScopeProxyMode
  pluginDownloadProxyId: string
  appUpdateMode: ScopeProxyMode
  appUpdateProxyId: string
  noProxy: string
  savedProxies: SavedProxyEntry[]
}

export interface NetworkProxyStatusSnapshot {
  detectedSystemProxy: string | null
  detectedSource: string
  systemProxyActive: boolean
  effectiveModelProxy: string | null
  effectivePluginProxy: string | null
  effectiveUpdateProxy: string | null
  config: NetworkProxyConfig
}

export interface NetworkProxyTestResult {
  ok: boolean
  statusCode?: number
  latencyMs?: number
  effectiveProxy?: string
  targetUrl?: string
  message?: string
}

export const DEFAULT_NETWORK_PROXY_CONFIG: NetworkProxyConfig = {
  mode: "auto",
  customProxyId: "",
  customProxyUrl: "",
  pluginDownloadMode: "inherit",
  pluginDownloadProxyId: "",
  appUpdateMode: "inherit",
  appUpdateProxyId: "",
  noProxy: "127.0.0.1,localhost,::1",
  savedProxies: [],
}

export function normalizeNetworkProxyConfig(raw: unknown): NetworkProxyConfig {
  if (!raw || typeof raw !== "object") return { ...DEFAULT_NETWORK_PROXY_CONFIG, savedProxies: [] }
  const obj = raw as Record<string, unknown>
  const modeRaw = String(obj.mode || "auto").toLowerCase()
  const mode: GlobalProxyMode = modeRaw === "off" || modeRaw === "direct" ? "off" : modeRaw === "custom" ? "custom" : "auto"
  const normScope = (v: unknown): ScopeProxyMode => {
    const s = String(v || "inherit").toLowerCase()
    if (s === "direct" || s === "off") return "direct"
    if (s === "custom") return "custom"
    return "inherit"
  }
  const savedProxies: SavedProxyEntry[] = Array.isArray(obj.savedProxies)
    ? obj.savedProxies
        .filter((item): item is Record<string, unknown> => Boolean(item && typeof item === "object"))
        .map((item, idx) => ({
          id: String(item.id || `proxy-${idx + 1}`).trim(),
          name: String(item.name || item.url || `Proxy ${idx + 1}`).trim(),
          url: String(item.url || "").trim(),
        }))
        .filter((e) => Boolean(e.url))
    : []
  return {
    mode,
    customProxyId: String(obj.customProxyId || "").trim(),
    customProxyUrl: String(obj.customProxyUrl || "").trim(),
    pluginDownloadMode: normScope(obj.pluginDownloadMode),
    pluginDownloadProxyId: String(obj.pluginDownloadProxyId || "").trim(),
    appUpdateMode: normScope(obj.appUpdateMode),
    appUpdateProxyId: String(obj.appUpdateProxyId || "").trim(),
    noProxy: typeof obj.noProxy === "string" ? obj.noProxy : DEFAULT_NETWORK_PROXY_CONFIG.noProxy,
    savedProxies,
  }
}

export async function fetchNetworkProxyStatus(
  baseUrl: string,
  authToken?: string,
): Promise<NetworkProxyStatusSnapshot> {
  const root = baseUrl.replace(/\/+$/, "")
  const headers: Record<string, string> = {}
  if (authToken) headers.Authorization = `Bearer ${authToken}`
  const res = await fetch(`${root}/network/proxy/status`, { headers, cache: "no-store" })
  if (!res.ok) throw new Error(`HTTP ${res.status}`)
  const text = await res.text()
  let parsed: unknown
  try {
    parsed = JSON.parse(text)
  } catch {
    throw new Error("Invalid proxy status response (expected JSON)")
  }
  if (
    !parsed ||
    typeof parsed !== "object" ||
    (!("detectedSource" in parsed) && !("systemProxyActive" in parsed) && !("detectedSystemProxy" in parsed))
  ) {
    throw new Error("Unexpected proxy status payload")
  }
  return parsed as NetworkProxyStatusSnapshot
}

export async function testNetworkProxy(
  baseUrl: string,
  payload: { mode?: string; proxyUrl?: string; targetUrl?: string },
  authToken?: string,
): Promise<NetworkProxyTestResult> {
  const root = baseUrl.replace(/\/+$/, "")
  const headers: Record<string, string> = { "Content-Type": "application/json" }
  if (authToken) headers.Authorization = `Bearer ${authToken}`
  const res = await fetch(`${root}/network/proxy/test`, {
    method: "POST",
    headers,
    body: JSON.stringify(payload),
  })
  if (!res.ok) throw new Error(`HTTP ${res.status}`)
  return (await res.json()) as NetworkProxyTestResult
}

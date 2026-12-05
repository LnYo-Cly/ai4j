/**
 * Dedicated client for the local ai4j-cli Daemon EasyTier Mesh routes:
 *   GET  /api/mesh/status (or /mesh/status on direct daemon baseUrl)
 *   POST /api/mesh/toggle (or /mesh/toggle)
 *
 * Pure transport module (never imports UI components or App.tsx).
 */

export type EasyTierState =
  | "UNAVAILABLE"
  | "STOPPED"
  | "STARTING"
  | "CONNECTED"
  | "DEGRADED"
  | "ERROR"

export interface EasyTierPeerInfo {
  peerId?: string | null
  hostname?: string | null
  ipv4?: string | null
  cost?: string | null
  latencyMs?: number | null
  lossRate?: number | null
  rxBytes?: number | null
  txBytes?: number | null
  tunnelProto?: string | null
  natType?: string | null
  version?: string | null
  local?: boolean
}

export interface EasyTierMeshConfigSummary {
  coreBinaryPath?: string | null
  cliBinaryPath?: string | null
  networkName?: string | null
  networkSecretEnvRef?: string | null
  secretConfigured?: boolean
  peers?: string[]
  virtualIpv4?: string | null
  hostname?: string | null
  rpcPortal?: string | null
  extraArgs?: string[]
  healthProbeTimeoutMs?: number
  restartBackoffInitialMs?: number
  restartBackoffMaxMs?: number
  maxRestartAttempts?: number
  stopTimeoutMs?: number
}

export interface EasyTierMeshStatus {
  ok?: boolean
  state: EasyTierState
  installed: boolean
  enabled: boolean
  healthy: boolean
  coreBinaryPath?: string | null
  cliBinaryPath?: string | null
  version?: string | null
  networkName?: string | null
  networkSecretEnvRef?: string | null
  secretConfigured?: boolean
  virtualIpv4?: string | null
  hostname?: string | null
  pid?: number | null
  startedAtEpochMs?: number | null
  lastCheckedAtEpochMs?: number
  restartCount?: number
  configuredPeers?: string[]
  peers: EasyTierPeerInfo[]
  message?: string | null
  installGuidance?: string | null
  config?: EasyTierMeshConfigSummary
  error?: string
}

export interface EasyTierMeshTogglePayload {
  enabled: boolean
  networkName?: string
  networkSecretEnvRef?: string
  peers?: string[]
  virtualIpv4?: string
  hostname?: string
  rpcPortal?: string
  coreBinaryPath?: string
  cliBinaryPath?: string
}

export interface MeshHttpTransport {
  request<T>(method: string, path: string, body?: unknown): Promise<T>
}

interface WindowBootstrapShape {
  baseUrl?: string
  token?: string
}

function readDefaultBaseAndToken(): { baseUrl: string; token: string } {
  if (typeof window === "undefined") {
    return { baseUrl: "/api", token: "" }
  }
  const boot = (window as unknown as { __AI4J_BOOTSTRAP__?: WindowBootstrapShape }).__AI4J_BOOTSTRAP__
  let storedToken = ""
  try {
    storedToken = (window.localStorage.getItem("ai4j_studio_device_token") || "").trim()
  } catch {
    storedToken = ""
  }
  const baseUrl = (boot?.baseUrl || "/api").replace(/\/+$/, "")
  const token = (storedToken || boot?.token || "").trim()
  return { baseUrl, token }
}

export function createDefaultMeshTransport(
  options?: { baseUrl?: string; token?: string; fetchImpl?: typeof fetch },
): MeshHttpTransport {
  const defaults = readDefaultBaseAndToken()
  const baseUrl = (options?.baseUrl ?? defaults.baseUrl).replace(/\/+$/, "")
  const token = (options?.token ?? defaults.token).trim()
  const fetchFn = options?.fetchImpl ?? fetch

  return {
    async request<T>(method: string, path: string, body?: unknown): Promise<T> {
      const headers: Record<string, string> = { "Content-Type": "application/json" }
      if (token) {
        headers.Authorization = `Bearer ${token}`
      }
      const res = await fetchFn(`${baseUrl}${path}`, {
        method,
        headers,
        body: body !== undefined ? JSON.stringify(body) : undefined,
      })
      const text = await res.text()
      let parsed: Record<string, unknown> = {}
      if (text) {
        try {
          parsed = JSON.parse(text) as Record<string, unknown>
        } catch {
          parsed = { error: text }
        }
      }
      if (!res.ok) {
        const msg =
          typeof parsed.error === "string" && parsed.error.trim()
            ? parsed.error
            : `Mesh API HTTP ${res.status}`
        throw new Error(msg)
      }
      return parsed as T
    },
  }
}

export function normalizeMeshStatus(raw: Partial<EasyTierMeshStatus> | null | undefined): EasyTierMeshStatus {
  const state = (raw?.state || "UNAVAILABLE") as EasyTierState
  return {
    ok: raw?.ok ?? true,
    state,
    installed: Boolean(raw?.installed),
    enabled: Boolean(raw?.enabled),
    healthy: Boolean(raw?.healthy),
    coreBinaryPath: raw?.coreBinaryPath ?? null,
    cliBinaryPath: raw?.cliBinaryPath ?? null,
    version: raw?.version ?? null,
    networkName: raw?.networkName ?? raw?.config?.networkName ?? "ai4j-mesh",
    networkSecretEnvRef: raw?.networkSecretEnvRef ?? raw?.config?.networkSecretEnvRef ?? "AI4J_EASYTIER_SECRET",
    secretConfigured: Boolean(raw?.secretConfigured ?? raw?.config?.secretConfigured),
    virtualIpv4: raw?.virtualIpv4 ?? raw?.config?.virtualIpv4 ?? null,
    hostname: raw?.hostname ?? raw?.config?.hostname ?? null,
    pid: typeof raw?.pid === "number" ? raw.pid : null,
    startedAtEpochMs: typeof raw?.startedAtEpochMs === "number" ? raw.startedAtEpochMs : null,
    lastCheckedAtEpochMs: typeof raw?.lastCheckedAtEpochMs === "number" ? raw.lastCheckedAtEpochMs : Date.now(),
    restartCount: typeof raw?.restartCount === "number" ? raw.restartCount : 0,
    configuredPeers: Array.isArray(raw?.configuredPeers)
      ? raw.configuredPeers
      : Array.isArray(raw?.config?.peers)
        ? raw.config.peers
        : [],
    peers: Array.isArray(raw?.peers) ? raw.peers : [],
    message: raw?.message ?? null,
    installGuidance: raw?.installGuidance ?? null,
    config: raw?.config,
  }
}

export async function fetchMeshStatus(transport: MeshHttpTransport): Promise<EasyTierMeshStatus> {
  const raw = await transport.request<EasyTierMeshStatus>("GET", "/mesh/status")
  return normalizeMeshStatus(raw)
}

export async function toggleMesh(
  transport: MeshHttpTransport,
  payload: EasyTierMeshTogglePayload,
): Promise<EasyTierMeshStatus> {
  const raw = await transport.request<EasyTierMeshStatus>("POST", "/mesh/toggle", payload)
  return normalizeMeshStatus(raw)
}

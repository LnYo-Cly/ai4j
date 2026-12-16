import { createJsonTransport, type HttpTransport } from "../api/http"

export type EasyTierState = "UNAVAILABLE" | "STOPPED" | "STARTING" | "CONNECTED" | "DEGRADED" | "ERROR"
export type MeshHttpTransport = HttpTransport

export interface EasyTierPeerInfo {
  peerId?: string | null; hostname?: string | null; ipv4?: string | null; cost?: string | null
  latencyMs?: number | null; lossRate?: number | null; rxBytes?: number | null; txBytes?: number | null
  tunnelProto?: string | null; natType?: string | null; version?: string | null; local?: boolean
}

export interface EasyTierMeshConfigSummary {
  coreBinaryPath?: string | null; cliBinaryPath?: string | null
  networkName?: string | null; networkSecretEnvRef?: string | null; secretConfigured?: boolean
  peers?: string[]; virtualIpv4?: string | null; hostname?: string | null; rpcPortal?: string | null
  extraArgs?: string[]; healthProbeTimeoutMs?: number
  restartBackoffInitialMs?: number; restartBackoffMaxMs?: number; maxRestartAttempts?: number; stopTimeoutMs?: number
}

export interface EasyTierMeshStatus {
  ok?: boolean; state: EasyTierState; installed: boolean; enabled: boolean; healthy: boolean
  coreBinaryPath?: string | null; cliBinaryPath?: string | null; version?: string | null
  networkName?: string | null; networkSecretEnvRef?: string | null; secretConfigured?: boolean
  virtualIpv4?: string | null; hostname?: string | null; pid?: number | null
  startedAtEpochMs?: number | null; lastCheckedAtEpochMs?: number; restartCount?: number
  configuredPeers?: string[]; peers: EasyTierPeerInfo[]
  message?: string | null; installGuidance?: string | null; config?: EasyTierMeshConfigSummary; error?: string
}

export interface EasyTierMeshTogglePayload {
  enabled: boolean; networkName?: string; networkSecretEnvRef?: string; peers?: string[]
  virtualIpv4?: string; hostname?: string; rpcPortal?: string; coreBinaryPath?: string; cliBinaryPath?: string
}

export function createDefaultMeshTransport(
  options?: { baseUrl?: string; token?: string; fetchImpl?: typeof fetch },
): MeshHttpTransport {
  return createJsonTransport({ ...options, errorPrefix: "Mesh API " })
}

export function normalizeMeshStatus(raw: Partial<EasyTierMeshStatus> | null | undefined): EasyTierMeshStatus {
  return {
    ok: raw?.ok ?? true,
    state: (raw?.state || "UNAVAILABLE") as EasyTierState,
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
      : Array.isArray(raw?.config?.peers) ? raw.config.peers : [],
    peers: Array.isArray(raw?.peers) ? raw.peers : [],
    message: raw?.message ?? null,
    installGuidance: raw?.installGuidance ?? null,
    config: raw?.config,
  }
}

export interface EasyTierMeshInstallPayload {
  downloadUrl?: string
  mirrorPrefix?: string
}

export const fetchMeshStatus = (transport: MeshHttpTransport): Promise<EasyTierMeshStatus> =>
  transport.request<EasyTierMeshStatus>("GET", "/mesh/status").then(normalizeMeshStatus)

export const toggleMesh = (transport: MeshHttpTransport, payload: EasyTierMeshTogglePayload): Promise<EasyTierMeshStatus> =>
  transport.request<EasyTierMeshStatus>("POST", "/mesh/toggle", payload).then(normalizeMeshStatus)

export const installMesh = (
  transport: MeshHttpTransport,
  payload: EasyTierMeshInstallPayload = {},
): Promise<EasyTierMeshStatus & { installedVersion?: string; installDir?: string }> =>
  transport
    .request<EasyTierMeshStatus & { installedVersion?: string; installDir?: string }>("POST", "/mesh/install", payload)
    .then((raw) => ({
      ...normalizeMeshStatus(raw),
      installedVersion: raw?.installedVersion,
      installDir: raw?.installDir,
    }))

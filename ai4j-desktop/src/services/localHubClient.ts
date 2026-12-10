import { createJsonTransport, type HttpTransport } from "../api/http"

export type LocalHubState = "UNAVAILABLE" | "STOPPED" | "STARTING" | "RUNNING" | "DEGRADED" | "ERROR"
export type LocalHubHttpTransport = HttpTransport

export interface LocalHubStatus {
  ok?: boolean; state: LocalHubState; installed: boolean; running: boolean; healthy: boolean
  jarPath?: string | null; port: number; dataDir?: string | null; noUi: boolean
  pid?: number | null; hubUrl: string; lanUrl?: string | null; readinessEndpoint?: string | null
  logFile?: string | null; startedAtEpochMs?: number | null; lastCheckedAtEpochMs?: number
  localEdgeRegistered?: boolean; localEdgeNodeId?: string | null
  localEdgeCommand?: string | null; peerJoinCommand?: string | null
  message?: string | null; installGuidance?: string | null; error?: string
}

export interface LocalHubStartPayload {
  port?: number; dataDir?: string; noUi?: boolean; jarPath?: string; autoRegisterLocalEdge?: boolean
}

export function createDefaultLocalHubTransport(
  options?: { baseUrl?: string; token?: string; fetchImpl?: typeof fetch },
): LocalHubHttpTransport {
  return createJsonTransport({ ...options, errorPrefix: "Local Hub API " })
}

export function normalizeLocalHubStatus(raw: Partial<LocalHubStatus> | null | undefined): LocalHubStatus {
  const port = typeof raw?.port === "number" && raw.port > 0 ? raw.port : 8080
  return {
    ok: raw?.ok ?? true,
    state: (raw?.state || "UNAVAILABLE") as LocalHubState,
    installed: Boolean(raw?.installed),
    running: Boolean(raw?.running),
    healthy: Boolean(raw?.healthy),
    jarPath: raw?.jarPath ?? null,
    port,
    dataDir: raw?.dataDir ?? null,
    noUi: Boolean(raw?.noUi),
    pid: typeof raw?.pid === "number" ? raw.pid : null,
    hubUrl: raw?.hubUrl || `http://127.0.0.1:${port}`,
    lanUrl: raw?.lanUrl ?? null,
    readinessEndpoint: raw?.readinessEndpoint ?? null,
    logFile: raw?.logFile ?? null,
    startedAtEpochMs: typeof raw?.startedAtEpochMs === "number" ? raw.startedAtEpochMs : null,
    lastCheckedAtEpochMs: typeof raw?.lastCheckedAtEpochMs === "number" ? raw.lastCheckedAtEpochMs : Date.now(),
    localEdgeRegistered: Boolean(raw?.localEdgeRegistered),
    localEdgeNodeId: raw?.localEdgeNodeId ?? null,
    localEdgeCommand: raw?.localEdgeCommand ?? null,
    peerJoinCommand: raw?.peerJoinCommand ?? null,
    message: raw?.message ?? null,
    installGuidance: raw?.installGuidance ?? null,
  }
}

export const fetchLocalHubStatus = (transport: LocalHubHttpTransport): Promise<LocalHubStatus> =>
  transport.request<LocalHubStatus>("GET", "/hub/status").then(normalizeLocalHubStatus)

export const startLocalHub = (transport: LocalHubHttpTransport, payload: LocalHubStartPayload = {}): Promise<LocalHubStatus> =>
  transport.request<LocalHubStatus>("POST", "/hub/start", payload).then(normalizeLocalHubStatus)

export const stopLocalHub = (transport: LocalHubHttpTransport): Promise<LocalHubStatus> =>
  transport.request<LocalHubStatus>("POST", "/hub/stop", {}).then(normalizeLocalHubStatus)

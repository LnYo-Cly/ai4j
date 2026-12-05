/**
 * Dedicated client for Scenario 2 local ai4j-harness-hub managed launcher routes
 * exposed by the local ai4j-cli HTTP daemon:
 *   GET  /api/hub/status (or /hub/status on direct daemon baseUrl)
 *   POST /api/hub/start
 *   POST /api/hub/stop
 *
 * Pure transport module (never imports UI components or App.tsx).
 */

export type LocalHubState =
  | "UNAVAILABLE"
  | "STOPPED"
  | "STARTING"
  | "RUNNING"
  | "DEGRADED"
  | "ERROR"

export interface LocalHubStatus {
  ok?: boolean
  state: LocalHubState
  installed: boolean
  running: boolean
  healthy: boolean
  jarPath?: string | null
  port: number
  dataDir?: string | null
  noUi: boolean
  pid?: number | null
  hubUrl: string
  lanUrl?: string | null
  readinessEndpoint?: string | null
  logFile?: string | null
  startedAtEpochMs?: number | null
  lastCheckedAtEpochMs?: number
  localEdgeRegistered?: boolean
  localEdgeNodeId?: string | null
  localEdgeCommand?: string | null
  peerJoinCommand?: string | null
  message?: string | null
  installGuidance?: string | null
  error?: string
}

export interface LocalHubStartPayload {
  port?: number
  dataDir?: string
  noUi?: boolean
  jarPath?: string
  autoRegisterLocalEdge?: boolean
}

export interface LocalHubHttpTransport {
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

export function createDefaultLocalHubTransport(
  options?: { baseUrl?: string; token?: string; fetchImpl?: typeof fetch },
): LocalHubHttpTransport {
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
            : `Local Hub API HTTP ${res.status}`
        throw new Error(msg)
      }
      return parsed as T
    },
  }
}

export function normalizeLocalHubStatus(
  raw: Partial<LocalHubStatus> | null | undefined,
): LocalHubStatus {
  const port = typeof raw?.port === "number" && raw.port > 0 ? raw.port : 8080
  const state = (raw?.state || "UNAVAILABLE") as LocalHubState
  return {
    ok: raw?.ok ?? true,
    state,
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
    lastCheckedAtEpochMs:
      typeof raw?.lastCheckedAtEpochMs === "number" ? raw.lastCheckedAtEpochMs : Date.now(),
    localEdgeRegistered: Boolean(raw?.localEdgeRegistered),
    localEdgeNodeId: raw?.localEdgeNodeId ?? null,
    localEdgeCommand: raw?.localEdgeCommand ?? null,
    peerJoinCommand: raw?.peerJoinCommand ?? null,
    message: raw?.message ?? null,
    installGuidance: raw?.installGuidance ?? null,
  }
}

export async function fetchLocalHubStatus(
  transport: LocalHubHttpTransport,
): Promise<LocalHubStatus> {
  const raw = await transport.request<LocalHubStatus>("GET", "/hub/status")
  return normalizeLocalHubStatus(raw)
}

export async function startLocalHub(
  transport: LocalHubHttpTransport,
  payload: LocalHubStartPayload = {},
): Promise<LocalHubStatus> {
  const raw = await transport.request<LocalHubStatus>("POST", "/hub/start", payload)
  return normalizeLocalHubStatus(raw)
}

export async function stopLocalHub(
  transport: LocalHubHttpTransport,
): Promise<LocalHubStatus> {
  const raw = await transport.request<LocalHubStatus>("POST", "/hub/stop", {})
  return normalizeLocalHubStatus(raw)
}

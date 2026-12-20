import { HttpStatusError, enc, normalizeBaseUrl, requestJson } from "./http"
import { appendWorkspaceQuery, applyWorkspaceHeaders } from "./workspaceTransport"

/**
 * Same-origin client for the controlled `da session` routes exposed by `ai4j-cli`
 * (`/harness/da-sessions`). The preview-bridge Bearer token never leaves the daemon process, so
 * this module only ever sees sanitized payloads.
 */

/** Minimal transport surface satisfied by `DesktopDaemonClient`; keeps this module UI-free. */
export interface DaSessionTransportClient {
  getTarget(): { baseUrl: string; isLocal: boolean }
  getWorkspace(): string | null
  getAuthToken(): string
}

export interface DaSessionSummary {
  session_id: string
  url?: string | null
  title?: string | null
  paused_for_human?: boolean
  bridge_attached?: boolean
  bridge_ready?: boolean
  managed?: boolean
  preview_available?: boolean
  privacy_mode?: boolean
  suppress_recording?: boolean
  backend?: string | null
}

export interface DaSessionListResponse {
  ok?: boolean
  workspace?: string
  backend?: string
  sessions?: DaSessionSummary[]
}

export interface DaSessionStatus extends DaSessionSummary {
  ok?: boolean
  known?: boolean
  status?: Record<string, unknown> | null
  status_error?: string | null
}

export interface DaSessionPreviewResponse {
  ok?: boolean
  session_id?: string
  available?: boolean
  frame_available?: boolean
  meta_available?: boolean
  meta?: Record<string, unknown> | null
}

export interface DaSessionFrameResponse {
  ok?: boolean
  session_id?: string
  content_type?: string
  png_base64?: string
  meta?: Record<string, unknown> | null
}

export interface DaSessionInputResponse {
  ok?: boolean
  session_id?: string
  forwarded?: boolean
  paused_for_human?: boolean
}

export interface DaSessionExportResponse {
  ok?: boolean
  session_id?: string
  path?: string
  exported?: boolean
  bytes?: number
  tokens_used?: number
}

export interface DaSessionErrorInfo {
  status: number
  errorCode: string
  message: string
}

export interface DaSessionInputEvent {
  type: string
  [key: string]: unknown
}

export interface DaSessionPrivacyOptions {
  privacyMode?: boolean
  suppressRecording?: boolean
}

const PREFIX = "/harness/da-sessions"

function privacyBody(opts?: DaSessionPrivacyOptions): Record<string, unknown> {
  const body: Record<string, unknown> = {}
  if (typeof opts?.privacyMode === "boolean") body.privacy_mode = opts.privacyMode
  if (typeof opts?.suppressRecording === "boolean") body.suppress_recording = opts.suppressRecording
  return body
}

export class DaSessionApiClient {
  private readonly fetchImpl: typeof fetch

  constructor(private readonly transport: DaSessionTransportClient, fetchImpl?: typeof fetch) {
    this.fetchImpl = fetchImpl ?? ((input, init) => fetch(input, init))
  }

  private send<T>(method: "GET" | "POST", path: string, body?: unknown, signal?: AbortSignal): Promise<T> {
    const base = normalizeBaseUrl(this.transport.getTarget().baseUrl)
    const workspace = this.transport.getWorkspace()
    const url = appendWorkspaceQuery(`${base}${PREFIX}${path}`, workspace)
    const headers: Record<string, string> = {}
    if (body !== undefined) headers["Content-Type"] = "application/json"
    const token = this.transport.getAuthToken().trim()
    if (token) headers.Authorization = `Bearer ${token}`
    return requestJson<T>(url, {
      method,
      headers: applyWorkspaceHeaders(headers, workspace),
      body,
      signal,
      fetchImpl: this.fetchImpl,
      strictJson: true,
    })
  }

  list = (signal?: AbortSignal): Promise<DaSessionListResponse> => this.send("GET", "", undefined, signal)

  status = (sessionId: string, signal?: AbortSignal): Promise<DaSessionStatus> =>
    this.send("GET", `/${enc(sessionId)}/status`, undefined, signal)

  preview = (sessionId: string, signal?: AbortSignal): Promise<DaSessionPreviewResponse> =>
    this.send("GET", `/${enc(sessionId)}/preview`, undefined, signal)

  frame = (sessionId: string, signal?: AbortSignal): Promise<DaSessionFrameResponse> =>
    this.send("GET", `/${enc(sessionId)}/frame`, undefined, signal)

  startBridge = (sessionId: string, opts?: DaSessionPrivacyOptions): Promise<DaSessionStatus> =>
    this.send("POST", `/${enc(sessionId)}/bridge/start`, privacyBody(opts))

  stopBridge = (sessionId: string): Promise<{ ok?: boolean; stopped?: boolean }> =>
    this.send("POST", `/${enc(sessionId)}/bridge/stop`, {})

  pause = (sessionId: string, opts?: DaSessionPrivacyOptions): Promise<DaSessionStatus> =>
    this.send("POST", `/${enc(sessionId)}/pause`, privacyBody(opts))

  resume = (sessionId: string, opts?: DaSessionPrivacyOptions): Promise<DaSessionStatus> =>
    this.send("POST", `/${enc(sessionId)}/resume`, privacyBody(opts))

  forwardInput = (sessionId: string, event: DaSessionInputEvent): Promise<DaSessionInputResponse> =>
    this.send("POST", `/${enc(sessionId)}/input`, { event })

  exportSession = (sessionId: string, opts: { path?: string; overwrite?: boolean }): Promise<DaSessionExportResponse> => {
    const body: Record<string, unknown> = { overwrite: opts.overwrite === true }
    const path = (opts.path ?? "").trim()
    if (path) body.path = path
    return this.send("POST", `/${enc(sessionId)}/export`, body)
  }
}

export const createDaSessionClient = (transport: DaSessionTransportClient, fetchImpl?: typeof fetch): DaSessionApiClient =>
  new DaSessionApiClient(transport, fetchImpl)

/** Normalizes transport failures into the daemon's `{ status, errorCode, message }` contract. */
export function readDaSessionError(err: unknown): DaSessionErrorInfo {
  const status = err instanceof HttpStatusError ? err.status : 0
  let errorCode = "REQUEST_FAILED"
  let message = err instanceof Error ? err.message : String(err ?? "")
  const raw = err instanceof HttpStatusError ? err.rawBody : ""
  if (raw.trim()) {
    try {
      const parsed = JSON.parse(raw) as { errorCode?: unknown; error?: unknown }
      if (typeof parsed.errorCode === "string" && parsed.errorCode.trim()) errorCode = parsed.errorCode.trim()
      if (typeof parsed.error === "string" && parsed.error.trim()) message = parsed.error.trim()
    } catch {
      // keep the transport message when the body is not JSON
    }
  }
  return { status, errorCode, message: message || `HTTP ${status}` }
}

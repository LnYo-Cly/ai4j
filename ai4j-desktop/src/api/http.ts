export const DEVICE_TOKEN_STORAGE_KEY = "ai4j_studio_device_token"
export type QueryParams = Record<string, string | number | boolean | undefined | null>
export interface HttpTransport { request<T>(method: string, path: string, body?: unknown, options?: { signal?: AbortSignal }): Promise<T> }
export type DaemonAuthMode = "cookie" | "tauri" | "bearer" | "none"
export interface WindowBootstrap { baseUrl?: string; authMode?: DaemonAuthMode; workspace?: string | null }
export interface ParsedSseMessage { id?: string; event: string; data: string }
export interface RequestJsonOptions {
  method?: string; headers?: Record<string, string>; body?: unknown
  signal?: AbortSignal; cache?: RequestCache; credentials?: RequestCredentials; fetchImpl?: typeof fetch
  retryGet?: boolean; strictJson?: boolean; requireObject?: boolean; requireJsonContentType?: boolean; errorPrefix?: string
  onHttpError?: (status: number, parsed: unknown, rawText: string, statusText: string) => Error
}

export const enc = (segment: string): string => encodeURIComponent(segment)
export const normalizeBaseUrl = (url?: string | null, fallback = "/api"): string => (url || fallback).trim().replace(/\/+$/, "")

export function buildQuery(params?: QueryParams): string {
  if (!params) return ""
  const search = new URLSearchParams()
  for (const [k, v] of Object.entries(params)) {
    if (v !== undefined && v !== null && String(v).trim() !== "") search.set(k, String(v).trim())
  }
  const qs = search.toString()
  return qs ? `?${qs}` : ""
}

function isCrossOriginUrl(rawUrl?: string): boolean {
  if (!rawUrl || rawUrl.startsWith("/") || typeof window === "undefined" || !window.location?.origin) return false
  try {
    return new URL(rawUrl, window.location.href).origin !== window.location.origin
  } catch {
    return false
  }
}

export function readWindowBootstrap(): WindowBootstrap {
  const raw = typeof window !== "undefined" ? (window as unknown as { __AI4J_BOOTSTRAP__?: WindowBootstrap }).__AI4J_BOOTSTRAP__ : undefined
  if (!raw || typeof raw !== "object") return {}
  if (!raw.authMode && isCrossOriginUrl(raw.baseUrl)) {
    return { ...raw, authMode: "none" }
  }
  return raw
}
export function readStoredDeviceToken(): string {
  if (typeof window === "undefined") return ""
  try { return (window.localStorage.getItem(DEVICE_TOKEN_STORAGE_KEY) || "").trim() } catch { return "" }
}
export function writeStoredDeviceToken(token: string | null) {
  if (typeof window === "undefined") return
  try {
    const cleaned = (token || "").trim()
    if (cleaned) window.localStorage.setItem(DEVICE_TOKEN_STORAGE_KEY, cleaned)
    else window.localStorage.removeItem(DEVICE_TOKEN_STORAGE_KEY)
  } catch { /* ignore storage errors */ }
}
export function readDefaultDaemonConfig(): { baseUrl: string; token: string; authMode: DaemonAuthMode } {
  const boot = readWindowBootstrap()
  const deviceToken = readStoredDeviceToken().trim()
  const authMode: DaemonAuthMode = deviceToken ? "bearer" : (boot.authMode ?? "cookie")
  return { baseUrl: normalizeBaseUrl(boot.baseUrl, "/api"), token: deviceToken, authMode }
}

export class HttpStatusError extends Error {
  status: number
  rawBody: string
  constructor(status: number, message: string, rawBody = "") {
    super(message)
    this.name = "HttpStatusError"
    this.status = status
    this.rawBody = rawBody
  }
}

export function extractErrorMessage(raw: string, status: number, prefix = ""): string {
  const trimmed = raw.trim()
  if (!trimmed) return `${prefix}HTTP ${status}`
  try {
    const parsed = JSON.parse(trimmed) as { error?: unknown; message?: unknown }
    if (typeof parsed.error === "string" && parsed.error.trim()) return parsed.error.trim()
    if (typeof parsed.message === "string" && parsed.message.trim()) return parsed.message.trim()
  } catch { /* keep raw text */ }
  return trimmed.slice(0, 240)
}

export async function requestJson<T>(url: string, opts: RequestJsonOptions = {}): Promise<T> {
  const method = opts.method ?? "GET"
  const fetchFn = opts.fetchImpl ?? globalThis.fetch
  const maxAttempts = opts.retryGet && method === "GET" ? 3 : 1
  const headers: Record<string, string> = { ...(opts.headers ?? {}) }
  const bodyStr = opts.body !== undefined ? JSON.stringify(opts.body) : undefined
  if (bodyStr !== undefined && !headers["Content-Type"]) headers["Content-Type"] = "application/json"

  let lastError: unknown = null
  for (let attempt = 1; attempt <= maxAttempts; attempt++) {
    try {
      const res = await fetchFn(url, {
        method, headers, body: bodyStr, signal: opts.signal, cache: opts.cache,
        ...(opts.credentials ? { credentials: opts.credentials } : {}),
      })
      if (attempt < maxAttempts && (res.status === 502 || res.status === 503 || res.status === 504)) {
        await new Promise((r) => setTimeout(r, 300 * attempt))
        continue
      }
      const raw = await res.text()
      let parsed: unknown = opts.onHttpError ? undefined : {}
      let invalidJson = false
      if (raw.trim()) {
        try { parsed = JSON.parse(raw) } catch { invalidJson = true }
      }
      if (!res.ok) {
        if (opts.onHttpError) throw opts.onHttpError(res.status, invalidJson ? raw : parsed, raw, res.statusText || `HTTP ${res.status}`)
        throw new HttpStatusError(res.status, extractErrorMessage(raw, res.status, opts.errorPrefix), raw)
      }
      const ct = res.headers?.get?.("content-type") ?? ""
      if (opts.requireJsonContentType && ct && !ct.toLowerCase().includes("json")) throw new Error(`Unexpected non-JSON response (${ct})`)
      if (invalidJson && opts.strictJson) throw new Error(`HTTP ${res.status}: ${raw.slice(0, 160)}`)
      if (opts.requireObject && (!parsed || typeof parsed !== "object")) throw new Error(`Invalid object payload (HTTP ${res.status})`)
      return (invalidJson ? raw : parsed) as T
    } catch (err) {
      lastError = err
      if (attempt < maxAttempts && err instanceof TypeError) {
        await new Promise((r) => setTimeout(r, 300 * attempt))
        continue
      }
      throw err
    }
  }
  throw lastError instanceof Error ? lastError : new Error("Request failed")
}

export const postJson = <T>(url: string, body?: unknown, opts?: RequestJsonOptions) => requestJson<T>(url, { ...opts, method: "POST", body })
export const putJson = <T>(url: string, body?: unknown, opts?: RequestJsonOptions) => requestJson<T>(url, { ...opts, method: "PUT", body })
export const deleteJson = <T>(url: string, opts?: RequestJsonOptions) => requestJson<T>(url, { ...opts, method: "DELETE" })

export function createJsonTransport(opts?: { baseUrl?: string; token?: string; fetchImpl?: typeof fetch; errorPrefix?: string }): HttpTransport {
  const defaults = readDefaultDaemonConfig()
  const baseUrl = normalizeBaseUrl(opts?.baseUrl ?? defaults.baseUrl, "/api")
  const token = (opts?.token ?? defaults.token).trim()
  const credentials: RequestCredentials | undefined = !token && defaults.authMode === "cookie" ? "include" : undefined
  return {
    request<T>(method: string, path: string, body?: unknown, reqOpts?: { signal?: AbortSignal }): Promise<T> {
      const headers: Record<string, string> = { "Content-Type": "application/json", ...(token ? { Authorization: `Bearer ${token}` } : {}) }
      return requestJson<T>(`${baseUrl}${path}`, { method, headers, body, signal: reqOpts?.signal, credentials, fetchImpl: opts?.fetchImpl, errorPrefix: opts?.errorPrefix })
    },
  }
}

export function drainSseBuffer(raw: string, defaultEvent = "harness.event"): { events: ParsedSseMessage[]; remainder: string } {
  const chunks = raw.replace(/\r\n/g, "\n").split("\n\n")
  const remainder = chunks.pop() ?? ""
  const events: ParsedSseMessage[] = []
  for (const chunk of chunks) {
    if (!chunk.trim()) continue
    let id: string | undefined
    let event = defaultEvent
    const dataLines: string[] = []
    for (const line of chunk.split("\n")) {
      if (!line || line.startsWith(":")) continue
      const idx = line.indexOf(":")
      const field = (idx >= 0 ? line.slice(0, idx) : line).trim()
      const value = idx >= 0 ? line.slice(idx + 1).replace(/^ /, "") : ""
      if (field === "id") id = value
      else if (field === "event") event = value || defaultEvent
      else if (field === "data") dataLines.push(value)
    }
    if (dataLines.length > 0) events.push({ id, event, data: dataLines.join("\n") })
  }
  return { events, remainder }
}

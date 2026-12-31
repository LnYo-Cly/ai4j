/**
 * OpenTUI Harness Center Control Plane HTTP + Tenant-Isolated SSE Client.
 *
 * Supports `/api/auth/methods` discovery, Password / Bearer Token / Local / Device Code & OIDC
 * interactive login, O(Active) cursor pagination, Idempotency-Key mutations, and Last-Event-ID /
 * afterSeq SSE resumption.
 */

import { DEFAULT_CENTER_BASE_PATH, normalizeCenterBasePath } from "./centerProfileStore.js"
import {
  type DeviceCodeStartResult,
  type TuiAuthCapabilityManifest,
  type TuiAuthMethodsDiscovery,
  type TuiAuthPrincipal,
  type TuiAuthSession,
  TuiCenterApiError,
  type TuiCenterAgendaItem,
  type TuiCenterExecution,
  type TuiCenterSseFrame,
  type TuiCenterTask,
  type TuiCenterWork,
  type TuiCursorPage,
  type TuiFleetNode,
  type TuiSseStatus,
  type TuiSupervisoryAgenda,
  drainTuiSseBuffer,
  parseTuiCenterApiError,
} from "./centerTypes.js"

export {
  TuiCenterApiError,
  drainTuiSseBuffer,
  parseTuiCenterApiError,
  type DeviceCodeStartResult,
  type TuiAuthCapabilityManifest,
  type TuiAuthMethodsDiscovery,
  type TuiAuthPrincipal,
  type TuiAuthSession,
  type TuiCenterAgendaItem,
  type TuiCenterExecution,
  type TuiCenterSseFrame,
  type TuiCenterTask,
  type TuiCenterWork,
  type TuiCursorPage,
  type TuiFleetNode,
  type TuiSseStatus,
  type TuiSupervisoryAgenda,
}

export interface TuiCenterClientOptions {
  baseUrl: string
  basePath?: string
  accessToken?: string
  tenantId?: string
  fetchImpl?: typeof fetch
  setTimeoutFn?: (cb: () => void, ms: number) => ReturnType<typeof setTimeout>
  clearTimeoutFn?: (id: ReturnType<typeof setTimeout>) => void
}

export class TuiCenterClient {
  private readonly origin: string
  private readonly basePath: string
  private accessToken: string
  private tenantId: string
  private readonly fetchFn: typeof fetch
  private readonly setTimeoutFn: (cb: () => void, ms: number) => ReturnType<typeof setTimeout>
  private readonly clearTimeoutFn: (id: ReturnType<typeof setTimeout>) => void

  constructor(options: TuiCenterClientOptions) {
    this.basePath = normalizeCenterBasePath(options.basePath || DEFAULT_CENTER_BASE_PATH)
    const trimmed = options.baseUrl.trim().replace(/\/+$/, "")
    this.origin = trimmed.endsWith(this.basePath)
      ? trimmed.slice(0, trimmed.length - this.basePath.length).replace(/\/+$/, "")
      : trimmed
    this.accessToken = (options.accessToken || "").trim()
    this.tenantId = (options.tenantId || "").trim()
    this.fetchFn = options.fetchImpl ?? globalThis.fetch.bind(globalThis)
    this.setTimeoutFn = options.setTimeoutFn ?? ((cb, ms) => setTimeout(cb, ms))
    this.clearTimeoutFn = options.clearTimeoutFn ?? ((id) => clearTimeout(id))
  }

  get apiBaseUrl(): string {
    return `${this.origin}${this.basePath}`
  }

  get token(): string {
    return this.accessToken
  }

  get currentTenantId(): string {
    return this.tenantId
  }

  get fetchImpl(): typeof fetch {
    return this.fetchFn
  }

  setSession(accessToken: string, tenantId?: string) {
    this.accessToken = accessToken.trim()
    if (tenantId) this.tenantId = tenantId.trim()
  }

  // ---- Auth Discovery & Login (Password / Token / Local / Device Code / OIDC) ----

  async discoverAuthMethods(): Promise<TuiAuthMethodsDiscovery> {
    try {
      return await this.requestAbsolute<TuiAuthMethodsDiscovery>(
        "GET",
        `${this.origin}/api/auth/methods`,
        undefined,
        { skipAuth: true },
      )
    } catch (err) {
      if (err instanceof TuiCenterApiError && err.status === 404) {
        return this.request<TuiAuthMethodsDiscovery>("GET", "/auth/methods", undefined, {
          skipAuth: true,
        })
      }
      throw err
    }
  }

  async login(payload: {
    providerId?: string
    type?: string
    tenantId?: string
    username?: string
    password?: string
    token?: string
    deviceId?: string
  }): Promise<TuiAuthSession> {
    const session = await this.request<TuiAuthSession>("POST", "/auth/login", payload, {
      skipAuth: true,
    })
    if (session.accessToken) this.accessToken = session.accessToken
    if (session.principal?.tenantId) this.tenantId = session.principal.tenantId
    return session
  }

  async startDeviceOrOidcLogin(manifest: TuiAuthCapabilityManifest): Promise<DeviceCodeStartResult> {
    const meta = manifest.metadata || {}
    const deviceEndpoint =
      typeof meta.deviceAuthorizationEndpoint === "string"
        ? meta.deviceAuthorizationEndpoint
        : undefined
    const tokenEndpoint = typeof meta.tokenEndpoint === "string" ? meta.tokenEndpoint : undefined
    const clientId = typeof meta.clientId === "string" ? meta.clientId : "ai4j-tui"

    if (deviceEndpoint) {
      const form = new URLSearchParams({ client_id: clientId, scope: "openid profile email" })
      const res = await this.fetchFn(deviceEndpoint, {
        method: "POST",
        headers: {
          "Content-Type": "application/x-www-form-urlencoded",
          Accept: "application/json",
        },
        body: form.toString(),
      })
      const body = (await res.json()) as Record<string, unknown>
      if (!res.ok) {
        throw parseTuiCenterApiError(res.status, body, "Device authorization failed")
      }
      return {
        mode: "device_code",
        providerId: manifest.providerId,
        verificationUri: String(body.verification_uri || manifest.interactiveLoginUrl || ""),
        verificationUriComplete:
          typeof body.verification_uri_complete === "string"
            ? body.verification_uri_complete
            : undefined,
        userCode: typeof body.user_code === "string" ? body.user_code : undefined,
        deviceCode: typeof body.device_code === "string" ? body.device_code : undefined,
        intervalSec: typeof body.interval === "number" ? body.interval : 5,
        expiresInSec: typeof body.expires_in === "number" ? body.expires_in : 600,
        tokenEndpoint,
      }
    }

    return {
      mode: "interactive_url",
      providerId: manifest.providerId,
      verificationUri: manifest.interactiveLoginUrl || `${this.apiBaseUrl}/auth/login`,
    }
  }

  async completeDeviceCodeExchange(
    start: DeviceCodeStartResult,
    opts: { tenantId?: string; clientId?: string } = {},
  ): Promise<TuiAuthSession> {
    if (!start.tokenEndpoint || !start.deviceCode) {
      throw new TuiCenterApiError(400, {
        errorCode: "DEVICE_CODE_UNAVAILABLE",
        message: "Provider did not expose tokenEndpoint/deviceCode; use browser login and submit bearer token.",
      })
    }
    const form = new URLSearchParams({
      grant_type: "urn:ietf:params:oauth:grant-type:device_code",
      device_code: start.deviceCode,
      client_id: opts.clientId || "ai4j-tui",
    })
    const res = await this.fetchFn(start.tokenEndpoint, {
      method: "POST",
      headers: {
        "Content-Type": "application/x-www-form-urlencoded",
        Accept: "application/json",
      },
      body: form.toString(),
    })
    const tokenJson = (await res.json()) as Record<string, unknown>
    if (!res.ok) {
      throw parseTuiCenterApiError(
        res.status,
        tokenJson,
        String(tokenJson.error || "Device token exchange failed"),
      )
    }
    const idOrAccessToken = String(tokenJson.id_token || tokenJson.access_token || "")
    return this.login({
      providerId: start.providerId,
      type: "BEARER_TOKEN",
      tenantId: opts.tenantId || this.tenantId || undefined,
      token: idOrAccessToken,
    })
  }

  me(): Promise<TuiAuthPrincipal> {
    return this.request<TuiAuthPrincipal>("GET", "/auth/me")
  }

  async logout(): Promise<{ loggedOut: boolean }> {
    const res = await this.request<{ loggedOut: boolean }>("POST", "/auth/logout", {})
    this.accessToken = ""
    return res
  }

  // ---- O(Active) Cursor Paginated Reads ----

  listWorks(q: { scope?: string; status?: string; cursor?: string | null; limit?: number } = {}) {
    return this.request<TuiCursorPage<TuiCenterWork>>("GET", `/works${this.qs(q)}`)
  }

  listTasks(q: { scope?: string; status?: string; cursor?: string | null; limit?: number } = {}) {
    return this.request<TuiCursorPage<TuiCenterTask>>("GET", `/tasks${this.qs(q)}`)
  }

  listExecutions(q: { scope?: string; status?: string; cursor?: string | null; limit?: number } = {}) {
    return this.request<TuiCursorPage<TuiCenterExecution>>("GET", `/executions${this.qs(q)}`)
  }

  getAgenda(q: { scope?: string; actorId?: string } = {}) {
    return this.request<TuiSupervisoryAgenda>("GET", `/agenda${this.qs(q)}`)
  }

  listNodes(q: { status?: string } = {}) {
    return this.request<TuiFleetNode[]>("GET", `/nodes${this.qs(q)}`)
  }

  // ---- Governance & Fleet Mutations ----

  createHarnessTask(title: string, scopeKey: string) {
    return this.mutate<{ task: TuiCenterTask }>("POST", "/tasks", { title, goal: title, scopeKey }, "task")
  }

  async startHarnessTask(taskId: string) {
    await this.mutate("POST", `/tasks/${encodeURIComponent(taskId)}/transition`, { targetStatus: "ACTIVE" }, "activate")
    return this.mutate<{ execution: TuiCenterExecution }>("POST", "/executions", { taskId }, "start")
  }

  async submitHarnessTask(taskId: string, executionId: string, location: string, completionClaim: string) {
    let cursor: string | null = null
    for (;;) {
      const page = await this.listExecutions({ cursor, limit: 100 })
      const execution = page.items.find(item => item.executionId === executionId && item.taskId === taskId)
      if (execution) {
        if (execution.status !== "SUCCEEDED") throw new Error(`Execution ${executionId} is ${execution.status}. Wait for the Edge result before submitting.`)
        break
      }
      if (!page.nextCursor) throw new Error("Execution not found for this task")
      cursor = page.nextCursor
    }
    const record = { taskId, executionId, kind: "verification", location, summary: completionClaim }
    const { evidence } = await this.mutate<{ evidence: { evidenceId: string } }>("POST", "/evidence", record, "evidence")
    return this.mutate<{ submission: { submissionId: string; submissionDigest: string } }>(
      "POST", `/tasks/${encodeURIComponent(taskId)}/submit`, { executionId, completionClaim, evidenceIds: [evidence.evidenceId] }, "submit",
    )
  }

  reviewHarnessTask(submissionId: string, rationale: string) {
    return this.mutate("POST", `/submissions/${encodeURIComponent(submissionId)}/reviews`,
      { verdict: "APPROVED", findingsSummary: rationale }, "rev")
  }

  acceptHarnessTask(submissionId: string, submissionDigest: string, checkId: string, status: "PASS" | "FAIL", summary: string) {
    return this.mutate("POST", `/submissions/${encodeURIComponent(submissionId)}/acceptances`,
      { submissionDigest, checkId, status, summary }, "accept")
  }

  consentHarnessTask(submissionId: string, submissionDigest: string) {
    return this.mutate("POST", `/submissions/${encodeURIComponent(submissionId)}/consents`,
      { approved: true, submissionDigest }, "consent")
  }

  completeHarnessTask(taskId: string, submissionId: string) {
    return this.mutate<{ task: TuiCenterTask }>("POST", `/tasks/${encodeURIComponent(taskId)}/complete`, { submissionId }, "cmp")
  }

  async approveAndCompleteSubmission(taskId: string, submissionId: string, submissionDigest?: string) {
    await this.mutate(
      "POST",
      `/submissions/${encodeURIComponent(submissionId)}/reviews`,
      { verdict: "APPROVED" },
      "rev",
    )
    await this.mutate(
      "POST",
      `/submissions/${encodeURIComponent(submissionId)}/consents`,
      { approved: true, submissionDigest },
      "con",
    )
    return this.mutate<{ task: TuiCenterTask }>(
      "POST",
      `/tasks/${encodeURIComponent(taskId)}/complete`,
      { submissionId },
      "cmp",
    )
  }

  requestChangesOnSubmission(submissionId: string, findingsSummary = "Changes requested from OpenTUI") {
    return this.mutate(
      "POST",
      `/submissions/${encodeURIComponent(submissionId)}/reviews`,
      { verdict: "CHANGES_REQUESTED", findingsSummary },
      "rwk",
    )
  }

  steerExecution(
    executionId: string,
    body: { expectedTaskId?: string; expectedVersion?: number; instructions: string },
  ) {
    return this.mutate("POST", `/executions/${encodeURIComponent(executionId)}/steer`, body, "str")
  }

  answerEscalation(escalationId: string, body: { answer: string; selectedOption?: string; rationale?: string }) {
    return this.mutate("POST", `/escalations/${encodeURIComponent(escalationId)}/answer`, body, "esc")
  }

  bindProjectDevice(project: string, nodeId: string, ownerPrincipalId: string) {
    return this.mutate("POST", `/projects/${encodeURIComponent(project)}/devices/${encodeURIComponent(nodeId)}/bind`,
      { ownerPrincipalId }, "bind")
  }

  approveNode(nodeId: string) {
    return this.mutate<{ node: TuiFleetNode; credentialToken?: string }>(
      "POST",
      `/nodes/${encodeURIComponent(nodeId)}/approve`,
      {},
      "apn",
    )
  }

  drainNode(nodeId: string, reason?: string) {
    return this.mutate<{ node: TuiFleetNode }>(
      "POST",
      `/nodes/${encodeURIComponent(nodeId)}/drain`,
      reason ? { reason } : {},
      "drn",
    )
  }

  revokeNode(nodeId: string, reason?: string) {
    return this.mutate<{ node: TuiFleetNode }>(
      "POST",
      `/nodes/${encodeURIComponent(nodeId)}/revoke`,
      reason ? { reason } : {},
      "rvk",
    )
  }

  // ---- Tenant-Isolated SSE Stream with Last-Event-ID / afterSeq ----

  subscribeEvents(opts: {
    afterSeq?: number
    limit?: number
    minReconnectMs?: number
    onEvent: (frame: TuiCenterSseFrame) => void
    onStatus?: (status: TuiSseStatus) => void
    onError?: (err: Error) => void
  }): { close: () => void; getLastSeq: () => number } {
    let closed = false
    let lastSeq = opts.afterSeq && opts.afterSeq > 0 ? opts.afterSeq : 0
    let attempt = 0
    let timer: ReturnType<typeof setTimeout> | null = null
    let abortCtrl: AbortController | null = null
    const seenKeys = new Set<string>()

    const scheduleReconnect = (err?: Error) => {
      if (closed) return
      if (err) opts.onError?.(err)
      opts.onStatus?.("reconnecting")
      const delay = Math.min(
        15_000,
        Math.round((opts.minReconnectMs ?? 500) * Math.pow(1.8, Math.min(attempt, 8))),
      )
      attempt += 1
      timer = this.setTimeoutFn(() => {
        timer = null
        if (!closed) void connect()
      }, delay)
    }

    const connect = async () => {
      if (closed) return
      opts.onStatus?.(attempt === 0 ? "connecting" : "reconnecting")
      const controller = new AbortController()
      abortCtrl = controller
      const url = `${this.apiBaseUrl}/events/stream${this.qs({
        afterSeq: lastSeq > 0 ? lastSeq : opts.afterSeq,
        limit: opts.limit,
        tenantId: this.tenantId || undefined,
      })}`
      const headers: Record<string, string> = { Accept: "text/event-stream" }
      if (this.accessToken) headers.Authorization = `Bearer ${this.accessToken}`
      if (this.tenantId) headers["X-Ai4j-Tenant-Id"] = this.tenantId
      if (lastSeq > 0) headers["Last-Event-ID"] = String(lastSeq)

      try {
        const res = await this.fetchFn(url, { method: "GET", headers, signal: controller.signal })
        if (!res.ok) {
          const text = await res.text().catch(() => "")
          let parsed: unknown = text
          try {
            parsed = text ? JSON.parse(text) : text
          } catch {
            // plain error
          }
          throw parseTuiCenterApiError(res.status, parsed, res.statusText)
        }
        attempt = 0
        opts.onStatus?.("connected")
        if (!res.body) {
          scheduleReconnect()
          return
        }
        const reader = res.body.getReader()
        const decoder = new TextDecoder()
        let buffer = ""
        while (!closed) {
          const { done, value } = await reader.read()
          if (done) break
          buffer += decoder.decode(value, { stream: true })
          const drained = drainTuiSseBuffer(buffer)
          buffer = drained.remainder
          for (const ev of drained.events) {
            try {
              const parsed = JSON.parse(ev.data) as Partial<TuiCenterSseFrame>
              const seq =
                typeof parsed.seq === "number" && parsed.seq > 0
                  ? parsed.seq
                  : ev.id && /^\d+$/.test(ev.id)
                    ? Number(ev.id)
                    : 0
              const frameTenant = typeof parsed.tenantId === "string" ? parsed.tenantId : this.tenantId
              if (this.tenantId && frameTenant && frameTenant.toLowerCase() !== this.tenantId.toLowerCase()) {
                continue
              }
              const dedupKey = seq > 0 ? `s:${seq}` : `i:${parsed.eventId || ev.id || ev.data}`
              if (ev.event !== "connected" && seenKeys.has(dedupKey)) continue
              if (seq > 0 && seq <= lastSeq) continue
              seenKeys.add(dedupKey)
              if (seq > lastSeq) lastSeq = seq
              opts.onEvent({
                tenantId: frameTenant,
                seq,
                eventId: typeof parsed.eventId === "string" ? parsed.eventId : ev.id || `seq-${seq}`,
                entityType: parsed.entityType ?? null,
                entityId: parsed.entityId ?? null,
                eventType: typeof parsed.eventType === "string" ? parsed.eventType : ev.event,
                entityVersion: parsed.entityVersion,
                writerEpoch: parsed.writerEpoch,
                timestampEpochMs: parsed.timestampEpochMs ?? Date.now(),
                payload:
                  parsed.payload && typeof parsed.payload === "object"
                    ? (parsed.payload as Record<string, unknown>)
                    : {},
              })
            } catch {
              // ignore non-JSON frame
            }
          }
        }
        if (!closed) scheduleReconnect()
      } catch (err) {
        if (closed || controller.signal.aborted) return
        scheduleReconnect(err instanceof Error ? err : new Error(String(err)))
      }
    }

    void connect()
    return {
      close: () => {
        closed = true
        if (timer !== null) this.clearTimeoutFn(timer)
        abortCtrl?.abort()
        opts.onStatus?.("disconnected")
      },
      getLastSeq: () => lastSeq,
    }
  }

  // ---- Internal Transport ----

  private qs(params: Record<string, string | number | null | undefined>): string {
    const sp = new URLSearchParams()
    for (const [k, v] of Object.entries(params)) {
      if (v !== undefined && v !== null && String(v).trim() !== "") sp.set(k, String(v).trim())
    }
    const str = sp.toString()
    return str ? `?${str}` : ""
  }

  private mutate<T>(method: string, path: string, body: unknown, prefix: string): Promise<T> {
    const key = `tui_${prefix}_${Date.now()}_${Math.random().toString(36).slice(2, 10)}`
    return this.request<T>(method, path, body, { idempotencyKey: key })
  }

  private request<T>(
    method: string,
    path: string,
    body?: unknown,
    opts?: { skipAuth?: boolean; idempotencyKey?: string },
  ): Promise<T> {
    return this.requestAbsolute<T>(method, `${this.apiBaseUrl}${path}`, body, opts)
  }

  private async requestAbsolute<T>(
    method: string,
    url: string,
    body?: unknown,
    opts?: { skipAuth?: boolean; idempotencyKey?: string },
  ): Promise<T> {
    const headers: Record<string, string> = { Accept: "application/json" }
    if (!opts?.skipAuth && this.accessToken) headers.Authorization = `Bearer ${this.accessToken}`
    if (this.tenantId) headers["X-Ai4j-Tenant-Id"] = this.tenantId
    if (opts?.idempotencyKey) headers["Idempotency-Key"] = opts.idempotencyKey
    let payload: string | undefined
    if (body !== undefined) {
      headers["Content-Type"] = "application/json"
      payload = JSON.stringify(body)
    }
    const res = await this.fetchFn(url, { method, headers, body: payload })
    const raw = await res.text()
    let parsed: unknown
    if (raw) {
      try {
        parsed = JSON.parse(raw)
      } catch {
        parsed = raw
      }
    }
    if (!res.ok) throw parseTuiCenterApiError(res.status, parsed, res.statusText || `HTTP ${res.status}`)
    return parsed as T
  }
}

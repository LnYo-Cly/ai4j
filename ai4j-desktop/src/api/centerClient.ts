/**
 * AI4J Harness Center Control Plane HTTP + Tenant-Isolated SSE Client.
 *
 * Pure API layer: MUST NOT import `@/components/*` or `@/App` and MUST NOT log secrets.
 * Eliminates full `overview` polling in favor of O(Active) cursor pagination and
 * monotonic `Last-Event-ID` / `afterSeq` incremental SSE streaming.
 */

import {
  type CenterSseSubscriptionHandle,
  type CenterSseSubscriptionOptions,
  type EventSourceLike,
  type ParsedSseMessage,
  drainSseBuffer,
  openCenterSseSubscription,
} from "./centerSse"
import {
  type AuthMethodsDiscoveryResponse,
  CenterApiError,
  type CenterAuthPrincipal,
  type CenterAuthSession,
  type CenterBudgetPolicy,
  type CenterDepartmentsResponse,
  type CenterExecutionRecord,
  type CenterFleetNodeRecord,
  type CenterLoginPayload,
  type CenterNodeApproveResponse,
  type CenterNodeInviteResponse,
  type CenterSupervisoryAgenda,
  type CenterTaskRecord,
  type CenterWorkRecord,
  type CursorPage,
  type PublicHarnessBoardResponse,
  parseCenterApiError,
} from "./centerTypes"

export {
  drainSseBuffer,
  type CenterSseSubscriptionHandle,
  type CenterSseSubscriptionOptions,
  type EventSourceLike,
  type ParsedSseMessage,
}

export const DEFAULT_CENTER_BASE_PATH = "/api/harness"

export interface ResolvedCenterEndpoint {
  origin: string
  basePath: string
  apiBaseUrl: string
  isSameOrigin: boolean
}

export interface BrowserLocationLike {
  origin?: string
  protocol?: string
  hostname?: string
}

/**
 * Resolves Center Control Plane origin & basePath for both Tauri Desktop and
 * Center-hosted Web deployments. Empty or `"same-origin"` base URLs automatically
 * bind to `window.location.origin` when served over HTTP(S).
 */
export function resolveCenterBaseUrl(
  profileBaseUrl?: string | null,
  rawBasePath?: string | null,
  loc?: BrowserLocationLike | null,
): ResolvedCenterEndpoint {
  const effectiveLoc =
    loc !== undefined ? loc : typeof window !== "undefined" ? window.location : null
  const locOrigin =
    effectiveLoc &&
    effectiveLoc.origin &&
    effectiveLoc.origin !== "null" &&
    /^https?:/i.test(effectiveLoc.protocol || effectiveLoc.origin)
      ? effectiveLoc.origin.replace(/\/+$/, "")
      : ""

  const basePath = normalizeBasePath(rawBasePath)
  const trimmed = (profileBaseUrl || "").trim().replace(/\/+$/, "")

  if (!trimmed || trimmed.toLowerCase() === "same-origin") {
    return {
      origin: locOrigin,
      basePath,
      apiBaseUrl: `${locOrigin}${basePath}`,
      isSameOrigin: Boolean(locOrigin),
    }
  }

  const origin = trimmed.endsWith(basePath)
    ? trimmed.slice(0, trimmed.length - basePath.length).replace(/\/+$/, "")
    : trimmed
  const isSameOrigin = Boolean(locOrigin && origin.toLowerCase() === locOrigin.toLowerCase())
  return {
    origin,
    basePath,
    apiBaseUrl: `${origin}${basePath}`,
    isSameOrigin,
  }
}

export function normalizeBasePath(raw?: string | null): string {
  const cleaned = (raw || DEFAULT_CENTER_BASE_PATH).trim().replace(/\/+$/, "")
  if (!cleaned) return DEFAULT_CENTER_BASE_PATH
  return cleaned.startsWith("/") ? cleaned : `/${cleaned}`
}

export function generateIdempotencyKey(prefix: string): string {
  const rand =
    typeof crypto !== "undefined" && typeof crypto.randomUUID === "function"
      ? crypto.randomUUID().replace(/-/g, "").slice(0, 12)
      : Math.random().toString(36).slice(2, 12)
  return `idem_${prefix}_${Date.now()}_${rand}`
}

export interface HarnessCenterClientOptions {
  baseUrl?: string
  basePath?: string
  accessToken?: string
  tenantId?: string
  fetchImpl?: typeof fetch
  eventSourceFactory?: (url: string) => EventSourceLike
  locationLike?: BrowserLocationLike | null
  setTimeoutFn?: (cb: () => void, ms: number) => ReturnType<typeof setTimeout>
  clearTimeoutFn?: (id: ReturnType<typeof setTimeout>) => void
}

export interface CenterCursorQuery {
  scope?: string
  status?: string
  cursor?: string | null
  limit?: number
}

export class HarnessCenterClient {
  private endpoint: ResolvedCenterEndpoint
  private accessToken: string
  private tenantId: string
  private readonly fetchFn: typeof fetch
  private readonly eventSourceFactory?: (url: string) => EventSourceLike
  private readonly setTimeoutFn: (cb: () => void, ms: number) => ReturnType<typeof setTimeout>
  private readonly clearTimeoutFn: (id: ReturnType<typeof setTimeout>) => void

  constructor(options: HarnessCenterClientOptions = {}) {
    this.endpoint = resolveCenterBaseUrl(options.baseUrl, options.basePath, options.locationLike)
    this.accessToken = (options.accessToken || "").trim()
    this.tenantId = (options.tenantId || "").trim()
    this.fetchFn = options.fetchImpl ?? globalThis.fetch.bind(globalThis)
    this.eventSourceFactory = options.eventSourceFactory
    this.setTimeoutFn = options.setTimeoutFn ?? ((cb, ms) => setTimeout(cb, ms))
    this.clearTimeoutFn = options.clearTimeoutFn ?? ((id) => clearTimeout(id))
  }

  getEndpoint(): ResolvedCenterEndpoint {
    return this.endpoint
  }

  getAccessToken(): string {
    return this.accessToken
  }

  getTenantId(): string {
    return this.tenantId
  }

  configure(update: { baseUrl?: string; basePath?: string; accessToken?: string; tenantId?: string }) {
    if (update.baseUrl !== undefined || update.basePath !== undefined) {
      this.endpoint = resolveCenterBaseUrl(
        update.baseUrl !== undefined ? update.baseUrl : this.endpoint.origin,
        update.basePath !== undefined ? update.basePath : this.endpoint.basePath,
      )
    }
    if (update.accessToken !== undefined) this.accessToken = update.accessToken.trim()
    if (update.tenantId !== undefined) this.tenantId = update.tenantId.trim()
  }

  // ---- Auth & Directory Discovery ----

  async discoverAuthMethods(): Promise<AuthMethodsDiscoveryResponse> {
    const rootUrl = `${this.endpoint.origin}/api/auth/methods`
    try {
      return await this.requestAbsolute<AuthMethodsDiscoveryResponse>("GET", rootUrl, undefined, {
        skipAuth: true,
      })
    } catch (err) {
      if (err instanceof CenterApiError && err.status === 404) {
        return this.request<AuthMethodsDiscoveryResponse>("GET", "/auth/methods", undefined, {
          skipAuth: true,
        })
      }
      throw err
    }
  }

  /**
   * Fetches the optional Scenario 4 read-only public progress board (`GET /api/public/harness/board`).
   * Returns `null` cleanly when disabled (HTTP 404 or `enabled === false`).
   */
  async fetchPublicBoard(): Promise<PublicHarnessBoardResponse | null> {
    const boardUrl = `${this.endpoint.origin}/api/public/harness/board`
    try {
      const data = await this.requestAbsolute<PublicHarnessBoardResponse>("GET", boardUrl, undefined, {
        skipAuth: true,
      })
      if (!data || data.enabled !== true) {
        return null
      }
      return data
    } catch (err) {
      if (err instanceof CenterApiError && err.status === 404) {
        return null
      }
      throw err
    }
  }

  async login(payload: CenterLoginPayload): Promise<CenterAuthSession> {
    const session = await this.request<CenterAuthSession>("POST", "/auth/login", payload, {
      skipAuth: true,
    })
    if (session.accessToken) this.accessToken = session.accessToken
    if (session.principal?.tenantId) this.tenantId = session.principal.tenantId
    return session
  }

  async logout(opts?: { allDevices?: boolean; deviceId?: string }): Promise<{
    loggedOut: boolean
    principalId?: string
    tenantId?: string
  }> {
    const res = await this.request<{ loggedOut: boolean; principalId?: string; tenantId?: string }>(
      "POST",
      "/auth/logout",
      opts ?? {},
    )
    this.accessToken = ""
    return res
  }

  me(): Promise<CenterAuthPrincipal> {
    return this.request<CenterAuthPrincipal>("GET", "/auth/me")
  }

  listDepartments(tenantId?: string): Promise<CenterDepartmentsResponse> {
    const qs = this.buildQuery({ tenantId: tenantId || this.tenantId || undefined })
    return this.request<CenterDepartmentsResponse>("GET", `/auth/directory/departments${qs}`)
  }

  // ---- O(Active) Cursor Paginated Reads ----

  listWorks(query: CenterCursorQuery = {}): Promise<CursorPage<CenterWorkRecord>> {
    return this.request<CursorPage<CenterWorkRecord>>("GET", `/works${this.cursorQueryString(query)}`)
  }

  listTasks(query: CenterCursorQuery = {}): Promise<CursorPage<CenterTaskRecord>> {
    return this.request<CursorPage<CenterTaskRecord>>("GET", `/tasks${this.cursorQueryString(query)}`)
  }

  listExecutions(query: CenterCursorQuery = {}): Promise<CursorPage<CenterExecutionRecord>> {
    return this.request<CursorPage<CenterExecutionRecord>>(
      "GET",
      `/executions${this.cursorQueryString(query)}`,
    )
  }

  getAgenda(query: { scope?: string; actorId?: string } = {}): Promise<CenterSupervisoryAgenda> {
    return this.request<CenterSupervisoryAgenda>(
      "GET",
      `/agenda${this.buildQuery({ scope: query.scope, actorId: query.actorId })}`,
    )
  }

  listNodes(query: { status?: string } = {}): Promise<CenterFleetNodeRecord[]> {
    return this.request<CenterFleetNodeRecord[]>("GET", `/nodes${this.buildQuery({ status: query.status })}`)
  }

  // ---- Governance & Fleet Mutations (all carry Idempotency-Key) ----

  createWork(
    body: { workId?: string; scopeKey?: string; title: string; goal?: string; budgetPolicy?: CenterBudgetPolicy },
    idempotencyKey?: string,
  ): Promise<{ work: CenterWorkRecord; idempotentReplay?: boolean }> {
    return this.mutate("POST", "/works", body, "work", idempotencyKey)
  }

  createTask(
    body: {
      taskId?: string
      workId?: string
      scopeKey?: string
      title: string
      goal?: string
      plan?: string
      priority?: number
      requiredTags?: string[]
      budgetPolicy?: CenterBudgetPolicy
    },
    idempotencyKey?: string,
  ): Promise<{ task: CenterTaskRecord; idempotentReplay?: boolean }> {
    return this.mutate("POST", "/tasks", body, "task", idempotencyKey)
  }

  transitionTask(
    taskId: string,
    body: { targetStatus: string; reason?: string },
    idempotencyKey?: string,
  ): Promise<{ task: CenterTaskRecord }> {
    return this.mutate("POST", `/tasks/${encodeURIComponent(taskId)}/transition`, body, "transition", idempotencyKey)
  }

  updateTaskBudget(
    taskId: string,
    policy: CenterBudgetPolicy,
    idempotencyKey?: string,
  ): Promise<{ task: CenterTaskRecord }> {
    return this.mutate("PUT", `/tasks/${encodeURIComponent(taskId)}/budget`, policy, "tbudget", idempotencyKey)
  }

  updateWorkBudget(
    workId: string,
    policy: CenterBudgetPolicy,
    idempotencyKey?: string,
  ): Promise<{ work: CenterWorkRecord }> {
    return this.mutate("PUT", `/works/${encodeURIComponent(workId)}/budget`, policy, "wbudget", idempotencyKey)
  }

  steerExecution(
    executionId: string,
    body: { expectedTaskId?: string; expectedVersion?: number; instructions: string },
    idempotencyKey?: string,
  ): Promise<{ steer: Record<string, unknown> }> {
    return this.mutate("POST", `/executions/${encodeURIComponent(executionId)}/steer`, body, "steer", idempotencyKey)
  }

  answerEscalation(
    escalationId: string,
    body: { answer: string; selectedOption?: string; rationale?: string },
    idempotencyKey?: string,
  ): Promise<{ escalation: Record<string, unknown> }> {
    return this.mutate("POST", `/escalations/${encodeURIComponent(escalationId)}/answer`, body, "esc", idempotencyKey)
  }

  reviewSubmission(
    submissionId: string,
    body: { verdict: "APPROVED" | "CHANGES_REQUESTED" | "REJECTED"; findingsSummary?: string; rationale?: string },
    idempotencyKey?: string,
  ): Promise<{ review: Record<string, unknown> }> {
    return this.mutate("POST", `/submissions/${encodeURIComponent(submissionId)}/reviews`, body, "review", idempotencyKey)
  }

  grantReviewConsent(
    submissionId: string,
    body: { approved: boolean; submissionDigest?: string; rationale?: string },
    idempotencyKey?: string,
  ): Promise<{ consent: Record<string, unknown> }> {
    return this.mutate("POST", `/submissions/${encodeURIComponent(submissionId)}/consents`, body, "consent", idempotencyKey)
  }

  completeTask(
    taskId: string,
    body: { submissionId: string },
    idempotencyKey?: string,
  ): Promise<{ task: CenterTaskRecord }> {
    return this.mutate("POST", `/tasks/${encodeURIComponent(taskId)}/complete`, body, "complete", idempotencyKey)
  }

  issueNodeInvite(
    body: { preboundNodeId?: string; ttlMillis?: number } = {},
    idempotencyKey?: string,
  ): Promise<CenterNodeInviteResponse> {
    return this.mutate("POST", "/nodes/invites", body, "invite", idempotencyKey)
  }

  approveNode(nodeId: string, idempotencyKey?: string): Promise<CenterNodeApproveResponse> {
    return this.mutate("POST", `/nodes/${encodeURIComponent(nodeId)}/approve`, {}, "approve", idempotencyKey)
  }

  drainNode(
    nodeId: string,
    reason?: string,
    idempotencyKey?: string,
  ): Promise<{ node: CenterFleetNodeRecord }> {
    return this.mutate("POST", `/nodes/${encodeURIComponent(nodeId)}/drain`, reason ? { reason } : {}, "drain", idempotencyKey)
  }

  revokeNode(
    nodeId: string,
    reason?: string,
    idempotencyKey?: string,
  ): Promise<{ node: CenterFleetNodeRecord }> {
    return this.mutate("POST", `/nodes/${encodeURIComponent(nodeId)}/revoke`, reason ? { reason } : {}, "revoke", idempotencyKey)
  }

  // ---- Built-in SDK Harness Surface Overlap Governance ----

  previewOverlaps(input: {
    scopeKey?: string
    title?: string
    goal?: string
    plan?: string
    parentTaskId?: string
  }): Promise<import("@/types/surfaceOverlap").SurfaceOverlapReport> {
    return this.request("POST", "/overlaps/preview", input)
  }

  getTaskOverlaps(taskId: string): Promise<
    import("@/types/surfaceOverlap").SurfaceOverlapReport & {
      taskId: string
      collisionContextXml?: string
    }
  > {
    return this.request("GET", `/tasks/${encodeURIComponent(taskId)}/overlaps`)
  }

  createRelation(
    input: { type?: string; fromId: string; toId: string; scopeKey?: string },
    idempotencyKey?: string,
  ): Promise<{ relation: Record<string, unknown> }> {
    return this.mutate("POST", "/relations", input, "rel", idempotencyKey)
  }

  // ---- Tenant-Isolated SSE Live Stream ----

  requestSseTicket(): Promise<{ ticket: string; expiresAtEpochMs?: number }> {
    return this.request<{ ticket: string; expiresAtEpochMs?: number }>("POST", "/events/ticket", {})
  }

  buildStreamUrl(opts: { afterSeq?: number; limit?: number; ticket?: string } = {}): string {
    const qs = this.buildQuery({
      afterSeq: typeof opts.afterSeq === "number" && opts.afterSeq >= 0 ? opts.afterSeq : undefined,
      limit: opts.limit,
      tenantId: this.tenantId || undefined,
      ticket: opts.ticket?.trim() || undefined,
    })
    return `${this.endpoint.apiBaseUrl}/events/stream${qs}`
  }

  subscribeEvents(options: CenterSseSubscriptionOptions): CenterSseSubscriptionHandle {
    return openCenterSseSubscription(
      {
        fetchFn: this.fetchFn,
        eventSourceFactory: this.eventSourceFactory,
        setTimeoutFn: this.setTimeoutFn,
        clearTimeoutFn: this.clearTimeoutFn,
        getAccessToken: () => this.accessToken,
        getTenantId: () => this.tenantId,
        buildStreamUrl: (opts) => this.buildStreamUrl(opts),
        requestSseTicket: async () => {
          const res = await this.requestSseTicket()
          return res?.ticket?.trim() || null
        },
      },
      options,
    )
  }

  // ---- Internal Transport ----

  private cursorQueryString(query: CenterCursorQuery): string {
    return this.buildQuery({
      scope: query.scope,
      status: query.status,
      cursor: query.cursor || undefined,
      limit: query.limit,
    })
  }

  private mutate<T>(
    method: string,
    path: string,
    body: unknown,
    idemPrefix: string,
    idempotencyKey?: string,
  ): Promise<T> {
    return this.request<T>(method, path, body, {
      idempotencyKey: idempotencyKey || generateIdempotencyKey(idemPrefix),
    })
  }

  private buildQuery(params: Record<string, string | number | undefined | null>): string {
    const search = new URLSearchParams()
    for (const [k, v] of Object.entries(params)) {
      if (v !== undefined && v !== null && String(v).trim() !== "") {
        search.set(k, String(v).trim())
      }
    }
    const qs = search.toString()
    return qs ? `?${qs}` : ""
  }

  private request<T>(
    method: string,
    path: string,
    body?: unknown,
    opts?: { skipAuth?: boolean; idempotencyKey?: string },
  ): Promise<T> {
    return this.requestAbsolute<T>(method, `${this.endpoint.apiBaseUrl}${path}`, body, opts)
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

    let payloadStr: string | undefined
    if (body !== undefined) {
      headers["Content-Type"] = "application/json"
      payloadStr = JSON.stringify(body)
    }

    const res = await this.fetchFn(url, { method, headers, body: payloadStr })
    const rawText = await res.text()
    let parsed: unknown = undefined
    if (rawText) {
      try {
        parsed = JSON.parse(rawText)
      } catch {
        parsed = rawText
      }
    }
    if (!res.ok) {
      throw parseCenterApiError(res.status, parsed, res.statusText || `HTTP ${res.status}`)
    }
    return parsed as T
  }
}

import type { SurfaceOverlapReport } from "@/types/surfaceOverlap"
import {
  type CenterSseSubscriptionHandle, type CenterSseSubscriptionOptions,
  type EventSourceLike, type ParsedSseMessage, drainSseBuffer, openCenterSseSubscription,
} from "./centerSse"
import { CenterApiError, parseCenterApiError } from "./centerTypes"
import type * as CT from "./centerTypes"
import { centerFetch } from "./centerTransport"
import { buildQuery, enc, requestJson } from "./http"

import { centerSession } from "./centerSessions"
import { httpGrant } from "./centerHttpTrust"

export { drainSseBuffer, type CenterSseSubscriptionHandle, type CenterSseSubscriptionOptions, type EventSourceLike, type ParsedSseMessage }
export const DEFAULT_CENTER_BASE_PATH = "/api/harness"
export interface ResolvedCenterEndpoint { origin: string; basePath: string; apiBaseUrl: string; isSameOrigin: boolean; profileId?: string; httpGeneration?: number }

export function profileEndpoint(profile: Pick<CT.CenterProfile, "baseUrl" | "basePath" | "id">) {
  return { ...resolveCenterBaseUrl(profile.baseUrl, profile.basePath), profileId: profile.id }
}
export interface BrowserLocationLike { origin?: string; protocol?: string; hostname?: string }
export interface CenterCursorQuery { scope?: string; status?: string; cursor?: string | null; limit?: number }

export function normalizeBasePath(raw?: string | null): string {
  const cleaned = (raw || DEFAULT_CENTER_BASE_PATH).trim().replace(/\/+$/, "")
  return !cleaned ? DEFAULT_CENTER_BASE_PATH : cleaned.startsWith("/") ? cleaned : `/${cleaned}`
}

export function resolveCenterBaseUrl(
  profileBaseUrl?: string | null,
  rawBasePath?: string | null,
  loc?: BrowserLocationLike | null,
): ResolvedCenterEndpoint {
  const effectiveLoc = loc !== undefined ? loc : typeof window !== "undefined" ? window.location : null
  const locOrigin =
    effectiveLoc?.origin && effectiveLoc.origin !== "null" && /^https?:/i.test(effectiveLoc.protocol || effectiveLoc.origin)
      ? effectiveLoc.origin.replace(/\/+$/, "")
      : ""
  const basePath = normalizeBasePath(rawBasePath)
  const trimmed = (profileBaseUrl || "").trim().replace(/\/+$/, "")
  if (!trimmed || trimmed.toLowerCase() === "same-origin") {
    return { origin: locOrigin, basePath, apiBaseUrl: `${locOrigin}${basePath}`, isSameOrigin: Boolean(locOrigin) }
  }
  const origin = trimmed.endsWith(basePath) ? trimmed.slice(0, trimmed.length - basePath.length).replace(/\/+$/, "") : trimmed
  return { origin, basePath, apiBaseUrl: `${origin}${basePath}`, isSameOrigin: Boolean(locOrigin && origin.toLowerCase() === locOrigin.toLowerCase()) }
}

export function generateIdempotencyKey(prefix: string): string {
  const rand =
    typeof crypto !== "undefined" && typeof crypto.randomUUID === "function"
      ? crypto.randomUUID().replace(/-/g, "").slice(0, 12)
      : Math.random().toString(36).slice(2, 12)
  return `idem_${prefix}_${Date.now()}_${rand}`
}

export function sendCenterJson<T>(
  fetchFn: typeof fetch,
  url: string,
  method: string,
  opts: {
    body?: unknown; token?: string; tenantId?: string; skipAuth?: boolean
    idempotencyKey?: string; extraHeaders?: Record<string, string>
  } = {},
): Promise<T> {
  const headers: Record<string, string> = { Accept: "application/json", ...opts.extraHeaders }
  if (!opts.skipAuth && opts.token) headers.Authorization = `Bearer ${opts.token}`
  if (opts.tenantId) headers["X-Ai4j-Tenant-Id"] = opts.tenantId
  if (opts.idempotencyKey) headers["Idempotency-Key"] = opts.idempotencyKey
  return requestJson<T>(url, {
    method, headers, body: opts.body, fetchImpl: fetchFn,
    onHttpError: (status, parsed, _raw, st) => parseCenterApiError(status, parsed, st),
  })
}

export interface HarnessCenterClientOptions {
  profileId?: string
  baseUrl?: string; basePath?: string; accessToken?: string; tenantId?: string
  fetchImpl?: typeof fetch; eventSourceFactory?: (url: string) => EventSourceLike
  locationLike?: BrowserLocationLike | null
  setTimeoutFn?: (cb: () => void, ms: number) => ReturnType<typeof setTimeout>
  clearTimeoutFn?: (id: ReturnType<typeof setTimeout>) => void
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
    if (options.profileId) {
      this.endpoint.profileId = options.profileId
      this.endpoint.httpGeneration = httpGrant(this.endpoint)?.generation
    }
    this.accessToken = (options.accessToken || "").trim()
    this.tenantId = (options.tenantId || "").trim()
    this.fetchFn = options.fetchImpl ?? centerFetch(() => this.endpoint)
    this.eventSourceFactory = options.eventSourceFactory
    this.setTimeoutFn = options.setTimeoutFn ?? ((cb, ms) => setTimeout(cb, ms))
    this.clearTimeoutFn = options.clearTimeoutFn ?? ((id) => clearTimeout(id))
  }

  getEndpoint = (): ResolvedCenterEndpoint => this.endpoint
  hasDaemonSession = () => !!centerSession(this.endpoint, this.tenantId)
  getAccessToken = (): string => this.accessToken
  getTenantId = (): string => this.tenantId

  configure(update: { baseUrl?: string; basePath?: string; accessToken?: string; tenantId?: string }) {
    if (update.baseUrl !== undefined || update.basePath !== undefined) {
      const endpoint = resolveCenterBaseUrl(update.baseUrl ?? this.endpoint.origin, update.basePath ?? this.endpoint.basePath)
      if (endpoint.origin !== this.endpoint.origin || endpoint.basePath !== this.endpoint.basePath) {
        this.accessToken = ""
        this.tenantId = ""
        this.endpoint = endpoint
      }
    }
    if (update.accessToken !== undefined) this.accessToken = update.accessToken.trim()
    if (update.tenantId !== undefined) this.tenantId = update.tenantId.trim()
  }

  async discoverAuthMethods(): Promise<CT.AuthMethodsDiscoveryResponse> {
    try {
      return await this.requestAbsolute("GET", `${this.endpoint.origin}/api/auth/methods`, undefined, { skipAuth: true })
    } catch (err) {
      if (err instanceof CenterApiError && err.status === 404) return this.request("GET", "/auth/methods", undefined, { skipAuth: true })
      throw err
    }
  }

  async fetchPublicBoard(): Promise<CT.PublicHarnessBoardResponse | null> {
    try {
      const data = await this.requestAbsolute<CT.PublicHarnessBoardResponse>("GET", `${this.endpoint.origin}/api/public/harness/board`, undefined, { skipAuth: true })
      return data?.enabled === true ? data : null
    } catch (err) {
      if (err instanceof CenterApiError && err.status === 404) return null
      throw err
    }
  }

  async login(payload: CT.CenterLoginPayload): Promise<CT.CenterAuthSession> {
    const session = await this.request<CT.CenterAuthSession>("POST", "/auth/login", payload, { skipAuth: true })
    if (session.accessToken) this.accessToken = session.accessToken
    if (session.principal?.tenantId) this.tenantId = session.principal.tenantId
    return session
  }

  async exchangeSsoCode(code: string): Promise<CT.CenterAuthSession> {
    const session = await this.request<CT.CenterAuthSession>("POST", "/auth/sso/exchange", { code }, { skipAuth: true })
    if (session.accessToken) this.accessToken = session.accessToken
    if (session.principal?.tenantId) this.tenantId = session.principal.tenantId
    return session
  }

  async exchangeProxySession(tenantId?: string): Promise<CT.CenterAuthSession> {
    const tid = (tenantId || this.tenantId || "").trim() || undefined
    const session = await this.request<CT.CenterAuthSession>(
      "POST",
      `/auth/proxy/session${buildQuery({ tenantId: tid })}`,
      tid ? { tenantId: tid } : {},
      { skipAuth: true },
    )
    if (session.accessToken) this.accessToken = session.accessToken
    if (session.principal?.tenantId) this.tenantId = session.principal.tenantId
    return session
  }

  getBootstrapStatus = (tenantId?: string): Promise<CT.HubBootstrapStatus> =>
    this.request("GET", `/admin/bootstrap-status${buildQuery({ tenantId: tenantId || this.tenantId || undefined })}`, undefined, { skipAuth: true })
  getAuthAdminConfig = (tenantId?: string): Promise<CT.HubAuthAdminConfig> =>
    this.request("GET", `/admin/auth/config${buildQuery({ tenantId: tenantId || this.tenantId || undefined })}`)
  updateAuthAdminConfig = (patch: CT.HubAuthAdminConfigPatch): Promise<CT.HubAuthAdminConfig> =>
    this.request("PUT", "/admin/auth/config", patch)
  listAuthPlugins = (): Promise<CT.HubExternalPluginsResponse> =>
    this.request("GET", "/admin/auth/plugins")
  listAdminAccounts = (tenantId?: string): Promise<CT.HubAdminAccountsResponse> =>
    this.request("GET", `/admin/accounts${buildQuery({ tenantId: tenantId || this.tenantId || undefined })}`)
  upsertAdminAccount = (payload: CT.HubUpsertAccountPayload): Promise<{ account: CT.HubManagedAccountRecord; canDeleteRoot: boolean }> =>
    this.request("POST", "/admin/accounts", payload)
  grantTenantRole = (payload: { principalId: string; role: string; departmentId?: string; tenantId?: string }): Promise<CT.HubBootstrapStatus & { granted: boolean }> =>
    this.request("POST", "/admin/roles/grant", payload)
  revokeTenantRole = (payload: { principalId: string; role: string; tenantId?: string }): Promise<{ revoked: boolean; principalId: string; role: string }> =>
    this.request("POST", "/admin/roles/revoke", payload)
  deleteBootstrapRoot = (tenantId?: string): Promise<{ deleted: boolean; rootActive: boolean; hasNonRootAdmin: boolean; tenantId: string }> =>
    this.request("POST", "/admin/root/delete", tenantId ? { tenantId } : {})

  async logout(opts?: { allDevices?: boolean; deviceId?: string }): Promise<{ loggedOut: boolean; principalId?: string; tenantId?: string }> {
    const res = await this.request<{ loggedOut: boolean; principalId?: string; tenantId?: string }>("POST", "/auth/logout", opts ?? {})
    this.accessToken = ""
    return res
  }

  me = (): Promise<CT.CenterAuthPrincipal> => this.request("GET", "/auth/me")
  listDepartments = (tenantId?: string): Promise<CT.CenterDepartmentsResponse> =>
    this.request("GET", `/auth/directory/departments${buildQuery({ tenantId: tenantId || this.tenantId || undefined })}`)
  listFacts = (scope: string): Promise<CT.CenterLedgerList<CT.CenterFactRecord>> =>
    this.request("GET", "/facts" + buildQuery({ scope }))
  listDecisions = (scope: string): Promise<CT.CenterLedgerList<CT.CenterDecisionRecord>> =>
    this.request("GET", "/decisions" + buildQuery({ scope }))
  async listEvidence(scope: string): Promise<CT.CenterLedgerList<CT.CenterEvidenceRecord>> {
    try {
      return await this.request<CT.CenterLedgerList<CT.CenterEvidenceRecord>>("GET", "/evidence" + buildQuery({ scope }))
    } catch (err) {
      if (err instanceof CenterApiError && (err.status === 404 || err.status === 405)) return { items: [], count: 0 }
      throw err
    }
  }

  listWorks = (query: CenterCursorQuery = {}): Promise<CT.CursorPage<CT.CenterWorkRecord>> => this.request("GET", `/works${this.cursorQs(query)}`)
  listTasks = (query: CenterCursorQuery = {}): Promise<CT.CursorPage<CT.CenterTaskRecord>> => this.request("GET", `/tasks${this.cursorQs(query)}`)
  listExecutions = (query: CenterCursorQuery = {}): Promise<CT.CursorPage<CT.CenterExecutionRecord>> => this.request("GET", `/executions${this.cursorQs(query)}`)
  getAgenda = (query: { scope?: string; actorId?: string } = {}): Promise<CT.CenterSupervisoryAgenda> => this.request("GET", `/agenda${buildQuery(query)}`)
  listNodes = (query: { status?: string } = {}): Promise<CT.CenterFleetNodeRecord[]> => this.request("GET", `/nodes${buildQuery(query)}`)

  createWork = (
    body: { workId?: string; scopeKey?: string; title: string; goal?: string; budgetPolicy?: CT.CenterBudgetPolicy },
    idempotencyKey?: string,
  ): Promise<{ work: CT.CenterWorkRecord; idempotentReplay?: boolean }> => this.mutate("POST", "/works", body, "work", idempotencyKey)
  createTask = (
    body: {
      taskId?: string; workId?: string; scopeKey?: string; title: string; goal?: string
      plan?: string; priority?: number; requiredTags?: string[]; budgetPolicy?: CT.CenterBudgetPolicy
    },
    idempotencyKey?: string,
  ): Promise<{ task: CT.CenterTaskRecord; idempotentReplay?: boolean }> => this.mutate("POST", "/tasks", body, "task", idempotencyKey)
  startTask = async (taskId: string) => {
    await this.transitionTask(taskId, { targetStatus: "ACTIVE" })
    return this.mutate<{ execution: CT.CenterExecutionRecord }>("POST", "/executions", { taskId }, "start")
  }
  submitVerifiedTask = async (taskId: string, executionId: string, location: string, completionClaim: string) => {
    const { evidence } = await this.mutate<{ evidence: CT.CenterEvidenceRecord }>("POST", "/evidence",
      { taskId, executionId, kind: "verification", location, summary: completionClaim }, "proof")
    return this.mutate("POST", `/tasks/${enc(taskId)}/submit`,
      { executionId, evidenceIds: [evidence.evidenceId], completionClaim }, "submit")
  }
  transitionTask = (taskId: string, body: { targetStatus: string; reason?: string }, idempotencyKey?: string): Promise<{ task: CT.CenterTaskRecord }> =>
    this.mutate("POST", `/tasks/${enc(taskId)}/transition`, body, "transition", idempotencyKey)
  updateTaskBudget = (taskId: string, policy: CT.CenterBudgetPolicy, idempotencyKey?: string): Promise<{ task: CT.CenterTaskRecord }> =>
    this.mutate("PUT", `/tasks/${enc(taskId)}/budget`, policy, "tbudget", idempotencyKey)
  updateWorkBudget = (workId: string, policy: CT.CenterBudgetPolicy, idempotencyKey?: string): Promise<{ work: CT.CenterWorkRecord }> =>
    this.mutate("PUT", `/works/${enc(workId)}/budget`, policy, "wbudget", idempotencyKey)
  steerExecution = (
    executionId: string,
    body: { expectedTaskId?: string; expectedVersion?: number; instructions: string },
    idempotencyKey?: string,
  ): Promise<{ steer: Record<string, unknown> }> => this.mutate("POST", `/executions/${enc(executionId)}/steer`, body, "steer", idempotencyKey)
  cancelExecution = (
    executionId: string,
    body: { expectedTaskId?: string; expectedVersion?: number; reason?: string } = {},
    idempotencyKey?: string,
  ): Promise<{ cancelId?: string; cancel: Record<string, unknown>; direct?: boolean; execution?: Record<string, unknown> }> =>
    this.mutate("POST", `/executions/${enc(executionId)}/cancel`, body, "cancel", idempotencyKey)
  getNodeLiveness = (nodeId: string, query: { tenantId?: string } = {}): Promise<CT.CenterNodeLivenessRecord> =>
    this.request("GET", `/nodes/${enc(nodeId)}/liveness${buildQuery({ tenantId: query.tenantId || this.tenantId || undefined })}`)
  listPeerInbox = (query: { status?: string; cursor?: string | null; limit?: number; tenantId?: string } = {}): Promise<CT.CursorPage<CT.CenterPeerMessageRecord>> =>
    this.request("GET", `/peers/inbox${buildQuery({ status: query.status, cursor: query.cursor || undefined, limit: query.limit, tenantId: query.tenantId || this.tenantId || undefined })}`)
  dispatchReview = (
    taskId: string,
    body: { submissionId?: string; reviewerAgentId?: string; targetNodeId?: string; requiredTags?: string[] } = {},
    idempotencyKey?: string,
  ): Promise<{ reviewDispatch?: Record<string, unknown>; execution?: Record<string, unknown> | null; alreadyDispatched?: boolean }> =>
    this.mutate("POST", `/tasks/${enc(taskId)}/dispatch-review`, body, "dispreview", idempotencyKey)
  answerEscalation = (
    escalationId: string,
    body: { answer: string; selectedOption?: string; rationale?: string },
    idempotencyKey?: string,
  ): Promise<{ escalation: Record<string, unknown> }> => this.mutate("POST", `/escalations/${enc(escalationId)}/answer`, body, "esc", idempotencyKey)
  deliveryDetail = (submissionId: string) =>
    this.request<import("./artifactReviewClient").SubmissionDetailResponse>("GET", `/submissions/${enc(submissionId)}`)
  recordAcceptance = (submissionId: string, submissionDigest: string, checkId: string, summary: string) =>
    this.mutate("POST", `/submissions/${enc(submissionId)}/acceptances`,
      { submissionDigest, checkId, summary, status: "PASS" }, "accept")
  reviewSubmission = (
    submissionId: string,
    body: { verdict: "APPROVED" | "CHANGES_REQUESTED" | "REJECTED"; findingsSummary?: string; submissionDigest?: string; rationale?: string },
    idempotencyKey?: string,
  ): Promise<{ review: Record<string, unknown> }> => this.mutate("POST", `/submissions/${enc(submissionId)}/reviews`, body, "review", idempotencyKey)
  grantReviewConsent = (
    submissionId: string,
    body: { approved: boolean; submissionDigest?: string; rationale?: string },
    idempotencyKey?: string,
  ): Promise<{ consent: Record<string, unknown> }> => this.mutate("POST", `/submissions/${enc(submissionId)}/consents`, body, "consent", idempotencyKey)
  completeTask = (taskId: string, body: { submissionId: string }, idempotencyKey?: string): Promise<{ task: CT.CenterTaskRecord }> =>
    this.mutate("POST", `/tasks/${enc(taskId)}/complete`, body, "complete", idempotencyKey)
  issueNodeInvite = (body: { preboundNodeId?: string; ttlMillis?: number } = {}, idempotencyKey?: string): Promise<CT.CenterNodeInviteResponse> =>
    this.mutate("POST", "/nodes/invites", body, "invite", idempotencyKey)
  enrollNode = (body: CT.CenterNodeEnrollPayload, opts?: { protocolVersion?: number }): Promise<CT.CenterFleetNodeRecord> =>
    this.request("POST", "/nodes/enroll", body, {
      skipAuth: true,
      extraHeaders: { "X-Ai4j-Protocol-Version": String(opts?.protocolVersion ?? 1) },
    })
  bindProjectDevice = (project: string, nodeId: string, ownerPrincipalId: string) =>
    this.request("POST", `/projects/${enc(project)}/devices/${enc(nodeId)}/bind`, { ownerPrincipalId })
  approveNode = (nodeId: string, idempotencyKey?: string): Promise<CT.CenterNodeApproveResponse> =>
    this.mutate("POST", `/nodes/${enc(nodeId)}/approve`, {}, "approve", idempotencyKey)
  drainNode = (nodeId: string, reason?: string, idempotencyKey?: string): Promise<{ node: CT.CenterFleetNodeRecord }> =>
    this.mutate("POST", `/nodes/${enc(nodeId)}/drain`, reason ? { reason } : {}, "drain", idempotencyKey)
  revokeNode = (nodeId: string, reason?: string, idempotencyKey?: string): Promise<{ node: CT.CenterFleetNodeRecord }> =>
    this.mutate("POST", `/nodes/${enc(nodeId)}/revoke`, reason ? { reason } : {}, "revoke", idempotencyKey)

  createProjectInvite = (projectId: string, body: CT.ProjectInviteCreatePayload = {}): Promise<CT.ProjectInviteIssueResponse> =>
    this.request("POST", `/projects/${enc(projectId)}/invites`, body)
  acceptProjectInvite = (token: string, body: CT.ProjectInviteAcceptPayload = {}): Promise<CT.ProjectInviteAcceptResponse> =>
    this.request("POST", `/projects/invites/${enc(token)}/accept`, body)
  listProjectMembers = (projectId: string, query: { tenantId?: string } = {}): Promise<CT.ProjectMemberListResponse> =>
    this.request("GET", `/projects/${enc(projectId)}/members${buildQuery({ tenantId: query.tenantId || this.tenantId || undefined })}`)
  approveProjectMember = (projectId: string, principalId: string, body: { tenantId?: string } = {}): Promise<CT.ProjectMemberApproveResponse> =>
    this.request("POST", `/projects/${enc(projectId)}/members/${enc(principalId)}/approve`, body)
  changeProjectMemberRole = (projectId: string, principalId: string, body: { role: CT.ProjectMemberRole; tenantId?: string }): Promise<CT.ProjectMemberRoleChangeResponse> =>
    this.request("POST", `/projects/${enc(projectId)}/members/${enc(principalId)}/role`, body)
  revokeProjectMember = (projectId: string, principalId: string, body: { reason?: string; tenantId?: string } = {}): Promise<CT.ProjectMemberRevokeResponse> =>
    this.request("POST", `/projects/${enc(projectId)}/members/${enc(principalId)}/revoke`, body)
  listAuthorizedProjects = (query: { tenantId?: string } = {}): Promise<CT.AuthorizedProjectListResponse> =>
    this.request("GET", `/projects${buildQuery({ tenantId: query.tenantId || this.tenantId || undefined })}`)
  createProject = (payload: CT.HubCreateProjectPayload): Promise<CT.HubCreateProjectResponse> =>
    this.request("POST", "/projects", payload)
  getProjectBindingSpec = (projectId: string, query: { tenantId?: string } = {}): Promise<CT.ProjectBindingSpec> =>
    this.request("GET", `/projects/${enc(projectId)}/binding-spec${buildQuery({ tenantId: query.tenantId || this.tenantId || undefined })}`)

  previewOverlaps = (input: { scopeKey?: string; title?: string; goal?: string; plan?: string; parentTaskId?: string }): Promise<SurfaceOverlapReport> =>
    this.request("POST", "/overlaps/preview", input)
  getTaskOverlaps = (taskId: string): Promise<SurfaceOverlapReport & { taskId: string; collisionContextXml?: string }> =>
    this.request("GET", `/tasks/${enc(taskId)}/overlaps`)
  createRelation = (input: { type?: string; fromId: string; toId: string; scopeKey?: string }, idempotencyKey?: string): Promise<{ relation: Record<string, unknown> }> =>
    this.mutate("POST", "/relations", input, "rel", idempotencyKey)
  requestSseTicket = (opts: { projectId?: string } = {}): Promise<{ ticket: string; expiresAtEpochMs?: number; projectId?: string }> =>
    this.request("POST", "/events/ticket", opts.projectId?.trim() ? { projectId: opts.projectId.trim() } : {})

  buildStreamUrl(opts: { afterSeq?: number; limit?: number; ticket?: string; projectId?: string } = {}): string {
    const qs = buildQuery({
      afterSeq: typeof opts.afterSeq === "number" && opts.afterSeq >= 0 ? opts.afterSeq : undefined,
      limit: opts.limit,
      tenantId: this.tenantId || undefined,
      projectId: opts.projectId?.trim() || undefined,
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
        hasDaemonSession: this.hasDaemonSession,
        getTenantId: () => this.tenantId,
        buildStreamUrl: (opts) => this.buildStreamUrl(opts),
        requestSseTicket: async () => (await this.requestSseTicket({ projectId: options.projectId }))?.ticket?.trim() || null,
      },
      options,
    )
  }

  private cursorQs = (q: CenterCursorQuery): string => buildQuery({ scope: q.scope, status: q.status, cursor: q.cursor || undefined, limit: q.limit })
  private mutate<T>(method: string, path: string, body: unknown, idemPrefix: string, idempotencyKey?: string): Promise<T> {
    return this.request<T>(method, path, body, { idempotencyKey: idempotencyKey || generateIdempotencyKey(idemPrefix) })
  }
  private request<T>(
    method: string,
    path: string,
    body?: unknown,
    opts?: { skipAuth?: boolean; idempotencyKey?: string; extraHeaders?: Record<string, string> },
  ): Promise<T> {
    return this.requestAbsolute<T>(method, `${this.endpoint.apiBaseUrl}${path}`, body, opts)
  }
  private requestAbsolute<T>(
    method: string,
    url: string,
    body?: unknown,
    opts?: { skipAuth?: boolean; idempotencyKey?: string; extraHeaders?: Record<string, string> },
  ): Promise<T> {
    return sendCenterJson<T>(this.fetchFn, url, method, {
      body, token: this.accessToken, tenantId: this.tenantId,
      skipAuth: opts?.skipAuth, idempotencyKey: opts?.idempotencyKey, extraHeaders: opts?.extraHeaders,
    })
  }
}

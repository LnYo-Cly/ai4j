/**
 * Modular Type-Safe REST Client for M2 Identity Packages, Capability-Tag Dispatch,
 * Independent Review Dispatch, Atomic Stale Recovery, and Same-Center PeerInbox.
 *
 * Pure API module: MUST NOT import `@/components/*` or `@/App`.
 */

import {
  type BrowserLocationLike,
  type HarnessCenterClient,
  type ResolvedCenterEndpoint,
  generateIdempotencyKey,
  resolveCenterBaseUrl,
} from "./centerClient"
import type {
  AgentPackageDetail,
  AgentPackageInstallResponse,
  AgentPackageListResponse,
  AgentPackageManifest,
  DispatchCandidateQuery,
  DispatchCandidatesResponse,
  DispatchExecutionResponse,
  DispatchRequest,
  PackageValidationResult,
  PeerAckResponse,
  PeerInboxPage,
  PeerInboxQuery,
  PeerReplyRequest,
  PeerReplyResponse,
  PeerSendRequest,
  PeerSendResponse,
  RecoverExecutionRequest,
  RecoverExecutionResponse,
  RecoverStaleRequest,
  RecoverStaleResponse,
  ReviewDispatchRequest,
  ReviewDispatchResponse,
  SquadPackageDetail,
  SquadPackageInstallResponse,
  SquadPackageListResponse,
  SquadPackageManifest,
} from "./centerM2Types"
import { parseCenterApiError } from "./centerTypes"

export interface HarnessCenterM2ClientOptions {
  baseUrl?: string
  basePath?: string
  accessToken?: string
  tenantId?: string
  fetchImpl?: typeof fetch
  locationLike?: BrowserLocationLike | null
}

export class HarnessCenterM2Client {
  private readonly getEndpointFn: () => ResolvedCenterEndpoint
  private readonly getAccessTokenFn: () => string
  private readonly getTenantIdFn: () => string
  private readonly fetchFn: typeof fetch

  constructor(options: HarnessCenterM2ClientOptions = {}) {
    const endpoint = resolveCenterBaseUrl(options.baseUrl, options.basePath, options.locationLike)
    const token = (options.accessToken || "").trim()
    const tenantId = (options.tenantId || "").trim()
    this.getEndpointFn = () => endpoint
    this.getAccessTokenFn = () => token
    this.getTenantIdFn = () => tenantId
    this.fetchFn = options.fetchImpl ?? globalThis.fetch.bind(globalThis)
  }

  static fromCenterClient(
    client: HarnessCenterClient,
    fetchImpl?: typeof fetch,
  ): HarnessCenterM2Client {
    const m2 = new HarnessCenterM2Client({
      baseUrl: client.getEndpoint().origin,
      basePath: client.getEndpoint().basePath,
      accessToken: client.getAccessToken(),
      tenantId: client.getTenantId(),
      fetchImpl,
    })
    return Object.assign(m2, {
      getEndpointFn: () => client.getEndpoint(),
      getAccessTokenFn: () => client.getAccessToken(),
      getTenantIdFn: () => client.getTenantId(),
    })
  }

  // ---- Agent Identity Packages ----

  listAgentPackages(query: { scope?: string } = {}): Promise<AgentPackageListResponse> {
    return this.request<AgentPackageListResponse>(
      "GET",
      `/packages/agents${this.buildQuery({ scope: query.scope })}`,
    )
  }

  getAgentPackage(name: string): Promise<AgentPackageDetail> {
    return this.request<AgentPackageDetail>(
      "GET",
      `/packages/agents/${encodeURIComponent(name)}`,
    )
  }

  validateAgentPackage(
    manifest: AgentPackageManifest | Record<string, unknown>,
  ): Promise<PackageValidationResult> {
    return this.request<PackageValidationResult>("POST", "/packages/agents/validate", manifest)
  }

  installAgentPackage(
    manifest: AgentPackageManifest | Record<string, unknown>,
    idempotencyKey?: string,
  ): Promise<AgentPackageInstallResponse> {
    return this.mutate<AgentPackageInstallResponse>(
      "POST",
      "/packages/agents/install",
      manifest,
      "pkg_agent",
      idempotencyKey,
    )
  }

  // ---- Squad Identity Packages ----

  listSquadPackages(query: { scope?: string } = {}): Promise<SquadPackageListResponse> {
    return this.request<SquadPackageListResponse>(
      "GET",
      `/packages/squads${this.buildQuery({ scope: query.scope })}`,
    )
  }

  getSquadPackage(name: string): Promise<SquadPackageDetail> {
    return this.request<SquadPackageDetail>(
      "GET",
      `/packages/squads/${encodeURIComponent(name)}`,
    )
  }

  validateSquadPackage(
    manifest: SquadPackageManifest | Record<string, unknown>,
  ): Promise<PackageValidationResult> {
    return this.request<PackageValidationResult>("POST", "/packages/squads/validate", manifest)
  }

  installSquadPackage(
    manifest: SquadPackageManifest | Record<string, unknown>,
    idempotencyKey?: string,
  ): Promise<SquadPackageInstallResponse> {
    return this.mutate<SquadPackageInstallResponse>(
      "POST",
      "/packages/squads/install",
      manifest,
      "pkg_squad",
      idempotencyKey,
    )
  }

  // ---- Capability-Tag Dispatch & Independent Review ----

  matchDispatchCandidates(
    query: DispatchCandidateQuery = {},
  ): Promise<DispatchCandidatesResponse> {
    return this.request<DispatchCandidatesResponse>(
      "GET",
      `/dispatch/candidates${this.buildQuery({
        scope: query.scope,
        agentId: query.agentId,
        squadId: query.squadId,
        targetNodeId: query.targetNodeId,
        requiredTags: query.requiredTags?.length ? query.requiredTags.join(",") : undefined,
        excludedNodeIds: query.excludedNodeIds?.length
          ? query.excludedNodeIds.join(",")
          : undefined,
        staleNodeThresholdMs: query.staleNodeThresholdMs,
      })}`,
    )
  }

  dispatchExecution(
    req: DispatchRequest,
    idempotencyKey?: string,
  ): Promise<DispatchExecutionResponse> {
    return this.mutate<DispatchExecutionResponse>("POST", "/dispatch", req, "dispatch", idempotencyKey)
  }

  dispatchReview(
    taskId: string,
    req: ReviewDispatchRequest = {},
    idempotencyKey?: string,
  ): Promise<ReviewDispatchResponse> {
    return this.mutate<ReviewDispatchResponse>(
      "POST",
      `/tasks/${encodeURIComponent(taskId)}/dispatch-review`,
      req,
      "dispatch_rev",
      idempotencyKey,
    )
  }

  // ---- Atomic Disconnected / Stale Execution Recovery ----

  recoverExecution(
    executionId: string,
    req: RecoverExecutionRequest = {},
    idempotencyKey?: string,
  ): Promise<RecoverExecutionResponse> {
    return this.mutate<RecoverExecutionResponse>(
      "POST",
      `/executions/${encodeURIComponent(executionId)}/recover`,
      req,
      "recover_exec",
      idempotencyKey,
    )
  }

  recoverStaleDispatches(
    req: RecoverStaleRequest = {},
    idempotencyKey?: string,
  ): Promise<RecoverStaleResponse> {
    return this.mutate<RecoverStaleResponse>(
      "POST",
      "/dispatch/recover",
      req,
      "recover_stale",
      idempotencyKey,
    )
  }

  // ---- Same-Center PeerInbox Collaboration ----

  queryPeerInbox(query: PeerInboxQuery = {}): Promise<PeerInboxPage> {
    return this.request<PeerInboxPage>(
      "GET",
      `/peers/inbox${this.buildQuery({
        recipient: query.recipient,
        recipientActorId: query.recipientActorId,
        status: query.status,
        correlationId: query.correlationId,
        includeExpired:
          typeof query.includeExpired === "boolean" ? String(query.includeExpired) : undefined,
        cursor: query.cursor || undefined,
        limit: query.limit,
      })}`,
    )
  }

  sendPeerMessage(req: PeerSendRequest, idempotencyKey?: string): Promise<PeerSendResponse> {
    return this.mutate<PeerSendResponse>(
      "POST",
      "/peers/messages",
      req,
      "peer_send",
      idempotencyKey,
    )
  }

  ackPeerMessage(messageId: string, body: { tenantId?: string } = {}): Promise<PeerAckResponse> {
    return this.request<PeerAckResponse>(
      "POST",
      `/peers/messages/${encodeURIComponent(messageId)}/ack`,
      body,
    )
  }

  replyPeerMessage(
    messageId: string,
    req: PeerReplyRequest,
    idempotencyKey?: string,
  ): Promise<PeerReplyResponse> {
    return this.mutate<PeerReplyResponse>(
      "POST",
      `/peers/messages/${encodeURIComponent(messageId)}/reply`,
      req,
      "peer_reply",
      idempotencyKey,
    )
  }

  // ---- Internal Transport ----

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

  private async request<T>(
    method: string,
    path: string,
    body?: unknown,
    opts?: { idempotencyKey?: string },
  ): Promise<T> {
    const endpoint = this.getEndpointFn()
    const url = `${endpoint.apiBaseUrl}${path}`
    const headers: Record<string, string> = { Accept: "application/json" }
    const token = this.getAccessTokenFn()
    const tenantId = this.getTenantIdFn()
    if (token) headers.Authorization = `Bearer ${token}`
    if (tenantId) headers["X-Ai4j-Tenant-Id"] = tenantId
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

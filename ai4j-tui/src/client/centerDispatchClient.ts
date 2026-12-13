/**
 * Modular Type-Safe REST Client for M2 Identity Packages, Capability-Tag Dispatch,
 * Independent Review Dispatch, Atomic Stale Recovery, and Same-Center PeerInbox
 * inside `ai4j-tui`.
 *
 * Reuses `TuiCenterClient` auth headers (`Authorization: Bearer`, `X-Ai4j-Tenant-Id`),
 * attaches `Idempotency-Key` on mutations, and parses structured HTTP 409 conflict
 * error codes (`NO_ELIGIBLE_NODE`, `SELF_REVIEW_FORBIDDEN`, `EPOCH_FENCED`, etc.).
 */

import type { TuiCenterClient } from "./centerClient.js"
import { DEFAULT_CENTER_BASE_PATH, normalizeCenterBasePath } from "./centerProfileStore.js"
import type {
  TuiAgentPackageDetail,
  TuiAgentPackageInstallResponse,
  TuiAgentPackageListResponse,
  TuiAgentPackageManifest,
  TuiDispatchCandidateQuery,
  TuiDispatchCandidatesResponse,
  TuiDispatchExecutionResponse,
  TuiDispatchRequest,
  TuiPackageValidationResult,
  TuiPeerAckResponse,
  TuiPeerInboxPage,
  TuiPeerInboxQuery,
  TuiPeerReplyRequest,
  TuiPeerReplyResponse,
  TuiPeerSendRequest,
  TuiPeerSendResponse,
  TuiRecoverExecutionRequest,
  TuiRecoverExecutionResponse,
  TuiRecoverStaleRequest,
  TuiRecoverStaleResponse,
  TuiReviewDispatchRequest,
  TuiReviewDispatchResponse,
  TuiSquadPackageDetail,
  TuiSquadPackageInstallResponse,
  TuiSquadPackageListResponse,
  TuiSquadPackageManifest,
} from "./centerDispatchTypes.js"
import { parseTuiCenterApiError } from "./centerTypes.js"

export interface TuiCenterM2ClientOptions {
  baseUrl: string
  basePath?: string
  accessToken?: string
  tenantId?: string
  fetchImpl?: typeof fetch
}

function generateTuiIdempotencyKey(prefix: string): string {
  return `tui_${prefix}_${Date.now()}_${Math.random().toString(36).slice(2, 10)}`
}

export class TuiCenterM2Client {
  private readonly getApiBaseUrlFn: () => string
  private readonly getTokenFn: () => string
  private readonly getTenantIdFn: () => string
  private readonly fetchFn: typeof fetch

  constructor(options: TuiCenterM2ClientOptions) {
    const basePath = normalizeCenterBasePath(options.basePath || DEFAULT_CENTER_BASE_PATH)
    const trimmed = options.baseUrl.trim().replace(/\/+$/, "")
    const origin = trimmed.endsWith(basePath)
      ? trimmed.slice(0, trimmed.length - basePath.length).replace(/\/+$/, "")
      : trimmed
    const apiBaseUrl = `${origin}${basePath}`
    const token = (options.accessToken || "").trim()
    const tenantId = (options.tenantId || "").trim()
    this.getApiBaseUrlFn = () => apiBaseUrl
    this.getTokenFn = () => token
    this.getTenantIdFn = () => tenantId
    this.fetchFn = options.fetchImpl ?? globalThis.fetch.bind(globalThis)
  }

  static fromCenterClient(
    client: TuiCenterClient,
    fetchImpl?: typeof fetch,
  ): TuiCenterM2Client {
    const m2 = new TuiCenterM2Client({
      baseUrl: client.apiBaseUrl,
      accessToken: client.token,
      tenantId: client.currentTenantId,
      fetchImpl: fetchImpl ?? client.fetchImpl,
    })
    return Object.assign(m2, {
      getApiBaseUrlFn: () => client.apiBaseUrl,
      getTokenFn: () => client.token,
      getTenantIdFn: () => client.currentTenantId,
    })
  }

  // ---- Agent Identity Packages ----

  listAgentPackages(query: { scope?: string } = {}): Promise<TuiAgentPackageListResponse> {
    return this.request<TuiAgentPackageListResponse>(
      "GET",
      `/packages/agents${this.buildQuery({ scope: query.scope })}`,
    )
  }

  inspectAgentPackage(name: string): Promise<TuiAgentPackageDetail> {
    return this.request<TuiAgentPackageDetail>(
      "GET",
      `/packages/agents/${encodeURIComponent(name)}`,
    )
  }

  validateAgentPackage(
    manifest: TuiAgentPackageManifest | Record<string, unknown>,
  ): Promise<TuiPackageValidationResult> {
    return this.request<TuiPackageValidationResult>("POST", "/packages/agents/validate", manifest)
  }

  installAgentPackage(
    manifest: TuiAgentPackageManifest | Record<string, unknown>,
    idempotencyKey?: string,
  ): Promise<TuiAgentPackageInstallResponse> {
    return this.mutate<TuiAgentPackageInstallResponse>(
      "POST",
      "/packages/agents/install",
      manifest,
      "pkg_agent",
      idempotencyKey,
    )
  }

  // ---- Squad Identity Packages ----

  listSquadPackages(query: { scope?: string } = {}): Promise<TuiSquadPackageListResponse> {
    return this.request<TuiSquadPackageListResponse>(
      "GET",
      `/packages/squads${this.buildQuery({ scope: query.scope })}`,
    )
  }

  inspectSquadPackage(name: string): Promise<TuiSquadPackageDetail> {
    return this.request<TuiSquadPackageDetail>(
      "GET",
      `/packages/squads/${encodeURIComponent(name)}`,
    )
  }

  validateSquadPackage(
    manifest: TuiSquadPackageManifest | Record<string, unknown>,
  ): Promise<TuiPackageValidationResult> {
    return this.request<TuiPackageValidationResult>("POST", "/packages/squads/validate", manifest)
  }

  installSquadPackage(
    manifest: TuiSquadPackageManifest | Record<string, unknown>,
    idempotencyKey?: string,
  ): Promise<TuiSquadPackageInstallResponse> {
    return this.mutate<TuiSquadPackageInstallResponse>(
      "POST",
      "/packages/squads/install",
      manifest,
      "pkg_squad",
      idempotencyKey,
    )
  }

  // ---- Capability-Tag Dispatch & Independent Review ----

  previewDispatchCandidates(
    query: TuiDispatchCandidateQuery = {},
  ): Promise<TuiDispatchCandidatesResponse> {
    return this.request<TuiDispatchCandidatesResponse>(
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

  dispatchTask(
    req: TuiDispatchRequest,
    idempotencyKey?: string,
  ): Promise<TuiDispatchExecutionResponse> {
    return this.mutate<TuiDispatchExecutionResponse>(
      "POST",
      "/dispatch",
      req,
      "dispatch",
      idempotencyKey,
    )
  }

  dispatchReview(
    taskId: string,
    req: TuiReviewDispatchRequest = {},
    idempotencyKey?: string,
  ): Promise<TuiReviewDispatchResponse> {
    return this.mutate<TuiReviewDispatchResponse>(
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
    req: TuiRecoverExecutionRequest = {},
    idempotencyKey?: string,
  ): Promise<TuiRecoverExecutionResponse> {
    return this.mutate<TuiRecoverExecutionResponse>(
      "POST",
      `/executions/${encodeURIComponent(executionId)}/recover`,
      req,
      "recover_exec",
      idempotencyKey,
    )
  }

  recoverStaleDispatches(
    req: TuiRecoverStaleRequest = {},
    idempotencyKey?: string,
  ): Promise<TuiRecoverStaleResponse> {
    return this.mutate<TuiRecoverStaleResponse>(
      "POST",
      "/dispatch/recover",
      req,
      "recover_stale",
      idempotencyKey,
    )
  }

  // ---- Same-Center PeerInbox Collaboration ----

  listPeerInbox(query: TuiPeerInboxQuery = {}): Promise<TuiPeerInboxPage> {
    return this.request<TuiPeerInboxPage>(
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

  sendPeerMessage(
    req: TuiPeerSendRequest,
    idempotencyKey?: string,
  ): Promise<TuiPeerSendResponse> {
    return this.mutate<TuiPeerSendResponse>(
      "POST",
      "/peers/messages",
      req,
      "peer_send",
      idempotencyKey,
    )
  }

  replyPeerMessage(
    messageId: string,
    req: TuiPeerReplyRequest,
    idempotencyKey?: string,
  ): Promise<TuiPeerReplyResponse> {
    return this.mutate<TuiPeerReplyResponse>(
      "POST",
      `/peers/messages/${encodeURIComponent(messageId)}/reply`,
      req,
      "peer_reply",
      idempotencyKey,
    )
  }

  ackPeerMessage(
    messageId: string,
    body: { tenantId?: string } = {},
  ): Promise<TuiPeerAckResponse> {
    return this.request<TuiPeerAckResponse>(
      "POST",
      `/peers/messages/${encodeURIComponent(messageId)}/ack`,
      body,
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
      idempotencyKey: idempotencyKey || generateTuiIdempotencyKey(idemPrefix),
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
    const url = `${this.getApiBaseUrlFn()}${path}`
    const headers: Record<string, string> = { Accept: "application/json" }
    const token = this.getTokenFn()
    const tenantId = this.getTenantIdFn()
    if (token) headers.Authorization = `Bearer ${token}`
    if (tenantId) headers["X-Ai4j-Tenant-Id"] = tenantId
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
    if (!res.ok) {
      throw parseTuiCenterApiError(res.status, parsed, res.statusText || `HTTP ${res.status}`)
    }
    return parsed as T
  }
}

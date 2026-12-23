import {
  type BrowserLocationLike, type HarnessCenterClient, type ResolvedCenterEndpoint,
  generateIdempotencyKey, resolveCenterBaseUrl, sendCenterJson,
} from "./centerClient"
import type * as M2 from "./centerDispatchTypes"
import { centerFetch } from "./centerTransport"
import { buildQuery, enc } from "./http"

export interface HarnessCenterM2ClientOptions {
  baseUrl?: string; basePath?: string; accessToken?: string; tenantId?: string
  fetchImpl?: typeof fetch; locationLike?: BrowserLocationLike | null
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
    this.fetchFn = options.fetchImpl ?? centerFetch(() => this.getEndpointFn())
  }

  static fromCenterClient(client: HarnessCenterClient, fetchImpl?: typeof fetch): HarnessCenterM2Client {
    const m2 = new HarnessCenterM2Client({
      baseUrl: client.getEndpoint().origin, basePath: client.getEndpoint().basePath,
      accessToken: client.getAccessToken(), tenantId: client.getTenantId(), fetchImpl,
    })
    return Object.assign(m2, {
      getEndpointFn: () => client.getEndpoint(),
      getAccessTokenFn: () => client.getAccessToken(),
      getTenantIdFn: () => client.getTenantId(),
    })
  }

  listAgentPackages = (query: { scope?: string } = {}): Promise<M2.AgentPackageListResponse> => this.request("GET", `/packages/agents${buildQuery(query)}`)
  getAgentPackage = (name: string): Promise<M2.AgentPackageDetail> => this.request("GET", `/packages/agents/${enc(name)}`)
  validateAgentPackage = (manifest: M2.AgentPackageManifest | Record<string, unknown>): Promise<M2.PackageValidationResult> => this.request("POST", "/packages/agents/validate", manifest)
  installAgentPackage = (manifest: M2.AgentPackageManifest | Record<string, unknown>, idempotencyKey?: string): Promise<M2.AgentPackageInstallResponse> =>
    this.mutate("POST", "/packages/agents/install", manifest, "pkg_agent", idempotencyKey)

  listSquadPackages = (query: { scope?: string } = {}): Promise<M2.SquadPackageListResponse> => this.request("GET", `/packages/squads${buildQuery(query)}`)
  getSquadPackage = (name: string): Promise<M2.SquadPackageDetail> => this.request("GET", `/packages/squads/${enc(name)}`)
  validateSquadPackage = (manifest: M2.SquadPackageManifest | Record<string, unknown>): Promise<M2.PackageValidationResult> => this.request("POST", "/packages/squads/validate", manifest)
  installSquadPackage = (manifest: M2.SquadPackageManifest | Record<string, unknown>, idempotencyKey?: string): Promise<M2.SquadPackageInstallResponse> =>
    this.mutate("POST", "/packages/squads/install", manifest, "pkg_squad", idempotencyKey)

  matchDispatchCandidates = (query: M2.DispatchCandidateQuery = {}): Promise<M2.DispatchCandidatesResponse> =>
    this.request("GET", `/dispatch/candidates${buildQuery({
      scope: query.scope, agentId: query.agentId, squadId: query.squadId, targetNodeId: query.targetNodeId,
      requiredTags: query.requiredTags?.length ? query.requiredTags.join(",") : undefined,
      excludedNodeIds: query.excludedNodeIds?.length ? query.excludedNodeIds.join(",") : undefined,
      staleNodeThresholdMs: query.staleNodeThresholdMs,
    })}`)
  dispatchExecution = (req: M2.DispatchRequest, idempotencyKey?: string): Promise<M2.DispatchExecutionResponse> =>
    this.mutate("POST", "/dispatch", req, "dispatch", idempotencyKey)
  dispatchReview = (taskId: string, req: M2.ReviewDispatchRequest = {}, idempotencyKey?: string): Promise<M2.ReviewDispatchResponse> =>
    this.mutate("POST", `/tasks/${enc(taskId)}/dispatch-review`, req, "dispatch_rev", idempotencyKey)
  recoverExecution = (executionId: string, req: M2.RecoverExecutionRequest = {}, idempotencyKey?: string): Promise<M2.RecoverExecutionResponse> =>
    this.mutate("POST", `/executions/${enc(executionId)}/recover`, req, "recover_exec", idempotencyKey)
  recoverStaleDispatches = (req: M2.RecoverStaleRequest = {}, idempotencyKey?: string): Promise<M2.RecoverStaleResponse> =>
    this.mutate("POST", "/dispatch/recover", req, "recover_stale", idempotencyKey)

  queryPeerInbox = (query: M2.PeerInboxQuery = {}): Promise<M2.PeerInboxPage> =>
    this.request("GET", `/peers/inbox${buildQuery({
      recipient: query.recipient, recipientActorId: query.recipientActorId, status: query.status,
      correlationId: query.correlationId,
      includeExpired: typeof query.includeExpired === "boolean" ? String(query.includeExpired) : undefined,
      cursor: query.cursor || undefined, limit: query.limit,
    })}`)
  sendPeerMessage = (req: M2.PeerSendRequest, idempotencyKey?: string): Promise<M2.PeerSendResponse> =>
    this.mutate("POST", "/peers/messages", req, "peer_send", idempotencyKey)
  ackPeerMessage = (messageId: string, body: { tenantId?: string } = {}): Promise<M2.PeerAckResponse> =>
    this.request("POST", `/peers/messages/${enc(messageId)}/ack`, body)
  replyPeerMessage = (messageId: string, req: M2.PeerReplyRequest, idempotencyKey?: string): Promise<M2.PeerReplyResponse> =>
    this.mutate("POST", `/peers/messages/${enc(messageId)}/reply`, req, "peer_reply", idempotencyKey)

  private mutate<T>(method: string, path: string, body: unknown, idemPrefix: string, idempotencyKey?: string): Promise<T> {
    return this.request<T>(method, path, body, { idempotencyKey: idempotencyKey || generateIdempotencyKey(idemPrefix) })
  }
  private request<T>(method: string, path: string, body?: unknown, opts?: { idempotencyKey?: string }): Promise<T> {
    return sendCenterJson<T>(this.fetchFn, `${this.getEndpointFn().apiBaseUrl}${path}`, method, {
      body, token: this.getAccessTokenFn(), tenantId: this.getTenantIdFn(), idempotencyKey: opts?.idempotencyKey,
    })
  }
}

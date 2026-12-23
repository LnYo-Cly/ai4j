import {
  type BrowserLocationLike,
  type HarnessCenterClient,
  type ResolvedCenterEndpoint,
  generateIdempotencyKey,
  resolveCenterBaseUrl,
} from "./centerClient"
import type { HarnessCenterM2Client } from "./centerDispatchClient"
import { centerFetch } from "./centerTransport"
import { enc } from "./http"

export type ArtifactAvailabilityScope = "CENTER_PUBLISHED" | "REPO_REF" | "LOCAL_ONLY"
export type ReviewVerdict = "APPROVED" | "CHANGES_REQUESTED" | "DISMISSED"

export const ARTIFACT_REVIEW_ERROR_CODES = {
  SELF_REVIEW_FORBIDDEN: "SELF_REVIEW_FORBIDDEN",
  STALE_SUBMISSION_VERSION: "STALE_SUBMISSION_VERSION",
  GATE_UNSATISFIED: "GATE_UNSATISFIED",
  ARTIFACT_LOCAL_ONLY: "ARTIFACT_LOCAL_ONLY",
} as const

export interface ArtifactMetaRecord {
  artifactId: string
  scopeKey?: string | null; taskId?: string | null; executionId?: string | null
  submissionId?: string | null; submissionVersion?: number
  name: string; kind?: string; contentType?: string
  sizeBytes: number; sha256?: string | null; blobUri?: string | null
  availabilityScope: ArtifactAvailabilityScope; repoRef?: string | null
  downloadable: boolean; remediationHint?: string | null; remediationActions?: string[]
  createdBy?: unknown; createdAtEpochMs?: number; metadata?: Record<string, unknown>
}

export interface ArtifactDownloadResult {
  artifactId: string; bytes: Uint8Array; contentType: string
  etag?: string | null; sha256?: string | null
}

export interface ArtifactDiffChange {
  changeType?: string; artifactId: string; name: string
  beforeArtifactId?: string | null; afterArtifactId?: string | null
  fromSha256?: string | null; toSha256?: string | null
  beforeSha256?: string | null; afterSha256?: string | null
  fromSizeBytes: number; toSizeBytes: number
  beforeSizeBytes?: number; afterSizeBytes?: number
  availabilityScope: ArtifactAvailabilityScope
  beforeScope?: ArtifactAvailabilityScope | null; afterScope?: ArtifactAvailabilityScope | null
}

export interface SubmissionGitMetadata {
  prUrl?: string | null
  headCommitSha?: string | null
  baseCommitSha?: string | null
  ciStatus?: string | null
  mergeStateStatus?: string | null
}

export interface BinarySkippedArtifact {
  name?: string | null
  artifactId?: string | null
  changeType?: string | null
  contentType?: string | null
  reason?: string | null
}

export interface SubmissionDiffResponse {
  fromSubmissionId?: string | null; toSubmissionId: string
  fromVersion: number; toVersion: number
  addedArtifacts: ArtifactDiffChange[]; removedArtifacts: ArtifactDiffChange[]; changedArtifacts: ArtifactDiffChange[]
  diffText?: string | null; diffBlobId?: string | null
  diffDigest?: string | null
  truncated?: boolean
  truncationReasons?: string[]
  originalLineCount?: number
  originalByteCount?: number
  returnedLineCount?: number
  returnedByteCount?: number
  maxDiffLines?: number
  maxDiffBytes?: number
  binaryArtifactsSkipped?: BinarySkippedArtifact[]
  binarySkipped?: boolean
}

export interface GateCheckItem {
  gate: string; name?: string; category: string
  required: boolean; satisfied: boolean; status: string
  detail?: string | null; reason?: string | null; evidenceId?: string | null
}

export interface GateSummary {
  ready: boolean; requiredCount: number; satisfiedCount: number
  missingGates: string[]; failedGates: string[]; gates: GateCheckItem[]
}

export interface SubmissionVersionSummary {
  submissionId: string; submissionVersion: number; submissionDigest?: string | null
  isCurrentSubmission: boolean; supersededBySubmissionId?: string | null
  status: string; createdAtEpochMs?: number
}

export interface SubmissionActorLike {
  kind?: string; type?: string; id?: string; displayName?: string
}

export interface SubmissionReviewItem {
  reviewId: string; type?: string; submissionId: string; submissionDigest?: string | null
  reviewer?: SubmissionActorLike | string | null; verdict: ReviewVerdict | string
  findingsSummary?: string | null; rationale?: string | null; createdAtEpochMs?: number
}

export interface SubmissionConsentItem {
  consentId: string; submissionId: string; submissionDigest?: string | null
  consenter?: SubmissionActorLike | string | null; approver?: SubmissionActorLike | string | null
  approved: boolean; rationale?: string | null
  consentedAtEpochMs?: number; createdAtEpochMs?: number
}

export interface SubmissionDetailResponse {
  submissionId: string; taskId: string; executionId?: string | null; scopeKey?: string | null
  submissionVersion: number; submissionDigest?: string | null
  previousSubmissionId?: string | null; supersededBySubmissionId?: string | null
  submitter?: SubmissionActorLike | string | null
  completionClaim?: string | null; verificationNotes?: string | null; commitSha?: string | null
  treeHash?: string | null; diffDigest?: string | null
  prUrl?: string | null; headCommitSha?: string | null; baseCommitSha?: string | null
  ciStatus?: string | null; mergeStateStatus?: string | null
  gitMetadata?: SubmissionGitMetadata | null
  status: string; taskStatus?: string | null
  isCurrentSubmission: boolean; currentSubmissionId?: string | null; currentSubmissionVersion?: number
  reviews: SubmissionReviewItem[]; consents: SubmissionConsentItem[]; gateSummary: GateSummary
  artifacts: ArtifactMetaRecord[]; versions: SubmissionVersionSummary[]
  completed: boolean; completedAtEpochMs?: number | null
  autoMerged: boolean; autoPublished: boolean; createdAtEpochMs?: number
}

export interface SubmissionArtifactsResponse {
  submissionId: string; taskId: string; submissionVersion: number
  isCurrentSubmission: boolean; count: number; artifacts: ArtifactMetaRecord[]
}

export interface TaskReadbackResponse {
  taskId: string; status: string; taskStatus?: string | null
  submissionId?: string | null; currentSubmissionId?: string | null; currentSubmissionVersion?: number
  completed: boolean; completedAtEpochMs?: number | null; autoMerged: boolean; autoPublished: boolean
}

export interface TaskSubmissionsResponse extends TaskReadbackResponse {
  count: number; submissions: SubmissionVersionSummary[]
}

export interface CompleteTaskResponse {
  taskId: string; submissionId: string; submissionVersion?: number; submissionDigest?: string | null
  status: string; taskStatus?: string | null; completed: boolean; completedAtEpochMs?: number | null
  autoMerged: boolean; autoPublished: boolean; idempotentReplay?: boolean; gateSummary?: GateSummary
}

export interface UploadArtifactRequest {
  artifactId?: string; scopeKey?: string; taskId?: string; executionId?: string
  submissionId?: string; submissionVersion?: number
  name: string; kind?: string; contentType?: string
  contentBase64?: string; contentText?: string; sizeBytes?: number
  availabilityScope?: ArtifactAvailabilityScope; repoRef?: string
  remediationHint?: string; metadata?: Record<string, unknown>
}

export interface SubmitReviewRequest {
  verdict: ReviewVerdict; expectedSubmissionVersion?: number; submissionDigest?: string
  findingsSummary?: string; rationale?: string; executionReview?: boolean
}

export interface GrantConsentRequest {
  approved?: boolean; expectedSubmissionVersion?: number; submissionDigest?: string; rationale?: string
}

export interface CompleteTaskRequest {
  submissionId: string; expectedSubmissionVersion?: number; submissionDigest?: string
}

export interface ArtifactReviewErrorFields {
  status: number; code: string; message: string
  submittedVersion?: number; currentVersion?: number
  currentSubmissionId?: string; currentSubmissionDigest?: string
  missingGates?: string[]; failedGates?: string[]; gateSummary?: GateSummary
  remediationHint?: string; remediationActions?: string[]; artifactId?: string; raw?: unknown
}

export class ArtifactReviewApiError extends Error {
  readonly status: number; readonly code: string
  readonly submittedVersion?: number; readonly currentVersion?: number
  readonly currentSubmissionId?: string; readonly currentSubmissionDigest?: string
  readonly missingGates: string[]; readonly failedGates: string[]; readonly gateSummary?: GateSummary
  readonly remediationHint?: string; readonly remediationActions: string[]
  readonly artifactId?: string; readonly raw?: unknown

  constructor(fields: ArtifactReviewErrorFields) {
    super(fields.message)
    this.name = "ArtifactReviewApiError"
    this.status = fields.status; this.code = fields.code
    this.submittedVersion = fields.submittedVersion; this.currentVersion = fields.currentVersion
    this.currentSubmissionId = fields.currentSubmissionId; this.currentSubmissionDigest = fields.currentSubmissionDigest
    this.missingGates = fields.missingGates ?? []; this.failedGates = fields.failedGates ?? []
    this.gateSummary = fields.gateSummary; this.remediationHint = fields.remediationHint
    this.remediationActions = fields.remediationActions ?? []
    this.artifactId = fields.artifactId; this.raw = fields.raw
  }

  isSelfReviewForbidden(): boolean {
    return this.code === ARTIFACT_REVIEW_ERROR_CODES.SELF_REVIEW_FORBIDDEN || this.code === "AUTH_SELF_REVIEW_DENIED"
  }

  isStaleSubmissionVersion(): boolean {
    return this.code === ARTIFACT_REVIEW_ERROR_CODES.STALE_SUBMISSION_VERSION
  }

  isGateUnsatisfied(): boolean {
    return this.code === ARTIFACT_REVIEW_ERROR_CODES.GATE_UNSATISFIED
  }

  isArtifactLocalOnly(): boolean {
    return this.code === ARTIFACT_REVIEW_ERROR_CODES.ARTIFACT_LOCAL_ONLY
  }
}

export function isHostLocalPath(raw?: string | null): boolean {
  const s = (raw || "").trim()
  if (!s) return false
  if (s.toLowerCase().startsWith("file:")) return true
  if (/^[a-zA-Z]:[\\/]/.test(s)) return true
  if (s.startsWith("\\\\")) return true
  return s.startsWith("/") && !s.startsWith("/api/")
}

export function formatActorLabel(actor?: SubmissionActorLike | string | null): string {
  if (!actor) return "-"
  if (typeof actor === "string") return actor
  if (actor.displayName && actor.displayName.trim()) return actor.displayName.trim()
  const actorKind = actor.kind || actor.type
  if (actorKind && actor.id) return `${actorKind.toLowerCase()}:${actor.id}`
  return actor.id || "-"
}

export function formatShortDigest(digest?: string | null): string {
  if (!digest) return "-"
  const clean = digest.startsWith("sha256:") ? digest.slice(7) : digest
  return clean.length > 12 ? clean.slice(0, 12) : clean
}

export function parseArtifactReviewError(status: number, body: unknown, fallbackText = ""): ArtifactReviewApiError {
  const rec = (body && typeof body === "object" ? body : {}) as Record<string, unknown>
  const nested = (rec.error && typeof rec.error === "object" ? rec.error : {}) as Record<string, unknown>
  const rawCode = asStr(nested.code) || asStr(rec.errorCode) || `HTTP_${status}`
  const code = rawCode === "AUTH_SELF_REVIEW_DENIED" ? ARTIFACT_REVIEW_ERROR_CODES.SELF_REVIEW_FORBIDDEN : rawCode
  const message = asStr(nested.message) || asStr(rec.message) || fallbackText || `Request failed (${status})`
  return new ArtifactReviewApiError({
    status, code, message,
    submittedVersion: asNum(nested.submittedVersion ?? rec.submittedVersion),
    currentVersion: asNum(nested.currentVersion ?? rec.currentVersion),
    currentSubmissionId: asStr(nested.currentSubmissionId ?? rec.currentSubmissionId),
    currentSubmissionDigest: asStr(nested.currentSubmissionDigest ?? rec.currentSubmissionDigest),
    missingGates: asStrArray(nested.missingGates ?? rec.missingGates),
    failedGates: asStrArray(nested.failedGates ?? rec.failedGates),
    gateSummary: rec.gateSummary && typeof rec.gateSummary === "object"
      ? normalizeGateSummary(rec.gateSummary as Record<string, unknown>) : undefined,
    remediationHint: asStr(nested.remediationHint ?? rec.remediationHint),
    remediationActions: asStrArray(nested.remediationActions ?? rec.remediationActions),
    artifactId: asStr(nested.artifactId ?? rec.artifactId),
    raw: body,
  })
}

export interface ArtifactReviewClientOptions {
  baseUrl?: string; basePath?: string; accessToken?: string; tenantId?: string
  fetchImpl?: typeof fetch; locationLike?: BrowserLocationLike | null
}

interface M2RuntimeAccessor {
  getEndpointFn?: () => ResolvedCenterEndpoint
  getAccessTokenFn?: () => string
  getTenantIdFn?: () => string
  fetchFn?: typeof fetch
}

export class ArtifactReviewClient {
  private readonly getEndpointFn: () => ResolvedCenterEndpoint
  private readonly getAccessTokenFn: () => string
  private readonly getTenantIdFn: () => string
  private readonly fetchFn: typeof fetch

  constructor(options: ArtifactReviewClientOptions = {}) {
    const endpoint = resolveCenterBaseUrl(options.baseUrl, options.basePath, options.locationLike)
    const token = (options.accessToken || "").trim()
    const tenantId = (options.tenantId || "").trim()
    this.getEndpointFn = () => endpoint
    this.getAccessTokenFn = () => token
    this.getTenantIdFn = () => tenantId
    this.fetchFn = options.fetchImpl ?? centerFetch(() => this.getEndpointFn())
  }

  static fromCenterClient(client: HarnessCenterClient, fetchImpl?: typeof fetch): ArtifactReviewClient {
    const instance = new ArtifactReviewClient({
      baseUrl: client.getEndpoint().origin, basePath: client.getEndpoint().basePath,
      accessToken: client.getAccessToken(), tenantId: client.getTenantId(), fetchImpl,
    })
    return Object.assign(instance, {
      getEndpointFn: () => client.getEndpoint(),
      getAccessTokenFn: () => client.getAccessToken(),
      getTenantIdFn: () => client.getTenantId(),
    })
  }

  static fromM2Client(m2Client: HarnessCenterM2Client, fetchImpl?: typeof fetch): ArtifactReviewClient {
    const raw = m2Client as unknown as M2RuntimeAccessor
    const endpoint = typeof raw.getEndpointFn === "function" ? raw.getEndpointFn() : resolveCenterBaseUrl("", "/api/harness")
    const instance = new ArtifactReviewClient({
      baseUrl: endpoint.origin, basePath: endpoint.basePath,
      accessToken: typeof raw.getAccessTokenFn === "function" ? raw.getAccessTokenFn() : "",
      tenantId: typeof raw.getTenantIdFn === "function" ? raw.getTenantIdFn() : "",
      fetchImpl: fetchImpl ?? raw.fetchFn,
    })
    return Object.assign(instance, {
      getEndpointFn: typeof raw.getEndpointFn === "function" ? raw.getEndpointFn : () => endpoint,
      getAccessTokenFn: typeof raw.getAccessTokenFn === "function" ? raw.getAccessTokenFn : () => "",
      getTenantIdFn: typeof raw.getTenantIdFn === "function" ? raw.getTenantIdFn : () => "",
    })
  }

  uploadArtifact = (req: UploadArtifactRequest): Promise<ArtifactMetaRecord> =>
    this.requestJson("POST", "/artifacts/upload", req)

  getArtifactMeta = (artifactId: string): Promise<ArtifactMetaRecord> =>
    this.requestJson("GET", `/artifacts/${enc(artifactId)}/meta`)

  async downloadArtifactContent(artifactId: string): Promise<ArtifactDownloadResult> {
    const url = `${this.getEndpointFn().apiBaseUrl}/artifacts/${enc(artifactId)}/content`
    const res = await this.fetchFn(url, { method: "GET", headers: this.buildHeaders() })
    if (!res.ok) {
      const text = await res.text().catch(() => "")
      let parsed: unknown = null
      try { parsed = text ? JSON.parse(text) : null } catch { parsed = null }
      throw parseArtifactReviewError(res.status, parsed, res.statusText || text)
    }
    return {
      artifactId, bytes: new Uint8Array(await res.arrayBuffer()),
      contentType: res.headers.get("content-type") || "application/octet-stream",
      etag: res.headers.get("etag"), sha256: res.headers.get("x-ai4j-artifact-sha256"),
    }
  }

  listTaskSubmissions = (taskId: string): Promise<TaskSubmissionsResponse> =>
    this.requestJson("GET", `/tasks/${enc(taskId)}/submissions`)

  getTaskReadback = (taskId: string): Promise<TaskReadbackResponse> =>
    this.requestJson("GET", `/tasks/${enc(taskId)}`)

  getSubmission = async (submissionId: string): Promise<SubmissionDetailResponse> =>
    normalizeSubmissionDetail(await this.requestJson<Record<string, unknown>>("GET", `/submissions/${enc(submissionId)}`))

  listSubmissionArtifacts = (submissionId: string): Promise<SubmissionArtifactsResponse> =>
    this.requestJson("GET", `/submissions/${enc(submissionId)}/artifacts`)

  getSubmissionDiff = async (submissionId: string): Promise<SubmissionDiffResponse> =>
    normalizeSubmissionDiff(await this.requestJson<Record<string, unknown>>("GET", `/submissions/${enc(submissionId)}/diff`))

  submitTaskVersion = (
    taskId: string, req: Record<string, unknown>, idempotencyKey?: string,
  ): Promise<{ submissionId: string; submissionVersion: number; submissionDigest: string; previousSubmissionId?: string | null }> =>
    this.requestJson("POST", `/tasks/${enc(taskId)}/submit`, req, idempotencyKey || generateIdempotencyKey("submit"))

  submitReview = (
    submissionId: string, req: SubmitReviewRequest, idempotencyKey?: string,
  ): Promise<{ review: SubmissionReviewItem }> =>
    this.requestJson("POST", `/submissions/${enc(submissionId)}/reviews`, req, idempotencyKey || generateIdempotencyKey("review"))

  grantConsent = (
    submissionId: string, req: GrantConsentRequest, idempotencyKey?: string,
  ): Promise<{ consent: SubmissionConsentItem }> =>
    this.requestJson("POST", `/submissions/${enc(submissionId)}/consents`, req, idempotencyKey || generateIdempotencyKey("consent"))

  completeTask = async (
    taskId: string, req: CompleteTaskRequest, idempotencyKey?: string,
  ): Promise<CompleteTaskResponse> => {
    const raw = await this.requestJson<CompleteTaskResponse>(
      "POST", `/tasks/${enc(taskId)}/complete`, req, idempotencyKey || generateIdempotencyKey("complete"),
    )
    return raw.gateSummary ? { ...raw, gateSummary: normalizeGateSummary(raw.gateSummary as unknown as Record<string, unknown>) } : raw
  }

  dispatchReview = (
    taskId: string, body: { submissionId?: string; reviewerAgentId?: string; targetNodeId?: string; requiredTags?: string[]; strictNodeIsolation?: boolean; requireEligibleNode?: boolean; inputSummary?: string } = {},
    idempotencyKey?: string,
  ): Promise<{ reviewDispatch?: Record<string, unknown>; execution?: Record<string, unknown> | null; alreadyDispatched?: boolean }> =>
    this.requestJson("POST", `/tasks/${enc(taskId)}/dispatch-review`, body, idempotencyKey || generateIdempotencyKey("dispatch-review"))

  /**
   * Syncs the newest submission recorded for the task branch and re-dispatches independent review.
   * Never invents a local commit: it reads the authoritative Hub task submission list first.
   */
  syncLatestCommitAndResubmit = async (
    taskId: string, opts: { currentSubmissionId?: string | null; reviewerAgentId?: string } = {},
  ): Promise<{ submissionId: string; submissionVersion: number; alreadyDispatched: boolean; switchedVersion: boolean }> => {
    const res = await this.listTaskSubmissions(taskId)
    const list = res.submissions ?? []
    const latest = list[list.length - 1]
    const currentId = res.currentSubmissionId || opts.currentSubmissionId || latest?.submissionId || ""
    const target = list.find((s) => s.submissionId === currentId) || latest
    if (!target) throw new ArtifactReviewApiError({ status: 404, code: "SUBMISSION_NOT_FOUND", message: `No submission found for task ${taskId}` })
    const dispatch = await this.dispatchReview(taskId, {
      submissionId: target.submissionId,
      ...(opts.reviewerAgentId ? { reviewerAgentId: opts.reviewerAgentId } : {}),
      inputSummary: "Desktop requested sync of latest branch submission and independent re-review",
    })
    return {
      submissionId: target.submissionId,
      submissionVersion: target.submissionVersion,
      alreadyDispatched: Boolean(dispatch?.alreadyDispatched),
      switchedVersion: Boolean(opts.currentSubmissionId && target.submissionId !== opts.currentSubmissionId),
    }
  }

  private buildHeaders(idempotencyKey?: string, hasJsonBody = false): Record<string, string> {
    const headers: Record<string, string> = { Accept: "application/json" }
    const token = this.getAccessTokenFn()
    const tenantId = this.getTenantIdFn()
    if (token) headers.Authorization = `Bearer ${token}`
    if (tenantId) headers["X-Ai4j-Tenant-Id"] = tenantId
    if (idempotencyKey) headers["Idempotency-Key"] = idempotencyKey
    if (hasJsonBody) headers["Content-Type"] = "application/json"
    return headers
  }

  private async requestJson<T>(method: string, path: string, body?: unknown, idempotencyKey?: string): Promise<T> {
    const url = `${this.getEndpointFn().apiBaseUrl}${path}`
    const hasBody = body !== undefined && method !== "GET"
    const res = await this.fetchFn(url, {
      method, headers: this.buildHeaders(idempotencyKey, hasBody),
      body: hasBody ? JSON.stringify(body) : undefined,
    })
    const text = await res.text().catch(() => "")
    let parsed: unknown = null
    try { parsed = text ? JSON.parse(text) : null } catch { parsed = null }
    if (!res.ok) throw parseArtifactReviewError(res.status, parsed, res.statusText || text)
    return (parsed ?? {}) as T
  }
}

export function normalizeGateCheckItem(raw: Record<string, unknown>): GateCheckItem {
  const gateName = asStr(raw.name) || asStr(raw.gate) || ""
  const detail = asStr(raw.reason) ?? asStr(raw.detail) ?? null
  return {
    gate: gateName, name: gateName, category: asStr(raw.category) || "gate",
    required: raw.required !== false, satisfied: Boolean(raw.satisfied),
    status: asStr(raw.status) || (raw.satisfied ? "PASS" : "MISSING"),
    detail, reason: detail, evidenceId: asStr(raw.evidenceId) ?? null,
  }
}

export function normalizeGateSummary(raw?: Record<string, unknown> | null): GateSummary {
  const src = raw || {}
  const gates = Array.isArray(src.gates) ? src.gates.map((g) => normalizeGateCheckItem((g || {}) as Record<string, unknown>)) : []
  return {
    ready: Boolean(src.ready),
    requiredCount: asNum(src.requiredCount) ?? gates.length,
    satisfiedCount: asNum(src.satisfiedCount) ?? gates.filter((g) => g.satisfied).length,
    missingGates: asStrArray(src.missingGates), failedGates: asStrArray(src.failedGates), gates,
  }
}

export function normalizeConsentItem(raw: Record<string, unknown>): SubmissionConsentItem {
  const actor = (raw.consenter ?? raw.approver ?? null) as SubmissionActorLike | string | null
  const ts = asNum(raw.consentedAtEpochMs) ?? asNum(raw.createdAtEpochMs)
  return {
    consentId: asStr(raw.consentId) || "", submissionId: asStr(raw.submissionId) || "",
    submissionDigest: asStr(raw.submissionDigest) ?? null, consenter: actor, approver: actor,
    approved: Boolean(raw.approved), rationale: asStr(raw.rationale) ?? null,
    consentedAtEpochMs: ts, createdAtEpochMs: ts,
  }
}

export function normalizeArtifactDiffItem(raw: Record<string, unknown>): ArtifactDiffChange {
  const beforeScope = (asStr(raw.beforeScope) ?? null) as ArtifactAvailabilityScope | null
  const afterScope = (asStr(raw.afterScope) ?? null) as ArtifactAvailabilityScope | null
  const scope = afterScope || beforeScope || (asStr(raw.availabilityScope) as ArtifactAvailabilityScope) || "LOCAL_ONLY"
  const fromSize = asNum(raw.beforeSizeBytes) ?? asNum(raw.fromSizeBytes) ?? 0
  const toSize = asNum(raw.afterSizeBytes) ?? asNum(raw.toSizeBytes) ?? 0
  const fromSha = asStr(raw.beforeSha256) ?? asStr(raw.fromSha256) ?? null
  const toSha = asStr(raw.afterSha256) ?? asStr(raw.toSha256) ?? null
  return {
    changeType: asStr(raw.changeType),
    artifactId: asStr(raw.afterArtifactId) || asStr(raw.beforeArtifactId) || asStr(raw.artifactId) || asStr(raw.name) || "",
    name: asStr(raw.name) || asStr(raw.afterArtifactId) || asStr(raw.beforeArtifactId) || "",
    beforeArtifactId: asStr(raw.beforeArtifactId) ?? null, afterArtifactId: asStr(raw.afterArtifactId) ?? null,
    fromSha256: fromSha, toSha256: toSha, beforeSha256: fromSha, afterSha256: toSha,
    fromSizeBytes: fromSize, toSizeBytes: toSize, beforeSizeBytes: fromSize, afterSizeBytes: toSize,
    availabilityScope: scope, beforeScope, afterScope,
  }
}

function normalizeSubmissionDetail(raw: Record<string, unknown>): SubmissionDetailResponse {
  const consents = Array.isArray(raw.consents) ? raw.consents.map((c) => normalizeConsentItem((c || {}) as Record<string, unknown>)) : []
  const nestedMeta = raw.gitMetadata && typeof raw.gitMetadata === "object" ? (raw.gitMetadata as Record<string, unknown>) : {}
  const gitMetadata: SubmissionGitMetadata = {
    prUrl: asStr(nestedMeta.prUrl) ?? asStr(raw.prUrl) ?? null,
    headCommitSha: asStr(nestedMeta.headCommitSha) ?? asStr(raw.headCommitSha) ?? null,
    baseCommitSha: asStr(nestedMeta.baseCommitSha) ?? asStr(raw.baseCommitSha) ?? null,
    ciStatus: asStr(nestedMeta.ciStatus) ?? asStr(raw.ciStatus) ?? null,
    mergeStateStatus: asStr(nestedMeta.mergeStateStatus) ?? asStr(raw.mergeStateStatus) ?? null,
  }
  return {
    ...(raw as unknown as SubmissionDetailResponse),
    ...gitMetadata,
    gitMetadata,
    consents,
    gateSummary: normalizeGateSummary((raw.gateSummary || null) as Record<string, unknown> | null),
  }
}

function normalizeSubmissionDiff(raw: Record<string, unknown>): SubmissionDiffResponse {
  const mapList = (v: unknown) => Array.isArray(v) ? v.map((x) => normalizeArtifactDiffItem((x || {}) as Record<string, unknown>)) : []
  const binarySkipped = Array.isArray(raw.binaryArtifactsSkipped)
    ? raw.binaryArtifactsSkipped.map((x) => {
        const r = (x || {}) as Record<string, unknown>
        return { name: asStr(r.name) ?? null, artifactId: asStr(r.artifactId) ?? null, changeType: asStr(r.changeType) ?? null, contentType: asStr(r.contentType) ?? null, reason: asStr(r.reason) ?? null }
      })
    : []
  return {
    ...(raw as unknown as SubmissionDiffResponse),
    addedArtifacts: mapList(raw.addedArtifacts),
    removedArtifacts: mapList(raw.removedArtifacts),
    changedArtifacts: mapList(raw.changedArtifacts),
    truncated: raw.truncated === true,
    truncationReasons: asStrArray(raw.truncationReasons),
    originalLineCount: asNum(raw.originalLineCount),
    originalByteCount: asNum(raw.originalByteCount),
    returnedLineCount: asNum(raw.returnedLineCount),
    returnedByteCount: asNum(raw.returnedByteCount),
    maxDiffLines: asNum(raw.maxDiffLines),
    maxDiffBytes: asNum(raw.maxDiffBytes),
    binaryArtifactsSkipped: binarySkipped,
    binarySkipped: raw.binarySkipped === true || binarySkipped.length > 0,
  }
}

function asStr(v: unknown): string | undefined {
  return typeof v === "string" && v.trim() ? v.trim() : undefined
}

function asNum(v: unknown): number | undefined {
  return typeof v === "number" && Number.isFinite(v) ? v : undefined
}

function asStrArray(v: unknown): string[] {
  return Array.isArray(v) ? v.filter((x): x is string => typeof x === "string" && x.trim().length > 0) : []
}

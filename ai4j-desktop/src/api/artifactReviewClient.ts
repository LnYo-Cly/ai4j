import {
  type BrowserLocationLike,
  type HarnessCenterClient,
  type ResolvedCenterEndpoint,
  generateIdempotencyKey,
  resolveCenterBaseUrl,
} from "./centerClient"
import type { HarnessCenterM2Client } from "./centerM2Client"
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
  scopeKey?: string | null
  taskId?: string | null
  executionId?: string | null
  submissionId?: string | null
  submissionVersion?: number
  name: string
  kind?: string
  contentType?: string
  sizeBytes: number
  sha256?: string | null
  blobUri?: string | null
  availabilityScope: ArtifactAvailabilityScope
  repoRef?: string | null
  downloadable: boolean
  remediationHint?: string | null
  remediationActions?: string[]
  createdBy?: unknown
  createdAtEpochMs?: number
  metadata?: Record<string, unknown>
}

export interface ArtifactDownloadResult {
  artifactId: string
  bytes: Uint8Array
  contentType: string
  etag?: string | null
  sha256?: string | null
}

export interface ArtifactDiffChange {
  artifactId: string
  name: string
  fromSha256?: string | null
  toSha256?: string | null
  fromSizeBytes: number
  toSizeBytes: number
  availabilityScope: ArtifactAvailabilityScope
}

export interface SubmissionDiffResponse {
  fromSubmissionId?: string | null
  toSubmissionId: string
  fromVersion: number
  toVersion: number
  addedArtifacts: ArtifactDiffChange[]
  removedArtifacts: ArtifactDiffChange[]
  changedArtifacts: ArtifactDiffChange[]
  diffText?: string | null
  diffBlobId?: string | null
}

export interface GateCheckItem {
  gate: string
  category: string
  required: boolean
  satisfied: boolean
  status: string
  detail?: string | null
}

export interface GateSummary {
  ready: boolean
  requiredCount: number
  satisfiedCount: number
  missingGates: string[]
  failedGates: string[]
  gates: GateCheckItem[]
}

export interface SubmissionVersionSummary {
  submissionId: string
  submissionVersion: number
  submissionDigest?: string | null
  isCurrentSubmission: boolean
  supersededBySubmissionId?: string | null
  status: string
  createdAtEpochMs?: number
}

export interface SubmissionActorLike {
  type?: string
  id?: string
  displayName?: string
}

export interface SubmissionReviewItem {
  reviewId: string
  type?: string
  submissionId: string
  submissionDigest?: string | null
  reviewer?: SubmissionActorLike | string | null
  verdict: ReviewVerdict | string
  findingsSummary?: string | null
  rationale?: string | null
  createdAtEpochMs?: number
}

export interface SubmissionConsentItem {
  consentId: string
  submissionId: string
  submissionDigest?: string | null
  approver?: SubmissionActorLike | string | null
  approved: boolean
  rationale?: string | null
  createdAtEpochMs?: number
}

export interface SubmissionDetailResponse {
  submissionId: string
  taskId: string
  executionId?: string | null
  scopeKey?: string | null
  submissionVersion: number
  submissionDigest?: string | null
  previousSubmissionId?: string | null
  supersededBySubmissionId?: string | null
  submitter?: SubmissionActorLike | string | null
  completionClaim?: string | null
  verificationNotes?: string | null
  commitSha?: string | null
  status: string
  taskStatus?: string | null
  isCurrentSubmission: boolean
  currentSubmissionId?: string | null
  currentSubmissionVersion?: number
  reviews: SubmissionReviewItem[]
  consents: SubmissionConsentItem[]
  gateSummary: GateSummary
  artifacts: ArtifactMetaRecord[]
  versions: SubmissionVersionSummary[]
  completed: boolean
  completedAtEpochMs?: number | null
  autoMerged: boolean
  autoPublished: boolean
  createdAtEpochMs?: number
}

export interface SubmissionArtifactsResponse {
  submissionId: string
  taskId: string
  submissionVersion: number
  isCurrentSubmission: boolean
  count: number
  artifacts: ArtifactMetaRecord[]
}

export interface TaskReadbackResponse {
  taskId: string
  status: string
  taskStatus?: string | null
  submissionId?: string | null
  currentSubmissionId?: string | null
  currentSubmissionVersion?: number
  completed: boolean
  completedAtEpochMs?: number | null
  autoMerged: boolean
  autoPublished: boolean
}

export interface TaskSubmissionsResponse extends TaskReadbackResponse {
  count: number
  submissions: SubmissionVersionSummary[]
}

export interface CompleteTaskResponse {
  taskId: string
  submissionId: string
  submissionVersion?: number
  submissionDigest?: string | null
  status: string
  taskStatus?: string | null
  completed: boolean
  completedAtEpochMs?: number | null
  autoMerged: boolean
  autoPublished: boolean
  idempotentReplay?: boolean
  gateSummary?: GateSummary
}

export interface UploadArtifactRequest {
  artifactId?: string
  scopeKey?: string
  taskId?: string
  executionId?: string
  submissionId?: string
  submissionVersion?: number
  name: string
  kind?: string
  contentType?: string
  contentBase64?: string
  contentText?: string
  sizeBytes?: number
  availabilityScope?: ArtifactAvailabilityScope
  repoRef?: string
  remediationHint?: string
  metadata?: Record<string, unknown>
}

export interface SubmitReviewRequest {
  verdict: ReviewVerdict
  expectedSubmissionVersion?: number
  submissionDigest?: string
  findingsSummary?: string
  rationale?: string
  executionReview?: boolean
}

export interface GrantConsentRequest {
  approved?: boolean
  expectedSubmissionVersion?: number
  submissionDigest?: string
  rationale?: string
}

export interface CompleteTaskRequest {
  submissionId: string
  expectedSubmissionVersion?: number
  submissionDigest?: string
}

export interface ArtifactReviewErrorFields {
  status: number
  code: string
  message: string
  submittedVersion?: number
  currentVersion?: number
  currentSubmissionId?: string
  currentSubmissionDigest?: string
  missingGates?: string[]
  failedGates?: string[]
  gateSummary?: GateSummary
  remediationHint?: string
  remediationActions?: string[]
  artifactId?: string
  raw?: unknown
}

export class ArtifactReviewApiError extends Error {
  readonly status: number
  readonly code: string
  readonly submittedVersion?: number
  readonly currentVersion?: number
  readonly currentSubmissionId?: string
  readonly currentSubmissionDigest?: string
  readonly missingGates: string[]
  readonly failedGates: string[]
  readonly gateSummary?: GateSummary
  readonly remediationHint?: string
  readonly remediationActions: string[]
  readonly artifactId?: string
  readonly raw?: unknown

  constructor(fields: ArtifactReviewErrorFields) {
    super(fields.message)
    this.name = "ArtifactReviewApiError"
    this.status = fields.status
    this.code = fields.code
    this.submittedVersion = fields.submittedVersion
    this.currentVersion = fields.currentVersion
    this.currentSubmissionId = fields.currentSubmissionId
    this.currentSubmissionDigest = fields.currentSubmissionDigest
    this.missingGates = fields.missingGates ?? []
    this.failedGates = fields.failedGates ?? []
    this.gateSummary = fields.gateSummary
    this.remediationHint = fields.remediationHint
    this.remediationActions = fields.remediationActions ?? []
    this.artifactId = fields.artifactId
    this.raw = fields.raw
  }

  isSelfReviewForbidden(): boolean {
    return this.code === ARTIFACT_REVIEW_ERROR_CODES.SELF_REVIEW_FORBIDDEN
      || this.code === "AUTH_SELF_REVIEW_DENIED"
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
  if (s.startsWith("/") && !s.startsWith("/api/")) return true
  return false
}

export function formatActorLabel(actor?: SubmissionActorLike | string | null): string {
  if (!actor) return "-"
  if (typeof actor === "string") return actor
  if (actor.displayName && actor.displayName.trim()) return actor.displayName.trim()
  if (actor.type && actor.id) return `${actor.type.toLowerCase()}:${actor.id}`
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
  const code = rawCode === "AUTH_SELF_REVIEW_DENIED"
    ? ARTIFACT_REVIEW_ERROR_CODES.SELF_REVIEW_FORBIDDEN
    : rawCode
  const message = asStr(nested.message) || asStr(rec.message) || fallbackText || `Request failed (${status})`
  return new ArtifactReviewApiError({
    status,
    code,
    message,
    submittedVersion: asNum(nested.submittedVersion ?? rec.submittedVersion),
    currentVersion: asNum(nested.currentVersion ?? rec.currentVersion),
    currentSubmissionId: asStr(nested.currentSubmissionId ?? rec.currentSubmissionId),
    currentSubmissionDigest: asStr(nested.currentSubmissionDigest ?? rec.currentSubmissionDigest),
    missingGates: asStrArray(nested.missingGates ?? rec.missingGates),
    failedGates: asStrArray(nested.failedGates ?? rec.failedGates),
    gateSummary: (rec.gateSummary && typeof rec.gateSummary === "object" ? rec.gateSummary : undefined) as GateSummary | undefined,
    remediationHint: asStr(nested.remediationHint ?? rec.remediationHint),
    remediationActions: asStrArray(nested.remediationActions ?? rec.remediationActions),
    artifactId: asStr(nested.artifactId ?? rec.artifactId),
    raw: body,
  })
}

export interface ArtifactReviewClientOptions {
  baseUrl?: string
  basePath?: string
  accessToken?: string
  tenantId?: string
  fetchImpl?: typeof fetch
  locationLike?: BrowserLocationLike | null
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
    this.fetchFn = options.fetchImpl ?? globalThis.fetch.bind(globalThis)
  }

  static fromCenterClient(client: HarnessCenterClient, fetchImpl?: typeof fetch): ArtifactReviewClient {
    const instance = new ArtifactReviewClient({
      baseUrl: client.getEndpoint().origin,
      basePath: client.getEndpoint().basePath,
      accessToken: client.getAccessToken(),
      tenantId: client.getTenantId(),
      fetchImpl,
    })
    return Object.assign(instance, {
      getEndpointFn: () => client.getEndpoint(),
      getAccessTokenFn: () => client.getAccessToken(),
      getTenantIdFn: () => client.getTenantId(),
    })
  }

  static fromM2Client(m2Client: HarnessCenterM2Client, fetchImpl?: typeof fetch): ArtifactReviewClient {
    const raw = m2Client as unknown as M2RuntimeAccessor
    const endpoint = typeof raw.getEndpointFn === "function"
      ? raw.getEndpointFn()
      : resolveCenterBaseUrl("", "/api/harness")
    const instance = new ArtifactReviewClient({
      baseUrl: endpoint.origin,
      basePath: endpoint.basePath,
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
    const res = await this.fetchFn(url, {
      method: "GET",
      headers: this.buildHeaders(),
    })
    if (!res.ok) {
      const text = await res.text().catch(() => "")
      let parsed: unknown = null
      try {
        parsed = text ? JSON.parse(text) : null
      } catch {
        parsed = null
      }
      throw parseArtifactReviewError(res.status, parsed, res.statusText || text)
    }
    const buf = new Uint8Array(await res.arrayBuffer())
    return {
      artifactId,
      bytes: buf,
      contentType: res.headers.get("content-type") || "application/octet-stream",
      etag: res.headers.get("etag"),
      sha256: res.headers.get("x-ai4j-artifact-sha256"),
    }
  }

  listTaskSubmissions = (taskId: string): Promise<TaskSubmissionsResponse> =>
    this.requestJson("GET", `/tasks/${enc(taskId)}/submissions`)

  getTaskReadback = (taskId: string): Promise<TaskReadbackResponse> =>
    this.requestJson("GET", `/tasks/${enc(taskId)}`)

  getSubmission = (submissionId: string): Promise<SubmissionDetailResponse> =>
    this.requestJson("GET", `/submissions/${enc(submissionId)}`)

  listSubmissionArtifacts = (submissionId: string): Promise<SubmissionArtifactsResponse> =>
    this.requestJson("GET", `/submissions/${enc(submissionId)}/artifacts`)

  getSubmissionDiff = (submissionId: string): Promise<SubmissionDiffResponse> =>
    this.requestJson("GET", `/submissions/${enc(submissionId)}/diff`)

  submitTaskVersion = (
    taskId: string,
    req: Record<string, unknown>,
    idempotencyKey?: string,
  ): Promise<{ submissionId: string; submissionVersion: number; submissionDigest: string; previousSubmissionId?: string | null }> =>
    this.requestJson("POST", `/tasks/${enc(taskId)}/submit`, req, idempotencyKey || generateIdempotencyKey("submit"))

  submitReview = (
    submissionId: string,
    req: SubmitReviewRequest,
    idempotencyKey?: string,
  ): Promise<{ review: SubmissionReviewItem }> =>
    this.requestJson("POST", `/submissions/${enc(submissionId)}/reviews`, req, idempotencyKey || generateIdempotencyKey("review"))

  grantConsent = (
    submissionId: string,
    req: GrantConsentRequest,
    idempotencyKey?: string,
  ): Promise<{ consent: SubmissionConsentItem }> =>
    this.requestJson("POST", `/submissions/${enc(submissionId)}/consents`, req, idempotencyKey || generateIdempotencyKey("consent"))

  completeTask = (
    taskId: string,
    req: CompleteTaskRequest,
    idempotencyKey?: string,
  ): Promise<CompleteTaskResponse> =>
    this.requestJson("POST", `/tasks/${enc(taskId)}/complete`, req, idempotencyKey || generateIdempotencyKey("complete"))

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
      method,
      headers: this.buildHeaders(idempotencyKey, hasBody),
      body: hasBody ? JSON.stringify(body) : undefined,
    })
    const text = await res.text().catch(() => "")
    let parsed: unknown = null
    try {
      parsed = text ? JSON.parse(text) : null
    } catch {
      parsed = null
    }
    if (!res.ok) {
      throw parseArtifactReviewError(res.status, parsed, res.statusText || text)
    }
    return (parsed ?? {}) as T
  }
}

function asStr(v: unknown): string | undefined {
  return typeof v === "string" && v.trim() ? v.trim() : undefined
}

function asNum(v: unknown): number | undefined {
  return typeof v === "number" && Number.isFinite(v) ? v : undefined
}

function asStrArray(v: unknown): string[] {
  if (!Array.isArray(v)) return []
  return v.filter((x): x is string => typeof x === "string" && x.trim().length > 0)
}

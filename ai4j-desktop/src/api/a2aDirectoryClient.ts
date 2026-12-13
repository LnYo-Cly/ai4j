import { buildQuery, enc, normalizeBaseUrl, requestJson } from "./http"

export type A2aExpertShareMode = "DEFINITION_SHARE" | "REMOTE_A2A_INVOCATION"
export type A2aExpertServiceStatus = "ONLINE" | "PAUSED" | "OFFLINE"
export type A2aInvocationStatus = "QUEUED" | "RUNNING" | "COMPLETED" | "CANCELLED" | "CANCEL_REQUESTED" | "FAILED"
export type A2aCancelOutcomeKind = "cancelled" | "cancel_requested" | "already_completed"

export const A2A_DIRECTORY_ERROR_CODES = {
  SHARED_INSTANCE_FORBIDDEN: "SHARED_INSTANCE_FORBIDDEN",
  EXPERT_OFFLINE: "EXPERT_OFFLINE",
  GRANT_REVOKED: "GRANT_REVOKED",
  GRANT_EXPIRED: "GRANT_EXPIRED",
  GRANT_NOT_FOUND: "GRANT_NOT_FOUND",
  QUOTA_EXHAUSTED: "QUOTA_EXHAUSTED",
  CONCURRENCY_LIMIT_EXCEEDED: "CONCURRENCY_LIMIT_EXCEEDED",
  PAYLOAD_DIGEST_MISMATCH: "PAYLOAD_DIGEST_MISMATCH",
  CAPABILITY_FORBIDDEN: "CAPABILITY_FORBIDDEN",
  MONETARY_FIELD_FORBIDDEN: "MONETARY_FIELD_FORBIDDEN",
  IDEMPOTENCY_KEY_REQUIRED: "IDEMPOTENCY_KEY_REQUIRED",
  IDEMPOTENCY_PAYLOAD_MISMATCH: "IDEMPOTENCY_PAYLOAD_MISMATCH",
  SERVICE_NOT_FOUND: "SERVICE_NOT_FOUND",
  SERVICE_OWNER_REQUIRED: "SERVICE_OWNER_REQUIRED",
  INVOCATION_NOT_FOUND: "INVOCATION_NOT_FOUND",
  INVOCATION_FORBIDDEN: "INVOCATION_FORBIDDEN",
  INVOCATION_ALREADY_TERMINAL: "INVOCATION_ALREADY_TERMINAL",
  DEFINITION_SHARE_NOT_INVOKABLE: "DEFINITION_SHARE_NOT_INVOKABLE",
  PROJECT_MEMBERSHIP_REQUIRED: "PROJECT_MEMBERSHIP_REQUIRED",
} as const

export interface A2aExpertServiceRecord {
  serviceId: string
  tenantId: string
  ownerPrincipalId: string
  name: string
  description: string
  shareMode: A2aExpertShareMode
  status: A2aExpertServiceStatus
  executionHost: string
  endpointUrl?: string
  allowedTools: string[]
  sharedRuntimeInstanceEnabled: boolean
  createdAtEpochMs: number
  updatedAtEpochMs: number
  lastHeartbeatAtEpochMs: number
}

export interface A2aExpertGrantRecord {
  grantId: string
  serviceId: string
  tenantId: string
  issuerPrincipalId: string
  granteePrincipalId?: string
  projectId?: string
  expiresAtEpochMs: number
  dailyCallLimit: number
  dailyCallsUsed: number
  remainingDailyCalls: number
  maxConcurrency: number
  activeConcurrency: number
  maxDurationSeconds: number
  quotaGroupLabel: string
  allowSharedRuntimeInstance: boolean
  revoked: boolean
  revokedAtEpochMs?: number
  revokeReason?: string
  createdAtEpochMs: number
}

export interface A2aCancelOutcome {
  invocationId: string
  remoteTaskId: string
  outcome: A2aCancelOutcomeKind
  previousStatus: string
  currentStatus: string
}

export interface A2aExpertInvocationRecord {
  invocationId: string
  serviceId: string
  grantId: string
  tenantId: string
  callerPrincipalId: string
  projectId?: string
  taskId: string
  executionId: string
  remoteTaskId: string
  idempotencyKey: string
  status: A2aInvocationStatus
  executionHost: string
  payloadDigest: string
  requestedTools: string[]
  scheduleOnProviderRuntimeInstance: boolean
  parentTaskAutoCompleted: false
  resultSummary?: string
  errorCode?: string
  errorMessage?: string
  createdAtEpochMs: number
  updatedAtEpochMs: number
  completedAtEpochMs?: number
}

export interface PublishA2aServiceRequest {
  serviceId?: string
  name: string
  description?: string
  shareMode: A2aExpertShareMode
  executionHost: string
  endpointUrl?: string
  allowedTools: string[]
  sharedRuntimeInstanceEnabled?: boolean
}

export interface CreateA2aGrantRequest {
  granteePrincipalId?: string
  projectId?: string
  expiresAtEpochMs?: number
  ttlSeconds?: number
  dailyCallLimit: number
  maxConcurrency: number
  maxDurationSeconds: number
  quotaGroupLabel: string
  allowSharedRuntimeInstance?: boolean
}

export interface CreateA2aInvocationRequest {
  serviceId: string
  grantId?: string
  projectId?: string
  taskId: string
  executionId: string
  remoteTaskId?: string
  frozenPayload: string
  payloadDigest: string
  requestedTools?: string[]
  scheduleOnProviderRuntimeInstance?: boolean
  initialStatus?: "QUEUED" | "RUNNING"
}

export interface A2aInvocationResponse {
  invocation: A2aExpertInvocationRecord
  idempotentReplay: boolean
  parentTaskAutoCompleted: false
  quotaGroupLabel?: string
  dailyCallLimit?: number
  dailyCallsUsed?: number
  remainingDailyCalls?: number
  maxConcurrency?: number
  activeConcurrency?: number
  cancelOutcome?: A2aCancelOutcome
}

export interface A2aRevokeGrantResponse {
  grant: A2aExpertGrantRecord
  revoked: boolean
  revokedAtEpochMs: number
  cancelOutcomes: A2aCancelOutcome[]
}

export interface SanitizedAttachmentInput {
  id: string
  name: string
  mimeType?: string
  sanitizedPreview: string
}

export interface FreezePayloadInput {
  serviceId: string
  query: string
  executionPlan: string[]
  attachments: SanitizedAttachmentInput[]
  requestedTools?: string[]
}

export interface FrozenSanitizedPayload {
  frozenPayload: string
  frozenBytes: Uint8Array
  payloadDigest: string
  byteLength: number
  redactedCount: number
}

export class A2aDirectoryApiError extends Error {
  status: number
  errorCode: string
  silentlyRerouted?: boolean
  details?: Record<string, unknown>

  constructor(status: number, errorCode: string, message: string, details?: Record<string, unknown>) {
    super(message)
    this.name = "A2aDirectoryApiError"
    this.status = status
    this.errorCode = errorCode
    this.silentlyRerouted = typeof details?.silentlyRerouted === "boolean" ? details.silentlyRerouted : undefined
    this.details = details
  }
}

const SECRET_PATTERNS: ReadonlyArray<RegExp> = [
  /\bBearer\s+[A-Za-z0-9._~+/-]+=*/gi,
  /\bsk-(?:proj-|ant-)?[A-Za-z0-9_-]{16,}\b/g,
  /\b(?:password|passwd|secret|api[_-]?key|token)\s*[:=]\s*[^\s,;'"`]+/gi,
]

export function sanitizeSensitiveText(raw: string): { text: string; redactedCount: number } {
  let text = raw
  let redactedCount = 0
  for (const pattern of SECRET_PATTERNS) {
    text = text.replace(pattern, () => {
      redactedCount += 1
      return "[REDACTED]"
    })
  }
  return { text, redactedCount }
}

// Pure FIPS 180-4 SHA-256 fallback so frozen-payload digests work identically in Bun, happy-dom, and browsers.
const SHA256_K = new Uint32Array([
  0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
  0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
  0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
  0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
  0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
  0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
  0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
  0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2,
])

function rotr(value: number, bits: number): number {
  return (value >>> bits) | (value << (32 - bits))
}

export function sha256HexBytes(bytes: Uint8Array): string {
  const bitLen = bytes.length * 8
  const paddedLen = Math.ceil((bytes.length + 9) / 64) * 64
  const padded = new Uint8Array(paddedLen)
  padded.set(bytes)
  padded[bytes.length] = 0x80
  const view = new DataView(padded.buffer)
  view.setUint32(paddedLen - 8, Math.floor(bitLen / 0x100000000), false)
  view.setUint32(paddedLen - 4, bitLen >>> 0, false)

  let h0 = 0x6a09e667
  let h1 = 0xbb67ae85
  let h2 = 0x3c6ef372
  let h3 = 0xa54ff53a
  let h4 = 0x510e527f
  let h5 = 0x9b05688c
  let h6 = 0x1f83d9ab
  let h7 = 0x5be0cd19
  const w = new Uint32Array(64)

  for (let offset = 0; offset < paddedLen; offset += 64) {
    for (let i = 0; i < 16; i++) w[i] = view.getUint32(offset + i * 4, false)
    for (let i = 16; i < 64; i++) {
      const s0 = rotr(w[i - 15], 7) ^ rotr(w[i - 15], 18) ^ (w[i - 15] >>> 3)
      const s1 = rotr(w[i - 2], 17) ^ rotr(w[i - 2], 19) ^ (w[i - 2] >>> 10)
      w[i] = (w[i - 16] + s0 + w[i - 7] + s1) >>> 0
    }
    let a = h0, b = h1, c = h2, d = h3, e = h4, f = h5, g = h6, h = h7
    for (let i = 0; i < 64; i++) {
      const S1 = rotr(e, 6) ^ rotr(e, 11) ^ rotr(e, 25)
      const ch = (e & f) ^ (~e & g)
      const t1 = (h + S1 + ch + SHA256_K[i] + w[i]) >>> 0
      const S0 = rotr(a, 2) ^ rotr(a, 13) ^ rotr(a, 22)
      const maj = (a & b) ^ (a & c) ^ (b & c)
      const t2 = (S0 + maj) >>> 0
      h = g; g = f; f = e; e = (d + t1) >>> 0; d = c; c = b; b = a; a = (t1 + t2) >>> 0
    }
    h0 = (h0 + a) >>> 0; h1 = (h1 + b) >>> 0; h2 = (h2 + c) >>> 0; h3 = (h3 + d) >>> 0
    h4 = (h4 + e) >>> 0; h5 = (h5 + f) >>> 0; h6 = (h6 + g) >>> 0; h7 = (h7 + h) >>> 0
  }
  return [h0, h1, h2, h3, h4, h5, h6, h7].map((n) => n.toString(16).padStart(8, "0")).join("")
}

export function sha256HexSync(utf8: string): string {
  return sha256HexBytes(new TextEncoder().encode(utf8))
}

async function computeSha256Hex(bytes: Uint8Array): Promise<string> {
  const subtle = typeof globalThis !== "undefined" ? globalThis.crypto?.subtle : undefined
  if (subtle && typeof subtle.digest === "function") {
    try {
      const copy = new Uint8Array(bytes.byteLength)
      copy.set(bytes)
      const buf = await subtle.digest("SHA-256", copy.buffer)
      return Array.from(new Uint8Array(buf), (b) => b.toString(16).padStart(2, "0")).join("")
    } catch {
      // Fallback to pure-TS SHA-256 below
    }
  }
  return sha256HexBytes(bytes)
}

/**
 * Pure synchronous deterministic frozen-payload builder for T21 confirmation (zero stale async window):
 * snapshots and desensitizes query, execution plan, and selected attachments into an immutable UTF-8
 * byte stream with real SHA-256 `payloadDigest`, eliminating TOCTOU drift.
 */
export function freezeSanitizedPayloadSync(input: FreezePayloadInput): FrozenSanitizedPayload {
  let redactedCount = 0
  const cleanQuery = sanitizeSensitiveText(input.query.trim())
  redactedCount += cleanQuery.redactedCount

  const cleanPlan = input.executionPlan
    .map((step) => step.trim())
    .filter(Boolean)
    .map((step) => {
      const s = sanitizeSensitiveText(step)
      redactedCount += s.redactedCount
      return s.text
    })

  const cleanAttachments = input.attachments.map((att) => {
    const preview = sanitizeSensitiveText(att.sanitizedPreview)
    redactedCount += preview.redactedCount
    return {
      id: att.id,
      name: att.name,
      mimeType: att.mimeType || "text/plain",
      sanitizedPreview: preview.text,
    }
  })

  const canonical = {
    serviceId: input.serviceId.trim(),
    query: cleanQuery.text,
    executionPlan: cleanPlan,
    attachments: cleanAttachments,
    requestedTools: [...(input.requestedTools ?? [])].map((tool) => tool.trim()).filter(Boolean),
  }

  const frozenPayload = JSON.stringify(canonical)
  const frozenBytes = new TextEncoder().encode(frozenPayload)
  const hex = sha256HexBytes(frozenBytes)
  return {
    frozenPayload,
    frozenBytes,
    payloadDigest: `sha256:${hex}`,
    byteLength: frozenBytes.byteLength,
    redactedCount,
  }
}

export async function freezeSanitizedPayload(input: FreezePayloadInput): Promise<FrozenSanitizedPayload> {
  const syncResult = freezeSanitizedPayloadSync(input)
  const hex = await computeSha256Hex(syncResult.frozenBytes)
  return {
    ...syncResult,
    payloadDigest: `sha256:${hex}`,
  }
}

export function createDefaultA2aDirectoryClient(): A2aDirectoryClient {
  let baseUrl = "/api/harness"
  let token = ""
  let tenantId: string | undefined
  if (typeof window !== "undefined") {
    try {
      const rawProfile = window.localStorage.getItem("ai4j_center_profile")
      if (rawProfile) {
        const parsed = JSON.parse(rawProfile) as { baseUrl?: string; token?: string; tenantId?: string }
        if (parsed.baseUrl) baseUrl = parsed.baseUrl
        if (parsed.token) token = parsed.token
        if (parsed.tenantId) tenantId = parsed.tenantId
      }
      if (!token) {
        token = (window.localStorage.getItem("ai4j_studio_device_token") || "").trim()
      }
    } catch {
      // Fallback to same-origin /api/harness
    }
  }
  return new A2aDirectoryClient({ baseUrl, token, tenantId })
}

export interface A2aDirectoryClientOptions {
  baseUrl?: string
  token?: string
  tenantId?: string
  fetchImpl?: typeof fetch
}

export class A2aDirectoryClient {
  private readonly baseUrl: string
  private readonly token: string
  private readonly tenantId?: string
  private readonly fetchImpl?: typeof fetch

  constructor(opts: A2aDirectoryClientOptions = {}) {
    this.baseUrl = normalizeBaseUrl(opts.baseUrl, "/api/harness")
    this.token = (opts.token ?? "").trim()
    this.tenantId = opts.tenantId?.trim() || undefined
    this.fetchImpl = opts.fetchImpl
  }

  private headers(extra?: Record<string, string>): Record<string, string> {
    return {
      ...(this.token ? { Authorization: `Bearer ${this.token}` } : {}),
      ...(this.tenantId ? { "X-Harness-Tenant": this.tenantId } : {}),
      ...(extra ?? {}),
    }
  }

  private request<T>(method: string, path: string, body?: unknown, extraHeaders?: Record<string, string>): Promise<T> {
    return requestJson<T>(`${this.baseUrl}${path}`, {
      method,
      headers: this.headers(extraHeaders),
      body,
      fetchImpl: this.fetchImpl,
      onHttpError: (status, parsed, rawText, statusText) => {
        const obj = parsed && typeof parsed === "object" ? (parsed as Record<string, unknown>) : undefined
        const code = typeof obj?.errorCode === "string"
          ? obj.errorCode
          : typeof obj?.code === "string"
            ? obj.code
            : `HTTP_${status}`
        const message = typeof obj?.message === "string"
          ? obj.message
          : typeof obj?.error === "string"
            ? obj.error
            : rawText.trim() || statusText
        return new A2aDirectoryApiError(status, code, message, obj)
      },
    })
  }

  publishService(req: PublishA2aServiceRequest): Promise<{ service: A2aExpertServiceRecord }> {
    return this.request("POST", "/a2a/services", req)
  }

  listServices(params?: { shareMode?: A2aExpertShareMode; status?: A2aExpertServiceStatus }): Promise<{
    tenantId: string
    count: number
    services: A2aExpertServiceRecord[]
  }> {
    return this.request("GET", `/a2a/services${buildQuery(params)}`)
  }

  pauseService(serviceId: string): Promise<{ service: A2aExpertServiceRecord }> {
    return this.request("POST", `/a2a/services/${enc(serviceId)}/pause`, {})
  }

  offlineService(serviceId: string): Promise<{ service: A2aExpertServiceRecord }> {
    return this.request("POST", `/a2a/services/${enc(serviceId)}/offline`, {})
  }

  heartbeatService(serviceId: string, body: { online?: boolean; resume?: boolean } = {}): Promise<{ service: A2aExpertServiceRecord }> {
    return this.request("POST", `/a2a/services/${enc(serviceId)}/heartbeat`, body)
  }

  createGrant(serviceId: string, req: CreateA2aGrantRequest): Promise<{ grant: A2aExpertGrantRecord }> {
    return this.request("POST", `/a2a/services/${enc(serviceId)}/grants`, req)
  }

  listGrants(serviceId: string): Promise<{ serviceId: string; count: number; grants: A2aExpertGrantRecord[] }> {
    return this.request("GET", `/a2a/services/${enc(serviceId)}/grants`)
  }

  revokeGrant(serviceId: string, grantId: string, reason?: string): Promise<A2aRevokeGrantResponse> {
    return this.request("POST", `/a2a/services/${enc(serviceId)}/grants/${enc(grantId)}/revoke`, reason ? { reason } : {})
  }

  createInvocation(req: CreateA2aInvocationRequest, idempotencyKey: string): Promise<A2aInvocationResponse> {
    return this.request("POST", "/a2a/invocations", req, { "Idempotency-Key": idempotencyKey })
  }

  getInvocation(invocationId: string): Promise<A2aInvocationResponse> {
    return this.request("GET", `/a2a/invocations/${enc(invocationId)}`)
  }

  cancelInvocation(invocationId: string, reason?: string): Promise<A2aInvocationResponse> {
    return this.request("POST", `/a2a/invocations/${enc(invocationId)}/cancel`, reason ? { reason } : {})
  }

  completeInvocation(invocationId: string, resultSummary: string): Promise<A2aInvocationResponse> {
    return this.request("POST", `/a2a/invocations/${enc(invocationId)}/complete`, { resultSummary })
  }
}

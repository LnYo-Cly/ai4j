/**
 * Shared DTOs, SSE frame parser, and structured API error types for the
 * OpenTUI Harness Center Control Plane client (`TuiCenterClient`).
 */

export interface TuiAuthCapabilityManifest {
  providerId: string
  displayName: string
  authMode: "LOCAL_SINGLE_OWNER" | "PASSWORD_TOKEN" | "OIDC_SSO" | "NODE_TOKEN" | string
  loginSupported: boolean
  logoutSupported: boolean
  tokenRevocationSupported: boolean
  directorySupported: boolean
  multiTenantSupported: boolean
  interactiveLoginUrl?: string | null
  issuer?: string | null
  loginFields: string[]
  metadata: Record<string, unknown>
}

export interface TuiAuthMethodsDiscovery {
  methods: TuiAuthCapabilityManifest[]
  multiTenant: boolean
  minEdgeProtocolVersion: number
  currentEdgeProtocolVersion: number
}

export interface TuiAuthPrincipal {
  principalId: string
  tenantId: string
  displayName: string
  email?: string | null
  departmentId?: string | null
  nodeId?: string | null
  authProvider?: string | null
  roles: string[]
}

export interface TuiAuthSession {
  principal: TuiAuthPrincipal
  accessToken: string
  tokenType: string
  sessionId?: string | null
  issuedAtEpochMs?: number
  expiresAtEpochMs?: number
}

export interface TuiCursorPage<T> {
  items: T[]
  nextCursor: string | null
  hasMore: boolean
  totalCount?: number
}

export interface TuiCenterWork {
  workId: string
  scopeKey?: string | null
  title: string
  goal?: string | null
  status: string
  version?: number
}

export interface TuiCenterTask {
  taskId: string
  workId?: string | null
  scopeKey?: string | null
  title: string
  goal?: string | null
  status: string
  blockedReason?: string | null
  lastExecutionId?: string | null
  submissionId?: string | null
  targetNodeId?: string | null
  version?: number
  budgetUsage?: {
    totalTokens?: number
    circuitBroken?: boolean
    trippedReason?: string | null
  } | null
}

export interface TuiCenterExecution {
  executionId: string
  parentExecutionId?: string | null
  taskId: string
  scopeKey?: string | null
  status: string
  attempt?: number
  workerId?: string | null
  leaseId?: string | null
  fencingToken?: number
  assignedNodeId?: string | null
  targetNodeId?: string | null
  requiredTags?: string[]
  targetModel?: string | null
  priority?: number
  error?: string | null
  executionKind?: "IMPLEMENTATION" | "REVIEW" | string | null
  agentId?: string | null
  squadId?: string | null
  reviewSubmissionId?: string | null
  reviewSubmissionDigest?: string | null
  excludedActors?: string[]
  excludedNodeIds?: string[]
  version?: number
}

export interface TuiCenterAgendaItem {
  itemId: string
  kind: string
  scopeKey?: string | null
  taskId?: string | null
  executionId?: string | null
  submissionId?: string | null
  escalationId?: string | null
  title?: string | null
  question?: string | null
  recommend?: string | null
  reason?: string | null
  options?: string[]
  status?: string | null
}

export interface TuiSupervisoryAgenda {
  actorId: string
  scopeKey?: string | null
  awaitingRuling: TuiCenterAgendaItem[]
  answeredPendingFollowUp: TuiCenterAgendaItem[]
}

export interface TuiFleetNode {
  nodeId: string
  displayName?: string | null
  status: string
  protocolVersion?: string | null
  activeExecutions?: number
  maxConcurrentExecutions?: number
  tags?: string[]
}

export interface TuiCenterSseFrame {
  tenantId: string
  seq: number
  eventId: string
  entityType?: string | null
  entityId?: string | null
  eventType: string
  entityVersion?: number
  writerEpoch?: number
  timestampEpochMs?: number
  payload: Record<string, unknown>
}

export type TuiSseStatus = "disconnected" | "connecting" | "connected" | "reconnecting"

export interface DeviceCodeStartResult {
  mode: "device_code" | "interactive_url"
  providerId: string
  verificationUri: string
  verificationUriComplete?: string
  userCode?: string
  deviceCode?: string
  intervalSec?: number
  expiresInSec?: number
  tokenEndpoint?: string
}

export class TuiCenterApiError extends Error {
  readonly status: number
  readonly errorCode: string
  readonly upgradeGuidance?: string
  readonly minEdgeProtocolVersion?: number

  constructor(
    status: number,
    payload: {
      errorCode?: string
      message?: string
      upgradeGuidance?: string
      minEdgeProtocolVersion?: number
    },
    fallback?: string,
  ) {
    const code = payload.errorCode || `HTTP_${status}`
    super(payload.message || fallback || code)
    this.name = "TuiCenterApiError"
    this.status = status
    this.errorCode = code
    this.upgradeGuidance = payload.upgradeGuidance
    this.minEdgeProtocolVersion = payload.minEdgeProtocolVersion
  }
}

const HIGHLIGHTED_TUI_CONFLICT_CODES = new Set<string>([
  "NO_ELIGIBLE_NODE",
  "SELF_REVIEW_FORBIDDEN",
  "AUTH_SELF_REVIEW_DENIED",
  "SELF_REVIEW_DENIED",
  "EPOCH_FENCED",
  "STALE_READ_SET",
  "RECOVERY_PRECONDITION_FAILED",
  "EXECUTION_LEASE_STILL_ACTIVE",
  "EXECUTION_NOT_RECOVERABLE",
  "ZERO_CREDENTIAL_VIOLATION",
  "PROTOCOL_VERSION_UNSUPPORTED",
  "IDEMPOTENCY_KEY_CONFLICT",
  "NODE_PENDING_APPROVAL",
  "NODE_DRAINING",
])

export function isTuiConflictErrorCode(code: string | undefined | null): boolean {
  return Boolean(code && HIGHLIGHTED_TUI_CONFLICT_CODES.has(code))
}

export function parseTuiCenterApiError(
  status: number,
  body: unknown,
  fallback?: string,
): TuiCenterApiError {
  if (body && typeof body === "object") {
    const rec = body as Record<string, unknown>
    const errorCode =
      typeof rec.errorCode === "string"
        ? rec.errorCode
        : typeof rec.code === "string"
          ? rec.code
          : undefined
    return new TuiCenterApiError(
      status,
      {
        errorCode,
        message: typeof rec.message === "string" ? rec.message : undefined,
        upgradeGuidance: typeof rec.upgradeGuidance === "string" ? rec.upgradeGuidance : undefined,
        minEdgeProtocolVersion:
          typeof rec.minEdgeProtocolVersion === "number" ? rec.minEdgeProtocolVersion : undefined,
      },
      fallback,
    )
  }
  return new TuiCenterApiError(status, {}, typeof body === "string" ? body : fallback)
}

export function drainTuiSseBuffer(raw: string): {
  events: Array<{ id?: string; event: string; data: string }>
  remainder: string
} {
  const normalized = raw.replace(/\r\n/g, "\n")
  const chunks = normalized.split("\n\n")
  const remainder = chunks.pop() ?? ""
  const events: Array<{ id?: string; event: string; data: string }> = []
  for (const chunk of chunks) {
    if (!chunk.trim()) continue
    let id: string | undefined
    let event = "harness.event"
    const dataLines: string[] = []
    for (const line of chunk.split("\n")) {
      if (!line || line.startsWith(":")) continue
      const idx = line.indexOf(":")
      const field = idx >= 0 ? line.slice(0, idx).trim() : line.trim()
      let val = idx >= 0 ? line.slice(idx + 1) : ""
      if (val.startsWith(" ")) val = val.slice(1)
      if (field === "id") id = val
      else if (field === "event") event = val || "harness.event"
      else if (field === "data") dataLines.push(val)
    }
    if (dataLines.length > 0) events.push({ id, event, data: dataLines.join("\n") })
  }
  return { events, remainder }
}

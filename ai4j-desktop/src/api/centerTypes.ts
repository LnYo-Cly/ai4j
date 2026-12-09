/**
 * Canonical DTOs, Auth Capability Manifests, Cursor Pagination, SSE Event Envelopes,
 * Multi-Profile configuration, and structured Conflict Error types for the AI4J
 * Harness Center Control Plane (`HarnessCenterController`).
 *
 * Pure types + error normalization only; MUST NOT import UI components.
 */

export type CenterAuthMode =
  | "LOCAL_SINGLE_OWNER"
  | "PASSWORD_TOKEN"
  | "OIDC_SSO"
  | "NODE_TOKEN"
  | string

export interface AuthCapabilityManifest {
  providerId: string
  displayName: string
  authMode: CenterAuthMode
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

export interface AuthMethodsDiscoveryResponse {
  methods: AuthCapabilityManifest[]
  multiTenant: boolean
  minEdgeProtocolVersion: number
  currentEdgeProtocolVersion: number
}

export interface CenterAuthPrincipal {
  principalId: string
  tenantId: string
  displayName: string
  username?: string | null
  email?: string | null
  departmentId?: string | null
  departmentPath?: string | null
  departmentIds?: string[]
  principalType?: string | null
  nodeId?: string | null
  authProvider?: string | null
  roles: string[]
  scopes?: string[]
  attributes?: Record<string, unknown>
  authenticatedAtEpochMs?: number
  expiresAtEpochMs?: number
}

export interface CenterAuthSession {
  principal: CenterAuthPrincipal
  accessToken: string
  tokenType: string
  sessionId?: string | null
  issuedAtEpochMs?: number
  expiresAtEpochMs?: number
  metadata?: Record<string, unknown>
}

export interface CenterDepartmentInfo {
  departmentId: string
  tenantId?: string
  name: string
  path?: string | null
  parentDepartmentId?: string | null
  metadata?: Record<string, unknown>
}

export interface CenterDepartmentsResponse {
  tenantId: string
  departments: CenterDepartmentInfo[]
}

export interface CenterLoginPayload {
  providerId?: string
  type?: string
  tenantId?: string
  username?: string
  password?: string
  token?: string
  deviceId?: string
  attributes?: Record<string, unknown>
}

export interface CursorPage<T> {
  items: T[]
  nextCursor: string | null
  hasMore: boolean
  totalCount?: number
}

export interface CenterBudgetPolicy {
  maxTokens?: number
  maxCostUsd?: number
  maxToolCalls?: number
  maxWallTimeMs?: number
  maxConsecutiveFailures?: number
  escalationTargetActorId?: string | null
}

export interface CenterBudgetUsage {
  totalTokens: number
  totalCostUsd: number
  totalToolCalls: number
  totalWallTimeMs: number
  totalSlices: number
  failedSlices: number
  consecutiveFailures: number
  lastReportedAtEpochMs?: number
  circuitBroken: boolean
  trippedScope?: string | null
  trippedDimension?: string | null
  trippedReason?: string | null
  escalationId?: string | null
  trippedAtEpochMs?: number
}

export interface CenterActorRef {
  kind?: string
  id?: string
  displayName?: string
}

export interface CenterWorkRecord {
  workId: string
  scopeKey?: string | null
  title: string
  goal?: string | null
  status: string
  budgetPolicy?: CenterBudgetPolicy | null
  budgetUsage?: CenterBudgetUsage | null
  createdBy?: CenterActorRef | string | null
  createdAtEpochMs?: number
  updatedAtEpochMs?: number
  version?: number
  taskIds?: string[]
  metadata?: Record<string, unknown>
}

export interface CenterTaskRecord {
  taskId: string
  scopeKey?: string | null
  title: string
  goal?: string | null
  plan?: string | null
  status: string
  blockedReason?: string | null
  lastExecutionId?: string | null
  submissionId?: string | null
  workId?: string | null
  verticalKind?: string | null
  targetNodeId?: string | null
  requiredTags?: string[]
  assignedAgentId?: string | null
  priority?: number
  budgetPolicy?: CenterBudgetPolicy | null
  budgetUsage?: CenterBudgetUsage | null
  createdBy?: string | null
  createdAtEpochMs?: number
  updatedAtEpochMs?: number
  version?: number
  tags?: string[]
  metadata?: Record<string, unknown>
}

export interface CenterExecutionRecord {
  executionId: string
  parentExecutionId?: string | null
  taskId: string
  scopeKey?: string | null
  sessionId?: string | null
  runId?: string | null
  status: string
  attempt?: number
  workerId?: string | null
  leaseId?: string | null
  fencingToken?: number
  waitId?: string | null
  operationId?: string | null
  checkpointId?: string | null
  outputText?: string | null
  error?: string | null
  inputSummary?: string | null
  targetNodeId?: string | null
  requiredTags?: string[]
  assignedNodeId?: string | null
  handoffId?: string | null
  targetModel?: string | null
  priority?: number
  outputBlobId?: string | null
  createdAtEpochMs?: number
  startedAtEpochMs?: number
  finishedAtEpochMs?: number
  updatedAtEpochMs?: number
  version?: number
  executionKind?: "IMPLEMENTATION" | "REVIEW" | string | null
  agentId?: string | null
  squadId?: string | null
  reviewSubmissionId?: string | null
  reviewSubmissionDigest?: string | null
  excludedActors?: string[]
  excludedNodeIds?: string[]
}

export interface CenterAgendaItem {
  itemId: string
  kind: string
  scopeKey?: string | null
  taskId?: string | null
  executionId?: string | null
  submissionId?: string | null
  waitId?: string | null
  escalationId?: string | null
  targetActorId?: string | null
  title?: string | null
  question?: string | null
  recommend?: string | null
  reason?: string | null
  answer?: string | null
  selectedOption?: string | null
  status?: string | null
  createdAtEpochMs?: number
  updatedAtEpochMs?: number
  options?: string[]
}

export interface CenterSupervisoryAgenda {
  actorId: string
  scopeKey?: string | null
  generatedAtEpochMs?: number
  awaitingRuling: CenterAgendaItem[]
  answeredPendingFollowUp: CenterAgendaItem[]
  surfaceOverlaps?: import("@/types/surfaceOverlap").SurfaceOverlapAdvisory[]
  surfaceOverlapsTruncated?: boolean
}

export interface CenterFleetNodeRecord {
  nodeId: string
  topology?: string | null
  displayName?: string | null
  status: string
  protocolVersion?: string | null
  approvedBy?: string | null
  approvedAtEpochMs?: number
  drainingAtEpochMs?: number
  revokedAtEpochMs?: number
  revokedBy?: string | null
  writerEpochAtJoin?: number
  lastSyncSeq?: number
  maxConcurrentExecutions?: number
  activeExecutions?: number
  joinedAtEpochMs?: number
  lastHeartbeatEpochMs?: number
  unregisteredAtEpochMs?: number
  unregisterReason?: string | null
  version?: number
  tags?: string[]
  allowedAgents?: string[]
  allowedScopeKeys?: string[]
}

export interface CenterNodeInviteResponse {
  nodeId: string
  inviteCode?: string | null
  inviteCodeHash?: string | null
  expiresAtEpochMs: number
  issuedBy?: string | null
  node?: CenterFleetNodeRecord | null
  idempotentReplay?: boolean
}

export interface CenterNodeApproveResponse {
  node: CenterFleetNodeRecord
  credentialToken?: string | null
  credentialTokenHash?: string | null
  approvedBy?: string | null
  approvedAtEpochMs?: number
  idempotentReplay?: boolean
}

export interface CenterSseEventFrame {
  tenantId: string
  seq: number
  eventId: string
  entityType?: string | null
  entityId?: string | null
  eventType: string
  entityVersion?: number
  writerEpoch?: number
  actor?: CenterActorRef | string | null
  timestampEpochMs?: number
  payload: Record<string, unknown>
}

export type CenterSseStatus = "disconnected" | "connecting" | "connected" | "reconnecting"

export type CenterConflictCode =
  | "STALE_READ_SET"
  | "EPOCH_FENCED"
  | "ZERO_CREDENTIAL_VIOLATION"
  | "PROTOCOL_VERSION_UNSUPPORTED"
  | "AUTH_SELF_REVIEW_DENIED"
  | "SELF_REVIEW_DENIED"
  | "IDEMPOTENCY_KEY_CONFLICT"
  | "AUTH_UNAUTHENTICATED"
  | "AUTH_TOKEN_EXPIRED"
  | "AUTH_TOKEN_REVOKED"
  | "AUTH_FORBIDDEN"
  | "NODE_PENDING_APPROVAL"
  | "NODE_DRAINING"
  | string

export interface CenterApiErrorPayload {
  errorCode?: string
  message?: string
  clientProtocolVersion?: number
  minEdgeProtocolVersion?: number
  currentEdgeProtocolVersion?: number
  upgradeGuidance?: string
}

export interface CenterConflictAlert {
  id: string
  code: CenterConflictCode
  severity: "error" | "warning"
  status?: number
  message: string
  entityId?: string | null
  upgradeGuidance?: string | null
  clientProtocolVersion?: number
  minEdgeProtocolVersion?: number
  occurredAtEpochMs: number
}

export interface CenterProfile {
  id: string
  name: string
  /** Origin such as "https://center.team.internal" or "" for same-origin Web hosting. */
  baseUrl: string
  /** Control Plane base path, defaults to "/api/harness". */
  basePath: string
  tenantId?: string
  isSameOrigin?: boolean
  providerId?: string
  accessToken?: string
  principal?: CenterAuthPrincipal | null
  lastConnectedAt?: number
}

export interface PublicHarnessBoardSummary {
  totalWorks: number
  activeTasks: number
  inReviewTasks: number
  doneTasks: number
}

export interface PublicHarnessBoardWork {
  id: string
  title: string
  status: string
  updatedAtEpochMs?: number
}

export interface PublicHarnessBoardTask {
  id: string
  workId?: string | null
  title: string
  status: string
  priority?: number
  updatedAtEpochMs?: number
}

export interface PublicHarnessBoardResponse {
  enabled: boolean
  title: string
  tenantId: string
  generatedAtEpochMs?: number
  summary: PublicHarnessBoardSummary
  works: PublicHarnessBoardWork[]
  tasks: PublicHarnessBoardTask[]
}

export interface WorkBlockerTaskNode {
  task: CenterTaskRecord
  isBlocked: boolean
  blockerReason: string | null
  circuitBroken: boolean
  activeExecutions: CenterExecutionRecord[]
  pendingRulings: CenterAgendaItem[]
}

export interface WorkBlockerTreeNode {
  workId: string
  title: string
  status: string
  scopeKey?: string | null
  work: CenterWorkRecord | null
  totalTasks: number
  blockedCount: number
  activeCount: number
  inReviewCount: number
  doneCount: number
  circuitBrokenCount: number
  tasks: WorkBlockerTaskNode[]
}

const HIGHLIGHTED_CONFLICT_CODES = new Set<string>([
  "STALE_READ_SET",
  "EPOCH_FENCED",
  "ZERO_CREDENTIAL_VIOLATION",
  "PROTOCOL_VERSION_UNSUPPORTED",
  "AUTH_SELF_REVIEW_DENIED",
  "SELF_REVIEW_DENIED",
  "IDEMPOTENCY_KEY_CONFLICT",
  "NODE_PENDING_APPROVAL",
  "NODE_DRAINING",
])

export function isConflictErrorCode(code: string | undefined | null): boolean {
  return Boolean(code && HIGHLIGHTED_CONFLICT_CODES.has(code))
}

export class CenterApiError extends Error {
  readonly status: number
  readonly errorCode: CenterConflictCode
  readonly clientProtocolVersion?: number
  readonly minEdgeProtocolVersion?: number
  readonly currentEdgeProtocolVersion?: number
  readonly upgradeGuidance?: string

  constructor(status: number, payload: CenterApiErrorPayload, fallbackMessage?: string) {
    const code = payload.errorCode || `HTTP_${status}`
    const msg = payload.message || fallbackMessage || code
    super(msg)
    this.name = "CenterApiError"
    this.status = status
    this.errorCode = code
    this.clientProtocolVersion = payload.clientProtocolVersion
    this.minEdgeProtocolVersion = payload.minEdgeProtocolVersion
    this.currentEdgeProtocolVersion = payload.currentEdgeProtocolVersion
    this.upgradeGuidance = payload.upgradeGuidance
  }
}

export function parseCenterApiError(
  status: number,
  rawBody: unknown,
  fallbackText?: string,
): CenterApiError {
  if (rawBody && typeof rawBody === "object") {
    const rec = rawBody as Record<string, unknown>
    return new CenterApiError(
      status,
      {
        errorCode: typeof rec.errorCode === "string" ? rec.errorCode : undefined,
        message: typeof rec.message === "string" ? rec.message : undefined,
        clientProtocolVersion:
          typeof rec.clientProtocolVersion === "number" ? rec.clientProtocolVersion : undefined,
        minEdgeProtocolVersion:
          typeof rec.minEdgeProtocolVersion === "number" ? rec.minEdgeProtocolVersion : undefined,
        currentEdgeProtocolVersion:
          typeof rec.currentEdgeProtocolVersion === "number"
            ? rec.currentEdgeProtocolVersion
            : undefined,
        upgradeGuidance: typeof rec.upgradeGuidance === "string" ? rec.upgradeGuidance : undefined,
      },
      fallbackText,
    )
  }
  return new CenterApiError(status, {}, typeof rawBody === "string" ? rawBody : fallbackText)
}

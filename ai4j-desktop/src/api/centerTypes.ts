import type { SurfaceOverlapAdvisory } from "@/types/surfaceOverlap"

export type CenterAuthMode = "LOCAL_SINGLE_OWNER" | "PASSWORD_TOKEN" | "OIDC_SSO" | "NODE_TOKEN" | string

export interface AuthCapabilityManifest {
  providerId: string; displayName: string; authMode: CenterAuthMode
  loginSupported: boolean; logoutSupported: boolean; tokenRevocationSupported: boolean
  directorySupported: boolean; multiTenantSupported: boolean
  interactiveLoginUrl?: string | null; issuer?: string | null
  loginFields: string[]; metadata: Record<string, unknown>
}

export interface AuthMethodsDiscoveryResponse {
  methods: AuthCapabilityManifest[]; multiTenant: boolean
  minEdgeProtocolVersion: number; currentEdgeProtocolVersion: number
}

export interface CenterAuthPrincipal {
  principalId: string; tenantId: string; displayName: string
  username?: string | null; email?: string | null
  departmentId?: string | null; departmentPath?: string | null; departmentIds?: string[]
  principalType?: string | null; nodeId?: string | null; authProvider?: string | null
  roles: string[]; scopes?: string[]; attributes?: Record<string, unknown>
  authenticatedAtEpochMs?: number; expiresAtEpochMs?: number
}

export interface CenterAuthSession {
  principal: CenterAuthPrincipal; accessToken: string; tokenType: string
  sessionId?: string | null; issuedAtEpochMs?: number; expiresAtEpochMs?: number
  metadata?: Record<string, unknown>
}

export interface CenterDepartmentInfo {
  departmentId: string; tenantId?: string; name: string
  path?: string | null; parentDepartmentId?: string | null; metadata?: Record<string, unknown>
}

export interface CenterDepartmentsResponse { tenantId: string; departments: CenterDepartmentInfo[] }

export interface CenterLoginPayload {
  providerId?: string; type?: string; tenantId?: string
  username?: string; password?: string; token?: string; deviceId?: string
  attributes?: Record<string, unknown>
}

export interface CursorPage<T> { items: T[]; nextCursor: string | null; hasMore: boolean; totalCount?: number }

export interface CenterBudgetPolicy {
  maxTokens?: number; maxCostUsd?: number; maxToolCalls?: number; maxWallTimeMs?: number
  maxConsecutiveFailures?: number; escalationTargetActorId?: string | null
}

export interface CenterBudgetUsage {
  totalTokens: number; totalCostUsd: number; totalToolCalls: number; totalWallTimeMs: number
  totalSlices: number; failedSlices: number; consecutiveFailures: number
  lastReportedAtEpochMs?: number; circuitBroken: boolean
  trippedScope?: string | null; trippedDimension?: string | null; trippedReason?: string | null
  escalationId?: string | null; trippedAtEpochMs?: number
}

export interface CenterActorRef { kind?: string; id?: string; displayName?: string }

export interface CenterLedgerList<T> { items: T[]; count: number }

export interface CenterFactRecord {
  factId: string; scopeKey?: string; taskId?: string | null; statement: string
  source?: string; confidence?: string; valid: boolean; evidenceIds?: string[]; createdAtEpochMs?: number
}

export interface CenterDecisionRecord {
  decisionId: string; scopeKey?: string; taskId?: string | null; question: string; status: string
  chosenOption?: string; rationale?: string; reckonStatus?: string; reckonSummary?: string | null
  factIds?: string[]; evidenceIds?: string[]; createdAtEpochMs?: number
}

export interface CenterEvidenceRecord {
  evidenceId: string; scopeKey?: string; taskId?: string | null; executionId?: string | null
  kind?: string; location?: string; summary?: string; contentRef?: string | null; createdAtEpochMs?: number
}

export interface CenterWorkRecord {
  workId: string; scopeKey?: string | null; title: string; goal?: string | null; status: string
  budgetPolicy?: CenterBudgetPolicy | null; budgetUsage?: CenterBudgetUsage | null
  createdBy?: CenterActorRef | string | null
  createdAtEpochMs?: number; updatedAtEpochMs?: number; version?: number
  taskIds?: string[]; metadata?: Record<string, unknown>
}

export interface CenterTaskRecord {
  taskId: string; scopeKey?: string | null; title: string; goal?: string | null; plan?: string | null
  status: string; blockedReason?: string | null; lastExecutionId?: string | null
  submissionId?: string | null; workId?: string | null; verticalKind?: string | null
  targetNodeId?: string | null; requiredTags?: string[]; assignedAgentId?: string | null; priority?: number
  budgetPolicy?: CenterBudgetPolicy | null; budgetUsage?: CenterBudgetUsage | null
  createdBy?: string | null; createdAtEpochMs?: number; updatedAtEpochMs?: number; version?: number
  tags?: string[]; metadata?: Record<string, unknown>
}

export interface CenterExecutionRecord {
  executionId: string; parentExecutionId?: string | null; taskId: string; scopeKey?: string | null
  sessionId?: string | null; runId?: string | null; status: string; attempt?: number
  workerId?: string | null; leaseId?: string | null; fencingToken?: number
  waitId?: string | null; operationId?: string | null; checkpointId?: string | null
  outputText?: string | null; error?: string | null; inputSummary?: string | null
  targetNodeId?: string | null; requiredTags?: string[]; assignedNodeId?: string | null
  handoffId?: string | null; targetModel?: string | null; priority?: number; outputBlobId?: string | null
  createdAtEpochMs?: number; startedAtEpochMs?: number; finishedAtEpochMs?: number; updatedAtEpochMs?: number
  version?: number; executionKind?: "IMPLEMENTATION" | "REVIEW" | string | null
  agentId?: string | null; squadId?: string | null
  reviewSubmissionId?: string | null; reviewSubmissionDigest?: string | null
  excludedActors?: string[]; excludedNodeIds?: string[]
  runningForMs?: number | null; idleForMs?: number | null; remainingMs?: number | null
}

export interface CenterAgendaItem {
  itemId: string; kind: string; scopeKey?: string | null
  taskId?: string | null; executionId?: string | null; submissionId?: string | null
  waitId?: string | null; escalationId?: string | null; targetActorId?: string | null
  title?: string | null; question?: string | null; recommend?: string | null; reason?: string | null
  answer?: string | null; selectedOption?: string | null; status?: string | null
  createdAtEpochMs?: number; updatedAtEpochMs?: number; options?: string[]
}

export interface CenterSupervisoryAgenda {
  actorId: string; scopeKey?: string | null; generatedAtEpochMs?: number
  awaitingRuling: CenterAgendaItem[]; answeredPendingFollowUp: CenterAgendaItem[]
  surfaceOverlaps?: SurfaceOverlapAdvisory[]; surfaceOverlapsTruncated?: boolean
}

export interface CenterFleetNodeRecord {
  nodeId: string; topology?: string | null; displayName?: string | null; status: string
  protocolVersion?: string | null; approvedBy?: string | null; approvedAtEpochMs?: number
  drainingAtEpochMs?: number; revokedAtEpochMs?: number; revokedBy?: string | null
  writerEpochAtJoin?: number; lastSyncSeq?: number
  maxConcurrentExecutions?: number; activeExecutions?: number
  joinedAtEpochMs?: number; lastHeartbeatEpochMs?: number
  unregisteredAtEpochMs?: number; unregisterReason?: string | null; version?: number
  tags?: string[]; allowedAgents?: string[]; allowedScopeKeys?: string[]
}

export interface CenterNodeInviteResponse {
  nodeId: string; inviteCode?: string | null; inviteCodeHash?: string | null
  expiresAtEpochMs: number; issuedBy?: string | null
  node?: CenterFleetNodeRecord | null; idempotentReplay?: boolean
}

export interface CenterNodeApproveResponse {
  node: CenterFleetNodeRecord; credentialToken?: string | null; credentialTokenHash?: string | null
  approvedBy?: string | null; approvedAtEpochMs?: number; idempotentReplay?: boolean
}

export interface CenterNodeEnrollPayload {
  inviteCode: string; nodeId?: string; displayName?: string; topology?: string
  protocolVersion?: string; maxConcurrentExecutions?: number; tenantId?: string
  tags?: string[]; allowedAgents?: string[]; allowedScopeKeys?: string[]
}

export type ProjectMemberRole = "ADMIN" | "PROJECT_LEAD" | "REVIEWER" | "MEMBER"
export type ProjectMemberStatus = "PENDING_APPROVAL" | "ACTIVE" | "REVOKED" | string
export type ProjectInviteStatus = "PENDING" | "ACCEPTED" | "EXPIRED" | "REVOKED" | string

export interface ProjectInviteRecord {
  inviteId: string; tenantId: string; projectId: string; role: ProjectMemberRole
  targetPrincipalId?: string | null; requiresApproval?: boolean; status: ProjectInviteStatus
  tokenHash?: string | null; invitedBy?: string | null; createdAtEpochMs?: number
  expiresAtEpochMs: number; acceptedBy?: string | null; acceptedAtEpochMs?: number
  updatedAtEpochMs?: number; version?: number
}

export interface ProjectInviteCreatePayload {
  tenantId?: string; role?: ProjectMemberRole; targetPrincipalId?: string
  expiresAtEpochMs?: number; ttlSeconds?: number; ttlMillis?: number; requiresApproval?: boolean
}

export interface ProjectInviteIssueResponse {
  invite: ProjectInviteRecord; token: string; tokenHash?: string; expiresAtEpochMs: number
}

export interface ProjectMemberRecord {
  tenantId: string; projectId: string; principalId: string
  displayName?: string | null; email?: string | null
  role: ProjectMemberRole; status: ProjectMemberStatus; inviteId?: string | null
  grantGeneration?: number; invitedBy?: string | null
  approvedBy?: string | null; approvedAtEpochMs?: number
  revokedBy?: string | null; revokedAtEpochMs?: number; revokeReason?: string | null
  joinedAtEpochMs?: number; updatedAtEpochMs?: number; version?: number
  boundDeviceIds?: string[]
}

export interface ProjectInviteAcceptPayload { tenantId?: string }

export interface ProjectInviteAcceptResponse {
  member: ProjectMemberRecord; projectId: string; principalId: string
  role: ProjectMemberRole; status: ProjectMemberStatus; grantGeneration?: number
}

export interface ProjectMemberListResponse {
  tenantId: string; projectId: string; count: number
  members: ProjectMemberRecord[]; privateSessionsIsolated?: boolean
}

export interface ProjectMemberApproveResponse { member: ProjectMemberRecord; approved: boolean }
export interface ProjectMemberRoleChangeResponse { member: ProjectMemberRecord }

export interface OrphanHandoffExport {
  exportId: string; scopeKey?: string | null; executionId?: string | null; taskId?: string | null
  handoffId?: string | null; checkpointId?: string | null
  previousNodeId?: string | null; previousWorkerId?: string | null; previousLeaseId?: string | null
  previousFencingToken?: number; fencedWriterEpoch?: number
  status: "PENDING_TAKEOVER" | "TAKEN_OVER" | "CANCELLED" | string
  takenOverByNodeId?: string | null; takenOverByWorkerId?: string | null
  exportedAtEpochMs?: number; takenOverAtEpochMs?: number; requiredTags?: string[]
}

export interface ProjectMemberRevokeResponse {
  member: ProjectMemberRecord; sessionsRevoked: boolean; rbacGrantsRevoked: boolean
  blockedDeviceIds: string[]; handoffExports: OrphanHandoffExport[]
  activeTaskCount: number; handoffSummary?: string | null; revokedAtEpochMs: number
}

export interface ProjectBindingSpec {
  centerId: string; tenantId: string; projectId: string
  allowedRepoRemotes: string[]; repoFingerprint?: string | null
  memberStatus?: ProjectMemberStatus | null; memberRole?: ProjectMemberRole | null
  approvalRequired?: boolean; deviceBound?: boolean; boundDeviceIds: string[]
  privateSessionsIsolated?: boolean; updatedAtEpochMs?: number
}

export interface AuthorizedProjectListResponse {
  tenantId: string
  principalId?: string
  count: number
  projects: ProjectBindingSpec[]
}

export interface HubCreateProjectPayload {
  projectId: string
  tenantId?: string
  centerId?: string
  allowedRepoRemotes?: string[]
  repoFingerprint?: string
  approvalRequired?: boolean
}

export interface HubCreateProjectResponse {
  project: ProjectBindingSpec
  bindingSpec: ProjectBindingSpec
  owner: ProjectMemberRecord
}

export interface HubBootstrapStatus {
  tenantId: string
  rootActive: boolean
  hasNonRootAdmin: boolean
  canDeleteRoot: boolean
  oidcEnabled: boolean
  oidcDisplayName?: string
  proxyEnabled: boolean
  proxyDisplayName?: string
}

export interface HubAuthAdminConfig {
  tenantId: string
  oidcEnabled: boolean
  oidcDisplayName: string
  oidcIssuer: string
  oidcClientId: string
  oidcClientSecretConfigured: boolean
  oidcAuthorizationEndpoint: string
  oidcTokenEndpoint: string
  oidcJwksUri: string
  oidcScopes: string
  oidcAdminGroups: string[]
  proxyEnabled: boolean
  proxyDisplayName: string
  proxyUserHeader: string
  proxyEmailHeader: string
  proxyNameHeader: string
  proxyGroupsHeader: string
  proxyTenantHeader: string
  proxySharedSecretConfigured: boolean
  proxyAdminGroups: string[]
  bootstrapAdminEmails: string[]
  updatedAtEpochMs?: number
}

export interface HubAuthAdminConfigPatch {
  tenantId?: string
  oidcEnabled?: boolean
  oidcDisplayName?: string
  oidcIssuer?: string
  oidcClientId?: string
  oidcClientSecret?: string
  clearOidcClientSecret?: boolean
  oidcAuthorizationEndpoint?: string
  oidcTokenEndpoint?: string
  oidcJwksUri?: string
  oidcScopes?: string
  oidcAdminGroups?: string[]
  proxyEnabled?: boolean
  proxyDisplayName?: string
  proxyUserHeader?: string
  proxyEmailHeader?: string
  proxyNameHeader?: string
  proxyGroupsHeader?: string
  proxyTenantHeader?: string
  proxySharedSecret?: string
  clearProxySharedSecret?: boolean
  proxyAdminGroups?: string[]
  bootstrapAdminEmails?: string[]
}

export interface HubExternalPluginSummary {
  id: string
  name: string
  version: string
  vendor?: string
  jar: string
  providesAuth: boolean
  providesDirectory: boolean
}

export interface HubExternalPluginsResponse {
  pluginsDir: string
  plugins: HubExternalPluginSummary[]
}

export interface HubManagedAccountRecord {
  tenantId: string
  principalId: string
  username: string
  displayName: string
  email?: string | null
  roles: string[]
  root: boolean
  active: boolean
  createdAtEpochMs?: number
  updatedAtEpochMs?: number
}

export interface HubTenantRoleBinding {
  principalId: string
  role: string
  departmentId?: string | null
  grantedBy?: string | null
  grantedAtEpochMs?: number
}

export interface HubAdminAccountsResponse extends HubBootstrapStatus {
  accounts: HubManagedAccountRecord[]
  tenantRoles: HubTenantRoleBinding[]
}

export interface HubUpsertAccountPayload {
  tenantId?: string
  principalId?: string
  username: string
  displayName?: string
  email?: string
  password?: string
  roles?: string[]
  role?: string
  active?: boolean
}

export interface CenterPeerMessageRecord {
  tenantId?: string; harnessId?: string; messageId: string
  senderActorId?: string | null; recipientActorId?: string | null
  topic?: string | null; messageType?: string | null; status: string
  idempotencyKey?: string | null; correlationId?: string | null
  replyToMessageId?: string | null; replyMessageId?: string | null
  body?: string | null; payload?: Record<string, unknown> | null
  metadata?: Record<string, unknown> | null
  createdAtEpochMs?: number; updatedAtEpochMs?: number
  acknowledgedAtEpochMs?: number; repliedAtEpochMs?: number
}

export interface CenterNodeLivenessRecord {
  nodeId: string; status?: string | null; lastHeartbeatEpochMs?: number | null
  runningForMs?: number | null; idleForMs?: number | null; remainingMs?: number | null
  activeExecutionId?: string | null; activeTaskId?: string | null
  capabilities?: Record<string, unknown> | null; tags?: string[]
}

export interface CenterSseEventFrame {  tenantId: string; seq: number; eventId: string
  entityType?: string | null; entityId?: string | null; eventType: string
  entityVersion?: number; writerEpoch?: number
  actor?: CenterActorRef | string | null; timestampEpochMs?: number
  payload: Record<string, unknown>
}

export type CenterSseStatus = "disconnected" | "connecting" | "connected" | "reconnecting"

export type CenterConflictCode =
  | "STALE_READ_SET" | "EPOCH_FENCED" | "ZERO_CREDENTIAL_VIOLATION"
  | "PROTOCOL_VERSION_UNSUPPORTED" | "AUTH_SELF_REVIEW_DENIED" | "SELF_REVIEW_DENIED"
  | "IDEMPOTENCY_KEY_CONFLICT" | "AUTH_UNAUTHENTICATED" | "AUTH_TOKEN_EXPIRED"
  | "AUTH_TOKEN_REVOKED" | "AUTH_REVOKED" | "AUTH_FORBIDDEN" | "DEVICE_REVOKED"
  | "NODE_PENDING_APPROVAL" | "NODE_DRAINING" | "MEMBER_NOT_ACTIVE"
  | "MEMBER_REVOKED_REINVITE_REQUIRED" | "INVITE_EXPIRED" | "INVITE_USED"
  | "INVITE_PRINCIPAL_MISMATCH" | "LOCAL_LEDGER_CHOICE_REQUIRED" | "CENTER_UNREACHABLE"
  | "ROOT_HANDOVER_REQUIRED" | "LAST_ADMIN_PROTECTED"
  | string

export interface CenterApiErrorPayload {
  errorCode?: string; code?: string; message?: string; reinviteHint?: string
  clientProtocolVersion?: number; minEdgeProtocolVersion?: number; currentEdgeProtocolVersion?: number
  upgradeGuidance?: string
}

export interface CenterConflictAlert {
  id: string; code: CenterConflictCode; severity: "error" | "warning"; status?: number
  message: string; entityId?: string | null; upgradeGuidance?: string | null; reinviteHint?: string | null
  clientProtocolVersion?: number; minEdgeProtocolVersion?: number; occurredAtEpochMs: number
}

export interface CenterProfile {
  id: string; name: string; baseUrl: string; basePath: string
  tenantId?: string; isSameOrigin?: boolean; providerId?: string
  httpTrusted?: boolean
  accessToken?: string; principal?: CenterAuthPrincipal | null; lastConnectedAt?: number
  connectivity?: "connected" | "disconnected" | "unknown"; lastError?: string | null
}

export interface PublicHarnessBoardSummary {
  totalWorks: number; activeTasks: number; inReviewTasks: number; doneTasks: number
}

export interface PublicHarnessBoardWork { id: string; title: string; status: string; updatedAtEpochMs?: number }

export interface PublicHarnessBoardTask {
  id: string; workId?: string | null; title: string; status: string; priority?: number; updatedAtEpochMs?: number
}

export interface PublicHarnessBoardResponse {
  enabled: boolean; title: string; tenantId: string; generatedAtEpochMs?: number
  summary: PublicHarnessBoardSummary; works: PublicHarnessBoardWork[]; tasks: PublicHarnessBoardTask[]
}

export interface WorkBlockerTaskNode {
  task: CenterTaskRecord; isBlocked: boolean; blockerReason: string | null; circuitBroken: boolean
  activeExecutions: CenterExecutionRecord[]; pendingRulings: CenterAgendaItem[]
}

export interface WorkBlockerTreeNode {
  workId: string; title: string; status: string; scopeKey?: string | null; work: CenterWorkRecord | null
  totalTasks: number; blockedCount: number; activeCount: number; inReviewCount: number
  doneCount: number; circuitBrokenCount: number; tasks: WorkBlockerTaskNode[]
}

const HIGHLIGHTED_CONFLICT_CODES = new Set<string>([
  "STALE_READ_SET", "EPOCH_FENCED", "ZERO_CREDENTIAL_VIOLATION",
  "PROTOCOL_VERSION_UNSUPPORTED", "AUTH_SELF_REVIEW_DENIED", "SELF_REVIEW_DENIED",
  "IDEMPOTENCY_KEY_CONFLICT", "NODE_PENDING_APPROVAL", "NODE_DRAINING",
])

export const isConflictErrorCode = (code: string | undefined | null): boolean =>
  Boolean(code && HIGHLIGHTED_CONFLICT_CODES.has(code))

export class CenterApiError extends Error {
  readonly status: number
  readonly errorCode: CenterConflictCode
  readonly clientProtocolVersion?: number
  readonly minEdgeProtocolVersion?: number
  readonly currentEdgeProtocolVersion?: number
  readonly upgradeGuidance?: string
  readonly reinviteHint?: string

  constructor(status: number, payload: CenterApiErrorPayload, fallbackMessage?: string) {
    const code = payload.errorCode || payload.code || `HTTP_${status}`
    super(payload.message || fallbackMessage || code)
    this.name = "CenterApiError"
    this.status = status
    this.errorCode = code
    this.clientProtocolVersion = payload.clientProtocolVersion
    this.minEdgeProtocolVersion = payload.minEdgeProtocolVersion
    this.currentEdgeProtocolVersion = payload.currentEdgeProtocolVersion
    this.upgradeGuidance = payload.upgradeGuidance
    this.reinviteHint = payload.reinviteHint
  }
}

export function parseCenterApiError(status: number, rawBody: unknown, fallbackText?: string): CenterApiError {
  if (rawBody && typeof rawBody === "object") {
    const r = rawBody as Record<string, unknown>
    return new CenterApiError(
      status,
      {
        errorCode: typeof r.errorCode === "string" ? r.errorCode : typeof r.code === "string" ? r.code : undefined,
        message: typeof r.message === "string" ? r.message : undefined,
        clientProtocolVersion: typeof r.clientProtocolVersion === "number" ? r.clientProtocolVersion : undefined,
        minEdgeProtocolVersion: typeof r.minEdgeProtocolVersion === "number" ? r.minEdgeProtocolVersion : undefined,
        currentEdgeProtocolVersion: typeof r.currentEdgeProtocolVersion === "number" ? r.currentEdgeProtocolVersion : undefined,
        upgradeGuidance: typeof r.upgradeGuidance === "string" ? r.upgradeGuidance : undefined,
        reinviteHint: typeof r.reinviteHint === "string" ? r.reinviteHint : undefined,
      },
      fallbackText,
    )
  }
  return new CenterApiError(status, {}, typeof rawBody === "string" ? rawBody : fallbackText)
}

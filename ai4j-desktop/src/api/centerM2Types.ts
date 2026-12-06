/**
 * M2 Declarative Agent/Squad Identity Package, Capability-Tag Dispatch, Independent Review,
 * Atomic Stale Recovery, and Same-Center PeerInbox DTOs aligned 1:1 with
 * `HarnessCenterDispatchController` and `HarnessCenterPeerHandler`.
 *
 * Pure types only; MUST NOT import UI components or App.
 */

import type { CenterActorRef, CenterExecutionRecord, CursorPage } from "./centerTypes"

export type PackageKind = "agent" | "squad"
export type RecoverMode = "REQUEUE" | "MARK_UNKNOWN"
export type PeerMessageStatus = "UNREAD" | "ACKNOWLEDGED" | "REPLIED" | "EXPIRED" | string

export interface AgentPackageManifest {
  schema?: string
  name?: string
  id?: string
  displayName?: string
  role?: string
  model?: string
  systemPrompt?: string
  description?: string
  scopeKey?: string
  reviewEligible?: boolean
  capabilities?: string[]
  requiredTags?: string[]
  allowedTools?: string[]
  metadata?: Record<string, unknown>
}

export interface AgentBlueprintRecord {
  blueprintId: string
  scopeKey?: string | null
  name: string
  version: number
  model?: string | null
  systemPrompt?: string | null
  description?: string | null
  active: boolean
  rollbackFromVersion?: number | null
  rollbackReason?: string | null
  createdBy?: CenterActorRef | string | null
  createdAtEpochMs?: number
  allowedTools?: string[]
  capabilities?: string[]
  metadata?: Record<string, unknown>
}

export interface AgentPackageListResponse {
  tenantId: string
  packages: AgentBlueprintRecord[]
  count: number
}

export interface AgentPackageDetail {
  name: string
  active: AgentBlueprintRecord | null
  versions: AgentBlueprintRecord[]
}

export interface AgentPackageInstallResponse {
  package: AgentBlueprintRecord
  idempotentReplay?: boolean
}

export interface SquadPackageManifest {
  schema?: string
  name?: string
  id?: string
  displayName?: string
  description?: string
  scopeKey?: string
  leaderAgentId?: string
  memberAgentIds?: string[]
  requiredTags?: string[]
  defaultLeaderTurnBudget?: number
  reviewPolicy?: string | Record<string, unknown>
  metadata?: Record<string, unknown>
}

export interface SquadPackageRecord {
  squadPackageId: string
  scopeKey?: string | null
  name: string
  version: number
  schema?: string | null
  displayName?: string | null
  description?: string | null
  leaderAgentId?: string | null
  defaultLeaderTurnBudget?: number
  reviewPolicy?: string | null
  packageDigest?: string | null
  active: boolean
  createdBy?: CenterActorRef | string | null
  createdAtEpochMs?: number
  memberAgentIds?: string[]
  requiredTags?: string[]
  metadata?: Record<string, unknown>
}

export interface SquadPackageListResponse {
  tenantId: string
  packages: SquadPackageRecord[]
  count: number
}

export interface SquadPackageDetail {
  name: string
  active: SquadPackageRecord | null
  versions: SquadPackageRecord[]
}

export interface SquadPackageInstallResponse {
  package: SquadPackageRecord
  idempotentReplay?: boolean
}

export interface PackageValidationResult {
  valid: boolean
  packageType: string
  name?: string | null
  schema?: string | null
  digest?: string | null
  zeroCredentialViolation?: boolean
  errors: string[]
  warnings: string[]
}

export interface DispatchCandidateQuery {
  scope?: string
  agentId?: string
  squadId?: string
  targetNodeId?: string
  requiredTags?: string[]
  excludedNodeIds?: string[]
  staleNodeThresholdMs?: number
}

export interface DispatchCandidateMatch {
  nodeId: string
  displayName?: string | null
  status: string
  eligible: boolean
  stale: boolean
  activeExecutions: number
  maxConcurrentExecutions: number
  remainingCapacity: number
  lastHeartbeatEpochMs?: number
  tags: string[]
  allowedAgents?: string[]
  allowedScopeKeys?: string[]
  mismatchReasons: string[]
}

export interface DispatchCandidatesResponse {
  tenantId: string
  eligibleCount: number
  totalCount: number
  candidates: DispatchCandidateMatch[]
}

export interface DispatchRequest {
  executionId?: string
  parentExecutionId?: string
  taskId: string
  scopeKey?: string
  sessionId?: string
  runId?: string
  agentId?: string
  squadId?: string
  targetNodeId?: string
  requiredTags?: string[]
  targetModel?: string
  priority?: number
  inputSummary?: string
  requireEligibleNode?: boolean
  staleNodeThresholdMs?: number
  excludedActors?: string[]
  excludedNodeIds?: string[]
}

export interface DispatchResult {
  execution: CenterExecutionRecord
  resolvedAgentId?: string | null
  resolvedSquadId?: string | null
  effectiveTargetModel?: string | null
  eligibleNodeCount: number
  effectiveRequiredTags: string[]
  candidates: DispatchCandidateMatch[]
}

export interface DispatchExecutionResponse {
  dispatch: DispatchResult
  execution: CenterExecutionRecord
  idempotentReplay?: boolean
}

export interface ReviewDispatchRequest {
  submissionId?: string
  reviewerAgentId?: string
  targetNodeId?: string
  requiredTags?: string[]
  targetModel?: string
  priority?: number
  inputSummary?: string
  strictNodeIsolation?: boolean
  requireEligibleNode?: boolean
  staleNodeThresholdMs?: number
  excludedActors?: string[]
  excludedNodeIds?: string[]
}

export interface ReviewDispatchResult {
  execution: CenterExecutionRecord | null
  taskId: string
  submissionId?: string | null
  submissionDigest?: string | null
  reviewerAgentId?: string | null
  submitterActor?: string | null
  implementationNodeId?: string | null
  alreadyDispatched: boolean
  eligibleNodeCount: number
  excludedActors: string[]
  excludedNodeIds: string[]
  candidates: DispatchCandidateMatch[]
}

export interface ReviewDispatchResponse {
  reviewDispatch: ReviewDispatchResult
  execution: CenterExecutionRecord | null
  alreadyDispatched: boolean
  idempotentReplay?: boolean
}

export interface RecoverExecutionRequest {
  mode?: RecoverMode
  expectedVersion?: number
  expectedLeaseId?: string
  expectedFencingToken?: number
  force?: boolean
  staleNodeThresholdMs?: number
  nowEpochMs?: number
  targetNodeId?: string
  requiredTags?: string[]
  reason?: string
}

export interface RecoverExecutionResult {
  execution: CenterExecutionRecord | null
  mode: RecoverMode
  previousLeaseId?: string | null
  previousFencingToken?: number
  previousWorkerId?: string | null
  previousNodeId?: string | null
  recoveryReason?: string | null
  requeued: boolean
  markedUnknown: boolean
}

export interface RecoverExecutionResponse {
  recovery: RecoverExecutionResult
  execution: CenterExecutionRecord | null
  idempotentReplay?: boolean
}

export interface RecoverStaleRequest {
  mode?: RecoverMode
  staleNodeThresholdMs?: number
  limit?: number
  nowEpochMs?: number
  reason?: string
}

export interface RecoverDispatchReport {
  recoveredCount: number
  requeuedCount: number
  markedUnknownCount: number
  fencedLeaseIds: string[]
  staleNodeIds: string[]
  recoveredExecutions: CenterExecutionRecord[]
}

export interface RecoverStaleResponse {
  report: RecoverDispatchReport
  recoveredCount: number
  requeuedCount: number
  markedUnknownCount: number
  fencedLeaseIds: string[]
  staleNodeIds: string[]
  recoveredExecutions: CenterExecutionRecord[]
  idempotentReplay?: boolean
}

export interface PeerMessageRecord {
  tenantId?: string
  harnessId?: string
  messageId: string
  senderActorId: string
  recipientActorId: string
  topic?: string | null
  messageType?: string
  status: PeerMessageStatus
  idempotencyKey?: string | null
  correlationId?: string | null
  replyToMessageId?: string | null
  replyMessageId?: string | null
  body?: string | null
  payload?: Record<string, unknown>
  metadata?: Record<string, unknown>
  createdAtEpochMs?: number
  updatedAtEpochMs?: number
  expiresAtEpochMs?: number | null
  acknowledgedAtEpochMs?: number | null
  acknowledgedBy?: string | null
  repliedAtEpochMs?: number | null
  repliedBy?: string | null
}

export type PeerInboxPage = CursorPage<PeerMessageRecord>

export interface PeerInboxQuery {
  recipient?: string
  recipientActorId?: string
  status?: string
  correlationId?: string
  includeExpired?: boolean
  cursor?: string | null
  limit?: number
}

export interface PeerSendRequest {
  senderActorId?: string
  recipientActorId: string
  topic?: string
  messageType?: string
  body?: string
  payload?: Record<string, unknown>
  metadata?: Record<string, unknown>
  correlationId?: string
  replyToMessageId?: string
  ttlMillis?: number
}

export interface PeerSendResponse {
  message: PeerMessageRecord
  messageId: string
  tenantId?: string
  correlationId?: string | null
  status: PeerMessageStatus
  idempotentReplay?: boolean
}

export interface PeerAckResponse {
  message: PeerMessageRecord
  messageId: string
  tenantId?: string
  status: PeerMessageStatus
  acknowledgedBy?: string | null
  acknowledgedAtEpochMs?: number | null
}

export interface PeerReplyRequest {
  senderActorId?: string
  recipientActorId?: string
  topic?: string
  messageType?: string
  body?: string
  payload?: Record<string, unknown>
  metadata?: Record<string, unknown>
  correlationId?: string
  ttlMillis?: number
}

export interface PeerReplyResponse {
  message: PeerMessageRecord
  messageId: string
  replyToMessageId: string
  correlationId?: string | null
  status: PeerMessageStatus
  idempotentReplay?: boolean
}

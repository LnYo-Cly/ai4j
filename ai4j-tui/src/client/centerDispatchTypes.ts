/**
 * M2 Declarative Agent/Squad Identity Package, Capability-Tag Dispatch,
 * Independent Review Dispatch, Atomic Stale Recovery, and Same-Center PeerInbox
 * DTOs for the OpenTUI Control Plane (`ai4j-tui`).
 *
 * Aligned 1:1 with `HarnessCenterDispatchController`, `HarnessCenterPeerHandler`,
 * and `ai4j-desktop/src/api/centerDispatchTypes.ts`.
 */

import {
  type TuiCenterExecution,
  type TuiCursorPage,
  TuiCenterApiError,
  isTuiConflictErrorCode,
} from "./centerTypes.js"

export type TuiPackageKind = "agent" | "squad"
export type TuiRecoverMode = "REQUEUE" | "REASSIGN" | "MARK_UNKNOWN"
export type TuiPeerMessageStatus = "UNREAD" | "ACKNOWLEDGED" | "REPLIED" | "EXPIRED" | string

export type TuiM2ConflictCode =
  | "NO_ELIGIBLE_NODE"
  | "SELF_REVIEW_FORBIDDEN"
  | "AUTH_SELF_REVIEW_DENIED"
  | "SELF_REVIEW_DENIED"
  | "EPOCH_FENCED"
  | "STALE_READ_SET"
  | "RECOVERY_PRECONDITION_FAILED"
  | "EXECUTION_LEASE_STILL_ACTIVE"
  | "EXECUTION_NOT_RECOVERABLE"
  | "ZERO_CREDENTIAL_VIOLATION"
  | "IDEMPOTENCY_KEY_CONFLICT"
  | string

export interface TuiCenterActorRef {
  kind?: string
  id?: string
  displayName?: string
}

export interface TuiAgentPackageManifest {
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

export interface TuiAgentBlueprintRecord {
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
  createdBy?: TuiCenterActorRef | string | null
  createdAtEpochMs?: number
  allowedTools?: string[]
  capabilities?: string[]
  metadata?: Record<string, unknown>
}

export interface TuiAgentPackageListResponse {
  tenantId: string
  packages: TuiAgentBlueprintRecord[]
  count: number
}

export interface TuiAgentPackageDetail {
  name: string
  active: TuiAgentBlueprintRecord | null
  versions: TuiAgentBlueprintRecord[]
}

export interface TuiAgentPackageInstallResponse {
  package: TuiAgentBlueprintRecord
  idempotentReplay?: boolean
}

export interface TuiSquadPackageManifest {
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

export interface TuiSquadPackageRecord {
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
  createdBy?: TuiCenterActorRef | string | null
  createdAtEpochMs?: number
  memberAgentIds?: string[]
  requiredTags?: string[]
  metadata?: Record<string, unknown>
}

export interface TuiSquadPackageListResponse {
  tenantId: string
  packages: TuiSquadPackageRecord[]
  count: number
}

export interface TuiSquadPackageDetail {
  name: string
  active: TuiSquadPackageRecord | null
  versions: TuiSquadPackageRecord[]
}

export interface TuiSquadPackageInstallResponse {
  package: TuiSquadPackageRecord
  idempotentReplay?: boolean
}

export interface TuiPackageValidationResult {
  valid: boolean
  packageType: string
  name?: string | null
  schema?: string | null
  digest?: string | null
  zeroCredentialViolation?: boolean
  errors: string[]
  warnings: string[]
}

export interface TuiDispatchCandidateQuery {
  scope?: string
  agentId?: string
  squadId?: string
  targetNodeId?: string
  requiredTags?: string[]
  excludedNodeIds?: string[]
  staleNodeThresholdMs?: number
}

export interface TuiDispatchCandidateMatch {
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

export interface TuiDispatchCandidatesResponse {
  tenantId: string
  eligibleCount: number
  totalCount: number
  candidates: TuiDispatchCandidateMatch[]
}

export interface TuiDispatchRequest {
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

export interface TuiDispatchResult {
  execution: TuiCenterExecution
  resolvedAgentId?: string | null
  resolvedSquadId?: string | null
  effectiveTargetModel?: string | null
  eligibleNodeCount: number
  effectiveRequiredTags: string[]
  candidates: TuiDispatchCandidateMatch[]
}

export interface TuiDispatchExecutionResponse {
  dispatch: TuiDispatchResult
  execution: TuiCenterExecution
  idempotentReplay?: boolean
}

export interface TuiReviewDispatchRequest {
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

export interface TuiReviewDispatchResult {
  execution: TuiCenterExecution | null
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
  candidates: TuiDispatchCandidateMatch[]
}

export interface TuiReviewDispatchResponse {
  reviewDispatch: TuiReviewDispatchResult
  execution: TuiCenterExecution | null
  alreadyDispatched: boolean
  idempotentReplay?: boolean
}

export interface TuiRecoverExecutionRequest {
  mode?: TuiRecoverMode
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

export interface TuiRecoverExecutionResult {
  execution: TuiCenterExecution | null
  mode: TuiRecoverMode
  previousLeaseId?: string | null
  previousFencingToken?: number
  previousWorkerId?: string | null
  previousNodeId?: string | null
  recoveryReason?: string | null
  requeued: boolean
  markedUnknown: boolean
}

export interface TuiRecoverExecutionResponse {
  recovery: TuiRecoverExecutionResult
  execution: TuiCenterExecution | null
  idempotentReplay?: boolean
}

export interface TuiRecoverStaleRequest {
  mode?: TuiRecoverMode
  staleNodeThresholdMs?: number
  limit?: number
  nowEpochMs?: number
  reason?: string
}

export interface TuiRecoverDispatchReport {
  recoveredCount: number
  requeuedCount: number
  markedUnknownCount: number
  fencedLeaseIds: string[]
  staleNodeIds: string[]
  recoveredExecutions: TuiCenterExecution[]
}

export interface TuiRecoverStaleResponse {
  report: TuiRecoverDispatchReport
  recoveredCount: number
  requeuedCount: number
  markedUnknownCount: number
  fencedLeaseIds: string[]
  staleNodeIds: string[]
  recoveredExecutions: TuiCenterExecution[]
  idempotentReplay?: boolean
}

export interface TuiPeerMessageRecord {
  tenantId?: string
  harnessId?: string
  messageId: string
  senderActorId: string
  recipientActorId: string
  topic?: string | null
  messageType?: string
  status: TuiPeerMessageStatus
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

export type TuiPeerInboxPage = TuiCursorPage<TuiPeerMessageRecord>

export interface TuiPeerInboxQuery {
  recipient?: string
  recipientActorId?: string
  status?: string
  correlationId?: string
  includeExpired?: boolean
  cursor?: string | null
  limit?: number
}

export interface TuiPeerSendRequest {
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

export interface TuiPeerSendResponse {
  message: TuiPeerMessageRecord
  messageId: string
  tenantId?: string
  correlationId?: string | null
  status: TuiPeerMessageStatus
  idempotentReplay?: boolean
}

export interface TuiPeerAckResponse {
  message: TuiPeerMessageRecord
  messageId: string
  tenantId?: string
  status: TuiPeerMessageStatus
  acknowledgedBy?: string | null
  acknowledgedAtEpochMs?: number | null
}

export interface TuiPeerReplyRequest {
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

export interface TuiPeerReplyResponse {
  message: TuiPeerMessageRecord
  messageId: string
  replyToMessageId: string
  correlationId?: string | null
  status: TuiPeerMessageStatus
  idempotentReplay?: boolean
}

export function isTuiM2ConflictError(err: unknown): err is TuiCenterApiError {
  return (
    err instanceof TuiCenterApiError &&
    (err.status === 409 || isTuiConflictErrorCode(err.errorCode))
  )
}

export function formatTuiM2Error(err: unknown): string {
  if (err instanceof TuiCenterApiError) {
    return `[${err.errorCode} HTTP ${err.status}] ${err.upgradeGuidance || err.message}`
  }
  return err instanceof Error ? err.message : String(err)
}

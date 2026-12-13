export * from "./nativeHaWorkflowTypes.js"

export interface NativeHaConnectionInfo {
  baseUrl: string
  workspace: string
  token?: string
}

export interface NativeHaActor {
  kind: string
  id: string
  displayName?: string | null
}

export interface CapabilityAvailabilityItem {
  action: string
  available: boolean
  reasonCode?: string | null
  explanation?: string | null
  nextStep?: string | null
}

export interface ReceiptFacetsSnapshot {
  accepted: boolean
  durable: boolean
  projected: boolean
  centerConfirmed: boolean
  replicaCaughtUp: boolean
  revision: number
  cutDigest?: string | null
}

export type RuntimePermissionMode = "BYPASS" | "WORKSPACE_WRITE" | "READ_ONLY"
export type RuntimeIsolationMode = "ENFORCED" | "OPERATOR_ENVIRONMENT"
export type RuntimeInstanceStatus = "READY" | "BUSY" | "DRAINING" | "OFFLINE" | "DEREGISTERED"
export type RuntimeInstanceHeartbeatStatus = Exclude<RuntimeInstanceStatus, "DEREGISTERED">

export interface TaskProjectionItem {
  taskId: string
  workId?: string | null
  scopeKey?: string | null
  title: string
  goal?: string | null
  status: string
  presetId?: string | null
  frozenContractPinned: boolean
  activeExecutionId?: string | null
  activeExecutionStatus?: string | null
  activeWorkerId?: string | null
  latestSubmissionId?: string | null
  latestSubmissionDigest?: string | null
  reviewApproved: boolean
  consentSatisfied: boolean
  blocked: boolean
  blockedSummary?: string | null
  evidenceCount: number
  openEscalationCount: number
  pendingGateCount: number
  version: number
  createdAtEpochMs: number
  updatedAtEpochMs: number
  pendingWitnessGates: string[]
  capabilities: CapabilityAvailabilityItem[]
}

export interface WorkProjectionItem {
  workId: string
  scopeKey?: string | null
  title: string
  goal?: string | null
  status: string
  version: number
  totalTasks: number
  completedTasks: number
  runningTasks: number
  blockedTasks: number
  failedTasks: number
  openEscalations: number
  progressRatio: number
  createdAtEpochMs: number
  updatedAtEpochMs: number
  taskIds: string[]
  blockerSummaries: string[]
  capabilities: CapabilityAvailabilityItem[]
}

export interface WorkerProjectionItem {
  workerId: string
  instanceId?: string | null
  nodeId?: string | null
  scopeKey?: string | null
  displayName?: string | null
  runtimeKind?: string | null
  model?: string | null
  status?: string | null
  permissionMode?: RuntimePermissionMode | string | null
  isolationMode?: RuntimeIsolationMode | string | null
  activeExecutions: number
  maxConcurrentExecutions: number
  lastHeartbeatEpochMs: number
  stale: boolean
  activeExecutionIds: string[]
  tags: string[]
}

export interface FleetProjectionSnapshot {
  scopeKey?: string | null
  totalNodes: number
  activeNodes: number
  pendingApprovalNodes: number
  drainingNodes: number
  revokedNodes: number
  totalRuntimeInstances: number
  readyRuntimeInstances: number
  busyRuntimeInstances: number
  totalCapacitySlots: number
  usedCapacitySlots: number
  projectedAtEpochMs: number
  workers: WorkerProjectionItem[]
}

export interface EvidenceProjectionItem {
  evidenceId: string
  scopeKey?: string | null
  taskId?: string | null
  executionId?: string | null
  kind?: string | null
  location?: string | null
  summary?: string | null
  contentRef?: string | null
  producerActorId?: string | null
  createdAtEpochMs: number
}

export type NeedsYouItemKind =
  | "ESCALATION"
  | "PENDING_CONSENT"
  | "PENDING_REVIEW"
  | "PENDING_HANDOFF"
  | "BLOCKED_TASK"
  | "FALSIFIED_DECISION"
  | "PENDING_NODE_APPROVAL"

export type NeedsYouItemUrgency = "CRITICAL" | "HIGH" | "NORMAL" | "LOW"

export interface NeedsYouProjectionItem {
  itemId: string
  kind: NeedsYouItemKind | string
  urgency: NeedsYouItemUrgency | string
  scopeKey?: string | null
  workId?: string | null
  taskId?: string | null
  executionId?: string | null
  entityRef?: string | null
  title: string
  reason?: string | null
  recommendedAction?: string | null
  waitingSinceEpochMs: number
  waitAgeMs: number
}

export interface AttentionSummarySnapshot {
  scopeKey?: string | null
  totalNeedsYouCount: number
  openEscalationCount: number
  openHumanWaitCount: number
  pendingConsentCount: number
  pendingReviewCount: number
  pendingHandoffCount: number
  blockedTaskCount: number
  oldestOpenWaitAgeMs: number
  answeredEscalationCount: number
  averageResponseLatencyMs: number
  p95ResponseLatencyMs: number
  computedAtEpochMs: number
  topUrgentItems: NeedsYouProjectionItem[]
}

export interface DossierSlotItem {
  slotId: string
  scopeKey?: string | null
  workId?: string | null
  taskId?: string | null
  slotKey: string
  title: string
  watermark: number
  contentMarkdown: string
  contentSha256?: string | null
  updatedBy?: NativeHaActor | null
  createdAtEpochMs: number
  updatedAtEpochMs: number
  version: number
  sourceRefs: string[]
  metadata?: Record<string, unknown>
}

export interface DossierSourceItem {
  entityType: string
  entityId: string
  scopeKey?: string | null
  taskId?: string | null
  titleOrSummary?: string | null
  updatedAtEpochMs: number
  version: number
}

export interface DossierSourcePage {
  scopeKey?: string | null
  sinceWatermark: number
  nextWatermark: number
  totalMatching: number
  hasMore: boolean
  items: DossierSourceItem[]
}

export interface UpsertDossierSlotInput {
  slotId?: string
  scopeKey?: string
  scope?: string
  workId?: string
  taskId?: string
  slotKey?: string
  title: string
  summary?: string
  contentMarkdown?: string
  citations?: string[]
  sourceEntityRefs?: string[]
  sourceRefs?: string[]
  expectedWatermark?: number
  newWatermark?: number
  watermark?: number
}

export interface BlockerNodeItem {
  code?: string | null
  entityType?: string | null
  entityId?: string | null
  status?: string | null
  message?: string | null
  remediationHint?: string | null
  details?: Record<string, unknown>
  children?: BlockerNodeItem[]
}

export interface BlockerExplanationSnapshot {
  entityRef: string
  entityType?: string | null
  entityId?: string | null
  status?: string | null
  blocked: boolean
  summary: string
  explainedAtEpochMs: number
  root?: BlockerNodeItem | null
  blockers: BlockerNodeItem[]
}

export interface HostingCredentialRefSpec {
  credentialRefId?: string | null
  provider?: string | null
  alias?: string | null
  envVarName?: string | null
  secretStoreKey?: string | null
  expiresAtEpochMs?: number
  scopes?: string[]
}

export interface RuntimeInstanceItem {
  instanceId: string
  scopeKey?: string | null
  nodeId?: string | null
  displayName?: string | null
  runtimeKind: string
  model?: string | null
  endpointUrl?: string | null
  status: RuntimeInstanceStatus | string
  permissionMode?: RuntimePermissionMode | string | null
  isolationMode?: RuntimeIsolationMode | string | null
  hostingCredential?: HostingCredentialRefSpec | null
  maxConcurrentExecutions: number
  activeExecutions: number
  lastHeartbeatEpochMs: number
  createdAtEpochMs: number
  updatedAtEpochMs: number
  version: number
  tags: string[]
  allowedAgents: string[]
  metadata?: Record<string, unknown>
}

export interface RegisterRuntimeInstanceInput {
  instanceId?: string
  scopeKey?: string
  nodeId?: string
  displayName?: string
  runtimeKind: string
  model?: string
  endpointUrl?: string
  status?: RuntimeInstanceStatus
  permissionMode?: RuntimePermissionMode | string
  isolationMode?: RuntimeIsolationMode | string
  hostingCredential?: HostingCredentialRefSpec
  maxConcurrentExecutions?: number
  tags?: string[]
  allowedAgents?: string[]
  metadata?: Record<string, unknown>
}

export interface HeartbeatRuntimeInstanceInput {
  instanceId: string
  activeExecutions?: number
  status?: RuntimeInstanceHeartbeatStatus | string
}

export interface DeregisterRuntimeInstanceInput {
  instanceId: string
  reason?: string
}

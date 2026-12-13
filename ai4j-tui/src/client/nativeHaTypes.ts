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

export interface TaskProjectionItem {
  taskId: string
  workId?: string | null
  scopeKey?: string | null
  title: string
  goal?: string | null
  status: string
  presetId?: string | null
  frozenContractPinned?: boolean
  activeExecutionId?: string | null
  activeExecutionStatus?: string | null
  activeWorkerId?: string | null
  latestSubmissionId?: string | null
  latestSubmissionDigest?: string | null
  reviewApproved?: boolean
  consentSatisfied?: boolean
  blocked?: boolean
  blockedSummary?: string | null
  evidenceCount?: number
  openEscalationCount?: number
  pendingGateCount?: number
  pendingWitnessGates?: string[]
  capabilities?: CapabilityAvailabilityItem[]
  version?: number
  createdAtEpochMs?: number
  updatedAtEpochMs?: number
}

export interface WorkProjectionItem {
  workId: string
  scopeKey?: string | null
  title: string
  goal?: string | null
  status: string
  totalTasks: number
  completedTasks: number
  runningTasks: number
  blockedTasks: number
  failedTasks: number
  openEscalations: number
  progressRatio: number
  taskIds?: string[]
  blockerSummaries?: string[]
  capabilities?: CapabilityAvailabilityItem[]
  version?: number
  createdAtEpochMs?: number
  updatedAtEpochMs?: number
}

export interface WorkerProjectionItem {
  workerId?: string
  instanceId?: string
  nodeId?: string | null
  status?: string
  runtimeKind?: string | null
  activeExecutionId?: string | null
  activeTaskId?: string | null
  activeExecutions?: number
  maxConcurrentExecutions?: number
  lastHeartbeatEpochMs?: number
  [key: string]: unknown
}

export interface FleetProjectionSnapshot {
  scopeKey?: string | null
  totalNodes?: number
  onlineNodes?: number
  offlineNodes?: number
  totalRuntimeInstances?: number
  readyRuntimeInstances?: number
  activeExecutions?: number
  [key: string]: unknown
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
  createdAtEpochMs?: number
}

export interface AttentionSummarySnapshot {
  scopeKey?: string | null
  totalNeedsYou?: number
  openEscalations?: number
  pendingReviews?: number
  pendingConsents?: number
  blockedTasks?: number
  [key: string]: unknown
}

export interface NeedsYouProjectionItem {
  itemId?: string
  kind?: string
  severity?: string
  title?: string
  summary?: string
  entityType?: string
  entityId?: string
  taskId?: string | null
  actionHint?: string | null
  [key: string]: unknown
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
  contentSha256?: string
  updatedBy?: NativeHaActor | null
  sourceRefs?: string[]
  version?: number
  createdAtEpochMs?: number
  updatedAtEpochMs?: number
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
  workId?: string
  taskId?: string
  slotKey?: string
  title: string
  summary: string
  contentMarkdown?: string
  citations?: string[]
  sourceEntityRefs?: string[]
  sourceRefs?: string[]
  expectedWatermark?: number
  newWatermark?: number
}

export interface BlockerNodeItem {
  code?: string
  entityType?: string
  entityId?: string
  status?: string | null
  message?: string
  remediationHint?: string | null
  children?: BlockerNodeItem[]
}

export interface BlockerExplanationSnapshot {
  entityRef: string
  entityType?: string
  entityId?: string
  status?: string | null
  blocked: boolean
  summary: string
  explainedAtEpochMs?: number
  root?: BlockerNodeItem
  blockers?: BlockerNodeItem[]
}

export type RuntimeInstanceStatus = "READY" | "BUSY" | "DRAINING" | "OFFLINE" | "DEREGISTERED"

export interface HostingCredentialRefSpec {
  credentialRefId?: string
  provider?: string
  alias?: string
  envVarName?: string
  secretStoreKey?: string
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
  permissionMode?: string
  isolationMode?: string
  hostingCredential?: HostingCredentialRefSpec | null
  maxConcurrentExecutions: number
  activeExecutions: number
  lastHeartbeatEpochMs?: number
  tags?: string[]
  allowedAgents?: string[]
  metadata?: Record<string, unknown>
  version?: number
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
  permissionMode?: string
  isolationMode?: string
  hostingCredential?: HostingCredentialRefSpec
  maxConcurrentExecutions?: number
  tags?: string[]
  allowedAgents?: string[]
  metadata?: Record<string, unknown>
}

export interface HeartbeatRuntimeInstanceInput {
  instanceId: string
  activeExecutions?: number
  status?: RuntimeInstanceStatus | string
}

export interface DeregisterRuntimeInstanceInput {
  instanceId: string
  reason?: string
}

export interface ContinuationPacketItem {
  packetId: string
  scopeKey?: string | null
  taskId?: string | null
  executionId: string
  checkpointId?: string | null
  previousPacketId?: string | null
  stewardshipEpoch: number
  status: "CHECKPOINTED" | "HANDOFF_PENDING" | "ACCEPTED" | "TAKEN_OVER" | "SUPERSEDED" | "REVOKED" | string
  fromActor?: NativeHaActor | null
  toActor?: NativeHaActor | null
  stewardActor?: NativeHaActor | null
  confirmedByHuman?: NativeHaActor | null
  fromNodeId?: string | null
  toNodeId?: string | null
  workerId?: string | null
  leaseId?: string | null
  fencingToken?: number
  branchName?: string | null
  baseCommitSha?: string | null
  wipCommitSha?: string | null
  bundlePath?: string | null
  summary?: string | null
  reason?: string | null
  packetDigest?: string | null
  receiptRefs?: string[]
  evidenceIds?: string[]
  artifactIds?: string[]
  version?: number
}

export interface PeerCheckpointInput {
  packetId?: string
  executionId: string
  checkpointId?: string
  expectedStewardshipEpoch?: number
  nodeId?: string
  branchName?: string
  baseCommitSha?: string
  wipCommitSha?: string
  bundlePath?: string
  summary?: string
  receiptRefs?: string[]
  evidenceIds?: string[]
  artifactIds?: string[]
  metadata?: Record<string, unknown>
}

export interface PeerHandoffInput {
  packetId?: string
  executionId: string
  checkpointId?: string
  expectedStewardshipEpoch?: number
  toActor?: NativeHaActor | string
  fromNodeId?: string
  toNodeId?: string
  branchName?: string
  baseCommitSha?: string
  wipCommitSha?: string
  bundlePath?: string
  summary?: string
  reason?: string
  receiptRefs?: string[]
  evidenceIds?: string[]
  artifactIds?: string[]
}

export interface PeerAcceptInput {
  packetId: string
  expectedStewardshipEpoch?: number
  workerId?: string
  targetNodeId?: string
  leaseDurationMillis?: number
}

export interface PeerTakeoverInput {
  packetId?: string
  executionId: string
  expectedStewardshipEpoch?: number
  humanConfirmed: boolean
  reason: string
  newStewardActor?: NativeHaActor | string
  newWorkerId?: string
  targetNodeId?: string
  leaseDurationMillis?: number
  branchName?: string
  wipCommitSha?: string
  bundlePath?: string
  receiptRefs?: string[]
}

export interface AuditManifestSnapshot {
  schemaVersion?: string
  sliceId: string
  harnessId?: string
  tenantId?: string
  entriesFileName: string
  firstSeq: number
  lastSeq: number
  entryCount: number
  prevRootHash: string
  firstPrevChainHash: string
  lastChainHash: string
  entriesDigest: string
  exportedAtEpochMs?: number
  exportedBy?: string
  rootHash: string
}

export interface DeliveryCertificateSnapshot {
  schemaVersion?: string
  certificateId: string
  harnessId?: string
  scopeKey?: string | null
  workId?: string | null
  taskId: string
  taskTitle?: string | null
  taskStatus: string
  executionId?: string | null
  submissionId: string
  submissionVersion?: number
  submissionDigest: string
  allGatesPassed: boolean
  auditSliceId?: string | null
  auditRootHash?: string | null
  auditChainTipHash?: string | null
  issuedAtEpochMs?: number
  issuedBy?: string | null
  completionDigest: string
}

export interface AuditVerificationSnapshot {
  valid: boolean
  verifiedSliceCount: number
  verifiedEntryCount: number
  certificateVerified: boolean
  chainTipHash?: string | null
  latestRootHash?: string | null
  failures: string[]
}

export interface DocSyncRecordItem {
  docId: string
  entityType: string
  entityId: string
  scopeKey?: string | null
  relativePath: string
  status: string
  conflictSummary?: string | null
  conflictBaseBody?: string | null
  conflictLocalBody?: string | null
  conflictCenterBody?: string | null
  version?: number
}

export interface DocStatusReportSnapshot {
  scopeKey?: string | null
  gitLocked: boolean
  cleanCount: number
  localModifiedCount: number
  centerModifiedCount: number
  conflictCount: number
  frontmatterViolationCount: number
  missingLocalCount: number
  entries: Array<{
    docId: string
    entityType: string
    entityId: string
    relativePath: string
    status: string
    detail?: string | null
  }>
}

export type DocConflictStrategy = "resolve" | "discard_local" | "overwrite_center"

export interface ResolveDocSyncConflictInput {
  docId: string
  strategy: DocConflictStrategy
  resolvedBody?: string
  docsDir?: string
}

export interface PublicLedgerExportInput {
  scope?: string
  publicDir?: string
  mode?: "PRIVATE_LOCAL_ONLY" | "PUBLIC_EXPORT_REDACT" | "PUBLIC_EXPORT_STRICT_REJECT"
}

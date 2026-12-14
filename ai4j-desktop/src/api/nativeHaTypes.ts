import type { HarnessActorInfo, HarnessBlockerExplanation, HarnessOverview, HarnessRelation } from "../types/harness"

export type { HarnessRelation }

export interface ReceiptFacets {
  accepted: boolean
  durable: boolean
  projected: boolean
  centerConfirmed: boolean
  replicaCaughtUp: boolean
  revision: number
  cutDigest?: string | null
}

export interface CapabilityAvailability {
  action: string
  available: boolean
  reasonCode: string
  explanation: string
  nextStep?: string | null
}

export interface TaskViewModel {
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
  version?: number
  createdAtEpochMs?: number
  updatedAtEpochMs?: number
  pendingWitnessGates?: string[]
  capabilities?: CapabilityAvailability[]
  receiptFacets?: ReceiptFacets | null
}

export interface WorkViewModel {
  workId: string
  scopeKey?: string | null
  title: string
  goal?: string | null
  status: string
  version?: number
  totalTasks: number
  completedTasks: number
  runningTasks: number
  blockedTasks: number
  failedTasks: number
  openEscalations: number
  progressRatio: number
  createdAtEpochMs?: number
  updatedAtEpochMs?: number
  taskIds?: string[]
  blockerSummaries?: string[]
  capabilities?: CapabilityAvailability[]
  receiptFacets?: ReceiptFacets | null
}

export interface WorkerViewModel {
  workerId: string
  instanceId?: string | null
  nodeId?: string | null
  scopeKey?: string | null
  displayName?: string | null
  runtimeKind?: string | null
  model?: string | null
  status: string
  permissionMode?: string | null
  isolationMode?: string | null
  activeExecutions: number
  maxConcurrentExecutions: number
  lastHeartbeatEpochMs?: number
  stale?: boolean
  activeExecutionIds?: string[]
  tags?: string[]
  worktreePath?: string | null
}

export interface FleetViewModel {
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
  projectedAtEpochMs?: number
  workers: WorkerViewModel[]
  receiptFacets?: ReceiptFacets | null
}

export interface EvidenceViewModel {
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

export interface NeedsYouItem {
  itemId: string
  kind: "ESCALATION" | "PENDING_CONSENT" | "PENDING_REVIEW" | "PENDING_HANDOFF" | "BLOCKED_TASK" | "FALSIFIED_DECISION" | "PENDING_NODE_APPROVAL" | string
  urgency: "CRITICAL" | "HIGH" | "NORMAL" | "LOW" | string
  scopeKey?: string | null
  workId?: string | null
  taskId?: string | null
  executionId?: string | null
  entityRef?: string | null
  title: string
  reason?: string | null
  recommendedAction?: string | null
  waitingSinceEpochMs?: number
  waitAgeMs?: number
}

export interface AttentionSummary {
  scopeKey?: string | null
  totalNeedsYouCount: number
  openEscalationCount: number
  openHumanWaitCount: number
  pendingConsentCount: number
  pendingReviewCount: number
  pendingHandoffCount: number
  blockedTaskCount: number
  oldestOpenWaitAgeMs?: number
  answeredEscalationCount?: number
  averageResponseLatencyMs?: number
  p95ResponseLatencyMs?: number
  computedAtEpochMs?: number
  topUrgentItems?: NeedsYouItem[]
}

export interface DossierSlotRecord {
  slotId: string
  scopeKey?: string | null
  workId?: string | null
  taskId?: string | null
  slotKey?: string | null
  title: string
  watermark: number
  contentMarkdown: string
  contentSha256?: string | null
  updatedBy?: HarnessActorInfo | null
  createdAtEpochMs?: number
  updatedAtEpochMs?: number
  version?: number
  sourceRefs?: string[]
  metadata?: Record<string, unknown>
}

export interface DossierSourcePage {
  scopeKey?: string | null
  sinceWatermark?: number
  nextWatermark?: number
  totalMatching?: number
  hasMore?: boolean
  nextCursor?: string | null
  items: unknown[]
}

export interface WorktreeMaterializationSpec {
  enabled: boolean
  targetWorktreePath?: string | null
  branchName?: string | null
  sourceBundlePath?: string | null
  baseCommitSha?: string | null
  wipCommitSha?: string | null
  cleanCheckout?: boolean
}

export interface ContinuationPacketRecord {
  packetId: string
  scopeKey?: string | null
  taskId?: string | null
  executionId: string
  checkpointId?: string | null
  previousPacketId?: string | null
  stewardshipEpoch: number
  status: "CHECKPOINTED" | "HANDOFF_PENDING" | "ACCEPTED" | "TAKEN_OVER" | "SUPERSEDED" | "REVOKED" | string
  fromActor?: HarnessActorInfo | null
  toActor?: HarnessActorInfo | null
  stewardActor?: HarnessActorInfo | null
  confirmedByHuman?: HarnessActorInfo | null
  fromNodeId?: string | null
  toNodeId?: string | null
  workerId?: string | null
  leaseId?: string | null
  fencingToken?: number
  branchName?: string | null
  baseCommitSha?: string | null
  wipCommitSha?: string | null
  bundlePath?: string | null
  materializeWorktree?: WorktreeMaterializationSpec | null
  summary?: string | null
  reason?: string | null
  packetDigest?: string | null
  createdAtEpochMs?: number
  updatedAtEpochMs?: number
  acceptedAtEpochMs?: number
  takenOverAtEpochMs?: number
  version?: number
  receiptRefs?: string[]
  evidenceIds?: string[]
  artifactIds?: string[]
}

export interface DeliveryCertificateRecord {
  schemaVersion?: string
  certificateId: string
  harnessId?: string | null
  scopeKey?: string | null
  workId?: string | null
  taskId: string
  taskTitle?: string | null
  taskStatus?: string | null
  executionId?: string | null
  submissionId?: string | null
  submissionVersion?: number
  submissionDigest?: string | null
  commitSha?: string | null
  treeHash?: string | null
  diffDigest?: string | null
  frozenContractDigest?: string | null
  submitterActor?: string | null
  completerActor?: string | null
  consenterActor?: string | null
  consentId?: string | null
  consentDigest?: string | null
  allGatesPassed: boolean
  auditSliceId?: string | null
  auditFirstSeq?: number
  auditLastSeq?: number
  auditRootHash?: string | null
  auditChainTipHash?: string | null
  issuedAtEpochMs?: number
  issuedBy?: string | null
  completionDigest?: string | null
  reviewerActors?: string[]
  reviewIds?: string[]
  evidenceIds?: string[]
  gateRunIds?: string[]
}

export interface AuditManifest {
  schemaVersion?: string
  sliceId: string
  harnessId?: string | null
  tenantId?: string | null
  entriesFileName?: string | null
  firstSeq: number
  lastSeq: number
  entryCount: number
  prevRootHash?: string | null
  firstPrevChainHash?: string | null
  lastChainHash?: string | null
  entriesDigest?: string | null
  certificateFileName?: string | null
  certificateDigest?: string | null
  exportedAtEpochMs?: number
  exportedBy?: string | null
  rootHash?: string | null
}

export interface AuditVerificationResult {
  valid: boolean
  verifiedSliceCount: number
  verifiedEntryCount: number
  certificateVerified: boolean
  chainTipHash?: string | null
  latestRootHash?: string | null
  failures: string[]
}

export interface NativeRuntimeInstanceRecord {
  instanceId: string
  scopeKey?: string | null
  nodeId?: string | null
  displayName?: string | null
  runtimeKind?: string | null
  model?: string | null
  endpointUrl?: string | null
  status: "READY" | "BUSY" | "DRAINING" | "OFFLINE" | "DEREGISTERED" | string
  permissionMode?: string | null
  isolationMode?: string | null
  maxConcurrentExecutions: number
  activeExecutions: number
  lastHeartbeatEpochMs?: number
  createdAtEpochMs?: number
  updatedAtEpochMs?: number
  version?: number
  tags?: string[]
  allowedAgents?: string[]
}

export type DocSyncStatusKind =
  | "CLEAN"
  | "LOCAL_MODIFIED"
  | "CENTER_MODIFIED"
  | "CONFLICT"
  | "FRONTMATTER_VIOLATION"
  | "MISSING_LOCAL"

export interface DocSyncStatusEntry {
  docId: string
  entityType: string
  entityId: string
  relativePath: string
  status: DocSyncStatusKind | string
  detail?: string | null
}

export interface DocSyncStatusReport {
  scopeKey?: string | null
  gitLocked: boolean
  cleanCount: number
  localModifiedCount: number
  centerModifiedCount: number
  conflictCount: number
  frontmatterViolationCount: number
  missingLocalCount: number
  entries: DocSyncStatusEntry[]
}

export interface DocSyncStatusResponse {
  report: DocSyncStatusReport
  enabled: boolean
  docsDir?: string | null
  pausedByGitLock: boolean
}

export interface DocSyncConflictRecord {
  docId: string
  entityType: string
  entityId: string
  scopeKey?: string | null
  relativePath: string
  status: DocSyncStatusKind | string
  conflictSummary?: string | null
  conflictBaseBody?: string | null
  conflictLocalBody?: string | null
  conflictCenterBody?: string | null
  updatedAtEpochMs?: number
  version?: number
}

export interface DocMaterializeResult {
  scopeKey?: string | null
  pausedByGitLock: boolean
  materializedCount: number
  unchangedCount: number
  writtenPaths?: string[]
}

export interface DocSyncChangeItem {
  docId: string
  entityType: string
  entityId: string
  relativePath: string
  action: string
  detail?: string | null
}

export interface DocSyncPlan {
  scopeKey?: string | null
  pausedByGitLock: boolean
  pushCount: number
  pullCount: number
  conflictCount: number
  frontmatterViolationCount: number
  changes?: DocSyncChangeItem[]
}

export interface DocSyncResult {
  scopeKey?: string | null
  pausedByGitLock: boolean
  clean: boolean
  pushedToCenterCount: number
  pulledToLocalCount: number
  conflictCount: number
  frontmatterViolationCount: number
  echoSuppressedCount?: number
  changes?: DocSyncChangeItem[]
}

export interface DocConflictResolutionResult {
  docId: string
  entityType?: string | null
  entityId?: string | null
  relativePath?: string | null
  strategy: string
  resultingStatus?: string | null
  contentSha256?: string | null
}

export interface PublicLedgerExportResult {
  mode?: string | null
  scopeKey?: string | null
  pausedByGitLock: boolean
  exportedCount: number
  redactedCount: number
  exportedFiles?: string[]
  redactionFindings?: string[]
}

export interface PublicLedgerImportResult {
  pausedByGitLock: boolean
  importedCount: number
  updatedCount: number
  unchangedCount: number
  skippedNonWhitelistedCount: number
  importedEntityRefs?: string[]
}

export interface DutyQuietHoursPolicy {
  enabled: boolean
  startHour: number
  endHour: number
  zoneId?: string | null
  bypassForCritical: boolean
}

export interface DutyGuardrailPolicy {
  globalMaxRunsPerDay: number
  globalMaxTokensPerDay: number
  globalMaxCostUsdPerDay: number
  defaultScheduleMaxRunsPerDay: number
  defaultScheduleMaxTokensPerDay: number
  defaultScheduleMaxCostUsdPerDay: number
  maxConsecutiveFailures: number
  zoneId?: string | null
  globalPaused: boolean
  quietHours?: DutyQuietHoursPolicy | null
}

export interface DutyDailyUsage {
  dateKey?: string | null
  runs: number
  tokens: number
  costUsd: number
  lastRecordedAtEpochMs?: number
}

export interface DutyScheduleRow {
  scheduleId: string
  scheduleName: string
  circuitStatus: "HEALTHY" | "PAUSED_CIRCUIT_OPEN" | string
  consecutiveFailures: number
  maxConsecutiveFailures: number
  totalFailures?: number
  totalSuccesses?: number
  lastFailureReason?: string | null
  openedAtEpochMs?: number
  runsToday: number
  maxRunsPerDay: number
  tokensToday: number
  maxTokensPerDay: number
  costUsdToday: number
  maxCostUsdPerDay: number
}

export interface DutyStatusSnapshot {
  ok?: boolean
  globalPaused: boolean
  globalPauseReason?: string | null
  globalPausedBy?: string | null
  globalPausedAtEpochMs?: number
  quietNow: boolean
  todayDateKey?: string | null
  openCircuitsCount: number
  policy: DutyGuardrailPolicy
  globalUsageToday: DutyDailyUsage
  schedules: DutyScheduleRow[]
  needsYouCount?: number
}

export interface DelegatedExecutionTokenRecord {
  tokenId: string
  scopeKey?: string | null
  taskId?: string | null
  executionId?: string | null
  runtimeSessionId?: string | null
  allowedActions: string[]
  issuedBy?: HarnessActorInfo | null
  issuedAtEpochMs?: number
  expiresAtEpochMs: number
  rationale?: string | null
  revoked: boolean
  revokedAtEpochMs?: number
  revokedBy?: HarnessActorInfo | null
  revokeReason?: string | null
}

export interface StorageStatusSnapshot {
  ok?: boolean
  mode: string
  dialect: string
  workspaceId?: string | null
  harnessId?: string | null
  sqlite: boolean
  databasePath?: string | null
  exists?: boolean
  databaseSizeBytes?: number
  walSizeBytes?: number
  shmExists?: boolean
  journalMode?: string | null
  autoVacuumMode?: number
  migratedFromLegacyFile?: boolean
  migratedOnThisOpen?: boolean
  maintenanceRunCount?: number
  lastMaintenanceAtEpochMs?: number
  lastMaintenanceError?: string | null
}

export type ExplainEntityResponse = {
  ref?: string | null
  explanation: HarnessBlockerExplanation | null
}

export type NativeHaOverview = HarnessOverview

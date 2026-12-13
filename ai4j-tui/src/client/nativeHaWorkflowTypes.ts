import type { NativeHaActor } from "./nativeHaTypes.js"

export interface WorktreeMaterializationSpecItem {
  enabled: boolean
  targetWorktreePath?: string | null
  branchName?: string | null
  sourceBundlePath?: string | null
  baseCommitSha?: string | null
  wipCommitSha?: string | null
  cleanCheckout: boolean
}

export type ContinuationPacketStatus =
  | "CHECKPOINTED"
  | "HANDOFF_PENDING"
  | "ACCEPTED"
  | "TAKEN_OVER"
  | "SUPERSEDED"
  | "REVOKED"

export interface ContinuationPacketItem {
  packetId: string
  scopeKey?: string | null
  taskId?: string | null
  executionId: string
  checkpointId?: string | null
  previousPacketId?: string | null
  stewardshipEpoch: number
  status: ContinuationPacketStatus | string
  fromActor?: NativeHaActor | null
  toActor?: NativeHaActor | null
  stewardActor?: NativeHaActor | null
  confirmedByHuman?: NativeHaActor | null
  fromNodeId?: string | null
  toNodeId?: string | null
  workerId?: string | null
  leaseId?: string | null
  fencingToken: number
  branchName?: string | null
  baseCommitSha?: string | null
  wipCommitSha?: string | null
  bundlePath?: string | null
  materializeWorktree?: WorktreeMaterializationSpecItem | null
  summary?: string | null
  reason?: string | null
  packetDigest?: string | null
  createdAtEpochMs: number
  updatedAtEpochMs: number
  acceptedAtEpochMs: number
  takenOverAtEpochMs: number
  version: number
  receiptRefs: string[]
  evidenceIds: string[]
  artifactIds: string[]
  metadata?: Record<string, unknown>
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
  materializeWorktree?: WorktreeMaterializationSpecItem
  summary?: string
  reason?: string
  receiptRefs?: string[]
  evidenceIds?: string[]
  artifactIds?: string[]
  metadata?: Record<string, unknown>
}

export interface PeerAcceptInput {
  packetId: string
  expectedStewardshipEpoch?: number
  workerId?: string
  targetNodeId?: string
  leaseDurationMillis?: number
  materializeWorktree?: WorktreeMaterializationSpecItem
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
  materializeWorktree?: WorktreeMaterializationSpecItem
  receiptRefs?: string[]
}

export interface AuditManifestSnapshot {
  schemaVersion?: string | null
  sliceId: string
  harnessId?: string | null
  tenantId?: string | null
  entriesFileName: string
  firstSeq: number
  lastSeq: number
  entryCount: number
  prevRootHash: string
  firstPrevChainHash: string
  lastChainHash: string
  entriesDigest: string
  certificateFileName?: string | null
  certificateDigest?: string | null
  exportedAtEpochMs: number
  exportedBy?: string | null
  rootHash: string
}

export interface DeliveryCertificateSnapshot {
  schemaVersion?: string | null
  certificateId: string
  harnessId?: string | null
  scopeKey?: string | null
  workId?: string | null
  taskId: string
  taskTitle?: string | null
  taskStatus: string
  executionId?: string | null
  submissionId: string
  submissionVersion: number
  submissionDigest: string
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
  auditFirstSeq: number
  auditLastSeq: number
  auditRootHash?: string | null
  auditChainTipHash?: string | null
  issuedAtEpochMs: number
  issuedBy?: string | null
  completionDigest: string
  reviewerActors: string[]
  reviewIds: string[]
  reviewDigests: string[]
  evidenceIds: string[]
  evidenceDigests: string[]
  gateRunIds: string[]
  gateDigests: string[]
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

export type DocSyncStatus =
  | "CLEAN"
  | "LOCAL_MODIFIED"
  | "CENTER_MODIFIED"
  | "CONFLICT"
  | "FRONTMATTER_VIOLATION"
  | "MISSING_LOCAL"

export interface DocSyncRecordItem {
  docId: string
  entityType: string
  entityId: string
  scopeKey?: string | null
  relativePath: string
  status: DocSyncStatus | string
  baseFrontmatterSha256?: string | null
  baseBodySha256?: string | null
  centerBodySha256?: string | null
  localBodySha256?: string | null
  lastMaterializedSha256?: string | null
  baseEntityVersion: number
  lastMaterializedAtEpochMs: number
  lastSyncedAtEpochMs: number
  conflictSummary?: string | null
  conflictBaseBody?: string | null
  conflictLocalBody?: string | null
  conflictCenterBody?: string | null
  updatedAtEpochMs: number
  version: number
}

export interface DocStatusEntryItem {
  docId: string
  entityType: string
  entityId: string
  relativePath: string
  status: DocSyncStatus | string
  detail?: string | null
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
  entries: DocStatusEntryItem[]
}

export interface DocMaterializeResultSnapshot {
  scopeKey?: string | null
  pausedByGitLock: boolean
  materializedCount: number
  unchangedCount: number
  writtenPaths: string[]
}

export type DocSyncChangeAction =
  | "NO_OP"
  | "PUSH_LOCAL_TO_CENTER"
  | "PULL_CENTER_TO_LOCAL"
  | "CONFLICT"
  | "REJECT_FRONTMATTER_EDIT"
  | "SKIP_ECHO_SUPPRESSED"

export interface DocSyncChangeItem {
  docId: string
  entityType: string
  entityId: string
  relativePath: string
  action: DocSyncChangeAction | string
  detail?: string | null
}

export interface DocSyncPlanSnapshot {
  scopeKey?: string | null
  pausedByGitLock: boolean
  pushCount: number
  pullCount: number
  conflictCount: number
  frontmatterViolationCount: number
  changes: DocSyncChangeItem[]
}

export interface DocSyncResultSnapshot {
  scopeKey?: string | null
  pausedByGitLock: boolean
  clean: boolean
  pushedToCenterCount: number
  pulledToLocalCount: number
  conflictCount: number
  frontmatterViolationCount: number
  echoSuppressedCount: number
  changes: DocSyncChangeItem[]
}

export interface DocConflictResolutionResultSnapshot {
  docId: string
  entityType: string
  entityId: string
  relativePath: string
  strategy: string
  resultingStatus: DocSyncStatus | string
  contentSha256?: string | null
}

export type DocConflictStrategy = "resolve" | "discard_local" | "overwrite_center"

export interface ResolveDocSyncConflictInput {
  docId: string
  strategy: DocConflictStrategy
  resolvedBody?: string
  docsDir?: string
}

export type PublicSyncMode =
  | "PRIVATE_LOCAL_ONLY"
  | "PUBLIC_EXPORT_REDACT"
  | "PUBLIC_EXPORT_STRICT_REJECT"

export interface PublicLedgerExportInput {
  scope?: string
  publicDir?: string
  mode?: PublicSyncMode
}

export interface PublicLedgerExportResultSnapshot {
  mode: PublicSyncMode | string
  scopeKey?: string | null
  pausedByGitLock: boolean
  exportedCount: number
  redactedCount: number
  exportedFiles: string[]
  redactionFindings: string[]
}

export interface PublicLedgerImportResultSnapshot {
  pausedByGitLock: boolean
  importedCount: number
  updatedCount: number
  unchangedCount: number
  skippedNonWhitelistedCount: number
  importedEntityRefs: string[]
}

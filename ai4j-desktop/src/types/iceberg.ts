import type { AsyncSyncConflictItem, SyncConflictState, SyncFieldConflict } from "../lib/workbenchOverview"
import type { ResidentCeoProposal } from "../lib/residentCeoTypes"
import type { HarnessTask } from "../types"

export type IcebergInboxCategory = "escalation" | "decision" | "approval" | "exception"
export type IcebergInboxSource = "local" | "center"
export type IcebergWorkbenchTab = "chat"

export interface IcebergInboxItem {
  id: string; category: IcebergInboxCategory; source: IcebergInboxSource
  workspacePath?: string | null; workspaceName: string; scopeKey?: string | null
  centerProfileId?: string | null; centerName?: string | null; projectKey?: string | null
  title: string; summary?: string | null; status: string
  createdAtEpochMs?: number; updatedAtEpochMs?: number
  taskId?: string | null; executionId?: string | null; primarySessionId?: string | null
  submissionId?: string | null; escalationId?: string | null; decisionId?: string | null
  submissionDigest?: string | null; commitSha?: string | null; treeHash?: string | null
  evidenceCount?: number; reviewVerdict?: string | null; blockingFindingsCount?: number
  diffStat?: string | null; completionClaim?: string | null
  question?: string | null; options?: string[]; recommendedOption?: string | null
  chosenOption?: string | null; rationale?: string | null; alternatives?: string[]
  blockedReason?: string | null; error?: string | null
  code?: string | null; localBranch?: string | null; remoteBranch?: string | null
  takenOverBy?: string | null; staleLeaseEpoch?: number | null; currentLeaseEpoch?: number | null
  localWorkPreserved?: boolean; hasLocalChanges?: boolean; fieldConflicts?: SyncFieldConflict[]
  syncState?: SyncConflictState
  proposal?: ResidentCeoProposal
}

export interface IcebergInboxCounts {
  escalation: number; decision: number; approval: number; exception: number
}

export interface IcebergWorkspaceInboxSummary {
  workspacePath?: string | null; workspaceName?: string; scopeKey?: string | null
  runningSessionIds: string[]; pendingSessionIds: string[]
  runningTaskCount: number; pendingItemCount: number
}

export interface IcebergGlobalInboxResponse {
  workspacesScanned: number; totalCount: number; counts: IcebergInboxCounts
  items: IcebergInboxItem[]; syncConflicts?: AsyncSyncConflictItem[]; workspaceSummaries?: IcebergWorkspaceInboxSummary[]
}

export interface IcebergEnrichedTask extends HarnessTask {
  submissionDigest?: string | null; commitSha?: string | null; treeHash?: string | null
  evidenceCount?: number; reviewVerdict?: string | null; blockingFindingsCount?: number
  diffStat?: string | null
}

export interface IcebergTaskInspectTarget {
  taskId: string; workspacePath?: string | null; source?: IcebergInboxSource
  initialSection?: "summary" | "evidence" | "docs" | "diff" | "explain"
}

export interface IcebergSecretDraft {
  target: "runtime" | "provider"; name: string; providerId?: string
  baseUrl?: string; model?: string; runtimeType?: "ai4j-sdk" | "acp" | "a2a"; secret: string
}

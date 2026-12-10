import type { HarnessTask } from "../types"

export type IcebergInboxCategory = "escalation" | "decision" | "approval" | "exception"
export type IcebergInboxSource = "local" | "center"
export type IcebergWorkbenchTab = "chat"

export interface IcebergInboxItem {
  id: string
  category: IcebergInboxCategory
  source: IcebergInboxSource
  workspacePath?: string | null
  workspaceName: string
  scopeKey?: string | null
  centerProfileId?: string | null
  centerName?: string | null
  projectKey?: string | null
  title: string
  summary?: string | null
  status: string
  createdAtEpochMs?: number
  updatedAtEpochMs?: number
  taskId?: string | null
  executionId?: string | null
  primarySessionId?: string | null
  submissionId?: string | null
  escalationId?: string | null
  decisionId?: string | null
  // Approval anchor fields (CH4)
  submissionDigest?: string | null
  commitSha?: string | null
  treeHash?: string | null
  evidenceCount?: number
  reviewVerdict?: string | null
  blockingFindingsCount?: number
  diffStat?: string | null
  completionClaim?: string | null
  // Escalation fields
  question?: string | null
  options?: string[]
  recommendedOption?: string | null
  // Decision fields
  chosenOption?: string | null
  rationale?: string | null
  alternatives?: string[]
  // Exception fields
  blockedReason?: string | null
  error?: string | null
}

export interface IcebergInboxCounts {
  escalation: number
  decision: number
  approval: number
  exception: number
}

export interface IcebergWorkspaceInboxSummary {
  workspacePath?: string | null
  workspaceName?: string
  scopeKey?: string | null
  runningSessionIds: string[]
  pendingSessionIds: string[]
  runningTaskCount: number
  pendingItemCount: number
}

export interface IcebergGlobalInboxResponse {
  workspacesScanned: number
  totalCount: number
  counts: IcebergInboxCounts
  items: IcebergInboxItem[]
  workspaceSummaries?: IcebergWorkspaceInboxSummary[]
}

export interface IcebergTraceDecisionHit {
  decisionId: string
  taskId?: string | null
  question: string
  chosenOption?: string | null
  status: string
  rationale?: string | null
  whyNot?: string | null
  alternatives?: string[]
  rejectedReason?: string | null
  createdAtEpochMs?: number
}

export interface IcebergTraceFactHit {
  factId: string
  taskId?: string | null
  statement: string
  source?: string | null
  confidence?: string | null
  status?: string | null
  observedCommit?: string | null
  createdAtEpochMs?: number
}

export interface IcebergTraceTaskHit {
  taskId: string
  title: string
  status: string
  goal?: string | null
  commitSha?: string | null
  updatedAtEpochMs?: number
}

export interface IcebergTraceEvidenceHit {
  evidenceId: string
  taskId?: string | null
  kind?: string | null
  summary?: string | null
  location?: string | null
  createdAtEpochMs?: number
}

export interface IcebergTraceSubmissionHit {
  submissionId: string
  taskId: string
  submissionDigest?: string | null
  commitSha?: string | null
  completionClaim?: string | null
  verificationNotes?: string | null
  createdAtEpochMs?: number
}

export interface IcebergTraceResponse {
  query: string
  totalMatches: number
  decisions: IcebergTraceDecisionHit[]
  facts: IcebergTraceFactHit[]
  tasks: IcebergTraceTaskHit[]
  evidence: IcebergTraceEvidenceHit[]
  submissions: IcebergTraceSubmissionHit[]
}

export interface IcebergEnrichedTask extends HarnessTask {
  submissionDigest?: string | null
  commitSha?: string | null
  treeHash?: string | null
  evidenceCount?: number
  reviewVerdict?: string | null
  blockingFindingsCount?: number
  diffStat?: string | null
}

export interface IcebergTaskInspectTarget {
  taskId: string
  workspacePath?: string | null
  source?: IcebergInboxSource
  initialSection?: "summary" | "evidence" | "docs" | "diff" | "explain"
}

export interface IcebergSecretDraft {
  target: "runtime" | "provider"
  name: string
  providerId?: string
  baseUrl?: string
  model?: string
  runtimeType?: "ai4j-sdk" | "acp" | "a2a"
  secret: string
}

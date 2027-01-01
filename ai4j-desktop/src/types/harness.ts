import type { DeliverableItem } from "../types"
import type {
  AcpPresetItem, DetectedCliInstallation, InboundA2aServerStatus,
  RuntimeInstanceItem, RuntimePoolSummary,
} from "../runtimeTypes"
import type {
  DecisionsPointEvaluationRecord, DecisionsPointItem,
  DecisionsProviderItem, DecisionsSettings,
} from "./decisions"
import type { SurfaceOverlapAdvisory } from "./surfaceOverlap"

export interface HarnessActorInfo { kind?: string; id?: string }
export interface HarnessBlockerNode {
  code?: string; entityType?: string; entityId?: string; status?: string
  message?: string; remediationHint?: string
  details?: Record<string, unknown>; children?: HarnessBlockerNode[]
}
export interface HarnessBlockerExplanation {
  entityRef?: string; entityType?: string; entityId?: string; status?: string
  blocked: boolean; summary?: string; explainedAtEpochMs?: number
  root?: HarnessBlockerNode | null; blockers?: HarnessBlockerNode[]
}

export interface SessionTaskLinkInfo {
  sessionId: string; title?: string; archived?: boolean; archivedAt?: number; updatedAt?: number; lastTaskId?: string
}

export interface HarnessTaskResumableContext {
  originSessionId?: string | null; originSessionTitle?: string | null
  originSessionArchived?: boolean; originSessionArchivedAt?: number
  latestSubmissionVersion?: string | null
  results?: string[]; constraints?: string[]
  evidence?: HarnessEvidence[]; deliverables?: DeliverableItem[]; unfinishedItems?: string[]
}

export interface CreateHarnessTaskInput {
  title: string; goal?: string; plan?: string; verticalKind?: string; workId?: string
  targetNodeId?: string; assignedAgentId?: string; requiredTags?: string[]; tags?: string[]; autoStart?: boolean; primarySessionId?: string
}

export interface HarnessTask {
  taskId: string; scopeKey?: string; title: string; goal?: string; plan?: string
  status: "PLANNED" | "ACTIVE" | "WAITING" | "BLOCKED" | "IN_REVIEW" | "DONE" | "CANCELLED" | string
  blockedReason?: string | null; lastExecutionId?: string | null; submissionId?: string | null
  workId?: string | null; verticalKind?: string | null; targetNodeId?: string | null
  requiredTags?: string[]; assignedAgentId?: string | null; createdBy?: string | null
  createdAtEpochMs?: number; updatedAtEpochMs?: number; version?: number
  tags?: string[]; pinned?: boolean; packagePath?: string | null; artifactNames?: string[]
  primarySessionId?: string | null; primarySessionTitle?: string | null
  primarySessionArchived?: boolean; primarySessionArchivedAt?: number
  linkedSessionIds?: string[]; linkedSessions?: SessionTaskLinkInfo[]
  resumableAcrossSessions?: boolean; latestSubmissionVersion?: string | null
  deliverableItems?: DeliverableItem[]; resumableContext?: HarnessTaskResumableContext | null
  metadata?: Record<string, unknown>
}
export interface HarnessExecution {
  executionId: string; taskId?: string | null; sessionId?: string | null; status: string; attempt?: number
  workerId?: string | null; leaseId?: string | null; fencingToken?: number
  targetNodeId?: string | null; inputSummary?: string | null; updatedAtEpochMs?: number; version?: number
}
export interface HarnessSubmission {
  submissionId: string; taskId: string; executionId?: string | null
  submitter?: HarnessActorInfo; producer?: string; submissionVersion?: string
  completionClaim?: string; verificationNotes?: string; verificationSummary?: string
  submissionDigest?: string; deliverables?: string[]; deliverableItems?: DeliverableItem[]
  evidenceIds?: string[]; knownGaps?: string[]; residualRisks?: string[]; uncoveredItems?: string[]
  createdAtEpochMs?: number
}
export interface HarnessExecutionReview {
  reviewId: string; submissionId: string; taskId: string; submissionDigest?: string
  reviewer?: HarnessActorInfo; verdict: "APPROVED" | "CHANGES_REQUESTED" | "REJECTED" | string
  findingsSummary?: string; rationale?: string
  findings?: Array<{ findingId?: string; severity?: string; summary?: string; location?: string; blocking?: boolean }>
  createdAtEpochMs?: number
}
export interface HarnessConsent {
  consentId: string; submissionId: string; taskId: string; submissionDigest?: string
  consenter?: HarnessActorInfo; approved: boolean; rationale?: string; consentedAtEpochMs?: number
}
export interface HarnessEscalation {
  escalationId: string; taskId?: string | null; executionId?: string | null; primarySessionId?: string | null
  question: string; options?: string[]; recommend?: string | null; reason?: string | null
  status: "OPEN" | "ANSWERED" | "RESOLVED" | string
  answer?: string | null; selectedOption?: string | null; createdAtEpochMs?: number
}
export interface HarnessFact {
  factId: string; taskId?: string | null; statement: string
  source?: string; confidence?: string; status?: string; evidenceIds?: string[]; createdAtEpochMs?: number
}
export interface HarnessDecision {
  decisionId: string; taskId?: string | null; primarySessionId?: string | null
  question: string; chosenOption?: string; rationale?: string
  status: "PROPOSED" | "ACCEPTED" | "REJECTED" | "FALSIFIED" | string
  reckonStatus?: "UNRECKONED" | "CONFIRMED" | "PARTIALLY_FALSIFIED" | "FALSIFIED" | string
  reckonSummary?: string | null; createdAtEpochMs?: number
}
/** Optional structured `do-anything` (`da`) verification details; every field is absent until a projection emits it. */
export interface HarnessDaEvidenceDetails {
  exitCode?: number | null
  coverageScope?: "PARTIAL" | "FULL" | string | null
  coveredModules?: string[] | null
  coverageExplanation?: string | null
  reportPath?: string | null
  compareRegressed?: boolean | null
  failures?: Array<{ step?: string; check?: string; expected?: string; actual?: string }> | null
}
export interface HarnessEvidence {
  evidenceId: string; taskId?: string | null; executionId?: string | null
  kind?: string; location?: string; summary?: string; createdAtEpochMs?: number
  contentRef?: string | null
  da?: HarnessDaEvidenceDetails | null
}
export interface HarnessRelation {
  relationId: string; type: string; fromKind: string; fromId: string; toKind: string; toId: string
}
export interface HarnessWork {
  workId: string; title: string; goal?: string; status?: string; taskIds?: string[]; metadata?: Record<string, unknown>
}
export interface HarnessTodo {
  todoId: string; title: string; notes?: string; status?: string; promotedTaskId?: string | null; metadata?: Record<string, unknown>
}
export interface HarnessBlueprint {
  blueprintId?: string; name: string; version: number; model?: string | null; description?: string | null
  capabilities?: string[]; allowedTools?: string[]; active?: boolean
}
export interface HarnessSquadRun {
  squadRunId: string; taskId?: string | null; leaderId: string; objective: string; status: string
  leaderTurnBudget?: number; leaderTurnsUsed?: number; memberIds?: string[]; synthesisReport?: string | null
}

export interface FleetNodeItem {
  nodeId: string; displayName?: string; topology?: string; status?: string
  maxConcurrentExecutions?: number; activeExecutions?: number
  writerEpochAtJoin?: number; lastSyncSeq?: number; tags?: string[]; allowedAgents?: string[]
}
export interface RemoteNodeConnection {
  id: string; name: string; baseUrl: string; token?: string; isLocal?: boolean
  status: "online" | "offline" | "error" | "unknown" | string
  latencyMs?: number; lastProbeAt?: number; tags?: string[]; error?: string | null
}
export interface HarnessEventItem {
  seq?: number; eventId?: string; eventType?: string; type?: string
  entityType?: string; entityId?: string; entityRefs?: string[]
  actor?: HarnessActorInfo; actorLabel?: string; timestampEpochMs?: number; createdAtEpochMs?: number
}
export interface SupervisoryAgendaItem {
  itemId?: string; kind?: string; entityId?: string; taskId?: string; submissionId?: string
  title?: string; summary?: string; priority?: number
}
export interface CloseoutSettings {
  profile: "standard" | "strict"; reviewOverride?: boolean | null; consentOverride?: boolean | null
  effectiveReview: boolean; effectiveConsent: boolean; autoReviewer: boolean
}
export interface ActiveGoal {
  id: string; title: string; details?: string
  status: "active" | "paused" | "completed" | "blocked" | string
  autoContinue?: boolean; maxGoalRounds?: number; roundsStarted?: number
  revision?: number; blockerCode?: string | null; updatedAtEpochMs?: number
}
export type AgentCategory = "subagent" | "team" | "worker"
export interface AgentActivityItem {
  id: string; category: AgentCategory; role?: string; label: string
  runtimeInstanceId?: string; runtimeType?: "ai4j-sdk" | "acp" | "a2a" | string; model?: string | null
  taskId?: string | null; refId?: string | null; executionId?: string | null; primarySessionId?: string | null
  status: "running" | "completed" | "failed" | string
  startedAtEpochMs?: number; startedAtMs?: number; durationMs?: number
  summary?: string; outputPreview?: string; liveOutput?: string
  steps?: Array<{ kind: string; name?: string; status?: string; summary?: string; ts?: number }>
  changedFiles?: string[]; error?: string | null; members?: string[]
}
export interface AgentsSnapshot {
  subagentTotal: number; subagentRunning: number; teamTotal: number; teamRunning: number
  workerTotal: number; workerRunning: number; activities: AgentActivityItem[]
}

export interface HarnessPresetItem {
  id: string; title: string; description?: string | null; verticalId?: string; layer?: string
  version?: string; kind?: string; defaultProfile?: string; outputShape?: string | null; validity?: string
}
export interface HarnessVerticalItem {
  id: string; title: string; version?: string; layer?: string; isDefault?: boolean; valid?: boolean
}
export interface HarnessTaskDocItem {
  name: string; relativePath?: string; dir?: string
  kind?: "html" | "markdown" | "json" | "code" | "text" | string
  path: string; content: string; truncated?: boolean; sizeBytes?: number
}
export interface HarnessTaskDocsResponse { taskId: string; packageDir?: string; docs: HarnessTaskDocItem[] }
export interface HarnessInspectResponse {
  kind: "agent" | "squad" | "preset" | string; id: string; name?: string; title?: string; role?: string
  description?: string; instructions?: string; preset?: string; hostAccess?: string; status?: string
  prompts?: string[]; skills?: string[]; runtimes?: string[]
  leader?: string; leaderTurnBudget?: number; workers?: string[]; synthesisReportPath?: string
  verticalId?: string; version?: string; presetKind?: string; outputShape?: string
  profiles?: string[]; templates?: Array<{ name: string; content?: string }>; summary?: string
}
export interface HarnessScheduleItem {
  scheduleId: string; scopeKey?: string; name: string; mode: "DETECT" | "REMEDIATE" | string
  cronExpression?: string; description?: string | null; enabled: boolean
  lastRunId?: string | null; lastRunSummary?: string | null; lastTriggeredAtEpochMs?: number
  metadata?: Record<string, unknown>
}
export interface HarnessScheduleRunItem {
  scheduleRunId: string; scheduleId: string; tickKey?: string; mode?: string; status?: string
  summary?: string | null; error?: string | null; createdAtEpochMs?: number
}

export interface AmbientChannelItem {
  id: string; type: "feishu" | "dingtalk" | "telegram" | "webhook" | string
  displayName: string; enabled: boolean; webhookUrl?: string; appId?: string; appKey?: string
  robotCode?: string; defaultChatId?: string; hasSecret?: boolean; callbackPath?: string
}
export interface SystemOneStatusSnapshot {
  enabled: boolean; backend?: string
  backendUsed: "harness-decisions" | "typesafe-systemone" | "llm-fallback" | "deterministic-rules" | string
  providerId?: string | null; vendor?: string | null; apiHost?: string; baseUrl?: string | null; model?: string
  managedByHarnessDecisions?: boolean; hasApiKey?: boolean; allowLlmFallback?: boolean
  dailyAlertBudget?: number; dailyAlertsUsed?: number
  totalTicks: number; zeroCostFilteredCount: number; systemOneEvaluatedCount: number
  ignoredCount: number; digestCount: number; wakeupCount: number; escalateCount: number
  filterRatio: number; pendingDigestCount?: number
  recentAssessments?: Array<{
    tickId: string; source: string; summary?: string; decision: string; priority?: string
    confidence?: number; urgencyProbability?: number; usedSystemOne?: boolean
    backend?: string; reason?: string; atEpochMs?: number
  }>
}
export interface DreamProposalItem {
  proposalId: string; tier: "L1_HARNESS_RULE" | "L2_SKILL_PATCH" | string
  status: "PROPOSED" | "PROMOTED" | "DISMISSED" | string
  title: string; rationale?: string; ruleKind?: string; rulePayload?: string
  skillName?: string; promotedRuleId?: string; patchPath?: string; createdAtEpochMs?: number
}
export interface MorningBriefSnapshot {
  briefId: string; date: string; generatedAtEpochMs: number; delivered?: boolean
  activeFactsCount: number; invalidatedFactsCount: number; inReviewTasks: number; blockedTasks: number
  readyWorktrees?: string[]; sentinelBackend?: string; sentinelTotalTicks?: number; sentinelFilterRatio?: number
  pendingProposals?: DreamProposalItem[]
  digestSignals?: Array<{ tickId?: string; source?: string; summary?: string; decision?: string; priority?: string; atEpochMs?: number }>
  consolidation?: {
    atEpochMs?: number; recordedFactCount?: number; invalidatedFactCount?: number
    quarantinedCount?: number; trajectoriesMined?: number; newProposalsCount?: number
  }
}
export interface DreamStatusSnapshot {
  lastDreamAtEpochMs?: number; totalEpisodes: number; pendingEpisodes: number
  totalTrajectories: number; quarantinedCount: number; pendingProposalCount: number
  proposals: DreamProposalItem[]
  lastConsolidation?: {
    atEpochMs?: number; manual?: boolean; totalEpisodesProcessed?: number; prunedNoiseCount?: number
    recordedFactCount?: number; invalidatedFactCount?: number; realityInvalidatedCount?: number
    quarantinedCount?: number; trajectoriesMined?: number; newProposalsCount?: number; usedLlmExtractor?: boolean
  } | null
  morningBrief?: MorningBriefSnapshot | null; memoryIndexExists?: boolean; memoryIndexPath?: string
}
export interface AmbientStatusSnapshot {
  enabled: boolean; heartbeatIntervalSeconds: number; quietNow: boolean
  quietHours: { enabled: boolean; startHour: number; endHour: number; zoneId: string; bypassForCritical: boolean; quietNow?: boolean }
  tickCount: number; notifiedCount: number; lastTickAtEpochMs?: number
  lastSummary?: string | null; lastError?: string | null; enabledChannelCount: number
  dreamEnabled?: boolean; dreamMinEpisodes?: number; morningBriefAutoSend?: boolean
  systemOne?: SystemOneStatusSnapshot; dream?: DreamStatusSnapshot; channels: AmbientChannelItem[]
  recentTicks?: Array<{
    tickNumber: number; atEpochMs: number; manual?: boolean; quietNow?: boolean
    schedulesTriggered?: number; notificationsSent?: number; summary?: string; error?: string
  }>
}
export interface WorktreeMergeResult {
  ok: boolean; taskId?: string; branch?: string; targetBranch?: string
  dryRun?: boolean; conflicted?: boolean; cleanedUp?: boolean
  diffStat?: string; autoCommit?: string; mergeOutput?: string; evidenceId?: string; error?: string
}

export interface HarnessOverview {
  harnessId?: string; scopeKey?: string
  surfaceOverlaps?: SurfaceOverlapAdvisory[]; surfaceOverlapsTruncated?: boolean
  ledgerBackend?: "builtin" | string; activeTaskId?: string | null; activeExecutionId?: string | null
  verticals: string[]; verticalCatalog?: HarnessVerticalItem[]; presets?: HarnessPresetItem[]
  detectedInstallations?: DetectedCliInstallation[]; closeoutSettings?: CloseoutSettings
  activeGoal?: ActiveGoal | null; agents?: AgentsSnapshot
  runtimes?: RuntimeInstanceItem[]; runtimePool?: RuntimePoolSummary | null
  acpPresets?: AcpPresetItem[]; a2aServer?: InboundA2aServerStatus
  stats: {
    totalTasks: number; activeTasks: number; inReviewTasks: number; doneTasks: number
    awaitingRuling: number; openEscalations: number; facts: number; decisions: number
    evidence: number; fleetNodes: number; remoteConnections: number
    blueprints: number; squadRuns: number; stateVersion: number; writerEpoch: number
  }
  agenda?: { awaitingRuling?: SupervisoryAgendaItem[]; answeredPendingFollowUp?: SupervisoryAgendaItem[] }
  tasks: HarnessTask[]; executions: HarnessExecution[]; submissions: HarnessSubmission[]
  executionReviews: HarnessExecutionReview[]; consents: HarnessConsent[]; escalations: HarnessEscalation[]
  facts: HarnessFact[]; decisions: HarnessDecision[]; evidence: HarnessEvidence[]
  relations: HarnessRelation[]; works: HarnessWork[]
  workProgress?: Record<string, {
    totalTasks?: number; doneTasks?: number; executingTasks?: number; pendingTasks?: number
    blockedTasks?: number; plannedTasks?: number; cancelledTasks?: number
    lastActivityAtEpochMs?: number; completionRatio?: number
  }>
  todos: HarnessTodo[]; agentBlueprints: HarnessBlueprint[]; squadRuns: HarnessSquadRun[]
  schedules?: HarnessScheduleItem[]; scheduleRuns?: HarnessScheduleRunItem[]
  ambient?: AmbientStatusSnapshot; decisionsProviders?: DecisionsProviderItem[]
  decisionsSettings?: DecisionsSettings | null; decisionsPoints?: DecisionsPointItem[]
  recentDecisionPointEvaluations?: DecisionsPointEvaluationRecord[]
  fleetNodes: FleetNodeItem[]; remoteNodes: RemoteNodeConnection[]; events: HarnessEventItem[]
}

export interface DeliveryCertificate {
  certificateId: string; issuedAtEpochMs: number; verified: boolean; submissionDigest?: string | null
  task?: HarnessTask; submission?: HarnessSubmission
  executionReviews?: HarnessExecutionReview[]; consents?: HarnessConsent[]; evidence?: HarnessEvidence[]
}

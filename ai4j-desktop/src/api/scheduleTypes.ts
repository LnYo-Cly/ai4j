export interface CreateHarnessScheduleInput {
  name: string
  mode: "DETECT" | "REMEDIATE"
  cronExpression: string
  description?: string
  checkCommand?: string
  prompt?: string
  actionType?: string
  daTarget?: string
  daVarsFile?: string
  daCredentialRefs?: Record<string, string>
  daGenerateReport?: boolean
  daNotifyMode?: "on_failure" | "always"
  daTimeoutSeconds?: number
  enabled?: boolean
  targetNodeId?: string
}

export type ScheduleOverrideScope = "STANDARD" | "ONE_SHOT_FIX"
export type CrossChannelKind = "desktop" | "feishu" | "dingtalk" | "telegram"
export type ScheduleLifecycleAction = "PAUSE_FUTURE_TRIGGERS" | "STOP_CURRENT_RUN" | "DELETE_SCHEDULE"

export interface SchedulePlanProposal {
  proposalId: string
  name: string
  originalIntent: string
  projectId: string
  timeZone: string
  cronExpression: string
  cadenceSummary: string
  firstRunAt: string
  firstRunAtEpochMs: number
  nextRuns: string[]
  mode: "DETECT" | "REMEDIATE"
  allowedOperations: string[]
  writeCapable: boolean
  assignedHostId: string
  canRun: boolean
  hostWarning?: string | null
  maxRunsPerDay: number
  maxDurationSeconds: number
  maxConcurrency: number
  notifyTargets: string[]
  stopConditions: string[]
  checkCommand?: string
}

export interface ProposeScheduleRequest {
  intent: string
  projectId?: string
  timeZone?: string
  availableHostIds?: string[]
  preferredHostId?: string
  notifyTargets?: string[]
  maxRunsPerDay?: number
  maxDurationSeconds?: number
  maxConcurrency?: number
}

export interface ProposeScheduleResponse {
  ok: boolean
  proposal: SchedulePlanProposal
  a2uiSuggestionCard?: Record<string, unknown>
}

export interface ScheduleDryRunPreview {
  dryRun: true
  sideEffectsPerformed: false
  scheduleName: string
  projectId: string
  timeZone: string
  cronExpression: string
  readOnlyBoundary: boolean
  writeCapable: boolean
  allowedOperations: string[]
  assignedHostId: string
  hostReady: boolean
  hostWarning?: string | null
  nextTriggers: string[]
  simulatedSteps: string[]
  maxRunsPerDay: number
  maxDurationSeconds: number
}

export interface OneShotOverrideGrant {
  overrideId: string
  scheduleId: string
  targetRunId?: string | null
  scope: ScheduleOverrideScope
  grantedOperations: string[]
  approvedBy: string
  approvedChannel: string
  reason?: string | null
  createdAtEpochMs: number
  expiresAtEpochMs: number
  consumed: boolean
  consumedByRunId?: string | null
}

export interface CrossChannelEscalationRecord {
  escalationId: string
  version: number
  status: "PENDING" | "APPROVED" | "REJECTED" | "EXPIRED"
  title: string
  summary: string
  scheduleId?: string | null
  runId?: string | null
  overrideScope: ScheduleOverrideScope
  resolvedBy?: string | null
  resolvedChannel?: string | null
  resolutionAction?: string | null
  resolvedAtEpochMs?: number
  createdAtEpochMs: number
  consumedOverrideId?: string | null
  activeChannels: string[]
  deepLink: string
}

export interface ChannelInvalidationNotice {
  targetChannel: string
  escalationId: string
  invalidatedVersion: number
  authoritativeVersion: number
  resolvedBy: string
  resolvedChannel: string
  resolutionAction: string
  messageZh: string
  messageEn: string
}

export interface CrossChannelResolveResponse {
  ok: boolean
  status: number
  errorCode?: string | null
  localizedMessageZh?: string | null
  localizedMessageEn?: string | null
  escalation?: CrossChannelEscalationRecord | null
  grantedOverride?: OneShotOverrideGrant | null
  invalidations: ChannelInvalidationNotice[]
}

export interface DailyDigestEntry {
  dedupeKey: string
  category: "ROUTINE_PASS" | "ANOMALY" | "LONG_RUN_COMPLETED" | "PENDING_DECISION"
  entityId: string
  title: string
  latestSummary: string
  deepLink: string
  occurrenceCount: number
  critical: boolean
  latestOccurredAtEpochMs: number
}

export interface DailyDigestReport {
  ok: boolean
  dateKey: string
  timeZone: string
  quietNow: boolean
  deferredDuringQuietHours: boolean
  bypassedForCritical: boolean
  silentRoutinePassCount: number
  rawEventCount: number
  deduplicatedEntryCount: number
  entries: DailyDigestEntry[]
}

export interface ScheduleLifecycleResult {
  scheduleId: string
  action: ScheduleLifecycleAction
  keepHistory: boolean
  futureTriggersEnabled: boolean
  activeRunCancelled: boolean
  deleted: boolean
  impactZh: string
  impactEn: string
  updatedAtEpochMs: number
}

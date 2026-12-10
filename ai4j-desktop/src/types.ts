export type AgentMode = "standard" | "build" | "plan" | "minimal" | "ptc" | "creator" | "harness"
export type ApprovalMode = "manual" | "safe" | "auto"
export type NavPage = "workbench" | "harness" | "memory" | "knowledge" | "plugins" | "models" | "settings" | string
export type WorkbenchTab = "chat" | "trajectory" | "stats" | string
export type RightDockTab = "overview" | "side-question" | "files" | "deliverables" | "preview" | "jobs" | "agents" | "knowledge" | string

export interface QuotedSnippet {
  id: string
  text: string
}

export interface PastedTextChip {
  id: string
  text: string
}

export interface SkillItem {
  name: string
  description: string
  path: string
  source: string
  modelInvocable: boolean
}

export type ExternalAppTarget = "idea" | "vscode" | "cursor" | "explorer"

export interface UploadedFileResult {
  path: string
  name: string
  mimeType: string
  sizeBytes: number
  url: string
}

export interface OpenInAppResult {
  opened: boolean
  app: string
  path: string
  error?: string
}

export interface HeatmapDayItem {
  date: string
  totalTokens: number
  inputTokens: number
  outputTokens: number
  cacheReadTokens: number
  turns: number
  estimatedCostUsd: number
  topModel?: string
}

export interface StatsHeatmapResponse {
  days: HeatmapDayItem[]
  streakDays: number
  peakDate?: string
  peakTokens: number
  totalTokens30d: number
  totalCost30dUsd: number
}

export interface SideQuestionTurn {
  id: string
  role: "user" | "assistant"
  text: string
  quote?: string
  model?: string
  durationMs?: number
  inputTokens?: number
  outputTokens?: number
  streaming?: boolean
  error?: string
  createdAt: string
}

export interface HarnessBlockerNode {
  code?: string
  entityType?: string
  entityId?: string
  status?: string
  message?: string
  remediationHint?: string
  details?: Record<string, unknown>
  children?: HarnessBlockerNode[]
}

export interface HarnessBlockerExplanation {
  entityRef?: string
  entityType?: string
  entityId?: string
  status?: string
  blocked: boolean
  summary?: string
  explainedAtEpochMs?: number
  root?: HarnessBlockerNode | null
  blockers?: HarnessBlockerNode[]
}

export interface BackgroundJobItem {
  jobId: string
  command: string
  cwd?: string
  status: "running" | "completed" | "failed" | "killed" | string
  exitCode?: number | null
  startedAtMs: number
  finishedAtMs?: number | null
  durationMs: number
  outputChars?: number
  preview?: string
  output?: string
}

export interface JobsSnapshot {
  jobs: BackgroundJobItem[]
  runningCount: number
  totalCount: number
}

export interface DeliverableItem {
  id: string
  sessionId?: string
  turnId?: string
  title: string
  path?: string
  kind:
    | "document" | "plan" | "report" | "code" | "diff" | "diagram" | "data"
    | "pdf" | "ppt" | "doc" | "sheet" | "html" | "image" | "markdown" | string
  extension?: string
  sizeBytes?: number
  summary?: string
  content?: string
  createdAtMs: number
}

export interface TurnMediaItem {
  id: string
  kind: "image" | string
  name: string
  path?: string
  mimeType?: string
  sizeBytes?: number
  dataUrl?: string
}

export interface TeamTaskItem {
  id: string
  revision: number
  subject: string
  description: string
  status: "pending" | "in_progress" | "completed" | "deleted" | string
  owner?: string
  blockedBy: string[]
  writeScopes: string[]
  ready: boolean
  writeScopeWarnings: string[]
}

export interface TeamBoardSnapshot {
  enabled: boolean
  sessionId?: string
  revision: number
  counts: {
    inProgress: number
    pending: number
    blocked: number
    completed: number
    total: number
  }
  tasks: TeamTaskItem[]
}

export interface DocumentPreviewPayload {
  path: string
  name: string
  extension: string
  sizeBytes: number
  kind: "pptx" | "docx" | "xlsx" | "csv" | "pdf" | "image" | "html" | "markdown" | "text" | string
  content?: string
  truncated?: boolean
  slides?: Array<{ index: number; title: string; bullets: string[]; notes?: string }>
  blocks?: Array<{ type: "heading" | "paragraph" | "table"; text?: string; rows?: string[][] }>
  sheets?: Array<{ name: string; rows: string[][] }>
}

export interface QueuedPromptItem {
  id: string
  input: string
  createdAtMs: number
}

export interface WebConfigSnapshot {
  searchEnabled: boolean
  searchMode: "auto" | "native" | "client" | "off" | string
  searchProvider: string
  effectiveClientSearchProvider: string
  fetchProvider: string
  tavilyConfigured?: boolean
  searxngConfigured?: boolean
  braveConfigured?: boolean
  customSearchConfigured?: boolean
}

export interface SettingsFieldDescriptor {
  key: string
  label: string
  description?: string
  type: "select" | "number" | "boolean" | "string" | "password" | string
  options?: string[]
  min?: number
  max?: number
}

export interface SettingsSectionDescriptor {
  id: string
  namespace: string
  pluginId?: string
  title: string
  description?: string
  icon?: string
  order: number
  source: "builtin" | "plugin" | string
  fields: SettingsFieldDescriptor[]
}

export interface SettingsSnapshot {
  revision: number
  values: Record<string, Record<string, unknown>>
  sections: SettingsSectionDescriptor[]
}

export interface GuiPluginBundle {
  pluginId: string
  name: string
  entryPath?: string
  entryUrl?: string
  guiSlots?: Array<Record<string, unknown>>
  updatedAt?: number
}

export interface FileTreeEntry {
  name: string
  path: string
  isDir: boolean
  size: number
  rootPath?: string
}

export interface FileSearchItem {
  path: string
  size: number
  displayPath?: string
  rootName?: string
  rootPath?: string
  writable?: boolean
}

export interface WorkspaceFolderItem {
  path: string
  alias?: string
  writable?: boolean
}

export interface FileReadResult {
  path: string
  size: number
  truncated: boolean
  content: string
}

export interface TypedBlock {
  type: "TEXT" | "IMAGE" | "AUDIO" | "VIDEO" | "DOCUMENT" | "REASONING" | "TOOL_CALL" | "TOOL_RESULT" | string
  text?: string
  name?: string
  mimeType?: string
  url?: string
  path?: string
  sizeBytes?: number
  callId?: string
  arguments?: string
}

export type TrajectoryEntry = import("./a2ui/types").TrajectoryA2uiFields & {
  id: string
  seq: number
  kind: "user" | "context" | "compact" | "thinking" | "assistant" | "tool" | "subcall" | "a2ui" | "system"
  role: string
  source: string
  turnNumber: number
  stepNumber: number
  requestNumber?: number
  turnId?: string
  status: string
  durationMs: number
  timestampMs: number
  startedAtMs?: number
  ttftMs?: number
  generationMs?: number
  tokensPerSec?: number
  tokenCount?: number
  toolCallOnly?: boolean
  thinkingPreview?: string
  badge?: string
  compactionId?: string
  isSubcall?: boolean
  agentCategory?: "subagent" | "team" | "worker" | string
  runtimeType?: "ai4j-sdk" | "acp" | "a2a" | string
  label?: string
  summary: string
  preview: string
  phaseNote?: string
  toolName?: string
  verb?: string
  target?: string
  callId?: string
  failed?: boolean
  diff?: { file: string; filetype: string; patch: string }
  blocks?: TypedBlock[]
  sourceMeta?: Record<string, unknown>
  rawContent?: unknown
}

export interface ContextBreakdown {
  systemPromptTokens?: number
  systemToolsTokens?: number
  mcpToolsTokens?: number
  mcpDeferredTokens?: number
  mcpToolCount?: number
  mcpServers?: Array<{ name: string; tokens?: number; toolCount?: number; deferred?: boolean }>
  skillsTokens?: number
  memoryFilesTokens?: number
  memoryFiles?: Array<{ name: string; tokens: number }>
  messagesTokens?: number
  autoCompactEnabled?: boolean
  autoCompactThresholdPercent?: number
  autoCompactBufferTokens?: number
  freeSpaceTokens?: number
  untilAutoCompactTokens?: number
}

export interface SessionStats {
  turns: number
  steps: number
  requests?: number
  totalTokens: number
  inputTokens?: number
  uncachedInputTokens?: number
  outputTokens?: number
  cacheReadTokens?: number
  cacheWriteTokens?: number
  reasoningTokens?: number
  usageExact?: boolean
  tokensPerSec: number
  cacheHitPercent: number
  modelDurationMs?: number
  toolDurationMs?: number
  approvalWaitMs?: number
  lastPrepMs?: number
  avgPrepMs?: number
  avgTtftMs?: number
  contextTokens: number
  contextLimit: number
  systemPromptTokens?: number
  toolDefTokens?: number
  conversationTokens?: number
  contextBreakdown?: ContextBreakdown
  toolCalls: number
  subcalls?: number
  errorCount: number
  byKind: Record<string, number>
  toolBreakdown: Record<string, number>
}

export interface TrajectoryPayload {
  entries: TrajectoryEntry[]
  stats: SessionStats
}

export interface PendingApproval {
  approvalId: string
  callId?: string
  tool: string
  command: string
}

export interface PendingQuestion {
  questionId: string
  callId?: string
  question: string
  options: string[]
  allowFreeform: boolean
}

export interface TodoItem {
  id: string
  label: string
  activeForm?: string
  status: "done" | "active" | "pending"
}

export interface ModifiedFileItem {
  path: string
  added: number
  removed: number
}

export interface ModelDescriptor {
  id: string
  displayName: string
  group: string
  ownedBy?: string
  contextWindow?: number
  contextWindowSource?: "auto" | "manual"
  maxOutputTokens?: number
  reasoning: boolean
  reasoningLevels: string[]
  defaultReasoningLevel?: string
  reasoningLevelDescriptions?: Record<string, string>
  inputModalities: string[]
  toolCall: boolean
  recommendedProtocol: string
}

export interface ProviderProfileItem {
  name: string
  provider: string
  protocol?: string
  model?: string
  baseUrl?: string
  apiKeyConfigured: boolean
}

export interface ProviderConfigSnapshot {
  configured: boolean
  workspace: string
  provider: string
  protocol: string
  model?: string | null
  baseUrl?: string | null
  apiKeyConfigured: boolean
  apiKeyMasked: string
  activeProfile?: string | null
  approvalMode?: ApprovalMode | string
  profiles: ProviderProfileItem[]
}

export interface PluginItem {
  id: string
  name: string
  version: string
  description?: string
  author?: string
  source?: string
  sourceType?: string
  enabled: boolean
  status: string
  error?: string
  capabilities: string[]
  tools?: string[]
  directory?: string
}

export interface MarketplaceItem {
  id: string
  name: string
  version: string
  author: string
  description: string
  capabilities: string[]
  source: string
  installed: boolean
}

export interface McpGatewayServerItem {
  name: string
  transport: string
  enabled: boolean
  connected: boolean
  state: "connected" | "disabled" | "paused" | "error" | "missing" | "idle" | string
  toolCount: number
  circuitOpen?: boolean
  retryAfterMs?: number
  lastError?: string
  url?: string
  command?: string
  args?: string[]
  tools?: string[]
}

export interface McpGatewaySnapshot {
  toolMode: "gateway" | "eager" | string
  cachePreserving: boolean
  workspacePath?: string
  pooledServers: number
  connectedCount: number
  enabledCount: number
  circuitOpenCount: number
  reuseHits: number
  servers: McpGatewayServerItem[]
}

export interface PluginsPayload {
  plugins: PluginItem[]
  marketplace: MarketplaceItem[]
  commands: Array<{ command: string; pluginId: string; description: string }>
  slots: Array<{ pluginId: string; name: string; path: string; updatedAt: number }>
  guiBundles?: GuiPluginBundle[]
  pluginsDir?: string
  plugin?: PluginItem
}

export interface SessionListItem {
  sessionId: string
  summary: string
  titleSource?: "user" | "llm" | "fallback" | string
  pinned?: boolean
  archived?: boolean
  status?: "running" | "awaiting_approval" | "awaiting_question" | "idle" | string
  provider?: string | null
  model?: string | null
  contextTokens?: number
  contextLimit?: number
  workspaceName?: string
  createdAt?: number
  updatedAt?: number
  isCurrent?: boolean
  parentSessionId?: string
  forkedFromTurnId?: string
  running?: boolean
}

export type WorkspaceKind = "project" | "ssh" | string
export type WorkspaceSourceType = "local" | "github" | "cloud" | "upload" | "ssh" | string

export interface WorkspaceSshConfig {
  host: string
  port: number
  username: string
  remotePath: string
  authType: "key" | "password" | "agent" | string
  identityFile?: string
  passwordSaved?: boolean
}

export interface FsDirectoryEntry {
  name: string
  path: string
  hidden: boolean
  isGitRepo: boolean
}

export interface FsShortcutItem {
  label: string
  path: string
  icon: "home" | "desktop" | "documents" | "downloads" | "cloud" | "workspace" | "folder" | string
}

export interface FsBrowseResult {
  currentPath: string
  parentPath?: string | null
  isGitRepo: boolean
  directories: FsDirectoryEntry[]
  roots: string[]
  shortcuts: FsShortcutItem[]
}

export interface SshHostPreset {
  alias: string
  host: string
  port: number
  username?: string
  identityFile?: string
}

export interface SshPresetsResult {
  hosts: SshHostPreset[]
  identityFiles: string[]
}

export interface SshTestResult {
  ok: boolean
  host: string
  port: number
  username: string
  remotePath: string
  latencyMs: number
  remoteOs?: string
  remoteDirExists: boolean
  message: string
}

export interface WorkspaceCreateResponse {
  workspace?: {
    path: string
    name: string
    kind: WorkspaceKind
    sourceType: WorkspaceSourceType
    sourceUrl?: string
    branch?: string
    fileCount?: number
    ssh?: WorkspaceSshConfig
    additionalFolders?: WorkspaceFolderItem[]
  }
  workspaces: SessionSnapshot[]
}

export interface SessionSnapshot {
  sessionId?: string | null
  workspace: string
  workspaceName: string
  additionalFolders?: WorkspaceFolderItem[]
  kind?: WorkspaceKind
  sourceType?: WorkspaceSourceType
  sourceUrl?: string
  branch?: string
  ssh?: WorkspaceSshConfig
  mode: AgentMode
  approvalMode?: ApprovalMode | string
  planMode?: boolean
  teamCollaborationEnabled?: boolean; a2uiEnabled?: boolean; outputStyle?: string
  teamBoard?: TeamBoardSnapshot
  reasoningEffort?: string | null
  busy: boolean
  configured: boolean
  provider: string
  protocol: string
  model?: string | null
  baseUrl?: string | null
  activeModelMeta?: ModelDescriptor | null
  autoCompactEnabled?: boolean
  autoCompactThresholdPercent?: number
  contextTokens: number
  contextLimit: number
  modifiedFiles: ModifiedFileItem[]
  todos?: TodoItem[]
  mcpServers: Array<{ name: string; connected: boolean; toolCount?: number }>
  pendingApprovals: PendingApproval[]
  pendingQuestions?: PendingQuestion[]
  undoAvailable?: boolean
  stats?: SessionStats
  activeGoal?: ActiveGoal | null
  closeoutSettings?: CloseoutSettings
  agents?: AgentsSnapshot
  jobs?: JobsSnapshot
  deliverables?: DeliverableItem[]
  queuedPrompts?: QueuedPromptItem[]
  webConfig?: WebConfigSnapshot
  interruptedTurn?: InterruptedTurnInfo | null
  canRedo?: boolean
}

export interface ChatToolCall {
  id: string
  verb: string; rawName?: string
  target: string
  status: "running" | "awaiting_approval" | "success" | "error"
  summary: string
  durationMs: number
  arguments?: string
  rawOutput?: string
  diff?: { file: string; filetype: string; patch: string }
}

export interface ContextInjectionItem {
  source: string
  body: string
  supersedes: boolean
}

export type ChatTimelineItem =
  | { id: string; kind: "context"; context: ContextInjectionItem }
  | { id: string; kind: "thinking"; text: string }
  | { id: string; kind: "text"; text: string }
  | { id: string; kind: "tool"; tool: ChatToolCall }
  | { id: string; kind: "media"; media: TurnMediaItem }
  | { id: string; kind: "a2ui"; surfaceId: string }
  | { id: string; kind: "steer"; text: string; timestamp?: string }

export interface CompactCheckpointInfo {
  compactionId: string
  beforeTokens: number
  afterTokens: number
  beforeItemCount?: number
  afterItemCount?: number
  strategy?: string
  fallbackSummary?: boolean
  automatic?: boolean
  forkedPrefix?: boolean
  summary?: string
}

export interface ChatTurn {
  id: string
  role: "user" | "assistant" | "compact"
  timestamp: string
  text: string
  thinking?: string
  compact?: CompactCheckpointInfo
  contexts?: ContextInjectionItem[]
  tools?: ChatToolCall[]
  media?: TurnMediaItem[]
  /** Chronologically ordered execution blocks (context / thinking / text / tool / media). */
  timeline?: ChatTimelineItem[]
  attachments?: TypedBlock[]
  streaming?: boolean
  meta?: string
  error?: string
  turnUsage?: {
    totalTokens?: number
    inputTokens?: number
    uncachedInputTokens?: number
    cacheReadTokens?: number
    outputTokens?: number
    model?: string
    provider?: string
    durationMs?: number
  }
}

export interface InitializePayload {
  workspace: string
  workspaceName: string
  configured: boolean
  config: ProviderConfigSnapshot
  session: SessionSnapshot
  interruptedTurn?: InterruptedTurnInfo | null
}

// ---- Harness 2.0 Control Plane Types (Domain-Agnostic + Multi-Node Fleet) ----

export interface HarnessActorInfo {
  kind?: string
  id?: string
}

export interface HarnessTask {
  taskId: string
  scopeKey?: string
  title: string
  goal?: string
  plan?: string
  status: "PLANNED" | "ACTIVE" | "WAITING" | "BLOCKED" | "IN_REVIEW" | "DONE" | "CANCELLED" | string
  blockedReason?: string | null
  lastExecutionId?: string | null
  submissionId?: string | null
  workId?: string | null
  verticalKind?: string | null
  targetNodeId?: string | null
  requiredTags?: string[]
  assignedAgentId?: string | null
  createdBy?: string | null
  createdAtEpochMs?: number; updatedAtEpochMs?: number; version?: number
  tags?: string[]; pinned?: boolean
  packagePath?: string | null; artifactNames?: string[]
  primarySessionId?: string | null; metadata?: Record<string, unknown>
}

export interface HarnessExecution {
  executionId: string; taskId?: string | null; sessionId?: string | null
  status: string; attempt?: number
  workerId?: string | null; leaseId?: string | null; fencingToken?: number
  targetNodeId?: string | null; inputSummary?: string | null
  updatedAtEpochMs?: number; version?: number
}

export interface HarnessSubmission {
  submissionId: string
  taskId: string
  executionId?: string | null
  submitter?: HarnessActorInfo
  completionClaim?: string
  verificationNotes?: string
  submissionDigest?: string
  deliverables?: string[]
  evidenceIds?: string[]
  knownGaps?: string[]
  residualRisks?: string[]
  createdAtEpochMs?: number
}

export interface HarnessExecutionReview {
  reviewId: string
  submissionId: string
  taskId: string
  submissionDigest?: string
  reviewer?: HarnessActorInfo
  verdict: "APPROVED" | "CHANGES_REQUESTED" | "REJECTED" | string
  findingsSummary?: string
  rationale?: string
  findings?: Array<{
    findingId?: string
    severity?: string
    summary?: string
    location?: string
    blocking?: boolean
  }>
  createdAtEpochMs?: number
}

export interface HarnessConsent {
  consentId: string
  submissionId: string
  taskId: string
  submissionDigest?: string
  consenter?: HarnessActorInfo
  approved: boolean
  rationale?: string
  consentedAtEpochMs?: number
}

export interface HarnessEscalation {
  escalationId: string; taskId?: string | null; executionId?: string | null; primarySessionId?: string | null
  question: string; options?: string[]
  recommend?: string | null; reason?: string | null
  status: "OPEN" | "ANSWERED" | "RESOLVED" | string
  answer?: string | null; selectedOption?: string | null; createdAtEpochMs?: number
}

export interface HarnessFact {
  factId: string
  taskId?: string | null
  statement: string
  source?: string
  confidence?: string
  status?: string
  evidenceIds?: string[]
  createdAtEpochMs?: number
}

export interface HarnessDecision {
  decisionId: string; taskId?: string | null; primarySessionId?: string | null
  question: string; chosenOption?: string; rationale?: string
  status: "PROPOSED" | "ACCEPTED" | "REJECTED" | "FALSIFIED" | string
  reckonStatus?: "UNRECKONED" | "CONFIRMED" | "PARTIALLY_FALSIFIED" | "FALSIFIED" | string
  reckonSummary?: string | null; createdAtEpochMs?: number
}

export interface HarnessEvidence {
  evidenceId: string
  taskId?: string | null
  executionId?: string | null
  kind?: string
  location?: string
  summary?: string
  createdAtEpochMs?: number
}

export interface HarnessRelation {
  relationId: string
  type: string
  fromKind: string
  fromId: string
  toKind: string
  toId: string
}

export interface HarnessWork {
  workId: string
  title: string
  goal?: string
  status?: string
  taskIds?: string[]
  metadata?: Record<string, unknown>
}

export interface HarnessTodo {
  todoId: string
  title: string
  notes?: string
  status?: string
  promotedTaskId?: string | null
  metadata?: Record<string, unknown>
}

export interface HarnessBlueprint {
  blueprintId?: string
  name: string
  version: number
  model?: string | null
  description?: string | null
  capabilities?: string[]
  allowedTools?: string[]
  active?: boolean
}

export interface HarnessSquadRun {
  squadRunId: string
  taskId?: string | null
  leaderId: string
  objective: string
  status: string
  leaderTurnBudget?: number
  leaderTurnsUsed?: number
  memberIds?: string[]
  synthesisReport?: string | null
}

export interface FleetNodeItem {
  nodeId: string
  displayName?: string
  topology?: string
  status?: string
  maxConcurrentExecutions?: number
  activeExecutions?: number
  writerEpochAtJoin?: number
  lastSyncSeq?: number
  tags?: string[]
  allowedAgents?: string[]
}

export interface RemoteNodeConnection {
  id: string
  name: string
  baseUrl: string
  token?: string
  isLocal?: boolean
  status: "online" | "offline" | "error" | "unknown" | string
  latencyMs?: number
  lastProbeAt?: number
  tags?: string[]
  error?: string | null
}

export interface HarnessEventItem {
  seq?: number
  eventId?: string
  eventType?: string
  type?: string
  entityType?: string
  entityId?: string
  entityRefs?: string[]
  actor?: HarnessActorInfo
  actorLabel?: string
  timestampEpochMs?: number
  createdAtEpochMs?: number
}

export interface SupervisoryAgendaItem {
  itemId?: string
  kind?: string
  entityId?: string
  taskId?: string
  submissionId?: string
  title?: string
  summary?: string
  priority?: number
}

export interface CloseoutSettings {
  profile: "standard" | "strict"
  reviewOverride?: boolean | null
  consentOverride?: boolean | null
  effectiveReview: boolean
  effectiveConsent: boolean
  autoReviewer: boolean
}

export interface ActiveGoal {
  id: string
  title: string
  details?: string
  status: "active" | "paused" | "completed" | "blocked" | string
  autoContinue?: boolean
  maxGoalRounds?: number
  roundsStarted?: number
  revision?: number
  blockerCode?: string | null
  updatedAtEpochMs?: number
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
  subagentTotal: number
  subagentRunning: number
  teamTotal: number
  teamRunning: number
  workerTotal: number
  workerRunning: number
  activities: AgentActivityItem[]
}

import type { A2aSkillSummary, AcpPresetItem, AutoClaimStatus, DetectedCliInstallation, InboundA2aServerStatus, RuntimeFailoverEvent, RuntimeInstanceItem, RuntimePoolAlert, RuntimePoolSummary } from "./runtimeTypes"
import type {
  DecisionsPointEvaluationRecord,
  DecisionsPointItem,
  DecisionsProviderItem,
  DecisionsSettings,
} from "./types/decisions"
export type { A2aSkillSummary, AcpPresetItem, AutoClaimStatus, DetectedCliInstallation, InboundA2aServerStatus, RuntimeFailoverEvent, RuntimeInstanceItem, RuntimePoolAlert, RuntimePoolSummary }

export interface HarnessPresetItem {
  id: string
  title: string
  description?: string | null
  verticalId?: string
  layer?: string
  version?: string
  kind?: string
  defaultProfile?: string
  outputShape?: string | null
  validity?: string
}

export interface HarnessVerticalItem {
  id: string
  title: string
  version?: string
  layer?: string
  isDefault?: boolean
  valid?: boolean
}

export interface HarnessTaskDocItem {
  name: string
  relativePath?: string
  dir?: string
  kind?: "html" | "markdown" | "json" | "code" | "text" | string
  path: string
  content: string
  truncated?: boolean
  sizeBytes?: number
}

export interface HarnessTaskDocsResponse {
  taskId: string
  packageDir?: string
  docs: HarnessTaskDocItem[]
}

export interface HarnessInspectResponse {
  kind: "agent" | "squad" | "preset" | string
  id: string
  name?: string
  title?: string
  role?: string
  description?: string
  instructions?: string
  preset?: string
  hostAccess?: string
  status?: string
  prompts?: string[]
  skills?: string[]
  runtimes?: string[]
  leader?: string
  leaderTurnBudget?: number
  workers?: string[]
  synthesisReportPath?: string
  verticalId?: string
  version?: string
  presetKind?: string
  outputShape?: string
  profiles?: string[]
  templates?: Array<{ name: string; content?: string }>
  summary?: string
}

export interface HarnessScheduleItem {
  scheduleId: string
  scopeKey?: string
  name: string
  mode: "DETECT" | "REMEDIATE" | string
  cronExpression?: string
  description?: string | null
  enabled: boolean
  lastRunId?: string | null
  lastRunSummary?: string | null
  lastTriggeredAtEpochMs?: number
  metadata?: Record<string, unknown>
}

export interface HarnessScheduleRunItem {
  scheduleRunId: string
  scheduleId: string
  tickKey?: string
  mode?: string
  status?: string
  summary?: string | null
  error?: string | null
  createdAtEpochMs?: number
}

export interface AmbientChannelItem {
  id: string
  type: "feishu" | "dingtalk" | "telegram" | "webhook" | string
  displayName: string
  enabled: boolean
  webhookUrl?: string
  appId?: string
  appKey?: string
  robotCode?: string
  defaultChatId?: string
  hasSecret?: boolean
  callbackPath?: string
}

export interface SystemOneStatusSnapshot {
  enabled: boolean
  backend?: string
  backendUsed: "harness-decisions" | "typesafe-systemone" | "llm-fallback" | "deterministic-rules" | string
  providerId?: string | null
  vendor?: string | null
  apiHost?: string
  baseUrl?: string | null
  model?: string
  managedByHarnessDecisions?: boolean
  hasApiKey?: boolean
  allowLlmFallback?: boolean
  dailyAlertBudget?: number
  dailyAlertsUsed?: number
  totalTicks: number
  zeroCostFilteredCount: number
  systemOneEvaluatedCount: number
  ignoredCount: number
  digestCount: number
  wakeupCount: number
  escalateCount: number
  filterRatio: number
  pendingDigestCount?: number
  recentAssessments?: Array<{
    tickId: string
    source: string
    summary?: string
    decision: string
    priority?: string
    confidence?: number
    urgencyProbability?: number
    usedSystemOne?: boolean
    backend?: string
    reason?: string
    atEpochMs?: number
  }>
}

export interface DreamProposalItem {
  proposalId: string
  tier: "L1_HARNESS_RULE" | "L2_SKILL_PATCH" | string
  status: "PROPOSED" | "PROMOTED" | "DISMISSED" | string
  title: string
  rationale?: string
  ruleKind?: string
  rulePayload?: string
  skillName?: string
  promotedRuleId?: string
  patchPath?: string
  createdAtEpochMs?: number
}

export interface MorningBriefSnapshot {
  briefId: string
  date: string
  generatedAtEpochMs: number
  delivered?: boolean
  activeFactsCount: number
  invalidatedFactsCount: number
  inReviewTasks: number
  blockedTasks: number
  readyWorktrees?: string[]
  sentinelBackend?: string
  sentinelTotalTicks?: number
  sentinelFilterRatio?: number
  pendingProposals?: DreamProposalItem[]
  digestSignals?: Array<{
    tickId?: string
    source?: string
    summary?: string
    decision?: string
    priority?: string
    atEpochMs?: number
  }>
  consolidation?: {
    atEpochMs?: number
    recordedFactCount?: number
    invalidatedFactCount?: number
    quarantinedCount?: number
    trajectoriesMined?: number
    newProposalsCount?: number
  }
}

export interface DreamStatusSnapshot {
  lastDreamAtEpochMs?: number
  totalEpisodes: number
  pendingEpisodes: number
  totalTrajectories: number
  quarantinedCount: number
  pendingProposalCount: number
  proposals: DreamProposalItem[]
  lastConsolidation?: {
    atEpochMs?: number
    manual?: boolean
    totalEpisodesProcessed?: number
    prunedNoiseCount?: number
    recordedFactCount?: number
    invalidatedFactCount?: number
    realityInvalidatedCount?: number
    quarantinedCount?: number
    trajectoriesMined?: number
    newProposalsCount?: number
    usedLlmExtractor?: boolean
  } | null
  morningBrief?: MorningBriefSnapshot | null
  memoryIndexExists?: boolean
  memoryIndexPath?: string
}

export interface AmbientStatusSnapshot {
  enabled: boolean
  heartbeatIntervalSeconds: number
  quietNow: boolean
  quietHours: {
    enabled: boolean
    startHour: number
    endHour: number
    zoneId: string
    bypassForCritical: boolean
    quietNow?: boolean
  }
  tickCount: number
  notifiedCount: number
  lastTickAtEpochMs?: number
  lastSummary?: string | null
  lastError?: string | null
  enabledChannelCount: number
  dreamEnabled?: boolean
  dreamMinEpisodes?: number
  morningBriefAutoSend?: boolean
  systemOne?: SystemOneStatusSnapshot
  dream?: DreamStatusSnapshot
  channels: AmbientChannelItem[]
  recentTicks?: Array<{
    tickNumber: number
    atEpochMs: number
    manual?: boolean
    quietNow?: boolean
    schedulesTriggered?: number
    notificationsSent?: number
    summary?: string
    error?: string
  }>
}

export interface WorktreeMergeResult {
  ok: boolean
  taskId?: string
  branch?: string
  targetBranch?: string
  dryRun?: boolean
  conflicted?: boolean
  cleanedUp?: boolean
  diffStat?: string
  autoCommit?: string
  mergeOutput?: string
  evidenceId?: string
  error?: string
}

export interface HarnessOverview {
  harnessId?: string
  scopeKey?: string
  surfaceOverlaps?: import("@/types/surfaceOverlap").SurfaceOverlapAdvisory[]
  surfaceOverlapsTruncated?: boolean
  ledgerBackend?: "builtin" | string
  activeTaskId?: string | null
  activeExecutionId?: string | null
  verticals: string[]
  verticalCatalog?: HarnessVerticalItem[]
  presets?: HarnessPresetItem[]
  detectedInstallations?: DetectedCliInstallation[]
  closeoutSettings?: CloseoutSettings
  activeGoal?: ActiveGoal | null
  agents?: AgentsSnapshot
  runtimes?: RuntimeInstanceItem[]
  runtimePool?: RuntimePoolSummary | null
  acpPresets?: AcpPresetItem[]
  a2aServer?: InboundA2aServerStatus
  stats: {
    totalTasks: number
    activeTasks: number
    inReviewTasks: number
    doneTasks: number
    awaitingRuling: number
    openEscalations: number
    facts: number
    decisions: number
    evidence: number
    fleetNodes: number
    remoteConnections: number
    blueprints: number
    squadRuns: number
    stateVersion: number
    writerEpoch: number
  }
  agenda?: {
    awaitingRuling?: SupervisoryAgendaItem[]
    answeredPendingFollowUp?: SupervisoryAgendaItem[]
  }
  tasks: HarnessTask[]
  executions: HarnessExecution[]
  submissions: HarnessSubmission[]
  executionReviews: HarnessExecutionReview[]
  consents: HarnessConsent[]
  escalations: HarnessEscalation[]
  facts: HarnessFact[]
  decisions: HarnessDecision[]
  evidence: HarnessEvidence[]
  relations: HarnessRelation[]
  works: HarnessWork[]
  workProgress?: Record<
    string,
    {
      totalTasks?: number
      doneTasks?: number
      executingTasks?: number
      pendingTasks?: number
      blockedTasks?: number
      plannedTasks?: number
      cancelledTasks?: number
      lastActivityAtEpochMs?: number
      completionRatio?: number
    }
  >
  todos: HarnessTodo[]
  agentBlueprints: HarnessBlueprint[]
  squadRuns: HarnessSquadRun[]
  schedules?: HarnessScheduleItem[]
  scheduleRuns?: HarnessScheduleRunItem[]
  ambient?: AmbientStatusSnapshot
  decisionsProviders?: DecisionsProviderItem[]
  decisionsSettings?: DecisionsSettings | null
  decisionsPoints?: DecisionsPointItem[]
  recentDecisionPointEvaluations?: DecisionsPointEvaluationRecord[]
  fleetNodes: FleetNodeItem[]
  remoteNodes: RemoteNodeConnection[]
  events: HarnessEventItem[]
}

export interface DeliveryCertificate {
  certificateId: string
  issuedAtEpochMs: number
  verified: boolean
  submissionDigest?: string | null
  task?: HarnessTask
  submission?: HarnessSubmission
  executionReviews?: HarnessExecutionReview[]
  consents?: HarnessConsent[]
  evidence?: HarnessEvidence[]
}

// ---- Wave 2: Memory Explorer, Checkpoint Rewind/Redo, Session Fork, Crash Recovery & Export ----

export type MemoryEntryType = "user" | "feedback" | "project" | "reference"
export type MemoryScope = "global" | "project"

export interface MemoryEntryItem {
  id: string
  name: string
  description: string
  type: MemoryEntryType
  scope: MemoryScope
  originSessionId?: string
  modified: string
  provenance?: string
  body: string
  path: string
}

export interface MemoryListResponse {
  memories: MemoryEntryItem[]; indexLines: number; globalDir: string; projectDir: string; forbidGlobalMemory?: boolean
}

export interface MemorySaveRequest {
  id?: string
  name: string
  description: string
  type: MemoryEntryType
  scope: MemoryScope
  body: string
  originSessionId?: string
  provenance?: string
}

export interface MemorySaveResponse {
  saved: boolean
  memory: MemoryEntryItem
}

export interface MemoryDeleteResponse {
  deleted: boolean
}

export interface MemoryImportClaudeResponse {
  importedCount: number
  skippedCount: number
  files: string[]
}

export interface TurnCheckpointItem {
  turnId: string
  index: number
  userText: string
  timestampMs: number
  fileCount: number
  engine: "shadow-git" | "file-backup"
}

export interface CheckpointListResponse {
  checkpoints: TurnCheckpointItem[]
  canRedo: boolean
}

export type RewindMode = "both" | "conversation_only" | "code_only"

export interface SessionRewindResponse {
  rewound: boolean
  targetTurnId: string
  restoredUserText: string
  restoredAttachments?: TypedBlock[]
  restoredFiles: string[]
  canRedo: boolean
  session?: SessionSnapshot
}

export interface SessionRedoResponse {
  redone: boolean
  restoredFiles: string[]
  session?: SessionSnapshot
}

export interface SessionForkRequest {
  fromTurnId?: string
  createWorktree?: boolean
  title?: string
}

export interface SessionForkResponse {
  forked: boolean
  sessionId: string
  parentSessionId: string
  forkedFromTurnId?: string
  worktreePath?: string
  session?: SessionSnapshot
}

export interface InterruptedTurnInfo {
  turnId: string
  userText: string
  stepCount: number
  interruptedAtMs: number
}

export interface SessionExportMarkdownResponse {
  markdown: string
  filename: string
}

// ---- Wave 3: Mobile Remote Access, QR Pairing, IM Outbound Channels & Decentralized Plugin Registries ----

export interface RemoteAccessStatus {
  enabled: boolean
  bindHost: string
  port: number
  publicUrl?: string
  lanUrls: string[]
  allowedHosts: string[]
  pairingActive: boolean
  pairedDeviceCount: number
}

export interface RemoteConfigRequest {
  enabled?: boolean
  publicUrl?: string
  allowedHosts?: string[]
}

export interface RemotePairingCreateResponse {
  pairingToken: string
  expiresAtEpochMs: number
  pairUrl: string
  qrPayload: string
}

export interface RemotePairingRedeemResponse {
  deviceId: string
  deviceToken: string
  deviceName: string
  pairedAtEpochMs: number
}

export interface RemotePairedDevice {
  deviceId: string
  deviceName: string
  pairedAtEpochMs: number
  lastSeenAtEpochMs: number
  remoteAddress?: string
}

export interface RemoteDevicesResponse {
  devices: RemotePairedDevice[]
}

export interface RemoteDeviceRevokeResponse {
  ok: boolean
  revokedDeviceId: string
}

export interface ChannelReceiverHealth {
  channelId: string
  status: "connected" | "connecting" | "reconnecting" | "disconnected" | "error" | string
  lastConnectedAt?: number | null
  lastEventAt?: number | null
  lastError?: string | null
  reconnectAttempts: number
}

export interface RemoteChannelsResponse {
  channels: ChannelReceiverHealth[]
}

export interface PluginRegistrySource {
  id: string
  name: string
  url: string
  enabled?: boolean
  lastRefreshedAtEpochMs?: number | null
  pluginCount?: number
  error?: string | null
}

export interface PluginCatalogItem {
  id: string
  name: string
  version: string
  description?: string
  author?: string
  tags?: string[]
  capabilities?: string[]
  registryId?: string
  registryName?: string
  registryUrl?: string
  installSource: string
  installed?: boolean
}

export interface PluginRegistriesResponse {
  sources: PluginRegistrySource[]
  catalog: PluginCatalogItem[]
}

export interface DoctorCheckItem {
  id: string
  category?: string
  name: string
  status: "ok" | "warn" | "error" | "fail" | string
  summary: string
  detail?: string
  remediation?: string
}

export interface DoctorReportResponse {
  status: "healthy" | "warn" | "error" | string
  generatedAt?: string
  checks: DoctorCheckItem[]
  environment?: {
    javaVersion?: string
    javaHome?: string
    osName?: string
    osArch?: string
    workspace?: string
    activeShellProfile?: string
  }
}

export interface DoctorExportResponse {
  path?: string
  fileName?: string
  sizeBytes?: number
  redacted?: boolean
  report?: DoctorReportResponse
}

import type { HarnessAcpPresetItem, HarnessAgentActivityItem, HarnessDetectedCliItem, HarnessInboundA2aStatus, HarnessRuntimeInstanceItem } from "./harnessTypes.js"
import type { TeamBoardSnapshot, TeamBoardTaskItem } from "../lib/todoHelpers.js"
export type { HarnessAcpPresetItem, HarnessAgentActivityItem, HarnessDetectedCliItem, HarnessInboundA2aStatus, HarnessRuntimeInstanceItem, TeamBoardSnapshot, TeamBoardTaskItem }

export interface ProviderPreset {
  provider: string
  label: string
  protocol: string
  defaultModel: string
  defaultBaseUrl: string
  requiresApiKey: boolean
}

export interface SavedProfileSummary {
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
  approvalMode?: string
  profiles: SavedProfileSummary[]
  presets: ProviderPreset[]
}

export interface ModelDescriptor {
  id: string
  displayName: string
  group: string
  ownedBy?: string
  contextWindow?: number
  maxOutputTokens?: number
  reasoning: boolean
  reasoningLevels: string[]
  defaultReasoningLevel?: string | null
  reasoningLevelDescriptions?: Record<string, string>
  contextWindowSource?: string
  inputModalities: string[]
  toolCall: boolean
  recommendedProtocol: "chat" | "responses" | "messages" | "gemini"
}

export interface ActiveModelMeta {
  id?: string
  displayName?: string
  group?: string
  ownedBy?: string
  contextWindow?: number
  maxOutputTokens?: number
  reasoning?: boolean
  reasoningLevels?: string[]
  defaultReasoningLevel?: string | null
  reasoningLevelDescriptions?: Record<string, string>
  contextWindowSource?: string
  inputModalities?: string[]
  toolCall?: boolean
  recommendedProtocol?: "chat" | "responses" | "messages" | "gemini" | string
}

export interface ModifiedFileItem {
  path: string
  added: number
  removed: number
}

export interface McpServerStatus {
  name: string
  connected: boolean
  enabled: boolean
  state?: string
  toolCount?: number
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

export type AgentMode = "standard" | "build" | "plan" | "minimal" | "ptc" | "creator" | "harness"

export interface HarnessOverviewPayload {
  harnessId?: string
  scopeKey?: string
  ledgerBackend?: "ha-cli" | "builtin" | string
  haAvailable?: boolean
  haVersion?: string
  presets?: Array<{ id: string; title: string; verticalId?: string; kind?: string; version?: string }>
  verticalCatalog?: Array<{ id: string; title: string; version?: string; isDefault?: boolean }>
  agentBlueprints?: Array<{ name: string; version?: number; description?: string | null; capabilities?: string[] }>
  squadRuns?: Array<{ squadRunId: string; leaderId: string; objective: string; status?: string; memberIds?: string[] }>
  stats?: {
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
  tasks?: Array<{
    taskId: string
    title: string
    goal?: string
    status: string
    verticalKind?: string | null
    targetNodeId?: string | null
    submissionId?: string | null
    assignedAgentId?: string | null
  }>
  submissions?: Array<{
    submissionId: string
    taskId: string
    completionClaim?: string
    submissionDigest?: string
    evidenceIds?: string[]
  }>
  executions?: Array<{
    executionId: string
    taskId?: string | null
    status: string
    workerId?: string | null
    targetNodeId?: string | null
  }>
  executionReviews?: Array<{
    reviewId: string
    submissionId: string
    taskId: string
    verdict: string
    rationale?: string
  }>
  consents?: Array<{
    consentId: string
    submissionId: string
    taskId: string
    approved: boolean
    rationale?: string
  }>
  escalations?: Array<{
    escalationId: string
    taskId?: string | null
    question: string
    options?: string[]
    status: string
    answer?: string | null
  }>
  evidence?: Array<{
    evidenceId: string
    taskId?: string | null
    kind?: string
    location?: string
    summary?: string
  }>
  facts?: Array<{ factId: string; taskId?: string | null; statement: string; source?: string }>
  decisions?: Array<{
    decisionId: string
    taskId?: string | null
    question: string
    chosenOption?: string
    rationale?: string
    status: string
  }>
  fleetNodes?: Array<{
    nodeId: string
    displayName?: string
    topology?: string
    status?: string
    activeExecutions?: number
    maxConcurrentExecutions?: number
    tags?: string[]
  }>
  remoteNodes?: Array<{
    id: string
    name: string
    baseUrl: string
    isLocal?: boolean
    status: string
    latencyMs?: number
  }>
  closeoutSettings?: {
    profile: "standard" | "strict"
    effectiveReview?: boolean
    effectiveConsent?: boolean
    autoReviewer?: boolean
  }
  activeGoal?: {
    id: string
    title: string
    status: string
  } | null
  agents?: {
    subagentTotal: number
    subagentRunning?: number
    teamTotal: number
    teamRunning?: number
    workerTotal: number
    workerRunning?: number
    activities?: Array<{
      id: string
      category: string
      label: string
      runtimeType?: string
      status: string
      durationMs?: number
    }>
  }
  runtimes?: HarnessRuntimeInstanceItem[]; acpPresets?: HarnessAcpPresetItem[]
  detectedInstallations?: HarnessDetectedCliItem[]; a2aServer?: HarnessInboundA2aStatus
}

export interface TrajectoryEntryItem {
  id: string
  seq: number
  kind: "user" | "context" | "thinking" | "assistant" | "tool" | "a2ui" | "system"
  role: string
  source: string
  turnNumber: number
  stepNumber: number
  status: string
  durationMs: number
  timestampMs: number
  summary: string
  preview: string
}

export interface ContextBreakdown {
  systemPromptTokens?: number
  toolDefTokens?: number
  mcpToolTokens?: number
  mcpDeferredSavedTokens?: number
  memoryTokens?: number
  skillsTokens?: number
  conversationTokens?: number
  historyTokens?: number
  autocompactBufferTokens?: number
  autoCompactBufferTokens?: number
  tokensUntilAutoCompact?: number
  freeTokens?: number
  autoCompactThresholdTokens?: number
  autoCompactThresholdPercent?: number
  autoCompactEnabled?: boolean
  usedTokens?: number
  contextLimit?: number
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
  contextTokens?: number
  contextLimit?: number
  systemPromptTokens?: number
  toolDefTokens?: number
  conversationTokens?: number
  toolCalls: number
  subcalls?: number
  errorCount: number
  byKind?: Record<string, number>
  toolBreakdown?: Record<string, number>
  contextBreakdown?: ContextBreakdown | null
}

export interface TrajectoryPayload {
  entries: TrajectoryEntryItem[]
  stats?: SessionStats
}

export interface PendingApprovalItem {
  approvalId: string
  callId?: string
  tool: string
  command: string
}

export interface PendingQuestionItem {
  questionId: string
  callId?: string
  question: string
  options: string[]
  allowFreeform: boolean
}

export interface PluginSlashCommandItem {
  command: string
  pluginId: string
  description: string
  prompt?: string
}

export interface PluginTuiSlotItem {
  pluginId: string
  name: string
  path: string
  updatedAt: number
}

export interface PluginViewItem {
  id: string
  name: string
  version: string
  description?: string
  author?: string
  source?: string
  sourceType?: string
  repository?: string
  enabled: boolean
  status: "active" | "disabled" | "error" | "inactive" | string
  error?: string
  capabilities: string[]
  tools?: string[]
  directory?: string
  tuiSlotPath?: string
}

export interface MarketplaceCatalogItem {
  id: string
  name: string
  version: string
  author: string
  description: string
  capabilities: string[]
  source: string
  installed: boolean
}

export interface PluginsPayload {
  plugins: PluginViewItem[]
  marketplace: MarketplaceCatalogItem[]
  commands: PluginSlashCommandItem[]
  slots: PluginTuiSlotItem[]
  pluginsDir?: string
  plugin?: PluginViewItem
}

export interface UndoSessionResult {
  undone: boolean
  turnId?: string
  message?: string
  restoredFiles: string[]
  session?: SessionSnapshot
}

export interface SessionCheckpointItem {
  turnId: string
  index: number
  userText: string
  timestampMs: number
  fileCount: number
  engine: string
}

export interface SessionCheckpointsPayload {
  checkpoints: SessionCheckpointItem[]
  canRedo: boolean
}

export type RewindMode = "both" | "conversation_only" | "code_only"

export interface RewindSessionResult {
  rewound: boolean
  targetTurnId: string
  restoredUserText: string
  restoredFiles: string[]
  canRedo: boolean
  message?: string
  session?: SessionSnapshot
  turns?: unknown[]
}

export interface RedoSessionResult {
  redone: boolean
  restoredFiles: string[]
  message?: string
  session?: SessionSnapshot
}

export interface ForkSessionOptions {
  fromTurnId?: string
  createWorktree?: boolean
  title?: string
}

export interface ForkSessionResult {
  forked: boolean
  sessionId: string
  parentSessionId: string
  forkedFromTurnId?: string
  worktreePath?: string
  message?: string
  session?: SessionSnapshot
}

export interface MemoryItem {
  id: string
  name: string
  description: string
  type: string
  scope: string
  modified: string
}

export interface MemoryListPayload {
  memories: MemoryItem[]
  indexLines: number
}

export interface ExportSessionResult {
  markdown: string
  filename: string
}

export interface SessionSnapshot {
  sessionId?: string | null
  workspace: string
  workspaceName: string
  mode: AgentMode
  reasoningEffort?: string | null
  busy: boolean
  configured: boolean
  provider: string
  protocol: string
  model?: string | null
  baseUrl?: string | null
  contextTokens: number
  contextLimit: number
  maxOutputTokens?: number | null
  modelCapabilities?: ModelDescriptor | null
  activeModelMeta?: ActiveModelMeta | null
  autoCompactEnabled?: boolean
  autoCompactThresholdPercent?: number
  stats?: SessionStats | null
  contextBreakdown?: ContextBreakdown | null
  modifiedFiles: ModifiedFileItem[]; todos?: Array<{ id: string; label: string; activeForm?: string; status: "done" | "active" | "pending" }>; teamBoard?: TeamBoardSnapshot | null
  mcpServers: McpServerStatus[]
  pendingApprovals: PendingApprovalItem[]
  pendingQuestions?: PendingQuestionItem[]
  undoAvailable?: boolean
  planMode?: boolean
  activeGoal?: {
    id?: string
    title?: string
    status?: string
  } | null
  jobs?: {
    jobs: Array<{ jobId: string; command: string; status: string; durationMs: number; preview?: string }>
    runningCount: number
    totalCount: number
  }
  queuedPrompts?: Array<{ id: string; input: string }>
  webConfig?: {
    searchEnabled: boolean
    searchMode: string
    effectiveClientSearchProvider: string
    fetchProvider: string
  }
  plugins?: {
    count: number
    activeCount: number
    commands: PluginSlashCommandItem[]
    slots: PluginTuiSlotItem[]
  }
}

export interface InitializeResult {
  workspace: string
  workspaceName: string
  configured: boolean
  config: ProviderConfigSnapshot
  session: SessionSnapshot
  presets: ProviderPreset[]
}

export interface SaveProviderInput {
  provider: string
  protocol?: string
  model: string
  baseUrl?: string
  apiKey?: string
  profileName?: string
  reasoningEffort?: string
  contextWindow?: number
  maxOutputTokens?: number
}

export interface ToolDiffPayload {
  file: string
  filetype: string
  patch: string
}

export interface BackendEvent {
  event: string
  data: Record<string, unknown>
}

export interface FetchModelsInput {
  provider?: string
  baseUrl: string
  apiKey?: string
}

export interface FetchModelsResult {
  url: string
  count: number
  models: string[]
  items?: ModelDescriptor[]
}

export interface FileSearchItem {
  path: string
  size: number
}

export interface SkillItem {
  name: string
  description: string
  path: string
  source: string
  modelInvocable: boolean
}

export interface SkillsPayload {
  skills: SkillItem[]
}

export interface SessionListItem {
  sessionId: string
  summary: string
  provider?: string | null
  model?: string | null
  createdAt?: number
  updatedAt?: number
  isCurrent?: boolean
}

export interface CompactSessionResult {
  beforeTokens: number
  afterTokens: number
  summary?: string | null
  session: SessionSnapshot
}

export interface Ai4jBackendClient extends Partial<import("./dutyAndGovernanceClient.js").DutyGovernanceApiClient> {
  readonly transportLabel: string
  readonly daemonUrl?: string; readonly daemonToken?: string
  readonly knowledgeClient?: import("./knowledgeClient.js").KnowledgeApiClient; readonly a2uiClient?: import("./a2uiClient.js").A2uiApiClient; readonly nativeHaClient?: import("./nativeHaClient.js").NativeHaApiClient
  connect(): Promise<InitializeResult>
  onEvent(handler: (event: BackendEvent) => void): () => void
  saveProvider(input: SaveProviderInput): Promise<{
    configured: boolean
    config: ProviderConfigSnapshot
    session: SessionSnapshot
  }>
  fetchModels(input: FetchModelsInput): Promise<FetchModelsResult>
  searchFiles(query: string, limit?: number): Promise<FileSearchItem[]>
  listSessions(): Promise<SessionListItem[]>
  resumeSession(sessionId: string): Promise<{ session: SessionSnapshot; turns: unknown[] }>
  deleteSession(sessionId: string): Promise<void>
  compactSession(): Promise<CompactSessionResult>
  sendPrompt(input: string, behavior?: "queue" | "steer"): Promise<{ accepted: boolean; queued?: boolean; steered?: boolean; sessionId?: string }>
  abort(): Promise<{ aborted: boolean }>
  setMode(mode: AgentMode): Promise<SessionSnapshot>
  setPlanMode?(enabled?: boolean): Promise<SessionSnapshot>
  listJobs?(): Promise<{ jobs: Array<{ jobId: string; command: string; status: string; durationMs: number }>; runningCount: number; totalCount: number }>
  killJob?(jobId: string): Promise<void>
  getSettings?(): Promise<Record<string, unknown>>
  updateSettings?(namespace: string, patch: Record<string, unknown>): Promise<Record<string, unknown>>
  setReasoning?(effort: string | null): Promise<SessionSnapshot>
  approve(approvalId: string, decision: "allow" | "always" | "reject"): Promise<void>
  answerQuestion?(questionId: string, answer: string): Promise<void>
  undoSession?(): Promise<UndoSessionResult>
  listCheckpoints?(): Promise<SessionCheckpointsPayload>
  rewindSession?(targetTurnId: string, mode: RewindMode): Promise<RewindSessionResult>
  redoSession?(): Promise<RedoSessionResult>
  forkSession?(opts?: ForkSessionOptions): Promise<ForkSessionResult>
  listMemories?(): Promise<MemoryListPayload>
  exportSessionMarkdown?(includeTools?: boolean): Promise<ExportSessionResult>
  listPlugins?(): Promise<PluginsPayload>
  installPlugin?(source: string): Promise<PluginsPayload>
  togglePlugin?(id: string, enabled: boolean): Promise<PluginsPayload>
  reloadPlugins?(id?: string): Promise<PluginsPayload>
  updatePlugin?(id: string): Promise<PluginsPayload>
  removePlugin?(id: string): Promise<PluginsPayload>
  getMcpGateway?(): Promise<McpGatewaySnapshot>
  toggleMcpServer?(server: string, enabled: boolean): Promise<McpGatewaySnapshot>
  getSkills?(): Promise<SkillsPayload>
  getTrajectory?(): Promise<TrajectoryPayload>
  tasks?: import("./localTaskClient.js").LocalTaskClient
  getHarnessOverview?(): Promise<HarnessOverviewPayload>
  setCloseoutProfile?(profile: "standard" | "strict"): Promise<void>
  probeRuntimeInstance?(id: string): Promise<void>
  detectRuntimeClients?(): Promise<void>
  approveAndCompleteHarnessTask?(taskId: string, submissionId: string, submissionDigest?: string): Promise<void>
  reworkHarnessSubmission?(submissionId: string): Promise<void>
  resolveHarnessDecision?(decisionId: string, status: "ACCEPTED" | "REJECTED", rationale?: string): Promise<void>
  answerHarnessEscalation?(input: { escalationId: string; answer?: string; selectedOption?: string; rationale?: string }): Promise<void>
  probeRemoteNode?(id: string): Promise<void>
  clearSession(): Promise<SessionSnapshot>
  shutdownDaemon?(): Promise<void>
  disconnect(): Promise<void>
}

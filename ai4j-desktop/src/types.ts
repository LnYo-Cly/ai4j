import type { TrajectoryA2uiFields } from "./a2ui/types"
import type { ActiveGoal, AgentsSnapshot, CloseoutSettings } from "./types/harness"

export type {
  A2aSkillSummary, AcpPresetItem, AutoClaimStatus, DetectedCliInstallation,
  InboundA2aServerStatus, RuntimeFailoverEvent, RuntimeInstanceItem,
  RuntimePoolAlert, RuntimePoolSummary,
} from "./runtimeTypes"
export * from "./types/harness"

export type AgentMode = "standard" | "build" | "plan" | "minimal" | "ptc" | "creator" | "harness"
export type ApprovalMode = "manual" | "safe" | "auto"
export type NavPage = "workbench" | "harness" | "memory" | "knowledge" | "plugins" | "models" | "settings" | string
export type WorkbenchTab = "chat" | "trajectory" | "stats" | string
export type RightDockTab = "overview" | "side-question" | "files" | "deliverables" | "preview" | "jobs" | "agents" | "knowledge" | string
export type ExternalAppTarget = "idea" | "vscode" | "cursor" | "explorer"

export interface QuotedSnippet { id: string; text: string }
export type PastedTextChip = QuotedSnippet

export interface SkillItem {
  name: string; description: string; path: string; source: string; modelInvocable: boolean
}

export interface UploadedFileResult { path: string; name: string; mimeType: string; sizeBytes: number; url: string }
export interface OpenInAppResult { opened: boolean; app: string; path: string; error?: string }

export interface HeatmapModelUsage {
  totalTokens: number; inputTokens: number; outputTokens: number
  cacheReadTokens: number; turns: number; estimatedCostUsd: number
}

export interface HeatmapDayItem {
  date: string; totalTokens: number; inputTokens: number; outputTokens: number
  cacheReadTokens: number; turns: number; estimatedCostUsd: number; topModel?: string
  byModel?: Record<string, HeatmapModelUsage>
}

export interface HeatmapHourItem {
  hour: string; totalTokens: number; inputTokens: number; outputTokens: number
  cacheReadTokens: number; turns: number; estimatedCostUsd: number; topModel?: string
  byModel?: Record<string, HeatmapModelUsage>
}

export interface Rolling24hUsage {
  totalTokens: number; inputTokens: number; outputTokens: number
  cacheReadTokens: number; turns: number; estimatedCostUsd: number
  byModel?: Record<string, HeatmapModelUsage>
  hours?: HeatmapHourItem[]
  hasHourlyData?: boolean
}

export interface StatsHeatmapResponse {
  days: HeatmapDayItem[]; allDays?: HeatmapDayItem[]; rolling24h?: Rolling24hUsage
  streakDays: number; peakDate?: string
  peakTokens: number; totalTokens30d: number; totalCost30dUsd: number
}

export interface SideQuestionTurn {
  id: string; role: "user" | "assistant"; text: string; quote?: string; model?: string
  durationMs?: number; inputTokens?: number; outputTokens?: number
  streaming?: boolean; error?: string; createdAt: string
}

export interface BackgroundJobItem {
  jobId: string; command: string; cwd?: string
  status: "running" | "completed" | "failed" | "killed" | string
  exitCode?: number | null; startedAtMs: number; finishedAtMs?: number | null
  durationMs: number; outputChars?: number; preview?: string; output?: string
}

export interface JobsSnapshot { jobs: BackgroundJobItem[]; runningCount: number; totalCount: number }

export type DeliverableAvailabilityScope = "LOCAL_ONLY" | "CENTER_PUBLISHED" | "REPO_REF"

export interface DeliverableItem {
  id: string; sessionId?: string; turnId?: string; taskId?: string; submissionId?: string
  title: string; path?: string
  kind:
    | "document" | "plan" | "report" | "code" | "diff" | "diagram" | "data"
    | "pdf" | "ppt" | "doc" | "sheet" | "html" | "image" | "markdown" | string
  extension?: string; sizeBytes?: number; summary?: string; content?: string; createdAtMs: number
  submissionVersion?: string; availabilityScope?: DeliverableAvailabilityScope | string
  producer?: string; accessibleLocation?: string; commitSha?: string
  verificationSummary?: string; uncoveredItems?: string[]
}

export interface TurnMediaItem {
  id: string; kind: "image" | string; name: string; path?: string
  mimeType?: string; sizeBytes?: number; dataUrl?: string
}

export interface TeamTaskItem {
  id: string; revision: number; subject: string; description: string
  status: "pending" | "in_progress" | "completed" | "deleted" | string
  owner?: string; blockedBy: string[]; writeScopes: string[]; ready: boolean; writeScopeWarnings: string[]
}

export interface TeamBoardSnapshot {
  enabled: boolean; sessionId?: string; revision: number
  counts: { inProgress: number; pending: number; blocked: number; completed: number; total: number }
  tasks: TeamTaskItem[]
}

export interface DocumentPreviewPayload {
  path: string; name: string; extension: string; sizeBytes: number
  kind: "pptx" | "docx" | "xlsx" | "csv" | "pdf" | "image" | "html" | "markdown" | "text" | string
  content?: string; truncated?: boolean
  slides?: Array<{ index: number; title: string; bullets: string[]; notes?: string }>
  blocks?: Array<{ type: "heading" | "paragraph" | "table"; text?: string; rows?: string[][] }>
  sheets?: Array<{ name: string; rows: string[][] }>
}

export interface QueuedPromptItem { id: string; input: string; createdAtMs: number }

export interface WebConfigSnapshot {
  searchEnabled: boolean; searchMode: "auto" | "native" | "client" | "off" | string
  searchProvider: string; effectiveClientSearchProvider: string; fetchProvider: string
  tavilyConfigured?: boolean; searxngConfigured?: boolean; braveConfigured?: boolean; customSearchConfigured?: boolean
}

export interface SettingsFieldDescriptor {
  key: string; label: string; description?: string
  type: "select" | "number" | "boolean" | "string" | "password" | string
  options?: string[]; min?: number; max?: number
}

export interface SettingsSectionDescriptor {
  id: string; namespace: string; pluginId?: string; title: string; description?: string
  icon?: string; order: number; source: "builtin" | "plugin" | string; fields: SettingsFieldDescriptor[]
}

export interface SettingsSnapshot {
  revision: number; values: Record<string, Record<string, unknown>>; sections: SettingsSectionDescriptor[]
}

export interface GuiPluginManifest {
  capabilities?: string[]
  permissions?: string[]
  slot?: string
  title?: string
  order?: number
}

export interface GuiPluginBundle {
  pluginId: string; name: string; entryPath?: string; entryUrl?: string
  guiSlots?: Array<Record<string, unknown>>; updatedAt?: number
  capabilities?: string[]; permissions?: string[]; manifest?: GuiPluginManifest
}

export interface FileTreeEntry { name: string; path: string; isDir: boolean; size: number; rootPath?: string }
export interface FileSearchItem { path: string; size: number; displayPath?: string; rootName?: string; rootPath?: string; writable?: boolean }
export interface WorkspaceFolderItem { path: string; alias?: string; writable?: boolean }
export interface FileReadResult { path: string; size: number; truncated: boolean; content: string }

export interface TypedBlock {
  type: "TEXT" | "IMAGE" | "AUDIO" | "VIDEO" | "DOCUMENT" | "REASONING" | "TOOL_CALL" | "TOOL_RESULT" | string
  text?: string; name?: string; mimeType?: string; url?: string; path?: string
  sizeBytes?: number; callId?: string; arguments?: string
}

export type TrajectoryEntry = TrajectoryA2uiFields & {
  id: string; seq: number
  kind: "user" | "context" | "compact" | "thinking" | "assistant" | "tool" | "subcall" | "a2ui" | "system"
  role: string; source: string; turnNumber: number; stepNumber: number
  requestNumber?: number; turnId?: string; status: string
  durationMs: number; timestampMs: number; startedAtMs?: number; ttftMs?: number; generationMs?: number
  tokensPerSec?: number; tokenCount?: number; toolCallOnly?: boolean; thinkingPreview?: string
  badge?: string; compactionId?: string; isSubcall?: boolean
  agentCategory?: "subagent" | "team" | "worker" | string; runtimeType?: "ai4j-sdk" | "acp" | "a2a" | string
  label?: string; summary: string; preview: string; phaseNote?: string
  toolName?: string; verb?: string; target?: string; callId?: string; failed?: boolean
  diff?: { file: string; filetype: string; patch: string }
  blocks?: TypedBlock[]; sourceMeta?: Record<string, unknown>; rawContent?: unknown
}

export interface ContextBreakdown {
  systemPromptTokens?: number; systemToolsTokens?: number
  mcpToolsTokens?: number; mcpDeferredTokens?: number; mcpToolCount?: number
  mcpServers?: Array<{ name: string; tokens?: number; toolCount?: number; deferred?: boolean }>
  skillsTokens?: number; memoryFilesTokens?: number
  memoryFiles?: Array<{ name: string; tokens: number }>
  messagesTokens?: number; autoCompactEnabled?: boolean; autoCompactThresholdPercent?: number
  autoCompactBufferTokens?: number; freeSpaceTokens?: number; untilAutoCompactTokens?: number
}

export interface SessionStats {
  turns: number; steps: number; requests?: number
  totalTokens: number; inputTokens?: number; uncachedInputTokens?: number
  outputTokens?: number; cacheReadTokens?: number; cacheWriteTokens?: number
  reasoningTokens?: number; usageExact?: boolean; tokensPerSec: number; cacheHitPercent: number
  modelDurationMs?: number; toolDurationMs?: number; approvalWaitMs?: number
  lastPrepMs?: number; avgPrepMs?: number; avgTtftMs?: number
  contextTokens: number; contextLimit: number
  systemPromptTokens?: number; toolDefTokens?: number; conversationTokens?: number
  contextBreakdown?: ContextBreakdown; toolCalls: number; subcalls?: number; errorCount: number
  byKind: Record<string, number>; toolBreakdown: Record<string, number>
}

export interface TrajectoryPayload { entries: TrajectoryEntry[]; stats: SessionStats }
export interface PendingApproval { approvalId: string; callId?: string; tool: string; command: string }
export interface PendingQuestion { questionId: string; callId?: string; question: string; options: string[]; allowFreeform: boolean }
export interface TodoItem { id: string; label: string; activeForm?: string; status: "done" | "active" | "pending" }
export interface ModifiedFileItem { path: string; added: number; removed: number }

export interface ModelDescriptor {
  id: string; displayName: string; group: string; ownedBy?: string
  contextWindow?: number; contextWindowSource?: "auto" | "manual"; maxOutputTokens?: number
  reasoning: boolean; reasoningLevels: string[]; defaultReasoningLevel?: string
  reasoningLevelDescriptions?: Record<string, string>
  inputModalities: string[]; toolCall: boolean; recommendedProtocol: string
}

export interface ProviderProfileItem {
  name: string; provider: string; protocol?: string; model?: string; baseUrl?: string; apiKeyConfigured: boolean; apiKeyMasked?: string; customModels?: string[]; enabledModels?: string[] | null
}

export interface ProviderConfigSnapshot {
  configured: boolean; workspace: string; provider: string; protocol: string
  model?: string | null; baseUrl?: string | null; apiKeyConfigured: boolean; apiKeyMasked: string
  activeProfile?: string | null; approvalMode?: ApprovalMode | string; profiles: ProviderProfileItem[]
}

export interface PluginItem {
  id: string; name: string; version: string; description?: string; author?: string
  source?: string; sourceType?: string; enabled: boolean; status: string; error?: string
  capabilities: string[]; tools?: string[]; directory?: string
}

export interface MarketplaceItem {
  id: string; name: string; version: string; author: string; description: string
  capabilities: string[]; source: string; installed: boolean
}

export interface McpGatewayServerItem {
  name: string; transport: string; enabled: boolean; connected: boolean
  state: "connected" | "disabled" | "paused" | "error" | "missing" | "idle" | string
  toolCount: number; circuitOpen?: boolean; retryAfterMs?: number; lastError?: string
  url?: string; command?: string; args?: string[]; tools?: string[]
}

export interface McpGatewaySnapshot {
  toolMode: "gateway" | "eager" | string; cachePreserving: boolean; workspacePath?: string
  pooledServers: number; connectedCount: number; enabledCount: number
  circuitOpenCount: number; reuseHits: number; servers: McpGatewayServerItem[]
}

export interface PluginsPayload {
  plugins: PluginItem[]; marketplace: MarketplaceItem[]
  commands: Array<{ command: string; pluginId: string; description: string }>
  slots: Array<{ pluginId: string; name: string; path: string; updatedAt: number }>
  guiBundles?: GuiPluginBundle[]; pluginsDir?: string; plugin?: PluginItem
}

export interface SessionListItem {
  sessionId: string; summary: string; titleSource?: "user" | "llm" | "fallback" | string
  pinned?: boolean; archived?: boolean; archivedAt?: number
  status?: "running" | "awaiting_approval" | "awaiting_question" | "idle" | string
  provider?: string | null; model?: string | null; contextTokens?: number; contextLimit?: number
  workspaceName?: string; createdAt?: number; updatedAt?: number; isCurrent?: boolean
  parentSessionId?: string; forkedFromTurnId?: string; running?: boolean
  lastTaskId?: string; linkedTaskIds?: string[]
}

export type WorkspaceKind = "project" | "ssh" | string
export type WorkspaceSourceType = "local" | "github" | "cloud" | "upload" | "ssh" | string

export interface WorkspaceSshConfig {
  host: string; port: number; username: string; remotePath: string
  authType: "key" | "password" | "agent" | string; identityFile?: string; passwordSaved?: boolean
}

export interface FsDirectoryEntry { name: string; path: string; hidden: boolean; isGitRepo: boolean }
export interface FsShortcutItem { label: string; path: string; icon: "home" | "desktop" | "documents" | "downloads" | "cloud" | "workspace" | "folder" | string }
export interface FsBrowseResult {
  currentPath: string; parentPath?: string | null; isGitRepo: boolean
  directories: FsDirectoryEntry[]; roots: string[]; shortcuts: FsShortcutItem[]
}

export interface SshHostPreset { alias: string; host: string; port: number; username?: string; identityFile?: string }
export interface SshPresetsResult { hosts: SshHostPreset[]; identityFiles: string[] }
export interface SshTestResult {
  ok: boolean; host: string; port: number; username: string; remotePath: string
  latencyMs: number; remoteOs?: string; remoteDirExists: boolean; message: string
}

export interface WorkspaceCreateResponse {
  workspace?: {
    path: string; name: string; kind: WorkspaceKind; sourceType: WorkspaceSourceType
    sourceUrl?: string; branch?: string; fileCount?: number
    ssh?: WorkspaceSshConfig; additionalFolders?: WorkspaceFolderItem[]
  }
  workspaces: SessionSnapshot[]
}

export interface SessionSnapshot {
  sessionId?: string | null; workspace: string; workspaceName: string
  additionalFolders?: WorkspaceFolderItem[]; kind?: WorkspaceKind; sourceType?: WorkspaceSourceType
  sourceUrl?: string; branch?: string; ssh?: WorkspaceSshConfig
  mode: AgentMode; approvalMode?: ApprovalMode | string; planMode?: boolean
  teamCollaborationEnabled?: boolean; a2uiEnabled?: boolean; outputStyle?: string
  teamBoard?: TeamBoardSnapshot; reasoningEffort?: string | null
  busy: boolean; configured: boolean; provider: string; protocol: string
  model?: string | null; baseUrl?: string | null; activeModelMeta?: ModelDescriptor | null
  activeRuntimeId?: string | null; activeRuntimeName?: string | null; activeRuntimeType?: string | null
  activeRuntimeIcon?: string | null; activeRuntimeModel?: string | null; activeRuntimeModels?: string[]
  autoCompactEnabled?: boolean; autoCompactThresholdPercent?: number
  contextTokens: number; contextLimit: number; modifiedFiles: ModifiedFileItem[]
  todos?: TodoItem[]; mcpServers: Array<{ name: string; connected: boolean; toolCount?: number }>
  pendingApprovals: PendingApproval[]; pendingQuestions?: PendingQuestion[]
  undoAvailable?: boolean; stats?: SessionStats; activeGoal?: ActiveGoal | null
  closeoutSettings?: CloseoutSettings; agents?: AgentsSnapshot; jobs?: JobsSnapshot
  deliverables?: DeliverableItem[]; queuedPrompts?: QueuedPromptItem[]
  webConfig?: WebConfigSnapshot; interruptedTurn?: InterruptedTurnInfo | null; canRedo?: boolean
}

export interface ChatToolCall {
  id: string; verb: string; rawName?: string; target: string
  status: "running" | "awaiting_approval" | "success" | "error"
  summary: string; durationMs: number; arguments?: string; rawOutput?: string
  diff?: { file: string; filetype: string; patch: string }
}

export interface ContextInjectionItem { source: string; body: string; supersedes: boolean }

export type ChatTimelineItem =
  | { id: string; kind: "context"; context: ContextInjectionItem }
  | { id: string; kind: "thinking"; text: string }
  | { id: string; kind: "text"; text: string }
  | { id: string; kind: "tool"; tool: ChatToolCall }
  | { id: string; kind: "media"; media: TurnMediaItem }
  | { id: string; kind: "a2ui"; surfaceId: string }
  | { id: string; kind: "steer"; text: string; timestamp?: string }

export interface CompactCheckpointInfo {
  compactionId: string; beforeTokens: number; afterTokens: number
  beforeItemCount?: number; afterItemCount?: number; strategy?: string
  fallbackSummary?: boolean; automatic?: boolean; forkedPrefix?: boolean; summary?: string
}

export interface SentMessageSnapshot {
  clientRequestId: string; rawText: string; text: string
  attachments: TypedBlock[]; mentionedFiles: string[]; quotedSnippets: QuotedSnippet[]
  selectedSkills: Array<{ cmd: string; name: string; source: "skill" | "mcp"; desc?: string; path?: string }>
  pastedTexts?: PastedTextChip[]; approvalMode: ApprovalMode; workspacePath: string | null; createdAtMs: number
}
export type TurnFailureKind = "not_accepted" | "unknown_acceptance" | "partial_interrupted"
export interface PromptRequestStatusResponse {
  found: boolean; accepted: boolean; clientRequestId: string
  status: "accepted" | "queued" | "steered" | "running" | "completed" | "failed" | "aborted" | "not_found" | string
  turnId?: string | null; sessionId?: string | null; partialOutput?: boolean
  output?: string | null; error?: string | null; acceptedAtMs?: number; updatedAtMs?: number
}

export interface ChatTurn {
  id: string; role: "user" | "assistant" | "compact"; timestamp: string; text: string
  thinking?: string; compact?: CompactCheckpointInfo; contexts?: ContextInjectionItem[]
  tools?: ChatToolCall[]; media?: TurnMediaItem[]; timeline?: ChatTimelineItem[]
  attachments?: TypedBlock[]; streaming?: boolean; meta?: string; error?: string
  sentSnapshot?: SentMessageSnapshot; failureKind?: TurnFailureKind; serverAccepted?: boolean; reconciling?: boolean; clientRequestId?: string
  foldSegments?: Array<{ segmentIndex: number; startedAtMs?: number; completedAtMs?: number; durationMs?: number }>
  turnUsage?: {
    totalTokens?: number; inputTokens?: number; uncachedInputTokens?: number
    cacheReadTokens?: number; outputTokens?: number; model?: string; provider?: string; durationMs?: number
  }
}

export interface InitializePayload {
  workspace: string; workspaceName: string; configured: boolean
  config: ProviderConfigSnapshot; session: SessionSnapshot; interruptedTurn?: InterruptedTurnInfo | null
}

// ---- Memory, Checkpoints, Fork & Export ----

export type MemoryEntryType = "user" | "feedback" | "project" | "reference"
export type MemoryScope = "global" | "project"

export interface MemoryEntryItem {
  id: string; name: string; description: string; type: MemoryEntryType; scope: MemoryScope
  originSessionId?: string; modified: string; provenance?: string; body: string; path: string
}

export interface MemoryListResponse {
  memories: MemoryEntryItem[]; indexLines: number; globalDir: string; projectDir: string; forbidGlobalMemory?: boolean
}
export type MemorySaveRequest = Omit<MemoryEntryItem, "id" | "modified" | "path"> & { id?: string }
export interface MemorySaveResponse { saved: boolean; memory: MemoryEntryItem }
export interface MemoryDeleteResponse { deleted: boolean }
export interface MemoryImportClaudeResponse { importedCount: number; skippedCount: number; files: string[] }

export interface TurnCheckpointItem {
  turnId: string; index: number; userText: string; timestampMs: number
  fileCount: number; engine: "shadow-git" | "file-backup"
}
export interface CheckpointListResponse { checkpoints: TurnCheckpointItem[]; canRedo: boolean }
export type RewindMode = "both" | "conversation_only" | "code_only"

export interface SessionRewindResponse {
  rewound: boolean; targetTurnId: string; restoredUserText: string
  restoredAttachments?: TypedBlock[]; restoredFiles: string[]; canRedo: boolean; session?: SessionSnapshot
}
export interface SessionRedoResponse { redone: boolean; restoredFiles: string[]; session?: SessionSnapshot }
export interface SessionForkRequest { fromTurnId?: string; createWorktree?: boolean; title?: string }
export interface SessionForkResponse {
  forked: boolean; sessionId: string; parentSessionId: string
  forkedFromTurnId?: string; worktreePath?: string; session?: SessionSnapshot
}
export interface InterruptedTurnInfo { sessionId: string; turnId: string; userText: string; stepCount: number; interruptedAtMs: number }
export interface SessionExportMarkdownResponse { markdown: string; filename: string }

// ---- Remote Access, Plugin Registries & Doctor ----

export interface RemoteAccessStatus {
  enabled: boolean; bindHost: string; port: number; publicUrl?: string
  lanUrls: string[]; allowedHosts: string[]; pairingActive: boolean; pairedDeviceCount: number
}
export interface RemoteConfigRequest { enabled?: boolean; publicUrl?: string; allowedHosts?: string[] }
export interface RemotePairingCreateResponse { pairingToken: string; expiresAtEpochMs: number; pairUrl: string; qrPayload: string }
export interface RemotePairingRedeemResponse { deviceId: string; deviceToken: string; deviceName: string; pairedAtEpochMs: number }
export interface RemotePairedDevice { deviceId: string; deviceName: string; pairedAtEpochMs: number; lastSeenAtEpochMs: number; remoteAddress?: string }
export interface RemoteDevicesResponse { devices: RemotePairedDevice[] }
export interface RemoteDeviceRevokeResponse { ok: boolean; revokedDeviceId: string }

export interface ChannelReceiverHealth {
  channelId: string; status: "connected" | "connecting" | "reconnecting" | "disconnected" | "error" | string
  lastConnectedAt?: number | null; lastEventAt?: number | null; lastError?: string | null; reconnectAttempts: number
}
export interface RemoteChannelsResponse { channels: ChannelReceiverHealth[] }

export interface PluginRegistrySource {
  id: string; name: string; url: string; enabled?: boolean
  lastRefreshedAtEpochMs?: number | null; pluginCount?: number; error?: string | null
}
export interface PluginCatalogItem {
  id: string; name: string; version: string; description?: string; author?: string
  tags?: string[]; capabilities?: string[]; registryId?: string; registryName?: string
  registryUrl?: string; installSource: string; installed?: boolean
}
export interface PluginRegistriesResponse { sources: PluginRegistrySource[]; catalog: PluginCatalogItem[] }

export interface DoctorCheckItem {
  id: string; category?: string; name: string
  status: "ok" | "warn" | "error" | "fail" | string; summary: string; detail?: string; remediation?: string
}
export interface DoctorReportResponse {
  status: "healthy" | "warn" | "error" | string; generatedAt?: string; checks: DoctorCheckItem[]
  environment?: { javaVersion?: string; javaHome?: string; osName?: string; osArch?: string; workspace?: string; activeShellProfile?: string }
}
export interface DoctorExportResponse {
  path?: string; fileName?: string; sizeBytes?: number; redacted?: boolean; report?: DoctorReportResponse
}


import type { DesktopDaemonClient } from "@/api/client"
import type { KnowledgeApiClient } from "@/api/knowledgeClient"
import type { OpenFileTabItem } from "@/components/ai/WorkspaceFileTabViewer"
import type { KeyedSlotEntry, SlotRenderProps, UiSlotRegistry } from "@/slots/UiSlotRegistry"
import type {
  ActiveGoal,
  AgentsSnapshot,
  DeliverableItem,
  ExternalAppTarget,
  FileReadResult,
  JobsSnapshot,
  QuotedSnippet,
  RightDockTab,
  SideQuestionTurn,
  WorkspaceFolderItem,
} from "@/types"
import type { KnowledgeCitationFocusTarget } from "@/types/knowledge"

export type NextGenRailTab = "projects" | "bots" | "groups"

export type NextGenPrimaryNav =
  | "inbox"
  | "automation"
  | "knowledge"
  | "memory"
  | "extensions"
  | "settings"
  | "project"
  | "bot"
  | "group"

export type NextGenProjectTab = "chat" | "tasks"

export type NextGenGroupTab = "chat" | "tasks"

export type NextGenExtensionsSubTab = "plugins" | "agents" | "presets"

export type NextGenRightTab =
  | "evidence"
  | "changes"
  | "files"
  | "file_tab"
  | "preview"
  | "deliverables"
  | "citations"
  | "side_question"
  | "jobs"
  | "plugin"
  | "task"
  | "bot"
  | "group"

export interface NextGenRightDockBridge {
  open: boolean
  setOpen: (open: boolean) => void
  tab: RightDockTab
  setTab: (tab: RightDockTab) => void
  client: DesktopDaemonClient
  connected: boolean
  workspaceName: string
  workspacePath: string | null
  additionalFolders: WorkspaceFolderItem[]
  modifiedFiles: Array<{ path: string; added: number; removed: number }>
  openFileTabs: OpenFileTabItem[]
  sessionFileDiffs: Record<string, string>
  previewFile: FileReadResult | null
  onOpenFile: (
    path: string,
    opts?: { startLine?: number; endLine?: number; diffPatch?: string; preferDiff?: boolean },
  ) => void
  onCloseFileTab: (path: string) => void
  onToggleFileTabMode: (path: string, nextMode: "code" | "diff") => void
  onRefreshFileTab: (path: string) => void
  onOpenInApp: (path: string, app: ExternalAppTarget, line?: number) => void
  deliverables: DeliverableItem[]
  selectedDeliverable: DeliverableItem | null
  onSelectDeliverable: (item: DeliverableItem | null) => void
  jobs: JobsSnapshot
  agents: AgentsSnapshot | null
  onKillJob: (jobId: string) => void
  onRefreshJobs: () => void
  kbClient: KnowledgeApiClient
  knowledgeCitationTarget: KnowledgeCitationFocusTarget | null
  onSelectKnowledgeCitation: (target: KnowledgeCitationFocusTarget) => void
  onOpenInKnowledge: (
    datasetId: string,
    documentId: string,
    focus?: { chunkId?: string | null; startOffset?: number | null; endOffset?: number | null },
  ) => void
  sideQuestionTurns: SideQuestionTurn[]
  onChangeSideQuestionTurns: (updater: (prev: SideQuestionTurn[]) => SideQuestionTurn[]) => void
  sideQuestionQuote: QuotedSnippet | null
  onClearSideQuestionQuote: () => void
  mainContextExcerpt: string
  onPromoteSideQuestionToMain: (text: string) => void
  onQuoteSelection: (text: string) => void
  onSideQuestionSelection: (text: string) => void
  sideQuestionFocusSignal: number
  pluginTabs: KeyedSlotEntry[]
  slotRegistry?: UiSlotRegistry
  slotProps: SlotRenderProps
  onDisablePlugin?: (pluginId: string) => void
  activeGoal: ActiveGoal | null
  onZoomImage: (img: { src: string; name: string; path?: string; downloadUrl?: string }) => void
}

export type ProjectLedgerMode = "none" | "local" | "remote"

export type DelegationStatus = "planned" | "active" | "blocked" | "in_review" | "done"

export type DelegationOwnership = "mine" | "colleague" | "claimable"

export type SourceHealthState = "online" | "offline" | "auth_expired" | "degraded"

export interface ProjectSyncBinding {
  mode: "local_only" | "company_hub"
  ledgerMode?: ProjectLedgerMode
  boundCenterId?: string | null
  hubUrl: string
  hubLabel: string
  projectKey: string
  governanceMode: "lightweight" | "strict_ha"
  isolatePersonalMemory: boolean
  health: SourceHealthState
  healthDetail?: string
}

export interface PreviewSessionItem {
  sessionId: string
  projectId: string
  title: string
  updatedAt: string
  active: boolean
  running?: boolean
  linkedTaskCount?: number
  live?: boolean
}

export interface PreviewProjectRecord {
  id: string
  name: string
  path?: string
  live?: boolean
  unreadDecisions: number
  sync: ProjectSyncBinding
  sessions: PreviewSessionItem[]
}

export interface SourceHealthAlert {
  sourceId: string
  hubLabel: string
  hubUrl: string
  state: Exclude<SourceHealthState, "online">
  affectedProjects: string[]
  message: string
}

export interface PreviewEvidenceArtifact {
  id: string
  kind: "explainer_html" | "da_report" | "live_preview" | "markdown"
  title: string
  subtitle: string
  badge: string
  generatedAt: string
  statsSummary: string
  htmlContent?: string
  markdownContent?: string
  previewUrl?: string
}

export interface PreviewDiffFile {
  path: string
  added: number
  removed: number
  patch: string
}

export interface ProcessTrustSignal {
  label: string
  detail: string
  verified: boolean
}

export interface PeerTrustRequestPayload {
  requesterName: string
  requesterBot: string
  scope: "read_only_sandbox" | "write_or_a2a"
  targetProjectName: string
  localPathPreview: string
  querySummary: string
  autoAllowReadOnlyEligible: boolean
}

export interface DecisionEnvelope {
  id: string
  kind: "acceptance" | "premise_challenge" | "peer_trust" | "decision_proposal" | "escalation"
  projectId: string
  projectName: string
  taskId?: string
  title: string
  summary: string
  createdAt: string
  submissionDigest?: string
  status: "pending" | "approved" | "rejected" | "rework_requested"
  liveRef?: {
    kind: "task" | "decision" | "escalation"
    id: string
    submissionId?: string | null
  }
  trustChain?: ProcessTrustSignal[]
  evidenceArtifacts?: PreviewEvidenceArtifact[]
  diffFiles?: PreviewDiffFile[]
  peerRequest?: PeerTrustRequestPayload
}

export interface DelegationView {
  id: string
  projectId: string
  projectName: string
  title: string
  status: DelegationStatus
  ownership: DelegationOwnership
  accountableCeo: string
  executorIdentity: string
  executorRuntime: string
  squadSummary?: string
  updatedAt: string
  commitsCount: number
  changedFilesCount: number
  testsPassed: number
  testsTotal: number
  premiseChallenge?: string | null
  submissionDigest?: string
  contractSummary: string
  reviewSummary: string
  evidenceArtifacts: PreviewEvidenceArtifact[]
  diffFiles: PreviewDiffFile[]
  liveTaskId?: string
}

export interface ActionRailStep {
  kind: "read" | "edit" | "command" | "verify" | "delegate"
  label: string
  detail: string
}

export interface PreviewConversationTurn {
  id: string
  projectId: string
  sessionId: string
  userText: string
  timestamp: string
  completed: boolean
  stepCount: number
  durationSec: number
  thinkingSummary: string
  actionRail: ActionRailStep[]
  conclusion: string
  l0QuickEdit?: {
    fileSummary: string
    undone?: boolean
    promotedTaskId?: string
  }
  decisionId?: string
}

export interface PreviewBotRecord {
  id: string
  name: string
  roleTitle: string
  summary: string
  /** Strictly 0 or 1 project boundary (never multi-project). */
  boundProjectId: string | null
  boundProjectName: string | null
  sleepState: "sleeping_0_token" | "patrolling" | "running"
  patrolSchedule: string
  dreamEnabled: boolean
  quietHours: string
  feishuBound: boolean
  dailyBudgetUsd: number
  spentTodayUsd: number
  trustSummary: string
  agentJsonPreview: string
  recentActivity: Array<{ id: string; time: string; summary: string }>
}

export interface PreviewGroupMember {
  id: string
  name: string
  kind: "human" | "bot"
  role: string
  online: boolean
}

export interface PreviewGroupMessage {
  id: string
  senderName: string
  senderKind: "human" | "bot"
  senderRole: string
  timestamp: string
  content: string
  decisionId?: string
}

export interface PreviewGroupChat {
  id: string
  name: string
  description: string
  projectId: string
  projectName: string
  members: PreviewGroupMember[]
  messages: PreviewGroupMessage[]
  linkedTaskIds: string[]
}

export interface TrustGrantRecord {
  id: string
  peerName: string
  peerBot: string
  projectName: string
  readOnlyAutoAllow: boolean
  writePolicy: "always_ask"
  lastUsedAt: string
}

export interface LedgerEntryRecord {
  id: string
  projectId: string
  kind: "decision" | "fact" | "rule" | "event"
  title: string
  status: string
  detail: string
  source: string
  timestamp: string
}

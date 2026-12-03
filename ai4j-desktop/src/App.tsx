import {
  AlertTriangle,
  ArrowDown,
  ArrowRight,
  ArrowUp,
  BarChart3,
  Bot,
  Check,
  ChevronDown,
  ChevronUp,
  Clock,
  Code2,
  Compass,
  Copy,
  Cpu,
  Database,
  Download,
  Edit3,
  FileAudio,
  FileCode2,
  FileText,
  FileVideo,
  Flag,
  Folder,
  GitBranch,
  HelpCircle,
  Image as ImageIcon,
  LayoutList,
  ListTodo,
  Loader2,
  Menu,
  MessageSquare,
  MessagesSquare,
  Moon,
  PanelLeft,
  PanelRight,
  Paperclip,
  Pause,
  PauseCircle,
  Play,
  PlayCircle,
  Plus,
  Puzzle,
  Redo2,
  RefreshCw,
  RotateCcw,
  Scissors,
  Search,
  Server,
  Settings,
  Shield,
  ShieldAlert,
  ShieldCheck,
  Smartphone,
  Sparkles,
  Square,
  Sun,
  Target,
  Terminal,
  ThumbsDown,
  ThumbsUp,
  Trash2,
  Undo2,
  Users,
  X,
  Zap,
} from "lucide-react"
import { lazy, Suspense, useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import { Toaster, toast as sonnerToast } from "sonner"
import { DesktopDaemonClient } from "@/api/client"
import {
  ComposerContextTray,
  ComposerPlusMenu,
  FileMentionPopup,
  ModeDropdownButton,
  normalizeModeKey,
  PermissionDropdownButton,
  SlashCommandPopup,
  type SelectedSkillChip,
  type SlashCmdItem,
} from "@/components/ai/ComposerParts"
import {
  ContextInjectionBlock,
  ReasoningBlock,
  splitContextInjections,
  ToolCallCard,
  type ChatProcessMode,
} from "@/components/ai/AgentBlocks"
import {
  ConversationMinimap,
  type MinimapCompactBoundary,
  type MinimapTurnPair,
} from "@/components/ai/ConversationMinimap"
import { TelemetryPopovers } from "@/components/ai/TelemetryPopovers"
import {
  ArtifactDeliverableCard,
  ImageLightboxModal,
  TurnImageGallery,
} from "@/components/ai/DeliverableCard"
import { extractTurnSources, SourcesBlock } from "@/components/ai/CitationBlocks"
import { GitHubPreviewProvider } from "@/components/ai/GitHubRefCard"
import { MarkdownRenderer } from "@/components/ai/MarkdownRenderer"
import {
  extractSelectedTextInContainer,
  QuotedTurnCard,
  SelectionQuoteToolbar,
  splitLeadingQuotedBlocks,
} from "@/components/ai/SelectionQuoteToolbar"
import { Shimmer } from "@/components/ai/Shimmer"
import { extractTurnChangedFiles, TurnChangedFilesCard } from "@/components/ai/TurnChangedFilesCard"
import type { OpenFileTabItem } from "@/components/ai/WorkspaceFileTabViewer"
import {
  InlineTokenComposer,
  type InlineComposerSnapshot,
  type InlineTokenComposerHandle,
  type InlineTokenData,
} from "@/components/ai/InlineTokenComposer"
import { CommandPaletteModal } from "@/components/CommandPaletteModal"
import { parseFileRef } from "@/components/ui/file-icon"
import { ResizeHandle, useResizablePane } from "@/components/ui/resize-handle"
import { LeftSidebar } from "@/components/LeftSidebar"
import { SessionActionModals } from "@/components/modals/SessionActionModals"
import { ModelConfigPopover } from "@/components/ModelConfigPopover"
import { OverviewPopover } from "@/components/OverviewPopover"
import { ShortcutsModal } from "@/components/ShortcutsModal"
import { ComposerInteractionCards } from "@/components/workbench/ComposerInteractionCards"
import { A2uiTurnSurfaces } from "@/components/a2ui/A2uiTurnSurfaces"
import { useA2uiSurfaces } from "@/hooks/useA2uiSurfaces"
import { EmptyLandingHero } from "@/components/workbench/EmptyLandingHero"
import { FloatingTaskGoalTray } from "@/components/workbench/FloatingTaskGoalTray"
import { WorkbenchHeader } from "@/components/workbench/WorkbenchHeader"
import {
  BUILTIN_SLASH_CMDS,
  BrandMark,
  ContextRing,
  modeDisplay,
} from "@/components/workbench/studioMeta"
import { DEMO_TRAJECTORY, EMPTY_STATS } from "@/lib/demoData"
import { detectClientDeviceName, getActiveModelMeta, isInternalHiddenContextSource } from "@/lib/studioGuards"
import {
  appendCompactTurnIfMissing,
  appendTimelineContext,
  appendTimelineDelta,
  appendTimelineMedia,
  appendTimelineSteer,
  buildCompactTurn,
  deriveTurnTextFromTimeline,
  extractCompactInfoFromEntry,
  extractCompactInfoFromRecord,
  extractContextBlockFromEntry,
  findModelDescriptor,
  formatModelWindowShort,
  hhmm,
  hydrateTurnsFromTrajectory,
  stripMarkdownPreview,
  upsertTimelineTool,
} from "@/lib/trajectoryHydrator"
import { refreshPostCompactTelemetry, refreshPostTurnTelemetry } from "@/lib/sessionSync"

const CreateWorkspaceModal = lazy(() =>
  import("@/components/CreateWorkspaceModal").then((m) => ({ default: m.CreateWorkspaceModal })),
)
import { useTrayCheckUpdateListener } from "@/components/settings/AboutUpdatesPanel"
const HarnessView = lazy(() => import("@/components/HarnessView").then((m) => ({ default: m.HarnessView })))
const MemoryView = lazy(() => import("@/components/MemoryView").then((m) => ({ default: m.MemoryView })))
const ModelsView = lazy(() => import("@/components/ModelsView").then((m) => ({ default: m.ModelsView })))
const MultiAgentDrawer = lazy(() => import("@/components/MultiAgentDrawer").then((m) => ({ default: m.MultiAgentDrawer })))
const PluginsView = lazy(() => import("@/components/PluginsView").then((m) => ({ default: m.PluginsView })))
const RightDockPanel = lazy(() => import("@/components/RightDockPanel").then((m) => ({ default: m.RightDockPanel })))
const SettingsView = lazy(() => import("@/components/SettingsView").then((m) => ({ default: m.SettingsView })))
const StatsView = lazy(() => import("@/components/StatsView").then((m) => ({ default: m.StatsView })))
const TrajectoryView = lazy(() => import("@/components/TrajectoryView").then((m) => ({ default: m.TrajectoryView })))
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog"
import { Input } from "@/components/ui/input"
import { Kbd } from "@/components/ui/kbd"
import { cn, formatDuration, formatRelativeTime, formatTokens } from "@/lib/utils"
import {
  SlotHocView,
  SlotKeyedView,
  SlotListView,
  SlotSingleView,
  UiSlotRegistry,
  type KeyedSlotEntry,
} from "@/slots/UiSlotRegistry"
import type {
  ActiveGoal,
  AgentCategory,
  AgentMode,
  AgentsSnapshot,
  ApprovalMode,
  ChatTimelineItem,
  ChatToolCall,
  ChatTurn,
  CloseoutSettings,
  CompactCheckpointInfo,
  ContextInjectionItem,
  DeliverableItem,
  ExternalAppTarget,
  FileReadResult,
  HarnessOverview,
  InterruptedTurnInfo,
  JobsSnapshot,
  MarketplaceItem,
  McpGatewaySnapshot,
  ModelDescriptor,
  ModifiedFileItem,
  NavPage,
  PastedTextChip,
  PendingApproval,
  PendingQuestion,
  PluginCatalogItem,
  PluginItem,
  PluginRegistrySource,
  PluginsPayload,
  ProviderConfigSnapshot,
  QueuedPromptItem,
  QuotedSnippet,
  RemoteNodeConnection,
  RewindMode,
  RightDockTab,
  SessionListItem,
  SessionSnapshot,
  SessionStats,
  SettingsSnapshot,
  SideQuestionTurn,
  SkillItem,
  TeamBoardSnapshot,
  TodoItem,
  TrajectoryEntry,
  TurnMediaItem,
  TypedBlock,
  WebConfigSnapshot,
  WorkbenchTab,
} from "@/types"

export default function App() {
  const { t } = useTranslation()
  const clientRef = useRef<DesktopDaemonClient | null>(null)
  if (!clientRef.current) {
    clientRef.current = new DesktopDaemonClient()
  }
  const client = clientRef.current

  const [theme, setTheme] = useState<"light" | "dark">(() => {
    try {
      const saved = localStorage.getItem("ai4j-desktop-theme")
      return saved === "dark" ? "dark" : "light"
    } catch {
      return "light"
    }
  })
  const [sidebarOpen, setSidebarOpen] = useState(() =>
    typeof window === "undefined" ? true : window.innerWidth >= 860,
  )
  const [navPage, setNavPage] = useState<NavPage>("workbench")
  const [updateCheckToken, setUpdateCheckToken] = useState(0)
  const handleTrayCheckUpdate = useCallback(() => {
    setNavPage("settings")
    setUpdateCheckToken((n) => n + 1)
  }, [])
  useTrayCheckUpdateListener(handleTrayCheckUpdate)
  const [workbenchTab, setWorkbenchTab] = useState<WorkbenchTab>("chat")
  const [createWorkspaceOpen, setCreateWorkspaceOpen] = useState(false)
  const [commandPaletteOpen, setCommandPaletteOpen] = useState(false)
  const [shortcutsModalOpen, setShortcutsModalOpen] = useState(false)
  const [copiedTurnId, setCopiedTurnId] = useState<string | null>(null)
  const [taskTrayOpen, setTaskTrayOpen] = useState(false)
  const [showScrollDown, setShowScrollDown] = useState(false)
  const [chatScrollEdge, setChatScrollEdge] = useState<{ top: boolean; bottom: boolean }>({
    top: false,
    bottom: false,
  })
  const chatScrollRef = useRef<HTMLDivElement | null>(null)
  const isNearBottomRef = useRef(true)
  const promptHistoryRef = useRef<string[]>([])
  const historyIndexRef = useRef<number>(-1)
  const liveDraftRef = useRef<string>("")
  const isMac = useMemo(
    () =>
      typeof navigator !== "undefined" &&
      /Mac|iPhone|iPad/i.test(navigator.platform || navigator.userAgent),
    [],
  )

  const [connected, setConnected] = useState(false)
  const [appBooting, setAppBooting] = useState(true)
  const [initialHydrating, setInitialHydrating] = useState(true)
  const [connectError, setConnectError] = useState<string | null>(null)
  const [daemonReconnect, setDaemonReconnect] = useState<{
    attempt: number
    delayMs: number
    reason: string
  } | null>(null)
  const [turnRetry, setTurnRetry] = useState<{
    turnId: string
    attempt: number
    maxRetries: number
    delayMs: number
    reason: string
    resetPartial: boolean
  } | null>(null)
  const bootReconnectTimerRef = useRef<number | null>(null)
  const bootReconnectAttemptRef = useRef<number>(0)
  const connectEpochRef = useRef<number>(0)
  const sessionDataEpochRef = useRef<number>(0)
  const liveStatusSeqRef = useRef<number>(0)
  const [activeWorkspacePath, setActiveWorkspacePath] = useState<string | null>(() => client.getWorkspace())
  const [workspaceName, setWorkspaceName] = useState("默认工作区")
  const [workspaces, setWorkspaces] = useState<SessionSnapshot[]>([])
  const [sessions, setSessions] = useState<SessionListItem[]>([])
  const [sessionsLoading, setSessionsLoading] = useState(false)
  const [activeSessionId, setActiveSessionId] = useState<string | null>(null)

  const [mode, setMode] = useState<AgentMode>("standard")
  const [approvalMode, setApprovalMode] = useState<ApprovalMode>("safe")
  const [planMode, setPlanMode] = useState(false)
  const [busy, setBusy] = useState(false)
  const [compacting, setCompacting] = useState(false)
  const [compactElapsedSec, setCompactElapsedSec] = useState(0)

  useEffect(() => {
    if (!compacting) {
      setCompactElapsedSec(0)
      return
    }
    const started = Date.now()
    const timer = window.setInterval(() => {
      setCompactElapsedSec(Math.floor((Date.now() - started) / 1000))
    }, 1000)
    return () => window.clearInterval(timer)
  }, [compacting])
  const [expandedCompactIds, setExpandedCompactIds] = useState<Record<string, boolean>>({})
  const [queuedTrayExpanded, setQueuedTrayExpanded] = useState(true)
  const [openTurnUsageId, setOpenTurnUsageId] = useState<string | null>(null)
  const [turnFeedback, setTurnFeedback] = useState<Record<string, "up" | "down">>(() => {
    try {
      const raw = localStorage.getItem("ai4j-desktop-turn-feedback")
      if (!raw) return {}
      const parsed = JSON.parse(raw) as Record<string, unknown>
      const out: Record<string, "up" | "down"> = {}
      for (const [k, v] of Object.entries(parsed)) {
        if (v === "up" || v === "down") out[k] = v
      }
      return out
    } catch {
      return {}
    }
  })
  const turnStartStatsRef = useRef<{
    totalTokens: number
    inputTokens: number
    uncachedInputTokens: number
    cacheReadTokens: number
    outputTokens: number
    startedAtMs: number
  } | null>(null)
  const [model, setModel] = useState(() => {
    try {
      return localStorage.getItem("ai4j-studio-last-model") || "claude-sonnet-5-5"
    } catch {
      return "claude-sonnet-5-5"
    }
  })
  const [protocol, setProtocol] = useState("chat")
  const [reasoningEffort, setReasoningEffort] = useState<string | null>(() => {
    try {
      const saved = (localStorage.getItem("ai4j-studio-last-effort") || "").trim().toLowerCase()
      if (saved && saved !== "default" && saved !== "auto") return saved
    } catch {
      // ignore storage errors
    }
    return "medium"
  })
  const [desktopNotificationsEnabled, setDesktopNotificationsEnabled] = useState<boolean>(() => {
    try {
      return localStorage.getItem("ai4j-studio-desktop-notifications") !== "false"
    } catch {
      return true
    }
  })
  const desktopNotificationsRef = useRef(desktopNotificationsEnabled)
  desktopNotificationsRef.current = desktopNotificationsEnabled
  const [modelCatalog, setModelCatalog] = useState<ModelDescriptor[]>([])
  const [activeModelMeta, setActiveModelMeta] = useState<ModelDescriptor | null>(null)
  const [refreshingModelMeta, setRefreshingModelMeta] = useState(false)
  const [autoCompactEnabled, setAutoCompactEnabled] = useState<boolean | undefined>(undefined)
  const [autoCompactThresholdPercent, setAutoCompactThresholdPercent] = useState<number | undefined>(undefined)
  const [activeMinimapTurnId, setActiveMinimapTurnId] = useState<string | null>(null)
  const minimapRafRef = useRef<number | null>(null)
  const [teamCollaborationEnabled, setTeamCollaborationEnabled] = useState(false)
  const [teamBoard, setTeamBoard] = useState<TeamBoardSnapshot | null>(null)
  const [teamDisableConfirmOpen, setTeamDisableConfirmOpen] = useState(false)
  const [interruptedTurn, setInterruptedTurn] = useState<InterruptedTurnInfo | null>(null)
  const [canRedo, setCanRedo] = useState(false)
  const [redoing, setRedoing] = useState(false)
  const [rewindDialogTarget, setRewindDialogTarget] = useState<{
    turnId: string
    rawTurnId: string
    userText: string
  } | null>(null)
  const [rewindMode, setRewindMode] = useState<RewindMode>("both")
  const [rewinding, setRewinding] = useState(false)
  const [forkDialogTarget, setForkDialogTarget] = useState<{
    turnId: string
    rawTurnId: string
    userText: string
  } | null>(null)
  const [forkTitle, setForkTitle] = useState("")
  const [forkCreateWorktree, setForkCreateWorktree] = useState(false)
  const [forking, setForking] = useState(false)
  const [lightboxImage, setLightboxImage] = useState<{
    src: string
    name: string
    path?: string
    downloadUrl?: string
  } | null>(null)
  const [config, setConfig] = useState<ProviderConfigSnapshot | null>(null)
  const [settings, setSettings] = useState<SettingsSnapshot | null>(null)
  const [webConfig, setWebConfig] = useState<WebConfigSnapshot | null>(null)
  const [jobs, setJobs] = useState<JobsSnapshot>({ jobs: [], runningCount: 0, totalCount: 0 })
  const [deliverables, setDeliverables] = useState<DeliverableItem[]>([])
  const [selectedDeliverable, setSelectedDeliverable] = useState<DeliverableItem | null>(null)
  const [previewFile, setPreviewFile] = useState<FileReadResult | null>(null)
  const [openFileTabs, setOpenFileTabs] = useState<OpenFileTabItem[]>([])
  const [queuedPrompts, setQueuedPrompts] = useState<QueuedPromptItem[]>([])
  const [rightDockOpen, setRightDockOpen] = useState(false)
  const [rightDockTab, setRightDockTab] = useState<RightDockTab>("overview")
  const [viewportWidth, setViewportWidth] = useState(() =>
    typeof window === "undefined" ? 1440 : window.innerWidth,
  )
  const [isMobileViewport, setIsMobileViewport] = useState(() =>
    typeof window !== "undefined" && typeof window.matchMedia === "function"
      ? window.matchMedia("(max-width: 639px)").matches
      : false,
  )
  const [mobileDrawerOpen, setMobileDrawerOpen] = useState(false)
  const [hasPairedDeviceToken, setHasPairedDeviceToken] = useState(() =>
    client.hasPairedDeviceToken(),
  )
  const [pendingHighRiskApproval, setPendingHighRiskApproval] = useState<{
    approvalId: string
    decision: "allow" | "always"
  } | null>(null)
  const [registrySources, setRegistrySources] = useState<PluginRegistrySource[]>([])
  const [registryCatalog, setRegistryCatalog] = useState<PluginCatalogItem[]>([])
  const pairBootstrapDoneRef = useRef(false)

  useEffect(() => {
    if (typeof window === "undefined") return
    const onResize = () => setViewportWidth(window.innerWidth)
    window.addEventListener("resize", onResize)
    let mql: MediaQueryList | null = null
    const onMediaChange = (e: MediaQueryListEvent) => {
      setIsMobileViewport(e.matches)
      if (!e.matches) setMobileDrawerOpen(false)
    }
    if (typeof window.matchMedia === "function") {
      mql = window.matchMedia("(max-width: 639px)")
      setIsMobileViewport(mql.matches)
      mql.addEventListener("change", onMediaChange)
    }
    return () => {
      window.removeEventListener("resize", onResize)
      mql?.removeEventListener("change", onMediaChange)
    }
  }, [])
  const maxLeftSidebarWidth = Math.max(240, Math.min(420, viewportWidth - 460))
  const leftSidebarPane = useResizablePane(
    "ai4j:pane:left-sidebar",
    252,
    200,
    maxLeftSidebarWidth,
  )
  const maxRightDockWidth = isMobileViewport
    ? Math.max(300, viewportWidth)
    : Math.max(
        300,
        Math.min(820, viewportWidth - (sidebarOpen ? leftSidebarPane.size : 56) - 380),
      )
  const rightDockPane = useResizablePane(
    "ai4j:pane:right-dock",
    420,
    300,
    maxRightDockWidth,
  )
  const setRightDockWidth = rightDockPane.setSize
  const effectiveRightDockWidth = isMobileViewport
    ? Math.min(420, viewportWidth)
    : Math.min(rightDockPane.size, maxRightDockWidth)
  const [overviewPopoverOpen, setOverviewPopoverOpen] = useState(false)
  const [quotedSnippets, setQuotedSnippets] = useState<QuotedSnippet[]>([])
  const [sideQuestionQuote, setSideQuestionQuote] = useState<QuotedSnippet | null>(null)
  const [sideQuestionTurns, setSideQuestionTurns] = useState<SideQuestionTurn[]>([])
  const [sideQuestionFocusSignal, setSideQuestionFocusSignal] = useState(0)
  const [slotRevision, setSlotRevision] = useState(0)
  const lastEscAtRef = useRef<number>(0)

  const chatProcessMode: ChatProcessMode = useMemo(() => {
    const raw = settings?.values?.general?.chatProcessMode
    if (raw === "standard" || raw === "detailed" || raw === "expanded") return raw
    return "concise"
  }, [settings])

  const readingMaxWidthPx = useMemo(() => {
    const raw = Number(settings?.values?.general?.transcriptWidthPercent ?? 64)
    const pct = Number.isFinite(raw) ? Math.max(50, Math.min(90, raw)) : 64
    return Math.round(640 + ((pct - 50) / 40) * 380)
  }, [settings])

  const slotRegistryRef = useRef<UiSlotRegistry | null>(null)
  if (!slotRegistryRef.current) {
    slotRegistryRef.current = new UiSlotRegistry()
  }
  const slotRegistry = slotRegistryRef.current

  useEffect(() => {
    return slotRegistry.subscribe(() => setSlotRevision((v) => v + 1))
  }, [slotRegistry])

  const [turns, setTurns] = useState<ChatTurn[]>([])
  const DEFAULT_VISIBLE_TURNS = 12
  const [visibleTurnsWindow, setVisibleTurnsWindow] = useState(DEFAULT_VISIBLE_TURNS)
  const [loadingOlderHistory, setLoadingOlderHistory] = useState(false)
  const prevScrollHeightRef = useRef<number | null>(null)
  const loadingOlderTimerRef = useRef<number | null>(null)
  const [trajectory, setTrajectory] = useState<TrajectoryEntry[]>([])
  const [stats, setStats] = useState<SessionStats>(EMPTY_STATS)
  const [todos, setTodos] = useState<TodoItem[]>([])
  const [files, setFiles] = useState<ModifiedFileItem[]>([])
  const [mcpCount, setMcpCount] = useState(0)
  const [approvals, setApprovals] = useState<PendingApproval[]>([])
  const [questions, setQuestions] = useState<PendingQuestion[]>([])
  const [questionDraft, setQuestionDraft] = useState("")

  const [plugins, setPlugins] = useState<PluginItem[]>([])
  const [marketplace, setMarketplace] = useState<MarketplaceItem[]>([])
  const [pluginCommands, setPluginCommands] = useState<SlashCmdItem[]>([])
  const [skills, setSkills] = useState<SkillItem[]>([])
  const [pluginsDir, setPluginsDir] = useState("")
  const [mcpGateway, setMcpGateway] = useState<McpGatewaySnapshot | null>(null)
  const [harnessOverview, setHarnessOverview] = useState<HarnessOverview | null>(null)
  const [activeNodeId, setActiveNodeId] = useState<string>("local")
  const [activeGoal, setActiveGoal] = useState<ActiveGoal | null>(null)
  const [closeoutSettings, setCloseoutSettings] = useState<CloseoutSettings | null>(null)
  const [agentsSnapshot, setAgentsSnapshot] = useState<AgentsSnapshot | null>(null)
  const [agentDrawerOpen, setAgentDrawerOpen] = useState(false)
  const [agentDrawerTab, setAgentDrawerTab] = useState<AgentCategory>("worker")
  const [sessionsExpanded, setSessionsExpanded] = useState(false)
  const [goalEditing, setGoalEditing] = useState(false)
  const [goalDraft, setGoalDraft] = useState("")
  const [busyStartedAt, setBusyStartedAt] = useState<number | null>(null)
  const [busyElapsedSec, setBusyElapsedSec] = useState(0)

  const [input, setInput] = useState("")
  const [attachments, setAttachments] = useState<TypedBlock[]>([])
  const [pastedTexts, setPastedTexts] = useState<PastedTextChip[]>([])
  const [mentionedFiles, setMentionedFiles] = useState<string[]>([])
  const [selectedSkills, setSelectedSkills] = useState<SelectedSkillChip[]>([])
  const [textBeforeCaret, setTextBeforeCaret] = useState("")
  const [inlineTokens, setInlineTokens] = useState<InlineTokenData[]>([])
  const [isDragOverComposer, setIsDragOverComposer] = useState(false)
  const composerDragDepthRef = useRef(0)
  const [switchingWorkspacePath, setSwitchingWorkspacePath] = useState<string | null>(null)
  const [harnessLoading, setHarnessLoading] = useState(false)
  const [modeSwitching, setModeSwitching] = useState(false)
  const [effortMenuOpen, setEffortMenuOpen] = useState(false)
  const [filesDrawerOpen, setFilesDrawerOpen] = useState(false)
  const [atFiles, setAtFiles] = useState<Array<{ path: string; size: number }>>([])
  const [atLoading, setAtLoading] = useState(false)
  const [popupIndex, setPopupIndex] = useState(0)

  const unsubSseRef = useRef<(() => void) | null>(null)
  const optSeqRef = useRef(0)
  const modeSwitchSeqRef = useRef(0)
  const pendingOptRef = useRef<{ userId: string; assistantId: string } | null>(null)
  const chatBottomRef = useRef<HTMLDivElement | null>(null)
  const composerRef = useRef<InlineTokenComposerHandle | null>(null)
  const setComposerText = useCallback((nextText: string, caretPos: "start" | "end" = "end") => {
    setInput(nextText)
    setTextBeforeCaret(caretPos === "end" ? nextText : "")
    setInlineTokens([])
    if (composerRef.current) {
      composerRef.current.setPlainText(nextText, caretPos)
    } else {
      window.requestAnimationFrame(() => {
        composerRef.current?.setPlainText(nextText, caretPos)
      })
    }
  }, [])
  const clearComposer = useCallback(() => {
    setInput("")
    setTextBeforeCaret("")
    setInlineTokens([])
    setSelectedSkills([])
    setQuotedSnippets([])
    setMentionedFiles([])
    setPastedTexts([])
    composerRef.current?.clear()
  }, [])
  const fileInputRef = useRef<HTMLInputElement | null>(null)

  useEffect(() => {
    setVisibleTurnsWindow(DEFAULT_VISIBLE_TURNS)
    setLoadingOlderHistory(false)
    prevScrollHeightRef.current = null
    isNearBottomRef.current = true
    setShowScrollDown(false)
    if (loadingOlderTimerRef.current !== null) {
      window.clearTimeout(loadingOlderTimerRef.current)
      loadingOlderTimerRef.current = null
    }
  }, [activeSessionId])

  useLayoutEffect(() => {
    const prevHeight = prevScrollHeightRef.current
    const el = chatScrollRef.current
    if (prevHeight !== null && el) {
      const delta = el.scrollHeight - prevHeight
      if (delta > 0) {
        el.scrollTop += delta
      }
      prevScrollHeightRef.current = null
    }
  }, [visibleTurnsWindow])

  useEffect(() => {
    const root = document.documentElement
    if (theme === "dark") root.classList.add("dark")
    else root.classList.remove("dark")
    try {
      localStorage.setItem("ai4j-desktop-theme", theme)
    } catch {
      // ignore storage quota errors
    }
  }, [theme])

  const showToast = useCallback((msg: string) => {
    sonnerToast(msg, { duration: 2800 })
  }, [])
  const a2ui = useA2uiSurfaces({ transport: client, onToast: showToast, onFollowupMessage: setComposerText })
  useEffect(() => { a2ui.resetSurfaces(); void a2ui.hydrateSurfaces() }, [activeWorkspacePath, activeSessionId, a2ui.hydrateSurfaces, a2ui.resetSurfaces])

  const sendDesktopNotification = useCallback((title: string, body: string) => {
    if (!desktopNotificationsRef.current) return
    if (typeof window === "undefined" || typeof document === "undefined") return
    if (!document.hidden || !("Notification" in window)) return
    if (Notification.permission !== "granted") return
    try {
      const notif = new Notification(title, {
        body: body.slice(0, 180),
        icon: "/logo.svg",
      })
      notif.onclick = () => {
        window.focus()
        notif.close()
      }
    } catch {
      // ignore environments where Notification constructor is restricted
    }
  }, [])

  const maybeRequestNotificationPermission = useCallback(() => {
    if (!desktopNotificationsRef.current) return
    if (typeof window === "undefined" || !("Notification" in window)) return
    if (Notification.permission !== "default") return
    try {
      if (localStorage.getItem("ai4j-studio-notif-asked") === "1") return
      localStorage.setItem("ai4j-studio-notif-asked", "1")
      void Notification.requestPermission().catch(() => {})
    } catch {
      // ignore storage/permission errors
    }
  }, [])

  const handleToggleDesktopNotifications = useCallback(
    (next: boolean) => {
      setDesktopNotificationsEnabled(next)
      try {
        localStorage.setItem("ai4j-studio-desktop-notifications", next ? "true" : "false")
      } catch {
        // ignore storage errors
      }
      if (next && typeof window !== "undefined" && "Notification" in window) {
        if (Notification.permission === "default") {
          void Notification.requestPermission()
            .then((perm) => {
              if (perm === "granted") {
                showToast("已开启桌面系统通知")
              } else if (perm === "denied") {
                showToast("系统通知权限被拒绝，请在浏览器或系统设置中允许")
              }
            })
            .catch(() => {})
        } else if (Notification.permission === "denied") {
          showToast("系统通知权限被禁用，请在浏览器或系统设置中开启")
        }
      }
    },
    [showToast],
  )

  const handleOpenInApp = useCallback(
    async (filePath: string, app: ExternalAppTarget, line?: number) => {
      const appLabels: Record<ExternalAppTarget, string> = {
        idea: "IntelliJ IDEA",
        vscode: "VS Code",
        cursor: "Cursor",
        explorer: "系统文件夹",
      }
      if (!connected) {
        showToast("当前未连接 Daemon，无法调用外部应用打开")
        return
      }
      const res = await client.openInApp(filePath, app, line)
      if (res.opened) {
        showToast(`已在 ${appLabels[app]} 中打开 ${filePath}`)
      } else {
        showToast(res.error || `无法在 ${appLabels[app]} 中打开 ${filePath}`)
      }
    },
    [client, connected, showToast],
  )

  const skillsByName = useMemo(() => {
    const map = new Map<string, SkillItem>()
    for (const s of skills) {
      if (s.name) map.set(s.name.toLowerCase(), s)
    }
    return map
  }, [skills])

  const handleNewSessionRef = useRef<() => void>(() => {})

  useEffect(() => {
    const onKeyDown = (e: KeyboardEvent) => {
      const mod = e.metaKey || e.ctrlKey
      const keyLower = e.key.toLowerCase()

      if (mod && !e.altKey && keyLower === "k") {
        e.preventDefault()
        setShortcutsModalOpen(false)
        setCommandPaletteOpen((v) => !v)
        return
      }

      if (mod && !e.altKey && e.key === ",") {
        e.preventDefault()
        setCommandPaletteOpen(false)
        setShortcutsModalOpen(false)
        setNavPage("settings")
        return
      }

      if (mod && !e.altKey && e.key === "/") {
        e.preventDefault()
        setCommandPaletteOpen(false)
        setShortcutsModalOpen((v) => !v)
        return
      }

      if (mod && e.shiftKey && !e.altKey && keyLower === "n") {
        e.preventDefault()
        setCommandPaletteOpen(false)
        setShortcutsModalOpen(false)
        handleNewSessionRef.current()
        return
      }

      if (mod && !e.shiftKey && !e.altKey && keyLower === "b") {
        e.preventDefault()
        setRightDockOpen((prev) => {
          const next = !prev
          if (next) setNavPage("workbench")
          return next
        })
        return
      }

      if (mod && !e.shiftKey && !e.altKey && keyLower === "l") {
        const selected = extractSelectedTextInContainer(chatScrollRef.current)
        if (selected) {
          e.preventDefault()
          try {
            window.getSelection()?.removeAllRanges()
          } catch {
            // ignore
          }
          composerRef.current?.insertQuoteToken({
            id: `q-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`,
            text: selected,
          })
          window.requestAnimationFrame(() => composerRef.current?.focus())
          return
        }
      }

      if (mod && !e.shiftKey && !e.altKey && keyLower === "e") {
        e.preventDefault()
        const selected = extractSelectedTextInContainer(chatScrollRef.current)
        if (selected) {
          try {
            window.getSelection()?.removeAllRanges()
          } catch {
            // ignore
          }
          setSideQuestionQuote({
            id: `sq-q-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`,
            text: selected,
          })
        }
        setNavPage("workbench")
        setRightDockOpen(true)
        setRightDockTab("side-question")
        setSideQuestionFocusSignal((n) => n + 1)
        return
      }

      if (
        e.key === "?" &&
        !mod &&
        !e.altKey &&
        !commandPaletteOpen &&
        !createWorkspaceOpen &&
        !teamDisableConfirmOpen &&
        !rewindDialogTarget &&
        !forkDialogTarget &&
        !lightboxImage
      ) {
        const target = e.target as HTMLElement | null
        const inEditable =
          target &&
          (target.tagName === "INPUT" ||
            target.tagName === "TEXTAREA" ||
            target.tagName === "SELECT" ||
            target.isContentEditable)
        if (!inEditable) {
          e.preventDefault()
          setShortcutsModalOpen((v) => !v)
          return
        }
      }

      if (e.key === "Escape") {
        if (commandPaletteOpen) {
          e.preventDefault()
          setCommandPaletteOpen(false)
          return
        }
        if (shortcutsModalOpen) {
          e.preventDefault()
          setShortcutsModalOpen(false)
          return
        }
        if (!busy) return
        const now = Date.now()
        if (now - lastEscAtRef.current < 1200) {
          lastEscAtRef.current = 0
          void client.abort()
          showToast("已中止当前生成 (Esc Esc)")
        } else {
          lastEscAtRef.current = now
          showToast("再按一次 Esc 停止生成")
        }
      }
    }
    window.addEventListener("keydown", onKeyDown)
    return () => window.removeEventListener("keydown", onKeyDown)
  }, [busy, client, commandPaletteOpen, createWorkspaceOpen, forkDialogTarget, lightboxImage, rewindDialogTarget, shortcutsModalOpen, showToast, teamDisableConfirmOpen])

  const applyPlugins = useCallback(
    (payload: PluginsPayload) => {
      if (Array.isArray(payload.plugins)) setPlugins(payload.plugins)
      if (Array.isArray(payload.marketplace)) setMarketplace(payload.marketplace)
      if (Array.isArray(payload.commands)) {
        setPluginCommands(
          payload.commands.map((c) => ({
            cmd: c.command.startsWith("/") ? c.command : `/${c.command}`,
            desc: `${c.description || "插件指令"} (${c.pluginId})`,
            source: "plugin",
          })),
        )
      }
      if (payload.pluginsDir) setPluginsDir(payload.pluginsDir)
      if (Array.isArray(payload.guiBundles)) {
        void slotRegistry.syncPluginBundles(payload.guiBundles, (u) => client.resolvePluginAssetUrl(u))
      }
    },
    [client, slotRegistry],
  )

  const handleDisablePlugin = useCallback(
    (pluginId: string) => {
      slotRegistry.disposeOwner(`plugin:${pluginId}`)
      if (!connected) {
        showToast(`已停用插件插槽 ${pluginId}`)
        return
      }
      void client
        .togglePlugin(pluginId, false)
        .then((payload) => {
          applyPlugins(payload)
          showToast(`已停用插件 ${pluginId}`)
        })
        .catch(() => {
          showToast(`已隔离插件插槽 ${pluginId}`)
        })
    },
    [applyPlugins, client, connected, showToast, slotRegistry],
  )

  const applySnapshot = useCallback((snap: SessionSnapshot, options?: { syncBusy?: boolean }) => {
    if (snap.workspace) setActiveWorkspacePath(snap.workspace)
    if (snap.workspaceName) setWorkspaceName(snap.workspaceName)
    if (snap.sessionId !== undefined) setActiveSessionId(snap.sessionId || null)
    if (snap.mode) setMode(snap.mode === "build" ? "standard" : snap.mode)
    if (snap.approvalMode) {
      const raw = String(snap.approvalMode).toLowerCase()
      if (raw === "manual" || raw === "read_only" || raw === "readonly") {
        setApprovalMode("manual")
      } else if (raw === "auto" || raw === "full" || raw === "full_access") {
        setApprovalMode("auto")
      } else {
        setApprovalMode("safe")
      }
    }
    if (snap.planMode !== undefined) setPlanMode(Boolean(snap.planMode))
    if (snap.teamCollaborationEnabled !== undefined) {
      setTeamCollaborationEnabled(Boolean(snap.teamCollaborationEnabled))
    }
    if (snap.teamBoard) {
      setTeamBoard(snap.teamBoard)
      setTeamCollaborationEnabled(Boolean(snap.teamBoard.enabled))
    }
    if (options?.syncBusy !== false) {
      setBusy(Boolean(snap.busy))
    }
    if (snap.model) {
      setModel(snap.model)
      try {
        localStorage.setItem("ai4j-studio-last-model", snap.model)
      } catch {
        // ignore storage errors
      }
    }
    if (snap.protocol) setProtocol(snap.protocol)
    setActiveModelMeta(getActiveModelMeta(snap))
    if (snap.autoCompactEnabled !== undefined) {
      setAutoCompactEnabled(Boolean(snap.autoCompactEnabled))
    }
    if (snap.autoCompactThresholdPercent !== undefined) {
      setAutoCompactThresholdPercent(snap.autoCompactThresholdPercent)
    }
    const rawEffort = (snap.reasoningEffort || "").trim().toLowerCase()
    if (rawEffort && rawEffort !== "default" && rawEffort !== "auto") {
      setReasoningEffort(rawEffort)
      try {
        localStorage.setItem("ai4j-studio-last-effort", rawEffort)
      } catch {
        // ignore storage errors
      }
    } else {
      setReasoningEffort((prev) => {
        const cleanPrev = (prev || "").trim().toLowerCase()
        return cleanPrev && cleanPrev !== "default" && cleanPrev !== "auto" ? cleanPrev : "medium"
      })
    }
    if (Array.isArray(snap.todos)) setTodos(snap.todos)
    if (Array.isArray(snap.modifiedFiles)) setFiles(snap.modifiedFiles)
    if (Array.isArray(snap.mcpServers)) {
      setMcpCount(snap.mcpServers.filter((m) => m.connected).length)
    }
    if (Array.isArray(snap.pendingApprovals)) setApprovals(snap.pendingApprovals)
    if (Array.isArray(snap.pendingQuestions)) setQuestions(snap.pendingQuestions)
    if (snap.stats) {
      setStats(snap.stats)
    } else if (snap.contextLimit > 0 || snap.contextTokens > 0) {
      setStats((prev) => ({
        ...prev,
        contextTokens: snap.contextTokens ?? prev.contextTokens,
        contextLimit: snap.contextLimit || prev.contextLimit,
      }))
    }
    if (snap.activeGoal !== undefined) setActiveGoal(snap.activeGoal ?? null)
    if (snap.closeoutSettings) setCloseoutSettings(snap.closeoutSettings)
    if (snap.agents) setAgentsSnapshot(snap.agents)
    if (snap.jobs) setJobs(snap.jobs)
    if (Array.isArray(snap.deliverables)) setDeliverables(snap.deliverables)
    if (Array.isArray(snap.queuedPrompts)) setQueuedPrompts(snap.queuedPrompts)
    if (snap.webConfig) setWebConfig(snap.webConfig)
    if (snap.interruptedTurn !== undefined) {
      setInterruptedTurn(snap.interruptedTurn ?? null)
    }
    if (snap.canRedo !== undefined) {
      setCanRedo(Boolean(snap.canRedo))
    }
  }, [])

  const upsertTrajectoryEntry = useCallback((entry: TrajectoryEntry) => {
    setTrajectory((prev) => {
      const idx = prev.findIndex((e) => e.id === entry.id)
      if (idx >= 0) {
        const copy = [...prev]
        copy[idx] = entry
        return copy
      }
      return [...prev, entry]
    })
  }, [])

  const handleSseEvent = useCallback(
    (event: string, data: Record<string, unknown>) => {
      if (a2ui.handleA2uiSseEvent(event, data)) return
      switch (event) {
        case "session.status":
        case "session.updated":
          liveStatusSeqRef.current += 1
          applySnapshot(data as unknown as SessionSnapshot)
          break
        case "session.compacting":
          setCompacting(data.compacting !== undefined ? Boolean(data.compacting) : true)
          break
        case "session.compacted": {
          setCompacting(false)
          if (data.session && typeof data.session === "object") {
            liveStatusSeqRef.current += 1
            applySnapshot(data.session as SessionSnapshot)
          }
          const cpInfo = extractCompactInfoFromRecord(data)
          const cpTurn = buildCompactTurn(cpInfo, hhmm())
          setTurns((prev) => appendCompactTurnIfMissing(prev, cpTurn))
          const epoch = connectEpochRef.current
          const dataEpoch = sessionDataEpochRef.current
          void refreshPostCompactTelemetry(client, {
            isStale: () => connectEpochRef.current !== epoch || sessionDataEpochRef.current !== dataEpoch,
            setTrajectory,
            setStats,
          })
          break
        }
        case "trajectory.entry": {
          const entryObj = (data.entry ?? (data.id ? data : null)) as TrajectoryEntry | null
          if (entryObj) {
            upsertTrajectoryEntry(entryObj)
            if (entryObj.kind === "compact") {
              const cpInfo = extractCompactInfoFromEntry(entryObj)
              const stamp = entryObj.timestampMs
                ? new Date(entryObj.timestampMs).toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" })
                : hhmm()
              setTurns((prev) => appendCompactTurnIfMissing(prev, buildCompactTurn(cpInfo, stamp)))
            }
            const ctxBlock = extractContextBlockFromEntry(entryObj)
            if (ctxBlock) {
              setTurns((prev) => {
                const targetAssistantId = entryObj.turnId ? `${entryObj.turnId}-a` : ""
                let targetIdx = targetAssistantId
                  ? prev.findIndex((t) => t.id === targetAssistantId)
                  : -1
                if (targetIdx < 0 && prev.length > 0 && prev[prev.length - 1].role === "assistant") {
                  targetIdx = prev.length - 1
                }
                if (targetIdx >= 0) {
                  const target = prev[targetIdx]
                  const nextTimeline = appendTimelineContext(target.timeline, ctxBlock, target.id)
                  if (nextTimeline === target.timeline) return prev
                  const next = [...prev]
                  next[targetIdx] = { ...target, timeline: nextTimeline }
                  return next
                }
                for (let i = prev.length - 1; i >= 0; i--) {
                  if (prev[i].role === "user") {
                    const existing = prev[i].contexts || []
                    if (existing.some((c) => c.source === ctxBlock.source && c.body === ctxBlock.body)) {
                      return prev
                    }
                    const next = [...prev]
                    next[i] = { ...prev[i], contexts: [...existing, ctxBlock] }
                    return next
                  }
                }
                return prev
              })
            }
          }
          if (data.stats) setStats(data.stats as SessionStats)
          break
        }
        case "plugins.updated":
          applyPlugins(data as unknown as PluginsPayload)
          void client.getSkills().then(setSkills).catch(() => {})
          break
        case "mcp.updated":
          setMcpGateway(data as unknown as McpGatewaySnapshot)
          break
        case "turn.started": {
          const turnId = String(data.turnId || "")
          const text = String(data.input || "")
          liveStatusSeqRef.current += 1
          setBusy(true)
          setCanRedo(false)
          setInterruptedTurn(null)
          setStats((cur) => {
            turnStartStatsRef.current = {
              totalTokens: cur.totalTokens || 0,
              inputTokens: cur.inputTokens || 0,
              uncachedInputTokens:
                cur.uncachedInputTokens ??
                Math.max(0, (cur.inputTokens || 0) - (cur.cacheReadTokens || 0)),
              cacheReadTokens: cur.cacheReadTokens || 0,
              outputTokens: cur.outputTokens || 0,
              startedAtMs: Date.now(),
            }
            return cur
          })
          const pending = pendingOptRef.current
          if (pending) {
            pendingOptRef.current = null
            setTurns((prev) =>
              prev.map((t) =>
                t.id === pending.userId
                  ? { ...t, id: `${turnId}-u`, text }
                  : t.id === pending.assistantId
                    ? { ...t, id: `${turnId}-a`, timeline: t.timeline || [] }
                    : t,
              ),
            )
          } else {
            const stamp = hhmm()
            setTurns((prev) => [
              ...prev,
              { id: `${turnId}-u`, role: "user", text, timestamp: stamp },
              {
                id: `${turnId}-a`,
                role: "assistant",
                text: "",
                thinking: "",
                tools: [],
                timeline: [],
                streaming: true,
                timestamp: stamp,
              },
            ])
          }
          break
        }
        case "assistant.delta": {
          const id = `${String(data.turnId || "")}-a`
          const delta = String(data.delta ?? data.text ?? "")
          if (!delta) break
          setTurnRetry(null)
          setTurns((prev) =>
            prev.map((t) => {
              if (t.id !== id) return t
              const nextTimeline = appendTimelineDelta(t.timeline, "text", delta, t.id)
              return {
                ...t,
                timeline: nextTimeline,
                text: deriveTurnTextFromTimeline(nextTimeline),
              }
            }),
          )
          break
        }
        case "thinking.delta":
        case "reasoning.delta": {
          const id = `${String(data.turnId || "")}-a`
          const delta = String(data.delta ?? data.text ?? "")
          if (!delta) break
          setTurnRetry(null)
          setTurns((prev) =>
            prev.map((t) => {
              if (t.id !== id) return t
              const nextTimeline = appendTimelineDelta(t.timeline, "thinking", delta, t.id)
              return {
                ...t,
                timeline: nextTimeline,
                thinking: (t.thinking || "") + delta,
              }
            }),
          )
          break
        }
        case "turn.retry": {
          const turnId = String(data.turnId || "")
          const id = turnId ? `${turnId}-a` : ""
          const attempt = Number(data.attempt || 1)
          const maxRetries = Number(data.maxRetries || 4)
          const delayMs = Number(data.delayMs || 0)
          const resetPartial = Boolean(data.resetPartial)
          const reason = String(data.reason || "瞬时网络/限流波动")
          setTurnRetry({ turnId, attempt, maxRetries, delayMs, reason, resetPartial })
          if (resetPartial && id) {
            setTurns((prev) =>
              prev.map((t) => {
                if (t.id !== id) return t
                const tl = t.timeline ? [...t.timeline] : []
                // Trim only trailing partial thinking/text of the failed step so completed tool steps remain intact
                while (tl.length > 0 && (tl[tl.length - 1].kind === "text" || tl[tl.length - 1].kind === "thinking")) {
                  tl.pop()
                }
                return {
                  ...t,
                  timeline: tl,
                  text: deriveTurnTextFromTimeline(tl),
                  thinking: tl
                    .filter((item): item is Extract<ChatTimelineItem, { kind: "thinking" }> => item.kind === "thinking")
                    .map((item) => item.text)
                    .join("\n\n"),
                }
              }),
            )
          }
          break
        }
        case "tool.started": {
          setTurnRetry(null)
          const id = `${String(data.turnId || "")}-a`
          const callId = String(data.callId || `tool-${Date.now()}`)
          const verb = String(data.verb || data.tool || data.toolName || "tool")
          const target = data.target ? String(data.target) : ""
          const args = data.arguments ?? data.detail
          setTurns((prev) =>
            prev.map((t) => {
              if (t.id !== id) return t
              const list = t.tools || []
              if (list.some((x) => x.id === callId)) return t
              const nextTool: ChatToolCall = {
                id: callId,
                verb,
                target,
                status: "running",
                summary: data.summary ? String(data.summary) : "执行中",
                durationMs: 0,
                arguments: args ? String(args) : undefined,
              }
              return {
                ...t,
                tools: [...list, nextTool],
                timeline: upsertTimelineTool(t.timeline, nextTool),
              }
            }),
          )
          break
        }
        case "tool.updated":
        case "tool.phase": {
          const id = `${String(data.turnId || "")}-a`
          const callId = String(data.callId || "")
          const summary = String(data.summary ?? data.phase ?? "")
          const rawStatus = data.status ? String(data.status) : null
          setTurns((prev) =>
            prev.map((t) => {
              if (t.id !== id) return t
              let updatedTool: ChatToolCall | null = null
              const nextTools = (t.tools || []).map((x) => {
                if (x.id !== callId) return x
                updatedTool = {
                  ...x,
                  summary: summary || x.summary,
                  status:
                    rawStatus === "awaiting_approval"
                      ? "awaiting_approval"
                      : rawStatus === "error"
                        ? "error"
                        : rawStatus === "running"
                          ? "running"
                          : x.status,
                }
                return updatedTool
              })
              return {
                ...t,
                tools: nextTools,
                timeline: updatedTool ? upsertTimelineTool(t.timeline, updatedTool) : t.timeline,
              }
            }),
          )
          break
        }
        case "tool.finished": {
          const id = `${String(data.turnId || "")}-a`
          const callId = String(data.callId || "")
          const failed =
            data.failed === true || data.ok === false
          const rawOut = data.rawOutput ?? data.outputPreview
          const diffObj = data.diff as { file: string; filetype: string; patch: string } | undefined
          setTurns((prev) =>
            prev.map((t) => {
              if (t.id !== id) return t
              let updatedTool: ChatToolCall | null = null
              const nextTools = (t.tools || []).map((x) => {
                if (x.id !== callId) return x
                updatedTool = {
                  ...x,
                  status: failed ? "error" : "success",
                  durationMs:
                    typeof data.durationMs === "number" ? data.durationMs : x.durationMs,
                  summary: data.summary
                    ? String(data.summary)
                    : data.error
                      ? String(data.error)
                      : failed
                        ? "执行失败"
                        : "已完成",
                  rawOutput: rawOut ? String(rawOut) : x.rawOutput,
                  diff: diffObj ?? x.diff,
                }
                return updatedTool
              })
              return {
                ...t,
                tools: nextTools,
                timeline: updatedTool ? upsertTimelineTool(t.timeline, updatedTool) : t.timeline,
              }
            }),
          )
          break
        }
        case "turn.completed": {
          const id = `${String(data.turnId || "")}-a`
          const finalOutput = typeof data.output === "string" ? data.output : ""
          const rawUsage =
            data.usage && typeof data.usage === "object"
              ? (data.usage as Record<string, unknown>)
              : null
          const usageTotal =
            Number(rawUsage?.totalTokens ?? rawUsage?.total_tokens ?? data.totalTokens ?? 0) || 0
          const usageInput =
            Number(rawUsage?.inputTokens ?? rawUsage?.prompt_tokens ?? data.inputTokens ?? 0) || 0
          const usageCacheRead =
            Number(rawUsage?.cacheReadTokens ?? rawUsage?.cached_tokens ?? data.cacheReadTokens ?? 0) || 0
          const usageUncached =
            Number(
              rawUsage?.uncachedInputTokens ??
                data.uncachedInputTokens ??
                Math.max(0, usageInput - usageCacheRead),
            ) || 0
          const usageOutput =
            Number(rawUsage?.outputTokens ?? rawUsage?.completion_tokens ?? data.outputTokens ?? 0) || 0
          const usageDuration =
            Number(data.durationMs ?? 0) ||
            (turnStartStatsRef.current ? Math.max(0, Date.now() - turnStartStatsRef.current.startedAtMs) : 0)
          const usageModel = typeof data.model === "string" && data.model ? data.model : model
          const usageProvider =
            typeof data.provider === "string" && data.provider
              ? data.provider
              : config?.activeProfile || config?.provider || undefined
          const directTurnUsage =
            usageTotal > 0 || usageInput > 0 || usageOutput > 0
              ? {
                  totalTokens: usageTotal || usageInput + usageOutput,
                  inputTokens: usageInput || undefined,
                  uncachedInputTokens: usageUncached || undefined,
                  cacheReadTokens: usageCacheRead || undefined,
                  outputTokens: usageOutput || undefined,
                  model: usageModel,
                  provider: usageProvider,
                  durationMs: usageDuration || undefined,
                }
              : undefined
          const startSnap = turnStartStatsRef.current
          turnStartStatsRef.current = null

          liveStatusSeqRef.current += 1
          setBusy(false)
          setTurnRetry(null)
          sendDesktopNotification(
            "AI4J Studio · 回复已完成",
            finalOutput ? stripMarkdownPreview(finalOutput).slice(0, 120) : `${workspaceName} 回合执行完成`,
          )
          setTurns((prev) =>
            prev.map((t) => {
              if (t.id !== id) return t
              const hasText = Boolean(t.text.trim())
              const nextTimeline =
                !hasText && finalOutput
                  ? appendTimelineDelta(t.timeline, "text", finalOutput, t.id)
                  : t.timeline
              return {
                ...t,
                streaming: false,
                timeline: nextTimeline,
                text: hasText ? t.text : finalOutput,
                turnUsage: directTurnUsage ?? t.turnUsage,
              }
            }),
          )
          // Refresh telemetry & trajectory without overwriting live busy state managed by SSE
          const epoch = connectEpochRef.current
          const dataEpoch = sessionDataEpochRef.current
          void refreshPostTurnTelemetry(client, {
            isStale: () => connectEpochRef.current !== epoch || sessionDataEpochRef.current !== dataEpoch,
            assistantTurnId: id,
            hasDirectTurnUsage: Boolean(directTurnUsage),
            startSnap,
            usageModel,
            usageProvider,
            usageDuration,
            setTrajectory,
            setStats,
            setTurns,
          })
          break
        }
        case "error":
        case "turn.failed": {
          const turnId = data.turnId ? String(data.turnId) : ""
          const id = turnId ? `${turnId}-a` : ""
          const msg = String(data.message || "执行失败")
          pendingOptRef.current = null
          liveStatusSeqRef.current += 1
          setBusy(false)
          setTurnRetry(null)
          setTurns((prev) =>
            prev.map((t) =>
              (id && t.id === id) || (!id && t.streaming)
                ? { ...t, streaming: false, error: msg, text: t.text || `错误：${msg}` }
                : t,
            ),
          )
          showToast(`执行失败：${msg}`)
          sendDesktopNotification("AI4J Studio · 执行出错", msg)
          break
        }
        case "approval.requested": {
          const item = data as unknown as PendingApproval
          setApprovals((prev) =>
            prev.some((a) => a.approvalId === item.approvalId) ? prev : [...prev, item],
          )
          sendDesktopNotification(
            `AI4J Studio · 需要权限确认 (${item.tool})`,
            item.command || `工具 ${item.tool} 正在等待您的审批`,
          )
          break
        }
        case "approval.resolved": {
          const aid = String(data.approvalId || "")
          setApprovals((prev) => prev.filter((a) => a.approvalId !== aid))
          break
        }
        case "question.requested": {
          const item = data as unknown as PendingQuestion
          setQuestions((prev) =>
            prev.some((q) => q.questionId === item.questionId) ? prev : [...prev, item],
          )
          sendDesktopNotification("AI4J Studio · 等待您的回答", item.question || "助手发起了澄清提问")
          break
        }
        case "question.resolved": {
          const qid = String(data.questionId || "")
          setQuestions((prev) => prev.filter((q) => q.questionId !== qid))
          break
        }
        case "harness.updated": {
          const ov = data as unknown as HarnessOverview
          setHarnessOverview(ov)
          if (ov.activeGoal !== undefined) setActiveGoal(ov.activeGoal ?? null)
          if (ov.closeoutSettings) setCloseoutSettings(ov.closeoutSettings)
          if (ov.agents) setAgentsSnapshot(ov.agents)
          break
        }
        case "agents.updated": {
          setAgentsSnapshot(data as unknown as AgentsSnapshot)
          break
        }
        case "team.board.updated": {
          const board = data as unknown as TeamBoardSnapshot
          setTeamBoard(board)
          setTeamCollaborationEnabled(Boolean(board.enabled))
          break
        }
        case "sessions.updated": {
          if (Array.isArray(data.sessions)) {
            setSessions(data.sessions as SessionListItem[])
          }
          break
        }
        case "jobs.updated": {
          setJobs(data as unknown as JobsSnapshot)
          break
        }
        case "settings.updated": {
          const nextSettings = data as unknown as SettingsSnapshot
          setSettings(nextSettings)
          const t = nextSettings?.values?.general?.theme
          if (t === "dark" || t === "light") setTheme(t)
          break
        }
        case "deliverable.presented": {
          const item = data as unknown as DeliverableItem
          setDeliverables((prev) => [item, ...prev.filter((d) => d.id !== item.id)])
          setSelectedDeliverable(item)
          setRightDockTab("deliverables")
          setRightDockOpen(true)
          showToast(item.kind === "plan" ? `计划已就绪：${item.title}` : `交付物已就绪：${item.title}`)
          break
        }
        case "turn.media": {
          const turnId = String(data.turnId || "")
          const targetId = turnId ? `${turnId}-a` : ""
          const mediaItem: TurnMediaItem = {
            id: String(data.id || `img-${Date.now()}`),
            kind: String(data.kind || "image"),
            name: String(data.name || "image"),
            path: data.path ? String(data.path) : undefined,
            mimeType: data.mimeType ? String(data.mimeType) : undefined,
            sizeBytes: typeof data.sizeBytes === "number" ? data.sizeBytes : undefined,
            dataUrl: data.dataUrl ? String(data.dataUrl) : undefined,
          }
          setTurns((prev) => {
            const idx = targetId
              ? prev.findIndex((t) => t.id === targetId)
              : [...prev].reverse().findIndex((t) => t.role === "assistant")
            const realIdx = targetId ? idx : idx >= 0 ? prev.length - 1 - idx : -1
            if (realIdx < 0) return prev
            return prev.map((t, i) => {
              if (i !== realIdx) return t
              const existing = t.media || []
              if (
                existing.some(
                  (m) =>
                    m.id === mediaItem.id ||
                    (mediaItem.path && m.path === mediaItem.path),
                )
              ) {
                return t
              }
              return {
                ...t,
                media: [...existing, mediaItem],
                timeline: appendTimelineMedia(t.timeline, mediaItem),
              }
            })
          })
          break
        }
        case "session.steered": {
          const steerText = String(data.input ?? data.text ?? "").trim()
          if (steerText) {
            const stamp = hhmm()
            setTurns((prev) => {
              let targetIdx = -1
              for (let i = prev.length - 1; i >= 0; i--) {
                if (prev[i].role === "assistant" && prev[i].streaming) {
                  targetIdx = i
                  break
                }
              }
              if (targetIdx < 0) {
                for (let i = prev.length - 1; i >= 0; i--) {
                  if (prev[i].role === "assistant") {
                    targetIdx = i
                    break
                  }
                }
              }
              if (targetIdx < 0) return prev
              const target = prev[targetIdx]
              const nextTimeline = appendTimelineSteer(target.timeline, steerText, target.id, stamp)
              if (nextTimeline === target.timeline) return prev
              const next = [...prev]
              next[targetIdx] = { ...target, timeline: nextTimeline }
              return next
            })
          }
          showToast("已注入中途插话")
          break
        }
      }
    },
    [
      applyPlugins,
      applySnapshot,
      client,
      config?.activeProfile,
      config?.provider,
      a2ui.handleA2uiSseEvent,
      model,
      sendDesktopNotification,
      showToast,
      upsertTrajectoryEntry,
      workspaceName,
    ],
  )

  const connectDaemon = useCallback(async () => {
    const epoch = ++connectEpochRef.current
    if (bootReconnectTimerRef.current !== null) {
      window.clearTimeout(bootReconnectTimerRef.current)
      bootReconnectTimerRef.current = null
    }
    unsubSseRef.current?.()
    unsubSseRef.current = null
    setConnectError(null)
    try {
      // Mobile QR pairing bootstrap: automatically redeem ?pair=<token> before initialize()
      if (!pairBootstrapDoneRef.current && typeof window !== "undefined") {
        pairBootstrapDoneRef.current = true
        const url = new URL(window.location.href)
        const pairToken = (url.searchParams.get("pair") || "").trim()
        if (pairToken) {
          url.searchParams.delete("pair")
          const cleanUrl = `${url.pathname}${url.search}${url.hash}`
          window.history.replaceState(window.history.state, document.title, cleanUrl)
          try {
            const redeemed = await client.redeemRemotePairing({
              pairingToken: pairToken,
              deviceName: detectClientDeviceName(),
              userAgent: typeof navigator !== "undefined" ? navigator.userAgent : undefined,
            })
            if (redeemed?.deviceToken) {
              client.setDeviceToken(redeemed.deviceToken)
              setHasPairedDeviceToken(true)
              showToast(
                t("mobile.pairingSuccess", {
                  device: redeemed.deviceName || detectClientDeviceName(),
                }),
              )
            }
          } catch (pairErr) {
            showToast(
              t("mobile.pairingFailed", {
                message: pairErr instanceof Error ? pairErr.message : String(pairErr),
              }),
            )
          }
        }
      }

      await client.ensureTauriDaemonReady()

      const [init, sessList] = await Promise.all([
        client.initialize(),
        client.listSessions().catch(() => []),
      ])
      if (connectEpochRef.current !== epoch) return
      bootReconnectAttemptRef.current = 0
      setConnected(true)
      setDaemonReconnect(null)
      setConfig(init.config)
      applySnapshot(init.session)
      if (init.interruptedTurn !== undefined) {
        setInterruptedTurn(init.interruptedTurn ?? null)
      }
      setSessions(sessList)
      setSessionsLoading(false)

      // Proactively sync gateway model metadata & per-model reasoning levels in the background
      if (init.config?.baseUrl && init.config.baseUrl.trim()) {
        const targetModelId = init.session?.model || init.config?.model
        void client
          .fetchModels({
            provider: init.config.provider,
            baseUrl: init.config.baseUrl.trim(),
          })
          .then((res) => {
            if (connectEpochRef.current !== epoch) return
            if (Array.isArray(res.items) && res.items.length > 0) {
              setModelCatalog(res.items)
              const matched = findModelDescriptor(res.items, targetModelId)
              if (matched) {
                setActiveModelMeta(matched)
                if (matched.contextWindow && matched.contextWindow > 0) {
                  setStats((prev) => ({
                    ...prev,
                    contextLimit: matched.contextWindow!,
                  }))
                }
              }
            }
          })
          .catch(() => {
            // Silent background metadata sync
          })
      }

      // Fast first-screen core hydration: unblock full-screen splash immediately once
      // workspace list, current trajectory, and settings are loaded (~100-200ms).
      const [wsList, trajPayload, settingsPayload] = await Promise.all([
        client.listWorkspaces().catch(() => []),
        client.getTrajectory().catch(() => null),
        client.getSettings().catch(() => null),
      ])
      if (connectEpochRef.current !== epoch) return
      setWorkspaces(wsList)
      if (settingsPayload) {
        setSettings(settingsPayload)
        if (settingsPayload.values?.general?.autoOpenRightbar) {
          setRightDockOpen(true)
        }
      }
      if (trajPayload) {
        const entries = trajPayload.entries || []
        setTrajectory(entries)
        if (trajPayload.stats) setStats(trajPayload.stats)
        const hydrated = hydrateTurnsFromTrajectory(entries)
        if (hydrated.length > 0) {
          setTurns((prev) => (prev.length === 0 ? hydrated : prev))
        }
      }
      setInitialHydrating(false)
      setAppBooting(false)

      // Non-blocking background hydration for secondary panels (plugins, registries, harness, MCP, skills, checkpoints)
      void Promise.all([
        client.listPlugins().catch(() => null),
        client.listPluginRegistries().catch(() => null),
        client.getHarnessOverview().catch(() => null),
        client.getMcpGateway().catch(() => null),
        client.getSkills().catch(() => []),
        client.listCheckpoints().catch(() => null),
      ]).then(([plugPayload, regPayload, hOverview, mcpPayload, skillsList, cpPayload]) => {
        if (connectEpochRef.current !== epoch) return
        setSkills(skillsList)
        if (cpPayload) setCanRedo(Boolean(cpPayload.canRedo))
        if (plugPayload) applyPlugins(plugPayload)
        if (regPayload) {
          setRegistrySources(regPayload.sources ?? [])
          setRegistryCatalog(regPayload.catalog ?? [])
        }
        if (mcpPayload) setMcpGateway(mcpPayload)
        if (hOverview) {
          setHarnessOverview(hOverview)
          if (hOverview.activeGoal !== undefined) setActiveGoal(hOverview.activeGoal ?? null)
          if (hOverview.closeoutSettings) setCloseoutSettings(hOverview.closeoutSettings)
          if (hOverview.agents) setAgentsSnapshot(hOverview.agents)
        }
      })

      unsubSseRef.current = client.subscribeEvents(
        (ev) => {
          if (connectEpochRef.current !== epoch) return
          handleSseEvent(ev.event, ev.data)
        },
        (err) => {
          if (connectEpochRef.current !== epoch) return
          setConnected(false)
          setConnectError(err.message)
        },
        () => {
          if (connectEpochRef.current !== epoch) return
          setConnected(true)
          setConnectError(null)
          setDaemonReconnect(null)
          showToast("已自动重连 Daemon 并同步状态")
          const statusSeqAtReconnect = liveStatusSeqRef.current
          void Promise.all([
            client.getSession().catch(() => null),
            client.getTrajectory().catch(() => null),
            client.getHarnessOverview().catch(() => null),
          ]).then(([snap, traj, ov]) => {
            if (connectEpochRef.current !== epoch) return
            if (snap) {
              applySnapshot(snap, { syncBusy: liveStatusSeqRef.current === statusSeqAtReconnect })
            }
            if (traj) {
              const entries = traj.entries || []
              setTrajectory(entries)
              if (traj.stats) setStats(traj.stats)
              const hydrated = hydrateTurnsFromTrajectory(entries)
              if (hydrated.length > 0) {
                setTurns((prev) => (prev.length === 0 ? hydrated : prev))
              }
            }
            if (ov) {
              setHarnessOverview(ov)
              if (ov.activeGoal !== undefined) setActiveGoal(ov.activeGoal ?? null)
              if (ov.closeoutSettings) setCloseoutSettings(ov.closeoutSettings)
              if (ov.agents) setAgentsSnapshot(ov.agents)
            }
          })
        },
        (info) => {
          if (connectEpochRef.current !== epoch) return
          setConnected(false)
          setDaemonReconnect(info)
        },
      )
    } catch (err) {
      if (connectEpochRef.current !== epoch) return
      setInitialHydrating(false)
      setAppBooting(false)
      setSessionsLoading(false)
      setConnected(false)
      const reason = err instanceof Error ? err.message : String(err)
      setConnectError(reason)
      bootReconnectAttemptRef.current += 1
      const attempt = bootReconnectAttemptRef.current
      const delayMs = Math.min(10000, 1500 * Math.pow(2, Math.min(3, attempt - 1)))
      setDaemonReconnect({ attempt, delayMs, reason })
      bootReconnectTimerRef.current = window.setTimeout(() => {
        bootReconnectTimerRef.current = null
        void connectDaemon()
      }, delayMs)
      setTrajectory((prev) => (prev.length === 0 ? DEMO_TRAJECTORY : prev))
      setStats((prev) =>
        prev.turns === 0
          ? {
              turns: 1,
              steps: 4,
              totalTokens: 12480,
              tokensPerSec: 118.4,
              cacheHitPercent: 93,
              contextTokens: 18400,
              contextLimit: 128000,
              toolCalls: 1,
              errorCount: 0,
              byKind: { user: 1, context: 2, assistant: 1, tool: 1 },
              toolBreakdown: { skill: 1 },
            }
          : prev,
      )
    }
  }, [applyPlugins, applySnapshot, client, handleSseEvent, showToast])

  useEffect(() => {
    void connectDaemon()
    return () => {
      if (bootReconnectTimerRef.current !== null) {
        window.clearTimeout(bootReconnectTimerRef.current)
        bootReconnectTimerRef.current = null
      }
      unsubSseRef.current?.()
    }
  }, [connectDaemon])

  const lastTurn = turns[turns.length - 1]
  useEffect(() => {
    if (!isNearBottomRef.current) return
    const el = chatScrollRef.current
    if (el) {
      el.scrollTop = el.scrollHeight
    }
  }, [turns.length, lastTurn?.text.length, lastTurn?.thinking?.length, lastTurn?.tools?.length, busy, compacting])

  useEffect(() => {
    if (!busy) {
      setBusyStartedAt(null)
      setBusyElapsedSec(0)
      return
    }
    const start = busyStartedAt ?? Date.now()
    if (!busyStartedAt) setBusyStartedAt(start)
    const id = window.setInterval(() => {
      setBusyElapsedSec(Math.max(0, Math.floor((Date.now() - start) / 1000)))
    }, 1000)
    return () => window.clearInterval(id)
  }, [busy, busyStartedAt])

  const openAgentDrawer = useCallback((tab: AgentCategory) => {
    setAgentDrawerTab(tab)
    setAgentDrawerOpen(true)
  }, [])

  const handleToggleCloseoutProfile = useCallback(async () => {
    if (!connected) return
    const next = closeoutSettings?.profile === "strict" ? "standard" : "strict"
    try {
      const updated = await client.updateCloseoutSettings({ profile: next })
      setCloseoutSettings(updated)
      showToast(
        next === "standard"
          ? "已切回 Standard 收口模式（日常免手动签名）"
          : "已切换至 Strict 收口模式（强制独立评审 + 人工签名）",
      )
    } catch (err) {
      showToast(err instanceof Error ? err.message : String(err))
    }
  }, [client, closeoutSettings?.profile, connected, showToast])

  const handleSaveGoal = useCallback(async () => {
    const title = goalDraft.trim()
    if (!title || !connected) {
      setGoalEditing(false)
      return
    }
    try {
      const res = await client.manageActiveGoal({ operation: "set", title })
      setActiveGoal(res.goal)
      setGoalEditing(false)
      showToast("已更新进行中的目标")
    } catch (err) {
      showToast(err instanceof Error ? err.message : String(err))
    }
  }, [client, connected, goalDraft, showToast])

  const handleToggleGoalPause = useCallback(async () => {
    if (!activeGoal || !connected) return
    const op = activeGoal.status === "paused" ? "resume" : "pause"
    try {
      const res = await client.manageActiveGoal({ operation: op })
      setActiveGoal(res.goal)
    } catch (err) {
      showToast(err instanceof Error ? err.message : String(err))
    }
  }, [activeGoal, client, connected, showToast])

  const handleDeleteGoal = useCallback(async () => {
    if (!connected) return
    try {
      await client.manageActiveGoal({ operation: "clear" })
      setActiveGoal(null)
      setGoalEditing(false)
      showToast("已清除当前目标")
    } catch (err) {
      showToast(err instanceof Error ? err.message : String(err))
    }
  }, [client, connected, showToast])

  // Slash command (`/`) and file reference (`@`) autocomplete state driven strictly by active text before caret
  // Closes immediately once space is inserted or an inline pill chip is picked
  const slashMatch = useMemo(() => {
    const m = /(?:^|[\s\n])(\/[^\s/]*)$/.exec(textBeforeCaret)
    if (!m) return null
    return {
      token: m[1].toLowerCase(),
      start: m.index + m[0].length - m[1].length,
      end: textBeforeCaret.length,
    }
  }, [textBeforeCaret])

  const slashQuery = slashMatch ? slashMatch.token : null

  const filteredSlashCmds = useMemo(() => {
    if (slashQuery === null) return []
    const q = slashQuery.slice(1).trim()
    const builtinAndPlugin = [...BUILTIN_SLASH_CMDS, ...pluginCommands].filter(
      (c) =>
        !q ||
        c.cmd.toLowerCase().includes(slashQuery) ||
        c.desc.toLowerCase().includes(q),
    )

    // Match skills strictly by name so descriptions never steal Enter selection
    const skillItems: SlashCmdItem[] = skills
      .filter((s) => !q || s.name.toLowerCase().includes(q))
      .map((s) => ({
        cmd: `/${s.name}`,
        desc: s.description || s.source || "Skill",
        source: "skill" as const,
        category: "skill" as const,
        skillPath: s.path,
      }))

    // Match connected/enabled MCP servers strictly by name/cmd
    const mcpServers = (mcpGateway?.servers ?? []).filter((srv) => srv.connected || srv.enabled)
    const mcpItems: SlashCmdItem[] = mcpServers
      .filter((srv) => {
        if (!q) return true
        const lowerName = srv.name.toLowerCase()
        return lowerName.includes(q) || `mcp:${lowerName}`.includes(q)
      })
      .map((srv) => ({
        cmd: `/mcp:${srv.name}`,
        desc: srv.toolCount > 0 ? `${srv.toolCount} tools · ${srv.transport}` : srv.transport || "MCP",
        source: "mcp" as const,
        category: "mcp" as const,
      }))

    return [...builtinAndPlugin, ...skillItems, ...mcpItems]
  }, [mcpGateway?.servers, pluginCommands, skills, slashQuery])

  const atToken = useMemo(() => {
    if (slashQuery !== null) return null
    const m = /(?:^|\s)@([^\s@]*)$/.exec(textBeforeCaret)
    return m ? m[1] : null
  }, [textBeforeCaret, slashQuery])

  const atMcpResources = useMemo(() => {
    if (atToken === null) return []
    const q = atToken.trim().toLowerCase()
    const servers = (mcpGateway?.servers ?? []).filter((srv) => srv.connected || srv.enabled)
    return servers
      .filter((srv) => {
        if (!q) return true
        const lowerName = srv.name.toLowerCase()
        return lowerName.includes(q) || `mcp:${lowerName}`.includes(q)
      })
      .map((srv) => ({
        name: srv.name,
        description: srv.toolCount > 0 ? `${srv.toolCount} tools · ${srv.transport}` : srv.transport || "MCP",
      }))
  }, [atToken, mcpGateway?.servers])

  useEffect(() => {
    setPopupIndex(0)
    if (atToken === null || !connected) {
      setAtFiles([])
      setAtLoading(false)
      return
    }
    let cancelled = false
    setAtLoading(true)
    const timer = window.setTimeout(() => {
      void client
        .searchFiles(atToken, 12)
        .then((list) => {
          if (!cancelled) setAtFiles(list)
        })
        .catch(() => {
          if (!cancelled) setAtFiles([])
        })
        .finally(() => {
          if (!cancelled) setAtLoading(false)
        })
    }, 90)
    return () => {
      cancelled = true
      window.clearTimeout(timer)
    }
  }, [atToken, client, connected])

  const handleCompact = useCallback(
    async (focus?: string) => {
      if (!connected) {
        showToast("当前未连接 Daemon，无法压缩上下文")
        return
      }
      if (compacting) return
      if (busy) {
        showToast("当前回合正在执行中，请等待完成或中止后再压缩上下文")
        return
      }
      setNavPage("workbench")
      setWorkbenchTab("chat")
      setCompacting(true)
      setCompactElapsedSec(0)
      isNearBottomRef.current = true
      setShowScrollDown(false)
      window.requestAnimationFrame(() => {
        chatBottomRef.current?.scrollIntoView({ behavior: "smooth" })
      })
      try {
        const res = await client.compactSession(focus)
        const cpInfo = extractCompactInfoFromRecord(
          res as unknown as Record<string, unknown>,
          res.summary || "",
          res.compactionId || "",
        )
        setTurns((prev) => appendCompactTurnIfMissing(prev, buildCompactTurn(cpInfo, hhmm())))
        if (res.session) applySnapshot(res.session)
        void client
          .getTrajectory()
          .then((traj) => {
            if (Array.isArray(traj.entries)) setTrajectory(traj.entries)
            if (traj.stats) setStats(traj.stats)
          })
          .catch(() => {})
        const savedPct =
          res.beforeTokens > 0
            ? Math.max(0, Math.round((1 - res.afterTokens / res.beforeTokens) * 100))
            : 0
        showToast(
          `上下文已压缩：${formatTokens(res.beforeTokens)} → ${formatTokens(res.afterTokens)} tok${savedPct > 0 ? `（-${savedPct}%）` : ""}`,
        )
      } catch (err) {
        showToast(err instanceof Error ? err.message : String(err))
      } finally {
        setCompacting(false)
      }
    },
    [applySnapshot, busy, client, compacting, connected, showToast],
  )

  // Sync activeModelMeta whenever modelCatalog or model changes
  useEffect(() => {
    if (!model || modelCatalog.length === 0) return
    const matched = findModelDescriptor(modelCatalog, model)
    if (matched) {
      setActiveModelMeta((prev) => {
        if (prev && prev.id === matched.id && prev.contextWindow === matched.contextWindow && prev.reasoningLevels.length === matched.reasoningLevels.length) {
          return prev
        }
        return matched
      })
    }
  }, [model, modelCatalog])

  const handleRefreshModelMeta = useCallback(async () => {
    if (!connected) {
      showToast("当前未连接 Daemon，无法同步模型元数据")
      return
    }
    setRefreshingModelMeta(true)
    try {
      let matched: ModelDescriptor | null = null
      const baseUrl = config?.baseUrl?.trim()
      if (baseUrl) {
        const res = await client.fetchModels({
          provider: config?.provider,
          baseUrl,
        })
        if (Array.isArray(res.items) && res.items.length > 0) {
          setModelCatalog(res.items)
          matched = findModelDescriptor(res.items, model)
          if (matched) {
            setActiveModelMeta(matched)
          }
        }
      }
      const snap = await client.getSession().catch(() => null)
      if (snap) {
        applySnapshot(snap, { syncBusy: false })
        matched ??= getActiveModelMeta(snap)
      }
      const win = formatModelWindowShort(matched?.contextWindow || snap?.contextLimit || stats.contextLimit)
      const levels = matched?.reasoningLevels?.filter((l) => l && l.toLowerCase() !== "off" && l.toLowerCase() !== "none") ?? []
      const parts: string[] = []
      if (win) parts.push(win)
      if (levels.length > 0) parts.push(`支持 ${levels.join("/")}`)
      showToast(parts.length > 0 ? `已同步模型元数据：${parts.join(" · ")}` : `已同步模型元数据：${model}`)
    } catch (err) {
      showToast(`同步模型元数据失败：${err instanceof Error ? err.message : String(err)}`)
    } finally {
      setRefreshingModelMeta(false)
    }
  }, [applySnapshot, client, config?.baseUrl, config?.provider, connected, model, showToast, stats.contextLimit])

  const handleUpdateAutoCompact = useCallback(
    async (enabled: boolean, thresholdPercent: number) => {
      setAutoCompactEnabled(enabled)
      setAutoCompactThresholdPercent(thresholdPercent)
      if (!connected) return
      try {
        const updated = await client.updateSettings("agent", {
          autoCompactEnabled: enabled,
          autoCompactPercent: thresholdPercent,
        })
        setSettings(updated)
        showToast(enabled ? `自动压缩已设为 ${thresholdPercent}%` : "已关闭自动压缩")
      } catch (err) {
        showToast(err instanceof Error ? err.message : String(err))
      }
    },
    [client, connected, showToast],
  )

  const { minimapTurnPairs, minimapCompactBoundaries } = useMemo<{
    minimapTurnPairs: MinimapTurnPair[]
    minimapCompactBoundaries: MinimapCompactBoundary[]
  }>(() => {
    const pairs: MinimapTurnPair[] = []
    const boundaries: MinimapCompactBoundary[] = []
    let segmentStartPairIndex = 0
    for (let i = 0; i < turns.length; i++) {
      const turn = turns[i]
      if (turn.role === "compact") {
        if (pairs.length > segmentStartPairIndex) {
          const segCount = pairs.length - segmentStartPairIndex
          boundaries.push({
            afterPairIndex: pairs.length - 1,
            label: `已压缩 · ${segCount} 轮`,
          })
          segmentStartPairIndex = pairs.length
        }
        continue
      }
      if (turn.role !== "user") continue
      const { cleanText } = splitContextInjections(turn.text)
      const userText = (cleanText || turn.text || "").trim()
      const attachmentCount = turn.attachments?.length ?? 0
      const nextTurn = turns[i + 1]?.role === "assistant" ? turns[i + 1] : null
      let assistantRaw = ""
      let toolCount = 0
      let steerCount = 0
      let hasError = false
      const subMessages: MinimapTurnPair["subMessages"] = [
        {
          id: turn.id,
          text:
            userText +
            (attachmentCount > 0 ? ` (${attachmentCount} 附件)` : ""),
          timestamp: turn.timestamp,
          kind: "user",
        },
      ]
      if (nextTurn) {
        if (nextTurn.timeline && nextTurn.timeline.length > 0) {
          for (const item of nextTurn.timeline) {
            if (item.kind === "tool") {
              toolCount += 1
              if (item.tool.status === "error") hasError = true
            } else if (item.kind === "steer") {
              steerCount += 1
              subMessages.push({
                id: item.id,
                anchorId: item.id,
                text: item.text,
                timestamp: item.timestamp || nextTurn.timestamp,
                kind: "steer",
              })
            } else if (item.kind === "text" && item.text.trim()) {
              assistantRaw = item.text.trim()
            }
          }
        } else {
          toolCount = nextTurn.tools?.length ?? 0
          if (nextTurn.tools?.some((t) => t.status === "error")) hasError = true
        }
        if (!assistantRaw && nextTurn.text) {
          assistantRaw = nextTurn.text.trim()
        }
        if (nextTurn.error) hasError = true
      }
      pairs.push({
        id: turn.id,
        index: pairs.length,
        userText,
        assistantPreview: assistantRaw ? stripMarkdownPreview(assistantRaw) : "",
        timestamp: turn.timestamp,
        attachmentCount,
        toolCount,
        steerCount,
        subMessages: steerCount > 0 ? subMessages : undefined,
        hasError,
      })
    }
    return { minimapTurnPairs: pairs, minimapCompactBoundaries: boundaries }
  }, [turns])

  const syncActiveMinimapTurn = useCallback(() => {
    const container = chatScrollRef.current
    if (!container) return
    const anchors = container.querySelectorAll<HTMLElement>("[data-turn-anchor]")
    if (anchors.length === 0) return
    const containerTop = container.getBoundingClientRect().top
    let bestId = anchors[0].getAttribute("data-turn-anchor")
    for (let i = 0; i < anchors.length; i++) {
      const rect = anchors[i].getBoundingClientRect()
      if (rect.top - containerTop <= 110) {
        bestId = anchors[i].getAttribute("data-turn-anchor")
      } else {
        break
      }
    }
    if (bestId) {
      setActiveMinimapTurnId((prev) => (prev === bestId ? prev : bestId))
    }
  }, [])

  const scheduleMinimapSync = useCallback(() => {
    if (minimapRafRef.current !== null) return
    minimapRafRef.current = window.requestAnimationFrame(() => {
      minimapRafRef.current = null
      syncActiveMinimapTurn()
    })
  }, [syncActiveMinimapTurn])

  useEffect(() => {
    if (minimapTurnPairs.length === 0) {
      setActiveMinimapTurnId(null)
      return
    }
    setActiveMinimapTurnId((prev) =>
      prev && minimapTurnPairs.some((p) => p.id === prev)
        ? prev
        : minimapTurnPairs[minimapTurnPairs.length - 1].id,
    )
    scheduleMinimapSync()
  }, [minimapTurnPairs, scheduleMinimapSync])

  useEffect(() => {
    return () => {
      if (minimapRafRef.current !== null) {
        window.cancelAnimationFrame(minimapRafRef.current)
        minimapRafRef.current = null
      }
    }
  }, [])

  const handleJumpToTurn = useCallback(
    (turnId: string, _pairIndex: number, anchorId?: string) => {
      const fullIdx = turns.findIndex((t) => t.id === turnId)
      if (fullIdx < 0) return
      const neededWindow = turns.length - fullIdx
      const needsExpand = neededWindow > visibleTurnsWindow
      if (needsExpand) {
        prevScrollHeightRef.current = null
        setVisibleTurnsWindow(neededWindow)
      }
      isNearBottomRef.current = false
      setActiveMinimapTurnId(turnId)
      const scrollToAnchor = () => {
        const container = chatScrollRef.current
        if (!container) return
        const escapeVal = (v: string) =>
          typeof CSS !== "undefined" && typeof CSS.escape === "function"
            ? CSS.escape(v)
            : v.replace(/"/g, '\\"')
        const target =
          (anchorId
            ? container.querySelector<HTMLElement>(`[data-steer-anchor="${escapeVal(anchorId)}"]`)
            : null) ??
          container.querySelector<HTMLElement>(`[data-turn-anchor="${escapeVal(turnId)}"]`)
        target?.scrollIntoView({ behavior: "smooth", block: "start" })
      }
      if (needsExpand) {
        window.requestAnimationFrame(() => {
          window.requestAnimationFrame(scrollToAnchor)
        })
      } else {
        window.requestAnimationFrame(scrollToAnchor)
      }
    },
    [turns, visibleTurnsWindow],
  )

  const exportConversationMarkdown = useCallback(async () => {
    if (turns.length === 0) {
      showToast("当前对话为空，暂无可导出内容")
      return
    }
    const now = new Date()
    const pad = (n: number) => String(n).padStart(2, "0")
    const dateStr = `${now.getFullYear()}-${pad(now.getMonth() + 1)}-${pad(now.getDate())}`
    const timeStr = `${dateStr} ${pad(now.getHours())}:${pad(now.getMinutes())}`
    const safeName = (workspaceName || "conversation")
      .replace(/[^a-zA-Z0-9\u4e00-\u9fa5_-]+/g, "-")
      .replace(/^-+|-+$/g, "") || "conversation"

    const triggerDownload = (content: string, filename: string) => {
      const blob = new Blob([content], { type: "text/markdown;charset=utf-8" })
      const url = URL.createObjectURL(blob)
      const a = document.createElement("a")
      a.href = url
      a.download = filename
      document.body.appendChild(a)
      a.click()
      a.remove()
      URL.revokeObjectURL(url)
      showToast(`已导出 ${filename}`)
    }

    if (connected) {
      try {
        const res = await client.exportSessionMarkdown(false)
        if (res && typeof res.markdown === "string" && res.markdown.trim()) {
          const filename =
            typeof res.filename === "string" && res.filename.trim()
              ? res.filename.trim()
              : `${safeName}-${dateStr}.md`
          triggerDownload(res.markdown, filename)
          return
        }
      } catch {
        // Fallback to client-side Markdown generation if endpoint is unavailable or offline
      }
    }

    const lines: string[] = [
      `# ${workspaceName} 对话记录`,
      "",
      `- 导出时间：${timeStr}`,
      `- 模型：\`${model}\``,
      `- 模式：${modeDisplay(mode).label}`,
      ...(activeSessionId ? [`- 会话 ID：\`${activeSessionId}\``] : []),
      "",
      "---",
      "",
    ]

    for (const turn of turns) {
      if (turn.role === "compact") {
        const cp = turn.compact
        const beforeStr = cp ? formatTokens(cp.beforeTokens) : "?"
        const afterStr = cp ? formatTokens(cp.afterTokens) : "?"
        lines.push(`## 上下文压缩检查点${turn.timestamp ? ` (${turn.timestamp})` : ""}`)
        lines.push("")
        lines.push(`> Token 变化：${beforeStr} → ${afterStr} tok${cp?.strategy ? ` · 策略：${cp.strategy}` : ""}`)
        lines.push("")
        if (cp?.summary || turn.text) {
          lines.push(cp?.summary || turn.text)
          lines.push("")
        }
      } else if (turn.role === "user") {
        const { cleanText } = splitContextInjections(turn.text)
        lines.push(`## 用户${turn.timestamp ? ` (${turn.timestamp})` : ""}`)
        lines.push("")
        lines.push(cleanText || turn.text || "")
        lines.push("")
      } else {
        lines.push(`## 助手${turn.timestamp ? ` (${turn.timestamp})` : ""}`)
        lines.push("")
        if (turn.timeline && turn.timeline.length > 0) {
          for (const item of turn.timeline) {
            if (item.kind === "thinking" && item.text) {
              lines.push("<details>")
              lines.push("<summary>思考过程</summary>")
              lines.push("")
              lines.push(item.text)
              lines.push("")
              lines.push("</details>")
              lines.push("")
            } else if (item.kind === "tool") {
              const tool = item.tool
              const statusText =
                tool.status === "error"
                  ? "失败"
                  : tool.status === "running"
                    ? "执行中"
                    : "完成"
              const durText = tool.durationMs > 0 ? ` · ${tool.durationMs}ms` : ""
              const targetText = tool.target ? ` \`${tool.target}\`` : ""
              const summaryText = tool.summary ? ` — ${tool.summary}` : ""
              lines.push(`- **${tool.verb}**${targetText} (${statusText}${durText})${summaryText}`)
              lines.push("")
            } else if (item.kind === "steer" && item.text) {
              lines.push(`> **中途插话**：${item.text}`)
              lines.push("")
            } else if (item.kind === "text" && item.text) {
              lines.push(item.text)
              lines.push("")
            }
          }
        } else {
          if (turn.thinking) {
            lines.push("<details>")
            lines.push("<summary>思考过程</summary>")
            lines.push("")
            lines.push(turn.thinking)
            lines.push("")
            lines.push("</details>")
            lines.push("")
          }
          if (turn.tools && turn.tools.length > 0) {
            lines.push("### 工具调用摘要")
            lines.push("")
            for (const tool of turn.tools) {
              const statusText =
                tool.status === "error"
                  ? "失败"
                  : tool.status === "running"
                    ? "执行中"
                    : "完成"
              const durText = tool.durationMs > 0 ? ` · ${tool.durationMs}ms` : ""
              const targetText = tool.target ? ` \`${tool.target}\`` : ""
              const summaryText = tool.summary ? ` — ${tool.summary}` : ""
              lines.push(`- **${tool.verb}**${targetText} (${statusText}${durText})${summaryText}`)
            }
            lines.push("")
          }
          if (turn.text) {
            lines.push(turn.text)
            lines.push("")
          }
        }
        if (turn.error) {
          lines.push(`> 错误：${turn.error}`)
          lines.push("")
        }
      }
      lines.push("---")
      lines.push("")
    }

    triggerDownload(lines.join("\n"), `${safeName}-${dateStr}.md`)
  }, [activeSessionId, client, connected, mode, model, showToast, turns, workspaceName])

  const handleCopyTurnText = useCallback(
    (turnId: string, text: string, msg: string) => {
      if (!text) return
      void navigator.clipboard?.writeText(text)
      setCopiedTurnId(turnId)
      showToast(msg)
      window.setTimeout(() => {
        setCopiedTurnId((cur) => (cur === turnId ? null : cur))
      }, 1500)
    },
    [showToast],
  )

  const handleToggleTurnFeedback = useCallback(
    (turnId: string, nextVal: "up" | "down") => {
      const key = `${activeSessionId || "local"}:${turnId}`
      setTurnFeedback((prev) => {
        const next = { ...prev }
        if (next[key] === nextVal) {
          delete next[key]
        } else {
          next[key] = nextVal
          showToast(nextVal === "up" ? "已记录有帮助反馈" : "已记录待改进反馈")
        }
        try {
          localStorage.setItem("ai4j-desktop-turn-feedback", JSON.stringify(next))
        } catch {
          // ignore storage quota errors
        }
        return next
      })
    },
    [activeSessionId, showToast],
  )

  const executeSlashCommand = async (rawCmd: string): Promise<boolean> => {
    const trimmed = rawCmd.trim()
    const lower = trimmed.toLowerCase()
    if (lower === "/new" || lower === "/clear") {
      await handleNewSession()
      showToast("已开启新会话")
      return true
    }
    if (lower === "/undo") {
      await handleUndo()
      return true
    }
    if (lower === "/export") {
      await exportConversationMarkdown()
      return true
    }
    if (lower === "/compact" || lower.startsWith("/compact ")) {
      const focusText = trimmed.slice("/compact".length).trim()
      await handleCompact(focusText || undefined)
      return true
    }
    if (lower === "/plan" || lower === "/plan on") {
      await handleTogglePlanMode(true)
      return true
    }
    if (lower === "/plan off") {
      await handleTogglePlanMode(false)
      return true
    }
    if (lower.startsWith("/mode ")) {
      const target = lower.slice(6).trim() as AgentMode
      if (["standard", "build", "minimal", "ptc", "creator", "harness"].includes(target)) {
        await handleModeChange(target === "build" ? "standard" : target)
        return true
      }
    }
    if (lower === "/jobs") {
      setRightDockTab("jobs")
      setRightDockOpen(true)
      return true
    }
    if (lower === "/files") {
      setRightDockTab("files")
      setRightDockOpen(true)
      return true
    }
    if (lower === "/preview") {
      setNavPage("workbench")
      setRightDockTab("preview")
      setRightDockOpen(true)
      return true
    }
    if (lower === "/settings" || lower === "/setting") {
      setNavPage("settings")
      return true
    }
    if (lower === "/harness" || lower === "/control") {
      setNavPage("harness")
      void client.getHarnessOverview().then(setHarnessOverview).catch(() => {})
      return true
    }
    if (lower === "/memory" || lower === "/memories") {
      setNavPage("memory")
      return true
    }
    if (lower === "/trajectory" || lower === "/trace") {
      setNavPage("workbench")
      setWorkbenchTab("trajectory")
      return true
    }
    if (lower === "/models" || lower === "/model") {
      setNavPage("models")
      return true
    }
    if (lower === "/plugins" || lower === "/plugin") {
      setNavPage("plugins")
      return true
    }
    return false
  }

  const handleTogglePlanMode = async (enabled?: boolean) => {
    const target = enabled !== undefined ? enabled : !planMode
    setPlanMode(target)
    if (!connected) {
      showToast(target ? "已开启计划模式（只读规划）" : "已退出计划模式")
      return
    }
    try {
      applySnapshot(await client.setPlanMode(target), { syncBusy: false })
      showToast(target ? "已开启计划模式（只读规划，KV 缓存保持稳定）" : "已退出计划模式")
    } catch (err) {
      showToast(err instanceof Error ? err.message : String(err))
    }
  }

  const handleApprovalModeChange = async (next: ApprovalMode) => {
    setApprovalMode(next)
    const labelMap: Record<ApprovalMode, string> = {
      manual: "仅可查看（所有写入与命令均需确认）",
      safe: "工作区内修改（工作区读写放行，高危操作需确认）",
      auto: "完全权限（自动执行工具与终端命令）",
    }
    if (!connected) {
      showToast(`已切换权限模式：${labelMap[next]}`)
      return
    }
    try {
      applySnapshot(await client.setApprovalMode(next), { syncBusy: false })
      showToast(`已切换权限模式：${labelMap[next]}`)
    } catch (err) {
      showToast(err instanceof Error ? err.message : String(err))
    }
  }

  const sessionFileDiffs = useMemo(() => {
    const map: Record<string, string> = {}
    for (const t of turns) {
      if (t.role !== "assistant") continue
      const changed = extractTurnChangedFiles(t)
      for (const item of changed) {
        const key = item.path.replace(/\\/g, "/")
        map[key] = map[key] ? `${map[key].trimEnd()}\n${item.patch}` : item.patch
      }
    }
    return map
  }, [turns])

  const sideQuestionStorageKey = useMemo(
    () => `ai4j:sideq:${activeWorkspacePath || "default"}:${activeSessionId || "draft"}`,
    [activeSessionId, activeWorkspacePath],
  )

  useEffect(() => {
    try {
      const raw = window.sessionStorage.getItem(sideQuestionStorageKey)
      if (!raw) {
        setSideQuestionTurns([])
        return
      }
      const parsed = JSON.parse(raw) as SideQuestionTurn[]
      if (Array.isArray(parsed)) {
        setSideQuestionTurns(parsed.map((t) => ({ ...t, streaming: false })))
      }
    } catch {
      setSideQuestionTurns([])
    }
  }, [sideQuestionStorageKey])

  useEffect(() => {
    try {
      const serializable = sideQuestionTurns.filter((t) => !t.streaming)
      if (serializable.length === 0) {
        window.sessionStorage.removeItem(sideQuestionStorageKey)
      } else {
        window.sessionStorage.setItem(sideQuestionStorageKey, JSON.stringify(serializable.slice(-40)))
      }
    } catch {
      // ignore storage quota errors
    }
  }, [sideQuestionStorageKey, sideQuestionTurns])

  useEffect(() => {
    setOpenFileTabs([])
    clearComposer()
    setSideQuestionQuote(null)
    setRightDockTab((cur) => (cur.startsWith("file:") ? "overview" : cur))
  }, [activeWorkspacePath])

  const mainContextExcerpt = useMemo(() => {
    const recent = turns
      .filter((t) => (t.role === "user" || t.role === "assistant") && t.text.trim().length > 0)
      .slice(-6)
    if (recent.length === 0) return ""
    return recent
      .map((t) => {
        const label = t.role === "user" ? "User" : "Assistant"
        const body = t.text.trim()
        const clipped = body.length > 700 ? `${body.slice(0, 700)}…` : body
        return `[${label}]\n${clipped}`
      })
      .join("\n\n")
  }, [turns])

  const handleQuoteSelection = useCallback((rawText: string) => {
    const text = rawText.trim()
    if (!text) return
    const quoteObj = {
      id: `q-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`,
      text,
    }
    if (composerRef.current) {
      composerRef.current.insertQuoteToken(quoteObj)
    } else {
      window.requestAnimationFrame(() => composerRef.current?.insertQuoteToken(quoteObj))
    }
  }, [])

  const handleOpenSideQuestion = useCallback((rawText?: string) => {
    const text = rawText?.trim()
    if (text) {
      setSideQuestionQuote({
        id: `sq-q-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`,
        text,
      })
    }
    setNavPage("workbench")
    setRightDockOpen(true)
    setRightDockTab("side-question")
    setSideQuestionFocusSignal((n) => n + 1)
  }, [])

  const handlePromoteSideQuestionToMain = useCallback(
    (answerText: string) => {
      const cleaned = answerText.trim()
      if (!cleaned) return
      setNavPage("workbench")
      setWorkbenchTab("chat")
      const cur = composerRef.current?.getSnapshot().inlineText ?? input
      const nextVal = cur.trim() ? `${cur.trim()}\n\n${cleaned}` : cleaned
      setComposerText(nextVal, "end")
      showToast("已带入主对话输入框")
    },
    [input, setComposerText, showToast],
  )

  const handleOpenWorkspaceFile = useCallback(
    async (
      filePath: string,
      opts?: { startLine?: number; endLine?: number; diffPatch?: string; preferDiff?: boolean },
    ) => {
      const parsed = parseFileRef(filePath)
      const normPath = parsed.path.replace(/\\/g, "/")
      const tabKey = `file:${normPath}`
      const matchedDiff = opts?.diffPatch || sessionFileDiffs[normPath]
      const initialViewMode: "code" | "diff" =
        opts?.preferDiff && matchedDiff ? "diff" : "code"

      setSelectedDeliverable(null)
      setRightDockOpen(true)
      setRightDockTab(tabKey)
      setRightDockWidth((w) => {
        const preferred = Math.min(540, maxRightDockWidth)
        return w < preferred ? preferred : Math.min(w, maxRightDockWidth)
      })

      setOpenFileTabs((prev) => {
        const idx = prev.findIndex((t) => t.path.replace(/\\/g, "/") === normPath)
        if (idx >= 0) {
          const next = [...prev]
          next[idx] = {
            ...next[idx],
            startLine: opts?.startLine ?? parsed.startLine ?? next[idx].startLine,
            endLine: opts?.endLine ?? parsed.endLine ?? next[idx].endLine,
            diffPatch: matchedDiff ?? next[idx].diffPatch,
            viewMode: opts?.preferDiff !== undefined ? initialViewMode : next[idx].viewMode,
            loading: !next[idx].content,
            error: null,
          }
          return next
        }
        return [
          ...prev,
          {
            path: parsed.path,
            basename: parsed.basename,
            content: "",
            size: 0,
            loading: true,
            error: null,
            startLine: opts?.startLine ?? parsed.startLine,
            endLine: opts?.endLine ?? parsed.endLine,
            diffPatch: matchedDiff,
            viewMode: initialViewMode,
          },
        ]
      })

      try {
        const [res, gitDiff] = await Promise.all([
          client.readWorkspaceFile(parsed.path),
          matchedDiff
            ? Promise.resolve(null)
            : client.readWorkspaceFileDiff(parsed.path).catch(() => null),
        ])
        const resolvedDiff = matchedDiff || (gitDiff?.hasDiff ? gitDiff.patch : undefined)
        setPreviewFile(res)
        setOpenFileTabs((prev) =>
          prev.map((t) =>
            t.path.replace(/\\/g, "/") === normPath
              ? {
                  ...t,
                  content: res.content,
                  size: res.size,
                  truncated: res.truncated,
                  diffPatch: resolvedDiff ?? t.diffPatch,
                  viewMode:
                    opts?.preferDiff && resolvedDiff ? "diff" : t.viewMode,
                  loading: false,
                  error: null,
                }
              : t,
          ),
        )
      } catch (err) {
        const msg = err instanceof Error ? err.message : String(err)
        setOpenFileTabs((prev) =>
          prev.map((t) =>
            t.path.replace(/\\/g, "/") === normPath
              ? { ...t, loading: false, error: msg }
              : t,
          ),
        )
        if (!matchedDiff) {
          showToast(msg)
        }
      }
    },
    [client, maxRightDockWidth, sessionFileDiffs, showToast],
  )

  const handleCloseFileTab = useCallback(
    (targetPath: string) => {
      const norm = targetPath.replace(/\\/g, "/")
      const closingKey = `file:${norm}`
      setOpenFileTabs((prev) => {
        const idx = prev.findIndex((t) => t.path.replace(/\\/g, "/") === norm)
        const next = prev.filter((t) => t.path.replace(/\\/g, "/") !== norm)
        if (rightDockTab === closingKey) {
          const fallback = next[Math.max(0, idx - 1)]
          setRightDockTab(fallback ? `file:${fallback.path.replace(/\\/g, "/")}` : "overview")
        }
        return next
      })
    },
    [rightDockTab],
  )

  const handleToggleFileTabMode = useCallback((targetPath: string, nextMode: "code" | "diff") => {
    const norm = targetPath.replace(/\\/g, "/")
    setOpenFileTabs((prev) =>
      prev.map((t) =>
        t.path.replace(/\\/g, "/") === norm ? { ...t, viewMode: nextMode } : t,
      ),
    )
  }, [])

  const handleRefreshFileTab = useCallback(
    (targetPath: string) => {
      const norm = targetPath.replace(/\\/g, "/")
      setOpenFileTabs((prev) =>
        prev.map((t) =>
          t.path.replace(/\\/g, "/") === norm ? { ...t, loading: true, error: null } : t,
        ),
      )
      void Promise.all([
        client.readWorkspaceFile(targetPath),
        client.readWorkspaceFileDiff(targetPath).catch(() => null),
      ])
        .then(([res, gitDiff]) => {
          setPreviewFile(res)
          setOpenFileTabs((prev) =>
            prev.map((t) =>
              t.path.replace(/\\/g, "/") === norm
                ? {
                    ...t,
                    content: res.content,
                    size: res.size,
                    truncated: res.truncated,
                    diffPatch: gitDiff?.hasDiff ? gitDiff.patch : t.diffPatch,
                    loading: false,
                    error: null,
                  }
                : t,
            ),
          )
        })
        .catch((err) => {
          const msg = err instanceof Error ? err.message : String(err)
          setOpenFileTabs((prev) =>
            prev.map((t) =>
              t.path.replace(/\\/g, "/") === norm ? { ...t, loading: false, error: msg } : t,
            ),
          )
        })
    },
    [client],
  )

  const handleUpdateSettingsSection = useCallback(
    async (namespace: string, patch: Record<string, unknown>) => {
      if (!connected) return
      const updated = await client.updateSettings(namespace, patch)
      setSettings(updated)
      const t = updated.values?.general?.theme
      if (t === "dark" || t === "light") setTheme(t)
    },
    [client, connected],
  )

  const handleToggleTheme = useCallback(() => {
    setTheme((prev) => {
      const next = prev === "light" ? "dark" : "light"
      setSettings((cur) =>
        cur
          ? {
              ...cur,
              values: {
                ...cur.values,
                general: { ...(cur.values.general ?? {}), theme: next },
              },
            }
          : cur,
      )
      if (connected) {
        void client.updateSettings("general", { theme: next }).then(setSettings).catch(() => {})
      }
      return next
    })
  }, [client, connected])

  const handleDeleteSession = async (sessionId: string) => {
    if (!connected) return
    try {
      await client.deleteSession(sessionId)
      setSessions((prev) => prev.filter((s) => s.sessionId !== sessionId))
      if (activeSessionId === sessionId) {
        setTurns([])
        setTrajectory([])
        setActiveSessionId(null)
      }
      showToast("会话已删除")
    } catch (err) {
      showToast(err instanceof Error ? err.message : String(err))
    }
  }

  const commitTeamCollaboration = async (next: boolean) => {
    setTeamCollaborationEnabled(next)
    if (!connected) return
    try {
      const board = await client.setTeamEnabled(next)
      setTeamBoard(board)
      setTeamCollaborationEnabled(Boolean(board.enabled))
      showToast(
        board.enabled
          ? "已启用智能体团队协作（共享任务板工具已挂载）"
          : "已关闭智能体团队协作（已有共享任务记录已保留）",
      )
    } catch (err) {
      setTeamCollaborationEnabled(!next)
      showToast(err instanceof Error ? err.message : String(err))
    }
  }

  const handleToggleTeamCollaboration = async (next: boolean) => {
    // DSH parity: disabling Team mode after the session has already sent model requests requires confirmation
    if (!next && teamCollaborationEnabled && (turns.length > 0 || stats.turns > 0)) {
      setEffortMenuOpen(false)
      setTeamDisableConfirmOpen(true)
      return
    }
    await commitTeamCollaboration(next)
  }

  const handleSetReasoning = async (effort: string) => {
    const cleanEffort = effort.trim().toLowerCase()
    const normalized = !cleanEffort || cleanEffort === "default" ? "medium" : cleanEffort
    setReasoningEffort(normalized === "off" ? null : normalized)
    setEffortMenuOpen(false)
    try {
      localStorage.setItem("ai4j-studio-last-effort", normalized)
    } catch {
      // ignore storage errors
    }
    if (!connected) return
    try {
      applySnapshot(await client.setReasoning(normalized), { syncBusy: false })
      showToast(normalized === "off" ? "已关闭推理思考" : `思考等级已设为 ${normalized}`)
    } catch (err) {
      showToast(err instanceof Error ? err.message : String(err))
    }
  }

  const handleSend = async (overrideText?: string) => {
    const snap = !overrideText ? composerRef.current?.getSnapshot() : null
    const rawUserText = (overrideText ?? snap?.inlineText ?? input).trim()
    const inlineQuoteTokens: QuotedSnippet[] = snap
      ? snap.tokens
          .filter((tok) => tok.kind === "quote")
          .map((tok) => ({ id: tok.id, text: tok.value }))
      : []
    const activeSkills = !overrideText ? selectedSkills : []
    const activeQuotes = !overrideText ? [...inlineQuoteTokens, ...quotedSnippets] : []
    const activeFiles = !overrideText ? mentionedFiles : []
    const activePasted = !overrideText ? pastedTexts : []
    const pastedBlock =
      activePasted.length > 0 ? activePasted.map((p) => p.text).join("\n\n") : ""
    const combinedUserText = pastedBlock
      ? rawUserText
        ? `${rawUserText}\n\n${pastedBlock}`
        : pastedBlock
      : rawUserText
    const skillPrefix =
      activeSkills.length > 0 ? activeSkills.map((s) => s.cmd).join(" ") : ""
    const fileMentionPrefix =
      activeFiles.length > 0 ? activeFiles.map((fp) => `@${fp}`).join(" ") : ""
    const combinedPrefixes = [skillPrefix, fileMentionPrefix].filter(Boolean).join(" ")
    const bodyWithFiles = combinedPrefixes
      ? combinedUserText
        ? `${combinedPrefixes} ${combinedUserText}`
        : combinedPrefixes
      : combinedUserText
    const quotedBlock =
      activeQuotes.length > 0
        ? activeQuotes
            .map((q) =>
              q.text
                .split(/\r?\n/)
                .map((line) => `> ${line}`)
                .join("\n"),
            )
            .join("\n\n")
        : ""
    const text = quotedBlock
      ? bodyWithFiles
        ? `${quotedBlock}\n\n${bodyWithFiles}`
        : quotedBlock
      : bodyWithFiles
    if (!text && attachments.length === 0) return

    maybeRequestNotificationPermission()

    if (rawUserText) {
      const hist = promptHistoryRef.current
      if (hist[hist.length - 1] !== rawUserText) {
        hist.push(rawUserText)
        if (hist.length > 100) hist.shift()
      }
      historyIndexRef.current = -1
      liveDraftRef.current = ""
    }

    if (
      activeSkills.length === 0 &&
      activeQuotes.length === 0 &&
      activeFiles.length === 0 &&
      activePasted.length === 0 &&
      text.startsWith("/") &&
      (await executeSlashCommand(text))
    ) {
      if (!overrideText) clearComposer()
      return
    }

    isNearBottomRef.current = true
    setShowScrollDown(false)

    if (busy) {
      if (!connected) return
      const attList = [...attachments]
      if (!overrideText) {
        clearComposer()
      }
      setAttachments([])
      try {
        await client.sendPrompt(text, attList, "queue")
        setQueuedTrayExpanded(true)
        showToast("已加入待发送队列，当前任务完成后自动发送")
      } catch (err) {
        showToast(err instanceof Error ? err.message : String(err))
      }
      return
    }

    const attList = [...attachments]
    if (!overrideText) {
      clearComposer()
    }
    setAttachments([])
    setNavPage("workbench")

    const seq = ++optSeqRef.current
    const userId = `opt-${seq}-u`
    const assistantId = `opt-${seq}-a`
    const stamp = hhmm()

    setTurns((prev) => [
      ...prev,
      { id: userId, role: "user", text, attachments: attList, timestamp: stamp },
      {
        id: assistantId,
        role: "assistant",
        text: "",
        thinking: "",
        tools: [],
        timeline: [],
        streaming: true,
        timestamp: stamp,
      },
    ])

    if (!connected) {
      setTimeout(() => {
        setTurns((prev) =>
          prev.map((t) =>
            t.id === assistantId
              ? {
                  ...t,
                  streaming: false,
                  text:
                    "当前处于**离线预览模式**，未检测到本地 `ai4j-cli` Daemon。\n\n请用以下命令一键启动并自动连接：\n```powershell\njava -jar ai4j-cli/target/ai4j-cli-2.8.2-SNAPSHOT-jar-with-dependencies.jar desktop\n```",
                }
              : t,
          ),
        )
      }, 260)
      return
    }

    pendingOptRef.current = { userId, assistantId }
    liveStatusSeqRef.current += 1
    setBusy(true)
    try {
      await client.sendPrompt(text, attList)
    } catch (err) {
      pendingOptRef.current = null
      liveStatusSeqRef.current += 1
      setBusy(false)
      const msg = err instanceof Error ? err.message : String(err)
      setTurns((prev) =>
        prev.map((t) =>
          t.id === assistantId ? { ...t, streaming: false, error: msg, text: `发送失败：${msg}` } : t,
        ),
      )
      showToast(msg)
    }
  }

  const handleFilePick = async (fileList: FileList | File[] | null) => {
    const fileArray = fileList ? Array.from(fileList) : []
    if (fileArray.length === 0) return
    const next: TypedBlock[] = []
    for (const file of fileArray) {
      const mime = file.type || "application/octet-stream"
      const isImg = mime.startsWith("image/")
      const isAudio = mime.startsWith("audio/")
      const isVideo = mime.startsWith("video/")
      const dataUrl = await new Promise<string>((resolve) => {
        const reader = new FileReader()
        reader.onload = () => resolve(String(reader.result || ""))
        reader.onerror = () => resolve("")
        reader.readAsDataURL(file)
      })
      const base64 = dataUrl.includes(",") ? dataUrl.slice(dataUrl.indexOf(",") + 1) : ""
      const blockType: TypedBlock["type"] = isImg
        ? "IMAGE"
        : isAudio
          ? "AUDIO"
          : isVideo
            ? "VIDEO"
            : "DOCUMENT"

      if (connected && base64) {
        try {
          const uploaded = await client.uploadFile({
            name: file.name || `attachment-${Date.now()}`,
            mimeType: mime,
            contentBase64: base64,
          })
          next.push({
            type: blockType,
            name: uploaded.name || file.name,
            mimeType: uploaded.mimeType || mime,
            path: uploaded.path,
            sizeBytes: uploaded.sizeBytes ?? file.size,
            url: isImg ? dataUrl || uploaded.url : uploaded.url,
          })
          continue
        } catch {
          // Graceful local fallback when offline or daemon lacks /files/upload
        }
      }

      next.push({
        type: blockType,
        name: file.name,
        mimeType: mime,
        sizeBytes: file.size,
        ...(isImg && dataUrl ? { url: dataUrl } : {}),
      })
    }
    if (next.length > 0) {
      setAttachments((prev) => [...prev, ...next])
    }
  }

  const resetWorkspaceScopedState = useCallback(
    (nextWorkspacePath?: string | null, nextWorkspaceName?: string) => {
      sessionDataEpochRef.current += 1
      unsubSseRef.current?.()
      unsubSseRef.current = null
      pendingOptRef.current = null
      if (nextWorkspacePath !== undefined) {
        setActiveWorkspacePath(nextWorkspacePath)
      }
      if (nextWorkspaceName) {
        setWorkspaceName(nextWorkspaceName)
      }
      setSessions([])
      setSessionsLoading(true)
      setInitialHydrating(true)
      setActiveSessionId(null)
      setActiveMinimapTurnId(null)
      setTurns([])
      setTrajectory([])
      setStats(EMPTY_STATS)
      setTodos([])
      setFiles([])
      setApprovals([])
      setQuestions([])
      setDeliverables([])
      setSelectedDeliverable(null)
      setPreviewFile(null)
      setQueuedPrompts([])
      setJobs({ jobs: [], runningCount: 0, totalCount: 0 })
      setTeamBoard(null)
      setAgentsSnapshot(null)
      setActiveGoal(null)
      setHarnessOverview(null)
      setAtFiles([])
      setSkills([])
      setPastedTexts([])
      setFilesDrawerOpen(false)
      setBusy(false)
      setCompacting(false)
      setExpandedCompactIds({})
    },
    [],
  )

  const handleSwitchNode = async (node: RemoteNodeConnection) => {
    if (node.isLocal) {
      client.setTarget(null)
    } else {
      client.setTarget(node.baseUrl, node.token)
    }
    setActiveNodeId(node.id)
    resetWorkspaceScopedState(client.getWorkspace())
    await connectDaemon()
    showToast(`控制目标已切换至 ${node.name}`)
  }

  const refreshHarnessOverview = async () => {
    if (!connected) return
    setHarnessLoading(true)
    try {
      setHarnessOverview(await client.getHarnessOverview())
    } catch {
      // ignore
    } finally {
      setHarnessLoading(false)
    }
  }

  const handleSwitchWorkspace = async (workspacePath: string) => {
    if (switchingWorkspacePath) return
    const matched = workspaces.find(
      (w) => w.workspace && w.workspace.toLowerCase() === workspacePath.toLowerCase(),
    )
    const fallbackName = workspacePath.split(/[\\/]/).filter(Boolean).pop() || workspacePath
    setSwitchingWorkspacePath(workspacePath)
    setHarnessLoading(true)
    setHarnessOverview(null)
    try {
      client.setWorkspace(workspacePath)
      resetWorkspaceScopedState(workspacePath, matched?.workspaceName || fallbackName)
      await connectDaemon()
    } finally {
      setSwitchingWorkspacePath(null)
      setHarnessLoading(false)
    }
  }

  const handleNewSession = async () => {
    sessionDataEpochRef.current += 1
    setNavPage("workbench")
    setWorkbenchTab("chat")
    setTurns([])
    setTrajectory([])
    setQuotedSnippets([])
    setMentionedFiles([])
    setPastedTexts([])
    setSideQuestionQuote(null)
    setSideQuestionTurns([])
    setCompacting(false)
    setExpandedCompactIds({})
    setInterruptedTurn(null)
    setCanRedo(false)
    if (!connected) return
    try {
      const snap = await client.clearSession()
      applySnapshot(snap)
      setSessions(await client.listSessions().catch(() => []))
    } catch (err) {
      showToast(err instanceof Error ? err.message : String(err))
    }
  }
  handleNewSessionRef.current = () => {
    void handleNewSession()
  }

  const handleResumeSession = async (sessionId: string) => {
    sessionDataEpochRef.current += 1
    setNavPage("workbench")
    setWorkbenchTab("chat")
    if (!connected) return
    try {
      const res = await client.resumeSession(sessionId)
      if (res.session.interruptedTurn === undefined) {
        setInterruptedTurn(null)
      }
      applySnapshot(res.session)
      void client
        .listCheckpoints()
        .then((cp) => setCanRedo(Boolean(cp.canRedo)))
        .catch(() => setCanRedo(false))
      const rawTurns = Array.isArray(res.turns) ? (res.turns as Array<Record<string, unknown>>) : []
      const mapped: ChatTurn[] = rawTurns.map((item, idx) => ({
        id: String(item.id || `hist-${idx}`),
        role:
          item.role === "user"
            ? "user"
            : item.role === "compact"
              ? "compact"
              : "assistant",
        text: String(item.text ?? item.content ?? ""),
        thinking: item.thinking ? String(item.thinking) : undefined,
        compact:
          item.role === "compact"
            ? extractCompactInfoFromRecord(
                (item.compact && typeof item.compact === "object"
                  ? (item.compact as Record<string, unknown>)
                  : item) as Record<string, unknown>,
                String(item.text ?? item.content ?? ""),
                String(item.id || `hist-${idx}`),
              )
            : undefined,
        tools: Array.isArray(item.tools) ? (item.tools as ChatTurn["tools"]) : undefined,
        error: item.error ? String(item.error) : undefined,
        timestamp: String(item.timestamp || ""),
      }))
      const traj = await client.getTrajectory().catch(() => null)
      if (traj) {
        const entries = traj.entries || []
        setTrajectory(entries)
        if (traj.stats) setStats(traj.stats)
        const hydrated = hydrateTurnsFromTrajectory(entries)
        const mappedUsers = mapped.filter((m) => m.role === "user")
        let uIdx = 0
        for (const h of hydrated) {
          if (h.role === "user") {
            const src = mappedUsers[uIdx++]
            if (
              src &&
              !splitContextInjections(h.text).cleanText.trim() &&
              splitContextInjections(src.text).cleanText.trim()
            ) {
              h.text = src.text
            }
          }
        }
        setTurns(hydrated.length > 0 ? hydrated : mapped)
      } else {
        setTurns(mapped)
      }
    } catch (err) {
      showToast(err instanceof Error ? err.message : String(err))
    }
  }

  const handleModeChange = async (nextMode: AgentMode) => {
    const currentKey = normalizeModeKey(mode)
    const targetKey = normalizeModeKey(nextMode)
    if (currentKey === targetKey) return

    const reqSeq = ++modeSwitchSeqRef.current
    setMode(targetKey)
    setModeSwitching(true)
    if (!connected) {
      setModeSwitching(false)
      return
    }
    try {
      const snap = await client.setMode(targetKey)
      // Ignore stale responses if user rapidly clicked another mode
      if (modeSwitchSeqRef.current !== reqSeq) return
      applySnapshot(snap, { syncBusy: false })
      if (targetKey === "harness") {
        void refreshHarnessOverview()
      }
      showToast(t("modes.switchedTo", { label: t(`modes.${targetKey}.label`) }))
    } catch (err) {
      if (modeSwitchSeqRef.current !== reqSeq) return
      showToast(err instanceof Error ? err.message : String(err))
    } finally {
      if (modeSwitchSeqRef.current === reqSeq) {
        setModeSwitching(false)
      }
    }
  }

  const handleUndo = async () => {
    if (!connected) return
    try {
      const res = await client.undoSession()
      if (res.session) applySnapshot(res.session)
      showToast(res.message || (res.undone ? "已撤销上一轮修改" : "没有可撤销的检查点"))
    } catch (err) {
      showToast(err instanceof Error ? err.message : String(err))
    }
  }

  const handleConfirmRewind = async () => {
    const target = rewindDialogTarget
    if (!target) return
    if (!connected) {
      showToast("当前未连接 AI4J Daemon，无法执行撤回")
      setRewindDialogTarget(null)
      return
    }
    setRewinding(true)
    sessionDataEpochRef.current += 1
    try {
      const res = await client.rewindSession(target.rawTurnId, rewindMode)
      if (res.session) {
        applySnapshot(res.session)
      }
      setCanRedo(Boolean(res.canRedo))

      const [traj, sessList] = await Promise.all([
        client.getTrajectory().catch(() => null),
        client.listSessions().catch(() => null),
      ])
      if (sessList) setSessions(sessList)
      if (traj) {
        const entries = traj.entries || []
        setTrajectory(entries)
        if (traj.stats) setStats(traj.stats)
        if (rewindMode !== "code_only") {
          setTurns(hydrateTurnsFromTrajectory(entries))
        }
      } else if (rewindMode !== "code_only") {
        setTurns((prev) => {
          const idx = prev.findIndex((item) => item.id === target.turnId)
          return idx >= 0 ? prev.slice(0, idx) : prev
        })
      }

      if (res.restoredUserText) {
        setComposerText(res.restoredUserText, "end")
        historyIndexRef.current = -1
        if (Array.isArray(res.restoredAttachments) && res.restoredAttachments.length > 0) {
          setAttachments(res.restoredAttachments)
        }
      }

      setRewindDialogTarget(null)
      const fileCount = Array.isArray(res.restoredFiles) ? res.restoredFiles.length : 0
      showToast(
        fileCount > 0
          ? `已撤回到该轮次（恢复 ${fileCount} 个文件）`
          : "已撤回到该轮次",
      )
    } catch (err) {
      showToast(err instanceof Error ? err.message : String(err))
    } finally {
      setRewinding(false)
    }
  }

  const handleRedo = async () => {
    if (!connected || redoing) return
    setRedoing(true)
    sessionDataEpochRef.current += 1
    try {
      const res = await client.redoSession()
      if (res.session) {
        applySnapshot(res.session)
      }
      const [traj, sessList, cp] = await Promise.all([
        client.getTrajectory().catch(() => null),
        client.listSessions().catch(() => null),
        client.listCheckpoints().catch(() => null),
      ])
      if (sessList) setSessions(sessList)
      if (traj) {
        const entries = traj.entries || []
        setTrajectory(entries)
        if (traj.stats) setStats(traj.stats)
        setTurns(hydrateTurnsFromTrajectory(entries))
      }
      setCanRedo(Boolean(cp?.canRedo))
      const fileCount = Array.isArray(res.restoredFiles) ? res.restoredFiles.length : 0
      showToast(
        res.redone
          ? fileCount > 0
            ? `已重做撤回的变更（恢复 ${fileCount} 个文件）`
            : "已重做撤回的变更"
          : "没有可重做的检查点",
      )
    } catch (err) {
      showToast(err instanceof Error ? err.message : String(err))
    } finally {
      setRedoing(false)
    }
  }

  const handleConfirmFork = async () => {
    const target = forkDialogTarget
    if (!target) return
    if (!connected) {
      showToast("当前未连接 AI4J Daemon，无法创建分叉会话")
      setForkDialogTarget(null)
      return
    }
    setForking(true)
    try {
      const res = await client.forkSession({
        fromTurnId: target.rawTurnId,
        createWorktree: forkCreateWorktree,
        title: forkTitle.trim() || undefined,
      })
      const [sessList, wsList] = await Promise.all([
        client.listSessions().catch(() => null),
        res.worktreePath ? client.listWorkspaces().catch(() => null) : Promise.resolve(null),
      ])
      if (sessList) setSessions(sessList)
      if (wsList) setWorkspaces(wsList)
      setForkDialogTarget(null)

      if (res.sessionId) {
        await handleResumeSession(res.sessionId)
      } else if (res.session) {
        applySnapshot(res.session)
      }
      showToast(
        res.worktreePath
          ? `已创建分叉会话并隔离 Worktree：${res.worktreePath}`
          : "已创建并切换至分叉会话",
      )
    } catch (err) {
      showToast(err instanceof Error ? err.message : String(err))
    } finally {
      setForking(false)
    }
  }

  const handleDismissInterruptedTurn = async () => {
    setInterruptedTurn(null)
    if (connected) {
      await client.dismissInterruptedTurn()
    }
  }

  const handleContinueInterruptedTurn = async () => {
    if (!interruptedTurn) return
    const promptText = `请继续完成刚才中断的任务：${interruptedTurn.userText}`
    setInterruptedTurn(null)
    if (connected) {
      void client.dismissInterruptedTurn()
    }
    await handleSend(promptText)
  }

  const activeApproval = approvals[0] ?? null
  const activeQuestion = activeApproval ? null : (questions[0] ?? null)
  const effectiveContextLimit = useMemo(
    () => Math.max(1024, activeModelMeta?.contextWindow || stats.contextLimit || 128000),
    [activeModelMeta?.contextWindow, stats.contextLimit],
  )
  const modeInfo = useMemo(() => {
    const k = normalizeModeKey(mode)
    return {
      label: t(`modes.${k}.label`),
      desc: t(`modes.${k}.desc`),
      icon: modeDisplay(k).icon,
    }
  }, [mode, t])
  const isEmptyLanding = navPage === "workbench" && workbenchTab === "chat" && turns.length === 0 && !busy
  const showWorkbenchTabs =
    navPage === "workbench" && (turns.length > 0 || trajectory.length > 0 || workbenchTab !== "chat")
  const showTelemetryFooter = turns.length > 0 || stats.turns > 0 || stats.totalTokens > 0
  const activeWorkspaceObj = useMemo(() => {
    return workspaces.find(
      (w) =>
        (activeWorkspacePath && w.workspace?.toLowerCase() === activeWorkspacePath.toLowerCase()) ||
        w.workspaceName === workspaceName,
    ) ?? null
  }, [activeWorkspacePath, workspaceName, workspaces])

  const activeWorkspaceBranch = activeWorkspaceObj?.branch || null
  const gitChangedFilesCount = Math.max(files.length, activeWorkspaceObj?.modifiedFiles?.length ?? 0)

  const sharedSlotProps = useMemo(
    () => ({
      session: {
        workspace: workspaceName,
        workspaceName,
        mode,
        planMode,
        busy,
        configured: connected,
        provider: config?.provider ?? "openai",
        protocol,
        model,
        contextTokens: stats.contextTokens,
        contextLimit: effectiveContextLimit,
        modifiedFiles: files,
        mcpServers: [],
        pendingApprovals: approvals,
      },
      stats,
      settings: settings?.values,
    }),
    [
      approvals,
      busy,
      config?.provider,
      connected,
      effectiveContextLimit,
      files,
      mode,
      model,
      planMode,
      protocol,
      settings?.values,
      stats,
      workspaceName,
    ],
  )

  const rightDockPluginTabs = useMemo<KeyedSlotEntry[]>(() => {
    const merged = new Map<string, KeyedSlotEntry>()
    for (const entry of slotRegistry.getKeyedEntries("rightbar.tab")) {
      merged.set(entry.key, entry)
    }
    for (const entry of slotRegistry.getKeyedEntries("rightdock.tab")) {
      merged.set(entry.key, entry)
    }
    return Array.from(merged.values()).sort((a, b) => a.order - b.order)
  }, [slotRegistry, slotRevision])

  useEffect(() => {
    if (!openTurnUsageId) return
    const onMouseDown = (e: MouseEvent) => {
      const target = e.target as HTMLElement | null
      if (!target?.closest("[data-turn-usage-popover]")) {
        setOpenTurnUsageId(null)
      }
    }
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === "Escape") setOpenTurnUsageId(null)
    }
    window.addEventListener("mousedown", onMouseDown)
    window.addEventListener("keydown", onKeyDown)
    return () => {
      window.removeEventListener("mousedown", onMouseDown)
      window.removeEventListener("keydown", onKeyDown)
    }
  }, [openTurnUsageId])

  const handleRemoveQueuedPrompt = useCallback(
    async (item: QueuedPromptItem) => {
      const remaining = queuedPrompts.filter((q) => q.id !== item.id)
      setQueuedPrompts(remaining)
      if (!connected) return
      try {
        const res = await client.removeQueuedPrompt(item.id)
        if (Array.isArray(res.queuedPrompts)) {
          setQueuedPrompts(res.queuedPrompts)
        }
      } catch {
        // Fallback for older daemon without /session/queue/remove
        try {
          await client.clearQueue()
          for (const rem of remaining) {
            await client.sendPrompt(rem.input, undefined, "queue")
          }
        } catch {
          // ignore fallback error
        }
      }
    },
    [client, connected, queuedPrompts],
  )

  const handleEditQueuedPrompt = useCallback(
    async (item: QueuedPromptItem) => {
      await handleRemoveQueuedPrompt(item)
      setComposerText(item.input, "end")
      historyIndexRef.current = -1
    },
    [handleRemoveQueuedPrompt, setComposerText],
  )

  const handleSteerQueuedPrompt = useCallback(
    async (item: QueuedPromptItem) => {
      if (!connected) return
      const remaining = queuedPrompts.filter((q) => q.id !== item.id)
      setQueuedPrompts(remaining)
      const appendOptimisticSteer = () => {
        const stamp = hhmm()
        setTurns((prev) => {
          let targetIdx = -1
          for (let i = prev.length - 1; i >= 0; i--) {
            if (prev[i].role === "assistant" && prev[i].streaming) {
              targetIdx = i
              break
            }
          }
          if (targetIdx < 0) {
            for (let i = prev.length - 1; i >= 0; i--) {
              if (prev[i].role === "assistant") {
                targetIdx = i
                break
              }
            }
          }
          if (targetIdx < 0) return prev
          const target = prev[targetIdx]
          const next = [...prev]
          next[targetIdx] = {
            ...target,
            timeline: appendTimelineSteer(target.timeline, item.input, target.id, stamp),
          }
          return next
        })
      }
      try {
        const res = await client.steerQueuedPrompt(item.id)
        if (Array.isArray(res.queuedPrompts)) {
          setQueuedPrompts(res.queuedPrompts)
        }
        appendOptimisticSteer()
        showToast("已立即插话并注入当前回合")
      } catch {
        // Fallback for older daemon without /session/queue/steer
        try {
          await client.clearQueue()
          await client.sendPrompt(item.input, [], "steer")
          appendOptimisticSteer()
          for (const rem of remaining) {
            void client.sendPrompt(rem.input, undefined, "queue").catch(() => {})
          }
          showToast("已立即插话并注入当前回合")
        } catch (err) {
          showToast(err instanceof Error ? err.message : String(err))
        }
      }
    },
    [client, connected, queuedPrompts, showToast],
  )

  const pickMentionedFile = (filePath: string) => {
    const isMcp = filePath.startsWith("mcp:")
    const basename = isMcp ? filePath : filePath.replace(/\\/g, "/").split("/").pop() || filePath
    composerRef.current?.insertTokenAtCaret(
      {
        id: `file-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`,
        kind: isMcp ? "mcp" : "file",
        label: basename,
        value: `@${filePath}`,
        path: isMcp ? undefined : filePath,
      },
      "@",
    )
    setAtFiles([])
  }

  const pickSlashCommand = (item: SlashCmdItem) => {
    if (item.source === "builtin") {
      if (item.cmd.endsWith(" ")) {
        setComposerText(item.cmd, "end")
      } else {
        clearComposer()
        void executeSlashCommand(item.cmd)
      }
    } else if (item.source === "skill" || item.source === "mcp") {
      // Insert crisp inline Skill / MCP pill directly at caret & immediately close popup
      const normalizedCmd = item.cmd.trim()
      const displayName = normalizedCmd.replace(/^\//, "")
      composerRef.current?.insertTokenAtCaret(
        {
          id: `sk-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`,
          kind: item.source === "mcp" ? "mcp" : "skill",
          label: displayName,
          value: normalizedCmd,
          desc: item.desc,
          path: item.skillPath,
        },
        "/",
      )
    } else {
      // Plugin commands insert inline with trailing space so popup closes immediately
      composerRef.current?.removeTriggerBeforeCaret("/")
      const cur = composerRef.current?.getSnapshot().inlineText ?? ""
      setComposerText(`${cur}${item.cmd.trim()} `, "end")
    }
  }

  const hasComposerPayload =
    Boolean(input.trim()) ||
    inlineTokens.length > 0 ||
    selectedSkills.length > 0 ||
    attachments.length > 0 ||
    quotedSnippets.length > 0 ||
    mentionedFiles.length > 0 ||
    pastedTexts.length > 0

  const handleComposerPaste = (e: React.ClipboardEvent<HTMLDivElement>) => {
    const dt = e.clipboardData
    if (!dt) return
    const pastedFiles: File[] = []
    if (dt.files && dt.files.length > 0) {
      pastedFiles.push(...Array.from(dt.files))
    } else if (dt.items && dt.items.length > 0) {
      for (const item of Array.from(dt.items)) {
        if (item.kind === "file") {
          const f = item.getAsFile()
          if (f) pastedFiles.push(f)
        }
      }
    }
    if (pastedFiles.length > 0) {
      e.preventDefault()
      void handleFilePick(pastedFiles)
      return
    }
    const plainText = dt.getData("text/plain")
    if (plainText && plainText.length > 500) {
      e.preventDefault()
      setPastedTexts((prev) => [
        ...prev,
        { id: `paste-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`, text: plainText },
      ])
    }
  }

  const composerCardElement = (
    <div
      onDragEnter={(e) => {
        if (!e.dataTransfer?.types?.includes("Files")) return
        e.preventDefault()
        composerDragDepthRef.current += 1
        setIsDragOverComposer(true)
      }}
      onDragOver={(e) => {
        if (!e.dataTransfer?.types?.includes("Files")) return
        e.preventDefault()
        e.dataTransfer.dropEffect = "copy"
      }}
      onDragLeave={(e) => {
        if (!e.dataTransfer?.types?.includes("Files")) return
        e.preventDefault()
        composerDragDepthRef.current = Math.max(0, composerDragDepthRef.current - 1)
        if (composerDragDepthRef.current === 0) {
          setIsDragOverComposer(false)
        }
      }}
      onDrop={(e) => {
        e.preventDefault()
        composerDragDepthRef.current = 0
        setIsDragOverComposer(false)
        if (e.dataTransfer?.files && e.dataTransfer.files.length > 0) {
          void handleFilePick(e.dataTransfer.files)
        }
      }}
      className={cn(
        "relative w-full rounded-2xl border bg-white px-3.5 pt-3 pb-2.5 shadow-[0_2px_16px_rgba(15,23,42,0.05)] transition-all focus-within:border-blue-400/75 focus-within:ring-4 focus-within:ring-blue-500/8 dark:bg-[#161619] dark:shadow-none",
        isDragOverComposer
          ? "border-blue-500 bg-blue-50/35 ring-4 ring-blue-500/20 dark:border-blue-400 dark:bg-blue-500/10"
          : "border-zinc-200/90 dark:border-zinc-800",
      )}
    >
      {isDragOverComposer && (
        <div className="pointer-events-none absolute inset-0 z-30 flex items-center justify-center rounded-2xl border-2 border-dashed border-blue-400/90 bg-blue-50/75 text-[12.5px] font-medium text-blue-700 backdrop-blur-[1px] dark:border-blue-500/80 dark:bg-blue-950/70 dark:text-blue-200">
          {t("composer.dropFilesHint")}
        </div>
      )}

      {/* Unified 3-Section `/` Slash Command Autocomplete Popup (Built-in + Skills + MCP) */}
      {slashQuery !== null && (
        <SlashCommandPopup
          query={slashQuery}
          items={filteredSlashCmds}
          activeIndex={Math.min(popupIndex, Math.max(0, filteredSlashCmds.length - 1))}
          onHoverIndex={setPopupIndex}
          onPick={pickSlashCommand}
        />
      )}

      {/* Rich `@` Workspace File + MCP Resource Mention Autocomplete Popup */}
      {atToken !== null && (
        <FileMentionPopup
          token={atToken}
          files={atFiles}
          mcpResources={atMcpResources}
          loading={atLoading}
          activeIndex={Math.min(
            popupIndex,
            Math.max(0, atFiles.length + atMcpResources.length - 1),
          )}
          onHoverIndex={setPopupIndex}
          onPick={pickMentionedFile}
        />
      )}

      {/* Unified Context Chip Tray (/ Skills + @ files + Quoted Snippets + Folded Pastes + Rich Attachments) */}
      <ComposerContextTray
        selectedSkills={selectedSkills}
        mentionedFiles={mentionedFiles}
        quotes={quotedSnippets}
        pastedTexts={pastedTexts}
        attachments={attachments}
        onOpenFile={(fp) => void handleOpenWorkspaceFile(fp)}
        onRemoveSkill={(cmd) =>
          setSelectedSkills((prev) => prev.filter((item) => item.cmd !== cmd))
        }
        onRemoveMentionedFile={(fp) =>
          setMentionedFiles((prev) => prev.filter((item) => item !== fp))
        }
        onRemoveQuote={(id) => setQuotedSnippets((prev) => prev.filter((q) => q.id !== id))}
        onSendQuoteToSideQuestion={(q) => {
          setQuotedSnippets((prev) => prev.filter((item) => item.id !== q.id))
          handleOpenSideQuestion(q.text)
        }}
        onRemovePastedText={(id) => setPastedTexts((prev) => prev.filter((p) => p.id !== id))}
        onRemoveAttachment={(idx) => setAttachments((prev) => prev.filter((_, i) => i !== idx))}
        onPreviewImage={(img) =>
          setLightboxImage({
            src: img.src,
            name: img.name,
            path: img.path,
          })
        }
      />

      <InlineTokenComposer
        ref={composerRef}
        minRows={isEmptyLanding ? 2 : 1}
        onPaste={handleComposerPaste}
        onOpenFile={(fp) => void handleOpenWorkspaceFile(fp)}
        onSendQuoteToSideQuestion={(q) => handleOpenSideQuestion(q.text)}
        onSnapshotChange={(snap: InlineComposerSnapshot) => {
          historyIndexRef.current = -1
          setInput(snap.inlineText)
          setTextBeforeCaret(snap.textBeforeCaret)
          setInlineTokens(snap.tokens)
        }}
        onKeyDown={(e) => {
          const atPopupLen = atFiles.length + atMcpResources.length
          const activePopupLen =
            slashQuery !== null
              ? filteredSlashCmds.length
              : atToken !== null
                ? atPopupLen
                : 0
          if (activePopupLen > 0) {
            if (e.key === "ArrowDown") {
              e.preventDefault()
              setPopupIndex((i) => (i + 1) % activePopupLen)
              return
            }
            if (e.key === "ArrowUp") {
              e.preventDefault()
              setPopupIndex((i) => (i - 1 + activePopupLen) % activePopupLen)
              return
            }
            if (e.key === "Escape") {
              e.preventDefault()
              setAtFiles([])
              if (slashQuery !== null) {
                composerRef.current?.removeTriggerBeforeCaret("/")
              } else if (atToken !== null) {
                composerRef.current?.removeTriggerBeforeCaret("@")
              }
              return
            }
            if (e.key === "Tab" || (e.key === "Enter" && !e.shiftKey)) {
              e.preventDefault()
              if (slashQuery !== null && filteredSlashCmds.length > 0) {
                pickSlashCommand(
                  filteredSlashCmds[Math.min(popupIndex, filteredSlashCmds.length - 1)],
                )
              } else if (atToken !== null && atPopupLen > 0) {
                const clamped = Math.min(popupIndex, atPopupLen - 1)
                if (clamped < atFiles.length) {
                  pickMentionedFile(atFiles[clamped].path)
                } else {
                  const res = atMcpResources[clamped - atFiles.length]
                  if (res) pickMentionedFile(`mcp:${res.name}`)
                }
              }
              return
            }
          } else if (!e.metaKey && !e.ctrlKey && !e.altKey && !e.shiftKey) {
            const hist = promptHistoryRef.current
            if (e.key === "ArrowUp" && hist.length > 0) {
              const atStart = composerRef.current?.isCaretAtStart() ?? false
              const onFirstLine = composerRef.current?.isCaretOnFirstLine() ?? true
              if (input === "" || atStart || (historyIndexRef.current !== -1 && onFirstLine)) {
                e.preventDefault()
                if (historyIndexRef.current === -1) {
                  liveDraftRef.current = input
                  historyIndexRef.current = hist.length - 1
                } else if (historyIndexRef.current > 0) {
                  historyIndexRef.current -= 1
                }
                const nextVal = hist[historyIndexRef.current] ?? ""
                setComposerText(nextVal, "start")
                return
              }
            } else if (e.key === "ArrowDown" && historyIndexRef.current !== -1) {
              const onLastLine = composerRef.current?.isCaretOnLastLine() ?? true
              if (onLastLine) {
                e.preventDefault()
                if (historyIndexRef.current < hist.length - 1) {
                  historyIndexRef.current += 1
                  const nextVal = hist[historyIndexRef.current] ?? ""
                  setComposerText(nextVal, "end")
                } else {
                  historyIndexRef.current = -1
                  const draft = liveDraftRef.current
                  setComposerText(draft, "end")
                }
                return
              }
            }
          }
          if (e.key === "Enter" && !e.shiftKey) {
            e.preventDefault()
            void handleSend()
          }
        }}
        placeholder={
          planMode
            ? t("composer.placeholderPlan")
            : busy
              ? t("composer.placeholderBusy")
              : isEmptyLanding
                ? t("composer.placeholderLanding")
                : t("composer.placeholderDefault")
        }
      />

      <div className="mt-2 flex items-center justify-between gap-2">
        <div className="flex shrink-0 items-center gap-1">
          <input
            ref={fileInputRef}
            type="file"
            multiple
            className="hidden"
            onChange={(e) => {
              void handleFilePick(e.target.files)
              e.target.value = ""
            }}
          />

          <ComposerPlusMenu
            planMode={planMode}
            onAttachClick={() => fileInputRef.current?.click()}
            onTogglePlanMode={() => void handleTogglePlanMode(!planMode)}
            onOpenRightDock={() => {
              setRightDockTab("files")
              setRightDockOpen(true)
            }}
          />

          <PermissionDropdownButton
            approvalMode={approvalMode}
            onSelectApprovalMode={(next) => void handleApprovalModeChange(next)}
          />

          {!isEmptyLanding && (
            <ModeDropdownButton
              mode={mode}
              switching={modeSwitching}
              side="top"
              onSelectMode={(m) => void handleModeChange(m)}
            />
          )}

          {planMode && (
            <button
              type="button"
              onClick={() => void handleTogglePlanMode(false)}
              title={t("composer.planActiveTooltip")}
              className="group inline-flex h-6 shrink-0 items-center gap-1 rounded-full bg-blue-50 px-2 text-[11.5px] font-medium text-blue-700 transition-colors hover:bg-blue-100 dark:bg-blue-500/16 dark:text-blue-300 cursor-pointer"
            >
              <Compass className="h-3 w-3 group-hover:hidden" />
              <X className="hidden h-3 w-3 group-hover:inline" />
              <span>{t("composer.planActiveChip")}</span>
            </button>
          )}

          {/* Plugin-contributed `composer.actions` list slot */}
          <SlotListView
            registry={slotRegistry}
            slotId="composer.actions"
            props={sharedSlotProps}
            compact
            onDisablePlugin={handleDisablePlugin}
          />
        </div>

        <div className="relative flex min-w-0 items-center gap-2">
          <ModelConfigPopover
            open={effortMenuOpen}
            onToggle={() => setEffortMenuOpen((v) => !v)}
            onClose={() => setEffortMenuOpen(false)}
            model={model}
            protocol={protocol}
            reasoningEffort={reasoningEffort}
            config={config}
            activeModelMeta={activeModelMeta}
            catalog={modelCatalog}
            onCatalogSynced={(items) => {
              setModelCatalog(items)
              const matched = findModelDescriptor(items, model)
              if (matched) setActiveModelMeta(matched)
            }}
            teamCollaborationEnabled={teamCollaborationEnabled}
            onToggleTeamCollaboration={(next) => void handleToggleTeamCollaboration(next)}
            onSetReasoning={(lvl) => void handleSetReasoning(lvl)}
            onFetchModels={(inp) => client.fetchModels(inp)}
            onSelectModel={async (inp) => {
              const res = await client.saveProvider({
                ...inp,
                ...(reasoningEffort && reasoningEffort !== "default"
                  ? { reasoningEffort }
                  : {}),
              })
              setConfig(res.config)
              applySnapshot(res.session, { syncBusy: false })
              try {
                localStorage.setItem("ai4j-studio-last-model", inp.model)
              } catch {
                // ignore storage errors
              }
              const matched = findModelDescriptor(modelCatalog, inp.model)
              if (matched) {
                setActiveModelMeta(matched)
              }
              showToast(`已切换模型至 ${inp.model}`)
            }}
            onOpenModelsPage={() => setNavPage("models")}
          />

          {busy ? (
            <div className="flex shrink-0 items-center gap-1.5">
              <button
                type="button"
                disabled={!hasComposerPayload}
                onClick={() => void handleSend()}
                className="flex h-8 w-8 shrink-0 items-center justify-center rounded-full bg-blue-600 text-white shadow-xs transition-all hover:bg-blue-700 active:scale-95 disabled:bg-zinc-200 disabled:text-zinc-400 dark:disabled:bg-zinc-800 dark:disabled:text-zinc-600 cursor-pointer"
                title={`${t("composer.enqueue")} (Enter)`}
              >
                <ArrowUp className="h-4 w-4" />
              </button>
              <button
                type="button"
                onClick={() => void client.abort()}
                className="flex h-8 w-8 shrink-0 items-center justify-center rounded-full border border-rose-200 bg-rose-50 text-rose-600 shadow-2xs transition-all hover:bg-rose-100 active:scale-95 dark:border-rose-900/70 dark:bg-rose-500/16 dark:text-rose-400 dark:hover:bg-rose-900/60 cursor-pointer"
                title={`${t("composer.stop")} (Esc Esc)`}
              >
                <Square className="h-3.5 w-3.5 fill-current" />
              </button>
            </div>
          ) : (
            <button
              type="button"
              disabled={!hasComposerPayload}
              onClick={() => void handleSend()}
              className="flex h-8 w-8 shrink-0 items-center justify-center rounded-full bg-blue-600 text-white shadow-xs transition-all hover:bg-blue-700 active:scale-95 disabled:bg-zinc-200 disabled:text-zinc-400 dark:disabled:bg-zinc-800 dark:disabled:text-zinc-600 cursor-pointer"
              title={`${t("composer.send")} (Enter)`}
            >
              <ArrowUp className="h-4 w-4" />
            </button>
          )}
        </div>
      </div>
    </div>
  )

  const leftSidebarElement = (
    <LeftSidebar
      open={isMobileViewport ? true : sidebarOpen}
      width={isMobileViewport ? 272 : leftSidebarPane.size}
      dragging={leftSidebarPane.dragging}
      onToggleOpen={() => {
        if (isMobileViewport) {
          setMobileDrawerOpen(false)
        } else {
          setSidebarOpen((v) => !v)
        }
      }}
      brandSlot={
        <SlotSingleView
          registry={slotRegistry}
          slotId="sidebar.brand"
          props={sharedSlotProps}
          compact
          onDisablePlugin={handleDisablePlugin}
          fallback={
            <div className="flex min-w-0 items-center gap-2">
              <BrandMark />
              <span className="truncate text-[14.5px] font-semibold tracking-tight text-zinc-900 dark:text-zinc-100">
                AI4J Studio
              </span>
              <Badge
                variant="dark"
                className="max-w-[74px] shrink-0 truncate px-1.5 py-[2px] text-[9.5px] font-semibold tracking-wide"
              >
                {modeInfo.label}
              </Badge>
            </div>
          }
        />
      }
      brandMarkOnly={<BrandMark />}
      navPage={navPage}
      workbenchTab={workbenchTab}
      onSelectNav={(page, tab) => {
        setNavPage(page)
        if (tab) setWorkbenchTab(tab)
        else if (page === "workbench") setWorkbenchTab("chat")
        if (page === "harness") void refreshHarnessOverview()
        if (isMobileViewport) setMobileDrawerOpen(false)
      }}
      pluginMainPanels={slotRegistry.getKeyedEntries("main.panel")}
      enabledPluginCount={plugins.filter((p) => p.enabled).length}
      harnessAlertCount={
        harnessOverview
          ? (harnessOverview.escalations?.filter((e) => e.status === "OPEN").length ?? 0) +
            (harnessOverview.decisions?.filter((d) => d.status === "PROPOSED").length ?? 0) +
            (harnessOverview.tasks?.filter((t) => t.status === "IN_REVIEW").length ?? 0)
          : 0
      }
      workspaceName={workspaceName}
      workspacePath={activeWorkspacePath}
      switchingWorkspacePath={switchingWorkspacePath}
      workspaces={workspaces}
      sessions={sessions}
      sessionsLoading={sessionsLoading}
      activeSessionId={activeSessionId}
      activeSessionBusy={busy}
      activePendingApprovalCount={approvals.length}
      activePendingQuestionCount={questions.length}
      connected={connected}
      theme={theme}
      onToggleTheme={handleToggleTheme}
      onNewSession={() => {
        if (isMobileViewport) setMobileDrawerOpen(false)
        void handleNewSession()
      }}
      onRefresh={() => void connectDaemon()}
      onSwitchWorkspace={(wsPath) => {
        if (isMobileViewport) setMobileDrawerOpen(false)
        void handleSwitchWorkspace(wsPath)
      }}
      onOpenCreateWorkspace={() => {
        if (isMobileViewport) setMobileDrawerOpen(false)
        setCreateWorkspaceOpen(true)
      }}
      onRemoveWorkspace={async (wsPath) => {
        try {
          const list = await client.removeWorkspace(wsPath)
          setWorkspaces(list)
          showToast("已移除工作区")
        } catch (err) {
          showToast(err instanceof Error ? err.message : String(err))
        }
      }}
      onResumeSession={(sid) => {
        if (isMobileViewport) setMobileDrawerOpen(false)
        void handleResumeSession(sid)
      }}
      onRenameSession={async (sid, title) => {
        try {
          const list = await client.renameSession(sid, title)
          setSessions(list)
          showToast("已重命名会话")
        } catch (err) {
          showToast(err instanceof Error ? err.message : String(err))
        }
      }}
      onPinSession={async (sid, pinned) => {
        try {
          const list = await client.pinSession(sid, pinned)
          setSessions(list)
          showToast(pinned ? "已置顶会话" : "已取消置顶")
        } catch (err) {
          showToast(err instanceof Error ? err.message : String(err))
        }
      }}
      onArchiveSession={async (sid, archived) => {
        try {
          const list = await client.archiveSession(sid, archived)
          setSessions(list)
          showToast(archived ? "已归档会话" : "已取消归档")
        } catch (err) {
          showToast(err instanceof Error ? err.message : String(err))
        }
      }}
      onAutoTitleSession={async (sid) => {
        try {
          await client.autoTitleSession(sid)
          showToast("正在由模型自动生成标题...")
        } catch (err) {
          showToast(err instanceof Error ? err.message : String(err))
        }
      }}
      onDeleteSession={(sid) => handleDeleteSession(sid)}
      onCopySessionId={(sid) => {
        void navigator.clipboard?.writeText(sid)
        showToast(`已复制 Session ID: ${sid.slice(0, 12)}…`)
      }}
    />
  )

  return (
    <GitHubPreviewProvider client={client} workspace={activeWorkspacePath}>
    <SlotHocView
      registry={slotRegistry}
      slotId="app.shell"
      props={sharedSlotProps}
      onDisablePlugin={handleDisablePlugin}
    >
    <div className="relative flex h-[100dvh] w-screen overflow-hidden bg-white text-zinc-900 dark:bg-[#0C0C0E] dark:text-zinc-100">
      {/* FULL-SCREEN INITIAL LAUNCH SPLASH (first cold boot only; never blocks workspace switching) */}
      {appBooting && (
        <div
          role="status"
          aria-live="polite"
          className="fixed inset-0 z-[100] flex flex-col items-center justify-center bg-white/98 backdrop-blur-xs transition-opacity dark:bg-[#0C0C0E]/98"
        >
          <div className="flex flex-col items-center gap-4">
            <div className="flex h-14 w-14 items-center justify-center rounded-2xl border border-zinc-200/85 bg-[#FAFAFB] shadow-xs dark:border-zinc-800 dark:bg-[#161619]">
              <BrandMark className="h-8 w-8 animate-pulse" />
            </div>
            <div className="flex flex-col items-center gap-1.5">
              <span className="text-[17px] font-semibold tracking-tight text-zinc-900 dark:text-zinc-100">
                AI4J Studio
              </span>
              <div className="flex items-center gap-2 text-[12.5px] text-zinc-500 dark:text-zinc-400">
                <Loader2 className="h-3.5 w-3.5 animate-spin text-zinc-400" />
                <span>{t("chat.syncingWorkspace")}</span>
              </div>
            </div>
          </div>
        </div>
      )}
      {/* LEFT SIDEBAR — Desktop resizable rail (>=640px) or Slide-over Drawer Overlay (<640px mobile portrait) */}
      {navPage !== "harness" && !isMobileViewport && (
        <>
          {leftSidebarElement}
          {sidebarOpen && (
            <ResizeHandle
              edge="grow-right"
              currentSize={leftSidebarPane.size}
              minSize={200}
              maxSize={maxLeftSidebarWidth}
              onResize={leftSidebarPane.setSize}
              onReset={leftSidebarPane.resetSize}
              onDraggingChange={leftSidebarPane.setDragging}
            />
          )}
        </>
      )}
      {navPage !== "harness" && isMobileViewport && mobileDrawerOpen && (
        <div
          className="fixed inset-0 z-50 flex"
          role="dialog"
          aria-modal="true"
          aria-label={t("mobile.openMenu")}
        >
          <div
            className="fixed inset-0 bg-black/45 backdrop-blur-[1px] transition-opacity"
            onClick={() => setMobileDrawerOpen(false)}
          />
          <div className="relative z-10 flex h-full max-w-[85vw] shadow-2xl">
            {leftSidebarElement}
          </div>
        </div>
      )}

      {/* MAIN WORKBENCH */}
      <main className="relative flex min-w-0 flex-1 flex-col overflow-hidden bg-white dark:bg-[#0C0C0E]">
        {/* Non-blocking subtle top progress bar when switching workspaces */}
        {switchingWorkspacePath && (
          <div
            role="status"
            aria-label={t("chat.syncingWorkspace")}
            className="pointer-events-none absolute inset-x-0 top-0 z-30 h-[2px] overflow-hidden bg-blue-500/15"
          >
            <div className="h-full w-1/2 animate-pulse rounded-full bg-gradient-to-r from-transparent via-blue-500 to-transparent" />
          </div>
        )}
        <WorkbenchHeader
          navPage={navPage}
          workbenchTab={workbenchTab}
          showWorkbenchTabs={showWorkbenchTabs}
          isEmptyLanding={isEmptyLanding}
          isMobileViewport={isMobileViewport}
          isMac={isMac}
          workspaceName={workspaceName}
          hasPairedDeviceToken={hasPairedDeviceToken}
          modeInfo={modeInfo}
          agentsSnapshot={agentsSnapshot}
          jobs={jobs}
          files={files}
          deliverables={deliverables}
          activeGoal={activeGoal}
          enabledPluginCount={plugins.filter((p) => p.enabled).length}
          turnsCount={turns.length}
          trajectoryCount={trajectory.length}
          pluginConversationViews={slotRegistry.getKeyedEntries("conversation.view")}
          rightDockOpen={rightDockOpen}
          rightDockTab={rightDockTab}
          filesDrawerOpen={filesDrawerOpen}
          overviewPopoverOpen={overviewPopoverOpen}
          daemonReconnect={daemonReconnect}
          connectError={connectError}
          onOpenMobileDrawer={() => setMobileDrawerOpen(true)}
          onSelectNavPage={setNavPage}
          onSelectWorkbenchTab={setWorkbenchTab}
          onOpenRightDockTab={(tab) => {
            setRightDockTab(tab)
            setRightDockOpen(true)
          }}
          onToggleRightDock={() => setRightDockOpen((v) => !v)}
          onToggleFilesDrawer={() => setFilesDrawerOpen((v) => !v)}
          onCloseFilesDrawer={() => setFilesDrawerOpen(false)}
          onSetOverviewPopoverOpen={setOverviewPopoverOpen}
          onReconnectDaemon={() => void connectDaemon()}
          onExportMarkdown={() => void exportConversationMarkdown()}
          onOpenCommandPalette={() => setCommandPaletteOpen(true)}
          onUndo={() => void handleUndo()}
          onSelectDeliverable={setSelectedDeliverable}
          onFocusGoal={() => {
            setNavPage("workbench")
            setWorkbenchTab("chat")
            setGoalDraft(activeGoal?.title ?? "")
            setGoalEditing(true)
          }}
        />

        {/* PAGE CONTENT */}
        <Suspense
          fallback={
            <div className="flex flex-1 items-center justify-center text-[12.5px] text-zinc-400">
              {t("common.loading")}
            </div>
          }
        >
        {navPage.startsWith("plugin:") && slotRegistry.getKeyed("main.panel", navPage.slice(7)) ? (
          <div className="min-h-0 flex-1 overflow-y-auto p-6">
            <SlotKeyedView
              entry={slotRegistry.getKeyed("main.panel", navPage.slice(7))}
              slotId="main.panel"
              props={sharedSlotProps}
              onDisablePlugin={handleDisablePlugin}
            />
          </div>
        ) : navPage === "settings" ? (
          <SettingsView
            client={client}
            connected={connected}
            settings={settings}
            webConfig={webConfig}
            desktopNotificationsEnabled={desktopNotificationsEnabled}
            onToggleDesktopNotifications={handleToggleDesktopNotifications}
            onUpdateSection={handleUpdateSettingsSection}
            onOpenModels={() => setNavPage("models")}
            onToast={showToast}
            autoCheckUpdateToken={updateCheckToken}
            onConsumeUpdateCheckToken={() => setUpdateCheckToken(0)}
          />
        ) : navPage === "memory" ? (
          <MemoryView
            client={client}
            connected={connected}
            workspaceName={workspaceName}
            activeSessionId={activeSessionId}
            onToast={showToast}
          />
        ) : navPage === "harness" ? (
          <HarnessView
            client={client}
            overview={harnessOverview}
            loading={harnessLoading}
            activeNodeId={activeNodeId}
            workspaceName={workspaceName}
            workspacePath={activeWorkspacePath ?? undefined}
            workspaces={workspaces}
            providerConfig={config}
            activeModel={model}
            theme={theme}
            onToggleTheme={handleToggleTheme}
            onOpenCommandPalette={() => setCommandPaletteOpen(true)}
            onBackToChat={() => setNavPage("workbench")}
            onOpenModels={() => setNavPage("models")}
            onOpenSettings={() => setNavPage("settings")}
            onSwitchWorkspace={handleSwitchWorkspace}
            onRefresh={refreshHarnessOverview}
            onSwitchNode={handleSwitchNode}
            onSwitchToHarnessChat={(taskPrompt) => {
              setNavPage("workbench")
              setWorkbenchTab("chat")
              void handleModeChange("harness")
              if (taskPrompt) {
                setComposerText(taskPrompt, "end")
              }
            }}
            onOpenFile={(p, opts) => {
              setNavPage("workbench")
              setWorkbenchTab("chat")
              void handleOpenWorkspaceFile(p, opts)
            }}
            onToast={showToast}
          />
        ) : navPage === "models" ? (
          <ModelsView
            config={config}
            activeModel={model}
            activeProtocol={protocol}
            activeEffort={reasoningEffort}
            onFetchModels={async (inp) => {
              const res = await client.fetchModels(inp)
              if (Array.isArray(res.items) && res.items.length > 0) {
                setModelCatalog(res.items)
              }
              return res
            }}
            onSelectModel={async (inp) => {
              const res = await client.saveProvider(inp)
              setConfig(res.config)
              applySnapshot(res.session, { syncBusy: false })
              const matched = findModelDescriptor(modelCatalog, inp.model)
              if (matched) setActiveModelMeta(matched)
              showToast(`已切换模型至 ${inp.model}`)
            }}
          />
        ) : navPage === "plugins" ? (
          <PluginsView
            plugins={plugins}
            marketplace={marketplace}
            pluginsDir={pluginsDir}
            mcpGateway={mcpGateway}
            registrySources={registrySources}
            registryCatalog={registryCatalog}
            onAddRegistry={async (url, name) => {
              const res = await client.mutatePluginRegistries({
                action: "add",
                url,
                ...(name ? { name } : {}),
              })
              setRegistrySources(res.sources)
              setRegistryCatalog(res.catalog)
              showToast(`已添加插件源 ${name || url}`)
            }}
            onRemoveRegistry={async (id) => {
              const res = await client.mutatePluginRegistries({ action: "remove", id })
              setRegistrySources(res.sources)
              setRegistryCatalog(res.catalog)
              showToast(`已移除插件源 ${id}`)
            }}
            onRefreshRegistries={async (id) => {
              const res = await client.mutatePluginRegistries({
                action: "refresh",
                ...(id ? { id } : {}),
              })
              setRegistrySources(res.sources)
              setRegistryCatalog(res.catalog)
              showToast("插件源目录已刷新")
            }}
            onToggle={async (id, en) => {
              applyPlugins(await client.togglePlugin(id, en))
              showToast(en ? `已启用插件 ${id}` : `已停用插件 ${id}`)
            }}
            onInstall={async (src) => {
              applyPlugins(await client.installPlugin(src))
              const refreshedReg = await client.listPluginRegistries().catch(() => null)
              if (refreshedReg) {
                setRegistrySources(refreshedReg.sources)
                setRegistryCatalog(refreshedReg.catalog)
              }
              showToast(`已安装插件 ${src}`)
            }}
            onUpdate={async (id) => {
              applyPlugins(await client.updatePlugin(id))
              showToast(`已更新插件 ${id}`)
            }}
            onRemove={async (id) => {
              applyPlugins(await client.removePlugin(id))
              showToast(`已卸载插件 ${id}`)
            }}
            onReload={async () => {
              applyPlugins(await client.reloadPlugins())
              const [refreshedMcp, refreshedSkills, refreshedReg] = await Promise.all([
                client.getMcpGateway().catch(() => null),
                client.getSkills().catch(() => null),
                client.listPluginRegistries().catch(() => null),
              ])
              if (refreshedMcp) setMcpGateway(refreshedMcp)
              if (refreshedSkills) setSkills(refreshedSkills)
              if (refreshedReg) {
                setRegistrySources(refreshedReg.sources)
                setRegistryCatalog(refreshedReg.catalog)
              }
              showToast("全局插件与 MCP 状态已刷新")
            }}
            onToggleMcp={async (server, en) => {
              const snap = await client.toggleMcpServer(server, en)
              setMcpGateway(snap)
              showToast(en ? `已启用 ${server}` : `已停用 ${server}`)
            }}
            onResetMcpGateway={async () => {
              const snap = await client.resetMcpGateway()
              setMcpGateway(snap)
              showToast("已重新连接 MCP 服务")
            }}
            onChangeMcpMode={async (nextMode) => {
              const snap = await client.setMcpToolMode(nextMode)
              setMcpGateway(snap)
              showToast(nextMode === "gateway" ? "已切换为网关按需模式" : "已切换为全量直连模式")
            }}
            onSaveMcpServer={async (payload) => {
              const snap = await client.saveMcpServer(payload)
              setMcpGateway(snap)
              showToast(payload.json ? "已导入 MCP 服务器配置" : `已保存 MCP: ${payload.name}`)
            }}
            onDeleteMcpServer={async (server) => {
              const snap = await client.deleteMcpServer(server)
              setMcpGateway(snap)
              showToast(`已删除 MCP: ${server}`)
            }}
            onRefreshMcpGateway={async () => {
              const snap = await client.getMcpGateway().catch(() => null)
              if (snap) setMcpGateway(snap)
            }}
            onEnterCreatorMode={() => {
              setNavPage("workbench")
              setWorkbenchTab("chat")
              void handleModeChange("creator")
            }}
          />
        ) : workbenchTab === "trajectory" ? (
          <TrajectoryView entries={trajectory} />
        ) : workbenchTab === "stats" ? (
          <StatsView
            stats={stats}
            model={model}
            sessions={sessions}
            activeSessionId={activeSessionId}
            workspaceName={workspaceName}
            contextLimit={effectiveContextLimit}
            compacting={compacting}
            fetchHeatmap={(days) => client.getStatsHeatmap(days)}
            onCompact={() => void handleCompact()}
            onOpenTrajectory={() => setWorkbenchTab("trajectory")}
            onResumeSession={(sid) => void handleResumeSession(sid)}
            onRefreshModelMeta={() => void handleRefreshModelMeta()}
          />
        ) : workbenchTab.startsWith("plugin:") &&
          slotRegistry.getKeyed("conversation.view", workbenchTab.slice(7)) ? (
          <div className="min-h-0 flex-1 overflow-y-auto p-6">
            <SlotKeyedView
              entry={slotRegistry.getKeyed("conversation.view", workbenchTab.slice(7))}
              slotId="conversation.view"
              props={sharedSlotProps}
              onDisablePlugin={handleDisablePlugin}
            />
          </div>
        ) : (
          /* CHAT CANVAS + FLOATING COMPOSER + OPTIONAL RIGHT MULTI-AGENT DRAWER */
          <div className="flex min-h-0 flex-1 overflow-hidden">
          <div className="flex min-h-0 min-w-0 flex-1 flex-col">
            {((harnessOverview?.stats.awaitingRuling ?? 0) > 0 && closeoutSettings?.profile === "strict") && (
              <div className="flex flex-wrap items-center justify-between gap-2 border-b border-amber-200/70 bg-amber-50/55 px-6 py-1.5 text-[12px] dark:border-amber-900/50 dark:bg-amber-500/12">
                <div className="flex flex-wrap items-center gap-2 text-amber-900 dark:text-amber-200">
                  <ShieldCheck className="h-3.5 w-3.5 text-amber-600 dark:text-amber-400" />
                  <span className="font-medium">
                    {t("chat.strictPendingBanner", { count: harnessOverview?.stats.awaitingRuling ?? 0 })}
                  </span>
                </div>
                <button
                  type="button"
                  onClick={() => {
                    setNavPage("harness")
                    void refreshHarnessOverview()
                  }}
                  className="rounded-md bg-amber-600 px-2.5 py-0.5 text-[11px] font-medium text-white hover:bg-amber-700 cursor-pointer"
                >
                  {t("chat.goSignOff")}
                </button>
              </div>
            )}
            {interruptedTurn && (
              <div className="flex flex-wrap items-center justify-between gap-2 border-b border-amber-200/80 bg-amber-50/75 px-6 py-2 text-[12px] dark:border-amber-900/50 dark:bg-amber-500/12">
                <div className="flex min-w-0 flex-1 items-center gap-2 text-amber-900 dark:text-amber-200">
                  <AlertTriangle className="h-3.5 w-3.5 shrink-0 text-amber-600 dark:text-amber-400" />
                  <span className="truncate font-medium">
                    {t("chat.interruptedBanner", {
                      stepCount: interruptedTurn.stepCount,
                      snippet: interruptedTurn.userText.slice(0, 48),
                    })}
                  </span>
                </div>
                <div className="flex shrink-0 items-center gap-1.5">
                  <button
                    type="button"
                    disabled={busy}
                    onClick={() => void handleContinueInterruptedTurn()}
                    className="rounded-md bg-amber-600 px-2.5 py-1 text-[11.5px] font-medium text-white transition-colors hover:bg-amber-700 disabled:opacity-50 cursor-pointer"
                  >
                    {t("chat.interruptedContinue")}
                  </button>
                  <button
                    type="button"
                    onClick={() => void handleDismissInterruptedTurn()}
                    className="rounded-md border border-amber-300/80 bg-white/80 px-2.5 py-1 text-[11.5px] font-medium text-amber-800 transition-colors hover:bg-amber-100/70 dark:border-amber-700/60 dark:bg-amber-950/40 dark:text-amber-200 dark:hover:bg-amber-900/50 cursor-pointer"
                  >
                    {t("chat.interruptedDismiss")}
                  </button>
                </div>
              </div>
            )}
            {isEmptyLanding ? (
              <EmptyLandingHero
                harnessOverview={harnessOverview}
                workspaceName={workspaceName}
                activeWorkspacePath={activeWorkspacePath}
                activeWorkspaceBranch={activeWorkspaceBranch}
                gitChangedFilesCount={gitChangedFilesCount}
                mode={mode}
                modeSwitching={modeSwitching}
                canRedo={canRedo}
                redoing={redoing}
                busy={busy}
                isMac={isMac}
                composerCard={composerCardElement}
                onOpenHarnessBrief={() => {
                  setNavPage("harness")
                  void refreshHarnessOverview()
                }}
                onSelectMode={(m) => void handleModeChange(m)}
                onOpenRightWorkspaceFiles={() => {
                  setRightDockTab("files")
                  setRightDockOpen(true)
                }}
                onRedo={() => void handleRedo()}
                onSelectStarterPrompt={(prompt) => void handleSend(prompt)}
              />
            ) : (
            <>
            <div className="relative flex min-h-0 flex-1 flex-col">
            <ConversationMinimap
              turnPairs={minimapTurnPairs}
              activeTurnId={activeMinimapTurnId}
              compactBoundaries={minimapCompactBoundaries}
              onJumpToTurn={handleJumpToTurn}
            />
            <SelectionQuoteToolbar
              containerRef={chatScrollRef}
              onQuote={handleQuoteSelection}
              onSideQuestion={handleOpenSideQuestion}
            />
            <div
              ref={chatScrollRef}
              onScroll={(e) => {
                const el = e.currentTarget
                const distFromBottom = el.scrollHeight - el.scrollTop - el.clientHeight
                const nearBottom = distFromBottom < 80
                isNearBottomRef.current = nearBottom
                setShowScrollDown(!nearBottom)
                const canUp = el.scrollTop > 12
                const canDown = distFromBottom > 12
                setChatScrollEdge((prev) =>
                  prev.top === canUp && prev.bottom === canDown
                    ? prev
                    : { top: canUp, bottom: canDown },
                )
                scheduleMinimapSync()
                if (el.scrollTop <= 80 && turns.length > visibleTurnsWindow && !loadingOlderHistory) {
                  setLoadingOlderHistory(true)
                  prevScrollHeightRef.current = el.scrollHeight
                  if (loadingOlderTimerRef.current !== null) {
                    window.clearTimeout(loadingOlderTimerRef.current)
                  }
                  loadingOlderTimerRef.current = window.setTimeout(() => {
                    setVisibleTurnsWindow((w) => Math.min(turns.length, w + 16))
                    setLoadingOlderHistory(false)
                    loadingOlderTimerRef.current = null
                  }, 180)
                }
              }}
              className={cn(
                "min-h-0 flex-1 overflow-y-auto px-6 py-6",
                chatScrollEdge.top && chatScrollEdge.bottom
                  ? "ai4j-scroll-fade-y"
                  : chatScrollEdge.top
                    ? "ai4j-scroll-fade-t"
                    : chatScrollEdge.bottom
                      ? "ai4j-scroll-fade-b"
                      : undefined,
              )}
            >
              <div style={{ maxWidth: `${readingMaxWidthPx}px` }} className="mx-auto">
                {turns.length === 0 ? null : (
                  <>
                    {loadingOlderHistory && (
                      <div className="flex items-center justify-center gap-2 py-2 text-[12px] text-zinc-400">
                        <RefreshCw className="h-3.5 w-3.5 animate-spin" />
                        <span>正在加载更多历史记录...</span>
                      </div>
                    )}
                    {(() => {
                      const visibleOffset = turns.length > visibleTurnsWindow ? turns.length - visibleTurnsWindow : 0
                      const visibleTurns = visibleOffset > 0 ? turns.slice(visibleOffset) : turns
                      const renderUserBodyWithSkills = (bodyText: string) => {
                        if (skillsByName.size === 0 || !bodyText.includes("/")) {
                          return bodyText
                        }
                        const parts: React.ReactNode[] = []
                        const regex = /(^|[\s\n])(\/[a-zA-Z0-9][a-zA-Z0-9._:-]*)/g
                        let lastIdx = 0
                        let match: RegExpExecArray | null
                        while ((match = regex.exec(bodyText)) !== null) {
                          const prefix = match[1]
                          const token = match[2]
                          const skillName = token.slice(1).toLowerCase()
                          const matchedSkill = skillsByName.get(skillName)
                          if (!matchedSkill) continue
                          const tokenStart = match.index + prefix.length
                          if (tokenStart > lastIdx) {
                            parts.push(bodyText.slice(lastIdx, tokenStart))
                          }
                          parts.push(
                            <button
                              key={`skill-${tokenStart}-${token}`}
                              type="button"
                              onClick={() => void handleOpenWorkspaceFile(matchedSkill.path)}
                              title={`${matchedSkill.description || matchedSkill.name}\n${matchedSkill.path}`}
                              className="mx-0.5 inline-flex items-center gap-1 align-middle rounded-md bg-zinc-200/85 px-1.5 py-[1px] text-[13px] font-medium text-zinc-900 transition-colors hover:bg-zinc-300/85 dark:bg-zinc-700/85 dark:text-zinc-100 dark:hover:bg-zinc-600/85 cursor-pointer"
                            >
                              <MessagesSquare className="h-3.5 w-3.5 shrink-0 text-zinc-500 dark:text-zinc-300" />
                              <span>{matchedSkill.name}</span>
                            </button>,
                          )
                          lastIdx = tokenStart + token.length
                        }
                        if (parts.length === 0) return bodyText
                        if (lastIdx < bodyText.length) {
                          parts.push(bodyText.slice(lastIdx))
                        }
                        return parts
                      }
                      return visibleTurns.map((turn, vIdx) => {
                        const prevVisible = vIdx > 0 ? visibleTurns[vIdx - 1] : null
                        const turnSpacingClass =
                          vIdx === 0
                            ? ""
                            : prevVisible?.role === "user" && turn.role === "assistant"
                              ? "mt-4"
                              : turn.role === "compact"
                                ? "mt-8"
                                : "mt-10"
                        return (
                    turn.role === "compact" ? (
                      (() => {
                        const cp = turn.compact ?? {
                          compactionId: turn.id,
                          beforeTokens: 0,
                          afterTokens: 0,
                          summary: turn.text,
                        }
                        const savedPct =
                          cp.beforeTokens > 0
                            ? Math.max(0, Math.round((1 - cp.afterTokens / cp.beforeTokens) * 100))
                            : 0
                        const expanded = Boolean(expandedCompactIds[turn.id])
                        const summaryText = (cp.summary || turn.text || "").trim()
                        return (
                          <div key={turn.id} className={cn(turnSpacingClass, "space-y-2.5")}>
                            <div className="flex items-center gap-3">
                              <div className="h-px flex-1 bg-zinc-200/80 dark:bg-zinc-800" />
                              <button
                                type="button"
                                onClick={() =>
                                  setExpandedCompactIds((prev) => ({
                                    ...prev,
                                    [turn.id]: !prev[turn.id],
                                  }))
                                }
                                className="inline-flex max-w-full flex-wrap items-center justify-center gap-1.5 rounded-full border border-teal-200/80 bg-teal-50/60 px-3 py-1 text-[11.5px] text-teal-800 shadow-2xs transition-colors hover:border-teal-300 hover:bg-teal-50 dark:border-teal-900/70 dark:bg-teal-500/12 dark:text-teal-200 dark:hover:border-teal-800 dark:hover:bg-teal-500/16 cursor-pointer"
                              >
                                <Scissors className="h-3 w-3 shrink-0 text-teal-600 dark:text-teal-400" />
                                <span className="font-medium">上下文已压缩</span>
                                {cp.beforeTokens > 0 || cp.afterTokens > 0 ? (
                                  <span className="font-mono text-[11px] text-teal-700/90 dark:text-teal-300/90">
                                    · {formatTokens(cp.beforeTokens)} → {formatTokens(cp.afterTokens)} tok
                                    {savedPct > 0 ? ` (-${savedPct}%)` : ""}
                                  </span>
                                ) : null}
                                {cp.automatic && (
                                  <span className="rounded-full bg-teal-100/90 px-1.5 py-0.5 text-[10px] font-medium text-teal-700 dark:bg-teal-900/70 dark:text-teal-300">
                                    自动
                                  </span>
                                )}
                                {cp.fallbackSummary && (
                                  <span className="rounded-full bg-amber-100/90 px-1.5 py-0.5 text-[10px] font-medium text-amber-800 dark:bg-amber-500/16 dark:text-amber-300">
                                    降级摘要
                                  </span>
                                )}
                                <span className="inline-flex items-center gap-0.5 pl-0.5 text-[11px] text-teal-600/90 dark:text-teal-400">
                                  <span>{expanded ? "收起" : "查看摘要"}</span>
                                  {expanded ? (
                                    <ChevronUp className="h-3 w-3" />
                                  ) : (
                                    <ChevronDown className="h-3 w-3" />
                                  )}
                                </span>
                              </button>
                              <div className="h-px flex-1 bg-zinc-200/80 dark:bg-zinc-800" />
                            </div>

                            {expanded && (
                              <div className="rounded-xl border border-teal-200/70 bg-teal-50/40 p-3.5 text-[12.5px] dark:border-teal-900/60 dark:bg-teal-500/12">
                                <div className="mb-2.5 flex flex-wrap items-center justify-between gap-2 border-b border-teal-200/60 pb-2 text-[11px] dark:border-teal-900/50">
                                  <div className="flex flex-wrap items-center gap-1.5">
                                    {cp.beforeItemCount !== undefined && cp.afterItemCount !== undefined && (
                                      <span className="rounded-md border border-teal-200/80 bg-white/80 px-2 py-0.5 font-mono text-teal-800 dark:border-teal-900/70 dark:bg-[#161619] dark:text-teal-200">
                                        消息条数 {cp.beforeItemCount} → {cp.afterItemCount}
                                      </span>
                                    )}
                                    {cp.strategy && (
                                      <span className="rounded-md border border-teal-200/80 bg-white/80 px-2 py-0.5 font-mono text-teal-800 dark:border-teal-900/70 dark:bg-[#161619] dark:text-teal-200">
                                        策略：{cp.strategy}
                                      </span>
                                    )}
                                    <span className="rounded-md bg-teal-100/80 px-2 py-0.5 text-teal-700 dark:bg-teal-900/60 dark:text-teal-300">
                                      {cp.automatic ? "自动触发" : "手动触发"}
                                    </span>
                                    {cp.fallbackSummary && (
                                      <span className="rounded-md bg-amber-100/90 px-2 py-0.5 text-amber-800 dark:bg-amber-500/16 dark:text-amber-300">
                                        降级摘要
                                      </span>
                                    )}
                                  </div>
                                  {turn.timestamp && (
                                    <span className="font-mono text-[10.5px] text-zinc-400">
                                      {turn.timestamp}
                                    </span>
                                  )}
                                </div>
                                {summaryText ? (
                                  <div className="prose-sm max-w-none overflow-x-auto text-zinc-700 dark:text-zinc-200">
                                    <MarkdownRenderer content={summaryText} />
                                  </div>
                                ) : (
                                  <div className="text-[12px] text-zinc-500 dark:text-zinc-400">
                                    已生成压缩检查点，较早对话上下文已折叠。
                                  </div>
                                )}
                              </div>
                            )}
                          </div>
                        )
                      })()
                    ) : turn.role === "user" ? (
                      (() => {
                        const { contexts: inlineCtxs, cleanText } = splitContextInjections(turn.text)
                        const mergedContexts = [...(turn.contexts || [])]
                        for (const ic of inlineCtxs) {
                          if (!mergedContexts.some((c) => c.source.toLowerCase() === ic.source.toLowerCase())) {
                            mergedContexts.push(ic)
                          }
                        }
                        const fullIdx = visibleOffset + vIdx
                        const hasFollowingAssistant = turns[fullIdx + 1]?.role === "assistant"
                        const copied = copiedTurnId === turn.id
                        return (
                          <div key={turn.id} data-turn-anchor={turn.id} className={cn(turnSpacingClass, "group scroll-mt-4")}>
                            <div className="flex flex-col items-end">
                              {turn.attachments && turn.attachments.length > 0 && (
                                <div className="mb-1.5 flex flex-wrap justify-end gap-2">
                                  {turn.attachments.map((att, idx) =>
                                    att.type === "IMAGE" && att.url ? (
                                      <button
                                        key={idx}
                                        type="button"
                                        onClick={() =>
                                          setLightboxImage({
                                            src: att.url || "",
                                            name: att.name || "image",
                                            path: att.path,
                                          })
                                        }
                                        className="overflow-hidden rounded-xl border border-zinc-200/90 bg-white shadow-2xs transition-transform hover:scale-[1.02] dark:border-zinc-800 dark:bg-zinc-900 cursor-pointer"
                                      >
                                        <img
                                          src={att.url}
                                          alt={att.name || "image"}
                                          className="max-h-36 max-w-[200px] object-cover"
                                        />
                                      </button>
                                    ) : (
                                      <Badge key={idx} variant="outline" className="py-1 text-[11px]">
                                        {att.type === "AUDIO" ? (
                                          <FileAudio className="h-3 w-3 text-amber-500" />
                                        ) : att.type === "VIDEO" ? (
                                          <FileVideo className="h-3 w-3 text-violet-500" />
                                        ) : (
                                          <FileText className="h-3 w-3 text-zinc-500" />
                                        )}
                                        <span>{att.name || att.type}</span>
                                      </Badge>
                                    ),
                                  )}
                                </div>
                              )}
                              {cleanText && (() => {
                                const { quotes, body } = splitLeadingQuotedBlocks(cleanText)
                                return (
                                  <>
                                    {quotes.map((qText, qIdx) => (
                                      <div key={`${turn.id}-q-${qIdx}`} className={cn(qIdx > 0 && "mt-1.5", body && "mb-1.5")}>
                                        <QuotedTurnCard quote={qText} />
                                      </div>
                                    ))}
                                    {body && (
                                      <div className="max-w-[82%] rounded-2xl bg-zinc-100/95 px-4 py-2.5 text-[14px] leading-relaxed text-zinc-900 whitespace-pre-wrap dark:bg-zinc-800/90 dark:text-zinc-100">
                                        {renderUserBodyWithSkills(body)}
                                      </div>
                                    )}
                                  </>
                                )
                              })()}
                              {cleanText && (
                                <div className="mt-1.5 -mr-2 flex items-center justify-end gap-0.5 opacity-0 transition-opacity group-hover:opacity-100 focus-within:opacity-100">
                                  <button
                                    type="button"
                                    onClick={() => handleCopyTurnText(turn.id, cleanText, "已复制消息")}
                                    className="inline-flex items-center gap-1 rounded-md px-2 py-1 text-[11px] text-zinc-400 transition-colors hover:bg-zinc-100 hover:text-zinc-700 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
                                  >
                                    {copied ? (
                                      <Check className="h-3.5 w-3.5 text-emerald-500" />
                                    ) : (
                                      <Copy className="h-3.5 w-3.5" />
                                    )}
                                    <span>{copied ? "已复制" : "复制"}</span>
                                  </button>
                                  <button
                                    type="button"
                                    disabled={busy}
                                    onClick={() => {
                                      const rawTurnId = turn.id.endsWith("-u") ? turn.id.slice(0, -2) : turn.id
                                      setRewindMode("both")
                                      setRewindDialogTarget({ turnId: turn.id, rawTurnId, userText: cleanText })
                                    }}
                                    className="inline-flex items-center gap-1 rounded-md px-2 py-1 text-[11px] text-zinc-400 transition-colors hover:bg-zinc-100 hover:text-zinc-700 disabled:opacity-45 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
                                  >
                                    <Undo2 className="h-3.5 w-3.5" />
                                    <span>{t("chat.rewindAction")}</span>
                                  </button>
                                  <button
                                    type="button"
                                    disabled={busy}
                                    onClick={() => {
                                      const rawTurnId = turn.id.endsWith("-u") ? turn.id.slice(0, -2) : turn.id
                                      setForkTitle("")
                                      setForkCreateWorktree(false)
                                      setForkDialogTarget({ turnId: turn.id, rawTurnId, userText: cleanText })
                                    }}
                                    className="inline-flex items-center gap-1 rounded-md px-2 py-1 text-[11px] text-zinc-400 transition-colors hover:bg-zinc-100 hover:text-zinc-700 disabled:opacity-45 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
                                  >
                                    <GitBranch className="h-3.5 w-3.5" />
                                    <span>{t("chat.forkAction")}</span>
                                  </button>
                                  <button
                                    type="button"
                                    onClick={() => {
                                      setComposerText(cleanText, "end")
                                      historyIndexRef.current = -1
                                    }}
                                    className="inline-flex items-center gap-1 rounded-md px-2 py-1 text-[11px] text-zinc-400 transition-colors hover:bg-zinc-100 hover:text-zinc-700 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
                                  >
                                    <Edit3 className="h-3.5 w-3.5" />
                                    <span>编辑重发</span>
                                  </button>
                                  <SlotListView
                                    registry={slotRegistry}
                                    slotId="message.user.actions"
                                    props={{ ...sharedSlotProps, turn, text: cleanText }}
                                    compact
                                    onDisablePlugin={handleDisablePlugin}
                                  />
                                </div>
                              )}
                            </div>
                            {!hasFollowingAssistant && (() => {
                              const visibleContexts = mergedContexts.filter(
                                (ctx) => !isInternalHiddenContextSource(ctx.source),
                              )
                              if (visibleContexts.length === 0) return null
                              return (
                                <div className="mt-2 space-y-0.5">
                                  {visibleContexts.map((ctx, cIdx) => (
                                    <ContextInjectionBlock key={`${turn.id}-ctx-${cIdx}`} block={ctx} />
                                  ))}
                                </div>
                              )
                            })()}
                          </div>
                        )
                      })()
                    ) : (
                      (() => {
                        const rawTurnId = turn.id.endsWith("-a") ? turn.id.slice(0, -2) : turn.id
                        const turnDeliverables = deliverables.filter(
                          (d) => d.turnId && d.turnId === rawTurnId,
                        )
                        const fullIdx = visibleOffset + vIdx
                        let precedingUserPrompt = ""
                        for (let i = fullIdx - 1; i >= 0; i--) {
                          if (turns[i].role === "user") {
                            precedingUserPrompt = splitContextInjections(turns[i].text).cleanText.trim()
                            break
                          }
                        }
                        const prevTurn = fullIdx > 0 ? turns[fullIdx - 1] : null
                        const inheritedContexts: ContextInjectionItem[] = []
                        if (prevTurn && prevTurn.role === "user") {
                          const { contexts: inlineCtxs } = splitContextInjections(prevTurn.text)
                          for (const c of prevTurn.contexts || []) {
                            inheritedContexts.push({ source: c.source, body: c.body, supersedes: Boolean(c.supersedes) })
                          }
                          for (const ic of inlineCtxs) {
                            if (!inheritedContexts.some((c) => c.source.toLowerCase() === ic.source.toLowerCase())) {
                              inheritedContexts.push(ic)
                            }
                          }
                        }

                        // Build strict chronological execution timeline (never group/merge across steps)
                        const orderedTimeline: ChatTimelineItem[] = []
                        if (turn.timeline && turn.timeline.length > 0) {
                          for (const ctx of inheritedContexts) {
                            const exists = turn.timeline.some(
                              (item) =>
                                item.kind === "context" &&
                                item.context.source === ctx.source &&
                                item.context.body === ctx.body,
                            )
                            if (!exists) {
                              orderedTimeline.push({
                                id: `${turn.id}-inh-ctx-${orderedTimeline.length}`,
                                kind: "context",
                                context: ctx,
                              })
                            }
                          }
                          orderedTimeline.push(...turn.timeline)
                        } else {
                          for (const ctx of inheritedContexts) {
                            orderedTimeline.push({
                              id: `${turn.id}-ctx-${orderedTimeline.length}`,
                              kind: "context",
                              context: ctx,
                            })
                          }
                          if (turn.thinking) {
                            orderedTimeline.push({
                              id: `${turn.id}-thinking`,
                              kind: "thinking",
                              text: turn.thinking,
                            })
                          }
                          for (const tool of turn.tools || []) {
                            orderedTimeline.push({
                              id: tool.id,
                              kind: "tool",
                              tool,
                            })
                          }
                          for (const media of turn.media || []) {
                            orderedTimeline.push({
                              id: `media-${media.id}`,
                              kind: "media",
                              media,
                            })
                          }
                          if (turn.text) {
                            orderedTimeline.push({
                              id: `${turn.id}-text`,
                              kind: "text",
                              text: turn.text,
                            })
                          }
                        }

                        const copied = copiedTurnId === turn.id
                        const turnSources = extractTurnSources(turn)
                        return (
                          <div key={turn.id} className={cn(turnSpacingClass, "group")}>
                            {orderedTimeline.length > 0 ? (
                              orderedTimeline.map((item, itemIdx) => {
                                const isLastItem = itemIdx === orderedTimeline.length - 1
                                const itemGap =
                                  itemIdx === 0
                                    ? ""
                                    : item.kind === "media"
                                      ? "mt-3.5"
                                      : "mt-2"
                                if (item.kind === "context") {
                                  if (isInternalHiddenContextSource(item.context.source)) {
                                    return null
                                  }
                                  return (
                                    <div key={item.id} className={itemGap}>
                                      <ContextInjectionBlock block={item.context} />
                                    </div>
                                  )
                                }
                                if (item.kind === "thinking") {
                                  return (
                                    <div key={item.id} className={itemGap}>
                                      <ReasoningBlock
                                        text={item.text}
                                        streaming={Boolean(turn.streaming && isLastItem)}
                                        processMode={chatProcessMode}
                                      />
                                    </div>
                                  )
                                }
                                if (item.kind === "tool") {
                                  const custom = slotRegistry.getKeyed(
                                    "chat.toolRenderer",
                                    item.tool.verb.toLowerCase(),
                                  )
                                  if (custom) {
                                    return (
                                      <div key={item.id} className={itemGap}>
                                        <SlotKeyedView
                                          entry={custom}
                                          slotId="chat.toolRenderer"
                                          props={{ ...sharedSlotProps, tool: item.tool }}
                                          onDisablePlugin={handleDisablePlugin}
                                          fallback={
                                            <ToolCallCard
                                              tool={item.tool}
                                              processMode={chatProcessMode}
                                              onOpenFile={(p, opts) => void handleOpenWorkspaceFile(p, opts)}
                                            />
                                          }
                                        />
                                      </div>
                                    )
                                  }
                                  return (
                                    <div key={item.id} className={itemGap}>
                                      <ToolCallCard
                                        tool={item.tool}
                                        processMode={chatProcessMode}
                                        onOpenFile={(p, opts) => void handleOpenWorkspaceFile(p, opts)}
                                      />
                                    </div>
                                  )
                                }
                                if (item.kind === "media") {
                                  return (
                                    <div key={item.id} className={itemGap}>
                                      <TurnImageGallery
                                        items={[item.media]}
                                        resolveRawFileUrl={(p, dl) => client.resolveRawFileUrl(p, dl)}
                                        onZoomImage={setLightboxImage}
                                      />
                                    </div>
                                  )
                                }
                                if (item.kind === "steer") {
                                  return (
                                    <div
                                      key={item.id}
                                      data-steer-anchor={item.id}
                                      className={cn(itemGap, "flex flex-col items-end gap-1 py-1 scroll-mt-4")}
                                    >
                                      <div className="max-w-[82%] rounded-2xl border border-blue-200/80 bg-blue-50/75 px-3.5 py-2 text-[13.5px] leading-relaxed text-zinc-900 dark:border-blue-800/70 dark:bg-blue-500/12 dark:text-zinc-100">
                                        <div className="mb-1 flex items-center justify-between gap-3 text-[10.5px] font-medium text-blue-600 dark:text-blue-400">
                                          <span>中途插话 · 已注入当前回合</span>
                                          {item.timestamp && (
                                            <span className="font-mono opacity-75">{item.timestamp}</span>
                                          )}
                                        </div>
                                        <div className="whitespace-pre-wrap">{item.text}</div>
                                      </div>
                                    </div>
                                  )
                                }
                                return (
                                  <div key={item.id} className={itemGap}>
                                    <MarkdownRenderer
                                      content={item.text}
                                      sources={turnSources}
                                      resolveImageUrl={(src) => client.resolveRawFileUrl(src, false)}
                                      onOpenFile={(p, opts) => void handleOpenWorkspaceFile(p, opts)}
                                      onImageClick={(info) =>
                                        setLightboxImage({
                                          ...info,
                                          downloadUrl: info.path
                                            ? client.resolveRawFileUrl(info.path, true)
                                            : undefined,
                                        })
                                      }
                                    />
                                  </div>
                                )
                              })
                            ) : turn.streaming ? (
                              <div className="inline-flex items-center gap-2 py-1 text-[13px] text-zinc-400">
                                <span className="h-1.5 w-1.5 animate-ping rounded-full bg-blue-500" />
                                <Shimmer>思考与执行中...</Shimmer>
                              </div>
                            ) : null}
                            <A2uiTurnSurfaces surfaces={a2ui.inlineSurfacesByTurn[turn.id] || a2ui.inlineSurfacesByTurn[turn.id.replace(/-a$/, "")]} busyAction={a2ui.busyAction} onUpdatePath={a2ui.handleUpdatePath} onAction={a2ui.handleAction} onRpc={a2ui.handleRpc} onOpenFile={(p) => void handleOpenWorkspaceFile(p)} />
                            {/* Collapsible Reference Sources (web_search / web_fetch / RAG / links) */}
                            {!turn.streaming && turnSources.length > 0 && (
                              <div className="mt-3.5">
                                <SourcesBlock
                                  sources={turnSources}
                                  onOpenFile={(p) => void handleOpenWorkspaceFile(p)}
                                />
                              </div>
                            )}
                            {/* Antigravity-style Per-Turn Changed Files Summary Card */}
                            {!turn.streaming && (() => {
                              const turnChangedFiles = extractTurnChangedFiles(turn)
                              if (turnChangedFiles.length === 0) return null
                              return (
                                <div className="mt-3.5">
                                  <TurnChangedFilesCard
                                    files={turnChangedFiles}
                                    onOpenInApp={(p, app, line) => void handleOpenInApp(p, app, line)}
                                    onOpenFileDiff={(item) =>
                                      void handleOpenWorkspaceFile(item.path, {
                                        diffPatch: item.patch,
                                        preferDiff: true,
                                      })
                                    }
                                    onReviewAll={(allFiles) => {
                                      for (let i = allFiles.length - 1; i >= 0; i--) {
                                        const f = allFiles[i]
                                        void handleOpenWorkspaceFile(f.path, {
                                          diffPatch: f.patch,
                                          preferDiff: true,
                                        })
                                      }
                                    }}
                                  />
                                </div>
                              )
                            })()}
                            {/* Rich Per-Turn Artifact Cards (PPT / PDF / DOCX / HTML / Image / Plan) */}
                            {!turn.streaming && turnDeliverables.length > 0 && (
                              <div className="mt-3.5 flex flex-wrap gap-2.5">
                                {turnDeliverables.map((d) => (
                                  <ArtifactDeliverableCard
                                    key={d.id}
                                    deliverable={d}
                                    resolveRawFileUrl={(p, dl) => client.resolveRawFileUrl(p, dl)}
                                    onPreview={(item) => {
                                      setSelectedDeliverable(item)
                                      setRightDockTab("deliverables")
                                      setRightDockOpen(true)
                                    }}
                                  />
                                ))}
                              </div>
                            )}
                            {turn.error && !turn.streaming && (
                              <div className="mt-1.5 flex items-center gap-2 text-xs text-rose-600 dark:text-rose-400">
                                <span className="truncate">{turn.error}</span>
                                <button
                                  type="button"
                                  onClick={() => void handleSend("请继续完成上一轮未完成的步骤")}
                                  className="shrink-0 rounded-md border border-rose-200 bg-rose-50 px-2 py-0.5 text-[11px] font-medium text-rose-700 hover:bg-rose-100 dark:border-rose-900 dark:bg-rose-500/16 dark:text-rose-300 cursor-pointer"
                                >
                                  继续生成
                                </button>
                              </div>
                            )}
                            {!turn.streaming && (turn.text || precedingUserPrompt || turn.turnUsage?.totalTokens) && (() => {
                              const isLatestAssistant = (() => {
                                for (let i = turns.length - 1; i >= 0; i--) {
                                  if (turns[i].role === "assistant" && !turns[i].streaming) {
                                    return turns[i].id === turn.id
                                  }
                                }
                                return false
                              })()
                              const usageOpen = openTurnUsageId === turn.id
                              const fbKey = `${activeSessionId || "local"}:${turn.id}`
                              const fb = turnFeedback[fbKey]
                              const tu = turn.turnUsage
                              const tuTotal = tu?.totalTokens ?? 0
                              const tuProviderModel = [tu?.provider, tu?.model].filter(Boolean).join("/")
                              return (
                                <div
                                  className={cn(
                                    "mt-1.5 -ml-2 flex flex-wrap items-center gap-0.5 transition-opacity",
                                    usageOpen
                                      ? "opacity-100"
                                      : isLatestAssistant
                                        ? "opacity-75 group-hover:opacity-100 focus-within:opacity-100"
                                        : "opacity-0 group-hover:opacity-100 focus-within:opacity-100",
                                  )}
                                >
                                  {turn.text && (
                                    <button
                                      type="button"
                                      onClick={() => handleCopyTurnText(turn.id, turn.text, "已复制完整回答")}
                                      className="inline-flex items-center gap-1 rounded-md px-2 py-1 text-[11px] text-zinc-400 transition-colors hover:bg-zinc-100 hover:text-zinc-700 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
                                    >
                                      {copied ? (
                                        <Check className="h-3.5 w-3.5 text-emerald-500" />
                                      ) : (
                                        <Copy className="h-3.5 w-3.5" />
                                      )}
                                      <span>{copied ? "已复制" : "复制全文"}</span>
                                    </button>
                                  )}
                                  {precedingUserPrompt && (
                                    <button
                                      type="button"
                                      disabled={busy}
                                      onClick={() => void handleSend(precedingUserPrompt)}
                                      className="inline-flex items-center gap-1 rounded-md px-2 py-1 text-[11px] text-zinc-400 transition-colors hover:bg-zinc-100 hover:text-zinc-700 disabled:opacity-40 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
                                    >
                                      <RotateCcw className="h-3.5 w-3.5" />
                                      <span>重新生成</span>
                                    </button>
                                  )}
                                  <button
                                    type="button"
                                    title="有帮助"
                                    aria-label="点赞"
                                    aria-pressed={fb === "up"}
                                    onClick={() => handleToggleTurnFeedback(turn.id, "up")}
                                    className={cn(
                                      "inline-flex h-7 w-7 items-center justify-center rounded-md transition-colors cursor-pointer",
                                      fb === "up"
                                        ? "bg-emerald-50 text-emerald-600 dark:bg-emerald-500/16 dark:text-emerald-400"
                                        : "text-zinc-400 hover:bg-zinc-100 hover:text-zinc-700 dark:hover:bg-zinc-800 dark:hover:text-zinc-200",
                                    )}
                                  >
                                    <ThumbsUp className="h-3.5 w-3.5" />
                                  </button>
                                  <button
                                    type="button"
                                    title="待改进"
                                    aria-label="点踩"
                                    aria-pressed={fb === "down"}
                                    onClick={() => handleToggleTurnFeedback(turn.id, "down")}
                                    className={cn(
                                      "inline-flex h-7 w-7 items-center justify-center rounded-md transition-colors cursor-pointer",
                                      fb === "down"
                                        ? "bg-rose-50 text-rose-600 dark:bg-rose-500/16 dark:text-rose-400"
                                        : "text-zinc-400 hover:bg-zinc-100 hover:text-zinc-700 dark:hover:bg-zinc-800 dark:hover:text-zinc-200",
                                    )}
                                  >
                                    <ThumbsDown className="h-3.5 w-3.5" />
                                  </button>

                                  {/* Per-Turn Usage Pill + Popover */}
                                  {tuTotal > 0 && (
                                    <div className="relative" data-turn-usage-popover>
                                      <button
                                        type="button"
                                        onClick={() =>
                                          setOpenTurnUsageId((cur) => (cur === turn.id ? null : turn.id))
                                        }
                                        className={cn(
                                          "inline-flex items-center gap-1 rounded-md px-2 py-1 text-[11px] transition-colors cursor-pointer",
                                          usageOpen
                                            ? "bg-zinc-200/80 text-zinc-800 dark:bg-zinc-800 dark:text-zinc-100"
                                            : "text-zinc-400 hover:bg-zinc-100 hover:text-zinc-700 dark:hover:bg-zinc-800 dark:hover:text-zinc-200",
                                        )}
                                      >
                                        <Database className="h-3.5 w-3.5" />
                                        <span className="font-mono">用量 {formatTokens(tuTotal)} tok</span>
                                      </button>
                                      {usageOpen && (
                                        <div className="absolute bottom-8 left-0 z-40 w-[280px] rounded-2xl border border-zinc-200/90 bg-white p-3.5 text-[12px] shadow-xl dark:border-zinc-800 dark:bg-[#161619]">
                                          <div className="flex items-center justify-between border-b border-zinc-100 pb-2 dark:border-zinc-800">
                                            <span className="font-medium text-zinc-900 dark:text-zinc-100">
                                              本轮用量
                                            </span>
                                            <span className="font-mono font-semibold text-zinc-900 dark:text-zinc-100">
                                              {Math.round(tuTotal).toLocaleString("en-US")} tok
                                            </span>
                                          </div>
                                          <div className="mt-2 space-y-1.5 text-[11.5px]">
                                            {tuProviderModel && (
                                              <div className="flex items-center justify-between gap-2">
                                                <span className="shrink-0 text-zinc-500 dark:text-zinc-400">
                                                  提供方 / 模型
                                                </span>
                                                <span className="min-w-0 truncate font-mono text-zinc-700 dark:text-zinc-200">
                                                  {tuProviderModel}
                                                </span>
                                              </div>
                                            )}
                                            <div className="flex items-center justify-between gap-2">
                                              <span className="text-zinc-500 dark:text-zinc-400">未缓存输入</span>
                                              <span className="font-mono text-zinc-700 dark:text-zinc-200">
                                                {Math.round(
                                                  tu?.uncachedInputTokens ??
                                                    Math.max(0, (tu?.inputTokens ?? 0) - (tu?.cacheReadTokens ?? 0)),
                                                ).toLocaleString("en-US")}{" "}
                                                tok
                                              </span>
                                            </div>
                                            {(tu?.cacheReadTokens ?? 0) > 0 && (
                                              <div className="flex items-center justify-between gap-2">
                                                <span className="text-zinc-500 dark:text-zinc-400">缓存读取</span>
                                                <span className="font-mono text-emerald-600 dark:text-emerald-400">
                                                  {Math.round(tu?.cacheReadTokens ?? 0).toLocaleString("en-US")} tok
                                                </span>
                                              </div>
                                            )}
                                            <div className="flex items-center justify-between gap-2">
                                              <span className="text-zinc-500 dark:text-zinc-400">输出</span>
                                              <span className="font-mono text-zinc-700 dark:text-zinc-200">
                                                {Math.round(tu?.outputTokens ?? 0).toLocaleString("en-US")} tok
                                              </span>
                                            </div>
                                            {(tu?.durationMs ?? 0) > 0 && (
                                              <div className="flex items-center justify-between gap-2">
                                                <span className="text-zinc-500 dark:text-zinc-400">本轮耗时</span>
                                                <span className="font-mono text-zinc-700 dark:text-zinc-200">
                                                  {formatDuration(tu?.durationMs)}
                                                </span>
                                              </div>
                                            )}
                                          </div>
                                        </div>
                                      )}
                                    </div>
                                  )}

                                  <SlotListView
                                    registry={slotRegistry}
                                    slotId="message.assistant.actions"
                                    props={{ ...sharedSlotProps, turn, text: turn.text }}
                                    compact
                                    onDisablePlugin={handleDisablePlugin}
                                  />

                                  {turn.timestamp && (
                                    <span className="ml-1 font-mono text-[11px] text-zinc-400">
                                      {turn.timestamp}
                                    </span>
                                  )}
                                </div>
                              )
                            })()}
                          </div>
                        )
                      })()
                    )
                        )
                      })
                    })()}
                  </>
                )}

                {/* Fallback Turn-Tail Deliverable Cards (for session deliverables without a mounted turnId) */}
                {(() => {
                  const mountedTurnIds = new Set(
                    turns
                      .filter((t) => t.role === "assistant")
                      .map((t) => (t.id.endsWith("-a") ? t.id.slice(0, -2) : t.id)),
                  )
                  const unattached = deliverables.filter(
                    (d) => !d.turnId || !mountedTurnIds.has(d.turnId),
                  )
                  if (unattached.length === 0) return null
                  return (
                    <div className="flex flex-wrap gap-2.5 pt-1">
                      {unattached.slice(0, 6).map((d) => (
                        <ArtifactDeliverableCard
                          key={d.id}
                          deliverable={d}
                          resolveRawFileUrl={(p, dl) => client.resolveRawFileUrl(p, dl)}
                          onPreview={(item) => {
                            setSelectedDeliverable(item)
                            setRightDockTab("deliverables")
                            setRightDockOpen(true)
                          }}
                        />
                      ))}
                    </div>
                  )
                })()}

                {turnRetry && (
                  <div className="flex items-center gap-2 rounded-xl border border-amber-200/90 bg-amber-50/80 px-3 py-2 text-[12px] text-amber-900 dark:border-amber-900/70 dark:bg-amber-500/16 dark:text-amber-200">
                    <RefreshCw className="h-3.5 w-3.5 shrink-0 animate-spin text-amber-600 dark:text-amber-400" />
                    <div className="min-w-0 flex-1">
                      <span className="font-medium">
                        Reconnecting · 模型自动重试中 ({turnRetry.attempt}/{Math.max(turnRetry.attempt, turnRetry.maxRetries)})
                      </span>
                      {turnRetry.delayMs > 0 && (
                        <span className="ml-1.5 font-mono text-[11px] opacity-80">
                          等待 {(turnRetry.delayMs / 1000).toFixed(1)}s
                        </span>
                      )}
                      {turnRetry.resetPartial && (
                        <span className="ml-1.5 rounded bg-amber-200/60 px-1.5 py-0.5 text-[10.5px] dark:bg-amber-900/70">
                          断流重连
                        </span>
                      )}
                      {turnRetry.reason && (
                        <div className="mt-0.5 truncate text-[11px] opacity-75">{turnRetry.reason}</div>
                      )}
                    </div>
                    <span className="inline-flex shrink-0 items-center gap-1 text-[10.5px] opacity-75">
                      <span>双击</span>
                      <Kbd size="xs">Esc</Kbd>
                      <span>中止</span>
                    </span>
                  </div>
                )}

                {busy && !turnRetry && (
                  <div className="flex items-center gap-2 pt-1 text-[12.5px] font-medium text-blue-600 dark:text-blue-400">
                    <Flag className="h-3.5 w-3.5 animate-pulse" />
                    <Shimmer variant="blue" duration={2.1}>
                      深度求索与执行中，用时{" "}
                      {busyElapsedSec >= 60
                        ? `${Math.floor(busyElapsedSec / 60)} 分 ${busyElapsedSec % 60} 秒`
                        : `${busyElapsedSec} 秒`}
                      …
                    </Shimmer>
                  </div>
                )}

                {compacting && (
                  <div className="flex items-center gap-2 py-1 text-[12.5px] text-zinc-500 dark:text-zinc-400">
                    <Terminal className="h-3.5 w-3.5 shrink-0 text-zinc-400" />
                    <span className="font-mono font-medium text-zinc-600 dark:text-zinc-300">compact</span>
                    <span className="text-zinc-300 dark:text-zinc-600">·</span>
                    <Shimmer duration={1.8}>正在压缩...</Shimmer>
                    {compactElapsedSec > 0 && (
                      <span className="font-mono text-[11px] text-zinc-400">{compactElapsedSec}s</span>
                    )}
                  </div>
                )}

                <div ref={chatBottomRef} />
              </div>
            </div>

            {/* Floating Pill Scroll-to-Bottom Button */}
            {showScrollDown && (
              <button
                type="button"
                onClick={() => {
                  isNearBottomRef.current = true
                  setShowScrollDown(false)
                  chatBottomRef.current?.scrollIntoView({ behavior: "smooth" })
                }}
                title="回到底部"
                className="absolute bottom-3 left-1/2 z-20 inline-flex -translate-x-1/2 items-center gap-1.5 rounded-full border border-zinc-200/90 bg-white/95 px-3 py-1.5 text-[12px] font-medium text-zinc-700 shadow-md backdrop-blur-xs transition hover:bg-zinc-50 hover:text-zinc-950 dark:hover:text-zinc-100 dark:border-zinc-700 dark:bg-zinc-900/95 dark:text-zinc-200 dark:hover:bg-zinc-800 cursor-pointer"
              >
                {busy && <span className="h-1.5 w-1.5 animate-pulse rounded-full bg-blue-500" />}
                <ArrowDown className="h-3.5 w-3.5" />
                <span>回到底部</span>
              </button>
            )}
            </div>

            {/* INLINE APPROVAL / QUESTION DOCK + COLLAPSIBLE TASK TRAY + ACTIVE GOAL BAR + FLOATING COMPOSER CARD */}
            <div className="shrink-0 px-3 pt-1 pb-[calc(0.75rem+env(safe-area-inset-bottom))] sm:px-6">
              <div style={{ maxWidth: `${readingMaxWidthPx + 32}px` }} className="mx-auto space-y-2">
                <FloatingTaskGoalTray
                  todos={todos}
                  taskTrayOpen={taskTrayOpen}
                  onToggleTaskTray={() => setTaskTrayOpen((v) => !v)}
                  mode={mode}
                  activeGoal={activeGoal}
                  goalEditing={goalEditing}
                  goalDraft={goalDraft}
                  onChangeGoalDraft={setGoalDraft}
                  onStartEditGoal={(initial) => {
                    setGoalDraft(initial)
                    setGoalEditing(true)
                  }}
                  onCancelEditGoal={() => setGoalEditing(false)}
                  onSaveGoal={() => void handleSaveGoal()}
                  onDeleteGoal={() => void handleDeleteGoal()}
                  onToggleGoalPause={() => void handleToggleGoalPause()}
                  onToggleGoalAutoContinue={() => {
                    if (!activeGoal) return
                    void client
                      .manageActiveGoal({
                        operation: "configure",
                        autoContinue: !activeGoal.autoContinue,
                      })
                      .then((res) => {
                        setActiveGoal(res.goal)
                        showToast(
                          res.goal?.autoContinue
                            ? "已开启 Goal 自动续跑（idle 时自动推进下一轮）"
                            : "已关闭 Goal 自动续跑",
                        )
                      })
                  }}
                />

                <ComposerInteractionCards
                  queuedPrompts={queuedPrompts}
                  queuedTrayExpanded={queuedTrayExpanded}
                  onToggleQueuedTray={() => setQueuedTrayExpanded((v) => !v)}
                  onSteerQueued={(item) => void handleSteerQueuedPrompt(item)}
                  onEditQueued={(item) => void handleEditQueuedPrompt(item)}
                  onRemoveQueued={(item) => void handleRemoveQueuedPrompt(item)}
                  activeApproval={activeApproval}
                  approvalsCount={approvals.length}
                  isMobileViewport={isMobileViewport}
                  hasPairedDeviceToken={hasPairedDeviceToken}
                  pendingHighRiskApproval={pendingHighRiskApproval}
                  onSetPendingHighRisk={setPendingHighRiskApproval}
                  onApprove={(id, decision) => void client.approve(id, decision)}
                  activeQuestion={activeQuestion}
                  questionDraft={questionDraft}
                  onChangeQuestionDraft={setQuestionDraft}
                  onAnswerQuestion={(qId, ans) => void client.answerQuestion(qId, ans)}
                  activeA2uiSurface={a2ui.activeBlockingSurface} a2uiBusyAction={a2ui.busyAction} onA2uiUpdatePath={a2ui.handleUpdatePath} onA2uiAction={a2ui.handleAction} onA2uiRpc={a2ui.handleRpc} onOpenFile={(p) => void handleOpenWorkspaceFile(p)}
                  canRedo={canRedo}
                  redoing={redoing}
                  busy={busy}
                  onRedo={() => void handleRedo()}
                />

                {/* Shared Floating Rounded-2xl Composer Card */}
                {composerCardElement}

                {/* Minimal Centered DeepSeek Harness Interactive Telemetry Footer + Live Plugin `composer.dock` Slots */}
                {showTelemetryFooter && (
                  <div
                    data-slot-rev={slotRevision}
                    className="flex flex-wrap items-center justify-center gap-x-3 gap-y-1 text-[11.5px] text-zinc-400 select-none"
                  >
                    <TelemetryPopovers
                      stats={stats}
                      contextTokens={stats.contextTokens}
                      contextLimit={effectiveContextLimit}
                      busy={busy}
                      busyElapsedSec={busyElapsedSec}
                      activeModelMeta={activeModelMeta}
                      mcpGateway={mcpGateway}
                      plugins={plugins}
                      settings={settings}
                      autoCompactEnabled={autoCompactEnabled}
                      autoCompactThresholdPercent={autoCompactThresholdPercent}
                      refreshingModelMeta={refreshingModelMeta}
                      compacting={compacting}
                      onRefreshModelMeta={() => void handleRefreshModelMeta()}
                      onUpdateAutoCompact={(enabled, pct) => void handleUpdateAutoCompact(enabled, pct)}
                      onCompact={(focus) => void handleCompact(focus)}
                    />
                    <SlotListView
                      registry={slotRegistry}
                      slotId="composer.dock"
                      props={sharedSlotProps}
                      compact
                      onDisablePlugin={handleDisablePlugin}
                    />
                  </div>
                )}
              </div>
            </div>
            </>
            )}
          </div>

          {agentDrawerOpen && (
            <MultiAgentDrawer
              open={agentDrawerOpen}
              initialTab={agentDrawerTab}
              agents={agentsSnapshot}
              onClose={() => setAgentDrawerOpen(false)}
              onRefresh={() => void refreshHarnessOverview()}
              onFollowUp={(followUpPrompt) => {
                setNavPage("workbench")
                setWorkbenchTab("chat")
                setAgentDrawerOpen(false)
                if (followUpPrompt) {
                  setComposerText(followUpPrompt, "end")
                } else {
                  window.requestAnimationFrame(() => {
                    composerRef.current?.focus()
                  })
                }
              }}
            />
          )}
          </div>
        )}
        </Suspense>
      </main>

      {/* RIGHT DOCKKIT PANEL (3rd Column on desktop, full-height overlay drawer on mobile <640px) */}
      {rightDockOpen && navPage === "workbench" && (
        <div
          className={cn(
            isMobileViewport
              ? "fixed inset-0 z-40 flex justify-end bg-black/40 backdrop-blur-[1px]"
              : "contents",
          )}
          onClick={
            isMobileViewport
              ? (e) => {
                  if (e.target === e.currentTarget) setRightDockOpen(false)
                }
              : undefined
          }
        >
        <Suspense fallback={null}>
          <RightDockPanel
            key={activeWorkspacePath || workspaceName}
            open={rightDockOpen && navPage === "workbench"}
            activeTab={rightDockTab}
            onSelectTab={setRightDockTab}
            onClose={() => setRightDockOpen(false)}
            width={effectiveRightDockWidth}
            maxWidth={maxRightDockWidth}
            onResizeWidth={(w) => setRightDockWidth(Math.min(w, maxRightDockWidth))}
            onResetWidth={rightDockPane.resetSize}
            client={client}
            jobs={jobs}
            agents={agentsSnapshot}
            teamBoard={teamBoard}
            deliverables={deliverables}
            selectedDeliverable={selectedDeliverable}
            onSelectDeliverable={setSelectedDeliverable}
            previewFile={previewFile}
            modifiedFiles={files}
            workspaceName={workspaceName}
            openFileTabs={openFileTabs}
            sessionFileDiffs={sessionFileDiffs}
            onOpenFile={(p, opts) => void handleOpenWorkspaceFile(p, opts)}
            onCloseFileTab={handleCloseFileTab}
            onToggleFileTabMode={handleToggleFileTabMode}
            onRefreshFileTab={handleRefreshFileTab}
            pluginTabs={rightDockPluginTabs}
            slotRegistry={slotRegistry}
            slotProps={sharedSlotProps}
            onDisablePlugin={handleDisablePlugin}
            onOpenInApp={(p, app, line) => void handleOpenInApp(p, app, line)}
            onKillJob={(jobId) =>
              void client.killJob(jobId).then(() => {
                showToast(`已终止后台任务 ${jobId}`)
                void client.listJobs().then(setJobs)
              })
            }
            onRefreshJobs={() => void client.listJobs().then(setJobs).catch(() => {})}
            onRefreshAgents={() => void refreshHarnessOverview()}
            onFollowUpAgent={(followUpPrompt) => {
              setNavPage("workbench")
              setWorkbenchTab("chat")
              if (followUpPrompt) {
                setComposerText(followUpPrompt, "end")
              } else {
                window.requestAnimationFrame(() => {
                  composerRef.current?.focus()
                })
              }
            }}
            onZoomImage={setLightboxImage}
            activeGoal={activeGoal}
            pluginCount={plugins.filter((p) => p.enabled).length}
            onOpenPlugins={() => setNavPage("plugins")}
            connected={connected}
            sideQuestionTurns={sideQuestionTurns}
            onChangeSideQuestionTurns={setSideQuestionTurns}
            sideQuestionQuote={sideQuestionQuote}
            onClearSideQuestionQuote={() => setSideQuestionQuote(null)}
            mainContextExcerpt={mainContextExcerpt}
            onPromoteSideQuestionToMain={handlePromoteSideQuestionToMain}
            onQuoteSelection={handleQuoteSelection}
            onSideQuestionSelection={handleOpenSideQuestion}
            sideQuestionFocusSignal={sideQuestionFocusSignal}
            harnessBlueprints={harnessOverview?.agentBlueprints ?? []}
            harnessSquadRuns={harnessOverview?.squadRuns ?? []}
            ledgerBackend={harnessOverview?.ledgerBackend}
          />
        </Suspense>
        </div>
      )}

      <CommandPaletteModal
        open={commandPaletteOpen}
        onClose={() => setCommandPaletteOpen(false)}
        isMac={isMac}
        mode={mode}
        theme={theme}
        sidebarOpen={isMobileViewport ? mobileDrawerOpen : sidebarOpen}
        rightDockOpen={rightDockOpen}
        sessions={sessions}
        activeSessionId={activeSessionId}
        onNewSession={() => void handleNewSession()}
        onCompact={() => void handleCompact()}
        onUndo={() => void handleUndo()}
        onExportMarkdown={() => void exportConversationMarkdown()}
        onToggleTheme={handleToggleTheme}
        onToggleSidebar={() => {
          if (isMobileViewport) setMobileDrawerOpen((v) => !v)
          else setSidebarOpen((v) => !v)
        }}
        onToggleRightDock={() =>
          setRightDockOpen((prev) => {
            const next = !prev
            if (next) setNavPage("workbench")
            return next
          })
        }
        onOpenPreview={() => {
          setNavPage("workbench")
          setRightDockTab("preview")
          setRightDockOpen(true)
        }}
        onOpenShortcuts={() => setShortcutsModalOpen(true)}
        onNavigate={(page, tab) => {
          setNavPage(page)
          if (tab) setWorkbenchTab(tab)
          else if (page === "workbench") setWorkbenchTab("chat")
          if (page === "harness") void refreshHarnessOverview()
        }}
        onChangeMode={(m) => void handleModeChange(m)}
        onResumeSession={(sid) => void handleResumeSession(sid)}
      />

      <ShortcutsModal
        open={shortcutsModalOpen}
        isMac={isMac}
        onClose={() => setShortcutsModalOpen(false)}
      />

      <ImageLightboxModal image={lightboxImage} onClose={() => setLightboxImage(null)} />

      <SessionActionModals
        rewindDialogTarget={rewindDialogTarget}
        rewindMode={rewindMode}
        rewinding={rewinding}
        onChangeRewindMode={setRewindMode}
        onCloseRewind={() => setRewindDialogTarget(null)}
        onConfirmRewind={() => void handleConfirmRewind()}
        forkDialogTarget={forkDialogTarget}
        forkTitle={forkTitle}
        forkCreateWorktree={forkCreateWorktree}
        forking={forking}
        onChangeForkTitle={setForkTitle}
        onChangeForkWorktree={setForkCreateWorktree}
        onCloseFork={() => setForkDialogTarget(null)}
        onConfirmFork={() => void handleConfirmFork()}
        teamDisableConfirmOpen={teamDisableConfirmOpen}
        onCloseTeamDisable={() => setTeamDisableConfirmOpen(false)}
        onConfirmTeamDisable={() => {
          setTeamDisableConfirmOpen(false)
          void commitTeamCollaboration(false)
        }}
      />

      {createWorkspaceOpen && (
        <Suspense fallback={null}>
          <CreateWorkspaceModal
            open={createWorkspaceOpen}
            client={client}
            currentWorkspace={client.getWorkspace() ?? undefined}
            onClose={() => setCreateWorkspaceOpen(false)}
            onCreated={(createdPath, allWorkspaces) => {
              setWorkspaces(allWorkspaces)
              showToast("工作区已创建并切换")
              if (createdPath) {
                void handleSwitchWorkspace(createdPath)
              }
            }}
          />
        </Suspense>
      )}

      <Toaster
        position="bottom-right"
        theme={theme}
        richColors
        toastOptions={{
          className: "text-[12.5px] font-sans",
        }}
      />
    </div>
    </SlotHocView>
    </GitHubPreviewProvider>
  )
}

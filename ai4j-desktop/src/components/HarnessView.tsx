import {
  Activity,
  ArrowLeft,
  BookOpen,
  Bot,
  Check,
  ChevronDown,
  Cpu,
  Folder,
  Kanban,
  Languages,
  LayoutGrid,
  Loader2,
  Moon,
  Package,
  RefreshCw,
  Search,
  Server,
  ShieldCheck,
  Sparkles,
  Sun,
} from "lucide-react"
import { useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import {
  HarnessApprovalsTab,
  HarnessLedgerTab,
} from "@/components/control-plane/HarnessGovernanceTabs"
import { HarnessOverviewTab } from "@/components/control-plane/HarnessOverviewTab"
import {
  HarnessAgentSquadTab,
  HarnessLiveFloorTab,
  HarnessProvidersTab,
} from "@/components/control-plane/HarnessRuntimeTabs"
import { ResizeHandle, useResizablePane } from "@/components/ui/resize-handle"
import {
  HarnessPresetsTab,
  HarnessSystemTab,
} from "@/components/control-plane/HarnessSystemTabs"
import {
  HarnessWorkBoardTab,
  type WorkBoardSubMode,
} from "@/components/control-plane/HarnessWorkBoardTab"
import {
  type HarnessNavId,
  type HarnessSubViewContext,
} from "@/components/control-plane/harnessShared"
import { Button } from "@/components/ui/button"
import { Dialog, DialogContent, DialogHeader, DialogTitle } from "@/components/ui/dialog"
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuLabel,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu"
import { Input } from "@/components/ui/input"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { Tip } from "@/components/ui/tooltip"
import { toggleAppLanguage } from "@/i18n"
import { cn } from "@/lib/utils"
import type {
  HarnessOverview,
  ProviderConfigSnapshot,
  RemoteNodeConnection,
  SessionSnapshot,
} from "@/types"

export interface HarnessViewProps {
  client: DesktopDaemonClient
  overview: HarnessOverview | null
  loading?: boolean
  activeNodeId: string
  workspaceName?: string
  workspacePath?: string
  workspaces?: SessionSnapshot[]
  providerConfig?: ProviderConfigSnapshot | null
  activeModel?: string
  theme?: "light" | "dark"
  onToggleTheme?: () => void
  onOpenCommandPalette?: () => void
  onBackToChat?: () => void
  onOpenModels?: () => void
  onSwitchWorkspace?: (workspacePath: string) => Promise<void> | void
  onRefresh: () => Promise<void> | void
  onSwitchNode: (node: RemoteNodeConnection) => Promise<void> | void
  onSwitchToHarnessChat: (taskPrompt?: string) => void
  onOpenFile?: (
    path: string,
    opts?: { startLine?: number; endLine?: number; preferDiff?: boolean },
  ) => void
  onToast: (msg: string) => void
}

type ResourceModalKind = "runtime" | "node" | null

interface NavItemDef {
  id: HarnessNavId
  label: string
  icon: typeof LayoutGrid
  count?: number
  alert?: boolean
}

function HarnessLoadingSkeleton({ label }: { label: string }) {
  return (
    <div className="min-h-0 flex-1 overflow-y-auto px-7 py-6">
      <div className="mx-auto max-w-6xl space-y-5">
        <div className="flex items-center gap-2 text-[12px] text-zinc-400">
          <Loader2 className="h-3.5 w-3.5 animate-spin text-blue-500" />
          <span>{label}</span>
        </div>
        <div className="grid grid-cols-2 gap-3 sm:grid-cols-4">
          {[0, 1, 2, 3].map((i) => (
            <div
              key={i}
              className="h-[88px] animate-pulse rounded-2xl border border-zinc-200/70 bg-zinc-100/70 dark:border-zinc-800/70 dark:bg-zinc-900/50"
            />
          ))}
        </div>
        <div className="grid grid-cols-1 gap-4 lg:grid-cols-2">
          {[0, 1, 2, 3].map((i) => (
            <div
              key={i}
              className="h-[220px] animate-pulse rounded-2xl border border-zinc-200/70 bg-zinc-100/60 dark:border-zinc-800/70 dark:bg-zinc-900/45"
            />
          ))}
        </div>
      </div>
    </div>
  )
}

export function HarnessView({
  client,
  overview,
  loading = false,
  activeNodeId,
  workspaceName,
  workspacePath,
  workspaces = [],
  providerConfig,
  activeModel,
  theme = "light",
  onToggleTheme,
  onOpenCommandPalette,
  onBackToChat,
  onOpenModels,
  onSwitchWorkspace,
  onRefresh,
  onSwitchNode,
  onSwitchToHarnessChat,
  onOpenFile,
  onToast,
}: HarnessViewProps) {
  const { t, i18n } = useTranslation()
  const isEn = i18n.language?.startsWith("en")

  const [nav, setNav] = useState<HarnessNavId>("overview")
  const [workSubMode, setWorkSubMode] = useState<WorkBoardSubMode>("board")
  const [focusedTaskId, setFocusedTaskId] = useState<string | null>(null)
  const [focusedAgentId, setFocusedAgentId] = useState<string | null>(null)
  const [systemNavExpanded, setSystemNavExpanded] = useState(false)
  const [busyAction, setBusyAction] = useState<string | null>(null)
  const [isRefreshing, setIsRefreshing] = useState(false)

  // Infrastructure setup modals (AI4J Local Runtime & Control/Edge Node)
  const [modal, setModal] = useState<ResourceModalKind>(null)
  const [rtName, setRtName] = useState("")
  const [rtType, setRtType] = useState<"ai4j-sdk" | "acp" | "a2a">("acp")
  const [rtCommand, setRtCommand] = useState("opencode")
  const [rtArgs, setRtArgs] = useState("acp")
  const [rtBaseUrl, setRtBaseUrl] = useState("http://127.0.0.1:8090")
  const [rtToken, setRtToken] = useState("")
  const [rtModel, setRtModel] = useState("")
  const [rtApiKey, setRtApiKey] = useState("")

  const [nodeKind, setNodeKind] = useState<"remote" | "edge">("remote")
  const [nodeName, setNodeName] = useState("")
  const [nodeUrl, setNodeUrl] = useState("")
  const [nodeToken, setNodeToken] = useState("")
  const [edgeNodeId, setEdgeNodeId] = useState("")
  const [edgeTags, setEdgeTags] = useState("ops, gpu")
  const sidebarPane = useResizablePane("ai4j:pane:harness-sidebar", 208, 180, 360)

  useEffect(() => {
    if (workspacePath && !overview) {
      void onRefresh()
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [workspacePath])

  const triggerRefresh = async (silent = false) => {
    if (isRefreshing) return
    setIsRefreshing(true)
    try {
      await onRefresh()
      if (!silent) onToast(t("harness.refreshedState"))
    } finally {
      setIsRefreshing(false)
    }
  }

  useEffect(() => {
    const onKeyDown = (e: KeyboardEvent) => {
      const tag = (e.target as HTMLElement | null)?.tagName
      if (tag === "INPUT" || tag === "TEXTAREA" || tag === "SELECT" || e.ctrlKey || e.metaKey || e.altKey) {
        return
      }
      if (e.key === "r" && !modal) {
        void triggerRefresh(false)
      }
    }
    window.addEventListener("keydown", onKeyDown)
    return () => window.removeEventListener("keydown", onKeyDown)
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [modal, isRefreshing, onRefresh, onToast])

  const normalizedWsPath = (workspacePath || "").replace(/\\/g, "/").toLowerCase()
  const acpPresets = overview?.acpPresets ?? []
  const isStrict = overview?.closeoutSettings?.profile === "strict"
  const isHaCli = overview?.ledgerBackend === "ha-cli"

  const attentionCount = useMemo(() => {
    const esc = (overview?.escalations ?? []).filter((e) => e.status === "OPEN").length
    const dec = (overview?.decisions ?? []).filter((d) => d.status === "PROPOSED").length
    const rev = (overview?.tasks ?? []).filter((t) => t.status === "IN_REVIEW").length
    return esc + dec + rev
  }, [overview?.escalations, overview?.decisions, overview?.tasks])

  const liveRunningCount =
    (overview?.agents?.workerRunning ?? 0) +
    (overview?.agents?.subagentRunning ?? 0) +
    (overview?.agents?.teamRunning ?? 0)

  const navGroups: Array<{ id: string; label: string; items: NavItemDef[] }> = useMemo(
    () => [
      {
        id: "workspace",
        label: t("harness.groups.workspace"),
        items: [
          { id: "overview", label: t("harness.nav.overview.title"), icon: LayoutGrid },
          { id: "work", label: t("harness.nav.work.title"), icon: Kanban, count: overview?.tasks?.length ?? 0 },
          {
            id: "live",
            label: t("harness.nav.live.title"),
            icon: Activity,
            count: liveRunningCount > 0 ? liveRunningCount : undefined,
          },
        ],
      },
      {
        id: "governance",
        label: t("harness.groups.governance"),
        items: [
          {
            id: "approvals",
            label: t("harness.nav.approvals.title"),
            icon: ShieldCheck,
            count: attentionCount,
            alert: attentionCount > 0,
          },
          {
            id: "ledger",
            label: t("harness.nav.ledger.title"),
            icon: BookOpen,
            count: (overview?.decisions?.length ?? 0) + (overview?.facts?.length ?? 0),
          },
        ],
      },
      {
        id: "runtime",
        label: t("harness.groups.runtime"),
        items: [
          {
            id: "agentSquad",
            label: t("harness.nav.agentSquad.title"),
            icon: Bot,
            count: (overview?.agentBlueprints?.length ?? 0) + (overview?.squadRuns?.length ?? 0),
          },
          {
            id: "providers",
            label: t("harness.nav.providers.title"),
            icon: Cpu,
            count: overview?.runtimes?.length ?? 0,
          },
        ],
      },
      {
        id: "system",
        label: t("harness.groups.system"),
        items: [
          {
            id: "presets",
            label: t("harness.nav.presets.title"),
            icon: Package,
            count: (overview?.presets?.length ?? 0) + (overview?.verticalCatalog?.length ?? 0),
          },
          {
            id: "system",
            label: t("harness.nav.system.title"),
            icon: Server,
            count: (overview?.remoteNodes?.length ?? 0) + (overview?.fleetNodes?.length ?? 0),
          },
        ],
      },
    ],
    [overview, attentionCount, liveRunningCount, t],
  )

  const runAction = async (key: string, fn: () => Promise<void>, successMsg?: string) => {
    setBusyAction(key)
    try {
      await fn()
      await onRefresh()
      if (successMsg) onToast(successMsg)
    } catch (err) {
      onToast(err instanceof Error ? err.message : String(err))
    } finally {
      setBusyAction(null)
    }
  }

  const subCtx: HarnessSubViewContext = {
    client,
    overview,
    activeNodeId,
    workspaceName,
    providerConfig,
    activeModel,
    busyAction,
    runAction,
    onNavigate: (nextNav, opts) => {
      setNav(nextNav)
      if (opts?.workSubTab) setWorkSubMode(opts.workSubTab)
      if (opts?.taskId) setFocusedTaskId(opts.taskId)
      if (opts?.agentId) setFocusedAgentId(opts.agentId)
    },
    onSwitchToHarnessChat,
    onOpenModels,
    onOpenFile,
    onSwitchNode,
    onOpenRuntimeModal: (prefill) => {
      if (prefill?.runtimeType) setRtType(prefill.runtimeType)
      if (prefill?.name !== undefined) setRtName(prefill.name)
      if (prefill?.command !== undefined) setRtCommand(prefill.command)
      if (prefill?.args !== undefined) setRtArgs(prefill.args)
      setModal("runtime")
    },
    onOpenNodeModal: () => setModal("node"),
    onToast,
  }

  const pageTitle = t(`harness.nav.${nav}.title`)
  const pageSubtitle = t(`harness.nav.${nav}.subtitle`)
  const showSkeleton = loading && !overview

  return (
    <div className="flex h-full min-h-0 w-full overflow-hidden bg-[#FAFAFB] dark:bg-[#0B0B0D]">
      {/* Dedicated Single Left Sidebar */}
      <aside
        style={{ width: sidebarPane.size }}
        className="flex shrink-0 flex-col border-r border-zinc-200/85 bg-[#F7F8FA] dark:border-zinc-800/85 dark:bg-[#111113]"
      >
        {/* Top Back to Chat + Workspace Dropdown */}
        <div className="space-y-2 border-b border-zinc-200/80 p-3 dark:border-zinc-800/80">
          <button
            type="button"
            onClick={() => (onBackToChat ? onBackToChat() : onSwitchToHarnessChat())}
            className="flex w-full items-center gap-2 rounded-xl px-2.5 py-1.5 text-[12.5px] font-medium text-zinc-600 transition-colors hover:bg-white hover:text-zinc-900 active:scale-[0.98] dark:text-zinc-300 dark:hover:bg-zinc-800/80 dark:hover:text-zinc-100 cursor-pointer"
          >
            <ArrowLeft className="h-3.5 w-3.5" />
            <span>{t("harness.backToChat")}</span>
          </button>

          {/* Radix DropdownMenu Workspace Switcher */}
          <DropdownMenu>
            <DropdownMenuTrigger asChild>
              <button
                type="button"
                className="flex w-full items-center justify-between gap-2 rounded-xl border border-zinc-200/90 bg-white px-2.5 py-2 text-left text-[12px] shadow-2xs transition-colors hover:border-zinc-300 dark:hover:border-white/[0.16] dark:border-zinc-800 dark:bg-zinc-900/90 cursor-pointer"
              >
                <div className="flex min-w-0 items-center gap-1.5">
                  {loading ? (
                    <Loader2 className="h-3.5 w-3.5 shrink-0 animate-spin text-blue-500" />
                  ) : (
                    <Folder className="h-3.5 w-3.5 shrink-0 text-blue-500" />
                  )}
                  <span className="truncate font-semibold text-zinc-900 dark:text-zinc-100">
                    {workspaceName || t("sidebar.workspaces")}
                  </span>
                </div>
                <ChevronDown className="h-3.5 w-3.5 shrink-0 text-zinc-400" />
              </button>
            </DropdownMenuTrigger>
            <DropdownMenuContent align="start" className="w-[192px]">
              <DropdownMenuLabel>{t("harness.switchWorkspaceLedger")}</DropdownMenuLabel>
              {workspaces.map((ws) => {
                const p = (ws.workspace || "").replace(/\\/g, "/").toLowerCase()
                const isActive = Boolean(normalizedWsPath && p === normalizedWsPath)
                return (
                  <DropdownMenuItem
                    key={ws.workspace}
                    onSelect={() => {
                      if (!isActive && ws.workspace) void onSwitchWorkspace?.(ws.workspace)
                    }}
                    className={cn(isActive && "bg-blue-50/70 font-medium text-blue-700 dark:bg-blue-500/16 dark:text-blue-300")}
                  >
                    <span className="flex-1 truncate">{ws.workspaceName || ws.workspace}</span>
                    {isActive && <Check className="h-3.5 w-3.5 shrink-0 text-blue-600 dark:text-blue-400" />}
                  </DropdownMenuItem>
                )
              })}
            </DropdownMenuContent>
          </DropdownMenu>

          {/* HA CLI / Builtin Indicator & Quick Switch */}
          {overview?.haAvailable ? (
            <div className="flex items-center justify-between gap-1.5 px-0.5">
              <Tip content={t("harness.cliConnectedTip", { ver: overview.haVersion || "" })}>
                <span className="inline-flex items-center gap-1 font-mono text-[10.5px] text-zinc-500 dark:text-zinc-400">
                  <span className="h-1.5 w-1.5 rounded-full bg-blue-500" />
                  <span>v{overview.haVersion || "0.1"}</span>
                </span>
              </Tip>
              <div className="inline-flex items-center rounded-lg bg-zinc-200/70 p-0.5 text-[10.5px] dark:bg-zinc-800">
                <button
                  type="button"
                  disabled={busyAction === "sw-ha"}
                  onClick={() =>
                    void runAction(
                      "sw-ha",
                      async () => {
                        await client.setHarnessBackend("ha-cli")
                      },
                      t("harness.switchedHaCli"),
                    )
                  }
                  className={cn(
                    "rounded px-1.5 py-0.5 transition-colors cursor-pointer",
                    isHaCli ? "bg-white font-medium text-blue-600 shadow-2xs dark:bg-zinc-700" : "text-zinc-500",
                  )}
                >
                  HA CLI
                </button>
                <button
                  type="button"
                  disabled={busyAction === "sw-builtin"}
                  onClick={() =>
                    void runAction(
                      "sw-builtin",
                      async () => {
                        await client.setHarnessBackend("builtin")
                      },
                      t("harness.switchedBuiltin"),
                    )
                  }
                  className={cn(
                    "rounded px-1.5 py-0.5 transition-colors cursor-pointer",
                    !isHaCli
                      ? "bg-white font-medium text-zinc-900 shadow-2xs dark:bg-zinc-700 dark:text-zinc-100"
                      : "text-zinc-500",
                  )}
                >
                  {t("harness.runtime.builtinBadge")}
                </button>
              </div>
            </div>
          ) : (
            <div className="px-1 font-mono text-[10.5px] text-zinc-400">{t("harness.builtinLedger")}</div>
          )}
        </div>

        {/* 4-Group Navigation List (Daily Human Work & Governance prominent; AI/System Plumbing collapsible) */}
        <nav className="min-h-0 flex-1 space-y-4 overflow-y-auto px-2.5 py-3">
          {navGroups.map((grp) => {
            const isSystemGroup = grp.id === "system"
            const groupOpen = !isSystemGroup || systemNavExpanded || nav === "presets" || nav === "system"
            return (
              <div key={grp.id}>
                {isSystemGroup ? (
                  <button
                    type="button"
                    onClick={() => setSystemNavExpanded((v) => !v)}
                    className="flex w-full items-center justify-between px-2.5 pb-1 text-[10.5px] font-semibold tracking-wider text-zinc-400 uppercase hover:text-zinc-600 dark:hover:text-zinc-300 cursor-pointer"
                  >
                    <span>{grp.label}</span>
                    <ChevronDown className={cn("h-3 w-3 transition-transform", !groupOpen && "-rotate-90")} />
                  </button>
                ) : (
                  <div className="px-2.5 pb-1 text-[10.5px] font-semibold tracking-wider text-zinc-400 uppercase">
                    {grp.label}
                  </div>
                )}
                {groupOpen && (
                  <div className="space-y-0.5">
                    {grp.items.map((item) => {
                      const Icon = item.icon
                      const active = nav === item.id
                      return (
                        <button
                          key={item.id}
                          type="button"
                          onClick={() => {
                            setNav(item.id)
                            if (item.id === "work") setFocusedTaskId(null)
                            if (item.id === "agentSquad") setFocusedAgentId(null)
                          }}
                          className={cn(
                            "flex w-full items-center justify-between gap-2 rounded-xl px-2.5 py-2 text-left text-[12.5px] transition-colors active:scale-[0.99] cursor-pointer",
                            active
                              ? "bg-white font-semibold text-zinc-900 shadow-2xs ring-1 ring-zinc-200/80 dark:bg-zinc-800/90 dark:text-zinc-100 dark:ring-zinc-700"
                              : "text-zinc-600 hover:bg-white/75 hover:text-zinc-900 dark:text-zinc-400 dark:hover:bg-zinc-900/60 dark:hover:text-zinc-100",
                          )}
                        >
                          <span className="flex min-w-0 items-center gap-2">
                            <Icon
                              className={cn(
                                "h-3.5 w-3.5 shrink-0",
                                active ? "text-blue-600 dark:text-blue-400" : "text-zinc-400",
                              )}
                            />
                            <span className="truncate">{item.label}</span>
                          </span>
                          {typeof item.count === "number" && item.count > 0 && (
                            <span
                              className={cn(
                                "shrink-0 font-mono text-[10.5px]",
                                item.alert
                                  ? "rounded-full bg-amber-500/15 px-1.5 py-0.5 font-semibold text-amber-700 dark:text-amber-300"
                                  : "text-zinc-400",
                              )}
                            >
                              {item.count}
                            </span>
                          )}
                        </button>
                      )
                    })}
                  </div>
                )}
              </div>
            )
          })}
        </nav>

        {/* Bottom Utility Footer: Closeout Policy + Language Switcher + Theme */}
        <div className="flex items-center justify-between border-t border-zinc-200/80 px-2.5 py-2 text-[11px] text-zinc-500 dark:border-zinc-800/80 dark:text-zinc-400">
          <Tip content={t("harness.policyTip")}>
            <button
              type="button"
              onClick={() => setNav("system")}
              className="inline-flex min-w-0 items-center gap-1.5 rounded-lg px-1.5 py-1 font-mono text-[10.5px] transition-colors hover:bg-white hover:text-zinc-900 dark:hover:bg-zinc-800 dark:hover:text-zinc-100 cursor-pointer"
            >
              <span className={cn("h-1.5 w-1.5 shrink-0 rounded-full", isStrict ? "bg-amber-500" : "bg-emerald-500")} />
              <span className="truncate">{isStrict ? t("harness.policyStrict") : t("harness.policyStandard")}</span>
            </button>
          </Tip>
          <div className="flex shrink-0 items-center gap-0.5">
            <Tip content={t("common.switchLanguage")}>
              <button
                type="button"
                onClick={() => toggleAppLanguage()}
                aria-label={t("common.switchLanguage")}
                className="inline-flex items-center gap-0.5 rounded-lg px-1.5 py-1 font-mono text-[10.5px] text-zinc-400 hover:bg-white hover:text-zinc-800 dark:hover:bg-zinc-800 dark:hover:text-zinc-100 cursor-pointer"
              >
                <Languages className="h-3 w-3" />
                <span>{isEn ? "EN" : "中"}</span>
              </button>
            </Tip>
            {onToggleTheme && (
              <Tip content={t("common.toggleTheme")}>
                <button
                  type="button"
                  onClick={onToggleTheme}
                  aria-label={t("common.toggleTheme")}
                  className="rounded-lg p-1.5 text-zinc-400 hover:bg-white hover:text-zinc-800 dark:hover:bg-zinc-800 dark:hover:text-zinc-100 cursor-pointer"
                >
                  {theme === "dark" ? <Sun className="h-3.5 w-3.5" /> : <Moon className="h-3.5 w-3.5" />}
                </button>
              </Tip>
            )}
          </div>
        </div>
      </aside>
      <ResizeHandle
        edge="grow-right"
        currentSize={sidebarPane.size}
        minSize={180}
        maxSize={360}
        onResize={sidebarPane.setSize}
        onReset={sidebarPane.resetSize}
      />

      {/* Right Full-Width Harness Page Viewport */}
      <div className="flex min-w-0 flex-1 flex-col overflow-hidden bg-white dark:bg-[#0C0C0E]">
        {/* Slim Contextual Page Header */}
        <header className="flex h-12 shrink-0 items-center justify-between gap-3 border-b border-zinc-200/80 bg-white px-6 dark:border-zinc-800/80 dark:bg-[#0C0C0E]">
          <div className="flex min-w-0 items-baseline gap-2.5">
            <h1 className="truncate text-[14.5px] font-semibold tracking-tight text-zinc-900 dark:text-zinc-100">
              {pageTitle}
            </h1>
            <span className="hidden truncate text-[12px] text-zinc-400 md:inline">
              {pageSubtitle}
            </span>
          </div>

          <div className="flex shrink-0 items-center gap-2">
            {onOpenCommandPalette && (
              <Tip content={t("harness.commandPaletteTip")} shortcut="Ctrl+K">
                <button
                  type="button"
                  onClick={onOpenCommandPalette}
                  className="inline-flex h-7 items-center gap-1.5 rounded-lg border border-zinc-200/85 bg-[#FAFAFB] px-2 text-[11px] text-zinc-500 hover:border-zinc-300 dark:hover:border-white/[0.16] hover:text-zinc-800 dark:hover:text-zinc-100 dark:border-zinc-800 dark:bg-zinc-900 dark:text-zinc-400 cursor-pointer"
                >
                  <Search className="h-3 w-3" />
                  <span className="font-mono">Ctrl K</span>
                </button>
              </Tip>
            )}
            <Tip content={t("harness.refreshTip")}>
              <button
                type="button"
                disabled={isRefreshing || loading}
                onClick={() => void triggerRefresh(false)}
                aria-label={t("common.refresh")}
                className="rounded-lg p-1.5 text-zinc-400 transition-colors hover:bg-zinc-100 hover:text-zinc-700 dark:hover:text-zinc-100 disabled:opacity-50 dark:hover:bg-zinc-800 cursor-pointer"
              >
                <RefreshCw className={cn("h-3.5 w-3.5", (isRefreshing || loading) && "animate-spin text-blue-500")} />
              </button>
            </Tip>
            {nav === "overview" && (
              <Button
                size="sm"
                variant="outline"
                onClick={() => onSwitchToHarnessChat(t("harness.generateBriefPrompt"))}
              >
                <Sparkles className="h-3.5 w-3.5 text-blue-500" />
                <span>{t("harness.generateBrief")}</span>
              </Button>
            )}
          </div>
        </header>

        {/* Smooth Skeleton Loading State or Active Page View */}
        {showSkeleton ? (
          <HarnessLoadingSkeleton label={t("harness.loadingWorkspace")} />
        ) : (
          <>
            {nav === "overview" && <HarnessOverviewTab ctx={subCtx} />}
            {nav === "work" && (
              <HarnessWorkBoardTab
                ctx={subCtx}
                initialSubMode={workSubMode}
                initialTaskId={focusedTaskId}
              />
            )}
            {nav === "live" && <HarnessLiveFloorTab ctx={subCtx} />}
            {nav === "approvals" && <HarnessApprovalsTab ctx={subCtx} />}
            {nav === "ledger" && <HarnessLedgerTab ctx={subCtx} />}
            {nav === "agentSquad" && (
              <HarnessAgentSquadTab ctx={subCtx} initialSelectedAgentId={focusedAgentId} />
            )}
            {nav === "providers" && <HarnessProvidersTab ctx={subCtx} />}
            {nav === "presets" && <HarnessPresetsTab ctx={subCtx} />}
            {nav === "system" && <HarnessSystemTab ctx={subCtx} />}
          </>
        )}
      </div>

      {/* Infrastructure Setup Modal powered by Radix Dialog (focus-trap + Esc + smooth anim) */}
      <Dialog open={modal !== null} onOpenChange={(o) => !o && setModal(null)}>
        <DialogContent className="max-w-md">
          <DialogHeader>
            <DialogTitle>
              {modal === "runtime" ? t("harness.modals.addRuntimeTitle") : t("harness.modals.addNodeTitle")}
            </DialogTitle>
          </DialogHeader>

          {modal === "runtime" && (
            <div className="mt-4 space-y-3">
              <SegmentedControl<"acp" | "a2a" | "ai4j-sdk">
                value={rtType}
                onValueChange={setRtType}
                fullWidth
                options={[
                  { value: "acp", label: "acp" },
                  { value: "a2a", label: "a2a" },
                  { value: "ai4j-sdk", label: "ai4j-sdk" },
                ]}
                className="font-mono"
              />
              {rtType === "acp" && acpPresets.length > 0 && (
                <div className="flex flex-wrap gap-1.5">
                  {acpPresets.map((p) => {
                    const label = p.name || p.label || p.id
                    return (
                      <button
                        key={p.id}
                        type="button"
                        onClick={() => {
                          setRtName(label)
                          setRtCommand(p.command)
                          setRtArgs((p.args ?? []).join(" "))
                        }}
                        className="rounded-lg border border-zinc-200 px-2.5 py-1 text-[11.5px] text-zinc-600 hover:border-blue-400 hover:text-blue-600 dark:hover:text-blue-300 dark:border-zinc-700 dark:text-zinc-300 cursor-pointer"
                      >
                        {label}
                      </button>
                    )
                  })}
                </div>
              )}
              <Input
                type="text"
                value={rtName}
                onChange={(e) => setRtName(e.target.value)}
                placeholder={t("harness.modals.instanceNamePlaceholder")}
                className="h-9 rounded-xl text-[12.5px]"
              />
              {rtType === "acp" && (
                <div className="grid grid-cols-2 gap-2">
                  <Input
                    type="text"
                    value={rtCommand}
                    onChange={(e) => setRtCommand(e.target.value)}
                    placeholder={t("harness.modals.commandPlaceholder")}
                    className="h-9 rounded-xl font-mono text-[12px]"
                  />
                  <Input
                    type="text"
                    value={rtArgs}
                    onChange={(e) => setRtArgs(e.target.value)}
                    placeholder={t("harness.modals.argsPlaceholder")}
                    className="h-9 rounded-xl font-mono text-[12px]"
                  />
                </div>
              )}
              {rtType === "a2a" && (
                <>
                  <Input
                    type="text"
                    value={rtBaseUrl}
                    onChange={(e) => setRtBaseUrl(e.target.value)}
                    placeholder={t("harness.modals.a2aUrlPlaceholder")}
                    className="h-9 rounded-xl font-mono text-[12px]"
                  />
                  <Input
                    type="password"
                    value={rtToken}
                    onChange={(e) => setRtToken(e.target.value)}
                    placeholder={t("harness.modals.bearerPlaceholder")}
                    className="h-9 rounded-xl font-mono text-[12px]"
                  />
                </>
              )}
              {rtType === "ai4j-sdk" && (
                <>
                  <Input
                    type="text"
                    value={rtModel}
                    onChange={(e) => setRtModel(e.target.value)}
                    placeholder={t("harness.modals.overrideModelPlaceholder")}
                    className="h-9 rounded-xl font-mono text-[12px]"
                  />
                  <Input
                    type="password"
                    value={rtApiKey}
                    onChange={(e) => setRtApiKey(e.target.value)}
                    placeholder={t("harness.modals.dedicatedKeyPlaceholder")}
                    className="h-9 rounded-xl font-mono text-[12px]"
                  />
                </>
              )}
              <div className="flex justify-end gap-2 pt-2">
                <Button size="sm" variant="ghost" onClick={() => setModal(null)}>
                  {t("common.cancel")}
                </Button>
                <Button
                  size="sm"
                  variant="primary"
                  disabled={!rtName.trim() || busyAction === "create-rt"}
                  onClick={() =>
                    void runAction(
                      "create-rt",
                      async () => {
                        await client.createRuntimeInstance({
                          name: rtName.trim(),
                          runtimeType: rtType,
                          command: rtType === "acp" ? rtCommand.trim() : undefined,
                          args:
                            rtType === "acp"
                              ? rtArgs.trim().split(/\s+/).filter(Boolean)
                              : undefined,
                          baseUrl: rtType === "a2a" ? rtBaseUrl.trim() : undefined,
                          token: rtType === "a2a" ? rtToken.trim() || undefined : undefined,
                          model: rtType === "ai4j-sdk" ? rtModel.trim() || undefined : undefined,
                          apiKey: rtType === "ai4j-sdk" ? rtApiKey.trim() || undefined : undefined,
                        })
                        setRtName("")
                        setRtApiKey("")
                        setModal(null)
                      },
                      t("harness.modals.addedRuntimeToast"),
                    )
                  }
                >
                  {t("harness.modals.addAndProbe")}
                </Button>
              </div>
            </div>
          )}

          {modal === "node" && (
            <div className="mt-4 space-y-3">
              <SegmentedControl<"remote" | "edge">
                value={nodeKind}
                onValueChange={setNodeKind}
                fullWidth
                options={[
                  { value: "remote", label: t("harness.modals.remoteDaemon") },
                  { value: "edge", label: t("harness.modals.edgeNode") },
                ]}
              />
              {nodeKind === "remote" ? (
                <>
                  <Input
                    type="text"
                    value={nodeName}
                    onChange={(e) => setNodeName(e.target.value)}
                    placeholder={t("harness.modals.nodeNamePlaceholder")}
                    className="h-9 rounded-xl text-[12.5px]"
                  />
                  <Input
                    type="text"
                    value={nodeUrl}
                    onChange={(e) => setNodeUrl(e.target.value)}
                    placeholder="http://host:port"
                    className="h-9 rounded-xl font-mono text-[12px]"
                  />
                  <Input
                    type="password"
                    value={nodeToken}
                    onChange={(e) => setNodeToken(e.target.value)}
                    placeholder={t("harness.modals.authTokenPlaceholder")}
                    className="h-9 rounded-xl font-mono text-[12px]"
                  />
                </>
              ) : (
                <>
                  <Input
                    type="text"
                    value={edgeNodeId}
                    onChange={(e) => setEdgeNodeId(e.target.value)}
                    placeholder={t("harness.modals.edgeIdPlaceholder")}
                    className="h-9 rounded-xl font-mono text-[12px]"
                  />
                  <Input
                    type="text"
                    value={edgeTags}
                    onChange={(e) => setEdgeTags(e.target.value)}
                    placeholder={t("harness.modals.edgeTagsPlaceholder")}
                    className="h-9 rounded-xl font-mono text-[12px]"
                  />
                </>
              )}
              <div className="flex justify-end gap-2 pt-2">
                <Button size="sm" variant="ghost" onClick={() => setModal(null)}>
                  {t("common.cancel")}
                </Button>
                <Button
                  size="sm"
                  variant="primary"
                  disabled={
                    busyAction === "add-node" ||
                    (nodeKind === "remote" ? !nodeName.trim() || !nodeUrl.trim() : !edgeNodeId.trim())
                  }
                  onClick={() =>
                    void runAction(
                      "add-node",
                      async () => {
                        if (nodeKind === "remote") {
                          await client.addRemoteNode({
                            name: nodeName.trim(),
                            baseUrl: nodeUrl.trim(),
                            token: nodeToken.trim() || undefined,
                          })
                          setNodeName("")
                          setNodeUrl("")
                          setNodeToken("")
                        } else {
                          await client.joinFleetEdge({
                            nodeId: edgeNodeId.trim(),
                            displayName: edgeNodeId.trim(),
                            tags: edgeTags.split(/[,，\s]+/).filter(Boolean),
                          })
                          setEdgeNodeId("")
                        }
                        setModal(null)
                      },
                      t("harness.modals.connectedNodeToast"),
                    )
                  }
                >
                  {t("harness.modals.connectAction")}
                </Button>
              </div>
            </div>
          )}
        </DialogContent>
      </Dialog>
    </div>
  )
}

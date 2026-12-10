import {
  Activity, ArrowLeft, BookOpen, Bot, Check, ChevronDown, Cpu, Folder, Globe, Kanban,
  Languages, LayoutGrid, Loader2, Moon, Package, RefreshCw, Search, Server, Settings,
  ShieldCheck, Sparkles, Sun,
} from "lucide-react"
import { useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { AcpPresetPicker } from "@/components/control-plane/AcpPresetPicker"
import { CenterOpsPanel } from "@/components/control-plane/CenterOpsPanel"
import { CompactModal } from "@/components/control-plane/controlPlanePrimitives"
import { HarnessApprovalsTab, HarnessLedgerTab } from "@/components/control-plane/HarnessGovernanceTabs"
import { HarnessOverviewTab } from "@/components/control-plane/HarnessOverviewTab"
import { HarnessAgentSquadTab, HarnessLiveFloorTab, HarnessProvidersTab } from "@/components/control-plane/HarnessRuntimeTabs"
import { HarnessPresetsTab, HarnessSystemTab } from "@/components/control-plane/HarnessSystemTabs"
import { HarnessWorkBoardTab, type WorkBoardSubMode } from "@/components/control-plane/HarnessWorkBoardTab"
import { type HarnessNavId, type HarnessSubViewContext } from "@/components/control-plane/harnessShared"
import { Button } from "@/components/ui/button"
import { DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuLabel, DropdownMenuTrigger } from "@/components/ui/dropdown-menu"
import { Input } from "@/components/ui/input"
import { ResizeHandle, useResizablePane } from "@/components/ui/resize-handle"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { Tip } from "@/components/ui/tooltip"
import { handleTitlebarMouseDown, hasOverlayWindowControls, isMacTauriDesktop } from "@/components/WindowControls"
import { toggleAppLanguage } from "@/i18n"
import { cn } from "@/lib/utils"
import type { HarnessOverview, ProviderConfigSnapshot, RemoteNodeConnection, SessionSnapshot } from "@/types"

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
  onOpenSettings?: () => void
  onSwitchWorkspace?: (workspacePath: string) => Promise<void> | void
  onRefresh: () => Promise<void> | void
  onSwitchNode: (node: RemoteNodeConnection) => Promise<void> | void
  onSwitchToHarnessChat: (taskPrompt?: string) => void
  onOpenFile?: (path: string, opts?: { startLine?: number; endLine?: number; preferDiff?: boolean }) => void
  onToast: (msg: string) => void
}

const INIT_RT = { name: "", type: "acp" as "ai4j-sdk" | "acp" | "a2a", command: "opencode", args: "acp", baseUrl: "http://127.0.0.1:8090", token: "", model: "", apiKey: "" }
const INIT_NODE = { kind: "remote" as "remote" | "edge", name: "", url: "", token: "", edgeId: "", edgeTags: "ops, gpu" }
const ICON_BTN = "rounded-lg p-1.5 text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
const MODAL_INP = "h-9 rounded-xl font-mono text-[12px]"

export function HarnessView(props: HarnessViewProps) {
  const { client, overview, loading = false, workspaces = [], theme = "light" } = props
  const { t, i18n } = useTranslation()
  const isEn = i18n.language?.startsWith("en")

  const [navState, setNavState] = useState<{ nav: HarnessNavId; workSubMode: WorkBoardSubMode; taskId: string | null; agentId: string | null }>({
    nav: "overview", workSubMode: "board", taskId: null, agentId: null,
  })
  const { nav, workSubMode, taskId: focusedTaskId, agentId: focusedAgentId } = navState
  const setNav = (next: HarnessNavId, extra?: Partial<typeof navState>) => setNavState((prev) => ({ ...prev, ...extra, nav: next }))
  const [systemNavExpanded, setSystemNavExpanded] = useState(false)
  const [busyAction, setBusyAction] = useState<string | null>(null)
  const [isRefreshing, setIsRefreshing] = useState(false)
  const [modal, setModal] = useState<"runtime" | "node" | null>(null)
  const [rt, setRt] = useState(INIT_RT)
  const [node, setNode] = useState(INIT_NODE)
  const sidebarPane = useResizablePane("ai4j:pane:harness-sidebar", 208, 180, 360)
  const patchRt = (p: Partial<typeof INIT_RT>) => setRt((prev) => ({ ...prev, ...p }))
  const patchNode = (p: Partial<typeof INIT_NODE>) => setNode((prev) => ({ ...prev, ...p }))

  useEffect(() => {
    if (props.workspacePath && !overview) void props.onRefresh()
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [props.workspacePath])

  const triggerRefresh = async (silent = false) => {
    if (isRefreshing) return
    setIsRefreshing(true)
    try {
      await props.onRefresh()
      if (!silent) props.onToast(t("harness.refreshedState"))
    } finally {
      setIsRefreshing(false)
    }
  }

  useEffect(() => {
    const onKeyDown = (e: KeyboardEvent) => {
      const tag = (e.target as HTMLElement | null)?.tagName
      if (tag === "INPUT" || tag === "TEXTAREA" || tag === "SELECT" || e.ctrlKey || e.metaKey || e.altKey) return
      if (e.key === "r" && !modal) void triggerRefresh(false)
    }
    window.addEventListener("keydown", onKeyDown)
    return () => window.removeEventListener("keydown", onKeyDown)
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [modal, isRefreshing, props.onRefresh, props.onToast])

  const normalizedWsPath = (props.workspacePath || "").replace(/\\/g, "/").toLowerCase()
  const acpPresets = overview?.acpPresets ?? []
  const isStrict = overview?.closeoutSettings?.profile === "strict"
  const attentionCount = (overview?.escalations ?? []).filter((e) => e.status === "OPEN").length + (overview?.decisions ?? []).filter((d) => d.status === "PROPOSED").length + (overview?.tasks ?? []).filter((x) => x.status === "IN_REVIEW").length
  const liveRunningCount = (overview?.agents?.workerRunning ?? 0) + (overview?.agents?.subagentRunning ?? 0) + (overview?.agents?.teamRunning ?? 0)

  const navGroups = useMemo(() => {
    const mk = (id: HarnessNavId, icon: typeof LayoutGrid, count?: number, alert?: boolean) => ({ id, label: t(`harness.nav.${id}.title`), icon, count, alert })
    return [
      { id: "workspace", items: [mk("overview", LayoutGrid), mk("center", Globe), mk("work", Kanban, overview?.tasks?.length ?? 0), mk("live", Activity, liveRunningCount || undefined)] },
      { id: "governance", items: [mk("approvals", ShieldCheck, attentionCount, attentionCount > 0), mk("ledger", BookOpen, (overview?.decisions?.length ?? 0) + (overview?.facts?.length ?? 0))] },
      { id: "runtime", items: [mk("agentSquad", Bot, (overview?.agentBlueprints?.length ?? 0) + (overview?.squadRuns?.length ?? 0)), mk("providers", Cpu, overview?.runtimes?.length ?? 0)] },
      { id: "system", items: [mk("presets", Package, (overview?.presets?.length ?? 0) + (overview?.verticalCatalog?.length ?? 0)), mk("system", Server, (overview?.remoteNodes?.length ?? 0) + (overview?.fleetNodes?.length ?? 0))] },
    ]
  }, [overview, attentionCount, liveRunningCount, t])

  const runAction = async (key: string, fn: () => Promise<void>, successMsg?: string) => {
    setBusyAction(key)
    try {
      await fn()
      await props.onRefresh()
      if (successMsg) props.onToast(successMsg)
    } catch (err) {
      props.onToast(err instanceof Error ? err.message : String(err))
    } finally {
      setBusyAction(null)
    }
  }

  const subCtx: HarnessSubViewContext = {
    client, overview, activeNodeId: props.activeNodeId, workspaceName: props.workspaceName,
    providerConfig: props.providerConfig, activeModel: props.activeModel, busyAction, runAction,
    onNavigate: (nextNav, opts) => setNav(nextNav, { ...(opts?.workSubTab ? { workSubMode: opts.workSubTab } : {}), ...(opts?.taskId ? { taskId: opts.taskId } : {}), ...(opts?.agentId ? { agentId: opts.agentId } : {}) }),
    onSwitchToHarnessChat: props.onSwitchToHarnessChat, onOpenModels: props.onOpenModels,
    onOpenFile: props.onOpenFile, onSwitchNode: props.onSwitchNode, onToast: props.onToast,
    onOpenRuntimeModal: (prefill) => {
      if (prefill) patchRt({ ...(prefill.runtimeType ? { type: prefill.runtimeType } : {}), ...(prefill.name !== undefined ? { name: prefill.name } : {}), ...(prefill.command !== undefined ? { command: prefill.command } : {}), ...(prefill.args !== undefined ? { args: prefill.args } : {}) })
      setModal("runtime")
    },
    onOpenNodeModal: () => setModal("node"),
  }

  const centerProjectKey = overview?.scopeKey && !overview.scopeKey.startsWith("/") && !/^[a-zA-Z]:[\\/]/.test(overview.scopeKey) && overview.scopeKey !== "default" ? overview.scopeKey : undefined
  const showSkeleton = loading && !overview && nav !== "center"

  const submitRuntime = () =>
    void runAction("create-rt", async () => {
      await client.createRuntimeInstance({
        name: rt.name.trim(), runtimeType: rt.type,
        command: rt.type === "acp" ? rt.command.trim() : undefined,
        args: rt.type === "acp" ? rt.args.trim().split(/\s+/).filter(Boolean) : undefined,
        baseUrl: rt.type === "a2a" ? rt.baseUrl.trim() : undefined,
        token: rt.type === "a2a" ? rt.token.trim() || undefined : undefined,
        model: rt.type === "ai4j-sdk" ? rt.model.trim() || undefined : undefined,
        apiKey: rt.type === "ai4j-sdk" ? rt.apiKey.trim() || undefined : undefined,
      })
      patchRt({ name: "", apiKey: "" })
      setModal(null)
    }, t("harness.modals.addedRuntimeToast"))

  const submitNode = () =>
    void runAction("add-node", async () => {
      if (node.kind === "remote") {
        await client.addRemoteNode({ name: node.name.trim(), baseUrl: node.url.trim(), token: node.token.trim() || undefined })
        patchNode({ name: "", url: "", token: "" })
      } else {
        await client.joinFleetEdge({ nodeId: node.edgeId.trim(), displayName: node.edgeId.trim(), tags: node.edgeTags.split(/[,，\s]+/).filter(Boolean) })
        patchNode({ edgeId: "" })
      }
      setModal(null)
    }, t("harness.modals.connectedNodeToast"))

  const rtFields: Array<[keyof typeof INIT_RT, string, string?]> =
    rt.type === "a2a" ? [["baseUrl", t("harness.modals.a2aUrlPlaceholder")], ["token", t("harness.modals.bearerPlaceholder"), "password"]]
      : rt.type === "ai4j-sdk" ? [["model", t("harness.modals.overrideModelPlaceholder")], ["apiKey", t("harness.modals.dedicatedKeyPlaceholder"), "password"]] : []
  const nodeFields: Array<[keyof typeof INIT_NODE, string, string?, boolean?]> =
    node.kind === "remote" ? [["name", t("harness.modals.nodeNamePlaceholder"), "text", false], ["url", "http://host:port", "text", true], ["token", t("harness.modals.authTokenPlaceholder"), "password", true]]
      : [["edgeId", t("harness.modals.edgeIdPlaceholder"), "text", true], ["edgeTags", t("harness.modals.edgeTagsPlaceholder"), "text", true]]

  return (
    <div className="flex h-full min-h-0 w-full overflow-hidden bg-[var(--ai4j-surface-0)]">
      <aside style={{ width: sidebarPane.size }} className="flex shrink-0 flex-col border-r border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)]">
        <div data-tauri-drag-region onMouseDown={handleTitlebarMouseDown} className={cn("space-y-2 border-b border-[var(--ai4j-border-subtle)] p-3 select-none", isMacTauriDesktop() && "pt-9")}>
          <button type="button" onClick={() => (props.onBackToChat ? props.onBackToChat() : props.onSwitchToHarnessChat())} className="flex w-full cursor-pointer items-center gap-2 rounded-xl px-2.5 py-1.5 text-[12.5px] font-medium text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] active:scale-[0.98]">
            <ArrowLeft className="h-3.5 w-3.5" /><span>{t("harness.backToChat")}</span>
          </button>
          <DropdownMenu>
            <DropdownMenuTrigger asChild>
              <button type="button" className="flex w-full cursor-pointer items-center justify-between gap-2 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-2.5 py-2 text-left text-[12px] shadow-2xs transition-colors hover:border-[var(--ai4j-border-strong)]">
                <div className="flex min-w-0 items-center gap-1.5">
                  {loading ? <Loader2 className="h-3.5 w-3.5 shrink-0 animate-spin text-[var(--ai4j-accent)]" /> : <Folder className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" />}
                  <span className="truncate font-semibold text-[var(--ai4j-text-primary)]">{props.workspaceName || t("sidebar.workspaces")}</span>
                </div>
                <ChevronDown className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
              </button>
            </DropdownMenuTrigger>
            <DropdownMenuContent align="start" className="w-[192px]">
              <DropdownMenuLabel>{t("harness.switchWorkspaceLedger")}</DropdownMenuLabel>
              {workspaces.map((ws) => {
                const isActive = Boolean(normalizedWsPath && (ws.workspace || "").replace(/\\/g, "/").toLowerCase() === normalizedWsPath)
                return (
                  <DropdownMenuItem key={ws.workspace} onSelect={() => { if (!isActive && ws.workspace) void props.onSwitchWorkspace?.(ws.workspace) }} className={cn(isActive && "bg-[var(--ai4j-accent-soft)] font-medium text-[var(--ai4j-accent)]")}>
                    <span className="flex-1 truncate">{ws.workspaceName || ws.workspace}</span>{isActive && <Check className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" />}
                  </DropdownMenuItem>
                )
              })}
            </DropdownMenuContent>
          </DropdownMenu>
          <div className="px-1 font-mono text-[10.5px] text-[var(--ai4j-text-dim)]">{t("harness.builtinLedger")}</div>
        </div>

        <nav className="min-h-0 flex-1 space-y-4 overflow-y-auto px-2.5 py-3">
          {navGroups.map((grp) => {
            const isSystem = grp.id === "system"
            const groupOpen = !isSystem || systemNavExpanded || nav === "presets" || nav === "system"
            const groupLabel = t(`harness.groups.${grp.id}`)
            return (
              <div key={grp.id}>
                {isSystem ? (
                  <button type="button" onClick={() => setSystemNavExpanded((v) => !v)} className="flex w-full cursor-pointer items-center justify-between px-2.5 pb-1 text-[10.5px] font-semibold tracking-wider text-[var(--ai4j-text-dim)] uppercase hover:text-[var(--ai4j-text-primary)]">
                    <span>{groupLabel}</span><ChevronDown className={cn("h-3 w-3 transition-transform", !groupOpen && "-rotate-90")} />
                  </button>
                ) : <div className="px-2.5 pb-1 text-[10.5px] font-semibold tracking-wider text-[var(--ai4j-text-dim)] uppercase">{groupLabel}</div>}
                {groupOpen && (
                  <div className="space-y-0.5">
                    {grp.items.map((item) => {
                      const Icon = item.icon
                      const active = nav === item.id
                      return (
                        <button key={item.id} type="button" data-testid={`harness-nav-${item.id}`} onClick={() => setNav(item.id, { ...(item.id === "work" ? { taskId: null } : {}), ...(item.id === "agentSquad" ? { agentId: null } : {}) })} className={cn("flex w-full cursor-pointer items-center justify-between gap-2 rounded-xl px-2.5 py-2 text-left text-[12.5px] transition-colors active:scale-[0.99]", active ? "bg-[var(--ai4j-surface-elevated)] font-semibold text-[var(--ai4j-text-primary)] shadow-2xs ring-1 ring-[var(--ai4j-border-default)]" : "text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]")}>
                          <span className="flex min-w-0 items-center gap-2"><Icon className={cn("h-3.5 w-3.5 shrink-0", active ? "text-[var(--ai4j-accent)]" : "text-[var(--ai4j-text-dim)]")} /><span className="truncate">{item.label}</span></span>
                          {typeof item.count === "number" && item.count > 0 && <span className={cn("shrink-0 font-mono text-[10.5px]", item.alert ? "rounded-full bg-amber-500/15 px-1.5 py-0.5 font-semibold text-amber-700 dark:text-amber-300" : "text-[var(--ai4j-text-dim)]")}>{item.count}</span>}
                        </button>
                      )
                    })}
                  </div>
                )}
              </div>
            )
          })}
        </nav>

        <div className="flex items-center justify-between border-t border-[var(--ai4j-border-subtle)] px-2.5 py-2 text-[11px] text-[var(--ai4j-text-muted)]">
          <Tip content={t("harness.policyTip")}>
            <button type="button" onClick={() => setNav("system")} className="inline-flex min-w-0 cursor-pointer items-center gap-1.5 rounded-lg px-1.5 py-1 font-mono text-[10.5px] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]">
              <span className={cn("h-1.5 w-1.5 shrink-0 rounded-full", isStrict ? "bg-amber-500" : "bg-emerald-500")} />
              <span className="truncate">{isStrict ? t("harness.policyStrict") : t("harness.policyStandard")}</span>
            </button>
          </Tip>
          <div className="flex shrink-0 items-center gap-0.5">
            {props.onOpenSettings && <Tip content={t("sidebar.settings")}><button type="button" onClick={props.onOpenSettings} aria-label={t("sidebar.settings")} className={ICON_BTN}><Settings className="h-3.5 w-3.5" /></button></Tip>}
            <Tip content={t("common.switchLanguage")}>
              <button type="button" onClick={() => toggleAppLanguage()} aria-label={t("common.switchLanguage")} className="inline-flex cursor-pointer items-center gap-0.5 rounded-lg px-1.5 py-1 font-mono text-[10.5px] text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]">
                <Languages className="h-3 w-3" /><span>{isEn ? "EN" : "中"}</span>
              </button>
            </Tip>
            {props.onToggleTheme && <Tip content={t("common.toggleTheme")}><button type="button" onClick={props.onToggleTheme} aria-label={t("common.toggleTheme")} className={ICON_BTN}>{theme === "dark" ? <Sun className="h-3.5 w-3.5" /> : <Moon className="h-3.5 w-3.5" />}</button></Tip>}
          </div>
        </div>
      </aside>
      <ResizeHandle edge="grow-right" currentSize={sidebarPane.size} minSize={180} maxSize={360} onResize={sidebarPane.setSize} onReset={sidebarPane.resetSize} />

      <div className="flex min-w-0 flex-1 flex-col overflow-hidden bg-[var(--ai4j-surface-0)]">
        <header data-tauri-drag-region onMouseDown={handleTitlebarMouseDown} className={cn("flex h-12 shrink-0 select-none items-center justify-between gap-3 border-b border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-6", hasOverlayWindowControls() && "pr-[148px]")}>
          <div className="flex min-w-0 items-baseline gap-2.5">
            <h1 className="truncate text-[14.5px] font-semibold tracking-tight text-[var(--ai4j-text-primary)]">{t(`harness.nav.${nav}.title`)}</h1>
            <span className="hidden truncate text-[12px] text-[var(--ai4j-text-dim)] md:inline">{t(`harness.nav.${nav}.subtitle`)}</span>
          </div>
          <div className="flex shrink-0 items-center gap-2">
            {props.onOpenCommandPalette && (
              <Tip content={t("harness.commandPaletteTip")} shortcut="Ctrl+K">
                <button type="button" onClick={props.onOpenCommandPalette} className="inline-flex h-7 cursor-pointer items-center gap-1.5 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2 text-[11px] text-[var(--ai4j-text-muted)] hover:border-[var(--ai4j-border-strong)] hover:text-[var(--ai4j-text-primary)]"><Search className="h-3 w-3" /><span className="font-mono">Ctrl K</span></button>
              </Tip>
            )}
            <Tip content={t("harness.refreshTip")}>
              <button type="button" disabled={isRefreshing || loading} onClick={() => void triggerRefresh(false)} aria-label={t("common.refresh")} className={cn(ICON_BTN, "disabled:opacity-50")}>
                <RefreshCw className={cn("h-3.5 w-3.5", (isRefreshing || loading) && "animate-spin text-[var(--ai4j-accent)]")} />
              </button>
            </Tip>
            {nav === "overview" && <Button size="sm" variant="outline" onClick={() => props.onSwitchToHarnessChat(t("harness.generateBriefPrompt"))}><Sparkles className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" /><span>{t("harness.generateBrief")}</span></Button>}
          </div>
        </header>

        {showSkeleton ? (
          <div className="min-h-0 flex-1 overflow-y-auto px-7 py-6">
            <div className="mx-auto max-w-6xl space-y-5">
              <div className="flex items-center gap-2 text-[12px] text-[var(--ai4j-text-dim)]"><Loader2 className="h-3.5 w-3.5 animate-spin text-[var(--ai4j-accent)]" /><span>{t("harness.loadingWorkspace")}</span></div>
              {[88, 220].map((h, row) => (
                <div key={h} className={row === 0 ? "grid grid-cols-2 gap-3 sm:grid-cols-4" : "grid grid-cols-1 gap-4 lg:grid-cols-2"}>
                  {[0, 1, 2, 3].map((i) => <div key={i} style={{ height: h }} className="animate-pulse rounded-2xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]" />)}
                </div>
              ))}
            </div>
          </div>
        ) : nav === "overview" ? <HarnessOverviewTab ctx={subCtx} />
          : nav === "center" ? <CenterOpsPanel daemonClient={client} projectKey={centerProjectKey} onToast={props.onToast} />
          : nav === "work" ? <HarnessWorkBoardTab ctx={subCtx} initialSubMode={workSubMode} initialTaskId={focusedTaskId} />
          : nav === "live" ? <HarnessLiveFloorTab ctx={subCtx} />
          : nav === "approvals" ? <HarnessApprovalsTab ctx={subCtx} />
          : nav === "ledger" ? <HarnessLedgerTab ctx={subCtx} />
          : nav === "agentSquad" ? <HarnessAgentSquadTab ctx={subCtx} initialSelectedAgentId={focusedAgentId} />
          : nav === "providers" ? <HarnessProvidersTab ctx={subCtx} />
          : nav === "presets" ? <HarnessPresetsTab ctx={subCtx} />
          : <HarnessSystemTab ctx={subCtx} />}
      </div>

      <CompactModal
        open={modal !== null} onOpenChange={(o) => !o && setModal(null)}
        title={t(modal === "runtime" ? "harness.modals.addRuntimeTitle" : "harness.modals.addNodeTitle")}
        footer={
          <>
            <Button size="sm" variant="ghost" onClick={() => setModal(null)}>{t("common.cancel")}</Button>
            <Button size="sm" variant="primary" disabled={modal === "runtime" ? !rt.name.trim() || busyAction === "create-rt" : busyAction === "add-node" || (node.kind === "remote" ? !node.name.trim() || !node.url.trim() : !node.edgeId.trim())} onClick={modal === "runtime" ? submitRuntime : submitNode}>
              {t(modal === "runtime" ? "harness.modals.addAndProbe" : "harness.modals.connectAction")}
            </Button>
          </>
        }
      >
        {modal === "runtime" ? (
          <>
            <SegmentedControl<"acp" | "a2a" | "ai4j-sdk"> value={rt.type} onValueChange={(type) => patchRt({ type })} fullWidth className="font-mono" options={[{ value: "acp", label: "acp" }, { value: "a2a", label: "a2a" }, { value: "ai4j-sdk", label: "ai4j-sdk" }]} />
            {rt.type === "acp" && acpPresets.length > 0 && <AcpPresetPicker presets={acpPresets} detectedInstallations={overview?.detectedInstallations} currentCommand={rt.command} onPick={(p) => patchRt({ name: p.name, command: p.command, args: p.args })} />}
            <Input type="text" value={rt.name} onChange={(e) => patchRt({ name: e.target.value })} placeholder={t("harness.modals.instanceNamePlaceholder")} className="h-9 rounded-xl text-[12.5px]" />
            {rt.type === "acp" ? (
              <div className="grid grid-cols-2 gap-2">
                <Input type="text" value={rt.command} onChange={(e) => patchRt({ command: e.target.value })} placeholder={t("harness.modals.commandPlaceholder")} className={MODAL_INP} />
                <Input type="text" value={rt.args} onChange={(e) => patchRt({ args: e.target.value })} placeholder={t("harness.modals.argsPlaceholder")} className={MODAL_INP} />
              </div>
            ) : rtFields.map(([k, ph, type]) => <Input key={k} type={type ?? "text"} value={rt[k]} onChange={(e) => patchRt({ [k]: e.target.value })} placeholder={ph} className={MODAL_INP} />)}
          </>
        ) : (
          <>
            <SegmentedControl<"remote" | "edge"> value={node.kind} onValueChange={(kind) => patchNode({ kind })} fullWidth options={[{ value: "remote", label: t("harness.modals.remoteDaemon") }, { value: "edge", label: t("harness.modals.edgeNode") }]} />
            {nodeFields.map(([k, ph, type, mono]) => <Input key={k} type={type ?? "text"} value={node[k]} onChange={(e) => patchNode({ [k]: e.target.value })} placeholder={ph} className={mono ? MODAL_INP : "h-9 rounded-xl text-[12.5px]"} />)}
          </>
        )}
      </CompactModal>
    </div>
  )
}

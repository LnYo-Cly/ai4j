import {
  ArrowLeft, BookOpen, Check, ChevronDown, Folder, Loader2, RefreshCw, Search, WifiOff,
} from "lucide-react"
import { lazy, Suspense, useCallback, useEffect, useMemo, useRef, useState } from "react"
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
import { CENTER_BINDINGS_UPDATED_EVENT, emitCenterBindingsUpdated, useCenterBindings } from "@/hooks/useCenterBindings"
import { rehydrateSavedHttpTrusts } from "@/hooks/useCenterHttpTrust"
import { DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuLabel, DropdownMenuTrigger } from "@/components/ui/dropdown-menu"
import { Input } from "@/components/ui/input"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { Tip } from "@/components/ui/tooltip"
import { handleTitlebarMouseDown, hasOverlayWindowControls, isMacTauriDesktop } from "@/components/WindowControls"
import { fetchHubLedgerOverview, resolveTransparentHubRoute } from "@/lib/transparentHubLedger"
import type { CenterConnectivityStatus, ProjectBindingEntry } from "@/lib/centerIsolation"
import { restoreCenterSessions, subscribeSessions } from "@/api/centerSessions"
import { hasCenterAuth, loadCenterProfiles } from "@/lib/centerProfiles"

const currentHubAuthKey = (): string => {
  try {
    return loadCenterProfiles().profiles.filter(hasCenterAuth).map((p) => `${p.id}:${p.lastConnectedAt}`).join("|")
  } catch { return "" }
}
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
  activeRuntimeId?: string | null
  activeRuntimeModel?: string | null
  onSessionSnapshot?: (snap: SessionSnapshot) => void
  theme?: "light" | "dark"
  embeddedInPane?: boolean
  initialNav?: HarnessNavId
  initialNavNonce?: number
  onToggleTheme?: () => void
  onOpenCommandPalette?: () => void
  onBackToChat?: () => void
  onOpenModels?: () => void
  onOpenAgents?: () => void
  onOpenSettings?: () => void
  onSwitchWorkspace?: (workspacePath: string) => Promise<void> | void
  onRefresh: () => Promise<void> | void
  onSwitchNode: (node: RemoteNodeConnection) => Promise<void> | void
  onSwitchToHarnessChat: (taskPrompt?: string) => void
  onOpenFile?: (path: string, opts?: { startLine?: number; endLine?: number; preferDiff?: boolean }) => void
  onOpenInLivePreview?: (target: string) => void
  onToast: (msg: string) => void
  projectBindingsOverride?: ProjectBindingEntry[]
  centerConnectivityOverride?: Record<string, CenterConnectivityStatus>
}

const DocSyncConflictPane = lazy(() => import("@/panes/DocSyncConflictPane").then((m) => ({ default: m.DocSyncConflictPane })))
const DutyGovernancePane = lazy(() => import("@/panes/DutyGovernancePane").then((m) => ({ default: m.DutyGovernancePane })))
const FleetTopologyPane = lazy(() => import("@/panes/FleetTopologyPane").then((m) => ({ default: m.FleetTopologyPane })))

const INIT_RT = { name: "", type: "acp" as "ai4j-sdk" | "acp" | "a2a", command: "opencode", args: "acp", baseUrl: "http://127.0.0.1:8090", token: "", model: "", apiKey: "" }
const INIT_NODE = { kind: "remote" as "remote" | "edge", name: "", url: "", token: "", edgeId: "", edgeTags: "ops, gpu" }
const ICON_BTN = "rounded-lg p-1.5 text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
const MODAL_INP = "h-9 rounded-xl font-mono text-[12px]"

export function HarnessView(props: HarnessViewProps) {
  const { client, overview: localOverview, loading = false, workspaces = [] } = props
  const { t } = useTranslation()
  const { projectBindings, centerConnectivity } = useCenterBindings({
    daemonClient: client, workspacesCount: workspaces.length,
    overrideBindings: props.projectBindingsOverride, overrideConnectivity: props.centerConnectivityOverride,
  })
  const hubRoute = useMemo(
    () => resolveTransparentHubRoute({ workspacePath: props.workspacePath, bindings: projectBindings, connectivity: centerConnectivity }),
    [props.workspacePath, projectBindings, centerConnectivity],
  )
  const [hubState, setHubState] = useState<{ overview: HarnessOverview | null; loading: boolean; error: string | null }>({ overview: null, loading: false, error: null })
  const hubBinding = hubRoute.binding
  const hubLoadingRef = useRef(false)
  const hubAuthKeyRef = useRef("")
  const hubStateRef = useRef(hubState)
  hubStateRef.current = hubState
  const hubReload = useCallback(async () => {
    if (!hubBinding || hubBinding.authority !== "REMOTE_CENTER_REQUIRED") return
    hubLoadingRef.current = true
    hubAuthKeyRef.current = currentHubAuthKey()
    setHubState((prev) => ({ ...prev, loading: true, error: null }))
    try {
      await rehydrateSavedHttpTrusts()
      await restoreCenterSessions(client).catch(() => undefined)
      hubAuthKeyRef.current = currentHubAuthKey()
      const mapped = await fetchHubLedgerOverview(hubBinding)
      hubLoadingRef.current = false
      hubStateRef.current = { overview: mapped, loading: false, error: null }
      setHubState(hubStateRef.current)
      void client.request("POST", "/harness/center/connectivity", { centerId: hubBinding.centerId, reachable: true }).catch(() => undefined)
      emitCenterBindingsUpdated()
    } catch (err) {
      hubLoadingRef.current = false
      const message = err instanceof Error ? err.message : String(err)
      hubStateRef.current = { overview: null, loading: false, error: message }
      setHubState(hubStateRef.current)
      void client.request("POST", "/harness/center/connectivity", { centerId: hubBinding.centerId, reachable: false, error: message }).catch(() => undefined)
      emitCenterBindingsUpdated()
    }
  }, [client, hubBinding])
  const hubScopeKey = hubBinding?.scopeKey ?? ""
  useEffect(() => {
    if (hubRoute.mode === "local") { setHubState({ overview: null, loading: false, error: null }); return }
    setHubState((prev) => (prev.overview || prev.error ? prev : { ...prev, loading: true }))
    void hubReload()
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [hubRoute.mode, hubScopeKey])
  useEffect(() => {
    if (hubRoute.mode === "local" || typeof window === "undefined") return
    const onBindingsUpdated = () => {
      if (hubLoadingRef.current) return
      const authKey = currentHubAuthKey()
      if (hubAuthKeyRef.current === authKey) return
      void hubReload()
    }
    const unsubscribe = subscribeSessions(() => {
      if (hubBinding && !loadCenterProfiles().profiles.some(p => p.id === hubBinding.centerId && hasCenterAuth(p))) {
        setHubState({ overview: null, loading: false, error: "HUB_AUTH_REQUIRED" })
      }
    })
    window.addEventListener(CENTER_BINDINGS_UPDATED_EVENT, onBindingsUpdated)
    return () => {
      unsubscribe()
      window.removeEventListener(CENTER_BINDINGS_UPDATED_EVENT, onBindingsUpdated)
    }
  }, [hubRoute.mode, hubReload])
  const effectiveLocalOverview = (localOverview as ({ authority?: string } & HarnessOverview) | null)?.authority === "REMOTE_CENTER_REQUIRED" ? null : localOverview
  const overview = hubRoute.mode === "local" ? effectiveLocalOverview : hubRoute.mode === "center" ? hubState.overview : null
  const hubDisconnected = hubRoute.mode === "center_disconnected" || (hubRoute.mode === "center" && Boolean(hubState.error))
  const refreshOverview = hubRoute.mode === "local" ? props.onRefresh : hubReload

  const [navState, setNavState] = useState<{ nav: HarnessNavId; workSubMode: WorkBoardSubMode; taskId: string | null; agentId: string | null }>({
    nav: props.initialNav ?? "overview", workSubMode: "board", taskId: null, agentId: null,
  })
  const { nav, workSubMode, taskId: focusedTaskId, agentId: focusedAgentId } = navState
  const setNav = (next: HarnessNavId, extra?: Partial<typeof navState>) => setNavState((prev) => ({ ...prev, ...(next === "center" ? { taskId: null } : {}), ...extra, nav: next }))
  useEffect(() => {
    if (props.initialNav) setNavState((prev) => ({ ...prev, nav: props.initialNav! }))
  }, [props.initialNav, props.initialNavNonce])
  const [busyAction, setBusyAction] = useState<string | null>(null)
  const [isRefreshing, setIsRefreshing] = useState(false)
  const [modal, setModal] = useState<"runtime" | "node" | null>(null)
  const [rt, setRt] = useState(INIT_RT)
  const [node, setNode] = useState(INIT_NODE)
  const patchRt = (p: Partial<typeof INIT_RT>) => setRt((prev) => ({ ...prev, ...p }))
  const patchNode = (p: Partial<typeof INIT_NODE>) => setNode((prev) => ({ ...prev, ...p }))

  useEffect(() => {
    if (hubRoute.mode === "local" && props.workspacePath && !overview) void props.onRefresh()
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [props.workspacePath])

  const triggerRefresh = async (silent = false) => {
    if (isRefreshing) return
    setIsRefreshing(true)
    try {
      await refreshOverview()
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
  const attentionCount = (overview?.escalations ?? []).filter((e) => e.status === "OPEN").length + (overview?.decisions ?? []).filter((d) => d.status === "PROPOSED").length + (overview?.tasks ?? []).filter((x) => x.status === "IN_REVIEW").length
  const liveRunningCount = (overview?.agents?.workerRunning ?? 0) + (overview?.agents?.subagentRunning ?? 0) + (overview?.agents?.teamRunning ?? 0)
  const primarySection =
    nav === "overview" ? "overview"
      : nav === "work" ? "work"
        : nav === "live" || nav === "agentSquad" || nav === "providers" ? "runtime"
          : nav === "approvals" || nav === "ledger" || nav === "duty" ? "governance"
            : "system"

  const primaryNavItems = useMemo(
    () => [
      { id: "overview" as const, target: "overview" as HarnessNavId, testId: "harness-nav-overview", label: t("harness.nav.primary.overview"), count: undefined as number | undefined, alert: false },
      { id: "work" as const, target: "work" as HarnessNavId, testId: "harness-nav-work", label: t("harness.nav.primary.work"), count: overview?.tasks?.length ?? 0, alert: false },
      { id: "runtime" as const, target: "live" as HarnessNavId, testId: "harness-nav-live", label: t("harness.nav.primary.runtime"), count: liveRunningCount || undefined, alert: false },
      { id: "governance" as const, target: "approvals" as HarnessNavId, testId: "harness-nav-approvals", label: t("harness.nav.primary.governance"), count: attentionCount || undefined, alert: attentionCount > 0 },
      { id: "system" as const, target: "system" as HarnessNavId, testId: "harness-nav-system", label: t("harness.nav.primary.system"), count: undefined as number | undefined, alert: false },
    ],
    [overview?.tasks?.length, liveRunningCount, attentionCount, t],
  )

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
    providerConfig: props.providerConfig, activeModel: props.activeModel,
    activeRuntimeId: props.activeRuntimeId, activeRuntimeModel: props.activeRuntimeModel,
    busyAction, runAction, onSessionSnapshot: props.onSessionSnapshot, onRefreshOverview: refreshOverview,
    onNavigate: (nextNav, opts) => setNav(nextNav, { ...(opts?.workSubTab ? { workSubMode: opts.workSubTab } : {}), ...(opts?.taskId ? { taskId: opts.taskId } : {}), ...(opts?.agentId ? { agentId: opts.agentId } : {}) }),
    onSwitchToHarnessChat: props.onSwitchToHarnessChat, onOpenModels: props.onOpenModels, onOpenAgents: props.onOpenAgents ?? props.onOpenSettings,
    onOpenFile: props.onOpenFile, onOpenInLivePreview: props.onOpenInLivePreview, onSwitchNode: props.onSwitchNode, onToast: props.onToast,
    onOpenRuntimeModal: (prefill) => {
      if (prefill) patchRt({ ...(prefill.runtimeType ? { type: prefill.runtimeType } : {}), ...(prefill.name !== undefined ? { name: prefill.name } : {}), ...(prefill.command !== undefined ? { command: prefill.command } : {}), ...(prefill.args !== undefined ? { args: prefill.args } : {}) })
      setModal("runtime")
    },
    onOpenNodeModal: () => setModal("node"),
  }

  const centerProjectKey = hubBinding?.projectId || (overview?.scopeKey && !overview.scopeKey.startsWith("/") && !/^[a-zA-Z]:[\\/]/.test(overview.scopeKey) && overview.scopeKey !== "default" ? overview.scopeKey : undefined)
  const showSkeleton = (loading || hubState.loading) && !overview && nav !== "center"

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

  const runtimeSubSwitcher = (
    <SegmentedControl<"live" | "agentSquad" | "providers">
      size="sm"
      value={nav === "agentSquad" || nav === "providers" ? nav : "live"}
      onValueChange={(next) => setNav(next, next === "agentSquad" ? { agentId: null } : undefined)}
      options={[
        { value: "live", label: t("harness.nav.live.title"), count: liveRunningCount || undefined },
        { value: "agentSquad", label: t("harness.nav.agentSquad.title"), count: (overview?.agentBlueprints?.length ?? 0) + (overview?.squadRuns?.length ?? 0) || undefined },
        { value: "providers", label: t("harness.nav.providers.title"), count: overview?.runtimes?.length ?? 0 },
      ]}
    />
  )

  const showWindowChrome = !props.embeddedInPane
  const overlayControlsInset = showWindowChrome && hasOverlayWindowControls()

  return (
    <div data-testid="harness-control-plane" className="flex h-full min-h-0 w-full flex-col overflow-hidden bg-[var(--ai4j-surface-0)]">
      <header
        data-tauri-drag-region={showWindowChrome || undefined}
        onMouseDown={showWindowChrome ? handleTitlebarMouseDown : undefined}
        className={cn(
          "@container/harness-hdr flex shrink-0 select-none items-center justify-between border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)]",
          props.embeddedInPane
            ? "h-11 gap-2 px-4"
            : cn(
                "gap-3 px-5",
                showWindowChrome && isMacTauriDesktop() && "pt-9",
                showWindowChrome && isMacTauriDesktop() ? "min-h-12 pb-1.5" : "h-12",
                overlayControlsInset && "pr-[148px]",
              ),
        )}
      >
        <div className="flex min-w-0 flex-1 items-center gap-2">
          {!props.embeddedInPane && (
            <>
              <button
                type="button"
                data-testid="harness-back-to-chat"
                onClick={() => (props.onBackToChat ? props.onBackToChat() : props.onSwitchToHarnessChat())}
                className="inline-flex h-7 shrink-0 cursor-pointer items-center gap-1.5 rounded-lg px-2 text-xs font-medium text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]"
              >
                <ArrowLeft className="h-3.5 w-3.5" />
                <span>{t("harness.backToChat")}</span>
              </button>
              <DropdownMenu>
                <DropdownMenuTrigger asChild>
                  <button type="button" className="inline-flex h-7 max-w-[180px] cursor-pointer items-center gap-1.5 rounded-lg bg-[var(--ai4j-surface-1)] px-2.5 text-xs transition-colors hover:bg-[var(--ai4j-surface-2)]">
                    {loading ? <Loader2 className="h-3.5 w-3.5 shrink-0 animate-spin text-[var(--ai4j-accent)]" /> : <Folder className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-muted)]" />}
                    <span className="truncate font-semibold text-[var(--ai4j-text-primary)]">{props.workspaceName || t("sidebar.workspaces")}</span>
                    {hubRoute.mode !== "local" && (
                      <span data-testid="harness-mode-badge" data-mode={hubRoute.mode} className="shrink-0 rounded-[var(--ai4j-radius-xs)] bg-[var(--ai4j-accent-soft)] px-1.5 py-0.5 text-xs font-medium text-[var(--ai4j-accent-text)]">
                        {t("transparentHub.route.connected")}
                      </span>
                    )}
                    {hubRoute.mode === "local" && props.workspacePath && (
                      <span data-testid="harness-mode-badge" data-mode="local" className="shrink-0 rounded-[var(--ai4j-radius-xs)] bg-[var(--ai4j-alpha-soft)] px-1.5 py-0.5 text-xs font-medium text-[var(--ai4j-text-muted)]">
                        {t("transparentHub.route.local")}
                      </span>
                    )}
                    <ChevronDown className="h-3 w-3 shrink-0 text-[var(--ai4j-text-dim)]" />
                  </button>
                </DropdownMenuTrigger>
                <DropdownMenuContent align="start" className="w-[212px]">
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
            </>
          )}

          <nav
            aria-label={t("harness.nav.overview.title")}
            data-testid="harness-top-nav"
            className={cn(
              "flex min-w-0 flex-1 items-center gap-1 overflow-x-auto [scrollbar-width:none]",
              !props.embeddedInPane && "ml-2",
            )}
          >
            {primaryNavItems.map((item) => {
              const active = primarySection === item.id
              return (
                <button
                  key={item.id}
                  type="button"
                  data-testid={item.testId}
                  aria-current={active ? "page" : undefined}
                  onClick={() => setNav(item.target, { ...(item.target === "work" ? { taskId: null } : {}), ...(item.target === "live" ? { agentId: null } : {}) })}
                  className={cn(
                    "inline-flex h-7 shrink-0 cursor-pointer items-center gap-1.5 rounded-lg px-2.5 text-xs transition-colors duration-150",
                    active
                      ? "bg-[var(--ai4j-surface-2)] font-medium text-[var(--ai4j-text-primary)]"
                      : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
                  )}
                >
                  <span className="whitespace-nowrap">{item.label}</span>
                  {typeof item.count === "number" && item.count > 0 && (
                    <span className={cn("font-mono text-xs tabular-nums", item.alert ? "rounded-full bg-[var(--radix-amber-3)] px-1.5 py-0 font-semibold text-[var(--radix-amber-11)]" : "text-[var(--ai4j-text-dim)]")}>
                      {item.count}
                    </span>
                  )}
                </button>
              )
            })}
          </nav>
        </div>

        <div className="flex shrink-0 items-center gap-1.5">
          {nav === "overview" && (
            <Tip content={t("harness.generateBrief")}>
              <Button
                size="sm"
                variant="secondary"
                aria-label={t("harness.generateBrief")}
                onClick={() => props.onSwitchToHarnessChat(t("harness.generateBriefPrompt"))}
                className="shrink-0"
              >
                <BookOpen className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" />
                <span className={cn(props.embeddedInPane && "hidden @[540px]/harness-hdr:inline")}>
                  {t("harness.generateBrief")}
                </span>
              </Button>
            </Tip>
          )}
          {props.onOpenCommandPalette && !props.embeddedInPane && (
            <Tip content={t("harness.commandPaletteTip")} shortcut="Ctrl+K">
              <button type="button" onClick={props.onOpenCommandPalette} className="hidden h-7 cursor-pointer items-center gap-1.5 rounded-lg bg-[var(--ai4j-surface-1)] px-2.5 text-xs text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-surface-2)] hover:text-[var(--ai4j-text-primary)] lg:inline-flex"><Search className="h-3 w-3" /><span className="font-mono">Ctrl K</span></button>
            </Tip>
          )}
          <Tip content={t("harness.refreshTip")}>
            <button type="button" disabled={isRefreshing || loading} onClick={() => void triggerRefresh(false)} aria-label={t("common.refresh")} className={cn(ICON_BTN, "disabled:opacity-50")}>
              <RefreshCw className={cn("h-3.5 w-3.5", (isRefreshing || loading) && "animate-spin text-[var(--ai4j-accent)]")} />
            </button>
          </Tip>
        </div>
      </header>

      <div className="flex min-h-0 min-w-0 flex-1 flex-col overflow-hidden bg-[var(--ai4j-surface-0)]">
        {!showSkeleton && (nav === "agentSquad" || nav === "providers") && (
          <div className={cn("flex shrink-0 items-center justify-between gap-3 overflow-x-auto bg-[var(--ai4j-surface-0)] pt-3 pb-1.5 [scrollbar-width:none]", props.embeddedInPane ? "px-4" : "px-6")}>{runtimeSubSwitcher}</div>
        )}
        {!showSkeleton && primarySection === "governance" && (
          <div className={cn("flex shrink-0 items-center justify-between gap-3 overflow-x-auto bg-[var(--ai4j-surface-0)] pt-3 pb-1.5 [scrollbar-width:none]", props.embeddedInPane ? "px-4" : "px-6")}>
            <SegmentedControl<"approvals" | "ledger" | "duty">
              size="sm"
              value={nav === "ledger" || nav === "duty" ? nav : "approvals"}
              onValueChange={(next) => setNav(next)}
              options={[
                { value: "approvals", label: t("harness.nav.approvals.title"), count: attentionCount || undefined },
                { value: "ledger", label: t("harness.nav.ledger.title"), count: (overview?.decisions?.length ?? 0) + (overview?.facts?.length ?? 0) + (overview?.relations?.length ?? 0) },
                { value: "duty", label: t("ade.archiveDutyBtn") },
              ]}
            />
          </div>
        )}
        {!showSkeleton && primarySection === "system" && (
          <div className={cn("flex shrink-0 items-center justify-between gap-3 overflow-x-auto bg-[var(--ai4j-surface-0)] pt-3 pb-1.5 [scrollbar-width:none]", props.embeddedInPane ? "px-4" : "px-6")}>
            <SegmentedControl<"system" | "topology" | "docsync" | "center" | "presets">
              size="sm"
              testIdPrefix="harness-subnav"
              value={nav === "center" || nav === "presets" || nav === "topology" || nav === "docsync" ? nav : "system"}
              onValueChange={(next) => setNav(next)}
              options={[
                { value: "system", label: t("harness.nav.system.title") },
                { value: "topology", label: t("ade.archiveFleetBtn") },
                { value: "docsync", label: t("ade.archiveDocSyncBtn") },
                { value: "center", label: t("harness.nav.centerShort") },
                { value: "presets", label: t("harness.nav.presets.title"), count: (overview?.presets?.length ?? 0) + (overview?.verticalCatalog?.length ?? 0) || undefined },
              ]}
            />
          </div>
        )}

        {hubDisconnected && nav !== "center" ? (
          <div data-testid="harness-hub-disconnected" className="flex min-h-0 flex-1 items-center justify-center p-6">
            <div className="max-w-md rounded-[var(--ai4j-radius-lg)] border border-[var(--ai4j-danger-border)] bg-[var(--ai4j-danger-soft)] p-5 text-xs text-[var(--ai4j-danger)]">
              <div className="flex items-center gap-2 text-[14px] font-semibold">
                <WifiOff className="h-4 w-4 shrink-0" aria-hidden="true" />
                <span>{t("transparentHub.route.disconnectedTitle")}</span>
              </div>
              <p className="mt-2 leading-relaxed">{t("transparentHub.route.disconnectedBody")}</p>
              {hubState.error && <p data-testid="harness-hub-disconnected-detail" className="mt-1 font-mono">{t("transparentHub.route.fetchFailed", { message: hubState.error })}</p>}
              <div className="mt-3">
                <Button size="sm" variant="outline" data-testid="harness-hub-retry-btn" onClick={() => void hubReload()}>
                  <RefreshCw className="h-3.5 w-3.5" aria-hidden="true" />
                  <span>{t("transparentHub.route.retry")}</span>
                </Button>
              </div>
            </div>
          </div>
        ) : showSkeleton ? (
          <div className="min-h-0 flex-1 overflow-y-auto px-7 py-6">
            <div className="mx-auto max-w-6xl space-y-5">
              <div className="flex items-center gap-2 text-xs text-[var(--ai4j-text-dim)]"><Loader2 className="h-3.5 w-3.5 animate-spin text-[var(--ai4j-accent)]" /><span>{t("harness.loadingWorkspace")}</span></div>
              {[88, 220].map((h, row) => (
                <div key={h} className={row === 0 ? "grid grid-cols-[repeat(auto-fit,minmax(150px,1fr))] gap-3" : "grid grid-cols-1 gap-4 lg:grid-cols-2"}>
                  {[0, 1, 2, 3].map((i) => <div key={i} style={{ height: h }} className="animate-pulse rounded-2xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]" />)}
                </div>
              ))}
            </div>
          </div>
        ) : nav === "overview" ? <HarnessOverviewTab ctx={subCtx} />
          : nav === "center" ? <CenterOpsPanel
            key={hubScopeKey} daemonClient={client} projectKey={centerProjectKey} workspacePath={props.workspacePath}
            boundCenterId={hubBinding?.centerId} initialDispatchTaskId={hubBinding ? focusedTaskId ?? undefined : undefined}
            adminOnly={hubRoute.mode !== "local"} onProjectBound={() => emitCenterBindingsUpdated()} onToast={props.onToast}
          />
          : nav === "work" ? <HarnessWorkBoardTab key={hubScopeKey} ctx={subCtx} hubBinding={hubBinding} initialSubMode={workSubMode} initialTaskId={focusedTaskId} />
          : nav === "live" ? <HarnessLiveFloorTab ctx={subCtx} topBarLeft={runtimeSubSwitcher} />
          : nav === "approvals" ? <HarnessApprovalsTab ctx={subCtx} />
          : nav === "ledger" ? <HarnessLedgerTab ctx={subCtx} />
          : nav === "duty" ? <Suspense fallback={<div className="flex flex-1 items-center justify-center text-xs text-[var(--ai4j-text-muted)]">{t("common.loading")}</div>}><DutyGovernancePane client={client} onToast={props.onToast} /></Suspense>
          : nav === "topology" ? <Suspense fallback={<div className="flex flex-1 items-center justify-center text-xs text-[var(--ai4j-text-muted)]">{t("common.loading")}</div>}><FleetTopologyPane client={client} onToast={props.onToast} /></Suspense>
          : nav === "docsync" ? <Suspense fallback={<div className="flex flex-1 items-center justify-center text-xs text-[var(--ai4j-text-muted)]">{t("common.loading")}</div>}><DocSyncConflictPane client={client} onToast={props.onToast} /></Suspense>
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
            <Input type="text" value={rt.name} onChange={(e) => patchRt({ name: e.target.value })} placeholder={t("harness.modals.instanceNamePlaceholder")} className="h-9 rounded-xl text-[12px]" />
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
            {nodeFields.map(([k, ph, type, mono]) => <Input key={k} type={type ?? "text"} value={node[k]} onChange={(e) => patchNode({ [k]: e.target.value })} placeholder={ph} className={mono ? MODAL_INP : "h-9 rounded-xl text-[12px]"} />)}
          </>
        )}
      </CompactModal>
    </div>
  )
}

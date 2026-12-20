import { FileDiff, FolderOpen } from "lucide-react"
import React, { lazy, Suspense, useCallback, useEffect, useMemo, useRef, type Dispatch, type SetStateAction } from "react"
import type { TFunction } from "i18next"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import type { OpenFileTabItem } from "@/components/ai/WorkspaceFileTabViewer"
import { handleSettingsDeleteProvider, handleSettingsFetchModels, handleSettingsSaveProvider } from "@/components/models/providerSettingsHandlers"
import { SETTINGS_MODELS_ID, SETTINGS_USAGE_ID } from "@/components/settings/settingsIds"
import { WorkspaceFileIcon } from "@/components/ui/file-icon"
import type { AppSessionState } from "@/hooks/useAppSessionState"
import type { useComposerController } from "@/hooks/useComposerController"
import type { useConversationUtils } from "@/hooks/useConversationUtils"
import type { useDaemonConnection } from "@/hooks/useDaemonConnection"
import type { useIcebergWorkbench } from "@/hooks/useIcebergWorkbench"
import type { useKnowledgeState } from "@/hooks/useKnowledgeState"
import type { useSessionActions } from "@/hooks/useSessionActions"
import type { useShellChrome } from "@/hooks/useShellChrome"
import type { useWorkspaceFileTabs } from "@/hooks/useWorkspaceFileTabs"
import { extractRagModelsSettings } from "@/lib/knowledgeUtils"
import { mergeInboxItems, type AsyncSyncConflictItem, type ConflictResolutionOptions, type SyncConflictResolution, type SyncConflictResolutionResult } from "@/lib/workbenchOverview"
import { PaneManager, type IsolatedPaneRenderContext } from "@/panes/PaneManager"
import { PanePropsBus, usePanePropsSelector } from "@/panes/panePropsBus"
import type { PaneStore } from "@/panes/paneStore"
import { PRIMARY_CHAT_PANE_ID, type PaneDescriptor } from "@/panes/paneTypes"
import { SlotKeyedView, type UiSlotRegistry } from "@/slots/UiSlotRegistry"
import type { NavPage, WorkbenchTab } from "@/types"
import type { KnowledgeFocusTarget } from "@/types/knowledge"

const AcpAgentCatalogView = lazy(() => import("@/components/agents/AcpAgentCatalogView").then((m) => ({ default: m.AcpAgentCatalogView })))
const AsyncDecisionList = lazy(() => import("@/components/workbench/AsyncDecisionList").then((m) => ({ default: m.AsyncDecisionList })))
const DeliverablePackPane = lazy(() => import("@/panes/DeliverablePackPane").then((m) => ({ default: m.DeliverablePackPane })))
const DocSyncConflictPane = lazy(() => import("@/panes/DocSyncConflictPane").then((m) => ({ default: m.DocSyncConflictPane })))
const DutyGovernancePane = lazy(() => import("@/panes/DutyGovernancePane").then((m) => ({ default: m.DutyGovernancePane })))
const FleetTopologyPane = lazy(() => import("@/panes/FleetTopologyPane").then((m) => ({ default: m.FleetTopologyPane })))
const HarnessView = lazy(() => import("@/components/HarnessView").then((m) => ({ default: m.HarnessView })))
const NeedsYouReviewDrawer = lazy(() => import("@/components/control-plane/review/NeedsYouReviewDrawer").then((m) => ({ default: m.NeedsYouReviewDrawer })))
const KnowledgeView = lazy(() => import("@/components/knowledge/KnowledgeView").then((m) => ({ default: m.KnowledgeView })))
const MemoryView = lazy(() => import("@/components/MemoryView").then((m) => ({ default: m.MemoryView })))
const ModelsAndRuntimesPanel = lazy(() => import("@/components/settings/ModelsAndRuntimesPanel").then((m) => ({ default: m.ModelsAndRuntimesPanel })))
const PeerHandoffAndDossierSection = lazy(() => import("@/components/workbench/PeerHandoffAndDossierSection").then((m) => ({ default: m.PeerHandoffAndDossierSection })))
const PluginsView = lazy(() => import("@/components/PluginsView").then((m) => ({ default: m.PluginsView })))
const RagModelsSection = lazy(() => import("@/components/settings/RagModelsSection").then((m) => ({ default: m.RagModelsSection })))
const SettingsView = lazy(() => import("@/components/SettingsView").then((m) => ({ default: m.SettingsView })))
const StatsView = lazy(() => import("@/components/StatsView").then((m) => ({ default: m.StatsView })))
const TrajectoryView = lazy(() => import("@/components/TrajectoryView").then((m) => ({ default: m.TrajectoryView })))
const WorkerDetailPane = lazy(() => import("@/components/workbench/WorkerDetailPane").then((m) => ({ default: m.WorkerDetailPane })))
const WorkspaceFileTabViewer = lazy(() => import("@/components/ai/WorkspaceFileTabViewer").then((m) => ({ default: m.WorkspaceFileTabViewer })))

export interface AppSecondaryViewsProps {
  client: DesktopDaemonClient; daemon: ReturnType<typeof useDaemonConnection>; session: AppSessionState
  actions: ReturnType<typeof useSessionActions>; chrome: ReturnType<typeof useShellChrome>; conv: ReturnType<typeof useConversationUtils>
  composer: ReturnType<typeof useComposerController>; fileTabs: ReturnType<typeof useWorkspaceFileTabs>; knowledge: ReturnType<typeof useKnowledgeState>
  iceberg: ReturnType<typeof useIcebergWorkbench>; navPage: NavPage; workbenchTab: WorkbenchTab; workspaceName: string; isMac: boolean
  paneStore?: PaneStore; isCompactCenter?: boolean
  effectiveContextLimit: number; poolAlertCount: number; settingsOpen?: boolean; settingsInitialSection: string | null; capabilitiesInitialTab?: "plugins" | "mcp" | "automation"; onCloseSettings?: () => void; updateCheckToken: number
  knowledgeFocus: KnowledgeFocusTarget | null; slotRegistry: UiSlotRegistry; sharedSlotProps: Record<string, unknown>
  setNavPage: Dispatch<SetStateAction<NavPage>>; setWorkbenchTab: Dispatch<SetStateAction<WorkbenchTab>>
  onConsumeUpdateCheckToken: () => void; onClearKnowledgeFocus: () => void; onRefreshSettings: () => Promise<void>
  onOpenCommandPalette: () => void; onOpenInLivePreview?: (target: string) => void; onOpenFilesPanel?: () => void
  onZoomImage: (img: { src: string; name: string; path?: string; downloadUrl?: string } | null) => void
  onResolveConflict?: (conflict: AsyncSyncConflictItem, resolution: SyncConflictResolution, options?: ConflictResolutionOptions) => Promise<SyncConflictResolutionResult | void>
  showToast: (msg: string) => void; children: React.ReactNode
}

interface SecondarySnapshot {
  p: AppSecondaryViewsProps
  t: TFunction
  ragModelsSettings: ReturnType<typeof extractRagModelsSettings>
}

function selectPaneSliceDeps(snap: SecondarySnapshot, pane: PaneDescriptor): readonly unknown[] {
  const { p, t, ragModelsSettings } = snap
  const { session, daemon, fileTabs, iceberg, knowledge, chrome } = p
  switch (pane.kind) {
    case "needs-you":
      return [p.client, iceberg.localMicroCards, iceberg.globalInbox.items, iceberg.globalInboxLoading, iceberg.syncConflicts, session.activeWorkspacePath, t]
    case "knowledge":
      return [knowledge.kbClient, knowledge.kbV2Client, knowledge.kbV3Client, session.activeSessionId, knowledge.datasets, knowledge.sessionMount.mountedDatasetIds, daemon.connected, p.knowledgeFocus, p.isMac, t]
    case "fleet":
      return [p.client, session.harnessOverview, session.harnessLoading, session.activeNodeId, p.workspaceName, session.activeWorkspacePath, session.workspaces, session.config, session.model, chrome.theme, t]
    case "settings":
      return [p.client, daemon.connected, daemon.authMismatch, session.settings, session.webConfig, p.workspaceName, session.activeSessionId, p.conv.desktopNotificationsEnabled, session.teamCollaborationEnabled, p.poolAlertCount, p.updateCheckToken, p.settingsInitialSection, session.config, session.model, session.protocol, session.reasoningEffort, session.stats, session.sessions, p.effectiveContextLimit, session.compacting, ragModelsSettings, t]
    case "memory":
      return [p.client, daemon.connected, p.workspaceName, session.activeSessionId, t]
    case "trajectory":
      return [session.trajectory, t]
    case "docsync":
    case "fleet-topology":
    case "duty":
      return [p.client, t]
    case "sandbox-plugin":
      if (pane.pluginId) return [p.slotRegistry, p.sharedSlotProps, t]
      return [p.slotRegistry, p.sharedSlotProps, p.client, daemon.connected, p.capabilitiesInitialTab, session.plugins, session.marketplace, session.pluginsDir, session.skills, session.harnessOverview, session.mcpGateway, session.registrySources, session.registryCatalog, t]
    case "worker":
      return [session.agentsSnapshot, session.harnessOverview, p.client, p.workspaceName, session.model, t]
    case "diff":
      return [fileTabs.openFileTabs, fileTabs.sessionFileDiffs, session.files, p.workspaceName, p.slotRegistry, p.sharedSlotProps, t]
    case "deliverable":
      return [p.client, p.workspaceName, session.deliverables, session.selectedDeliverable, session.harnessOverview?.tasks, t]
    default:
      return [t]
  }
}

const CenterPaneSlot = React.memo(function CenterPaneSlot({
  bus,
  ctx,
  renderBody,
}: {
  bus: PanePropsBus<SecondarySnapshot>
  ctx: IsolatedPaneRenderContext
  renderBody: (snap: SecondarySnapshot, ctx: IsolatedPaneRenderContext) => React.ReactNode
}) {
  const selectDeps = useCallback((snap: SecondarySnapshot) => selectPaneSliceDeps(snap, ctx.pane), [ctx.pane])
  const snap = usePanePropsSelector(bus, selectDeps)
  return <>{renderBody(snap, ctx)}</>
})

export function useAppSecondaryViews(p: AppSecondaryViewsProps) {
  const { t } = useTranslation()
  const ragModelsSettings = useMemo(() => extractRagModelsSettings(p.session.settings?.values), [p.session.settings?.values])
  const snapValue: SecondarySnapshot = { p, t, ragModelsSettings }
  const latestRef = useRef<SecondarySnapshot>(snapValue)
  latestRef.current = snapValue

  const propsBusRef = useRef<PanePropsBus<SecondarySnapshot> | null>(null)
  if (!propsBusRef.current) propsBusRef.current = new PanePropsBus(snapValue)
  const propsBus = propsBusRef.current
  propsBus.set(snapValue)
  useEffect(() => { propsBus.notify() })

  const canSplitNow = () => !latestRef.current.p.isCompactCenter && latestRef.current.p.session.turns.length > 0

  const openControlPlane = useCallback((initialNav?: "overview" | "center") => {
    const { p: cur, t: curT } = latestRef.current
    cur.onCloseSettings?.()
    void cur.daemon.refreshHarnessOverview()
    if (cur.paneStore) {
      cur.setNavPage("workbench")
      const meta = initialNav ? { initialNav, initialNavNonce: Date.now() } : undefined
      cur.paneStore.openPane({ id: "fleet", kind: "fleet", title: curT("iceberg.openControlPlane"), workspacePath: cur.session.activeWorkspacePath, meta }, { split: false })
      if (meta) cur.paneStore.updatePane("fleet", { meta })
      return
    }
    cur.setNavPage("harness")
  }, [])

  const goWorkbench = useCallback((tab: WorkbenchTab, after?: () => void) => {
    const { p: cur, t: curT } = latestRef.current
    if (tab === "trajectory" && cur.paneStore) {
      cur.setNavPage("workbench")
      cur.paneStore.openPane(
        { id: "trajectory", kind: "trajectory", title: curT("header.trajectoryTitle"), workspacePath: cur.session.activeWorkspacePath },
        { split: canSplitNow() },
      )
      after?.()
      return
    }
    cur.setNavPage("workbench")
    cur.setWorkbenchTab(tab)
    if (tab === "chat") cur.paneStore?.focusPane(PRIMARY_CHAT_PANE_ID)
    after?.()
  }, [])

  const syncReg = useCallback((res: { sources: AppSessionState["registrySources"]; catalog: AppSessionState["registryCatalog"] } | null) => {
    if (!res) return
    latestRef.current.p.session.set.setRegistrySources(res.sources)
    latestRef.current.p.session.set.setRegistryCatalog(res.catalog)
  }, [])
  const runReg = useCallback(async (payload: Parameters<DesktopDaemonClient["mutatePluginRegistries"]>[0], msg: string) => {
    syncReg(await latestRef.current.p.client.mutatePluginRegistries(payload))
    latestRef.current.p.showToast(msg)
  }, [syncReg])
  const runPlug = useCallback(async (fn: () => Promise<Awaited<ReturnType<DesktopDaemonClient["reloadPlugins"]>>>, msg: string, refreshReg = false) => {
    latestRef.current.p.session.applyPlugins(await fn())
    if (refreshReg) syncReg(await latestRef.current.p.client.listPluginRegistries().catch(() => null))
    latestRef.current.p.showToast(msg)
  }, [syncReg])
  const runMcp = useCallback(async (fn: () => Promise<AppSessionState["mcpGateway"]>, msg: string) => {
    latestRef.current.p.session.set.setMcpGateway(await fn())
    latestRef.current.p.showToast(msg)
  }, [])
  const refreshMcp = useCallback(async () => {
    const snap = await latestRef.current.p.client.getMcpGateway().catch(() => null)
    if (snap) latestRef.current.p.session.set.setMcpGateway(snap)
  }, [])
  const openWorkspaceFromInbox = useCallback(async (wsPath: string) => {
    await latestRef.current.p.actions.handleSwitchWorkspace(wsPath)
    goWorkbench("chat")
  }, [goWorkbench])
  const dispatchPrompt = useCallback((prompt?: string) => {
    goWorkbench("chat", prompt ? () => latestRef.current.p.composer.setComposerText(prompt, "end") : undefined)
  }, [goWorkbench])
  const closeSettings = useCallback(() => {
    const cur = latestRef.current.p
    cur.onCloseSettings?.()
    if (cur.navPage === "settings" || cur.navPage === "models") cur.setNavPage("workbench")
  }, [])

  const renderSettingsView = useCallback((opts: { modal: boolean; embeddedInPane?: boolean; onClose: () => void; initialSection?: string | null }, snap = latestRef.current) => {
    const { p: cur, ragModelsSettings: curRag } = snap
    return (
      <SettingsView
        modal={opts.modal}
        embeddedInPane={opts.embeddedInPane}
        isMac={cur.isMac}
        onClose={opts.onClose}
        client={cur.client} connected={cur.daemon.connected} authMismatch={Boolean(cur.daemon.authMismatch)}
        onRecoverTokenHandshake={() => latestRef.current.p.daemon.recoverTokenHandshake()}
        onReconnectDaemon={() => latestRef.current.p.daemon.connectDaemon({ allowRestart: true })}
        settings={cur.session.settings} webConfig={cur.session.webConfig} workspaceName={cur.workspaceName}
        activeSessionId={cur.session.activeSessionId} desktopNotificationsEnabled={cur.conv.desktopNotificationsEnabled} onToggleDesktopNotifications={cur.conv.handleToggleDesktopNotifications}
        teamCollaborationEnabled={cur.session.teamCollaborationEnabled} onToggleTeamCollaboration={(next) => void latestRef.current.p.actions.handleToggleTeamCollaboration(next)}
        onUpdateSection={cur.chrome.handleUpdateSettingsSection} onOpenControlPlane={() => openControlPlane()} onOpenCenterControlPlane={() => openControlPlane("center")} poolAlertCount={cur.poolAlertCount} onToast={cur.showToast}
        autoCheckUpdateToken={cur.updateCheckToken} onConsumeUpdateCheckToken={cur.onConsumeUpdateCheckToken}
        initialSection={opts.initialSection ?? cur.settingsInitialSection ?? (cur.navPage === "models" ? SETTINGS_MODELS_ID : cur.workbenchTab === "stats" ? SETTINGS_USAGE_ID : null)}
        modelsPanel={(
          <ModelsAndRuntimesPanel
            client={cur.client} connected={cur.daemon.connected} config={cur.session.config} activeModel={cur.session.model} activeProtocol={cur.session.protocol}
            activeEffort={cur.session.reasoningEffort} modelCatalog={cur.session.modelCatalog} onPoolChanged={() => void latestRef.current.p.daemon.refreshHarnessOverview()} onToast={cur.showToast}
            onFetchModels={(inp) => handleSettingsFetchModels({ ...latestRef.current.p, t: latestRef.current.t }, inp)}
            onSelectModel={(inp) => handleSettingsSaveProvider({ ...latestRef.current.p, t: latestRef.current.t }, inp)}
            onDeleteProvider={(name) => handleSettingsDeleteProvider({ ...latestRef.current.p, t: latestRef.current.t }, name)}
            ragModelsSection={(
              <RagModelsSection
                value={curRag} kbV3Client={cur.knowledge.kbV3Client} onRefreshDatasets={cur.knowledge.refreshDatasets} onRefreshSettings={cur.onRefreshSettings} onToast={cur.showToast}
                onSave={async (next) => {
                  const { p: latestP, t: latestT } = latestRef.current
                  try {
                    await latestP.chrome.handleUpdateSettingsSection("ragModels", next as unknown as Record<string, unknown>)
                    await latestP.knowledge.refreshDatasets()
                    latestP.showToast(latestT("ragModels.savedToast"))
                  } catch (err) {
                    latestP.showToast(latestT("ragModels.saveFailed", { message: err instanceof Error ? err.message : String(err) }))
                    throw err
                  }
                }}
              />
            )}
          />
        )}
        usagePanel={<StatsView fetchHeatmap={(days) => latestRef.current.p.client.getStatsHeatmap(days)} />}
        agentsPanel={<AcpAgentCatalogView client={cur.client} connected={cur.daemon.connected} config={cur.session.config} presets={cur.session.harnessOverview?.acpPresets} detectedInstallations={cur.session.harnessOverview?.detectedInstallations} runtimes={cur.session.harnessOverview?.runtimes} activeRuntimeId={cur.session.activeRuntimeId} activeRuntimeModel={cur.session.activeRuntimeModel} activeBuiltinModel={cur.session.model} onSessionSnapshot={(snap) => latestRef.current.p.session.applySnapshot(snap, { syncBusy: false })} onChanged={() => void latestRef.current.p.daemon.refreshHarnessOverview()} onToast={cur.showToast} />}
      />
    )
  }, [goWorkbench, openControlPlane])

  const renderKnowledgeView = useCallback((snap = latestRef.current, opts?: { embeddedInPane?: boolean }) => {
    const cur = snap.p
    const { knowledgeFocus, onClearKnowledgeFocus, onRefreshSettings, setNavPage, showToast } = cur
    return (
      <KnowledgeView
        kbClient={cur.knowledge.kbClient} kbV2Client={cur.knowledge.kbV2Client} kbV3Client={cur.knowledge.kbV3Client} activeSessionId={cur.session.activeSessionId}
        datasets={cur.knowledge.datasets} mountedDatasetIds={cur.knowledge.sessionMount.mountedDatasetIds} isLocalTarget={cur.client.getTarget().isLocal}
        connected={cur.daemon.connected} onReconnect={() => void latestRef.current.p.daemon.connectDaemon({ allowRestart: true })}
        embeddedInPane={opts?.embeddedInPane}
        initialDatasetId={knowledgeFocus?.datasetId} initialDocumentId={knowledgeFocus?.documentId} initialChunkId={knowledgeFocus?.chunkId}
        initialRange={typeof knowledgeFocus?.startOffset === "number" && typeof knowledgeFocus?.endOffset === "number" && knowledgeFocus.endOffset > knowledgeFocus.startOffset ? { start: knowledgeFocus.startOffset, end: knowledgeFocus.endOffset } : null}
        onConsumeInitialFocus={onClearKnowledgeFocus} onRefreshDatasets={cur.knowledge.refreshDatasets} onRefreshSettings={onRefreshSettings}
        onToggleMountDataset={cur.knowledge.toggleDatasetMount}
        onOpenRagModelsSettings={() => {
          void onRefreshSettings()
          setNavPage("models")
        }}
        onAskInChat={(dsId, question) => {
          if (dsId) void latestRef.current.p.knowledge.ensureDatasetMounted(dsId)
          dispatchPrompt(question)
        }}
        isMac={cur.isMac} onToast={showToast} onZoomImage={cur.onZoomImage}
      />
    )
  }, [dispatchPrompt])

  const renderNeedsYouView = useCallback((snap = latestRef.current) => {
    const { client, iceberg, session, actions, onResolveConflict, showToast } = snap.p
    return (
      <div data-testid="needs-you-stage" className="flex h-full min-h-0 w-full flex-1 flex-col overflow-hidden bg-[var(--ai4j-surface-0)] px-4 py-3 sm:px-8 sm:py-5">
        <div className="mx-auto flex h-full min-h-0 w-full max-w-4xl flex-1 flex-col overflow-hidden">
          <Suspense fallback={null}>
            <PeerHandoffAndDossierSection client={client} onToast={showToast} onChanged={() => { void latestRef.current.p.iceberg.refreshGlobalInbox(); void latestRef.current.p.daemon.refreshHarnessOverview() }} />
          </Suspense>
          <AsyncDecisionList items={mergeInboxItems(iceberg.localMicroCards, iceberg.globalInbox.items)} syncConflicts={iceberg.syncConflicts} defaultScope="all" loading={iceberg.globalInboxLoading} activeWorkspacePath={session.activeWorkspacePath} onRefresh={iceberg.refreshGlobalInbox} onJumpToSession={actions.handleJumpToSession} onSelectWorkspace={openWorkspaceFromInbox} onInspectTask={iceberg.handleInspectTask} onApproveItem={iceberg.handleApproveItem} onRejectItem={iceberg.handleRejectItem} onAnswerEscalation={iceberg.handleAnswerEscalation} onResolveDecision={iceberg.handleResolveDecision} onResolveConflict={onResolveConflict} onSteerItem={iceberg.handleSteerItem} onCancelItem={iceberg.handleCancelItem} onOpenControlPlane={openControlPlane} onOpenReviewDrawer={iceberg.openReviewDrawer} controlReceipts={iceberg.controlReceipts} daemonClient={client} residentCeoPolicy={iceberg.residentCeoProfile?.policy} onApproveProposal={iceberg.handleApproveResidentProposal} onRejectProposal={iceberg.handleRejectResidentProposal} onAutoTrustSender={iceberg.handleAutoTrustResidentSender} />
          <Suspense fallback={null}>
            <NeedsYouReviewDrawer target={iceberg.reviewDrawer} receipts={iceberg.controlReceipts} onClose={iceberg.closeReviewDrawer} onRefresh={iceberg.refreshGlobalInbox} onToast={showToast} />
          </Suspense>
        </div>
      </div>
    )
  }, [openControlPlane, openWorkspaceFromInbox])

  const renderFleetView = useCallback((snap = latestRef.current, opts?: { embeddedInPane?: boolean; initialNav?: "overview" | "center"; initialNavNonce?: number }) => {
    const cur = snap.p
    const { client, session, actions, chrome, daemon, fileTabs, workspaceName, setNavPage, showToast } = cur
    return (
      <HarnessView client={client} overview={session.harnessOverview} loading={session.harnessLoading} activeNodeId={session.activeNodeId} workspaceName={workspaceName} workspacePath={session.activeWorkspacePath ?? undefined} workspaces={session.workspaces} providerConfig={session.config} activeModel={session.model} activeRuntimeId={session.activeRuntimeId} activeRuntimeModel={session.activeRuntimeModel} onSessionSnapshot={(snap) => latestRef.current.p.session.applySnapshot(snap, { syncBusy: false })} theme={chrome.theme} embeddedInPane={opts?.embeddedInPane} initialNav={opts?.initialNav} initialNavNonce={opts?.initialNavNonce} onToggleTheme={chrome.handleToggleTheme} onOpenCommandPalette={cur.onOpenCommandPalette} onBackToChat={() => goWorkbench("chat")} onOpenModels={() => setNavPage("models")} onOpenSettings={() => setNavPage("settings")} onSwitchWorkspace={actions.handleSwitchWorkspace} onRefresh={daemon.refreshHarnessOverview} onSwitchNode={actions.handleSwitchNode} onSwitchToHarnessChat={dispatchPrompt} onOpenFile={(fp, opts) => goWorkbench("chat", () => fileTabs.handleOpenWorkspaceFileCb(fp, opts))} onOpenInLivePreview={cur.onOpenInLivePreview} onToast={showToast} />
    )
  }, [dispatchPrompt, goWorkbench])

  const renderPluginsView = useCallback((snap = latestRef.current) => {
    const { p: cur, t: curT } = snap
    const { client, daemon, session, showToast } = cur
    const { set, applyPlugins } = session
    return (
      <PluginsView
        client={client} connected={daemon.connected} onReconnect={() => void daemon.connectDaemon()} initialTab={cur.capabilitiesInitialTab}
        plugins={session.plugins} marketplace={session.marketplace} pluginsDir={session.pluginsDir} skills={session.skills}
        harnessOverview={session.harnessOverview} mcpGateway={session.mcpGateway} registrySources={session.registrySources} registryCatalog={session.registryCatalog}
        onRefreshHarnessOverview={daemon.refreshHarnessOverview} onDispatchPrompt={dispatchPrompt} onToast={showToast}
        onAddRegistry={(url, name) => runReg({ action: "add", url, ...(name ? { name } : {}) }, curT("appWave3.pluginSourceAdded", { name: name || url }))}
        onRemoveRegistry={(id) => runReg({ action: "remove", id }, curT("appWave3.pluginSourceRemoved", { id }))}
        onRefreshRegistries={(id) => runReg({ action: "refresh", ...(id ? { id } : {}) }, curT("appWave3.pluginCatalogRefreshed"))}
        onToggle={(id, en) => runPlug(() => client.togglePlugin(id, en), curT(en ? "appWave3.pluginEnabled" : "appWave3.pluginDisabled", { id }))}
        onInstall={(src) => runPlug(() => client.installPlugin(src), curT("appWave3.pluginInstalled", { src }), true)}
        onUpdate={(id) => runPlug(() => client.updatePlugin(id), curT("appWave3.pluginUpdated", { id }))}
        onRemove={(id) => runPlug(() => client.removePlugin(id), curT("appWave3.pluginUninstalled", { id }))}
        onReload={async () => {
          applyPlugins(await client.reloadPlugins())
          const [mcp, sk, reg] = await Promise.all([client.getMcpGateway().catch(() => null), client.getSkills().catch(() => null), client.listPluginRegistries().catch(() => null)])
          if (mcp) set.setMcpGateway(mcp)
          if (sk) set.setSkills(sk)
          syncReg(reg)
          showToast(curT("appWave3.mcpStatusRefreshed"))
        }}
        onToggleMcp={(server, en) => runMcp(() => client.toggleMcpServer(server, en), curT(en ? "appWave3.mcpEnabled" : "appWave3.mcpDisabled", { server }))}
        onResetMcpGateway={() => runMcp(() => client.resetMcpGateway(), curT("appWave3.mcpReconnected"))}
        onChangeMcpMode={(nextMode) => runMcp(() => client.setMcpToolMode(nextMode), curT(nextMode === "gateway" ? "appWave3.mcpGatewayOn" : "appWave3.mcpGatewayOff"))}
        onSaveMcpServer={(payload) => runMcp(() => client.saveMcpServer(payload), payload.json ? curT("appWave3.mcpImported") : curT("appWave3.mcpSaved", { name: payload.name }))}
        onDeleteMcpServer={(server) => runMcp(() => client.deleteMcpServer(server), curT("appWave3.mcpDeleted", { server }))}
        onRefreshMcpGateway={refreshMcp} onEnterCreatorMode={() => goWorkbench("chat", () => latestRef.current.p.composer.setComposerText(latestRef.current.t("pluginsView.actions.createPluginPrompt"), "end"))}
      />
    )
  }, [dispatchPrompt, goWorkbench, refreshMcp, runMcp, runPlug, runReg, syncReg])

  const renderPaneBody = useCallback((snap: SecondarySnapshot, { pane, payload, isSplit, onClose }: IsolatedPaneRenderContext) => {
    const { p: cur, t: curT } = snap
    const { client, daemon, session, fileTabs, workspaceName, slotRegistry, sharedSlotProps, showToast } = cur
    const fallback = <div className="flex flex-1 items-center justify-center text-[13px] text-[var(--ai4j-text-muted)]">{curT("common.loading")}</div>
    if (pane.kind === "needs-you") return <Suspense fallback={fallback}>{renderNeedsYouView(snap)}</Suspense>
    if (pane.kind === "knowledge") return <Suspense fallback={fallback}>{renderKnowledgeView(snap, { embeddedInPane: isSplit })}</Suspense>
    if (pane.kind === "fleet") {
      return <Suspense fallback={fallback}>{pane.meta?.initialNav === "center" ? renderFleetView(snap, { embeddedInPane: isSplit, initialNav: "center", initialNavNonce: typeof pane.meta?.initialNavNonce === "number" ? pane.meta.initialNavNonce : undefined }) : renderFleetView(snap, { embeddedInPane: isSplit })}</Suspense>
    }
    if (pane.kind === "settings") {
      const section = typeof pane.meta?.initialSection === "string" ? pane.meta.initialSection : null
      return (
        <div data-testid="settings-pane-host" className="flex min-h-0 flex-1 flex-col overflow-hidden">
          <Suspense fallback={fallback}>{renderSettingsView({ modal: false, embeddedInPane: true, onClose, initialSection: section }, snap)}</Suspense>
        </div>
      )
    }
    if (pane.kind === "memory") return <Suspense fallback={fallback}><MemoryView client={client} connected={daemon.connected} workspaceName={workspaceName} activeSessionId={session.activeSessionId} onToast={showToast} /></Suspense>
    if (pane.kind === "trajectory") return <Suspense fallback={fallback}><TrajectoryView entries={session.trajectory} /></Suspense>
    if (pane.kind === "docsync") return <Suspense fallback={fallback}><DocSyncConflictPane client={client} hideTitle={isSplit} onToast={showToast} /></Suspense>
    if (pane.kind === "fleet-topology") return <Suspense fallback={fallback}><FleetTopologyPane client={client} hideTitle={isSplit} onToast={showToast} /></Suspense>
    if (pane.kind === "duty") return <Suspense fallback={fallback}><DutyGovernancePane client={client} hideTitle={isSplit} onToast={showToast} /></Suspense>
    if (pane.kind === "sandbox-plugin") {
      const slotId = pane.meta?.slotId === "conversation.view" ? "conversation.view" : "main.panel"
      if (pane.pluginId && slotRegistry.getKeyed(slotId, pane.pluginId)) {
        return <div className="min-h-0 flex-1 overflow-y-auto p-4 sm:p-6"><SlotKeyedView entry={slotRegistry.getKeyed(slotId, pane.pluginId)} slotId={slotId} props={sharedSlotProps} onDisablePlugin={daemon.handleDisablePlugin} /></div>
      }
      return <Suspense fallback={fallback}>{renderPluginsView(snap)}</Suspense>
    }
    if (pane.kind === "worker") {
      return (
        <Suspense fallback={fallback}>
          <WorkerDetailPane
            agents={session.agentsSnapshot} harnessOverview={session.harnessOverview} harnessBlueprints={session.harnessOverview?.agentBlueprints ?? []} harnessSquadRuns={session.harnessOverview?.squadRuns ?? []}
            selectedWorkerId={pane.resourceId ?? null} client={client} workspaceName={workspaceName} activeModel={session.model}
            liveStreamText={payload.text || undefined}
            onFollowUpAgent={(prompt) => dispatchPrompt(prompt)} onRefreshAgents={() => void latestRef.current.p.daemon.refreshHarnessOverview()} onToast={showToast}
          />
        </Suspense>
      )
    }
    if (pane.kind === "diff") {
      const normRes = pane.resourceId ? pane.resourceId.replace(/\\/g, "/") : null
      const metaPatch = typeof pane.meta?.diffPatch === "string" ? pane.meta.diffPatch : undefined
      const matchedTab =
        (normRes ? fileTabs.openFileTabs.find((ft) => ft.path.replace(/\\/g, "/") === normRes) : undefined)
        ?? fileTabs.openFileTabs[0]
      const fallbackPath = normRes || Object.keys(fileTabs.sessionFileDiffs)[0] || null
      const fallbackPatch = metaPatch || (fallbackPath ? fileTabs.sessionFileDiffs[fallbackPath] : undefined)
      const targetTab: OpenFileTabItem | null = matchedTab ?? (fallbackPath && fallbackPatch ? {
        path: fallbackPath, basename: fallbackPath.split("/").pop() || fallbackPath, content: "", size: fallbackPatch.length, diffPatch: fallbackPatch, viewMode: "diff",
      } : null)

      if (!targetTab) {
        return (
          <div data-testid="diff-pane-panel" className="flex min-h-0 flex-1 flex-col overflow-hidden bg-[var(--ai4j-surface-0)] p-4">
            <div className="mb-3 flex items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] pb-2">
              <div className="flex items-center gap-1.5 text-[14px] font-semibold text-[var(--ai4j-text-primary)]">
                <FileDiff className="h-4 w-4 text-[var(--ai4j-accent)]" />
                <span>{curT("dock.modifiedFilesTitle")}</span>
                <span className="font-mono text-[13px] font-normal tabular-nums text-[var(--ai4j-text-dim)]">{session.files.length}</span>
              </div>
              {cur.onOpenFilesPanel && (
                <button type="button" onClick={cur.onOpenFilesPanel} className="inline-flex cursor-pointer items-center gap-1.5 rounded-lg border border-[var(--ai4j-border-default)] px-2.5 py-1 text-[13px] text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]">
                  <FolderOpen className="h-3.5 w-3.5" /><span>{curT("dockWave3.browseWorkspaceFiles")}</span>
                </button>
              )}
            </div>
            {session.files.length === 0 ? (
              <div className="flex flex-1 flex-col items-center justify-center gap-2 text-center text-[13px] text-[var(--ai4j-text-dim)]">
                <FileDiff className="h-5 w-5 opacity-50" />
                <span>{curT("dock.noModifiedFiles")}</span>
              </div>
            ) : (
              <div className="min-h-0 flex-1 space-y-1 overflow-y-auto">
                {session.files.map((mf) => {
                  const base = mf.path.replace(/\\/g, "/").split("/").pop() || mf.path
                  return (
                    <button key={mf.path} type="button" onClick={() => void latestRef.current.p.fileTabs.handleOpenWorkspaceFileCb(mf.path, { preferDiff: true })} className="flex w-full cursor-pointer items-center justify-between gap-2 rounded-lg border border-[var(--ai4j-border-subtle)] px-3 py-2 text-left text-[13px] transition-colors hover:border-[var(--ai4j-border-strong)] hover:bg-[var(--ai4j-alpha-subtle)]">
                      <span className="flex min-w-0 items-center gap-2">
                        <WorkspaceFileIcon fileName={base} className="h-3.5 w-3.5 shrink-0" />
                        <span className="truncate font-mono text-[var(--ai4j-text-primary)]">{mf.path}</span>
                      </span>
                      <span className="shrink-0 font-mono tabular-nums">
                        {mf.added > 0 && <span className="text-emerald-600 dark:text-emerald-400">+{mf.added}</span>}
                        {mf.added > 0 && mf.removed > 0 && " "}
                        {mf.removed > 0 && <span className="text-rose-500">-{mf.removed}</span>}
                      </span>
                    </button>
                  )
                })}
              </div>
            )}
          </div>
        )
      }
      const normTabPath = targetTab.path.replace(/\\/g, "/")
      return (
        <div data-testid="diff-pane-panel" className="flex min-h-0 flex-1 flex-col overflow-hidden">
          <Suspense fallback={fallback}>
            <WorkspaceFileTabViewer
              tab={targetTab}
              effectiveDiffPatch={fileTabs.sessionFileDiffs[normTabPath] || targetTab.diffPatch}
              workspaceName={workspaceName}
              onOpenFile={(fp) => void latestRef.current.p.fileTabs.handleOpenWorkspaceFileCb(fp)}
              onToggleViewMode={(mode) => latestRef.current.p.fileTabs.handleToggleFileTabMode(targetTab.path, mode)}
              onRefreshFile={() => void latestRef.current.p.fileTabs.handleRefreshFileTab(targetTab.path)}
              onCloseTab={onClose}
              onOpenInLivePreview={cur.onOpenInLivePreview}
              onOpenInApp={(fp, app, line) => void latestRef.current.p.fileTabs.handleOpenInAppCb(fp, app, line)}
              onQuoteSelection={cur.composer.handleQuoteSelection}
              onSideQuestionSelection={cur.conv.handleOpenSideQuestion}
              slotRegistry={slotRegistry}
              slotProps={sharedSlotProps}
              onDisablePlugin={daemon.handleDisablePlugin}
            />
          </Suspense>
        </div>
      )
    }
    if (pane.kind === "deliverable") {
      const targetDeliverable =
        (pane.resourceId ? session.deliverables.find((d) => d.id === pane.resourceId) : undefined)
        ?? session.selectedDeliverable
        ?? session.deliverables[0]
        ?? null
      return (
        <div data-testid="deliverable-pane-panel" className="flex min-h-0 flex-1 flex-col overflow-hidden">
          <Suspense fallback={fallback}>
            <DeliverablePackPane
              client={client}
              workspaceName={workspaceName}
              deliverables={session.deliverables}
              selectedDeliverable={targetDeliverable}
              tasks={session.harnessOverview?.tasks ?? []}
              onSelectDeliverable={(d) => {
                const latest = latestRef.current
                latest.p.session.set.setSelectedDeliverable(d)
                if (d && latest.p.paneStore) {
                  latest.p.paneStore.updatePane(pane.id, {
                    resourceId: d.id,
                    title: d.title || latest.t("panes.deliverablePaneTitle"),
                  })
                }
              }}
              onOpenFile={(fp) => void latestRef.current.p.fileTabs.handleOpenWorkspaceFileCb(fp)}
              onToast={showToast}
            />
          </Suspense>
        </div>
      )
    }
    return (
      <div data-testid={`pane-fallback-${pane.kind}`} className="flex flex-1 items-center justify-center p-4 text-[13px] text-[var(--ai4j-text-muted)]">
        {pane.title}
      </div>
    )
  }, [dispatchPrompt, openControlPlane, renderFleetView, renderKnowledgeView, renderNeedsYouView, renderPluginsView, renderSettingsView])

  const renderCenterPane = useCallback((ctx: IsolatedPaneRenderContext) => (
    <CenterPaneSlot bus={propsBus} ctx={ctx} renderBody={renderPaneBody} />
  ), [propsBus, renderPaneBody])

  const settingsModalVisible = Boolean(p.settingsOpen || p.navPage === "settings" || p.navPage === "models")
  return { t, openControlPlane, goWorkbench, closeSettings, settingsModalVisible, renderSettingsView, renderKnowledgeView, renderNeedsYouView, renderFleetView, renderPluginsView, renderCenterPane }
}

const isEditableTarget = (node: EventTarget | null): boolean => {
  if (!node || typeof node !== "object") return false
  const el = node as HTMLElement
  const tag = (el.tagName || "").toUpperCase()
  return tag === "INPUT" || tag === "TEXTAREA" || tag === "SELECT" || Boolean(el.isContentEditable)
}
const hasOpenInnerOverlay = (): boolean => {
  if (typeof document === "undefined" || typeof document.querySelectorAll !== "function") return false
  if (document.querySelector("[data-radix-popper-content-wrapper]") || document.querySelector("[data-lightbox]")) return true
  for (const el of document.querySelectorAll('[data-state="open"]')) {
    const role = el.getAttribute("role")
    if (role === "dialog" || role === "alertdialog" || role === "menu" || role === "listbox") return true
  }
  return false
}

export function AppSecondaryViews(p: AppSecondaryViewsProps) {
  const { t, closeSettings, settingsModalVisible, renderSettingsView, renderKnowledgeView, renderNeedsYouView, renderFleetView, renderPluginsView, renderCenterPane } = useAppSecondaryViews(p)
  const { client, daemon, session, navPage, workbenchTab, workspaceName, slotRegistry, sharedSlotProps, showToast } = p
  const stageRef = useRef<HTMLDivElement | null>(null)

  useEffect(() => {
    if (!settingsModalVisible || typeof window === "undefined") return
    const stageEl = stageRef.current
    if (stageEl && typeof document !== "undefined") {
      const active = document.activeElement as HTMLElement | null
      if (!active || !stageEl.contains(active)) stageEl.focus?.({ preventScroll: true })
    }
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key !== "Escape" || e.defaultPrevented) return
      if (e.isComposing || (e as KeyboardEvent & { keyCode?: number }).keyCode === 229) return
      if (isEditableTarget(e.target)) return
      const active = typeof document !== "undefined" ? (document.activeElement as HTMLElement | null) : null
      if (active && stageRef.current?.contains(active) && isEditableTarget(active)) return
      if (hasOpenInnerOverlay()) return
      e.preventDefault()
      closeSettings()
    }
    window.addEventListener("keydown", onKeyDown)
    return () => window.removeEventListener("keydown", onKeyDown)
  }, [settingsModalVisible, closeSettings])

  const renderSettingsStage = () => (
    <div
      ref={stageRef}
      tabIndex={-1}
      data-testid="settings-stage"
      role="region"
      aria-label={t("settings.title")}
      className="fixed inset-0 z-[var(--ai4j-z-settings-stage,60)] flex h-full w-full overflow-hidden bg-[var(--ai4j-surface-0)] outline-none"
    >
      <Suspense fallback={<div className="flex flex-1 items-center justify-center text-[13px] text-[var(--ai4j-text-muted)]">{t("common.loading")}</div>}>
        {renderSettingsView({ modal: false, embeddedInPane: false, onClose: closeSettings })}
      </Suspense>
    </div>
  )

  const renderContent = () => {
    if (p.paneStore) {
      return <PaneManager store={p.paneStore} primaryChatNode={p.children} renderPane={renderCenterPane} compact={p.isCompactCenter} />
    }
    if (navPage.startsWith("plugin:") && slotRegistry.getKeyed("main.panel", navPage.slice(7))) {
      return <div className="min-h-0 flex-1 overflow-y-auto p-4 sm:p-6"><SlotKeyedView entry={slotRegistry.getKeyed("main.panel", navPage.slice(7))} slotId="main.panel" props={sharedSlotProps} onDisablePlugin={daemon.handleDisablePlugin} /></div>
    }
    if (navPage === "memory") return <MemoryView client={client} connected={daemon.connected} workspaceName={workspaceName} activeSessionId={session.activeSessionId} onToast={showToast} />
    if (navPage === "knowledge") return renderKnowledgeView()
    if (navPage === "inbox") return renderNeedsYouView()
    if (navPage === "harness") return renderFleetView()
    if (navPage === "plugins") return renderPluginsView()
    if (workbenchTab === "trajectory") return <TrajectoryView entries={session.trajectory} />
    if (workbenchTab.startsWith("plugin:") && slotRegistry.getKeyed("conversation.view", workbenchTab.slice(7))) {
      return <div className="min-h-0 flex-1 overflow-y-auto p-4 sm:p-6"><SlotKeyedView entry={slotRegistry.getKeyed("conversation.view", workbenchTab.slice(7))} slotId="conversation.view" props={sharedSlotProps} onDisablePlugin={daemon.handleDisablePlugin} /></div>
    }
    return p.children
  }

  return (
    <>
      <Suspense fallback={<div className="flex flex-1 items-center justify-center text-[13px] text-[var(--ai4j-text-muted)]">{t("common.loading")}</div>}>
        {renderContent()}
      </Suspense>
      {settingsModalVisible && renderSettingsStage()}
    </>
  )
}

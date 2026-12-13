import { FileDiff, FolderOpen } from "lucide-react"
import type React from "react"
import { lazy, Suspense, useCallback, useMemo, useRef, type Dispatch, type SetStateAction } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import type { OpenFileTabItem } from "@/components/ai/WorkspaceFileTabViewer"
import { SETTINGS_MODELS_ID, SETTINGS_USAGE_ID } from "@/components/settings/settingsIds"
import { Dialog, DialogContent, DialogDescription, DialogTitle } from "@/components/ui/dialog"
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
import { findModelDescriptor } from "@/lib/trajectoryHydrator"
import { mergeInboxItems, type AsyncSyncConflictItem, type ConflictResolutionOptions, type SyncConflictResolution, type SyncConflictResolutionResult } from "@/lib/workbenchOverview"
import { PaneManager, type IsolatedPaneRenderContext } from "@/panes/PaneManager"
import type { PaneStore } from "@/panes/paneStore"
import { PRIMARY_CHAT_PANE_ID } from "@/panes/paneTypes"
import { SlotKeyedView, type UiSlotRegistry } from "@/slots/UiSlotRegistry"
import type { NavPage, WorkbenchTab } from "@/types"
import type { KnowledgeFocusTarget } from "@/types/knowledge"

const AsyncDecisionList = lazy(() => import("@/components/workbench/AsyncDecisionList").then((m) => ({ default: m.AsyncDecisionList })))
const DeliverablePackPane = lazy(() => import("@/panes/DeliverablePackPane").then((m) => ({ default: m.DeliverablePackPane })))
const DocSyncConflictPane = lazy(() => import("@/panes/DocSyncConflictPane").then((m) => ({ default: m.DocSyncConflictPane })))
const DutyGovernancePane = lazy(() => import("@/panes/DutyGovernancePane").then((m) => ({ default: m.DutyGovernancePane })))
const FleetTopologyPane = lazy(() => import("@/panes/FleetTopologyPane").then((m) => ({ default: m.FleetTopologyPane })))
const HarnessView = lazy(() => import("@/components/HarnessView").then((m) => ({ default: m.HarnessView })))
const KnowledgeView = lazy(() => import("@/components/knowledge/KnowledgeView").then((m) => ({ default: m.KnowledgeView })))
const MemoryView = lazy(() => import("@/components/MemoryView").then((m) => ({ default: m.MemoryView })))
const ModelsAndRuntimesPanel = lazy(() => import("@/components/settings/ModelsAndRuntimesPanel").then((m) => ({ default: m.ModelsAndRuntimesPanel })))
const PeerHandoffAndDossierSection = lazy(() => import("@/components/workbench/PeerHandoffAndDossierSection").then((m) => ({ default: m.PeerHandoffAndDossierSection })))
const PluginsView = lazy(() => import("@/components/PluginsView").then((m) => ({ default: m.PluginsView })))
const ProjectArchivePane = lazy(() => import("@/panes/ProjectArchivePane").then((m) => ({ default: m.ProjectArchivePane })))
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
  effectiveContextLimit: number; poolAlertCount: number; settingsOpen?: boolean; settingsInitialSection: string | null; capabilitiesInitialTab?: "plugins" | "mcp" | "automation" | "identities"; onCloseSettings?: () => void; updateCheckToken: number
  knowledgeFocus: KnowledgeFocusTarget | null; slotRegistry: UiSlotRegistry; sharedSlotProps: Record<string, unknown>
  setNavPage: Dispatch<SetStateAction<NavPage>>; setWorkbenchTab: Dispatch<SetStateAction<WorkbenchTab>>
  onConsumeUpdateCheckToken: () => void; onClearKnowledgeFocus: () => void; onRefreshSettings: () => Promise<void>
  onOpenCommandPalette: () => void; onOpenInLivePreview?: (target: string) => void; onOpenFilesPanel?: () => void
  onZoomImage: (img: { src: string; name: string; path?: string; downloadUrl?: string } | null) => void
  onResolveConflict?: (conflict: AsyncSyncConflictItem, resolution: SyncConflictResolution, options?: ConflictResolutionOptions) => Promise<SyncConflictResolutionResult | void>
  showToast: (msg: string) => void; children: React.ReactNode
}

export function AppSecondaryViews(p: AppSecondaryViewsProps) {
  const { t } = useTranslation()
  const { client, daemon, session, actions, chrome, fileTabs, iceberg, navPage, workbenchTab, workspaceName, knowledgeFocus, slotRegistry, sharedSlotProps, setNavPage, onClearKnowledgeFocus, onRefreshSettings, onResolveConflict, showToast } = p
  const { set, applyPlugins } = session
  const ragModelsSettings = useMemo(() => extractRagModelsSettings(session.settings?.values), [session.settings?.values])
  const latestRef = useRef(p)
  latestRef.current = p

  const canSplitNow = () => !latestRef.current.isCompactCenter && latestRef.current.session.turns.length > 0

  const openControlPlane = useCallback(() => {
    const cur = latestRef.current
    cur.onCloseSettings?.()
    void cur.daemon.refreshHarnessOverview()
    if (cur.paneStore) {
      cur.paneStore.openPane(
        { id: "fleet", kind: "fleet", title: t("iceberg.openControlPlane"), workspacePath: cur.session.activeWorkspacePath },
        { split: canSplitNow() },
      )
      cur.setNavPage("workbench")
      return
    }
    cur.setNavPage("harness")
  }, [t])

  const goWorkbench = useCallback((tab: WorkbenchTab, after?: () => void) => {
    const cur = latestRef.current
    if (tab === "trajectory" && cur.paneStore) {
      cur.paneStore.openPane(
        { id: "trajectory", kind: "trajectory", title: t("header.trajectoryTitle"), workspacePath: cur.session.activeWorkspacePath },
        { split: canSplitNow() },
      )
      cur.setNavPage("workbench")
      after?.()
      return
    }
    cur.setNavPage("workbench")
    cur.setWorkbenchTab(tab)
    if (tab === "chat") cur.paneStore?.focusPane(PRIMARY_CHAT_PANE_ID)
    after?.()
  }, [t])

  const syncReg = useCallback((res: { sources: typeof session.registrySources; catalog: typeof session.registryCatalog } | null) => {
    if (!res) return
    latestRef.current.session.set.setRegistrySources(res.sources)
    latestRef.current.session.set.setRegistryCatalog(res.catalog)
  }, [])
  const runReg = useCallback(async (payload: Parameters<DesktopDaemonClient["mutatePluginRegistries"]>[0], msg: string) => {
    syncReg(await latestRef.current.client.mutatePluginRegistries(payload))
    latestRef.current.showToast(msg)
  }, [syncReg])
  const runPlug = useCallback(async (fn: () => Promise<Awaited<ReturnType<DesktopDaemonClient["reloadPlugins"]>>>, msg: string, refreshReg = false) => {
    latestRef.current.session.applyPlugins(await fn())
    if (refreshReg) syncReg(await latestRef.current.client.listPluginRegistries().catch(() => null))
    latestRef.current.showToast(msg)
  }, [syncReg])
  const runMcp = useCallback(async (fn: () => Promise<typeof session.mcpGateway>, msg: string) => {
    latestRef.current.session.set.setMcpGateway(await fn())
    latestRef.current.showToast(msg)
  }, [])
  const refreshMcp = useCallback(async () => {
    const snap = await latestRef.current.client.getMcpGateway().catch(() => null)
    if (snap) latestRef.current.session.set.setMcpGateway(snap)
  }, [])
  const openWorkspaceFromInbox = useCallback(async (wsPath: string) => {
    await latestRef.current.actions.handleSwitchWorkspace(wsPath)
    goWorkbench("chat")
  }, [goWorkbench])
  const dispatchPrompt = useCallback((prompt?: string) => {
    goWorkbench("chat", prompt ? () => latestRef.current.composer.setComposerText(prompt, "end") : undefined)
  }, [goWorkbench])

  const settingsModalVisible = Boolean(p.settingsOpen || navPage === "settings" || navPage === "models")
  const closeSettings = useCallback(() => {
    const cur = latestRef.current
    cur.onCloseSettings?.()
    if (cur.navPage === "settings" || cur.navPage === "models") cur.setNavPage("workbench")
  }, [])

  const renderSettingsView = useCallback((opts: { modal: boolean; onClose: () => void; initialSection?: string | null }) => {
    const cur = latestRef.current
    return (
      <SettingsView
        modal={opts.modal}
        onClose={opts.onClose}
        client={cur.client} connected={cur.daemon.connected} settings={cur.session.settings} webConfig={cur.session.webConfig} workspaceName={cur.workspaceName}
        activeSessionId={cur.session.activeSessionId} desktopNotificationsEnabled={cur.conv.desktopNotificationsEnabled} onToggleDesktopNotifications={cur.conv.handleToggleDesktopNotifications}
        teamCollaborationEnabled={cur.session.teamCollaborationEnabled} onToggleTeamCollaboration={(next) => void cur.actions.handleToggleTeamCollaboration(next)}
        onUpdateSection={cur.chrome.handleUpdateSettingsSection} onOpenControlPlane={openControlPlane} poolAlertCount={cur.poolAlertCount} onToast={cur.showToast}
        autoCheckUpdateToken={cur.updateCheckToken} onConsumeUpdateCheckToken={cur.onConsumeUpdateCheckToken}
        initialSection={opts.initialSection ?? cur.settingsInitialSection ?? (cur.navPage === "models" ? SETTINGS_MODELS_ID : cur.workbenchTab === "stats" ? SETTINGS_USAGE_ID : null)}
        modelsPanel={(
          <ModelsAndRuntimesPanel
            client={cur.client} connected={cur.daemon.connected} config={cur.session.config} activeModel={cur.session.model} activeProtocol={cur.session.protocol}
            activeEffort={cur.session.reasoningEffort} onPoolChanged={() => void cur.daemon.refreshHarnessOverview()} onToast={cur.showToast}
            onFetchModels={async (inp) => {
              const res = await cur.client.fetchModels(inp)
              if (Array.isArray(res.items) && res.items.length > 0) cur.session.set.setModelCatalog(res.items)
              return res
            }}
            onSelectModel={async (inp) => {
              const res = await cur.client.saveProvider(inp)
              cur.session.set.setConfig(res.config)
              cur.session.applySnapshot(res.session, { syncBusy: false })
              const matched = findModelDescriptor(cur.session.modelCatalog, inp.model)
              if (matched) cur.session.set.setActiveModelMeta(matched)
              cur.showToast(t("appWave3.modelSwitched", { model: inp.model }))
            }}
            ragModelsSection={(
              <RagModelsSection
                value={ragModelsSettings} kbV3Client={cur.knowledge.kbV3Client} onRefreshDatasets={cur.knowledge.refreshDatasets} onRefreshSettings={cur.onRefreshSettings} onToast={cur.showToast}
                onSave={async (next) => {
                  try {
                    await cur.chrome.handleUpdateSettingsSection("ragModels", next as unknown as Record<string, unknown>)
                    await cur.knowledge.refreshDatasets()
                    cur.showToast(t("ragModels.savedToast"))
                  } catch (err) {
                    cur.showToast(t("ragModels.saveFailed", { message: err instanceof Error ? err.message : String(err) }))
                    throw err
                  }
                }}
              />
            )}
          />
        )}
        usagePanel={<StatsView stats={cur.session.stats} model={cur.session.model} sessions={cur.session.sessions} activeSessionId={cur.session.activeSessionId} workspaceName={cur.workspaceName} contextLimit={cur.effectiveContextLimit} compacting={cur.session.compacting} fetchHeatmap={(days) => cur.client.getStatsHeatmap(days)} onCompact={() => void cur.actions.handleCompact()} onOpenTrajectory={() => { opts.onClose(); goWorkbench("trajectory") }} onResumeSession={(sid) => { opts.onClose(); void cur.actions.handleResumeSession(sid) }} onRefreshModelMeta={() => void cur.actions.handleRefreshModelMeta()} />}
      />
    )
  }, [goWorkbench, openControlPlane, ragModelsSettings, t])

  const renderSettingsModal = () => (
    <Dialog open={settingsModalVisible} onOpenChange={(open) => { if (!open) closeSettings() }}>
      <DialogContent
        hideClose
        data-testid="settings-modal"
        className="flex h-[min(82dvh,640px)] w-[min(92vw,860px)] max-w-[860px] flex-col overflow-hidden rounded-2xl p-0 shadow-[var(--ai4j-shadow-lg)] ring-1 ring-black/[0.06] dark:ring-white/[0.08]"
      >
        <DialogTitle className="sr-only">{t("settings6.title")}</DialogTitle>
        <DialogDescription className="sr-only">{t("settings6.groupGeneral")}</DialogDescription>
        <Suspense fallback={<div className="flex flex-1 items-center justify-center text-[13px] text-[var(--ai4j-text-muted)]">{t("common.loading")}</div>}>
          {renderSettingsView({ modal: true, onClose: closeSettings })}
        </Suspense>
      </DialogContent>
    </Dialog>
  )

  const renderKnowledgeView = useCallback(() => {
    const cur = latestRef.current
    return (
      <KnowledgeView
        kbClient={cur.knowledge.kbClient} kbV2Client={cur.knowledge.kbV2Client} kbV3Client={cur.knowledge.kbV3Client} activeSessionId={cur.session.activeSessionId}
        datasets={cur.knowledge.datasets} mountedDatasetIds={cur.knowledge.sessionMount.mountedDatasetIds} isLocalTarget={cur.client.getTarget().isLocal}
        connected={cur.daemon.connected} onReconnect={() => void cur.daemon.connectDaemon()}
        initialDatasetId={knowledgeFocus?.datasetId} initialDocumentId={knowledgeFocus?.documentId} initialChunkId={knowledgeFocus?.chunkId}
        initialRange={typeof knowledgeFocus?.startOffset === "number" && typeof knowledgeFocus?.endOffset === "number" && knowledgeFocus.endOffset > knowledgeFocus.startOffset ? { start: knowledgeFocus.startOffset, end: knowledgeFocus.endOffset } : null}
        onConsumeInitialFocus={onClearKnowledgeFocus} onRefreshDatasets={cur.knowledge.refreshDatasets} onRefreshSettings={onRefreshSettings}
        onToggleMountDataset={cur.knowledge.toggleDatasetMount}
        onOpenRagModelsSettings={() => {
          void onRefreshSettings()
          setNavPage("models")
        }}
        onAskInChat={(dsId, question) => {
          if (dsId) void cur.knowledge.ensureDatasetMounted(dsId)
          dispatchPrompt(question)
        }}
        isMac={cur.isMac} onToast={showToast} onZoomImage={cur.onZoomImage}
      />
    )
  }, [dispatchPrompt, knowledgeFocus, onClearKnowledgeFocus, onRefreshSettings, setNavPage, showToast])

  const renderNeedsYouView = useCallback(() => (
    <div className="mx-auto flex h-full min-h-0 w-full max-w-4xl flex-1 flex-col">
      <Suspense fallback={null}>
        <PeerHandoffAndDossierSection client={client} onToast={showToast} onChanged={() => { void iceberg.refreshGlobalInbox(); void daemon.refreshHarnessOverview() }} />
      </Suspense>
      <AsyncDecisionList items={mergeInboxItems(iceberg.localMicroCards, iceberg.globalInbox.items)} syncConflicts={iceberg.syncConflicts} defaultScope="all" loading={iceberg.globalInboxLoading} activeWorkspacePath={session.activeWorkspacePath} onRefresh={iceberg.refreshGlobalInbox} onJumpToSession={actions.handleJumpToSession} onSelectWorkspace={openWorkspaceFromInbox} onInspectTask={iceberg.handleInspectTask} onApproveItem={iceberg.handleApproveItem} onRejectItem={iceberg.handleRejectItem} onAnswerEscalation={iceberg.handleAnswerEscalation} onResolveDecision={iceberg.handleResolveDecision} onResolveConflict={onResolveConflict} onSteerItem={iceberg.handleSteerItem} onCancelItem={iceberg.handleCancelItem} onOpenControlPlane={openControlPlane} />
    </div>
  ), [actions.handleJumpToSession, client, daemon.refreshHarnessOverview, iceberg.globalInbox.items, iceberg.globalInboxLoading, iceberg.handleAnswerEscalation, iceberg.handleApproveItem, iceberg.handleCancelItem, iceberg.handleInspectTask, iceberg.handleRejectItem, iceberg.handleResolveDecision, iceberg.handleSteerItem, iceberg.localMicroCards, iceberg.refreshGlobalInbox, iceberg.syncConflicts, onResolveConflict, openControlPlane, openWorkspaceFromInbox, session.activeWorkspacePath, showToast])

  const renderFleetView = useCallback(() => {
    const cur = latestRef.current
    return (
      <HarnessView client={client} overview={session.harnessOverview} loading={session.harnessLoading} activeNodeId={session.activeNodeId} workspaceName={workspaceName} workspacePath={session.activeWorkspacePath ?? undefined} workspaces={session.workspaces} providerConfig={session.config} activeModel={session.model} theme={chrome.theme} onToggleTheme={chrome.handleToggleTheme} onOpenCommandPalette={cur.onOpenCommandPalette} onBackToChat={() => goWorkbench("chat")} onOpenModels={() => setNavPage("models")} onOpenSettings={() => setNavPage("settings")} onSwitchWorkspace={actions.handleSwitchWorkspace} onRefresh={daemon.refreshHarnessOverview} onSwitchNode={actions.handleSwitchNode} onSwitchToHarnessChat={dispatchPrompt} onOpenFile={(fp, opts) => goWorkbench("chat", () => fileTabs.handleOpenWorkspaceFileCb(fp, opts))} onToast={showToast} />
    )
  }, [actions.handleSwitchNode, actions.handleSwitchWorkspace, chrome.handleToggleTheme, chrome.theme, client, daemon.refreshHarnessOverview, dispatchPrompt, fileTabs.handleOpenWorkspaceFileCb, goWorkbench, session.activeNodeId, session.activeWorkspacePath, session.config, session.harnessLoading, session.harnessOverview, session.model, session.workspaces, setNavPage, showToast, workspaceName])

  const renderPluginsView = useCallback(() => (
    <PluginsView
      client={client} connected={daemon.connected} onReconnect={() => void daemon.connectDaemon()} initialTab={p.capabilitiesInitialTab}
      plugins={session.plugins} marketplace={session.marketplace} pluginsDir={session.pluginsDir} skills={session.skills}
      harnessOverview={session.harnessOverview} mcpGateway={session.mcpGateway} registrySources={session.registrySources} registryCatalog={session.registryCatalog}
      onRefreshHarnessOverview={daemon.refreshHarnessOverview} onDispatchPrompt={dispatchPrompt} onToast={showToast}
      onAddRegistry={(url, name) => runReg({ action: "add", url, ...(name ? { name } : {}) }, t("appWave3.pluginSourceAdded", { name: name || url }))}
      onRemoveRegistry={(id) => runReg({ action: "remove", id }, t("appWave3.pluginSourceRemoved", { id }))}
      onRefreshRegistries={(id) => runReg({ action: "refresh", ...(id ? { id } : {}) }, t("appWave3.pluginCatalogRefreshed"))}
      onToggle={(id, en) => runPlug(() => client.togglePlugin(id, en), t(en ? "appWave3.pluginEnabled" : "appWave3.pluginDisabled", { id }))}
      onInstall={(src) => runPlug(() => client.installPlugin(src), t("appWave3.pluginInstalled", { src }), true)}
      onUpdate={(id) => runPlug(() => client.updatePlugin(id), t("appWave3.pluginUpdated", { id }))}
      onRemove={(id) => runPlug(() => client.removePlugin(id), t("appWave3.pluginUninstalled", { id }))}
      onReload={async () => {
        applyPlugins(await client.reloadPlugins())
        const [mcp, sk, reg] = await Promise.all([client.getMcpGateway().catch(() => null), client.getSkills().catch(() => null), client.listPluginRegistries().catch(() => null)])
        if (mcp) set.setMcpGateway(mcp)
        if (sk) set.setSkills(sk)
        syncReg(reg)
        showToast(t("appWave3.mcpStatusRefreshed"))
      }}
      onToggleMcp={(server, en) => runMcp(() => client.toggleMcpServer(server, en), t(en ? "appWave3.mcpEnabled" : "appWave3.mcpDisabled", { server }))}
      onResetMcpGateway={() => runMcp(() => client.resetMcpGateway(), t("appWave3.mcpReconnected"))}
      onChangeMcpMode={(nextMode) => runMcp(() => client.setMcpToolMode(nextMode), t(nextMode === "gateway" ? "appWave3.mcpGatewayOn" : "appWave3.mcpGatewayOff"))}
      onSaveMcpServer={(payload) => runMcp(() => client.saveMcpServer(payload), payload.json ? t("appWave3.mcpImported") : t("appWave3.mcpSaved", { name: payload.name }))}
      onDeleteMcpServer={(server) => runMcp(() => client.deleteMcpServer(server), t("appWave3.mcpDeleted", { server }))}
      onRefreshMcpGateway={refreshMcp} onEnterCreatorMode={() => goWorkbench("chat", () => latestRef.current.composer.setComposerText(t("pluginsView.actions.createPluginPrompt"), "end"))}
    />
  ), [applyPlugins, client, daemon.connectDaemon, daemon.connected, daemon.refreshHarnessOverview, dispatchPrompt, goWorkbench, p.capabilitiesInitialTab, refreshMcp, runMcp, runPlug, runReg, session.harnessOverview, session.marketplace, session.mcpGateway, session.plugins, session.pluginsDir, session.registryCatalog, session.registrySources, session.skills, set, showToast, syncReg, t])

  const renderCenterPane = useCallback(({ pane, payload, isSplit, onClose }: IsolatedPaneRenderContext) => {
    const cur = latestRef.current
    const fallback = <div className="flex flex-1 items-center justify-center text-[13px] text-[var(--ai4j-text-muted)]">{t("common.loading")}</div>
    if (pane.kind === "needs-you") return <Suspense fallback={fallback}>{renderNeedsYouView()}</Suspense>
    if (pane.kind === "knowledge") return <Suspense fallback={fallback}>{renderKnowledgeView()}</Suspense>
    if (pane.kind === "fleet") return <Suspense fallback={fallback}>{renderFleetView()}</Suspense>
    if (pane.kind === "settings") {
      const section = typeof pane.meta?.initialSection === "string" ? pane.meta.initialSection : null
      return (
        <div data-testid="settings-pane-host" className="flex min-h-0 flex-1 flex-col overflow-hidden">
          <Suspense fallback={fallback}>{renderSettingsView({ modal: false, onClose, initialSection: section })}</Suspense>
        </div>
      )
    }
    if (pane.kind === "memory") return <Suspense fallback={fallback}><MemoryView client={client} connected={daemon.connected} workspaceName={workspaceName} activeSessionId={session.activeSessionId} onToast={showToast} /></Suspense>
    if (pane.kind === "trajectory") return <Suspense fallback={fallback}><TrajectoryView entries={session.trajectory} /></Suspense>
    if (pane.kind === "archive") {
      return (
        <Suspense fallback={fallback}>
          <ProjectArchivePane
            workspaceName={workspaceName} overview={session.harnessOverview} deliverables={session.deliverables} loading={session.harnessLoading}
            client={client} onToast={showToast}
            onRefresh={() => void daemon.refreshHarnessOverview()}
            onOpenDeliverable={(item) => {
              set.setSelectedDeliverable(item)
              cur.paneStore?.openPane({ id: `deliverable:${item.id}`, kind: "deliverable", title: item.title || t("panes.deliverablePaneTitle"), workspacePath: session.activeWorkspacePath, resourceId: item.id }, { split: canSplitNow() })
            }}
            onOpenDocSync={() => cur.paneStore?.openPane({ id: "docsync", kind: "docsync", title: t("ade.docSyncTitle"), workspacePath: session.activeWorkspacePath }, { split: canSplitNow() })}
            onOpenDuty={() => cur.paneStore?.openPane({ id: "duty", kind: "duty", title: t("ade.dutyTitle"), workspacePath: session.activeWorkspacePath }, { split: canSplitNow() })}
            onOpenTopology={() => cur.paneStore?.openPane({ id: "fleet-topology", kind: "fleet-topology", title: t("ade.fleetTopologyTitle"), workspacePath: session.activeWorkspacePath }, { split: canSplitNow() })}
            onOpenMemory={() => cur.paneStore?.openPane({ id: "memory", kind: "memory", title: t("sidebar.memoryExplorer"), workspacePath: session.activeWorkspacePath }, { split: canSplitNow() })}
            onOpenTrajectory={() => cur.paneStore?.openPane({ id: "trajectory", kind: "trajectory", title: t("header.trajectoryTitle"), workspacePath: session.activeWorkspacePath }, { split: canSplitNow() })}
            onOpenFleet={openControlPlane}
          />
        </Suspense>
      )
    }
    if (pane.kind === "docsync") return <Suspense fallback={fallback}><DocSyncConflictPane client={client} hideTitle={isSplit} onToast={showToast} /></Suspense>
    if (pane.kind === "fleet-topology") return <Suspense fallback={fallback}><FleetTopologyPane client={client} hideTitle={isSplit} onToast={showToast} /></Suspense>
    if (pane.kind === "duty") return <Suspense fallback={fallback}><DutyGovernancePane client={client} hideTitle={isSplit} onToast={showToast} /></Suspense>
    if (pane.kind === "sandbox-plugin") {
      const slotId = pane.meta?.slotId === "conversation.view" ? "conversation.view" : "main.panel"
      if (pane.pluginId && slotRegistry.getKeyed(slotId, pane.pluginId)) {
        return <div className="min-h-0 flex-1 overflow-y-auto p-4 sm:p-6"><SlotKeyedView entry={slotRegistry.getKeyed(slotId, pane.pluginId)} slotId={slotId} props={sharedSlotProps} onDisablePlugin={daemon.handleDisablePlugin} /></div>
      }
      return <Suspense fallback={fallback}>{renderPluginsView()}</Suspense>
    }
    if (pane.kind === "worker") {
      return (
        <Suspense fallback={fallback}>
          <WorkerDetailPane
            agents={session.agentsSnapshot} harnessOverview={session.harnessOverview} harnessBlueprints={session.harnessOverview?.agentBlueprints ?? []} harnessSquadRuns={session.harnessOverview?.squadRuns ?? []}
            selectedWorkerId={pane.resourceId ?? null} client={client} workspaceName={workspaceName} activeModel={session.model}
            liveStreamText={payload.text || undefined}
            onFollowUpAgent={(prompt) => dispatchPrompt(prompt)} onRefreshAgents={() => void daemon.refreshHarnessOverview()} onToast={showToast}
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
        path: fallbackPath,
        basename: fallbackPath.split("/").pop() || fallbackPath,
        content: "",
        size: fallbackPatch.length,
        diffPatch: fallbackPatch,
        viewMode: "diff",
      } : null)

      if (!targetTab) {
        return (
          <div data-testid="diff-pane-panel" className="flex min-h-0 flex-1 flex-col overflow-hidden bg-[var(--ai4j-surface-0)] p-4">
            <div className="mb-3 flex items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] pb-2">
              <div className="flex items-center gap-1.5 text-[14px] font-semibold text-[var(--ai4j-text-primary)]">
                <FileDiff className="h-4 w-4 text-[var(--ai4j-accent)]" />
                <span>{t("dock.modifiedFilesTitle")}</span>
                <span className="font-mono text-[13px] font-normal tabular-nums text-[var(--ai4j-text-dim)]">{session.files.length}</span>
              </div>
              {cur.onOpenFilesPanel && (
                <button type="button" onClick={cur.onOpenFilesPanel} className="inline-flex cursor-pointer items-center gap-1.5 rounded-lg border border-[var(--ai4j-border-default)] px-2.5 py-1 text-[13px] text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]">
                  <FolderOpen className="h-3.5 w-3.5" /><span>{t("dockWave3.browseWorkspaceFiles")}</span>
                </button>
              )}
            </div>
            {session.files.length === 0 ? (
              <div className="flex flex-1 flex-col items-center justify-center gap-2 text-center text-[13px] text-[var(--ai4j-text-dim)]">
                <FileDiff className="h-5 w-5 opacity-50" />
                <span>{t("dock.noModifiedFiles")}</span>
              </div>
            ) : (
              <div className="min-h-0 flex-1 space-y-1 overflow-y-auto">
                {session.files.map((mf) => {
                  const base = mf.path.replace(/\\/g, "/").split("/").pop() || mf.path
                  return (
                    <button
                      key={mf.path}
                      type="button"
                      onClick={() => void fileTabs.handleOpenWorkspaceFileCb(mf.path, { preferDiff: true })}
                      className="flex w-full cursor-pointer items-center justify-between gap-2 rounded-lg border border-[var(--ai4j-border-subtle)] px-3 py-2 text-left text-[13px] transition-colors hover:border-[var(--ai4j-border-strong)] hover:bg-[var(--ai4j-alpha-subtle)]"
                    >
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
              onOpenFile={(fp) => void fileTabs.handleOpenWorkspaceFileCb(fp)}
              onToggleViewMode={(mode) => fileTabs.handleToggleFileTabMode(targetTab.path, mode)}
              onRefreshFile={() => void fileTabs.handleRefreshFileTab(targetTab.path)}
              onCloseTab={onClose}
              onOpenInLivePreview={cur.onOpenInLivePreview}
              onOpenInApp={(fp, app, line) => void fileTabs.handleOpenInAppCb(fp, app, line)}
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
              onSelectDeliverable={set.setSelectedDeliverable}
              onOpenFile={(fp) => void fileTabs.handleOpenWorkspaceFileCb(fp)}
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
  }, [client, daemon.connected, daemon.handleDisablePlugin, daemon.refreshHarnessOverview, dispatchPrompt, fileTabs.handleOpenInAppCb, fileTabs.handleOpenWorkspaceFileCb, fileTabs.handleRefreshFileTab, fileTabs.handleToggleFileTabMode, fileTabs.openFileTabs, fileTabs.sessionFileDiffs, openControlPlane, renderFleetView, renderKnowledgeView, renderNeedsYouView, renderPluginsView, renderSettingsView, session.activeSessionId, session.activeWorkspacePath, session.agentsSnapshot, session.deliverables, session.files, session.harnessLoading, session.harnessOverview, session.model, session.selectedDeliverable, session.trajectory, set.setSelectedDeliverable, sharedSlotProps, showToast, slotRegistry, t, workspaceName])

  const renderContent = () => {
    // Always keep PaneManager mounted as the single center surface whenever paneStore is active (zero split-brain unmount).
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
      {settingsModalVisible && renderSettingsModal()}
    </>
  )
}

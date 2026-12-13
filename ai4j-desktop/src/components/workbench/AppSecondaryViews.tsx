import type React from "react"
import { lazy, Suspense, useMemo, type Dispatch, type SetStateAction } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { SETTINGS_MODELS_ID, SETTINGS_USAGE_ID } from "@/components/settings/settingsIds"
import { Dialog, DialogContent, DialogDescription, DialogTitle } from "@/components/ui/dialog"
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
  onOpenCommandPalette: () => void; onZoomImage: (img: { src: string; name: string; path?: string; downloadUrl?: string } | null) => void
  onResolveConflict?: (conflict: AsyncSyncConflictItem, resolution: SyncConflictResolution, options?: ConflictResolutionOptions) => Promise<SyncConflictResolutionResult | void>
  showToast: (msg: string) => void; children: React.ReactNode
}

export function AppSecondaryViews(p: AppSecondaryViewsProps) {
  const { t } = useTranslation()
  const { client, daemon, session, actions, chrome, conv, composer, fileTabs, knowledge, iceberg, navPage, workbenchTab, workspaceName, knowledgeFocus, slotRegistry, sharedSlotProps, setNavPage, setWorkbenchTab, onClearKnowledgeFocus, onRefreshSettings, onResolveConflict, showToast } = p
  const { set, applyPlugins, applySnapshot } = session
  const ragModelsSettings = useMemo(() => extractRagModelsSettings(session.settings?.values), [session.settings?.values])

  const openControlPlane = () => {
    p.onCloseSettings?.()
    setNavPage("harness")
    void daemon.refreshHarnessOverview()
  }
  const goWorkbench = (tab: WorkbenchTab, after?: () => void) => {
    setNavPage("workbench")
    setWorkbenchTab(tab)
    after?.()
  }
  const syncReg = (res: { sources: typeof session.registrySources; catalog: typeof session.registryCatalog } | null) => {
    if (!res) return
    set.setRegistrySources(res.sources)
    set.setRegistryCatalog(res.catalog)
  }
  const runReg = async (payload: Parameters<DesktopDaemonClient["mutatePluginRegistries"]>[0], msg: string) => {
    syncReg(await client.mutatePluginRegistries(payload))
    showToast(msg)
  }
  const runPlug = async (fn: () => Promise<Awaited<ReturnType<DesktopDaemonClient["reloadPlugins"]>>>, msg: string, refreshReg = false) => {
    applyPlugins(await fn())
    if (refreshReg) syncReg(await client.listPluginRegistries().catch(() => null))
    showToast(msg)
  }
  const runMcp = async (fn: () => Promise<typeof session.mcpGateway>, msg: string) => {
    set.setMcpGateway(await fn())
    showToast(msg)
  }
  const refreshMcp = async () => {
    const snap = await client.getMcpGateway().catch(() => null)
    if (snap) set.setMcpGateway(snap)
  }
  const openWorkspaceFromInbox = async (wsPath: string) => {
    await actions.handleSwitchWorkspace(wsPath)
    goWorkbench("chat")
  }
  const dispatchPrompt = (prompt?: string) => goWorkbench("chat", prompt ? () => composer.setComposerText(prompt, "end") : undefined)

  const settingsModalVisible = Boolean(p.settingsOpen || navPage === "settings" || navPage === "models")
  const closeSettings = () => {
    p.onCloseSettings?.()
    if (navPage === "settings" || navPage === "models") setNavPage("workbench")
  }

  const renderSettingsModal = () => (
    <Dialog open={settingsModalVisible} onOpenChange={(open) => { if (!open) closeSettings() }}>
      <DialogContent
        hideClose
        data-testid="settings-modal"
        className="flex h-[min(82dvh,640px)] w-[min(92vw,860px)] max-w-[860px] flex-col overflow-hidden rounded-2xl p-0 shadow-[var(--ai4j-shadow-lg)] ring-1 ring-black/[0.06] dark:ring-white/[0.08]"
      >
        <DialogTitle className="sr-only">{t("settings6.title")}</DialogTitle>
        <DialogDescription className="sr-only">{t("settings6.groupGeneral")}</DialogDescription>
        <Suspense fallback={<div className="flex flex-1 items-center justify-center text-xs text-[var(--ai4j-text-muted)]">{t("common.loading")}</div>}>
          <SettingsView
            modal
            onClose={closeSettings}
            client={client} connected={daemon.connected} settings={session.settings} webConfig={session.webConfig} workspaceName={workspaceName}
            activeSessionId={session.activeSessionId} desktopNotificationsEnabled={conv.desktopNotificationsEnabled} onToggleDesktopNotifications={conv.handleToggleDesktopNotifications}
            teamCollaborationEnabled={session.teamCollaborationEnabled} onToggleTeamCollaboration={(next) => void actions.handleToggleTeamCollaboration(next)}
            onUpdateSection={chrome.handleUpdateSettingsSection} onOpenControlPlane={openControlPlane} poolAlertCount={p.poolAlertCount} onToast={showToast}
            autoCheckUpdateToken={p.updateCheckToken} onConsumeUpdateCheckToken={p.onConsumeUpdateCheckToken}
            initialSection={p.settingsInitialSection ?? (navPage === "models" ? SETTINGS_MODELS_ID : workbenchTab === "stats" ? SETTINGS_USAGE_ID : null)}
            modelsPanel={(
              <ModelsAndRuntimesPanel
                client={client} connected={daemon.connected} config={session.config} activeModel={session.model} activeProtocol={session.protocol}
                activeEffort={session.reasoningEffort} onPoolChanged={() => void daemon.refreshHarnessOverview()} onToast={showToast}
                onFetchModels={async (inp) => {
                  const res = await client.fetchModels(inp)
                  if (Array.isArray(res.items) && res.items.length > 0) set.setModelCatalog(res.items)
                  return res
                }}
                onSelectModel={async (inp) => {
                  const res = await client.saveProvider(inp)
                  set.setConfig(res.config)
                  applySnapshot(res.session, { syncBusy: false })
                  const matched = findModelDescriptor(session.modelCatalog, inp.model)
                  if (matched) set.setActiveModelMeta(matched)
                  showToast(t("appWave3.modelSwitched", { model: inp.model }))
                }}
                ragModelsSection={(
                  <RagModelsSection
                    value={ragModelsSettings} kbV3Client={knowledge.kbV3Client} onRefreshDatasets={knowledge.refreshDatasets} onRefreshSettings={onRefreshSettings} onToast={showToast}
                    onSave={async (next) => {
                      try {
                        await chrome.handleUpdateSettingsSection("ragModels", next as unknown as Record<string, unknown>)
                        await knowledge.refreshDatasets()
                        showToast(t("ragModels.savedToast"))
                      } catch (err) {
                        showToast(t("ragModels.saveFailed", { message: err instanceof Error ? err.message : String(err) }))
                        throw err
                      }
                    }}
                  />
                )}
              />
            )}
            usagePanel={<StatsView stats={session.stats} model={session.model} sessions={session.sessions} activeSessionId={session.activeSessionId} workspaceName={workspaceName} contextLimit={p.effectiveContextLimit} compacting={session.compacting} fetchHeatmap={(days) => client.getStatsHeatmap(days)} onCompact={() => void actions.handleCompact()} onOpenTrajectory={() => { closeSettings(); goWorkbench("trajectory") }} onResumeSession={(sid) => { closeSettings(); void actions.handleResumeSession(sid) }} onRefreshModelMeta={() => void actions.handleRefreshModelMeta()} />}
          />
        </Suspense>
      </DialogContent>
    </Dialog>
  )

  const renderKnowledgeView = () => (
    <KnowledgeView
      kbClient={knowledge.kbClient} kbV2Client={knowledge.kbV2Client} kbV3Client={knowledge.kbV3Client} activeSessionId={session.activeSessionId}
      datasets={knowledge.datasets} mountedDatasetIds={knowledge.sessionMount.mountedDatasetIds} isLocalTarget={client.getTarget().isLocal}
      connected={daemon.connected} onReconnect={() => void daemon.connectDaemon()}
      initialDatasetId={knowledgeFocus?.datasetId} initialDocumentId={knowledgeFocus?.documentId} initialChunkId={knowledgeFocus?.chunkId}
      initialRange={typeof knowledgeFocus?.startOffset === "number" && typeof knowledgeFocus?.endOffset === "number" && knowledgeFocus.endOffset > knowledgeFocus.startOffset ? { start: knowledgeFocus.startOffset, end: knowledgeFocus.endOffset } : null}
      onConsumeInitialFocus={onClearKnowledgeFocus} onRefreshDatasets={knowledge.refreshDatasets} onRefreshSettings={onRefreshSettings}
      onToggleMountDataset={knowledge.toggleDatasetMount}
      onOpenRagModelsSettings={() => {
        void onRefreshSettings()
        setNavPage("models")
      }}
      onAskInChat={(dsId, question) => {
        if (dsId) void knowledge.ensureDatasetMounted(dsId)
        dispatchPrompt(question)
      }}
      isMac={p.isMac} onToast={showToast} onZoomImage={p.onZoomImage}
    />
  )

  const renderNeedsYouView = () => (
    <div className="mx-auto flex h-full min-h-0 w-full max-w-4xl flex-1 flex-col">
      <Suspense fallback={null}>
        <PeerHandoffAndDossierSection client={client} onToast={showToast} onChanged={() => { void iceberg.refreshGlobalInbox(); void daemon.refreshHarnessOverview() }} />
      </Suspense>
      <AsyncDecisionList items={mergeInboxItems(iceberg.localMicroCards, iceberg.globalInbox.items)} syncConflicts={iceberg.syncConflicts} defaultScope="all" loading={iceberg.globalInboxLoading} activeWorkspacePath={session.activeWorkspacePath} onRefresh={iceberg.refreshGlobalInbox} onJumpToSession={actions.handleJumpToSession} onSelectWorkspace={openWorkspaceFromInbox} onInspectTask={iceberg.handleInspectTask} onApproveItem={iceberg.handleApproveItem} onRejectItem={iceberg.handleRejectItem} onAnswerEscalation={iceberg.handleAnswerEscalation} onResolveDecision={iceberg.handleResolveDecision} onResolveConflict={onResolveConflict} onSteerItem={iceberg.handleSteerItem} onCancelItem={iceberg.handleCancelItem} onOpenControlPlane={openControlPlane} />
    </div>
  )

  const renderFleetView = () => (
    <HarnessView client={client} overview={session.harnessOverview} loading={session.harnessLoading} activeNodeId={session.activeNodeId} workspaceName={workspaceName} workspacePath={session.activeWorkspacePath ?? undefined} workspaces={session.workspaces} providerConfig={session.config} activeModel={session.model} theme={chrome.theme} onToggleTheme={chrome.handleToggleTheme} onOpenCommandPalette={p.onOpenCommandPalette} onBackToChat={() => { p.paneStore?.focusPane("chat"); setNavPage("workbench") }} onOpenModels={() => setNavPage("models")} onOpenSettings={() => setNavPage("settings")} onSwitchWorkspace={actions.handleSwitchWorkspace} onRefresh={daemon.refreshHarnessOverview} onSwitchNode={actions.handleSwitchNode} onSwitchToHarnessChat={dispatchPrompt} onOpenFile={(fp, opts) => goWorkbench("chat", () => fileTabs.handleOpenWorkspaceFileCb(fp, opts))} onToast={showToast} />
  )

  const renderPluginsView = () => (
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
      onRefreshMcpGateway={refreshMcp} onEnterCreatorMode={() => goWorkbench("chat", () => composer.setComposerText(t("pluginsView.actions.createPluginPrompt"), "end"))}
    />
  )

  const renderCenterPane = ({ pane, isSplit }: IsolatedPaneRenderContext) => {
    const fallback = <div className="flex flex-1 items-center justify-center text-xs text-[var(--ai4j-text-muted)]">{t("common.loading")}</div>
    if (pane.kind === "needs-you") return <Suspense fallback={fallback}>{renderNeedsYouView()}</Suspense>
    if (pane.kind === "knowledge") return <Suspense fallback={fallback}>{renderKnowledgeView()}</Suspense>
    if (pane.kind === "fleet") return <Suspense fallback={fallback}>{renderFleetView()}</Suspense>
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
              p.paneStore?.openPane({ id: `deliverable:${item.id}`, kind: "deliverable", title: item.title || t("panes.deliverablePaneTitle"), workspacePath: session.activeWorkspacePath, resourceId: item.id }, { split: !p.isCompactCenter })
            }}
            onOpenDocSync={() => p.paneStore?.openPane({ id: "docsync", kind: "docsync", title: t("ade.docSyncTitle"), workspacePath: session.activeWorkspacePath }, { split: !p.isCompactCenter })}
            onOpenDuty={() => p.paneStore?.openPane({ id: "duty", kind: "duty", title: t("ade.dutyTitle"), workspacePath: session.activeWorkspacePath }, { split: !p.isCompactCenter })}
            onOpenTopology={() => p.paneStore?.openPane({ id: "fleet-topology", kind: "fleet-topology", title: t("ade.fleetTopologyTitle"), workspacePath: session.activeWorkspacePath }, { split: !p.isCompactCenter })}
            onOpenMemory={() => p.paneStore?.openPane({ id: "memory", kind: "memory", title: t("sidebar.memoryExplorer"), workspacePath: session.activeWorkspacePath }, { split: !p.isCompactCenter })}
            onOpenTrajectory={() => p.paneStore?.openPane({ id: "trajectory", kind: "trajectory", title: t("header.trajectoryTitle"), workspacePath: session.activeWorkspacePath }, { split: !p.isCompactCenter })}
            onOpenFleet={openControlPlane}
          />
        </Suspense>
      )
    }
    if (pane.kind === "docsync") return <Suspense fallback={fallback}><DocSyncConflictPane client={client} hideTitle={isSplit} onToast={showToast} /></Suspense>
    if (pane.kind === "fleet-topology") return <Suspense fallback={fallback}><FleetTopologyPane client={client} hideTitle={isSplit} onToast={showToast} /></Suspense>
    if (pane.kind === "duty") return <Suspense fallback={fallback}><DutyGovernancePane client={client} hideTitle={isSplit} onToast={showToast} /></Suspense>
    if (pane.kind === "sandbox-plugin") {
      if (pane.pluginId && slotRegistry.getKeyed("main.panel", pane.pluginId)) {
        return <div className="min-h-0 flex-1 overflow-y-auto p-4 sm:p-6"><SlotKeyedView entry={slotRegistry.getKeyed("main.panel", pane.pluginId)} slotId="main.panel" props={sharedSlotProps} onDisablePlugin={daemon.handleDisablePlugin} /></div>
      }
      return <Suspense fallback={fallback}>{renderPluginsView()}</Suspense>
    }
    if (pane.kind === "worker") {
      return (
        <Suspense fallback={fallback}>
          <WorkerDetailPane
            agents={session.agentsSnapshot} harnessOverview={session.harnessOverview} harnessBlueprints={session.harnessOverview?.agentBlueprints ?? []} harnessSquadRuns={session.harnessOverview?.squadRuns ?? []}
            selectedWorkerId={pane.resourceId ?? null} client={client} workspaceName={workspaceName} activeModel={session.model}
            onFollowUpAgent={(prompt) => dispatchPrompt(prompt)} onRefreshAgents={() => void daemon.refreshHarnessOverview()} onToast={showToast}
          />
        </Suspense>
      )
    }
    if (pane.kind === "diff") {
      const targetTab = fileTabs.openFileTabs.find((ft) => ft.path === pane.resourceId) ?? fileTabs.openFileTabs[0]
      if (!targetTab) return <div className="flex flex-1 items-center justify-center text-xs text-[var(--ai4j-text-dim)]">{t("panes.archiveEmpty")}</div>
      return (
        <Suspense fallback={fallback}>
          <WorkspaceFileTabViewer
            tab={targetTab} workspaceName={workspaceName} treeEntries={[]} expandedDirs={{}} treeLoading={false}
            onToggleDir={() => {}} onRefreshTree={() => {}} onOpenFile={(fp) => void fileTabs.handleOpenWorkspaceFileCb(fp)}
            onToggleViewMode={(mode) => fileTabs.handleToggleFileTabMode(targetTab.path, mode)}
            onRefreshFile={() => void fileTabs.handleRefreshFileTab(targetTab.path)}
            onOpenInApp={(fp, app, line) => void fileTabs.handleOpenInAppCb(fp, app, line)}
          />
        </Suspense>
      )
    }
    if (pane.kind === "deliverable") {
      return (
        <Suspense fallback={fallback}>
          <DeliverablePackPane
            client={client} workspaceName={workspaceName} deliverables={session.deliverables}
            selectedDeliverable={session.selectedDeliverable} tasks={session.harnessOverview?.tasks ?? []}
            onSelectDeliverable={set.setSelectedDeliverable}
            onOpenFile={(fp) => void fileTabs.handleOpenWorkspaceFileCb(fp)}
            onToast={showToast}
          />
        </Suspense>
      )
    }
    return null
  }

  const renderContent = () => {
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
    if (p.paneStore) {
      return <PaneManager store={p.paneStore} primaryChatNode={p.children} renderPane={renderCenterPane} compact={p.isCompactCenter} />
    }
    return p.children
  }

  return (
    <>
      <Suspense fallback={<div className="flex flex-1 items-center justify-center text-xs text-[var(--ai4j-text-muted)]">{t("common.loading")}</div>}>
        {renderContent()}
      </Suspense>
      {settingsModalVisible && renderSettingsModal()}
    </>
  )
}

import type React from "react"
import { lazy, Suspense, useMemo, type Dispatch, type SetStateAction } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { AsyncDecisionList } from "@/components/workbench/AsyncDecisionList"
import { RagModelsSection } from "@/components/settings/RagModelsSection"
import { SETTINGS_MODELS_ID, SETTINGS_USAGE_ID } from "@/components/settings/SettingsSidebar"
import type { AppSessionState } from "@/hooks/useAppSessionState"
import type { useIcebergWorkbench } from "@/hooks/useIcebergWorkbench"
import type { useKnowledgeState } from "@/hooks/useKnowledgeState"
import type { OpenWorkspaceFileOptions } from "@/hooks/useWorkspaceFileTabs"
import { extractRagModelsSettings } from "@/lib/knowledgeUtils"
import { findModelDescriptor } from "@/lib/trajectoryHydrator"
import { mergeInboxItems, type AsyncSyncConflictItem, type SyncConflictResolution } from "@/lib/workbenchOverview"
import { SlotKeyedView, type UiSlotRegistry } from "@/slots/UiSlotRegistry"
import type { AgentMode, NavPage, RemoteNodeConnection, WorkbenchTab } from "@/types"
import type { KnowledgeFocusTarget } from "@/types/knowledge"

const HarnessView = lazy(() => import("@/components/HarnessView").then((m) => ({ default: m.HarnessView })))
const KnowledgeView = lazy(() => import("@/components/knowledge/KnowledgeView").then((m) => ({ default: m.KnowledgeView })))
const MemoryView = lazy(() => import("@/components/MemoryView").then((m) => ({ default: m.MemoryView })))
const ModelsView = lazy(() => import("@/components/ModelsView").then((m) => ({ default: m.ModelsView })))
const PluginsView = lazy(() => import("@/components/PluginsView").then((m) => ({ default: m.PluginsView })))
const SettingsView = lazy(() => import("@/components/SettingsView").then((m) => ({ default: m.SettingsView })))
const StatsView = lazy(() => import("@/components/StatsView").then((m) => ({ default: m.StatsView })))
const TrajectoryView = lazy(() => import("@/components/TrajectoryView").then((m) => ({ default: m.TrajectoryView })))

export interface AppSecondaryViewsProps {
  client: DesktopDaemonClient
  connected: boolean
  session: AppSessionState
  knowledge: ReturnType<typeof useKnowledgeState>
  iceberg: ReturnType<typeof useIcebergWorkbench>
  navPage: NavPage
  workbenchTab: WorkbenchTab
  workspaceName: string
  theme: "light" | "dark"
  isMac: boolean
  effectiveContextLimit: number
  poolAlertCount: number
  settingsInitialSection: string | null
  updateCheckToken: number
  desktopNotificationsEnabled: boolean
  knowledgeFocus: KnowledgeFocusTarget | null
  slotRegistry: UiSlotRegistry
  sharedSlotProps: Record<string, unknown>
  setNavPage: Dispatch<SetStateAction<NavPage>>
  setWorkbenchTab: Dispatch<SetStateAction<WorkbenchTab>>
  onConsumeUpdateCheckToken: () => void
  onClearKnowledgeFocus: () => void
  onToggleTheme: () => void
  onToggleDesktopNotifications: (next: boolean) => void
  onToggleTeamCollaboration: (next: boolean) => void
  onUpdateSettingsSection: (namespace: string, patch: Record<string, unknown>) => Promise<void>
  onRefreshSettings: () => Promise<void>
  onRefreshHarnessOverview: () => Promise<void>
  onSwitchWorkspace: (workspacePath: string) => Promise<void>
  onSwitchNode: (node: RemoteNodeConnection) => Promise<void>
  onCompact: (focus?: string) => Promise<void>
  onResumeSession: (sessionId: string) => Promise<void>
  onJumpToSession?: (sessionId: string, workspacePath?: string | null) => Promise<void> | void
  onRefreshModelMeta: () => Promise<void>
  onModeChange: (mode: AgentMode) => Promise<void>
  onSetComposerText: (nextText: string, caretPos?: "start" | "end") => void
  onOpenWorkspaceFile: (filePath: string, opts?: OpenWorkspaceFileOptions) => void
  onOpenCommandPalette: () => void
  onDisablePlugin: (pluginId: string) => void
  onZoomImage: (img: { src: string; name: string; path?: string; downloadUrl?: string } | null) => void
  onResolveConflict?: (conflict: AsyncSyncConflictItem, resolution: SyncConflictResolution) => Promise<void>
  showToast: (msg: string) => void
  children: React.ReactNode
}

export function AppSecondaryViews(p: AppSecondaryViewsProps) {
  const { t } = useTranslation()
  const {
    client, connected, session, knowledge, iceberg, navPage, workbenchTab, workspaceName,
    theme, isMac, effectiveContextLimit, poolAlertCount, settingsInitialSection, updateCheckToken,
    desktopNotificationsEnabled, knowledgeFocus, slotRegistry, sharedSlotProps,
    setNavPage, setWorkbenchTab, onConsumeUpdateCheckToken, onClearKnowledgeFocus,
    onToggleTheme, onToggleDesktopNotifications, onToggleTeamCollaboration,
    onUpdateSettingsSection, onRefreshSettings, onRefreshHarnessOverview,
    onSwitchWorkspace, onSwitchNode, onCompact, onResumeSession, onJumpToSession, onRefreshModelMeta,
    onModeChange, onSetComposerText, onOpenWorkspaceFile, onOpenCommandPalette,
    onDisablePlugin, onZoomImage, onResolveConflict, showToast, children,
  } = p
  const { set, applyPlugins, applySnapshot } = session

  const ragModelsSettings = useMemo(() => extractRagModelsSettings(session.settings?.values), [session.settings?.values])

  const renderContent = () => {
    if (navPage.startsWith("plugin:") && slotRegistry.getKeyed("main.panel", navPage.slice(7))) {
      return (
        <div className="min-h-0 flex-1 overflow-y-auto p-6">
          <SlotKeyedView
            entry={slotRegistry.getKeyed("main.panel", navPage.slice(7))}
            slotId="main.panel"
            props={sharedSlotProps}
            onDisablePlugin={onDisablePlugin}
          />
        </div>
      )
    }

    if (navPage === "settings" || navPage === "models") {
      return (
        <SettingsView
          client={client}
          connected={connected}
          settings={session.settings}
          webConfig={session.webConfig}
          desktopNotificationsEnabled={desktopNotificationsEnabled}
          onToggleDesktopNotifications={onToggleDesktopNotifications}
          teamCollaborationEnabled={session.teamCollaborationEnabled}
          onToggleTeamCollaboration={onToggleTeamCollaboration}
          onUpdateSection={onUpdateSettingsSection}
          onOpenModels={() => setNavPage("models")}
          onBackToWorkbench={() => setNavPage("workbench")}
          poolAlertCount={poolAlertCount}
          onPoolChanged={() => void onRefreshHarnessOverview()}
          initialSection={
            settingsInitialSection ??
            (navPage === "models" ? SETTINGS_MODELS_ID : workbenchTab === "stats" ? SETTINGS_USAGE_ID : null)
          }
          modelsPanel={
            <ModelsView
              config={session.config}
              activeModel={session.model}
              activeProtocol={session.protocol}
              activeEffort={session.reasoningEffort}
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
              ragModelsSection={
                <RagModelsSection
                  value={ragModelsSettings}
                  kbV3Client={knowledge.kbV3Client}
                  onRefreshDatasets={knowledge.refreshDatasets}
                  onRefreshSettings={onRefreshSettings}
                  onToast={showToast}
                  onSave={async (next) => {
                    try {
                      await onUpdateSettingsSection("ragModels", next as unknown as Record<string, unknown>)
                      await knowledge.refreshDatasets()
                      showToast(t("ragModels.savedToast"))
                    } catch (err) {
                      showToast(t("ragModels.saveFailed", { message: err instanceof Error ? err.message : String(err) }))
                      throw err
                    }
                  }}
                />
              }
            />
          }
          usagePanel={
            <StatsView
              stats={session.stats}
              model={session.model}
              sessions={session.sessions}
              activeSessionId={session.activeSessionId}
              workspaceName={workspaceName}
              contextLimit={effectiveContextLimit}
              compacting={session.compacting}
              fetchHeatmap={(days) => client.getStatsHeatmap(days)}
              onCompact={() => void onCompact()}
              onOpenTrajectory={() => {
                setNavPage("workbench")
                setWorkbenchTab("trajectory")
              }}
              onResumeSession={(sid) => void onResumeSession(sid)}
              onRefreshModelMeta={() => void onRefreshModelMeta()}
            />
          }
          onToast={showToast}
          autoCheckUpdateToken={updateCheckToken}
          onConsumeUpdateCheckToken={onConsumeUpdateCheckToken}
        />
      )
    }

    if (navPage === "memory") {
      return (
        <MemoryView
          client={client}
          connected={connected}
          workspaceName={workspaceName}
          activeSessionId={session.activeSessionId}
          onToast={showToast}
        />
      )
    }

    if (navPage === "knowledge") {
      return (
        <KnowledgeView
          kbClient={knowledge.kbClient}
          kbV2Client={knowledge.kbV2Client}
          kbV3Client={knowledge.kbV3Client}
          activeSessionId={session.activeSessionId}
          datasets={knowledge.datasets}
          mountedDatasetIds={knowledge.sessionMount.mountedDatasetIds}
          isLocalTarget={client.getTarget().isLocal}
          initialDatasetId={knowledgeFocus?.datasetId}
          initialDocumentId={knowledgeFocus?.documentId}
          initialChunkId={knowledgeFocus?.chunkId}
          initialRange={
            typeof knowledgeFocus?.startOffset === "number" &&
            typeof knowledgeFocus?.endOffset === "number" &&
            knowledgeFocus.endOffset > knowledgeFocus.startOffset
              ? { start: knowledgeFocus.startOffset, end: knowledgeFocus.endOffset }
              : null
          }
          onConsumeInitialFocus={onClearKnowledgeFocus}
          onRefreshDatasets={knowledge.refreshDatasets}
          onRefreshSettings={onRefreshSettings}
          onToggleMountDataset={knowledge.toggleDatasetMount}
          onOpenRagModelsSettings={() => {
            void onRefreshSettings()
            setNavPage("models")
          }}
          onAskInChat={(dsId, question) => {
            if (dsId) void knowledge.ensureDatasetMounted(dsId)
            setNavPage("workbench")
            setWorkbenchTab("chat")
            onSetComposerText(question, "end")
          }}
          onBackToWorkbench={() => setNavPage("workbench")}
          onOpenCommandPalette={onOpenCommandPalette}
          isMac={isMac}
          onToast={showToast}
          onZoomImage={onZoomImage}
        />
      )
    }

    if (navPage === "inbox") {
      return (
        <div className="mx-auto flex h-full min-h-0 w-full max-w-4xl flex-1 flex-col">
          <AsyncDecisionList
            items={mergeInboxItems(iceberg.localMicroCards, iceberg.globalInbox.items)}
            defaultScope="all"
            loading={iceberg.globalInboxLoading}
            activeWorkspacePath={session.activeWorkspacePath}
            onRefresh={iceberg.refreshGlobalInbox}
            onSelectWorkspace={async (wsPath) => {
              await onSwitchWorkspace(wsPath)
              setNavPage("workbench")
              setWorkbenchTab("chat")
            }}
            onJumpToSession={onJumpToSession}
            onInspectTask={iceberg.handleInspectTask}
            onApproveItem={iceberg.handleApproveItem}
            onRejectItem={iceberg.handleRejectItem}
            onAnswerEscalation={iceberg.handleAnswerEscalation}
            onResolveDecision={iceberg.handleResolveDecision}
            onResolveConflict={onResolveConflict}
            onSteerItem={iceberg.handleSteerItem}
            onCancelItem={iceberg.handleCancelItem}
            onOpenControlPlane={() => {
              setNavPage("harness")
              void onRefreshHarnessOverview()
            }}
          />
        </div>
      )
    }

    if (navPage === "harness") {
      return (
        <HarnessView
          client={client}
          overview={session.harnessOverview}
          loading={session.harnessLoading}
          activeNodeId={session.activeNodeId}
          workspaceName={workspaceName}
          workspacePath={session.activeWorkspacePath ?? undefined}
          workspaces={session.workspaces}
          providerConfig={session.config}
          activeModel={session.model}
          theme={theme}
          onToggleTheme={onToggleTheme}
          onOpenCommandPalette={onOpenCommandPalette}
          onBackToChat={() => setNavPage("workbench")}
          onOpenModels={() => setNavPage("models")}
          onOpenSettings={() => setNavPage("settings")}
          onSwitchWorkspace={onSwitchWorkspace}
          onRefresh={onRefreshHarnessOverview}
          onSwitchNode={onSwitchNode}
          onSwitchToHarnessChat={(taskPrompt) => {
            setNavPage("workbench")
            setWorkbenchTab("chat")
            if (taskPrompt) onSetComposerText(taskPrompt, "end")
          }}
          onOpenFile={(filePath, opts) => {
            setNavPage("workbench")
            setWorkbenchTab("chat")
            onOpenWorkspaceFile(filePath, opts)
          }}
          onToast={showToast}
        />
      )
    }

    if (navPage === "plugins") {
      return (
        <PluginsView
          plugins={session.plugins}
          marketplace={session.marketplace}
          pluginsDir={session.pluginsDir}
          mcpGateway={session.mcpGateway}
          registrySources={session.registrySources}
          registryCatalog={session.registryCatalog}
          onAddRegistry={async (url, name) => {
            const res = await client.mutatePluginRegistries({ action: "add", url, ...(name ? { name } : {}) })
            set.setRegistrySources(res.sources)
            set.setRegistryCatalog(res.catalog)
            showToast(t("appWave3.pluginSourceAdded", { name: name || url }))
          }}
          onRemoveRegistry={async (id) => {
            const res = await client.mutatePluginRegistries({ action: "remove", id })
            set.setRegistrySources(res.sources)
            set.setRegistryCatalog(res.catalog)
            showToast(t("appWave3.pluginSourceRemoved", { id }))
          }}
          onRefreshRegistries={async (id) => {
            const res = await client.mutatePluginRegistries({ action: "refresh", ...(id ? { id } : {}) })
            set.setRegistrySources(res.sources)
            set.setRegistryCatalog(res.catalog)
            showToast(t("appWave3.pluginCatalogRefreshed"))
          }}
          onToggle={async (id, en) => {
            applyPlugins(await client.togglePlugin(id, en))
            showToast(en ? t("appWave3.pluginEnabled", { id }) : t("appWave3.pluginDisabled", { id }))
          }}
          onInstall={async (src) => {
            applyPlugins(await client.installPlugin(src))
            const refreshedReg = await client.listPluginRegistries().catch(() => null)
            if (refreshedReg) {
              set.setRegistrySources(refreshedReg.sources)
              set.setRegistryCatalog(refreshedReg.catalog)
            }
            showToast(t("appWave3.pluginInstalled", { src }))
          }}
          onUpdate={async (id) => {
            applyPlugins(await client.updatePlugin(id))
            showToast(t("appWave3.pluginUpdated", { id }))
          }}
          onRemove={async (id) => {
            applyPlugins(await client.removePlugin(id))
            showToast(t("appWave3.pluginUninstalled", { id }))
          }}
          onReload={async () => {
            applyPlugins(await client.reloadPlugins())
            const [refreshedMcp, refreshedSkills, refreshedReg] = await Promise.all([
              client.getMcpGateway().catch(() => null),
              client.getSkills().catch(() => null),
              client.listPluginRegistries().catch(() => null),
            ])
            if (refreshedMcp) set.setMcpGateway(refreshedMcp)
            if (refreshedSkills) set.setSkills(refreshedSkills)
            if (refreshedReg) {
              set.setRegistrySources(refreshedReg.sources)
              set.setRegistryCatalog(refreshedReg.catalog)
            }
            showToast(t("appWave3.mcpStatusRefreshed"))
          }}
          onToggleMcp={async (server, en) => {
            set.setMcpGateway(await client.toggleMcpServer(server, en))
            showToast(en ? t("appWave3.mcpEnabled", { server }) : t("appWave3.mcpDisabled", { server }))
          }}
          onResetMcpGateway={async () => {
            set.setMcpGateway(await client.resetMcpGateway())
            showToast(t("appWave3.mcpReconnected"))
          }}
          onChangeMcpMode={async (nextMode) => {
            set.setMcpGateway(await client.setMcpToolMode(nextMode))
            showToast(nextMode === "gateway" ? t("appWave3.mcpGatewayOn") : t("appWave3.mcpGatewayOff"))
          }}
          onSaveMcpServer={async (payload) => {
            set.setMcpGateway(await client.saveMcpServer(payload))
            showToast(payload.json ? t("appWave3.mcpImported") : t("appWave3.mcpSaved", { name: payload.name }))
          }}
          onDeleteMcpServer={async (server) => {
            set.setMcpGateway(await client.deleteMcpServer(server))
            showToast(t("appWave3.mcpDeleted", { server }))
          }}
          onRefreshMcpGateway={async () => {
            const snap = await client.getMcpGateway().catch(() => null)
            if (snap) set.setMcpGateway(snap)
          }}
          onEnterCreatorMode={() => {
            setNavPage("workbench")
            setWorkbenchTab("chat")
            void onModeChange("creator")
          }}
        />
      )
    }

    if (workbenchTab === "trajectory") {
      return <TrajectoryView entries={session.trajectory} />
    }

    if (workbenchTab.startsWith("plugin:") && slotRegistry.getKeyed("conversation.view", workbenchTab.slice(7))) {
      return (
        <div className="min-h-0 flex-1 overflow-y-auto p-6">
          <SlotKeyedView
            entry={slotRegistry.getKeyed("conversation.view", workbenchTab.slice(7))}
            slotId="conversation.view"
            props={sharedSlotProps}
            onDisablePlugin={onDisablePlugin}
          />
        </div>
      )
    }

    return children
  }

  return (
    <Suspense
      fallback={
        <div className="flex flex-1 items-center justify-center text-[12.5px] text-zinc-400">
          {t("common.loading")}
        </div>
      }
    >
      {renderContent()}
    </Suspense>
  )
}

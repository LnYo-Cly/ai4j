import type React from "react"
import { useCallback, useMemo, useRef, useState } from "react"
import type { DesktopDaemonClient } from "@/api/client"
import type { HarnessSubViewContext } from "@/components/control-plane/harnessShared"
import { KnowledgeView } from "@/components/knowledge/KnowledgeView"
import { MemoryView } from "@/components/MemoryView"
import { ModelsView } from "@/components/ModelsView"
import { PluginsView } from "@/components/PluginsView"
import { RagModelsSection } from "@/components/settings/RagModelsSection"
import { SETTINGS_APPEARANCE_ID } from "@/components/settings/SettingsSidebar"
import { SettingsView } from "@/components/SettingsView"
import { StatsView } from "@/components/StatsView"
import type { useKnowledgeState } from "@/hooks/useKnowledgeState"
import { extractRagModelsSettings } from "@/lib/knowledgeUtils"
import type {
  ChatTurn,
  HarnessOverview,
  MarketplaceItem,
  McpGatewaySnapshot,
  ModelDescriptor,
  PluginCatalogItem,
  PluginItem,
  PluginRegistrySource,
  PluginsPayload,
  ProviderConfigSnapshot,
  RemoteNodeConnection,
  SessionListItem,
  SessionSnapshot,
  SessionStats,
  SettingsSnapshot,
  WebConfigSnapshot,
} from "@/types"
import type { NextGenRightDockBridge } from "@/types/nextGenPreview"
import { NextGenInfraModals, type RuntimePrefill } from "./NextGenInfraModals"
import {
  NextGenPreviewShell,
  type NextGenSettingsRenderArgs,
  type NextGenShellNavActions,
} from "./NextGenPreviewShell"

export interface NextGenPreviewHostBridge {
  client: DesktopDaemonClient
  connected: boolean
  isMac: boolean
  settings: SettingsSnapshot | null
  webConfig: WebConfigSnapshot | null
  config: ProviderConfigSnapshot | null
  model: string
  protocol: string
  reasoningEffort: string | null
  modelCatalog: ModelDescriptor[]
  stats: SessionStats
  effectiveContextLimit: number
  compacting: boolean
  sessions: SessionListItem[]
  activeSessionId: string | null
  turns: ChatTurn[]
  workspaceName: string
  activeWorkspacePath: string | null
  workspaces: SessionSnapshot[]
  harnessOverview: HarnessOverview | null
  activeNodeId: string
  knowledge: ReturnType<typeof useKnowledgeState>
  plugins: PluginItem[]
  marketplace: MarketplaceItem[]
  pluginsDir: string
  mcpGateway: McpGatewaySnapshot | null
  registrySources: PluginRegistrySource[]
  registryCatalog: PluginCatalogItem[]
  desktopNotificationsEnabled: boolean
  teamCollaborationEnabled: boolean
  onToggleDesktopNotifications: (next: boolean) => void
  onToggleTeamCollaboration: (next: boolean) => void
  onUpdateSettingsSection: (namespace: string, patch: Record<string, unknown>) => Promise<void>
  onToast: (message: string) => void
  onOpenCommandPalette: () => void
  onRefreshHarness: () => Promise<void> | void
  onSwitchWorkspace: (workspacePath: string) => Promise<void> | void
  onResumeSession: (sessionId: string) => Promise<void> | void
  onNewSession: () => Promise<void> | void
  onSend: (text: string) => Promise<void> | void
  onSwitchNode: (node: RemoteNodeConnection) => Promise<void> | void
  onRefreshSettings: () => Promise<void>
  onFetchModels: (inp: {
    provider?: string
    apiKey?: string
    baseUrl: string
  }) => Promise<{ models: string[]; items?: ModelDescriptor[] }>
  onSelectModel: (inp: {
    provider: string
    protocol: string
    model: string
    apiKey?: string
    baseUrl?: string
    reasoningEffort?: string
  }) => Promise<void>
  onApplyPlugins: (res: PluginsPayload) => void
  onSetRegistryState: (sources: PluginRegistrySource[], catalog: PluginCatalogItem[]) => void
  onRefreshMcpGateway: () => Promise<void>
  onCompact: () => Promise<void> | void
  onRefreshModelMeta: () => Promise<void> | void
  onZoomImage: (img: { src: string; name: string; path?: string; downloadUrl?: string }) => void
  onOpenCreateWorkspace: () => void
  chatCanvasElement?: React.ReactNode
  rightDock?: NextGenRightDockBridge
}

export function NextGenPreviewHost({ bridge }: { bridge: NextGenPreviewHostBridge }) {
  const [busyAction, setBusyAction] = useState<string | null>(null)
  const [infraModal, setInfraModal] = useState<"runtime" | "node" | null>(null)
  const [runtimePrefill, setRuntimePrefill] = useState<RuntimePrefill | null>(null)
  const navActionsRef = useRef<NextGenShellNavActions | null>(null)
  const ragModelsSettings = useMemo(
    () => extractRagModelsSettings(bridge.settings?.values),
    [bridge.settings?.values],
  )

  const handleRegisterNavActions = useCallback((actions: NextGenShellNavActions | null) => {
    navActionsRef.current = actions
  }, [])

  const runAction = async (key: string, fn: () => Promise<void>, successMsg?: string) => {
    setBusyAction(key)
    try {
      await fn()
      await bridge.onRefreshHarness()
      if (successMsg) bridge.onToast(successMsg)
    } catch (err) {
      bridge.onToast(err instanceof Error ? err.message : String(err))
    } finally {
      setBusyAction(null)
    }
  }

  const harnessCtx = useMemo<HarnessSubViewContext>(
    () => ({
      client: bridge.client,
      overview: bridge.harnessOverview,
      activeNodeId: bridge.activeNodeId,
      workspaceName: bridge.workspaceName,
      providerConfig: bridge.config,
      activeModel: bridge.model,
      busyAction,
      runAction,
      onNavigate: (nav) => navActionsRef.current?.onNavigateHarness(nav),
      onSwitchToHarnessChat: (prompt) => {
        if (prompt) void bridge.onSend(prompt)
      },
      onOpenModels: () => navActionsRef.current?.onOpenModels(),
      onOpenFile: (path, opts) => navActionsRef.current?.onOpenFileInDrawer(path, opts),
      onSwitchNode: bridge.onSwitchNode,
      onOpenRuntimeModal: (prefill) => {
        setRuntimePrefill(prefill ?? null)
        setInfraModal("runtime")
      },
      onOpenNodeModal: () => setInfraModal("node"),
      onToast: bridge.onToast,
    }),
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [bridge, busyAction],
  )

  const knowledgeElement = (
    <KnowledgeView
      kbClient={bridge.knowledge.kbClient}
      kbV2Client={bridge.knowledge.kbV2Client}
      kbV3Client={bridge.knowledge.kbV3Client}
      activeSessionId={bridge.activeSessionId}
      datasets={bridge.knowledge.datasets}
      mountedDatasetIds={bridge.knowledge.sessionMount.mountedDatasetIds}
      isLocalTarget={bridge.client.getTarget().isLocal}
      onRefreshDatasets={bridge.knowledge.refreshDatasets}
      onRefreshSettings={bridge.onRefreshSettings}
      onToggleMountDataset={bridge.knowledge.toggleDatasetMount}
      onAskInChat={(dsId, question) => {
        if (dsId) void bridge.knowledge.ensureDatasetMounted(dsId)
        void bridge.onSend(question)
      }}
      onOpenCommandPalette={bridge.onOpenCommandPalette}
      isMac={bridge.isMac}
      onToast={bridge.onToast}
      onZoomImage={bridge.onZoomImage}
    />
  )

  const memoryElement = (
    <MemoryView
      client={bridge.client}
      connected={bridge.connected}
      workspaceName={bridge.workspaceName}
      activeSessionId={bridge.activeSessionId}
      onToast={bridge.onToast}
    />
  )

  const pluginsElement = (
    <PluginsView
      plugins={bridge.plugins}
      marketplace={bridge.marketplace}
      pluginsDir={bridge.pluginsDir}
      mcpGateway={bridge.mcpGateway}
      registrySources={bridge.registrySources}
      registryCatalog={bridge.registryCatalog}
      onAddRegistry={async (url, name) => {
        const res = await bridge.client.mutatePluginRegistries({
          action: "add",
          url,
          ...(name ? { name } : {}),
        })
        bridge.onSetRegistryState(res.sources, res.catalog)
      }}
      onRemoveRegistry={async (id) => {
        const res = await bridge.client.mutatePluginRegistries({ action: "remove", id })
        bridge.onSetRegistryState(res.sources, res.catalog)
      }}
      onRefreshRegistries={async (id) => {
        const res = await bridge.client.mutatePluginRegistries({
          action: "refresh",
          ...(id ? { id } : {}),
        })
        bridge.onSetRegistryState(res.sources, res.catalog)
      }}
      onToggle={async (id, en) => bridge.onApplyPlugins(await bridge.client.togglePlugin(id, en))}
      onInstall={async (source) => bridge.onApplyPlugins(await bridge.client.installPlugin(source))}
      onUpdate={async (id) => bridge.onApplyPlugins(await bridge.client.updatePlugin(id))}
      onRemove={async (id) => bridge.onApplyPlugins(await bridge.client.removePlugin(id))}
      onReload={async () => bridge.onApplyPlugins(await bridge.client.reloadPlugins())}
      onRefreshMcpGateway={bridge.onRefreshMcpGateway}
      onEnterCreatorMode={() => bridge.onToast("可在对话中直接描述插件/Skill 需求")}
    />
  )

  const renderSettingsElement = (args: NextGenSettingsRenderArgs) => (
    <SettingsView
      client={bridge.client}
      connected={bridge.connected}
      settings={bridge.settings}
      webConfig={bridge.webConfig}
      desktopNotificationsEnabled={bridge.desktopNotificationsEnabled}
      onToggleDesktopNotifications={bridge.onToggleDesktopNotifications}
      teamCollaborationEnabled={bridge.teamCollaborationEnabled}
      onToggleTeamCollaboration={bridge.onToggleTeamCollaboration}
      onUpdateSection={bridge.onUpdateSettingsSection}
      initialSection={args.requestedSection ?? SETTINGS_APPEARANCE_ID}
      sectionRequestToken={args.requestToken}
      extraNavGroups={args.extraNavGroups}
      renderExtraSection={args.renderExtraSection}
      modelsPanel={
        <ModelsView
          config={bridge.config}
          activeModel={bridge.model}
          activeProtocol={bridge.protocol}
          activeEffort={bridge.reasoningEffort}
          onFetchModels={bridge.onFetchModels}
          onSelectModel={bridge.onSelectModel}
          ragModelsSection={
            <RagModelsSection
              value={ragModelsSettings}
              kbV3Client={bridge.knowledge.kbV3Client}
              onRefreshDatasets={bridge.knowledge.refreshDatasets}
              onRefreshSettings={bridge.onRefreshSettings}
              onToast={bridge.onToast}
              onSave={async (next) => {
                await bridge.onUpdateSettingsSection(
                  "ragModels",
                  next as unknown as Record<string, unknown>,
                )
                await bridge.knowledge.refreshDatasets()
              }}
            />
          }
        />
      }
      usagePanel={
        <StatsView
          stats={bridge.stats}
          model={bridge.model}
          sessions={bridge.sessions}
          activeSessionId={bridge.activeSessionId}
          workspaceName={bridge.workspaceName}
          contextLimit={bridge.effectiveContextLimit}
          compacting={bridge.compacting}
          fetchHeatmap={(days) => bridge.client.getStatsHeatmap(days)}
          onCompact={() => void bridge.onCompact()}
          onResumeSession={(sid) => void bridge.onResumeSession(sid)}
          onRefreshModelMeta={() => void bridge.onRefreshModelMeta()}
        />
      }
      onToast={bridge.onToast}
    />
  )

  return (
    <>
      <NextGenPreviewShell
        isMac={bridge.isMac}
        workspaceName={bridge.workspaceName}
        activeWorkspacePath={bridge.activeWorkspacePath}
        workspaces={bridge.workspaces}
        sessions={bridge.sessions}
        activeSessionId={bridge.activeSessionId}
        liveTurns={bridge.turns}
        harnessOverview={bridge.harnessOverview}
        harnessCtx={harnessCtx}
        daemonClient={bridge.client}
        rightDock={bridge.rightDock}
        mcpServerCount={bridge.mcpGateway?.servers?.length ?? 0}
        knowledgeElement={knowledgeElement}
        memoryElement={memoryElement}
        pluginsElement={pluginsElement}
        renderSettingsElement={renderSettingsElement}
        liveChatCanvas={bridge.chatCanvasElement}
        onRegisterNavActions={handleRegisterNavActions}
        onOpenCommandPalette={bridge.onOpenCommandPalette}
        onRefreshHarness={bridge.onRefreshHarness}
        onSwitchWorkspace={bridge.onSwitchWorkspace}
        onResumeSession={bridge.onResumeSession}
        onNewSession={bridge.onNewSession}
        onSendLiveMessage={bridge.onSend}
        onOpenCreateWorkspace={bridge.onOpenCreateWorkspace}
        onToast={bridge.onToast}
      />
      <NextGenInfraModals
        modal={infraModal}
        prefill={runtimePrefill}
        client={bridge.client}
        overview={bridge.harnessOverview}
        busyAction={busyAction}
        runAction={runAction}
        onClose={() => setInfraModal(null)}
      />
    </>
  )
}

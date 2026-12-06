import type React from "react"
import { ModeDropdownButton, PermissionDropdownButton } from "@/components/ai/ComposerParts"
import { TelemetryPopovers } from "@/components/ai/TelemetryPopovers"
import { WorkspacePickerPopover } from "@/components/workbench/WorkspacePickerPopover"
import { isNoProjectWorkspace } from "@/lib/sessionTitle"
import { SlotListView, type SlotRenderProps, type UiSlotRegistry } from "@/slots/UiSlotRegistry"
import type {
  AgentMode,
  ApprovalMode,
  McpGatewaySnapshot,
  ModelDescriptor,
  PluginItem,
  SessionSnapshot,
  SessionStats,
  SettingsSnapshot,
} from "@/types"

interface ComposerMetadataBarProps {
  workspaceName: string
  activeWorkspacePath: string | null
  workspaces: SessionSnapshot[]
  switchingWorkspacePath: string | null
  branchSlot?: React.ReactNode
  approvalMode: ApprovalMode
  mode: AgentMode
  modeSwitching: boolean
  showTelemetryFooter: boolean
  stats: SessionStats
  contextLimit: number
  busy: boolean
  busyElapsedSec: number
  activeModelMeta: ModelDescriptor | null
  mcpGateway: McpGatewaySnapshot | null
  plugins: PluginItem[]
  settings: SettingsSnapshot | null
  autoCompactEnabled?: boolean
  autoCompactThresholdPercent?: number
  refreshingModelMeta?: boolean
  compacting: boolean
  slotRevision: number
  slotRegistry: UiSlotRegistry
  sharedSlotProps: SlotRenderProps
  onSwitchWorkspace: (workspacePath: string) => void
  onSelectNoProject: () => void
  onOpenCreateWorkspace: () => void
  onSelectApprovalMode: (mode: ApprovalMode) => void
  onSelectMode: (mode: AgentMode) => void
  onRefreshModelMeta: () => void
  onUpdateAutoCompact: (enabled: boolean, thresholdPercent: number) => void
  onCompact: (focus?: string) => void
  onDisablePlugin: (pluginId: string) => void
}

export function ComposerMetadataBar({
  workspaceName,
  activeWorkspacePath,
  workspaces,
  switchingWorkspacePath,
  branchSlot,
  approvalMode,
  mode,
  modeSwitching,
  showTelemetryFooter,
  stats,
  contextLimit,
  busy,
  busyElapsedSec,
  activeModelMeta,
  mcpGateway,
  plugins,
  settings,
  autoCompactEnabled,
  autoCompactThresholdPercent,
  refreshingModelMeta,
  compacting,
  slotRevision,
  slotRegistry,
  sharedSlotProps,
  onSwitchWorkspace,
  onSelectNoProject,
  onOpenCreateWorkspace,
  onSelectApprovalMode,
  onSelectMode,
  onRefreshModelMeta,
  onUpdateAutoCompact,
  onCompact,
  onDisablePlugin,
}: ComposerMetadataBarProps) {
  const isNoProject = isNoProjectWorkspace(activeWorkspacePath)
  return (
    <div
      data-slot-rev={slotRevision}
      className="flex flex-wrap items-center justify-between gap-2 px-1 text-[11.5px] text-[var(--ai4j-text-muted)] select-none"
    >
      <div className="flex min-w-0 flex-wrap items-center gap-1">
        <WorkspacePickerPopover
          workspaceName={workspaceName}
          activeWorkspacePath={activeWorkspacePath}
          workspaces={workspaces}
          switchingWorkspacePath={switchingWorkspacePath}
          compact
          side="top"
          align="start"
          onSwitchWorkspace={onSwitchWorkspace}
          onSelectNoProject={onSelectNoProject}
          onOpenCreateWorkspace={onOpenCreateWorkspace}
        />
        {!isNoProject && branchSlot}
        <PermissionDropdownButton
          approvalMode={approvalMode}
          onSelectApprovalMode={onSelectApprovalMode}
        />
        <ModeDropdownButton
          mode={mode}
          switching={modeSwitching}
          side="top"
          onSelectMode={onSelectMode}
        />
        <SlotListView
          registry={slotRegistry}
          slotId="composer.dock"
          props={sharedSlotProps}
          compact
          onDisablePlugin={onDisablePlugin}
        />
      </div>

      {showTelemetryFooter && (
        <div className="flex shrink-0 items-center">
          <TelemetryPopovers
            compactContextOnly
            stats={stats}
            contextTokens={stats.contextTokens}
            contextLimit={contextLimit}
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
            onRefreshModelMeta={onRefreshModelMeta}
            onUpdateAutoCompact={onUpdateAutoCompact}
            onCompact={onCompact}
          />
        </div>
      )}
    </div>
  )
}

import type React from "react"
import { ModeDropdownButton, PermissionDropdownButton } from "@/components/ai/ComposerParts"
import { TelemetryPopovers, type TelemetryPopoversProps } from "@/components/ai/TelemetryPopovers"
import { WorkspacePickerPopover, type WorkspacePickerPopoverProps } from "@/components/workbench/WorkspacePickerPopover"
import { isNoProjectWorkspace } from "@/lib/sessionTitle"
import { SlotListView, type SlotRenderProps, type UiSlotRegistry } from "@/slots/UiSlotRegistry"
import type { AgentMode, ApprovalMode } from "@/types"

interface ComposerMetadataBarProps
  extends Pick<WorkspacePickerPopoverProps, "workspaceName" | "activeWorkspacePath" | "workspaces" | "onSwitchWorkspace" | "onSelectNoProject" | "onOpenCreateWorkspace">,
    Omit<TelemetryPopoversProps, "contextTokens" | "compactContextOnly"> {
  switchingWorkspacePath: string | null
  branchSlot?: React.ReactNode
  approvalMode: ApprovalMode
  mode: AgentMode
  modeSwitching: boolean
  showTelemetryFooter: boolean
  slotRevision: number
  slotRegistry: UiSlotRegistry
  sharedSlotProps: SlotRenderProps
  onSelectApprovalMode: (mode: ApprovalMode) => void
  onSelectMode: (mode: AgentMode) => void
  onDisablePlugin: (pluginId: string) => void
}

export function ComposerMetadataBar({
  workspaceName, activeWorkspacePath, workspaces, switchingWorkspacePath, branchSlot, approvalMode, mode, modeSwitching,
  showTelemetryFooter, slotRevision, slotRegistry, sharedSlotProps, onSwitchWorkspace, onSelectNoProject, onOpenCreateWorkspace,
  onSelectApprovalMode, onSelectMode, onDisablePlugin, ...telemetry
}: ComposerMetadataBarProps) {
  return (
    <div data-slot-rev={slotRevision} className="flex flex-wrap items-center justify-between gap-2 px-1 text-[11.5px] text-[var(--ai4j-text-muted)] select-none">
      <div className="flex min-w-0 flex-wrap items-center gap-1">
        <WorkspacePickerPopover workspaceName={workspaceName} activeWorkspacePath={activeWorkspacePath} workspaces={workspaces} switchingWorkspacePath={switchingWorkspacePath} compact side="top" align="start" onSwitchWorkspace={onSwitchWorkspace} onSelectNoProject={onSelectNoProject} onOpenCreateWorkspace={onOpenCreateWorkspace} />
        {!isNoProjectWorkspace(activeWorkspacePath) && branchSlot}
        <PermissionDropdownButton approvalMode={approvalMode} onSelectApprovalMode={onSelectApprovalMode} />
        <ModeDropdownButton mode={mode} switching={modeSwitching} side="top" onSelectMode={onSelectMode} />
        <SlotListView registry={slotRegistry} slotId="composer.dock" props={sharedSlotProps} compact onDisablePlugin={onDisablePlugin} />
      </div>
      {showTelemetryFooter && (
        <div className="flex shrink-0 items-center">
          <TelemetryPopovers {...telemetry} compactContextOnly contextTokens={telemetry.stats.contextTokens} />
        </div>
      )}
    </div>
  )
}

import {
  AlertTriangle,
  ArrowLeft,
  BookOpen,
  Download,
  FileDiff,
  GitCommitHorizontal,
  Menu,
  MoreHorizontal,
  PanelRight,
  Puzzle,
  RefreshCw,
  Search,
  Smartphone,
  Terminal,
  Undo2,
  Users,
} from "lucide-react"
import type React from "react"
import { useState } from "react"
import { useTranslation } from "react-i18next"
import {
  handleTitlebarMouseDown,
  hasOverlayWindowControls,
  isMacTauriDesktop,
} from "@/components/WindowControls"
import { Button } from "@/components/ui/button"
import { Kbd } from "@/components/ui/kbd"
import { Popover, PopoverContent, PopoverTrigger } from "@/components/ui/popover"
import { Tip } from "@/components/ui/tooltip"
import { UpdateCapsule } from "@/components/workbench/UpdateCapsule"
import { isNoProjectWorkspace } from "@/lib/sessionTitle"
import { cn } from "@/lib/utils"
import type { KeyedSlotEntry } from "@/slots/UiSlotRegistry"
import type {
  ActiveGoal,
  AgentsSnapshot,
  DeliverableItem,
  JobsSnapshot,
  NavPage,
  RightDockTab,
  WorkbenchTab,
} from "@/types"

interface WorkbenchHeaderProps {
  navPage: NavPage
  workbenchTab: WorkbenchTab
  showWorkbenchTabs: boolean
  isEmptyLanding: boolean
  isMobileViewport: boolean
  isMac: boolean
  workspaceName: string
  activeWorkspacePath?: string | null
  sessionTitle?: string | null
  hasPairedDeviceToken: boolean
  modeInfo: { label: string; desc: string; icon: React.ReactNode }
  agentsSnapshot: AgentsSnapshot | null
  jobs: JobsSnapshot
  files: Array<{ path: string; added: number; removed: number }>
  deliverables: DeliverableItem[]
  activeGoal: ActiveGoal | null
  enabledPluginCount: number
  turnsCount: number
  trajectoryCount: number
  pluginConversationViews: KeyedSlotEntry[]
  rightDockOpen: boolean
  rightDockOverlay?: boolean
  rightDockTab: RightDockTab
  filesDrawerOpen?: boolean
  overviewPopoverOpen?: boolean
  daemonReconnect: { attempt: number; delayMs: number; reason?: string } | null
  connectError: string | null
  ambientRunningCount?: number
  ambientPendingCount?: number
  poolAlertCount?: number
  poolAlertLabel?: string

  onOpenMobileDrawer: () => void
  onSelectNavPage: (page: NavPage) => void
  onSelectWorkbenchTab: (tab: WorkbenchTab) => void
  onOpenRightDockTab: (tab: RightDockTab) => void
  onOpenAmbientDrawer?: () => void
  onOpenComputePool?: () => void
  onToggleRightDock: () => void
  onToggleFilesDrawer?: () => void
  onCloseFilesDrawer?: () => void
  onSetOverviewPopoverOpen?: (open: boolean) => void
  onReconnectDaemon: () => void
  onExportMarkdown: () => void
  onOpenDistillKnowledge?: () => void
  onOpenCommandPalette: () => void
  onUndo: () => void
  onSelectDeliverable?: (d: DeliverableItem) => void
  onFocusGoal?: () => void
}

export function WorkbenchHeader({
  navPage,
  workbenchTab,
  isEmptyLanding,
  isMobileViewport,
  isMac,
  workspaceName,
  activeWorkspacePath = null,
  sessionTitle = null,
  hasPairedDeviceToken,
  agentsSnapshot,
  jobs,
  files,
  turnsCount,
  trajectoryCount,
  pluginConversationViews,
  rightDockOpen,
  rightDockOverlay = false,
  rightDockTab,
  daemonReconnect,
  connectError,
  ambientRunningCount,
  ambientPendingCount = 0,
  poolAlertCount = 0,
  poolAlertLabel,
  onOpenMobileDrawer,
  onSelectNavPage,
  onSelectWorkbenchTab,
  onOpenRightDockTab,
  onOpenAmbientDrawer,
  onOpenComputePool,
  onToggleRightDock,
  onReconnectDaemon,
  onExportMarkdown,
  onOpenDistillKnowledge,
  onOpenCommandPalette,
  onUndo,
}: WorkbenchHeaderProps) {
  const { t } = useTranslation()
  const [actionsMenuOpen, setActionsMenuOpen] = useState(false)

  // Single-track views own their own left rail + top drag region
  if (navPage === "harness" || navPage === "inbox" || navPage === "settings" || navPage === "models" || navPage === "knowledge") {
    return null
  }

  const isNoProject = isNoProjectWorkspace(activeWorkspacePath)
  const needsWindowControlsInset =
    hasOverlayWindowControls() && (!rightDockOpen || navPage !== "workbench" || rightDockOverlay)
  const needsMacHeaderInset = isMacTauriDesktop() && isMobileViewport

  const activeAgentsCount =
    (agentsSnapshot?.subagentRunning ?? 0) +
    (agentsSnapshot?.teamRunning ?? 0) +
    (agentsSnapshot?.workerRunning ?? 0)
  const effectiveAmbientRunning = ambientRunningCount ?? activeAgentsCount
  const showAmbientPulse = effectiveAmbientRunning > 0 || ambientPendingCount > 0
  const runningJobsCount = jobs.runningCount ?? 0
  const totalAdded = files.reduce((sum, f) => sum + (f.added || 0), 0)
  const totalRemoved = files.reduce((sum, f) => sum + (f.removed || 0), 0)

  const isSubWorkbenchView =
    navPage === "workbench" &&
    workbenchTab !== "chat" &&
    workbenchTab !== "ledger" &&
    !isEmptyLanding

  const headingText =
    navPage === "memory"
      ? t("memory.title")
      : navPage === "plugins"
        ? t("plugins.title")
        : navPage === "knowledge"
          ? t("knowledge.pageTitle")
          : isEmptyLanding
            ? "AI4J Studio"
            : (sessionTitle && sessionTitle.trim()) ||
              (isNoProject ? t("workspacePicker.generalChatTitle") : workspaceName)

  return (
    <header
      data-window-chrome="true"
      data-macos-header-inset={needsMacHeaderInset ? "true" : undefined}
      data-window-controls-inset={needsWindowControlsInset ? "true" : undefined}
      data-tauri-drag-region
      onMouseDown={handleTitlebarMouseDown}
      className={cn(
        "flex h-12 shrink-0 select-none items-center justify-between gap-2 bg-[var(--ai4j-surface-0)] px-3 sm:px-5",
        needsMacHeaderInset && "pl-[80px] sm:pl-[80px]",
        needsWindowControlsInset && "pr-[144px] sm:pr-[148px]",
      )}
    >
      {/* Left: Navigation context + non-zero live activity pills */}
      <div className="flex min-w-0 flex-1 items-center gap-2 overflow-hidden sm:gap-2.5">
        {isMobileViewport && (
          <button
            type="button"
            onClick={onOpenMobileDrawer}
            aria-label={t("mobile.openMenu")}
            className="inline-flex h-8 w-8 shrink-0 items-center justify-center rounded-lg text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] active:scale-95 cursor-pointer"
          >
            <Menu className="h-4.5 w-4.5" />
          </button>
        )}

        {isSubWorkbenchView ? (
          <div className="flex min-w-0 items-center gap-2">
            <button
              type="button"
              onClick={() => onSelectWorkbenchTab("chat")}
              className="inline-flex shrink-0 items-center gap-1 rounded-lg px-2 py-1 text-[12px] font-medium text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
            >
              <ArrowLeft className="h-3.5 w-3.5" />
              <span>{t("header.backToChat")}</span>
            </button>
            <span className="text-[var(--ai4j-border-strong)]">/</span>
            <h1 className="truncate text-[13.5px] font-semibold tracking-tight text-[var(--ai4j-text-primary)]">
              {workbenchTab === "trajectory"
                ? `${t("header.trajectoryTitle")}${trajectoryCount > 0 ? ` (${trajectoryCount})` : ""}`
                : workbenchTab === "stats"
                  ? t("settingsNav.usageAndCost")
                  : pluginConversationViews.find((v) => `plugin:${v.key}` === workbenchTab)?.title ??
                    headingText}
            </h1>
          </div>
        ) : (
          (navPage !== "workbench" || !isEmptyLanding || isMobileViewport) && (
            <h1 className="min-w-0 shrink truncate text-[14px] font-semibold tracking-tight text-[var(--ai4j-text-primary)]">
              {headingText}
            </h1>
          )
        )}

        {hasPairedDeviceToken && (
          <span className="hidden shrink-0 items-center gap-1 rounded-full border border-emerald-500/30 bg-emerald-500/10 px-2 py-0.5 text-[10.5px] font-medium text-emerald-600 sm:inline-flex dark:text-emerald-300">
            <Smartphone className="h-3 w-3" />
            <span>{t("mobile.pairedBadge")}</span>
          </span>
        )}

        {/* Binary Iceberg Switch: Chat | Ledger (对话 ｜ 台账) */}
        {navPage === "workbench" && !isNoProject && !isSubWorkbenchView && (
          <div
            role="tablist"
            aria-label={t("iceberg.tabChat")}
            className="inline-flex h-7 shrink-0 items-center rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-0.5 text-[11.5px]"
          >
            <button
              type="button"
              role="tab"
              aria-selected={workbenchTab !== "ledger"}
              data-testid="workbench-tab-chat"
              onClick={() => onSelectWorkbenchTab("chat")}
              className={cn(
                "rounded-md px-2.5 py-0.5 font-medium transition-colors cursor-pointer",
                workbenchTab !== "ledger"
                  ? "bg-[var(--ai4j-surface-0)] text-[var(--ai4j-text-primary)] shadow-xs"
                  : "text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)]",
              )}
            >
              {t("iceberg.tabChat")}
            </button>
            <button
              type="button"
              role="tab"
              aria-selected={workbenchTab === "ledger"}
              data-testid="workbench-tab-ledger"
              onClick={() => onSelectWorkbenchTab("ledger")}
              className={cn(
                "rounded-md px-2.5 py-0.5 font-medium transition-colors cursor-pointer",
                workbenchTab === "ledger"
                  ? "bg-[var(--ai4j-surface-0)] text-[var(--ai4j-text-primary)] shadow-xs"
                  : "text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)]",
              )}
            >
              {t("iceberg.tabLedger")}
            </button>
          </div>
        )}

        {/* Idle-invisible Ambient Pulse Capsule (only surfaces when workers run or items await ruling) */}
        {navPage === "workbench" && !isNoProject && showAmbientPulse && !isMobileViewport && (
          <button
            type="button"
            data-testid="workbench-ambient-pulse"
            onClick={() => (onOpenAmbientDrawer ? onOpenAmbientDrawer() : onOpenRightDockTab("harness"))}
            title={t("iceberg.ambientTooltip")}
            className={cn(
              "inline-flex h-7 shrink-0 items-center gap-1.5 rounded-full border px-2.5 text-[11.5px] font-medium transition-colors cursor-pointer",
              ambientPendingCount > 0
                ? "border-amber-500/35 bg-amber-500/10 text-amber-700 hover:bg-amber-500/15 dark:text-amber-300"
                : "border-emerald-500/35 bg-emerald-500/10 text-emerald-700 hover:bg-emerald-500/15 dark:text-emerald-300",
            )}
          >
            <span
              className={cn(
                "h-1.5 w-1.5 rounded-full",
                effectiveAmbientRunning > 0 ? "animate-pulse bg-emerald-500" : "bg-amber-500",
              )}
            />
            {effectiveAmbientRunning > 0 && (
              <span className="tabular-nums">{t("iceberg.ambientRunning", { count: effectiveAmbientRunning })}</span>
            )}
            {effectiveAmbientRunning > 0 && ambientPendingCount > 0 && <span className="opacity-50">·</span>}
            {ambientPendingCount > 0 && (
              <span className="tabular-nums">{t("iceberg.ambientPending", { count: ambientPendingCount })}</span>
            )}
          </button>
        )}

        {/* High-signal rose pulse ONLY when an entire compute pool is exhausted (zero chrome when healthy) */}
        {navPage === "workbench" && poolAlertCount > 0 && !isMobileViewport && (
          <button
            type="button"
            data-testid="workbench-pool-alert"
            onClick={onOpenComputePool}
            title={poolAlertLabel || t("computePool.headerPoolExhaustedTooltip")}
            className="inline-flex h-7 shrink-0 items-center gap-1.5 rounded-full border border-rose-500/40 bg-rose-500/12 px-2.5 text-[11.5px] font-medium text-rose-600 transition-colors hover:bg-rose-500/20 dark:text-rose-300 cursor-pointer"
          >
            <span className="h-1.5 w-1.5 animate-pulse rounded-full bg-rose-500" />
            <AlertTriangle className="h-3 w-3 shrink-0" />
            <span className="tabular-nums">
              {poolAlertLabel || t("computePool.headerPoolExhausted", { count: poolAlertCount })}
            </span>
          </button>
        )}

        {/* Zero-value suppression: only surface live running jobs when > 0 */}
        {navPage === "workbench" && !isEmptyLanding && !isMobileViewport && (
          <div className="flex shrink-0 items-center gap-1.5 text-[11.5px]">
            {activeAgentsCount > 0 && !showAmbientPulse && (
              <button
                type="button"
                onClick={() => onOpenRightDockTab("agents")}
                title={t("chat.agentsTip")}
                className={cn(
                  "inline-flex shrink-0 items-center gap-1 rounded-full px-2 py-0.5 font-medium transition-colors cursor-pointer",
                  rightDockOpen && rightDockTab === "agents"
                    ? "bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]"
                    : "bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-soft)]",
                )}
              >
                <Users className="h-3 w-3 text-[var(--ai4j-accent)]" />
                <span className="tabular-nums">{t("header.agentsRunning", { count: activeAgentsCount })}</span>
              </button>
            )}
            {runningJobsCount > 0 && (
              <button
                type="button"
                onClick={() => onOpenRightDockTab("jobs")}
                title={t("chat.jobsTip")}
                className={cn(
                  "inline-flex shrink-0 items-center gap-1 rounded-full px-2 py-0.5 font-medium transition-colors cursor-pointer",
                  rightDockOpen && rightDockTab === "jobs"
                    ? "bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]"
                    : "bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-soft)]",
                )}
              >
                <Terminal className="h-3 w-3 text-[var(--ai4j-accent)]" />
                <span className="tabular-nums">{t("header.jobsRunning", { count: runningJobsCount })}</span>
              </button>
            )}
          </div>
        )}
      </div>

      {/* Right: Lean <= 5 focus controls */}
      <div className="flex shrink-0 items-center gap-1">
        {daemonReconnect && (
          <div
            title={daemonReconnect.reason || connectError || t("header.reconnecting", { attempt: daemonReconnect.attempt, sec: (daemonReconnect.delayMs / 1000).toFixed(1) })}
            className="flex items-center gap-1.5 rounded-full border border-amber-500/35 bg-amber-500/10 px-2.5 py-1 text-[11px] font-medium text-amber-700 dark:text-amber-300"
          >
            <RefreshCw className="h-3 w-3 animate-spin" />
            <span className="tabular-nums">
              {t("header.reconnecting", {
                attempt: daemonReconnect.attempt,
                sec: (daemonReconnect.delayMs / 1000).toFixed(1),
              })}
            </span>
            <button
              type="button"
              onClick={onReconnectDaemon}
              className="ml-0.5 rounded px-1 py-0.5 text-[10.5px] font-semibold underline-offset-2 hover:underline cursor-pointer"
            >
              {t("header.reconnectNow")}
            </button>
          </div>
        )}

        {/* Direct +N -M Changes Pill (only when changes exist) */}
        {navPage === "workbench" && !isNoProject && files.length > 0 && !isMobileViewport && (
          <button
            type="button"
            title={t("header.changesBadgeTip")}
            onClick={() => onOpenRightDockTab("overview")}
            className={cn(
              "inline-flex h-7 items-center gap-1.5 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2 font-mono text-[11.5px] tabular-nums transition-colors hover:border-[var(--ai4j-border-strong)] hover:bg-[var(--ai4j-surface-2)] cursor-pointer",
              rightDockOpen && rightDockTab === "overview" && "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)]",
            )}
          >
            <FileDiff className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" />
            <span className="text-emerald-600 dark:text-emerald-400">+{totalAdded}</span>
            <span className="text-rose-500 dark:text-rose-400">-{totalRemoved}</span>
          </button>
        )}

        {/* Compact Distill Knowledge Icon (only when turns exist) */}
        {navPage === "workbench" && turnsCount > 0 && onOpenDistillKnowledge && (
          <button
            type="button"
            data-testid="workbench-distill-kb-btn"
            onClick={onOpenDistillKnowledge}
            title={t("knowledgeV2.actions.distillCardsTip")}
            aria-label={t("knowledgeV2.actions.distillCards")}
            className="flex h-7 w-7 items-center justify-center rounded-lg text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
          >
            <BookOpen className="h-3.5 w-3.5" />
          </button>
        )}

        {/* Command Palette Trigger */}
        {!isMobileViewport && (
          <button
            type="button"
            onClick={onOpenCommandPalette}
            title={t("header.commandPaletteTip", { shortcut: isMac ? "⌘K" : "Ctrl+K" })}
            aria-label={t("header.commandPaletteTip", { shortcut: isMac ? "⌘K" : "Ctrl+K" })}
            className="inline-flex h-7 items-center gap-1.5 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2 text-[11.5px] text-[var(--ai4j-text-muted)] transition-colors hover:border-[var(--ai4j-border-strong)] hover:bg-[var(--ai4j-surface-2)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
          >
            <Search className="h-3 w-3" />
            <Kbd size="xs">{isMac ? "⌘K" : "Ctrl K"}</Kbd>
          </button>
        )}

        {/* Clean Session Overflow Popover (`...`) replacing redundant header buttons + OverviewPopover */}
        {navPage === "workbench" && turnsCount > 0 && (
          <Popover open={actionsMenuOpen} onOpenChange={setActionsMenuOpen}>
            <PopoverTrigger asChild>
              <button
                type="button"
                aria-label={t("header.sessionActions")}
                title={t("header.sessionActions")}
                className={cn(
                  "flex h-7 w-7 items-center justify-center rounded-lg transition-colors cursor-pointer",
                  actionsMenuOpen
                    ? "bg-[var(--ai4j-alpha-soft)] text-[var(--ai4j-text-primary)]"
                    : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
                )}
              >
                <MoreHorizontal className="h-4 w-4" />
              </button>
            </PopoverTrigger>
            <PopoverContent
              align="end"
              sideOffset={6}
              className="w-52 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-overlay)] p-1 shadow-[var(--ai4j-shadow-md)] backdrop-blur-md"
            >
              <button
                type="button"
                onClick={() => {
                  setActionsMenuOpen(false)
                  onSelectWorkbenchTab(workbenchTab === "trajectory" ? "chat" : "trajectory")
                }}
                className="flex w-full items-center justify-between gap-2 rounded-lg px-2.5 py-1.5 text-left text-[12.5px] text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
              >
                <span className="inline-flex items-center gap-2">
                  <GitCommitHorizontal className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" />
                  <span>{t("header.trajectoryTitle")}</span>
                </span>
                {trajectoryCount > 0 && (
                  <span className="font-mono text-[11px] tabular-nums text-[var(--ai4j-text-dim)]">
                    {trajectoryCount}
                  </span>
                )}
              </button>

              <button
                type="button"
                onClick={() => {
                  setActionsMenuOpen(false)
                  onExportMarkdown()
                }}
                className="flex w-full items-center gap-2 rounded-lg px-2.5 py-1.5 text-left text-[12.5px] text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
              >
                <Download className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" />
                <span>{t("chat.exportMarkdown")}</span>
              </button>

              {files.length > 0 && (
                <button
                  type="button"
                  onClick={() => {
                    setActionsMenuOpen(false)
                    onUndo()
                  }}
                  className="flex w-full items-center gap-2 rounded-lg px-2.5 py-1.5 text-left text-[12.5px] text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                >
                  <Undo2 className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" />
                  <span>{t("header.undoRecent")}</span>
                </button>
              )}

              {pluginConversationViews.length > 0 && (
                <div className="mt-1 border-t border-[var(--ai4j-border-subtle)] pt-1">
                  {pluginConversationViews.map((viewEntry) => (
                    <button
                      key={`conv-view:${viewEntry.key}`}
                      type="button"
                      onClick={() => {
                        setActionsMenuOpen(false)
                        onSelectWorkbenchTab(`plugin:${viewEntry.key}`)
                      }}
                      className="flex w-full items-center gap-2 rounded-lg px-2.5 py-1.5 text-left text-[12.5px] text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                    >
                      <Puzzle className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
                      <span className="truncate">{viewEntry.title}</span>
                    </button>
                  ))}
                </div>
              )}
            </PopoverContent>
          </Popover>
        )}

        {/* Right Dock Toggle */}
        {navPage === "workbench" && (!isNoProject || rightDockOpen) && (
          <button
            type="button"
            onClick={onToggleRightDock}
            title={rightDockOpen ? t("chat.collapseRightDockTip") : t("chat.expandRightDockTip")}
            aria-label={rightDockOpen ? t("chat.collapseRightDockTip") : t("chat.expandRightDockTip")}
            className={cn(
              "flex h-7 w-7 items-center justify-center rounded-lg transition-colors cursor-pointer",
              rightDockOpen
                ? "bg-[var(--ai4j-alpha-soft)] text-[var(--ai4j-text-primary)]"
                : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
            )}
          >
            <PanelRight className="h-4 w-4" />
          </button>
        )}

        {navPage !== "workbench" && (
          <Button variant="outline" size="sm" onClick={() => onSelectNavPage("workbench")}>
            {t("chat.backToWorkbench")}
          </Button>
        )}

        <UpdateCapsule />
      </div>
    </header>
  )
}

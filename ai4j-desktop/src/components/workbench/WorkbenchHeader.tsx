import {
  BookOpen,
  Download,
  FileCode2,
  LayoutList,
  Menu,
  PanelRight,
  RefreshCw,
  Search,
  Smartphone,
  Terminal,
  Undo2,
  Users,
  X,
} from "lucide-react"
import type React from "react"
import { useTranslation } from "react-i18next"
import { OverviewPopover } from "@/components/OverviewPopover"
import {
  handleTitlebarMouseDown,
  hasOverlayWindowControls,
  isMacTauriDesktop,
} from "@/components/WindowControls"
import { Button } from "@/components/ui/button"
import { Kbd } from "@/components/ui/kbd"
import { Popover, PopoverContent, PopoverTrigger } from "@/components/ui/popover"
import { UpdateCapsule } from "@/components/workbench/UpdateCapsule"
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
  filesDrawerOpen: boolean
  overviewPopoverOpen: boolean
  daemonReconnect: { attempt: number; delayMs: number; reason?: string } | null
  connectError: string | null

  onOpenMobileDrawer: () => void
  onSelectNavPage: (page: NavPage) => void
  onSelectWorkbenchTab: (tab: WorkbenchTab) => void
  onOpenRightDockTab: (tab: RightDockTab) => void
  onToggleRightDock: () => void
  onToggleFilesDrawer: () => void
  onCloseFilesDrawer: () => void
  onSetOverviewPopoverOpen: (open: boolean) => void
  onReconnectDaemon: () => void
  onExportMarkdown: () => void
  onOpenDistillKnowledge?: () => void
  onOpenCommandPalette: () => void
  onUndo: () => void
  onSelectDeliverable: (d: DeliverableItem) => void
  onFocusGoal: () => void
}

export function WorkbenchHeader({
  navPage,
  workbenchTab,
  showWorkbenchTabs,
  isEmptyLanding,
  isMobileViewport,
  isMac,
  workspaceName,
  hasPairedDeviceToken,
  modeInfo,
  agentsSnapshot,
  jobs,
  files,
  deliverables,
  activeGoal,
  enabledPluginCount,
  turnsCount,
  trajectoryCount,
  pluginConversationViews,
  rightDockOpen,
  rightDockOverlay = false,
  rightDockTab,
  filesDrawerOpen,
  overviewPopoverOpen,
  daemonReconnect,
  connectError,
  onOpenMobileDrawer,
  onSelectNavPage,
  onSelectWorkbenchTab,
  onOpenRightDockTab,
  onToggleRightDock,
  onToggleFilesDrawer,
  onCloseFilesDrawer,
  onSetOverviewPopoverOpen,
  onReconnectDaemon,
  onExportMarkdown,
  onOpenDistillKnowledge,
  onOpenCommandPalette,
  onUndo,
  onSelectDeliverable,
  onFocusGoal,
}: WorkbenchHeaderProps) {
  const { t } = useTranslation()
  const needsWindowControlsInset =
    hasOverlayWindowControls() && (!rightDockOpen || navPage !== "workbench" || rightDockOverlay)
  const needsMacHeaderInset = isMacTauriDesktop() && isMobileViewport

  return (
    <>
      {navPage !== "harness" && (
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
          <div className="flex min-w-0 flex-1 items-center gap-2 overflow-hidden sm:gap-2.5">
            {isMobileViewport && (
              <button
                type="button"
                onClick={onOpenMobileDrawer}
                aria-label={t("mobile.openMenu")}
                className="inline-flex h-8 w-8 shrink-0 items-center justify-center rounded-lg text-zinc-600 transition-colors hover:bg-zinc-100 hover:text-zinc-900 active:scale-95 dark:text-zinc-300 dark:hover:bg-zinc-800 dark:hover:text-zinc-100 cursor-pointer"
              >
                <Menu className="h-4.5 w-4.5" />
              </button>
            )}
            {(!isEmptyLanding || isMobileViewport) && (
              <h1 className="min-w-0 shrink truncate text-[14.5px] font-semibold tracking-tight text-zinc-900 dark:text-zinc-100">
                {navPage === "memory"
                  ? t("memory.title")
                  : navPage === "plugins"
                    ? t("plugins.title")
                    : navPage === "models"
                      ? t("models.title")
                      : navPage === "settings"
                        ? t("settings.title")
                        : isEmptyLanding
                          ? "AI4J Studio"
                          : workspaceName}
              </h1>
            )}
            {hasPairedDeviceToken && (
              <span className="hidden shrink-0 items-center gap-1 rounded-full border border-emerald-200/80 bg-emerald-50/75 px-2 py-0.5 text-[10.5px] font-medium text-emerald-700 sm:inline-flex dark:border-emerald-900/60 dark:bg-emerald-500/12 dark:text-emerald-300">
                <Smartphone className="h-3 w-3" />
                <span>{t("mobile.pairedBadge")}</span>
              </span>
            )}
            {navPage === "workbench" && !isEmptyLanding && !isMobileViewport && (
              <div className="flex shrink-0 items-center gap-2 text-[12px] text-zinc-500 dark:text-zinc-400">
                <span className="inline-flex shrink-0 items-center gap-1 whitespace-nowrap">
                  {modeInfo.icon}
                  <span>{modeInfo.label}</span>
                </span>
                <button
                  type="button"
                  onClick={() => onOpenRightDockTab("agents")}
                  title={t("chat.agentsTip")}
                  className={cn(
                    "shrink-0 items-center gap-1 whitespace-nowrap rounded-md px-1.5 py-0.5 transition-colors hover:bg-zinc-100 hover:text-zinc-800 dark:hover:bg-zinc-800 dark:hover:text-zinc-100 cursor-pointer",
                    rightDockOpen ? "hidden xl:inline-flex" : "hidden md:inline-flex",
                    rightDockOpen && rightDockTab === "agents"
                      ? "bg-zinc-100 text-zinc-900 dark:bg-zinc-800 dark:text-zinc-100"
                      : "",
                  )}
                >
                  <Users className="h-3.5 w-3.5 shrink-0 text-zinc-400" />
                  <span>
                    {t("chat.agentsCount", {
                      count:
                        (agentsSnapshot?.subagentTotal ?? 0) +
                        (agentsSnapshot?.teamTotal ?? 0) +
                        (agentsSnapshot?.workerTotal ?? 0),
                    })}
                  </span>
                </button>
                <button
                  type="button"
                  onClick={() => onOpenRightDockTab("jobs")}
                  title={t("chat.jobsTip")}
                  className={cn(
                    "shrink-0 items-center gap-1 whitespace-nowrap rounded-md px-1.5 py-0.5 transition-colors hover:bg-zinc-100 hover:text-zinc-800 dark:hover:bg-zinc-800 dark:hover:text-zinc-100 cursor-pointer",
                    rightDockOpen ? "hidden xl:inline-flex" : "hidden md:inline-flex",
                    rightDockOpen && rightDockTab === "jobs"
                      ? "bg-zinc-100 text-zinc-900 dark:bg-zinc-800 dark:text-zinc-100"
                      : "",
                  )}
                >
                  <Terminal className="h-3.5 w-3.5 shrink-0 text-zinc-400" />
                  <span>
                    {jobs.runningCount > 0
                      ? t("chat.jobsRunningCount", { count: jobs.runningCount })
                      : t("chat.jobsTotalCount", { count: jobs.totalCount })}
                  </span>
                </button>
                {files.length > 0 && (
                  <Popover
                    open={filesDrawerOpen}
                    onOpenChange={(next) => {
                      if (next && !filesDrawerOpen) onToggleFilesDrawer()
                      else if (!next && filesDrawerOpen) onCloseFilesDrawer()
                    }}
                  >
                    <PopoverTrigger asChild>
                      <button
                        type="button"
                        className="inline-flex shrink-0 items-center gap-1 whitespace-nowrap rounded-md px-1.5 py-0.5 text-zinc-500 transition-colors hover:bg-zinc-100 hover:text-zinc-800 dark:text-zinc-400 dark:hover:bg-zinc-800 dark:hover:text-zinc-100 cursor-pointer"
                      >
                        <FileCode2 className="h-3.5 w-3.5 shrink-0 text-zinc-400" />
                        <span>{t("chat.changesCount", { count: files.length })}</span>
                      </button>
                    </PopoverTrigger>
                    <PopoverContent align="start" className="w-80 p-2.5">
                      <div className="mb-1.5 flex items-center justify-between px-1 text-[11.5px] font-medium text-zinc-500">
                        <span>本会话文件变更</span>
                        <button
                          type="button"
                          onClick={onCloseFilesDrawer}
                          aria-label={t("common.close")}
                          className="rounded p-0.5 text-zinc-400 hover:text-zinc-700 dark:hover:text-zinc-100 cursor-pointer"
                        >
                          <X className="h-3.5 w-3.5" />
                        </button>
                      </div>
                      <div className="max-h-56 space-y-1 overflow-y-auto">
                        {files.map((f) => (
                          <div
                            key={f.path}
                            className="flex items-center justify-between gap-2 rounded-lg bg-zinc-50/80 px-2 py-1.5 font-mono text-[11.5px] dark:bg-zinc-800/60"
                          >
                            <span className="min-w-0 flex-1 truncate text-zinc-700 dark:text-zinc-200">
                              {f.path}
                            </span>
                            <span className="shrink-0 text-emerald-600 dark:text-emerald-400">
                              +{f.added}
                            </span>
                            <span className="shrink-0 text-rose-600 dark:text-rose-400">
                              -{f.removed}
                            </span>
                          </div>
                        ))}
                      </div>
                    </PopoverContent>
                  </Popover>
                )}
              </div>
            )}
          </div>

          <div className="flex shrink-0 items-center gap-1.5">
            {daemonReconnect && (
              <div
                title={daemonReconnect.reason || connectError || "正在重连 AI4J Daemon"}
                className="flex items-center gap-1.5 rounded-full border border-amber-300/80 bg-amber-50 px-2.5 py-1 text-[11px] font-medium text-amber-800 dark:border-amber-800 dark:bg-amber-500/16 dark:text-amber-300"
              >
                <RefreshCw className="h-3 w-3 animate-spin" />
                <span>
                  Reconnecting #{daemonReconnect.attempt} ({(daemonReconnect.delayMs / 1000).toFixed(1)}s)
                </span>
                <button
                  type="button"
                  onClick={onReconnectDaemon}
                  className="ml-0.5 rounded px-1.5 py-0.5 text-[10.5px] font-semibold text-amber-900 underline-offset-2 hover:underline dark:text-amber-200 cursor-pointer"
                >
                  立即重连
                </button>
              </div>
            )}
            {navPage === "workbench" && turnsCount > 0 && onOpenDistillKnowledge && (
              <Button
                variant="ghost"
                size="sm"
                data-testid="workbench-distill-kb-btn"
                onClick={onOpenDistillKnowledge}
                title={t("knowledgeV2.actions.distillCardsTip")}
              >
                <BookOpen className="h-3.5 w-3.5" />
                <span className="hidden sm:inline">{t("knowledgeV2.actions.distillCards")}</span>
              </Button>
            )}
            {navPage === "workbench" && turnsCount > 0 && (
              <Button
                variant="ghost"
                size="sm"
                onClick={onExportMarkdown}
                title={t("chat.exportMarkdownTip")}
              >
                <Download className="h-3.5 w-3.5" />
                <span className="hidden sm:inline">{t("chat.exportMarkdown")}</span>
              </Button>
            )}
            {!isMobileViewport && (
              <button
                type="button"
                onClick={onOpenCommandPalette}
                title={`打开全局命令面板 (${isMac ? "⌘K" : "Ctrl+K"})`}
                className="inline-flex h-7 items-center gap-1.5 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2 text-[11.5px] text-[var(--ai4j-text-muted)] transition-colors hover:border-[var(--ai4j-border-strong)] hover:bg-[var(--ai4j-surface-2)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
              >
                <Search className="h-3 w-3" />
                <Kbd size="xs">{isMac ? "⌘K" : "Ctrl K"}</Kbd>
              </button>
            )}
            {navPage === "workbench" && files.length > 0 && !isMobileViewport && (
              <Button variant="ghost" size="sm" onClick={onUndo}>
                <Undo2 className="h-3.5 w-3.5" />
                <span>撤销</span>
              </Button>
            )}
            {navPage === "workbench" && (
              <div className="relative flex items-center gap-1">
                {!isMobileViewport && (
                  <OverviewPopover
                    open={overviewPopoverOpen}
                    onOpenChange={onSetOverviewPopoverOpen}
                    onClose={() => onSetOverviewPopoverOpen(false)}
                    trigger={
                      <button
                        type="button"
                        className={cn(
                          "relative rounded-lg p-1.5 transition-colors cursor-pointer",
                          overviewPopoverOpen
                            ? "bg-zinc-100 text-zinc-900 dark:bg-zinc-800 dark:text-zinc-100"
                            : "text-zinc-500 hover:bg-zinc-100 hover:text-zinc-900 dark:hover:bg-zinc-800 dark:hover:text-zinc-100",
                        )}
                        title={t("chat.overviewCardTip")}
                      >
                        <LayoutList className="h-4 w-4" />
                        {(files.length > 0 || jobs.runningCount > 0 || deliverables.length > 0) && (
                          <span className="absolute top-1 right-1 h-1.5 w-1.5 rounded-full bg-blue-500" />
                        )}
                      </button>
                    }
                    modifiedFiles={files}
                    deliverables={deliverables}
                    agents={agentsSnapshot}
                    jobs={jobs}
                    activeGoal={activeGoal}
                    pluginCount={enabledPluginCount}
                    onOpenDockTab={onOpenRightDockTab}
                    onSelectDeliverable={onSelectDeliverable}
                    onOpenPlugins={() => onSelectNavPage("plugins")}
                    onFocusGoal={onFocusGoal}
                  />
                )}
                <button
                  type="button"
                  onClick={onToggleRightDock}
                  className={cn(
                    "rounded-lg p-1.5 transition-colors cursor-pointer",
                    rightDockOpen
                      ? "bg-zinc-100 text-zinc-900 dark:bg-zinc-800 dark:text-zinc-100"
                      : "text-zinc-500 hover:bg-zinc-100 hover:text-zinc-900 dark:hover:text-zinc-100 dark:hover:bg-zinc-800",
                  )}
                  title={
                    rightDockOpen
                      ? t("chat.collapseRightDockTip")
                      : t("chat.expandRightDockTip")
                  }
                >
                  <PanelRight className="h-4 w-4" />
                </button>
              </div>
            )}
            {navPage !== "workbench" && (
              <Button variant="outline" size="sm" onClick={() => onSelectNavPage("workbench")}>
                {t("chat.backToWorkbench")}
              </Button>
            )}
            <UpdateCapsule />
          </div>
        </header>
      )}

      {/* Underline Tab Strip (Chat | Trajectory | Stats | Plugin views) */}
      {showWorkbenchTabs && (
        <div className="flex shrink-0 items-center gap-6 border-b border-zinc-200/80 px-5 dark:border-zinc-800/80">
          {(
            [
              ["chat", t("chat.tabChat")],
              ["trajectory", t("chat.tabTrajectory")],
              ["stats", t("chat.tabStats")],
            ] as const
          ).map(([tabId, label]) => {
            const active = workbenchTab === tabId
            return (
              <button
                key={tabId}
                type="button"
                onClick={() => onSelectWorkbenchTab(tabId)}
                className={cn(
                  "relative pb-2.5 text-[13.5px] transition-colors cursor-pointer",
                  active
                    ? "font-medium text-blue-600 dark:text-blue-400"
                    : "text-zinc-500 hover:text-zinc-800 dark:text-zinc-400 dark:hover:text-zinc-200",
                )}
              >
                {label}
                {tabId === "trajectory" && trajectoryCount > 0 && (
                  <span className="ml-1 font-mono text-[11px] opacity-65">{trajectoryCount}</span>
                )}
                {active && (
                  <span className="absolute right-0 bottom-0 left-0 h-[2px] rounded-full bg-blue-600 dark:bg-blue-400" />
                )}
              </button>
            )
          })}
          {pluginConversationViews.map((viewEntry) => {
            const active = workbenchTab === `plugin:${viewEntry.key}`
            return (
              <button
                key={`conv-view:${viewEntry.key}`}
                type="button"
                onClick={() => onSelectWorkbenchTab(`plugin:${viewEntry.key}`)}
                className={cn(
                  "relative pb-2.5 text-[13.5px] transition-colors cursor-pointer",
                  active
                    ? "font-medium text-blue-600 dark:text-blue-400"
                    : "text-zinc-500 hover:text-zinc-800 dark:text-zinc-400 dark:hover:text-zinc-200",
                )}
              >
                {viewEntry.title}
                {active && (
                  <span className="absolute right-0 bottom-0 left-0 h-[2px] rounded-full bg-blue-600 dark:bg-blue-400" />
                )}
              </button>
            )
          })}
        </div>
      )}
    </>
  )
}

import { AlertTriangle, ArrowLeft, BookOpen, Download, FileText, GitCommitHorizontal, Menu, MoreVertical, PanelRight, Puzzle, RefreshCw, ShieldCheck, Undo2 } from "lucide-react"
import type React from "react"
import { useState } from "react"
import { useTranslation } from "react-i18next"
import { handleTitlebarMouseDown, hasOverlayWindowControls, isMacTauriDesktop } from "@/components/WindowControls"
import { Popover, PopoverContent, PopoverTrigger } from "@/components/ui/popover"
import { UpdateCapsule } from "@/components/workbench/UpdateCapsule"
import { isNoProjectWorkspace } from "@/lib/sessionTitle"
import { cn } from "@/lib/utils"
import type { KeyedSlotEntry } from "@/slots/UiSlotRegistry"
import type { ActiveGoal, AgentsSnapshot, DeliverableItem, JobsSnapshot, NavPage, RightDockTab, WorkbenchTab } from "@/types"

export interface WorkbenchHeaderProps {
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
  overviewCardSlot?: React.ReactNode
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
  onOpenControlPlane?: () => void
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

const HIDDEN_PAGES = new Set<string>(["harness", "inbox", "settings", "models", "knowledge"])
const MENU_ITEM_CLS = "flex w-full items-center gap-2 rounded-lg px-2.5 py-1.5 text-left text-[12.5px] text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
const iconBtnCls = (active?: boolean) => cn(
  "relative flex h-7 w-7 items-center justify-center rounded-lg transition-colors cursor-pointer",
  active ? "bg-[var(--ai4j-alpha-soft)] text-[var(--ai4j-text-primary)]" : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
)

export function WorkbenchHeader(props: WorkbenchHeaderProps) {
  const {
    navPage, workbenchTab, isEmptyLanding, isMobileViewport, workspaceName,
    activeWorkspacePath = null, sessionTitle = null, agentsSnapshot, files, turnsCount,
    trajectoryCount, pluginConversationViews, rightDockOpen, rightDockOverlay = false,
    rightDockTab, overviewPopoverOpen = false, overviewCardSlot, daemonReconnect, connectError,
    ambientRunningCount, ambientPendingCount = 0, poolAlertCount = 0, poolAlertLabel,
    onOpenMobileDrawer, onSelectNavPage, onSelectWorkbenchTab, onOpenRightDockTab,
    onOpenAmbientDrawer, onOpenControlPlane, onOpenComputePool, onToggleRightDock,
    onSetOverviewPopoverOpen, onReconnectDaemon, onExportMarkdown, onOpenDistillKnowledge, onUndo,
  } = props
  const { t } = useTranslation()
  const [actionsMenuOpen, setActionsMenuOpen] = useState(false)

  if (HIDDEN_PAGES.has(navPage)) return null

  const isNoProject = isNoProjectWorkspace(activeWorkspacePath)
  const needsWindowControlsInset = hasOverlayWindowControls() && (!rightDockOpen || navPage !== "workbench" || rightDockOverlay)
  const needsMacHeaderInset = isMacTauriDesktop() && isMobileViewport

  const directRunning = (agentsSnapshot?.subagentRunning || 0) + (agentsSnapshot?.teamRunning || 0) + (agentsSnapshot?.workerRunning || 0)
  const activeAgentsCount = directRunning > 0 ? directRunning : (agentsSnapshot?.activities || []).filter((a) => (a.status || "").toLowerCase() === "running").length
  const effectiveAmbientRunning = agentsSnapshot != null ? activeAgentsCount : (ambientRunningCount ?? 0)

  const isSubWorkbenchView = navPage === "workbench" && !isEmptyLanding && (workbenchTab === "trajectory" || workbenchTab === "stats" || workbenchTab.startsWith("plugin:"))
  const trimmedTitle = sessionTitle?.trim() || ""
  const showBreadcrumb = navPage === "workbench" && !isEmptyLanding && !isNoProject && Boolean(workspaceName) && Boolean(trimmedTitle) && trimmedTitle !== workspaceName
  const singleTitle = navPage === "memory" ? t("memory.title")
    : navPage === "plugins" ? t("plugins.title")
    : isNoProject ? (trimmedTitle || t("workspacePicker.generalChatTitle"))
    : isEmptyLanding ? (workspaceName || "AI4J Studio")
    : (trimmedTitle || workspaceName || "AI4J Studio")
  const subWorkbenchTitle = workbenchTab === "trajectory"
    ? `${t("header.trajectoryTitle")}${trajectoryCount > 0 ? ` (${trajectoryCount})` : ""}`
    : pluginConversationViews.find((v) => `plugin:${v.key}` === workbenchTab)?.title ?? (workbenchTab === "stats" ? t("settingsNav.usageAndCost") : singleTitle)

  const reconnectText = daemonReconnect ? t("header.reconnecting", { attempt: daemonReconnect.attempt, sec: (daemonReconnect.delayMs / 1000).toFixed(1) }) : ""
  const runMenu = (fn: () => void) => { setActionsMenuOpen(false); fn() }
  const handleOpenOverview = () => onSetOverviewPopoverOpen ? onSetOverviewPopoverOpen(!overviewPopoverOpen) : (ambientPendingCount > 0 ? (onOpenAmbientDrawer ? onOpenAmbientDrawer() : onOpenRightDockTab("decisions")) : onOpenRightDockTab("changes"))
  const overviewBtn = (
    <button type="button" data-testid="header-overview-btn" onClick={overviewCardSlot ? undefined : handleOpenOverview} title={t("chat.overviewCardTip")} aria-label={t("chat.overviewCardTip")} className={iconBtnCls(overviewPopoverOpen || (rightDockOpen && (rightDockTab === "changes" || rightDockTab === "overview")))}>
      <FileText className="h-4 w-4" />
      {ambientPendingCount > 0 && <span data-testid="header-overview-pending-dot" className="absolute right-1 top-1 h-1.5 w-1.5 rounded-full bg-rose-500" />}
    </button>
  )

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
      <div className="flex min-w-0 flex-1 items-center gap-2 overflow-hidden">
        {isMobileViewport && (
          <button type="button" onClick={onOpenMobileDrawer} aria-label={t("mobile.openMenu")} className="inline-flex h-8 w-8 shrink-0 items-center justify-center rounded-lg text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] active:scale-95 cursor-pointer">
            <Menu className="h-4.5 w-4.5" />
          </button>
        )}
        {isSubWorkbenchView ? (
          <div className="flex min-w-0 items-center gap-2">
            <button type="button" onClick={() => onSelectWorkbenchTab("chat")} className="inline-flex shrink-0 items-center gap-1 rounded-lg px-2 py-1 text-[12px] font-medium text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer">
              <ArrowLeft className="h-3.5 w-3.5" /><span>{t("header.backToChat")}</span>
            </button>
            <span className="text-[var(--ai4j-border-strong)]">/</span>
            <h1 className="truncate text-[13.5px] font-semibold tracking-tight text-[var(--ai4j-text-primary)]">{subWorkbenchTitle}</h1>
          </div>
        ) : showBreadcrumb ? (
          <h1 data-testid="header-breadcrumb" className="flex min-w-0 items-center gap-1.5 text-[13.5px] tracking-tight">
            <span className="max-w-[180px] shrink-0 truncate font-normal text-[var(--ai4j-text-muted)]">{workspaceName}</span>
            <span className="shrink-0 text-[var(--ai4j-text-dim)]">/</span>
            <span className="min-w-0 truncate font-semibold text-[var(--ai4j-text-primary)]">{trimmedTitle}</span>
          </h1>
        ) : (
          <h1 data-testid="header-breadcrumb" className="min-w-0 truncate text-[13.5px] font-semibold tracking-tight text-[var(--ai4j-text-primary)]">{singleTitle}</h1>
        )}
      </div>

      <div className="flex shrink-0 items-center gap-1">
        {daemonReconnect && (
          <div title={daemonReconnect.reason || connectError || reconnectText} className="flex items-center gap-1.5 rounded-full border border-amber-500/35 bg-amber-500/10 px-2.5 py-1 text-[11px] font-medium text-amber-700 dark:text-amber-300">
            <RefreshCw className="h-3 w-3 animate-spin" />
            <span className="tabular-nums">{reconnectText}</span>
            <button type="button" onClick={onReconnectDaemon} className="ml-0.5 rounded px-1 py-0.5 text-[10.5px] font-semibold underline-offset-2 hover:underline cursor-pointer">{t("header.reconnectNow")}</button>
          </div>
        )}
        {navPage === "workbench" && poolAlertCount > 0 && !isMobileViewport && (
          <button type="button" data-testid="workbench-pool-alert" onClick={onOpenComputePool} title={poolAlertLabel || t("computePool.headerPoolExhaustedTooltip")} className="inline-flex h-7 shrink-0 items-center gap-1.5 rounded-full border border-rose-500/40 bg-rose-500/12 px-2.5 text-[11.5px] font-medium text-rose-600 transition-colors hover:bg-rose-500/20 dark:text-rose-300 cursor-pointer">
            <span className="h-1.5 w-1.5 animate-pulse rounded-full bg-rose-500" />
            <AlertTriangle className="h-3 w-3 shrink-0" />
            <span className="tabular-nums">{poolAlertLabel || t("computePool.headerPoolExhausted", { count: poolAlertCount })}</span>
          </button>
        )}
        {navPage === "workbench" && !isNoProject && effectiveAmbientRunning > 0 && !isMobileViewport && (
          <button type="button" data-testid="workbench-ambient-pulse" onClick={() => onOpenRightDockTab("worker")} title={t("iceberg.ambientRunning", { count: effectiveAmbientRunning })} aria-label={t("iceberg.ambientRunning", { count: effectiveAmbientRunning })} className="inline-flex h-7 shrink-0 items-center gap-1 rounded-full border border-emerald-500/35 bg-emerald-500/10 px-2 text-[11.5px] font-medium text-emerald-700 transition-colors hover:bg-emerald-500/15 dark:text-emerald-300 cursor-pointer">
            <span className="inline-block animate-spin text-[11px] leading-none" aria-hidden="true">◐</span>
            <span className="tabular-nums">{effectiveAmbientRunning}</span>
          </button>
        )}
        <UpdateCapsule />
        {navPage === "workbench" && (
          <Popover open={actionsMenuOpen} onOpenChange={setActionsMenuOpen}>
            <PopoverTrigger asChild>
              <button type="button" data-testid="header-session-actions" aria-label={t("header.sessionActions")} title={t("header.sessionActions")} className={iconBtnCls(actionsMenuOpen)}>
                <MoreVertical className="h-4 w-4" />
              </button>
            </PopoverTrigger>
            <PopoverContent align="end" sideOffset={6} className="w-52 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-overlay)] p-1 shadow-[var(--ai4j-shadow-md)] backdrop-blur-md">
              <button type="button" onClick={() => runMenu(() => onSelectWorkbenchTab(workbenchTab === "trajectory" ? "chat" : "trajectory"))} className={cn(MENU_ITEM_CLS, "justify-between")}>
                <span className="inline-flex items-center gap-2"><GitCommitHorizontal className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" /><span>{t("header.trajectoryTitle")}</span></span>
                {trajectoryCount > 0 && <span className="font-mono text-[11px] tabular-nums text-[var(--ai4j-text-dim)]">{trajectoryCount}</span>}
              </button>
              {turnsCount > 0 && (
                <button type="button" onClick={() => runMenu(onExportMarkdown)} className={MENU_ITEM_CLS}>
                  <Download className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" /><span>{t("chat.exportMarkdown")}</span>
                </button>
              )}
              {files.length > 0 && (
                <button type="button" onClick={() => runMenu(onUndo)} className={MENU_ITEM_CLS}>
                  <Undo2 className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" /><span>{t("header.undoRecent")}</span>
                </button>
              )}
              {turnsCount > 0 && onOpenDistillKnowledge && (
                <button type="button" data-testid="workbench-distill-kb-btn" title={t("knowledgeV2.actions.distillCardsTip")} onClick={() => runMenu(onOpenDistillKnowledge)} className={MENU_ITEM_CLS}>
                  <BookOpen className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" /><span>{t("knowledgeV2.actions.distillCards")}</span>
                </button>
              )}
              {pluginConversationViews.length > 0 && (
                <div className="mt-1 border-t border-[var(--ai4j-border-subtle)] pt-1">
                  {pluginConversationViews.map((v) => (
                    <button key={`conv-view:${v.key}`} type="button" onClick={() => runMenu(() => onSelectWorkbenchTab(`plugin:${v.key}`))} className={MENU_ITEM_CLS}>
                      <Puzzle className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" /><span className="truncate">{v.title}</span>
                    </button>
                  ))}
                </div>
              )}
              <div className="mt-1 border-t border-[var(--ai4j-border-subtle)] pt-1">
                <button type="button" data-testid="header-open-control-plane" onClick={() => runMenu(() => (onOpenControlPlane ? onOpenControlPlane() : onSelectNavPage("harness")))} className={MENU_ITEM_CLS}>
                  <ShieldCheck className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" /><span>{t("iceberg.openControlPlane")}</span>
                </button>
              </div>
            </PopoverContent>
          </Popover>
        )}
        {navPage === "workbench" && (overviewCardSlot ? (
          <Popover open={overviewPopoverOpen} onOpenChange={onSetOverviewPopoverOpen}>
            <PopoverTrigger asChild>{overviewBtn}</PopoverTrigger>
            <PopoverContent align="end" sideOffset={8} className="w-auto border-0 bg-transparent p-0 shadow-none">{overviewCardSlot}</PopoverContent>
          </Popover>
        ) : overviewBtn)}
        {navPage === "workbench" && (
          <button type="button" data-testid="header-side-panel-btn" onClick={onToggleRightDock} title={rightDockOpen ? t("chat.collapseRightDockTip") : t("chat.expandRightDockTip")} aria-label={rightDockOpen ? t("chat.collapseRightDockTip") : t("chat.expandRightDockTip")} className={iconBtnCls(rightDockOpen)}><PanelRight className="h-4 w-4" /></button>
        )}
      </div>
    </header>
  )
}

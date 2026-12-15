import { AlertTriangle, ArrowLeft, BookOpen, Download, FileText, GitCommitHorizontal, Loader2, Menu, MoreVertical, PanelRight, Puzzle, RefreshCw, ShieldCheck, Undo2 } from "lucide-react"
import React, { useEffect, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import { handleTitlebarMouseDown, hasOverlayWindowControls, isMacTauriDesktop } from "@/components/WindowControls"
import { Popover, PopoverContent, PopoverTrigger } from "@/components/ui/popover"
import { Tooltip, TooltipContent, TooltipProvider, TooltipTrigger } from "@/components/ui/tooltip"
import { MobileOverviewSheet } from "@/components/workbench/MobileWorkbenchOverlays"
import { UpdateCapsule } from "@/components/workbench/UpdateCapsule"
import { isNoProjectWorkspace } from "@/lib/sessionTitle"
import { cn } from "@/lib/utils"
import type { PaneDescriptor } from "@/panes/paneTypes"
import type { KeyedSlotEntry } from "@/slots/UiSlotRegistry"
import type { ActiveGoal, AgentsSnapshot, DeliverableItem, JobsSnapshot, NavPage, RightDockTab, WorkbenchTab } from "@/types"

export interface WorkbenchHeaderProps {
  navPage: NavPage; workbenchTab: WorkbenchTab; showWorkbenchTabs: boolean; isEmptyLanding: boolean
  activePrimaryPane?: Pick<PaneDescriptor, "id" | "kind" | "title" | "pluginId" | "meta"> | null
  isMobileViewport: boolean; isMac: boolean; workspaceName: string; activeWorkspacePath?: string | null; sessionTitle?: string | null
  hasPairedDeviceToken: boolean; modeInfo: { label: string; desc: string; icon: React.ReactNode }; agentsSnapshot: AgentsSnapshot | null
  jobs: JobsSnapshot; files: Array<{ path: string; added: number; removed: number }>; deliverables: DeliverableItem[]
  activeGoal: ActiveGoal | null; enabledPluginCount: number; turnsCount: number; trajectoryCount: number
  pluginConversationViews: KeyedSlotEntry[]; rightDockOpen: boolean; rightDockOverlay?: boolean; rightDockTab: RightDockTab
  filesDrawerOpen?: boolean; overviewPopoverOpen?: boolean; overviewCardSlot?: React.ReactNode
  workspaceSlot?: React.ReactNode; branchSlot?: React.ReactNode
  daemonReconnect: { attempt: number; delayMs: number; reason?: string } | null; connectError: string | null
  ambientRunningCount?: number; ambientPendingCount?: number; poolAlertCount?: number; poolAlertLabel?: string
  onOpenMobileDrawer: () => void; onSelectNavPage: (page: NavPage) => void; onSelectWorkbenchTab: (tab: WorkbenchTab) => void
  onFocusChatPane?: () => void
  onOpenRightDockTab: (tab: RightDockTab) => void; onOpenAmbientDrawer?: () => void; onOpenControlPlane?: () => void
  onOpenComputePool?: () => void; onToggleRightDock: () => void; onToggleFilesDrawer?: () => void; onCloseFilesDrawer?: () => void
  onSetOverviewPopoverOpen?: (open: boolean) => void; onReconnectDaemon: () => void; onExportMarkdown: () => void
  onOpenDistillKnowledge?: () => void; onOpenCommandPalette: () => void; onUndo: () => void
  onSelectDeliverable?: (d: DeliverableItem) => void; onFocusGoal?: () => void
}

const HIDDEN_PAGES = new Set<string>(["harness", "inbox", "settings", "models", "knowledge"])
const PAGE_TITLES: Record<string, string> = { memory: "memory.title", plugins: "plugins.title", knowledge: "knowledge.navTitle", settings: "sidebar.settings", models: "sidebar.settings", harness: "iceberg.openControlPlane", inbox: "overviewPanel.pendingTitle" }
const MENU_CLS = "flex w-full cursor-pointer items-center gap-2 rounded-lg px-2.5 py-1.5 text-left text-[13px] text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]"
const iconBtn = (active?: boolean) => cn("relative flex h-7 w-7 shrink-0 cursor-pointer items-center justify-center rounded-lg transition-colors", active ? "bg-[var(--ai4j-alpha-soft)] text-[var(--ai4j-text-primary)]" : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]")

export const WorkbenchHeader = React.memo(function WorkbenchHeader(p: WorkbenchHeaderProps) {
  const { t } = useTranslation()
  const [actionsMenuOpen, setActionsMenuOpen] = useState(false)
  const [overviewTipOpen, setOverviewTipOpen] = useState(false)
  const suppressOverviewTipUntilRef = useRef(0)
  useEffect(() => {
    suppressOverviewTipUntilRef.current = Date.now() + 250
    setOverviewTipOpen(false)
  }, [p.overviewPopoverOpen, p.rightDockOpen])
  const { navPage, workbenchTab, isEmptyLanding, isMobileViewport, workspaceName, turnsCount, onOpenDistillKnowledge, onOpenControlPlane } = p
  const primaryPane = p.activePrimaryPane ?? null
  const hideForOwnHeader = primaryPane?.kind === "knowledge" || primaryPane?.kind === "fleet"

  if (!isMobileViewport && (HIDDEN_PAGES.has(navPage) || hideForOwnHeader)) return null

  const isNoProject = isNoProjectWorkspace(p.activeWorkspacePath ?? null)
  const needsControlsInset = hasOverlayWindowControls() && (!p.rightDockOpen || navPage !== "workbench" || Boolean(primaryPane) || Boolean(p.rightDockOverlay))
  const needsMacInset = isMacTauriDesktop() && isMobileViewport
  const reconnectText = p.daemonReconnect ? t("header.reconnecting", { attempt: p.daemonReconnect.attempt, sec: (p.daemonReconnect.delayMs / 1000).toFixed(1) }) : ""

  if (primaryPane) {
    const primaryTitle = primaryPane.kind === "needs-you"
      ? t("panes.needsYou")
      : primaryPane.kind === "sandbox-plugin"
        ? (primaryPane.pluginId ? (primaryPane.title || primaryPane.pluginId) : t("iceberg.navCapabilities"))
        : primaryPane.kind === "memory"
          ? t("sidebar.memoryExplorer")
          : primaryPane.kind === "knowledge"
            ? t("knowledge.navTitle")
            : primaryPane.kind === "fleet"
              ? t("iceberg.openControlPlane")
              : primaryPane.title
    const handleBackToChat = () => {
      if (p.onFocusChatPane) p.onFocusChatPane()
      else p.onSelectWorkbenchTab("chat")
    }
    return (
      <header
        data-testid="primary-pane-header"
        data-window-chrome="true"
        data-macos-header-inset={needsMacInset ? "true" : undefined}
        data-window-controls-inset={needsControlsInset ? "true" : undefined}
        data-tauri-drag-region
        onMouseDown={handleTitlebarMouseDown}
        className={cn(
          "flex h-12 w-full max-w-full shrink-0 select-none items-center justify-between gap-1.5 overflow-hidden border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] px-2.5 sm:gap-2 sm:px-5",
          needsMacInset && "pl-[80px] sm:pl-[80px]",
          needsControlsInset && "pr-[144px] sm:pr-[148px]",
        )}
      >
        <div className="flex min-w-0 flex-1 items-center gap-1.5 overflow-hidden sm:gap-2">
          {isMobileViewport && <button type="button" data-testid="mobile-sidebar-trigger" onClick={p.onOpenMobileDrawer} aria-label={t("mobile.openMenu")} className="inline-flex h-8 w-8 shrink-0 cursor-pointer items-center justify-center rounded-lg text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]"><Menu className="h-4.5 w-4.5" /></button>}
          <button
            type="button"
            data-testid="primary-pane-back-btn"
            onClick={handleBackToChat}
            className="inline-flex shrink-0 cursor-pointer items-center gap-1 rounded-lg px-2 py-1 text-[13px] font-medium text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]"
          >
            <ArrowLeft className="h-3.5 w-3.5" />
            <span>{t("header.backToChat")}</span>
          </button>
          <span className="shrink-0 text-[var(--ai4j-border-strong)]">/</span>
          <h1 data-testid="primary-pane-title" className="min-w-0 truncate text-[14px] font-semibold text-[var(--ai4j-text-primary)]">{primaryTitle}</h1>
        </div>
        <div className="flex shrink-0 items-center gap-1">
          {p.daemonReconnect && (
            <div title={p.daemonReconnect.reason || p.connectError || reconnectText} className="flex max-w-[136px] items-center gap-1 rounded-full border border-amber-500/35 bg-amber-500/10 px-2 py-1 text-[13px] font-medium text-amber-700 sm:max-w-none sm:gap-1.5 sm:px-2.5 dark:text-amber-300">
              <RefreshCw className="h-3 w-3 shrink-0 animate-spin" /><span className="truncate tabular-nums">{reconnectText}</span>
              {!isMobileViewport && <button type="button" onClick={p.onReconnectDaemon} className="ml-0.5 shrink-0 cursor-pointer rounded px-1 py-0.5 font-semibold underline-offset-2 hover:underline">{t("header.reconnectNow")}</button>}
            </div>
          )}
          {!isMobileViewport && <UpdateCapsule />}
        </div>
      </header>
    )
  }

  const directRun = (p.agentsSnapshot?.subagentRunning || 0) + (p.agentsSnapshot?.teamRunning || 0) + (p.agentsSnapshot?.workerRunning || 0)
  const activeAgents = directRun > 0 ? directRun : (p.agentsSnapshot?.activities || []).filter((a) => (a.status || "").toLowerCase() === "running").length
  const runningCount = p.agentsSnapshot != null ? activeAgents : (p.ambientRunningCount ?? 0)
  const pendingCount = p.ambientPendingCount ?? 0
  const poolAlerts = p.poolAlertCount ?? 0
  const isSubView = navPage === "workbench" && !isEmptyLanding && (workbenchTab === "trajectory" || workbenchTab === "stats" || workbenchTab.startsWith("plugin:"))
  const trimmedTitle = p.sessionTitle?.trim() || ""
  const hasContextSlots = navPage === "workbench" && !isEmptyLanding && Boolean(p.workspaceSlot)
  const showBreadcrumb = navPage === "workbench" && !isEmptyLanding && !isNoProject && Boolean(workspaceName) && Boolean(trimmedTitle) && trimmedTitle !== workspaceName
  const singleTitle = PAGE_TITLES[navPage] ? t(PAGE_TITLES[navPage]) : isNoProject ? (trimmedTitle || t("workspacePicker.generalChatTitle")) : isEmptyLanding ? (workspaceName || "AI4J Studio") : (trimmedTitle || workspaceName || "AI4J Studio")
  const subTitle = workbenchTab === "trajectory" ? `${t("header.trajectoryTitle")}${p.trajectoryCount > 0 ? ` (${p.trajectoryCount})` : ""}` : p.pluginConversationViews.find((v) => `plugin:${v.key}` === workbenchTab)?.title ?? (workbenchTab === "stats" ? t("settingsNav.usageAndCost") : singleTitle)

  const runMenu = (fn: () => void) => {
    setActionsMenuOpen(false)
    fn()
  }
  const openOverview = () => {
    if (p.onSetOverviewPopoverOpen) p.onSetOverviewPopoverOpen(!p.overviewPopoverOpen)
    else if (pendingCount > 0) (p.onOpenAmbientDrawer ?? (() => p.onOpenRightDockTab("decisions")))()
    else p.onOpenRightDockTab("changes")
  }
  const overviewBtn = (
    <button
      type="button"
      data-testid="header-overview-btn"
      aria-pressed={Boolean(p.overviewPopoverOpen)}
      onClick={openOverview}
      aria-label={t("overviewPanel.toggleTooltip")}
      className={iconBtn(Boolean(p.overviewPopoverOpen))}
    >
      <FileText className="h-4 w-4" />{pendingCount > 0 && <span data-testid="header-overview-pending-dot" className="absolute right-1 top-1 h-1.5 w-1.5 rounded-full bg-rose-500" />}
    </button>
  )

  return (
    <>
      <header data-window-chrome="true" data-macos-header-inset={needsMacInset ? "true" : undefined} data-window-controls-inset={needsControlsInset ? "true" : undefined} data-tauri-drag-region onMouseDown={handleTitlebarMouseDown} className={cn("flex h-12 w-full max-w-full shrink-0 select-none items-center justify-between gap-1.5 overflow-hidden bg-[var(--ai4j-surface-0)] px-2.5 sm:gap-2 sm:px-5", needsMacInset && "pl-[80px] sm:pl-[80px]", needsControlsInset && "pr-[144px] sm:pr-[148px]")}>
        <div className="flex min-w-0 flex-1 items-center gap-1.5 overflow-hidden sm:gap-2">
          {isMobileViewport && <button type="button" data-testid="mobile-sidebar-trigger" onClick={p.onOpenMobileDrawer} aria-label={t("mobile.openMenu")} className="inline-flex h-8 w-8 shrink-0 cursor-pointer items-center justify-center rounded-lg text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]"><Menu className="h-4.5 w-4.5" /></button>}
          {isSubView ? (
            <div className="flex min-w-0 items-center gap-1.5 sm:gap-2">
              <button type="button" onClick={() => p.onSelectWorkbenchTab("chat")} className="inline-flex shrink-0 cursor-pointer items-center gap-1 rounded-lg px-2 py-1 text-[13px] font-medium text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]"><ArrowLeft className="h-3.5 w-3.5" /><span>{t("header.backToChat")}</span></button>
              <span className="text-[var(--ai4j-text-dim)]/70">/</span>
              <h1 className="min-w-0 truncate text-[14px] font-medium text-[var(--ai4j-text-primary)]">{subTitle}</h1>
            </div>
          ) : hasContextSlots ? (
            isMobileViewport ? (
              <div data-testid="header-breadcrumb" className="flex min-w-0 flex-1 flex-col justify-center overflow-hidden">
                <h1 className="truncate text-[14px] leading-tight font-medium text-[var(--ai4j-text-primary)]">{trimmedTitle || singleTitle}</h1>
                <div className="mt-0.5 flex min-w-0 items-center gap-0.5 overflow-hidden">
                  {p.workspaceSlot}
                  {!isNoProject && p.branchSlot}
                </div>
              </div>
            ) : (
              <div data-testid="header-breadcrumb" className="flex min-w-0 flex-1 items-center gap-1 text-[14px] sm:gap-1.5">
                <div className="shrink-0">{p.workspaceSlot}</div>
                {trimmedTitle && trimmedTitle !== workspaceName && (
                  <>
                    <span className="shrink-0 text-[var(--ai4j-text-dim)]/70">/</span>
                    <h1 className="min-w-0 truncate font-medium text-[var(--ai4j-text-primary)]">{trimmedTitle}</h1>
                  </>
                )}
                {!isNoProject && p.branchSlot && <div className="ml-0.5 shrink-0">{p.branchSlot}</div>}
              </div>
            )
          ) : showBreadcrumb ? (
            <h1 data-testid="header-breadcrumb" className="flex min-w-0 flex-1 items-center gap-1 text-[14px] sm:gap-1.5"><span className="max-w-[96px] shrink truncate font-normal text-[var(--ai4j-text-muted)] sm:max-w-[180px] sm:shrink-0">{workspaceName}</span><span className="shrink-0 text-[var(--ai4j-text-dim)]/70">/</span><span className="min-w-0 flex-1 truncate font-medium text-[var(--ai4j-text-primary)]">{trimmedTitle}</span></h1>
          ) : (
            <h1 data-testid="header-breadcrumb" title={navPage === "knowledge" ? t("knowledge.navTooltip") : undefined} className="min-w-0 truncate text-[14px] font-medium text-[var(--ai4j-text-primary)]">{singleTitle}</h1>
          )}
        </div>
        <div className="flex shrink-0 items-center gap-0.5">
          {p.daemonReconnect && (
            <div title={p.daemonReconnect.reason || p.connectError || reconnectText} className="flex max-w-[136px] items-center gap-1 rounded-full border border-amber-500/35 bg-amber-500/10 px-2 py-1 text-[13px] font-medium text-amber-700 sm:max-w-none sm:gap-1.5 sm:px-2.5 dark:text-amber-300">
              <RefreshCw className="h-3 w-3 shrink-0 animate-spin" /><span className="truncate tabular-nums">{reconnectText}</span>
              {!isMobileViewport && <button type="button" onClick={p.onReconnectDaemon} className="ml-0.5 shrink-0 cursor-pointer rounded px-1 py-0.5 font-semibold underline-offset-2 hover:underline">{t("header.reconnectNow")}</button>}
            </div>
          )}
          {navPage === "workbench" && poolAlerts > 0 && !isMobileViewport && (
            <button type="button" data-testid="workbench-pool-alert" onClick={p.onOpenComputePool} title={p.poolAlertLabel || t("computePool.headerPoolExhaustedTooltip")} className="inline-flex h-7 shrink-0 cursor-pointer items-center gap-1.5 rounded-full border border-rose-500/40 bg-rose-500/12 px-2.5 text-[13px] font-medium text-rose-600 transition-colors hover:bg-rose-500/20 dark:text-rose-300">
              <span className="h-1.5 w-1.5 rounded-full bg-rose-500" /><AlertTriangle className="h-3 w-3 shrink-0" /><span className="tabular-nums">{p.poolAlertLabel || t("computePool.headerPoolExhausted", { count: poolAlerts })}</span>
            </button>
          )}
          {navPage === "workbench" && !isNoProject && runningCount > 0 && (
            <button type="button" data-testid="workbench-ambient-pulse" onClick={() => p.onOpenRightDockTab("worker")} title={t("iceberg.ambientRunning", { count: runningCount })} aria-label={t("iceberg.ambientRunning", { count: runningCount })} className="inline-flex h-7 shrink-0 cursor-pointer items-center gap-1 rounded-full border border-emerald-500/35 bg-emerald-500/10 px-1.5 text-[13px] font-medium text-emerald-700 transition-colors hover:bg-emerald-500/15 sm:px-2 dark:text-emerald-300">
              <Loader2 className="h-3 w-3 shrink-0 animate-spin" aria-hidden="true" /><span className="tabular-nums">{runningCount}</span>
            </button>
          )}
          {!isMobileViewport && <UpdateCapsule />}
          {navPage === "workbench" && (
            <Popover open={actionsMenuOpen} onOpenChange={setActionsMenuOpen}>
              <PopoverTrigger asChild><button type="button" data-testid="header-session-actions" aria-label={t("header.sessionActions")} title={t("header.sessionActions")} className={iconBtn(actionsMenuOpen)}><MoreVertical className="h-4 w-4" /></button></PopoverTrigger>
              <PopoverContent align="end" sideOffset={6} className="w-52 max-w-[calc(100vw-24px)] rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-overlay)] p-1 shadow-[var(--ai4j-shadow-md)] backdrop-blur-md">
                <button type="button" onClick={() => runMenu(() => p.onSelectWorkbenchTab(workbenchTab === "trajectory" ? "chat" : "trajectory"))} className={cn(MENU_CLS, "justify-between")}><span className="inline-flex items-center gap-2"><GitCommitHorizontal className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" /><span>{t("header.trajectoryTitle")}</span></span>{p.trajectoryCount > 0 && <span className="font-mono text-xs tabular-nums text-[var(--ai4j-text-dim)]">{p.trajectoryCount}</span>}</button>
                {turnsCount > 0 && <button type="button" onClick={() => runMenu(p.onExportMarkdown)} className={MENU_CLS}><Download className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" /><span>{t("chat.exportMarkdown")}</span></button>}
                {p.files.length > 0 && <button type="button" onClick={() => runMenu(p.onUndo)} className={MENU_CLS}><Undo2 className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" /><span>{t("header.undoRecent")}</span></button>}
                {turnsCount > 0 && onOpenDistillKnowledge && <button type="button" data-testid="workbench-distill-kb-btn" title={t("knowledgeV2.actions.distillCardsTip")} onClick={() => runMenu(onOpenDistillKnowledge)} className={MENU_CLS}><BookOpen className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" /><span>{t("knowledgeV2.actions.distillCards")}</span></button>}
                {p.pluginConversationViews.length > 0 && <div className="mt-1 border-t border-[var(--ai4j-border-subtle)] pt-1">{p.pluginConversationViews.map((v) => <button key={`conv-view:${v.key}`} type="button" onClick={() => runMenu(() => p.onSelectWorkbenchTab(`plugin:${v.key}`))} className={MENU_CLS}><Puzzle className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" /><span className="truncate">{v.title}</span></button>)}</div>}
                <div className="mt-1 border-t border-[var(--ai4j-border-subtle)] pt-1"><button type="button" data-testid="header-open-control-plane" onClick={() => runMenu(() => (onOpenControlPlane ? onOpenControlPlane() : p.onSelectNavPage("harness")))} className={MENU_CLS}><ShieldCheck className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" /><span>{t("iceberg.openControlPlane")}</span></button></div>
              </PopoverContent>
            </Popover>
          )}
          {navPage === "workbench" && (!isMobileViewport ? (
            <TooltipProvider delayDuration={240} skipDelayDuration={80}>
              <Tooltip open={overviewTipOpen} onOpenChange={(next) => setOverviewTipOpen(next && Date.now() >= suppressOverviewTipUntilRef.current)}>
                <TooltipTrigger asChild>{overviewBtn}</TooltipTrigger>
                <TooltipContent
                  side="bottom"
                  align="end"
                  onEscapeKeyDown={() => {
                    if (p.overviewPopoverOpen) p.onSetOverviewPopoverOpen?.(false)
                  }}
                >
                  <span className="inline-flex items-center gap-1.5">
                    <span>{t("overviewPanel.toggleTooltip")}</span>
                    <kbd className="rounded bg-white/15 px-1 py-0.5 font-mono text-xs opacity-85 dark:bg-white/10">
                      {p.isMac ? "⌘⌥O" : "Ctrl+Alt+O"}
                    </kbd>
                  </span>
                </TooltipContent>
              </Tooltip>
            </TooltipProvider>
          ) : overviewBtn)}
          {navPage === "workbench" && (!isMobileViewport || p.rightDockOpen) && (
            <button type="button" data-testid="header-side-panel-btn" onClick={p.onToggleRightDock} title={t(p.rightDockOpen ? "chat.collapseRightDockTip" : "chat.expandRightDockTip")} aria-label={t(p.rightDockOpen ? "chat.collapseRightDockTip" : "chat.expandRightDockTip")} className={iconBtn(p.rightDockOpen)}><PanelRight className="h-4 w-4" /></button>
          )}
        </div>
      </header>
      {isMobileViewport && navPage === "workbench" && p.overviewCardSlot && <MobileOverviewSheet open={Boolean(p.overviewPopoverOpen)} onClose={() => p.onSetOverviewPopoverOpen?.(false)}>{p.overviewCardSlot}</MobileOverviewSheet>}
    </>
  )
})

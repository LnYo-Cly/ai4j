import {
  AlertTriangle, Archive, ArchiveRestore, BellDot, BookOpen, Check, ChevronDown, ChevronRight, Cloud, Copy, Edit3,
  Folder, FolderOpen, FolderPlus, GitBranch, Loader2, MoreHorizontal, PanelLeftClose, PanelLeftOpen,
  PenLine, Pin, PinOff, Puzzle, RefreshCw, Search, Server, Settings, SquarePen, Trash2, Upload,
} from "lucide-react"
import React, { useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { Button } from "@/components/ui/button"
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog"
import { DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuSeparator, DropdownMenuTrigger } from "@/components/ui/dropdown-menu"
import { Tip } from "@/components/ui/tooltip"
import { getCollapsedSidebarWidth, handleTitlebarMouseDown, isMacPlatform, isMacTauriDesktop } from "@/components/WindowControls"
import { SessionRowStatus, SessionStructureIcon, WorkspaceAttentionIndicator } from "@/components/workbench/SessionAttentionBadge"
import { WorkspaceRowActions } from "@/components/workbench/WorkspaceRowActions"
import { MobileQuickPairPopover } from "@/components/workbench/MobileQuickPairPopover"
import { useImeGuard } from "@/hooks/useImeGuard"
import { useCenterBindings } from "@/hooks/useCenterBindings"
import { useSessionAttention } from "@/hooks/useSessionAttention"
import type { HttpTransport } from "@/api/http"
import { formatSearchShortcut } from "@/lib/commandPaletteSearch"
import {
  buildProjectScopeKey, isRemoteBoundWorkspace, resolveWorkspaceBinding, workspaceBasename,
  type CenterConnectivityStatus, type ProjectBindingEntry,
} from "@/lib/centerIsolation"
import { isNoProjectWorkspace, resolveDisplayWorkspaceName, sanitizeSessionTitle } from "@/lib/sessionTitle"
import { cn } from "@/lib/utils"
import { matchesWorkspacePath } from "@/lib/workbenchOverview"
import { computeSessionRoutingMap } from "@/lib/workerRouting"
import { isPrimaryNavPane, type PaneDescriptor, type PaneKind } from "@/panes/paneTypes"
import type { KeyedSlotEntry } from "@/slots/UiSlotRegistry"
import type { AgentsSnapshot, HarnessOverview, NavPage, SessionListItem, SessionSnapshot, WorkbenchTab } from "@/types"
import type { IcebergInboxItem, IcebergWorkspaceInboxSummary } from "@/types/iceberg"

export interface LeftSidebarProps {
  open: boolean; width?: number; dragging?: boolean; onToggleOpen: () => void; brandSlot: React.ReactNode; brandMarkOnly: React.ReactNode
  navPage: NavPage; settingsOpen?: boolean; workbenchTab?: WorkbenchTab; onSelectNav: (page: NavPage, tab?: WorkbenchTab) => void
  activePaneKind?: PaneKind | null; splitPaneKind?: PaneKind | null
  activePrimaryPane?: Pick<PaneDescriptor, "id" | "kind" | "pluginId" | "meta"> | null
  needsYouCount?: number
  onOpenNeedsYou?: () => void
  pluginMainPanels: KeyedSlotEntry[]; enabledPluginCount?: number; harnessAlertCount?: number; knowledgeDirtyCount?: number
  workspaceName: string; workspacePath?: string | null; switchingWorkspacePath?: string | null
  workspaces: SessionSnapshot[]; sessions: SessionListItem[]; sessionsLoading?: boolean
  activeSessionId: string | null; activeSessionBusy: boolean; activePendingApprovalCount: number; activePendingQuestionCount: number
  harnessOverview?: HarnessOverview | null; agentsSnapshot?: AgentsSnapshot | null
  pendingDecisions?: IcebergInboxItem[]; workspaceInboxSummaries?: IcebergWorkspaceInboxSummary[]
  daemonClient?: HttpTransport | null
  projectBindings?: ProjectBindingEntry[]; centerConnectivity?: Record<string, CenterConnectivityStatus>
  connected: boolean; authMismatch?: boolean; onRecoverAuthMismatch?: () => void; theme?: "light" | "dark"; onToggleTheme?: () => void; onOpenCommandPalette?: () => void
  showMobileQuickPair?: boolean; onOpenRemoteSettings?: () => void; onToast?: (message: string) => void
  onNewSession: () => void; onRefresh: () => void; onSwitchWorkspace: (path: string) => void; onOpenCreateWorkspace: () => void
  onEditWorkspace?: (workspace: SessionSnapshot) => void; onRemoveWorkspace: (path: string) => Promise<void>
  onResumeSession: (sessionId: string) => void; onRenameSession: (sessionId: string, title: string) => Promise<void>
  onPinSession: (sessionId: string, pinned: boolean) => Promise<void>; onArchiveSession: (sessionId: string, archived: boolean) => Promise<void>
  onAutoTitleSession: (sessionId: string) => Promise<void>; onDeleteSession: (sessionId: string) => Promise<void>; onCopySessionId: (sessionId: string) => void
}

type ConfirmModal = { kind: "deleteSession"; sessionId: string; title: string } | { kind: "removeWorkspace"; path: string; name: string }
type ArchiveFilter = "active" | "all" | "archived"

const NAV_ACTIVE = "bg-[var(--ai4j-alpha-soft)] font-medium text-[var(--ai4j-text-primary)]"
const NAV_IDLE = "text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]"
const TB_BTN = "rounded-md p-1 text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
const LINK_BTN = "w-full rounded-lg px-2.5 py-1 text-left text-[13px] text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
const navRowCls = (open: boolean, active: boolean) => cn("relative flex items-center overflow-hidden rounded-lg text-[length:var(--ai4j-font-size-body)] transition-colors cursor-pointer", open ? "h-[var(--ai4j-control-h)] w-full gap-2.5 px-2.5" : "h-9 w-9 justify-center", active ? NAV_ACTIVE : NAV_IDLE)
const CLOUD_META = { Icon: Cloud, iconCls: "text-[var(--ai4j-text-muted)]", tagCls: "bg-[var(--ai4j-alpha-soft)] text-xs font-medium text-[var(--ai4j-text-muted)]", labelKey: "center.remoteCenterBadge" }
const SOURCE_META: Record<string, { Icon: typeof Server; iconCls: string; tagCls: string; labelKey?: string; literal?: string }> = {
  ssh: { Icon: Server, iconCls: "text-[var(--ai4j-text-muted)]", tagCls: "bg-[var(--ai4j-alpha-soft)] font-mono text-xs font-medium text-[var(--ai4j-text-muted)]", literal: "SSH" },
  github: { Icon: GitBranch, iconCls: "text-[var(--ai4j-text-muted)]", tagCls: "bg-[var(--ai4j-alpha-soft)] text-xs font-medium text-[var(--ai4j-text-muted)]", labelKey: "sidebar.tagGit" },
  cloud: { ...CLOUD_META, labelKey: "sidebar.tagCloud" },
  upload: { Icon: Upload, iconCls: "text-[var(--ai4j-text-muted)]", tagCls: "bg-[var(--ai4j-alpha-soft)] text-xs font-medium text-[var(--ai4j-text-muted)]", labelKey: "sidebar.tagUpload" },
  center: CLOUD_META, remote: CLOUD_META,
}

function buildThreaded(list: SessionListItem[]) {
  if (!list.length) return []
  const byId = new Set(list.map((s) => s.sessionId))
  const kids = new Map<string, SessionListItem[]>()
  const roots: SessionListItem[] = []
  for (const s of list) {
    const pid = s.parentSessionId?.trim()
    if (pid && pid !== s.sessionId && byId.has(pid)) (kids.get(pid) ?? kids.set(pid, []).get(pid)!).push(s)
    else roots.push(s)
  }
  const out: Array<{ session: SessionListItem; depth: number }> = []
  const seen = new Set<string>()
  const visit = (item: SessionListItem, depth: number) => {
    if (seen.has(item.sessionId)) return
    seen.add(item.sessionId)
    out.push({ session: item, depth })
    for (const k of kids.get(item.sessionId) ?? []) visit(k, Math.min(depth + 1, 2))
  }
  for (const r of [...roots, ...list]) visit(r, 0)
  return out
}

export const LeftSidebar = React.memo(function LeftSidebar({
  open, width = 252, dragging = false, onToggleOpen, brandSlot, brandMarkOnly, navPage, settingsOpen = false, onSelectNav,
  activePaneKind = null, splitPaneKind = null, activePrimaryPane, needsYouCount, onOpenNeedsYou,
  pluginMainPanels, enabledPluginCount = 0, knowledgeDirtyCount = 0, workspaceName, workspacePath,
  switchingWorkspacePath = null, workspaces, sessions, sessionsLoading = false, activeSessionId,
  activeSessionBusy, activePendingApprovalCount, activePendingQuestionCount,
  harnessOverview = null, agentsSnapshot = null, pendingDecisions = [], workspaceInboxSummaries = [],
  daemonClient = null, projectBindings: propProjectBindings, centerConnectivity: propCenterConnectivity, connected,
  authMismatch = false, onRecoverAuthMismatch,
  onOpenCommandPalette, showMobileQuickPair = true, onOpenRemoteSettings, onToast, onNewSession, onRefresh, onSwitchWorkspace, onOpenCreateWorkspace, onEditWorkspace,
  onRemoveWorkspace, onResumeSession, onRenameSession, onPinSession, onArchiveSession,
  onAutoTitleSession, onDeleteSession, onCopySessionId,
}: LeftSidebarProps) {
  const { t } = useTranslation()
  const { projectBindings, centerConnectivity } = useCenterBindings({
    daemonClient,
    workspacesCount: workspaces.length,
    overrideBindings: propProjectBindings,
    overrideConnectivity: propCenterConnectivity,
  })
  const [ui, setUi] = useState({ archiveFilter: "active" as ArchiveFilter, wsExpanded: true, visibleLimit: 6, spinning: false, rename: null as { id: string; draft: string } | null, confirm: null as ConfirmModal | null, confirmBusy: false })
  const patchUi = (p: Partial<typeof ui>) => setUi((prev) => ({ ...prev, ...p }))
  const renameIme = useImeGuard()
  const attention = useSessionAttention({ sessions, activeSessionId, activeSessionBusy, activePendingApprovalCount, activePendingQuestionCount })
  const routingMap = useMemo(() => computeSessionRoutingMap({ workspacePath, harnessOverview, agents: agentsSnapshot, pendingDecisions, workspaceSummaries: workspaceInboxSummaries }), [workspacePath, harnessOverview, agentsSnapshot, pendingDecisions, workspaceInboxSummaries])

  useEffect(() => { setUi((p) => ({ ...p, visibleLimit: 6, rename: null, confirm: null })) }, [workspacePath])

  const unnamedTitle = t("sidebar.unnamedSession")
  const filteredSessions = useMemo(() => sessions.filter((s) => {
    const archived = Boolean(s.archived)
    return !((ui.archiveFilter === "active" && archived) || (ui.archiveFilter === "archived" && !archived))
  }), [sessions, ui.archiveFilter])

  const pinned = useMemo(() => buildThreaded(filteredSessions.filter((s) => s.pinned && !s.archived)), [filteredSessions])
  const regular = useMemo(() => buildThreaded(filteredSessions.filter((s) => !s.pinned || s.archived)), [filteredSessions])
  const visibleRegular = regular.slice(0, ui.visibleLimit)
  const hiddenCount = Math.max(0, regular.length - visibleRegular.length)

  const orderedWorkspaces = useMemo(() => {
    const base: SessionSnapshot[] = workspaces.length > 0 ? [...workspaces] : [{ workspace: workspacePath || "", workspaceName, mode: "standard", busy: false, configured: true, provider: "", protocol: "", model: "", contextTokens: 0, contextLimit: 128000, modifiedFiles: [], mcpServers: [], pendingApprovals: [] }]
    return base.sort((a, b) => (a.sourceType === "ssh" ? 1 : 0) - (b.sourceType === "ssh" ? 1 : 0) || (a.workspaceName || a.workspace || "").localeCompare(b.workspaceName || b.workspace || "", "zh-Hans-CN", { sensitivity: "base" }))
  }, [workspaces, workspacePath, workspaceName])

  const basenameCounts = useMemo(() => {
    const counts = new Map<string, number>()
    for (const w of orderedWorkspaces) {
      const base = (w.workspaceName || workspaceBasename(w.workspace) || "").trim().toLowerCase()
      if (base) counts.set(base, (counts.get(base) ?? 0) + 1)
    }
    return counts
  }, [orderedWorkspaces])

  const triggerRefresh = () => {
    patchUi({ spinning: true })
    onRefresh()
    window.setTimeout(() => patchUi({ spinning: false }), 600)
  }
  const submitRename = async () => {
    const cur = ui.rename
    patchUi({ rename: null })
    if (cur?.draft.trim()) await onRenameSession(cur.id, cur.draft.trim())
  }
  const handleConfirm = async () => {
    if (!ui.confirm || ui.confirmBusy) return
    patchUi({ confirmBusy: true })
    try {
      await (ui.confirm.kind === "deleteSession" ? onDeleteSession(ui.confirm.sessionId) : onRemoveWorkspace(ui.confirm.path))
      patchUi({ confirm: null })
    } finally { patchUi({ confirmBusy: false }) }
  }

  const isPrimaryNavPaneActive = activePrimaryPane !== undefined
    ? Boolean(activePrimaryPane)
    : isPrimaryNavPane(activePaneKind ? { kind: activePaneKind } : null)

  const renderSessionRow = (s: SessionListItem, depth = 0) => {
    const isActiveNav = activeSessionId === s.sessionId && navPage === "workbench" && !isPrimaryNavPaneActive
    const title = sanitizeSessionTitle(s.summary, s.sessionId, unnamedTitle)
    const isRenaming = ui.rename?.id === s.sessionId
    const level = attention.getLevel(s)
    const route = routingMap[s.sessionId]
    const startRename = () => patchUi({ rename: { id: s.sessionId, draft: title === unnamedTitle ? "" : title } })
    const item = (Icon: typeof Pin, key: string, onSelect: () => void, cls = "text-[var(--ai4j-text-dim)]", variant?: "destructive") => (
      <DropdownMenuItem variant={variant} onSelect={onSelect}><Icon className={cn("h-3.5 w-3.5", cls)} /><span>{t(key)}</span></DropdownMenuItem>
    )
    return (
      <div key={s.sessionId} data-active={isActiveNav ? "true" : undefined} className={cn("group relative flex min-h-8 items-center gap-1.5 rounded-lg px-2.5 py-1.5 text-[13px] transition-colors", depth === 1 && "ml-3.5 border-l border-[var(--ai4j-border-default)] pl-2", depth >= 2 && "ml-6 border-l border-[var(--ai4j-border-default)] pl-2", isActiveNav ? NAV_ACTIVE : s.archived ? "text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-subtle)]" : NAV_IDLE)}>
        <SessionStructureIcon isForked={depth > 0 || Boolean(s.parentSessionId)} pinned={s.pinned} archived={s.archived} />
        {isRenaming ? (
          <input type="text" autoFocus value={ui.rename!.draft} onChange={(e) => patchUi({ rename: { id: s.sessionId, draft: e.target.value } })} {...renameIme.compositionProps} onBlur={() => void submitRename()} onKeyDown={(e) => {
            if (renameIme.shouldIgnoreKeyDown(e)) return
            if (e.key === "Enter") void submitRename()
            if (e.key === "Escape") patchUi({ rename: null })
          }} className="min-w-0 flex-1 rounded bg-[var(--ai4j-surface-0)] px-1.5 py-0.5 text-[13px] text-[var(--ai4j-text-primary)] ring-1 ring-[var(--ai4j-accent)] focus:outline-none" />
        ) : (
          <>
            <button type="button" title={`${title}${s.model ? ` ${s.model}` : ""}`} onClick={() => {
              attention.markRead(s.sessionId, s.updatedAt)
              onResumeSession(s.sessionId)
            }} onDoubleClick={(e) => {
              e.stopPropagation()
              startRename()
            }} className="flex min-w-0 flex-1 items-center justify-between gap-2 text-left cursor-pointer">
              <span className="min-w-0 flex-1 truncate">{title}</span>
              <SessionRowStatus sessionId={s.sessionId} level={level} route={route} updatedAt={s.updatedAt} />
            </button>
            <DropdownMenu>
              <DropdownMenuTrigger asChild><button type="button" aria-label={t("sidebar.sessionActions")} onClick={(e) => e.stopPropagation()} className="hidden shrink-0 rounded-md p-0.5 text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] group-hover:inline-flex group-focus-within:inline-flex focus-visible:inline-flex data-[state=open]:inline-flex data-[state=open]:bg-[var(--ai4j-alpha-soft)] cursor-pointer"><MoreHorizontal className="h-3.5 w-3.5" /></button></DropdownMenuTrigger>
              <DropdownMenuContent align="end" className="w-44">
                {!s.archived && item(s.pinned ? PinOff : Pin, s.pinned ? "sidebar.unpinSession" : "sidebar.pinSession", () => void onPinSession(s.sessionId, !s.pinned))}
                {item(Edit3, "sidebar.rename", startRename)}
                {item(PenLine, "sidebar.aiTitle", () => void onAutoTitleSession(s.sessionId), "text-[var(--ai4j-accent)]")}
                <DropdownMenuSeparator />
                {item(Copy, "sidebar.copySessionId", () => onCopySessionId(s.sessionId))}
                {item(s.archived ? ArchiveRestore : Archive, s.archived ? "sidebar.unarchiveSession" : "sidebar.archiveSession", () => void onArchiveSession(s.sessionId, !s.archived))}
                <DropdownMenuSeparator />
                {item(Trash2, "sidebar.deleteSession", () => patchUi({ confirm: { kind: "deleteSession", sessionId: s.sessionId, title } }), "", "destructive")}
              </DropdownMenuContent>
            </DropdownMenu>
          </>
        )}
      </div>
    )
  }

  const isMac = isMacPlatform()
  const macTauri = isMacTauriDesktop()
  const newShortcut = isMac ? "⌘⇧N" : "Ctrl+Shift+N"
  const searchShortcut = formatSearchShortcut(isMac)
  const searchLabel = `${t("common.search")} (${searchShortcut})`
  const isRemoveWs = ui.confirm?.kind === "removeWorkspace"
  const handleTopSearch = () => {
    onOpenCommandPalette?.()
  }
  const resolvedNeedsYouCount = needsYouCount ?? (pendingDecisions.length + activePendingApprovalCount + activePendingQuestionCount)
  const isPaneOpen = (kind: PaneKind) => activePaneKind === kind || splitPaneKind === kind
  const primaryNavItems = [
    { key: "needs-you", testId: "nav-needs-you", label: t("panes.needsYou"), Icon: BellDot, active: navPage === "inbox" || (activePrimaryPane !== undefined ? activePrimaryPane?.kind === "needs-you" : isPaneOpen("needs-you")), shortcut: undefined as string | undefined, badgeCount: resolvedNeedsYouCount, dot: false, title: undefined as string | undefined, onClick: () => (onOpenNeedsYou ? onOpenNeedsYou() : onSelectNav("inbox")) },
    { key: "knowledge", testId: "nav-utility-knowledge", label: t("knowledge.navTitle"), Icon: BookOpen, active: navPage === "knowledge" || (activePrimaryPane !== undefined ? activePrimaryPane?.kind === "knowledge" : isPaneOpen("knowledge")), shortcut: undefined as string | undefined, badgeCount: 0, dot: knowledgeDirtyCount > 0, title: undefined as string | undefined, onClick: () => onSelectNav("knowledge") },
    { key: "capabilities", testId: "nav-utility-capabilities", label: t("iceberg.navCapabilities"), Icon: Puzzle, active: navPage === "plugins" || (activePrimaryPane !== undefined ? activePrimaryPane?.kind === "sandbox-plugin" && !activePrimaryPane.pluginId : isPaneOpen("sandbox-plugin")), shortcut: undefined as string | undefined, badgeCount: 0, dot: false, title: `${t("sidebar.pluginsAndSkills")}${enabledPluginCount > 0 ? ` (${enabledPluginCount})` : ""}`, onClick: () => onSelectNav("plugins") },
  ]
  const topNavItems = open
    ? primaryNavItems
    : [
        { key: "search", testId: "nav-sidebar-search", label: t("common.search"), Icon: Search, active: false, shortcut: searchShortcut, badgeCount: 0, dot: false, title: undefined as string | undefined, onClick: handleTopSearch },
        ...primaryNavItems,
      ]

  return (
    <aside data-window-chrome="true" data-collapsed={!open ? "true" : "false"} style={{ width: open ? width : getCollapsedSidebarWidth() }} className={cn("flex h-full shrink-0 flex-col overflow-hidden border-r border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]", dragging && "select-none")}>
      {macTauri && <div data-macos-titlebar-inset="true" data-tauri-drag-region onMouseDown={handleTitlebarMouseDown} className="h-9 w-full shrink-0 select-none" />}
      <div data-tauri-drag-region onMouseDown={handleTitlebarMouseDown} className={cn("flex shrink-0 select-none items-center", macTauri ? "h-10" : "h-12", open ? "justify-between px-3.5" : "justify-center px-2")}>
        {open ? (
          <>
            <button type="button" onClick={onNewSession} className="flex min-w-0 items-center gap-2 overflow-hidden whitespace-nowrap text-left cursor-pointer">{brandSlot}</button>
            <div className="flex shrink-0 items-center gap-0.5">
              <Tip content={t("common.search")} shortcut={searchShortcut} side="bottom">
                <button type="button" data-testid="nav-sidebar-search" aria-label={searchLabel} onClick={handleTopSearch} className="shrink-0 rounded-lg p-1.5 text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"><Search className="h-4 w-4" /></button>
              </Tip>
              <Tip content={t("sidebar.collapseSidebar")} side="right">
                <button type="button" onClick={onToggleOpen} aria-label={t("sidebar.collapseSidebar")} className="shrink-0 rounded-lg p-1.5 text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"><PanelLeftClose className="h-4 w-4" /></button>
              </Tip>
            </div>
          </>
        ) : (
          <Tip content={t("sidebar.expandSidebar")} side="right">
            <button type="button" onClick={onToggleOpen} aria-label={t("sidebar.expandSidebar")} className="group relative flex h-9 w-9 items-center justify-center rounded-xl transition-colors hover:bg-[var(--ai4j-alpha-soft)] cursor-pointer">
              <span className="transition-opacity duration-150 group-hover:opacity-0">{brandMarkOnly}</span>
              <PanelLeftOpen className="absolute h-4 w-4 text-[var(--ai4j-text-primary)] opacity-0 transition-opacity duration-150 group-hover:opacity-100" />
            </button>
          </Tip>
        )}
      </div>

      <div className={cn("shrink-0 pb-0.5", open ? "px-2.5" : "flex flex-col items-center px-2")}>
        <Tip content={t("sidebar.newSession")} shortcut={newShortcut} side="right" disabled={open}>
          <button
            type="button"
            aria-label={t("sidebar.newSession")}
            onClick={onNewSession}
            className={cn(
              "group flex items-center overflow-hidden rounded-lg text-[length:var(--ai4j-font-size-body)] font-medium text-[var(--ai4j-text-primary)] transition-colors hover:bg-[var(--ai4j-alpha-subtle)] cursor-pointer",
              open ? "h-[var(--ai4j-control-h)] w-full justify-between px-2.5" : "h-9 w-9 justify-center px-0",
            )}
          >
            <span className="flex min-w-0 items-center gap-2.5 whitespace-nowrap"><SquarePen className="h-4 w-4 shrink-0 text-[var(--ai4j-text-muted)]" />{open && <span className="truncate">{t("sidebar.newSession")}</span>}</span>
            {open && <kbd className="shrink-0 font-mono text-xs font-normal text-[var(--ai4j-text-muted)] opacity-0 transition-opacity group-hover:opacity-100 group-focus-visible:opacity-100">{newShortcut}</kbd>}
          </button>
        </Tip>
      </div>
      {!open && <div className="mx-auto my-1 h-px w-6 bg-[var(--ai4j-border-subtle)]" />}

      <nav className={cn("shrink-0", open ? "space-y-0.5 px-2.5 pb-2" : "flex flex-1 flex-col items-center gap-1 px-2 pt-1")}>
        {topNavItems.map(({ key, testId, label, Icon, active, shortcut, badgeCount, dot, title, onClick }) => (
          <Tip key={key} content={label} shortcut={shortcut} side="right" disabled={open}>
            <button type="button" data-testid={testId} data-active={active ? "true" : undefined} aria-label={shortcut ? `${label} (${shortcut})` : label} title={open ? title : undefined} onClick={onClick} className={navRowCls(open, active)}>
              <Icon className="h-4 w-4 shrink-0 text-[var(--ai4j-text-muted)]" />
              {open && <span className="min-w-0 flex-1 truncate whitespace-nowrap text-left">{label}</span>}
              {open && badgeCount > 0 && <span data-testid={`${testId}-badge`} className="shrink-0 rounded-full bg-amber-500/15 px-1.5 py-0.5 font-mono text-xs font-medium tabular-nums text-amber-700 dark:text-amber-300">{badgeCount}</span>}
              {!open && badgeCount > 0 && <span data-testid={`${testId}-badge`} className="absolute top-1.5 right-1.5 h-2 w-2 rounded-full bg-amber-500" />}
              {dot && <span className={cn("h-1.5 w-1.5 shrink-0 rounded-full bg-amber-500", !open && "absolute top-1.5 right-1.5")} />}
            </button>
          </Tip>
        ))}
        {open && pluginMainPanels.map((panel) => {
          const panelActive = navPage === `plugin:${panel.key}` || activePrimaryPane?.id === `plugin:${panel.key}`
          return <button key={`plugin-nav:${panel.key}`} type="button" data-active={panelActive ? "true" : undefined} onClick={() => onSelectNav(`plugin:${panel.key}`)} className={navRowCls(true, panelActive)}><Puzzle className="h-4 w-4 shrink-0 text-[var(--ai4j-text-muted)]" /><span className="min-w-0 flex-1 truncate whitespace-nowrap text-left">{panel.title}</span></button>
        })}
      </nav>

      {open && (
        <div className="mt-1 flex min-h-0 flex-1 flex-col pt-2">
          <div className="flex items-center justify-between gap-1 px-[var(--ai4j-space-md)] pb-1.5">
            <span className="px-1 text-[13px] font-medium whitespace-nowrap text-[var(--ai4j-text-muted)]">{t("sidebar.workspaces")}</span>
            <div data-testid="sidebar-workspace-toolbar" className="flex items-center gap-0.5">
              <Tip content={t("sidebar.createWorkspace")}>
                <button type="button" data-testid="sidebar-create-workspace" aria-label={t("sidebar.createWorkspace")} onClick={onOpenCreateWorkspace} className={TB_BTN}>
                  <FolderPlus className="h-3.5 w-3.5" />
                </button>
              </Tip>
              <DropdownMenu>
                <Tip content={t("sidebar.workspaceActions")}>
                  <DropdownMenuTrigger asChild>
                    <button
                      type="button"
                      data-testid="sidebar-workspace-more"
                      aria-label={t("sidebar.workspaceActions")}
                      className={cn(
                        "relative rounded-md p-1 transition-colors cursor-pointer",
                        ui.archiveFilter !== "active"
                          ? "bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]"
                          : "text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
                      )}
                    >
                      <MoreHorizontal className="h-3.5 w-3.5" />
                      {ui.archiveFilter !== "active" && (
                        <span data-testid="sidebar-archive-filter-dot" className="absolute top-0.5 right-0.5 h-1.5 w-1.5 rounded-full bg-[var(--ai4j-accent)]" />
                      )}
                    </button>
                  </DropdownMenuTrigger>
                </Tip>
                <DropdownMenuContent align="end" className="w-40">
                  {([["active", "sidebar.hideArchived"], ["all", "sidebar.showAll"], ["archived", "sidebar.onlyArchived"]] as const).map(([val, key]) => (
                    <DropdownMenuItem key={val} data-testid={`sidebar-filter-${val}`} onSelect={() => patchUi({ archiveFilter: val })}>
                      <span className="flex-1">{t(key)}</span>
                      {ui.archiveFilter === val && <Check className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />}
                    </DropdownMenuItem>
                  ))}
                  <DropdownMenuSeparator />
                  <DropdownMenuItem data-testid="sidebar-refresh-sessions" onSelect={triggerRefresh}>
                    <RefreshCw className={cn("h-3.5 w-3.5 text-[var(--ai4j-text-dim)]", ui.spinning && "animate-spin text-[var(--ai4j-accent)]")} />
                    <span>{t("sidebar.refreshSessions")}</span>
                  </DropdownMenuItem>
                </DropdownMenuContent>
              </DropdownMenu>
            </div>
          </div>
          <div className="ai4j-scroll-fade-b min-h-0 flex-1 space-y-0.5 overflow-y-auto px-2 pb-5 [scrollbar-color:transparent_transparent] hover:[scrollbar-color:rgba(161,161,170,0.35)_transparent] [scrollbar-width:thin]">
            {orderedWorkspaces.map((w) => {
              const active = workspacePath && w.workspace ? w.workspace.toLowerCase() === workspacePath.toLowerCase() : Boolean(w.workspaceName && w.workspaceName === workspaceName)
              const expanded = active && ui.wsExpanded
              const displayName = isNoProjectWorkspace(w.workspace) ? t("workspacePicker.noProject") : resolveDisplayWorkspaceName(w.workspaceName || workspaceName, t("appWave3.defaultWorkspace"))
              const switching = Boolean(switchingWorkspacePath && w.workspace && switchingWorkspacePath.toLowerCase() === w.workspace.toLowerCase())
              const wsSummary = workspaceInboxSummaries.find((sm) => sm.workspacePath && w.workspace && matchesWorkspacePath(sm.workspacePath, w.workspace))
              const wsRunning = Boolean(w.busy) || Boolean(wsSummary?.runningTaskCount) || (active && (activeSessionBusy || sessions.some((s) => Boolean(s.running) || s.status === "running")))
              const binding = resolveWorkspaceBinding(w.workspace, projectBindings)
              const remoteBound = isRemoteBoundWorkspace(w, projectBindings)
              const centerDisconnected = Boolean(remoteBound && binding?.centerId && centerConnectivity[binding.centerId] === "disconnected")
              const scopeKey = buildProjectScopeKey({ centerId: binding?.centerId, tenantId: binding?.tenantId, projectId: binding?.projectId, workspacePath: w.workspace || displayName })
              const hasDuplicateName = (basenameCounts.get((w.workspaceName || workspaceBasename(w.workspace) || "").trim().toLowerCase()) ?? 0) > 1
              const qualifier = hasDuplicateName ? (remoteBound ? (binding?.centerName || binding?.centerId || "") : t("centerW08.sidebar.localQualifier")) : ""
              const meta = !remoteBound && w.sourceType ? SOURCE_META[w.sourceType] : undefined
              const WsIcon = remoteBound ? Cloud : (meta?.Icon ?? (expanded ? FolderOpen : Folder))
              const rowTitle = [binding?.centerName || binding?.centerId, w.sourceUrl || w.workspace || displayName].filter(Boolean).join(" · ")
              return (
                <div key={scopeKey} data-project-scope-key={scopeKey} data-workspace-remote={remoteBound ? "true" : "false"}>
                  <div className={cn("group flex min-h-8 items-center gap-1 rounded-lg px-1.5 py-1 text-[13px] transition-colors", active ? "font-medium text-[var(--ai4j-text-primary)] hover:bg-[var(--ai4j-alpha-subtle)]" : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]")}>
                    <button type="button" disabled={Boolean(switchingWorkspacePath)} title={rowTitle} onClick={() => {
                      if (active) setUi((p) => ({ ...p, wsExpanded: !p.wsExpanded }))
                      else if (w.workspace) {
                        patchUi({ wsExpanded: true })
                        onSwitchWorkspace(w.workspace)
                      }
                    }} className="flex min-w-0 flex-1 items-center gap-1.5 text-left disabled:opacity-65 cursor-pointer">
                      {switching ? <Loader2 className="h-3.5 w-3.5 shrink-0 animate-spin text-[var(--ai4j-accent)]" /> : expanded ? <ChevronDown className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" /> : <ChevronRight className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />}
                      <WsIcon className={cn("h-3.5 w-3.5 shrink-0", remoteBound || meta ? "text-[var(--ai4j-text-muted)]" : expanded ? "text-[var(--ai4j-text-secondary)]" : "text-[var(--ai4j-text-dim)]")} />
                      <span className="truncate">{displayName}</span>
                      {qualifier && <span data-testid="sidebar-workspace-qualifier" className="shrink-0 truncate max-w-[72px] text-xs text-[var(--ai4j-text-dim)]">{qualifier}</span>}
                      <WorkspaceAttentionIndicator summary={active ? attention.workspaceSummary : null} fallbackRunning={wsRunning} expanded={expanded} />
                      {remoteBound && <span data-testid="sidebar-remote-center-badge" className="shrink-0 rounded-[var(--ai4j-radius-xs)] bg-[var(--ai4j-accent-soft)] px-1.5 py-0.5 text-xs font-medium text-[var(--ai4j-accent-text)]">{t("centerW08.sidebar.remoteBadge")}</span>}
                      {centerDisconnected && <span data-testid="sidebar-center-disconnected" className="shrink-0 rounded-[var(--ai4j-radius-xs)] bg-[var(--ai4j-danger-soft)] px-1.5 py-0.5 text-xs font-medium text-[var(--ai4j-danger)]">{t("centerW08.sidebar.centerDisconnected")}</span>}
                      {meta && <span className={cn("shrink-0 rounded px-1 py-0.5", meta.tagCls)}>{meta.literal ?? t(meta.labelKey!)}</span>}
                    </button>
                    <WorkspaceRowActions workspace={w} displayName={displayName} active={active} onNewSession={onNewSession} onEditWorkspace={onEditWorkspace} onRequestRemove={(target) => patchUi({ confirm: { kind: "removeWorkspace", ...target } })} />
                  </div>
                  {expanded && (
                    <div className="mt-0.5 mb-1 space-y-0.5 pl-2.5">
                      {filteredSessions.length === 0 ? <div className="px-2.5 py-3 text-center text-[13px] text-[var(--ai4j-text-dim)]">{sessionsLoading ? t("sidebar.loadingSessions") : ui.archiveFilter === "archived" ? t("sidebar.noArchivedSessions") : t("sidebar.noHistorySessions")}</div> : (
                        <>
                          {pinned.map((row) => renderSessionRow(row.session, row.depth))}
                          {pinned.length > 0 && visibleRegular.length > 0 && <div className="mx-2 my-1 h-px bg-[var(--ai4j-border-subtle)]" />}
                          {visibleRegular.map((row) => renderSessionRow(row.session, row.depth))}
                          {hiddenCount > 0 && <button type="button" onClick={() => setUi((p) => ({ ...p, visibleLimit: p.visibleLimit + 10 }))} className={LINK_BTN}>{t("sidebar.showMoreSessions", { count: hiddenCount })}</button>}
                          {ui.visibleLimit > 6 && regular.length > 6 && hiddenCount === 0 && <button type="button" onClick={() => patchUi({ visibleLimit: 6 })} className={LINK_BTN}>{t("sidebar.collapseHistory")}</button>}
                        </>
                      )}
                    </div>
                  )}
                </div>
              )
            })}
          </div>
        </div>
      )}

      <div className={cn("flex shrink-0 flex-col", open ? "gap-1 px-2.5 py-2.5" : "items-center gap-1 px-2 py-2")}>
        {open && !connected && (authMismatch ? (
          onRecoverAuthMismatch ? (
            <button type="button" data-testid="sidebar-daemon-auth-mismatch" onClick={onRecoverAuthMismatch} className="flex w-full cursor-pointer items-center gap-1.5 rounded-lg bg-[var(--ai4j-danger-soft)] px-2.5 py-1.5 text-left text-[13px] font-medium text-[var(--ai4j-danger)] transition-opacity hover:opacity-90"><AlertTriangle className="h-3.5 w-3.5 shrink-0" /><span className="truncate">{t("sidebar.daemonAuthMismatch")}</span></button>
          ) : (
            <div data-testid="sidebar-daemon-auth-mismatch" className="flex items-center gap-1.5 rounded-lg bg-[var(--ai4j-danger-soft)] px-2.5 py-1.5 text-[13px] font-medium text-[var(--ai4j-danger)]"><AlertTriangle className="h-3.5 w-3.5 shrink-0" /><span className="truncate">{t("sidebar.daemonAuthMismatch")}</span></div>
          )
        ) : (
          <div data-testid="sidebar-daemon-disconnected" className="flex items-center gap-1.5 rounded-lg bg-amber-500/12 px-2.5 py-1.5 text-[13px] font-medium text-amber-700 dark:text-amber-300"><AlertTriangle className="h-3.5 w-3.5 shrink-0" /><span className="truncate">{t("sidebar.daemonReconnecting")}</span></div>
        ))}
        <div className={cn(open ? "flex items-center gap-1" : "flex flex-col items-center gap-1")}>
          {!open && showMobileQuickPair && (
            <MobileQuickPairPopover
              daemonClient={daemonClient}
              connected={connected}
              sidebarOpen={false}
              onOpenRemoteSettings={() => (onOpenRemoteSettings ? onOpenRemoteSettings() : onSelectNav("settings"))}
              onToast={onToast}
            />
          )}
          <Tip content={!connected ? t(authMismatch ? "sidebar.daemonAuthMismatch" : "sidebar.daemonReconnecting") : t("iceberg.navSettings")} side="right" disabled={open}>
            <button type="button" data-testid="nav-utility-settings" aria-label={t("iceberg.navSettings")} onClick={() => onSelectNav("settings")} className={cn(navRowCls(open, settingsOpen || navPage === "settings"), open && "min-w-0 flex-1")}>
              <Settings className="h-4 w-4 shrink-0 text-[var(--ai4j-text-muted)]" />
              {open && <span className="min-w-0 flex-1 truncate whitespace-nowrap text-left">{t("iceberg.navSettings")}</span>}
              {!open && !connected && <span data-testid={authMismatch ? "sidebar-daemon-auth-mismatch" : "sidebar-daemon-disconnected"} className={cn("absolute right-1.5 bottom-1.5 h-2 w-2 rounded-full ring-2 ring-[var(--ai4j-surface-1)]", authMismatch ? "bg-rose-500" : "bg-amber-500")} />}
            </button>
          </Tip>
          {open && showMobileQuickPair && (
            <MobileQuickPairPopover
              daemonClient={daemonClient}
              connected={connected}
              sidebarOpen={true}
              onOpenRemoteSettings={() => (onOpenRemoteSettings ? onOpenRemoteSettings() : onSelectNav("settings"))}
              onToast={onToast}
            />
          )}
        </div>
      </div>

      <Dialog open={Boolean(ui.confirm)} onOpenChange={(next) => { if (!next && !ui.confirmBusy) patchUi({ confirm: null }) }}>
        <DialogContent className={isRemoveWs ? "max-w-[420px]" : "max-w-[400px]"}>
          <DialogHeader>
            <div className="mb-1.5 flex items-center gap-2.5"><div className="flex h-9 w-9 shrink-0 items-center justify-center rounded-xl bg-[var(--ai4j-danger-soft)] text-[var(--ai4j-danger)]">{isRemoveWs ? <Folder className="h-4.5 w-4.5" /> : <Trash2 className="h-4.5 w-4.5" />}</div><DialogTitle>{t(isRemoveWs ? "sidebar.confirmRemoveWorkspace" : "sidebar.confirmDeleteSession")}</DialogTitle></div>
            <DialogDescription>{t(isRemoveWs ? "sidebar.removeWorkspaceDesc" : "sidebar.deleteSessionDesc")}</DialogDescription>
          </DialogHeader>
          {ui.confirm && <div className="mt-3 space-y-0.5 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-3 py-2 text-[13px]"><div className="truncate font-medium text-[var(--ai4j-text-primary)]">{ui.confirm.kind === "removeWorkspace" ? ui.confirm.name : ui.confirm.title}</div>{ui.confirm.kind === "removeWorkspace" && <div className="truncate font-mono text-[var(--ai4j-text-muted)]">{ui.confirm.path}</div>}</div>}
          <DialogFooter>
            <Button type="button" variant="outline" size="sm" disabled={ui.confirmBusy} onClick={() => patchUi({ confirm: null })}>{t("common.cancel")}</Button>
            <Button type="button" variant="destructive" size="sm" disabled={ui.confirmBusy} onClick={() => void handleConfirm()}>{ui.confirmBusy && <Loader2 className="h-3.5 w-3.5 animate-spin" />}<span>{t(isRemoveWs ? "common.confirmRemove" : "sidebar.confirmDeleteSession")}</span></Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </aside>
  )
})

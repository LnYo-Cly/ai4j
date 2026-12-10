import {
  AlertTriangle, Archive, ArchiveRestore, BookOpen, Check, ChevronDown, ChevronRight, Cloud, Copy, Edit3,
  Folder, FolderOpen, FolderPlus, GitBranch, Loader2, MoreHorizontal, PanelLeftClose, PanelLeftOpen,
  Pin, PinOff, Plus, Puzzle, RefreshCw, Search, Server, Settings, SlidersHorizontal, Sparkles, Trash2, Upload, X,
} from "lucide-react"
import { useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import { Button } from "@/components/ui/button"
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog"
import { DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuSeparator, DropdownMenuTrigger } from "@/components/ui/dropdown-menu"
import { HighlightText } from "@/components/ui/marker"
import { Tip } from "@/components/ui/tooltip"
import { getCollapsedSidebarWidth, handleTitlebarMouseDown, isMacPlatform, isMacTauriDesktop } from "@/components/WindowControls"
import { SessionAttentionDot, SessionAttentionMeta, WorkspaceAttentionIndicator } from "@/components/workbench/SessionAttentionBadge"
import { WorkspaceRowActions } from "@/components/workbench/WorkspaceRowActions"
import { useImeGuard } from "@/hooks/useImeGuard"
import { useSessionAttention } from "@/hooks/useSessionAttention"
import { isNoProjectWorkspace, resolveDisplayWorkspaceName, sanitizeSessionTitle } from "@/lib/sessionTitle"
import { cn } from "@/lib/utils"
import { matchesWorkspacePath } from "@/lib/workbenchOverview"
import { computeSessionRoutingMap } from "@/lib/workerRouting"
import type { KeyedSlotEntry } from "@/slots/UiSlotRegistry"
import type { AgentsSnapshot, HarnessOverview, NavPage, SessionListItem, SessionSnapshot, WorkbenchTab } from "@/types"
import type { IcebergInboxItem, IcebergWorkspaceInboxSummary } from "@/types/iceberg"

export interface LeftSidebarProps {
  open: boolean; width?: number; dragging?: boolean; onToggleOpen: () => void
  brandSlot: React.ReactNode; brandMarkOnly: React.ReactNode
  navPage: NavPage; workbenchTab?: WorkbenchTab; onSelectNav: (page: NavPage, tab?: WorkbenchTab) => void
  pluginMainPanels: KeyedSlotEntry[]; enabledPluginCount?: number; harnessAlertCount?: number; knowledgeDirtyCount?: number
  workspaceName: string; workspacePath?: string | null; switchingWorkspacePath?: string | null
  workspaces: SessionSnapshot[]; sessions: SessionListItem[]; sessionsLoading?: boolean
  activeSessionId: string | null; activeSessionBusy: boolean; activePendingApprovalCount: number; activePendingQuestionCount: number
  harnessOverview?: HarnessOverview | null; agentsSnapshot?: AgentsSnapshot | null
  pendingDecisions?: IcebergInboxItem[]; workspaceInboxSummaries?: IcebergWorkspaceInboxSummary[]
  connected: boolean; theme?: "light" | "dark"; onToggleTheme?: () => void; onOpenCommandPalette?: () => void
  onNewSession: () => void; onRefresh: () => void; onSwitchWorkspace: (path: string) => void
  onOpenCreateWorkspace: () => void; onEditWorkspace?: (workspace: SessionSnapshot) => void
  onRemoveWorkspace: (path: string) => Promise<void>; onResumeSession: (sessionId: string) => void
  onRenameSession: (sessionId: string, title: string) => Promise<void>; onPinSession: (sessionId: string, pinned: boolean) => Promise<void>
  onArchiveSession: (sessionId: string, archived: boolean) => Promise<void>; onAutoTitleSession: (sessionId: string) => Promise<void>
  onDeleteSession: (sessionId: string) => Promise<void>; onCopySessionId: (sessionId: string) => void
}

type ArchiveFilter = "active" | "all" | "archived"
type ConfirmModal = { kind: "deleteSession"; sessionId: string; title: string } | { kind: "removeWorkspace"; path: string; name: string }

const NAV_ACTIVE_CLS = "bg-[var(--ai4j-alpha-soft)] font-medium text-[var(--ai4j-text-primary)]"
const NAV_IDLE_CLS = "text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]"
const TOOLBAR_BTN_CLS = "rounded-md p-1 text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
const LINK_BTN_CLS = "w-full rounded-lg px-2.5 py-1 text-left text-[11.5px] text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
const navRowCls = (open: boolean, active: boolean) => cn(
  "relative flex items-center overflow-hidden rounded-xl text-[length:var(--ai4j-font-size-body)] transition-colors active:scale-[0.98] cursor-pointer",
  open ? "h-[var(--ai4j-control-h)] w-full gap-2.5 px-2.5" : "h-9 w-9 justify-center",
  active ? NAV_ACTIVE_CLS : NAV_IDLE_CLS,
)

const SOURCE_META: Record<string, { Icon: typeof Server; iconCls: string; tagCls: string; labelKey?: string; literal?: string }> = {
  ssh: { Icon: Server, iconCls: "text-emerald-500", tagCls: "bg-emerald-500/12 font-mono text-[9.5px] font-semibold text-emerald-600 dark:text-emerald-400", literal: "SSH" },
  github: { Icon: GitBranch, iconCls: "text-violet-500", tagCls: "bg-violet-500/12 text-[9px] font-medium text-violet-600 dark:text-violet-400", labelKey: "sidebar.tagGit" },
  cloud: { Icon: Cloud, iconCls: "text-sky-500", tagCls: "bg-sky-500/12 text-[9px] font-medium text-sky-600 dark:text-sky-400", labelKey: "sidebar.tagCloud" },
  upload: { Icon: Upload, iconCls: "text-amber-500", tagCls: "bg-amber-500/12 text-[9px] font-medium text-amber-600 dark:text-amber-400", labelKey: "sidebar.tagUpload" },
  center: { Icon: Cloud, iconCls: "text-sky-500", tagCls: "bg-sky-500/12 text-[9px] font-medium text-sky-600 dark:text-sky-400", labelKey: "center.remoteCenterBadge" },
  remote: { Icon: Cloud, iconCls: "text-sky-500", tagCls: "bg-sky-500/12 text-[9px] font-medium text-sky-600 dark:text-sky-400", labelKey: "center.remoteCenterBadge" },
}

function buildThreadedSessions(list: SessionListItem[]): Array<{ session: SessionListItem; depth: number }> {
  if (!list.length) return []
  const byId = new Set(list.map((s) => s.sessionId))
  const children = new Map<string, SessionListItem[]>()
  const roots: SessionListItem[] = []
  for (const s of list) {
    const pid = s.parentSessionId?.trim()
    if (pid && pid !== s.sessionId && byId.has(pid)) (children.get(pid) ?? children.set(pid, []).get(pid)!).push(s)
    else roots.push(s)
  }
  const out: Array<{ session: SessionListItem; depth: number }> = []
  const visited = new Set<string>()
  const visit = (item: SessionListItem, depth: number) => {
    if (visited.has(item.sessionId)) return
    visited.add(item.sessionId)
    out.push({ session: item, depth })
    for (const kid of children.get(item.sessionId) ?? []) visit(kid, Math.min(depth + 1, 2))
  }
  for (const root of roots) visit(root, 0)
  for (const s of list) if (!visited.has(s.sessionId)) visit(s, 0)
  return out
}

export function LeftSidebar(props: LeftSidebarProps) {
  const {
    open, width = 252, dragging = false, onToggleOpen, brandSlot, brandMarkOnly, navPage, onSelectNav,
    pluginMainPanels, enabledPluginCount = 0, knowledgeDirtyCount = 0, workspaceName, workspacePath,
    switchingWorkspacePath = null, workspaces, sessions, sessionsLoading = false, activeSessionId,
    activeSessionBusy, activePendingApprovalCount, activePendingQuestionCount,
    harnessOverview = null, agentsSnapshot = null, pendingDecisions = [], workspaceInboxSummaries = [], connected,
    onOpenCommandPalette, onNewSession, onRefresh, onSwitchWorkspace, onOpenCreateWorkspace, onEditWorkspace,
    onRemoveWorkspace, onResumeSession, onRenameSession, onPinSession, onArchiveSession,
    onAutoTitleSession, onDeleteSession, onCopySessionId,
  } = props
  const { t } = useTranslation()

  const [searchOpen, setSearchOpen] = useState(false)
  const [searchQuery, setSearchQuery] = useState("")
  const [archiveFilter, setArchiveFilter] = useState<ArchiveFilter>("active")
  const [workspaceExpanded, setWorkspaceExpanded] = useState(true)
  const [visibleLimit, setVisibleLimit] = useState(6)
  const [refreshSpinning, setRefreshSpinning] = useState(false)
  const [renameState, setRenameState] = useState<{ id: string; draft: string } | null>(null)
  const [confirmModal, setConfirmModal] = useState<ConfirmModal | null>(null)
  const [confirmBusy, setConfirmBusy] = useState(false)

  const renameIme = useImeGuard()
  const searchInputRef = useRef<HTMLInputElement | null>(null)
  const pendingSearchFocusRef = useRef(false)
  const attention = useSessionAttention({ sessions, activeSessionId, activeSessionBusy, activePendingApprovalCount, activePendingQuestionCount })
  const sessionRoutingMap = useMemo(
    () => computeSessionRoutingMap({ workspacePath, harnessOverview, agents: agentsSnapshot, pendingDecisions, workspaceSummaries: workspaceInboxSummaries }),
    [workspacePath, harnessOverview, agentsSnapshot, pendingDecisions, workspaceInboxSummaries],
  )

  useEffect(() => {
    setVisibleLimit(6); setSearchQuery(""); setSearchOpen(false); setRenameState(null); setConfirmModal(null)
  }, [workspacePath])

  useEffect(() => {
    if (!open || !searchOpen || !pendingSearchFocusRef.current) return
    pendingSearchFocusRef.current = false
    const frame = requestAnimationFrame(() => searchInputRef.current?.focus())
    return () => cancelAnimationFrame(frame)
  }, [open, searchOpen])

  const unnamedTitle = t("sidebar.unnamedSession")
  const filteredSessions = useMemo(() => {
    const q = searchQuery.trim().toLowerCase()
    return sessions.filter((s) => {
      const archived = Boolean(s.archived)
      if ((archiveFilter === "active" && archived) || (archiveFilter === "archived" && !archived)) return false
      if (!q) return true
      const title = sanitizeSessionTitle(s.summary, s.sessionId, unnamedTitle).toLowerCase()
      return title.includes(q) || s.sessionId.toLowerCase().includes(q) || (s.model || "").toLowerCase().includes(q)
    })
  }, [sessions, archiveFilter, searchQuery, unnamedTitle])

  const pinnedSessions = useMemo(() => buildThreadedSessions(filteredSessions.filter((s) => s.pinned && !s.archived)), [filteredSessions])
  const regularSessions = useMemo(() => buildThreadedSessions(filteredSessions.filter((s) => !s.pinned || s.archived)), [filteredSessions])
  const effectiveRegularVisible = searchQuery.trim() ? regularSessions.slice(0, 20) : regularSessions.slice(0, visibleLimit)
  const hiddenRegularCount = Math.max(0, regularSessions.length - effectiveRegularVisible.length)

  const orderedWorkspaces = useMemo(() => {
    const base: SessionSnapshot[] = workspaces.length > 0 ? [...workspaces] : [{
      workspace: workspacePath || "", workspaceName, mode: "standard", busy: false, configured: true,
      provider: "", protocol: "", model: "", contextTokens: 0, contextLimit: 128000,
      modifiedFiles: [], mcpServers: [], pendingApprovals: [],
    }]
    return base.sort((a, b) =>
      (a.sourceType === "ssh" ? 1 : 0) - (b.sourceType === "ssh" ? 1 : 0) ||
      (a.workspaceName || a.workspace || "").localeCompare(b.workspaceName || b.workspace || "", "zh-Hans-CN", { sensitivity: "base" }),
    )
  }, [workspaces, workspacePath, workspaceName])

  const submitRename = async () => {
    const cur = renameState
    setRenameState(null)
    if (cur && cur.draft.trim()) await onRenameSession(cur.id, cur.draft.trim())
  }

  const handleGlobalSearchClick = () => {
    if (onOpenCommandPalette) { onOpenCommandPalette(); return }
    pendingSearchFocusRef.current = true
    setSearchOpen(true)
    if (!open) onToggleOpen()
  }

  const handleConfirmAction = async () => {
    if (!confirmModal || confirmBusy) return
    setConfirmBusy(true)
    try {
      if (confirmModal.kind === "deleteSession") await onDeleteSession(confirmModal.sessionId)
      else await onRemoveWorkspace(confirmModal.path)
      setConfirmModal(null)
    } finally { setConfirmBusy(false) }
  }

  const renderSessionRow = (s: SessionListItem, depth = 0) => {
    const isActiveNav = activeSessionId === s.sessionId && navPage === "workbench"
    const displayTitle = sanitizeSessionTitle(s.summary, s.sessionId, unnamedTitle)
    const isRenaming = renameState?.id === s.sessionId
    const attentionLevel = attention.getLevel(s)
    const route = sessionRoutingMap[s.sessionId]
    const startRename = () => setRenameState({ id: s.sessionId, draft: displayTitle === unnamedTitle ? "" : displayTitle })

    return (
      <div
        key={s.sessionId} data-active={isActiveNav ? "true" : undefined}
        className={cn(
          "group relative flex items-center gap-1.5 rounded-lg px-2 py-[6px] text-[12.5px] transition-colors",
          depth === 1 && "ml-3.5 border-l border-[var(--ai4j-border-default)] pl-2",
          depth >= 2 && "ml-6 border-l border-[var(--ai4j-border-default)] pl-2",
          isActiveNav ? NAV_ACTIVE_CLS : s.archived ? "text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-subtle)]" : NAV_IDLE_CLS,
        )}
      >
        <span className="flex h-3.5 w-3.5 shrink-0 items-center justify-center">
          <SessionAttentionDot level={attentionLevel} isForked={depth > 0 || Boolean(s.parentSessionId)} pinned={s.pinned} archived={s.archived} isActiveNav={isActiveNav} />
        </span>
        {isRenaming ? (
          <input
            type="text" autoFocus value={renameState.draft}
            onChange={(e) => setRenameState({ id: s.sessionId, draft: e.target.value })}
            {...renameIme.compositionProps}
            onKeyDown={(e) => {
              if (renameIme.shouldIgnoreKeyDown(e)) return
              if (e.key === "Enter") void submitRename()
              if (e.key === "Escape") setRenameState(null)
            }}
            onBlur={() => void submitRename()}
            className="min-w-0 flex-1 rounded bg-[var(--ai4j-surface-0)] px-1.5 py-0.5 text-[12px] text-[var(--ai4j-text-primary)] ring-1 ring-[var(--ai4j-accent)] focus:outline-none"
          />
        ) : (
          <button
            type="button" title={`${displayTitle}${s.model ? ` · ${s.model}` : ""}`}
            onClick={() => { attention.markRead(s.sessionId, s.updatedAt); onResumeSession(s.sessionId) }}
            onDoubleClick={(e) => { e.stopPropagation(); startRename() }}
            className="flex min-w-0 flex-1 items-center justify-between gap-2 text-left cursor-pointer"
          >
            <span className="min-w-0 flex-1 truncate"><HighlightText text={displayTitle} query={searchQuery} /></span>
            {(route?.hasPendingDecision || route?.hasRunningWorker) && (
              <span className="inline-flex shrink-0 items-center gap-1">
                {route.hasPendingDecision && (
                  <span data-testid={`session-route-pending-${s.sessionId}`} data-session-route="pending" title={t("overviewPanel.sessionNeedsYou", { count: route.pendingCount })} aria-label={t("overviewPanel.sessionNeedsYou", { count: route.pendingCount })} className="text-[11px] leading-none text-amber-500">●</span>
                )}
                {route.hasRunningWorker && (
                  <span data-testid={`session-route-running-${s.sessionId}`} data-session-route="running" title={t("overviewPanel.sessionWorkerRunning", { count: route.runningCount })} aria-label={t("overviewPanel.sessionWorkerRunning", { count: route.runningCount })} className="inline-block animate-spin text-[11px] leading-none text-emerald-600 dark:text-emerald-400">◐</span>
                )}
              </span>
            )}
            <SessionAttentionMeta level={attentionLevel} updatedAt={s.updatedAt} />
          </button>
        )}
        {!isRenaming && (
          <DropdownMenu>
            <DropdownMenuTrigger asChild>
              <button
                type="button" aria-label={t("sidebar.sessionActions")} onClick={(e) => e.stopPropagation()}
                className="hidden shrink-0 rounded-md p-0.5 text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] group-hover:inline-flex data-[state=open]:inline-flex data-[state=open]:bg-[var(--ai4j-alpha-soft)] cursor-pointer"
              >
                <MoreHorizontal className="h-3.5 w-3.5" />
              </button>
            </DropdownMenuTrigger>
            <DropdownMenuContent align="end" className="w-44">
              {!s.archived && (
                <DropdownMenuItem onSelect={() => void onPinSession(s.sessionId, !s.pinned)}>
                  {s.pinned ? <PinOff className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" /> : <Pin className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" />}
                  <span>{s.pinned ? t("sidebar.unpinSession") : t("sidebar.pinSession")}</span>
                </DropdownMenuItem>
              )}
              <DropdownMenuItem onSelect={startRename}><Edit3 className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" /><span>{t("sidebar.rename")}</span></DropdownMenuItem>
              <DropdownMenuItem onSelect={() => void onAutoTitleSession(s.sessionId)}><Sparkles className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" /><span>{t("sidebar.aiTitle")}</span></DropdownMenuItem>
              <DropdownMenuSeparator />
              <DropdownMenuItem onSelect={() => onCopySessionId(s.sessionId)}><Copy className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" /><span>{t("sidebar.copySessionId")}</span></DropdownMenuItem>
              <DropdownMenuItem onSelect={() => void onArchiveSession(s.sessionId, !s.archived)}>
                {s.archived ? <ArchiveRestore className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" /> : <Archive className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" />}
                <span>{s.archived ? t("sidebar.unarchiveSession") : t("sidebar.archiveSession")}</span>
              </DropdownMenuItem>
              <DropdownMenuSeparator />
              <DropdownMenuItem variant="destructive" onSelect={() => setConfirmModal({ kind: "deleteSession", sessionId: s.sessionId, title: displayTitle })}>
                <Trash2 className="h-3.5 w-3.5" /><span>{t("sidebar.deleteSession")}</span>
              </DropdownMenuItem>
            </DropdownMenuContent>
          </DropdownMenu>
        )}
      </div>
    )
  }

  const isMac = isMacPlatform()
  const macTauri = isMacTauriDesktop()
  const collapsedWidth = getCollapsedSidebarWidth()
  const newSessionShortcut = isMac ? "⌘⇧N" : "Ctrl+Shift+N"
  const searchShortcut = isMac ? "⌘K" : "Ctrl K"

  const topNavItems = [
    { key: "search", testId: "nav-sidebar-search", label: t("common.search"), Icon: Search, active: false, shortcut: searchShortcut, dot: false, title: undefined as string | undefined, onClick: handleGlobalSearchClick },
    { key: "knowledge", testId: "nav-utility-knowledge", label: t("knowledge.navTitle"), Icon: BookOpen, active: navPage === "knowledge", shortcut: undefined, dot: knowledgeDirtyCount > 0, title: undefined, onClick: () => onSelectNav("knowledge") },
    { key: "capabilities", testId: "nav-utility-capabilities", label: t("iceberg.navCapabilities"), Icon: Puzzle, active: navPage === "plugins", shortcut: undefined, dot: false, title: `${t("sidebar.pluginsAndSkills")}${enabledPluginCount > 0 ? ` (${enabledPluginCount})` : ""}`, onClick: () => onSelectNav("plugins") },
  ]

  const isRemoveWs = confirmModal?.kind === "removeWorkspace"

  return (
    <aside
      data-window-chrome="true" data-collapsed={!open ? "true" : "false"} style={{ width: open ? width : collapsedWidth }}
      className={cn("flex h-full shrink-0 flex-col overflow-hidden border-r border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)]", !dragging && "transition-[width] duration-200 ease-out")}
    >
      {macTauri && <div data-macos-titlebar-inset="true" data-tauri-drag-region onMouseDown={handleTitlebarMouseDown} className="h-9 w-full shrink-0 select-none" />}

      {/* Brand + Collapse/Expand Toggle */}
      <div data-tauri-drag-region onMouseDown={handleTitlebarMouseDown} className={cn("flex shrink-0 select-none items-center transition-[padding] duration-200", macTauri ? "h-10" : "h-12", open ? "justify-between px-3.5" : "justify-center px-2")}>
        {open ? (
          <>
            <button type="button" onClick={onNewSession} className="flex min-w-0 items-center gap-2 overflow-hidden whitespace-nowrap text-left cursor-pointer">{brandSlot}</button>
            <Tip content={t("sidebar.collapseSidebar")} side="right">
              <button type="button" onClick={onToggleOpen} aria-label={t("sidebar.collapseSidebar")} className="shrink-0 rounded-lg p-1.5 text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] active:scale-95 cursor-pointer"><PanelLeftClose className="h-4 w-4" /></button>
            </Tip>
          </>
        ) : (
          <Tip content={t("sidebar.expandSidebar")} side="right">
            <button type="button" onClick={onToggleOpen} aria-label={t("sidebar.expandSidebar")} className="group relative flex h-9 w-9 items-center justify-center rounded-xl transition-colors hover:bg-[var(--ai4j-alpha-soft)] active:scale-95 cursor-pointer">
              <span className="transition-opacity duration-150 group-hover:opacity-0">{brandMarkOnly}</span>
              <PanelLeftOpen className="absolute h-4 w-4 text-[var(--ai4j-text-primary)] opacity-0 transition-opacity duration-150 group-hover:opacity-100" />
            </button>
          </Tip>
        )}
      </div>

      {/* Top Primary CTA: + New Session */}
      <div className={cn("shrink-0 pb-1.5", open ? "px-3" : "flex flex-col items-center px-2")}>
        <Tip content={t("sidebar.newSession")} shortcut={newSessionShortcut} side="right" disabled={open}>
          <button
            type="button" onClick={onNewSession}
            className={cn(
              "group flex h-9 items-center overflow-hidden rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] text-[13px] font-medium text-[var(--ai4j-text-primary)] shadow-[var(--ai4j-shadow-sm)] transition-all hover:border-[var(--ai4j-border-strong)] hover:bg-[var(--ai4j-surface-0)] active:scale-[0.98] cursor-pointer",
              open ? "w-full justify-between px-3" : "w-9 justify-center px-0",
            )}
          >
            <span className="flex items-center gap-2 whitespace-nowrap"><Plus className="h-4 w-4 shrink-0 text-[var(--ai4j-text-muted)] transition-transform group-hover:scale-105" />{open && <span>{t("sidebar.newSession")}</span>}</span>
            {open && <span className="font-mono text-[10.5px] text-[var(--ai4j-text-dim)] opacity-0 transition-opacity group-hover:opacity-100">{newSessionShortcut}</span>}
          </button>
        </Tip>
      </div>

      {!open && <div className="mx-auto my-1 h-px w-6 bg-[var(--ai4j-border-subtle)]" />}

      {/* Top Global Entries (each on its own row: Search, Knowledge, Capabilities + plugin panels) */}
      <nav className={cn("shrink-0", open ? "space-y-0.5 px-2.5 pb-2" : "flex flex-1 flex-col items-center gap-1 px-2 pt-1")}>
        {topNavItems.map(({ key, testId, label, Icon, active, shortcut, dot, title, onClick }) => (
          <Tip key={key} content={label} shortcut={shortcut} side="right" disabled={open}>
            <button type="button" data-testid={testId} aria-label={label} title={open ? title : undefined} onClick={onClick} className={navRowCls(open, active)}>
              <Icon className="h-4 w-4 shrink-0 text-[var(--ai4j-text-muted)]" />
              {open && <span className="min-w-0 flex-1 truncate whitespace-nowrap text-left">{label}</span>}
              {open && shortcut && <kbd className="shrink-0 rounded border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] px-1.5 py-0.5 font-mono text-[10px] leading-none text-[var(--ai4j-text-dim)]">{shortcut}</kbd>}
              {dot && <span className={cn("h-1.5 w-1.5 shrink-0 rounded-full bg-amber-500", !open && "absolute top-1.5 right-1.5")} />}
            </button>
          </Tip>
        ))}
        {open && pluginMainPanels.map((panel) => (
          <button key={`plugin-nav:${panel.key}`} type="button" onClick={() => onSelectNav(`plugin:${panel.key}`)} className={navRowCls(true, navPage === `plugin:${panel.key}`)}>
            <Puzzle className="h-4 w-4 shrink-0 text-[var(--ai4j-accent)]" />
            <span className="min-w-0 flex-1 truncate whitespace-nowrap text-left">{panel.title}</span>
          </button>
        ))}
      </nav>

      {/* Workspaces & Sessions Tree */}
      {open && (
        <div className="flex min-h-0 flex-1 flex-col border-t border-[var(--ai4j-border-subtle)] pt-2.5">
          <div className="flex items-center justify-between gap-1 px-[var(--ai4j-space-md)] pb-1.5">
            {searchOpen ? (
              <div className="flex h-[var(--ai4j-control-h-sm)] min-w-0 flex-1 items-center gap-1.5 rounded-lg border border-[var(--ai4j-border-strong)] bg-[var(--ai4j-surface-0)] px-2">
                <Search className="h-3 w-3 shrink-0 text-[var(--ai4j-text-dim)]" />
                <input ref={searchInputRef} type="text" value={searchQuery} onChange={(e) => setSearchQuery(e.target.value)} onKeyDown={(e) => { if (e.key === "Escape") { setSearchQuery(""); setSearchOpen(false) } }} placeholder={t("sidebar.searchPlaceholder")} className="min-w-0 flex-1 bg-transparent text-[12px] text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] focus:outline-none" />
                <button type="button" onClick={() => { setSearchQuery(""); setSearchOpen(false) }} aria-label={t("common.clearSearch")} className="text-[var(--ai4j-text-dim)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"><X className="h-3 w-3" /></button>
              </div>
            ) : (
              <>
                <span className="px-1 text-[11px] font-medium tracking-wide whitespace-nowrap text-[var(--ai4j-text-dim)]">{t("sidebar.workspaces")}</span>
                <div className="flex items-center gap-0.5">
                  <Tip content={t("sidebar.searchSessions")}><button type="button" onClick={() => { pendingSearchFocusRef.current = true; setSearchOpen(true) }} className={TOOLBAR_BTN_CLS}><Search className="h-3.5 w-3.5" /></button></Tip>
                  <DropdownMenu>
                    <Tip content={t("sidebar.archiveFilter")}><DropdownMenuTrigger asChild><button type="button" className={cn("rounded-md p-1 transition-colors cursor-pointer", archiveFilter !== "active" ? "bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]" : "text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]")}><SlidersHorizontal className="h-3.5 w-3.5" /></button></DropdownMenuTrigger></Tip>
                    <DropdownMenuContent align="end" className="w-36">
                      {([["active", t("sidebar.hideArchived")], ["all", t("sidebar.showAll")], ["archived", t("sidebar.onlyArchived")]] as const).map(([val, label]) => (
                        <DropdownMenuItem key={val} onSelect={() => setArchiveFilter(val)}><span className="flex-1">{label}</span>{archiveFilter === val && <Check className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />}</DropdownMenuItem>
                      ))}
                    </DropdownMenuContent>
                  </DropdownMenu>
                  <Tip content={t("sidebar.createWorkspace")}><button type="button" onClick={onOpenCreateWorkspace} className={TOOLBAR_BTN_CLS}><FolderPlus className="h-3.5 w-3.5" /></button></Tip>
                  <Tip content={t("sidebar.refreshSessions")}><button type="button" onClick={() => { setRefreshSpinning(true); onRefresh(); window.setTimeout(() => setRefreshSpinning(false), 600) }} className={TOOLBAR_BTN_CLS}><RefreshCw className={cn("h-3 w-3", refreshSpinning && "animate-spin text-[var(--ai4j-accent)]")} /></button></Tip>
                </div>
              </>
            )}
          </div>

          <div className="ai4j-scroll-fade-b min-h-0 flex-1 space-y-0.5 overflow-y-auto px-2 pb-5 [scrollbar-color:transparent_transparent] hover:[scrollbar-color:rgba(161,161,170,0.35)_transparent] [scrollbar-width:thin]">
            {orderedWorkspaces.map((w) => {
              const active = workspacePath && w.workspace ? w.workspace.toLowerCase() === workspacePath.toLowerCase() : Boolean(w.workspaceName && w.workspaceName === workspaceName)
              const expanded = active && workspaceExpanded
              const displayName = isNoProjectWorkspace(w.workspace) ? t("workspacePicker.noProject") : resolveDisplayWorkspaceName(w.workspaceName || workspaceName, t("appWave3.defaultWorkspace"))
              const isSwitchingThis = Boolean(switchingWorkspacePath && w.workspace && switchingWorkspacePath.toLowerCase() === w.workspace.toLowerCase())
              const wsSummary = workspaceInboxSummaries.find((sm) => sm.workspacePath && w.workspace && matchesWorkspacePath(sm.workspacePath, w.workspace))
              const workspaceRunning = Boolean(w.busy) || Boolean(wsSummary && wsSummary.runningTaskCount > 0) || (active && (activeSessionBusy || sessions.some((s) => Boolean(s.running) || s.status === "running")))
              const meta = w.sourceType ? SOURCE_META[w.sourceType] : undefined
              const WsIcon = meta?.Icon ?? (expanded ? FolderOpen : Folder)

              return (
                <div key={w.workspace || displayName}>
                  <div className={cn("group flex items-center gap-1 rounded-lg px-1.5 py-1 text-[12.5px] transition-colors", active ? "font-medium text-[var(--ai4j-text-primary)] hover:bg-[var(--ai4j-alpha-subtle)]" : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]")}>
                    <button type="button" disabled={Boolean(switchingWorkspacePath)} title={w.sourceUrl || w.workspace || displayName} onClick={() => { if (active) setWorkspaceExpanded((v) => !v); else if (w.workspace) { setWorkspaceExpanded(true); onSwitchWorkspace(w.workspace) } }} className="flex min-w-0 flex-1 items-center gap-1.5 text-left disabled:opacity-65 cursor-pointer">
                      {isSwitchingThis ? <Loader2 className="h-3.5 w-3.5 shrink-0 animate-spin text-[var(--ai4j-accent)]" /> : expanded ? <ChevronDown className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" /> : <ChevronRight className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />}
                      <WsIcon className={cn("h-3.5 w-3.5 shrink-0", meta ? meta.iconCls : expanded ? "text-[var(--ai4j-accent)]" : "text-[var(--ai4j-text-dim)]")} />
                      <span className="truncate">{displayName}</span>
                      <WorkspaceAttentionIndicator summary={active ? attention.workspaceSummary : null} fallbackRunning={workspaceRunning} />
                      {meta && <span className={cn("shrink-0 rounded px-1 py-0.5", meta.tagCls)}>{meta.literal ?? t(meta.labelKey!)}</span>}
                    </button>
                    <WorkspaceRowActions workspace={w} displayName={displayName} active={active} onNewSession={onNewSession} onEditWorkspace={onEditWorkspace} onRequestRemove={(target) => setConfirmModal({ kind: "removeWorkspace", ...target })} />
                  </div>

                  {expanded && (
                    <div className="mt-0.5 mb-1 space-y-0.5 pl-2.5">
                      {filteredSessions.length === 0 ? (
                        <div className="px-2.5 py-3 text-center text-[11.5px] text-[var(--ai4j-text-dim)]">
                          {sessionsLoading ? t("sidebar.loadingSessions") : searchQuery.trim() ? t("sidebar.noMatchingSessions") : archiveFilter === "archived" ? t("sidebar.noArchivedSessions") : t("sidebar.noHistorySessions")}
                        </div>
                      ) : (
                        <>
                          {pinnedSessions.map((row) => renderSessionRow(row.session, row.depth))}
                          {pinnedSessions.length > 0 && effectiveRegularVisible.length > 0 && <div className="mx-2 my-1 h-px bg-[var(--ai4j-border-subtle)]" />}
                          {effectiveRegularVisible.map((row) => renderSessionRow(row.session, row.depth))}
                          {!searchQuery.trim() && hiddenRegularCount > 0 && <button type="button" onClick={() => setVisibleLimit((v) => v + 10)} className={LINK_BTN_CLS}>{t("sidebar.showMoreSessions", { count: hiddenRegularCount })}</button>}
                          {!searchQuery.trim() && visibleLimit > 6 && regularSessions.length > 6 && hiddenRegularCount === 0 && <button type="button" onClick={() => setVisibleLimit(6)} className={LINK_BTN_CLS}>{t("sidebar.collapseHistory")}</button>}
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

      {/* Minimal Bottom Footer: Settings ONLY (+ compact warning ONLY when disconnected) */}
      <div className={cn("flex shrink-0 flex-col border-t border-[var(--ai4j-border-subtle)]", open ? "gap-1 px-2.5 py-2" : "items-center gap-1 px-2 py-2")}>
        {open && !connected && (
          <div data-testid="sidebar-daemon-disconnected" className="flex items-center gap-1.5 rounded-lg bg-amber-500/12 px-2.5 py-1.5 text-[11.5px] font-medium text-amber-700 dark:text-amber-300">
            <AlertTriangle className="h-3.5 w-3.5 shrink-0" /><span className="truncate">{t("sidebar.daemonReconnecting")}</span>
          </div>
        )}
        <Tip content={!connected ? t("sidebar.daemonReconnecting") : t("iceberg.navSettings")} side="right" disabled={open}>
          <button type="button" data-testid="nav-utility-settings" aria-label={t("iceberg.navSettings")} onClick={() => onSelectNav("settings")} className={navRowCls(open, navPage === "settings")}>
            <Settings className="h-4 w-4 shrink-0 text-[var(--ai4j-text-muted)]" />
            {open && <span className="min-w-0 flex-1 truncate whitespace-nowrap text-left">{t("iceberg.navSettings")}</span>}
            {!open && !connected && <span data-testid="sidebar-daemon-disconnected" className="absolute right-1.5 bottom-1.5 h-2 w-2 rounded-full bg-amber-500 ring-2 ring-[var(--ai4j-surface-1)]" />}
          </button>
        </Tip>
      </div>

      {/* Unified Delete Session / Remove Workspace Confirmation Dialog */}
      <Dialog open={Boolean(confirmModal)} onOpenChange={(next) => { if (!next && !confirmBusy) setConfirmModal(null) }}>
        <DialogContent className={isRemoveWs ? "max-w-[420px]" : "max-w-[400px]"}>
          <DialogHeader>
            <div className="mb-1.5 flex items-center gap-2.5">
              <div className="flex h-9 w-9 shrink-0 items-center justify-center rounded-xl bg-[var(--ai4j-danger-soft)] text-[var(--ai4j-danger)]">{isRemoveWs ? <Folder className="h-4.5 w-4.5" /> : <Trash2 className="h-4.5 w-4.5" />}</div>
              <DialogTitle>{isRemoveWs ? t("sidebar.confirmRemoveWorkspace") : t("sidebar.confirmDeleteSession")}</DialogTitle>
            </div>
            <DialogDescription>{isRemoveWs ? t("sidebar.removeWorkspaceDesc") : t("sidebar.deleteSessionDesc")}</DialogDescription>
          </DialogHeader>
          {confirmModal && (
            <div className="mt-3 space-y-0.5 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-3 py-2">
              <div className="truncate text-[12.5px] font-medium text-[var(--ai4j-text-primary)]">{confirmModal.kind === "removeWorkspace" ? confirmModal.name : confirmModal.title}</div>
              {confirmModal.kind === "removeWorkspace" && <div className="truncate font-mono text-[11px] text-[var(--ai4j-text-muted)]">{confirmModal.path}</div>}
            </div>
          )}
          <DialogFooter>
            <Button type="button" variant="outline" size="sm" disabled={confirmBusy} onClick={() => setConfirmModal(null)}>{t("common.cancel")}</Button>
            <Button type="button" variant="destructive" size="sm" disabled={confirmBusy} onClick={() => void handleConfirmAction()}>
              {confirmBusy && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
              <span>{isRemoveWs ? t("common.confirmRemove") : t("sidebar.confirmDeleteSession")}</span>
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </aside>
  )
}

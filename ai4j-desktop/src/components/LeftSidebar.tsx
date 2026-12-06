import {
  Archive,
  ArchiveRestore,
  Brain,
  Check,
  ChevronDown,
  ChevronRight,
  Cloud,
  Copy,
  Edit3,
  Folder,
  FolderOpen,
  FolderPlus,
  GitBranch,
  Languages,
  Loader2,
  Moon,
  MoreHorizontal,
  PanelLeftClose,
  PanelLeftOpen,
  Pin,
  PinOff,
  Plus,
  Puzzle,
  RefreshCw,
  Search,
  Server,
  Settings,
  ShieldCheck,
  SlidersHorizontal,
  Sparkles,
  Sun,
  Trash2,
  Upload,
  X,
} from "lucide-react"
import { useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog"
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuSeparator,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu"
import { HighlightText } from "@/components/ui/marker"
import { Tip } from "@/components/ui/tooltip"
import {
  getCollapsedSidebarWidth,
  handleTitlebarMouseDown,
  isMacPlatform,
  isMacTauriDesktop,
} from "@/components/WindowControls"
import { KnowledgeNavItem } from "@/components/workbench/KnowledgeNavItem"
import { SessionAttentionDot, SessionAttentionMeta, WorkspaceAttentionIndicator } from "@/components/workbench/SessionAttentionBadge"
import { WorkspaceRowActions } from "@/components/workbench/WorkspaceRowActions"
import { useImeGuard } from "@/hooks/useImeGuard"
import { useSessionAttention } from "@/hooks/useSessionAttention"
import { toggleAppLanguage } from "@/i18n"
import { isNoProjectWorkspace, resolveDisplayWorkspaceName, sanitizeSessionTitle } from "@/lib/sessionTitle"
import { cn } from "@/lib/utils"
import type { KeyedSlotEntry } from "@/slots/UiSlotRegistry"
import type { NavPage, SessionListItem, SessionSnapshot, WorkbenchTab } from "@/types"

interface LeftSidebarProps {
  open: boolean
  width?: number
  dragging?: boolean
  onToggleOpen: () => void
  brandSlot: React.ReactNode
  brandMarkOnly: React.ReactNode
  navPage: NavPage
  workbenchTab: WorkbenchTab
  onSelectNav: (page: NavPage, tab?: WorkbenchTab) => void
  pluginMainPanels: KeyedSlotEntry[]
  enabledPluginCount: number
  harnessAlertCount: number
  knowledgeDirtyCount?: number
  workspaceName: string
  workspacePath?: string | null
  switchingWorkspacePath?: string | null
  workspaces: SessionSnapshot[]
  sessions: SessionListItem[]
  sessionsLoading?: boolean
  activeSessionId: string | null
  activeSessionBusy: boolean
  activePendingApprovalCount: number
  activePendingQuestionCount: number
  connected: boolean
  theme: "light" | "dark"
  onToggleTheme: () => void
  onNewSession: () => void
  onRefresh: () => void
  onSwitchWorkspace: (path: string) => void
  onOpenCreateWorkspace: () => void
  onEditWorkspace?: (workspace: SessionSnapshot) => void
  onRemoveWorkspace: (path: string) => Promise<void>
  onResumeSession: (sessionId: string) => void
  onRenameSession: (sessionId: string, title: string) => Promise<void>
  onPinSession: (sessionId: string, pinned: boolean) => Promise<void>
  onArchiveSession: (sessionId: string, archived: boolean) => Promise<void>
  onAutoTitleSession: (sessionId: string) => Promise<void>
  onDeleteSession: (sessionId: string) => Promise<void>
  onCopySessionId: (sessionId: string) => void
}

type ArchiveFilter = "active" | "all" | "archived"

function cleanDisplayTitle(s: SessionListItem, unnamedFallback: string): string {
  return sanitizeSessionTitle(s.summary, s.sessionId, unnamedFallback)
}

interface ThreadedSessionRow {
  session: SessionListItem
  depth: number
}

function buildThreadedSessions(list: SessionListItem[]): ThreadedSessionRow[] {
  if (list.length === 0) return []
  const byId = new Set(list.map((s) => s.sessionId))
  const childrenByParent = new Map<string, SessionListItem[]>()
  const roots: SessionListItem[] = []

  for (const s of list) {
    const pid = s.parentSessionId?.trim()
    if (pid && pid !== s.sessionId && byId.has(pid)) {
      const arr = childrenByParent.get(pid)
      if (arr) arr.push(s)
      else childrenByParent.set(pid, [s])
    } else {
      roots.push(s)
    }
  }

  const out: ThreadedSessionRow[] = []
  const visited = new Set<string>()
  const visit = (item: SessionListItem, depth: number) => {
    if (visited.has(item.sessionId)) return
    visited.add(item.sessionId)
    out.push({ session: item, depth })
    const kids = childrenByParent.get(item.sessionId)
    if (kids) {
      for (const kid of kids) {
        visit(kid, Math.min(depth + 1, 2))
      }
    }
  }

  for (const root of roots) {
    visit(root, 0)
  }
  for (const s of list) {
    if (!visited.has(s.sessionId)) {
      visit(s, 0)
    }
  }
  return out
}

export function LeftSidebar({
  open,
  width = 252,
  dragging = false,
  onToggleOpen,
  brandSlot,
  brandMarkOnly,
  navPage,
  workbenchTab,
  onSelectNav,
  pluginMainPanels,
  enabledPluginCount,
  harnessAlertCount,
  knowledgeDirtyCount = 0,
  workspaceName,
  workspacePath,
  switchingWorkspacePath = null,
  workspaces,
  sessions,
  sessionsLoading = false,
  activeSessionId,
  activeSessionBusy,
  activePendingApprovalCount,
  activePendingQuestionCount,
  connected,
  theme,
  onToggleTheme,
  onNewSession,
  onRefresh,
  onSwitchWorkspace,
  onOpenCreateWorkspace,
  onEditWorkspace,
  onRemoveWorkspace,
  onResumeSession,
  onRenameSession,
  onPinSession,
  onArchiveSession,
  onAutoTitleSession,
  onDeleteSession,
  onCopySessionId,
}: LeftSidebarProps) {
  const { t, i18n } = useTranslation()
  const isEn = i18n.language?.startsWith("en")

  const [searchOpen, setSearchOpen] = useState(false)
  const [searchQuery, setSearchQuery] = useState("")
  const [archiveFilter, setArchiveFilter] = useState<ArchiveFilter>("active")
  const [workspaceExpanded, setWorkspaceExpanded] = useState(true)
  const [visibleLimit, setVisibleLimit] = useState(6)
  const [refreshSpinning, setRefreshSpinning] = useState(false)

  // Session inline rename & modal delete/remove confirmation states
  const [renamingSessionId, setRenamingSessionId] = useState<string | null>(null)
  const [renameDraft, setRenameDraft] = useState("")
  const renameIme = useImeGuard()
  const [deleteModalSession, setDeleteModalSession] = useState<{
    sessionId: string
    title: string
  } | null>(null)
  const [deletingSession, setDeletingSession] = useState(false)
  const [removeModalWorkspace, setRemoveModalWorkspace] = useState<{
    path: string
    name: string
  } | null>(null)
  const [removingWorkspace, setRemovingWorkspace] = useState(false)

  const searchInputRef = useRef<HTMLInputElement | null>(null)
  const pendingSearchFocusRef = useRef(false)
  const attention = useSessionAttention({
    sessions,
    activeSessionId,
    activeSessionBusy,
    activePendingApprovalCount,
    activePendingQuestionCount,
  })

  useEffect(() => {
    setVisibleLimit(6)
    setSearchQuery("")
    setSearchOpen(false)
    setRenamingSessionId(null)
    setDeleteModalSession(null)
    setRemoveModalWorkspace(null)
  }, [workspacePath])

  // Reliably focus search input after expanding sidebar (zero setTimeout race)
  useEffect(() => {
    if (open && searchOpen && pendingSearchFocusRef.current) {
      pendingSearchFocusRef.current = false
      const frame = requestAnimationFrame(() => {
        searchInputRef.current?.focus()
      })
      return () => cancelAnimationFrame(frame)
    }
  }, [open, searchOpen])

  const unnamedTitle = t("sidebar.unnamedSession")

  const filteredSessions = useMemo(() => {
    const q = searchQuery.trim().toLowerCase()
    return sessions.filter((s) => {
      const isArchived = Boolean(s.archived)
      if (archiveFilter === "active" && isArchived) return false
      if (archiveFilter === "archived" && !isArchived) return false
      if (!q) return true
      const title = cleanDisplayTitle(s, unnamedTitle).toLowerCase()
      return (
        title.includes(q) ||
        s.sessionId.toLowerCase().includes(q) ||
        (s.model || "").toLowerCase().includes(q)
      )
    })
  }, [sessions, archiveFilter, searchQuery, unnamedTitle])

  const pinnedSessions = useMemo(
    () => buildThreadedSessions(filteredSessions.filter((s) => s.pinned && !s.archived)),
    [filteredSessions],
  )
  const regularSessions = useMemo(
    () => buildThreadedSessions(filteredSessions.filter((s) => !s.pinned || s.archived)),
    [filteredSessions],
  )

  const effectiveRegularVisible = searchQuery.trim()
    ? regularSessions.slice(0, 20)
    : regularSessions.slice(0, visibleLimit)
  const hiddenRegularCount = Math.max(0, regularSessions.length - effectiveRegularVisible.length)

  const isWorkspaceActive = (w: SessionSnapshot) => {
    if (workspacePath && w.workspace) {
      return w.workspace.toLowerCase() === workspacePath.toLowerCase()
    }
    return Boolean(w.workspaceName && w.workspaceName === workspaceName)
  }

  const orderedWorkspaces = useMemo(() => {
    const base: SessionSnapshot[] =
      workspaces.length > 0
        ? [...workspaces]
        : [
            {
              workspace: workspacePath || "",
              workspaceName,
              mode: "standard",
              busy: false,
              configured: true,
              provider: "",
              protocol: "",
              model: "",
              contextTokens: 0,
              contextLimit: 128000,
              modifiedFiles: [],
              mcpServers: [],
              pendingApprovals: [],
            },
          ]
    return base.sort((a, b) => {
      const aSsh = a.sourceType === "ssh" ? 1 : 0
      const bSsh = b.sourceType === "ssh" ? 1 : 0
      if (aSsh !== bSsh) return aSsh - bSsh
      return (a.workspaceName || a.workspace || "").localeCompare(
        b.workspaceName || b.workspace || "",
        "zh-Hans-CN",
        { sensitivity: "base" },
      )
    })
  }, [workspaces, workspacePath, workspaceName])

  const renderWorkspaceIcon = (sourceType?: string, expanded?: boolean) => {
    if (sourceType === "ssh") {
      return <Server className="h-3.5 w-3.5 shrink-0 text-emerald-500" />
    }
    if (sourceType === "github") {
      return <GitBranch className="h-3.5 w-3.5 shrink-0 text-violet-500" />
    }
    if (sourceType === "cloud") {
      return <Cloud className="h-3.5 w-3.5 shrink-0 text-sky-500" />
    }
    if (sourceType === "upload") {
      return <Upload className="h-3.5 w-3.5 shrink-0 text-amber-500" />
    }
    return expanded ? (
      <FolderOpen className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" />
    ) : (
      <Folder className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
    )
  }

  const handleSubmitRename = async (sid: string) => {
    const trimmed = renameDraft.trim()
    setRenamingSessionId(null)
    if (!trimmed) return
    await onRenameSession(sid, trimmed)
  }

  const handleRefreshClick = () => {
    setRefreshSpinning(true)
    onRefresh()
    window.setTimeout(() => setRefreshSpinning(false), 600)
  }

  const handleCollapsedSearchClick = () => {
    pendingSearchFocusRef.current = true
    setSearchOpen(true)
    if (!open) onToggleOpen()
  }

  const renderSessionRow = (s: SessionListItem, depth = 0) => {
    const isCurrent = activeSessionId === s.sessionId
    const isActiveNav = isCurrent && navPage === "workbench"
    const displayTitle = cleanDisplayTitle(s, unnamedTitle)
    const isRenaming = renamingSessionId === s.sessionId
    const isForked = depth > 0 || Boolean(s.parentSessionId)

    const attentionLevel = attention.getLevel(s)

    return (
      <div
        key={s.sessionId}
        data-active={isActiveNav ? "true" : undefined}
        className={cn(
          "group relative flex items-center gap-1.5 rounded-lg px-2 py-[6px] text-[12.5px] transition-colors",
          depth === 1 && "ml-3.5 border-l border-[var(--ai4j-border-default)] pl-2",
          depth >= 2 && "ml-6 border-l border-[var(--ai4j-border-default)] pl-2",
          isActiveNav
            ? "bg-[var(--ai4j-alpha-soft)] font-medium text-[var(--ai4j-text-primary)]"
            : s.archived
              ? "text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-subtle)]"
              : "text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]",
        )}
      >
        {/* Leading Attention / Fork / Pin Indicator */}
        <span className="flex h-3.5 w-3.5 shrink-0 items-center justify-center">
          <SessionAttentionDot
            level={attentionLevel}
            isForked={isForked}
            pinned={s.pinned}
            archived={s.archived}
            isActiveNav={isActiveNav}
          />
        </span>

        {isRenaming ? (
          <input
            type="text"
            autoFocus
            value={renameDraft}
            onChange={(e) => setRenameDraft(e.target.value)}
            {...renameIme.compositionProps}
            onKeyDown={(e) => {
              if (renameIme.shouldIgnoreKeyDown(e)) return
              if (e.key === "Enter") void handleSubmitRename(s.sessionId)
              if (e.key === "Escape") setRenamingSessionId(null)
            }}
            onBlur={() => void handleSubmitRename(s.sessionId)}
            className="min-w-0 flex-1 rounded bg-[var(--ai4j-surface-0)] px-1.5 py-0.5 text-[12px] text-[var(--ai4j-text-primary)] ring-1 ring-[var(--ai4j-accent)] focus:outline-none"
          />
        ) : (
          <button
            type="button"
            onClick={() => {
              attention.markRead(s.sessionId, s.updatedAt)
              onResumeSession(s.sessionId)
            }}
            onDoubleClick={(e) => {
              e.stopPropagation()
              setRenamingSessionId(s.sessionId)
              setRenameDraft(displayTitle === unnamedTitle ? "" : displayTitle)
            }}
            title={`${displayTitle}${s.model ? ` · ${s.model}` : ""}`}
            className="flex min-w-0 flex-1 items-center justify-between gap-2 text-left cursor-pointer"
          >
            <span className="min-w-0 flex-1 truncate">
              <HighlightText text={displayTitle} query={searchQuery} />
            </span>
            <SessionAttentionMeta level={attentionLevel} updatedAt={s.updatedAt} />
          </button>
        )}

        {/* Row Actions Menu powered by Radix DropdownMenu (Portal-safe, never clipped by scroll!) */}
        {!isRenaming && (
          <DropdownMenu>
            <DropdownMenuTrigger asChild>
              <button
                type="button"
                aria-label={t("sidebar.sessionActions")}
                onClick={(e) => e.stopPropagation()}
                className="hidden shrink-0 rounded-md p-0.5 text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] group-hover:inline-flex data-[state=open]:inline-flex data-[state=open]:bg-[var(--ai4j-alpha-soft)] cursor-pointer"
              >
                <MoreHorizontal className="h-3.5 w-3.5" />
              </button>
            </DropdownMenuTrigger>
            <DropdownMenuContent align="end" className="w-44">
              {!s.archived && (
                <DropdownMenuItem onSelect={() => void onPinSession(s.sessionId, !s.pinned)}>
                  {s.pinned ? (
                    <PinOff className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" />
                  ) : (
                    <Pin className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" />
                  )}
                  <span>{s.pinned ? t("sidebar.unpinSession") : t("sidebar.pinSession")}</span>
                </DropdownMenuItem>
              )}
              <DropdownMenuItem
                onSelect={() => {
                  setRenamingSessionId(s.sessionId)
                  setRenameDraft(displayTitle === unnamedTitle ? "" : displayTitle)
                }}
              >
                <Edit3 className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" />
                <span>{t("sidebar.rename")}</span>
              </DropdownMenuItem>
              <DropdownMenuItem onSelect={() => void onAutoTitleSession(s.sessionId)}>
                <Sparkles className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
                <span>{t("sidebar.aiTitle")}</span>
              </DropdownMenuItem>

              <DropdownMenuSeparator />

              <DropdownMenuItem onSelect={() => onCopySessionId(s.sessionId)}>
                <Copy className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" />
                <span>{t("sidebar.copySessionId")}</span>
              </DropdownMenuItem>
              <DropdownMenuItem onSelect={() => void onArchiveSession(s.sessionId, !s.archived)}>
                {s.archived ? (
                  <ArchiveRestore className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" />
                ) : (
                  <Archive className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" />
                )}
                <span>{s.archived ? t("sidebar.unarchiveSession") : t("sidebar.archiveSession")}</span>
              </DropdownMenuItem>

              <DropdownMenuSeparator />

              <DropdownMenuItem
                variant="destructive"
                onSelect={() => {
                  setDeleteModalSession({ sessionId: s.sessionId, title: displayTitle })
                }}
              >
                <Trash2 className="h-3.5 w-3.5" />
                <span>{t("sidebar.deleteSession")}</span>
              </DropdownMenuItem>
            </DropdownMenuContent>
          </DropdownMenu>
        )}
      </div>
    )
  }

  const macTauri = isMacTauriDesktop()
  const collapsedWidth = getCollapsedSidebarWidth()
  const newSessionShortcut = isMacPlatform() ? "⌘⇧N" : "Ctrl+Shift+N"

  // ---- UNIFIED SINGLE-DOM ANIMATED SIDEBAR (smooth custom width <-> collapsed rail, zero lag during drag) ----
  return (
    <aside
      data-window-chrome="true"
      data-collapsed={!open ? "true" : "false"}
      style={{ width: open ? width : collapsedWidth }}
      className={cn(
        "flex h-full shrink-0 flex-col overflow-hidden border-r border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)]",
        !dragging && "transition-[width] duration-200 ease-out",
      )}
    >
      {macTauri && (
        <div
          data-macos-titlebar-inset="true"
          data-tauri-drag-region
          onMouseDown={handleTitlebarMouseDown}
          className="h-9 w-full shrink-0 select-none"
        />
      )}

      {/* Top Brand + Collapse/Expand Toggle (single clean control when collapsed, zero duplicate!) */}
      <div
        data-tauri-drag-region
        onMouseDown={handleTitlebarMouseDown}
        className={cn(
          "flex shrink-0 select-none items-center transition-[padding] duration-200",
          macTauri ? "h-10" : "h-12",
          open ? "justify-between px-3.5" : "justify-center px-2",
        )}
      >
        {open ? (
          <>
            <button
              type="button"
              onClick={onNewSession}
              className="flex min-w-0 items-center gap-2 overflow-hidden whitespace-nowrap text-left cursor-pointer"
            >
              {brandSlot}
            </button>
            <Tip content={t("sidebar.collapseSidebar")} side="right">
              <button
                type="button"
                onClick={onToggleOpen}
                aria-label={t("sidebar.collapseSidebar")}
                className="shrink-0 rounded-lg p-1.5 text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] active:scale-95 cursor-pointer"
              >
                <PanelLeftClose className="h-4 w-4" />
              </button>
            </Tip>
          </>
        ) : (
          <Tip content={t("sidebar.expandSidebar")} side="right">
            <button
              type="button"
              onClick={onToggleOpen}
              aria-label={t("sidebar.expandSidebar")}
              className="group relative flex h-9 w-9 items-center justify-center rounded-xl transition-colors hover:bg-[var(--ai4j-alpha-soft)] active:scale-95 cursor-pointer"
            >
              <span className="transition-opacity duration-150 group-hover:opacity-0">
                {brandMarkOnly}
              </span>
              <PanelLeftOpen className="absolute h-4 w-4 text-[var(--ai4j-text-primary)] opacity-0 transition-opacity duration-150 group-hover:opacity-100" />
            </button>
          </Tip>
        )}
      </div>

      {/* Primary CTA: + New Session (+ Collapsed Search Icon) */}
      <div className={cn("shrink-0 pb-2.5", open ? "px-3" : "flex flex-col items-center gap-1.5 px-2")}>
        <Tip content={t("sidebar.newSession")} shortcut={newSessionShortcut} side="right" disabled={open}>
          <button
            type="button"
            onClick={onNewSession}
            className={cn(
              "group flex h-9 items-center overflow-hidden rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] text-[13px] font-medium text-[var(--ai4j-text-primary)] shadow-[var(--ai4j-shadow-sm)] transition-all hover:border-[var(--ai4j-border-strong)] hover:bg-[var(--ai4j-surface-0)] active:scale-[0.98] cursor-pointer",
              open ? "w-full justify-between px-3" : "w-9 justify-center px-0",
            )}
          >
            <span className="flex items-center gap-2 whitespace-nowrap">
              <Plus className="h-4 w-4 shrink-0 text-[var(--ai4j-text-muted)] transition-transform group-hover:scale-105" />
              {open && <span>{t("sidebar.newSession")}</span>}
            </span>
            {open && (
              <span className="font-mono text-[10.5px] text-[var(--ai4j-text-dim)] opacity-0 transition-opacity group-hover:opacity-100">
                {newSessionShortcut}
              </span>
            )}
          </button>
        </Tip>

        {!open && (
          <Tip content={t("sidebar.searchSessions")} side="right">
            <button
              type="button"
              onClick={handleCollapsedSearchClick}
              aria-label={t("sidebar.searchSessions")}
              className="flex h-9 w-9 items-center justify-center rounded-xl text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] active:scale-95 cursor-pointer"
            >
              <Search className="h-4 w-4" />
            </button>
          </Tip>
        )}
      </div>

      {!open && <div className="mx-auto my-1 h-px w-6 bg-[var(--ai4j-border-subtle)]" />}

      {/* Global Navigation */}
      <nav
        className={cn(
          "shrink-0 space-y-0.5 pb-[var(--ai4j-space-sm)]",
          open ? "px-[var(--ai4j-space-sm)]" : "flex flex-1 flex-col items-center gap-1 px-2 pt-1.5",
        )}
      >
        <Tip content={t("sidebar.harnessControl")} side="right" disabled={open}>
          <button
            type="button" data-testid="nav-harness-control"
            onClick={() => onSelectNav("harness")}
            className={cn(
              "relative flex items-center overflow-hidden rounded-xl text-[length:var(--ai4j-font-size-body)] transition-colors active:scale-[0.98] cursor-pointer",
              open ? "h-[var(--ai4j-control-h)] w-full gap-2.5 px-2.5" : "h-9 w-9 justify-center",
              navPage === "harness"
                ? "bg-[var(--ai4j-alpha-soft)] font-medium text-[var(--ai4j-text-primary)]"
                : "text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]",
            )}
          >
            <ShieldCheck className="h-4 w-4 shrink-0 text-[var(--ai4j-text-muted)]" />
            {open && (
              <>
                <span className="min-w-0 flex-1 truncate whitespace-nowrap text-left">
                  {t("sidebar.harnessControl")}
                </span>
                {harnessAlertCount > 0 && (
                  <Badge
                    variant="default"
                    className="bg-amber-500/15 px-1.5 py-0 font-mono text-[10px] text-amber-700 dark:text-amber-300"
                  >
                    {harnessAlertCount}
                  </Badge>
                )}
              </>
            )}
            {!open && harnessAlertCount > 0 && (
              <span className="absolute top-1.5 right-1.5 h-2 w-2 rounded-full bg-amber-500" />
            )}
          </button>
        </Tip>

        <Tip content={t("sidebar.memoryExplorer")} side="right" disabled={open}>
          <button
            type="button"
            onClick={() => onSelectNav("memory")}
            className={cn(
              "relative flex items-center overflow-hidden rounded-xl text-[length:var(--ai4j-font-size-body)] transition-colors active:scale-[0.98] cursor-pointer",
              open ? "h-[var(--ai4j-control-h)] w-full gap-2.5 px-2.5" : "h-9 w-9 justify-center",
              navPage === "memory"
                ? "bg-[var(--ai4j-alpha-soft)] font-medium text-[var(--ai4j-text-primary)]"
                : "text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]",
            )}
          >
            <Brain className="h-4 w-4 shrink-0 text-[var(--ai4j-text-muted)]" />
            {open && (
              <span className="min-w-0 flex-1 truncate whitespace-nowrap text-left">
                {t("sidebar.memoryExplorer")}
              </span>
            )}
          </button>
        </Tip>

        <KnowledgeNavItem open={open} active={navPage === "knowledge"} dirtyCount={knowledgeDirtyCount} onSelect={() => onSelectNav("knowledge")} />

        <Tip
          content={`${t("sidebar.pluginsAndSkills")}${enabledPluginCount > 0 ? ` (${enabledPluginCount})` : ""}`}
          side="right"
          disabled={open}
        >
          <button
            type="button"
            onClick={() => onSelectNav("plugins")}
            className={cn(
              "relative flex items-center overflow-hidden rounded-xl text-[length:var(--ai4j-font-size-body)] transition-colors active:scale-[0.98] cursor-pointer",
              open ? "h-[var(--ai4j-control-h)] w-full gap-2.5 px-2.5" : "h-9 w-9 justify-center",
              navPage === "plugins"
                ? "bg-[var(--ai4j-alpha-soft)] font-medium text-[var(--ai4j-text-primary)]"
                : "text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]",
            )}
          >
            <Puzzle className="h-4 w-4 shrink-0 text-[var(--ai4j-text-muted)]" />
            {open && (
              <>
                <span className="min-w-0 flex-1 truncate whitespace-nowrap text-left">
                  {t("sidebar.pluginsAndSkills")}
                </span>
                {enabledPluginCount > 0 && (
                  <span className="rounded-full bg-[var(--ai4j-surface-2)] px-1.5 py-0 font-mono text-[10.5px] text-[var(--ai4j-text-muted)]">
                    {enabledPluginCount}
                  </span>
                )}
              </>
            )}
          </button>
        </Tip>

        {/* Plugin-contributed global main panels */}
        {open &&
          pluginMainPanels.map((panel) => (
            <button
              key={`plugin-nav:${panel.key}`}
              type="button"
              onClick={() => onSelectNav(`plugin:${panel.key}`)}
              className={cn(
                "flex h-[var(--ai4j-control-h)] w-full items-center gap-2.5 overflow-hidden rounded-xl px-2.5 text-[length:var(--ai4j-font-size-body)] transition-colors cursor-pointer",
                navPage === `plugin:${panel.key}`
                  ? "bg-[var(--ai4j-alpha-soft)] font-medium text-[var(--ai4j-text-primary)]"
                  : "text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]",
              )}
            >
              <Puzzle className="h-4 w-4 shrink-0 text-[var(--ai4j-accent)]" />
              <span className="min-w-0 flex-1 truncate whitespace-nowrap text-left">{panel.title}</span>
            </button>
          ))}
      </nav>

      {/* Workspaces & Sessions Tree (visible smoothly when expanded) */}
      {open && (
        <div className="flex min-h-0 flex-1 flex-col border-t border-[var(--ai4j-border-subtle)] pt-2.5">
          {/* Section Header */}
          <div className="flex items-center justify-between gap-1 px-[var(--ai4j-space-md)] pb-1.5">
            {searchOpen ? (
              <div className="flex h-[var(--ai4j-control-h-sm)] min-w-0 flex-1 items-center gap-1.5 rounded-lg border border-[var(--ai4j-border-strong)] bg-[var(--ai4j-surface-0)] px-2">
                <Search className="h-3 w-3 shrink-0 text-[var(--ai4j-text-dim)]" />
                <input
                  ref={searchInputRef}
                  type="text"
                  value={searchQuery}
                  onChange={(e) => setSearchQuery(e.target.value)}
                  onKeyDown={(e) => {
                    if (e.key === "Escape") {
                      setSearchQuery("")
                      setSearchOpen(false)
                    }
                  }}
                  placeholder={t("sidebar.searchPlaceholder")}
                  className="min-w-0 flex-1 bg-transparent text-[12px] text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] focus:outline-none"
                />
                <button
                  type="button"
                  onClick={() => {
                    setSearchQuery("")
                    setSearchOpen(false)
                  }}
                  aria-label={t("common.clearSearch")}
                  className="text-[var(--ai4j-text-dim)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                >
                  <X className="h-3 w-3" />
                </button>
              </div>
            ) : (
              <>
                <span className="px-1 text-[11px] font-medium tracking-wide whitespace-nowrap text-[var(--ai4j-text-dim)]">
                  {t("sidebar.workspaces")}
                </span>
                <div className="flex items-center gap-0.5">
                  <Tip content={t("sidebar.searchSessions")}>
                    <button
                      type="button"
                      onClick={() => {
                        pendingSearchFocusRef.current = true
                        setSearchOpen(true)
                      }}
                      className="rounded-md p-1 text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                    >
                      <Search className="h-3.5 w-3.5" />
                    </button>
                  </Tip>

                  <DropdownMenu>
                    <Tip content={t("sidebar.archiveFilter")}>
                      <DropdownMenuTrigger asChild>
                        <button
                          type="button"
                          className={cn(
                            "rounded-md p-1 transition-colors cursor-pointer",
                            archiveFilter !== "active"
                              ? "bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]"
                              : "text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
                          )}
                        >
                          <SlidersHorizontal className="h-3.5 w-3.5" />
                        </button>
                      </DropdownMenuTrigger>
                    </Tip>
                    <DropdownMenuContent align="end" className="w-36">
                      {(
                        [
                          ["active", t("sidebar.hideArchived")],
                          ["all", t("sidebar.showAll")],
                          ["archived", t("sidebar.onlyArchived")],
                        ] as const
                      ).map(([val, label]) => (
                        <DropdownMenuItem key={val} onSelect={() => setArchiveFilter(val)}>
                          <span className="flex-1">{label}</span>
                          {archiveFilter === val && <Check className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />}
                        </DropdownMenuItem>
                      ))}
                    </DropdownMenuContent>
                  </DropdownMenu>

                  <Tip content={t("sidebar.createWorkspace")}>
                    <button
                      type="button"
                      onClick={onOpenCreateWorkspace}
                      className="rounded-md p-1 text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                    >
                      <FolderPlus className="h-3.5 w-3.5" />
                    </button>
                  </Tip>

                  <Tip content={t("sidebar.refreshSessions")}>
                    <button
                      type="button"
                      onClick={handleRefreshClick}
                      className="rounded-md p-1 text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                    >
                      <RefreshCw className={cn("h-3 w-3", refreshSpinning && "animate-spin text-[var(--ai4j-accent)]")} />
                    </button>
                  </Tip>
                </div>
              </>
            )}
          </div>

          {/* Workspace Tree & Sessions */}
          <div className="ai4j-scroll-fade-b min-h-0 flex-1 space-y-0.5 overflow-y-auto px-2 pb-5 [scrollbar-color:transparent_transparent] hover:[scrollbar-color:rgba(161,161,170,0.35)_transparent] [scrollbar-width:thin]">
            {orderedWorkspaces.map((w) => {
              const active = isWorkspaceActive(w)
              const expanded = active && workspaceExpanded
              const displayName = isNoProjectWorkspace(w.workspace) ? t("workspacePicker.noProject") : resolveDisplayWorkspaceName(w.workspaceName || workspaceName, t("appWave3.defaultWorkspace"))
              const isSwitchingThis = Boolean(
                switchingWorkspacePath &&
                  w.workspace &&
                  switchingWorkspacePath.toLowerCase() === w.workspace.toLowerCase(),
              )
              const workspaceRunning =
                Boolean(w.busy) ||
                (active &&
                  (activeSessionBusy ||
                    sessions.some((s) => Boolean(s.running) || s.status === "running")))

              return (
                <div key={w.workspace || displayName}>
                  <div
                    className={cn(
                      "group flex items-center gap-1 rounded-lg px-1.5 py-1 text-[12.5px] transition-colors",
                      active
                        ? "font-medium text-[var(--ai4j-text-primary)] hover:bg-[var(--ai4j-alpha-subtle)]"
                        : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]",
                    )}
                  >
                    <button
                      type="button"
                      disabled={Boolean(switchingWorkspacePath)}
                      onClick={() => {
                        if (active) {
                          setWorkspaceExpanded((v) => !v)
                        } else if (w.workspace) {
                          setWorkspaceExpanded(true)
                          onSwitchWorkspace(w.workspace)
                        }
                      }}
                      title={w.sourceUrl || w.workspace || displayName}
                      className="flex min-w-0 flex-1 items-center gap-1.5 text-left disabled:opacity-65 cursor-pointer"
                    >
                      {isSwitchingThis ? (
                        <Loader2 className="h-3.5 w-3.5 shrink-0 animate-spin text-[var(--ai4j-accent)]" />
                      ) : expanded ? (
                        <ChevronDown className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
                      ) : (
                        <ChevronRight className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
                      )}
                      {renderWorkspaceIcon(w.sourceType, expanded)}
                      <span className="truncate">{displayName}</span>
                      <WorkspaceAttentionIndicator
                        summary={active ? attention.workspaceSummary : null}
                        fallbackRunning={workspaceRunning}
                      />
                      {w.sourceType === "ssh" && (
                        <span className="shrink-0 rounded bg-emerald-500/12 px-1 py-0.5 font-mono text-[9.5px] font-semibold text-emerald-600 dark:text-emerald-400">
                          SSH
                        </span>
                      )}
                      {w.sourceType === "github" && (
                        <span className="shrink-0 rounded bg-violet-500/12 px-1 py-0.5 text-[9px] font-medium text-violet-600 dark:text-violet-400">
                          {t("sidebar.tagGit")}
                        </span>
                      )}
                      {w.sourceType === "cloud" && (
                        <span className="shrink-0 rounded bg-sky-500/12 px-1 py-0.5 text-[9px] font-medium text-sky-600 dark:text-sky-400">
                          {t("sidebar.tagCloud")}
                        </span>
                      )}
                      {w.sourceType === "upload" && (
                        <span className="shrink-0 rounded bg-amber-500/12 px-1 py-0.5 text-[9px] font-medium text-amber-600 dark:text-amber-400">
                          {t("sidebar.tagUpload")}
                        </span>
                      )}
                    </button>

                    <WorkspaceRowActions
                      workspace={w}
                      displayName={displayName}
                      active={active}
                      onNewSession={onNewSession}
                      onEditWorkspace={onEditWorkspace}
                      onRequestRemove={setRemoveModalWorkspace}
                    />
                  </div>

                  {expanded && (
                    <div className="mt-0.5 mb-1 space-y-0.5 pl-2.5">
                      {filteredSessions.length === 0 ? (
                        <div className="px-2.5 py-3 text-center text-[11.5px] text-[var(--ai4j-text-dim)]">
                          {sessionsLoading
                            ? t("sidebar.loadingSessions")
                            : searchQuery.trim()
                              ? t("sidebar.noMatchingSessions")
                              : archiveFilter === "archived"
                                ? t("sidebar.noArchivedSessions")
                                : t("sidebar.noHistorySessions")}
                        </div>
                      ) : (
                        <>
                          {pinnedSessions.map((row) => renderSessionRow(row.session, row.depth))}
                          {pinnedSessions.length > 0 && effectiveRegularVisible.length > 0 && (
                            <div className="mx-2 my-1 h-px bg-[var(--ai4j-border-subtle)]" />
                          )}
                          {effectiveRegularVisible.map((row) => renderSessionRow(row.session, row.depth))}

                          {!searchQuery.trim() && hiddenRegularCount > 0 && (
                            <button
                              type="button"
                              onClick={() => setVisibleLimit((v) => v + 10)}
                              className="w-full rounded-lg px-2.5 py-1 text-left text-[11.5px] text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                            >
                              {t("sidebar.showMoreSessions", { count: hiddenRegularCount })}
                            </button>
                          )}
                          {!searchQuery.trim() &&
                            visibleLimit > 6 &&
                            regularSessions.length > 6 &&
                            hiddenRegularCount === 0 && (
                              <button
                                type="button"
                                onClick={() => setVisibleLimit(6)}
                                className="w-full rounded-lg px-2.5 py-1 text-left text-[11.5px] text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                              >
                                {t("sidebar.collapseHistory")}
                              </button>
                            )}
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

      {/* Pinned Footer — Settings + Language Toggle + Theme Toggle */}
      <div
        className={cn(
          "flex shrink-0 items-center border-t border-[var(--ai4j-border-subtle)]",
          open ? "justify-between px-2.5 py-2" : "flex-col gap-1.5 px-2 py-2.5",
        )}
      >
        {open ? (
          <>
            <button
              type="button"
              onClick={() => onSelectNav("settings")}
              title={connected ? t("sidebar.daemonConnected") : t("sidebar.daemonReconnecting")}
              className={cn(
                "flex h-8 min-w-0 flex-1 items-center gap-2 overflow-hidden rounded-lg px-2 text-[12.5px] transition-colors cursor-pointer",
                navPage === "settings"
                  ? "bg-[var(--ai4j-alpha-soft)] font-medium text-[var(--ai4j-text-primary)]"
                  : "text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]",
              )}
            >
              <Settings className="h-3.5 w-3.5 shrink-0" />
              <span className="truncate whitespace-nowrap font-medium">{t("sidebar.settings")}</span>
              <span
                className={cn(
                  "h-1.5 w-1.5 shrink-0 rounded-full",
                  connected ? "bg-emerald-500" : "bg-amber-400",
                )}
              />
            </button>

            <div className="flex shrink-0 items-center gap-0.5">
              <Tip content={t("common.switchLanguage")}>
                <button
                  type="button"
                  onClick={() => toggleAppLanguage()}
                  aria-label={t("common.switchLanguage")}
                  className="inline-flex h-8 items-center gap-1 rounded-lg px-1.5 font-mono text-[11px] font-medium text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] active:scale-95 cursor-pointer"
                >
                  <Languages className="h-3.5 w-3.5" />
                  <span>{isEn ? "EN" : "中"}</span>
                </button>
              </Tip>

              <Tip content={t("common.toggleTheme")}>
                <button
                  type="button"
                  onClick={onToggleTheme}
                  aria-label={t("common.toggleTheme")}
                  className="flex h-8 w-8 items-center justify-center rounded-lg text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] active:scale-95 cursor-pointer"
                >
                  {theme === "light" ? <Moon className="h-3.5 w-3.5" /> : <Sun className="h-3.5 w-3.5" />}
                </button>
              </Tip>
            </div>
          </>
        ) : (
          <>
            <Tip content={t("common.switchLanguage")} side="right">
              <button
                type="button"
                onClick={() => toggleAppLanguage()}
                aria-label={t("common.switchLanguage")}
                className="flex h-9 w-9 items-center justify-center rounded-xl font-mono text-[11px] font-semibold text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] active:scale-95 cursor-pointer"
              >
                {isEn ? "EN" : "中"}
              </button>
            </Tip>
            <Tip content={t("common.toggleTheme")} side="right">
              <button
                type="button"
                onClick={onToggleTheme}
                aria-label={t("common.toggleTheme")}
                className="flex h-9 w-9 items-center justify-center rounded-xl text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] active:scale-95 cursor-pointer"
              >
                {theme === "light" ? <Moon className="h-4 w-4" /> : <Sun className="h-4 w-4" />}
              </button>
            </Tip>
            <Tip content={t("sidebar.settings")} side="right">
              <button
                type="button"
                onClick={() => onSelectNav("settings")}
                aria-label={t("sidebar.settings")}
                className={cn(
                  "relative flex h-9 w-9 items-center justify-center rounded-xl transition-colors active:scale-95 cursor-pointer",
                  navPage === "settings"
                    ? "bg-[var(--ai4j-alpha-soft)] text-[var(--ai4j-text-primary)]"
                    : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
                )}
              >
                <Settings className="h-4 w-4" />
                <span
                  className={cn(
                    "absolute right-1.5 bottom-1.5 h-2 w-2 rounded-full ring-2 ring-[var(--ai4j-surface-1)]",
                    connected ? "bg-emerald-500" : "bg-amber-400",
                  )}
                />
              </button>
            </Tip>
          </>
        )}
      </div>

      {/* Delete Session Confirmation Modal */}
      <Dialog
        open={Boolean(deleteModalSession)}
        onOpenChange={(next) => {
          if (!next && !deletingSession) setDeleteModalSession(null)
        }}
      >
        <DialogContent className="max-w-[400px]">
          <DialogHeader>
            <div className="mb-1.5 flex items-center gap-2.5">
              <div className="flex h-9 w-9 shrink-0 items-center justify-center rounded-xl bg-[var(--ai4j-danger-soft)] text-[var(--ai4j-danger)]">
                <Trash2 className="h-4.5 w-4.5" />
              </div>
              <DialogTitle>{t("sidebar.confirmDeleteSession")}</DialogTitle>
            </div>
            <DialogDescription>{t("sidebar.deleteSessionDesc")}</DialogDescription>
          </DialogHeader>
          {deleteModalSession && (
            <div className="mt-3 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-3 py-2 text-[12.5px] font-medium text-[var(--ai4j-text-primary)]">
              <div className="truncate">{deleteModalSession.title}</div>
            </div>
          )}
          <DialogFooter>
            <Button
              type="button"
              variant="outline"
              size="sm"
              disabled={deletingSession}
              onClick={() => setDeleteModalSession(null)}
            >
              {t("common.cancel")}
            </Button>
            <Button
              type="button"
              variant="destructive"
              size="sm"
              disabled={deletingSession}
              onClick={async () => {
                if (!deleteModalSession || deletingSession) return
                setDeletingSession(true)
                try {
                  await onDeleteSession(deleteModalSession.sessionId)
                  setDeleteModalSession(null)
                } finally {
                  setDeletingSession(false)
                }
              }}
            >
              {deletingSession && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
              <span>{t("sidebar.confirmDeleteSession")}</span>
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>

      {/* Remove Workspace Confirmation Modal */}
      <Dialog
        open={Boolean(removeModalWorkspace)}
        onOpenChange={(next) => {
          if (!next && !removingWorkspace) setRemoveModalWorkspace(null)
        }}
      >
        <DialogContent className="max-w-[420px]">
          <DialogHeader>
            <div className="mb-1.5 flex items-center gap-2.5">
              <div className="flex h-9 w-9 shrink-0 items-center justify-center rounded-xl bg-[var(--ai4j-danger-soft)] text-[var(--ai4j-danger)]">
                <Folder className="h-4.5 w-4.5" />
              </div>
              <DialogTitle>{t("sidebar.confirmRemoveWorkspace")}</DialogTitle>
            </div>
            <DialogDescription>{t("sidebar.removeWorkspaceDesc")}</DialogDescription>
          </DialogHeader>
          {removeModalWorkspace && (
            <div className="mt-3 space-y-0.5 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-3 py-2">
              <div className="truncate text-[12.5px] font-medium text-[var(--ai4j-text-primary)]">
                {removeModalWorkspace.name}
              </div>
              <div className="truncate font-mono text-[11px] text-[var(--ai4j-text-muted)]">
                {removeModalWorkspace.path}
              </div>
            </div>
          )}
          <DialogFooter>
            <Button
              type="button"
              variant="outline"
              size="sm"
              disabled={removingWorkspace}
              onClick={() => setRemoveModalWorkspace(null)}
            >
              {t("common.cancel")}
            </Button>
            <Button
              type="button"
              variant="destructive"
              size="sm"
              disabled={removingWorkspace}
              onClick={async () => {
                if (!removeModalWorkspace || removingWorkspace) return
                setRemovingWorkspace(true)
                try {
                  await onRemoveWorkspace(removeModalWorkspace.path)
                  setRemoveModalWorkspace(null)
                } finally {
                  setRemovingWorkspace(false)
                }
              }}
            >
              {removingWorkspace && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
              <span>{t("common.confirmRemove")}</span>
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </aside>
  )
}

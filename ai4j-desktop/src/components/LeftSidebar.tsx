import {
  Archive,
  ArchiveRestore,
  BarChart3,
  Brain,
  Check,
  ChevronDown,
  ChevronRight,
  Cloud,
  Copy,
  Cpu,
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
import { handleTitlebarMouseDown, isMacPlatform, isTauriDesktop } from "@/components/WindowControls"
import { toggleAppLanguage } from "@/i18n"
import { cn, formatRelativeTime } from "@/lib/utils"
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
  const raw = (s.summary || "")
    .replace(/^#+\s*/g, "")
    .replace(/^Goal\s+Continue the current coding session\.?\s*/i, "")
    .trim()
  if (
    !raw ||
    /^constraints\s*(&|and)\s*preferences/i.test(raw) ||
    raw === s.sessionId
  ) {
    return unnamedFallback
  }
  return raw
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
      <FolderOpen className="h-3.5 w-3.5 shrink-0 text-blue-500/85" />
    ) : (
      <Folder className="h-3.5 w-3.5 shrink-0 text-zinc-400" />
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

    const liveStatus = isCurrent
      ? activePendingApprovalCount > 0
        ? "awaiting_approval"
        : activePendingQuestionCount > 0
          ? "awaiting_question"
          : activeSessionBusy
            ? "running"
            : "idle"
      : s.running
        ? "running"
        : (s.status || "idle")

    return (
      <div
        key={s.sessionId}
        className={cn(
          "group relative flex items-center gap-1.5 rounded-lg px-2 py-[6px] text-[12.5px] transition-colors",
          depth === 1 && "ml-3.5 border-l border-zinc-200/85 pl-2 dark:border-zinc-800",
          depth >= 2 && "ml-6 border-l border-zinc-200/85 pl-2 dark:border-zinc-800",
          isActiveNav
            ? "bg-zinc-200/75 font-medium text-zinc-900 dark:bg-zinc-800/90 dark:text-zinc-100"
            : s.archived
              ? "text-zinc-400 hover:bg-zinc-200/40 dark:text-zinc-500 dark:hover:bg-zinc-800/40"
              : "text-zinc-600 hover:bg-zinc-200/50 hover:text-zinc-900 dark:text-zinc-400 dark:hover:bg-zinc-800/55 dark:hover:text-zinc-100",
        )}
      >
        {/* Leading Status / Fork / Pin Indicator */}
        <span className="flex h-3.5 w-3.5 shrink-0 items-center justify-center">
          {liveStatus === "awaiting_approval" || liveStatus === "awaiting_question" ? (
            <span
              title={
                liveStatus === "awaiting_approval"
                  ? t("sidebar.awaitingApproval")
                  : t("sidebar.awaitingQuestion")
              }
              className="h-2 w-2 animate-pulse rounded-full bg-amber-500"
            />
          ) : liveStatus === "running" ? (
            <span
              title={t("common.running")}
              className="h-2 w-2 animate-pulse rounded-full bg-emerald-500 shadow-[0_0_6px_rgba(16,185,129,0.65)]"
            />
          ) : isForked ? (
            <GitBranch className="h-3 w-3 text-violet-500/80 dark:text-violet-400/80" />
          ) : s.pinned && !s.archived ? (
            <Pin className="h-3 w-3 text-zinc-400" />
          ) : s.archived ? (
            <Archive className="h-3 w-3 opacity-60" />
          ) : (
            <span
              className={cn(
                "h-1.5 w-1.5 rounded-full transition-colors",
                isActiveNav
                  ? "bg-blue-500"
                  : "bg-transparent group-hover:bg-zinc-300 dark:group-hover:bg-zinc-600",
              )}
            />
          )}
        </span>

        {isRenaming ? (
          <input
            type="text"
            autoFocus
            value={renameDraft}
            onChange={(e) => setRenameDraft(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === "Enter") void handleSubmitRename(s.sessionId)
              if (e.key === "Escape") setRenamingSessionId(null)
            }}
            onBlur={() => void handleSubmitRename(s.sessionId)}
            className="min-w-0 flex-1 rounded bg-white px-1.5 py-0.5 text-[12px] text-zinc-900 ring-1 ring-blue-500 focus:outline-none dark:bg-zinc-900 dark:text-zinc-100"
          />
        ) : (
          <button
            type="button"
            onClick={() => onResumeSession(s.sessionId)}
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
            <span
              className={cn(
                "shrink-0 text-[10.5px] transition-opacity group-hover:hidden",
                liveStatus === "awaiting_approval" || liveStatus === "awaiting_question"
                  ? "font-medium text-amber-600 dark:text-amber-400"
                  : "text-zinc-400",
              )}
            >
              {liveStatus === "awaiting_approval"
                ? t("sidebar.awaitingApproval")
                : liveStatus === "awaiting_question"
                  ? t("sidebar.awaitingQuestion")
                  : formatRelativeTime(s.updatedAt)}
            </span>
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
                className="hidden shrink-0 rounded-md p-0.5 text-zinc-400 transition-colors hover:bg-zinc-300/60 hover:text-zinc-800 group-hover:inline-flex data-[state=open]:inline-flex data-[state=open]:bg-zinc-300/60 dark:hover:bg-zinc-700 dark:hover:text-zinc-100 cursor-pointer"
              >
                <MoreHorizontal className="h-3.5 w-3.5" />
              </button>
            </DropdownMenuTrigger>
            <DropdownMenuContent align="end" className="w-44">
              {!s.archived && (
                <DropdownMenuItem onSelect={() => void onPinSession(s.sessionId, !s.pinned)}>
                  {s.pinned ? (
                    <PinOff className="h-3.5 w-3.5 text-zinc-400" />
                  ) : (
                    <Pin className="h-3.5 w-3.5 text-zinc-400" />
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
                <Edit3 className="h-3.5 w-3.5 text-zinc-400" />
                <span>{t("sidebar.rename")}</span>
              </DropdownMenuItem>
              <DropdownMenuItem onSelect={() => void onAutoTitleSession(s.sessionId)}>
                <Sparkles className="h-3.5 w-3.5 text-blue-500" />
                <span>{t("sidebar.aiTitle")}</span>
              </DropdownMenuItem>

              <DropdownMenuSeparator />

              <DropdownMenuItem onSelect={() => onCopySessionId(s.sessionId)}>
                <Copy className="h-3.5 w-3.5 text-zinc-400" />
                <span>{t("sidebar.copySessionId")}</span>
              </DropdownMenuItem>
              <DropdownMenuItem onSelect={() => void onArchiveSession(s.sessionId, !s.archived)}>
                {s.archived ? (
                  <ArchiveRestore className="h-3.5 w-3.5 text-zinc-400" />
                ) : (
                  <Archive className="h-3.5 w-3.5 text-zinc-400" />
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

  // ---- UNIFIED SINGLE-DOM ANIMATED SIDEBAR (smooth custom width <-> 56px, zero lag during drag) ----
  return (
    <aside
      data-collapsed={!open ? "true" : "false"}
      style={{ width: open ? width : 56 }}
      className={cn(
        "flex h-full shrink-0 flex-col overflow-hidden border-r border-zinc-200/75 bg-[#F7F8FA] dark:border-zinc-800/80 dark:bg-[#111113]",
        !dragging && "transition-[width] duration-200 ease-out",
      )}
    >
      {/* Top Brand + Collapse/Expand Toggle (single clean control when collapsed, zero duplicate!) */}
      <div
        data-tauri-drag-region
        onMouseDown={handleTitlebarMouseDown}
        className={cn("flex h-12 shrink-0 select-none items-center transition-[padding] duration-200", isTauriDesktop() && isMacPlatform() && "pt-3", open ? "justify-between px-3.5" : "justify-center px-2")}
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
                className="shrink-0 rounded-lg p-1.5 text-zinc-400 transition-colors hover:bg-zinc-200/65 hover:text-zinc-700 active:scale-95 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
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
              className="group relative flex h-9 w-9 items-center justify-center rounded-xl transition-colors hover:bg-zinc-200/70 active:scale-95 dark:hover:bg-zinc-800 cursor-pointer"
            >
              <span className="transition-opacity duration-150 group-hover:opacity-0">
                {brandMarkOnly}
              </span>
              <PanelLeftOpen className="absolute h-4 w-4 text-zinc-700 opacity-0 transition-opacity duration-150 group-hover:opacity-100 dark:text-zinc-200" />
            </button>
          </Tip>
        )}
      </div>

      {/* Primary CTA: + New Session (+ Collapsed Search Icon) */}
      <div className={cn("shrink-0 pb-2.5", open ? "px-3" : "flex flex-col items-center gap-1.5 px-2")}>
        <Tip content={t("sidebar.newSession")} shortcut="Shift+N" side="right" disabled={open}>
          <button
            type="button"
            onClick={onNewSession}
            className={cn(
              "group flex h-9 items-center overflow-hidden rounded-xl border border-zinc-200/90 bg-white text-[13px] font-medium text-zinc-700 shadow-[0_1px_2px_rgba(0,0,0,0.03)] transition-all hover:border-zinc-300 hover:bg-white hover:text-zinc-950 dark:hover:text-zinc-100 active:scale-[0.98] dark:border-zinc-800 dark:bg-zinc-900 dark:text-zinc-200 dark:hover:border-zinc-700 dark:hover:bg-zinc-800/90 cursor-pointer",
              open ? "w-full justify-between px-3" : "w-9 justify-center px-0",
            )}
          >
            <span className="flex items-center gap-2 whitespace-nowrap">
              <Plus className="h-4 w-4 shrink-0 text-zinc-500 transition-transform group-hover:scale-105" />
              {open && <span>{t("sidebar.newSession")}</span>}
            </span>
            {open && (
              <span className="font-mono text-[10.5px] text-zinc-400 opacity-0 transition-opacity group-hover:opacity-100">
                Shift+N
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
              className="flex h-9 w-9 items-center justify-center rounded-xl text-zinc-500 transition-colors hover:bg-zinc-200/65 hover:text-zinc-900 active:scale-95 dark:text-zinc-400 dark:hover:bg-zinc-800 dark:hover:text-zinc-100 cursor-pointer"
            >
              <Search className="h-4 w-4" />
            </button>
          </Tip>
        )}
      </div>

      {!open && <div className="mx-auto my-1 h-px w-6 bg-zinc-200/80 dark:bg-zinc-800" />}

      {/* Global Navigation */}
      <nav
        className={cn(
          "shrink-0 space-y-0.5 pb-2.5",
          open ? "px-2.5" : "flex flex-1 flex-col items-center gap-1 px-2 pt-1.5",
        )}
      >
        <Tip content={t("sidebar.harnessControl")} side="right" disabled={open}>
          <button
            type="button"
            onClick={() => onSelectNav("harness")}
            className={cn(
              "relative flex items-center overflow-hidden rounded-xl text-[13px] transition-colors active:scale-[0.98] cursor-pointer",
              open ? "h-8 w-full gap-2.5 px-2.5" : "h-9 w-9 justify-center",
              navPage === "harness"
                ? "bg-zinc-200/80 font-medium text-zinc-900 dark:bg-zinc-800/90 dark:text-zinc-100"
                : "text-zinc-600 hover:bg-zinc-200/50 hover:text-zinc-900 dark:text-zinc-400 dark:hover:bg-zinc-800/55 dark:hover:text-zinc-100",
            )}
          >
            <ShieldCheck className="h-4 w-4 shrink-0 text-zinc-500 dark:text-zinc-400" />
            {open && (
              <>
                <span className="min-w-0 flex-1 truncate whitespace-nowrap text-left">
                  {t("sidebar.harnessControl")}
                </span>
                {harnessAlertCount > 0 && (
                  <Badge
                    variant="default"
                    className="bg-amber-100 px-1.5 py-0 font-mono text-[10px] text-amber-800 dark:bg-amber-900/60 dark:text-amber-300"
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
              "relative flex items-center overflow-hidden rounded-xl text-[13px] transition-colors active:scale-[0.98] cursor-pointer",
              open ? "h-8 w-full gap-2.5 px-2.5" : "h-9 w-9 justify-center",
              navPage === "memory"
                ? "bg-zinc-200/80 font-medium text-zinc-900 dark:bg-zinc-800/90 dark:text-zinc-100"
                : "text-zinc-600 hover:bg-zinc-200/50 hover:text-zinc-900 dark:text-zinc-400 dark:hover:bg-zinc-800/55 dark:hover:text-zinc-100",
            )}
          >
            <Brain className="h-4 w-4 shrink-0 text-zinc-500 dark:text-zinc-400" />
            {open && (
              <span className="min-w-0 flex-1 truncate whitespace-nowrap text-left">
                {t("sidebar.memoryExplorer")}
              </span>
            )}
          </button>
        </Tip>

        <Tip
          content={`${t("sidebar.pluginsAndSkills")}${enabledPluginCount > 0 ? ` (${enabledPluginCount})` : ""}`}
          side="right"
          disabled={open}
        >
          <button
            type="button"
            onClick={() => onSelectNav("plugins")}
            className={cn(
              "relative flex items-center overflow-hidden rounded-xl text-[13px] transition-colors active:scale-[0.98] cursor-pointer",
              open ? "h-8 w-full gap-2.5 px-2.5" : "h-9 w-9 justify-center",
              navPage === "plugins"
                ? "bg-zinc-200/80 font-medium text-zinc-900 dark:bg-zinc-800/90 dark:text-zinc-100"
                : "text-zinc-600 hover:bg-zinc-200/50 hover:text-zinc-900 dark:text-zinc-400 dark:hover:bg-zinc-800/55 dark:hover:text-zinc-100",
            )}
          >
            <Puzzle className="h-4 w-4 shrink-0 text-zinc-500 dark:text-zinc-400" />
            {open && (
              <>
                <span className="min-w-0 flex-1 truncate whitespace-nowrap text-left">
                  {t("sidebar.pluginsAndSkills")}
                </span>
                {enabledPluginCount > 0 && (
                  <span className="rounded-full bg-zinc-200/75 px-1.5 py-0 font-mono text-[10.5px] text-zinc-500 dark:bg-zinc-800 dark:text-zinc-400">
                    {enabledPluginCount}
                  </span>
                )}
              </>
            )}
          </button>
        </Tip>

        {!open && (
          <Tip content={t("sidebar.modelsAndGateway")} side="right">
            <button
              type="button"
              onClick={() => onSelectNav("models")}
              className={cn(
                "flex h-9 w-9 items-center justify-center rounded-xl transition-colors active:scale-[0.98] cursor-pointer",
                navPage === "models"
                  ? "bg-zinc-200/80 text-zinc-900 dark:bg-zinc-800/90 dark:text-zinc-100"
                  : "text-zinc-500 hover:bg-zinc-200/60 hover:text-zinc-900 dark:hover:text-zinc-100 dark:text-zinc-400 dark:hover:bg-zinc-800",
              )}
            >
              <Cpu className="h-4 w-4" />
            </button>
          </Tip>
        )}

        {/* Plugin-contributed global main panels */}
        {open &&
          pluginMainPanels.map((panel) => (
            <button
              key={`plugin-nav:${panel.key}`}
              type="button"
              onClick={() => onSelectNav(`plugin:${panel.key}`)}
              className={cn(
                "flex h-8 w-full items-center gap-2.5 overflow-hidden rounded-xl px-2.5 text-[13px] transition-colors cursor-pointer",
                navPage === `plugin:${panel.key}`
                  ? "bg-zinc-200/80 font-medium text-zinc-900 dark:bg-zinc-800/90 dark:text-zinc-100"
                  : "text-zinc-600 hover:bg-zinc-200/50 hover:text-zinc-900 dark:text-zinc-400 dark:hover:bg-zinc-800/55 dark:hover:text-zinc-100",
              )}
            >
              <Puzzle className="h-4 w-4 shrink-0 text-blue-500" />
              <span className="min-w-0 flex-1 truncate whitespace-nowrap text-left">{panel.title}</span>
            </button>
          ))}

        {/* "More" Secondary Views Menu powered by Radix DropdownMenu */}
        {open && (
          <DropdownMenu>
            <DropdownMenuTrigger asChild>
              <button
                type="button"
                className={cn(
                  "flex h-8 w-full items-center gap-2.5 overflow-hidden rounded-xl px-2.5 text-[13px] transition-colors cursor-pointer",
                  navPage === "models" || (navPage === "workbench" && workbenchTab === "stats")
                    ? "bg-zinc-200/65 font-medium text-zinc-900 dark:bg-zinc-800/80 dark:text-zinc-100"
                    : "text-zinc-500 hover:bg-zinc-200/50 hover:text-zinc-900 dark:hover:text-zinc-100 dark:text-zinc-400 dark:hover:bg-zinc-800/55",
                )}
              >
                <MoreHorizontal className="h-4 w-4 shrink-0 text-zinc-400" />
                <span className="flex-1 whitespace-nowrap text-left">{t("common.more")}</span>
              </button>
            </DropdownMenuTrigger>
            <DropdownMenuContent align="start" side="right" className="w-48">
              <DropdownMenuItem onSelect={() => onSelectNav("models")}>
                <Cpu className="h-3.5 w-3.5 text-zinc-400" />
                <span className="flex-1">{t("sidebar.modelsAndGateway")}</span>
                {navPage === "models" && <Check className="h-3.5 w-3.5 text-blue-500" />}
              </DropdownMenuItem>
              <DropdownMenuItem onSelect={() => onSelectNav("workbench", "stats")}>
                <BarChart3 className="h-3.5 w-3.5 text-zinc-400" />
                <span className="flex-1">{t("sidebar.telemetryStats")}</span>
                {navPage === "workbench" && workbenchTab === "stats" && (
                  <Check className="h-3.5 w-3.5 text-blue-500" />
                )}
              </DropdownMenuItem>
            </DropdownMenuContent>
          </DropdownMenu>
        )}
      </nav>

      {/* Workspaces & Sessions Tree (visible smoothly when expanded) */}
      {open && (
        <div className="flex min-h-0 flex-1 flex-col border-t border-zinc-200/70 pt-2.5 dark:border-zinc-800/80">
          {/* Section Header */}
          <div className="flex items-center justify-between gap-1 px-3 pb-1.5">
            {searchOpen ? (
              <div className="flex h-7 min-w-0 flex-1 items-center gap-1.5 rounded-lg border border-zinc-300/90 bg-white px-2 dark:border-zinc-700 dark:bg-zinc-900">
                <Search className="h-3 w-3 shrink-0 text-zinc-400" />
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
                  className="min-w-0 flex-1 bg-transparent text-[12px] text-zinc-800 placeholder:text-zinc-400 focus:outline-none dark:text-zinc-100"
                />
                <button
                  type="button"
                  onClick={() => {
                    setSearchQuery("")
                    setSearchOpen(false)
                  }}
                  aria-label={t("common.clearSearch")}
                  className="text-zinc-400 hover:text-zinc-700 dark:hover:text-zinc-200 cursor-pointer"
                >
                  <X className="h-3 w-3" />
                </button>
              </div>
            ) : (
              <>
                <span className="px-1 text-[11px] font-medium tracking-wide whitespace-nowrap text-zinc-400">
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
                      className="rounded-md p-1 text-zinc-400 transition-colors hover:bg-zinc-200/60 hover:text-zinc-700 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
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
                              ? "bg-blue-50 text-blue-600 dark:bg-blue-500/16 dark:text-blue-400"
                              : "text-zinc-400 hover:bg-zinc-200/60 hover:text-zinc-700 dark:hover:bg-zinc-800 dark:hover:text-zinc-200",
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
                          {archiveFilter === val && <Check className="h-3.5 w-3.5 text-blue-500" />}
                        </DropdownMenuItem>
                      ))}
                    </DropdownMenuContent>
                  </DropdownMenu>

                  <Tip content={t("sidebar.createWorkspace")}>
                    <button
                      type="button"
                      onClick={onOpenCreateWorkspace}
                      className="rounded-md p-1 text-zinc-400 transition-colors hover:bg-zinc-200/60 hover:text-zinc-700 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
                    >
                      <FolderPlus className="h-3.5 w-3.5" />
                    </button>
                  </Tip>

                  <Tip content={t("sidebar.refreshSessions")}>
                    <button
                      type="button"
                      onClick={handleRefreshClick}
                      className="rounded-md p-1 text-zinc-400 transition-colors hover:bg-zinc-200/60 hover:text-zinc-700 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
                    >
                      <RefreshCw className={cn("h-3 w-3", refreshSpinning && "animate-spin text-blue-500")} />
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
              const displayName = w.workspaceName || workspaceName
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
                        ? "font-medium text-zinc-800 hover:bg-zinc-200/50 dark:text-zinc-100 dark:hover:bg-zinc-800/60"
                        : "text-zinc-500 hover:bg-zinc-200/45 hover:text-zinc-800 dark:text-zinc-400 dark:hover:bg-zinc-800/55 dark:hover:text-zinc-100",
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
                        <Loader2 className="h-3.5 w-3.5 shrink-0 animate-spin text-blue-500" />
                      ) : expanded ? (
                        <ChevronDown className="h-3.5 w-3.5 shrink-0 text-zinc-400" />
                      ) : (
                        <ChevronRight className="h-3.5 w-3.5 shrink-0 text-zinc-400" />
                      )}
                      {renderWorkspaceIcon(w.sourceType, expanded)}
                      <span className="truncate">{displayName}</span>
                      {workspaceRunning && (
                        <span
                          title={t("common.running")}
                          className="h-2 w-2 shrink-0 animate-pulse rounded-full bg-emerald-500 shadow-[0_0_6px_rgba(16,185,129,0.6)]"
                        />
                      )}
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

                    {active ? (
                      <Tip content={t("sidebar.newSessionIn", { name: displayName })}>
                        <button
                          type="button"
                          onClick={onNewSession}
                          className="hidden shrink-0 rounded p-0.5 text-zinc-400 hover:bg-zinc-300/60 hover:text-zinc-800 group-hover:inline-flex dark:hover:bg-zinc-700 dark:hover:text-zinc-100 cursor-pointer"
                        >
                          <Plus className="h-3.5 w-3.5" />
                        </button>
                      </Tip>
                    ) : (
                      w.workspace &&
                      w.sourceType !== "default" &&
                      displayName !== "默认工作区" && (
                        <Tip content={t("sidebar.removeWorkspace")}>
                          <button
                            type="button"
                            onClick={() =>
                              setRemoveModalWorkspace({
                                path: w.workspace!,
                                name: displayName,
                              })
                            }
                            className="hidden shrink-0 rounded p-0.5 text-zinc-400 hover:bg-zinc-300/60 hover:text-rose-600 dark:hover:text-rose-300 group-hover:inline-flex dark:hover:bg-zinc-700 cursor-pointer"
                          >
                            <X className="h-3 w-3" />
                          </button>
                        </Tip>
                      )
                    )}
                  </div>

                  {expanded && (
                    <div className="mt-0.5 mb-1 space-y-0.5 pl-2.5">
                      {filteredSessions.length === 0 ? (
                        <div className="px-2.5 py-3 text-center text-[11.5px] text-zinc-400">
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
                            <div className="mx-2 my-1 h-px bg-zinc-200/70 dark:bg-zinc-800/80" />
                          )}
                          {effectiveRegularVisible.map((row) => renderSessionRow(row.session, row.depth))}

                          {!searchQuery.trim() && hiddenRegularCount > 0 && (
                            <button
                              type="button"
                              onClick={() => setVisibleLimit((v) => v + 10)}
                              className="w-full rounded-lg px-2.5 py-1 text-left text-[11.5px] text-zinc-400 transition-colors hover:bg-zinc-200/40 hover:text-zinc-700 dark:hover:bg-zinc-800/50 dark:hover:text-zinc-200 cursor-pointer"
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
                                className="w-full rounded-lg px-2.5 py-1 text-left text-[11.5px] text-zinc-400 transition-colors hover:bg-zinc-200/40 hover:text-zinc-700 dark:hover:bg-zinc-800/50 dark:hover:text-zinc-200 cursor-pointer"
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
          "flex shrink-0 items-center border-t border-zinc-200/70 dark:border-zinc-800/80",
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
                  ? "bg-zinc-200/80 font-medium text-zinc-900 dark:bg-zinc-800 dark:text-zinc-100"
                  : "text-zinc-600 hover:bg-zinc-200/55 hover:text-zinc-900 dark:text-zinc-400 dark:hover:bg-zinc-800/60 dark:hover:text-zinc-100",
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
                  className="inline-flex h-8 items-center gap-1 rounded-lg px-1.5 font-mono text-[11px] font-medium text-zinc-500 transition-colors hover:bg-zinc-200/60 hover:text-zinc-900 active:scale-95 dark:text-zinc-400 dark:hover:bg-zinc-800 dark:hover:text-zinc-100 cursor-pointer"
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
                  className="flex h-8 w-8 items-center justify-center rounded-lg text-zinc-500 transition-colors hover:bg-zinc-200/60 hover:text-zinc-900 active:scale-95 dark:text-zinc-400 dark:hover:bg-zinc-800 dark:hover:text-zinc-100 cursor-pointer"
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
                className="flex h-9 w-9 items-center justify-center rounded-xl font-mono text-[11px] font-semibold text-zinc-500 transition-colors hover:bg-zinc-200/60 hover:text-zinc-900 active:scale-95 dark:text-zinc-400 dark:hover:bg-zinc-800 dark:hover:text-zinc-100 cursor-pointer"
              >
                {isEn ? "EN" : "中"}
              </button>
            </Tip>
            <Tip content={t("common.toggleTheme")} side="right">
              <button
                type="button"
                onClick={onToggleTheme}
                aria-label={t("common.toggleTheme")}
                className="flex h-9 w-9 items-center justify-center rounded-xl text-zinc-500 transition-colors hover:bg-zinc-200/60 hover:text-zinc-900 active:scale-95 dark:text-zinc-400 dark:hover:bg-zinc-800 dark:hover:text-zinc-100 cursor-pointer"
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
                    ? "bg-zinc-200/85 text-zinc-900 dark:bg-zinc-800 dark:text-zinc-100"
                    : "text-zinc-500 hover:bg-zinc-200/60 hover:text-zinc-900 dark:hover:text-zinc-100 dark:text-zinc-400 dark:hover:bg-zinc-800",
                )}
              >
                <Settings className="h-4 w-4" />
                <span
                  className={cn(
                    "absolute right-1.5 bottom-1.5 h-2 w-2 rounded-full ring-2 ring-[#F7F8FA] dark:ring-[#111113]",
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
              <div className="flex h-9 w-9 shrink-0 items-center justify-center rounded-xl bg-rose-50 text-rose-600 dark:bg-rose-500/14 dark:text-rose-400">
                <Trash2 className="h-4.5 w-4.5" />
              </div>
              <DialogTitle>{t("sidebar.confirmDeleteSession")}</DialogTitle>
            </div>
            <DialogDescription>{t("sidebar.deleteSessionDesc")}</DialogDescription>
          </DialogHeader>
          {deleteModalSession && (
            <div className="mt-3 rounded-xl border border-zinc-200/80 bg-zinc-50/80 px-3 py-2 text-[12.5px] font-medium text-zinc-800 dark:border-zinc-800 dark:bg-zinc-900/70 dark:text-zinc-200">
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
              <div className="flex h-9 w-9 shrink-0 items-center justify-center rounded-xl bg-rose-50 text-rose-600 dark:bg-rose-500/14 dark:text-rose-400">
                <Folder className="h-4.5 w-4.5" />
              </div>
              <DialogTitle>{t("sidebar.confirmRemoveWorkspace")}</DialogTitle>
            </div>
            <DialogDescription>{t("sidebar.removeWorkspaceDesc")}</DialogDescription>
          </DialogHeader>
          {removeModalWorkspace && (
            <div className="mt-3 space-y-0.5 rounded-xl border border-zinc-200/80 bg-zinc-50/80 px-3 py-2 dark:border-zinc-800 dark:bg-zinc-900/70">
              <div className="truncate text-[12.5px] font-medium text-zinc-800 dark:text-zinc-200">
                {removeModalWorkspace.name}
              </div>
              <div className="truncate font-mono text-[11px] text-zinc-500 dark:text-zinc-400">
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

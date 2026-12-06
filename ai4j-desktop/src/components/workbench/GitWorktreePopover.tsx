import {
  Check,
  ChevronDown,
  GitBranch,
  GitMerge,
  Loader2,
  Plus,
  Search,
  Trash2,
} from "lucide-react"
import { useCallback, useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import {
  EMPTY_GIT_STATE,
  type GitWorktreeClient,
  type GitWorktreeItem,
  normalizeWorkspaceGitState,
  type WorkspaceGitState,
} from "@/api/gitWorktreeClient"
import { Popover, PopoverContent, PopoverTrigger } from "@/components/ui/popover"
import { cn } from "@/lib/utils"

interface GitWorktreePopoverProps {
  gitClient: GitWorktreeClient
  workspacePath: string | null
  fallbackBranch?: string | null
  fallbackDirtyCount?: number
  bordered?: boolean
  compact?: boolean
  side?: "top" | "bottom"
  align?: "start" | "end"
  onSwitchWorkspace: (path: string) => void
  onBranchChanged?: () => void
  onToast?: (msg: string) => void
}

export function GitWorktreePopover({
  gitClient,
  workspacePath,
  fallbackBranch = null,
  fallbackDirtyCount = 0,
  bordered = false,
  compact = false,
  side = "top",
  align = "start",
  onSwitchWorkspace,
  onBranchChanged,
  onToast,
}: GitWorktreePopoverProps) {
  const { t } = useTranslation()
  const [open, setOpen] = useState(false)
  const [loading, setLoading] = useState(false)
  const [busyAction, setBusyAction] = useState<string | null>(null)
  const [state, setState] = useState<WorkspaceGitState>(EMPTY_GIT_STATE)
  const [branchQuery, setBranchQuery] = useState("")
  const [creatingWorktree, setCreatingWorktree] = useState(false)
  const [newBranchName, setNewBranchName] = useState("")
  const [confirmRemovePath, setConfirmRemovePath] = useState<string | null>(null)
  const searchInputRef = useRef<HTMLInputElement | null>(null)

  const refreshState = useCallback(async () => {
    if (!workspacePath) {
      setState(EMPTY_GIT_STATE)
      return
    }
    setLoading(true)
    try {
      const next = await gitClient.getGitState()
      setState(normalizeWorkspaceGitState(next))
    } catch {
      // Keep fallback branch display when daemon is offline or older
    } finally {
      setLoading(false)
    }
  }, [gitClient, workspacePath])

  useEffect(() => {
    void refreshState()
  }, [refreshState])

  useEffect(() => {
    if (!open) {
      setBranchQuery("")
      setCreatingWorktree(false)
      setNewBranchName("")
      setConfirmRemovePath(null)
      return
    }
    void refreshState()
    const timer = window.setTimeout(() => searchInputRef.current?.focus(), 30)
    return () => window.clearTimeout(timer)
  }, [open, refreshState])

  const displayBranch = state.currentBranch || fallbackBranch || ""
  const dirtyCount = state.isGitRepo ? (state.dirtyCount ?? 0) : fallbackDirtyCount
  const worktrees = Array.isArray(state.worktrees) ? state.worktrees : []
  const branches = Array.isArray(state.branches) ? state.branches : []
  const secondaryCount = useMemo(
    () => worktrees.filter((w) => !w.isMain).length,
    [worktrees],
  )

  const filteredBranches = useMemo(() => {
    const q = branchQuery.trim().toLowerCase()
    if (!q) return branches
    return branches.filter((b) => b.toLowerCase().includes(q))
  }, [branches, branchQuery])

  if (!displayBranch && !state.isGitRepo) {
    return null
  }

  const handleCheckout = async (branch: string, create = false) => {
    setBusyAction(`checkout:${branch}`)
    try {
      const res = await gitClient.checkoutBranch(branch, create)
      setState(res.gitState)
      onToast?.(t("worktree.checkedOutToast", { branch }))
      onBranchChanged?.()
      setOpen(false)
    } catch (err) {
      onToast?.(err instanceof Error ? err.message : String(err))
    } finally {
      setBusyAction(null)
    }
  }

  const handleCreateWorktree = async (rawBranch: string) => {
    const clean = rawBranch.trim()
    if (!clean) return
    setBusyAction(`create:${clean}`)
    try {
      const res = await gitClient.createWorktree(clean)
      setState(res.gitState)
      onToast?.(t("worktree.createdToast", { branch: res.worktree.branch }))
      setOpen(false)
      onSwitchWorkspace(res.worktree.path)
    } catch (err) {
      onToast?.(err instanceof Error ? err.message : String(err))
    } finally {
      setBusyAction(null)
    }
  }

  const handleMergeWorktree = async (wt: GitWorktreeItem) => {
    setBusyAction(`merge:${wt.path}`)
    try {
      const res = await gitClient.mergeWorktree(wt.branch, wt.path, false)
      setState(res.gitState)
      onToast?.(t("worktree.mergedToast", { branch: wt.branch }))
      onBranchChanged?.()
    } catch (err) {
      onToast?.(err instanceof Error ? err.message : String(err))
    } finally {
      setBusyAction(null)
    }
  }

  const handleRemoveWorktree = async (wt: GitWorktreeItem) => {
    setBusyAction(`remove:${wt.path}`)
    try {
      const res = await gitClient.removeWorktree(wt.path, false)
      setState(res.gitState)
      setConfirmRemovePath(null)
      onToast?.(t("worktree.removedToast", { branch: wt.branch }))
      if (wt.isCurrent && res.mainRepoRoot) {
        setOpen(false)
        onSwitchWorkspace(res.mainRepoRoot)
      }
    } catch (err) {
      onToast?.(err instanceof Error ? err.message : String(err))
    } finally {
      setBusyAction(null)
    }
  }

  return (
    <Popover open={open} onOpenChange={setOpen}>
      <PopoverTrigger asChild>
        <button
          type="button"
          data-testid="git-worktree-trigger"
          title={t("worktree.triggerTip")}
          className={cn(
            "inline-flex min-w-0 items-center gap-1.5 rounded-lg font-mono text-[11.5px] transition-colors active:scale-[0.98] cursor-pointer",
            compact ? "h-6 px-2" : "h-7 px-2.5",
            bordered
              ? "border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] text-[var(--ai4j-text-secondary)] hover:border-[var(--ai4j-border-strong)] hover:bg-[var(--ai4j-surface-2)] hover:text-[var(--ai4j-text-primary)]"
              : "text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
            state.isSecondaryWorktree && "text-[var(--ai4j-accent)]",
            open && "bg-[var(--ai4j-alpha-soft)] text-[var(--ai4j-text-primary)]",
          )}
        >
          <GitBranch className="h-3.5 w-3.5 shrink-0 opacity-80" />
          <span className="max-w-[130px] truncate font-medium">{displayBranch}</span>
          {secondaryCount > 0 && (
            <span className="rounded bg-[var(--ai4j-surface-2)] px-1 text-[10px] tabular-nums text-[var(--ai4j-text-muted)]">
              {secondaryCount + 1}
            </span>
          )}
          {dirtyCount > 0 && (
            <span className="rounded bg-amber-500/15 px-1 text-[10px] font-medium tabular-nums text-amber-700 dark:text-amber-300">
              {dirtyCount}
            </span>
          )}
          <ChevronDown
            className={cn(
              "h-3 w-3 shrink-0 text-[var(--ai4j-text-dim)] transition-transform",
              open && "rotate-180",
            )}
          />
        </button>
      </PopoverTrigger>

      <PopoverContent
        side={side}
        align={align}
        sideOffset={6}
        className="w-[336px] overflow-hidden rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-overlay)] p-0 shadow-[var(--ai4j-shadow-md)] backdrop-blur-md"
      >
        {/* Top Branch Search + New Worktree Trigger */}
        <div className="flex items-center gap-2 border-b border-[var(--ai4j-border-subtle)] px-3 py-2">
          <Search className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
          <input
            ref={searchInputRef}
            type="text"
            value={branchQuery}
            onChange={(e) => setBranchQuery(e.target.value)}
            placeholder={t("worktree.searchBranch")}
            className="min-w-0 flex-1 bg-transparent text-[12.5px] text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] focus:outline-none"
          />
          {loading && <Loader2 className="h-3.5 w-3.5 shrink-0 animate-spin text-[var(--ai4j-text-dim)]" />}
        </div>

        <div className="max-h-[340px] overflow-y-auto p-1.5 space-y-2.5">
          {/* Section 1: Active Worktrees */}
          <div>
            <div className="flex items-center justify-between px-2 pb-1">
              <span className="text-[10.5px] font-semibold tracking-wider text-[var(--ai4j-text-dim)] uppercase">
                {t("worktree.activeWorktrees")}
              </span>
              <button
                type="button"
                data-testid="worktree-create-toggle"
                onClick={() => setCreatingWorktree((v) => !v)}
                className="inline-flex items-center gap-1 rounded-md px-1.5 py-0.5 text-[11px] font-medium text-[var(--ai4j-accent)] transition-colors hover:bg-[var(--ai4j-accent-soft)] cursor-pointer"
              >
                <Plus className="h-3 w-3" />
                <span>{t("worktree.createNew")}</span>
              </button>
            </div>

            {creatingWorktree && (
              <div className="mb-1.5 flex items-center gap-1.5 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-1.5">
                <input
                  type="text"
                  value={newBranchName}
                  onChange={(e) => setNewBranchName(e.target.value)}
                  onKeyDown={(e) => {
                    if (e.key === "Enter" && newBranchName.trim()) {
                      e.preventDefault()
                      void handleCreateWorktree(newBranchName)
                    }
                  }}
                  placeholder={t("worktree.branchNamePlaceholder")}
                  className="min-w-0 flex-1 bg-transparent px-1.5 font-mono text-[11.5px] text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] focus:outline-none"
                />
                <button
                  type="button"
                  disabled={!newBranchName.trim() || busyAction !== null}
                  onClick={() => void handleCreateWorktree(newBranchName)}
                  className="shrink-0 rounded-md bg-[var(--ai4j-accent)] px-2 py-1 text-[11px] font-medium text-[var(--ai4j-accent-fg)] transition-opacity hover:opacity-90 disabled:opacity-45 cursor-pointer"
                >
                  {busyAction?.startsWith("create:") ? (
                    <Loader2 className="h-3 w-3 animate-spin" />
                  ) : (
                    t("worktree.createBtn")
                  )}
                </button>
              </div>
            )}

            <div className="space-y-0.5">
              {worktrees.map((wt) => {
                const isConfirming = confirmRemovePath === wt.path
                const isBusy =
                  busyAction === `merge:${wt.path}` || busyAction === `remove:${wt.path}`
                return (
                  <div
                    key={wt.path}
                    className={cn(
                      "group rounded-lg px-2 py-1.5 transition-colors",
                      wt.isCurrent
                        ? "bg-[var(--ai4j-alpha-soft)]"
                        : "hover:bg-[var(--ai4j-alpha-subtle)]",
                    )}
                  >
                    <div className="flex items-center justify-between gap-2">
                      <button
                        type="button"
                        onClick={() => {
                          if (!wt.isCurrent) {
                            setOpen(false)
                            onSwitchWorkspace(wt.path)
                          }
                        }}
                        title={wt.path}
                        className="flex min-w-0 flex-1 items-center gap-1.5 text-left cursor-pointer"
                      >
                        <GitBranch
                          className={cn(
                            "h-3.5 w-3.5 shrink-0",
                            wt.isCurrent ? "text-[var(--ai4j-accent)]" : "text-[var(--ai4j-text-dim)]",
                          )}
                        />
                        <span className="truncate font-mono text-[12px] font-medium text-[var(--ai4j-text-primary)]">
                          {wt.branch}
                        </span>
                        {wt.isMain && (
                          <span className="shrink-0 rounded bg-[var(--ai4j-surface-2)] px-1 py-[1px] text-[9.5px] text-[var(--ai4j-text-muted)]">
                            {t("worktree.mainTreeBadge")}
                          </span>
                        )}
                        {wt.dirtyCount > 0 && (
                          <span className="shrink-0 rounded bg-amber-500/15 px-1 py-[1px] font-mono text-[9.5px] tabular-nums text-amber-700 dark:text-amber-300">
                            {t("worktree.dirtyCount", { count: wt.dirtyCount })}
                          </span>
                        )}
                      </button>

                      <div className="flex shrink-0 items-center gap-1">
                        {wt.isCurrent && <Check className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />}
                        {!wt.isMain && !isBusy && (
                          <>
                            <button
                              type="button"
                              title={t("worktree.mergeIntoMain")}
                              onClick={() => void handleMergeWorktree(wt)}
                              className="rounded p-1 text-[var(--ai4j-text-dim)] opacity-0 transition-opacity hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] group-hover:opacity-100 cursor-pointer"
                            >
                              <GitMerge className="h-3 w-3" />
                            </button>
                            <button
                              type="button"
                              title={t("worktree.removeTree")}
                              onClick={() =>
                                setConfirmRemovePath(isConfirming ? null : wt.path)
                              }
                              className="rounded p-1 text-[var(--ai4j-text-dim)] opacity-0 transition-opacity hover:bg-rose-500/15 hover:text-rose-500 group-hover:opacity-100 cursor-pointer"
                            >
                              <Trash2 className="h-3 w-3" />
                            </button>
                          </>
                        )}
                        {isBusy && <Loader2 className="h-3 w-3 animate-spin text-[var(--ai4j-accent)]" />}
                      </div>
                    </div>

                    {isConfirming && (
                      <div className="mt-1.5 flex items-center justify-between gap-2 rounded-md border border-rose-500/30 bg-rose-500/10 px-2 py-1 text-[11px]">
                        <span className="truncate text-rose-600 dark:text-rose-300">
                          {t("worktree.confirmRemove", { branch: wt.branch })}
                        </span>
                        <div className="flex shrink-0 items-center gap-1">
                          <button
                            type="button"
                            onClick={() => setConfirmRemovePath(null)}
                            className="rounded px-1.5 py-0.5 text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] cursor-pointer"
                          >
                            {t("common.cancel")}
                          </button>
                          <button
                            type="button"
                            onClick={() => void handleRemoveWorktree(wt)}
                            className="rounded bg-rose-600 px-1.5 py-0.5 font-medium text-white hover:bg-rose-700 cursor-pointer"
                          >
                            {t("worktree.removeTree")}
                          </button>
                        </div>
                      </div>
                    )}
                  </div>
                )
              })}
            </div>
          </div>

          {/* Section 2: Local Branches */}
          {filteredBranches.length > 0 && (
            <div className="border-t border-[var(--ai4j-border-subtle)] pt-2">
              <div className="px-2 pb-1 text-[10.5px] font-semibold tracking-wider text-[var(--ai4j-text-dim)] uppercase">
                {t("worktree.branches")}
              </div>
              <div className="max-h-36 space-y-0.5 overflow-y-auto">
                {filteredBranches.map((branch) => {
                  const isCurrent = branch === state.currentBranch
                  const isBusy = busyAction === `checkout:${branch}`
                  return (
                    <button
                      key={branch}
                      type="button"
                      disabled={busyAction !== null}
                      onClick={() => {
                        if (!isCurrent) void handleCheckout(branch, false)
                      }}
                      className={cn(
                        "flex w-full items-center justify-between gap-2 rounded-lg px-2 py-1 text-left font-mono text-[12px] transition-colors cursor-pointer",
                        isCurrent
                          ? "bg-[var(--ai4j-alpha-soft)] font-medium text-[var(--ai4j-text-primary)]"
                          : "text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]",
                      )}
                    >
                      <span className="truncate">{branch}</span>
                      {isBusy ? (
                        <Loader2 className="h-3 w-3 shrink-0 animate-spin text-[var(--ai4j-accent)]" />
                      ) : isCurrent ? (
                        <Check className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" />
                      ) : null}
                    </button>
                  )
                })}
              </div>
            </div>
          )}

          {/* Quick-create worktree directly from typed search query */}
          {branchQuery.trim() && !branches.includes(branchQuery.trim()) && (
            <div className="border-t border-[var(--ai4j-border-subtle)] pt-1.5">
              <button
                type="button"
                disabled={busyAction !== null}
                onClick={() => void handleCreateWorktree(branchQuery.trim())}
                className="flex w-full items-center gap-2 rounded-lg px-2 py-1.5 text-left text-[12px] font-medium text-[var(--ai4j-accent)] transition-colors hover:bg-[var(--ai4j-accent-soft)] cursor-pointer"
              >
                <Plus className="h-3.5 w-3.5 shrink-0" />
                <span className="truncate">
                  {t("worktree.createBranchOrWorktree", { name: branchQuery.trim() })}
                </span>
              </button>
            </div>
          )}
        </div>
      </PopoverContent>
    </Popover>
  )
}

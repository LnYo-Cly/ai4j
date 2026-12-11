import { Check, ChevronDown, GitBranch, GitMerge, Loader2, Plus, Trash2 } from "lucide-react"
import { useCallback, useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import { EMPTY_GIT_STATE, type GitWorktreeClient, type GitWorktreeItem, normalizeWorkspaceGitState, type WorkspaceGitState } from "@/api/gitWorktreeClient"
import { Popover, PopoverContent, PopoverTrigger } from "@/components/ui/popover"
import { MENU_ROW_BASE, POPOVER_PANEL_CLS, PopoverSearchHeader, popoverTriggerCls, ROW_TONE_ACTIVE, ROW_TONE_IDLE, usePopoverAutoFocus } from "@/components/workbench/workbenchLeafParts"
import { cn } from "@/lib/utils"

interface GitWorktreePopoverProps {
  gitClient: GitWorktreeClient
  workspacePath: string | null
  fallbackBranch?: string | null
  fallbackDirtyCount?: number
  bordered?: boolean
  compact?: boolean
  dense?: boolean
  side?: "top" | "bottom"
  align?: "start" | "end"
  onSwitchWorkspace: (path: string) => void
  onBranchChanged?: () => void
  onToast?: (msg: string) => void
}

export function GitWorktreePopover({ gitClient, workspacePath, fallbackBranch = null, fallbackDirtyCount = 0, bordered = false, compact = false, dense = false, side = "top", align = "start", onSwitchWorkspace, onBranchChanged, onToast }: GitWorktreePopoverProps) {
  const { t } = useTranslation()
  const [open, setOpen] = useState(false)
  const [loading, setLoading] = useState(false)
  const [busyAction, setBusyAction] = useState<string | null>(null)
  const [state, setState] = useState<WorkspaceGitState>(EMPTY_GIT_STATE)
  const [branchQuery, setBranchQuery] = useState("")
  const [newBranch, setNewBranch] = useState<string | null>(null)
  const [confirmRemovePath, setConfirmRemovePath] = useState<string | null>(null)
  const searchInputRef = useRef<HTMLInputElement | null>(null)

  const refreshState = useCallback(async () => {
    if (!workspacePath) return setState(EMPTY_GIT_STATE)
    setLoading(true)
    try {
      setState(normalizeWorkspaceGitState(await gitClient.getGitState()))
    } catch {
      // Keep fallback branch display when daemon is offline or older
    } finally {
      setLoading(false)
    }
  }, [gitClient, workspacePath])

  useEffect(() => { void refreshState() }, [refreshState])
  usePopoverAutoFocus(open, searchInputRef, () => {
    setBranchQuery("")
    setNewBranch(null)
    setConfirmRemovePath(null)
  }, () => void refreshState())

  const displayBranch = state.currentBranch || fallbackBranch || ""
  const dirtyCount = state.isGitRepo ? (state.dirtyCount ?? 0) : fallbackDirtyCount
  const worktrees = Array.isArray(state.worktrees) ? state.worktrees : []
  const branches = Array.isArray(state.branches) ? state.branches : []
  const secondaryCount = useMemo(() => worktrees.filter((w) => !w.isMain).length, [worktrees])
  const trimmedQuery = branchQuery.trim()
  const filteredBranches = useMemo(() => (trimmedQuery ? branches.filter((b) => b.toLowerCase().includes(trimmedQuery.toLowerCase())) : branches), [branches, trimmedQuery])
  if (!displayBranch && !state.isGitRepo) return null

  const closeAndSwitch = (path: string) => {
    setOpen(false)
    onSwitchWorkspace(path)
  }
  const runGit = async <T extends { gitState: WorkspaceGitState }>(key: string, call: () => Promise<T>, toastMsg: (res: T) => string, after?: (res: T) => void) => {
    setBusyAction(key)
    try {
      const res = await call()
      setState(res.gitState)
      onToast?.(toastMsg(res))
      after?.(res)
    } catch (err) {
      onToast?.(err instanceof Error ? err.message : String(err))
    } finally {
      setBusyAction(null)
    }
  }
  const checkout = (branch: string) => runGit(`checkout:${branch}`, () => gitClient.checkoutBranch(branch, false), () => t("worktree.checkedOutToast", { branch }), () => {
    onBranchChanged?.()
    setOpen(false)
  })
  const createWorktree = (raw: string) => {
    const clean = raw.trim()
    if (!clean) return
    return runGit(`create:${clean}`, () => gitClient.createWorktree(clean), (res) => t("worktree.createdToast", { branch: res.worktree.branch }), (res) => closeAndSwitch(res.worktree.path))
  }
  const mergeWorktree = (wt: GitWorktreeItem) => runGit(`merge:${wt.path}`, () => gitClient.mergeWorktree(wt.branch, wt.path, false), () => t("worktree.mergedToast", { branch: wt.branch }), () => onBranchChanged?.())
  const removeWorktree = (wt: GitWorktreeItem) => runGit(`remove:${wt.path}`, () => gitClient.removeWorktree(wt.path, false), () => t("worktree.removedToast", { branch: wt.branch }), (res) => {
    setConfirmRemovePath(null)
    if (wt.isCurrent && res.mainRepoRoot) closeAndSwitch(res.mainRepoRoot)
  })
  const onCreateSubmit = (e: React.FormEvent) => {
    e.preventDefault()
    if (newBranch?.trim()) void createWorktree(newBranch)
  }

  return (
    <Popover open={open} onOpenChange={setOpen}>
      <PopoverTrigger asChild>
        <button type="button" data-testid="git-worktree-trigger" title={t("worktree.triggerTip")} className={popoverTriggerCls(compact, bordered, open, "text-[var(--ai4j-text-secondary)] hover:text-[var(--ai4j-text-primary)]", cn("font-mono", dense ? "text-[10.5px] sm:text-[11.5px]" : "text-[11.5px]", state.isSecondaryWorktree && "text-[var(--ai4j-accent)]"), dense)}>
          <GitBranch className={cn("shrink-0 opacity-80", dense ? "h-3 w-3 sm:h-3.5 sm:w-3.5" : "h-3.5 w-3.5")} />
          <span className={cn("truncate font-medium", dense ? "max-w-[84px] sm:max-w-[130px]" : "max-w-[100px] sm:max-w-[130px]")}>{displayBranch}</span>
          {secondaryCount > 0 && <span className="rounded bg-[var(--ai4j-surface-2)] px-1 text-[9.5px] sm:text-[10px] tabular-nums text-[var(--ai4j-text-muted)]">{secondaryCount + 1}</span>}
          {dirtyCount > 0 && <span className="rounded bg-amber-500/15 px-1 text-[9.5px] sm:text-[10px] font-medium tabular-nums text-amber-700 dark:text-amber-300">{dirtyCount}</span>}
          <ChevronDown className={cn("shrink-0 text-[var(--ai4j-text-dim)] transition-transform", dense ? "h-2.5 w-2.5 sm:h-3 sm:w-3" : "h-3 w-3", open && "rotate-180")} />
        </button>
      </PopoverTrigger>
      <PopoverContent side={side} align={align} sideOffset={6} className={cn("w-[336px] max-w-[calc(100vw-24px)]", POPOVER_PANEL_CLS)}>
        <PopoverSearchHeader inputRef={searchInputRef} value={branchQuery} onChange={setBranchQuery} placeholder={t("worktree.searchBranch")} loading={loading} />
        <div className="max-h-[340px] space-y-2.5 overflow-y-auto p-1.5">
          <div>
            <div className="flex items-center justify-between px-2 pb-1">
              <span className="text-[10.5px] font-semibold tracking-wider text-[var(--ai4j-text-dim)] uppercase">{t("worktree.activeWorktrees")}</span>
              <button type="button" data-testid="worktree-create-toggle" onClick={() => setNewBranch((v) => (v === null ? "" : null))} className="inline-flex items-center gap-1 rounded-md px-1.5 py-0.5 text-[11px] font-medium text-[var(--ai4j-accent)] transition-colors hover:bg-[var(--ai4j-accent-soft)] cursor-pointer"><Plus className="h-3 w-3" /><span>{t("worktree.createNew")}</span></button>
            </div>
            {newBranch !== null && (
              <form onSubmit={onCreateSubmit} className="mb-1.5 flex items-center gap-1.5 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-1.5">
                <input type="text" value={newBranch} onChange={(e) => setNewBranch(e.target.value)} placeholder={t("worktree.branchNamePlaceholder")} className="min-w-0 flex-1 bg-transparent px-1.5 font-mono text-[11.5px] text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] focus:outline-none" />
                <button type="submit" disabled={!newBranch.trim() || busyAction !== null} className="shrink-0 rounded-md bg-[var(--ai4j-accent)] px-2 py-1 text-[11px] font-medium text-[var(--ai4j-accent-fg)] transition-opacity hover:opacity-90 disabled:opacity-45 cursor-pointer">{busyAction?.startsWith("create:") ? <Loader2 className="h-3 w-3 animate-spin" /> : t("worktree.createBtn")}</button>
              </form>
            )}
            <div className="space-y-0.5">
              {worktrees.map((wt) => {
                const isConfirming = confirmRemovePath === wt.path
                const isBusy = busyAction === `merge:${wt.path}` || busyAction === `remove:${wt.path}`
                return (
                  <div key={wt.path} className={cn("group rounded-lg px-2 py-1.5 transition-colors", wt.isCurrent ? "bg-[var(--ai4j-alpha-soft)]" : "hover:bg-[var(--ai4j-alpha-subtle)]")}>
                    <div className="flex items-center justify-between gap-2">
                      <button type="button" title={wt.path} onClick={() => !wt.isCurrent && closeAndSwitch(wt.path)} className="flex min-w-0 flex-1 items-center gap-1.5 text-left cursor-pointer">
                        <GitBranch className={cn("h-3.5 w-3.5 shrink-0", wt.isCurrent ? "text-[var(--ai4j-accent)]" : "text-[var(--ai4j-text-dim)]")} />
                        <span className="truncate font-mono text-[12px] font-medium text-[var(--ai4j-text-primary)]">{wt.branch}</span>
                        {wt.isMain && <span className="shrink-0 rounded bg-[var(--ai4j-surface-2)] px-1 py-[1px] text-[9.5px] text-[var(--ai4j-text-muted)]">{t("worktree.mainTreeBadge")}</span>}
                        {wt.dirtyCount > 0 && <span className="shrink-0 rounded bg-amber-500/15 px-1 py-[1px] font-mono text-[9.5px] tabular-nums text-amber-700 dark:text-amber-300">{t("worktree.dirtyCount", { count: wt.dirtyCount })}</span>}
                      </button>
                      <div className="flex shrink-0 items-center gap-1">
                        {wt.isCurrent && <Check className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />}
                        {!wt.isMain && !isBusy && <><button type="button" title={t("worktree.mergeIntoMain")} onClick={() => void mergeWorktree(wt)} className="rounded p-1 text-[var(--ai4j-text-dim)] opacity-0 transition-opacity hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] group-hover:opacity-100 cursor-pointer"><GitMerge className="h-3 w-3" /></button><button type="button" title={t("worktree.removeTree")} onClick={() => setConfirmRemovePath(isConfirming ? null : wt.path)} className="rounded p-1 text-[var(--ai4j-text-dim)] opacity-0 transition-opacity hover:bg-rose-500/15 hover:text-rose-500 group-hover:opacity-100 cursor-pointer"><Trash2 className="h-3 w-3" /></button></>}
                        {isBusy && <Loader2 className="h-3 w-3 animate-spin text-[var(--ai4j-accent)]" />}
                      </div>
                    </div>
                    {isConfirming && (
                      <div className="mt-1.5 flex items-center justify-between gap-2 rounded-md border border-rose-500/30 bg-rose-500/10 px-2 py-1 text-[11px]">
                        <span className="truncate text-rose-600 dark:text-rose-300">{t("worktree.confirmRemove", { branch: wt.branch })}</span>
                        <div className="flex shrink-0 items-center gap-1">
                          <button type="button" onClick={() => setConfirmRemovePath(null)} className="rounded px-1.5 py-0.5 text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] cursor-pointer">{t("common.cancel")}</button>
                          <button type="button" onClick={() => void removeWorktree(wt)} className="rounded bg-rose-600 px-1.5 py-0.5 font-medium text-white hover:bg-rose-700 cursor-pointer">{t("worktree.removeTree")}</button>
                        </div>
                      </div>
                    )}
                  </div>
                )
              })}
            </div>
          </div>
          {filteredBranches.length > 0 && (
            <div className="border-t border-[var(--ai4j-border-subtle)] pt-2">
              <div className="px-2 pb-1 text-[10.5px] font-semibold tracking-wider text-[var(--ai4j-text-dim)] uppercase">{t("worktree.branches")}</div>
              <div className="max-h-36 space-y-0.5 overflow-y-auto">
                {filteredBranches.map((branch) => {
                  const isCurrent = branch === state.currentBranch
                  return <button key={branch} type="button" disabled={busyAction !== null} onClick={() => !isCurrent && void checkout(branch)} className={cn(MENU_ROW_BASE, "justify-between px-2 py-1 font-mono text-[12px]", isCurrent ? ROW_TONE_ACTIVE : ROW_TONE_IDLE)}><span className="truncate">{branch}</span>{busyAction === `checkout:${branch}` ? <Loader2 className="h-3 w-3 shrink-0 animate-spin text-[var(--ai4j-accent)]" /> : isCurrent ? <Check className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" /> : null}</button>
                })}
              </div>
            </div>
          )}
          {trimmedQuery && !branches.includes(trimmedQuery) && (
            <div className="border-t border-[var(--ai4j-border-subtle)] pt-1.5">
              <button type="button" disabled={busyAction !== null} onClick={() => void createWorktree(trimmedQuery)} className={cn(MENU_ROW_BASE, "px-2 py-1.5 text-[12px] font-medium text-[var(--ai4j-accent)] hover:bg-[var(--ai4j-accent-soft)]")}><Plus className="h-3.5 w-3.5 shrink-0" /><span className="truncate">{t("worktree.createBranchOrWorktree", { name: trimmedQuery })}</span></button>
            </div>
          )}
        </div>
      </PopoverContent>
    </Popover>
  )
}

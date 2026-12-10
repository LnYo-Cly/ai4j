import { normalizeBaseUrl, requestJson } from "./http"
import { appendWorkspaceQuery, applyWorkspaceHeaders } from "./workspaceTransport"

export interface GitWorktreeItem {
  path: string; branch: string; head: string; isMain: boolean; isCurrent: boolean
  detached: boolean; bare?: boolean; prunable?: boolean; dirtyCount: number
}

export interface WorkspaceGitState {
  isGitRepo: boolean; repoRoot?: string; mainRepoRoot?: string; currentBranch?: string
  detached?: boolean; dirtyCount?: number; isSecondaryWorktree?: boolean
  branches: string[]; worktrees: GitWorktreeItem[]
}

export interface GitWorktreeTransport {
  getTarget(): { baseUrl: string; isLocal: boolean }; getWorkspace(): string | null; getAuthToken?(): string
}

export interface GitWorktreeClient {
  getGitState(): Promise<WorkspaceGitState>
  checkoutBranch(branch: string, create?: boolean): Promise<{ checkedOut: string; gitState: WorkspaceGitState }>
  createWorktree(branch: string, baseBranch?: string): Promise<{ worktree: { path: string; branch: string }; gitState: WorkspaceGitState }>
  removeWorktree(path: string, force?: boolean): Promise<{ removed: boolean; path: string; mainRepoRoot: string; gitState: WorkspaceGitState }>
  mergeWorktree(branch: string, sourcePath?: string, removeAfter?: boolean): Promise<{
    merged: boolean; branch: string; removed: boolean; message: string; mainRepoRoot: string; gitState: WorkspaceGitState
  }>
}

export const EMPTY_GIT_STATE: WorkspaceGitState = { isGitRepo: false, branches: [], worktrees: [] }

export function normalizeWorkspaceGitState(raw: unknown): WorkspaceGitState {
  if (!raw || typeof raw !== "object") return EMPTY_GIT_STATE
  const obj = raw as Partial<WorkspaceGitState>
  return {
    isGitRepo: Boolean(obj.isGitRepo),
    repoRoot: typeof obj.repoRoot === "string" ? obj.repoRoot : undefined,
    mainRepoRoot: typeof obj.mainRepoRoot === "string" ? obj.mainRepoRoot : undefined,
    currentBranch: typeof obj.currentBranch === "string" ? obj.currentBranch : undefined,
    detached: typeof obj.detached === "boolean" ? obj.detached : undefined,
    dirtyCount: typeof obj.dirtyCount === "number" ? obj.dirtyCount : undefined,
    isSecondaryWorktree: typeof obj.isSecondaryWorktree === "boolean" ? obj.isSecondaryWorktree : undefined,
    branches: Array.isArray(obj.branches) ? obj.branches : [],
    worktrees: Array.isArray(obj.worktrees) ? obj.worktrees : [],
  }
}

export function createGitWorktreeClient(transport: GitWorktreeTransport): GitWorktreeClient {
  const send = <T>(method: "GET" | "POST", path: string, body?: Record<string, unknown>): Promise<T> => {
    const ws = transport.getWorkspace()
    const url = appendWorkspaceQuery(`${normalizeBaseUrl(transport.getTarget().baseUrl)}${path}`, ws)
    const token = transport.getAuthToken?.()
    const headers = applyWorkspaceHeaders(token ? { Authorization: `Bearer ${token}`, "X-AI4J-Token": token } : {}, ws)
    return requestJson<T>(url, { method, headers, body, strictJson: true, requireObject: true, requireJsonContentType: true })
  }
  const withState = async <T extends { gitState: WorkspaceGitState }>(path: string, body: Record<string, unknown>): Promise<T> => {
    const res = await send<T>("POST", path, body)
    return { ...res, gitState: normalizeWorkspaceGitState(res.gitState) }
  }
  return {
    getGitState: async () => normalizeWorkspaceGitState(await send<WorkspaceGitState>("GET", "/workspaces/git/state")),
    checkoutBranch: (branch, create = false) => withState("/workspaces/git/checkout", { branch, create }),
    createWorktree: (branch, baseBranch) => withState("/workspaces/worktrees/create", { branch, ...(baseBranch ? { baseBranch } : {}) }),
    removeWorktree: (path, force = false) => withState("/workspaces/worktrees/remove", { path, force }),
    mergeWorktree: (branch, sourcePath, removeAfter = false) =>
      withState("/workspaces/worktrees/merge", { branch, ...(sourcePath ? { sourcePath } : {}), removeAfter }),
  }
}

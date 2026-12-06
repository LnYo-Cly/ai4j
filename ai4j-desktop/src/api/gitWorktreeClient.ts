import { appendWorkspaceQuery, applyWorkspaceHeaders } from "./workspaceTransport"

export interface GitWorktreeItem {
  path: string
  branch: string
  head: string
  isMain: boolean
  isCurrent: boolean
  detached: boolean
  bare?: boolean
  prunable?: boolean
  dirtyCount: number
}

export interface WorkspaceGitState {
  isGitRepo: boolean
  repoRoot?: string
  mainRepoRoot?: string
  currentBranch?: string
  detached?: boolean
  dirtyCount?: number
  isSecondaryWorktree?: boolean
  branches: string[]
  worktrees: GitWorktreeItem[]
}

export interface GitWorktreeTransport {
  getTarget(): { baseUrl: string; isLocal: boolean }
  getWorkspace(): string | null
  getAuthToken?(): string
}

export interface GitWorktreeClient {
  getGitState(): Promise<WorkspaceGitState>
  checkoutBranch(branch: string, create?: boolean): Promise<{ checkedOut: string; gitState: WorkspaceGitState }>
  createWorktree(
    branch: string,
    baseBranch?: string,
  ): Promise<{ worktree: { path: string; branch: string }; gitState: WorkspaceGitState }>
  removeWorktree(
    path: string,
    force?: boolean,
  ): Promise<{ removed: boolean; path: string; mainRepoRoot: string; gitState: WorkspaceGitState }>
  mergeWorktree(
    branch: string,
    sourcePath?: string,
    removeAfter?: boolean,
  ): Promise<{ merged: boolean; branch: string; removed: boolean; message: string; mainRepoRoot: string; gitState: WorkspaceGitState }>
}

export const EMPTY_GIT_STATE: WorkspaceGitState = {
  isGitRepo: false,
  branches: [],
  worktrees: [],
}

export function createGitWorktreeClient(transport: GitWorktreeTransport): GitWorktreeClient {
  const send = async <T,>(method: "GET" | "POST", path: string, body?: Record<string, unknown>): Promise<T> => {
    const target = transport.getTarget()
    const ws = transport.getWorkspace()
    const url = appendWorkspaceQuery(`${target.baseUrl.replace(/\/+$/, "")}${path}`, ws)
    const headers: Record<string, string> = {}
    if (body !== undefined) {
      headers["Content-Type"] = "application/json"
    }
    const token = transport.getAuthToken?.()
    if (token) {
      headers.Authorization = `Bearer ${token}`
      headers["X-AI4J-Token"] = token
    }
    applyWorkspaceHeaders(headers, ws)

    const resp = await fetch(url, {
      method,
      headers,
      body: body !== undefined ? JSON.stringify(body) : undefined,
    })
    const data = await resp.json().catch(() => ({}))
    if (!resp.ok) {
      const msg =
        (data && typeof data === "object" && "error" in data && String((data as { error?: unknown }).error)) ||
        `HTTP ${resp.status}`
      throw new Error(msg)
    }
    return data as T
  }

  return {
    getGitState: () => send<WorkspaceGitState>("GET", "/workspaces/git/state"),
    checkoutBranch: (branch, create = false) =>
      send("POST", "/workspaces/git/checkout", { branch, create }),
    createWorktree: (branch, baseBranch) =>
      send("POST", "/workspaces/worktrees/create", {
        branch,
        ...(baseBranch ? { baseBranch } : {}),
      }),
    removeWorktree: (path, force = false) =>
      send("POST", "/workspaces/worktrees/remove", { path, force }),
    mergeWorktree: (branch, sourcePath, removeAfter = false) =>
      send("POST", "/workspaces/worktrees/merge", {
        branch,
        ...(sourcePath ? { sourcePath } : {}),
        removeAfter,
      }),
  }
}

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

export function normalizeWorkspaceGitState(raw: unknown): WorkspaceGitState {
  if (!raw || typeof raw !== "object") {
    return EMPTY_GIT_STATE
  }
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
    const contentType = resp.headers?.get?.("content-type") ?? ""
    if (!resp.ok) {
      const errData = await resp.json().catch(() => ({}))
      const msg =
        (errData && typeof errData === "object" && "error" in errData && String((errData as { error?: unknown }).error)) ||
        `HTTP ${resp.status}`
      throw new Error(msg)
    }
    if (contentType && !contentType.toLowerCase().includes("json")) {
      throw new Error(`Unexpected non-JSON response (${contentType}) from ${path}`)
    }
    const rawText = await resp.text()
    let data: unknown
    try {
      data = JSON.parse(rawText)
    } catch {
      throw new Error(`Invalid JSON payload from ${path}`)
    }
    if (!data || typeof data !== "object") {
      throw new Error(`Invalid object payload from ${path}`)
    }
    return data as T
  }

  return {
    getGitState: async () => normalizeWorkspaceGitState(await send<WorkspaceGitState>("GET", "/workspaces/git/state")),
    checkoutBranch: async (branch, create = false) => {
      const res = await send<{ checkedOut: string; gitState: WorkspaceGitState }>("POST", "/workspaces/git/checkout", {
        branch,
        create,
      })
      return { ...res, gitState: normalizeWorkspaceGitState(res.gitState) }
    },
    createWorktree: async (branch, baseBranch) => {
      const res = await send<{ worktree: { path: string; branch: string }; gitState: WorkspaceGitState }>(
        "POST",
        "/workspaces/worktrees/create",
        {
          branch,
          ...(baseBranch ? { baseBranch } : {}),
        },
      )
      return { ...res, gitState: normalizeWorkspaceGitState(res.gitState) }
    },
    removeWorktree: async (path, force = false) => {
      const res = await send<{ removed: boolean; path: string; mainRepoRoot: string; gitState: WorkspaceGitState }>(
        "POST",
        "/workspaces/worktrees/remove",
        { path, force },
      )
      return { ...res, gitState: normalizeWorkspaceGitState(res.gitState) }
    },
    mergeWorktree: async (branch, sourcePath, removeAfter = false) => {
      const res = await send<{
        merged: boolean
        branch: string
        removed: boolean
        message: string
        mainRepoRoot: string
        gitState: WorkspaceGitState
      }>("POST", "/workspaces/worktrees/merge", {
        branch,
        ...(sourcePath ? { sourcePath } : {}),
        removeAfter,
      })
      return { ...res, gitState: normalizeWorkspaceGitState(res.gitState) }
    },
  }
}

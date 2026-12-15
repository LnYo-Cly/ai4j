import { buildQuery, type HttpTransport } from "./http"
import type { SessionListItem } from "@/types"

function scopedPath(basePath: string, workspacePath?: string | null, peek = true): string {
  const ws = (workspacePath || "").trim()
  if (!ws) return basePath
  return `${basePath}${buildQuery({ workspace: ws, ...(peek ? { peek: "1" } : {}) })}`
}

async function pickSessions(
  transport: HttpTransport,
  method: "GET" | "POST",
  path: string,
  body?: unknown,
  signal?: AbortSignal,
): Promise<SessionListItem[]> {
  const res = await transport.request<{ sessions?: SessionListItem[] }>(method, path, body, signal ? { signal } : undefined)
  return Array.isArray(res?.sessions) ? res.sessions : []
}

export function listWorkspaceSessionsPeek(
  transport: HttpTransport,
  workspacePath: string,
  signal?: AbortSignal,
): Promise<SessionListItem[]> {
  return pickSessions(transport, "GET", scopedPath("/sessions", workspacePath, true), undefined, signal)
}

export function renameWorkspaceSession(
  transport: HttpTransport,
  workspacePath: string,
  sessionId: string,
  title: string,
): Promise<SessionListItem[]> {
  return pickSessions(transport, "POST", scopedPath("/session/rename", workspacePath, true), { sessionId, title })
}

export function pinWorkspaceSession(
  transport: HttpTransport,
  workspacePath: string,
  sessionId: string,
  pinned: boolean,
): Promise<SessionListItem[]> {
  return pickSessions(transport, "POST", scopedPath("/session/pin", workspacePath, true), { sessionId, pinned })
}

export function archiveWorkspaceSession(
  transport: HttpTransport,
  workspacePath: string,
  sessionId: string,
  archived: boolean,
): Promise<SessionListItem[]> {
  return pickSessions(transport, "POST", scopedPath("/session/archive", workspacePath, true), { sessionId, archived })
}

export function autoTitleWorkspaceSession(
  transport: HttpTransport,
  workspacePath: string,
  sessionId: string,
): Promise<{ scheduled: boolean; sessionId: string }> {
  return transport.request<{ scheduled: boolean; sessionId: string }>(
    "POST",
    scopedPath("/session/autotitle", workspacePath, true),
    { sessionId },
  )
}

export function deleteWorkspaceSession(
  transport: HttpTransport,
  workspacePath: string,
  sessionId: string,
): Promise<{ deleted: boolean; sessionId: string }> {
  return transport.request<{ deleted: boolean; sessionId: string }>(
    "POST",
    scopedPath("/session/delete", workspacePath, true),
    { sessionId },
  )
}

import type {
  KnowledgeCitationItem,
  KnowledgeCitationsEventPayload,
} from "../types/knowledge"

export interface KnowledgeCitationState {
  sessionKey: string
  workspaceKey: string
  activeTurnId: string | null
  pendingCitations: KnowledgeCitationItem[] | null
  byTurn: Record<string, KnowledgeCitationItem[]>
}

export function normalizeCitationSessionKey(sessionId: string | null | undefined): string {
  return sessionId && sessionId.trim() ? sessionId.trim() : "_default"
}

export function createCitationState(
  sessionKey: string,
  workspaceKey = "",
): KnowledgeCitationState {
  return {
    sessionKey: normalizeCitationSessionKey(sessionKey),
    workspaceKey,
    activeTurnId: null,
    pendingCitations: null,
    byTurn: {},
  }
}

export function syncCitationContext(
  state: KnowledgeCitationState,
  sessionKey: string,
  workspaceKey: string,
): KnowledgeCitationState {
  const normalized = normalizeCitationSessionKey(sessionKey)
  if (state.sessionKey === normalized && state.workspaceKey === workspaceKey) {
    return state
  }
  return createCitationState(normalized, workspaceKey)
}

function sanitizeCitations(items: KnowledgeCitationItem[] | undefined): KnowledgeCitationItem[] {
  if (!Array.isArray(items) || items.length === 0) return []
  const byId = new Map<string, KnowledgeCitationItem>()
  for (const item of items) {
    if (item && typeof item.citationId === "string" && item.citationId.trim()) {
      byId.set(item.citationId.trim().toUpperCase(), item)
    }
  }
  return Array.from(byId.values())
}

/**
 * Applies an incoming `knowledge.citations` SSE event with strict session scoping and
 * per-turn isolation:
 * - Events belonging to another session are ignored.
 * - If an explicit turnId or an active streaming turn exists (`TOOL_AUTO`), citations bind
 *   directly to that turn without mutating or leaking into other turns.
 * - Otherwise (`PRE_RETRIEVE` emitted before `turn.started`), citations are buffered in
 *   `pendingCitations` until `applyTurnStarted` promotes them onto the new assistant turn.
 */
export function applyKnowledgeCitationsEvent(
  state: KnowledgeCitationState,
  payload: KnowledgeCitationsEventPayload | null | undefined,
  explicitTurnId?: string | null,
): KnowledgeCitationState {
  if (!payload) return state
  const incomingSession =
    typeof payload.sessionId === "string" && payload.sessionId.trim()
      ? payload.sessionId.trim()
      : null
  if (incomingSession && incomingSession !== state.sessionKey) {
    return state
  }

  const sanitized = sanitizeCitations(payload.citations)
  if (sanitized.length === 0) return state

  const targetTurnId =
    explicitTurnId && explicitTurnId.trim() ? explicitTurnId.trim() : state.activeTurnId
  if (targetTurnId) {
    return {
      ...state,
      pendingCitations: null,
      byTurn: {
        ...state.byTurn,
        [targetTurnId]: sanitized,
      },
    }
  }

  return {
    ...state,
    pendingCitations: sanitized,
  }
}

export function applyTurnStarted(
  state: KnowledgeCitationState,
  assistantTurnId: string,
  startedSessionId?: string | null,
): KnowledgeCitationState {
  const turnId = assistantTurnId.trim()
  if (!turnId) return state
  const nextSession =
    startedSessionId && startedSessionId.trim()
      ? startedSessionId.trim()
      : state.sessionKey

  if (nextSession !== state.sessionKey) {
    if (state.sessionKey === "_default") {
      const promoted = state.pendingCitations
      return {
        ...state,
        sessionKey: nextSession,
        activeTurnId: turnId,
        pendingCitations: null,
        byTurn: promoted && promoted.length > 0 ? { ...state.byTurn, [turnId]: promoted } : state.byTurn,
      }
    }
    return {
      sessionKey: nextSession,
      workspaceKey: state.workspaceKey,
      activeTurnId: turnId,
      pendingCitations: null,
      byTurn: {},
    }
  }

  const promoted = state.pendingCitations
  if (promoted && promoted.length > 0) {
    return {
      ...state,
      activeTurnId: turnId,
      pendingCitations: null,
      byTurn: {
        ...state.byTurn,
        [turnId]: promoted,
      },
    }
  }

  return {
    ...state,
    activeTurnId: turnId,
  }
}

export function applyTurnFinished(
  state: KnowledgeCitationState,
  assistantTurnId?: string | null,
): KnowledgeCitationState {
  if (!state.activeTurnId) return state
  const finishedId = assistantTurnId?.trim() || null
  if (finishedId && state.activeTurnId !== finishedId) {
    return state
  }
  return {
    ...state,
    activeTurnId: null,
  }
}

/**
 * Produces a deterministic identity/content signature for citation arrays so memoized
 * renderers (`MarkdownRenderer` / `MarkdownBlockItem`) re-render whenever any citation's
 * target, score, snippet, or media changes—even if array length and trailing ID match.
 */
export function buildKnowledgeCitationsSignature(
  citations?: KnowledgeCitationItem[] | null,
): string {
  if (!citations || citations.length === 0) return ""
  return citations
    .map(
      (c) =>
        `${c.citationId}|${c.datasetId}|${c.documentId}|${c.chunkId ?? ""}|${c.score ?? ""}|${c.snippet ?? ""}|${c.sourceName ?? ""}|${c.pageNumber ?? ""}|${c.startOffset ?? ""}|${c.endOffset ?? ""}|${c.mediaRefs?.length ?? 0}`,
    )
    .join("\u001f")
}

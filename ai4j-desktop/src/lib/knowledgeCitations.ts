import type { TrajectoryEntry } from "../types"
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

const CITATIONS_STORAGE_KEY = "ai4j-kb-turn-citations-v1"
const MAX_PERSISTED_SESSIONS = 30

interface PersistedCitationsStore {
  order: string[]
  sessions: Record<string, Record<string, KnowledgeCitationItem[]>>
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

function normalizeCitationId(raw: string): string {
  return raw.trim().toUpperCase()
}

function parseCitationNumber(citationId: string): number {
  const m = /^S(\d+)$/i.exec(citationId.trim())
  return m ? Number(m[1]) : Number.MAX_SAFE_INTEGER
}

function buildSourceFingerprint(item: KnowledgeCitationItem): string {
  const ds = (item.datasetId || "").trim()
  const doc = (item.documentId || "").trim()
  const chunk = (item.chunkId || "").trim()
  if (chunk) {
    return `chunk:${ds}::${doc}::${chunk}`
  }
  if (typeof item.startOffset === "number" && typeof item.endOffset === "number") {
    return `offset:${ds}::${doc}::${item.startOffset}:${item.endOffset}`
  }
  const snippet = (item.snippet || "").trim().slice(0, 120)
  return `doc:${ds}::${doc}::${snippet}`
}

function sanitizeCitations(items: KnowledgeCitationItem[] | undefined): KnowledgeCitationItem[] {
  if (!Array.isArray(items) || items.length === 0) return []
  const byId = new Map<string, KnowledgeCitationItem>()
  for (const item of items) {
    if (item && typeof item.citationId === "string" && item.citationId.trim()) {
      const normalizedId = normalizeCitationId(item.citationId)
      byId.set(normalizedId, { ...item, citationId: normalizedId })
    }
  }
  return Array.from(byId.values())
}

/**
 * Merges incoming citations with existing citations on the SAME turn:
 * - Same chunk/source identity updates in place (deduplicated).
 * - Distinct sources with unused `citationId` keep their `citationId`.
 * - Distinct sources whose `citationId` collides with an earlier call in the same turn
 *   are re-indexed to the next sequential `S{n}` so multi-call RAG retrievals never overwrite each other.
 * - Result is deterministically ordered by numeric `S{n}` id.
 */
export function mergeTurnCitations(
  existing: KnowledgeCitationItem[] | null | undefined,
  incoming: KnowledgeCitationItem[] | null | undefined,
): KnowledgeCitationItem[] {
  const base = sanitizeCitations(existing ?? undefined)
  const added = sanitizeCitations(incoming ?? undefined)
  if (base.length === 0) return sortCitationsById(added)
  if (added.length === 0) return sortCitationsById(base)

  const merged: KnowledgeCitationItem[] = [...base]
  const fingerprintToIdx = new Map<string, number>()
  const usedIds = new Set<string>()
  let maxNum = 0

  const trackId = (cid: string) => {
    const upper = normalizeCitationId(cid)
    usedIds.add(upper)
    const n = parseCitationNumber(upper)
    if (Number.isFinite(n) && n !== Number.MAX_SAFE_INTEGER && n > maxNum) {
      maxNum = n
    }
  }

  merged.forEach((item, idx) => {
    fingerprintToIdx.set(buildSourceFingerprint(item), idx)
    trackId(item.citationId)
  })

  for (const item of added) {
    const fp = buildSourceFingerprint(item)
    const existingIdx = fingerprintToIdx.get(fp)
    if (existingIdx !== undefined) {
      const prev = merged[existingIdx]
      merged[existingIdx] = {
        ...prev,
        ...item,
        citationId: prev.citationId,
      }
      continue
    }
    let assignedId = normalizeCitationId(item.citationId)
    if (usedIds.has(assignedId)) {
      maxNum += 1
      assignedId = `S${maxNum}`
      while (usedIds.has(assignedId)) {
        maxNum += 1
        assignedId = `S${maxNum}`
      }
    }
    const nextItem: KnowledgeCitationItem = { ...item, citationId: assignedId }
    fingerprintToIdx.set(fp, merged.length)
    trackId(assignedId)
    merged.push(nextItem)
  }

  return sortCitationsById(merged)
}

function sortCitationsById(items: KnowledgeCitationItem[]): KnowledgeCitationItem[] {
  return [...items].sort((a, b) => {
    const na = parseCitationNumber(a.citationId)
    const nb = parseCitationNumber(b.citationId)
    if (na !== nb) return na - nb
    return a.citationId.localeCompare(b.citationId)
  })
}

/**
 * Applies an incoming `knowledge.citations` SSE event with strict session scoping,
 * per-turn isolation, and same-turn multi-call merging:
 * - Events belonging to another session are ignored.
 * - If an explicit turnId or an active streaming turn exists (`TOOL_AUTO`), citations merge
 *   onto that turn without overwriting earlier tool calls in the same turn.
 * - Otherwise (`PRE_RETRIEVE` emitted before `turn.started`), citations merge into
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
    const merged = mergeTurnCitations(state.byTurn[targetTurnId], sanitized)
    return {
      ...state,
      pendingCitations: null,
      byTurn: {
        ...state.byTurn,
        [targetTurnId]: merged,
      },
    }
  }

  return {
    ...state,
    pendingCitations: mergeTurnCitations(state.pendingCitations, sanitized),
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
        byTurn:
          promoted && promoted.length > 0
            ? { ...state.byTurn, [turnId]: mergeTurnCitations(state.byTurn[turnId], promoted) }
            : state.byTurn,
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
        [turnId]: mergeTurnCitations(state.byTurn[turnId], promoted),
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

export function hydrateCitationState(
  state: KnowledgeCitationState,
  hydratedByTurn: Record<string, KnowledgeCitationItem[]>,
): KnowledgeCitationState {
  const entries = Object.entries(hydratedByTurn || {})
  if (entries.length === 0) return state
  let changed = false
  const nextByTurn: Record<string, KnowledgeCitationItem[]> = { ...state.byTurn }
  for (const [turnId, items] of entries) {
    if (!turnId || !Array.isArray(items) || items.length === 0) continue
    const prev = nextByTurn[turnId]
    const merged = mergeTurnCitations(items, prev)
    if (buildKnowledgeCitationsSignature(prev) !== buildKnowledgeCitationsSignature(merged)) {
      nextByTurn[turnId] = merged
      changed = true
    }
  }
  if (!changed) return state
  return {
    ...state,
    byTurn: nextByTurn,
  }
}

function toCitationItem(raw: unknown, fallbackIdx: number): KnowledgeCitationItem | null {
  if (!raw || typeof raw !== "object") return null
  const r = raw as Record<string, unknown>
  const rawCid =
    typeof r.citationId === "string" && r.citationId.trim()
      ? r.citationId.trim()
      : typeof r.id === "string" && /^S\d+$/i.test(r.id.trim())
        ? r.id.trim()
        : `S${fallbackIdx + 1}`
  const documentId =
    typeof r.documentId === "string" && r.documentId.trim()
      ? r.documentId.trim()
      : typeof r.sourcePath === "string" && r.sourcePath.trim()
        ? r.sourcePath.trim()
        : typeof r.sourceName === "string" && r.sourceName.trim()
          ? r.sourceName.trim()
          : ""
  const datasetId =
    typeof r.datasetId === "string" && r.datasetId.trim()
      ? r.datasetId.trim()
      : typeof r.dataset === "string" && r.dataset.trim()
        ? r.dataset.trim()
        : ""
  if (!documentId && !datasetId) return null
  return {
    citationId: normalizeCitationId(rawCid),
    datasetId,
    datasetName: typeof r.datasetName === "string" ? r.datasetName : undefined,
    scope: typeof r.scope === "string" ? r.scope : undefined,
    documentId: documentId || datasetId,
    chunkId: typeof r.chunkId === "string" ? r.chunkId : undefined,
    sourceName: typeof r.sourceName === "string" ? r.sourceName : typeof r.sourceTitle === "string" ? r.sourceTitle : undefined,
    sourcePath: typeof r.sourcePath === "string" ? r.sourcePath : undefined,
    sectionTitle: typeof r.sectionTitle === "string" ? r.sectionTitle : null,
    pageNumber: typeof r.pageNumber === "number" ? r.pageNumber : null,
    startOffset: typeof r.startOffset === "number" ? r.startOffset : typeof r.charStart === "number" ? r.charStart : null,
    endOffset: typeof r.endOffset === "number" ? r.endOffset : typeof r.charEnd === "number" ? r.charEnd : null,
    score: typeof r.score === "number" ? r.score : null,
    snippet:
      typeof r.snippet === "string"
        ? r.snippet
        : typeof r.excerpt === "string"
          ? r.excerpt
          : typeof r.content === "string"
            ? r.content.slice(0, 360)
            : undefined,
    mediaRefs: Array.isArray(r.mediaRefs) ? (r.mediaRefs as KnowledgeCitationItem["mediaRefs"]) : undefined,
  }
}

function extractRawCitationsList(container: unknown): KnowledgeCitationItem[] {
  if (!container || typeof container !== "object") return []
  const rec = container as Record<string, unknown>
  const list = Array.isArray(rec.citations)
    ? rec.citations
    : Array.isArray(rec.sources)
      ? rec.sources
      : Array.isArray(rec.hits)
        ? rec.hits
        : null
  if (!list) return []
  const out: KnowledgeCitationItem[] = []
  list.forEach((row, idx) => {
    const parsed = toCitationItem(row, idx)
    if (parsed) out.push(parsed)
  })
  return out
}

/**
 * Rehydrates historical turn citations from persisted session `TrajectoryEntry[]`
 * (e.g. `rag_search` / `kb_search` tool JSON results and citation metadata attached to entries).
 */
export function extractCitationsFromTrajectory(
  entries: TrajectoryEntry[] | null | undefined,
): Record<string, KnowledgeCitationItem[]> {
  if (!Array.isArray(entries) || entries.length === 0) return {}
  const byTurn: Record<string, KnowledgeCitationItem[]> = {}
  let currentTurnId: string | null = null

  for (const e of entries) {
    if (!e) continue
    if (e.kind === "user") {
      currentTurnId = e.turnId ? `${e.turnId}-a` : null
      continue
    }
    const turnId = e.turnId ? `${e.turnId}-a` : currentTurnId || `traj-${e.id}-a`
    if (e.kind === "assistant" || e.kind === "tool" || e.kind === "thinking") {
      currentTurnId = turnId
    }

    const candidates: KnowledgeCitationItem[] = []
    if (e.sourceMeta && typeof e.sourceMeta === "object") {
      candidates.push(...extractRawCitationsList(e.sourceMeta))
    }
    if (e.rawContent && typeof e.rawContent === "object") {
      const rawObj = e.rawContent as Record<string, unknown>
      candidates.push(...extractRawCitationsList(rawObj))
      if (typeof rawObj.output === "string" && rawObj.output.trim().startsWith("{")) {
        try {
          candidates.push(...extractRawCitationsList(JSON.parse(rawObj.output)))
        } catch {
          // ignore non-json tool output
        }
      }
    } else if (typeof e.rawContent === "string" && e.rawContent.trim().startsWith("{")) {
      try {
        candidates.push(...extractRawCitationsList(JSON.parse(e.rawContent)))
      } catch {
        // ignore non-json raw content
      }
    }

    if (candidates.length > 0 && turnId) {
      byTurn[turnId] = mergeTurnCitations(byTurn[turnId], candidates)
    }
  }
  return byTurn
}

function buildStorageSlotKey(workspaceKey: string, sessionKey: string): string {
  return `${workspaceKey.trim()}::${normalizeCitationSessionKey(sessionKey)}`
}

export function loadPersistedTurnCitations(
  workspaceKey: string,
  sessionKey: string,
  storage?: Pick<Storage, "getItem"> | null,
): Record<string, KnowledgeCitationItem[]> {
  const targetStorage =
    storage !== undefined ? storage : typeof window !== "undefined" ? window.localStorage : null
  if (!targetStorage) return {}
  try {
    const raw = targetStorage.getItem(CITATIONS_STORAGE_KEY)
    if (!raw) return {}
    const parsed = JSON.parse(raw) as Partial<PersistedCitationsStore>
    const slot = buildStorageSlotKey(workspaceKey, sessionKey)
    const record = parsed.sessions?.[slot]
    if (!record || typeof record !== "object") return {}
    const cleaned: Record<string, KnowledgeCitationItem[]> = {}
    for (const [turnId, list] of Object.entries(record)) {
      const sanitized = sanitizeCitations(list)
      if (sanitized.length > 0) cleaned[turnId] = sanitized
    }
    return cleaned
  } catch {
    return {}
  }
}

export function savePersistedTurnCitations(
  workspaceKey: string,
  sessionKey: string,
  byTurn: Record<string, KnowledgeCitationItem[]>,
  storage?: Pick<Storage, "getItem" | "setItem"> | null,
): void {
  const targetStorage =
    storage !== undefined ? storage : typeof window !== "undefined" ? window.localStorage : null
  if (!targetStorage) return
  const hasAny = Object.values(byTurn).some((items) => Array.isArray(items) && items.length > 0)
  if (!hasAny) return
  try {
    let store: PersistedCitationsStore = { order: [], sessions: {} }
    const raw = targetStorage.getItem(CITATIONS_STORAGE_KEY)
    if (raw) {
      const parsed = JSON.parse(raw) as Partial<PersistedCitationsStore>
      if (parsed && typeof parsed === "object" && parsed.sessions && typeof parsed.sessions === "object") {
        store = {
          order: Array.isArray(parsed.order) ? parsed.order.filter((k): k is string => typeof k === "string") : [],
          sessions: { ...parsed.sessions },
        }
      }
    }
    const slot = buildStorageSlotKey(workspaceKey, sessionKey)
    store.sessions[slot] = byTurn
    store.order = [...store.order.filter((k) => k !== slot), slot]
    while (store.order.length > MAX_PERSISTED_SESSIONS) {
      const evicted = store.order.shift()
      if (evicted) delete store.sessions[evicted]
    }
    targetStorage.setItem(CITATIONS_STORAGE_KEY, JSON.stringify(store))
  } catch {
    // ignore storage quota or disabled storage errors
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

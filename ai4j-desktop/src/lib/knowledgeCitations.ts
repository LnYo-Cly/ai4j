import type { TrajectoryEntry } from "../types"
import type { KnowledgeCitationItem, KnowledgeCitationsEventPayload } from "../types/knowledge"
import { trimStr } from "./knowledgeUtils"

export interface KnowledgeCitationState {
  sessionKey: string
  workspaceKey: string
  activeTurnId: string | null
  pendingCitations: KnowledgeCitationItem[] | null
  byTurn: Record<string, KnowledgeCitationItem[]>
}

const CITATIONS_STORAGE_KEY = "ai4j-kb-turn-citations-v1"
const MAX_PERSISTED_SESSIONS = 30
type PersistedCitationsStore = { order: string[]; sessions: Record<string, Record<string, KnowledgeCitationItem[]>> }

export const normalizeCitationSessionKey = (sessionId: string | null | undefined): string =>
  trimStr(sessionId) || "_default"

export const createCitationState = (sessionKey: string, workspaceKey = ""): KnowledgeCitationState => ({
  sessionKey: normalizeCitationSessionKey(sessionKey),
  workspaceKey,
  activeTurnId: null,
  pendingCitations: null,
  byTurn: {},
})

export function syncCitationContext(
  state: KnowledgeCitationState, sessionKey: string, workspaceKey: string,
): KnowledgeCitationState {
  const normalized = normalizeCitationSessionKey(sessionKey)
  return state.sessionKey === normalized && state.workspaceKey === workspaceKey
    ? state
    : createCitationState(normalized, workspaceKey)
}

const normalizeCitationId = (raw: string): string => raw.trim().toUpperCase()
const parseCitationNumber = (citationId: string): number => {
  const m = /^S(\d+)$/i.exec(citationId.trim())
  return m ? Number(m[1]) : Number.MAX_SAFE_INTEGER
}

function buildSourceFingerprint(item: KnowledgeCitationItem): string {
  const ds = trimStr(item.datasetId)
  const doc = trimStr(item.documentId)
  const chunk = trimStr(item.chunkId)
  if (chunk) return `chunk:${ds}::${doc}::${chunk}`
  if (typeof item.startOffset === "number" && typeof item.endOffset === "number") {
    return `offset:${ds}::${doc}::${item.startOffset}:${item.endOffset}`
  }
  return `doc:${ds}::${doc}::${trimStr(item.snippet).slice(0, 120)}`
}

function sanitizeCitations(items?: KnowledgeCitationItem[] | null): KnowledgeCitationItem[] {
  if (!Array.isArray(items) || !items.length) return []
  const byId = new Map<string, KnowledgeCitationItem>()
  for (const item of items) {
    const id = item ? normalizeCitationId(trimStr(item.citationId)) : ""
    if (id) byId.set(id, { ...item, citationId: id })
  }
  return Array.from(byId.values())
}

const sortCitationsById = (items: KnowledgeCitationItem[]): KnowledgeCitationItem[] =>
  [...items].sort(
    (a, b) => parseCitationNumber(a.citationId) - parseCitationNumber(b.citationId) || a.citationId.localeCompare(b.citationId),
  )

export function mergeTurnCitations(
  existing: KnowledgeCitationItem[] | null | undefined,
  incoming: KnowledgeCitationItem[] | null | undefined,
): KnowledgeCitationItem[] {
  const base = sanitizeCitations(existing)
  const added = sanitizeCitations(incoming)
  if (!base.length) return sortCitationsById(added)
  if (!added.length) return sortCitationsById(base)

  const merged = [...base]
  const fpToIdx = new Map<string, number>()
  const usedIds = new Set<string>()
  let maxNum = 0
  const trackId = (cid: string) => {
    usedIds.add(cid)
    const n = parseCitationNumber(cid)
    if (Number.isFinite(n) && n !== Number.MAX_SAFE_INTEGER && n > maxNum) maxNum = n
  }
  merged.forEach((item, idx) => {
    fpToIdx.set(buildSourceFingerprint(item), idx)
    trackId(item.citationId)
  })
  for (const item of added) {
    const fp = buildSourceFingerprint(item)
    const existingIdx = fpToIdx.get(fp)
    if (existingIdx !== undefined) {
      merged[existingIdx] = { ...merged[existingIdx], ...item, citationId: merged[existingIdx].citationId }
      continue
    }
    let assignedId = item.citationId
    while (usedIds.has(assignedId)) {
      maxNum += 1
      assignedId = `S${maxNum}`
    }
    fpToIdx.set(fp, merged.length)
    trackId(assignedId)
    merged.push({ ...item, citationId: assignedId })
  }
  return sortCitationsById(merged)
}

export function applyKnowledgeCitationsEvent(
  state: KnowledgeCitationState, payload: KnowledgeCitationsEventPayload | null | undefined, explicitTurnId?: string | null,
): KnowledgeCitationState {
  if (!payload) return state
  const incomingSession = trimStr(payload.sessionId)
  if (incomingSession && incomingSession !== state.sessionKey) return state
  const sanitized = sanitizeCitations(payload.citations)
  if (!sanitized.length) return state
  const targetTurnId = trimStr(explicitTurnId) || state.activeTurnId
  return targetTurnId
    ? { ...state, pendingCitations: null, byTurn: { ...state.byTurn, [targetTurnId]: mergeTurnCitations(state.byTurn[targetTurnId], sanitized) } }
    : { ...state, pendingCitations: mergeTurnCitations(state.pendingCitations, sanitized) }
}

export function applyTurnStarted(
  state: KnowledgeCitationState, assistantTurnId: string, startedSessionId?: string | null,
): KnowledgeCitationState {
  const turnId = assistantTurnId.trim()
  if (!turnId) return state
  const nextSession = trimStr(startedSessionId) || state.sessionKey
  if (nextSession !== state.sessionKey && state.sessionKey !== "_default") {
    return { ...createCitationState(nextSession, state.workspaceKey), activeTurnId: turnId }
  }
  const promoted = state.pendingCitations
  const hasPromoted = Boolean(promoted?.length)
  return {
    ...state,
    sessionKey: nextSession,
    activeTurnId: turnId,
    pendingCitations: hasPromoted || nextSession !== state.sessionKey ? null : state.pendingCitations,
    byTurn: hasPromoted ? { ...state.byTurn, [turnId]: mergeTurnCitations(state.byTurn[turnId], promoted) } : state.byTurn,
  }
}

export function applyTurnFinished(state: KnowledgeCitationState, assistantTurnId?: string | null): KnowledgeCitationState {
  const finishedId = trimStr(assistantTurnId)
  if (!state.activeTurnId || (finishedId && state.activeTurnId !== finishedId)) return state
  return { ...state, activeTurnId: null }
}

export function hydrateCitationState(
  state: KnowledgeCitationState, hydratedByTurn: Record<string, KnowledgeCitationItem[]>,
): KnowledgeCitationState {
  const entries = Object.entries(hydratedByTurn || {})
  if (!entries.length) return state
  let changed = false
  const nextByTurn: Record<string, KnowledgeCitationItem[]> = { ...state.byTurn }
  for (const [turnId, items] of entries) {
    if (!turnId || !Array.isArray(items) || !items.length) continue
    const prev = nextByTurn[turnId]
    const merged = mergeTurnCitations(items, prev)
    if (buildKnowledgeCitationsSignature(prev) !== buildKnowledgeCitationsSignature(merged)) {
      nextByTurn[turnId] = merged
      changed = true
    }
  }
  return changed ? { ...state, byTurn: nextByTurn } : state
}

const optStr = (r: Record<string, unknown>, ...keys: string[]) =>
  keys.map((k) => r[k]).find((v): v is string => typeof v === "string")
const optNum = (r: Record<string, unknown>, ...keys: string[]) =>
  keys.map((k) => r[k]).find((v): v is number => typeof v === "number") ?? null
const firstTrimmed = (r: Record<string, unknown>, ...keys: string[]) =>
  keys.map((k) => trimStr(r[k])).find(Boolean) ?? ""

function toCitationItem(raw: unknown, fallbackIdx: number): KnowledgeCitationItem | null {
  if (!raw || typeof raw !== "object") return null
  const r = raw as Record<string, unknown>
  const idFallback = trimStr(r.id)
  const rawCid = trimStr(r.citationId) || (/^S\d+$/i.test(idFallback) ? idFallback : `S${fallbackIdx + 1}`)
  const documentId = firstTrimmed(r, "documentId", "sourcePath", "sourceName")
  const datasetId = firstTrimmed(r, "datasetId", "dataset")
  if (!documentId && !datasetId) return null
  return {
    citationId: normalizeCitationId(rawCid), datasetId, documentId: documentId || datasetId,
    datasetName: optStr(r, "datasetName"), scope: optStr(r, "scope"), chunkId: optStr(r, "chunkId"),
    sourceName: optStr(r, "sourceName", "sourceTitle"), sourcePath: optStr(r, "sourcePath"),
    sectionTitle: optStr(r, "sectionTitle") ?? null, pageNumber: optNum(r, "pageNumber"),
    startOffset: optNum(r, "startOffset", "charStart"), endOffset: optNum(r, "endOffset", "charEnd"),
    score: optNum(r, "score"),
    snippet: optStr(r, "snippet", "excerpt") ?? (typeof r.content === "string" ? r.content.slice(0, 360) : undefined),
    mediaRefs: Array.isArray(r.mediaRefs) ? (r.mediaRefs as KnowledgeCitationItem["mediaRefs"]) : undefined,
  }
}

function extractRawCitationsList(container: unknown): KnowledgeCitationItem[] {
  if (!container || typeof container !== "object") return []
  const rec = container as Record<string, unknown>
  const list = [rec.citations, rec.sources, rec.hits].find(Array.isArray)
  return list
    ? list.map((row, idx) => toCitationItem(row, idx)).filter((item): item is KnowledgeCitationItem => item !== null)
    : []
}

function extractJsonCitations(val: unknown): KnowledgeCitationItem[] {
  const s = trimStr(val)
  if (!s.startsWith("{")) return []
  try {
    return extractRawCitationsList(JSON.parse(s))
  } catch {
    return []
  }
}

export function extractCitationsFromTrajectory(
  entries: TrajectoryEntry[] | null | undefined,
): Record<string, KnowledgeCitationItem[]> {
  if (!Array.isArray(entries) || !entries.length) return {}
  const byTurn: Record<string, KnowledgeCitationItem[]> = {}
  let currentTurnId: string | null = null
  for (const e of entries) {
    if (!e) continue
    if (e.kind === "user") {
      currentTurnId = e.turnId ? `${e.turnId}-a` : null
      continue
    }
    const turnId = e.turnId ? `${e.turnId}-a` : currentTurnId || `traj-${e.id}-a`
    if (e.kind === "assistant" || e.kind === "tool" || e.kind === "thinking") currentTurnId = turnId
    const rawObj = e.rawContent && typeof e.rawContent === "object" ? (e.rawContent as Record<string, unknown>) : null
    const candidates = [
      ...extractRawCitationsList(e.sourceMeta),
      ...(rawObj
        ? [...extractRawCitationsList(rawObj), ...extractJsonCitations(rawObj.output)]
        : extractJsonCitations(e.rawContent)),
    ]
    if (candidates.length > 0 && turnId) byTurn[turnId] = mergeTurnCitations(byTurn[turnId], candidates)
  }
  return byTurn
}

const buildStorageSlotKey = (workspaceKey: string, sessionKey: string): string =>
  `${workspaceKey.trim()}::${normalizeCitationSessionKey(sessionKey)}`
const resolveStorage = <T>(storage?: T | null): T | Storage | null =>
  storage !== undefined ? storage : typeof window !== "undefined" ? window.localStorage : null

function readCitationStore(storage: Pick<Storage, "getItem">): PersistedCitationsStore {
  try {
    const raw = storage.getItem(CITATIONS_STORAGE_KEY)
    const parsed = raw ? (JSON.parse(raw) as Partial<PersistedCitationsStore>) : null
    if (parsed?.sessions && typeof parsed.sessions === "object") {
      return {
        order: Array.isArray(parsed.order) ? parsed.order.filter((k): k is string => typeof k === "string") : [],
        sessions: { ...parsed.sessions },
      }
    }
  } catch {
    // ignore malformed or inaccessible storage
  }
  return { order: [], sessions: {} }
}

export function loadPersistedTurnCitations(
  workspaceKey: string, sessionKey: string, storage?: Pick<Storage, "getItem"> | null,
): Record<string, KnowledgeCitationItem[]> {
  const target = resolveStorage(storage)
  const record = target ? readCitationStore(target).sessions[buildStorageSlotKey(workspaceKey, sessionKey)] : null
  if (!record || typeof record !== "object") return {}
  return Object.fromEntries(
    Object.entries(record)
      .map(([turnId, list]) => [turnId, sanitizeCitations(list)] as const)
      .filter(([, list]) => list.length > 0),
  )
}

export function savePersistedTurnCitations(
  workspaceKey: string, sessionKey: string, byTurn: Record<string, KnowledgeCitationItem[]>,
  storage?: Pick<Storage, "getItem" | "setItem"> | null,
): void {
  const target = resolveStorage(storage)
  if (!target || !Object.values(byTurn).some((items) => Array.isArray(items) && items.length > 0)) return
  try {
    const store = readCitationStore(target)
    const slot = buildStorageSlotKey(workspaceKey, sessionKey)
    store.sessions[slot] = byTurn
    store.order = [...store.order.filter((k) => k !== slot), slot]
    while (store.order.length > MAX_PERSISTED_SESSIONS) {
      const evicted = store.order.shift()
      if (evicted) delete store.sessions[evicted]
    }
    target.setItem(CITATIONS_STORAGE_KEY, JSON.stringify(store))
  } catch {
    // ignore storage quota or disabled storage errors
  }
}

export function buildKnowledgeCitationsSignature(citations?: KnowledgeCitationItem[] | null): string {
  if (!citations?.length) return ""
  return citations
    .map(
      (c) =>
        `${c.citationId}|${c.datasetId}|${c.documentId}|${c.chunkId ?? ""}|${c.score ?? ""}|${c.snippet ?? ""}|${c.sourceName ?? ""}|${c.pageNumber ?? ""}|${c.startOffset ?? ""}|${c.endOffset ?? ""}|${c.mediaRefs?.length ?? 0}`,
    )
    .join("\u001f")
}

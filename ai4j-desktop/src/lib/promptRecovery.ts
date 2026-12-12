import type { ChatTurn, SentMessageSnapshot, TurnFailureKind } from "@/types"

const TIMEOUT_OR_DROP_RE = /timeout|timed out|abort|network.*changed|socket|reset|broken pipe|eof|dropped|incomplete|load failed/i
const CONN_REFUSED_RE = /econnrefused|connection refused|err_connection_refused/i

export function extractHttpStatus(err: unknown): number | null {
  if (err && typeof err === "object" && "status" in err) {
    const raw = (err as { status?: unknown }).status
    if (typeof raw === "number" && Number.isFinite(raw) && raw >= 100 && raw <= 599) return raw
  }
  const msg = err instanceof Error ? err.message : String(err ?? "")
  const m = /\bHTTP\s+([45]\d{2})\b/i.exec(msg)
  return m ? Number.parseInt(m[1], 10) : null
}

export function classifyPromptSendError(err: unknown): Exclude<TurnFailureKind, "partial_interrupted"> {
  const status = extractHttpStatus(err)
  if (status !== null) {
    return status === 408 || status === 504 ? "unknown_acceptance" : "not_accepted"
  }
  const name = err instanceof Error ? err.name : ""
  const msg = err instanceof Error ? err.message : String(err ?? "")
  if (CONN_REFUSED_RE.test(msg)) return "not_accepted"
  if (name === "AbortError" || name === "TimeoutError" || TIMEOUT_OR_DROP_RE.test(msg)) return "unknown_acceptance"
  if (err instanceof TypeError) return "unknown_acceptance"
  return "not_accepted"
}

export function hasPartialAssistantOutput(turn: Pick<ChatTurn, "text" | "thinking" | "tools" | "timeline">): boolean {
  if (turn.text && turn.text.trim().length > 0) return true
  if (turn.thinking && turn.thinking.trim().length > 0) return true
  if (turn.tools && turn.tools.length > 0) return true
  if (turn.timeline && turn.timeline.some((it) => (it.kind === "text" || it.kind === "thinking") && it.text.trim().length > 0)) return true
  return false
}

export function cloneSentSnapshot(snapshot: SentMessageSnapshot, nextClientRequestId?: string): SentMessageSnapshot {
  return {
    ...snapshot,
    clientRequestId: nextClientRequestId ?? snapshot.clientRequestId,
    attachments: snapshot.attachments.map((a) => ({ ...a })),
    mentionedFiles: [...snapshot.mentionedFiles],
    quotedSnippets: snapshot.quotedSnippets.map((q) => ({ ...q })),
    selectedSkills: snapshot.selectedSkills.map((s) => ({ ...s })),
    pastedTexts: snapshot.pastedTexts ? snapshot.pastedTexts.map((p) => ({ ...p })) : [],
  }
}

export function mergeSuggestionIntoDraft(currentDraft: string, suggestion: string): string {
  const cleanSuggestion = suggestion.trim()
  if (!cleanSuggestion) return currentDraft
  const trimmedDraft = currentDraft.trimEnd()
  if (!trimmedDraft) return cleanSuggestion
  return `${trimmedDraft}\n${cleanSuggestion}`
}

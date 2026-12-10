import { applyDrainedOverlaysToTurns, applyStreamingSegmentsToTurn, type StreamingDeltaStore, type StreamingOverlaySegment } from "@/lib/streamingDeltaBuffer"
import {
  appendTimelineContext, appendTimelineDelta, appendTimelineMedia, appendTimelineSteer,
  deriveTurnTextFromTimeline, hhmm, parseUsageCounts, upsertTimelineTool,
} from "@/lib/trajectoryHydrator"
import type { ChatTimelineItem, ChatToolCall, ChatTurn, ContextInjectionItem, TurnMediaItem } from "@/types"

export interface TurnStartStatsSnapshot {
  totalTokens: number
  inputTokens: number
  uncachedInputTokens: number
  cacheReadTokens: number
  outputTokens: number
  startedAtMs: number
}

function findLastIndex<T>(items: T[], pred: (item: T) => boolean): number {
  for (let i = items.length - 1; i >= 0; i--) if (pred(items[i])) return i
  return -1
}

function replaceAt<T>(items: T[], idx: number, item: T): T[] {
  const next = [...items]
  next[idx] = item
  return next
}

const updateFlushedTurn = (
  prev: ChatTurn[], id: string, drained: StreamingOverlaySegment[], fn: (turn: ChatTurn) => ChatTurn,
): ChatTurn[] => prev.map((t) => (t.id === id ? fn(applyStreamingSegmentsToTurn(t, drained)) : t))

export function appendSteerToLatestAssistantTurn(
  turns: ChatTurn[], streamingStore: StreamingDeltaStore, steerText: string, stamp = hhmm(),
): ChatTurn[] {
  const drained = streamingStore.drainAll()
  const base = applyDrainedOverlaysToTurns(turns, drained)
  const cleaned = steerText.trim()
  if (!cleaned) return drained.size > 0 ? base : turns
  const streamingIdx = findLastIndex(base, (t) => t.role === "assistant" && Boolean(t.streaming))
  const idx = streamingIdx >= 0 ? streamingIdx : findLastIndex(base, (t) => t.role === "assistant")
  if (idx < 0) return base
  const nextTimeline = appendTimelineSteer(base[idx].timeline, cleaned, base[idx].id, stamp)
  return nextTimeline === base[idx].timeline ? base : replaceAt(base, idx, { ...base[idx], timeline: nextTimeline })
}

export function extractDirectTurnUsage(
  data: Record<string, unknown>, startSnap: TurnStartStatsSnapshot | null, fallbackModel: string, fallbackProvider?: string,
) {
  const c = parseUsageCounts(data, data.totalTokens)
  const usageDuration = Number(data.durationMs ?? 0) || (startSnap ? Math.max(0, Date.now() - startSnap.startedAtMs) : 0)
  const usageModel = typeof data.model === "string" && data.model ? data.model : fallbackModel
  const usageProvider = typeof data.provider === "string" && data.provider ? data.provider : fallbackProvider
  const directTurnUsage =
    c.totalTokens > 0 || c.inputTokens > 0 || c.outputTokens > 0
      ? {
          totalTokens: c.totalTokens || c.inputTokens + c.outputTokens,
          inputTokens: c.inputTokens || undefined,
          uncachedInputTokens: c.uncachedInputTokens || undefined,
          cacheReadTokens: c.cacheReadTokens || undefined,
          outputTokens: c.outputTokens || undefined,
          model: usageModel,
          provider: usageProvider,
          durationMs: usageDuration || undefined,
        }
      : undefined
  return { directTurnUsage, usageModel, usageProvider, usageDuration }
}

export function applyTrajectoryContextToTurns(
  prev: ChatTurn[], drained: Map<string, StreamingOverlaySegment[]>, targetAssistantId: string, ctxBlock: ContextInjectionItem,
): ChatTurn[] {
  const base = applyDrainedOverlaysToTurns(prev, drained)
  let targetIdx = targetAssistantId ? base.findIndex((item) => item.id === targetAssistantId) : -1
  if (targetIdx < 0 && base[base.length - 1]?.role === "assistant") targetIdx = base.length - 1
  if (targetIdx >= 0) {
    const nextTimeline = appendTimelineContext(base[targetIdx].timeline, ctxBlock, base[targetIdx].id)
    return nextTimeline === base[targetIdx].timeline ? base : replaceAt(base, targetIdx, { ...base[targetIdx], timeline: nextTimeline })
  }
  const userIdx = findLastIndex(base, (t) => t.role === "user")
  if (userIdx < 0) return base
  const existing = base[userIdx].contexts || []
  if (existing.some((c) => c.source === ctxBlock.source && c.body === ctxBlock.body)) return base
  return replaceAt(base, userIdx, { ...base[userIdx], contexts: [...existing, ctxBlock] })
}

export function applyTurnRetryResetToTurns(prev: ChatTurn[], id: string): ChatTurn[] {
  return prev.map((item) => {
    if (item.id !== id) return item
    const tl = item.timeline ? [...item.timeline] : []
    while (tl.length > 0 && (tl[tl.length - 1].kind === "text" || tl[tl.length - 1].kind === "thinking")) tl.pop()
    const thinking = tl.filter((x): x is Extract<ChatTimelineItem, { kind: "thinking" }> => x.kind === "thinking").map((x) => x.text).join("\n\n")
    return { ...item, timeline: tl, text: deriveTurnTextFromTimeline(tl), thinking }
  })
}

export function applyToolStartedToTurns(
  prev: ChatTurn[], id: string, drained: StreamingOverlaySegment[], data: Record<string, unknown>,
): ChatTurn[] {
  const callId = String(data.callId || `tool-${Date.now()}`)
  const args = data.arguments ?? data.detail
  const nextTool: ChatToolCall = {
    id: callId,
    verb: String(data.verb || data.tool || data.toolName || "tool"),
    target: data.target ? String(data.target) : "",
    status: "running",
    summary: data.summary ? String(data.summary) : "执行中",
    durationMs: 0,
    arguments: args ? String(args) : undefined,
  }
  return updateFlushedTurn(prev, id, drained, (flushed) => {
    const list = flushed.tools || []
    return list.some((x) => x.id === callId)
      ? flushed
      : { ...flushed, tools: [...list, nextTool], timeline: upsertTimelineTool(flushed.timeline, nextTool) }
  })
}

export function applyToolUpdateToTurns(
  prev: ChatTurn[], id: string, drained: StreamingOverlaySegment[], data: Record<string, unknown>, isFinished: boolean,
): ChatTurn[] {
  const callId = String(data.callId || "")
  const failed = data.failed === true || data.ok === false
  const rawOut = data.rawOutput ?? data.outputPreview
  const diffObj = data.diff as { file: string; filetype: string; patch: string } | undefined
  const rawStatus = data.status ? String(data.status) : null
  const liveStatus = rawStatus === "awaiting_approval" || rawStatus === "error" || rawStatus === "running" ? rawStatus : null
  return updateFlushedTurn(prev, id, drained, (flushed) => {
    let updatedTool: ChatToolCall | null = null
    const nextTools = (flushed.tools || []).map((x) => {
      if (x.id !== callId) return x
      updatedTool = isFinished
        ? {
            ...x,
            status: failed ? "error" : "success",
            durationMs: typeof data.durationMs === "number" ? data.durationMs : x.durationMs,
            summary: data.summary ? String(data.summary) : data.error ? String(data.error) : failed ? "执行失败" : "已完成",
            rawOutput: rawOut ? String(rawOut) : x.rawOutput,
            diff: diffObj ?? x.diff,
          }
        : { ...x, summary: String(data.summary ?? data.phase ?? "") || x.summary, status: liveStatus ?? x.status }
      return updatedTool
    })
    return { ...flushed, tools: nextTools, timeline: updatedTool ? upsertTimelineTool(flushed.timeline, updatedTool) : flushed.timeline }
  })
}

export function applyTurnCompletedToTurns(
  prev: ChatTurn[], id: string, drained: StreamingOverlaySegment[], finalOutput: string, directTurnUsage: ChatTurn["turnUsage"],
): ChatTurn[] {
  return updateFlushedTurn(prev, id, drained, (flushed) => {
    const hasText = Boolean(flushed.text.trim())
    return {
      ...flushed,
      streaming: false,
      timeline: !hasText && finalOutput ? appendTimelineDelta(flushed.timeline, "text", finalOutput, flushed.id) : flushed.timeline,
      text: hasText ? flushed.text : finalOutput,
      turnUsage: directTurnUsage ?? flushed.turnUsage,
    }
  })
}

export function applyTurnMediaToTurns(
  prev: ChatTurn[], drained: Map<string, StreamingOverlaySegment[]>, targetId: string, mediaItem: TurnMediaItem,
): ChatTurn[] {
  const base = applyDrainedOverlaysToTurns(prev, drained)
  const idx = targetId ? base.findIndex((item) => item.id === targetId) : findLastIndex(base, (item) => item.role === "assistant")
  if (idx < 0) return base
  const target = base[idx]
  const existing = target.media || []
  if (existing.some((m) => m.id === mediaItem.id || (mediaItem.path && m.path === mediaItem.path))) return base
  return replaceAt(base, idx, { ...target, media: [...existing, mediaItem], timeline: appendTimelineMedia(target.timeline, mediaItem) })
}

import {
  applyDrainedOverlaysToTurns,
  applyStreamingSegmentsToTurn,
  type StreamingDeltaStore,
  type StreamingOverlaySegment,
} from "@/lib/streamingDeltaBuffer"
import {
  appendTimelineContext,
  appendTimelineDelta,
  appendTimelineMedia,
  appendTimelineSteer,
  deriveTurnTextFromTimeline,
  hhmm,
  upsertTimelineTool,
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

export function appendSteerToLatestAssistantTurn(
  turns: ChatTurn[],
  streamingStore: StreamingDeltaStore,
  steerText: string,
  stamp = hhmm(),
): ChatTurn[] {
  const drained = streamingStore.drainAll()
  const base = applyDrainedOverlaysToTurns(turns, drained)
  const cleaned = steerText.trim()
  if (!cleaned) return drained.size > 0 ? base : turns
  let targetIdx = -1
  for (let i = base.length - 1; i >= 0; i--) {
    if (base[i].role === "assistant" && base[i].streaming) {
      targetIdx = i
      break
    }
  }
  if (targetIdx < 0) {
    for (let i = base.length - 1; i >= 0; i--) {
      if (base[i].role === "assistant") {
        targetIdx = i
        break
      }
    }
  }
  if (targetIdx < 0) return base
  const target = base[targetIdx]
  const nextTimeline = appendTimelineSteer(target.timeline, cleaned, target.id, stamp)
  if (nextTimeline === target.timeline) return base
  const next = [...base]
  next[targetIdx] = { ...target, timeline: nextTimeline }
  return next
}

export function extractDirectTurnUsage(
  data: Record<string, unknown>,
  startSnap: TurnStartStatsSnapshot | null,
  fallbackModel: string,
  fallbackProvider?: string,
) {
  const rawUsage = data.usage && typeof data.usage === "object" ? (data.usage as Record<string, unknown>) : null
  const usageTotal = Number(rawUsage?.totalTokens ?? rawUsage?.total_tokens ?? data.totalTokens ?? 0) || 0
  const usageInput = Number(rawUsage?.inputTokens ?? rawUsage?.prompt_tokens ?? data.inputTokens ?? 0) || 0
  const usageCacheRead = Number(rawUsage?.cacheReadTokens ?? rawUsage?.cached_tokens ?? data.cacheReadTokens ?? 0) || 0
  const usageUncached =
    Number(rawUsage?.uncachedInputTokens ?? data.uncachedInputTokens ?? Math.max(0, usageInput - usageCacheRead)) || 0
  const usageOutput = Number(rawUsage?.outputTokens ?? rawUsage?.completion_tokens ?? data.outputTokens ?? 0) || 0
  const usageDuration = Number(data.durationMs ?? 0) || (startSnap ? Math.max(0, Date.now() - startSnap.startedAtMs) : 0)
  const usageModel = typeof data.model === "string" && data.model ? data.model : fallbackModel
  const usageProvider = typeof data.provider === "string" && data.provider ? data.provider : fallbackProvider
  const directTurnUsage =
    usageTotal > 0 || usageInput > 0 || usageOutput > 0
      ? {
          totalTokens: usageTotal || usageInput + usageOutput,
          inputTokens: usageInput || undefined,
          uncachedInputTokens: usageUncached || undefined,
          cacheReadTokens: usageCacheRead || undefined,
          outputTokens: usageOutput || undefined,
          model: usageModel,
          provider: usageProvider,
          durationMs: usageDuration || undefined,
        }
      : undefined
  return { directTurnUsage, usageModel, usageProvider, usageDuration }
}

export function applyTrajectoryContextToTurns(
  prev: ChatTurn[],
  drained: Map<string, StreamingOverlaySegment[]>,
  targetAssistantId: string,
  ctxBlock: ContextInjectionItem,
): ChatTurn[] {
  const base = applyDrainedOverlaysToTurns(prev, drained)
  let targetIdx = targetAssistantId ? base.findIndex((item) => item.id === targetAssistantId) : -1
  if (targetIdx < 0 && base.length > 0 && base[base.length - 1].role === "assistant") {
    targetIdx = base.length - 1
  }
  if (targetIdx >= 0) {
    const target = base[targetIdx]
    const nextTimeline = appendTimelineContext(target.timeline, ctxBlock, target.id)
    if (nextTimeline === target.timeline) return base
    const next = [...base]
    next[targetIdx] = { ...target, timeline: nextTimeline }
    return next
  }
  for (let i = base.length - 1; i >= 0; i--) {
    if (base[i].role === "user") {
      const existing = base[i].contexts || []
      if (existing.some((c) => c.source === ctxBlock.source && c.body === ctxBlock.body)) return base
      const next = [...base]
      next[i] = { ...base[i], contexts: [...existing, ctxBlock] }
      return next
    }
  }
  return base
}

export function applyTurnRetryResetToTurns(prev: ChatTurn[], id: string): ChatTurn[] {
  return prev.map((item) => {
    if (item.id !== id) return item
    const tl = item.timeline ? [...item.timeline] : []
    while (tl.length > 0 && (tl[tl.length - 1].kind === "text" || tl[tl.length - 1].kind === "thinking")) {
      tl.pop()
    }
    return {
      ...item,
      timeline: tl,
      text: deriveTurnTextFromTimeline(tl),
      thinking: tl
        .filter((x): x is Extract<ChatTimelineItem, { kind: "thinking" }> => x.kind === "thinking")
        .map((x) => x.text)
        .join("\n\n"),
    }
  })
}

export function applyToolStartedToTurns(
  prev: ChatTurn[],
  id: string,
  drained: StreamingOverlaySegment[],
  data: Record<string, unknown>,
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
  return prev.map((item) => {
    if (item.id !== id) return item
    const flushed = applyStreamingSegmentsToTurn(item, drained)
    const list = flushed.tools || []
    if (list.some((x) => x.id === callId)) return flushed
    return { ...flushed, tools: [...list, nextTool], timeline: upsertTimelineTool(flushed.timeline, nextTool) }
  })
}

export function applyToolUpdateToTurns(
  prev: ChatTurn[],
  id: string,
  drained: StreamingOverlaySegment[],
  data: Record<string, unknown>,
  isFinished: boolean,
): ChatTurn[] {
  const callId = String(data.callId || "")
  const failed = data.failed === true || data.ok === false
  const rawOut = data.rawOutput ?? data.outputPreview
  const diffObj = data.diff as { file: string; filetype: string; patch: string } | undefined
  const rawStatus = data.status ? String(data.status) : null
  return prev.map((item) => {
    if (item.id !== id) return item
    const flushed = applyStreamingSegmentsToTurn(item, drained)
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
        : {
            ...x,
            summary: String(data.summary ?? data.phase ?? "") || x.summary,
            status:
              rawStatus === "awaiting_approval" || rawStatus === "error" || rawStatus === "running"
                ? rawStatus
                : x.status,
          }
      return updatedTool
    })
    return {
      ...flushed,
      tools: nextTools,
      timeline: updatedTool ? upsertTimelineTool(flushed.timeline, updatedTool) : flushed.timeline,
    }
  })
}

export function applyTurnCompletedToTurns(
  prev: ChatTurn[],
  id: string,
  drained: StreamingOverlaySegment[],
  finalOutput: string,
  directTurnUsage: ChatTurn["turnUsage"],
): ChatTurn[] {
  return prev.map((item) => {
    if (item.id !== id) return item
    const flushed = applyStreamingSegmentsToTurn(item, drained)
    const hasText = Boolean(flushed.text.trim())
    const nextTimeline =
      !hasText && finalOutput ? appendTimelineDelta(flushed.timeline, "text", finalOutput, flushed.id) : flushed.timeline
    return {
      ...flushed,
      streaming: false,
      timeline: nextTimeline,
      text: hasText ? flushed.text : finalOutput,
      turnUsage: directTurnUsage ?? flushed.turnUsage,
    }
  })
}

export function applyTurnMediaToTurns(
  prev: ChatTurn[],
  drained: Map<string, StreamingOverlaySegment[]>,
  targetId: string,
  mediaItem: TurnMediaItem,
): ChatTurn[] {
  const base = applyDrainedOverlaysToTurns(prev, drained)
  const idx = targetId
    ? base.findIndex((item) => item.id === targetId)
    : [...base].reverse().findIndex((item) => item.role === "assistant")
  const realIdx = targetId ? idx : idx >= 0 ? base.length - 1 - idx : -1
  if (realIdx < 0) return base
  return base.map((item, i) => {
    if (i !== realIdx) return item
    const existing = item.media || []
    if (existing.some((m) => m.id === mediaItem.id || (mediaItem.path && m.path === mediaItem.path))) return item
    return { ...item, media: [...existing, mediaItem], timeline: appendTimelineMedia(item.timeline, mediaItem) }
  })
}

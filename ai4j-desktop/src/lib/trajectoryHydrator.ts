import { appendTimelineA2ui, stripRawA2uiTags } from "@/lib/a2uiTimeline"
import { hydrateUserTurnInput } from "@/lib/attachmentBlocks"
import type {
  ChatTimelineItem,
  ChatToolCall,
  ChatTurn,
  CompactCheckpointInfo,
  ContextInjectionItem,
  ModelDescriptor,
  TrajectoryEntry,
  TurnMediaItem,
} from "@/types"

export function hhmm(): string {
  const d = new Date()
  return `${String(d.getHours()).padStart(2, "0")}:${String(d.getMinutes()).padStart(2, "0")}`
}

export function extractContextBlockFromEntry(e: TrajectoryEntry): ContextInjectionItem | null {
  if (e.kind !== "context") return null
  const source = String(e.source || e.label || "context").trim()
  if (source.toLowerCase() === "compact-checkpoint") return null
  const rawBody =
    (Array.isArray(e.blocks) && e.blocks.length > 0 && typeof e.blocks[0]?.text === "string"
      ? e.blocks[0].text
      : "") ||
    (typeof e.preview === "string" ? e.preview : "") ||
    (typeof e.summary === "string" ? e.summary : "")
  const body = rawBody.trim()
  if (!body) return null
  const lower = source.toLowerCase()
  return {
    source,
    body,
    supersedes: lower.includes("time") || lower.includes("mode") || lower.includes("snapshot"),
  }
}

export function extractCompactInfoFromRecord(
  obj: Record<string, unknown> | null | undefined,
  fallbackSummary = "",
  fallbackId = "",
): CompactCheckpointInfo {
  const rec = obj ?? {}
  const toNum = (v: unknown): number | undefined => {
    const n = Number(v)
    return Number.isFinite(n) && n >= 0 ? n : undefined
  }
  const compactionId = String(rec.compactionId || fallbackId || `compact-${Date.now()}`).trim()
  const beforeTokens = toNum(rec.beforeTokens ?? rec.estimatedTokensBefore) ?? 0
  const afterTokens = toNum(rec.afterTokens ?? rec.estimatedTokensAfter) ?? 0
  const beforeItemCount = toNum(rec.beforeItemCount ?? rec.itemsBefore)
  const afterItemCount = toNum(rec.afterItemCount ?? rec.itemsAfter)
  const strategy =
    typeof rec.strategy === "string" && rec.strategy.trim() ? rec.strategy.trim() : undefined
  const fallbackSummaryFlag =
    typeof rec.fallbackSummary === "boolean"
      ? rec.fallbackSummary
      : typeof rec.fallback === "boolean"
        ? rec.fallback
        : undefined
  const automatic = typeof rec.automatic === "boolean" ? rec.automatic : undefined
  const forkedPrefix = typeof rec.forkedPrefix === "boolean" ? rec.forkedPrefix : undefined
  const summaryRaw =
    typeof rec.summary === "string" && rec.summary.trim()
      ? rec.summary.trim()
      : fallbackSummary.trim()
  return {
    compactionId,
    beforeTokens,
    afterTokens,
    beforeItemCount,
    afterItemCount,
    strategy,
    fallbackSummary: fallbackSummaryFlag,
    automatic,
    forkedPrefix,
    summary: summaryRaw || undefined,
  }
}

export function extractCompactInfoFromEntry(e: TrajectoryEntry): CompactCheckpointInfo {
  const meta =
    e.sourceMeta && typeof e.sourceMeta === "object"
      ? e.sourceMeta
      : e.rawContent && typeof e.rawContent === "object"
        ? (e.rawContent as Record<string, unknown>)
        : {}
  const blockText = Array.isArray(e.blocks)
    ? e.blocks
        .filter(
          (b) =>
            String(b.type || "").toUpperCase() === "TEXT" &&
            typeof b.text === "string" &&
            b.text.trim(),
        )
        .map((b) => b.text!.trim())
        .join("\n\n")
    : ""
  const fallbackSummary = blockText || (e.preview || e.summary || "").trim()
  const fallbackId = e.compactionId || e.id
  return extractCompactInfoFromRecord(meta, fallbackSummary, fallbackId)
}

export function buildCompactTurn(info: CompactCheckpointInfo, timestamp?: string): ChatTurn {
  return {
    id: `compact-${info.compactionId}`,
    role: "compact",
    timestamp: timestamp || hhmm(),
    text: info.summary || "",
    compact: info,
  }
}

export function appendCompactTurnIfMissing(prev: ChatTurn[], compactTurn: ChatTurn): ChatTurn[] {
  const cid = compactTurn.compact?.compactionId
  if (
    cid &&
    prev.some(
      (t) =>
        t.role === "compact" &&
        (t.compact?.compactionId === cid || t.id === compactTurn.id),
    )
  ) {
    return prev
  }
  const last = prev[prev.length - 1]
  if (
    last &&
    last.role === "compact" &&
    last.compact &&
    compactTurn.compact &&
    last.compact.beforeTokens === compactTurn.compact.beforeTokens &&
    last.compact.afterTokens === compactTurn.compact.afterTokens &&
    (last.compact.summary || "") === (compactTurn.compact.summary || "")
  ) {
    return prev
  }
  return [...prev, compactTurn]
}

export function appendTimelineDelta(
  timeline: ChatTimelineItem[] | undefined,
  kind: "thinking" | "text",
  delta: string,
  turnId: string,
): ChatTimelineItem[] {
  const list = timeline ? [...timeline] : []
  const last = list[list.length - 1]
  if (last && last.kind === kind) {
    list[list.length - 1] = { ...last, text: last.text + delta }
    return list
  }
  list.push({
    id: `${turnId}-${kind}-${list.length}`,
    kind,
    text: delta,
  })
  return list
}

export function appendTimelineContext(
  timeline: ChatTimelineItem[] | undefined,
  ctx: ContextInjectionItem,
  turnId: string,
): ChatTimelineItem[] {
  const list = timeline ? [...timeline] : []
  if (
    list.some(
      (item) =>
        item.kind === "context" &&
        item.context.source === ctx.source &&
        item.context.body === ctx.body,
    )
  ) {
    return list
  }
  list.push({
    id: `${turnId}-ctx-${list.length}`,
    kind: "context",
    context: ctx,
  })
  return list
}

export function upsertTimelineTool(
  timeline: ChatTimelineItem[] | undefined,
  tool: ChatToolCall,
): ChatTimelineItem[] {
  const list = timeline ? [...timeline] : []
  const idx = list.findIndex((item) => item.kind === "tool" && item.tool.id === tool.id)
  if (idx >= 0) {
    list[idx] = { id: tool.id, kind: "tool", tool }
    return list
  }
  list.push({ id: tool.id, kind: "tool", tool })
  return list
}

export function appendTimelineMedia(
  timeline: ChatTimelineItem[] | undefined,
  media: TurnMediaItem,
): ChatTimelineItem[] {
  const list = timeline ? [...timeline] : []
  if (
    list.some(
      (item) =>
        item.kind === "media" &&
        (item.media.id === media.id || (media.path && item.media.path === media.path)),
    )
  ) {
    return list
  }
  list.push({ id: `media-${media.id}`, kind: "media", media })
  return list
}

export function appendTimelineSteer(
  timeline: ChatTimelineItem[] | undefined,
  text: string,
  turnId: string,
  timestamp?: string,
): ChatTimelineItem[] {
  const clean = text.trim()
  if (!clean) return timeline ?? []
  const list = timeline ? [...timeline] : []
  for (let i = list.length - 1; i >= 0; i--) {
    const item = list[i]
    if (item.kind === "steer") {
      if (item.text.trim() === clean) return list
      break
    }
  }
  list.push({
    id: `${turnId}-steer-${list.length}-${Date.now()}`,
    kind: "steer",
    text: clean,
    timestamp: timestamp || hhmm(),
  })
  return list
}

export function findModelDescriptor(
  items: ModelDescriptor[],
  modelId?: string | null,
): ModelDescriptor | null {
  if (!modelId || items.length === 0) return null
  const exact = items.find((m) => m.id === modelId)
  if (exact) return exact
  const lower = modelId.toLowerCase()
  return items.find((m) => m.id.toLowerCase() === lower) ?? null
}

export function formatModelWindowShort(tokens?: number): string {
  if (!tokens || tokens <= 0) return ""
  if (tokens >= 1_000_000) return `${(tokens / 1_000_000).toFixed(1).replace(/\.0$/, "")}M`
  if (tokens >= 1_000) return `${Math.round(tokens / 1_000)}K`
  return String(tokens)
}

export function stripMarkdownPreview(raw: string): string {
  return raw
    .replace(/```[\s\S]*?```/g, " [代码] ")
    .replace(/`([^`]+)`/g, "$1")
    .replace(/!\[[^\]]*\]\([^)]*\)/g, " [图片] ")
    .replace(/\[([^\]]+)\]\([^)]*\)/g, "$1")
    .replace(/^#{1,6}\s+/gm, "")
    .replace(/[*_~>]+/g, "")
    .replace(/\s+/g, " ")
    .trim()
}

export function deriveTurnTextFromTimeline(timeline: ChatTimelineItem[]): string {
  return timeline
    .filter((item): item is Extract<ChatTimelineItem, { kind: "text" }> => item.kind === "text")
    .map((item) => item.text)
    .filter((s) => s.length > 0)
    .join("\n\n")
}

export function hydrateTurnsFromTrajectory(entries: TrajectoryEntry[]): ChatTurn[] {
  const turns: ChatTurn[] = []
  const state: {
    currentAssistant: ChatTurn | null
    lastUser: ChatTurn | null
    pendingContexts: ContextInjectionItem[]
  } = {
    currentAssistant: null,
    lastUser: null,
    pendingContexts: [],
  }

  const ensureAssistant = (e: TrajectoryEntry, stamp: string): ChatTurn => {
    if (!state.currentAssistant) {
      const id = e.turnId ? `${e.turnId}-a` : `traj-${e.id}-a`
      const initialTimeline: ChatTimelineItem[] = []
      for (const ctx of state.pendingContexts) {
        initialTimeline.push({
          id: `${id}-ctx-${initialTimeline.length}`,
          kind: "context",
          context: ctx,
        })
      }
      state.pendingContexts = []
      state.currentAssistant = {
        id,
        role: "assistant",
        text: "",
        thinking: "",
        tools: [],
        timeline: initialTimeline,
        streaming: false,
        timestamp: stamp,
      }
      turns.push(state.currentAssistant)
    }
    return state.currentAssistant
  }

  for (const e of entries) {
    const stamp = e.timestampMs
      ? new Date(e.timestampMs).toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" })
      : ""
    if (e.kind === "user") {
      if (state.pendingContexts.length > 0 && state.lastUser) {
        state.lastUser.contexts = [...(state.lastUser.contexts || []), ...state.pendingContexts]
        state.pendingContexts = []
      }
      state.currentAssistant = null
      const userBlocksText = Array.isArray(e.blocks)
        ? e.blocks.filter((b) => String(b.type || "").toUpperCase() === "TEXT" && typeof b.text === "string" && b.text.trim()).map((b) => b.text!).join("\n\n")
        : ""
      const rawText = typeof e.rawContent === "string" ? e.rawContent : userBlocksText || (e.preview || e.summary || "").trim()
      const { cleanText, attachments } = hydrateUserTurnInput(rawText, e.blocks)
      if (!cleanText && attachments.length === 0) continue
      const uTurn: ChatTurn = {
        id: e.turnId ? `${e.turnId}-u` : `traj-${e.id}-u`,
        role: "user",
        text: cleanText,
        attachments: attachments.length > 0 ? attachments : undefined,
        contexts: [],
        timestamp: stamp,
      }
      turns.push(uTurn)
      state.lastUser = uTurn
    } else if (e.kind === "context") {
      const ctx = extractContextBlockFromEntry(e)
      if (!ctx) continue
      if (state.currentAssistant) {
        state.currentAssistant.timeline = appendTimelineContext(
          state.currentAssistant.timeline,
          ctx,
          state.currentAssistant.id,
        )
      } else {
        if (!state.pendingContexts.some((c) => c.source === ctx.source && c.body === ctx.body)) {
          state.pendingContexts.push(ctx)
        }
      }
    } else if (e.kind === "compact") {
      const compactInfo = extractCompactInfoFromEntry(e)
      const compactTurn = buildCompactTurn(compactInfo, stamp)
      if (
        !turns.some((t) => t.role === "compact" && t.compact?.compactionId === compactInfo.compactionId)
      ) {
        turns.push(compactTurn)
      }
      state.currentAssistant = null
    } else if (e.kind === "thinking") {
      const assistant = ensureAssistant(e, stamp)
      const hasBlocks = Array.isArray(e.blocks) && e.blocks.length > 0
      const reasoningBlockText = hasBlocks
        ? e.blocks!
            .filter(
              (b) =>
                String(b.type || "").toUpperCase() === "REASONING" &&
                typeof b.text === "string" &&
                b.text.trim(),
            )
            .map((b) => b.text!.trim())
            .join("\n\n")
        : ""
      const thinkingText = (
        reasoningBlockText ||
        (e.thinkingPreview || "").trim() ||
        (e.preview || e.summary || "").trim()
      ).trim()
      if (thinkingText) {
        assistant.timeline = [
          ...(assistant.timeline || []),
          {
            id: `${assistant.id}-thinking-${(assistant.timeline || []).length}`,
            kind: "thinking",
            text: thinkingText,
          },
        ]
        assistant.thinking = assistant.thinking
          ? `${assistant.thinking}\n\n${thinkingText}`
          : thinkingText
      }
      assistant.streaming = e.status === "running"
    } else if (e.kind === "tool") {
      const assistant = ensureAssistant(e, stamp)
      const status: "running" | "awaiting_approval" | "success" | "error" =
        e.failed || e.status === "error" || e.status === "failed"
          ? "error"
          : e.status === "running"
            ? "running"
            : "success"
      const rawObj = e.rawContent && typeof e.rawContent === "object" ? (e.rawContent as Record<string, unknown>) : null
      const toolArgs = (typeof rawObj?.arguments === "string" && rawObj.arguments) || (typeof e.blocks?.[0]?.arguments === "string" ? e.blocks[0].arguments : undefined)
      const toolOut = typeof e.rawContent === "string" ? e.rawContent : typeof rawObj?.output === "string" ? rawObj.output : e.preview
      const toolItem: ChatToolCall = {
        id: e.callId || e.id,
        verb: e.verb || e.toolName || "tool",
        target: e.target || "",
        status,
        summary: e.summary || e.preview || "",
        durationMs: e.durationMs || 0,
        arguments: toolArgs,
        rawOutput: toolOut,
        diff: e.diff,
      }
      assistant.tools = [...(assistant.tools || []), toolItem]
      assistant.timeline = upsertTimelineTool(assistant.timeline, toolItem)
      if ((e.toolName === "read_image" || e.verb === "Read image") && status === "success") {
        let imgPath = e.target || ""
        let imgName = imgPath ? imgPath.split(/[/\\]/).pop() || imgPath : "image"
        let sizeBytes: number | undefined
        if (typeof toolOut === "string" && toolOut.trim().startsWith("{")) {
          try {
            const parsed = JSON.parse(toolOut) as Record<string, unknown>
            if (typeof parsed.path === "string" && parsed.path) imgPath = parsed.path
            if (typeof parsed.name === "string" && parsed.name) imgName = parsed.name
            if (typeof parsed.sizeBytes === "number") sizeBytes = parsed.sizeBytes
          } catch {
            // ignore non-json
          }
        }
        if (imgPath) {
          const mediaItem: TurnMediaItem = {
            id: `traj-img-${e.callId || e.id}`,
            kind: "image",
            name: imgName,
            path: imgPath,
            sizeBytes,
          }
          const existing = assistant.media || []
          if (!existing.some((m) => m.path === imgPath)) {
            assistant.media = [...existing, mediaItem]
          }
          assistant.timeline = appendTimelineMedia(assistant.timeline, mediaItem)
        }
      }
    } else if (e.kind === "assistant") {
      const assistant = ensureAssistant(e, stamp)
      const hasBlocks = Array.isArray(e.blocks) && e.blocks.length > 0
      const reasoningBlockText = hasBlocks
        ? e.blocks!
            .filter(
              (b) =>
                String(b.type || "").toUpperCase() === "REASONING" &&
                typeof b.text === "string" &&
                b.text.trim(),
            )
            .map((b) => b.text!.trim())
            .join("\n\n")
        : ""
      const textBlockContent = hasBlocks
        ? e.blocks!
            .filter(
              (b) =>
                String(b.type || "").toUpperCase() === "TEXT" &&
                typeof b.text === "string" &&
                b.text.trim(),
            )
            .map((b) => b.text!)
            .join("\n\n")
        : ""
      const rawObj =
        e.rawContent && typeof e.rawContent === "object"
          ? (e.rawContent as Record<string, unknown>)
          : null
      const rawThinking =
        rawObj && typeof rawObj.thinking === "string" ? rawObj.thinking.trim() : ""
      const rawOutput =
        typeof e.rawContent === "string"
          ? e.rawContent
          : rawObj && typeof rawObj.output === "string"
            ? rawObj.output
            : ""
      const thinkingText = reasoningBlockText || rawThinking || (e.thinkingPreview || "").trim()
      let content = textBlockContent || rawOutput
      if (!content && !hasBlocks) {
        const fallback = (e.preview || e.summary || "").trim()
        if (fallback && fallback !== "(仅工具调用)" && fallback !== thinkingText) {
          content = fallback
        }
      }
      if (thinkingText) {
        assistant.timeline = [
          ...(assistant.timeline || []),
          {
            id: `${assistant.id}-thinking-${(assistant.timeline || []).length}`,
            kind: "thinking",
            text: thinkingText,
          },
        ]
        assistant.thinking = assistant.thinking
          ? `${assistant.thinking}\n\n${thinkingText}`
          : thinkingText
      }
      if (content) {
        content = stripRawA2uiTags(content)
      }
      if (content) {
        assistant.timeline = [
          ...(assistant.timeline || []),
          {
            id: `${assistant.id}-text-${(assistant.timeline || []).length}`,
            kind: "text",
            text: content,
          },
        ]
        assistant.text = assistant.text ? `${assistant.text}\n\n${content}` : content
      }
      if (e.status === "error" || e.failed) {
        assistant.error = e.summary || "执行失败"
      }
      const meta = e.sourceMeta && typeof e.sourceMeta === "object" ? e.sourceMeta : null
      const metaUsage =
        meta && meta.usage && typeof meta.usage === "object"
          ? (meta.usage as Record<string, unknown>)
          : null
      const entryTokens =
        Number(metaUsage?.totalTokens ?? metaUsage?.total_tokens ?? e.tokenCount ?? 0) || 0
      const entryInput =
        Number(metaUsage?.inputTokens ?? metaUsage?.prompt_tokens ?? meta?.inputTokens ?? 0) || 0
      const entryCacheRead =
        Number(
          metaUsage?.cacheReadTokens ?? metaUsage?.cached_tokens ?? meta?.cacheReadTokens ?? 0,
        ) || 0
      const entryUncached =
        Number(
          metaUsage?.uncachedInputTokens ??
            meta?.uncachedInputTokens ??
            Math.max(0, entryInput - entryCacheRead),
        ) || 0
      const entryOutput =
        Number(
          metaUsage?.outputTokens ?? metaUsage?.completion_tokens ?? meta?.outputTokens ?? 0,
        ) || 0
      const entryDur = Number(meta?.durationMs ?? e.durationMs ?? 0) || 0
      const sourceStr = typeof e.source === "string" ? e.source : ""
      let parsedProvider: string | undefined =
        typeof meta?.provider === "string" ? meta.provider : undefined
      let parsedModel: string | undefined =
        typeof meta?.model === "string" ? meta.model : undefined
      if (!parsedModel && sourceStr.startsWith("model:")) {
        const rest = sourceStr.slice(6)
        const slashIdx = rest.indexOf("/")
        if (slashIdx > 0) {
          parsedProvider = parsedProvider || rest.slice(0, slashIdx)
          parsedModel = rest.slice(slashIdx + 1)
        } else if (rest) {
          parsedModel = rest
        }
      }
      if (entryTokens > 0 || entryInput > 0 || entryOutput > 0 || entryDur > 0) {
        const prev = assistant.turnUsage
        const nextTotal = (prev?.totalTokens ?? 0) + (entryTokens || entryInput + entryOutput)
        const nextInput = (prev?.inputTokens ?? 0) + entryInput
        const nextCacheRead = (prev?.cacheReadTokens ?? 0) + entryCacheRead
        const nextUncached = (prev?.uncachedInputTokens ?? 0) + entryUncached
        const nextOutput = (prev?.outputTokens ?? 0) + entryOutput
        const nextDur = (prev?.durationMs ?? 0) + entryDur
        assistant.turnUsage = {
          totalTokens: nextTotal || undefined,
          inputTokens: nextInput || undefined,
          uncachedInputTokens: nextUncached || undefined,
          cacheReadTokens: nextCacheRead || undefined,
          outputTokens: nextOutput || undefined,
          model: parsedModel || prev?.model,
          provider: parsedProvider || prev?.provider,
          durationMs: nextDur || undefined,
        }
      }
      assistant.streaming = e.status === "running"
    } else if (e.kind === "a2ui" && !e.blocking && e.surfaceId) {
      const assistant = ensureAssistant(e, stamp)
      assistant.timeline = appendTimelineA2ui(assistant.timeline, e.surfaceId)
    }
  }
  if (state.pendingContexts.length > 0 && state.lastUser) {
    state.lastUser.contexts = [...(state.lastUser.contexts || []), ...state.pendingContexts]
  }
  return turns
}

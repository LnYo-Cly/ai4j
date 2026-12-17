import { appendTimelineA2ui, stripRawA2uiTags } from "@/lib/a2uiTimeline"
import { hydrateUserTurnInput } from "@/lib/attachmentBlocks"
import { isRecord, trimmedString, tryParseJsonObject } from "@/lib/toolParsers"
import type {
  ChatTimelineItem, ChatToolCall, ChatTurn, CompactCheckpointInfo,
  ContextInjectionItem, ModelDescriptor, TrajectoryEntry, TurnMediaItem, TypedBlock,
} from "@/types"

const toNonNegNum = (v: unknown): number | undefined => {
  const n = Number(v)
  return Number.isFinite(n) && n >= 0 ? n : undefined
}
const optBool = (v: unknown): boolean | undefined => (typeof v === "boolean" ? v : undefined)

function joinBlocksByType(blocks: TypedBlock[] | undefined, blockType: string, trimEach = false): string {
  if (!Array.isArray(blocks) || blocks.length === 0) return ""
  return blocks
    .filter((b) => String(b.type || "").toUpperCase() === blockType && typeof b.text === "string" && b.text.trim())
    .map((b) => (trimEach ? b.text!.trim() : b.text!))
    .join("\n\n")
}

export function parseUsageCounts(meta: Record<string, unknown> | null, fallbackTotal?: unknown) {
  const u = isRecord(meta?.usage) ? meta.usage : null
  const inputTokens =
    Number(
      u?.inputTokens ?? u?.prompt_tokens ?? u?.input_tokens ?? meta?.inputTokens ?? meta?.prompt_tokens ?? meta?.input_tokens ?? 0,
    ) || 0
  const cacheReadTokens =
    Number(
      u?.cacheReadTokens ?? u?.cacheReadInputTokens ?? u?.cache_read_input_tokens ?? u?.cached_tokens ?? meta?.cacheReadTokens ?? 0,
    ) || 0
  const uncachedInputTokens =
    Number(u?.uncachedInputTokens ?? meta?.uncachedInputTokens ?? Math.max(0, inputTokens - cacheReadTokens)) || 0
  let outputTokens =
    Number(
      u?.outputTokens ?? u?.completion_tokens ?? u?.output_tokens ?? meta?.outputTokens ?? meta?.completion_tokens ?? meta?.output_tokens ?? 0,
    ) || 0
  const rawTotal = Number(u?.totalTokens ?? u?.total_tokens ?? fallbackTotal ?? 0) || 0
  const hasExplicitBreakdown = Boolean(u) || inputTokens > 0 || outputTokens > 0 || cacheReadTokens > 0
  if (!hasExplicitBreakdown && rawTotal > 0) {
    outputTokens = rawTotal
  }
  const totalTokens = rawTotal > 0 ? rawTotal : inputTokens + outputTokens
  return { totalTokens, inputTokens, cacheReadTokens, uncachedInputTokens, outputTokens }
}

export function hhmm(): string {
  const d = new Date()
  return `${String(d.getHours()).padStart(2, "0")}:${String(d.getMinutes()).padStart(2, "0")}`
}

export function extractContextBlockFromEntry(e: TrajectoryEntry): ContextInjectionItem | null {
  if (e.kind !== "context") return null
  const source = String(e.source || e.label || "context").trim()
  const lower = source.toLowerCase()
  if (lower === "compact-checkpoint") return null
  const rawBody =
    (Array.isArray(e.blocks) && typeof e.blocks[0]?.text === "string" ? e.blocks[0].text : "") ||
    (typeof e.preview === "string" ? e.preview : "") ||
    (typeof e.summary === "string" ? e.summary : "")
  const body = rawBody.trim()
  return body ? { source, body, supersedes: lower.includes("time") || lower.includes("mode") || lower.includes("snapshot") } : null
}

export function extractCompactInfoFromRecord(
  obj: Record<string, unknown> | null | undefined, fallbackSummary = "", fallbackId = "",
): CompactCheckpointInfo {
  const rec = obj ?? {}
  return {
    compactionId: String(rec.compactionId || fallbackId || `compact-${Date.now()}`).trim(),
    beforeTokens: toNonNegNum(rec.beforeTokens ?? rec.estimatedTokensBefore) ?? 0,
    afterTokens: toNonNegNum(rec.afterTokens ?? rec.estimatedTokensAfter) ?? 0,
    beforeItemCount: toNonNegNum(rec.beforeItemCount ?? rec.itemsBefore),
    afterItemCount: toNonNegNum(rec.afterItemCount ?? rec.itemsAfter),
    strategy: trimmedString(rec.strategy) || undefined,
    fallbackSummary: optBool(rec.fallbackSummary) ?? optBool(rec.fallback),
    automatic: optBool(rec.automatic),
    forkedPrefix: optBool(rec.forkedPrefix),
    summary: trimmedString(rec.summary) || fallbackSummary.trim() || undefined,
  }
}

export function extractCompactInfoFromEntry(e: TrajectoryEntry): CompactCheckpointInfo {
  const meta = isRecord(e.sourceMeta) ? e.sourceMeta : isRecord(e.rawContent) ? e.rawContent : {}
  const fallbackSummary = joinBlocksByType(e.blocks, "TEXT", true) || (e.preview || e.summary || "").trim()
  return extractCompactInfoFromRecord(meta, fallbackSummary, e.compactionId || e.id)
}

export const buildCompactTurn = (info: CompactCheckpointInfo, timestamp?: string): ChatTurn => ({
  id: `compact-${info.compactionId}`, role: "compact", timestamp: timestamp || hhmm(), text: info.summary || "", compact: info,
})

export function appendCompactTurnIfMissing(prev: ChatTurn[], compactTurn: ChatTurn): ChatTurn[] {
  const cid = compactTurn.compact?.compactionId
  if (cid && prev.some((t) => t.role === "compact" && (t.compact?.compactionId === cid || t.id === compactTurn.id))) return prev
  const last = prev[prev.length - 1]
  if (
    last?.role === "compact" && last.compact && compactTurn.compact &&
    last.compact.beforeTokens === compactTurn.compact.beforeTokens &&
    last.compact.afterTokens === compactTurn.compact.afterTokens &&
    (last.compact.summary || "") === (compactTurn.compact.summary || "")
  ) return prev
  return [...prev, compactTurn]
}

function appendTimelineUnique(
  timeline: ChatTimelineItem[] | undefined,
  exists: (item: ChatTimelineItem) => boolean,
  create: (len: number) => ChatTimelineItem,
): ChatTimelineItem[] {
  const list = timeline ? [...timeline] : []
  if (!list.some(exists)) list.push(create(list.length))
  return list
}

export function appendTimelineDelta(
  timeline: ChatTimelineItem[] | undefined, kind: "thinking" | "text", delta: string, turnId: string,
): ChatTimelineItem[] {
  const list = timeline ? [...timeline] : []
  const last = list[list.length - 1]
  if (last?.kind === kind) list[list.length - 1] = { ...last, text: last.text + delta }
  else list.push({ id: `${turnId}-${kind}-${list.length}`, kind, text: delta })
  return list
}

export const appendTimelineContext = (timeline: ChatTimelineItem[] | undefined, ctx: ContextInjectionItem, turnId: string): ChatTimelineItem[] =>
  appendTimelineUnique(
    timeline,
    (it) => it.kind === "context" && it.context.source === ctx.source && it.context.body === ctx.body,
    (len) => ({ id: `${turnId}-ctx-${len}`, kind: "context", context: ctx }),
  )

export function upsertTimelineTool(timeline: ChatTimelineItem[] | undefined, tool: ChatToolCall): ChatTimelineItem[] {
  const list = timeline ? [...timeline] : []
  const idx = list.findIndex((it) => it.kind === "tool" && it.tool.id === tool.id)
  const item: ChatTimelineItem = { id: tool.id, kind: "tool", tool }
  if (idx >= 0) list[idx] = item
  else list.push(item)
  return list
}

export const appendTimelineMedia = (timeline: ChatTimelineItem[] | undefined, media: TurnMediaItem): ChatTimelineItem[] =>
  appendTimelineUnique(
    timeline,
    (it) => it.kind === "media" && (it.media.id === media.id || Boolean(media.path && it.media.path === media.path)),
    () => ({ id: `media-${media.id}`, kind: "media", media }),
  )

export function appendTimelineSteer(
  timeline: ChatTimelineItem[] | undefined, text: string, turnId: string, timestamp?: string,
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
  list.push({ id: `${turnId}-steer-${list.length}-${Date.now()}`, kind: "steer", text: clean, timestamp: timestamp || hhmm() })
  return list
}

export function findModelDescriptor(items: ModelDescriptor[], modelId?: string | null): ModelDescriptor | null {
  if (!modelId || items.length === 0) return null
  const lower = modelId.toLowerCase()
  return items.find((m) => m.id === modelId) ?? items.find((m) => m.id.toLowerCase() === lower) ?? null
}

export function formatModelWindowShort(tokens?: number): string {
  if (!tokens || tokens <= 0) return ""
  if (tokens >= 1_000_000) return `${(tokens / 1_000_000).toFixed(1).replace(/\.0$/, "")}M`
  return tokens >= 1_000 ? `${Math.round(tokens / 1_000)}K` : String(tokens)
}

export const stripMarkdownPreview = (raw: string): string =>
  raw
    .replace(/```[\s\S]*?```/g, " [代码] ")
    .replace(/`([^`]+)`/g, "$1")
    .replace(/!\[[^\]]*\]\([^)]*\)/g, " [图片] ")
    .replace(/\[([^\]]+)\]\([^)]*\)/g, "$1")
    .replace(/^#{1,6}\s+/gm, "")
    .replace(/[*_~>]+/g, "")
    .replace(/\s+/g, " ")
    .trim()

export const deriveTurnTextFromTimeline = (timeline: ChatTimelineItem[]): string =>
  timeline
    .filter((item): item is Extract<ChatTimelineItem, { kind: "text" }> => item.kind === "text" && item.text.length > 0)
    .map((item) => item.text)
    .join("\n\n")

function pushAssistantSection(assistant: ChatTurn, kind: "thinking" | "text", text: string): void {
  if (!text) return
  const tl = assistant.timeline || []
  assistant.timeline = [...tl, { id: `${assistant.id}-${kind}-${tl.length}`, kind, text }]
  if (kind === "thinking") assistant.thinking = assistant.thinking ? `${assistant.thinking}\n\n${text}` : text
  else assistant.text = assistant.text ? `${assistant.text}\n\n${text}` : text
}

function hasStructuredUsageRecord(meta: Record<string, unknown> | null): boolean {
  if (!meta) return false
  if (isRecord(meta.usage)) return true
  return (
    meta.inputTokens != null ||
    meta.outputTokens != null ||
    meta.prompt_tokens != null ||
    meta.completion_tokens != null ||
    meta.input_tokens != null ||
    meta.output_tokens != null
  )
}

function accumulateAssistantUsage(assistant: ChatTurn, e: TrajectoryEntry, usageState: { hasStructured: boolean }): void {
  const meta = isRecord(e.sourceMeta) ? e.sourceMeta : null
  const rawObj = isRecord(e.rawContent) ? e.rawContent : null
  const usageMeta = hasStructuredUsageRecord(meta) ? meta : hasStructuredUsageRecord(rawObj) ? rawObj : meta
  const hasStructured = hasStructuredUsageRecord(usageMeta)
  const usageScope = typeof meta?.usageScope === "string" ? meta.usageScope : ""
  const turnDur = Number(meta?.turnDurationMs ?? rawObj?.turnDurationMs ?? 0) || 0
  const dur = Number(meta?.durationMs ?? e.durationMs ?? 0) || 0
  let provider =
    (typeof meta?.provider === "string" && meta.provider.trim()) ||
    (typeof rawObj?.provider === "string" && rawObj.provider.trim()) ||
    undefined
  const rawModel =
    (typeof meta?.model === "string" && meta.model.trim()) ||
    (typeof rawObj?.model === "string" && rawObj.model.trim()) ||
    ""
  let model = rawModel && rawModel !== "unknown" ? rawModel : undefined
  if (!model && typeof e.source === "string" && e.source.startsWith("model:")) {
    const rest = e.source.slice(6).trim()
    if (rest && rest !== "history" && rest !== "thinking") {
      const slash = rest.indexOf("/")
      if (slash > 0) {
        provider ||= rest.slice(0, slash)
        model = rest.slice(slash + 1)
      } else model = rest
    }
  }
  const prev = assistant.turnUsage
  const add = (a?: number, b = 0) => (a ?? 0) + b || undefined

  if (hasStructured) {
    const c = parseUsageCounts(usageMeta)
    const total = c.totalTokens || c.inputTokens + c.outputTokens
    if (total <= 0 && c.inputTokens <= 0 && c.outputTokens <= 0 && dur <= 0 && turnDur <= 0) return
    const replacePrevious = !usageState.hasStructured || usageScope === "turn"
    const nextDuration = turnDur > 0 ? turnDur : replacePrevious && usageState.hasStructured ? Math.max(prev?.durationMs ?? 0, dur) : add(prev?.durationMs, dur)
    usageState.hasStructured = true
    assistant.turnUsage = replacePrevious
      ? {
          totalTokens: total || undefined,
          inputTokens: c.inputTokens || undefined,
          uncachedInputTokens: c.uncachedInputTokens || undefined,
          cacheReadTokens: c.cacheReadTokens || undefined,
          outputTokens: c.outputTokens || undefined,
          model: model || prev?.model,
          provider: provider || prev?.provider,
          durationMs: nextDuration || undefined,
        }
      : {
          totalTokens: add(prev?.totalTokens, total),
          inputTokens: add(prev?.inputTokens, c.inputTokens),
          uncachedInputTokens: add(prev?.uncachedInputTokens, c.uncachedInputTokens),
          cacheReadTokens: add(prev?.cacheReadTokens, c.cacheReadTokens),
          outputTokens: add(prev?.outputTokens, c.outputTokens),
          model: model || prev?.model,
          provider: provider || prev?.provider,
          durationMs: nextDuration || undefined,
        }
    return
  }

  if (usageState.hasStructured) {
    if (prev && ((provider && !prev.provider) || (model && !prev.model))) {
      assistant.turnUsage = { ...prev, provider: prev.provider || provider, model: prev.model || model }
    }
    return
  }

  const c = parseUsageCounts(meta, e.tokenCount)
  if (c.totalTokens <= 0 && c.inputTokens <= 0 && c.outputTokens <= 0 && dur <= 0) return
  assistant.turnUsage = {
    totalTokens: add(prev?.totalTokens, c.totalTokens || c.inputTokens + c.outputTokens),
    inputTokens: add(prev?.inputTokens, c.inputTokens),
    uncachedInputTokens: add(prev?.uncachedInputTokens, c.uncachedInputTokens),
    cacheReadTokens: add(prev?.cacheReadTokens, c.cacheReadTokens),
    outputTokens: add(prev?.outputTokens, c.outputTokens),
    model: model || prev?.model,
    provider: provider || prev?.provider,
    durationMs: add(prev?.durationMs, dur),
  }
}

function extractSteerTextFromContextEntry(e: TrajectoryEntry, ctx: ContextInjectionItem): string {
  const meta = isRecord(e.sourceMeta) ? e.sourceMeta : null
  if (typeof meta?.input === "string" && meta.input.trim()) return meta.input.trim()
  return ctx.body
    .replace(/^(?:Mid-turn steer note queued|Queued prompt steered immediately)\s*:\s*/i, "")
    .trim()
}

export function stripTrailingDuplicateSteer(turns: ChatTurn[], nextUserText: string): ChatTurn[] {
  const clean = nextUserText.trim()
  if (!clean || turns.length === 0) return turns
  const lastIdx = turns.length - 1
  const last = turns[lastIdx]
  if (last.role !== "assistant" || !last.timeline?.length) return turns
  const tail = last.timeline[last.timeline.length - 1]
  if (tail.kind !== "steer" || tail.text.trim() !== clean) return turns
  const next = [...turns]
  next[lastIdx] = { ...last, timeline: last.timeline.slice(0, -1) }
  return next
}

export function hydrateTurnsFromTrajectory(entries: TrajectoryEntry[]): ChatTurn[] {
  const turns: ChatTurn[] = []
  const state: { currentAssistant: ChatTurn | null; assistantUsageState: { hasStructured: boolean }; lastUser: ChatTurn | null; pendingContexts: ContextInjectionItem[] } = {
    currentAssistant: null, assistantUsageState: { hasStructured: false }, lastUser: null, pendingContexts: [],
  }

  const flushContexts = () => {
    if (state.pendingContexts.length === 0 || !state.lastUser) return
    state.lastUser.contexts = [...(state.lastUser.contexts || []), ...state.pendingContexts]
    state.pendingContexts = []
  }

  const ensureAssistant = (e: TrajectoryEntry, stamp: string): ChatTurn => {
    if (!state.currentAssistant) {
      const id = e.turnId ? `${e.turnId}-a` : `traj-${e.id}-a`
      const timeline: ChatTimelineItem[] = state.pendingContexts.map((context, i) => ({ id: `${id}-ctx-${i}`, kind: "context", context }))
      state.pendingContexts = []
      state.assistantUsageState = { hasStructured: false }
      state.currentAssistant = { id, role: "assistant", text: "", thinking: "", tools: [], timeline, streaming: false, timestamp: stamp }
      turns.push(state.currentAssistant)
    }
    return state.currentAssistant
  }

  for (const e of entries) {
    const stamp = e.timestampMs ? new Date(e.timestampMs).toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" }) : ""
    const fallbackPreview = (e.preview || e.summary || "").trim()
    const rawObj = isRecord(e.rawContent) ? e.rawContent : null
    const entryRec = e as unknown as Record<string, unknown>
    const directText = typeof entryRec.text === "string" ? entryRec.text : typeof entryRec.content === "string" ? entryRec.content : ""
    const kind = String(e.kind || "")

    if (kind === "user" || kind === "user_message") {
      flushContexts()
      const rawText = typeof e.rawContent === "string" ? e.rawContent : joinBlocksByType(e.blocks, "TEXT") || directText || fallbackPreview
      const { cleanText, attachments } = hydrateUserTurnInput(rawText, e.blocks)
      if (!cleanText && attachments.length === 0) continue
      if (state.currentAssistant?.timeline?.length) {
        const tail = state.currentAssistant.timeline[state.currentAssistant.timeline.length - 1]
        if (tail.kind === "steer" && tail.text.trim() === cleanText.trim()) {
          state.currentAssistant.timeline = state.currentAssistant.timeline.slice(0, -1)
        }
      }
      state.currentAssistant = null
      state.lastUser = {
        id: e.turnId ? `${e.turnId}-u` : `traj-${e.id}-u`,
        role: "user",
        text: cleanText,
        attachments: attachments.length > 0 ? attachments : undefined,
        contexts: [],
        timestamp: stamp,
      }
      turns.push(state.lastUser)
    } else if (kind === "context") {
      const ctx = extractContextBlockFromEntry(e)
      if (!ctx) continue
      if (ctx.source.trim().toLowerCase() === "user-steer") {
        const steerText = extractSteerTextFromContextEntry(e, ctx)
        if (steerText && state.currentAssistant) {
          state.currentAssistant.timeline = appendTimelineSteer(state.currentAssistant.timeline, steerText, state.currentAssistant.id, stamp)
        }
        continue
      }
      if (state.currentAssistant) {
        state.currentAssistant.timeline = appendTimelineContext(state.currentAssistant.timeline, ctx, state.currentAssistant.id)
      } else if (!state.pendingContexts.some((c) => c.source === ctx.source && c.body === ctx.body)) {
        state.pendingContexts.push(ctx)
      }
    } else if (e.kind === "compact") {
      const info = extractCompactInfoFromEntry(e)
      if (!turns.some((t) => t.role === "compact" && t.compact?.compactionId === info.compactionId)) turns.push(buildCompactTurn(info, stamp))
      state.currentAssistant = null
    } else if (e.kind === "thinking") {
      const assistant = ensureAssistant(e, stamp)
      const thinkingText = (joinBlocksByType(e.blocks, "REASONING", true) || (e.thinkingPreview || "").trim() || fallbackPreview).trim()
      pushAssistantSection(assistant, "thinking", thinkingText)
      assistant.streaming = e.status === "running"
    } else if (e.kind === "tool") {
      const assistant = ensureAssistant(e, stamp)
      const callId = e.callId || e.id
      const status = e.failed || e.status === "error" || e.status === "failed" ? "error" : e.status === "running" ? "running" : "success"
      const toolOut = typeof e.rawContent === "string" ? e.rawContent : typeof rawObj?.output === "string" ? rawObj.output : e.preview
      const toolItem: ChatToolCall = {
        id: callId,
        verb: e.verb || e.toolName || "tool",
        target: e.target || "",
        status,
        summary: e.summary || e.preview || "",
        durationMs: e.durationMs || 0,
        arguments: (typeof rawObj?.arguments === "string" && rawObj.arguments) || (typeof e.blocks?.[0]?.arguments === "string" ? e.blocks[0].arguments : undefined),
        rawOutput: toolOut,
        diff: e.diff,
      }
      assistant.tools = [...(assistant.tools || []), toolItem]
      assistant.timeline = upsertTimelineTool(assistant.timeline, toolItem)
      if ((e.toolName === "read_image" || e.verb === "Read image") && status === "success") {
        const parsed = typeof toolOut === "string" ? tryParseJsonObject(toolOut) : null
        const imgPath = (typeof parsed?.path === "string" && parsed.path) || e.target || ""
        if (imgPath) {
          const mediaItem: TurnMediaItem = {
            id: `traj-img-${callId}`,
            kind: "image",
            name: (typeof parsed?.name === "string" && parsed.name) || imgPath.split(/[/\\]/).pop() || imgPath,
            path: imgPath,
            sizeBytes: typeof parsed?.sizeBytes === "number" ? parsed.sizeBytes : undefined,
          }
          if (!(assistant.media || []).some((m) => m.path === imgPath)) assistant.media = [...(assistant.media || []), mediaItem]
          assistant.timeline = appendTimelineMedia(assistant.timeline, mediaItem)
        }
      }
    } else if (kind === "assistant" || kind === "assistant_message") {
      const assistant = ensureAssistant(e, stamp)
      const hasBlocks = Array.isArray(e.blocks) && e.blocks.length > 0
      const rawOutput = typeof e.rawContent === "string" ? e.rawContent : typeof rawObj?.output === "string" ? rawObj.output : ""
      const thinkingText =
        joinBlocksByType(e.blocks, "REASONING", true) || (typeof rawObj?.thinking === "string" ? rawObj.thinking.trim() : "") || (e.thinkingPreview || "").trim()
      let content = joinBlocksByType(e.blocks, "TEXT") || rawOutput || directText
      if (!content && !hasBlocks && fallbackPreview && fallbackPreview !== "(仅工具调用)" && fallbackPreview !== thinkingText) content = fallbackPreview
      pushAssistantSection(assistant, "thinking", thinkingText)
      if (content) pushAssistantSection(assistant, "text", stripRawA2uiTags(content))
      if (e.status === "error" || e.failed) assistant.error = e.summary || "执行失败"
      accumulateAssistantUsage(assistant, e, state.assistantUsageState)
      assistant.streaming = e.status === "running"
    } else if (e.kind === "a2ui" && !e.blocking && e.surfaceId) {
      const assistant = ensureAssistant(e, stamp)
      assistant.timeline = appendTimelineA2ui(assistant.timeline, e.surfaceId)
    }
  }
  flushContexts()
  return turns
}

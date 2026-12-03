import type { ChatTimelineItem, ChatToolCall } from "@/types"

export interface WebSearchResultItem {
  title: string
  url: string
  domain: string
  snippet?: string
  faviconUrl?: string
}

export interface ParsedWebToolPayload {
  kind: "search" | "fetch"
  query?: string
  engine?: string
  answer?: string
  count: number
  results: WebSearchResultItem[]
  fetchUrl?: string
  fetchTitle?: string
  fetchDomain?: string
  fetchFaviconUrl?: string
  fetchExcerpt?: string
  status?: number
}

export type ProcessTimelineItem = Extract<ChatTimelineItem, { kind: "thinking" | "tool" }>

export type TimelineSegment =
  | {
      kind: "thought-chain"
      id: string
      items: ProcessTimelineItem[]
      hasThinking: boolean
      searchCount: number
      toolCount: number
      totalDurationMs: number
      hasError: boolean
    }
  | {
      kind: "single"
      id: string
      item: ChatTimelineItem
    }

const WEB_SEARCH_VERBS = new Set([
  "websearch",
  "web_search",
  "search_web",
  "internet_search",
])

const WEB_FETCH_VERBS = new Set([
  "webfetch",
  "web_fetch",
  "fetch_url",
  "fetch_webpage",
])

export function isWebSearchVerb(verb?: string): boolean {
  const normalized = (verb || "").trim().toLowerCase()
  return WEB_SEARCH_VERBS.has(normalized)
}

export function isWebFetchVerb(verb?: string): boolean {
  const normalized = (verb || "").trim().toLowerCase()
  return WEB_FETCH_VERBS.has(normalized)
}

export function isWebToolVerb(verb?: string): boolean {
  return isWebSearchVerb(verb) || isWebFetchVerb(verb)
}

function tryParseJsonRecord(raw?: string): Record<string, unknown> | null {
  if (!raw) return null
  const trimmed = raw.trim()
  if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) return null
  try {
    const parsed: unknown = JSON.parse(trimmed)
    if (Array.isArray(parsed)) return { results: parsed }
    if (parsed && typeof parsed === "object") return parsed as Record<string, unknown>
    return null
  } catch {
    return null
  }
}

function isPublicWebHostname(hostname: string): boolean {
  const lower = hostname.toLowerCase()
  if (!lower || lower === "localhost" || lower.endsWith(".local")) return false
  if (/^\d{1,3}(\.\d{1,3}){3}$/.test(lower) || lower.includes(":")) return false
  return lower.includes(".")
}

export function extractWebDomain(rawUrl?: string): string {
  if (!rawUrl) return "web"
  try {
    const host = new URL(rawUrl).hostname.replace(/^www\./i, "")
    return host || "web"
  } catch {
    return "web"
  }
}

export function buildFaviconUrl(rawUrl?: string, explicitFavicon?: unknown): string | undefined {
  if (typeof explicitFavicon === "string" && /^https?:\/\//i.test(explicitFavicon.trim())) {
    return explicitFavicon.trim()
  }
  if (!rawUrl || !/^https?:\/\//i.test(rawUrl)) return undefined
  try {
    const parsed = new URL(rawUrl)
    if (!isPublicWebHostname(parsed.hostname)) return undefined
    return `${parsed.protocol}//${parsed.hostname}/favicon.ico`
  } catch {
    return undefined
  }
}

function cleanText(raw: unknown, maxLen = 220): string | undefined {
  if (typeof raw !== "string") return undefined
  const flat = raw.replace(/\s+/g, " ").trim()
  if (!flat) return undefined
  return flat.length <= maxLen ? flat : `${flat.slice(0, maxLen - 1)}…`
}

export function parseWebToolPayload(tool: ChatToolCall): ParsedWebToolPayload {
  const isFetch = isWebFetchVerb(tool.verb)
  const parsedArgs = tryParseJsonRecord(tool.arguments)
  const parsedOut = tryParseJsonRecord(tool.rawOutput)

  const query =
    (typeof parsedOut?.query === "string" && parsedOut.query.trim()) ||
    (typeof parsedArgs?.query === "string" && parsedArgs.query.trim()) ||
    (typeof parsedArgs?.q === "string" && parsedArgs.q.trim()) ||
    (!isFetch && tool.target && !/^https?:\/\//i.test(tool.target) ? tool.target.trim() : undefined)

  const engine =
    (typeof parsedOut?.engine === "string" && parsedOut.engine.trim()) ||
    (typeof parsedOut?.provider === "string" && parsedOut.provider.trim()) ||
    undefined

  const status = typeof parsedOut?.status === "number" ? parsedOut.status : undefined
  const answer = cleanText(parsedOut?.answer, 320)

  if (isFetch) {
    const rawUrl =
      (typeof parsedOut?.url === "string" && parsedOut.url.trim()) ||
      (typeof parsedArgs?.url === "string" && parsedArgs.url.trim()) ||
      (tool.target && /^https?:\/\//i.test(tool.target.trim()) ? tool.target.trim() : undefined)
    const domain = extractWebDomain(rawUrl)
    const title =
      (typeof parsedOut?.title === "string" && parsedOut.title.trim()) ||
      domain
    const excerpt = cleanText(
      parsedOut?.excerpt ?? parsedOut?.content ?? parsedOut?.text ?? parsedOut?.summary ?? tool.summary,
      360,
    )
    const results: WebSearchResultItem[] = rawUrl
      ? [
          {
            title,
            url: rawUrl,
            domain,
            snippet: excerpt,
            faviconUrl: buildFaviconUrl(rawUrl, parsedOut?.favicon ?? parsedOut?.icon),
          },
        ]
      : []
    return {
      kind: "fetch",
      engine,
      status,
      count: results.length,
      results,
      fetchUrl: rawUrl,
      fetchTitle: title,
      fetchDomain: domain,
      fetchFaviconUrl: buildFaviconUrl(rawUrl, parsedOut?.favicon ?? parsedOut?.icon),
      fetchExcerpt: excerpt,
    }
  }

  const results: WebSearchResultItem[] = []
  const seen = new Set<string>()
  if (parsedOut) {
    const candidates = [
      parsedOut.results,
      parsedOut.items,
      parsedOut.citations,
      parsedOut.sources,
      parsedOut.matches,
    ]
    for (const candidate of candidates) {
      if (!Array.isArray(candidate)) continue
      for (const entry of candidate) {
        if (!entry || typeof entry !== "object") continue
        const rec = entry as Record<string, unknown>
        const url =
          (typeof rec.url === "string" && rec.url.trim()) ||
          (typeof rec.link === "string" && rec.link.trim()) ||
          (typeof rec.href === "string" && rec.href.trim()) ||
          ""
        if (!url || !/^https?:\/\//i.test(url)) continue
        const key = url.toLowerCase().replace(/\/+$/, "")
        if (seen.has(key)) continue
        seen.add(key)
        const domain = extractWebDomain(url)
        const title =
          (typeof rec.title === "string" && rec.title.trim()) ||
          (typeof rec.name === "string" && rec.name.trim()) ||
          domain
        results.push({
          title,
          url,
          domain,
          snippet: cleanText(rec.snippet ?? rec.content ?? rec.description ?? rec.excerpt ?? rec.summary),
          faviconUrl: buildFaviconUrl(url, rec.favicon ?? rec.icon),
        })
      }
    }
  }

  const declaredCount =
    typeof parsedOut?.count === "number" && parsedOut.count >= results.length
      ? parsedOut.count
      : results.length

  return {
    kind: "search",
    query,
    engine,
    answer,
    status,
    count: declaredCount,
    results,
  }
}

/**
 * Groups contiguous process blocks (`thinking` and `tool`) into a collapsible `thought-chain`
 * segment when there is at least one thinking block or 2+ consecutive tool calls, while leaving
 * isolated single tool calls unnested so single-action turns stay crisp without double headers.
 */
export function groupTimelineSegments(items: ChatTimelineItem[]): TimelineSegment[] {
  const segments: TimelineSegment[] = []
  let buffer: ProcessTimelineItem[] = []

  const flushBuffer = () => {
    if (buffer.length === 0) return
    const hasThinking = buffer.some((item) => item.kind === "thinking" && item.text.trim().length > 0)
    if (buffer.length === 1 && !hasThinking) {
      const only = buffer[0]
      segments.push({ kind: "single", id: only.id, item: only })
      buffer = []
      return
    }
    let searchCount = 0
    let toolCount = 0
    let totalDurationMs = 0
    let hasError = false
    for (const step of buffer) {
      if (step.kind === "tool") {
        toolCount += 1
        if (isWebToolVerb(step.tool.verb)) searchCount += 1
        if (step.tool.durationMs > 0) totalDurationMs += step.tool.durationMs
        if (step.tool.status === "error") hasError = true
      }
    }
    segments.push({
      kind: "thought-chain",
      id: `chain-${buffer[0].id}`,
      items: buffer,
      hasThinking,
      searchCount,
      toolCount,
      totalDurationMs,
      hasError,
    })
    buffer = []
  }

  for (const item of items) {
    if (item.kind === "thinking") {
      if (item.text.trim().length > 0) {
        buffer.push(item)
      }
      continue
    }
    if (item.kind === "tool") {
      buffer.push(item)
      continue
    }
    flushBuffer()
    segments.push({ kind: "single", id: item.id, item })
  }

  flushBuffer()
  return segments
}

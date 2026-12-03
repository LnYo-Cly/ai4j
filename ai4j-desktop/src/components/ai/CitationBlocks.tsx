import {
  BookOpen,
  ChevronDown,
  ChevronLeft,
  ChevronRight,
  ChevronUp,
  ExternalLink,
  FileText,
  Globe,
} from "lucide-react"
import { useEffect, useRef, useState } from "react"
import { openExternalUrl } from "@/lib/externalLinks"
import { cn } from "@/lib/utils"
import type { ChatToolCall, ChatTurn } from "@/types"

export interface CitationSource {
  id: string
  index: number
  title: string
  url?: string
  path?: string
  domain: string
  snippet?: string
  kind: "web" | "rag" | "file"
}

export function extractDomain(rawUrl?: string, fallbackPath?: string): string {
  if (rawUrl) {
    try {
      const host = new URL(rawUrl).hostname.replace(/^www\./i, "")
      if (host) return host
    } catch {
      // ignore invalid URL
    }
  }
  if (fallbackPath) {
    const base = fallbackPath.split(/[/\\]/).pop()
    if (base) return base
  }
  return "source"
}

function cleanSnippet(raw: unknown, maxLen = 220): string | undefined {
  if (typeof raw !== "string") return undefined
  const flat = raw.replace(/\s+/g, " ").trim()
  if (!flat) return undefined
  return flat.length <= maxLen ? flat : `${flat.slice(0, maxLen - 1)}…`
}

function tryParseJson(raw?: string): Record<string, unknown> | null {
  if (!raw) return null
  const trimmed = raw.trim()
  if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) return null
  try {
    const parsed: unknown = JSON.parse(trimmed)
    if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) {
      return parsed as Record<string, unknown>
    }
    if (Array.isArray(parsed)) {
      return { results: parsed }
    }
    return null
  } catch {
    return null
  }
}

function collectSourcesFromTool(
  tool: ChatToolCall,
  addSource: (item: Omit<CitationSource, "id" | "index">) => void,
) {
  const verb = (tool.verb || "").toLowerCase()
  const parsedOut = tryParseJson(tool.rawOutput)
  const parsedArgs = tryParseJson(tool.arguments)

  // 1. web_search / rag_search / mcp search result arrays
  if (parsedOut) {
    const listCandidates = [
      parsedOut.results,
      parsedOut.citations,
      parsedOut.sources,
      parsedOut.documents,
      parsedOut.chunks,
      parsedOut.items,
      parsedOut.matches,
    ]
    for (const candidate of listCandidates) {
      if (!Array.isArray(candidate)) continue
      for (const entry of candidate) {
        if (!entry || typeof entry !== "object") continue
        const rec = entry as Record<string, unknown>
        const url =
          (typeof rec.url === "string" && rec.url.trim()) ||
          (typeof rec.href === "string" && rec.href.trim()) ||
          (typeof rec.link === "string" && rec.link.trim()) ||
          undefined
        const path =
          (typeof rec.path === "string" && rec.path.trim()) ||
          (typeof rec.filePath === "string" && rec.filePath.trim()) ||
          (typeof rec.sourcePath === "string" && rec.sourcePath.trim()) ||
          undefined
        if (!url && !path && typeof rec.sourceId !== "string" && typeof rec.documentId !== "string") {
          continue
        }
        const title =
          (typeof rec.title === "string" && rec.title.trim()) ||
          (typeof rec.name === "string" && rec.name.trim()) ||
          (typeof rec.sourceId === "string" && rec.sourceId.trim()) ||
          (typeof rec.documentId === "string" && rec.documentId.trim()) ||
          extractDomain(url, path)
        const snippet = cleanSnippet(
          rec.snippet ?? rec.content ?? rec.excerpt ?? rec.text ?? rec.description ?? rec.summary,
        )
        const isWeb = Boolean(url && /^https?:\/\//i.test(url))
        addSource({
          title,
          url: isWeb ? url : undefined,
          path: !isWeb ? path || (typeof rec.sourceId === "string" ? rec.sourceId : undefined) : undefined,
          domain: extractDomain(isWeb ? url : undefined, path || title),
          snippet,
          kind: isWeb ? "web" : verb.includes("rag") ? "rag" : "file",
        })
      }
    }

    // 2. Single-page web_fetch result object
    const fetchedUrl =
      (typeof parsedOut.url === "string" && parsedOut.url.trim()) ||
      (typeof parsedArgs?.url === "string" && parsedArgs.url.trim()) ||
      (verb.includes("webfetch") || verb.includes("web_fetch") ? tool.target?.trim() : "")
    if (fetchedUrl && /^https?:\/\//i.test(fetchedUrl)) {
      const title =
        (typeof parsedOut.title === "string" && parsedOut.title.trim()) ||
        extractDomain(fetchedUrl)
      const snippet = cleanSnippet(parsedOut.excerpt ?? parsedOut.content ?? parsedOut.text ?? parsedOut.summary)
      addSource({
        title,
        url: fetchedUrl,
        domain: extractDomain(fetchedUrl),
        snippet,
        kind: "web",
      })
    }
  } else if (
    (verb.includes("webfetch") || verb.includes("web_fetch")) &&
    tool.target &&
    /^https?:\/\//i.test(tool.target.trim())
  ) {
    const url = tool.target.trim()
    addSource({
      title: extractDomain(url),
      url,
      domain: extractDomain(url),
      snippet: cleanSnippet(tool.rawOutput ?? tool.summary),
      kind: "web",
    })
  }
}

/**
 * Extracts deduplicated CitationSources for an assistant turn from:
 * 1) web_search / web_fetch / RAG tool results in chronological order
 * 2) Markdown links (`[title](https://...)`) & reference definitions (`[1]: https://...`) in turn text
 */
export function extractTurnSources(turn: ChatTurn): CitationSource[] {
  if (turn.role !== "assistant") return []
  const sources: CitationSource[] = []
  const seenKeys = new Set<string>()

  const addSource = (item: Omit<CitationSource, "id" | "index">) => {
    const key = (item.url || item.path || `${item.domain}:${item.title}`).toLowerCase().replace(/\/+$/, "")
    if (!key || seenKeys.has(key)) return
    seenKeys.add(key)
    const index = sources.length + 1
    sources.push({
      ...item,
      id: `${turn.id}-src-${index}`,
      index,
    })
  }

  // Collect from timeline tools first (preserves execution order), then fallback to turn.tools
  const toolMap = new Map<string, ChatToolCall>()
  if (turn.timeline && turn.timeline.length > 0) {
    for (const item of turn.timeline) {
      if (item.kind === "tool") {
        toolMap.set(item.tool.id, item.tool)
      }
    }
  }
  for (const t of turn.tools || []) {
    if (!toolMap.has(t.id)) {
      toolMap.set(t.id, t)
    }
  }
  for (const tool of toolMap.values()) {
    collectSourcesFromTool(tool, addSource)
  }

  // Collect Markdown links & reference definitions from assistant prose (outside fenced code blocks)
  const fullText =
    turn.timeline && turn.timeline.length > 0
      ? turn.timeline
          .filter((i): i is Extract<typeof i, { kind: "text" }> => i.kind === "text")
          .map((i) => i.text)
          .join("\n\n")
      : turn.text || ""

  if (fullText) {
    const withoutCode = fullText.replace(/```[\s\S]*?```/g, "")
    // Reference definitions: [1]: https://... "optional title"
    const refRegex = /^\s*\[([^\]]+)\]:\s*(https?:\/\/[^\s<>)]+)(?:\s+["'(]([^"')]+)["')])?/gm
    let m: RegExpExecArray | null
    while ((m = refRegex.exec(withoutCode)) !== null) {
      const url = m[2].trim()
      const title = (m[3] || "").trim() || extractDomain(url)
      addSource({
        title,
        url,
        domain: extractDomain(url),
        kind: "web",
      })
    }
    // Inline Markdown links: [Title](https://...)
    const linkRegex = /(?<!!)\[([^\]\n]{1,140})\]\((https?:\/\/[^\s)]+)\)/g
    while ((m = linkRegex.exec(withoutCode)) !== null) {
      const rawTitle = m[1].trim()
      const url = m[2].trim()
      const title = /^\d+$/.test(rawTitle) ? extractDomain(url) : rawTitle
      addSource({
        title,
        url,
        domain: extractDomain(url),
        kind: "web",
      })
    }
  }

  return sources
}

export function InlineCitationPill({
  sources,
  label,
  onOpenFile,
}: {
  sources: CitationSource[]
  label?: string
  onOpenFile?: (path: string) => void
}) {
  const [open, setOpen] = useState(false)
  const [activeIdx, setActiveIdx] = useState(0)
  const closeTimerRef = useRef<number | null>(null)

  useEffect(() => {
    return () => {
      if (closeTimerRef.current !== null) {
        window.clearTimeout(closeTimerRef.current)
      }
    }
  }, [])

  if (sources.length === 0) return null

  const safeIdx = Math.min(activeIdx, sources.length - 1)
  const active = sources[safeIdx]
  const displayLabel =
    label ||
    (sources.length === 1
      ? active.domain
      : `${sources[0].domain} +${sources.length - 1}`)

  const scheduleClose = () => {
    if (closeTimerRef.current !== null) window.clearTimeout(closeTimerRef.current)
    closeTimerRef.current = window.setTimeout(() => setOpen(false), 140)
  }

  const cancelClose = () => {
    if (closeTimerRef.current !== null) {
      window.clearTimeout(closeTimerRef.current)
      closeTimerRef.current = null
    }
  }

  const handleOpenActive = () => {
    if (active.url) {
      void openExternalUrl(active.url)
    } else if (active.path && onOpenFile) {
      onOpenFile(active.path)
    }
  }

  return (
    <span
      className="relative mx-0.5 inline-flex align-baseline"
      onMouseEnter={() => {
        cancelClose()
        setOpen(true)
      }}
      onMouseLeave={scheduleClose}
    >
      <button
        type="button"
        onClick={(e) => {
          e.preventDefault()
          e.stopPropagation()
          if (sources.length === 1 && (active.url || active.path)) {
            handleOpenActive()
          } else {
            setOpen((v) => !v)
          }
        }}
        className="inline-flex items-center gap-1 rounded-full bg-zinc-100/95 px-1.5 py-[1px] align-middle font-mono text-[10.5px] font-medium leading-[1.35] text-zinc-600 transition-colors hover:bg-blue-50 hover:text-blue-700 dark:bg-zinc-800/90 dark:text-zinc-300 dark:hover:bg-blue-500/16 dark:hover:text-blue-300 cursor-pointer"
        title={active.title}
      >
        <span>{displayLabel}</span>
      </button>

      {open && (
        <span
          role="dialog"
          onMouseEnter={cancelClose}
          onMouseLeave={scheduleClose}
          className="absolute bottom-full left-1/2 z-50 mb-1.5 block w-[308px] max-w-[calc(100vw-32px)] -translate-x-1/2 rounded-xl border border-zinc-200/90 bg-white/98 p-3 text-left shadow-xl backdrop-blur-xs dark:border-zinc-800 dark:bg-[#161619]/98"
        >
          {/* Card Header with multi-source carousel controls */}
          <span className="mb-1.5 flex items-center justify-between gap-2 text-[11px] text-zinc-400">
            <span className="flex min-w-0 items-center gap-1.5">
              <span className="inline-flex h-4 min-w-4 shrink-0 items-center justify-center rounded bg-zinc-100 px-1 font-mono text-[10px] font-semibold text-zinc-600 dark:bg-zinc-800 dark:text-zinc-300">
                {active.index}
              </span>
              {active.kind === "web" ? (
                <Globe className="h-3 w-3 shrink-0 text-blue-500" />
              ) : (
                <FileText className="h-3 w-3 shrink-0 text-emerald-500" />
              )}
              <span className="truncate font-mono text-[11px] text-zinc-500 dark:text-zinc-400">
                {active.domain}
              </span>
            </span>

            {sources.length > 1 && (
              <span className="flex shrink-0 items-center gap-1">
                <button
                  type="button"
                  onClick={(e) => {
                    e.stopPropagation()
                    setActiveIdx((i) => (i - 1 + sources.length) % sources.length)
                  }}
                  aria-label="上一条来源"
                  className="rounded p-0.5 text-zinc-400 hover:bg-zinc-100 hover:text-zinc-700 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
                >
                  <ChevronLeft className="h-3 w-3" />
                </button>
                <span className="font-mono text-[10.5px] text-zinc-500 dark:text-zinc-400">
                  {safeIdx + 1}/{sources.length}
                </span>
                <button
                  type="button"
                  onClick={(e) => {
                    e.stopPropagation()
                    setActiveIdx((i) => (i + 1) % sources.length)
                  }}
                  aria-label="下一条来源"
                  className="rounded p-0.5 text-zinc-400 hover:bg-zinc-100 hover:text-zinc-700 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
                >
                  <ChevronRight className="h-3 w-3" />
                </button>
              </span>
            )}
          </span>

          {/* Title + Link */}
          <button
            type="button"
            onClick={(e) => {
              e.stopPropagation()
              handleOpenActive()
            }}
            className="group/link flex w-full items-start justify-between gap-2 text-left cursor-pointer"
          >
            <span className="line-clamp-2 text-[12.5px] font-semibold leading-snug text-zinc-900 group-hover/link:text-blue-600 dark:text-zinc-100 dark:group-hover/link:text-blue-400">
              {active.title}
            </span>
            <ExternalLink className="mt-0.5 h-3.5 w-3.5 shrink-0 text-zinc-400 group-hover/link:text-blue-500" />
          </button>

          {active.snippet && (
            <span className="mt-1.5 line-clamp-3 block text-[11.5px] leading-relaxed text-zinc-500 dark:text-zinc-400">
              {active.snippet}
            </span>
          )}

          {(active.url || active.path) && (
            <span className="mt-1.5 block truncate font-mono text-[10px] text-zinc-400">
              {active.url || active.path}
            </span>
          )}
        </span>
      )}
    </span>
  )
}

export function SourcesBlock({
  sources,
  onOpenFile,
}: {
  sources: CitationSource[]
  onOpenFile?: (path: string) => void
}) {
  const [open, setOpen] = useState(false)
  if (sources.length === 0) return null

  const uniqueDomains = Array.from(new Set(sources.map((s) => s.domain))).slice(0, 3)

  return (
    <div className="pt-1.5">
      <button
        type="button"
        onClick={() => setOpen((v) => !v)}
        className="inline-flex items-center gap-2 rounded-full border border-zinc-200/85 bg-zinc-50/80 px-2.5 py-1 text-[11.5px] text-zinc-600 transition-colors hover:border-zinc-300 hover:bg-zinc-100/80 hover:text-zinc-900 dark:hover:text-zinc-100 dark:border-zinc-800 dark:bg-zinc-900/70 dark:text-zinc-300 dark:hover:border-zinc-700 dark:hover:bg-zinc-800 cursor-pointer"
      >
        <BookOpen className="h-3.5 w-3.5 shrink-0 text-blue-500 dark:text-blue-400" />
        <span className="font-medium">参考来源</span>
        <span className="font-mono text-[11px] text-zinc-400">{sources.length}</span>
        {uniqueDomains.length > 0 && (
          <span className="hidden sm:inline-flex items-center gap-1 border-l border-zinc-200/80 pl-2 text-[10.5px] text-zinc-400 dark:border-zinc-700/80">
            {uniqueDomains.map((d) => (
              <span
                key={d}
                className="max-w-[96px] truncate rounded bg-white px-1.5 py-[1px] font-mono text-[10px] text-zinc-500 ring-1 ring-zinc-200/70 dark:bg-zinc-800 dark:text-zinc-400 dark:ring-zinc-700/70"
              >
                {d}
              </span>
            ))}
          </span>
        )}
        {open ? (
          <ChevronUp className="h-3.5 w-3.5 text-zinc-400" />
        ) : (
          <ChevronDown className="h-3.5 w-3.5 text-zinc-400" />
        )}
      </button>

      {open && (
        <div className="mt-2 grid grid-cols-1 gap-1.5 sm:grid-cols-2">
          {sources.map((src) => {
            const isWeb = Boolean(src.url)
            return (
              <button
                key={src.id}
                type="button"
                onClick={() => {
                  if (src.url) {
                    void openExternalUrl(src.url)
                  } else if (src.path && onOpenFile) {
                    onOpenFile(src.path)
                  }
                }}
                className="group flex flex-col gap-1 rounded-xl border border-zinc-200/80 bg-[#FAFAFB] p-2.5 text-left transition-colors hover:border-blue-300/80 hover:bg-blue-50/35 dark:border-zinc-800 dark:bg-zinc-900/60 dark:hover:border-blue-800/70 dark:hover:bg-blue-500/12 cursor-pointer"
              >
                <div className="flex items-center justify-between gap-2">
                  <div className="flex min-w-0 items-center gap-1.5">
                    <span className="inline-flex h-4 min-w-4 shrink-0 items-center justify-center rounded bg-zinc-200/75 px-1 font-mono text-[10px] font-semibold text-zinc-700 dark:bg-zinc-800 dark:text-zinc-300">
                      {src.index}
                    </span>
                    {isWeb ? (
                      <Globe className="h-3 w-3 shrink-0 text-blue-500" />
                    ) : (
                      <FileText className="h-3 w-3 shrink-0 text-emerald-500" />
                    )}
                    <span className="truncate font-mono text-[10.5px] text-zinc-400">
                      {src.domain}
                    </span>
                  </div>
                  <ExternalLink className="h-3 w-3 shrink-0 text-zinc-400 opacity-0 transition-opacity group-hover:opacity-100" />
                </div>
                <div className="line-clamp-1 text-[12px] font-medium text-zinc-800 group-hover:text-blue-600 dark:text-zinc-200 dark:group-hover:text-blue-400">
                  {src.title}
                </div>
                {src.snippet && (
                  <div className="line-clamp-2 text-[11px] leading-relaxed text-zinc-500 dark:text-zinc-400">
                    {src.snippet}
                  </div>
                )}
              </button>
            )
          })}
        </div>
      )}
    </div>
  )
}

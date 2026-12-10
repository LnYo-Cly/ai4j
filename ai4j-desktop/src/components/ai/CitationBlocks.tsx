import { BookOpen, ChevronDown, ChevronLeft, ChevronRight, ChevronUp, ExternalLink, FileText, Globe } from "lucide-react"
import { useState } from "react"
import { useTranslation } from "react-i18next"
import { useHoverPopover } from "@/components/ai/markdown/markdownUiPrimitives"
import { Popover, PopoverContent, PopoverTrigger } from "@/components/ui/popover"
import { openExternalUrl } from "@/lib/externalLinks"
import type { ChatToolCall, ChatTurn } from "@/types"

export interface CitationSource {
  id: string; index: number; title: string; url?: string; path?: string; domain: string; snippet?: string; kind: "web" | "rag" | "file"
}

const LIST_KEYS = ["results", "citations", "sources", "documents", "chunks", "items", "matches"] as const
const NAV_BTN = "rounded p-0.5 text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"

export function extractDomain(rawUrl?: string, fallbackPath?: string): string {
  if (rawUrl) {
    try {
      const host = new URL(rawUrl).hostname.replace(/^www\./i, "")
      if (host) return host
    } catch {
      // ignore invalid URL
    }
  }
  return fallbackPath?.split(/[/\\]/).pop() || "source"
}

function pickStr(rec: Record<string, unknown> | null | undefined, ...keys: string[]): string | undefined {
  for (const k of keys) {
    const v = rec?.[k]
    if (typeof v === "string" && v.trim()) return v.trim()
  }
  return undefined
}

function cleanSnippet(raw: unknown, maxLen = 220): string | undefined {
  if (typeof raw !== "string") return undefined
  const flat = raw.replace(/\s+/g, " ").trim()
  return !flat ? undefined : flat.length <= maxLen ? flat : `${flat.slice(0, maxLen - 1)}…`
}

function tryParseJson(raw?: string): Record<string, unknown> | null {
  const trimmed = raw?.trim() || ""
  if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) return null
  try {
    const parsed: unknown = JSON.parse(trimmed)
    return Array.isArray(parsed) ? { results: parsed } : parsed && typeof parsed === "object" ? (parsed as Record<string, unknown>) : null
  } catch {
    return null
  }
}

function collectSourcesFromTool(tool: ChatToolCall, addSource: (item: Omit<CitationSource, "id" | "index">) => void) {
  const verb = (tool.verb || "").toLowerCase()
  const isFetch = verb.includes("webfetch") || verb.includes("web_fetch")
  const parsedOut = tryParseJson(tool.rawOutput)
  const parsedArgs = tryParseJson(tool.arguments)
  const addWeb = (url: string, title?: string, snippet?: string) =>
    addSource({ title: title || extractDomain(url), url, domain: extractDomain(url), snippet, kind: "web" })

  if (parsedOut) {
    for (const key of LIST_KEYS) {
      const candidate = parsedOut[key]
      if (!Array.isArray(candidate)) continue
      for (const entry of candidate) {
        if (!entry || typeof entry !== "object") continue
        const rec = entry as Record<string, unknown>
        const url = pickStr(rec, "url", "href", "link")
        const path = pickStr(rec, "path", "filePath", "sourcePath")
        if (!url && !path && typeof rec.sourceId !== "string" && typeof rec.documentId !== "string") continue
        const title = pickStr(rec, "title", "name", "sourceId", "documentId") || extractDomain(url, path)
        const snippet = cleanSnippet(rec.snippet ?? rec.content ?? rec.excerpt ?? rec.text ?? rec.description ?? rec.summary)
        const isWeb = Boolean(url && /^https?:\/\//i.test(url))
        addSource({
          title, url: isWeb ? url : undefined,
          path: !isWeb ? path || (typeof rec.sourceId === "string" ? rec.sourceId : undefined) : undefined,
          domain: extractDomain(isWeb ? url : undefined, path || title), snippet,
          kind: isWeb ? "web" : verb.includes("rag") ? "rag" : "file",
        })
      }
    }
    const fetchedUrl = pickStr(parsedOut, "url") || pickStr(parsedArgs, "url") || (isFetch ? tool.target?.trim() : "")
    if (fetchedUrl && /^https?:\/\//i.test(fetchedUrl)) {
      addWeb(fetchedUrl, pickStr(parsedOut, "title"), cleanSnippet(parsedOut.excerpt ?? parsedOut.content ?? parsedOut.text ?? parsedOut.summary))
    }
  } else if (isFetch && tool.target && /^https?:\/\//i.test(tool.target.trim())) {
    addWeb(tool.target.trim(), undefined, cleanSnippet(tool.rawOutput ?? tool.summary))
  }
}

export function extractTurnSources(turn: ChatTurn): CitationSource[] {
  if (turn.role !== "assistant") return []
  const sources: CitationSource[] = []
  const seenKeys = new Set<string>()
  const addSource = (item: Omit<CitationSource, "id" | "index">) => {
    const key = (item.url || item.path || `${item.domain}:${item.title}`).toLowerCase().replace(/\/+$/, "")
    if (!key || seenKeys.has(key)) return
    seenKeys.add(key)
    sources.push({ ...item, id: `${turn.id}-src-${sources.length + 1}`, index: sources.length + 1 })
  }
  const toolMap = new Map<string, ChatToolCall>()
  for (const item of turn.timeline || []) if (item.kind === "tool") toolMap.set(item.tool.id, item.tool)
  for (const t of turn.tools || []) if (!toolMap.has(t.id)) toolMap.set(t.id, t)
  for (const tool of toolMap.values()) collectSourcesFromTool(tool, addSource)

  const fullText = turn.timeline?.length
    ? turn.timeline.filter((i): i is Extract<typeof i, { kind: "text" }> => i.kind === "text").map((i) => i.text).join("\n\n")
    : turn.text || ""
  if (fullText) {
    const withoutCode = fullText.replace(/```[\s\S]*?```/g, "")
    for (const m of withoutCode.matchAll(/^\s*\[([^\]]+)\]:\s*(https?:\/\/[^\s<>)]+)(?:\s+["'(]([^"')]+)["')])?/gm)) {
      const url = m[2].trim()
      addSource({ title: (m[3] || "").trim() || extractDomain(url), url, domain: extractDomain(url), kind: "web" })
    }
    for (const m of withoutCode.matchAll(/(?<!!)\[([^\]\n]{1,140})\]\((https?:\/\/[^\s)]+)\)/g)) {
      const rawTitle = m[1].trim()
      const url = m[2].trim()
      addSource({ title: /^\d+$/.test(rawTitle) ? extractDomain(url) : rawTitle, url, domain: extractDomain(url), kind: "web" })
    }
  }
  return sources
}

function openSourceTarget(src: CitationSource, onOpenFile?: (path: string) => void) {
  if (src.url) void openExternalUrl(src.url)
  else if (src.path && onOpenFile) onOpenFile(src.path)
}

function SourceIdentity({ src, isWeb, domainClass }: { src: CitationSource; isWeb: boolean; domainClass: string }) {
  return (
    <div className="flex min-w-0 items-center gap-1.5">
      <span className="inline-flex h-4 min-w-4 shrink-0 items-center justify-center rounded bg-[var(--ai4j-surface-2)] px-1 font-mono text-[10px] font-semibold text-[var(--ai4j-text-secondary)]">{src.index}</span>
      {isWeb ? <Globe className="h-3 w-3 shrink-0 text-[var(--ai4j-accent)]" /> : <FileText className="h-3 w-3 shrink-0 text-emerald-500" />}
      <span className={domainClass}>{src.domain}</span>
    </div>
  )
}

export function InlineCitationPill({ sources, label, onOpenFile }: { sources: CitationSource[]; label?: string; onOpenFile?: (path: string) => void }) {
  const { t } = useTranslation()
  const { open, setOpen, cancelTimers, scheduleOpen, scheduleClose } = useHoverPopover(140)
  const [activeIdx, setActiveIdx] = useState(0)
  if (sources.length === 0) return null
  const safeIdx = Math.min(activeIdx, sources.length - 1)
  const active = sources[safeIdx]
  const displayLabel = label || (sources.length === 1 ? active.domain : `${sources[0].domain} +${sources.length - 1}`)
  const step = (e: React.MouseEvent, delta: number) => {
    e.stopPropagation()
    setActiveIdx((i) => (i + delta + sources.length) % sources.length)
  }

  return (
    <Popover open={open} onOpenChange={setOpen}>
      <span className="mx-0.5 inline-flex align-baseline" onMouseEnter={() => scheduleOpen()} onMouseLeave={scheduleClose}>
        <PopoverTrigger asChild>
          <button
            type="button" title={active.title}
            onClick={(e) => {
              e.preventDefault()
              e.stopPropagation()
              if (sources.length === 1 && (active.url || active.path)) openSourceTarget(active, onOpenFile)
              else setOpen((v) => !v)
            }}
            className="inline-flex items-center gap-1 rounded-full border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-2)] px-1.5 py-[1px] align-middle font-mono text-[10.5px] font-medium leading-[1.35] text-[var(--ai4j-text-secondary)] transition-colors hover:border-[var(--ai4j-accent)] hover:bg-[var(--ai4j-accent-soft)] hover:text-[var(--ai4j-accent)] cursor-pointer"
          >
            <span>{displayLabel}</span>
          </button>
        </PopoverTrigger>
      </span>
      <PopoverContent side="top" align="center" sideOffset={6} collisionPadding={12} onOpenAutoFocus={(e) => e.preventDefault()} onMouseEnter={cancelTimers} onMouseLeave={scheduleClose} className="w-[308px] max-w-[calc(100vw-32px)] rounded-xl border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-overlay)] p-3 text-left shadow-[var(--ai4j-shadow-md)] backdrop-blur-md">
        <div className="mb-1.5 flex items-center justify-between gap-2 text-[11px] text-[var(--ai4j-text-muted)]">
          <SourceIdentity src={active} isWeb={active.kind === "web"} domainClass="truncate font-mono text-[11px] text-[var(--ai4j-text-muted)]" />
          {sources.length > 1 && (
            <div className="flex shrink-0 items-center gap-1">
              <button type="button" onClick={(e) => step(e, -1)} aria-label={t("knowledge.chat.prevCitation")} className={NAV_BTN}><ChevronLeft className="h-3 w-3" /></button>
              <span className="font-mono text-[10.5px] text-[var(--ai4j-text-muted)]">{safeIdx + 1}/{sources.length}</span>
              <button type="button" onClick={(e) => step(e, 1)} aria-label={t("knowledge.chat.nextCitation")} className={NAV_BTN}><ChevronRight className="h-3 w-3" /></button>
            </div>
          )}
        </div>
        <button
          type="button" className="group/link flex w-full items-start justify-between gap-2 text-left cursor-pointer"
          onClick={(e) => {
            e.stopPropagation()
            openSourceTarget(active, onOpenFile)
          }}
        >
          <span className="line-clamp-2 text-[12.5px] font-semibold leading-snug text-[var(--ai4j-text-primary)] group-hover/link:text-[var(--ai4j-accent)]">{active.title}</span>
          <ExternalLink className="mt-0.5 h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)] group-hover/link:text-[var(--ai4j-accent)]" />
        </button>
        {active.snippet && <p className="mt-1.5 line-clamp-3 text-[11.5px] leading-relaxed text-[var(--ai4j-text-secondary)]">{active.snippet}</p>}
        {(active.url || active.path) && <div className="mt-1.5 truncate font-mono text-[10px] text-[var(--ai4j-text-dim)]">{active.url || active.path}</div>}
      </PopoverContent>
    </Popover>
  )
}

export function SourcesBlock({ sources, onOpenFile }: { sources: CitationSource[]; onOpenFile?: (path: string) => void }) {
  const { t } = useTranslation()
  const [open, setOpen] = useState(false)
  if (sources.length === 0) return null
  const uniqueDomains = Array.from(new Set(sources.map((s) => s.domain))).slice(0, 3)

  return (
    <div className="pt-1.5">
      <button type="button" onClick={() => setOpen((v) => !v)} className="inline-flex items-center gap-2 rounded-full border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2.5 py-1 text-[11.5px] text-[var(--ai4j-text-secondary)] transition-colors hover:border-[var(--ai4j-border-strong)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer">
        <BookOpen className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" />
        <span className="font-medium">{t("knowledge.chat.sourcesHeading")}</span>
        <span className="font-mono text-[11px] text-[var(--ai4j-text-dim)]">{sources.length}</span>
        {uniqueDomains.length > 0 && (
          <span className="hidden sm:inline-flex items-center gap-1 border-l border-[var(--ai4j-border-subtle)] pl-2 text-[10.5px] text-[var(--ai4j-text-muted)]">
            {uniqueDomains.map((d) => <span key={d} className="max-w-[96px] truncate rounded bg-[var(--ai4j-surface-0)] px-1.5 py-[1px] font-mono text-[10px] text-[var(--ai4j-text-muted)] ring-1 ring-[var(--ai4j-border-subtle)]">{d}</span>)}
          </span>
        )}
        {open ? <ChevronUp className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" /> : <ChevronDown className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" />}
      </button>
      {open && (
        <div className="mt-2 grid grid-cols-1 gap-1.5 sm:grid-cols-2">
          {sources.map((src) => (
            <button key={src.id} type="button" onClick={() => openSourceTarget(src, onOpenFile)} className="group flex flex-col gap-1 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-2.5 text-left transition-colors hover:border-[var(--ai4j-accent)] hover:bg-[var(--ai4j-accent-soft)] cursor-pointer">
              <div className="flex items-center justify-between gap-2">
                <SourceIdentity src={src} isWeb={Boolean(src.url)} domainClass="truncate font-mono text-[10.5px] text-[var(--ai4j-text-dim)]" />
                <ExternalLink className="h-3 w-3 shrink-0 text-[var(--ai4j-text-dim)] opacity-0 transition-opacity group-hover:opacity-100" />
              </div>
              <div className="line-clamp-1 text-[12px] font-medium text-[var(--ai4j-text-primary)] group-hover:text-[var(--ai4j-accent)]">{src.title}</div>
              {src.snippet && <div className="line-clamp-2 text-[11px] leading-relaxed text-[var(--ai4j-text-muted)]">{src.snippet}</div>}
            </button>
          ))}
        </div>
      )}
    </div>
  )
}

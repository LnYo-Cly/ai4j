import type { ChatToolCall } from "@/types"
import { firstString, isRecord, truncateText, tryParseJson } from "./toolParsers"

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

const WEB_SEARCH_VERBS = new Set(["websearch", "web_search", "search_web", "internet_search"])
const WEB_FETCH_VERBS = new Set(["webfetch", "web_fetch", "fetch_url", "fetch_webpage"])
const HTTP_URL_RE = /^https?:\/\//i

export const isWebSearchVerb = (verb?: string): boolean => WEB_SEARCH_VERBS.has((verb || "").trim().toLowerCase())
export const isWebFetchVerb = (verb?: string): boolean => WEB_FETCH_VERBS.has((verb || "").trim().toLowerCase())
export const isWebToolVerb = (verb?: string): boolean => isWebSearchVerb(verb) || isWebFetchVerb(verb)

function tryParseWebRecord(raw?: string): Record<string, unknown> | null {
  const parsed = tryParseJson(raw)
  return Array.isArray(parsed) ? { results: parsed } : isRecord(parsed) ? parsed : null
}

function isPublicWebHostname(hostname: string): boolean {
  const lower = hostname.toLowerCase()
  return Boolean(lower && lower !== "localhost" && !lower.endsWith(".local") && !/^\d{1,3}(\.\d{1,3}){3}$/.test(lower) && !lower.includes(":") && lower.includes("."))
}

export function extractWebDomain(rawUrl?: string): string {
  if (!rawUrl) return "web"
  try {
    return new URL(rawUrl).hostname.replace(/^www\./i, "") || "web"
  } catch {
    return "web"
  }
}

export function buildFaviconUrl(rawUrl?: string, explicitFavicon?: unknown): string | undefined {
  if (typeof explicitFavicon === "string" && HTTP_URL_RE.test(explicitFavicon.trim())) return explicitFavicon.trim()
  if (!rawUrl || !HTTP_URL_RE.test(rawUrl)) return undefined
  try {
    const parsed = new URL(rawUrl)
    return isPublicWebHostname(parsed.hostname) ? `${parsed.protocol}//${parsed.hostname}/favicon.ico` : undefined
  } catch {
    return undefined
  }
}

function cleanText(raw: unknown, maxLen = 220): string | undefined {
  if (typeof raw !== "string") return undefined
  const flat = raw.replace(/\s+/g, " ").trim()
  return flat ? truncateText(flat, maxLen) : undefined
}

export function parseWebToolPayload(tool: ChatToolCall): ParsedWebToolPayload {
  const isFetch = isWebFetchVerb(tool.verb)
  const parsedArgs = tryParseWebRecord(tool.arguments)
  const parsedOut = tryParseWebRecord(tool.rawOutput)
  const target = (tool.target || "").trim()
  const engine = firstString(parsedOut?.engine, parsedOut?.provider) || undefined
  const status = typeof parsedOut?.status === "number" ? parsedOut.status : undefined

  if (isFetch) {
    const fetchUrl = firstString(parsedOut?.url, parsedArgs?.url) || (target && HTTP_URL_RE.test(target) ? target : undefined)
    const fetchDomain = extractWebDomain(fetchUrl)
    const fetchTitle = firstString(parsedOut?.title) || fetchDomain
    const fetchExcerpt = cleanText(parsedOut?.excerpt ?? parsedOut?.content ?? parsedOut?.text ?? parsedOut?.summary ?? tool.summary, 360)
    const fetchFaviconUrl = buildFaviconUrl(fetchUrl, parsedOut?.favicon ?? parsedOut?.icon)
    const results: WebSearchResultItem[] = fetchUrl
      ? [{ title: fetchTitle, url: fetchUrl, domain: fetchDomain, snippet: fetchExcerpt, faviconUrl: fetchFaviconUrl }]
      : []
    return { kind: "fetch", engine, status, count: results.length, results, fetchUrl, fetchTitle, fetchDomain, fetchFaviconUrl, fetchExcerpt }
  }

  const query =
    firstString(parsedOut?.query, parsedArgs?.query, parsedArgs?.q) ||
    (target && !HTTP_URL_RE.test(target) ? target : undefined)
  const results: WebSearchResultItem[] = []
  const seen = new Set<string>()
  if (parsedOut) {
    for (const candidate of [parsedOut.results, parsedOut.items, parsedOut.citations, parsedOut.sources, parsedOut.matches]) {
      if (!Array.isArray(candidate)) continue
      for (const entry of candidate) {
        if (!isRecord(entry)) continue
        const url = firstString(entry.url, entry.link, entry.href)
        if (!url || !HTTP_URL_RE.test(url)) continue
        const key = url.toLowerCase().replace(/\/+$/, "")
        if (seen.has(key)) continue
        seen.add(key)
        const domain = extractWebDomain(url)
        results.push({
          title: firstString(entry.title, entry.name) || domain,
          url,
          domain,
          snippet: cleanText(entry.snippet ?? entry.content ?? entry.description ?? entry.excerpt ?? entry.summary),
          faviconUrl: buildFaviconUrl(url, entry.favicon ?? entry.icon),
        })
      }
    }
  }

  const count = typeof parsedOut?.count === "number" && parsedOut.count >= results.length ? parsedOut.count : results.length
  return { kind: "search", query, engine, answer: cleanText(parsedOut?.answer, 320), status, count, results }
}

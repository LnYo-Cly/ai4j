export interface ParsedContextBlock {
  source: string
  body: string
  supersedes: boolean
}

export function splitContextInjections(rawText: string): { contexts: ParsedContextBlock[]; cleanText: string } {
  if (!rawText || !rawText.includes("<context")) return { contexts: [], cleanText: rawText }
  const contexts: ParsedContextBlock[] = []
  const push = (src: unknown, inner: unknown, suffix = "") => {
    const source = String(src || "context").trim()
    const body = String(inner || "").trim()
    if (body) contexts.push({ source, body: `${body}${suffix}`, supersedes: /time|mode|snapshot/i.test(source) })
    return ""
  }
  const cleanText = rawText
    .replace(/<context(?:\s+source=["']([^"']+)["'])?[^>]*>([\s\S]*?)<\/context>/gi, (_m, s, i) => push(s, i))
    .replace(/<context(?:\s+source=["']([^"']+)["'])?[^>]*>([\s\S]*)$/i, (_m, s, i) => push(s, i, "…"))
    .trim()
  return { contexts, cleanText }
}

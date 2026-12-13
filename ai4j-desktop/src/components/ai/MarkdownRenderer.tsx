import { Link2 } from "lucide-react"
import React, { useEffect, useMemo, useRef, useState } from "react"
import ReactMarkdown, { defaultUrlTransform } from "react-markdown"
import remarkGfm from "remark-gfm"
import { extractDomain, InlineCitationPill, type CitationSource } from "@/components/ai/CitationBlocks"
import { CitationPeekPopover } from "@/components/ai/CitationPeekPopover"
import { GitHubRefPill, useGitHubPreviewContext } from "@/components/ai/GitHubRefCard"
import { MarkdownTableBlock } from "@/components/ai/MarkdownTableBlock"
import { MarkdownBlockquote, MarkdownCodeBlock, MarkdownImageBlock } from "@/components/ai/markdown/MarkdownRichBlocks"
import { extractNodeText } from "@/components/ai/markdown/markdownUiPrimitives"
import { isLikelyFileHref, parseFileRef, WorkspaceFileIcon } from "@/components/ui/file-icon"
import { Marker } from "@/components/ui/marker"
import {
  downloadFileUrl, extractRawFilePathFromUrl, isDownloadIntentLinkText,
  openExternalUrl, shouldPreferDownloadForFileLink, transformMarkdownUrl,
} from "@/lib/externalLinks"
import { parseGitHubInternalHref, parseGitHubRefUrl, rewriteGitHubShorthands, type GitHubWorkspaceRepo } from "@/lib/githubRefs"
import { buildKnowledgeCitationsSignature } from "@/lib/knowledgeCitations"
import { splitMarkdownBlocks, stabilizeStreamingMarkdownTail } from "@/lib/markdownBlocks"
import { cn } from "@/lib/utils"
import type { KnowledgeCitationItem } from "@/types/knowledge"

type MarkdownPluginList = NonNullable<React.ComponentProps<typeof ReactMarkdown>["remarkPlugins"]>
type MarkdownPluginItem = MarkdownPluginList[number]
type MathPlugins = {
  remarkMath: MarkdownPluginItem
  rehypeKatex: MarkdownPluginItem
}

const BASE_REMARK_PLUGINS: MarkdownPluginList = [remarkGfm]
const EMPTY_REHYPE_PLUGINS: MarkdownPluginList = []

let cachedMathPlugins: MathPlugins | null = null
let pendingMathPlugins: Promise<MathPlugins> | null = null

export function containsMathDelimiters(text: string): boolean {
  if (!text) return false
  const prose = text.replace(/```[\s\S]*?```|~~~[\s\S]*?~~~|`[^`\n]+`/g, "")
  return (
    /\$\$[\s\S]+?\$\$/.test(prose) ||
    /(?<!\\)\$[^$\n]+?(?<!\\)\$/.test(prose) ||
    /\\\([\s\S]+?\\\)/.test(prose) ||
    /\\\[[\s\S]+?\\\]/.test(prose)
  )
}

function tryLoadMathPluginsSyncForTestSsr(): MathPlugins | null {
  if (cachedMathPlugins) return cachedMathPlugins
  // Dead-code-eliminated in Vite browser dev/prod builds; keeps synchronous SSR tests green.
  if (import.meta.env?.PROD || import.meta.env?.DEV) return null
  const runtimeRequire = typeof require === "function" ? require : null
  if (!runtimeRequire) return null
  try {
    const rmMod = runtimeRequire("remark-" + "math") as { default?: MarkdownPluginItem } | MarkdownPluginItem
    const rkMod = runtimeRequire("rehype-" + "katex") as { default?: MarkdownPluginItem } | MarkdownPluginItem
    const remarkMath = (typeof rmMod === "object" && rmMod !== null && "default" in rmMod ? rmMod.default : rmMod) as MarkdownPluginItem
    const rehypeKatex = (typeof rkMod === "object" && rkMod !== null && "default" in rkMod ? rkMod.default : rkMod) as MarkdownPluginItem
    if (remarkMath && rehypeKatex) {
      cachedMathPlugins = { remarkMath, rehypeKatex }
      return cachedMathPlugins
    }
  } catch {
    // fall through to async dynamic import
  }
  return null
}

export function loadMathPlugins(): Promise<MathPlugins> {
  if (cachedMathPlugins) return Promise.resolve(cachedMathPlugins)
  if (!pendingMathPlugins) {
    pendingMathPlugins = Promise.all([
      import("remark-math"),
      import("rehype-katex"),
      import("katex/dist/katex.min.css").catch(() => undefined),
    ])
      .then(([rm, rk]) => {
        const loaded: MathPlugins = {
          remarkMath: rm.default as MarkdownPluginItem,
          rehypeKatex: rk.default as MarkdownPluginItem,
        }
        cachedMathPlugins = loaded
        return loaded
      })
      .catch((err) => {
        pendingMathPlugins = null
        throw err
      })
  }
  return pendingMathPlugins
}
const customUrlTransform = (url: string) => transformMarkdownUrl(url, defaultUrlTransform)
const FILE_LINK_CLS = "inline-flex items-center gap-1 rounded-md px-1 py-0.5 align-baseline font-medium text-blue-600 no-underline transition-colors hover:bg-blue-50/90 hover:text-blue-700 hover:underline dark:text-blue-400 dark:hover:bg-blue-500/16 dark:hover:text-blue-300"
const PROSE_LINK_CLS = "text-blue-600 underline decoration-blue-300/80 underline-offset-2 transition-colors hover:text-blue-700 hover:decoration-blue-500 dark:text-blue-400 dark:decoration-blue-700 dark:hover:text-blue-300"

export interface WikiCitationTarget {
  citationId: string; documentId: string; sourceName?: string | null; startOffset?: number | null; endOffset?: number | null
}

type MarkdownRendererProps = {
  content: string; className?: string; sources?: CitationSource[]; knowledgeCitations?: KnowledgeCitationItem[]
  wikiContextKey?: string; streaming?: boolean
  resolveImageUrl?: (src: string) => string
  resolveKnowledgeMediaUrl?: (src: string) => string
  onOpenKnowledgeCitation?: (citation: KnowledgeCitationItem, all: KnowledgeCitationItem[]) => void
  onOpenWikiLink?: (slug: string) => void
  resolveWikiCitation?: (tag: string) => WikiCitationTarget | null
  onJumpToWikiSource?: (target: { documentId: string; citationId?: string; startOffset?: number | null; endOffset?: number | null }) => void
  onImageClick?: (info: { src: string; name: string; path?: string }) => void
  onOpenFile?: (path: string, opts?: { startLine?: number; endLine?: number; preferDownload?: boolean }) => void
}

type RenderContext = Omit<MarkdownRendererProps, "content" | "className" | "wikiContextKey" | "streaming"> & {
  sources: CitationSource[]; knowledgeCitations: KnowledgeCitationItem[]; defaultRepo: GitHubWorkspaceRepo | null
}

function replaceCiteCluster(
  text: string, clusterRe: RegExp, itemRe: RegExp, scheme: string, accept: (tok: string) => string | null,
): string {
  return text.replace(clusterRe, (full) => {
    const items = Array.from(new Set(Array.from(full.matchAll(itemRe), (m) => accept(m[0])).filter((x): x is string => x !== null)))
    return items.length > 0 ? `[${scheme}:${items.join(",")}](${scheme}://${items.join(",")})` : full
  })
}

function preprocessProseMarkdown(
  markdown: string, maxSourceIndex: number, defaultRepo?: GitHubWorkspaceRepo | null, kbIds?: Set<string>,
): string {
  if (!markdown) return markdown
  return markdown
    .split(/(```[\s\S]*?```|~~~[\s\S]*?~~~|`[^`\n]+`)/g)
    .map((seg, idx) => {
      if (idx % 2 === 1) return seg
      let out = seg.replace(/(?<!\\)==([^\n=](?:[^\n]*?[^\n=])?)==/g, (_m, inner: string) => `[${inner}](mark://amber)`)
      if (kbIds && kbIds.size > 0) {
        out = replaceCiteCluster(out, /(?<!\\)(?<!\])((?:\[\s*S\d+(?:\s*,\s*S\d+)*\s*\])+)(?!\s*[\(:])/gi, /S\d+/gi, "kbcite", (tok) => (kbIds.has(tok.toUpperCase()) ? tok.toUpperCase() : null))
      }
      if (maxSourceIndex > 0) {
        out = replaceCiteCluster(out, /(?<!\\)(?<!\])((?:\[\s*\d+(?:\s*,\s*\d+)*\s*\])+)(?!\s*[\(:])/g, /\d+/g, "cite", (tok) => (Number(tok) >= 1 && Number(tok) <= maxSourceIndex ? String(Number(tok)) : null))
      }
      return rewriteGitHubShorthands(out, defaultRepo)
    })
    .join("")
}

function safeDecode(raw: string): string {
  try {
    return decodeURIComponent(raw)
  } catch {
    return raw
  }
}

function openParsedFile(ctx: RenderContext, parsed: ReturnType<typeof parseFileRef>, preferDownload: boolean) {
  ctx.onOpenFile?.(parsed.path, { startLine: parsed.startLine, endLine: parsed.endLine, preferDownload })
}

function renderFileAnchor(
  href: string, title: string, basename: string, children: React.ReactNode, onClick: (e: React.MouseEvent<HTMLAnchorElement>) => void,
) {
  return (
    <a href={href} title={title} onClick={onClick} className={FILE_LINK_CLS}>
      <WorkspaceFileIcon fileName={basename} className="h-3.5 w-3.5 shrink-0 translate-y-[0.5px]" /><span>{children}</span>
    </a>
  )
}

function renderMarkdownLink(rawHref: string, children: React.ReactNode, ctx: RenderContext): React.ReactNode {
  if (rawHref.startsWith("mark://")) return <Marker variant="amber">{children}</Marker>
  if (rawHref.startsWith("wikilink://")) {
    const slug = safeDecode(rawHref.slice(11))
    return (
      <button type="button" data-wikilink-slug={slug} onClick={() => ctx.onOpenWikiLink?.(slug)} className="mx-0.5 inline-flex items-center gap-0.5 rounded-md border border-[var(--ai4j-border-default)] bg-[var(--ai4j-accent-soft)] px-1.5 py-0.5 text-[12px] font-medium text-[var(--ai4j-accent)] transition-colors hover:border-[var(--ai4j-accent)] cursor-pointer">
        <Link2 className="h-3 w-3 shrink-0" /><span>{children}</span>
      </button>
    )
  }
  if (rawHref.startsWith("wikicite://")) {
    const tag = rawHref.slice(11).trim().toUpperCase()
    const res = ctx.resolveWikiCitation?.(tag) ?? null
    if (res && ctx.onJumpToWikiSource) {
      return (
        <button
          type="button" data-wiki-citation={tag} title={res.sourceName || res.documentId}
          onClick={() => ctx.onJumpToWikiSource?.({ documentId: res.documentId, citationId: res.citationId, startOffset: res.startOffset, endOffset: res.endOffset })}
          className="mx-0.5 inline-flex items-center gap-0.5 rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 font-mono text-[12px] font-semibold text-[var(--ai4j-accent)] transition-colors hover:bg-[var(--ai4j-accent-soft)] cursor-pointer"
        >
          [{tag}]
        </button>
      )
    }
    return <span data-wiki-citation-static={tag} className="mx-0.5 rounded bg-[var(--ai4j-surface-2)] px-1 py-0.5 font-mono text-[12px] text-[var(--ai4j-text-muted)]">[{tag}]</span>
  }
  if (rawHref.startsWith("kbcite://")) {
    const ids = rawHref.slice(9).split(",").map((s) => s.trim().toUpperCase()).filter(Boolean)
    const matched = ids.map((id) => ctx.knowledgeCitations.find((c) => c.citationId.toUpperCase() === id)).filter((c): c is KnowledgeCitationItem => Boolean(c))
    return matched.length > 0 ? (
      <CitationPeekPopover citations={matched} resolveMediaUrl={(u) => ctx.resolveKnowledgeMediaUrl?.(u) ?? u} onOpenCitation={(c, all) => ctx.onOpenKnowledgeCitation?.(c, all)} onZoomImage={(img) => ctx.onImageClick?.(img)} />
    ) : <span>[{ids.join(", ")}]</span>
  }
  if (rawHref.startsWith("cite://")) {
    const indices = rawHref.slice(7).split(",").map((s) => Number(s.trim())).filter((n) => Number.isFinite(n) && n >= 1)
    const matched = indices.map((n) => ctx.sources.find((s) => s.index === n)).filter((s): s is CitationSource => Boolean(s))
    return matched.length > 0 ? <InlineCitationPill sources={matched} onOpenFile={(p) => ctx.onOpenFile?.(p)} /> : <span>[{indices.join(", ")}]</span>
  }
  if (rawHref.startsWith("ghref://")) {
    const ghRef = parseGitHubInternalHref(rawHref)
    if (ghRef) return <GitHubRefPill reference={ghRef} label={extractNodeText(children).trim()} />
  }

  const linkText = extractNodeText(children).trim()
  const rawEndpoint = extractRawFilePathFromUrl(rawHref)
  if (rawEndpoint) {
    const parsed = parseFileRef(rawEndpoint.path)
    const wantsDownload = rawEndpoint.download || isDownloadIntentLinkText(linkText)
    return renderFileAnchor(rawHref, parsed.path, parsed.basename, children, (e) => {
      e.preventDefault()
      if (ctx.onOpenFile) openParsedFile(ctx, parsed, wantsDownload)
      else if (wantsDownload) void downloadFileUrl(rawHref, parsed.basename)
      else void openExternalUrl(rawHref)
    })
  }
  if (/^https?:\/\//i.test(rawHref)) {
    const ghUrlRef = parseGitHubRefUrl(rawHref)
    if (ghUrlRef) return <GitHubRefPill reference={ghUrlRef} label={linkText} />
    const norm = rawHref.toLowerCase().replace(/\/+$/, "")
    const matched = ctx.sources.find((s) => s.url && s.url.toLowerCase().replace(/\/+$/, "") === norm)
    if (/^\d+$/.test(linkText) || linkText === rawHref || (matched && linkText.toLowerCase() === matched.domain.toLowerCase())) {
      const src: CitationSource = matched ?? { id: `inline-${norm}`, index: 1, title: linkText && linkText !== rawHref ? linkText : extractDomain(rawHref), url: rawHref, domain: extractDomain(rawHref), kind: "web" }
      return <InlineCitationPill sources={[src]} onOpenFile={(p) => ctx.onOpenFile?.(p)} />
    }
    return (
      <a
        href={rawHref} target="_blank" rel="noopener noreferrer" className={PROSE_LINK_CLS}
        onClick={(e) => {
          e.preventDefault()
          void openExternalUrl(rawHref)
        }}
      >
        {children}
      </a>
    )
  }
  if (isLikelyFileHref(rawHref)) {
    const parsed = parseFileRef(rawHref)
    const wantsDownload = shouldPreferDownloadForFileLink(rawHref, parsed.path, linkText)
    return renderFileAnchor(rawHref, parsed.lineLabel ? `${parsed.path} ${parsed.lineLabel}` : parsed.path, parsed.basename, children, (e) => {
      if (!ctx.onOpenFile) return
      e.preventDefault()
      openParsedFile(ctx, parsed, wantsDownload)
    })
  }
  return (
    <a
      href={rawHref} className={PROSE_LINK_CLS}
      onClick={(e) => {
        if (!ctx.onOpenFile || !rawHref || rawHref.startsWith("#") || rawHref.startsWith("mailto:")) return
        e.preventDefault()
        const parsed = parseFileRef(rawHref)
        openParsedFile(ctx, parsed, shouldPreferDownloadForFileLink(rawHref, parsed.path, linkText))
      }}
    >
      {children}
    </a>
  )
}

const MarkdownBlockItem = React.memo(
  function MarkdownBlockItem({ raw, isStreamingTail, contextKey, ctxRef }: { raw: string; isStreamingTail: boolean; contextKey: string; ctxRef: React.RefObject<RenderContext> }) {
    const stabilized = useMemo(() => (isStreamingTail ? stabilizeStreamingMarkdownTail(raw) : { content: raw, unterminatedFenceLang: null }), [raw, isStreamingTail])
    const hasMath = useMemo(() => containsMathDelimiters(stabilized.content), [stabilized.content])
    const [mathPlugins, setMathPlugins] = useState<MathPlugins | null>(() =>
      hasMath ? (cachedMathPlugins ?? tryLoadMathPluginsSyncForTestSsr()) : null,
    )
    const activeMathPlugins = hasMath ? (mathPlugins ?? cachedMathPlugins ?? tryLoadMathPluginsSyncForTestSsr()) : null

    useEffect(() => {
      if (!hasMath || activeMathPlugins) return
      let cancelled = false
      void loadMathPlugins().then((loaded) => {
        if (!cancelled) setMathPlugins(loaded)
      })
      return () => {
        cancelled = true
      }
    }, [hasMath, activeMathPlugins])

    const remarkPlugins = useMemo<MarkdownPluginList>(
      () => (activeMathPlugins ? [remarkGfm, activeMathPlugins.remarkMath] : BASE_REMARK_PLUGINS),
      [activeMathPlugins],
    )
    const rehypePlugins = useMemo<MarkdownPluginList>(
      () => (activeMathPlugins ? [activeMathPlugins.rehypeKatex] : EMPTY_REHYPE_PLUGINS),
      [activeMathPlugins],
    )
    const processedContent = useMemo(() => {
      const { sources, knowledgeCitations, defaultRepo } = ctxRef.current
      const kbIds = knowledgeCitations.length > 0 ? new Set(knowledgeCitations.map((c) => c.citationId.toUpperCase())) : undefined
      return preprocessProseMarkdown(stabilized.content, sources.length, defaultRepo, kbIds)
    }, [stabilized.content, contextKey])

    const fenceLang = stabilized.unterminatedFenceLang
    const components = useMemo(() => ({
      pre: ({ children }: { children?: React.ReactNode }) => <>{children}</>,
      blockquote: ({ children }: { children?: React.ReactNode }) => <MarkdownBlockquote>{children}</MarkdownBlockquote>,
      table: ({ children }: { children?: React.ReactNode }) => <MarkdownTableBlock>{children}</MarkdownTableBlock>,
      code: ({ className: c, children }: { className?: string; children?: React.ReactNode }) => <MarkdownCodeBlock className={c} unterminatedFenceLang={fenceLang}>{children}</MarkdownCodeBlock>,
      a: ({ href, children }: { href?: string; children?: React.ReactNode }) => renderMarkdownLink(typeof href === "string" ? href.trim() : "", children, ctxRef.current),
      img: ({ src, alt }: { src?: string; alt?: string }) => {
        const rawSrc = typeof src === "string" ? src : ""
        if (!rawSrc) return null
        const isRemoteOrData = /^(?:https?:\/\/|data:|blob:)/.test(rawSrc)
        const resolvedSrc = !isRemoteOrData && ctxRef.current.resolveImageUrl ? ctxRef.current.resolveImageUrl(rawSrc) : rawSrc
        return <MarkdownImageBlock resolvedSrc={resolvedSrc} rawSrc={rawSrc} label={alt || rawSrc.split("/").pop() || "image"} alt={alt} isRemoteOrData={isRemoteOrData} onZoom={ctxRef.current.onImageClick} />
      },
    }), [fenceLang, contextKey, ctxRef])

    return (
      <ReactMarkdown remarkPlugins={remarkPlugins} rehypePlugins={rehypePlugins} urlTransform={customUrlTransform} components={components}>
        {processedContent}
      </ReactMarkdown>
    )
  },
  (p, n) => p.raw === n.raw && p.isStreamingTail === n.isStreamingTail && p.contextKey === n.contextKey,
)

export const MarkdownRenderer = React.memo(
  function MarkdownRenderer(props: MarkdownRendererProps) {
    const { content, className, sources, knowledgeCitations, wikiContextKey = "", streaming = false } = props
    const { defaultRepo } = useGitHubPreviewContext()
    const sourceList = sources || []
    const kbList = knowledgeCitations || []
    const ctxRef = useRef<RenderContext>({ ...props, sources: sourceList, knowledgeCitations: kbList, defaultRepo })
    ctxRef.current = { ...props, sources: sourceList, knowledgeCitations: kbList, defaultRepo }
    const sourcesKey = sourceList.length === 0 ? "0" : `${sourceList.length}:${sourceList[sourceList.length - 1]?.id ?? ""}`
    const contextKey = `${sourcesKey}|${buildKnowledgeCitationsSignature(kbList)}|${wikiContextKey}|${defaultRepo?.fullName ?? ""}`
    const blocks = useMemo(() => splitMarkdownBlocks(content, streaming), [content, streaming])

    return (
      <div className={cn("ai4j-prose", className)}>
        {blocks.map((block) => (
          <MarkdownBlockItem key={block.key} raw={block.raw} isStreamingTail={streaming && !block.closed} contextKey={contextKey} ctxRef={ctxRef} />
        ))}
      </div>
    )
  },
  (prev, next) =>
    prev.content === next.content && prev.className === next.className &&
    Boolean(prev.streaming) === Boolean(next.streaming) && (prev.wikiContextKey ?? "") === (next.wikiContextKey ?? "") &&
    (prev.sources?.length ?? 0) === (next.sources?.length ?? 0) &&
    buildKnowledgeCitationsSignature(prev.knowledgeCitations) === buildKnowledgeCitationsSignature(next.knowledgeCitations),
)

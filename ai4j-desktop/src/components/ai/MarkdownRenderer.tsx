import { Link2 } from "lucide-react"
import React, { useMemo, useRef } from "react"
import ReactMarkdown, { defaultUrlTransform } from "react-markdown"
import rehypeKatex from "rehype-katex"
import remarkGfm from "remark-gfm"
import remarkMath from "remark-math"
import { extractDomain, InlineCitationPill, type CitationSource } from "@/components/ai/CitationBlocks"
import { CitationPeekPopover } from "@/components/ai/CitationPeekPopover"
import {
  MarkdownBlockquote,
  MarkdownCodeBlock,
  MarkdownImageBlock,
} from "@/components/ai/markdown/MarkdownRichBlocks"
import { buildKnowledgeCitationsSignature } from "@/lib/knowledgeCitations"
import type { KnowledgeCitationItem } from "@/types/knowledge"
import { GitHubRefPill, useGitHubPreviewContext } from "@/components/ai/GitHubRefCard"
import { MarkdownTableBlock } from "@/components/ai/MarkdownTableBlock"
import { isLikelyFileHref, parseFileRef, WorkspaceFileIcon } from "@/components/ui/file-icon"
import { Marker } from "@/components/ui/marker"
import {
  downloadFileUrl,
  extractRawFilePathFromUrl,
  isDownloadIntentLinkText,
  openExternalUrl,
  shouldPreferDownloadForFileLink,
  transformMarkdownUrl,
} from "@/lib/externalLinks"
import {
  parseGitHubInternalHref,
  parseGitHubRefUrl,
  rewriteGitHubShorthands,
  type GitHubWorkspaceRepo,
} from "@/lib/githubRefs"
import {
  splitMarkdownBlocks,
  stabilizeStreamingMarkdownTail,
} from "@/lib/markdownBlocks"
import { cn } from "@/lib/utils"

/**
 * Transforms inline `==highlighted==` syntax and numeric citation clusters (`[1]`, `[1, 2]`)
 * outside fenced/inline code spans into custom links rendered by `<Marker>` and `<InlineCitationPill>`.
 */
function preprocessProseMarkdown(
  markdown: string,
  maxSourceIndex: number,
  defaultRepo?: GitHubWorkspaceRepo | null,
  kbCitationIds?: Set<string>,
): string {
  if (!markdown) return markdown
  const segments = markdown.split(/(```[\s\S]*?```|~~~[\s\S]*?~~~|`[^`\n]+`)/g)
  return segments
    .map((seg, idx) => {
      if (idx % 2 === 1) return seg // inside code fence or inline code
      let out = seg.replace(
        /(?<!\\)==([^\n=](?:[^\n]*?[^\n=])?)==/g,
        (_m, inner: string) => `[${inner}](mark://amber)`,
      )
      if (kbCitationIds && kbCitationIds.size > 0) {
        out = out.replace(
          /(?<!\\)(?<!\])((?:\[\s*S\d+(?:\s*,\s*S\d+)*\s*\])+)(?!\s*[\(:])/gi,
          (fullMatch) => {
            const ids: string[] = []
            const idRegex = /S\d+/gi
            let nm: RegExpExecArray | null
            while ((nm = idRegex.exec(fullMatch)) !== null) {
              const cid = nm[0].toUpperCase()
              if (kbCitationIds.has(cid) && !ids.includes(cid)) ids.push(cid)
            }
            if (ids.length === 0) return fullMatch
            return `[kbcite:${ids.join(",")}](kbcite://${ids.join(",")})`
          },
        )
      }
      if (maxSourceIndex > 0) {
        out = out.replace(
          /(?<!\\)(?<!\])((?:\[\s*\d+(?:\s*,\s*\d+)*\s*\])+)(?!\s*[\(:])/g,
          (fullMatch) => {
            const nums: number[] = []
            const numRegex = /\d+/g
            let nm: RegExpExecArray | null
            while ((nm = numRegex.exec(fullMatch)) !== null) {
              const n = Number(nm[0])
              if (n >= 1 && n <= maxSourceIndex && !nums.includes(n)) {
                nums.push(n)
              }
            }
            if (nums.length === 0) return fullMatch
            return `[cite:${nums.join(",")}](cite://${nums.join(",")})`
          },
        )
      }
      return rewriteGitHubShorthands(out, defaultRepo)
    })
    .join("")
}

function flattenChildrenText(children: React.ReactNode): string {
  if (typeof children === "string" || typeof children === "number") return String(children)
  if (Array.isArray(children)) return children.map(flattenChildrenText).join("")
  if (React.isValidElement<{ children?: React.ReactNode }>(children)) {
    return flattenChildrenText(children.props.children)
  }
  return ""
}

const REMARK_PLUGINS = [remarkGfm, remarkMath]
const REHYPE_PLUGINS = [rehypeKatex]
const customUrlTransform = (url: string) => transformMarkdownUrl(url, defaultUrlTransform)

export interface WikiCitationTarget {
  citationId: string
  documentId: string
  sourceName?: string | null
  startOffset?: number | null
  endOffset?: number | null
}

interface MarkdownBlockItemProps {
  raw: string
  isStreamingTail: boolean
  sourcesKey: string
  kbCitationsKey: string
  wikiContextKey: string
  defaultRepoKey: string
  sourcesRef: React.RefObject<CitationSource[]>
  kbCitationsRef: React.RefObject<KnowledgeCitationItem[]>
  defaultRepoRef: React.RefObject<GitHubWorkspaceRepo | null | undefined>
  resolveImageUrlRef: React.RefObject<((src: string) => string) | undefined>
  resolveKbMediaUrlRef: React.RefObject<((src: string) => string) | undefined>
  onOpenKbCitationRef: React.RefObject<((c: KnowledgeCitationItem, all: KnowledgeCitationItem[]) => void) | undefined>
  onOpenWikiLinkRef: React.RefObject<((slug: string) => void) | undefined>
  resolveWikiCitationRef: React.RefObject<((tag: string) => WikiCitationTarget | null) | undefined>
  onJumpToWikiSourceRef: React.RefObject<((target: { documentId: string; citationId?: string; startOffset?: number | null; endOffset?: number | null }) => void) | undefined>
  onOpenFileRef: React.RefObject<((path: string, opts?: { startLine?: number; endLine?: number; preferDownload?: boolean }) => void) | undefined>
  onImageClickRef: React.RefObject<((info: { src: string; name: string; path?: string }) => void) | undefined>
}

const MarkdownBlockItem = React.memo(
  function MarkdownBlockItem({
    raw,
    isStreamingTail,
    sourcesKey,
    kbCitationsKey,
    wikiContextKey,
    defaultRepoKey,
    sourcesRef,
    kbCitationsRef,
    defaultRepoRef,
    resolveImageUrlRef,
    resolveKbMediaUrlRef,
    onOpenKbCitationRef,
    onOpenWikiLinkRef,
    resolveWikiCitationRef,
    onJumpToWikiSourceRef,
    onOpenFileRef,
    onImageClickRef,
  }: MarkdownBlockItemProps) {
    const stabilized = useMemo(
      () =>
        isStreamingTail
          ? stabilizeStreamingMarkdownTail(raw)
          : { content: raw, unterminatedFenceLang: null },
      [raw, isStreamingTail],
    )

    const sourceList = sourcesRef.current
    const kbList = kbCitationsRef.current
    const defaultRepo = defaultRepoRef.current

    const processedContent = useMemo(() => {
      const kbIds = kbList.length > 0 ? new Set(kbList.map((c) => c.citationId.toUpperCase())) : undefined
      return preprocessProseMarkdown(stabilized.content, sourceList.length, defaultRepo, kbIds)
    }, [stabilized.content, sourcesKey, kbCitationsKey, defaultRepoKey])

    const unterminatedFenceLang = stabilized.unterminatedFenceLang

    const components = useMemo(
      () => ({
        pre({ children }: { children?: React.ReactNode }) {
          return <>{children}</>
        },
        blockquote({ children }: { children?: React.ReactNode }) {
          return <MarkdownBlockquote>{children}</MarkdownBlockquote>
        },
        table({ children }: { children?: React.ReactNode }) {
          return <MarkdownTableBlock>{children}</MarkdownTableBlock>
        },
        code({ className: codeClass, children }: { className?: string; children?: React.ReactNode }) {
          return (
            <MarkdownCodeBlock className={codeClass} unterminatedFenceLang={unterminatedFenceLang}>
              {children}
            </MarkdownCodeBlock>
          )
        },
        a({ href, children }: { href?: string; children?: React.ReactNode }) {
          const currentSources = sourcesRef.current
          const rawHref = typeof href === "string" ? href.trim() : ""
          if (rawHref.startsWith("mark://")) {
            return <Marker variant="amber">{children}</Marker>
          }
          if (rawHref.startsWith("wikilink://")) {
            const rawSlug = rawHref.slice("wikilink://".length)
            let slug = rawSlug
            try {
              slug = decodeURIComponent(rawSlug)
            } catch {
              // keep raw slug if malformed percent-encoding
            }
            return (
              <button
                type="button"
                data-wikilink-slug={slug}
                onClick={() => onOpenWikiLinkRef.current?.(slug)}
                className="mx-0.5 inline-flex items-center gap-0.5 rounded-md border border-[var(--ai4j-border-default)] bg-[var(--ai4j-accent-soft)] px-1.5 py-0.5 text-[12px] font-medium text-[var(--ai4j-accent)] transition-colors hover:border-[var(--ai4j-accent)] cursor-pointer"
              >
                <Link2 className="h-3 w-3 shrink-0" />
                <span>{children}</span>
              </button>
            )
          }
          if (rawHref.startsWith("wikicite://")) {
            const tag = rawHref.slice("wikicite://".length).trim().toUpperCase()
            const resolved = resolveWikiCitationRef.current?.(tag) ?? null
            if (resolved && onJumpToWikiSourceRef.current) {
              return (
                <button
                  type="button"
                  data-wiki-citation={tag}
                  title={resolved.sourceName || resolved.documentId}
                  onClick={() =>
                    onJumpToWikiSourceRef.current?.({
                      documentId: resolved.documentId,
                      citationId: resolved.citationId,
                      startOffset: resolved.startOffset,
                      endOffset: resolved.endOffset,
                    })
                  }
                  className="mx-0.5 inline-flex items-center gap-0.5 rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 font-mono text-[11px] font-semibold text-[var(--ai4j-accent)] transition-colors hover:bg-[var(--ai4j-accent-soft)] cursor-pointer"
                >
                  [{tag}]
                </button>
              )
            }
            return (
              <span
                data-wiki-citation-static={tag}
                className="mx-0.5 rounded bg-[var(--ai4j-surface-2)] px-1 py-0.5 font-mono text-[11px] text-[var(--ai4j-text-muted)]"
              >
                [{tag}]
              </span>
            )
          }
          if (rawHref.startsWith("kbcite://")) {
            const ids = rawHref.slice(9).split(",").map((s) => s.trim().toUpperCase()).filter(Boolean)
            const matched = ids
              .map((id) => kbCitationsRef.current.find((c) => c.citationId.toUpperCase() === id))
              .filter((c): c is KnowledgeCitationItem => Boolean(c))
            if (matched.length > 0) {
              return (
                <CitationPeekPopover
                  citations={matched}
                  resolveMediaUrl={(u) => resolveKbMediaUrlRef.current?.(u) ?? u}
                  onOpenCitation={(c, all) => onOpenKbCitationRef.current?.(c, all)}
                  onZoomImage={(img) => onImageClickRef.current?.(img)}
                />
              )
            }
            return <span>[{ids.join(", ")}]</span>
          }
          if (rawHref.startsWith("cite://")) {
            const indices = rawHref
              .slice(7)
              .split(",")
              .map((s) => Number(s.trim()))
              .filter((n) => Number.isFinite(n) && n >= 1)
            const matched = indices
              .map((n) => currentSources.find((s) => s.index === n))
              .filter((s): s is CitationSource => Boolean(s))
            if (matched.length > 0) {
              return (
                <InlineCitationPill
                  sources={matched}
                  onOpenFile={(p) => onOpenFileRef.current?.(p)}
                />
              )
            }
            return <span>[{indices.join(", ")}]</span>
          }

          if (rawHref.startsWith("ghref://")) {
            const ghRef = parseGitHubInternalHref(rawHref)
            if (ghRef) {
              return <GitHubRefPill reference={ghRef} label={flattenChildrenText(children).trim()} />
            }
          }

          const linkText = flattenChildrenText(children).trim()
          const rawEndpoint = extractRawFilePathFromUrl(rawHref)
          if (rawEndpoint) {
            const parsed = parseFileRef(rawEndpoint.path)
            const wantsDownload = rawEndpoint.download || isDownloadIntentLinkText(linkText)
            return (
              <a
                href={rawHref}
                title={parsed.path}
                onClick={(e) => {
                  e.preventDefault()
                  if (onOpenFileRef.current) {
                    onOpenFileRef.current(parsed.path, {
                      startLine: parsed.startLine,
                      endLine: parsed.endLine,
                      preferDownload: wantsDownload,
                    })
                  } else if (wantsDownload) {
                    void downloadFileUrl(rawHref, parsed.basename)
                  } else {
                    void openExternalUrl(rawHref)
                  }
                }}
                className="inline-flex items-center gap-1 rounded-md px-1 py-0.5 align-baseline font-medium text-blue-600 no-underline transition-colors hover:bg-blue-50/90 hover:text-blue-700 hover:underline dark:text-blue-400 dark:hover:bg-blue-500/16 dark:hover:text-blue-300"
              >
                <WorkspaceFileIcon fileName={parsed.basename} className="h-3.5 w-3.5 shrink-0 translate-y-[0.5px]" />
                <span>{children}</span>
              </a>
            )
          }

          const isExternal = /^https?:\/\//i.test(rawHref)
          if (isExternal) {
            const ghUrlRef = parseGitHubRefUrl(rawHref)
            if (ghUrlRef) {
              return <GitHubRefPill reference={ghUrlRef} label={linkText} />
            }
            const normalizedHref = rawHref.toLowerCase().replace(/\/+$/, "")
            const matchedSource = currentSources.find(
              (s) => s.url && s.url.toLowerCase().replace(/\/+$/, "") === normalizedHref,
            )
            const isBareOrNumericCitation =
              /^\d+$/.test(linkText) ||
              linkText === rawHref ||
              (matchedSource && linkText.toLowerCase() === matchedSource.domain.toLowerCase())

            if (isBareOrNumericCitation) {
              const fallbackSrc: CitationSource = matchedSource ?? {
                id: `inline-${normalizedHref}`,
                index: 1,
                title: linkText && linkText !== rawHref ? linkText : extractDomain(rawHref),
                url: rawHref,
                domain: extractDomain(rawHref),
                kind: "web",
              }
              return (
                <InlineCitationPill
                  sources={[fallbackSrc]}
                  onOpenFile={(p) => onOpenFileRef.current?.(p)}
                />
              )
            }

            return (
              <a
                href={rawHref}
                target="_blank"
                rel="noopener noreferrer"
                onClick={(e) => {
                  e.preventDefault()
                  void openExternalUrl(rawHref)
                }}
                className="text-blue-600 underline decoration-blue-300/80 underline-offset-2 transition-colors hover:text-blue-700 hover:decoration-blue-500 dark:text-blue-400 dark:decoration-blue-700 dark:hover:text-blue-300"
              >
                {children}
              </a>
            )
          }

          if (isLikelyFileHref(rawHref)) {
            const parsed = parseFileRef(rawHref)
            const wantsDownload = shouldPreferDownloadForFileLink(rawHref, parsed.path, linkText)
            return (
              <a
                href={rawHref}
                title={parsed.lineLabel ? `${parsed.path} ${parsed.lineLabel}` : parsed.path}
                onClick={(e) => {
                  if (onOpenFileRef.current) {
                    e.preventDefault()
                    onOpenFileRef.current(parsed.path, {
                      startLine: parsed.startLine,
                      endLine: parsed.endLine,
                      preferDownload: wantsDownload,
                    })
                  }
                }}
                className="inline-flex items-center gap-1 rounded-md px-1 py-0.5 align-baseline font-medium text-blue-600 no-underline transition-colors hover:bg-blue-50/90 hover:text-blue-700 hover:underline dark:text-blue-400 dark:hover:bg-blue-500/16 dark:hover:text-blue-300"
              >
                <WorkspaceFileIcon fileName={parsed.basename} className="h-3.5 w-3.5 shrink-0 translate-y-[0.5px]" />
                <span>{children}</span>
              </a>
            )
          }

          return (
            <a
              href={rawHref}
              onClick={(e) => {
                if (onOpenFileRef.current && rawHref && !rawHref.startsWith("#") && !rawHref.startsWith("mailto:")) {
                  e.preventDefault()
                  const parsed = parseFileRef(rawHref)
                  onOpenFileRef.current(parsed.path, {
                    startLine: parsed.startLine,
                    endLine: parsed.endLine,
                    preferDownload: shouldPreferDownloadForFileLink(rawHref, parsed.path, linkText),
                  })
                }
              }}
              className="text-blue-600 underline decoration-blue-300/80 underline-offset-2 hover:text-blue-700 dark:hover:text-blue-300 dark:text-blue-400 dark:decoration-blue-700"
            >
              {children}
            </a>
          )
        },
        img({ src, alt }: { src?: string; alt?: string }) {
          const rawSrc = typeof src === "string" ? src : ""
          if (!rawSrc) return null
          const isRemoteOrData =
            rawSrc.startsWith("http://") ||
            rawSrc.startsWith("https://") ||
            rawSrc.startsWith("data:") ||
            rawSrc.startsWith("blob:")
          const resolveFn = resolveImageUrlRef.current
          const resolvedSrc = !isRemoteOrData && resolveFn ? resolveFn(rawSrc) : rawSrc
          const label = alt || rawSrc.split("/").pop() || "image"
          return (
            <MarkdownImageBlock
              resolvedSrc={resolvedSrc}
              rawSrc={rawSrc}
              label={label}
              alt={alt}
              isRemoteOrData={isRemoteOrData}
              onZoom={onImageClickRef.current}
            />
          )
        },
      }),
      [unterminatedFenceLang, kbCitationsKey, wikiContextKey, sourcesRef, resolveImageUrlRef, onOpenFileRef, onImageClickRef],
    )

    return (
      <ReactMarkdown
        remarkPlugins={REMARK_PLUGINS}
        rehypePlugins={REHYPE_PLUGINS}
        urlTransform={customUrlTransform}
        components={components}
      >
        {processedContent}
      </ReactMarkdown>
    )
  },
  (prev, next) =>
    prev.raw === next.raw &&
    prev.isStreamingTail === next.isStreamingTail &&
    prev.sourcesKey === next.sourcesKey &&
    prev.kbCitationsKey === next.kbCitationsKey &&
    prev.wikiContextKey === next.wikiContextKey &&
    prev.defaultRepoKey === next.defaultRepoKey,
)

export const MarkdownRenderer = React.memo(
  function MarkdownRenderer({
    content,
    className,
    sources,
    knowledgeCitations,
    wikiContextKey = "",
    streaming = false,
    resolveImageUrl,
    resolveKnowledgeMediaUrl,
    onOpenKnowledgeCitation,
    onOpenWikiLink,
    resolveWikiCitation,
    onJumpToWikiSource,
    onImageClick,
    onOpenFile,
  }: {
    content: string
    className?: string
    sources?: CitationSource[]
    knowledgeCitations?: KnowledgeCitationItem[]
    wikiContextKey?: string
    streaming?: boolean
    resolveImageUrl?: (src: string) => string
    resolveKnowledgeMediaUrl?: (src: string) => string
    onOpenKnowledgeCitation?: (citation: KnowledgeCitationItem, all: KnowledgeCitationItem[]) => void
    onOpenWikiLink?: (slug: string) => void
    resolveWikiCitation?: (tag: string) => WikiCitationTarget | null
    onJumpToWikiSource?: (target: { documentId: string; citationId?: string; startOffset?: number | null; endOffset?: number | null }) => void
    onImageClick?: (info: { src: string; name: string; path?: string }) => void
    onOpenFile?: (path: string, opts?: { startLine?: number; endLine?: number; preferDownload?: boolean }) => void
  }) {
    const onOpenFileRef = useRef(onOpenFile)
    onOpenFileRef.current = onOpenFile
    const onImageClickRef = useRef(onImageClick)
    onImageClickRef.current = onImageClick
    const resolveImageUrlRef = useRef(resolveImageUrl)
    resolveImageUrlRef.current = resolveImageUrl
    const resolveKbMediaUrlRef = useRef(resolveKnowledgeMediaUrl)
    resolveKbMediaUrlRef.current = resolveKnowledgeMediaUrl
    const onOpenKbCitationRef = useRef(onOpenKnowledgeCitation)
    onOpenKbCitationRef.current = onOpenKnowledgeCitation
    const onOpenWikiLinkRef = useRef(onOpenWikiLink)
    onOpenWikiLinkRef.current = onOpenWikiLink
    const resolveWikiCitationRef = useRef(resolveWikiCitation)
    resolveWikiCitationRef.current = resolveWikiCitation
    const onJumpToWikiSourceRef = useRef(onJumpToWikiSource)
    onJumpToWikiSourceRef.current = onJumpToWikiSource

    const { defaultRepo } = useGitHubPreviewContext()
    const sourceList = sources || []
    const sourcesRef = useRef<CitationSource[]>(sourceList)
    sourcesRef.current = sourceList
    const kbList = knowledgeCitations || []
    const kbCitationsRef = useRef<KnowledgeCitationItem[]>(kbList)
    kbCitationsRef.current = kbList
    const defaultRepoRef = useRef<GitHubWorkspaceRepo | null | undefined>(defaultRepo)
    defaultRepoRef.current = defaultRepo

    const sourcesKey =
      sourceList.length === 0 ? "0" : `${sourceList.length}:${sourceList[sourceList.length - 1]?.id ?? ""}`
    const kbCitationsKey = buildKnowledgeCitationsSignature(kbList)
    const defaultRepoKey = defaultRepo?.fullName ?? ""

    const blocks = useMemo(() => splitMarkdownBlocks(content, streaming), [content, streaming])

    return (
      <div className={cn("ai4j-prose", className)}>
        {blocks.map((block) => (
          <MarkdownBlockItem
            key={block.key}
            raw={block.raw}
            isStreamingTail={streaming && !block.closed}
            sourcesKey={sourcesKey}
            kbCitationsKey={kbCitationsKey}
            wikiContextKey={wikiContextKey}
            defaultRepoKey={defaultRepoKey}
            sourcesRef={sourcesRef}
            kbCitationsRef={kbCitationsRef}
            defaultRepoRef={defaultRepoRef}
            resolveImageUrlRef={resolveImageUrlRef}
            resolveKbMediaUrlRef={resolveKbMediaUrlRef}
            onOpenKbCitationRef={onOpenKbCitationRef}
            onOpenWikiLinkRef={onOpenWikiLinkRef}
            resolveWikiCitationRef={resolveWikiCitationRef}
            onJumpToWikiSourceRef={onJumpToWikiSourceRef}
            onOpenFileRef={onOpenFileRef}
            onImageClickRef={onImageClickRef}
          />
        ))}
      </div>
    )
  },
  (prev, next) =>
    prev.content === next.content &&
    prev.className === next.className &&
    Boolean(prev.streaming) === Boolean(next.streaming) &&
    (prev.wikiContextKey ?? "") === (next.wikiContextKey ?? "") &&
    (prev.sources?.length ?? 0) === (next.sources?.length ?? 0) &&
    buildKnowledgeCitationsSignature(prev.knowledgeCitations) ===
      buildKnowledgeCitationsSignature(next.knowledgeCitations),
)

import { Check, Copy, WrapText } from "lucide-react"
import React, { useMemo, useRef, useState } from "react"
import ReactMarkdown, { defaultUrlTransform } from "react-markdown"
import remarkGfm from "remark-gfm"
import { extractDomain, InlineCitationPill, type CitationSource } from "@/components/ai/CitationBlocks"
import { CitationPeekPopover } from "@/components/ai/CitationPeekPopover"
import { buildKnowledgeCitationsSignature } from "@/lib/knowledgeCitations"
import type { KnowledgeCitationItem } from "@/types/knowledge"
import { GitHubRefPill, useGitHubPreviewContext } from "@/components/ai/GitHubRefCard"
import { MarkdownTableBlock } from "@/components/ai/MarkdownTableBlock"
import { MermaidDiagramBlock } from "@/components/ai/MermaidDiagramBlock"
import { PierreCodeSurface, PierreDiffSurface } from "@/components/ai/PierreCodeViewer"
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

function CodeBlock({
  className,
  children,
  unterminatedFenceLang,
}: {
  className?: string
  children?: React.ReactNode
  unterminatedFenceLang?: string | null
}) {
  const [copied, setCopied] = useState(false)
  const [wrap, setWrap] = useState(false)
  const langMatch = /language-([\w-]+)/.exec(className || "")
  const lang = langMatch?.[1] || ""
  const isBlock = Boolean(langMatch) || String(children ?? "").includes("\n")

  if (!isBlock) {
    return (
      <code className="rounded bg-zinc-100 px-1.5 py-0.5 font-mono text-[12.5px] text-zinc-800 dark:bg-zinc-800/90 dark:text-zinc-200">
        {children}
      </code>
    )
  }

  const extractText = (node: React.ReactNode): string => {
    if (typeof node === "string" || typeof node === "number") return String(node)
    if (Array.isArray(node)) return node.map(extractText).join("")
    if (React.isValidElement<{ children?: React.ReactNode }>(node)) {
      return extractText(node.props.children)
    }
    return ""
  }

  const rawCode = extractText(children).replace(/\n$/, "")
  const lowerLang = lang.toLowerCase()

  if (lowerLang === "mermaid" || lowerLang === "mmd") {
    if (unterminatedFenceLang === "mermaid" || unterminatedFenceLang === "mmd") {
      return (
        <div className="my-2.5 overflow-hidden rounded-xl border border-zinc-200/85 bg-white shadow-[0_1px_2px_rgba(15,23,42,0.02)] dark:border-zinc-800 dark:bg-[#0C0C0E]">
          <div className="flex items-center justify-between border-b border-zinc-200/70 bg-[#FAFAFB] px-3 py-1.5 text-[11px] text-zinc-500 dark:border-zinc-800/80 dark:bg-[#161619] dark:text-zinc-400">
            <span className="inline-flex items-center gap-1.5 font-mono lowercase">
              <span className="h-1.5 w-1.5 animate-pulse rounded-full bg-blue-500" />
              <span>mermaid · 正在生成图表...</span>
            </span>
          </div>
          <pre className="m-0 overflow-x-auto px-3.5 py-3 font-mono text-[12px] leading-relaxed text-zinc-600 dark:text-zinc-300">
            {rawCode}
          </pre>
        </div>
      )
    }
    return <MermaidDiagramBlock source={rawCode} />
  }

  const isDiffBlock = lowerLang === "diff" || lowerLang === "patch"
  const lineCount = rawCode ? rawCode.split("\n").length : 0
  const isShortCommand =
    !isDiffBlock &&
    lineCount <= 3 &&
    (!lowerLang || ["bash", "sh", "shell", "zsh", "ps1", "powershell", "text", "txt", "plaintext"].includes(lowerLang))

  const handleCopy = () => {
    void navigator.clipboard?.writeText(rawCode)
    setCopied(true)
    setTimeout(() => setCopied(false), 1600)
  }

  return (
    <div className="my-2.5 overflow-hidden rounded-xl border border-zinc-200/85 bg-white shadow-[0_1px_2px_rgba(15,23,42,0.02)] dark:border-zinc-800 dark:bg-[#0C0C0E]">
      <div className="flex items-center justify-between border-b border-zinc-200/70 bg-[#FAFAFB] px-3 py-1.5 text-[11px] text-zinc-500 dark:border-zinc-800/80 dark:bg-[#161619] dark:text-zinc-400">
        <span className="inline-flex items-center gap-1.5 font-mono lowercase">
          <WorkspaceFileIcon lang={lowerLang || "text"} className="h-3.5 w-3.5" />
          <span>{lang || "code"}</span>
        </span>
        <div className="flex items-center gap-1">
          <button
            type="button"
            onClick={() => setWrap((v) => !v)}
            title={wrap ? "取消自动换行" : "切换自动换行"}
            className={cn(
              "inline-flex items-center justify-center rounded p-1 transition-colors cursor-pointer",
              wrap
                ? "bg-zinc-200/80 text-zinc-800 dark:bg-zinc-800 dark:text-zinc-100"
                : "text-zinc-400 hover:bg-zinc-200/70 hover:text-zinc-800 dark:hover:bg-zinc-800 dark:hover:text-zinc-200",
            )}
          >
            <WrapText className="h-3 w-3" />
          </button>
          <button
            type="button"
            onClick={handleCopy}
            className="inline-flex items-center gap-1 rounded px-1.5 py-0.5 text-[11px] text-zinc-500 transition-colors hover:bg-zinc-200/70 hover:text-zinc-800 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
          >
            {copied ? <Check className="h-3 w-3 text-emerald-600" /> : <Copy className="h-3 w-3" />}
            <span>{copied ? "已复制" : "复制"}</span>
          </button>
        </div>
      </div>
      {isDiffBlock ? (
        <PierreDiffSurface patch={rawCode} wrap={wrap} />
      ) : (
        <PierreCodeSurface
          code={rawCode}
          lang={lowerLang || "text"}
          showLineNumbers={!isShortCommand}
          wrap={wrap}
        />
      )}
    </div>
  )
}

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

const REMARK_PLUGINS = [remarkGfm]
const customUrlTransform = (url: string) => transformMarkdownUrl(url, defaultUrlTransform)

interface MarkdownBlockItemProps {
  raw: string
  isStreamingTail: boolean
  sourcesKey: string
  kbCitationsKey: string
  defaultRepoKey: string
  sourcesRef: React.RefObject<CitationSource[]>
  kbCitationsRef: React.RefObject<KnowledgeCitationItem[]>
  defaultRepoRef: React.RefObject<GitHubWorkspaceRepo | null | undefined>
  resolveImageUrlRef: React.RefObject<((src: string) => string) | undefined>
  resolveKbMediaUrlRef: React.RefObject<((src: string) => string) | undefined>
  onOpenKbCitationRef: React.RefObject<((c: KnowledgeCitationItem, all: KnowledgeCitationItem[]) => void) | undefined>
  onOpenFileRef: React.RefObject<((path: string, opts?: { startLine?: number; endLine?: number; preferDownload?: boolean }) => void) | undefined>
  onImageClickRef: React.RefObject<((info: { src: string; name: string; path?: string }) => void) | undefined>
}

const MarkdownBlockItem = React.memo(
  function MarkdownBlockItem({
    raw,
    isStreamingTail,
    sourcesKey,
    kbCitationsKey,
    defaultRepoKey,
    sourcesRef,
    kbCitationsRef,
    defaultRepoRef,
    resolveImageUrlRef,
    resolveKbMediaUrlRef,
    onOpenKbCitationRef,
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
        table({ children }: { children?: React.ReactNode }) {
          return <MarkdownTableBlock>{children}</MarkdownTableBlock>
        },
        code({ className: codeClass, children }: { className?: string; children?: React.ReactNode }) {
          return (
            <CodeBlock className={codeClass} unterminatedFenceLang={unterminatedFenceLang}>
              {children}
            </CodeBlock>
          )
        },
        a({ href, children }: { href?: string; children?: React.ReactNode }) {
          const currentSources = sourcesRef.current
          const rawHref = typeof href === "string" ? href.trim() : ""
          if (rawHref.startsWith("mark://")) {
            return <Marker variant="amber">{children}</Marker>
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
            <span className="my-2 block">
              <img
                src={resolvedSrc}
                alt={label}
                loading="lazy"
                onClick={() =>
                  onImageClickRef.current?.({
                    src: resolvedSrc,
                    name: label,
                    path: isRemoteOrData ? undefined : rawSrc,
                  })
                }
                className={cn(
                  "max-h-[340px] max-w-full rounded-xl border border-zinc-200/80 object-contain shadow-2xs dark:border-zinc-800",
                  onImageClickRef.current && "cursor-zoom-in transition-transform hover:scale-[1.01]",
                )}
              />
              {alt && (
                <span className="mt-1 block text-[11px] text-zinc-400">{alt}</span>
              )}
            </span>
          )
        },
      }),
      [unterminatedFenceLang, kbCitationsKey, sourcesRef, resolveImageUrlRef, onOpenFileRef, onImageClickRef],
    )

    return (
      <ReactMarkdown
        remarkPlugins={REMARK_PLUGINS}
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
    prev.defaultRepoKey === next.defaultRepoKey,
)

export const MarkdownRenderer = React.memo(
  function MarkdownRenderer({
    content,
    className,
    sources,
    knowledgeCitations,
    streaming = false,
    resolveImageUrl,
    resolveKnowledgeMediaUrl,
    onOpenKnowledgeCitation,
    onImageClick,
    onOpenFile,
  }: {
    content: string
    className?: string
    sources?: CitationSource[]
    knowledgeCitations?: KnowledgeCitationItem[]
    streaming?: boolean
    resolveImageUrl?: (src: string) => string
    resolveKnowledgeMediaUrl?: (src: string) => string
    onOpenKnowledgeCitation?: (citation: KnowledgeCitationItem, all: KnowledgeCitationItem[]) => void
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
            defaultRepoKey={defaultRepoKey}
            sourcesRef={sourcesRef}
            kbCitationsRef={kbCitationsRef}
            defaultRepoRef={defaultRepoRef}
            resolveImageUrlRef={resolveImageUrlRef}
            resolveKbMediaUrlRef={resolveKbMediaUrlRef}
            onOpenKbCitationRef={onOpenKbCitationRef}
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
    (prev.sources?.length ?? 0) === (next.sources?.length ?? 0) &&
    buildKnowledgeCitationsSignature(prev.knowledgeCitations) ===
      buildKnowledgeCitationsSignature(next.knowledgeCitations),
)

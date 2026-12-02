import { ArrowLeftRight, Check, Copy, FileSpreadsheet, MoreVertical, WrapText, X } from "lucide-react"
import React, { useEffect, useMemo, useRef, useState } from "react"
import ReactMarkdown, { defaultUrlTransform } from "react-markdown"
import remarkGfm from "remark-gfm"
import {
  extractDomain,
  InlineCitationPill,
  type CitationSource,
} from "@/components/ai/CitationBlocks"
import { GitHubRefPill, useGitHubPreviewContext } from "@/components/ai/GitHubRefCard"
import { MermaidDiagramBlock } from "@/components/ai/MermaidDiagramBlock"
import { PierreCodeSurface, PierreDiffSurface } from "@/components/ai/PierreCodeViewer"
import { isLikelyFileHref, parseFileRef, WorkspaceFileIcon } from "@/components/ui/file-icon"
import { Marker } from "@/components/ui/marker"
import {
  parseGitHubInternalHref,
  parseGitHubRefUrl,
  rewriteGitHubShorthands,
  type GitHubWorkspaceRepo,
} from "@/lib/githubRefs"
import { cn } from "@/lib/utils"

function extractTableMatrix(tableEl: HTMLTableElement | null): string[][] {
  if (!tableEl) return []
  const rows: string[][] = []
  tableEl.querySelectorAll("tr").forEach((tr) => {
    const cells: string[] = []
    tr.querySelectorAll("th, td").forEach((cell) => {
      cells.push((cell.textContent ?? "").replace(/\s+/g, " ").trim())
    })
    if (cells.length > 0) rows.push(cells)
  })
  return rows
}

function serializeTableAsMarkdown(rows: string[][]): string {
  if (rows.length === 0) return ""
  const colCount = Math.max(...rows.map((r) => r.length))
  const padRow = (r: string[]) =>
    Array.from({ length: colCount }, (_, i) => (r[i] ?? "").replace(/\|/g, "\\|"))
  const header = padRow(rows[0])
  const sep = Array.from({ length: colCount }, () => "---")
  const body = rows.slice(1).map(padRow)
  return [
    `| ${header.join(" | ")} |`,
    `| ${sep.join(" | ")} |`,
    ...body.map((r) => `| ${r.join(" | ")} |`),
  ].join("\n")
}

function serializeTableAsCsv(rows: string[][]): string {
  return rows
    .map((r) =>
      r
        .map((cell) => {
          const escaped = cell.replace(/"/g, '""')
          return /[",\n]/.test(escaped) ? `"${escaped}"` : escaped
        })
        .join(","),
    )
    .join("\n")
}

function MarkdownTableBlock({ children }: { children?: React.ReactNode }) {
  const tableRef = useRef<HTMLTableElement | null>(null)
  const menuRef = useRef<HTMLDivElement | null>(null)
  const [menuOpen, setMenuOpen] = useState(false)
  const [copiedMode, setCopiedMode] = useState<"md" | "csv" | null>(null)
  const [maximized, setMaximized] = useState(false)

  useEffect(() => {
    if (!menuOpen) return
    const onMouseDown = (e: MouseEvent) => {
      if (menuRef.current && !menuRef.current.contains(e.target as Node)) {
        setMenuOpen(false)
      }
    }
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === "Escape") setMenuOpen(false)
    }
    window.addEventListener("mousedown", onMouseDown)
    window.addEventListener("keydown", onKeyDown)
    return () => {
      window.removeEventListener("mousedown", onMouseDown)
      window.removeEventListener("keydown", onKeyDown)
    }
  }, [menuOpen])

  useEffect(() => {
    if (!maximized) return
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === "Escape") setMaximized(false)
    }
    window.addEventListener("keydown", onKeyDown)
    return () => window.removeEventListener("keydown", onKeyDown)
  }, [maximized])

  const handleCopy = (mode: "md" | "csv") => {
    const matrix = extractTableMatrix(tableRef.current)
    const text = mode === "md" ? serializeTableAsMarkdown(matrix) : serializeTableAsCsv(matrix)
    if (text) {
      void navigator.clipboard?.writeText(text)
      setCopiedMode(mode)
      window.setTimeout(() => setCopiedMode(null), 1600)
    }
    setMenuOpen(false)
  }

  return (
    <>
      <div className="group/mdtable relative my-3 overflow-visible rounded-xl border border-zinc-200/85 bg-white shadow-[0_1px_2px_rgba(15,23,42,0.02)] dark:border-zinc-800/90 dark:bg-[#161619]">
        {/* Hover-revealed top-right Table Options trigger (⋮) */}
        <div
          ref={menuRef}
          className={cn(
            "absolute top-1.5 right-1.5 z-20 transition-opacity duration-150",
            menuOpen || copiedMode ? "opacity-100" : "opacity-0 group-hover/mdtable:opacity-100 focus-within:opacity-100",
          )}
        >
          <button
            type="button"
            onClick={() => setMenuOpen((v) => !v)}
            title="表格选项 (Table options)"
            aria-label="表格选项"
            className="flex h-7 w-7 items-center justify-center rounded-full border border-zinc-200/90 bg-white/95 text-zinc-500 shadow-xs backdrop-blur-xs transition-colors hover:border-zinc-300 dark:hover:border-white/[0.16] hover:bg-zinc-50 hover:text-zinc-900 dark:border-zinc-700/80 dark:bg-zinc-900/95 dark:text-zinc-400 dark:hover:bg-zinc-800 dark:hover:text-zinc-100 cursor-pointer"
          >
            {copiedMode ? (
              <Check className="h-3.5 w-3.5 text-emerald-600 dark:text-emerald-400" />
            ) : (
              <MoreVertical className="h-3.5 w-3.5" />
            )}
          </button>

          {menuOpen && (
            <div className="absolute top-8 right-0 z-30 w-44 rounded-xl border border-zinc-200/90 bg-white p-1 text-[12.5px] shadow-xl shadow-zinc-900/10 dark:border-zinc-700/90 dark:bg-[#18181C] dark:shadow-black/50">
              <button
                type="button"
                onClick={() => handleCopy("md")}
                className="flex w-full items-center gap-2 rounded-lg px-2.5 py-1.5 text-left text-zinc-700 transition-colors hover:bg-zinc-100 dark:text-zinc-200 dark:hover:bg-zinc-800 cursor-pointer"
              >
                <Copy className="h-3.5 w-3.5 text-zinc-400" />
                <span>复制为 Markdown</span>
              </button>
              <button
                type="button"
                onClick={() => handleCopy("csv")}
                className="flex w-full items-center gap-2 rounded-lg px-2.5 py-1.5 text-left text-zinc-700 transition-colors hover:bg-zinc-100 dark:text-zinc-200 dark:hover:bg-zinc-800 cursor-pointer"
              >
                <FileSpreadsheet className="h-3.5 w-3.5 text-zinc-400" />
                <span>复制为 CSV</span>
              </button>
              <div className="my-1 h-px bg-zinc-100 dark:bg-zinc-800" />
              <button
                type="button"
                onClick={() => {
                  setMenuOpen(false)
                  setMaximized(true)
                }}
                className="flex w-full items-center gap-2 rounded-lg px-2.5 py-1.5 text-left text-zinc-700 transition-colors hover:bg-zinc-100 dark:text-zinc-200 dark:hover:bg-zinc-800 cursor-pointer"
              >
                <ArrowLeftRight className="h-3.5 w-3.5 text-zinc-400" />
                <span>展开全宽视图</span>
              </button>
            </div>
          )}
        </div>

        <div className="overflow-x-auto rounded-xl">
          <table ref={tableRef}>{children}</table>
        </div>
      </div>

      {/* Maximized Full-Width Table Lightbox */}
      {maximized && (
        <div
          onClick={() => setMaximized(false)}
          className="fixed inset-0 z-50 flex items-center justify-center bg-black/45 p-6 backdrop-blur-[2px]"
        >
          <div
            onClick={(e) => e.stopPropagation()}
            className="flex max-h-[85vh] w-full max-w-[92vw] flex-col overflow-hidden rounded-2xl border border-zinc-200/90 bg-white shadow-2xl dark:border-zinc-800 dark:bg-[#161619]"
          >
            <div className="flex shrink-0 items-center justify-between border-b border-zinc-200/80 bg-[#FAFAFB] px-4 py-2.5 dark:border-zinc-800 dark:bg-[#111113]">
              <span className="text-[12.5px] font-medium text-zinc-700 dark:text-zinc-200">
                表格全宽视图
              </span>
              <div className="flex items-center gap-1.5">
                <button
                  type="button"
                  onClick={() => handleCopy("md")}
                  className="inline-flex items-center gap-1 rounded-lg border border-zinc-200/85 bg-white px-2.5 py-1 text-[11.5px] text-zinc-600 transition-colors hover:bg-zinc-50 hover:text-zinc-900 dark:hover:text-zinc-100 dark:border-zinc-700 dark:bg-zinc-900 dark:text-zinc-300 dark:hover:bg-zinc-800 cursor-pointer"
                >
                  <Copy className="h-3 w-3" />
                  <span>复制 Markdown</span>
                </button>
                <button
                  type="button"
                  onClick={() => handleCopy("csv")}
                  className="inline-flex items-center gap-1 rounded-lg border border-zinc-200/85 bg-white px-2.5 py-1 text-[11.5px] text-zinc-600 transition-colors hover:bg-zinc-50 hover:text-zinc-900 dark:hover:text-zinc-100 dark:border-zinc-700 dark:bg-zinc-900 dark:text-zinc-300 dark:hover:bg-zinc-800 cursor-pointer"
                >
                  <FileSpreadsheet className="h-3 w-3" />
                  <span>复制 CSV</span>
                </button>
                <button
                  type="button"
                  onClick={() => setMaximized(false)}
                  title="关闭 (Esc)"
                  className="ml-1 rounded-lg p-1 text-zinc-400 transition-colors hover:bg-zinc-200/70 hover:text-zinc-800 dark:hover:bg-zinc-800 dark:hover:text-zinc-100 cursor-pointer"
                >
                  <X className="h-4 w-4" />
                </button>
              </div>
            </div>
            <div className="ai4j-prose min-h-0 flex-1 overflow-auto p-4">
              <div className="overflow-x-auto rounded-xl border border-zinc-200/85 dark:border-zinc-800">
                <table>{children}</table>
              </div>
            </div>
          </div>
        </div>
      )}
    </>
  )
}

function CodeBlock({
  className,
  children,
}: {
  className?: string
  children?: React.ReactNode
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
): string {
  if (!markdown) return markdown
  const segments = markdown.split(/(```[\s\S]*?```|`[^`\n]+`)/g)
  return segments
    .map((seg, idx) => {
      if (idx % 2 === 1) return seg // inside code fence or inline code
      let out = seg.replace(
        /(?<!\\)==([^\n=](?:[^\n]*?[^\n=])?)==/g,
        (_m, inner: string) => `[${inner}](mark://amber)`,
      )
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

export const MarkdownRenderer = React.memo(
  function MarkdownRenderer({
    content,
    className,
    sources,
    resolveImageUrl,
    onImageClick,
    onOpenFile,
  }: {
    content: string
    className?: string
    sources?: CitationSource[]
    resolveImageUrl?: (src: string) => string
    onImageClick?: (info: { src: string; name: string; path?: string }) => void
    onOpenFile?: (path: string, opts?: { startLine?: number; endLine?: number }) => void
  }) {
    const onOpenFileRef = useRef(onOpenFile)
    onOpenFileRef.current = onOpenFile
    const onImageClickRef = useRef(onImageClick)
    onImageClickRef.current = onImageClick

    const { defaultRepo } = useGitHubPreviewContext()
    const sourceList = sources || []
    const processedContent = useMemo(
      () => preprocessProseMarkdown(content, sourceList.length, defaultRepo),
      [content, sourceList.length, defaultRepo],
    )

    return (
      <div className={cn("ai4j-prose", className)}>
        <ReactMarkdown
          remarkPlugins={[remarkGfm]}
          urlTransform={(url) => (/^(?:mark|cite|ghref):\/\//i.test(url) ? url : defaultUrlTransform(url))}
          components={{
            pre({ children }) {
              return <>{children}</>
            },
            table({ children }) {
              return <MarkdownTableBlock>{children}</MarkdownTableBlock>
            },
            code({ className: codeClass, children }) {
              return <CodeBlock className={codeClass}>{children}</CodeBlock>
            },
            a({ href, children }) {
              const rawHref = typeof href === "string" ? href.trim() : ""
              if (rawHref.startsWith("mark://")) {
                return <Marker variant="amber">{children}</Marker>
              }
              if (rawHref.startsWith("cite://")) {
                const indices = rawHref
                  .slice(7)
                  .split(",")
                  .map((s) => Number(s.trim()))
                  .filter((n) => Number.isFinite(n) && n >= 1)
                const matched = indices
                  .map((n) => sourceList.find((s) => s.index === n))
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

              const isExternal = /^https?:\/\//i.test(rawHref)
              if (isExternal) {
                const ghUrlRef = parseGitHubRefUrl(rawHref)
                if (ghUrlRef) {
                  return <GitHubRefPill reference={ghUrlRef} label={flattenChildrenText(children).trim()} />
                }
                const normalizedHref = rawHref.toLowerCase().replace(/\/+$/, "")
                const matchedSource = sourceList.find(
                  (s) => s.url && s.url.toLowerCase().replace(/\/+$/, "") === normalizedHref,
                )
                const linkText = flattenChildrenText(children).trim()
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
                    className="text-blue-600 underline decoration-blue-300/80 underline-offset-2 transition-colors hover:text-blue-700 hover:decoration-blue-500 dark:text-blue-400 dark:decoration-blue-700 dark:hover:text-blue-300"
                  >
                    {children}
                  </a>
                )
              }

              if (isLikelyFileHref(rawHref)) {
                const parsed = parseFileRef(rawHref)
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
                      })
                    }
                  }}
                  className="text-blue-600 underline decoration-blue-300/80 underline-offset-2 hover:text-blue-700 dark:hover:text-blue-300 dark:text-blue-400 dark:decoration-blue-700"
                >
                  {children}
                </a>
              )
            },
            img({ src, alt }) {
              const rawSrc = typeof src === "string" ? src : ""
              if (!rawSrc) return null
              const isRemoteOrData =
                rawSrc.startsWith("http://") ||
                rawSrc.startsWith("https://") ||
                rawSrc.startsWith("data:") ||
                rawSrc.startsWith("blob:")
              const resolvedSrc = !isRemoteOrData && resolveImageUrl ? resolveImageUrl(rawSrc) : rawSrc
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
                      onImageClick && "cursor-zoom-in transition-transform hover:scale-[1.01]",
                    )}
                  />
                  {alt && (
                    <span className="mt-1 block text-[11px] text-zinc-400">{alt}</span>
                  )}
                </span>
              )
            },
          }}
        >
          {processedContent}
        </ReactMarkdown>
      </div>
    )
  },
  (prev, next) =>
    prev.content === next.content &&
    prev.className === next.className &&
    (prev.sources?.length ?? 0) === (next.sources?.length ?? 0),
)

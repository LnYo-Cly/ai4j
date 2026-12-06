import {
  AlertCircle,
  AlertTriangle,
  Check,
  ChevronDown,
  ChevronUp,
  Copy,
  Eye,
  ImageOff,
  Info,
  Lightbulb,
  ShieldAlert,
  WrapText,
  X,
} from "lucide-react"
import React, { useState } from "react"
import { createPortal } from "react-dom"
import { useTranslation } from "react-i18next"
import { MermaidDiagramBlock } from "@/components/ai/MermaidDiagramBlock"
import { PierreCodeSurface, PierreDiffSurface } from "@/components/ai/PierreCodeViewer"
import { WorkspaceFileIcon } from "@/components/ui/file-icon"
import { cn } from "@/lib/utils"

const FOLD_LINE_THRESHOLD = 28

function extractNodeText(node: React.ReactNode): string {
  if (typeof node === "string" || typeof node === "number") return String(node)
  if (Array.isArray(node)) return node.map(extractNodeText).join("")
  if (React.isValidElement<{ children?: React.ReactNode }>(node)) {
    return extractNodeText(node.props.children)
  }
  return ""
}

const CALLOUT_STYLES = {
  NOTE: {
    border: "border-[var(--ai4j-accent)]/35",
    bg: "bg-[var(--ai4j-accent-soft)]",
    title: "text-[var(--ai4j-accent)]",
    label: "Note",
    icon: Info,
  },
  TIP: {
    border: "border-emerald-500/35",
    bg: "bg-emerald-500/8",
    title: "text-emerald-600 dark:text-emerald-400",
    label: "Tip",
    icon: Lightbulb,
  },
  IMPORTANT: {
    border: "border-violet-500/35",
    bg: "bg-violet-500/8",
    title: "text-violet-600 dark:text-violet-400",
    label: "Important",
    icon: AlertCircle,
  },
  WARNING: {
    border: "border-amber-500/35",
    bg: "bg-amber-500/10",
    title: "text-amber-700 dark:text-amber-300",
    label: "Warning",
    icon: AlertTriangle,
  },
  CAUTION: {
    border: "border-rose-500/35",
    bg: "bg-rose-500/10",
    title: "text-rose-600 dark:text-rose-400",
    label: "Caution",
    icon: ShieldAlert,
  },
} as const

type CalloutKind = keyof typeof CALLOUT_STYLES

const CALLOUT_MARKER_RE = /^\s*\[!(NOTE|TIP|IMPORTANT|WARNING|CAUTION)\](?:[ \t]*\r?\n|[ \t]+|$)/i

function stripLeadingMarkerFromInlineChildren(node: React.ReactNode): {
  kind: CalloutKind | null
  children: React.ReactNode[]
} {
  const flat = React.Children.toArray(node)
  let firstIdx = -1
  for (let i = 0; i < flat.length; i++) {
    const item = flat[i]
    if (typeof item === "string" && item.trim() === "") continue
    firstIdx = i
    break
  }
  if (firstIdx < 0) return { kind: null, children: flat }
  const first = flat[firstIdx]
  if (typeof first !== "string") return { kind: null, children: flat }

  const match = CALLOUT_MARKER_RE.exec(first)
  if (!match) return { kind: null, children: flat }

  const kind = match[1].toUpperCase() as CalloutKind
  const remainder = first.slice(match[0].length)
  const next: React.ReactNode[] = []
  if (remainder.length > 0) {
    next.push(remainder)
  }
  for (let j = firstIdx + 1; j < flat.length; j++) {
    next.push(flat[j])
  }
  while (next.length > 0) {
    const head = next[0]
    if (typeof head === "string" && head.trim() === "") {
      next.shift()
      continue
    }
    if (React.isValidElement(head) && head.type === "br") {
      next.shift()
      continue
    }
    break
  }
  return { kind, children: next }
}

function stripMarkerFromFirstParagraph(children: React.ReactNode): {
  kind: CalloutKind | null
  rest: React.ReactNode
} {
  const arr = React.Children.toArray(children)
  for (let i = 0; i < arr.length; i++) {
    const child = arr[i]
    if (typeof child === "string" && child.trim() === "") continue
    if (!React.isValidElement<{ children?: React.ReactNode }>(child)) {
      return { kind: null, rest: children }
    }
    const { kind, children: strippedChildren } = stripLeadingMarkerFromInlineChildren(child.props.children)
    if (!kind) return { kind: null, rest: children }
    const nextArr = [...arr]
    if (strippedChildren.length > 0) {
      nextArr[i] = React.cloneElement(child, undefined, ...strippedChildren)
    } else {
      nextArr.splice(i, 1)
    }
    return { kind, rest: nextArr }
  }
  return { kind: null, rest: children }
}

/**
 * Renders GitHub/Obsidian-style Callout Admonitions (`> [!NOTE]`, `[!TIP]`, `[!IMPORTANT]`,
 * `[!WARNING]`, `[!CAUTION]`) while leaving regular blockquotes clean and unstyled.
 */
export function MarkdownBlockquote({ children }: { children?: React.ReactNode }) {
  const { kind, rest } = stripMarkerFromFirstParagraph(children)
  if (!kind) {
    return <blockquote>{children}</blockquote>
  }
  const spec = CALLOUT_STYLES[kind]
  const IconComp = spec.icon
  return (
    <div
      data-callout={kind.toLowerCase()}
      className={cn(
        "my-3 rounded-xl border px-3.5 py-2.5 text-[13px] leading-relaxed",
        spec.border,
        spec.bg,
      )}
    >
      <div className={cn("mb-1 flex items-center gap-1.5 text-[12px] font-semibold", spec.title)}>
        <IconComp className="h-3.5 w-3.5 shrink-0" />
        <span>{spec.label}</span>
      </div>
      <div className="text-[var(--ai4j-text-primary)] [&>p]:my-1 [&>p:last-child]:mb-0">
        {rest}
      </div>
    </div>
  )
}

/**
 * Enhanced Markdown code block with:
 * - Zero-jank streaming fast-path (avoids main-thread Shiki highlighting while fence is open)
 * - Sticky header + line count badge + wrap toggle
 * - Auto-folding for long blocks (> 28 lines)
 * - 1-click sandboxed live preview for `html` / `svg` fences
 */
export function MarkdownCodeBlock({
  className,
  children,
  unterminatedFenceLang,
}: {
  className?: string
  children?: React.ReactNode
  unterminatedFenceLang?: string | null
}) {
  const { t } = useTranslation()
  const [copied, setCopied] = useState(false)
  const [wrap, setWrap] = useState(false)
  const [expanded, setExpanded] = useState(false)
  const [previewOpen, setPreviewOpen] = useState(false)

  const langMatch = /language-([\w-]+)/.exec(className || "")
  const lang = langMatch?.[1] || ""
  const isBlock = Boolean(langMatch) || String(children ?? "").includes("\n")

  if (!isBlock) {
    return (
      <code className="rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 font-mono text-[12.5px] text-[var(--ai4j-text-primary)]">
        {children}
      </code>
    )
  }

  const rawCode = extractNodeText(children).replace(/\n$/, "")
  const lowerLang = lang.toLowerCase()
  const lines = rawCode ? rawCode.split("\n") : []
  const lineCount = lines.length
  const isStreamingThisFence = Boolean(
    unterminatedFenceLang !== null &&
      unterminatedFenceLang !== undefined &&
      unterminatedFenceLang.toLowerCase() === lowerLang,
  )

  if (lowerLang === "mermaid" || lowerLang === "mmd") {
    if (isStreamingThisFence) {
      return (
        <div className="my-2.5 overflow-hidden rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)]">
          <div className="flex items-center justify-between border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-1.5 text-[11px] text-[var(--ai4j-text-muted)]">
            <span className="inline-flex items-center gap-1.5 font-mono lowercase">
              <span className="h-1.5 w-1.5 animate-pulse rounded-full bg-[var(--ai4j-accent)]" />
              <span>mermaid · {lineCount} lines</span>
            </span>
          </div>
          <pre className="m-0 overflow-x-auto px-3.5 py-3 font-mono text-[12px] leading-relaxed text-[var(--ai4j-text-secondary)]">
            {rawCode}
          </pre>
        </div>
      )
    }
    return <MermaidDiagramBlock source={rawCode} />
  }

  const isDiffBlock = lowerLang === "diff" || lowerLang === "patch"
  const isPreviewable = !isStreamingThisFence && (lowerLang === "html" || lowerLang === "htm" || lowerLang === "svg")
  const isShortCommand =
    !isDiffBlock &&
    lineCount <= 3 &&
    (!lowerLang ||
      ["bash", "sh", "shell", "zsh", "ps1", "powershell", "text", "txt", "plaintext"].includes(lowerLang))
  const shouldFold = !isStreamingThisFence && !isDiffBlock && lineCount > FOLD_LINE_THRESHOLD && !expanded
  const displayCode = shouldFold ? lines.slice(0, FOLD_LINE_THRESHOLD).join("\n") : rawCode

  const handleCopy = () => {
    void navigator.clipboard?.writeText(rawCode)
    setCopied(true)
    window.setTimeout(() => setCopied(false), 1600)
  }

  const previewSrcDoc =
    lowerLang === "svg"
      ? `<!doctype html><html><body style="margin:0;display:flex;align-items:center;justify-content:center;min-height:100vh;background:#ffffff;">${rawCode}</body></html>`
      : rawCode

  return (
    <>
      <div className="my-2.5 overflow-hidden rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] shadow-2xs">
        {/* Sticky Code Header */}
        <div className="sticky top-0 z-10 flex items-center justify-between border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-1.5 text-[11px] text-[var(--ai4j-text-muted)]">
          <span className="inline-flex items-center gap-1.5 font-mono lowercase">
            {isStreamingThisFence ? (
              <span className="h-1.5 w-1.5 animate-pulse rounded-full bg-[var(--ai4j-accent)]" />
            ) : (
              <WorkspaceFileIcon lang={lowerLang || "text"} className="h-3.5 w-3.5" />
            )}
            <span>{lang || "code"}</span>
            {lineCount > 1 && (
              <span className="rounded bg-[var(--ai4j-surface-2)] px-1.5 py-[1px] text-[10px] tabular-nums text-[var(--ai4j-text-dim)]">
                {lineCount}L
              </span>
            )}
          </span>
          <div className="flex items-center gap-1">
            {isPreviewable && (
              <button
                type="button"
                data-testid="code-preview-html-btn"
                onClick={() => setPreviewOpen(true)}
                className="inline-flex items-center gap-1 rounded px-1.5 py-0.5 text-[11px] font-medium text-[var(--ai4j-accent)] transition-colors hover:bg-[var(--ai4j-accent-soft)] cursor-pointer"
              >
                <Eye className="h-3 w-3" />
                <span>{t("chatModern.previewHtml")}</span>
              </button>
            )}
            <button
              type="button"
              onClick={() => setWrap((v) => !v)}
              className={cn(
                "inline-flex items-center justify-center rounded p-1 transition-colors cursor-pointer",
                wrap
                  ? "bg-[var(--ai4j-alpha-soft)] text-[var(--ai4j-text-primary)]"
                  : "text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]",
              )}
            >
              <WrapText className="h-3 w-3" />
            </button>
            <button
              type="button"
              onClick={handleCopy}
              className="inline-flex items-center gap-1 rounded px-1.5 py-0.5 text-[11px] text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
            >
              {copied ? <Check className="h-3 w-3 text-emerald-500" /> : <Copy className="h-3 w-3" />}
              <span>{copied ? t("common.copied") : t("common.copy")}</span>
            </button>
          </div>
        </div>

        {/* Streaming fast-path: bypass synchronous Shiki while fence is actively streaming */}
        {isStreamingThisFence ? (
          <pre
            className={cn(
              "m-0 overflow-x-auto px-3.5 py-3 font-mono text-[12.5px] leading-[1.6] text-[var(--ai4j-text-primary)]",
              wrap && "whitespace-pre-wrap break-words",
            )}
          >
            {rawCode}
          </pre>
        ) : isDiffBlock ? (
          <PierreDiffSurface patch={rawCode} wrap={wrap} />
        ) : (
          <div className="relative">
            <PierreCodeSurface
              code={displayCode}
              lang={lowerLang || "text"}
              showLineNumbers={!isShortCommand}
              wrap={wrap}
            />
            {shouldFold && (
              <div className="pointer-events-none absolute inset-x-0 bottom-0 h-10 bg-gradient-to-t from-[var(--ai4j-surface-elevated)] to-transparent" />
            )}
          </div>
        )}

        {!isStreamingThisFence && !isDiffBlock && lineCount > FOLD_LINE_THRESHOLD && (
          <button
            type="button"
            onClick={() => setExpanded((v) => !v)}
            className="flex w-full items-center justify-center gap-1 border-t border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] py-1.5 text-[11px] font-medium text-[var(--ai4j-text-muted)] transition-colors hover:text-[var(--ai4j-text-primary)] cursor-pointer"
          >
            {expanded ? (
              <>
                <ChevronUp className="h-3 w-3" />
                <span>{t("chatModern.collapseLines")}</span>
              </>
            ) : (
              <>
                <ChevronDown className="h-3 w-3" />
                <span>{t("chatModern.expandLines", { count: lineCount })}</span>
              </>
            )}
          </button>
        )}
      </div>

      {previewOpen &&
        typeof document !== "undefined" &&
        createPortal(
          <div
            role="dialog"
            aria-modal="true"
            onClick={() => setPreviewOpen(false)}
            className="fixed inset-0 z-[var(--ai4j-z-lightbox,130)] flex items-center justify-center bg-black/50 p-6 backdrop-blur-[2px]"
          >
            <div
              onClick={(e) => e.stopPropagation()}
              className="flex h-[82vh] w-full max-w-[90vw] flex-col overflow-hidden rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] shadow-2xl"
            >
              <div className="flex items-center justify-between border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-4 py-2.5 text-[12.5px]">
                <span className="font-medium text-[var(--ai4j-text-primary)]">
                  {t("chatModern.previewHtml")} · {lowerLang.toUpperCase()}
                </span>
                <button
                  type="button"
                  onClick={() => setPreviewOpen(false)}
                  className="rounded-lg p-1 text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                >
                  <X className="h-4 w-4" />
                </button>
              </div>
              <iframe
                title="Live HTML Preview"
                sandbox="allow-scripts"
                srcDoc={previewSrcDoc}
                className="min-h-0 flex-1 w-full border-0 bg-white"
              />
            </div>
          </div>,
          document.body,
        )}
    </>
  )
}

/** Graceful Markdown image renderer with broken-image fallback card and URL copy. */
export function MarkdownImageBlock({
  resolvedSrc,
  rawSrc,
  label,
  alt,
  isRemoteOrData,
  onZoom,
}: {
  resolvedSrc: string
  rawSrc: string
  label: string
  alt?: string
  isRemoteOrData: boolean
  onZoom?: (info: { src: string; name: string; path?: string }) => void
}) {
  const { t } = useTranslation()
  const [failed, setFailed] = useState(false)
  const [copied, setCopied] = useState(false)

  if (failed) {
    return (
      <span className="my-2 flex items-center justify-between gap-2 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-3 py-2 text-[12px] text-[var(--ai4j-text-muted)]">
        <span className="inline-flex min-w-0 items-center gap-2">
          <ImageOff className="h-4 w-4 shrink-0 text-[var(--ai4j-text-dim)]" />
          <span className="truncate">{t("chatModern.imageLoadError")}: {label}</span>
        </span>
        <button
          type="button"
          onClick={() => {
            void navigator.clipboard?.writeText(resolvedSrc)
            setCopied(true)
            window.setTimeout(() => setCopied(false), 1500)
          }}
          className="shrink-0 rounded-md px-2 py-0.5 text-[11px] font-medium text-[var(--ai4j-accent)] hover:bg-[var(--ai4j-accent-soft)] cursor-pointer"
        >
          {copied ? t("common.copied") : t("chatModern.copyImageUrl")}
        </button>
      </span>
    )
  }

  return (
    <span className="my-2 block">
      <img
        src={resolvedSrc}
        alt={label}
        loading="lazy"
        onError={() => setFailed(true)}
        onClick={() =>
          onZoom?.({
            src: resolvedSrc,
            name: label,
            path: isRemoteOrData ? undefined : rawSrc,
          })
        }
        className={cn(
          "max-h-[340px] max-w-full rounded-xl border border-[var(--ai4j-border-default)] object-contain shadow-2xs",
          onZoom && "cursor-zoom-in transition-transform hover:scale-[1.01]",
        )}
      />
      {alt && <span className="mt-1 block text-[11px] text-[var(--ai4j-text-dim)]">{alt}</span>}
    </span>
  )
}

import {
  AlertCircle, AlertTriangle, Check, ChevronDown, ChevronUp, Copy, Eye, ImageOff, Info, Lightbulb, ShieldAlert, WrapText,
} from "lucide-react"
import React, { lazy, Suspense, useState } from "react"
import { useTranslation } from "react-i18next"
import { PierreCodeSurface, PierreDiffSurface } from "@/components/ai/PierreCodeViewer"
import { extractNodeText, LightboxPortal, useCopyAction } from "@/components/ai/markdown/markdownUiPrimitives"
import { WorkspaceFileIcon } from "@/components/ui/file-icon"
import { cn } from "@/lib/utils"

const LazyMermaidDiagramBlock = lazy(() =>
  import("@/components/ai/MermaidDiagramBlock").then((m) => ({ default: m.MermaidDiagramBlock })),
)

const FOLD_LINE_THRESHOLD = 28
const CALLOUT_MARKER_RE = /^\s*\[!(NOTE|TIP|IMPORTANT|WARNING|CAUTION)\](?:[ \t]*\r?\n|[ \t]+|$)/i
const SHORT_CMD_LANGS = new Set(["bash", "sh", "shell", "zsh", "ps1", "powershell", "text", "txt", "plaintext"])
const CALLOUT_STYLES = {
  NOTE: { border: "border-[var(--ai4j-accent)]/35", bg: "bg-[var(--ai4j-accent-soft)]", title: "text-[var(--ai4j-accent)]", label: "Note", icon: Info },
  TIP: { border: "border-emerald-500/35", bg: "bg-emerald-500/8", title: "text-emerald-600 dark:text-emerald-400", label: "Tip", icon: Lightbulb },
  IMPORTANT: { border: "border-violet-500/35", bg: "bg-violet-500/8", title: "text-violet-600 dark:text-violet-400", label: "Important", icon: AlertCircle },
  WARNING: { border: "border-amber-500/35", bg: "bg-amber-500/10", title: "text-amber-700 dark:text-amber-300", label: "Warning", icon: AlertTriangle },
  CAUTION: { border: "border-rose-500/35", bg: "bg-rose-500/10", title: "text-rose-600 dark:text-rose-400", label: "Caution", icon: ShieldAlert },
} as const
type CalloutKind = keyof typeof CALLOUT_STYLES

function isBlankText(node: React.ReactNode): boolean {
  return typeof node === "string" && node.trim() === ""
}

function stripMarkerFromFirstParagraph(children: React.ReactNode): { kind: CalloutKind | null; rest: React.ReactNode } {
  const arr = React.Children.toArray(children)
  const i = arr.findIndex((c) => !isBlankText(c))
  if (i < 0 || !React.isValidElement<{ children?: React.ReactNode }>(arr[i])) return { kind: null, rest: children }
  const firstEl = arr[i] as React.ReactElement<{ children?: React.ReactNode }>
  const flat = React.Children.toArray(firstEl.props.children)
  const firstIdx = flat.findIndex((c) => !isBlankText(c))
  if (firstIdx < 0 || typeof flat[firstIdx] !== "string") return { kind: null, rest: children }
  const first = flat[firstIdx] as string
  const match = CALLOUT_MARKER_RE.exec(first)
  if (!match) return { kind: null, rest: children }
  const kind = match[1].toUpperCase() as CalloutKind
  const remainder = first.slice(match[0].length)
  const next = [...(remainder ? [remainder] : []), ...flat.slice(firstIdx + 1)]
  while (next.length > 0 && (isBlankText(next[0]) || (React.isValidElement(next[0]) && next[0].type === "br"))) next.shift()
  const nextArr = [...arr]
  if (next.length > 0) nextArr[i] = React.cloneElement(firstEl, undefined, ...next)
  else nextArr.splice(i, 1)
  return { kind, rest: nextArr }
}

export function MarkdownBlockquote({ children }: { children?: React.ReactNode }) {
  const { kind, rest } = stripMarkerFromFirstParagraph(children)
  if (!kind) return <blockquote>{children}</blockquote>
  const { border, bg, title, label, icon: IconComp } = CALLOUT_STYLES[kind]
  return (
    <div data-callout={kind.toLowerCase()} className={cn("my-3 rounded-xl border px-3.5 py-2.5 text-[14px] leading-relaxed", border, bg)}>
      <div className={cn("mb-1 flex items-center gap-1.5 text-[12px] font-semibold", title)}>
        <IconComp className="h-3.5 w-3.5 shrink-0" /><span>{label}</span>
      </div>
      <div className="text-[var(--ai4j-text-primary)] [&>p]:my-1 [&>p:last-child]:mb-0">{rest}</div>
    </div>
  )
}

export function MarkdownCodeBlock({
  className, children, unterminatedFenceLang,
}: {
  className?: string; children?: React.ReactNode; unterminatedFenceLang?: string | null
}) {
  const { t } = useTranslation()
  const [copied, copyText] = useCopyAction()
  const [wrap, setWrap] = useState(false)
  const [expanded, setExpanded] = useState(false)
  const [previewOpen, setPreviewOpen] = useState(false)

  const langMatch = /language-([\w-]+)/.exec(className || "")
  const lang = langMatch?.[1] || ""
  if (!langMatch && !String(children ?? "").includes("\n")) {
    return <code className="rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 font-mono text-[12px] text-[var(--ai4j-text-primary)]">{children}</code>
  }

  const rawCode = extractNodeText(children).replace(/\n$/, "")
  const lowerLang = lang.toLowerCase()
  const lines = rawCode ? rawCode.split("\n") : []
  const lineCount = lines.length
  const isStreaming = unterminatedFenceLang != null && unterminatedFenceLang.toLowerCase() === lowerLang

  if (lowerLang === "mermaid" || lowerLang === "mmd") {
    if (!isStreaming) {
      return (
        <Suspense
          fallback={
            <div className="my-2.5 overflow-hidden rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)]">
              <div className="flex items-center gap-1.5 border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-1.5 text-xs text-[var(--ai4j-text-muted)]">
                <span className="font-mono lowercase">mermaid</span>
                {lineCount > 1 && <span className="normal-case tabular-nums text-[var(--ai4j-text-dim)]">{t("chatModern.codeLineCount", { count: lineCount })}</span>}
              </div>
              <pre className="m-0 overflow-x-auto px-3.5 py-3 font-mono text-[12px] leading-relaxed text-[var(--ai4j-text-secondary)]">{rawCode}</pre>
            </div>
          }
        >
          <LazyMermaidDiagramBlock source={rawCode} />
        </Suspense>
      )
    }
    return (
      <div className="my-2.5 overflow-hidden rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)]">
        <div className="flex items-center justify-between border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-1.5 text-xs text-[var(--ai4j-text-muted)]">
          <span className="inline-flex items-center gap-1.5">
            <span className="h-1.5 w-1.5 animate-pulse rounded-full bg-[var(--ai4j-accent)]" />
            <span className="font-mono lowercase">mermaid</span>
            {lineCount > 1 && <span className="normal-case tabular-nums text-[var(--ai4j-text-dim)]">{t("chatModern.codeLineCount", { count: lineCount })}</span>}
          </span>
        </div>
        <pre className="m-0 overflow-x-auto px-3.5 py-3 font-mono text-[12px] leading-relaxed text-[var(--ai4j-text-secondary)]">{rawCode}</pre>
      </div>
    )
  }

  const isDiffBlock = lowerLang === "diff" || lowerLang === "patch"
  const isPreviewable = !isStreaming && (lowerLang === "html" || lowerLang === "htm" || lowerLang === "svg")
  const isShortCommand = !isDiffBlock && lineCount <= 3 && (!lowerLang || SHORT_CMD_LANGS.has(lowerLang))
  const canFold = !isStreaming && !isDiffBlock && lineCount > FOLD_LINE_THRESHOLD
  const shouldFold = canFold && !expanded
  const displayCode = shouldFold ? lines.slice(0, FOLD_LINE_THRESHOLD).join("\n") : rawCode
  const previewSrcDoc = lowerLang === "svg"
    ? `<!doctype html><html><body style="margin:0;display:flex;align-items:center;justify-content:center;min-height:100vh;background:#ffffff;">${rawCode}</body></html>`
    : rawCode

  return (
    <>
      <div className="my-2.5 overflow-hidden rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] shadow-2xs">
        <div className="sticky top-0 z-10 flex items-center justify-between border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-1.5 text-xs text-[var(--ai4j-text-muted)]">
          <span className="inline-flex items-center gap-1.5">
            {isStreaming ? <span className="h-1.5 w-1.5 animate-pulse rounded-full bg-[var(--ai4j-accent)]" /> : <WorkspaceFileIcon lang={lowerLang || "text"} className="h-3.5 w-3.5" />}
            <span data-testid="code-block-lang" className="font-mono lowercase">{lang || "code"}</span>
            {lineCount > 1 && (
              <span
                data-testid="code-block-line-count"
                className="rounded bg-[var(--ai4j-surface-2)] px-1.5 py-[1px] font-sans text-xs normal-case tabular-nums text-[var(--ai4j-text-dim)]"
              >
                {t("chatModern.codeLineCount", { count: lineCount })}
              </span>
            )}
          </span>
          <div className="flex items-center gap-1">
            {isPreviewable && (
              <button type="button" data-testid="code-preview-html-btn" onClick={() => setPreviewOpen(true)} className="inline-flex items-center gap-1 rounded px-1.5 py-0.5 text-[12px] font-medium text-[var(--ai4j-accent)] transition-colors hover:bg-[var(--ai4j-accent-soft)] cursor-pointer">
                <Eye className="h-3 w-3" /><span>{t("chatModern.previewHtml")}</span>
              </button>
            )}
            <button type="button" onClick={() => setWrap((v) => !v)} className={cn("inline-flex items-center justify-center rounded p-1 transition-colors cursor-pointer", wrap ? "bg-[var(--ai4j-alpha-soft)] text-[var(--ai4j-text-primary)]" : "text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]")}>
              <WrapText className="h-3 w-3" />
            </button>
            <button type="button" onClick={() => copyText(rawCode)} className="inline-flex items-center gap-1 rounded px-1.5 py-0.5 text-[12px] text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)] cursor-pointer">
              {copied ? <Check className="h-3 w-3 text-emerald-500" /> : <Copy className="h-3 w-3" />}
              <span>{copied ? t("common.copied") : t("common.copy")}</span>
            </button>
          </div>
        </div>

        {isStreaming ? (
          <pre className={cn("m-0 overflow-x-auto px-3.5 py-3 font-mono text-[12px] leading-[1.6] text-[var(--ai4j-text-primary)]", wrap && "whitespace-pre-wrap break-words")}>{rawCode}</pre>
        ) : isDiffBlock ? (
          <PierreDiffSurface patch={rawCode} wrap={wrap} />
        ) : (
          <div className="relative">
            <PierreCodeSurface code={displayCode} lang={lowerLang || "text"} showLineNumbers={!isShortCommand} wrap={wrap} />
            {shouldFold && <div className="pointer-events-none absolute inset-x-0 bottom-0 h-10 bg-gradient-to-t from-[var(--ai4j-surface-elevated)] to-transparent" />}
          </div>
        )}

        {canFold && (
          <button type="button" onClick={() => setExpanded((v) => !v)} className="flex w-full items-center justify-center gap-1 border-t border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] py-1.5 text-[12px] font-medium text-[var(--ai4j-text-muted)] transition-colors hover:text-[var(--ai4j-text-primary)] cursor-pointer">
            {expanded ? <ChevronUp className="h-3 w-3" /> : <ChevronDown className="h-3 w-3" />}
            <span>{expanded ? t("chatModern.collapseLines") : t("chatModern.expandLines", { count: lineCount })}</span>
          </button>
        )}
      </div>

      {previewOpen && (
        <LightboxPortal onClose={() => setPreviewOpen(false)} title={`${t("chatModern.previewHtml")} ${lowerLang.toUpperCase()}`} panelClassName="h-[82vh] max-w-[90vw]">
          <iframe title="Live HTML Preview" sandbox="allow-scripts" srcDoc={previewSrcDoc} className="min-h-0 flex-1 w-full border-0 bg-white" />
        </LightboxPortal>
      )}
    </>
  )
}

export function MarkdownImageBlock({
  resolvedSrc, rawSrc, label, alt, isRemoteOrData, onZoom,
}: {
  resolvedSrc: string; rawSrc: string; label: string; alt?: string; isRemoteOrData: boolean
  onZoom?: (info: { src: string; name: string; path?: string }) => void
}) {
  const { t } = useTranslation()
  const [failed, setFailed] = useState(false)
  const [copied, copyUrl] = useCopyAction(1500)
  if (failed) {
    return (
      <span className="my-2 flex items-center justify-between gap-2 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-3 py-2 text-[12px] text-[var(--ai4j-text-muted)]">
        <span className="inline-flex min-w-0 items-center gap-2">
          <ImageOff className="h-4 w-4 shrink-0 text-[var(--ai4j-text-dim)]" />
          <span className="truncate">{t("chatModern.imageLoadError")}: {label}</span>
        </span>
        <button type="button" onClick={() => copyUrl(resolvedSrc)} className="shrink-0 rounded-md px-2 py-0.5 text-[12px] font-medium text-[var(--ai4j-accent)] hover:bg-[var(--ai4j-accent-soft)] cursor-pointer">
          {copied ? t("common.copied") : t("chatModern.copyImageUrl")}
        </button>
      </span>
    )
  }
  return (
    <span className="my-2 block">
      <img
        src={resolvedSrc} alt={label} loading="lazy" onError={() => setFailed(true)}
        onClick={() => onZoom?.({ src: resolvedSrc, name: label, path: isRemoteOrData ? undefined : rawSrc })}
        className={cn("max-h-[340px] max-w-full rounded-xl border border-[var(--ai4j-border-default)] object-contain shadow-2xs", onZoom && "cursor-zoom-in transition-transform hover:scale-[1.01]")}
      />
      {alt && <span className="mt-1 block text-[12px] text-[var(--ai4j-text-dim)]">{alt}</span>}
    </span>
  )
}

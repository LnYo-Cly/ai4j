import {
  AlertCircle,
  AlertTriangle,
  BookOpen,
  Check,
  CheckCircle2,
  Code2,
  Copy,
  ExternalLink,
  Info,
} from "lucide-react"
import { type ReactNode, useState } from "react"
import type { A2uiComponent } from "@/a2ui/types"
import type { A2uiRenderContext } from "@/components/a2ui/basicCatalog"
import { Badge } from "@/components/ui/badge"
import { isSafeA2uiUrl, resolveDynamicValue } from "@/lib/a2uiStore"
import { cn } from "@/lib/utils"

function asString(val: unknown, fallback = ""): string {
  if (val === undefined || val === null) return fallback
  return String(val)
}

function resolveProp(comp: A2uiComponent, key: string, ctx: A2uiRenderContext): unknown {
  return resolveDynamicValue(comp[key], ctx.surface.dataModel)
}

function CodePreviewBlock({
  filename,
  language,
  code,
}: {
  filename: string
  language: string
  code: string
}) {
  const [copied, setCopied] = useState(false)
  const handleCopy = () => {
    void navigator.clipboard?.writeText(code).then(() => {
      setCopied(true)
      window.setTimeout(() => setCopied(false), 1500)
    })
  }
  return (
    <div className="overflow-hidden rounded-xl border border-zinc-200/85 bg-zinc-950 text-zinc-100 dark:border-zinc-800">
      <div className="flex items-center justify-between gap-2 border-b border-zinc-800 bg-zinc-900/90 px-3 py-1.5 text-[11.5px]">
        <div className="flex min-w-0 items-center gap-1.5">
          <Code2 className="h-3.5 w-3.5 shrink-0 text-zinc-400" />
          <span className="truncate font-mono text-zinc-200">{filename || "snippet"}</span>
          {language && (
            <span className="rounded bg-zinc-800 px-1.5 py-0.5 font-mono text-[10px] text-zinc-400">
              {language}
            </span>
          )}
        </div>
        <button
          type="button"
          onClick={handleCopy}
          className="inline-flex items-center gap-1 rounded px-1.5 py-0.5 text-[11px] text-zinc-400 hover:bg-zinc-800 hover:text-zinc-100 cursor-pointer"
        >
          {copied ? <Check className="h-3 w-3 text-emerald-400" /> : <Copy className="h-3 w-3" />}
          <span>{copied ? "Copied" : "Copy"}</span>
        </button>
      </div>
      <pre className="max-h-72 overflow-auto p-3 font-mono text-[12px] leading-relaxed text-zinc-100">
        <code>{code}</code>
      </pre>
    </div>
  )
}

/**
 * Renders AI4J Studio Catalog extensions (`https://ai4j.io/a2ui/v1_0/studio_catalog.json`).
 * Returns `undefined` when `comp.component` is not in the Studio Catalog.
 */
export function renderStudioComponent(
  comp: A2uiComponent,
  ctx: A2uiRenderContext,
): ReactNode | undefined {
  switch (comp.component) {
    case "RagCitationCard": {
      const citationId = asString(resolveProp(comp, "citationId", ctx))
      const sourceTitle = asString(
        resolveProp(comp, "sourceTitle", ctx) ?? resolveProp(comp, "sourceName", ctx),
        "Source",
      )
      const sectionTitle = asString(resolveProp(comp, "sectionTitle", ctx))
      const rawScore = resolveProp(comp, "score", ctx)
      const scoreText =
        typeof rawScore === "number" && !Number.isNaN(rawScore) ? rawScore.toFixed(2) : asString(rawScore)
      const snippet = asString(resolveProp(comp, "snippet", ctx))
      const sourcePath = asString(resolveProp(comp, "sourcePath", ctx))
      const sourceUri = asString(resolveProp(comp, "sourceUri", ctx))
      const safeExternalUrl = isSafeA2uiUrl(sourceUri) ? sourceUri : ""

      return (
        <div className="rounded-xl border border-zinc-200/85 bg-zinc-50/75 p-3 dark:border-zinc-800 dark:bg-zinc-900/60">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <div className="flex min-w-0 items-center gap-1.5">
              <BookOpen className="h-3.5 w-3.5 shrink-0 text-blue-500" />
              {citationId && (
                <Badge variant="blue" className="px-1.5 py-0 font-mono text-[10px]">
                  {citationId}
                </Badge>
              )}
              <span className="truncate text-[12.5px] font-semibold text-zinc-800 dark:text-zinc-100">
                {sourceTitle}
              </span>
              {sectionTitle && (
                <span className="truncate text-[11px] text-zinc-500 dark:text-zinc-400">
                  · {sectionTitle}
                </span>
              )}
              {scoreText && (
                <span className="rounded bg-zinc-200/70 px-1.5 py-0.5 font-mono text-[10px] text-zinc-600 dark:bg-zinc-800 dark:text-zinc-300">
                  {scoreText}
                </span>
              )}
            </div>
            <div className="flex items-center gap-1.5">
              {sourcePath && ctx.onOpenFile && (
                <button
                  type="button"
                  onClick={() => ctx.onOpenFile?.(sourcePath)}
                  className="rounded-md px-1.5 py-0.5 font-mono text-[11px] text-blue-600 hover:bg-blue-50 dark:text-blue-400 dark:hover:bg-blue-500/15 cursor-pointer"
                >
                  {sourcePath}
                </button>
              )}
              {safeExternalUrl && (
                <a
                  href={safeExternalUrl}
                  target="_blank"
                  rel="noreferrer noopener"
                  className="inline-flex items-center gap-1 text-[11px] text-blue-600 hover:underline dark:text-blue-400"
                >
                  <span>Open</span>
                  <ExternalLink className="h-3 w-3" />
                </a>
              )}
            </div>
          </div>
          {snippet && (
            <p className="mt-1.5 text-[12px] leading-relaxed text-zinc-600 dark:text-zinc-300">
              {snippet}
            </p>
          )}
        </div>
      )
    }

    case "FormStatusBanner": {
      const tone = asString(resolveProp(comp, "tone", ctx), "info").toLowerCase()
      const message = asString(resolveProp(comp, "message", ctx))
      const toneClasses =
        tone === "success"
          ? "border-emerald-200 bg-emerald-50/80 text-emerald-800 dark:border-emerald-900/70 dark:bg-emerald-950/35 dark:text-emerald-300"
          : tone === "warning"
            ? "border-amber-200 bg-amber-50/80 text-amber-800 dark:border-amber-900/70 dark:bg-amber-950/35 dark:text-amber-300"
            : tone === "error"
              ? "border-rose-200 bg-rose-50/80 text-rose-800 dark:border-rose-900/70 dark:bg-rose-950/35 dark:text-rose-300"
              : "border-blue-200 bg-blue-50/80 text-blue-800 dark:border-blue-900/70 dark:bg-blue-950/35 dark:text-blue-300"
      const IconComp =
        tone === "success"
          ? CheckCircle2
          : tone === "warning"
            ? AlertTriangle
            : tone === "error"
              ? AlertCircle
              : Info

      return (
        <div className={cn("flex items-start gap-2 rounded-xl border px-3 py-2 text-[12px]", toneClasses)}>
          <IconComp className="mt-0.5 h-3.5 w-3.5 shrink-0" />
          <span className="leading-snug">{message}</span>
        </div>
      )
    }

    case "KeyValueMetric": {
      const label = asString(resolveProp(comp, "label", ctx), "Metric")
      const value = asString(resolveProp(comp, "value", ctx), "-")
      const delta = asString(resolveProp(comp, "delta", ctx) ?? resolveProp(comp, "hint", ctx))
      return (
        <div className="rounded-xl border border-zinc-200/80 bg-zinc-50/60 px-3 py-2.5 dark:border-zinc-800 dark:bg-zinc-900/60">
          <div className="text-[11px] font-medium text-zinc-500 dark:text-zinc-400">{label}</div>
          <div className="mt-0.5 flex items-baseline gap-2">
            <span className="font-mono text-[16px] font-semibold text-zinc-900 dark:text-zinc-100">{value}</span>
            {delta && <span className="text-[11px] text-emerald-600 dark:text-emerald-400">{delta}</span>}
          </div>
        </div>
      )
    }

    case "CodePreviewCard": {
      const title = asString(
        resolveProp(comp, "title", ctx) ??
          resolveProp(comp, "path", ctx) ??
          resolveProp(comp, "filename", ctx),
        "snippet",
      )
      const language = asString(resolveProp(comp, "language", ctx))
      const code = asString(resolveProp(comp, "code", ctx))
      return <CodePreviewBlock filename={title} language={language} code={code} />
    }

    default:
      return undefined
  }
}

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
import { useTranslation } from "react-i18next"
import type { A2uiComponent } from "@/a2ui/types"
import type { A2uiRenderContext } from "@/components/a2ui/basicCatalog"
import { PierreCodeSurface } from "@/components/ai/PierreCodeViewer"
import { renderStudioDataWidget } from "@/components/a2ui/studioDataWidgets"
import { isSafeA2uiUrl, resolveDynamicValue } from "@/lib/a2uiStore"
import { cn } from "@/lib/utils"

function asString(val: unknown, fallback = ""): string {
  if (val === undefined || val === null) return fallback
  return String(val)
}

function resolveProp(comp: A2uiComponent, key: string, ctx: A2uiRenderContext): unknown {
  return resolveDynamicValue(comp[key], ctx.surface.dataModel)
}

function resolveMetricTone(toneRaw: string, deltaExplicit: string): {
  dotClass: string
  detailClass: string
  toneKey: string
} {
  const tone = toneRaw.trim().toLowerCase()
  if (tone === "success" || tone === "positive" || tone === "ok" || tone === "pass") {
    return {
      dotClass: "bg-[var(--ai4j-success)]",
      detailClass: "text-[var(--ai4j-success)]",
      toneKey: "success",
    }
  }
  if (tone === "warning" || tone === "warn") {
    return {
      dotClass: "bg-[var(--ai4j-warning)]",
      detailClass: "text-[var(--ai4j-warning)]",
      toneKey: "warning",
    }
  }
  if (tone === "error" || tone === "danger" || tone === "negative" || tone === "fail") {
    return {
      dotClass: "bg-[var(--ai4j-danger)]",
      detailClass: "text-[var(--ai4j-danger)]",
      toneKey: "error",
    }
  }
  if (tone === "accent" || tone === "info") {
    return {
      dotClass: "bg-[var(--ai4j-accent)]",
      detailClass: "text-[var(--ai4j-accent)]",
      toneKey: "accent",
    }
  }
  if (!tone && deltaExplicit) {
    if (deltaExplicit.startsWith("+")) {
      return {
        dotClass: "",
        detailClass: "text-[var(--ai4j-success)]",
        toneKey: "delta-positive",
      }
    }
    if (deltaExplicit.startsWith("-")) {
      return {
        dotClass: "",
        detailClass: "text-[var(--ai4j-danger)]",
        toneKey: "delta-negative",
      }
    }
  }
  return {
    dotClass: "",
    detailClass: "text-[var(--ai4j-text-muted)]",
    toneKey: "neutral",
  }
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
  const { t } = useTranslation()
  const [copied, setCopied] = useState(false)
  const handleCopy = () => {
    void navigator.clipboard?.writeText(code).then(() => {
      setCopied(true)
      window.setTimeout(() => setCopied(false), 1500)
    })
  }
  return (
    <div className="overflow-hidden rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-code)]">
      <div className="flex items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-1.5 text-[12px]">
        <div className="flex min-w-0 items-center gap-1.5">
          <Code2 className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
          <span className="truncate font-mono text-[var(--ai4j-text-primary)]">{filename || "snippet"}</span>
          {language && (
            <span className="rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 font-mono text-[12px] text-[var(--ai4j-text-muted)]">
              {language}
            </span>
          )}
        </div>
        <button
          type="button"
          onClick={handleCopy}
          className="inline-flex items-center gap-1 rounded px-1.5 py-0.5 text-[12px] text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
        >
          {copied ? <Check className="h-3 w-3 text-emerald-500" /> : <Copy className="h-3 w-3" />}
          <span>{copied ? t("chatModern.copied") : t("chatModern.copyFullText")}</span>
        </button>
      </div>
      <div className="max-h-72 overflow-auto">
        <PierreCodeSurface
          code={code}
          lang={language || undefined}
          fileName={filename || undefined}
          showLineNumbers
        />
      </div>
    </div>
  )
}

/**
 * Renders AI4J Studio Catalog extensions (`https://ai4j.dev/a2ui/catalogs/studio/v1.0`)
 * with clean, borderless typographic hierarchy rather than stacked mini-cards.
 */
export function renderStudioComponent(
  comp: A2uiComponent,
  ctx: A2uiRenderContext,
): ReactNode | undefined {
  const dataWidget = renderStudioDataWidget(comp, ctx)
  if (dataWidget !== undefined) return dataWidget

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
        <div className="border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] rounded-[var(--ai4j-radius-md)] pl-3 py-0.5">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <div className="flex min-w-0 items-center gap-1.5">
              <BookOpen className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" />
              {citationId && (
                <span className="font-mono text-[12px] font-semibold text-[var(--ai4j-accent)]">
                  [{citationId}]
                </span>
              )}
              <span className="truncate text-[12px] font-semibold text-[var(--ai4j-text-primary)]">
                {sourceTitle}
              </span>
              {sectionTitle && (
                <span className="truncate text-[12px] text-[var(--ai4j-text-muted)]"> {sectionTitle}
                </span>
              )}
              {scoreText && (
                <span className="font-mono text-[12px] tabular-nums text-[var(--ai4j-text-dim)]">
                  {scoreText}
                </span>
              )}
            </div>
            <div className="flex items-center gap-2">
              {sourcePath && ctx.onOpenFile && (
                <button
                  type="button"
                  onClick={() => ctx.onOpenFile?.(sourcePath)}
                  className="font-mono text-[12px] text-[var(--ai4j-accent)] hover:underline cursor-pointer"
                >
                  {sourcePath}
                </button>
              )}
              {safeExternalUrl && (
                <a
                  href={safeExternalUrl}
                  target="_blank"
                  rel="noreferrer noopener"
                  className="inline-flex items-center gap-1 text-[12px] text-[var(--ai4j-accent)] hover:underline"
                >
                  <span>Open</span>
                  <ExternalLink className="h-3 w-3" />
                </a>
              )}
            </div>
          </div>
          {snippet && (
            <p className="mt-1 text-[12px] leading-relaxed text-[var(--ai4j-text-secondary)]">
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
          ? "bg-[var(--ai4j-diff-added-bg)] text-[var(--ai4j-success)]"
          : tone === "warning"
            ? "bg-amber-500/10 text-[var(--ai4j-warning)]"
            : tone === "error" || tone === "danger"
              ? "bg-[var(--ai4j-danger-soft)] text-[var(--ai4j-danger)]"
              : "bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]"
      const IconComp =
        tone === "success"
          ? CheckCircle2
          : tone === "warning"
            ? AlertTriangle
            : tone === "error" || tone === "danger"
              ? AlertCircle
              : Info

      return (
        <div className={cn("flex items-start gap-2 rounded-lg px-3 py-2 text-[12px]", toneClasses)}>
          <IconComp className="mt-0.5 h-3.5 w-3.5 shrink-0" />
          <span className="leading-snug">{message}</span>
        </div>
      )
    }

    case "KeyValueMetric": {
      const label = asString(resolveProp(comp, "label", ctx), "Metric")
      const value = asString(resolveProp(comp, "value", ctx), "-")
      const deltaExplicit = asString(resolveProp(comp, "delta", ctx))
      const hint = asString(resolveProp(comp, "hint", ctx))
      const detail = deltaExplicit || hint
      const toneRaw = asString(resolveProp(comp, "tone", ctx))
      const toneStyle = resolveMetricTone(toneRaw, deltaExplicit)

      return (
        <div data-a2ui-metric-tone={toneStyle.toneKey} className="min-w-0 py-0.5">
          <div className="flex items-center gap-1.5 text-[12px] font-medium text-[var(--ai4j-text-muted)]">
            {toneStyle.dotClass && (
              <span className={cn("h-1.5 w-1.5 shrink-0 rounded-full", toneStyle.dotClass)} />
            )}
            <span className="truncate">{label}</span>
          </div>
          <div className="mt-1 font-mono text-[20px] leading-tight font-semibold tracking-tight tabular-nums text-[var(--ai4j-text-primary)]">
            {value}
          </div>
          {detail && (
            <div className={cn("mt-1 text-[12px] leading-snug break-words", toneStyle.detailClass)}>
              {detail}
            </div>
          )}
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

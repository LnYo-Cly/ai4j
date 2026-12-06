import { ChevronDown, ChevronRight, Code2, Puzzle } from "lucide-react"
import { useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { A2uiSurfaceRenderer } from "@/components/a2ui/A2uiSurfaceRenderer"
import {
  extractPluginA2uiSurface,
  parsePluginArgPills,
  splitPluginOutput,
} from "@/lib/pluginToolParser"
import { cn } from "@/lib/utils"
import type { ChatToolCall } from "@/types"

const NOOP_UPDATE_PATH = () => {}

export interface PluginToolCardProps {
  tool: ChatToolCall
  pluginId?: string
  pluginTool?: string
  onOpenFile?: (
    path: string,
    opts?: { startLine?: number; endLine?: number; diffPatch?: string; preferDiff?: boolean },
  ) => void
}

/** Handles standard plugin A2UI actions (`open_file`) cleanly without coupling to host internals. */
export function dispatchPluginA2uiAction(
  name: string,
  context: Record<string, unknown> | undefined,
  onOpenFile?: PluginToolCardProps["onOpenFile"],
): boolean {
  if (name === "open_file" && typeof context?.path === "string" && context.path.trim()) {
    onOpenFile?.(context.path.trim())
    return Boolean(onOpenFile)
  }
  return false
}

/**
 * Editorial, compact expanded card for `plugin__<id>__<tool>` extension calls:
 * - Distinct `Plugin` badge (never mislabeled as MCP)
 * - Inline parameter pills instead of oversized multi-column grid boxes
 * - Native A2UI surface rendering when plugin output carries an A2UI envelope or supported structured payload
 * - Trailing machine `JSON:` payload tucked behind a quiet collapsible drawer (auto-opened only when JSON is the sole output)
 */
export function PluginToolCard({
  tool,
  pluginId,
  pluginTool,
  onOpenFile,
}: PluginToolCardProps) {
  const { t } = useTranslation()
  const argPills = useMemo(() => parsePluginArgPills(tool.arguments), [tool.arguments])
  const parsedOutput = useMemo(
    () => splitPluginOutput(tool.rawOutput || tool.summary),
    [tool.rawOutput, tool.summary],
  )
  const a2uiResult = useMemo(
    () =>
      extractPluginA2uiSurface({
        toolId: tool.id,
        pluginId,
        pluginTool,
        rawOutput: tool.rawOutput || tool.summary,
      }),
    [tool.id, pluginId, pluginTool, tool.rawOutput, tool.summary],
  )

  const hasPrimaryBody = Boolean(a2uiResult.surface || parsedOutput.cleanText)
  const [showRawJson, setShowRawJson] = useState(!hasPrimaryBody && Boolean(parsedOutput.rawJsonText))
  const [expandedArgKey, setExpandedArgKey] = useState<string | null>(null)

  const handleA2uiAction = (
    _surfaceId: string,
    name: string,
    _sourceComponentId?: string,
    context?: Record<string, unknown>,
  ) => {
    dispatchPluginA2uiAction(name, context, onOpenFile)
  }

  const expandedPill = expandedArgKey
    ? argPills.find((pill) => pill.key === expandedArgKey) || null
    : null

  return (
    <div
      data-plugin-tool-card={pluginId || "plugin"}
      className="overflow-hidden rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] text-[12px]"
    >
      {/* Compact Plugin Header + Inline Argument Pills */}
      <div className="border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]/80 px-3 py-2 space-y-2">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div className="flex min-w-0 items-center gap-1.5">
            <Puzzle className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" />
            <span className="shrink-0 rounded-md bg-[var(--ai4j-accent-soft)] px-1.5 py-0.5 text-[10px] font-semibold tracking-wide text-[var(--ai4j-accent)]">
              {t("tools.pluginBadge")}
            </span>
            <span className="truncate font-mono text-[11.5px] font-medium text-[var(--ai4j-text-primary)]">
              {pluginId && pluginTool ? `${pluginId} / ${pluginTool}` : tool.rawName || tool.verb}
            </span>
          </div>
          {a2uiResult.headerSummary && (
            <span
              className={cn(
                "shrink-0 rounded-full px-2 py-0.5 font-mono text-[10.5px] font-medium",
                a2uiResult.verdictTone === "success"
                  ? "bg-[var(--ai4j-diff-added-bg)] text-[var(--ai4j-success)]"
                  : a2uiResult.verdictTone === "error"
                    ? "bg-[var(--ai4j-danger-soft)] text-[var(--ai4j-danger)]"
                    : a2uiResult.verdictTone === "warning"
                      ? "bg-amber-500/12 text-[var(--ai4j-warning)]"
                      : "bg-[var(--ai4j-alpha-subtle)] text-[var(--ai4j-text-muted)]",
              )}
            >
              {a2uiResult.headerSummary}
            </span>
          )}
        </div>

        {argPills.length > 0 && (
          <div className="flex flex-wrap items-center gap-1.5" data-plugin-arg-pills="true">
            {argPills.map((pill) => {
              const isExpanded = expandedArgKey === pill.key
              return pill.isLong ? (
                <button
                  key={pill.key}
                  type="button"
                  title={pill.fullValue}
                  onClick={() => setExpandedArgKey(isExpanded ? null : pill.key)}
                  className={cn(
                    "inline-flex max-w-full items-center gap-1.5 rounded-md border px-2 py-0.5 font-mono text-[11px] transition-colors cursor-pointer",
                    isExpanded
                      ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-text-primary)]"
                      : "border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-elevated)] text-[var(--ai4j-text-primary)] hover:border-[var(--ai4j-border-default)]",
                  )}
                >
                  <span className="shrink-0 text-[var(--ai4j-text-dim)]">{pill.key}</span>
                  <span className="truncate">{pill.display}</span>
                </button>
              ) : (
                <span
                  key={pill.key}
                  title={pill.fullValue !== pill.display ? pill.fullValue : undefined}
                  className="inline-flex max-w-full items-center gap-1.5 rounded-md border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-elevated)] px-2 py-0.5 font-mono text-[11px]"
                >
                  <span className="shrink-0 text-[var(--ai4j-text-dim)]">{pill.key}</span>
                  <span className="truncate text-[var(--ai4j-text-primary)]">{pill.display}</span>
                </span>
              )
            })}
          </div>
        )}

        {expandedPill && (
          <pre className="max-h-36 overflow-auto rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-elevated)] px-2.5 py-1.5 font-mono text-[11px] whitespace-pre-wrap break-words text-[var(--ai4j-text-secondary)]">
            {expandedPill.fullValue}
          </pre>
        )}
      </div>

      {/* Main Output Body: Native A2UI Surface or Clean Human Text */}
      {a2uiResult.surface ? (
        <div className="p-2.5" data-plugin-a2ui="true">
          <A2uiSurfaceRenderer
            surface={a2uiResult.surface}
            compact
            onUpdatePath={NOOP_UPDATE_PATH}
            onAction={handleA2uiAction}
            onOpenFile={onOpenFile}
          />
        </div>
      ) : parsedOutput.cleanText ? (
        <div className="px-3 py-2">
          <pre
            className={cn(
              "max-h-56 overflow-auto whitespace-pre-wrap break-words font-mono text-[11.5px] leading-relaxed",
              tool.status === "error"
                ? "text-rose-600 dark:text-rose-400"
                : "text-[var(--ai4j-text-secondary)]",
            )}
          >
            {parsedOutput.cleanText}
          </pre>
        </div>
      ) : null}

      {/* Collapsible Raw JSON Drawer (hidden when primary body exists; auto-shown when raw JSON is the sole output) */}
      {parsedOutput.rawJsonText && (
        <div className="border-t border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]/45 px-3 py-1.5">
          <div className="flex items-center justify-between gap-2">
            <button
              type="button"
              data-plugin-raw-json-toggle="true"
              aria-expanded={showRawJson}
              onClick={() => setShowRawJson((v) => !v)}
              className="inline-flex items-center gap-1 text-[11px] font-medium text-[var(--ai4j-text-muted)] transition-colors hover:text-[var(--ai4j-text-primary)] cursor-pointer"
            >
              {showRawJson ? (
                <ChevronDown className="h-3 w-3 shrink-0" />
              ) : (
                <ChevronRight className="h-3 w-3 shrink-0" />
              )}
              <Code2 className="h-3 w-3 shrink-0" />
              <span>{showRawJson ? t("tools.hideRawJson") : t("tools.showRawJson")}</span>
            </button>
            <span className="text-[10.5px] text-[var(--ai4j-text-dim)]">
              {t("tools.rawJsonHint")}
            </span>
          </div>
          {showRawJson && (
            <pre
              data-plugin-raw-json-body="true"
              className="mt-1.5 max-h-48 overflow-auto rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-elevated)] p-2 font-mono text-[11px] whitespace-pre-wrap break-words text-[var(--ai4j-text-muted)]"
            >
              {parsedOutput.rawJsonText}
            </pre>
          )}
        </div>
      )}
    </div>
  )
}

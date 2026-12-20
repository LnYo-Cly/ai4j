import { ChevronDown, ChevronRight, Code2, Puzzle } from "lucide-react"
import { useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { A2uiSurfaceRenderer } from "@/components/a2ui/A2uiSurfaceRenderer"
import { requestDaSessionFocus } from "@/lib/daSessionFocus"
import { extractPluginA2uiSurface, parsePluginArgPills, splitPluginOutput } from "@/lib/pluginToolParser"
import { cn } from "@/lib/utils"
import type { ChatToolCall } from "@/types"

const NOOP_UPDATE_PATH = () => {}
const VERDICT_TONES: Record<string, string> = {
  success: "bg-[var(--ai4j-diff-added-bg)] text-[var(--ai4j-success)]",
  error: "bg-[var(--ai4j-danger-soft)] text-[var(--ai4j-danger)]",
  warning: "bg-amber-500/12 text-[var(--ai4j-warning)]",
}

export interface PluginToolCardProps {
  tool: ChatToolCall
  pluginId?: string
  pluginTool?: string
  onOpenFile?: (path: string, opts?: { startLine?: number; endLine?: number; diffPatch?: string; preferDiff?: boolean }) => void
  onOpenInLivePreview?: (path: string) => void
  /** Opens the right-dock DA live-session panel focused on `sessionId`; defaults to the focus bus. */
  onOpenDaSession?: (sessionId: string) => void
}

export interface PluginA2uiActionHandlers {
  onOpenFile?: PluginToolCardProps["onOpenFile"]
  onOpenInLivePreview?: PluginToolCardProps["onOpenInLivePreview"]
  /** Reserved handlers for action names emitted by `do-anything` cards that no host wires yet. */
  onZoomImage?: (path: string) => void
  onOpenDaSession?: (sessionId: string) => void
}

export function dispatchPluginA2uiAction(name: string, context: Record<string, unknown> | undefined, handlers: PluginA2uiActionHandlers = {}): boolean {
  const path = typeof context?.path === "string" ? context.path.trim() : ""
  const sessionId = typeof context?.sessionId === "string" ? context.sessionId.trim() : ""
  if (path && name === "open_file") {
    handlers.onOpenFile?.(path)
    return Boolean(handlers.onOpenFile)
  }
  if (path && name === "open_in_preview") {
    handlers.onOpenInLivePreview?.(path)
    return Boolean(handlers.onOpenInLivePreview)
  }
  if (path && name === "zoom_image") {
    handlers.onZoomImage?.(path)
    return Boolean(handlers.onZoomImage)
  }
  if (sessionId && name === "open_da_session") {
    handlers.onOpenDaSession?.(sessionId)
    return Boolean(handlers.onOpenDaSession)
  }
  return false
}

export function PluginToolCard({ tool, pluginId, pluginTool, onOpenFile, onOpenInLivePreview, onOpenDaSession }: PluginToolCardProps) {
  const { t } = useTranslation()
  const rawOutput = tool.rawOutput || tool.summary
  const argPills = useMemo(() => parsePluginArgPills(tool.arguments), [tool.arguments])
  const parsedOutput = useMemo(() => splitPluginOutput(rawOutput), [rawOutput])
  const a2uiResult = useMemo(() => extractPluginA2uiSurface({ toolId: tool.id, pluginId, pluginTool, rawOutput }), [tool.id, pluginId, pluginTool, rawOutput])
  const [showRawJson, setShowRawJson] = useState(!a2uiResult.surface && !parsedOutput.cleanText && Boolean(parsedOutput.rawJsonText))
  const [expandedArgKey, setExpandedArgKey] = useState<string | null>(null)
  const expandedPill = expandedArgKey ? argPills.find((p) => p.key === expandedArgKey) || null : null
  const JsonChevron = showRawJson ? ChevronDown : ChevronRight

  return (
    <div data-plugin-tool-card={pluginId || "plugin"} className="overflow-hidden rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] text-[12px]">
      <div className="space-y-2 border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]/80 px-3 py-2">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div className="flex min-w-0 items-center gap-1.5">
            <Puzzle className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" />
            <span className="shrink-0 rounded-md bg-[var(--ai4j-accent-soft)] px-1.5 py-0.5 text-[12px] font-semibold tracking-wide text-[var(--ai4j-accent)]">{t("tools.pluginBadge")}</span>
            <span className="truncate font-mono text-[12px] font-medium text-[var(--ai4j-text-primary)]">{pluginId && pluginTool ? `${pluginId} / ${pluginTool}` : tool.rawName || tool.verb}</span>
          </div>
          {a2uiResult.headerSummary && (
            <span className={cn("shrink-0 rounded-full px-2 py-0.5 font-mono text-[12px] font-medium", VERDICT_TONES[a2uiResult.verdictTone ?? ""] ?? "bg-[var(--ai4j-alpha-subtle)] text-[var(--ai4j-text-muted)]")}>
              {a2uiResult.headerSummary}
            </span>
          )}
        </div>
        {argPills.length > 0 && (
          <div className="flex flex-wrap items-center gap-1.5" data-plugin-arg-pills="true">
            {argPills.map((pill) => {
              const isExpanded = expandedArgKey === pill.key
              const inner = <><span className="shrink-0 text-[var(--ai4j-text-dim)]">{pill.key}</span><span className="truncate text-[var(--ai4j-text-primary)]">{pill.display}</span></>
              const cls = "inline-flex max-w-full items-center gap-1.5 rounded-md border px-2 py-0.5 font-mono text-[12px]"
              return pill.isLong ? (
                <button key={pill.key} type="button" title={pill.fullValue} onClick={() => setExpandedArgKey(isExpanded ? null : pill.key)} className={cn(cls, "cursor-pointer transition-colors", isExpanded ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)]" : "border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-elevated)] hover:border-[var(--ai4j-border-default)]")}>{inner}</button>
              ) : (
                <span key={pill.key} title={pill.fullValue !== pill.display ? pill.fullValue : undefined} className={cn(cls, "border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-elevated)]")}>{inner}</span>
              )
            })}
          </div>
        )}
        {expandedPill && <pre className="max-h-36 overflow-auto rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-elevated)] px-2.5 py-1.5 font-mono text-[12px] whitespace-pre-wrap break-words text-[var(--ai4j-text-secondary)]">{expandedPill.fullValue}</pre>}
      </div>
      {a2uiResult.surface ? (
        <div className="p-2.5" data-plugin-a2ui="true">
          <A2uiSurfaceRenderer surface={a2uiResult.surface} compact onUpdatePath={NOOP_UPDATE_PATH} onAction={(_sid, name, _srcId, ctx) => dispatchPluginA2uiAction(name, ctx, { onOpenFile, onOpenInLivePreview, onOpenDaSession: onOpenDaSession ?? requestDaSessionFocus })} onOpenFile={onOpenFile} />
        </div>
      ) : parsedOutput.cleanText ? (
        <div className="px-3 py-2">
          <pre className={cn("max-h-56 overflow-auto whitespace-pre-wrap break-words font-mono text-[12px] leading-relaxed", tool.status === "error" ? "text-rose-600 dark:text-rose-400" : "text-[var(--ai4j-text-secondary)]")}>{parsedOutput.cleanText}</pre>
        </div>
      ) : null}
      {parsedOutput.rawJsonText && (
        <div className="border-t border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]/45 px-3 py-1.5">
          <div className="flex items-center justify-between gap-2">
            <button type="button" data-plugin-raw-json-toggle="true" aria-expanded={showRawJson} onClick={() => setShowRawJson((v) => !v)} className="inline-flex cursor-pointer items-center gap-1 text-[12px] font-medium text-[var(--ai4j-text-muted)] transition-colors hover:text-[var(--ai4j-text-primary)]">
              <JsonChevron className="h-3 w-3 shrink-0" /><Code2 className="h-3 w-3 shrink-0" /><span>{showRawJson ? t("tools.hideRawJson") : t("tools.showRawJson")}</span>
            </button>
            <span className="text-[12px] text-[var(--ai4j-text-dim)]">{t("tools.rawJsonHint")}</span>
          </div>
          {showRawJson && <pre data-plugin-raw-json-body="true" className="mt-1.5 max-h-48 overflow-auto rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-elevated)] p-2 font-mono text-[12px] whitespace-pre-wrap break-words text-[var(--ai4j-text-muted)]">{parsedOutput.rawJsonText}</pre>}
        </div>
      )}
    </div>
  )
}

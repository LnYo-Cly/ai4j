import { ChevronRight, Loader2, Minimize2, RefreshCw } from "lucide-react"
import { type ReactNode, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { Popover, PopoverContent, PopoverTrigger } from "@/components/ui/popover"
import { SelectMenu } from "@/components/ui/select-menu"
import { Switch } from "@/components/ui/switch"
import { Tip } from "@/components/ui/tooltip"
import { computeContextBreakdown } from "@/lib/contextBreakdown"
import { cn, formatTokens } from "@/lib/utils"
import type { McpGatewaySnapshot, ModelDescriptor, PluginItem, SessionStats, SettingsSnapshot } from "@/types"

const AUTO_COMPACT_PRESETS = [50, 60, 70, 80, 85, 90]
const SEGMENT_SPECS = [
  { key: "messages", field: "messagesTokens", labelKey: "contextPopover.rowMessages", color: "bg-blue-500" },
  { key: "systemTools", field: "systemToolsTokens", labelKey: "contextPopover.rowSystemTools", color: "bg-orange-400 dark:bg-orange-500" },
  { key: "mcpTools", field: "mcpToolsTokens", labelKey: "contextPopover.rowMcpTools", color: "bg-emerald-500" },
  { key: "skills", field: "skillsTokens", labelKey: "contextPopover.rowSkills", color: "bg-amber-400 dark:bg-amber-500" },
  { key: "systemPrompt", field: "systemPromptTokens", labelKey: "contextPopover.rowSystemPrompt", color: "bg-[var(--ai4j-text-muted)]" },
  { key: "memoryFiles", field: "memoryFilesTokens", labelKey: "contextPopover.rowMemoryFiles", color: "bg-[var(--ai4j-text-dim)]" },
] as const

function fmtTok(n = 0, mode: "val" | "K" | "k" = "val"): string {
  const v = mode === "val" ? Math.max(0, Math.round(n)) : n
  if (v >= 1_000_000) return `${(v / 1_000_000).toFixed(1).replace(/\.0$/, "")}${mode === "k" ? "m" : "M"}`
  if (v >= 1_000) return mode === "val" ? `${(v / 1_000).toFixed(1).replace(/\.0$/, "")}k` : `${Math.round(v / 1_000)}${mode}`
  return String(v)
}

function fmtPct(tokens: number, limit: number): string {
  if (limit <= 0 || tokens <= 0) return "0%"
  const pct = (tokens / limit) * 100
  return pct < 0.1 ? "<0.1%" : pct < 10 ? `${pct.toFixed(1)}%` : `${Math.round(pct)}%`
}

function ContextRingSvg({ percent }: { percent: number }) {
  const clamped = Math.max(0, Math.min(100, percent))
  const c = 2 * Math.PI * 6
  const tone = clamped > 85 ? "text-rose-500" : clamped > 60 ? "text-amber-500" : "text-[var(--ai4j-text-secondary)]"
  return (
    <svg className="h-3.5 w-3.5 -rotate-90" viewBox="0 0 16 16" aria-hidden="true">
      <circle cx="8" cy="8" r={6} fill="none" stroke="currentColor" strokeWidth="2" className="text-[var(--ai4j-border-strong)]" />
      <circle cx="8" cy="8" r={6} fill="none" stroke="currentColor" strokeWidth="2" strokeDasharray={c} strokeDashoffset={c * (1 - clamped / 100)} strokeLinecap="round" className={tone} />
    </svg>
  )
}

function DetailAccordion({ open, onToggle, title, summary, children }: { open: boolean; onToggle: () => void; title: string; summary: string; children: ReactNode }) {
  return (
    <div>
      <button type="button" onClick={onToggle} className="flex w-full items-center justify-between rounded-lg px-1.5 py-1 text-[11.5px] text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)] cursor-pointer">
        <span className="flex items-center gap-1 font-medium"><ChevronRight className={cn("h-3.5 w-3.5 text-[var(--ai4j-text-dim)] transition-transform", open && "rotate-90")} /><span>{title}</span></span>
        <span className="font-mono text-[11px] text-[var(--ai4j-text-dim)]">{summary}</span>
      </button>
      {open && <div className="mt-1 ml-4 space-y-1 border-l border-[var(--ai4j-border-default)] pl-2.5">{children}</div>}
    </div>
  )
}

export interface TelemetryPopoversProps {
  stats: SessionStats
  contextTokens: number
  contextLimit: number
  busy?: boolean
  busyElapsedSec?: number
  activeModelMeta?: ModelDescriptor | null
  mcpGateway?: McpGatewaySnapshot | null
  plugins?: PluginItem[]
  settings?: SettingsSnapshot | null
  autoCompactEnabled?: boolean
  autoCompactThresholdPercent?: number
  refreshingModelMeta?: boolean
  compacting?: boolean
  compactContextOnly?: boolean
  onRefreshModelMeta?: () => void
  onUpdateAutoCompact?: (enabled: boolean, thresholdPercent: number) => void
  onCompact?: (instructions?: string) => void
}

export function TelemetryPopovers(props: TelemetryPopoversProps) {
  const { stats, contextTokens, contextLimit, activeModelMeta, mcpGateway, plugins, settings, autoCompactEnabled, autoCompactThresholdPercent, refreshingModelMeta, compacting, onRefreshModelMeta, onUpdateAutoCompact, onCompact } = props
  const { t } = useTranslation()
  const [open, setOpen] = useState(false)
  const [mcpExpanded, setMcpExpanded] = useState(false)
  const [memoryExpanded, setMemoryExpanded] = useState(false)
  const [compactFocus, setCompactFocus] = useState("")

  const effectiveLimit = Math.max(1024, activeModelMeta?.contextWindow || contextLimit || stats.contextLimit || 128000)
  const bd = stats.contextBreakdown
  const settingsAgent = settings?.values?.agent
  const compactEnabled = bd?.autoCompactEnabled ?? autoCompactEnabled ?? (settingsAgent?.autoCompactEnabled !== undefined ? Boolean(settingsAgent.autoCompactEnabled) : true)
  const rawThreshold = bd?.autoCompactThresholdPercent ?? autoCompactThresholdPercent ?? Number(settingsAgent?.autoCompactPercent ?? 85)
  const thresholdPercent = Number.isFinite(rawThreshold) ? Math.max(50, Math.min(95, Math.round(rawThreshold))) : 85
  const thresholdOptions = useMemo(() => (AUTO_COMPACT_PRESETS.includes(thresholdPercent) ? AUTO_COMPACT_PRESETS : [...AUTO_COMPACT_PRESETS, thresholdPercent].sort((a, b) => a - b)), [thresholdPercent])
  const breakdown = useMemo(() => computeContextBreakdown({ stats, rawContextTokens: contextTokens, effectiveLimit, compactEnabled, thresholdPercent, mcpGateway, plugins }), [stats, contextTokens, effectiveLimit, compactEnabled, thresholdPercent, mcpGateway, plugins])
  const contextPct = Math.min(100, Math.round((breakdown.usedTokens / effectiveLimit) * 100))

  const baseRows = useMemo(() => SEGMENT_SPECS.map((s) => ({ key: s.key, label: t(s.labelKey), tokens: breakdown[s.field], swatch: s.color })), [breakdown, t])
  const segments = useMemo(() => {
    let remaining = 100
    return baseRows.filter((r) => r.tokens > 0).map((r) => {
      const widthPct = Math.min(remaining, Math.max(0.8, (r.tokens / effectiveLimit) * 100))
      remaining = Math.max(0, remaining - widthPct)
      return { ...r, widthPct }
    })
  }, [baseRows, effectiveLimit])

  const breakdownRows: Array<{ key: string; label: string; tokens: number; swatch: string; pctLabel?: string; title?: string; dim?: boolean }> = [
    ...baseRows,
    ...(compactEnabled || breakdown.autoCompactBufferTokens > 0 ? [{ key: "buffer", label: t("contextPopover.rowBuffer"), tokens: breakdown.autoCompactBufferTokens, swatch: "bg-[var(--ai4j-border-strong)]" }] : []),
    { key: "free", label: t("contextPopover.rowFree"), tokens: breakdown.freeSpaceTokens, swatch: "bg-[var(--ai4j-surface-2)] border border-[var(--ai4j-border-default)]" },
    ...(breakdown.mcpDeferredTokens > 0 ? [{ key: "mcpDeferred", label: t("contextPopover.mcpDeferredLabel"), tokens: breakdown.mcpDeferredTokens, swatch: "border border-dashed border-emerald-500/80", pctLabel: "—", title: t("contextPopover.mcpDeferredTitle"), dim: true }] : []),
  ]
  const windowSourceLabel = activeModelMeta?.contextWindowSource === "manual" ? t("contextPopover.sourceManual") : t("contextPopover.sourceAuto")
  const untilPct = Math.max(0, Math.round((breakdown.untilAutoCompactTokens / effectiveLimit) * 100))
  const triggerTitle = t("contextPopover.triggerTitle", { pct: contextPct, tokens: formatTokens(stats.totalTokens ?? 0) })

  const triggerCompact = () => {
    if (compacting || !onCompact) return
    const focus = compactFocus.trim()
    setCompactFocus("")
    setOpen(false)
    onCompact(focus || undefined)
  }

  const handleFocusKeyDown = (e: React.KeyboardEvent<HTMLInputElement>) => {
    if (e.key === "Enter" && !compacting) {
      e.preventDefault()
      triggerCompact()
    }
  }

  return (
    <Popover open={open} onOpenChange={setOpen}>
      <PopoverTrigger asChild>
        <button type="button" data-testid="context-window-trigger" title={triggerTitle} aria-label={triggerTitle} className={cn("inline-flex h-6 items-center gap-1 rounded-md px-1.5 font-mono text-[11px] tabular-nums transition-colors cursor-pointer sm:h-7 sm:rounded-lg sm:px-2", open ? "bg-[var(--ai4j-alpha-soft)] text-[var(--ai4j-text-primary)]" : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]")}>
          <ContextRingSvg percent={contextPct} /><span>{contextPct}%</span>
        </button>
      </PopoverTrigger>
      <PopoverContent side="top" align="end" data-testid="context-window-popover" className="w-[348px] max-w-[calc(100vw-24px)] rounded-2xl p-3.5 text-left text-[12px]">
        <div className="space-y-2 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-2">
          <div className="flex items-center justify-between gap-2">
            <span className="text-[11.5px] text-[var(--ai4j-text-muted)]">{t("contextPopover.windowLabel")}</span>
            <div className="flex items-center gap-1.5">
              <span className="font-mono text-[11.5px] font-medium text-[var(--ai4j-text-primary)]">{windowSourceLabel} · {fmtTok(effectiveLimit, "K")}</span>
              {onRefreshModelMeta && (
                <Tip content={t("contextPopover.refreshMetaTip")}>
                  <button type="button" disabled={refreshingModelMeta} aria-label={t("contextPopover.refreshMetaTip")} onClick={() => onRefreshModelMeta()} className="inline-flex h-5 w-5 items-center justify-center rounded-md text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] disabled:opacity-50 cursor-pointer"><RefreshCw className={cn("h-3 w-3", refreshingModelMeta && "animate-spin")} /></button>
                </Tip>
              )}
            </div>
          </div>
          <div className="flex items-center justify-between gap-2">
            <span className="text-[11.5px] text-[var(--ai4j-text-muted)]">{t("contextPopover.autoCompactAt")}</span>
            <div className="flex items-center gap-2">
              <SelectMenu size="sm" value={String(thresholdPercent)} options={thresholdOptions.map((pct) => ({ value: String(pct), label: `${pct}%` }))} onValueChange={(val) => Number.isFinite(Number(val)) && onUpdateAutoCompact?.(compactEnabled, Number(val))} className="h-6 min-w-[64px] px-1.5 font-mono text-[11.5px]" contentClassName="min-w-[84px]" />
              <Switch size="sm" aria-label={t("contextPopover.autoCompactSwitchAria")} checked={compactEnabled} onCheckedChange={(next) => onUpdateAutoCompact?.(next, thresholdPercent)} className={compactEnabled ? "bg-[var(--ai4j-accent)]" : undefined} />
            </div>
          </div>
        </div>

        <div className="mt-3">
          <div className="flex items-center justify-between gap-2">
            <span className="text-[12.5px] font-semibold text-[var(--ai4j-text-primary)]">{t("contextPopover.sectionTitle")}</span>
            <span className="font-mono text-[12px] font-medium text-[var(--ai4j-text-secondary)]">{fmtTok(breakdown.usedTokens)} / {fmtTok(effectiveLimit, "k")} ({contextPct}%)</span>
          </div>
          <div className="relative mt-2.5">
            <div className="relative flex h-2 w-full overflow-hidden rounded-full bg-[var(--ai4j-surface-2)]">
              {segments.map((seg) => <div key={seg.key} title={`${seg.label}: ${fmtTok(seg.tokens)} tok`} style={{ width: `${seg.widthPct}%` }} className={cn("h-full transition-all duration-300", seg.swatch)} />)}
              {compactEnabled && thresholdPercent < 100 && <div title={t("contextPopover.bufferTitle", { pct: 100 - thresholdPercent })} style={{ width: `${100 - thresholdPercent}%` }} className="pointer-events-none absolute top-0 right-0 bottom-0 bg-[var(--ai4j-alpha-soft)]" />}
            </div>
            {compactEnabled && <div title={t("contextPopover.thresholdTitle", { pct: thresholdPercent })} style={{ left: `${thresholdPercent}%` }} className="pointer-events-none absolute -top-0.5 -bottom-0.5 w-[2px] -translate-x-1/2 rounded-full bg-[var(--ai4j-text-primary)]" />}
          </div>
          <div className="mt-3 space-y-1.5 text-[11.5px]">
            {breakdownRows.map((row) => (
              <div key={row.key} title={row.title} className={cn("flex items-center justify-between gap-2", row.dim && "pt-0.5 text-[var(--ai4j-text-dim)]")}>
                <span className={cn("flex min-w-0 items-center gap-2", !row.dim && "text-[var(--ai4j-text-secondary)]")}><span className={cn("h-2 w-2 shrink-0 rounded-[2px]", row.swatch)} /><span className="truncate">{row.label}</span></span>
                <span className="flex shrink-0 items-center gap-2 font-mono text-[11.5px]">
                  <span className={cn(!row.dim && "text-[var(--ai4j-text-primary)]")}>{fmtTok(row.tokens)}</span>
                  <span className={cn("w-9 text-right", !row.dim && "text-[var(--ai4j-text-dim)]")}>{row.pctLabel ?? fmtPct(row.tokens, effectiveLimit)}</span>
                </span>
              </div>
            ))}
          </div>

          {(breakdown.mcpServers.length > 0 || breakdown.memoryFiles.length > 0) && (
            <div className="mt-2.5 space-y-1 border-t border-[var(--ai4j-border-subtle)] pt-2">
              {breakdown.mcpServers.length > 0 && (
                <DetailAccordion open={mcpExpanded} onToggle={() => setMcpExpanded((v) => !v)} title={t("contextPopover.rowMcpTools")} summary={`${t("contextPopover.toolCount", { count: breakdown.mcpToolCount })} · ${fmtTok(breakdown.mcpToolsTokens + breakdown.mcpDeferredTokens)}`}>
                  {breakdown.mcpServers.map((srv) => (
                    <div key={srv.name} className="flex items-center justify-between gap-2 text-[11px]">
                      <span className="min-w-0 truncate font-mono text-[var(--ai4j-text-secondary)]">{srv.name}</span>
                      <span className="flex shrink-0 items-center gap-1.5">
                        <span className={cn("rounded px-1 py-0.5 text-[9.5px] font-medium", srv.deferred ? "bg-emerald-500/15 text-emerald-700 dark:text-emerald-300" : "bg-[var(--ai4j-surface-2)] text-[var(--ai4j-text-secondary)]")}>{srv.deferred ? t("contextPopover.badgeDeferred") : t("contextPopover.badgeDirect")}</span>
                        <span className="font-mono text-[var(--ai4j-text-dim)]">{t("contextPopover.toolCount", { count: srv.toolCount ?? 0 })}</span>
                      </span>
                    </div>
                  ))}
                </DetailAccordion>
              )}
              {breakdown.memoryFiles.length > 0 && (
                <DetailAccordion open={memoryExpanded} onToggle={() => setMemoryExpanded((v) => !v)} title={t("contextPopover.rowMemoryFiles")} summary={`${t("contextPopover.itemCount", { count: breakdown.memoryFiles.length })} · ${fmtTok(breakdown.memoryFilesTokens)}`}>
                  {breakdown.memoryFiles.map((file) => (
                    <div key={file.name} className="flex items-center justify-between gap-2 text-[11px]">
                      <span className="min-w-0 truncate font-mono text-[var(--ai4j-text-secondary)]">{file.name}</span>
                      <span className="shrink-0 font-mono text-[var(--ai4j-text-dim)]">{fmtTok(file.tokens)}</span>
                    </div>
                  ))}
                </DetailAccordion>
              )}
            </div>
          )}

          <div className="mt-3 space-y-2 border-t border-[var(--ai4j-border-subtle)] pt-2.5">
            {onCompact && (
              <input type="text" value={compactFocus} disabled={compacting} onChange={(e) => setCompactFocus(e.target.value)} onKeyDown={handleFocusKeyDown} placeholder={t("contextPopover.compactFocusPlaceholder")} className="h-7 w-full rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2.5 text-[11.5px] text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] focus:border-[var(--ai4j-accent)] focus:bg-[var(--ai4j-surface-0)] focus:outline-none disabled:opacity-50" />
            )}
            <div className="flex items-center justify-between gap-2">
              <span className={cn("min-w-0 truncate text-[11.5px]", compactEnabled && breakdown.untilAutoCompactTokens <= 0 ? "font-medium text-amber-600 dark:text-amber-400" : "text-[var(--ai4j-text-muted)]")}>
                {!compactEnabled ? t("contextPopover.autoCompactOff", { free: fmtTok(breakdown.freeSpaceTokens) }) : breakdown.untilAutoCompactTokens <= 0 ? t("contextPopover.thresholdReached") : t("contextPopover.untilAutoCompact", { tokens: fmtTok(breakdown.untilAutoCompactTokens), pct: untilPct })}
              </span>
              {onCompact && (
                <button type="button" disabled={compacting} title={t("contextPopover.compactBtnTip")} onClick={triggerCompact} className="inline-flex shrink-0 items-center gap-1 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2.5 py-1 text-[11.5px] font-medium text-[var(--ai4j-text-primary)] transition-colors hover:border-[var(--ai4j-border-strong)] hover:bg-[var(--ai4j-alpha-soft)] disabled:cursor-not-allowed disabled:opacity-60 cursor-pointer">
                  {compacting ? <Loader2 className="h-3 w-3 animate-spin" /> : <Minimize2 className="h-3 w-3" />}
                  <span>{compacting ? t("contextPopover.compacting") : t("contextPopover.compactNow")}</span>
                </button>
              )}
            </div>
          </div>
        </div>
      </PopoverContent>
    </Popover>
  )
}

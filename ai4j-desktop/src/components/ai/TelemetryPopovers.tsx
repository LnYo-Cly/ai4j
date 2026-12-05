import { ChevronRight, Database, Gauge, Loader2, Minimize2, RefreshCw } from "lucide-react"
import { useEffect, useMemo, useRef, useState } from "react"
import { SelectMenu } from "@/components/ui/select-menu"
import { Switch } from "@/components/ui/switch"
import { Tip } from "@/components/ui/tooltip"
import { cn, formatTokens } from "@/lib/utils"
import type {
  McpGatewaySnapshot,
  ModelDescriptor,
  PluginItem,
  SessionStats,
  SettingsSnapshot,
} from "@/types"

type OpenPopover = "session" | "tokens" | "context" | null

const AUTO_COMPACT_PRESETS = [50, 60, 70, 80, 85, 90]

function formatLongDuration(ms?: number): string {
  const safe = Math.max(0, Math.round(ms ?? 0))
  if (safe < 1000) return `${safe}毫秒`
  const totalSec = Math.floor(safe / 1000)
  if (totalSec < 60) {
    return `${(safe / 1000).toFixed(1)}秒`
  }
  const mins = Math.floor(totalSec / 60)
  const secs = totalSec % 60
  return `${mins}分${secs}秒`
}

function formatExactNumber(n?: number): string {
  return Math.max(0, Math.round(n ?? 0)).toLocaleString("en-US")
}

function formatKValue(n?: number): string {
  const v = Math.max(0, Math.round(n ?? 0))
  if (v >= 1_000_000) return `${(v / 1_000_000).toFixed(1).replace(/\.0$/, "")}M`
  if (v >= 1_000) return `${(v / 1_000).toFixed(1).replace(/\.0$/, "")}k`
  return String(v)
}

function formatCompactLimit(n: number): string {
  if (n >= 1_000_000) return `${(n / 1_000_000).toFixed(1).replace(/\.0$/, "")}M`
  if (n >= 1_000) return `${Math.round(n / 1_000)}K`
  return String(n)
}

function formatCompactLimitLower(n: number): string {
  if (n >= 1_000_000) return `${(n / 1_000_000).toFixed(1).replace(/\.0$/, "")}m`
  if (n >= 1_000) return `${Math.round(n / 1_000)}k`
  return String(n)
}

function formatPercentLabel(tokens: number, limit: number): string {
  if (limit <= 0 || tokens <= 0) return "0%"
  const pct = (tokens / limit) * 100
  if (pct < 0.1) return "<0.1%"
  if (pct < 10) return `${pct.toFixed(1)}%`
  return `${Math.round(pct)}%`
}

function ContextRingSvg({ percent }: { percent: number }) {
  const clamped = Math.max(0, Math.min(100, percent))
  const r = 6
  const c = 2 * Math.PI * r
  const offset = c * (1 - clamped / 100)
  return (
    <svg className="h-3.5 w-3.5 -rotate-90" viewBox="0 0 16 16">
      <circle
        cx="8"
        cy="8"
        r={r}
        fill="none"
        stroke="currentColor"
        strokeWidth="2"
        className="text-zinc-200 dark:text-zinc-700"
      />
      <circle
        cx="8"
        cy="8"
        r={r}
        fill="none"
        stroke="currentColor"
        strokeWidth="2"
        strokeDasharray={c}
        strokeDashoffset={offset}
        strokeLinecap="round"
        className={cn(
          clamped > 85
            ? "text-rose-500"
            : clamped > 60
              ? "text-amber-500"
              : "text-zinc-600 dark:text-zinc-300",
        )}
      />
    </svg>
  )
}

export function TelemetryPopovers({
  stats,
  contextTokens,
  contextLimit,
  busy,
  busyElapsedSec,
  activeModelMeta,
  mcpGateway,
  plugins,
  settings,
  autoCompactEnabled,
  autoCompactThresholdPercent,
  refreshingModelMeta,
  compacting,
  onRefreshModelMeta,
  onUpdateAutoCompact,
  onCompact,
}: {
  stats: SessionStats
  contextTokens: number
  contextLimit: number
  busy: boolean
  busyElapsedSec: number
  activeModelMeta?: ModelDescriptor | null
  mcpGateway?: McpGatewaySnapshot | null
  plugins?: PluginItem[]
  settings?: SettingsSnapshot | null
  autoCompactEnabled?: boolean
  autoCompactThresholdPercent?: number
  refreshingModelMeta?: boolean
  compacting?: boolean
  onRefreshModelMeta?: () => void
  onUpdateAutoCompact?: (enabled: boolean, thresholdPercent: number) => void
  onCompact?: (instructions?: string) => void
}) {
  const [open, setOpen] = useState<OpenPopover>(null)
  const [mcpExpanded, setMcpExpanded] = useState(false)
  const [memoryExpanded, setMemoryExpanded] = useState(false)
  const [compactFocus, setCompactFocus] = useState("")
  const containerRef = useRef<HTMLDivElement | null>(null)

  useEffect(() => {
    if (!open) return
    const onMouseDown = (e: MouseEvent) => {
      if (containerRef.current && !containerRef.current.contains(e.target as Node)) {
        setOpen(null)
      }
    }
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === "Escape") setOpen(null)
    }
    window.addEventListener("mousedown", onMouseDown)
    window.addEventListener("keydown", onKeyDown)
    return () => {
      window.removeEventListener("mousedown", onMouseDown)
      window.removeEventListener("keydown", onKeyDown)
    }
  }, [open])

  const effectiveLimit = Math.max(
    1024,
    activeModelMeta?.contextWindow || contextLimit || stats.contextLimit || 128000,
  )
  const effectiveContextTokens = Math.max(0, contextTokens || stats.contextTokens || 0)
  const contextPct = Math.min(100, Math.round((effectiveContextTokens / effectiveLimit) * 100))

  const liveModelMs = Math.max(stats.modelDurationMs ?? 0, busy ? busyElapsedSec * 1000 : 0)
  const toolMs = stats.toolDurationMs ?? 0
  const approvalWaitMs = stats.approvalWaitMs ?? 0
  const prepMs = stats.lastPrepMs ?? stats.avgPrepMs ?? 0
  const ttftMs = stats.avgTtftMs ?? 0
  const tps = stats.tokensPerSec ?? 0
  const turns = Math.max(stats.turns ?? 0, busy ? 1 : 0)
  const steps = Math.max(stats.steps ?? 0, busy ? 1 : 0)

  const totalTokens = stats.totalTokens ?? 0
  const cacheHit = stats.cacheHitPercent ?? 0
  const uncachedInput =
    stats.uncachedInputTokens ?? Math.max(0, (stats.inputTokens ?? 0) - (stats.cacheReadTokens ?? 0))
  const cacheRead = stats.cacheReadTokens ?? 0
  const cacheWrite = stats.cacheWriteTokens ?? 0
  const outputTokens = stats.outputTokens ?? 0

  const bd = stats.contextBreakdown
  const settingsAgent = settings?.values?.agent
  const compactEnabled =
    bd?.autoCompactEnabled ??
    autoCompactEnabled ??
    (settingsAgent?.autoCompactEnabled !== undefined ? Boolean(settingsAgent.autoCompactEnabled) : true)

  const rawThreshold =
    bd?.autoCompactThresholdPercent ??
    autoCompactThresholdPercent ??
    Number(settingsAgent?.autoCompactPercent ?? 85)
  const thresholdPercent = Number.isFinite(rawThreshold)
    ? Math.max(50, Math.min(95, Math.round(rawThreshold)))
    : 85

  const thresholdOptions = useMemo(() => {
    if (AUTO_COMPACT_PRESETS.includes(thresholdPercent)) return AUTO_COMPACT_PRESETS
    return [...AUTO_COMPACT_PRESETS, thresholdPercent].sort((a, b) => a - b)
  }, [thresholdPercent])

  const breakdown = useMemo(() => {
    const hasActivity = effectiveContextTokens > 0 || Boolean(bd)
    const connectedServers = (mcpGateway?.servers ?? []).filter((s) => s.enabled || s.connected)
    const isGatewayMode = (mcpGateway?.toolMode || "gateway") === "gateway"
    const fallbackMcpServers = connectedServers.map((s) => {
      const count = s.toolCount || 0
      return {
        name: s.name,
        toolCount: count,
        tokens: count * 360,
        deferred: isGatewayMode,
      }
    })
    const mcpServers = bd?.mcpServers ?? fallbackMcpServers
    const mcpToolCount =
      bd?.mcpToolCount ?? mcpServers.reduce((acc, item) => acc + (item.toolCount ?? 0), 0)

    const estimatedActiveMcp = !hasActivity
      ? 0
      : isGatewayMode
        ? mcpServers.length > 0
          ? Math.min(effectiveContextTokens, 420)
          : 0
        : Math.min(
            effectiveContextTokens,
            mcpServers.reduce((acc, item) => acc + (item.tokens ?? (item.toolCount ?? 0) * 360), 0),
          )
    const estimatedDeferredMcp = isGatewayMode
      ? mcpServers.reduce((acc, item) => acc + (item.tokens ?? (item.toolCount ?? 0) * 360), 0)
      : 0

    const systemPromptTokens =
      bd?.systemPromptTokens ??
      stats.systemPromptTokens ??
      (hasActivity ? Math.min(effectiveContextTokens, 1800) : 0)

    const mcpToolsTokens = bd?.mcpToolsTokens ?? estimatedActiveMcp
    const mcpDeferredTokens = bd?.mcpDeferredTokens ?? estimatedDeferredMcp

    const enabledSkillCount = (plugins ?? []).filter((p) => p.enabled).length
    const skillsTokens =
      bd?.skillsTokens ??
      (hasActivity && enabledSkillCount > 0
        ? Math.min(Math.max(0, effectiveContextTokens - systemPromptTokens), enabledSkillCount * 220)
        : 0)

    const fallbackMemoryFiles = hasActivity
      ? [{ name: "AGENTS.md", tokens: Math.min(Math.max(0, effectiveContextTokens - systemPromptTokens), 950) }]
      : []
    const memoryFiles = bd?.memoryFiles ?? fallbackMemoryFiles
    const memoryFilesTokens =
      bd?.memoryFilesTokens ?? memoryFiles.reduce((acc, f) => acc + Math.max(0, f.tokens || 0), 0)

    const rawToolDef =
      stats.toolDefTokens ??
      (hasActivity && effectiveContextTokens > systemPromptTokens
        ? Math.min(effectiveContextTokens - systemPromptTokens, 4200)
        : 0)
    const systemToolsTokens =
      bd?.systemToolsTokens ?? Math.max(0, rawToolDef - mcpToolsTokens)

    const fixedSum =
      systemPromptTokens + systemToolsTokens + mcpToolsTokens + skillsTokens + memoryFilesTokens
    const messagesTokens =
      bd?.messagesTokens ?? Math.max(0, effectiveContextTokens - fixedSum)

    const usedTokens = Math.max(effectiveContextTokens, fixedSum + messagesTokens)
    const autoCompactBufferTokens =
      bd?.autoCompactBufferTokens ??
      (compactEnabled ? Math.round(effectiveLimit * ((100 - thresholdPercent) / 100)) : 0)

    const freeSpaceTokens =
      bd?.freeSpaceTokens ?? Math.max(0, effectiveLimit - usedTokens - autoCompactBufferTokens)

    const compactLimitTokens = Math.round(effectiveLimit * (thresholdPercent / 100))
    const untilAutoCompactTokens =
      bd?.untilAutoCompactTokens ??
      (compactEnabled
        ? Math.max(0, compactLimitTokens - usedTokens)
        : Math.max(0, effectiveLimit - usedTokens))

    return {
      messagesTokens,
      systemToolsTokens,
      mcpToolsTokens,
      mcpDeferredTokens,
      mcpToolCount,
      mcpServers,
      skillsTokens,
      systemPromptTokens,
      memoryFilesTokens,
      memoryFiles,
      autoCompactBufferTokens,
      freeSpaceTokens,
      untilAutoCompactTokens,
      usedTokens,
    }
  }, [
    bd,
    compactEnabled,
    effectiveContextTokens,
    effectiveLimit,
    mcpGateway,
    plugins,
    stats.systemPromptTokens,
    stats.toolDefTokens,
    thresholdPercent,
  ])

  const segments = useMemo(() => {
    const raw = [
      { key: "messages", tokens: breakdown.messagesTokens, color: "bg-blue-500", title: "对话消息" },
      { key: "systemTools", tokens: breakdown.systemToolsTokens, color: "bg-orange-400 dark:bg-orange-500", title: "系统工具" },
      { key: "mcpTools", tokens: breakdown.mcpToolsTokens, color: "bg-emerald-500", title: "MCP 工具" },
      { key: "skills", tokens: breakdown.skillsTokens, color: "bg-amber-400 dark:bg-amber-500", title: "技能" },
      { key: "systemPrompt", tokens: breakdown.systemPromptTokens, color: "bg-zinc-500", title: "系统提示词" },
      { key: "memoryFiles", tokens: breakdown.memoryFilesTokens, color: "bg-zinc-400", title: "记忆与规则" },
    ]
    let remaining = 100
    return raw
      .filter((s) => s.tokens > 0)
      .map((s) => {
        const rawPct = (s.tokens / effectiveLimit) * 100
        const widthPct = Math.min(remaining, Math.max(0.8, rawPct))
        remaining = Math.max(0, remaining - widthPct)
        return { ...s, widthPct }
      })
  }, [breakdown, effectiveLimit])

  const windowSourceLabel =
    activeModelMeta?.contextWindowSource === "manual" ? "手动" : "Auto"
  const untilPct = Math.max(0, Math.round((breakdown.untilAutoCompactTokens / effectiveLimit) * 100))

  const toggle = (which: Exclude<OpenPopover, null>) => setOpen((cur) => (cur === which ? null : which))

  return (
    <div ref={containerRef} className="relative flex flex-wrap items-center justify-center gap-2 text-[11.5px] text-zinc-500 dark:text-zinc-400">
      {/* Pill 1: 会话统计 */}
      <div className="relative">
        <button
          type="button"
          onClick={() => toggle("session")}
          className={cn(
            "inline-flex items-center gap-1.5 rounded-lg px-2 py-1 transition-colors cursor-pointer",
            open === "session"
              ? "bg-zinc-200/80 text-zinc-800 dark:bg-zinc-800 dark:text-zinc-100"
              : "hover:bg-zinc-100 hover:text-zinc-700 dark:hover:bg-zinc-800/70 dark:hover:text-zinc-200",
          )}
        >
          <Gauge className={cn("h-3.5 w-3.5", busy ? "text-blue-500" : "text-zinc-400")} />
          <span>
            {turns} 轮 {steps} 步{tps > 0 ? ` · ${tps} tok/s` : ""}
          </span>
        </button>

        {open === "session" && (
          <div className="absolute bottom-9 left-0 z-50 w-[290px] rounded-2xl border border-zinc-200/90 bg-white p-4 text-[13px] shadow-xl dark:border-zinc-800 dark:bg-[#161619]">
            <div className="flex items-center justify-between border-b border-zinc-100 pb-2.5 dark:border-zinc-800">
              <div className="flex items-center gap-1.5 font-medium text-zinc-900 dark:text-zinc-100">
                <Gauge className="h-4 w-4 text-zinc-500" />
                <span>会话统计</span>
              </div>
              <span className="font-semibold text-zinc-900 dark:text-zinc-100">
                {turns} 轮 {steps} 步
              </span>
            </div>
            <div className="mt-2.5 space-y-2 text-[12.5px]">
              <div className="flex items-center justify-between">
                <span className="text-zinc-500 dark:text-zinc-400">准备用时</span>
                <span className="font-mono text-zinc-700 dark:text-zinc-200">
                  {prepMs > 0 || turns > 0 ? formatLongDuration(prepMs) : "—"}
                </span>
              </div>
              <div className="flex items-center justify-between">
                <span className="text-zinc-500 dark:text-zinc-400">首字平均耗时</span>
                <span className="font-mono text-zinc-700 dark:text-zinc-200">
                  {ttftMs > 0 ? formatLongDuration(ttftMs) : "—"}
                </span>
              </div>
              <div className="flex items-center justify-between">
                <span className="text-zinc-500 dark:text-zinc-400">模型用时</span>
                <span className="font-mono text-zinc-700 dark:text-zinc-200">{formatLongDuration(liveModelMs)}</span>
              </div>
              <div className="flex items-center justify-between">
                <span className="text-zinc-500 dark:text-zinc-400">工具调用用时</span>
                <span className="font-mono text-zinc-700 dark:text-zinc-200">{formatLongDuration(toolMs)}</span>
              </div>
              {approvalWaitMs > 0 && (
                <div className="flex items-center justify-between">
                  <span className="text-zinc-500 dark:text-zinc-400">审批等待用时</span>
                  <span className="font-mono text-zinc-700 dark:text-zinc-200">{formatLongDuration(approvalWaitMs)}</span>
                </div>
              )}
              <div className="flex items-center justify-between">
                <span className="text-zinc-500 dark:text-zinc-400">输出速度</span>
                <span className="font-mono text-zinc-700 dark:text-zinc-200">{tps > 0 ? `${tps} tok/s` : "—"}</span>
              </div>
            </div>
          </div>
        )}
      </div>

      {/* Pill 2: Token 用量 */}
      <div className="relative">
        <button
          type="button"
          onClick={() => toggle("tokens")}
          className={cn(
            "inline-flex items-center gap-1.5 rounded-lg px-2 py-1 transition-colors cursor-pointer",
            open === "tokens"
              ? "bg-zinc-200/80 text-zinc-800 dark:bg-zinc-800 dark:text-zinc-100"
              : "hover:bg-zinc-100 hover:text-zinc-700 dark:hover:bg-zinc-800/70 dark:hover:text-zinc-200",
          )}
        >
          <Database className="h-3.5 w-3.5 text-zinc-400" />
          <span>
            {formatTokens(totalTokens)} tok
            {cacheHit > 0 ? ` · 缓存命中 ${cacheHit}%` : ""}
          </span>
        </button>

        {open === "tokens" && (
          <div className="absolute bottom-9 left-1/2 z-50 w-[300px] -translate-x-1/2 rounded-2xl border border-zinc-200/90 bg-white p-4 text-[13px] shadow-xl dark:border-zinc-800 dark:bg-[#161619]">
            <div className="flex items-center justify-between border-b border-zinc-100 pb-2.5 dark:border-zinc-800">
              <div className="flex items-center gap-1.5 font-medium text-zinc-900 dark:text-zinc-100">
                <Database className="h-4 w-4 text-zinc-500" />
                <span>Token 用量</span>
              </div>
              <span className="font-mono font-semibold text-zinc-900 dark:text-zinc-100">
                {formatExactNumber(totalTokens)} tok
              </span>
            </div>
            <div className="mt-2.5 space-y-2 text-[12.5px]">
              <div className="flex items-center justify-between">
                <span className="text-zinc-500 dark:text-zinc-400">缓存命中</span>
                <span className="font-mono text-zinc-700 dark:text-zinc-200">{cacheHit}%</span>
              </div>
              <div className="flex items-center justify-between">
                <span className="text-zinc-500 dark:text-zinc-400">未缓存输入</span>
                <span className="font-mono text-zinc-700 dark:text-zinc-200">{formatExactNumber(uncachedInput)} tok</span>
              </div>
              <div className="flex items-center justify-between">
                <span className="text-zinc-500 dark:text-zinc-400">缓存读取</span>
                <span className="font-mono text-zinc-700 dark:text-zinc-200">{formatExactNumber(cacheRead)} tok</span>
              </div>
              <div className="flex items-center justify-between">
                <span className="text-zinc-500 dark:text-zinc-400">缓存写入</span>
                <span className="font-mono text-zinc-700 dark:text-zinc-200">{formatExactNumber(cacheWrite)} tok</span>
              </div>
              <div className="flex items-center justify-between">
                <span className="text-zinc-500 dark:text-zinc-400">输出</span>
                <span className="font-mono text-zinc-700 dark:text-zinc-200">{formatExactNumber(outputTokens)} tok</span>
              </div>
            </div>
          </div>
        )}
      </div>

      {/* Pill 3: Figure-1 Style Context Budget Control Card */}
      <div className="relative">
        <button
          type="button"
          onClick={() => toggle("context")}
          className={cn(
            "inline-flex items-center gap-1.5 rounded-lg px-2 py-1 transition-colors cursor-pointer",
            open === "context"
              ? "bg-zinc-200/80 text-zinc-800 dark:bg-zinc-800 dark:text-zinc-100"
              : "hover:bg-zinc-100 hover:text-zinc-700 dark:hover:bg-zinc-800/70 dark:hover:text-zinc-200",
          )}
        >
          <ContextRingSvg percent={contextPct} />
          <span>{contextPct}%</span>
        </button>

        {open === "context" && (
          <div className="absolute right-0 bottom-9 z-50 w-[348px] max-w-[calc(100vw-24px)] rounded-2xl border border-zinc-200/90 bg-white p-3.5 text-left text-[12px] shadow-xl dark:border-zinc-800 dark:bg-[#161619]">
            {/* Top Control Box */}
            <div className="space-y-2 rounded-xl border border-zinc-200/80 bg-zinc-50/80 px-3 py-2 dark:border-zinc-800 dark:bg-[#0C0C0E]">
              <div className="flex items-center justify-between gap-2">
                <span className="text-[11.5px] text-zinc-500 dark:text-zinc-400">Context Window</span>
                <div className="flex items-center gap-1.5">
                  <span className="font-mono text-[11.5px] font-medium text-zinc-800 dark:text-zinc-100">
                    {windowSourceLabel} · {formatCompactLimit(effectiveLimit)}
                  </span>
                  {onRefreshModelMeta && (
                    <Tip content="重新同步当前模型上下文窗口与推理能力元数据">
                      <button
                        type="button"
                        disabled={refreshingModelMeta}
                        onClick={() => onRefreshModelMeta()}
                        className="inline-flex h-5 w-5 items-center justify-center rounded-md text-zinc-400 transition-colors hover:bg-zinc-200/80 hover:text-zinc-700 disabled:opacity-50 dark:hover:bg-zinc-800 dark:hover:text-zinc-200 cursor-pointer"
                      >
                        <RefreshCw className={cn("h-3 w-3", refreshingModelMeta && "animate-spin")} />
                      </button>
                    </Tip>
                  )}
                </div>
              </div>

              <div className="flex items-center justify-between gap-2">
                <span className="text-[11.5px] text-zinc-500 dark:text-zinc-400">Auto-compact at</span>
                <div className="flex items-center gap-2">
                  <SelectMenu
                    size="sm"
                    value={String(thresholdPercent)}
                    options={thresholdOptions.map((pct) => ({ value: String(pct), label: `${pct}%` }))}
                    onValueChange={(nextVal) => {
                      const nextPct = Number(nextVal)
                      if (Number.isFinite(nextPct)) {
                        onUpdateAutoCompact?.(compactEnabled, nextPct)
                      }
                    }}
                    className="h-6 min-w-[64px] px-1.5 font-mono text-[11.5px]"
                    contentClassName="min-w-[84px]"
                  />
                  <Switch
                    size="sm"
                    aria-label="自动压缩开关"
                    checked={compactEnabled}
                    onCheckedChange={(next) => onUpdateAutoCompact?.(next, thresholdPercent)}
                    className={compactEnabled ? "bg-blue-600 dark:bg-blue-500" : undefined}
                  />
                </div>
              </div>
            </div>

            {/* Main Context Breakdown */}
            <div className="mt-3">
              <div className="flex items-center justify-between gap-2">
                <span className="text-[12.5px] font-semibold text-zinc-900 dark:text-zinc-100">
                  上下文窗口
                </span>
                <span className="font-mono text-[12px] font-medium text-zinc-700 dark:text-zinc-200">
                  {formatKValue(effectiveContextTokens)} / {formatCompactLimitLower(effectiveLimit)} ({contextPct}%)
                </span>
              </div>

              {/* Multi-Color Segmented Bar + Vertical Threshold Marker */}
              <div className="relative mt-2.5">
                <div className="relative flex h-2 w-full overflow-hidden rounded-full bg-zinc-100 dark:bg-zinc-800">
                  {segments.map((seg) => (
                    <div
                      key={seg.key}
                      title={`${seg.title}: ${formatKValue(seg.tokens)} tok`}
                      style={{ width: `${seg.widthPct}%` }}
                      className={cn("h-full transition-all duration-300", seg.color)}
                    />
                  ))}
                  {compactEnabled && thresholdPercent < 100 && (
                    <div
                      title={`自动压缩缓冲 (${100 - thresholdPercent}%)`}
                      style={{ width: `${100 - thresholdPercent}%` }}
                      className="pointer-events-none absolute top-0 right-0 bottom-0 bg-zinc-200/65 dark:bg-zinc-700/45"
                    />
                  )}
                </div>
                {compactEnabled && (
                  <div
                    title={`自动压缩阈值：${thresholdPercent}%`}
                    style={{ left: `${thresholdPercent}%` }}
                    className="pointer-events-none absolute -top-0.5 -bottom-0.5 w-[2px] -translate-x-1/2 rounded-full bg-zinc-700 dark:bg-zinc-200"
                  />
                )}
              </div>

              {/* Detailed Breakdown Rows */}
              <div className="mt-3 space-y-1.5 text-[11.5px]">
                {[
                  {
                    key: "messages",
                    label: "对话消息",
                    sub: "Messages",
                    tokens: breakdown.messagesTokens,
                    swatch: "bg-blue-500",
                  },
                  {
                    key: "systemTools",
                    label: "系统工具",
                    sub: "System tools",
                    tokens: breakdown.systemToolsTokens,
                    swatch: "bg-orange-400 dark:bg-orange-500",
                  },
                  {
                    key: "mcpTools",
                    label: "MCP 工具",
                    sub: "MCP tools",
                    tokens: breakdown.mcpToolsTokens,
                    swatch: "bg-emerald-500",
                  },
                  {
                    key: "skills",
                    label: "技能",
                    sub: "Skills",
                    tokens: breakdown.skillsTokens,
                    swatch: "bg-amber-400 dark:bg-amber-500",
                  },
                  {
                    key: "systemPrompt",
                    label: "系统提示词",
                    sub: "System prompt",
                    tokens: breakdown.systemPromptTokens,
                    swatch: "bg-zinc-500",
                  },
                  {
                    key: "memoryFiles",
                    label: "记忆与规则",
                    sub: "Memory files",
                    tokens: breakdown.memoryFilesTokens,
                    swatch: "bg-zinc-400",
                  },
                  ...(compactEnabled || breakdown.autoCompactBufferTokens > 0
                    ? [
                        {
                          key: "buffer",
                          label: "自动压缩缓冲",
                          sub: "Autocompact buffer",
                          tokens: breakdown.autoCompactBufferTokens,
                          swatch: "bg-zinc-300 dark:bg-zinc-600",
                        },
                      ]
                    : []),
                  {
                    key: "free",
                    label: "可用空间",
                    sub: "Free space",
                    tokens: breakdown.freeSpaceTokens,
                    swatch: "bg-zinc-200 dark:bg-zinc-700",
                  },
                ].map((row) => (
                  <div key={row.key} className="flex items-center justify-between gap-2">
                    <span className="flex min-w-0 items-center gap-2 text-zinc-600 dark:text-zinc-300">
                      <span className={cn("h-2 w-2 shrink-0 rounded-[2px]", row.swatch)} />
                      <span className="truncate">
                        {row.label}
                        <span className="ml-1 text-[10.5px] text-zinc-400 dark:text-zinc-500">
                          ({row.sub})
                        </span>
                      </span>
                    </span>
                    <span className="flex shrink-0 items-center gap-2 font-mono text-[11.5px]">
                      <span className="text-zinc-700 dark:text-zinc-200">{formatKValue(row.tokens)}</span>
                      <span className="w-9 text-right text-zinc-400 dark:text-zinc-500">
                        {formatPercentLabel(row.tokens, effectiveLimit)}
                      </span>
                    </span>
                  </div>
                ))}

                {breakdown.mcpDeferredTokens > 0 && (
                  <div
                    title="Gateway 按需延迟加载模式节省的 MCP 工具 Schema 上下文"
                    className="flex items-center justify-between gap-2 pt-0.5 text-zinc-400 dark:text-zinc-500"
                  >
                    <span className="flex min-w-0 items-center gap-2">
                      <span className="h-2 w-2 shrink-0 rounded-[2px] border border-dashed border-emerald-400/80" />
                      <span className="truncate">MCP 工具 (延迟加载 · 省上下文)</span>
                    </span>
                    <span className="flex shrink-0 items-center gap-2 font-mono text-[11.5px]">
                      <span>{formatKValue(breakdown.mcpDeferredTokens)}</span>
                      <span className="w-9 text-right">—</span>
                    </span>
                  </div>
                )}
              </div>

              {/* Expandable Drill-down Rows */}
              {(breakdown.mcpServers.length > 0 || breakdown.memoryFiles.length > 0) && (
                <div className="mt-2.5 space-y-1 border-t border-zinc-100 pt-2 dark:border-zinc-800">
                  {breakdown.mcpServers.length > 0 && (
                    <div>
                      <button
                        type="button"
                        onClick={() => setMcpExpanded((v) => !v)}
                        className="flex w-full items-center justify-between rounded-lg px-1.5 py-1 text-[11.5px] text-zinc-600 transition-colors hover:bg-zinc-100/80 hover:text-zinc-900 dark:text-zinc-300 dark:hover:bg-zinc-800/70 dark:hover:text-zinc-100 cursor-pointer"
                      >
                        <span className="flex items-center gap-1 font-medium">
                          <ChevronRight
                            className={cn(
                              "h-3.5 w-3.5 text-zinc-400 transition-transform",
                              mcpExpanded && "rotate-90",
                            )}
                          />
                          <span>MCP 工具</span>
                        </span>
                        <span className="font-mono text-[11px] text-zinc-400">
                          {breakdown.mcpToolCount} 工具 ·{" "}
                          {formatKValue(breakdown.mcpToolsTokens + breakdown.mcpDeferredTokens)}
                        </span>
                      </button>
                      {mcpExpanded && (
                        <div className="mt-1 ml-4 space-y-1 border-l border-zinc-200/80 pl-2.5 dark:border-zinc-800">
                          {breakdown.mcpServers.map((srv) => (
                            <div
                              key={srv.name}
                              className="flex items-center justify-between gap-2 text-[11px]"
                            >
                              <span className="min-w-0 truncate font-mono text-zinc-600 dark:text-zinc-300">
                                {srv.name}
                              </span>
                              <span className="flex shrink-0 items-center gap-1.5">
                                <span
                                  className={cn(
                                    "rounded px-1 py-0.5 text-[9.5px] font-medium",
                                    srv.deferred
                                      ? "bg-emerald-50 text-emerald-700 dark:bg-emerald-500/16 dark:text-emerald-300"
                                      : "bg-zinc-100 text-zinc-600 dark:bg-zinc-800 dark:text-zinc-300",
                                  )}
                                >
                                  {srv.deferred ? "延迟" : "直连"}
                                </span>
                                <span className="font-mono text-zinc-400">
                                  {srv.toolCount ?? 0} 工具
                                </span>
                              </span>
                            </div>
                          ))}
                        </div>
                      )}
                    </div>
                  )}

                  {breakdown.memoryFiles.length > 0 && (
                    <div>
                      <button
                        type="button"
                        onClick={() => setMemoryExpanded((v) => !v)}
                        className="flex w-full items-center justify-between rounded-lg px-1.5 py-1 text-[11.5px] text-zinc-600 transition-colors hover:bg-zinc-100/80 hover:text-zinc-900 dark:text-zinc-300 dark:hover:bg-zinc-800/70 dark:hover:text-zinc-100 cursor-pointer"
                      >
                        <span className="flex items-center gap-1 font-medium">
                          <ChevronRight
                            className={cn(
                              "h-3.5 w-3.5 text-zinc-400 transition-transform",
                              memoryExpanded && "rotate-90",
                            )}
                          />
                          <span>记忆与规则</span>
                        </span>
                        <span className="font-mono text-[11px] text-zinc-400">
                          {breakdown.memoryFiles.length} 项 · {formatKValue(breakdown.memoryFilesTokens)}
                        </span>
                      </button>
                      {memoryExpanded && (
                        <div className="mt-1 ml-4 space-y-1 border-l border-zinc-200/80 pl-2.5 dark:border-zinc-800">
                          {breakdown.memoryFiles.map((file) => (
                            <div
                              key={file.name}
                              className="flex items-center justify-between gap-2 text-[11px]"
                            >
                              <span className="min-w-0 truncate font-mono text-zinc-600 dark:text-zinc-300">
                                {file.name}
                              </span>
                              <span className="shrink-0 font-mono text-zinc-400">
                                {formatKValue(file.tokens)}
                              </span>
                            </div>
                          ))}
                        </div>
                      )}
                    </div>
                  )}
                </div>
              )}

              {/* Footer */}
              <div className="mt-3 space-y-2 border-t border-zinc-100 pt-2.5 dark:border-zinc-800">
                {onCompact && (
                  <input
                    type="text"
                    value={compactFocus}
                    disabled={compacting}
                    onChange={(e) => setCompactFocus(e.target.value)}
                    onKeyDown={(e) => {
                      if (e.key === "Enter" && !compacting) {
                        e.preventDefault()
                        const focus = compactFocus.trim()
                        setCompactFocus("")
                        setOpen(null)
                        onCompact(focus || undefined)
                      }
                    }}
                    placeholder="可选：压缩保留重点（或 /compact <重点>）"
                    className="h-7 w-full rounded-lg border border-zinc-200/85 bg-zinc-50/70 px-2.5 text-[11.5px] text-zinc-800 placeholder:text-zinc-400 focus:border-blue-400 focus:bg-white focus:outline-none disabled:opacity-50 dark:border-white/[0.09] dark:bg-[#111114] dark:text-zinc-200 dark:placeholder:text-zinc-500 dark:focus:border-blue-500/70 dark:focus:bg-[#141418]"
                  />
                )}
                <div className="flex items-center justify-between gap-2">
                  <span
                    className={cn(
                      "min-w-0 truncate text-[11.5px]",
                      compactEnabled && breakdown.untilAutoCompactTokens <= 0
                        ? "font-medium text-amber-600 dark:text-amber-400"
                        : "text-zinc-500 dark:text-zinc-400",
                    )}
                  >
                    {!compactEnabled
                      ? `自动压缩已关闭 · 余 ${formatKValue(breakdown.freeSpaceTokens)}`
                      : breakdown.untilAutoCompactTokens <= 0
                        ? "已达自动压缩阈值"
                        : `距自动压缩剩余 ${formatKValue(breakdown.untilAutoCompactTokens)} (${untilPct}%)`}
                  </span>
                  {onCompact && (
                    <button
                      type="button"
                      disabled={compacting}
                      title="压缩当前会话上下文（支持 /compact <保留重点>）"
                      onClick={() => {
                        if (compacting) return
                        const focus = compactFocus.trim()
                        setCompactFocus("")
                        setOpen(null)
                        onCompact(focus || undefined)
                      }}
                      className="inline-flex shrink-0 items-center gap-1 rounded-lg border border-zinc-200/90 bg-zinc-50 px-2.5 py-1 text-[11.5px] font-medium text-zinc-800 transition-colors hover:border-zinc-300 dark:hover:border-white/[0.16] hover:bg-zinc-100 disabled:cursor-not-allowed disabled:opacity-60 dark:border-zinc-700 dark:bg-zinc-800 dark:text-zinc-100 dark:hover:bg-zinc-700 cursor-pointer"
                    >
                      {compacting ? (
                        <>
                          <Loader2 className="h-3 w-3 animate-spin" />
                          <span>压缩中...</span>
                        </>
                      ) : (
                        <>
                          <Minimize2 className="h-3 w-3" />
                          <span>立即压缩</span>
                        </>
                      )}
                    </button>
                  )}
                </div>
              </div>
            </div>
          </div>
        )}
      </div>
    </div>
  )
}

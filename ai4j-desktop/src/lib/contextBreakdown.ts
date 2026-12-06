import type {
  ContextBreakdown,
  McpGatewaySnapshot,
  PluginItem,
  SessionStats,
} from "@/types"

export interface ComputedContextBreakdown {
  messagesTokens: number
  systemToolsTokens: number
  mcpToolsTokens: number
  mcpDeferredTokens: number
  mcpToolCount: number
  mcpServers: Array<{ name: string; tokens?: number; toolCount?: number; deferred?: boolean }>
  skillsTokens: number
  systemPromptTokens: number
  memoryFilesTokens: number
  memoryFiles: Array<{ name: string; tokens: number }>
  autoCompactBufferTokens: number
  freeSpaceTokens: number
  untilAutoCompactTokens: number
  usedTokens: number
}

export function computeContextBreakdown(args: {
  stats: SessionStats
  rawContextTokens: number
  effectiveLimit: number
  compactEnabled: boolean
  thresholdPercent: number
  mcpGateway?: McpGatewaySnapshot | null
  plugins?: PluginItem[]
}): ComputedContextBreakdown {
  const {
    stats,
    rawContextTokens,
    effectiveLimit,
    compactEnabled,
    thresholdPercent,
    mcpGateway,
    plugins,
  } = args
  const bd: ContextBreakdown | undefined = stats.contextBreakdown
  const effectiveContextTokens = Math.max(0, rawContextTokens || stats.contextTokens || 0)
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

  const systemPromptTokens = Math.max(
    0,
    bd?.systemPromptTokens ??
      stats.systemPromptTokens ??
      (hasActivity ? Math.min(effectiveContextTokens, 1800) : 0),
  )
  const mcpToolsTokens = Math.max(0, bd?.mcpToolsTokens ?? estimatedActiveMcp)
  const mcpDeferredTokens = Math.max(0, bd?.mcpDeferredTokens ?? estimatedDeferredMcp)

  const enabledSkillCount = (plugins ?? []).filter((p) => p.enabled).length
  const skillsTokens = Math.max(
    0,
    bd?.skillsTokens ??
      (hasActivity && enabledSkillCount > 0
        ? Math.min(Math.max(0, effectiveContextTokens - systemPromptTokens), enabledSkillCount * 220)
        : 0),
  )

  const fallbackMemoryFiles = hasActivity
    ? [{ name: "AGENTS.md", tokens: Math.min(Math.max(0, effectiveContextTokens - systemPromptTokens), 950) }]
    : []
  const memoryFiles = bd?.memoryFiles ?? fallbackMemoryFiles
  const memoryFilesTokens = Math.max(
    0,
    bd?.memoryFilesTokens ?? memoryFiles.reduce((acc, f) => acc + Math.max(0, f.tokens || 0), 0),
  )

  const rawToolDef =
    stats.toolDefTokens ??
    (hasActivity && effectiveContextTokens > systemPromptTokens
      ? Math.min(effectiveContextTokens - systemPromptTokens, 4200)
      : 0)
  const systemToolsTokens = Math.max(0, bd?.systemToolsTokens ?? Math.max(0, rawToolDef - mcpToolsTokens))

  const fixedSum =
    systemPromptTokens + systemToolsTokens + mcpToolsTokens + skillsTokens + memoryFilesTokens
  const messagesTokens = Math.max(
    0,
    bd?.messagesTokens ?? Math.max(0, effectiveContextTokens - fixedSum),
  )

  // Always derive usedTokens, buffer, and free space consistently so header == sum(used rows)
  // and used + buffer + free == effectiveLimit (when not overflowing).
  const usedTokens = Math.max(effectiveContextTokens, fixedSum + messagesTokens)
  const compactLimitTokens = compactEnabled
    ? Math.round(effectiveLimit * (thresholdPercent / 100))
    : effectiveLimit
  const autoCompactBufferTokens = compactEnabled
    ? Math.max(0, effectiveLimit - compactLimitTokens)
    : 0
  const freeSpaceTokens = Math.max(0, compactLimitTokens - usedTokens)
  const untilAutoCompactTokens = freeSpaceTokens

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
}

/**
 * Computes model-only elapsed duration for display in Session Statistics.
 * Tool execution and approval waits are strictly excluded from model time.
 */
export function computeLiveModelDurationMs(args: {
  modelDurationMs?: number
  toolDurationMs?: number
  approvalWaitMs?: number
  busy: boolean
  busyElapsedSec: number
}): number {
  const reportedModelMs = Math.max(0, args.modelDurationMs ?? 0)
  if (reportedModelMs > 0 || !args.busy) {
    return reportedModelMs
  }
  const wallMs = Math.max(0, args.busyElapsedSec * 1000)
  const nonModelMs = Math.max(0, args.toolDurationMs ?? 0) + Math.max(0, args.approvalWaitMs ?? 0)
  return Math.max(0, wallMs - nonModelMs)
}

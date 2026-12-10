import type { ContextBreakdown, McpGatewaySnapshot, PluginItem, SessionStats } from "@/types"

export interface ComputedContextBreakdown {
  messagesTokens: number; systemToolsTokens: number; mcpToolsTokens: number; mcpDeferredTokens: number
  mcpToolCount: number; skillsTokens: number; systemPromptTokens: number; memoryFilesTokens: number
  autoCompactBufferTokens: number; freeSpaceTokens: number; untilAutoCompactTokens: number; usedTokens: number
  mcpServers: Array<{ name: string; tokens?: number; toolCount?: number; deferred?: boolean }>
  memoryFiles: Array<{ name: string; tokens: number }>
}

const nonNeg = (n: number) => Math.max(0, n)

export function computeContextBreakdown(args: {
  stats: SessionStats
  rawContextTokens: number
  effectiveLimit: number
  compactEnabled: boolean
  thresholdPercent: number
  mcpGateway?: McpGatewaySnapshot | null
  plugins?: PluginItem[]
}): ComputedContextBreakdown {
  const { stats, rawContextTokens, effectiveLimit, compactEnabled, thresholdPercent, mcpGateway, plugins } = args
  const bd: ContextBreakdown | undefined = stats.contextBreakdown
  const effectiveContextTokens = nonNeg(rawContextTokens || stats.contextTokens || 0)
  const hasActivity = effectiveContextTokens > 0 || Boolean(bd)

  const isGatewayMode = (mcpGateway?.toolMode || "gateway") === "gateway"
  const mcpServers = bd?.mcpServers ?? (mcpGateway?.servers ?? [])
    .filter((s) => s.enabled || s.connected)
    .map((s) => ({ name: s.name, toolCount: s.toolCount || 0, tokens: (s.toolCount || 0) * 360, deferred: isGatewayMode }))
  const mcpToolCount = bd?.mcpToolCount ?? mcpServers.reduce((acc, item) => acc + (item.toolCount ?? 0), 0)
  const totalMcpServerTokens = mcpServers.reduce((acc, item) => acc + (item.tokens ?? (item.toolCount ?? 0) * 360), 0)

  const estimatedActiveMcp = !hasActivity
    ? 0
    : isGatewayMode
      ? (mcpServers.length > 0 ? Math.min(effectiveContextTokens, 420) : 0)
      : Math.min(effectiveContextTokens, totalMcpServerTokens)

  const systemPromptTokens = nonNeg(
    bd?.systemPromptTokens ?? stats.systemPromptTokens ?? (hasActivity ? Math.min(effectiveContextTokens, 1800) : 0),
  )
  const afterSystem = nonNeg(effectiveContextTokens - systemPromptTokens)
  const mcpToolsTokens = nonNeg(bd?.mcpToolsTokens ?? estimatedActiveMcp)
  const mcpDeferredTokens = nonNeg(bd?.mcpDeferredTokens ?? (isGatewayMode ? totalMcpServerTokens : 0))

  const enabledSkillCount = (plugins ?? []).filter((p) => p.enabled).length
  const skillsTokens = nonNeg(
    bd?.skillsTokens ?? (hasActivity && enabledSkillCount > 0 ? Math.min(afterSystem, enabledSkillCount * 220) : 0),
  )

  const memoryFiles = bd?.memoryFiles ?? (hasActivity ? [{ name: "AGENTS.md", tokens: Math.min(afterSystem, 950) }] : [])
  const memoryFilesTokens = nonNeg(bd?.memoryFilesTokens ?? memoryFiles.reduce((acc, f) => acc + nonNeg(f.tokens || 0), 0))

  const rawToolDef = stats.toolDefTokens ?? (hasActivity && afterSystem > 0 ? Math.min(afterSystem, 4200) : 0)
  const systemToolsTokens = nonNeg(bd?.systemToolsTokens ?? nonNeg(rawToolDef - mcpToolsTokens))

  const fixedSum = systemPromptTokens + systemToolsTokens + mcpToolsTokens + skillsTokens + memoryFilesTokens
  const messagesTokens = nonNeg(bd?.messagesTokens ?? nonNeg(effectiveContextTokens - fixedSum))

  const usedTokens = Math.max(effectiveContextTokens, fixedSum + messagesTokens)
  const compactLimitTokens = compactEnabled ? Math.round(effectiveLimit * (thresholdPercent / 100)) : effectiveLimit
  const autoCompactBufferTokens = compactEnabled ? nonNeg(effectiveLimit - compactLimitTokens) : 0
  const freeSpaceTokens = nonNeg(compactLimitTokens - usedTokens)

  return {
    messagesTokens, systemToolsTokens, mcpToolsTokens, mcpDeferredTokens, mcpToolCount, mcpServers,
    skillsTokens, systemPromptTokens, memoryFilesTokens, memoryFiles,
    autoCompactBufferTokens, freeSpaceTokens, untilAutoCompactTokens: freeSpaceTokens, usedTokens,
  }
}

export function computeLiveModelDurationMs(args: {
  modelDurationMs?: number; toolDurationMs?: number; approvalWaitMs?: number; busy: boolean; busyElapsedSec: number
}): number {
  const reportedModelMs = nonNeg(args.modelDurationMs ?? 0)
  if (reportedModelMs > 0 || !args.busy) return reportedModelMs
  return nonNeg(nonNeg(args.busyElapsedSec * 1000) - (nonNeg(args.toolDurationMs ?? 0) + nonNeg(args.approvalWaitMs ?? 0)))
}

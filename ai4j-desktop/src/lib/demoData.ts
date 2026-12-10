import type { SessionStats } from "@/types"

export const EMPTY_STATS: SessionStats = {
  turns: 0, steps: 0, totalTokens: 0, tokensPerSec: 0, cacheHitPercent: 0,
  contextTokens: 0, contextLimit: 128000, toolCalls: 0, errorCount: 0, byKind: {}, toolBreakdown: {},
}

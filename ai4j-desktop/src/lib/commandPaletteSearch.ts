export interface PaletteSynonymEntry {
  canonicalTargetId: string
  aliases: string[]
}

export const PALETTE_SYNONYMS: readonly PaletteSynonymEntry[] = [
  {
    canonicalTargetId: "nav:inbox",
    aliases: ["收件箱", "inbox", "待决", "待我处理", "审批", "approvals", "decisions", "escalations"],
  },
  {
    canonicalTargetId: "nav:automation",
    aliases: ["自动化", "automation", "定时", "定时任务", "巡逻", "值班", "schedule", "schedules", "cron", "patrol"],
  },
  {
    canonicalTargetId: "nav:identities",
    aliases: ["squad", "squads", "小队", "智能体", "智能体小队", "专家", "专家身份", "agent", "agents", "specialist", "identities"],
  },
  {
    canonicalTargetId: "nav:models",
    aliases: ["runtime", "runtimes", "运行实例", "模型与运行实例", "模型", "model", "models", "provider", "算力", "compute"],
  },
  {
    canonicalTargetId: "nav:plugins",
    aliases: ["插件", "能力", "技能", "工具", "mcp", "plugins", "capabilities", "skills", "marketplace"],
  },
  {
    canonicalTargetId: "nav:harness",
    aliases: ["高级控制台", "控制台", "control plane", "harness", "治理", "决策", "事实", "关系图谱", "ledger", "relations", "topology", "docsync", "duty"],
  },
  {
    canonicalTargetId: "quick:open-file",
    aliases: ["打开文件", "open file", "file", "files", "文件", "文件树", "搜索文件", "workspace files"],
  },
]

export function formatPlatformShortcut(isMac: boolean, keys: readonly string[]): string {
  const mapped = keys.map((k) => {
    if (k === "MOD") return isMac ? "⌘" : "Ctrl"
    if (k === "SHIFT") return isMac ? "⇧" : "Shift"
    return k
  })
  return mapped.join(" ")
}

export function formatSearchShortcut(isMac: boolean): string {
  return isMac ? "⌘ K" : "Ctrl K"
}

export function getSynonymsForItem(itemId: string): string {
  const matched = PALETTE_SYNONYMS.find((s) => s.canonicalTargetId === itemId)
  return matched ? matched.aliases.join(" ") : ""
}

export function fuzzyScoreText(text: string, query: string): number {
  const target = text.toLowerCase()
  const q = query.toLowerCase().trim()
  if (!q) return 1
  if (target === q) return 100
  if (target.startsWith(q)) return 82
  const idx = target.indexOf(q)
  if (idx >= 0) return 64 - Math.min(20, idx)
  let qi = 0
  let gaps = 0
  for (let ti = 0; ti < target.length && qi < q.length; ti++) {
    if (target[ti] === q[qi]) qi++
    else if (qi > 0) gaps++
  }
  return qi < q.length ? 0 : Math.max(10, 40 - gaps)
}

export function scorePaletteSearchEntry(
  entry: { id: string; title: string; subtitle?: string; keywords?: string; scopeLabel?: string },
  query: string,
): number {
  const q = query.trim().toLowerCase()
  if (!q) return 1

  const synonymEntry = PALETTE_SYNONYMS.find((s) => s.canonicalTargetId === entry.id)
  let synonymBoost = 0
  if (synonymEntry) {
    for (const alias of synonymEntry.aliases) {
      const low = alias.toLowerCase()
      if (low === q) {
        synonymBoost = Math.max(synonymBoost, 115)
      } else if (low.startsWith(q) || q.includes(low)) {
        synonymBoost = Math.max(synonymBoost, 96)
      } else if (low.includes(q)) {
        synonymBoost = Math.max(synonymBoost, 78)
      }
    }
  }

  return Math.max(
    synonymBoost,
    fuzzyScoreText(entry.title, q) * 1.2,
    fuzzyScoreText(entry.subtitle || "", q),
    fuzzyScoreText(entry.keywords || "", q) * 0.95,
    fuzzyScoreText(entry.scopeLabel || "", q) * 0.75,
  )
}

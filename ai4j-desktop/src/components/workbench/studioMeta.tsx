import { Code2, ShieldCheck, Sparkles, Zap } from "lucide-react"
import type { SlashCmdItem } from "@/components/ai/ComposerParts"
import i18n from "@/i18n"
import { cn } from "@/lib/utils"
import type { AgentMode } from "@/types"

const BRAND_GRADIENTS: ReadonlyArray<readonly [string, number, number, number, number, ReadonlyArray<readonly [string, string]>]> = [
  ["ai4j-mark-lav-outer", 158, 36, 34, 168, [["0%", "#BEB8FF"], ["52%", "#8785F5"], ["100%", "#5360E8"]]],
  ["ai4j-mark-lav-inner", 178, 74, 52, 178, [["0%", "#7673E0"], ["60%", "#5561D6"], ["100%", "#3E49B8"]]],
  ["ai4j-mark-coral-lit", 216, 84, 66, 184, [["0%", "#FFC7A8"], ["55%", "#F6A282"], ["100%", "#F2957B"]]],
  ["ai4j-mark-coral-outer", 222, 104, 84, 212, [["0%", "#F3886D"], ["55%", "#E46C6D"], ["100%", "#CF5668"]]],
]
const BRAND_PATHS: ReadonlyArray<readonly [string, string]> = [
  ["M194 70C166 37 110 32 65 68C23 102 22 154 50 177C47 146 73 111 112 88C144 70 175 67 194 70Z", "ai4j-mark-lav-outer"],
  ["M194 70C168 63 131 72 95 97C63 120 47 151 50 177C57 150 81 124 116 101C148 80 176 71 194 70Z", "ai4j-mark-lav-inner"],
  ["M63 186C89 193 126 184 162 159C194 136 210 105 208 79C201 106 177 132 142 155C110 176 81 185 63 186Z", "ai4j-mark-coral-lit"],
  ["M63 186C91 219 147 224 192 188C234 154 235 102 208 79C211 110 185 145 146 168C114 186 83 189 63 186Z", "ai4j-mark-coral-outer"],
]
const MODE_META: Record<string, { key: string; Icon: typeof ShieldCheck; cls: string }> = {
  ptc: { key: "ptc", Icon: Code2, cls: "text-indigo-600 dark:text-indigo-400" },
  minimal: { key: "minimal", Icon: Zap, cls: "text-amber-500" },
  creator: { key: "creator", Icon: Sparkles, cls: "text-violet-500" },
  standard: { key: "standard", Icon: ShieldCheck, cls: "text-[var(--ai4j-accent)]" },
}
const SLASH_DEFS: ReadonlyArray<readonly [string, string, SlashCmdItem["category"]]> = [
  ["/goal ", "slashCmds.goal", "workflow"], ["/plan", "slashCmds.plan", "workflow"], ["/plan off", "slashCmds.planOff", "workflow"],
  ["/new", "slashCmds.newSession", "session"], ["/compact", "slashCmds.compact", "session"], ["/undo", "slashCmds.undo", "session"], ["/export", "slashCmds.exportMd", "session"],
  ["/mode standard", "slashCmds.modeStandard", "workflow"], ["/mode ptc", "slashCmds.modePtc", "workflow"], ["/mode minimal", "slashCmds.modeMinimal", "workflow"], ["/mode creator", "slashCmds.modeCreator", "workflow"],
  ["/jobs", "slashCmds.jobs", "tools"], ["/files", "slashCmds.files", "tools"], ["/preview", "slashCmds.preview", "tools"], ["/secret", "iceberg.slashSecretDesc", "tools"],
  ["/settings", "slashCmds.settings", "tools"], ["/memory", "slashCmds.memory", "tools"], ["/trajectory", "slashCmds.trajectory", "tools"], ["/models", "slashCmds.models", "tools"], ["/plugins", "slashCmds.plugins", "tools"],
]

export function ContextRing({ percent }: { percent: number }) {
  const clamped = Math.min(100, Math.max(0, percent))
  const r = 5.5
  const c = 2 * Math.PI * r
  return (
    <svg className="h-3.5 w-3.5 -rotate-90" viewBox="0 0 16 16" aria-hidden="true">
      <circle cx="8" cy="8" r={r} fill="none" stroke="currentColor" strokeWidth="2" className="text-[var(--ai4j-border-strong)]" />
      <circle cx="8" cy="8" r={r} fill="none" stroke="currentColor" strokeWidth="2" strokeDasharray={c} strokeDashoffset={c - (clamped / 100) * c} strokeLinecap="round" className={cn(clamped > 85 ? "text-rose-500" : clamped > 60 ? "text-amber-500" : "text-[var(--ai4j-text-secondary)]")} />
    </svg>
  )
}

export function BrandMark({ className = "h-5 w-5 shrink-0" }: { className?: string }) {
  return (
    <svg className={className} viewBox="0 0 256 256" fill="none" aria-hidden="true">
      <defs>
        {BRAND_GRADIENTS.map(([id, x1, y1, x2, y2, stops]) => <linearGradient key={id} id={id} x1={x1} y1={y1} x2={x2} y2={y2} gradientUnits="userSpaceOnUse">{stops.map(([offset, stopColor]) => <stop key={offset} offset={offset} stopColor={stopColor} />)}</linearGradient>)}
      </defs>
      {BRAND_PATHS.map(([d, id]) => <path key={id} d={d} fill={`url(#${id})`} />)}
    </svg>
  )
}

export function modeDisplay(mode: AgentMode, translate: (k: string) => string = (k) => i18n.t(k)) {
  const { key, Icon, cls } = MODE_META[mode] ?? MODE_META.standard
  return { label: translate(`modes.${key}.label`), desc: translate(`modes.${key}.desc`), icon: <Icon className={`h-3.5 w-3.5 ${cls}`} /> }
}

export function getBuiltinSlashCmds(translate: (k: string) => string = (k) => i18n.t(k)): SlashCmdItem[] {
  return SLASH_DEFS.map(([cmd, key, category]) => ({ cmd, desc: translate(key), source: "builtin", category }))
}

export const BUILTIN_SLASH_CMDS: SlashCmdItem[] = getBuiltinSlashCmds()

import { Code2, ShieldCheck, Sparkles, Zap } from "lucide-react"
import type { SlashCmdItem } from "@/components/ai/ComposerParts"
import i18n from "@/i18n"
import { cn } from "@/lib/utils"
import type { AgentMode } from "@/types"

export function ContextRing({ percent }: { percent: number }) {
  const clamped = Math.min(100, Math.max(0, percent))
  const r = 5.5
  const c = 2 * Math.PI * r
  const offset = c - (clamped / 100) * c
  return (
    <svg className="h-3.5 w-3.5 -rotate-90" viewBox="0 0 16 16" aria-hidden="true">
      <circle
        cx="8"
        cy="8"
        r={r}
        fill="none"
        stroke="currentColor"
        strokeWidth="2"
        className="text-[var(--ai4j-border-strong)]"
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
              : "text-[var(--ai4j-text-secondary)]",
        )}
      />
    </svg>
  )
}

export function BrandMark({ className = "h-5 w-5 shrink-0" }: { className?: string }) {
  return (
    <svg className={className} viewBox="0 0 256 256" fill="none" aria-hidden="true">
      <defs>
        <linearGradient
          id="ai4j-mark-lav-outer"
          x1="158"
          y1="36"
          x2="34"
          y2="168"
          gradientUnits="userSpaceOnUse"
        >
          <stop offset="0%" stopColor="#BEB8FF" />
          <stop offset="52%" stopColor="#8785F5" />
          <stop offset="100%" stopColor="#5360E8" />
        </linearGradient>
        <linearGradient
          id="ai4j-mark-lav-inner"
          x1="178"
          y1="74"
          x2="52"
          y2="178"
          gradientUnits="userSpaceOnUse"
        >
          <stop offset="0%" stopColor="#7673E0" />
          <stop offset="60%" stopColor="#5561D6" />
          <stop offset="100%" stopColor="#3E49B8" />
        </linearGradient>
        <linearGradient
          id="ai4j-mark-coral-lit"
          x1="216"
          y1="84"
          x2="66"
          y2="184"
          gradientUnits="userSpaceOnUse"
        >
          <stop offset="0%" stopColor="#FFC7A8" />
          <stop offset="55%" stopColor="#F6A282" />
          <stop offset="100%" stopColor="#F2957B" />
        </linearGradient>
        <linearGradient
          id="ai4j-mark-coral-outer"
          x1="222"
          y1="104"
          x2="84"
          y2="212"
          gradientUnits="userSpaceOnUse"
        >
          <stop offset="0%" stopColor="#F3886D" />
          <stop offset="55%" stopColor="#E46C6D" />
          <stop offset="100%" stopColor="#CF5668" />
        </linearGradient>
      </defs>
      <path
        d="M194 70C166 37 110 32 65 68C23 102 22 154 50 177C47 146 73 111 112 88C144 70 175 67 194 70Z"
        fill="url(#ai4j-mark-lav-outer)"
      />
      <path
        d="M194 70C168 63 131 72 95 97C63 120 47 151 50 177C57 150 81 124 116 101C148 80 176 71 194 70Z"
        fill="url(#ai4j-mark-lav-inner)"
      />
      <path
        d="M63 186C89 193 126 184 162 159C194 136 210 105 208 79C201 106 177 132 142 155C110 176 81 185 63 186Z"
        fill="url(#ai4j-mark-coral-lit)"
      />
      <path
        d="M63 186C91 219 147 224 192 188C234 154 235 102 208 79C211 110 185 145 146 168C114 186 83 189 63 186Z"
        fill="url(#ai4j-mark-coral-outer)"
      />
    </svg>
  )
}

export function modeDisplay(mode: AgentMode, translate: (k: string) => string = (k) => i18n.t(k)) {
  switch (mode) {
    case "harness":
      return {
        label: translate("modes.harness.label"),
        desc: translate("modes.harness.desc"),
        icon: <ShieldCheck className="h-3.5 w-3.5 text-emerald-600 dark:text-emerald-400" />,
      }
    case "ptc":
      return {
        label: translate("modes.ptc.label"),
        desc: translate("modes.ptc.desc"),
        icon: <Code2 className="h-3.5 w-3.5 text-indigo-600 dark:text-indigo-400" />,
      }
    case "minimal":
      return {
        label: translate("modes.minimal.label"),
        desc: translate("modes.minimal.desc"),
        icon: <Zap className="h-3.5 w-3.5 text-amber-500" />,
      }
    case "creator":
      return {
        label: translate("modes.creator.label"),
        desc: translate("modes.creator.desc"),
        icon: <Sparkles className="h-3.5 w-3.5 text-violet-500" />,
      }
    default:
      return {
        label: translate("modes.standard.label"),
        desc: translate("modes.standard.desc"),
        icon: <ShieldCheck className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />,
      }
  }
}

export function getBuiltinSlashCmds(
  translate: (k: string) => string = (k) => i18n.t(k),
): SlashCmdItem[] {
  return [
    { cmd: "/goal ", desc: translate("slashCmds.goal"), source: "builtin", category: "workflow" },
    { cmd: "/plan", desc: translate("slashCmds.plan"), source: "builtin", category: "workflow" },
    { cmd: "/plan off", desc: translate("slashCmds.planOff"), source: "builtin", category: "workflow" },
    { cmd: "/new", desc: translate("slashCmds.newSession"), source: "builtin", category: "session" },
    { cmd: "/compact", desc: translate("slashCmds.compact"), source: "builtin", category: "session" },
    { cmd: "/undo", desc: translate("slashCmds.undo"), source: "builtin", category: "session" },
    { cmd: "/export", desc: translate("slashCmds.exportMd"), source: "builtin", category: "session" },
    { cmd: "/mode standard", desc: translate("slashCmds.modeStandard"), source: "builtin", category: "workflow" },
    { cmd: "/mode harness", desc: translate("slashCmds.modeHarness"), source: "builtin", category: "workflow" },
    { cmd: "/mode ptc", desc: translate("slashCmds.modePtc"), source: "builtin", category: "workflow" },
    { cmd: "/mode minimal", desc: translate("slashCmds.modeMinimal"), source: "builtin", category: "workflow" },
    { cmd: "/mode creator", desc: translate("slashCmds.modeCreator"), source: "builtin", category: "workflow" },
    { cmd: "/jobs", desc: translate("slashCmds.jobs"), source: "builtin", category: "tools" },
    { cmd: "/files", desc: translate("slashCmds.files"), source: "builtin", category: "tools" },
    { cmd: "/preview", desc: translate("slashCmds.preview"), source: "builtin", category: "tools" },
    { cmd: "/settings", desc: translate("slashCmds.settings"), source: "builtin", category: "tools" },
    { cmd: "/harness", desc: translate("slashCmds.harness"), source: "builtin", category: "tools" },
    { cmd: "/memory", desc: translate("slashCmds.memory"), source: "builtin", category: "tools" },
    { cmd: "/trajectory", desc: translate("slashCmds.trajectory"), source: "builtin", category: "tools" },
    { cmd: "/models", desc: translate("slashCmds.models"), source: "builtin", category: "tools" },
    { cmd: "/plugins", desc: translate("slashCmds.plugins"), source: "builtin", category: "tools" },
  ]
}

export const BUILTIN_SLASH_CMDS: SlashCmdItem[] = getBuiltinSlashCmds()

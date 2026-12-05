import { Code2, ShieldCheck, Sparkles, Zap } from "lucide-react"
import type { SlashCmdItem } from "@/components/ai/ComposerParts"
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

export function modeDisplay(mode: AgentMode) {
  switch (mode) {
    case "harness":
      return {
        label: "Harness CEO",
        desc: "基于标准模式 + HA 强治理（任务租约 / 独立评审 / SubAgent·Team·Worker / SDK·ACP·A2A）",
        icon: <ShieldCheck className="h-3.5 w-3.5 text-emerald-600 dark:text-emerald-400" />,
      }
    case "ptc":
      return {
        label: "PTC 模式",
        desc: "程序化工具调用 · 单一 run_code 批量编排全部工具，极致省上下文",
        icon: <Code2 className="h-3.5 w-3.5 text-indigo-600 dark:text-indigo-400" />,
      }
    case "minimal":
      return {
        label: "极简模式",
        desc: "仅保留 Bash + 读图双原子工具 · 极低 Token 开销",
        icon: <Zap className="h-3.5 w-3.5 text-amber-500" />,
      }
    case "creator":
      return {
        label: "创造模式",
        desc: "基于标准模式 + Cordis 自扩展 · 现场编写/热加载 Java、TUI 与 GUI 插槽插件",
        icon: <Sparkles className="h-3.5 w-3.5 text-violet-500" />,
      }
    default:
      return {
        label: "标准模式",
        desc: "全能日常主力（文件/Shell/后台任务/联网/读图/Worktree/Goal/SubAgent & Fork）",
        icon: <ShieldCheck className="h-3.5 w-3.5 text-blue-600 dark:text-blue-400" />,
      }
  }
}

export const BUILTIN_SLASH_CMDS: SlashCmdItem[] = [
  { cmd: "/goal ", desc: "设定并激活自动续跑目标（最多 5 轮）", source: "builtin", category: "workflow" },
  { cmd: "/plan", desc: "开启计划模式（只读规划，不破坏缓存）", source: "builtin", category: "workflow" },
  { cmd: "/plan off", desc: "退出计划模式", source: "builtin", category: "workflow" },
  { cmd: "/new", desc: "清空上下文并新建会话", source: "builtin", category: "session" },
  { cmd: "/compact", desc: "压缩当前会话上下文（支持 /compact 保留重点）", source: "builtin", category: "session" },
  { cmd: "/undo", desc: "撤销上一轮文件修改", source: "builtin", category: "session" },
  { cmd: "/export", desc: "导出当前对话为 Markdown 文件", source: "builtin", category: "session" },
  { cmd: "/mode standard", desc: "切换至日常开发模式", source: "builtin", category: "workflow" },
  { cmd: "/mode harness", desc: "切换至项目治理模式", source: "builtin", category: "workflow" },
  { cmd: "/mode ptc", desc: "切换至脚本批处理模式", source: "builtin", category: "workflow" },
  { cmd: "/mode minimal", desc: "切换至轻量极简模式", source: "builtin", category: "workflow" },
  { cmd: "/mode creator", desc: "切换至插件扩展模式", source: "builtin", category: "workflow" },
  { cmd: "/jobs", desc: "在右侧工作区打开后台任务", source: "builtin", category: "tools" },
  { cmd: "/files", desc: "在右侧工作区打开文件树", source: "builtin", category: "tools" },
  { cmd: "/preview", desc: "在右侧工作区打开实时预览", source: "builtin", category: "tools" },
  { cmd: "/settings", desc: "打开统一设置中心", source: "builtin", category: "tools" },
  { cmd: "/harness", desc: "打开 Harness 控制面", source: "builtin", category: "tools" },
  { cmd: "/memory", desc: "打开长期记忆库", source: "builtin", category: "tools" },
  { cmd: "/trajectory", desc: "打开执行轨迹检查器", source: "builtin", category: "tools" },
  { cmd: "/models", desc: "打开模型与网关配置", source: "builtin", category: "tools" },
  { cmd: "/plugins", desc: "打开插件与技能中心", source: "builtin", category: "tools" },
]

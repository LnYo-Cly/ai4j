import {
  BarChart3,
  Brain,
  Check,
  Code2,
  Cpu,
  Download,
  GitBranch,
  Globe,
  Keyboard,
  Languages,
  MessageSquare,
  Minimize2,
  Moon,
  PanelLeft,
  PanelRight,
  Plus,
  Puzzle,
  Search,
  Settings,
  ShieldCheck,
  Sparkles,
  Sun,
  Undo2,
  Zap,
} from "lucide-react"
import { useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import { Dialog, DialogContent, DialogTitle } from "@/components/ui/dialog"
import { Kbd } from "@/components/ui/kbd"
import { HighlightText } from "@/components/ui/marker"
import { useImeGuard } from "@/hooks/useImeGuard"
import { toggleAppLanguage } from "@/i18n"
import { cn, formatRelativeTime } from "@/lib/utils"
import type { AgentMode, NavPage, SessionListItem, WorkbenchTab } from "@/types"

export interface CommandPaletteModalProps {
  open: boolean
  onClose: () => void
  isMac: boolean
  mode: AgentMode
  theme: "light" | "dark"
  sidebarOpen: boolean
  rightDockOpen: boolean
  sessions: SessionListItem[]
  activeSessionId: string | null
  onNewSession: () => void
  onCompact: () => void
  onUndo: () => void
  onExportMarkdown: () => void
  onOpenDistillKnowledge?: () => void
  onToggleTheme: () => void
  onToggleSidebar: () => void
  onToggleRightDock: () => void
  onOpenPreview: () => void
  onOpenShortcuts: () => void
  onNavigate: (page: NavPage, tab?: WorkbenchTab) => void
  onChangeMode: (mode: AgentMode) => void
  onResumeSession: (sessionId: string) => void
}

interface PaletteItem {
  id: string
  group: "quick" | "nav" | "mode" | "session"
  title: string
  subtitle?: string
  keywords?: string
  shortcut?: string
  badge?: string
  active?: boolean
  icon: React.ReactNode
  run: () => void
}

const GROUP_LABELS: Record<PaletteItem["group"], string> = {
  quick: "快捷操作",
  nav: "页面导航",
  mode: "模式预设",
  session: "最近会话",
}

const GROUP_ORDER: PaletteItem["group"][] = ["quick", "nav", "mode", "session"]

function cleanSessionTitle(s: SessionListItem): string {
  const raw = (s.summary || "")
    .replace(/^#+\s*/g, "")
    .replace(/^Goal\s+Continue the current coding session\.?\s*/i, "")
    .trim()
  if (!raw || /^constraints\s*(&|and)\s*preferences/i.test(raw) || raw === s.sessionId) {
    return "未命名会话"
  }
  return raw
}

function fuzzyScore(text: string, query: string): number {
  const target = text.toLowerCase()
  const q = query.toLowerCase().trim()
  if (!q) return 1
  if (target === q) return 100
  if (target.startsWith(q)) return 80
  const idx = target.indexOf(q)
  if (idx >= 0) return 60 - Math.min(20, idx)
  // Ordered subsequence match
  let ti = 0
  let qi = 0
  let gaps = 0
  while (ti < target.length && qi < q.length) {
    if (target[ti] === q[qi]) {
      qi++
    } else if (qi > 0) {
      gaps++
    }
    ti++
  }
  if (qi < q.length) return 0
  return Math.max(10, 40 - gaps)
}

export function CommandPaletteModal({
  open,
  onClose,
  isMac,
  mode,
  theme,
  sidebarOpen,
  rightDockOpen,
  sessions,
  activeSessionId,
  onNewSession,
  onCompact,
  onUndo,
  onExportMarkdown,
  onOpenDistillKnowledge,
  onToggleTheme,
  onToggleSidebar,
  onToggleRightDock,
  onOpenPreview,
  onOpenShortcuts,
  onNavigate,
  onChangeMode,
  onResumeSession,
}: CommandPaletteModalProps) {
  const { t, i18n } = useTranslation()
  const isEn = i18n.language?.startsWith("en")
  const [query, setQuery] = useState("")
  const [selectedIndex, setSelectedIndex] = useState(0)
  const searchIme = useImeGuard()
  const inputRef = useRef<HTMLInputElement | null>(null)
  const itemRefs = useRef<Array<HTMLButtonElement | null>>([])
  const mod = isMac ? "⌘" : "Ctrl+"

  useEffect(() => {
    if (!open) return
    setQuery("")
    setSelectedIndex(0)
    const id = window.requestAnimationFrame(() => inputRef.current?.focus())
    return () => window.cancelAnimationFrame(id)
  }, [open])

  const allItems = useMemo<PaletteItem[]>(() => {
    const items: PaletteItem[] = [
      // Quick Actions
      {
        id: "quick:language",
        group: "quick",
        title: t("palette.switchLanguage"),
        subtitle: isEn ? "Current: English -> 简体中文" : "当前：简体中文 -> English",
        keywords: "language locale i18n english chinese 语言 英文 中文",
        badge: isEn ? "EN" : "中文",
        icon: <Languages className="h-4 w-4 text-blue-500" />,
        run: () => {
          toggleAppLanguage()
        },
      },
      {
        id: "quick:new",
        group: "quick",
        title: t("sidebar.newSession"),
        subtitle: isEn ? "Clear context and start a fresh chat" : "清空当前上下文并开启新会话",
        keywords: "new session clear chat 新建 会话",
        shortcut: `${mod}Shift+N`,
        icon: <Plus className="h-4 w-4 text-blue-500" />,
        run: onNewSession,
      },
      {
        id: "quick:compact",
        group: "quick",
        title: "压缩上下文",
        subtitle: "摘要历史消息以释放上下文窗口",
        keywords: "compact context memory 压缩 上下文",
        shortcut: "/compact",
        icon: <Minimize2 className="h-4 w-4 text-amber-500" />,
        run: onCompact,
      },
      {
        id: "quick:undo",
        group: "quick",
        title: "撤销上一轮修改",
        subtitle: "回滚最近一轮文件变更检查点",
        keywords: "undo revert checkpoint 撤销 回滚",
        shortcut: "/undo",
        icon: <Undo2 className="h-4 w-4 text-zinc-500" />,
        run: onUndo,
      },
      {
        id: "quick:export",
        group: "quick",
        title: "导出对话为 Markdown",
        subtitle: "下载包含对话与工具摘要的 .md 文件",
        keywords: "export markdown download 导出 下载",
        shortcut: "/export",
        icon: <Download className="h-4 w-4 text-emerald-500" />,
        run: onExportMarkdown,
      },
      ...(onOpenDistillKnowledge ? [{ id: "quick:distill-kb", group: "quick" as const, title: t("knowledgeV2.palette.distillTitle"), subtitle: t("knowledgeV2.palette.distillSubtitle"), keywords: "distill knowledge card kb 提炼 沉淀 知识 卡片", icon: <Sparkles className="h-4 w-4 text-blue-500" />, run: onOpenDistillKnowledge }] : []),
      {
        id: "quick:theme",
        group: "quick",
        title: "切换明暗主题",
        subtitle: theme === "light" ? "切换至深色外观" : "切换至浅色外观",
        keywords: "theme dark light appearance 主题 深色 浅色",
        icon:
          theme === "light" ? (
            <Moon className="h-4 w-4 text-zinc-500" />
          ) : (
            <Sun className="h-4 w-4 text-amber-400" />
          ),
        run: onToggleTheme,
      },
      {
        id: "quick:sidebar",
        group: "quick",
        title: "切换左侧栏",
        subtitle: sidebarOpen ? "收起左侧边栏为图标轨" : "展开完整左侧边栏",
        keywords: "sidebar left panel 侧边栏 左侧栏",
        icon: <PanelLeft className="h-4 w-4 text-zinc-500" />,
        run: onToggleSidebar,
      },
      {
        id: "quick:dock",
        group: "quick",
        title: "切换右侧 Dock",
        subtitle: rightDockOpen ? "收起文件 / 交付物 / 预览 / 任务面板" : "展开文件 / 交付物 / 预览 / 任务面板",
        keywords: "right dock files deliverables preview jobs 右侧栏 工作区",
        shortcut: `${mod}B`,
        icon: <PanelRight className="h-4 w-4 text-zinc-500" />,
        run: onToggleRightDock,
      },
      {
        id: "quick:preview",
        group: "quick",
        title: "打开实时预览",
        subtitle: "在右侧 Dock 打开本地服务或工作区 HTML 实时预览",
        keywords: "preview live web html iframe localhost report 实时预览 预览",
        shortcut: "/preview",
        icon: <Globe className="h-4 w-4 text-blue-500" />,
        run: onOpenPreview,
      },
      {
        id: "quick:shortcuts",
        group: "quick",
        title: "打开快捷键速查",
        subtitle: "查看全部全局与对话键盘快捷键",
        keywords: "shortcuts keys help 快捷键 帮助",
        shortcut: `${mod}/`,
        icon: <Keyboard className="h-4 w-4 text-zinc-500" />,
        run: onOpenShortcuts,
      },

      // Navigation
      {
        id: "nav:chat",
        group: "nav",
        title: "对话",
        subtitle: "返回主对话工作台",
        keywords: "chat workbench conversation 对话 聊天",
        icon: <MessageSquare className="h-4 w-4 text-zinc-500" />,
        run: () => onNavigate("workbench", "chat"),
      },
      {
        id: "nav:trajectory",
        group: "nav",
        title: "执行轨迹",
        subtitle: "查看 5 泳道执行轨迹与请求计时",
        keywords: "trajectory trace timeline 轨迹 时间线",
        icon: <GitBranch className="h-4 w-4 text-zinc-500" />,
        run: () => onNavigate("workbench", "trajectory"),
      },
      {
        id: "nav:stats",
        group: "nav",
        title: "统计",
        subtitle: "查看会话遥测、Token 与前缀缓存命中率",
        keywords: "stats telemetry tokens cache 统计 遥测",
        icon: <BarChart3 className="h-4 w-4 text-zinc-500" />,
        run: () => onNavigate("workbench", "stats"),
      },
      {
        id: "nav:harness",
        group: "nav",
        title: "Harness 治理",
        subtitle: "打开 Harness 控制面、任务租约与多节点视图",
        keywords: "harness control plane governance 治理 控制面",
        icon: <ShieldCheck className="h-4 w-4 text-emerald-500" />,
        run: () => onNavigate("harness"),
      },
      {
        id: "nav:memory",
        group: "nav",
        title: t("sidebar.memoryExplorer"),
        subtitle: t("memory.subtitle"),
        keywords: "memory brain claude knowledge 记忆 记忆库",
        icon: <Brain className="h-4 w-4 text-violet-500" />,
        run: () => onNavigate("memory"),
      },
      {
        id: "nav:plugins",
        group: "nav",
        title: "插件与 MCP",
        subtitle: "管理已安装插件、插件市场与 MCP 网关",
        keywords: "plugins mcp marketplace skills 插件 市场 技能",
        icon: <Puzzle className="h-4 w-4 text-zinc-500" />,
        run: () => onNavigate("plugins"),
      },
      {
        id: "nav:models",
        group: "nav",
        title: "模型与连接",
        subtitle: "配置模型提供商、协议与推理强度",
        keywords: "models provider api key 模型 提供商 连接",
        icon: <Cpu className="h-4 w-4 text-zinc-500" />,
        run: () => onNavigate("models"),
      },
      {
        id: "nav:settings",
        group: "nav",
        title: "系统设置",
        subtitle: "调整界面宽度、联网搜索与插件偏好",
        keywords: "settings preferences config 设置 配置",
        icon: <Settings className="h-4 w-4 text-zinc-500" />,
        run: () => onNavigate("settings"),
      },

      // Mode Presets
      {
        id: "mode:standard",
        group: "mode",
        title: "切换 Standard 标准模式",
        subtitle: "全能日常主力（文件 / Shell / 联网 / 读图 / SubAgent）",
        keywords: "mode standard build 标准 模式",
        active: mode === "standard" || mode === "build",
        badge: mode === "standard" || mode === "build" ? "当前" : undefined,
        icon: <ShieldCheck className="h-4 w-4 text-blue-500" />,
        run: () => onChangeMode("standard"),
      },
      {
        id: "mode:harness",
        group: "mode",
        title: "切换 Harness CEO 模式",
        subtitle: "标准模式 + HA 强治理（任务租约 / 独立评审 / 团队协作）",
        keywords: "mode harness ceo 治理 模式",
        active: mode === "harness",
        badge: mode === "harness" ? "当前" : undefined,
        icon: <ShieldCheck className="h-4 w-4 text-emerald-500" />,
        run: () => onChangeMode("harness"),
      },
      {
        id: "mode:ptc",
        group: "mode",
        title: "切换 PTC 模式",
        subtitle: "程序化工具调用 · 单一 run_code 批量编排全部工具",
        keywords: "mode ptc programmatic tool 编排 模式",
        active: mode === "ptc",
        badge: mode === "ptc" ? "当前" : undefined,
        icon: <Code2 className="h-4 w-4 text-indigo-500" />,
        run: () => onChangeMode("ptc"),
      },
      {
        id: "mode:minimal",
        group: "mode",
        title: "切换 Minimal 极简模式",
        subtitle: "仅保留 Bash + 读图双原子工具 · 极低 Token 开销",
        keywords: "mode minimal light 极简 模式",
        active: mode === "minimal",
        badge: mode === "minimal" ? "当前" : undefined,
        icon: <Zap className="h-4 w-4 text-amber-500" />,
        run: () => onChangeMode("minimal"),
      },
      {
        id: "mode:creator",
        group: "mode",
        title: "切换 Creator 创造模式",
        subtitle: "现场编写并热加载 Java、TUI 与 GUI 插槽插件",
        keywords: "mode creator plugin 创造 模式 插件",
        active: mode === "creator",
        badge: mode === "creator" ? "当前" : undefined,
        icon: <Sparkles className="h-4 w-4 text-violet-500" />,
        run: () => onChangeMode("creator"),
      },
    ]

    // Recent Sessions
    const activeSessions = sessions.filter((s) => !s.archived)
    for (const s of activeSessions) {
      const title = cleanSessionTitle(s)
      const isCurrent = s.sessionId === activeSessionId
      const rel = formatRelativeTime(s.updatedAt)
      items.push({
        id: `session:${s.sessionId}`,
        group: "session",
        title,
        subtitle: [s.model, rel].filter(Boolean).join(" · ") || s.sessionId.slice(0, 12),
        keywords: `${s.sessionId} ${s.model || ""} session 会话`,
        badge: isCurrent ? "当前" : undefined,
        active: isCurrent,
        icon: <MessageSquare className="h-4 w-4 text-zinc-400" />,
        run: () => onResumeSession(s.sessionId),
      })
    }

    return items
  }, [
    activeSessionId,
    mod,
    mode,
    onChangeMode,
    onCompact,
    onExportMarkdown,
    onOpenDistillKnowledge,
    onNavigate,
    onNewSession,
    onOpenPreview,
    onOpenShortcuts,
    onResumeSession,
    onToggleRightDock,
    onToggleSidebar,
    onToggleTheme,
    onUndo,
    rightDockOpen,
    sessions,
    sidebarOpen,
    theme,
  ])

  const filtered = useMemo(() => {
    const q = query.trim()
    if (!q) {
      let sessionSeen = 0
      return allItems.filter((item) => {
        if (item.group === "session") {
          sessionSeen++
          return sessionSeen <= 8
        }
        return true
      })
    }
    const scored = allItems
      .map((item) => {
        const score = Math.max(
          fuzzyScore(item.title, q) * 1.2,
          fuzzyScore(item.subtitle || "", q),
          fuzzyScore(item.keywords || "", q) * 0.9,
        )
        return { item, score }
      })
      .filter((x) => x.score > 0)
      .sort((a, b) => b.score - a.score)
    return scored.map((x) => x.item)
  }, [allItems, query])

  const grouped = useMemo(() => {
    const map = new Map<PaletteItem["group"], PaletteItem[]>()
    for (const g of GROUP_ORDER) map.set(g, [])
    for (const item of filtered) {
      map.get(item.group)?.push(item)
    }
    const flat: PaletteItem[] = []
    const sections: Array<{ group: PaletteItem["group"]; label: string; items: Array<{ item: PaletteItem; flatIndex: number }> }> = []
    for (const g of GROUP_ORDER) {
      const list = map.get(g) ?? []
      if (list.length === 0) continue
      const entries = list.map((item) => {
        const flatIndex = flat.length
        flat.push(item)
        return { item, flatIndex }
      })
      sections.push({ group: g, label: GROUP_LABELS[g], items: entries })
    }
    return { flat, sections }
  }, [filtered])

  useEffect(() => { setSelectedIndex(0) }, [query])
  useEffect(() => { itemRefs.current[selectedIndex]?.scrollIntoView({ block: "nearest" }) }, [selectedIndex])

  const executeItem = (item: PaletteItem) => {
    onClose()
    item.run()
  }

  return (
    <Dialog open={open} onOpenChange={(next) => !next && onClose()}>
      <DialogContent hideClose placement="top" aria-label="全局命令面板" className="flex max-w-xl flex-col overflow-hidden p-0">
        <DialogTitle className="sr-only">全局命令面板</DialogTitle>
        {/* Search Input */}
        <div className="flex items-center gap-2.5 border-b border-zinc-200/80 px-4 py-3 dark:border-zinc-800">
          <Search className="h-4 w-4 shrink-0 text-zinc-400" />
          <input
            ref={inputRef}
            type="text"
            data-focus-ring="none"
            value={query}
            onChange={(e) => setQuery(e.target.value)}
            {...searchIme.compositionProps}
            onKeyDown={(e) => {
              if (searchIme.shouldIgnoreKeyDown(e)) return
              const total = grouped.flat.length
              if (e.key === "ArrowDown") {
                e.preventDefault()
                if (total > 0) setSelectedIndex((i) => (i + 1) % total)
              } else if (e.key === "ArrowUp") {
                e.preventDefault()
                if (total > 0) setSelectedIndex((i) => (i - 1 + total) % total)
              } else if (e.key === "Enter") {
                e.preventDefault()
                const picked = grouped.flat[Math.min(selectedIndex, Math.max(0, total - 1))]
                if (picked) executeItem(picked)
              } else if (e.key === "Escape") {
                e.preventDefault()
                onClose()
              }
            }}
            placeholder="搜索命令、页面、模式或最近会话..."
            className="min-w-0 flex-1 bg-transparent text-[14px] text-zinc-900 placeholder:text-zinc-400 focus:outline-none dark:text-zinc-100 dark:placeholder:text-zinc-500"
          />
          <Kbd size="xs">Esc</Kbd>
        </div>

        {/* Grouped Results */}
        <div className="ai4j-scroll-fade-y max-h-[56vh] overflow-y-auto p-2">
          {grouped.flat.length === 0 ? (
            <div className="py-10 text-center text-[13px] text-zinc-400">
              未找到匹配「{query}」的命令或会话
            </div>
          ) : (
            <div className="space-y-3">
              {grouped.sections.map((section) => (
                <div key={section.group}>
                  <div className="px-2.5 pb-1 text-[11px] font-medium text-zinc-400 dark:text-zinc-500">
                    {section.label}
                  </div>
                  <div className="space-y-0.5">
                    {section.items.map(({ item, flatIndex }) => {
                      const selected = flatIndex === selectedIndex
                      return (
                        <button
                          key={item.id}
                          ref={(el) => {
                            itemRefs.current[flatIndex] = el
                          }}
                          type="button"
                          onMouseEnter={() => setSelectedIndex(flatIndex)}
                          onClick={() => executeItem(item)}
                          className={cn(
                            "flex w-full items-center justify-between gap-3 rounded-xl px-2.5 py-2 text-left transition-colors cursor-pointer",
                            selected
                              ? "bg-zinc-100 text-zinc-950 dark:bg-zinc-800/90 dark:text-zinc-50"
                              : "text-zinc-700 hover:bg-zinc-50 dark:text-zinc-300 dark:hover:bg-zinc-800/50",
                          )}
                        >
                          <div className="flex min-w-0 flex-1 items-center gap-2.5">
                            <span className="flex h-7 w-7 shrink-0 items-center justify-center rounded-lg border border-zinc-200/80 bg-white dark:border-zinc-700/80 dark:bg-zinc-900">
                              {item.icon}
                            </span>
                            <div className="min-w-0 flex-1">
                              <div className="flex items-center gap-2">
                                <span className="truncate text-[13px] font-medium">
                                  <HighlightText text={item.title} query={query} />
                                </span>
                                {item.badge && (
                                  <span className="inline-flex shrink-0 items-center gap-0.5 rounded-full bg-blue-50 px-1.5 py-0 text-[10px] font-medium text-blue-600 dark:bg-blue-500/16 dark:text-blue-400">
                                    {item.active && <Check className="h-2.5 w-2.5" />}
                                    {item.badge}
                                  </span>
                                )}
                              </div>
                              {item.subtitle && (
                                <div className="truncate text-[11.5px] text-zinc-400 dark:text-zinc-500">
                                  <HighlightText text={item.subtitle} query={query} />
                                </div>
                              )}
                            </div>
                          </div>
                          {item.shortcut && <Kbd size="xs">{item.shortcut}</Kbd>}
                        </button>
                      )
                    })}
                  </div>
                </div>
              ))}
            </div>
          )}
        </div>

        {/* Quiet Footer */}
        <div className="flex items-center justify-between border-t border-zinc-100 bg-[#FAFAFB] px-4 py-2 text-[11px] text-zinc-400 dark:border-zinc-800/80 dark:bg-[#0C0C0E]">
          <div className="flex items-center gap-3">
            <span className="inline-flex items-center gap-1">
              <Kbd size="xs">↑↓</Kbd>
              <span>选择</span>
            </span>
            <span className="inline-flex items-center gap-1">
              <Kbd size="xs">↵</Kbd>
              <span>执行</span>
            </span>
            <span className="inline-flex items-center gap-1">
              <Kbd size="xs">Esc</Kbd>
              <span>关闭</span>
            </span>
          </div>
          <span className="font-mono">{grouped.flat.length} 项</span>
        </div>
      </DialogContent>
    </Dialog>
  )
}

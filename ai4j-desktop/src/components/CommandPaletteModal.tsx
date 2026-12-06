import {
  BarChart3,
  Brain,
  Check,
  Code2,
  Cpu,
  Database,
  Download,
  Folder,
  FolderX,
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
import { isNoProjectWorkspace, NO_PROJECT_WORKSPACE_ID, sanitizeSessionTitle } from "@/lib/sessionTitle"
import { cn, formatRelativeTime } from "@/lib/utils"
import type { AgentMode, NavPage, SessionListItem, SessionSnapshot, WorkbenchTab } from "@/types"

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
  workspaces?: SessionSnapshot[]
  activeWorkspacePath?: string | null
  onSelectWorkspace?: (workspacePath: string) => void
  models?: string[]
  activeModel?: string
  onSelectModel?: (model: string) => void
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

type GroupId = "quick" | "workspace" | "model" | "nav" | "mode" | "session"

interface PaletteItem {
  id: string
  group: GroupId
  title: string
  subtitle?: string
  keywords?: string
  shortcut?: string
  badge?: string
  active?: boolean
  icon: React.ReactNode
  run: () => void
}

const GROUP_ORDER: GroupId[] = ["quick", "workspace", "model", "nav", "mode", "session"]

function fuzzyScore(text: string, query: string): number {
  const target = text.toLowerCase()
  const q = query.toLowerCase().trim()
  if (!q) return 1
  if (target === q) return 100
  if (target.startsWith(q)) return 80
  const idx = target.indexOf(q)
  if (idx >= 0) return 60 - Math.min(20, idx)
  let ti = 0
  let qi = 0
  let gaps = 0
  while (ti < target.length && qi < q.length) {
    if (target[ti] === q[qi]) qi++
    else if (qi > 0) gaps++
    ti++
  }
  return qi < q.length ? 0 : Math.max(10, 40 - gaps)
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
  workspaces = [],
  activeWorkspacePath,
  onSelectWorkspace,
  models = [],
  activeModel,
  onSelectModel,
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

  const groupLabels: Record<GroupId, string> = useMemo(
    () => ({
      quick: t("palette.groupActions"),
      workspace: t("palette.groupWorkspaces"),
      model: t("palette.groupModels"),
      nav: t("palette.groupNav"),
      mode: isEn ? "Mode Presets" : "模式预设",
      session: t("palette.groupSessions"),
    }),
    [t, isEn],
  )

  const currentTag = t("workspacePicker.currentBadge")

  const allItems = useMemo<PaletteItem[]>(() => {
    const items: PaletteItem[] = [
      { id: "quick:language", group: "quick", title: t("palette.switchLanguage"), subtitle: isEn ? "English -> 简体中文" : "简体中文 -> English", keywords: "language locale i18n english chinese 语言 英文 中文", badge: isEn ? "EN" : "中文", icon: <Languages className="h-4 w-4 text-[var(--ai4j-accent)]" />, run: () => toggleAppLanguage() },
      { id: "quick:new", group: "quick", title: t("sidebar.newSession"), subtitle: isEn ? "Start a fresh chat" : "清空上下文开启新会话", keywords: "new session clear chat 新建 会话", shortcut: `${mod}Shift+N`, icon: <Plus className="h-4 w-4 text-[var(--ai4j-accent)]" />, run: onNewSession },
      { id: "quick:compact", group: "quick", title: isEn ? "Compact Context" : "压缩上下文", subtitle: isEn ? "Summarize history to free context window" : "摘要历史消息释放上下文", keywords: "compact context memory 压缩 上下文", shortcut: "/compact", icon: <Minimize2 className="h-4 w-4 text-amber-500" />, run: onCompact },
      { id: "quick:undo", group: "quick", title: t("header.undoRecent"), subtitle: isEn ? "Revert last file edit checkpoint" : "回滚最近一轮文件变更", keywords: "undo revert checkpoint 撤销 回滚", shortcut: "/undo", icon: <Undo2 className="h-4 w-4 text-[var(--ai4j-text-muted)]" />, run: onUndo },
      { id: "quick:export", group: "quick", title: isEn ? "Export Markdown" : "导出对话为 Markdown", subtitle: isEn ? "Download transcript as .md" : "下载包含对话与工具摘要的 .md", keywords: "export markdown download 导出 下载", shortcut: "/export", icon: <Download className="h-4 w-4 text-emerald-500" />, run: onExportMarkdown },
      ...(onOpenDistillKnowledge ? [{ id: "quick:distill-kb", group: "quick" as const, title: t("knowledgeV2.palette.distillTitle"), subtitle: t("knowledgeV2.palette.distillSubtitle"), keywords: "distill knowledge card kb 提炼 沉淀 知识 卡片", icon: <Sparkles className="h-4 w-4 text-[var(--ai4j-accent)]" />, run: onOpenDistillKnowledge }] : []),
      { id: "quick:theme", group: "quick", title: isEn ? "Toggle Light / Dark" : "切换明暗主题", subtitle: theme === "light" ? (isEn ? "Switch to dark" : "切换至深色") : isEn ? "Switch to light" : "切换至浅色", keywords: "theme dark light appearance 主题 深色 浅色", icon: theme === "light" ? <Moon className="h-4 w-4 text-[var(--ai4j-text-muted)]" /> : <Sun className="h-4 w-4 text-amber-400" />, run: onToggleTheme },
      { id: "quick:sidebar", group: "quick", title: isEn ? "Toggle Sidebar" : "切换左侧栏", subtitle: sidebarOpen ? (isEn ? "Collapse sidebar" : "收起左侧边栏") : isEn ? "Expand sidebar" : "展开左侧边栏", keywords: "sidebar left panel 侧边栏 左侧栏", icon: <PanelLeft className="h-4 w-4 text-[var(--ai4j-text-muted)]" />, run: onToggleSidebar },
      { id: "quick:dock", group: "quick", title: isEn ? "Toggle Right Dock" : "切换右侧 Dock", subtitle: isEn ? "Changes, Files, Preview & Jobs" : "变更、文件、预览与后台任务", keywords: "right dock files changes preview jobs 右侧栏 工作区", shortcut: `${mod}B`, icon: <PanelRight className="h-4 w-4 text-[var(--ai4j-text-muted)]" />, run: onToggleRightDock },
      { id: "quick:preview", group: "quick", title: isEn ? "Open Live Preview" : "打开实时预览", subtitle: isEn ? "Preview localhost or HTML report" : "打开本地服务或 HTML 预览", keywords: "preview live web html iframe localhost report 实时预览 预览", shortcut: "/preview", icon: <Globe className="h-4 w-4 text-[var(--ai4j-accent)]" />, run: onOpenPreview },
      { id: "quick:shortcuts", group: "quick", title: isEn ? "Keyboard Shortcuts" : "打开快捷键速查", subtitle: isEn ? "View all keyboard shortcuts" : "查看全部键盘快捷键", keywords: "shortcuts keys help 快捷键 帮助", shortcut: `${mod}/`, icon: <Keyboard className="h-4 w-4 text-[var(--ai4j-text-muted)]" />, run: onOpenShortcuts },
      // Navigation
      { id: "nav:chat", group: "nav", title: isEn ? "Chat Workbench" : "对话工作台", keywords: "chat workbench conversation 对话 聊天", icon: <MessageSquare className="h-4 w-4 text-[var(--ai4j-text-muted)]" />, run: () => onNavigate("workbench", "chat") },
      { id: "nav:trajectory", group: "nav", title: t("header.trajectoryTitle"), subtitle: isEn ? "5-lane execution timeline" : "5 泳道执行轨迹与计时", keywords: "trajectory trace timeline 轨迹 时间线", icon: <GitBranch className="h-4 w-4 text-[var(--ai4j-text-muted)]" />, run: () => onNavigate("workbench", "trajectory") },
      { id: "nav:stats", group: "nav", title: t("settingsNav.usageAndCost"), subtitle: isEn ? "Tokens, cache hits & spend" : "Token 用量、缓存与成本", keywords: "stats usage cost telemetry tokens cache 用量 成本 统计", icon: <BarChart3 className="h-4 w-4 text-[var(--ai4j-text-muted)]" />, run: () => onNavigate("workbench", "stats") },
      { id: "nav:harness", group: "nav", title: isEn ? "Harness Control" : "Harness 治理", keywords: "harness control plane governance 治理 控制面", icon: <ShieldCheck className="h-4 w-4 text-emerald-500" />, run: () => onNavigate("harness") },
      { id: "nav:knowledge", group: "nav", title: t("knowledge.pageTitle"), subtitle: t("knowledge.chat.paletteSubtitle"), keywords: "knowledge kb rag wiki dataset docs 知识库 文档 检索", icon: <Database className="h-4 w-4 text-[var(--ai4j-accent)]" />, run: () => onNavigate("knowledge") },
      { id: "nav:memory", group: "nav", title: t("sidebar.memoryExplorer"), keywords: "memory brain claude 记忆 记忆库", icon: <Brain className="h-4 w-4 text-violet-500" />, run: () => onNavigate("memory") },
      { id: "nav:plugins", group: "nav", title: isEn ? "Plugins & Skills" : "插件与技能", keywords: "plugins mcp marketplace skills 插件 市场 技能", icon: <Puzzle className="h-4 w-4 text-[var(--ai4j-text-muted)]" />, run: () => onNavigate("plugins") },
      { id: "nav:models", group: "nav", title: isEn ? "Models & Connections" : "模型与连接", keywords: "models provider api key 模型 提供商 连接", icon: <Cpu className="h-4 w-4 text-[var(--ai4j-text-muted)]" />, run: () => onNavigate("models") },
      { id: "nav:settings", group: "nav", title: t("sidebar.settings"), keywords: "settings preferences config 设置 配置", icon: <Settings className="h-4 w-4 text-[var(--ai4j-text-muted)]" />, run: () => onNavigate("settings") },
      // Mode presets
      ...([
        { id: "standard", label: "Standard", descZh: "全能日常主力", descEn: "General-purpose coding & tools", icon: <ShieldCheck className="h-4 w-4 text-[var(--ai4j-accent)]" />, match: mode === "standard" || mode === "build" },
        { id: "harness", label: "Harness CEO", descZh: "标准模式 + HA 强治理", descEn: "Standard + HA lease & review gates", icon: <ShieldCheck className="h-4 w-4 text-emerald-500" />, match: mode === "harness" },
        { id: "ptc", label: "PTC", descZh: "程序化工具调用", descEn: "Programmatic tool orchestration", icon: <Code2 className="h-4 w-4 text-indigo-500" />, match: mode === "ptc" },
        { id: "minimal", label: "Minimal", descZh: "极简低开销模式", descEn: "Minimal Bash + vision toolset", icon: <Zap className="h-4 w-4 text-amber-500" />, match: mode === "minimal" },
        { id: "creator", label: "Creator", descZh: "插件现场开发与热加载", descEn: "Build & hot-reload plugins", icon: <Sparkles className="h-4 w-4 text-violet-500" />, match: mode === "creator" },
      ] as const).map((m) => ({
        id: `mode:${m.id}`, group: "mode" as const, title: isEn ? `Mode: ${m.label}` : `切换 ${m.label} 模式`,
        subtitle: isEn ? m.descEn : m.descZh, keywords: `mode ${m.id} ${m.label} 模式`,
        active: m.match, badge: m.match ? currentTag : undefined, icon: m.icon, run: () => onChangeMode(m.id as AgentMode),
      })),
    ]

    // Workspaces + No Project (Omnibox switching)
    if (onSelectWorkspace) {
      const noProjActive = isNoProjectWorkspace(activeWorkspacePath)
      items.push({
        id: `ws:${NO_PROJECT_WORKSPACE_ID}`,
        group: "workspace",
        title: t("workspacePicker.noProject"),
        subtitle: t("workspacePicker.noProjectDesc"),
        keywords: "no project general chat 无工作区 通用对话",
        active: noProjActive,
        badge: noProjActive ? currentTag : undefined,
        icon: <FolderX className="h-4 w-4 text-[var(--ai4j-text-muted)]" />,
        run: () => onSelectWorkspace(NO_PROJECT_WORKSPACE_ID),
      })
      for (const ws of workspaces) {
        if (isNoProjectWorkspace(ws.workspace)) continue
        const isCurrent = ws.workspace === activeWorkspacePath
        items.push({
          id: `ws:${ws.workspace}`,
          group: "workspace",
          title: ws.workspaceName || ws.workspace,
          subtitle: ws.workspace,
          keywords: `workspace project repo ${ws.workspaceName} ${ws.workspace} 工作区`,
          active: isCurrent,
          badge: isCurrent ? currentTag : undefined,
          icon: <Folder className="h-4 w-4 text-[var(--ai4j-accent)]" />,
          run: () => onSelectWorkspace(ws.workspace),
        })
      }
    }

    // Models (Omnibox quick switch)
    if (onSelectModel && models.length > 0) {
      for (const m of models) {
        const isCurrent = m === activeModel
        items.push({
          id: `model:${m}`,
          group: "model",
          title: m,
          keywords: `model llm ${m} 模型`,
          active: isCurrent,
          badge: isCurrent ? currentTag : undefined,
          icon: <Cpu className="h-4 w-4 text-[var(--ai4j-accent)]" />,
          run: () => onSelectModel(m),
        })
      }
    }

    // Recent Sessions
    for (const s of sessions.filter((x) => !x.archived)) {
      const title = sanitizeSessionTitle(s.summary, s.sessionId, isEn ? "Untitled chat" : "未命名会话")
      const isCurrent = s.sessionId === activeSessionId
      const rel = formatRelativeTime(s.updatedAt)
      items.push({
        id: `session:${s.sessionId}`,
        group: "session",
        title,
        subtitle: [s.model, rel].filter(Boolean).join(" · ") || s.sessionId.slice(0, 12),
        keywords: `${s.sessionId} ${s.model || ""} session 会话`,
        badge: isCurrent ? currentTag : undefined,
        active: isCurrent,
        icon: <MessageSquare className="h-4 w-4 text-[var(--ai4j-text-dim)]" />,
        run: () => onResumeSession(s.sessionId),
      })
    }

    return items
  }, [
    activeModel,
    activeSessionId,
    activeWorkspacePath,
    currentTag,
    isEn,
    mod,
    mode,
    models,
    onChangeMode,
    onCompact,
    onExportMarkdown,
    onNavigate,
    onNewSession,
    onOpenDistillKnowledge,
    onOpenPreview,
    onOpenShortcuts,
    onResumeSession,
    onSelectModel,
    onSelectWorkspace,
    onToggleRightDock,
    onToggleSidebar,
    onToggleTheme,
    onUndo,
    sessions,
    sidebarOpen,
    t,
    theme,
    workspaces,
  ])

  const filtered = useMemo(() => {
    const q = query.trim()
    if (!q) {
      let sessionSeen = 0
      let wsSeen = 0
      let modelSeen = 0
      return allItems.filter((item) => {
        if (item.group === "session") return ++sessionSeen <= 6
        if (item.group === "workspace") return ++wsSeen <= 5
        if (item.group === "model") return ++modelSeen <= 4
        return true
      })
    }
    return allItems
      .map((item) => ({
        item,
        score: Math.max(
          fuzzyScore(item.title, q) * 1.2,
          fuzzyScore(item.subtitle || "", q),
          fuzzyScore(item.keywords || "", q) * 0.9,
        ),
      }))
      .filter((x) => x.score > 0)
      .sort((a, b) => b.score - a.score)
      .map((x) => x.item)
  }, [allItems, query])

  const grouped = useMemo(() => {
    const map = new Map<GroupId, PaletteItem[]>()
    for (const g of GROUP_ORDER) map.set(g, [])
    for (const item of filtered) map.get(item.group)?.push(item)
    const flat: PaletteItem[] = []
    const sections: Array<{ group: GroupId; label: string; items: Array<{ item: PaletteItem; flatIndex: number }> }> = []
    for (const g of GROUP_ORDER) {
      const list = map.get(g) ?? []
      if (list.length === 0) continue
      const entries = list.map((item) => {
        const flatIndex = flat.length
        flat.push(item)
        return { item, flatIndex }
      })
      sections.push({ group: g, label: groupLabels[g], items: entries })
    }
    return { flat, sections }
  }, [filtered, groupLabels])

  useEffect(() => { setSelectedIndex(0) }, [query])
  useEffect(() => { itemRefs.current[selectedIndex]?.scrollIntoView({ block: "nearest" }) }, [selectedIndex])

  const executeItem = (item: PaletteItem) => {
    onClose()
    item.run()
  }

  return (
    <Dialog open={open} onOpenChange={(next) => !next && onClose()}>
      <DialogContent hideClose placement="top" aria-label="Command Palette" className="flex max-w-xl flex-col overflow-hidden p-0">
        <DialogTitle className="sr-only">Command Palette</DialogTitle>
        <div className="flex items-center gap-2.5 border-b border-[var(--ai4j-border-subtle)] px-4 py-3">
          <Search className="h-4 w-4 shrink-0 text-[var(--ai4j-text-dim)]" />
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
            placeholder={t("palette.searchPlaceholder")}
            className="min-w-0 flex-1 bg-transparent text-[14px] text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] focus:outline-none"
          />
          <Kbd size="xs">Esc</Kbd>
        </div>

        <div className="ai4j-scroll-fade-y max-h-[56vh] overflow-y-auto p-2">
          {grouped.flat.length === 0 ? (
            <div className="py-10 text-center text-[13px] text-[var(--ai4j-text-muted)]">
              {isEn ? `No results for “${query}”` : `未找到匹配「${query}」的命令、工作区或会话`}
            </div>
          ) : (
            <div className="space-y-3">
              {grouped.sections.map((section) => (
                <div key={section.group}>
                  <div className="px-2.5 pb-1 text-[11px] font-medium text-[var(--ai4j-text-dim)]">
                    {section.label}
                  </div>
                  <div className="space-y-0.5">
                    {section.items.map(({ item, flatIndex }) => {
                      const selected = flatIndex === selectedIndex
                      return (
                        <button
                          key={item.id}
                          ref={(el) => { itemRefs.current[flatIndex] = el }}
                          type="button"
                          onMouseEnter={() => setSelectedIndex(flatIndex)}
                          onClick={() => executeItem(item)}
                          className={cn(
                            "flex w-full items-center justify-between gap-3 rounded-xl px-2.5 py-2 text-left transition-colors cursor-pointer",
                            selected
                              ? "bg-[var(--ai4j-alpha-soft)] text-[var(--ai4j-text-primary)]"
                              : "text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-subtle)]",
                          )}
                        >
                          <div className="flex min-w-0 flex-1 items-center gap-2.5">
                            <span className="flex h-7 w-7 shrink-0 items-center justify-center rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)]">
                              {item.icon}
                            </span>
                            <div className="min-w-0 flex-1">
                              <div className="flex items-center gap-2">
                                <span className="truncate text-[13px] font-medium">
                                  <HighlightText text={item.title} query={query} />
                                </span>
                                {item.badge && (
                                  <span className="inline-flex shrink-0 items-center gap-0.5 rounded-full bg-[var(--ai4j-accent-soft)] px-1.5 py-0 text-[10px] font-medium text-[var(--ai4j-accent)]">
                                    {item.active && <Check className="h-2.5 w-2.5" />}
                                    {item.badge}
                                  </span>
                                )}
                              </div>
                              {item.subtitle && (
                                <div className="truncate text-[11.5px] text-[var(--ai4j-text-dim)]">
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

        <div className="flex items-center justify-between border-t border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-4 py-2 text-[11px] text-[var(--ai4j-text-dim)]">
          <div className="flex items-center gap-3">
            <span className="inline-flex items-center gap-1"><Kbd size="xs">↑↓</Kbd><span>{isEn ? "Select" : "选择"}</span></span>
            <span className="inline-flex items-center gap-1"><Kbd size="xs">↵</Kbd><span>{isEn ? "Run" : "执行"}</span></span>
            <span className="inline-flex items-center gap-1"><Kbd size="xs">Esc</Kbd><span>{isEn ? "Close" : "关闭"}</span></span>
          </div>
          <span className="font-mono tabular-nums">{grouped.flat.length}</span>
        </div>
      </DialogContent>
    </Dialog>
  )
}

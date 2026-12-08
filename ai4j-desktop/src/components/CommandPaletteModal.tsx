import {
  BarChart3,
  BookOpen,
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
  Inbox,
  KeyRound,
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
import {
  isNoProjectWorkspace,
  NO_PROJECT_WORKSPACE_ID,
  resolveDisplayWorkspaceName,
  sanitizeSessionTitle,
} from "@/lib/sessionTitle"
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
  onOpenSecretVault?: () => void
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
  onOpenSecretVault,
  onToggleTheme,
  onToggleSidebar,
  onToggleRightDock,
  onOpenPreview,
  onOpenShortcuts,
  onNavigate,
  onChangeMode,
  onResumeSession,
}: CommandPaletteModalProps) {
  const { t } = useTranslation()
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
      mode: t("paletteWave3.groupMode"),
      session: t("palette.groupSessions"),
    }),
    [t],
  )

  const currentTag = t("workspacePicker.currentBadge")
  const defaultWsLabel = t("appWave3.defaultWorkspace")

  const allItems = useMemo<PaletteItem[]>(() => {
    const items: PaletteItem[] = [
      { id: "quick:language", group: "quick", title: t("palette.switchLanguage"), subtitle: t("paletteWave3.switchLangSub"), keywords: "language locale i18n english chinese", badge: t("paletteWave3.langBadge"), icon: <Languages className="h-4 w-4 text-[var(--ai4j-accent)]" />, run: () => toggleAppLanguage() },
      { id: "quick:new", group: "quick", title: t("sidebar.newSession"), subtitle: t("paletteWave3.newSessionSub"), keywords: "new session clear chat", shortcut: `${mod}Shift+N`, icon: <Plus className="h-4 w-4 text-[var(--ai4j-accent)]" />, run: onNewSession },
      { id: "quick:compact", group: "quick", title: t("paletteWave3.compactTitle"), subtitle: t("paletteWave3.compactSub"), keywords: "compact context memory", shortcut: "/compact", icon: <Minimize2 className="h-4 w-4 text-amber-500" />, run: onCompact },
      { id: "quick:undo", group: "quick", title: t("header.undoRecent"), subtitle: t("paletteWave3.undoSub"), keywords: "undo revert checkpoint", shortcut: "/undo", icon: <Undo2 className="h-4 w-4 text-[var(--ai4j-text-muted)]" />, run: onUndo },
      { id: "quick:export", group: "quick", title: t("paletteWave3.exportTitle"), subtitle: t("paletteWave3.exportSub"), keywords: "export markdown download", shortcut: "/export", icon: <Download className="h-4 w-4 text-emerald-500" />, run: onExportMarkdown },
      ...(onOpenDistillKnowledge ? [{ id: "quick:distill-kb", group: "quick" as const, title: t("knowledgeV2.palette.distillTitle"), subtitle: t("knowledgeV2.palette.distillSubtitle"), keywords: "distill knowledge card kb", icon: <Sparkles className="h-4 w-4 text-[var(--ai4j-accent)]" />, run: onOpenDistillKnowledge }] : []),
      ...(onOpenSecretVault ? [{ id: "quick:secret-vault", group: "quick" as const, title: t("iceberg.openSecretVault"), subtitle: t("iceberg.slashSecretDesc"), keywords: "secret vault token api key password credential local", shortcut: "/secret", icon: <KeyRound className="h-4 w-4 text-emerald-500" />, run: onOpenSecretVault }] : []),
      { id: "quick:theme", group: "quick", title: t("paletteWave3.themeTitle"), subtitle: theme === "light" ? t("paletteWave3.themeToDark") : t("paletteWave3.themeToLight"), keywords: "theme dark light appearance", icon: theme === "light" ? <Moon className="h-4 w-4 text-[var(--ai4j-text-muted)]" /> : <Sun className="h-4 w-4 text-amber-400" />, run: onToggleTheme },
      { id: "quick:sidebar", group: "quick", title: t("paletteWave3.sidebarTitle"), subtitle: sidebarOpen ? t("paletteWave3.sidebarCollapse") : t("paletteWave3.sidebarExpand"), keywords: "sidebar left panel", icon: <PanelLeft className="h-4 w-4 text-[var(--ai4j-text-muted)]" />, run: onToggleSidebar },
      { id: "quick:dock", group: "quick", title: t("paletteWave3.dockTitle"), subtitle: t("paletteWave3.dockSub"), keywords: "right dock files changes preview jobs", shortcut: `${mod}B`, icon: <PanelRight className="h-4 w-4 text-[var(--ai4j-text-muted)]" />, run: onToggleRightDock },
      { id: "quick:preview", group: "quick", title: t("paletteWave3.previewTitle"), subtitle: t("paletteWave3.previewSub"), keywords: "preview live web html iframe localhost report", shortcut: "/preview", icon: <Globe className="h-4 w-4 text-[var(--ai4j-accent)]" />, run: onOpenPreview },
      { id: "quick:shortcuts", group: "quick", title: t("paletteWave3.shortcutsTitle"), subtitle: t("paletteWave3.shortcutsSub"), keywords: "shortcuts keys help", shortcut: `${mod}/`, icon: <Keyboard className="h-4 w-4 text-[var(--ai4j-text-muted)]" />, run: onOpenShortcuts },
      // Navigation
      { id: "nav:inbox", group: "nav", title: t("iceberg.inboxNav"), subtitle: t("iceberg.inboxSubtitle"), keywords: "inbox approvals escalations decisions rulings", icon: <Inbox className="h-4 w-4 text-[var(--ai4j-accent)]" />, run: () => onNavigate("inbox") },
      { id: "nav:chat", group: "nav", title: t("paletteWave3.navChat"), keywords: "chat workbench conversation", icon: <MessageSquare className="h-4 w-4 text-[var(--ai4j-text-muted)]" />, run: () => onNavigate("workbench", "chat") },
      { id: "nav:ledger", group: "nav", title: t("iceberg.tabLedger"), subtitle: t("iceberg.tabProgress"), keywords: "ledger progress consensus tasks decisions trace", icon: <BookOpen className="h-4 w-4 text-[var(--ai4j-accent)]" />, run: () => onNavigate("workbench", "ledger") },
      { id: "nav:trajectory", group: "nav", title: t("header.trajectoryTitle"), subtitle: t("paletteWave3.navTrajectorySub"), keywords: "trajectory trace timeline", icon: <GitBranch className="h-4 w-4 text-[var(--ai4j-text-muted)]" />, run: () => onNavigate("workbench", "trajectory") },
      { id: "nav:stats", group: "nav", title: t("settingsNav.usageAndCost"), subtitle: t("paletteWave3.navStatsSub"), keywords: "stats usage cost tokens cache", icon: <BarChart3 className="h-4 w-4 text-[var(--ai4j-text-muted)]" />, run: () => onNavigate("workbench", "stats") },
      { id: "nav:harness", group: "nav", title: t("paletteWave3.navHarness"), keywords: "harness control plane governance", icon: <ShieldCheck className="h-4 w-4 text-emerald-500" />, run: () => onNavigate("harness") },
      { id: "nav:knowledge", group: "nav", title: t("knowledge.pageTitle"), subtitle: t("knowledge.chat.paletteSubtitle"), keywords: "knowledge kb rag wiki dataset docs", icon: <Database className="h-4 w-4 text-[var(--ai4j-accent)]" />, run: () => onNavigate("knowledge") },
      { id: "nav:memory", group: "nav", title: t("sidebar.memoryExplorer"), keywords: "memory brain claude", icon: <Brain className="h-4 w-4 text-violet-500" />, run: () => onNavigate("memory") },
      { id: "nav:plugins", group: "nav", title: t("paletteWave3.navPlugins"), keywords: "plugins mcp marketplace skills", icon: <Puzzle className="h-4 w-4 text-[var(--ai4j-text-muted)]" />, run: () => onNavigate("plugins") },
      { id: "nav:models", group: "nav", title: t("paletteWave3.navModels"), keywords: "models provider api key", icon: <Cpu className="h-4 w-4 text-[var(--ai4j-text-muted)]" />, run: () => onNavigate("models") },
      { id: "nav:settings", group: "nav", title: t("sidebar.settings"), keywords: "settings preferences config", icon: <Settings className="h-4 w-4 text-[var(--ai4j-text-muted)]" />, run: () => onNavigate("settings") },
      // Mode presets
      ...([
        { id: "standard" as const, icon: <ShieldCheck className="h-4 w-4 text-[var(--ai4j-accent)]" />, match: mode === "standard" || mode === "build" || mode === "harness" },
        { id: "ptc" as const, icon: <Code2 className="h-4 w-4 text-indigo-500" />, match: mode === "ptc" },
        { id: "minimal" as const, icon: <Zap className="h-4 w-4 text-amber-500" />, match: mode === "minimal" },
        { id: "creator" as const, icon: <Sparkles className="h-4 w-4 text-violet-500" />, match: mode === "creator" },
      ]).map((m) => {
        const modeLabel = t(`modes.${m.id}.label`)
        return {
          id: `mode:${m.id}`,
          group: "mode" as const,
          title: t("paletteWave3.modeItemTitle", { label: modeLabel }),
          subtitle: t(`modes.${m.id}.desc`),
          keywords: `mode ${m.id} ${modeLabel}`,
          active: m.match,
          badge: m.match ? currentTag : undefined,
          icon: m.icon,
          run: () => onChangeMode(m.id as AgentMode),
        }
      }),
    ]

    if (onSelectWorkspace) {
      const noProjActive = isNoProjectWorkspace(activeWorkspacePath)
      items.push({
        id: `ws:${NO_PROJECT_WORKSPACE_ID}`,
        group: "workspace",
        title: t("workspacePicker.noProject"),
        subtitle: t("workspacePicker.noProjectDesc"),
        keywords: "no project general chat",
        active: noProjActive,
        badge: noProjActive ? currentTag : undefined,
        icon: <FolderX className="h-4 w-4 text-[var(--ai4j-text-muted)]" />,
        run: () => onSelectWorkspace(NO_PROJECT_WORKSPACE_ID),
      })
      for (const ws of workspaces) {
        if (isNoProjectWorkspace(ws.workspace)) continue
        const isCurrent = ws.workspace === activeWorkspacePath
        const displayName = resolveDisplayWorkspaceName(ws.workspaceName, defaultWsLabel)
        items.push({
          id: `ws:${ws.workspace}`,
          group: "workspace",
          title: displayName || ws.workspace,
          subtitle: ws.workspace,
          keywords: `workspace project repo ${displayName} ${ws.workspace}`,
          active: isCurrent,
          badge: isCurrent ? currentTag : undefined,
          icon: <Folder className="h-4 w-4 text-[var(--ai4j-accent)]" />,
          run: () => onSelectWorkspace(ws.workspace),
        })
      }
    }

    if (onSelectModel && models.length > 0) {
      for (const m of models) {
        const isCurrent = m === activeModel
        items.push({
          id: `model:${m}`,
          group: "model",
          title: m,
          keywords: `model llm ${m}`,
          active: isCurrent,
          badge: isCurrent ? currentTag : undefined,
          icon: <Cpu className="h-4 w-4 text-[var(--ai4j-accent)]" />,
          run: () => onSelectModel(m),
        })
      }
    }

    for (const s of sessions.filter((x) => !x.archived)) {
      const title = sanitizeSessionTitle(s.summary, s.sessionId, t("paletteWave3.unnamedSession"))
      const isCurrent = s.sessionId === activeSessionId
      const rel = formatRelativeTime(s.updatedAt)
      items.push({
        id: `session:${s.sessionId}`,
        group: "session",
        title,
        subtitle: [s.model, rel].filter(Boolean).join(" · ") || s.sessionId.slice(0, 12),
        keywords: `${s.sessionId} ${s.model || ""} session`,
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
    defaultWsLabel,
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
    onOpenSecretVault,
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
      <DialogContent hideClose placement="top" aria-label={t("paletteWave3.ariaLabel")} className="flex max-w-xl flex-col overflow-hidden p-0">
        <DialogTitle className="sr-only">{t("paletteWave3.ariaLabel")}</DialogTitle>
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
              {t("paletteWave3.emptyResult", { query })}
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
            <span className="inline-flex items-center gap-1"><Kbd size="xs">↑↓</Kbd><span>{t("paletteWave3.footerSelect")}</span></span>
            <span className="inline-flex items-center gap-1"><Kbd size="xs">↵</Kbd><span>{t("paletteWave3.footerRun")}</span></span>
            <span className="inline-flex items-center gap-1"><Kbd size="xs">Esc</Kbd><span>{t("paletteWave3.footerClose")}</span></span>
          </div>
          <span className="font-mono tabular-nums">{grouped.flat.length}</span>
        </div>
      </DialogContent>
    </Dialog>
  )
}

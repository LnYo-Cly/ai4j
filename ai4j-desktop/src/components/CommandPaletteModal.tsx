import {
  Archive, BarChart3, Bot, Brain, Check, Clock, Columns2, Cpu, Database, Download, FileCode, Folder, FolderOpen, FolderX,
  GitBranch, Globe, Inbox, KeyRound, Keyboard, Languages, MessageSquare, Minimize2, Moon, PanelLeft,
  PanelRight, Plus, Puzzle, Search, Settings, ShieldCheck, Sun, Undo2,
} from "lucide-react"
import { useEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { Dialog, DialogContent, DialogTitle } from "@/components/ui/dialog"
import { Kbd } from "@/components/ui/kbd"
import { HighlightText } from "@/components/ui/marker"
import { useImeGuard } from "@/hooks/useImeGuard"
import { toggleAppLanguage } from "@/i18n"
import { formatPlatformShortcut, getSynonymsForItem, scorePaletteSearchEntry } from "@/lib/commandPaletteSearch"
import { isNoProjectWorkspace, NO_PROJECT_WORKSPACE_ID, resolveDisplayWorkspaceName, sanitizeSessionTitle } from "@/lib/sessionTitle"
import { cn, formatRelativeTime } from "@/lib/utils"
import type { AgentMode, FileSearchItem, NavPage, SessionListItem, SessionSnapshot, WorkbenchTab } from "@/types"

export interface CommandPaletteModalProps {
  open: boolean; onClose: () => void; isMac: boolean; mode?: AgentMode; theme: "light" | "dark"
  sidebarOpen: boolean; rightDockOpen: boolean; sessions: SessionListItem[]; activeSessionId: string | null
  workspaces?: SessionSnapshot[]; activeWorkspacePath?: string | null; activeWorkspaceName?: string
  onSelectWorkspace?: (workspacePath: string) => void
  models?: string[]; activeModel?: string; onSelectModel?: (model: string) => void
  client?: DesktopDaemonClient; onOpenFile?: (path: string) => void; onOpenFilesPanel?: () => void
  onOpenCapabilitiesTab?: (tab: "plugins" | "mcp" | "automation" | "identities") => void
  onNewSession: () => void; onCompact: () => void; onUndo: () => void; onExportMarkdown: () => void
  onOpenDistillKnowledge?: () => void; onOpenSecretVault?: () => void
  onToggleTheme: () => void; onToggleSidebar: () => void; onToggleRightDock: () => void
  onOpenPreview: () => void; onOpenShortcuts: () => void; onNavigate: (page: NavPage, tab?: WorkbenchTab) => void
  onOpenProjectArchive?: () => void; onToggleSplitPane?: () => void
  onChangeMode?: (mode: AgentMode) => void; onResumeSession: (sessionId: string) => void
}

type GroupId = "quick" | "file" | "workspace" | "model" | "nav" | "session"
type ScopeFilter = "all" | "quick" | "nav" | "file" | "session"
interface PaletteItem {
  id: string; group: GroupId; title: string; subtitle?: string; keywords?: string
  shortcut?: string; badge?: string; scopeLabel?: string; active?: boolean; icon: React.ReactNode; run: () => void
}

const GROUP_ORDER: GroupId[] = ["quick", "file", "nav", "workspace", "model", "session"]
const GROUP_LABEL_KEYS: Record<GroupId, string> = {
  quick: "palette.groupActions", file: "palette.groupFiles", workspace: "palette.groupWorkspaces",
  model: "palette.groupModels", nav: "palette.groupNav", session: "palette.groupSessions",
}
const DEFAULT_CAPS: Partial<Record<GroupId, number>> = { session: 6, workspace: 5, model: 4, file: 6 }
const ic = (Icon: typeof Plus, cls = "text-[var(--ai4j-text-muted)]") => <Icon className={cn("h-4 w-4", cls)} />

export function CommandPaletteModal({
  open, onClose, isMac, theme, sidebarOpen, sessions, activeSessionId,
  workspaces = [], activeWorkspacePath, activeWorkspaceName, onSelectWorkspace, models = [], activeModel, onSelectModel,
  client, onOpenFile, onOpenFilesPanel, onOpenCapabilitiesTab,
  onNewSession, onCompact, onUndo, onExportMarkdown, onOpenDistillKnowledge, onOpenSecretVault,
  onToggleTheme, onToggleSidebar, onToggleRightDock, onOpenPreview, onOpenShortcuts,
  onNavigate, onOpenProjectArchive, onToggleSplitPane, onResumeSession,
}: CommandPaletteModalProps) {
  const { t } = useTranslation()
  const [query, setQuery] = useState("")
  const [scope, setScope] = useState<ScopeFilter>("all")
  const [selectedIndex, setSelectedIndex] = useState(0)
  const [matchedFiles, setMatchedFiles] = useState<FileSearchItem[]>([])
  const searchIme = useImeGuard()
  const inputRef = useRef<HTMLInputElement | null>(null)
  const itemRefs = useRef<Array<HTMLButtonElement | null>>([])

  useEffect(() => {
    if (!open) return
    setQuery("")
    setScope("all")
    setSelectedIndex(0)
    setMatchedFiles([])
    const id = window.requestAnimationFrame(() => inputRef.current?.focus())
    return () => window.cancelAnimationFrame(id)
  }, [open])

  useEffect(() => {
    const q = query.trim()
    if (!open || !client || !onOpenFile || q.length === 0) {
      setMatchedFiles([])
      return
    }
    let cancelled = false
    const timer = window.setTimeout(() => {
      void client.searchFiles(q, 6).then((files) => { if (!cancelled) setMatchedFiles(files) }).catch(() => { if (!cancelled) setMatchedFiles([]) })
    }, 120)
    return () => {
      cancelled = true
      window.clearTimeout(timer)
    }
  }, [open, query, client, onOpenFile])

  const currentTag = t("workspacePicker.currentBadge")
  const defaultWsLabel = t("appWave3.defaultWorkspace")
  const globalScopeLabel = t("palette.scopeGlobal")
  const activeWsDisplay = useMemo(() => {
    if (isNoProjectWorkspace(activeWorkspacePath)) return t("workspacePicker.noProject")
    if (activeWorkspaceName) return activeWorkspaceName
    const found = workspaces.find((w) => w.workspace === activeWorkspacePath)
    return resolveDisplayWorkspaceName(found?.workspaceName, defaultWsLabel)
  }, [activeWorkspaceName, activeWorkspacePath, defaultWsLabel, t, workspaces])

  const allItems = useMemo<PaletteItem[]>(() => {
    const mk = (
      id: string, group: GroupId, titleKey: string, run: () => void, icon: React.ReactNode,
      subKey?: string, keywords?: string, shortcut?: string, badgeKey?: string, scopeLabel = globalScopeLabel,
    ): PaletteItem => ({
      id, group, title: t(titleKey), subtitle: subKey ? t(subKey) : undefined,
      keywords: [keywords, getSynonymsForItem(id)].filter(Boolean).join(" "),
      shortcut, badge: badgeKey ? t(badgeKey) : undefined, scopeLabel, icon, run,
    })

    const openCapabilities = (tab: "plugins" | "mcp" | "automation" | "identities") => {
      if (onOpenCapabilitiesTab) onOpenCapabilitiesTab(tab)
      else onNavigate("plugins")
    }

    const items: PaletteItem[] = [
      mk("quick:new", "quick", "sidebar.newSession", onNewSession, ic(Plus), "paletteWave3.newSessionSub", "new session clear chat", formatPlatformShortcut(isMac, ["MOD", "SHIFT", "N"]), undefined, activeWsDisplay),
      ...(onOpenFilesPanel ? [mk("quick:open-file", "quick", "paletteWave3.openFileTitle", onOpenFilesPanel, ic(FolderOpen), "paletteWave3.openFileSub", "open file tree browse", undefined, undefined, activeWsDisplay)] : []),
      mk("quick:compact", "quick", "paletteWave3.compactTitle", onCompact, ic(Minimize2), "paletteWave3.compactSub", "compact context memory", "/compact", undefined, activeWsDisplay),
      mk("quick:undo", "quick", "header.undoRecent", onUndo, ic(Undo2), "paletteWave3.undoSub", "undo revert checkpoint", "/undo", undefined, activeWsDisplay),
      mk("quick:export", "quick", "paletteWave3.exportTitle", onExportMarkdown, ic(Download), "paletteWave3.exportSub", "export markdown download", "/export", undefined, activeWsDisplay),
      ...(onOpenDistillKnowledge ? [mk("quick:distill-kb", "quick", "knowledgeV2.palette.distillTitle", onOpenDistillKnowledge, ic(Database), "knowledgeV2.palette.distillSubtitle", "distill knowledge card kb", undefined, undefined, activeWsDisplay)] : []),
      ...(onOpenSecretVault ? [{ id: "quick:secret-vault", group: "quick" as const, title: t("iceberg.openSecretVault"), subtitle: t("iceberg.slashSecretDesc"), keywords: "secret vault token api key password credential local", shortcut: "/secret", scopeLabel: globalScopeLabel, icon: ic(KeyRound), run: onOpenSecretVault }] : []),
      mk("quick:language", "quick", "palette.switchLanguage", () => toggleAppLanguage(), ic(Languages), "paletteWave3.switchLangSub", "language locale i18n english chinese", undefined, "paletteWave3.langBadge"),
      mk("quick:theme", "quick", "paletteWave3.themeTitle", onToggleTheme, theme === "light" ? ic(Moon) : ic(Sun), theme === "light" ? "paletteWave3.themeToDark" : "paletteWave3.themeToLight", "theme dark light appearance"),
      mk("quick:sidebar", "quick", "paletteWave3.sidebarTitle", onToggleSidebar, ic(PanelLeft), sidebarOpen ? "paletteWave3.sidebarCollapse" : "paletteWave3.sidebarExpand", "sidebar left panel"),
      mk("quick:dock", "quick", "paletteWave3.dockTitle", onToggleRightDock, ic(PanelRight), "paletteWave3.dockSub", "right dock side panel files changes preview jobs", formatPlatformShortcut(isMac, ["MOD", "B"])),
      ...(onToggleSplitPane ? [mk("quick:split-pane", "quick", "panes.toggleSplitPalette", onToggleSplitPane, ic(Columns2), "panes.toggleSplitPaletteSub", "split pane columns side by side", undefined, undefined, activeWsDisplay)] : []),
      mk("quick:preview", "quick", "paletteWave3.previewTitle", onOpenPreview, ic(Globe), "paletteWave3.previewSub", "preview live web html iframe localhost report", "/preview", undefined, activeWsDisplay),
      mk("quick:shortcuts", "quick", "paletteWave3.shortcutsTitle", onOpenShortcuts, ic(Keyboard), "paletteWave3.shortcutsSub", "shortcuts keys help", formatPlatformShortcut(isMac, ["MOD", "/"])),
      { id: "nav:inbox", group: "nav", title: t("iceberg.inboxNav"), subtitle: t("iceberg.inboxSubtitle"), keywords: `${getSynonymsForItem("nav:inbox")} needs you`, scopeLabel: globalScopeLabel, icon: ic(Inbox), run: () => onNavigate("inbox") },
      ...(onOpenProjectArchive ? [mk("nav:archive", "nav", "panes.projectArchive", onOpenProjectArchive, ic(Archive), "panes.projectArchiveSub", "archive ledger decisions rules facts graph deliverables", undefined, undefined, activeWsDisplay)] : []),
      mk("nav:automation", "nav", "paletteWave3.navAutomation", () => openCapabilities("automation"), ic(Clock), "paletteWave3.navAutomationSub"),
      mk("nav:identities", "nav", "paletteWave3.navIdentities", () => openCapabilities("identities"), ic(Bot), "paletteWave3.navIdentitiesSub"),
      mk("nav:models", "nav", "paletteWave3.navModels", () => onNavigate("models"), ic(Cpu), "paletteWave3.navModelsSub"),
      mk("nav:chat", "nav", "paletteWave3.navChat", () => onNavigate("workbench", "chat"), ic(MessageSquare), undefined, "chat workbench conversation", undefined, undefined, activeWsDisplay),
      mk("nav:trajectory", "nav", "header.trajectoryTitle", () => onNavigate("workbench", "trajectory"), ic(GitBranch), "paletteWave3.navTrajectorySub", "trajectory trace timeline", undefined, undefined, activeWsDisplay),
      mk("nav:stats", "nav", "settingsNav.usageAndCost", () => onNavigate("workbench", "stats"), ic(BarChart3), "paletteWave3.navStatsSub", "stats usage tokens cache"),
      { id: "nav:harness", group: "nav", title: t("iceberg.openControlPlane"), subtitle: t("paletteWave3.navHarness"), keywords: "harness control plane governance advanced", scopeLabel: activeWsDisplay, icon: ic(ShieldCheck), run: () => onNavigate("harness") },
      mk("nav:knowledge", "nav", "knowledge.pageTitle", () => onNavigate("knowledge"), ic(Database), "knowledge.chat.paletteSubtitle", "knowledge kb rag wiki dataset docs"),
      mk("nav:memory", "nav", "sidebar.memoryExplorer", () => onNavigate("memory"), ic(Brain), undefined, "memory brain claude"),
      mk("nav:plugins", "nav", "paletteWave3.navPlugins", () => openCapabilities("plugins"), ic(Puzzle), undefined, "plugins mcp marketplace skills capabilities"),
      mk("nav:settings", "nav", "sidebar.settings", () => onNavigate("settings"), ic(Settings), undefined, "settings preferences config", formatPlatformShortcut(isMac, ["MOD", ","])),
    ]

    if (onOpenFile) {
      for (const f of matchedFiles) {
        items.push({
          id: `file:${f.path}`,
          group: "file",
          title: f.displayPath || f.path,
          subtitle: f.rootName || activeWsDisplay,
          keywords: `file ${f.path} ${f.displayPath || ""}`,
          scopeLabel: f.rootName || activeWsDisplay,
          icon: ic(FileCode),
          run: () => onOpenFile(f.path),
        })
      }
    }

    if (onSelectWorkspace) {
      const noProj = isNoProjectWorkspace(activeWorkspacePath)
      items.push({ id: `ws:${NO_PROJECT_WORKSPACE_ID}`, group: "workspace", title: t("workspacePicker.noProject"), subtitle: t("workspacePicker.noProjectDesc"), keywords: "no project general chat", scopeLabel: globalScopeLabel, active: noProj, badge: noProj ? currentTag : undefined, icon: ic(FolderX), run: () => onSelectWorkspace(NO_PROJECT_WORKSPACE_ID) })
      for (const ws of workspaces) {
        if (isNoProjectWorkspace(ws.workspace)) continue
        const active = ws.workspace === activeWorkspacePath
        const name = resolveDisplayWorkspaceName(ws.workspaceName, defaultWsLabel)
        items.push({ id: `ws:${ws.workspace}`, group: "workspace", title: name || ws.workspace, subtitle: ws.workspace, keywords: `workspace project repo ${name} ${ws.workspace}`, scopeLabel: globalScopeLabel, active, badge: active ? currentTag : undefined, icon: ic(Folder), run: () => onSelectWorkspace(ws.workspace) })
      }
    }
    if (onSelectModel) {
      for (const m of models) {
        items.push({ id: `model:${m}`, group: "model", title: m, keywords: `model llm ${m}`, scopeLabel: activeWsDisplay, active: m === activeModel, badge: m === activeModel ? currentTag : undefined, icon: ic(Cpu), run: () => onSelectModel(m) })
      }
    }
    for (const s of sessions) {
      if (s.archived) continue
      const active = s.sessionId === activeSessionId
      items.push({
        id: `session:${s.sessionId}`, group: "session",
        title: sanitizeSessionTitle(s.summary, s.sessionId, t("paletteWave3.unnamedSession")),
        subtitle: [activeWsDisplay, s.model, formatRelativeTime(s.updatedAt)].filter(Boolean).join(" · ") || s.sessionId.slice(0, 12),
        keywords: `${s.sessionId} ${s.model || ""} ${activeWsDisplay} session`,
        scopeLabel: activeWsDisplay,
        badge: active ? currentTag : undefined, active, icon: ic(MessageSquare, "text-[var(--ai4j-text-muted)]"), run: () => onResumeSession(s.sessionId),
      })
    }
    return items
  }, [activeModel, activeSessionId, activeWorkspacePath, activeWsDisplay, currentTag, defaultWsLabel, globalScopeLabel, isMac, matchedFiles, models, onCompact, onExportMarkdown, onNavigate, onNewSession, onOpenCapabilitiesTab, onOpenDistillKnowledge, onOpenFile, onOpenFilesPanel, onOpenPreview, onOpenProjectArchive, onOpenSecretVault, onOpenShortcuts, onResumeSession, onSelectModel, onSelectWorkspace, onToggleRightDock, onToggleSidebar, onToggleSplitPane, onToggleTheme, onUndo, sessions, sidebarOpen, t, theme, workspaces])

  const grouped = useMemo(() => {
    const scopedItems = scope === "all"
      ? allItems
      : allItems.filter((it) => {
          if (scope === "quick") return it.group === "quick" || it.group === "model"
          if (scope === "nav") return it.group === "nav" || it.group === "workspace"
          if (scope === "file") return it.group === "file" || it.id === "quick:open-file"
          return it.group === "session"
        })
    const q = query.trim()
    const counts: Partial<Record<GroupId, number>> = {}
    const filtered = !q
      ? scopedItems.filter((item) => !DEFAULT_CAPS[item.group] || (counts[item.group] = (counts[item.group] ?? 0) + 1) <= DEFAULT_CAPS[item.group]!)
      : scopedItems
          .map((item) => ({ item, score: scorePaletteSearchEntry(item, q) }))
          .filter((x) => x.score > 0)
          .sort((a, b) => b.score - a.score)
          .map((x) => x.item)
    const byGroup = new Map<GroupId, PaletteItem[]>(GROUP_ORDER.map((g) => [g, []]))
    for (const item of filtered) byGroup.get(item.group)?.push(item)
    const flat: PaletteItem[] = []
    const sections = GROUP_ORDER.flatMap((group) => {
      const list = byGroup.get(group) ?? []
      return list.length ? [{ group, label: t(GROUP_LABEL_KEYS[group]), items: list.map((item) => ({ item, flatIndex: flat.push(item) - 1 })) }] : []
    })
    return { flat, sections }
  }, [allItems, query, scope, t])

  useEffect(() => { setSelectedIndex(0) }, [query, scope])
  useEffect(() => { itemRefs.current[selectedIndex]?.scrollIntoView({ block: "nearest" }) }, [selectedIndex])

  const executeItem = (item: PaletteItem) => {
    onClose()
    item.run()
  }
  const handleKeyDown = (e: React.KeyboardEvent<HTMLInputElement>) => {
    if (searchIme.shouldIgnoreKeyDown(e)) return
    const total = grouped.flat.length
    if (e.key === "ArrowDown" || e.key === "ArrowUp") {
      e.preventDefault()
      if (total > 0) setSelectedIndex((i) => (i + (e.key === "ArrowDown" ? 1 : total - 1)) % total)
    } else if (e.key === "Enter") {
      e.preventDefault()
      const picked = grouped.flat[Math.min(selectedIndex, Math.max(0, total - 1))]
      if (picked) executeItem(picked)
    } else if (e.key === "Escape") {
      e.preventDefault()
      onClose()
    }
  }

  const scopeTabs: ReadonlyArray<{ id: ScopeFilter; labelKey: string }> = [
    { id: "all", labelKey: "palette.scopeAll" },
    { id: "quick", labelKey: "palette.scopeActions" },
    { id: "nav", labelKey: "palette.scopeNav" },
    { id: "file", labelKey: "palette.scopeFiles" },
    { id: "session", labelKey: "palette.scopeSessions" },
  ]

  return (
    <Dialog open={open} onOpenChange={(next) => !next && onClose()}>
      <DialogContent hideClose placement="top" aria-label={t("paletteWave3.ariaLabel")} className="flex max-w-xl flex-col overflow-hidden p-0">
        <DialogTitle className="sr-only">{t("paletteWave3.ariaLabel")}</DialogTitle>
        <div className="flex items-center gap-2.5 border-b border-[var(--ai4j-border-subtle)] px-4 py-3">
          <Search className="h-4 w-4 shrink-0 text-[var(--ai4j-text-muted)]" />
          <input ref={inputRef} type="text" data-focus-ring="none" value={query} onChange={(e) => setQuery(e.target.value)} {...searchIme.compositionProps} onKeyDown={handleKeyDown} placeholder={t("palette.searchPlaceholder")} className="min-w-0 flex-1 bg-transparent text-[14px] text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] focus:outline-none" />
          <Kbd size="xs">Esc</Kbd>
        </div>
        <div data-testid="palette-scope-bar" className="flex flex-wrap items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-4 py-2">
          <div role="tablist" aria-label={t("paletteWave3.ariaLabel")} className="flex items-center gap-1">
            {scopeTabs.map((tab) => (
              <button
                key={tab.id}
                type="button"
                role="tab"
                aria-selected={scope === tab.id}
                data-testid={`palette-scope-${tab.id}`}
                onClick={() => setScope(tab.id)}
                className={cn(
                  "cursor-pointer rounded-md px-2 py-0.5 text-[12px] transition-colors",
                  scope === tab.id
                    ? "bg-[var(--ai4j-surface-elevated)] font-medium text-[var(--ai4j-text-primary)] shadow-[var(--ai4j-shadow-sm)]"
                    : "text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)]",
                )}
              >
                {t(tab.labelKey)}
              </button>
            ))}
          </div>
          <span data-testid="palette-active-project" className="truncate font-mono text-[12px] text-[var(--ai4j-text-muted)]">
            {t("palette.scopeProject")}: {activeWsDisplay}
          </span>
        </div>
        <div className="ai4j-scroll-fade-y max-h-[54vh] overflow-y-auto p-2">
          {grouped.flat.length === 0 ? <div className="py-10 text-center text-[14px] text-[var(--ai4j-text-muted)]">{t("paletteWave3.emptyResult", { query })}</div> : (
            <div className="space-y-3">
              {grouped.sections.map((section) => (
                <div key={section.group}>
                  <div className="px-2.5 pb-1 text-[12px] font-medium text-[var(--ai4j-text-muted)]">{section.label}</div>
                  <div className="space-y-0.5">
                    {section.items.map(({ item, flatIndex }) => (
                      <button key={item.id} data-palette-item-id={item.id} ref={(el) => { itemRefs.current[flatIndex] = el }} type="button" onMouseEnter={() => setSelectedIndex(flatIndex)} onClick={() => executeItem(item)} className={cn("flex w-full items-center justify-between gap-3 rounded-xl px-2.5 py-2 text-left transition-colors cursor-pointer", flatIndex === selectedIndex ? "bg-[var(--ai4j-alpha-soft)] text-[var(--ai4j-text-primary)]" : "text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-subtle)]")}>
                        <div className="flex min-w-0 flex-1 items-center gap-2.5">
                          <span className="flex h-7 w-7 shrink-0 items-center justify-center rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)]">{item.icon}</span>
                          <div className="min-w-0 flex-1">
                            <div className="flex items-center gap-2">
                              <span className="truncate text-[14px] font-medium"><HighlightText text={item.title} query={query} /></span>
                              {item.badge && <span className="inline-flex shrink-0 items-center gap-0.5 rounded-full bg-[var(--ai4j-accent-soft)] px-1.5 py-0 text-[12px] font-medium text-[var(--ai4j-accent)]">{item.active && <Check className="h-2.5 w-2.5" />}{item.badge}</span>}
                            </div>
                            {item.subtitle && <div className="truncate text-[12px] text-[var(--ai4j-text-dim)]"><HighlightText text={item.subtitle} query={query} /></div>}
                          </div>
                        </div>
                        <div className="flex shrink-0 items-center gap-2">
                          {item.scopeLabel && <span className="hidden rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 text-[12px] text-[var(--ai4j-text-muted)] sm:inline">{item.scopeLabel}</span>}
                          {item.shortcut && <Kbd size="xs">{item.shortcut}</Kbd>}
                        </div>
                      </button>
                    ))}
                  </div>
                </div>
              ))}
            </div>
          )}
        </div>
        <div className="flex items-center justify-between border-t border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-4 py-2 text-[12px] text-[var(--ai4j-text-muted)]">
          <div className="flex items-center gap-3">{([["↑↓", "paletteWave3.footerSelect"], ["↵", "paletteWave3.footerRun"], ["Esc", "paletteWave3.footerClose"]] as const).map(([k, labelKey]) => <span key={k} className="inline-flex items-center gap-1"><Kbd size="xs">{k}</Kbd><span>{t(labelKey)}</span></span>)}</div>
          <span className="font-mono tabular-nums">{grouped.flat.length}</span>
        </div>
      </DialogContent>
    </Dialog>
  )
}

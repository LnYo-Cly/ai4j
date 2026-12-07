import {
  BookOpen,
  Bot,
  Brain,
  ChevronDown,
  ChevronRight,
  FolderGit2,
  Inbox,
  MessageSquare,
  MoreHorizontal,
  PanelLeftClose,
  Plus,
  Puzzle,
  Settings,
  Users,
  Zap,
} from "lucide-react"
import { useState } from "react"
import { useTranslation } from "react-i18next"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { BrandMark } from "@/components/workbench/studioMeta"
import { cn } from "@/lib/utils"
import type {
  NextGenPrimaryNav,
  NextGenRailTab,
  PreviewBotRecord,
  PreviewGroupChat,
  PreviewProjectRecord,
} from "@/types/nextGenPreview"

interface NextGenLeftRailProps {
  open: boolean
  width: number
  dragging: boolean
  isMac: boolean
  primaryNav: NextGenPrimaryNav
  railTab: NextGenRailTab
  pendingDecisionCount: number
  projects: PreviewProjectRecord[]
  activeProjectId: string
  activeSessionId: string
  bots: PreviewBotRecord[]
  activeBotId: string | null
  groups: PreviewGroupChat[]
  activeGroupId: string | null
  onToggleOpen: () => void
  onSelectPrimaryNav: (nav: NextGenPrimaryNav) => void
  onChangeRailTab: (tab: NextGenRailTab) => void
  onSelectProjectSession: (projectId: string, sessionId: string) => void
  onCreateSession: (projectId: string) => void
  onOpenProjectSettings: (projectId: string) => void
  onSelectBot: (botId: string) => void
  onOpenBotCreator: () => void
  onSelectGroup: (groupId: string) => void
  onOpenCreateProject: () => void
  onOpenCreateGroup: () => void
}

export function NextGenLeftRail({
  open,
  width,
  dragging,
  isMac,
  primaryNav,
  railTab,
  pendingDecisionCount,
  projects,
  activeProjectId,
  activeSessionId,
  bots,
  activeBotId,
  groups,
  activeGroupId,
  onToggleOpen,
  onSelectPrimaryNav,
  onChangeRailTab,
  onSelectProjectSession,
  onCreateSession,
  onOpenProjectSettings,
  onSelectBot,
  onOpenBotCreator,
  onSelectGroup,
  onOpenCreateProject,
  onOpenCreateGroup,
}: NextGenLeftRailProps) {
  const { t } = useTranslation()
  const [expandedProjects, setExpandedProjects] = useState<Record<string, boolean>>(() => {
    const init: Record<string, boolean> = {}
    for (const p of projects) {
      init[p.id] = p.id === activeProjectId || p.id === "proj-payment-core"
    }
    return init
  })

  if (!open) return null

  const toggleProjectExpand = (projectId: string) => {
    setExpandedProjects((prev) => ({ ...prev, [projectId]: !prev[projectId] }))
  }

  const globalItems: Array<{
    id: NextGenPrimaryNav
    label: string
    icon: typeof Inbox
    badge?: number
  }> = [
    { id: "inbox", label: t("nextGenPreview.nav.inbox"), icon: Inbox, badge: pendingDecisionCount },
    { id: "automation", label: t("nextGenPreview.nav.automation"), icon: Zap },
    { id: "knowledge", label: t("nextGenPreview.nav.knowledge"), icon: BookOpen },
    { id: "memory", label: t("nextGenPreview.nav.memory"), icon: Brain },
    { id: "extensions", label: t("nextGenPreview.nav.extensions"), icon: Puzzle },
  ]

  const handleCreateAction = () => {
    if (railTab === "projects") onOpenCreateProject()
    else if (railTab === "bots") onOpenBotCreator()
    else onOpenCreateGroup()
  }

  return (
    <aside
      data-testid="nextgen-left-rail"
      style={{ width }}
      className={cn(
        "flex h-full shrink-0 flex-col border-r border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] select-none",
        !dragging && "transition-[width] duration-150",
      )}
    >
      {/* Top brand bar */}
      <div
        className={cn(
          "flex h-11 shrink-0 items-center justify-between px-3",
          isMac && "pl-[76px]",
        )}
      >
        <div className="flex min-w-0 items-center gap-2">
          <BrandMark className="h-5 w-5 shrink-0" />
          <span className="truncate text-[13.5px] font-semibold tracking-tight text-[var(--ai4j-text-primary)]">
            AI4J Studio
          </span>
        </div>
        <button
          type="button"
          onClick={onToggleOpen}
          title={t("nextGenPreview.header.toggleSidebar")}
          className="rounded-lg p-1.5 text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
        >
          <PanelLeftClose className="h-4 w-4" />
        </button>
      </div>

      {/* 4 Global Canonical Entries */}
      <nav className="shrink-0 space-y-0.5 px-2 pt-1 pb-2.5">
        {globalItems.map((item) => {
          const Icon = item.icon
          const active = primaryNav === item.id
          return (
            <button
              key={item.id}
              type="button"
              data-testid={`nextgen-nav-${item.id}`}
              onClick={() => onSelectPrimaryNav(item.id)}
              className={cn(
                "flex w-full items-center justify-between gap-2 rounded-xl px-2.5 py-1.5 text-[13px] transition-colors cursor-pointer",
                active
                  ? "bg-[var(--ai4j-surface-elevated)] font-medium text-[var(--ai4j-text-primary)] shadow-[0_1px_2px_rgba(0,0,0,0.06)]"
                  : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
              )}
            >
              <span className="flex min-w-0 items-center gap-2">
                <Icon className="h-4 w-4 shrink-0" />
                <span className="truncate">{item.label}</span>
              </span>
              {typeof item.badge === "number" && item.badge > 0 && (
                <span className="inline-flex min-w-[20px] items-center justify-center rounded-full bg-[var(--ai4j-accent)] px-1.5 py-0.5 font-mono text-[10.5px] font-semibold text-white">
                  {item.badge}
                </span>
              )}
            </button>
          )
        })}
      </nav>

      {/* Mid Workspace Segmented Switcher: [Projects | Bots | Groups] + Single '+' */}
      <div className="flex shrink-0 items-center gap-1.5 border-t border-[var(--ai4j-border-subtle)] px-2.5 py-2">
        <div className="min-w-0 flex-1">
          <SegmentedControl<NextGenRailTab>
            size="sm"
            value={railTab}
            onValueChange={onChangeRailTab}
            options={[
              { value: "projects", label: t("nextGenPreview.nav.projects") },
              { value: "bots", label: t("nextGenPreview.nav.bots") },
              { value: "groups", label: t("nextGenPreview.nav.groups") },
            ]}
          />
        </div>
        <button
          type="button"
          data-testid="nextgen-rail-add-btn"
          onClick={handleCreateAction}
          title={
            railTab === "projects"
              ? t("nextGenPreview.nav.newProject")
              : railTab === "bots"
                ? t("nextGenPreview.nav.newBot")
                : t("nextGenPreview.nav.newGroup")
          }
          className="flex h-7 w-7 shrink-0 items-center justify-center rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-elevated)] text-[var(--ai4j-text-muted)] transition-colors hover:border-[var(--ai4j-border-strong)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
        >
          <Plus className="h-3.5 w-3.5" />
        </button>
      </div>

      {/* Scrollable Entity Tree */}
      <div className="min-h-0 flex-1 overflow-y-auto px-2 pb-3">
        {railTab === "projects" && (
          <div className="space-y-1">
            {projects.map((project) => {
              const expanded = expandedProjects[project.id] ?? project.id === activeProjectId
              const isSelectedProject = primaryNav === "project" && activeProjectId === project.id
              const hubOffline =
                project.sync.mode === "company_hub" && project.sync.health !== "online"
              return (
                <div key={project.id} className="space-y-0.5">
                  <div
                    className={cn(
                      "group flex items-center gap-1 rounded-xl px-1.5 py-1.5 text-[12.5px] transition-colors",
                      isSelectedProject
                        ? "bg-[var(--ai4j-alpha-soft)] text-[var(--ai4j-text-primary)]"
                        : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]",
                    )}
                  >
                    <button
                      type="button"
                      onClick={() => toggleProjectExpand(project.id)}
                      className="rounded p-0.5 text-[var(--ai4j-text-dim)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                    >
                      {expanded ? (
                        <ChevronDown className="h-3.5 w-3.5" />
                      ) : (
                        <ChevronRight className="h-3.5 w-3.5" />
                      )}
                    </button>
                    <button
                      type="button"
                      data-testid={`nextgen-project-${project.id}`}
                      onClick={() => {
                        setExpandedProjects((prev) => ({ ...prev, [project.id]: true }))
                        const targetSession = project.sessions[0]?.sessionId ?? ""
                        onSelectProjectSession(project.id, targetSession)
                      }}
                      className="flex min-w-0 flex-1 items-center gap-1.5 text-left cursor-pointer"
                    >
                      <FolderGit2 className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
                      <span className="truncate font-medium">{project.name}</span>
                      {hubOffline && (
                        <span
                          title={t("nextGenPreview.header.syncHubOffline")}
                          className="h-2 w-2 shrink-0 rounded-full bg-amber-500"
                        />
                      )}
                      {project.unreadDecisions > 0 && (
                        <span className="ml-auto rounded-full bg-[var(--ai4j-accent-soft)] px-1.5 text-[10px] font-semibold text-[var(--ai4j-accent)]">
                          {project.unreadDecisions}
                        </span>
                      )}
                    </button>
                    <button
                      type="button"
                      data-testid={`project-settings-${project.id}`}
                      title={t("nextGenPreview.nav.projectSettings")}
                      onClick={(e) => {
                        e.stopPropagation()
                        onOpenProjectSettings(project.id)
                      }}
                      className="rounded p-1 text-[var(--ai4j-text-dim)] opacity-0 transition-opacity hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] group-hover:opacity-100 cursor-pointer"
                    >
                      <MoreHorizontal className="h-3.5 w-3.5" />
                    </button>
                  </div>

                  {/* Expanded Sessions ONLY (strictly zero Tasks in sidebar) */}
                  {expanded && (
                    <div className="ml-4 space-y-0.5 border-l border-[var(--ai4j-border-subtle)] pl-2">
                      {project.sessions.map((sess) => {
                        const sessActive =
                          isSelectedProject && activeSessionId === sess.sessionId
                        return (
                          <button
                            key={sess.sessionId}
                            type="button"
                            data-testid={`nextgen-session-${sess.sessionId}`}
                            onClick={() => onSelectProjectSession(project.id, sess.sessionId)}
                            className={cn(
                              "flex w-full items-center justify-between gap-2 rounded-lg px-2 py-1 text-left text-[12px] transition-colors cursor-pointer",
                              sessActive
                                ? "bg-[var(--ai4j-surface-elevated)] font-medium text-[var(--ai4j-text-primary)]"
                                : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]",
                            )}
                          >
                            <span className="flex min-w-0 items-center gap-1.5">
                              <MessageSquare className="h-3 w-3 shrink-0 opacity-65" />
                              <span className="truncate">{sess.title}</span>
                            </span>
                            <span className="shrink-0 text-[10.5px] text-[var(--ai4j-text-dim)]">
                              {sess.updatedAt}
                            </span>
                          </button>
                        )
                      })}
                      <button
                        type="button"
                        data-testid={`nextgen-new-session-${project.id}`}
                        onClick={() => onCreateSession(project.id)}
                        className="flex w-full items-center gap-1.5 rounded-lg px-2 py-1 text-[11.5px] text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                      >
                        <Plus className="h-3 w-3" />
                        <span>{t("nextGenPreview.nav.newSession")}</span>
                      </button>
                    </div>
                  )}
                </div>
              )
            })}
          </div>
        )}

        {railTab === "bots" && (
          <div className="space-y-1">
            {bots.map((bot) => {
              const active = primaryNav === "bot" && activeBotId === bot.id
              return (
                <button
                  key={bot.id}
                  type="button"
                  data-testid={`nextgen-bot-${bot.id}`}
                  onClick={() => onSelectBot(bot.id)}
                  className={cn(
                    "flex w-full flex-col gap-0.5 rounded-xl px-2.5 py-2 text-left transition-colors cursor-pointer",
                    active
                      ? "bg-[var(--ai4j-surface-elevated)] text-[var(--ai4j-text-primary)] shadow-[0_1px_2px_rgba(0,0,0,0.06)]"
                      : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]",
                  )}
                >
                  <div className="flex items-center justify-between gap-2">
                    <span className="flex min-w-0 items-center gap-1.5 text-[12.5px] font-medium">
                      <Bot className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" />
                      <span className="truncate">{bot.name}</span>
                    </span>
                    <span className="h-2 w-2 shrink-0 rounded-full bg-emerald-500/80" />
                  </div>
                  <div className="truncate pl-5 text-[11px] text-[var(--ai4j-text-dim)]">
                    {bot.boundProjectName
                      ? t("nextGenPreview.bots.boundSingle", { project: bot.boundProjectName })
                      : t("nextGenPreview.bots.unbound")}
                  </div>
                </button>
              )
            })}
          </div>
        )}

        {railTab === "groups" && (
          <div className="space-y-1">
            {groups.map((grp) => {
              const active = primaryNav === "group" && activeGroupId === grp.id
              return (
                <button
                  key={grp.id}
                  type="button"
                  data-testid={`nextgen-group-${grp.id}`}
                  onClick={() => onSelectGroup(grp.id)}
                  className={cn(
                    "flex w-full flex-col gap-0.5 rounded-xl px-2.5 py-2 text-left transition-colors cursor-pointer",
                    active
                      ? "bg-[var(--ai4j-surface-elevated)] text-[var(--ai4j-text-primary)] shadow-[0_1px_2px_rgba(0,0,0,0.06)]"
                      : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]",
                  )}
                >
                  <div className="flex items-center gap-1.5 text-[12.5px] font-medium">
                    <Users className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" />
                    <span className="truncate">{grp.name}</span>
                  </div>
                  <div className="truncate pl-5 text-[11px] text-[var(--ai4j-text-dim)]">
                    {t("nextGenPreview.groups.membersCount", { count: grp.members.length })}
                  </div>
                </button>
              )
            })}
          </div>
        )}
      </div>

      {/* Bottom Footer: STRICTLY Settings ONLY (zero duplicate switches or telemetry) */}
      <div className="shrink-0 border-t border-[var(--ai4j-border-subtle)] p-2">
        <button
          type="button"
          data-testid="nextgen-nav-settings"
          onClick={() => onSelectPrimaryNav("settings")}
          className={cn(
            "flex w-full items-center gap-2 rounded-xl px-2.5 py-2 text-[13px] transition-colors cursor-pointer",
            primaryNav === "settings"
              ? "bg-[var(--ai4j-surface-elevated)] font-medium text-[var(--ai4j-text-primary)]"
              : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
          )}
        >
          <Settings className="h-4 w-4 shrink-0" />
          <span>{t("nextGenPreview.nav.settings")}</span>
        </button>
      </div>
    </aside>
  )
}

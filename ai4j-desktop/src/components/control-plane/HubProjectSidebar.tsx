import { FolderGit2, FolderKanban, KeyRound, Layers, Plug, Plus, Shield, Users } from "lucide-react"
import { useState } from "react"
import { useTranslation } from "react-i18next"
import type { HubBootstrapStatus, HubCreateProjectPayload, ProjectBindingSpec } from "@/api/centerTypes"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"

export type HubOrgSection = "accounts" | "sso" | "plugins"

export interface HubProjectSidebarProps {
  projects: ProjectBindingSpec[]
  activeScope: string
  isTenantAdmin: boolean
  bootstrapStatus: HubBootstrapStatus | null
  activeOrgSection: HubOrgSection | null
  creatingProject?: boolean
  onSelectProject: (projectId: string) => void
  onSelectOrgSection: (section: HubOrgSection) => void
  onCreateProject: (payload: HubCreateProjectPayload) => Promise<void> | void
}

export function HubProjectSidebar({
  projects,
  activeScope,
  isTenantAdmin,
  bootstrapStatus,
  activeOrgSection,
  creatingProject = false,
  onSelectProject,
  onSelectOrgSection,
  onCreateProject,
}: HubProjectSidebarProps) {
  const { t } = useTranslation()
  const [showCreate, setShowCreate] = useState(false)
  const [projectId, setProjectId] = useState("")
  const [remotesInput, setRemotesInput] = useState("")
  const [approvalRequired, setApprovalRequired] = useState(false)

  const handleSubmitCreate = async () => {
    const cleanId = projectId.trim()
    if (!cleanId) return
    const allowedRepoRemotes = remotesInput
      .split(/[\n,]+/)
      .map((s) => s.trim())
      .filter(Boolean)
    await onCreateProject({
      projectId: cleanId,
      allowedRepoRemotes: allowedRepoRemotes.length > 0 ? allowedRepoRemotes : undefined,
      approvalRequired,
    })
    setProjectId("")
    setRemotesInput("")
    setApprovalRequired(false)
    setShowCreate(false)
  }

  return (
    <aside
      data-testid="hub-project-sidebar"
      className="flex w-60 shrink-0 flex-col justify-between border-r border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]/70"
    >
      <div className="flex min-h-0 flex-1 flex-col overflow-hidden p-2.5">
        <div className="flex items-center justify-between px-2 pb-2">
          <span className="text-[11px] font-semibold tracking-wide text-[var(--ai4j-text-muted)] uppercase">
            {t("center.hubConsole.projectsTitle")}
          </span>
          {isTenantAdmin && (
            <Button
              size="icon-sm"
              variant="ghost"
              data-testid="hub-sidebar-new-project-btn"
              title={t("center.hubConsole.registerProject")}
              aria-label={t("center.hubConsole.registerProject")}
              onClick={() => setShowCreate((v) => !v)}
            >
              <Plus className="h-3.5 w-3.5" />
            </Button>
          )}
        </div>

        {showCreate && isTenantAdmin && (
          <div
            data-testid="hub-create-project-form"
            className="mb-2.5 space-y-2 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] p-2.5"
          >
            <Input
              data-testid="hub-create-project-id-input"
              value={projectId}
              onChange={(e) => setProjectId(e.target.value)}
              placeholder={t("center.hubConsole.projectIdPlaceholder")}
              className="h-7 font-mono text-xs"
            />
            <Input
              data-testid="hub-create-project-remotes-input"
              value={remotesInput}
              onChange={(e) => setRemotesInput(e.target.value)}
              placeholder={t("center.hubConsole.repoRemotesPlaceholder")}
              className="h-7 font-mono text-xs"
            />
            <label className="flex items-center gap-1.5 text-xs text-[var(--ai4j-text-secondary)] cursor-pointer">
              <input
                type="checkbox"
                checked={approvalRequired}
                onChange={(e) => setApprovalRequired(e.target.checked)}
                className="h-3.5 w-3.5 rounded border-[var(--ai4j-border-strong)]"
              />
              <span>{t("center.hubConsole.approvalRequiredLabel")}</span>
            </label>
            <div className="flex items-center justify-end gap-1.5">
              <Button size="sm" variant="ghost" onClick={() => setShowCreate(false)}>
                {t("common.cancel")}
              </Button>
              <Button
                size="sm"
                variant="primary"
                data-testid="hub-create-project-submit"
                disabled={creatingProject || !projectId.trim()}
                onClick={() => void handleSubmitCreate()}
              >
                {t("center.hubConsole.registerProjectAction")}
              </Button>
            </div>
          </div>
        )}

        <nav className="min-h-0 flex-1 space-y-0.5 overflow-y-auto" aria-label={t("center.hubConsole.projectsTitle")}>
          <button
            type="button"
            data-testid="hub-sidebar-project-all"
            onClick={() => onSelectProject("")}
            className={`flex w-full items-center justify-between gap-2 rounded-lg px-2.5 py-1.5 text-left text-xs transition-colors cursor-pointer ${
              activeOrgSection === null && !activeScope
                ? "bg-[var(--ai4j-accent-soft)] font-semibold text-[var(--ai4j-accent)]"
                : "text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-surface-2)]/70"
            }`}
          >
            <span className="flex min-w-0 items-center gap-2">
              <Layers className="h-3.5 w-3.5 shrink-0" />
              <span className="truncate">{t("center.hubConsole.allProjects")}</span>
            </span>
            <span className="font-mono text-[11px] opacity-70">{projects.length}</span>
          </button>

          {projects.map((proj) => {
            const selected = activeOrgSection === null && activeScope === proj.projectId
            return (
              <button
                key={proj.projectId}
                type="button"
                data-testid={`hub-sidebar-project-${proj.projectId}`}
                onClick={() => onSelectProject(proj.projectId)}
                className={`flex w-full items-center justify-between gap-1.5 rounded-lg px-2.5 py-1.5 text-left text-xs transition-colors cursor-pointer ${
                  selected
                    ? "bg-[var(--ai4j-accent-soft)] font-semibold text-[var(--ai4j-accent)]"
                    : "text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-surface-2)]/70"
                }`}
              >
                <span className="flex min-w-0 items-center gap-2">
                  {proj.allowedRepoRemotes?.length ? (
                    <FolderGit2 className="h-3.5 w-3.5 shrink-0 opacity-75" />
                  ) : (
                    <FolderKanban className="h-3.5 w-3.5 shrink-0 opacity-75" />
                  )}
                  <span className="truncate font-mono">{proj.projectId}</span>
                </span>
                {proj.memberRole && (
                  <Badge variant="outline" className="shrink-0 px-1 py-0 text-[10px]">
                    {proj.memberRole}
                  </Badge>
                )}
              </button>
            )
          })}

          {projects.length === 0 && (
            <div className="px-2.5 py-3 text-xs text-[var(--ai4j-text-dim)]">
              {t("center.hubConsole.noProjectsYet")}
            </div>
          )}
        </nav>
      </div>

      {isTenantAdmin && (
        <div
          data-testid="hub-sidebar-org-admin"
          className="shrink-0 space-y-0.5 border-t border-[var(--ai4j-border-subtle)] p-2.5"
        >
          <div className="flex items-center justify-between px-2 pb-1">
            <span className="text-[11px] font-semibold tracking-wide text-[var(--ai4j-text-muted)] uppercase">
              {t("center.hubConsole.orgAdminTitle")}
            </span>
            {bootstrapStatus?.rootActive && (
              <span
                data-testid="hub-sidebar-root-dot"
                title={t("center.hubConsole.rootActiveBadge")}
                className="h-2 w-2 rounded-full bg-[var(--radix-amber-9)]"
              />
            )}
          </div>
          {(
            [
              ["accounts", Users, t("center.hubConsole.orgAccounts")],
              ["sso", KeyRound, t("center.hubConsole.orgSso")],
              ["plugins", Plug, t("center.hubConsole.orgPlugins")],
            ] as const
          ).map(([id, Icon, label]) => {
            const active = activeOrgSection === id
            return (
              <button
                key={id}
                type="button"
                data-testid={`hub-sidebar-org-${id}`}
                onClick={() => onSelectOrgSection(id)}
                className={`flex w-full items-center justify-between gap-2 rounded-lg px-2.5 py-1.5 text-left text-xs transition-colors cursor-pointer ${
                  active
                    ? "bg-[var(--ai4j-accent-soft)] font-semibold text-[var(--ai4j-accent)]"
                    : "text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-surface-2)]/70"
                }`}
              >
                <span className="flex min-w-0 items-center gap-2">
                  <Icon className="h-3.5 w-3.5 shrink-0" />
                  <span className="truncate">{label}</span>
                </span>
                {id === "accounts" && bootstrapStatus?.rootActive && (
                  <Shield className="h-3 w-3 shrink-0 text-[var(--radix-amber-11)]" />
                )}
              </button>
            )
          })}
        </div>
      )}
    </aside>
  )
}

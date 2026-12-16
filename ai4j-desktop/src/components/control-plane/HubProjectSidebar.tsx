import {
  Cpu,
  FolderGit2,
  FolderKanban,
  Inbox,
  KeyRound,
  Layers,
  Plug,
  Plus,
  Server,
  Shield,
  Users,
} from "lucide-react"
import { useState } from "react"
import { useTranslation } from "react-i18next"
import type { HubBootstrapStatus, HubCreateProjectPayload, ProjectBindingSpec } from "@/api/centerTypes"
import { getProjectRoleMeta } from "@/components/control-plane/hubRoleMeta"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog"
import { Input } from "@/components/ui/input"
import { Switch } from "@/components/ui/switch"

export type HubOrgSection = "accounts" | "sso" | "plugins"
export type HubClusterSection = "fleet" | "dispatch" | "peers"

export interface HubProjectSidebarProps {
  projects: ProjectBindingSpec[]
  activeScope: string
  isTenantAdmin: boolean
  bootstrapStatus: HubBootstrapStatus | null
  activeOrgSection: HubOrgSection | null
  activeClusterSection?: HubClusterSection | null
  nodeCount?: number
  creatingProject?: boolean
  createDialogOpen?: boolean
  onCreateDialogOpenChange?: (open: boolean) => void
  onSelectProject: (projectId: string) => void
  onSelectClusterSection?: (section: HubClusterSection) => void
  onSelectOrgSection: (section: HubOrgSection) => void
  onCreateProject: (payload: HubCreateProjectPayload) => Promise<void> | void
}

export function HubProjectSidebar({
  projects,
  activeScope,
  isTenantAdmin,
  bootstrapStatus,
  activeOrgSection,
  activeClusterSection = null,
  nodeCount,
  creatingProject = false,
  createDialogOpen,
  onCreateDialogOpenChange,
  onSelectProject,
  onSelectClusterSection,
  onSelectOrgSection,
  onCreateProject,
}: HubProjectSidebarProps) {
  const { t } = useTranslation()
  const [internalOpen, setInternalOpen] = useState(false)
  const [projectId, setProjectId] = useState("")
  const [remotesInput, setRemotesInput] = useState("")
  const [approvalRequired, setApprovalRequired] = useState(false)

  const dialogOpen = createDialogOpen ?? internalOpen
  const setDialogOpen = (open: boolean) => {
    onCreateDialogOpenChange?.(open)
    if (createDialogOpen === undefined) setInternalOpen(open)
  }

  const handleSubmitCreate = async (e?: React.FormEvent) => {
    e?.preventDefault()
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
    setDialogOpen(false)
  }

  const isProjectsActive = activeOrgSection === null && activeClusterSection === null

  return (
    <>
      <aside
        data-testid="hub-project-sidebar"
        className="flex w-60 shrink-0 flex-col border-r border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]/70"
      >
        <div className="flex min-h-0 flex-1 flex-col gap-5 overflow-y-auto p-3">
          <section className="space-y-1">
            <div className="flex items-center justify-between px-2 pb-1">
              <span className="text-xs font-medium text-[var(--ai4j-text-muted)]">
                {t("center.hubConsole.projectsTitle")}
              </span>
              {isTenantAdmin && (
                <Button
                  size="icon-sm"
                  variant="ghost"
                  data-testid="hub-sidebar-new-project-btn"
                  title={t("center.hubConsole.registerProject")}
                  aria-label={t("center.hubConsole.registerProject")}
                  onClick={() => setDialogOpen(true)}
                >
                  <Plus className="h-4 w-4" />
                </Button>
              )}
            </div>

            <nav className="space-y-0.5" aria-label={t("center.hubConsole.projectsTitle")}>
              <button
                type="button"
                data-testid="hub-sidebar-project-all"
                onClick={() => onSelectProject("")}
                className={`flex h-8 w-full items-center justify-between gap-2 rounded-lg px-2 text-left text-xs transition-colors cursor-pointer ${
                  isProjectsActive && !activeScope
                    ? "bg-[var(--ai4j-accent-soft)] font-medium text-[var(--ai4j-accent)]"
                    : "text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-surface-2)]/70"
                }`}
              >
                <span className="flex min-w-0 items-center gap-2">
                  <Layers className="h-4 w-4 shrink-0 opacity-80" />
                  <span className="truncate">{t("center.hubConsole.allProjects")}</span>
                </span>
                <span className="font-mono text-xs tabular-nums text-[var(--ai4j-text-dim)]">
                  {projects.length}
                </span>
              </button>

              {projects.map((proj) => {
                const selected = isProjectsActive && activeScope === proj.projectId
                const roleMeta = proj.memberRole ? getProjectRoleMeta(proj.memberRole, t) : null
                return (
                  <button
                    key={proj.projectId}
                    type="button"
                    data-testid={`hub-sidebar-project-${proj.projectId}`}
                    onClick={() => onSelectProject(proj.projectId)}
                    className={`flex h-8 w-full items-center justify-between gap-2 rounded-lg px-2 text-left text-xs transition-colors cursor-pointer ${
                      selected
                        ? "bg-[var(--ai4j-accent-soft)] font-medium text-[var(--ai4j-accent)]"
                        : "text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-surface-2)]/70"
                    }`}
                  >
                    <span className="flex min-w-0 items-center gap-2">
                      {proj.allowedRepoRemotes?.length ? (
                        <FolderGit2 className="h-4 w-4 shrink-0 opacity-80" />
                      ) : (
                        <FolderKanban className="h-4 w-4 shrink-0 opacity-80" />
                      )}
                      <span className="truncate font-mono">{proj.projectId}</span>
                    </span>
                    {roleMeta && (
                      <Badge
                        variant="outline"
                        title={roleMeta.description || roleMeta.code}
                        className="shrink-0 px-1.5 py-0 text-[11px] font-normal"
                      >
                        {roleMeta.label}
                      </Badge>
                    )}
                  </button>
                )
              })}

              {projects.length === 0 && (
                <div className="px-2 py-2 text-xs text-[var(--ai4j-text-dim)]">
                  {t("center.hubConsole.noProjectsYet")}
                </div>
              )}
            </nav>
          </section>

          {onSelectClusterSection && (
            <section data-testid="hub-sidebar-cluster" className="space-y-1">
              <div className="px-2 pb-1 text-xs font-medium text-[var(--ai4j-text-muted)]">
                {t("center.hubConsole.clusterTitle")}
              </div>
              <nav className="space-y-0.5" aria-label={t("center.hubConsole.clusterTitle")}>
                {(
                  [
                    ["fleet", Server, t("center.tabs.fleet"), nodeCount],
                    ["dispatch", Cpu, t("centerDispatch.tabLabel"), undefined],
                    ["peers", Inbox, t("centerPeers.tabLabel"), undefined],
                  ] as const
                ).map(([id, Icon, label, count]) => {
                  const active = activeOrgSection === null && activeClusterSection === id
                  return (
                    <button
                      key={id}
                      type="button"
                      data-testid={`center-subtab-${id}`}
                      onClick={() => onSelectClusterSection(id)}
                      className={`flex h-8 w-full items-center justify-between gap-2 rounded-lg px-2 text-left text-xs transition-colors cursor-pointer ${
                        active
                          ? "bg-[var(--ai4j-accent-soft)] font-medium text-[var(--ai4j-accent)]"
                          : "text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-surface-2)]/70"
                      }`}
                    >
                      <span className="flex min-w-0 items-center gap-2">
                        <Icon className="h-4 w-4 shrink-0 opacity-80" />
                        <span className="truncate">{label}</span>
                      </span>
                      {typeof count === "number" && (
                        <span className="font-mono text-xs tabular-nums text-[var(--ai4j-text-dim)]">
                          {count}
                        </span>
                      )}
                    </button>
                  )
                })}
              </nav>
            </section>
          )}
        </div>

        {isTenantAdmin && (
          <div
            data-testid="hub-sidebar-org-admin"
            className="shrink-0 space-y-1 border-t border-[var(--ai4j-border-subtle)] p-3"
          >
            <div className="flex items-center justify-between px-2 pb-1">
              <span className="text-xs font-medium text-[var(--ai4j-text-muted)]">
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
                  className={`flex h-8 w-full items-center justify-between gap-2 rounded-lg px-2 text-left text-xs transition-colors cursor-pointer ${
                    active
                      ? "bg-[var(--ai4j-accent-soft)] font-medium text-[var(--ai4j-accent)]"
                      : "text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-surface-2)]/70"
                  }`}
                >
                  <span className="flex min-w-0 items-center gap-2">
                    <Icon className="h-4 w-4 shrink-0 opacity-80" />
                    <span className="truncate">{label}</span>
                  </span>
                  {id === "accounts" && bootstrapStatus?.rootActive && (
                    <Shield className="h-3.5 w-3.5 shrink-0 text-[var(--radix-amber-11)]" />
                  )}
                </button>
              )
            })}
          </div>
        )}
      </aside>

      <Dialog open={dialogOpen} onOpenChange={setDialogOpen}>
        <DialogContent data-testid="hub-create-project-form" className="max-w-md">
          <DialogHeader>
            <DialogTitle>{t("center.hubConsole.registerProject")}</DialogTitle>
            <DialogDescription>{t("center.hubConsole.registerProjectDesc")}</DialogDescription>
          </DialogHeader>
          <form onSubmit={(e) => void handleSubmitCreate(e)} className="mt-4 space-y-4">
            <div className="space-y-1.5">
              <label
                htmlFor="hub-create-project-id"
                className="block text-xs font-medium text-[var(--ai4j-text-secondary)]"
              >
                {t("center.hubConsole.projectIdLabel")}
              </label>
              <Input
                id="hub-create-project-id"
                data-testid="hub-create-project-id-input"
                value={projectId}
                onChange={(e) => setProjectId(e.target.value)}
                placeholder={t("center.hubConsole.projectIdPlaceholder")}
                className="h-9 font-mono text-sm"
                autoFocus
              />
            </div>

            <div className="space-y-1.5">
              <label
                htmlFor="hub-create-project-remotes"
                className="block text-xs font-medium text-[var(--ai4j-text-secondary)]"
              >
                {t("center.hubConsole.repoRemotesLabel")}
              </label>
              <Input
                id="hub-create-project-remotes"
                data-testid="hub-create-project-remotes-input"
                value={remotesInput}
                onChange={(e) => setRemotesInput(e.target.value)}
                placeholder={t("center.hubConsole.repoRemotesPlaceholder")}
                className="h-9 font-mono text-xs"
              />
            </div>

            <div className="flex items-center justify-between gap-3 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-2.5">
              <span className="text-xs text-[var(--ai4j-text-secondary)]">
                {t("center.hubConsole.approvalRequiredLabel")}
              </span>
              <Switch
                size="sm"
                checked={approvalRequired}
                onCheckedChange={setApprovalRequired}
                aria-label={t("center.hubConsole.approvalRequiredLabel")}
              />
            </div>

            <DialogFooter>
              <Button type="button" size="sm" variant="outline" onClick={() => setDialogOpen(false)}>
                {t("common.cancel")}
              </Button>
              <Button
                type="submit"
                size="sm"
                variant="primary"
                data-testid="hub-create-project-submit"
                disabled={creatingProject || !projectId.trim()}
              >
                {t("center.hubConsole.registerProjectAction")}
              </Button>
            </DialogFooter>
          </form>
        </DialogContent>
      </Dialog>
    </>
  )
}

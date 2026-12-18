import { Check, Copy, Terminal } from "lucide-react"
import { useCallback, useState } from "react"
import { useTranslation } from "react-i18next"
import { Button } from "@/components/ui/button"
import { remotesMatchRepository, type AuthorizedProjectInfo } from "@/lib/centerInviteClient"

export interface JoinCenterProjectListProps {
  projects: AuthorizedProjectInfo[]
  localRemotes?: Record<string, string>
  onToast?: (msg: string) => void
}

function projectLocalRemote(project: AuthorizedProjectInfo, localRemotes?: Record<string, string>): string {
  return project.localRemoteUrl || localRemotes?.[project.projectId] || ""
}

function matchesAnyRemote(project: AuthorizedProjectInfo, localUrl: string): boolean {
  if (!localUrl) return false
  return (project.gitRemotes || []).some((remote) => remotesMatchRepository(localUrl, remote))
}

export function JoinCenterProjectList({ projects, localRemotes, onToast }: JoinCenterProjectListProps) {
  const { t } = useTranslation()
  const [copiedProject, setCopiedProject] = useState<string | null>(null)

  const handleCopyClone = useCallback(
    async (projectId: string, command: string) => {
      try {
        await navigator.clipboard.writeText(command)
        setCopiedProject(projectId)
        onToast?.(t("collabJoin.copyClone"))
        window.setTimeout(() => setCopiedProject(null), 1600)
      } catch {
        onToast?.(command)
      }
    },
    [onToast, t],
  )

  return (
    <div className="space-y-2">
      <div className="text-xs font-medium text-[var(--ai4j-text-secondary)]">
        {t("collabJoin.projectsTitle", { count: projects.length })}
      </div>
      {projects.length === 0 && (
        <p className="text-xs text-[var(--ai4j-text-muted)]">{t("collabJoin.projectsEmpty")}</p>
      )}
      {projects.map((project) => {
        const matched = matchesAnyRemote(project, projectLocalRemote(project, localRemotes))
        const cloneCmd = `git clone ${(project.gitRemotes || [])[0] || project.projectId}`
        return (
          <div
            key={project.projectId}
            data-testid={`join-project-${project.projectId}`}
            className="space-y-1.5 rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3"
          >
            <div className="flex items-center justify-between gap-2">
              <span className="min-w-0 flex-1 truncate text-sm font-medium">{project.projectId}</span>
              {matched && (
                <span
                  data-testid={`join-project-matched-${project.projectId}`}
                  className="inline-flex items-center gap-1 rounded-full bg-[var(--radix-green-3)] px-2 py-0.5 text-xs text-[var(--radix-green-11)]"
                >
                  <Check className="h-3 w-3" />
                  {t("collabJoin.remoteMatched")}
                </span>
              )}
            </div>
            <div className="text-xs text-[var(--ai4j-text-muted)]">
              {t("collabJoin.defaultBranch", { branch: project.defaultBranch || "main" })}
            </div>
            {!matched && (
              <div className="flex items-center gap-1.5 rounded-md border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-elevated)] px-2 py-1">
                <Terminal className="h-3 w-3 shrink-0 text-[var(--ai4j-text-muted)]" />
                <code className="min-w-0 flex-1 truncate font-mono text-xs">{cloneCmd}</code>
                <Button
                  size="sm"
                  variant="ghost"
                  className="h-6 px-1.5 text-xs"
                  data-testid={`join-project-copy-${project.projectId}`}
                  onClick={() => void handleCopyClone(project.projectId, cloneCmd)}
                >
                  {copiedProject === project.projectId ? (
                    <Check className="h-3 w-3 text-[var(--radix-green-11)]" />
                  ) : (
                    <Copy className="h-3 w-3" />
                  )}
                </Button>
              </div>
            )}
          </div>
        )
      })}
    </div>
  )
}

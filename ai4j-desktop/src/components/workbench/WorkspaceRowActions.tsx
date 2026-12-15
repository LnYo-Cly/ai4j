import { MoreHorizontal, Pencil, Plus, Trash2 } from "lucide-react"
import type React from "react"
import { useTranslation } from "react-i18next"
import { DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuSeparator, DropdownMenuTrigger } from "@/components/ui/dropdown-menu"
import { Tip } from "@/components/ui/tooltip"
import { isNoProjectWorkspace } from "@/lib/sessionTitle"
import { folderBasename } from "@/lib/workspaceFolders"
import type { SessionSnapshot } from "@/types"

interface WorkspaceRowActionsProps {
  workspace: SessionSnapshot
  displayName: string
  onNewSession: () => void
  onEditWorkspace?: (workspace: SessionSnapshot) => void
  onRequestRemove: (target: { path: string; name: string }) => void
}

const ACTION_BTN = "hidden shrink-0 rounded p-0.5 text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] group-hover:inline-flex group-focus-within:inline-flex focus-visible:inline-flex data-[state=open]:inline-flex data-[state=open]:bg-[var(--ai4j-alpha-soft)] cursor-pointer"

export const WorkspaceRowActions: React.FC<WorkspaceRowActionsProps> = ({
  workspace,
  displayName,
  onNewSession,
  onEditWorkspace,
  onRequestRemove,
}) => {
  const { t } = useTranslation()
  const extraFolders = workspace.additionalFolders ?? []
  const noProject = isNoProjectWorkspace(workspace.workspace)
  const isDefault = workspace.sourceType === "default" || noProject || displayName === t("workspacePicker.noProject")
  const canEdit = Boolean(onEditWorkspace && workspace.workspace && workspace.sourceType !== "ssh" && !noProject)
  const canRemove = Boolean(workspace.workspace && !isDefault)
  const hasMenu = canEdit || canRemove

  return (
    <div className="flex shrink-0 items-center gap-0.5">
      {extraFolders.length > 0 && (
        <Tip content={t("workspaceFolders.extraFoldersTooltip", { count: extraFolders.length, names: extraFolders.map((f) => f.alias || folderBasename(f.path)).join(", ") })}>
          <span className="shrink-0 rounded bg-[var(--ai4j-surface-2)] px-1 py-0.5 font-mono text-[12px] font-medium text-[var(--ai4j-text-muted)]">{t("workspaceFolders.extraFoldersCount", { count: extraFolders.length })}</span>
        </Tip>
      )}
      {hasMenu && (
        <DropdownMenu>
          <Tip content={t("sidebar.workspaceRowMenu")}>
            <DropdownMenuTrigger asChild>
              <button
                type="button"
                data-testid="workspace-row-more-btn"
                aria-label={t("sidebar.workspaceRowMenu")}
                onClick={(e) => e.stopPropagation()}
                className={ACTION_BTN}
              >
                <MoreHorizontal className="h-3.5 w-3.5" />
              </button>
            </DropdownMenuTrigger>
          </Tip>
          <DropdownMenuContent align="end" className="w-44">
            {canEdit && (
              <DropdownMenuItem
                data-testid="workspace-menu-edit"
                onSelect={() => onEditWorkspace?.(workspace)}
              >
                <Pencil className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" />
                <span>{t("workspaceFolders.editTooltip")}</span>
              </DropdownMenuItem>
            )}
            {canEdit && canRemove && <DropdownMenuSeparator />}
            {canRemove && (
              <DropdownMenuItem
                variant="destructive"
                data-testid="workspace-menu-remove"
                onSelect={() => onRequestRemove({ path: workspace.workspace, name: displayName })}
              >
                <Trash2 className="h-3.5 w-3.5" />
                <span>{t("sidebar.removeWorkspace")}</span>
              </DropdownMenuItem>
            )}
          </DropdownMenuContent>
        </DropdownMenu>
      )}
      <Tip content={t("sidebar.newSessionIn", { name: displayName })}>
        <button
          type="button"
          data-testid="workspace-row-new-session"
          aria-label={t("sidebar.newSessionIn", { name: displayName })}
          onClick={(e) => {
            e.stopPropagation()
            onNewSession()
          }}
          className={ACTION_BTN}
        >
          <Plus className="h-3.5 w-3.5" />
        </button>
      </Tip>
    </div>
  )
}

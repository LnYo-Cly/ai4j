import { Pencil, Plus, X } from "lucide-react"
import React from "react"
import { useTranslation } from "react-i18next"
import { Tip } from "@/components/ui/tooltip"
import { isNoProjectWorkspace } from "@/lib/sessionTitle"
import { folderBasename } from "@/lib/workspaceFolders"
import type { SessionSnapshot } from "@/types"

interface WorkspaceRowActionsProps {
  workspace: SessionSnapshot
  displayName: string
  active: boolean
  onNewSession: () => void
  onEditWorkspace?: (workspace: SessionSnapshot) => void
  onRequestRemove: (target: { path: string; name: string }) => void
}

export const WorkspaceRowActions: React.FC<WorkspaceRowActionsProps> = ({
  workspace,
  displayName,
  active,
  onNewSession,
  onEditWorkspace,
  onRequestRemove,
}) => {
  const { t } = useTranslation()
  const extraFolders = workspace.additionalFolders ?? []
  const isSsh = workspace.sourceType === "ssh"
  const isDefault =
    workspace.sourceType === "default" ||
    isNoProjectWorkspace(workspace.workspace) ||
    displayName === t("workspacePicker.noProject")
  const canEdit = Boolean(onEditWorkspace && workspace.workspace && !isSsh && !isNoProjectWorkspace(workspace.workspace))

  return (
    <div className="flex shrink-0 items-center gap-0.5">
      {extraFolders.length > 0 && (
        <Tip
          content={t("workspaceFolders.extraFoldersTooltip", {
            count: extraFolders.length,
            names: extraFolders.map((f) => f.alias || folderBasename(f.path)).join(", "),
          })}
        >
          <span className="shrink-0 rounded bg-[var(--ai4j-surface-2)] px-1 py-0.5 font-mono text-[9.5px] font-medium text-[var(--ai4j-text-muted)]">
            {t("workspaceFolders.extraFoldersCount", { count: extraFolders.length })}
          </span>
        </Tip>
      )}
      {canEdit && (
        <Tip content={t("workspaceFolders.editTooltip")}>
          <button
            type="button"
            onClick={(e) => {
              e.stopPropagation()
              onEditWorkspace?.(workspace)
            }}
            className="hidden shrink-0 rounded p-0.5 text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] group-hover:inline-flex cursor-pointer"
          >
            <Pencil className="h-3 w-3" />
          </button>
        </Tip>
      )}
      {active ? (
        <Tip content={t("sidebar.newSessionIn", { name: displayName })}>
          <button
            type="button"
            onClick={onNewSession}
            className="hidden shrink-0 rounded p-0.5 text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] group-hover:inline-flex cursor-pointer"
          >
            <Plus className="h-3.5 w-3.5" />
          </button>
        </Tip>
      ) : (
        workspace.workspace &&
        !isDefault && (
          <Tip content={t("sidebar.removeWorkspace")}>
            <button
              type="button"
              onClick={() =>
                onRequestRemove({
                  path: workspace.workspace,
                  name: displayName,
                })
              }
              className="hidden shrink-0 rounded p-0.5 text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-danger)] group-hover:inline-flex cursor-pointer"
            >
              <X className="h-3 w-3" />
            </button>
          </Tip>
        )
      )}
    </div>
  )
}

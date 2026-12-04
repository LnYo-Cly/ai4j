import React from "react"
import { Folder, Lock, Pencil } from "lucide-react"
import { useTranslation } from "react-i18next"
import { cn } from "@/lib/utils"
import { folderBasename } from "@/lib/workspaceFolders"
import type { WorkspaceFolderItem } from "@/types"

interface WorkspaceRootTabsProps {
  primaryPath?: string | null
  primaryName?: string
  additionalFolders: WorkspaceFolderItem[]
  activeRoot: string
  onSelectRoot: (rootPath: string) => void
}

export const WorkspaceRootTabs: React.FC<WorkspaceRootTabsProps> = ({
  primaryPath,
  primaryName,
  additionalFolders,
  activeRoot,
  onSelectRoot,
}) => {
  const { t } = useTranslation()
  if (additionalFolders.length === 0) return null

  const primaryLabel = primaryPath ? folderBasename(primaryPath) : primaryName || t("workspaceFolders.rootTabPrimary")

  return (
    <div className="flex items-center gap-1 overflow-x-auto border-b border-zinc-100 bg-zinc-50/60 px-2 py-1.5 dark:border-zinc-800/80 dark:bg-zinc-900/40">
      <button
        type="button"
        onClick={() => onSelectRoot("")}
        title={primaryPath || primaryLabel}
        className={cn(
          "inline-flex shrink-0 items-center gap-1 rounded-md px-2 py-1 text-[11px] font-medium transition-colors cursor-pointer",
          activeRoot === ""
            ? "bg-blue-50 text-blue-700 ring-1 ring-blue-500/25 dark:bg-blue-500/18 dark:text-blue-300"
            : "text-zinc-600 hover:bg-zinc-200/70 dark:text-zinc-400 dark:hover:bg-zinc-800",
        )}
      >
        <Folder className="h-3 w-3 shrink-0" />
        <span className="max-w-[110px] truncate">{primaryLabel}</span>
        <span className="rounded bg-blue-500/12 px-1 text-[9.5px] font-semibold text-blue-600 dark:text-blue-300">
          {t("workspaceFolders.primaryBadge")}
        </span>
      </button>

      {additionalFolders.map((folder) => {
        const label = folder.alias?.trim() || folderBasename(folder.path)
        const selected = activeRoot === folder.path
        const writable = Boolean(folder.writable)
        return (
          <button
            key={folder.path}
            type="button"
            onClick={() => onSelectRoot(folder.path)}
            title={`${folder.path} (${writable ? t("workspaceFolders.writableBadge") : t("workspaceFolders.readOnlyBadge")})`}
            className={cn(
              "inline-flex shrink-0 items-center gap-1 rounded-md px-2 py-1 text-[11px] font-medium transition-colors cursor-pointer",
              selected
                ? "bg-blue-50 text-blue-700 ring-1 ring-blue-500/25 dark:bg-blue-500/18 dark:text-blue-300"
                : "text-zinc-600 hover:bg-zinc-200/70 dark:text-zinc-400 dark:hover:bg-zinc-800",
            )}
          >
            {writable ? (
              <Pencil className="h-2.5 w-2.5 shrink-0 text-emerald-500" />
            ) : (
              <Lock className="h-2.5 w-2.5 shrink-0 text-zinc-400" />
            )}
            <span className="max-w-[110px] truncate">{label}</span>
          </button>
        )
      })}
    </div>
  )
}

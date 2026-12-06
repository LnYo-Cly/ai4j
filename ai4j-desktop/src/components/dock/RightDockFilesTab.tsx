import { ChevronDown, ChevronRight, RefreshCw, Search } from "lucide-react"
import { useTranslation } from "react-i18next"
import { WorkspaceFileIcon, WorkspaceFolderIcon } from "@/components/ui/file-icon"
import { Tip } from "@/components/ui/tooltip"
import { WorkspaceRootTabs } from "@/components/workbench/WorkspaceRootTabs"
import { normalizeReviewPath } from "@/lib/sessionTitle"
import { cn } from "@/lib/utils"
import type { FileTreeEntry, WorkspaceFolderItem } from "@/types"

export interface RightDockFilesTabProps {
  workspacePath?: string | null
  workspaceName?: string
  additionalFolders: WorkspaceFolderItem[]
  activeTreeRoot: string
  fileFilter: string
  changedOnly: boolean
  treeLoading: boolean
  treeEntries: FileTreeEntry[]
  expandedDirs: Record<string, FileTreeEntry[]>
  modifiedFiles: Array<{ path: string; added: number; removed: number }>
  modifiedByPath: Map<string, { path: string; added: number; removed: number }>
  onSelectRoot: (nextRoot: string) => void
  onFileFilterChange: (q: string) => void
  onToggleChangedOnly: () => void
  onRefreshTree: () => void
  onToggleDir: (dirPath: string) => void
  onOpenFile: (path: string) => void
}

export function RightDockFilesTab({
  workspacePath,
  workspaceName,
  additionalFolders,
  activeTreeRoot,
  fileFilter,
  changedOnly,
  treeLoading,
  treeEntries,
  expandedDirs,
  modifiedFiles,
  modifiedByPath,
  onSelectRoot,
  onFileFilterChange,
  onToggleChangedOnly,
  onRefreshTree,
  onToggleDir,
  onOpenFile,
}: RightDockFilesTabProps) {
  const { t } = useTranslation()

  const renderTreeNodes = (entries: FileTreeEntry[], depth = 0) => {
    const q = fileFilter.trim().toLowerCase()
    const filtered = q
      ? entries.filter((e) => e.name.toLowerCase().includes(q) || e.isDir)
      : entries
    return filtered.map((entry) => {
      const isExpanded = Boolean(expandedDirs[entry.path])
      const modInfo = !entry.isDir ? modifiedByPath.get(normalizeReviewPath(entry.path)) : undefined
      return (
        <div key={entry.path}>
          <button
            type="button"
            onClick={() => (entry.isDir ? onToggleDir(entry.path) : onOpenFile(entry.path))}
            style={{ paddingLeft: `${8 + depth * 14}px` }}
            className="flex w-full items-center gap-1.5 rounded-lg px-2 py-1 text-left text-xs text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
          >
            {entry.isDir ? (
              <>
                {isExpanded ? (
                  <ChevronDown className="h-3 w-3 shrink-0 text-[var(--ai4j-text-dim)]" />
                ) : (
                  <ChevronRight className="h-3 w-3 shrink-0 text-[var(--ai4j-text-dim)]" />
                )}
                <WorkspaceFolderIcon folderName={entry.name} className="h-3.5 w-3.5 shrink-0" />
              </>
            ) : (
              <>
                <span className="w-3 shrink-0" />
                <WorkspaceFileIcon fileName={entry.name} className="h-3.5 w-3.5 shrink-0" />
              </>
            )}
            <span className="min-w-0 flex-1 truncate">{entry.name}</span>
            {modInfo && (
              <span className="inline-flex shrink-0 items-center gap-1 font-mono text-[10px] tabular-nums">
                <span className="h-1.5 w-1.5 rounded-full bg-amber-500" />
                {modInfo.added > 0 && (
                  <span className="text-emerald-600 dark:text-emerald-400">+{modInfo.added}</span>
                )}
                {modInfo.removed > 0 && <span className="text-rose-500">-{modInfo.removed}</span>}
              </span>
            )}
          </button>
          {entry.isDir &&
            isExpanded &&
            expandedDirs[entry.path] &&
            renderTreeNodes(expandedDirs[entry.path], depth + 1)}
        </div>
      )
    })
  }

  return (
    <div className="flex h-full flex-col">
      <WorkspaceRootTabs
        primaryPath={workspacePath}
        primaryName={workspaceName}
        additionalFolders={additionalFolders}
        activeRoot={activeTreeRoot}
        onSelectRoot={onSelectRoot}
      />
      <div className="flex items-center gap-1.5 border-b border-[var(--ai4j-border-subtle)] px-2.5 py-2">
        <Search className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
        <input
          value={fileFilter}
          onChange={(e) => onFileFilterChange(e.target.value)}
          placeholder={t("rightDock.files.filterPlaceholder")}
          className="min-w-0 flex-1 bg-transparent text-xs text-[var(--ai4j-text-primary)] outline-none placeholder:text-[var(--ai4j-text-dim)]"
        />
        {modifiedFiles.length > 0 && (
          <Tip content={t("dockModern.changedOnlyTip")}>
            <button
              type="button"
              data-testid="files-changed-only-toggle"
              onClick={onToggleChangedOnly}
              className={cn(
                "shrink-0 rounded-md px-1.5 py-0.5 text-[10.5px] font-medium transition-colors cursor-pointer",
                changedOnly
                  ? "bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]"
                  : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
              )}
            >
              {t("dockModern.changedOnly")}
            </button>
          </Tip>
        )}
        <button
          type="button"
          onClick={onRefreshTree}
          title={t("rightDock.files.refreshTree")}
          className="rounded p-1 text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
        >
          <RefreshCw className={cn("h-3 w-3", treeLoading && "animate-spin")} />
        </button>
      </div>
      <div className="flex-1 overflow-y-auto p-1.5">
        {changedOnly && modifiedFiles.length > 0 ? (
          <div className="space-y-0.5">
            {modifiedFiles
              .filter(
                (mf) =>
                  !fileFilter.trim() ||
                  mf.path.toLowerCase().includes(fileFilter.trim().toLowerCase()),
              )
              .map((mf) => {
                const norm = normalizeReviewPath(mf.path)
                const base = norm.split("/").pop() || norm
                return (
                  <button
                    key={mf.path}
                    type="button"
                    onClick={() => onOpenFile(mf.path)}
                    title={mf.path}
                    className="flex w-full items-center gap-1.5 rounded-lg px-2 py-1 text-left text-xs text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                  >
                    <WorkspaceFileIcon fileName={base} className="h-3.5 w-3.5 shrink-0" />
                    <span className="min-w-0 flex-1 truncate font-mono text-[11.5px]">{norm}</span>
                    <span className="shrink-0 font-mono text-[10px] tabular-nums">
                      {mf.added > 0 && (
                        <span className="text-emerald-600 dark:text-emerald-400">+{mf.added}</span>
                      )}
                      {mf.added > 0 && mf.removed > 0 && " "}
                      {mf.removed > 0 && <span className="text-rose-500">-{mf.removed}</span>}
                    </span>
                  </button>
                )
              })}
          </div>
        ) : treeEntries.length === 0 ? (
          <div className="p-4 text-center text-xs text-[var(--ai4j-text-dim)]">
            {treeLoading ? t("rightDock.files.loadingWorkspace") : t("rightDock.files.noFiles")}
          </div>
        ) : (
          renderTreeNodes(treeEntries)
        )}
      </div>
    </div>
  )
}

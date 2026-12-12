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

const ROW_CLS = "flex w-full cursor-pointer items-center gap-1.5 rounded-lg px-2 py-1 text-left text-xs text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]"

const DiffNumbers = ({ added, removed, dot }: { added: number; removed: number; dot?: boolean }) => (
  <span className="inline-flex shrink-0 items-center gap-1 font-mono text-[12px] tabular-nums">
    {dot && <span className="h-1.5 w-1.5 rounded-full bg-amber-500" />}
    {added > 0 && <span className="text-emerald-600 dark:text-emerald-400">+{added}</span>}
    {removed > 0 && <span className="text-rose-500">-{removed}</span>}
  </span>
)

export function RightDockFilesTab({
  workspacePath, workspaceName, additionalFolders, activeTreeRoot, fileFilter,
  changedOnly, treeLoading, treeEntries, expandedDirs, modifiedFiles, modifiedByPath,
  onSelectRoot, onFileFilterChange, onToggleChangedOnly, onRefreshTree, onToggleDir, onOpenFile,
}: RightDockFilesTabProps) {
  const { t } = useTranslation()
  const q = fileFilter.trim().toLowerCase()

  const renderTree = (entries: FileTreeEntry[], depth = 0) =>
    (q ? entries.filter((e) => e.name.toLowerCase().includes(q) || e.isDir) : entries).map((entry) => {
      const children = expandedDirs[entry.path]
      const modInfo = !entry.isDir ? modifiedByPath.get(normalizeReviewPath(entry.path)) : undefined
      const normPath = normalizeReviewPath(entry.path)
      const Chevron = children ? ChevronDown : ChevronRight
      return (
        <div key={entry.path}>
          <button
            type="button"
            aria-expanded={entry.isDir ? Boolean(children) : undefined}
            data-side-panel-file-path={!entry.isDir ? normPath : undefined}
            onClick={() => (entry.isDir ? onToggleDir(entry.path) : onOpenFile(entry.path))}
            style={{ paddingLeft: `${8 + depth * 14}px` }}
            className={ROW_CLS}
          >
            {entry.isDir ? (
              <><Chevron className="h-3 w-3 shrink-0 text-[var(--ai4j-text-dim)]" /><WorkspaceFolderIcon folderName={entry.name} className="h-3.5 w-3.5 shrink-0" /></>
            ) : (
              <><span className="w-3 shrink-0" /><WorkspaceFileIcon fileName={entry.name} className="h-3.5 w-3.5 shrink-0" /></>
            )}
            <span className="min-w-0 flex-1 truncate">{entry.name}</span>
            {modInfo && <DiffNumbers added={modInfo.added} removed={modInfo.removed} dot />}
          </button>
          {entry.isDir && children && renderTree(children, depth + 1)}
        </div>
      )
    })

  return (
    <div className="flex h-full flex-col">
      <WorkspaceRootTabs primaryPath={workspacePath} primaryName={workspaceName} additionalFolders={additionalFolders} activeRoot={activeTreeRoot} onSelectRoot={onSelectRoot} />
      <div className="flex items-center gap-1.5 border-b border-[var(--ai4j-border-subtle)] px-2.5 py-2">
        <Search className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
        <input value={fileFilter} onChange={(e) => onFileFilterChange(e.target.value)} placeholder={t("rightDock.files.filterPlaceholder")} className="min-w-0 flex-1 bg-transparent text-xs text-[var(--ai4j-text-primary)] outline-none placeholder:text-[var(--ai4j-text-dim)]" />
        {modifiedFiles.length > 0 && (
          <Tip content={t("dockModern.changedOnlyTip")}>
            <button type="button" data-testid="files-changed-only-toggle" onClick={onToggleChangedOnly} className={cn("shrink-0 cursor-pointer rounded-md px-1.5 py-0.5 text-[12px] font-medium transition-colors", changedOnly ? "bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]" : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]")}>
              {t("dockModern.changedOnly")}
            </button>
          </Tip>
        )}
        <button type="button" onClick={onRefreshTree} title={t("rightDock.files.refreshTree")} aria-label={t("rightDock.files.refreshTree")} className="cursor-pointer rounded p-1 text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]">
          <RefreshCw className={cn("h-3 w-3", treeLoading && "animate-spin")} />
        </button>
      </div>
      <div data-side-panel-list-scroll="true" className="flex-1 overflow-y-auto p-1.5">
        {changedOnly && modifiedFiles.length > 0 ? (
          <div className="space-y-0.5">
            {modifiedFiles.filter((mf) => !q || mf.path.toLowerCase().includes(q)).map((mf) => {
              const norm = normalizeReviewPath(mf.path)
              return (
                <button key={mf.path} type="button" data-side-panel-file-path={norm} onClick={() => onOpenFile(mf.path)} title={mf.path} className={ROW_CLS}>
                  <WorkspaceFileIcon fileName={norm.split("/").pop() || norm} className="h-3.5 w-3.5 shrink-0" />
                  <span className="min-w-0 flex-1 truncate font-mono text-[12px]">{norm}</span>
                  <DiffNumbers added={mf.added} removed={mf.removed} />
                </button>
              )
            })}
          </div>
        ) : treeEntries.length === 0 ? (
          <div className="p-4 text-center text-xs text-[var(--ai4j-text-dim)]">{treeLoading ? t("rightDock.files.loadingWorkspace") : t("rightDock.files.noFiles")}</div>
        ) : renderTree(treeEntries)}
      </div>
    </div>
  )
}

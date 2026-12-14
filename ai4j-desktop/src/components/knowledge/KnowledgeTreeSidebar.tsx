import {
  ArrowLeft,
  ChevronDown,
  ChevronRight,
  Database,
  FileText,
  Folder,
  FolderOpen,
  FolderPlus,
  Globe,
  Loader2,
  Lock,
  Plus,
  RefreshCw,
  StickyNote,
  Trash2,
  Unlink,
  Upload,
} from "lucide-react"
import { useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import { handleTitlebarMouseDown, isMacTauriDesktop } from "@/components/WindowControls"
import { KnowledgeIndexStatusBadge } from "@/components/knowledge/KnowledgeIndexStatusBadge"
import { Tip } from "@/components/ui/tooltip"
import type { VersionedDocumentSummary } from "@/api/knowledgeClient"
import {
  buildDocumentFolderTree,
  canMutateDataset,
  isInlineNoteDocument,
  type DocumentTreeNode,
} from "@/lib/knowledgeUtils"
import { cn } from "@/lib/utils"
import type { DatasetScope, DatasetView, KnowledgeDocumentSummary, KnowledgeProgressEvent } from "@/types/knowledge"

export interface KnowledgeTreeSidebarProps {
  width: number
  datasets: DatasetView[]
  activeDatasetId: string | null
  activeDocumentId: string | null
  documentsByDataset: Record<string, KnowledgeDocumentSummary[]>
  syncingDatasetId: string | null
  syncingByDataset?: Record<string, KnowledgeProgressEvent | null>
  uploadingDatasetId: string | null
  onSelectDataset: (datasetId: string) => void
  onSelectDocument: (datasetId: string, documentId: string) => void
  onOpenCreateDataset: () => void
  onOpenLinkFolder: () => void
  onOpenCreateNote: (datasetId: string) => void
  onOpenConnectRemote: () => void
  onUploadFiles: (datasetId: string, files: FileList) => void
  onSyncDataset: (datasetId: string) => void
  onCancelSyncDataset?: (datasetId: string) => void
  onRequestDeleteDataset: (dataset: DatasetView) => void
  onRequestDeleteDocument: (dataset: DatasetView, doc: KnowledgeDocumentSummary) => void
  onBackToWorkbench?: () => void
  embeddedInPane?: boolean
}

const SCOPE_ORDER: DatasetScope[] = ["PERSONAL", "WORKSPACE", "REMOTE"]

export function KnowledgeTreeSidebar({
  width,
  datasets,
  activeDatasetId,
  activeDocumentId,
  documentsByDataset,
  syncingDatasetId,
  syncingByDataset,
  uploadingDatasetId,
  onSelectDataset,
  onSelectDocument,
  onOpenCreateDataset,
  onOpenLinkFolder,
  onOpenCreateNote,
  onOpenConnectRemote,
  onUploadFiles,
  onSyncDataset,
  onCancelSyncDataset,
  onRequestDeleteDataset,
  onRequestDeleteDocument,
  onBackToWorkbench,
  embeddedInPane = false,
}: KnowledgeTreeSidebarProps) {
  const { t } = useTranslation()
  const showWindowChrome = !embeddedInPane
  const isMacTauri = showWindowChrome && isMacTauriDesktop()
  const [collapsedGroups, setCollapsedGroups] = useState<Record<string, boolean>>({})
  const [expandedDatasets, setExpandedDatasets] = useState<Record<string, boolean>>({})
  const [collapsedDirs, setCollapsedDirs] = useState<Record<string, boolean>>({})
  const uploadInputRef = useRef<HTMLInputElement | null>(null)
  const uploadTargetDatasetRef = useRef<string | null>(null)

  const grouped = useMemo(() => {
    const map: Record<DatasetScope, DatasetView[]> = {
      PERSONAL: [],
      WORKSPACE: [],
      REMOTE: [],
    }
    for (const ds of datasets) {
      map[ds.scope || "PERSONAL"].push(ds)
    }
    return map
  }, [datasets])

  const triggerUploadFor = (datasetId: string) => {
    uploadTargetDatasetRef.current = datasetId
    uploadInputRef.current?.click()
  }

  const renderDocNodes = (dataset: DatasetView, nodes: DocumentTreeNode[], depth: number) => {
    const writable = canMutateDataset(dataset)
    return nodes.map((node) => {
      if (node.isDir) {
        const dirKey = `${dataset.id}:${node.path}`
        const isCollapsed = Boolean(collapsedDirs[dirKey])
        return (
          <div key={dirKey}>
            <button
              type="button"
              onClick={() => setCollapsedDirs((prev) => ({ ...prev, [dirKey]: !prev[dirKey] }))}
              style={{ paddingLeft: `${12 + depth * 12}px` }}
              className="flex w-full items-center gap-1.5 rounded-lg py-1 pr-2 text-[12px] text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-alpha-subtle)] cursor-pointer"
            >
              {isCollapsed ? (
                <ChevronRight className="h-3 w-3 shrink-0 text-[var(--ai4j-text-dim)]" />
              ) : (
                <ChevronDown className="h-3 w-3 shrink-0 text-[var(--ai4j-text-dim)]" />
              )}
              {isCollapsed ? (
                <Folder className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-muted)]" />
              ) : (
                <FolderOpen className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" />
              )}
              <span className="truncate">{node.name}</span>
            </button>
            {!isCollapsed && renderDocNodes(dataset, node.children, depth + 1)}
          </div>
        )
      }

      const doc = node.document! as VersionedDocumentSummary
      const isSelected = activeDatasetId === dataset.id && activeDocumentId === doc.documentId
      const isNote = isInlineNoteDocument(doc)
      const isDenied = doc.indexStatus === "access_denied"
      return (
        <div
          key={doc.documentId}
          style={{ paddingLeft: `${18 + depth * 12}px` }}
          className={cn(
            "group flex items-center gap-1.5 rounded-lg py-1 pr-1.5 text-[12px] transition-colors",
            isSelected
              ? "bg-[var(--ai4j-accent-soft)] font-medium text-[var(--ai4j-accent)]"
              : "text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)]",
          )}
        >
          <button
            type="button"
            onClick={() => onSelectDocument(dataset.id, doc.documentId)}
            className="flex min-w-0 flex-1 items-center gap-1.5 text-left cursor-pointer"
          >
            {isNote ? (
              <StickyNote className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-warning)]" />
            ) : (
              <FileText className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-muted)]" />
            )}
            <span title={isDenied ? doc.documentId : node.name} className="min-w-0 flex-1 truncate">
              {isDenied ? doc.documentId : node.name}
            </span>
            {doc.indexStatus && doc.indexStatus !== "ready" && (
              <KnowledgeIndexStatusBadge status={doc.indexStatus} compact errorMessage={doc.errorMessage} />
            )}
            {!isDenied && (
              <span className="shrink-0 font-mono text-[12px] tabular-nums text-[var(--ai4j-text-dim)]">
                {doc.chunkCount}
              </span>
            )}
          </button>
          {writable && (
            <button
              type="button"
              aria-label={t("knowledge.actions.deleteDocument")}
              onClick={(e) => {
                e.stopPropagation()
                onRequestDeleteDocument(dataset, doc)
              }}
              className="hidden shrink-0 rounded p-0.5 text-[var(--ai4j-text-dim)] transition-colors hover:bg-[var(--ai4j-danger-soft)] hover:text-[var(--ai4j-danger)] group-hover:inline-flex cursor-pointer"
            >
              <Trash2 className="h-3 w-3" />
            </button>
          )}
        </div>
      )
    })
  }

  return (
    <aside
      style={{ width }}
      className="flex h-full shrink-0 flex-col border-r border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]"
    >
      <input
        ref={uploadInputRef}
        type="file"
        multiple
        className="hidden"
        onChange={(e) => {
          const targetId = uploadTargetDatasetRef.current
          if (targetId && e.target.files && e.target.files.length > 0) {
            onUploadFiles(targetId, e.target.files)
          }
          e.target.value = ""
        }}
      />

      {isMacTauri && (
        <div
          data-macos-titlebar-inset="true"
          data-tauri-drag-region
          onMouseDown={handleTitlebarMouseDown}
          className="h-9 w-full shrink-0 select-none"
        />
      )}

      {/* Single-track top bar with Back-to-App + Tauri Drag Region */}
      {onBackToWorkbench && (
        <div
          data-window-chrome={showWindowChrome ? "true" : undefined}
          data-tauri-drag-region={showWindowChrome || undefined}
          onMouseDown={showWindowChrome ? handleTitlebarMouseDown : undefined}
          className={cn(
            "flex shrink-0 select-none items-center gap-2 px-3",
            isMacTauri ? "h-10" : "h-12 border-b border-[var(--ai4j-border-subtle)]",
          )}
        >
          <button
            type="button"
            data-testid="knowledge-back-to-workbench"
            onClick={onBackToWorkbench}
            className="inline-flex min-w-0 items-center gap-1.5 rounded-lg px-2 py-1.5 text-[12px] font-medium text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-alpha-subtle)] hover:text-[var(--ai4j-text-primary)] active:scale-[0.98] cursor-pointer"
          >
            <ArrowLeft className="h-3.5 w-3.5 shrink-0" />
            <span className="truncate">{t("chat.backToWorkbench")}</span>
          </button>
        </div>
      )}

      {/* Action Strip */}
      <div className="flex items-center justify-between gap-1 border-b border-[var(--ai4j-border-subtle)] px-3 py-2">
        <span className="text-[12px] font-semibold text-[var(--ai4j-text-primary)]">
          {t("knowledge.navTitle")}
        </span>
        <div className="flex items-center gap-0.5">
          <Tip content={t("knowledge.actions.createDataset")}>
            <button
              type="button"
              aria-label={t("knowledge.actions.createDataset")}
              onClick={onOpenCreateDataset}
              className="rounded-lg p-1.5 text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
            >
              <Plus className="h-3.5 w-3.5" />
            </button>
          </Tip>
          <Tip content={t("knowledge.actions.linkFolder")}>
            <button
              type="button"
              aria-label={t("knowledge.actions.linkFolder")}
              onClick={onOpenLinkFolder}
              className="rounded-lg p-1.5 text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
            >
              <FolderPlus className="h-3.5 w-3.5" />
            </button>
          </Tip>
          <Tip content={t("knowledge.actions.connectRemote")}>
            <button
              type="button"
              aria-label={t("knowledge.actions.connectRemote")}
              onClick={onOpenConnectRemote}
              className="rounded-lg p-1.5 text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
            >
              <Globe className="h-3.5 w-3.5" />
            </button>
          </Tip>
        </div>
      </div>

      {/* Grouped Datasets & Document Trees */}
      <div className="min-h-0 flex-1 overflow-y-auto px-2 py-2.5 space-y-3">
        {SCOPE_ORDER.map((scope) => {
          const list = grouped[scope]
          const isCollapsed = Boolean(collapsedGroups[scope])
          const label =
            scope === "PERSONAL"
              ? t("knowledge.groups.personal")
              : scope === "WORKSPACE"
                ? t("knowledge.groups.workspace")
                : t("knowledge.groups.remote")

          return (
            <div key={scope}>
              <button
                type="button"
                onClick={() => setCollapsedGroups((prev) => ({ ...prev, [scope]: !prev[scope] }))}
                className="flex w-full items-center gap-1.5 px-1.5 py-1 text-[12px] font-medium tracking-wide text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
              >
                {isCollapsed ? (
                  <ChevronRight className="h-3 w-3 shrink-0" />
                ) : (
                  <ChevronDown className="h-3 w-3 shrink-0" />
                )}
                <span className="flex-1 text-left">{label}</span>
                {scope === "REMOTE" && <Lock className="h-3 w-3 text-[var(--ai4j-text-dim)]" />}
                <span className="font-mono text-[12px] text-[var(--ai4j-text-dim)]">
                  {list.length}
                </span>
              </button>

              {!isCollapsed && (
                <div className="mt-1 space-y-1">
                  {list.map((ds) => {
                    const isActive = activeDatasetId === ds.id
                    const isExpanded = expandedDatasets[ds.id] ?? isActive
                    const isSyncing = syncingByDataset
                      ? ds.id in syncingByDataset
                      : syncingDatasetId === ds.id
                    const isUploading = uploadingDatasetId === ds.id
                    const writable = canMutateDataset(ds)
                    const docs = documentsByDataset[ds.id] || []
                    const treeNodes = isExpanded ? buildDocumentFolderTree(docs) : []

                    const statusDotColor = isSyncing || isUploading
                      ? "var(--ai4j-accent)"
                      : ds.reindexRequired || ds.dirtyCount > 0
                        ? "var(--ai4j-warning)"
                        : ds.documentCount > 0 || ds.scope === "REMOTE"
                          ? "var(--ai4j-success)"
                          : "var(--ai4j-text-dim)"

                    return (
                      <div key={ds.id} className="space-y-0.5">
                        <div
                          className={cn(
                            "group flex items-center gap-1.5 rounded-xl px-2 py-1.5 text-[12px] transition-colors",
                            isActive
                              ? "bg-[var(--ai4j-surface-2)] font-medium text-[var(--ai4j-text-primary)]"
                              : "text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-subtle)]",
                          )}
                        >
                          <button
                            type="button"
                            onClick={() => {
                              setExpandedDatasets((prev) => ({ ...prev, [ds.id]: !isExpanded }))
                              onSelectDataset(ds.id)
                            }}
                            className="flex min-w-0 flex-1 items-center gap-1.5 text-left cursor-pointer"
                          >
                            {isExpanded ? (
                              <ChevronDown className="h-3 w-3 shrink-0 text-[var(--ai4j-text-dim)]" />
                            ) : (
                              <ChevronRight className="h-3 w-3 shrink-0 text-[var(--ai4j-text-dim)]" />
                            )}
                            <span
                              className={cn(
                                "h-1.5 w-1.5 shrink-0 rounded-full",
                                (isSyncing || isUploading) && "animate-pulse",
                              )}
                              style={{ backgroundColor: statusDotColor }}
                            />
                            {ds.scope === "REMOTE" ? (
                              <Globe className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" />
                            ) : ds.sourceType === "LINKED_FOLDER" ? (
                              <Folder className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-warning)]" />
                            ) : (
                              <Database className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-muted)]" />
                            )}
                            <span className="min-w-0 flex-1 truncate">{ds.name}</span>
                            {ds.obsidianVault && (
                              <span
                                title={t("knowledgeV3.modes.obsidianVaultBadge")}
                                className="shrink-0 rounded bg-[var(--ai4j-accent-soft)] px-1 py-0 text-[12px] font-semibold text-[var(--ai4j-accent)]"
                              >
                                OB
                              </span>
                            )}
                            {ds.hasWiki && (
                              <span
                                title={t("knowledgeV3.modes.wikiRevBadge", { rev: ds.wikiRevision ?? 1 })}
                                className="shrink-0 rounded bg-[var(--ai4j-surface-3)] px-1 py-0 font-mono text-[12px] text-[var(--ai4j-success)]"
                              >
                                W
                              </span>
                            )}
                            {!writable && (
                              <Lock className="h-3 w-3 shrink-0 text-[var(--ai4j-text-dim)]" />
                            )}
                          </button>

                          {/* Quiet Incremental Sync Badge */}
                          {ds.linkedFolderPath && writable && (ds.dirtyCount > 0 || isSyncing) && (
                            <button
                              type="button"
                              disabled={isSyncing && !onCancelSyncDataset}
                              onClick={(e) => {
                                e.stopPropagation()
                                if (isSyncing) {
                                  onCancelSyncDataset?.(ds.id)
                                } else {
                                  onSyncDataset(ds.id)
                                }
                              }}
                              title={isSyncing ? t("knowledge.actions.cancelSync") : t("knowledge.actions.syncNow")}
                              className="inline-flex shrink-0 items-center gap-1 rounded-full bg-[var(--ai4j-surface-3)] px-1.5 py-0.5 text-[12px] font-medium text-[var(--ai4j-warning)] transition-colors hover:bg-[var(--ai4j-accent-soft)] hover:text-[var(--ai4j-accent)] cursor-pointer"
                            >
                              <RefreshCw className={cn("h-2.5 w-2.5", isSyncing && "animate-spin")} />
                              <span>
                                {isSyncing
                                  ? t("knowledge.modes.syncing")
                                  : t("knowledge.actions.syncChanged", { count: ds.dirtyCount })}
                              </span>
                            </button>
                          )}

                          {/* Hover dataset quick actions (mutations strictly guarded by `writable`) */}
                          <div className="hidden items-center gap-0.5 group-hover:flex">
                            {writable && (
                              <>
                                <Tip content={t("knowledge.actions.uploadFile")}>
                                  <button
                                    type="button"
                                    aria-label={t("knowledge.actions.uploadFile")}
                                    onClick={(e) => {
                                      e.stopPropagation()
                                      triggerUploadFor(ds.id)
                                    }}
                                    className="rounded p-1 text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                                  >
                                    {isUploading ? (
                                      <Loader2 className="h-3 w-3 animate-spin" />
                                    ) : (
                                      <Upload className="h-3 w-3" />
                                    )}
                                  </button>
                                </Tip>
                                <Tip content={t("knowledge.actions.newNote")}>
                                  <button
                                    type="button"
                                    aria-label={t("knowledge.actions.newNote")}
                                    onClick={(e) => {
                                      e.stopPropagation()
                                      onOpenCreateNote(ds.id)
                                    }}
                                    className="rounded p-1 text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                                  >
                                    <StickyNote className="h-3 w-3" />
                                  </button>
                                </Tip>
                              </>
                            )}
                            {ds.linkedFolderPath && writable && ds.dirtyCount === 0 && !isSyncing && (
                              <Tip content={t("knowledge.actions.syncNow")}>
                                <button
                                  type="button"
                                  aria-label={t("knowledge.actions.syncNow")}
                                  onClick={(e) => {
                                    e.stopPropagation()
                                    onSyncDataset(ds.id)
                                  }}
                                  className="rounded p-1 text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                                >
                                  <RefreshCw className="h-3 w-3" />
                                </button>
                              </Tip>
                            )}
                            <Tip
                              content={
                                ds.scope === "REMOTE"
                                  ? t("knowledge.actions.disconnectRemote")
                                  : t("knowledge.actions.deleteDataset")
                              }
                            >
                              <button
                                type="button"
                                aria-label={
                                  ds.scope === "REMOTE"
                                    ? t("knowledge.actions.disconnectRemote")
                                    : t("knowledge.actions.deleteDataset")
                                }
                                onClick={(e) => {
                                  e.stopPropagation()
                                  onRequestDeleteDataset(ds)
                                }}
                                className="rounded p-1 text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-danger-soft)] hover:text-[var(--ai4j-danger)] cursor-pointer"
                              >
                                {ds.scope === "REMOTE" ? (
                                  <Unlink className="h-3 w-3" />
                                ) : (
                                  <Trash2 className="h-3 w-3" />
                                )}
                              </button>
                            </Tip>
                          </div>
                        </div>

                        {isExpanded && ds.scope !== "REMOTE" && treeNodes.length > 0 && (
                          <div className="space-y-0.5">{renderDocNodes(ds, treeNodes, 0)}</div>
                        )}
                      </div>
                    )
                  })}
                </div>
              )}
            </div>
          )
        })}
      </div>
    </aside>
  )
}

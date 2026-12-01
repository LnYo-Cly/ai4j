import {
  Brain,
  ChevronDown,
  ChevronUp,
  Clock,
  Download,
  Edit3,
  FileText,
  Folder,
  Globe,
  Hash,
  Loader2,
  Plus,
  RefreshCw,
  Search,
  Trash2,
  X,
} from "lucide-react"
import { useCallback, useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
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
import { cn, formatRelativeTime } from "@/lib/utils"
import type { MemoryEntryItem, MemoryEntryType, MemoryScope } from "@/types"

export interface MemoryViewProps {
  client: DesktopDaemonClient
  connected: boolean
  workspaceName: string
  activeSessionId: string | null
  onToast: (msg: string) => void
}

type ScopeFilter = "all" | MemoryScope
type TypeFilter = "all" | MemoryEntryType

const MEMORY_TYPES: MemoryEntryType[] = ["user", "feedback", "project", "reference"]

const TYPE_BADGE_VARIANT: Record<MemoryEntryType, "blue" | "amber" | "emerald" | "violet"> = {
  user: "blue",
  feedback: "amber",
  project: "emerald",
  reference: "violet",
}

const TYPE_LABELS_SHORT: Record<MemoryEntryType, string> = {
  user: "user",
  feedback: "feedback",
  project: "project",
  reference: "reference",
}

function formatModifiedRelative(modified?: string): string {
  if (!modified) return ""
  const asNum = Number(modified)
  if (Number.isFinite(asNum) && asNum > 1_000_000_000) {
    return formatRelativeTime(asNum < 10_000_000_000 ? asNum * 1000 : asNum)
  }
  const parsed = Date.parse(modified)
  if (Number.isFinite(parsed)) {
    return formatRelativeTime(parsed)
  }
  return modified
}

export function MemoryView({
  client,
  connected,
  workspaceName,
  activeSessionId,
  onToast,
}: MemoryViewProps) {
  const { t } = useTranslation()

  const [memories, setMemories] = useState<MemoryEntryItem[]>([])
  const [indexLines, setIndexLines] = useState(0)
  const [globalDir, setGlobalDir] = useState("")
  const [projectDir, setProjectDir] = useState("")
  const [loading, setLoading] = useState(false)
  const [importing, setImporting] = useState(false)

  const [scopeFilter, setScopeFilter] = useState<ScopeFilter>("all")
  const [typeFilter, setTypeFilter] = useState<TypeFilter>("all")
  const [searchQuery, setSearchQuery] = useState("")
  const [expandedIds, setExpandedIds] = useState<Record<string, boolean>>({})
  const [confirmDeleteKey, setConfirmDeleteKey] = useState<string | null>(null)
  const [deletingKey, setDeletingKey] = useState<string | null>(null)

  // Create / Edit Dialog state
  const [editorOpen, setEditorOpen] = useState(false)
  const [editingId, setEditingId] = useState<string | undefined>(undefined)
  const [draftName, setDraftName] = useState("")
  const [draftDescription, setDraftDescription] = useState("")
  const [draftType, setDraftType] = useState<MemoryEntryType>("project")
  const [draftScope, setDraftScope] = useState<MemoryScope>("project")
  const [draftBody, setDraftBody] = useState("")
  const [saving, setSaving] = useState(false)

  const fetchMemories = useCallback(async () => {
    setLoading(true)
    try {
      const res = await client.listMemories(scopeFilter, typeFilter)
      setMemories(res.memories)
      setIndexLines(res.indexLines)
      setGlobalDir(res.globalDir)
      setProjectDir(res.projectDir)
    } catch {
      // Gracefully handled for offline/demo mode
    } finally {
      setLoading(false)
    }
  }, [client, scopeFilter, typeFilter])

  useEffect(() => {
    void fetchMemories()
  }, [fetchMemories, connected])

  const filteredMemories = useMemo(() => {
    const q = searchQuery.trim().toLowerCase()
    return memories.filter((item) => {
      if (scopeFilter !== "all" && item.scope !== scopeFilter) return false
      if (typeFilter !== "all" && item.type !== typeFilter) return false
      if (!q) return true
      return (
        item.name.toLowerCase().includes(q) ||
        item.description.toLowerCase().includes(q) ||
        item.body.toLowerCase().includes(q) ||
        item.type.toLowerCase().includes(q) ||
        (item.originSessionId || "").toLowerCase().includes(q) ||
        (item.provenance || "").toLowerCase().includes(q)
      )
    })
  }, [memories, scopeFilter, typeFilter, searchQuery])

  const openCreateModal = () => {
    setEditingId(undefined)
    setDraftName("")
    setDraftDescription("")
    setDraftType(typeFilter === "all" ? "project" : typeFilter)
    setDraftScope(scopeFilter === "global" ? "global" : "project")
    setDraftBody("")
    setEditorOpen(true)
  }

  const openEditModal = (item: MemoryEntryItem) => {
    setEditingId(item.id)
    setDraftName(item.name)
    setDraftDescription(item.description)
    setDraftType(item.type)
    setDraftScope(item.scope)
    setDraftBody(item.body)
    setEditorOpen(true)
  }

  const handleSave = async () => {
    const name = draftName.trim()
    const body = draftBody.trim()
    if (!name || !body) return
    setSaving(true)
    try {
      const res = await client.saveMemory({
        ...(editingId ? { id: editingId } : {}),
        name,
        description: draftDescription.trim(),
        type: draftType,
        scope: draftScope,
        body,
        ...(activeSessionId && !editingId ? { originSessionId: activeSessionId } : {}),
        provenance: editingId ? "desktop-edit" : "desktop-manual",
      })
      if (res.saved) {
        onToast(t("memory.savedToast", { name: res.memory?.name || name }))
        setEditorOpen(false)
        await fetchMemories()
      }
    } catch (err) {
      onToast(err instanceof Error ? err.message : String(err))
    } finally {
      setSaving(false)
    }
  }

  const handleDelete = async (item: MemoryEntryItem) => {
    const key = `${item.scope}:${item.id}`
    setDeletingKey(key)
    try {
      const res = await client.deleteMemory(item.id, item.scope)
      if (res.deleted) {
        onToast(t("memory.deletedToast", { name: item.name }))
        setConfirmDeleteKey(null)
        await fetchMemories()
      }
    } catch (err) {
      onToast(err instanceof Error ? err.message : String(err))
    } finally {
      setDeletingKey(null)
    }
  }

  const handleImportClaude = async () => {
    setImporting(true)
    try {
      const res = await client.importClaudeMemories()
      onToast(
        t("memory.importResultToast", {
          imported: res.importedCount ?? 0,
          skipped: res.skippedCount ?? 0,
        }),
      )
      await fetchMemories()
    } catch (err) {
      onToast(err instanceof Error ? err.message : String(err))
    } finally {
      setImporting(false)
    }
  }

  const toggleExpand = (key: string) => {
    setExpandedIds((prev) => ({ ...prev, [key]: !prev[key] }))
  }

  const indexBadgeVariant =
    indexLines >= 200 ? "rose" : indexLines >= 160 ? "amber" : "default"

  return (
    <div className="min-h-0 flex-1 overflow-y-auto px-6 py-5">
      <div className="mx-auto max-w-5xl space-y-5">
        {/* Header Bar */}
        <div className="flex flex-wrap items-start justify-between gap-4 border-b border-zinc-200/80 pb-4 dark:border-zinc-800/80">
          <div className="min-w-0 flex-1 space-y-1">
            <div className="flex flex-wrap items-center gap-2.5">
              <div className="flex h-8 w-8 shrink-0 items-center justify-center rounded-xl border border-zinc-200/90 bg-zinc-50 text-zinc-700 dark:border-zinc-800 dark:bg-zinc-900 dark:text-zinc-200">
                <Brain className="h-4 w-4" />
              </div>
              <h2 className="text-[16px] font-semibold tracking-tight text-zinc-900 dark:text-zinc-100">
                {t("memory.title")}
              </h2>
              <Badge variant={indexBadgeVariant} className="font-mono text-[11px]">
                {t("memory.indexUsage", { lines: indexLines })}
              </Badge>
            </div>
            <p className="text-[12.5px] leading-relaxed text-zinc-500 dark:text-zinc-400">
              {t("memory.subtitle")}
            </p>
            {(projectDir || globalDir) && (
              <div className="flex flex-wrap items-center gap-x-4 gap-y-1 pt-0.5 font-mono text-[11px] text-zinc-400 dark:text-zinc-500">
                {projectDir && (
                  <span className="inline-flex items-center gap-1 truncate" title={projectDir}>
                    <Folder className="h-3 w-3 shrink-0" />
                    <span className="truncate">{projectDir}</span>
                  </span>
                )}
                {globalDir && (
                  <span className="inline-flex items-center gap-1 truncate" title={globalDir}>
                    <Globe className="h-3 w-3 shrink-0" />
                    <span className="truncate">{globalDir}</span>
                  </span>
                )}
              </div>
            )}
          </div>

          <div className="flex shrink-0 flex-wrap items-center gap-2">
            <Button
              variant="ghost"
              size="icon"
              onClick={() => void fetchMemories()}
              disabled={loading}
              title={t("common.refresh")}
              aria-label={t("common.refresh")}
            >
              <RefreshCw className={cn("h-3.5 w-3.5", loading && "animate-spin")} />
            </Button>
            <Button
              variant="outline"
              size="sm"
              onClick={() => void handleImportClaude()}
              disabled={!connected || importing}
            >
              {importing ? (
                <Loader2 className="h-3.5 w-3.5 animate-spin" />
              ) : (
                <Download className="h-3.5 w-3.5" />
              )}
              <span>{importing ? t("memory.importingClaude") : t("memory.importClaude")}</span>
            </Button>
            <Button variant="primary" size="sm" onClick={openCreateModal} disabled={!connected}>
              <Plus className="h-3.5 w-3.5" />
              <span>{t("memory.newMemory")}</span>
            </Button>
          </div>
        </div>

        {/* Offline Banner */}
        {!connected && (
          <div className="rounded-xl border border-amber-200/80 bg-amber-50/70 px-4 py-2.5 text-[12.5px] text-amber-800 dark:border-amber-900/60 dark:bg-amber-500/10 dark:text-amber-200">
            {t("memory.offlineHint")}
          </div>
        )}

        {/* Filter Bar: Scope Pills + Semantic Type Pills + Search */}
        <div className="space-y-2.5">
          <div className="flex flex-wrap items-center justify-between gap-2.5">
            {/* Scope Filter Pills */}
            <div className="flex flex-wrap items-center gap-1 rounded-xl border border-zinc-200/80 bg-zinc-50/80 p-1 dark:border-zinc-800 dark:bg-zinc-900/70">
              {(
                [
                  ["all", t("memory.scopeAll")],
                  ["global", t("memory.scopeGlobal")],
                  ["project", `${t("memory.scopeProject")} (${workspaceName})`],
                ] as const
              ).map(([val, label]) => {
                const active = scopeFilter === val
                return (
                  <button
                    key={val}
                    type="button"
                    onClick={() => setScopeFilter(val)}
                    className={cn(
                      "rounded-lg px-2.5 py-1 text-[12px] font-medium transition-colors cursor-pointer",
                      active
                        ? "bg-white text-zinc-900 shadow-2xs dark:bg-zinc-800 dark:text-zinc-100"
                        : "text-zinc-500 hover:text-zinc-800 dark:text-zinc-400 dark:hover:text-zinc-200",
                    )}
                  >
                    {label}
                  </button>
                )
              })}
            </div>

            {/* Live Search Input */}
            <div className="relative flex min-w-[220px] flex-1 max-w-sm items-center">
              <Search className="pointer-events-none absolute left-2.5 h-3.5 w-3.5 text-zinc-400" />
              <Input
                value={searchQuery}
                onChange={(e) => setSearchQuery(e.target.value)}
                placeholder={t("memory.searchPlaceholder")}
                className="pl-8 pr-7 text-[12.5px]"
              />
              {searchQuery && (
                <button
                  type="button"
                  onClick={() => setSearchQuery("")}
                  aria-label={t("common.clearSearch")}
                  className="absolute right-2 rounded p-0.5 text-zinc-400 hover:text-zinc-700 dark:hover:text-zinc-200 cursor-pointer"
                >
                  <X className="h-3 w-3" />
                </button>
              )}
            </div>
          </div>

          {/* 4 Semantic Category Pills + Count */}
          <div className="flex flex-wrap items-center justify-between gap-2">
            <div className="flex flex-wrap items-center gap-1.5">
              {(
                [
                  ["all", t("memory.typeAll")],
                  ["user", t("memory.typeUser")],
                  ["feedback", t("memory.typeFeedback")],
                  ["project", t("memory.typeProject")],
                  ["reference", t("memory.typeReference")],
                ] as const
              ).map(([val, label]) => {
                const active = typeFilter === val
                return (
                  <button
                    key={val}
                    type="button"
                    onClick={() => setTypeFilter(val)}
                    className={cn(
                      "inline-flex items-center gap-1.5 rounded-full border px-2.5 py-1 text-[11.5px] font-medium transition-colors cursor-pointer",
                      active
                        ? "border-blue-500/40 bg-blue-50 text-blue-700 dark:border-blue-500/40 dark:bg-blue-500/15 dark:text-blue-300"
                        : "border-zinc-200/85 bg-white text-zinc-600 hover:border-zinc-300 hover:text-zinc-900 dark:border-zinc-800 dark:bg-zinc-900/60 dark:text-zinc-400 dark:hover:border-zinc-700 dark:hover:text-zinc-200",
                    )}
                  >
                    {val !== "all" && (
                      <span
                        className={cn(
                          "h-1.5 w-1.5 rounded-full",
                          val === "user"
                            ? "bg-blue-500"
                            : val === "feedback"
                              ? "bg-amber-500"
                              : val === "project"
                                ? "bg-emerald-500"
                                : "bg-violet-500",
                        )}
                      />
                    )}
                    <span>{label}</span>
                  </button>
                )
              })}
            </div>

            <span className="font-mono text-[11.5px] text-zinc-400">
              {t("memory.countSummary", { count: filteredMemories.length })}
            </span>
          </div>
        </div>

        {/* Memory Card List */}
        {loading && memories.length === 0 ? (
          <div className="flex items-center justify-center gap-2 py-16 text-[13px] text-zinc-400">
            <Loader2 className="h-4 w-4 animate-spin" />
            <span>{t("common.loading")}</span>
          </div>
        ) : filteredMemories.length === 0 ? (
          <div className="flex flex-col items-center justify-center rounded-2xl border border-dashed border-zinc-200/90 bg-zinc-50/50 px-6 py-14 text-center dark:border-zinc-800 dark:bg-zinc-900/30">
            <div className="mb-3 flex h-10 w-10 items-center justify-center rounded-2xl border border-zinc-200/80 bg-white text-zinc-400 dark:border-zinc-800 dark:bg-zinc-900">
              <Brain className="h-5 w-5" />
            </div>
            <p className="text-[14px] font-medium text-zinc-800 dark:text-zinc-200">
              {memories.length === 0 ? t("memory.emptyTitle") : t("memory.emptyFiltered")}
            </p>
            <p className="mt-1 max-w-md text-[12.5px] text-zinc-500 dark:text-zinc-400">
              {t("memory.emptyDesc")}
            </p>
            {connected && memories.length === 0 && (
              <div className="mt-4 flex flex-wrap items-center justify-center gap-2">
                <Button variant="primary" size="sm" onClick={openCreateModal}>
                  <Plus className="h-3.5 w-3.5" />
                  <span>{t("memory.newMemory")}</span>
                </Button>
                <Button
                  variant="outline"
                  size="sm"
                  onClick={() => void handleImportClaude()}
                  disabled={importing}
                >
                  <Download className="h-3.5 w-3.5" />
                  <span>{t("memory.importClaude")}</span>
                </Button>
              </div>
            )}
          </div>
        ) : (
          <div className="space-y-2.5">
            {filteredMemories.map((item) => {
              const cardKey = `${item.scope}:${item.id}`
              const expanded = Boolean(expandedIds[cardKey])
              const isConfirmingDelete = confirmDeleteKey === cardKey
              const isDeleting = deletingKey === cardKey
              const relTime = formatModifiedRelative(item.modified)
              const bodyTrimmed = (item.body || "").trim()

              return (
                <div
                  key={cardKey}
                  className="rounded-xl border border-zinc-200/85 bg-white p-4 transition-colors hover:border-zinc-300/90 dark:border-zinc-800/90 dark:bg-[#141418] dark:hover:border-zinc-700/90"
                >
                  {/* Card Top Row */}
                  <div className="flex flex-wrap items-start justify-between gap-2">
                    <div className="min-w-0 flex-1 space-y-1">
                      <div className="flex flex-wrap items-center gap-2">
                        <h3 className="text-[14px] font-semibold tracking-tight text-zinc-900 dark:text-zinc-100">
                          {item.name}
                        </h3>
                        <Badge variant={TYPE_BADGE_VARIANT[item.type] || "default"}>
                          {TYPE_LABELS_SHORT[item.type] || item.type}
                        </Badge>
                        <Badge variant={item.scope === "global" ? "sky" : "outline"}>
                          {item.scope === "global" ? (
                            <Globe className="h-2.5 w-2.5" />
                          ) : (
                            <Folder className="h-2.5 w-2.5" />
                          )}
                          <span>
                            {item.scope === "global"
                              ? t("memory.scopeGlobal")
                              : t("memory.scopeProject")}
                          </span>
                        </Badge>
                        {item.originSessionId && (
                          <span
                            title={`${t("memory.originSession")}: ${item.originSessionId}`}
                            className="inline-flex items-center gap-1 rounded-md bg-zinc-100 px-1.5 py-0.5 font-mono text-[10.5px] text-zinc-500 dark:bg-zinc-800/90 dark:text-zinc-400"
                          >
                            <Hash className="h-2.5 w-2.5 opacity-70" />
                            <span>{item.originSessionId.slice(0, 12)}</span>
                          </span>
                        )}
                      </div>

                      {item.description && (
                        <p className="text-[12.5px] leading-relaxed text-zinc-600 dark:text-zinc-300">
                          {item.description}
                        </p>
                      )}
                    </div>

                    {/* Right Meta & Actions */}
                    <div className="flex shrink-0 items-center gap-1.5">
                      {relTime && (
                        <span
                          title={item.modified}
                          className="mr-1 inline-flex items-center gap-1 text-[11px] text-zinc-400 dark:text-zinc-500"
                        >
                          <Clock className="h-3 w-3" />
                          <span>{relTime}</span>
                        </span>
                      )}
                      <Button
                        variant="ghost"
                        size="sm"
                        onClick={() => openEditModal(item)}
                        disabled={!connected}
                      >
                        <Edit3 className="h-3.5 w-3.5" />
                        <span>{t("memory.edit")}</span>
                      </Button>
                      {isConfirmingDelete ? (
                        <div className="flex items-center gap-1">
                          <Button
                            variant="destructive"
                            size="sm"
                            disabled={isDeleting}
                            onClick={() => void handleDelete(item)}
                            className="bg-rose-50 dark:bg-rose-500/15"
                          >
                            {isDeleting ? (
                              <Loader2 className="h-3.5 w-3.5 animate-spin" />
                            ) : (
                              <Trash2 className="h-3.5 w-3.5" />
                            )}
                            <span>{t("memory.confirmDelete")}</span>
                          </Button>
                          <Button
                            variant="ghost"
                            size="icon-sm"
                            onClick={() => setConfirmDeleteKey(null)}
                            aria-label={t("common.cancel")}
                          >
                            <X className="h-3.5 w-3.5" />
                          </Button>
                        </div>
                      ) : (
                        <Button
                          variant="ghost"
                          size="icon-sm"
                          disabled={!connected}
                          onClick={() => setConfirmDeleteKey(cardKey)}
                          title={t("common.delete")}
                          aria-label={t("common.delete")}
                          className="text-zinc-400 hover:text-rose-600 dark:hover:text-rose-400"
                        >
                          <Trash2 className="h-3.5 w-3.5" />
                        </Button>
                      )}
                    </div>
                  </div>

                  {/* Expandable Body Preview */}
                  {bodyTrimmed && (
                    <div className="mt-2.5 border-t border-zinc-100 pt-2.5 dark:border-zinc-800/80">
                      <div
                        className={cn(
                          "rounded-lg bg-zinc-50/85 px-3 py-2 text-[12.5px] leading-relaxed text-zinc-700 whitespace-pre-wrap dark:bg-zinc-900/70 dark:text-zinc-300",
                          !expanded && "line-clamp-2",
                        )}
                      >
                        {bodyTrimmed}
                      </div>
                      <div className="mt-1.5 flex flex-wrap items-center justify-between gap-2">
                        <button
                          type="button"
                          onClick={() => toggleExpand(cardKey)}
                          className="inline-flex items-center gap-1 text-[11.5px] font-medium text-blue-600 hover:text-blue-700 dark:text-blue-400 dark:hover:text-blue-300 cursor-pointer"
                        >
                          {expanded ? (
                            <>
                              <ChevronUp className="h-3.5 w-3.5" />
                              <span>{t("memory.collapseBody")}</span>
                            </>
                          ) : (
                            <>
                              <ChevronDown className="h-3.5 w-3.5" />
                              <span>{t("memory.expandBody")}</span>
                            </>
                          )}
                        </button>
                        {expanded && (item.path || item.provenance) && (
                          <div className="flex flex-wrap items-center gap-3 font-mono text-[10.5px] text-zinc-400 dark:text-zinc-500">
                            {item.provenance && <span>provenance: {item.provenance}</span>}
                            {item.path && (
                              <span className="inline-flex items-center gap-1 truncate max-w-[360px]" title={item.path}>
                                <FileText className="h-3 w-3 shrink-0" />
                                <span className="truncate">{item.path}</span>
                              </span>
                            )}
                          </div>
                        )}
                      </div>
                    </div>
                  )}
                </div>
              )
            })}
          </div>
        )}
      </div>

      {/* Create / Edit Memory Modal */}
      <Dialog open={editorOpen} onOpenChange={setEditorOpen}>
        <DialogContent className="max-w-xl">
          <DialogHeader>
            <DialogTitle>
              {editingId ? t("memory.modalEditTitle") : t("memory.modalCreateTitle")}
            </DialogTitle>
            <DialogDescription>{t("memory.modalDesc")}</DialogDescription>
          </DialogHeader>

          <div className="mt-3 space-y-3.5">
            <div className="space-y-1.5">
              <label className="text-[12px] font-medium text-zinc-700 dark:text-zinc-300">
                {t("memory.fieldName")}
              </label>
              <Input
                value={draftName}
                onChange={(e) => setDraftName(e.target.value)}
                placeholder={t("memory.fieldNamePlaceholder")}
                autoFocus
              />
            </div>

            <div className="space-y-1.5">
              <label className="text-[12px] font-medium text-zinc-700 dark:text-zinc-300">
                {t("memory.fieldDesc")}
              </label>
              <Input
                value={draftDescription}
                onChange={(e) => setDraftDescription(e.target.value)}
                placeholder={t("memory.fieldDescPlaceholder")}
              />
            </div>

            <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
              <div className="space-y-1.5">
                <label className="text-[12px] font-medium text-zinc-700 dark:text-zinc-300">
                  {t("memory.fieldType")}
                </label>
                <div className="flex flex-wrap gap-1.5">
                  {MEMORY_TYPES.map((mt) => (
                    <button
                      key={mt}
                      type="button"
                      onClick={() => setDraftType(mt)}
                      className={cn(
                        "rounded-lg border px-2.5 py-1 text-[11.5px] font-medium transition-colors cursor-pointer",
                        draftType === mt
                          ? "border-blue-500 bg-blue-50 text-blue-700 dark:border-blue-500 dark:bg-blue-500/15 dark:text-blue-300"
                          : "border-zinc-200 bg-white text-zinc-600 hover:border-zinc-300 dark:border-zinc-700 dark:bg-zinc-900 dark:text-zinc-400",
                      )}
                    >
                      {mt}
                    </button>
                  ))}
                </div>
              </div>

              <div className="space-y-1.5">
                <label className="text-[12px] font-medium text-zinc-700 dark:text-zinc-300">
                  {t("memory.fieldScope")}
                </label>
                <div className="flex gap-1.5">
                  {(["project", "global"] as const).map((sc) => (
                    <button
                      key={sc}
                      type="button"
                      disabled={Boolean(editingId)}
                      onClick={() => setDraftScope(sc)}
                      className={cn(
                        "inline-flex flex-1 items-center justify-center gap-1.5 rounded-lg border px-2.5 py-1 text-[11.5px] font-medium transition-colors cursor-pointer disabled:opacity-60",
                        draftScope === sc
                          ? "border-blue-500 bg-blue-50 text-blue-700 dark:border-blue-500 dark:bg-blue-500/15 dark:text-blue-300"
                          : "border-zinc-200 bg-white text-zinc-600 hover:border-zinc-300 dark:border-zinc-700 dark:bg-zinc-900 dark:text-zinc-400",
                      )}
                    >
                      {sc === "global" ? (
                        <Globe className="h-3 w-3" />
                      ) : (
                        <Folder className="h-3 w-3" />
                      )}
                      <span>
                        {sc === "global" ? t("memory.scopeGlobal") : t("memory.scopeProject")}
                      </span>
                    </button>
                  ))}
                </div>
              </div>
            </div>

            <div className="space-y-1.5">
              <label className="text-[12px] font-medium text-zinc-700 dark:text-zinc-300">
                {t("memory.fieldBody")}
              </label>
              <textarea
                rows={7}
                value={draftBody}
                onChange={(e) => setDraftBody(e.target.value)}
                placeholder={t("memory.fieldBodyPlaceholder")}
                className="w-full resize-y rounded-lg border border-zinc-200 bg-white px-3 py-2 text-[13px] leading-relaxed text-zinc-900 placeholder:text-zinc-400 focus:border-blue-400 focus:outline-none focus:ring-2 focus:ring-blue-500/15 dark:border-white/[0.09] dark:bg-[#111114] dark:text-zinc-100 dark:placeholder:text-zinc-500 dark:focus:border-blue-500/70"
              />
            </div>
          </div>

          <DialogFooter>
            <Button variant="ghost" size="sm" onClick={() => setEditorOpen(false)}>
              {t("common.cancel")}
            </Button>
            <Button
              variant="primary"
              size="sm"
              disabled={saving || !draftName.trim() || !draftBody.trim()}
              onClick={() => void handleSave()}
            >
              {saving && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
              <span>{saving ? t("memory.saving") : t("common.save")}</span>
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </div>
  )
}

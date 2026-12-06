import { Brain, Download, Folder, Globe, Loader2, Plus, RefreshCw, Search, X } from "lucide-react"
import { useCallback, useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { MemoryEditorModal } from "@/components/memory/MemoryEditorModal"
import { MemoryEntryCard } from "@/components/memory/MemoryEntryCard"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { cn } from "@/lib/utils"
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

  const indexBadgeVariant = indexLines >= 200 ? "rose" : indexLines >= 160 ? "amber" : "default"

  return (
    <div className="min-h-0 flex-1 overflow-y-auto bg-[var(--ai4j-surface-0)] px-6 py-5">
      <div className="mx-auto max-w-5xl space-y-5">
        {/* Header Bar */}
        <div className="flex flex-wrap items-start justify-between gap-4 border-b border-[var(--ai4j-border-default)] pb-4">
          <div className="min-w-0 flex-1 space-y-1">
            <div className="flex flex-wrap items-center gap-2.5">
              <div className="flex h-8 w-8 shrink-0 items-center justify-center rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-primary)]">
                <Brain className="h-4 w-4" />
              </div>
              <h2 className="text-[16px] font-semibold tracking-tight text-[var(--ai4j-text-primary)]">
                {t("memory.title")}
              </h2>
              <Badge variant={indexBadgeVariant} className="font-mono text-[11px]">
                {t("memory.indexUsage", { lines: indexLines })}
              </Badge>
            </div>
            <p className="text-[12.5px] leading-relaxed text-[var(--ai4j-text-muted)]">
              {t("memory.subtitle")}
            </p>
            {(projectDir || globalDir) && (
              <div className="flex flex-wrap items-center gap-x-4 gap-y-1 pt-0.5 font-mono text-[11px] text-[var(--ai4j-text-dim)]">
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
              {importing ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Download className="h-3.5 w-3.5" />}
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
          <div className="rounded-xl border border-amber-500/30 bg-amber-500/10 px-4 py-2.5 text-[12.5px] text-amber-800 dark:text-amber-200">
            {t("memory.offlineHint")}
          </div>
        )}

        {/* Filter Bar */}
        <div className="space-y-2.5">
          <div className="flex flex-wrap items-center justify-between gap-2.5">
            <div className="flex flex-wrap items-center gap-1 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-1">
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
                        ? "bg-[var(--ai4j-surface-elevated)] text-[var(--ai4j-text-primary)] shadow-2xs"
                        : "text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)]",
                    )}
                  >
                    {label}
                  </button>
                )
              })}
            </div>

            <div className="relative flex min-w-[220px] max-w-sm flex-1 items-center">
              <Search className="pointer-events-none absolute left-2.5 h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" />
              <Input
                value={searchQuery}
                onChange={(e) => setSearchQuery(e.target.value)}
                placeholder={t("memory.searchPlaceholder")}
                className="pr-7 pl-8 text-[12.5px]"
              />
              {searchQuery && (
                <button
                  type="button"
                  onClick={() => setSearchQuery("")}
                  aria-label={t("common.clearSearch")}
                  className="absolute right-2 rounded p-0.5 text-[var(--ai4j-text-dim)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                >
                  <X className="h-3 w-3" />
                </button>
              )}
            </div>
          </div>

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
                        ? "border-[var(--ai4j-accent)]/50 bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]"
                        : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] text-[var(--ai4j-text-secondary)] hover:border-[var(--ai4j-border-strong)] hover:text-[var(--ai4j-text-primary)]",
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

            <span className="font-mono text-[11.5px] text-[var(--ai4j-text-dim)]">
              {t("memory.countSummary", { count: filteredMemories.length })}
            </span>
          </div>
        </div>

        {/* Memory Card List */}
        {loading && memories.length === 0 ? (
          <div className="flex items-center justify-center gap-2 py-16 text-[13px] text-[var(--ai4j-text-dim)]">
            <Loader2 className="h-4 w-4 animate-spin" />
            <span>{t("common.loading")}</span>
          </div>
        ) : filteredMemories.length === 0 ? (
          <div className="flex flex-col items-center justify-center rounded-2xl border border-dashed border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-6 py-14 text-center">
            <div className="mb-3 flex h-10 w-10 items-center justify-center rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] text-[var(--ai4j-text-dim)]">
              <Brain className="h-5 w-5" />
            </div>
            <p className="text-[14px] font-medium text-[var(--ai4j-text-primary)]">
              {memories.length === 0 ? t("memory.emptyTitle") : t("memory.emptyFiltered")}
            </p>
            <p className="mt-1 max-w-md text-[12.5px] text-[var(--ai4j-text-muted)]">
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
              return (
                <MemoryEntryCard
                  key={cardKey}
                  item={item}
                  connected={connected}
                  expanded={Boolean(expandedIds[cardKey])}
                  isConfirmingDelete={confirmDeleteKey === cardKey}
                  isDeleting={deletingKey === cardKey}
                  onToggleExpand={() => toggleExpand(cardKey)}
                  onEdit={() => openEditModal(item)}
                  onRequestDelete={() => setConfirmDeleteKey(cardKey)}
                  onCancelDelete={() => setConfirmDeleteKey(null)}
                  onConfirmDelete={() => void handleDelete(item)}
                />
              )
            })}
          </div>
        )}
      </div>

      <MemoryEditorModal
        open={editorOpen}
        editingId={editingId}
        draftName={draftName}
        draftDescription={draftDescription}
        draftType={draftType}
        draftScope={draftScope}
        draftBody={draftBody}
        saving={saving}
        onOpenChange={setEditorOpen}
        onChangeName={setDraftName}
        onChangeDescription={setDraftDescription}
        onChangeType={setDraftType}
        onChangeScope={setDraftScope}
        onChangeBody={setDraftBody}
        onSave={handleSave}
      />
    </div>
  )
}

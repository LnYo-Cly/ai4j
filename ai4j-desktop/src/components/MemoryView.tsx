import { Brain, Download, Folder, Globe, Loader2, Plus, RefreshCw, ShieldAlert } from "lucide-react"
import { useCallback, useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { updateMemoryPolicy } from "@/api/computePoolClient"
import { MemoryEditorModal } from "@/components/memory/MemoryEditorModal"
import { MemoryEntryCard } from "@/components/memory/MemoryEntryCard"
import { EmptyStateCard, ListRow, PillTabBar, SearchBox } from "@/components/modals/modalFormPrimitives"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Switch } from "@/components/ui/switch"
import { cn } from "@/lib/utils"
import type { MemoryEntryItem, MemoryEntryType, MemoryScope } from "@/types"

export interface MemoryViewProps {
  client: DesktopDaemonClient; connected: boolean; workspaceName: string
  activeSessionId: string | null; initialForbidGlobalMemory?: boolean; onToast: (msg: string) => void
}
type ScopeFilter = "all" | MemoryScope
type TypeFilter = "all" | MemoryEntryType
const EMPTY_DRAFT = { open: false, editingId: undefined as string | undefined, name: "", description: "", type: "project" as MemoryEntryType, scope: "project" as MemoryScope, body: "" }
const TYPE_DOT: Record<MemoryEntryType, string> = { user: "bg-blue-500", feedback: "bg-amber-500", project: "bg-emerald-500", reference: "bg-violet-500" }
const TYPE_FILTERS: ReadonlyArray<[TypeFilter, string]> = [["all", "memory.typeAll"], ["user", "memory.typeUser"], ["feedback", "memory.typeFeedback"], ["project", "memory.typeProject"], ["reference", "memory.typeReference"]]

export function MemoryView({ client, connected, workspaceName, activeSessionId, initialForbidGlobalMemory = false, onToast }: MemoryViewProps) {
  const { t } = useTranslation()
  const [data, setData] = useState({ memories: [] as MemoryEntryItem[], indexLines: 0, globalDir: "", projectDir: "" })
  const [forbidGlobalMemory, setForbidGlobalMemory] = useState(initialForbidGlobalMemory)
  const [busy, setBusy] = useState<string | null>(null)
  const [scopeFilter, setScopeFilter] = useState<ScopeFilter>("all")
  const [typeFilter, setTypeFilter] = useState<TypeFilter>("all")
  const [searchQuery, setSearchQuery] = useState("")
  const [expandedIds, setExpandedIds] = useState<Record<string, boolean>>({})
  const [confirmDeleteKey, setConfirmDeleteKey] = useState<string | null>(null)
  const [draft, setDraft] = useState(EMPTY_DRAFT)
  const patchDraft = (p: Partial<typeof EMPTY_DRAFT>) => setDraft((prev) => ({ ...prev, ...p }))

  const fetchMemories = useCallback(async () => {
    setBusy("loading")
    try {
      const res = await client.listMemories(scopeFilter, typeFilter)
      setData({ memories: res.memories, indexLines: res.indexLines, globalDir: res.globalDir, projectDir: res.projectDir })
      if (typeof res.forbidGlobalMemory === "boolean") setForbidGlobalMemory(res.forbidGlobalMemory)
    } catch { /* Offline/demo fallback */ } finally { setBusy((cur) => (cur === "loading" ? null : cur)) }
  }, [client, scopeFilter, typeFilter])

  useEffect(() => { void fetchMemories() }, [fetchMemories, connected])

  const filteredMemories = useMemo(() => {
    const q = searchQuery.trim().toLowerCase()
    return data.memories.filter((m) =>
      (scopeFilter === "all" || m.scope === scopeFilter) && (typeFilter === "all" || m.type === typeFilter) &&
      (!q || [m.name, m.description, m.body, m.type, m.originSessionId, m.provenance].filter(Boolean).join(" ").toLowerCase().includes(q)),
    )
  }, [data.memories, scopeFilter, typeFilter, searchQuery])

  const runAction = async (key: string, fn: () => Promise<void>) => {
    setBusy(key)
    try { await fn() } catch (err) { onToast(err instanceof Error ? err.message : String(err)) } finally { setBusy(null) }
  }
  const handleSave = async () => {
    const name = draft.name.trim()
    const body = draft.body.trim()
    if (!name || !body) return
    if (forbidGlobalMemory && draft.scope === "global") return onToast(t("memoryPolicy.globalWriteBlockedHint"))
    await runAction("saving", async () => {
      const res = await client.saveMemory({
        ...(draft.editingId ? { id: draft.editingId } : {}),
        name, description: draft.description.trim(), type: draft.type, scope: draft.scope, body,
        ...(activeSessionId && !draft.editingId ? { originSessionId: activeSessionId } : {}),
        provenance: draft.editingId ? "desktop-edit" : "desktop-manual",
      })
      if (!res.saved) return
      onToast(t("memory.savedToast", { name: res.memory?.name || name }))
      patchDraft({ open: false })
      await fetchMemories()
    })
  }

  return (
    <div data-testid="memory-view" className="min-h-0 flex-1 overflow-y-auto bg-[var(--ai4j-surface-0)] px-6 py-5">
      <div className="mx-auto max-w-4xl space-y-4">
        <div className="flex flex-wrap items-start justify-between gap-3 border-b border-[var(--ai4j-border-default)] pb-4">
          <div className="min-w-0 flex-1 space-y-1">
            <div className="flex flex-wrap items-center gap-2">
              <Brain className="h-4 w-4 text-[var(--ai4j-accent)]" />
              <h2 className="text-[15.5px] font-semibold tracking-tight text-[var(--ai4j-text-primary)]">{t("memory.title")}</h2>
              <Badge variant={data.indexLines >= 200 ? "rose" : data.indexLines >= 160 ? "amber" : "default"} className="font-mono text-[11px]">{t("memory.indexUsage", { lines: data.indexLines })}</Badge>
              {forbidGlobalMemory && <Badge variant="amber" data-testid="memory-forbid-global-badge">{t("memoryPolicy.forbidGlobalBadge")}</Badge>}
            </div>
            <p className="text-[12px] text-[var(--ai4j-text-muted)]">{t("memory.subtitle")}</p>
            {(data.projectDir || data.globalDir) && (
              <div className="flex flex-wrap items-center gap-x-4 gap-y-1 font-mono text-[11px] text-[var(--ai4j-text-dim)]">
                {data.projectDir && <span className="inline-flex items-center gap-1 truncate" title={data.projectDir}><Folder className="h-3 w-3 shrink-0" /><span className="truncate">{data.projectDir}</span></span>}
                {data.globalDir && <span className="inline-flex items-center gap-1 truncate" title={data.globalDir}><Globe className="h-3 w-3 shrink-0" /><span className="truncate">{data.globalDir}</span></span>}
              </div>
            )}
          </div>
          <div className="flex shrink-0 flex-wrap items-center gap-2">
            <Button variant="ghost" size="icon" onClick={() => void fetchMemories()} disabled={busy === "loading"} title={t("common.refresh")} aria-label={t("common.refresh")}><RefreshCw className={cn("h-3.5 w-3.5", busy === "loading" && "animate-spin")} /></Button>
            <Button variant="outline" size="sm" disabled={!connected || busy === "importing"} onClick={() => void runAction("importing", async () => {
              const res = await client.importClaudeMemories()
              onToast(t("memory.importResultToast", { imported: res.importedCount ?? 0, skipped: res.skippedCount ?? 0 }))
              await fetchMemories()
            })}>{busy === "importing" ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Download className="h-3.5 w-3.5" />}<span>{t(busy === "importing" ? "memory.importingClaude" : "memory.importClaude")}</span></Button>
            <Button variant="primary" size="sm" disabled={!connected} onClick={() => setDraft({ ...EMPTY_DRAFT, open: true, type: typeFilter === "all" ? "project" : typeFilter, scope: !forbidGlobalMemory && scopeFilter === "global" ? "global" : "project" })}><Plus className="h-3.5 w-3.5" /><span>{t("memory.newMemory")}</span></Button>
          </div>
        </div>
        <div data-testid="memory-forbid-global-card">
          <ListRow className="rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)]"
            title={<><ShieldAlert className="h-3.5 w-3.5 text-amber-500" /><span className="text-[13px] font-medium text-[var(--ai4j-text-primary)]">{t("memoryPolicy.forbidGlobalTitle")}</span></>}
            sub={<p className="mt-0.5 text-[11.5px] leading-relaxed text-[var(--ai4j-text-muted)]">{t("memoryPolicy.forbidGlobalDesc")}</p>}
            right={<Switch data-testid="memory-forbid-global-toggle" aria-label={t("memoryPolicy.forbidGlobalTitle")} checked={forbidGlobalMemory} disabled={!connected || busy === "policy"} onCheckedChange={(next) => void runAction("policy", async () => {
              const res = await updateMemoryPolicy(client, { forbidGlobalMemory: next })
              setForbidGlobalMemory(Boolean(res.forbidGlobalMemory))
              onToast(t(res.forbidGlobalMemory ? "memoryPolicy.forbidGlobalToastOn" : "memoryPolicy.forbidGlobalToastOff"))
            })} />} />
        </div>
        {!connected && <div className="rounded-xl border border-amber-500/30 bg-amber-500/10 px-4 py-2.5 text-[12px] text-amber-800 dark:text-amber-200">{t("memory.offlineHint")}</div>}
        <div className="space-y-2">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <PillTabBar value={scopeFilter} onChange={setScopeFilter} className="border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)]" items={[
              { id: "all", label: t("memory.scopeAll") }, { id: "global", label: t("memory.scopeGlobal") }, { id: "project", label: `${t("memory.scopeProject")} (${workspaceName})` },
            ]} />
            <SearchBox value={searchQuery} onChange={setSearchQuery} placeholder={t("memory.searchPlaceholder")} clearAriaLabel={t("common.clearSearch")} className="min-w-[200px] max-w-sm flex-1" inputClassName="h-8.5 rounded-lg text-[12px]" />
          </div>
          <div className="flex flex-wrap items-center justify-between gap-2">
            <div className="flex flex-wrap items-center gap-1.5">
              {TYPE_FILTERS.map(([val, key]) => (
                <button key={val} type="button" onClick={() => setTypeFilter(val)} className={cn("inline-flex items-center gap-1.5 rounded-full border px-2.5 py-1 text-[11.5px] font-medium transition-colors cursor-pointer", typeFilter === val ? "border-[var(--ai4j-accent)]/50 bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]" : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] text-[var(--ai4j-text-secondary)] hover:border-[var(--ai4j-border-strong)]")}>
                  {val !== "all" && <span className={cn("h-1.5 w-1.5 rounded-full", TYPE_DOT[val])} />}<span>{t(key)}</span>
                </button>
              ))}
            </div>
            <span className="font-mono text-[11.5px] text-[var(--ai4j-text-dim)]">{t("memory.countSummary", { count: filteredMemories.length })}</span>
          </div>
        </div>
        {busy === "loading" && data.memories.length === 0 ? (
          <div className="flex items-center justify-center gap-2 py-14 text-[12.5px] text-[var(--ai4j-text-dim)]"><Loader2 className="h-4 w-4 animate-spin" /><span>{t("common.loading")}</span></div>
        ) : filteredMemories.length === 0 ? (
          <EmptyStateCard icon={<Brain className="h-5 w-5 text-[var(--ai4j-text-dim)]" />} title={t(data.memories.length === 0 ? "memory.emptyTitle" : "memory.emptyFiltered")} description={t("memory.emptyDesc")} className="bg-[var(--ai4j-surface-1)]" />
        ) : (
          <div className="space-y-2.5">
            {filteredMemories.map((item) => {
              const key = `${item.scope}:${item.id}`
              return <MemoryEntryCard key={key} item={item} connected={connected} expanded={Boolean(expandedIds[key])} isConfirmingDelete={confirmDeleteKey === key} isDeleting={busy === `del:${key}`}
                onToggleExpand={() => setExpandedIds((p) => ({ ...p, [key]: !p[key] }))}
                onEdit={() => setDraft({ open: true, editingId: item.id, name: item.name, description: item.description, type: item.type, scope: item.scope, body: item.body })}
                onRequestDelete={() => setConfirmDeleteKey(key)} onCancelDelete={() => setConfirmDeleteKey(null)}
                onConfirmDelete={() => void runAction(`del:${key}`, async () => {
                  if (!(await client.deleteMemory(item.id, item.scope)).deleted) return
                  onToast(t("memory.deletedToast", { name: item.name }))
                  setConfirmDeleteKey(null)
                  await fetchMemories()
                })} />
            })}
          </div>
        )}
      </div>
      <MemoryEditorModal open={draft.open} editingId={draft.editingId} draftName={draft.name} draftDescription={draft.description} draftType={draft.type} draftScope={draft.scope} draftBody={draft.body} saving={busy === "saving"}
        onOpenChange={(open) => patchDraft({ open })} onChangeName={(name) => patchDraft({ name })} onChangeDescription={(description) => patchDraft({ description })}
        onChangeType={(type) => patchDraft({ type })} onChangeScope={(scope) => patchDraft({ scope })} onChangeBody={(body) => patchDraft({ body })} onSave={handleSave} />
    </div>
  )
}

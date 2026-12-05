import {
  AlertTriangle,
  BookOpen,
  Edit3,
  FolderSync,
  Link2,
  Loader2,
  Save,
  ShieldCheck,
  Sparkles,
  Square,
} from "lucide-react"
import { useCallback, useEffect, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import type { KnowledgeApiClient } from "@/api/knowledgeClient"
import type { KnowledgeV3ApiClient } from "@/api/knowledgeV3Client"
import { KnowledgeWikiCompileBar } from "@/components/knowledge/KnowledgeWikiCompileBar"
import {
  KnowledgeWikiMarkdown,
  type WikiSourceJumpTarget,
} from "@/components/knowledge/KnowledgeWikiMarkdown"
import { KnowledgeWikiMirrorModal } from "@/components/knowledge/KnowledgeWikiMirrorModal"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { useImeGuard } from "@/hooks/useImeGuard"
import { canMutateDataset } from "@/lib/knowledgeUtils"
import { cn } from "@/lib/utils"
import type { DatasetView } from "@/types/knowledge"
import type {
  WikiCompileEstimate,
  WikiCompileProgressEvent,
  WikiIndexResponse,
  WikiPageDetail,
} from "@/types/knowledgeV3"

export interface KnowledgeWikiTabProps {
  dataset: DatasetView
  kbClient: KnowledgeApiClient
  kbV3Client: KnowledgeV3ApiClient
  isLocalTarget: boolean
  initialIndex?: WikiIndexResponse | null
  initialSelectedSlug?: string | null
  initialPageDetail?: WikiPageDetail | null
  initialEstimate?: WikiCompileEstimate | null
  onJumpToSourceDoc?: (target: WikiSourceJumpTarget) => void
  onRefreshDatasets: () => Promise<void>
  onToast: (msg: string) => void
}

export function KnowledgeWikiTab({
  dataset,
  kbClient,
  kbV3Client,
  isLocalTarget,
  initialIndex = null,
  initialSelectedSlug = null,
  initialPageDetail = null,
  initialEstimate = null,
  onJumpToSourceDoc,
  onRefreshDatasets,
  onToast,
}: KnowledgeWikiTabProps) {
  const { t, i18n } = useTranslation()
  const ime = useImeGuard()
  const writable = canMutateDataset(dataset)

  const [indexData, setIndexData] = useState<WikiIndexResponse | null>(initialIndex)
  const [selectedSlug, setSelectedSlug] = useState<string | null>(initialSelectedSlug)
  const [pageDetail, setPageDetail] = useState<WikiPageDetail | null>(initialPageDetail)
  const [loadingIndex, setLoadingIndex] = useState(!initialIndex)
  const [loadingPage, setLoadingPage] = useState(false)
  const [errorMsg, setErrorMsg] = useState<string | null>(null)

  // Inline page editor state
  const [editing, setEditing] = useState(false)
  const [draftTitle, setDraftTitle] = useState("")
  const [draftSummary, setDraftSummary] = useState("")
  const [draftBody, setDraftBody] = useState("")
  const [savingPage, setSavingPage] = useState(false)

  // Compile estimate + SSE stream state
  const [incremental, setIncremental] = useState(true)
  const [estimate, setEstimate] = useState<WikiCompileEstimate | null>(initialEstimate)
  const [estimating, setEstimating] = useState(false)
  const [compiling, setCompiling] = useState(false)
  const [cancelling, setCancelling] = useState(false)
  const [progress, setProgress] = useState<WikiCompileProgressEvent | null>(null)
  const compileAbortRef = useRef<AbortController | null>(null)
  const activeRunIdRef = useRef<string | null>(null)

  // Obsidian Mirror Modal
  const [mirrorOpen, setMirrorOpen] = useState(false)

  const loadIndex = useCallback(async () => {
    setLoadingIndex(true)
    setErrorMsg(null)
    try {
      const idx = await kbV3Client.getWikiIndex(dataset.id)
      setIndexData(idx)
    } catch (err) {
      setErrorMsg(err instanceof Error ? err.message : String(err))
    } finally {
      setLoadingIndex(false)
    }
  }, [dataset.id, kbV3Client])

  const loadPage = useCallback(
    async (slug: string) => {
      setSelectedSlug(slug)
      setEditing(false)
      setLoadingPage(true)
      setErrorMsg(null)
      try {
        const detail = await kbV3Client.getWikiPage(dataset.id, slug, true)
        setPageDetail(detail)
        setDraftTitle(detail.title || detail.slug)
        setDraftSummary(detail.summary || "")
        setDraftBody(detail.markdownBody || "")
      } catch (err) {
        setErrorMsg(err instanceof Error ? err.message : String(err))
      } finally {
        setLoadingPage(false)
      }
    },
    [dataset.id, kbV3Client],
  )

  useEffect(() => {
    if (initialIndex && initialIndex.datasetId === dataset.id) return
    setSelectedSlug(null)
    setPageDetail(null)
    setEstimate(null)
    setEditing(false)
    void loadIndex()
  }, [dataset.id, initialIndex, loadIndex])

  useEffect(() => {
    return () => {
      const rid = activeRunIdRef.current
      if (rid) void kbV3Client.cancelWikiCompile(dataset.id, rid).catch(() => {})
      compileAbortRef.current?.abort()
    }
  }, [dataset.id, kbV3Client])

  const handleOpenEstimate = async () => {
    if (estimating || compiling) return
    setEstimating(true)
    setErrorMsg(null)
    try {
      const est = await kbV3Client.estimateWikiCompile(dataset.id, incremental)
      setEstimate(est)
    } catch (err) {
      setErrorMsg(err instanceof Error ? err.message : String(err))
    } finally {
      setEstimating(false)
    }
  }

  const handleConfirmCompile = async () => {
    if (compiling) return
    const ctrl = new AbortController()
    compileAbortRef.current = ctrl
    activeRunIdRef.current = null
    setCompiling(true)
    setCancelling(false)
    setProgress(null)
    setErrorMsg(null)

    try {
      const outcome = await kbV3Client.compileWikiStream(
        dataset.id,
        { incremental, language: i18n.language },
        (ev) => {
          if (ev.runId) activeRunIdRef.current = ev.runId
          setProgress(ev)
        },
        ctrl.signal,
      )
      if (outcome.status === "completed") {
        setEstimate(null)
        await onRefreshDatasets()
        await loadIndex()
        if (selectedSlug) void loadPage(selectedSlug)
        onToast(
          t("knowledgeV3.wiki.compileDoneToast", {
            rev: outcome.result.wikiRevision,
            pages: outcome.result.pageCount,
            preserved: outcome.result.preservedHumanPageCount,
          }),
        )
      } else {
        onToast(t("knowledgeV3.wiki.compileCancelledToast"))
      }
    } catch (err) {
      setErrorMsg(err instanceof Error ? err.message : String(err))
    } finally {
      setCompiling(false)
      setCancelling(false)
      compileAbortRef.current = null
      activeRunIdRef.current = null
    }
  }

  const handleCancelCompile = () => {
    if (!compiling || cancelling) return
    setCancelling(true)
    const rid = activeRunIdRef.current
    if (rid) void kbV3Client.cancelWikiCompile(dataset.id, rid).catch(() => {})
    compileAbortRef.current?.abort()
  }

  const handleStartEdit = () => {
    if (!pageDetail || !writable) return
    setDraftTitle(pageDetail.title || pageDetail.slug)
    setDraftSummary(pageDetail.summary || "")
    setDraftBody(pageDetail.markdownBody || "")
    setEditing(true)
  }

  const handleSavePage = async () => {
    if (!pageDetail || !writable || savingPage) return
    setSavingPage(true)
    setErrorMsg(null)
    try {
      const updated = await kbV3Client.updateWikiPage(dataset.id, pageDetail.slug, {
        title: draftTitle.trim() || pageDetail.title || pageDetail.slug,
        summary: draftSummary.trim() || null,
        markdownBody: draftBody,
      })
      setPageDetail(updated)
      setEditing(false)
      await loadIndex()
      await onRefreshDatasets()
      onToast(t("knowledgeV3.wiki.pageSavedToast", { rev: updated.wikiRevision }))
    } catch (err) {
      setErrorMsg(err instanceof Error ? err.message : String(err))
    } finally {
      setSavingPage(false)
    }
  }

  const pages = indexData?.pages || []

  return (
    <div className="flex min-h-0 flex-1 flex-col gap-3" data-testid="kb-wiki-workbench">
      {/* Top Action & Status Bar */}
      <div className="flex flex-wrap items-center justify-between gap-2 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3.5 py-2.5">
        <div className="flex min-w-0 flex-wrap items-center gap-2">
          <BookOpen className="h-4 w-4 shrink-0 text-[var(--ai4j-accent)]" />
          <span className="text-[12.5px] font-semibold text-[var(--ai4j-text-primary)]">
            {indexData?.datasetName || dataset.name}
          </span>
          {(indexData?.wikiRevision ?? dataset.wikiRevision ?? 0) > 0 && (
            <span className="rounded-full bg-[var(--ai4j-surface-2)] px-2 py-0.5 font-mono text-[10.5px] text-[var(--ai4j-text-secondary)]">
              {t("knowledgeV3.modes.wikiRevBadge", {
                rev: indexData?.wikiRevision ?? dataset.wikiRevision ?? 0,
              })}
            </span>
          )}
          {(indexData?.obsidianVault || dataset.obsidianVault) && (
            <span className="rounded-full border border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)] px-2 py-0.5 text-[10.5px] font-medium text-[var(--ai4j-accent)]">
              {t("knowledgeV3.modes.obsidianVaultBadge")}
            </span>
          )}
        </div>

        <div className="flex flex-wrap items-center gap-1.5">
          {writable && (
            <Button
              variant="secondary"
              size="sm"
              data-testid="kb-wiki-mirror-btn"
              onClick={() => setMirrorOpen(true)}
            >
              <FolderSync className="h-3.5 w-3.5" />
              <span>{t("knowledgeV3.wiki.mirrorBtn")}</span>
            </Button>
          )}
          {writable &&
            (compiling ? (
              <Button
                variant="destructive"
                size="sm"
                disabled={cancelling}
                data-testid="kb-wiki-cancel-btn"
                onClick={handleCancelCompile}
              >
                <Square className="h-3.5 w-3.5" />
                <span>
                  {cancelling
                    ? t("knowledgeV3.wiki.cancellingBtn")
                    : t("knowledgeV3.wiki.cancelCompileBtn")}
                </span>
              </Button>
            ) : (
              <Button
                variant="primary"
                size="sm"
                disabled={estimating}
                data-testid="kb-wiki-compile-btn"
                onClick={() => void handleOpenEstimate()}
              >
                {estimating ? (
                  <Loader2 className="h-3.5 w-3.5 animate-spin" />
                ) : (
                  <Sparkles className="h-3.5 w-3.5" />
                )}
                <span>{t("knowledgeV3.wiki.compileBtn")}</span>
              </Button>
            ))}
        </div>
      </div>

      <KnowledgeWikiCompileBar
        estimate={estimate}
        incremental={incremental}
        compiling={compiling}
        progress={progress}
        onToggleIncremental={(next) => {
          setIncremental(next)
          void kbV3Client.estimateWikiCompile(dataset.id, next).then(setEstimate).catch(() => {})
        }}
        onDismissEstimate={() => setEstimate(null)}
        onConfirmCompile={() => void handleConfirmCompile()}
      />

      {errorMsg && (
        <div
          role="alert"
          className="rounded-xl border border-[var(--ai4j-danger)] bg-[var(--ai4j-danger-soft)] px-3 py-2 text-[12px] text-[var(--ai4j-danger)]"
        >
          {errorMsg}
        </div>
      )}

      {/* Split Wiki Body: Left Page Switcher + Right Reader/Editor */}
      {loadingIndex ? (
        <div className="flex items-center justify-center py-12 text-[12.5px] text-[var(--ai4j-text-muted)]">
          <Loader2 className="mr-2 h-4 w-4 animate-spin text-[var(--ai4j-accent)]" />
          <span>{t("common.loading")}</span>
        </div>
      ) : (
        <div className="grid min-h-0 flex-1 grid-cols-1 gap-4 lg:grid-cols-12">
          {/* Page Switcher */}
          <div className="space-y-1.5 lg:col-span-4" data-testid="kb-wiki-page-switcher">
            <button
              type="button"
              data-testid="kb-wiki-nav-index"
              onClick={() => {
                setSelectedSlug(null)
                setPageDetail(null)
                setEditing(false)
              }}
              className={cn(
                "flex w-full items-center justify-between rounded-xl border px-3 py-2 text-left text-[12px] font-semibold transition-colors cursor-pointer",
                selectedSlug === null
                  ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]"
                  : "border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-primary)] hover:border-[var(--ai4j-border-strong)]",
              )}
            >
              <span className="truncate">{t("knowledgeV3.wiki.indexTitle")}</span>
              <span className="font-mono text-[10.5px] opacity-75">{pages.length}</span>
            </button>

            <div className="pt-1 text-[10.5px] font-semibold uppercase tracking-wide text-[var(--ai4j-text-muted)]">
              {t("knowledgeV3.wiki.pagesHeading", { count: pages.length })}
            </div>

            <div className="max-h-[55vh] space-y-1 overflow-y-auto pr-0.5">
              {pages.map((p) => {
                const active = selectedSlug === p.slug
                return (
                  <button
                    key={p.slug}
                    type="button"
                    data-testid={`kb-wiki-page-item-${p.slug}`}
                    onClick={() => void loadPage(p.slug)}
                    className={cn(
                      "w-full rounded-xl border px-2.5 py-2 text-left transition-colors cursor-pointer",
                      active
                        ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)]"
                        : "border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] hover:border-[var(--ai4j-border-strong)]",
                    )}
                  >
                    <div className="flex items-center justify-between gap-1.5">
                      <span className="truncate text-[12px] font-semibold text-[var(--ai4j-text-primary)]">
                        {p.title || p.slug}
                      </span>
                      {p.humanEdited && (
                        <span
                          title={t("knowledgeV3.wiki.humanEditedTip")}
                          className="shrink-0 rounded-full bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 text-[9.5px] font-semibold text-[var(--ai4j-success)]"
                        >
                          <ShieldCheck className="mr-0.5 inline h-2.5 w-2.5" />
                          Human
                        </span>
                      )}
                    </div>
                    <div className="mt-1 flex flex-wrap items-center gap-2 text-[10px] text-[var(--ai4j-text-muted)]">
                      {p.conflictCount > 0 && (
                        <span className="inline-flex items-center gap-0.5 font-semibold text-[var(--ai4j-warning)]">
                          <AlertTriangle className="h-2.5 w-2.5" />
                          {t("knowledgeV3.wiki.conflictCountBadge", { count: p.conflictCount })}
                        </span>
                      )}
                      <span>
                        {t("knowledgeV3.wiki.outboundCount", { count: p.outboundLinks?.length || 0 })}
                      </span>
                      <span>
                        {t("knowledgeV3.wiki.backlinksCount", { count: p.backlinks?.length || 0 })}
                      </span>
                    </div>
                  </button>
                )
              })}
            </div>
          </div>

          {/* Right Wiki Content / Editor */}
          <div className="min-w-0 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-4 lg:col-span-8">
            {loadingPage ? (
              <div className="flex items-center justify-center py-12 text-[12px] text-[var(--ai4j-text-muted)]">
                <Loader2 className="mr-2 h-4 w-4 animate-spin text-[var(--ai4j-accent)]" />
                <span>{t("common.loading")}</span>
              </div>
            ) : selectedSlug && pageDetail ? (
              <div className="space-y-3">
                {/* Page Header & Edit Controls */}
                <div className="flex flex-wrap items-start justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] pb-2.5">
                  <div className="min-w-0 space-y-1">
                    <div className="flex flex-wrap items-center gap-2">
                      <h3 className="text-[15px] font-semibold text-[var(--ai4j-text-primary)]">
                        {pageDetail.title || pageDetail.slug}
                      </h3>
                      {pageDetail.humanEdited && (
                        <span
                          data-testid="kb-wiki-human-edited-badge"
                          title={t("knowledgeV3.wiki.humanEditedTip")}
                          className="inline-flex items-center gap-1 rounded-full border border-[var(--ai4j-success)] bg-[var(--ai4j-surface-0)] px-2 py-0.5 text-[10.5px] font-semibold text-[var(--ai4j-success)]"
                        >
                          <ShieldCheck className="h-3 w-3" />
                          {t("knowledgeV3.wiki.humanEditedBadge")}
                        </span>
                      )}
                    </div>
                    {pageDetail.summary && !editing && (
                      <p className="text-[12px] text-[var(--ai4j-text-muted)]">
                        {pageDetail.summary}
                      </p>
                    )}
                  </div>

                  {writable && !editing && (
                    <Button
                      variant="secondary"
                      size="sm"
                      data-testid="kb-wiki-edit-btn"
                      onClick={handleStartEdit}
                    >
                      <Edit3 className="h-3.5 w-3.5" />
                      <span>{t("knowledgeV3.wiki.editBtn")}</span>
                    </Button>
                  )}
                </div>

                {editing ? (
                  <div className="space-y-2.5" data-testid="kb-wiki-editor">
                    <Input
                      value={draftTitle}
                      onChange={(e) => setDraftTitle(e.target.value)}
                      {...ime.compositionProps}
                      placeholder={t("knowledgeV3.wiki.editTitlePlaceholder")}
                    />
                    <Input
                      value={draftSummary}
                      onChange={(e) => setDraftSummary(e.target.value)}
                      {...ime.compositionProps}
                      placeholder={t("knowledgeV3.wiki.editSummaryPlaceholder")}
                    />
                    <textarea
                      rows={14}
                      value={draftBody}
                      onChange={(e) => setDraftBody(e.target.value)}
                      {...ime.compositionProps}
                      placeholder={t("knowledgeV3.wiki.editBodyPlaceholder")}
                      className="w-full rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] p-3 font-mono text-[12.5px] leading-relaxed text-[var(--ai4j-text-primary)] focus:border-[var(--ai4j-accent)] focus:outline-none"
                    />
                    <div className="flex items-center justify-end gap-2">
                      <Button variant="ghost" size="sm" onClick={() => setEditing(false)}>
                        {t("knowledgeV3.wiki.cancelEditBtn")}
                      </Button>
                      <Button
                        variant="primary"
                        size="sm"
                        data-testid="kb-wiki-save-btn"
                        disabled={savingPage || !draftBody.trim()}
                        onClick={() => void handleSavePage()}
                      >
                        {savingPage ? (
                          <Loader2 className="h-3.5 w-3.5 animate-spin" />
                        ) : (
                          <Save className="h-3.5 w-3.5" />
                        )}
                        <span>
                          {savingPage
                            ? t("knowledgeV3.wiki.savingBtn")
                            : t("knowledgeV3.wiki.saveBtn")}
                        </span>
                      </Button>
                    </div>
                  </div>
                ) : (
                  <>
                    <KnowledgeWikiMarkdown
                      content={pageDetail.markdownBody || ""}
                      pages={pages}
                      citations={pageDetail.citations}
                      sourceDocIds={pageDetail.sourceDocIds}
                      onNavigateSlug={(slug) => void loadPage(slug)}
                      onJumpToSourceDoc={onJumpToSourceDoc}
                    />
                    {pageDetail.neighbors && pageDetail.neighbors.length > 0 && (
                      <div className="mt-4 border-t border-[var(--ai4j-border-subtle)] pt-3 space-y-1.5">
                        <div className="text-[11px] font-semibold text-[var(--ai4j-text-secondary)]">
                          {t("knowledgeV3.wiki.neighborsHeading")}
                        </div>
                        <div className="flex flex-wrap gap-1.5">
                          {pageDetail.neighbors.map((n) => (
                            <button
                              key={n.slug}
                              type="button"
                              onClick={() => void loadPage(n.slug)}
                              className="inline-flex items-center gap-1 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2 py-1 text-[11px] text-[var(--ai4j-text-primary)] hover:border-[var(--ai4j-accent)] hover:text-[var(--ai4j-accent)] cursor-pointer"
                            >
                              <Link2 className="h-3 w-3 text-[var(--ai4j-accent)]" />
                              <span>{n.title || n.slug}</span>
                            </button>
                          ))}
                        </div>
                      </div>
                    )}
                  </>
                )}
              </div>
            ) : indexData?.indexMarkdown ? (
              <div className="space-y-3" data-testid="kb-wiki-index-view">
                {indexData.recommendedStrategy === "DIRECT_CONTEXT" && (
                  <div className="rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-3 py-2 text-[11.5px] text-[var(--ai4j-text-secondary)]">
                    {t("knowledgeV3.wiki.directContextNote", {
                      chars: indexData.totalChars ?? 0,
                    })}
                  </div>
                )}
                <KnowledgeWikiMarkdown
                  content={indexData.indexMarkdown}
                  pages={pages}
                  onNavigateSlug={(slug) => void loadPage(slug)}
                  onJumpToSourceDoc={onJumpToSourceDoc}
                />
              </div>
            ) : (
              <div className="py-10 text-center space-y-2">
                <BookOpen className="mx-auto h-8 w-8 text-[var(--ai4j-text-dim)]" />
                <h4 className="text-[14px] font-semibold text-[var(--ai4j-text-primary)]">
                  {t("knowledgeV3.wiki.noPagesTitle")}
                </h4>
                <p className="mx-auto max-w-md text-[12px] leading-relaxed text-[var(--ai4j-text-muted)]">
                  {t("knowledgeV3.wiki.noPagesDesc")}
                </p>
              </div>
            )}
          </div>
        </div>
      )}

      {writable && (
        <KnowledgeWikiMirrorModal
          open={mirrorOpen}
          onOpenChange={setMirrorOpen}
          dataset={dataset}
          kbClient={kbClient}
          kbV3Client={kbV3Client}
          isLocalTarget={isLocalTarget}
          onSynced={async () => {
            await loadIndex()
            if (selectedSlug) await loadPage(selectedSlug)
          }}
          onRefreshDatasets={onRefreshDatasets}
          onToast={onToast}
        />
      )}
    </div>
  )
}

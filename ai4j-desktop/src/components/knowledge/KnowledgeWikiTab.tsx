import { BookOpen, FolderSync, Loader2, Sparkles, Square } from "lucide-react"
import { useCallback, useEffect, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import type { KnowledgeApiClient } from "@/api/knowledgeClient"
import type { KnowledgeV3ApiClient } from "@/api/knowledgeV3Client"
import { KnowledgeUnsavedConfirmDialog } from "@/components/knowledge/KnowledgeUnsavedConfirmDialog"
import { KnowledgeWikiCompileBar } from "@/components/knowledge/KnowledgeWikiCompileBar"
import type { WikiSourceJumpTarget } from "@/components/knowledge/KnowledgeWikiMarkdown"
import { KnowledgeWikiMirrorModal } from "@/components/knowledge/KnowledgeWikiMirrorModal"
import { KnowledgeWikiPageList } from "@/components/knowledge/KnowledgeWikiPageList"
import { KnowledgeWikiPagePane } from "@/components/knowledge/KnowledgeWikiPagePane"
import { Button } from "@/components/ui/button"
import type { WikiCompileManager } from "@/hooks/useWikiCompileManager"
import { canMutateDataset } from "@/lib/knowledgeUtils"
import { createWikiRequestGuard, type WikiRequestGuard } from "@/lib/knowledgeV3Utils"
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
  compileManager?: WikiCompileManager
  initialIndex?: WikiIndexResponse | null
  initialSelectedSlug?: string | null
  initialPageDetail?: WikiPageDetail | null
  initialEstimate?: WikiCompileEstimate | null
  onJumpToSourceDoc?: (target: WikiSourceJumpTarget) => void
  onDirtyChange?: (dirty: boolean) => void
  onRefreshDatasets: () => Promise<void>
  onToast: (msg: string) => void
}

export function KnowledgeWikiTab({
  dataset,
  kbClient,
  kbV3Client,
  isLocalTarget,
  compileManager,
  initialIndex = null,
  initialSelectedSlug = null,
  initialPageDetail = null,
  initialEstimate = null,
  onJumpToSourceDoc,
  onDirtyChange,
  onRefreshDatasets,
  onToast,
}: KnowledgeWikiTabProps) {
  const { t, i18n } = useTranslation()
  const writable = canMutateDataset(dataset)

  const matchedInitialIndex =
    initialIndex && initialIndex.datasetId === dataset.id ? initialIndex : null
  const [indexData, setIndexData] = useState<WikiIndexResponse | null>(matchedInitialIndex)
  const [selectedSlug, setSelectedSlug] = useState<string | null>(
    matchedInitialIndex ? initialSelectedSlug : null,
  )
  const [pageDetail, setPageDetail] = useState<WikiPageDetail | null>(
    matchedInitialIndex && (!initialPageDetail || initialPageDetail.datasetId === dataset.id)
      ? initialPageDetail
      : null,
  )
  const [loadingIndex, setLoadingIndex] = useState(!matchedInitialIndex)
  const [loadingPage, setLoadingPage] = useState(false)
  const [errorMsg, setErrorMsg] = useState<string | null>(null)

  // Inline page editor state
  const [editing, setEditing] = useState(false)
  const [draftTitle, setDraftTitle] = useState("")
  const [draftSummary, setDraftSummary] = useState("")
  const [draftBody, setDraftBody] = useState("")
  const [savingPage, setSavingPage] = useState(false)
  const [pendingDiscardAction, setPendingDiscardAction] = useState<(() => void) | null>(null)

  // Compile estimate + SSE stream state (delegated to lifted compileManager when provided)
  const [incremental, setIncremental] = useState(true)
  const [estimate, setEstimate] = useState<WikiCompileEstimate | null>(
    initialEstimate && initialEstimate.datasetId === dataset.id ? initialEstimate : null,
  )
  const [estimating, setEstimating] = useState(false)
  const [localCompiling, setLocalCompiling] = useState(false)
  const [localCancelling, setLocalCancelling] = useState(false)
  const [localProgress, setLocalProgress] = useState<WikiCompileProgressEvent | null>(null)
  const compileAbortRef = useRef<AbortController | null>(null)
  const activeRunIdRef = useRef<string | null>(null)

  const compileManagerRef = useRef(compileManager)
  compileManagerRef.current = compileManager
  const hasCompileManager = Boolean(compileManager)

  const managedCompile = compileManager?.getDatasetState(dataset.id)
  const compiling = hasCompileManager ? Boolean(managedCompile?.compiling) : localCompiling
  const cancelling = hasCompileManager ? Boolean(managedCompile?.cancelling) : localCancelling
  const progress = hasCompileManager ? (managedCompile?.progress ?? null) : localProgress
  const effectiveErrorMsg = errorMsg || (hasCompileManager ? managedCompile?.errorMsg ?? null : null)
  const managedCompletedSeq = managedCompile?.completedSeq ?? 0
  const lastCompletedSeqRef = useRef(managedCompletedSeq)

  // Monotonic request-sequence & dataset isolation guard
  const guardRef = useRef<WikiRequestGuard | null>(null)
  if (!guardRef.current) {
    guardRef.current = createWikiRequestGuard(dataset.id)
  }
  const selectedSlugRef = useRef<string | null>(selectedSlug)
  selectedSlugRef.current = selectedSlug

  // Obsidian Mirror Modal
  const [mirrorOpen, setMirrorOpen] = useState(false)

  useEffect(() => {
    guardRef.current?.activate()
    return () => {
      guardRef.current?.dispose()
    }
  }, [])

  const loadIndex = useCallback(
    async (targetDatasetId: string = dataset.id) => {
      const guard = guardRef.current
      if (!guard) return
      const token = guard.begin("index", targetDatasetId)
      setLoadingIndex(true)
      setErrorMsg(null)
      try {
        const idx = await kbV3Client.getWikiIndex(token.datasetId)
        if (!token.isCurrent()) return
        setIndexData(idx)
      } catch (err) {
        if (!token.isCurrent()) return
        setIndexData(null)
        setErrorMsg(err instanceof Error ? err.message : String(err))
      } finally {
        if (token.isCurrent()) {
          setLoadingIndex(false)
        }
      }
    },
    [dataset.id, kbV3Client],
  )

  const loadPage = useCallback(
    async (slug: string, targetDatasetId: string = dataset.id) => {
      const guard = guardRef.current
      if (!guard) return
      const token = guard.begin("page", targetDatasetId)
      setSelectedSlug(slug)
      selectedSlugRef.current = slug
      setEditing(false)
      setLoadingPage(true)
      setErrorMsg(null)
      try {
        const detail = await kbV3Client.getWikiPage(token.datasetId, slug, true)
        if (!token.isCurrent()) return
        setPageDetail(detail)
        setDraftTitle(detail.title || detail.slug)
        setDraftSummary(detail.summary || "")
        setDraftBody(detail.markdownBody || "")
      } catch (err) {
        if (!token.isCurrent()) return
        setPageDetail(null)
        setDraftTitle("")
        setDraftSummary("")
        setDraftBody("")
        setErrorMsg(err instanceof Error ? err.message : String(err))
      } finally {
        if (token.isCurrent()) {
          setLoadingPage(false)
        }
      }
    },
    [dataset.id, kbV3Client],
  )

  useEffect(() => {
    const guard = guardRef.current
    guard?.setDatasetId(dataset.id)
    if (initialIndex && initialIndex.datasetId === dataset.id) {
      setIndexData(initialIndex)
      setLoadingIndex(false)
      setErrorMsg(null)
      return
    }
    setIndexData(null); setSelectedSlug(null); selectedSlugRef.current = null; setPageDetail(null)
    setEstimate(null); setEditing(false); setDraftTitle(""); setDraftSummary(""); setDraftBody("")
    setLoadingPage(false); setSavingPage(false); setEstimating(false); setLocalCompiling(false)
    setLocalCancelling(false); setLocalProgress(null); setErrorMsg(null); setMirrorOpen(false)
    lastCompletedSeqRef.current = compileManagerRef.current?.getDatasetState(dataset.id).completedSeq ?? 0
    void loadIndex(dataset.id)
  }, [dataset.id, initialIndex, loadIndex])

  // Reload Wiki index/page whenever a lifted background compile finishes for this dataset
  useEffect(() => {
    if (!hasCompileManager) return
    if (managedCompletedSeq > lastCompletedSeqRef.current) {
      lastCompletedSeqRef.current = managedCompletedSeq
      setEstimate(null)
      void loadIndex(dataset.id)
      const currentSlug = selectedSlugRef.current
      if (currentSlug && guardRef.current?.isDatasetCurrent(dataset.id)) {
        void loadPage(currentSlug, dataset.id)
      }
    }
  }, [hasCompileManager, managedCompletedSeq, dataset.id, loadIndex, loadPage])

  useEffect(() => {
    if (hasCompileManager) return
    return () => {
      const rid = activeRunIdRef.current
      if (rid) void kbV3Client.cancelWikiCompile(dataset.id, rid).catch(() => {})
      compileAbortRef.current?.abort()
    }
  }, [hasCompileManager, dataset.id, kbV3Client])

  const handleSelectIndex = () => {
    guardRef.current?.invalidate("page")
    setSelectedSlug(null)
    selectedSlugRef.current = null
    setPageDetail(null)
    setLoadingPage(false)
    setEditing(false)
  }

  const handleOpenEstimate = async () => {
    const guard = guardRef.current
    if (!guard || estimating || compiling) return
    const token = guard.begin("estimate", dataset.id)
    setEstimating(true)
    setErrorMsg(null)
    try {
      const est = await kbV3Client.estimateWikiCompile(token.datasetId, incremental)
      if (!token.isCurrent()) return
      setEstimate(est)
    } catch (err) {
      if (!token.isCurrent()) return
      setErrorMsg(err instanceof Error ? err.message : String(err))
    } finally {
      if (token.isCurrent()) {
        setEstimating(false)
      }
    }
  }

  const handleToggleIncremental = (next: boolean) => {
    const guard = guardRef.current
    setIncremental(next)
    if (!guard) return
    const token = guard.begin("estimate", dataset.id)
    setEstimating(true)
    setErrorMsg(null)
    void kbV3Client
      .estimateWikiCompile(token.datasetId, next)
      .then((est) => {
        if (token.isCurrent()) setEstimate(est)
      })
      .catch((err) => {
        if (!token.isCurrent()) return
        const msg = err instanceof Error ? err.message : String(err)
        setErrorMsg(msg)
        onToast(msg)
      })
      .finally(() => {
        if (token.isCurrent()) setEstimating(false)
      })
  }

  const handleConfirmCompile = async () => {
    const guard = guardRef.current
    if (!guard || compiling) return
    const targetDatasetId = dataset.id
    setErrorMsg(null)

    if (compileManager) {
      compileManager.clearError(targetDatasetId)
      setEstimate(null)
      await compileManager.startCompile({
        datasetId: targetDatasetId,
        incremental,
        language: i18n.language,
      })
      return
    }

    const ctrl = new AbortController()
    compileAbortRef.current = ctrl
    activeRunIdRef.current = null
    setLocalCompiling(true)
    setLocalCancelling(false)
    setLocalProgress(null)

    try {
      const outcome = await kbV3Client.compileWikiStream(
        targetDatasetId,
        { incremental, language: i18n.language },
        (ev) => {
          if (ev.runId) activeRunIdRef.current = ev.runId
          if (guard.isDatasetCurrent(targetDatasetId)) setLocalProgress(ev)
        },
        ctrl.signal,
      )
      if (!guard.isDatasetCurrent(targetDatasetId)) return
      if (outcome.status === "completed") {
        setEstimate(null)
        await onRefreshDatasets()
        if (!guard.isDatasetCurrent(targetDatasetId)) return
        await loadIndex(targetDatasetId)
        const currentSlug = selectedSlugRef.current
        if (currentSlug && guard.isDatasetCurrent(targetDatasetId)) {
          void loadPage(currentSlug, targetDatasetId)
        }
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
      if (guard.isDatasetCurrent(targetDatasetId)) {
        setErrorMsg(err instanceof Error ? err.message : String(err))
      }
    } finally {
      if (guard.isDatasetCurrent(targetDatasetId)) {
        setLocalCompiling(false)
        setLocalCancelling(false)
      }
      compileAbortRef.current = null
      activeRunIdRef.current = null
    }
  }

  const handleCancelCompile = () => {
    if (!compiling || cancelling) return
    if (compileManager) {
      compileManager.cancelCompile(dataset.id)
      return
    }
    setLocalCancelling(true)
    const rid = activeRunIdRef.current
    if (rid) void kbV3Client.cancelWikiCompile(dataset.id, rid).catch(() => {})
    compileAbortRef.current?.abort()
  }

  const handleStartEdit = () => {
    if (!pageDetail || !writable || !guardRef.current?.canSavePage(dataset.id, pageDetail.datasetId)) {
      return
    }
    setDraftTitle(pageDetail.title || pageDetail.slug)
    setDraftSummary(pageDetail.summary || "")
    setDraftBody(pageDetail.markdownBody || "")
    setEditing(true)
  }

  const handleSavePage = async () => {
    const guard = guardRef.current
    if (
      !guard ||
      !pageDetail ||
      !writable ||
      savingPage ||
      !guard.canSavePage(dataset.id, pageDetail.datasetId)
    ) {
      return
    }
    const targetDatasetId = dataset.id
    const targetSlug = pageDetail.slug
    const token = guard.begin("save", targetDatasetId)
    setSavingPage(true)
    setErrorMsg(null)
    try {
      const updated = await kbV3Client.updateWikiPage(targetDatasetId, targetSlug, {
        title: draftTitle.trim() || pageDetail.title || pageDetail.slug,
        summary: draftSummary.trim() || null,
        markdownBody: draftBody,
      })
      if (!token.isCurrent()) return
      if (selectedSlugRef.current === targetSlug) {
        setPageDetail(updated)
        setEditing(false)
      }
      await loadIndex(targetDatasetId)
      if (!token.isCurrent()) return
      await onRefreshDatasets()
      if (token.isCurrent()) {
        onToast(t("knowledgeV3.wiki.pageSavedToast", { rev: updated.wikiRevision }))
      }
    } catch (err) {
      if (token.isCurrent()) {
        setErrorMsg(err instanceof Error ? err.message : String(err))
      }
    } finally {
      if (token.isCurrent()) {
        setSavingPage(false)
      }
    }
  }

  const scopedIndex = indexData && indexData.datasetId === dataset.id ? indexData : null
  const scopedPage =
    pageDetail && (!pageDetail.datasetId || pageDetail.datasetId === dataset.id)
      ? pageDetail
      : null
  const pages = scopedIndex?.pages || []
  const isWikiDirty = Boolean(
    editing &&
      scopedPage &&
      (draftTitle !== (scopedPage.title || scopedPage.slug) ||
        draftSummary !== (scopedPage.summary || "") ||
        draftBody !== (scopedPage.markdownBody || "")),
  )

  useEffect(() => {
    onDirtyChange?.(isWikiDirty)
    return () => onDirtyChange?.(false)
  }, [isWikiDirty, onDirtyChange])

  const guardUnsaved = (action: () => void) => {
    if (isWikiDirty) {
      setPendingDiscardAction(() => action)
      return
    }
    action()
  }

  return (
    <div className="flex min-h-0 flex-1 flex-col gap-3" data-testid="kb-wiki-workbench">
      {/* Top Action & Status Bar */}
      <div className="flex flex-wrap items-center justify-between gap-2 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3.5 py-2.5">
        <div className="flex min-w-0 flex-wrap items-center gap-2">
          <BookOpen className="h-4 w-4 shrink-0 text-[var(--ai4j-accent)]" />
          <span className="text-[12.5px] font-semibold text-[var(--ai4j-text-primary)]">
            {scopedIndex?.datasetName || dataset.name}
          </span>
          {(scopedIndex?.wikiRevision ?? dataset.wikiRevision ?? 0) > 0 && (
            <span className="rounded-full bg-[var(--ai4j-surface-2)] px-2 py-0.5 font-mono text-[10.5px] text-[var(--ai4j-text-secondary)]">
              {t("knowledgeV3.modes.wikiRevBadge", {
                rev: scopedIndex?.wikiRevision ?? dataset.wikiRevision ?? 0,
              })}
            </span>
          )}
          {(scopedIndex?.obsidianVault || dataset.obsidianVault) && (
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
        estimating={estimating}
        incremental={incremental}
        compiling={compiling}
        progress={progress}
        onToggleIncremental={handleToggleIncremental}
        onDismissEstimate={() => setEstimate(null)}
        onConfirmCompile={() => void handleConfirmCompile()}
      />

      {effectiveErrorMsg && (
        <div
          role="alert"
          className="rounded-xl border border-[var(--ai4j-danger)] bg-[var(--ai4j-danger-soft)] px-3 py-2 text-[12px] text-[var(--ai4j-danger)]"
        >
          {effectiveErrorMsg}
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
          <KnowledgeWikiPageList
            pages={pages}
            selectedSlug={selectedSlug}
            onSelectIndex={() => guardUnsaved(handleSelectIndex)}
            onSelectPage={(slug) => guardUnsaved(() => void loadPage(slug))}
          />
          <KnowledgeWikiPagePane
            loadingPage={loadingPage}
            selectedSlug={selectedSlug}
            scopedIndex={scopedIndex}
            scopedPage={scopedPage}
            pages={pages}
            writable={writable}
            editing={editing}
            draftTitle={draftTitle}
            draftSummary={draftSummary}
            draftBody={draftBody}
            savingPage={savingPage}
            onChangeDraftTitle={setDraftTitle}
            onChangeDraftSummary={setDraftSummary}
            onChangeDraftBody={setDraftBody}
            onStartEdit={handleStartEdit}
            onCancelEdit={() => guardUnsaved(() => setEditing(false))}
            onSavePage={() => void handleSavePage()}
            onNavigateSlug={(slug) => guardUnsaved(() => void loadPage(slug))}
            onBackToIndex={() => guardUnsaved(handleSelectIndex)}
            onJumpToSourceDoc={onJumpToSourceDoc}
          />
        </div>
      )}

      <KnowledgeUnsavedConfirmDialog
        open={pendingDiscardAction !== null}
        onStay={() => setPendingDiscardAction(null)}
        onDiscard={() => {
          const next = pendingDiscardAction
          setPendingDiscardAction(null)
          setEditing(false)
          next?.()
        }}
      />

      {writable && (
        <KnowledgeWikiMirrorModal
          open={mirrorOpen}
          onOpenChange={setMirrorOpen}
          dataset={dataset}
          kbClient={kbClient}
          kbV3Client={kbV3Client}
          isLocalTarget={isLocalTarget}
          onSynced={async () => {
            await loadIndex(dataset.id)
            const currentSlug = selectedSlugRef.current
            if (currentSlug && guardRef.current?.isDatasetCurrent(dataset.id)) {
              await loadPage(currentSlug, dataset.id)
            }
          }}
          onRefreshDatasets={onRefreshDatasets}
          onToast={onToast}
        />
      )}
    </div>
  )
}

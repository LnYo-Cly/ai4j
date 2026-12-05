import { useCallback } from "react"
import { useTranslation } from "react-i18next"
import type { KnowledgeApiClient } from "@/api/knowledgeClient"
import type { DocCanvasTab } from "@/components/knowledge/KnowledgeDocCanvas"
import type { RightDrawerMode } from "@/components/knowledge/KnowledgeHeaderBar"
import type { WikiSourceJumpTarget } from "@/components/knowledge/KnowledgeWikiMarkdown"
import type { DroppedKnowledgeFile } from "@/components/knowledge/KnowledgeZeroFrictionWelcome"
import { fileToBase64 } from "@/lib/knowledgeUtils"
import type { DropAnalysisResult } from "@/lib/knowledgeV3Utils"
import type { DatasetView } from "@/types/knowledge"

export function useKnowledgeV3Actions({
  kbClient,
  activeDatasetId,
  onRefreshDatasets,
  onLoadDocuments,
  onSelectDataset,
  onSetActiveDocumentId,
  onSetCanvasTab,
  onSetHighlightedRange,
  onSetRightDrawer,
  onSetXrayQuery,
  onRunSearch,
  onToast,
}: {
  kbClient: KnowledgeApiClient
  activeDatasetId: string | null
  onRefreshDatasets: () => Promise<void>
  onLoadDocuments: (datasetId: string) => Promise<void>
  onSelectDataset: (datasetId: string) => void
  onSetActiveDocumentId: (docId: string | null) => void
  onSetCanvasTab: (tab: DocCanvasTab) => void
  onSetHighlightedRange: (range: { start: number; end: number } | null) => void
  onSetRightDrawer: (mode: RightDrawerMode) => void
  onSetXrayQuery: (query: string) => void
  onRunSearch: (query: string, scope: "current" | "all", topK: number) => Promise<void>
  onToast: (msg: string) => void
}) {
  const { t } = useTranslation()

  const handleDropAutoCreate = useCallback(
    async (files: DroppedKnowledgeFile[], analysis: DropAnalysisResult) => {
      const created = await kbClient.createDataset({
        name: analysis.suggestedDatasetName,
        scope: "PERSONAL",
        sourceType: "UPLOAD",
        preset: analysis.recommendedPreset,
      })
      for (const item of files) {
        const base64 = await fileToBase64(item.file)
        await kbClient.uploadDocument(created.id, {
          fileName: item.relativePath || item.file.name,
          title: item.file.name,
          contentBase64: base64,
          mimeType: item.file.type || undefined,
        })
      }
      await onRefreshDatasets()
      onSelectDataset(created.id)
      await onLoadDocuments(created.id)
      onToast(`${files.length} file(s) indexed into ${created.name}`)
    },
    [kbClient, onRefreshDatasets, onSelectDataset, onLoadDocuments, onToast],
  )

  const handleToggleAutoMountWorkspace = useCallback(
    async (dataset: DatasetView) => {
      const next = !dataset.autoMountWorkspace
      try {
        await kbClient.updateDataset(dataset.id, { autoMountWorkspace: next })
        await onRefreshDatasets()
        onToast(
          next
            ? t("knowledgeV3.modes.autoMountUpdatedOn", { name: dataset.name })
            : t("knowledgeV3.modes.autoMountUpdatedOff", { name: dataset.name }),
        )
      } catch (err) {
        onToast(err instanceof Error ? err.message : String(err))
      }
    },
    [kbClient, onRefreshDatasets, onToast, t],
  )

  const handleJumpToWikiSource = useCallback(
    (target: WikiSourceJumpTarget) => {
      if (!target.documentId) return
      onSetActiveDocumentId(target.documentId)
      if (
        typeof target.startOffset === "number" &&
        typeof target.endOffset === "number" &&
        target.endOffset > target.startOffset
      ) {
        onSetHighlightedRange({ start: target.startOffset, end: target.endOffset })
        onSetCanvasTab("slices")
      } else {
        onSetHighlightedRange(null)
        onSetCanvasTab("source")
      }
    },
    [onSetActiveDocumentId, onSetHighlightedRange, onSetCanvasTab],
  )

  const handleTestStarterQuestion = useCallback(
    (question: string) => {
      const clean = question.trim()
      if (!clean) return
      onSetRightDrawer("xray")
      onSetXrayQuery(clean)
      void onRunSearch(clean, activeDatasetId ? "current" : "all", 6)
    },
    [activeDatasetId, onRunSearch, onSetRightDrawer, onSetXrayQuery],
  )

  return {
    handleDropAutoCreate,
    handleToggleAutoMountWorkspace,
    handleJumpToWikiSource,
    handleTestStarterQuestion,
  }
}

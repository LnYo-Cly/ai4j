import { useCallback } from "react"
import { useTranslation } from "react-i18next"
import type { KnowledgeApiClient } from "@/api/knowledgeClient"
import type { DocCanvasTab } from "@/components/knowledge/KnowledgeDocCanvas"
import type { RightDrawerMode } from "@/components/knowledge/KnowledgeHeaderBar"
import type { WikiSourceJumpTarget } from "@/components/knowledge/KnowledgeWikiMarkdown"
import type { DroppedKnowledgeFile } from "@/components/knowledge/KnowledgeZeroFrictionWelcome"
import { fileToBase64 } from "@/lib/knowledgeUtils"
import {
  analyzeDroppedKnowledgeFiles,
  type DropAnalysisResult,
} from "@/lib/knowledgeV3Utils"
import { classifyInspectedLocalPaths } from "@/lib/tauriDragDrop"
import type { DatasetView } from "@/types/knowledge"

export function useKnowledgeV3Actions({
  kbClient,
  activeDatasetId,
  onRefreshDatasets,
  onLoadDocuments,
  onSyncDataset,
  onSelectDataset,
  onSetActiveDocumentId,
  onSetCanvasTab,
  onSetHighlightedChunkId,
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
  onSyncDataset?: (datasetId: string) => Promise<void>
  onSelectDataset: (datasetId: string) => void
  onSetActiveDocumentId: (docId: string | null) => void
  onSetCanvasTab: (tab: DocCanvasTab) => void
  onSetHighlightedChunkId?: (chunkId: string | null) => void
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
      let uploadedCount = 0
      try {
        for (const item of files) {
          const base64 = await fileToBase64(item.file)
          await kbClient.uploadDocument(created.id, {
            fileName: item.relativePath || item.file.name,
            title: item.file.name,
            contentBase64: base64,
            mimeType: item.file.type || undefined,
          })
          uploadedCount += 1
        }
      } finally {
        await onRefreshDatasets().catch(() => {})
        onSelectDataset(created.id)
        if (uploadedCount > 0) {
          await onLoadDocuments(created.id).catch(() => {})
        }
      }
      onToast(
        t("knowledgeV3.welcome.indexedIntoDatasetToast", {
          count: uploadedCount,
          name: created.name,
        }),
      )
    },
    [kbClient, onRefreshDatasets, onSelectDataset, onLoadDocuments, onToast, t],
  )

  const handleNativeLocalPathsDrop = useCallback(
    async (paths: string[]) => {
      if (!paths.length) return
      const inspected = await kbClient.inspectLocalPaths(paths)
      const { directories, supportedFiles, unsupported } = classifyInspectedLocalPaths(inspected)

      if (directories.length === 0 && supportedFiles.length === 0) {
        const reasons = unsupported
          .map((item) => item.reason || item.name || item.path)
          .filter(Boolean)
          .slice(0, 3)
          .join("; ")
        throw new Error(
          reasons
            ? t("knowledgeV3.welcome.unsupportedPathsNotice", {
                count: unsupported.length,
                reasons,
              })
            : t("knowledgeV3.welcome.noSupportedFilesError"),
        )
      }

      let lastSelectedId: string | null = null

      for (const dir of directories) {
        const created = await kbClient.createDataset({
          name: dir.name || "Linked Folder",
          scope: "PERSONAL",
          sourceType: "LINKED_FOLDER",
          linkedFolderPath: dir.path,
          preset: dir.isObsidianVault ? "TECH_DOC" : "AUTO_ROUTING",
          autoSync: true,
        })
        lastSelectedId = created.id
        onToast(t("knowledgeV3.welcome.linkedFolderToast", { name: created.name }))
        if (onSyncDataset) {
          void onSyncDataset(created.id)
        }
      }

      if (supportedFiles.length > 0) {
        const analysis = analyzeDroppedKnowledgeFiles(
          supportedFiles.map((item) => ({ name: item.name })),
        )
        const created = await kbClient.createDataset({
          name: analysis.suggestedDatasetName,
          scope: "PERSONAL",
          sourceType: "UPLOAD",
          preset: analysis.recommendedPreset,
        })
        let uploadedCount = 0
        try {
          for (const fileItem of supportedFiles) {
            await kbClient.uploadDocument(created.id, {
              fileName: fileItem.name,
              title: fileItem.name,
              localFilePath: fileItem.path,
            })
            uploadedCount += 1
          }
        } catch (err) {
          if (uploadedCount > 0) {
            await onRefreshDatasets().catch(() => {})
            onSelectDataset(created.id)
            await onLoadDocuments(created.id).catch(() => {})
          }
          throw err
        }
        lastSelectedId = created.id
        onToast(
          t("knowledgeV3.welcome.indexedIntoDatasetToast", {
            count: uploadedCount,
            name: created.name,
          }),
        )
      }

      if (unsupported.length > 0) {
        const reasons = unsupported
          .map((item) => item.reason || item.name)
          .filter(Boolean)
          .slice(0, 2)
          .join("; ")
        onToast(
          t("knowledgeV3.welcome.unsupportedPathsNotice", {
            count: unsupported.length,
            reasons,
          }),
        )
      }

      await onRefreshDatasets()
      if (lastSelectedId) {
        onSelectDataset(lastSelectedId)
        await onLoadDocuments(lastSelectedId)
      }
    },
    [kbClient, onRefreshDatasets, onSelectDataset, onLoadDocuments, onSyncDataset, onToast, t],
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
      onSetHighlightedChunkId?.(null)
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
    [onSetActiveDocumentId, onSetHighlightedChunkId, onSetHighlightedRange, onSetCanvasTab],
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
    handleNativeLocalPathsDrop,
    handleToggleAutoMountWorkspace,
    handleJumpToWikiSource,
    handleTestStarterQuestion,
  }
}

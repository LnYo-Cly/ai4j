import type { KnowledgeV2ApiClient } from "@/api/knowledgeV2Client"
import { KnowledgeAutoTuneDrawer } from "@/components/knowledge/KnowledgeAutoTuneDrawer"
import type { RightDrawerMode } from "@/components/knowledge/KnowledgeHeaderBar"
import { KnowledgePipelineDrawer } from "@/components/knowledge/KnowledgePipelineDrawer"
import { KnowledgeXRayDrawer } from "@/components/knowledge/KnowledgeXRayDrawer"
import { ResizeHandle } from "@/components/ui/resize-handle"
import { canAutoTuneDataset } from "@/lib/knowledgeV2Utils"
import type {
  DatasetView,
  KnowledgeSearchHit,
  KnowledgeSearchResponse,
  RagPipelineProfile,
} from "@/types/knowledge"

export interface KnowledgeRightDrawerHostProps {
  rightDrawer: RightDrawerMode
  width: number
  onResize: (size: number) => void
  onResetSize: () => void
  activeDataset: DatasetView | null
  allDatasetIds: string[]
  selectedHitChunkId: string | null
  searching: boolean
  searchResult: KnowledgeSearchResponse | null
  externalXrayQuery?: string | null
  previewLoading: boolean
  savingPipeline: boolean
  kbV2Client?: KnowledgeV2ApiClient
  resolveMediaUrl: (url: string) => string
  onRunSearch: (query: string, scope: "current" | "all", topK: number) => Promise<void>
  onSelectHit: (hit: KnowledgeSearchHit) => void
  onPreviewPipeline: (draft: RagPipelineProfile) => void
  onApplyHotProfile: (draft: RagPipelineProfile) => Promise<void>
  onRequestShadowReindex: (draft: RagPipelineProfile) => void
  onRefreshDatasets: () => Promise<void>
  onOpenAutoTune: () => void
  onToast: (msg: string) => void
  onClose: () => void
}

export function KnowledgeRightDrawerHost({
  rightDrawer,
  width,
  onResize,
  onResetSize,
  activeDataset,
  allDatasetIds,
  selectedHitChunkId,
  searching,
  searchResult,
  externalXrayQuery,
  previewLoading,
  savingPipeline,
  kbV2Client,
  resolveMediaUrl,
  onRunSearch,
  onSelectHit,
  onPreviewPipeline,
  onApplyHotProfile,
  onRequestShadowReindex,
  onRefreshDatasets,
  onOpenAutoTune,
  onToast,
  onClose,
}: KnowledgeRightDrawerHostProps) {
  if (rightDrawer === "none") return null

  return (
    <>
      <ResizeHandle
        direction="horizontal"
        edge="grow-left"
        currentSize={width}
        minSize={290}
        maxSize={560}
        onResize={onResize}
        onReset={onResetSize}
      />
      {rightDrawer === "xray" ? (
        <KnowledgeXRayDrawer
          width={width}
          activeDataset={activeDataset}
          allDatasetIds={allDatasetIds}
          selectedHitChunkId={selectedHitChunkId}
          searching={searching}
          result={searchResult}
          externalQuery={externalXrayQuery}
          resolveMediaUrl={resolveMediaUrl}
          onRunSearch={onRunSearch}
          onSelectHit={onSelectHit}
          onClose={onClose}
        />
      ) : rightDrawer === "autotune" && activeDataset && kbV2Client && canAutoTuneDataset(activeDataset) ? (
        <KnowledgeAutoTuneDrawer
          key={activeDataset.id}
          width={width}
          dataset={activeDataset}
          kbV2Client={kbV2Client}
          onRefreshDatasets={onRefreshDatasets}
          onRequestShadowReindex={onRequestShadowReindex}
          onToast={onToast}
          onClose={onClose}
        />
      ) : activeDataset && activeDataset.scope !== "REMOTE" ? (
        <KnowledgePipelineDrawer
          width={width}
          dataset={activeDataset}
          previewLoading={previewLoading}
          saving={savingPipeline}
          onPreviewChange={onPreviewPipeline}
          onApplyHot={onApplyHotProfile}
          onRequestShadowReindex={onRequestShadowReindex}
          onOpenAutoTune={kbV2Client ? onOpenAutoTune : undefined}
          onClose={onClose}
        />
      ) : null}
    </>
  )
}

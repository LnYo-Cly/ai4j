import type { KnowledgeV2ApiClient } from "@/api/knowledgeV2Client"
import { KnowledgeMcpModal } from "@/components/knowledge/KnowledgeMcpModal"
import {
  ConfirmReindexDialog,
  ConnectRemoteModal,
  CreateDatasetModal,
  CreateNoteModal,
  KnowledgeDeleteConfirmDialog,
  LinkFolderModal,
} from "@/components/knowledge/KnowledgeModals"
import { KnowledgeUnsavedConfirmDialog } from "@/components/knowledge/KnowledgeUnsavedConfirmDialog"
import type { useKnowledgeDelete, useKnowledgeReindex } from "@/hooks/useKnowledgeSyncManager"
import type { FsBrowseResult } from "@/types"
import type { CreateDatasetInput } from "@/types/knowledge"

export interface KnowledgeModalsHostProps {
  createOpen: boolean
  onCreateOpenChange: (open: boolean) => void
  linkFolderOpen: boolean
  onLinkFolderOpenChange: (open: boolean) => void
  isLocalTarget: boolean
  browseDirectory: (path?: string) => Promise<FsBrowseResult>
  onCreateDataset: (input: CreateDatasetInput) => Promise<void>
  noteOpen: boolean
  onNoteOpenChange: (open: boolean) => void
  onCreateNote: (payload: { title: string; content: string; tags: string[] }) => Promise<void>
  connectRemoteOpen: boolean
  onConnectRemoteOpenChange: (open: boolean) => void
  deleteManager: ReturnType<typeof useKnowledgeDelete>
  reindexManager: ReturnType<typeof useKnowledgeReindex>
  reindexDocCount: number
  unsavedOpen: boolean
  onStayUnsaved: () => void
  onDiscardUnsaved: () => void
  kbV2Client?: KnowledgeV2ApiClient
  mcpModalOpen: boolean
  onMcpModalOpenChange: (open: boolean) => void
  activeSessionId?: string | null
  onToast: (msg: string) => void
}

export function KnowledgeModalsHost({
  createOpen,
  onCreateOpenChange,
  linkFolderOpen,
  onLinkFolderOpenChange,
  isLocalTarget,
  browseDirectory,
  onCreateDataset,
  noteOpen,
  onNoteOpenChange,
  onCreateNote,
  connectRemoteOpen,
  onConnectRemoteOpenChange,
  deleteManager,
  reindexManager,
  reindexDocCount,
  unsavedOpen,
  onStayUnsaved,
  onDiscardUnsaved,
  kbV2Client,
  mcpModalOpen,
  onMcpModalOpenChange,
  activeSessionId,
  onToast,
}: KnowledgeModalsHostProps) {
  return (
    <>
      <CreateDatasetModal open={createOpen} onOpenChange={onCreateOpenChange} onSubmit={onCreateDataset} />
      <LinkFolderModal
        open={linkFolderOpen}
        onOpenChange={onLinkFolderOpenChange}
        isLocalTarget={isLocalTarget}
        browseDirectory={browseDirectory}
        onSubmit={onCreateDataset}
      />
      <CreateNoteModal open={noteOpen} onOpenChange={onNoteOpenChange} onSubmit={onCreateNote} />
      <ConnectRemoteModal open={connectRemoteOpen} onOpenChange={onConnectRemoteOpenChange} onSubmit={onCreateDataset} />
      <KnowledgeDeleteConfirmDialog
        target={deleteManager.target}
        error={deleteManager.error}
        busy={deleteManager.deleting}
        onClose={deleteManager.closeDelete}
        onConfirm={deleteManager.confirmDelete}
      />
      <ConfirmReindexDialog
        open={reindexManager.open}
        documentCount={reindexDocCount}
        running={reindexManager.reindexing}
        progress={reindexManager.progress}
        error={reindexManager.error}
        onOpenChange={reindexManager.handleOpenChange}
        onConfirm={reindexManager.confirmReindex}
        onCancelStream={reindexManager.cancelReindex}
      />
      <KnowledgeUnsavedConfirmDialog open={unsavedOpen} onStay={onStayUnsaved} onDiscard={onDiscardUnsaved} />
      {kbV2Client && (
        <KnowledgeMcpModal
          open={mcpModalOpen}
          onOpenChange={onMcpModalOpenChange}
          kbV2Client={kbV2Client}
          sessionId={activeSessionId}
          onToast={onToast}
        />
      )}
    </>
  )
}

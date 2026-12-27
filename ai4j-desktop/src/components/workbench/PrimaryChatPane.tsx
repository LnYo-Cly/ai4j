import { interruptionForSession } from "@/lib/interruptedTurn"
import { AlertTriangle } from "lucide-react"
import React, { Suspense, useEffect, type ComponentType } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import type { A2uiTurnCallbacks } from "@/components/a2ui/A2uiTurnSurfaces"
import type { ChatProcessMode } from "@/components/ai/AgentBlocks"
import type { LightboxImageTarget } from "@/components/workbench/AppModalsHost"
import type { MinimapTurnPair } from "@/components/ai/ConversationMinimap"
import type { ChatMessageStreamProps } from "@/components/workbench/ChatMessageStream"
import type { ComposerInteractionCardsProps } from "@/components/workbench/ComposerInteractionCards"
import { EmptyLandingHero } from "@/components/workbench/EmptyLandingHero"
import { SessionTodoChecklist } from "@/components/workbench/SessionTodoChecklist"
import type { useA2uiSurfaces } from "@/hooks/useA2uiSurfaces"
import type { AppSessionState } from "@/hooks/useAppSessionState"
import type { useComposerController } from "@/hooks/useComposerController"
import type { useConversationUtils } from "@/hooks/useConversationUtils"
import type { useDaemonConnection } from "@/hooks/useDaemonConnection"
import type { useIcebergWorkbench } from "@/hooks/useIcebergWorkbench"
import type { useKnowledgeState } from "@/hooks/useKnowledgeState"
import type { useSessionActions } from "@/hooks/useSessionActions"
import type { useWorkbenchPersistence } from "@/hooks/useWorkbenchPersistence"
import type { useWorkspaceFileTabs } from "@/hooks/useWorkspaceFileTabs"
import { NO_PROJECT_WORKSPACE_ID } from "@/lib/sessionTitle"
import { subscribeDaSessionFocus } from "@/lib/daSessionFocus"
import type { UiSlotRegistry } from "@/slots/UiSlotRegistry"
import type { DeliverableItem, PendingApproval, PendingQuestion, RightDockTab, SkillItem } from "@/types"
import type { KnowledgeCitationItem } from "@/types/knowledge"

export interface PrimaryChatPaneProps {
  ChatMessageStream: ComponentType<ChatMessageStreamProps>
  ComposerInteractionCards: ComponentType<ComposerInteractionCardsProps>
  client: DesktopDaemonClient
  daemon: ReturnType<typeof useDaemonConnection>
  session: AppSessionState
  actions: ReturnType<typeof useSessionActions>
  conv: ReturnType<typeof useConversationUtils>
  composer: ReturnType<typeof useComposerController>
  fileTabs: ReturnType<typeof useWorkspaceFileTabs>
  knowledge: ReturnType<typeof useKnowledgeState>
  iceberg: ReturnType<typeof useIcebergWorkbench>
  a2ui: ReturnType<typeof useA2uiSurfaces>
  a2uiTurnCallbacks: A2uiTurnCallbacks
  persistence: ReturnType<typeof useWorkbenchPersistence>
  workspaceName: string
  activeWorkspaceBranch: string | null
  gitChangedFilesCount: number
  isEmptyLanding: boolean
  isMobile: boolean
  isMac: boolean
  readingMaxWidthPx: number
  chatProcessMode: ChatProcessMode
  skillsByName: Map<string, SkillItem>
  slotRegistry: UiSlotRegistry
  sharedSlotProps: Record<string, unknown>
  composerCardElement: React.ReactNode
  branchSlot: React.ReactNode
  activeApproval: PendingApproval | null
  activeQuestion: PendingQuestion | null
  pendingHighRiskApproval: { approvalId: string; decision: "allow" | "always" } | null
  onSetPendingHighRisk: (val: { approvalId: string; decision: "allow" | "always" } | null) => void
  questionDraft: string
  onChangeQuestionDraft: (val: string) => void
  minimapTurnPairs: MinimapTurnPair[]
  onOpenHarnessBrief: (tid?: string) => void
  onOpenDock: (tgt: RightDockTab, before?: () => void) => void
  onOpenCreateWorkspace: () => void
  onRegenerateTurn: (prompt: string) => void
  onContinueErrorTurn: () => void
  onReviewChanges: () => void
  onZoomImage: (img: LightboxImageTarget | null) => void
  onPreviewDeliverable: (item: DeliverableItem) => void
  onOpenInLivePreview?: (path: string) => void
  resolveKnowledgeMediaUrl: (url: string) => string
  onOpenKnowledgeCitation: (citation: KnowledgeCitationItem, all: KnowledgeCitationItem[]) => void
}

export const PrimaryChatPane = React.memo(function PrimaryChatPane(p: PrimaryChatPaneProps) {
  const { t } = useTranslation()
  const {
    ChatMessageStream, ComposerInteractionCards, client, daemon, session, actions, conv, composer,
    fileTabs, knowledge, iceberg, a2ui, a2uiTurnCallbacks, persistence,
  } = p

  // Chat cards publish `open_da_session` on the focus bus; the right dock owns the panel.
  useEffect(() => subscribeDaSessionFocus(() => p.onOpenDock("da-session")), [p.onOpenDock])

  return (
    <div className="flex min-h-0 flex-1 overflow-hidden">
      <div className="flex min-h-0 min-w-0 flex-1 flex-col">
        {session.interruptedTurn && interruptionForSession(session.activeSessionId, session.interruptedTurn) && (
          <div className="flex flex-wrap items-center justify-between gap-2 border-b border-amber-200/80 bg-amber-50/75 px-3 py-2 text-[13px] sm:px-6 dark:border-amber-900/50 dark:bg-amber-500/12">
            <div className="flex min-w-0 flex-1 items-center gap-2 text-amber-900 dark:text-amber-200">
              <AlertTriangle className="h-3.5 w-3.5 shrink-0 text-amber-600 dark:text-amber-400" />
              <span className="truncate font-medium">
                {t("chat.interruptedBanner", { stepCount: session.interruptedTurn.stepCount, snippet: session.interruptedTurn.userText.slice(0, 48) })}
              </span>
            </div>
            <div className="flex shrink-0 items-center gap-1.5">
              <button type="button" disabled={session.busy} onClick={() => void actions.handleContinueInterruptedTurn()} className="cursor-pointer rounded-md bg-amber-600 px-2.5 py-1 font-medium text-white hover:bg-amber-700 disabled:opacity-50">{t("chat.interruptedContinue")}</button>
              <button type="button" onClick={() => void actions.handleDismissInterruptedTurn()} className="cursor-pointer rounded-md border border-amber-300/80 bg-white/80 px-2.5 py-1 font-medium text-amber-800 hover:bg-amber-100/70 dark:border-amber-700/60 dark:bg-amber-950/40 dark:text-amber-200 dark:hover:bg-amber-900/50">{t("chat.interruptedDismiss")}</button>
            </div>
          </div>
        )}

        {p.isEmptyLanding ? (
          <EmptyLandingHero
            harnessOverview={session.harnessOverview} workspaceName={p.workspaceName} activeWorkspacePath={session.activeWorkspacePath} activeWorkspaceBranch={p.activeWorkspaceBranch}
            workspaces={session.workspaces} switchingWorkspacePath={actions.switchingWorkspacePath} gitChangedFilesCount={p.gitChangedFilesCount}
            canRedo={session.canRedo} redoing={actions.redoing} busy={session.busy} isMac={p.isMac} hasComposerDraft={composer.hasComposerPayload} composerCard={p.composerCardElement}
            branchSlot={p.branchSlot} onOpenHarnessBrief={p.onOpenHarnessBrief}
            onSwitchWorkspace={(wsPath) => void actions.handleSwitchWorkspace(wsPath)}
            onSelectNoProject={() => void actions.handleSwitchWorkspace(NO_PROJECT_WORKSPACE_ID)} onOpenCreateWorkspace={p.onOpenCreateWorkspace}
            onOpenRightWorkspaceFiles={() => p.onOpenDock("files")} onRedo={() => void actions.handleRedo()} onSelectStarterPrompt={composer.handleFillSuggestion}
          />
        ) : (
          <>
            <Suspense fallback={<div className="min-h-0 flex-1" />}>
              <ChatMessageStream
                turns={session.turns} visibleTurnsWindow={conv.visibleTurnsWindow} loadingOlderHistory={conv.loadingOlderHistory} activeSessionId={session.activeSessionId}
                readingMaxWidthPx={p.readingMaxWidthPx} streamingStore={session.streamingStore} deliverables={session.deliverables} minimapTurnPairs={p.minimapTurnPairs}
                activeMinimapTurnId={conv.activeMinimapTurnId} minimapCompactBoundaries={conv.minimapCompactBoundaries} expandedCompactIds={conv.expandedCompactIds}
                copiedTurnId={conv.copiedTurnId} openTurnUsageId={conv.openTurnUsageId} turnFeedback={conv.turnFeedback} busy={session.busy} busyElapsedSec={session.busyElapsedSec}
                compacting={session.compacting} compactElapsedSec={session.compactElapsedSec} turnRetry={session.turnRetry} chatProcessMode={p.chatProcessMode}
                skillsByName={p.skillsByName} slotRegistry={p.slotRegistry} sharedSlotProps={p.sharedSlotProps} chatScrollRef={conv.chatScrollRef} chatBottomRef={conv.chatBottomRef}
                isNearBottomRef={conv.isNearBottomRef} showScrollDown={conv.showScrollDown} onShowScrollDownChange={conv.setShowScrollDown}
                onLoadOlderHistory={conv.handleLoadOlderHistory} onScheduleMinimapSync={conv.scheduleMinimapSync} onJumpToTurn={conv.handleJumpToTurn}
                onQuoteSelection={composer.handleQuoteSelection} onOpenSideQuestion={conv.handleOpenSideQuestion} onToggleCompact={conv.handleToggleCompactTurn}
                onCopyTurnText={conv.handleCopyTurnText} onRequestRewind={actions.handleRequestRewind} onRequestFork={actions.handleRequestFork}
                onEditResend={composer.handleEditResend} onRegenerate={p.onRegenerateTurn} onContinueErrorTurn={p.onContinueErrorTurn}
                onRetrySnapshot={composer.handleRetrySnapshot} onEditSnapshot={composer.handleEditSnapshot} onReconcileTurn={composer.handleReconcileTurn}
                onToggleFeedback={conv.handleToggleTurnFeedback} onToggleUsage={conv.handleToggleTurnUsage} onDisablePlugin={daemon.handleDisablePlugin}
                onOpenWorkspaceFile={fileTabs.handleOpenWorkspaceFileCb} onOpenInLivePreview={p.onOpenInLivePreview} onReviewChanges={p.onReviewChanges} onOpenInApp={fileTabs.handleOpenInAppCb}
                resolveRawFileUrl={fileTabs.resolveRawFileUrl} onZoomImage={p.onZoomImage} onPreviewDeliverable={p.onPreviewDeliverable}
                a2uiInlineSurfacesByTurn={a2ui.inlineSurfacesByTurn} a2uiCallbacks={a2uiTurnCallbacks} knowledgeCitationsByTurn={knowledge.citationsByTurn}
                resolveKnowledgeMediaUrl={p.resolveKnowledgeMediaUrl} onOpenKnowledgeCitation={p.onOpenKnowledgeCitation}
                onScrollPositionChange={persistence.handleChatScrollPersist} onStreamMounted={persistence.notifyChatStreamMounted}
              />
            </Suspense>
            <div className="shrink-0 px-2.5 pt-1 pb-[calc(0.625rem+env(safe-area-inset-bottom))] sm:px-6 sm:pb-3.5">
              <div className="ai4j-overview-shift">
                <div style={{ maxWidth: `${p.readingMaxWidthPx + 32}px` }} className="mx-auto space-y-2">
                  {session.todos.length > 0 && (
                    <SessionTodoChecklist
                      sessionId={session.activeSessionId}
                      todos={session.todos}
                      open={session.taskTrayOpen}
                      onToggleOpen={() => session.set.setTaskTrayOpen((v) => !v)}
                    />
                  )}
                  {(session.queuedPrompts.length > 0 || p.activeApproval || p.activeQuestion || a2ui.activeBlockingSurface || session.canRedo) && (
                    <Suspense fallback={null}>
                      <ComposerInteractionCards
                        queuedPrompts={session.queuedPrompts} queuedTrayExpanded={composer.queuedTrayExpanded} onToggleQueuedTray={() => composer.setQueuedTrayExpanded((v) => !v)}
                        onSteerQueued={(item) => void composer.handleSteerQueuedPrompt(item)} onEditQueued={(item) => void composer.handleEditQueuedPrompt(item)}
                        onRemoveQueued={(item) => void composer.handleRemoveQueuedPrompt(item)} activeApproval={p.activeApproval} approvalsCount={session.approvals.length}
                        isMobileViewport={p.isMobile} hasPairedDeviceToken={daemon.hasPairedDeviceToken} pendingHighRiskApproval={p.pendingHighRiskApproval}
                        onSetPendingHighRisk={p.onSetPendingHighRisk} onApprove={(id, decision) => void client.approve(id, decision)} activeQuestion={p.activeQuestion}
                        questionDraft={p.questionDraft} onChangeQuestionDraft={p.onChangeQuestionDraft} onAnswerQuestion={(qId, ans) => void client.answerQuestion(qId, ans)}
                        activeA2uiSurface={a2ui.activeBlockingSurface} a2uiBusyAction={a2ui.busyAction} onA2uiUpdatePath={a2ui.handleUpdatePath}
                        onA2uiAction={a2ui.handleAction} onA2uiRpc={a2ui.handleRpc} onOpenFile={fileTabs.handleOpenWorkspaceFileCb}
                        canRedo={session.canRedo} redoing={actions.redoing} busy={session.busy} onRedo={() => void actions.handleRedo()}
                      />
                    </Suspense>
                  )}
                  {p.composerCardElement}
                </div>
              </div>
            </div>
          </>
        )}
      </div>
    </div>
  )
})

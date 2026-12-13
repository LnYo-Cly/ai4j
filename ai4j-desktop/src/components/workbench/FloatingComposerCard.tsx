import { ArrowUp, Compass, Edit3, PauseCircle, PlayCircle, Square, Target, Trash2, X } from "lucide-react"
import { useMemo, useRef, useState, type MutableRefObject } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { HttpStatusError } from "@/api/http"
import { ComposerContextTray, ComposerPlusMenu, FileMentionPopup, PermissionDropdownButton, SlashCommandPopup } from "@/components/ai/ComposerParts"
import { InlineTokenComposer, type InlineComposerSnapshot, type InlineTokenComposerHandle } from "@/components/ai/InlineTokenComposer"
import { TelemetryPopovers } from "@/components/ai/TelemetryPopovers"
import { ModelConfigPopover } from "@/components/ModelConfigPopover"
import { Button } from "@/components/ui/button"
import { Popover, PopoverContent, PopoverTrigger } from "@/components/ui/popover"
import { KnowledgeMentionPopup } from "@/components/workbench/KnowledgeMentionPopup"
import { KnowledgeMountPill } from "@/components/workbench/KnowledgeMountPill"
import {
  ExecutionModeToggle,
  GovernedContractConfirmBar,
  resolveGovernedSubmitAction,
  type ComposerExecutionMode,
  type PendingFrozenContract,
} from "@/components/workbench/ExecutionModeBar"
import type { AppSessionState } from "@/hooks/useAppSessionState"
import type { useComposerController } from "@/hooks/useComposerController"
import type { useComposerKnowledgeDrop } from "@/hooks/useComposerKnowledgeDrop"
import type { useConversationUtils } from "@/hooks/useConversationUtils"
import type { useDaemonConnection } from "@/hooks/useDaemonConnection"
import { useImeGuard } from "@/hooks/useImeGuard"
import { isImeComposingEvent } from "@/lib/imeGuard"
import type { useKnowledgeState } from "@/hooks/useKnowledgeState"
import type { useSessionActions } from "@/hooks/useSessionActions"
import type { useWorkspaceFileTabs } from "@/hooks/useWorkspaceFileTabs"
import { navigatePromptHistory } from "@/lib/promptHistory"
import { findModelDescriptor } from "@/lib/trajectoryHydrator"
import { cn } from "@/lib/utils"
import { SlotListView, type UiSlotRegistry } from "@/slots/UiSlotRegistry"
import type { ActiveGoal } from "@/types"

export interface GoalControlProps { active: ActiveGoal | null; editing: boolean; draft: string; onChangeDraft: (v: string) => void; onStartEdit: (init: string) => void; onCancelEdit: () => void }
export interface FloatingComposerCardProps {
  client: DesktopDaemonClient; daemon: ReturnType<typeof useDaemonConnection>; session: AppSessionState
  actions: ReturnType<typeof useSessionActions>; composer: ReturnType<typeof useComposerController>
  composerDrop: ReturnType<typeof useComposerKnowledgeDrop>; knowledge: ReturnType<typeof useKnowledgeState>
  fileTabs: ReturnType<typeof useWorkspaceFileTabs>; conv: ReturnType<typeof useConversationUtils>
  isEmptyLanding: boolean; isMobileViewport?: boolean; showTelemetryFooter?: boolean; effectiveContextLimit?: number; slotRevision?: number
  composerRef: MutableRefObject<InlineTokenComposerHandle | null>
  effortMenuOpen: boolean; onEffortMenuOpenChange: (open: boolean) => void; slotRegistry: UiSlotRegistry
  sharedSlotProps: Record<string, unknown>; goal: GoalControlProps
  onPreviewImage: (img: { src: string; name: string; path?: string }) => void
  onOpenSecretVault: () => void; onOpenRightDockFiles: () => void; onOpenKnowledgeWorkspace: () => void; onOpenModelsPage: () => void
  showToast: (msg: string) => void
}

const GOAL_STATUS: Record<string, string> = { paused: "taskGoalTray.goalPaused", completed: "taskGoalTray.goalCompleted", blocked: "taskGoalTray.goalBlocked" }
const GOAL_BTN = "cursor-pointer rounded-md p-1 text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]"

export function FloatingComposerCard(p: FloatingComposerCardProps) {
  const { t } = useTranslation()
  const { client, daemon, session, actions, composer, composerDrop, knowledge, fileTabs, conv, composerRef, goal, onOpenKnowledgeWorkspace, showToast } = p
  const fileInputRef = useRef<HTMLInputElement | null>(null)
  const navHistRef = useRef(false)
  const [kbMountOpen, setKbMountOpen] = useState(false)
  const [executionMode, setExecutionMode] = useState<ComposerExecutionMode>("direct")
  const [pendingContract, setPendingContract] = useState<PendingFrozenContract | null>(null)
  const [contractStarting, setContractStarting] = useState(false)
  const goalIme = useImeGuard()
  const historyRef = session.refs.promptHistoryStateRef
  const atPopupLen = composer.atFiles.length + composer.atMcpResources.length
  const mountedDatasets = useMemo(() => {
    const ids = new Set(knowledge.sessionMount.mountedDatasetIds || [])
    return knowledge.datasets.filter((d) => ids.has(d.id)).map((d) => ({ id: d.id, name: d.name }))
  }, [knowledge.datasets, knowledge.sessionMount.mountedDatasetIds])

  const syncModelMeta = (items: typeof session.modelCatalog, modelId: string) => {
    const matched = findModelDescriptor(items, modelId)
    if (matched) session.set.setActiveModelMeta(matched)
  }
  const toggleGoalAutoContinue = () => {
    if (!session.activeGoal) return
    void client.manageActiveGoal({ operation: "configure", autoContinue: !session.activeGoal.autoContinue }).then((res) => {
      session.set.setActiveGoal(res.goal)
      showToast(res.goal?.autoContinue ? "已开启 Goal 自动续跑（idle 时自动推进下一轮）" : "已关闭 Goal 自动续跑")
    })
  }
  const handleSendQuoteToSide = (q: { id: string; text: string }) => {
    composer.setQuotedSnippets((prev) => prev.filter((item) => item.id !== q.id))
    conv.handleOpenSideQuestion(q.text)
  }

  const pickPopup = (idx: number) => {
    if (composer.slashQuery !== null && composer.filteredSlashCmds.length) composer.pickSlashCommand(composer.filteredSlashCmds[idx])
    else if (composer.atToken !== null && atPopupLen) {
      const picked = idx < composer.atFiles.length ? composer.atFiles[idx].path : composer.atMcpResources[idx - composer.atFiles.length]?.name ? `mcp:${composer.atMcpResources[idx - composer.atFiles.length].name}` : null
      if (picked) composer.pickMentionedFile(picked)
    } else if (composer.hashMatch !== null && composer.hashDatasets.length) composer.pickKnowledgeDataset(composer.hashDatasets[idx])
  }

  const handleSubmitOrStage = () => {
    const snapText = (composerRef.current?.getSnapshot().inlineText ?? composer.input).trim()
    const next = resolveGovernedSubmitAction(
      executionMode,
      pendingContract,
      snapText,
      session.rawWorkspaceName || "workspace",
    )
    if (next.action === "stage") {
      setPendingContract(next.contract)
      return
    }
    if (next.action === "confirm") {
      void handleConfirmContract(next.contract)
      return
    }
    void composer.handleSend()
  }

  const handleConfirmContract = async (contractOverride?: PendingFrozenContract) => {
    const active = contractOverride ?? pendingContract
    if (!active || contractStarting) return
    setContractStarting(true)
    try {
      let created = false
      try {
        await client.createHarnessTask({
          title: active.title,
          goal: active.goal,
          autoStart: true,
          primarySessionId: session.activeSessionId ?? undefined,
        })
        created = true
      } catch (err) {
        const missingRoute = err instanceof HttpStatusError && (err.status === 404 || err.status === 405 || err.status === 501)
        if (!missingRoute) {
          showToast(err instanceof Error ? err.message : String(err))
          return
        }
      }
      setPendingContract(null)
      if (created) showToast(t("ade.contractStartedToast"))
      await composer.handleSend()
    } finally {
      setContractStarting(false)
    }
  }

  const handleKeyDown = (e: React.KeyboardEvent) => {
    if (isImeComposingEvent(e)) return
    const activeLen = composer.slashQuery !== null ? composer.filteredSlashCmds.length : composer.atToken !== null ? atPopupLen : composer.hashMatch !== null ? composer.hashDatasets.length : 0
    if (activeLen > 0) {
      if (e.key === "ArrowDown" || e.key === "ArrowUp") {
        e.preventDefault()
        composer.setPopupIndex((i) => (i + (e.key === "ArrowDown" ? 1 : -1) + activeLen) % activeLen)
        return
      }
      if (e.key === "Escape") {
        e.preventDefault()
        composer.setAtFiles([])
        const trig = composer.slashQuery !== null ? "/" : composer.atToken !== null ? "@" : composer.hashMatch !== null ? "#" : null
        if (trig) composerRef.current?.removeTriggerBeforeCaret(trig)
        return
      }
      if (e.key === "Tab" || (e.key === "Enter" && !e.shiftKey)) {
        e.preventDefault()
        pickPopup(Math.min(composer.popupIndex, activeLen - 1))
        return
      }
    } else if (!e.metaKey && !e.ctrlKey && !e.altKey && !e.shiftKey && (e.key === "ArrowUp" || e.key === "ArrowDown")) {
      const snap = composerRef.current?.getSnapshot()
      const nav = navigatePromptHistory(historyRef.current, { key: e.key, hasNonEmptyContent: Boolean(snap ? !snap.isEmpty : composer.input !== "") || composer.inlineTokens.length > 0 || composer.pastedTexts.length > 0, onFirstLine: composerRef.current?.isCaretOnFirstLine() ?? true, onLastLine: composerRef.current?.isCaretOnLastLine() ?? true })
      if (nav.handled) {
        e.preventDefault()
        if (nav.nextText !== undefined) {
          try {
            navHistRef.current = true
            composer.setComposerText(nav.nextText, nav.caretPos ?? "end")
          } finally { navHistRef.current = false }
        }
        return
      }
    }
    if (e.key === "Enter" && !e.shiftKey) {
      e.preventDefault()
      handleSubmitOrStage()
    }
  }

  const fusedControls = (
    <>
      <ExecutionModeToggle
        mode={executionMode}
        onChangeMode={(next) => {
          setExecutionMode(next)
          if (next === "direct") setPendingContract(null)
        }}
        disabled={session.busy}
      />
      <PermissionDropdownButton approvalMode={session.approvalMode} switching={actions.approvalSwitching} compact onSelectApprovalMode={(next) => void actions.handleApprovalModeChange(next)} />
      <SlotListView registry={p.slotRegistry} slotId="composer.dock" props={p.sharedSlotProps} compact onDisablePlugin={daemon.handleDisablePlugin} />
    </>
  )

  const telemetryControl = !p.isEmptyLanding && p.showTelemetryFooter ? (
    <TelemetryPopovers
      stats={session.stats} contextTokens={session.stats.contextTokens} contextLimit={p.effectiveContextLimit ?? 128000}
      busy={session.busy} busyElapsedSec={session.busyElapsedSec} activeModelMeta={session.activeModelMeta}
      mcpGateway={session.mcpGateway} plugins={session.plugins} settings={session.settings}
      autoCompactEnabled={session.autoCompactEnabled} autoCompactThresholdPercent={session.autoCompactThresholdPercent}
      refreshingModelMeta={actions.refreshingModelMeta} compacting={session.compacting} compactContextOnly
      onRefreshModelMeta={() => void actions.handleRefreshModelMeta()}
      onUpdateAutoCompact={(enabled, pct) => void actions.handleUpdateAutoCompact(enabled, pct)}
      onCompact={(focus) => void actions.handleCompact(focus)}
    />
  ) : null

  return (
    <div ref={composerDrop.composerContainerRef} data-testid="floating-composer-card" data-slot-rev={p.slotRevision} {...composerDrop.htmlDropProps} className={cn("ai4j-composer-shell relative w-full rounded-2xl border bg-[var(--ai4j-surface-elevated)] px-2.5 pt-2.5 pb-2 focus-within:border-[var(--ai4j-accent)] sm:px-3.5 sm:pt-3 sm:pb-2.5", composerDrop.isDragOverComposer ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)] ring-4 ring-[var(--ai4j-accent-soft)]" : "border-[var(--ai4j-border-default)] hover:border-[var(--ai4j-border-strong)]")}>
      {composerDrop.isDragOverComposer && <div className="pointer-events-none absolute inset-0 z-30 flex items-center justify-center rounded-2xl border-2 border-dashed border-blue-400/90 bg-blue-50/75 text-[13px] font-medium text-blue-700 backdrop-blur-[1px] dark:border-blue-500/80 dark:bg-blue-950/70 dark:text-blue-200">{t("composer.dropFilesHint")}</div>}
      {composer.slashQuery !== null && <SlashCommandPopup query={composer.slashQuery} items={composer.filteredSlashCmds} activeIndex={Math.min(composer.popupIndex, Math.max(0, composer.filteredSlashCmds.length - 1))} onHoverIndex={composer.setPopupIndex} onPick={composer.pickSlashCommand} />}
      {composer.atToken !== null && <FileMentionPopup token={composer.atToken} files={composer.atFiles} mcpResources={composer.atMcpResources} loading={composer.atLoading} activeIndex={Math.min(composer.popupIndex, Math.max(0, atPopupLen - 1))} onHoverIndex={composer.setPopupIndex} onPick={composer.pickMentionedFile} />}
      {composer.hashMatch !== null && composer.hashDatasets.length > 0 && <KnowledgeMentionPopup query={composer.hashMatch.query} datasets={composer.hashDatasets} mountedDatasetIds={knowledge.sessionMount.mountedDatasetIds} activeIndex={Math.min(composer.popupIndex, Math.max(0, composer.hashDatasets.length - 1))} onHoverIndex={composer.setPopupIndex} onPick={composer.pickKnowledgeDataset} />}

      <ComposerContextTray
        mountedDatasets={mountedDatasets}
        selectedSkills={composer.selectedSkills} mentionedFiles={composer.mentionedFiles} quotes={composer.quotedSnippets} pastedTexts={composer.pastedTexts}
        attachments={composer.attachments}
        onOpenKnowledgeMount={() => setKbMountOpen(true)}
        onRemoveKnowledgeDataset={(id) => void knowledge.toggleDatasetMount(id)}
        onOpenFile={fileTabs.handleOpenWorkspaceFileCb} onSendQuoteToSideQuestion={handleSendQuoteToSide}
        onRemoveSkill={(cmd) => composer.setSelectedSkills((prev) => prev.filter((it) => it.cmd !== cmd))}
        onRemoveMentionedFile={(fp) => composer.setMentionedFiles((prev) => prev.filter((it) => it !== fp))}
        onRemoveQuote={(id) => composer.setQuotedSnippets((prev) => prev.filter((q) => q.id !== id))}
        onRemovePastedText={(id) => composer.setPastedTexts((prev) => prev.filter((it) => it.id !== id))}
        onRemoveAttachment={(idx) => composer.setAttachments((prev) => prev.filter((_, i) => i !== idx))}
        onPreviewImage={(img) => p.onPreviewImage({ src: img.src, name: img.name, path: img.path })}
      />

      {pendingContract && (
        <GovernedContractConfirmBar
          contract={pendingContract}
          busy={contractStarting}
          onConfirm={() => void handleConfirmContract()}
          onCancel={() => setPendingContract(null)}
        />
      )}

      <InlineTokenComposer
        ref={composerRef} initialValue={composer.input} minRows={p.isEmptyLanding ? 2 : 1} onPaste={composer.handleComposerPaste} onOpenFile={fileTabs.handleOpenWorkspaceFileCb}
        onSendQuoteToSideQuestion={(q) => conv.handleOpenSideQuestion(q.text)} onKeyDown={handleKeyDown}
        onSnapshotChange={(snap: InlineComposerSnapshot) => {
          if (!navHistRef.current) historyRef.current.index = -1
          composer.setInput(snap.inlineText)
          composer.setTextBeforeCaret(snap.textBeforeCaret)
          composer.setInlineTokens(snap.tokens)
        }}
        placeholder={t(session.planMode ? "composer.placeholderPlan" : session.busy ? "composer.placeholderBusy" : p.isEmptyLanding ? "composer.placeholderLanding" : "composer.placeholderDefault")}
      />

      <div className="mt-2 flex items-center justify-between gap-1.5 sm:gap-2">
        <div className="flex min-w-0 flex-1 flex-wrap items-center gap-1">
          <input ref={fileInputRef} type="file" multiple className="hidden" onChange={(e) => {
            void composer.handleFilePick(e.target.files)
            e.target.value = ""
          }} />
          <KnowledgeMountPill triggerMode="anchor" open={kbMountOpen} onOpenChange={setKbMountOpen} datasets={knowledge.datasets} mount={knowledge.sessionMount} connected={daemon.connected} saving={knowledge.mountSaving} onToggleDataset={knowledge.toggleDatasetMount} onChangeMode={knowledge.setRetrievalMode} onOpenKnowledgeWorkspace={onOpenKnowledgeWorkspace}>
            <ComposerPlusMenu planMode={session.planMode} mountedKnowledgeCount={mountedDatasets.length} knowledgeDisabled={!daemon.connected} onAttachClick={() => fileInputRef.current?.click()} onOpenKnowledgeMount={() => setKbMountOpen(true)} onTogglePlanMode={() => void actions.handleTogglePlanMode(!session.planMode)} onOpenSecretVault={p.onOpenSecretVault} onOpenRightDock={p.onOpenRightDockFiles} />
          </KnowledgeMountPill>
          {!p.isMobileViewport && (
            <>
              <span aria-hidden="true" className="mx-0.5 h-3.5 w-px shrink-0 bg-[var(--ai4j-border-subtle)]" />
              {fusedControls}
            </>
          )}
          {session.planMode && (
            <button type="button" onClick={() => void actions.handleTogglePlanMode(false)} title={t("composer.planActiveTooltip")} className="group inline-flex h-6 shrink-0 cursor-pointer items-center gap-1 rounded-full bg-[var(--ai4j-accent-soft)] px-2 text-[13px] font-medium text-[var(--ai4j-accent)] hover:opacity-90">
              <Compass className="h-3 w-3 group-hover:hidden" /><X className="hidden h-3 w-3 group-hover:inline" /><span>{t("composer.planActiveChip")}</span>
            </button>
          )}
          {(goal.active || goal.editing) && (
            <Popover open={goal.editing ? true : undefined} onOpenChange={(o) => { if (!o && goal.editing) goal.onCancelEdit() }}>
              <PopoverTrigger asChild>
                <button type="button" data-testid="session-goal-pill" className={cn("inline-flex h-6 max-w-[120px] shrink-0 cursor-pointer items-center gap-1 rounded-full border px-2 text-[13px] font-medium transition-colors sm:max-w-[180px]", goal.active?.status === "paused" ? "border-amber-500/35 bg-amber-500/10 text-amber-700 dark:text-amber-300" : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-secondary)] hover:text-[var(--ai4j-text-primary)]")}>
                  <Target className="h-3 w-3 shrink-0" /><span className="truncate">{goal.active?.title || t("taskGoalTray.setGoalBtn")}</span>
                  {goal.active?.maxGoalRounds ? <span className="shrink-0 font-mono opacity-75">R{goal.active.roundsStarted ?? 0}/{goal.active.maxGoalRounds}</span> : null}
                </button>
              </PopoverTrigger>
              <PopoverContent side="top" align="start" sideOffset={8} className="w-80 max-w-[calc(100vw-24px)] rounded-2xl p-3 text-[13px]">
                {goal.editing ? (
                  <div className="space-y-2">
                    <input type="text" autoFocus value={goal.draft} onChange={(e) => goal.onChangeDraft(e.target.value)} {...goalIme.compositionProps} onKeyDown={(e) => {
                      if (goalIme.shouldIgnoreKeyDown(e)) return
                      if (e.key === "Enter") void actions.handleSaveGoal()
                      if (e.key === "Escape") goal.onCancelEdit()
                    }} placeholder={t("taskGoalTray.goalPlaceholder")} className="h-8 w-full rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2.5 text-[var(--ai4j-text-primary)] focus:outline-none" />
                    <div className="flex justify-end gap-1.5"><Button size="sm" variant="ghost" onClick={goal.onCancelEdit}>{t("common.cancel")}</Button><Button size="sm" variant="primary" onClick={() => void actions.handleSaveGoal()}>{t("common.save")}</Button></div>
                  </div>
                ) : goal.active ? (
                  <div className="space-y-2">
                    <div className="flex items-start justify-between gap-2">
                      <div className="min-w-0"><div className="font-medium text-[var(--ai4j-text-muted)]">{t(GOAL_STATUS[goal.active.status] ?? "taskGoalTray.goalActive")}</div><div className="mt-0.5 break-words font-medium text-[var(--ai4j-text-primary)]">{goal.active.title}</div></div>
                      <div className="flex shrink-0 items-center gap-0.5">
                        <button type="button" onClick={() => goal.onStartEdit(goal.active!.title)} title={t("taskGoalTray.editGoalTip")} aria-label={t("taskGoalTray.editGoalTip")} className={GOAL_BTN}><Edit3 className="h-3.5 w-3.5" /></button>
                        <button type="button" onClick={() => void actions.handleToggleGoalPause()} title={t(goal.active.status === "paused" ? "taskGoalTray.resumeGoalTip" : "taskGoalTray.pauseGoalTip")} aria-label={t(goal.active.status === "paused" ? "taskGoalTray.resumeGoalTip" : "taskGoalTray.pauseGoalTip")} className={GOAL_BTN}>{goal.active.status === "paused" ? <PlayCircle className="h-3.5 w-3.5" /> : <PauseCircle className="h-3.5 w-3.5" />}</button>
                        <button type="button" onClick={() => void actions.handleDeleteGoal()} title={t("taskGoalTray.deleteGoalTip")} aria-label={t("taskGoalTray.deleteGoalTip")} className="cursor-pointer rounded-md p-1 text-[var(--ai4j-text-muted)] transition-colors hover:bg-[var(--ai4j-danger-soft)] hover:text-[var(--ai4j-danger)]"><Trash2 className="h-3.5 w-3.5" /></button>
                      </div>
                    </div>
                    <div className="flex items-center justify-between border-t border-[var(--ai4j-border-subtle)] pt-2">
                      <button type="button" onClick={toggleGoalAutoContinue} title={t("taskGoalTray.autoContinueTip")} className={cn("cursor-pointer rounded-full px-2 py-0.5 font-medium", goal.active.autoContinue ? "bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]" : "bg-[var(--ai4j-surface-2)] text-[var(--ai4j-text-muted)]")}>{t(goal.active.autoContinue ? "taskGoalTray.autoContinueOn" : "taskGoalTray.autoContinueOff")}</button>
                      {goal.active.maxGoalRounds && <span className="font-mono text-[var(--ai4j-text-dim)]">R{goal.active.roundsStarted ?? 0}/{goal.active.maxGoalRounds}</span>}
                    </div>
                  </div>
                ) : null}
              </PopoverContent>
            </Popover>
          )}
          <SlotListView registry={p.slotRegistry} slotId="composer.actions" props={p.sharedSlotProps} compact onDisablePlugin={daemon.handleDisablePlugin} />
        </div>
        <div className="relative flex shrink-0 items-center gap-1.5 sm:gap-2">
          {!p.isMobileViewport && telemetryControl}
          <ModelConfigPopover
            open={p.effortMenuOpen} onToggle={() => p.onEffortMenuOpenChange(!p.effortMenuOpen)} onClose={() => p.onEffortMenuOpenChange(false)}
            model={session.model} protocol={session.protocol} reasoningEffort={session.reasoningEffort} config={session.config} activeModelMeta={session.activeModelMeta}
            catalog={session.modelCatalog} onSetReasoning={(lvl) => void actions.handleSetReasoning(lvl)} onFetchModels={(inp) => client.fetchModels(inp)} onOpenModelsPage={p.onOpenModelsPage}
            onCatalogSynced={(items) => {
              session.set.setModelCatalog(items)
              syncModelMeta(items, session.model)
            }}
            onSelectModel={async (inp) => {
              const res = await client.saveProvider({ ...inp, ...(session.reasoningEffort && session.reasoningEffort !== "default" ? { reasoningEffort: session.reasoningEffort } : {}) })
              session.set.setConfig(res.config)
              session.applySnapshot(res.session, { syncBusy: false })
              try { localStorage.setItem("ai4j-studio-last-model", inp.model) } catch { /* ignore */ }
              syncModelMeta(session.modelCatalog, inp.model)
              showToast(t("appWave3.modelSwitched", { model: inp.model }))
            }}
          />
          {session.busy && !composer.hasComposerPayload ? (
            <button
              type="button"
              data-testid="composer-stop-btn"
              aria-label={t("composer.stop")}
              onClick={() => {
                session.flushAllStreamingToTurns()
                void client.abort()
              }}
              className="flex h-8 w-8 shrink-0 cursor-pointer items-center justify-center rounded-full border border-[var(--ai4j-danger-border)] bg-[var(--ai4j-danger-soft)] text-[var(--ai4j-danger)] shadow-[var(--ai4j-shadow-sm)] transition-colors hover:opacity-90"
              title={`${t("composer.stop")} (Esc Esc)`}
            >
              <Square className="h-3.5 w-3.5 fill-current" />
            </button>
          ) : (
            <button
              type="button"
              data-testid="composer-send-btn"
              aria-label={session.busy ? t("composer.enqueue") : t("composer.send")}
              disabled={!composer.hasComposerPayload}
              onClick={() => handleSubmitOrStage()}
              className="ai4j-interactive flex h-8 w-8 shrink-0 cursor-pointer items-center justify-center rounded-full bg-[var(--ai4j-accent)] text-[var(--ai4j-accent-fg)] shadow-[var(--ai4j-shadow-sm)] transition-colors hover:bg-[var(--ai4j-accent-hover)] disabled:bg-[var(--ai4j-surface-2)] disabled:text-[var(--ai4j-text-muted)] disabled:shadow-none"
              title={session.busy ? `${t("composer.enqueue")} (Enter)` : `${t("composer.send")} (Enter)`}
            >
              <ArrowUp className="h-4 w-4" />
            </button>
          )}
        </div>
      </div>
      {p.isMobileViewport && (
        <div data-testid="composer-integrated-controls" className="mt-2 flex items-center justify-between gap-1 border-t border-[var(--ai4j-border-subtle)]/75 pt-1.5 select-none">
          <div className="flex min-w-0 flex-wrap items-center gap-0.5">{fusedControls}</div>
          {telemetryControl && <div className="flex shrink-0 items-center">{telemetryControl}</div>}
        </div>
      )}
    </div>
  )
}

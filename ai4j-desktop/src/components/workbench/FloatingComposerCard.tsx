import { ArrowUp, Compass, Edit3, PauseCircle, PlayCircle, Square, Target, Trash2, X } from "lucide-react"
import { useRef, type Dispatch, type MutableRefObject, type SetStateAction } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import {
  ComposerContextTray,
  ComposerPlusMenu,
  FileMentionPopup,
  SlashCommandPopup,
} from "@/components/ai/ComposerParts"
import {
  InlineTokenComposer,
  type InlineComposerSnapshot,
  type InlineTokenComposerHandle,
} from "@/components/ai/InlineTokenComposer"
import { ModelConfigPopover } from "@/components/ModelConfigPopover"
import { Button } from "@/components/ui/button"
import { Popover, PopoverContent, PopoverTrigger } from "@/components/ui/popover"
import { KnowledgeMentionPopup } from "@/components/workbench/KnowledgeMentionPopup"
import { KnowledgeMountPill } from "@/components/workbench/KnowledgeMountPill"
import type { AppSessionState } from "@/hooks/useAppSessionState"
import type { useComposerController } from "@/hooks/useComposerController"
import type { useComposerKnowledgeDrop } from "@/hooks/useComposerKnowledgeDrop"
import { useImeGuard } from "@/hooks/useImeGuard"
import type { useKnowledgeState } from "@/hooks/useKnowledgeState"
import { navigatePromptHistory } from "@/lib/promptHistory"
import { findModelDescriptor } from "@/lib/trajectoryHydrator"
import { cn } from "@/lib/utils"
import { SlotListView, type UiSlotRegistry } from "@/slots/UiSlotRegistry"
import type { ActiveGoal } from "@/types"

export interface FloatingComposerCardProps {
  client: DesktopDaemonClient
  connected: boolean
  session: AppSessionState
  composer: ReturnType<typeof useComposerController>
  composerDrop: ReturnType<typeof useComposerKnowledgeDrop>
  knowledge: ReturnType<typeof useKnowledgeState>
  isEmptyLanding: boolean
  composerRef: MutableRefObject<InlineTokenComposerHandle | null>
  effortMenuOpen: boolean
  setEffortMenuOpen: Dispatch<SetStateAction<boolean>>
  slotRegistry: UiSlotRegistry
  sharedSlotProps: Record<string, unknown>
  sessionActiveGoal?: ActiveGoal | null
  goalEditing?: boolean
  goalDraft?: string
  onChangeGoalDraft?: (val: string) => void
  onStartEditGoal?: (initial: string) => void
  onCancelEditGoal?: () => void
  onSaveGoal?: () => void
  onDeleteGoal?: () => void
  onToggleGoalPause?: () => void
  onToggleGoalAutoContinue?: () => void
  onOpenWorkspaceFile: (filePath: string) => void
  onOpenSideQuestion: (text?: string) => void
  onPreviewImage: (img: { src: string; name: string; path?: string }) => void
  onTogglePlanMode: (enabled: boolean) => void
  onOpenSecretVault: () => void
  onOpenRightDockFiles: () => void
  onOpenKnowledgeWorkspace: () => void
  onDisablePlugin: (pluginId: string) => void
  onSetReasoning: (lvl: string) => void
  onOpenModelsPage: () => void
  showToast: (msg: string) => void
}

export function FloatingComposerCard(p: FloatingComposerCardProps) {
  const { t } = useTranslation()
  const fileInputRef = useRef<HTMLInputElement | null>(null)
  const navigatingHistoryRef = useRef(false)
  const goalIme = useImeGuard()
  const {
    client, connected, session, composer, composerDrop, knowledge, isEmptyLanding,
    composerRef, effortMenuOpen, setEffortMenuOpen, slotRegistry, sharedSlotProps,
    sessionActiveGoal = null, goalEditing = false, goalDraft = "", onChangeGoalDraft,
    onStartEditGoal, onCancelEditGoal, onSaveGoal, onDeleteGoal, onToggleGoalPause, onToggleGoalAutoContinue,
    onOpenWorkspaceFile, onOpenSideQuestion, onPreviewImage, onTogglePlanMode,
    onOpenSecretVault, onOpenRightDockFiles, onOpenKnowledgeWorkspace,
    onDisablePlugin, onSetReasoning, onOpenModelsPage, showToast,
  } = p
  const promptHistoryStateRef = session.refs.promptHistoryStateRef

  return (
    <div
      ref={composerDrop.composerContainerRef}
      {...composerDrop.htmlDropProps}
      className={cn(
        "relative w-full rounded-2xl border bg-[var(--ai4j-surface-elevated)] px-3.5 pt-3 pb-2.5 shadow-[0_2px_16px_rgba(15,23,42,0.05)] transition-all focus-within:border-[var(--ai4j-accent)] focus-within:ring-4 focus-within:ring-[var(--ai4j-accent-soft)] dark:shadow-none",
        composerDrop.isDragOverComposer
          ? "border-blue-500 bg-blue-50/35 ring-4 ring-blue-500/20 dark:border-blue-400 dark:bg-blue-500/10"
          : "border-zinc-200/90 dark:border-zinc-800",
      )}
    >
      {composerDrop.isDragOverComposer && (
        <div className="pointer-events-none absolute inset-0 z-30 flex items-center justify-center rounded-2xl border-2 border-dashed border-blue-400/90 bg-blue-50/75 text-[12.5px] font-medium text-blue-700 backdrop-blur-[1px] dark:border-blue-500/80 dark:bg-blue-950/70 dark:text-blue-200">
          {t("composer.dropFilesHint")}
        </div>
      )}

      {composer.slashQuery !== null && (
        <SlashCommandPopup
          query={composer.slashQuery}
          items={composer.filteredSlashCmds}
          activeIndex={Math.min(composer.popupIndex, Math.max(0, composer.filteredSlashCmds.length - 1))}
          onHoverIndex={composer.setPopupIndex}
          onPick={composer.pickSlashCommand}
        />
      )}

      {composer.atToken !== null && (
        <FileMentionPopup
          token={composer.atToken}
          files={composer.atFiles}
          mcpResources={composer.atMcpResources}
          loading={composer.atLoading}
          activeIndex={Math.min(composer.popupIndex, Math.max(0, composer.atFiles.length + composer.atMcpResources.length - 1))}
          onHoverIndex={composer.setPopupIndex}
          onPick={composer.pickMentionedFile}
        />
      )}

      {composer.hashMatch !== null && composer.hashDatasets.length > 0 && (
        <KnowledgeMentionPopup
          query={composer.hashMatch.query}
          datasets={composer.hashDatasets}
          mountedDatasetIds={knowledge.sessionMount.mountedDatasetIds}
          activeIndex={Math.min(composer.popupIndex, Math.max(0, composer.hashDatasets.length - 1))}
          onHoverIndex={composer.setPopupIndex}
          onPick={composer.pickKnowledgeDataset}
        />
      )}

      <ComposerContextTray
        selectedSkills={composer.selectedSkills}
        mentionedFiles={composer.mentionedFiles}
        quotes={composer.quotedSnippets}
        pastedTexts={composer.pastedTexts}
        attachments={composer.attachments}
        onOpenFile={onOpenWorkspaceFile}
        onRemoveSkill={(cmd) => composer.setSelectedSkills((prev) => prev.filter((item) => item.cmd !== cmd))}
        onRemoveMentionedFile={(fp) => composer.setMentionedFiles((prev) => prev.filter((item) => item !== fp))}
        onRemoveQuote={(id) => composer.setQuotedSnippets((prev) => prev.filter((q) => q.id !== id))}
        onSendQuoteToSideQuestion={(q) => {
          composer.setQuotedSnippets((prev) => prev.filter((item) => item.id !== q.id))
          onOpenSideQuestion(q.text)
        }}
        onRemovePastedText={(id) => composer.setPastedTexts((prev) => prev.filter((item) => item.id !== id))}
        onRemoveAttachment={(idx) => composer.setAttachments((prev) => prev.filter((_, i) => i !== idx))}
        onPreviewImage={(img) => onPreviewImage({ src: img.src, name: img.name, path: img.path })}
      />

      <InlineTokenComposer
        ref={composerRef}
        minRows={isEmptyLanding ? 2 : 1}
        onPaste={composer.handleComposerPaste}
        onOpenFile={onOpenWorkspaceFile}
        onSendQuoteToSideQuestion={(q) => onOpenSideQuestion(q.text)}
        onSnapshotChange={(snap: InlineComposerSnapshot) => {
          if (!navigatingHistoryRef.current) promptHistoryStateRef.current.index = -1
          composer.setInput(snap.inlineText)
          composer.setTextBeforeCaret(snap.textBeforeCaret)
          composer.setInlineTokens(snap.tokens)
        }}
        onKeyDown={(e) => {
          const atPopupLen = composer.atFiles.length + composer.atMcpResources.length
          const activePopupLen =
            composer.slashQuery !== null
              ? composer.filteredSlashCmds.length
              : composer.atToken !== null
                ? atPopupLen
                : composer.hashMatch !== null
                  ? composer.hashDatasets.length
                  : 0
          if (activePopupLen > 0) {
            if (e.key === "ArrowDown") { e.preventDefault(); composer.setPopupIndex((i) => (i + 1) % activePopupLen); return }
            if (e.key === "ArrowUp") { e.preventDefault(); composer.setPopupIndex((i) => (i - 1 + activePopupLen) % activePopupLen); return }
            if (e.key === "Escape") {
              e.preventDefault()
              composer.setAtFiles([])
              if (composer.slashQuery !== null) composerRef.current?.removeTriggerBeforeCaret("/")
              else if (composer.atToken !== null) composerRef.current?.removeTriggerBeforeCaret("@")
              else if (composer.hashMatch !== null) composerRef.current?.removeTriggerBeforeCaret("#")
              return
            }
            if (e.key === "Tab" || (e.key === "Enter" && !e.shiftKey)) {
              e.preventDefault()
              if (composer.slashQuery !== null && composer.filteredSlashCmds.length > 0) {
                composer.pickSlashCommand(composer.filteredSlashCmds[Math.min(composer.popupIndex, composer.filteredSlashCmds.length - 1)])
              } else if (composer.atToken !== null && atPopupLen > 0) {
                const clamped = Math.min(composer.popupIndex, atPopupLen - 1)
                if (clamped < composer.atFiles.length) composer.pickMentionedFile(composer.atFiles[clamped].path)
                else {
                  const res = composer.atMcpResources[clamped - composer.atFiles.length]
                  if (res) composer.pickMentionedFile(`mcp:${res.name}`)
                }
              } else if (composer.hashMatch !== null && composer.hashDatasets.length > 0) {
                composer.pickKnowledgeDataset(composer.hashDatasets[Math.min(composer.popupIndex, composer.hashDatasets.length - 1)])
              }
              return
            }
          } else if (!e.metaKey && !e.ctrlKey && !e.altKey && !e.shiftKey && (e.key === "ArrowUp" || e.key === "ArrowDown")) {
            const snap = composerRef.current?.getSnapshot()
            const hasNonEmptyContent = Boolean(snap ? !snap.isEmpty : composer.input !== "") || composer.inlineTokens.length > 0 || composer.pastedTexts.length > 0
            const nav = navigatePromptHistory(promptHistoryStateRef.current, {
              key: e.key,
              hasNonEmptyContent,
              onFirstLine: composerRef.current?.isCaretOnFirstLine() ?? true,
              onLastLine: composerRef.current?.isCaretOnLastLine() ?? true,
            })
            if (nav.handled) {
              e.preventDefault()
              if (nav.nextText !== undefined) {
                try {
                  navigatingHistoryRef.current = true
                  composer.setComposerText(nav.nextText, nav.caretPos ?? "end")
                } finally {
                  navigatingHistoryRef.current = false
                }
              }
              return
            }
          }
          if (e.key === "Enter" && !e.shiftKey) {
            e.preventDefault()
            void composer.handleSend()
          }
        }}
        placeholder={
          session.planMode
            ? t("composer.placeholderPlan")
            : session.busy
              ? t("composer.placeholderBusy")
              : isEmptyLanding
                ? t("composer.placeholderLanding")
                : t("composer.placeholderDefault")
        }
      />

      <div className="mt-2 flex items-center justify-between gap-2">
        <div className="flex shrink-0 items-center gap-1">
          <input
            ref={fileInputRef}
            type="file"
            multiple
            className="hidden"
            onChange={(e) => {
              void composer.handleFilePick(e.target.files)
              e.target.value = ""
            }}
          />

          <ComposerPlusMenu
            planMode={session.planMode}
            onAttachClick={() => fileInputRef.current?.click()}
            onTogglePlanMode={() => onTogglePlanMode(!session.planMode)}
            onOpenSecretVault={onOpenSecretVault}
            onOpenRightDock={onOpenRightDockFiles}
          />

          <KnowledgeMountPill
            datasets={knowledge.datasets}
            mount={knowledge.sessionMount}
            connected={connected}
            saving={knowledge.mountSaving}
            onToggleDataset={knowledge.toggleDatasetMount}
            onChangeMode={knowledge.setRetrievalMode}
            onOpenKnowledgeWorkspace={onOpenKnowledgeWorkspace}
          />

          {session.planMode && (
            <button
              type="button"
              onClick={() => onTogglePlanMode(false)}
              title={t("composer.planActiveTooltip")}
              className="group inline-flex h-6 shrink-0 items-center gap-1 rounded-full bg-[var(--ai4j-accent-soft)] px-2 text-[11.5px] font-medium text-[var(--ai4j-accent)] transition-colors hover:opacity-90 cursor-pointer"
            >
              <Compass className="h-3 w-3 group-hover:hidden" />
              <X className="hidden h-3 w-3 group-hover:inline" />
              <span>{t("composer.planActiveChip")}</span>
            </button>
          )}

          {(sessionActiveGoal || goalEditing) && (
            <Popover open={goalEditing ? true : undefined} onOpenChange={(o) => { if (!o && goalEditing) onCancelEditGoal?.() }}>
              <PopoverTrigger asChild>
                <button
                  type="button"
                  data-testid="session-goal-pill"
                  className={cn(
                    "inline-flex h-6 max-w-[180px] shrink-0 items-center gap-1 rounded-full border px-2 text-[11.5px] font-medium transition-colors cursor-pointer",
                    sessionActiveGoal?.status === "paused"
                      ? "border-amber-500/35 bg-amber-500/10 text-amber-700 dark:text-amber-300"
                      : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-secondary)] hover:text-[var(--ai4j-text-primary)]",
                  )}
                >
                  <Target className="h-3 w-3 shrink-0" />
                  <span className="truncate">{sessionActiveGoal?.title || t("taskGoalTray.setGoalBtn")}</span>
                  {sessionActiveGoal?.maxGoalRounds ? (
                    <span className="shrink-0 font-mono text-[10px] opacity-75">
                      R{sessionActiveGoal.roundsStarted ?? 0}/{sessionActiveGoal.maxGoalRounds}
                    </span>
                  ) : null}
                </button>
              </PopoverTrigger>
              <PopoverContent side="top" align="start" sideOffset={8} className="w-80 rounded-2xl p-3 text-[12px]">
                {goalEditing ? (
                  <div className="space-y-2">
                    <input
                      type="text"
                      autoFocus
                      value={goalDraft}
                      onChange={(e) => onChangeGoalDraft?.(e.target.value)}
                      {...goalIme.compositionProps}
                      onKeyDown={(e) => {
                        if (goalIme.shouldIgnoreKeyDown(e)) return
                        if (e.key === "Enter") onSaveGoal?.()
                        if (e.key === "Escape") onCancelEditGoal?.()
                      }}
                      placeholder={t("taskGoalTray.goalPlaceholder")}
                      className="h-8 w-full rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2.5 text-[12px] text-[var(--ai4j-text-primary)] focus:outline-none"
                    />
                    <div className="flex justify-end gap-1.5">
                      <Button size="sm" variant="ghost" onClick={onCancelEditGoal}>{t("common.cancel")}</Button>
                      <Button size="sm" variant="primary" onClick={onSaveGoal}>{t("common.save")}</Button>
                    </div>
                  </div>
                ) : sessionActiveGoal ? (
                  <div className="space-y-2">
                    <div className="flex items-start justify-between gap-2">
                      <div className="min-w-0">
                        <div className="text-[11px] font-medium text-[var(--ai4j-text-muted)]">
                          {sessionActiveGoal.status === "paused" ? t("taskGoalTray.goalPaused")
                            : sessionActiveGoal.status === "completed" ? t("taskGoalTray.goalCompleted")
                            : sessionActiveGoal.status === "blocked" ? t("taskGoalTray.goalBlocked")
                            : t("taskGoalTray.goalActive")}
                        </div>
                        <div className="mt-0.5 break-words text-[12.5px] font-medium text-[var(--ai4j-text-primary)]">{sessionActiveGoal.title}</div>
                      </div>
                      <div className="flex shrink-0 items-center gap-0.5">
                        <button type="button" onClick={() => onStartEditGoal?.(sessionActiveGoal.title)} title={t("taskGoalTray.editGoalTip")} className="rounded-md p-1 text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"><Edit3 className="h-3.5 w-3.5" /></button>
                        <button type="button" onClick={onToggleGoalPause} title={sessionActiveGoal.status === "paused" ? t("taskGoalTray.resumeGoalTip") : t("taskGoalTray.pauseGoalTip")} className="rounded-md p-1 text-[var(--ai4j-text-dim)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer">{sessionActiveGoal.status === "paused" ? <PlayCircle className="h-3.5 w-3.5" /> : <PauseCircle className="h-3.5 w-3.5" />}</button>
                        <button type="button" onClick={onDeleteGoal} title={t("taskGoalTray.deleteGoalTip")} className="rounded-md p-1 text-[var(--ai4j-text-dim)] hover:bg-rose-500/15 hover:text-rose-600 cursor-pointer"><Trash2 className="h-3.5 w-3.5" /></button>
                      </div>
                    </div>
                    <div className="flex items-center justify-between border-t border-[var(--ai4j-border-subtle)] pt-2">
                      <button
                        type="button"
                        onClick={onToggleGoalAutoContinue}
                        title={t("taskGoalTray.autoContinueTip")}
                        className={cn(
                          "rounded-full px-2 py-0.5 text-[11px] font-medium cursor-pointer",
                          sessionActiveGoal.autoContinue ? "bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]" : "bg-[var(--ai4j-surface-2)] text-[var(--ai4j-text-muted)]",
                        )}
                      >
                        {sessionActiveGoal.autoContinue ? t("taskGoalTray.autoContinueOn") : t("taskGoalTray.autoContinueOff")}
                      </button>
                      {sessionActiveGoal.maxGoalRounds && (
                        <span className="font-mono text-[11px] text-[var(--ai4j-text-dim)]">R{sessionActiveGoal.roundsStarted ?? 0}/{sessionActiveGoal.maxGoalRounds}</span>
                      )}
                    </div>
                  </div>
                ) : null}
              </PopoverContent>
            </Popover>
          )}

          <SlotListView
            registry={slotRegistry}
            slotId="composer.actions"
            props={sharedSlotProps}
            compact
            onDisablePlugin={onDisablePlugin}
          />
        </div>

        <div className="relative flex min-w-0 items-center gap-2">
          <ModelConfigPopover
            open={effortMenuOpen}
            onToggle={() => setEffortMenuOpen((v) => !v)}
            onClose={() => setEffortMenuOpen(false)}
            model={session.model}
            protocol={session.protocol}
            reasoningEffort={session.reasoningEffort}
            config={session.config}
            activeModelMeta={session.activeModelMeta}
            catalog={session.modelCatalog}
            onCatalogSynced={(items) => {
              session.set.setModelCatalog(items)
              const matched = findModelDescriptor(items, session.model)
              if (matched) session.set.setActiveModelMeta(matched)
            }}
            onSetReasoning={onSetReasoning}
            onFetchModels={(inp) => client.fetchModels(inp)}
            onSelectModel={async (inp) => {
              const res = await client.saveProvider({
                ...inp,
                ...(session.reasoningEffort && session.reasoningEffort !== "default" ? { reasoningEffort: session.reasoningEffort } : {}),
              })
              session.set.setConfig(res.config)
              session.applySnapshot(res.session, { syncBusy: false })
              try { localStorage.setItem("ai4j-studio-last-model", inp.model) } catch { /* ignore */ }
              const matched = findModelDescriptor(session.modelCatalog, inp.model)
              if (matched) session.set.setActiveModelMeta(matched)
              showToast(t("appWave3.modelSwitched", { model: inp.model }))
            }}
            onOpenModelsPage={onOpenModelsPage}
          />

          {session.busy && !composer.hasComposerPayload ? (
            <button
              type="button"
              onClick={() => {
                session.flushAllStreamingToTurns()
                void client.abort()
              }}
              className="flex h-8 w-8 shrink-0 items-center justify-center rounded-full border border-rose-500/30 bg-rose-500/12 text-rose-600 shadow-2xs transition-all hover:bg-rose-500/20 active:scale-95 dark:text-rose-400 cursor-pointer"
              title={`${t("composer.stop")} (Esc Esc)`}
            >
              <Square className="h-3.5 w-3.5 fill-current" />
            </button>
          ) : (
            <button
              type="button"
              disabled={!composer.hasComposerPayload}
              onClick={() => void composer.handleSend()}
              className="flex h-8 w-8 shrink-0 items-center justify-center rounded-full bg-[var(--ai4j-accent)] text-[var(--ai4j-accent-fg)] shadow-xs transition-all hover:bg-[var(--ai4j-accent-hover)] active:scale-95 disabled:bg-[var(--ai4j-surface-2)] disabled:text-[var(--ai4j-text-dim)] cursor-pointer"
              title={session.busy ? `${t("composer.enqueue")} (Enter)` : `${t("composer.send")} (Enter)`}
            >
              <ArrowUp className="h-4 w-4" />
            </button>
          )}
        </div>
      </div>
    </div>
  )
}

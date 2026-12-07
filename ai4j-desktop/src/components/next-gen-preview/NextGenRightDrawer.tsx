import {
  Bot,
  CheckCircle2,
  Code2,
  FileCheck2,
  Maximize2,
  ShieldCheck,
  Users,
  X,
} from "lucide-react"
import { useState } from "react"
import { useTranslation } from "react-i18next"
import { CenterMeshCard } from "@/components/center/CenterMeshCard"
import { LocalHubCard } from "@/components/control-plane/LocalHubCard"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { Switch } from "@/components/ui/switch"
import { cn } from "@/lib/utils"
import type { MeshHttpTransport } from "@/services/meshClient"
import type {
  DelegationView,
  NextGenRightTab,
  PreviewBotRecord,
  PreviewDiffFile,
  PreviewEvidenceArtifact,
  PreviewGroupChat,
} from "@/types/nextGenPreview"

interface NextGenRightDrawerProps {
  open: boolean
  width: number
  dragging: boolean
  activeTab: NextGenRightTab
  daemonClient?: MeshHttpTransport
  evidenceArtifacts: PreviewEvidenceArtifact[]
  activeEvidenceId: string | null
  diffFiles: PreviewDiffFile[]
  selectedTask: DelegationView | null
  activeBot: PreviewBotRecord | null
  activeGroup: PreviewGroupChat | null
  onSelectTab: (tab: NextGenRightTab) => void
  onSelectEvidence: (artifactId: string) => void
  onOpenFullscreenEvidence: (artifact: PreviewEvidenceArtifact) => void
  onToggleBotField: (botId: string, field: "dreamEnabled" | "feishuBound", next: boolean) => void
  onConnectLocalHub?: (hubUrl: string) => void
  onToast?: (message: string) => void
  onClose: () => void
}

export function NextGenRightDrawer({
  open,
  width,
  dragging,
  activeTab,
  daemonClient,
  evidenceArtifacts,
  activeEvidenceId,
  diffFiles,
  selectedTask,
  activeBot,
  activeGroup,
  onSelectTab,
  onSelectEvidence,
  onOpenFullscreenEvidence,
  onToggleBotField,
  onConnectLocalHub,
  onToast,
  onClose,
}: NextGenRightDrawerProps) {
  const { t } = useTranslation()
  const [taskSubTab, setTaskSubTab] = useState<"evidence" | "contract" | "exec" | "code">("evidence")
  const [selectedDiffPath, setSelectedDiffPath] = useState<string | null>(null)

  if (!open) return null

  const activeEvidence =
    evidenceArtifacts.find((a) => a.id === activeEvidenceId) ?? evidenceArtifacts[0] ?? null
  const activeDiff =
    diffFiles.find((f) => f.path === selectedDiffPath) ?? diffFiles[0] ?? null

  const tabs: Array<{ id: NextGenRightTab; label: string }> =
    activeTab === "local_hub"
      ? [{ id: "local_hub", label: t("nextGenPreview.capabilitiesV2.drawerLocalHub") }]
      : [
          { id: "evidence", label: t("nextGenPreview.drawer.evidence") },
          { id: "code", label: t("nextGenPreview.drawer.code") },
        ]
  if (activeTab !== "local_hub") {
    if (selectedTask) {
      tabs.push({ id: "task", label: t("nextGenPreview.drawer.task") })
    }
    if (activeBot) {
      tabs.push({ id: "bot", label: t("nextGenPreview.drawer.bot") })
    }
    if (activeGroup) {
      tabs.push({ id: "group", label: t("nextGenPreview.drawer.group") })
    }
  }

  return (
    <aside
      data-testid="nextgen-right-drawer"
      style={{ width }}
      className={cn(
        "flex h-full shrink-0 flex-col border-l border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]",
        !dragging && "transition-[width] duration-150",
      )}
    >
      {/* Drawer Header (Core: Evidence | Code + Context-only tabs; ZERO active-task list) */}
      <div className="flex h-11 shrink-0 items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] px-3">
        <div className="flex min-w-0 items-center gap-1 overflow-x-auto">
          {tabs.map((tab) => (
            <button
              key={tab.id}
              type="button"
              data-testid={`drawer-tab-${tab.id}`}
              onClick={() => onSelectTab(tab.id)}
              className={cn(
                "shrink-0 rounded-lg px-2.5 py-1 text-[12px] font-medium transition-colors cursor-pointer",
                activeTab === tab.id
                  ? "bg-[var(--ai4j-surface-elevated)] text-[var(--ai4j-text-primary)] shadow-[0_1px_2px_rgba(0,0,0,0.06)]"
                  : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
              )}
            >
              {tab.label}
            </button>
          ))}
        </div>
        <button
          type="button"
          data-testid="nextgen-drawer-close"
          title={t("nextGenPreview.drawer.close")}
          onClick={onClose}
          className="rounded-lg p-1 text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
        >
          <X className="h-4 w-4" />
        </button>
      </div>

      {/* Drawer Content */}
      <div className="flex min-h-0 flex-1 flex-col overflow-hidden">
        {activeTab === "evidence" && (
          <div className="flex min-h-0 flex-1 flex-col overflow-hidden">
            {evidenceArtifacts.length > 0 && (
              <div className="flex shrink-0 flex-wrap items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] px-3 py-2">
                <div className="flex flex-wrap items-center gap-1">
                  {evidenceArtifacts.map((item) => (
                    <button
                      key={item.id}
                      type="button"
                      onClick={() => onSelectEvidence(item.id)}
                      className={cn(
                        "rounded-md px-2 py-1 text-[11.5px] transition-colors cursor-pointer",
                        activeEvidence?.id === item.id
                          ? "bg-[var(--ai4j-accent-soft)] font-medium text-[var(--ai4j-accent)]"
                          : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)] hover:text-[var(--ai4j-text-primary)]",
                      )}
                    >
                      {item.badge}
                    </button>
                  ))}
                </div>
                {activeEvidence && (
                  <Button
                    size="sm"
                    variant="ghost"
                    data-testid="nextgen-evidence-fullscreen-btn"
                    onClick={() => onOpenFullscreenEvidence(activeEvidence)}
                  >
                    <Maximize2 className="h-3.5 w-3.5" />
                    <span>{t("nextGenPreview.drawer.fullscreen")}</span>
                  </Button>
                )}
              </div>
            )}

            {activeEvidence ? (
              <div className="flex min-h-0 flex-1 flex-col">
                <div className="shrink-0 border-b border-[var(--ai4j-border-subtle)] px-3.5 py-2.5">
                  <div className="flex items-center gap-2 text-[12.5px] font-semibold text-[var(--ai4j-text-primary)]">
                    <FileCheck2 className="h-3.5 w-3.5 text-emerald-500" />
                    <span className="truncate">{activeEvidence.title}</span>
                  </div>
                  <div className="mt-0.5 text-[11px] text-[var(--ai4j-text-muted)]">
                    {activeEvidence.statsSummary}
                  </div>
                </div>
                {activeEvidence.htmlContent ? (
                  <iframe
                    title={activeEvidence.title}
                    data-testid="nextgen-evidence-iframe"
                    sandbox="allow-same-origin"
                    srcDoc={activeEvidence.htmlContent}
                    className="min-h-0 w-full flex-1 border-0 bg-[var(--ai4j-surface-0)]"
                  />
                ) : (
                  <div className="p-4 text-[12.5px] text-[var(--ai4j-text-muted)]">
                    {activeEvidence.markdownContent || activeEvidence.subtitle}
                  </div>
                )}
              </div>
            ) : (
              <div className="flex flex-1 items-center justify-center p-6 text-center text-[12.5px] text-[var(--ai4j-text-muted)]">
                {t("nextGenPreview.drawer.noEvidence")}
              </div>
            )}
          </div>
        )}

        {activeTab === "code" && (
          <div className="flex min-h-0 flex-1 flex-col overflow-hidden">
            {diffFiles.length === 0 ? (
              <div className="flex flex-1 items-center justify-center p-6 text-center text-[12.5px] text-[var(--ai4j-text-muted)]">
                {t("nextGenPreview.drawer.noCode")}
              </div>
            ) : (
              <>
                <div className="shrink-0 space-y-1 border-b border-[var(--ai4j-border-subtle)] p-2.5">
                  {diffFiles.map((file) => (
                    <button
                      key={file.path}
                      type="button"
                      onClick={() => setSelectedDiffPath(file.path)}
                      className={cn(
                        "flex w-full items-center justify-between gap-2 rounded-lg px-2.5 py-1.5 text-left font-mono text-[11.5px] cursor-pointer",
                        activeDiff?.path === file.path
                          ? "bg-[var(--ai4j-surface-elevated)] text-[var(--ai4j-text-primary)]"
                          : "text-[var(--ai4j-text-muted)] hover:bg-[var(--ai4j-alpha-soft)]",
                      )}
                    >
                      <span className="flex min-w-0 items-center gap-1.5">
                        <Code2 className="h-3.5 w-3.5 shrink-0 opacity-70" />
                        <span className="truncate">{file.path.split("/").pop()}</span>
                      </span>
                      <span className="shrink-0">
                        <span className="text-emerald-500">+{file.added}</span>{" "}
                        <span className="text-rose-500">-{file.removed}</span>
                      </span>
                    </button>
                  ))}
                </div>
                {activeDiff && (
                  <div className="min-h-0 flex-1 overflow-auto p-3">
                    <div className="mb-2 truncate font-mono text-[11px] text-[var(--ai4j-text-dim)]">
                      {activeDiff.path}
                    </div>
                    <pre className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] p-3 font-mono text-[11.5px] leading-relaxed text-[var(--ai4j-text-primary)]">
                      {activeDiff.patch}
                    </pre>
                  </div>
                )}
              </>
            )}
          </div>
        )}

        {activeTab === "task" && selectedTask && (
          <div className="flex min-h-0 flex-1 flex-col overflow-hidden">
            <div className="shrink-0 space-y-2 border-b border-[var(--ai4j-border-subtle)] p-3.5">
              <div className="flex items-center justify-between gap-2">
                <span className="font-mono text-[11.5px] text-[var(--ai4j-text-dim)]">
                  {selectedTask.id}
                </span>
                <Badge variant="violet">{selectedTask.status}</Badge>
              </div>
              <div className="text-[13.5px] font-semibold text-[var(--ai4j-text-primary)]">
                {selectedTask.title}
              </div>
              <SegmentedControl<"evidence" | "contract" | "exec" | "code">
                size="sm"
                value={taskSubTab}
                onValueChange={setTaskSubTab}
                options={[
                  { value: "evidence", label: t("nextGenPreview.drawer.taskTabEvidence") },
                  { value: "contract", label: t("nextGenPreview.drawer.taskTabContract") },
                  { value: "exec", label: t("nextGenPreview.drawer.taskTabExec") },
                  { value: "code", label: t("nextGenPreview.drawer.taskTabCode") },
                ]}
              />
            </div>
            <div className="min-h-0 flex-1 overflow-y-auto px-3.5 py-3 text-[12.5px]">
              {taskSubTab === "evidence" && (
                <div className="divide-y divide-[var(--ai4j-border-subtle)]">
                  {selectedTask.evidenceArtifacts.length === 0 ? (
                    <div className="py-3 text-[var(--ai4j-text-muted)]">
                      {t("nextGenPreview.drawer.noEvidence")}
                    </div>
                  ) : (
                    selectedTask.evidenceArtifacts.map((art) => (
                      <button
                        key={art.id}
                        type="button"
                        onClick={() => {
                          onSelectEvidence(art.id)
                          onSelectTab("evidence")
                        }}
                        className="w-full px-1.5 py-3 text-left transition-colors hover:bg-[var(--ai4j-alpha-soft)] cursor-pointer"
                      >
                        <div className="flex items-center justify-between gap-2">
                          <span className="font-medium text-[var(--ai4j-text-primary)]">
                            {art.title}
                          </span>
                          <Badge variant="emerald">{art.badge}</Badge>
                        </div>
                        <div className="mt-1 text-[11.5px] text-[var(--ai4j-text-muted)]">
                          {art.statsSummary}
                        </div>
                      </button>
                    ))
                  )}
                </div>
              )}
              {taskSubTab === "contract" && (
                <div className="space-y-4 py-1">
                  <div>
                    <div className="text-[11px] font-semibold uppercase tracking-wide text-[var(--ai4j-text-dim)]">
                      Contract
                    </div>
                    <p className="mt-1.5 leading-relaxed text-[var(--ai4j-text-primary)]">
                      {selectedTask.contractSummary}
                    </p>
                  </div>
                  {selectedTask.premiseChallenge && (
                    <div className="border-l-2 border-amber-500 pl-3 py-1 text-amber-700 dark:text-amber-300">
                      {selectedTask.premiseChallenge}
                    </div>
                  )}
                </div>
              )}
              {taskSubTab === "exec" && (
                <div className="divide-y divide-[var(--ai4j-border-subtle)]">
                  <div className="flex items-baseline justify-between gap-2 py-2.5">
                    <span className="text-[var(--ai4j-text-dim)]">Accountable CEO</span>
                    <span className="font-medium text-[var(--ai4j-text-primary)]">
                      {selectedTask.accountableCeo}
                    </span>
                  </div>
                  <div className="flex items-baseline justify-between gap-2 py-2.5">
                    <span className="text-[var(--ai4j-text-dim)]">Executor</span>
                    <span className="font-medium text-[var(--ai4j-text-primary)]">
                      {selectedTask.executorIdentity}
                    </span>
                  </div>
                  <div className="flex items-baseline justify-between gap-2 py-2.5">
                    <span className="text-[var(--ai4j-text-dim)]">Runtime</span>
                    <span className="font-mono text-[11.5px] text-[var(--ai4j-text-muted)]">
                      {selectedTask.executorRuntime}
                    </span>
                  </div>
                  <div className="py-3 leading-relaxed text-[var(--ai4j-text-muted)]">
                    {selectedTask.reviewSummary}
                  </div>
                </div>
              )}
              {taskSubTab === "code" && (
                <div className="divide-y divide-[var(--ai4j-border-subtle)]">
                  {selectedTask.diffFiles.length === 0 ? (
                    <div className="py-3 text-[var(--ai4j-text-muted)]">
                      {t("nextGenPreview.drawer.noCode")}
                    </div>
                  ) : (
                    selectedTask.diffFiles.map((f) => (
                      <button
                        key={f.path}
                        type="button"
                        onClick={() => {
                          setSelectedDiffPath(f.path)
                          onSelectTab("code")
                        }}
                        className="flex w-full items-center justify-between px-1.5 py-2.5 font-mono text-[11.5px] text-[var(--ai4j-text-primary)] transition-colors hover:bg-[var(--ai4j-alpha-soft)] cursor-pointer"
                      >
                        <span className="truncate">{f.path}</span>
                        <span className="shrink-0 text-emerald-500">+{f.added}</span>
                      </button>
                    ))
                  )}
                </div>
              )}
            </div>
          </div>
        )}

        {activeTab === "bot" && activeBot && (
          <div className="min-h-0 flex-1 space-y-4 overflow-y-auto px-3.5 py-3 text-[12.5px]">
            <div className="divide-y divide-[var(--ai4j-border-subtle)]">
              <div className="flex items-center gap-2 pb-3 font-semibold text-[var(--ai4j-text-primary)]">
                <Bot className="h-4 w-4 text-[var(--ai4j-accent)]" />
                <span>{activeBot.name}</span>
              </div>
              <div className="py-2.5">
                <div className="text-[11px] text-[var(--ai4j-text-dim)]">
                  {t("nextGenPreview.bots.patrolLabel")}
                </div>
                <div className="mt-0.5 text-[var(--ai4j-text-primary)]">
                  {activeBot.patrolSchedule}
                </div>
              </div>
              <div className="flex items-center justify-between py-2.5">
                <span>{t("nextGenPreview.bots.dreamLabel")}</span>
                <Switch
                  checked={activeBot.dreamEnabled}
                  onCheckedChange={(v) => onToggleBotField(activeBot.id, "dreamEnabled", v)}
                />
              </div>
              <div className="flex items-center justify-between py-2.5">
                <span>{t("nextGenPreview.bots.feishuLabel")}</span>
                <Switch
                  checked={activeBot.feishuBound}
                  onCheckedChange={(v) => onToggleBotField(activeBot.id, "feishuBound", v)}
                />
              </div>
              <div className="py-2.5">
                <div className="text-[11px] text-[var(--ai4j-text-dim)]">
                  {t("nextGenPreview.bots.quietHoursLabel")}
                </div>
                <div className="mt-0.5 text-[var(--ai4j-text-primary)]">{activeBot.quietHours}</div>
              </div>
              <div className="py-2.5">
                <div className="text-[11px] text-[var(--ai4j-text-dim)]">
                  {t("nextGenPreview.bots.budgetLabel")}
                </div>
                <div className="mt-0.5 font-mono text-[var(--ai4j-text-primary)]">
                  ${activeBot.spentTodayUsd.toFixed(2)} / ${activeBot.dailyBudgetUsd.toFixed(2)}
                </div>
              </div>
              <div className="py-2.5">
                <div className="text-[11px] text-[var(--ai4j-text-dim)]">
                  {t("nextGenPreview.bots.trustLabel")}
                </div>
                <div className="mt-0.5 flex items-start gap-1.5 text-[var(--ai4j-text-muted)]">
                  <ShieldCheck className="mt-0.5 h-3.5 w-3.5 shrink-0 text-emerald-500" />
                  <span>{activeBot.trustSummary}</span>
                </div>
              </div>
            </div>
            <pre className="overflow-x-auto border-t border-[var(--ai4j-border-subtle)] pt-3 font-mono text-[11px] text-[var(--ai4j-text-muted)]">
              {activeBot.agentJsonPreview}
            </pre>
          </div>
        )}

        {activeTab === "group" && activeGroup && (
          <div className="min-h-0 flex-1 divide-y divide-[var(--ai4j-border-subtle)] overflow-y-auto px-3.5 py-2">
            {activeGroup.members.map((member) => (
              <div
                key={member.id}
                className="flex items-center justify-between gap-2 py-2.5 text-[12.5px]"
              >
                <div className="flex items-center gap-2">
                  {member.kind === "bot" ? (
                    <Bot className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" />
                  ) : (
                    <Users className="h-3.5 w-3.5 text-[var(--ai4j-text-dim)]" />
                  )}
                  <div>
                    <div className="font-medium text-[var(--ai4j-text-primary)]">{member.name}</div>
                    <div className="text-[11px] text-[var(--ai4j-text-dim)]">{member.role}</div>
                  </div>
                </div>
                <CheckCircle2 className="h-3.5 w-3.5 text-emerald-500" />
              </div>
            ))}
          </div>
        )}
        {activeTab === "local_hub" && (
          <div
            data-testid="nextgen-local-hub-drawer"
            className="min-h-0 flex-1 space-y-4 overflow-y-auto p-3.5"
          >
            <LocalHubCard
              transport={daemonClient}
              onConnectLocalHub={onConnectLocalHub}
              onToast={onToast}
            />
            <CenterMeshCard transport={daemonClient} onToast={onToast} />
          </div>
        )}
      </div>
    </aside>
  )
}

import { Bot, CheckCircle2, ShieldCheck, Users } from "lucide-react"
import { useState } from "react"
import { useTranslation } from "react-i18next"
import { Badge } from "@/components/ui/badge"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { Switch } from "@/components/ui/switch"
import type {
  DelegationView,
  NextGenRightTab,
  PreviewBotRecord,
  PreviewGroupChat,
} from "@/types/nextGenPreview"

export function NextGenRightTaskPane({
  task,
  onSelectEvidence,
  onSelectTab,
}: {
  task: DelegationView
  onSelectEvidence: (artifactId: string) => void
  onSelectTab: (tab: NextGenRightTab) => void
}) {
  const { t } = useTranslation()
  const [taskSubTab, setTaskSubTab] = useState<"evidence" | "contract" | "exec" | "code">("evidence")

  return (
    <div className="flex min-h-0 flex-1 flex-col overflow-hidden">
      <div className="shrink-0 space-y-2 border-b border-[var(--ai4j-border-subtle)] p-3.5">
        <div className="flex items-center justify-between gap-2">
          <span className="font-mono text-[11.5px] text-[var(--ai4j-text-dim)]">{task.id}</span>
          <Badge variant="violet">{task.status}</Badge>
        </div>
        <div className="text-[13.5px] font-semibold text-[var(--ai4j-text-primary)]">
          {task.title}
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
            {task.evidenceArtifacts.length === 0 ? (
              <div className="py-3 text-[var(--ai4j-text-muted)]">
                {t("nextGenPreview.drawer.noEvidence")}
              </div>
            ) : (
              task.evidenceArtifacts.map((art) => (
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
                    <span className="font-medium text-[var(--ai4j-text-primary)]">{art.title}</span>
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
                {task.contractSummary}
              </p>
            </div>
            {task.premiseChallenge && (
              <div className="border-l-2 border-amber-500 py-1 pl-3 text-amber-700 dark:text-amber-300">
                {task.premiseChallenge}
              </div>
            )}
          </div>
        )}
        {taskSubTab === "exec" && (
          <div className="divide-y divide-[var(--ai4j-border-subtle)]">
            <div className="flex items-baseline justify-between gap-2 py-2.5">
              <span className="text-[var(--ai4j-text-dim)]">Accountable CEO</span>
              <span className="font-medium text-[var(--ai4j-text-primary)]">
                {task.accountableCeo}
              </span>
            </div>
            <div className="flex items-baseline justify-between gap-2 py-2.5">
              <span className="text-[var(--ai4j-text-dim)]">Executor</span>
              <span className="font-medium text-[var(--ai4j-text-primary)]">
                {task.executorIdentity}
              </span>
            </div>
            <div className="flex items-baseline justify-between gap-2 py-2.5">
              <span className="text-[var(--ai4j-text-dim)]">Runtime</span>
              <span className="font-mono text-[11.5px] text-[var(--ai4j-text-muted)]">
                {task.executorRuntime}
              </span>
            </div>
            <div className="py-3 leading-relaxed text-[var(--ai4j-text-muted)]">
              {task.reviewSummary}
            </div>
          </div>
        )}
        {taskSubTab === "code" && (
          <div className="divide-y divide-[var(--ai4j-border-subtle)]">
            {task.diffFiles.length === 0 ? (
              <div className="py-3 text-[var(--ai4j-text-muted)]">
                {t("nextGenPreview.drawer.noCode")}
              </div>
            ) : (
              task.diffFiles.map((f) => (
                <button
                  key={f.path}
                  type="button"
                  onClick={() => onSelectTab("changes")}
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
  )
}

export function NextGenRightBotPane({
  bot,
  onToggleBotField,
}: {
  bot: PreviewBotRecord
  onToggleBotField: (botId: string, field: "dreamEnabled" | "feishuBound", next: boolean) => void
}) {
  const { t } = useTranslation()
  return (
    <div className="min-h-0 flex-1 space-y-4 overflow-y-auto px-3.5 py-3 text-[12.5px]">
      <div className="divide-y divide-[var(--ai4j-border-subtle)]">
        <div className="flex items-center gap-2 pb-3 font-semibold text-[var(--ai4j-text-primary)]">
          <Bot className="h-4 w-4 text-[var(--ai4j-accent)]" />
          <span>{bot.name}</span>
        </div>
        <div className="py-2.5">
          <div className="text-[11px] text-[var(--ai4j-text-dim)]">
            {t("nextGenPreview.bots.patrolLabel")}
          </div>
          <div className="mt-0.5 text-[var(--ai4j-text-primary)]">{bot.patrolSchedule}</div>
        </div>
        <div className="flex items-center justify-between py-2.5">
          <span>{t("nextGenPreview.bots.dreamLabel")}</span>
          <Switch
            checked={bot.dreamEnabled}
            onCheckedChange={(v) => onToggleBotField(bot.id, "dreamEnabled", v)}
          />
        </div>
        <div className="flex items-center justify-between py-2.5">
          <span>{t("nextGenPreview.bots.feishuLabel")}</span>
          <Switch
            checked={bot.feishuBound}
            onCheckedChange={(v) => onToggleBotField(bot.id, "feishuBound", v)}
          />
        </div>
        <div className="py-2.5">
          <div className="text-[11px] text-[var(--ai4j-text-dim)]">
            {t("nextGenPreview.bots.quietHoursLabel")}
          </div>
          <div className="mt-0.5 text-[var(--ai4j-text-primary)]">{bot.quietHours}</div>
        </div>
        <div className="py-2.5">
          <div className="text-[11px] text-[var(--ai4j-text-dim)]">
            {t("nextGenPreview.bots.budgetLabel")}
          </div>
          <div className="mt-0.5 font-mono text-[var(--ai4j-text-primary)]">
            ${bot.spentTodayUsd.toFixed(2)} / ${bot.dailyBudgetUsd.toFixed(2)}
          </div>
        </div>
        <div className="py-2.5">
          <div className="text-[11px] text-[var(--ai4j-text-dim)]">
            {t("nextGenPreview.bots.trustLabel")}
          </div>
          <div className="mt-0.5 flex items-start gap-1.5 text-[var(--ai4j-text-muted)]">
            <ShieldCheck className="mt-0.5 h-3.5 w-3.5 shrink-0 text-emerald-500" />
            <span>{bot.trustSummary}</span>
          </div>
        </div>
      </div>
      <pre className="overflow-x-auto border-t border-[var(--ai4j-border-subtle)] pt-3 font-mono text-[11px] text-[var(--ai4j-text-muted)]">
        {bot.agentJsonPreview}
      </pre>
    </div>
  )
}

export function NextGenRightGroupPane({ group }: { group: PreviewGroupChat }) {
  return (
    <div className="min-h-0 flex-1 divide-y divide-[var(--ai4j-border-subtle)] overflow-y-auto px-3.5 py-2">
      {group.members.map((member) => (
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
  )
}

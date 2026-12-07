import {
  ChevronDown,
  ChevronRight,
  Clock,
  MessageSquare,
  Moon,
  Play,
  Plus,
  Radar,
  Send,
  Shield,
  Zap,
} from "lucide-react"
import { useState } from "react"
import { useTranslation } from "react-i18next"
import { CreateScheduleModal } from "@/components/control-plane/CreateScheduleModal"
import { HarnessSystemTab } from "@/components/control-plane/HarnessSystemTabs"
import type { HarnessSubViewContext } from "@/components/control-plane/harnessShared"
import { Button } from "@/components/ui/button"
import { Switch } from "@/components/ui/switch"

type GuardianRowKey = "ambient" | "sentinel" | "dream"

export function NextGenAutomationView({ ctx }: { ctx: HarnessSubViewContext | null }) {
  const { t } = useTranslation()
  const [expanded, setExpanded] = useState<GuardianRowKey | null>(null)
  const [showFullSystem, setShowFullSystem] = useState(false)
  const [schedModalOpen, setSchedModalOpen] = useState(false)

  const toggleGuardian = (key: GuardianRowKey) =>
    setExpanded((prev) => (prev === key ? null : key))

  if (showFullSystem && ctx) {
    return (
      <div className="flex min-h-0 flex-1 flex-col overflow-hidden">
        <div className="flex shrink-0 items-center justify-between border-b border-[var(--ai4j-border-subtle)] px-6 py-2 text-[12px]">
          <button
            type="button"
            onClick={() => setShowFullSystem(false)}
            className="text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
          >
            ← {t("nextGenPreview.automation.backToCompact")}
          </button>
          <span className="text-[var(--ai4j-text-dim)]">
            {t("nextGenPreview.automation.advancedLabel")}
          </span>
        </div>
        <HarnessSystemTab ctx={ctx} />
      </div>
    )
  }

  const ambient = ctx?.overview?.ambient
  const sys1 = ambient?.systemOne
  const dream = ambient?.dream
  const schedules = ctx?.overview?.schedules ?? []
  const channels = ambient?.channels ?? []
  const quietStart = ambient?.quietHours?.startHour ?? 23
  const quietEnd = ambient?.quietHours?.endHour ?? 8
  const enabledSchedules = schedules.filter((s) => s.enabled).length

  const sentinelSummary =
    sys1?.backendUsed === "typesafe-systemone"
      ? `SystemOne (${sys1.model || "jev-latest"})`
      : sys1?.backendUsed === "llm-fallback"
        ? "LLM Fallback"
        : t("nextGenPreview.automation.sentinelRule")

  return (
    <div
      data-testid="nextgen-automation-view"
      className="min-h-0 flex-1 overflow-y-auto px-6 py-5"
    >
      <div className="mx-auto max-w-4xl space-y-6">
        {/* Header + Primary Create Action */}
        <div className="flex flex-wrap items-start justify-between gap-3">
          <div>
            <h2 className="flex items-center gap-2 text-[16px] font-semibold text-[var(--ai4j-text-primary)]">
              <Zap className="h-4 w-4 text-[var(--ai4j-accent)]" />
              <span>{t("nextGenPreview.automation.title")}</span>
            </h2>
            <p className="mt-0.5 text-[12.5px] text-[var(--ai4j-text-muted)]">
              {t("nextGenPreview.automation.subtitle")}
            </p>
          </div>
          {ctx && (
            <Button
              size="sm"
              variant="primary"
              data-testid="nextgen-new-schedule-btn"
              onClick={() => setSchedModalOpen(true)}
            >
              <Plus className="h-3.5 w-3.5" />
              <span>{t("harness.system.newSchedule")}</span>
            </Button>
          )}
        </div>

        {/* Live Pulse Typography Strip (flat hairline, zero heavy stat cards) */}
        <div
          data-testid="nextgen-automation-pulse"
          className="flex flex-wrap items-center gap-x-5 gap-y-2 border-y border-[var(--ai4j-border-subtle)] py-2.5 text-[12px] text-[var(--ai4j-text-muted)]"
        >
          <span className="inline-flex items-center gap-1.5">
            <span
              className={`h-2 w-2 rounded-full ${enabledSchedules > 0 ? "bg-emerald-500" : "bg-zinc-400"}`}
            />
            <span className="font-medium text-[var(--ai4j-text-primary)]">
              {t("nextGenPreview.automationConsole.pulseSchedules", { count: schedules.length })}
            </span>
          </span>
          <span className="inline-flex items-center gap-1.5">
            <span
              className={`h-2 w-2 rounded-full ${ambient?.enabled ? "bg-emerald-500" : "bg-zinc-400"}`}
            />
            <span>
              {ambient?.enabled
                ? t("nextGenPreview.automationConsole.pulseAmbientOn")
                : t("nextGenPreview.automationConsole.pulseAmbientOff")}
            </span>
          </span>
          <span>
            {ambient?.dreamEnabled !== false
              ? t("nextGenPreview.automationConsole.pulseDreamOn")
              : t("nextGenPreview.automationConsole.pulseDreamOff")}
          </span>
          <span>
            {t("nextGenPreview.automationConsole.pulseChannels", { count: channels.length })}
          </span>
        </div>

        {/* Section 1: Scheduled Jobs & da RPA */}
        <section className="space-y-2">
          <div className="flex items-center justify-between">
            <h3 className="flex items-center gap-1.5 text-[12.5px] font-semibold uppercase tracking-wide text-[var(--ai4j-text-dim)]">
              <Clock className="h-3.5 w-3.5" />
              <span>{t("nextGenPreview.automationConsole.sectionSchedules")}</span>
            </h3>
          </div>
          {schedules.length === 0 ? (
            <div className="flex flex-wrap items-center justify-between gap-3 border-t border-[var(--ai4j-border-subtle)] py-4 text-[12.5px] text-[var(--ai4j-text-muted)]">
              <span>{t("nextGenPreview.automationConsole.emptySchedules")}</span>
              {ctx && (
                <Button size="sm" variant="outline" onClick={() => setSchedModalOpen(true)}>
                  <Plus className="h-3.5 w-3.5" />
                  <span>{t("harness.system.newSchedule")}</span>
                </Button>
              )}
            </div>
          ) : (
            <div className="divide-y divide-[var(--ai4j-border-subtle)] border-y border-[var(--ai4j-border-subtle)]">
              {schedules.map((s) => (
                <div
                  key={s.scheduleId}
                  data-testid={`nextgen-schedule-row-${s.scheduleId}`}
                  className="flex flex-wrap items-center justify-between gap-3 py-3 text-[12.5px]"
                >
                  <div className="flex min-w-0 items-center gap-2.5">
                    <span
                      className={`h-2 w-2 shrink-0 rounded-full ${s.enabled ? "bg-emerald-500" : "bg-zinc-400"}`}
                    />
                    <div className="min-w-0">
                      <div className="truncate font-medium text-[var(--ai4j-text-primary)]">
                        {s.name}
                      </div>
                      <div className="font-mono text-[11px] text-[var(--ai4j-text-dim)]">
                        {s.cronExpression || "interval"}
                      </div>
                    </div>
                  </div>
                  {ctx && (
                    <div className="flex shrink-0 items-center gap-2">
                      <Button
                        size="sm"
                        variant="ghost"
                        onClick={() =>
                          void ctx.runAction(
                            `ng-sched-${s.scheduleId}`,
                            async () => {
                              await ctx.client.triggerHarnessSchedule(s.scheduleId)
                            },
                            t("harness.system.scheduleRunToast"),
                          )
                        }
                      >
                        <Play className="h-3 w-3" />
                        <span>{t("nextGenPreview.automationConsole.runNow")}</span>
                      </Button>
                      <Switch
                        checked={Boolean(s.enabled)}
                        onCheckedChange={(checked) =>
                          void ctx.runAction(`ng-st-${s.scheduleId}`, async () => {
                            await ctx.client.toggleHarnessSchedule(s.scheduleId, checked)
                          })
                        }
                      />
                    </div>
                  )}
                </div>
              ))}
            </div>
          )}
        </section>

        {/* Section 2: Proactive Guardians (Inline Switch + Click-to-Expand Config) */}
        <section className="space-y-2">
          <h3 className="flex items-center gap-1.5 text-[12.5px] font-semibold uppercase tracking-wide text-[var(--ai4j-text-dim)]">
            <Shield className="h-3.5 w-3.5" />
            <span>{t("nextGenPreview.automationConsole.sectionGuardian")}</span>
          </h3>
          <div className="divide-y divide-[var(--ai4j-border-subtle)] border-y border-[var(--ai4j-border-subtle)] text-[12.5px]">
            {/* Ambient Patrol */}
            <div className="py-3.5">
              <div className="flex flex-wrap items-center justify-between gap-3">
                <button
                  type="button"
                  data-testid="nextgen-auto-row-ambient"
                  onClick={() => toggleGuardian("ambient")}
                  className="flex min-w-0 flex-1 items-center gap-2 text-left cursor-pointer"
                >
                  {expanded === "ambient" ? (
                    <ChevronDown className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
                  ) : (
                    <ChevronRight className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
                  )}
                  <span className="font-medium text-[var(--ai4j-text-primary)]">
                    {t("nextGenPreview.automation.rowAmbient")}
                  </span>
                  <span className="truncate text-[11.5px] text-[var(--ai4j-text-dim)]">
                    · {quietStart}:00–{quietEnd}:00
                  </span>
                </button>
                {ctx && (
                  <Switch
                    checked={Boolean(ambient?.enabled)}
                    onCheckedChange={(checked) =>
                      void ctx.runAction("ng-ambient", async () => {
                        await ctx.client.updateAmbientConfig({ enabled: checked })
                      })
                    }
                  />
                )}
              </div>
              {expanded === "ambient" && (
                <div className="mt-2.5 ml-5 border-l-2 border-[var(--ai4j-border-subtle)] pl-3 text-[12px] text-[var(--ai4j-text-muted)]">
                  {ctx
                    ? t("nextGenPreview.automation.ambientDetail")
                    : t("nextGenPreview.automation.daemonDisconnected")}
                </div>
              )}
            </div>

            {/* SystemOne Proactive Sentinel */}
            <div className="py-3.5">
              <div className="flex flex-wrap items-center justify-between gap-3">
                <button
                  type="button"
                  data-testid="nextgen-auto-row-sentinel"
                  onClick={() => toggleGuardian("sentinel")}
                  className="flex min-w-0 flex-1 items-center gap-2 text-left cursor-pointer"
                >
                  {expanded === "sentinel" ? (
                    <ChevronDown className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
                  ) : (
                    <ChevronRight className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
                  )}
                  <Radar className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" />
                  <span className="font-medium text-[var(--ai4j-text-primary)]">
                    {t("nextGenPreview.automation.rowSentinel")}
                  </span>
                </button>
                <span className="shrink-0 font-mono text-[11.5px] text-[var(--ai4j-text-muted)]">
                  {sentinelSummary}
                </span>
              </div>
              {expanded === "sentinel" && (
                <div className="mt-2.5 ml-5 flex flex-wrap items-center justify-between gap-3 border-l-2 border-[var(--ai4j-border-subtle)] pl-3 text-[12px] text-[var(--ai4j-text-muted)]">
                  <span>
                    ticks={sys1?.totalTicks ?? 0} · alerts {sys1?.dailyAlertsUsed ?? 0}/
                    {sys1?.dailyAlertBudget ?? 12}
                  </span>
                  {ctx && (
                    <Button size="sm" variant="outline" onClick={() => setShowFullSystem(true)}>
                      {t("nextGenPreview.automation.openFullConfig")}
                    </Button>
                  )}
                </div>
              )}
            </div>

            {/* Nightly Dream & Morning Brief */}
            <div className="py-3.5">
              <div className="flex flex-wrap items-center justify-between gap-3">
                <button
                  type="button"
                  data-testid="nextgen-auto-row-dream"
                  onClick={() => toggleGuardian("dream")}
                  className="flex min-w-0 flex-1 items-center gap-2 text-left cursor-pointer"
                >
                  {expanded === "dream" ? (
                    <ChevronDown className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
                  ) : (
                    <ChevronRight className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-text-dim)]" />
                  )}
                  <Moon className="h-3.5 w-3.5 shrink-0 text-violet-500" />
                  <span className="font-medium text-[var(--ai4j-text-primary)]">
                    {t("nextGenPreview.automation.rowDream")}
                  </span>
                  <span className="truncate font-mono text-[11px] text-[var(--ai4j-text-dim)]">
                    · {dream?.totalEpisodes ?? 0} episodes
                  </span>
                </button>
                {ctx && (
                  <div className="flex shrink-0 items-center gap-2">
                    <Button
                      size="sm"
                      variant="ghost"
                      disabled={ctx.busyAction === "ng-dream"}
                      onClick={() =>
                        void ctx.runAction(
                          "ng-dream",
                          async () => {
                            await ctx.client.runDreamNow()
                          },
                          t("harness.overview.morningBriefDreamDone"),
                        )
                      }
                    >
                      {t("harness.system.dreamRunNow")}
                    </Button>
                    <Button
                      size="sm"
                      variant="ghost"
                      disabled={ctx.busyAction === "ng-brief"}
                      onClick={() =>
                        void ctx.runAction(
                          "ng-brief",
                          async () => {
                            await ctx.client.sendMorningBriefNow()
                          },
                          t("harness.overview.morningBriefSent"),
                        )
                      }
                    >
                      {t("harness.system.dreamSendBrief")}
                    </Button>
                    <Switch
                      checked={ambient?.dreamEnabled ?? true}
                      onCheckedChange={(checked) =>
                        void ctx.runAction("ng-dream-toggle", async () => {
                          await ctx.client.updateAmbientConfig({ dreamEnabled: checked })
                        })
                      }
                    />
                  </div>
                )}
              </div>
              {expanded === "dream" && (
                <div className="mt-2.5 ml-5 border-l-2 border-[var(--ai4j-border-subtle)] pl-3 font-mono text-[11.5px] text-[var(--ai4j-text-muted)]">
                  {dream?.memoryIndexPath || ".ai4j/memory/MEMORY.md"}
                </div>
              )}
            </div>
          </div>
        </section>

        {/* Section 3: IM Approval Channels */}
        <section className="space-y-2">
          <div className="flex items-center justify-between">
            <h3 className="flex items-center gap-1.5 text-[12.5px] font-semibold uppercase tracking-wide text-[var(--ai4j-text-dim)]">
              <MessageSquare className="h-3.5 w-3.5" />
              <span>{t("nextGenPreview.automationConsole.sectionChannels")}</span>
            </h3>
            {ctx && (
              <Button size="sm" variant="ghost" onClick={() => setShowFullSystem(true)}>
                <Plus className="h-3.5 w-3.5" />
                <span>{t("harness.system.addChannel")}</span>
              </Button>
            )}
          </div>
          {channels.length === 0 ? (
            <div className="border-t border-[var(--ai4j-border-subtle)] py-3.5 text-[12.5px] text-[var(--ai4j-text-muted)]">
              {t("nextGenPreview.automationConsole.emptyChannels")}
            </div>
          ) : (
            <div className="divide-y divide-[var(--ai4j-border-subtle)] border-y border-[var(--ai4j-border-subtle)] text-[12.5px]">
              {channels.map((ch) => (
                <div key={ch.id} className="flex items-center justify-between gap-3 py-3">
                  <div className="flex items-center gap-2">
                    <span className="h-2 w-2 rounded-full bg-emerald-500" />
                    <span className="font-medium text-[var(--ai4j-text-primary)]">
                      {ch.displayName}
                    </span>
                    <span className="font-mono text-[11px] text-[var(--ai4j-text-dim)]">
                      {ch.type.toUpperCase()}
                    </span>
                  </div>
                  {ctx && (
                    <Button
                      size="sm"
                      variant="ghost"
                      onClick={() =>
                        void ctx.runAction(
                          `ng-ch-${ch.id}`,
                          async () => {
                            await ctx.client.testAmbientChannel(ch.id)
                          },
                          t("harness.system.channelTestToast"),
                        )
                      }
                    >
                      <Send className="h-3 w-3" />
                      <span>{t("harness.system.channelTestBtn")}</span>
                    </Button>
                  )}
                </div>
              ))}
            </div>
          )}
        </section>

        {ctx && (
          <div className="flex items-center justify-between pt-1 text-[12px] text-[var(--ai4j-text-muted)]">
            <span>{t("nextGenPreview.automation.advancedHint")}</span>
            <button
              type="button"
              data-testid="nextgen-open-full-system-btn"
              onClick={() => setShowFullSystem(true)}
              className="inline-flex items-center gap-0.5 font-medium text-[var(--ai4j-accent)] hover:underline cursor-pointer"
            >
              <span>{t("nextGenPreview.automation.openFullConfig")}</span>
              <ChevronRight className="h-3.5 w-3.5" />
            </button>
          </div>
        )}
      </div>

      {ctx && (
        <CreateScheduleModal open={schedModalOpen} onOpenChange={setSchedModalOpen} ctx={ctx} />
      )}
    </div>
  )
}

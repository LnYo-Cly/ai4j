import { ChevronDown, ChevronRight, Play, Plus, Send } from "lucide-react"
import { useState } from "react"
import { useTranslation } from "react-i18next"
import { CreateScheduleModal } from "@/components/control-plane/CreateScheduleModal"
import { HarnessSystemTab } from "@/components/control-plane/HarnessSystemTabs"
import type { HarnessSubViewContext } from "@/components/control-plane/harnessShared"
import { Button } from "@/components/ui/button"
import { Switch } from "@/components/ui/switch"

type AutoSectionKey = "ambient" | "sentinel" | "dream" | "schedules" | "channels"

export function NextGenAutomationView({ ctx }: { ctx: HarnessSubViewContext | null }) {
  const { t } = useTranslation()
  const [expanded, setExpanded] = useState<AutoSectionKey | null>(null)
  const [showFullSystem, setShowFullSystem] = useState(false)
  const [schedModalOpen, setSchedModalOpen] = useState(false)

  const toggleSection = (key: AutoSectionKey) =>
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

  const rows: Array<{ key: AutoSectionKey; title: string; summary: string }> = [
    {
      key: "ambient",
      title: t("nextGenPreview.automation.rowAmbient"),
      summary: ambient?.enabled
        ? `${t("nextGenPreview.automation.stateOn")} · ${quietStart}:00–${quietEnd}:00`
        : t("nextGenPreview.automation.stateOff"),
    },
    {
      key: "sentinel",
      title: t("nextGenPreview.automation.rowSentinel"),
      summary:
        sys1?.backendUsed === "typesafe-systemone"
          ? `SystemOne (${sys1.model || "jev-latest"})`
          : sys1?.backendUsed === "llm-fallback"
            ? "LLM Fallback"
            : t("nextGenPreview.automation.sentinelRule"),
    },
    {
      key: "dream",
      title: t("nextGenPreview.automation.rowDream"),
      summary:
        ambient?.dreamEnabled !== false
          ? `${t("nextGenPreview.automation.stateOn")} · ${dream?.totalEpisodes ?? 0} episodes`
          : t("nextGenPreview.automation.stateOff"),
    },
    {
      key: "schedules",
      title: t("nextGenPreview.automation.rowSchedules"),
      summary: t("nextGenPreview.automation.countTasks", { count: schedules.length }),
    },
    {
      key: "channels",
      title: t("nextGenPreview.automation.rowChannels"),
      summary:
        channels.length > 0
          ? t("nextGenPreview.automation.countConnected", { count: channels.length })
          : t("nextGenPreview.automation.stateUnconfigured"),
    },
  ]

  return (
    <div
      data-testid="nextgen-automation-view"
      className="min-h-0 flex-1 overflow-y-auto px-6 py-5"
    >
      <div className="mx-auto max-w-3xl space-y-5">
        <div>
          <h3 className="text-[14px] font-semibold text-[var(--ai4j-text-primary)]">
            {t("nextGenPreview.automation.title")}
          </h3>
          <p className="mt-0.5 text-[12px] text-[var(--ai4j-text-muted)]">
            {t("nextGenPreview.automation.subtitle")}
          </p>
        </div>

        <div className="divide-y divide-[var(--ai4j-border-subtle)] border-y border-[var(--ai4j-border-subtle)] text-[12.5px]">
          {rows.map((row) => {
            const isOpen = expanded === row.key
            return (
              <div key={row.key} className="py-3.5">
                <button
                  type="button"
                  data-testid={`nextgen-auto-row-${row.key}`}
                  onClick={() => toggleSection(row.key)}
                  className="flex w-full items-center justify-between gap-3 text-left cursor-pointer"
                >
                  <span className="font-medium text-[var(--ai4j-text-primary)]">{row.title}</span>
                  <span className="inline-flex shrink-0 items-center gap-1.5 text-[12px] text-[var(--ai4j-text-muted)]">
                    <span>{row.summary}</span>
                    {isOpen ? (
                      <ChevronDown className="h-3.5 w-3.5" />
                    ) : (
                      <ChevronRight className="h-3.5 w-3.5" />
                    )}
                  </span>
                </button>

                {isOpen && (
                  <div className="mt-3 border-l-2 border-[var(--ai4j-border-subtle)] pl-3.5 text-[12px] text-[var(--ai4j-text-muted)]">
                    {!ctx ? (
                      <div>{t("nextGenPreview.automation.daemonDisconnected")}</div>
                    ) : row.key === "ambient" ? (
                      <div className="flex flex-wrap items-center justify-between gap-3">
                        <span>{t("nextGenPreview.automation.ambientDetail")}</span>
                        <Switch
                          checked={Boolean(ambient?.enabled)}
                          onCheckedChange={(checked) =>
                            void ctx.runAction("ng-ambient", async () => {
                              await ctx.client.updateAmbientConfig({ enabled: checked })
                            })
                          }
                        />
                      </div>
                    ) : row.key === "sentinel" ? (
                      <div className="flex flex-wrap items-center justify-between gap-3">
                        <span>
                          ticks={sys1?.totalTicks ?? 0} · alerts {sys1?.dailyAlertsUsed ?? 0}/
                          {sys1?.dailyAlertBudget ?? 12}
                        </span>
                        <Button size="sm" variant="outline" onClick={() => setShowFullSystem(true)}>
                          {t("nextGenPreview.automation.openFullConfig")}
                        </Button>
                      </div>
                    ) : row.key === "dream" ? (
                      <div className="flex flex-wrap items-center justify-between gap-3">
                        <span>{dream?.memoryIndexPath || ".ai4j/memory/MEMORY.md"}</span>
                        <div className="flex flex-wrap items-center gap-2">
                          <Button
                            size="sm"
                            variant="outline"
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
                            variant="outline"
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
                      </div>
                    ) : row.key === "schedules" ? (
                      <div className="space-y-2.5">
                        {schedules.length > 0 && (
                          <div className="divide-y divide-[var(--ai4j-border-subtle)]">
                            {schedules.map((s) => (
                              <div
                                key={s.scheduleId}
                                className="flex items-center justify-between gap-2 py-2"
                              >
                                <span className="truncate font-medium text-[var(--ai4j-text-primary)]">
                                  {s.name}{" "}
                                  <span className="font-mono text-[11px] font-normal text-[var(--ai4j-text-dim)]">
                                    {s.cronExpression || "interval"}
                                  </span>
                                </span>
                                <div className="flex items-center gap-2">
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
                              </div>
                            ))}
                          </div>
                        )}
                        <Button size="sm" variant="outline" onClick={() => setSchedModalOpen(true)}>
                          <Plus className="h-3.5 w-3.5" />
                          <span>{t("harness.system.newSchedule")}</span>
                        </Button>
                      </div>
                    ) : (
                      <div className="space-y-2.5">
                        {channels.map((ch) => (
                          <div
                            key={ch.id}
                            className="flex items-center justify-between gap-2 py-1"
                          >
                            <span className="font-medium text-[var(--ai4j-text-primary)]">
                              {ch.displayName} ({ch.type.toUpperCase()})
                            </span>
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
                          </div>
                        ))}
                        <Button size="sm" variant="outline" onClick={() => setShowFullSystem(true)}>
                          <Plus className="h-3.5 w-3.5" />
                          <span>{t("harness.system.addChannel")}</span>
                        </Button>
                      </div>
                    )}
                  </div>
                )}
              </div>
            )
          })}
        </div>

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

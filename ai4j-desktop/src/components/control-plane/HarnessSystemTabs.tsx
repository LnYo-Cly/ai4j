import {
  Bell, Brain, Clock, Compass, Globe, Loader2, Moon, Package, Play,
  Plus, Radar, Send, Server, ShieldCheck, Trash2,
} from "lucide-react"
import { useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { createScheduleAutomationClientFromDaemon } from "@/api/scheduleAutomationClient"
import { MarkdownRenderer } from "@/components/ai/MarkdownRenderer"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { SelectMenu } from "@/components/ui/select-menu"
import { Switch } from "@/components/ui/switch"
import { resolveScheduleReportPath, resolveScheduleStability, type DaScheduleStability } from "@/lib/daScheduleMeta"
import { cn, formatRelativeTime } from "@/lib/utils"
import type { HarnessInspectResponse } from "@/types"
import { CompactModal, CopyButton, EmptyState, FieldRow, PageShell, SearchField, SectionCard } from "./controlPlanePrimitives"
import { CreateScheduleModal } from "./CreateScheduleModal"
import { CrossChannelEscalationPanel } from "./CrossChannelEscalationPanel"
import { DecisionsProvidersPanel, formatSentinelBackendBadge } from "./DecisionsProvidersPanel"
import { formatProfileChip, formatVerticalLabel, healthDot, type HarnessSubViewContext } from "./harnessShared"

const INIT_CHAN = { type: "feishu" as "feishu" | "dingtalk" | "telegram" | "webhook", name: "", webhookUrl: "", secret: "", botToken: "", chatId: "" }
const STABILITY_TONE: Record<DaScheduleStability, "emerald" | "amber" | "rose"> = { stable_pass: "emerald", flaky: "amber", stable_fail: "rose" }
const INTERVAL_OPTS = [{ value: "30", label: "30s" }, { value: "60", label: "60s" }, { value: "300", label: "5m" }, { value: "900", label: "15m" }]
const CHANNEL_TYPE_OPTS = [{ value: "feishu", label: "Feishu / Lark" }, { value: "dingtalk", label: "DingTalk" }, { value: "telegram", label: "Telegram" }, { value: "webhook", label: "Generic Webhook" }]

/** Presets & Domains */
export function HarnessPresetsTab({ ctx }: { ctx: HarnessSubViewContext }) {
  const { t } = useTranslation()
  const { overview, client, onSwitchToHarnessChat } = ctx
  const presets = overview?.presets ?? []
  const verticals = overview?.verticalCatalog ?? []
  const [mode, setMode] = useState<"presets" | "verticals">("presets")
  const [presetQuery, setPresetQuery] = useState("")
  const [selectedPresetId, setSelectedPresetId] = useState<string | null>(presets[0]?.id ?? null)
  const [inspected, setInspected] = useState<HarnessInspectResponse | null>(null)
  const [loading, setLoading] = useState(false)
  const [activeTplIdx, setActiveTplIdx] = useState(0)

  const filteredPresets = useMemo(() => {
    const q = presetQuery.trim().toLowerCase()
    return q ? presets.filter((p) => `${p.title} ${p.id} ${p.description || ""}`.toLowerCase().includes(q)) : presets
  }, [presets, presetQuery])

  const selectedPreset = useMemo(
    () => filteredPresets.find((p) => p.id === selectedPresetId) ?? presets.find((p) => p.id === selectedPresetId) ?? filteredPresets[0] ?? null,
    [filteredPresets, presets, selectedPresetId],
  )

  useEffect(() => {
    if (mode !== "presets" || !selectedPreset?.id) {
      setInspected(null)
      return
    }
    let cancelled = false
    setLoading(true)
    setActiveTplIdx(0)
    void client.inspectHarnessEntity("preset", selectedPreset.id)
      .then((res) => { if (!cancelled) setInspected(res) })
      .catch(() => { if (!cancelled) setInspected(null) })
      .finally(() => { if (!cancelled) setLoading(false) })
    return () => { cancelled = true }
  }, [client, mode, selectedPreset?.id])

  const activeTemplate = inspected?.templates?.[activeTplIdx] ?? null

  return (
    <div className="flex min-h-0 flex-1 flex-col overflow-hidden">
      <div className="flex shrink-0 items-center justify-between border-b border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-6 py-2.5">
        <SegmentedControl size="sm" value={mode} onValueChange={setMode} options={[
          { value: "presets", label: t("harness.system.presetsTab"), icon: Package, count: presets.length },
          { value: "verticals", label: t("harness.system.verticalsTab"), icon: Compass, count: verticals.length },
        ]} />
        <Button size="sm" variant="outline" onClick={() => onSwitchToHarnessChat(t(mode === "presets" ? "harness.prompts.newPreset" : "harness.prompts.extendVertical"))}>
          <Plus className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" />
          <span>{t(mode === "presets" ? "harness.system.newPreset" : "harness.system.extendDomain")}</span>
        </Button>
      </div>

      {mode === "presets" ? (
        <div className="flex min-h-0 flex-1 overflow-hidden">
          <div className="flex w-[256px] shrink-0 flex-col border-r border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)]">
            <div className="border-b border-[var(--ai4j-border-subtle)] p-2.5">
              <SearchField value={presetQuery} onChange={setPresetQuery} placeholder={t("harness.system.searchPresetPlaceholder")} clearLabel={t("common.clearSearch")} />
            </div>
            <div className="min-h-0 flex-1 divide-y divide-[var(--ai4j-border-subtle)] overflow-y-auto">
              {filteredPresets.length === 0 ? (
                <EmptyState compact title={t(presets.length === 0 ? "harness.system.noPresets" : "harness.system.noMatchingPresets")} />
              ) : filteredPresets.map((pr) => (
                <button key={pr.id} type="button" onClick={() => setSelectedPresetId(pr.id)} className={cn("w-full cursor-pointer  px-3.5 py-2.5 text-left transition-colors", selectedPreset?.id === pr.id ? "border-l-blue-500 bg-blue-500/10" : "border-l-transparent hover:bg-[var(--ai4j-surface-elevated)]")}>
                  <div className="flex items-center justify-between gap-2">
                    <span className="truncate text-[12px] font-medium text-[var(--ai4j-text-primary)]">{pr.title}</span>
                    <span className="shrink-0 font-mono text-[12px] text-[var(--ai4j-text-dim)]">v{pr.version}</span>
                  </div>
                  <div className="mt-1 flex items-center gap-1.5 font-mono text-[12px] text-[var(--ai4j-text-dim)]">
                    <span className="truncate">{pr.id}</span>
                    <span>{t(pr.kind === "process-action" ? "harness.system.kindAction" : "harness.system.kindTemplate")}</span>
                  </div>
                </button>
              ))}
            </div>
          </div>

          <div className="min-w-0 flex-1 overflow-y-auto px-7 py-6">
            {selectedPreset ? (
              <div className="mx-auto max-w-3xl space-y-5">
                <div className="flex items-start justify-between gap-3">
                  <div className="min-w-0 flex-1">
                    <div className="flex flex-wrap items-center gap-2">
                      <h2 className="truncate text-[16px] font-semibold text-[var(--ai4j-text-primary)]">{inspected?.title || selectedPreset.title}</h2>
                      <Badge variant="violet">{t((inspected?.presetKind || selectedPreset.kind) === "process-action" ? "harness.system.kindAction" : "harness.system.kindTemplate")}</Badge>
                      <span className="font-mono text-[12px] text-[var(--ai4j-text-dim)]">v{inspected?.version || selectedPreset.version}</span>
                    </div>
                    <div className="mt-1 truncate font-mono text-[12px] text-[var(--ai4j-text-dim)]">
                      {selectedPreset.id} {inspected?.verticalId || selectedPreset.verticalId}
                      {inspected?.outputShape || selectedPreset.outputShape ? ` ${inspected?.outputShape || selectedPreset.outputShape}` : ""}
                    </div>
                  </div>
                  <Button size="sm" variant="outline" className="shrink-0" onClick={() => onSwitchToHarnessChat(t("harness.prompts.applyPreset", { id: selectedPreset.id, title: selectedPreset.title }))}>
                    <Play className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" /><span>{t("harness.system.applyPreset")}</span>
                  </Button>
                </div>
                {(inspected?.description || selectedPreset.description) && <p className="text-[14px] leading-relaxed text-[var(--ai4j-text-secondary)]">{inspected?.description || selectedPreset.description}</p>}
                {loading ? (
                  <div className="flex items-center gap-2 py-4 text-[12px] text-[var(--ai4j-text-dim)]"><Loader2 className="h-4 w-4 animate-spin" /><span>{t("harness.system.loadingPreset")}</span></div>
                ) : (
                  <>
                    {inspected?.profiles && inspected.profiles.length > 0 && (
                      <div className="flex flex-wrap items-center gap-1.5">
                        <span className="text-[12px] text-[var(--ai4j-text-dim)]">{t("harness.system.profilesLabel")}</span>
                        {inspected.profiles.map((pf) => <Badge key={pf} variant="outline">{formatProfileChip(pf)}</Badge>)}
                      </div>
                    )}
                    {inspected?.templates && inspected.templates.length > 0 && (
                      <div className="space-y-2.5">
                        <div className="flex flex-wrap items-center justify-between gap-2">
                          <div className="flex flex-wrap gap-1.5">
                            {inspected.templates.map((tpl, idx) => (
                              <button key={tpl.name + idx} type="button" onClick={() => setActiveTplIdx(idx)} className={cn("cursor-pointer rounded-lg border px-2.5 py-1 font-mono text-[12px]", activeTplIdx === idx ? "border-blue-500 bg-blue-500/12 font-medium text-blue-700 dark:text-blue-300" : "border-[var(--ai4j-border-default)] text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-alpha-soft)]")}>{tpl.name}</button>
                            ))}
                          </div>
                          {activeTemplate?.content && <CopyButton text={activeTemplate.content} label={t("harness.system.copyTemplate")} copiedLabel={t("common.copied")} />}
                        </div>
                        {activeTemplate?.content && (
                          <div className="min-w-0 overflow-x-auto rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] p-4 text-[12px]">
                            <div className="min-w-0 break-words [&_h1]:mt-0 [&_h1]:mb-2 [&_h1]:text-[15.5px] [&_h1]:font-semibold [&_h2]:mt-4 [&_h2]:mb-1.5 [&_h2]:text-[14px] [&_h2]:font-semibold [&_p]:my-1.5 [&_p]:text-[12px] [&_p]:leading-6 [&_li]:text-[12px] [&_code]:text-[12px]">
                              <MarkdownRenderer content={activeTemplate.content} />
                            </div>
                          </div>
                        )}
                      </div>
                    )}
                  </>
                )}
              </div>
            ) : <EmptyState className="h-full" title={t("harness.system.selectPresetHint")} />}
          </div>
        </div>
      ) : (
        <PageShell maxWidth="4xl" innerClassName="space-y-2.5">
          {verticals.map((v) => (
            <div key={v.id} className="flex flex-wrap items-center justify-between gap-3 rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] px-5 py-4 text-[12px]">
              <div className="flex flex-wrap items-center gap-2">
                <Compass className="h-4 w-4 text-[var(--ai4j-text-muted)]" />
                <span className="font-semibold text-[var(--ai4j-text-primary)]">{formatVerticalLabel(v.id)}</span>
                <span className="rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 font-mono text-[12px] text-[var(--ai4j-text-muted)]">{v.id}</span>
                {v.version && <span className="font-mono text-[12px] text-[var(--ai4j-text-dim)]">v{v.version}</span>}
                {v.isDefault && <Badge variant="emerald">{t("harness.system.defaultDomain")}</Badge>}
              </div>
              <Button size="sm" variant="outline" onClick={() => onSwitchToHarnessChat(t("harness.prompts.extendDomainSpec", { id: v.id }))}>{t("harness.system.extendSpec")}</Button>
            </div>
          ))}
        </PageShell>
      )}
    </div>
  )
}

/** Nodes & System */
export function HarnessSystemTab({ ctx }: { ctx: HarnessSubViewContext }) {
  const { t } = useTranslation()
  const { overview, activeNodeId, client, busyAction, runAction, onSwitchNode, onOpenNodeModal } = ctx
  const isStrict = overview?.closeoutSettings?.profile === "strict"
  const ambient = overview?.ambient
  const schedules = overview?.schedules ?? []
  const channels = ambient?.channels ?? []
  const sys1 = ambient?.systemOne
  const sentinelBadge = formatSentinelBackendBadge(sys1, t)
  const dream = ambient?.dream
  const ambientEnabled = Boolean(ambient?.enabled)

  const [schedModalOpen, setSchedModalOpen] = useState(false)
  const automationClient = useMemo(() => createScheduleAutomationClientFromDaemon(client), [client])
  const [chanModalOpen, setChanModalOpen] = useState(false)
  const [chan, setChan] = useState(INIT_CHAN)
  const [sys1ModalOpen, setSys1ModalOpen] = useState(false)
  const [sys1Form, setSys1Form] = useState({ host: sys1?.apiHost || "https://api.typesafe.ai/", key: "", model: sys1?.model || "jev-latest" })
  const patchChan = (p: Partial<typeof INIT_CHAN>) => setChan((prev) => ({ ...prev, ...p }))
  const patchSys1 = (p: Partial<typeof sys1Form>) => setSys1Form((prev) => ({ ...prev, ...p }))
  const act = (key: string, fn: () => Promise<unknown>, toast?: string) => void runAction(key, async () => { await fn() }, toast)
  const updateAmbient = (key: string, patch: Parameters<typeof client.updateAmbientConfig>[0], toast?: string) => act(key, () => client.updateAmbientConfig(patch), toast)

  const openSys1Modal = () => {
    setSys1Form({ host: sys1?.apiHost || "https://api.typesafe.ai/", key: "", model: sys1?.model || "jev-latest" })
    setSys1ModalOpen(true)
  }
  const saveChannel = () =>
    act("ch-save", async () => {
      await client.saveAmbientChannel({
        type: chan.type, displayName: chan.name.trim() || chan.type.toUpperCase(), enabled: true,
        webhookUrl: chan.webhookUrl.trim() || undefined, webhookSecret: chan.secret.trim() || undefined,
        botToken: chan.botToken.trim() || undefined, defaultChatId: chan.chatId.trim() || undefined,
      })
      setChan({ ...INIT_CHAN, type: chan.type })
      setChanModalOpen(false)
    }, t("harness.system.channelSavedToast"))
  const saveSys1 = () =>
    act("sys1-save", async () => {
      await client.updateAmbientConfig({
        systemOne: { enabled: true, apiHost: sys1Form.host.trim() || "https://api.typesafe.ai/", apiKey: sys1Form.key.trim() || undefined, model: sys1Form.model.trim() || "jev-latest" },
      })
      setSys1ModalOpen(false)
    }, t("harness.system.ambientUpdatedToast"))

  return (
    <PageShell maxWidth="4xl" innerClassName="space-y-6">
      <SectionCard divide title={t("harness.system.workspacePolicyTitle")}>
        <FieldRow horizontal label={t("harness.system.ledgerSource")} description={<span className="font-mono text-[12px]" title={overview?.scopeKey}>{`${t("harness.builtinLedger")} ${overview?.scopeKey || "-"}`}</span>}><span /></FieldRow>
        <FieldRow horizontal label={<span className="inline-flex items-center gap-1.5"><ShieldCheck className="h-4 w-4 text-[var(--ai4j-text-muted)]" />{t("harness.system.closeoutPolicy")}</span>} description={t("harness.system.closeoutPolicyDesc")}>
          <SegmentedControl<"standard" | "strict">
            size="sm" value={isStrict ? "strict" : "standard"} className="shrink-0"
            onValueChange={(next) => { if ((next === "standard") === isStrict) act(`profile-${next}`, () => client.updateCloseoutSettings({ profile: next }), t(next === "standard" ? "harness.system.policySwitchedStd" : "harness.system.policySwitchedStrict")) }}
            options={[{ value: "standard", label: t("harness.system.policyStandardLabel") }, { value: "strict", label: t("harness.system.policyStrictLabel") }]}
          />
        </FieldRow>
      </SectionCard>

      <SectionCard
        divide title={t("harness.system.ambientTitle")} icon={<Moon className="h-4 w-4 text-[var(--ai4j-text-muted)]" />}
        badge={<Badge variant={!ambientEnabled ? "outline" : ambient?.quietNow ? "amber" : "emerald"}>{t(!ambientEnabled ? "harness.system.ambientStatePaused" : ambient?.quietNow ? "harness.system.ambientStateQuiet" : "harness.system.ambientStateActive")}</Badge>}
        actions={<Button size="sm" variant="outline" disabled={busyAction === "ambient-tick"} onClick={() => act("ambient-tick", () => client.triggerAmbientTick(), t("harness.system.ambientTickDone"))}>{busyAction === "ambient-tick" ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Play className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" />}<span>{t("harness.system.ambientRunTick")}</span></Button>}
      >
        <FieldRow horizontal label={t("harness.system.ambientToggle")} description={t("harness.system.ambientToggleDesc")}>
          <div className="w-28"><SelectMenu size="sm" value={String(ambient?.heartbeatIntervalSeconds ?? 60)} onValueChange={(val) => updateAmbient("ambient-interval", { heartbeatIntervalSeconds: Number(val) }, t("harness.system.ambientUpdatedToast"))} options={INTERVAL_OPTS} /></div>
          <Switch checked={ambientEnabled} aria-label={t("harness.system.ambientToggle")} onCheckedChange={(enabled) => updateAmbient("ambient-enable", { enabled }, t("harness.system.ambientUpdatedToast"))} />
        </FieldRow>
        <FieldRow horizontal label={t("harness.system.ambientQuietHoursLabel")} description={t("harness.system.ambientQuietHoursDesc")}>
          <div className="inline-flex items-center gap-1.5 rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-2.5 py-1 font-mono text-[12px] text-[var(--ai4j-text-secondary)]">
            <input type="number" min={0} max={23} value={ambient?.quietHours?.startHour ?? 23} aria-label="Quiet start hour" onChange={(e) => updateAmbient("ambient-qh-start", { quietHours: { startHour: Math.max(0, Math.min(23, Number(e.target.value) || 0)) } })} className="w-8 bg-transparent text-center outline-none" />
            <span className="text-[var(--ai4j-text-dim)]">:00 –</span>
            <input type="number" min={0} max={23} value={ambient?.quietHours?.endHour ?? 8} aria-label="Quiet end hour" onChange={(e) => updateAmbient("ambient-qh-end", { quietHours: { endHour: Math.max(0, Math.min(23, Number(e.target.value) || 0)) } })} className="w-8 bg-transparent text-center outline-none" />
            <span className="text-[var(--ai4j-text-dim)]">:00</span>
          </div>
          <label className="inline-flex items-center gap-1.5 text-[12px] text-[var(--ai4j-text-muted)]">
            <span>{t("harness.system.ambientBypassCritical")}</span>
            <Switch checked={ambient?.quietHours?.bypassForCritical ?? true} onCheckedChange={(bypassForCritical) => updateAmbient("ambient-qh-bypass", { quietHours: { bypassForCritical } })} />
          </label>
          <Switch checked={ambient?.quietHours?.enabled ?? true} aria-label={t("harness.system.ambientQuietHoursLabel")} onCheckedChange={(enabled) => updateAmbient("ambient-qh-toggle", { quietHours: { enabled } })} />
        </FieldRow>
        {ambient?.lastSummary && (
          <div className="flex flex-wrap items-center justify-between gap-2 bg-[var(--ai4j-surface-1)] px-5 py-2.5 text-[12px] text-[var(--ai4j-text-muted)]">
            <span className="truncate font-mono">{ambient.lastSummary}</span>
            {ambient.lastTickAtEpochMs ? <span className="shrink-0 font-mono text-[12px] text-[var(--ai4j-text-dim)]">{formatRelativeTime(ambient.lastTickAtEpochMs)}</span> : null}
          </div>
        )}
        <FieldRow
          horizontal
          label={<span className="inline-flex flex-wrap items-center gap-2"><Radar className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" /><span>{t("harness.system.sentinelTitle")}</span><Badge data-testid="sentinel-backend-badge" variant={sentinelBadge.variant}>{sentinelBadge.label}</Badge></span>}
          description={<span className="font-mono text-[12px]">ticks={sys1?.totalTicks ?? 0} alerts {sys1?.dailyAlertsUsed ?? 0}/{sys1?.dailyAlertBudget ?? 12}</span>}
        >
          <Button size="sm" variant="outline" onClick={openSys1Modal}>{t("harness.system.sentinelConfigure")}</Button>
        </FieldRow>
        <FieldRow
          horizontal
          label={<span className="inline-flex flex-wrap items-center gap-2"><Brain className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" /><span>{t("harness.system.dreamTitle")}</span><Badge variant="violet">{dream?.memoryIndexPath || ".ai4j/memory/MEMORY.md"}</Badge></span>}
          description={<div><div>{t("harness.system.dreamToggleDesc")}</div><div className="mt-1 font-mono text-[12px]">episodes={dream?.totalEpisodes ?? 0} pending={dream?.pendingEpisodes ?? 0} quarantined={dream?.quarantinedCount ?? 0} proposals={dream?.pendingProposalCount ?? 0}</div></div>}
        >
          <Button size="sm" variant="outline" disabled={busyAction === "sys-run-dream"} onClick={() => act("sys-run-dream", () => client.runDreamNow(), t("harness.overview.morningBriefDreamDone"))}>{t("harness.system.dreamRunNow")}</Button>
          <Button size="sm" variant="outline" disabled={busyAction === "sys-send-brief"} onClick={() => act("sys-send-brief", () => client.sendMorningBriefNow(), t("harness.overview.morningBriefSent"))}>{t("harness.system.dreamSendBrief")}</Button>
          <Switch checked={ambient?.dreamEnabled ?? true} aria-label={t("harness.system.dreamToggleLabel")} onCheckedChange={(dreamEnabled) => updateAmbient("dream-toggle", { dreamEnabled }, t("harness.system.ambientUpdatedToast"))} />
        </FieldRow>
      </SectionCard>

      <DecisionsProvidersPanel ctx={ctx} />

      <SectionCard divide title={t("harness.system.schedulesTitle")} count={schedules.length > 0 ? schedules.length : undefined} icon={<Clock className="h-4 w-4 text-[var(--ai4j-text-dim)]" />} actions={<Button size="sm" variant="outline" onClick={() => setSchedModalOpen(true)}><Plus className="h-3.5 w-3.5" /><span>{t("harness.system.newSchedule")}</span></Button>}>
        {schedules.length === 0 ? <EmptyState compact title={t("harness.system.noSchedules")} /> : schedules.map((s) => {
          const isRpaDa = s.metadata?.actionType === "do-anything" || typeof s.metadata?.daTarget === "string"
          const daTarget = typeof s.metadata?.daTarget === "string" ? s.metadata.daTarget : null
          const reportPath = isRpaDa ? resolveScheduleReportPath(s) : null
          const stability = isRpaDa ? resolveScheduleStability(s, overview?.scheduleRuns ?? []) : null
          return (
            <div key={s.scheduleId} className="flex flex-wrap items-center justify-between gap-3 px-5 py-3.5 text-[12px]">
              <div className="min-w-0 flex-1">
                <div className="flex flex-wrap items-center gap-2">
                  <span className="font-medium text-[var(--ai4j-text-primary)]">{s.name}</span>
                  {isRpaDa ? <Badge variant="emerald">RPA / da</Badge> : <Badge variant={s.mode === "REMEDIATE" ? "amber" : "blue"}>{s.mode}</Badge>}
                  {stability && <Badge data-testid="da-schedule-stability" variant={STABILITY_TONE[stability]}>{stability}</Badge>}
                  <span className="rounded bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 font-mono text-[12px] text-[var(--ai4j-text-muted)]">{s.cronExpression || "interval:1800"}</span>
                </div>
                {daTarget && <div className="mt-0.5 truncate font-mono text-[12px] text-emerald-600/80 dark:text-emerald-400/80">{daTarget}</div>}
                {s.lastRunSummary && <div className="mt-0.5 truncate font-mono text-[12px] text-[var(--ai4j-text-dim)]">{s.lastRunSummary}</div>}
              </div>
              <div className="flex shrink-0 items-center gap-2.5">
                {reportPath && ctx.onOpenInLivePreview && (
                  <Button size="sm" variant="outline" data-testid="da-schedule-open-report" onClick={() => ctx.onOpenInLivePreview?.(reportPath)}>
                    <Globe className="h-3 w-3" /><span>{t("harness.system.scheduleOpenReport")}</span>
                  </Button>
                )}
                <Button size="sm" variant="outline" disabled={busyAction === `sched-run-${s.scheduleId}`} onClick={() => act(`sched-run-${s.scheduleId}`, () => client.triggerHarnessSchedule(s.scheduleId), t("harness.system.scheduleRunToast"))}>
                  {busyAction === `sched-run-${s.scheduleId}` ? <Loader2 className="h-3 w-3 animate-spin" /> : <Play className="h-3 w-3" />}<span>{t("harness.system.scheduleRunNow")}</span>
                </Button>
                <Switch checked={Boolean(s.enabled)} aria-label={s.name} onCheckedChange={(checked) => act(`sched-toggle-${s.scheduleId}`, () => client.toggleHarnessSchedule(s.scheduleId, checked), t("harness.system.scheduleToggledToast"))} />
              </div>
            </div>
          )
        })}
      </SectionCard>

      <SectionCard divide title={t("harness.system.channelsTitle")} count={channels.length > 0 ? channels.length : undefined} icon={<Bell className="h-4 w-4 text-[var(--ai4j-text-dim)]" />} actions={<Button size="sm" variant="outline" onClick={() => setChanModalOpen(true)}><Plus className="h-3.5 w-3.5" /><span>{t("harness.system.addChannel")}</span></Button>}>
        {channels.length === 0 ? <EmptyState compact title={t("harness.system.noChannels")} /> : channels.map((ch) => (
          <div key={ch.id} className="group flex flex-wrap items-center justify-between gap-3 px-5 py-3.5 text-[12px]">
            <div className="min-w-0 flex-1">
              <div className="flex flex-wrap items-center gap-2">
                <span className="font-medium text-[var(--ai4j-text-primary)]">{ch.displayName}</span>
                <Badge variant="violet">{ch.type.toUpperCase()}</Badge>
                {ch.enabled && <Badge variant="emerald">{t("common.online")}</Badge>}
              </div>
              <div className="mt-0.5 truncate font-mono text-[12px] text-[var(--ai4j-text-dim)]">{ch.callbackPath || `/channels/${ch.id}/webhook`}{ch.defaultChatId ? ` chat: ${ch.defaultChatId}` : ""}</div>
            </div>
            <div className="flex shrink-0 items-center gap-2">
              <Button size="sm" variant="outline" disabled={busyAction === `ch-test-${ch.id}`} onClick={() => act(`ch-test-${ch.id}`, () => client.testAmbientChannel(ch.id), t("harness.system.channelTestToast"))}><Send className="h-3 w-3" /><span>{t("harness.system.channelTestBtn")}</span></Button>
              <button type="button" onClick={() => act(`ch-rm-${ch.id}`, () => client.removeAmbientChannel(ch.id), t("harness.system.channelRemovedToast"))} className="cursor-pointer rounded-lg p-1.5 text-[var(--ai4j-text-dim)] hover:bg-rose-500/15 hover:text-rose-600"><Trash2 className="h-3.5 w-3.5" /></button>
            </div>
          </div>
        ))}
      </SectionCard>

      <CrossChannelEscalationPanel
        automationClient={automationClient}
        quietNow={Boolean(ambient?.quietNow)}
        schedules={schedules.map((s) => ({ scheduleId: s.scheduleId, name: s.name, enabled: s.enabled }))}
        onOpenDeepLink={(link) => ctx.onSwitchToHarnessChat(link)}
        onLifecycleApplied={async () => {
          await runAction("sched-lifecycle-sync", async () => {})
        }}
      />

      <SectionCard divide title={t("harness.system.nodesTitle")} icon={<Server className="h-4 w-4 text-[var(--ai4j-text-dim)]" />} actions={<Button size="sm" variant="outline" onClick={onOpenNodeModal}><Plus className="h-3.5 w-3.5" /><span>{t("harness.system.connectNode")}</span></Button>}>
        {(overview?.remoteNodes ?? []).map((n) => (
          <div key={n.id} className="group flex items-center justify-between gap-3 px-5 py-3.5 text-[12px]">
            <div className="min-w-0">
              <div className="flex items-center gap-2">
                <span className={cn("h-2 w-2 shrink-0 rounded-full", healthDot(n.status))} />
                <span className="font-medium text-[var(--ai4j-text-primary)]">{n.name}</span>
                {n.isLocal && <Badge variant="emerald">{t("harness.system.localBadge")}</Badge>}
              </div>
              <div className="mt-0.5 truncate font-mono text-[12px] text-[var(--ai4j-text-dim)]">{n.baseUrl || "local-daemon"}{n.latencyMs ? ` ${n.latencyMs}ms` : ""}</div>
            </div>
            <div className="flex shrink-0 items-center gap-1.5">
              {activeNodeId === n.id ? <span className="text-[12px] font-medium text-emerald-600 dark:text-emerald-400">{t("harness.system.currentConnected")}</span> : <Button size="sm" variant="outline" onClick={() => void onSwitchNode(n)}>{t("harness.system.switchNode")}</Button>}
              {!n.isLocal && <button type="button" title={t("harness.system.removeRemoteNode")} onClick={() => act(`rm-node-${n.id}`, () => client.removeRemoteNode(n.id), t("harness.system.removedNode", { name: n.name }))} className="cursor-pointer rounded-lg p-1.5 text-[var(--ai4j-text-dim)] opacity-0 hover:bg-rose-500/15 hover:text-rose-600 group-hover:opacity-100"><Trash2 className="h-3.5 w-3.5" /></button>}
            </div>
          </div>
        ))}
        {(overview?.fleetNodes ?? []).map((fn) => (
          <div key={fn.nodeId} className="flex items-center justify-between gap-3 px-5 py-3 text-[12px]">
            <div className="font-mono text-[var(--ai4j-text-secondary)]">{fn.nodeId}{fn.tags?.length ? <span className="ml-2 text-[var(--ai4j-text-dim)]">{fn.tags.join(" / ")}</span> : null}</div>
            <Badge variant="emerald">{!fn.status || fn.status.toUpperCase() === "ONLINE" ? t("common.online") : fn.status}</Badge>
          </div>
        ))}
      </SectionCard>

      <CreateScheduleModal open={schedModalOpen} onOpenChange={setSchedModalOpen} ctx={ctx} automationClient={automationClient} />

      <CompactModal
        open={chanModalOpen} onOpenChange={setChanModalOpen} title={t("harness.system.channelModalTitle")} description={t("harness.system.channelModalDesc")}
        footer={<><Button variant="ghost" size="sm" onClick={() => setChanModalOpen(false)}>{t("common.cancel")}</Button><Button variant="primary" size="sm" disabled={busyAction === "ch-save" || (chan.type === "telegram" ? !chan.botToken.trim() : !chan.webhookUrl.trim())} onClick={saveChannel}>{t("harness.system.addChannel")}</Button></>}
      >
        <div className="grid grid-cols-2 gap-3">
          <FieldRow label={t("harness.system.channelTypeLabel")}><SelectMenu value={chan.type} onValueChange={(v) => patchChan({ type: v as typeof INIT_CHAN.type })} options={CHANNEL_TYPE_OPTS} /></FieldRow>
          <FieldRow label={t("harness.system.channelNameLabel")}><Input value={chan.name} onChange={(e) => patchChan({ name: e.target.value })} placeholder={chan.type === "feishu" ? "飞书研发群" : chan.type.toUpperCase()} /></FieldRow>
        </div>
        {chan.type === "telegram" ? (
          <>
            <FieldRow label={t("harness.system.channelBotTokenLabel")}><Input type="password" value={chan.botToken} onChange={(e) => patchChan({ botToken: e.target.value })} placeholder="123456:ABC-DEF..." /></FieldRow>
            <FieldRow label={t("harness.system.channelChatIdLabel")}><Input value={chan.chatId} onChange={(e) => patchChan({ chatId: e.target.value })} placeholder="-100123456789" className="font-mono text-[12px]" /></FieldRow>
          </>
        ) : (
          <>
            <FieldRow label={t("harness.system.channelWebhookLabel")}><Input value={chan.webhookUrl} onChange={(e) => patchChan({ webhookUrl: e.target.value })} placeholder="https://open.feishu.cn/open-apis/bot/v2/hook/..." className="font-mono text-[12px]" /></FieldRow>
            <FieldRow label={t("harness.system.channelSecretLabel")}><Input type="password" value={chan.secret} onChange={(e) => patchChan({ secret: e.target.value })} placeholder="Optional HMAC signing secret" /></FieldRow>
          </>
        )}
      </CompactModal>

      <CompactModal
        open={sys1ModalOpen} onOpenChange={setSys1ModalOpen} title={t("harness.system.sentinelTitle")} description="TypeSafe AI SystemOne (Choice + Noul) / LLM Fallback / Deterministic Rules"
        footer={<><Button variant="ghost" size="sm" onClick={() => setSys1ModalOpen(false)}>{t("common.cancel")}</Button><Button variant="primary" size="sm" disabled={busyAction === "sys1-save"} onClick={saveSys1}>{t("common.save")}</Button></>}
      >
        <FieldRow label={t("harness.system.sentinelApiHostLabel")}><Input value={sys1Form.host} onChange={(e) => patchSys1({ host: e.target.value })} placeholder="https://api.typesafe.ai/" className="font-mono text-[12px]" /></FieldRow>
        <FieldRow label={t("harness.system.sentinelApiKeyLabel")}><Input type="password" value={sys1Form.key} onChange={(e) => patchSys1({ key: e.target.value })} placeholder={sys1?.hasApiKey ? "•••••••• (leave empty to keep existing)" : "sk-... (optional)"} /></FieldRow>
        <FieldRow label={t("harness.system.sentinelModelLabel")}><Input value={sys1Form.model} onChange={(e) => patchSys1({ model: e.target.value })} placeholder="jev-latest" className="font-mono text-[12px]" /></FieldRow>
      </CompactModal>
    </PageShell>
  )
}

import {
  Bell,
  Brain,
  Check,
  Clock,
  Compass,
  Copy,
  Loader2,
  Moon,
  Package,
  Play,
  Plus,
  Radar,
  Search,
  Send,
  Server,
  ShieldCheck,
  Sparkles,
  Trash2,
  X,
} from "lucide-react"
import { useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { MarkdownRenderer } from "@/components/ai/MarkdownRenderer"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog"
import { Input } from "@/components/ui/input"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { SelectMenu } from "@/components/ui/select-menu"
import { Switch } from "@/components/ui/switch"
import { Tip } from "@/components/ui/tooltip"
import { cn, formatRelativeTime } from "@/lib/utils"
import type { HarnessInspectResponse } from "@/types"
import {
  formatProfileChip,
  formatVerticalLabel,
  healthDot,
  type HarnessSubViewContext,
} from "./harnessShared"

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
  const [copiedTpl, setCopiedTpl] = useState(false)

  const filteredPresets = useMemo(() => {
    const q = presetQuery.trim().toLowerCase()
    if (!q) return presets
    return presets.filter(
      (p) =>
        p.title.toLowerCase().includes(q) ||
        p.id.toLowerCase().includes(q) ||
        (p.description || "").toLowerCase().includes(q),
    )
  }, [presets, presetQuery])

  const selectedPreset = useMemo(
    () =>
      filteredPresets.find((p) => p.id === selectedPresetId) ??
      presets.find((p) => p.id === selectedPresetId) ??
      filteredPresets[0] ??
      null,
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
    void client
      .inspectHarnessEntity("preset", selectedPreset.id)
      .then((res) => {
        if (!cancelled) setInspected(res)
      })
      .catch(() => {
        if (!cancelled) setInspected(null)
      })
      .finally(() => {
        if (!cancelled) setLoading(false)
      })
    return () => {
      cancelled = true
    }
  }, [client, mode, selectedPreset?.id])

  const activeTemplate = inspected?.templates?.[activeTplIdx] ?? null

  return (
    <div className="flex min-h-0 flex-1 flex-col overflow-hidden">
      <div className="flex shrink-0 items-center justify-between border-b border-zinc-200/80 bg-white px-6 py-2.5 dark:border-zinc-800/80 dark:bg-[#0C0C0E]">
        <SegmentedControl
          size="sm"
          value={mode}
          onValueChange={setMode}
          options={[
            { value: "presets", label: t("harness.system.presetsTab"), icon: Package, count: presets.length },
            { value: "verticals", label: t("harness.system.verticalsTab"), icon: Compass, count: verticals.length },
          ]}
        />

        <Button
          size="sm"
          variant="outline"
          onClick={() =>
            onSwitchToHarnessChat(
              mode === "presets" ? t("harness.prompts.newPreset") : t("harness.prompts.extendVertical"),
            )
          }
        >
          <Sparkles className="h-3.5 w-3.5 text-violet-500" />
          <span>{mode === "presets" ? t("harness.system.newPreset") : t("harness.system.extendDomain")}</span>
        </Button>
      </div>

      {mode === "presets" ? (
        <div className="flex min-h-0 flex-1 overflow-hidden">
          {/* Left Preset Dense Catalog with Search */}
          <div className="flex w-[256px] shrink-0 flex-col border-r border-zinc-200/80 bg-[#FAFAFB] dark:border-zinc-800/80 dark:bg-[#111113]">
            <div className="border-b border-zinc-200/70 p-2.5 dark:border-zinc-800/70">
              <div className="relative">
                <Search className="pointer-events-none absolute top-1/2 left-2.5 h-3.5 w-3.5 -translate-y-1/2 text-zinc-400" />
                <Input
                  type="text"
                  value={presetQuery}
                  onChange={(e) => setPresetQuery(e.target.value)}
                  placeholder={t("harness.system.searchPresetPlaceholder")}
                  className="rounded-xl pr-7 pl-8 text-[12px]"
                />
                {presetQuery && (
                  <Tip content={t("common.clearSearch")}>
                    <button
                      type="button"
                      onClick={() => setPresetQuery("")}
                      aria-label={t("common.clearSearch")}
                      className="absolute top-1/2 right-2 -translate-y-1/2 rounded p-0.5 text-zinc-400 hover:text-zinc-700 dark:hover:text-zinc-200 cursor-pointer"
                    >
                      <X className="h-3 w-3" />
                    </button>
                  </Tip>
                )}
              </div>
            </div>
            <div className="min-h-0 flex-1 divide-y divide-zinc-100 overflow-y-auto dark:divide-zinc-800/70">
              {filteredPresets.length === 0 ? (
                <div className="px-5 py-10 text-center text-[12.5px] text-zinc-400">
                  {presets.length === 0 ? t("harness.system.noPresets") : t("harness.system.noMatchingPresets")}
                </div>
              ) : (
                filteredPresets.map((pr) => (
                  <button
                    key={pr.id}
                    type="button"
                    onClick={() => setSelectedPresetId(pr.id)}
                    className={cn(
                      "w-full border-l-2 px-3.5 py-2.5 text-left transition-colors cursor-pointer",
                      selectedPreset?.id === pr.id
                        ? "border-l-blue-500 bg-blue-50/60 dark:bg-blue-500/12"
                        : "border-l-transparent hover:bg-white dark:hover:bg-zinc-900/60",
                    )}
                  >
                    <div className="flex items-center justify-between gap-2">
                      <span className="truncate text-[12.5px] font-medium text-zinc-900 dark:text-zinc-100">
                        {pr.title}
                      </span>
                      <span className="shrink-0 font-mono text-[10px] text-zinc-400">v{pr.version}</span>
                    </div>
                    <div className="mt-1 flex items-center gap-1.5 font-mono text-[10.5px] text-zinc-400">
                      <span className="truncate">{pr.id}</span>
                      <span>·</span>
                      <span>
                        {pr.kind === "process-action"
                          ? t("harness.system.kindAction")
                          : t("harness.system.kindTemplate")}
                      </span>
                    </div>
                  </button>
                ))
              )}
            </div>
          </div>

          {/* Right Lazy Preset Detail */}
          <div className="min-w-0 flex-1 overflow-y-auto px-7 py-6">
            {selectedPreset ? (
              <div className="mx-auto max-w-3xl space-y-5">
                <div className="flex items-start justify-between gap-3">
                  <div className="min-w-0 flex-1">
                    <div className="flex flex-wrap items-center gap-2">
                      <h2 className="truncate text-[16px] font-semibold text-zinc-900 dark:text-zinc-100">
                        {inspected?.title || selectedPreset.title}
                      </h2>
                      <Badge variant="violet">
                        {(inspected?.presetKind || selectedPreset.kind) === "process-action"
                          ? t("harness.system.kindAction")
                          : t("harness.system.kindTemplate")}
                      </Badge>
                      <span className="font-mono text-[11px] text-zinc-400">
                        v{inspected?.version || selectedPreset.version}
                      </span>
                    </div>
                    <div className="mt-1 truncate font-mono text-[11px] text-zinc-400">
                      {selectedPreset.id} · {inspected?.verticalId || selectedPreset.verticalId}
                      {(inspected?.outputShape || selectedPreset.outputShape)
                        ? ` · ${inspected?.outputShape || selectedPreset.outputShape}`
                        : ""}
                    </div>
                  </div>
                  <Button
                    size="sm"
                    variant="outline"
                    className="shrink-0"
                    onClick={() =>
                      onSwitchToHarnessChat(
                        t("harness.prompts.applyPreset", {
                          id: selectedPreset.id,
                          title: selectedPreset.title,
                        }),
                      )
                    }
                  >
                    <Sparkles className="h-3.5 w-3.5 text-blue-500" />
                    <span>{t("harness.system.applyPreset")}</span>
                  </Button>
                </div>

                {(inspected?.description || selectedPreset.description) && (
                  <p className="text-[13px] leading-relaxed text-zinc-600 dark:text-zinc-300">
                    {inspected?.description || selectedPreset.description}
                  </p>
                )}

                {loading ? (
                  <div className="flex items-center gap-2 py-4 text-[12.5px] text-zinc-400">
                    <Loader2 className="h-4 w-4 animate-spin" />
                    <span>{t("harness.system.loadingPreset")}</span>
                  </div>
                ) : (
                  <>
                    {inspected?.profiles && inspected.profiles.length > 0 && (
                      <div className="flex flex-wrap items-center gap-1.5">
                        <span className="text-[11.5px] text-zinc-400">{t("harness.system.profilesLabel")}</span>
                        {inspected.profiles.map((pf) => (
                          <Badge key={pf} variant="outline">
                            {formatProfileChip(pf)}
                          </Badge>
                        ))}
                      </div>
                    )}

                    {inspected?.templates && inspected.templates.length > 0 && (
                      <div className="space-y-2.5">
                        <div className="flex flex-wrap items-center justify-between gap-2">
                          <div className="flex flex-wrap gap-1.5">
                            {inspected.templates.map((tpl, idx) => (
                              <button
                                key={tpl.name + idx}
                                type="button"
                                onClick={() => setActiveTplIdx(idx)}
                                className={cn(
                                  "rounded-lg border px-2.5 py-1 font-mono text-[11.5px] cursor-pointer",
                                  activeTplIdx === idx
                                    ? "border-blue-500 bg-blue-50/70 font-medium text-blue-700 dark:bg-blue-500/16 dark:text-blue-300"
                                    : "border-zinc-200 text-zinc-600 hover:bg-zinc-50 dark:hover:bg-white/[0.07] dark:border-zinc-700 dark:text-zinc-300",
                                )}
                              >
                                {tpl.name}
                              </button>
                            ))}
                          </div>
                          {activeTemplate?.content && (
                            <button
                              type="button"
                              onClick={() => {
                                void navigator.clipboard?.writeText(activeTemplate.content || "")
                                setCopiedTpl(true)
                                window.setTimeout(() => setCopiedTpl(false), 1500)
                              }}
                              className="inline-flex items-center gap-1 rounded-lg px-2 py-1 text-[11px] text-zinc-400 hover:bg-zinc-100 hover:text-zinc-700 dark:hover:text-zinc-100 dark:hover:bg-zinc-800 cursor-pointer"
                            >
                              {copiedTpl ? (
                                <Check className="h-3 w-3 text-emerald-500" />
                              ) : (
                                <Copy className="h-3 w-3" />
                              )}
                              <span>{copiedTpl ? t("common.copied") : t("harness.system.copyTemplate")}</span>
                            </button>
                          )}
                        </div>
                        {activeTemplate?.content && (
                          <div className="min-w-0 overflow-x-auto rounded-2xl border border-zinc-200/80 bg-[#FAFAFB] p-4 text-[12.5px] dark:border-zinc-800 dark:bg-zinc-900/50">
                            <div className="min-w-0 break-words [&_h1]:mt-0 [&_h1]:mb-2 [&_h1]:text-[15.5px] [&_h1]:font-semibold [&_h2]:mt-4 [&_h2]:mb-1.5 [&_h2]:text-[13.5px] [&_h2]:font-semibold [&_p]:my-1.5 [&_p]:text-[12.5px] [&_p]:leading-6 [&_li]:text-[12.5px] [&_code]:text-[11.5px]">
                              <MarkdownRenderer content={activeTemplate.content || ""} />
                            </div>
                          </div>
                        )}
                      </div>
                    )}
                  </>
                )}
              </div>
            ) : (
              <div className="flex h-full items-center justify-center text-[13px] text-zinc-400">
                {t("harness.system.selectPresetHint")}
              </div>
            )}
          </div>
        </div>
      ) : (
        <div className="min-h-0 flex-1 overflow-y-auto px-7 py-6">
          <div className="mx-auto max-w-4xl space-y-2.5">
            {verticals.map((v) => (
              <div
                key={v.id}
                className="flex flex-wrap items-center justify-between gap-3 rounded-2xl border border-zinc-200/85 bg-white px-5 py-4 text-[12.5px] dark:border-zinc-800/80 dark:bg-zinc-900/75"
              >
                <div className="flex flex-wrap items-center gap-2">
                  <Compass className="h-4 w-4 text-emerald-500" />
                  <span className="font-semibold text-zinc-900 dark:text-zinc-100">
                    {formatVerticalLabel(v.id)}
                  </span>
                  <span className="rounded bg-zinc-100 px-1.5 py-0.5 font-mono text-[10.5px] text-zinc-500 dark:bg-zinc-800">
                    {v.id}
                  </span>
                  {v.version && <span className="font-mono text-[10.5px] text-zinc-400">v{v.version}</span>}
                  {v.isDefault && <Badge variant="emerald">{t("harness.system.defaultDomain")}</Badge>}
                </div>
                <Button
                  size="sm"
                  variant="outline"
                  onClick={() =>
                    onSwitchToHarnessChat(t("harness.prompts.extendDomainSpec", { id: v.id }))
                  }
                >
                  {t("harness.system.extendSpec")}
                </Button>
              </div>
            ))}
          </div>
        </div>
      )}
    </div>
  )
}

/** Nodes & System */
export function HarnessSystemTab({ ctx }: { ctx: HarnessSubViewContext }) {
  const { t } = useTranslation()
  const { overview, activeNodeId, client, busyAction, runAction, onSwitchNode, onOpenNodeModal } = ctx
  const isStrict = overview?.closeoutSettings?.profile === "strict"
  const isHaCli = overview?.ledgerBackend === "ha-cli"
  const ambient = overview?.ambient
  const schedules = overview?.schedules ?? []
  const channels = ambient?.channels ?? []

  // Schedule creation modal state
  const [schedModalOpen, setSchedModalOpen] = useState(false)
  const [schedName, setSchedName] = useState("")
  const [schedMode, setSchedMode] = useState<"DETECT" | "REMEDIATE">("DETECT")
  const [schedCron, setSchedCron] = useState("interval:1800")
  const [schedCheckCmd, setSchedCheckCmd] = useState("")
  const [schedPrompt, setSchedPrompt] = useState("")

  // IM Channel creation modal state
  const [chanModalOpen, setChanModalOpen] = useState(false)
  const [chanType, setChanType] = useState<"feishu" | "dingtalk" | "telegram" | "webhook">("feishu")
  const [chanName, setChanName] = useState("")
  const [chanWebhookUrl, setChanWebhookUrl] = useState("")
  const [chanSecret, setChanSecret] = useState("")
  const [chanBotToken, setChanBotToken] = useState("")
  const [chanChatId, setChanChatId] = useState("")

  // SystemOne config modal state
  const [sys1ModalOpen, setSys1ModalOpen] = useState(false)
  const [sys1Host, setSys1Host] = useState(ambient?.systemOne?.apiHost || "https://api.typesafe.ai/")
  const [sys1Key, setSys1Key] = useState("")
  const [sys1Model, setSys1Model] = useState(ambient?.systemOne?.model || "jev-latest")

  const sys1 = ambient?.systemOne
  const dream = ambient?.dream
  const ambientEnabled = Boolean(ambient?.enabled)
  const quietEnabled = ambient?.quietHours?.enabled ?? true
  const quietStart = ambient?.quietHours?.startHour ?? 23
  const quietEnd = ambient?.quietHours?.endHour ?? 8
  const quietBypass = ambient?.quietHours?.bypassForCritical ?? true
  const intervalSec = ambient?.heartbeatIntervalSeconds ?? 60

  return (
    <div className="min-h-0 flex-1 overflow-y-auto px-7 py-6">
      <div className="mx-auto max-w-4xl space-y-6">
        {/* Ledger Backend & Closeout Policy */}
        <section className="space-y-2.5">
          <div className="px-1 text-[13px] font-semibold text-zinc-800 dark:text-zinc-200">
            {t("harness.system.workspacePolicyTitle")}
          </div>
          <div className="divide-y divide-zinc-100 overflow-hidden rounded-2xl border border-zinc-200/85 bg-white dark:divide-zinc-800/70 dark:border-zinc-800/80 dark:bg-zinc-900/75">
            <div className="flex flex-wrap items-center justify-between gap-3 px-5 py-4 text-[12.5px]">
              <div className="min-w-0 flex-1">
                <div className="font-medium text-zinc-900 dark:text-zinc-100">
                  {t("harness.system.ledgerSource")}
                </div>
                <div className="mt-0.5 truncate font-mono text-[11px] text-zinc-400" title={overview?.scopeKey}>
                  {overview?.haAvailable
                    ? `ha CLI v${overview.haVersion || "0.1"} · ${overview.scopeKey}`
                    : `${t("harness.builtinLedger")} · ${overview?.scopeKey || "-"}`}
                </div>
              </div>
              {overview?.haAvailable && (
                <SegmentedControl<"ha-cli" | "builtin">
                  size="sm"
                  value={isHaCli ? "ha-cli" : "builtin"}
                  onValueChange={(next) => {
                    if (next === "ha-cli" && !isHaCli) {
                      void runAction(
                        "backend-ha",
                        async () => {
                          await client.setHarnessBackend("ha-cli")
                        },
                        t("harness.switchedHaCli"),
                      )
                    } else if (next === "builtin" && isHaCli) {
                      void runAction(
                        "backend-builtin",
                        async () => {
                          await client.setHarnessBackend("builtin")
                        },
                        t("harness.switchedBuiltin"),
                      )
                    }
                  }}
                  options={[
                    { value: "ha-cli", label: "HA CLI" },
                    { value: "builtin", label: t("harness.runtime.builtinBadge") },
                  ]}
                  className="shrink-0"
                />
              )}
            </div>

            <div className="flex flex-wrap items-center justify-between gap-3 px-5 py-4 text-[12.5px]">
              <div>
                <div className="flex items-center gap-1.5 font-medium text-zinc-900 dark:text-zinc-100">
                  <ShieldCheck className="h-4 w-4 text-emerald-500" />
                  <span>{t("harness.system.closeoutPolicy")}</span>
                </div>
                <div className="mt-0.5 text-[11.5px] text-zinc-400">
                  {t("harness.system.closeoutPolicyDesc")}
                </div>
              </div>
              <SegmentedControl<"standard" | "strict">
                size="sm"
                value={isStrict ? "strict" : "standard"}
                onValueChange={(next) => {
                  if (next === "standard" && isStrict) {
                    void runAction(
                      "profile-std",
                      async () => {
                        await client.updateCloseoutSettings({ profile: "standard" })
                      },
                      t("harness.system.policySwitchedStd"),
                    )
                  } else if (next === "strict" && !isStrict) {
                    void runAction(
                      "profile-strict",
                      async () => {
                        await client.updateCloseoutSettings({ profile: "strict" })
                      },
                      t("harness.system.policySwitchedStrict"),
                    )
                  }
                }}
                options={[
                  { value: "standard", label: t("harness.system.policyStandardLabel") },
                  { value: "strict", label: t("harness.system.policyStrictLabel") },
                ]}
                className="shrink-0"
              />
            </div>
          </div>
        </section>

        {/* 24/7 Unattended Watch & Quiet Hours */}
        <section className="space-y-2.5">
          <div className="flex flex-wrap items-center justify-between gap-2 px-1">
            <div className="flex items-center gap-2">
              <Moon className="h-4 w-4 text-blue-500" />
              <span className="text-[13px] font-semibold text-zinc-800 dark:text-zinc-200">
                {t("harness.system.ambientTitle")}
              </span>
              <Badge
                variant={
                  !ambientEnabled ? "outline" : ambient?.quietNow ? "amber" : "emerald"
                }
              >
                {!ambientEnabled
                  ? t("harness.system.ambientStatePaused")
                  : ambient?.quietNow
                    ? t("harness.system.ambientStateQuiet")
                    : t("harness.system.ambientStateActive")}
              </Badge>
            </div>
            <Button
              size="sm"
              variant="outline"
              disabled={busyAction === "ambient-tick"}
              onClick={() =>
                void runAction(
                  "ambient-tick",
                  async () => {
                    await client.triggerAmbientTick()
                  },
                  t("harness.system.ambientTickDone"),
                )
              }
            >
              {busyAction === "ambient-tick" ? (
                <Loader2 className="h-3.5 w-3.5 animate-spin" />
              ) : (
                <Play className="h-3.5 w-3.5 text-emerald-500" />
              )}
              <span>{t("harness.system.ambientRunTick")}</span>
            </Button>
          </div>

          <div className="divide-y divide-zinc-100 overflow-hidden rounded-2xl border border-zinc-200/85 bg-white dark:divide-zinc-800/70 dark:border-zinc-800/80 dark:bg-zinc-900/75">
            <div className="flex flex-wrap items-center justify-between gap-3 px-5 py-4 text-[12.5px]">
              <div className="min-w-0 flex-1">
                <div className="font-medium text-zinc-900 dark:text-zinc-100">
                  {t("harness.system.ambientToggle")}
                </div>
                <div className="mt-0.5 text-[11.5px] text-zinc-400">
                  {t("harness.system.ambientToggleDesc")}
                </div>
              </div>
              <div className="flex shrink-0 items-center gap-3">
                <div className="w-28">
                  <SelectMenu
                    size="sm"
                    value={String(intervalSec)}
                    onValueChange={(val) =>
                      void runAction(
                        "ambient-interval",
                        async () => {
                          await client.updateAmbientConfig({ heartbeatIntervalSeconds: Number(val) })
                        },
                        t("harness.system.ambientUpdatedToast"),
                      )
                    }
                    options={[
                      { value: "30", label: "30s" },
                      { value: "60", label: "60s" },
                      { value: "300", label: "5m" },
                      { value: "900", label: "15m" },
                    ]}
                  />
                </div>
                <Switch
                  checked={ambientEnabled}
                  aria-label={t("harness.system.ambientToggle")}
                  onCheckedChange={(checked) =>
                    void runAction(
                      "ambient-enable",
                      async () => {
                        await client.updateAmbientConfig({ enabled: checked })
                      },
                      t("harness.system.ambientUpdatedToast"),
                    )
                  }
                />
              </div>
            </div>

            <div className="flex flex-wrap items-center justify-between gap-3 px-5 py-4 text-[12.5px]">
              <div className="min-w-0 flex-1">
                <div className="font-medium text-zinc-900 dark:text-zinc-100">
                  {t("harness.system.ambientQuietHoursLabel")}
                </div>
                <div className="mt-0.5 text-[11.5px] text-zinc-400">
                  {t("harness.system.ambientQuietHoursDesc")}
                </div>
              </div>
              <div className="flex shrink-0 flex-wrap items-center gap-2.5">
                <div className="inline-flex items-center gap-1.5 rounded-xl border border-zinc-200/80 bg-[#FAFAFB] px-2.5 py-1 font-mono text-[11.5px] text-zinc-700 dark:border-white/[0.08] dark:bg-[#111113] dark:text-zinc-300">
                  <input
                    type="number"
                    min={0}
                    max={23}
                    value={quietStart}
                    aria-label="Quiet start hour"
                    onChange={(e) => {
                      const next = Math.max(0, Math.min(23, Number(e.target.value) || 0))
                      void runAction(
                        "ambient-qh-start",
                        async () => {
                          await client.updateAmbientConfig({ quietHours: { startHour: next } })
                        },
                      )
                    }}
                    className="w-8 bg-transparent text-center outline-none"
                  />
                  <span className="text-zinc-400">:00 –</span>
                  <input
                    type="number"
                    min={0}
                    max={23}
                    value={quietEnd}
                    aria-label="Quiet end hour"
                    onChange={(e) => {
                      const next = Math.max(0, Math.min(23, Number(e.target.value) || 0))
                      void runAction(
                        "ambient-qh-end",
                        async () => {
                          await client.updateAmbientConfig({ quietHours: { endHour: next } })
                        },
                      )
                    }}
                    className="w-8 bg-transparent text-center outline-none"
                  />
                  <span className="text-zinc-400">:00</span>
                </div>
                <label className="inline-flex items-center gap-1.5 text-[11.5px] text-zinc-500 dark:text-zinc-400">
                  <span>{t("harness.system.ambientBypassCritical")}</span>
                  <Switch
                    checked={quietBypass}
                    onCheckedChange={(checked) =>
                      void runAction("ambient-qh-bypass", async () => {
                        await client.updateAmbientConfig({ quietHours: { bypassForCritical: checked } })
                      })
                    }
                  />
                </label>
                <Switch
                  checked={quietEnabled}
                  aria-label={t("harness.system.ambientQuietHoursLabel")}
                  onCheckedChange={(checked) =>
                    void runAction("ambient-qh-toggle", async () => {
                      await client.updateAmbientConfig({ quietHours: { enabled: checked } })
                    })
                  }
                />
              </div>
            </div>

            {ambient?.lastSummary && (
              <div className="flex flex-wrap items-center justify-between gap-2 bg-[#FAFAFB] px-5 py-2.5 text-[11.5px] text-zinc-500 dark:bg-[#111113] dark:text-zinc-400">
                <span className="truncate font-mono">{ambient.lastSummary}</span>
                {ambient.lastTickAtEpochMs ? (
                  <span className="shrink-0 font-mono text-[10.5px] text-zinc-400">
                    {formatRelativeTime(ambient.lastTickAtEpochMs)}
                  </span>
                ) : null}
              </div>
            )}

            {/* SystemOne Proactive Sentinel Row */}
            <div className="flex flex-wrap items-center justify-between gap-3 px-5 py-4 text-[12.5px]">
              <div className="min-w-0 flex-1">
                <div className="flex flex-wrap items-center gap-2 font-medium text-zinc-900 dark:text-zinc-100">
                  <Radar className="h-3.5 w-3.5 text-emerald-500" />
                  <span>{t("harness.system.sentinelTitle")}</span>
                  <Badge variant={sys1?.backendUsed === "typesafe-systemone" ? "emerald" : "blue"}>
                    {sys1?.backendUsed === "typesafe-systemone"
                      ? `${t("harness.system.sentinelBackendTypesafe")} (${sys1.model || "jev-latest"})`
                      : sys1?.backendUsed === "llm-fallback"
                        ? t("harness.system.sentinelBackendLlm")
                        : t("harness.system.sentinelBackendRules")}
                  </Badge>
                </div>
                <div className="mt-0.5 font-mono text-[11px] text-zinc-400">
                  ticks={sys1?.totalTicks ?? 0} · {t("harness.system.sentinelFilteredStat")}{" "}
                  {sys1?.filterRatio != null ? `${Math.round(sys1.filterRatio * 100)}%` : "0%"} · alerts{" "}
                  {sys1?.dailyAlertsUsed ?? 0}/{sys1?.dailyAlertBudget ?? 12}
                </div>
              </div>
              <Button
                size="sm"
                variant="outline"
                onClick={() => {
                  setSys1Host(sys1?.apiHost || "https://api.typesafe.ai/")
                  setSys1Model(sys1?.model || "jev-latest")
                  setSys1Key("")
                  setSys1ModalOpen(true)
                }}
              >
                {t("harness.system.sentinelConfigure")}
              </Button>
            </div>

            {/* Nighttime Dream & Auto-Memory Row */}
            <div className="flex flex-wrap items-center justify-between gap-3 px-5 py-4 text-[12.5px]">
              <div className="min-w-0 flex-1">
                <div className="flex flex-wrap items-center gap-2 font-medium text-zinc-900 dark:text-zinc-100">
                  <Brain className="h-3.5 w-3.5 text-violet-500" />
                  <span>{t("harness.system.dreamTitle")}</span>
                  <Badge variant="violet">
                    {dream?.memoryIndexPath || ".ai4j/memory/MEMORY.md"}
                  </Badge>
                </div>
                <div className="mt-0.5 text-[11.5px] text-zinc-400">
                  {t("harness.system.dreamToggleDesc")}
                </div>
                <div className="mt-1 font-mono text-[10.5px] text-zinc-400">
                  episodes={dream?.totalEpisodes ?? 0} · pending={dream?.pendingEpisodes ?? 0} · quarantined=
                  {dream?.quarantinedCount ?? 0} · proposals={dream?.pendingProposalCount ?? 0}
                </div>
              </div>
              <div className="flex shrink-0 flex-wrap items-center gap-2">
                <Button
                  size="sm"
                  variant="outline"
                  disabled={busyAction === "sys-run-dream"}
                  onClick={() =>
                    void runAction(
                      "sys-run-dream",
                      async () => {
                        await client.runDreamNow()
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
                  disabled={busyAction === "sys-send-brief"}
                  onClick={() =>
                    void runAction(
                      "sys-send-brief",
                      async () => {
                        await client.sendMorningBriefNow()
                      },
                      t("harness.overview.morningBriefSent"),
                    )
                  }
                >
                  {t("harness.system.dreamSendBrief")}
                </Button>
                <Switch
                  checked={ambient?.dreamEnabled ?? true}
                  aria-label={t("harness.system.dreamToggleLabel")}
                  onCheckedChange={(checked) =>
                    void runAction(
                      "dream-toggle",
                      async () => {
                        await client.updateAmbientConfig({ dreamEnabled: checked })
                      },
                      t("harness.system.ambientUpdatedToast"),
                    )
                  }
                />
              </div>
            </div>
          </div>
        </section>

        {/* Scheduled Jobs (DETECT / REMEDIATE) */}
        <section className="space-y-2.5">
          <div className="flex items-center justify-between px-1">
            <span className="inline-flex items-center gap-1.5 text-[13px] font-semibold text-zinc-800 dark:text-zinc-200">
              <Clock className="h-4 w-4 text-zinc-400" />
              <span>{t("harness.system.schedulesTitle")}</span>
              {schedules.length > 0 && (
                <span className="font-mono text-[11px] font-normal text-zinc-400">{schedules.length}</span>
              )}
            </span>
            <Button size="sm" variant="outline" onClick={() => setSchedModalOpen(true)}>
              <Plus className="h-3.5 w-3.5" />
              <span>{t("harness.system.newSchedule")}</span>
            </Button>
          </div>
          <div className="divide-y divide-zinc-100 overflow-hidden rounded-2xl border border-zinc-200/85 bg-white dark:divide-zinc-800/70 dark:border-zinc-800/80 dark:bg-zinc-900/75">
            {schedules.length === 0 ? (
              <div className="px-5 py-6 text-center text-[12px] text-zinc-400">
                {t("harness.system.noSchedules")}
              </div>
            ) : (
              schedules.map((s) => (
                <div key={s.scheduleId} className="flex flex-wrap items-center justify-between gap-3 px-5 py-3.5 text-[12.5px]">
                  <div className="min-w-0 flex-1">
                    <div className="flex flex-wrap items-center gap-2">
                      <span className="font-medium text-zinc-900 dark:text-zinc-100">{s.name}</span>
                      <Badge variant={s.mode === "REMEDIATE" ? "amber" : "blue"}>{s.mode}</Badge>
                      <span className="rounded bg-zinc-100 px-1.5 py-0.5 font-mono text-[10.5px] text-zinc-500 dark:bg-white/[0.06] dark:text-zinc-400">
                        {s.cronExpression || "interval:1800"}
                      </span>
                    </div>
                    {s.lastRunSummary && (
                      <div className="mt-0.5 truncate font-mono text-[11px] text-zinc-400">
                        {s.lastRunSummary}
                      </div>
                    )}
                  </div>
                  <div className="flex shrink-0 items-center gap-2.5">
                    <Button
                      size="sm"
                      variant="outline"
                      disabled={busyAction === `sched-run-${s.scheduleId}`}
                      onClick={() =>
                        void runAction(
                          `sched-run-${s.scheduleId}`,
                          async () => {
                            await client.triggerHarnessSchedule(s.scheduleId)
                          },
                          t("harness.system.scheduleRunToast"),
                        )
                      }
                    >
                      {busyAction === `sched-run-${s.scheduleId}` ? (
                        <Loader2 className="h-3 w-3 animate-spin" />
                      ) : (
                        <Play className="h-3 w-3" />
                      )}
                      <span>{t("harness.system.scheduleRunNow")}</span>
                    </Button>
                    <Switch
                      checked={Boolean(s.enabled)}
                      aria-label={s.name}
                      onCheckedChange={(checked) =>
                        void runAction(
                          `sched-toggle-${s.scheduleId}`,
                          async () => {
                            await client.toggleHarnessSchedule(s.scheduleId, checked)
                          },
                          t("harness.system.scheduleToggledToast"),
                        )
                      }
                    />
                  </div>
                </div>
              ))
            )}
          </div>
        </section>

        {/* IM Channels & Interactive Approvals */}
        <section className="space-y-2.5">
          <div className="flex items-center justify-between px-1">
            <span className="inline-flex items-center gap-1.5 text-[13px] font-semibold text-zinc-800 dark:text-zinc-200">
              <Bell className="h-4 w-4 text-zinc-400" />
              <span>{t("harness.system.channelsTitle")}</span>
              {channels.length > 0 && (
                <span className="font-mono text-[11px] font-normal text-zinc-400">{channels.length}</span>
              )}
            </span>
            <Button size="sm" variant="outline" onClick={() => setChanModalOpen(true)}>
              <Plus className="h-3.5 w-3.5" />
              <span>{t("harness.system.addChannel")}</span>
            </Button>
          </div>
          <div className="divide-y divide-zinc-100 overflow-hidden rounded-2xl border border-zinc-200/85 bg-white dark:divide-zinc-800/70 dark:border-zinc-800/80 dark:bg-zinc-900/75">
            {channels.length === 0 ? (
              <div className="px-5 py-6 text-center text-[12px] text-zinc-400">
                {t("harness.system.noChannels")}
              </div>
            ) : (
              channels.map((ch) => (
                <div key={ch.id} className="group flex flex-wrap items-center justify-between gap-3 px-5 py-3.5 text-[12.5px]">
                  <div className="min-w-0 flex-1">
                    <div className="flex flex-wrap items-center gap-2">
                      <span className="font-medium text-zinc-900 dark:text-zinc-100">{ch.displayName}</span>
                      <Badge variant="violet">{ch.type.toUpperCase()}</Badge>
                      {ch.enabled && <Badge variant="emerald">{t("common.online")}</Badge>}
                    </div>
                    <div className="mt-0.5 truncate font-mono text-[11px] text-zinc-400">
                      {ch.callbackPath || `/channels/${ch.id}/webhook`}
                      {ch.defaultChatId ? ` · chat: ${ch.defaultChatId}` : ""}
                    </div>
                  </div>
                  <div className="flex shrink-0 items-center gap-2">
                    <Button
                      size="sm"
                      variant="outline"
                      disabled={busyAction === `ch-test-${ch.id}`}
                      onClick={() =>
                        void runAction(
                          `ch-test-${ch.id}`,
                          async () => {
                            await client.testAmbientChannel(ch.id)
                          },
                          t("harness.system.channelTestToast"),
                        )
                      }
                    >
                      <Send className="h-3 w-3" />
                      <span>{t("harness.system.channelTestBtn")}</span>
                    </Button>
                    <button
                      type="button"
                      onClick={() =>
                        void runAction(
                          `ch-rm-${ch.id}`,
                          async () => {
                            await client.removeAmbientChannel(ch.id)
                          },
                          t("harness.system.channelRemovedToast"),
                        )
                      }
                      className="rounded-lg p-1.5 text-zinc-400 hover:bg-rose-50 hover:text-rose-600 dark:hover:bg-rose-500/15 dark:hover:text-rose-300 cursor-pointer"
                    >
                      <Trash2 className="h-3.5 w-3.5" />
                    </button>
                  </div>
                </div>
              ))
            )}
          </div>
        </section>

        {/* Control Nodes & Fleet Edges */}
        <section className="space-y-2.5">
          <div className="flex items-center justify-between px-1">
            <span className="inline-flex items-center gap-1.5 text-[13px] font-semibold text-zinc-800 dark:text-zinc-200">
              <Server className="h-4 w-4 text-zinc-400" />
              <span>{t("harness.system.nodesTitle")}</span>
            </span>
            <Button size="sm" variant="outline" onClick={onOpenNodeModal}>
              <Plus className="h-3.5 w-3.5" />
              <span>{t("harness.system.connectNode")}</span>
            </Button>
          </div>
          <div className="divide-y divide-zinc-100 overflow-hidden rounded-2xl border border-zinc-200/85 bg-white dark:divide-zinc-800/70 dark:border-zinc-800/80 dark:bg-zinc-900/75">
            {(overview?.remoteNodes ?? []).map((n) => {
              const isCurrent = activeNodeId === n.id
              return (
                <div key={n.id} className="group flex items-center justify-between gap-3 px-5 py-3.5 text-[12.5px]">
                  <div className="min-w-0">
                    <div className="flex items-center gap-2">
                      <span className={cn("h-2 w-2 shrink-0 rounded-full", healthDot(n.status))} />
                      <span className="font-medium text-zinc-900 dark:text-zinc-100">{n.name}</span>
                      {n.isLocal && <Badge variant="emerald">{t("harness.system.localBadge")}</Badge>}
                    </div>
                    <div className="mt-0.5 truncate font-mono text-[11px] text-zinc-400">
                      {n.baseUrl || "local-daemon"}
                      {n.latencyMs ? ` · ${n.latencyMs}ms` : ""}
                    </div>
                  </div>
                  <div className="flex shrink-0 items-center gap-1.5">
                    {isCurrent ? (
                      <span className="text-[11.5px] font-medium text-emerald-600 dark:text-emerald-400">
                        {t("harness.system.currentConnected")}
                      </span>
                    ) : (
                      <Button size="sm" variant="outline" onClick={() => void onSwitchNode(n)}>
                        {t("harness.system.switchNode")}
                      </Button>
                    )}
                    {!n.isLocal && (
                      <button
                        type="button"
                        title={t("harness.system.removeRemoteNode")}
                        onClick={() =>
                          void runAction(
                            `rm-node-${n.id}`,
                            async () => {
                              await client.removeRemoteNode(n.id)
                            },
                            t("harness.system.removedNode", { name: n.name }),
                          )
                        }
                        className="rounded-lg p-1.5 text-zinc-400 opacity-0 hover:bg-rose-50 dark:hover:bg-rose-500/15 hover:text-rose-600 dark:hover:text-rose-300 group-hover:opacity-100 cursor-pointer"
                      >
                        <Trash2 className="h-3.5 w-3.5" />
                      </button>
                    )}
                  </div>
                </div>
              )
            })}
            {(overview?.fleetNodes ?? []).map((fn) => (
              <div key={fn.nodeId} className="flex items-center justify-between gap-3 px-5 py-3 text-[12px]">
                <div className="font-mono text-zinc-700 dark:text-zinc-300">
                  {fn.nodeId}
                  {fn.tags && fn.tags.length > 0 && (
                    <span className="ml-2 text-zinc-400">{fn.tags.join(" · ")}</span>
                  )}
                </div>
                <Badge variant="emerald">
                  {!fn.status || fn.status.toUpperCase() === "ONLINE" ? t("common.online") : fn.status}
                </Badge>
              </div>
            ))}
          </div>
        </section>
      </div>

      {/* Create Schedule Modal */}
      <Dialog open={schedModalOpen} onOpenChange={setSchedModalOpen}>
        <DialogContent className="max-w-md">
          <DialogHeader>
            <DialogTitle>{t("harness.system.scheduleModalTitle")}</DialogTitle>
            <DialogDescription>{t("harness.system.scheduleModalDesc")}</DialogDescription>
          </DialogHeader>
          <div className="space-y-3 py-2">
            <div className="space-y-1">
              <label className="text-[11.5px] font-medium text-zinc-600 dark:text-zinc-300">
                {t("harness.system.scheduleNameLabel")}
              </label>
              <Input
                value={schedName}
                onChange={(e) => setSchedName(e.target.value)}
                placeholder={t("harness.system.scheduleNamePlaceholder")}
              />
            </div>
            <div className="grid grid-cols-2 gap-3">
              <div className="space-y-1">
                <label className="text-[11.5px] font-medium text-zinc-600 dark:text-zinc-300">
                  {t("harness.system.scheduleModeLabel")}
                </label>
                <SelectMenu
                  value={schedMode}
                  onValueChange={(v) => setSchedMode(v as "DETECT" | "REMEDIATE")}
                  options={[
                    { value: "DETECT", label: "DETECT (Read-only)" },
                    { value: "REMEDIATE", label: "REMEDIATE (Auto-fix)" },
                  ]}
                />
              </div>
              <div className="space-y-1">
                <label className="text-[11.5px] font-medium text-zinc-600 dark:text-zinc-300">
                  {t("harness.system.scheduleCronLabel")}
                </label>
                <Input
                  value={schedCron}
                  onChange={(e) => setSchedCron(e.target.value)}
                  placeholder="interval:1800"
                  className="font-mono text-[12px]"
                />
              </div>
            </div>
            {schedMode === "DETECT" ? (
              <div className="space-y-1">
                <label className="text-[11.5px] font-medium text-zinc-600 dark:text-zinc-300">
                  {t("harness.system.scheduleCheckCmdLabel")}
                </label>
                <Input
                  value={schedCheckCmd}
                  onChange={(e) => setSchedCheckCmd(e.target.value)}
                  placeholder="git status --short"
                  className="font-mono text-[12px]"
                />
              </div>
            ) : (
              <div className="space-y-1">
                <label className="text-[11.5px] font-medium text-zinc-600 dark:text-zinc-300">
                  {t("harness.system.schedulePromptLabel")}
                </label>
                <Input
                  value={schedPrompt}
                  onChange={(e) => setSchedPrompt(e.target.value)}
                  placeholder="Run regression tests and open a fix task if failing"
                />
              </div>
            )}
          </div>
          <DialogFooter>
            <Button variant="ghost" size="sm" onClick={() => setSchedModalOpen(false)}>
              {t("common.cancel")}
            </Button>
            <Button
              variant="primary"
              size="sm"
              disabled={!schedName.trim() || busyAction === "sched-create"}
              onClick={() =>
                void runAction(
                  "sched-create",
                  async () => {
                    await client.createHarnessSchedule({
                      name: schedName.trim(),
                      mode: schedMode,
                      cronExpression: schedCron.trim() || "interval:1800",
                      checkCommand: schedCheckCmd.trim() || undefined,
                      prompt: schedPrompt.trim() || undefined,
                      enabled: true,
                    })
                    setSchedName("")
                    setSchedCheckCmd("")
                    setSchedPrompt("")
                    setSchedModalOpen(false)
                  },
                  t("harness.system.scheduleCreatedToast"),
                )
              }
            >
              {t("harness.system.newSchedule")}
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>

      {/* Connect IM Channel Modal */}
      <Dialog open={chanModalOpen} onOpenChange={setChanModalOpen}>
        <DialogContent className="max-w-md">
          <DialogHeader>
            <DialogTitle>{t("harness.system.channelModalTitle")}</DialogTitle>
            <DialogDescription>{t("harness.system.channelModalDesc")}</DialogDescription>
          </DialogHeader>
          <div className="space-y-3 py-2">
            <div className="grid grid-cols-2 gap-3">
              <div className="space-y-1">
                <label className="text-[11.5px] font-medium text-zinc-600 dark:text-zinc-300">
                  {t("harness.system.channelTypeLabel")}
                </label>
                <SelectMenu
                  value={chanType}
                  onValueChange={(v) => setChanType(v as "feishu" | "dingtalk" | "telegram" | "webhook")}
                  options={[
                    { value: "feishu", label: "Feishu / Lark" },
                    { value: "dingtalk", label: "DingTalk" },
                    { value: "telegram", label: "Telegram" },
                    { value: "webhook", label: "Generic Webhook" },
                  ]}
                />
              </div>
              <div className="space-y-1">
                <label className="text-[11.5px] font-medium text-zinc-600 dark:text-zinc-300">
                  {t("harness.system.channelNameLabel")}
                </label>
                <Input
                  value={chanName}
                  onChange={(e) => setChanName(e.target.value)}
                  placeholder={chanType === "feishu" ? "飞书研发群" : chanType.toUpperCase()}
                />
              </div>
            </div>
            {chanType === "telegram" ? (
              <>
                <div className="space-y-1">
                  <label className="text-[11.5px] font-medium text-zinc-600 dark:text-zinc-300">
                    {t("harness.system.channelBotTokenLabel")}
                  </label>
                  <Input
                    type="password"
                    value={chanBotToken}
                    onChange={(e) => setChanBotToken(e.target.value)}
                    placeholder="123456:ABC-DEF..."
                  />
                </div>
                <div className="space-y-1">
                  <label className="text-[11.5px] font-medium text-zinc-600 dark:text-zinc-300">
                    {t("harness.system.channelChatIdLabel")}
                  </label>
                  <Input
                    value={chanChatId}
                    onChange={(e) => setChanChatId(e.target.value)}
                    placeholder="-100123456789"
                    className="font-mono text-[12px]"
                  />
                </div>
              </>
            ) : (
              <>
                <div className="space-y-1">
                  <label className="text-[11.5px] font-medium text-zinc-600 dark:text-zinc-300">
                    {t("harness.system.channelWebhookLabel")}
                  </label>
                  <Input
                    value={chanWebhookUrl}
                    onChange={(e) => setChanWebhookUrl(e.target.value)}
                    placeholder="https://open.feishu.cn/open-apis/bot/v2/hook/..."
                    className="font-mono text-[12px]"
                  />
                </div>
                <div className="space-y-1">
                  <label className="text-[11.5px] font-medium text-zinc-600 dark:text-zinc-300">
                    {t("harness.system.channelSecretLabel")}
                  </label>
                  <Input
                    type="password"
                    value={chanSecret}
                    onChange={(e) => setChanSecret(e.target.value)}
                    placeholder="Optional HMAC signing secret"
                  />
                </div>
              </>
            )}
          </div>
          <DialogFooter>
            <Button variant="ghost" size="sm" onClick={() => setChanModalOpen(false)}>
              {t("common.cancel")}
            </Button>
            <Button
              variant="primary"
              size="sm"
              disabled={busyAction === "ch-save" || (chanType === "telegram" ? !chanBotToken.trim() : !chanWebhookUrl.trim())}
              onClick={() =>
                void runAction(
                  "ch-save",
                  async () => {
                    await client.saveAmbientChannel({
                      type: chanType,
                      displayName: chanName.trim() || chanType.toUpperCase(),
                      enabled: true,
                      webhookUrl: chanWebhookUrl.trim() || undefined,
                      webhookSecret: chanSecret.trim() || undefined,
                      botToken: chanBotToken.trim() || undefined,
                      defaultChatId: chanChatId.trim() || undefined,
                    })
                    setChanName("")
                    setChanWebhookUrl("")
                    setChanSecret("")
                    setChanBotToken("")
                    setChanChatId("")
                    setChanModalOpen(false)
                  },
                  t("harness.system.channelSavedToast"),
                )
              }
            >
              {t("harness.system.addChannel")}
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>

      {/* Configure SystemOne Sentinel Modal */}
      <Dialog open={sys1ModalOpen} onOpenChange={setSys1ModalOpen}>
        <DialogContent className="max-w-md">
          <DialogHeader>
            <DialogTitle>{t("harness.system.sentinelTitle")}</DialogTitle>
            <DialogDescription>
              TypeSafe AI SystemOne (Choice + Noul) / LLM Fallback / Deterministic Rules
            </DialogDescription>
          </DialogHeader>
          <div className="space-y-3 py-2">
            <div className="space-y-1">
              <label className="text-[11.5px] font-medium text-zinc-600 dark:text-zinc-300">
                {t("harness.system.sentinelApiHostLabel")}
              </label>
              <Input
                value={sys1Host}
                onChange={(e) => setSys1Host(e.target.value)}
                placeholder="https://api.typesafe.ai/"
                className="font-mono text-[12px]"
              />
            </div>
            <div className="space-y-1">
              <label className="text-[11.5px] font-medium text-zinc-600 dark:text-zinc-300">
                {t("harness.system.sentinelApiKeyLabel")}
              </label>
              <Input
                type="password"
                value={sys1Key}
                onChange={(e) => setSys1Key(e.target.value)}
                placeholder={sys1?.hasApiKey ? "•••••••• (leave empty to keep existing)" : "sk-... (optional)"}
              />
            </div>
            <div className="space-y-1">
              <label className="text-[11.5px] font-medium text-zinc-600 dark:text-zinc-300">
                {t("harness.system.sentinelModelLabel")}
              </label>
              <Input
                value={sys1Model}
                onChange={(e) => setSys1Model(e.target.value)}
                placeholder="jev-latest"
                className="font-mono text-[12px]"
              />
            </div>
          </div>
          <DialogFooter>
            <Button variant="ghost" size="sm" onClick={() => setSys1ModalOpen(false)}>
              {t("common.cancel")}
            </Button>
            <Button
              variant="primary"
              size="sm"
              disabled={busyAction === "sys1-save"}
              onClick={() =>
                void runAction(
                  "sys1-save",
                  async () => {
                    await client.updateAmbientConfig({
                      systemOne: {
                        enabled: true,
                        apiHost: sys1Host.trim() || "https://api.typesafe.ai/",
                        apiKey: sys1Key.trim() || undefined,
                        model: sys1Model.trim() || "jev-latest",
                      },
                    })
                    setSys1ModalOpen(false)
                  },
                  t("harness.system.ambientUpdatedToast"),
                )
              }
            >
              {t("common.save")}
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </div>
  )
}

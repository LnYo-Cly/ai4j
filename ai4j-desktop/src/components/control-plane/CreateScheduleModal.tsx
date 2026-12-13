import { useState } from "react"
import { useTranslation } from "react-i18next"
import type { ScheduleAutomationClient } from "@/api/scheduleAutomationClient"
import type { SchedulePlanProposal } from "@/api/scheduleTypes"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { SegmentedControl } from "@/components/ui/segmented-control"
import { SelectMenu } from "@/components/ui/select-menu"
import { Switch } from "@/components/ui/switch"
import { CompactModal, FieldRow } from "./controlPlanePrimitives"
import type { HarnessSubViewContext } from "./harnessShared"
import { ScheduleProposalCard } from "./ScheduleProposalCard"

type ScheduleFormMode = "DETECT" | "REMEDIATE" | "RPA_DA"
type CreateScheduleTab = "nl" | "manual"

const ENV_VAR_NAME_RE = /^[A-Za-z_][A-Za-z0-9_]*$/
const INIT_FORM = {
  name: "", formMode: "DETECT" as ScheduleFormMode, cron: "interval:1800", checkCmd: "", prompt: "",
  daTarget: "", daVarsFile: "", daCredRefsText: "", daGenerateReport: true, daNotifyMode: "on_failure" as "on_failure" | "always",
}

export function parseCredentialBindings(raw: string): Record<string, string> | undefined {
  const out: Record<string, string> = {}
  for (const line of raw.split(/[\r\n,]+/)) {
    const trimmed = line.trim()
    if (!trimmed || trimmed.startsWith("#")) continue
    const eq = trimmed.indexOf("=")
    if (eq <= 0 || eq >= trimmed.length - 1) {
      throw new Error(`Invalid credential binding "${trimmed}"; expected ENV_NAME=credential:v1:<id> or env:<VAR>`)
    }
    const key = trimmed.slice(0, eq).trim()
    const val = trimmed.slice(eq + 1).trim()
    if (!key || !ENV_VAR_NAME_RE.test(key)) throw new Error(`Invalid env var name "${key}" in credential bindings`)
    if (!val || (!val.startsWith("credential:v1:") && !val.startsWith("env:"))) {
      throw new Error(`Invalid credential ref "${val}" for ${key}; expected credential:v1:<id> or env:<VAR>`)
    }
    out[key] = val
  }
  return Object.keys(out).length > 0 ? out : undefined
}

export function CreateScheduleModal({
  open,
  onOpenChange,
  ctx,
  automationClient,
  initialTab = "nl",
}: {
  open: boolean
  onOpenChange: (open: boolean) => void
  ctx: HarnessSubViewContext
  automationClient?: ScheduleAutomationClient
  initialTab?: CreateScheduleTab
}) {
  const { t } = useTranslation()
  const [tab, setTab] = useState<CreateScheduleTab>(initialTab)
  const [form, setForm] = useState(INIT_FORM)
  const patch = (next: Partial<typeof INIT_FORM>) => setForm((prev) => ({ ...prev, ...next }))
  const isRpa = form.formMode === "RPA_DA"
  const canSubmit = Boolean(form.name.trim()) && (!isRpa || Boolean(form.daTarget.trim())) && ctx.busyAction !== "sched-create"
  const readyHostIds = (ctx.overview?.fleetNodes ?? [])
    .filter((n) => !n.status || n.status.toUpperCase() === "ONLINE")
    .map((n) => n.nodeId)
    .filter(Boolean)

  const handleSubmit = () =>
    void ctx.runAction(
      "sched-create",
      async () => {
        const base = { name: form.name.trim(), cronExpression: form.cron.trim() || "interval:1800", enabled: true }
        const payload = isRpa
          ? { ...base, mode: "DETECT" as const, actionType: "do-anything" as const, daTarget: form.daTarget.trim(), daVarsFile: form.daVarsFile.trim() || undefined, daCredentialRefs: parseCredentialBindings(form.daCredRefsText), daGenerateReport: form.daGenerateReport, daNotifyMode: form.daNotifyMode }
          : { ...base, mode: form.formMode === "REMEDIATE" ? ("REMEDIATE" as const) : ("DETECT" as const), checkCommand: form.formMode === "DETECT" ? form.checkCmd.trim() || undefined : undefined, prompt: form.formMode === "REMEDIATE" ? form.prompt.trim() || undefined : undefined }
        await ctx.client.createHarnessSchedule(payload)
        setForm({ ...INIT_FORM, formMode: form.formMode, cron: form.cron })
        onOpenChange(false)
      },
      t("harness.system.scheduleCreatedToast"),
    )

  const handleEnableProposal = async (proposal: SchedulePlanProposal) => {
    await ctx.runAction(
      "sched-create",
      async () => {
        await ctx.client.createHarnessSchedule({
          name: proposal.name,
          mode: "DETECT",
          cronExpression: proposal.cronExpression,
          description: proposal.originalIntent,
          checkCommand: proposal.checkCommand,
          targetNodeId: proposal.canRun && proposal.assignedHostId !== "UNASSIGNED_HOST" ? proposal.assignedHostId : undefined,
          enabled: proposal.canRun,
        })
        onOpenChange(false)
      },
      t("harness.system.scheduleCreatedToast"),
    )
  }

  return (
    <CompactModal
      open={open}
      onOpenChange={onOpenChange}
      maxWidth={tab === "nl" ? "xl" : "md"}
      title={t("harness.system.scheduleModalTitle")}
      description={t("harness.system.scheduleModalDesc")}
      footer={
        tab === "manual" ? (
          <>
            <Button variant="ghost" size="sm" onClick={() => onOpenChange(false)}>{t("common.cancel")}</Button>
            <Button variant="primary" size="sm" disabled={!canSubmit} onClick={handleSubmit}>{t("harness.system.newSchedule")}</Button>
          </>
        ) : undefined
      }
    >
      <div className="flex items-center justify-between gap-2 pb-1">
        <SegmentedControl<CreateScheduleTab>
          size="sm"
          value={tab}
          onValueChange={setTab}
          options={[
            { value: "nl", label: t("harness.system.nlTabLabel") },
            { value: "manual", label: t("harness.system.manualTabLabel") },
          ]}
        />
      </div>

      {tab === "nl" ? (
        <ScheduleProposalCard
          automationClient={automationClient}
          availableHostIds={readyHostIds}
          defaultProjectId={ctx.overview?.scopeKey}
          busy={ctx.busyAction === "sched-create"}
          onEnableProposal={handleEnableProposal}
          onCancel={() => onOpenChange(false)}
        />
      ) : (
        <>
          <FieldRow label={t("harness.system.scheduleNameLabel")}>
            <Input value={form.name} onChange={(e) => patch({ name: e.target.value })} placeholder={t(isRpa ? "harness.system.scheduleRpaNamePlaceholder" : "harness.system.scheduleNamePlaceholder")} />
          </FieldRow>
          <div className="grid grid-cols-2 gap-3">
            <FieldRow label={t("harness.system.scheduleModeLabel")}>
              <SelectMenu
                value={form.formMode}
                onValueChange={(v) => patch({ formMode: v as ScheduleFormMode })}
                options={[
                  { value: "DETECT", label: "DETECT (Read-only)" },
                  { value: "REMEDIATE", label: "REMEDIATE (Auto-fix)" },
                  { value: "RPA_DA", label: t("harness.system.scheduleModeRpaOption") },
                ]}
              />
            </FieldRow>
            <FieldRow label={t("harness.system.scheduleCronLabel")}>
              <Input value={form.cron} onChange={(e) => patch({ cron: e.target.value })} placeholder="interval:1800" className="font-mono text-[12px]" />
            </FieldRow>
          </div>
          {form.formMode === "DETECT" && (
            <FieldRow label={t("harness.system.scheduleCheckCmdLabel")}>
              <Input value={form.checkCmd} onChange={(e) => patch({ checkCmd: e.target.value })} placeholder="git status --short" className="font-mono text-[12px]" />
            </FieldRow>
          )}
          {form.formMode === "REMEDIATE" && (
            <FieldRow label={t("harness.system.schedulePromptLabel")}>
              <Input value={form.prompt} onChange={(e) => patch({ prompt: e.target.value })} placeholder="Run regression tests and open a fix task if failing" />
            </FieldRow>
          )}
          {isRpa && (
            <div className="space-y-3 rounded-xl border border-emerald-500/20 bg-emerald-500/[0.03] p-3">
              <FieldRow label={t("harness.system.scheduleDaTargetLabel")}>
                <Input value={form.daTarget} onChange={(e) => patch({ daTarget: e.target.value })} placeholder="cases/daily-inspection.yaml" className="font-mono text-[12px]" />
              </FieldRow>
              <div className="grid grid-cols-2 gap-3">
                <FieldRow label={t("harness.system.scheduleDaVarsFileLabel")}>
                  <Input value={form.daVarsFile} onChange={(e) => patch({ daVarsFile: e.target.value })} placeholder="vars/prod.yaml" className="font-mono text-[12px]" />
                </FieldRow>
                <FieldRow label={t("harness.system.scheduleDaNotifyLabel")}>
                  <SelectMenu
                    value={form.daNotifyMode}
                    onValueChange={(v) => patch({ daNotifyMode: v as "on_failure" | "always" })}
                    options={[
                      { value: "on_failure", label: t("harness.system.scheduleDaNotifyFailure") },
                      { value: "always", label: t("harness.system.scheduleDaNotifyAlways") },
                    ]}
                  />
                </FieldRow>
              </div>
              <FieldRow label={t("harness.system.scheduleDaCredRefsLabel")} hint={t("harness.system.scheduleDaCredRefsHint")}>
                <textarea
                  rows={2}
                  value={form.daCredRefsText}
                  onChange={(e) => patch({ daCredRefsText: e.target.value })}
                  placeholder={"ERP_PASSWORD=credential:v1:erp-pass\nAPI_TOKEN=env:PROD_TOKEN"}
                  className="w-full rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-3 py-2 font-mono text-[12px] text-[var(--ai4j-text-primary)] outline-none focus:border-[var(--ai4j-border-strong)]"
                />
              </FieldRow>
              <div className="flex items-center justify-between gap-2 pt-0.5">
                <span className="text-[12px] text-[var(--ai4j-text-secondary)]">{t("harness.system.scheduleDaReportLabel")}</span>
                <Switch checked={form.daGenerateReport} aria-label={t("harness.system.scheduleDaReportLabel")} onCheckedChange={(v) => patch({ daGenerateReport: v })} />
              </div>
            </div>
          )}
        </>
      )}
    </CompactModal>
  )
}

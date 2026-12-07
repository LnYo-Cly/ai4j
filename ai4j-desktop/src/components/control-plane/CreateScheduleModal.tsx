import { useState } from "react"
import { useTranslation } from "react-i18next"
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
import { SelectMenu } from "@/components/ui/select-menu"
import { Switch } from "@/components/ui/switch"
import type { HarnessSubViewContext } from "./harnessShared"

type ScheduleFormMode = "DETECT" | "REMEDIATE" | "RPA_DA"

const ENV_VAR_NAME_RE = /^[A-Za-z_][A-Za-z0-9_]*$/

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
    if (!key || !ENV_VAR_NAME_RE.test(key)) {
      throw new Error(`Invalid env var name "${key}" in credential bindings`)
    }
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
}: {
  open: boolean
  onOpenChange: (open: boolean) => void
  ctx: HarnessSubViewContext
}) {
  const { t } = useTranslation()
  const { client, busyAction, runAction } = ctx

  const [name, setName] = useState("")
  const [formMode, setFormMode] = useState<ScheduleFormMode>("DETECT")
  const [cron, setCron] = useState("interval:1800")
  const [checkCmd, setCheckCmd] = useState("")
  const [prompt, setPrompt] = useState("")
  const [daTarget, setDaTarget] = useState("")
  const [daVarsFile, setDaVarsFile] = useState("")
  const [daCredRefsText, setDaCredRefsText] = useState("")
  const [daGenerateReport, setDaGenerateReport] = useState(true)
  const [daNotifyMode, setDaNotifyMode] = useState<"on_failure" | "always">("on_failure")

  const isRpa = formMode === "RPA_DA"
  const canSubmit = Boolean(name.trim()) && (!isRpa || Boolean(daTarget.trim())) && busyAction !== "sched-create"

  const resetForm = () => {
    setName("")
    setCheckCmd("")
    setPrompt("")
    setDaTarget("")
    setDaVarsFile("")
    setDaCredRefsText("")
    setDaGenerateReport(true)
    setDaNotifyMode("on_failure")
  }

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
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
              value={name}
              onChange={(e) => setName(e.target.value)}
              placeholder={
                isRpa
                  ? t("harness.system.scheduleRpaNamePlaceholder")
                  : t("harness.system.scheduleNamePlaceholder")
              }
            />
          </div>
          <div className="grid grid-cols-2 gap-3">
            <div className="space-y-1">
              <label className="text-[11.5px] font-medium text-zinc-600 dark:text-zinc-300">
                {t("harness.system.scheduleModeLabel")}
              </label>
              <SelectMenu
                value={formMode}
                onValueChange={(v) => setFormMode(v as ScheduleFormMode)}
                options={[
                  { value: "DETECT", label: "DETECT (Read-only)" },
                  { value: "REMEDIATE", label: "REMEDIATE (Auto-fix)" },
                  { value: "RPA_DA", label: t("harness.system.scheduleModeRpaOption") },
                ]}
              />
            </div>
            <div className="space-y-1">
              <label className="text-[11.5px] font-medium text-zinc-600 dark:text-zinc-300">
                {t("harness.system.scheduleCronLabel")}
              </label>
              <Input
                value={cron}
                onChange={(e) => setCron(e.target.value)}
                placeholder="interval:1800"
                className="font-mono text-[12px]"
              />
            </div>
          </div>

          {formMode === "DETECT" && (
            <div className="space-y-1">
              <label className="text-[11.5px] font-medium text-zinc-600 dark:text-zinc-300">
                {t("harness.system.scheduleCheckCmdLabel")}
              </label>
              <Input
                value={checkCmd}
                onChange={(e) => setCheckCmd(e.target.value)}
                placeholder="git status --short"
                className="font-mono text-[12px]"
              />
            </div>
          )}

          {formMode === "REMEDIATE" && (
            <div className="space-y-1">
              <label className="text-[11.5px] font-medium text-zinc-600 dark:text-zinc-300">
                {t("harness.system.schedulePromptLabel")}
              </label>
              <Input
                value={prompt}
                onChange={(e) => setPrompt(e.target.value)}
                placeholder="Run regression tests and open a fix task if failing"
              />
            </div>
          )}

          {isRpa && (
            <div className="space-y-3 rounded-xl border border-emerald-500/20 bg-emerald-500/[0.03] p-3">
              <div className="space-y-1">
                <label className="text-[11.5px] font-medium text-zinc-600 dark:text-zinc-300">
                  {t("harness.system.scheduleDaTargetLabel")}
                </label>
                <Input
                  value={daTarget}
                  onChange={(e) => setDaTarget(e.target.value)}
                  placeholder="cases/daily-inspection.yaml"
                  className="font-mono text-[12px]"
                />
              </div>
              <div className="grid grid-cols-2 gap-3">
                <div className="space-y-1">
                  <label className="text-[11.5px] font-medium text-zinc-600 dark:text-zinc-300">
                    {t("harness.system.scheduleDaVarsFileLabel")}
                  </label>
                  <Input
                    value={daVarsFile}
                    onChange={(e) => setDaVarsFile(e.target.value)}
                    placeholder="vars/prod.yaml"
                    className="font-mono text-[12px]"
                  />
                </div>
                <div className="space-y-1">
                  <label className="text-[11.5px] font-medium text-zinc-600 dark:text-zinc-300">
                    {t("harness.system.scheduleDaNotifyLabel")}
                  </label>
                  <SelectMenu
                    value={daNotifyMode}
                    onValueChange={(v) => setDaNotifyMode(v as "on_failure" | "always")}
                    options={[
                      { value: "on_failure", label: t("harness.system.scheduleDaNotifyFailure") },
                      { value: "always", label: t("harness.system.scheduleDaNotifyAlways") },
                    ]}
                  />
                </div>
              </div>
              <div className="space-y-1">
                <label className="text-[11.5px] font-medium text-zinc-600 dark:text-zinc-300">
                  {t("harness.system.scheduleDaCredRefsLabel")}
                </label>
                <textarea
                  rows={2}
                  value={daCredRefsText}
                  onChange={(e) => setDaCredRefsText(e.target.value)}
                  placeholder={"ERP_PASSWORD=credential:v1:erp-pass\nAPI_TOKEN=env:PROD_TOKEN"}
                  className="w-full rounded-xl border border-zinc-200/90 bg-white px-3 py-2 font-mono text-[11.5px] text-zinc-800 outline-none focus:border-zinc-400 dark:border-zinc-700/80 dark:bg-zinc-900 dark:text-zinc-100"
                />
                <div className="text-[10.5px] text-zinc-400">
                  {t("harness.system.scheduleDaCredRefsHint")}
                </div>
              </div>
              <div className="flex items-center justify-between gap-2 pt-0.5">
                <span className="text-[11.5px] text-zinc-600 dark:text-zinc-300">
                  {t("harness.system.scheduleDaReportLabel")}
                </span>
                <Switch
                  checked={daGenerateReport}
                  aria-label={t("harness.system.scheduleDaReportLabel")}
                  onCheckedChange={setDaGenerateReport}
                />
              </div>
            </div>
          )}
        </div>
        <DialogFooter>
          <Button variant="ghost" size="sm" onClick={() => onOpenChange(false)}>
            {t("common.cancel")}
          </Button>
          <Button
            variant="primary"
            size="sm"
            disabled={!canSubmit}
            onClick={() =>
              void runAction(
                "sched-create",
                async () => {
                  if (isRpa) {
                    await client.createHarnessSchedule({
                      name: name.trim(),
                      mode: "DETECT",
                      cronExpression: cron.trim() || "interval:1800",
                      actionType: "do-anything",
                      daTarget: daTarget.trim(),
                      daVarsFile: daVarsFile.trim() || undefined,
                      daCredentialRefs: parseCredentialBindings(daCredRefsText),
                      daGenerateReport,
                      daNotifyMode,
                      enabled: true,
                    })
                  } else {
                    await client.createHarnessSchedule({
                      name: name.trim(),
                      mode: formMode,
                      cronExpression: cron.trim() || "interval:1800",
                      checkCommand: formMode === "DETECT" ? checkCmd.trim() || undefined : undefined,
                      prompt: formMode === "REMEDIATE" ? prompt.trim() || undefined : undefined,
                      enabled: true,
                    })
                  }
                  resetForm()
                  onOpenChange(false)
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
  )
}

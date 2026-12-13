import { AlertCircle, CheckCircle2, FileJson, Upload } from "lucide-react"
import { useState } from "react"
import { useTranslation } from "react-i18next"
import type { HarnessCenterM2Client } from "@/api/centerDispatchClient"
import type { PackageKind, PackageValidationResult } from "@/api/centerDispatchTypes"
import { AlertBanner } from "@/components/control-plane/centerPrimitives"
import { CompactModal } from "@/components/control-plane/controlPlanePrimitives"
import { Button } from "@/components/ui/button"
import { SegmentedControl } from "@/components/ui/segmented-control"

const TEMPLATES: Record<PackageKind, string> = {
  agent: JSON.stringify({
    schema: "agent-package/v1", name: "reviewer-pro", displayName: "Independent Reviewer", role: "reviewer",
    model: "gpt-4.1", reviewEligible: true, requiredTags: ["java", "review"], capabilities: ["code-review", "verification"],
  }, null, 2),
  squad: JSON.stringify({
    schema: "squad-package/v1", name: "core-delivery-squad", displayName: "Core Delivery Squad",
    leaderAgentId: "lead-architect", memberAgentIds: ["coder-java", "reviewer-pro"], requiredTags: ["java"], defaultLeaderTurnBudget: 4,
  }, null, 2),
}

export interface CenterPackageModalProps {
  open: boolean
  onOpenChange: (open: boolean) => void
  m2Client: HarnessCenterM2Client
  onInstalled: (kind: PackageKind, name: string, version: number) => Promise<void> | void
  onError: (err: unknown) => void
}

export function CenterPackageModal({ open, onOpenChange, m2Client, onInstalled, onError }: CenterPackageModalProps) {
  const { t } = useTranslation()
  const [kind, setKind] = useState<PackageKind>("agent")
  const [jsonText, setJsonText] = useState<string>(TEMPLATES.agent)
  const [parseError, setParseError] = useState<string | null>(null)
  const [validation, setValidation] = useState<PackageValidationResult | null>(null)
  const [busy, setBusy] = useState<"validate" | "install" | null>(null)

  const resetToTemplate = (nextKind: PackageKind) => {
    setKind(nextKind)
    setJsonText(TEMPLATES[nextKind])
    setParseError(null)
    setValidation(null)
  }

  const runAction = async (mode: "validate" | "install") => {
    let payload: Record<string, unknown>
    try {
      const parsed = JSON.parse(jsonText) as unknown
      if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) throw new Error("JSON object required")
      setParseError(null)
      payload = parsed as Record<string, unknown>
    } catch (err) {
      setParseError(t("centerDispatch.modal.invalidJson", { error: err instanceof Error ? err.message : String(err) }))
      return
    }
    setBusy(mode)
    try {
      if (mode === "validate") {
        setValidation(kind === "agent" ? await m2Client.validateAgentPackage(payload) : await m2Client.validateSquadPackage(payload))
      } else {
        const res = kind === "agent" ? await m2Client.installAgentPackage(payload) : await m2Client.installSquadPackage(payload)
        await onInstalled(kind, res.package.name, res.package.version)
        setValidation(null)
        onOpenChange(false)
      }
    } catch (err) {
      onError(err)
    } finally {
      setBusy(null)
    }
  }

  return (
    <CompactModal
      open={open} onOpenChange={onOpenChange} maxWidth="xl" testId="dispatch-package-modal"
      title={<span className="flex items-center gap-2"><FileJson className="h-4 w-4 text-blue-500" /><span>{t("centerDispatch.modal.title")}</span></span>}
      description={t("centerDispatch.modal.description")}
      footer={(
        <>
          <Button size="sm" variant="ghost" onClick={() => onOpenChange(false)}>{t("common.cancel")}</Button>
          <Button size="sm" variant="outline" data-testid="dispatch-package-validate-btn" disabled={busy !== null} onClick={() => void runAction("validate")}>
            <span>{busy === "validate" ? t("centerDispatch.modal.validating") : t("centerDispatch.modal.validateBtn")}</span>
          </Button>
          <Button size="sm" variant="primary" data-testid="dispatch-package-install-btn" disabled={busy !== null} onClick={() => void runAction("install")}>
            <Upload className="h-3.5 w-3.5" /><span>{busy === "install" ? t("centerDispatch.modal.installing") : t("centerDispatch.modal.installBtn")}</span>
          </Button>
        </>
      )}
    >
      <div className="flex flex-wrap items-center justify-between gap-2">
        <SegmentedControl<PackageKind> value={kind} onValueChange={resetToTemplate} testIdPrefix="dispatch-package-kind" options={[{ value: "agent", label: t("centerDispatch.modal.kindAgent") }, { value: "squad", label: t("centerDispatch.modal.kindSquad") }]} />
        <Button size="sm" variant="ghost" data-testid="dispatch-package-load-template" onClick={() => resetToTemplate(kind)}>{t("centerDispatch.modal.loadTemplate")}</Button>
      </div>
      <textarea
        data-testid="dispatch-package-json-input" value={jsonText} rows={10} placeholder={t("centerDispatch.modal.jsonPlaceholder")}
        onChange={(e) => {
          setJsonText(e.target.value)
          setParseError(null)
        }}
        className="w-full rounded-xl border border-zinc-200 bg-zinc-50 p-3 font-mono text-[12px] text-zinc-900 focus:border-blue-500 focus:outline-none dark:border-zinc-700 dark:bg-zinc-950 dark:text-zinc-100"
      />
      {parseError && <AlertBanner tone="rose" testId="dispatch-package-parse-error" icon={<AlertCircle className="h-4 w-4 shrink-0" />}>{parseError}</AlertBanner>}
      {validation && (
        <AlertBanner
          tone={validation.valid ? "emerald" : "rose"} testId="dispatch-package-validation-result"
          icon={validation.valid ? <CheckCircle2 className="h-4 w-4 shrink-0" /> : <AlertCircle className="h-4 w-4 shrink-0" />}
          title={validation.valid ? t("centerDispatch.modal.validBanner", { digest: (validation.digest || "").slice(0, 18) || "-" }) : t("centerDispatch.modal.invalidBanner", { count: validation.errors?.length ?? 0 })}
        >
          {validation.errors?.length > 0 && <ul className="mt-1 list-disc space-y-0.5 pl-5 text-[12px]">{validation.errors.map((err, idx) => <li key={idx}>{err}</li>)}</ul>}
        </AlertBanner>
      )}
    </CompactModal>
  )
}

import { AlertCircle, CheckCircle2, FileJson, Upload } from "lucide-react"
import { useState } from "react"
import { useTranslation } from "react-i18next"
import type { HarnessCenterM2Client } from "@/api/centerM2Client"
import type { PackageKind, PackageValidationResult } from "@/api/centerM2Types"
import { Button } from "@/components/ui/button"
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog"
import { SegmentedControl } from "@/components/ui/segmented-control"

const AGENT_TEMPLATE = JSON.stringify(
  {
    schema: "agent-package/v1",
    name: "reviewer-pro",
    displayName: "Independent Reviewer",
    role: "reviewer",
    model: "gpt-4.1",
    reviewEligible: true,
    requiredTags: ["java", "review"],
    capabilities: ["code-review", "verification"],
  },
  null,
  2,
)

const SQUAD_TEMPLATE = JSON.stringify(
  {
    schema: "squad-package/v1",
    name: "core-delivery-squad",
    displayName: "Core Delivery Squad",
    leaderAgentId: "lead-architect",
    memberAgentIds: ["coder-java", "reviewer-pro"],
    requiredTags: ["java"],
    defaultLeaderTurnBudget: 4,
  },
  null,
  2,
)

export interface CenterPackageModalProps {
  open: boolean
  onOpenChange: (open: boolean) => void
  m2Client: HarnessCenterM2Client
  onInstalled: (kind: PackageKind, name: string, version: number) => Promise<void> | void
  onError: (err: unknown) => void
}

export function CenterPackageModal({
  open,
  onOpenChange,
  m2Client,
  onInstalled,
  onError,
}: CenterPackageModalProps) {
  const { t } = useTranslation()
  const [kind, setKind] = useState<PackageKind>("agent")
  const [jsonText, setJsonText] = useState<string>(AGENT_TEMPLATE)
  const [parseError, setParseError] = useState<string | null>(null)
  const [validation, setValidation] = useState<PackageValidationResult | null>(null)
  const [busy, setBusy] = useState<"validate" | "install" | null>(null)

  const handleKindChange = (nextKind: PackageKind) => {
    setKind(nextKind)
    setValidation(null)
    setParseError(null)
    setJsonText(nextKind === "agent" ? AGENT_TEMPLATE : SQUAD_TEMPLATE)
  }

  const parseJsonPayload = (): Record<string, unknown> | null => {
    try {
      const parsed = JSON.parse(jsonText) as unknown
      if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
        setParseError(t("centerDispatch.modal.invalidJson", { error: "JSON object required" }))
        return null
      }
      setParseError(null)
      return parsed as Record<string, unknown>
    } catch (err) {
      setParseError(
        t("centerDispatch.modal.invalidJson", {
          error: err instanceof Error ? err.message : String(err),
        }),
      )
      return null
    }
  }

  const handleValidate = async () => {
    const payload = parseJsonPayload()
    if (!payload) return
    setBusy("validate")
    try {
      const res =
        kind === "agent"
          ? await m2Client.validateAgentPackage(payload)
          : await m2Client.validateSquadPackage(payload)
      setValidation(res)
    } catch (err) {
      onError(err)
    } finally {
      setBusy(null)
    }
  }

  const handleInstall = async () => {
    const payload = parseJsonPayload()
    if (!payload) return
    setBusy("install")
    try {
      if (kind === "agent") {
        const res = await m2Client.installAgentPackage(payload)
        await onInstalled("agent", res.package.name, res.package.version)
      } else {
        const res = await m2Client.installSquadPackage(payload)
        await onInstalled("squad", res.package.name, res.package.version)
      }
      setValidation(null)
      onOpenChange(false)
    } catch (err) {
      onError(err)
    } finally {
      setBusy(null)
    }
  }

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent data-testid="dispatch-package-modal" className="max-w-xl">
        <DialogHeader>
          <DialogTitle className="flex items-center gap-2">
            <FileJson className="h-4 w-4 text-blue-500" />
            <span>{t("centerDispatch.modal.title")}</span>
          </DialogTitle>
          <DialogDescription>{t("centerDispatch.modal.description")}</DialogDescription>
        </DialogHeader>

        <div className="space-y-3">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <SegmentedControl<PackageKind>
              value={kind}
              onValueChange={handleKindChange}
              testIdPrefix="dispatch-package-kind"
              options={[
                { value: "agent", label: t("centerDispatch.modal.kindAgent") },
                { value: "squad", label: t("centerDispatch.modal.kindSquad") },
              ]}
            />
            <Button
              size="sm"
              variant="ghost"
              data-testid="dispatch-package-load-template"
              onClick={() => {
                setJsonText(kind === "agent" ? AGENT_TEMPLATE : SQUAD_TEMPLATE)
                setParseError(null)
                setValidation(null)
              }}
            >
              {t("centerDispatch.modal.loadTemplate")}
            </Button>
          </div>

          <textarea
            data-testid="dispatch-package-json-input"
            value={jsonText}
            onChange={(e) => {
              setJsonText(e.target.value)
              setParseError(null)
            }}
            rows={10}
            placeholder={t("centerDispatch.modal.jsonPlaceholder")}
            className="w-full rounded-xl border border-zinc-200 bg-zinc-50 p-3 font-mono text-[12px] text-zinc-900 focus:border-blue-500 focus:outline-none dark:border-zinc-700 dark:bg-zinc-950 dark:text-zinc-100"
          />

          {parseError && (
            <div
              data-testid="dispatch-package-parse-error"
              className="flex items-center gap-2 rounded-xl border border-rose-300/80 bg-rose-50 px-3 py-2 text-[12px] text-rose-700 dark:border-rose-500/40 dark:bg-rose-500/10 dark:text-rose-300"
            >
              <AlertCircle className="h-4 w-4 shrink-0" />
              <span>{parseError}</span>
            </div>
          )}

          {validation && (
            <div
              data-testid="dispatch-package-validation-result"
              className={`rounded-xl border px-3 py-2 text-[12px] ${
                validation.valid
                  ? "border-emerald-300/80 bg-emerald-50 text-emerald-800 dark:border-emerald-500/40 dark:bg-emerald-500/10 dark:text-emerald-200"
                  : "border-rose-300/80 bg-rose-50 text-rose-800 dark:border-rose-500/40 dark:bg-rose-500/10 dark:text-rose-200"
              }`}
            >
              <div className="flex items-center gap-1.5 font-medium">
                {validation.valid ? (
                  <CheckCircle2 className="h-4 w-4 shrink-0" />
                ) : (
                  <AlertCircle className="h-4 w-4 shrink-0" />
                )}
                <span>
                  {validation.valid
                    ? t("centerDispatch.modal.validBanner", {
                        digest: (validation.digest || "").slice(0, 18) || "-",
                      })
                    : t("centerDispatch.modal.invalidBanner", {
                        count: validation.errors?.length ?? 0,
                      })}
                </span>
              </div>
              {validation.errors?.length > 0 && (
                <ul className="mt-1 list-disc space-y-0.5 pl-5 text-[11.5px]">
                  {validation.errors.map((err, idx) => (
                    <li key={idx}>{err}</li>
                  ))}
                </ul>
              )}
            </div>
          )}
        </div>

        <DialogFooter>
          <Button size="sm" variant="ghost" onClick={() => onOpenChange(false)}>
            {t("common.cancel")}
          </Button>
          <Button
            size="sm"
            variant="outline"
            data-testid="dispatch-package-validate-btn"
            disabled={busy !== null}
            onClick={() => void handleValidate()}
          >
            <span>
              {busy === "validate"
                ? t("centerDispatch.modal.validating")
                : t("centerDispatch.modal.validateBtn")}
            </span>
          </Button>
          <Button
            size="sm"
            variant="primary"
            data-testid="dispatch-package-install-btn"
            disabled={busy !== null}
            onClick={() => void handleInstall()}
          >
            <Upload className="h-3.5 w-3.5" />
            <span>
              {busy === "install"
                ? t("centerDispatch.modal.installing")
                : t("centerDispatch.modal.installBtn")}
            </span>
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  )
}

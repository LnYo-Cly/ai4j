import { ArrowLeft, ArrowRight, Plus } from "lucide-react"
import { useEffect, useState } from "react"
import { useTranslation } from "react-i18next"
import type { CenterProfile } from "@/api/centerTypes"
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
import type { ProjectLedgerBinding } from "@/lib/nextGenCenterStore"
import type { PreviewProjectRecord, ProjectLedgerMode } from "@/types/nextGenPreview"

interface BindProjectLedgerWizardProps {
  project: PreviewProjectRecord | null
  currentMode: ProjectLedgerMode
  currentCenterId: string | null
  currentProjectKey: string
  remoteCenters: CenterProfile[]
  onClose: () => void
  onSaveBinding: (projectId: string, binding: ProjectLedgerBinding) => void
  onRequestAddCenter: (resumeProjectId: string) => void
}

export function BindProjectLedgerWizard({
  project,
  currentMode,
  currentCenterId,
  currentProjectKey,
  remoteCenters,
  onClose,
  onSaveBinding,
  onRequestAddCenter,
}: BindProjectLedgerWizardProps) {
  const { t } = useTranslation()
  const [step, setStep] = useState<1 | 2>(1)
  const [choice, setChoice] = useState<string>("local")
  const [projectKey, setProjectKey] = useState("")

  useEffect(() => {
    if (!project) return
    setStep(1)
    if (currentMode === "remote" && currentCenterId) {
      setChoice(currentCenterId)
    } else {
      setChoice(currentMode)
    }
    setProjectKey(currentProjectKey || project.name)
  }, [project, currentMode, currentCenterId, currentProjectKey])

  const isRemoteChoice = choice !== "none" && choice !== "local"
  const chosenCenter = remoteCenters.find((c) => c.id === choice) ?? null

  const handlePrimaryStep1 = () => {
    if (!project) return
    if (!isRemoteChoice) {
      onSaveBinding(project.id, {
        mode: choice === "none" ? "none" : "local",
        centerId: null,
        projectKey: project.name,
      })
      onClose()
      return
    }
    setStep(2)
  }

  const handleFinishStep2 = () => {
    if (!project || !chosenCenter) return
    onSaveBinding(project.id, {
      mode: "remote",
      centerId: chosenCenter.id,
      projectKey: projectKey.trim() || project.name,
    })
    onClose()
  }

  return (
    <Dialog open={Boolean(project)} onOpenChange={(next) => !next && onClose()}>
      <DialogContent data-testid="nextgen-project-sync-modal" className="max-w-md">
        <DialogHeader>
          <div className="text-[11px] text-[var(--ai4j-text-dim)]">
            {isRemoteChoice
              ? step === 1
                ? t("nextGenPreview.centers.step1Indicator")
                : t("nextGenPreview.centers.step2Indicator")
              : t("nextGenPreview.centers.bindModalKicker")}
          </div>
          <DialogTitle>
            {step === 1
              ? t("nextGenPreview.centers.bindStep1Title", { name: project?.name ?? "" })
              : t("nextGenPreview.centers.bindStep2Title", { center: chosenCenter?.name ?? "" })}
          </DialogTitle>
          <DialogDescription>
            {step === 1
              ? t("nextGenPreview.centers.bindStep1Desc")
              : t("nextGenPreview.centers.bindStep2Desc")}
          </DialogDescription>
        </DialogHeader>

        {step === 1 ? (
          <div className="mt-4 divide-y divide-[var(--ai4j-border-subtle)] border-y border-[var(--ai4j-border-subtle)] text-[12.5px]">
            <label className="flex cursor-pointer items-center gap-2.5 py-2.5">
              <input
                type="radio"
                name="nextgen-ledger-source"
                value="none"
                checked={choice === "none"}
                onChange={() => setChoice("none")}
              />
              <div>
                <div className="font-medium text-[var(--ai4j-text-primary)]">
                  {t("nextGenPreview.centers.sourceNoneTitle")}
                </div>
                <div className="text-[11.5px] text-[var(--ai4j-text-muted)]">
                  {t("nextGenPreview.centers.sourceNoneDesc")}
                </div>
              </div>
            </label>
            <label className="flex cursor-pointer items-center gap-2.5 py-2.5">
              <input
                type="radio"
                name="nextgen-ledger-source"
                value="local"
                checked={choice === "local"}
                onChange={() => setChoice("local")}
              />
              <div>
                <div className="font-medium text-[var(--ai4j-text-primary)]">
                  {t("nextGenPreview.centers.sourceLocalTitle")}
                </div>
                <div className="text-[11.5px] text-[var(--ai4j-text-muted)]">
                  {t("nextGenPreview.centers.sourceLocalDesc")}
                </div>
              </div>
            </label>
            {remoteCenters.map((center) => (
              <label key={center.id} className="flex cursor-pointer items-center gap-2.5 py-2.5">
                <input
                  type="radio"
                  name="nextgen-ledger-source"
                  value={center.id}
                  checked={choice === center.id}
                  onChange={() => setChoice(center.id)}
                />
                <div className="min-w-0">
                  <div className="truncate font-medium text-[var(--ai4j-text-primary)]">
                    {center.name}
                  </div>
                  <div className="truncate font-mono text-[11px] text-[var(--ai4j-text-muted)]">
                    {center.baseUrl}
                  </div>
                </div>
              </label>
            ))}
          </div>
        ) : (
          <div className="mt-4 space-y-2.5 text-[12.5px]">
            <label className="block text-[11.5px] text-[var(--ai4j-text-muted)]">
              {t("nextGenPreview.modals.projectKeyLabel")}
            </label>
            <Input
              data-testid="wizard-bind-project-key"
              value={projectKey}
              onChange={(e) => setProjectKey(e.target.value)}
              placeholder={project?.name}
              autoFocus
            />
          </div>
        )}

        <DialogFooter className="mt-4 flex items-center justify-between sm:justify-between">
          {step === 1 ? (
            <button
              type="button"
              data-testid="wizard-bind-add-center"
              onClick={() => project && onRequestAddCenter(project.id)}
              className="inline-flex items-center gap-1 text-[12px] text-[var(--ai4j-accent)] hover:underline cursor-pointer"
            >
              <Plus className="h-3.5 w-3.5" />
              <span>{t("nextGenPreview.centers.addNewCenterLink")}</span>
            </button>
          ) : (
            <Button size="sm" variant="ghost" onClick={() => setStep(1)}>
              <ArrowLeft className="h-3.5 w-3.5" />
              <span>{t("nextGenPreview.centers.prevStep")}</span>
            </Button>
          )}

          <div className="flex items-center gap-2">
            <Button size="sm" variant="ghost" onClick={onClose}>
              {t("nextGenPreview.modals.cancel")}
            </Button>
            {step === 1 ? (
              <Button
                size="sm"
                variant="primary"
                data-testid={isRemoteChoice ? "wizard-bind-next" : "wizard-bind-save"}
                onClick={handlePrimaryStep1}
              >
                <span>
                  {isRemoteChoice
                    ? t("nextGenPreview.centers.nextStep")
                    : t("nextGenPreview.modals.save")}
                </span>
                {isRemoteChoice && <ArrowRight className="h-3.5 w-3.5" />}
              </Button>
            ) : (
              <Button
                size="sm"
                variant="primary"
                data-testid="wizard-bind-finish"
                onClick={handleFinishStep2}
              >
                {t("nextGenPreview.centers.finishBind")}
              </Button>
            )}
          </div>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  )
}

import { ArrowRight, Check, CheckCircle2, Copy, FolderPlus, Laptop, ShieldCheck } from "lucide-react"
import { useState } from "react"
import { useTranslation } from "react-i18next"
import type { HubBootstrapStatus } from "@/api/centerTypes"
import { Button } from "@/components/ui/button"

export interface HubOnboardingEmptyStateProps {
  hubOrigin: string
  isTenantAdmin: boolean
  bootstrapStatus: HubBootstrapStatus | null
  projectCount: number
  onOpenAccounts: () => void
  onOpenCreateProject: () => void
  onOpenJoinWizard?: () => void
  onToast: (msg: string) => void
}

export function HubOnboardingEmptyState({
  hubOrigin,
  isTenantAdmin,
  bootstrapStatus,
  projectCount,
  onOpenAccounts,
  onOpenCreateProject,
  onOpenJoinWizard,
  onToast,
}: HubOnboardingEmptyStateProps) {
  const { t } = useTranslation()
  const [copiedUrl, setCopiedUrl] = useState(false)
  const rootHandedOver = Boolean(bootstrapStatus && !bootstrapStatus.rootActive)
  const hasProject = projectCount > 0

  const handleCopyUrl = async () => {
    try {
      await navigator.clipboard.writeText(hubOrigin)
      setCopiedUrl(true)
      onToast(t("common.copied"))
      window.setTimeout(() => setCopiedUrl(false), 1800)
    } catch {
      onToast(hubOrigin)
    }
  }

  return (
    <div
      data-testid="hub-onboarding-empty"
      className="flex min-h-0 flex-1 items-center justify-center overflow-y-auto p-6 sm:p-10"
    >
      <div className="w-full max-w-2xl space-y-6">
        <div className="space-y-1.5">
          <h1 className="text-lg font-semibold tracking-tight text-[var(--ai4j-text-primary)]">
            {t("center.hubConsole.onboardingTitle")}
          </h1>
          <p className="text-sm text-[var(--ai4j-text-muted)]">
            {t("center.hubConsole.onboardingSubtitle")}
          </p>
        </div>

        <div className="divide-y divide-[var(--ai4j-border-subtle)] overflow-hidden rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] shadow-[var(--ai4j-shadow-sm)]">
          {isTenantAdmin && (
            <div className="flex flex-wrap items-center justify-between gap-4 p-4 sm:px-5">
              <div className="flex min-w-0 flex-1 items-start gap-3">
                <div
                  className={`mt-0.5 flex h-7 w-7 shrink-0 items-center justify-center rounded-full ${
                    rootHandedOver
                      ? "bg-[var(--radix-green-3)] text-[var(--radix-green-11)]"
                      : "bg-[var(--radix-amber-3)] text-[var(--radix-amber-11)]"
                  }`}
                >
                  {rootHandedOver ? <CheckCircle2 className="h-4 w-4" /> : <ShieldCheck className="h-4 w-4" />}
                </div>
                <div className="min-w-0 space-y-0.5">
                  <div className="text-sm font-medium text-[var(--ai4j-text-primary)]">
                    {t("center.hubConsole.onboardingStep1Title")}
                  </div>
                  <p className="text-xs leading-relaxed text-[var(--ai4j-text-muted)]">
                    {rootHandedOver
                      ? t("center.hubConsole.onboardingStep1Done")
                      : t("center.hubConsole.onboardingStep1Desc")}
                  </p>
                </div>
              </div>
              {!rootHandedOver && (
                <Button size="sm" variant="outline" onClick={onOpenAccounts}>
                  <span>{t("center.hubConsole.onboardingStep1Action")}</span>
                  <ArrowRight className="h-3.5 w-3.5" />
                </Button>
              )}
            </div>
          )}

          <div className="flex flex-wrap items-center justify-between gap-4 p-4 sm:px-5">
            <div className="flex min-w-0 flex-1 items-start gap-3">
              <div
                className={`mt-0.5 flex h-7 w-7 shrink-0 items-center justify-center rounded-full ${
                  hasProject
                    ? "bg-[var(--radix-green-3)] text-[var(--radix-green-11)]"
                    : "bg-[var(--ai4j-surface-2)] text-[var(--ai4j-text-secondary)]"
                }`}
              >
                {hasProject ? <CheckCircle2 className="h-4 w-4" /> : <FolderPlus className="h-4 w-4" />}
              </div>
              <div className="min-w-0 space-y-0.5">
                <div className="text-sm font-medium text-[var(--ai4j-text-primary)]">
                  {t("center.hubConsole.onboardingStep2Title")}
                </div>
                <p className="text-xs leading-relaxed text-[var(--ai4j-text-muted)]">
                  {t("center.hubConsole.onboardingStep2Desc")}
                </p>
              </div>
            </div>
            {isTenantAdmin && (
              <Button size="sm" variant="primary" data-testid="hub-onboarding-create-project" onClick={onOpenCreateProject}>
                <FolderPlus className="h-3.5 w-3.5" />
                <span>{t("center.hubConsole.registerProjectAction")}</span>
              </Button>
            )}
          </div>

          <div className="flex flex-wrap items-center justify-between gap-4 p-4 sm:px-5">
            <div className="flex min-w-0 flex-1 items-start gap-3">
              <div className="mt-0.5 flex h-7 w-7 shrink-0 items-center justify-center rounded-full bg-[var(--ai4j-surface-2)] text-[var(--ai4j-text-secondary)]">
                <Laptop className="h-4 w-4" />
              </div>
              <div className="min-w-0 flex-1 space-y-1.5">
                <div className="text-sm font-medium text-[var(--ai4j-text-primary)]">
                  {t("center.hubConsole.onboardingStep3Title")}
                </div>
                <p className="text-xs leading-relaxed text-[var(--ai4j-text-muted)]">
                  {t("center.hubConsole.onboardingStep3Desc")}
                </p>
                <div className="flex max-w-md items-center gap-1.5 rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-2.5 py-1.5">
                  <code className="min-w-0 flex-1 truncate font-mono text-xs text-[var(--ai4j-text-primary)]">
                    {hubOrigin}
                  </code>
                  <Button size="sm" variant="ghost" className="h-6 px-2 text-xs" onClick={() => void handleCopyUrl()}>
                    {copiedUrl ? <Check className="h-3 w-3 text-[var(--radix-green-11)]" /> : <Copy className="h-3 w-3" />}
                    <span>{copiedUrl ? t("common.copied") : t("common.copy")}</span>
                  </Button>
                </div>
                {onOpenJoinWizard && (
                  <div className="flex flex-wrap items-center gap-2 pt-1">
                    <span className="text-xs text-[var(--ai4j-text-muted)]">{t("collabJoin.joinLinkedHint")}</span>
                    <Button
                      size="sm"
                      variant="outline"
                      data-testid="hub-onboarding-join-invite"
                      onClick={onOpenJoinWizard}
                    >
                      <span>{t("collabJoin.openJoin")}</span>
                      <ArrowRight className="h-3.5 w-3.5" />
                    </Button>
                  </div>
                )}
              </div>
            </div>
          </div>
        </div>
      </div>
    </div>
  )
}


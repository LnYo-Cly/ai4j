import { ArrowLeft, ChevronRight, Plus, Trash2 } from "lucide-react"
import { useState } from "react"
import { useTranslation } from "react-i18next"
import type { CenterProfile } from "@/api/centerTypes"
import { CenterOpsPanel } from "@/components/control-plane/CenterOpsPanel"
import { Button } from "@/components/ui/button"
import type { MeshHttpTransport } from "@/services/meshClient"

interface NextGenCentersViewProps {
  remoteCenters: CenterProfile[]
  daemonClient?: MeshHttpTransport
  onOpenAddCenter: () => void
  onRemoveCenter: (centerId: string) => void
  onOpenLocalHubDrawer: () => void
  onToast: (message: string) => void
}

export function NextGenCentersView({
  remoteCenters,
  daemonClient,
  onOpenAddCenter,
  onRemoveCenter,
  onOpenLocalHubDrawer,
  onToast,
}: NextGenCentersViewProps) {
  const { t } = useTranslation()
  const [selectedCenterId, setSelectedCenterId] = useState<string | null>(null)

  const selectedCenter = remoteCenters.find((c) => c.id === selectedCenterId) ?? null

  // Action-driven drill-in: ONLY load CenterOpsPanel when user explicitly opens one remote center
  if (selectedCenter) {
    return (
      <div
        data-testid="nextgen-center-detail"
        className="flex min-h-0 flex-1 flex-col overflow-hidden"
      >
        <div className="flex shrink-0 flex-wrap items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] px-6 py-2.5 text-[12.5px]">
          <div className="flex min-w-0 items-center gap-3">
            <button
              type="button"
              data-testid="nextgen-center-back-btn"
              onClick={() => setSelectedCenterId(null)}
              className="inline-flex items-center gap-1 text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
            >
              <ArrowLeft className="h-3.5 w-3.5" />
              <span>{t("nextGenPreview.centers.backToList")}</span>
            </button>
            <span className="text-[var(--ai4j-border-strong)]">/</span>
            <span className="truncate font-semibold text-[var(--ai4j-text-primary)]">
              {selectedCenter.name}
            </span>
            <span className="hidden truncate font-mono text-[11px] text-[var(--ai4j-text-dim)] sm:inline">
              {selectedCenter.baseUrl}
            </span>
          </div>
          <Button
            size="sm"
            variant="ghost"
            data-testid="nextgen-center-remove-btn"
            onClick={() => {
              onRemoveCenter(selectedCenter.id)
              setSelectedCenterId(null)
            }}
          >
            <Trash2 className="h-3.5 w-3.5 text-rose-500" />
            <span className="text-rose-600 dark:text-rose-400">
              {t("nextGenPreview.centers.removeCenter")}
            </span>
          </Button>
        </div>
        <div className="flex min-h-0 flex-1 flex-col overflow-hidden">
          <CenterOpsPanel
            key={selectedCenter.id}
            daemonClient={daemonClient}
            initialProfiles={[selectedCenter]}
            onToast={onToast}
          />
        </div>
      </div>
    )
  }

  // Ultra-quiet default list: Local Ledger ALWAYS available + manually added Remote Centers (0..N)
  return (
    <div
      data-testid="nextgen-centers-list"
      className="min-h-0 flex-1 overflow-y-auto px-6 py-5"
    >
      <div className="mx-auto max-w-3xl space-y-5">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div>
            <h3 className="text-[14px] font-semibold text-[var(--ai4j-text-primary)]">
              {t("nextGenPreview.centers.title")}
            </h3>
            <p className="mt-0.5 text-[12px] text-[var(--ai4j-text-muted)]">
              {t("nextGenPreview.centers.subtitle")}
            </p>
          </div>
          <Button
            size="sm"
            variant="primary"
            data-testid="nextgen-add-center-btn"
            onClick={onOpenAddCenter}
          >
            <Plus className="h-3.5 w-3.5" />
            <span>{t("nextGenPreview.centers.addRemoteCenter")}</span>
          </Button>
        </div>

        <div className="divide-y divide-[var(--ai4j-border-subtle)] border-y border-[var(--ai4j-border-subtle)] text-[12.5px]">
          {/* Always-on Local Built-in Ledger */}
          <div
            data-testid="nextgen-local-ledger-row"
            className="flex items-center justify-between gap-3 py-3.5"
          >
            <div className="flex min-w-0 items-center gap-2.5">
              <span className="h-2 w-2 shrink-0 rounded-full bg-emerald-500" />
              <div className="min-w-0">
                <div className="font-medium text-[var(--ai4j-text-primary)]">
                  {t("nextGenPreview.centers.localDefaultTitle")}
                </div>
                <div className="mt-0.5 text-[11.5px] text-[var(--ai4j-text-muted)]">
                  {t("nextGenPreview.centers.localDefaultDesc")}
                </div>
              </div>
            </div>
            <span className="shrink-0 text-[11.5px] font-medium text-emerald-600 dark:text-emerald-400">
              {t("nextGenPreview.centers.localRunning")}
            </span>
          </div>

          {/* Manually Added Remote Centers */}
          {remoteCenters.map((center) => {
            const signedIn = Boolean(center.accessToken)
            return (
              <button
                key={center.id}
                type="button"
                data-testid={`nextgen-remote-center-${center.id}`}
                onClick={() => setSelectedCenterId(center.id)}
                className="flex w-full items-center justify-between gap-3 px-1 py-3.5 text-left transition-colors hover:bg-[var(--ai4j-surface-1)] cursor-pointer"
              >
                <div className="flex min-w-0 items-center gap-2.5">
                  <span
                    className={`h-2 w-2 shrink-0 rounded-full ${signedIn ? "bg-emerald-500" : "bg-amber-500"}`}
                  />
                  <div className="min-w-0">
                    <div className="flex flex-wrap items-center gap-2">
                      <span className="truncate font-medium text-[var(--ai4j-text-primary)]">
                        {center.name}
                      </span>
                      <span className="truncate font-mono text-[11px] text-[var(--ai4j-text-dim)]">
                        {center.baseUrl}
                      </span>
                    </div>
                    <div className="mt-0.5 text-[11.5px] text-[var(--ai4j-text-muted)]">
                      {center.tenantId ? `tenant: ${center.tenantId} · ` : ""}
                      {signedIn
                        ? t("nextGenPreview.centers.connectedHint")
                        : t("nextGenPreview.centers.pendingAuthHint")}
                    </div>
                  </div>
                </div>
                <span className="inline-flex shrink-0 items-center gap-1 text-[11.5px] text-[var(--ai4j-text-muted)]">
                  <span>
                    {signedIn
                      ? t("nextGenPreview.centers.statusConnected")
                      : t("nextGenPreview.centers.statusConfigured")}
                  </span>
                  <ChevronRight className="h-3.5 w-3.5" />
                </span>
              </button>
            )
          })}
        </div>

        {/* Low-frequency Local Hub & EasyTier Mesh entry tucked quietly at bottom */}
        <div className="flex flex-wrap items-center justify-between gap-2 pt-1 text-[12px] text-[var(--ai4j-text-muted)]">
          <span>{t("nextGenPreview.centers.localHubPrompt")}</span>
          <button
            type="button"
            data-testid="nextgen-open-local-hub-btn"
            onClick={onOpenLocalHubDrawer}
            className="inline-flex items-center gap-0.5 font-medium text-[var(--ai4j-accent)] hover:underline cursor-pointer"
          >
            <span>{t("nextGenPreview.centers.openLocalHubAction")}</span>
            <ChevronRight className="h-3.5 w-3.5" />
          </button>
        </div>
      </div>
    </div>
  )
}

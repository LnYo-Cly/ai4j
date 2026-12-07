import { ArrowLeft, ArrowRight, ExternalLink, Loader2 } from "lucide-react"
import { useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { DEFAULT_CENTER_BASE_PATH, HarnessCenterClient } from "@/api/centerClient"
import type {
  AuthCapabilityManifest,
  AuthMethodsDiscoveryResponse,
  CenterProfile,
} from "@/api/centerTypes"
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
import {
  type WizardAuthField,
  buildWizardLoginPayload,
  inferCenterDisplayName,
  normalizeCenterUrl,
  pickPrimaryAuthManifest,
  resolveWizardAuthFields,
} from "@/lib/nextGenCenterStore"

export { BindProjectLedgerWizard } from "./NextGenBindProjectWizard"

interface AddRemoteCenterWizardProps {
  open: boolean
  initialUrl?: string
  onClose: () => void
  onConnected: (profile: CenterProfile) => void
  onToast: (message: string) => void
}

const OFFLINE_FALLBACK_METHODS: AuthCapabilityManifest[] = [
  {
    providerId: "oidc-sso",
    displayName: "OIDC / SSO",
    authMode: "OIDC_SSO",
    loginSupported: true,
    logoutSupported: true,
    tokenRevocationSupported: false,
    directorySupported: false,
    multiTenantSupported: false,
    loginFields: ["token"],
    metadata: {},
  },
  {
    providerId: "password-token",
    displayName: "Password / Token",
    authMode: "PASSWORD_TOKEN",
    loginSupported: true,
    logoutSupported: true,
    tokenRevocationSupported: false,
    directorySupported: false,
    multiTenantSupported: true,
    loginFields: ["tenantId", "username", "password"],
    metadata: {},
  },
  {
    providerId: "local-single-owner",
    displayName: "Single Owner (No Password)",
    authMode: "LOCAL_SINGLE_OWNER",
    loginSupported: true,
    logoutSupported: true,
    tokenRevocationSupported: false,
    directorySupported: false,
    multiTenantSupported: false,
    loginFields: [],
    metadata: {},
  },
]

export function AddRemoteCenterWizard({
  open,
  initialUrl = "",
  onClose,
  onConnected,
  onToast,
}: AddRemoteCenterWizardProps) {
  const { t } = useTranslation()
  const [step, setStep] = useState<1 | 2>(1)
  const [urlInput, setUrlInput] = useState(initialUrl)
  const [probing, setProbing] = useState(false)
  const [submitting, setSubmitting] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [offlineFallback, setOfflineFallback] = useState(false)
  const [discovery, setDiscovery] = useState<AuthMethodsDiscoveryResponse | null>(null)
  const [selectedProviderId, setSelectedProviderId] = useState("")
  const [manualTokenMode, setManualTokenMode] = useState(false)
  const [fieldValues, setFieldValues] = useState<Partial<Record<WizardAuthField, string>>>({})

  useEffect(() => {
    if (!open) return
    setStep(1)
    setUrlInput(initialUrl)
    setProbing(false)
    setSubmitting(false)
    setError(null)
    setOfflineFallback(false)
    setDiscovery(null)
    setSelectedProviderId("")
    setManualTokenMode(false)
    setFieldValues({})
  }, [open, initialUrl])

  const normalizedUrl = useMemo(() => normalizeCenterUrl(urlInput), [urlInput])
  const methods = discovery?.methods ?? []
  const activeManifest = useMemo(
    () => pickPrimaryAuthManifest(discovery, selectedProviderId),
    [discovery, selectedProviderId],
  )
  const activeFields = useMemo(
    () => resolveWizardAuthFields(activeManifest, { manualToken: manualTokenMode }),
    [activeManifest, manualTokenMode],
  )

  const handleNextStep = async () => {
    if (!normalizedUrl) {
      setError(t("nextGenPreview.centers.urlRequired"))
      return
    }
    setProbing(true)
    setError(null)
    setOfflineFallback(false)
    try {
      const client = new HarnessCenterClient({
        baseUrl: normalizedUrl,
        basePath: DEFAULT_CENTER_BASE_PATH,
      })
      const res = await client.discoverAuthMethods()
      const picked = pickPrimaryAuthManifest(res)
      setDiscovery(res)
      setSelectedProviderId(picked?.providerId ?? "")
      setManualTokenMode(false)
      setFieldValues({})
      setStep(2)
    } catch (err) {
      setError(err instanceof Error ? err.message : t("nextGenPreview.centers.probeFailed"))
      setOfflineFallback(true)
    } finally {
      setProbing(false)
    }
  }

  const handleProceedManual = () => {
    const fallbackDiscovery: AuthMethodsDiscoveryResponse = {
      methods: OFFLINE_FALLBACK_METHODS,
      multiTenant: true,
      minEdgeProtocolVersion: 1,
      currentEdgeProtocolVersion: 1,
    }
    setDiscovery(fallbackDiscovery)
    setSelectedProviderId(OFFLINE_FALLBACK_METHODS[0].providerId)
    setManualTokenMode(false)
    setFieldValues({})
    setError(null)
    setStep(2)
  }

  const handleFinishConnect = async () => {
    if (!normalizedUrl || !activeManifest) return
    if (
      activeManifest.authMode === "OIDC_SSO" &&
      !manualTokenMode &&
      activeManifest.interactiveLoginUrl
    ) {
      window.open(activeManifest.interactiveLoginUrl, "_blank", "noopener,noreferrer")
      onToast(t("nextGenPreview.centers.ssoOpenedHint"))
      setManualTokenMode(true)
      return
    }
    setSubmitting(true)
    setError(null)
    const displayName = inferCenterDisplayName(normalizedUrl)
    try {
      if (offlineFallback) {
        const profile: CenterProfile = {
          id: `center-${Date.now()}`,
          name: displayName,
          baseUrl: normalizedUrl,
          basePath: DEFAULT_CENTER_BASE_PATH,
          tenantId: fieldValues.tenantId?.trim() || undefined,
          providerId: activeManifest.providerId,
          accessToken: fieldValues.token?.trim() || undefined,
          isSameOrigin: false,
        }
        onConnected(profile)
        onToast(t("nextGenPreview.centers.savedOfflineToast", { name: displayName }))
        onClose()
        return
      }
      const client = new HarnessCenterClient({
        baseUrl: normalizedUrl,
        basePath: DEFAULT_CENTER_BASE_PATH,
        tenantId: fieldValues.tenantId?.trim() || undefined,
      })
      const session = await client.login(buildWizardLoginPayload(activeManifest, fieldValues))
      const profile: CenterProfile = {
        id: `center-${Date.now()}`,
        name: displayName,
        baseUrl: normalizedUrl,
        basePath: DEFAULT_CENTER_BASE_PATH,
        tenantId: session.principal.tenantId || fieldValues.tenantId?.trim() || undefined,
        providerId: activeManifest.providerId,
        accessToken: session.accessToken,
        principal: session.principal,
        isSameOrigin: false,
        lastConnectedAt: Date.now(),
      }
      onConnected(profile)
      onToast(t("nextGenPreview.centers.connectedToast", { name: displayName }))
      onClose()
    } catch (err) {
      setError(err instanceof Error ? err.message : t("nextGenPreview.centers.loginFailed"))
    } finally {
      setSubmitting(false)
    }
  }

  const fieldLabel = (field: WizardAuthField) => {
    if (field === "tenantId") return t("nextGenPreview.centers.fieldTenant")
    if (field === "username") return t("nextGenPreview.centers.fieldUsername")
    if (field === "password") return t("nextGenPreview.centers.fieldPassword")
    return t("nextGenPreview.centers.fieldToken")
  }

  return (
    <Dialog open={open} onOpenChange={(next) => !next && onClose()}>
      <DialogContent data-testid="nextgen-add-center-wizard" className="max-w-md">
        <DialogHeader>
          <div className="text-[11px] text-[var(--ai4j-text-dim)]">
            {step === 1
              ? t("nextGenPreview.centers.step1Indicator")
              : t("nextGenPreview.centers.step2Indicator")}
          </div>
          <DialogTitle>
            {step === 1
              ? t("nextGenPreview.centers.wizardStep1Title")
              : inferCenterDisplayName(normalizedUrl)}
          </DialogTitle>
          <DialogDescription>
            {step === 1 ? t("nextGenPreview.centers.wizardStep1Desc") : normalizedUrl}
          </DialogDescription>
        </DialogHeader>

        {step === 1 ? (
          <div className="mt-4 space-y-3 text-[12.5px]">
            <div>
              <Input
                data-testid="wizard-center-url"
                value={urlInput}
                onChange={(e) => {
                  setUrlInput(e.target.value)
                  if (error) setError(null)
                }}
                onKeyDown={(e) => {
                  if (e.key === "Enter") {
                    e.preventDefault()
                    void handleNextStep()
                  }
                }}
                placeholder="https://hub.company.internal"
                autoFocus
              />
            </div>
            {error && (
              <div className="space-y-2 border-l-2 border-amber-500 pl-3 py-1 text-[12px] text-amber-700 dark:text-amber-300">
                <div>{error}</div>
                {offlineFallback && (
                  <button
                    type="button"
                    data-testid="wizard-center-offline-next"
                    onClick={handleProceedManual}
                    className="font-medium underline hover:opacity-80 cursor-pointer"
                  >
                    {t("nextGenPreview.centers.proceedManualFallback")}
                  </button>
                )}
              </div>
            )}
          </div>
        ) : (
          <div className="mt-4 space-y-3.5 text-[12.5px]">
            {methods.length > 1 && (
              <div>
                <label className="mb-1 block text-[11.5px] text-[var(--ai4j-text-muted)]">
                  {t("nextGenPreview.centers.authMethodLabel")}
                </label>
                <select
                  data-testid="wizard-auth-method-select"
                  value={activeManifest?.providerId ?? ""}
                  onChange={(e) => {
                    setSelectedProviderId(e.target.value)
                    setManualTokenMode(false)
                    setFieldValues({})
                    setError(null)
                  }}
                  className="h-9 w-full rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2.5 text-[12.5px] text-[var(--ai4j-text-primary)] outline-none"
                >
                  {methods.map((m) => (
                    <option key={m.providerId} value={m.providerId}>
                      {m.displayName || m.authMode}
                    </option>
                  ))}
                </select>
              </div>
            )}

            {activeManifest?.authMode === "LOCAL_SINGLE_OWNER" && (
              <div className="border-l-2 border-emerald-500 pl-3 py-1 text-[12px] text-[var(--ai4j-text-muted)]">
                {t("nextGenPreview.centers.singleOwnerHint")}
              </div>
            )}

            {activeManifest?.authMode === "OIDC_SSO" && !manualTokenMode && (
              <div className="space-y-2">
                <p className="text-[12px] leading-relaxed text-[var(--ai4j-text-muted)]">
                  {t("nextGenPreview.centers.oidcHint")}
                </p>
                <button
                  type="button"
                  data-testid="wizard-toggle-manual-token"
                  onClick={() => setManualTokenMode(true)}
                  className="text-[11.5px] text-[var(--ai4j-text-muted)] underline hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                >
                  {t("nextGenPreview.centers.useManualToken")}
                </button>
              </div>
            )}

            {activeFields.length > 0 && (
              <div className="space-y-2.5">
                {activeFields.map((field) => (
                  <div key={field}>
                    <label className="mb-1 block text-[11.5px] text-[var(--ai4j-text-muted)]">
                      {fieldLabel(field)}
                    </label>
                    <Input
                      data-testid={`wizard-field-${field}`}
                      type={field === "password" || field === "token" ? "password" : "text"}
                      value={fieldValues[field] ?? ""}
                      onChange={(e) =>
                        setFieldValues((prev) => ({ ...prev, [field]: e.target.value }))
                      }
                      onKeyDown={(e) => {
                        if (e.key === "Enter") {
                          e.preventDefault()
                          void handleFinishConnect()
                        }
                      }}
                    />
                  </div>
                ))}
                {activeManifest?.authMode === "OIDC_SSO" && manualTokenMode && (
                  <button
                    type="button"
                    onClick={() => setManualTokenMode(false)}
                    className="text-[11.5px] text-[var(--ai4j-accent)] hover:underline cursor-pointer"
                  >
                    {t("nextGenPreview.centers.backToSso")}
                  </button>
                )}
              </div>
            )}

            {error && (
              <div className="border-l-2 border-rose-500 pl-3 py-1 text-[12px] text-rose-600 dark:text-rose-400">
                {error}
              </div>
            )}
          </div>
        )}

        <DialogFooter className="mt-4 flex items-center justify-between sm:justify-between">
          {step === 2 ? (
            <Button
              size="sm"
              variant="ghost"
              disabled={submitting}
              onClick={() => {
                setStep(1)
                setError(null)
              }}
            >
              <ArrowLeft className="h-3.5 w-3.5" />
              <span>{t("nextGenPreview.centers.prevStep")}</span>
            </Button>
          ) : (
            <Button size="sm" variant="ghost" onClick={onClose}>
              {t("nextGenPreview.modals.cancel")}
            </Button>
          )}

          {step === 1 ? (
            <Button
              size="sm"
              variant="primary"
              data-testid="wizard-center-next"
              disabled={probing || !urlInput.trim()}
              onClick={() => void handleNextStep()}
            >
              {probing && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
              <span>{t("nextGenPreview.centers.nextStep")}</span>
              {!probing && <ArrowRight className="h-3.5 w-3.5" />}
            </Button>
          ) : (
            <Button
              size="sm"
              variant="primary"
              data-testid="wizard-center-finish"
              disabled={submitting}
              onClick={() => void handleFinishConnect()}
            >
              {submitting && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
              {activeManifest?.authMode === "OIDC_SSO" &&
                !manualTokenMode &&
                activeManifest.interactiveLoginUrl && <ExternalLink className="h-3.5 w-3.5" />}
              <span>
                {activeManifest?.authMode === "LOCAL_SINGLE_OWNER"
                  ? t("nextGenPreview.centers.finishConnect")
                  : activeManifest?.authMode === "OIDC_SSO" &&
                      !manualTokenMode &&
                      activeManifest.interactiveLoginUrl
                    ? t("nextGenPreview.centers.openSsoLogin")
                    : t("nextGenPreview.centers.loginAndConnect")}
              </span>
            </Button>
          )}
        </DialogFooter>
      </DialogContent>
    </Dialog>
  )
}

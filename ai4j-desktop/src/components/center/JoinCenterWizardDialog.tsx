import { AlertTriangle, CheckCircle2, Loader2, X } from "lucide-react"
import { useCallback, useEffect, useState } from "react"
import { useTranslation } from "react-i18next"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { JoinCenterProjectList } from "@/components/center/JoinCenterProjectList"
import {
  consumeCenterInvite,
  parseInviteInput,
  probeCenterInvite,
  type AuthorizedProjectInfo,
  type InviteErrorPayload,
  type InviteProbeResponse,
} from "@/lib/centerInviteClient"

export interface JoinCenterCompleteResult {
  baseUrl: string
  projects: AuthorizedProjectInfo[]
  autoClaim: boolean
  inviteToken: string
}

export interface JoinCenterWizardDialogProps {
  open: boolean
  onOpenChange: (open: boolean) => void
  fallbackBaseUrl?: string
  tenantId?: string
  fetchImpl?: typeof fetch
  localRemotes?: Record<string, string>
  initialInvite?: string
  onTriggerSso?: (baseUrl: string) => void | Promise<void>
  onComplete: (result: JoinCenterCompleteResult) => void | Promise<void>
  onToast?: (msg: string) => void
}

const ERROR_HINT_KEYS: Record<string, string> = {
  INVITE_EXPIRED: "collabJoin.hint.INVITE_EXPIRED",
  INVITE_ALREADY_CONSUMED: "collabJoin.hint.INVITE_ALREADY_CONSUMED",
  INVITE_CONSUMED: "collabJoin.hint.INVITE_ALREADY_CONSUMED",
  INVITE_REVOKED: "collabJoin.hint.INVITE_REVOKED",
  INVITE_FINGERPRINT_MISMATCH: "collabJoin.hint.INVITE_FINGERPRINT_MISMATCH",
  FINGERPRINT_MISMATCH: "collabJoin.hint.INVITE_FINGERPRINT_MISMATCH",
  INVITE_NOT_FOUND: "collabJoin.hint.INVITE_NOT_FOUND",
  CENTER_UNREACHABLE: "collabJoin.hint.CENTER_UNREACHABLE",
}

const errorHintKey = (code: string): string => ERROR_HINT_KEYS[code] || "collabJoin.hint.INVITE_NOT_FOUND"

const toErrorPayload = (source: { errorCode?: string; message?: string; nextStep?: string }): InviteErrorPayload => ({
  ok: false,
  errorCode: source.errorCode || "INVITE_NOT_FOUND",
  message: source.message,
  nextStep: source.nextStep,
})

export function JoinCenterWizardDialog({
  open,
  onOpenChange,
  fallbackBaseUrl,
  tenantId,
  fetchImpl,
  localRemotes,
  initialInvite,
  onTriggerSso,
  onComplete,
  onToast,
}: JoinCenterWizardDialogProps) {
  const { t } = useTranslation()
  const [step, setStep] = useState<1 | 2>(1)
  const [rawInvite, setRawInvite] = useState(initialInvite || "")
  const [baseUrl, setBaseUrl] = useState("")
  const [token, setToken] = useState("")
  const [probing, setProbing] = useState(false)
  const [consuming, setConsuming] = useState(false)
  const [finishing, setFinishing] = useState(false)
  const [probe, setProbe] = useState<InviteProbeResponse | null>(null)
  const [projects, setProjects] = useState<AuthorizedProjectInfo[]>([])
  const [error, setError] = useState<InviteErrorPayload | null>(null)
  const [autoClaim, setAutoClaim] = useState(true)

  useEffect(() => {
    if (!open) return
    setStep(1)
    setProbe(null)
    setProjects([])
    setError(null)
    setAutoClaim(true)
    setRawInvite(initialInvite || "")
  }, [open, initialInvite])

  const handleProbe = useCallback(async () => {
    const parsed = parseInviteInput(rawInvite, fallbackBaseUrl)
    if (!parsed.token || !parsed.baseUrl) {
      setError({ ok: false, errorCode: "INVITE_NOT_FOUND", nextStep: t("collabJoin.tokenRequired") })
      return
    }
    setBaseUrl(parsed.baseUrl)
    setToken(parsed.token)
    setProbing(true)
    setError(null)
    setProbe(null)
    try {
      const res = await probeCenterInvite(parsed.baseUrl, parsed.token, fetchImpl)
      if (!res.ok) {
        setError(toErrorPayload(res))
        return
      }
      setProbe(res)
      setProjects(res.authorizedProjects || [])
    } catch (err) {
      setError({ ok: false, errorCode: "CENTER_UNREACHABLE", message: err instanceof Error ? err.message : String(err) })
    } finally {
      setProbing(false)
    }
  }, [rawInvite, fallbackBaseUrl, fetchImpl, t])

  const handleConsume = useCallback(async () => {
    if (!probe) return
    setConsuming(true)
    setError(null)
    try {
      if (onTriggerSso) await onTriggerSso(baseUrl)
      const res = await consumeCenterInvite(baseUrl, { inviteToken: token, tenantId }, fetchImpl)
      if (!res.ok) {
        setError(toErrorPayload(res))
        setProbe(null)
        return
      }
      setProjects(res.authorizedProjects && res.authorizedProjects.length > 0 ? res.authorizedProjects : projects)
      setProbe({ ...probe, centerUrl: res.centerUrl || probe.centerUrl, inviteKind: res.inviteKind || probe.inviteKind })
      setStep(2)
    } catch (err) {
      setError({ ok: false, errorCode: "CENTER_UNREACHABLE", message: err instanceof Error ? err.message : String(err) })
      setProbe(null)
    } finally {
      setConsuming(false)
    }
  }, [probe, baseUrl, token, tenantId, onTriggerSso, fetchImpl, projects])

  const handleFinish = useCallback(async () => {
    setFinishing(true)
    try {
      await onComplete({ baseUrl, projects, autoClaim, inviteToken: token })
      onOpenChange(false)
    } finally {
      setFinishing(false)
    }
  }, [baseUrl, projects, autoClaim, token, onComplete, onOpenChange])

  if (!open) return null
  const resolvedCenterUrl = probe?.centerUrl || baseUrl
  const bannerHint = error ? error.nextStep || t(errorHintKey(error.errorCode)) : ""

  return (
    <div className="fixed inset-0 z-[var(--ai4j-z-dialog,105)] flex items-center justify-center bg-black/40 p-4 backdrop-blur-[2px]">
      <div
        role="dialog"
        aria-modal="true"
        data-testid="join-center-wizard"
        className="flex max-h-[86vh] w-full max-w-lg flex-col overflow-hidden rounded-[var(--ai4j-radius-lg)] border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] text-[var(--ai4j-text-primary)] shadow-[var(--ai4j-shadow-lg)]"
      >
        <div className="flex items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] px-5 py-3.5">
          <div className="min-w-0">
            <div className="text-sm font-semibold tracking-tight">{t("collabJoin.title")}</div>
            <div className="truncate text-xs text-[var(--ai4j-text-muted)]">
              {step === 1 ? t("collabJoin.step1") : t("collabJoin.step2")}
            </div>
          </div>
          <Button size="icon-sm" variant="ghost" aria-label={t("common.close")} onClick={() => onOpenChange(false)}>
            <X className="h-4 w-4" />
          </Button>
        </div>

        <div className="min-h-0 flex-1 space-y-4 overflow-y-auto px-5 py-4">
          {step === 1 && (
            <>
              <div className="space-y-2">
                <Input
                  data-testid="join-invite-input"
                  value={rawInvite}
                  onChange={(e) => setRawInvite(e.target.value)}
                  placeholder={t("collabJoin.invitePlaceholder")}
                  className="font-mono text-xs"
                />
                <Button
                  data-testid="join-probe-btn"
                  variant="outline"
                  size="sm"
                  disabled={probing || consuming}
                  onClick={() => void handleProbe()}
                >
                  {probing && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
                  <span>{probing ? t("collabJoin.probing") : t("collabJoin.probe")}</span>
                </Button>
              </div>

              {probe?.loopbackWarning && (
                <div
                  data-testid="join-loopback-warning"
                  className="flex items-start gap-2 rounded-lg border border-[var(--radix-amber-6)] bg-[var(--radix-amber-3)] p-3"
                >
                  <AlertTriangle className="mt-0.5 h-4 w-4 shrink-0 text-[var(--radix-amber-11)]" />
                  <div className="min-w-0 space-y-1">
                    <div className="text-xs font-medium text-[var(--radix-amber-11)]">
                      {t("collabJoin.loopbackTitle")}
                    </div>
                    <p className="text-xs leading-relaxed text-[var(--ai4j-text-secondary)]">
                      {t("collabJoin.loopbackBody")}
                    </p>
                  </div>
                </div>
              )}

              {error && (
                <div
                  data-testid="join-invite-error"
                  className="space-y-1 rounded-lg border border-[var(--radix-red-6)] bg-[var(--radix-red-3)] p-3"
                >
                  <div className="text-xs font-medium text-[var(--radix-red-11)]">{t("collabJoin.errorTitle")}</div>
                  <div className="font-mono text-xs text-[var(--radix-red-11)]">
                    {t("collabJoin.errorCode", { code: error.errorCode })}
                  </div>
                  <p className="text-xs leading-relaxed text-[var(--ai4j-text-secondary)]">
                    {t("collabJoin.nextStep", { step: bannerHint })}
                  </p>
                </div>
              )}

              {probe && !error && (
                <div className="flex items-center gap-2 rounded-lg border border-[var(--radix-green-6)] bg-[var(--radix-green-3)] px-3 py-2">
                  <CheckCircle2 className="h-4 w-4 shrink-0 text-[var(--radix-green-11)]" />
                  <div className="min-w-0 flex-1">
                    <div className="text-xs font-medium text-[var(--radix-green-11)]">{t("collabJoin.probeOk")}</div>
                    <div className="truncate font-mono text-xs text-[var(--ai4j-text-muted)]">{resolvedCenterUrl}</div>
                  </div>
                </div>
              )}

              <Button
                data-testid="join-consume-btn"
                variant="primary"
                size="sm"
                disabled={!probe || consuming || probing}
                onClick={() => void handleConsume()}
              >
                {consuming && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
                <span>{consuming ? t("collabJoin.consuming") : t("collabJoin.consume")}</span>
              </Button>
            </>
          )}

          {step === 2 && (
            <>
              <div className="flex items-center gap-2 rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-2">
                <CheckCircle2 className="h-4 w-4 shrink-0 text-[var(--radix-green-11)]" />
                <code className="min-w-0 flex-1 truncate font-mono text-xs">{resolvedCenterUrl}</code>
              </div>

              <JoinCenterProjectList projects={projects} localRemotes={localRemotes} onToast={onToast} />

              <label className="flex cursor-pointer items-center gap-2 rounded-lg border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-3 py-2.5">
                <input
                  type="checkbox"
                  data-testid="join-autoclaim-toggle"
                  checked={autoClaim}
                  onChange={(e) => setAutoClaim(e.target.checked)}
                  className="h-4 w-4 accent-[var(--ai4j-accent)]"
                />
                <span className="text-xs text-[var(--ai4j-text-secondary)]">{t("collabJoin.autoClaim")}</span>
              </label>
            </>
          )}
        </div>

        {step === 2 && (
          <div className="flex items-center justify-between gap-2 border-t border-[var(--ai4j-border-subtle)] px-5 py-3">
            <Button size="sm" variant="ghost" onClick={() => setStep(1)}>
              {t("collabJoin.back")}
            </Button>
            <Button
              data-testid="join-finish-btn"
              size="sm"
              variant="primary"
              disabled={finishing}
              onClick={() => void handleFinish()}
            >
              {finishing && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
              <span>{finishing ? t("collabJoin.finishing") : t("collabJoin.finish")}</span>
            </Button>
          </div>
        )}
      </div>
    </div>
  )
}

import { Building2, ExternalLink, Globe, KeyRound, LogOut, Plus, RefreshCw, Server, Shield, Trash2, UserCheck } from "lucide-react"
import { useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { DEFAULT_CENTER_BASE_PATH } from "@/api/centerClient"
import type { AuthCapabilityManifest, AuthMethodsDiscoveryResponse, CenterAuthPrincipal, CenterDepartmentInfo, CenterLoginPayload, CenterProfile } from "@/api/centerTypes"
import { AlertBanner, SelectBox } from "@/components/control-plane/centerPrimitives"
import { CP_CARD_CLASS } from "@/components/control-plane/controlPlanePrimitives"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { selectDefaultAuthMethod } from "@/lib/centerStore"

export interface CenterAuthShellProps {
  profiles: CenterProfile[]; activeProfile: CenterProfile; discovery: AuthMethodsDiscoveryResponse | null
  discovering?: boolean; signingIn?: boolean; principal: CenterAuthPrincipal | null; departments?: CenterDepartmentInfo[]
  onSelectProfile: (profileId: string) => void; onSaveProfile: (profile: CenterProfile) => void; onRemoveProfile?: (profileId: string) => void
  onDiscover: () => Promise<void> | void; onLogin: (payload: CenterLoginPayload) => Promise<void> | void; onLogout?: () => Promise<void> | void
}

const KNOWN_FIELDS = new Set(["tenantId", "username", "password", "token", "deviceId"])

function defaultLoginFields(m: AuthCapabilityManifest): string[] {
  if (m.loginFields?.length) return m.loginFields
  if (m.authMode === "PASSWORD_TOKEN") return m.multiTenantSupported ? ["tenantId", "username", "password"] : ["username", "password"]
  return (m.authMode === "OIDC_SSO" && m.loginSupported) || m.authMode === "NODE_TOKEN" ? ["token"] : []
}

export function inferCredentialsType(
  manifest: AuthCapabilityManifest,
  values: Record<string, string>,
): "LOCAL" | "PASSWORD" | "BEARER_TOKEN" | "OIDC_JWT" | "NODE_TOKEN" | "CUSTOM" | undefined {
  if (manifest.authMode === "LOCAL_SINGLE_OWNER") return "LOCAL"
  if (manifest.authMode === "OIDC_SSO") return values.token?.trim() ? "OIDC_JWT" : "CUSTOM"
  if (manifest.authMode === "NODE_TOKEN") return "NODE_TOKEN"
  if (values.username?.trim()) return "PASSWORD"
  return values.token?.trim() ? "BEARER_TOKEN" : undefined
}

export function CenterAuthShell({
  profiles, activeProfile, discovery, discovering = false, signingIn = false, principal,
  departments = [], onSelectProfile, onSaveProfile, onRemoveProfile, onDiscover, onLogin, onLogout,
}: CenterAuthShellProps) {
  const { t } = useTranslation()
  const methods = discovery?.methods ?? []
  const [adding, setAdding] = useState(false)
  const [draft, setDraft] = useState({ name: "", baseUrl: "", basePath: DEFAULT_CENTER_BASE_PATH, tenant: "" })
  const defaultMethod = useMemo(() => selectDefaultAuthMethod(methods, activeProfile.providerId), [methods, activeProfile.providerId])
  const [selectedProviderId, setSelectedProviderId] = useState<string>(defaultMethod?.providerId ?? "")
  const [fieldValues, setFieldValues] = useState<Record<string, string>>({ tenantId: activeProfile.tenantId || "" })

  useEffect(() => {
    if (defaultMethod && !methods.some((m) => m.providerId === selectedProviderId)) setSelectedProviderId(defaultMethod.providerId)
  }, [defaultMethod, methods, selectedProviderId])
  useEffect(() => {
    setFieldValues((prev) => ({ ...prev, tenantId: activeProfile.tenantId || prev.tenantId || "" }))
  }, [activeProfile.id, activeProfile.tenantId])

  const activeMethod = useMemo(() => methods.find((m) => m.providerId === selectedProviderId) ?? defaultMethod, [methods, selectedProviderId, defaultMethod])
  const activeFields = useMemo(() => (activeMethod ? defaultLoginFields(activeMethod) : []), [activeMethod])

  const handleSaveProfile = () => {
    const cleanUrl = draft.baseUrl.trim()
    onSaveProfile({
      id: `center-${Date.now()}`, name: draft.name.trim() || (cleanUrl ? cleanUrl.replace(/^https?:\/\//i, "") : "Same-Origin Center"),
      baseUrl: cleanUrl, basePath: draft.basePath.trim() || DEFAULT_CENTER_BASE_PATH, tenantId: draft.tenant.trim() || undefined, isSameOrigin: !cleanUrl,
    })
    setAdding(false)
    setDraft({ name: "", baseUrl: "", basePath: DEFAULT_CENTER_BASE_PATH, tenant: "" })
  }

  const handleSubmitLogin = () => {
    if (!activeMethod) return
    const payload: CenterLoginPayload = { providerId: activeMethod.providerId, type: inferCredentialsType(activeMethod, fieldValues) }
    const extra: Record<string, unknown> = {}
    for (const field of activeFields) {
      const val = (fieldValues[field] || "").trim()
      if (!val) continue
      if (KNOWN_FIELDS.has(field)) (payload as Record<string, unknown>)[field] = val
      else extra[field] = val
    }
    if (!payload.tenantId && activeProfile.tenantId) payload.tenantId = activeProfile.tenantId
    if (Object.keys(extra).length > 0) payload.attributes = extra
    void onLogin(payload)
  }

  const draftInputs = [
    ["name", t("center.profile.profileNamePlaceholder"), false],
    ["baseUrl", t("center.profile.baseUrlPlaceholder"), true],
    ["basePath", DEFAULT_CENTER_BASE_PATH, true],
  ] as const

  return (
    <div data-testid="center-auth-shell" className={`${CP_CARD_CLASS} p-4`}>
      <div className="flex flex-wrap items-center justify-between gap-2 border-b border-zinc-200/75 pb-3 dark:border-zinc-800/75">
        <div className="flex flex-wrap items-center gap-2">
          <span className="inline-flex items-center gap-1.5 text-[12px] font-semibold text-zinc-800 dark:text-zinc-100">
            {activeProfile.isSameOrigin ? <Globe className="h-3.5 w-3.5 text-blue-500" /> : <Server className="h-3.5 w-3.5 text-blue-500" />}<span>{t("center.profile.selectorLabel")}</span>
          </span>
          <SelectBox ariaLabel={t("center.profile.selectorLabel")} value={activeProfile.id} onChange={onSelectProfile} options={profiles.map((p) => ({ value: p.id, label: p.name }))} className="h-7 bg-zinc-50 px-2 dark:bg-zinc-900" />
          <Badge variant={activeProfile.isSameOrigin ? "blue" : "outline"}>{activeProfile.isSameOrigin ? t("center.sameOriginBadge") : t("center.remoteCenterBadge")}</Badge>
          {discovery && <Badge variant={discovery.multiTenant ? "violet" : "default"}>{discovery.multiTenant ? t("center.multiTenantBadge") : t("center.singleTenantBadge")}</Badge>}
        </div>
        <div className="flex items-center gap-1.5">
          <Button size="sm" variant="ghost" onClick={() => void onDiscover()} disabled={discovering}><RefreshCw className={`h-3.5 w-3.5 ${discovering ? "animate-spin" : ""}`} /><span>{t("center.profile.discoverMethods")}</span></Button>
          <Button size="sm" variant="outline" onClick={() => setAdding((v) => !v)}><Plus className="h-3.5 w-3.5" /><span>{t("center.profile.addProfile")}</span></Button>
          {onRemoveProfile && profiles.length > 1 && !activeProfile.isSameOrigin && <Button size="icon-sm" variant="destructive" aria-label={t("center.profile.removeProfile")} onClick={() => onRemoveProfile(activeProfile.id)}><Trash2 className="h-3.5 w-3.5" /></Button>}
        </div>
      </div>

      {adding && (
        <div className="mt-3 grid grid-cols-1 gap-2 rounded-xl border border-zinc-200/80 bg-zinc-50/80 p-3 sm:grid-cols-4 dark:border-zinc-800 dark:bg-zinc-950/60">
          {draftInputs.map(([key, ph, mono]) => <Input key={key} value={draft[key]} onChange={(e) => setDraft((d) => ({ ...d, [key]: e.target.value }))} placeholder={ph} className={`h-8 text-[12px] ${mono ? "font-mono" : ""}`} />)}
          <div className="flex items-center gap-1.5">
            <Input value={draft.tenant} onChange={(e) => setDraft((d) => ({ ...d, tenant: e.target.value }))} placeholder={t("center.profile.tenantPlaceholder")} className="h-8 font-mono text-[12px]" />
            <Button size="sm" variant="primary" onClick={handleSaveProfile}>{t("common.save")}</Button>
          </div>
        </div>
      )}

      {principal ? (
        <div data-testid="center-auth-principal" className="mt-3 flex flex-wrap items-center justify-between gap-3">
          <div className="flex flex-wrap items-center gap-2 text-[12px]">
            <UserCheck className="h-4 w-4 text-emerald-500" />
            <span className="font-semibold text-zinc-900 dark:text-zinc-100">{t("center.auth.signedInAs", { name: principal.displayName || principal.principalId })}</span>
            <Badge variant="emerald">{principal.tenantId}</Badge>
            {(principal.roles ?? []).map((role) => <Badge key={role} variant="outline">{role}</Badge>)}
            {departments.length > 0 && <span className="inline-flex items-center gap-1 text-[11.5px] text-zinc-500 dark:text-zinc-400"><Building2 className="h-3 w-3" /><span>{departments.map((d) => d.name).join(" · ")}</span></span>}
          </div>
          {onLogout && <Button size="sm" variant="outline" onClick={() => void onLogout()}><LogOut className="h-3.5 w-3.5" /><span>{t("center.auth.signOutAction")}</span></Button>}
        </div>
      ) : (
        <div className="mt-3 space-y-3">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <div className="flex items-center gap-1.5 text-[12.5px] font-semibold text-zinc-800 dark:text-zinc-100"><KeyRound className="h-3.5 w-3.5 text-blue-500" /><span>{t("center.auth.signInTitle")}</span></div>
            <span className="inline-flex items-center gap-1 text-[11px] text-zinc-500 dark:text-zinc-400"><Shield className="h-3 w-3 text-emerald-500" /><span>{t("center.zeroCredentialNotice")}</span></span>
          </div>
          {discovering ? <div className="text-[12px] text-zinc-500">{t("center.auth.discovering")}</div> : methods.length === 0 ? <AlertBanner tone="amber">{t("center.auth.noMethods")}</AlertBanner> : (
            <div className="space-y-3">
              <div className="flex flex-wrap gap-1.5" role="tablist" aria-label={t("center.auth.providerLabel")}>
                {methods.map((method) => {
                  const sel = activeMethod?.providerId === method.providerId
                  return (
                    <button key={method.providerId} type="button" role="tab" aria-selected={sel} data-testid={`center-auth-provider-${method.providerId}`} onClick={() => setSelectedProviderId(method.providerId)} className={`inline-flex items-center gap-1.5 rounded-xl border px-3 py-1.5 text-[12px] transition-colors cursor-pointer ${sel ? "border-blue-500 bg-blue-50/80 font-semibold text-blue-700 dark:border-blue-400 dark:bg-blue-500/15 dark:text-blue-200" : "border-zinc-200 bg-zinc-50/80 text-zinc-600 hover:border-zinc-300 dark:border-zinc-800 dark:bg-zinc-900 dark:text-zinc-300"}`}>
                      <span>{method.displayName}</span><Badge variant="outline">{method.authMode}</Badge>
                    </button>
                  )
                })}
              </div>
              {activeMethod && (
                <div className="space-y-2.5 rounded-xl border border-zinc-200/80 bg-zinc-50/60 p-3 dark:border-zinc-800 dark:bg-zinc-950/50">
                  {activeMethod.authMode === "LOCAL_SINGLE_OWNER" && <p className="text-[12px] text-zinc-600 dark:text-zinc-300">{t("center.auth.localAutoHint")}</p>}
                  {activeMethod.authMode === "NODE_TOKEN" && <p className="text-[12px] text-amber-700 dark:text-amber-300">{t("center.auth.nodeTokenHint")}</p>}
                  {activeMethod.interactiveLoginUrl && (
                    <AlertBanner tone="blue" className="flex flex-wrap items-center justify-between gap-2 rounded-lg">
                      <div>
                        <div className="font-medium">{activeMethod.issuer ? `Issuer: ${activeMethod.issuer}` : activeMethod.displayName}</div>
                        <div className="text-[11px] opacity-80">{t("center.auth.ssoExchangeHint")}</div>
                      </div>
                      <a href={activeMethod.interactiveLoginUrl} target="_blank" rel="noreferrer" className="inline-flex items-center gap-1 rounded-lg bg-blue-600 px-3 py-1.5 text-[12px] font-medium text-white hover:bg-blue-700"><span>{t("center.auth.openSsoUrl")}</span><ExternalLink className="h-3.5 w-3.5" /></a>
                    </AlertBanner>
                  )}
                  {activeFields.length > 0 && (
                    <div className="grid grid-cols-1 gap-2 sm:grid-cols-3">
                      {activeFields.map((field) => {
                        const label = KNOWN_FIELDS.has(field.trim()) ? t(`center.auth.fields.${field.trim()}`) : field
                        return (
                          <label key={field} className="flex flex-col gap-1 text-[11.5px] text-zinc-600 dark:text-zinc-300">
                            <span>{label}</span>
                            <Input name={field} data-testid={`center-auth-field-${field}`} type={/password|secret|token/i.test(field) ? "password" : "text"} value={fieldValues[field] ?? ""} onChange={(e) => setFieldValues((prev) => ({ ...prev, [field]: e.target.value }))} placeholder={label} className="h-8 font-mono text-[12px]" />
                          </label>
                        )
                      })}
                    </div>
                  )}
                  {activeMethod.loginSupported && <div className="flex justify-end pt-1"><Button size="sm" variant="primary" data-testid="center-auth-submit" disabled={signingIn} onClick={handleSubmitLogin}>{signingIn ? t("center.auth.signingIn") : t("center.auth.signInAction")}</Button></div>}
                </div>
              )}
            </div>
          )}
        </div>
      )}
    </div>
  )
}

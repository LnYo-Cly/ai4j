import { Building2, ChevronDown, ExternalLink, Globe, KeyRound, LogOut, Plus, RefreshCw, Server, Shield, Trash2, UserCheck } from "lucide-react"
import { useEffect, useId, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import { DEFAULT_CENTER_BASE_PATH, resolveCenterBaseUrl } from "@/api/centerClient"
import { isDiscoveryOnlyHub, validHubAddress } from "@/api/centerTransport"
import type { AuthCapabilityManifest, AuthMethodsDiscoveryResponse, CenterAuthPrincipal, CenterDepartmentInfo, CenterLoginPayload, CenterProfile, HubBootstrapStatus } from "@/api/centerTypes"
import { AlertBanner, SelectBox } from "@/components/control-plane/centerPrimitives"
import { CP_CARD_CLASS } from "@/components/control-plane/controlPlanePrimitives"
import { MultiCenterProfileBar } from "@/components/control-plane/members/MultiCenterProfileBar"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import type { CenterConnectivityStatus } from "@/lib/centerIsolation"
import { selectDefaultAuthMethod } from "@/lib/centerStore"

export interface CenterAuthShellProps {
  profiles: CenterProfile[]; activeProfile: CenterProfile; discovery: AuthMethodsDiscoveryResponse | null
  discovering?: boolean; signingIn?: boolean; principal: CenterAuthPrincipal | null; departments?: CenterDepartmentInfo[]
  connectivityByCenter?: Record<string, CenterConnectivityStatus>
  httpTrusted?: boolean
  onHttpTrustChange?: (trusted: boolean) => Promise<void>
  webHostedMode?: boolean
  embedded?: boolean
  bootstrapStatus?: HubBootstrapStatus | null
  onOpenBindDialog?: () => void
  onSelectProfile: (profileId: string) => void; onSaveProfile: (profile: CenterProfile) => void; onRemoveProfile?: (profileId: string) => void
  onDiscover: () => Promise<void> | void; onLogin: (payload: CenterLoginPayload) => Promise<void> | void; onLogout?: () => Promise<void> | void
  onBrowserSso?: (method: AuthCapabilityManifest, tenantId?: string) => Promise<void> | void
  onExchangeSsoCode?: (code: string) => Promise<void> | void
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

function HttpTrustControl({ target, trusted, editing, onChange }: {
  target: string; trusted: boolean; editing: boolean; onChange: (trusted: boolean) => Promise<void>
}) {
  const { t } = useTranslation()
  const description = useId()
  const [pending, setPending] = useState(false)
  const [failed, setFailed] = useState(false)
  const disabled = pending || (editing && !trusted)
  const changeTrust = async (next: boolean) => {
    if (disabled || next === trusted) return
    setPending(true)
    setFailed(false)
    try { await onChange(next) }
    catch { setFailed(true) }
    finally { setPending(false) }
  }
  return (
    <AlertBanner tone="amber" testId={trusted ? undefined : "center-discovery-only"}>
      <div id={description}>
        <p>{t("center.auth.httpTarget")} <code dir="ltr" className="select-text break-all font-semibold">{target}</code></p>
        <p>{t("center.auth.httpRisk")} {t("center.auth.httpTrustDuration")}</p>
        {editing && !trusted && <p>{t("center.auth.httpSaveFirst")}</p>}
      </div>
      <label className="mt-1 flex min-h-8 items-center gap-2 font-medium">
        <input type="checkbox" data-testid="center-http-trust" aria-describedby={description} aria-busy={pending}
          className="h-4 w-4 shrink-0 cursor-pointer disabled:cursor-not-allowed" checked={trusted} disabled={disabled}
          onChange={(event) => void changeTrust(event.currentTarget.checked)} />
        <span>{t("center.auth.httpTrust")} {trusted && t("center.auth.httpRevokeHint")}</span>
      </label>
      {failed && <p role="alert" className="font-semibold">{t("center.auth.httpTrustFailed")}</p>}
    </AlertBanner>
  )
}

export function CenterAuthShell({
  profiles, activeProfile, discovery, discovering = false, signingIn = false, principal,
  departments = [], connectivityByCenter, webHostedMode = false, embedded = false, bootstrapStatus = null, onOpenBindDialog,
  onSelectProfile, onSaveProfile, onRemoveProfile, onDiscover, onLogin, onLogout,
  onBrowserSso, onExchangeSsoCode, httpTrusted = false, onHttpTrustChange,
}: CenterAuthShellProps) {
  const { t } = useTranslation()
  const remoteHttp = isDiscoveryOnlyHub(activeProfile.baseUrl ?? "")
  const target = resolveCenterBaseUrl(activeProfile.baseUrl, activeProfile.basePath).apiBaseUrl
  const saved = profiles.some((p) => p.id === activeProfile.id && p.baseUrl === activeProfile.baseUrl && p.basePath === activeProfile.basePath)
  // Desktop settings embeds the compact Web layout. Only Desktop supplies the callback.
  const changeTrust = remoteHttp && (!webHostedMode || embedded) && saved && validHubAddress(target) && validHubAddress(activeProfile.baseUrl)
    ? onHttpTrustChange : undefined
  const discoveryOnly = remoteHttp && !(changeTrust && httpTrusted)
  const methods = discovery?.methods ?? []
  const [adding, setAdding] = useState(false)
  const [ssoCodeInput, setSsoCodeInput] = useState("")
  const [showManualCode, setShowManualCode] = useState(false)
  const [showTenantInput, setShowTenantInput] = useState(false)
  const [draft, setDraft] = useState({ name: "", baseUrl: "", basePath: DEFAULT_CENTER_BASE_PATH, tenant: "" })
  const defaultMethod = useMemo(() => selectDefaultAuthMethod(methods, activeProfile.providerId), [methods, activeProfile.providerId])
  const [selectedProviderId, setSelectedProviderId] = useState<string>(defaultMethod?.providerId ?? "")
  const [fieldValues, setFieldValues] = useState<Record<string, string>>({ tenantId: activeProfile.tenantId ?? "" })

  useEffect(() => {
    if (defaultMethod && !methods.some((m) => m.providerId === selectedProviderId)) setSelectedProviderId(defaultMethod.providerId)
  }, [defaultMethod, methods, selectedProviderId])
  useEffect(() => {
    setFieldValues({ tenantId: activeProfile.tenantId ?? "" })
    setSsoCodeInput("")
    setShowManualCode(false)
  }, [activeProfile.id, activeProfile.baseUrl, activeProfile.basePath, activeProfile.tenantId, discoveryOnly])

  const activeMethod = useMemo(() => methods.find((m) => m.providerId === selectedProviderId) ?? defaultMethod, [methods, selectedProviderId, defaultMethod])
  const activeFields = useMemo(() => (activeMethod ? defaultLoginFields(activeMethod) : []), [activeMethod])
  const hasTenantField = activeFields.some((f) => f.trim() === "tenantId")

  const validAddress = validHubAddress(draft.baseUrl.trim()) && !/[?#]/.test(draft.basePath)
  const handleSaveProfile = () => {
    if (!validAddress) return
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
    if (webHostedMode && hasTenantField && !payload.tenantId) {
      payload.tenantId = (fieldValues.tenantId || activeProfile.tenantId || "default").trim() || "default"
    }
    if (Object.keys(extra).length > 0) payload.attributes = extra
    void onLogin(payload)
  }

  const draftInputs = [
    ["name", t("center.profile.profileNamePlaceholder"), false],
    ["baseUrl", t("center.profile.baseUrlPlaceholder"), true],
    ["basePath", DEFAULT_CENTER_BASE_PATH, true],
  ] as const

  const showMultiBar = !webHostedMode && (profiles.length > 1 || Boolean(onOpenBindDialog) || Boolean(connectivityByCenter))
  const webConn = connectivityByCenter?.[activeProfile.id] ?? "unknown"
  const webConnDot = webConn === "connected" ? "bg-[var(--radix-green-9)]" : webConn === "disconnected" ? "bg-[var(--radix-red-9)]" : "bg-[var(--radix-gray-8)]"
  const primaryFields = webHostedMode ? activeFields.filter((f) => f.trim() !== "tenantId") : activeFields

  return (
    <div
      data-testid="center-auth-shell"
      className={
        principal
          ? "space-y-2 rounded-xl bg-[var(--ai4j-surface-1)]/85 px-3.5 py-2"
          : embedded
            ? "space-y-3"
            : webHostedMode
              ? "mx-auto my-10 w-full max-w-[400px] space-y-5 rounded-2xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-elevated)] p-7 shadow-[var(--ai4j-shadow-md)]"
              : `${CP_CARD_CLASS} space-y-3 p-4`
      }
    >
      {showMultiBar && (
        <MultiCenterProfileBar
          profiles={profiles}
          activeProfileId={activeProfile.id}
          connectivityByCenter={connectivityByCenter ?? {}}
          onSelectProfile={onSelectProfile}
          onOpenBindDialog={onOpenBindDialog}
        />
      )}
      {principal ? (
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div className="flex flex-wrap items-center gap-2">
            <span className="inline-flex items-center gap-1.5 text-xs font-medium text-[var(--ai4j-text-muted)]">
              {activeProfile.isSameOrigin ? <Globe className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" /> : <Server className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" />}
            </span>
            {!webHostedMode && !showMultiBar && (
              <SelectBox ariaLabel={t("center.profile.selectorLabel")} value={activeProfile.id} onChange={onSelectProfile} options={profiles.map((p) => ({ value: p.id, label: p.name }))} className="h-7 bg-[var(--ai4j-surface-elevated)] px-2" />
            )}
            <div data-testid="center-auth-principal" className="flex flex-wrap items-center gap-1.5 text-xs">
              <UserCheck className="h-3.5 w-3.5 text-[var(--radix-green-11)]" />
              <span className="font-medium text-[var(--ai4j-text-primary)]">{principal.displayName || principal.principalId}</span>
              <span className="rounded-md bg-[var(--ai4j-surface-2)] px-1.5 py-0.5 font-mono text-xs text-[var(--ai4j-text-muted)]">{principal.tenantId}</span>
              {webHostedMode && (
                <span data-testid={`multi-center-pill-${activeProfile.id}`} data-connectivity={webConn} className="inline-flex items-center gap-1 rounded-full bg-[var(--ai4j-surface-2)] px-2 py-0.5 text-[11px] text-[var(--ai4j-text-muted)]">
                  <span className={`h-1.5 w-1.5 rounded-full ${webConnDot}`} />
                  <span>{activeProfile.name}</span>
                </span>
              )}
              {webHostedMode && principal.roles?.includes("TENANT_ADMIN") && <Badge variant="blue">ADMIN</Badge>}
              {departments.length > 0 && <span className="hidden items-center gap-1 text-xs text-[var(--ai4j-text-dim)] md:inline-flex"><Building2 className="h-3 w-3" /><span>{departments.map((d) => d.name).join(" / ")}</span></span>}
            </div>
          </div>
          <div className="flex items-center gap-1">
            <Button size="icon-sm" variant="ghost" title={t("center.profile.discoverMethods")} aria-label={t("center.profile.discoverMethods")} onClick={() => void onDiscover()} disabled={discovering}><RefreshCw className={`h-3.5 w-3.5 ${discovering ? "animate-spin" : ""}`} /></Button>
            {!webHostedMode && <Button size="sm" variant="ghost" onClick={() => setAdding((v) => !v)}><Plus className="h-3.5 w-3.5" /><span>{t("center.profile.addProfile")}</span></Button>}
            {!webHostedMode && onRemoveProfile && profiles.length > 1 && !activeProfile.isSameOrigin && <Button size="icon-sm" variant="destructive" aria-label={t("center.profile.removeProfile")} onClick={() => onRemoveProfile(activeProfile.id)}><Trash2 className="h-3.5 w-3.5" /></Button>}
            {onLogout && <Button size="sm" variant="ghost" onClick={() => void onLogout()}><LogOut className="h-3.5 w-3.5" /><span>{t("center.auth.signOutAction")}</span></Button>}
          </div>
        </div>
      ) : embedded ? null : webHostedMode ? (
        <div className="space-y-2 text-center">
          <div className="mx-auto flex h-11 w-11 items-center justify-center rounded-2xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] shadow-2xs">
            <img src="/logo.svg" alt="AI4J" className="h-6 w-6" />
          </div>
          <div className="space-y-1">
            <h1 className="text-base font-semibold tracking-tight text-[var(--ai4j-text-primary)]">{t("webHub.brandTitle")}</h1>
            <p className="text-xs text-[var(--ai4j-text-muted)]">{t("center.hubConsole.signInSubtitle")}</p>
          </div>
          <div className="flex items-center justify-center gap-2 pt-0.5">
            <span data-testid={`multi-center-pill-${activeProfile.id}`} data-connectivity={webConn} className="inline-flex items-center gap-1.5 rounded-full bg-[var(--ai4j-surface-1)] px-2.5 py-0.5 text-[11px] text-[var(--ai4j-text-muted)]">
              <span className={`h-1.5 w-1.5 rounded-full ${webConn === "disconnected" ? "bg-[var(--radix-red-9)]" : discovery ? "bg-[var(--radix-green-9)]" : webConnDot}`} />
              <span>{webConn === "disconnected" ? t("center.hubConsole.offlineBadge") : t("center.hubConsole.onlineBadge")}</span>
            </span>
          </div>
        </div>
      ) : (
        <div className="flex flex-wrap items-center justify-between gap-2 border-b border-[var(--ai4j-border-subtle)] pb-3">
          <div className="flex flex-wrap items-center gap-2">
            <span className="inline-flex items-center gap-1.5 text-xs font-semibold text-[var(--ai4j-text-primary)]">
              {activeProfile.isSameOrigin ? <Globe className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" /> : <Server className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" />}<span>{t("center.profile.selectorLabel")}</span>
            </span>
            <SelectBox ariaLabel={t("center.profile.selectorLabel")} value={activeProfile.id} onChange={onSelectProfile} options={profiles.map((p) => ({ value: p.id, label: p.name }))} className="h-7 bg-[var(--ai4j-surface-1)] px-2 text-xs" />
          </div>
          <div className="flex items-center gap-1.5">
            <Button size="sm" variant="ghost" onClick={() => void onDiscover()} disabled={discovering}><RefreshCw className={`h-3.5 w-3.5 ${discovering ? "animate-spin" : ""}`} /><span>{t("center.profile.discoverMethods")}</span></Button>
            <Button size="sm" variant="outline" onClick={() => setAdding((v) => !v)}><Plus className="h-3.5 w-3.5" /><span>{t("center.profile.addProfile")}</span></Button>
            {onRemoveProfile && profiles.length > 1 && !activeProfile.isSameOrigin && <Button size="icon-sm" variant="destructive" aria-label={t("center.profile.removeProfile")} onClick={() => onRemoveProfile(activeProfile.id)}><Trash2 className="h-3.5 w-3.5" /></Button>}
          </div>
        </div>
      )}

      {adding && (
        <div className="mt-2.5 grid grid-cols-1 gap-2 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3 sm:grid-cols-4">
          {draftInputs.map(([key, ph, mono]) => <Input key={key} value={draft[key]} onChange={(e) => setDraft((d) => ({ ...d, [key]: e.target.value }))} placeholder={ph} className={`h-8 bg-[var(--ai4j-surface-0)] text-xs ${mono ? "font-mono" : ""}`} />)}
          <div className="flex items-center gap-1.5">
            <Input value={draft.tenant} onChange={(e) => setDraft((d) => ({ ...d, tenant: e.target.value }))} placeholder={t("center.profile.tenantPlaceholder")} className="h-8 bg-[var(--ai4j-surface-0)] font-mono text-xs" />
            <Button size="sm" variant="primary" disabled={!validAddress} onClick={handleSaveProfile}>{t("common.save")}</Button>
          </div>
          {!validAddress && <p className="col-span-full text-xs text-[var(--ai4j-danger)]" role="alert">{t("center.profile.invalidAddress")}</p>}
        </div>
      )}

      {changeTrust && (
        <HttpTrustControl key={`${activeProfile.id}:${target}`} target={target} trusted={httpTrusted} editing={adding} onChange={changeTrust} />
      )}
      {!principal && (
        <div className={webHostedMode ? "space-y-3" : "mt-3 space-y-3"}>
          {!webHostedMode && (
            <div className="flex items-center gap-1.5 text-xs font-semibold text-[var(--ai4j-text-primary)]">
              <KeyRound className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" />
              <span>{t("center.auth.signInTitle")}</span>
            </div>
          )}
          {discoveryOnly && !changeTrust && <div role="status" data-testid="center-discovery-only"><AlertBanner tone="amber">{t("center.auth.discoveryOnly")}</AlertBanner></div>}
          {discovering ? <div className="py-4 text-center text-xs text-[var(--ai4j-text-muted)]">{t("center.auth.discovering")}</div> : methods.length === 0 ? (discoveryOnly ? null : <AlertBanner tone="amber">{t("center.auth.noMethods")}</AlertBanner>) : (
            <div className="space-y-4">
              {(!webHostedMode || methods.length > 1) && (
                <div className={webHostedMode ? "grid grid-cols-2 gap-1 rounded-xl bg-[var(--ai4j-surface-1)] p-1" : "flex flex-wrap gap-1.5"} role="tablist" aria-label={t("center.auth.providerLabel")}>
                  {methods.map((method) => {
                    const sel = activeMethod?.providerId === method.providerId
                    return (
                      <button
                        key={method.providerId}
                        type="button"
                        role="tab"
                        aria-selected={sel}
                        data-testid={`center-auth-provider-${method.providerId}`}
                        onClick={() => setSelectedProviderId(method.providerId)}
                        className={
                          webHostedMode
                            ? `inline-flex items-center justify-center rounded-lg px-3 py-1.5 text-xs transition-colors cursor-pointer ${sel ? "bg-[var(--ai4j-surface-elevated)] font-medium text-[var(--ai4j-text-primary)] shadow-2xs" : "text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)]"}`
                            : `inline-flex items-center gap-1.5 rounded-xl border px-3 py-1.5 text-xs transition-colors cursor-pointer ${sel ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)] font-semibold text-[var(--ai4j-accent)]" : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] text-[var(--ai4j-text-secondary)] hover:border-[var(--ai4j-border-strong)]"}`
                        }
                      >
                        <span className="truncate">{method.displayName}</span>
                        {!webHostedMode && <Badge variant="outline">{method.authMode}</Badge>}
                      </button>
                    )
                  })}
                </div>
              )}
              {activeMethod && !discoveryOnly && (
                <form
                  onSubmit={(e) => {
                    e.preventDefault()
                    handleSubmitLogin()
                  }}
                  className={webHostedMode ? "space-y-3.5" : "space-y-2.5 rounded-xl bg-[var(--ai4j-surface-1)] p-3"}
                >
                  {activeMethod.authMode === "LOCAL_SINGLE_OWNER" && <p className="text-xs text-[var(--ai4j-text-secondary)]">{t("center.auth.localAutoHint")}</p>}
                  {activeMethod.authMode === "NODE_TOKEN" && <p className="text-xs text-amber-700 dark:text-amber-300">{t("center.auth.nodeTokenHint")}</p>}
                  {activeMethod.interactiveLoginUrl && (
                    <div className="space-y-2">
                      <AlertBanner tone="blue" className="flex flex-wrap items-center justify-between gap-2 rounded-xl">
                        <div className="min-w-0 flex-1">
                          <div className="font-medium">{activeMethod.displayName}</div>
                          <div className="text-xs opacity-80">{t("center.auth.ssoExchangeHint")}</div>
                        </div>
                        {onBrowserSso ? (
                          <Button
                            type="button"
                            size="sm"
                            variant="primary"
                            data-testid={`center-auth-sso-launch-${activeMethod.providerId}`}
                            disabled={signingIn}
                            onClick={() => void onBrowserSso(activeMethod, fieldValues.tenantId || activeProfile.tenantId)}
                          >
                            <span>{signingIn ? t("center.auth.ssoWaitingBrowser") : t("center.auth.openSsoUrl")}</span>
                            <ExternalLink className="h-3.5 w-3.5" />
                          </Button>
                        ) : (
                          <a href={activeMethod.interactiveLoginUrl} target="_blank" rel="noreferrer" className="inline-flex items-center gap-1 rounded-lg bg-[var(--ai4j-accent)] px-3 py-1.5 text-xs font-medium text-white hover:opacity-90"><span>{t("center.auth.openSsoUrl")}</span><ExternalLink className="h-3.5 w-3.5" /></a>
                        )}
                      </AlertBanner>
                      {onExchangeSsoCode && (
                        <div className="space-y-1.5">
                          <button
                            type="button"
                            data-testid="center-auth-toggle-manual-sso-code"
                            onClick={() => setShowManualCode((v) => !v)}
                            className="text-xs text-[var(--ai4j-text-muted)] underline hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                          >
                            {t("center.auth.ssoManualCodeToggle")}
                          </button>
                          {showManualCode && (
                            <div className="flex items-center gap-2">
                              <Input
                                data-testid="center-auth-sso-code-input"
                                value={ssoCodeInput}
                                onChange={(e) => setSsoCodeInput(e.target.value)}
                                placeholder={t("center.auth.ssoManualCodePlaceholder")}
                                className="h-8 font-mono text-xs"
                              />
                              <Button
                                type="button"
                                size="sm"
                                variant="outline"
                                data-testid="center-auth-sso-code-submit"
                                disabled={signingIn || !ssoCodeInput.trim()}
                                onClick={() => {
                                  const code = ssoCodeInput.trim()
                                  if (code) {
                                    setSsoCodeInput("")
                                    void onExchangeSsoCode(code)
                                  }
                                }}
                              >
                                {t("center.auth.ssoManualCodeSubmit")}
                              </Button>
                            </div>
                          )}
                        </div>
                      )}
                    </div>
                  )}
                  {primaryFields.length > 0 && (
                    <div className={webHostedMode ? "space-y-3" : "grid grid-cols-1 gap-2 sm:grid-cols-3"}>
                      {primaryFields.map((field) => {
                        const cleanField = field.trim()
                        const label = KNOWN_FIELDS.has(cleanField) ? t(`center.auth.fields.${cleanField}`) : field
                        const placeholder = webHostedMode
                          ? cleanField === "username"
                            ? "root / alice"
                            : /password|secret/i.test(cleanField)
                              ? "••••••••"
                              : ""
                          : label
                        return (
                          <label key={field} className="flex flex-col gap-1.5 text-xs font-medium text-[var(--ai4j-text-secondary)]">
                            <span>{label}</span>
                            <Input
                              name={field}
                              data-testid={`center-auth-field-${field}`}
                              type={/password|secret|token/i.test(field) ? "password" : "text"}
                              autoComplete={field === "password" ? "current-password" : field === "username" ? "username" : "off"}
                              value={fieldValues[field] ?? ""}
                              onChange={(e) => setFieldValues((prev) => ({ ...prev, [field]: e.target.value }))}
                              placeholder={placeholder}
                              className={webHostedMode ? "h-9 bg-[var(--ai4j-surface-0)] text-sm" : "h-8 font-mono text-xs"}
                            />
                          </label>
                        )
                      })}
                    </div>
                  )}
                  {activeMethod.loginSupported && (
                    <div className={webHostedMode ? "pt-1" : "flex justify-end pt-1"}>
                      <Button
                        type="submit"
                        size={webHostedMode ? "default" : "sm"}
                        variant="primary"
                        className={webHostedMode ? "h-9 w-full" : undefined}
                        data-testid="center-auth-submit"
                        disabled={signingIn}
                        onClick={(e) => {
                          e.preventDefault()
                          handleSubmitLogin()
                        }}
                      >
                        {signingIn ? t("center.auth.signingIn") : t("center.auth.signInAction")}
                      </Button>
                    </div>
                  )}
                  {webHostedMode && hasTenantField && (
                    <div className="border-t border-[var(--ai4j-border-subtle)] pt-3">
                      <button
                        type="button"
                        data-testid="center-auth-toggle-tenant"
                        onClick={() => setShowTenantInput((v) => !v)}
                        className="inline-flex items-center gap-1 text-xs text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)] cursor-pointer"
                      >
                        <span>{t("center.hubConsole.advancedTenantToggle")}</span>
                        <ChevronDown className={`h-3 w-3 transition-transform ${showTenantInput ? "rotate-180" : ""}`} />
                      </button>
                      {showTenantInput && (
                        <label className="mt-2 flex flex-col gap-1 text-xs text-[var(--ai4j-text-secondary)]">
                          <span>{t("center.auth.fields.tenantId")}</span>
                          <Input
                            name="tenantId"
                            data-testid="center-auth-field-tenantId"
                            value={fieldValues.tenantId ?? "default"}
                            onChange={(e) => setFieldValues((prev) => ({ ...prev, tenantId: e.target.value }))}
                            placeholder="default"
                            className="h-8 bg-[var(--ai4j-surface-0)] font-mono text-xs"
                          />
                        </label>
                      )}
                    </div>
                  )}
                </form>
              )}
            </div>
          )}
        </div>
      )}
    </div>
  )
}

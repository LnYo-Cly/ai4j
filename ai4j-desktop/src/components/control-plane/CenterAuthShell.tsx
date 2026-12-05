import {
  Building2,
  ExternalLink,
  Globe,
  KeyRound,
  LogOut,
  Plus,
  RefreshCw,
  Server,
  Shield,
  Trash2,
  UserCheck,
} from "lucide-react"
import { useEffect, useMemo, useState } from "react"
import { useTranslation } from "react-i18next"
import type {
  AuthCapabilityManifest,
  AuthMethodsDiscoveryResponse,
  CenterAuthPrincipal,
  CenterDepartmentInfo,
  CenterLoginPayload,
  CenterProfile,
} from "@/api/centerTypes"
import { DEFAULT_CENTER_BASE_PATH } from "@/api/centerClient"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { selectDefaultAuthMethod } from "@/lib/centerStore"

export interface CenterAuthShellProps {
  profiles: CenterProfile[]
  activeProfile: CenterProfile
  discovery: AuthMethodsDiscoveryResponse | null
  discovering?: boolean
  signingIn?: boolean
  principal: CenterAuthPrincipal | null
  departments?: CenterDepartmentInfo[]
  onSelectProfile: (profileId: string) => void
  onSaveProfile: (profile: CenterProfile) => void
  onRemoveProfile?: (profileId: string) => void
  onDiscover: () => Promise<void> | void
  onLogin: (payload: CenterLoginPayload) => Promise<void> | void
  onLogout?: () => Promise<void> | void
}

function resolveFieldLabelKey(field: string): string {
  const f = field.trim()
  if (f === "tenantId" || f === "username" || f === "password" || f === "token" || f === "deviceId") {
    return `center.auth.fields.${f}`
  }
  return ""
}

function defaultLoginFields(manifest: AuthCapabilityManifest): string[] {
  if (manifest.loginFields && manifest.loginFields.length > 0) {
    return manifest.loginFields
  }
  if (manifest.authMode === "PASSWORD_TOKEN") {
    return manifest.multiTenantSupported ? ["tenantId", "username", "password"] : ["username", "password"]
  }
  if (manifest.authMode === "OIDC_SSO") {
    return manifest.loginSupported ? ["token"] : []
  }
  if (manifest.authMode === "NODE_TOKEN") {
    return ["token"]
  }
  return []
}

export function inferCredentialsType(
  manifest: AuthCapabilityManifest,
  values: Record<string, string>,
): "LOCAL" | "PASSWORD" | "BEARER_TOKEN" | "OIDC_JWT" | "NODE_TOKEN" | "CUSTOM" | undefined {
  if (manifest.authMode === "LOCAL_SINGLE_OWNER") return "LOCAL"
  if (manifest.authMode === "OIDC_SSO") return values.token?.trim() ? "OIDC_JWT" : "CUSTOM"
  if (manifest.authMode === "NODE_TOKEN") return "NODE_TOKEN"
  if (values.username?.trim()) return "PASSWORD"
  if (values.token?.trim()) return "BEARER_TOKEN"
  return undefined
}

export function CenterAuthShell({
  profiles,
  activeProfile,
  discovery,
  discovering = false,
  signingIn = false,
  principal,
  departments = [],
  onSelectProfile,
  onSaveProfile,
  onRemoveProfile,
  onDiscover,
  onLogin,
  onLogout,
}: CenterAuthShellProps) {
  const { t } = useTranslation()
  const methods = discovery?.methods ?? []

  const [addingProfile, setAddingProfile] = useState(false)
  const [draftName, setDraftName] = useState("")
  const [draftBaseUrl, setDraftBaseUrl] = useState("")
  const [draftBasePath, setDraftBasePath] = useState(DEFAULT_CENTER_BASE_PATH)
  const [draftTenant, setDraftTenant] = useState("")

  const defaultMethod = useMemo(
    () => selectDefaultAuthMethod(methods, activeProfile.providerId),
    [methods, activeProfile.providerId],
  )
  const [selectedProviderId, setSelectedProviderId] = useState<string>(defaultMethod?.providerId ?? "")
  const [fieldValues, setFieldValues] = useState<Record<string, string>>({
    tenantId: activeProfile.tenantId || "",
  })

  useEffect(() => {
    if (defaultMethod && !methods.some((m) => m.providerId === selectedProviderId)) {
      setSelectedProviderId(defaultMethod.providerId)
    }
  }, [defaultMethod, methods, selectedProviderId])

  useEffect(() => {
    setFieldValues((prev) => ({
      ...prev,
      tenantId: activeProfile.tenantId || prev.tenantId || "",
    }))
  }, [activeProfile.id, activeProfile.tenantId])

  const activeMethod = useMemo(
    () => methods.find((m) => m.providerId === selectedProviderId) ?? defaultMethod,
    [methods, selectedProviderId, defaultMethod],
  )
  const activeFields = useMemo(
    () => (activeMethod ? defaultLoginFields(activeMethod) : []),
    [activeMethod],
  )

  const handleSaveNewProfile = () => {
    const cleanUrl = draftBaseUrl.trim()
    const cleanName = draftName.trim() || (cleanUrl ? cleanUrl.replace(/^https?:\/\//i, "") : "Same-Origin Center")
    const profile: CenterProfile = {
      id: `center-${Date.now()}`,
      name: cleanName,
      baseUrl: cleanUrl,
      basePath: draftBasePath.trim() || DEFAULT_CENTER_BASE_PATH,
      tenantId: draftTenant.trim() || undefined,
      isSameOrigin: !cleanUrl,
    }
    onSaveProfile(profile)
    setAddingProfile(false)
    setDraftName("")
    setDraftBaseUrl("")
    setDraftTenant("")
  }

  const handleSubmitLogin = () => {
    if (!activeMethod) return
    const payload: CenterLoginPayload = {
      providerId: activeMethod.providerId,
      type: inferCredentialsType(activeMethod, fieldValues),
    }
    const extraAttrs: Record<string, unknown> = {}
    for (const field of activeFields) {
      const val = (fieldValues[field] || "").trim()
      if (!val) continue
      if (field === "tenantId") payload.tenantId = val
      else if (field === "username") payload.username = val
      else if (field === "password") payload.password = val
      else if (field === "token") payload.token = val
      else if (field === "deviceId") payload.deviceId = val
      else extraAttrs[field] = val
    }
    if (!payload.tenantId && activeProfile.tenantId) {
      payload.tenantId = activeProfile.tenantId
    }
    if (Object.keys(extraAttrs).length > 0) {
      payload.attributes = extraAttrs
    }
    void onLogin(payload)
  }

  return (
    <div
      data-testid="center-auth-shell"
      className="rounded-2xl border border-zinc-200/85 bg-white p-4 shadow-2xs dark:border-zinc-800/85 dark:bg-zinc-900/70"
    >
      {/* Multi-Profile Strip & Hosting Indicators */}
      <div className="flex flex-wrap items-center justify-between gap-2 border-b border-zinc-200/75 pb-3 dark:border-zinc-800/75">
        <div className="flex flex-wrap items-center gap-2">
          <span className="inline-flex items-center gap-1.5 text-[12px] font-semibold text-zinc-800 dark:text-zinc-100">
            {activeProfile.isSameOrigin ? (
              <Globe className="h-3.5 w-3.5 text-blue-500" />
            ) : (
              <Server className="h-3.5 w-3.5 text-blue-500" />
            )}
            <span>{t("center.profile.selectorLabel")}</span>
          </span>
          <select
            aria-label={t("center.profile.selectorLabel")}
            value={activeProfile.id}
            onChange={(e) => onSelectProfile(e.target.value)}
            className="h-7 rounded-lg border border-zinc-200/90 bg-zinc-50 px-2 text-[12px] text-zinc-800 dark:border-zinc-700 dark:bg-zinc-900 dark:text-zinc-100"
          >
            {profiles.map((p) => (
              <option key={p.id} value={p.id}>
                {p.name}
              </option>
            ))}
          </select>
          <Badge variant={activeProfile.isSameOrigin ? "blue" : "outline"}>
            {activeProfile.isSameOrigin ? t("center.sameOriginBadge") : t("center.remoteCenterBadge")}
          </Badge>
          {discovery && (
            <Badge variant={discovery.multiTenant ? "violet" : "default"}>
              {discovery.multiTenant ? t("center.multiTenantBadge") : t("center.singleTenantBadge")}
            </Badge>
          )}
        </div>

        <div className="flex items-center gap-1.5">
          <Button size="sm" variant="ghost" onClick={() => void onDiscover()} disabled={discovering}>
            <RefreshCw className={`h-3.5 w-3.5 ${discovering ? "animate-spin" : ""}`} />
            <span>{t("center.profile.discoverMethods")}</span>
          </Button>
          <Button size="sm" variant="outline" onClick={() => setAddingProfile((v) => !v)}>
            <Plus className="h-3.5 w-3.5" />
            <span>{t("center.profile.addProfile")}</span>
          </Button>
          {onRemoveProfile && profiles.length > 1 && !activeProfile.isSameOrigin && (
            <Button
              size="icon-sm"
              variant="destructive"
              aria-label={t("center.profile.removeProfile")}
              onClick={() => onRemoveProfile(activeProfile.id)}
            >
              <Trash2 className="h-3.5 w-3.5" />
            </Button>
          )}
        </div>
      </div>

      {/* Add Profile Inline Editor (Zero-Credential: URL + basePath + tenant only) */}
      {addingProfile && (
        <div className="mt-3 grid grid-cols-1 gap-2 rounded-xl border border-zinc-200/80 bg-zinc-50/80 p-3 sm:grid-cols-4 dark:border-zinc-800 dark:bg-zinc-950/60">
          <Input
            value={draftName}
            onChange={(e) => setDraftName(e.target.value)}
            placeholder={t("center.profile.profileNamePlaceholder")}
            className="h-8 text-[12px]"
          />
          <Input
            value={draftBaseUrl}
            onChange={(e) => setDraftBaseUrl(e.target.value)}
            placeholder={t("center.profile.baseUrlPlaceholder")}
            className="h-8 font-mono text-[12px]"
          />
          <Input
            value={draftBasePath}
            onChange={(e) => setDraftBasePath(e.target.value)}
            placeholder={DEFAULT_CENTER_BASE_PATH}
            className="h-8 font-mono text-[12px]"
          />
          <div className="flex items-center gap-1.5">
            <Input
              value={draftTenant}
              onChange={(e) => setDraftTenant(e.target.value)}
              placeholder={t("center.profile.tenantPlaceholder")}
              className="h-8 font-mono text-[12px]"
            />
            <Button size="sm" variant="primary" onClick={handleSaveNewProfile}>
              {t("common.save")}
            </Button>
          </div>
        </div>
      )}

      {/* Signed-in Identity Summary OR Backend-Driven Auth Form */}
      {principal ? (
        <div
          data-testid="center-auth-principal"
          className="mt-3 flex flex-wrap items-center justify-between gap-3"
        >
          <div className="flex flex-wrap items-center gap-2 text-[12px]">
            <UserCheck className="h-4 w-4 text-emerald-500" />
            <span className="font-semibold text-zinc-900 dark:text-zinc-100">
              {t("center.auth.signedInAs", { name: principal.displayName || principal.principalId })}
            </span>
            <Badge variant="emerald">{principal.tenantId}</Badge>
            {(principal.roles ?? []).map((role) => (
              <Badge key={role} variant="outline">
                {role}
              </Badge>
            ))}
            {departments.length > 0 && (
              <span className="inline-flex items-center gap-1 text-[11.5px] text-zinc-500 dark:text-zinc-400">
                <Building2 className="h-3 w-3" />
                <span>{departments.map((d) => d.name).join(" · ")}</span>
              </span>
            )}
          </div>
          {onLogout && (
            <Button size="sm" variant="outline" onClick={() => void onLogout()}>
              <LogOut className="h-3.5 w-3.5" />
              <span>{t("center.auth.signOutAction")}</span>
            </Button>
          )}
        </div>
      ) : (
        <div className="mt-3 space-y-3">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <div className="flex items-center gap-1.5 text-[12.5px] font-semibold text-zinc-800 dark:text-zinc-100">
              <KeyRound className="h-3.5 w-3.5 text-blue-500" />
              <span>{t("center.auth.signInTitle")}</span>
            </div>
            <span className="inline-flex items-center gap-1 text-[11px] text-zinc-500 dark:text-zinc-400">
              <Shield className="h-3 w-3 text-emerald-500" />
              <span>{t("center.zeroCredentialNotice")}</span>
            </span>
          </div>

          {discovering ? (
            <div className="text-[12px] text-zinc-500">{t("center.auth.discovering")}</div>
          ) : methods.length === 0 ? (
            <div className="rounded-xl border border-amber-200/80 bg-amber-50/70 px-3 py-2 text-[12px] text-amber-800 dark:border-amber-500/30 dark:bg-amber-500/10 dark:text-amber-200">
              {t("center.auth.noMethods")}
            </div>
          ) : (
            <div className="space-y-3">
              {/* Dynamically rendered provider selector from /api/auth/methods */}
              <div className="flex flex-wrap gap-1.5" role="tablist" aria-label={t("center.auth.providerLabel")}>
                {methods.map((method) => {
                  const selected = activeMethod?.providerId === method.providerId
                  return (
                    <button
                      key={method.providerId}
                      type="button"
                      role="tab"
                      aria-selected={selected}
                      data-testid={`center-auth-provider-${method.providerId}`}
                      onClick={() => setSelectedProviderId(method.providerId)}
                      className={`inline-flex items-center gap-1.5 rounded-xl border px-3 py-1.5 text-[12px] transition-colors cursor-pointer ${
                        selected
                          ? "border-blue-500 bg-blue-50/80 font-semibold text-blue-700 dark:border-blue-400 dark:bg-blue-500/15 dark:text-blue-200"
                          : "border-zinc-200 bg-zinc-50/80 text-zinc-600 hover:border-zinc-300 dark:border-zinc-800 dark:bg-zinc-900 dark:text-zinc-300"
                      }`}
                    >
                      <span>{method.displayName}</span>
                      <Badge variant="outline">{method.authMode}</Badge>
                    </button>
                  )
                })}
              </div>

              {activeMethod && (
                <div className="space-y-2.5 rounded-xl border border-zinc-200/80 bg-zinc-50/60 p-3 dark:border-zinc-800 dark:bg-zinc-950/50">
                  {activeMethod.authMode === "LOCAL_SINGLE_OWNER" && (
                    <p className="text-[12px] text-zinc-600 dark:text-zinc-300">
                      {t("center.auth.localAutoHint")}
                    </p>
                  )}

                  {activeMethod.authMode === "NODE_TOKEN" && (
                    <p className="text-[12px] text-amber-700 dark:text-amber-300">
                      {t("center.auth.nodeTokenHint")}
                    </p>
                  )}

                  {activeMethod.interactiveLoginUrl && (
                    <div className="flex flex-wrap items-center justify-between gap-2 rounded-lg border border-blue-200/80 bg-blue-50/60 px-3 py-2 dark:border-blue-500/30 dark:bg-blue-500/10">
                      <div className="text-[12px] text-blue-800 dark:text-blue-200">
                        <div className="font-medium">
                          {activeMethod.issuer ? `Issuer: ${activeMethod.issuer}` : activeMethod.displayName}
                        </div>
                        <div className="text-[11px] opacity-80">{t("center.auth.ssoExchangeHint")}</div>
                      </div>
                      <a
                        href={activeMethod.interactiveLoginUrl}
                        target="_blank"
                        rel="noreferrer"
                        className="inline-flex items-center gap-1 rounded-lg bg-blue-600 px-3 py-1.5 text-[12px] font-medium text-white hover:bg-blue-700"
                      >
                        <span>{t("center.auth.openSsoUrl")}</span>
                        <ExternalLink className="h-3.5 w-3.5" />
                      </a>
                    </div>
                  )}

                  {activeFields.length > 0 && (
                    <div className="grid grid-cols-1 gap-2 sm:grid-cols-3">
                      {activeFields.map((field) => {
                        const labelKey = resolveFieldLabelKey(field)
                        const label = labelKey ? t(labelKey) : field
                        const isSecret = /password|secret|token/i.test(field)
                        return (
                          <label key={field} className="flex flex-col gap-1 text-[11.5px] text-zinc-600 dark:text-zinc-300">
                            <span>{label}</span>
                            <Input
                              name={field}
                              data-testid={`center-auth-field-${field}`}
                              type={isSecret ? "password" : "text"}
                              value={fieldValues[field] ?? ""}
                              onChange={(e) =>
                                setFieldValues((prev) => ({ ...prev, [field]: e.target.value }))
                              }
                              placeholder={label}
                              className="h-8 font-mono text-[12px]"
                            />
                          </label>
                        )
                      })}
                    </div>
                  )}

                  {activeMethod.loginSupported && (
                    <div className="flex justify-end pt-1">
                      <Button
                        size="sm"
                        variant="primary"
                        data-testid="center-auth-submit"
                        disabled={signingIn}
                        onClick={handleSubmitLogin}
                      >
                        {signingIn ? t("center.auth.signingIn") : t("center.auth.signInAction")}
                      </Button>
                    </div>
                  )}
                </div>
              )}
            </div>
          )}
        </div>
      )}
    </div>
  )
}

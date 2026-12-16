import { useTranslation } from "react-i18next"
import type { HubAuthAdminConfig } from "@/api/centerTypes"
import { CP_CARD_CLASS } from "@/components/control-plane/controlPlanePrimitives"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { Switch } from "@/components/ui/switch"

export interface HubOrgSsoSectionProps {
  authConfig: HubAuthAdminConfig
  oidcSecretInput: string
  proxySecretInput: string
  oidcGroupsCsv: string
  proxyGroupsCsv: string
  bootstrapEmailsCsv: string
  busy: string | null
  onAuthConfigChange: (updater: (prev: HubAuthAdminConfig) => HubAuthAdminConfig) => void
  onOidcSecretChange: (val: string) => void
  onProxySecretChange: (val: string) => void
  onOidcGroupsChange: (val: string) => void
  onProxyGroupsChange: (val: string) => void
  onBootstrapEmailsChange: (val: string) => void
  onSave: () => void
}

export function HubOrgSsoSection({
  authConfig,
  oidcSecretInput,
  proxySecretInput,
  oidcGroupsCsv,
  proxyGroupsCsv,
  bootstrapEmailsCsv,
  busy,
  onAuthConfigChange,
  onOidcSecretChange,
  onProxySecretChange,
  onOidcGroupsChange,
  onProxyGroupsChange,
  onBootstrapEmailsChange,
  onSave,
}: HubOrgSsoSectionProps) {
  const { t } = useTranslation()

  return (
    <div className="space-y-6">
      <div className={`${CP_CARD_CLASS} space-y-4 p-5`}>
        <div className="flex items-start justify-between gap-4">
          <div className="space-y-0.5">
            <div className="text-sm font-semibold text-[var(--ai4j-text-primary)]">
              OIDC PKCE (Entra ID / Okta / Keycloak / Feishu)
            </div>
            <p className="text-xs text-[var(--ai4j-text-muted)]">{t("center.hubConsole.ssoOidcDesc")}</p>
          </div>
          <div className="flex shrink-0 items-center gap-2">
            <span className="text-xs text-[var(--ai4j-text-secondary)]">
              {t("center.hubConsole.enabledLabel")}
            </span>
            <Switch
              data-testid="hub-sso-oidc-enabled"
              checked={authConfig.oidcEnabled}
              onCheckedChange={(checked) => onAuthConfigChange((c) => ({ ...c, oidcEnabled: checked }))}
              aria-label={`OIDC ${t("center.hubConsole.enabledLabel")}`}
            />
          </div>
        </div>

        <div className="grid grid-cols-1 gap-4 sm:grid-cols-2">
          <div className="space-y-1">
            <label className="block text-xs font-medium text-[var(--ai4j-text-secondary)]">
              {t("center.hubConsole.ssoFieldDisplayName")}
            </label>
            <Input
              value={authConfig.oidcDisplayName}
              onChange={(e) => onAuthConfigChange((c) => ({ ...c, oidcDisplayName: e.target.value }))}
              placeholder="Enterprise SSO (OIDC)"
              className="h-9 text-xs"
            />
          </div>
          <div className="space-y-1">
            <label className="block text-xs font-medium text-[var(--ai4j-text-secondary)]">
              {t("center.hubConsole.ssoFieldIssuer")}
            </label>
            <Input
              value={authConfig.oidcIssuer}
              onChange={(e) => onAuthConfigChange((c) => ({ ...c, oidcIssuer: e.target.value }))}
              placeholder="https://login.microsoftonline.com/.../v2.0"
              className="h-9 font-mono text-xs"
            />
          </div>
          <div className="space-y-1">
            <label className="block text-xs font-medium text-[var(--ai4j-text-secondary)]">
              {t("center.hubConsole.ssoFieldClientId")}
            </label>
            <Input
              value={authConfig.oidcClientId}
              onChange={(e) => onAuthConfigChange((c) => ({ ...c, oidcClientId: e.target.value }))}
              placeholder="00000000-0000-0000-0000-000000000000"
              className="h-9 font-mono text-xs"
            />
          </div>
          <div className="space-y-1">
            <label className="block text-xs font-medium text-[var(--ai4j-text-secondary)]">
              {t("center.hubConsole.ssoFieldClientSecret")}
            </label>
            <Input
              type="password"
              value={oidcSecretInput}
              onChange={(e) => onOidcSecretChange(e.target.value)}
              placeholder={
                authConfig.oidcClientSecretConfigured
                  ? t("center.hubConsole.secretConfiguredPlaceholder")
                  : "••••••••"
              }
              className="h-9 font-mono text-xs"
            />
          </div>
          <div className="space-y-1">
            <label className="block text-xs font-medium text-[var(--ai4j-text-secondary)]">
              {t("center.hubConsole.ssoFieldAdminGroups")}
            </label>
            <Input
              value={oidcGroupsCsv}
              onChange={(e) => onOidcGroupsChange(e.target.value)}
              placeholder="ai4j-admins, platform-leads"
              className="h-9 font-mono text-xs"
            />
          </div>
          <div className="space-y-1">
            <label className="block text-xs font-medium text-[var(--ai4j-text-secondary)]">
              {t("center.hubConsole.ssoFieldBootstrapEmails")}
            </label>
            <Input
              value={bootstrapEmailsCsv}
              onChange={(e) => onBootstrapEmailsChange(e.target.value)}
              placeholder="admin@company.com"
              className="h-9 font-mono text-xs"
            />
          </div>
        </div>
      </div>

      <div className={`${CP_CARD_CLASS} space-y-4 p-5`}>
        <div className="flex items-start justify-between gap-4">
          <div className="space-y-0.5">
            <div className="text-sm font-semibold text-[var(--ai4j-text-primary)]">
              Beyond / Zero-Trust Trusted Proxy
            </div>
            <p className="text-xs text-[var(--ai4j-text-muted)]">{t("center.hubConsole.ssoProxyDesc")}</p>
          </div>
          <div className="flex shrink-0 items-center gap-2">
            <span className="text-xs text-[var(--ai4j-text-secondary)]">
              {t("center.hubConsole.enabledLabel")}
            </span>
            <Switch
              data-testid="hub-sso-proxy-enabled"
              checked={authConfig.proxyEnabled}
              onCheckedChange={(checked) => onAuthConfigChange((c) => ({ ...c, proxyEnabled: checked }))}
              aria-label={`Proxy ${t("center.hubConsole.enabledLabel")}`}
            />
          </div>
        </div>

        <div className="grid grid-cols-1 gap-4 sm:grid-cols-2">
          <div className="space-y-1">
            <label className="block text-xs font-medium text-[var(--ai4j-text-secondary)]">
              {t("center.hubConsole.ssoFieldDisplayName")}
            </label>
            <Input
              value={authConfig.proxyDisplayName}
              onChange={(e) => onAuthConfigChange((c) => ({ ...c, proxyDisplayName: e.target.value }))}
              placeholder="Corporate Gateway (Beyond / Proxy)"
              className="h-9 text-xs"
            />
          </div>
          <div className="space-y-1">
            <label className="block text-xs font-medium text-[var(--ai4j-text-secondary)]">
              {t("center.hubConsole.ssoFieldProxySecret")}
            </label>
            <Input
              type="password"
              value={proxySecretInput}
              onChange={(e) => onProxySecretChange(e.target.value)}
              placeholder={
                authConfig.proxySharedSecretConfigured
                  ? t("center.hubConsole.secretConfiguredPlaceholder")
                  : "X-Ai4j-Proxy-Secret"
              }
              className="h-9 font-mono text-xs"
            />
          </div>
          <div className="space-y-1">
            <label className="block text-xs font-medium text-[var(--ai4j-text-secondary)]">
              {t("center.hubConsole.ssoFieldProxyUserHeader")}
            </label>
            <Input
              value={authConfig.proxyUserHeader}
              onChange={(e) => onAuthConfigChange((c) => ({ ...c, proxyUserHeader: e.target.value }))}
              placeholder="X-Forwarded-User"
              className="h-9 font-mono text-xs"
            />
          </div>
          <div className="space-y-1">
            <label className="block text-xs font-medium text-[var(--ai4j-text-secondary)]">
              {t("center.hubConsole.ssoFieldProxyAdminGroups")}
            </label>
            <Input
              value={proxyGroupsCsv}
              onChange={(e) => onProxyGroupsChange(e.target.value)}
              placeholder="beyond-admins"
              className="h-9 font-mono text-xs"
            />
          </div>
        </div>
      </div>

      <div className="flex justify-end">
        <Button
          size="sm"
          variant="primary"
          data-testid="hub-sso-save-btn"
          disabled={busy === "save-sso"}
          onClick={onSave}
        >
          {t("center.hubConsole.saveSsoAction")}
        </Button>
      </div>
    </div>
  )
}

import {
  CheckCircle2,
  ChevronRight,
  ExternalLink,
  Globe,
  Link2,
  Loader2,
  LogIn,
  LogOut,
  Plus,
  Server,
  Trash2,
} from "lucide-react"
import { useState } from "react"
import { useTranslation } from "react-i18next"
import { DEFAULT_CENTER_BASE_PATH, HarnessCenterClient } from "@/api/centerClient"
import type { AuthCapabilityManifest, AuthMethodsDiscoveryResponse, CenterLoginPayload, CenterProfile } from "@/api/centerTypes"
import { CenterMeshCard } from "@/components/center/CenterMeshCard"
import { CenterAuthShell } from "@/components/control-plane/CenterAuthShell"
import { getTenantRoleMeta } from "@/components/control-plane/hubRoleMeta"
import { ProjectBindingDialog, type BindProjectRequest, type BindProjectResult } from "@/components/control-plane/members/ProjectBindingDialog"
import {
  EmptyDashedBox,
  SETTINGS_CARD_CLS,
  SETTINGS_DIVIDE_CARD_CLS,
  SettingsRow,
  SettingsSectionHeader,
} from "@/components/settings/settingsPrimitives"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog"
import { Input } from "@/components/ui/input"
import { emitCenterBindingsUpdated } from "@/hooks/useCenterBindings"
import { runBrowserSsoFlow } from "@/lib/centerBrowserSso"
import { createProjectBindingEntry } from "@/lib/centerIsolation"
import { loadCenterProfiles, saveCenterProfiles, upsertCenterProfile } from "@/lib/centerStore"
import type { MeshHttpTransport } from "@/services/meshClient"

export interface SettingsCenterSyncPanelProps {
  client?: MeshHttpTransport
  workspacePath?: string
  meshCard?: React.ReactNode
  onOpenControlPlane?: () => void
  onToast?: (message: string) => void
}

function isPlaceholderLocalProfile(p: CenterProfile): boolean {
  return p.id === "local-center" && !p.accessToken && !p.principal && !p.lastConnectedAt
}

export function SettingsCenterSyncPanel({
  client,
  workspacePath = "",
  meshCard,
  onOpenControlPlane,
  onToast,
}: SettingsCenterSyncPanelProps) {
  const { t } = useTranslation()
  const toast = (msg: string) => onToast?.(msg)
  const [profState, setProfState] = useState(() => loadCenterProfiles())
  const [addOpen, setAddOpen] = useState(false)
  const [draftUrl, setDraftUrl] = useState("")
  const [draftName, setDraftName] = useState("")
  const [addingBusy, setAddingBusy] = useState(false)
  const [addError, setAddError] = useState<string | null>(null)

  const [loginTargetId, setLoginTargetId] = useState<string | null>(null)
  const [discoveryById, setDiscoveryById] = useState<Record<string, AuthMethodsDiscoveryResponse | null>>({})
  const [discoveringId, setDiscoveringId] = useState<string | null>(null)
  const [signingInId, setSigningInId] = useState<string | null>(null)
  const [bindProfile, setBindProfile] = useState<CenterProfile | null>(null)

  const visibleProfiles = profState.profiles.filter((p) => !isPlaceholderLocalProfile(p))

  const persist = (profiles: CenterProfile[], activeProfileId: string) => {
    setProfState({ profiles, activeProfileId })
    saveCenterProfiles(profiles, activeProfileId)
  }

  const makeClient = (p: CenterProfile) =>
    new HarnessCenterClient({
      baseUrl: p.baseUrl,
      basePath: p.basePath,
      accessToken: p.accessToken,
      tenantId: p.tenantId,
    })

  const probeCenter = async (p: CenterProfile) => {
    setDiscoveringId(p.id)
    try {
      const disc = await makeClient(p).discoverAuthMethods()
      setDiscoveryById((prev) => ({ ...prev, [p.id]: disc }))
      return disc
    } catch (err) {
      setDiscoveryById((prev) => ({ ...prev, [p.id]: null }))
      toast(err instanceof Error ? err.message : t("center.settingsSync.connectFailed"))
      return null
    } finally {
      setDiscoveringId(null)
    }
  }

  const handleAddCenter = async (e: React.FormEvent) => {
    e.preventDefault()
    const cleanUrl = draftUrl.trim().replace(/\/+$/, "")
    if (!cleanUrl) return
    setAddingBusy(true)
    setAddError(null)
    try {
      const normalizedUrl = /^https?:\/\//i.test(cleanUrl) ? cleanUrl : `http://${cleanUrl}`
      const probeClient = new HarnessCenterClient({ baseUrl: normalizedUrl, basePath: DEFAULT_CENTER_BASE_PATH })
      const disc = await probeClient.discoverAuthMethods()
      if (!disc || !Array.isArray(disc.methods) || disc.methods.length === 0) {
        setAddError(t("center.settingsSync.connectFailed"))
        return
      }
      const id = `center-${Date.now()}`
      const hostLabel = normalizedUrl.replace(/^https?:\/\//i, "")
      const nextProfile: CenterProfile = {
        id,
        name: draftName.trim() || hostLabel,
        baseUrl: normalizedUrl,
        basePath: DEFAULT_CENTER_BASE_PATH,
        isSameOrigin: false,
      }
      const nextList = upsertCenterProfile(
        profState.profiles.filter((p) => !isPlaceholderLocalProfile(p)),
        nextProfile,
      )
      persist(nextList, id)
      setDiscoveryById((prev) => ({ ...prev, [id]: disc }))
      setLoginTargetId(id)
      setDraftUrl("")
      setDraftName("")
      setAddOpen(false)
    } catch (err) {
      setAddError(err instanceof Error ? err.message : t("center.settingsSync.connectFailed"))
    } finally {
      setAddingBusy(false)
    }
  }

  const handleRemoveCenter = (id: string) => {
    const remaining = profState.profiles.filter((p) => p.id !== id)
    const fallback = remaining[0]?.id ?? ""
    persist(remaining, fallback)
    if (loginTargetId === id) setLoginTargetId(null)
  }

  const handleOpenSignIn = (p: CenterProfile) => {
    if (loginTargetId === p.id) {
      setLoginTargetId(null)
      return
    }
    setLoginTargetId(p.id)
    if (!discoveryById[p.id]) void probeCenter(p)
  }

  const handleLogin = async (profile: CenterProfile, payload: CenterLoginPayload) => {
    setSigningInId(profile.id)
    try {
      const session = await makeClient(profile).login(payload)
      const updated: CenterProfile = {
        ...profile,
        providerId: payload.providerId || profile.providerId,
        tenantId: session.principal.tenantId,
        accessToken: session.accessToken,
        principal: session.principal,
        lastConnectedAt: Date.now(),
      }
      persist(upsertCenterProfile(profState.profiles, updated), updated.id)
      setLoginTargetId(null)
      toast(t("center.auth.signedInToast", { tenant: session.principal.tenantId, name: session.principal.displayName || session.principal.principalId }))
    } catch (err) {
      toast(err instanceof Error ? err.message : String(err))
    } finally {
      setSigningInId(null)
    }
  }

  const handleBrowserSso = async (profile: CenterProfile, method: AuthCapabilityManifest, tenantId?: string) => {
    setSigningInId(profile.id)
    try {
      const res = await runBrowserSsoFlow({
        client: makeClient(profile),
        method,
        tenantId,
        webHostedMode: false,
        daemonClient: client,
      })
      if (res.session) {
        const updated: CenterProfile = {
          ...profile,
          providerId: method.providerId,
          tenantId: res.session.principal.tenantId,
          accessToken: res.session.accessToken,
          principal: res.session.principal,
          lastConnectedAt: Date.now(),
        }
        persist(upsertCenterProfile(profState.profiles, updated), updated.id)
        setLoginTargetId(null)
        toast(t("center.auth.signedInToast", { tenant: res.session.principal.tenantId, name: res.session.principal.displayName || res.session.principal.principalId }))
      } else if (res.awaitingManualCode) {
        toast(t("center.auth.ssoManualCodeHint"))
      }
    } catch (err) {
      toast(err instanceof Error ? err.message : String(err))
    } finally {
      setSigningInId(null)
    }
  }

  const handleLogout = async (profile: CenterProfile) => {
    await makeClient(profile).logout().catch(() => undefined)
    const updated: CenterProfile = { ...profile, accessToken: undefined, principal: null }
    persist(upsertCenterProfile(profState.profiles, updated), updated.id)
    toast(t("center.auth.signedOutToast"))
  }

  const handleBindProject = async (req: BindProjectRequest): Promise<BindProjectResult> => {
    const targetPath = req.localLedgerResolution === "PICK_ANOTHER_DIR" && req.alternateWorkspacePath ? req.alternateWorkspacePath : req.workspacePath
    if (client && typeof client.request === "function") {
      const raw = await client.request<Record<string, unknown>>("POST", "/harness/center/bindings/bind", {
        centerId: req.centerId, centerName: req.centerName, centerUrl: req.centerUrl, tenantId: req.tenantId,
        projectId: req.projectId, workspacePath: req.workspacePath, localLedgerResolution: req.localLedgerResolution,
        alternateWorkspacePath: req.alternateWorkspacePath, allowedRepoRemotes: req.spec?.allowedRepoRemotes, repoFingerprint: req.spec?.repoFingerprint,
      })
      const binding = raw?.bound ? createProjectBindingEntry({ centerId: req.centerId, centerName: req.centerName, centerUrl: req.centerUrl, tenantId: req.tenantId, projectId: req.projectId, workspacePath: targetPath, localLedgerResolution: req.localLedgerResolution, migrationStatus: raw?.migrationPlanned ? "PLANNED" : undefined, spec: req.spec }) : null
      return { bound: Boolean(raw?.bound), localLedgerPreserved: Boolean(raw?.localLedgerPreserved), migrationPlanned: Boolean(raw?.migrationPlanned), resolution: req.localLedgerResolution, binding }
    }
    const entry = createProjectBindingEntry({ centerId: req.centerId, centerName: req.centerName, centerUrl: req.centerUrl, tenantId: req.tenantId, projectId: req.projectId, workspacePath: targetPath, localLedgerResolution: req.localLedgerResolution, spec: req.spec })
    return { bound: true, localLedgerPreserved: false, migrationPlanned: false, resolution: req.localLedgerResolution, binding: entry }
  }

  return (
    <div data-testid="settings-center-panel" className="mx-auto max-w-3xl space-y-6">
      <SettingsSectionHeader icon={<Globe className="h-4 w-4 text-[var(--ai4j-text-muted)]" />} title={t("settings6.centerTitle")} />

      <section className="space-y-3">
        <div className="flex items-center justify-between gap-3">
          <h3 className="text-sm font-semibold text-[var(--ai4j-text-primary)]">
            {t("center.settingsSync.centersTitle")}
          </h3>
          <Button
            size="sm"
            variant="primary"
            data-testid="settings-add-center-btn"
            onClick={() => {
              setAddError(null)
              setAddOpen(true)
            }}
          >
            <Plus className="h-3.5 w-3.5" />
            <span>{t("center.profile.addProfile")}</span>
          </Button>
        </div>

        {visibleProfiles.length === 0 ? (
          <EmptyDashedBox className="rounded-2xl py-8">
            <div className="flex flex-col items-center gap-2.5 text-center">
              <Server className="h-5 w-5 text-[var(--ai4j-text-dim)]" />
              <span className="text-xs text-[var(--ai4j-text-muted)]">
                {t("center.settingsSync.emptyCenters")}
              </span>
              <Button size="sm" variant="outline" onClick={() => setAddOpen(true)}>
                <Plus className="h-3.5 w-3.5" />
                <span>{t("center.settingsSync.addCenterTitle")}</span>
              </Button>
            </div>
          </EmptyDashedBox>
        ) : (
          <div className="space-y-3">
            {visibleProfiles.map((profile) => {
              const signedIn = Boolean(profile.accessToken && profile.principal)
              const primaryRole = profile.principal?.roles?.[0]
                ? getTenantRoleMeta(profile.principal.roles[0], t).label
                : null
              const loginOpen = loginTargetId === profile.id && !signedIn
              return (
                <div key={profile.id} data-testid={`settings-center-card-${profile.id}`} className={`${SETTINGS_CARD_CLS} space-y-3 py-4`}>
                  <div className="flex flex-wrap items-center justify-between gap-3">
                    <div className="min-w-0 space-y-1">
                      <div className="flex flex-wrap items-center gap-2">
                        <span className={`h-2 w-2 shrink-0 rounded-full ${signedIn ? "bg-[var(--radix-green-9)]" : "bg-[var(--radix-gray-8)]"}`} />
                        <span className="truncate text-sm font-semibold text-[var(--ai4j-text-primary)]">{profile.name}</span>
                        {signedIn && profile.principal && (
                          <Badge variant="emerald">
                            <CheckCircle2 className="mr-1 h-3 w-3" />
                            <span>{profile.principal.displayName || profile.principal.principalId}</span>
                            {primaryRole && <span className="ml-1 opacity-80">· {primaryRole}</span>}
                          </Badge>
                        )}
                      </div>
                      <div className="truncate font-mono text-xs text-[var(--ai4j-text-muted)]">
                        {profile.baseUrl || profile.basePath}
                      </div>
                    </div>

                    <div className="flex shrink-0 flex-wrap items-center gap-1.5">
                      {signedIn ? (
                        <>
                          <Button size="sm" variant="primary" data-testid={`settings-center-bind-${profile.id}`} onClick={() => setBindProfile(profile)}>
                            <Link2 className="h-3.5 w-3.5" />
                            <span>{t("center.settingsSync.bindProjectBtn")}</span>
                          </Button>
                          {profile.baseUrl && (
                            <a
                              href={profile.baseUrl}
                              target="_blank"
                              rel="noreferrer"
                              className="inline-flex h-7 items-center gap-1 rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] px-2.5 text-xs font-medium text-[var(--ai4j-text-secondary)] transition-colors hover:bg-[var(--ai4j-surface-2)]"
                            >
                              <span>{t("center.settingsSync.openWebBtn")}</span>
                              <ExternalLink className="h-3 w-3" />
                            </a>
                          )}
                          <Button size="sm" variant="ghost" onClick={() => void handleLogout(profile)}>
                            <LogOut className="h-3.5 w-3.5" />
                            <span>{t("center.auth.signOutAction")}</span>
                          </Button>
                        </>
                      ) : (
                        <>
                          <Button size="sm" variant="primary" data-testid={`settings-center-signin-${profile.id}`} onClick={() => handleOpenSignIn(profile)}>
                            <LogIn className="h-3.5 w-3.5" />
                            <span>{t("center.settingsSync.signInBtn")}</span>
                          </Button>
                          <Button size="icon-sm" variant="ghost" aria-label={t("center.profile.removeProfile")} onClick={() => handleRemoveCenter(profile.id)}>
                            <Trash2 className="h-3.5 w-3.5 text-[var(--ai4j-text-muted)]" />
                          </Button>
                        </>
                      )}
                    </div>
                  </div>

                  {loginOpen && (
                    <div className="border-t border-[var(--ai4j-border-subtle)] pt-3">
                      <CenterAuthShell
                        profiles={[profile]}
                        activeProfile={profile}
                        discovery={discoveryById[profile.id] ?? null}
                        discovering={discoveringId === profile.id}
                        signingIn={signingInId === profile.id}
                        principal={null}
                        webHostedMode
                        embedded
                        onSelectProfile={() => {}}
                        onSaveProfile={() => {}}
                        onDiscover={() => probeCenter(profile).then(() => undefined)}
                        onLogin={(payload) => handleLogin(profile, payload)}
                        onBrowserSso={(method, tid) => handleBrowserSso(profile, method, tid)}
                      />
                    </div>
                  )}
                </div>
              )
            })}
          </div>
        )}

        {onOpenControlPlane && (
          <div className={SETTINGS_DIVIDE_CARD_CLS}>
            <SettingsRow
              title={t("center.settingsSync.controlPlaneTitle")}
              control={
                <Button variant="outline" size="sm" data-testid="settings-open-center-ops" onClick={onOpenControlPlane}>
                  <span>{t("center.settingsSync.openControlPlaneBtn")}</span>
                  <ChevronRight className="h-3.5 w-3.5" />
                </Button>
              }
            />
          </div>
        )}
      </section>

      <section className="space-y-2">
        <div className="text-xs font-medium text-[var(--ai4j-text-muted)]">
          {t("center.settingsSync.pluginsTitle")}
        </div>
        {meshCard ?? <CenterMeshCard transport={client} onToast={onToast} />}
      </section>

      <Dialog open={addOpen} onOpenChange={setAddOpen}>
        <DialogContent data-testid="settings-add-center-dialog" className="max-w-md">
          <DialogHeader>
            <DialogTitle>{t("center.settingsSync.addCenterTitle")}</DialogTitle>
            <DialogDescription>{t("center.settingsSync.addCenterDesc")}</DialogDescription>
          </DialogHeader>
          <form onSubmit={(e) => void handleAddCenter(e)} className="mt-4 space-y-4">
            <div className="space-y-1.5">
              <label className="block text-xs font-medium text-[var(--ai4j-text-secondary)]">
                {t("center.settingsSync.urlLabel")}
              </label>
              <Input
                data-testid="settings-add-center-url"
                value={draftUrl}
                onChange={(e) => setDraftUrl(e.target.value)}
                placeholder="http://129.225.166.93:8080"
                className="h-9 font-mono text-xs"
                autoFocus
              />
            </div>
            <div className="space-y-1.5">
              <label className="block text-xs font-medium text-[var(--ai4j-text-secondary)]">
                {t("center.settingsSync.nameLabel")}
              </label>
              <Input
                data-testid="settings-add-center-name"
                value={draftName}
                onChange={(e) => setDraftName(e.target.value)}
                placeholder={t("center.profile.profileNamePlaceholder")}
                className="h-9 text-xs"
              />
            </div>
            {addError && (
              <div className="rounded-lg border border-[var(--ai4j-danger-border)] bg-[var(--ai4j-danger-soft)] px-3 py-2 text-xs text-[var(--ai4j-danger)]">
                {addError}
              </div>
            )}
            <DialogFooter>
              <Button type="button" size="sm" variant="outline" disabled={addingBusy} onClick={() => setAddOpen(false)}>
                {t("common.cancel")}
              </Button>
              <Button type="submit" size="sm" variant="primary" data-testid="settings-add-center-submit" disabled={addingBusy || !draftUrl.trim()}>
                {addingBusy && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
                <span>{addingBusy ? t("center.settingsSync.testingConnection") : t("center.settingsSync.connectAndSave")}</span>
              </Button>
            </DialogFooter>
          </form>
        </DialogContent>
      </Dialog>

      {bindProfile && (
        <ProjectBindingDialog
          open={Boolean(bindProfile)}
          onOpenChange={(open) => { if (!open) setBindProfile(null) }}
          centerId={bindProfile.id}
          centerName={bindProfile.name}
          centerUrl={bindProfile.baseUrl}
          tenantId={bindProfile.tenantId || "default"}
          defaultProjectId=""
          defaultWorkspacePath={workspacePath}
          onListAuthorizedProjects={() => makeClient(bindProfile).listAuthorizedProjects().then((res) => res.projects)}
          onFetchBindingSpec={(pid) => makeClient(bindProfile).getProjectBindingSpec(pid)}
          onBindProject={handleBindProject}
          onBound={() => {
            emitCenterBindingsUpdated()
            setBindProfile(null)
          }}
          onToast={toast}
        />
      )}
    </div>
  )
}

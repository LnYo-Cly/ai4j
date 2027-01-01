import { ArrowLeft, ChevronDown, ChevronRight, Radio, RefreshCw } from "lucide-react"
import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import { DEFAULT_CENTER_BASE_PATH, HarnessCenterClient } from "@/api/centerClient"
import { HarnessCenterM2Client } from "@/api/centerDispatchClient"
import { useCenterHttpTrust } from "@/hooks/useCenterHttpTrust"
import { withHttpSession } from "@/lib/centerProfiles"
import { isDiscoveryOnlyHub } from "@/api/centerTransport"
import { ensureLocalEdgeConnected } from "@/lib/autoConnectLocalEdge"
import { clearCenterSession, persistCenterSession } from "@/api/centerSessions"
import { profileEndpoint } from "@/api/centerClient"
import { hasCenterAuth } from "@/lib/centerProfiles"
import {
  CenterApiError,
  type AuthCapabilityManifest, type AuthMethodsDiscoveryResponse, type CenterAgendaItem,
  type CenterAuthPrincipal, type CenterAuthSession, type CenterFleetNodeRecord,
  type CenterLoginPayload, type CenterProfile, type HubBootstrapStatus,
  type HubCreateProjectPayload, type ProjectBindingSpec, type PublicHarnessBoardResponse,
} from "@/api/centerTypes"
import { HubConsoleHeaderBar } from "@/components/control-plane/HubConsoleHeaderBar"
import { HubOnboardingEmptyState } from "@/components/control-plane/HubOnboardingEmptyState"
import { HubOrgAdminPanel } from "@/components/control-plane/HubOrgAdminPanel"
import { HubProjectSidebar, type HubClusterSection, type HubOrgSection } from "@/components/control-plane/HubProjectSidebar"
import { consumeSsoCodeFromUrl, runBrowserSsoFlow } from "@/lib/centerBrowserSso"
import { CenterMeshCard } from "@/components/center/CenterMeshCard"
import { CenterAuthShell } from "@/components/control-plane/CenterAuthShell"
import { CenterDispatchTab } from "@/components/control-plane/CenterDispatchTab"
import { CenterSubTabsBar } from "@/components/control-plane/CenterSubTabsBar"
import { CenterFleetTab } from "@/components/control-plane/CenterFleetTab"
import { CenterConflictBanners, CenterLedgerPane } from "@/components/control-plane/CenterLedgerPane"
import { ProjectBindingDialog, type BindProjectRequest, type BindProjectResult } from "@/components/control-plane/members/ProjectBindingDialog"
import { ProjectMemberPanel } from "@/components/control-plane/members/ProjectMemberPanel"
import { CenterPeerInboxTab } from "@/components/control-plane/CenterPeerInboxTab"
import { filterAgendaByScope, scopeMatches } from "@/components/control-plane/centerPrimitives"
import { parseSteerResponseReceipt, upsertControlReceipts } from "@/lib/centerControlReceipts"
import { LocalHubCard } from "@/components/control-plane/LocalHubCard"
import { PublicHarnessBoardView } from "@/components/control-plane/PublicHarnessBoardView"
import { Button } from "@/components/ui/button"
import { emitCenterBindingsUpdated } from "@/hooks/useCenterBindings"
import { buildProjectScopeKey, CenterScopedBodyCache, isPrivateWorkRecord, purgeScopeOnAuthFailure, type CenterConnectivityStatus, type ProjectBindingEntry, type ProjectScopeTuple } from "@/lib/centerIsolation"
import {
  applyCenterSseEvent, buildWorkBlockerTree, createEmptyPage, createInitialCenterState,
  dismissCenterConflict, loadCenterProfiles, mergeCursorPage, recordCenterConflict,
  saveCenterProfiles, upsertCenterProfile,
} from "@/lib/centerStore"
import type { MeshHttpTransport } from "@/services/meshClient"

export interface CenterOpsPanelProps {
  daemonClient?: MeshHttpTransport, projectKey?: string | null, workspacePath?: string | null
  onToast: (msg: string) => void
  adminOnly?: boolean
  boundCenterId?: string
  initialDispatchTaskId?: string
  initialProfiles?: CenterProfile[], webHostedMode?: boolean
  initialAuthDiscovery?: AuthMethodsDiscoveryResponse | null, initialPublicBoard?: PublicHarnessBoardResponse | null
  initialConnectivityByCenter?: Record<string, CenterConnectivityStatus>
  onOpenNodeWorkbench?: (node: CenterFleetNodeRecord) => void
  onBindProject?: (req: BindProjectRequest) => Promise<BindProjectResult>
  onProjectBound?: (entry: ProjectBindingEntry | null, result: BindProjectResult) => void
}

export function CenterOpsPanel({
  daemonClient, projectKey = null, workspacePath = null, onToast, initialProfiles,
  adminOnly = false, boundCenterId, initialDispatchTaskId,
  webHostedMode = false, initialAuthDiscovery = null, initialPublicBoard = null,
  initialConnectivityByCenter, onOpenNodeWorkbench, onBindProject, onProjectBound,
}: CenterOpsPanelProps) {
  const { t } = useTranslation()
  const boundScope = (projectKey || "").trim()
  const [profState, setProfState] = useState(() => {
    const saved = initialProfiles?.length ? { profiles: initialProfiles, activeProfileId: initialProfiles[0].id } : loadCenterProfiles()
    return boundCenterId && saved.profiles.some(p => p.id === boundCenterId) ? { ...saved, activeProfileId: boundCenterId } : saved
  })
  const activeProfile = withHttpSession(profState.profiles.find((p) => p.id === profState.activeProfileId) ?? profState.profiles[0])
  const httpTrust = useCenterHttpTrust(daemonClient)(activeProfile)
  const discoveryOnly = isDiscoveryOnlyHub(activeProfile.baseUrl) && !httpTrust.httpTrusted
  const accessToken = discoveryOnly ? undefined : activeProfile.accessToken
  const signedIn = !discoveryOnly && hasCenterAuth(activeProfile)
  const clientSession = signedIn && !accessToken
  const session = useMemo(() => ({ active: true }), [activeProfile.id, activeProfile.baseUrl, activeProfile.basePath, discoveryOnly, !webHostedMode && clientSession])
  const [stateSession, setStateSession] = useState(session)
  const [snapshot, setState] = useState(() => ({ ...createInitialCenterState(activeProfile?.tenantId), authDiscovery: initialAuthDiscovery }))
  // Do not start the next center's subscriptions or binding dialog with the previous principal.
  const state = stateSession === session ? snapshot : createInitialCenterState(activeProfile.tenantId)
  const [ui, setUi] = useState({
    subTab: (initialDispatchTaskId && activeProfile.id === boundCenterId ? "dispatch" : adminOnly && !webHostedMode ? "members" : "ledger") as "ledger" | "members" | "fleet" | "dispatch" | "peers", scopeFilter: boundScope, statusFilter: "", selectedTaskId: null as string | null,
    discovering: false, signingIn: false, loadingPage: false, busyAction: null as string | null, publicBoard: initialPublicBoard, loadingPublicBoard: false, showAuthShell: false,
  })
  const [connectivityByCenter, setConnectivityByCenter] = useState<Record<string, CenterConnectivityStatus>>(() => ({ ...(initialConnectivityByCenter ?? {}) }))
  const [accessRevokedByScope, setAccessRevokedByScope] = useState<Record<string, { code: string; message: string; purgedCount: number }>>({})
  const [scopeByProfile, setScopeByProfile] = useState<Record<string, string>>(() => (activeProfile ? { [activeProfile.id]: boundScope } : {}))
  const [selectedTaskByProfile, setSelectedTaskByProfile] = useState<Record<string, string | null>>({})
  const [bindDialogOpen, setBindDialogOpen] = useState(false)
  const [authorizedProjects, setAuthorizedProjects] = useState<ProjectBindingSpec[]>([])
  const [bootstrapStatus, setBootstrapStatus] = useState<HubBootstrapStatus | null>(null)
  const [activeOrgSection, setActiveOrgSection] = useState<HubOrgSection | null>(null)
  const [createProjectOpen, setCreateProjectOpen] = useState(false)
  const [orgRefreshTick, setOrgRefreshTick] = useState(0)
  const [localHubOpen, setLocalHubOpen] = useState(false)
  const bodyCacheRef = useRef(new CenterScopedBodyCache())
  const connectivityRef = useRef<Record<string, CenterConnectivityStatus>>({ ...(initialConnectivityByCenter ?? {}) })
  const probeConsumedRef = useRef(false)
  const prevBoundRef = useRef(boundScope)
  const patchUi = useCallback((patch: Partial<typeof ui>) => setUi((u) => ({ ...u, ...patch })), [])
  const client = useMemo(() => new HarnessCenterClient({ profileId: activeProfile.id, baseUrl: activeProfile.baseUrl, basePath: activeProfile.basePath, accessToken, tenantId: activeProfile.tenantId }), [activeProfile.id, activeProfile.baseUrl, activeProfile.basePath, accessToken, activeProfile.tenantId, discoveryOnly])
  const m2Client = useMemo(() => HarnessCenterM2Client.fromCenterClient(client), [client])
  const currentScopeFilter = scopeByProfile[activeProfile.id] ?? boundScope
  const currentSelectedTaskId = selectedTaskByProfile[activeProfile.id] ?? null
  const setCurrentScopeFilter = useCallback((nextScope: string) => {
    setScopeByProfile((prev) => ({ ...prev, [activeProfile.id]: nextScope }))
    patchUi({ scopeFilter: nextScope })
  }, [activeProfile.id, patchUi])
  const setCurrentSelectedTaskId = useCallback((taskId: string | null) => {
    setSelectedTaskByProfile((prev) => ({ ...prev, [activeProfile.id]: taskId }))
    patchUi({ selectedTaskId: taskId })
  }, [activeProfile.id, patchUi])
  const activeScope = currentScopeFilter.trim() || boundScope
  const activeScopeTuple = useMemo<ProjectScopeTuple>(() => ({
    centerId: activeProfile.id,
    tenantId: state.activeTenantId || activeProfile.tenantId || "default",
    projectId: activeScope || undefined,
    workspacePath: workspacePath || "",
  }), [activeProfile.id, activeProfile.tenantId, state.activeTenantId, activeScope, workspacePath])
  const activeScopeKey = useMemo(() => buildProjectScopeKey(activeScopeTuple), [activeScopeTuple])
  const activeConnectivity = connectivityByCenter[activeProfile.id] ?? activeProfile.connectivity
  const persistProfiles = useCallback((profiles: CenterProfile[], activeProfileId: string) => {
    setProfState({ profiles, activeProfileId })
    saveCenterProfiles(profiles, activeProfileId)
  }, [])
  const saveProfile = (profile: CenterProfile) => { persistProfiles(upsertCenterProfile(profState.profiles, profile), profile.id); emitCenterBindingsUpdated() }
  const markConnectivity = useCallback((centerId: string, status: CenterConnectivityStatus, errorMsg?: string) => {
    if (connectivityRef.current[centerId] === status) return
    connectivityRef.current = { ...connectivityRef.current, [centerId]: status }
    setConnectivityByCenter((prev) => (prev[centerId] === status ? prev : { ...prev, [centerId]: status }))
    if (status !== "connected" && status !== "disconnected") return
    if (daemonClient && typeof daemonClient.request === "function") {
      void daemonClient.request("POST", "/harness/center/connectivity", {
        centerId, reachable: status === "connected",
        error: status === "disconnected" ? errorMsg : undefined,
      }).catch(() => undefined).finally(() => emitCenterBindingsUpdated())
    } else {
      emitCenterBindingsUpdated()
    }
  }, [daemonClient])
  const clearRevokedScopeState = useCallback((info: { code: string; message: string; purgedCount: number; status?: number; projectId?: string }) => {
    const targetPid = info.projectId?.trim() || activeScopeTuple.projectId
    const targetScopeKey = info.projectId?.trim()
      ? buildProjectScopeKey({ ...activeScopeTuple, projectId: targetPid })
      : activeScopeKey
    setAccessRevokedByScope((prev) => ({
      ...prev,
      [activeScopeKey]: info,
      ...(targetScopeKey !== activeScopeKey ? { [targetScopeKey]: info } : {}),
    }))
    setState((prev) => ({
      ...prev,
      works: createEmptyPage(),
      tasks: createEmptyPage(),
      executions: createEmptyPage(),
      agenda: null,
    }))
    if (daemonClient && typeof daemonClient.request === "function") {
      void daemonClient.request("POST", "/harness/center/bindings/purge-cache", {
        scopeKey: targetScopeKey, centerId: activeProfile.id, tenantId: activeScopeTuple.tenantId,
        projectId: targetPid, httpStatus: info.status ?? 403, errorCode: info.code, reason: info.message,
      }).catch(() => undefined)
    }
  }, [activeProfile.id, activeScopeKey, activeScopeTuple, daemonClient])
  const handleCenterError = useCallback((err: unknown, entityId?: string | null) => {
    const purge = purgeScopeOnAuthFailure(bodyCacheRef.current, activeScopeTuple, err)
    if (purge.purged) {
      clearRevokedScopeState({
        code: purge.errorCode || "MEMBER_NOT_ACTIVE",
        message: err instanceof Error ? err.message : String(err),
        purgedCount: purge.purgedCount,
        status: err instanceof CenterApiError ? err.status : 403,
      })
    }
    const isDisconnected = !(err instanceof CenterApiError) || err.status === 503 || err.errorCode === "CENTER_UNREACHABLE"
    if (isDisconnected) markConnectivity(activeProfile.id, "disconnected", err instanceof Error ? err.message : String(err))
    setState((prev) => {
      const next = recordCenterConflict(prev, err, entityId)
      return isDisconnected ? { ...next, sseStatus: "disconnected" } : next
    })
  }, [activeProfile.id, activeScopeTuple, clearRevokedScopeState, markConnectivity])

  const withFlag = useCallback(async (flag: "discovering" | "signingIn" | "loadingPage", fn: () => Promise<void>) => {
    patchUi({ [flag]: true })
    try { await fn() } catch (err) { if (session.active) handleCenterError(err) } finally { if (session.active) patchUi({ [flag]: false }) }
  }, [handleCenterError, patchUi, session])
  const discoverAuth = useCallback(() => withFlag("discovering", () => client.discoverAuthMethods().then((authDiscovery) => {
    if (!session.active) return
    const hasMethods = Array.isArray(authDiscovery?.methods) && authDiscovery.methods.length > 0
    markConnectivity(activeProfile.id, hasMethods ? "connected" : "disconnected", hasMethods ? undefined : "No auth methods returned")
    setState((p) => ({ ...p, authDiscovery }))
    if (webHostedMode && hasMethods && !discoveryOnly) void client.getBootstrapStatus().then((value) => { if (session.active) setBootstrapStatus(value) }).catch(() => undefined)
  })), [activeProfile.id, client, discoveryOnly, markConnectivity, session, webHostedMode, withFlag])
  const refreshPublicBoard = useCallback(async () => {
    if (discoveryOnly) return
    patchUi({ loadingPublicBoard: true })
    const publicBoard = await client.fetchPublicBoard().catch(() => null)
    if (session.active) patchUi({ publicBoard, loadingPublicBoard: false })
  }, [client, discoveryOnly, patchUi, session])

  const loadInitialPages = useCallback((opts?: { scope?: string, status?: string }) => {
    if (!(client.getAccessToken() || client.hasDaemonSession())) return Promise.resolve()
    const scope = (opts?.scope ?? currentScopeFilter).trim() || boundScope || undefined
    const status = (opts?.status ?? ui.statusFilter).trim() || undefined
    return withFlag("loadingPage", async () => {
      const [works, tasks, execs, agenda, nodes] = await Promise.all([
        client.listWorks({ scope, limit: 100 }), client.listTasks({ scope, status, limit: 100 }),
        client.listExecutions({ scope, limit: 100 }), client.getAgenda({ scope }), client.listNodes().catch(() => []),
      ])
      if (!session.active) return
      markConnectivity(activeProfile.id, "connected")
      setAccessRevokedByScope((prev) => {
        if (!prev[activeScopeKey]) return prev
        const next = { ...prev }
        delete next[activeScopeKey]
        return next
      })
      const teamWorks = works.items.filter((w) => !isPrivateWorkRecord(w))
      const teamTasks = tasks.items.filter((i) => !isPrivateWorkRecord(i))
      const teamExecs = execs.items.filter((e) => !isPrivateWorkRecord(e))
      bodyCacheRef.current.set(activeScopeTuple, "works", teamWorks)
      bodyCacheRef.current.set(activeScopeTuple, "tasks", teamTasks)
      bodyCacheRef.current.set(activeScopeTuple, "executions", teamExecs)
      setState((p) => ({
        ...p,
        agenda,
        nodes,
        works: mergeCursorPage(p.works, { ...works, items: teamWorks }, (w) => w.workId, false),
        tasks: mergeCursorPage(p.tasks, { ...tasks, items: teamTasks }, (i) => i.taskId, false),
        executions: mergeCursorPage(p.executions, { ...execs, items: teamExecs }, (e) => e.executionId, false),
      }))
    })
  }, [activeProfile.id, activeScopeKey, activeScopeTuple, boundScope, client, currentScopeFilter, markConnectivity, session, ui.statusFilter, withFlag])

  const hydratePrincipal = useCallback(async (principal: CenterAuthPrincipal) => {
    if (!session.active || !(client.getAccessToken() || client.hasDaemonSession())) return
    const [depts, projList] = await Promise.all([
      client.listDepartments(principal.tenantId).catch(() => null),
      webHostedMode ? client.listAuthorizedProjects({ tenantId: principal.tenantId }).catch(() => null) : Promise.resolve(null),
    ])
    if (!session.active || !(client.getAccessToken() || client.hasDaemonSession())) return
    if (projList?.projects) setAuthorizedProjects(projList.projects)
    if (webHostedMode) void client.getBootstrapStatus(principal.tenantId).then((value) => { if (session.active) setBootstrapStatus(value) }).catch(() => undefined)
    setState((p) => ({ ...p, principal, activeTenantId: principal.tenantId, departments: depts?.departments ?? [] }))
    await loadInitialPages()
  }, [client, loadInitialPages, session, webHostedMode])

  useEffect(() => {
    if (prevBoundRef.current === boundScope) return
    prevBoundRef.current = boundScope
    setCurrentScopeFilter(boundScope)
    if (state.principal && (client.getAccessToken() || client.hasDaemonSession())) void loadInitialPages({ scope: boundScope })
  }, [boundScope, client, loadInitialPages, setCurrentScopeFilter, state.principal])
  useLayoutEffect(() => {
    session.active = true
    setStateSession(session)
    const reuse = !probeConsumedRef.current
    probeConsumedRef.current = true
    const nextScope = scopeByProfile[activeProfile.id] ?? boundScope
    const nextTask = selectedTaskByProfile[activeProfile.id] ?? null
    setBindDialogOpen(false)
    setAuthorizedProjects([])
    setBootstrapStatus(null)
    patchUi({ scopeFilter: nextScope, selectedTaskId: nextTask, loadingPage: false, signingIn: false,
      loadingPublicBoard: false, publicBoard: reuse && !discoveryOnly ? initialPublicBoard : null })
    setState({ ...createInitialCenterState(activeProfile.tenantId), authDiscovery: reuse ? initialAuthDiscovery : null })
    if (!(reuse && initialAuthDiscovery)) void discoverAuth()
    if (signedIn) void client.me().then(hydratePrincipal).catch((err) => { if (session.active) handleCenterError(err) })
    else if (!discoveryOnly && !(reuse && initialPublicBoard)) {
      if (httpTrust.httpTrusted) patchUi({ showAuthShell: true })
      void refreshPublicBoard()
    }
    return () => { session.active = false }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [session])
  const activeSseProjectId = (currentScopeFilter || boundScope || "").trim() || undefined
  const isCenterDisconnected = activeConnectivity === "disconnected"
  useEffect(() => {
    if (!state.principal || !(client.getAccessToken() || client.hasDaemonSession()) || isCenterDisconnected) return
    const handle = client.subscribeEvents({
      projectId: activeSseProjectId,
      tenantId: state.principal.tenantId,
      afterSeq: state.lastEventSeq,
      onError: handleCenterError,
      onStatusChange: (sseStatus) => setState((p) => ({ ...p, sseStatus })),
      onEvent: (frame) => setState((p) => applyCenterSseEvent(p, frame)),
      onRequireSnapshotResync: async () => {
        onToast(t("w14Resilience.sseSnapshotResync"))
        await loadInitialPages({ scope: activeSseProjectId })
      },
    })
    return () => handle.close()
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [client, state.principal?.principalId, state.principal?.tenantId, isCenterDisconnected, activeSseProjectId])

  const runAction = async <T,>(key: string, entityId: string | null, fn: () => Promise<T>, toastMsg?: (res: T) => string, reload = false): Promise<T | null> => {
    patchUi({ busyAction: key })
    try {
      const res = await fn()
      if (res && toastMsg) onToast(toastMsg(res))
      if (res && reload) await loadInitialPages()
      return res
    } catch (err) {
      handleCenterError(err, entityId)
      return null
    } finally { patchUi({ busyAction: null }) }
  }
  const runVoid = (key: string, entityId: string | null, fn: () => Promise<unknown>, toastMsg?: string, reload = true) =>
    runAction(key, entityId, () => fn().then(() => true), toastMsg ? () => toastMsg : undefined, reload).then(() => undefined)

  const completeSignedInSession = useCallback(async (s: CenterAuthSession, providerId?: string) => {
    if (!session.active || discoveryOnly) return
    const nextProfile: CenterProfile = {
      ...activeProfile, providerId: providerId || activeProfile.providerId, tenantId: s.principal.tenantId,
      httpTrusted: isDiscoveryOnlyHub(activeProfile.baseUrl) ? true : activeProfile.httpTrusted,
      accessToken: s.accessToken, principal: s.principal, lastConnectedAt: Date.now(),
    }
    const saved = webHostedMode ? nextProfile : await persistCenterSession(daemonClient, nextProfile, profileEndpoint(nextProfile), s.expiresAtEpochMs)
    if (!saved.accessToken) client.configure({ accessToken: "" })
    saveProfile(saved)
    onToast(t("center.auth.signedInToast", { tenant: s.principal.tenantId, name: s.principal.displayName || s.principal.principalId }))
    if (saved.accessToken) await hydratePrincipal(s.principal)
    if (!webHostedMode && daemonClient) {
      void ensureLocalEdgeConnected({ daemonClient, profile: saved, centerClient: client }).then((res) => {
        if (res.status === "connected" && res.nodeId) {
          onToast(t("center.fleet.localEdgeAttachedToast", { nodeId: res.nodeId }))
          void client.listNodes().then((nodes) => setState((p) => ({ ...p, nodes }))).catch(() => undefined)
        }
      })
    }
  }, [activeProfile, client, daemonClient, discoveryOnly, hydratePrincipal, onToast, saveProfile, session, t, webHostedMode])
  const handleLogin = (payload: CenterLoginPayload) => withFlag("signingIn", async () => { await completeSignedInSession(await client.login(payload), payload.providerId) })
  const handleExchangeSsoCode = useCallback((code: string) => withFlag("signingIn", async () => { await completeSignedInSession(await client.exchangeSsoCode(code), "auth-hub-oidc") }), [client, completeSignedInSession, withFlag])
  const handleBrowserSso = useCallback((method: AuthCapabilityManifest, tenantId?: string) => withFlag("signingIn", async () => {
    const res = await runBrowserSsoFlow({ client, method, tenantId, webHostedMode, daemonClient })
    if (res.session) await completeSignedInSession(res.session, method.providerId)
    else if (res.awaitingManualCode) onToast(t("center.auth.ssoManualCodeHint"))
  }), [client, completeSignedInSession, daemonClient, onToast, t, webHostedMode, withFlag])

  const ssoUrlConsumedRef = useRef(false)
  useEffect(() => {
    if (ssoUrlConsumedRef.current) return
    ssoUrlConsumedRef.current = true
    const urlSso = consumeSsoCodeFromUrl()
    if (urlSso?.code && !discoveryOnly) {
      patchUi({ showAuthShell: true })
      void handleExchangeSsoCode(urlSso.code)
    }
  }, [discoveryOnly, handleExchangeSsoCode, patchUi])
  const handleLogout = async () => {
    await client.logout().catch(() => undefined)
    if (!session.active) return
    try { await clearCenterSession(daemonClient, activeProfile.id) } catch (err) { onToast(String(err)); return }
    setBindDialogOpen(false)
    setAuthorizedProjects([])
    saveProfile({ ...activeProfile, accessToken: undefined, principal: null })
    setState((p) => ({ ...createInitialCenterState(activeProfile.tenantId), authDiscovery: p.authDiscovery }))
    onToast(t("center.auth.signedOutToast"))
  }
  const handleConnectLocalHub = (hubUrl: string) => {
    const baseUrl = hubUrl.trim().replace(/\/+$/, "")
    patchUi({ showAuthShell: true })
    saveProfile({ id: "local-hub", name: `Local Hub (${baseUrl.replace(/^https?:\/\//i, "")})`, baseUrl, basePath: DEFAULT_CENTER_BASE_PATH, isSameOrigin: false })
  }
  const handleApproveSubmission = (item: CenterAgendaItem) =>
    !item.submissionId || !item.taskId ? Promise.resolve() : runVoid(`approve:${item.submissionId}`, item.taskId, async () => {
      await client.reviewSubmission(item.submissionId!, { verdict: "APPROVED" })
      await client.grantReviewConsent(item.submissionId!, { approved: true })
      await client.completeTask(item.taskId!, { submissionId: item.submissionId! })
    }, t("center.ledger.approvedToast", { id: item.taskId }))

  const canBind = Boolean(state.principal && signedIn)

  const scoped = useMemo(() => ({
    works: state.works.items.filter((w) => !isPrivateWorkRecord(w) && scopeMatches(activeScope, w.scopeKey)),
    tasks: state.tasks.items.filter((i) => !isPrivateWorkRecord(i) && scopeMatches(activeScope, i.scopeKey)),
    execs: state.executions.items.filter((e) => !isPrivateWorkRecord(e) && scopeMatches(activeScope, e.scopeKey)),
    agenda: filterAgendaByScope(state.agenda, activeScope),
  }), [activeScope, state.agenda, state.executions.items, state.tasks.items, state.works.items])
  const blockerTree = useMemo(() => buildWorkBlockerTree(scoped.works, scoped.tasks, scoped.execs, scoped.agenda), [scoped])
  const selectedTask = useMemo(() => (currentSelectedTaskId ? scoped.tasks.find((i) => i.taskId === currentSelectedTaskId) : null) ?? scoped.tasks[0] ?? null, [currentSelectedTaskId, scoped.tasks])
  const selectedTaskExecs = useMemo(() => (selectedTask ? scoped.execs.filter((e) => e.taskId === selectedTask.taskId) : []), [selectedTask, scoped.execs])
  const effectiveSseStatus = isCenterDisconnected ? "disconnected" : state.sseStatus
  const sseDot = effectiveSseStatus === "connected" ? "bg-[var(--radix-green-9)]" : effectiveSseStatus === "reconnecting" || effectiveSseStatus === "connecting" ? "bg-[var(--radix-amber-9)]" : "bg-[var(--radix-gray-8)]"
  const handleRegisterProject = useCallback(async (payload: HubCreateProjectPayload) => {
    await runVoid("create-project", payload.projectId, async () => {
      await client.createProject(payload)
      const list = await client.listAuthorizedProjects().catch(() => null)
      if (list?.projects) setAuthorizedProjects(list.projects)
      setActiveOrgSection(null)
      setCurrentScopeFilter(payload.projectId)
    }, t("center.hubConsole.projectRegisteredToast", { projectId: payload.projectId }), true)
  }, [client, setCurrentScopeFilter, t])

  const isTenantAdmin = Boolean(state.principal?.roles?.includes("TENANT_ADMIN"))
  const effectiveSubTab = adminOnly && !webHostedMode && (ui.subTab === "ledger" || ui.subTab === "peers") ? "members" : ui.subTab
  const showingPublicBoard = Boolean(!state.principal && ui.publicBoard?.enabled && !ui.showAuthShell)
  const activeAccessRevoked = accessRevokedByScope[activeScopeKey] ?? null
  const activeClusterSection: HubClusterSection | null =
    ui.subTab === "fleet" || ui.subTab === "dispatch" || ui.subTab === "peers" ? ui.subTab : null
  const showHubOnboarding = Boolean(
    webHostedMode && !activeOrgSection && ui.subTab === "ledger" && authorizedProjects.length === 0 &&
    scoped.tasks.length === 0 && !ui.loadingPage && !activeAccessRevoked && !isCenterDisconnected,
  )

  return (
    <div className="flex min-h-0 flex-1 flex-col overflow-hidden">
      {!showingPublicBoard && !webHostedMode && (
        <div className="shrink-0 space-y-2 border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] px-3 py-2.5 sm:px-5 sm:py-3">
          {!state.principal && ui.publicBoard?.enabled && <div className="flex justify-end"><Button size="sm" variant="ghost" data-testid="center-back-to-public-board" onClick={() => patchUi({ showAuthShell: false })}><ArrowLeft className="h-3.5 w-3.5" /><span>{t("publicBoard.backToBoard")}</span></Button></div>}
          <CenterAuthShell
            profiles={profState.profiles} activeProfile={activeProfile} discovery={state.authDiscovery} discovering={ui.discovering} signingIn={ui.signingIn} principal={state.principal} departments={state.departments}
            {...httpTrust} connectivityByCenter={connectivityByCenter} webHostedMode={false} bootstrapStatus={bootstrapStatus}
            onOpenBindDialog={canBind ? () => setBindDialogOpen(true) : undefined}
            onSelectProfile={(id) => persistProfiles(profState.profiles, id)} onSaveProfile={saveProfile}
            onRemoveProfile={async (id) => {
              try { await clearCenterSession(daemonClient, id) } catch (err) { onToast(String(err)); return }
              const rem = profState.profiles.filter((p) => p.id !== id)
              if (rem.length > 0) persistProfiles(rem, rem[0].id)
            }}
            onDiscover={discoverAuth} onLogin={handleLogin} onLogout={handleLogout}
            onBrowserSso={handleBrowserSso} onExchangeSsoCode={handleExchangeSsoCode}
          />
          <CenterConflictBanners conflicts={state.conflicts} onRefresh={() => void loadInitialPages()} onDismiss={(id) => setState((p) => dismissCenterConflict(p, id))} />
          {state.principal && (
            <div className="flex flex-wrap items-center justify-between gap-2">
              <div data-testid="center-subtabs" className="max-w-full overflow-x-auto [scrollbar-width:none]">
                <CenterSubTabsBar current={ui.subTab} adminOnly={adminOnly} webHostedMode={webHostedMode} taskCount={scoped.tasks.length} nodeCount={state.nodes.length} onChange={(subTab) => patchUi({ subTab })} />
              </div>
              <div className="flex flex-wrap items-center gap-1.5 text-xs text-[var(--ai4j-text-muted)] sm:gap-2">
                <span data-testid="center-sse-badge" className="inline-flex items-center gap-1.5 rounded-full bg-[var(--ai4j-surface-1)] px-2.5 py-0.5">
                  <span className={`h-1.5 w-1.5 rounded-full ${sseDot}`} /><Radio className="h-3 w-3 text-[var(--ai4j-text-muted)]" />
                  <span className="hidden sm:inline">{t(`center.sse.${effectiveSseStatus}`)}</span><span className="font-mono tabular-nums text-[var(--ai4j-text-dim)]">{t("center.sse.seqLabel", { seq: state.lastEventSeq })}</span>
                </span>
                <Button size="sm" variant="ghost" data-testid="center-refresh-btn" onClick={() => void loadInitialPages()} disabled={ui.loadingPage}><RefreshCw className={`h-3.5 w-3.5 ${ui.loadingPage ? "animate-spin" : ""}`} /><span className="hidden sm:inline">{t("common.refresh")}</span></Button>
              </div>
            </div>
          )}
        </div>
      )}
      {showingPublicBoard && ui.publicBoard ? (
        <PublicHarnessBoardView board={ui.publicBoard} refreshing={ui.loadingPublicBoard} onRefresh={refreshPublicBoard} onOpenSignIn={() => patchUi({ showAuthShell: true })} />
      ) : !state.principal ? (
        <div className={`min-h-0 flex-1 overflow-y-auto ${webHostedMode ? "flex items-center justify-center p-6" : "space-y-4 p-5"}`}>
          {webHostedMode ? (
            <div className="w-full max-w-[400px] space-y-3">
              {ui.publicBoard?.enabled && (
                <div className="flex justify-start">
                  <Button size="sm" variant="ghost" data-testid="center-back-to-public-board" onClick={() => patchUi({ showAuthShell: false })}>
                    <ArrowLeft className="h-3.5 w-3.5" /><span>{t("publicBoard.backToBoard")}</span>
                  </Button>
                </div>
              )}
              <CenterAuthShell
                profiles={profState.profiles} activeProfile={activeProfile} discovery={state.authDiscovery} discovering={ui.discovering} signingIn={ui.signingIn} principal={null}
                connectivityByCenter={connectivityByCenter} webHostedMode bootstrapStatus={bootstrapStatus}
                onSelectProfile={(id) => persistProfiles(profState.profiles, id)} onSaveProfile={saveProfile}
                onDiscover={discoverAuth} onLogin={handleLogin} onLogout={handleLogout}
                onBrowserSso={handleBrowserSso} onExchangeSsoCode={handleExchangeSsoCode}
              />
              <CenterConflictBanners conflicts={state.conflicts} onRefresh={() => void discoverAuth()} onDismiss={(id) => setState((p) => dismissCenterConflict(p, id))} />
            </div>
          ) : (
            <div className="mx-auto w-full max-w-4xl space-y-4">
              <CenterMeshCard transport={daemonClient} onToast={onToast} />
              <div className="rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)]/60 p-3">
                <button type="button" data-testid="center-local-hub-toggle" onClick={() => setLocalHubOpen((v) => !v)} className="flex w-full items-center gap-1.5 text-left text-xs font-medium text-[var(--ai4j-text-muted)] hover:text-[var(--ai4j-text-primary)] cursor-pointer">
                  {localHubOpen ? <ChevronDown className="h-3.5 w-3.5" /> : <ChevronRight className="h-3.5 w-3.5" />}
                  <span>{t("center.settingsSync.localHubToggle")}</span>
                </button>
                {localHubOpen && <div className="mt-3"><LocalHubCard transport={daemonClient} onConnectLocalHub={handleConnectLocalHub} onToast={onToast} /></div>}
              </div>
            </div>
          )}
        </div>
      ) : (
        <div className="flex min-h-0 flex-1 overflow-hidden">
          {webHostedMode && (
            <HubProjectSidebar
              projects={authorizedProjects} activeScope={currentScopeFilter} isTenantAdmin={isTenantAdmin}
              bootstrapStatus={bootstrapStatus} activeOrgSection={activeOrgSection} activeClusterSection={activeClusterSection}
              nodeCount={state.nodes.length} creatingProject={ui.busyAction === "create-project"}
              createDialogOpen={createProjectOpen} onCreateDialogOpenChange={setCreateProjectOpen}
              onSelectProject={(pid) => {
                setActiveOrgSection(null)
                if (activeClusterSection) patchUi({ subTab: "ledger" })
                setCurrentScopeFilter(pid)
                void loadInitialPages({ scope: pid })
              }}
              onSelectClusterSection={(sec) => { setActiveOrgSection(null); patchUi({ subTab: sec }) }}
              onSelectOrgSection={(sec) => setActiveOrgSection(sec)}
              onCreateProject={handleRegisterProject}
            />
          )}
          <div className="flex min-h-0 min-w-0 flex-1 flex-col overflow-hidden">
            {webHostedMode && (
              <>
                <HubConsoleHeaderBar
                  activeProfile={activeProfile} principal={state.principal} activeOrgSection={activeOrgSection}
                  subTab={ui.subTab} activeScope={currentScopeFilter} showOnboarding={showHubOnboarding}
                  taskCount={scoped.tasks.length} sseStatus={effectiveSseStatus} lastEventSeq={state.lastEventSeq}
                  connectivity={activeConnectivity} loadingPage={ui.loadingPage}
                  onSelectSubTab={(subTab) => { setActiveOrgSection(null); patchUi({ subTab }) }}
                  onRefresh={() => {
                    if (activeOrgSection) setOrgRefreshTick((n) => n + 1)
                    else void loadInitialPages()
                  }}
                  onLogout={() => void handleLogout()} onToast={onToast}
                />
                {state.conflicts.length > 0 && (
                  <div className="shrink-0 border-b border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)] px-4 py-2">
                    <CenterConflictBanners conflicts={state.conflicts} onRefresh={() => void loadInitialPages()} onDismiss={(id) => setState((p) => dismissCenterConflict(p, id))} />
                  </div>
                )}
              </>
            )}
          {webHostedMode && activeOrgSection ? (
            <HubOrgAdminPanel
              client={client} section={activeOrgSection} currentPrincipalId={state.principal.principalId}
              bootstrapStatus={bootstrapStatus} hideHeader refreshTick={orgRefreshTick}
              onBootstrapStatusChange={setBootstrapStatus}
              onRefreshAuth={discoverAuth} onRootDeletedSelf={handleLogout} onToast={onToast}
            />
          ) : showHubOnboarding ? (
            <HubOnboardingEmptyState
              hubOrigin={activeProfile.baseUrl?.trim() || (typeof window !== "undefined" ? window.location.origin : "")}
              isTenantAdmin={isTenantAdmin} bootstrapStatus={bootstrapStatus} projectCount={authorizedProjects.length}
              onOpenAccounts={() => setActiveOrgSection("accounts")} onOpenCreateProject={() => setCreateProjectOpen(true)} onToast={onToast}
            />
          ) : effectiveSubTab === "members" ? (
        <ProjectMemberPanel
          key={activeProfile.id} client={client} projectId={currentScopeFilter} activeScope={activeScopeTuple}
          bodyCache={bodyCacheRef.current} onProjectIdChange={setCurrentScopeFilter}
          onAccessRevoked={clearRevokedScopeState} onToast={onToast}
        />
      ) : effectiveSubTab === "fleet" ? (
        <CenterFleetTab
          nodes={state.nodes} busyAction={ui.busyAction} meshTransport={webHostedMode ? undefined : daemonClient} activeCenter={webHostedMode ? undefined : { id: activeProfile.id, baseUrl: activeProfile.baseUrl, basePath: activeProfile.basePath, tenantId: state.principal.tenantId || activeProfile.tenantId }} hideLocalMesh={webHostedMode} hideInnerRefresh={webHostedMode} onOpenNodeWorkbench={onOpenNodeWorkbench} onToast={onToast}
          onRefreshNodes={() => runVoid("refresh-nodes", null, () => client.listNodes().then((nodes) => setState((p) => ({ ...p, nodes }))), undefined, false)}
          onIssueInvite={(opts) => runAction("issue-invite", opts.preboundNodeId ?? null, () => client.issueNodeInvite(opts), (r) => t("center.fleet.inviteIssuedToast", { nodeId: r.nodeId }), true)}
          onEnrollNode={(payload) => runAction("enroll-node", payload.nodeId ?? null, () => client.enrollNode(payload), (node) => t("centerW08.fleet.enrolledToast", { nodeId: node.nodeId, status: node.status }), true)}
          onApproveNode={(nodeId) => runAction(`approve:${nodeId}`, nodeId, () => client.approveNode(nodeId), () => t("center.fleet.approvedToast", { nodeId }), true)}
          onDrainNode={(nodeId, reason) => runVoid(`drain:${nodeId}`, nodeId, () => client.drainNode(nodeId, reason), t("center.fleet.drainedToast", { nodeId }))}
          onRevokeNode={(nodeId, reason) => runVoid(`revoke:${nodeId}`, nodeId, () => client.revokeNode(nodeId, reason), t("center.fleet.revokedToast", { nodeId }))}
        />
      ) : effectiveSubTab === "dispatch" ? (
        <CenterDispatchTab key={`${activeScopeKey}:${state.principal?.principalId ?? ""}`} initialTaskId={activeProfile.id === boundCenterId && activeScope === boundScope ? initialDispatchTaskId : undefined} m2Client={m2Client} tasks={scoped.tasks} executions={scoped.execs} recentEvents={state.recentEvents} hideInnerRefresh={webHostedMode} onRefreshCenter={loadInitialPages} onError={handleCenterError} onToast={onToast} />
      ) : effectiveSubTab === "peers" ? (
        <CenterPeerInboxTab m2Client={m2Client} defaultActorId={state.principal.principalId} recentEvents={state.recentEvents} onError={handleCenterError} onToast={onToast} />
      ) : (
        <CenterLedgerPane
          key={activeProfile.id} delivery={{ client, scope: activeScope, scopeKey: activeScopeKey, refresh: loadInitialPages }}
          blockerTree={blockerTree} loadedTaskCount={scoped.tasks.length} loadedPages={state.tasks.loadedPages} hasMoreTasks={state.tasks.hasMore} loadingPage={ui.loadingPage}
          projectKey={boundScope || undefined} scopeFilter={currentScopeFilter} statusFilter={ui.statusFilter} hideScopeInput={webHostedMode}
          activeScopeTuple={activeScopeTuple} centerConnectivity={activeConnectivity} accessRevoked={activeAccessRevoked}
          onRetryConnect={() => void loadInitialPages()}
          selectedTask={selectedTask} selectedTaskExecs={selectedTaskExecs} agenda={scoped.agenda} busyAction={ui.busyAction}
          onScopeChange={setCurrentScopeFilter} onApplyFilters={() => void loadInitialPages()} onSelectTask={setCurrentSelectedTaskId}
          onStatusChange={(statusFilter) => { patchUi({ statusFilter }); void loadInitialPages({ status: statusFilter }) }}
          onLoadMoreTasks={() => !ui.loadingPage && state.tasks.hasMore && state.tasks.nextCursor && void withFlag("loadingPage", () => client.listTasks({ scope: activeScope || undefined, status: ui.statusFilter.trim() || undefined, cursor: state.tasks.nextCursor, limit: 100 }).then((next) => setState((p) => ({ ...p, tasks: mergeCursorPage(p.tasks, next, (i) => i.taskId, true) }))))}
          onSendSteer={async (instructions) => {
            const execId = selectedTaskExecs[0]?.executionId || selectedTask?.lastExecutionId
            if (!execId) return
            const res = await runAction(`steer:${execId}`, execId, () => client.steerExecution(execId, { expectedTaskId: selectedTask?.taskId, expectedVersion: selectedTaskExecs[0]?.version, instructions }), () => t("center.ledger.steerSentToast", { id: execId }), false)
            const receipt = parseSteerResponseReceipt(res, execId)
            if (receipt) setState((p) => ({ ...p, controlReceipts: upsertControlReceipts(p.controlReceipts ?? [], receipt) }))
          }}
          controlReceipts={state.controlReceipts ?? []}
          onApproveSubmission={handleApproveSubmission}
          onRequestChanges={(item) => item.submissionId ? runVoid(`rework:${item.submissionId}`, item.submissionId, () => client.reviewSubmission(item.submissionId!, { verdict: "CHANGES_REQUESTED", findingsSummary: "Changes requested from Center Control Plane" }), t("center.ledger.returnedToast", { id: item.submissionId })) : Promise.resolve()}
          onAnswerEscalation={(item, answer, selectedOption) => runVoid(`esc:${item.escalationId || item.itemId}`, item.escalationId || item.itemId, () => client.answerEscalation(item.escalationId || item.itemId, { answer, selectedOption }), t("center.ledger.escalationAnsweredToast", { id: item.escalationId || item.itemId }))}
          onAddDependsOn={(fromId, toId) => runVoid(`dep:${fromId}:${toId}`, fromId, () => client.createRelation({ type: "DEPENDS_ON", fromId, toId, scopeKey: currentScopeFilter || undefined }), t("overlap.dependsOnAddedToast", { from: fromId, to: toId }))}
        />
      )}
          </div>
        </div>
      )}
      <ProjectBindingDialog
        open={bindDialogOpen && canBind} onOpenChange={setBindDialogOpen} centerId={activeProfile.id} centerName={activeProfile.name}
        centerUrl={activeProfile.baseUrl} tenantId={state.activeTenantId || activeProfile.tenantId || "default"}
        defaultProjectId={activeScope} defaultWorkspacePath={workspacePath || ""}
        onListAuthorizedProjects={() => client.listAuthorizedProjects().then((res) => res.projects)}
        onFetchBindingSpec={(pid) => client.getProjectBindingSpec(pid)}
        daemonClient={daemonClient} onBindProject={onBindProject}
        onBound={(entry, res) => {
          emitCenterBindingsUpdated()
          onProjectBound?.(entry, res)
        }}
        onToast={onToast}
      />
    </div>
  )
}

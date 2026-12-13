/**
 * Runtime controller connecting OpenTUI slash commands (`/center`, `/blockers`, `/readset`,
 * `/decisions`, `/facts`) and Dual-Pane sign-in actions to `TuiCenterClient` and
 * `~/.ai4j/center-profiles.json`.
 */

import {
  type DeviceCodeStartResult,
  type TuiAuthCapabilityManifest,
  type TuiAuthSession,
  TuiCenterApiError,
  type TuiCenterClient,
  type TuiCenterExecution,
  type TuiCenterTask,
  type TuiCenterWork,
  type TuiSseStatus,
  type TuiSupervisoryAgenda,
} from "./centerClient.js"
import {
  type CenterContextSnapshot,
  type CenterSlashCommand,
  formatBlockersLookup,
  formatCenterProfileStatus,
  formatDecisionsLookup,
  formatFactsLookup,
  formatReadSetLookup,
} from "./centerCommands.js"
import { TuiCenterM2Client } from "./centerDispatchClient.js"
import { executeCenterM2SlashCommand, isCenterM2SlashCommand } from "./centerDispatchCommands.js"
export {
  type CenterM2LiveState,
  type CenterM2SsePatchResult,
  applyCenterM2SseEvent,
  syncCenterM2SseIncrementally,
} from "./centerDispatchSse.js"
import {
  type TuiCenterProfile,
  sanitizeTuiCenterProfile,
  upsertCenterProfileInFile,
} from "./centerProfileStore.js"
import {
  createDaemonMeshTransport,
  executeMeshSlashCommand,
  type MeshTransport,
  type TuiMeshStatus,
} from "../commands/meshCommand.js"
import type { HarnessOverviewPayload } from "./types.js"

export interface CenterLiveSnapshot {
  works: TuiCenterWork[]
  tasks: TuiCenterTask[]
  executions: TuiCenterExecution[]
  agenda: TuiSupervisoryAgenda | null
  sseStatus: TuiSseStatus
  lastSeq: number
}

export interface CenterSlashRuntimeDeps {
  client: TuiCenterClient | null
  m2Client?: TuiCenterM2Client | null
  profile: TuiCenterProfile | null
  overview: HarnessOverviewPayload | null
  liveState: CenterLiveSnapshot
  pendingDeviceAuth: DeviceCodeStartResult | null
  onOpenDualPane: () => void
  onSessionUpdated: (nextProfile: TuiCenterProfile) => void
  onPendingDeviceAuth: (pending: DeviceCodeStartResult | null) => void
  persistProfile?: (profile: TuiCenterProfile) => void
  daemonUrl?: string
  daemonToken?: string
  meshTransport?: MeshTransport | null
  onMeshStatusUpdated?: (status: TuiMeshStatus) => void
}

export interface CenterSlashExecutionResult {
  openedDualPane?: boolean
  text?: string
  level?: "info" | "success" | "error"
}

export function buildUpdatedSessionProfile(
  current: TuiCenterProfile,
  session: TuiAuthSession,
  providerId?: string,
): TuiCenterProfile {
  return sanitizeTuiCenterProfile({
    ...current,
    providerId: providerId || current.providerId,
    accessToken: session.accessToken,
    tenantId: session.principal?.tenantId || current.tenantId,
    principalId: session.principal?.principalId,
    displayName: session.principal?.displayName || session.principal?.principalId,
    roles: session.principal?.roles,
    updatedAtEpochMs: Date.now(),
  })
}

export function formatAuthMethodsSummary(
  methods: TuiAuthCapabilityManifest[],
  multiTenant: boolean,
): string {
  if (methods.length === 0) {
    return "Center Auth Methods (0): server advertised no authentication providers."
  }
  const lines = [
    `Center Auth Methods (${methods.length} · ${multiTenant ? "multi-tenant" : "single-tenant"}):`,
  ]
  for (const m of methods) {
    const fields = m.loginFields?.length ? ` fields=[${m.loginFields.join(",")}]` : ""
    const url = m.interactiveLoginUrl ? ` url=${m.interactiveLoginUrl}` : ""
    lines.push(`  • ${m.providerId} [${m.authMode}] ${m.displayName}${fields}${url}`)
  }
  lines.push("Use `/center login [providerId] [username] [password]`, `/center device [providerId]`, or `/center token <bearer>`.")
  return lines.join("\n")
}

function defaultPersist(profile: TuiCenterProfile) {
  try {
    upsertCenterProfileInFile(profile, { setActive: true })
  } catch {
    // Non-fatal in read-only or test environments.
  }
}

function selectAuthManifest(
  methods: TuiAuthCapabilityManifest[],
  requestedProviderId?: string,
): TuiAuthCapabilityManifest | null {
  if (methods.length === 0) return null
  if (requestedProviderId) {
    const exact = methods.find((m) => m.providerId.toLowerCase() === requestedProviderId.toLowerCase())
    if (exact) return exact
  }
  return (
    methods.find((m) => m.authMode === "LOCAL_SINGLE_OWNER") ||
    methods.find((m) => m.authMode === "PASSWORD_TOKEN") ||
    methods.find((m) => m.authMode === "OIDC_SSO") ||
    methods[0]
  )
}

function applyAndPersistSession(
  deps: Pick<CenterSlashRuntimeDeps, "client" | "profile" | "onSessionUpdated" | "persistProfile">,
  session: TuiAuthSession,
  providerId?: string,
): TuiCenterProfile | null {
  if (deps.client && session.accessToken) {
    deps.client.setSession(session.accessToken, session.principal?.tenantId)
  }
  if (!deps.profile) return null
  const updated = buildUpdatedSessionProfile(deps.profile, session, providerId)
  deps.onSessionUpdated(updated)
  ;(deps.persistProfile ?? defaultPersist)(updated)
  return updated
}

async function fetchCenterContextSnapshot(deps: CenterSlashRuntimeDeps): Promise<CenterContextSnapshot> {
  const base: CenterContextSnapshot = {
    overview: deps.overview,
    works: deps.liveState.works,
    tasks: deps.liveState.tasks,
    executions: deps.liveState.executions,
    agenda: deps.liveState.agenda,
    activeProfile: deps.profile,
    sseStatus: deps.liveState.sseStatus,
    lastSeq: deps.liveState.lastSeq,
  }
  if (!deps.client) return base

  try {
    const [worksPage, tasksPage, execPage, agenda] = await Promise.all([
      deps.client.listWorks({ limit: 50 }).catch(() => null),
      deps.client.listTasks({ limit: 50 }),
      deps.client.listExecutions({ limit: 50 }).catch(() => null),
      deps.client.getAgenda().catch(() => null),
    ])
    return {
      ...base,
      works: worksPage?.items ?? base.works,
      tasks: tasksPage.items ?? base.tasks,
      executions: execPage?.items ?? base.executions,
      agenda: agenda ?? base.agenda,
    }
  } catch (err) {
    if (err instanceof TuiCenterApiError && err.status === 401) {
      throw err
    }
    return base
  }
}

export async function executeCenterSlashCommand(
  cmd: CenterSlashCommand,
  deps: CenterSlashRuntimeDeps,
): Promise<CenterSlashExecutionResult> {
  if (isCenterM2SlashCommand(cmd)) {
    const m2 =
      deps.m2Client !== undefined
        ? deps.m2Client
        : deps.client
          ? TuiCenterM2Client.fromCenterClient(deps.client)
          : null
    const res = await executeCenterM2SlashCommand(cmd, m2)
    return { text: res.text, level: res.level }
  }
  if (cmd.kind === "mesh") {
    const transport =
      deps.meshTransport !== undefined
        ? deps.meshTransport
        : deps.daemonUrl
          ? createDaemonMeshTransport(() => ({ baseUrl: deps.daemonUrl!, token: deps.daemonToken }))
          : null
    const res = await executeMeshSlashCommand(cmd, {
      transport,
      onStatusUpdated: deps.onMeshStatusUpdated,
    })
    return { text: res.text, level: res.level }
  }
  if (cmd.kind === "center") {
    const sub = cmd.subcommand || "open"
    if (sub === "open") {
      deps.onOpenDualPane()
      return { openedDualPane: true }
    }
    if (sub === "status") {
      return {
        text: formatCenterProfileStatus(deps.profile, deps.liveState.sseStatus, deps.liveState.lastSeq),
        level: "info",
      }
    }
    if (!deps.client || !deps.profile) {
      return {
        text: "No Harness Center attached. Start with `ai4j --attach https://center.host --profile prod --tenant <id>`.",
        level: "error",
      }
    }
    try {
      if (sub === "methods" || sub === "auth") {
        const disc = await deps.client.discoverAuthMethods()
        return { text: formatAuthMethodsSummary(disc.methods, Boolean(disc.multiTenant)), level: "info" }
      }
      if (sub === "token") {
        const bearer = cmd.args[0]?.trim()
        if (!bearer) {
          return { text: "Usage: `/center token <bearerToken>`", level: "error" }
        }
        deps.client.setSession(bearer, deps.profile.tenantId)
        const principal = await deps.client.me()
        const updated = applyAndPersistSession(deps, { principal, accessToken: bearer, tokenType: "Bearer" })
        return {
          text: `Authenticated as ${updated?.displayName || principal.principalId} (tenant: ${principal.tenantId}).`,
          level: "success",
        }
      }
      if (sub === "device") {
        const disc = await deps.client.discoverAuthMethods()
        const target =
          selectAuthManifest(
            disc.methods.filter((m) => m.authMode === "OIDC_SSO"),
            cmd.args[0],
          ) || selectAuthManifest(disc.methods, cmd.args[0])
        if (!target) {
          return { text: "Center advertised no auth provider for device/OIDC login.", level: "error" }
        }
        const started = await deps.client.startDeviceOrOidcLogin(target)
        deps.onPendingDeviceAuth(started)
        if (started.mode === "device_code") {
          return {
            text: `Device Code started (${target.providerId}): open ${started.verificationUriComplete || started.verificationUri} and enter code ${started.userCode || "-"}, then run \`/center device-complete\`.`,
            level: "info",
          }
        }
        return {
          text: `OIDC Sign-In (${target.providerId}): open ${started.verificationUri}, complete login, then run \`/center token <bearerToken>\`.`,
          level: "info",
        }
      }
      if (sub === "device-complete") {
        if (!deps.pendingDeviceAuth) {
          return { text: "No pending device login. Run `/center device [providerId]` first.", level: "error" }
        }
        const session = await deps.client.completeDeviceCodeExchange(deps.pendingDeviceAuth, {
          tenantId: deps.profile.tenantId,
        })
        deps.onPendingDeviceAuth(null)
        const updated = applyAndPersistSession(deps, session, deps.pendingDeviceAuth.providerId)
        return {
          text: `Device login succeeded: ${updated?.displayName || session.principal.principalId} (tenant: ${session.principal.tenantId}).`,
          level: "success",
        }
      }
      if (sub === "login") {
        const disc = await deps.client.discoverAuthMethods()
        const providerArg = cmd.args[0]
        const target = selectAuthManifest(disc.methods, providerArg)
        if (!target) {
          return { text: "Center advertised no authentication providers.", level: "error" }
        }
        if (target.authMode === "LOCAL_SINGLE_OWNER") {
          const session = await deps.client.login({
            providerId: target.providerId,
            type: "LOCAL",
            tenantId: deps.profile.tenantId,
          })
          const updated = applyAndPersistSession(deps, session, target.providerId)
          return {
            text: `Signed in (${target.providerId}): ${updated?.displayName || session.principal.principalId} (tenant: ${session.principal.tenantId}).`,
            level: "success",
          }
        }
        if (target.authMode === "OIDC_SSO") {
          const maybeToken =
            providerArg && target.providerId.toLowerCase() === providerArg.toLowerCase()
              ? cmd.args[1]
              : undefined
          if (maybeToken) {
            const session = await deps.client.login({
              providerId: target.providerId,
              type: "OIDC_JWT",
              tenantId: deps.profile.tenantId,
              token: maybeToken,
            })
            const updated = applyAndPersistSession(deps, session, target.providerId)
            return {
              text: `OIDC login succeeded: ${updated?.displayName || session.principal.principalId}.`,
              level: "success",
            }
          }
          const started = await deps.client.startDeviceOrOidcLogin(target)
          deps.onPendingDeviceAuth(started)
          return {
            text:
              started.mode === "device_code"
                ? `OIDC Device Code (${target.providerId}): open ${started.verificationUriComplete || started.verificationUri} code=${started.userCode || "-"}, then run \`/center device-complete\`.`
                : `OIDC Interactive Login (${target.providerId}): open ${started.verificationUri}, then run \`/center token <bearerToken>\`.`,
            level: "info",
          }
        }
        if (target.authMode === "NODE_TOKEN") {
          const matchedProv =
            providerArg && target.providerId.toLowerCase() === providerArg.toLowerCase()
          const nodeToken = matchedProv ? cmd.args[1] : cmd.args[0]
          if (!nodeToken) {
            return { text: `Usage: \`/center login ${target.providerId} <nodeToken>\``, level: "error" }
          }
          const session = await deps.client.login({
            providerId: target.providerId,
            type: "NODE_TOKEN",
            tenantId: deps.profile.tenantId,
            token: nodeToken,
          })
          applyAndPersistSession(deps, session, target.providerId)
          return { text: `Node token authenticated (${session.principal.principalId}).`, level: "success" }
        }
        // PASSWORD_TOKEN
        const matchedProv =
          providerArg && target.providerId.toLowerCase() === providerArg.toLowerCase()
        const username = matchedProv ? cmd.args[1] : cmd.args[0]
        const password = matchedProv ? cmd.args[2] : cmd.args[1]
        if (!username || !password) {
          return {
            text: `Provider ${target.providerId} (${target.authMode}) requires credentials. Usage: \`/center login ${target.providerId} <username> <password>\` or \`/center token <bearer>\`.`,
            level: "info",
          }
        }
        const session = await deps.client.login({
          providerId: target.providerId,
          type: "PASSWORD",
          tenantId: deps.profile.tenantId,
          username,
          password,
        })
        const updated = applyAndPersistSession(deps, session, target.providerId)
        return {
          text: `Signed in as ${updated?.displayName || session.principal.principalId} (tenant: ${session.principal.tenantId}).`,
          level: "success",
        }
      }
      if (sub === "logout") {
        await deps.client.logout()
        const cleared = sanitizeTuiCenterProfile({
          ...deps.profile,
          accessToken: undefined,
          updatedAtEpochMs: Date.now(),
        })
        deps.onSessionUpdated(cleared)
        ;(deps.persistProfile ?? defaultPersist)(cleared)
        return { text: "Signed out from Harness Center and cleared saved session token.", level: "success" }
      }
      return {
        text: formatCenterProfileStatus(deps.profile, deps.liveState.sseStatus, deps.liveState.lastSeq),
        level: "info",
      }
    } catch (err) {
      const msg =
        err instanceof TuiCenterApiError
          ? `[${err.errorCode} HTTP ${err.status}] ${err.message}`
          : err instanceof Error
            ? err.message
            : String(err)
      return { text: `Center auth error: ${msg}`, level: "error" }
    }
  }

  try {
    const snap = await fetchCenterContextSnapshot(deps)
    const text =
      cmd.kind === "decisions"
        ? formatDecisionsLookup(snap, cmd.filter)
        : cmd.kind === "readset"
          ? formatReadSetLookup(snap, cmd.executionId)
          : cmd.kind === "facts"
            ? formatFactsLookup(snap, cmd.query)
            : formatBlockersLookup(snap, cmd.targetId)
    return { text, level: "info" }
  } catch (err) {
    if (err instanceof TuiCenterApiError && err.status === 401) {
      return {
        text: `Center requires authentication (${err.errorCode}). Run \`/center methods\` or \`/center login\` first.`,
        level: "error",
      }
    }
    return {
      text: err instanceof Error ? err.message : String(err),
      level: "error",
    }
  }
}

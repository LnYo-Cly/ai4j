import { useCallback, useEffect, useMemo, useState } from "react"
import {
  A2A_DIRECTORY_ERROR_CODES,
  A2aDirectoryApiError,
  type A2aCancelOutcome,
  type A2aExpertGrantRecord,
  type A2aExpertInvocationRecord,
  type A2aExpertServiceRecord,
  type A2aRevokeGrantResponse,
  type CreateA2aGrantRequest,
  type FrozenSanitizedPayload,
  type PublishA2aServiceRequest,
  createDefaultA2aDirectoryClient,
} from "@/api/a2aDirectoryClient"
import type { ExpertBannerKind } from "@/components/a2a/ExpertInvocationStatusBanner"

export interface LiveInvocationBannerState {
  kind: ExpertBannerKind
  serviceName: string
  invocation?: A2aExpertInvocationRecord | null
  cancelOutcome?: A2aCancelOutcome | null
}

function classifyErrorBanner(err: unknown): ExpertBannerKind {
  if (err instanceof A2aDirectoryApiError) {
    if (err.errorCode === A2A_DIRECTORY_ERROR_CODES.EXPERT_OFFLINE || err.status === 503) return "offline"
    if (err.errorCode === A2A_DIRECTORY_ERROR_CODES.GRANT_REVOKED || err.errorCode === A2A_DIRECTORY_ERROR_CODES.GRANT_EXPIRED) return "revoked"
    if (err.errorCode === A2A_DIRECTORY_ERROR_CODES.QUOTA_EXHAUSTED || err.errorCode === A2A_DIRECTORY_ERROR_CODES.CONCURRENCY_LIMIT_EXCEEDED || err.status === 429) {
      return "quota_exhausted"
    }
  }
  return "timeout"
}

export function useLiveA2aExpertDirectory(active: boolean, disabled = false) {
  const api = useMemo(() => createDefaultA2aDirectoryClient(), [])
  const [services, setServices] = useState<A2aExpertServiceRecord[]>([])
  const [grantsByService, setGrantsByService] = useState<Record<string, A2aExpertGrantRecord[]>>({})
  const [busyAction, setBusyAction] = useState<string | null>(null)
  const [banner, setBanner] = useState<LiveInvocationBannerState | null>(null)

  const refresh = useCallback(async () => {
    try {
      const list = await api.listServices()
      const nextServices = Array.isArray(list.services) ? list.services : []
      setServices(nextServices)
      const pairs = await Promise.all(
        nextServices.map(async (svc) => {
          try {
            const resp = await api.listGrants(svc.serviceId)
            return [svc.serviceId, Array.isArray(resp.grants) ? resp.grants : []] as const
          } catch {
            return [svc.serviceId, [] as A2aExpertGrantRecord[]] as const
          }
        }),
      )
      setGrantsByService(Object.fromEntries(pairs))
    } catch {
      // Keep current local state cleanly if Hub directory endpoint is unavailable.
    }
  }, [api])

  useEffect(() => {
    if (!active || disabled) return
    void refresh()
  }, [active, disabled, refresh])

  const publishService = useCallback(async (req: PublishA2aServiceRequest) => {
    setBusyAction("publish")
    try {
      const resp = await api.publishService(req)
      if (resp?.service) {
        setServices((prev) => [resp.service, ...prev.filter((s) => s.serviceId !== resp.service.serviceId)])
      }
      await refresh()
    } finally {
      setBusyAction(null)
    }
  }, [api, refresh])

  const pauseService = useCallback(async (serviceId: string) => {
    setBusyAction(`pause-${serviceId}`)
    try {
      const resp = await api.pauseService(serviceId)
      if (resp?.service) {
        setServices((prev) => prev.map((s) => (s.serviceId === serviceId ? resp.service : s)))
      }
    } finally {
      setBusyAction(null)
    }
  }, [api])

  const offlineService = useCallback(async (serviceId: string) => {
    setBusyAction(`offline-${serviceId}`)
    try {
      const resp = await api.offlineService(serviceId)
      if (resp?.service) {
        setServices((prev) => prev.map((s) => (s.serviceId === serviceId ? resp.service : s)))
      }
    } finally {
      setBusyAction(null)
    }
  }, [api])

  const resumeService = useCallback(async (serviceId: string) => {
    setBusyAction(`resume-${serviceId}`)
    try {
      const resp = await api.heartbeatService(serviceId, { resume: true, online: true })
      if (resp?.service) {
        setServices((prev) => prev.map((s) => (s.serviceId === serviceId ? resp.service : s)))
      }
    } finally {
      setBusyAction(null)
    }
  }, [api])

  const createGrant = useCallback(async (serviceId: string, req: CreateA2aGrantRequest) => {
    setBusyAction(`grant-${serviceId}`)
    try {
      const resp = await api.createGrant(serviceId, req)
      if (resp?.grant) {
        setGrantsByService((prev) => ({ ...prev, [serviceId]: [...(prev[serviceId] ?? []), resp.grant] }))
      }
    } finally {
      setBusyAction(null)
    }
  }, [api])

  const revokeGrant = useCallback(async (serviceId: string, grantId: string, reason?: string): Promise<A2aRevokeGrantResponse> => {
    setBusyAction(`revoke-${grantId}`)
    try {
      const resp = await api.revokeGrant(serviceId, grantId, reason)
      if (resp?.grant) {
        setGrantsByService((prev) => ({
          ...prev,
          [serviceId]: (prev[serviceId] ?? []).map((g) => (g.grantId === grantId ? resp.grant : g)),
        }))
      }
      return resp
    } finally {
      setBusyAction(null)
    }
  }, [api])

  const invokeFrozenService = useCallback(async (
    service: A2aExpertServiceRecord,
    grant: A2aExpertGrantRecord | null,
    frozen: FrozenSanitizedPayload,
  ) => {
    setBusyAction(`invoke-${service.serviceId}`)
    const idemKey = `idem_${service.serviceId}_${Date.now().toString(36)}`
    try {
      const resp = await api.createInvocation(
        {
          serviceId: service.serviceId,
          grantId: grant?.grantId,
          projectId: grant?.projectId,
          taskId: `task_${service.serviceId}`,
          executionId: `exe_${Date.now().toString(36)}`,
          frozenPayload: frozen.frozenPayload,
          payloadDigest: frozen.payloadDigest,
          requestedTools: service.allowedTools,
          scheduleOnProviderRuntimeInstance: false,
        },
        idemKey,
      )
      const inv = resp.invocation
      setBanner({
        kind: inv.status === "COMPLETED" ? "completed" : "in_flight",
        serviceName: service.name,
        invocation: inv,
        cancelOutcome: resp.cancelOutcome ?? null,
      })
      await refresh()
    } catch (err) {
      setBanner({
        kind: classifyErrorBanner(err),
        serviceName: service.name,
        invocation: null,
        cancelOutcome: null,
      })
    } finally {
      setBusyAction(null)
    }
  }, [api, refresh])

  const queryRemoteStatus = useCallback(async (invocationId: string) => {
    setBusyAction(`query-${invocationId}`)
    try {
      const resp = await api.getInvocation(invocationId)
      const inv = resp.invocation
      setBanner((prev) => ({
        kind: inv.status === "COMPLETED" ? "completed" : "in_flight",
        serviceName: prev?.serviceName ?? inv.serviceId,
        invocation: inv,
        cancelOutcome: resp.cancelOutcome ?? prev?.cancelOutcome ?? null,
      }))
    } finally {
      setBusyAction(null)
    }
  }, [api])

  const cancelInvocation = useCallback(async (invocationId: string) => {
    setBusyAction(`cancel-${invocationId}`)
    try {
      const resp = await api.cancelInvocation(invocationId, "Cancelled by caller")
      setBanner((prev) => ({
        kind: resp.invocation.status === "COMPLETED" ? "completed" : "in_flight",
        serviceName: prev?.serviceName ?? resp.invocation.serviceId,
        invocation: resp.invocation,
        cancelOutcome: resp.cancelOutcome ?? null,
      }))
    } finally {
      setBusyAction(null)
    }
  }, [api])

  return {
    services,
    grantsByService,
    busyAction,
    banner,
    setBanner,
    publishService,
    pauseService,
    offlineService,
    resumeService,
    createGrant,
    revokeGrant,
    invokeFrozenService,
    queryRemoteStatus,
    cancelInvocation,
  }
}

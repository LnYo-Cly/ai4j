import { invokeTauri, isTauriRuntime } from "@/lib/tauriBridge"
import type { ResolvedCenterEndpoint } from "./centerClient"
import type { CenterProfile } from "./centerTypes"

// A grant belongs to one saved destination in this WebView. Never serialize it or its session.
type Target = { profileId: string; hubUrl: string; basePath: string }
type Grant = { target: Target; generation: number; session?: Pick<CenterProfile, "accessToken" | "principal" | "tenantId"> }
const grants = new Map<string, Grant>()
const pending = new Map<string, Target>()
function matches(target: Target, endpoint: ResolvedCenterEndpoint) {
  return target.profileId === endpoint.profileId && target.hubUrl === endpoint.origin && target.basePath === endpoint.basePath
}
const listeners = new Set<() => void>()
let revision = 0
export const trustRevision = () => revision
export function subscribeHttpTrust(listener: () => void) {
  listeners.add(listener)
  return () => { listeners.delete(listener) }
}
function changed() {
  revision++
  for (const fn of listeners) fn()
}
export function httpGrant(endpoint: ResolvedCenterEndpoint) {
  const grant = endpoint.profileId && grants.get(endpoint.profileId)
  return grant && matches(grant.target, endpoint) ? grant : undefined
}
export function retainHttpTrust(endpoints: ResolvedCenterEndpoint[]) {
  for (const [id, target] of pending) {
    if (!endpoints.some(e => matches(target, e))) pending.delete(id)
  }
  for (const [id, grant] of grants) {
    if (endpoints.some(e => httpGrant(e) === grant)) continue
    grants.delete(id)
    changed()
    void invokeTauri("center_set_http_trust", { ...grant.target, trusted: false }).catch(() => {})
  }
}
export async function changeHttpTrust(endpoint: ResolvedCenterEndpoint, trusted: boolean) {
  const { profileId, origin: hubUrl, basePath } = endpoint
  if (!isTauriRuntime() || !profileId || !/^http:\/\//i.test(hubUrl)) throw new Error("Invalid Desktop HTTP Hub")
  const target = { profileId, hubUrl, basePath }
  if (!trusted) {
    pending.delete(profileId)
    if (httpGrant(endpoint)) {
      grants.delete(profileId)
      changed()
    }
    await invokeTauri("center_set_http_trust", { ...target, trusted })
    return
  }
  if (pending.has(profileId) || httpGrant(endpoint)) return
  pending.set(profileId, target)
  try {
    await invokeTauri("center_set_http_trust", { ...target, trusted })
    if (pending.get(profileId) !== target) {
      // The profile was replaced or removed before the native receipt arrived.
      await invokeTauri("center_set_http_trust", { ...target, trusted: false })
      return
    }
    grants.set(profileId, { target, generation: revision + 1 })
    changed()
  } finally {
    if (pending.get(profileId) === target) pending.delete(profileId)
  }
}
export function updateHttpSession(endpoint: ResolvedCenterEndpoint, profile: CenterProfile) {
  const grant = httpGrant(endpoint)
  if (!grant) return
  grant.session = profile.accessToken && profile.principal ? {
    accessToken: profile.accessToken, principal: profile.principal, tenantId: profile.tenantId,
  } : undefined
  changed()
}

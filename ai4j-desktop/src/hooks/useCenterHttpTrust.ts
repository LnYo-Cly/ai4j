import { clearCenterSession, sessionRevision, subscribeSessions } from "@/api/centerSessions"
import type { HttpTransport } from "@/api/http"
import { useSyncExternalStore } from "react"
import { profileEndpoint } from "@/api/centerClient"
import { changeHttpTrust, httpGrant, subscribeHttpTrust, trustRevision, updateHttpSession } from "@/api/centerHttpTrust"
import { isDiscoveryOnlyHub, validHubAddress } from "@/api/centerTransport"
import type { CenterProfile } from "@/api/centerTypes"
import { loadCenterProfiles, saveCenterProfiles } from "@/lib/centerProfiles"
import { isTauriRuntime } from "@/lib/tauriBridge"
import { emitCenterBindingsUpdated } from "./useCenterBindings"

export async function rehydrateSavedHttpTrusts(): Promise<void> {
  if (!isTauriRuntime()) return
  const { profiles } = loadCenterProfiles()
  for (const profile of profiles) {
    if (!profile.httpTrusted || !validHubAddress(profile.baseUrl) || !isDiscoveryOnlyHub(profile.baseUrl)) continue
    const endpoint = profileEndpoint(profile)
    if (!httpGrant(endpoint)) {
      try {
        await changeHttpTrust(endpoint, true)
      } catch {
        continue
      }
    }
    if (profile.accessToken && profile.principal) {
      updateHttpSession(endpoint, profile)
    }
  }
}

export function useCenterHttpTrust(daemon?: HttpTransport | null) {
  useSyncExternalStore(subscribeSessions, sessionRevision, sessionRevision)
  useSyncExternalStore(subscribeHttpTrust, trustRevision, trustRevision)
  return (profile: CenterProfile) => {
    const endpoint = profileEndpoint(profile)
    const available = isTauriRuntime() && validHubAddress(profile.baseUrl) && isDiscoveryOnlyHub(profile.baseUrl)
    return {
      httpTrusted: available && !!httpGrant(endpoint),
      onHttpTrustChange: available ? (trusted: boolean) => setCenterHttpTrust(daemon, profile, trusted) : undefined,
    }
  }
}

export async function setCenterHttpTrust(daemon: HttpTransport | null | undefined,
  profile: CenterProfile, trusted: boolean): Promise<void> {
  const endpoint = profileEndpoint(profile)
  let failure: unknown
  if (!trusted) {
    try { await clearCenterSession(daemon, profile.id) } catch (err) { failure = err }
  }
  try { await changeHttpTrust(endpoint, trusted) } catch (err) { if (!failure) failure = err }
  const stored = loadCenterProfiles()
  const nextProfiles = stored.profiles.map((p) => p.id !== profile.id ? p : trusted
    ? { ...p, httpTrusted: true }
    : { ...p, httpTrusted: undefined, accessToken: undefined, principal: null })
  saveCenterProfiles(nextProfiles, stored.activeProfileId)
  emitCenterBindingsUpdated()
  if (failure) throw failure
}

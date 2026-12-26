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

export function useCenterHttpTrust() {
  useSyncExternalStore(subscribeHttpTrust, trustRevision, trustRevision)
  return (profile: CenterProfile) => {
    const endpoint = profileEndpoint(profile)
    const available = isTauriRuntime() && validHubAddress(profile.baseUrl) && isDiscoveryOnlyHub(profile.baseUrl)
    if (available && profile.httpTrusted && !httpGrant(endpoint)) {
      void rehydrateSavedHttpTrusts()
    }
    return {
      httpTrusted: available && !!httpGrant(endpoint),
      onHttpTrustChange: available ? async (trusted: boolean) => {
        await changeHttpTrust(endpoint, trusted)
        const stored = loadCenterProfiles()
        const nextProfiles = stored.profiles.map((p) => {
          if (p.id !== profile.id) return p
          return trusted
            ? { ...p, httpTrusted: true }
            : { ...p, httpTrusted: undefined, accessToken: undefined, principal: null }
        })
        saveCenterProfiles(nextProfiles, stored.activeProfileId)
        emitCenterBindingsUpdated()
      } : undefined,
    }
  }
}

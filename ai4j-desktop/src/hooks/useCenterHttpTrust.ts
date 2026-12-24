import { useSyncExternalStore } from "react"
import { profileEndpoint } from "@/api/centerClient"
import { changeHttpTrust, httpGrant, subscribeHttpTrust, trustRevision } from "@/api/centerHttpTrust"
import { isDiscoveryOnlyHub, validHubAddress } from "@/api/centerTransport"
import type { CenterProfile } from "@/api/centerTypes"
import { isTauriRuntime } from "@/lib/tauriBridge"
import { emitCenterBindingsUpdated } from "./useCenterBindings"

export function useCenterHttpTrust() {
  useSyncExternalStore(subscribeHttpTrust, trustRevision, trustRevision)
  return (profile: CenterProfile) => {
    const endpoint = profileEndpoint(profile)
    const available = isTauriRuntime() && validHubAddress(profile.baseUrl) && isDiscoveryOnlyHub(profile.baseUrl)
    return {
      httpTrusted: available && !!httpGrant(endpoint),
      onHttpTrustChange: available ? async (trusted: boolean) => {
        await changeHttpTrust(endpoint, trusted)
        emitCenterBindingsUpdated()
      } : undefined,
    }
  }
}

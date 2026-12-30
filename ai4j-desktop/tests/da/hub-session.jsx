import React from "react"
import { createRoot } from "react-dom/client"
import { DesktopDaemonClient } from "@/api/client"
import { restoreCenterSessions } from "@/api/centerSessions"
import { SettingsCenterSyncPanel } from "@/components/settings/SettingsCenterSyncPanel"
import { TooltipProvider } from "@/components/ui/tooltip"
import { rehydrateSavedHttpTrusts } from "@/hooks/useCenterHttpTrust"
import { createProjectBindingEntry } from "@/lib/centerIsolation"
import { saveCenterProfiles } from "@/lib/centerProfiles"
import { fetchHubLedgerOverview } from "@/lib/transparentHubLedger"
import { setTauriBridgeForTests } from "@/lib/tauriBridge"
import { setAppLanguage } from "@/i18n"
import "@/styles.css"

const root = createRoot(document.getElementById("root"))
async function run() {
  await setAppLanguage("en-US")
  // Only native consent is simulated. No native transport is allowed to return ledger data.
  setTauriBridgeForTests({ isTauri: () => true, invoke: async cmd => {
    if (cmd !== "center_set_http_trust") throw new Error("Unexpected native call")
  } })
  const daemon = new DesktopDaemonClient(location.origin + "/api")
  const baseUrl = new URLSearchParams(location.search).get("hub")
  const profile = { id: "office", name: "Office", tenantId: "team", baseUrl, basePath: "/api/harness",
    httpTrusted: true, principal: { tenantId: "team", principalId: "reader" } }
  saveCenterProfiles([profile], profile.id)
  await rehydrateSavedHttpTrusts()
  await restoreCenterSessions(daemon)
  const binding = createProjectBindingEntry({ centerId: profile.id, tenantId: "team", projectId: "project",
    centerUrl: baseUrl, workspacePath: "/project" })
  const ledger = await fetchHubLedgerOverview(binding)
  root.render(<TooltipProvider>
    <div data-testid="remote-task">{ledger.tasks[0]?.title}</div>
    <SettingsCenterSyncPanel client={daemon} meshCard={<span />} workspacePath="/project" />
  </TooltipProvider>)
}
run().catch(err => root.render(<div data-testid="failed">{err.name} {err.status} {err.errorCode}</div>))

import { describe, expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import { resolve } from "node:path"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import type { CenterFleetNodeRecord } from "../src/api/centerTypes"
import { CenterFleetTab } from "../src/components/control-plane/CenterFleetTab"
import { WebHostedHubShell, WebHostedWorkbenchReturnPill } from "../src/components/control-plane/WebHostedHubShell"
import i18n from "../src/i18n"

const ROOT = resolve(import.meta.dir, "..")

const SAMPLE_NODES: CenterFleetNodeRecord[] = [
  { nodeId: "edge-mac-01", displayName: "Mac Studio Primary", status: "ACTIVE", activeExecutions: 1, maxConcurrentExecutions: 4, protocolVersion: "2" },
  { nodeId: "edge-pend-02", displayName: "Laptop Pending", status: "PENDING_APPROVAL", activeExecutions: 0, maxConcurrentExecutions: 2 },
  { nodeId: "edge-rev-03", displayName: "Old Box", status: "REVOKED", activeExecutions: 0, maxConcurrentExecutions: 2 },
]

describe("Phase 3: WebHostedHub responsive mobile UX and node workbench bridge", () => {
  test("WebHostedHubShell and CenterOpsPanel use semantic surface tokens and AppEntryGate preserves lazy hub split", () => {
    const shellSrc = readFileSync(resolve(ROOT, "src/components/control-plane/WebHostedHubShell.tsx"), "utf8")
    const opsSrc = readFileSync(resolve(ROOT, "src/components/control-plane/CenterOpsPanel.tsx"), "utf8")
    const gateSrc = readFileSync(resolve(ROOT, "src/components/control-plane/AppEntryGate.tsx"), "utf8")
    expect(shellSrc).not.toContain("#FAFAFB")
    expect(shellSrc).not.toContain("#0B0B0D")
    expect(opsSrc).not.toContain("#FAFAFB")
    expect(opsSrc).not.toContain("#0D0D10")
    expect(gateSrc).toContain('import("@/components/control-plane/WebHostedHubShell")')
    expect(gateSrc).not.toContain("CenterOpsPanel")
    expect(gateSrc).toContain("WebHostedWorkbenchReturnPill")
  })

  test("WebHostedHubShell and WebHostedWorkbenchReturnPill render cleanly in English with Workbench round-trip controls", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("en")
    try {
      const shellHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <WebHostedHubShell onSwitchToWorkbench={() => {}} />
        </I18nextProvider>,
      )
      expect(shellHtml).toContain('data-testid="web-hosted-hub-shell"')
      expect(shellHtml).toContain('data-testid="web-hub-open-workbench"')
      expect(shellHtml).toContain("Open Full Workbench")
      expect(shellHtml).toContain("Workbench")

      const pillHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <WebHostedWorkbenchReturnPill nodeLabel="Mac Studio Primary" onReturnToHub={() => {}} />
        </I18nextProvider>,
      )
      expect(pillHtml).toContain('data-testid="web-hub-return-console"')
      expect(pillHtml).toContain("Mac Studio Primary")
      expect(pillHtml).toContain("Back to Hub Console")
      expect(/[\u4e00-\u9fff]/.test(pillHtml)).toBe(false)
    } finally {
      await i18n.changeLanguage(prevLang || "zh-CN")
    }
  })

  test("CenterFleetTab exposes Open Workbench CTA only on ACTIVE nodes when bridge callback is supplied", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("en")
    try {
      const html = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <CenterFleetTab
            nodes={SAMPLE_NODES}
            busyAction={null}
            hideLocalMesh
            onRefreshNodes={() => {}}
            onIssueInvite={async () => null}
            onApproveNode={async () => null}
            onDrainNode={async () => {}}
            onRevokeNode={async () => {}}
            onOpenNodeWorkbench={() => {}}
            onToast={() => {}}
          />
        </I18nextProvider>,
      )
      expect(html).toContain('data-testid="center-fleet-open-workbench-edge-mac-01"')
      expect(html).not.toContain('data-testid="center-fleet-open-workbench-edge-pend-02"')
      expect(html).not.toContain('data-testid="center-fleet-open-workbench-edge-rev-03"')
      expect(/[\u4e00-\u9fff]/.test(html)).toBe(false)
    } finally {
      await i18n.changeLanguage(prevLang || "zh-CN")
    }
  })
})

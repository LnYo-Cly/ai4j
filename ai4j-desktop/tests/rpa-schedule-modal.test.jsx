import { expect, test } from "bun:test"
import { renderToStaticMarkup } from "react-dom/server"
import "../src/i18n"
import { parseCredentialBindings } from "../src/components/control-plane/CreateScheduleModal"
import { HarnessSystemTab } from "../src/components/control-plane/HarnessSystemTabs"
import { scheduleSystemEn, scheduleSystemZh } from "../src/i18n/locales/viewsSchedules"

test("scheduleSystemEn and scheduleSystemZh maintain strict 1:1 key parity", () => {
  expect(Object.keys(scheduleSystemEn).sort()).toEqual(Object.keys(scheduleSystemZh).sort())
  for (const key of Object.keys(scheduleSystemEn)) {
    expect(scheduleSystemEn[key].trim().length).toBeGreaterThan(0)
    expect(scheduleSystemZh[key].trim().length).toBeGreaterThan(0)
  }
})

test("parseCredentialBindings parses lines and comma pairs while rejecting malformed lines", () => {
  expect(parseCredentialBindings("")).toBeUndefined()
  expect(
    parseCredentialBindings("# comment\nERP_PASS=credential:v1:erp-1\nAPI_KEY = env:PROD_KEY, EXTRA=credential:v1:e2"),
  ).toEqual({
    ERP_PASS: "credential:v1:erp-1",
    API_KEY: "env:PROD_KEY",
    EXTRA: "credential:v1:e2",
  })
  expect(() => parseCredentialBindings("ERP_PASS: credential:v1:erp-1")).toThrow(/Invalid credential binding/)
  expect(() => parseCredentialBindings("ERP_PASS=")).toThrow(/Invalid credential binding/)
  expect(() => parseCredentialBindings("=credential:v1:erp-1")).toThrow(/Invalid credential binding/)
  expect(() => parseCredentialBindings("123-BAD=credential:v1:erp-1")).toThrow(/Invalid env var name/)
  expect(() => parseCredentialBindings("ERP_PASS=raw-plaintext")).toThrow(/Invalid credential ref/)
})

test("HarnessSystemTab renders RPA · da badge and daTarget for do-anything schedules", () => {
  const html = renderToStaticMarkup(
    <HarnessSystemTab
      ctx={{
        overview: {
          scopeKey: "scope-rpa-test",
          ledgerBackend: "builtin",
          closeoutSettings: { profile: "standard" },
          schedules: [
            {
              scheduleId: "sched-rpa-1",
              name: "Daily ERP Sync",
              mode: "DETECT",
              cronExpression: "0 9 * * *",
              enabled: true,
              lastRunSummary: "RPA PASS `cases/erp-sync.yaml` (2/2 cases) · report=.da/scheduled-runs/r1/report.html",
              metadata: {
                actionType: "do-anything",
                daTarget: "cases/erp-sync.yaml",
                daGenerateReport: true,
              },
            },
          ],
          ambient: { enabled: true, channels: [] },
          fleetNodes: [],
          remoteNodes: [],
          presets: [],
          verticalCatalog: [],
          tasks: [],
          decisions: [],
          facts: [],
          escalations: [],
          evidence: [],
          agentBlueprints: [],
          squadRuns: [],
          events: [],
        },
        activeNodeId: "local",
        client: {},
        busyAction: null,
        runAction: async () => {},
        onSwitchNode: () => {},
        onOpenNodeModal: () => {},
        onSwitchToHarnessChat: () => {},
      }}
    />,
  )
  expect(html).toContain("Daily ERP Sync")
  expect(html).toContain("RPA · da")
  expect(html).toContain("cases/erp-sync.yaml")
  expect(html).toContain("report=.da/scheduled-runs/r1/report.html")
})

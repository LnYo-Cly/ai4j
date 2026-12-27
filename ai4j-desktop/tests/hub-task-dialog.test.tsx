import { afterEach, expect, mock, spyOn, test } from "bun:test"
import React, { act } from "react"
import { I18nextProvider } from "react-i18next"
import type { CenterTaskRecord } from "@/api/centerTypes"
import { HarnessView } from "@/components/HarnessView"
import * as center from "@/components/control-plane/CenterOpsPanel"
import * as primitives from "@/components/control-plane/controlPlanePrimitives"
import { TooltipProvider } from "@/components/ui/tooltip"
import i18n from "@/i18n"
import { createProjectBindingEntry } from "@/lib/centerIsolation"
import * as ledger from "@/lib/transparentHubLedger"
import { installTestDom, type FakeNode } from "./helpers/minimalDom"

const cleanups: Array<() => Promise<void> | void> = []
const binding = createProjectBindingEntry({
  workspacePath: "/ws/repo", centerId: "hub", centerUrl: "https://hub.test", tenantId: "team", projectId: "proj",
})
const created = { taskId: "task_remote_123", scopeKey: "proj" } as CenterTaskRecord

afterEach(async () => {
  while (cleanups.length) await cleanups.pop()!()
})

function props(node: FakeNode | null) {
  expect(node).not.toBeNull()
  const key = Object.keys(node!).find((k) => k.startsWith("__reactProps$"))!
  return (node as any)[key]
}

async function mountBoard(bound = true, selectTask = false) {
  const { container, root } = installTestDom(cleanups)
  // The minimal DOM has no Radix portal or focus management. Keep the actual form and footer.
  const modal = spyOn(primitives, "CompactModal").mockImplementation(({ open, children, footer }) =>
    open ? <div>{children}{footer}</div> : <></>)
  const tasks = selectTask ? [{ ...created, title: "Dispatch test", status: "PLANNED" }] : []
  const overview = ledger.mapHubLedgerToOverview({ binding, works: [], tasks, executions: [], agenda: null })
  const dispatchWorker = mock(async () => ({}))
  const client = { request: async () => ({}), getHarnessTaskDocs: async () => ({}), explainEntity: async () => ({}), dispatchWorker }
  const refresh = spyOn(ledger, "fetchHubLedgerOverview").mockResolvedValue(overview)
  const create = spyOn(ledger, "createBoundHubTask").mockResolvedValue(created)
  cleanups.push(() => { create.mockRestore(); refresh.mockRestore(); modal.mockRestore() })
  const chat = mock(() => {})
  const toast = mock((_message: string) => {})
  const localRefresh = mock(() => {})
  await act(async () => {
    root.render(<I18nextProvider i18n={i18n}><TooltipProvider>
      <HarnessView client={client as never} activeNodeId="local" overview={overview}
        initialNav="work" workspacePath="/ws/repo" projectBindingsOverride={bound ? [binding] : []}
        centerConnectivityOverride={{ hub: "connected" }} onSwitchToHarnessChat={chat} onRefresh={localRefresh}
        onToast={toast} onSwitchNode={() => {}} />
    </TooltipProvider></I18nextProvider>)
  })
  refresh.mockClear()
  const get = (id: string) => container.querySelector(`[data-testid="${id}"]`)
  const action = selectTask ? container.querySelectorAll("button").find((b) => b.textContent.includes("Dispatch test")) : get("harness-work-new")
  await act(async () => { props(action ?? null).onClick() })
  const change = (field: string, value: string) => act(async () => {
    props(get(`hub-task-${field}`)).onChange({ target: { value } })
  })
  const submit = () => act(async () => { await props(container.querySelector("form")).onSubmit({ preventDefault() {} }) })
  return { get, container, create, chat, toast, localRefresh, refresh, change, submit, dispatchWorker }
}

test("bound dispatch opens the selected Hub project and task without a local worker", async () => {
  const panel = spyOn(center, "CenterOpsPanel").mockImplementation(() => <div />)
  cleanups.push(() => { panel.mockRestore() })
  const { get, dispatchWorker } = await mountBoard(true, true)
  await act(async () => { props(get("hub-task-dispatch")).onClick() })
  expect(panel.mock.calls[0][0]).toMatchObject({ boundCenterId: "hub", projectKey: "proj", initialDispatchTaskId: created.taskId })
  expect(dispatchWorker).not.toHaveBeenCalled()
})

test("unbound tasks retain the local actions menu", async () => {
  const { get, container } = await mountBoard(false, true)
  expect(get("hub-task-dispatch")).toBeNull()
  expect(container.querySelector(`[aria-label="${i18n.t("harness.work.moreActions")}"]`)).not.toBeNull()
})

test("bound work board creates remotely, refreshes Hub and shows the returned ID", async () => {
  const { get, create, change, submit, chat, refresh, localRefresh, toast } = await mountBoard()
  await change("title", "  Task  ")
  await change("goal", "  ")
  expect(props(get("hub-task-submit")).disabled).toBe(true)
  await submit()
  expect(create).not.toHaveBeenCalled()
  await change("goal", "  Goal  ")
  await submit()
  expect(create).toHaveBeenCalledWith(binding, { title: "Task", goal: "Goal", idempotencyKey: expect.any(String) })
  expect(refresh).toHaveBeenCalledWith(binding)
  expect(toast.mock.calls[0][0]).toContain(created.taskId)
  expect(get("hub-task-title")).toBeNull()
  expect(chat).not.toHaveBeenCalled()
  expect(localRefresh).not.toHaveBeenCalled()
})

test("failed creation stays in the dialog and only an unchanged retry reuses the key", async () => {
  const { container, create, change, submit, chat, refresh, toast } = await mountBoard()
  create.mockRejectedValueOnce(new Error("HUB_TASK_UNCONFIRMED")).mockRejectedValueOnce(new Error("HUB_AUTH_REQUIRED"))
  await change("title", "Title")
  await change("goal", "Goal")
  await submit()
  expect(container.querySelector('[role="alert"]')?.textContent).toBe(i18n.t("harness.work.hubTaskUnconfirmed"))
  await submit()
  expect(container.querySelector('[role="alert"]')?.textContent).toBe(i18n.t("harness.work.hubAuthRequired"))
  expect(refresh).not.toHaveBeenCalled()
  expect(toast).not.toHaveBeenCalled()
  expect(chat).not.toHaveBeenCalled()
  await change("goal", "Updated")
  await submit()
  const [first, retry, changed] = create.mock.calls.map(([, input]) => input.idempotencyKey)
  expect(first).toBeTruthy()
  expect(retry).toBe(first)
  expect(changed).not.toBe(first)
})

test("unbound work board keeps the chat prompt", async () => {
  const { chat, get, create } = await mountBoard(false)
  expect(chat).toHaveBeenCalledWith(i18n.t("harness.prompts.newTask"))
  expect(get("hub-task-title")).toBeNull()
  expect(create).not.toHaveBeenCalled()
})

test("bound work board passes taskId on auto-review and hides broken local-only closeout/merge/steer/overlap controls", async () => {
  const { container, root } = installTestDom(cleanups)
  const panel = spyOn(center, "CenterOpsPanel").mockImplementation(() => <div />)
  cleanups.push(() => { panel.mockRestore() })
  const subTask = { ...created, title: "Review test", status: "IN_REVIEW", submissionId: "sub_1" }
  const baseOverview = ledger.mapHubLedgerToOverview({
    binding, works: [], tasks: [subTask],
    executions: [{ executionId: "exe_live_1", taskId: created.taskId, status: "RUNNING", inputSummary: "work", updatedAtEpochMs: Date.now() }],
    agenda: {
      surfaceOverlaps: [{
        taskId: created.taskId, targetTaskId: "task_peer_2", title: "Review test", targetTitle: "Peer task",
        status: "IN_REVIEW", targetStatus: "ACTIVE", confidence: "high", source: "branch_diff", paths: ["src/a.ts"],
      }],
    } as never,
  })
  const overview = {
    ...baseOverview,
    submissions: [{ submissionId: "sub_1", taskId: created.taskId, completionClaim: "Ready for review", submissionDigest: "sha256:abc" }],
  }
  const dispatchReviewer = mock(async () => ({}))
  const client = { request: async () => ({}), getHarnessTaskDocs: async () => ({ docs: [] }), explainEntity: async () => ({}), dispatchReviewer }
  const refresh = spyOn(ledger, "fetchHubLedgerOverview").mockResolvedValue(overview)
  cleanups.push(() => { refresh.mockRestore() })
  await act(async () => {
    root.render(<I18nextProvider i18n={i18n}><TooltipProvider>
      <HarnessView client={client as never} activeNodeId="local" overview={overview}
        initialNav="work" workspacePath="/ws/repo" projectBindingsOverride={[binding]}
        centerConnectivityOverride={{ hub: "connected" }} onSwitchToHarnessChat={() => {}} onRefresh={() => {}}
        onToast={() => {}} onSwitchNode={() => {}} />
    </TooltipProvider></I18nextProvider>)
  })
  const expandOverlap = container.querySelector('[data-testid="surface-overlap-expand"]')
  expect(expandOverlap).not.toBeNull()
  await act(async () => { props(expandOverlap).onClick() })
  expect(container.querySelector(`[data-testid="overlap-depends-on-${created.taskId}-task_peer_2"]`)).toBeNull()
  const card = container.querySelectorAll("button").find((b) => b.textContent.includes("Review test"))
  await act(async () => { props(card ?? null).onClick() })
  const execTab = container.querySelectorAll("button").find((b) => b.textContent.includes(i18n.t("harness.work.tabExecutions")))
  await act(async () => { props(execTab ?? null).onClick() })
  expect(container.querySelector(`input[placeholder="${i18n.t("harness.work.steerPlaceholder")}"]`)).toBeNull()
  const docsTab = container.querySelectorAll("button").find((b) => b.textContent.includes(i18n.t("harness.work.tabDocs")))
  await act(async () => { props(docsTab ?? null).onClick() })
  expect(container.querySelector('[data-testid="drawer-open-closeout-center"]')).not.toBeNull()
  expect(container.querySelectorAll("button").find((b) => b.textContent.includes(i18n.t("iceberg.approveAndSign")))).toBeUndefined()
  expect(container.querySelectorAll("button").find((b) => b.textContent.includes(i18n.t("iceberg.rejectRework")))).toBeUndefined()
  expect(container.querySelectorAll("button").find((b) => b.textContent.includes(i18n.t("iceberg.cancelWorker")))).toBeUndefined()
  const drawerSummaryTab = container.querySelector('[data-testid="task-drawer-tab-summary"]')
  await act(async () => { props(drawerSummaryTab).onClick() })
  expect(container.querySelector('[data-testid="drawer-surface-overlap-strip"]')).not.toBeNull()
  expect(container.querySelector(`[data-testid="drawer-depends-on-${created.taskId}-task_peer_2"]`)).toBeNull()
  expect(container.querySelector(`[data-testid="drawer-steer-${created.taskId}-task_peer_2"]`)).toBeNull()
  const closeoutTab = container.querySelectorAll("button").find((b) => b.textContent.trim().startsWith(i18n.t("harness.work.tabCloseout")))
  await act(async () => { props(closeoutTab ?? null).onClick() })
  expect(container.querySelector('[data-testid="hub-open-closeout-center"]')).not.toBeNull()
  expect(container.querySelectorAll("button").find((b) => b.textContent.includes(i18n.t("harness.work.approveCloseout")))).toBeUndefined()
  const reviewBtn = container.querySelectorAll("button").find((b) => b.textContent.includes(i18n.t("harness.work.autoReview")))
  await act(async () => { props(reviewBtn ?? null).onClick() })
  expect(dispatchReviewer).toHaveBeenCalledWith({ taskId: created.taskId, submissionId: "sub_1", runtimeInstanceId: "sdk-default" })
})

test("HarnessView overview renders cleanly when daemon returns REMOTE_CENTER_REQUIRED stub before bindings resolve", async () => {
  const { container, root } = installTestDom(cleanups)
  const stubOverview = { authority: "REMOTE_CENTER_REQUIRED", degradedToLocal: false, message: "remote", tasks: [] }
  const client = { request: async () => ({}), getHarnessTaskDocs: async () => ({}), explainEntity: async () => ({}) }
  await act(async () => {
    root.render(<I18nextProvider i18n={i18n}><TooltipProvider>
      <HarnessView client={client as never} activeNodeId="local" overview={stubOverview as never}
        initialNav="overview" workspacePath="/ws/repo" projectBindingsOverride={[]}
        onSwitchToHarnessChat={() => {}} onRefresh={() => {}} onToast={() => {}} onSwitchNode={() => {}} />
    </TooltipProvider></I18nextProvider>)
  })
  expect(container.querySelector('[data-testid="harness-top-nav"]')).not.toBeNull()
})

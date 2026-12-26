import { afterEach, describe, expect, test } from "bun:test"
import { existsSync, readFileSync } from "node:fs"
import { join } from "node:path"
import React, { act, useEffect, useState } from "react"
import { createRoot } from "react-dom/client"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import { ComposerContextTray } from "../src/components/ai/ComposerContextTray"
import { LeftSidebar } from "../src/components/LeftSidebar"
import { TooltipProvider } from "../src/components/ui/tooltip"
import { FloatingComposerCard } from "../src/components/workbench/FloatingComposerCard"
import { KnowledgeMountPill } from "../src/components/workbench/KnowledgeMountPill"
import { MobileSidebarDrawer } from "../src/components/workbench/MobileWorkbenchOverlays"
import { WorkspaceAttentionIndicator } from "../src/components/workbench/SessionAttentionBadge"
import { SessionOverviewCard } from "../src/components/workbench/SessionOverviewCard"
import { SidePanelHost, type SidePanelTarget } from "../src/components/workbench/SidePanelHost"
import { useMobileViewport } from "../src/components/workbench/useMobileViewport"
import { WorkbenchHeader } from "../src/components/workbench/WorkbenchHeader"
import i18n from "../src/i18n"
import { UiSlotRegistry } from "../src/slots/UiSlotRegistry"
import type { AgentsSnapshot, DeliverableItem, HarnessOverview, NavPage, SessionListItem, SessionSnapshot } from "../src/types"
import type { IcebergInboxItem } from "../src/types/iceberg"

type Listener = (ev: unknown) => void
const NOOP = () => {}
const NOOP_ASYNC = async () => {}

function matchSelector(n: MockNode, selector: string): boolean {
  if (n.nodeType !== 1) return false
  if (selector.includes(",")) return selector.split(",").some((part) => matchSelector(n, part))
  const s = selector.trim()
  const av = /^\[([a-zA-Z0-9_-]+)(?:="([^"]+)")?\]$/.exec(s)
  return av ? (av[2] !== undefined ? n.getAttribute(av[1]) === av[2] : n.attrs.has(av[1])) : n.tagName?.toLowerCase() === s.toLowerCase()
}

class MockNode {
  tagName?: string
  parentNode: MockNode | null = null
  childNodes: MockNode[] = []
  attrs = new Map<string, string>()
  listeners = new Map<string, Set<Listener>>()
  style = { setProperty: NOOP, removeProperty: NOOP, getPropertyValue: () => "" }
  className = ""
  nodeValue?: string
  value?: string
  constructor(public nodeType: number, public nodeName: string, public ownerDocument: Record<string, unknown>, public namespaceURI?: string) {
    if (nodeType === 1) this.tagName = nodeName
  }
  get parentElement() { return this.parentNode?.nodeType === 1 ? this.parentNode : null }
  get firstChild() { return this.childNodes[0] ?? null }
  get nextSibling() { return this.parentNode ? (this.parentNode.childNodes[this.parentNode.childNodes.indexOf(this) + 1] ?? null) : null }
  get disabled() { return this.attrs.has("disabled") }
  set disabled(v: boolean) { v ? this.attrs.set("disabled", "") : this.attrs.delete("disabled") }
  get textContent(): string { return this.nodeType === 3 ? (this.nodeValue ?? "") : this.childNodes.map((c) => c.textContent).join("") }
  set textContent(v: string) {
    if (this.nodeType === 3) {
      this.nodeValue = String(v ?? "")
      return
    }
    this.childNodes.forEach((c) => { c.parentNode = null })
    this.childNodes = []
    if (v) this.appendChild((this.ownerDocument.createTextNode as (t: string) => MockNode)(String(v)))
  }
  appendChild(child: MockNode) { return this.insertBefore(child, null) }
  insertBefore(child: MockNode, ref: MockNode | null) {
    child.parentNode?.removeChild(child)
    const idx = ref ? this.childNodes.indexOf(ref) : -1
    child.parentNode = this
    if (idx < 0) this.childNodes.push(child)
    else this.childNodes.splice(idx, 0, child)
    return child
  }
  removeChild(child: MockNode) {
    const idx = this.childNodes.indexOf(child)
    if (idx >= 0) this.childNodes.splice(idx, 1)[0].parentNode = null
    return child
  }
  contains(other: MockNode | null) {
    for (let cur = other; cur; cur = cur.parentNode) if (cur === this) return true
    return false
  }
  setAttribute(name: string, val: string) {
    this.attrs.set(name, String(val))
    if (name === "value") this.value = String(val)
    if (name === "class") this.className = String(val)
  }
  setAttributeNS(_ns: string | null, name: string, val: string) { this.attrs.set(name, String(val)) }
  getAttribute(name: string) { return this.attrs.get(name) ?? null }
  removeAttribute(name: string) { this.attrs.delete(name) }
  hasAttribute(name: string) { return this.attrs.has(name) }
  addEventListener(type: string, fn: Listener) { (this.listeners.get(type) ?? this.listeners.set(type, new Set()).get(type)!).add(fn) }
  removeEventListener(type: string, fn: Listener) { this.listeners.get(type)?.delete(fn) }
  focus() { this.ownerDocument.activeElement = this }
  getBoundingClientRect() { return { top: 0, left: 0, bottom: 24, right: 120, width: 120, height: 24 } }
  querySelectorAll(selector: string): MockNode[] {
    return (matchSelector(this, selector) ? [this] : []).concat(...this.childNodes.map((c) => c.querySelectorAll(selector)))
  }
  querySelector(selector: string) { return this.querySelectorAll(selector)[0] ?? null }
}

let restoreDom: (() => void) | null = null
afterEach(() => {
  restoreDom?.()
  restoreDom = null
})

const byId = (root: MockNode, id: string) => root.querySelector(`[data-testid="${id}"]`)
const findBtn = (root: MockNode, text: string) => root.querySelectorAll("button").find((b) => b.textContent.includes(text)) ?? null
const expectIds = (root: MockNode, ids: string[]) => ids.forEach((id) => expect(byId(root, id)).not.toBeNull())

async function clickNode(node: MockNode | null) {
  expect(node).not.toBeNull()
  const rec = node as unknown as Record<string, unknown>
  const key = Object.keys(rec).find((k) => k.startsWith("__reactProps$"))
  const onClick = key ? (rec[key] as Record<string, unknown>).onClick as ((ev: unknown) => void) | undefined : undefined
  expect(typeof onClick).toBe("function")
  await act(async () => { onClick?.({ preventDefault: NOOP, stopPropagation: NOOP, currentTarget: node, target: node }) })
}

async function withResponsiveDom<T>(
  initialWidth: number,
  fn: (ctx: { container: MockNode; resizeTo: (w: number) => Promise<void>; pressEscape: () => Promise<void>; mount: (el: React.ReactElement) => Promise<void> }) => Promise<T>,
): Promise<T> {
  const listeners = new Map<string, Set<Listener>>()
  const intervals = new Set<ReturnType<typeof setInterval>>()
  const mqls: Array<{ maxWidth: number; matches: boolean; listeners: Set<(ev: { matches: boolean }) => void> }> = []
  const store = new Map<string, string>()

  const doc: Record<string, unknown> = {
    nodeType: 9, nodeName: "#document", defaultView: null, activeElement: null, addEventListener: NOOP, removeEventListener: NOOP,
    createElement: (tag: string) => new MockNode(1, tag.toUpperCase(), doc, "http://www.w3.org/1999/xhtml"),
    createElementNS: (ns: string, tag: string) => new MockNode(1, tag.toUpperCase(), doc, ns),
    createTextNode: (text: string) => Object.assign(new MockNode(3, "#text", doc), { nodeValue: String(text ?? "") }),
    createComment: (text: string) => Object.assign(new MockNode(8, "#comment", doc), { nodeValue: String(text ?? "") }),
    createRange: () => ({ selectNodeContents: NOOP, collapse: NOOP, cloneRange: () => ({}) }),
  }
  const html = new MockNode(1, "HTML", doc, "http://www.w3.org/1999/xhtml")
  const body = html.appendChild(new MockNode(1, "BODY", doc, "http://www.w3.org/1999/xhtml"))
  Object.assign(doc, { documentElement: html, head: html.appendChild(new MockNode(1, "HEAD", doc, "http://www.w3.org/1999/xhtml")), body, querySelector: (s: string) => html.querySelector(s), querySelectorAll: (s: string) => html.querySelectorAll(s), contains: (o: MockNode | null) => html.contains(o) })

  class FakeEvent { constructor(public type: string) {} }
  const StubCtor = function () {}
  class StubObserver {
    observe = NOOP
    unobserve = NOOP
    disconnect = NOOP
  }
  const dispatch = (ev: Record<string, unknown>) => {
    ev.preventDefault = ev.preventDefault ?? (() => { ev.defaultPrevented = true })
    for (const cb of [...(listeners.get(String(ev.type)) ?? [])]) cb(ev)
    return !ev.defaultPrevented
  }
  const win: Record<string, unknown> = {
    document: doc, innerWidth: initialWidth, navigator: { userAgent: "bun-test", platform: "Win32" },
    localStorage: { getItem: (k: string) => store.get(k) ?? null, setItem: (k: string, v: string) => store.set(k, v), removeItem: (k: string) => store.delete(k) },
    Node: { ELEMENT_NODE: 1, TEXT_NODE: 3, COMMENT_NODE: 8, DOCUMENT_NODE: 9 },
    HTMLElement: StubCtor, HTMLIFrameElement: StubCtor, HTMLInputElement: StubCtor, Element: StubCtor, SVGElement: StubCtor,
    Event: FakeEvent, CustomEvent: FakeEvent, MouseEvent: FakeEvent, KeyboardEvent: FakeEvent, MutationObserver: StubObserver, ResizeObserver: StubObserver,
    addEventListener: (type: string, cb: Listener) => (listeners.get(type) ?? listeners.set(type, new Set()).get(type)!).add(cb),
    removeEventListener: (type: string, cb: Listener) => listeners.get(type)?.delete(cb),
    dispatchEvent: dispatch, setTimeout: globalThis.setTimeout.bind(globalThis), clearTimeout: globalThis.clearTimeout.bind(globalThis),
    setInterval: (cb: () => void, ms?: number) => {
      const id = globalThis.setInterval(cb, ms)
      intervals.add(id)
      return id
    },
    clearInterval: (id: ReturnType<typeof setInterval>) => {
      intervals.delete(id)
      globalThis.clearInterval(id)
    },
    requestAnimationFrame: (cb: (t: number) => void) => globalThis.setTimeout(() => cb(Date.now()), 0),
    cancelAnimationFrame: (id: number) => globalThis.clearTimeout(id),
    getComputedStyle: () => ({ getPropertyValue: () => "" }),
    getSelection: () => ({ rangeCount: 0, removeAllRanges: NOOP, addRange: NOOP }),
    matchMedia: (query: string) => {
      const m = /max-width:\s*(\d+)px/.exec(query)
      const maxWidth = m ? Number(m[1]) : -1
      const entry = { maxWidth, matches: maxWidth >= 0 && Number(win.innerWidth) <= maxWidth, listeners: new Set<(ev: { matches: boolean }) => void>() }
      mqls.push(entry)
      return { media: query, get matches() { return entry.matches }, addEventListener: (_t: string, cb: (ev: { matches: boolean }) => void) => entry.listeners.add(cb), removeEventListener: (_t: string, cb: (ev: { matches: boolean }) => void) => entry.listeners.delete(cb) }
    },
  }
  win.window = win
  doc.defaultView = win

  const g = globalThis as Record<string, unknown>
  const patchKeys = ["navigator", "localStorage", "Node", "HTMLElement", "HTMLIFrameElement", "HTMLInputElement", "Element", "SVGElement", "Event", "CustomEvent", "MouseEvent", "KeyboardEvent", "MutationObserver", "ResizeObserver", "getComputedStyle", "requestAnimationFrame", "cancelAnimationFrame"]
  const patch: Record<string, unknown> = { window: win, document: doc, IS_REACT_ACT_ENVIRONMENT: true, ...Object.fromEntries(patchKeys.map((k) => [k, win[k]])) }
  const prev = new Map<string, unknown>(Object.keys(patch).map((k) => [k, g[k]]))
  const restore = () => {
    intervals.forEach((id) => globalThis.clearInterval(id))
    prev.forEach((v, k) => (v === undefined ? delete g[k] : (g[k] = v)))
  }
  restoreDom = restore
  Object.assign(g, patch)
  const container = body.appendChild(new MockNode(1, "DIV", doc, "http://www.w3.org/1999/xhtml"))
  const roots: Array<ReturnType<typeof createRoot>> = []
  try {
    return await fn({
      container,
      resizeTo: (nextWidth) => act(async () => {
        win.innerWidth = nextWidth
        for (const entry of mqls) {
          const next = entry.maxWidth >= 0 && nextWidth <= entry.maxWidth
          if (next !== entry.matches) {
            entry.matches = next
            entry.listeners.forEach((cb) => cb({ matches: next }))
          }
        }
        dispatch({ type: "resize" })
      }),
      pressEscape: () => act(async () => { dispatch({ type: "keydown", key: "Escape" }) }),
      mount: async (el) => {
        const root = createRoot(container as unknown as Element)
        roots.push(root)
        await act(async () => { root.render(el) })
      },
    })
  } finally {
    for (const r of roots) await act(async () => { r.unmount() })
    restore()
    restoreDom = null
  }
}

const EMPTY_JOBS = { jobs: [], runningCount: 0, totalCount: 0 }
const WORKSPACES: SessionSnapshot[] = [
  { workspace: "/ws/ai4j-sdk", workspaceName: "ai4j-sdk", mode: "standard", busy: false, configured: true, provider: "openai", protocol: "chat", model: "claude-sonnet-4", contextTokens: 0, contextLimit: 128000, modifiedFiles: [], mcpServers: [], pendingApprovals: [] },
  { workspace: "/ws/remote-hub", workspaceName: "remote-hub", sourceType: "center", mode: "standard", busy: false, configured: true, provider: "openai", protocol: "chat", model: "claude-sonnet-4", contextTokens: 0, contextLimit: 128000, modifiedFiles: [], mcpServers: [], pendingApprovals: [] },
]
const SESSIONS: SessionListItem[] = [
  { sessionId: "sess-1", summary: "Mobile layout verification", updatedAt: Date.now() - 30_000 },
  { sessionId: "sess-2", summary: "Fix worker steer routing", updatedAt: Date.now() - 90_000 },
]
const AGENTS: AgentsSnapshot = {
  subagentTotal: 0, subagentRunning: 0, teamTotal: 0, teamRunning: 0, workerTotal: 1, workerRunning: 1,
  activities: [{ id: "worker-m206", kind: "worker", category: "worker", label: "Mobile QA Worker", role: "verifier", status: "running", taskId: "task_m206", executionId: "exec_m206", primarySessionId: "sess-1", runtimeType: "ai4j-sdk", model: "claude-sonnet-4", durationMs: 4200, summary: "Verify D30 mobile workbench", liveOutput: "Checking 390px layout..." }],
}
const DELIVERABLES: DeliverableItem[] = [{ id: "d-html", title: "Mobile Report", path: "reports/mobile.html", kind: "html", extension: "html" } as DeliverableItem]
const MODIFIED_FILES = [{ path: "ai4j-desktop/src/App.tsx", added: 18, removed: 540 }]
const PENDING_ITEMS: IcebergInboxItem[] = [{ id: "local::ws::approval::sub-m206", category: "approval", source: "local", workspacePath: "/ws/ai4j-sdk", workspaceName: "ai4j-sdk", taskId: "task_m206", submissionId: "sub-m206", primarySessionId: "sess-1", title: "Approve TP-M2-06 mobile workbench", status: "IN_REVIEW", updatedAtEpochMs: Date.now() - 5_000 }]
const HARNESS_OVERVIEW = {
  scopeKey: "ws:ai4j-sdk", tasks: [{ taskId: "task_m206", title: "TP-M2-06", status: "ACTIVE", lastExecutionId: "exec_m206" }],
  executions: [{ executionId: "exec_m206", taskId: "task_m206", status: "RUNNING", version: 2 }],
  runtimes: [{ id: "rt-1", name: "local", model: "claude-sonnet-4", type: "sdk", status: "READY" }], evidence: [],
} as unknown as HarnessOverview
const STUB_CLIENT = {
  steerExecution: async () => ({ steer: { ok: true } }), resolveRawFileUrl: (fp: string) => `/raw/${fp}`,
  listFileTree: async () => ({ entries: [] }), searchFiles: async () => [], getJobOutput: async () => ({ output: "ok" }), previewWorkspaceFile: async () => ({ kind: "text", content: "" }),
} as never

function MobileWorkbenchHarness({ initialPage = "workbench" as NavPage }: { initialPage?: NavPage }) {
  const isMobile = useMobileViewport()
  const [st, setSt] = useState({ drawer: false, overview: false, dockOpen: false, dockTarget: "changes" as SidePanelTarget, workerId: null as string | null, navPage: initialPage, activeWs: "/ws/ai4j-sdk", activeSess: "sess-1" })
  const patch = (next: Partial<typeof st>) => setSt((prev) => ({ ...prev, ...next }))

  useEffect(() => {
    if (!isMobile) patch({ drawer: false, overview: false })
  }, [isMobile])

  const closeMobile = () => { if (isMobile) patch({ drawer: false }) }
  const openDock = (dockTarget: SidePanelTarget, extra?: Partial<typeof st>) => patch({ dockOpen: true, dockTarget, ...extra })
  const sidebar = (
    <LeftSidebar
      open width={isMobile ? 272 : 252} onToggleOpen={closeMobile} brandSlot={<span>AI4J Studio</span>} brandMarkOnly={<span>A</span>}
      navPage={st.navPage} workbenchTab="chat" pluginMainPanels={[]} connected activeSessionId={st.activeSess} activeSessionBusy={false}
      activePendingApprovalCount={0} activePendingQuestionCount={0} workspacePath={st.activeWs} workspaces={WORKSPACES} sessions={SESSIONS}
      harnessOverview={HARNESS_OVERVIEW} agentsSnapshot={AGENTS} pendingDecisions={PENDING_ITEMS}
      workspaceName={st.activeWs.endsWith("remote-hub") ? "remote-hub" : "ai4j-sdk"}
      onSelectNav={(navPage) => patch({ navPage, drawer: isMobile ? false : st.drawer })}
      onSwitchWorkspace={(activeWs) => patch({ activeWs, drawer: isMobile ? false : st.drawer })}
      onResumeSession={(activeSess) => patch({ activeSess, drawer: isMobile ? false : st.drawer })}
      onNewSession={closeMobile} onOpenCreateWorkspace={closeMobile} onRefresh={NOOP} onRemoveWorkspace={NOOP_ASYNC}
      onRenameSession={NOOP_ASYNC} onPinSession={NOOP_ASYNC} onArchiveSession={NOOP_ASYNC} onAutoTitleSession={NOOP_ASYNC} onDeleteSession={NOOP_ASYNC} onCopySessionId={NOOP}
    />
  )

  return (
    <I18nextProvider i18n={i18n}>
      <TooltipProvider>
        <div data-testid="harness-root" data-active-ws={st.activeWs} data-active-session={st.activeSess} data-nav-page={st.navPage}>
          {!isMobile && <div data-testid="desktop-persistent-sidebar">{sidebar}</div>}
          {isMobile && <MobileSidebarDrawer open={st.drawer} onClose={() => patch({ drawer: false })}>{sidebar}</MobileSidebarDrawer>}
          <WorkbenchHeader
            navPage={st.navPage} workbenchTab="chat" showWorkbenchTabs={false} isEmptyLanding={false} isMobileViewport={isMobile} isMac={false}
            workspaceName="ai4j-sdk" activeWorkspacePath={st.activeWs} sessionTitle="Mobile layout verification" hasPairedDeviceToken={false}
            workspaceSlot={<button type="button" data-testid="workspace-picker-trigger">ai4j-sdk</button>}
            branchSlot={<button type="button" data-testid="git-worktree-trigger">task_m206</button>}
            modeInfo={{ label: "Standard", desc: "", icon: null }} agentsSnapshot={AGENTS} jobs={EMPTY_JOBS} files={MODIFIED_FILES}
            deliverables={DELIVERABLES} activeGoal={null} enabledPluginCount={0} turnsCount={2} trajectoryCount={2} pluginConversationViews={[]}
            rightDockOpen={st.dockOpen} rightDockTab={st.dockTarget} overviewPopoverOpen={st.overview} daemonReconnect={null} connectError={null}
            ambientRunningCount={1} ambientPendingCount={PENDING_ITEMS.length}
            overviewCardSlot={(
              <SessionOverviewCard
                mobileSheet={isMobile} modifiedFiles={MODIFIED_FILES} deliverables={DELIVERABLES} agents={AGENTS} jobs={EMPTY_JOBS}
                harnessOverview={HARNESS_OVERVIEW} pendingItems={PENDING_ITEMS} onOpenTarget={openDock} onOpenDecisions={() => openDock("decisions")}
                onOpenFile={() => openDock("changes")} onSelectWorker={(workerId) => openDock("worker", { workerId })}
                onOpenControlPlane={() => patch({ navPage: "harness" })} onClose={() => patch({ overview: false })}
              />
            )}
            onOpenMobileDrawer={() => patch({ drawer: true })} onSelectNavPage={(navPage) => patch({ navPage })} onSelectWorkbenchTab={NOOP} onOpenRightDockTab={openDock}
            onToggleRightDock={() => patch({ dockOpen: !st.dockOpen })} onSetOverviewPopoverOpen={(overview) => patch({ overview })} onReconnectDaemon={NOOP} onExportMarkdown={NOOP} onOpenCommandPalette={NOOP} onUndo={NOOP}
          />
          <SidePanelHost
            open={st.dockOpen} isMobileViewport={isMobile} activeTarget={st.dockTarget} onSelectTarget={(dockTarget) => patch({ dockTarget })} onClose={() => patch({ dockOpen: false })}
            width={420} maxWidth={1040} onResizeWidth={NOOP} client={STUB_CLIENT} sessionId={st.activeSess} connected jobs={EMPTY_JOBS}
            agents={AGENTS} deliverables={DELIVERABLES} selectedDeliverable={null} onSelectDeliverable={NOOP} previewFile={null}
            modifiedFiles={MODIFIED_FILES} onOpenFile={NOOP} workspaceName="ai4j-sdk" workspacePath={st.activeWs} harnessOverview={HARNESS_OVERVIEW}
            selectedWorkerId={st.workerId} onSelectWorkerId={(workerId) => patch({ workerId })} onKillJob={NOOP} onRefreshJobs={NOOP}
          />
        </div>
      </TooltipProvider>
    </I18nextProvider>
  )
}

describe("TP-M2-06 Done #5: D30 Mobile Workbench (< 768px & >= 768px)", () => {
  test("a) Mobile topbar shows hamburger, truncated breadcrumb, ambient pulse, pending dot, and stays accessible on secondary pages; desktop hides mobile trigger", async () => {
    await withResponsiveDom(390, async ({ container, mount }) => {
      await mount(<MobileWorkbenchHarness />)
      expectIds(container, ["mobile-sidebar-trigger", "header-overview-btn", "header-overview-pending-dot", "workspace-picker-trigger", "git-worktree-trigger"])
      expect(byId(container, "header-breadcrumb")?.textContent).toContain("Mobile layout verification")
      expect(byId(container, "header-breadcrumb")?.textContent).toContain("ai4j-sdk")
      expect(byId(container, "header-breadcrumb")?.textContent).toContain("task_m206")
      expect(byId(container, "workbench-ambient-pulse")?.textContent).toContain("1")
      expect(byId(container, "desktop-persistent-sidebar")).toBeNull()
    })
    for (const page of ["knowledge", "settings", "harness"] as const) {
      await withResponsiveDom(390, async ({ container, mount }) => {
        await mount(<MobileWorkbenchHarness initialPage={page} />)
        expect(byId(container, "mobile-sidebar-trigger")).not.toBeNull()
      })
    }
    await withResponsiveDom(1440, async ({ container, mount }) => {
      await mount(<MobileWorkbenchHarness />)
      expect(byId(container, "mobile-sidebar-trigger")).toBeNull()
      expectIds(container, ["desktop-persistent-sidebar", "header-overview-btn", "header-side-panel-btn", "workspace-picker-trigger", "git-worktree-trigger"])
      expect(byId(container, "header-breadcrumb")?.textContent).toContain("Mobile layout verification")
      expect(byId(container, "header-breadcrumb")?.textContent).toContain("task_m206")
    })
  })

  test("b) Mobile sidebar drawer opens, dismisses via Escape/backdrop/close, and auto-closes on session, workspace, and nav selection", async () => {
    await withResponsiveDom(390, async ({ container, pressEscape, mount }) => {
      await mount(<MobileWorkbenchHarness />)
      expect(byId(container, "mobile-sidebar-drawer")).toBeNull()
      await clickNode(byId(container, "mobile-sidebar-trigger"))
      expectIds(container, ["mobile-sidebar-drawer", "mobile-sidebar-backdrop"])
      await pressEscape()
      expect(byId(container, "mobile-sidebar-drawer")).toBeNull()

      for (const closeId of ["mobile-sidebar-backdrop", "mobile-sidebar-close"]) {
        await clickNode(byId(container, "mobile-sidebar-trigger"))
        await clickNode(byId(container, closeId))
        expect(byId(container, "mobile-sidebar-drawer")).toBeNull()
      }
      const pickAndExpect = async (pick: () => MockNode | null, attr: string, expected: string) => {
        await clickNode(byId(container, "mobile-sidebar-trigger"))
        await clickNode(pick())
        expect(byId(container, "mobile-sidebar-drawer")).toBeNull()
        expect(byId(container, "harness-root")?.getAttribute(attr)).toBe(expected)
      }
      await pickAndExpect(() => findBtn(byId(container, "mobile-sidebar-drawer")!, "Fix worker steer routing"), "data-active-session", "sess-2")
      // Clicking another workspace folder expands it in tree mode without switching workspace or closing drawer
      await clickNode(byId(container, "mobile-sidebar-trigger"))
      await clickNode(findBtn(byId(container, "mobile-sidebar-drawer")!, "remote-hub"))
      expect(byId(container, "mobile-sidebar-drawer")).not.toBeNull()
      expect(byId(container, "harness-root")?.getAttribute("data-active-ws")).toBe("/ws/ai4j-sdk")
      // Starting a new session in remote-hub via its '+' button switches workspace and auto-closes mobile drawer
      const remoteNewBtn = byId(container, "mobile-sidebar-drawer")!.querySelectorAll('[data-testid="workspace-row-new-session"]')[1] as MockNode | undefined
      await clickNode(remoteNewBtn ?? null)
      expect(byId(container, "mobile-sidebar-drawer")).toBeNull()
      expect(byId(container, "harness-root")?.getAttribute("data-active-ws")).toBe("/ws/remote-hub")
      await pickAndExpect(() => byId(container, "nav-utility-knowledge"), "data-nav-page", "knowledge")
    })
  })

  test("c-d) Mobile Overview sheet renders all sections; Worker click opens full-screen SidePanelHost with locked model & steer composer and back button closes cleanly", async () => {
    await withResponsiveDom(390, async ({ container, mount }) => {
      await mount(<MobileWorkbenchHarness />)
      await clickNode(byId(container, "header-overview-btn"))
      expectIds(container, ["mobile-overview-sheet", "session-overview-card", "overview-section-workers", "overview-section-deliverables", "overview-section-files", "overview-pending-section"])

      await clickNode(findBtn(byId(container, "overview-section-workers")!, "Mobile QA Worker"))
      expect(byId(container, "mobile-overview-sheet")).toBeNull()
      const panel = byId(container, "side-panel-host")
      expect(panel?.getAttribute("data-mobile-sheet")).toBe("true")
      expectIds(container, ["side-panel-mobile-back", "worker-detail-pane", "worker-steer-send-btn"])
      expect(byId(container, "side-panel-wide-toggle")).toBeNull()
      expect(byId(container, "side-panel-close-btn")).toBeNull()
      expect(panel?.querySelector('[role="separator"]')).toBeNull()
      const headerEl = panel?.querySelector('[data-side-panel-header="true"]')
      expect(headerEl?.querySelectorAll('[role="tab"]')).toHaveLength(4)
      expect(byId(container, "worker-detail-pane")?.querySelector('[role="tablist"]')).toBeNull()

      const lockedModel = byId(container, "worker-locked-model")
      expect(lockedModel?.tagName.toLowerCase()).toBe("span")
      expect(lockedModel?.getAttribute("aria-disabled")).toBeNull()
      expect(lockedModel?.textContent).toContain("claude-sonnet-4")

      await clickNode(byId(container, "side-panel-mobile-back"))
      expect(byId(container, "side-panel-host")).toBeNull()
    })
  })

  test("e) Resizing viewport from 390 to 1440 auto-closes mobile drawer & overview sheet and restores persistent desktop sidebar", async () => {
    await withResponsiveDom(390, async ({ container, resizeTo, mount }) => {
      await mount(<MobileWorkbenchHarness />)
      await clickNode(byId(container, "mobile-sidebar-trigger"))
      await clickNode(byId(container, "header-overview-btn"))
      expectIds(container, ["mobile-sidebar-drawer", "mobile-overview-sheet"])
      expect(byId(container, "desktop-persistent-sidebar")).toBeNull()

      await resizeTo(1440)
      for (const id of ["mobile-sidebar-drawer", "mobile-overview-sheet", "mobile-sidebar-trigger"]) expect(byId(container, id)).toBeNull()
      expect(byId(container, "desktop-persistent-sidebar")).not.toBeNull()
    })
  })

  test("f) Composer removes standalone knowledge capsule, routes mount into + menu, and surfaces active datasets in ComposerContextTray", () => {
    const composerSrc = readFileSync(join(import.meta.dir, "../src/components/workbench/FloatingComposerCard.tsx"), "utf8")
    expect(composerSrc).toContain('triggerMode="anchor"')
    expect(composerSrc).toContain("onOpenKnowledgeMount")

    const anchorHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <KnowledgeMountPill
          triggerMode="anchor"
          datasets={[]}
          mount={{ sessionId: "sess-1", mountedDatasetIds: [], retrievalMode: "TOOL_AUTO" }}
          connected={true}
          onToggleDataset={NOOP_ASYNC}
          onChangeMode={NOOP_ASYNC}
          onOpenKnowledgeWorkspace={NOOP}
        >
          <button type="button" data-testid="composer-plus-trigger">+</button>
        </KnowledgeMountPill>
      </I18nextProvider>,
    )
    expect(anchorHtml).toContain('data-testid="composer-plus-trigger"')
    expect(anchorHtml).not.toContain('data-testid="knowledge-mount-pill"')

    const emptyTray = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <ComposerContextTray mountedDatasets={[]} mentionedFiles={[]} quotes={[]} attachments={[]} onRemoveMentionedFile={NOOP} onRemoveQuote={NOOP} onRemoveAttachment={NOOP} />
      </I18nextProvider>,
    )
    expect(emptyTray).toBe("")

    const mountedTray = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <ComposerContextTray mountedDatasets={[{ id: "ds-1", name: "Architecture Docs" }]} mentionedFiles={[]} quotes={[]} attachments={[]} onOpenKnowledgeMount={NOOP} onRemoveKnowledgeDataset={NOOP} onRemoveMentionedFile={NOOP} onRemoveQuote={NOOP} onRemoveAttachment={NOOP} />
      </I18nextProvider>,
    )
    expect(mountedTray).toContain('data-testid="composer-mounted-dataset-ds-1"')
    expect(mountedTray).toContain("Architecture Docs")
  })

  test("g) Workspace/branch live in WorkbenchHeader while permission, mode, and context telemetry fuse inside FloatingComposerCard with zero hanging ComposerMetadataBar", () => {
    const appSrc = readFileSync(join(import.meta.dir, "../src/App.tsx"), "utf8")
    expect(appSrc).not.toContain("ComposerMetadataBar")
    expect(appSrc).toContain("workspaceSlot=")
    expect(appSrc).toContain("branchSlot=")
    expect(existsSync(join(import.meta.dir, "../src/components/workbench/ComposerMetadataBar.tsx"))).toBe(false)

    const registry = new UiSlotRegistry()
    const baseComposerProps = {
      client: STUB_CLIENT as any,
      daemon: { connected: true, handleDisablePlugin: NOOP } as any,
      session: {
        approvalMode: "safe",
        mode: "standard",
        planMode: false,
        busy: false,
        busyElapsedSec: 0,
        compacting: false,
        model: "claude-sonnet-4",
        protocol: "responses",
        reasoningEffort: "medium",
        config: null,
        activeModelMeta: null,
        modelCatalog: [],
        activeGoal: null,
        stats: { contextTokens: 1200, totalTokens: 1200, contextLimit: 128000 },
        mcpGateway: null,
        plugins: [],
        settings: null,
        autoCompactEnabled: true,
        autoCompactThresholdPercent: 85,
        refs: { promptHistoryStateRef: { current: { items: [], index: -1, draft: "" } } },
        set: { setActiveModelMeta: NOOP, setActiveGoal: NOOP, setModelCatalog: NOOP, setConfig: NOOP },
        applySnapshot: NOOP,
        flushAllStreamingToTurns: NOOP,
      } as any,
      actions: {
        modeSwitching: false,
        refreshingModelMeta: false,
        handleApprovalModeChange: NOOP_ASYNC,
        handleModeChange: NOOP_ASYNC,
        handleTogglePlanMode: NOOP_ASYNC,
        handleSetReasoning: NOOP_ASYNC,
        handleRefreshModelMeta: NOOP_ASYNC,
        handleUpdateAutoCompact: NOOP_ASYNC,
        handleCompact: NOOP_ASYNC,
        handleSaveGoal: NOOP_ASYNC,
        handleToggleGoalPause: NOOP_ASYNC,
        handleDeleteGoal: NOOP_ASYNC,
      } as any,
      composer: {
        input: "",
        inlineTokens: [],
        pastedTexts: [],
        selectedSkills: [],
        mentionedFiles: [],
        quotedSnippets: [],
        attachments: [],
        slashQuery: null,
        filteredSlashCmds: [],
        atToken: null,
        atFiles: [],
        atMcpResources: [],
        atLoading: false,
        hashMatch: null,
        hashDatasets: [],
        popupIndex: 0,
        hasComposerPayload: false,
        setInput: NOOP,
        setTextBeforeCaret: NOOP,
        setInlineTokens: NOOP,
        setPopupIndex: NOOP,
        setAtFiles: NOOP,
        setQuotedSnippets: NOOP,
        setSelectedSkills: NOOP,
        setMentionedFiles: NOOP,
        setPastedTexts: NOOP,
        setAttachments: NOOP,
        handleComposerPaste: NOOP,
        handleFilePick: NOOP_ASYNC,
        handleSend: NOOP_ASYNC,
        pickSlashCommand: NOOP,
        pickMentionedFile: NOOP,
        pickKnowledgeDataset: NOOP,
        setComposerText: NOOP,
      } as any,
      composerDrop: { composerContainerRef: { current: null }, isDragOverComposer: false, htmlDropProps: {} } as any,
      knowledge: { datasets: [], sessionMount: { sessionId: "sess-1", mountedDatasetIds: [], retrievalMode: "TOOL_AUTO" }, mountSaving: false, toggleDatasetMount: NOOP_ASYNC, setRetrievalMode: NOOP_ASYNC } as any,
      fileTabs: { handleOpenWorkspaceFileCb: NOOP } as any,
      conv: { handleOpenSideQuestion: NOOP } as any,
      isEmptyLanding: false,
      showTelemetryFooter: true,
      effectiveContextLimit: 128000,
      slotRevision: 1,
      composerRef: { current: null },
      effortMenuOpen: false,
      onEffortMenuOpenChange: NOOP,
      slotRegistry: registry,
      sharedSlotProps: {},
      goal: { active: null, editing: false, draft: "", onChangeDraft: NOOP, onStartEdit: NOOP, onCancelEdit: NOOP },
      onPreviewImage: NOOP,
      onOpenSecretVault: NOOP,
      onOpenRightDockFiles: NOOP,
      onOpenKnowledgeWorkspace: NOOP,
      onOpenModelsPage: NOOP,
      showToast: NOOP,
    }

    const countMatches = (html: string, id: string) => (html.match(new RegExp(`data-testid="${id}"`, "g")) ?? []).length
    for (const isMobile of [false, true]) {
      const html = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <TooltipProvider>
            <FloatingComposerCard {...baseComposerProps} isMobileViewport={isMobile} />
          </TooltipProvider>
        </I18nextProvider>,
      )
      expect(html).toContain('data-testid="floating-composer-card"')
      expect(html).not.toContain('data-testid="composer-execution-mode-toggle"')
      expect(countMatches(html, "composer-permission-trigger")).toBe(1)
      expect(countMatches(html, "composer-mode-trigger")).toBe(0)
      expect(countMatches(html, "context-window-trigger")).toBe(1)
      expect(html.includes('data-testid="composer-integrated-controls"')).toBe(isMobile)
    }
    expect(existsSync(join(import.meta.dir, "../src/components/workbench/ExecutionModeBar.tsx"))).toBe(false)
    const composerSrc = readFileSync(join(import.meta.dir, "../src/components/workbench/FloatingComposerCard.tsx"), "utf8")
    expect(composerSrc).not.toContain("ExecutionModeBar")
    expect(composerSrc).toContain("ResizeObserver")
  })

  test("h) LeftSidebar enforces at most one hoverable status signal per row and hides workspace dot only while expanded", async () => {
    const expandedWsHtml = renderToStaticMarkup(<I18nextProvider i18n={i18n}><WorkspaceAttentionIndicator fallbackRunning expanded /></I18nextProvider>)
    const collapsedWsHtml = renderToStaticMarkup(<I18nextProvider i18n={i18n}><WorkspaceAttentionIndicator fallbackRunning expanded={false} /></I18nextProvider>)
    expect(expandedWsHtml).toBe("")
    expect(collapsedWsHtml).toContain('data-workspace-attention="running"')
    await withResponsiveDom(1440, async ({ container, mount }) => {
      await mount(<MobileWorkbenchHarness />)
      expect(container.querySelector('[data-workspace-attention]')).toBeNull()
      const pendingBadge = container.querySelector('[data-testid="session-route-pending-sess-1"]')
      expect(pendingBadge?.textContent).toBe("●")
      expect(pendingBadge?.getAttribute("title")).toContain("1 项待决")
      expect(pendingBadge?.getAttribute("title")).not.toContain("·")
      expect(pendingBadge?.className ?? "").not.toContain("group-hover:hidden")
      expect(container.querySelector('[data-testid="session-route-running-sess-1"]')).toBeNull()
      const activeRow = container.querySelector('[data-active="true"]')
      expect(activeRow!.querySelectorAll('[data-session-route], [data-attention-level]')).toHaveLength(1)
    })
  })
})

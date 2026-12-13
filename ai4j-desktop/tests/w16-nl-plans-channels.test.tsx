import { afterEach, describe, expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import { resolve } from "node:path"
import React, { act } from "react"
import { createRoot } from "react-dom/client"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import {
  createScheduleAutomationClientFromDaemon,
  SCHEDULE_AUTOMATION_ERROR_CODES,
  ScheduleAutomationClient,
} from "../src/api/scheduleAutomationClient"
import type {
  CrossChannelEscalationRecord,
  DailyDigestReport,
  ScheduleDryRunPreview,
  SchedulePlanProposal,
} from "../src/api/scheduleTypes"
import { CrossChannelEscalationPanel, ScheduleLifecycleDialogBody } from "../src/components/control-plane/CrossChannelEscalationPanel"
import { HarnessSystemTab } from "../src/components/control-plane/HarnessSystemTabs"
import { ScheduleProposalCard } from "../src/components/control-plane/ScheduleProposalCard"
import { PluginsView } from "../src/components/PluginsView"
import i18n from "../src/i18n"
import { scheduleSystemEn, scheduleSystemZh } from "../src/i18n/locales/viewsSchedules"

const SRC_ROOT = resolve(import.meta.dir, "../src")

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json" },
  })
}

const SAMPLE_PROPOSAL_UNASSIGNED: SchedulePlanProposal = {
  proposalId: "prop_order_01",
  name: "订单服务 定时只读巡检 (每天 02:00)",
  originalIntent: "每天凌晨两点检查订单服务，失败时告诉我",
  projectId: "order-service",
  timeZone: "Asia/Taipei",
  cronExpression: "0 2 * * *",
  cadenceSummary: "每天 02:00",
  firstRunAt: "2026-04-19T02:00:00+08:00",
  firstRunAtEpochMs: 1776535200000,
  nextRuns: ["2026-04-19T02:00:00+08:00", "2026-04-20T02:00:00+08:00"],
  mode: "DETECT",
  allowedOperations: ["RUN_SPECIFIED_TESTS", "READ_LOGS"],
  writeCapable: false,
  assignedHostId: "UNASSIGNED_HOST",
  canRun: false,
  hostWarning: "未分配可用宿主，保存后暂不会自动运行",
  maxRunsPerDay: 12,
  maxDurationSeconds: 300,
  maxConcurrency: 1,
  notifyTargets: ["desktop"],
  stopConditions: ["STOP_ON_3_CONSECUTIVE_FAILURES", "HOLD_UNTIL_HOST_ASSIGNED"],
  checkCommand: "inspect --readonly --project order-service --logs",
}

const SAMPLE_DRY_RUN: ScheduleDryRunPreview = {
  dryRun: true,
  sideEffectsPerformed: false,
  scheduleName: SAMPLE_PROPOSAL_UNASSIGNED.name,
  projectId: "order-service",
  timeZone: "Asia/Taipei",
  cronExpression: "0 2 * * *",
  readOnlyBoundary: true,
  writeCapable: false,
  allowedOperations: ["RUN_SPECIFIED_TESTS", "READ_LOGS"],
  assignedHostId: "UNASSIGNED_HOST",
  hostReady: false,
  hostWarning: "未分配可用宿主，保存后暂不会自动运行",
  nextTriggers: ["2026-04-19T02:00:00+08:00", "2026-04-20T02:00:00+08:00"],
  simulatedSteps: [
    "[1/4] 校验只读权限边界：RUN_SPECIFIED_TESTS, READ_LOGS（禁止写入与修改）",
    "[2/4] 检查目标宿主状态：未分配可用宿主（UNASSIGNED_HOST）",
    "[3/4] 模拟检查目标：inspect --readonly --project order-service --logs（不执行真实命令、不修改工作区）",
  ],
  maxRunsPerDay: 12,
  maxDurationSeconds: 300,
}

const SAMPLE_ESCALATION: CrossChannelEscalationRecord = {
  escalationId: "esc-order-409",
  version: 1,
  status: "PENDING",
  title: "订单服务夜间巡检失败",
  summary: "检测到连接池耗尽，是否仅批准本次修复并在次日自动恢复只读？",
  scheduleId: "sched-orders",
  runId: "run-failed-1",
  overrideScope: "ONE_SHOT_FIX",
  createdAtEpochMs: 1776535200000,
  activeChannels: ["desktop", "feishu", "dingtalk", "telegram"],
  deepLink: "ai4j://harness/escalations/esc-order-409",
}

const SAMPLE_DIGEST: DailyDigestReport = {
  ok: true,
  dateKey: "2026-04-18",
  timeZone: "Asia/Shanghai",
  quietNow: true,
  deferredDuringQuietHours: true,
  bypassedForCritical: false,
  silentRoutinePassCount: 5,
  rawEventCount: 3,
  deduplicatedEntryCount: 1,
  entries: [
    {
      dedupeKey: "2026-04-18|ANOMALY|sched-orders",
      category: "ANOMALY",
      entityId: "sched-orders",
      title: "订单服务夜间巡检失败",
      latestSummary: "重试 2 次仍超时",
      deepLink: "ai4j://harness/schedules/sched-orders",
      occurrenceCount: 2,
      critical: false,
      latestOccurredAtEpochMs: 1776535200000,
    },
  ],
}

const origDomGlobals = {
  window: globalThis.window,
  document: globalThis.document,
  Element: globalThis.Element,
  HTMLElement: globalThis.HTMLElement,
  HTMLIFrameElement: globalThis.HTMLIFrameElement,
  Node: globalThis.Node,
  getComputedStyle: globalThis.getComputedStyle,
  IS_REACT_ACT_ENVIRONMENT: (globalThis as Record<string, unknown>).IS_REACT_ACT_ENVIRONMENT,
}

afterEach(() => {
  Object.assign(globalThis, origDomGlobals)
})

function installMinimalDom() {
  const docListeners = new Map<string, Set<(ev: unknown) => void>>()
  const makeNode = (nodeType: number, nodeName: string, ownerDocument: Record<string, unknown>, ns?: string) => {
    const attrs = new Map<string, string>()
    const listeners = new Map<string, Set<(ev: unknown) => void>>()
    const node: Record<string, unknown> = {
      nodeType,
      nodeName,
      tagName: nodeType === 1 ? nodeName : undefined,
      namespaceURI: ns,
      ownerDocument,
      parentNode: null,
      get parentElement() {
        const p = this.parentNode as Record<string, unknown> | null
        return p && p.nodeType === 1 ? p : null
      },
      childNodes: [] as Record<string, unknown>[],
      get children() {
        return (this.childNodes as Record<string, unknown>[]).filter((c) => c.nodeType === 1)
      },
      style: {
        setProperty(p: string, v: string) { (this as Record<string, unknown>)[p] = v },
        removeProperty(p: string) { delete (this as Record<string, unknown>)[p] },
      },
      get className() { return attrs.get("class") ?? "" },
      set className(v: string) { attrs.set("class", String(v)) },
      get firstChild() { return (this.childNodes as Record<string, unknown>[])[0] ?? null },
      get lastChild() {
        const kids = this.childNodes as Record<string, unknown>[]
        return kids[kids.length - 1] ?? null
      },
      get nextSibling() {
        const p = this.parentNode as { childNodes: unknown[] } | null
        if (!p) return null
        const idx = p.childNodes.indexOf(this)
        return idx >= 0 && idx + 1 < p.childNodes.length ? p.childNodes[idx + 1] : null
      },
      get textContent(): string {
        if (this.nodeType === 3) return String(this.nodeValue ?? "")
        return (this.childNodes as { textContent: string }[]).map((c) => c.textContent).join("")
      },
      set textContent(v: string) {
        this.childNodes = []
        if (v) (this.appendChild as (c: unknown) => unknown)((ownerDocument.createTextNode as (t: string) => unknown)(String(v)))
      },
      appendChild(child: Record<string, unknown>) {
        if (child.parentNode) (child.parentNode as { removeChild: (c: unknown) => void }).removeChild(child)
        child.parentNode = this
        ;(this.childNodes as Record<string, unknown>[]).push(child)
        return child
      },
      insertBefore(child: Record<string, unknown>, ref: Record<string, unknown> | null) {
        if (!ref) return (this.appendChild as (c: unknown) => unknown)(child)
        if (child.parentNode) (child.parentNode as { removeChild: (c: unknown) => void }).removeChild(child)
        const kids = this.childNodes as Record<string, unknown>[]
        const idx = kids.indexOf(ref)
        child.parentNode = this
        if (idx < 0) kids.push(child)
        else kids.splice(idx, 0, child)
        return child
      },
      insertAdjacentElement(position: string, el: Record<string, unknown>) {
        if (position === "afterbegin") {
          return (this.insertBefore as (c: unknown, r: unknown) => unknown)(el, (this.firstChild as unknown) ?? null)
        }
        return (this.appendChild as (c: unknown) => unknown)(el)
      },
      removeChild(child: Record<string, unknown>) {
        const kids = this.childNodes as Record<string, unknown>[]
        const idx = kids.indexOf(child)
        if (idx >= 0) kids.splice(idx, 1)
        child.parentNode = null
        return child
      },
      remove() {
        const p = this.parentNode as { removeChild: (c: unknown) => void } | null
        if (p) p.removeChild(this)
      },
      contains(other: Record<string, unknown> | null): boolean {
        if (!other) return false
        if (other === this) return true
        return (this.childNodes as { contains: (o: unknown) => boolean }[]).some((c) => c.contains(other))
      },
      setAttribute(name: string, val: string) {
        attrs.set(name, String(val))
        if (name === "disabled") this.disabled = true
      },
      setAttributeNS(_ns: string | null, name: string, val: string) { attrs.set(name, String(val)) },
      getAttribute(name: string) { return attrs.has(name) ? attrs.get(name)! : null },
      removeAttribute(name: string) {
        attrs.delete(name)
        if (name === "disabled") this.disabled = false
      },
      hasAttribute(name: string) { return attrs.has(name) },
      addEventListener(type: string, fn: (ev: unknown) => void) {
        let set = listeners.get(type)
        if (!set) { set = new Set(); listeners.set(type, set) }
        set.add(fn)
      },
      removeEventListener(type: string, fn: (ev: unknown) => void) { listeners.get(type)?.delete(fn) },
      dispatchEvent(ev: Record<string, unknown>) {
        ev.target = ev.target ?? this
        let cur: Record<string, unknown> | null = this
        while (cur) {
          ev.currentTarget = cur
          const curListeners = cur === ownerDocument
            ? docListeners.get(String(ev.type))
            : (cur._listeners as Map<string, Set<(e: unknown) => void>> | undefined)?.get(String(ev.type))
          if (curListeners) {
            for (const fn of Array.from(curListeners)) fn(ev)
          }
          if (!ev.bubbles) break
          cur = (cur.parentNode as Record<string, unknown> | null) ?? (cur === ownerDocument ? null : ownerDocument)
        }
        return true
      },
      _listeners: listeners,
      focus() { ownerDocument.activeElement = this },
      blur() { if (ownerDocument.activeElement === this) ownerDocument.activeElement = null },
      getBoundingClientRect() { return { top: 0, left: 0, right: 0, bottom: 0, width: 0, height: 0, x: 0, y: 0, toJSON() {} } },
      click() {
        if (this.disabled) return
        ;(this.dispatchEvent as (e: Record<string, unknown>) => boolean)({
          type: "click",
          bubbles: true,
          cancelable: true,
          preventDefault() {},
          stopPropagation() {},
        })
      },
      querySelectorAll(selector: string) {
        const m = selector.match(/^\[data-testid="([^"]+)"\]$/)
        const matches: Record<string, unknown>[] = []
        const walk = (n: Record<string, unknown>) => {
          if (n.nodeType === 1 && m && (n.getAttribute as (k: string) => string | null)("data-testid") === m[1]) {
            matches.push(n)
          }
          for (const c of (n.childNodes as Record<string, unknown>[])) walk(c)
        }
        walk(this)
        return matches
      },
      querySelector(selector: string) {
        return (this.querySelectorAll as (s: string) => Record<string, unknown>[])(selector)[0] ?? null
      },
    }
    return node
  }
  const doc: Record<string, unknown> = {
    nodeType: 9,
    nodeName: "#document",
    activeElement: null,
    createElement(tag: string) { return makeNode(1, tag.toUpperCase(), doc, "http://www.w3.org/1999/xhtml") },
    createElementNS(ns: string, tag: string) { return makeNode(1, tag, doc, ns) },
    createTextNode(text: string) { const n = makeNode(3, "#text", doc); n.nodeValue = String(text); return n },
    createComment(text: string) { const n = makeNode(8, "#comment", doc); n.nodeValue = String(text); return n },
    createTreeWalker(rootNode: Record<string, unknown>) {
      const nodes: Record<string, unknown>[] = []
      const walk = (n: Record<string, unknown>) => {
        for (const c of (n.childNodes as Record<string, unknown>[])) {
          if (c.nodeType === 1) nodes.push(c)
          walk(c)
        }
      }
      walk(rootNode)
      let idx = -1
      return {
        currentNode: rootNode,
        nextNode() { idx += 1; if (idx >= nodes.length) return null; this.currentNode = nodes[idx]; return this.currentNode },
      }
    },
    addEventListener(type: string, fn: (ev: unknown) => void) {
      let set = docListeners.get(type)
      if (!set) { set = new Set(); docListeners.set(type, set) }
      set.add(fn)
    },
    removeEventListener(type: string, fn: (ev: unknown) => void) { docListeners.get(type)?.delete(fn) },
  }
  const html = makeNode(1, "HTML", doc)
  const head = makeNode(1, "HEAD", doc)
  const body = makeNode(1, "BODY", doc)
  ;(html.appendChild as (c: unknown) => void)(head)
  ;(html.appendChild as (c: unknown) => void)(body)
  doc.documentElement = html
  doc.head = head
  doc.body = body
  doc.querySelector = body.querySelector
  doc.querySelectorAll = body.querySelectorAll
  const win: Record<string, unknown> = {
    document: doc,
    Node: { ELEMENT_NODE: 1, TEXT_NODE: 3 },
    Element: Object,
    HTMLElement: Object,
    SVGElement: Object,
    HTMLIFrameElement: class {},
    HTMLInputElement: class {},
    HTMLButtonElement: class {},
    HTMLSelectElement: class {},
    DocumentFragment: class {},
    Event: class { type: string; constructor(type: string) { this.type = type } },
    CustomEvent: class { type: string; detail: unknown; constructor(type: string, init?: { detail?: unknown }) { this.type = type; this.detail = init?.detail } },
    MouseEvent: class { type: string; constructor(type: string) { this.type = type } },
    PointerEvent: class { type: string; constructor(type: string) { this.type = type } },
    KeyboardEvent: class { type: string; constructor(type: string) { this.type = type } },
    addEventListener() {},
    removeEventListener() {},
    getComputedStyle: () => ({ getPropertyValue: () => "", pointerEvents: "auto" }),
    requestAnimationFrame: (cb: () => void) => setTimeout(cb, 0),
    cancelAnimationFrame: (id: ReturnType<typeof setTimeout>) => clearTimeout(id),
  }
  doc.defaultView = win
  Object.assign(globalThis, {
    window: win,
    document: doc,
    Element: win.Element,
    HTMLElement: win.HTMLElement,
    HTMLIFrameElement: win.HTMLIFrameElement,
    Node: win.Node,
    getComputedStyle: win.getComputedStyle,
    IS_REACT_ACT_ENVIRONMENT: true,
  })
  return { doc, win, body }
}

function setReactInputValue(el: Record<string, unknown>, value: string) {
  el.value = value
  const reactPropsKey = Object.keys(el).find((k) => k.startsWith("__reactProps$"))
  const props = reactPropsKey ? (el[reactPropsKey] as { onChange?: (e: { target: { value: string } }) => void }) : undefined
  props?.onChange?.({ target: { value } })
}

describe("W16 Natural-Language Schedule Plans, Dry-Run & Cross-Channel Approvals", () => {
  test("viewsSchedules i18n keys maintain 1:1 parity with zero D22 monetary violations or hype exclamation marks", () => {
    expect(Object.keys(scheduleSystemZh).sort()).toEqual(Object.keys(scheduleSystemEn).sort())
    const d22Forbidden = /(?:\$|¥|USD|CNY|元\/次|%|ETA)/
    for (const [key, zhVal] of Object.entries(scheduleSystemZh)) {
      const enVal = scheduleSystemEn[key as keyof typeof scheduleSystemEn]
      expect(zhVal.trim().length, `zh:${key}`).toBeGreaterThan(0)
      expect(enVal.trim().length, `en:${key}`).toBeGreaterThan(0)
      expect(d22Forbidden.test(zhVal), `D22 violation in zh:${key}`).toBe(false)
      expect(d22Forbidden.test(enVal), `D22 violation in en:${key}`).toBe(false)
      expect(zhVal.includes("!") || zhVal.includes("！"), `exclamation in zh:${key}`).toBe(false)
    }
  })

  test("ScheduleAutomationClient invokes all 6 /harness/* routes and surfaces 409 ESCALATION_ALREADY_RESOLVED", async () => {
    const calledPaths: string[] = []
    const client = new ScheduleAutomationClient({
      baseUrl: "http://127.0.0.1:49999",
      fetchImpl: (async (input: RequestInfo | URL) => {
        const url = new URL(String(input))
        calledPaths.push(url.pathname)
        if (url.pathname === "/harness/schedule/propose") {
          return jsonResponse({ ok: true, proposal: SAMPLE_PROPOSAL_UNASSIGNED })
        }
        if (url.pathname === "/harness/schedule/dry-run") {
          return jsonResponse({ ok: true, preview: SAMPLE_DRY_RUN })
        }
        if (url.pathname === "/harness/schedule/override-once") {
          return jsonResponse({ ok: true, baselineMutated: false, baselineWriteCapable: false, override: { overrideId: "ovr_1" } })
        }
        if (url.pathname === "/harness/escalation/resolve-cross-channel") {
          return jsonResponse({
            ok: false,
            status: 409,
            errorCode: SCHEDULE_AUTOMATION_ERROR_CODES.ESCALATION_ALREADY_RESOLVED,
            localizedMessageZh: "已由飞书处理，当前卡片已失效",
            localizedMessageEn: "Already resolved via Feishu; this card is invalidated",
            invalidations: [],
          })
        }
        if (url.pathname === "/harness/digest/daily") {
          return jsonResponse(SAMPLE_DIGEST)
        }
        if (url.pathname === "/harness/schedule/delete-or-pause") {
          return jsonResponse({
            ok: true,
            result: {
              scheduleId: "sched-orders",
              action: "PAUSE_FUTURE_TRIGGERS",
              keepHistory: true,
              futureTriggersEnabled: false,
              activeRunCancelled: false,
              deleted: false,
              impactZh: "已暂停未来定时触发，历史运行记录与证据已完整保留。",
              impactEn: "Future triggers paused; historical runs preserved.",
              updatedAtEpochMs: Date.now(),
            },
          })
        }
        return jsonResponse({ error: "not found" }, 404)
      }) as typeof fetch,
    })

    const prop = await client.proposeSchedule({ intent: "每天凌晨两点检查订单服务，失败时告诉我", timeZone: "Asia/Taipei" })
    expect(prop.proposal.assignedHostId).toBe("UNASSIGNED_HOST")

    const dry = await client.dryRunSchedule({ name: prop.proposal.name, timeZone: "Asia/Taipei" })
    expect(dry.preview.sideEffectsPerformed).toBe(false)

    const ovr = await client.grantOneShotOverride({ scheduleId: "sched-orders" })
    expect(ovr.baselineMutated).toBe(false)

    const conflict = await client.resolveCrossChannelEscalation({
      escalationId: "esc-order-409",
      expectedVersion: 1,
      action: "approve_once",
    })
    expect(conflict.status).toBe(409)
    expect(conflict.errorCode).toBe("ESCALATION_ALREADY_RESOLVED")

    const dig = await client.fetchDailyDigest({ dateKey: "2026-04-18" })
    expect(dig.silentRoutinePassCount).toBe(5)
    expect(dig.deduplicatedEntryCount).toBe(1)

    const paused = await client.deleteOrPauseSchedule({ scheduleId: "sched-orders", action: "PAUSE_FUTURE_TRIGGERS" })
    expect(paused.result.keepHistory).toBe(true)

    expect(calledPaths).toEqual([
      "/harness/schedule/propose",
      "/harness/schedule/dry-run",
      "/harness/schedule/override-once",
      "/harness/escalation/resolve-cross-channel",
      "/harness/digest/daily",
      "/harness/schedule/delete-or-pause",
    ])
  })

  test("ScheduleProposalCard displays UNASSIGNED_HOST amber warning, runs Dry-Run preview, and preserves edits across parent re-renders", async () => {
    await i18n.changeLanguage("zh-CN")
    const dom = installMinimalDom()
    const host = (dom.doc.createElement as (t: string) => unknown)("div") as HTMLElement
    ;(dom.body.appendChild as (c: unknown) => void)(host)
    const root = createRoot(host)

    const mockClient = new ScheduleAutomationClient({
      baseUrl: "http://127.0.0.1:49999",
      fetchImpl: (async (input: RequestInfo | URL) => {
        const url = new URL(String(input))
        if (url.pathname === "/harness/schedule/dry-run") {
          return jsonResponse({ ok: true, preview: SAMPLE_DRY_RUN })
        }
        return jsonResponse({ ok: true, proposal: SAMPLE_PROPOSAL_UNASSIGNED })
      }) as typeof fetch,
    })

    try {
      await act(async () => {
        root.render(
          <I18nextProvider i18n={i18n}>
            <ScheduleProposalCard
              automationClient={mockClient}
              initialIntent="每天凌晨两点检查订单服务，失败时告诉我"
              initialProposal={SAMPLE_PROPOSAL_UNASSIGNED}
              availableHostIds={[]}
            />
          </I18nextProvider>,
        )
      })

      const q = (sel: string) => (dom.body.querySelector as (s: string) => Record<string, unknown> | null)(sel)
      expect(String(q('[data-testid="schedule-unassigned-host-warning"]')?.textContent ?? "")).toContain("未分配可用宿主，保存后暂不会自动运行")

      const quotaText = String(q('[data-testid="schedule-proposal-quotas"]')?.textContent ?? "")
      expect(quotaText).toContain("12")
      expect(quotaText).toContain("300")
      expect(quotaText).not.toMatch(/\$|¥|%|ETA/)

      await act(async () => {
        ;(q('[data-testid="schedule-dry-run-btn"]') as { click: () => void }).click()
      })
      expect(String(q('[data-testid="schedule-dry-run-preview"]')?.textContent ?? "")).toContain("不执行真实命令、不修改工作区")

      await act(async () => {
        ;(q('[data-testid="schedule-proposal-modify-btn"]') as { click: () => void }).click()
      })
      const cronInput = q('[data-testid="schedule-edit-cron"]')!
      expect(cronInput).not.toBeNull()
      await act(async () => {
        setReactInputValue(cronInput, "15 3 * * *")
      })

      // Parent re-render with fresh inline arrays & cloned proposal must NOT reset open edits
      await act(async () => {
        root.render(
          <I18nextProvider i18n={i18n}>
            <ScheduleProposalCard
              automationClient={mockClient}
              initialIntent="每天凌晨两点检查订单服务，失败时告诉我"
              initialProposal={{ ...SAMPLE_PROPOSAL_UNASSIGNED }}
              availableHostIds={["edge-new-1"]}
            />
          </I18nextProvider>,
        )
      })
      expect(q('[data-testid="schedule-edit-cron"]')?.value).toBe("15 3 * * *")
    } finally {
      await act(async () => { root.unmount() })
    }
  })

  test("CrossChannelEscalationPanel shows stale-card invalidation on 409, renders deduplicated digest, and exposes 3-way Radix lifecycle dialog", async () => {
    await i18n.changeLanguage("zh-CN")
    const dom = installMinimalDom()
    const host = (dom.doc.createElement as (t: string) => unknown)("div") as HTMLElement
    ;(dom.body.appendChild as (c: unknown) => void)(host)
    const root = createRoot(host)

    let capturedAction = ""
    let capturedDeepLink = ""
    const mockClient = new ScheduleAutomationClient({
      baseUrl: "http://127.0.0.1:49999",
      fetchImpl: (async (input: RequestInfo | URL, init?: RequestInit) => {
        const url = new URL(String(input))
        if (url.pathname === "/harness/escalation/resolve-cross-channel") {
          return jsonResponse({
            ok: false,
            status: 409,
            errorCode: "ESCALATION_ALREADY_RESOLVED",
            localizedMessageZh: "已由飞书处理，当前卡片已失效",
            localizedMessageEn: "Already resolved via Feishu; this card is invalidated",
            escalation: { ...SAMPLE_ESCALATION, version: 2, status: "APPROVED", resolvedChannel: "feishu", resolvedBy: "alice" },
            invalidations: [],
          })
        }
        if (url.pathname === "/harness/schedule/delete-or-pause") {
          const parsed = JSON.parse(String(init?.body || "{}")) as { action: string }
          capturedAction = parsed.action
          return jsonResponse({
            ok: true,
            result: {
              scheduleId: "sched-orders",
              action: parsed.action,
              keepHistory: parsed.action === "PAUSE_FUTURE_TRIGGERS",
              futureTriggersEnabled: parsed.action === "STOP_CURRENT_RUN",
              activeRunCancelled: parsed.action !== "PAUSE_FUTURE_TRIGGERS",
              deleted: parsed.action === "DELETE_SCHEDULE",
              impactZh: "已暂停未来定时触发，历史运行记录与证据已完整保留。",
              impactEn: "Future triggers paused; history preserved.",
              updatedAtEpochMs: Date.now(),
            },
          })
        }
        return jsonResponse({ ok: true })
      }) as typeof fetch,
    })

    try {
      await act(async () => {
        root.render(
          <I18nextProvider i18n={i18n}>
            <CrossChannelEscalationPanel
              automationClient={mockClient}
              initialEscalations={[SAMPLE_ESCALATION]}
              initialDigest={SAMPLE_DIGEST}
              schedules={[{ scheduleId: "sched-orders", name: "订单服务夜间巡检", enabled: true }]}
              onOpenDeepLink={(link) => { capturedDeepLink = link }}
            />
          </I18nextProvider>,
        )
      })

      const q = (sel: string) => (dom.body.querySelector as (s: string) => Record<string, unknown> | null)(sel)
      const bodyText = String(dom.body.textContent ?? "")
      expect(bodyText).toContain("飞书")
      expect(bodyText).toContain("钉钉")
      expect(bodyText).toContain("Telegram")
      expect(bodyText).toContain("v1")
      expect(bodyText).toContain("仅批准本次修复（次日恢复只读）")
      expect(String(q('[data-testid="cross-channel-quiet-hours"]')?.textContent ?? "")).toContain("静音时段生效中")

      await act(async () => {
        ;(q('[data-testid="digest-deeplink-sched-orders"]') as { click: () => void }).click()
      })
      expect(capturedDeepLink).toBe("ai4j://harness/schedules/sched-orders")

      // Clicking approve gets 409 stale-card invalidation and locks action buttons
      await act(async () => {
        ;(q('[data-testid="escalation-approve-once-btn"]') as { click: () => void }).click()
      })
      expect(String(q('[data-testid="escalation-stale-banner"]')?.textContent ?? "")).toContain("已由飞书处理，当前卡片已失效")
      expect(Boolean(q('[data-testid="escalation-approve-once-btn"]')?.disabled)).toBe(true)

      // Verify 3-way Radix lifecycle confirmation dialog body separates Pause / Stop / Delete with explicit impact statements
      const panelSrc = readFileSync(resolve(SRC_ROOT, "components/control-plane/CrossChannelEscalationPanel.tsx"), "utf8")
      expect(panelSrc).toContain("<Dialog open={Boolean(lifecycleTarget)}")
      expect(panelSrc).toContain('data-testid="schedule-lifecycle-dialog"')
      expect(q('[data-testid="schedule-lifecycle-open-sched-orders"]')).not.toBeNull()

      let selectedLifecycle: "PAUSE_FUTURE_TRIGGERS" | "STOP_CURRENT_RUN" | "DELETE_SCHEDULE" = "PAUSE_FUTURE_TRIGGERS"
      let confirmed = false
      const dialogHost = (dom.doc.createElement as (t: string) => unknown)("div") as HTMLElement
      ;(dom.body.appendChild as (c: unknown) => void)(dialogHost)
      const dialogRoot = createRoot(dialogHost)
      try {
        await act(async () => {
          dialogRoot.render(
            <I18nextProvider i18n={i18n}>
              <ScheduleLifecycleDialogBody
                selectedAction={selectedLifecycle}
                onSelectAction={(a) => { selectedLifecycle = a }}
                onCancel={() => {}}
                onConfirm={() => {
                  confirmed = true
                  capturedAction = selectedLifecycle
                }}
              />
            </I18nextProvider>,
          )
        })
        const dialogText = String((dialogHost as unknown as { textContent: string }).textContent ?? "")
        expect(dialogText).toContain("暂停未来触发（保留历史记录）")
        expect(dialogText).toContain("停止当前运行")
        expect(dialogText).toContain("删除计划")
        await act(async () => {
          ;(q('[data-testid="schedule-lifecycle-confirm-btn"]') as { click: () => void }).click()
        })
        expect(confirmed).toBe(true)
        expect(capturedAction).toBe("PAUSE_FUTURE_TRIGGERS")
      } finally {
        await act(async () => { dialogRoot.unmount() })
      }
    } finally {
      await act(async () => { root.unmount() })
    }
  })

  test("Live-mount & Unslop craft checks: mounted in PluginsView (automation), HarnessSystemTab, and CreateScheduleModal with zero Sparkles or transition-all", () => {
    const pluginsHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <PluginsView
          plugins={[]}
          marketplace={[]}
          pluginsDir="/tmp/plugins"
          initialTab="automation"
          harnessOverview={{
            scopeKey: "order-service",
            ledgerBackend: "builtin",
            closeoutSettings: { profile: "standard" },
            schedules: [{ scheduleId: "s1", name: "订单夜间检查", mode: "DETECT", cronExpression: "0 2 * * *", enabled: true }],
            ambient: { enabled: true, quietNow: false, channels: [] },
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
          }}
          onToggle={async () => {}}
          onInstall={async () => {}}
          onUpdate={async () => {}}
          onRemove={async () => {}}
          onReload={async () => {}}
          onEnterCreatorMode={() => {}}
        />
      </I18nextProvider>,
    )
    expect(pluginsHtml).toContain('data-testid="schedule-nl-planner"')
    expect(pluginsHtml).toContain('data-testid="cross-channel-escalation-panel"')

    const systemHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <HarnessSystemTab
          ctx={{
            overview: {
              scopeKey: "order-service",
              ledgerBackend: "builtin",
              closeoutSettings: { profile: "standard" },
              schedules: [],
              ambient: { enabled: true, quietNow: true, channels: [] },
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
            client: {} as never,
            busyAction: null,
            runAction: async () => {},
            onSwitchNode: () => {},
            onOpenNodeModal: () => {},
            onSwitchToHarnessChat: () => {},
          }}
        />
      </I18nextProvider>,
    )
    expect(systemHtml).toContain('data-testid="cross-channel-escalation-panel"')

    const modalSrc = readFileSync(resolve(SRC_ROOT, "components/control-plane/CreateScheduleModal.tsx"), "utf8")
    expect(modalSrc).toContain("ScheduleProposalCard")

    for (const rel of [
      "components/control-plane/ScheduleProposalCard.tsx",
      "components/control-plane/CrossChannelEscalationPanel.tsx",
      "components/control-plane/CreateScheduleModal.tsx",
    ]) {
      const src = readFileSync(resolve(SRC_ROOT, rel), "utf8")
      expect(src, `${rel} must not use Sparkles`).not.toContain("Sparkles")
      expect(src, `${rel} must not use transition-all`).not.toContain("transition-all")
      expect(src, `${rel} must not use console.log`).not.toContain("console.log(")
      expect(src, `${rel} must stay on 4-step type scale (no text-[13px])`).not.toContain("text-[13px]")
    }

    const panelSrc = readFileSync(resolve(SRC_ROOT, "components/control-plane/CrossChannelEscalationPanel.tsx"), "utf8")
    expect(panelSrc).toContain("bg-[var(--radix-red-solid)] text-white")
    const pluginsSrc = readFileSync(resolve(SRC_ROOT, "components/PluginsView.tsx"), "utf8")
    expect(pluginsSrc).toContain("CreateScheduleModal")
    expect(pluginsSrc).toContain("createScheduleAutomationClientFromDaemon")
  })

  test("F-03 live hydration: CrossChannelEscalationPanel mounts without pre-seeded props, fetches live escalations & daily digest, and always shows refresh CTA", async () => {
    await i18n.changeLanguage("zh-CN")
    const dom = installMinimalDom()
    const host = (dom.doc.createElement as (t: string) => unknown)("div") as HTMLElement
    ;(dom.body.appendChild as (c: unknown) => void)(host)
    const root = createRoot(host)

    const fetched: string[] = []
    const liveClient = new ScheduleAutomationClient({
      baseUrl: "http://127.0.0.1:49999",
      fetchImpl: (async (input: RequestInfo | URL, init?: RequestInit) => {
        const url = new URL(String(input))
        fetched.push(url.pathname)
        if (url.pathname === "/harness/escalation/resolve-cross-channel") {
          const parsed = JSON.parse(String(init?.body || "{}")) as { op?: string }
          if (parsed.op === "list") {
            return jsonResponse({ ok: true, escalations: [SAMPLE_ESCALATION] })
          }
        }
        if (url.pathname === "/harness/digest/daily") {
          return jsonResponse(SAMPLE_DIGEST)
        }
        return jsonResponse({ ok: true })
      }) as typeof fetch,
    })

    // Also verify createScheduleAutomationClientFromDaemon derives baseUrl + token + workspace
    const derived = createScheduleAutomationClientFromDaemon({
      getTarget: () => ({ baseUrl: "http://127.0.0.1:41234", isLocal: false }),
      getAuthToken: () => "tok-live-123",
      getWorkspace: () => "ws-alpha",
    })
    expect(derived).toBeInstanceOf(ScheduleAutomationClient)

    try {
      await act(async () => {
        root.render(
          <I18nextProvider i18n={i18n}>
            <CrossChannelEscalationPanel automationClient={liveClient} />
          </I18nextProvider>,
        )
      })
      // Flush microtasks for useEffect fetch resolution
      await act(async () => {
        await new Promise((r) => setTimeout(r, 15))
      })

      expect(fetched).toContain("/harness/escalation/resolve-cross-channel")
      expect(fetched).toContain("/harness/digest/daily")
      const text = String(dom.body.textContent ?? "")
      expect(text).toContain("订单服务夜间巡检失败")
      expect(text).toContain("重试 2 次仍超时")
      expect(text).toContain("单次修复授权（次日恢复只读）")
      expect(text).toContain("运行异常")
      expect((dom.body.querySelector as (s: string) => unknown)('[data-testid="daily-digest-refresh-btn"]')).not.toBeNull()
    } finally {
      await act(async () => { root.unmount() })
    }
  })
})

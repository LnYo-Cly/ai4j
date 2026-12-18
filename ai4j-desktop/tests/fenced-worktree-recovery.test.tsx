import { afterEach, describe, expect, mock, test } from "bun:test"
import React, { act } from "react"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"

mock.module("@radix-ui/react-use-layout-effect", () => ({
  useLayoutEffect: React.useEffect,
}))

import { HttpStatusError, type HttpTransport } from "../src/api/http"
import { FencedWorktreeRecoveryBanner } from "../src/components/workbench/FencedWorktreeRecoveryBanner"
import { SyncConflictCard } from "../src/components/workbench/SyncConflictCard"
import i18n from "../src/i18n"
import { createFencedDraftClient, type FencedDraftClient } from "../src/lib/fencedDraftClient"
import type { AsyncSyncConflictItem } from "../src/lib/workbenchOverview"
import { installTestDom, type FakeNode } from "./helpers/minimalDom"

const cleanups: Array<() => Promise<void> | void> = []
const defaultLang = i18n.language

afterEach(async () => {
  while (cleanups.length > 0) {
    const fn = cleanups.pop()
    if (fn) await fn()
  }
  if (i18n.language !== defaultLang) await i18n.changeLanguage(defaultLang)
})

function getReactProps(node: FakeNode): Record<string, unknown> {
  const key = Object.keys(node).find((k) => k.startsWith("__reactProps$"))
  return key ? ((node as unknown as Record<string, unknown>)[key] as Record<string, unknown>) : {}
}

async function clickNode(node: FakeNode | null) {
  expect(node).not.toBeNull()
  await act(async () => {
    const props = getReactProps(node!)
    if (typeof props.onClick === "function") {
      ;(props.onClick as (ev: unknown) => void)({ preventDefault() {}, stopPropagation() {}, target: node, currentTarget: node })
    } else {
      node!.click()
    }
  })
}

async function flushEffects(ticks = 5) {
  for (let i = 0; i < ticks; i++) {
    await act(async () => {
      await Promise.resolve()
      await new Promise<void>((r) => (typeof setImmediate === "function" ? setImmediate(r) : setTimeout(r, 0)))
    })
  }
}

const FENCED_CONFLICT: AsyncSyncConflictItem = {
  id: "conflict-fenced-1",
  code: "EPOCH_FENCED",
  title: "Lease epoch fenced after laptop sleep",
  summary: "Task was taken over while the laptop was asleep",
  workspacePath: "/ws/orders",
  workspaceName: "orders",
  taskId: "task_fenced",
  localBranch: "feature/task-fenced",
  takenOverBy: "edge-2",
  staleLeaseEpoch: 2,
  currentLeaseEpoch: 3,
  localWorkPreserved: true,
}

function makeFakeDraftClient(overrides: Partial<FencedDraftClient> = {}) {
  const calls: Array<{ op: string; args: unknown[] }> = []
  const client: FencedDraftClient = {
    getDiff: async (...args) => { calls.push({ op: "getDiff", args }); return { taskId: "task_fenced", patch: "diff --git a/a.txt b/a.txt\n+local change", files: ["a.txt"], truncated: false, source: "server" } },
    exportPatch: async (...args) => { calls.push({ op: "exportPatch", args }); return { taskId: "task_fenced", fileName: "task_fenced.patch", patch: "diff --git a/a.txt b/a.txt\n+local change", source: "server" } },
    discardDraft: async (...args) => { calls.push({ op: "discardDraft", args }); return { discarded: true } },
    ...overrides,
  }
  return { client, calls }
}

describe("Fenced draft HTTP client", () => {
  test("reads local diff, exports patch with diff fallback, and requires explicit confirmation before discard", async () => {
    const calls: Array<{ method: string; path: string; body?: unknown }> = []
    const transport: HttpTransport = {
      request: async <T,>(method: string, path: string, body?: unknown): Promise<T> => {
        calls.push({ method, path, body })
        if (method === "GET" && path.startsWith("/harness/fenced-drafts/task_fenced/diff")) {
          return { patch: "diff --git a/x b/x\n+hello", files: ["x"], truncated: false } as T
        }
        if (method === "POST" && path === "/harness/fenced-drafts/task_fenced/export-patch") {
          throw new HttpStatusError(404, "Not Found")
        }
        if (method === "POST" && path === "/harness/fenced-drafts/task_fenced/discard") {
          return { discarded: true } as T
        }
        throw new HttpStatusError(404, "Not Found")
      },
    }
    const client = createFencedDraftClient(transport)
    const diff = await client.getDiff("task_fenced", "/ws/orders")
    expect(diff).toMatchObject({ taskId: "task_fenced", patch: "diff --git a/x b/x\n+hello", source: "server" })
    expect(calls[0].path).toBe("/harness/fenced-drafts/task_fenced/diff?workspacePath=%2Fws%2Forders")

    const exported = await client.exportPatch("task_fenced", "/ws/orders")
    expect(exported).toMatchObject({ fileName: "task_fenced.patch", patch: "diff --git a/x b/x\n+hello", source: "local-fallback" })

    await expect(client.discardDraft("task_fenced", { confirmed: false, workspacePath: "/ws/orders" })).rejects.toThrow("Explicit confirmation is required")
    const discardCallsBefore = calls.filter((c) => c.path.endsWith("/discard")).length
    expect(discardCallsBefore).toBe(0)

    const discarded = await client.discardDraft("task_fenced", { confirmed: true, workspacePath: "/ws/orders" })
    expect(discarded.discarded).toBe(true)
    const discardCall = calls.find((c) => c.path === "/harness/fenced-drafts/task_fenced/discard")
    expect(discardCall?.method).toBe("POST")
    expect(discardCall?.body).toEqual({ confirmed: true, workspacePath: "/ws/orders" })
  })

  test("falls back to empty diff on 404/offline but does NOT fake a successful discard", async () => {
    const offline: HttpTransport = {
      request: async () => { throw new TypeError("Failed to fetch") },
    }
    const client = createFencedDraftClient(offline)
    const diff = await client.getDiff("task_fenced", "/ws/orders")
    expect(diff).toMatchObject({ patch: "", source: "local-fallback" })
    const exported = await client.exportPatch("task_fenced", "/ws/orders")
    expect(exported).toMatchObject({ patch: "", source: "local-fallback" })
    await expect(client.discardDraft("task_fenced", { confirmed: true, workspacePath: "/ws/orders" })).rejects.toThrow("Failed to fetch")
  })
})

describe("FencedWorktreeRecoveryBanner safe recovery flow", () => {
  test("SyncConflictCard renders the recovery banner for EPOCH_FENCED conflicts only", () => {
    const fencedHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <SyncConflictCard conflict={FENCED_CONFLICT} canResolve={true} onResolve={() => {}} />
      </I18nextProvider>,
    )
    expect(fencedHtml).toContain("fenced-worktree-recovery-banner")
    expect(fencedHtml).toContain(".worktrees/task_fenced")
    expect(fencedHtml).toContain("EPOCH_FENCED")

    const fieldHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <SyncConflictCard conflict={{ ...FENCED_CONFLICT, code: "FIELD_CONFLICT", taskId: "task_field" }} canResolve={true} onResolve={() => {}} />
      </I18nextProvider>,
    )
    expect(fieldHtml).not.toContain("fenced-worktree-recovery-banner")
  })

  test("never auto-deletes worktree; view diff, confirm-gated discard (cancel keeps, confirm sends confirmed:true), and patch export fallback", async () => {
    await i18n.changeLanguage("en")
    const { doc, container, root } = installTestDom(cleanups)
    const { client, calls } = makeFakeDraftClient({
      exportPatch: async () => ({ taskId: "task_fenced", fileName: "task_fenced.patch", patch: "", source: "local-fallback" }),
    })
    const toasts: string[] = []
    const downloads: Array<{ fileName: string; content: string }> = []
    const discarded: string[] = []
    await act(async () => {
      root.render(
        <I18nextProvider i18n={i18n}>
          <FencedWorktreeRecoveryBanner
            taskId="task_fenced"
            workspacePath="/ws/orders"
            client={client}
            onToast={(m) => toasts.push(m)}
            onDiscarded={(id) => discarded.push(id)}
            downloadPatch={(fileName, content) => downloads.push({ fileName, content })}
          />
        </I18nextProvider>,
      )
    })
    await flushEffects()

    // Negative control: mounting the banner never touches or deletes the local worktree
    expect(calls.filter((c) => c.op === "discardDraft")).toHaveLength(0)
    expect(container.querySelector('[data-testid="fenced-worktree-recovery-banner"]')).not.toBeNull()
    expect(container.textContent).toContain(".worktrees/task_fenced")

    // View local diff via preview dialog
    await clickNode(container.querySelector('[data-testid="fenced-view-diff-btn"]'))
    await flushEffects()
    expect(calls.some((c) => c.op === "getDiff")).toBe(true)
    expect(doc.querySelector('[data-testid="fenced-diff-dialog"]')).not.toBeNull()
    expect(doc.querySelector('[data-testid="fenced-diff-content"]')?.textContent).toContain("+local change")
    await clickNode(doc.querySelector('[data-testid="fenced-diff-close"]'))
    await flushEffects()
    expect(doc.querySelector('[data-testid="fenced-diff-dialog"]')).toBeNull()

    // Export patch: export endpoint empty patch -> browser download fallback from local diff
    await clickNode(container.querySelector('[data-testid="fenced-export-patch-btn"]'))
    await flushEffects()
    expect(downloads).toEqual([{ fileName: "task_fenced.patch", content: "diff --git a/a.txt b/a.txt\n+local change" }])
    expect(toasts).toContain("Patch exported: task_fenced.patch")

    // Discard opens secondary confirm dialog; cancel keeps the draft
    await clickNode(container.querySelector('[data-testid="fenced-discard-btn"]'))
    await flushEffects()
    expect(doc.querySelector('[data-testid="fenced-discard-confirm-dialog"]')).not.toBeNull()
    expect(calls.filter((c) => c.op === "discardDraft")).toHaveLength(0)
    await clickNode(doc.querySelector('[data-testid="fenced-discard-cancel"]'))
    await flushEffects()
    expect(doc.querySelector('[data-testid="fenced-discard-confirm-dialog"]')).toBeNull()
    expect(calls.filter((c) => c.op === "discardDraft")).toHaveLength(0)
    expect(container.querySelector('[data-testid="fenced-worktree-recovery-banner"]')).not.toBeNull()

    // Confirm sends { confirmed: true } and removes the banner only after success
    await clickNode(container.querySelector('[data-testid="fenced-discard-btn"]'))
    await flushEffects()
    await clickNode(doc.querySelector('[data-testid="fenced-discard-confirm"]'))
    await flushEffects()
    const discardCalls = calls.filter((c) => c.op === "discardDraft")
    expect(discardCalls).toHaveLength(1)
    expect(discardCalls[0].args).toEqual(["task_fenced", { confirmed: true, workspacePath: "/ws/orders" }])
    expect(discarded).toEqual(["task_fenced"])
    expect(toasts).toContain("Local draft cleaned")
    expect(container.querySelector('[data-testid="fenced-worktree-recovery-banner"]')).toBeNull()
  })

  test("shows empty diff message without deleting when backend diff is unavailable", async () => {
    await i18n.changeLanguage("en")
    const { doc, container, root } = installTestDom(cleanups)
    const { client, calls } = makeFakeDraftClient({
      getDiff: async () => ({ taskId: "task_fenced", patch: "", files: [], truncated: false, source: "local-fallback" }),
    })
    await act(async () => {
      root.render(
        <I18nextProvider i18n={i18n}>
          <FencedWorktreeRecoveryBanner taskId="task_fenced" workspacePath="/ws/orders" client={client} />
        </I18nextProvider>,
      )
    })
    await clickNode(container.querySelector('[data-testid="fenced-view-diff-btn"]'))
    await flushEffects()
    expect(doc.querySelector('[data-testid="fenced-diff-empty"]')?.textContent).toContain("worktree is still kept locally")
    expect(calls.filter((c) => c.op === "discardDraft")).toHaveLength(0)
  })
})

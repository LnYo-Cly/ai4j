import { afterEach, describe, expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import { resolve } from "node:path"
import React, { act } from "react"
import { createRoot } from "react-dom/client"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import {
  ARTIFACT_REVIEW_ERROR_CODES,
  ArtifactReviewApiError,
  ArtifactReviewClient,
  type SubmissionDetailResponse,
  type SubmissionDiffResponse,
  formatActorLabel,
  isHostLocalPath,
} from "../src/api/artifactReviewClient"
import { HarnessCenterM2Client } from "../src/api/centerDispatchClient"
import { CenterReviewRecoverSection } from "../src/components/control-plane/CenterReviewRecoverSection"
import { ArtifactAvailabilityList } from "../src/components/control-plane/review/ArtifactAvailabilityList"
import {
  GateWitnessCompletionPanel,
  executeCompletionWithReadback,
  verifyAuthoritativeCompletion,
} from "../src/components/control-plane/review/GateWitnessCompletionPanel"
import { IndependentReviewCard } from "../src/components/control-plane/review/IndependentReviewCard"
import { VersionedSubmissionWorkbench } from "../src/components/control-plane/review/VersionedSubmissionWorkbench"
import i18n from "../src/i18n"
import { artifactReviewEn, artifactReviewZh } from "../src/i18n/artifactReviewLocales"

const SRC_ROOT = resolve(import.meta.dir, "../src")

function collectLeafKeys(obj: Record<string, unknown>, prefix = ""): string[] {
  const keys: string[] = []
  for (const [k, v] of Object.entries(obj)) {
    const full = prefix ? `${prefix}.${k}` : k
    if (v && typeof v === "object" && !Array.isArray(v)) {
      keys.push(...collectLeafKeys(v as Record<string, unknown>, full))
    } else {
      keys.push(full)
    }
  }
  return keys.sort()
}

function makeJsonResponse(body: unknown, status = 200, extraHeaders: Record<string, string> = {}): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json", ...extraHeaders },
  })
}

function makeSampleDetail(overrides: Partial<SubmissionDetailResponse> = {}): SubmissionDetailResponse {
  return {
    submissionId: "sub_v2",
    taskId: "task-w10",
    executionId: "exec-w10",
    scopeKey: "repo-m2",
    submissionVersion: 2,
    submissionDigest: "sha256:abcdef1234567890abcdef1234567890",
    previousSubmissionId: "sub_v1",
    supersededBySubmissionId: null,
    submitter: { type: "AGENT", id: "builder-1" },
    completionClaim: "Implemented W10 with tests",
    status: "SUBMITTED",
    taskStatus: "IN_REVIEW",
    isCurrentSubmission: true,
    currentSubmissionId: "sub_v2",
    currentSubmissionVersion: 2,
    reviews: [
      {
        reviewId: "rev_1",
        type: "EXECUTION_REVIEW",
        submissionId: "sub_v2",
        reviewer: { type: "HUMAN", id: "bob-rev" },
        verdict: "APPROVED",
        findingsSummary: "Diff verified cleanly",
      },
    ],
    consents: [],
    gateSummary: {
      ready: false,
      requiredCount: 3,
      satisfiedCount: 1,
      missingGates: ["owner_consent", "witness:mvn-verify"],
      failedGates: [],
      gates: [
        { gate: "independent_review", category: "review", required: true, satisfied: true, status: "PASS", detail: "APPROVED" },
        { gate: "owner_consent", category: "consent", required: true, satisfied: false, status: "MISSING", detail: "Consent required" },
        { gate: "witness:mvn-verify", category: "witness", required: true, satisfied: false, status: "MISSING", detail: "Witness missing" },
      ],
    },
    artifacts: [
      {
        artifactId: "art-hub-1",
        name: "verification-report.md",
        contentType: "text/markdown",
        sizeBytes: 2048,
        sha256: "1234567890abcdef1234567890abcdef1234567890abcdef1234567890abcdef",
        blobUri: "blob://tenant-a/default/1234",
        availabilityScope: "CENTER_PUBLISHED",
        downloadable: true,
      },
      {
        artifactId: "art-repo-2",
        name: "feature-branch.ref",
        contentType: "text/plain",
        sizeBytes: 128,
        availabilityScope: "REPO_REF",
        repoRef: "refs/heads/feature/w10@c0ffee12",
        downloadable: false,
      },
      {
        artifactId: "art-local-3",
        name: "edge-local-dump.bin",
        contentType: "application/octet-stream",
        sizeBytes: 8192,
        availabilityScope: "LOCAL_ONLY",
        downloadable: false,
        remediationHint: "该产物仅存本机，请补传到中心、推送分支或导出补丁。",
        remediationActions: ["upload", "push", "export_patch"],
      },
    ],
    versions: [
      {
        submissionId: "sub_v1",
        submissionVersion: 1,
        submissionDigest: "sha256:1111111111111111",
        isCurrentSubmission: false,
        supersededBySubmissionId: "sub_v2",
        status: "SUPERSEDED",
      },
      {
        submissionId: "sub_v2",
        submissionVersion: 2,
        submissionDigest: "sha256:abcdef1234567890abcdef1234567890",
        isCurrentSubmission: true,
        supersededBySubmissionId: null,
        status: "SUBMITTED",
      },
    ],
    completed: false,
    completedAtEpochMs: null,
    autoMerged: false,
    autoPublished: false,
    ...overrides,
  }
}

const SAMPLE_DIFF: SubmissionDiffResponse = {
  fromSubmissionId: "sub_v1",
  toSubmissionId: "sub_v2",
  fromVersion: 1,
  toVersion: 2,
  addedArtifacts: [
    {
      artifactId: "art-hub-1",
      name: "verification-report.md",
      fromSizeBytes: 0,
      toSizeBytes: 2048,
      availabilityScope: "CENTER_PUBLISHED",
    },
  ],
  removedArtifacts: [],
  changedArtifacts: [],
  diffText: "--- a/review.ts\n+++ b/review.ts\n-oldLine()\n+newLine()",
}

// Lightweight zero-dependency DOM harness for click & async state tests
function createMinimalDom() {
  const attrsMap = new WeakMap<object, Map<string, string>>()
  const listenersMap = new WeakMap<object, Map<string, Set<(ev: unknown) => void>>>()
  const docListeners = new Map<string, Set<(ev: unknown) => void>>()

  function makeNode(nodeType: number, nodeName: string, ownerDocument: Record<string, unknown>, ns?: string) {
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
      get options() {
        return this.children
      },
      get length() {
        return (this.children as unknown[]).length
      },
      style: {
        setProperty(p: string, v: string) {
          ;(this as Record<string, unknown>)[p] = v
        },
        removeProperty(p: string) {
          delete (this as Record<string, unknown>)[p]
        },
      },
      get className() {
        return attrs.get("class") ?? ""
      },
      set className(v: string) {
        attrs.set("class", String(v))
      },
      get firstChild() {
        const kids = this.childNodes as Record<string, unknown>[]
        return kids[0] ?? null
      },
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
      setAttributeNS(_ns: string | null, name: string, val: string) {
        attrs.set(name, String(val))
      },
      getAttribute(name: string) {
        return attrs.has(name) ? attrs.get(name)! : null
      },
      removeAttribute(name: string) {
        attrs.delete(name)
        if (name === "disabled") this.disabled = false
      },
      hasAttribute(name: string) {
        return attrs.has(name)
      },
      addEventListener(type: string, fn: (ev: unknown) => void) {
        let set = listeners.get(type)
        if (!set) {
          set = new Set()
          listeners.set(type, set)
        }
        set.add(fn)
      },
      removeEventListener(type: string, fn: (ev: unknown) => void) {
        listeners.get(type)?.delete(fn)
      },
      dispatchEvent(ev: Record<string, unknown>) {
        ev.target = ev.target ?? this
        let cur: Record<string, unknown> | null = this
        while (cur) {
          ev.currentTarget = cur
          const set = listenersMap.get(cur)?.get(String(ev.type))
          if (set) {
            for (const fn of [...set]) fn(ev)
          }
          cur = (cur.parentNode as Record<string, unknown> | null) ?? null
        }
        const docSet = docListeners.get(String(ev.type))
        if (docSet) {
          for (const fn of [...docSet]) fn(ev)
        }
        return true
      },
      focus() {
        ownerDocument.activeElement = this
      },
      blur() {
        if (ownerDocument.activeElement === this) ownerDocument.activeElement = null
      },
      getBoundingClientRect() {
        return { top: 0, left: 0, right: 0, bottom: 0, width: 0, height: 0, x: 0, y: 0, toJSON() {} }
      },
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
    attrsMap.set(node, attrs)
    listenersMap.set(node, listeners)
    return node
  }

  const doc: Record<string, unknown> = {
    nodeType: 9,
    nodeName: "#document",
    activeElement: null,
    createElement(tag: string) {
      return makeNode(1, tag.toUpperCase(), doc, "http://www.w3.org/1999/xhtml")
    },
    createElementNS(ns: string, tag: string) {
      return makeNode(1, tag, doc, ns)
    },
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
        nextNode() {
          idx += 1
          if (idx >= nodes.length) return null
          this.currentNode = nodes[idx]
          return this.currentNode
        },
      }
    },
    createTextNode(text: string) {
      const n = makeNode(3, "#text", doc)
      n.nodeValue = String(text)
      return n
    },
    createComment(text: string) {
      const n = makeNode(8, "#comment", doc)
      n.nodeValue = String(text)
      return n
    },
    addEventListener(type: string, fn: (ev: unknown) => void) {
      let set = docListeners.get(type)
      if (!set) {
        set = new Set()
        docListeners.set(type, set)
      }
      set.add(fn)
    },
    removeEventListener(type: string, fn: (ev: unknown) => void) {
      docListeners.get(type)?.delete(fn)
    },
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
    Event: class {
      type: string
      constructor(type: string) {
        this.type = type
      }
    },
    CustomEvent: class {
      type: string
      detail: unknown
      constructor(type: string, init?: { detail?: unknown }) {
        this.type = type
        this.detail = init?.detail
      }
    },
    MouseEvent: class {
      type: string
      constructor(type: string) {
        this.type = type
      }
    },
    PointerEvent: class {
      type: string
      constructor(type: string) {
        this.type = type
      }
    },
    KeyboardEvent: class {
      type: string
      constructor(type: string) {
        this.type = type
      }
    },
    addEventListener() {},
    removeEventListener() {},
    getComputedStyle: () => ({ getPropertyValue: () => "", pointerEvents: "auto" }),
    requestAnimationFrame: (cb: () => void) => setTimeout(cb, 0),
    cancelAnimationFrame: (id: ReturnType<typeof setTimeout>) => clearTimeout(id),
  }
  doc.defaultView = win
  return { doc, win, body }
}

const origGlobals = {
  window: globalThis.window,
  document: globalThis.document,
  Element: globalThis.Element,
  HTMLElement: globalThis.HTMLElement,
  HTMLIFrameElement: globalThis.HTMLIFrameElement,
  Node: globalThis.Node,
  IS_REACT_ACT_ENVIRONMENT: (globalThis as Record<string, unknown>).IS_REACT_ACT_ENVIRONMENT,
}

afterEach(() => {
  Object.assign(globalThis, origGlobals)
})

function installDom() {
  const dom = createMinimalDom()
  Object.assign(globalThis, {
    window: dom.win,
    document: dom.doc,
    Element: dom.win.Element,
    HTMLElement: dom.win.HTMLElement,
    HTMLIFrameElement: dom.win.HTMLIFrameElement,
    Node: dom.win.Node,
    IS_REACT_ACT_ENVIRONMENT: true,
  })
  return dom
}

describe("W10 Artifact Exposure & Versioned Independent Review", () => {
  test("artifactReviewLocales maintains strict 1:1 zh-CN and en key parity", () => {
    const zhKeys = collectLeafKeys(artifactReviewZh)
    const enKeys = collectLeafKeys(artifactReviewEn)
    expect(zhKeys.length).toBeGreaterThanOrEqual(45)
    expect(zhKeys).toEqual(enKeys)
  })

  test("ArtifactReviewClient covers T11/T16/T17 endpoints and parses 403/409/412 structured errors", async () => {
    const payloadBytes = new TextEncoder().encode("hub-byte-exact-artifact")
    const client = new ArtifactReviewClient({
      baseUrl: "https://hub.example.internal",
      basePath: "/api/harness",
      accessToken: "tok-w10",
      tenantId: "tenant-a",
      fetchImpl: async (input, init) => {
        const url = String(input)
        const method = init?.method || "GET"
        if (method === "POST" && url.endsWith("/artifacts/upload")) {
          return makeJsonResponse({
            artifactId: "art-1",
            name: "report.txt",
            sizeBytes: payloadBytes.byteLength,
            sha256: "abc123",
            availabilityScope: "CENTER_PUBLISHED",
            downloadable: true,
          })
        }
        if (url.endsWith("/artifacts/art-1/content")) {
          return new Response(payloadBytes, {
            status: 200,
            headers: {
              "Content-Type": "text/plain",
              ETag: "\"abc123\"",
              "X-Ai4j-Artifact-Sha256": "abc123",
            },
          })
        }
        if (url.endsWith("/artifacts/art-local/content")) {
          return makeJsonResponse(
            {
              error: {
                code: "ARTIFACT_LOCAL_ONLY",
                message: "artifact is local only",
                remediationActions: ["upload", "push", "export_patch"],
                remediationHint: "Upload artifact to Hub first",
              },
            },
            409,
          )
        }
        if (url.endsWith("/submissions/sub_v1/reviews")) {
          return makeJsonResponse(
            {
              errorCode: "AUTH_SELF_REVIEW_DENIED",
              error: { code: "SELF_REVIEW_FORBIDDEN", message: "cannot self review" },
            },
            403,
          )
        }
        if (url.endsWith("/submissions/sub_v1/consents")) {
          return makeJsonResponse(
            {
              error: {
                code: "STALE_SUBMISSION_VERSION",
                message: "superseded",
                submittedVersion: 1,
                currentVersion: 2,
                currentSubmissionId: "sub_v2",
              },
            },
            409,
          )
        }
        if (url.endsWith("/tasks/task-w10/complete")) {
          return makeJsonResponse(
            {
              error: {
                code: "GATE_UNSATISFIED",
                message: "missing witness",
                missingGates: ["witness:mvn-verify"],
              },
            },
            412,
          )
        }
        return makeJsonResponse({ error: { code: "NOT_FOUND", message: "not found" } }, 404)
      },
    })

    const uploaded = await client.uploadArtifact({
      name: "report.txt",
      contentText: "hub-byte-exact-artifact",
      availabilityScope: "CENTER_PUBLISHED",
    })
    expect(uploaded.availabilityScope).toBe("CENTER_PUBLISHED")

    const downloaded = await client.downloadArtifactContent("art-1")
    expect(new TextDecoder().decode(downloaded.bytes)).toBe("hub-byte-exact-artifact")
    expect(downloaded.etag).toBe("\"abc123\"")
    expect(downloaded.sha256).toBe("abc123")

    try {
      await client.downloadArtifactContent("art-local")
      throw new Error("expected 409 ARTIFACT_LOCAL_ONLY")
    } catch (err) {
      expect(err).toBeInstanceOf(ArtifactReviewApiError)
      const apiErr = err as ArtifactReviewApiError
      expect(apiErr.status).toBe(409)
      expect(apiErr.isArtifactLocalOnly()).toBe(true)
      expect(apiErr.remediationActions).toEqual(["upload", "push", "export_patch"])
    }

    try {
      await client.submitReview("sub_v1", { verdict: "APPROVED" })
      throw new Error("expected 403 SELF_REVIEW_FORBIDDEN")
    } catch (err) {
      const apiErr = err as ArtifactReviewApiError
      expect(apiErr.status).toBe(403)
      expect(apiErr.code).toBe(ARTIFACT_REVIEW_ERROR_CODES.SELF_REVIEW_FORBIDDEN)
      expect(apiErr.isSelfReviewForbidden()).toBe(true)
    }

    try {
      await client.grantConsent("sub_v1", { approved: true })
      throw new Error("expected 409 STALE_SUBMISSION_VERSION")
    } catch (err) {
      const apiErr = err as ArtifactReviewApiError
      expect(apiErr.status).toBe(409)
      expect(apiErr.isStaleSubmissionVersion()).toBe(true)
      expect(apiErr.submittedVersion).toBe(1)
      expect(apiErr.currentVersion).toBe(2)
      expect(apiErr.currentSubmissionId).toBe("sub_v2")
    }

    try {
      await client.completeTask("task-w10", { submissionId: "sub_v2" })
      throw new Error("expected 412 GATE_UNSATISFIED")
    } catch (err) {
      const apiErr = err as ArtifactReviewApiError
      expect(apiErr.status).toBe(412)
      expect(apiErr.isGateUnsatisfied()).toBe(true)
      expect(apiErr.missingGates).toEqual(["witness:mvn-verify"])
    }

    expect(isHostLocalPath("C:\\Users\\dev\\secret.txt")).toBe(true)
    expect(isHostLocalPath("file:///etc/passwd")).toBe(true)
    expect(isHostLocalPath("/Users/dev/out.log")).toBe(true)
    expect(isHostLocalPath("blob://tenant-a/default/abc")).toBe(false)

    // Verify fromM2Client preserves runtime endpoint/auth wiring
    const m2 = new HarnessCenterM2Client({
      baseUrl: "https://hub.example.internal",
      basePath: "/api/harness",
      accessToken: "tok-from-m2",
      tenantId: "tenant-m2",
      fetchImpl: async () => makeJsonResponse({ taskId: "t1", status: "IN_REVIEW", completed: false, autoMerged: false, autoPublished: false }),
    })
    const derived = ArtifactReviewClient.fromM2Client(m2)
    const rb = await derived.getTaskReadback("t1")
    expect(rb.taskId).toBe("t1")
  })

  test("T11 UI: distinguishes CENTER_PUBLISHED, REPO_REF, and LOCAL_ONLY without rendering host paths", () => {
    const detail = makeSampleDetail()
    const client = new ArtifactReviewClient({ fetchImpl: async () => makeJsonResponse({}) })
    const html = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <ArtifactAvailabilityList
          client={client}
          artifacts={detail.artifacts}
          diff={SAMPLE_DIFF}
          onToast={() => {}}
          onError={() => {}}
        />
      </I18nextProvider>,
    )
    expect(html).toContain('data-testid="w10-artifact-download-art-hub-1"')
    expect(html).not.toContain('data-testid="w10-artifact-download-art-local-3"')
    expect(html).toContain('data-testid="w10-artifact-local-guidance-art-local-3"')
    expect(html).toContain("补传到中心")
    expect(html).toContain("推送分支")
    expect(html).toContain("导出补丁")
    expect(html).toContain("refs/heads/feature/w10@c0ffee12")
    expect(html).toContain('data-testid="w10-diff-panel"')
    expect(html).toContain("+newLine()")
  })

  test("T16 UI: historical v1 locks review actions, offers switch to v2, and keeps v1 artifacts readable", async () => {
    const v1Detail = makeSampleDetail({
      submissionId: "sub_v1",
      submissionVersion: 1,
      isCurrentSubmission: false,
      supersededBySubmissionId: "sub_v2",
      currentSubmissionId: "sub_v2",
      currentSubmissionVersion: 2,
      status: "SUPERSEDED",
    })
    const client = new ArtifactReviewClient({ fetchImpl: async () => makeJsonResponse({}) })
    const html = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <VersionedSubmissionWorkbench
          client={client}
          tasks={[{ taskId: "task-w10", title: "Ship W10", status: "IN_REVIEW", submissionId: "sub_v2" } as never]}
          initialDetail={v1Detail}
          initialDiff={SAMPLE_DIFF}
          onRefreshCenter={() => {}}
          onToast={() => {}}
          onError={() => {}}
        />
      </I18nextProvider>,
    )
    expect(html).toContain('data-testid="w10-readonly-version-badge"')
    expect(html).toContain('data-testid="w10-stale-version-banner"')
    expect(html).toContain('data-testid="w10-switch-current-version-btn"')
    expect(html).toContain('data-testid="w10-artifact-row-art-hub-1"')

    // Interactive check: 403 SELF_REVIEW_FORBIDDEN renders structured alert banner
    const { doc, body } = installDom()
    const container = doc.createElement("div") as Record<string, unknown>
    ;(body.appendChild as (c: unknown) => void)(container)
    const root = createRoot(container as unknown as Element)
    const selfReviewClient = new ArtifactReviewClient({
      fetchImpl: async () =>
        makeJsonResponse(
          { error: { code: "SELF_REVIEW_FORBIDDEN", message: "submitter cannot review own submission" } },
          403,
        ),
    })

    await act(async () => {
      root.render(
        <I18nextProvider i18n={i18n}>
          <IndependentReviewCard
            client={selfReviewClient}
            detail={makeSampleDetail()}
            onSelectVersion={() => {}}
            onReload={() => {}}
            onToast={() => {}}
            onError={() => {}}
          />
        </I18nextProvider>,
      )
    })

    const submitBtn = (container.querySelector as (s: string) => { click: () => void } | null)('[data-testid="w10-submit-review-btn"]')
    expect(submitBtn).not.toBeNull()
    await act(async () => {
      submitBtn!.click()
      await Promise.resolve()
      await Promise.resolve()
    })

    const alertNode = (container.querySelector as (s: string) => { textContent: string } | null)('[data-testid="w10-self-review-error"]')
    expect(alertNode).not.toBeNull()
    expect(alertNode!.textContent).toContain("SELF_REVIEW_FORBIDDEN")
    await act(async () => {
      root.unmount()
    })
  })

  test("T17 UI: honest gate checklist (no %/ETA/price), 412 missing gates, and authoritative readback after delayed receipt", async () => {
    const detail = makeSampleDetail()
    const html = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <GateWitnessCompletionPanel
          client={new ArtifactReviewClient({ fetchImpl: async () => makeJsonResponse({}) })}
          detail={detail}
          onReload={() => {}}
          onToast={() => {}}
          onError={() => {}}
        />
      </I18nextProvider>,
    )
    // D22 Honest Status: tabular exact counts, zero fake %, zero ETA, zero prices
    expect(html).toContain('data-testid="w10-gates-ratio"')
    expect(html).toContain("1 / 3")
    expect(html).not.toMatch(/\d+%/)
    expect(html).not.toContain("ETA")
    expect(html).not.toContain("$")

    // Verify Radix Dialog confirmation is wired cleanly with no-auto-merge/no-auto-publish warning
    const completionSrc = readFileSync(
      resolve(SRC_ROOT, "components/control-plane/review/GateWitnessCompletionPanel.tsx"),
      "utf8",
    )
    expect(completionSrc).toContain("<Dialog open={dialogOpen} onOpenChange={setDialogOpen}>")
    expect(completionSrc).toContain('data-testid="w10-complete-confirm-dialog"')
    expect(completionSrc).toContain('data-testid="w10-complete-confirm-btn"')
    expect(artifactReviewZh.artifactReview.completion.dialogWarning).toContain("不会自动合并")
    expect(artifactReviewZh.artifactReview.completion.dialogWarning).toContain("不会自动发布")
    expect(artifactReviewZh.artifactReview.completion.pendingReceipt).toContain("等待中心回执确认")

    // Verify 412 GATE_UNSATISFIED returns exact missing gates without marking completed
    const blockedClient = new ArtifactReviewClient({
      fetchImpl: async () =>
        makeJsonResponse(
          {
            error: {
              code: "GATE_UNSATISFIED",
              message: "missing witness",
              missingGates: ["owner_consent", "witness:mvn-verify"],
            },
          },
          412,
        ),
    })
    const blockedOutcome = await executeCompletionWithReadback(blockedClient, detail)
    expect(blockedOutcome.status).toBe("gate_unsatisfied")
    if (blockedOutcome.status === "gate_unsatisfied") {
      expect(blockedOutcome.missingGates).toEqual(["owner_consent", "witness:mvn-verify"])
    }

    // Verify delayed/dropped completion receipt stays honest ("pending_receipt") until authoritative readback confirms COMPLETED
    let serverConfirmed = false
    const delayedClient = new ArtifactReviewClient({
      fetchImpl: async (input, init) => {
        const url = String(input)
        if (init?.method === "POST" && url.endsWith("/complete")) {
          throw new TypeError("network timeout")
        }
        if (url.includes("/submissions/sub_v2")) {
          return makeJsonResponse(
            makeSampleDetail({
              completed: serverConfirmed,
              status: serverConfirmed ? "COMPLETED" : "SUBMITTED",
            }),
          )
        }
        if (url.includes("/tasks/task-w10")) {
          return makeJsonResponse({
            taskId: "task-w10",
            status: serverConfirmed ? "COMPLETED" : "IN_REVIEW",
            completed: serverConfirmed,
            autoMerged: false,
            autoPublished: false,
          })
        }
        return makeJsonResponse({})
      },
    })

    const readyDetail = makeSampleDetail({
      gateSummary: {
        ready: true,
        requiredCount: 2,
        satisfiedCount: 2,
        missingGates: [],
        failedGates: [],
        gates: [
          { gate: "independent_review", category: "review", required: true, satisfied: true, status: "PASS" },
          { gate: "owner_consent", category: "consent", required: true, satisfied: true, status: "PASS" },
        ],
      },
    })

    const delayedOutcome = await executeCompletionWithReadback(delayedClient, readyDetail)
    expect(delayedOutcome.status).toBe("pending_receipt")
    // Before Hub confirms, authoritative readback MUST return false
    expect(await verifyAuthoritativeCompletion(delayedClient, "task-w10", "sub_v2")).toBe(false)
    // After Hub commits COMPLETED, authoritative readback returns true
    serverConfirmed = true
    expect(await verifyAuthoritativeCompletion(delayedClient, "task-w10", "sub_v2")).toBe(true)

    // Completed SSR state renders authoritative completed banner stating no auto-merge / no auto-publish
    const doneHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <GateWitnessCompletionPanel
          client={delayedClient}
          detail={makeSampleDetail({ completed: true, status: "COMPLETED" })}
          onReload={() => {}}
          onToast={() => {}}
          onError={() => {}}
        />
      </I18nextProvider>,
    )
    expect(doneHtml).toContain('data-testid="w10-completed-confirmed-banner"')
    expect(doneHtml).toContain("不自动合并")
    expect(doneHtml).toContain("不自动发布")
  })

  test("CenterReviewRecoverSection preserves legacy dispatch/recover testids and mounts W10 workbench", () => {
    const m2 = new HarnessCenterM2Client({
      fetchImpl: async () => makeJsonResponse({ count: 0, submissions: [] }),
    })
    const html = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <CenterReviewRecoverSection
          m2Client={m2}
          tasks={[{ taskId: "task-1", title: "Demo", status: "IN_REVIEW", submissionId: "sub_1" } as never]}
          executions={[{ executionId: "exec-1", taskId: "task-1", status: "RUNNING" } as never]}
          onRefreshCenter={() => {}}
          onError={() => {}}
          onToast={() => {}}
        />
      </I18nextProvider>,
    )
    expect(html).toContain('data-testid="dispatch-review-section"')
    expect(html).toContain('data-testid="dispatch-review-btn-task-1"')
    expect(html).toContain('data-testid="dispatch-recover-exec-btn-exec-1"')
    expect(html).toContain('data-testid="w10-versioned-workbench"')
  })

  test("W10 Desktop craft & architecture boundaries: Graphite tokens only, defined CSS vars, zero component imports in client, <= 600L", () => {
    const clientSrc = readFileSync(resolve(SRC_ROOT, "api/artifactReviewClient.ts"), "utf8")
    expect(clientSrc).not.toContain("@/components")
    expect(clientSrc).not.toContain("@/App")
    expect(clientSrc.split("\n").length).toBeLessThanOrEqual(600)

    const tokensCss = readFileSync(resolve(SRC_ROOT, "styles/tokens.css"), "utf8")
    const definedVars = new Set([...tokensCss.matchAll(/(--(?:ai4j|radix)-[a-z0-9-]+)\s*:/g)].map((m) => m[1]))

    const uiFiles = [
      "components/control-plane/CenterReviewRecoverSection.tsx",
      "components/control-plane/review/ArtifactAvailabilityList.tsx",
      "components/control-plane/review/IndependentReviewCard.tsx",
      "components/control-plane/review/GateWitnessCompletionPanel.tsx",
      "components/control-plane/review/VersionedSubmissionWorkbench.tsx",
    ]
    for (const rel of uiFiles) {
      const src = readFileSync(resolve(SRC_ROOT, rel), "utf8")
      expect(src.split("\n").length, `${rel} <= 600L`).toBeLessThanOrEqual(600)
      expect(src, `${rel} no hardcoded Tailwind palette`).not.toMatch(
        /\b(?:bg|text|border)-(?:zinc|slate|gray|emerald|amber|sky|rose|blue)-\d{2,3}/,
      )
      expect(src, `${rel} no space-y-*`).not.toMatch(/\bspace-y-/)
      expect(src, `${rel} no transition-all`).not.toContain("transition-all")
      expect(src, `${rel} no Sparkles`).not.toContain("Sparkles")
      expect(src, `${rel} no off-scale text-[13px]`).not.toContain("text-[13px]")
      for (const [, varName] of src.matchAll(/var\((--(?:ai4j|radix)-[a-z0-9-]+)\)/g)) {
        expect(definedVars.has(varName), `${rel} uses defined CSS token ${varName}`).toBe(true)
      }
    }

    // B5 & P1/P2 checks
    const hubShellSrc = readFileSync(resolve(SRC_ROOT, "components/control-plane/WebHostedHubShell.tsx"), "utf8")
    expect(hubShellSrc).toContain('removeProperty("--ai4j-surface-0")')
    expect(hubShellSrc).toContain('removeProperty("--ai4j-text-primary")')
    expect(artifactReviewZh.artifactReview.version.readonly).toBe("历史版本（只读）")
    expect(artifactReviewZh.artifactReview.review.summaryPlaceholder).toBe("审阅说明（可选）")
  })

  test("B1/B2/B3 regressions: v1<->v2 switch stays sticky, task/version switch resets child state, and 409 download renders guidance", async () => {
    const { doc, body } = installDom()

    // ---- B1 & B2: v1 <-> v2 switching + task switch isolation ----
    const v1Detail = makeSampleDetail({
      submissionId: "sub_v1",
      taskId: "task-w10-1",
      submissionVersion: 1,
      isCurrentSubmission: false,
      supersededBySubmissionId: "sub_v2",
      currentSubmissionId: "sub_v2",
      currentSubmissionVersion: 2,
      status: "SUPERSEDED",
    })
    const v2CompletedDetail = makeSampleDetail({
      submissionId: "sub_v2",
      taskId: "task-w10-1",
      submissionVersion: 2,
      isCurrentSubmission: true,
      currentSubmissionId: "sub_v2",
      currentSubmissionVersion: 2,
      completed: true,
      status: "COMPLETED",
    })
    const task2UncompletedDetail = makeSampleDetail({
      submissionId: "sub_t2_v1",
      taskId: "task-w10-2",
      submissionVersion: 1,
      isCurrentSubmission: true,
      currentSubmissionId: "sub_t2_v1",
      currentSubmissionVersion: 1,
      completed: false,
      status: "SUBMITTED",
      versions: [
        {
          submissionId: "sub_t2_v1",
          submissionVersion: 1,
          submissionDigest: "sha256:2222222222222222",
          isCurrentSubmission: true,
          supersededBySubmissionId: null,
          status: "SUBMITTED",
        },
      ],
      gateSummary: {
        ready: false,
        requiredCount: 2,
        satisfiedCount: 1,
        missingGates: ["witness:da-e2e"],
        failedGates: [],
        gates: [
          { gate: "independent_review", category: "review", required: true, satisfied: true, status: "PASS" },
          { gate: "witness:da-e2e", category: "witness", required: true, satisfied: false, status: "MISSING" },
        ],
      },
    })

    let listTaskCalls = 0
    const wbClient = new ArtifactReviewClient({
      fetchImpl: async (input) => {
        const url = String(input)
        if (url.endsWith("/tasks/task-w10-1/submissions")) {
          listTaskCalls += 1
          return makeJsonResponse({
            taskId: "task-w10-1",
            status: "COMPLETED",
            completed: true,
            currentSubmissionId: "sub_v2",
            currentSubmissionVersion: 2,
            autoMerged: false,
            autoPublished: false,
            count: 2,
            submissions: v2CompletedDetail.versions,
          })
        }
        if (url.endsWith("/tasks/task-w10-2/submissions")) {
          listTaskCalls += 1
          return makeJsonResponse({
            taskId: "task-w10-2",
            status: "IN_REVIEW",
            completed: false,
            currentSubmissionId: "sub_t2_v1",
            currentSubmissionVersion: 1,
            autoMerged: false,
            autoPublished: false,
            count: 1,
            submissions: task2UncompletedDetail.versions,
          })
        }
        if (url.endsWith("/submissions/sub_v1")) return makeJsonResponse(v1Detail)
        if (url.endsWith("/submissions/sub_v2")) return makeJsonResponse(v2CompletedDetail)
        if (url.endsWith("/submissions/sub_t2_v1")) return makeJsonResponse(task2UncompletedDetail)
        if (url.includes("/diff")) return makeJsonResponse(SAMPLE_DIFF)
        if (url.endsWith("/reviews")) {
          return makeJsonResponse({ error: { code: "SELF_REVIEW_FORBIDDEN", message: "blocked" } }, 403)
        }
        return makeJsonResponse({})
      },
    })

    const flush = async () => {
      for (let i = 0; i < 6; i += 1) await Promise.resolve()
    }

    const container = doc.createElement("div") as Record<string, unknown>
    ;(body.appendChild as (c: unknown) => void)(container)
    const root = createRoot(container as unknown as Element)

    await act(async () => {
      root.render(
        <I18nextProvider i18n={i18n}>
          <VersionedSubmissionWorkbench
            client={wbClient}
            tasks={[
              { taskId: "task-w10-1", title: "Task One", status: "DONE", submissionId: "sub_v2" } as never,
              { taskId: "task-w10-2", title: "Task Two", status: "IN_REVIEW", submissionId: "sub_t2_v1" } as never,
            ]}
            onRefreshCenter={() => {}}
            onToast={() => {}}
            onError={() => {}}
          />
        </I18nextProvider>,
      )
      await flush()
    })

    expect(listTaskCalls).toBe(1)
    expect((container.querySelector as (s: string) => unknown)('[data-testid="w10-completed-confirmed-banner"]')).not.toBeNull()

    // B1: click v1 tab -> MUST stay on v1 without snapping back to v2 and without re-calling listTaskSubmissions
    const v1Tab = (container.querySelector as (s: string) => { click: () => void } | null)('[data-testid="w10-version-tab-v1"]')
    expect(v1Tab).not.toBeNull()
    await act(async () => {
      v1Tab!.click()
      await flush()
    })
    expect(listTaskCalls).toBe(1)
    expect((container.querySelector as (s: string) => unknown)('[data-testid="w10-readonly-version-badge"]')).not.toBeNull()
    expect((container.querySelector as (s: string) => unknown)('[data-testid="w10-stale-version-banner"]')).not.toBeNull()

    // B1: click switch-to-v2 CTA -> returns cleanly to v2
    const switchBtn = (container.querySelector as (s: string) => { click: () => void } | null)('[data-testid="w10-switch-current-version-btn"]')
    expect(switchBtn).not.toBeNull()
    await act(async () => {
      switchBtn!.click()
      await flush()
    })
    expect((container.querySelector as (s: string) => unknown)('[data-testid="w10-completed-version-badge"]')).not.toBeNull()
    expect(listTaskCalls).toBe(1)

    // B2: switch task via React re-render with task-w10-2 as initialDetail -> completed banner MUST NOT leak onto uncompleted task-w10-2
    await act(async () => {
      root.render(
        <I18nextProvider i18n={i18n}>
          <VersionedSubmissionWorkbench
            client={wbClient}
            tasks={[{ taskId: "task-w10-2", title: "Task Two", status: "IN_REVIEW", submissionId: "sub_t2_v1" } as never]}
            initialDetail={task2UncompletedDetail}
            onRefreshCenter={() => {}}
            onToast={() => {}}
            onError={() => {}}
          />
        </I18nextProvider>,
      )
      await flush()
    })
    // Trigger task switch from task-w10-1 -> task-w10-2 by selecting task-w10-2 on a fresh mount with completed state cleared
    await act(async () => {
      root.unmount()
    })

    // Direct B2 state-leak check: mount GateWitnessCompletionPanel with key switching from task-w10-1 (completed) -> task-w10-2 (uncompleted)
    const b2Container = doc.createElement("div") as Record<string, unknown>
    ;(body.appendChild as (c: unknown) => void)(b2Container)
    const b2Root = createRoot(b2Container as unknown as Element)
    await act(async () => {
      b2Root.render(
        <I18nextProvider i18n={i18n}>
          <GateWitnessCompletionPanel
            key="task-w10-1:sub_v2"
            client={wbClient}
            detail={v2CompletedDetail}
            onReload={() => {}}
            onToast={() => {}}
            onError={() => {}}
          />
        </I18nextProvider>,
      )
    })
    expect((b2Container.querySelector as (s: string) => unknown)('[data-testid="w10-completed-confirmed-banner"]')).not.toBeNull()
    await act(async () => {
      b2Root.render(
        <I18nextProvider i18n={i18n}>
          <GateWitnessCompletionPanel
            key="task-w10-2:sub_t2_v1"
            client={wbClient}
            detail={task2UncompletedDetail}
            onReload={() => {}}
            onToast={() => {}}
            onError={() => {}}
          />
        </I18nextProvider>,
      )
    })
    expect((b2Container.querySelector as (s: string) => unknown)('[data-testid="w10-completed-confirmed-banner"]')).toBeNull()
    const statusBadge = (b2Container.querySelector as (s: string) => { textContent: string } | null)('[data-testid="w10-completion-status-badge"]')
    expect(statusBadge!.textContent).toContain("门禁未满足")
    await act(async () => {
      b2Root.unmount()
    })

    // ---- B3: CENTER_PUBLISHED download hitting HTTP 409 ARTIFACT_LOCAL_ONLY renders inline guidance ----
    const b3Container = doc.createElement("div") as Record<string, unknown>
    ;(body.appendChild as (c: unknown) => void)(b3Container)
    const b3Root = createRoot(b3Container as unknown as Element)
    const race409Client = new ArtifactReviewClient({
      fetchImpl: async () =>
        makeJsonResponse(
          {
            error: {
              code: "ARTIFACT_LOCAL_ONLY",
              message: "artifact is local only",
              remediationHint: "该产物仅存本机，请补传到中心。",
              remediationActions: ["upload", "push", "export_patch"],
            },
          },
          409,
        ),
    })

    await act(async () => {
      b3Root.render(
        <I18nextProvider i18n={i18n}>
          <ArtifactAvailabilityList
            client={race409Client}
            artifacts={[
              {
                artifactId: "art-hub-409-race",
                name: "raced-artifact.log",
                contentType: "text/plain",
                sizeBytes: 512,
                sha256: "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                blobUri: "blob://tenant-a/default/aaaa",
                availabilityScope: "CENTER_PUBLISHED",
                downloadable: true,
              },
            ]}
            diff={null}
            onToast={() => {}}
            onError={() => {}}
          />
        </I18nextProvider>,
      )
    })

    expect((b3Container.querySelector as (s: string) => unknown)('[data-testid="w10-artifact-local-guidance-art-hub-409-race"]')).toBeNull()
    const dlBtn = (b3Container.querySelector as (s: string) => { click: () => void } | null)('[data-testid="w10-artifact-download-art-hub-409-race"]')
    expect(dlBtn).not.toBeNull()
    await act(async () => {
      dlBtn!.click()
      await flush()
    })
    const guidance = (b3Container.querySelector as (s: string) => { textContent: string } | null)(
      '[data-testid="w10-artifact-local-guidance-art-hub-409-race"]',
    )
    expect(guidance).not.toBeNull()
    expect(guidance!.textContent).toContain("该产物仅存本机")
    expect(guidance!.textContent).toContain("补传到中心")
    await act(async () => {
      b3Root.unmount()
    })
  })

  test("F2 & N1 wire DTO contract: normalizes real Java Hub GateCheckItem (name/reason), HarnessActor (kind), Consent (consenter/consentedAtEpochMs), and ArtifactDiffItem", async () => {
    const javaClient = new ArtifactReviewClient({
      baseUrl: "https://hub.example.internal",
      fetchImpl: async (input) => {
        const url = String(input)
        if (url.endsWith("/submissions/sub_java_1")) {
          return makeJsonResponse({
            submissionId: "sub_java_1",
            taskId: "task-java-1",
            submissionVersion: 1,
            submissionDigest: "sha256:9999888877776666",
            submitter: { kind: "agent", id: "coder-bot" },
            status: "SUBMITTED",
            isCurrentSubmission: true,
            currentSubmissionId: "sub_java_1",
            currentSubmissionVersion: 1,
            reviews: [
              {
                reviewId: "rev_java_1",
                submissionId: "sub_java_1",
                reviewer: { kind: "human", id: "bob-reviewer" },
                verdict: "APPROVED",
                findingsSummary: "LGTM",
              },
            ],
            consents: [
              {
                consentId: "con_java_1",
                submissionId: "sub_java_1",
                consenter: { kind: "owner", id: "carol-owner" },
                approved: true,
                rationale: "signed off",
                consentedAtEpochMs: 1700000001234,
              },
            ],
            gateSummary: {
              ready: false,
              requiredCount: 3,
              satisfiedCount: 2,
              missingGates: ["witness:mvn-verify"],
              failedGates: [],
              gates: [
                { name: "independent_review", category: "review", required: true, satisfied: true, status: "PASS", reason: "ExecutionReview APPROVED", evidenceId: "rev_java_1" },
                { name: "owner_consent", category: "consent", required: true, satisfied: true, status: "PASS", reason: "Owner consent pinned", evidenceId: "con_java_1" },
                { name: "witness:mvn-verify", category: "witness", required: true, satisfied: false, status: "MISSING", reason: "required Witness gate run is missing: mvn-verify", evidenceId: null },
              ],
            },
            artifacts: [],
            versions: [
              { submissionId: "sub_java_1", submissionVersion: 1, submissionDigest: "sha256:9999888877776666", isCurrentSubmission: true, status: "SUBMITTED" },
            ],
            completed: false,
            autoMerged: false,
            autoPublished: false,
          })
        }
        if (url.endsWith("/submissions/sub_java_1/diff")) {
          return makeJsonResponse({
            fromSubmissionId: null,
            toSubmissionId: "sub_java_1",
            fromVersion: 0,
            toVersion: 1,
            addedArtifacts: [
              {
                changeType: "ADDED",
                name: "late-evidence.txt",
                beforeArtifactId: null,
                afterArtifactId: "art-f1-late",
                beforeSha256: null,
                afterSha256: "abcdef0123456789",
                beforeSizeBytes: 0,
                afterSizeBytes: 128,
                beforeScope: null,
                afterScope: "CENTER_PUBLISHED",
              },
            ],
            removedArtifacts: [],
            changedArtifacts: [],
            diffText: "+added line",
          })
        }
        return makeJsonResponse({}, 404)
      },
    })

    const detail = await javaClient.getSubmission("sub_java_1")
    expect(formatActorLabel(detail.submitter)).toBe("agent:coder-bot")
    expect(formatActorLabel(detail.reviews[0].reviewer)).toBe("human:bob-reviewer")
    expect(detail.consents[0].consenter).toEqual({ kind: "owner", id: "carol-owner" })
    expect(formatActorLabel(detail.consents[0].approver)).toBe("owner:carol-owner")
    expect(detail.consents[0].consentedAtEpochMs).toBe(1700000001234)
    expect(detail.consents[0].createdAtEpochMs).toBe(1700000001234)

    expect(detail.gateSummary.gates.map((g) => g.gate)).toEqual([
      "independent_review",
      "owner_consent",
      "witness:mvn-verify",
    ])
    expect(detail.gateSummary.gates[2].reason).toContain("mvn-verify")
    expect(detail.gateSummary.gates[2].detail).toContain("mvn-verify")

    const diff = await javaClient.getSubmissionDiff("sub_java_1")
    expect(diff.addedArtifacts).toHaveLength(1)
    expect(diff.addedArtifacts[0].changeType).toBe("ADDED")
    expect(diff.addedArtifacts[0].artifactId).toBe("art-f1-late")
    expect(diff.addedArtifacts[0].afterArtifactId).toBe("art-f1-late")
    expect(diff.addedArtifacts[0].toSha256).toBe("abcdef0123456789")
    expect(diff.addedArtifacts[0].toSizeBytes).toBe(128)
    expect(diff.addedArtifacts[0].availabilityScope).toBe("CENTER_PUBLISHED")

    // Render GateWitnessCompletionPanel with exact real Java Hub payload -> non-empty gate names & valid testids!
    const html = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <GateWitnessCompletionPanel
          client={javaClient}
          detail={detail}
          onReload={() => {}}
          onToast={() => {}}
          onError={() => {}}
        />
      </I18nextProvider>,
    )
    expect(html).toContain('data-testid="w10-gate-row-independent_review"')
    expect(html).toContain('data-testid="w10-gate-row-owner_consent"')
    expect(html).toContain('data-testid="w10-gate-row-witness:mvn-verify"')
    expect(html).not.toContain('data-testid="w10-gate-row-undefined"')
    expect(html).toContain("2 / 3")
  })
})

import { describe, expect, test } from "bun:test"
import { readFileSync } from "node:fs"
import { resolve } from "node:path"
import React, { act, useState } from "react"
import { createRoot } from "react-dom/client"
import { renderToStaticMarkup } from "react-dom/server"
import { I18nextProvider } from "react-i18next"
import { DesktopDaemonClient } from "../src/api/client"
import { HttpStatusError } from "../src/api/http"
import { PermissionDropdownButton } from "../src/components/ai/ComposerParts"
import { ModelConfigPopover } from "../src/components/ModelConfigPopover"
import { ModelsAndRuntimesPanel } from "../src/components/settings/ModelsAndRuntimesPanel"
import { TooltipProvider } from "../src/components/ui/tooltip"
import { ChatTurnItem } from "../src/components/workbench/ChatTurnItem"
import { EmptyLandingHero } from "../src/components/workbench/EmptyLandingHero"
import { useComposerController } from "../src/hooks/useComposerController"
import { useSessionActions } from "../src/hooks/useSessionActions"
import i18n from "../src/i18n"
import { en } from "../src/i18n/locales/en"
import { zhCN } from "../src/i18n/locales/zh-CN"
import { createImeCompositionGuard, isImeComposingEvent } from "../src/lib/imeGuard"
import { hasConfiguredProvider, resolveModelConnectionState } from "../src/lib/modelConnectionState"
import { classifyPromptSendError, hasPartialAssistantOutput, mergeSuggestionIntoDraft } from "../src/lib/promptRecovery"
import { createPromptHistoryState } from "../src/lib/promptHistory"
import { createStreamingDeltaStore } from "../src/lib/streamingDeltaBuffer"
import { UiSlotRegistry } from "../src/slots/UiSlotRegistry"
import type { ApprovalMode, ChatTurn, ProviderConfigSnapshot, SentMessageSnapshot, SessionSnapshot, TypedBlock } from "../src/types"

const SRC_ROOT = resolve(import.meta.dir, "../src")

function collectLeafKeys(obj: Record<string, unknown>, prefix = ""): string[] {
  const keys: string[] = []
  for (const [k, v] of Object.entries(obj)) {
    const next = prefix ? `${prefix}.${k}` : k
    if (v && typeof v === "object" && !Array.isArray(v)) {
      keys.push(...collectLeafKeys(v as Record<string, unknown>, next))
    } else {
      keys.push(next)
    }
  }
  return keys.sort()
}

function createFakeDom() {
  const doc: Record<string, unknown> = {
    nodeType: 9,
    nodeName: "#document",
    addEventListener() {},
    removeEventListener() {},
    body: null as unknown as Record<string, unknown>,
    documentElement: null as unknown as Record<string, unknown>,
  }
  const makeNode = (nodeType: number, nodeName: string): Record<string, unknown> => {
    const attrs = new Map<string, string>()
    const node: Record<string, unknown> = {
      nodeType,
      nodeName,
      tagName: nodeType === 1 ? nodeName : undefined,
      ownerDocument: doc,
      parentNode: null,
      childNodes: [] as Array<Record<string, unknown>>,
      style: {},
      className: "",
      attrs,
      get firstChild() { return (this.childNodes as Array<Record<string, unknown>>)[0] ?? null },
      get lastChild() { const arr = this.childNodes as Array<Record<string, unknown>>; return arr[arr.length - 1] ?? null },
      get nextSibling() {
        const p = this.parentNode as { childNodes: Array<Record<string, unknown>> } | null
        if (!p) return null
        const idx = p.childNodes.indexOf(this)
        return idx >= 0 ? (p.childNodes[idx + 1] ?? null) : null
      },
      get textContent(): string {
        if (this.nodeType === 3) return String(this.nodeValue ?? "")
        return (this.childNodes as Array<{ textContent: string }>).map((c) => c.textContent).join("")
      },
      set textContent(val: string) {
        if (this.nodeType === 3) this.nodeValue = String(val ?? "")
        else {
          this.childNodes = []
          if (val) (this.appendChild as (c: Record<string, unknown>) => void)((doc.createTextNode as (t: string) => Record<string, unknown>)(String(val)))
        }
      },
      appendChild(child: Record<string, unknown>) {
        if (child.parentNode) (child.parentNode as { removeChild: (c: Record<string, unknown>) => void }).removeChild(child)
        child.parentNode = this
        ;(this.childNodes as Array<Record<string, unknown>>).push(child)
        return child
      },
      insertBefore(child: Record<string, unknown>, ref: Record<string, unknown> | null) {
        if (child.parentNode) (child.parentNode as { removeChild: (c: Record<string, unknown>) => void }).removeChild(child)
        if (!ref) return (this.appendChild as (c: Record<string, unknown>) => Record<string, unknown>)(child)
        const arr = this.childNodes as Array<Record<string, unknown>>
        const idx = arr.indexOf(ref)
        if (idx < 0) return (this.appendChild as (c: Record<string, unknown>) => Record<string, unknown>)(child)
        child.parentNode = this
        arr.splice(idx, 0, child)
        return child
      },
      removeChild(child: Record<string, unknown>) {
        const arr = this.childNodes as Array<Record<string, unknown>>
        const idx = arr.indexOf(child)
        if (idx >= 0) {
          arr.splice(idx, 1)
          child.parentNode = null
        }
        return child
      },
      setAttribute(name: string, val: string) { attrs.set(name, String(val)); if (name === "class") this.className = String(val) },
      getAttribute(name: string) { return attrs.get(name) ?? null },
      removeAttribute(name: string) { attrs.delete(name) },
      addEventListener() {},
      removeEventListener() {},
      focus() {},
      blur() {},
    }
    return node
  }
  doc.createElement = (tag: string) => makeNode(1, tag.toUpperCase())
  doc.createElementNS = (_ns: string, tag: string) => makeNode(1, tag.toUpperCase())
  doc.createTextNode = (t: string) => Object.assign(makeNode(3, "#text"), { nodeValue: String(t ?? "") })
  doc.createComment = (t: string) => Object.assign(makeNode(8, "#comment"), { nodeValue: String(t ?? "") })
  doc.documentElement = (doc.createElement as (t: string) => Record<string, unknown>)("html")
  doc.body = (doc.createElement as (t: string) => Record<string, unknown>)("body")
  ;((doc.documentElement as Record<string, unknown>).appendChild as (c: Record<string, unknown>) => void)(doc.body as Record<string, unknown>)
  const win = {
    document: doc,
    window: null as unknown,
    navigator: { userAgent: "bun", platform: "Win32" },
    Node: { ELEMENT_NODE: 1, TEXT_NODE: 3, COMMENT_NODE: 8, DOCUMENT_NODE: 9 },
    HTMLElement: function HTMLElement() {},
    HTMLIFrameElement: function HTMLIFrameElement() {},
    Element: function Element() {},
    setTimeout: globalThis.setTimeout.bind(globalThis),
    clearTimeout: globalThis.clearTimeout.bind(globalThis),
    requestAnimationFrame: (cb: (t: number) => void) => globalThis.setTimeout(() => cb(Date.now()), 0),
    cancelAnimationFrame: (id: number) => globalThis.clearTimeout(id),
    addEventListener() {},
    removeEventListener() {},
  }
  win.window = win
  doc.defaultView = win
  return { doc, win }
}

async function runWithHook<T>(useHook: () => T, body: (getCurrent: () => T) => Promise<void>) {
  const g = globalThis as Record<string, unknown>
  const keys = ["window", "document", "Node", "HTMLElement", "HTMLIFrameElement", "Element", "IS_REACT_ACT_ENVIRONMENT"] as const
  const had = new Map<string, boolean>()
  const prev = new Map<string, unknown>()
  for (const k of keys) {
    had.set(k, k in g)
    prev.set(k, g[k])
  }
  const { doc, win } = createFakeDom()
  g.window = win
  g.document = doc
  g.Node = win.Node
  g.HTMLElement = win.HTMLElement
  g.HTMLIFrameElement = win.HTMLIFrameElement
  g.Element = win.Element
  g.IS_REACT_ACT_ENVIRONMENT = true
  let root: ReturnType<typeof createRoot> | null = null
  try {
    const container = (doc.createElement as (t: string) => Record<string, unknown>)("div")
    ;((doc.body as Record<string, unknown>).appendChild as (c: Record<string, unknown>) => void)(container)
    let current!: T
    function Harness() {
      current = useHook()
      return null
    }
    root = createRoot(container as unknown as Element)
    await act(async () => { root!.render(React.createElement(Harness)) })
    await body(() => current)
  } finally {
    try {
      if (root) await act(async () => { root!.unmount() })
    } finally {
      for (const k of keys) {
        if (had.get(k)) g[k] = prev.get(k)
        else delete g[k]
      }
    }
  }
}

describe("W03 Session Reliability & Honest Status Invariants (D01, D02, D03, D04, D08)", () => {
  test("i18n zh-CN and en bundles maintain strict 1:1 leaf key parity", () => {
    const zhKeys = collectLeafKeys(zhCN as unknown as Record<string, unknown>)
    const enKeys = collectLeafKeys(en as unknown as Record<string, unknown>)
    expect(zhKeys).toEqual(enKeys)
    expect((zhCN.permissions as Record<string, unknown>).manual).toBeDefined()
    expect(((zhCN.permissions as Record<string, Record<string, string>>).manual).label).toBe("逐次询问")
    expect((zhCN.permissions as Record<string, string>).switching).toBe("切换中")
  })

  test("D01: PermissionDropdownButton renders unified '逐次询问' and locks with '切换中' while switching", async () => {
    const prevLang = i18n.language
    await i18n.changeLanguage("zh-CN")
    try {
      const idleHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <TooltipProvider>
            <PermissionDropdownButton approvalMode="manual" onSelectApprovalMode={() => {}} />
          </TooltipProvider>
        </I18nextProvider>,
      )
      expect(idleHtml).toContain("逐次询问")
      expect(idleHtml).not.toContain("仅可查看")
      expect(idleHtml).not.toContain('aria-busy="true"')

      const switchingHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <TooltipProvider>
            <PermissionDropdownButton approvalMode="safe" switching onSelectApprovalMode={() => {}} />
          </TooltipProvider>
        </I18nextProvider>,
      )
      expect(switchingHtml).toContain("切换中")
      expect(switchingHtml).toContain('aria-busy="true"')
      expect(switchingHtml).toMatch(/\sdisabled(?:=""|(?=\s|>))/)
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("D01: useSessionActions never optimistically overwrites approvalMode or mode on 503 and commits only server-confirmed SessionSnapshot", async () => {
    const toasts: string[] = []
    let resolveApproval!: (snap: SessionSnapshot) => void
    let rejectApproval!: (err: Error) => void
    let approvalCalls = 0
    let modeCalls = 0

    const mockClient = {
      setApprovalMode: async (next: ApprovalMode) => {
        approvalCalls += 1
        return await new Promise<SessionSnapshot>((res, rej) => {
          resolveApproval = res
          rejectApproval = rej
          void next
        })
      },
      setMode: async () => {
        modeCalls += 1
        throw new HttpStatusError(503, "Service Unavailable")
      },
    } as unknown as DesktopDaemonClient

    const makeHook = () => {
      const [approvalMode, setApprovalMode] = useState<ApprovalMode>("safe")
      const [mode, setMode] = useState<"standard" | "ptc">("standard")
      const session = {
        approvalMode,
        mode,
        busy: false,
        compacting: false,
        planMode: false,
        activeGoal: null,
        activeSessionId: "s-1",
        activeWorkspacePath: "/ws",
        workspaces: [],
        turns: [],
        stats: { turns: 0, contextLimit: 128000 },
        config: null,
        model: "gpt-5",
        teamCollaborationEnabled: false,
        interruptedTurn: null,
        streamingStore: createStreamingDeltaStore(),
        refs: {
          activeSessionIdRef: { current: "s-1" },
          sessionDataEpochRef: { current: 0 },
          explicitNewSessionRef: { current: false },
          promptHistoryStateRef: { current: createPromptHistoryState() },
        },
        set: {
          setApprovalMode,
          setMode,
          setCompacting: () => {},
          setTurns: () => {},
          setSettings: () => {},
          setPlanMode: () => {},
          setReasoningEffort: () => {},
          setSessions: () => {},
          setTeamCollaborationEnabled: () => {},
          setActiveNodeId: () => {},
          setHarnessLoading: () => {},
          setCanRedo: () => {},
          setInterruptedTurn: () => {},
          setActiveGoal: () => {},
        },
        patchState: () => {},
        applySnapshot: (snap: SessionSnapshot) => {
          if (snap.approvalMode) setApprovalMode(snap.approvalMode as ApprovalMode)
          if (snap.mode) setMode(snap.mode as "standard" | "ptc")
        },
      }
      const actions = useSessionActions({
        client: mockClient,
        t: ((k: string, opts?: Record<string, unknown>) => `${k}${opts ? JSON.stringify(opts) : ""}`) as never,
        connected: true,
        session: session as never,
        goalDraft: "",
        isNearBottomRef: { current: true },
        chatBottomRef: { current: null },
        handleSendRef: { current: async () => {} },
        resetWorkspaceScopedState: () => {},
        connectDaemon: async () => {},
        hydrateA2uiFromResumeTurns: () => {},
        setComposerText: () => {},
        showToast: (m) => toasts.push(m),
        setNavPage: () => {},
        setWorkbenchTab: () => {},
        setRightDockOpen: () => {},
        setShowScrollDown: () => {},
        setQuotedSnippets: () => {},
        setMentionedFiles: () => {},
        setPastedTexts: () => {},
        setAttachments: () => {},
        setSideQuestionQuote: () => {},
        setSideQuestionTurns: () => {},
        setExpandedCompactIds: () => {},
        setEffortMenuOpen: () => {},
        setTeamDisableConfirmOpen: () => {},
        setGoalEditing: () => {},
      })
      return { approvalMode, mode, actions }
    }

    await runWithHook(makeHook, async (get) => {
      // 1. In-flight approval change: locks with approvalSwitching=true, keeps previous value "safe", ignores duplicate clicks
      let pendingPromise!: Promise<void>
      await act(async () => {
        pendingPromise = get().actions.handleApprovalModeChange("auto")
      })
      expect(get().actions.approvalSwitching).toBe(true)
      expect(get().approvalMode).toBe("safe")

      // Duplicate click while switching is ignored
      await act(async () => {
        await get().actions.handleApprovalModeChange("manual")
      })
      expect(approvalCalls).toBe(1)

      // 503 failure keeps previous value "safe" and releases lock
      await act(async () => {
        rejectApproval(new HttpStatusError(503, "HTTP 503"))
        await pendingPromise
      })
      expect(get().approvalMode).toBe("safe")
      expect(get().actions.approvalSwitching).toBe(false)
      expect(toasts.some((m) => m.includes("permissionSwitchFailed"))).toBe(true)

      // 2. Server-confirmed snapshot updates state to "manual"
      await act(async () => {
        pendingPromise = get().actions.handleApprovalModeChange("manual")
      })
      expect(get().approvalMode).toBe("safe")
      await act(async () => {
        resolveApproval({ workspace: "/ws", workspaceName: "ws", mode: "standard", approvalMode: "manual", busy: false, configured: true, provider: "openai", protocol: "chat", contextTokens: 0, contextLimit: 128000, modifiedFiles: [], mcpServers: [], pendingApprovals: [] })
        await pendingPromise
      })
      expect(get().approvalMode).toBe("manual")
      expect(get().actions.approvalSwitching).toBe(false)

      // 3. Mode change 503 keeps previous mode "standard"
      await act(async () => {
        await get().actions.handleModeChange("ptc")
      })
      expect(modeCalls).toBe(1)
      expect(get().mode).toBe("standard")
      expect(get().actions.modeSwitching).toBe(false)
    })
  })

  test("D02 & D08: 5-state model connection enum rejects fake configured state, hides green dot when unconfigured, and avoids 748px table overflow", async () => {
    const unconf: ProviderConfigSnapshot = {
      configured: false, workspace: "/ws", provider: "openai", protocol: "chat",
      model: null, baseUrl: null, apiKeyConfigured: false, apiKeyMasked: "", profiles: [],
    }
    const conf: ProviderConfigSnapshot = { ...unconf, configured: true, model: "gpt-5", baseUrl: "https://api.openai.com/v1", apiKeyConfigured: true }

    expect(hasConfiguredProvider(unconf)).toBe(false)
    expect(resolveModelConnectionState({ connected: true, config: unconf, activeModel: "claude-sonnet-5-5" })).toBe("unconfigured")
    expect(resolveModelConnectionState({ connected: true, config: null, activeModel: "gpt-5" })).toBe("unknown")
    expect(resolveModelConnectionState({ connected: false, config: conf, activeModel: "gpt-5" })).toBe("unknown")
    expect(resolveModelConnectionState({ connected: true, config: conf, activeModel: "gpt-5" })).toBe("configured_unverified")
    expect(resolveModelConnectionState({ connected: true, config: conf, activeModel: "gpt-5", probeResult: { status: "verified" } })).toBe("verified")
    expect(resolveModelConnectionState({ connected: true, config: conf, activeModel: "gpt-5", probeResult: { status: "failed", error: "401" } })).toBe("failed")

    const prevLang = i18n.language
    await i18n.changeLanguage("zh-CN")
    try {
      const unconfHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <ModelsAndRuntimesPanel
            client={{ request: async () => ({}) } as never}
            connected
            config={unconf}
            activeModel="claude-sonnet-5-5"
            activeProtocol="chat"
            activeEffort="medium"
            onSelectModel={async () => {}}
            onFetchModels={async () => ({ models: [] })}
          />
        </I18nextProvider>,
      )
      expect(unconfHtml).toContain('data-connection-state="unconfigured"')
      expect(unconfHtml).toContain("未配置模型")
      expect(unconfHtml).not.toContain("claude-sonnet-5-5")
      expect(unconfHtml).not.toContain("--ai4j-success-solid")
      expect(unconfHtml).not.toContain("bg-emerald-500")
      expect(unconfHtml).not.toContain('data-testid="provider-model-group-primary-active"')
      expect(unconfHtml).toContain('data-testid="add-provider-btn"')
      expect(unconfHtml).not.toContain('data-testid="unconfigured-add-connection-btn"')
      expect((unconfHtml.match(/<span>添加供应商<\/span>/g) ?? []).length).toBe(1)
      expect(unconfHtml).not.toContain('data-testid="models-advanced-toggle"')

      // ModelConfigPopover also refuses to show cached model name when unconfigured
      const popoverHtml = renderToStaticMarkup(
        <I18nextProvider i18n={i18n}>
          <TooltipProvider>
            <ModelConfigPopover
              open={false} onToggle={() => {}} onClose={() => {}}
              model="claude-sonnet-5-5" protocol="chat" reasoningEffort="medium"
              config={unconf} onSetReasoning={() => {}} onSelectModel={async () => {}}
              onFetchModels={async () => ({ models: [] })} onOpenModelsPage={() => {}}
            />
          </TooltipProvider>
        </I18nextProvider>,
      )
      expect(popoverHtml).toContain('data-configured="false"')
      expect(popoverHtml).toContain("未配置模型")
      expect(popoverHtml).not.toContain("claude-sonnet-5-5")

      // ProviderModelGrid no longer hardcodes fixed 748px minWidth table columns
      const gridSrc = readFileSync(resolve(SRC_ROOT, "components/models/ProviderModelGrid.tsx"), "utf8")
      expect(gridSrc).not.toContain('minWidth: "210px"')
      expect(gridSrc).not.toMatch(/<DataGrid\b/)
    } finally {
      await i18n.changeLanguage(prevLang)
    }
  })

  test("D03: EmptyLandingHero hides suggestions when draft non-empty, suggestion fill preserves draft & attachments without auto-send, and IME guard blocks composition Enter", () => {
    const emptyHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <EmptyLandingHero
          harnessOverview={null} workspaceName="ai4j-sdk" activeWorkspacePath="/ws" activeWorkspaceBranch="main"
          gitChangedFilesCount={0} canRedo={false} redoing={false} busy={false} isMac={false} hasComposerDraft={false}
          composerCard={<div />} onOpenHarnessBrief={() => {}} onOpenRightWorkspaceFiles={() => {}} onRedo={() => {}} onSelectStarterPrompt={() => {}}
        />
      </I18nextProvider>,
    )
    expect(emptyHtml).toContain('data-testid="starter-prompts-list"')
    expect(emptyHtml).toContain('data-testid="starter-prompt-chip"')
    expect(emptyHtml).not.toContain("hover:-translate-y")

    const withDraftHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <EmptyLandingHero
          harnessOverview={null} workspaceName="ai4j-sdk" activeWorkspacePath="/ws" activeWorkspaceBranch="main"
          gitChangedFilesCount={0} canRedo={false} redoing={false} busy={false} isMac={false} hasComposerDraft={true}
          composerCard={<div />} onOpenHarnessBrief={() => {}} onOpenRightWorkspaceFiles={() => {}} onRedo={() => {}} onSelectStarterPrompt={() => {}}
        />
      </I18nextProvider>,
    )
    expect(withDraftHtml).not.toContain('data-testid="starter-prompts-list"')

    expect(mergeSuggestionIntoDraft("", "梳理当前仓库模块边界")).toBe("梳理当前仓库模块边界")
    expect(mergeSuggestionIntoDraft("只看 ai4j-desktop：", "梳理当前仓库模块边界")).toBe("只看 ai4j-desktop：\n梳理当前仓库模块边界")

    // IME composition update keeps Enter blocked even if isComposing=false on rogue Enter keydown
    let clock = 100
    const guard = createImeCompositionGuard({ now: () => clock })
    guard.onCompositionUpdate()
    expect(guard.isComposing).toBe(true)
    expect(guard.shouldIgnoreKeyDown({ key: "Enter", keyCode: 13, isComposing: false })).toBe(true)
    expect(isImeComposingEvent({ key: "Enter", keyCode: 229 })).toBe(true)
    guard.onCompositionEnd(200)
    clock = 240
    expect(guard.shouldIgnoreKeyDown({ key: "Enter", keyCode: 13, isComposing: false })).toBe(true)
    clock = 320
    expect(guard.shouldIgnoreKeyDown({ key: "Enter", keyCode: 13, isComposing: false })).toBe(false)

    // InlineTokenComposer must NOT call resetIme() on Enter during active composition
    const inlineSrc = readFileSync(resolve(SRC_ROOT, "components/ai/InlineTokenComposer.tsx"), "utf8")
    expect(inlineSrc).toContain("!isEnterKeyboardEvent(e)")
    expect(inlineSrc).toContain("onCompositionUpdate")
  })

  test("D04: SentMessageSnapshot preserves attachments across 503 retry & edit, reconciles unknown acceptance via GET /session/prompt/{id}, and ChatTurnItem distinguishes all 3 failure states", async () => {
    expect(classifyPromptSendError(new HttpStatusError(503, "Service Unavailable"))).toBe("not_accepted")
    expect(classifyPromptSendError(new HttpStatusError(504, "Gateway Timeout"))).toBe("unknown_acceptance")
    expect(classifyPromptSendError(Object.assign(new Error("Request timed out"), { name: "TimeoutError" }))).toBe("unknown_acceptance")
    expect(hasPartialAssistantOutput({ text: "", thinking: "", tools: [], timeline: [] })).toBe(false)
    expect(hasPartialAssistantOutput({ text: "partial chunk", thinking: "", tools: [], timeline: [] })).toBe(true)

    const sendCalls: Array<{ input: string; attachments?: TypedBlock[]; clientRequestId?: string }> = []
    const statusCalls: string[] = []
    let nextSendMode: "fail503" | "timeout" | "ok" = "fail503"
    let statusResponse: { found: boolean; accepted: boolean; status: string; turnId?: string; output?: string } = {
      found: true, accepted: true, status: "running", turnId: "t-srv-42",
    }

    const mockClient = {
      sendPrompt: async (input: string, attachments?: TypedBlock[], _behavior = "queue", clientRequestId?: string) => {
        sendCalls.push({ input, attachments, clientRequestId })
        if (nextSendMode === "fail503") throw new HttpStatusError(503, "HTTP 503 Backend overloaded")
        if (nextSendMode === "timeout") throw Object.assign(new Error("Request timed out"), { name: "TimeoutError" })
        return { accepted: true, clientRequestId }
      },
      getPromptStatus: async (clientRequestId: string) => {
        statusCalls.push(clientRequestId)
        return { clientRequestId, ...statusResponse }
      },
    } as unknown as DesktopDaemonClient

    const makeHook = () => {
      const [turns, setTurns] = useState<ChatTurn[]>([])
      const [busy, setBusy] = useState(false)
      const session = {
        busy,
        turns,
        approvalMode: "safe" as ApprovalMode,
        activeWorkspacePath: "/ws/demo",
        skills: [],
        pluginCommands: [],
        mcpGateway: null,
        queuedPrompts: [],
        streamingStore: createStreamingDeltaStore(),
        refs: {
          promptHistoryStateRef: { current: createPromptHistoryState() },
          explicitNewSessionRef: { current: false },
          pendingOptRef: { current: null as { userId: string; assistantId: string; clientRequestId?: string } | null },
          liveStatusSeqRef: { current: 0 },
        },
        set: { setTurns, setBusy, setQueuedPrompts: () => {}, setHarnessOverview: () => {} },
      }
      const ctrl = useComposerController({
        client: mockClient,
        t: ((k: string) => k) as never,
        connected: true,
        session: session as never,
        datasets: [],
        composerRef: { current: null },
        isNearBottomRef: { current: true },
        slashActionsRef: { current: { onNewSession: async () => {}, onUndo: async () => {}, onExportMarkdown: async () => {}, onCompact: async () => {}, onTogglePlanMode: async () => {}, onModeChange: async () => {}, onShowSecretEntry: () => {} } },
        ensureDatasetMounted: () => {},
        maybeRequestNotificationPermission: () => {},
        showToast: () => {},
        setNavPage: () => {},
        setWorkbenchTab: () => {},
        setRightDockTab: () => {},
        setRightDockOpen: () => {},
        setShowScrollDown: () => {},
      })
      return { ctrl, turns, busy, setBusy }
    }

    const att: TypedBlock = { type: "DOCUMENT", name: "spec.pdf", path: "/uploads/spec.pdf", mimeType: "application/pdf", sizeBytes: 1024 }

    await runWithHook(makeHook, async (get) => {
      // D03: Filling a suggestion when draft + attachment exist NEVER auto-sends or drops draft/attachments
      await act(async () => {
        get().ctrl.setInput("请结合附件审查")
        get().ctrl.setAttachments([att])
      })
      await act(async () => {
        get().ctrl.handleFillSuggestion("列出所有风险点")
      })
      expect(sendCalls.length).toBe(0)
      expect(get().ctrl.input).toBe("请结合附件审查\n列出所有风险点")
      expect(get().ctrl.attachments.length).toBe(1)

      // Programmatic overrideText does NOT silently steal pending attachments
      nextSendMode = "ok"
      await act(async () => {
        await get().ctrl.handleSend("继续执行")
      })
      expect(sendCalls.length).toBe(1)
      expect(sendCalls[0].attachments).toEqual([])
      expect(get().ctrl.attachments.length).toBe(1)

      // Mark previous turn idle (simulating turn.completed) before testing D04 active-turn 503 failure
      await act(async () => { get().setBusy(false) })

      // D04(a): Send with attachment fails with 503 -> SentMessageSnapshot preserves attachment, Retry resends intact, Edit restores both
      nextSendMode = "fail503"
      await act(async () => {
        await get().ctrl.handleSend()
      })
      expect(get().ctrl.attachments.length).toBe(0)
      const failedAssistant = get().turns[get().turns.length - 1]
      expect(failedAssistant.failureKind).toBe("not_accepted")
      expect(failedAssistant.sentSnapshot?.attachments.length).toBe(1)
      expect(failedAssistant.sentSnapshot?.attachments[0].name).toBe("spec.pdf")
      const originalReqId = failedAssistant.sentSnapshot!.clientRequestId

      // Edit restores BOTH text and attachment
      await act(async () => {
        get().ctrl.handleEditSnapshot(failedAssistant.sentSnapshot!)
      })
      expect(get().ctrl.input).toContain("请结合附件审查")
      expect(get().ctrl.attachments.length).toBe(1)
      expect(get().ctrl.attachments[0].name).toBe("spec.pdf")

      // Retry original snapshot resends WITH attachment and reuses clientRequestId without duplicating user turn
      nextSendMode = "ok"
      const turnCountBeforeRetry = get().turns.length
      await act(async () => {
        get().ctrl.handleRetrySnapshot(failedAssistant.sentSnapshot!, { replaceAssistantTurnId: failedAssistant.id })
      })
      expect(get().turns.length).toBe(turnCountBeforeRetry)
      const retryCall = sendCalls[sendCalls.length - 1]
      expect(retryCall.clientRequestId).toBe(originalReqId)
      expect(retryCall.attachments?.length).toBe(1)
      expect(retryCall.attachments?.[0].name).toBe("spec.pdf")

      // Mark retry turn idle before testing D04(b) timeout reconciliation
      await act(async () => { get().setBusy(false) })

      // D04(b): Timeout / dropped ack -> reconciles via GET /session/prompt/{clientRequestId} and reattaches WITHOUT duplicate send!
      nextSendMode = "timeout"
      statusResponse = { found: true, accepted: true, status: "running", turnId: "t-srv-42" }
      const sendsBeforeTimeout = sendCalls.length
      await act(async () => {
        get().ctrl.setInput("检查部署状态")
      })
      await act(async () => {
        await get().ctrl.handleSend()
        await Promise.resolve()
        await Promise.resolve()
      })
      expect(sendCalls.length).toBe(sendsBeforeTimeout + 1)
      expect(statusCalls.length).toBe(1)
      expect(statusCalls[0]).toBe(sendCalls[sendCalls.length - 1].clientRequestId)
      const reconciledTurn = get().turns[get().turns.length - 1]
      expect(reconciledTurn.id).toBe("t-srv-42-a")
      expect(reconciledTurn.streaming).toBe(true)
      expect(reconciledTurn.error).toBeUndefined()
    })

    // ChatTurnItem renders distinct actions for all 3 D04 failure kinds
    const snap: SentMessageSnapshot = {
      clientRequestId: "req-ui-1", rawText: "Analyze spec", text: "Analyze spec",
      attachments: [att], mentionedFiles: [], quotedSnippets: [], selectedSkills: [],
      approvalMode: "safe", workspacePath: "/ws", createdAtMs: 1,
    }
    const baseTurnProps = {
      streamingStore: createStreamingDeltaStore(), busy: false, chatProcessMode: "concise" as const,
      skillsByName: new Map(), slotRegistry: new UiSlotRegistry(), sharedSlotProps: {},
      onToggleCompact: () => {}, onCopyTurnText: () => {}, onRequestRewind: () => {}, onRequestFork: () => {},
      onEditResend: () => {}, onRegenerate: () => {}, onContinueErrorTurn: () => {},
      onRetrySnapshot: () => {}, onEditSnapshot: () => {}, onReconcileTurn: () => {},
      onToggleFeedback: () => {}, onToggleUsage: () => {}, onDisablePlugin: () => {},
      onOpenWorkspaceFile: () => {}, onOpenInApp: () => {}, resolveRawFileUrl: (p: string) => p,
      onZoomImage: () => {}, onPreviewDeliverable: () => {}, turnSpacingClass: "",
      hasFollowingAssistant: false, precedingUserPrompt: "Analyze spec", precedingSentSnapshot: snap,
      inheritedContexts: [], isLatestAssistant: true, turnDeliverables: [], expandedCompact: false, copied: false, usageOpen: false,
    }
    const notAcceptedHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <ChatTurnItem {...baseTurnProps} turn={{ id: "a1", role: "assistant", text: "", timestamp: "12:00", error: "HTTP 503", failureKind: "not_accepted", sentSnapshot: snap }} />
      </I18nextProvider>,
    )
    expect(notAcceptedHtml).toContain('data-failure-kind="not_accepted"')
    expect(notAcceptedHtml).toContain('data-testid="turn-retry-original-btn"')
    expect(notAcceptedHtml).toContain('data-testid="turn-edit-original-btn"')
    expect(notAcceptedHtml).not.toContain('data-testid="turn-continue-generating-btn"')

    const unknownHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <ChatTurnItem {...baseTurnProps} turn={{ id: "a2", role: "assistant", text: "", timestamp: "12:00", error: "Timeout", failureKind: "unknown_acceptance", sentSnapshot: snap }} />
      </I18nextProvider>,
    )
    expect(unknownHtml).toContain('data-failure-kind="unknown_acceptance"')
    expect(unknownHtml).toContain('data-testid="turn-reconcile-status-btn"')
    expect(unknownHtml).toContain('data-testid="turn-edit-original-btn"')
    expect(unknownHtml).not.toContain('data-testid="turn-continue-generating-btn"')

    const partialHtml = renderToStaticMarkup(
      <I18nextProvider i18n={i18n}>
        <ChatTurnItem {...baseTurnProps} turn={{ id: "a3", role: "assistant", text: "Halfway answer...", timestamp: "12:00", error: "Stream dropped", failureKind: "partial_interrupted", sentSnapshot: snap }} />
      </I18nextProvider>,
    )
    expect(partialHtml).toContain('data-failure-kind="partial_interrupted"')
    expect(partialHtml).toContain('data-testid="turn-continue-generating-btn"')
    expect(partialHtml).not.toContain('data-testid="turn-retry-original-btn"')
  })

  test("D04 F-01/F-03: server-accepted failure retries with fresh clientRequestId, duplicate POST reconciles without hanging, and manual reconcile preserves userId", async () => {
    const att: TypedBlock = { type: "DOCUMENT", name: "architecture.pdf", path: "/uploads/architecture.pdf", mimeType: "application/pdf", sizeBytes: 2048 }
    const sendCalls: Array<{ input: string; attachments?: TypedBlock[]; clientRequestId?: string }> = []
    let sendReply: Record<string, unknown> = { accepted: true, duplicate: false, status: "accepted" }
    let statusReply: Record<string, unknown> = { found: true, accepted: true, status: "accepted" }

    const mockClient = {
      sendPrompt: async (input: string, attachments?: TypedBlock[], _behavior = "queue", clientRequestId?: string) => {
        sendCalls.push({ input, attachments, clientRequestId })
        return { clientRequestId, ...sendReply }
      },
      getPromptStatus: async (clientRequestId: string) => ({ clientRequestId, ...statusReply }),
    } as unknown as DesktopDaemonClient

    const pendingOptBox = { current: null as { userId: string; assistantId: string; clientRequestId?: string } | null }
    const makeHook = () => {
      const [turns, setTurns] = useState<ChatTurn[]>([])
      const [busy, setBusy] = useState(false)
      const session = {
        busy, turns, approvalMode: "safe" as ApprovalMode, activeWorkspacePath: "/ws/demo",
        skills: [], pluginCommands: [], mcpGateway: null, queuedPrompts: [],
        streamingStore: createStreamingDeltaStore(),
        refs: {
          promptHistoryStateRef: { current: createPromptHistoryState() },
          explicitNewSessionRef: { current: false },
          pendingOptRef: pendingOptBox,
          liveStatusSeqRef: { current: 0 },
        },
        set: { setTurns, setBusy, setQueuedPrompts: () => {}, setHarnessOverview: () => {} },
      }
      const ctrl = useComposerController({
        client: mockClient, t: ((k: string) => k) as never, connected: true, session: session as never, datasets: [],
        composerRef: { current: null }, isNearBottomRef: { current: true },
        slashActionsRef: { current: { onNewSession: async () => {}, onUndo: async () => {}, onExportMarkdown: async () => {}, onCompact: async () => {}, onTogglePlanMode: async () => {}, onModeChange: async () => {}, onShowSecretEntry: () => {} } },
        ensureDatasetMounted: () => {}, maybeRequestNotificationPermission: () => {}, showToast: () => {},
        setNavPage: () => {}, setWorkbenchTab: () => {}, setRightDockTab: () => {}, setRightDockOpen: () => {}, setShowScrollDown: () => {},
      })
      return { ctrl, turns, setTurns, busy, setBusy }
    }

    await runWithHook(makeHook, async (get) => {
      // F-01(a): Server accepted prompt, then upstream failed before first token (serverAccepted=true, failureKind=not_accepted).
      // Retrying via handleRetrySnapshot MUST mint a fresh clientRequestId while preserving attachments & without duplicating user turn.
      await act(async () => {
        get().ctrl.setInput("检查架构文档")
        get().ctrl.setAttachments([att])
      })
      await act(async () => {
        await get().ctrl.handleSend()
      })
      const firstReqId = sendCalls[0].clientRequestId!
      const assistantTurnId = get().turns[get().turns.length - 1].id
      const userTurnId = get().turns[get().turns.length - 2].id

      // Simulate SSE onTurnFail (upstream 401 before first token -> serverAccepted: true, failureKind: "not_accepted")
      await act(async () => {
        get().setBusy(false)
        pendingOptBox.current = null
        get().setTurns((prev) => prev.map((it) => (it.id === assistantTurnId ? { ...it, streaming: false, error: "Upstream 401", failureKind: "not_accepted", serverAccepted: true } : it)))
      })

      const turnsBeforeRetry = get().turns.length
      const failedTurn = get().turns[get().turns.length - 1]
      await act(async () => {
        await get().ctrl.handleRetrySnapshot(failedTurn.sentSnapshot!, { replaceAssistantTurnId: failedTurn.id })
      })
      expect(get().turns.length).toBe(turnsBeforeRetry)
      expect(sendCalls.length).toBe(2)
      expect(sendCalls[1].clientRequestId).not.toBe(firstReqId)
      expect(sendCalls[1].attachments?.length).toBe(1)
      expect(sendCalls[1].attachments?.[0].name).toBe("architecture.pdf")
      expect(get().turns.find((it) => it.id === userTurnId)?.sentSnapshot?.clientRequestId).toBe(sendCalls[1].clientRequestId)

      // F-01(b): Duplicate replay from POST /session/prompt with terminal "failed" or "completed" MUST reconcile immediately (never hang in busy/streaming)
      await act(async () => { get().setBusy(false) })
      sendReply = { accepted: true, duplicate: true, status: "failed", partialOutput: false, error: "Upstream 429 rate limit" }
      await act(async () => {
        await get().ctrl.handleSend({ snapshot: failedTurn.sentSnapshot!, reuseClientRequestId: firstReqId, replaceAssistantTurnId: assistantTurnId })
      })
      expect(get().busy).toBe(false)
      expect(pendingOptBox.current).toBeNull()
      const dupFailedTurn = get().turns.find((it) => it.id === assistantTurnId)!
      expect(dupFailedTurn.streaming).toBe(false)
      expect(dupFailedTurn.serverAccepted).toBe(true)
      expect(dupFailedTurn.failureKind).toBe("not_accepted")
      expect(dupFailedTurn.error).toBe("Upstream 429 rate limit")

      sendReply = { accepted: true, duplicate: true, status: "completed", turnId: "t-dup-done", output: "Already completed on server." }
      await act(async () => {
        await get().ctrl.handleSend({ snapshot: failedTurn.sentSnapshot!, reuseClientRequestId: firstReqId, replaceAssistantTurnId: assistantTurnId })
      })
      expect(get().busy).toBe(false)
      expect(pendingOptBox.current).toBeNull()
      expect(get().turns.some((it) => it.id === "t-dup-done-u")).toBe(true)
      const dupDoneTurn = get().turns.find((it) => it.id === "t-dup-done-a")!
      expect(dupDoneTurn.streaming).toBe(false)
      expect(dupDoneTurn.text).toBe("Already completed on server.")

      // F-03: Manual handleReconcileTurn resolves preceding userId both BEFORE turn.started (restores pendingOptRef) and AFTER turn.started (renames opt-u -> turnId-u)
      const manualSnap: SentMessageSnapshot = {
        clientRequestId: "req-manual-rec-1", rawText: "Manual reconcile check", text: "Manual reconcile check",
        attachments: [att], mentionedFiles: [], quotedSnippets: [], selectedSkills: [],
        approvalMode: "safe", workspacePath: "/ws/demo", createdAtMs: 1,
      }
      await act(async () => {
        get().setBusy(false)
        pendingOptBox.current = null
        get().setTurns([
          { id: "opt-9-u", role: "user", text: manualSnap.text, attachments: [att], timestamp: "12:01", sentSnapshot: manualSnap, clientRequestId: manualSnap.clientRequestId },
          { id: "opt-9-a", role: "assistant", text: "", timestamp: "12:01", streaming: false, error: "Timed out", failureKind: "unknown_acceptance", sentSnapshot: manualSnap, clientRequestId: manualSnap.clientRequestId },
        ])
      })

      // F-03(a): Server reports accepted (no turnId yet) -> pendingOptRef MUST be populated with opt-9-u / opt-9-a
      statusReply = { found: true, accepted: true, status: "accepted" }
      await act(async () => {
        await get().ctrl.handleReconcileTurn("opt-9-a", manualSnap)
      })
      expect(get().busy).toBe(true)
      expect(pendingOptBox.current).toEqual({ userId: "opt-9-u", assistantId: "opt-9-a", clientRequestId: "req-manual-rec-1" })
      expect(get().turns.find((it) => it.id === "opt-9-a")?.streaming).toBe(true)

      // F-03(b): Server reports running WITH turnId -> BOTH opt-9-u and opt-9-a MUST be renamed to t-manual-77-u / t-manual-77-a
      statusReply = { found: true, accepted: true, status: "running", turnId: "t-manual-77" }
      await act(async () => {
        await get().ctrl.handleReconcileTurn("opt-9-a", manualSnap)
      })
      expect(pendingOptBox.current).toBeNull()
      expect(get().turns.some((it) => it.id === "t-manual-77-u")).toBe(true)
      expect(get().turns.some((it) => it.id === "t-manual-77-a")).toBe(true)
      expect(get().turns.some((it) => it.id === "opt-9-u")).toBe(false)
    })
  })
})

import type React from "react"
import { useCallback, useEffect, useMemo, useRef, useState, type Dispatch, type MutableRefObject, type SetStateAction } from "react"
import type { TFunction } from "i18next"
import type { A2aExpertServiceRecord } from "@/api/a2aDirectoryClient"
import type { DesktopDaemonClient } from "@/api/client"
import type { SelectedSkillChip, SlashCmdItem } from "@/components/ai/ComposerParts"
import type { InlineTokenComposerHandle, InlineTokenData } from "@/components/ai/InlineTokenComposer"
import { getBuiltinSlashCmds } from "@/components/workbench/studioMeta"
import { makeId, runWithToast, toErrMsg, useLatestRef } from "@/hooks/hookUtils"
import type { AppSessionState } from "@/hooks/useAppSessionState"
import { filterDatasetsByHashQuery, matchHashKnowledgeTrigger } from "@/lib/knowledgeUtils"
import { recordPromptHistory } from "@/lib/promptHistory"
import { classifyPromptSendError, cloneSentSnapshot, mergeSuggestionIntoDraft } from "@/lib/promptRecovery"
import { appendSteerToLatestAssistantTurn } from "@/lib/sseTurnReducers"
import { hhmm } from "@/lib/trajectoryHydrator"
import type { AgentMode, FileSearchItem, McpGatewaySnapshot, NavPage, PastedTextChip, QueuedPromptItem, QuotedSnippet, RightDockTab, SentMessageSnapshot, TypedBlock, WorkbenchTab } from "@/types"
import type { DatasetView } from "@/types/knowledge"

export interface SendPromptOptions {
  overrideText?: string
  snapshot?: SentMessageSnapshot
  reuseClientRequestId?: string
  replaceAssistantTurnId?: string
}

export interface ComposerSlashActions {
  onNewSession: () => Promise<void>, onUndo: () => Promise<void>, onExportMarkdown: () => Promise<void>
  onCompact: (focus?: string) => Promise<void>, onTogglePlanMode: (enabled?: boolean) => Promise<void>
  onModeChange: (mode: AgentMode) => Promise<void>, onShowSecretEntry: () => void
}
export interface UseComposerControllerParams {
  client: DesktopDaemonClient, t: TFunction, connected: boolean, session: AppSessionState, datasets: DatasetView[]
  expertServices?: A2aExpertServiceRecord[]
  composerRef: MutableRefObject<InlineTokenComposerHandle | null>, isNearBottomRef: MutableRefObject<boolean>
  slashActionsRef: MutableRefObject<ComposerSlashActions>, ensureDatasetMounted: (datasetId: string) => Promise<void> | void
  maybeRequestNotificationPermission: () => void, showToast: (msg: string) => void
  setNavPage: Dispatch<SetStateAction<NavPage>>, setWorkbenchTab: Dispatch<SetStateAction<WorkbenchTab>>
  setRightDockTab: Dispatch<SetStateAction<RightDockTab>>, setRightDockOpen: Dispatch<SetStateAction<boolean>>
  setShowScrollDown: Dispatch<SetStateAction<boolean>>, onClearPersistedDraft?: () => void
  onFocusChatPane?: () => void
}

const NAV_SLASH_MAP: Record<string, NavPage> = {
  "/settings": "settings", "/setting": "settings", "/memory": "memory", "/memories": "memory",
  "/models": "models", "/model": "models", "/plugins": "plugins", "/plugin": "plugins",
}
const VALID_MODES = new Set<string>(["standard", "build", "minimal", "ptc", "creator"])
const OFFLINE_PREVIEW_REPLY =
  "当前处于**离线预览模式**，未检测到本地 `ai4j-cli` Daemon。\n\n请用以下命令一键启动并自动连接：\n```powershell\njava -jar ai4j-cli/target/ai4j-cli-2.8.2-SNAPSHOT-jar-with-dependencies.jar desktop\n```"

const findPrecedingUserTurnId = (turns: ReadonlyArray<{ id: string; role: string }>, assistantId: string): string | undefined => {
  const idx = turns.findIndex((it) => it.id === assistantId)
  return idx > 0 && turns[idx - 1]?.role === "user" ? turns[idx - 1].id : undefined
}

export interface ComposerExpertMentionItem {
  group: "experts"
  groupLabel: string
  serviceId: string
  name: string
  executionHost: string
  status: A2aExpertServiceRecord["status"]
  shareMode: A2aExpertServiceRecord["shareMode"]
  allowedTools: string[]
  mentionValue: string
}

export function filterExpertMentions(
  services: ReadonlyArray<A2aExpertServiceRecord> | undefined,
  query: string,
  groupLabel = "专家",
): ComposerExpertMentionItem[] {
  const q = query.trim().toLowerCase()
  return (services ?? [])
    .filter((svc) => !q || svc.name.toLowerCase().includes(q) || svc.serviceId.toLowerCase().includes(q) || `expert:${svc.serviceId.toLowerCase()}`.includes(q))
    .map((svc) => ({
      group: "experts",
      groupLabel,
      serviceId: svc.serviceId,
      name: svc.name,
      executionHost: svc.executionHost,
      status: svc.status,
      shareMode: svc.shareMode,
      allowedTools: svc.allowedTools,
      mentionValue: `expert:${svc.serviceId}`,
    }))
}

const filterMcpServers = (servers: McpGatewaySnapshot["servers"] | undefined, q: string) =>
  (servers ?? [])
    .filter((s) => (s.connected || s.enabled) && (!q || s.name.toLowerCase().includes(q) || `mcp:${s.name.toLowerCase()}`.includes(q)))
    .map((s) => ({ name: s.name, desc: s.toolCount > 0 ? `${s.toolCount} tools ${s.transport}` : s.transport || "MCP" }))

const readFileDataUrl = (file: File) =>
  new Promise<string>((resolve) => {
    const reader = new FileReader()
    reader.onload = () => resolve(String(reader.result || ""))
    reader.onerror = () => resolve("")
    reader.readAsDataURL(file)
  })

async function buildFileBlock(file: File, connected: boolean, client: DesktopDaemonClient): Promise<TypedBlock> {
  const mime = file.type || "application/octet-stream"
  const isImg = mime.startsWith("image/")
  const type: TypedBlock["type"] = isImg ? "IMAGE" : mime.startsWith("audio/") ? "AUDIO" : mime.startsWith("video/") ? "VIDEO" : "DOCUMENT"
  const dataUrl = await readFileDataUrl(file)
  const base64 = dataUrl.includes(",") ? dataUrl.slice(dataUrl.indexOf(",") + 1) : ""
  if (connected && base64) {
    try {
      const up = await client.uploadFile({ name: file.name || `attachment-${Date.now()}`, mimeType: mime, contentBase64: base64 })
      return { type, name: up.name || file.name, mimeType: up.mimeType || mime, path: up.path, sizeBytes: up.sizeBytes ?? file.size, url: isImg ? dataUrl || up.url : up.url }
    } catch { /* fallback */ }
  }
  return { type, name: file.name, mimeType: mime, sizeBytes: file.size, ...(isImg && dataUrl ? { url: dataUrl } : {}) }
}

export function useComposerController(p: UseComposerControllerParams) {
  const latest = useLatestRef(p)
  const { client, t, connected, session, datasets, composerRef, showToast } = p
  const { refs, set } = session
  const [input, setInput] = useState("")
  const [attachments, setAttachments] = useState<TypedBlock[]>([])
  const [pastedTexts, setPastedTexts] = useState<PastedTextChip[]>([])
  const [mentionedFiles, setMentionedFiles] = useState<string[]>([])
  const [selectedSkills, setSelectedSkills] = useState<SelectedSkillChip[]>([])
  const [quotedSnippets, setQuotedSnippets] = useState<QuotedSnippet[]>([])
  const [textBeforeCaret, setTextBeforeCaret] = useState("")
  const [inlineTokens, setInlineTokens] = useState<InlineTokenData[]>([])
  const [atFiles, setAtFiles] = useState<FileSearchItem[]>([])
  const [atLoading, setAtLoading] = useState(false)
  const [popupIndex, setPopupIndex] = useState(0)
  const [queuedTrayExpanded, setQueuedTrayExpanded] = useState(true)
  const optSeqRef = useRef(0)

  const setComposerText = useCallback((nextText: string, caretPos: "start" | "end" | "none" = "end") => {
    setInput(nextText)
    setTextBeforeCaret(caretPos === "end" ? nextText : "")
    setInlineTokens([])
    if (composerRef.current) composerRef.current.setPlainText(nextText, caretPos)
    else window.requestAnimationFrame(() => composerRef.current?.setPlainText(nextText, caretPos))
  }, [composerRef])
  const clearComposer = useCallback(() => {
    setInput("")
    setTextBeforeCaret("")
    setInlineTokens([])
    setSelectedSkills([])
    setQuotedSnippets([])
    setMentionedFiles([])
    setPastedTexts([])
    composerRef.current?.clear()
  }, [composerRef])

  const slashQuery = useMemo(() => /(?:^|[\s\n])(\/[^\s/]*)$/.exec(textBeforeCaret)?.[1].toLowerCase() ?? null, [textBeforeCaret])
  const filteredSlashCmds = useMemo<SlashCmdItem[]>(() => {
    if (slashQuery === null) return []
    const q = slashQuery.slice(1).trim()
    return [
      ...[...getBuiltinSlashCmds(t), ...session.pluginCommands].filter((c) => !q || c.cmd.toLowerCase().includes(slashQuery) || c.desc.toLowerCase().includes(q)),
      ...session.skills.filter((s) => !q || s.name.toLowerCase().includes(q)).map((s): SlashCmdItem => ({ cmd: `/${s.name}`, desc: s.description || s.source || "Skill", source: "skill", category: "skill", skillPath: s.path })),
      ...filterMcpServers(session.mcpGateway?.servers, q).map((s): SlashCmdItem => ({ cmd: `/mcp:${s.name}`, desc: s.desc, source: "mcp", category: "mcp" })),
    ]
  }, [session.mcpGateway?.servers, session.pluginCommands, session.skills, slashQuery, t])
  const atToken = useMemo(() => (slashQuery !== null ? null : /(?:^|\s)@([^\s@]*)$/.exec(textBeforeCaret)?.[1] ?? null), [textBeforeCaret, slashQuery])
  const hashMatch = useMemo(() => (slashQuery !== null || atToken !== null || !datasets.length ? null : matchHashKnowledgeTrigger(textBeforeCaret)), [textBeforeCaret, slashQuery, atToken, datasets.length])
  const hashDatasets = useMemo(() => (hashMatch !== null ? filterDatasetsByHashQuery(datasets, hashMatch.query) : []), [hashMatch, datasets])
  const atMcpResources = useMemo(() => (atToken === null ? [] : filterMcpServers(session.mcpGateway?.servers, atToken.trim().toLowerCase()).map((s) => ({ name: s.name, description: s.desc }))), [atToken, session.mcpGateway?.servers])
  const atExperts = useMemo(() => (atToken === null ? [] : filterExpertMentions(p.expertServices, atToken, t("a2aExperts.mentionSectionExperts"))), [atToken, p.expertServices, t])

  useEffect(() => {
    setPopupIndex(0)
    if (atToken === null || !connected) {
      setAtFiles([])
      return setAtLoading(false)
    }
    let cancelled = false
    setAtLoading(true)
    const timer = window.setTimeout(() => {
      void client.searchFiles(atToken, 12)
        .then((list) => { if (!cancelled) setAtFiles(list) })
        .catch(() => { if (!cancelled) setAtFiles([]) })
        .finally(() => { if (!cancelled) setAtLoading(false) })
    }, 90)
    return () => {
      cancelled = true
      window.clearTimeout(timer)
    }
  }, [atToken, client, connected])

  const executeSlashCommand = async (rawCmd: string): Promise<boolean> => {
    const trimmed = rawCmd.trim()
    const lower = trimmed.toLowerCase()
    const sa = p.slashActionsRef.current
    const openWorkbench = (tab: WorkbenchTab, extra?: () => void) => {
      p.setNavPage("workbench")
      p.setWorkbenchTab(tab)
      if (tab === "chat") p.onFocusChatPane?.()
      extra?.()
      return true
    }
    if (lower === "/new" || lower === "/clear") {
      await sa.onNewSession()
      showToast(t("appWave3.newSessionStarted"))
      return true
    }
    if (lower === "/undo") return sa.onUndo().then(() => true)
    if (lower === "/export") return sa.onExportMarkdown().then(() => true)
    if (lower === "/compact" || lower.startsWith("/compact ")) return sa.onCompact(trimmed.slice(8).trim() || undefined).then(() => true)
    if (lower === "/plan" || lower === "/plan on" || lower === "/plan off") return sa.onTogglePlanMode(lower !== "/plan off").then(() => true)
    if (lower.startsWith("/mode ") && VALID_MODES.has(lower.slice(6).trim())) return sa.onModeChange((lower.slice(6).trim() === "build" ? "standard" : lower.slice(6).trim()) as AgentMode).then(() => true)
    if (lower === "/secret" || lower === "/vault") return openWorkbench("chat", sa.onShowSecretEntry)
    if (lower === "/trajectory" || lower === "/trace") return openWorkbench("trajectory")
    if (lower === "/jobs" || lower === "/files" || lower === "/preview") {
      if (lower === "/preview") p.setNavPage("workbench")
      p.setRightDockTab(lower.slice(1) as RightDockTab)
      p.setRightDockOpen(true)
      return true
    }
    if (lower === "/harness" || lower === "/control") {
      p.setNavPage("harness")
      void client.getHarnessOverview().then(set.setHarnessOverview).catch(() => {})
      return true
    }
    if (!NAV_SLASH_MAP[lower]) return false
    p.setNavPage(NAV_SLASH_MAP[lower])
    return true
  }
  const applyAcceptedPromptStatus = useCallback((
    assistantId: string,
    snapshot: SentMessageSnapshot,
    status: { status?: string; turnId?: string | null; partialOutput?: boolean; output?: string | null; error?: string | null },
    fallbackErrorMsg: string,
    userId?: string,
    toastRunning = true,
  ) => {
    const cur = latest.current
    const effectiveUserId = userId || findPrecedingUserTurnId(cur.session.turns, assistantId)
    const resolvedTurnId = status.turnId ? String(status.turnId) : ""
    if (status.status === "completed") {
      cur.session.refs.pendingOptRef.current = null
      cur.session.refs.liveStatusSeqRef.current += 1
      cur.session.set.setBusy(false)
      cur.session.set.setTurns((prev) => prev.map((item) => {
        if (resolvedTurnId && effectiveUserId && item.id === effectiveUserId) return { ...item, id: `${resolvedTurnId}-u` }
        if (item.id === assistantId) {
          return {
            ...item,
            ...(resolvedTurnId ? { id: `${resolvedTurnId}-a` } : {}),
            streaming: false, reconciling: false, error: undefined, failureKind: undefined, serverAccepted: true,
            text: typeof status.output === "string" && status.output ? status.output : item.text,
          }
        }
        return item
      }))
      cur.showToast(cur.t("appWave3.promptReconciledCompleted"))
      return
    }
    if (status.status === "failed" || status.status === "aborted") {
      cur.session.refs.pendingOptRef.current = null
      cur.session.refs.liveStatusSeqRef.current += 1
      cur.session.set.setBusy(false)
      const errText = status.error || fallbackErrorMsg
      cur.session.set.setTurns((prev) => prev.map((item) => {
        if (resolvedTurnId && effectiveUserId && item.id === effectiveUserId) return { ...item, id: `${resolvedTurnId}-u` }
        if (item.id === assistantId) {
          return {
            ...item,
            ...(resolvedTurnId ? { id: `${resolvedTurnId}-a` } : {}),
            streaming: false, reconciling: false, error: errText,
            failureKind: status.partialOutput ? "partial_interrupted" : "not_accepted",
            serverAccepted: true,
          }
        }
        return item
      }))
      cur.showToast(errText)
      return
    }
    // accepted | queued | steered | running -> reattach without re-sending!
    cur.session.refs.liveStatusSeqRef.current += 1
    cur.session.set.setBusy(true)
    if (!resolvedTurnId && effectiveUserId) {
      cur.session.refs.pendingOptRef.current = { userId: effectiveUserId, assistantId, clientRequestId: snapshot.clientRequestId }
    } else {
      cur.session.refs.pendingOptRef.current = null
    }
    cur.session.set.setTurns((prev) => prev.map((item) => {
      if (resolvedTurnId && effectiveUserId && item.id === effectiveUserId) return { ...item, id: `${resolvedTurnId}-u` }
      if (item.id === assistantId) {
        return { ...item, ...(resolvedTurnId ? { id: `${resolvedTurnId}-a` } : {}), streaming: true, reconciling: false, error: undefined, failureKind: undefined, serverAccepted: true }
      }
      return item
    }))
    if (toastRunning) cur.showToast(cur.t("appWave3.promptReconciledRunning"))
  }, [latest])

  const reconcilePromptRequest = useCallback(async (
    assistantId: string,
    snapshot: SentMessageSnapshot,
    fallbackErrorMsg: string,
    userId?: string,
  ) => {
    const cur = latest.current
    const effectiveUserId = userId || findPrecedingUserTurnId(cur.session.turns, assistantId)
    cur.session.set.setTurns((prev) => prev.map((item) =>
      item.id === assistantId ? { ...item, streaming: false, reconciling: true, failureKind: "unknown_acceptance", error: item.error || fallbackErrorMsg } : item,
    ))
    try {
      const status = await cur.client.getPromptStatus(snapshot.clientRequestId)
      if (status.found && status.accepted) {
        applyAcceptedPromptStatus(assistantId, snapshot, status, fallbackErrorMsg, effectiveUserId, true)
        return
      }
      cur.session.refs.pendingOptRef.current = null
      cur.session.set.setBusy(false)
      cur.session.set.setTurns((prev) => prev.map((item) =>
        item.id === assistantId ? { ...item, streaming: false, reconciling: false, failureKind: "not_accepted", serverAccepted: false, error: fallbackErrorMsg } : item,
      ))
      cur.showToast(cur.t("appWave3.promptReconcileNotFound"))
    } catch (reconcileErr) {
      cur.session.refs.pendingOptRef.current = null
      cur.session.set.setBusy(false)
      const rMsg = toErrMsg(reconcileErr)
      cur.session.set.setTurns((prev) => prev.map((item) =>
        item.id === assistantId ? { ...item, streaming: false, reconciling: false, failureKind: "unknown_acceptance", error: fallbackErrorMsg } : item,
      ))
      cur.showToast(cur.t("appWave3.promptReconcileFailed", { msg: rMsg }))
    }
  }, [applyAcceptedPromptStatus, latest])

  const handleSend = async (overrideOrOpts?: string | SendPromptOptions) => {
    const opts: SendPromptOptions = typeof overrideOrOpts === "string" ? { overrideText: overrideOrOpts } : (overrideOrOpts ?? {})
    const fromSnapshot = opts.snapshot ?? null
    const isProgrammaticOverride = Boolean(opts.overrideText && !fromSnapshot)
    const isFromComposer = !fromSnapshot && !isProgrammaticOverride

    const snap = isFromComposer ? composerRef.current?.getSnapshot() : null
    const rawUserText = fromSnapshot ? fromSnapshot.rawText : (opts.overrideText ?? snap?.inlineText ?? input).trim()
    const quotes = fromSnapshot
      ? fromSnapshot.quotedSnippets.map((q) => ({ ...q }))
      : isProgrammaticOverride ? [] : [...(snap ? snap.tokens.filter((tok) => tok.kind === "quote").map((tok) => ({ id: tok.id, text: tok.value })) : []), ...quotedSnippets]
    const skills = fromSnapshot ? fromSnapshot.selectedSkills.map((s) => ({ ...s })) : isProgrammaticOverride ? [] : selectedSkills.map((s) => ({ ...s }))
    const files = fromSnapshot ? [...fromSnapshot.mentionedFiles] : isProgrammaticOverride ? [] : [...mentionedFiles]
    const pasted = fromSnapshot ? (fromSnapshot.pastedTexts ?? []).map((pt) => ({ ...pt })) : isProgrammaticOverride ? [] : pastedTexts.map((pt) => ({ ...pt }))
    const attList = fromSnapshot ? fromSnapshot.attachments.map((a) => ({ ...a })) : isProgrammaticOverride ? [] : attachments.map((a) => ({ ...a }))

    const text = fromSnapshot ? fromSnapshot.text : [
      quotes.map((q) => q.text.split(/\r?\n/).map((l) => `> ${l}`).join("\n")).join("\n\n"),
      [
        [skills.map((s) => s.cmd).join(" "), files.map((fp) => `@${fp}`).join(" ")].filter(Boolean).join(" "),
        [rawUserText, pasted.map((item) => item.text).join("\n\n")].filter(Boolean).join("\n\n"),
      ].filter(Boolean).join(" "),
    ].filter(Boolean).join("\n\n")

    if (!text && !attList.length) return
    p.maybeRequestNotificationPermission()
    if (rawUserText) recordPromptHistory(refs.promptHistoryStateRef.current, rawUserText)
    if (isFromComposer && !skills.length && !quotes.length && !files.length && !pasted.length && !attList.length && text.startsWith("/") && (await executeSlashCommand(text))) {
      p.onClearPersistedDraft?.()
      return void clearComposer()
    }

    const clientRequestId = opts.reuseClientRequestId || (fromSnapshot ? fromSnapshot.clientRequestId : makeId("req"))
    const sentSnapshot: SentMessageSnapshot = fromSnapshot
      ? cloneSentSnapshot(fromSnapshot, clientRequestId)
      : {
          clientRequestId, rawText: rawUserText, text, attachments: attList,
          mentionedFiles: files, quotedSnippets: quotes, selectedSkills: skills, pastedTexts: pasted,
          approvalMode: session.approvalMode, workspacePath: session.activeWorkspacePath, createdAtMs: Date.now(),
        }

    refs.explicitNewSessionRef.current = false
    p.isNearBottomRef.current = true
    p.setShowScrollDown(false)
    if (session.busy && !connected) return
    if (isFromComposer) {
      p.onClearPersistedDraft?.()
      clearComposer()
      setAttachments([])
    }
    if (session.busy) {
      try {
        await client.sendPrompt(text, attList, "queue", clientRequestId)
        setQueuedTrayExpanded(true)
        showToast(t("appWave3.queuedMessage"))
      } catch (err) {
        if (isFromComposer) {
          setComposerText(sentSnapshot.rawText || sentSnapshot.text, "end")
          setAttachments(sentSnapshot.attachments.map((a) => ({ ...a })))
          setMentionedFiles([...sentSnapshot.mentionedFiles])
          setQuotedSnippets(sentSnapshot.quotedSnippets.map((q) => ({ ...q })))
          setSelectedSkills(sentSnapshot.selectedSkills.map((s) => ({ ...s })))
          setPastedTexts((sentSnapshot.pastedTexts ?? []).map((pt) => ({ ...pt })))
        }
        showToast(toErrMsg(err))
      }
      return
    }
    p.setNavPage("workbench")
    p.onFocusChatPane?.()
    const seq = ++optSeqRef.current
    const stamp = hhmm()
    let userId = `opt-${seq}-u`
    let assistantId = `opt-${seq}-a`
    if (opts.replaceAssistantTurnId) {
      assistantId = opts.replaceAssistantTurnId
      const precedingUser = findPrecedingUserTurnId(session.turns, opts.replaceAssistantTurnId)
      if (precedingUser) userId = precedingUser
      set.setTurns((prev) => prev.map((it) =>
        it.id === assistantId
          ? { ...it, text: "", thinking: "", tools: [], timeline: [], streaming: true, reconciling: false, error: undefined, failureKind: undefined, serverAccepted: false, sentSnapshot, clientRequestId, timestamp: stamp }
          : it.id === userId
            ? { ...it, sentSnapshot, clientRequestId }
            : it,
      ))
    } else {
      set.setTurns((prev) => [
        ...prev,
        { id: userId, role: "user", text, attachments: attList, timestamp: stamp, sentSnapshot, clientRequestId },
        { id: assistantId, role: "assistant", text: "", thinking: "", tools: [], timeline: [], streaming: true, timestamp: stamp, sentSnapshot, clientRequestId },
      ])
    }
    if (!connected) return void setTimeout(() => set.setTurns((prev) => prev.map((item) => (item.id === assistantId ? { ...item, streaming: false, text: OFFLINE_PREVIEW_REPLY } : item))), 260)
    refs.pendingOptRef.current = { userId, assistantId, clientRequestId }
    refs.liveStatusSeqRef.current += 1
    set.setBusy(true)
    try {
      const res = await client.sendPrompt(text, attList, "queue", clientRequestId)
      if (res?.duplicate) {
        const dupFallback = res.error || t("appWave3.execFailed", { msg: res.status || "duplicate" })
        if (!res.status || (res.status === "completed" && typeof res.output !== "string")) {
          await reconcilePromptRequest(assistantId, sentSnapshot, dupFallback, userId)
        } else {
          applyAcceptedPromptStatus(assistantId, sentSnapshot, res, dupFallback, userId, false)
        }
      }
    } catch (err) {
      refs.pendingOptRef.current = null
      refs.liveStatusSeqRef.current += 1
      set.setBusy(false)
      const msg = toErrMsg(err)
      const kind = classifyPromptSendError(err)
      if (kind === "unknown_acceptance") {
        void reconcilePromptRequest(assistantId, sentSnapshot, msg, userId)
        return
      }
      set.setTurns((prev) => prev.map((item) => (item.id === assistantId ? { ...item, streaming: false, error: msg, failureKind: "not_accepted", serverAccepted: false, text: "" } : item)))
      showToast(msg)
    }
  }
  const handleFilePick = async (fileList: FileList | File[] | null) => {
    const files = fileList ? Array.from(fileList) : []
    if (!files.length) return
    const next = await Promise.all(files.map((file) => buildFileBlock(file, connected, client)))
    setAttachments((prev) => [...prev, ...next])
  }
  const runQueuedMutation = useCallback(async (
    item: QueuedPromptItem, primary: (c: DesktopDaemonClient) => Promise<{ queuedPrompts?: QueuedPromptItem[] }>, steer = false,
  ) => {
    const cur = latest.current
    if (steer && !cur.connected) return
    const remaining = cur.session.queuedPrompts.filter((q) => q.id !== item.id)
    cur.session.set.setQueuedPrompts(remaining)
    if (!cur.connected) return
    const onSteerOk = () => {
      cur.session.set.setTurns((prev) => appendSteerToLatestAssistantTurn(prev, cur.session.streamingStore, item.input))
      cur.showToast(cur.t("appWave3.steerInjectedNow"))
    }
    try {
      const res = await primary(cur.client)
      if (Array.isArray(res.queuedPrompts)) cur.session.set.setQueuedPrompts(res.queuedPrompts)
      if (steer) onSteerOk()
    } catch {
      try {
        await cur.client.clearQueue()
        if (steer) {
          await cur.client.sendPrompt(item.input, [], "steer")
          onSteerOk()
        }
        for (const rem of remaining) {
          if (steer) void cur.client.sendPrompt(rem.input, undefined, "queue").catch(() => {})
          else await cur.client.sendPrompt(rem.input, undefined, "queue")
        }
      } catch (err) { if (steer) cur.showToast(toErrMsg(err)) }
    }
  }, [latest])

  const handleFillSuggestion = useCallback((prompt: string) => {
    const curText = composerRef.current?.getSnapshot().inlineText ?? input
    const nextText = mergeSuggestionIntoDraft(curText, prompt)
    setComposerText(nextText, "end")
    window.requestAnimationFrame(() => composerRef.current?.focus(true))
  }, [composerRef, input, setComposerText])

  const restoreSnapshotToComposer = useCallback((snapshot: SentMessageSnapshot) => {
    setComposerText(snapshot.rawText || snapshot.text, "end")
    setAttachments(snapshot.attachments.map((a) => ({ ...a })))
    setMentionedFiles([...snapshot.mentionedFiles])
    setQuotedSnippets(snapshot.quotedSnippets.map((q) => ({ ...q })))
    setSelectedSkills(snapshot.selectedSkills.map((s) => ({ ...s })))
    setPastedTexts((snapshot.pastedTexts ?? []).map((pt) => ({ ...pt })))
    latest.current.session.refs.promptHistoryStateRef.current.index = -1
    window.requestAnimationFrame(() => composerRef.current?.focus(true))
  }, [composerRef, latest, setComposerText])

  const handleRetrySnapshot = useCallback((snapshot: SentMessageSnapshot, opts?: { replaceAssistantTurnId?: string; freshRequestId?: boolean }) => {
    const targetTurn = opts?.replaceAssistantTurnId
      ? latest.current.session.turns.find((it) => it.id === opts.replaceAssistantTurnId)
      : undefined
    const useFresh = Boolean(opts?.freshRequestId || targetTurn?.serverAccepted)
    return handleSend({
      snapshot,
      reuseClientRequestId: useFresh ? makeId("req") : snapshot.clientRequestId,
      replaceAssistantTurnId: opts?.replaceAssistantTurnId,
    })
  }, [handleSend, latest])

  const handleReconcileTurn = useCallback((assistantTurnId: string, snapshot: SentMessageSnapshot) => {
    const resolvedUserId = findPrecedingUserTurnId(latest.current.session.turns, assistantTurnId)
    return reconcilePromptRequest(assistantTurnId, snapshot, t("turnActions.unknownAcceptance"), resolvedUserId)
  }, [latest, reconcilePromptRequest, t])

  const queueAndEditActions = useMemo(() => {
    const handleRemoveQueuedPrompt = (item: QueuedPromptItem) => runQueuedMutation(item, (c) => c.removeQueuedPrompt(item.id))
    const handleEditResend = (text: string, snapshot?: SentMessageSnapshot) => {
      if (snapshot) return restoreSnapshotToComposer(snapshot)
      setComposerText(text, "end")
      latest.current.session.refs.promptHistoryStateRef.current.index = -1
    }
    return {
      handleRemoveQueuedPrompt, handleEditResend, handleEditSnapshot: restoreSnapshotToComposer,
      handleSteerQueuedPrompt: (item: QueuedPromptItem) => runQueuedMutation(item, (c) => c.steerQueuedPrompt(item.id), true),
      handleEditQueuedPrompt: async (item: QueuedPromptItem) => {
        await handleRemoveQueuedPrompt(item)
        handleEditResend(item.input)
      },
      handleQuoteSelection: (rawText: string) => {
        const text = rawText.trim()
        if (!text) return
        const quoteObj = { id: makeId("q"), text }
        if (composerRef.current) composerRef.current.insertQuoteToken(quoteObj)
        else window.requestAnimationFrame(() => composerRef.current?.insertQuoteToken(quoteObj))
      },
    }
  }, [composerRef, latest, restoreSnapshotToComposer, runQueuedMutation, setComposerText])

  const pickKnowledgeDataset = (ds: DatasetView) => {
    composerRef.current?.insertTokenAtCaret({ id: `kb-${ds.id}-${Date.now()}`, kind: "knowledge", label: ds.name, value: `#${ds.name}`, desc: ds.description || ds.id }, "#")
    void p.ensureDatasetMounted(ds.id)
  }
  const pickMentionedFile = (filePath: string) => {
    const isMcp = filePath.startsWith("mcp:")
    const isExpert = filePath.startsWith("expert:")
    const label = isExpert ? filePath : isMcp ? filePath : filePath.replace(/\\/g, "/").split("/").pop() || filePath
    composerRef.current?.insertTokenAtCaret({ id: makeId(isExpert ? "expert" : "file"), kind: isMcp || isExpert ? "mcp" : "file", label, value: `@${filePath}`, path: isMcp || isExpert ? undefined : filePath }, "@")
    setAtFiles([])
  }
  const pickExpertMention = (expert: ComposerExpertMentionItem) => pickMentionedFile(expert.mentionValue)
  const pickSlashCommand = (item: SlashCmdItem) => {
    if (item.source === "builtin") {
      if (item.cmd.endsWith(" ")) return setComposerText(item.cmd, "end")
      clearComposer()
      return void executeSlashCommand(item.cmd)
    }
    if (item.source === "skill" || item.source === "mcp") {
      const val = item.cmd.trim()
      return composerRef.current?.insertTokenAtCaret({ id: makeId("sk"), kind: item.source === "mcp" ? "mcp" : "skill", label: val.replace(/^\//, ""), value: val, desc: item.desc, path: item.skillPath }, "/")
    }
    composerRef.current?.removeTriggerBeforeCaret("/")
    setComposerText(`${composerRef.current?.getSnapshot().inlineText ?? ""}${item.cmd.trim()} `, "end")
  }
  const handleComposerPaste = (e: React.ClipboardEvent<HTMLDivElement>) => {
    const dt = e.clipboardData
    if (!dt) return
    const pastedFiles = dt.files?.length ? Array.from(dt.files) : Array.from(dt.items ?? []).filter((i) => i.kind === "file").map((i) => i.getAsFile()).filter((f): f is File => Boolean(f))
    if (pastedFiles.length > 0) {
      e.preventDefault()
      return void handleFilePick(pastedFiles)
    }
    const plainText = dt.getData("text/plain")
    if (plainText && plainText.length > 500) {
      e.preventDefault()
      setPastedTexts((prev) => [...prev, { id: makeId("paste"), text: plainText }])
    }
  }
  const hasComposerPayload = Boolean(input.trim()) || [inlineTokens, selectedSkills, attachments, quotedSnippets, mentionedFiles, pastedTexts].some((a) => a.length > 0)
  return {
    input, setInput, attachments, setAttachments, pastedTexts, setPastedTexts, mentionedFiles, setMentionedFiles,
    selectedSkills, setSelectedSkills, quotedSnippets, setQuotedSnippets, setTextBeforeCaret, inlineTokens, setInlineTokens,
    atFiles, setAtFiles, atLoading, popupIndex, setPopupIndex, queuedTrayExpanded, setQueuedTrayExpanded,
    slashQuery, filteredSlashCmds, atToken, hashMatch, hashDatasets, atMcpResources, atExperts, hasComposerPayload,
    setComposerText, clearComposer, handleSend, handleFillSuggestion, handleRetrySnapshot, handleReconcileTurn, handleFilePick, ...queueAndEditActions,
    pickKnowledgeDataset, pickMentionedFile, pickExpertMention, pickSlashCommand, handleComposerPaste,
  }
}

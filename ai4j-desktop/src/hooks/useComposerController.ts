import type React from "react"
import { useCallback, useEffect, useMemo, useRef, useState, type Dispatch, type MutableRefObject, type SetStateAction } from "react"
import type { TFunction } from "i18next"
import type { DesktopDaemonClient } from "@/api/client"
import type { SelectedSkillChip, SlashCmdItem } from "@/components/ai/ComposerParts"
import type { InlineTokenComposerHandle, InlineTokenData } from "@/components/ai/InlineTokenComposer"
import { getBuiltinSlashCmds } from "@/components/workbench/studioMeta"
import { makeId, runWithToast, toErrMsg, useLatestRef } from "@/hooks/hookUtils"
import type { AppSessionState } from "@/hooks/useAppSessionState"
import { filterDatasetsByHashQuery, matchHashKnowledgeTrigger } from "@/lib/knowledgeUtils"
import { recordPromptHistory } from "@/lib/promptHistory"
import { appendSteerToLatestAssistantTurn } from "@/lib/sseTurnReducers"
import { hhmm } from "@/lib/trajectoryHydrator"
import type { AgentMode, FileSearchItem, McpGatewaySnapshot, NavPage, PastedTextChip, QueuedPromptItem, QuotedSnippet, RightDockTab, TypedBlock, WorkbenchTab } from "@/types"
import type { DatasetView } from "@/types/knowledge"

export interface ComposerSlashActions {
  onNewSession: () => Promise<void>, onUndo: () => Promise<void>, onExportMarkdown: () => Promise<void>
  onCompact: (focus?: string) => Promise<void>, onTogglePlanMode: (enabled?: boolean) => Promise<void>
  onModeChange: (mode: AgentMode) => Promise<void>, onShowSecretEntry: () => void
}
export interface UseComposerControllerParams {
  client: DesktopDaemonClient, t: TFunction, connected: boolean, session: AppSessionState, datasets: DatasetView[]
  composerRef: MutableRefObject<InlineTokenComposerHandle | null>, isNearBottomRef: MutableRefObject<boolean>
  slashActionsRef: MutableRefObject<ComposerSlashActions>, ensureDatasetMounted: (datasetId: string) => Promise<void> | void
  maybeRequestNotificationPermission: () => void, showToast: (msg: string) => void
  setNavPage: Dispatch<SetStateAction<NavPage>>, setWorkbenchTab: Dispatch<SetStateAction<WorkbenchTab>>
  setRightDockTab: Dispatch<SetStateAction<RightDockTab>>, setRightDockOpen: Dispatch<SetStateAction<boolean>>
  setShowScrollDown: Dispatch<SetStateAction<boolean>>
}

const NAV_SLASH_MAP: Record<string, NavPage> = {
  "/settings": "settings", "/setting": "settings", "/memory": "memory", "/memories": "memory",
  "/models": "models", "/model": "models", "/plugins": "plugins", "/plugin": "plugins",
}
const VALID_MODES = new Set<string>(["standard", "build", "minimal", "ptc", "creator"])
const OFFLINE_PREVIEW_REPLY =
  "当前处于**离线预览模式**，未检测到本地 `ai4j-cli` Daemon。\n\n请用以下命令一键启动并自动连接：\n```powershell\njava -jar ai4j-cli/target/ai4j-cli-2.8.2-SNAPSHOT-jar-with-dependencies.jar desktop\n```"

const filterMcpServers = (servers: McpGatewaySnapshot["servers"] | undefined, q: string) =>
  (servers ?? [])
    .filter((s) => (s.connected || s.enabled) && (!q || s.name.toLowerCase().includes(q) || `mcp:${s.name.toLowerCase()}`.includes(q)))
    .map((s) => ({ name: s.name, desc: s.toolCount > 0 ? `${s.toolCount} tools · ${s.transport}` : s.transport || "MCP" }))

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

  const setComposerText = useCallback((nextText: string, caretPos: "start" | "end" = "end") => {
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
  const handleSend = async (overrideText?: string) => {
    const snap = !overrideText ? composerRef.current?.getSnapshot() : null
    const rawUserText = (overrideText ?? snap?.inlineText ?? input).trim()
    const quotes = overrideText ? [] : [...(snap ? snap.tokens.filter((tok) => tok.kind === "quote").map((tok) => ({ id: tok.id, text: tok.value })) : []), ...quotedSnippets]
    const [skills, files, pasted] = overrideText ? [[], [], []] : [selectedSkills, mentionedFiles, pastedTexts]
    const body = [
      [skills.map((s) => s.cmd).join(" "), files.map((fp) => `@${fp}`).join(" ")].filter(Boolean).join(" "),
      [rawUserText, pasted.map((item) => item.text).join("\n\n")].filter(Boolean).join("\n\n"),
    ].filter(Boolean).join(" ")
    const text = [quotes.map((q) => q.text.split(/\r?\n/).map((l) => `> ${l}`).join("\n")).join("\n\n"), body].filter(Boolean).join("\n\n")
    if (!text && !attachments.length) return
    p.maybeRequestNotificationPermission()
    if (rawUserText) recordPromptHistory(refs.promptHistoryStateRef.current, rawUserText)
    if (!skills.length && !quotes.length && !files.length && !pasted.length && text.startsWith("/") && (await executeSlashCommand(text))) {
      return void (!overrideText && clearComposer())
    }
    refs.explicitNewSessionRef.current = false
    p.isNearBottomRef.current = true
    p.setShowScrollDown(false)
    if (session.busy && !connected) return
    const attList = [...attachments]
    if (!overrideText) clearComposer()
    setAttachments([])
    if (session.busy) {
      return void (await runWithToast(async () => {
        await client.sendPrompt(text, attList, "queue")
        setQueuedTrayExpanded(true)
        showToast(t("appWave3.queuedMessage"))
      }, showToast))
    }
    p.setNavPage("workbench")
    const seq = ++optSeqRef.current
    const [userId, assistantId, stamp] = [`opt-${seq}-u`, `opt-${seq}-a`, hhmm()]
    set.setTurns((prev) => [
      ...prev,
      { id: userId, role: "user", text, attachments: attList, timestamp: stamp },
      { id: assistantId, role: "assistant", text: "", thinking: "", tools: [], timeline: [], streaming: true, timestamp: stamp },
    ])
    if (!connected) return void setTimeout(() => set.setTurns((prev) => prev.map((item) => (item.id === assistantId ? { ...item, streaming: false, text: OFFLINE_PREVIEW_REPLY } : item))), 260)
    refs.pendingOptRef.current = { userId, assistantId }
    refs.liveStatusSeqRef.current += 1
    set.setBusy(true)
    try { await client.sendPrompt(text, attList) } catch (err) {
      refs.pendingOptRef.current = null
      refs.liveStatusSeqRef.current += 1
      set.setBusy(false)
      const msg = toErrMsg(err)
      set.setTurns((prev) => prev.map((item) => (item.id === assistantId ? { ...item, streaming: false, error: msg, text: `发送失败：${msg}` } : item)))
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

  const queueAndEditActions = useMemo(() => {
    const handleRemoveQueuedPrompt = (item: QueuedPromptItem) => runQueuedMutation(item, (c) => c.removeQueuedPrompt(item.id))
    const handleEditResend = (text: string) => {
      setComposerText(text, "end")
      latest.current.session.refs.promptHistoryStateRef.current.index = -1
    }
    return {
      handleRemoveQueuedPrompt, handleEditResend,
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
  }, [composerRef, latest, runQueuedMutation, setComposerText])

  const pickKnowledgeDataset = (ds: DatasetView) => {
    composerRef.current?.insertTokenAtCaret({ id: `kb-${ds.id}-${Date.now()}`, kind: "knowledge", label: ds.name, value: `#${ds.name}`, desc: ds.description || ds.id }, "#")
    void p.ensureDatasetMounted(ds.id)
  }
  const pickMentionedFile = (filePath: string) => {
    const isMcp = filePath.startsWith("mcp:")
    composerRef.current?.insertTokenAtCaret({ id: makeId("file"), kind: isMcp ? "mcp" : "file", label: isMcp ? filePath : filePath.replace(/\\/g, "/").split("/").pop() || filePath, value: `@${filePath}`, path: isMcp ? undefined : filePath }, "@")
    setAtFiles([])
  }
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
    slashQuery, filteredSlashCmds, atToken, hashMatch, hashDatasets, atMcpResources, hasComposerPayload,
    setComposerText, clearComposer, handleSend, handleFilePick, ...queueAndEditActions,
    pickKnowledgeDataset, pickMentionedFile, pickSlashCommand, handleComposerPaste,
  }
}

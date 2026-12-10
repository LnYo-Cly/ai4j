import type React from "react"
import { useCallback, useEffect, useMemo, useRef, useState, type Dispatch, type MutableRefObject, type SetStateAction } from "react"
import type { TFunction } from "i18next"
import type { DesktopDaemonClient } from "@/api/client"
import type { SelectedSkillChip, SlashCmdItem } from "@/components/ai/ComposerParts"
import type { InlineTokenComposerHandle, InlineTokenData } from "@/components/ai/InlineTokenComposer"
import { getBuiltinSlashCmds } from "@/components/workbench/studioMeta"
import type { AppSessionState } from "@/hooks/useAppSessionState"
import { filterDatasetsByHashQuery, matchHashKnowledgeTrigger } from "@/lib/knowledgeUtils"
import { recordPromptHistory } from "@/lib/promptHistory"
import { appendSteerToLatestAssistantTurn } from "@/lib/sseTurnReducers"
import { hhmm } from "@/lib/trajectoryHydrator"
import type {
  AgentMode,
  FileSearchItem,
  NavPage,
  PastedTextChip,
  QueuedPromptItem,
  QuotedSnippet,
  RightDockTab,
  TypedBlock,
  WorkbenchTab,
} from "@/types"
import type { DatasetView } from "@/types/knowledge"

export interface ComposerSlashActions {
  onNewSession: () => Promise<void>
  onUndo: () => Promise<void>
  onExportMarkdown: () => Promise<void>
  onCompact: (focus?: string) => Promise<void>
  onTogglePlanMode: (enabled?: boolean) => Promise<void>
  onModeChange: (mode: AgentMode) => Promise<void>
  onShowSecretEntry: () => void
}

export interface UseComposerControllerParams {
  client: DesktopDaemonClient
  t: TFunction
  connected: boolean
  session: AppSessionState
  datasets: DatasetView[]
  composerRef: MutableRefObject<InlineTokenComposerHandle | null>
  isNearBottomRef: MutableRefObject<boolean>
  slashActionsRef: MutableRefObject<ComposerSlashActions>
  ensureDatasetMounted: (datasetId: string) => Promise<void> | void
  maybeRequestNotificationPermission: () => void
  showToast: (msg: string) => void
  setNavPage: Dispatch<SetStateAction<NavPage>>
  setWorkbenchTab: Dispatch<SetStateAction<WorkbenchTab>>
  setRightDockTab: Dispatch<SetStateAction<RightDockTab>>
  setRightDockOpen: Dispatch<SetStateAction<boolean>>
  setShowScrollDown: Dispatch<SetStateAction<boolean>>
}

export function useComposerController(p: UseComposerControllerParams) {
  const {
    client, t, connected, session, datasets, composerRef, isNearBottomRef, slashActionsRef,
    ensureDatasetMounted, maybeRequestNotificationPermission, showToast,
    setNavPage, setWorkbenchTab, setRightDockTab, setRightDockOpen, setShowScrollDown,
  } = p
  const { streamingStore, refs, set } = session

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

  const setComposerText = useCallback(
    (nextText: string, caretPos: "start" | "end" = "end") => {
      setInput(nextText)
      setTextBeforeCaret(caretPos === "end" ? nextText : "")
      setInlineTokens([])
      if (composerRef.current) composerRef.current.setPlainText(nextText, caretPos)
      else window.requestAnimationFrame(() => composerRef.current?.setPlainText(nextText, caretPos))
    },
    [composerRef],
  )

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

  const slashQuery = useMemo(() => {
    const m = /(?:^|[\s\n])(\/[^\s/]*)$/.exec(textBeforeCaret)
    return m ? m[1].toLowerCase() : null
  }, [textBeforeCaret])

  const filteredSlashCmds = useMemo(() => {
    if (slashQuery === null) return []
    const q = slashQuery.slice(1).trim()
    const builtinAndPlugin = [...getBuiltinSlashCmds(t), ...session.pluginCommands].filter(
      (c) => !q || c.cmd.toLowerCase().includes(slashQuery) || c.desc.toLowerCase().includes(q),
    )
    const skillItems: SlashCmdItem[] = session.skills
      .filter((s) => !q || s.name.toLowerCase().includes(q))
      .map((s) => ({ cmd: `/${s.name}`, desc: s.description || s.source || "Skill", source: "skill", category: "skill", skillPath: s.path }))
    const mcpItems: SlashCmdItem[] = (session.mcpGateway?.servers ?? [])
      .filter((srv) => srv.connected || srv.enabled)
      .filter((srv) => !q || srv.name.toLowerCase().includes(q) || `mcp:${srv.name.toLowerCase()}`.includes(q))
      .map((srv) => ({
        cmd: `/mcp:${srv.name}`,
        desc: srv.toolCount > 0 ? `${srv.toolCount} tools · ${srv.transport}` : srv.transport || "MCP",
        source: "mcp",
        category: "mcp",
      }))
    return [...builtinAndPlugin, ...skillItems, ...mcpItems]
  }, [session.mcpGateway?.servers, session.pluginCommands, session.skills, slashQuery, t])

  const atToken = useMemo(() => {
    if (slashQuery !== null) return null
    const m = /(?:^|\s)@([^\s@]*)$/.exec(textBeforeCaret)
    return m ? m[1] : null
  }, [textBeforeCaret, slashQuery])

  const hashMatch = useMemo(() => {
    if (slashQuery !== null || atToken !== null || datasets.length === 0) return null
    return matchHashKnowledgeTrigger(textBeforeCaret)
  }, [textBeforeCaret, slashQuery, atToken, datasets.length])

  const hashDatasets = useMemo(
    () => (hashMatch !== null ? filterDatasetsByHashQuery(datasets, hashMatch.query) : []),
    [hashMatch, datasets],
  )

  const atMcpResources = useMemo(() => {
    if (atToken === null) return []
    const q = atToken.trim().toLowerCase()
    return (session.mcpGateway?.servers ?? [])
      .filter((srv) => srv.connected || srv.enabled)
      .filter((srv) => !q || srv.name.toLowerCase().includes(q) || `mcp:${srv.name.toLowerCase()}`.includes(q))
      .map((srv) => ({
        name: srv.name,
        description: srv.toolCount > 0 ? `${srv.toolCount} tools · ${srv.transport}` : srv.transport || "MCP",
      }))
  }, [atToken, session.mcpGateway?.servers])

  useEffect(() => {
    setPopupIndex(0)
    if (atToken === null || !connected) {
      setAtFiles([])
      setAtLoading(false)
      return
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
    const sa = slashActionsRef.current
    if (lower === "/new" || lower === "/clear") { await sa.onNewSession(); showToast(t("appWave3.newSessionStarted")); return true }
    if (lower === "/undo") { await sa.onUndo(); return true }
    if (lower === "/export") { await sa.onExportMarkdown(); return true }
    if (lower === "/compact" || lower.startsWith("/compact ")) { await sa.onCompact(trimmed.slice("/compact".length).trim() || undefined); return true }
    if (lower === "/plan" || lower === "/plan on") { await sa.onTogglePlanMode(true); return true }
    if (lower === "/plan off") { await sa.onTogglePlanMode(false); return true }
    if (lower.startsWith("/mode ")) {
      const target = lower.slice(6).trim() as AgentMode
      if (["standard", "build", "minimal", "ptc", "creator"].includes(target)) {
        await sa.onModeChange(target === "build" ? "standard" : target)
        return true
      }
    }
    if (lower === "/secret" || lower === "/vault") { setNavPage("workbench"); setWorkbenchTab("chat"); sa.onShowSecretEntry(); return true }
    if (lower === "/jobs" || lower === "/files" || lower === "/preview") {
      if (lower === "/preview") setNavPage("workbench")
      setRightDockTab(lower.slice(1) as RightDockTab)
      setRightDockOpen(true)
      return true
    }
    if (lower === "/settings" || lower === "/setting") { setNavPage("settings"); return true }
    if (lower === "/harness" || lower === "/control") {
      setNavPage("harness")
      void client.getHarnessOverview().then(set.setHarnessOverview).catch(() => {})
      return true
    }
    if (lower === "/memory" || lower === "/memories") { setNavPage("memory"); return true }
    if (lower === "/trajectory" || lower === "/trace") { setNavPage("workbench"); setWorkbenchTab("trajectory"); return true }
    if (lower === "/models" || lower === "/model") { setNavPage("models"); return true }
    if (lower === "/plugins" || lower === "/plugin") { setNavPage("plugins"); return true }
    return false
  }

  const handleSend = async (overrideText?: string) => {
    const snap = !overrideText ? composerRef.current?.getSnapshot() : null
    const rawUserText = (overrideText ?? snap?.inlineText ?? input).trim()
    const inlineQuotes: QuotedSnippet[] = snap
      ? snap.tokens.filter((tok) => tok.kind === "quote").map((tok) => ({ id: tok.id, text: tok.value }))
      : []
    const activeSkills = !overrideText ? selectedSkills : []
    const activeQuotes = !overrideText ? [...inlineQuotes, ...quotedSnippets] : []
    const activeFiles = !overrideText ? mentionedFiles : []
    const activePasted = !overrideText ? pastedTexts : []
    const combinedUserText = [rawUserText, activePasted.map((item) => item.text).join("\n\n")].filter(Boolean).join("\n\n")
    const combinedPrefixes = [activeSkills.map((s) => s.cmd).join(" "), activeFiles.map((fp) => `@${fp}`).join(" ")].filter(Boolean).join(" ")
    const bodyWithFiles = [combinedPrefixes, combinedUserText].filter(Boolean).join(" ")
    const quotedBlock = activeQuotes.map((q) => q.text.split(/\r?\n/).map((line) => `> ${line}`).join("\n")).join("\n\n")
    const text = [quotedBlock, bodyWithFiles].filter(Boolean).join("\n\n")
    if (!text && attachments.length === 0) return

    maybeRequestNotificationPermission()
    if (rawUserText) recordPromptHistory(refs.promptHistoryStateRef.current, rawUserText)

    if (
      activeSkills.length === 0 &&
      activeQuotes.length === 0 &&
      activeFiles.length === 0 &&
      activePasted.length === 0 &&
      text.startsWith("/") &&
      (await executeSlashCommand(text))
    ) {
      if (!overrideText) clearComposer()
      return
    }

    refs.explicitNewSessionRef.current = false
    isNearBottomRef.current = true
    setShowScrollDown(false)

    if (session.busy) {
      if (!connected) return
      const attList = [...attachments]
      if (!overrideText) clearComposer()
      setAttachments([])
      try {
        await client.sendPrompt(text, attList, "queue")
        setQueuedTrayExpanded(true)
        showToast(t("appWave3.queuedMessage"))
      } catch (err) {
        showToast(err instanceof Error ? err.message : String(err))
      }
      return
    }

    const attList = [...attachments]
    if (!overrideText) clearComposer()
    setAttachments([])
    setNavPage("workbench")

    const seq = ++optSeqRef.current
    const userId = `opt-${seq}-u`
    const assistantId = `opt-${seq}-a`
    const stamp = hhmm()

    set.setTurns((prev) => [
      ...prev,
      { id: userId, role: "user", text, attachments: attList, timestamp: stamp },
      { id: assistantId, role: "assistant", text: "", thinking: "", tools: [], timeline: [], streaming: true, timestamp: stamp },
    ])

    if (!connected) {
      setTimeout(() => {
        set.setTurns((prev) =>
          prev.map((item) =>
            item.id === assistantId
              ? {
                  ...item,
                  streaming: false,
                  text:
                    "当前处于**离线预览模式**，未检测到本地 `ai4j-cli` Daemon。\n\n请用以下命令一键启动并自动连接：\n```powershell\njava -jar ai4j-cli/target/ai4j-cli-2.8.2-SNAPSHOT-jar-with-dependencies.jar desktop\n```",
                }
              : item,
          ),
        )
      }, 260)
      return
    }

    refs.pendingOptRef.current = { userId, assistantId }
    refs.liveStatusSeqRef.current += 1
    set.setBusy(true)
    try {
      await client.sendPrompt(text, attList)
    } catch (err) {
      refs.pendingOptRef.current = null
      refs.liveStatusSeqRef.current += 1
      set.setBusy(false)
      const msg = err instanceof Error ? err.message : String(err)
      set.setTurns((prev) =>
        prev.map((item) => (item.id === assistantId ? { ...item, streaming: false, error: msg, text: `发送失败：${msg}` } : item)),
      )
      showToast(msg)
    }
  }

  const handleFilePick = async (fileList: FileList | File[] | null) => {
    const fileArray = fileList ? Array.from(fileList) : []
    if (fileArray.length === 0) return
    const next: TypedBlock[] = []
    for (const file of fileArray) {
      const mime = file.type || "application/octet-stream"
      const isImg = mime.startsWith("image/")
      const blockType: TypedBlock["type"] = isImg ? "IMAGE" : mime.startsWith("audio/") ? "AUDIO" : mime.startsWith("video/") ? "VIDEO" : "DOCUMENT"
      const dataUrl = await new Promise<string>((resolve) => {
        const reader = new FileReader()
        reader.onload = () => resolve(String(reader.result || ""))
        reader.onerror = () => resolve("")
        reader.readAsDataURL(file)
      })
      const base64 = dataUrl.includes(",") ? dataUrl.slice(dataUrl.indexOf(",") + 1) : ""
      if (connected && base64) {
        try {
          const uploaded = await client.uploadFile({ name: file.name || `attachment-${Date.now()}`, mimeType: mime, contentBase64: base64 })
          next.push({
            type: blockType,
            name: uploaded.name || file.name,
            mimeType: uploaded.mimeType || mime,
            path: uploaded.path,
            sizeBytes: uploaded.sizeBytes ?? file.size,
            url: isImg ? dataUrl || uploaded.url : uploaded.url,
          })
          continue
        } catch {
          // Graceful local fallback when offline or daemon lacks /files/upload
        }
      }
      next.push({ type: blockType, name: file.name, mimeType: mime, sizeBytes: file.size, ...(isImg && dataUrl ? { url: dataUrl } : {}) })
    }
    if (next.length > 0) setAttachments((prev) => [...prev, ...next])
  }

  const handleRemoveQueuedPrompt = useCallback(
    async (item: QueuedPromptItem) => {
      const remaining = session.queuedPrompts.filter((q) => q.id !== item.id)
      set.setQueuedPrompts(remaining)
      if (!connected) return
      try {
        const res = await client.removeQueuedPrompt(item.id)
        if (Array.isArray(res.queuedPrompts)) set.setQueuedPrompts(res.queuedPrompts)
      } catch {
        try {
          await client.clearQueue()
          for (const rem of remaining) await client.sendPrompt(rem.input, undefined, "queue")
        } catch {
          // ignore fallback error
        }
      }
    },
    [client, connected, session.queuedPrompts, set],
  )

  const handleEditQueuedPrompt = useCallback(
    async (item: QueuedPromptItem) => {
      await handleRemoveQueuedPrompt(item)
      setComposerText(item.input, "end")
      refs.promptHistoryStateRef.current.index = -1
    },
    [handleRemoveQueuedPrompt, refs, setComposerText],
  )

  const handleSteerQueuedPrompt = useCallback(
    async (item: QueuedPromptItem) => {
      if (!connected) return
      const remaining = session.queuedPrompts.filter((q) => q.id !== item.id)
      set.setQueuedPrompts(remaining)
      const applyOptimistic = () => set.setTurns((prev) => appendSteerToLatestAssistantTurn(prev, streamingStore, item.input))
      try {
        const res = await client.steerQueuedPrompt(item.id)
        if (Array.isArray(res.queuedPrompts)) set.setQueuedPrompts(res.queuedPrompts)
        applyOptimistic()
        showToast(t("appWave3.steerInjectedNow"))
      } catch {
        try {
          await client.clearQueue()
          await client.sendPrompt(item.input, [], "steer")
          applyOptimistic()
          for (const rem of remaining) void client.sendPrompt(rem.input, undefined, "queue").catch(() => {})
          showToast(t("appWave3.steerInjectedNow"))
        } catch (err) {
          showToast(err instanceof Error ? err.message : String(err))
        }
      }
    },
    [client, connected, session.queuedPrompts, set, showToast, streamingStore, t],
  )

  const handleQuoteSelection = useCallback(
    (rawText: string) => {
      const text = rawText.trim()
      if (!text) return
      const quoteObj = { id: `q-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`, text }
      if (composerRef.current) composerRef.current.insertQuoteToken(quoteObj)
      else window.requestAnimationFrame(() => composerRef.current?.insertQuoteToken(quoteObj))
    },
    [composerRef],
  )

  const handleEditResend = useCallback(
    (text: string) => {
      setComposerText(text, "end")
      refs.promptHistoryStateRef.current.index = -1
    },
    [refs, setComposerText],
  )

  const pickKnowledgeDataset = (ds: DatasetView) => {
    composerRef.current?.insertTokenAtCaret(
      { id: `kb-${ds.id}-${Date.now()}`, kind: "knowledge", label: ds.name, value: `#${ds.name}`, desc: ds.description || ds.id },
      "#",
    )
    void ensureDatasetMounted(ds.id)
  }

  const pickMentionedFile = (filePath: string) => {
    const isMcp = filePath.startsWith("mcp:")
    const basename = isMcp ? filePath : filePath.replace(/\\/g, "/").split("/").pop() || filePath
    composerRef.current?.insertTokenAtCaret(
      {
        id: `file-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`,
        kind: isMcp ? "mcp" : "file",
        label: basename,
        value: `@${filePath}`,
        path: isMcp ? undefined : filePath,
      },
      "@",
    )
    setAtFiles([])
  }

  const pickSlashCommand = (item: SlashCmdItem) => {
    if (item.source === "builtin") {
      if (item.cmd.endsWith(" ")) setComposerText(item.cmd, "end")
      else {
        clearComposer()
        void executeSlashCommand(item.cmd)
      }
    } else if (item.source === "skill" || item.source === "mcp") {
      const normalizedCmd = item.cmd.trim()
      composerRef.current?.insertTokenAtCaret(
        {
          id: `sk-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`,
          kind: item.source === "mcp" ? "mcp" : "skill",
          label: normalizedCmd.replace(/^\//, ""),
          value: normalizedCmd,
          desc: item.desc,
          path: item.skillPath,
        },
        "/",
      )
    } else {
      composerRef.current?.removeTriggerBeforeCaret("/")
      const cur = composerRef.current?.getSnapshot().inlineText ?? ""
      setComposerText(`${cur}${item.cmd.trim()} `, "end")
    }
  }

  const handleComposerPaste = (e: React.ClipboardEvent<HTMLDivElement>) => {
    const dt = e.clipboardData
    if (!dt) return
    const pastedFiles: File[] = dt.files?.length
      ? Array.from(dt.files)
      : Array.from(dt.items ?? [])
          .filter((item) => item.kind === "file")
          .map((item) => item.getAsFile())
          .filter((f): f is File => Boolean(f))
    if (pastedFiles.length > 0) {
      e.preventDefault()
      void handleFilePick(pastedFiles)
      return
    }
    const plainText = dt.getData("text/plain")
    if (plainText && plainText.length > 500) {
      e.preventDefault()
      setPastedTexts((prev) => [...prev, { id: `paste-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`, text: plainText }])
    }
  }

  const hasComposerPayload =
    Boolean(input.trim()) ||
    inlineTokens.length > 0 ||
    selectedSkills.length > 0 ||
    attachments.length > 0 ||
    quotedSnippets.length > 0 ||
    mentionedFiles.length > 0 ||
    pastedTexts.length > 0

  return {
    input, setInput, attachments, setAttachments, pastedTexts, setPastedTexts,
    mentionedFiles, setMentionedFiles, selectedSkills, setSelectedSkills,
    quotedSnippets, setQuotedSnippets, setTextBeforeCaret, inlineTokens, setInlineTokens,
    atFiles, setAtFiles, atLoading, popupIndex, setPopupIndex,
    queuedTrayExpanded, setQueuedTrayExpanded, slashQuery, filteredSlashCmds,
    atToken, hashMatch, hashDatasets, atMcpResources, hasComposerPayload,
    setComposerText, clearComposer, handleSend, handleFilePick,
    handleRemoveQueuedPrompt, handleEditQueuedPrompt, handleSteerQueuedPrompt,
    handleQuoteSelection, handleEditResend, pickKnowledgeDataset, pickMentionedFile,
    pickSlashCommand, handleComposerPaste,
  }
}

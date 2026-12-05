import { existsSync, readFileSync, statSync } from "node:fs"
import { basename, isAbsolute, resolve } from "node:path"
import type {
  KnowledgeApiClient,
  KnowledgeDatasetView,
  KnowledgeProgressEvent,
  KnowledgeSearchResponse,
  KnowledgeSessionMount,
} from "../client/knowledgeClient.js"
import {
  KB_HELP_MESSAGE, formatInlineProgressBar, formatKbStatusDatasetEntry, formatPipelineChain,
  formatRetrieverBadge, formatSearchHitHeader, formatTopBarKbBadge, isDatasetReadOnly,
  normalizeSessionKey, resolveDatasetByRef, type KbProgressState,
} from "./kbFormat.js"
import {
  executeKbV2Command, parseKbV2Subcommand,
  type KbV2CommandExtras, type KbV2CommandPayload, type ParsedKbV2Command,
} from "./kbV2Commands.js"
import {
  executeKbV3Command, parseKbV3Subcommand,
  type KbV3CommandExtras, type KbV3CommandPayload, type ParsedKbV3Command,
} from "./kbV3Commands.js"

export {
  formatInlineProgressBar, formatPipelineChain, formatRetrieverBadge, formatSearchHitHeader,
  formatTopBarKbBadge, isDatasetReadOnly, normalizeSessionKey, resolveDatasetByRef,
  type KbProgressState,
}

export type ParsedKbCommand =
  | { kind: "open" }
  | { kind: "use"; datasetRefs: string[] }
  | { kind: "off"; datasetRef?: string }
  | { kind: "add"; path: string; datasetRef?: string; preset?: string }
  | { kind: "sync"; datasetRef?: string }
  | { kind: "search"; query: string; datasetRef?: string; topK?: number }
  | { kind: "status" }
  | { kind: "help" }
  | ParsedKbV2Command
  | ParsedKbV3Command

export interface KbCommandResult {
  ok: boolean
  message: string
  openModal?: boolean
  searchQuery?: string
  searchResponse?: KnowledgeSearchResponse
  mount?: KnowledgeSessionMount
  datasets?: KnowledgeDatasetView[]
  lines?: string[]
  v2?: KbV2CommandPayload
  v3?: KbV3CommandPayload
}

export interface KbCommandContext {
  client: KnowledgeApiClient
  workspacePath: string
  sessionId?: string | null
  datasets: KnowledgeDatasetView[]
  mount: KnowledgeSessionMount
  onProgress?: (state: KbProgressState | null) => void
  v2?: KbV2CommandExtras
  v3?: KbV3CommandExtras
}

const VALID_PRESETS = new Set(["AUTO_ROUTING", "TECH_DOC", "TABULAR_DATA", "MULTIMODAL_DOC"])

export function tokenizeCommandArgs(input: string): string[] {
  const tokens: string[] = []
  let current = ""
  let quote: '"' | "'" | null = null
  for (let i = 0; i < input.length; i++) {
    const ch = input[i]
    if (quote) {
      if (ch === quote) {
        quote = null
      } else if (ch === "\\" && quote === '"' && i + 1 < input.length && input[i + 1] === '"') {
        current += '"'
        i++
      } else {
        current += ch
      }
      continue
    }
    if (ch === '"' || ch === "'") {
      quote = ch
      continue
    }
    if (/\s/.test(ch)) {
      if (current.length > 0) {
        tokens.push(current)
        current = ""
      }
      continue
    }
    current += ch
  }
  if (current.length > 0) tokens.push(current)
  return tokens
}

export function isKbCommand(raw: string): boolean {
  const trimmed = raw.trim().toLowerCase()
  return trimmed === "/kb" || trimmed.startsWith("/kb ")
}

export function parseKbCommand(raw: string): ParsedKbCommand | null {
  const trimmed = raw.trim()
  if (!isKbCommand(trimmed)) return null
  const rest = trimmed.slice(3).trim()
  if (!rest) return { kind: "open" }

  const tokens = tokenizeCommandArgs(rest)
  const sub = (tokens[0] ?? "").toLowerCase()
  const args = tokens.slice(1)

  if (sub === "help" || sub === "-h" || sub === "--help") {
    return { kind: "help" }
  }
  if (sub === "status") {
    return { kind: "status" }
  }
  if (sub === "off") {
    return { kind: "off", datasetRef: args.length > 0 ? args.join(" ") : undefined }
  }
  if (sub === "use") {
    if (args.length === 0) {
      return { kind: "error", message: "Usage: /kb use <dataset-id-or-name>" }
    }
    return { kind: "use", datasetRefs: args }
  }
  if (sub === "sync") {
    return { kind: "sync", datasetRef: args.length > 0 ? args.join(" ") : undefined }
  }
  if (sub === "add") {
    let targetPath: string | undefined
    let datasetRef: string | undefined
    let preset: string | undefined
    for (let i = 0; i < args.length; i++) {
      const tok = args[i]
      if (tok === "--dataset" || tok === "-d") {
        const val = args[++i]
        if (!val) return { kind: "error", message: "Missing value for --dataset" }
        datasetRef = val
      } else if (tok.startsWith("--dataset=")) {
        datasetRef = tok.slice("--dataset=".length)
      } else if (tok === "--preset" || tok === "-p") {
        const val = args[++i]
        if (!val) return { kind: "error", message: "Missing value for --preset" }
        preset = val
      } else if (tok.startsWith("--preset=")) {
        preset = tok.slice("--preset=".length)
      } else if (tok.startsWith("-")) {
        return { kind: "error", message: `Unknown option for /kb add: ${tok}` }
      } else if (!targetPath) {
        targetPath = tok
      } else {
        targetPath = `${targetPath} ${tok}`
      }
    }
    if (!targetPath) {
      return {
        kind: "error",
        message: "Usage: /kb add <path> [--dataset <id>] [--preset <AUTO_ROUTING|TECH_DOC|TABULAR_DATA|MULTIMODAL_DOC>]",
      }
    }
    if (preset) {
      const normalized = preset.trim().replace(/-/g, "_").toUpperCase()
      if (!VALID_PRESETS.has(normalized)) {
        return {
          kind: "error",
          message: `Unknown preset "${preset}". Allowed: AUTO_ROUTING, TECH_DOC, TABULAR_DATA, MULTIMODAL_DOC`,
        }
      }
      preset = normalized
    }
    return { kind: "add", path: targetPath, datasetRef, preset }
  }
  if (sub === "search") {
    let datasetRef: string | undefined
    let topK: number | undefined
    const queryParts: string[] = []
    for (let i = 0; i < args.length; i++) {
      const tok = args[i]
      if (tok === "--dataset" || tok === "-d") {
        const val = args[++i]
        if (!val) return { kind: "error", message: "Missing value for --dataset" }
        datasetRef = val
      } else if (tok.startsWith("--dataset=")) {
        datasetRef = tok.slice("--dataset=".length)
      } else if (tok === "--top-k" || tok === "-k") {
        const val = Number(args[++i])
        if (!Number.isFinite(val) || val <= 0) {
          return { kind: "error", message: "Invalid --top-k value (must be positive integer)" }
        }
        topK = Math.floor(val)
      } else {
        queryParts.push(tok)
      }
    }
    const query = queryParts.join(" ").trim()
    if (!query) {
      return { kind: "error", message: "Usage: /kb search <query> [--dataset <id>] [--top-k <n>]" }
    }
    return { kind: "search", query, datasetRef, topK }
  }

  const v2Parsed = parseKbV2Subcommand(sub, args)
  if (v2Parsed) return v2Parsed

  const v3Parsed = parseKbV3Subcommand(sub, args)
  if (v3Parsed) return v3Parsed

  return {
    kind: "error",
    message: `Unknown /kb subcommand "${sub}". Supported: /kb [use|off|add|sync|search|wiki|models|automount|tune|distill|mcp|status]`,
  }
}

function isBinaryDocument(filePath: string): boolean {
  const lower = filePath.toLowerCase()
  return (
    lower.endsWith(".pdf") ||
    lower.endsWith(".docx") ||
    lower.endsWith(".pptx") ||
    lower.endsWith(".xlsx") ||
    lower.endsWith(".png") ||
    lower.endsWith(".jpg") ||
    lower.endsWith(".jpeg") ||
    lower.endsWith(".webp")
  )
}

function progressFromEvent(datasetLabel: string, ev: KnowledgeProgressEvent): KbProgressState {
  return {
    operation: ev.operation || "sync",
    datasetLabel,
    stage: ev.stage || "indexing",
    current: ev.current ?? 0,
    total: ev.total ?? 0,
    item: ev.currentItem ?? undefined,
    message: ev.message ?? undefined,
  }
}

function normalizeComparablePath(rawPath: string, workspacePath: string): string {
  const resolved = isAbsolute(rawPath) ? resolve(rawPath) : resolve(workspacePath, rawPath)
  const stripped = resolved.replace(/[\\/]+$/, "") || resolved
  return process.platform === "win32" ? stripped.toLowerCase() : stripped
}

async function resolveActiveSessionMount(ctx: KbCommandContext): Promise<KnowledgeSessionMount> {
  const targetKey = normalizeSessionKey(ctx.sessionId)
  const fallback: KnowledgeSessionMount =
    normalizeSessionKey(ctx.mount.sessionId) === targetKey
      ? ctx.mount
      : { sessionId: targetKey, mountedDatasetIds: [], retrievalMode: "TOOL_AUTO" }
  try {
    const fresh = await ctx.client.getSessionMount(targetKey)
    return {
      ...fresh,
      sessionId: normalizeSessionKey(fresh.sessionId || targetKey),
    }
  } catch {
    return fallback
  }
}

export async function executeKbCommand(
  parsed: ParsedKbCommand,
  ctx: KbCommandContext,
): Promise<KbCommandResult> {
  if (parsed.kind === "open") {
    return { ok: true, message: "Opened Knowledge Base modal", openModal: true }
  }
  if (parsed.kind === "error") {
    return { ok: false, message: parsed.message }
  }
  if (parsed.kind === "help") {
    return { ok: true, message: KB_HELP_MESSAGE }
  }

  const datasets = await ctx.client.listDatasets().catch(() => ctx.datasets)
  const activeMount = await resolveActiveSessionMount(ctx)

  if (parsed.kind === "tune" || parsed.kind === "distill" || parsed.kind === "mcp") {
    if (!ctx.v2?.v2Client) return { ok: false, message: "Knowledge V2 service is unavailable in current context." }
    return executeKbV2Command(parsed, { ...ctx.v2, workspacePath: ctx.workspacePath, sessionId: ctx.sessionId, datasets, mount: activeMount })
  }
  if (parsed.kind === "wiki" || parsed.kind === "models" || parsed.kind === "automount") {
    if (!ctx.v3?.v3Client) return { ok: false, message: "Knowledge V3 service is unavailable in current context." }
    return executeKbV3Command(parsed, { ...ctx.v3, workspacePath: ctx.workspacePath, sessionId: ctx.sessionId, datasets, mount: activeMount, onProgress: ctx.v3.onProgress ?? ctx.onProgress })
  }

  if (parsed.kind === "use") {
    const resolvedIds: string[] = [...activeMount.mountedDatasetIds]
    const resolvedNames: string[] = []
    for (const ref of parsed.datasetRefs) {
      const ds = resolveDatasetByRef(datasets, ref)
      if (!ds) {
        const available = datasets.map((d) => d.id).slice(0, 5).join(", ")
        return {
          ok: false,
          message: `Knowledge dataset not found: "${ref}"${available ? ` (available: ${available})` : " (no datasets created yet)"}`,
        }
      }
      if (!resolvedIds.includes(ds.id)) resolvedIds.push(ds.id)
      resolvedNames.push(ds.name)
    }
    const nextMount = await ctx.client.setSessionMount(ctx.sessionId, resolvedIds, activeMount.retrievalMode)
    return {
      ok: true,
      message: `Mounted KB: ${resolvedNames.join(", ")} (${nextMount.mountedDatasetIds.length} active · ${nextMount.retrievalMode})`,
      mount: nextMount,
      datasets,
    }
  }

  if (parsed.kind === "off") {
    let nextIds: string[] = []
    let label = "all datasets"
    if (parsed.datasetRef) {
      const ds = resolveDatasetByRef(datasets, parsed.datasetRef)
      if (!ds) {
        return { ok: false, message: `Knowledge dataset not found: "${parsed.datasetRef}"` }
      }
      nextIds = activeMount.mountedDatasetIds.filter((id) => id !== ds.id)
      label = ds.name
    }
    const nextMount = await ctx.client.setSessionMount(ctx.sessionId, nextIds, activeMount.retrievalMode)
    return {
      ok: true,
      message: `Unmounted KB: ${label} (${nextMount.mountedDatasetIds.length} remaining)`,
      mount: nextMount,
      datasets,
    }
  }

  if (parsed.kind === "status") {
    const mounted = activeMount.mountedDatasetIds
      .map((id) => datasets.find((d) => d.id === id))
      .filter((d): d is KnowledgeDatasetView => Boolean(d))
    if (mounted.length === 0) {
      return {
        ok: true,
        message: `KB Status: 0 mounted (${datasets.length} available) · mode=${activeMount.retrievalMode} · run /kb or /kb use <dataset>`,
        mount: activeMount,
        datasets,
      }
    }
    const summary = mounted.map((d) => formatKbStatusDatasetEntry(d)).join(" + ")
    return {
      ok: true,
      message: `KB Status (${mounted.length} mounted · ${activeMount.retrievalMode}): ${summary}`,
      mount: activeMount,
      datasets,
    }
  }

  if (parsed.kind === "search") {
    let targetIds = activeMount.mountedDatasetIds
    if (parsed.datasetRef) {
      const ds = resolveDatasetByRef(datasets, parsed.datasetRef)
      if (!ds) {
        return { ok: false, message: `Knowledge dataset not found: "${parsed.datasetRef}"` }
      }
      targetIds = [ds.id]
    } else if (targetIds.length === 0) {
      targetIds = datasets.map((d) => d.id)
    }
    const res = await ctx.client.search({
      query: parsed.query,
      datasetIds: targetIds.length > 0 ? targetIds : undefined,
      topK: parsed.topK ?? 6,
      includeTrace: true,
    })
    const lines = res.hits.map((h) => formatSearchHitHeader(h, res.degradedToLexical))
    const modeNote = res.degradedToLexical ? "BM25" : "Hybrid/Vec"
    return {
      ok: true,
      message: `KB Search "${parsed.query}": ${res.hits.length} hit(s) (${modeNote}, ${res.elapsedMs ?? 0}ms)`,
      openModal: true,
      searchQuery: parsed.query,
      searchResponse: res,
      lines,
      datasets,
    }
  }

  if (parsed.kind === "sync") {
    const targets: KnowledgeDatasetView[] = []
    if (parsed.datasetRef) {
      const ds = resolveDatasetByRef(datasets, parsed.datasetRef)
      if (!ds) {
        return { ok: false, message: `Knowledge dataset not found: "${parsed.datasetRef}"` }
      }
      if (isDatasetReadOnly(ds)) {
        return {
          ok: false,
          message: `Read-only remote dataset "${ds.name}" cannot be synced locally.`,
        }
      }
      if (!ds.linkedFolderPath && ds.sourceType !== "LINKED_FOLDER") {
        return {
          ok: false,
          message: `Dataset "${ds.name}" is not a linked folder (sourceType=${ds.sourceType}).`,
        }
      }
      targets.push(ds)
    } else {
      const writableLinked = datasets.filter(
        (d) => !isDatasetReadOnly(d) && (d.sourceType === "LINKED_FOLDER" || Boolean(d.linkedFolderPath)),
      )
      if (writableLinked.length === 0) {
        return { ok: false, message: "No writable linked-folder knowledge datasets to sync." }
      }
      targets.push(...writableLinked)
    }

    let totalIndexed = 0
    let totalDeleted = 0
    try {
      for (const ds of targets) {
        ctx.onProgress?.({
          operation: "sync",
          datasetLabel: ds.name,
          stage: "scanning",
          current: 0,
          total: Math.max(1, ds.dirtyCount),
          message: "Scanning linked folder...",
        })
        const res = await ctx.client.syncDataset(ds.id, (ev) => {
          ctx.onProgress?.(progressFromEvent(ds.name, ev))
        })
        totalIndexed += res.indexedCount ?? 0
        totalDeleted += res.deletedCount ?? 0
      }
    } finally {
      ctx.onProgress?.(null)
    }
    const refreshed = await ctx.client.listDatasets().catch(() => datasets)
    return {
      ok: true,
      message: `Synced ${targets.length} dataset(s): +${totalIndexed} indexed, -${totalDeleted} deleted`,
      datasets: refreshed,
    }
  }

  // /kb add <path> [--dataset <id>] [--preset <name>]
  const absPath = isAbsolute(parsed.path) ? resolve(parsed.path) : resolve(ctx.workspacePath, parsed.path)
  if (!existsSync(absPath)) {
    return { ok: false, message: `Path not found: ${parsed.path}` }
  }
  const st = statSync(absPath)
  const existingTarget = parsed.datasetRef ? resolveDatasetByRef(datasets, parsed.datasetRef) : null
  if (existingTarget && isDatasetReadOnly(existingTarget)) {
    return {
      ok: false,
      message: `Dataset "${existingTarget.name}" is read-only (remote shared knowledge base); write blocked.`,
    }
  }

  if (st.isDirectory()) {
    if (existingTarget) {
      const existingLinked = existingTarget.linkedFolderPath?.trim()
      if (existingTarget.sourceType !== "LINKED_FOLDER" || !existingLinked) {
        return {
          ok: false,
          message: `Cannot link directory "${parsed.path}" into existing ${existingTarget.sourceType} dataset "${existingTarget.name}" (${existingTarget.id}); omit --dataset or specify a new dataset name.`,
        }
      }
      const existingNorm = normalizeComparablePath(existingLinked, ctx.workspacePath)
      const targetNorm = normalizeComparablePath(absPath, ctx.workspacePath)
      if (existingNorm !== targetNorm) {
        return {
          ok: false,
          message: `Dataset "${existingTarget.name}" (${existingTarget.id}) is already linked to "${existingLinked}", not "${parsed.path}"; omit --dataset or specify a new dataset name.`,
        }
      }
      const existingPreset = (existingTarget.profile?.preset ?? existingTarget.indexedProfile?.preset ?? "")
        .trim()
        .toUpperCase()
      if (parsed.preset && existingPreset !== parsed.preset) {
        return {
          ok: false,
          message: `Dataset "${existingTarget.name}" (${existingTarget.id}) already uses preset ${existingPreset || "custom"} (requested ${parsed.preset}); omit --preset to sync it or specify a new dataset name.`,
        }
      }
    }
    const dsName = existingTarget?.name ?? parsed.datasetRef ?? (basename(absPath) || "linked-docs")
    ctx.onProgress?.({
      operation: "add",
      datasetLabel: dsName,
      stage: "preparing",
      current: 0,
      total: 1,
      item: absPath,
    })
    try {
      const targetDs =
        existingTarget ??
        (await ctx.client.createDataset({
          name: dsName,
          scope: "WORKSPACE",
          sourceType: "LINKED_FOLDER",
          linkedFolderPath: absPath,
          preset: parsed.preset,
        }))
      const syncRes = await ctx.client.syncDataset(targetDs.id, (ev) => {
        ctx.onProgress?.(progressFromEvent(targetDs.name, ev))
      })
      const refreshed = await ctx.client.listDatasets().catch(() => datasets)
      return {
        ok: true,
        message: existingTarget
          ? `Synced linked folder "${targetDs.name}" (${syncRes.indexedCount ?? 0} docs indexed)`
          : `Linked & indexed "${targetDs.name}" (${syncRes.indexedCount ?? 0} docs indexed)`,
        datasets: refreshed,
      }
    } finally {
      ctx.onProgress?.(null)
    }
  }

  // Single file ingestion
  let targetDs = existingTarget
  if (!targetDs && parsed.datasetRef) {
    targetDs = await ctx.client.createDataset({
      name: parsed.datasetRef,
      scope: "PERSONAL",
      sourceType: "UPLOAD",
      preset: parsed.preset,
    })
  } else if (!targetDs) {
    const mountedTargets = activeMount.mountedDatasetIds
      .map((id) => datasets.find((d) => d.id === id))
      .filter((d): d is KnowledgeDatasetView => Boolean(d))
    if (mountedTargets.length > 0) {
      const writableMounted = mountedTargets.find((d) => !isDatasetReadOnly(d))
      if (!writableMounted) {
        return {
          ok: false,
          message: `Mounted dataset "${mountedTargets[0].name}" is read-only (remote shared); specify --dataset <local-id> to ingest.`,
        }
      }
      targetDs = writableMounted
    } else {
      targetDs =
        datasets.find((d) => !isDatasetReadOnly(d) && d.sourceType === "UPLOAD") ??
        (await ctx.client.createDataset({
          name: "Local Notes",
          scope: "PERSONAL",
          sourceType: "UPLOAD",
          preset: parsed.preset,
        }))
    }
  }

  const fileName = basename(absPath)
  ctx.onProgress?.({
    operation: "add",
    datasetLabel: targetDs.name,
    stage: "indexing",
    current: 1,
    total: 2,
    item: fileName,
  })
  try {
    const buf = readFileSync(absPath)
    const binary = isBinaryDocument(absPath)
    await ctx.client.uploadDocument(targetDs.id, {
      fileName,
      title: fileName,
      ...(binary ? { contentBase64: buf.toString("base64") } : { content: buf.toString("utf8") }),
    })
    ctx.onProgress?.({
      operation: "add",
      datasetLabel: targetDs.name,
      stage: "completed",
      current: 2,
      total: 2,
      item: fileName,
    })
    const refreshed = await ctx.client.listDatasets().catch(() => datasets)
    return {
      ok: true,
      message: `Ingested "${fileName}" into "${targetDs.name}"`,
      datasets: refreshed,
    }
  } finally {
    ctx.onProgress?.(null)
  }
}

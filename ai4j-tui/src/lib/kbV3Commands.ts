import type { KnowledgeDatasetView, KnowledgeSessionMount } from "../client/knowledgeClient.js"
import { isDatasetReadOnly, resolveDatasetByRef, type KbProgressState } from "./kbFormat.js"
import type {
  KnowledgeModelsApplyRequest,
  KnowledgeModelsApplyResponse,
  KnowledgeModelsDiscoverResponse,
  KnowledgeV3ApiClient,
  WikiCompileEstimate,
  WikiCompileResult,
  WikiIndexResponse,
  WikiMirrorSyncResult,
  WikiPageDetail,
} from "./kbV3Client.js"

export type ParsedKbV3Command =
  | { kind: "wiki"; action: "open" | "index"; datasetRef?: string }
  | { kind: "wiki"; action: "page"; slug: string; datasetRef?: string }
  | { kind: "wiki"; action: "compile"; datasetRef?: string; full: boolean; yes: boolean; language?: string }
  | { kind: "wiki"; action: "mirror"; datasetRef?: string; mirrorDir?: string }
  | { kind: "models"; action: "open" }
  | { kind: "models"; action: "apply"; target: string; compilerModel?: string }
  | { kind: "automount"; datasetRef: string; enabled: boolean }
  | { kind: "error"; message: string }

export interface KbV3CommandExtras {
  v3Client: KnowledgeV3ApiClient
  onProgress?: (state: KbProgressState | null) => void
}

export interface KbV3CommandPayload {
  openWiki?: {
    dataset: KnowledgeDatasetView
    initialView?: "index" | "page" | "compile"
    index?: WikiIndexResponse
    page?: WikiPageDetail
    estimate?: WikiCompileEstimate
    incremental?: boolean
  }
  openModels?: {
    discovered: KnowledgeModelsDiscoverResponse
  }
  wikiIndex?: WikiIndexResponse
  wikiPage?: WikiPageDetail
  wikiEstimate?: WikiCompileEstimate
  wikiCompileResult?: WikiCompileResult
  wikiMirrorResult?: WikiMirrorSyncResult
  modelsDiscover?: KnowledgeModelsDiscoverResponse
  modelsApply?: KnowledgeModelsApplyResponse
  updatedDataset?: KnowledgeDatasetView
}

export interface KbV3CommandContext {
  v3Client: KnowledgeV3ApiClient
  workspacePath: string
  sessionId?: string | null
  datasets: KnowledgeDatasetView[]
  mount: KnowledgeSessionMount
  onProgress?: (state: KbProgressState | null) => void
  listDatasets?: () => Promise<KnowledgeDatasetView[]>
}

export interface KbV3CommandResult {
  ok: boolean
  message: string
  datasets?: KnowledgeDatasetView[]
  lines?: string[]
  v3?: KbV3CommandPayload
}

function parseDatasetFlagOrPositional(
  args: string[],
  startIdx: number,
  usage: string,
): { ok: true; datasetRef?: string; full: boolean; yes: boolean; mirrorDir?: string; language?: string } | { ok: false; message: string } {
  let datasetRef: string | undefined
  let full = false
  let yes = false
  let mirrorDir: string | undefined
  let language: string | undefined

  for (let i = startIdx; i < args.length; i++) {
    const tok = args[i]
    if (tok === "--dataset" || tok === "-d") {
      const val = args[++i]
      if (!val) return { ok: false, message: `Missing value for --dataset. Usage: ${usage}` }
      datasetRef = val
    } else if (tok.startsWith("--dataset=")) {
      const val = tok.slice("--dataset=".length).trim()
      if (!val) return { ok: false, message: `Missing value for --dataset. Usage: ${usage}` }
      datasetRef = val
    } else if (tok === "--full") {
      full = true
    } else if (tok === "--yes" || tok === "-y") {
      yes = true
    } else if (tok === "--dir") {
      const val = args[++i]
      if (!val) return { ok: false, message: `Missing value for --dir. Usage: ${usage}` }
      mirrorDir = val
    } else if (tok.startsWith("--dir=")) {
      const val = tok.slice("--dir=".length).trim()
      if (!val) return { ok: false, message: `Missing value for --dir. Usage: ${usage}` }
      mirrorDir = val
    } else if (tok === "--lang" || tok === "--language") {
      const val = args[++i]?.trim()
      if (!val) return { ok: false, message: `Missing value for ${tok}. Usage: ${usage}` }
      language = val
    } else if (tok.startsWith("--lang=") || tok.startsWith("--language=")) {
      const eqIdx = tok.indexOf("=")
      const val = tok.slice(eqIdx + 1).trim()
      if (!val) return { ok: false, message: `Missing value for ${tok.slice(0, eqIdx)}. Usage: ${usage}` }
      language = val
    } else if (tok.startsWith("-")) {
      return { ok: false, message: `Unknown option "${tok}". Usage: ${usage}` }
    } else {
      datasetRef = datasetRef ? `${datasetRef} ${tok}` : tok
    }
  }
  return { ok: true, datasetRef, full, yes, mirrorDir, language }
}

export function parseKbV3Subcommand(sub: string, args: string[]): ParsedKbV3Command | null {
  if (sub === "wiki") {
    if (args.length === 0) return { kind: "wiki", action: "open" }
    const action = args[0].toLowerCase()
    if (action === "index") {
      const parsed = parseDatasetFlagOrPositional(args, 1, "/kb wiki index [dataset-ref]")
      return parsed.ok ? { kind: "wiki", action: "index", datasetRef: parsed.datasetRef } : { kind: "error", message: parsed.message }
    }
    if (action === "page") {
      const slug = args[1]?.trim()
      if (!slug || slug.startsWith("-")) return { kind: "error", message: "Usage: /kb wiki page <slug> [dataset-ref]" }
      const parsed = parseDatasetFlagOrPositional(args, 2, "/kb wiki page <slug> [dataset-ref]")
      return parsed.ok ? { kind: "wiki", action: "page", slug, datasetRef: parsed.datasetRef } : { kind: "error", message: parsed.message }
    }
    if (action === "compile") {
      const parsed = parseDatasetFlagOrPositional(args, 1, "/kb wiki compile [dataset-ref] [--full] [--yes]")
      return parsed.ok
        ? { kind: "wiki", action: "compile", datasetRef: parsed.datasetRef, full: parsed.full, yes: parsed.yes, language: parsed.language }
        : { kind: "error", message: parsed.message }
    }
    if (action === "mirror") {
      const parsed = parseDatasetFlagOrPositional(args, 1, "/kb wiki mirror [dataset-ref] [--dir <path>]")
      return parsed.ok
        ? { kind: "wiki", action: "mirror", datasetRef: parsed.datasetRef, mirrorDir: parsed.mirrorDir }
        : { kind: "error", message: parsed.message }
    }
    const parsed = parseDatasetFlagOrPositional(args, 0, "/kb wiki [index|page <slug>|compile|mirror] [dataset-ref]")
    return parsed.ok ? { kind: "wiki", action: "open", datasetRef: parsed.datasetRef } : { kind: "error", message: parsed.message }
  }

  if (sub === "models") {
    if (args.length === 0) return { kind: "models", action: "open" }
    if (args[0].toLowerCase() === "apply") {
      let target: string | undefined
      let compilerModel: string | undefined
      for (let i = 1; i < args.length; i++) {
        const tok = args[i]
        if (tok === "--compiler") {
          const val = args[++i]
          if (!val) return { kind: "error", message: "Missing value for --compiler" }
          compilerModel = val
        } else if (tok.startsWith("--compiler=")) {
          const val = tok.slice("--compiler=".length).trim()
          if (!val) return { kind: "error", message: "Missing value for --compiler" }
          compilerModel = val
        } else if (tok.startsWith("-")) {
          return { kind: "error", message: `Unknown option "${tok}". Usage: /kb models apply <provider-or-model>` }
        } else {
          target = target ? `${target} ${tok}` : tok
        }
      }
      if (!target) return { kind: "error", message: "Usage: /kb models apply <provider-or-model|clear>" }
      return { kind: "models", action: "apply", target, compilerModel }
    }
    return { kind: "error", message: `Unknown argument for /kb models: "${args[0]}". Usage: /kb models [apply <provider-or-model>]` }
  }

  if (sub === "automount") {
    if (args.length < 2) return { kind: "error", message: "Usage: /kb automount <dataset-ref> on|off" }
    const flagRaw = args[args.length - 1].trim().toLowerCase()
    const datasetRef = args.slice(0, -1).join(" ").trim()
    if (!datasetRef) return { kind: "error", message: "Usage: /kb automount <dataset-ref> on|off" }
    if (flagRaw === "on" || flagRaw === "true" || flagRaw === "1") return { kind: "automount", datasetRef, enabled: true }
    if (flagRaw === "off" || flagRaw === "false" || flagRaw === "0") return { kind: "automount", datasetRef, enabled: false }
    return { kind: "error", message: `Invalid /kb automount state "${args[args.length - 1]}". Use "on" or "off".` }
  }

  return null
}

function resolveLocalDatasetForV3(
  datasets: KnowledgeDatasetView[],
  mountedIds: string[],
  datasetRef: string | undefined,
  writableRequired: boolean,
  actionLabel: string,
): { ok: true; dataset: KnowledgeDatasetView } | { ok: false; message: string } {
  if (datasetRef) {
    const found = resolveDatasetByRef(datasets, datasetRef)
    if (!found) {
      const available = datasets.map((d) => d.id).slice(0, 5).join(", ")
      return {
        ok: false,
        message: `Knowledge dataset not found: "${datasetRef}"${available ? ` (available: ${available})` : ""}`,
      }
    }
    if (found.scope === "REMOTE" || (writableRequired && isDatasetReadOnly(found))) {
      return {
        ok: false,
        message: `${actionLabel} is not supported for REMOTE/read-only dataset "${found.name}" (${found.id}).`,
      }
    }
    return { ok: true, dataset: found }
  }

  const mounted = mountedIds
    .map((id) => datasets.find((d) => d.id === id))
    .filter((d): d is KnowledgeDatasetView => Boolean(d))
  if (mounted.length > 0) {
    const match = mounted.find(
      (d) => d.scope !== "REMOTE" && (!writableRequired || !isDatasetReadOnly(d)),
    )
    if (match) return { ok: true, dataset: match }
    return {
      ok: false,
      message: `${actionLabel} is blocked: mounted dataset "${mounted[0].name}" is REMOTE/read-only. Specify a local dataset.`,
    }
  }

  const firstLocal = datasets.find(
    (d) => d.scope !== "REMOTE" && (!writableRequired || !isDatasetReadOnly(d)),
  )
  if (firstLocal) return { ok: true, dataset: firstLocal }
  return {
    ok: false,
    message: `No local knowledge dataset found for ${actionLabel}. Create one with /kb add <path> first.`,
  }
}

export function formatWikiIndexLines(index: WikiIndexResponse): string[] {
  const lines = [
    `Wiki INDEX: ${index.datasetName} (rev ${index.wikiRevision} · ${index.pageCount} pages · ${index.recommendedStrategy}${index.obsidianVault ? " · Obsidian Vault" : ""})`,
  ]
  if (index.wikiMirrorDir) {
    lines.push(`Mirror Dir: ${index.wikiMirrorDir}`)
  }
  for (const p of index.pages.slice(0, 10)) {
    const badges: string[] = []
    if (p.humanEdited) badges.push("[humanEdited]")
    if (p.conflictCount > 0) badges.push(`[⚠ ${p.conflictCount} conflict]`)
    lines.push(`- [[${p.slug}]] ${p.title}${badges.length > 0 ? ` ${badges.join(" ")}` : ""}`)
  }
  return lines
}

export function formatWikiPageLines(page: WikiPageDetail): string[] {
  const lines = [
    `Wiki Page: ${page.title} ([[${page.slug}]] · rev ${page.wikiRevision}${page.humanEdited ? " · [humanEdited]" : ""})`,
  ]
  if (page.conflicts.length > 0) {
    lines.push(`Conflicts (${page.conflicts.length}): ${page.conflicts.join(" | ")}`)
  }
  if (page.outboundLinks.length > 0) {
    lines.push(`Wikilinks: ${page.outboundLinks.map((s) => `[[${s}]]`).join(", ")}`)
  }
  if (page.citations.length > 0) {
    lines.push(
      `Citations: ${page.citations.map((c) => `[${c.citationId}] ${c.sourceName || c.documentId || "source"}`).join(" · ")}`,
    )
  }
  return lines
}

export function formatModelsDiscoveryLines(discovered: KnowledgeModelsDiscoverResponse): string[] {
  const emb = discovered.current.embedding
  const activeEmb =
    emb.provider && emb.model
      ? `${emb.provider}/${emb.model}${emb.reuseProviderProfile ? ` (reusing profile ${emb.reuseProviderProfile})` : ""}`
      : "none (Local Fast / Zero-Embedding)"
  const lines = [`Active Embedding: ${activeEmb}`]
  if (discovered.reusableProviders.length > 0) {
    lines.push(
      `Reusable Chat Providers (${discovered.reusableProviders.length}): ` +
        discovered.reusableProviders
          .map((p) => `${p.profileName ?? p.provider} -> ${p.recommendedModel} (${p.secretMasked || "configured"})`)
          .join(" · "),
    )
  }
  const ol = discovered.ollama
  lines.push(
    ol.reachable
      ? `Local Ollama (${ol.baseUrl}, ${ol.probeMs}ms): ${ol.installedModels.length > 0 ? ol.installedModels.join(", ") : `reachable (suggest: ollama pull ${ol.suggestedPullModels[0] ?? "nomic-embed-text"})`}`
      : `Local Ollama (${ol.baseUrl}): offline`,
  )
  return lines
}

export function resolveModelApplyRequest(
  discovered: KnowledgeModelsDiscoverResponse,
  rawTarget: string,
  compilerModel?: string,
): { ok: true; request: KnowledgeModelsApplyRequest; label: string } | { ok: false; message: string } {
  const target = rawTarget.trim()
  const lower = target.toLowerCase()
  if (lower === "clear" || lower === "none" || lower === "off" || lower === "local") {
    return {
      ok: true,
      label: "Local Fast (cleared embedding)",
      request: {
        clearEmbedding: true,
        ...(compilerModel ? { wikiCompilerModel: compilerModel } : {}),
      },
    }
  }

  const providerMatch = discovered.reusableProviders.find((p) => {
    const keys = [p.id, p.profileName, p.reuseProviderProfile, p.provider, p.recommendedModel]
      .filter((k): k is string => Boolean(k))
      .map((k) => k.toLowerCase())
    return keys.some((k) => k === lower || k === `profile:${lower}` || k === `env:${lower}`)
  })
  if (providerMatch) {
    const req: KnowledgeModelsApplyRequest = providerMatch.reuseProviderProfile
      ? {
          reuseProviderProfile: providerMatch.reuseProviderProfile,
          provider: providerMatch.provider,
          model: providerMatch.recommendedModel,
          ...(providerMatch.dimensions ? { dimensions: providerMatch.dimensions } : {}),
          ...(compilerModel ? { wikiCompilerModel: compilerModel } : {}),
        }
      : {
          provider: providerMatch.provider,
          model: providerMatch.recommendedModel,
          ...(providerMatch.apiKeyRef ? { apiKeyRef: providerMatch.apiKeyRef } : {}),
          ...(providerMatch.baseUrl ? { baseUrl: providerMatch.baseUrl } : {}),
          ...(providerMatch.dimensions ? { dimensions: providerMatch.dimensions } : {}),
          ...(compilerModel ? { wikiCompilerModel: compilerModel } : {}),
        }
    return { ok: true, request: req, label: providerMatch.label }
  }

  const ollamaInstalled = discovered.ollama.installedModels ?? []
  const ollamaMatch = ollamaInstalled.find((m) => {
    const ml = m.toLowerCase()
    const base = ml.split(":")[0]
    return ml === lower || base === lower || `ollama:${ml}` === lower || `ollama:${base}` === lower
  })
  if (ollamaMatch) {
    return {
      ok: true,
      label: `Ollama (${ollamaMatch})`,
      request: {
        provider: "ollama",
        model: ollamaMatch,
        baseUrl: discovered.ollama.baseUrl,
        ...(compilerModel ? { wikiCompilerModel: compilerModel } : {}),
      },
    }
  }
  if (lower === "ollama") {
    if (!discovered.ollama.reachable) {
      return {
        ok: false,
        message: `Local Ollama is offline at ${discovered.ollama.baseUrl}. Start Ollama or apply a configured Chat Provider.`,
      }
    }
    const model = discovered.ollama.recommendedModel || "nomic-embed-text"
    return {
      ok: true,
      label: `Ollama (${model})`,
      request: {
        provider: "ollama",
        model,
        baseUrl: discovered.ollama.baseUrl,
        ...(compilerModel ? { wikiCompilerModel: compilerModel } : {}),
      },
    }
  }
  if (lower.startsWith("ollama:")) {
    const model = target.slice("ollama:".length).trim()
    if (model) {
      return {
        ok: true,
        label: `Ollama (${model})`,
        request: {
          provider: "ollama",
          model,
          baseUrl: discovered.ollama.baseUrl,
          ...(compilerModel ? { wikiCompilerModel: compilerModel } : {}),
        },
      }
    }
  }

  const suggestions = [
    ...discovered.reusableProviders.map((p) => p.profileName ?? p.provider),
    ...ollamaInstalled,
    "clear",
  ]
  return {
    ok: false,
    message: `No discovered model/provider preset matched "${target}". Available: ${suggestions.join(", ")}`,
  }
}

export async function executeKbV3Command(
  parsed: ParsedKbV3Command,
  ctx: KbV3CommandContext,
): Promise<KbV3CommandResult> {
  if (parsed.kind === "error") {
    return { ok: false, message: parsed.message }
  }

  if (parsed.kind === "automount") {
    const resolved = resolveLocalDatasetForV3(
      ctx.datasets,
      ctx.mount.mountedDatasetIds,
      parsed.datasetRef,
      true,
      "Auto-mount",
    )
    if (!resolved.ok) return resolved
    const updated = await ctx.v3Client.updateDataset(resolved.dataset.id, {
      autoMountWorkspace: parsed.enabled,
    })
    const nextDatasets = ctx.datasets.map((d) => (d.id === updated.id ? { ...d, ...updated } : d))
    return {
      ok: true,
      message: `Auto-mount ${parsed.enabled ? "enabled" : "disabled"} for "${updated.name}" (${updated.id})`,
      datasets: nextDatasets,
      v3: { updatedDataset: updated },
    }
  }

  if (parsed.kind === "models") {
    const discovered = await ctx.v3Client.discoverModels()
    if (parsed.action === "open") {
      const lines = formatModelsDiscoveryLines(discovered)
      return {
        ok: true,
        message: `Discovered ${discovered.reusableProviders.length} provider(s) · Ollama ${discovered.ollama.reachable ? `${discovered.ollama.installedModels.length} embed model(s)` : "offline"}`,
        lines,
        v3: { openModels: { discovered }, modelsDiscover: discovered },
      }
    }
    const matched = resolveModelApplyRequest(discovered, parsed.target, parsed.compilerModel)
    if (!matched.ok) return matched
    const applied = await ctx.v3Client.applyModels(matched.request)
    const refreshedDatasets = ctx.listDatasets
      ? await ctx.listDatasets().catch(() => ctx.datasets)
      : undefined
    const reindexNote = applied.reindexRequired
      ? ` · reindex required (${applied.datasetsRequiringReindex.length} dataset(s) — run /kb reindex)`
      : ""
    return {
      ok: true,
      message: `Applied embedding preset: ${matched.label}${reindexNote}`,
      ...(refreshedDatasets ? { datasets: refreshedDatasets } : {}),
      v3: { modelsDiscover: discovered, modelsApply: applied },
    }
  }

  // parsed.kind === "wiki"
  const writable = parsed.action === "compile" || parsed.action === "mirror"
  const resolved = resolveLocalDatasetForV3(
    ctx.datasets,
    ctx.mount.mountedDatasetIds,
    parsed.datasetRef,
    writable,
    `Knowledge Wiki ${parsed.action}`,
  )
  if (!resolved.ok) return resolved
  const ds = resolved.dataset

  if (parsed.action === "open" || parsed.action === "index") {
    const index = await ctx.v3Client.getWikiIndex(ds.id)
    const lines = formatWikiIndexLines(index)
    return {
      ok: true,
      message: `Wiki INDEX for "${ds.name}": rev ${index.wikiRevision} · ${index.pageCount} page(s) · ${index.recommendedStrategy}`,
      lines,
      v3: { openWiki: { dataset: ds, initialView: "index", index }, wikiIndex: index },
    }
  }

  if (parsed.action === "page") {
    const page = await ctx.v3Client.getWikiPage(ds.id, parsed.slug, true)
    const index = await ctx.v3Client.getWikiIndex(ds.id).catch(() => undefined)
    const lines = formatWikiPageLines(page)
    return {
      ok: true,
      message: `Wiki page [[${page.slug}]]: ${page.title}${page.humanEdited ? " [humanEdited]" : ""}`,
      lines,
      v3: {
        openWiki: { dataset: ds, initialView: "page", index, page },
        wikiIndex: index,
        wikiPage: page,
      },
    }
  }

  if (parsed.action === "mirror") {
    const res = await ctx.v3Client.syncWikiMirror(ds.id, parsed.mirrorDir)
    const refreshedDatasets = ctx.listDatasets
      ? await ctx.listDatasets().catch(() => ctx.datasets)
      : undefined
    return {
      ok: true,
      message: `Obsidian mirror synced (${res.mirrorDir}): pulled ${res.pulledHumanEdits.length} human edit(s), pushed ${res.pushedPages.length} page(s) · rev ${res.wikiRevision}`,
      ...(refreshedDatasets ? { datasets: refreshedDatasets } : {}),
      lines: [
        `Mirror Dir: ${res.mirrorDir}`,
        `Sentinel: ${res.sentinelPath}`,
        `Pulled human edits: ${res.pulledHumanEdits.length > 0 ? res.pulledHumanEdits.join(", ") : "none"}`,
        `Pushed pages (${res.pushedPages.length}): ${res.pushedPages.join(", ")}`,
      ],
      v3: { wikiMirrorResult: res },
    }
  }

  if (parsed.action !== "compile") {
    return { ok: false, message: "Unsupported /kb wiki action" }
  }
  const incremental = !parsed.full
  const estimate = await ctx.v3Client.estimateWikiCompile(ds.id, incremental)
  if (!parsed.yes) {
    const index = await ctx.v3Client.getWikiIndex(ds.id).catch(() => undefined)
    const lines = [
      `Wiki Compile Estimate (${incremental ? "incremental" : "full"}) for "${ds.name}":`,
      `Docs: ${estimate.docsToProcess}/${estimate.totalDocs} to process (${estimate.docsSkipped} skipped)`,
      `Estimated LLM calls: ${estimate.estimatedLlmCalls} · ~${estimate.estimatedInputTokens} in / ~${estimate.estimatedOutputTokens} out tokens`,
      `Compiler model: ${estimate.compilerModel || "active chat model"} (${estimate.llmAvailable ? "ready" : "unavailable"})`,
      `Confirm in modal (press y/Enter) or run /kb wiki compile ${ds.id}${parsed.full ? " --full" : ""} --yes`,
    ]
    return {
      ok: true,
      message: `Wiki estimate for "${ds.name}": ${estimate.docsToProcess}/${estimate.totalDocs} docs, ~${estimate.estimatedLlmCalls} LLM calls`,
      lines,
      v3: {
        openWiki: { dataset: ds, initialView: "compile", index, estimate, incremental },
        wikiIndex: index,
        wikiEstimate: estimate,
      },
    }
  }

  ctx.onProgress?.({
    operation: "wiki-compile",
    datasetLabel: ds.name,
    stage: "PLANNING",
    current: 0,
    total: Math.max(1, estimate.docsToProcess),
    message: `Starting ${incremental ? "incremental" : "full"} Wiki compile...`,
  })
  try {
    const result = await ctx.v3Client.compileWiki(
      ds.id,
      { incremental, language: parsed.language },
      {
        onProgress: (ev) => {
          ctx.onProgress?.({
            operation: "wiki-compile",
            datasetLabel: ds.name,
            stage: ev.phase || "SYNTHESIZING",
            current: ev.processedDocs,
            total: Math.max(1, ev.totalDocs),
            item: ev.currentDocName ?? undefined,
            message: ev.message ?? undefined,
          })
        },
      },
    )
    const refreshedDatasets = ctx.listDatasets
      ? await ctx.listDatasets().catch(() => ctx.datasets)
      : undefined
    return {
      ok: true,
      message: `Compiled Wiki for "${ds.name}": rev ${result.wikiRevision} · ${result.pageCount} pages (${result.preservedHumanPageCount} human-edited preserved)`,
      ...(refreshedDatasets ? { datasets: refreshedDatasets } : {}),
      v3: { wikiEstimate: estimate, wikiCompileResult: result },
    }
  } finally {
    ctx.onProgress?.(null)
  }
}

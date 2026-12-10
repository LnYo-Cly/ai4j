import type { DiscoveredProviderOption } from "@/types/knowledgeV3"
import { trimStr } from "./knowledgeUtils"

export type RagProviderOption = { id: string; label: string; discovered?: boolean }

const KNOWN_PROVIDER_LABELS: Record<string, string> = {
  openai: "OpenAI / Compatible", ollama: "Ollama (Local)", siliconflow: "SiliconFlow",
  dashscope: "DashScope / Qwen", qwen: "DashScope / Qwen", jina: "Jina AI",
  zhipu: "Zhipu AI", deepseek: "DeepSeek", openrouter: "OpenRouter",
  gemini: "Google Gemini", google: "Google Gemini", anthropic: "Anthropic",
  azure: "Azure OpenAI", moonshot: "Moonshot / Kimi", minimax: "MiniMax",
  baichuan: "Baichuan", doubao: "Doubao / Ark", volcengine: "Volcengine / Ark",
  cohere: "Cohere", voyage: "Voyage AI", mistral: "Mistral",
  groq: "Groq", together: "Together AI", fireworks: "Fireworks AI",
  huggingface: "Hugging Face", xai: "xAI", bedrock: "AWS Bedrock", vertex: "Google Vertex AI",
}

const makeBaseProviders = (ids: readonly string[], overrides?: Record<string, string>): readonly RagProviderOption[] =>
  ids.map((id) => ({ id, label: overrides?.[id] ?? KNOWN_PROVIDER_LABELS[id] }))

export const BASE_EMBEDDING_PROVIDERS: readonly RagProviderOption[] =
  makeBaseProviders(["openai", "ollama", "siliconflow", "dashscope", "jina", "zhipu"])

export const BASE_RERANKER_PROVIDERS: readonly RagProviderOption[] =
  makeBaseProviders(["jina", "siliconflow", "dashscope", "ollama", "openai"], { openai: "Custom Standard" })

export function formatRagProviderLabel(providerId: string, preferredLabel?: string | null): string {
  const cleanId = trimStr(providerId)
  if (!cleanId) return ""
  const known = KNOWN_PROVIDER_LABELS[cleanId.toLowerCase()]
  if (known) return known
  const pref = trimStr(preferredLabel)
  if (pref && pref.toLowerCase() !== "default") return pref
  return cleanId.split(/[-_\s]+/).filter(Boolean).map((p) => p.charAt(0).toUpperCase() + p.slice(1)).join(" ")
}

export function mergeRagProviderOptions(params: {
  baseOptions: readonly RagProviderOption[]
  currentProvider?: string | null
  discoveredProviders?: readonly DiscoveredProviderOption[] | null
}): RagProviderOption[] {
  const byLowerId = new Map<string, RagProviderOption>()
  const upsert = (idRaw: string, labelRaw?: string | null, discovered = false) => {
    const id = trimStr(idRaw)
    if (!id) return
    const key = id.toLowerCase()
    const existing = byLowerId.get(key)
    if (existing) {
      if (discovered && !existing.discovered) byLowerId.set(key, { ...existing, discovered: true })
      return
    }
    byLowerId.set(key, { id, label: trimStr(labelRaw) || formatRagProviderLabel(id), discovered })
  }
  for (const base of params.baseOptions) upsert(base.id, base.label, false)
  for (const opt of params.discoveredProviders || []) {
    const pid = trimStr(opt.provider)
    if (pid) upsert(pid, formatRagProviderLabel(pid, opt.profileName), true)
  }
  const current = trimStr(params.currentProvider)
  if (current) upsert(current, formatRagProviderLabel(current), false)
  return Array.from(byLowerId.values())
}

export function resolveSelectedProviderValue(
  provider: string | null | undefined, options: readonly RagProviderOption[], fallbackId: string,
): string {
  const clean = trimStr(provider)
  if (!clean) return fallbackId
  return options.find((o) => o.id.toLowerCase() === clean.toLowerCase())?.id ?? clean
}

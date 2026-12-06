import type { DiscoveredProviderOption } from "@/types/knowledgeV3"

export interface RagProviderOption {
  id: string
  label: string
  discovered?: boolean
}

export const BASE_EMBEDDING_PROVIDERS: readonly RagProviderOption[] = [
  { id: "openai", label: "OpenAI / Compatible" },
  { id: "ollama", label: "Ollama (Local)" },
  { id: "siliconflow", label: "SiliconFlow" },
  { id: "dashscope", label: "DashScope / Qwen" },
  { id: "jina", label: "Jina AI" },
  { id: "zhipu", label: "Zhipu AI" },
]

export const BASE_RERANKER_PROVIDERS: readonly RagProviderOption[] = [
  { id: "jina", label: "Jina AI" },
  { id: "siliconflow", label: "SiliconFlow" },
  { id: "dashscope", label: "DashScope / Qwen" },
  { id: "ollama", label: "Ollama (Local)" },
  { id: "openai", label: "Custom Standard" },
]

const KNOWN_PROVIDER_LABELS: Record<string, string> = {
  openai: "OpenAI / Compatible",
  ollama: "Ollama (Local)",
  siliconflow: "SiliconFlow",
  dashscope: "DashScope / Qwen",
  qwen: "DashScope / Qwen",
  jina: "Jina AI",
  zhipu: "Zhipu AI",
  deepseek: "DeepSeek",
  openrouter: "OpenRouter",
  gemini: "Google Gemini",
  google: "Google Gemini",
  anthropic: "Anthropic",
  azure: "Azure OpenAI",
  moonshot: "Moonshot / Kimi",
  minimax: "MiniMax",
  baichuan: "Baichuan",
  doubao: "Doubao / Ark",
  volcengine: "Volcengine / Ark",
  cohere: "Cohere",
  voyage: "Voyage AI",
  mistral: "Mistral",
  groq: "Groq",
  together: "Together AI",
  fireworks: "Fireworks AI",
  huggingface: "Hugging Face",
  xai: "xAI",
  bedrock: "AWS Bedrock",
  vertex: "Google Vertex AI",
}

/**
 * Formats a provider ID into a human-readable label without ever falling back to "OpenAI".
 */
export function formatRagProviderLabel(providerId: string, preferredLabel?: string | null): string {
  const cleanId = (providerId || "").trim()
  if (!cleanId) return ""
  const known = KNOWN_PROVIDER_LABELS[cleanId.toLowerCase()]
  if (known) return known
  const pref = (preferredLabel || "").trim()
  if (pref && pref.toLowerCase() !== "default") return pref
  return cleanId
    .split(/[-_\s]+/)
    .filter(Boolean)
    .map((part) => part.charAt(0).toUpperCase() + part.slice(1))
    .join(" ")
}

/**
 * Builds the merged, deduplicated provider option list for RAG Embedding/Reranker selects,
 * combining built-in providers, V3-discovered providers (e.g. deepseek/openrouter/gemini),
 * and the currently selected provider value so non-OpenAI providers never mislabel as "OpenAI".
 */
export function mergeRagProviderOptions(params: {
  baseOptions: readonly RagProviderOption[]
  currentProvider?: string | null
  discoveredProviders?: readonly DiscoveredProviderOption[] | null
}): RagProviderOption[] {
  const byLowerId = new Map<string, RagProviderOption>()
  const order: string[] = []

  const upsert = (idRaw: string, labelRaw?: string | null, discovered = false) => {
    const id = (idRaw || "").trim()
    if (!id) return
    const key = id.toLowerCase()
    const existing = byLowerId.get(key)
    if (existing) {
      if (discovered && !existing.discovered) {
        byLowerId.set(key, { ...existing, discovered: true })
      }
      return
    }
    const label = labelRaw?.trim() || formatRagProviderLabel(id)
    byLowerId.set(key, { id, label, discovered })
    order.push(key)
  }

  for (const base of params.baseOptions) {
    upsert(base.id, base.label, false)
  }

  for (const opt of params.discoveredProviders || []) {
    const pid = (opt.provider || "").trim()
    if (!pid) continue
    const label = formatRagProviderLabel(pid, opt.profileName)
    upsert(pid, label, true)
  }

  const current = (params.currentProvider || "").trim()
  if (current) {
    upsert(current, formatRagProviderLabel(current), false)
  }

  return order.map((key) => byLowerId.get(key)!)
}

/**
 * Resolves the canonical option value matching `provider` (case-insensitive) against `options`,
 * preserving custom/discovered provider values cleanly without falling back to the first option.
 */
export function resolveSelectedProviderValue(
  provider: string | null | undefined,
  options: readonly RagProviderOption[],
  fallbackId: string,
): string {
  const clean = (provider || "").trim()
  if (!clean) return fallbackId
  const matched = options.find((o) => o.id.toLowerCase() === clean.toLowerCase())
  return matched ? matched.id : clean
}

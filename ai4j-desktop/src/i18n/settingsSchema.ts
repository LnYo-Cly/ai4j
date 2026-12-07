import type { AppLocale } from "@/i18n"

interface FieldI18n {
  label: string
  description?: string
}

interface SectionI18n {
  title: string
  description?: string
  fields: Record<string, FieldI18n>
}

const EN_SETTINGS_SCHEMA: Record<string, SectionI18n> = {
  general: {
    title: "General & Interface",
    description: "Appearance, reasoning collapse density, and workspace layout",
    fields: {
      theme: { label: "Theme", description: "Choose light, dark, or follow system interface style" },
      chatProcessMode: {
        label: "Process Collapse Density",
        description: "Control how tool calls and thinking blocks display in chat",
      },
      transcriptWidthPercent: {
        label: "Transcript Width (%)",
        description: "Centered reading column width percentage (50–90)",
      },
      autoOpenRightbar: {
        label: "Auto-Open Workspace Dock",
        description: "Automatically expand the right files/preview/tasks dock on session open",
      },
    },
  },
  appearance: {
    title: "Appearance & Themes",
    description: "Independent Desktop GUI and Terminal TUI skins, parametric palettes, and theme import/export",
    fields: {},
  },
  agent: {
    title: "Agent & Context",
    description: "Default preset, output pruning, context compaction, and automatic retries",
    fields: {
      defaultPreset: { label: "Default Preset", description: "Default agent preset for new sessions" },
      retryEnabled: {
        label: "Auto-Retry & Reconnect",
        description: "Automatically retry with exponential backoff on 429, 5xx, or network hiccups",
      },
      maxRetries: {
        label: "Max Auto Retries",
        description: "Maximum automatic retries per model request (default 4)",
      },
      retryInitialDelayMs: {
        label: "Initial Retry Backoff (ms)",
        description: "Wait time before first retry before exponential backoff",
      },
      retryMaxDelayMs: {
        label: "Max Retry Backoff (ms)",
        description: "Upper bound in milliseconds between retry attempts (default 15000)",
      },
      retryMidStream: {
        label: "Mid-Stream Reconnect",
        description: "Automatically reset and retry if streaming drops before any tool call",
      },
      teamCollaborationEnabled: {
        label: "Enable Agent Teams",
        description: "Allow dispatching subagents and multi-agent collaboration tools",
      },
      a2uiEnabled: {
        label: "Enable A2UI Interactive UI",
        description: "Allow the agent to render native interactive cards, summaries, and structured forms when helpful (disable for plain Markdown with zero extra prompt tokens)",
      },
      outputStyle: {
        label: "Output Style",
        description: "auto (default pragmatic balance, 0 extra prompt tokens), concise (minimal prose), or explanatory (includes key design trade-offs)",
      },
      toolPruneMaxChars: {
        label: "Tool Output Prune Threshold (chars)",
        description: "Spill long tool outputs to .ai4j/spill/ while keeping head and tail",
      },
      toolPruneHeadChars: {
        label: "Prune Keep Head (chars)",
        description: "Leading characters preserved when pruning (default 4096)",
      },
      toolPruneTailChars: {
        label: "Prune Keep Tail (chars)",
        description: "Trailing characters preserved when pruning (default 1024)",
      },
      autoCompactEnabled: {
        label: "Auto-Compact Context",
        description: "Automatically compact conversation history when context nears capacity",
      },
      autoCompactPercent: {
        label: "Auto-Compact Threshold (%)",
        description: "Context utilization percentage that triggers compaction",
      },
    },
  },
  harness: {
    title: "Harness Governance & Closeout",
    description: "Standard/strict closeout policy and independent reviewer settings",
    fields: {
      profile: {
        label: "Closeout Policy",
        description: "standard (default, no mandatory sign-off) or strict (requires explicit consent)",
      },
      autoReviewer: {
        label: "Auto-Dispatch Independent Reviewer",
        description: "Automatically invoke closeout-reviewer after worker submission",
      },
    },
  },
  shell: {
    title: "Terminal & Shell",
    description: "Choose the shell environment used by bash/command tools",
    fields: {
      profile: {
        label: "Shell Profile",
        description: "auto picks the best available shell, or choose git-bash / pwsh / cmd / wsl",
      },
    },
  },
  webSearch: {
    title: "Web Search & Fetch",
    description: "Prefer native model search and configure optional Tavily / SearXNG / Brave / Jina",
    fields: {
      searchEnabled: { label: "Enable Web Search", description: "Master switch for web_search tools" },
      searchMode: {
        label: "Search Priority Mode",
        description: "auto (prefer native model search, fall back to client) / native / client / off",
      },
      searchProvider: {
        label: "Client Search Provider",
        description: "Backend used when native search is unavailable (auto: Tavily -> SearXNG -> Brave -> DuckDuckGo)",
      },
      fetchProvider: {
        label: "Web Fetch Provider",
        description: "builtin (direct HTML cleaning) / jina (r.jina.ai Markdown) / tavily (/extract)",
      },
      tavilyApiKey: { label: "Tavily API Key", description: "Optional; falls back to TAVILY_API_KEY" },
      searxngUrl: { label: "SearXNG Base URL", description: "Self-hosted SearXNG URL; falls back to SEARXNG_URL" },
      braveApiKey: { label: "Brave Search API Key", description: "Optional; falls back to BRAVE_API_KEY" },
      customSearchUrl: { label: "Custom Search URL", description: "JSON endpoint supporting {query} placeholder" },
      fetchTimeoutMs: { label: "Fetch Timeout (ms)", description: "Max HTTP wait time per fetch request" },
      maxFetchChars: { label: "Max Fetch Length (chars)", description: "Maximum text characters returned per page" },
    },
  },
  knowledge: {
    title: "Knowledge Retrieval",
    description: "Enabled by default: automatically searches available datasets on demand (zero overhead when empty); use # in chat to target specific datasets",
    fields: {
      enabled: {
        label: "Enable Knowledge Retrieval",
        description: "Default on: automatically mount all available datasets in new sessions",
      },
      retrievalMode: {
        label: "Default Retrieval Trigger",
        description: "TOOL_AUTO (agent calls knowledge tools on demand) / PRE_RETRIEVE (auto-inject context before every turn)",
      },
    },
  },
  network: {
    title: "Network & Proxy",
    description: "Follow system proxy with automatic failover on retry, and configure per-scope proxy policies for plugins and app updates",
    fields: {},
  },
  docParser: {
    title: "Document Parser & MinerU",
    description: "Parse PDF/Office files with MinerU OCR (cloud v4 with API key, token-free cloud v1 lite, or self-hosted /file_parse), engine-isolated cache, and built-in fallback",
    fields: {
      mineruEnabled: {
        label: "Enable MinerU Parser",
        description: "Prefer MinerU for structured PDF/Office Markdown extraction (with page/bbox layout anchors and images)",
      },
      mineruMode: {
        label: "MinerU Mode",
        description: "auto (blank endpoint -> cloud v4 with key or v1 lite without key; /file_parse -> self-hosted) / cloud / self-hosted / custom",
      },
      mineruBaseUrl: {
        label: "Cloud v4 Base URL (with API Key)",
        description: "Defaults to https://mineru.net/api/v4 (<= 200 MiB / 200 pages, full Markdown + layout coords + images)",
      },
      mineruLiteBaseUrl: {
        label: "Cloud v1 Lite Base URL (Token-Free)",
        description: "Defaults to https://mineru.net/api/v1/agent (token-free, IP rate-limited, <= 10 MiB / 20 pages, Markdown)",
      },
      mineruEndpoint: {
        label: "Self-Hosted / Custom Endpoint (Optional)",
        description: "Leave blank for cloud MinerU; enter http://127.0.0.1:8000/file_parse for self-hosted or a custom JSON endpoint",
      },
      mineruApiKey: {
        label: "MinerU API Key (Optional)",
        description: "Falls back to MINERU_API_KEY / MINERU_TOKEN; when omitted in cloud mode, automatically uses the token-free v1 lite path",
      },
    },
  },
  security: {
    title: "Security & Privacy Redaction",
    description: "Automatically mask API keys, tokens, and optional PII in tool outputs and logs",
    fields: {
      secretMaskEnabled: {
        label: "Secret Redaction",
        description: "Mask API keys, tokens, private keys, and passwords (keeping last 4 chars)",
      },
      piiMaskEnabled: {
        label: "PII Redaction",
        description: "Also mask phone numbers, IDs, emails, and bank card numbers (off by default)",
      },
    },
  },
  models: {
    title: "Model Metadata & Pricing Sync",
    description: "Sync context windows, capabilities, and pricing from models.dev every 24h",
    fields: {
      modelsDevSyncEnabled: {
        label: "Enable models.dev Background Sync",
        description: "Refresh model context limits, reasoning flags, and pricing via ETag every 24h",
      },
      modelsDevMirrorUrl: {
        label: "models.dev Mirror URL",
        description: "Defaults to https://models.dev/api.json; set a custom mirror if needed",
      },
    },
  },
  ragModels: {
    title: "Knowledge Embedding & Reranker",
    description: "Optional Embedding and Reranker configuration; local knowledge bases automatically run in zero-config BM25 lexical mode when Embedding is unconfigured",
    fields: {},
  },
}

interface OptionLabel {
  zh: string
  en: string
}

const SETTINGS_OPTION_LABELS: Record<string, Record<string, Record<string, OptionLabel>>> = {
  general: {
    theme: {
      light: { zh: "浅色", en: "Light" },
      dark: { zh: "深色", en: "Dark" },
      system: { zh: "跟随系统", en: "System" },
    },
    chatProcessMode: {
      concise: { zh: "精简", en: "Concise" },
      standard: { zh: "标准", en: "Standard" },
      detailed: { zh: "详细", en: "Detailed" },
      expanded: { zh: "展开", en: "Expanded" },
    },
  },
  agent: {
    defaultPreset: {
      standard: { zh: "日常开发", en: "Daily Dev" },
      harness: { zh: "项目治理", en: "Project Governance" },
      ptc: { zh: "脚本批处理", en: "Scripted Batch" },
      minimal: { zh: "轻量极简", en: "Lightweight" },
      creator: { zh: "插件扩展", en: "Plugin Builder" },
    },
    outputStyle: {
      auto: { zh: "自动均衡", en: "Auto" },
      concise: { zh: "极致精简", en: "Concise" },
      explanatory: { zh: "原理解释", en: "Explanatory" },
    },
  },
  harness: {
    profile: {
      standard: { zh: "标准模式", en: "Standard" },
      strict: { zh: "严格模式", en: "Strict" },
    },
  },
  shell: {
    profile: {
      auto: { zh: "自动选择", en: "Auto" },
      "git-bash": { zh: "Git Bash", en: "Git Bash" },
      pwsh: { zh: "PowerShell 7 (pwsh)", en: "PowerShell 7 (pwsh)" },
      powershell: { zh: "Windows PowerShell", en: "Windows PowerShell" },
      cmd: { zh: "命令提示符 (CMD)", en: "Command Prompt (CMD)" },
      wsl: { zh: "WSL", en: "WSL" },
      zsh: { zh: "zsh", en: "zsh" },
      bash: { zh: "bash", en: "bash" },
      sh: { zh: "sh", en: "sh" },
    },
  },
  webSearch: {
    searchMode: {
      auto: { zh: "自动优先", en: "Auto" },
      native: { zh: "仅模型原生", en: "Native" },
      client: { zh: "仅客户端", en: "Client" },
      off: { zh: "关闭", en: "Off" },
    },
    searchProvider: {
      auto: { zh: "自动选择", en: "Auto" },
      tavily: { zh: "Tavily", en: "Tavily" },
      searxng: { zh: "SearXNG", en: "SearXNG" },
      brave: { zh: "Brave", en: "Brave" },
      duckduckgo: { zh: "DuckDuckGo", en: "DuckDuckGo" },
      custom: { zh: "自定义", en: "Custom" },
    },
    fetchProvider: {
      builtin: { zh: "内置抓取", en: "Built-in" },
      jina: { zh: "Jina Reader", en: "Jina Reader" },
      tavily: { zh: "Tavily Extract", en: "Tavily Extract" },
    },
  },
  knowledge: {
    retrievalMode: {
      TOOL_AUTO: { zh: "工具自主检索", en: "Agent Tool Auto" },
      PRE_RETRIEVE: { zh: "每轮预检索", en: "Pre-Retrieve Every Turn" },
    },
  },
  docParser: {
    mineruMode: {
      auto: { zh: "自动识别", en: "Auto" },
      cloud: { zh: "云端服务", en: "Cloud" },
      "self-hosted": { zh: "自托管", en: "Self-Hosted" },
      custom: { zh: "自定义", en: "Custom" },
    },
  },
}

export function localizeSettingsSection(
  locale: AppLocale,
  sectionId: string,
  fallbackTitle: string,
  fallbackDescription?: string,
): { title: string; description?: string } {
  if (locale !== "en") return { title: fallbackTitle, description: fallbackDescription }
  const hit = EN_SETTINGS_SCHEMA[sectionId]
  return hit
    ? { title: hit.title, description: hit.description ?? fallbackDescription }
    : { title: fallbackTitle, description: fallbackDescription }
}

export function localizeSettingsField(
  locale: AppLocale,
  sectionId: string,
  fieldKey: string,
  fallbackLabel: string,
  fallbackDescription?: string,
): { label: string; description?: string } {
  if (locale !== "en") return { label: fallbackLabel, description: fallbackDescription }
  const hit = EN_SETTINGS_SCHEMA[sectionId]?.fields[fieldKey]
  return hit
    ? { label: hit.label, description: hit.description ?? fallbackDescription }
    : { label: fallbackLabel, description: fallbackDescription }
}

export function localizeSettingsOption(
  locale: AppLocale,
  sectionId: string,
  fieldKey: string,
  optionValue: string,
): string {
  const hit = SETTINGS_OPTION_LABELS[sectionId]?.[fieldKey]?.[optionValue]
  if (!hit) return optionValue
  return locale === "en" ? hit.en : hit.zh
}

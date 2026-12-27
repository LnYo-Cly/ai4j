import type { AppLocale } from "@/i18n"

type LabelPair = readonly [label: string, description?: string]

const EN_SECTIONS: Record<string, LabelPair> = {
  general: ["Conversation & Layout", "Appearance, reasoning collapse density, and workspace layout"],
  appearance: ["Appearance & Themes", "Independent Desktop GUI and Terminal TUI skins, parametric palettes, and theme import/export"],
  agent: ["Agent & Context", "Default preset, output pruning, context compaction, and automatic retries"],
  harness: ["Harness Governance & Closeout", "Standard/strict closeout policy and independent reviewer settings"],
  shell: ["Terminal & Shell", "Choose the shell environment used by bash/command tools"],
  webSearch: ["Web Search & Fetch", "Prefer native model search and configure optional Tavily / SearXNG / Brave / Jina"],
  knowledge: ["Knowledge Retrieval", "Enabled by default: automatically searches available datasets on demand (zero overhead when empty); use # in chat to target specific datasets"],
  network: ["Network & Proxy", "Follow system proxy with automatic failover on retry, and configure per-scope proxy policies for plugins and app updates"],
  docParser: ["Document Parser & MinerU", "Parse PDF/Office files with MinerU OCR (cloud v4 with API key, token-free cloud v1 lite, or self-hosted /file_parse), engine-isolated cache, and built-in fallback"],
  security: ["Security & Privacy Redaction", "Automatically mask API keys, tokens, and optional PII in tool outputs and logs"],
  models: ["Model Metadata & Pricing Sync", "Sync context windows, capabilities, and pricing from models.dev every 24h"],
  ragModels: ["Knowledge Embedding & Reranker", "Optional Embedding and Reranker configuration; local knowledge bases automatically run in zero-config BM25 lexical mode when Embedding is unconfigured"],
}

const EN_FIELDS: Record<string, LabelPair> = {
  "general.theme": ["Theme", "Choose light, dark, or follow system interface style"],
  "general.chatProcessMode": ["Process Collapse Density", "Control how tool calls and thinking blocks display in chat"],
  "general.transcriptWidthPercent": ["Transcript Width", ""],
  "general.autoOpenRightbar": ["Auto-Open Workspace Dock", "Automatically expand the right files/preview/tasks dock on session open"],
  "agent.defaultPreset": ["Default Preset", "Default agent preset for new sessions"],
  "agent.retryEnabled": ["Auto-Retry & Reconnect", "Automatically retry with exponential backoff on 429, 5xx, or network hiccups"],
  "agent.maxRetries": ["Max Auto Retries", "Maximum automatic retries per model request (default 4)"],
  "agent.retryInitialDelayMs": ["Initial Retry Backoff (ms)", "Wait time before first retry before exponential backoff"],
  "agent.retryMaxDelayMs": ["Max Retry Backoff (ms)", "Upper bound in milliseconds between retry attempts (default 15000)"],
  "agent.retryMidStream": ["Mid-Stream Reconnect", "Automatically reset and retry if streaming drops before any tool call"],
  "agent.teamCollaborationEnabled": ["Enable Agent Teams", "Allow dispatching subagents and multi-agent collaboration tools"],
  "agent.a2uiEnabled": ["Enable A2UI Interactive UI", "Allow the agent to render native interactive cards, summaries, and structured forms when helpful (disable for plain Markdown with zero extra prompt tokens)"],
  "agent.outputStyle": ["Output Style", "auto (default pragmatic balance, 0 extra prompt tokens), concise (minimal prose), or explanatory (includes key design trade-offs)"],
  "agent.toolPruneMaxChars": ["Tool Output Prune Threshold (chars)", "Spill long tool outputs to .ai4j/spill/ while keeping head and tail"],
  "agent.toolPruneHeadChars": ["Prune Keep Head (chars)", "Leading characters preserved when pruning (default 4096)"],
  "agent.toolPruneTailChars": ["Prune Keep Tail (chars)", "Trailing characters preserved when pruning (default 1024)"],
  "agent.autoCompactEnabled": ["Auto-Compact Context", "Automatically compact conversation history when context nears capacity"],
  "agent.autoCompactPercent": ["Auto-Compact Threshold (%)", "Context utilization percentage that triggers compaction"],
  "harness.profile": ["Closeout Policy", "standard (default, no mandatory sign-off) or strict (requires explicit consent)"],
  "harness.autoReviewer": ["Auto-Dispatch Independent Reviewer", "Automatically invoke closeout-reviewer after worker submission"],
  "shell.profile": ["Shell Profile", ""],
  "webSearch.searchEnabled": ["Enable Web Search", "Master switch for web_search tools"],
  "webSearch.searchMode": ["Search Priority Mode", "auto (prefer native model search, fall back to client) / native / client / off"],
  "webSearch.searchProvider": ["Client Search Provider", "Backend used when native search is unavailable (auto: Tavily -> SearXNG -> Brave -> DuckDuckGo)"],
  "webSearch.fetchProvider": ["Web Fetch Provider", "builtin (direct HTML cleaning) / jina (r.jina.ai Markdown) / tavily (/extract)"],
  "webSearch.tavilyApiKey": ["Tavily API Key", "Optional; falls back to TAVILY_API_KEY"],
  "webSearch.searxngUrl": ["SearXNG Base URL", "Self-hosted SearXNG URL; falls back to SEARXNG_URL"],
  "webSearch.braveApiKey": ["Brave Search API Key", "Optional; falls back to BRAVE_API_KEY"],
  "webSearch.customSearchUrl": ["Custom Search URL", "JSON endpoint supporting {query} placeholder"],
  "webSearch.fetchTimeoutMs": ["Fetch Timeout (ms)", "Max HTTP wait time per fetch request"],
  "webSearch.maxFetchChars": ["Max Fetch Length (chars)", "Maximum text characters returned per page"],
  "knowledge.enabled": ["Enable Knowledge Retrieval", "Default on: automatically mount all available datasets in new sessions"],
  "knowledge.retrievalMode": ["Default Retrieval Trigger", "TOOL_AUTO (agent calls knowledge tools on demand) / PRE_RETRIEVE (auto-inject context before every turn)"],
  "docParser.mineruEnabled": ["Enable MinerU Parser", "Prefer MinerU for structured PDF/Office Markdown extraction (with page/bbox layout anchors and images)"],
  "docParser.mineruMode": ["MinerU Mode", "auto (blank endpoint -> cloud v4 with key or v1 lite without key; /file_parse -> self-hosted) / cloud / self-hosted / custom"],
  "docParser.mineruBaseUrl": ["Cloud v4 Base URL (with API Key)", "Defaults to https://mineru.net/api/v4 (<= 200 MiB / 200 pages, full Markdown + layout coords + images)"],
  "docParser.mineruLiteBaseUrl": ["Cloud v1 Lite Base URL (Token-Free)", "Defaults to https://mineru.net/api/v1/agent (token-free, IP rate-limited, <= 10 MiB / 20 pages, Markdown)"],
  "docParser.mineruEndpoint": ["Self-Hosted / Custom Endpoint (Optional)", "Leave blank for cloud MinerU; enter http://127.0.0.1:8000/file_parse for self-hosted or a custom JSON endpoint"],
  "docParser.mineruApiKey": ["MinerU API Key (Optional)", "Falls back to MINERU_API_KEY / MINERU_TOKEN; when omitted in cloud mode, automatically uses the token-free v1 lite path"],
  "security.secretMaskEnabled": ["Secret Redaction", "Mask API keys, tokens, private keys, and passwords (keeping last 4 chars)"],
  "security.piiMaskEnabled": ["PII Redaction", "Also mask phone numbers, IDs, emails, and bank card numbers"],
  "models.modelsDevSyncEnabled": ["Enable models.dev Background Sync", "Refresh model context limits, reasoning flags, and pricing via ETag every 24h"],
  "models.modelsDevMirrorUrl": ["models.dev Mirror URL", "Defaults to https://models.dev/api.json; set a custom mirror if needed"],
}

const SETTINGS_OPTION_LABELS: Record<string, readonly [zh: string, en: string]> = {
  "general.theme.light": ["浅色", "Light"],
  "general.theme.dark": ["深色", "Dark"],
  "general.theme.system": ["跟随系统", "System"],
  "general.chatProcessMode.concise": ["精简", "Concise"],
  "general.chatProcessMode.standard": ["标准", "Standard"],
  "general.chatProcessMode.detailed": ["详细", "Detailed"],
  "general.chatProcessMode.expanded": ["展开", "Expanded"],
  "agent.defaultPreset.standard": ["日常开发", "Daily Dev"],
  "agent.defaultPreset.harness": ["项目治理", "Project Governance"],
  "agent.defaultPreset.ptc": ["脚本批处理", "Scripted Batch"],
  "agent.defaultPreset.minimal": ["轻量极简", "Lightweight"],
  "agent.defaultPreset.creator": ["插件扩展", "Plugin Builder"],
  "agent.outputStyle.auto": ["自动均衡", "Auto"],
  "agent.outputStyle.concise": ["极致精简", "Concise"],
  "agent.outputStyle.explanatory": ["原理解释", "Explanatory"],
  "harness.profile.standard": ["标准模式", "Standard"],
  "harness.profile.strict": ["严格模式", "Strict"],
  "shell.profile.auto": ["自动选择", "Auto"],
  "shell.profile.git-bash": ["Git Bash", "Git Bash"],
  "shell.profile.pwsh": ["PowerShell 7 (pwsh)", "PowerShell 7 (pwsh)"],
  "shell.profile.powershell": ["Windows PowerShell", "Windows PowerShell"],
  "shell.profile.cmd": ["命令提示符 (CMD)", "Command Prompt (CMD)"],
  "shell.profile.wsl": ["WSL", "WSL"],
  "shell.profile.zsh": ["zsh", "zsh"],
  "shell.profile.bash": ["bash", "bash"],
  "shell.profile.sh": ["sh", "sh"],
  "webSearch.searchMode.auto": ["自动优先", "Auto"],
  "webSearch.searchMode.native": ["仅模型原生", "Native"],
  "webSearch.searchMode.client": ["仅客户端", "Client"],
  "webSearch.searchMode.off": ["关闭", "Off"],
  "webSearch.searchProvider.auto": ["自动选择", "Auto"],
  "webSearch.searchProvider.tavily": ["Tavily", "Tavily"],
  "webSearch.searchProvider.searxng": ["SearXNG", "SearXNG"],
  "webSearch.searchProvider.brave": ["Brave", "Brave"],
  "webSearch.searchProvider.duckduckgo": ["DuckDuckGo", "DuckDuckGo"],
  "webSearch.searchProvider.custom": ["自定义", "Custom"],
  "webSearch.fetchProvider.builtin": ["内置抓取", "Built-in"],
  "webSearch.fetchProvider.jina": ["Jina Reader", "Jina Reader"],
  "webSearch.fetchProvider.tavily": ["Tavily Extract", "Tavily Extract"],
  "knowledge.retrievalMode.TOOL_AUTO": ["工具自主检索", "Agent Tool Auto"],
  "knowledge.retrievalMode.PRE_RETRIEVE": ["每轮预检索", "Pre-Retrieve Every Turn"],
  "docParser.mineruMode.auto": ["自动识别", "Auto"],
  "docParser.mineruMode.cloud": ["云端服务", "Cloud"],
  "docParser.mineruMode.self-hosted": ["自托管", "Self-Hosted"],
  "docParser.mineruMode.custom": ["自定义", "Custom"],
}

export function localizeSettingsSection(
  locale: AppLocale,
  sectionId: string,
  fallbackTitle: string,
  fallbackDescription?: string,
): { title: string; description?: string } {
  if (locale !== "en" && sectionId === "general") return { title: "对话与布局" }
  if (locale !== "en" && sectionId === "security") return { title: "安全与脱敏" }
  const hit = locale === "en" ? EN_SECTIONS[sectionId] : undefined
  return hit ? { title: hit[0], description: hit[1] ?? fallbackDescription } : { title: fallbackTitle, description: fallbackDescription }
}

export function localizeSettingsField(
  locale: AppLocale,
  sectionId: string,
  fieldKey: string,
  fallbackLabel: string,
  fallbackDescription?: string,
): { label: string; description?: string } {
  if (locale !== "en") {
    if (sectionId === "general" && fieldKey === "transcriptWidthPercent") return { label: "对话栏宽度" }
    if (sectionId === "shell" && fieldKey === "profile") return { label: "Shell 配置档" }
    if (sectionId === "security" && fieldKey === "piiMaskEnabled") return { label: "个人隐私 (PII) 脱敏", description: "额外屏蔽手机号、身份证号、邮箱与银行卡号" }
  }
  const hit = locale === "en" ? EN_FIELDS[`${sectionId}.${fieldKey}`] : undefined
  return hit ? { label: hit[0], description: hit[1] ?? fallbackDescription } : { label: fallbackLabel, description: fallbackDescription }
}

export function localizeSettingsOption(
  locale: AppLocale,
  sectionId: string,
  fieldKey: string,
  optionValue: string,
): string {
  const hit = SETTINGS_OPTION_LABELS[`${sectionId}.${fieldKey}.${optionValue}`]
  if (!hit) return optionValue
  return locale === "en" ? hit[1] : hit[0]
}

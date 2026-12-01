import type { KeyEvent, SelectOption } from "@opentui/core"
import { useKeyboard, useTerminalDimensions } from "@opentui/solid"
import { Show, createEffect, createMemo, createSignal } from "solid-js"
import type {
  FetchModelsInput,
  FetchModelsResult,
  ProviderConfigSnapshot,
  ProviderPreset,
  SaveProviderInput,
} from "../client/types.js"
import type { ResolvedTheme } from "../theme/themes.js"

export const FALLBACK_PRESETS: ProviderPreset[] = [
  {
    provider: "openai",
    label: "OpenAI",
    protocol: "chat",
    defaultModel: "gpt-4.1-mini",
    defaultBaseUrl: "https://api.openai.com/",
    requiresApiKey: true,
  },
  {
    provider: "deepseek",
    label: "DeepSeek",
    protocol: "chat",
    defaultModel: "deepseek-chat",
    defaultBaseUrl: "https://api.deepseek.com/",
    requiresApiKey: true,
  },
  {
    provider: "zhipu",
    label: "智谱 GLM (Coding Plan)",
    protocol: "chat",
    defaultModel: "glm-4.7",
    defaultBaseUrl: "https://open.bigmodel.cn/api/coding/paas/v4/",
    requiresApiKey: true,
  },
  {
    provider: "anthropic",
    label: "Anthropic Claude",
    protocol: "messages",
    defaultModel: "claude-sonnet-4-20250514",
    defaultBaseUrl: "https://api.anthropic.com/",
    requiresApiKey: true,
  },
  {
    provider: "gemini",
    label: "Google Gemini",
    protocol: "gemini",
    defaultModel: "gemini-2.5-flash",
    defaultBaseUrl: "https://generativelanguage.googleapis.com/",
    requiresApiKey: true,
  },
  {
    provider: "ollama",
    label: "Ollama (Local / No Key)",
    protocol: "chat",
    defaultModel: "qwen3.5:4b",
    defaultBaseUrl: "http://127.0.0.1:11434/",
    requiresApiKey: false,
  },
  {
    provider: "openai",
    label: "OpenAI-Compatible Custom",
    protocol: "chat",
    defaultModel: "gpt-4o-mini",
    defaultBaseUrl: "http://127.0.0.1:11434/",
    requiresApiKey: false,
  },
]

export interface ProviderSetupModalProps {
  open: boolean
  firstRun: boolean
  theme: ResolvedTheme
  presets: ProviderPreset[]
  currentConfig?: ProviderConfigSnapshot | null
  onFetchModels?: (input: FetchModelsInput) => Promise<FetchModelsResult>
  onSave: (input: SaveProviderInput) => Promise<void>
  onClose: () => void
}

type FieldKey = "model" | "baseUrl" | "apiKey"
const FIELDS: FieldKey[] = ["model", "baseUrl", "apiKey"]

export function ProviderSetupModal(props: ProviderSetupModalProps) {
  const dims = useTerminalDimensions()
  const modalWidth = () => Math.min(72, Math.max(50, dims().width - 8))

  const effectivePresets = createMemo(() =>
    props.presets && props.presets.length > 0 ? props.presets : FALLBACK_PRESETS,
  )

  const [step, setStep] = createSignal<"preset" | "form" | "models">("preset")
  const [selectedPreset, setSelectedPreset] = createSignal<ProviderPreset>(effectivePresets()[0])
  const [modelVal, setModelVal] = createSignal("")
  const [baseUrlVal, setBaseUrlVal] = createSignal("")
  const [apiKeyVal, setApiKeyVal] = createSignal("")
  const [activeField, setActiveField] = createSignal<FieldKey>("model")
  const [saving, setSaving] = createSignal(false)
  const [fetchingModels, setFetchingModels] = createSignal(false)
  const [fetchedModels, setFetchedModels] = createSignal<string[]>([])
  const [errorMsg, setErrorMsg] = createSignal<string | null>(null)

  createEffect(() => {
    if (props.open) {
      setStep("preset")
      setErrorMsg(null)
      setSaving(false)
      setFetchingModels(false)
    }
  })

  const presetOptions = createMemo<SelectOption[]>(() =>
    effectivePresets().map((p, idx) => ({
      name: p.label,
      description: `${p.defaultModel} · ${p.defaultBaseUrl}${p.requiresApiKey ? "" : " (no API key needed)"}`,
      value: String(idx),
    })),
  )

  const modelOptions = createMemo<SelectOption[]>(() =>
    fetchedModels().map((id) => ({
      name: id,
      description: `Select model ${id}`,
      value: id,
    })),
  )

  const openFormForPreset = (preset: ProviderPreset) => {
    setSelectedPreset(preset)
    const sameProvider = props.currentConfig?.provider === preset.provider
    setModelVal((sameProvider && props.currentConfig?.model) || preset.defaultModel)
    setBaseUrlVal((sameProvider && props.currentConfig?.baseUrl) || preset.defaultBaseUrl)
    setApiKeyVal("")
    setErrorMsg(null)
    setActiveField(preset.requiresApiKey ? "apiKey" : "baseUrl")
    setStep("form")
  }

  const triggerFetchModels = async () => {
    if (!props.onFetchModels || fetchingModels()) return
    const baseUrl = baseUrlVal().trim()
    if (!baseUrl) {
      setErrorMsg("Enter Base URL before fetching models.")
      setActiveField("baseUrl")
      return
    }
    setFetchingModels(true)
    setErrorMsg(null)
    try {
      const res = await props.onFetchModels({
        provider: selectedPreset().provider,
        baseUrl,
        apiKey: apiKeyVal().trim() || undefined,
      })
      setFetchingModels(false)
      if (!res.models || res.models.length === 0) {
        setErrorMsg(`No models returned from ${res.url}`)
        return
      }
      setFetchedModels(res.models)
      setStep("models")
    } catch (err) {
      setFetchingModels(false)
      setErrorMsg(err instanceof Error ? err.message : String(err))
    }
  }

  const submitForm = async () => {
    if (saving()) return
    const preset = selectedPreset()
    const model = modelVal().trim()
    const baseUrl = baseUrlVal().trim()
    const apiKey = apiKeyVal().trim()

    if (!model) {
      setErrorMsg("Model name is required.")
      setActiveField("model")
      return
    }
    const alreadyHasKey =
      props.currentConfig?.provider === preset.provider && props.currentConfig?.apiKeyConfigured
    if (preset.requiresApiKey && !apiKey && !alreadyHasKey) {
      setErrorMsg(`API key is required for ${preset.label}.`)
      setActiveField("apiKey")
      return
    }

    setSaving(true)
    setErrorMsg(null)
    try {
      await props.onSave({
        provider: preset.provider,
        protocol: preset.protocol,
        model,
        baseUrl: baseUrl || undefined,
        apiKey: apiKey || undefined,
      })
      setSaving(false)
      props.onClose()
    } catch (err) {
      setSaving(false)
      setErrorMsg(err instanceof Error ? err.message : String(err))
    }
  }

  useKeyboard((key: KeyEvent) => {
    if (!props.open) return
    if (key.name === "escape") {
      if (step() === "models") {
        setStep("form")
      } else if (step() === "form") {
        setStep("preset")
        setErrorMsg(null)
      } else {
        props.onClose()
      }
      return
    }
    if (step() === "form") {
      if (key.name === "tab" || key.name === "down") {
        const idx = FIELDS.indexOf(activeField())
        const next = key.shift ? (idx + FIELDS.length - 1) % FIELDS.length : (idx + 1) % FIELDS.length
        setActiveField(FIELDS[next])
        return
      }
      if (key.name === "up") {
        const idx = FIELDS.indexOf(activeField())
        setActiveField(FIELDS[(idx + FIELDS.length - 1) % FIELDS.length])
        return
      }
      if (key.ctrl && key.name === "f") {
        void triggerFetchModels()
        return
      }
      if (key.ctrl && key.name === "s") {
        void submitForm()
      }
    }
  })

  return (
    <Show when={props.open}>
      <box
        position="absolute"
        top={0}
        left={0}
        width="100%"
        height="100%"
        justifyContent="center"
        alignItems="center"
        zIndex={70}
      >
        <box
          flexDirection="column"
          width={modalWidth()}
          backgroundColor={props.theme.backgroundOverlay}
          border={true}
          borderStyle="rounded"
          borderColor={props.theme.primary}
          paddingLeft={2}
          paddingRight={2}
          paddingTop={1}
          paddingBottom={1}
          gap={1}
        >
          {/* Header */}
          <box flexDirection="row" justifyContent="space-between" width="100%">
            <text fg={props.theme.primary}>
              <b>
                {step() === "preset"
                  ? "Connect Model Provider"
                  : step() === "models"
                    ? `Select Model (${fetchedModels().length} available)`
                    : `Configure ${selectedPreset().label}`}
              </b>
            </text>
            <text fg={props.theme.textDim}>
              {step() === "preset" ? (props.firstRun ? "first-time setup" : "esc close") : "esc back"}
            </text>
          </box>

          <Show when={step() === "preset"}>
            <text fg={props.theme.textMuted}>
              {props.firstRun
                ? "选择你的模型提供商并填入 Key 即可开箱使用（配置自动保存至 ~/.ai4j/providers.json）"
                : "选择要切换或配置的模型提供商（随时可按 Ctrl+K 重新打开）"}
            </text>

            <select
              focused={props.open && step() === "preset"}
              height={Math.min(12, Math.max(6, dims().height - 14))}
              width="100%"
              options={presetOptions()}
              backgroundColor={props.theme.backgroundOverlay}
              focusedBackgroundColor={props.theme.backgroundOverlay}
              textColor={props.theme.text}
              focusedTextColor={props.theme.text}
              selectedBackgroundColor={props.theme.backgroundElement}
              selectedTextColor={props.theme.primary}
              descriptionColor={props.theme.textDim}
              selectedDescriptionColor={props.theme.textMuted}
              showDescription={true}
              showScrollIndicator={true}
              wrapSelection={true}
              onSelect={(_idx, opt) => {
                if (!opt) return
                const preset = effectivePresets()[Number(opt.value)]
                if (preset) openFormForPreset(preset)
              }}
            />

            <text fg={props.theme.textDim}>↑/↓ select provider · enter configure · esc close</text>
          </Show>

          <Show when={step() === "models"}>
            <select
              focused={props.open && step() === "models"}
              height={Math.min(14, Math.max(6, dims().height - 14))}
              width="100%"
              options={modelOptions()}
              backgroundColor={props.theme.backgroundOverlay}
              focusedBackgroundColor={props.theme.backgroundOverlay}
              textColor={props.theme.text}
              focusedTextColor={props.theme.text}
              selectedBackgroundColor={props.theme.backgroundElement}
              selectedTextColor={props.theme.primary}
              descriptionColor={props.theme.textDim}
              selectedDescriptionColor={props.theme.textMuted}
              showDescription={false}
              showScrollIndicator={true}
              wrapSelection={true}
              onSelect={(_idx, opt) => {
                if (!opt || typeof opt.value !== "string") return
                setModelVal(opt.value)
                setStep("form")
                setActiveField("apiKey")
              }}
            />
            <text fg={props.theme.textDim}>↑/↓ pick model · enter apply · esc back</text>
          </Show>

          <Show when={step() === "form"}>
            <box flexDirection="column" gap={1} width="100%">
              {/* Model field */}
              <box flexDirection="column" gap={0} width="100%">
                <box flexDirection="row" justifyContent="space-between" width="100%">
                  <text fg={activeField() === "model" ? props.theme.primary : props.theme.textMuted}>
                    <b>Model</b> ({selectedPreset().provider} · {selectedPreset().protocol})
                  </text>
                  <Show when={props.onFetchModels}>
                    <text fg={fetchingModels() ? props.theme.primary : props.theme.accent}>
                      {fetchingModels() ? "fetching /v1/models..." : "[Ctrl+F] Fetch models"}
                    </text>
                  </Show>
                </box>
                <input
                  focused={props.open && step() === "form" && activeField() === "model"}
                  value={modelVal()}
                  placeholder="e.g. deepseek-chat / gpt-4.1-mini / auto/claude-sonnet-5-5"
                  placeholderColor={props.theme.textDim}
                  backgroundColor={props.theme.backgroundElement}
                  focusedBackgroundColor={props.theme.backgroundElement}
                  textColor={props.theme.text}
                  focusedTextColor={props.theme.text}
                  width="100%"
                  onInput={(v: string) => setModelVal(v)}
                  onSubmit={() => setActiveField("baseUrl")}
                />
              </box>

              {/* Base URL field */}
              <box flexDirection="column" gap={0} width="100%">
                <text fg={activeField() === "baseUrl" ? props.theme.primary : props.theme.textMuted}>
                  <b>Base URL</b>
                </text>
                <input
                  focused={props.open && step() === "form" && activeField() === "baseUrl"}
                  value={baseUrlVal()}
                  placeholder="https://api.openai.com/ or http://127.0.0.1:3425/"
                  placeholderColor={props.theme.textDim}
                  backgroundColor={props.theme.backgroundElement}
                  focusedBackgroundColor={props.theme.backgroundElement}
                  textColor={props.theme.text}
                  focusedTextColor={props.theme.text}
                  width="100%"
                  onInput={(v: string) => setBaseUrlVal(v)}
                  onSubmit={() => setActiveField("apiKey")}
                />
              </box>

              {/* API Key field */}
              <box flexDirection="column" gap={0} width="100%">
                <text fg={activeField() === "apiKey" ? props.theme.primary : props.theme.textMuted}>
                  <b>API Key</b>{" "}
                  {selectedPreset().requiresApiKey
                    ? props.currentConfig?.provider === selectedPreset().provider &&
                      props.currentConfig?.apiKeyConfigured
                      ? `(saved: ${props.currentConfig.apiKeyMasked} · leave blank to keep)`
                      : "(required)"
                    : "(optional for local gateway)"}
                </text>
                <input
                  focused={props.open && step() === "form" && activeField() === "apiKey"}
                  value={apiKeyVal()}
                  placeholder={selectedPreset().requiresApiKey ? "sk-..." : "optional"}
                  placeholderColor={props.theme.textDim}
                  backgroundColor={props.theme.backgroundElement}
                  focusedBackgroundColor={props.theme.backgroundElement}
                  textColor={props.theme.text}
                  focusedTextColor={props.theme.text}
                  width="100%"
                  onInput={(v: string) => setApiKeyVal(v)}
                  onSubmit={() => void submitForm()}
                />
              </box>

              <Show when={errorMsg()}>
                {(err) => <text fg={props.theme.error}>✗ {err()}</text>}
              </Show>

              <box flexDirection="row" justifyContent="space-between" width="100%" paddingTop={1}>
                <text fg={saving() ? props.theme.primary : props.theme.success}>
                  <b>{saving() ? "Saving & connecting..." : "[Enter on API Key / Ctrl+S] Save & Connect"}</b>
                </text>
                <text fg={props.theme.textDim}>tab next · ctrl+f models · esc back</text>
              </box>
            </box>
          </Show>
        </box>
      </box>
    </Show>
  )
}

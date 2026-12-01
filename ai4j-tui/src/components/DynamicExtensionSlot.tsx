import { pathToFileURL } from "node:url"
import { ErrorBoundary, For, Show, createEffect, createSignal, type Component } from "solid-js"
import type { PluginTuiSlotItem } from "../client/types.js"
import type { ResolvedTheme } from "../theme/themes.js"

export interface DynamicSlotContextProps {
  theme: ResolvedTheme
  model: string
  provider: string
  pluginCount: number
  contextPercent: number
}

export interface DynamicExtensionSlotProps extends DynamicSlotContextProps {
  slots: PluginTuiSlotItem[]
  fallbackNotice: string
}

interface LoadedSlotEntry {
  pluginId: string
  name: string
  component?: Component<DynamicSlotContextProps>
  error?: string
}

/**
 * Dynamically imports and mounts OpenTUI `.tsx` plugin widgets inside Sidebar EXTENSION SLOT
 * using Bun's native runtime TypeScript/JSX loader, isolated inside Solid `<ErrorBoundary>`
 * so a buggy user/AI-created UI plugin can never crash the main terminal interface.
 */
export function DynamicExtensionSlot(props: DynamicExtensionSlotProps) {
  const [loaded, setLoaded] = createSignal<LoadedSlotEntry[]>([])

  createEffect(() => {
    const items = props.slots
    if (!items || items.length === 0) {
      setLoaded([])
      return
    }
    let cancelled = false
    void Promise.all(
      items.map(async (slot): Promise<LoadedSlotEntry> => {
        try {
          const url = `${pathToFileURL(slot.path).href}?v=${slot.updatedAt || Date.now()}`
          const mod = (await import(url)) as { default?: Component<DynamicSlotContextProps> }
          if (typeof mod.default !== "function") {
            return {
              pluginId: slot.pluginId,
              name: slot.name,
              error: "Slot module must export a default Solid component",
            }
          }
          return {
            pluginId: slot.pluginId,
            name: slot.name,
            component: mod.default,
          }
        } catch (err) {
          return {
            pluginId: slot.pluginId,
            name: slot.name,
            error: err instanceof Error ? err.message : String(err),
          }
        }
      }),
    ).then((entries) => {
      if (!cancelled) setLoaded(entries)
    })
    return () => {
      cancelled = true
    }
  })

  return (
    <box flexDirection="column" gap={1} width="100%">
      <box flexDirection="row" justifyContent="space-between" width="100%">
        <text fg={props.theme.accent}>
          <b>EXTENSION SLOT</b>
        </text>
        <text fg={props.theme.textDim}>ctrl+e</text>
      </box>
      <Show
        when={loaded().length > 0}
        fallback={<text fg={props.theme.textMuted}>{props.fallbackNotice}</text>}
      >
        <For each={loaded()}>
          {(entry) => (
            <box flexDirection="column" gap={0} width="100%">
              <Show
                when={entry.component}
                fallback={
                  <text fg={props.theme.error}>
                    ✗ {entry.name}: {entry.error}
                  </text>
                }
              >
                {(Comp) => (
                  <ErrorBoundary
                    fallback={(err) => (
                      <text fg={props.theme.error}>
                        ✗ {entry.name} crashed: {err instanceof Error ? err.message : String(err)}
                      </text>
                    )}
                  >
                    {Comp()({
                      theme: props.theme,
                      model: props.model,
                      provider: props.provider,
                      pluginCount: props.pluginCount,
                      contextPercent: props.contextPercent,
                    })}
                  </ErrorBoundary>
                )}
              </Show>
            </box>
          )}
        </For>
      </Show>
    </box>
  )
}

import { AlertTriangle } from "lucide-react"
import { Component, type ErrorInfo, type ReactNode } from "react"
import type { A2uiEnvelope } from "@/a2ui/types"
import { cn } from "@/lib/utils"
import { A2uiSlotNode } from "@/slots/a2uiSlotNode"
import type { GuiPluginBundle, SessionSnapshot, SessionStats } from "@/types"

/**
 * Declarative UI node returned by external ESM plugins or manifest `guiSlots`,
 * allowing plugins to extend or replace GUI surfaces with zero React build toolchain.
 */
export type DeclarativeSlotNode =
  | { kind: "pill"; text: string; title?: string; tone?: "neutral" | "blue" | "emerald" | "amber" }
  | { kind: "text"; text: string }
  | { kind: "cards"; heading?: string; subtitle?: string; items: Array<{ label: string; value: string; hint?: string }> }
  | { kind: "markdown"; content: string }
  | { kind: "list"; heading?: string; items: Array<{ title: string; subtitle?: string; badge?: string }> }
  | { kind: "a2ui"; envelope: A2uiEnvelope }

export interface SlotRenderProps {
  session?: SessionSnapshot | null
  stats?: SessionStats | null
  settings?: Record<string, Record<string, unknown>>
  [key: string]: unknown
}

export type SlotRenderer = (props: SlotRenderProps) => ReactNode | DeclarativeSlotNode | null
export type SlotHocRenderer = (children: ReactNode, props: SlotRenderProps) => ReactNode

export interface SingleSlotEntry {
  ownerId: string
  priority: number
  render: SlotRenderer
}

export interface ListSlotEntry {
  id: string
  ownerId: string
  order: number
  title?: string
  icon?: string
  render: SlotRenderer
}

export interface KeyedSlotEntry {
  key: string
  ownerId: string
  title: string
  icon?: string
  order: number
  render: SlotRenderer
}

export interface ChainSlotEntry {
  id: string
  ownerId: string
  priority: number
  match: (props: SlotRenderProps) => boolean
  render: SlotRenderer
}

export interface HocSlotEntry {
  id: string
  ownerId: string
  priority: number
  wrap: SlotHocRenderer
}

export interface PluginSlotApi {
  registerSingle(slotId: string, entry: { priority?: number; render: SlotRenderer }): () => void
  registerList(
    slotId: string,
    entry: { id: string; order?: number; title?: string; icon?: string; render: SlotRenderer },
  ): () => void
  registerKeyed(
    slotId: string,
    key: string,
    entry: { title: string; icon?: string; order?: number; render: SlotRenderer },
  ): () => void
  registerChain(
    slotId: string,
    entry: {
      id: string
      priority?: number
      match: (props: SlotRenderProps) => boolean
      render: SlotRenderer
    },
  ): () => void
  registerHoc(slotId: string, entry: { id: string; priority?: number; wrap: SlotHocRenderer }): () => void
}

/**
 * Modular GUI Building-Block Slot Engine modelled after DeepSeek Harness `@deepseek-ai/dsh-client-ui-slots`.
 * Supports all 5 composable slot kinds (`single`, `list`, `keyed`, `chain`, `hoc`) with scoped
 * plugin ownership so disabling or removing a plugin automatically disposes every UI contribution.
 */
export class UiSlotRegistry {
  private singles = new Map<string, SingleSlotEntry[]>()
  private lists = new Map<string, ListSlotEntry[]>()
  private keyed = new Map<string, Map<string, KeyedSlotEntry>>()
  private chains = new Map<string, ChainSlotEntry[]>()
  private hocs = new Map<string, HocSlotEntry[]>()
  private listeners = new Set<() => void>()
  private loadedBundleVersions = new Map<string, string>()

  subscribe(listener: () => void): () => void {
    this.listeners.add(listener)
    return () => this.listeners.delete(listener)
  }

  private notify() {
    for (const fn of this.listeners) {
      try {
        fn()
      } catch {
        // isolate subscriber errors
      }
    }
  }

  createScopedApi(ownerId: string): PluginSlotApi {
    return {
      registerSingle: (slotId, entry) => {
        const list = this.singles.get(slotId) ?? []
        const item: SingleSlotEntry = { ownerId, priority: entry.priority ?? 100, render: entry.render }
        list.push(item)
        list.sort((a, b) => a.priority - b.priority)
        this.singles.set(slotId, list)
        this.notify()
        return () => {
          const curr = this.singles.get(slotId)
          if (!curr) return
          const next = curr.filter((x) => x !== item)
          if (next.length === 0) this.singles.delete(slotId)
          else this.singles.set(slotId, next)
          this.notify()
        }
      },
      registerList: (slotId, entry) => {
        const list = this.lists.get(slotId) ?? []
        const filtered = list.filter((x) => !(x.ownerId === ownerId && x.id === entry.id))
        const item: ListSlotEntry = {
          id: entry.id,
          ownerId,
          order: entry.order ?? 100,
          title: entry.title,
          icon: entry.icon,
          render: entry.render,
        }
        filtered.push(item)
        filtered.sort((a, b) => a.order - b.order)
        this.lists.set(slotId, filtered)
        this.notify()
        return () => {
          const curr = this.lists.get(slotId)
          if (!curr) return
          this.lists.set(
            slotId,
            curr.filter((x) => x !== item),
          )
          this.notify()
        }
      },
      registerKeyed: (slotId, key, entry) => {
        const map = this.keyed.get(slotId) ?? new Map<string, KeyedSlotEntry>()
        const item: KeyedSlotEntry = {
          key,
          ownerId,
          title: entry.title,
          icon: entry.icon,
          order: entry.order ?? 100,
          render: entry.render,
        }
        map.set(key, item)
        this.keyed.set(slotId, map)
        this.notify()
        return () => {
          const curr = this.keyed.get(slotId)
          if (curr && curr.get(key) === item) {
            curr.delete(key)
            this.notify()
          }
        }
      },
      registerChain: (slotId, entry) => {
        const list = this.chains.get(slotId) ?? []
        const item: ChainSlotEntry = {
          id: entry.id,
          ownerId,
          priority: entry.priority ?? 100,
          match: entry.match,
          render: entry.render,
        }
        list.push(item)
        list.sort((a, b) => a.priority - b.priority)
        this.chains.set(slotId, list)
        this.notify()
        return () => {
          const curr = this.chains.get(slotId)
          if (!curr) return
          this.chains.set(
            slotId,
            curr.filter((x) => x !== item),
          )
          this.notify()
        }
      },
      registerHoc: (slotId, entry) => {
        const list = this.hocs.get(slotId) ?? []
        const item: HocSlotEntry = {
          id: entry.id,
          ownerId,
          priority: entry.priority ?? 100,
          wrap: entry.wrap,
        }
        list.push(item)
        list.sort((a, b) => a.priority - b.priority)
        this.hocs.set(slotId, list)
        this.notify()
        return () => {
          const curr = this.hocs.get(slotId)
          if (!curr) return
          this.hocs.set(
            slotId,
            curr.filter((x) => x !== item),
          )
          this.notify()
        }
      },
    }
  }

  disposeOwner(ownerId: string) {
    for (const [k, list] of this.singles) {
      const next = list.filter((x) => x.ownerId !== ownerId)
      if (next.length === 0) this.singles.delete(k)
      else this.singles.set(k, next)
    }
    for (const [k, list] of this.lists) {
      this.lists.set(
        k,
        list.filter((x) => x.ownerId !== ownerId),
      )
    }
    for (const map of this.keyed.values()) {
      for (const [key, entry] of map) {
        if (entry.ownerId === ownerId) map.delete(key)
      }
    }
    for (const [k, list] of this.chains) {
      this.chains.set(
        k,
        list.filter((x) => x.ownerId !== ownerId),
      )
    }
    for (const [k, list] of this.hocs) {
      this.hocs.set(
        k,
        list.filter((x) => x.ownerId !== ownerId),
      )
    }
    this.notify()
  }

  getSingle(slotId: string): SingleSlotEntry | null {
    const list = this.singles.get(slotId)
    return list && list.length > 0 ? list[0] : null
  }

  getList(slotId: string): ListSlotEntry[] {
    return [...(this.lists.get(slotId) ?? [])]
  }

  getKeyedEntries(slotId: string): KeyedSlotEntry[] {
    const map = this.keyed.get(slotId)
    if (!map) return []
    return Array.from(map.values()).sort((a, b) => a.order - b.order)
  }

  getKeyed(slotId: string, key: string): KeyedSlotEntry | null {
    return this.keyed.get(slotId)?.get(key) ?? null
  }

  resolveChain(slotId: string, props: SlotRenderProps): ChainSlotEntry | null {
    const list = this.chains.get(slotId) ?? []
    for (const entry of list) {
      try {
        if (entry.match(props)) return entry
      } catch {
        // ignore faulty matcher
      }
    }
    return null
  }

  getHocs(slotId: string): HocSlotEntry[] {
    return [...(this.hocs.get(slotId) ?? [])]
  }

  applyHocs(slotId: string, children: ReactNode, props: SlotRenderProps): ReactNode {
    const list = this.hocs.get(slotId) ?? []
    return list.reduce<ReactNode>((acc, entry) => {
      try {
        return entry.wrap(acc, props)
      } catch {
        return acc
      }
    }, children)
  }

  /**
   * Synchronizes live external plugin GUI bundles (declarative `guiSlots` + dynamic ESM `entryUrl`).
   * Automatically disposes removed or disabled plugins with zero leftover UI.
   */
  async syncPluginBundles(
    bundles: GuiPluginBundle[],
    resolveUrl: (entryUrl: string) => string,
  ): Promise<void> {
    const activeIds = new Set(bundles.map((b) => `plugin:${b.pluginId}`))
    for (const loadedOwner of Array.from(this.loadedBundleVersions.keys())) {
      if (!activeIds.has(loadedOwner)) {
        this.disposeOwner(loadedOwner)
        this.loadedBundleVersions.delete(loadedOwner)
      }
    }

    for (const bundle of bundles) {
      const ownerId = `plugin:${bundle.pluginId}`
      const versionKey = `${bundle.entryUrl ?? ""}:${bundle.updatedAt ?? 0}:${JSON.stringify(bundle.guiSlots ?? [])}`
      if (this.loadedBundleVersions.get(ownerId) === versionKey) {
        continue
      }
      this.disposeOwner(ownerId)
      const scopedSlots = this.createScopedApi(ownerId)

      // 1. Register declarative manifest guiSlots (zero-JS build plugins)
      if (Array.isArray(bundle.guiSlots)) {
        for (const raw of bundle.guiSlots) {
          const slotName = String(raw.slot ?? "")
          const id = String(raw.id ?? `${bundle.pluginId}-slot`)
          const title = String(raw.title ?? bundle.name)
          const order = typeof raw.order === "number" ? raw.order : 100
          const content = String(raw.content ?? raw.text ?? "")
          if (!slotName) continue
          if (
            slotName === "rightbar.tab" ||
            slotName === "rightdock.tab" ||
            slotName === "main.panel" ||
            slotName === "conversation.view"
          ) {
            scopedSlots.registerKeyed(slotName, id, {
              title,
              order,
              render: () => ({ kind: "markdown", content }),
            })
          } else {
            scopedSlots.registerList(slotName, {
              id,
              title,
              order,
              render: () => ({ kind: "pill", text: content || title }),
            })
          }
        }
      }

      // 2. Dynamically load ESM plugin bundle if present
      if (bundle.entryUrl) {
        try {
          const base = resolveUrl(bundle.entryUrl)
          const cacheBusted = `${base}${base.includes("?") ? "&" : "?"}v=${bundle.updatedAt ?? Date.now()}`
          const mod = (await import(/* @vite-ignore */ cacheBusted)) as {
            default?: (ctx: { pluginId: string; slots: PluginSlotApi }) => void
            register?: (ctx: { pluginId: string; slots: PluginSlotApi }) => void
          }
          const registerFn = mod.default ?? mod.register
          if (typeof registerFn === "function") {
            registerFn({ pluginId: bundle.pluginId, slots: scopedSlots })
          }
        } catch (err) {
          console.warn(`[ai4j-desktop] Failed to load GUI plugin bundle '${bundle.pluginId}':`, err)
        }
      }

      this.loadedBundleVersions.set(ownerId, versionKey)
    }
  }
}

export function isDeclarativeSlotNode(val: unknown): val is DeclarativeSlotNode {
  return (
    typeof val === "object" &&
    val !== null &&
    "kind" in val &&
    typeof (val as { kind: unknown }).kind === "string"
  )
}

export function renderSlotOutput(raw: ReactNode | DeclarativeSlotNode | null | undefined): ReactNode {
  if (raw == null) return null
  if (!isDeclarativeSlotNode(raw)) return raw as ReactNode

  if (raw.kind === "pill") {
    const toneClass =
      raw.tone === "blue"
        ? "text-blue-600 dark:text-blue-400"
        : raw.tone === "emerald"
          ? "text-emerald-600 dark:text-emerald-400"
          : raw.tone === "amber"
            ? "text-amber-600 dark:text-amber-400"
            : "text-zinc-500 dark:text-zinc-400"
    return (
      <span
        title={raw.title}
        className={cn(
          "inline-flex items-center gap-1 rounded px-1.5 py-0.5 text-[11px] font-medium bg-zinc-100/80 dark:bg-zinc-800/80",
          toneClass,
        )}
      >
        {raw.text}
      </span>
    )
  }

  if (raw.kind === "text") {
    return <span className="text-xs text-zinc-600 dark:text-zinc-300">{raw.text}</span>
  }

  if (raw.kind === "cards") {
    return (
      <div className="space-y-3 p-3">
        {raw.heading && (
          <div>
            <div className="text-xs font-semibold text-zinc-800 dark:text-zinc-100">{raw.heading}</div>
            {raw.subtitle && <div className="mt-0.5 text-[11px] text-zinc-500">{raw.subtitle}</div>}
          </div>
        )}
        <div className="grid grid-cols-1 gap-2">
          {raw.items.map((item, idx) => (
            <div
              key={`${item.label}-${idx}`}
              className="flex items-center justify-between rounded-lg border border-zinc-200/80 bg-zinc-50/70 px-3 py-2 dark:border-zinc-800 dark:bg-zinc-900/60"
            >
              <span className="text-[11px] text-zinc-500">{item.label}</span>
              <span className="font-mono text-xs font-medium text-zinc-800 dark:text-zinc-100">{item.value}</span>
            </div>
          ))}
        </div>
      </div>
    )
  }

  if (raw.kind === "list") {
    return (
      <div className="space-y-2 p-3">
        {raw.heading && <div className="text-xs font-semibold text-zinc-800 dark:text-zinc-100">{raw.heading}</div>}
        <div className="space-y-1.5">
          {raw.items.map((item, idx) => (
            <div
              key={`${item.title}-${idx}`}
              className="flex items-center justify-between rounded-lg border border-zinc-200/80 px-2.5 py-1.5 text-xs dark:border-zinc-800"
            >
              <div className="min-w-0">
                <div className="truncate font-medium text-zinc-800 dark:text-zinc-100">{item.title}</div>
                {item.subtitle && <div className="truncate text-[11px] text-zinc-500">{item.subtitle}</div>}
              </div>
              {item.badge && (
                <span className="ml-2 shrink-0 rounded bg-zinc-100 px-1.5 py-0.5 text-[10px] text-zinc-600 dark:bg-zinc-800 dark:text-zinc-300">
                  {item.badge}
                </span>
              )}
            </div>
          ))}
        </div>
      </div>
    )
  }

  if (raw.kind === "markdown") {
    return (
      <div className="whitespace-pre-wrap p-3 text-xs leading-relaxed text-zinc-700 dark:text-zinc-300">
        {raw.content}
      </div>
    )
  }
  if (raw.kind === "a2ui" && raw.envelope) {
    return <A2uiSlotNode envelope={raw.envelope} />
  }
  return null
}

function extractPluginId(ownerId: string): string | null {
  return ownerId.startsWith("plugin:") ? ownerId.slice("plugin:".length) : null
}

interface SlotErrorBoundaryProps {
  slotId: string
  ownerId: string
  compact?: boolean
  fallback?: ReactNode
  onDisablePlugin?: (pluginId: string) => void
  children: ReactNode
}

interface SlotErrorBoundaryState {
  hasError: boolean
  errorMessage: string
}

/**
 * Isolates plugin UI slot failures so a buggy plugin degrades cleanly to a small error card
 * with a disable action instead of white-screening AI4J Studio.
 */
export class SlotErrorBoundary extends Component<SlotErrorBoundaryProps, SlotErrorBoundaryState> {
  state: SlotErrorBoundaryState = { hasError: false, errorMessage: "" }

  static getDerivedStateFromError(error: Error): SlotErrorBoundaryState {
    return {
      hasError: true,
      errorMessage: error?.message || "Plugin render error",
    }
  }

  componentDidCatch(error: Error, info: ErrorInfo) {
    console.warn(
      `[AI4J Studio] Slot '${this.props.slotId}' owned by '${this.props.ownerId}' crashed:`,
      error,
      info.componentStack,
    )
  }

  render() {
    if (!this.state.hasError) {
      return this.props.children
    }
    const pluginId = extractPluginId(this.props.ownerId)
    if (this.props.compact) {
      return (
        <span
          title={`${this.props.slotId} (${this.props.ownerId}): ${this.state.errorMessage}`}
          className="inline-flex items-center gap-1 rounded-md border border-rose-200/80 bg-rose-50/80 px-1.5 py-0.5 text-[10.5px] text-rose-700 dark:border-rose-900/70 dark:bg-rose-500/15 dark:text-rose-300"
        >
          <AlertTriangle className="h-3 w-3 shrink-0" />
          <span className="max-w-[120px] truncate">{pluginId || this.props.ownerId}</span>
          {pluginId && this.props.onDisablePlugin && (
            <button
              type="button"
              onClick={() => this.props.onDisablePlugin?.(pluginId)}
              className="ml-0.5 underline hover:text-rose-900 dark:hover:text-rose-100 cursor-pointer"
            >
              停用
            </button>
          )}
        </span>
      )
    }

    return (
      <div className="space-y-2">
        <div className="flex flex-wrap items-center justify-between gap-2 rounded-xl border border-rose-200/85 bg-rose-50/70 px-3 py-2 text-[11.5px] text-rose-800 dark:border-rose-900/70 dark:bg-rose-500/12 dark:text-rose-200">
          <div className="flex min-w-0 items-center gap-2">
            <AlertTriangle className="h-3.5 w-3.5 shrink-0 text-rose-500" />
            <div className="min-w-0">
              <div className="truncate font-medium">
                插件插槽异常 · <span className="font-mono">{this.props.slotId}</span>
              </div>
              <div className="truncate text-[10.5px] opacity-80">
                {pluginId || this.props.ownerId}: {this.state.errorMessage}
              </div>
            </div>
          </div>
          <div className="flex shrink-0 items-center gap-1.5">
            <button
              type="button"
              onClick={() => this.setState({ hasError: false, errorMessage: "" })}
              className="rounded-md border border-rose-200 bg-white px-2 py-0.5 text-[11px] font-medium text-rose-700 hover:bg-rose-50 dark:border-rose-800 dark:bg-zinc-900 dark:text-rose-300 cursor-pointer"
            >
              重试
            </button>
            {pluginId && this.props.onDisablePlugin && (
              <button
                type="button"
                onClick={() => this.props.onDisablePlugin?.(pluginId)}
                className="rounded-md bg-rose-600 px-2 py-0.5 text-[11px] font-medium text-white hover:bg-rose-700 cursor-pointer"
              >
                停用插件
              </button>
            )}
          </div>
        </div>
        {this.props.fallback ?? null}
      </div>
    )
  }
}

function SlotRenderInvoker({
  render,
  props,
}: {
  render: SlotRenderer
  props: SlotRenderProps
}) {
  return <>{renderSlotOutput(render(props))}</>
}

export function SlotSingleView({
  registry,
  slotId,
  props,
  fallback,
  compact = false,
  onDisablePlugin,
}: {
  registry: UiSlotRegistry
  slotId: string
  props: SlotRenderProps
  fallback?: ReactNode
  compact?: boolean
  onDisablePlugin?: (pluginId: string) => void
}) {
  const entry = registry.getSingle(slotId)
  if (!entry) return <>{fallback ?? null}</>
  return (
    <SlotErrorBoundary
      slotId={slotId}
      ownerId={entry.ownerId}
      compact={compact}
      fallback={fallback}
      onDisablePlugin={onDisablePlugin}
    >
      <SlotRenderInvoker render={entry.render} props={props} />
    </SlotErrorBoundary>
  )
}

export function SlotListView({
  registry,
  slotId,
  props,
  compact = true,
  itemClassName,
  onDisablePlugin,
}: {
  registry: UiSlotRegistry
  slotId: string
  props: SlotRenderProps
  compact?: boolean
  itemClassName?: string
  onDisablePlugin?: (pluginId: string) => void
}) {
  const entries = registry.getList(slotId)
  if (entries.length === 0) return null
  return (
    <>
      {entries.map((entry) => (
        <span key={`${entry.ownerId}:${entry.id}`} className={cn("inline-flex items-center", itemClassName)}>
          <SlotErrorBoundary
            slotId={`${slotId}:${entry.id}`}
            ownerId={entry.ownerId}
            compact={compact}
            onDisablePlugin={onDisablePlugin}
          >
            <SlotRenderInvoker render={entry.render} props={props} />
          </SlotErrorBoundary>
        </span>
      ))}
    </>
  )
}

export function SlotKeyedView({
  entry,
  slotId,
  props,
  compact = false,
  fallback,
  onDisablePlugin,
}: {
  entry: KeyedSlotEntry | null | undefined
  slotId: string
  props: SlotRenderProps
  compact?: boolean
  fallback?: ReactNode
  onDisablePlugin?: (pluginId: string) => void
}) {
  if (!entry) return <>{fallback ?? null}</>
  return (
    <SlotErrorBoundary
      slotId={`${slotId}:${entry.key}`}
      ownerId={entry.ownerId}
      compact={compact}
      fallback={fallback}
      onDisablePlugin={onDisablePlugin}
    >
      <SlotRenderInvoker render={entry.render} props={props} />
    </SlotErrorBoundary>
  )
}

export function SlotChainView({
  registry,
  slotId,
  props,
  fallback,
  onDisablePlugin,
}: {
  registry: UiSlotRegistry
  slotId: string
  props: SlotRenderProps
  fallback?: ReactNode
  onDisablePlugin?: (pluginId: string) => void
}) {
  const matched = registry.resolveChain(slotId, props)
  if (!matched) return <>{fallback ?? null}</>
  return (
    <SlotErrorBoundary
      slotId={`${slotId}:${matched.id}`}
      ownerId={matched.ownerId}
      fallback={fallback}
      onDisablePlugin={onDisablePlugin}
    >
      <SlotRenderInvoker render={matched.render} props={props} />
    </SlotErrorBoundary>
  )
}

function HocWrapperInvoker({
  entry,
  props,
  children,
}: {
  entry: HocSlotEntry
  props: SlotRenderProps
  children: ReactNode
}) {
  return <>{entry.wrap(children, props)}</>
}

export function SlotHocView({
  registry,
  slotId,
  props,
  children,
  onDisablePlugin,
}: {
  registry: UiSlotRegistry
  slotId: string
  props: SlotRenderProps
  children: ReactNode
  onDisablePlugin?: (pluginId: string) => void
}) {
  const entries = registry.getHocs(slotId)
  if (entries.length === 0) return <>{children}</>
  return entries.reduce<ReactNode>((acc, entry) => {
    return (
      <SlotErrorBoundary
        key={`${entry.ownerId}:${entry.id}`}
        slotId={`${slotId}:${entry.id}`}
        ownerId={entry.ownerId}
        fallback={acc}
        onDisablePlugin={onDisablePlugin}
      >
        <HocWrapperInvoker entry={entry} props={props}>
          {acc}
        </HocWrapperInvoker>
      </SlotErrorBoundary>
    )
  }, children)
}

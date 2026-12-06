import i18n from "@/i18n"

interface TauriInvokeGlobal {
  __TAURI__?: {
    core?: {
      invoke?: <T>(cmd: string, args?: Record<string, unknown>) => Promise<T>
    }
  }
}

export type TauriInvokeFn = <T>(cmd: string, args?: Record<string, unknown>) => Promise<T>

function resolveWindow(win?: unknown): TauriInvokeGlobal | undefined {
  if (win !== undefined) {
    return win && typeof win === "object" ? (win as TauriInvokeGlobal) : undefined
  }
  if (typeof window === "undefined") return undefined
  return window as unknown as TauriInvokeGlobal
}

export function getTauriInvoke(win?: unknown): TauriInvokeFn | null {
  const invoke = resolveWindow(win)?.__TAURI__?.core?.invoke
  return typeof invoke === "function" ? invoke : null
}

export function isTauriRuntime(win?: unknown): boolean {
  return getTauriInvoke(win) !== null
}

export function canUseNativeFolderPicker(options: {
  isLocalTarget: boolean
  win?: unknown
}): boolean {
  return Boolean(options.isLocalTarget) && isTauriRuntime(options.win)
}

export async function pickNativeFolder(options?: {
  defaultPath?: string
  title?: string
  unsupportedMessage?: string
  win?: unknown
}): Promise<string | null> {
  const invoke = getTauriInvoke(options?.win)
  if (!invoke) {
    throw new Error(
      options?.unsupportedMessage || i18n.t("knowledge.modals.nativePickerUnsupported"),
    )
  }
  const args: Record<string, unknown> = {}
  const defaultPath = options?.defaultPath?.trim()
  if (defaultPath) args.defaultPath = defaultPath
  const title = options?.title?.trim()
  if (title) args.title = title

  const picked = await invoke<string | null | undefined>("pick_folder", args)
  if (typeof picked !== "string") return null
  const trimmed = picked.trim()
  return trimmed ? trimmed : null
}

export function inferFolderDisplayName(folderPath: string): string {
  const trimmed = folderPath.trim()
  if (!trimmed) return ""
  const stripped = trimmed.replace(/[\\/]+$/, "")
  if (!stripped) return trimmed.startsWith("/") ? "/" : trimmed
  if (/^[A-Za-z]:$/.test(stripped)) return `${stripped}\\`
  const parts = stripped.split(/[\\/]+/).filter(Boolean)
  return parts[parts.length - 1] || trimmed
}

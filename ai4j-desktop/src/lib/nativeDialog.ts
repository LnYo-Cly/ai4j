import i18n from "@/i18n"
import {
  getTauriInvoke as getTauriBridgeInvoke,
  isTauriRuntime as isTauriBridgeRuntime,
  type TauriInvokeFn,
} from "@/lib/tauriBridge"

export type { TauriInvokeFn }

export function getTauriInvoke(win?: unknown): TauriInvokeFn | null {
  return getTauriBridgeInvoke(win)
}

export const isTauriRuntime = (win?: unknown): boolean => isTauriBridgeRuntime(win) && getTauriInvoke(win) !== null

export const canUseNativeFolderPicker = (options: { isLocalTarget: boolean; win?: unknown }): boolean =>
  Boolean(options.isLocalTarget) && isTauriRuntime(options.win)

export async function pickNativeFolder(options?: {
  defaultPath?: string; title?: string; unsupportedMessage?: string; win?: unknown
}): Promise<string | null> {
  const invoke = getTauriInvoke(options?.win)
  if (!invoke) throw new Error(options?.unsupportedMessage || i18n.t("knowledge.modals.nativePickerUnsupported"))
  const args: Record<string, unknown> = {}
  if (options?.defaultPath?.trim()) args.defaultPath = options.defaultPath.trim()
  if (options?.title?.trim()) args.title = options.title.trim()
  const picked = await invoke<string | null | undefined>("pick_folder", args)
  return typeof picked === "string" && picked.trim() ? picked.trim() : null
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

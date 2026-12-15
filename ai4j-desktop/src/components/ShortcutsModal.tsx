import { Keyboard } from "lucide-react"
import { useTranslation } from "react-i18next"
import { Dialog, DialogContent, DialogTitle } from "@/components/ui/dialog"
import { Kbd, KbdGroup } from "@/components/ui/kbd"

export interface ShortcutsModalProps { open: boolean; isMac: boolean; onClose: () => void }

const GROUPS: ReadonlyArray<[string, ReadonlyArray<[string, string[]]>]> = [
  ["groupNav", [
    ["openPalette", ["MOD", "K"]], ["openShortcuts", ["MOD", "/"]], ["toggleOverview", ["MOD", "Alt", "O"]], ["toggleDock", ["MOD", "B"]],
    ["newChat", ["MOD", "Shift", "N"]], ["zoomIn", ["MOD", "+"]], ["zoomOut", ["MOD", "-"]], ["resetZoom", ["MOD", "0"]],
  ]],
  ["groupComposer", [
    ["sendMessage", ["Enter"]], ["newLine", ["Shift", "Enter"]], ["quoteSelection", ["MOD", "L"]], ["sideQuestion", ["MOD", "E"]],
    ["promptHistory", ["↑", "↓"]], ["slashMention", ["/", "@"]], ["abortGen", ["Esc", "Esc"]], ["approvalKeys", ["Y", "A", "N"]],
  ]],
  ["groupTrace", [["traceNav", ["↑", "↓"]], ["closeOverlay", ["Esc"]]]],
]

export function ShortcutsModal({ open, isMac, onClose }: ShortcutsModalProps) {
  const { t } = useTranslation()
  const mod = isMac ? "⌘" : "Ctrl"
  return (
    <Dialog open={open} onOpenChange={(next) => !next && onClose()}>
      <DialogContent className="max-w-lg overflow-hidden p-0">
        <div className="flex items-center justify-between border-b border-[var(--ai4j-border-subtle)] px-5 py-3.5 pr-12">
          <DialogTitle className="flex items-center gap-2 text-[14px]"><Keyboard className="h-4 w-4 text-[var(--ai4j-accent)]" /><span>{t("shortcutsWave3.title")}</span></DialogTitle>
        </div>
        <div className="ai4j-scroll-fade-y max-h-[68vh] space-y-5 overflow-y-auto px-5 py-4">
          {GROUPS.map(([groupKey, rows]) => (
            <div key={groupKey} className="space-y-2">
              <div className="text-[12px] font-medium text-[var(--ai4j-text-dim)]">{t(`shortcutsWave3.${groupKey}`)}</div>
              <div className="divide-y divide-[var(--ai4j-border-subtle)] rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)]">
                {rows.map(([rowKey, keys]) => (
                  <div key={rowKey} className="flex items-center justify-between gap-4 px-3.5 py-2 text-[12px]">
                    <span className="text-[var(--ai4j-text-secondary)]">{t(`shortcutsWave3.${rowKey}`)}</span>
                    <KbdGroup keys={keys.map((k) => (k === "MOD" ? mod : k))} />
                  </div>
                ))}
              </div>
            </div>
          ))}
        </div>
        <div className="flex items-center justify-between border-t border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-5 py-2.5 text-[12px] text-[var(--ai4j-text-dim)]">
          <span className="inline-flex items-center gap-1.5"><span>{t("shortcutsWave3.footerOpenPrefix")}</span><Kbd size="xs">?</Kbd><span>{t("shortcutsWave3.footerOpenSuffix")}</span></span>
          <span className="inline-flex items-center gap-1.5"><span>{t("shortcutsWave3.footerPress")}</span><Kbd size="xs">Esc</Kbd><span>{t("shortcutsWave3.footerClose")}</span></span>
        </div>
      </DialogContent>
    </Dialog>
  )
}

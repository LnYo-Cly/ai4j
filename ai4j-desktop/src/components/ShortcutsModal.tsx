import { Keyboard } from "lucide-react"
import { useTranslation } from "react-i18next"
import { Dialog, DialogContent, DialogTitle } from "@/components/ui/dialog"
import { Kbd, KbdGroup } from "@/components/ui/kbd"

export interface ShortcutsModalProps {
  open: boolean
  isMac: boolean
  onClose: () => void
}

interface ShortcutRow {
  label: string
  keys: string[]
}

interface ShortcutGroup {
  title: string
  rows: ShortcutRow[]
}

export function ShortcutsModal({ open, isMac, onClose }: ShortcutsModalProps) {
  const { t } = useTranslation()
  const mod = isMac ? "⌘" : "Ctrl"

  const groups: ShortcutGroup[] = [
    {
      title: t("shortcutsWave3.groupNav"),
      rows: [
        { label: t("shortcutsWave3.openPalette"), keys: [mod, "K"] },
        { label: t("shortcutsWave3.openShortcuts"), keys: [mod, "/"] },
        { label: t("shortcutsWave3.toggleDock"), keys: [mod, "B"] },
        { label: t("shortcutsWave3.newChat"), keys: [mod, "Shift", "N"] },
        { label: t("shortcutsWave3.zoomIn"), keys: [mod, "+"] },
        { label: t("shortcutsWave3.zoomOut"), keys: [mod, "-"] },
        { label: t("shortcutsWave3.resetZoom"), keys: [mod, "0"] },
      ],
    },
    {
      title: t("shortcutsWave3.groupComposer"),
      rows: [
        { label: t("shortcutsWave3.sendMessage"), keys: ["Enter"] },
        { label: t("shortcutsWave3.newLine"), keys: ["Shift", "Enter"] },
        { label: t("shortcutsWave3.quoteSelection"), keys: [mod, "L"] },
        { label: t("shortcutsWave3.sideQuestion"), keys: [mod, "E"] },
        { label: t("shortcutsWave3.promptHistory"), keys: ["↑", "↓"] },
        { label: t("shortcutsWave3.slashMention"), keys: ["/", "@"] },
        { label: t("shortcutsWave3.abortGen"), keys: ["Esc", "Esc"] },
        { label: t("shortcutsWave3.approvalKeys"), keys: ["Y", "A", "N"] },
      ],
    },
    {
      title: t("shortcutsWave3.groupTrace"),
      rows: [
        { label: t("shortcutsWave3.traceNav"), keys: ["↑", "↓"] },
        { label: t("shortcutsWave3.closeOverlay"), keys: ["Esc"] },
      ],
    },
  ]

  return (
    <Dialog open={open} onOpenChange={(next) => !next && onClose()}>
      <DialogContent className="max-w-lg overflow-hidden p-0">
        <div className="flex items-center justify-between border-b border-[var(--ai4j-border-subtle)] px-5 py-3.5 pr-12">
          <DialogTitle className="flex items-center gap-2 text-[14.5px]">
            <Keyboard className="h-4 w-4 text-[var(--ai4j-accent)]" />
            <span>{t("shortcutsWave3.title")}</span>
          </DialogTitle>
        </div>

        <div className="ai4j-scroll-fade-y max-h-[68vh] space-y-5 overflow-y-auto px-5 py-4">
          {groups.map((group) => (
            <div key={group.title} className="space-y-2">
              <div className="text-[11.5px] font-medium text-[var(--ai4j-text-dim)]">
                {group.title}
              </div>
              <div className="divide-y divide-[var(--ai4j-border-subtle)] rounded-xl border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)]">
                {group.rows.map((row) => (
                  <div
                    key={row.label}
                    className="flex items-center justify-between gap-4 px-3.5 py-2 text-[12.5px]"
                  >
                    <span className="text-[var(--ai4j-text-secondary)]">{row.label}</span>
                    <KbdGroup keys={row.keys} />
                  </div>
                ))}
              </div>
            </div>
          ))}
        </div>

        <div className="flex items-center justify-between border-t border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-5 py-2.5 text-[11.5px] text-[var(--ai4j-text-dim)]">
          <span className="inline-flex items-center gap-1.5">
            <span>{t("shortcutsWave3.footerOpenPrefix")}</span>
            <Kbd size="xs">?</Kbd>
            <span>{t("shortcutsWave3.footerOpenSuffix")}</span>
          </span>
          <span className="inline-flex items-center gap-1.5">
            <span>{t("shortcutsWave3.footerPress")}</span>
            <Kbd size="xs">Esc</Kbd>
            <span>{t("shortcutsWave3.footerClose")}</span>
          </span>
        </div>
      </DialogContent>
    </Dialog>
  )
}

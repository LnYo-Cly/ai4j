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
  const { i18n } = useTranslation()
  const isEn = i18n.language?.startsWith("en")
  const mod = isMac ? "⌘" : "Ctrl"

  const groups: ShortcutGroup[] = [
    {
      title: isEn ? "Global Navigation & Panels" : "全局导航与面板",
      rows: [
        { label: isEn ? "Open Command Palette" : "打开全局命令面板", keys: [mod, "K"] },
        { label: isEn ? "Open Keyboard Shortcuts" : "打开快捷键速查", keys: [mod, "/"] },
        { label: isEn ? "Toggle Right Dock" : "展开 / 收起右侧 Dock", keys: [mod, "B"] },
        { label: isEn ? "New Chat" : "新建对话", keys: [mod, "Shift", "N"] },
        { label: isEn ? "Zoom In" : "放大界面缩放", keys: [mod, "+"] },
        { label: isEn ? "Zoom Out" : "缩小界面缩放", keys: [mod, "-"] },
        { label: isEn ? "Reset Zoom (100%)" : "重置界面缩放 (100%)", keys: [mod, "0"] },
      ],
    },
    {
      title: isEn ? "Chat & Composer" : "对话与编辑器",
      rows: [
        { label: isEn ? "Send Message" : "发送消息", keys: ["Enter"] },
        { label: isEn ? "New Line" : "输入框换行", keys: ["Shift", "Enter"] },
        { label: isEn ? "Quote Selection to Composer" : "引用选中内容到输入框", keys: [mod, "L"] },
        { label: isEn ? "Open Side Question" : "打开旁白提问（可带选中内容）", keys: [mod, "E"] },
        { label: isEn ? "Prompt History (first line)" : "回溯历史输入（首行）", keys: ["↑", "↓"] },
        { label: isEn ? "Slash Commands / File Mentions" : "唤起斜杠指令 / 引用文件", keys: ["/", "@"] },
        { label: isEn ? "Abort Active Generation" : "运行中中止当前生成", keys: ["Esc", "Esc"] },
        { label: isEn ? "Approval: Allow / Always / Deny" : "审批快捷键：允许 / 始终 / 拒绝", keys: ["Y", "A", "N"] },
      ],
    },
    {
      title: isEn ? "Trace Inspector" : "轨迹检查器",
      rows: [
        { label: isEn ? "Navigate Trace Steps" : "上下切换轨迹节点", keys: ["↑", "↓"] },
        { label: isEn ? "Close Dialog or Autocomplete" : "关闭弹窗或自动补全", keys: ["Esc"] },
      ],
    },
  ]

  return (
    <Dialog open={open} onOpenChange={(next) => !next && onClose()}>
      <DialogContent className="max-w-lg overflow-hidden p-0">
        <div className="flex items-center justify-between border-b border-[var(--ai4j-border-subtle)] px-5 py-3.5 pr-12">
          <DialogTitle className="flex items-center gap-2 text-[14.5px]">
            <Keyboard className="h-4 w-4 text-[var(--ai4j-accent)]" />
            <span>{isEn ? "Keyboard Shortcuts" : "快捷键速查"}</span>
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
            <span>{isEn ? "Press" : "非输入状态下按"}</span>
            <Kbd size="xs">?</Kbd>
            <span>{isEn ? "anywhere to open" : "也可随时打开"}</span>
          </span>
          <span className="inline-flex items-center gap-1.5">
            <span>{isEn ? "Press" : "按"}</span>
            <Kbd size="xs">Esc</Kbd>
            <span>{isEn ? "to close" : "关闭"}</span>
          </span>
        </div>
      </DialogContent>
    </Dialog>
  )
}

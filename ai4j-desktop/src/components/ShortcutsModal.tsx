import { Keyboard } from "lucide-react"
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
  const mod = isMac ? "⌘" : "Ctrl"

  const groups: ShortcutGroup[] = [
    {
      title: "全局导航与面板",
      rows: [
        { label: "打开全局命令面板", keys: [mod, "K"] },
        { label: "打开快捷键速查", keys: [mod, "/"] },
        { label: "展开 / 收起右侧 Dock", keys: [mod, "B"] },
        { label: "新建对话", keys: [mod, "Shift", "N"] },
        { label: "放大界面缩放", keys: [mod, "+"] },
        { label: "缩小界面缩放", keys: [mod, "-"] },
        { label: "重置界面缩放 (100%)", keys: [mod, "0"] },
      ],
    },
    {
      title: "对话与编辑器",
      rows: [
        { label: "发送消息", keys: ["Enter"] },
        { label: "输入框换行", keys: ["Shift", "Enter"] },
        { label: "引用选中内容到输入框", keys: [mod, "L"] },
        { label: "打开旁白提问（可带选中内容）", keys: [mod, "E"] },
        { label: "回溯历史输入（首行）", keys: ["↑", "↓"] },
        { label: "唤起斜杠指令 / 引用文件", keys: ["/", "@"] },
        { label: "运行中中止当前生成", keys: ["Esc", "Esc"] },
      ],
    },
    {
      title: "轨迹检查器",
      rows: [
        { label: "上下切换轨迹节点", keys: ["↑", "↓"] },
        { label: "关闭弹窗或自动补全", keys: ["Esc"] },
      ],
    },
  ]

  return (
    <Dialog open={open} onOpenChange={(next) => !next && onClose()}>
      <DialogContent className="max-w-lg overflow-hidden p-0">
        <div className="flex items-center justify-between border-b border-zinc-100 px-5 py-3.5 pr-12 dark:border-zinc-800">
          <DialogTitle className="flex items-center gap-2 text-[14.5px]">
            <Keyboard className="h-4 w-4 text-blue-500" />
            <span>快捷键速查</span>
          </DialogTitle>
        </div>

        <div className="ai4j-scroll-fade-y max-h-[68vh] space-y-5 overflow-y-auto px-5 py-4">
          {groups.map((group) => (
            <div key={group.title} className="space-y-2">
              <div className="text-[11.5px] font-medium text-zinc-400 dark:text-zinc-500">
                {group.title}
              </div>
              <div className="divide-y divide-zinc-100 rounded-xl border border-zinc-200/80 bg-[#FAFAFB] dark:divide-zinc-800/80 dark:border-zinc-800 dark:bg-[#0C0C0E]">
                {group.rows.map((row) => (
                  <div
                    key={row.label}
                    className="flex items-center justify-between gap-4 px-3.5 py-2 text-[12.5px]"
                  >
                    <span className="text-zinc-700 dark:text-zinc-300">{row.label}</span>
                    <KbdGroup keys={row.keys} />
                  </div>
                ))}
              </div>
            </div>
          ))}
        </div>

        <div className="flex items-center justify-between border-t border-zinc-100 bg-[#FAFAFB] px-5 py-2.5 text-[11.5px] text-zinc-400 dark:border-zinc-800/80 dark:bg-[#0C0C0E]">
          <span className="inline-flex items-center gap-1.5">
            <span>非输入状态下按</span>
            <Kbd size="xs">?</Kbd>
            <span>也可随时打开</span>
          </span>
          <span className="inline-flex items-center gap-1.5">
            <span>按</span>
            <Kbd size="xs">Esc</Kbd>
            <span>关闭</span>
          </span>
        </div>
      </DialogContent>
    </Dialog>
  )
}

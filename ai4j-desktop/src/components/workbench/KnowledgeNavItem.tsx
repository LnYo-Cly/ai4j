import { BookOpen } from "lucide-react"
import { useTranslation } from "react-i18next"
import { Tip } from "@/components/ui/tooltip"
import { cn } from "@/lib/utils"

export function KnowledgeNavItem({
  open,
  active,
  dirtyCount = 0,
  onSelect,
}: {
  open: boolean
  active: boolean
  dirtyCount?: number
  onSelect: () => void
}) {
  const { t } = useTranslation()
  const label = t("knowledge.navTitle")

  return (
    <Tip content={t("knowledge.navTooltip")} side="right" disabled={open}>
      <button
        type="button"
        data-testid="nav-knowledge-btn"
        onClick={onSelect}
        className={cn(
          "relative flex items-center overflow-hidden rounded-xl text-[length:var(--ai4j-font-size-body)] transition-colors active:scale-[0.98] cursor-pointer",
          open ? "h-[var(--ai4j-control-h)] w-full gap-2.5 px-2.5" : "h-9 w-9 justify-center",
          active
            ? "bg-zinc-200/80 font-medium text-zinc-900 dark:bg-zinc-800/90 dark:text-zinc-100"
            : "text-zinc-600 hover:bg-zinc-200/50 hover:text-zinc-900 dark:text-zinc-400 dark:hover:bg-zinc-800/55 dark:hover:text-zinc-100",
        )}
      >
        <BookOpen className="h-4 w-4 shrink-0 text-zinc-500 dark:text-zinc-400" />
        {open && (
          <>
            <span className="min-w-0 flex-1 truncate whitespace-nowrap text-left">{label}</span>
            {dirtyCount > 0 && (
              <span
                className="h-2 w-2 shrink-0 rounded-full"
                style={{ backgroundColor: "var(--ai4j-warning)" }}
              />
            )}
          </>
        )}
        {!open && dirtyCount > 0 && (
          <span
            className="absolute top-1.5 right-1.5 h-2 w-2 rounded-full"
            style={{ backgroundColor: "var(--ai4j-warning)" }}
          />
        )}
      </button>
    </Tip>
  )
}

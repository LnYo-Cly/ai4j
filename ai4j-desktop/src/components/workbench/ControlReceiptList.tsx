import { useTranslation } from "react-i18next"
import { Badge } from "@/components/ui/badge"
import type { CenterControlReceipt } from "@/lib/centerControlReceipts"
import { cn } from "@/lib/utils"

export interface ControlReceiptListProps {
  receipts: ReadonlyArray<CenterControlReceipt>
  compact?: boolean
  testIdPrefix?: string
  className?: string
}

const STATUS_STYLE: Record<CenterControlReceipt["status"], { cls: string; key: string; variant: "amber" | "emerald" | "rose" }> = {
  queued: { cls: "text-amber-700 dark:text-amber-300", key: "transparentHub.receipt.queued", variant: "amber" },
  applied: { cls: "text-emerald-700 dark:text-emerald-300", key: "transparentHub.receipt.applied", variant: "emerald" },
  rejected: { cls: "text-rose-700 dark:text-rose-300", key: "transparentHub.receipt.rejected", variant: "rose" },
}

export function ControlReceiptList({ receipts, compact = false, testIdPrefix = "control-receipt", className }: ControlReceiptListProps) {
  const { t } = useTranslation()
  if (!receipts.length) return null
  return (
    <div data-testid={`${testIdPrefix}-list`} className={cn("flex flex-wrap items-center gap-1.5", className)}>
      {receipts.map((receipt) => {
        const meta = STATUS_STYLE[receipt.status] ?? STATUS_STYLE.queued
        return (
          <span
            key={receipt.id}
            data-testid={`${testIdPrefix}-${receipt.id}`}
            data-status={receipt.status}
            className={cn("inline-flex max-w-full items-center gap-1 rounded-md border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-2 py-0.5 text-xs", compact && "px-1.5")}
          >
            <span className="font-medium text-[var(--ai4j-text-secondary)]">
              {t(receipt.kind === "cancel" ? "transparentHub.receipt.cancel" : "transparentHub.receipt.steer")}
            </span>
            <Badge variant={meta.variant} className={meta.cls}>{t(meta.key)}</Badge>
            {typeof receipt.step === "number" && receipt.step > 0 && (
              <span className="font-mono tabular-nums text-[var(--ai4j-text-dim)]">{t("transparentHub.receipt.step", { step: receipt.step })}</span>
            )}
            {receipt.status === "rejected" && (receipt.reason || "REJECTED") && (
              <span data-testid={`${testIdPrefix}-${receipt.id}-reason`} className="max-w-[180px] truncate text-rose-600 dark:text-rose-400" title={receipt.reason || "REJECTED"}>
                {receipt.reason || "REJECTED"}
              </span>
            )}
          </span>
        )
      })}
    </div>
  )
}

import { AlertTriangle } from "lucide-react"
import { useTranslation } from "react-i18next"
import { Button } from "@/components/ui/button"
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog"

export interface KnowledgeUnsavedConfirmDialogProps {
  open: boolean
  title?: string
  description?: string
  stayLabel?: string
  discardLabel?: string
  onStay: () => void
  onDiscard: () => void
}

export function KnowledgeUnsavedConfirmDialog({
  open,
  title,
  description,
  stayLabel,
  discardLabel,
  onStay,
  onDiscard,
}: KnowledgeUnsavedConfirmDialogProps) {
  const { t } = useTranslation()

  return (
    <Dialog open={open} onOpenChange={(next) => !next && onStay()}>
      <DialogContent className="max-w-md" data-testid="kb-unsaved-confirm-dialog">
        <DialogHeader>
          <DialogTitle className="flex items-center gap-2 text-[var(--ai4j-warning)]">
            <AlertTriangle className="h-4 w-4 shrink-0" />
            <span>{title || t("knowledge.modals.unsavedTitle")}</span>
          </DialogTitle>
          <DialogDescription>
            {description || t("knowledge.modals.unsavedDesc")}
          </DialogDescription>
        </DialogHeader>
        <DialogFooter className="mt-4">
          <Button
            variant="ghost"
            size="sm"
            data-testid="kb-unsaved-stay-btn"
            onClick={onStay}
          >
            {stayLabel || t("knowledge.modals.unsavedStay")}
          </Button>
          <Button
            variant="destructive"
            size="sm"
            data-testid="kb-unsaved-discard-btn"
            onClick={onDiscard}
          >
            {discardLabel || t("knowledge.modals.unsavedDiscard")}
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  )
}

import { Folder, Globe, Loader2 } from "lucide-react"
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
import { Input } from "@/components/ui/input"
import { cn } from "@/lib/utils"
import type { MemoryEntryType, MemoryScope } from "@/types"

const MEMORY_TYPES: MemoryEntryType[] = ["user", "feedback", "project", "reference"]

export interface MemoryEditorModalProps {
  open: boolean
  editingId?: string
  draftName: string
  draftDescription: string
  draftType: MemoryEntryType
  draftScope: MemoryScope
  draftBody: string
  saving: boolean
  onOpenChange: (open: boolean) => void
  onChangeName: (v: string) => void
  onChangeDescription: (v: string) => void
  onChangeType: (v: MemoryEntryType) => void
  onChangeScope: (v: MemoryScope) => void
  onChangeBody: (v: string) => void
  onSave: () => Promise<void>
}

export function MemoryEditorModal({
  open,
  editingId,
  draftName,
  draftDescription,
  draftType,
  draftScope,
  draftBody,
  saving,
  onOpenChange,
  onChangeName,
  onChangeDescription,
  onChangeType,
  onChangeScope,
  onChangeBody,
  onSave,
}: MemoryEditorModalProps) {
  const { t } = useTranslation()

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent className="max-w-xl">
        <DialogHeader>
          <DialogTitle>
            {editingId ? t("memory.modalEditTitle") : t("memory.modalCreateTitle")}
          </DialogTitle>
          <DialogDescription>{t("memory.modalDesc")}</DialogDescription>
        </DialogHeader>

        <div className="mt-3 space-y-3.5">
          <div className="space-y-1.5">
            <label className="text-[12px] font-medium text-[var(--ai4j-text-primary)]">
              {t("memory.fieldName")}
            </label>
            <Input
              value={draftName}
              onChange={(e) => onChangeName(e.target.value)}
              placeholder={t("memory.fieldNamePlaceholder")}
              autoFocus
            />
          </div>

          <div className="space-y-1.5">
            <label className="text-[12px] font-medium text-[var(--ai4j-text-primary)]">
              {t("memory.fieldDesc")}
            </label>
            <Input
              value={draftDescription}
              onChange={(e) => onChangeDescription(e.target.value)}
              placeholder={t("memory.fieldDescPlaceholder")}
            />
          </div>

          <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
            <div className="space-y-1.5">
              <label className="text-[12px] font-medium text-[var(--ai4j-text-primary)]">
                {t("memory.fieldType")}
              </label>
              <div className="flex flex-wrap gap-1.5">
                {MEMORY_TYPES.map((mt) => (
                  <button
                    key={mt}
                    type="button"
                    onClick={() => onChangeType(mt)}
                    className={cn(
                      "rounded-lg border px-2.5 py-1 text-[11.5px] font-medium transition-colors cursor-pointer",
                      draftType === mt
                        ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]"
                        : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] text-[var(--ai4j-text-secondary)] hover:border-[var(--ai4j-border-strong)]",
                    )}
                  >
                    {mt}
                  </button>
                ))}
              </div>
            </div>

            <div className="space-y-1.5">
              <label className="text-[12px] font-medium text-[var(--ai4j-text-primary)]">
                {t("memory.fieldScope")}
              </label>
              <div className="flex gap-1.5">
                {(["project", "global"] as const).map((sc) => (
                  <button
                    key={sc}
                    type="button"
                    disabled={Boolean(editingId)}
                    onClick={() => onChangeScope(sc)}
                    className={cn(
                      "inline-flex flex-1 items-center justify-center gap-1.5 rounded-lg border px-2.5 py-1 text-[11.5px] font-medium transition-colors cursor-pointer disabled:opacity-60",
                      draftScope === sc
                        ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-accent-soft)] text-[var(--ai4j-accent)]"
                        : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] text-[var(--ai4j-text-secondary)] hover:border-[var(--ai4j-border-strong)]",
                    )}
                  >
                    {sc === "global" ? <Globe className="h-3 w-3" /> : <Folder className="h-3 w-3" />}
                    <span>{sc === "global" ? t("memory.scopeGlobal") : t("memory.scopeProject")}</span>
                  </button>
                ))}
              </div>
            </div>
          </div>

          <div className="space-y-1.5">
            <label className="text-[12px] font-medium text-[var(--ai4j-text-primary)]">
              {t("memory.fieldBody")}
            </label>
            <textarea
              rows={7}
              value={draftBody}
              onChange={(e) => onChangeBody(e.target.value)}
              placeholder={t("memory.fieldBodyPlaceholder")}
              className="w-full resize-y rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-3 py-2 text-[13px] leading-relaxed text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] focus:border-[var(--ai4j-accent)] focus:bg-[var(--ai4j-surface-0)] focus:outline-none focus:ring-2 focus:ring-[var(--ai4j-accent-soft)]"
            />
          </div>
        </div>

        <DialogFooter>
          <Button variant="ghost" size="sm" onClick={() => onOpenChange(false)}>
            {t("common.cancel")}
          </Button>
          <Button
            variant="primary"
            size="sm"
            disabled={saving || !draftName.trim() || !draftBody.trim()}
            onClick={() => void onSave()}
          >
            {saving && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
            <span>{saving ? t("memory.saving") : t("common.save")}</span>
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  )
}

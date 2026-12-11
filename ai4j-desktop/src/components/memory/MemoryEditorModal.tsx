import { Folder, Globe } from "lucide-react"
import { useTranslation } from "react-i18next"
import { chipCls, ModalField, ModalFooterButtons } from "@/components/modals/modalFormPrimitives"
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog"
import { Input } from "@/components/ui/input"
import type { MemoryEntryType, MemoryScope } from "@/types"

const MEMORY_TYPES: MemoryEntryType[] = ["user", "feedback", "project", "reference"]

export interface MemoryEditorModalProps {
  open: boolean; editingId?: string; draftName: string; draftDescription: string
  draftType: MemoryEntryType; draftScope: MemoryScope; draftBody: string; saving: boolean
  onOpenChange: (open: boolean) => void; onChangeName: (v: string) => void; onChangeDescription: (v: string) => void
  onChangeType: (v: MemoryEntryType) => void; onChangeScope: (v: MemoryScope) => void
  onChangeBody: (v: string) => void; onSave: () => Promise<void>
}

export function MemoryEditorModal({
  open, editingId, draftName, draftDescription, draftType, draftScope, draftBody, saving,
  onOpenChange, onChangeName, onChangeDescription, onChangeType, onChangeScope, onChangeBody, onSave,
}: MemoryEditorModalProps) {
  const { t } = useTranslation()
  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent className="max-w-xl">
        <DialogHeader>
          <DialogTitle>{t(editingId ? "memory.modalEditTitle" : "memory.modalCreateTitle")}</DialogTitle>
          <DialogDescription>{t("memory.modalDesc")}</DialogDescription>
        </DialogHeader>
        <div className="mt-3 space-y-3.5">
          <ModalField label={t("memory.fieldName")}>
            <Input value={draftName} onChange={(e) => onChangeName(e.target.value)} placeholder={t("memory.fieldNamePlaceholder")} autoFocus />
          </ModalField>
          <ModalField label={t("memory.fieldDesc")}>
            <Input value={draftDescription} onChange={(e) => onChangeDescription(e.target.value)} placeholder={t("memory.fieldDescPlaceholder")} />
          </ModalField>
          <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
            <ModalField label={t("memory.fieldType")}>
              <div className="flex flex-wrap gap-1.5">
                {MEMORY_TYPES.map((mt) => <button key={mt} type="button" onClick={() => onChangeType(mt)} className={chipCls(draftType === mt)}>{mt}</button>)}
              </div>
            </ModalField>
            <ModalField label={t("memory.fieldScope")}>
              <div className="flex gap-1.5">
                {(["project", "global"] as const).map((sc) => (
                  <button key={sc} type="button" disabled={Boolean(editingId)} onClick={() => onChangeScope(sc)} className={chipCls(draftScope === sc, "inline-flex flex-1 items-center justify-center gap-1.5 disabled:opacity-60")}>
                    {sc === "global" ? <Globe className="h-3 w-3" /> : <Folder className="h-3 w-3" />}
                    <span>{t(sc === "global" ? "memory.scopeGlobal" : "memory.scopeProject")}</span>
                  </button>
                ))}
              </div>
            </ModalField>
          </div>
          <ModalField label={t("memory.fieldBody")}>
            <textarea rows={7} value={draftBody} onChange={(e) => onChangeBody(e.target.value)} placeholder={t("memory.fieldBodyPlaceholder")}
              className="w-full resize-y rounded-lg border border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-1)] px-3 py-2 text-[14px] leading-relaxed text-[var(--ai4j-text-primary)] placeholder:text-[var(--ai4j-text-dim)] focus:border-[var(--ai4j-accent)] focus:bg-[var(--ai4j-surface-0)] focus:outline-none focus:ring-2 focus:ring-[var(--ai4j-accent-soft)]" />
          </ModalField>
        </div>
        <DialogFooter>
          <ModalFooterButtons cancelLabel={t("common.cancel")} submitLabel={t(saving ? "memory.saving" : "common.save")} onCancel={() => onOpenChange(false)} onSubmit={() => void onSave()} submitDisabled={saving || !draftName.trim() || !draftBody.trim()} submitting={saving} />
        </DialogFooter>
      </DialogContent>
    </Dialog>
  )
}

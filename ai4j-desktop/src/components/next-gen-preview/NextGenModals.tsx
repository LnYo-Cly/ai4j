import { useState } from "react"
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
import { SelectMenu } from "@/components/ui/select-menu"
import type {
  PreviewEvidenceArtifact,
  PreviewProjectRecord,
} from "@/types/nextGenPreview"

export function CreateGroupModal({
  open,
  projects,
  onClose,
  onCreate,
}: {
  open: boolean
  projects: PreviewProjectRecord[]
  onClose: () => void
  onCreate: (payload: { name: string; projectId: string }) => void
}) {
  const { t } = useTranslation()
  const [name, setName] = useState("")
  const [projectId, setProjectId] = useState(projects[0]?.id ?? "")

  return (
    <Dialog open={open} onOpenChange={(next) => !next && onClose()}>
      <DialogContent>
        <DialogHeader>
          <DialogTitle>{t("nextGenPreview.modals.createGroupTitle")}</DialogTitle>
          <DialogDescription>{t("nextGenPreview.modals.createGroupDesc")}</DialogDescription>
        </DialogHeader>
        <div className="mt-4 space-y-3">
          <div>
            <label className="mb-1 block text-[11.5px] text-[var(--ai4j-text-muted)]">
              {t("nextGenPreview.modals.groupNameLabel")}
            </label>
            <Input
              value={name}
              onChange={(e) => setName(e.target.value)}
              placeholder="例如：支付结算联调群"
            />
          </div>
          <div>
            <label className="mb-1 block text-[11.5px] text-[var(--ai4j-text-muted)]">
              {t("nextGenPreview.modals.groupProjectLabel")}
            </label>
            <SelectMenu
              value={projectId || projects[0]?.id || ""}
              onValueChange={setProjectId}
              options={projects.map((p) => ({ value: p.id, label: p.name }))}
            />
          </div>
        </div>
        <DialogFooter>
          <Button variant="ghost" size="sm" onClick={onClose}>
            {t("nextGenPreview.modals.cancel")}
          </Button>
          <Button
            size="sm"
            disabled={!name.trim()}
            onClick={() => {
              onCreate({ name: name.trim(), projectId: projectId || projects[0]?.id || "" })
              setName("")
              onClose()
            }}
          >
            {t("nextGenPreview.modals.create")}
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  )
}

export function CreateTaskModal({
  open,
  onClose,
  onCreate,
}: {
  open: boolean
  onClose: () => void
  onCreate: (payload: { title: string; contractSummary: string }) => void
}) {
  const { t } = useTranslation()
  const [title, setTitle] = useState("")
  const [contractSummary, setContractSummary] = useState("")

  return (
    <Dialog open={open} onOpenChange={(next) => !next && onClose()}>
      <DialogContent>
        <DialogHeader>
          <DialogTitle>{t("nextGenPreview.modals.createTaskTitle")}</DialogTitle>
          <DialogDescription>{t("nextGenPreview.modals.createTaskDesc")}</DialogDescription>
        </DialogHeader>
        <div className="mt-4 space-y-3">
          <div>
            <label className="mb-1 block text-[11.5px] text-[var(--ai4j-text-muted)]">
              {t("nextGenPreview.modals.taskTitleLabel")}
            </label>
            <Input
              value={title}
              onChange={(e) => setTitle(e.target.value)}
              placeholder="例如：补齐并发退款幂等回归验证"
            />
          </div>
          <div>
            <label className="mb-1 block text-[11.5px] text-[var(--ai4j-text-muted)]">
              {t("nextGenPreview.modals.taskContractLabel")}
            </label>
            <Input
              value={contractSummary}
              onChange={(e) => setContractSummary(e.target.value)}
              placeholder="验收标准：单测通过 + da 报告全绿"
            />
          </div>
        </div>
        <DialogFooter>
          <Button variant="ghost" size="sm" onClick={onClose}>
            {t("nextGenPreview.modals.cancel")}
          </Button>
          <Button
            size="sm"
            disabled={!title.trim()}
            onClick={() => {
              onCreate({
                title: title.trim(),
                contractSummary: contractSummary.trim() || title.trim(),
              })
              setTitle("")
              setContractSummary("")
              onClose()
            }}
          >
            {t("nextGenPreview.modals.create")}
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  )
}

export function EvidenceFullscreenModal({
  artifact,
  onClose,
}: {
  artifact: PreviewEvidenceArtifact | null
  onClose: () => void
}) {
  return (
    <Dialog open={Boolean(artifact)} onOpenChange={(open) => !open && onClose()}>
      <DialogContent className="flex h-[84vh] max-w-5xl flex-col p-4">
        <DialogHeader>
          <DialogTitle>{artifact?.title}</DialogTitle>
          <DialogDescription>{artifact?.statsSummary}</DialogDescription>
        </DialogHeader>
        {artifact?.htmlContent && (
          <iframe
            title={artifact.title}
            sandbox="allow-same-origin"
            srcDoc={artifact.htmlContent}
            className="mt-3 min-h-0 w-full flex-1 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-0)]"
          />
        )}
      </DialogContent>
    </Dialog>
  )
}

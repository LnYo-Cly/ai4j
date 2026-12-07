import { useEffect, useState } from "react"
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
import { SegmentedControl } from "@/components/ui/segmented-control"
import { SelectMenu } from "@/components/ui/select-menu"
import { Switch } from "@/components/ui/switch"
import type {
  PreviewEvidenceArtifact,
  PreviewProjectRecord,
  ProjectSyncBinding,
} from "@/types/nextGenPreview"

export function ProjectSyncSettingsModal({
  project,
  onClose,
  onSave,
}: {
  project: PreviewProjectRecord | null
  onClose: () => void
  onSave: (projectId: string, nextSync: ProjectSyncBinding) => void
}) {
  const { t } = useTranslation()
  const [mode, setMode] = useState<ProjectSyncBinding["mode"]>("local_only")
  const [hubUrl, setHubUrl] = useState("")
  const [projectKey, setProjectKey] = useState("")
  const [governanceMode, setGovernanceMode] =
    useState<ProjectSyncBinding["governanceMode"]>("strict_ha")
  const [isolatePersonalMemory, setIsolatePersonalMemory] = useState(true)

  useEffect(() => {
    if (!project) return
    setMode(project.sync.mode)
    setHubUrl(project.sync.hubUrl || "https://hub.company.internal")
    setProjectKey(project.sync.projectKey || project.name)
    setGovernanceMode(project.sync.governanceMode)
    setIsolatePersonalMemory(project.sync.isolatePersonalMemory)
  }, [project])

  return (
    <Dialog open={Boolean(project)} onOpenChange={(open) => !open && onClose()}>
      <DialogContent data-testid="nextgen-project-sync-modal">
        <DialogHeader>
          <DialogTitle>
            {t("nextGenPreview.modals.projectSyncTitle")} · {project?.name}
          </DialogTitle>
          <DialogDescription>{t("nextGenPreview.modals.projectSyncDesc")}</DialogDescription>
        </DialogHeader>

        <div className="mt-4 space-y-4 text-[12.5px]">
          <SegmentedControl<ProjectSyncBinding["mode"]>
            size="sm"
            value={mode}
            onValueChange={setMode}
            options={[
              { value: "local_only", label: t("nextGenPreview.modals.syncModeLocal") },
              { value: "company_hub", label: t("nextGenPreview.modals.syncModeHub") },
            ]}
          />

          {mode === "company_hub" && (
            <div className="space-y-3 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3">
              <div>
                <label className="mb-1 block text-[11.5px] font-medium text-[var(--ai4j-text-muted)]">
                  {t("nextGenPreview.modals.hubUrlLabel")}
                </label>
                <Input
                  value={hubUrl}
                  onChange={(e) => setHubUrl(e.target.value)}
                  placeholder="https://hub.company.internal"
                />
              </div>
              <div>
                <label className="mb-1 block text-[11.5px] font-medium text-[var(--ai4j-text-muted)]">
                  {t("nextGenPreview.modals.projectKeyLabel")}
                </label>
                <Input
                  value={projectKey}
                  onChange={(e) => setProjectKey(e.target.value)}
                  placeholder={project?.name}
                />
              </div>
            </div>
          )}

          <div className="flex items-center justify-between gap-3">
            <span className="font-medium text-[var(--ai4j-text-primary)]">
              {t("nextGenPreview.modals.governanceLabel")}
            </span>
            <SegmentedControl<ProjectSyncBinding["governanceMode"]>
              size="sm"
              value={governanceMode}
              onValueChange={setGovernanceMode}
              options={[
                { value: "lightweight", label: t("nextGenPreview.modals.govLight") },
                { value: "strict_ha", label: t("nextGenPreview.modals.govStrict") },
              ]}
            />
          </div>

          <div className="flex items-center justify-between gap-3 rounded-xl border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3">
            <div>
              <div className="font-medium text-[var(--ai4j-text-primary)]">
                {t("nextGenPreview.modals.memoryIsolationLabel")}
              </div>
              <div className="mt-0.5 text-[11.5px] text-[var(--ai4j-text-muted)]">
                {t("nextGenPreview.modals.memoryIsolationDesc")}
              </div>
            </div>
            <Switch
              checked={isolatePersonalMemory}
              onCheckedChange={setIsolatePersonalMemory}
            />
          </div>
        </div>

        <DialogFooter>
          <Button variant="ghost" size="sm" onClick={onClose}>
            {t("nextGenPreview.modals.cancel")}
          </Button>
          <Button
            size="sm"
            onClick={() => {
              if (!project) return
              onSave(project.id, {
                mode,
                hubUrl: mode === "company_hub" ? hubUrl.trim() : "",
                hubLabel: mode === "company_hub" ? hubUrl.trim() || "公司中心" : "仅本地台账",
                projectKey: projectKey.trim() || project.name,
                governanceMode,
                isolatePersonalMemory,
                health: "online",
              })
              onClose()
            }}
          >
            {t("nextGenPreview.modals.save")}
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  )
}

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

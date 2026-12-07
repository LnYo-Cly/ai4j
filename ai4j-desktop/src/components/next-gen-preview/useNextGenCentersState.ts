import { useCallback, useState } from "react"
import { useTranslation } from "react-i18next"
import type { CenterProfile } from "@/api/centerTypes"
import type { HarnessSubViewContext } from "@/components/control-plane/harnessShared"
import {
  type ProjectLedgerBinding,
  loadProjectLedgerBindings,
  loadRemoteCenters,
  removeRemoteCenter,
  resolveProjectLedgerMode,
  saveProjectLedgerBindings,
  saveRemoteCenters,
  upsertRemoteCenter,
} from "@/lib/nextGenCenterStore"
import type { HarnessOverview } from "@/types"
import type {
  PreviewProjectRecord,
  ProjectLedgerMode,
  ProjectSyncBinding,
} from "@/types/nextGenPreview"

interface UseNextGenCentersStateInput {
  harnessCtx: HarnessSubViewContext | null
  harnessOverview: HarnessOverview | null
  onRefreshHarness?: () => Promise<void> | void
  onSyncOverride: (projectId: string, sync: ProjectSyncBinding) => void
  onOpenBindModal: (projectId: string) => void
  onToast: (message: string) => void
}

export function useNextGenCentersState(input: UseNextGenCentersStateInput) {
  const { t } = useTranslation()
  const [remoteCenters, setRemoteCenters] = useState<CenterProfile[]>(() => loadRemoteCenters())
  const [projectBindings, setProjectBindings] = useState<Record<string, ProjectLedgerBinding>>(
    () => loadProjectLedgerBindings(),
  )
  const [addCenterOpen, setAddCenterOpen] = useState(false)
  const [addCenterInitialUrl, setAddCenterInitialUrl] = useState("")
  const [resumeBindProjectId, setResumeBindProjectId] = useState<string | null>(null)

  const openAddCenterWizard = useCallback((opts?: { initialUrl?: string; resumeProjectId?: string | null }) => {
    setAddCenterInitialUrl(opts?.initialUrl ?? "")
    setResumeBindProjectId(opts?.resumeProjectId ?? null)
    setAddCenterOpen(true)
  }, [])

  const closeAddCenterWizard = useCallback(() => {
    setAddCenterOpen(false)
    setResumeBindProjectId(null)
  }, [])

  const handleCenterConnected = useCallback(
    (profile: CenterProfile) => {
      setRemoteCenters((prev) => {
        const next = upsertRemoteCenter(prev, profile)
        saveRemoteCenters(next)
        return next
      })
      if (resumeBindProjectId) {
        const targetId = resumeBindProjectId
        setResumeBindProjectId(null)
        input.onOpenBindModal(targetId)
      }
    },
    [input, resumeBindProjectId],
  )

  const handleRemoveRemoteCenter = useCallback(
    (centerId: string) => {
      setRemoteCenters((prev) => {
        const next = removeRemoteCenter(prev, centerId)
        saveRemoteCenters(next)
        return next
      })
      setProjectBindings((prev) => {
        let changed = false
        const next: Record<string, ProjectLedgerBinding> = {}
        for (const [pid, b] of Object.entries(prev)) {
          if (b.mode === "remote" && b.centerId === centerId) {
            next[pid] = { mode: "local", centerId: null, projectKey: b.projectKey }
            changed = true
          } else {
            next[pid] = b
          }
        }
        if (changed) saveProjectLedgerBindings(next)
        return changed ? next : prev
      })
      input.onToast(t("nextGenPreview.centers.removedToast"))
    },
    [input, t],
  )

  const getProjectLedgerMode = useCallback(
    (project: PreviewProjectRecord | null | undefined): ProjectLedgerMode =>
      resolveProjectLedgerMode(
        project,
        project ? projectBindings[project.id] : null,
        input.harnessOverview,
      ),
    [projectBindings, input.harnessOverview],
  )

  const getProjectBoundCenter = useCallback(
    (project: PreviewProjectRecord | null | undefined): CenterProfile | null => {
      if (!project) return null
      const binding = projectBindings[project.id]
      if (!binding || binding.mode !== "remote" || !binding.centerId) return null
      return remoteCenters.find((c) => c.id === binding.centerId) ?? null
    },
    [projectBindings, remoteCenters],
  )

  const handleSaveProjectBinding = useCallback(
    (project: PreviewProjectRecord, binding: ProjectLedgerBinding) => {
      setProjectBindings((prev) => {
        const next = { ...prev, [project.id]: binding }
        saveProjectLedgerBindings(next)
        return next
      })
      const center =
        binding.mode === "remote" && binding.centerId
          ? remoteCenters.find((c) => c.id === binding.centerId) ?? null
          : null
      input.onSyncOverride(project.id, {
        ...project.sync,
        mode: binding.mode === "remote" ? "company_hub" : "local_only",
        ledgerMode: binding.mode,
        boundCenterId: center?.id ?? null,
        hubUrl: center?.baseUrl ?? "",
        hubLabel:
          binding.mode === "none"
            ? t("nextGenPreview.centers.sourceNoneTitle")
            : center?.name ?? t("nextGenPreview.centers.sourceLocalTitle"),
        projectKey: binding.projectKey || project.name,
        health: "online",
      })
      input.onToast(t("nextGenPreview.centers.boundSavedToast", { name: project.name }))
    },
    [input, remoteCenters, t],
  )

  const handleEnableLocalLedger = useCallback(
    (project: PreviewProjectRecord) => {
      setProjectBindings((prev) => {
        const next: Record<string, ProjectLedgerBinding> = {
          ...prev,
          [project.id]: { mode: "local", centerId: null, projectKey: project.name },
        }
        saveProjectLedgerBindings(next)
        return next
      })
      input.onSyncOverride(project.id, {
        ...project.sync,
        mode: "local_only",
        ledgerMode: "local",
        boundCenterId: null,
        hubUrl: "",
        hubLabel: t("nextGenPreview.centers.sourceLocalTitle"),
        health: "online",
      })
      if (project.live && input.harnessCtx?.client) {
        const client = input.harnessCtx.client as { setMode?: (mode: string) => Promise<unknown> }
        if (typeof client.setMode === "function") {
          void client
            .setMode("harness")
            .then(() => input.onRefreshHarness?.())
            .catch(() => {})
        }
      }
      input.onToast(t("nextGenPreview.optIn.enabledLocalToast", { name: project.name }))
    },
    [input, t],
  )

  const handleConnectRemoteFromOptIn = useCallback(
    (projectId: string) => {
      if (remoteCenters.length === 0) {
        openAddCenterWizard({ resumeProjectId: projectId })
      } else {
        input.onOpenBindModal(projectId)
      }
    },
    [input, openAddCenterWizard, remoteCenters.length],
  )

  return {
    remoteCenters,
    projectBindings,
    addCenterOpen,
    addCenterInitialUrl,
    openAddCenterWizard,
    closeAddCenterWizard,
    handleCenterConnected,
    handleRemoveRemoteCenter,
    getProjectLedgerMode,
    getProjectBoundCenter,
    handleSaveProjectBinding,
    handleEnableLocalLedger,
    handleConnectRemoteFromOptIn,
  }
}

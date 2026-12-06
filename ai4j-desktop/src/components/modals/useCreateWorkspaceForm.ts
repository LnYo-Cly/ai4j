import { useCallback, useEffect, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import {
  formatWorkspaceBytes,
  type CloudProvider,
  type QueuedUploadFile,
} from "@/components/modals/WorkspaceCloudUploadForm"
import { canUseNativeFolderPicker, pickNativeFolder } from "@/lib/nativeDialog"
import {
  addAdditionalFolder,
  promoteFolderToPrimary,
  removeAdditionalFolder,
  removePrimaryFolder,
  toggleAdditionalFolderWritable,
} from "@/lib/workspaceFolders"
import type {
  FsBrowseResult,
  SessionSnapshot,
  SshPresetsResult,
  SshTestResult,
  WorkspaceCreateResponse,
  WorkspaceFolderItem,
} from "@/types"

export type PrimaryMode = "project" | "ssh"
export type ProjectSource = "local" | "github" | "cloud" | "upload"

function fileToBase64(file: File, errorMsg: string): Promise<string> {
  return new Promise((resolve, reject) => {
    const reader = new FileReader()
    reader.onload = () => {
      const str = typeof reader.result === "string" ? reader.result : ""
      const idx = str.indexOf(",")
      resolve(idx >= 0 ? str.slice(idx + 1) : str)
    }
    reader.onerror = () => reject(new Error(errorMsg))
    reader.readAsDataURL(file)
  })
}

export interface UseCreateWorkspaceFormParams {
  open: boolean
  client: DesktopDaemonClient
  currentWorkspace?: string
  onClose: () => void
  onCreated: (createdPath: string, allWorkspaces: SessionSnapshot[]) => void
}

export function useCreateWorkspaceForm({
  open,
  client,
  currentWorkspace,
  onClose,
  onCreated,
}: UseCreateWorkspaceFormParams) {
  const { t } = useTranslation()
  const [primaryMode, setPrimaryMode] = useState<PrimaryMode>("project")
  const [projectSource, setProjectSource] = useState<ProjectSource>("local")
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)

  const nativeFolderPickerAvailable = canUseNativeFolderPicker({
    isLocalTarget: client.getTarget().isLocal,
  })
  const [useManualBrowser, setUseManualBrowser] = useState(false)
  const [pickingNative, setPickingNative] = useState(false)
  const [browseData, setBrowseData] = useState<FsBrowseResult | null>(null)
  const [browseLoading, setBrowseLoading] = useState(false)
  const [pathInput, setPathInput] = useState("")
  const [additionalFolders, setAdditionalFolders] = useState<WorkspaceFolderItem[]>([])
  const [localDisplayName, setLocalDisplayName] = useState("")
  const [showNewFolder, setShowNewFolder] = useState(false)
  const [newFolderName, setNewFolderName] = useState("")

  // Git state
  const [repoUrl, setRepoUrl] = useState("")
  const [gitBranch, setGitBranch] = useState("")
  const [gitName, setGitName] = useState("")
  const [gitShallow, setGitShallow] = useState(true)
  const [gitToken, setGitToken] = useState("")
  const [showGitAdvanced, setShowGitAdvanced] = useState(false)

  // Cloud state
  const [cloudProvider, setCloudProvider] = useState<CloudProvider>("gdrive")
  const [cloudUrl, setCloudUrl] = useState("")
  const [cloudName, setCloudName] = useState("")

  // Upload state
  const [uploadName, setUploadName] = useState("")
  const [uploadExtractZip, setUploadExtractZip] = useState(true)
  const [uploadFiles, setUploadFiles] = useState<QueuedUploadFile[]>([])

  // SSH state
  const [sshPresets, setSshPresets] = useState<SshPresetsResult | null>(null)
  const [sshName, setSshName] = useState("")
  const [sshHost, setSshHost] = useState("")
  const [sshPort, setSshPort] = useState("22")
  const [sshUser, setSshUser] = useState("")
  const [sshRemotePath, setSshRemotePath] = useState("~/")
  const [sshAuthType, setSshAuthType] = useState<"key" | "password" | "agent">("key")
  const [sshIdentityFile, setSshIdentityFile] = useState("")
  const [sshPassword, setSshPassword] = useState("")
  const [sshShowPassword, setSshShowPassword] = useState(false)
  const [sshSavePassword, setSshSavePassword] = useState(true)
  const [sshTesting, setSshTesting] = useState(false)
  const [sshTestResult, setSshTestResult] = useState<SshTestResult | null>(null)

  const loadDirectory = useCallback(
    async (targetPath?: string) => {
      setBrowseLoading(true)
      setError(null)
      try {
        const res = await client.browseDirectory(targetPath)
        setBrowseData(res)
        setPathInput(res.currentPath)
      } catch (e) {
        setError(e instanceof Error ? e.message : t("createWorkspace.errors.loadDirFailed"))
      } finally {
        setBrowseLoading(false)
      }
    },
    [client, t],
  )

  useEffect(() => {
    if (!open) return
    setError(null)
    setSshTestResult(null)
    setLocalDisplayName("")
    setAdditionalFolders([])
    setShowNewFolder(false)
    setNewFolderName("")
    setUseManualBrowser(false)
    setPickingNative(false)
    if (nativeFolderPickerAvailable) {
      setPathInput("")
    } else {
      void loadDirectory()
    }
    void client
      .getSshPresets()
      .then((res) => {
        setSshPresets(res)
        if (res.identityFiles.length > 0 && !sshIdentityFile) {
          setSshIdentityFile(res.identityFiles[0])
        }
      })
      .catch(() => {})
  }, [open, client, loadDirectory, nativeFolderPickerAvailable])

  useEffect(() => {
    if (!open) return
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape" && !busy && !pickingNative) onClose()
    }
    window.addEventListener("keydown", onKey)
    return () => window.removeEventListener("keydown", onKey)
  }, [open, busy, pickingNative, onClose])

  const finishCreation = (res: WorkspaceCreateResponse, fallbackPath?: string) => {
    const targetPath = res.workspace?.path || fallbackPath || ""
    onCreated(targetPath, res.workspaces ?? [])
    onClose()
  }

  const handlePickNativeFolder = useCallback(async () => {
    if (pickingNative || busy) return
    setPickingNative(true)
    setError(null)
    try {
      const picked = await pickNativeFolder({
        defaultPath: pathInput.trim() || currentWorkspace,
        title: t("createWorkspace.local.pickDialogTitle"),
      })
      if (picked) {
        setPathInput(picked)
        if (useManualBrowser) void loadDirectory(picked)
      }
    } catch (e) {
      setError(e instanceof Error ? e.message : t("createWorkspace.errors.openPickerFailed"))
    } finally {
      setPickingNative(false)
    }
  }, [busy, currentWorkspace, loadDirectory, pathInput, pickingNative, t, useManualBrowser])

  const handlePickNativeAddFolder = useCallback(async () => {
    if (pickingNative || busy) return
    setPickingNative(true)
    setError(null)
    try {
      const picked = await pickNativeFolder({
        defaultPath: pathInput.trim() || currentWorkspace,
        title: t("createWorkspace.local.addFolderDialogTitle"),
      })
      if (picked) {
        const primary = pathInput.trim() || browseData?.currentPath || ""
        if (!primary) setPathInput(picked)
        else setAdditionalFolders((prev) => addAdditionalFolder(primary, prev, picked, false))
      }
    } catch (e) {
      setError(e instanceof Error ? e.message : t("createWorkspace.errors.openPickerFailed"))
    } finally {
      setPickingNative(false)
    }
  }, [browseData?.currentPath, busy, currentWorkspace, pathInput, pickingNative, t])

  const handleToggleManualBrowser = useCallback(
    (nextManual: boolean) => {
      setUseManualBrowser(nextManual)
      setError(null)
      if (nextManual) void loadDirectory(pathInput.trim() || undefined)
    },
    [loadDirectory, pathInput],
  )

  const handleAddManualFolderPath = (raw: string) => {
    const primary = pathInput.trim() || browseData?.currentPath || ""
    if (!primary) setPathInput(raw)
    else setAdditionalFolders((prev) => addAdditionalFolder(primary, prev, raw, false))
  }

  const handleRemovePrimaryFolder = () => {
    const next = removePrimaryFolder(pathInput.trim() || browseData?.currentPath || "", additionalFolders)
    if (next) {
      setPathInput(next.primaryPath)
      setAdditionalFolders(next.additionalFolders)
    }
  }

  const handleRemoveAdditionalFolder = (p: string) =>
    setAdditionalFolders((prev) => removeAdditionalFolder(prev, p))

  const handleToggleAdditionalWritable = (p: string) =>
    setAdditionalFolders((prev) => toggleAdditionalFolderWritable(prev, p))

  const handlePromotePrimaryFolder = (p: string) => {
    const next = promoteFolderToPrimary(pathInput.trim() || browseData?.currentPath || "", additionalFolders, p)
    setPathInput(next.primaryPath)
    setAdditionalFolders(next.additionalFolders)
  }

  const handleCreateLocalFolder = async () => {
    const parent = browseData?.currentPath
    if (!parent || !newFolderName.trim()) return
    setError(null)
    try {
      const created = await client.createDirectory(parent, newFolderName.trim())
      setNewFolderName("")
      setShowNewFolder(false)
      await loadDirectory(created.path)
    } catch (e) {
      setError(e instanceof Error ? e.message : t("createWorkspace.errors.createFolderFailed"))
    }
  }

  const handleSubmitLocal = async () => {
    const fallbackBrowsePath = !nativeFolderPickerAvailable || useManualBrowser ? browseData?.currentPath || "" : ""
    const target = pathInput.trim() || fallbackBrowsePath
    if (!target) {
      setError(t("createWorkspace.errors.localPathRequired"))
      return
    }
    setBusy(true)
    setError(null)
    try {
      const res = await client.addWorkspace(target, localDisplayName.trim() || undefined, additionalFolders)
      finishCreation(res, target)
    } catch (e) {
      setError(e instanceof Error ? e.message : t("createWorkspace.errors.addLocalFailed"))
    } finally {
      setBusy(false)
    }
  }

  const handleSubmitGit = async () => {
    if (!repoUrl.trim()) {
      setError(t("createWorkspace.errors.gitUrlRequired"))
      return
    }
    setBusy(true)
    setError(null)
    try {
      const res = await client.cloneWorkspace({
        repoUrl: repoUrl.trim(),
        branch: gitBranch.trim() || undefined,
        name: gitName.trim() || undefined,
        shallow: gitShallow,
        token: gitToken.trim() || undefined,
      })
      finishCreation(res)
    } catch (e) {
      setError(e instanceof Error ? e.message : t("createWorkspace.errors.cloneFailed"))
    } finally {
      setBusy(false)
    }
  }

  const handleSubmitCloud = async () => {
    if (!cloudUrl.trim()) {
      setError(t("createWorkspace.errors.cloudUrlRequired"))
      return
    }
    setBusy(true)
    setError(null)
    try {
      const res = await client.importCloudWorkspace({
        provider: cloudProvider,
        url: cloudUrl.trim(),
        name: cloudName.trim() || undefined,
      })
      finishCreation(res)
    } catch (e) {
      setError(e instanceof Error ? e.message : t("createWorkspace.errors.importCloudFailed"))
    } finally {
      setBusy(false)
    }
  }

  const queueIncomingFiles = (fileList: FileList | null) => {
    if (!fileList || fileList.length === 0) return
    const next: QueuedUploadFile[] = []
    for (let i = 0; i < fileList.length; i++) {
      const f = fileList.item(i)
      if (!f) continue
      const withRel = f as File & { webkitRelativePath?: string }
      const rel = withRel.webkitRelativePath?.trim() ? withRel.webkitRelativePath : f.name
      next.push({ relativePath: rel, size: f.size, file: f })
    }
    setUploadFiles((prev) => {
      const merged = [...prev]
      for (const item of next) {
        if (!merged.some((m) => m.relativePath === item.relativePath)) merged.push(item)
      }
      return merged
    })
    if (!uploadName && next.length > 0) {
      const first = next[0].relativePath
      const inferred = first.includes("/")
        ? first.split("/")[0]
        : first.replace(/\.zip$/i, "").replace(/\.[^.]+$/, "")
      if (inferred) setUploadName(inferred)
    }
  }

  const handleSubmitUpload = async () => {
    if (uploadFiles.length === 0) {
      setError(t("createWorkspace.errors.uploadFilesRequired"))
      return
    }
    const totalBytes = uploadFiles.reduce((acc, f) => acc + f.size, 0)
    if (totalBytes > 24 * 1024 * 1024) {
      setError(t("createWorkspace.upload.sizeLimitError", { size: formatWorkspaceBytes(totalBytes) }))
      return
    }
    setBusy(true)
    setError(null)
    try {
      const encoded = await Promise.all(
        uploadFiles.map(async (item) => ({
          relativePath: item.relativePath,
          base64: await fileToBase64(
            item.file,
            t("createWorkspace.upload.readError", { name: item.file.name }),
          ),
        })),
      )
      const res = await client.uploadWorkspace({
        name: uploadName.trim() || undefined,
        extractZip: uploadExtractZip,
        files: encoded,
      })
      finishCreation(res)
    } catch (e) {
      setError(e instanceof Error ? e.message : t("createWorkspace.errors.uploadFailed"))
    } finally {
      setBusy(false)
    }
  }

  const validateSshInputs = (): boolean => {
    if (!sshHost.trim() || !sshUser.trim()) {
      setError(t("createWorkspace.errors.sshHostUserRequired"))
      return false
    }
    if (sshAuthType === "password" && !sshPassword) {
      setError(t("createWorkspace.errors.sshPasswordRequired"))
      return false
    }
    return true
  }

  const handleTestSsh = async () => {
    if (!validateSshInputs()) return
    setSshTesting(true)
    setError(null)
    setSshTestResult(null)
    try {
      const res = await client.testSshConnection({
        host: sshHost.trim(),
        port: Number(sshPort) || 22,
        username: sshUser.trim(),
        remotePath: sshRemotePath.trim() || "~",
        authType: sshAuthType,
        identityFile: sshAuthType === "key" ? sshIdentityFile.trim() || undefined : undefined,
        password: sshAuthType === "password" ? sshPassword : undefined,
      })
      setSshTestResult(res)
    } catch (e) {
      setError(e instanceof Error ? e.message : t("createWorkspace.errors.sshTestFailed"))
    } finally {
      setSshTesting(false)
    }
  }

  const handleSubmitSsh = async () => {
    if (!validateSshInputs()) return
    setBusy(true)
    setError(null)
    try {
      const res = await client.createSshWorkspace({
        name: sshName.trim() || undefined,
        host: sshHost.trim(),
        port: Number(sshPort) || 22,
        username: sshUser.trim(),
        remotePath: sshRemotePath.trim() || "~",
        authType: sshAuthType,
        identityFile: sshAuthType === "key" ? sshIdentityFile.trim() || undefined : undefined,
        password: sshAuthType === "password" ? sshPassword : undefined,
        savePassword: sshAuthType === "password" ? sshSavePassword : undefined,
      })
      finishCreation(res)
    } catch (e) {
      setError(e instanceof Error ? e.message : t("createWorkspace.errors.sshCreateFailed"))
    } finally {
      setBusy(false)
    }
  }

  const handlePrimarySubmit = () => {
    if (primaryMode === "ssh") {
      void handleSubmitSsh()
      return
    }
    if (projectSource === "local") void handleSubmitLocal()
    else if (projectSource === "github") void handleSubmitGit()
    else if (projectSource === "cloud") void handleSubmitCloud()
    else void handleSubmitUpload()
  }

  const selectPresetHost = (h: {
    alias: string
    host: string
    port?: number
    username?: string
    identityFile?: string
  }) => {
    setSshName(h.alias)
    setSshHost(h.host)
    setSshPort(String(h.port || 22))
    if (h.username) setSshUser(h.username)
    if (h.identityFile) setSshIdentityFile(h.identityFile)
    setSshTestResult(null)
  }

  return {
    primaryMode,
    setPrimaryMode,
    projectSource,
    setProjectSource,
    busy,
    error,
    setError,
    nativeFolderPickerAvailable,
    useManualBrowser,
    pickingNative,
    browseData,
    browseLoading,
    pathInput,
    setPathInput,
    additionalFolders,
    localDisplayName,
    setLocalDisplayName,
    showNewFolder,
    setShowNewFolder,
    newFolderName,
    setNewFolderName,
    repoUrl,
    setRepoUrl,
    gitBranch,
    setGitBranch,
    gitName,
    setGitName,
    gitShallow,
    setGitShallow,
    gitToken,
    setGitToken,
    showGitAdvanced,
    setShowGitAdvanced,
    cloudProvider,
    setCloudProvider,
    cloudUrl,
    setCloudUrl,
    cloudName,
    setCloudName,
    uploadName,
    setUploadName,
    uploadExtractZip,
    setUploadExtractZip,
    uploadFiles,
    setUploadFiles,
    sshPresets,
    sshName,
    setSshName,
    sshHost,
    setSshHost,
    sshPort,
    setSshPort,
    sshUser,
    setSshUser,
    sshRemotePath,
    setSshRemotePath,
    sshAuthType,
    setSshAuthType,
    sshIdentityFile,
    setSshIdentityFile,
    sshPassword,
    setSshPassword,
    sshShowPassword,
    setSshShowPassword,
    sshSavePassword,
    setSshSavePassword,
    sshTesting,
    sshTestResult,
    loadDirectory,
    handlePickNativeFolder,
    handlePickNativeAddFolder,
    handleToggleManualBrowser,
    handleAddManualFolderPath,
    handleRemovePrimaryFolder,
    handleRemoveAdditionalFolder,
    handleToggleAdditionalWritable,
    handlePromotePrimaryFolder,
    handleCreateLocalFolder,
    handleSubmitLocal,
    queueIncomingFiles,
    handleTestSsh,
    handlePrimarySubmit,
    selectPresetHost,
  }
}

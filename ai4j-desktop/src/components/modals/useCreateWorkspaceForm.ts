import { type Dispatch, type SetStateAction, useCallback, useEffect, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import type { LocalFolderWorkspaceSectionProps } from "@/components/modals/LocalFolderWorkspaceSection"
import { formatWorkspaceBytes, type CloudProvider, type QueuedUploadFile, type WorkspaceCloudSourceFormProps, type WorkspaceUploadSourceFormProps } from "@/components/modals/WorkspaceCloudUploadForm"
import type { WorkspaceGitSourceFormProps } from "@/components/modals/WorkspaceGitSourceForm"
import type { WorkspaceSshFormProps } from "@/components/modals/WorkspaceSshForm"
import { canUseNativeFolderPicker, pickNativeFolder } from "@/lib/nativeDialog"
import { addAdditionalFolder, promoteFolderToPrimary, removeAdditionalFolder, removePrimaryFolder, toggleAdditionalFolderWritable } from "@/lib/workspaceFolders"
import type { FsBrowseResult, SessionSnapshot, SshPresetsResult, SshTestResult, WorkspaceCreateResponse, WorkspaceFolderItem } from "@/types"

export type PrimaryMode = "project" | "ssh"
export type ProjectSource = "local" | "github" | "cloud" | "upload"
export interface UseCreateWorkspaceFormParams { open: boolean; client: DesktopDaemonClient; currentWorkspace?: string; onClose: () => void; onCreated: (createdPath: string, allWorkspaces: SessionSnapshot[]) => void }

const INIT_LOCAL = { useManualBrowser: false, pathInput: "", additionalFolders: [] as WorkspaceFolderItem[], displayName: "", showNewFolder: false, newFolderName: "" }
const INIT_GIT = { repoUrl: "", branch: "", name: "", shallow: true, token: "", showAdvanced: false }
const INIT_CLOUD = { provider: "gdrive" as CloudProvider, url: "", name: "" }
const INIT_UPLOAD = { name: "", extractZip: true, files: [] as QueuedUploadFile[] }
const INIT_SSH = { name: "", host: "", port: "22", user: "", remotePath: "~/", authType: "key" as "key" | "password" | "agent", identityFile: "", password: "", showPassword: false, savePassword: true }

const bindField = <T,>(set: Dispatch<SetStateAction<T>>) => <K extends keyof T>(k: K) => (v: T[K]) => set((p) => ({ ...p, [k]: v }))
const fileToBase64 = (file: File, errorMsg: string) => new Promise<string>((resolve, reject) => {
  const reader = new FileReader()
  reader.onload = () => {
    const str = typeof reader.result === "string" ? reader.result : ""
    resolve(str.includes(",") ? str.slice(str.indexOf(",") + 1) : str)
  }
  reader.onerror = () => reject(new Error(errorMsg))
  reader.readAsDataURL(file)
})

export function useCreateWorkspaceForm({ open, client, currentWorkspace, onClose, onCreated }: UseCreateWorkspaceFormParams) {
  const { t } = useTranslation()
  const [primaryMode, setPrimaryMode] = useState<PrimaryMode>("project")
  const [projectSource, setProjectSource] = useState<ProjectSource>("local")
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const nativeFolderPickerAvailable = canUseNativeFolderPicker({ isLocalTarget: client.getTarget().isLocal })
  const [pickingNative, setPickingNative] = useState(false)
  const [browse, setBrowse] = useState({ data: null as FsBrowseResult | null, loading: false })
  const [sshNet, setSshNet] = useState({ presets: null as SshPresetsResult | null, testing: false, result: null as SshTestResult | null })
  const [local, setLocal] = useState(INIT_LOCAL)
  const [git, setGit] = useState(INIT_GIT)
  const [cloud, setCloud] = useState(INIT_CLOUD)
  const [upload, setUpload] = useState(INIT_UPLOAD)
  const [ssh, setSsh] = useState(INIT_SSH)

  const loadDirectory = useCallback(async (targetPath?: string) => {
    setBrowse((p) => ({ ...p, loading: true }))
    setError(null)
    try {
      const data = await client.browseDirectory(targetPath)
      setBrowse({ data: data ?? null, loading: false })
      setLocal((prev) => ({ ...prev, pathInput: typeof data?.currentPath === "string" ? data.currentPath : prev.pathInput }))
    } catch (e) {
      setBrowse((p) => ({ ...p, loading: false }))
      setError(e instanceof Error ? e.message : t("createWorkspace.errors.loadDirFailed"))
    }
  }, [client, t])

  useEffect(() => {
    if (!open) return
    setError(null)
    setPickingNative(false)
    setLocal(INIT_LOCAL)
    setSshNet((p) => ({ ...p, result: null }))
    if (!nativeFolderPickerAvailable) void loadDirectory()
    void client.getSshPresets().then((presets) => {
      setSshNet((p) => ({ ...p, presets: presets ?? null }))
      if (Array.isArray(presets?.identityFiles) && presets.identityFiles.length > 0) setSsh((p) => (p.identityFile ? p : { ...p, identityFile: presets.identityFiles[0] }))
    }).catch(() => {})
  }, [open, client, loadDirectory, nativeFolderPickerAvailable])

  useEffect(() => {
    if (!open) return
    const onKey = (e: KeyboardEvent) => { if (e.key === "Escape" && !busy && !pickingNative) onClose() }
    window.addEventListener("keydown", onKey)
    return () => window.removeEventListener("keydown", onKey)
  }, [open, busy, pickingNative, onClose])

  const finish = (res: WorkspaceCreateResponse, fallbackPath?: string) => {
    onCreated(res.workspace?.path || fallbackPath || "", res.workspaces ?? [])
    onClose()
  }
  const runBusy = async (errKey: string, task: () => Promise<void>) => {
    setBusy(true)
    setError(null)
    try { await task() } catch (e) { setError(e instanceof Error ? e.message : t(errKey)) } finally { setBusy(false) }
  }
  const runNativePick = async (titleKey: string, onPicked: (picked: string) => void) => {
    if (pickingNative || busy) return
    setPickingNative(true)
    setError(null)
    try {
      const picked = await pickNativeFolder({ defaultPath: (local.pathInput ?? "").trim() || currentWorkspace, title: t(titleKey) })
      if (picked) onPicked(picked)
    } catch (e) { setError(e instanceof Error ? e.message : t("createWorkspace.errors.openPickerFailed")) } finally { setPickingNative(false) }
  }
  const currentPrimary = (local.pathInput ?? "").trim() || browse.data?.currentPath || ""
  const applyFolders = (next: { primaryPath: string; additionalFolders: WorkspaceFolderItem[] } | null) => {
    if (next) setLocal((p) => ({ ...p, pathInput: next.primaryPath, additionalFolders: next.additionalFolders }))
  }
  const handleSubmitLocal = async () => {
    const target = (local.pathInput ?? "").trim() || (!nativeFolderPickerAvailable || local.useManualBrowser ? browse.data?.currentPath || "" : "")
    if (!target) return setError(t("createWorkspace.errors.localPathRequired"))
    await runBusy("createWorkspace.errors.addLocalFailed", async () => {
      finish(await client.addWorkspace(target, local.displayName.trim() || undefined, local.additionalFolders), target)
    })
  }
  const buildSshParams = () => {
    if (!ssh.host.trim() || !ssh.user.trim()) {
      setError(t("createWorkspace.errors.sshHostUserRequired"))
      return null
    }
    if (ssh.authType === "password" && !ssh.password) {
      setError(t("createWorkspace.errors.sshPasswordRequired"))
      return null
    }
    return {
      host: ssh.host.trim(), port: Number(ssh.port) || 22, username: ssh.user.trim(), remotePath: ssh.remotePath.trim() || "~",
      authType: ssh.authType, identityFile: ssh.authType === "key" ? ssh.identityFile.trim() || undefined : undefined,
      password: ssh.authType === "password" ? ssh.password : undefined,
    }
  }
  const handleTestSsh = async () => {
    const params = buildSshParams()
    if (!params) return
    setSshNet((p) => ({ ...p, testing: true, result: null }))
    setError(null)
    try {
      const result = await client.testSshConnection(params)
      setSshNet((p) => ({ ...p, testing: false, result }))
    } catch (e) {
      setSshNet((p) => ({ ...p, testing: false }))
      setError(e instanceof Error ? e.message : t("createWorkspace.errors.sshTestFailed"))
    }
  }
  const handlePrimarySubmit = () => {
    if (primaryMode === "ssh") {
      const params = buildSshParams()
      if (params) void runBusy("createWorkspace.errors.sshCreateFailed", async () => {
        finish(await client.createSshWorkspace({ ...params, name: ssh.name.trim() || undefined, savePassword: ssh.authType === "password" ? ssh.savePassword : undefined }))
      })
      return
    }
    if (projectSource === "local") return void handleSubmitLocal()
    if (projectSource === "github") {
      if (!git.repoUrl.trim()) return setError(t("createWorkspace.errors.gitUrlRequired"))
      return void runBusy("createWorkspace.errors.cloneFailed", async () => {
        finish(await client.cloneWorkspace({ repoUrl: git.repoUrl.trim(), branch: git.branch.trim() || undefined, name: git.name.trim() || undefined, shallow: git.shallow, token: git.token.trim() || undefined }))
      })
    }
    if (projectSource === "cloud") {
      if (!cloud.url.trim()) return setError(t("createWorkspace.errors.cloudUrlRequired"))
      return void runBusy("createWorkspace.errors.importCloudFailed", async () => {
        finish(await client.importCloudWorkspace({ provider: cloud.provider, url: cloud.url.trim(), name: cloud.name.trim() || undefined }))
      })
    }
    if (upload.files.length === 0) return setError(t("createWorkspace.errors.uploadFilesRequired"))
    const totalBytes = upload.files.reduce((acc, f) => acc + f.size, 0)
    if (totalBytes > 24 * 1024 * 1024) return setError(t("createWorkspace.upload.sizeLimitError", { size: formatWorkspaceBytes(totalBytes) }))
    void runBusy("createWorkspace.errors.uploadFailed", async () => {
      const files = await Promise.all(upload.files.map(async (item) => ({ relativePath: item.relativePath, base64: await fileToBase64(item.file, t("createWorkspace.upload.readError", { name: item.file.name })) })))
      finish(await client.uploadWorkspace({ name: upload.name.trim() || undefined, extractZip: upload.extractZip, files }))
    })
  }

  const addFolder = (raw: string) => setLocal((p) => {
    const primary = (p.pathInput ?? "").trim() || browse.data?.currentPath || ""
    return primary ? { ...p, additionalFolders: addAdditionalFolder(primary, p.additionalFolders, raw, false) } : { ...p, pathInput: raw }
  })
  const [setL, setG, setC, setU, setS] = [bindField(setLocal), bindField(setGit), bindField(setCloud), bindField(setUpload), bindField(setSsh)]
  const localProps: LocalFolderWorkspaceSectionProps = {
    nativeAvailable: nativeFolderPickerAvailable, useManualBrowser: local.useManualBrowser, pathInput: local.pathInput,
    additionalFolders: local.additionalFolders, localDisplayName: local.displayName, pickingNative, busy,
    browseData: browse.data, browseLoading: browse.loading, currentWorkspace, showNewFolder: local.showNewFolder, newFolderName: local.newFolderName,
    onPathInputChange: setL("pathInput"), onLocalDisplayNameChange: setL("displayName"), onNewFolderNameChange: setL("newFolderName"),
    onToggleManualBrowser: (useManualBrowser) => {
      setLocal((p) => ({ ...p, useManualBrowser }))
      setError(null)
      if (useManualBrowser) void loadDirectory((local.pathInput ?? "").trim() || undefined)
    },
    onPickNativeAddFolder: () => void runNativePick("createWorkspace.local.addFolderDialogTitle", addFolder),
    onAddManualFolderPath: addFolder,
    onRemovePrimaryFolder: () => applyFolders(removePrimaryFolder(currentPrimary, local.additionalFolders)),
    onRemoveAdditionalFolder: (fp) => setLocal((p) => ({ ...p, additionalFolders: removeAdditionalFolder(p.additionalFolders, fp) })),
    onToggleAdditionalWritable: (fp) => setLocal((p) => ({ ...p, additionalFolders: toggleAdditionalFolderWritable(p.additionalFolders, fp) })),
    onPromotePrimaryFolder: (fp) => applyFolders(promoteFolderToPrimary(currentPrimary, local.additionalFolders, fp)),
    onPickNativeFolder: () => void runNativePick("createWorkspace.local.pickDialogTitle", (picked) => {
      setLocal((p) => ({ ...p, pathInput: picked }))
      if (local.useManualBrowser) void loadDirectory(picked)
    }),
    onSubmitNativePath: () => void handleSubmitLocal(),
    onToggleNewFolder: () => setLocal((p) => ({ ...p, showNewFolder: !p.showNewFolder })),
    onLoadDirectory: (target) => void loadDirectory(target),
    onCreateLocalFolder: async () => {
      const parent = browse.data?.currentPath
      if (!parent || !local.newFolderName.trim()) return
      setError(null)
      try {
        const created = await client.createDirectory(parent, local.newFolderName.trim())
        setLocal((p) => ({ ...p, newFolderName: "", showNewFolder: false }))
        await loadDirectory(created.path)
      } catch (e) { setError(e instanceof Error ? e.message : t("createWorkspace.errors.createFolderFailed")) }
    },
  }
  const gitProps: WorkspaceGitSourceFormProps = {
    repoUrl: git.repoUrl, onRepoUrlChange: setG("repoUrl"), gitBranch: git.branch, onGitBranchChange: setG("branch"),
    gitName: git.name, onGitNameChange: setG("name"), gitShallow: git.shallow, onGitShallowChange: setG("shallow"),
    gitToken: git.token, onGitTokenChange: setG("token"), showGitAdvanced: git.showAdvanced, onToggleGitAdvanced: () => setGit((p) => ({ ...p, showAdvanced: !p.showAdvanced })),
  }
  const cloudProps: WorkspaceCloudSourceFormProps = {
    cloudProvider: cloud.provider, onCloudProviderChange: setC("provider"), cloudUrl: cloud.url, onCloudUrlChange: setC("url"), cloudName: cloud.name, onCloudNameChange: setC("name"),
  }
  const uploadProps: WorkspaceUploadSourceFormProps = {
    uploadFiles: upload.files, uploadName: upload.name, onUploadNameChange: setU("name"), uploadExtractZip: upload.extractZip, onUploadExtractZipChange: setU("extractZip"),
    onClearFiles: () => setUpload((p) => ({ ...p, files: [] })),
    onQueueFiles: (fileList) => {
      if (!fileList?.length) return
      const next = Array.from(fileList).map((f) => ({ relativePath: (f as File & { webkitRelativePath?: string }).webkitRelativePath?.trim() || f.name, size: f.size, file: f }))
      setUpload((prev) => {
        const files = [...prev.files, ...next.filter((n) => !prev.files.some((m) => m.relativePath === n.relativePath))]
        const first = next[0]?.relativePath || ""
        return { ...prev, files, name: prev.name || (first.includes("/") ? first.split("/")[0] : first.replace(/\.zip$/i, "").replace(/\.[^.]+$/, "")) }
      })
    },
  }
  const sshProps: WorkspaceSshFormProps = {
    sshPresets: sshNet.presets, sshName: ssh.name, onSshNameChange: setS("name"), sshHost: ssh.host, onSshHostChange: setS("host"),
    sshPort: ssh.port, onSshPortChange: setS("port"), sshUser: ssh.user, onSshUserChange: setS("user"),
    sshRemotePath: ssh.remotePath, onSshRemotePathChange: setS("remotePath"), sshAuthType: ssh.authType, onSshAuthTypeChange: setS("authType"),
    sshIdentityFile: ssh.identityFile, onSshIdentityFileChange: setS("identityFile"), sshPassword: ssh.password, onSshPasswordChange: setS("password"),
    sshShowPassword: ssh.showPassword, onToggleShowPassword: () => setSsh((p) => ({ ...p, showPassword: !p.showPassword })),
    sshSavePassword: ssh.savePassword, onSshSavePasswordChange: setS("savePassword"), sshTestResult: sshNet.result,
    onSelectPresetHost: (h) => {
      setSsh((p) => ({ ...p, name: h.alias, host: h.host, port: String(h.port || 22), user: h.username || p.user, identityFile: h.identityFile || p.identityFile }))
      setSshNet((p) => ({ ...p, result: null }))
    },
  }

  return {
    primaryMode, setPrimaryMode, projectSource, setProjectSource, busy, error, setError,
    nativeFolderPickerAvailable, useManualBrowser: local.useManualBrowser, pickingNative, pathInput: local.pathInput,
    sshTesting: sshNet.testing, handleTestSsh, handlePrimarySubmit, localProps, gitProps, cloudProps, uploadProps, sshProps,
  }
}

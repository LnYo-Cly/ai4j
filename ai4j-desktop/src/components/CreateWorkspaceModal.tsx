import React, { useCallback, useEffect, useRef, useState } from "react"
import {
  AlertCircle,
  ArrowUp,
  CheckCircle2,
  Cloud,
  Eye,
  EyeOff,
  Folder,
  FolderGit2,
  FolderOpen,
  FolderPlus,
  GitBranch,
  HardDrive,
  KeyRound,
  Link2,
  Loader2,
  Lock,
  Server,
  Terminal,
  Trash2,
  Upload,
  X,
} from "lucide-react"
import type { DesktopDaemonClient } from "@/api/client"
import { Dialog, DialogContent, DialogTitle } from "@/components/ui/dialog"
import { Switch } from "@/components/ui/switch"
import { Tip } from "@/components/ui/tooltip"
import type {
  FsBrowseResult,
  SessionSnapshot,
  SshPresetsResult,
  SshTestResult,
  WorkspaceCreateResponse,
} from "@/types"

type PrimaryMode = "project" | "ssh"
type ProjectSource = "local" | "github" | "cloud" | "upload"
type CloudProvider = "gdrive" | "onedrive" | "dropbox" | "url"

interface QueuedUploadFile {
  relativePath: string
  size: number
  file: File
}

interface CreateWorkspaceModalProps {
  open: boolean
  client: DesktopDaemonClient
  currentWorkspace?: string
  onClose: () => void
  onCreated: (createdPath: string, allWorkspaces: SessionSnapshot[]) => void
}

function formatBytes(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`
  return `${(bytes / (1024 * 1024)).toFixed(2)} MB`
}

function fileToBase64(file: File): Promise<string> {
  return new Promise((resolve, reject) => {
    const reader = new FileReader()
    reader.onload = () => {
      const str = typeof reader.result === "string" ? reader.result : ""
      const idx = str.indexOf(",")
      resolve(idx >= 0 ? str.slice(idx + 1) : str)
    }
    reader.onerror = () => reject(new Error(`读取文件失败: ${file.name}`))
    reader.readAsDataURL(file)
  })
}

export const CreateWorkspaceModal: React.FC<CreateWorkspaceModalProps> = ({
  open,
  client,
  currentWorkspace,
  onClose,
  onCreated,
}) => {
  const [primaryMode, setPrimaryMode] = useState<PrimaryMode>("project")
  const [projectSource, setProjectSource] = useState<ProjectSource>("local")
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)

  // Local folder browser state
  const [browseData, setBrowseData] = useState<FsBrowseResult | null>(null)
  const [browseLoading, setBrowseLoading] = useState(false)
  const [pathInput, setPathInput] = useState("")
  const [localDisplayName, setLocalDisplayName] = useState("")
  const [showNewFolder, setShowNewFolder] = useState(false)
  const [newFolderName, setNewFolderName] = useState("")

  // GitHub / Git state
  const [repoUrl, setRepoUrl] = useState("")
  const [gitBranch, setGitBranch] = useState("")
  const [gitName, setGitName] = useState("")
  const [gitShallow, setGitShallow] = useState(true)
  const [gitToken, setGitToken] = useState("")
  const [showGitAdvanced, setShowGitAdvanced] = useState(false)

  // Cloud resource state
  const [cloudProvider, setCloudProvider] = useState<CloudProvider>("gdrive")
  const [cloudUrl, setCloudUrl] = useState("")
  const [cloudName, setCloudName] = useState("")

  // Upload state
  const [uploadName, setUploadName] = useState("")
  const [uploadExtractZip, setUploadExtractZip] = useState(true)
  const [uploadFiles, setUploadFiles] = useState<QueuedUploadFile[]>([])
  const [isDragging, setIsDragging] = useState(false)
  const fileInputRef = useRef<HTMLInputElement>(null)
  const folderInputRef = useRef<HTMLInputElement>(null)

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
        setError(e instanceof Error ? e.message : "读取本地目录失败")
      } finally {
        setBrowseLoading(false)
      }
    },
    [client],
  )

  useEffect(() => {
    if (!open) return
    setError(null)
    setSshTestResult(null)
    void loadDirectory()
    void client
      .getSshPresets()
      .then((res) => {
        setSshPresets(res)
        if (res.identityFiles.length > 0 && !sshIdentityFile) {
          setSshIdentityFile(res.identityFiles[0])
        }
      })
      .catch(() => {})
  }, [open, client, loadDirectory])

  useEffect(() => {
    if (!open) return
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape" && !busy) {
        onClose()
      }
    }
    window.addEventListener("keydown", onKey)
    return () => window.removeEventListener("keydown", onKey)
  }, [open, busy, onClose])

  const finishCreation = (res: WorkspaceCreateResponse, fallbackPath?: string) => {
    const targetPath = res.workspace?.path || fallbackPath || ""
    onCreated(targetPath, res.workspaces ?? [])
    onClose()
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
      setError(e instanceof Error ? e.message : "创建文件夹失败")
    }
  }

  const handleSubmitLocal = async () => {
    const target = pathInput.trim() || browseData?.currentPath || ""
    if (!target) {
      setError("请选择或输入本地项目目录路径")
      return
    }
    setBusy(true)
    setError(null)
    try {
      const res = await client.addWorkspace(target, localDisplayName.trim() || undefined)
      finishCreation(res, target)
    } catch (e) {
      setError(e instanceof Error ? e.message : "添加本地工作区失败")
    } finally {
      setBusy(false)
    }
  }

  const handleSubmitGit = async () => {
    if (!repoUrl.trim()) {
      setError("请输入 GitHub 仓库地址或 owner/repo")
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
      setError(e instanceof Error ? e.message : "克隆 Git 仓库失败")
    } finally {
      setBusy(false)
    }
  }

  const handleSubmitCloud = async () => {
    if (!cloudUrl.trim()) {
      setError("请输入云端资源共享链接或文件直链")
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
      setError(e instanceof Error ? e.message : "导入云端项目资源失败")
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
      const rel = withRel.webkitRelativePath && withRel.webkitRelativePath.trim() ? withRel.webkitRelativePath : f.name
      next.push({ relativePath: rel, size: f.size, file: f })
    }
    setUploadFiles((prev) => {
      const merged = [...prev]
      for (const item of next) {
        if (!merged.some((m) => m.relativePath === item.relativePath)) {
          merged.push(item)
        }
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
      setError("请先选择或拖入要上传的项目文件、文件夹或 .zip 压缩包")
      return
    }
    const totalBytes = uploadFiles.reduce((acc, f) => acc + f.size, 0)
    if (totalBytes > 24 * 1024 * 1024) {
      setError(`总文件大小 ${formatBytes(totalBytes)} 超过 24 MB 限制，建议先排除 node_modules/target 等构建产物`)
      return
    }
    setBusy(true)
    setError(null)
    try {
      const encoded = await Promise.all(
        uploadFiles.map(async (item) => ({
          relativePath: item.relativePath,
          base64: await fileToBase64(item.file),
        })),
      )
      const res = await client.uploadWorkspace({
        name: uploadName.trim() || undefined,
        extractZip: uploadExtractZip,
        files: encoded,
      })
      finishCreation(res)
    } catch (e) {
      setError(e instanceof Error ? e.message : "上传创建工作区失败")
    } finally {
      setBusy(false)
    }
  }

  const handleTestSsh = async () => {
    if (!sshHost.trim() || !sshUser.trim()) {
      setError("请填写 SSH 主机地址与用户名")
      return
    }
    if (sshAuthType === "password" && !sshPassword) {
      setError("使用密码登录时请输入 SSH 密码")
      return
    }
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
      setError(e instanceof Error ? e.message : "测试 SSH 连接失败")
    } finally {
      setSshTesting(false)
    }
  }

  const handleSubmitSsh = async () => {
    if (!sshHost.trim() || !sshUser.trim()) {
      setError("请填写 SSH 主机地址与用户名")
      return
    }
    if (sshAuthType === "password" && !sshPassword) {
      setError("使用密码登录时请输入 SSH 密码")
      return
    }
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
      setError(e instanceof Error ? e.message : "创建 SSH 工作区失败")
    } finally {
      setBusy(false)
    }
  }

  if (!open) return null

  const totalUploadBytes = uploadFiles.reduce((acc, f) => acc + f.size, 0)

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

  const primaryCtaLabel = (() => {
    if (busy) {
      if (primaryMode === "ssh") return "正在创建 SSH 工作区..."
      if (projectSource === "github") return "正在克隆仓库..."
      if (projectSource === "cloud") return "正在导入云端资源..."
      if (projectSource === "upload") return "正在上传并创建..."
      return "正在打开..."
    }
    if (primaryMode === "ssh") return "创建 SSH 工作区"
    if (projectSource === "local") return "打开所选项目文件夹"
    if (projectSource === "github") return "克隆并创建工作区"
    if (projectSource === "cloud") return "导入并创建工作区"
    return "上传并创建工作区"
  })()

  return (
    <Dialog open onOpenChange={(next) => !next && !busy && onClose()}>
      <DialogContent
        hideClose
        aria-label="创建工作区"
        className="flex max-h-[86vh] w-[calc(100vw-32px)] max-w-[680px] flex-col overflow-hidden p-0"
      >
        {/* Modal Header + Project / SSH Top Switch */}
        <div className="flex items-center justify-between border-b border-zinc-200/80 px-5 py-3.5 dark:border-zinc-800">
          <div className="flex items-center gap-3">
            <DialogTitle className="text-[15px]">创建工作区</DialogTitle>
            <div className="flex items-center rounded-xl border border-zinc-200/90 bg-zinc-100/90 p-0.5 text-[12px] dark:border-zinc-800 dark:bg-zinc-900">
              <button
                type="button"
                onClick={() => {
                  setPrimaryMode("project")
                  setError(null)
                }}
                className={`flex items-center gap-1.5 rounded-lg px-2.5 py-1 font-medium transition cursor-pointer ${
                  primaryMode === "project"
                    ? "bg-white text-zinc-900 shadow-2xs dark:bg-zinc-800 dark:text-zinc-100"
                    : "text-zinc-500 hover:text-zinc-900 dark:text-zinc-400 dark:hover:text-zinc-100"
                }`}
              >
                <FolderGit2 className="h-3.5 w-3.5 text-blue-500" />
                <span>Project 项目</span>
              </button>
              <button
                type="button"
                onClick={() => {
                  setPrimaryMode("ssh")
                  setError(null)
                }}
                className={`flex items-center gap-1.5 rounded-lg px-2.5 py-1 font-medium transition cursor-pointer ${
                  primaryMode === "ssh"
                    ? "bg-white text-zinc-900 shadow-2xs dark:bg-zinc-800 dark:text-zinc-100"
                    : "text-zinc-500 hover:text-zinc-900 dark:text-zinc-400 dark:hover:text-zinc-100"
                }`}
              >
                <Terminal className="h-3.5 w-3.5 text-emerald-500" />
                <span>SSH 远程主机</span>
              </button>
            </div>
          </div>
          <button
            type="button"
            onClick={onClose}
            disabled={busy}
            className="rounded-lg p-1.5 text-zinc-400 transition hover:bg-zinc-100 hover:text-zinc-800 dark:hover:bg-zinc-800 dark:hover:text-zinc-100 cursor-pointer"
            aria-label="关闭"
          >
            <X className="h-4 w-4" />
          </button>
        </div>

        {/* Body */}
        <div className="min-h-0 flex-1 overflow-y-auto px-5 py-4">
          {primaryMode === "project" ? (
            <div className="space-y-4">
              {/* 4 Project Source Selector Cards */}
              <div className="grid grid-cols-4 gap-2">
                {[
                  { id: "local" as const, label: "本地文件夹", desc: "浏览电脑目录", icon: FolderOpen, color: "text-blue-500" },
                  { id: "github" as const, label: "GitHub / Git", desc: "克隆代码仓库", icon: GitBranch, color: "text-violet-500" },
                  { id: "cloud" as const, label: "云端资源", desc: "Google Drive / 链接", icon: Cloud, color: "text-sky-500" },
                  { id: "upload" as const, label: "上传文件", desc: "拖入文件或 ZIP", icon: Upload, color: "text-amber-500" },
                ].map((item) => {
                  const Icon = item.icon
                  const active = projectSource === item.id
                  return (
                    <button
                      key={item.id}
                      type="button"
                      onClick={() => {
                        setProjectSource(item.id)
                        setError(null)
                      }}
                      className={`flex flex-col items-start rounded-xl border px-3 py-2.5 text-left transition cursor-pointer ${
                        active
                          ? "border-blue-500/80 bg-blue-50/70 text-zinc-900 shadow-2xs dark:border-blue-500/70 dark:bg-blue-500/12 dark:text-zinc-100"
                          : "border-zinc-200/90 bg-white text-zinc-600 hover:border-zinc-300 hover:bg-zinc-50 dark:border-zinc-800 dark:bg-zinc-900/50 dark:text-zinc-400 dark:hover:border-zinc-700 dark:hover:bg-zinc-800/60"
                      }`}
                    >
                      <Icon className={`mb-1.5 h-4 w-4 ${active ? item.color : "text-zinc-400"}`} />
                      <span className="text-[12.5px] font-medium leading-tight text-zinc-900 dark:text-zinc-100">
                        {item.label}
                      </span>
                      <span className="mt-0.5 text-[10.5px] text-zinc-400 dark:text-zinc-500">{item.desc}</span>
                    </button>
                  )
                })}
              </div>

              {/* Source 1: Local Folder Visual Browser */}
              {projectSource === "local" && (
                <div className="space-y-3">
                  {/* Path Bar + Up + Mkdir */}
                  <div className="flex items-center gap-1.5">
                    <button
                      type="button"
                      disabled={!browseData?.parentPath || browseLoading}
                      onClick={() => browseData?.parentPath && void loadDirectory(browseData.parentPath)}
                      className="flex h-8 w-8 shrink-0 items-center justify-center rounded-lg border border-zinc-200 bg-white text-zinc-600 hover:bg-zinc-100 disabled:opacity-40 dark:border-zinc-800 dark:bg-zinc-900 dark:text-zinc-300 dark:hover:bg-zinc-800 cursor-pointer"
                      title="返回上一级目录"
                    >
                      <ArrowUp className="h-3.5 w-3.5" />
                    </button>
                    <input
                      value={pathInput}
                      onChange={(e) => setPathInput(e.target.value)}
                      onKeyDown={(e) => {
                        if (e.key === "Enter") {
                          e.preventDefault()
                          void loadDirectory(pathInput)
                        }
                      }}
                      placeholder="输入或选择本地项目文件夹路径..."
                      className="h-8 flex-1 rounded-lg border border-zinc-200 bg-zinc-50 px-2.5 font-mono text-[12px] text-zinc-900 outline-none focus:border-blue-500 focus:bg-white dark:border-white/[0.09] dark:bg-[#111114] dark:text-zinc-100 dark:focus:border-blue-500/70 dark:focus:bg-[#141418]"
                    />
                    <button
                      type="button"
                      onClick={() => void loadDirectory(pathInput)}
                      className="h-8 rounded-lg border border-zinc-200 bg-white px-2.5 text-[12px] font-medium text-zinc-700 hover:bg-zinc-100 dark:border-zinc-800 dark:bg-zinc-900 dark:text-zinc-300 dark:hover:bg-zinc-800 cursor-pointer"
                    >
                      前往
                    </button>
                    <button
                      type="button"
                      onClick={() => setShowNewFolder((v) => !v)}
                      className="flex h-8 items-center gap-1 rounded-lg border border-zinc-200 bg-white px-2.5 text-[12px] text-zinc-700 hover:bg-zinc-100 dark:border-zinc-800 dark:bg-zinc-900 dark:text-zinc-300 dark:hover:bg-zinc-800 cursor-pointer"
                      title="在当前目录新建文件夹"
                    >
                      <FolderPlus className="h-3.5 w-3.5" />
                      <span>新建</span>
                    </button>
                  </div>

                  {showNewFolder && (
                    <div className="flex items-center gap-1.5 rounded-lg border border-zinc-200 bg-zinc-50 p-2 dark:border-zinc-800 dark:bg-zinc-900">
                      <input
                        autoFocus
                        value={newFolderName}
                        onChange={(e) => setNewFolderName(e.target.value)}
                        onKeyDown={(e) => {
                          if (e.key === "Enter") void handleCreateLocalFolder()
                          if (e.key === "Escape") setShowNewFolder(false)
                        }}
                        placeholder="新文件夹名称（例如 my-project）"
                        className="h-7 flex-1 rounded-md border border-zinc-200 bg-white px-2 text-[12px] text-zinc-900 outline-none focus:border-blue-500 dark:border-zinc-700 dark:bg-zinc-950 dark:text-zinc-100"
                      />
                      <button
                        type="button"
                        onClick={() => void handleCreateLocalFolder()}
                        className="h-7 rounded-md bg-blue-600 px-2.5 text-[11.5px] font-medium text-white hover:bg-blue-700 cursor-pointer"
                      >
                        创建
                      </button>
                    </div>
                  )}

                  {/* Split Explorer: Shortcuts/Drives + Subfolders */}
                  <div className="grid h-[230px] grid-cols-[168px_1fr] overflow-hidden rounded-xl border border-zinc-200 dark:border-zinc-800">
                    {/* Left shortcuts & drives */}
                    <div className="overflow-y-auto border-r border-zinc-200/80 bg-[#F7F8FA] p-2 dark:border-zinc-800 dark:bg-[#0C0C0E]">
                      <div className="mb-1 px-1.5 text-[10px] font-semibold uppercase tracking-wider text-zinc-400">
                        快捷位置
                      </div>
                      <div className="space-y-0.5">
                        {(browseData?.shortcuts ?? []).map((sc) => (
                          <button
                            key={sc.path}
                            type="button"
                            onClick={() => void loadDirectory(sc.path)}
                            className={`flex w-full items-center gap-1.5 rounded-md px-2 py-1 text-left text-[12px] transition cursor-pointer ${
                              browseData?.currentPath === sc.path
                                ? "bg-white font-medium text-zinc-900 shadow-2xs dark:bg-zinc-800 dark:text-zinc-100"
                                : "text-zinc-600 hover:bg-zinc-200/60 dark:text-zinc-400 dark:hover:bg-zinc-800/70"
                            }`}
                          >
                            {sc.icon === "cloud" ? (
                              <Cloud className="h-3.5 w-3.5 shrink-0 text-sky-500" />
                            ) : (
                              <Folder className="h-3.5 w-3.5 shrink-0 text-zinc-400" />
                            )}
                            <span className="truncate">{sc.label}</span>
                          </button>
                        ))}
                      </div>
                      {(browseData?.roots?.length ?? 0) > 0 && (
                        <>
                          <div className="mb-1 mt-3 px-1.5 text-[10px] font-semibold uppercase tracking-wider text-zinc-400">
                            磁盘根目录
                          </div>
                          <div className="flex flex-wrap gap-1 px-1">
                            {(browseData?.roots ?? []).map((rt) => (
                              <button
                                key={rt}
                                type="button"
                                onClick={() => void loadDirectory(rt)}
                                className="flex items-center gap-1 rounded-md border border-zinc-200 bg-white px-1.5 py-0.5 font-mono text-[11px] text-zinc-600 hover:border-blue-500 hover:text-blue-600 dark:hover:text-blue-300 dark:border-zinc-700 dark:bg-zinc-900 dark:text-zinc-300 cursor-pointer"
                              >
                                <HardDrive className="h-3 w-3 text-zinc-400" />
                                {rt}
                              </button>
                            ))}
                          </div>
                        </>
                      )}
                    </div>

                    {/* Right directory list */}
                    <div className="overflow-y-auto bg-white p-2 dark:bg-[#161619]">
                      {browseLoading ? (
                        <div className="flex h-full items-center justify-center text-[12px] text-zinc-400">
                          <Loader2 className="mr-1.5 h-4 w-4 animate-spin" />
                          读取目录中...
                        </div>
                      ) : (browseData?.directories.length ?? 0) === 0 ? (
                        <div className="flex h-full flex-col items-center justify-center text-center text-[12px] text-zinc-400">
                          <FolderOpen className="mb-1.5 h-5 w-5 opacity-60" />
                          <span>当前目录下无子文件夹</span>
                          <span className="mt-0.5 text-[11px]">可直接点击右下角按钮打开当前目录</span>
                        </div>
                      ) : (
                        <div className="space-y-0.5">
                          {(browseData?.directories ?? []).map((d) => {
                            const isCurrentActive = currentWorkspace && d.path === currentWorkspace
                            return (
                              <button
                                key={d.path}
                                type="button"
                                onClick={() => void loadDirectory(d.path)}
                                className="flex w-full items-center gap-2 rounded-lg px-2.5 py-1.5 text-left text-[12.5px] text-zinc-800 transition hover:bg-zinc-100 dark:text-zinc-200 dark:hover:bg-zinc-800/70 cursor-pointer"
                              >
                                <Folder
                                  className={`h-3.5 w-3.5 shrink-0 ${
                                    d.isGitRepo ? "text-blue-500" : "text-zinc-400"
                                  }`}
                                />
                                <span className={`min-w-0 flex-1 truncate ${d.hidden ? "opacity-60" : ""}`}>
                                  {d.name}
                                </span>
                                {d.isGitRepo && (
                                  <span className="rounded bg-blue-50 px-1.5 py-0.5 text-[10px] font-medium text-blue-600 dark:bg-blue-500/16 dark:text-blue-400">
                                    Git
                                  </span>
                                )}
                                {isCurrentActive && (
                                  <span className="rounded bg-emerald-500/10 px-1.5 py-0.5 text-[10px] text-emerald-600 dark:text-emerald-400">
                                    当前
                                  </span>
                                )}
                              </button>
                            )
                          })}
                        </div>
                      )}
                    </div>
                  </div>

                  <div className="flex items-center gap-2">
                    <label className="w-24 shrink-0 text-[12px] text-zinc-500 dark:text-zinc-400">显示名称（可选）</label>
                    <input
                      value={localDisplayName}
                      onChange={(e) => setLocalDisplayName(e.target.value)}
                      placeholder="留空则默认使用文件夹名称"
                      className="h-8 flex-1 rounded-lg border border-zinc-200 bg-zinc-50/70 px-2.5 text-[12px] text-zinc-900 outline-none focus:border-blue-500 focus:bg-white dark:border-white/[0.09] dark:bg-[#111114] dark:text-zinc-100 dark:focus:border-blue-500/70 dark:focus:bg-[#141418]"
                    />
                  </div>
                </div>
              )}

              {/* Source 2: GitHub / Git Clone */}
              {projectSource === "github" && (
                <div className="space-y-3 rounded-xl border border-zinc-200/90 bg-zinc-50/60 p-4 dark:border-zinc-800 dark:bg-zinc-900/40">
                  <div>
                    <label className="mb-1 block text-[12px] font-medium text-zinc-800 dark:text-zinc-200">
                      GitHub 仓库地址或简称
                    </label>
                    <input
                      autoFocus
                      value={repoUrl}
                      onChange={(e) => setRepoUrl(e.target.value)}
                      placeholder="例如 https://github.com/owner/repo 或 owner/repo"
                      className="h-9 w-full rounded-lg border border-zinc-200 bg-white px-3 font-mono text-[12.5px] text-zinc-900 outline-none focus:border-blue-500 dark:border-zinc-700 dark:bg-zinc-950 dark:text-zinc-100"
                    />
                    <p className="mt-1 text-[11px] text-zinc-400">
                      支持 GitHub、GitLab、Gitee 及任意 HTTPS/SSH Git 仓库，默认克隆到 <code className="font-mono">~/.ai4j/workspaces/</code>。
                    </p>
                  </div>

                  <div className="grid grid-cols-2 gap-3">
                    <div>
                      <label className="mb-1 block text-[12px] text-zinc-600 dark:text-zinc-400">分支（可选）</label>
                      <input
                        value={gitBranch}
                        onChange={(e) => setGitBranch(e.target.value)}
                        placeholder="留空则克隆默认分支"
                        className="h-8 w-full rounded-lg border border-zinc-200 bg-white px-2.5 text-[12px] text-zinc-900 outline-none focus:border-blue-500 dark:border-zinc-700 dark:bg-zinc-950 dark:text-zinc-100"
                      />
                    </div>
                    <div>
                      <label className="mb-1 block text-[12px] text-zinc-600 dark:text-zinc-400">工作区名称（可选）</label>
                      <input
                        value={gitName}
                        onChange={(e) => setGitName(e.target.value)}
                        placeholder="默认取仓库名"
                        className="h-8 w-full rounded-lg border border-zinc-200 bg-white px-2.5 text-[12px] text-zinc-900 outline-none focus:border-blue-500 dark:border-zinc-700 dark:bg-zinc-950 dark:text-zinc-100"
                      />
                    </div>
                  </div>

                  <div className="flex items-center justify-between pt-1">
                    <div className="flex items-center gap-2 text-[12px] text-zinc-600 dark:text-zinc-400">
                      <Switch size="sm" checked={gitShallow} onCheckedChange={setGitShallow} />
                      <span>浅克隆（--depth 1，速度更快）</span>
                    </div>
                    <button
                      type="button"
                      onClick={() => setShowGitAdvanced((v) => !v)}
                      className="text-[11.5px] font-medium text-blue-600 hover:underline dark:text-blue-400 cursor-pointer"
                    >
                      {showGitAdvanced ? "隐藏私有仓库 Token" : "私有仓库认证 Token"}
                    </button>
                  </div>

                  {showGitAdvanced && (
                    <div>
                      <label className="mb-1 block text-[12px] text-zinc-600 dark:text-zinc-400">
                        Personal Access Token（仅本次克隆使用，不落盘）
                      </label>
                      <input
                        type="password"
                        value={gitToken}
                        onChange={(e) => setGitToken(e.target.value)}
                        placeholder="ghp_..."
                        className="h-8 w-full rounded-lg border border-zinc-200 bg-white px-2.5 font-mono text-[12px] text-zinc-900 outline-none focus:border-blue-500 dark:border-zinc-700 dark:bg-zinc-950 dark:text-zinc-100"
                      />
                    </div>
                  )}
                </div>
              )}

              {/* Source 3: Cloud Resources (Google Drive / OneDrive / Dropbox / Direct URL) */}
              {projectSource === "cloud" && (
                <div className="space-y-3 rounded-xl border border-zinc-200/90 bg-zinc-50/60 p-4 dark:border-zinc-800 dark:bg-zinc-900/40">
                  <div className="flex flex-wrap gap-1.5">
                    {[
                      { id: "gdrive" as const, label: "Google Drive" },
                      { id: "onedrive" as const, label: "OneDrive" },
                      { id: "dropbox" as const, label: "Dropbox" },
                      { id: "url" as const, label: "直链 / ZIP 压缩包" },
                    ].map((p) => (
                      <button
                        key={p.id}
                        type="button"
                        onClick={() => setCloudProvider(p.id)}
                        className={`flex items-center gap-1.5 rounded-lg border px-2.5 py-1 text-[12px] transition cursor-pointer ${
                          cloudProvider === p.id
                            ? "border-blue-500 bg-blue-50 font-medium text-blue-600 dark:bg-blue-500/16 dark:text-blue-400"
                            : "border-zinc-200 bg-white text-zinc-600 hover:bg-zinc-100 dark:hover:bg-white/[0.07] dark:border-zinc-700 dark:bg-zinc-900 dark:text-zinc-300"
                        }`}
                      >
                        <Link2 className="h-3 w-3" />
                        <span>{p.label}</span>
                      </button>
                    ))}
                  </div>

                  <div>
                    <label className="mb-1 block text-[12px] font-medium text-zinc-800 dark:text-zinc-200">
                      {cloudProvider === "gdrive"
                        ? "Google Drive 分享链接或文件 ID"
                        : cloudProvider === "dropbox"
                          ? "Dropbox 分享链接"
                          : cloudProvider === "onedrive"
                            ? "OneDrive 文件直链"
                            : "项目文件或 .zip 压缩包 URL"}
                    </label>
                    <input
                      autoFocus
                      value={cloudUrl}
                      onChange={(e) => setCloudUrl(e.target.value)}
                      placeholder={
                        cloudProvider === "gdrive"
                          ? "https://drive.google.com/file/d/<FILE_ID>/view?usp=sharing"
                          : "https://example.com/project-bundle.zip"
                      }
                      className="h-9 w-full rounded-lg border border-zinc-200 bg-white px-3 font-mono text-[12px] text-zinc-900 outline-none focus:border-blue-500 dark:border-zinc-700 dark:bg-zinc-950 dark:text-zinc-100"
                    />
                    <p className="mt-1.5 text-[11px] leading-relaxed text-zinc-400">
                      {cloudProvider === "gdrive"
                        ? "支持「知道链接的任何人可查看」的 Google Drive 文件与 .zip 压缩包（自动解压到独立工作区）。若本机已安装 Google Drive 客户端，也可直接在「本地文件夹」左侧快捷位置一键打开同步目录。"
                        : "自动下载到 ~/.ai4j/workspaces/；若是 .zip 压缩包会自动安全解压为完整项目目录。"}
                    </p>
                  </div>

                  <div>
                    <label className="mb-1 block text-[12px] text-zinc-600 dark:text-zinc-400">工作区名称（可选）</label>
                    <input
                      value={cloudName}
                      onChange={(e) => setCloudName(e.target.value)}
                      placeholder="留空则根据文件名自动命名"
                      className="h-8 w-full rounded-lg border border-zinc-200 bg-white px-2.5 text-[12px] text-zinc-900 outline-none focus:border-blue-500 dark:border-zinc-700 dark:bg-zinc-950 dark:text-zinc-100"
                    />
                  </div>
                </div>
              )}

              {/* Source 4: Upload Files / Folder / Zip */}
              {projectSource === "upload" && (
                <div className="space-y-3">
                  <div
                    onDragOver={(e) => {
                      e.preventDefault()
                      setIsDragging(true)
                    }}
                    onDragLeave={() => setIsDragging(false)}
                    onDrop={(e) => {
                      e.preventDefault()
                      setIsDragging(false)
                      queueIncomingFiles(e.dataTransfer.files)
                    }}
                    className={`flex flex-col items-center justify-center rounded-xl border-2 border-dashed px-4 py-6 text-center transition ${
                      isDragging
                        ? "border-blue-500 bg-blue-50/50 dark:bg-blue-500/12"
                        : "border-zinc-300/80 bg-zinc-50/50 hover:border-zinc-400 dark:hover:border-white/[0.16] dark:border-zinc-700 dark:bg-zinc-900/40"
                    }`}
                  >
                    <Upload className="mb-2 h-6 w-6 text-blue-500" />
                    <div className="text-[13px] font-medium text-zinc-800 dark:text-zinc-100">
                      拖拽项目文件、文档或 .zip 压缩包到此处
                    </div>
                    <div className="mt-1 text-[11.5px] text-zinc-400">
                      将自动在 <code className="font-mono">~/.ai4j/workspaces/</code> 创建独立隔离工作区
                    </div>
                    <div className="mt-3 flex items-center gap-2">
                      <button
                        type="button"
                        onClick={() => fileInputRef.current?.click()}
                        className="rounded-lg border border-zinc-200 bg-white px-3 py-1.5 text-[12px] font-medium text-zinc-800 shadow-2xs hover:bg-zinc-100 dark:border-zinc-700 dark:bg-zinc-900 dark:text-zinc-100 dark:hover:bg-zinc-800 cursor-pointer"
                      >
                        选择文件 / ZIP
                      </button>
                      <button
                        type="button"
                        onClick={() => folderInputRef.current?.click()}
                        className="rounded-lg border border-zinc-200 bg-white px-3 py-1.5 text-[12px] font-medium text-zinc-800 shadow-2xs hover:bg-zinc-100 dark:border-zinc-700 dark:bg-zinc-900 dark:text-zinc-100 dark:hover:bg-zinc-800 cursor-pointer"
                      >
                        选择本地文件夹
                      </button>
                    </div>
                    <input
                      ref={fileInputRef}
                      type="file"
                      multiple
                      className="hidden"
                      onChange={(e) => {
                        queueIncomingFiles(e.target.files)
                        e.target.value = ""
                      }}
                    />
                    <input
                      ref={folderInputRef}
                      type="file"
                      multiple
                      {...({ webkitdirectory: "", directory: "" } as Record<string, string>)}
                      className="hidden"
                      onChange={(e) => {
                        queueIncomingFiles(e.target.files)
                        e.target.value = ""
                      }}
                    />
                  </div>

                  {uploadFiles.length > 0 && (
                    <div className="rounded-xl border border-zinc-200 bg-white p-2.5 dark:border-zinc-800 dark:bg-zinc-900">
                      <div className="mb-1.5 flex items-center justify-between text-[11.5px] text-zinc-600 dark:text-zinc-400">
                        <span>
                          已选 <strong>{uploadFiles.length}</strong> 个文件（{formatBytes(totalUploadBytes)}）
                        </span>
                        <button
                          type="button"
                          onClick={() => setUploadFiles([])}
                          className="flex items-center gap-1 text-red-500 hover:underline cursor-pointer"
                        >
                          <Trash2 className="h-3 w-3" />
                          清空
                        </button>
                      </div>
                      <div className="max-h-[104px] space-y-1 overflow-y-auto pr-1">
                        {uploadFiles.slice(0, 30).map((f) => (
                          <div
                            key={f.relativePath}
                            className="flex items-center justify-between rounded-md bg-zinc-100/70 px-2 py-1 text-[11.5px] dark:bg-zinc-800/70"
                          >
                            <span className="truncate font-mono text-zinc-800 dark:text-zinc-200">{f.relativePath}</span>
                            <span className="ml-2 shrink-0 text-[10.5px] text-zinc-400">
                              {formatBytes(f.size)}
                            </span>
                          </div>
                        ))}
                        {uploadFiles.length > 30 && (
                          <div className="px-2 py-0.5 text-[11px] text-zinc-400">
                            ... 以及其余 {uploadFiles.length - 30} 个文件
                          </div>
                        )}
                      </div>
                    </div>
                  )}

                  <div className="flex items-center justify-between gap-3">
                    <div className="flex flex-1 items-center gap-2">
                      <label className="shrink-0 text-[12px] text-zinc-600 dark:text-zinc-400">工作区名称</label>
                      <input
                        value={uploadName}
                        onChange={(e) => setUploadName(e.target.value)}
                        placeholder="例如 report-analysis"
                        className="h-8 flex-1 rounded-lg border border-zinc-200 bg-zinc-50/70 px-2.5 text-[12px] text-zinc-900 outline-none focus:border-blue-500 focus:bg-white dark:border-white/[0.09] dark:bg-[#111114] dark:text-zinc-100 dark:focus:border-blue-500/70 dark:focus:bg-[#141418]"
                      />
                    </div>
                    <div className="flex shrink-0 items-center gap-2 text-[12px] text-zinc-600 dark:text-zinc-400">
                      <Switch size="sm" checked={uploadExtractZip} onCheckedChange={setUploadExtractZip} />
                      <span>自动解压 .zip</span>
                    </div>
                  </div>
                </div>
              )}
            </div>
          ) : (
            /* SSH Remote Host Mode */
            <div className="space-y-4">
              {/* Auto-discovered ~/.ssh/config shortcuts */}
              {(sshPresets?.hosts?.length ?? 0) > 0 && (
                <div>
                  <div className="mb-1.5 text-[11px] font-medium text-zinc-400">
                    从 <code className="font-mono">~/.ssh/config</code> 发现的主机配置（点击快速填入）
                  </div>
                  <div className="flex flex-wrap gap-1.5">
                    {(sshPresets?.hosts ?? []).map((h) => (
                      <button
                        key={h.alias}
                        type="button"
                        onClick={() => {
                          setSshName(h.alias)
                          setSshHost(h.host)
                          setSshPort(String(h.port || 22))
                          if (h.username) setSshUser(h.username)
                          if (h.identityFile) setSshIdentityFile(h.identityFile)
                          setSshTestResult(null)
                        }}
                        className="flex items-center gap-1.5 rounded-lg border border-zinc-200 bg-zinc-50 px-2.5 py-1 text-[12px] text-zinc-800 hover:border-blue-500 hover:bg-blue-50/50 dark:hover:bg-blue-500/15 dark:border-zinc-800 dark:bg-zinc-900 dark:text-zinc-200 cursor-pointer"
                      >
                        <Server className="h-3 w-3 text-emerald-500" />
                        <span className="font-medium">{h.alias}</span>
                        <span className="font-mono text-[10.5px] text-zinc-400">
                          {h.username ? `${h.username}@` : ""}
                          {h.host}
                        </span>
                      </button>
                    ))}
                  </div>
                </div>
              )}

              <div className="space-y-3 rounded-xl border border-zinc-200/90 bg-zinc-50/60 p-4 dark:border-zinc-800 dark:bg-zinc-900/40">
                <div className="grid grid-cols-[1fr_110px] gap-3">
                  <div>
                    <label className="mb-1 block text-[12px] font-medium text-zinc-800 dark:text-zinc-200">
                      主机地址 (Host) <span className="text-red-500">*</span>
                    </label>
                    <input
                      autoFocus
                      value={sshHost}
                      onChange={(e) => setSshHost(e.target.value)}
                      placeholder="例如 192.168.1.50 或 gpu.company.com"
                      className="h-8.5 w-full rounded-lg border border-zinc-200 bg-white px-2.5 font-mono text-[12.5px] text-zinc-900 outline-none focus:border-blue-500 dark:border-zinc-700 dark:bg-zinc-950 dark:text-zinc-100"
                    />
                  </div>
                  <div>
                    <label className="mb-1 block text-[12px] font-medium text-zinc-800 dark:text-zinc-200">端口</label>
                    <input
                      value={sshPort}
                      onChange={(e) => setSshPort(e.target.value)}
                      placeholder="22"
                      className="h-8.5 w-full rounded-lg border border-zinc-200 bg-white px-2.5 font-mono text-[12.5px] text-zinc-900 outline-none focus:border-blue-500 dark:border-zinc-700 dark:bg-zinc-950 dark:text-zinc-100"
                    />
                  </div>
                </div>

                <div className="grid grid-cols-2 gap-3">
                  <div>
                    <label className="mb-1 block text-[12px] font-medium text-zinc-800 dark:text-zinc-200">
                      用户名 (Username) <span className="text-red-500">*</span>
                    </label>
                    <input
                      value={sshUser}
                      onChange={(e) => setSshUser(e.target.value)}
                      placeholder="例如 ubuntu / root"
                      className="h-8.5 w-full rounded-lg border border-zinc-200 bg-white px-2.5 font-mono text-[12.5px] text-zinc-900 outline-none focus:border-blue-500 dark:border-zinc-700 dark:bg-zinc-950 dark:text-zinc-100"
                    />
                  </div>
                  <div>
                    <label className="mb-1 block text-[12px] font-medium text-zinc-800 dark:text-zinc-200">
                      远程项目目录 (Remote Path)
                    </label>
                    <input
                      value={sshRemotePath}
                      onChange={(e) => setSshRemotePath(e.target.value)}
                      placeholder="/home/ubuntu/workspace"
                      className="h-8.5 w-full rounded-lg border border-zinc-200 bg-white px-2.5 font-mono text-[12.5px] text-zinc-900 outline-none focus:border-blue-500 dark:border-zinc-700 dark:bg-zinc-950 dark:text-zinc-100"
                    />
                  </div>
                </div>

                <div className="grid grid-cols-2 gap-3">
                  <div>
                    <label className="mb-1 block text-[12px] text-zinc-600 dark:text-zinc-400">工作区名称（可选）</label>
                    <input
                      value={sshName}
                      onChange={(e) => setSshName(e.target.value)}
                      placeholder="例如 prod-gpu-01"
                      className="h-8.5 w-full rounded-lg border border-zinc-200 bg-white px-2.5 text-[12px] text-zinc-900 outline-none focus:border-blue-500 dark:border-zinc-700 dark:bg-zinc-950 dark:text-zinc-100"
                    />
                  </div>
                  <div>
                    <label className="mb-1 block text-[12px] text-zinc-600 dark:text-zinc-400">认证方式</label>
                    <div className="flex h-8.5 items-center rounded-lg border border-zinc-200 bg-white p-0.5 text-[11.5px] dark:border-zinc-700 dark:bg-zinc-950">
                      <button
                        type="button"
                        onClick={() => setSshAuthType("key")}
                        className={`flex-1 rounded-md py-1 transition cursor-pointer ${
                          sshAuthType === "key"
                            ? "bg-blue-50 font-medium text-blue-600 dark:bg-blue-500/16 dark:text-blue-400"
                            : "text-zinc-500 dark:text-zinc-400"
                        }`}
                      >
                        密钥文件
                      </button>
                      <button
                        type="button"
                        onClick={() => setSshAuthType("password")}
                        className={`flex-1 rounded-md py-1 transition cursor-pointer ${
                          sshAuthType === "password"
                            ? "bg-blue-50 font-medium text-blue-600 dark:bg-blue-500/16 dark:text-blue-400"
                            : "text-zinc-500 dark:text-zinc-400"
                        }`}
                      >
                        密码登录
                      </button>
                      <button
                        type="button"
                        onClick={() => setSshAuthType("agent")}
                        className={`flex-1 rounded-md py-1 transition cursor-pointer ${
                          sshAuthType === "agent"
                            ? "bg-blue-50 font-medium text-blue-600 dark:bg-blue-500/16 dark:text-blue-400"
                            : "text-zinc-500 dark:text-zinc-400"
                        }`}
                      >
                        SSH Agent
                      </button>
                    </div>
                  </div>
                </div>

                {sshAuthType === "password" && (
                  <div className="space-y-2">
                    <div>
                      <label className="mb-1 flex items-center gap-1.5 text-[12px] font-medium text-zinc-800 dark:text-zinc-200">
                        <Lock className="h-3.5 w-3.5 text-zinc-400" />
                        <span>登录密码 (Password) <span className="text-red-500">*</span></span>
                      </label>
                      <div className="relative">
                        <input
                          type={sshShowPassword ? "text" : "password"}
                          value={sshPassword}
                          onChange={(e) => setSshPassword(e.target.value)}
                          placeholder="输入远程主机 SSH 登录密码"
                          autoComplete="new-password"
                          className="h-8.5 w-full rounded-lg border border-zinc-200 bg-white pr-9 pl-2.5 font-mono text-[12px] text-zinc-900 outline-none focus:border-blue-500 dark:border-zinc-700 dark:bg-zinc-950 dark:text-zinc-100"
                        />
                        <Tip content={sshShowPassword ? "隐藏密码" : "显示密码"}>
                          <button
                            type="button"
                            onClick={() => setSshShowPassword((v) => !v)}
                            className="absolute top-1/2 right-2 -translate-y-1/2 rounded p-1 text-zinc-400 hover:text-zinc-700 dark:hover:text-zinc-200 cursor-pointer"
                          >
                            {sshShowPassword ? <EyeOff className="h-3.5 w-3.5" /> : <Eye className="h-3.5 w-3.5" />}
                          </button>
                        </Tip>
                      </div>
                    </div>
                    <div className="flex items-center gap-2 text-[11.5px] text-zinc-500 dark:text-zinc-400">
                      <Switch size="sm" checked={sshSavePassword} onCheckedChange={setSshSavePassword} />
                      <span>保存凭据到本机工作区（通过 OpenSSH SSH_ASKPASS 免交互连接，绝不回传前端或写入日志）</span>
                    </div>
                  </div>
                )}

                {sshAuthType === "key" && (
                  <div>
                    <label className="mb-1 flex items-center gap-1.5 text-[12px] text-zinc-600 dark:text-zinc-400">
                      <KeyRound className="h-3.5 w-3.5" />
                      <span>私钥路径 (IdentityFile，可选)</span>
                    </label>
                    <input
                      value={sshIdentityFile}
                      onChange={(e) => setSshIdentityFile(e.target.value)}
                      placeholder="留空则使用本机默认 ~/.ssh/id_ed25519"
                      className="h-8.5 w-full rounded-lg border border-zinc-200 bg-white px-2.5 font-mono text-[12px] text-zinc-900 outline-none focus:border-blue-500 dark:border-zinc-700 dark:bg-zinc-950 dark:text-zinc-100"
                    />
                    {(sshPresets?.identityFiles?.length ?? 0) > 0 && (
                      <div className="mt-1.5 flex flex-wrap gap-1">
                        {(sshPresets?.identityFiles ?? []).map((k) => {
                          const base = k.split(/[\\/]/).pop() || k
                          return (
                            <button
                              key={k}
                              type="button"
                              onClick={() => setSshIdentityFile(k)}
                              className={`rounded-md border px-2 py-0.5 font-mono text-[10.5px] cursor-pointer ${
                                sshIdentityFile === k
                                  ? "border-blue-500 bg-blue-50 text-blue-600 dark:bg-blue-500/16 dark:text-blue-400"
                                  : "border-zinc-200 bg-white text-zinc-500 hover:text-zinc-900 dark:hover:text-zinc-100 dark:border-zinc-700 dark:bg-zinc-900 dark:text-zinc-400"
                              }`}
                            >
                              {base}
                            </button>
                          )
                        })}
                      </div>
                    )}
                  </div>
                )}

                {/* SSH Live Test Result */}
                {sshTestResult && (
                  <div
                    className={`flex items-start gap-2 rounded-lg border px-3 py-2 text-[12px] ${
                      sshTestResult.ok
                        ? "border-emerald-500/30 bg-emerald-500/10 text-emerald-700 dark:text-emerald-300"
                        : "border-red-500/30 bg-red-500/10 text-red-700 dark:text-red-300"
                    }`}
                  >
                    {sshTestResult.ok ? (
                      <CheckCircle2 className="mt-0.5 h-4 w-4 shrink-0" />
                    ) : (
                      <AlertCircle className="mt-0.5 h-4 w-4 shrink-0" />
                    )}
                    <div className="min-w-0 flex-1">
                      <div className="font-medium">
                        {sshTestResult.message}（{sshTestResult.latencyMs} ms）
                      </div>
                      {sshTestResult.remoteOs && (
                        <div className="mt-0.5 font-mono text-[11px] opacity-85">{sshTestResult.remoteOs}</div>
                      )}
                    </div>
                  </div>
                )}
              </div>
            </div>
          )}

          {/* Error Banner */}
          {error && (
            <div className="mt-3 flex items-start gap-2 rounded-xl border border-red-500/30 bg-red-500/10 px-3 py-2 text-[12px] text-red-600 dark:text-red-400">
              <AlertCircle className="mt-0.5 h-4 w-4 shrink-0" />
              <span className="leading-relaxed">{error}</span>
            </div>
          )}
        </div>

        {/* Footer */}
        <div className="flex items-center justify-between border-t border-zinc-200/80 bg-[#F7F8FA] px-5 py-3 dark:border-zinc-800 dark:bg-[#0C0C0E]">
          <div className="text-[11.5px] text-zinc-400">
            {primaryMode === "ssh" ? (
              <button
                type="button"
                disabled={sshTesting || busy}
                onClick={() => void handleTestSsh()}
                className="flex items-center gap-1.5 rounded-lg border border-zinc-200 bg-white px-3 py-1.5 text-[12px] font-medium text-zinc-800 hover:bg-zinc-100 disabled:opacity-50 dark:border-zinc-700 dark:bg-zinc-900 dark:text-zinc-200 dark:hover:bg-zinc-800 cursor-pointer"
              >
                {sshTesting ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Terminal className="h-3.5 w-3.5" />}
                <span>{sshTesting ? "正在测试连接..." : "测试 SSH 连接"}</span>
              </button>
            ) : (
              <span>工作区配置将持久化保存，重启后自动恢复</span>
            )}
          </div>
          <div className="flex items-center gap-2">
            <button
              type="button"
              disabled={busy}
              onClick={onClose}
              className="rounded-lg border border-zinc-200 bg-white px-3.5 py-1.5 text-[12.5px] font-medium text-zinc-600 hover:bg-zinc-100 dark:border-zinc-700 dark:bg-zinc-900 dark:text-zinc-300 dark:hover:bg-zinc-800 cursor-pointer"
            >
              取消
            </button>
            <button
              type="button"
              disabled={busy}
              onClick={handlePrimarySubmit}
              className="flex items-center gap-1.5 rounded-lg bg-blue-600 px-4 py-1.5 text-[12.5px] font-medium text-white shadow-2xs transition hover:bg-blue-700 disabled:opacity-60 cursor-pointer"
            >
              {busy && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
              <span>{primaryCtaLabel}</span>
            </button>
          </div>
        </div>
      </DialogContent>
    </Dialog>
  )
}

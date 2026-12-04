import React from "react"
import {
  ArrowUp,
  ChevronRight,
  Cloud,
  Folder,
  FolderOpen,
  FolderPlus,
  HardDrive,
  Loader2,
  RefreshCw,
} from "lucide-react"
import { useTranslation } from "react-i18next"
import { WorkspaceFolderListEditor } from "@/components/modals/WorkspaceFolderListEditor"
import { inferFolderDisplayName } from "@/lib/nativeDialog"
import type { FsBrowseResult, WorkspaceFolderItem } from "@/types"

const noop = () => {}

export interface LocalFolderWorkspaceSectionProps {
  nativeAvailable: boolean
  useManualBrowser: boolean
  onToggleManualBrowser: (useManual: boolean) => void
  pathInput: string
  onPathInputChange: (next: string) => void
  additionalFolders?: WorkspaceFolderItem[]
  onPickNativeAddFolder?: () => void
  onAddManualFolderPath?: (rawPath: string) => void
  onRemovePrimaryFolder?: () => void
  onRemoveAdditionalFolder?: (path: string) => void
  onToggleAdditionalWritable?: (path: string) => void
  onPromotePrimaryFolder?: (path: string) => void
  localDisplayName: string
  onLocalDisplayNameChange: (next: string) => void
  pickingNative: boolean
  busy: boolean
  onPickNativeFolder: () => void
  onSubmitNativePath: () => void
  browseData: FsBrowseResult | null
  browseLoading: boolean
  currentWorkspace?: string
  showNewFolder: boolean
  onToggleNewFolder: () => void
  newFolderName: string
  onNewFolderNameChange: (next: string) => void
  onLoadDirectory: (targetPath?: string) => void
  onCreateLocalFolder: () => void
}

export const LocalFolderWorkspaceSection: React.FC<LocalFolderWorkspaceSectionProps> = ({
  nativeAvailable,
  useManualBrowser,
  onToggleManualBrowser,
  pathInput,
  onPathInputChange,
  additionalFolders = [],
  onPickNativeAddFolder = noop,
  onAddManualFolderPath = noop,
  onRemovePrimaryFolder,
  onRemoveAdditionalFolder = noop,
  onToggleAdditionalWritable = noop,
  onPromotePrimaryFolder = noop,
  localDisplayName,
  onLocalDisplayNameChange,
  pickingNative,
  busy,
  onPickNativeFolder,
  onSubmitNativePath,
  browseData,
  browseLoading,
  currentWorkspace,
  showNewFolder,
  onToggleNewFolder,
  newFolderName,
  onNewFolderNameChange,
  onLoadDirectory,
  onCreateLocalFolder,
}) => {
  const { t } = useTranslation()
  const trimmedPath = pathInput.trim()
  const inferredName = inferFolderDisplayName(trimmedPath)
  const isCurrentActiveSelected = Boolean(currentWorkspace && trimmedPath && trimmedPath === currentWorkspace)

  if (nativeAvailable && !useManualBrowser) {
    return (
      <div className="space-y-3">
        {trimmedPath ? (
          <div className="space-y-1.5">
            <div className="flex items-center justify-between gap-2">
              <div className="flex items-center gap-2 text-[12px] font-medium text-zinc-700 dark:text-zinc-300">
                <span>{t("workspaceFolders.selectFoldersLabel", "源文件夹（可多选）")}</span>
                {isCurrentActiveSelected && (
                  <span className="shrink-0 rounded bg-emerald-500/15 px-1.5 py-0.5 text-[10px] font-medium text-emerald-700 dark:text-emerald-300">
                    当前
                  </span>
                )}
              </div>
              <button
                type="button"
                disabled={pickingNative || busy}
                onClick={onPickNativeFolder}
                className="inline-flex items-center gap-1 text-[11.5px] font-medium text-blue-600 transition hover:underline disabled:opacity-50 dark:text-blue-400 cursor-pointer"
              >
                {pickingNative ? (
                  <Loader2 className="h-3 w-3 animate-spin" />
                ) : (
                  <RefreshCw className="h-3 w-3" />
                )}
                <span>{pickingNative ? "正在选择..." : "重新选择..."}</span>
              </button>
            </div>
            <WorkspaceFolderListEditor
              primaryPath={trimmedPath}
              additionalFolders={additionalFolders}
              nativePickerAvailable={nativeAvailable}
              pickingFolder={pickingNative}
              disabled={busy}
              onPickNativeAddFolder={onPickNativeAddFolder}
              onAddManualFolderPath={onAddManualFolderPath}
              onRemovePrimary={onRemovePrimaryFolder}
              onRemoveAdditional={onRemoveAdditionalFolder}
              onToggleWritable={onToggleAdditionalWritable}
              onPromotePrimary={onPromotePrimaryFolder}
            />
            <p className="text-[11px] text-zinc-400 dark:text-zinc-500">
              {t("workspaceFolders.sourceFoldersHint", "主目录始终可读写；附加目录默认仅作只读参考，可按目录单独开启可写权限")}
            </p>
          </div>
        ) : (
          <div className="flex flex-col items-center justify-center rounded-xl border border-dashed border-zinc-300/90 bg-zinc-50/70 px-5 py-7 text-center dark:border-zinc-700 dark:bg-zinc-900/40">
            <div className="mb-3 flex h-11 w-11 items-center justify-center rounded-2xl bg-blue-500/10 text-blue-600 dark:bg-blue-500/15 dark:text-blue-400">
              <FolderOpen className="h-5 w-5" />
            </div>
            <div className="text-[13.5px] font-medium text-zinc-900 dark:text-zinc-100">
              选择本地项目文件夹
            </div>
            <div className="mt-1 max-w-[420px] text-[11.5px] leading-relaxed text-zinc-500 dark:text-zinc-400">
              直接调用系统原生目录选择器（Finder / 资源管理器），快速定位任意本机项目目录
            </div>
            <button
              type="button"
              disabled={pickingNative || busy}
              onClick={onPickNativeFolder}
              className="mt-4 flex h-9 items-center gap-1.5 rounded-lg bg-blue-600 px-4 text-[12.5px] font-medium text-white shadow-2xs transition hover:bg-blue-700 disabled:opacity-50 cursor-pointer"
            >
              {pickingNative ? (
                <Loader2 className="h-3.5 w-3.5 animate-spin" />
              ) : (
                <FolderOpen className="h-3.5 w-3.5" />
              )}
              <span>{pickingNative ? "正在打开系统选择器..." : "选择本地文件夹..."}</span>
            </button>
          </div>
        )}

        <div className="flex items-center gap-2">
          <label className="w-24 shrink-0 text-[12px] text-zinc-500 dark:text-zinc-400">项目路径</label>
          <input
            value={pathInput}
            onChange={(e) => onPathInputChange(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === "Enter" && trimmedPath && !busy && !pickingNative) {
                e.preventDefault()
                onSubmitNativePath()
              }
            }}
            placeholder="点击上方按钮选择，或直接粘贴本机绝对路径..."
            className="h-8 flex-1 rounded-lg border border-zinc-200 bg-zinc-50/70 px-2.5 font-mono text-[12px] text-zinc-900 outline-none focus:border-blue-500 focus:bg-white dark:border-white/[0.09] dark:bg-[#111114] dark:text-zinc-100 dark:focus:border-blue-500/70 dark:focus:bg-[#141418]"
          />
        </div>

        <div className="flex items-center gap-2">
          <label className="w-24 shrink-0 text-[12px] text-zinc-500 dark:text-zinc-400">显示名称（可选）</label>
          <input
            value={localDisplayName}
            onChange={(e) => onLocalDisplayNameChange(e.target.value)}
            placeholder={inferredName ? `留空则默认使用「${inferredName}」` : "留空则默认使用文件夹名称"}
            className="h-8 flex-1 rounded-lg border border-zinc-200 bg-zinc-50/70 px-2.5 text-[12px] text-zinc-900 outline-none focus:border-blue-500 focus:bg-white dark:border-white/[0.09] dark:bg-[#111114] dark:text-zinc-100 dark:focus:border-blue-500/70 dark:focus:bg-[#141418]"
          />
        </div>

        <div className="flex items-center justify-between pt-0.5 text-[11.5px] text-zinc-400">
          <span>需要直接在窗口内浏览或新建子文件夹？</span>
          <button
            type="button"
            disabled={pickingNative || busy}
            onClick={() => onToggleManualBrowser(true)}
            className="inline-flex items-center gap-0.5 font-medium text-zinc-500 transition hover:text-blue-600 disabled:opacity-50 dark:text-zinc-400 dark:hover:text-blue-400 cursor-pointer"
          >
            <span>改用内置目录浏览器</span>
            <ChevronRight className="h-3.5 w-3.5" />
          </button>
        </div>
      </div>
    )
  }

  return (
    <div className="space-y-3">
      {nativeAvailable && (
        <div className="flex items-center justify-between rounded-lg border border-zinc-200/80 bg-zinc-50/80 px-3 py-1.5 text-[11.5px] dark:border-zinc-800 dark:bg-zinc-900/60">
          <span className="text-zinc-500 dark:text-zinc-400">当前使用内置目录浏览器</span>
          <div className="flex items-center gap-3">
            <button
              type="button"
              disabled={pickingNative || busy}
              onClick={onPickNativeFolder}
              className="inline-flex items-center gap-1 font-medium text-blue-600 hover:underline disabled:opacity-50 dark:text-blue-400 cursor-pointer"
            >
              {pickingNative ? <Loader2 className="h-3 w-3 animate-spin" /> : <FolderOpen className="h-3 w-3" />}
              <span>{pickingNative ? "正在选择..." : "调用系统选择..."}</span>
            </button>
            <button
              type="button"
              disabled={pickingNative || busy}
              onClick={() => onToggleManualBrowser(false)}
              className="text-zinc-500 hover:text-zinc-900 disabled:opacity-50 dark:text-zinc-400 dark:hover:text-zinc-100 cursor-pointer"
            >
              返回原生选择
            </button>
          </div>
        </div>
      )}

      {/* Path Bar + Up + Mkdir */}
      <div className="flex items-center gap-1.5">
        <button
          type="button"
          disabled={!browseData?.parentPath || browseLoading}
          onClick={() => browseData?.parentPath && onLoadDirectory(browseData.parentPath)}
          className="flex h-8 w-8 shrink-0 items-center justify-center rounded-lg border border-zinc-200 bg-white text-zinc-600 hover:bg-zinc-100 disabled:opacity-40 dark:border-zinc-800 dark:bg-zinc-900 dark:text-zinc-300 dark:hover:bg-zinc-800 cursor-pointer"
          title="返回上一级目录"
        >
          <ArrowUp className="h-3.5 w-3.5" />
        </button>
        <input
          value={pathInput}
          onChange={(e) => onPathInputChange(e.target.value)}
          onKeyDown={(e) => {
            if (e.key === "Enter") {
              e.preventDefault()
              onLoadDirectory(pathInput)
            }
          }}
          placeholder="输入或选择本地项目文件夹路径..."
          className="h-8 flex-1 rounded-lg border border-zinc-200 bg-zinc-50 px-2.5 font-mono text-[12px] text-zinc-900 outline-none focus:border-blue-500 focus:bg-white dark:border-white/[0.09] dark:bg-[#111114] dark:text-zinc-100 dark:focus:border-blue-500/70 dark:focus:bg-[#141418]"
        />
        <button
          type="button"
          onClick={() => onLoadDirectory(pathInput)}
          className="h-8 rounded-lg border border-zinc-200 bg-white px-2.5 text-[12px] font-medium text-zinc-700 hover:bg-zinc-100 dark:border-zinc-800 dark:bg-zinc-900 dark:text-zinc-300 dark:hover:bg-zinc-800 cursor-pointer"
        >
          前往
        </button>
        <button
          type="button"
          onClick={onToggleNewFolder}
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
            onChange={(e) => onNewFolderNameChange(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === "Enter") onCreateLocalFolder()
              if (e.key === "Escape") onToggleNewFolder()
            }}
            placeholder="新文件夹名称（例如 my-project）"
            className="h-7 flex-1 rounded-md border border-zinc-200 bg-white px-2 text-[12px] text-zinc-900 outline-none focus:border-blue-500 dark:border-zinc-700 dark:bg-zinc-950 dark:text-zinc-100"
          />
          <button
            type="button"
            onClick={onCreateLocalFolder}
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
                onClick={() => onLoadDirectory(sc.path)}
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
                    onClick={() => onLoadDirectory(rt)}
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
                    onClick={() => onLoadDirectory(d.path)}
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

      {(trimmedPath || additionalFolders.length > 0) && (
        <div className="space-y-1.5">
          <div className="text-[12px] font-medium text-zinc-700 dark:text-zinc-300">
            {t("workspaceFolders.selectFoldersLabel")}
          </div>
          <WorkspaceFolderListEditor
            primaryPath={trimmedPath || browseData?.currentPath || ""}
            additionalFolders={additionalFolders}
            nativePickerAvailable={nativeAvailable}
            pickingFolder={pickingNative}
            disabled={busy}
            onPickNativeAddFolder={onPickNativeAddFolder}
            onAddManualFolderPath={onAddManualFolderPath}
            onRemovePrimary={onRemovePrimaryFolder}
            onRemoveAdditional={onRemoveAdditionalFolder}
            onToggleWritable={onToggleAdditionalWritable}
            onPromotePrimary={onPromotePrimaryFolder}
          />
        </div>
      )}

      <div className="flex items-center gap-2">
        <label className="w-24 shrink-0 text-[12px] text-zinc-500 dark:text-zinc-400">显示名称（可选）</label>
        <input
          value={localDisplayName}
          onChange={(e) => onLocalDisplayNameChange(e.target.value)}
          placeholder="留空则默认使用文件夹名称"
          className="h-8 flex-1 rounded-lg border border-zinc-200 bg-zinc-50/70 px-2.5 text-[12px] text-zinc-900 outline-none focus:border-blue-500 focus:bg-white dark:border-white/[0.09] dark:bg-[#111114] dark:text-zinc-100 dark:focus:border-blue-500/70 dark:focus:bg-[#141418]"
        />
      </div>
    </div>
  )
}

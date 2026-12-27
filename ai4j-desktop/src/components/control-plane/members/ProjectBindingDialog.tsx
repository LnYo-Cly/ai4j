import { AlertTriangle, Check, FolderGit2, Loader2, RefreshCw, ShieldCheck } from "lucide-react"
import { useEffect, useLayoutEffect, useRef, useState } from "react"
import { useTranslation } from "react-i18next"
import { CenterApiError, type ProjectBindingSpec } from "@/api/centerTypes"
import type { HttpTransport } from "@/api/http"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog"
import { Input } from "@/components/ui/input"
import {
  createProjectBindingEntry,
  LOCAL_LEDGER_CHOICES,
  parseLocalLedgerChoiceError,
  type LocalLedgerChoiceRequiredPayload,
  type LocalLedgerResolution,
  type ProjectBindingEntry,
} from "@/lib/centerIsolation"
import { cn } from "@/lib/utils"

export interface BindProjectRequest {
  centerId: string
  centerName?: string
  centerUrl?: string
  tenantId: string
  projectId: string
  workspacePath: string
  localLedgerResolution?: LocalLedgerResolution
  alternateWorkspacePath?: string
  spec?: ProjectBindingSpec | null
}

export interface BindProjectResult {
  bound: boolean
  localLedgerPreserved?: boolean
  migrationPlanned?: boolean
  resolution?: LocalLedgerResolution
  binding?: ProjectBindingEntry | null
}

export interface ProjectBindingDialogProps {
  open: boolean
  onOpenChange: (open: boolean) => void
  centerId: string
  centerName?: string
  centerUrl?: string
  tenantId?: string
  defaultProjectId?: string
  defaultWorkspacePath?: string
  initialSpec?: ProjectBindingSpec | null
  initialConflict?: LocalLedgerChoiceRequiredPayload | null
  onListAuthorizedProjects?: () => Promise<ProjectBindingSpec[]>
  onFetchBindingSpec: (projectId: string) => Promise<ProjectBindingSpec>
  daemonClient?: HttpTransport
  onBindProject?: (req: BindProjectRequest) => Promise<BindProjectResult>
  onBound?: (entry: ProjectBindingEntry | null, result: BindProjectResult) => void
  onToast?: (msg: string) => void
}

const CHOICE_LABEL_KEYS: Record<LocalLedgerResolution, string> = {
  KEEP_PERSONAL: "centerW08.binding.choiceKeepPersonal",
  PICK_ANOTHER_DIR: "centerW08.binding.choicePickAnotherDir",
  MIGRATE_PLANNED: "centerW08.binding.choiceMigratePlanned",
}

export function ProjectBindingDialog(props: ProjectBindingDialogProps) {
  if (!props.open) return null
  const scope = JSON.stringify([props.centerId, props.centerUrl, props.tenantId])
  return <ProjectBindingForm key={scope} {...props} />
}

function ProjectBindingForm({
  open,
  onOpenChange,
  centerId,
  centerName,
  centerUrl,
  tenantId = "default",
  defaultProjectId = "",
  defaultWorkspacePath = "",
  initialSpec = null,
  initialConflict = null,
  onListAuthorizedProjects,
  onFetchBindingSpec,
  daemonClient,
  onBindProject,
  onBound,
  onToast,
}: ProjectBindingDialogProps) {
  const { t } = useTranslation()
  const [projectId, setProjectId] = useState(defaultProjectId)
  const [workspacePath, setWorkspacePath] = useState(defaultWorkspacePath)
  const [spec, setSpec] = useState<ProjectBindingSpec | null>(initialSpec)
  const [authorizedProjects, setAuthorizedProjects] = useState<ProjectBindingSpec[]>([])
  const [loadingProjects, setLoadingProjects] = useState(false)
  const [projectsLoaded, setProjectsLoaded] = useState(false)
  const [fetchingSpec, setFetchingSpec] = useState(false)
  const [submitting, setSubmitting] = useState(false)
  const [conflict, setConflict] = useState<LocalLedgerChoiceRequiredPayload | null>(initialConflict)
  const [resolution, setResolution] = useState<LocalLedgerResolution>("KEEP_PERSONAL")
  const [alternateDir, setAlternateDir] = useState("")
  const [errorMsg, setErrorMsg] = useState<string | null>(null)

  const [listError, setListError] = useState<string | null>(null)
  const [refresh, setRefresh] = useState(0)
  const current = useRef(false)
  const listProjects = useRef(onListAuthorizedProjects)
  useLayoutEffect(() => { listProjects.current = onListAuthorizedProjects }, [onListAuthorizedProjects])
  useLayoutEffect(() => {
    current.current = true
    return () => { current.current = false }
  }, [])

  useEffect(() => {
    if (!listProjects.current) return
    let cancelled = false
    setLoadingProjects(true)
    setListError(null)
    listProjects.current().then((list) => {
      if (cancelled) return
      if (!Array.isArray(list)) throw new Error()
      setAuthorizedProjects(list.filter((item) => item.tenantId === tenantId && item.memberStatus === "ACTIVE"))
      setProjectsLoaded(true)
    }).catch((err) => {
      if (cancelled) return
      setAuthorizedProjects([])
      setProjectsLoaded(false)
      setListError(err instanceof CenterApiError && err.status === 401 ? "signInRequired" : "listFailed")
    }).finally(() => { if (!cancelled) setLoadingProjects(false) })
    return () => { cancelled = true }
  }, [refresh, tenantId])

  const selectProject = (id: string, preview: ProjectBindingSpec | null = null) => {
    setProjectId(id)
    setSpec(preview)
    setConflict(null)
    setErrorMsg(null)
  }

  const verifyProject = async (pid: string) => {
    const loaded = await onFetchBindingSpec(pid)
    if (loaded?.projectId !== pid || loaded.tenantId !== tenantId || loaded.memberStatus !== "ACTIVE") {
      throw new Error(t("centerW08.binding.accessDenied"))
    }
    return loaded
  }

  const describeError = (err: unknown) => {
    if (err instanceof CenterApiError && err.status === 401) return t("centerW08.binding.signInRequired")
    if (err instanceof CenterApiError && err.status === 403) return t("centerW08.binding.accessDenied")
    return err instanceof Error ? err.message : String(err)
  }

  const handleFetchSpec = async () => {
    const pid = projectId.trim()
    if (!pid || fetchingSpec || submitting) return
    setFetchingSpec(true)
    setErrorMsg(null)
    setSpec(null)
    try {
      setSpec(await verifyProject(pid))
    } catch (err) {
      setErrorMsg(describeError(err))
    } finally {
      setFetchingSpec(false)
    }
  }

  const bindLocally = async (req: BindProjectRequest): Promise<BindProjectResult> => {
    if (!daemonClient?.request) throw new Error(t("centerW08.binding.localFailed"))
    const { spec: verified, ...target } = req
    const raw = await daemonClient.request<BindProjectResult>("POST", "/harness/center/bindings/bind", {
      ...target, allowedRepoRemotes: verified?.allowedRepoRemotes, repoFingerprint: verified?.repoFingerprint,
    })
    return {
      bound: raw?.bound === true, localLedgerPreserved: raw?.localLedgerPreserved,
      migrationPlanned: raw?.migrationPlanned, resolution: raw?.resolution ?? req.localLedgerResolution,
    }
  }

  const handleSubmit = async () => {
    const pid = projectId.trim()
    const ws = workspacePath.trim()
    if (!pid || !ws || submitting || fetchingSpec) return
    if (conflict && resolution === "PICK_ANOTHER_DIR" && !alternateDir.trim()) {
      setErrorMsg(t("centerW08.binding.alternateDirPlaceholder"))
      return
    }
    setSubmitting(true)
    setErrorMsg(null)
    try {
      // A Hub may advertise the same server ID as another profile. Local routing uses the selected profile ID.
      const verified = await verifyProject(pid)
      if (!current.current) return
      setSpec(verified)
      const request: BindProjectRequest = {
        centerId, centerName, centerUrl, tenantId, projectId: pid, workspacePath: ws,
        localLedgerResolution: conflict ? resolution : undefined,
        alternateWorkspacePath: conflict && resolution === "PICK_ANOTHER_DIR" ? alternateDir.trim() : undefined,
        spec: verified,
      }
      const res = await (onBindProject ?? bindLocally)(request)
      if (!current.current) return
      if (!res.bound && !(res.resolution === "KEEP_PERSONAL" && res.localLedgerPreserved)) {
        throw new Error(t("centerW08.binding.localFailed"))
      }
      const entry = res.binding ?? (res.bound ? createProjectBindingEntry({
        ...request, workspacePath: request.alternateWorkspacePath ?? ws,
        localLedgerResolution: res.resolution, migrationStatus: res.migrationPlanned ? "PLANNED" : undefined,
      }) : null)
      if (res.resolution === "KEEP_PERSONAL") {
        onToast?.(t("centerW08.binding.keptPersonalToast"))
      } else if (res.migrationPlanned) {
        onToast?.(t("centerW08.binding.migratingToast"))
      } else if (res.bound) {
        onToast?.(t("centerW08.binding.boundToast", { center: centerName || centerId, project: pid }))
      }
      onBound?.(entry, { ...res, binding: entry })
      onOpenChange(false)
    } catch (err) {
      const parsed = parseLocalLedgerChoiceError(err)
      if (parsed) {
        setConflict(parsed)
        setResolution("KEEP_PERSONAL")
        setErrorMsg(null)
      } else {
        setSpec(null)
        setErrorMsg(describeError(err))
      }
    } finally {
      setSubmitting(false)
    }
  }

  const choices = conflict?.choices?.length ? conflict.choices : LOCAL_LEDGER_CHOICES

  return (
    <Dialog open={open} onOpenChange={(next) => { if (!submitting) onOpenChange(next) }}>
      <DialogContent data-testid="project-binding-dialog" className="max-w-lg">
        <DialogHeader>
          <div className="flex items-center gap-2">
            <FolderGit2 className="h-4 w-4 shrink-0 text-[var(--ai4j-text-muted)]" aria-hidden="true" />
            <DialogTitle>{t("centerW08.binding.dialogTitle")}</DialogTitle>
          </div>
          <DialogDescription className="sr-only">{t("centerW08.binding.dialogTitle")}</DialogDescription>
        </DialogHeader>

        <div className="mt-3 flex flex-col gap-3">
          {onListAuthorizedProjects && (
            <div data-testid="project-binding-authorized-list" className="flex flex-col gap-1.5">
              <div className="flex items-center justify-between gap-2">
                <span className="text-xs font-medium text-[var(--ai4j-text-secondary)]">
                  {t("centerW08.binding.authorizedProjectsLabel")}
                </span>
                <Button
                  size="sm"
                  variant="ghost"
                  data-testid="project-binding-refresh-projects"
                  disabled={loadingProjects || fetchingSpec || submitting}
                  onClick={() => { setSpec(null); setRefresh((value) => value + 1) }}
                  className="h-6 px-2 text-xs"
                >
                  <RefreshCw className={cn("h-3 w-3", loadingProjects && "animate-spin")} aria-hidden="true" />
                  <span>{t("centerW08.binding.refreshProjectsBtn")}</span>
                </Button>
              </div>
              {listError ? (
                <div role="alert" data-testid="project-binding-list-error" className="text-xs text-[var(--ai4j-danger)]">
                  {t(`centerW08.binding.${listError}`)}
                </div>
              ) : loadingProjects ? (
                <div className="flex items-center gap-1.5 rounded-[var(--ai4j-radius-sm)] border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-2.5 py-2 text-xs text-[var(--ai4j-text-muted)]">
                  <Loader2 className="h-3.5 w-3.5 animate-spin" aria-hidden="true" />
                  <span>{t("centerW08.binding.loadingProjects")}</span>
                </div>
              ) : authorizedProjects.length > 0 ? (
                <div className="flex max-h-36 flex-col gap-1 overflow-y-auto rounded-[var(--ai4j-radius-md)] border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-1.5">
                  {authorizedProjects.map((item) => {
                    const selected = projectId.trim() === item.projectId
                    return (
                      <button
                        key={item.projectId}
                        type="button"
                        data-testid={`project-binding-authorized-item-${item.projectId}`}
                        disabled={submitting || fetchingSpec}
                        onClick={() => selectProject(item.projectId, item)}
                        className={cn(
                          "flex items-center justify-between gap-2 rounded-[var(--ai4j-radius-sm)] border px-2.5 py-1.5 text-left text-xs transition-colors",
                          selected
                            ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-surface-elevated)] text-[var(--ai4j-text-primary)]"
                            : "border-transparent bg-transparent text-[var(--ai4j-text-secondary)] hover:bg-[var(--ai4j-surface-0)]",
                        )}
                      >
                        <span className="flex min-w-0 items-center gap-1.5">
                          <span className="truncate font-mono font-medium">{item.projectId}</span>
                          {item.memberRole && <Badge variant="outline">{item.memberRole}</Badge>}
                        </span>
                        <span className="flex shrink-0 items-center gap-1.5">
                          {item.deviceBound && (
                            <Badge variant="emerald">
                              {t("centerW08.binding.specDeviceBound", { count: item.boundDeviceIds?.length ?? 0 })}
                            </Badge>
                          )}
                          {selected && <Check className="h-3.5 w-3.5 text-[var(--ai4j-accent)]" aria-hidden="true" />}
                        </span>
                      </button>
                    )
                  })}
                </div>
              ) : projectsLoaded ? (
                <div
                  data-testid="project-binding-authorized-empty"
                  className="rounded-[var(--ai4j-radius-sm)] border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] px-2.5 py-2 text-xs text-[var(--ai4j-text-muted)]"
                >
                  {t("centerW08.binding.noAuthorizedProjects")}
                </div>
              ) : null}
            </div>
          )}

          <div className="flex flex-col gap-1">
            <label htmlFor="w08-bind-project-id" className="text-[12px] font-medium text-[var(--ai4j-text-secondary)]">
              {t("centerW08.binding.projectIdLabel")}
            </label>
            <div className="flex items-center gap-2">
              <Input
                id="w08-bind-project-id"
                data-testid="project-binding-project-id"
                value={projectId}
                disabled={submitting || fetchingSpec}
                onChange={(e) => selectProject(e.target.value)}
                placeholder={t("centerW08.binding.projectIdPlaceholder")}
                className="h-8 flex-1 font-mono text-[12px]"
              />
              <Button
                size="sm"
                variant="outline"
                data-testid="project-binding-fetch-spec"
                disabled={!projectId.trim() || fetchingSpec || submitting}
                onClick={() => void handleFetchSpec()}
              >
                {fetchingSpec && <Loader2 className="h-3.5 w-3.5 animate-spin" aria-hidden="true" />}
                <span>{fetchingSpec ? t("centerW08.binding.fetchingSpec") : t("centerW08.binding.fetchSpecBtn")}</span>
              </Button>
            </div>
          </div>

          <div className="flex flex-col gap-1">
            <label htmlFor="w08-bind-workspace-path" className="text-[12px] font-medium text-[var(--ai4j-text-secondary)]">
              {t("centerW08.binding.workspacePathLabel")}
            </label>
            <Input
              id="w08-bind-workspace-path"
              data-testid="project-binding-workspace-path"
              disabled={submitting}
              value={workspacePath}
              onChange={(e) => {
                setWorkspacePath(e.target.value)
                if (conflict) setConflict(null)
              }}
              placeholder={t("centerW08.binding.workspacePathPlaceholder")}
              className="h-8 font-mono text-[12px]"
            />
          </div>

          {spec && (
            <div
              data-testid="project-binding-spec-preview"
              className="grid grid-cols-2 gap-2 rounded-[var(--ai4j-radius-md)] border border-[var(--ai4j-border-subtle)] bg-[var(--ai4j-surface-1)] p-3 text-[12px]"
            >
              <div>
                <div className="text-[var(--ai4j-text-dim)]">{t("centerW08.binding.specCenter")}</div>
                <div className="font-mono font-medium text-[var(--ai4j-text-primary)]">{spec.centerId}</div>
              </div>
              <div>
                <div className="text-[var(--ai4j-text-dim)]">{t("centerW08.binding.specTenant")}</div>
                <div className="font-mono font-medium text-[var(--ai4j-text-primary)]">{spec.tenantId}</div>
              </div>
              <div>
                <div className="text-[var(--ai4j-text-dim)]">{t("centerW08.binding.specProject")}</div>
                <div className="font-mono font-medium text-[var(--ai4j-text-primary)]">{spec.projectId}</div>
              </div>
              <div>
                <div className="text-[var(--ai4j-text-dim)]">{t("centerW08.binding.specRole")}</div>
                <div className="font-medium text-[var(--ai4j-text-primary)]">{spec.memberRole || "-"}</div>
              </div>
              <div className="col-span-2 flex flex-wrap items-center gap-1.5 pt-1">
                <Badge variant={spec.deviceBound ? "emerald" : "outline"}>
                  {spec.deviceBound
                    ? t("centerW08.binding.specDeviceBound", { count: spec.boundDeviceIds?.length ?? 0 })
                    : t("centerW08.binding.specDeviceUnbound")}
                </Badge>
                {spec.privateSessionsIsolated !== false && (
                  <Badge variant="outline">
                    <ShieldCheck className="h-3 w-3" aria-hidden="true" />
                    <span>{t("centerW08.binding.specIsolated")}</span>
                  </Badge>
                )}
              </div>
              {(spec.allowedRepoRemotes?.length ?? 0) > 0 && (
                <div className="col-span-2 truncate font-mono text-[12px] text-[var(--ai4j-text-muted)]">
                  {t("centerW08.binding.specRemotes")}: {spec.allowedRepoRemotes.join(", ")}
                </div>
              )}
            </div>
          )}

          {conflict && (
            <fieldset
              disabled={submitting}
              data-testid="project-binding-local-ledger-conflict"
              className="flex flex-col gap-2 rounded-[var(--ai4j-radius-md)] border border-[var(--ai4j-warning-border)] bg-[var(--ai4j-warning-soft)] p-3"
            >
              <legend className="sr-only">{t("centerW08.binding.conflictTitle")}</legend>
              <div className="flex items-start gap-2 text-[12px] text-[var(--ai4j-warning)]">
                <AlertTriangle className="mt-0.5 h-4 w-4 shrink-0" aria-hidden="true" />
                <div>
                  <div className="font-semibold">{t("centerW08.binding.conflictTitle")}</div>
                  <p className="mt-0.5 leading-relaxed">{t("centerW08.binding.conflictBody")}</p>
                </div>
              </div>
              <div className="flex flex-col gap-1.5">
                {choices.map((choice) => {
                  const selected = resolution === choice
                  return (
                    <label
                      key={choice}
                      data-testid={`project-binding-choice-${choice}`}
                      className={cn(
                        "flex cursor-pointer items-center gap-2 rounded-[var(--ai4j-radius-sm)] border px-2.5 py-2 text-[12px] transition-colors",
                        selected
                          ? "border-[var(--ai4j-accent)] bg-[var(--ai4j-surface-elevated)] font-medium text-[var(--ai4j-text-primary)]"
                          : "border-[var(--ai4j-border-default)] bg-[var(--ai4j-surface-0)] text-[var(--ai4j-text-secondary)]",
                      )}
                    >
                      <input
                        type="radio"
                        name="localLedgerResolution"
                        value={choice}
                        checked={selected}
                        onChange={() => setResolution(choice)}
                      />
                      <span>{t(CHOICE_LABEL_KEYS[choice])}</span>
                    </label>
                  )
                })}
              </div>
              {resolution === "PICK_ANOTHER_DIR" && (
                <Input
                  data-testid="project-binding-alternate-dir"
                  value={alternateDir}
                  onChange={(e) => setAlternateDir(e.target.value)}
                  placeholder={t("centerW08.binding.alternateDirPlaceholder")}
                  className="h-8 bg-[var(--ai4j-surface-elevated)] font-mono text-[12px]"
                />
              )}
            </fieldset>
          )}

          {errorMsg && (
            <div
              role="alert"
              data-testid="project-binding-error"
              className="rounded-[var(--ai4j-radius-sm)] border border-[var(--ai4j-danger-border)] bg-[var(--ai4j-danger-soft)] px-3 py-2 text-[12px] text-[var(--ai4j-danger)]"
            >
              {errorMsg}
            </div>
          )}
        </div>

        <DialogFooter>
          <Button size="sm" variant="outline" disabled={submitting} onClick={() => onOpenChange(false)}>
            {t("common.cancel")}
          </Button>
          <Button
            size="sm"
            variant="primary"
            data-testid="project-binding-submit"
            disabled={!projectId.trim() || !workspacePath.trim() || submitting || fetchingSpec}
            onClick={() => void handleSubmit()}
          >
            {submitting && <Loader2 className="h-3.5 w-3.5 animate-spin" aria-hidden="true" />}
            <span>{submitting ? t("centerW08.binding.submitting") : t("centerW08.binding.submitBtn")}</span>
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  )
}

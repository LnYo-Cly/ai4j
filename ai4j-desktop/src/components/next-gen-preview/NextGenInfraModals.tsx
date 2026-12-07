import { useEffect, useState } from "react"
import { useTranslation } from "react-i18next"
import type { DesktopDaemonClient } from "@/api/client"
import { AcpPresetPicker } from "@/components/control-plane/AcpPresetPicker"
import { Button } from "@/components/ui/button"
import { Dialog, DialogContent, DialogHeader, DialogTitle } from "@/components/ui/dialog"
import { Input } from "@/components/ui/input"
import { SegmentedControl } from "@/components/ui/segmented-control"
import type { HarnessOverview } from "@/types"

export interface RuntimePrefill {
  runtimeType?: "ai4j-sdk" | "acp" | "a2a"
  name?: string
  command?: string
  args?: string
}

interface NextGenInfraModalsProps {
  modal: "runtime" | "node" | null
  prefill: RuntimePrefill | null
  client: DesktopDaemonClient
  overview: HarnessOverview | null
  busyAction: string | null
  runAction: (key: string, fn: () => Promise<void>, successMsg?: string) => Promise<void>
  onClose: () => void
}

export function NextGenInfraModals({
  modal,
  prefill,
  client,
  overview,
  busyAction,
  runAction,
  onClose,
}: NextGenInfraModalsProps) {
  const { t } = useTranslation()
  const [rtType, setRtType] = useState<"ai4j-sdk" | "acp" | "a2a">("acp")
  const [rtName, setRtName] = useState("")
  const [rtCommand, setRtCommand] = useState("opencode")
  const [rtArgs, setRtArgs] = useState("acp")
  const [rtBaseUrl, setRtBaseUrl] = useState("http://127.0.0.1:8090")
  const [rtToken, setRtToken] = useState("")
  const [rtModel, setRtModel] = useState("")
  const [rtApiKey, setRtApiKey] = useState("")

  const [nodeKind, setNodeKind] = useState<"remote" | "edge">("remote")
  const [nodeName, setNodeName] = useState("")
  const [nodeUrl, setNodeUrl] = useState("")
  const [nodeToken, setNodeToken] = useState("")
  const [edgeNodeId, setEdgeNodeId] = useState("")
  const [edgeTags, setEdgeTags] = useState("ops, gpu")

  useEffect(() => {
    if (modal !== "runtime" || !prefill) return
    if (prefill.runtimeType) setRtType(prefill.runtimeType)
    if (prefill.name !== undefined) setRtName(prefill.name)
    if (prefill.command !== undefined) setRtCommand(prefill.command)
    if (prefill.args !== undefined) setRtArgs(prefill.args)
  }, [modal, prefill])

  const acpPresets = overview?.acpPresets ?? []

  return (
    <Dialog open={modal !== null} onOpenChange={(open) => !open && onClose()}>
      <DialogContent className="max-w-md">
        <DialogHeader>
          <DialogTitle>
            {modal === "runtime"
              ? t("harness.modals.addRuntimeTitle")
              : t("harness.modals.addNodeTitle")}
          </DialogTitle>
        </DialogHeader>

        {modal === "runtime" && (
          <div className="mt-4 space-y-3">
            <SegmentedControl<"acp" | "a2a" | "ai4j-sdk">
              value={rtType}
              onValueChange={setRtType}
              fullWidth
              options={[
                { value: "acp", label: "acp" },
                { value: "a2a", label: "a2a" },
                { value: "ai4j-sdk", label: "ai4j-sdk" },
              ]}
              className="font-mono"
            />
            {rtType === "acp" && acpPresets.length > 0 && (
              <AcpPresetPicker
                presets={acpPresets}
                detectedInstallations={overview?.detectedInstallations}
                currentCommand={rtCommand}
                onPick={(p) => {
                  setRtName(p.name)
                  setRtCommand(p.command)
                  setRtArgs(p.args)
                }}
              />
            )}
            <Input
              value={rtName}
              onChange={(e) => setRtName(e.target.value)}
              placeholder={t("harness.modals.instanceNamePlaceholder")}
            />
            {rtType === "acp" && (
              <div className="grid grid-cols-2 gap-2">
                <Input
                  value={rtCommand}
                  onChange={(e) => setRtCommand(e.target.value)}
                  placeholder="command"
                  className="font-mono text-[12px]"
                />
                <Input
                  value={rtArgs}
                  onChange={(e) => setRtArgs(e.target.value)}
                  placeholder="args"
                  className="font-mono text-[12px]"
                />
              </div>
            )}
            {rtType === "a2a" && (
              <>
                <Input
                  value={rtBaseUrl}
                  onChange={(e) => setRtBaseUrl(e.target.value)}
                  placeholder="http://127.0.0.1:8090"
                  className="font-mono text-[12px]"
                />
                <Input
                  type="password"
                  value={rtToken}
                  onChange={(e) => setRtToken(e.target.value)}
                  placeholder={t("harness.modals.authTokenPlaceholder")}
                />
              </>
            )}
            {rtType === "ai4j-sdk" && (
              <>
                <Input
                  value={rtModel}
                  onChange={(e) => setRtModel(e.target.value)}
                  placeholder="model (optional)"
                  className="font-mono text-[12px]"
                />
                <Input
                  type="password"
                  value={rtApiKey}
                  onChange={(e) => setRtApiKey(e.target.value)}
                  placeholder="API Key (optional)"
                />
              </>
            )}
            <div className="flex justify-end gap-2 pt-2">
              <Button size="sm" variant="ghost" onClick={onClose}>
                {t("common.cancel")}
              </Button>
              <Button
                size="sm"
                variant="primary"
                disabled={busyAction === "create-rt" || !rtName.trim()}
                onClick={() =>
                  void runAction(
                    "create-rt",
                    async () => {
                      await client.createRuntimeInstance({
                        name: rtName.trim(),
                        runtimeType: rtType,
                        command: rtType === "acp" ? rtCommand.trim() : undefined,
                        args:
                          rtType === "acp"
                            ? rtArgs.trim().split(/\s+/).filter(Boolean)
                            : undefined,
                        baseUrl: rtType === "a2a" ? rtBaseUrl.trim() : undefined,
                        token: rtType === "a2a" ? rtToken.trim() || undefined : undefined,
                        model: rtType === "ai4j-sdk" ? rtModel.trim() || undefined : undefined,
                        apiKey: rtType === "ai4j-sdk" ? rtApiKey.trim() || undefined : undefined,
                      })
                      setRtName("")
                      setRtApiKey("")
                      onClose()
                    },
                    t("harness.modals.addedRuntimeToast"),
                  )
                }
              >
                {t("harness.modals.addAndProbe")}
              </Button>
            </div>
          </div>
        )}

        {modal === "node" && (
          <div className="mt-4 space-y-3">
            <SegmentedControl<"remote" | "edge">
              value={nodeKind}
              onValueChange={setNodeKind}
              fullWidth
              options={[
                { value: "remote", label: t("harness.modals.remoteDaemon") },
                { value: "edge", label: t("harness.modals.edgeNode") },
              ]}
            />
            {nodeKind === "remote" ? (
              <>
                <Input
                  value={nodeName}
                  onChange={(e) => setNodeName(e.target.value)}
                  placeholder={t("harness.modals.nodeNamePlaceholder")}
                />
                <Input
                  value={nodeUrl}
                  onChange={(e) => setNodeUrl(e.target.value)}
                  placeholder="http://host:port"
                  className="font-mono text-[12px]"
                />
                <Input
                  type="password"
                  value={nodeToken}
                  onChange={(e) => setNodeToken(e.target.value)}
                  placeholder={t("harness.modals.authTokenPlaceholder")}
                />
              </>
            ) : (
              <>
                <Input
                  value={edgeNodeId}
                  onChange={(e) => setEdgeNodeId(e.target.value)}
                  placeholder={t("harness.modals.edgeIdPlaceholder")}
                  className="font-mono text-[12px]"
                />
                <Input
                  value={edgeTags}
                  onChange={(e) => setEdgeTags(e.target.value)}
                  placeholder={t("harness.modals.edgeTagsPlaceholder")}
                  className="font-mono text-[12px]"
                />
              </>
            )}
            <div className="flex justify-end gap-2 pt-2">
              <Button size="sm" variant="ghost" onClick={onClose}>
                {t("common.cancel")}
              </Button>
              <Button
                size="sm"
                variant="primary"
                disabled={
                  busyAction === "add-node" ||
                  (nodeKind === "remote" ? !nodeName.trim() || !nodeUrl.trim() : !edgeNodeId.trim())
                }
                onClick={() =>
                  void runAction(
                    "add-node",
                    async () => {
                      if (nodeKind === "remote") {
                        await client.addRemoteNode({
                          name: nodeName.trim(),
                          baseUrl: nodeUrl.trim(),
                          token: nodeToken.trim() || undefined,
                        })
                        setNodeName("")
                        setNodeUrl("")
                        setNodeToken("")
                      } else {
                        await client.joinFleetEdge({
                          nodeId: edgeNodeId.trim(),
                          displayName: edgeNodeId.trim(),
                          tags: edgeTags.split(/[,，\s]+/).filter(Boolean),
                        })
                        setEdgeNodeId("")
                      }
                      onClose()
                    },
                    t("harness.modals.connectedNodeToast"),
                  )
                }
              >
                {t("harness.modals.connectAction")}
              </Button>
            </div>
          </div>
        )}
      </DialogContent>
    </Dialog>
  )
}

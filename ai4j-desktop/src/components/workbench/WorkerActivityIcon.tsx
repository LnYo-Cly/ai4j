import { Bot, Cpu, Users } from "lucide-react"
import { AgentCliIcon } from "@/components/control-plane/AgentCliIcon"
import type { AgentActivityItem } from "@/types"

export function WorkerActivityIcon({ activity: act }: { activity: Pick<AgentActivityItem, "category" | "runtimeType" | "runtimeInstanceId" | "label" | "role"> & {
  agentId?: string
  targetModel?: string
  command?: string
  clientKind?: string
  identityPlan?: { acpCommand?: string }
} }) {
  if (act.category === "team") return <Users className="h-3.5 w-3.5 shrink-0 text-[var(--ai4j-accent)]" />
  if (act.category === "subagent") return <Bot className="h-3.5 w-3.5 shrink-0 text-violet-500" />
  if (act.runtimeType || act.runtimeInstanceId || act.agentId || act.command || act.identityPlan?.acpCommand) {
    return (
      <AgentCliIcon
        className="h-3.5 w-3.5 shrink-0"
        runtimeType={act.runtimeType}
        clientKind={act.clientKind}
        command={act.command || act.identityPlan?.acpCommand}
        id={act.runtimeInstanceId || act.agentId}
        name={act.label || act.role}
        providerId={act.targetModel}
      />
    )
  }
  return <Cpu className="h-3.5 w-3.5 shrink-0 text-emerald-500" />
}

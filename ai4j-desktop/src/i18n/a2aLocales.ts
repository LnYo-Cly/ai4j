import { expandLocalePairs } from "./pairs"

export const { zh: a2aZh, en: a2aEn } = expandLocalePairs({
  a2aInbound: {
    title: ["入站 A2A 1.0 服务端", "Inbound A2A 1.0 Server"],
    subtitle: ["通过标准 /.well-known/agent-card.json 与 JSON-RPC 2.0 / SSE 向外部 Agent 暴露当前工作区", "Expose this workspace to external A2A peers via /.well-known/agent-card.json and JSON-RPC 2.0 / SSE"],
    running: ["运行中", "Running"],
    stopped: ["未启动", "Stopped"],
    start: ["启动 A2A 服务端", "Start A2A Server"],
    stop: ["停止服务", "Stop Server"],
    starting: ["正在启动…", "Starting…"],
    stopping: ["正在停止…", "Stopping…"],
    configure: ["展开配置", "Options"],
    hideConfig: ["收起配置", "Hide Options"],
    nameLabel: ["Agent 名称", "Agent Name"],
    portLabel: ["端口（0 为自动）", "Port (0 = auto)"],
    tokenLabel: ["Bearer Token（可选）", "Bearer Token (optional)"],
    tokenPlaceholder: ["留空则无鉴权，填写则启用 Bearer 鉴权", "Leave empty for open local access, or set Bearer secret"],
    cardUrl: ["AgentCard 地址", "AgentCard URL"],
    requests: ["已处理请求 {{count}} 次", "{{count}} requests"],
    authLabel: ["鉴权", "Auth"],
    skillsTitle: ["A2A Skills ({{count}})", "A2A Skills ({{count}})"],
    startedToast: ["入站 A2A 1.0 服务端已启动", "Inbound A2A 1.0 Server started"],
    stoppedToast: ["入站 A2A 1.0 服务端已停止", "Inbound A2A 1.0 Server stopped"],
  },
})

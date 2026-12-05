---
sidebar_position: 6
title: Tools 与审批机制
description: 拆解 Coding Agent 的八个内置工具(bash/read/write/apply_patch/glob/grep/edit/update_agents_md)装配与执行器路由、审批 decorator 拦截位置，以及审批与 workspace 边界为何必须分开理解。
tags: [concept]
---

# Tools 与审批机制

如果说 `Coding Agent` 和普通 Agent 最大的外显差异是什么，答案通常不是 prompt，而是 tools。
但这页真正要讲清楚的，不是“有 8 个内置工具”这么简单，而是：

- 这些工具怎么被装配进去
- 谁真正执行它们
- 当前 session 可见工具面为什么不止 8 个
- 审批到底拦在什么位置
- 审批和工作区边界为什么不是一回事

## 1. 固定内置 Tool 现在有八个，但运行面不止八个

`CodingToolRegistryFactory.createBuiltInRegistry()` 当前固定挂进去的本地工具有八个：

- `bash`
- `read`
- `write`
- `apply_patch`
- `glob`
- `grep`
- `edit`
- `update_agents_md`

这八个来自：

- `BuiltInTools.codingTools()`

其中只读工具集合（`BuiltInTools.readOnlyCodingToolNames()`）是：

- `bash`（exec）
- `read`
- `glob`
- `grep`

但模型在某个 session 里最终能看到的工具集合，未必只有这八个。
`CodingAgentBuilder` 后面还可能继续合并：

- custom tool registry
- `delegate_*` 工具
- `subagent_*` 工具
- `/experimental` 注入的 subagent/team 工具
- MCP tools

所以最准确的说法是：

- 固定内置本地执行工具 = 8 个
- 当前 session 可见工具面 = 固定内置工具 + 运行时注入工具

## 2. 真正把工具接上执行器的是哪一层

关键入口不是 registry，而是：

- `CodingAgentBuilder.createBuiltInToolExecutor(...)`

它会把工具分别路由到对应的专用执行器：

- `ReadFileToolExecutor`
- `WriteFileToolExecutor`
- `ApplyPatchToolExecutor`
- `BashToolExecutor`
- `GlobToolExecutor`
- `GrepToolExecutor`
- `EditToolExecutor`
- `UpdateAgentsMdToolExecutor`

最后用：

- `RoutingToolExecutor`

按 tool name 做分发。

这点很重要，因为它说明 AI4J 这套 coding tools 不是简单注解函数，而是一组专用执行器。

## 3. `read` 的真实边界是什么

`ReadFileToolExecutor` 当前会把请求交给：

- `WorkspaceFileService.readFile(...)`

并支持：

- `path`
- `startLine`
- `endLine`
- `maxChars`

其中 `maxChars` 如果没传，会回退到：

- `CodingAgentOptions.defaultReadMaxChars`

也就是说 `read` 不是“读全文件”固定语义，而是一个：

- 带范围
- 带长度上限
- 走 workspace file service

的受控读取接口。

再结合 `WorkspaceContext.resolveReadablePath(...)`，它的核心边界是：

- 工作区内可读
- skills 之类的额外只读根目录也可读
- 默认不能随便越过 workspace 去读任意路径

## 4. `write` 的真实语义是什么

`WriteFileToolExecutor` 当前支持三种 mode：

- `create`
- `overwrite`
- `append`

它会返回：

- `resolvedPath`
- `mode`
- `created`
- `appended`
- `bytesWritten`

但这里有一个必须写清楚的实现事实：

**它自己的 `resolvePath(...)` 并没有调用 `WorkspaceContext.resolveWorkspacePath(...)`。**

当前行为是：

- 相对路径会落到 workspace root 下
- 绝对路径会被直接标准化后使用

:::warning write 可写出工作区
这意味着它和 `read` 的边界并不完全对称。  
如果调用方传了绝对路径，当前实现确实可能写到工作区之外。
:::

这也是为什么：

- approval 不能被误写成沙箱
- workspace 约束也不能被误写成所有工具都完全一致

## 5. `apply_patch` 为什么比 `write` 更像 coding-native 工具

`ApplyPatchToolExecutor` 做的不是简单“写一段文本”，而是：

1. 校验 patch envelope：
   - `*** Begin Patch`
   - `*** End Patch`
2. 解析：
   - `*** Add File:`
   - `*** Update File:`
   - `*** Delete File:`
3. 对 update hunk 做 anchor 匹配
4. 按文件逐个应用修改
5. 返回结构化 `ApplyPatchResult`

更关键的是，它在文件定位时会走：

- `workspaceContext.resolveWorkspacePath(path)`

也就是说，`apply_patch` 目前比 `write` 更严格地受 workspace 边界约束。

这也是为什么 coding 场景里，`apply_patch` 不是“换一种写文件方式”，而是：

**带结构约束、带上下文匹配、带工作区边界的代码编辑工具。**

## 6. `bash` 为什么不能只理解成“跑命令”

`BashToolExecutor` 当前支持动作：

- `exec`
- `start`
- `status`
- `logs`
- `write`
- `stop`
- `list`

这说明 `bash` 在 Coding Agent 里是两套语义的并集：

- 一次性命令执行：`exec`
- 长进程管理：`start/status/logs/write/stop/list`

而且它背后直接连着：

- `LocalShellCommandExecutor`
- `SessionProcessRegistry`

所以 `bash` 不是普通 function tool，而是 session 级进程面入口。

## 7. 搜索、编辑与项目记忆工具

除了前面四个“经典”工具，`BuiltInTools.codingTools()` 还固定挂了四个工具，分别覆盖搜索、精确编辑和跨会话项目记忆。

### 7.1 `glob` —— 文件名模式匹配（Ripgrep 加速）

`GlobToolExecutor` 底层复用共享的 `RipgrepSearchEngine`：宿主机可用原生 `rg` 时执行 `rg --files --no-config --hidden --no-require-git`（自动遵守 `.gitignore` 与工作区排除目录），无原生二进制时透明回退到纯 Java 文件树遍历，返回相对 workspace 根的有序匹配路径列表。

参数：

- `pattern`（必填）：glob 模式（支持 `**/*.java`、`**/*.{ts,tsx}` 等，含零级目录匹配）
- `path`：搜索基目录，相对 workspace 根，默认 workspace 根
- `maxResults`：返回路径上限（默认 `1000`）

它是只读工具（属于 `readOnlyCodingToolNames`），适合让模型快速定位“哪些文件满足某种命名约定”，而不是把整个目录灌进上下文。

### 7.2 `grep` —— 文件内容搜索（原生 Ripgrep + 纯 Java 流式回退）

`GrepToolExecutor`（以及 `ai4j` Core SDK 中的 `BuiltInToolExecutor`）统一委托 `RipgrepSearchEngine` 执行内容检索：

- **二进制解析顺序（`RipgrepBinaryResolver`）**：显式路径覆盖 → `-Dai4j.rg.path` → `AI4J_RG_PATH`（Desktop Tauri 启动 daemon 时自动注入内置 `runtime/bin/rg(.exe)`）→ `~/.ai4j/bin/rg(.exe)`（CLI/TUI 安装脚本自动拉取并校验 SHA-256）→ 系统 `PATH`。核心 Maven JAR 保持零 native 二进制，找不到 `rg` 时无缝切换至流式纯 Java 引擎（含 8KB 空字节二进制跳过与 `.gitignore` 解析）。
- **原生执行**：通过 `ProcessBuilder` 参数数组直接调用 `rg --json`（绝不拼 shell 字符串），支持正则、固定字面量、上下文行、输出模式与文件类型过滤；远端 SSH 工作区优先使用远端 `rg`，缺失时回退到 `grep -rn`。

参数：

- `pattern`（必填）：正则表达式（或配合 `fixedStrings=true` 做字面量精确匹配）
- `path`：搜索基目录或单个文件，相对 workspace 根
- `glob`（兼容 `include`）：文件名 glob 过滤（如 `*.java`、`*.{ts,tsx}`、支持 `!` 取反）
- `type`：语言/文件类型过滤（如 `java`、`ts`、`py`、`rust`、`md`）
- `outputMode`：输出模式，支持 `content`（默认，返回文件名 + 行号 + 内容）、`files_with_matches`（仅文件列表，最省 token）、`count`（每文件命中次数）
- `context` / `before` / `after`：命中行前后上下文行数（类似 `rg -C / -B / -A`）
- `caseInsensitive`：是否大小写不敏感，默认 `false`
- `fixedStrings`：是否按纯字面量匹配（`rg -F`），默认 `false`
- `multiline`：是否允许跨行正则匹配（`rg -U`），默认 `false`
- `maxResults`：返回匹配上限（默认 `100`，单行内容超过 `500` 字符自动截断）

它同样是只读工具。`glob` 回答“哪些文件”，`grep` 回答“哪些文件里命中了这段内容”，两者搭配是 coding agent 做代码定位的主力组合。此外，已接入知识库的会话还会挂载 `knowledge_grep`（以及本地只读 MCP 的 `kb_grep`），可在已解析的 PDF/Office/Markdown 规范化全文上做精确字面量或正则检索，与语义/BM25 RAG（`knowledge_search`）互补。

### 7.3 `edit` —— 精确字符串替换

`EditToolExecutor` 做的是文件内的精确字符串替换，和 `apply_patch` 是互补关系：

- `apply_patch`：适合多文件、增删改一体的结构化补丁
- `edit`：适合单文件内的局部替换

参数：

- `path`（必填）：要编辑的文件，相对 workspace 根
- `old_string`（必填）：要查找的精确文本，必须包含缩进和空白完全一致
- `new_string`（必填）：替换文本
- `replaceAll`：替换全部匹配；默认只允许唯一匹配

默认情况下 `old_string` 必须在文件中**唯一**匹配，否则会失败——这是防止 edit 误改多处的设计。要替换多处同名片段，需要显式传 `replaceAll=true`。

### 7.4 `update_agents_md` 与 AGENTS.md 项目记忆

`update_agents_md` 是一个比较特殊的内置工具：它专门维护项目级的 **AGENTS.md 记忆文件**，让 agent 能把项目约定、已做的决定、待办事项沉淀下来，跨 session 持久存在。

参数：

- `action`（必填）：`read` / `write` / `append`
- `content`：完整内容（`action=write` 时使用）
- `text`：要追加的文本（`action=append` 时使用）

它背后是 `UpdateAgentsMdToolExecutor` + `AgentsMdStore`。AGENTS.md 的查找顺序是：

1. workspace 根目录下的 `AGENTS.md`
2. workspace 根下的 `.agents/AGENTS.md`

两个都不存在时，`read` 返回空内容，`write` 会在 workspace 根创建 `AGENTS.md`。

:::tip AGENTS.md 是“项目记忆”，不是 skill
注意区分：

- **Skill**（见 [Skills 使用与组织](/docs/products/coding-agent/skills)）是“做法库”：文件化工作流知识，按需被 read 读取。
- **AGENTS.md** 是“项目记忆”：agent 自己用 `update_agents_md` 写入的项目约定、决策、待办，跨 session 持久。

两者都是只读知识输入面的一部分，但 AGENTS.md 是 agent **可写** 的，并且是 agent 主动维护的运行时状态。
:::

这个工具让 coding agent 具备了“长期记住这个项目的关键事实”的能力，而不必每次 session 都重新发现。

## 8. 当前 session 为什么可能还会出现 `delegate_*`、`subagent_*`、MCP tools

除了固定本地工具，`CodingAgentBuilder` 还会合并：

- `CodingDelegateToolRegistry`
- `SubAgentRegistry`
- custom registry
- MCP registry

并且 `DefaultCodingRuntime` 在派生 child session 时，还会通过：

- `CodingToolPolicyResolver`

按 agent definition 过滤 allowed tool names。

这意味着 tools 在 Coding Agent 里不是一张静态清单，而是一个：

- 基础本地工具面
- 运行时扩展工具面
- 按 session / definition 过滤后的有效工具面

所以阅读工具相关代码时，要区分：

- 注册面
- 执行面
- 策略面

## 9. 审批拦截到底发生在哪一层

审批当前不是：

- 操作系统 hook
- shell wrapper
- JVM agent
- “命令已经执行后再确认”

而是一个非常明确的执行器装饰器模型。

链路是：

1. CLI/ACP 先决定 `ApprovalMode`
2. `DefaultCodingCliAgentFactory` 把 decorator 挂进 `CodingAgentOptions`
3. `CodingAgentBuilder` 在创建内置执行器时调用 `decorate(...)`
4. 真正执行工具前，由 decorator 先判断是否要求审批

所以审批的拦截点是：

- ToolExecutor 组装阶段
- ToolExecutor 调用入口

这个分层很干净，因为它允许：

- 同一套 runtime
- 不同宿主交互方式

共用一套审批语义。

## 10. `CliToolApprovalDecorator` 当前到底拦什么

从实现看，当前规则是：

- `manual`：所有工具调用都审批
- `safe`：
  - `apply_patch` 总是审批
  - `bash` 的 `exec/start/stop/write` 审批
  - `read` 默认不审批
  - `write` 默认不审批
- `auto`：默认直接放行

这点要按“当前代码”理解，而不是按名字想象。  
很多人会以为 `safe` 等于“所有写操作都拦”，但现阶段并不是这样。

如果你想扩审批范围，正确入口是：

- 换 decorator
- 改 decorator 规则

而不是改 prompt。

## 11. 被拒绝的审批是怎样传回 runtime 的

`CliToolApprovalDecorator` 在审批拒绝时不会静默吞掉，而是抛出带：

- `[approval-rejected]`

前缀的拒绝信息。

然后 `CodingAgentLoopController` 会把这种 tool result 识别为：

- `BLOCKED_BY_APPROVAL`

这就把“宿主交互拒绝执行”和“runtime 停止继续推进”连成了完整语义链。

所以 approval 在 AI4J 里不是 UX 小细节，而是 stop reason 的一部分。

## 12. ACP 的审批为什么又是另一条路径

CLI/TUI 下，审批是终端交互：

- 打印 approval block
- 读 `y/yes`

ACP 下，则是：

- `AcpToolApprovalDecorator`
- `PermissionGateway`
- `session/request_permission`

也就是说 ACP 里的审批本质上是协议往返，不是本地 stdin 交互。

但两条路径仍然共享同一个核心思想：

- 都是 ToolExecutor decorator
- 都在执行前拦截
- 都能把拒绝传回 runtime

## 13. 为什么“审批”与“工作区沙箱”必须分开理解

这是当前文档最容易写错的地方。

审批回答的是：

- “要不要执行这次调用”

工作区边界回答的是：

- “即使执行，这次调用允许访问哪里”

两者不是同一层控制。

比如当前实现里：

- `apply_patch` 严格走 `resolveWorkspacePath(...)`
- `read` 走 `resolveReadablePath(...)`
- `write` 则有自己更宽松的 `resolvePath(...)`

所以你不能简单说：

- “开了审批就安全”
- “所有工具都被同一套 workspace 沙箱保护”

更准确的说法是：

- 不同工具的路径边界实现并不完全对称
- approval 只是执行前控制，不是文件系统隔离层


## 14. Sandbox routing 当前做到哪一步

`ai4j-coding` 已经有了 P3 首切片：当宿主通过 `CodingAgentBuilder.sandbox(SandboxSession)` 绑定 live sandbox 后，`bash action=exec` 会通过 `SandboxShellCommandExecutor` 调用 `SandboxSession.execute(SandboxCommand)`。

这条链路只改变 foreground shell 命令的执行位置：

```text
无 sandbox -> LocalShellCommandExecutor -> host shell
有 sandbox -> SandboxShellCommandExecutor -> SandboxSession.execute(...)
```

返回结果会带上 `executionEnvironment`、`sandboxSessionId`、`sandboxProviderId`，方便 CLI/TUI、日志或上层宿主展示“这次命令到底在哪执行”。

注意：这不等于所有工具都已经远端化。`read`、`write`、`apply_patch`、后台进程、browser、git/project run 等仍需要后续切片逐步接入。完整边界见 [沙箱路由](/docs/products/coding-agent/sandbox-routing)。

## 15. 当前最稳的扩展位置在哪里

如果你要把 Coding Agent 接进企业环境，最稳的扩展入口通常是：

- 自定义 `toolRegistry`
- 自定义 `toolExecutor`
- 自定义 `ToolExecutorDecorator`

它们分别适合：

- 控制模型可见工具面
- 改写工具实际执行逻辑
- 统一挂审批、审计、限流、鉴权

其中一个很重要的约束是：

- 传了 custom `toolRegistry`，就必须同时提供匹配的 `toolExecutor`

否则工具面和执行面会脱节。

## 16. 最容易踩坑的 5 个点

### 16.1 把“固定内置工具”理解成“全部可见工具”

当前 session 工具面可能还包含 delegate、subagent、MCP 工具。

### 16.2 把审批理解成操作系统级 hook

它本质上只是 ToolExecutor decorator。

### 16.3 把 `safe` 模式想得比当前实现更严格

当前并不是所有写操作都会自动审批。

### 16.4 把 `write` 和 `apply_patch` 的路径边界想成一致

当前实现并不完全对称。

### 16.5 只设计 registry，不设计 executor

工具暴露面和执行面必须同时考虑。

## 17. 这页最该记住的结论

AI4J 当前的 Coding Agent tools 机制，不是“8 个函数 + 一个确认框”，而是一整套运行面：

- 用 registry 决定模型看见什么
- 用专用 executor 决定本地怎么执行
- 用 decorator 决定执行前怎样审批
- 用 policy resolver 决定某个子 session 允许用哪些工具

而 approval 与 workspace 边界又是两套不同控制。  
把这几层分清，才能真正理解 Coding Agent 的可控性来自哪里。

## 18. 继续阅读

1. [会话、流式与进程](/docs/products/coding-agent/session-runtime)
2. [Compact 与 Checkpoint 机制](/docs/products/coding-agent/compact-and-checkpoint)
3. [沙箱路由](/docs/products/coding-agent/sandbox-routing)
4. [生命周期钩子与工作区信任](/docs/products/coding-agent/lifecycle-hooks)
5. [Runtime 架构](/docs/products/coding-agent/runtime-architecture)

→ API Javadoc：[`BuiltInToolExecutor`](https://javadoc.io/doc/io.github.lnyo-cly/ai4j/2.4.2/io/github/lnyocly/ai4j/tool/BuiltInToolExecutor.html)（`ai4j` 模块，内置工具执行路由的入口类）

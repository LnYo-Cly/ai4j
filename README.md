<p align="center">
  <img src="ai4j-desktop/public/logo.svg" width="76" height="76" alt="AI4J Logo" />
</p>

<h1 align="center">AI4J · Java AI Agentic SDK & AI4J Studio</h1>

<p align="center">
  <strong>一套内核，双端交付</strong> —— 面向 <strong>JDK 8+</strong> 的全栈 Java AI Agent 开发框架，以及开箱即用的跨平台 <strong>AI4J Studio 桌面端 & CLI/TUI 工作台</strong>
</p>

<p align="center">
  <a href="https://search.maven.org/artifact/io.github.lnyo-cly/ai4j"><img src="https://img.shields.io/maven-central/v/io.github.lnyo-cly/ai4j?color=2563EB&label=Maven%20Central" alt="Maven Central" /></a>
  <a href="https://www.npmjs.com/package/@lnyocly/ai4j"><img src="https://img.shields.io/npm/v/%40lnyocly%2Fai4j?color=CB3837&label=npm%20%40lnyocly%2Fai4j" alt="npm @lnyocly/ai4j" /></a>
  <a href="https://github.com/LnYo-Cly/ai4j/releases"><img src="https://img.shields.io/github/v/release/LnYo-Cly/ai4j?include_prereleases&color=7C3AED&label=AI4J%20Studio" alt="AI4J Studio Release" /></a>
  <img src="https://img.shields.io/badge/JDK-8%2B%20%7C%2025%20LTS-16A34A" alt="JDK 8+ | 25 LTS" />
  <img src="https://img.shields.io/badge/Spring%20Boot-2%20%7C%203%20%7C%204-6DB33F" alt="Spring Boot 2 | 3 | 4" />
</p>

<p align="center">
  <a href="https://lnyo-cly.github.io/ai4j/"><img src="https://img.shields.io/badge/Docs-官方文档站-0A7EA4" alt="Docs" /></a>
  <a href="https://deepwiki.com/LnYo-Cly/ai4j"><img src="https://deepwiki.com/badge.svg" alt="Ask DeepWiki" /></a>
  <a href="https://github.com/LnYo-Cly/ai4j-plugins"><img src="https://img.shields.io/badge/Plugins-官方插件市场-F59E0B" alt="Official Plugins" /></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-Apache%202.0-1F6FEB" alt="Apache-2.0" /></a>
</p>

<p align="center">
  <strong>中文</strong> · <a href="README-EN.md">English</a> · <a href="https://github.com/LnYo-Cly/ai4j/releases">下载 AI4J Studio</a> · <a href="https://lnyo-cly.github.io/ai4j/">在线文档</a> · <a href="https://github.com/LnYo-Cly/ai4j-plugins">插件市场</a>
</p>

---

## 一套内核，三大入口

AI4J 既是生产级 **Java AI Agentic SDK**，也是自带桌面图形界面与命令行终端的 **AI 工程工作台**：

| 产品形态 | 面向人群 | 交付方式 | 核心亮点 |
|---|---|---|---|
| **AI4J Studio 桌面端** | 研发 / 架构师 / 个人效率 | [GitHub Releases](https://github.com/LnYo-Cly/ai4j/releases) 一键安装包<br/>Win `.exe`/`.msi` · macOS ARM64 `.dmg` · Linux `.deb`/`.rpm` | 免装 Java 零依赖启动 · 系统托盘常驻 · 内置 Harness 治理面板 · 记忆库 · 插件中心 · 手机扫码远程配对 |
| **AI4J CLI & TUI** | 终端重度用户 / CI / IDE | `npm i -g @lnyocly/ai4j`<br/>或 Homebrew / 安装脚本 | 敲 `ai4j` 即进终端 TUI · `ai4j code` / `serve` / `acp` / `doctor` · 原生支持 MCP / Skills / 插件热加载 |
| **AI4J Java SDK & Starter** | Java / Spring Boot 开发者 | Maven Central `io.github.lnyo-cly:ai4j` | **JDK 8+** 字节码兼容 · 单包 Starter 无缝通吃 **Spring Boot 2 / 3 / 4** · 12+ 模型平台 · RAG · Agent · `ai4j-harness` |

---

## 全景架构

```mermaid
flowchart TB
    subgraph Surfaces["用户入口层"]
        GUI["AI4J Studio Desktop<br/>(Tauri v2 + React · Win / macOS / Linux)"]
        CLI["AI4J CLI / TUI / ACP<br/>(npm @lnyocly/ai4j · 终端工作台)"]
        APP["自研 Java / Spring Boot 应用<br/>(Spring Boot 2 / 3 / 4 单包接入)"]
    end

    subgraph Runtime["Agent & Harness 运行时"]
        CODING["ai4j-coding<br/>代码工具 · 审批 · 压缩 · Shadow Git 回溯"]
        HARNESS["ai4j-harness<br/>持久化任务台账 · 租约 · 评审门禁 · 自举治理"]
        AGENT["ai4j-agent<br/>ReAct · CodeAct · StateGraph · SubAgent / Teams"]
    end

    subgraph Core["核心能力底座 (JDK 8+)"]
        SDK["ai4j Core SDK<br/>12+ 平台 · Chat / Responses / Messages · 多模态"]
        RAG["ai4j-rag<br/>8 大向量库 · 混合检索 · 重排 · MinerU / Tika"]
        INTEROP["生态互联<br/>MCP Client/Server · A2A · AgentFlow · ai4j-plugins"]
    end

    GUI --> CODING
    CLI --> CODING
    APP --> AGENT
    APP --> SDK
    CODING --> HARNESS
    CODING --> AGENT
    HARNESS --> AGENT
    AGENT --> SDK
    AGENT --> RAG
    AGENT --> INTEROP
```

---

## 30 秒上手

### 方式 A：使用 AI4J Studio 桌面端 & CLI（开箱即用）

#### 1. 桌面端（推荐，免装 Java 环境）
前往 **[GitHub Releases](https://github.com/LnYo-Cly/ai4j/releases)** 下载对应系统安装包直接安装：
- **Windows (x64)**：`AI4J.Studio_*_x64-setup.exe` 或 `.msi`
- **macOS (Apple Silicon)**：`AI4J.Studio_*_aarch64.dmg`
- **Linux (x64)**：`AI4J.Studio_*_amd64.deb` / `.rpm`

#### 2. 命令行 CLI / TUI（全局 `ai4j` 命令）

```bash
# 通过 npm 安装（Node >= 18，自动校验下载最新 ai4j-cli.jar）
npm i -g @lnyocly/ai4j

# 启动交互式终端工作台
ai4j

# 单次代码任务 / 本地共享守护服务 / 环境自检 / 一键装插件
ai4j code --prompt "梳理当前仓库的模块边界"
ai4j serve
ai4j doctor
ai4j plugin install jina-reader
```

> 也可使用系统脚本免 Node 安装：
> - Windows PowerShell：`irm https://raw.githubusercontent.com/LnYo-Cly/ai4j/main/scripts/install.ps1 | iex`
> - macOS / Linux：`curl -fsSL https://raw.githubusercontent.com/LnYo-Cly/ai4j/main/scripts/install.sh | bash`

---

### 方式 B：Java SDK & Spring Boot 接入

#### Spring Boot（一套 Starter 无缝兼容 Spring Boot 2 / 3 / 4）

```xml
<dependency>
    <groupId>io.github.lnyo-cly</groupId>
    <artifactId>ai4j-spring-boot-starter</artifactId>
    <version>2.8.1</version>
</dependency>
```

```yaml
ai:
  openai:
    api-key: ${OPENAI_API_KEY}
```

```java
@Autowired
private AiService aiService;
```

#### 纯 Java（JDK 8+ 零框架依赖）

```xml
<dependency>
    <groupId>io.github.lnyo-cly</groupId>
    <artifactId>ai4j</artifactId>
    <version>2.8.1</version>
</dependency>
```

```java
OpenAiConfig config = new OpenAiConfig();
config.setApiKey(System.getenv("OPENAI_API_KEY"));
Configuration configuration = new Configuration();
configuration.setOpenAiConfig(config);

AiService aiService = new AiService(configuration);
IChatService chatService = aiService.getChatService(PlatformType.OPENAI);

ChatCompletion request = ChatCompletion.builder()
        .model("gpt-4o-mini")
        .message(ChatMessage.withUser("用一句话介绍 AI4J"))
        .build();

ChatCompletionResponse response = chatService.chatCompletion(request);
System.out.println(response.getChoices().get(0).getMessage().getContent().getText());
```

> 切换 DeepSeek / Anthropic / 智谱 / DashScope / 豆包 / MiniMax / Ollama 等平台？仅需更换 `PlatformType` 与对应 Config，业务代码零改动。

---

## 核心能力亮点

- **统一接入 12+ 主流模型平台**：OpenAI（及兼容接口）、Anthropic、DeepSeek、DashScope（通义/百炼）、豆包（火山方舟）、智谱、Moonshot、MiniMax、腾讯混元、零一万物、Ollama、百川、Suno；完整覆盖 Chat / Responses / Messages 三套协议、SSE 流式、Function Calling、Embedding、Rerank 与多模态生成。
- **完整 Agent 编排**：内置 ReAct、CodeAct、Deep Research 模式、StateGraph 条件分支与循环图编排、SubAgent 委派与多智能体团队协作。
- **独创 `ai4j-harness` 长时任务治理引擎**：内置持久化 File/JDBC 任务台账、多 Worker 租约防重、独立评审与验收门禁（“完成 ≠ 验收”）、全链路事件溯源与规则回流；AI4J Studio 默认以内置 `ai4j-harness` 引擎为主导，零外部 CLI 依赖即可自举运行。
- **内置端到端 RAG**：文档解析（Tika / MinerU 云端排版与公式 OCR）、语义切块、8 大向量库（Pinecone / Qdrant / pgvector / Milvus / Redis / Elasticsearch / Chroma / InMemory）、混合检索、重排与引用溯源。
- **生态互联与工程可控**：MCP Client & Server（Stdio / SSE / Streamable HTTP）、A2A 协议、Dify/Coze/n8n AgentFlow 调用、沙箱执行、权限审批、Hook、Skill、Shadow Git 检查点回溯、敏感密钥与 PII 自动脱敏，以及 `ai4j-testing` 确定性回放测试。

---

## 官方插件市场（`LnYo-Cly/ai4j-plugins`）

AI4J 插件是标准 Java 8 JAR（`ServiceLoader` 发现 + `enable / allow / expose` 三段安全门禁，**引入依赖 ≠ 自动启用**），一份插件包**同时服务 Java SDK 与 AI4J Studio / CLI**：

| 插件 | Extension ID | 说明 | 密钥要求 |
|---|---|---|---|
| **Jina Reader** | `jina-reader` | 网页正文转 LLM 友好 Markdown（`r.jina.ai`） | **免 Key 开箱即用**（可选 `JINA_API_KEY`） |
| **Bocha Search** | `bocha-search` | 博查 AI 联网搜索，中文与国内站点检索极佳 | `BOCHA_API_KEY` |
| **Tavily Search** | `tavily-search` | Tavily AI 全球网页与新闻搜索 | `TAVILY_API_KEY` |
| **GitHub Ops** | `github-ops` | 查询仓库元数据、Issue、PR、Release | **公开库免 Token**（可选 `GITHUB_TOKEN`） |
| **Dynamic Workflow** | `dynamic-workflow` | 宿主中介的动态工作流脚本编排 | 无 |
| **You.com Search** | `you-search` | You.com 联网搜索 | `YDC_API_KEY` |

- **Studio / CLI 一键装**：在 AI4J Studio 打开「插件与技能」或运行 `ai4j plugin install jina-reader`（官方索引：`https://raw.githubusercontent.com/LnYo-Cly/ai4j-plugins/main/registry.json`）。
- **SDK Maven 引入**：见 [LnYo-Cly/ai4j-plugins](https://github.com/LnYo-Cly/ai4j-plugins) · [插件开发实战指南](docs-site/docs/extending/plugins/plugin-author-cookbook.md)。

---

## Monorepo 模块地图

| 模块 | 职责 |
|---|---|
| `ai4j` | 核心 SDK：12+ 平台适配、Chat/Responses/Messages、多模态、实时接口 |
| `ai4j-agent` | Agent 运行时：ReAct / CodeAct / StateGraph / SubAgent / Team / Trace / Memory |
| `ai4j-harness` / `ai4j-ambient` | 长时任务治理台账、租约、评审门禁与常驻感知引擎 |
| `ai4j-rag` / `ai4j-document-tika` | 端到端 RAG、8 大向量库、重排、文档与 MinerU 解析 |
| `ai4j-mcp` / `ai4j-a2a` / `ai4j-sandbox` | MCP Client & Server、A2A 互联、安全沙箱 SPI |
| `ai4j-coding` / `ai4j-cli` | Coding Agent 核心运行时、CLI / TUI / ACP / HTTP+SSE 本地引擎与插件管理器 |
| `ai4j-desktop` / `packages/ai4j-cli-npm` | **AI4J Studio 桌面端（Tauri v2 + React）**与 **`@lnyocly/ai4j` npm 命令行包** |
| `ai4j-spring-boot-starter` | 统一单包 Spring Boot 自动装配（**兼容 Spring Boot 2 / 3 / 4**） |
| `ai4j-flowgram-spring-boot-starter` | FlowGram 可视化工作流集成与后端任务桥接 |
| `ai4j-extension-api` / `ai4j-plugin-*` | 轻量扩展契约 SPI 与官方插件实现 |
| `ai4j-testing` / `ai4j-bom` | 确定性录制回放测试夹具与全仓版本对齐 BOM |

---

## 文档与社区

- **[官方文档站](https://lnyo-cly.github.io/ai4j/)**：中英双语系统文档与源码级架构图
- **[DeepWiki](https://deepwiki.com/LnYo-Cly/ai4j)**：AI 问答式代码导览，随时用自然语言查实现细节
- **核心入口**：[能力地图](docs-site/docs/getting-started/feature-map.md) · [Spring Boot 快速开始](docs-site/docs/integrations/spring-boot/quickstart.md) · [AI4J Studio 与安装发布](docs-site/docs/products/coding-agent/install-and-release.md) · [Harness 运行时](docs-site/docs/agent/harness-runtime.md) · [贡献指南](CONTRIBUTING.md)

## License

[Apache License 2.0](LICENSE)

<p align="center">
  <img src="ai4j-desktop/public/logo.svg" width="76" height="76" alt="AI4J Logo" />
</p>

<h1 align="center">AI4J</h1>

<p align="center">
  <strong>Java AI Agentic SDK</strong> &amp; <strong>AI4J Studio（GUI / TUI）</strong><br/>
  面向 <strong>JDK 8+</strong> 的 Java AI 开发框架，与开箱即用的跨平台桌面 / 终端 Agent 工作台
</p>

<p align="center">
  <a href="https://search.maven.org/artifact/io.github.lnyo-cly/ai4j"><img src="https://img.shields.io/maven-central/v/io.github.lnyo-cly/ai4j?color=2563EB&label=Maven%20Central" alt="Maven Central" /></a>
  <a href="https://www.npmjs.com/package/@lnyocly/ai4j"><img src="https://img.shields.io/npm/v/%40lnyocly%2Fai4j?color=CB3837&label=npm%20%40lnyocly%2Fai4j" alt="npm @lnyocly/ai4j" /></a>
  <a href="https://github.com/LnYo-Cly/ai4j/releases"><img src="https://img.shields.io/github/v/release/LnYo-Cly/ai4j?color=7C3AED&label=AI4J%20Studio" alt="AI4J Studio Release" /></a>
  <a href="https://github.com/users/LnYo-Cly/packages/container/package/ai4j-harness-hub"><img src="https://img.shields.io/badge/GHCR-ai4j--harness--hub%20v0.1.0-0EA5E9" alt="AI4J Harness Hub GHCR" /></a>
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
  <strong>中文</strong> · <a href="README-EN.md">English</a> · <a href="https://github.com/LnYo-Cly/ai4j/releases">下载 AI4J Studio</a> · <a href="deploy/harness-hub/README.md">部署 Harness Hub</a> · <a href="https://lnyo-cly.github.io/ai4j/">在线文档</a> · <a href="https://github.com/LnYo-Cly/ai4j-plugins">插件市场</a>
</p>

---

## 使用 AI4J Studio（桌面端 GUI / 终端 CLI & TUI）

如果你希望直接使用 AI Agent 处理日常编码、任务拆解与工程协作，无需编写 Java 代码：

### 桌面端（GUI，免装 Java 环境）

前往 **[GitHub Releases](https://github.com/LnYo-Cly/ai4j/releases)** 下载对应系统安装包即可启动（内置精简运行时，支持系统托盘、内置 Harness 任务治理与插件中心）：

- **Windows (x64)**：`AI4J.Studio_*_x64-setup.exe` / `.msi`
- **macOS (Apple Silicon)**：`AI4J.Studio_*_aarch64.dmg`
- **Linux (x64)**：`AI4J.Studio_*_amd64.deb` / `.rpm`

### 命令行与终端（CLI / TUI）

```bash
# 通过 npm 安装（Node >= 18）
npm i -g @lnyocly/ai4j

# 启动交互式终端工作台
ai4j

# 单次任务 / 本地服务 / 环境检查
ai4j code --prompt "检查当前仓库结构"
ai4j serve
ai4j doctor
```

> 也可使用一键安装脚本（免 Node，缺失 JDK 时自动拉取便携运行时）：
> - macOS / Linux：`curl -fsSL https://lnyo-cly.github.io/ai4j/install.sh | bash`
> - Windows PowerShell：`irm https://lnyo-cly.github.io/ai4j/install.ps1 | iex`

更多安装方式与命令用法见 [安装与发布指南](https://lnyo-cly.github.io/ai4j/docs/products/coding-agent/install-and-release)。

---

## 部署 AI4J Harness Hub（团队 / 企业中心控制面）

`ai4j-harness-hub` 是面向多机与千人团队/Agent 协同的独立纯中心控制面（内置 Web 控制台、跨项目权限治理、无状态多副本高可用与毫秒级热路径，支持临时 `root` 移交、OIDC PKCE / Beyond 零信任网关 SSO 与外置认证插件）：

### 场景 1：干净环境（零依赖试用 / 全套一键拉起）

```bash
# 1A. 极速试用（单条命令，内置单文件 H2 + 本地存储，公开双架构镜像 linux/amd64, linux/arm64）
docker run -d --name ai4j-hub -p 8080:8080 \
  -v ai4j_hub_data:/var/lib/ai4j/harness-hub \
  ghcr.io/lnyo-cly/ai4j-harness-hub:0.1.0

# 1B. 干净服务器一键拉起全套生产栈（内置 PostgreSQL 17 FORCE RLS + Redis 7 + MinIO）
cd deploy/harness-hub && cp .env.example .env
docker compose up -d                 # 单副本
docker compose --profile ha up -d    # 双副本无状态高可用
```

### 场景 2：复用已有中间件（已有 PG/RDS、自研兼容 Redis、RustFS / S3 / OSS）

使用模块化编排 `docker-compose.external.yml`（默认仅启动 Hub，支持通过 `--profile` 按需补齐缺失中间件：`with-pg` / `with-redis` / `with-rustfs` / `with-minio` / `ha`）：

```bash
cd deploy/harness-hub && cp .env.example .env
# 在 .env 填写已有 PG / 兼容 Redis / RustFS（标准 S3 SigV4）或 local 本地盘配置
docker compose -f docker-compose.external.yml up -d
# 例：复用公司已有 PostgreSQL，仅额外补起 Redis + RustFS
docker compose -f docker-compose.external.yml --profile with-redis --profile with-rustfs up -d
```

### 无 Docker（可执行 Fat JAR）

从 **[Hub Releases (`hub-v0.1.0`)](https://github.com/LnYo-Cly/ai4j/releases/tag/hub-v0.1.0)** 下载 `ai4j-harness-hub-0.1.0.jar` 与 `SHA256SUMS`：

```bash
java -jar ai4j-harness-hub-0.1.0.jar --port 8080
```

> 完整的 Docker Compose / Kubernetes Helm v3 Chart、临时 `root` 移交、企业 OIDC/Beyond 接入、认证插件目录（`/opt/ai4j/plugins`）与灾备演练手册见 **[deploy/harness-hub/README.md](deploy/harness-hub/README.md)** 与 **[官方部署文档](https://lnyo-cly.github.io/ai4j/docs/agent/harness-hub-deployment)**。

---

## 作为 Java SDK 集成到项目

如果你是 Java / Spring Boot 开发者，希望在自己的业务系统里接入多模型调用、RAG、MCP、Agent 或 Harness：

### Spring Boot（单包兼容 Spring Boot 2 / 3 / 4）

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

### 纯 Java（JDK 8+）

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

> 完整的特性清单、多模型配置、RAG、MCP、Agent、Harness 与 FlowGram 接入指南请查阅 **[官方文档站](https://lnyo-cly.github.io/ai4j/)**。

---

## 插件生态

AI4J 维护统一的官方插件仓库 **[LnYo-Cly/ai4j-plugins](https://github.com/LnYo-Cly/ai4j-plugins)**：

- 在 **AI4J Studio** 的「插件与技能」面板或终端执行 `ai4j plugin install <id>` 可直接浏览与安装官方插件。
- 在 **Java / Spring Boot** 项目中，每个插件都是标准的 Java 8 Maven 依赖，遵循 `ServiceLoader` 发现与显式 `enable / allow / expose` 安全门禁。

更多插件清单与开发指南见 [LnYo-Cly/ai4j-plugins](https://github.com/LnYo-Cly/ai4j-plugins) 及 [插件文档](https://lnyo-cly.github.io/ai4j/docs/extending/plugins/plugin-packages)。

---

## 文档与仓库导航

- **[官方文档站](https://lnyo-cly.github.io/ai4j/)**：中英双语完整教程、能力地图与 API 文档
- **[Harness Hub 部署指南](deploy/harness-hub/README.md)**：GHCR 镜像、Docker Compose HA、Helm v3 Chart 与企业 SSO 配置
- **[DeepWiki](https://deepwiki.com/LnYo-Cly/ai4j)**：AI 问答式源码导览
- **[Monorepo 模块地图](MODULES.md)**：各子模块职责边界一览
- **[贡献指南](CONTRIBUTING.md)**：参与开发、提交 PR 与规范说明

---

## 推荐项目

- **[Harness Anything](https://github.com/FairladyZ625/harness-anything)**：面向 AI Coding Agent 的任务台账、证据沉淀、独立评审与工程治理系统，也是 AI4J Harness 工程治理实践的重要参考。

---

## License

[Apache License 2.0](LICENSE)

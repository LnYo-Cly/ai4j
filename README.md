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
- **[DeepWiki](https://deepwiki.com/LnYo-Cly/ai4j)**：AI 问答式源码导览
- **[Monorepo 模块地图](MODULES.md)**：各子模块职责边界一览
- **[贡献指南](CONTRIBUTING.md)**：参与开发、提交 PR 与规范说明

---

## 推荐项目

- **[Harness Anything](https://github.com/FairladyZ625/harness-anything)**：面向 AI Coding Agent 的任务台账、证据沉淀、独立评审与工程治理系统，也是 AI4J Harness 工程治理实践的重要参考。

---

## License

[Apache License 2.0](LICENSE)

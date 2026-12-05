---
title: Web SSE 协议适配与 Boot 2/3/4 Actuator
description: 说明 ai4j-web 的 AiWebStreams、AguiSseCodec、OpenAiSseCodec，以及 ai4j-spring-boot-starter 的 AiWebAutoConfiguration、/actuator/ai4j 与 Boot 2/3/4 单包双栈兼容实践。
tags: [spring-boot, sse, actuator]
---

# Web SSE 协议适配与 Boot 2/3/4 Actuator

为了让开发者在不手写 `SseEmitter` 线程生命周期管理、多行 `data:` 转义、心跳保活与前端流式协议适配的前提下，快速把 [`AiStream`](/docs/capabilities/models/ai-stream-and-middleware) 或底层 `ModelStreamListener` 暴露成标准 HTTP SSE 接口，`2.x` 新增了独立模块 `ai4j-web`，并在 `ai4j-spring-boot-starter` 中增加了开箱即用的 Web SSE 自动装配与 `/actuator/ai4j` 端点，同时保证 **Spring Boot 2 / 3 / 4 单包兼容**。

---

## 1. 引入模块

如果只需核心 Web SSE 适配能力，可直接引入 `ai4j-web`（其中 `spring-webmvc` 为 `provided` + `optional` 作用域，跟随宿主 Spring Boot 版本）：

```xml
<dependency>
    <groupId>io.github.lnyo-cly</groupId>
    <artifactId>ai4j-web</artifactId>
</dependency>
```

在 Spring Boot 应用中直接引入 `ai4j-spring-boot-starter` 即可；`AiWebAutoConfiguration` 会根据类路径是否存在 `AiWebStreams` 与 Spring Web MVC 自动生效。

---

## 2. `ai4j-web` 核心组件

### 2.1 `AiSseEvent` 与 `AiSseSink`

`AiSseEvent` 负责标准 SSE 事件帧（`id`、`event`、`data`、`comment`、`retryMs`）封装：

- `toWireFormat()` 自动按 SSE 规范处理多行 `data:` 与 `comment:` 前缀拆行和转义，杜绝由于模型输出换行导致的协议帧破坏；
- `AiSseSink` 抽象统一输出汇聚口，可接 Spring `SseEmitter` 也可用于自定义网关测试。

### 2.2 双协议流式编解码器：`AguiSseCodec` 与 `OpenAiSseCodec`

| 编解码器 | 适用协议 | 覆盖的事件与输出格式 |
| --- | --- | --- |
| `AguiSseCodec` | **AG-UI 协议**（适合丰富交互式前端、Agent 工具卡片与思考状态） | `RUN_STARTED`、`STEP_STARTED` / `STEP_FINISHED`、`TEXT_MESSAGE_*`、`REASONING_MESSAGE_*`、`TOOL_CALL_*`、`STATE_SNAPSHOT`、`RUN_FINISHED` / `RUN_ERROR` |
| `OpenAiSseCodec` | **OpenAI Chat SSE 兼容协议**（适合现有 OpenAI 前端生态直接复用） | `chat.completion.chunk` JSON 帧及流结束标记 `[DONE]` |

### 2.3 `AiWebStreams` 与 `AiWebStreamOptions`

`AiWebStreams` 提供面向 `SseEmitter` 的非阻塞桥接方法：

- `sseEmitter(...)`：将 [`AiStream`](/docs/capabilities/models/ai-stream-and-middleware) 按指定编码器非阻塞写入 `SseEmitter`
- `toSseListener(...)` / `sseEmitterFromListener(...)`：直接把底层 `ModelStreamListener` 桥接为标准 SSE 流
- **保活与防泄漏**：支持配置 `AiWebStreamOptions`（`timeoutMs`、`heartbeatIntervalMs`、`heartbeatComment`、`includeErrorEvent`）；内置定时心跳调度，并在 `SseEmitter` 触发 `onCompletion`、`onTimeout` 或 `onError` 时以**至多一次（at-most-once）**语义自动取消上游流与关闭定时器，防止客户端断开后大模型或工具仍在后台空跑。

```java
@GetMapping(value = "/chat/agui", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
public SseEmitter streamAgui(@RequestParam String prompt) {
    AiStream<String> stream = aiClient.prompt().user(prompt).stream();
    AiWebStreamOptions options = AiWebStreamOptions.builder()
            .timeoutMs(120_000L)
            .heartbeatIntervalMs(15_000L)
            .build();
    return AiWebStreams.sseEmitter(stream, new AguiSseCodec(), options);
}
```

---

## 3. `AiWebAutoConfiguration` 配置参考

`ai4j-spring-boot-starter` 通过 `AiWebProperties`（前缀 `ai.web`）装配默认 SSE 编解码 Bean 与传输选项，详见 [配置项参考](/docs/integrations/spring-boot/configuration-reference) 与 [自动装配说明](/docs/integrations/spring-boot/auto-configuration)：

| 配置属性 | 默认值 | 说明 |
| --- | --- | --- |
| `ai.web.enabled` | `true` | 是否启用 Web SSE 自动装配 |
| `ai.web.stream.*` | — | 默认流超时时间（`timeout-ms`）、心跳间隔（`heartbeat-interval-ms`）、心跳注释及是否发送错误事件 |
| `ai.web.agui.include-event-name` | — | 控制 `AguiSseCodec` 是否在 SSE 帧中附带 `event:` 字段名 |
| `ai.web.openai.*` | — | 控制 `OpenAiSseCodec` 输出参数 |

---

## 4. `/actuator/ai4j` 运行期诊断端点

当宿主引入 `spring-boot-actuator` 时，`Ai4jActuatorAutoConfiguration` 自动激活 `Ai4jActuatorEndpoint`（`@Endpoint(id = "ai4j")`），通过 `@ReadOperation` 对 `/actuator/ai4j` 暴露**脱敏、无密钥**的系统状态总览：

- `status`：SDK 与自动装配总体就绪状态
- `services`：已注册的厂商平台服务列表（不含任何 API Key 或凭证）
- `extensions`：通过 [Cordis 微内核](/docs/extending/plugins/cordis-microkernel) 已发现与启用的扩展摘要
- `capabilities`：当前可用的能力开关与运行特性投影

---

## 5. Spring Boot 2 / 3 / 4 单包双栈兼容机制

`ai4j-spring-boot-starter` 在不拆成多套 artifact 的前提下，单个 JAR 同时支持 **Spring Boot 2.x（`javax.servlet`）**、**Spring Boot 3.x（`jakarta.servlet`）** 与 **Spring Boot 4.x**：

1. **双元数据清单严格一致**：所有自动配置类同时声明在 `META-INF/spring.factories`（`EnableAutoConfiguration`）与 `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports` 中，确保 Boot 2.x 与 Boot 3.x/4.x 均能完整扫描加载。
2. **彻底清除 JSR-250 / Servlet 包路径强依赖**：内部生命周期钩子统一使用 Spring `InitializingBean`（`afterPropertiesSet()`），完全避免 `@PostConstruct`（`javax.annotation` vs `jakarta.annotation` 冲突）或直接引用 `javax.servlet` / `jakarta.servlet`。
3. **可选 Actuator 隔离**：Starter 对 `spring-boot-actuator` 采用 `provided` 作用域并排除全部传递依赖，未启用 Actuator 的 Web 或非 Web 应用无需承担任何多余依赖。
4. **字节码常量池门禁校验**：由 Starter 单测 `BootDualStackCompatibilityTest` 在构建期扫描全部 `.class` 文件常量池，强校验不得包含 `javax/annotation/`、`javax/servlet/` 与 `com/alibaba/fastjson2/`，且逐行比对两份自动配置注册表完全一致。

---

## 6. 企业级 RAG 自动装配与 opt-in Web / AG-UI 端点（`ai.rag.*`）

在复用上述双栈兼容与 `AiWebStreams` / `AguiSseCodec` 基础设施的基础上，Starter 提供 `RagAutoConfiguration` 与严格 opt-in 的 `RagWebAutoConfiguration`，通过 `RagProperties`（前缀 `ai.rag`）实现零样板企业级 RAG 装配（缺失可选模块 `ai4j-rag` / `ai4j-agent` / `ai4j-web` 或 `VectorStore` 时安全退让）。

### 6.1 `RagAutoConfiguration` 核心配置（`ai.rag.*`）

| 配置分组与属性 | 默认值 | 说明 |
| --- | --- | --- |
| `ai.rag.enabled` | `true` | 是否启用企业级 RAG 自动装配 |
| `ai.rag.default-dataset` / `embedding-provider` / `embedding-model` / `chat-provider` / `chat-model` | `default` / `openai` | 默认数据集、Embedding 与 Chat 模型路由 |
| `ai.rag.chunking.strategy` | `routing` | 可选 `routing`、`markdown-parent-child`、`markdown`、`table-aware`、`semantic`、`sentence`、`recursive`、`qa`；配套 `chunk-size`（`800`）、`chunk-overlap`（`120`）、`parent-chunk-size`（`2400`）、`contextual-prefix`（`true`） |
| `ai.rag.retrieval.*` | `hybrid-enabled=true` | 混合召回、融合策略（`rrf` / `rsf` / `dbsf`）、父块展开（`parent-expansion-enabled`）、实体防串台路由（`entity-routing-enabled`、`entity-filter-mode=boost\|strict`）、`top-k`（`8`）、`final-top-k`（`5`）、`max-context-tokens`（`4096`）、`min-score`、`min-rerank-score`、`confidence-threshold` |
| `ai.rag.rerank.*` | `enabled=false` | 可选 `jina` / `doubao` / `ollama` / `standard`（自定义 `api-host`/`api-key`/`rerank-url`），支持 `multimodal` 开关 |
| `ai.rag.storage.lexical-store-mode` | `memory` | 词法/BM25 索引后端模式：`memory`（`InMemoryLexicalIndexStore`）、`elasticsearch`（`ElasticsearchLexicalIndexStore`）、`postgres`（`PostgresLexicalIndexStore`）或 `none`（仅稠密检索）；同组提供 `parent-store-mode=memory\|vector-store`、`media-root-dir` 与 `media-url-prefix`（`/api/rag/assets/`） |
| `ai.rag.multimodal.*` | `multimodal-embedding=false` | 开启多模态向量或配置 `vision-provider` / `vision-model` / `vision-max-concurrency`（`4`）启用 `VisionDescriptionDocumentProcessor` 与 `inspect_image` |
| `ai.rag.guardrails.*` | `pii-redaction-enabled=false` | `pii-redaction-enabled`（自动装配 `TextRedactor.standardPii()`）、`auto-abstain-on-low-confidence`（`true`）、`auto-disambiguate-entities`（`true`） |
| `ai.rag.docling.*` / `ai.rag.self-hosted-mineru.*` | `enabled=false` | 启用私有化 Docling Serve 或自托管 MinerU 版面解析 `DocumentLoader` |
| `ai.rag.mcp.*` | `enabled=true` | 自动装配 `RagMcpServerAdapter` 与 `RagMcpServer`（`server-name=ai4j-rag-mcp`、`server-version=1.0.0`、`default-tabular-limit=50`），存在 `TabularDataSource` Bean 时自动桥接表格查询工具 |

自动装配的 Bean（`Chunker`、`LexicalIndexStore`、`DocumentChunkStore`、`MediaAssetStore`、`IngestionPipeline`、`RagService`、`RagPipeline`、`RagToolset`、`RagMcpServerAdapter`、`RagMcpServer`、`RagAguiAdapter`、`KnowledgeDistiller`、`OnlineCaseHarvester`、`AuditSampler` 及持久化 Store）均带 `@ConditionalOnMissingBean`，业务侧随时可按需替换。此外，业务侧注册 `RagFilterExpressionResolver` Bean 后，Starter 会将其自动同时注入单例 `RagToolset`、`RagMcpServerAdapter` 与 `RagRestController`，统一收口 Agent、MCP 与 HTTP 三条入口的租户/ACL 过滤边界；Starter 已引入 `spring-boot-configuration-processor`，在 IDE 中可直接获得完整的 `ai.rag.*` YAML / Properties 自动补全与字段提示。

### 6.2 严格 opt-in 的 REST 与 AG-UI 端点（`ai.rag.web.enabled=true`）

默认情况下**不暴露任何 HTTP 端点**；只有显式设置 `ai.rag.web.enabled=true`（默认路径前缀 `ai.rag.web.base-path=/api/rag`）且类路径存在 Spring WebMVC、`ai4j-rag` 与 `ai4j-web` 时，`RagWebAutoConfiguration` 才会注册 `RagRestController`：

| HTTP 方法与路径（默认前缀 `/api/rag`） | 能力说明 |
| --- | --- |
| `POST /search` | 执行检索并返回完整 `RagResult`（命中、引用、归一化 `bboxes`、`mediaRefs`、`confidenceStatus`、`trace`） |
| `POST /ask` | 同步 RAG 问答（含低置信度自动拒答、实体歧义澄清与 `usedCitationIds`） |
| `POST /ask/agui` | **AG-UI SSE 流式问答**（`text/event-stream`），推送阶段事件、首字前引用预水合、增量文本与 `usedCitationIds` 补丁；客户端断开、超时或取消时会通过 `onCancelHandle` 直接向下游 `RagPipeline.askStream` 传播取消信号，避免后台无效推理 |
| `POST /ingest` | JSON 负载触发文本、路径或 URI 文档入库 / 重建索引 |
| `POST /ingest/preview` | 仅预览解析与切块结果，不调用 Embedding、不落库 |
| `POST /ingest/upload` | `multipart/form-data` 文件上传直入摄取管线 |
| `POST /ingest/stream` | 流式推送 `IngestionProgressEvent`（AG-UI SSE 进度流），驱动后台导入进度条 |
| `DELETE /documents/{dataset}/{documentId}` | 跨向量库、词法库、父块存储与媒体资产存储联动删除指定文档 |
| `GET /assets/{assetId}` | 按安全 `assetId` 输出原图/图表字节（默认 `Cache-Control: private`，支持 `RagWebRequestAuthorizer.canAccessAsset(...)` 鉴权校验，不暴露磁盘路径） |
| `POST /feedback` | 上报线上反馈（点赞 / 点踩 / 人工纠偏），自动触发 `OnlineCaseHarvester` 收割待标注用例 |
| `GET /annotations` | 按状态查询待标注 / 已标注 `AnnotationCase` 列表 |
| `PUT /annotations/{caseId}` | 提交或更新人工标注结果（`goldChunkIds`、`goldAnswer`、`failureAttribution`、`status` 等），并同步刷新关联 `EvalCase` |
| `POST /distill/candidates` | 从线上反馈收割知识蒸馏候选并对权威知识库执行冲突检查，结果存入 `KnowledgeCandidateStore` |
| `GET /distill/candidates` | 查询已落库的知识蒸馏候选列表，支持可选 `?status=` 状态筛选 |
| `POST /distill/candidates/{candidateId}/approve` | 通过 `KnowledgeDistiller.approveAndIngest` 审批候选并写入知识库（支持 `forceApproveConflicts` 强制放行存在冲突的候选） |
| `POST /distill/candidates/{candidateId}/reject` | 驳回指定知识蒸馏候选 |

### 6.3 Web 端点安全与鉴权扩展

- **`RagWebRequestAuthorizer` 与 `RagFilterExpressionResolver`**：`RagWebRequestAuthorizer` 为 `RagRestController` 提供可插拔服务端请求鉴权与租户/角色 `FilterExpression` 注入点，并可按需覆写 `canAccessAsset(assetId, asset)` 拦截无权下载的媒体资产（返回 `403 Forbidden`）；若同时注册了 `RagFilterExpressionResolver`，HTTP 入口会自动将其解析出的服务端 ACL 条件与鉴权条件做 `AND` 合并，同时 `RagToolset` 与 `RagMcpServerAdapter` 也会复用同一套 `RagFilterExpressionResolver`，防止跨入口越权查询或读取其他租户图文数据。
- **`ai.rag.web.allowed-source-roots`**：限制 `/ingest` 与 `/ingest/preview` 通过 `sourcePath` 读取本地文件时的允许根目录白名单；未在白名单内的路径或目录穿越请求将被拒绝，生产环境推荐优先使用 `/ingest/upload` 上传文件或仅配置受控目录。

## 下一步建议

- 了解 `AiStream` 事件流生命周期与中间件体系：阅读 [AiStream 异步流与模型中间件](/docs/capabilities/models/ai-stream-and-middleware)
- 了解企业级 RAG 摄取、检索、引用与评测全貌：阅读 [Search and RAG 总览](/docs/capabilities/rag/overview)
- 回顾 Starter 自动装配全貌与 Bean 替换方式：阅读 [自动装配说明](/docs/integrations/spring-boot/auto-configuration) 与 [Bean 扩展与替换](/docs/integrations/spring-boot/bean-extension)

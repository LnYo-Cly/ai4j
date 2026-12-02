---
title: Spring Boot 快速开始
description: Spring Boot 接入 AI4J 的最短成功路径：引入 starter、配置 ai.*、注入 AiService 并发出第一个 ChatCompletion。
tags: [how-to]
---

# Spring Boot 快速开始
如果你还没跑通第一个 Spring Boot 请求，先读这一页。

## 1. 最短成功路径

这页只验证四件事：

1. 引入 `ai4j-spring-boot-starter`
2. 在 `application.yml` 里配置 `ai.*`
3. 注入 `AiService`
4. 发出第一个 `ChatCompletion`

如果这四步成立，说明：

- starter 已进项目
- 自动装配已生效
- 配置绑定已成立
- 容器里已经有可用的 AI4J Bean

## 2. 最小依赖（单个 Starter 兼容 Spring Boot 2 / 3 / 4）

最小依赖就是：

- `io.github.lnyo-cly:ai4j-spring-boot-starter`

同一个 starter 同时内置 Spring Boot 2（`spring.factories`）与 Spring Boot 3 / 4（`AutoConfiguration.imports`）自动装配入口，并通过 CI 的 Spring Boot 2.3 / 3.4 / 4.2 兼容性测试。这条路径默认建立在 `Core SDK` 已被 starter 带入容器的前提上，不需要你手动再拼一遍底层入口。

## 3. 最小配置

```yaml
ai:
  openai:
    api-key: ${OPENAI_API_KEY}
```

如果你的网络环境需要代理，再补 `ai.okhttp.*`。

这一步最核心的判断标准不是“字段背没背全”，而是：

- 配置是否真的进入 Spring 环境
- provider 最小必需字段是否已经具备

## 4. 最小调用

```java
@Autowired
private AiService aiService;

public String chatOnce(String userInput) throws Exception {
    IChatService chatService = aiService.getChatService(PlatformType.OPENAI);
    ChatCompletion req = ChatCompletion.builder()
            .model("gpt-4o-mini")
            .message(ChatMessage.withUser(userInput))
            .build();
    return chatService.chatCompletion(req)
            .getChoices().get(0).getMessage().getContent().getText();
}
```

这一段代码真正验证的是：

- Spring 已注入 `AiService`
- `AiService` 能按 `PlatformType` 取到服务
- 第一条模型请求已经能在业务 Bean 中跑通

## 5. 跑通之后怎么继续看

建议按这个顺序继续：

1. [Auto Configuration](/docs/integrations/spring-boot/auto-configuration)
2. [Configuration Reference](/docs/integrations/spring-boot/configuration-reference)
3. [Bean Extension](/docs/integrations/spring-boot/bean-extension)
4. [Common Patterns](/docs/integrations/spring-boot/common-patterns)

如果你还不清楚底层能力边界，再回去补：

1. [Core SDK / Overview](/docs/capabilities/overview)
2. [Core SDK / Service Entry and Registry](/docs/capabilities/service-entry)
3. [Core SDK / Model Access](/docs/capabilities/models/overview)

## 6. 没跑通时优先排什么

优先检查：

1. starter 是否真的引入
2. `ai.*` 配置是否被 Spring 读取
3. API Key / 网络 / 代理是否正常
4. 你拿不到 Bean，还是 Bean 能拿到但请求失败

如果是入口阶段问题，先回看：

- [排障指南](/docs/production/troubleshooting)
- [Configuration Reference](/docs/integrations/spring-boot/configuration-reference)

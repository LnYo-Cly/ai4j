package io.github.lnyocly.ai4j.cli.rpc;

import io.github.lnyocly.ai4j.cli.rpc.knowledge.KnowledgeDatasetModels;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Built-in settings section schemas exposed via {@code /settings} and rendered in AI4J Studio Settings.
 */
final class RuntimeSettingsSections {

    private RuntimeSettingsSections() {
    }

    static List<Map<String, Object>> build(List<String> availableShells,
                                           List<Map<String, Object>> pluginSections) {
        List<Map<String, Object>> sections = new ArrayList<Map<String, Object>>();

        sections.add(section("general", "通用与界面", "外观、过程折叠密度与工作区布局", "sliders", 10, Arrays.asList(
                selectField("theme", "主题", "选择浅色、深色或跟随系统界面风格", Arrays.asList("light", "dark", "system")),
                selectField("chatProcessMode", "过程折叠模式", "控制对话流中工具调用与思考的展示密度",
                        Arrays.asList("concise", "standard", "detailed", "expanded")),
                numberField("transcriptWidthPercent", "对话栏宽度 (%)", "居中阅读区域宽度比例（50–90）", 50, 90),
                boolField("autoOpenRightbar", "默认展开右侧工作区", "打开会话时自动展开文件/预览/任务 Dock")
        )));

        sections.add(section("appearance", "外观与皮肤", "桌面端 GUI 与终端 TUI 独立外观、参数化皮肤与主题导入导出", "palette", 12,
                Collections.<Map<String, Object>>emptyList()));

        sections.add(section("agent", "Agent 与上下文", "默认预设、大输出自动裁剪、上下文压缩与自动重试重连", "bot", 20, Arrays.asList(
                selectField("defaultPreset", "默认预设", "新建会话时的默认 Agent 预设",
                        Arrays.asList("standard", "harness", "ptc", "minimal", "creator")),
                boolField("retryEnabled", "自动重试与断流重连", "遇到 429 限流、5xx 过载或网络抖动时自动指数退避重连"),
                numberField("maxRetries", "最大自动重试次数", "单次模型请求的最大自动重试次数（默认 4 次）", 0, 10),
                numberField("retryInitialDelayMs", "初始重试退避 (ms)", "首次重试等待时长，后续按指数退避 + 抖动递增", 200, 10000),
                numberField("retryMaxDelayMs", "最大重试退避 (ms)", "单次重试等待的上限毫秒数（默认 15000）", 1000, 60000),
                boolField("retryMidStream", "流式中断自动重连", "输出中途断流（尚未触发工具调用前）自动清空半截流并重连重发"),
                boolField("teamCollaborationEnabled", "启用智能体团队协作", "允许在会话中调度 SubAgent、Agent Team 与协作通信工具"),
                boolField("a2uiEnabled", "启用 A2UI 交互式界面", "允许模型在合适场景自动生成原生交互卡片、指标汇总与结构化表单（关闭后仅使用 Markdown，不注入额外提示词）"),
                selectField("outputStyle", "输出风格", "auto（默认务实均衡，0 额外提示词）/ concise（极致精简）/ explanatory（附关键设计取舍与原理解释）",
                        Arrays.asList("auto", "concise", "explanatory")),
                numberField("toolPruneMaxChars", "工具输出裁剪阈值 (字符)", "超过该长度自动保头尾并落盘到 .ai4j/spill/", 2048, 65536),
                numberField("toolPruneHeadChars", "裁剪保留头部 (字符)", "保头字符数（默认 4096）", 512, 16384),
                numberField("toolPruneTailChars", "裁剪保留尾部 (字符)", "保尾字符数（默认 1024）", 256, 8192),
                boolField("autoCompactEnabled", "自动压缩开关", "上下文占用达到阈值时自动压缩历史对话以释放窗口空间"),
                numberField("autoCompactPercent", "自动压缩阈值 (%)", "上下文占用达到此百分比时建议或触发压缩", 50, 95)
        )));

        sections.add(section("harness", "Harness 治理与关单", "标准/严格关单策略与独立评审配置", "shield", 30, Arrays.asList(
                selectField("profile", "关单模式", "standard（默认无强制人工签名）或 strict（强制签名确认）",
                        Arrays.asList("standard", "strict")),
                boolField("autoReviewer", "自动派发独立评审", "Worker 提交后自动调用 closeout-reviewer 独立审计")
        )));

        Map<String, Object> shellSection = section("shell", "终端与 Shell 配置", "选择 bash 工具使用的 Shell 环境（自动检测本地可用终端）", "terminal", 35, Arrays.asList(
                selectField("profile", "Shell 配置档", "auto 自动选择最佳 Shell，或显式指定 git-bash / pwsh / powershell / cmd / wsl", availableShells)
        ));
        shellSection.put("availableShells", availableShells);
        sections.add(shellSection);

        sections.add(section("webSearch", "联网与搜索源", "默认开启，优先使用模型原生内置联网，并可配置 Tavily / SearXNG / Brave / Jina 等外部源", "globe", 40, Arrays.asList(
                boolField("searchEnabled", "启用联网检索", "总开关：默认开启，允许原生或客户端 web_search"),
                selectField("searchMode", "搜索优先级策略", "auto（优先模型原生 web_search/google_search，无原生时自动回落客户端源）/ native / client / off",
                        Arrays.asList("auto", "native", "client", "off")),
                selectField("searchProvider", "客户端搜索源", "无原生搜索或选择 client 时使用的后端（auto 按 Tavily → SearXNG → Brave → DuckDuckGo 自动选择）",
                        Arrays.asList("auto", "tavily", "searxng", "brave", "duckduckgo", "custom")),
                selectField("fetchProvider", "网页抓取源 (web_fetch)", "builtin（直连 HTML 清洗）/ jina（r.jina.ai Markdown）/ tavily（/extract）",
                        Arrays.asList("builtin", "jina", "tavily")),
                textField("tavilyApiKey", "Tavily API Key", "可选，留空时读取环境变量 TAVILY_API_KEY", true),
                textField("searxngUrl", "SearXNG Base URL", "自建 SearXNG 地址（如 http://127.0.0.1:8080），留空读 SEARXNG_URL", false),
                textField("braveApiKey", "Brave Search API Key", "可选，留空时读取环境变量 BRAVE_API_KEY", true),
                textField("customSearchUrl", "自定义搜索 URL", "支持 {query} 占位符的 JSON 接口", false),
                numberField("fetchTimeoutMs", "抓取超时 (ms)", "单次 HTTP 抓取最大等待时间", 2000, 60000),
                numberField("maxFetchChars", "抓取正文上限 (字符)", "单页返回给模型的最大正文字符数", 2000, 120000)
        )));

        sections.add(section("knowledge", "知识库检索", "默认开启，对话时自动按需检索已有知识集；无知识集时零开销，输入框输入 # 可快捷挂载知识集到当前会话", "book", 45, Arrays.asList(
                boolField("enabled", "启用知识库检索", "默认开启：新会话自动挂载当前所有可用知识集并按需检索"),
                selectField("retrievalMode", "默认检索触发方式", "TOOL_AUTO（由 Agent 按需调用知识库工具）/ PRE_RETRIEVE（每轮发送前自动预检索并注入上下文）",
                        Arrays.asList(
                                KnowledgeDatasetModels.SessionRetrievalMode.TOOL_AUTO.name(),
                                KnowledgeDatasetModels.SessionRetrievalMode.PRE_RETRIEVE.name()
                        ))
        )));

        sections.add(section("network", "网络与代理", "跟随系统代理并支持关代理自动切换重试，可按场景分别配置模型、插件下载与应用更新代理", "network", 48,
                Collections.<Map<String, Object>>emptyList()));

        sections.add(section("docParser", "文档解析与 MinerU", "解析 PDF / Office 文档时优先使用 MinerU 高精度排版与 OCR（支持云端 v4 精准解析、免 Key v1 轻量解析与自托管 /file_parse），按引擎隔离缓存并自动回落内置解析器", "file-text", 50, Arrays.asList(
                boolField("mineruEnabled", "启用 MinerU 解析引擎", "优先调用 MinerU 将 PDF / Office 文档转为结构化 Markdown（含页码锚点与图片提取）"),
                selectField("mineruMode", "MinerU 接入模式", "auto（自动识别：留空自定义地址走云端，填 /file_parse 走自托管）/ cloud（云端：有 Key 走 v4、无 Key 走 v1 免 Key）/ self-hosted（自托管 multipart）/ custom（自定义 JSON）",
                        Arrays.asList("auto", "cloud", "self-hosted", "custom")),
                textField("mineruBaseUrl", "云端 v4 精准解析地址（带 API Key）", "默认 https://mineru.net/api/v4（最大 200MB/200页，输出完整 Markdown + 坐标 + 图片）", false),
                textField("mineruLiteBaseUrl", "云端 v1 轻量解析地址（免 API Key）", "默认 https://mineru.net/api/v1/agent（免 Key、IP 限频，≤10MB/≤20页，输出 Markdown）", false),
                textField("mineruEndpoint", "自托管 / 自定义接口地址（可选）", "云端模式留空即可；自托管填 http://127.0.0.1:8000/file_parse，或填写自定义 JSON 接口", false),
                textField("mineruApiKey", "MinerU API Key（可选）", "留空时自动读取环境变量 MINERU_API_KEY / MINERU_TOKEN；均未配置时云端自动走免 Key v1 轻量路径", true)
        )));

        sections.add(section("security", "安全与隐私脱敏", "自动对工具输出与轨迹中的 API Key、Token 及可选个人隐私信息脱敏", "lock", 60, Arrays.asList(
                boolField("secretMaskEnabled", "启用技术密钥脱敏", "自动屏蔽 sk-*、ghp_*、AKIA*、Bearer JWT、私钥及密码字段（保留后 4 位便于排查）"),
                boolField("piiMaskEnabled", "启用个人隐私 (PII) 脱敏", "额外屏蔽手机号、身份证号、邮箱与银行卡号（默认关闭）")
        )));

        sections.add(section("models", "模型元数据与价格同步", "通过内置 models.dev 快照与 24h 异步镜像同步模型上下文、模态与定价信息", "cpu", 70, Arrays.asList(
                boolField("modelsDevSyncEnabled", "启用 models.dev 后台同步", "每 24 小时使用 ETag 异步刷新模型上下文、推理能力与价格表"),
                textField("modelsDevMirrorUrl", "models.dev 镜像地址", "默认 https://models.dev/api.json，可配置国内镜像地址", false)
        )));

        sections.add(section("ragModels", "知识库向量与重排模型", "可选配置 Embedding 与 Reranker；未配置 Embedding 时本地知识库自动以纯 BM25 词法索引运行", "database", 75,
                Collections.<Map<String, Object>>emptyList()));

        if (pluginSections != null && !pluginSections.isEmpty()) {
            sections.addAll(pluginSections);
        }
        return sections;
    }

    private static Map<String, Object> section(String id, String title, String description, String icon,
                                               int order, List<Map<String, Object>> fields) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("id", id);
        m.put("namespace", id);
        m.put("title", title);
        m.put("description", description);
        m.put("icon", icon);
        m.put("order", Integer.valueOf(order));
        m.put("source", "builtin");
        m.put("fields", fields);
        return m;
    }

    private static Map<String, Object> selectField(String key, String label, String description, List<String> options) {
        Map<String, Object> f = new LinkedHashMap<String, Object>();
        f.put("key", key);
        f.put("label", label);
        f.put("description", description);
        f.put("type", "select");
        f.put("options", options);
        return f;
    }

    private static Map<String, Object> numberField(String key, String label, String description, int min, int max) {
        Map<String, Object> f = new LinkedHashMap<String, Object>();
        f.put("key", key);
        f.put("label", label);
        f.put("description", description);
        f.put("type", "number");
        f.put("min", Integer.valueOf(min));
        f.put("max", Integer.valueOf(max));
        return f;
    }

    private static Map<String, Object> boolField(String key, String label, String description) {
        Map<String, Object> f = new LinkedHashMap<String, Object>();
        f.put("key", key);
        f.put("label", label);
        f.put("description", description);
        f.put("type", "boolean");
        return f;
    }

    private static Map<String, Object> textField(String key, String label, String description, boolean secret) {
        Map<String, Object> f = new LinkedHashMap<String, Object>();
        f.put("key", key);
        f.put("label", label);
        f.put("description", description);
        f.put("type", secret ? "password" : "string");
        return f;
    }
}

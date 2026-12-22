# ARCHITECTURE.md — Nyral 架构说明

> 规模按 v2.21.0（2026-12-22）的工作区更新：`app/src/main/java` 共 380 个 Kotlin 文件、69,106 行（非空非注释 54,836 行），Manifest 注册 35 个 Activity。架构叙述主体仍是 v2.15.0 时整理的，这一轮补了 Termux、后台进程和一次性提醒，记忆日记等更早新增的部分还没补全，别把它当完整现状。

## 1. 顶层结构

| 位置 | 职责 | 规模 |
|---|---|---|
| `io/github/aixtin/nyral/MainActivity.kt` | 主界面装配：视图树、侧栏、标题栏、输入栏、发送入口 | 976 行 |
| `io/github/aixtin/nyral/MainActivity*.kt` | 主界面按域拆分：初始化、聊天装配、输入、面板、手势、气泡、滚动、键盘、附件选择、原始文本、安全面板、状态下拉等 | 30 个文件（含本体） |
| `io/github/aixtin/nyral/ChatFlowController.kt` | 一次发送的编排：落库 → 建流式行 → 调引擎 → 回调分派 → 收尾 | — |
| `io/github/aixtin/nyral/StreamUiBridge.kt` | 引擎回调到 UI 的桥：思考、工具、正文、收尾、错误全分支 | 430 行 |
| `io/github/aixtin/nyral/ChatSessionState.kt` | 会话状态机：收编流式字段 | — |
| `io/github/aixtin/nyral/render/` | 消息渲染：切段、建 View、原地更新、表格 | 14 个文件 |
| `all/LocalEngine.kt` | 工具注册表、请求组装、SSE 解析、工具循环、重试与超时 | 998 行 |
| `all/LocalEngineChat.kt` | 对话主流程与请求体构建 | 364 行 |
| `all/ToolExecutor.kt` | 工具分发、参数归一、静默预授权硬闸、确认框组装、browser 系列 | 723 行 |
| `all/NyralApp.kt` | Application：崩溃兜底、ANR 心跳、全局初始化 | 504 行 |
| `all/` 其余文件 | 功能域实现，`all/` 共 312 个文件 | — |

## 2. 启动与单轮对话链路

```
NyralApp.onCreate
  ├─ 崩溃文件落盘 / 冷启动导出 / ANR 心跳
  └─ 友盟（使用者同意隐私政策后）
        │
GuideActivity（guide_done=false）── 四步引导 ──▶ MainActivity
        │
MainActivity.setup*
  ├─ MainActivitySetupInit     视图树与基础状态
  ├─ MainActivitySetupChat     会话列表、气泡容器
  ├─ MainActivitySetupInput    输入栏三态、附件行、门禁按钮
  ├─ MainActivitySetupPanels   侧栏 / 汉堡面板 / 浏览器覆盖层
  └─ MainActivitySetupGestures 抽屉与浏览器手势
        │ 发送
ChatFlowController
  ├─ 消息落库（memory.db）
  ├─ StreamUiBridge 建流式行
  └─ LocalEngine.streamOnce
        ├─ 请求：system 提示（人设 + 记忆索引 + 时间）+ 历史窗口 + tools
        ├─ SSE：StreamPipeline 行解析 → StreamSanitizer 清洗 → 思考/正文/tool_calls 分流
        ├─ tool_calls → ToolExecutor.executeTool → role=tool 回填 → 下一轮（上限 40）
        └─ 收尾：StreamTail 补尾 → 落库 → MemoryKeeper 归档
              │
        render：SegmentSplitter 切段 → SegmentStreamApplier 按 stableKey 求前缀 diff
```

## 3. 工具层

- 注册表在 `LocalEngine.toolRegistry`，共 26 个 `ToolSpec`；参数为 JSON Schema，按 OpenAI function calling 下发。
- 请求侧白名单：`BUILTIN_TOP_N = 13`（12 个常驻 + `tool_detail` 本身），冷门工具由 `tool_detail` 临时激活；MCP 工具按热度常驻 `MCP_TOP_N = 4`，其余只给索引。
- 循环约束：`MAX_TOOL_CALLS = 40`、单次输出 60,000 字符、首内容 90s / 停滞 120s / 单轮 600s、请求级重试 3 次。
- `ToolCallPairer` 保证 `tool_calls` 与 `role=tool` 严格配对；`StreamSanitizer` 剥离正文中泄漏的工具标签。
- `ToolHotStore` 按调用频率与最近使用排序，计数每 7 天乘 0.6；`PatternStore`（`pattern.db`）记录任务指纹对应的成功工具序列，命中时作为提示注入。
- `CapabilityScope` 按只读 / 写域裁剪下发集合，`security_set` 等特权工具不下发给模型。
- 模型不支持 `tools` 时降级为文本协议（`TOOL:` / `<tool_call>`），旧工具名有映射表。

## 4. 渲染

`render/` 是独立渲染栈，流式与收尾共用同一套实现：

| 文件 | 职责 |
|---|---|
| `ContentRenderer.kt` | 渲染接口：切段、建 View、原地更新 |
| `SegmentSplitter.kt` | 把 Markdown 前缀切成段落 / 表格 / 代码段 |
| `MarkdownContentRenderer.kt`、`MarkdownSegment.kt` | 普通段落走 Markwon |
| `TableScanner.kt`、`TableFiller.kt`、`TableCellSource.kt`、`TableSegmentView.kt` | 表格识别、列宽、自绘横滑容器 |
| `TextSegmentView.kt` | 文本段视图复用 |
| `SegmentStreamApplier.kt` | 每次重切当前前缀，按 stableKey 做公共前缀 diff，仅更新末段 |
| `CjkEmphasisFix.kt`、`Dimens.kt` | 中文强调符修复、尺寸常量 |

## 5. BrowserPage（浏览器覆盖层）

单文件拆成 15 个文件，主类 169 行，只保留状态、生命周期与粘合：

| 文件 | 职责 | 行数 |
|---|---|---|
| `BrowserPage.kt` | 状态字段、生命周期、init 粘合 | 169 |
| `BrowserPageWindow.kt` | 覆盖层窗口定位（标题栏下、输入栏上） | 136 |
| `BrowserPageInitWeb.kt` | WebView 配置、Client、JS 桥注册 | 101 |
| `BrowserPageRootUi.kt` | root 容器、takeover、汉堡面板骨架 | 70 |
| `BrowserPageScan.kt` | 注入扫描器，收集可见可交互元素 | 228 |
| `BrowserPageJsBridge.kt` | JS 桥：元素、动作结果、页面文本回调 | 83 |
| `BrowserPageClick.kt` / `BrowserPageClickJs.kt` | 点击闭环：重定位、遮挡检测、触摸注入、结果确认 | 239 / 219 |
| `BrowserPageActions.kt` | open / scan / text / scroll / click / type / upload 等动作 | 238 |
| `BrowserPageEngines.kt` | 引擎交互、加载流程、引擎列表 | 388 |
| `BrowserPageEngineMeta.kt` | 引擎元信息 | 64 |
| `BrowserPageHamburger.kt` | 汉堡菜单与选项 | 249 |
| `BrowserPageSync.kt` | 登录态同步、Cookie 落盘 | 144 |
| `BrowserPageThinkUi.kt` | 思考页签与步骤播报 | 104 |
| `BrowserPageHighlightNav.kt` | 高亮圈与滚动跟随 | 73 |

手势以 `BrowserSlideController` 为准：双击屏幕右缘 32dp 内开 / 关（420ms 判定窗、30dp 容差），左右滑禁用；汉堡面板由控件开关、展开后全屏右滑收起。

## 6. 其余功能域

- **记忆**：`MemoryDb*`（schema、会话、消息、检索、pending）、`MemoryKeeper`（归档）、`MemoryEmbedder` + `BertTokenizer`（bge-small 量化 ONNX，首次启动按签名清单下载）、`MemoryGate`（检索门控）、`MemoryTools`（`memory_search`）。
- **知识库**：`KnowledgeBaseDb`、`KnowledgeSinker`（回复后游标沉淀）、`KnowledgeUi` 与书 / 条目 / 回收站 / 审计四类页面。
- **附件与产物**：`AttachmentRoute`（魔数分流）、`AttachmentMedia`、`AttachmentSender`（直发与降级）、`ArtifactStore` / `ArtifactViewer*`。
- **定时任务**：`TimerTaskDb`、`TimerScheduler`（每日重复与一次性提醒共用一套触发解析，落库都是中文规范形）、`TimerDispatch`、`TimerBootJobService`、`TimerReconciler`（对账只报粗粒度结论）、`TimerRecovery`、`TimerRunsDb`、`TaskService`。
- **Termux 与本机执行**：`ScriptEngine` 是唯一分流口，黑名单和确认在分流之前过完，两个后端共用同一套门禁。`RootSu` 管 root 的视野（`su -M` 全局视图，探一次记下来）；`TermuxShell` 管官方 RUN_COMMAND 通道、配置清单和看守脚本，`TermuxRoot` 管 root 桥（进环境、降回 Termux 身份），`TermuxChannel` 判断该走哪条、冷了怎么办，`TermuxSetup` 管现装与中断续走，`TermuxMirror` 管下载源探速和换源弹窗，`TermuxWatch` 与 `DownloadWatch` 是长命令和下载的看门狗。探速只有一套实现，现装和换源共用，免得同一个源在两个流程里测出两个说法。
- **后台进程**：`BgProcs` 一份登记册加巡逻，执行层在命令返回时清自己的进程组。巡逻靠通道采样 `/proc/<pid>/stat`，通道冷了就跳过这一轮，不为巡逻去搅动使用者的小窗。
- **安全**：`SecurityConfig`（三档门禁、票据、只读 SSH 判定）、`ToolExecutor.silentDenied`（静默预授权独立硬闸，排在档位前面）、`ScriptRefs`（命令引用的脚本文件，黑名单和确认框共用同一份识别）、`SecurityUi`（阻塞式确认底座，工具执行 / 建任务 / 提问 / 换源共用）、`SecurityConfirmReceiver`（通知确认）、审计类页面。
- **MCP**：`McpClientManager`（Streamable HTTP 客户端）、`McpServer`（手机端只读服务）、`McpConfigStore`。
- **调试**：`DebugServer` + `DebugHttp` + `DebugRoutes`（41 个 `/v1/*` 端点，其中 36 个有 Kotlin 对照路由表；仅 debug）。

## 7. 数据文件

| 路径 | 内容 |
|---|---|
| `databases/memory.db` | 会话、消息、记忆与向量、待归档队列 |
| `databases/timer.db` | 定时任务与运行台账 |
| `databases/knowledge.db` | 书 / 章 / 条目、游标、审计 |
| `databases/pattern.db` | 任务指纹与工具序列 |
| `shared_prefs/*` | 厂商配置、门禁档位、外观、人设 |
| `files/attachments/` | 附件与产物实体 |
| `files/audit/` | 删除前快照 |
| `Download/Nyral_work/` | 工作目录 |

## 8. 遗留耦合

- 最大文件是 `DiaryActivity.kt`（1,762 行，整本记忆日记），其次 `LocalEngine.kt`（998 行）和 `MainActivity.kt`（976 行）。MainActivity 装配与交互仍混在一起，继续按 `MainActivitySetup*` / `MainActivity*` 拆分。
- Termux 那一串文件靠返回值文本沟通状态（`[Termux 未配置: …]` 这类前缀），因为这些话本来就是写给模型转述的。代价是内部判断也得认前缀，改文案时要连判断一起看。
- `LocalEngine` 与 `ToolExecutor` 共享注册表与回调，边界靠约定维持，尚未抽接口。
- 浏览器 JS 桥直接操作 `BrowserPage` 的 elements / 高亮状态，拆分时须保留接收者语义。

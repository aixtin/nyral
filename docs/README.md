# Nyral · 开发者文档

> 面向开源社区的开发者文档，与仓库根 README（面向使用者）互补。本文档专注工程结构、构建发布、架构决策与模块说明。

## 文档索引

| 文档 | 内容 |
|---|---|
| [架构决策记录（ADR）](./ADR-架构决策记录.md) | 17 条架构决策：背景 → 方案 → 取舍 → 结论 |
| [MCP 使用与自建](./MCP.md) | 客户端接入、手机端只读 MCP Server、排查 |
| [编译指南](./BUILD.md) | 工具链、日常构建、四关验证、构建参数、常见编译问题 |
| [架构说明](../ARCHITECTURE.md) | 顶层结构、单轮对话链路、模块边界 |
| 本文档 | 模块清单、构建与发布流程 |

---

## 工程结构

源码：主包 `app/src/main/java/io/github/aixtin/nyral/` 放入口、会话、渲染；功能域按子包分在 `app/src/main/java/io/github/aixtin/nyral/` 下（chat/tools/memory/browser/settings/model/voice/files/tasks/gate/app/web/works/debug/update，见 AGENTS.md 包结构表）。合计 380 个 Kotlin 文件、69,106 行，Manifest 注册 35 个 Activity。

### 引擎与对话

| 载体 | 职责 |
|---|---|
| `model/LocalEngine.kt`（998 行） | 工具注册表（26 个 `ToolSpec`）、请求组装、SSE 解析、工具循环（上限 40）、超时与重试、MCP 工具合并 |
| `model/LocalEngineChat.kt`（364 行） | 对话主流程、请求体与上下文构建 |
| `chat/StreamPipeline.kt`、`StreamSanitizer*.kt`、`StreamTail.kt` | 流式行解析、正文清洗、收尾补尾 |
| `tools/ToolExecutor.kt`（723 行） | 工具分发、参数归一、静默预授权硬闸、确认框组装、browser 系列 |
| `tools/ToolInteractive.kt` | `ask_user` 与 `timer_task_create`（每日 / 一次性、危险工具逐项批准） |
| `MainActivity.kt`（976 行） | 主界面装配：视图树、侧栏、标题栏、输入栏、发送入口 |
| `MainActivitySetupInit.kt` / `SetupChat` / `SetupInput` / `SetupPanels` / `SetupGestures` | 启动装配：基础状态、会话与气泡容器、输入栏、面板、手势 |
| `MainActivityChatAppend.kt` / `RichBubble` / `VideoBubbles` / `Rows` / `Scroll` / `RotationFollow` / `Ime` | 消息上屏、富文本与视频气泡、行构建、滚动、旋转逐帧补底、键盘 |
| `ChatFlowController.kt` | 一次发送的编排：落库 → 建流式行 → 调引擎 → 回调 → 收尾 |
| `StreamUiBridge.kt`（430 行） | 引擎回调到 UI：思考、工具、正文、收尾、错误全分支 |
| `ChatSessionState.kt` | 会话状态机：收编流式字段 |
| `chat/InputBarMemDot.kt` | 输入栏记忆召回状态点（骨架，真实检索尚未接入） |

### 渲染

| 载体 | 职责 |
|---|---|
| `render/ContentRenderer.kt` | 渲染接口：切段、建 View、原地更新 |
| `render/SegmentSplitter.kt` | Markdown 前缀切段（段落 / 表格 / 代码） |
| `render/MarkdownContentRenderer.kt`、`MarkdownSegment.kt` | 普通段落走 Markwon |
| `render/TableScanner.kt`、`TableFiller.kt`、`TableCellSource.kt`、`TableSegmentView.kt` | 表格识别、列宽、自绘横滑容器 |
| `render/SegmentStreamApplier.kt` | 按 stableKey 求公共前缀 diff，仅更新末段 |
| `render/TextSegmentView.kt`、`CjkEmphasisFix.kt`、`Dimens.kt` | 文本段复用、中文强调符修复、尺寸常量 |

### 安全

| 载体 | 职责 |
|---|---|
| `gate/SecurityConfig.kt` | 三档门禁（strict / auto / off）、危险分级、同参数 5 分钟票据 |
| `gate/SecurityUi.kt` | 阻塞式确认 UI（2 分钟超时按拒绝） |
| `gate/SecurityConfirmReceiver.kt` | 通知栏允许 / 拒绝 |
| `tools/ScriptEngine.kt` | js_run（Rhino + ClassShutter）/ sh_run 唯一分流口：危险命令拦截连脚本文件一起过，确认在分流之前 |
| `tools/ScriptRefs.kt` | 命令引用的脚本文件识别与读取；黑名单、确认框、后台识别共用同一份 |
| `tools/RootSu.kt` | root 的视野：`su -M` 全局视图探测与缓存，退回普通 `su` 时调用方知道自己半瞎 |
| `tools/BgProcs.kt` | 后台登记册（租约 / 日志 / 长计算）与巡逻，含逃逸识别和升权判定 |
| `gate/SecurityCenterActivity.kt`、`AuditActivity.kt` | 安全中心与审计页 |

### 模型配置

| 载体 | 职责 |
|---|---|
| `model/ApiConfig.kt` / `MemoryApiConfig.kt` | 供应商、模型能力表、鉴权方式、Key 加密 |
| `model/ModelEditActivity.kt` | 自定义模型编辑 |
| `model/GenConfig*.kt`、`GenTools.kt` | AI 生图配置与 `gen_image` |

### 记忆与知识库

| 载体 | 职责 |
|---|---|
| `memory/MemoryDb*.kt` | SQLite：schema、会话、消息、检索、pending |
| `memory/MemoryKeeper.kt` | 归档、摘要、原子消费 |
| `memory/MemoryEmbedder.kt` + `BertTokenizer.kt` | bge-small 量化 ONNX 端内向量 |
| `memory/MemoryGate.kt`、`MemoryTools.kt` | 检索门控、`memory_search` |
| `all/KnowledgeBaseDb.kt`、`KnowledgeSinker.kt`、`KnowledgeUi.kt` | 知识库存储、游标沉淀、页面 |

### Termux

| 载体 | 职责 |
|---|---|
| `tools/TermuxShell.kt` | 官方 RUN_COMMAND 通道、状态判定与配置清单、看守脚本、装包环境默认值、日志文件回传与取消信号 |
| `tools/TermuxRoot.kt` | root 桥：静默复活、进 Termux 的挂载命名空间、降回它的身份，降不回去就拒绝 |
| `tools/TermuxChannel.kt` | 该走哪条通道、冷了怎么办、落盘记录算不算配好过 |
| `tools/TermuxSetup.kt`（738 行） | 现装与中断续走：探速选源、下载续传、钉住的校验锚点、系统安装器 / root 静默安装、配源授权、装 Python。root 全自动链路还没真机全验 |
| `tools/TermuxMirror.kt` | 装包前的下载源探速、换源弹窗、备份切换与验证回滚；配置看不懂就不动 |
| `tools/TermuxWatch.kt`、`files/DownloadWatch.kt` | 长命令看门狗（进度 / 静默 / 爬行）与通用下载速度看门狗（换源续传、停下来商量） |

### SSH / 工作目录

| 载体 | 职责 |
|---|---|
| `tools/SshTools.kt`、`SshConfigStore.kt` | JSch：密码 / 私钥 / 跳板机，Ed25519 走 BouncyCastle |
| `tools/FileTools.kt` | 远端文件：list / read / info / write / upload / download |
| `files/WorkDir.kt`、`WorkTools.kt` | 本地工作目录 `Download/Nyral_work` |

### 联网 / 浏览器

| 载体 | 职责 |
|---|---|
| `tools/WebTools.kt` | `web`：search（搜狗移动端 → 必应 RSS → 必应网页 → 百度）/ fetch / download，SSRF 防护 |
| `browser/BrowserPage*.kt`（15 个文件） | 主界面内的浏览器覆盖层：扫描、点击闭环、引擎、汉堡面板、高亮、登录态 |
| `all/BrowserSlideController.kt` | 双击右缘 32dp 开关，滑动手势禁用 |
| `tools/UiControlService.kt` | 无障碍服务：前台窗口节点树、点击、输入、截图 |

### 语音

| 载体 | 职责 |
|---|---|
| `voice/VoiceSpeaker.kt` | 朗读编排：整轮收完再合成 / 流式边生成边读、按句入队、代际计数器作废过期回调、音频焦点统一释放、系统引擎逐个回退、缓存回收 |
| `voice/DeepSeekTts.kt`、`DeepSeekTtsStream.kt` | 官方语音：流式 HTTP / WebSocket PCM 边收边写入 AudioTrack、磁盘缓存与上限清理 |
| `TtsStreamText.kt`、`TtsStreamWatchdog.kt`、`PcmTrackWriter.kt` | 流式 TTS：流式文本切句、超时看门狗、PCM 实时写轨道 |
| `voice/VoiceState.kt` | 全局播放态（是否出声 + 正在念哪一行），顶栏与气泡据此点亮 |
| `voice/VoiceConfig.kt`、`voice/VoiceUi.kt` | 引擎 / 音色 / 语速 / 朗读长度 / 流式 TTS 开关配置与设置卡片 |

### 附件与产物

| 载体 | 职责 |
|---|---|
| `files/AttachmentRoute.kt` | 魔数嗅探后按真实类型分流 |
| `files/AttachmentMedia.kt`、`AttachmentSender.kt` | 图片压缩、视频 / 音频直发与降级 |
| `files/AttachmentStore.kt` | 落库与大小限制 |
| `files/DocTextExtractor.kt`、`PdfTextExtractor.kt` | Office / 压缩包 / PDF 文本提取 |
| `files/FileAuditStore.kt`、`FileAuditActivity.kt` | 删除前快照与审计 |
| `works/ArtifactStore.kt`、`ArtifactViewer*.kt` | 产物登记、查看、导出 |

### 定时任务

| 载体 | 职责 |
|---|---|
| `tasks/TimerTaskDb.kt`、`TimerRunsDb.kt`、`TimerTaskUi.kt` | 任务表、运行台账、列表 |
| `tasks/TimerScheduler.kt`、`TimerDispatch.kt` | 每日与一次性触发的解析和归一、`setAlarmClock` 排布、slot 原子占位 |
| `tasks/TimerBootJobService.kt`、`TimerReconciler.kt`、`TimerRecovery.kt` | 15 分钟兜底 Job、宽限对账（上报只留任务类别与时长量级）、补跑与一次性提醒的迟到补响 |
| `tasks/TimerTaskActivity.kt` / `TimerTaskEditActivity` / `TimerTaskDetailActivity` / `TimerHealthActivity` | 列表 / 编辑 / 详情 / 体检四页 |
| `tasks/TaskService.kt`、`TaskRun.kt`、`TaskFgs.kt` | 执行前台服务、运行、保活通知 |

### 调试 / MCP

| 载体 | 职责 |
|---|---|
| `Diag.kt` | 全局诊断日志：logcat 与自有文件双写（`/sdcard/Nyral/logs/app/diag.log`，6MB×4 滚动）、按 tag 限流、崩溃前 flushSync 保证现场落盘 |
| `debug/DebugServer.kt`、`DebugHttp.kt`、`DebugRoutes.kt` | 仅 debug 的 HTTP 服务，41 个 `/v1/*` 端点（其中 36 个有 DebugRoutes 对照表），`X-Auth-Token`（兼容 Bearer） |
| `tools/McpClientManager.kt`、`McpConfigStore.kt` | MCP 客户端（Streamable HTTP）与配置加密；`loaded` 表成功加载、全失败 30s 退避重试、服务名强制 ASCII |
| `tools/McpTools.kt` | `mcp_config` 工具：MCP 服务自助接入（add/list/test/del），add/del 弹原生对话框二次确认，静默任务不可调 |
| `tools/McpServer.kt` | 手机端只读 MCP Server（`/mcp`，3 个工具） |

### 其他页面

`settings/GuideActivity.kt`、`Agreements.kt`、`PermissionsActivity.kt`、`PermCatalog.kt`、`SettingsActivity.kt`、`AboutActivity.kt`、`UserProfileActivity.kt`、`Theme.kt`、`ThemeManager.kt`、`BackupManager.kt`。

### 资源

- `app/src/main/assets/`：`home.html`、`logo.png`（无模型文件）。
- bge 模型不打包：首次启动按签名清单从 Gitee / GitHub 下载到私有目录。
- `app/src/main/res/`：布局、图标、动效、`values` / `values-en` 文案。

---

## 构建

### 前置要求

| 项 | 要求 |
|---|---|
| JDK | 17 |
| Gradle | 8.13（仓库含 gradlew） |
| Android SDK | 36（compileSdk / targetSdk） |
| 目标设备 | Android 12+（minSdk 31）、arm64-v8a |

### 命令

```bash
./gradlew :app:compileDebugKotlin --console=plain
./gradlew :app:testDebugUnitTest --console=plain
./gradlew :app:assembleDebug
./gradlew :app:assembleRelease   # 需 keystore.properties
```

构建参数：`-PnyralAbi`、`-PdbgSuffix`、`-PsignDebugRelease`、`-Dnyral.fuzz.iters`、`-Probolectric.localM2`。

装机：

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

日常端到端验证也可用 DebugServer（`POST /v1/chat` SSE）。

---

## 发布流程（维护者）

1. 代码收口到 `main`，提交信息用 `feat:/fix:/docs:/i18n:` 前缀
2. `./gradlew :app:assembleRelease` 产出正式签名 APK
3. `git push`
4. 打 tag：`git tag v2.x.y && git push origin v2.x.y`（版本号必须递增）
5. 创建 GitHub / Gitee Release，附 APK 与 SHA256
6. 改动涉及架构决策时追加 ADR 条目并更新索引

### 许可合规

- 主许可 MIT；第三方成分与边界见根目录 `THIRD_PARTY_NOTICES.md`，`.github/ci/license-check.py` 里友盟与 junrar 是显式登记的已知例外。Termux 是 GPLv3 的独立应用，不进 APK，使用者同意后才从上游下载原包并通过公开接口调用，边界在同一份声明里。
- `rhino`（MPL-2.0）与 `junrar`（UnRAR freeware）属受限许可，声明随 jar 内嵌；junrar 仅用于解压。

---

## 架构决策摘要

完整内容见 [ADR](./ADR-架构决策记录.md)，当前 17 条：

| # | 决策 | 状态 |
|---|---|---|
| 001 | 引擎技术路线：借鉴开源 + 自写核心 | 已采纳 |
| 002 | 推理路线：放弃本地 GGUF，统一云端 OpenAI 兼容 API | 已采纳 |
| 003 | 工具调度：文本协议 → 原生 function calling | 已采纳 |
| 004 | 长期记忆：端内自托管三级体系 | 已采纳 |
| 005 | 单体治理：巨型 Activity 渐进式拆分 | 已采纳 |
| 006 | 会话持久化：退后台兜底落库 | 已采纳 |
| 007 | UI 渲染容器：RecyclerView 改造尝试与回退 | 已回退 |
| 008 | 语音输入：AudioRecord + PCM → WAV | 已采纳 |
| 009 | 上下文治理：消息窗口化 + 注入截断 | 已采纳 |
| 010 | 交互双模式：聊天 vs Agent | 已采纳 |
| 011 | 调试通道：内置 HTTP 调试服务 | 已采纳 |
| 012 | 过程可视化：透明悬浮迷你终端 | 已下线（2026-11-29 移除） |
| 013 | 数据存储：Android 作用域存储适配 | 已采纳 |
| 014 | 表格渲染：气泡内独立 TableView 块化 | 已采纳 |
| 015 | 渲染结果落库：mdCache → rendered → 现场渲染 | 已采纳 |
| 016 | MainActivity 功能域横向拆分 | 已采纳 |
| 017 | 安全门禁 v2：阻塞式确认 + 票据窗口期 | 已采纳 |

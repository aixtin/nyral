---
AIGC:
    Label: "1"
    ContentProducer: 001191440300708461136T1XGW3
    ProduceID: dde0bd45bc80f76ab27dc0d7783eab7c_3d9b9783d39a11f1a97752540064ee0f
    ReservedCode1: fLxKqip1G0P2KOQp5SUfto2mzj5VqfK0o18H/JFkeKAcooQtdqVMUDtBI1lHZCCu4Hd999t+VvWeHYeQFPskEMYYHhlKRLMeFSvVtfvserFKq4OIGtZUqNJ6r06opiRaorvRWf1qEjSwOydJMkhYjFYsKsagsjSO/1CFPuTKW+9iBi8HyvD42yCLqXU=
    ContentPropagator: 001191440300708461136T1XGW3
    PropagateID: dde0bd45bc80f76ab27dc0d7783eab7c_3d9b9783d39a11f1a97752540064ee0f
    ReservedCode2: fLxKqip1G0P2KOQp5SUfto2mzj5VqfK0o18H/JFkeKAcooQtdqVMUDtBI1lHZCCu4Hd999t+VvWeHYeQFPskEMYYHhlKRLMeFSvVtfvserFKq4OIGtZUqNJ6r06opiRaorvRWf1qEjSwOydJMkhYjFYsKsagsjSO/1CFPuTKW+9iBi8HyvD42yCLqXU=
---





<div align="center">

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/logo.png">
  <img src="docs/logo-light.png" width="96" height="96" alt="Nyral logo">
</picture>

# Nyral

### 跑在 Android 上的开源个人智能体

**对话 · 端侧长期记忆 · SSH 远程操作 · 能自己开浏览器的 Agent，全在手机里**

[English](README.md) | 中文

![license](https://img.shields.io/badge/license-MIT-blue)
![platform](https://img.shields.io/badge/Android-12%2B%20%C2%B7%20arm64-3DDC84)
![release](https://img.shields.io/badge/release-v2.15.0-brightgreen)
[![stars](https://img.shields.io/github/stars/aixtin/nyral?style=social)](https://github.com/aixtin/nyral/stargazers)
[![last commit](https://img.shields.io/github/last-commit/aixtin/nyral/main?label=%E6%9C%80%E8%BF%91%E6%8F%90%E4%BA%A4)](https://github.com/aixtin/nyral/commits/main)

[**下载 APK**](../../releases/latest) ｜ [APKPure](https://apkpure.com/p/io.github.aixtin.nyral) ｜ [官网](https://atin.asia/nyral/) ｜ [五分钟上手](#-五分钟上手) ｜ [能做什么](#-它能做什么) ｜ [项目状态](#-项目状态)

> **仅认官方渠道：** 请从 [GitHub Releases](../../releases/latest) 或 [Gitee Releases](https://gitee.com/aixtin/Nyral/releases) 页面下载 APK；[APKPure](https://apkpure.com/p/io.github.aixtin.nyral) 上的安装包由开发者本人上传（官方镜像），同样可用。除此之外的第三方镜像站安装包未经我们构建与校验，请勿轻信。项目主页：[atin.asia/nyral](https://atin.asia/nyral/)。

</div>

<p align="center">
  <img src="docs/screen-welcome.jpg" width="238" alt="Nyral 欢迎页">
  &nbsp;&nbsp;&nbsp;&nbsp;
  <img src="docs/screen-chat2.jpg" width="238" alt="Nyral 聊天模式">
  &nbsp;&nbsp;&nbsp;&nbsp;
  <img src="docs/screen-agent.jpg" width="238" alt="Nyral Agent 模式">
</p>

<p align="center"><sub>欢迎页 &nbsp;｜&nbsp; 聊天模式 &nbsp;｜&nbsp; Agent 模式（工具调用）</sub></p>


---

> **先说清楚一件事：本地优先 ≠ 本地模型。**
> Nyral 不会把几十 GB 的大模型塞进手机里跑。你的对话、记忆、文件全部留在手机本地 SQLite，推理走你自己填的 API Key（OpenAI 兼容端点或自建服务）。无账号、无注册、无追踪。

## ✨ 它能做什么

| 能力 | 说明 |
| --- | --- |
| 🧠 **端侧长期记忆** | bge-small ONNX 语义向量 + 关键词 LIKE 双路召回，跨会话记得你说过什么，原文不出手机 |
| 🛠️ **32 个内置工具** | 联网搜索与抓取、SSH 远程执行（支持跳板机）、本机 Shell、自研 Agent 浏览器、无障碍操作第三方 App、PDF/图片/音视频按需读取、定时岗位、AI 生图 |
| 🌐 **自研 Agent 浏览器** | AI 自己开网页、点按钮、填表单、读页面，遇到验证码一键交还给你 |
| 🔌 **多模型任选** | MiMo / DeepSeek / GLM / 任意 OpenAI 兼容端点，可按对话切换，Key 自己拿着 |

## 🚀 五分钟上手

1. 装好 APK 后，进入「设置 → 模型配置」，填任意 OpenAI 兼容端点的 **Base URL + API Key**（这一步不填，App 无法对话）
2. （可选）「SSH 配置」添加远程主机：密码或私钥（ED25519 需 BC 支持，已内置），可配跳板机
3. 直接开始对话；AI 会按需调用工具，工具调用过程在气泡内折叠展示
4. 长期记忆自动归档，无需手动操作；说"记住 xxx"会立即归档

---

## 📝 实战文章

把 Nyral 的后台生存工程实践写成的一系列实战长文（后台保活、定时岗位、灵动岛/Live Updates）：

- 掘金：[移动智能体的安卓生存法则：厂商收权时代下个人 Agent 的后台保活、定时岗位与灵动岛实战](https://juejin.cn/post/7702914241569472547)
- 知乎：[移动智能体的安卓生存法则：厂商收权时代下个人 Agent 的后台保活、定时岗位与灵动岛实战](https://zhuanlan.zhihu.com/p/2100298508075062070)
- B 站：[移动智能体的安卓生存法则：厂商收权时代下个人 Agent 的后台保活、定时岗位与灵动岛实战](https://www.bilibili.com/opus/1265696668531032098)

---


## 📖 项目简介

Nyral 是一款运行在 Android 上的开源个人智能体（Agent）：把大模型对话、本地长期记忆、SSH 远程操作、联网工具和语音/附件多模态收进一个 App。数据默认留在设备本地——无账号、无广告 SDK、无行为追踪；集成的唯一三方 SDK（友盟+，用于统计/崩溃监测/推送）在你同意应用内隐私政策后才初始化；模型与工具完全由你掌控，自带 API Key 或自建端点。

> 隐私优先 · 模型按需选 · 开源 · 免 Root · 无账号

## 🧩 核心特性

**对话与模型**
- 多供应商按需切换：MiMo 全模态 / DeepSeek / GLM / 任意 OpenAI 兼容端点，支持自定义模型与按模型勾选能力
- 流式输出：思考段打字机 + 正文流式 Markdown 渲染（Markwon），思考/工具调用过程可折叠展开
- 消息流 Markdown 表格渲染（方案 C）：气泡内独立 TableView 块化渲染，流式期间实时排版、单元格垂直居中，聊天/Agent 双模式一致
- 思考强度分档：按供应商能力展示 自动/开关/低中高，不支持的档位不出现
- 语音输入：长按说话、上滑取消、60 秒上限自动发送；语音气泡微信式交互（AudioRecord 采 PCM 封 WAV，兼容主流多模态 API）

**附件多模态（v19+）**
- 图片：本地压缩（最长边 2048）后走 image_url
- 视频：超 37MB 本地转码压缩再发，气泡内嵌首帧缩略图
- 文档（PDF/txt/md/docx/xlsx…）：本地解析提取文本直接注入上下文，不烧视觉 token；扫描件 PDF 自动渲染成页图走视觉通道
- 一次最多 6 个附件，App 内全屏预览（图片缩放/视频播放/PDF 分页/文本复制）

**长期记忆（端侧）**
- bge-small ONNX 端内语义向量 + 关键词 LIKE 双路召回，SQLite 存储
- 滚动式记忆：短期滚动窗口 + 单槽滚动摘要（`INSERT OR REPLACE id=1` 覆盖式，辅助模型压缩）+ 长期全量原文 + 语义检索
- 检索触发决策由辅助模型联网逐轮判断（每轮阻塞等待；失败时静默跳过检索）
- 可配置独立"辅助 AI"做记忆索引，不占用主对话模型
- pending 队列落盘 + 原子消费事务：进程被杀不丢消息、不重复归档

**工具调用（40 轮上限，32 个内置工具，分 13 个能力组）**

<details>
<summary><b>工具清单</b>（点击展开 · 32 个内置工具）</summary>

- 网络（4）：web_search（四引擎轮换：搜狗移动端 → 必应 RSS → 必应网页 → 百度，国内直连免 key）/ web_fetch / web_download / site_auth（按域名 Cookie 自动注入）
- SSH（3）：ssh_run / ssh_config_add（新增或编辑跳板连接，写完即可用）/ file（远端列目录/读/详情/写/上传/下载，ProxyJump over JSch、ED25519、双认证）
- 执行（2）：js_run（沙箱执行 JS，ClassShutter 限制类访问）/ sh_run（本机 Shell，危险命令拦截 + root 提权）
- 设备（4）：app（第三方 App 无障碍控制）/ device_snapshot（CPU / 内存 / SoC 温度 / 电池 / 磁盘实时面板）/ device_probe（单包名或进程只读探针）/ write_clipboard（写入系统剪贴板）
- 文件（1）：workdir（本地工作目录 Download/Nyral_work：list/read/write/grep/head/stats，AI 拉文件到本地改再传回，绕开 SSH 命令行嵌套转义）
- 附件（7）：attach_read（纯文本 / docx / xlsx / pptx / 压缩包分段读）/ pdf_page（PDF 按页读取，可出图或出文字）/ image_view / audio_read / video_frame（抽帧）/ file_export（导出到公共工作目录）/ read_file_audit（附件删除审计日志）
- 记忆与工具（3）：memory_search（语义检索本地记忆）/ get_time / calc（Rhino 解释模式）
- 安全（1）：security_set（SSH 主机密钥信任；危险门禁与 root 自动补权仍仅限用户在 设置 → 安全中心 手动修改）
- 浏览器（1）：browser（自研 Agent 浏览器：open / scan / text / scroll / click / type / upload，Cookie 缓存、save_cookies 存入 site_auth、验证码一键交还用户）
- 交付（2）：artifact_save（文本产物卡片）/ artifact_save_bin（Base64 二进制产物卡片）
- 生成（1）：gen_image（AI 生图，厂商契约驱动，月度限额保护）
- 元工具（2）：ask_user（交互澄清）/ tool_detail（工具说明）
- 定时岗位（1）：timer_task_create（创建定时任务：分析 goal 后列出危险工具授权清单并逐项写明用途，一次打包批准，任务级能力预授权随任务销毁回收）

</details>


**MCP（模型上下文协议）**
- 客户端：接任意 Streamable HTTP MCP 服务（协议 `2025-06-18`，`Authorization: Bearer`）；内置 4 个预置（DeepWiki / Context7 / Microsoft Learn / GitHub），保存前可测试，删除需二次确认
- 不烧上下文：前 4 个工具常驻，其余只给索引，由内置 `tool_detail` 按需展开
- 服务端：Nyral 自身也是只读 MCP Server（调试端口的 `/mcp`），暴露 `phone_status` / `phone_memory_search` / `phone_screen`，桌面端 Agent 可反过来查手机
- 仅本机/局域网，Token 鉴权，无云端中转 —— 详见 [docs/MCP.md](docs/MCP.md)

**安全**
- 危险操作二次确认：先确认后执行，同参数 5 分钟内免重复确认，拒绝立即停止并回执，超时自动拒绝；操作审计（允许/拒绝/超时）落库可追踪
- SSRF 拦截（web_fetch/web_download 重定向目标校验）+ 日志脱敏（API 非 2xx 响应体、SSH 私钥内容不落明文日志）
- 沙箱执行（js_run ClassShutter）+ 危险命令拦截（sh_run）+ SSH 主机密钥校验（未知主机拒绝连接）

**界面**
- 多会话管理（置顶/删除/搜索定位）、会话全文搜索（正文+思考内容，相关性打分）
- Token 用量统计（主 AI / 辅助 AI 双通道，累计+当日+会话维度）
- 运行日志（主日志 + 记忆归档日志）、前台服务保活通知
- 聊天背景（预设渐变/自定义图片模糊）、全局动画体系（气泡入场/弹窗果冻展开/按压缩放）

## ⚙️ 系统要求

- Android 12 及以上（minSdk 31）
- arm64-v8a
- 至少一个 OpenAI 兼容 API 端点（自建或云厂商均可）

## 🏗️ 构建

```bash
git clone https://github.com/aixtin/nyral.git
# 仓库根目录即工程目录，无需再 cd
./gradlew assembleDebug
# 产物: app/build/outputs/apk/debug/app-debug.apk
```

要求：JDK 17、Gradle 8.13、Android SDK 36。仓库已含 `settings.gradle.kts` 的阿里云镜像配置（国内构建快），海外网络可自行删除对应 `maven(...)` 行。

> 构建建议：仓库已内置 gradlew（锁定 Gradle 8.13），直接 `./gradlew assembleDebug`；本机已装 Gradle 8.13 也可用 `gradle assembleDebug`。
> 正式签名包用 `gradle assembleRelease`（自建 keystore 经 `keystore.properties` 读取；keystore 与 properties 已入 .gitignore，需自行准备密钥）。

## 📁 目录结构

<details>
<summary><b>展开查看完整目录结构</b></summary>

```
android-agent-app/
├── app/src/main/java/io/github/aixtin/nyral/   # 主包：入口 + 会话/渲染核心
│   ├── MainActivity.kt          # 聊天主界面（约 4470 行，功能域拆分后的主体）
│   ├── ChatSessionState.kt      # 会话状态机（流式字段收编）
│   ├── ChatFlowController.kt    # 发送/流式回调控制
│   ├── StreamUiBridge.kt        # 流式行创建 + LocalEngine 回调桥
│   ├── MdTableView.kt / MdBlocksView.kt / MdBlocksRender.kt  # 消息流表格渲染（方案 C）
│   └── RoundedTablePlugin.java / RoundedTableRowSpan.java / RoundedCodeBlockSpan.java  # Markwon 表格插件
└── app/src/main/java/io/github/aixtin/nyral/all/   # 功能模块（98 个 Kotlin 文件）
    ├── LocalEngine.kt           # 引擎：工具注册表 + 分发 + 对话循环（约 1650 行）
    ├── MainActivityVoice.kt / MainActivitySession.kt / MainActivityInputBar.kt  # MainActivity 功能域拆分
    ├── SecurityConfig.kt / SecurityUi.kt   # 安全确认（危险操作二次确认）
    ├── MainUi.kt / UiKit.kt / BubbleSpans.kt / Typewriter.kt  # UI 构建与动效
    ├── ApiConfig.kt / MemoryApiConfig.kt   # 供应商与模型能力表
    ├── MemoryDb.kt / MemoryKeeper.kt / MemoryEmbedder.kt / BertTokenizer.kt / MemoryTools.kt  # 记忆体系
    ├── SshTools.kt / SshConfigStore.kt / FileTools.kt / WorkDir.kt / WorkTools.kt  # SSH/SFTP/工作目录
    ├── WebTools.kt / ScriptEngine.kt / UiControlService.kt  # 联网 / 沙箱执行 / 设备控制
    ├── BrowserPage.kt           # 自研 Agent 浏览器（整屏 WebView + AI 接管/高亮/接管验证码）
    ├── AttachmentStore.kt / DocTextExtractor.kt / PdfTextExtractor.kt / VideoCompressor.kt  # 附件链路
    └── SettingsActivity.kt / ModelEditActivity.kt / McpConfigActivity.kt / ...  # 配置页
└── app/src/main/assets/mem_model/   # bge-small 量化 ONNX 模型 + vocab
```

</details>

## 🔒 数据与隐私

- 对话、记忆、Token 统计、SSH 配置（加密存储）默认全部仅存本机；无账号体系
- 语义向量化（bge-small ONNX）完全端内执行；模型推理在远端：主对话模型与辅助记忆判断/压缩模型均通过 OpenAI 兼容端点联网调用（不支持端侧模型推理）
- 无广告 SDK、无行为追踪；集成的唯一三方 SDK 为友盟+（统计分析、崩溃与性能监测、推送），在你同意应用内隐私政策后才初始化；对外诊断是**匿名崩溃上报**（仅设备型号、系统版本、崩溃堆栈、最近 30 条运行日志——绝不含聊天内容与个人身份信息；日志在源头脱敏：检索关键词只记长度与哈希，模型思考内容不落日志），默认开启，可在「外观设置 → 快捷开关」一键关闭
- 启动时另一个外部请求是 GitHub Release 更新检查（404 可忽略）
- **注意**：对话消息与附件内容会发送到你配置的模型端点（OpenAI 兼容）；如需完全私密请自建端点
- 权限清单与安全设计（DebugServer 防护 / 危险操作门禁 / 数据边界）见 [SECURITY.md](SECURITY.md)

## ⚠️ 免责声明

本应用按**「现状」提供，不作任何担保**。它是个人开发者出品的学习研究工具，不是正式产品；所有对话由**你自己配置**的第三方模型服务商提供，你提交的内容会经网络发送至该服务商处理。AI 输出可能有错，重要判断请自行核实；SSH / Shell / root 等远程操作误用可能损坏设备或数据。全文见 [DISCLAIMER.md](DISCLAIMER.md)。

## 🗺️ 路线图

<details>
<summary><b>路线图</b>：<span style="color:#1a7f37"><b>10/11 已完成</b></span>（点击展开）</summary>

- [x] 多模型能力表与自定义模型
- [x] 本地记忆（bge 语义检索 + 关键词召回 + 滚动式记忆）
- [x] SSH 远程文件系统 + 跳板机 + SFTP 上传下载
- [x] 联网工具（四引擎轮换搜索/抓取/下载/site_auth Cookie 注入）
- [x] 附件多模态：图片/视频/音频/PDF/Office（v19）
- [x] 语音输入闭环（录音/发送/语音气泡，v20）
- [x] 会话搜索 + Token 统计 + 前台服务保活
- [x] 工作目录批量工具（grep/head/stats，40 轮工具上限）
- [x] 浏览器模块（自研 Agent 浏览器：整屏接管 + AI 高亮 + 验证码交还）
- [x] GitHub Release 发布（v2.0 起正式签名包，应用内更新弹窗生效）
- [ ] 对话上下文滚动/摘要策略进一步优化

</details>


## 📜 版本记录

- **【最新】v2.15.0（2026-12-01，versionCode 164）**：内联呈现与吉祥物批次。整条回复改单列内联呈现——思考行、工具卡、正文按真实顺序竖排；工具卡换青春版同款（运行中灰/成功绿/失败红，耗时持久化），思考与工具抽屉按行独立展开。流式修复：收尾短回复补显、连接中三点行→思考/工具/正文原地换装不跳变、列首行顶部起点统一 12dp（流式/静态同口径）。骷髅吉祥物铺开：空状态、发送按钮、等待眨眼行、错误卡、启动器图标、启动页两机一致、关于页与浏览器首页 logo。引导页二次改版：分段胶囊进度条、白卡单选圆点、语义色。中英适配：322 条硬编码文案提取到资源（中英双语）。杂项：ask_user 自定义输入框间距、API Key 提示文案、README 与官网图标。
- **v2.14.2（2026-12-01，versionCode 163）**：隐私与合规批次。友盟 SDK（统计+APM+推送）全链路接入，且仅在用户同意隐私政策后初始化（老用户升级弹一次性确认框）；外观设置→快捷开关新增「友盟统计与推送」开关，关闭后下次启动生效。崩溃报告源头脱敏——记忆检索关键词只记长度+哈希，模型思考内容不再进入日志，与「不含聊天内容」承诺对齐。隐私措辞全渠道对齐（应用内政策、两份 README、PRIVACY/SECURITY、官网），清除「无分析 SDK/零收集」过时声明，如实披露唯一三方 SDK 为友盟+且同意后才初始化。新增 DISCLAIMER.md 免责声明（与应用内同口径）。修展开态思考抽屉逐帧全量重排导致的 ANR（统一截断+200ms 节流）。修全角标点贴星号加粗失效。渲染换血第五批：清理旧渲染栈遗留桩。
- **v2.14.1（2026-11-30，versionCode 162）**：修头像与消息首行对齐——流式/静态两路径在行布局时覆盖子视图 topMargin 致对齐量无效，对齐量改挂 paddingTop 统一收口，思考状态行、正文首行、产物卡胶囊三点真机像素级对齐（偏差 ≤1px）；修产物卡胶囊判定（att-link 形式 `[📦 产物 · x]` 判不中导致走普通文本边距，改 contains 判定）；修头像裁剪框拉到最大后拖动越出图片范围（钳制函数加浮点容差防误判极端情况）。README 布局美化与真机截图换新。
- **v2.14.0（2026-11-30，versionCode 161）**：界面按 Discord 视觉语言整体重做（浅色主题：白底、浅灰卡片、blurple 主色、16dp 圆角、扁平标题栏），覆盖主题、输出质感、顶底栏、模型列表、状态带、思考抽屉、首屏空态、汉堡页、会话列表、字号刻度、外观/设置页与各子页面行式改版、安全中心、浏览器驾驶舱等 36 个页面，全站清零分隔线与解释性小字；图标线条统一、打字机收尾与切块打磨、滚动封顶跟随、键盘顶起守卫、流式收尾闪跳修复。标题栏按请求阶段切换（连接中/思考中/调用工具中/输出中），结束与取消即恢复会话名，修输出完卡「输出中…」。引导完成页新增「已就绪 x/y」总进度摘要与细进度条。主题显示名改描述性用法（Discord 风/Kiwi 暗风），内部代号不变。删除无引用的旧首启设置页。**minSdk 29→31：安卓 12 起步，安卓 10/11 不再提供更新**。网络层 HttpURLConnection 全量迁移 OkHttp（流式取消改 Call.cancel、DNS 钉定补齐 HTTPS）。修定时任务空回复被当成功落库（现统一转失败路径并通知）。默认值调整：行动轨道默认关闭；聊天背景顶栏/输入框栏默认「普通透明」+透明度 100%。清除脚本注释中泄露的设备序列号并补强敏感扫描规则。
- **v2.13.0（2026-11-22，versionCode 157）**：输入栏重整为三槽位（模型 / 输入框 / 门禁 / 发送），附件从抽屉改为常驻一行（拍照 · 相册 · 其他文件，纯图标），旧附件抽屉与半迁移代码整段清理；新增门禁按钮：严格 / 自动 / 放行三档，盾-锁图标随档变色，选放行走二次确认并落审计，设置 / 底栏 / 首屏三入口经 SecurityConfig 监听实时同步。修键盘弹起后输入框上方空出约 160dp 的「隐形抽屉」：满高基准改在 bodyWrap 布局落地后采样（键盘关闭 + 权重已恢复 + 高度 > 窗口 75% 才写入），并做双向自愈把历史污染值自动纠正；聊天底部让位随附件行同步加大，最后一条消息不再被压住。修背景层被永久裁掉露白：背景层改持续监听且只增不减，键盘压缩时壁纸不跟随抬起；毛玻璃与全透明模式下输入胶囊、附件行按模式跟随透明度，不再出现白块；移除标题栏下 28dp 渐变层；输入栏改直角、输入胶囊保持四角全圆。按钮改分级玻璃：发送是唯一实心主色圆，模型 / 门禁 / 麦克风用 72% 表面玻璃 + 1dp 中性描边，附件项用 32dp 玻璃方块。Android 10 兼容：相册低版本改 ACTION_PICK + image/*，不再落到文件选择器界面，无图库的 ROM 才回退；拍照改 MediaStore 优先写入系统媒体库并显式下发读写授权，失败再回退应用私有缓存；声明 CAMERA 权限并在点拍照时先申请、授权后再拉起相机；拍照与相册共用同一套模型能力门禁；无摄像头按 camera.any 或 legacy camera 任一特性 + 真实相机列表判断（相机服务异常时不置灰），用户主动取消拍照不再误弹提示。
- **v2.11.1（2026-11-20，versionCode 149）**：修 Android 10（API 29）冷启动首次点附件面板弹出即收回。根因：面板未开时靠 bodyWrap 的高度差反推键盘高度，冷启动首帧 26px 的布局差被当成键盘信号，preDraw 让位分支把面板压到 0 高却仍留下 panelOpen=true，第二次点击被当作「切键盘」直接关掉。现反推只接受 ≤4dp 或 >80dp 两档高度差，preDraw 让位加键盘高 >0 前置，首次点击稳定展开；键盘与面板互切、面板内发送附件均正常。另：本版起版本记录只展开最新两条，其余折叠收起。

<details>
<summary>历史版本（v2.11.0 ~ v2.9.6，共 15 条）</summary>

- **v2.11.0（2026-11-20，versionCode 148）**：表情抽屉与 AI 表情标记链路整体移除——输入栏只剩左侧功能键与右侧发送键，AI 不再输出表情标记气泡。产物查看器升级：本地文件可直接以产物卡片挂载（`kind=file`）、二进制上限跟随上传配置（默认 20MB）、视频与音频打开即播、视频按真实分辨率等比缩放居中不再拉伸（AspectVideoView）、Markdown 产物改富文本渲染且表格/代码块按块级渲染正常显示、已在栈顶的查看器再次打开会按新意图刷新内容。超大附件改流式解析：处理刷机包级大文件不再因整包读入内存被系统杀掉。工具壳文本泄漏架构级治理：正文里反复冒出的 `<function=…>`、`[tool_call]{…}[/tool_call]`、孤立闭合壳等，上屏与落库统一收敛到同一个净化出口，存量历史气泡一次性去壳，提示词侧同步加了正文禁令。修前台服务超时闪退：TaskService 改为 specialUse 类型，Android 14+ 不再因 dataSync 配额到期被系统判定停止超时而杀进程。修 Android 10 冷启动 ANR：标题栏图标延迟一帧加载，避开主线程同步解析 vector。
- **v2.10.0（2026-11-18，versionCode 146）**：记忆新增索引层（v14）：每条记忆落一条索引，检索命中回填 #id 并可跳回原文，新增索引页集中管理；检索改为取真实用户消息作查询，向量 NaN 清洗与余弦兜底修掉偶发空结果；前 3 轮对话强制参与相关记忆检索，来源标记与相关度埋点一并补上，冷启动缺失的索引自动补建。冷启动 ANR 收尾：主线程不再同步等媒体扫描回调、WebView 改懒创建（首次打开网页才构造，避开 Trichrome 资源加载阻塞主线程 5 秒）、ONNX 运行环境延迟加载，三处合起来把启动阻塞清掉。定时任务可观测：新增收尾对账，漏跑/被系统拦/进程被杀三种终态会以事件上报，不再静默失败；对账只读台账，不补跑、不改闹钟。键盘：修 Android 10 下的键盘遮挡与键盘/抽屉切换抖动。诊断：应用内帧统计可采集导出（无 ADB 也能取证），异常退出判定只认主进程，不再把 WebView 子进程退出误报为崩溃。杂项修复：流式收口补写未渲染的正文尾巴、附件元数据读取失败路径补释放、更新页下载重名与日期兼容、调试投递 413 统一闸门；工程侧重置 detekt 基线、清理 lint NewApi 失效基线、补启动冒烟单测。
- **v2.9.32（2026-11-16，versionCode 145）**：检查更新从 Toast 升级成独立页面：版本详情、更新内容、历史版本、下载渠道（官方直链 / GitHub / Gitee）集中一页；GitHub 与 Gitee 两个仓库并行竞速，谁先返回用谁，并把数据源与响应毫秒写在页面上；结果整包缓存一小时，首屏读缓存秒开再后台刷新；更新日志做去重清洗，正文里不再重复一遍版本号。流式卡死收口：上游只发心跳、空帧、role-only 帧时字节不断，原来的读超时永远不触发，表现为「一直思考中、没有正文、也不报错」。现改三道闸 —— 首个内容 90 秒、已出内容后无进展 120 秒、单轮总时长 600 秒，命中即保留已经生成的半截正文并收口；取消原因拆成用户手点停止 / 切会话 / 上游超时三型，上游超时明确写出「不是你点的停止」并提示可重试，零输出的超时另有文案；补 8 项边界单测，把「心跳不算进展」固化成语义。键盘与表情抽屉抖动治理：抽屉高度变化与消息区底部让位改成同一帧写入，滚动补偿合并为一次，消掉「消息先掉下去又顶上来」的逐帧滞后。Agent 模式的思考与工具展现回归聊天模式同款：单行状态行 + 💭🔧 片段轮播 + 点击就地展开，不再用折叠胶囊加底部抽屉；正文全宽无框的行为与思考形态解耦后原样保留，折叠方案代码整段留着，一处开关就能回退。
- **v2.9.31（2026-11-15，versionCode 144）**：把 v2.9.24 之后攒下的一整批合并成一个版本发出（v2.9.25–v2.9.30 为内部迭代，未单独发布）。定时岗位：投递改为过闸门 + 落执行台账，重复触发与一次没跑都能对上账而不是靠猜；岗位页拆成列表/编辑/详情/体检四页，体检会回答「上次到底跑出结果没有」；认领 slot 之后进程被杀不再等于永久漏跑，补跑链路会接住并让每一跳都留痕；卡在运行态的任务由 30 分钟看门狗兜底。前台服务：保活服务由 dataSync 改为 specialUse——Android 15+ 对 dataSync 有 6 小时配额，超时判定会在 ColorOS 16 上把进程带走；其余三个 dataSync 服务补 onTimeout 兜底。会话绑定：删会话曾让岗位手里留着悬空的 session id，下一次运行不是崩就是写进空处；现在绑定前先校验，会话没了就重建再把岗位回绑。工作目录：写入时纠正模型爱叠的重复后缀（`早报-2026-11-13.md.txt` 收成 `.md`），Markdown 的存储 MIME 不再是 `text/plain`，系统媒体库因此不再追加第二个 `.txt`；残留副本清理与删除审计一并收紧，真机文本注入改走 manual 前台服务，发完不再断。通知：实况通知能上 ColorOS 16 灵动岛，失败走独立告警渠道，不再和进度挤一条。界面：引导页与权限页重构，首页空态改为整屏；知识库统一列表样式并给每条补操作入口，知识库/审计/回收站的长列表改成可滚动，不再截断。工具：第一批精简收尾，注册表稳定在 27 个，删掉排序死代码，授权 key 归一使旧存量 key 继续可用。另落了一枚发送按钮左上角的记忆召回状态点骨架，目前只显示状态，尚未接真实检索。
- **v2.9.24（2026-11-10，versionCode 137）**：修掉一处能把进程直接打死的内存问题，另重做状态带与浏览器入口两处界面细节。附件发送：此前按上限整块读文件，读取工具在校验之前就按文件声明的长度分配内存，256MB 级声明直接触发 OOM；而原有的大小闸门写在写入之后，扩容早已发生，等于没拦。现在先取声明长度再判上限，超限在分配前拒绝，闸门整体前移到扩容之前；内联内容上限改为按可用堆内存的 1/12 动态取值；表情抽屉与工作目录缓存加上限，不再无界增长。异常退出判定改用系统退出记录裁决，此前成批误报的「无法解释的退出」不再刷屏；最近日志改为读文件历史，不再只取内存环形缓冲。状态带：模型名与上下文用量拆成两段独立渲染，模型名瘦身为「厂商 · 尾部规格」——无论第三方命名多长，只保留辨识度最高的一截，上下文用量紧跟其后恒可见（此前单行文本超长时第一个被吃掉的正是用量）。浏览器模式：输入框上方的「面板」「接管」两个按钮合并成一枚分段胶囊，贴状态带右端、与底色等高同圆角；接管后文案变「交还」，宽度不跳动。
- **v2.9.23（2026-11-10，versionCode 136）**：定时任务在重启、强停之后能自己回来。上一版上了四条恢复通道，但「要不要重排」这个判断仍只靠一个探针：`hasAlarm()` 只问 `PendingIntent.getBroadcast(FLAG_NO_CREATE)`。强停会清掉 AlarmManager 里的闹钟记录，却把 PendingIntent 记录留下，探针于是一直答「齐全」，应用一次都不会重排（MIUI 14 实测：强停后重新打开，闹钟为 0，界面还显示已启用）。现在应用启动走显式 `force` 通道无条件重排，探针之外另存一份「期望触发时刻」并给 10 分钟宽限，到点没人续期同样判得出丢失。改时间、改时区原本走的是同一个探针，而它看不出一件事——「每天 HH:mm」对应的绝对时刻已经变了，这两类广播也改为无条件重排。MIUI 14 上四条路径（开机 / 覆盖安装 / 强停后冷启动 / 时区变更）实测均通过，7 个任务无重复；ColorOS 上仍只有「打开应用」有效，系统继续拦开机广播与兜底 Job。
- **v2.9.22（2026-11-09，versionCode 135）**：定时任务、流式解析与工具调用正确性修复，含两个 P0。定时任务不再静默死亡：对话结束时登记的「补停」标记会在服务实例上残留，下一次真实闹钟进 `onStartCommand` 时被直接消耗自停——任务不执行、不续期，UI 仍显示「已启用」。现闹钟走专用入口 `startTimerTask()`，启动前强制清标记；标记本身仅在登记后 5 秒内有效，过期残留一律忽略并留日志。推理模型不再吞首字：同一个 SSE 帧里同时带 `reasoning_content` 尾片与 `content` 正文开头时，解析器会直接跳过正文分支、丢整帧，导致每次回答开头少 1~3 字；两路内容现独立处理。工具调用被写成 XML 标签落入正文的泄漏（DeepSeek Flash 实测）三路径拦截，并清理已污染的历史上下文。升级后首次进入不再弹「检测活人」卡片（`PULSE` 自动上报整体下线），建议框迁到 设置-关于-「意见反馈」，仅主动点提交时以 `type: FEEDBACK` 上传。关于页链接按「官方链接 / 社区与反馈 / 协议」三段重排，新增 GitHub、Gitee 仓库入口与腾讯频道。另含：`sh_run` 别名、工具描述互指、`js_console` 与重复联网调用四项缺陷修复。
- **v2.9.21（2026-11-08，versionCode 134）**：聊天模式渲染与气泡宽度修复。聊天模式（头像布局）里产物卡重新可点：此前关闭 Markdown 时正文走纯文本剥链，`[📦 产物 · x](att://…)` 会被当成普通链接剥成裸文本、文本框也未挂链接处理，卡片因此点不动；现改为链接保活的纯文本管线（哨兵占位 → 剥除 Markdown → 逆序还原链接段，仅在存在链接时挂 `LinkMovementMethod`、无链接时清除以免复用视图残留吞点击），并入聊天模式四处上屏点。超长产物名不再顶出气泡：展示名预算由固定 28 单位改为按当前模式气泡的实际可用宽换算（聊天模式扣除 120dp 头像列，360dp 屏约 18 单位），Agent 模式维持原预算。聊天模式的「显示 Markdown」开关下线，正文恒渲染 Markdown，该格位改为「视频直发」开关（设置页里原临时位置同步移除）。另含：前台服务超时闪退、Android 10 窗口 inset 崩溃修复，反馈回执补 `device` 字段，配置读取失败时给出可见提示。
- **v2.9.20（2026-11-08，versionCode 133）**：活人弹窗可靠性修复，跳过也留痕。本版合并了 v2.9.11 起的整条活人弹窗改动（versionCode 124 → 133），该批改动此前未单独发布。部分机型的启动器长期不把窗口焦点交给页面（部分定制 ROM），原先「有焦点才弹」的门槛会让卡片永远不出现——现改为每 1.5 秒重试一次焦点，重试耗尽即强制弹出，检测间隔由 60 秒缩短到 1 秒。老版本升级上来时，若本地记录的上一版本为空，不再被误判为全新安装（改用安装 / 更新时间差判定）；上一版本标记改为卡片真正展示之后才写入，避免启动竞争把它吃掉、导致本版不再询问。跳过不再静默：点「取消」与点卡片外部都会上报一次 `answer: cancel` 回执（确认仍上报 `answer: yes`），每版一次的问询因此两条路径都有记录；取消入口同时改成无底色、无边框的 12sp 灰字文本按钮，主操作的视觉权重不被抢。两类回执都只含版本名 / 版本号、Android 版本、时间戳与本机随机 ID，崩溃上报开关关闭时整体跳过。
- **v2.9.11（2026-11-08，versionCode 124，随 v2.9.20 一并发布）**：活人检测与建议框。升级后每个版本首次进入会弹一次刻意直白的「检测活人」卡片：确认即通过既有崩溃通道发一条匿名回执（`type: PULSE`，含版本名 / 版本号、Android 版本、时间戳、本机随机 ID）；确认后可选「提个建议」（≤500 字，仅点提交才以 `type: FEEDBACK` 上传用户自己输入的文字）。全新安装与同版本启动不打扰，有更新弹窗时让位，崩溃开关关闭时整体跳过。
- **v2.9.10（2026-11-08，versionCode 123）**：静态检查清零，用户可见行为与 v2.9.9 一致。上一版引入的 detekt 告警（7 项）全部消掉：错误卡拆成标题 / 主文案 / 折叠详情 / 操作区四段构建，错误文案映射从长 `when` 改为关键词表驱动，文案与判断顺序保持不变。
- **v2.9.9（2026-11-08，versionCode 122）**：断流残留修复与渠道收敛。此前若 SSE 恰好在「无换行收尾」的数据块之后断开，缓冲区里的残余会被丢弃，整轮被判成「零输出」；现在中止分支先把无换行残余并入正文（半截工具调用帧除外）再判零输出，半截回复得以保留，收尾复用停止时的保留路径。错误提示改为两层：一层是短的人话原因（401/403/404/429/上下文超限/超时/DNS/断流/5xx/400），原始报文折叠进详情；仅在真正零输出时才保留错误卡。F-Droid 渠道放弃（平台未接受本项目），仅保留 GitHub / Gitee 双端 Release，同时移除 `IS_FDROID` 构建标志与更新检查里的商店跳过分支。
- **v2.9.8（2026-11-07，versionCode 121）**：流式链路健壮性专项。此前 SSE 在调用途中断连时，已收到一半的工具参数会被当作完整参数执行——根因是解析器把 JSON 的 `null` 型 `finish_reason` 读成了字符串「null」，于是每一帧都被判为「已结束」；现在区分「字段缺失」与「字段为 null」，断流时半截工具调用一律丢弃并明确提示。工具能力也不再因一次 4xx 就整会话失效——原实现是进程级开关，模型偶发回一次 `tools unsupported` 会让后续所有轮次静默丢掉工具；现改为按 provider + model 维度记录并在冷却后重新探测。工具参数生成期间等待行会显示进度（`正在生成 xxx · N KB`，512 字节 / 800ms 节流），用户停止时对已完成且语义幂等的产物写入做补偿保存。Markdown 块缓存加上 LRU 上限与抗碰撞 key，随机不变量测试在 nightly 跑 20 万轮；真机回归套件（本地 mock SSE + 调试通道注入，7 场景 / 50 断言）随仓库入库。
- **v2.9.7（2026-11-05，versionCode 120）**：语义模型下载可靠性专项 + 安装包瘦身。移除 APK 内置模型，不再随包分发 `assets/mem_model`，`filesDir` 下的热更副本成为唯一来源（安装包 58MB → 41MB）。下载器按弱网重做：原「失败即 24 小时一次性退避」改为分级退避阶梯（60 秒 / 5 分钟 / 30 分钟 / 2 小时 / 24 小时）；离线不再计入失败，网络恢复即自动续传（新增 `ACCESS_NETWORK_STATE` 权限驱动连通性回调）；切换下载源保留已下进度；读超时 30 秒放宽到 60 秒。另外，Gitee 附件 CDN 实测不支持 `Range`（302 跳到 CDN 后返回 200 全量 24MB、不带 `Accept-Ranges`），整包下到一半断流只能从零重来——现改为按 6 个 4MB 分片独立下载，分片落盘后可跨进程被杀存活，最后拼接 + MD5 校验 + 原子替换。
- **v2.9.6（2026-11-05，versionCode 119）**：全新安装或清除数据后，冷启动即自动下载热更语义模型，不再需要先进设置页手动点按钮；下载失败按 24 小时退避重试，成功后自动清除退避标记。同时修复下载器两处健壮性缺陷：断点续传未校验 `Content-Range` 起点（部分 CDN 忽略 `Range` 仍回完整内容，导致完整响应被追加到已有分片后，实测 24MB 文件被写成 44MB）以及写入长度不设上限；现在统一写入 `.part` 临时文件、按 manifest 声明长度严格截断、MD5 校验通过后再原子替换正式文件。

</details>

<details>
<summary>历史版本（v2.9.5 ~ v2.8.27，共 11 条）</summary>

- **v2.9.5（2026-11-05，versionCode 118）**：承接 v2.9.4——设置页“记忆辅助模型”入口恢复显示真实状态：`ModelUpdater` 改为应用启动即初始化（设置页自身亦兜底初始化），不再只有进过配置页才准，已下载的模型不会被误报“未就绪”；入口副标题在页面可见期间每秒刷新，在设置列表即可看到下载进度实时推进。
- **v2.9.4（2026-11-05，versionCode 117）**：语义模型热更下载修复：签名地址改为同级 `manifest.sig`（此前在 `manifest.json` 后追加 `.sig`，双源 404，手动下载必然失败）；下载落盘名对齐嵌入器读取名（`bge_model.onnx` / `bge_vocab.txt`，原先按 manifest 的 `model_quantized.onnx` / `vocab.txt` 落盘，下完也不会被加载）；进度改为按字节实时上报，不再只在整文件完成时跳变；状态卡在页面可见期间每 500ms 轮询，下载中/进度/已就绪无需切页即刷新。另加固续传：服务端忽略 `Range` 返回 200 时重置半截文件，不再追加出错误内容。
- **v2.9.3（2026-11-05，versionCode 116）**：UI 统一与显示修复批次：诊断页接入全局界面规范（返回图标、标题栏间距、点击反馈、半点字号取整，同步首启引导/指南页/浏览器菜单）；修复产物查看页标题栏与系统状态栏重叠（根布局补系统留白消费，底部操作条同步适配手势条）。新增发布前敏感扫描脚本（scripts/sensitive_scan.sh，合作声明豁免已登记）。
- **v2.9.2（2026-11-05，versionCode 115）**：新增：生图通道扩展——智谱 GLM-Image/CogView（open.bigmodel.cn）与火山方舟 Seedream（ark.cn-beijing.volces.com）独立契约适配（同步返回、`data[0].url` 提取、各自尺寸格式；方舟只认 1K/2K/4K 档位不认像素对，改为不下发 size 用默认档位）。Key 改为纯手填——移除从粘贴示例文本自动提取 sk- 的正则，避免误抓密钥。测试按钮探测尺寸 512→1024。修复：产物库 512KB 上限卡死生图（曾被迫降到 384×384），生图专用上限提至 4MB，超限自动 JPEG 逐级降质兜底。
- **v2.9.1（2026-11-05，versionCode 114）**：新增双通道下载（GitHub/Gitee 多源）与 F-Droid 通道支持；版本号补发。
- **v2.9.0（2026-11-04，versionCode 113）**：新增：文件管理页重构（附件卡片带 AI 产物紫色角标、独立「AI 产物」分组、类型+AI 双维度分组、批量删除二次确认）；删除审计闭环（每次删除记录删除前快照到私有审计日志，附件引用失效时 AI 可经只读工具 read_file_audit 自查是否已被删）；AI 生图配置（GenConfig：模型/参数预设，快捷预设+内联试跑）；产物查看通道分离（仅带 artifact_name 标记的 AI 产物进入产物查看页，用户上传附件走普通预览；超大文件改为提示分享而非全量读入内存）。修复：产物查看页大文件 OOM（全量 readText 改为大小守卫，保存同样加守卫）。
- **v2.8.30（2026-11-03，versionCode 112）**：新增备份/还原（设置→数据：数据库+偏好+文件打包 .nyrbak，可选密码加密 AES-GCM，含版本自适应保险——备份库比当前库新则拒绝还原）；抽屉"拍照"接入（系统相机拍照直接进附件流程，支持预览后补文发送）；AI 产物通道（artifact_save / artifact_save_bin 工具：完整代码/网页/文档/二进制成品以卡片交付，查看页支持保存/分享/复制，同名产物自动升版本）。修复：聊天气泡双向越界（恢复两侧头像间走廊宽度约束）；表情在消息头部时正文重复；部分设备面板 CPU/网络读数不全（TrafficStats 兜底）；头像裁剪压缩挪后台线程防 ANR。
- **v2.8.29（2026-11-01，versionCode 111）**：用户可见批次——新增资料页（头像占位、用户配置、标题栏透明跟随滚动）；聊天背景设置（三滑条统一、透明度语义纠正、自定义弹窗合并）；默认主题切为浅灰 DefaultTheme（#F7F7F8）+ 引导页语义色同步；汉堡页布局重排（门禁行、三入口行、字号、分割线）；思考交互按内容长度自适应；头像全局刷新漏刷根因修复；气泡透明度离屏缓存刷新修复；流式块级上屏切点安全化。
- **v2.8.29（2026-11-01，versionCode 111）**：SSH 与安全——SSH 直连打通 + ssh_config_add 工具（跳板机/ED25519）；远程任务停止升级为三层终止（取消 → 进程组收口 → 孤儿清扫），停止后保留现场落盘；泄漏拦截增强（XML 泄漏解析拦截，正常调用零破坏）。
- **v2.8.27（2026-10-31，versionCode 109）**：安全加固批次——修复调试端口输入文本的命令注入（改为编码传输后解码）；鉴权前置到读取请求体之前并加 32MB 上限，堵住未授权大请求；调试令牌加强；后台残留脚本进程回收前核验任务标记，杜绝误杀无关进程；远端命令仅在确认未开始执行时才自动重试，防重复执行；strict 档确认不再弹两次；用户确认等待支持超时与取消；分块写文件任一块失败立即中止并如实报错。已完成真机回归（注入用例原样上屏、超时进程组收口验证）。
- **v2.8.27（2026-10-31，versionCode 109）**：弹窗背景模糊 + ANR 看门狗降噪——所有自绘弹窗展开时对背后聊天内容做高斯模糊，视觉焦点落在弹窗本身；看门狗改为只记录真正卡死的主线程，剔除整机冻结（系统级休眠/调试器暂停）造成的假 ANR：冻结期间仍投递心跳探测，恢复后不再补报，息屏 40 秒与 SIGSTOP 10 秒两项压测均 0 假报。

</details>

<details>
<summary>历史版本（v2.8.14 及更早，共 32 条）</summary>

- **v2.8.14（2026-10-27，versionCode 97）**：修复弱机长文回答收尾卡顿 ANR——崩溃日志定位「一调用工具就无响应」的根因：全部正文在收尾瞬间单帧完成解析与布局，长文密集中文的 LineBreaker 重排在弱机上单帧超 ANR 阈值（努比亚 NX741J 实测阻塞 4~74 秒，用户强杀后感知为闪退）。三处修复：超长文本块按段落边界切碎成多个 TextView（单视图布局成本封顶，PDF 提取的无换行长文兜底硬切）、成品文本从 Editable/DynamicLayout 降级为不可变 SpannedString/StaticLayout、收尾显现分帧（每帧最多 2 块、间隔 40ms，视觉为快速逐段淡入）。

- **v2.8.13（2026-10-26，versionCode 96）**：全 UI 主题化收口 + 稳定性修复——新增自绘主题开关 SwitchView（胶囊轨道随主题主色过渡 + 白色滑块动画，彻底摆脱 MIUI/HyperOS 对原生 Switch 轨道色的运行时覆盖，5 处开关全部替换）；Markdown 标题/链接/引用竖线/列表圆点颜色随主题注入，修复深色主题下深蓝标题与黑色圆点不可读；权限/定时任务/模型配置/审计等页面状态色统一收敛至语义色（Ui.OK/Ui.DANGER），消除十余处硬编码绿红。前两轮已含：TimerTask/Audit 等页面整页主题化、8 处系统弹窗统一替换为自绘圆角弹窗、主页抽屉/语音条/悬浮球硬编码色修复。另含 v2.8.9 起稳定性与附件链路修复：视频抽帧从 ImageReader 改为 SurfaceTexture + PixelCopy，根治部分 MTK 机型 JNI 层 SIGABRT 崩溃（UNEXPLAINED_EXIT）；识图模型图片内联直发、音频模型音频内联发送（400 自动降级）、超预算 Office 文档 attach_read 直接分块返回文本、表情动图不再被误当视频直发。

- **v2.8.7（2026-10-26，versionCode 70）**：Agent 模式气泡渲染修复——用户视频/图片气泡会随机在左或右侧越界、那一侧圆角被裁成直角：根因是 v2.8.0 把 Agent 模式用户气泡最大宽误设为全屏宽，忽略了聊天列表左右各 12dp 的 padding；两条渲染路径溢出方向相反（内嵌播放器用显式全屏宽帧并右对齐，左缘被顶出屏幕；缩略图 ImageSpan 宽于 TextView 实际可测宽，右缘被裁）。现用户气泡与媒体 span 统一按「屏宽 − 24dp」收敛。另修复思考/工具胶囊被压成半个图标（胶囊行 MATCH_PARENT→WRAP_CONTENT，状态壳与历史恢复摘要补 42dp 最小宽度）；流式淡出动画被取消（滚动滑出屏幕 detach）时改为原位上屏成品，不再出现气泡永久空白；补齐 98 个缺失的英文资源，英文界面不再静默回退中文。

- **v2.8.6（2026-10-24，versionCode 69）**：更新弹窗体验优化——新增「此版本不再提醒」按钮：点击后记录该版本，后续自动检查不再弹窗（手动检查改为提示引导），新版本发布后仍正常提醒。另修复 ToolExecutor 中 M4A brand 比较残留的原始 NUL 字节（文件不再被误判为二进制）。

- **v2.8.5（2026-10-24，versionCode 68）**：修复 ApiConfig 引发的 ANR——providers() 改为 @Volatile 内存缓存，消除 onResume 期间主线程重复执行 AndroidKeyStore AES/GCM 同步解密造成的长时间阻塞（单次解密此前最长可卡死主线程约 60 秒）；save/add/delete 均即时刷新缓存，写入改动仍立即生效。

- **v2.8.4（2026-10-24，versionCode 67）**：崩溃定位精度提升——应用内近期日志时间戳精确到毫秒（HH:mm:ss.SSS，兼容读取旧格式行）；ANR 监控加强存活探测：判定卡死后先投递探测心跳并短等 600ms，区分「仍卡住（抓到实时阻塞堆栈）」与「已恢复（补报）」两种现场，崩溃文件新增 captured_while_blocked 字段标记现场质量。
- **v2.8.3（2026-10-21，versionCode 66）**：崩溃上报开关与管线加固——新增端侧总开关（外观设置 → 快捷开关 → 崩溃上报，默认开启）：关闭后完全不上传不导出，崩溃日志仅留在应用私有目录；上报管线加固：上传鉴权 token 改为构建时注入（源码不含明文）、新增安装实例 ID 与服务端配额、401/429 视为永久失败停止重试避免本地堆积；崩溃日志上传前逐行脱敏（邮箱 / SSH user@host / URL query 参数值 / 绝对路径 → [redacted]）；CI 从 GitHub secret 注入 crashToken、新增夜间构建、纯文档提交跳过 CI；lint/detekt 基线冻结；隐私文档统一口径（唯一对外诊断 = 匿名崩溃上报，默认开启可关闭）；声明不支持端侧推理（离线路线废弃）。
- **v2.8.2（2026-10-20，versionCode 65）**：补丁版——欢迎卡片危险门禁按钮修复：未选中的“自动”档由 PRIMARY 35% 半透明底改为 Ui.PRIMARY_LIGHT 不透明实底（与“严格”一致），不再在深色聊天背景上显黑。
- **v2.8.1（2026-10-20，versionCode 64）**：补丁版——记忆库健壮性修复：MemoryDb 新增 v12 迁移 + onOpen 幂等补列（src_session_id/src_msg_no），根治老库打开长期记忆页必崩；全 App 主题从系统 Material.Light 迁移到 Theme.Nyral；返回按钮由“‹”字符统一换成 Lucide 箭头图标；全局弹窗入场动画统一为 fadeScaleShow（淡入 + 0.92→1.0 微缩放，替代 jelly 回弹 / 水墨晕开）；新增页面切换动画；长期记忆页弹窗不再被系统翻转盖住触发按钮。
- **v2.8.0（2026-10-20，versionCode 63）**：新增知识库自动沉淀（默认关闭，设置可开启）——每次与 AI 讨论后按章节异步沉淀到本地知识书，含书库/条目/回收站/审计页面；video_frame 未传 timeMs 时默认抽 0/30%/60%/95% 四帧，单帧 timeMs 超范围改报错并回传真实视频时长（不再伪造 @14s/@20s 标签），抽帧结果统一追加“(视频共Xs)”；LocalEngine 视觉块新增规则，多帧采样强制逐帧描述，杜绝“视频只按首帧概括”；空参熔断（workdir 空 action / sh_run 空 script 前置报错，不进确认流程）；思考面板宽度与聊天解耦（toggleStatusDrop / wMaxLimit / chatMaxW，双模式右缘修复）；新增 ANR Watchdog 崩溃收集；文档占位页落地“模型幻觉·勿过度依赖 AI·信用户自己”警示；工具描述强化 file_export 必用于交付；配套 UiKit / MainActivity 重构。
- **v2.7.0（2026-10-16，versionCode 48）**：项目完结收尾版——发布完结篇 END.md 并在 README 顶部声明完结；Trae 修复（SecurityUi 确认桥泄漏 / mdExecutor 线程池泄漏 / MCP 客户端并发安全）；新增 write_clipboard 剪贴板工具与 tool_detail 工具索引；基于最新 main 重新构建正式产物 APK。
- **v2.6.0（2026-10-15，versionCode 47）**：定时岗位 MVP 落地——AI 可创建定时任务（timer_task_create）：分析 goal 后列出危险工具授权清单（每项附用途），弹 task_create 壳由用户打包批准，静默场景强制拒绝创建；任务级能力预授权（任务静默执行时白名单危险工具放行），授权生命周期随任务销毁回收；定时岗位请求注入 X-Nyral-Task-ID 请求头（远端可识别任务来源）；任务执行完成新增系统通知（notifyTaskDone）；修复单次闹钟无续期/重排残留旧闹钟/授权对话框列表不渲染。安全审计页（AuditActivity）标题不再被系统状态栏遮挡（Android 15+ edge-to-edge 下消费窗口 inset）。
- **v2.5.3（2026-10-10，versionCode 46）**：聊天背景新增顶栏/输入框栏透明设置——支持不透明 / 普通透明 / 静态毛玻璃三档（消息区暂不支持）；毛玻璃以自定义图片背景为底做静态模糊；顶栏/输入框四角统一全圆角、分隔线两端内缩 16dp 避开圆弧；表情抽屉图标改用 Ui.TEXT 适配主题。
- **v2.5.2（2026-10-08，versionCode 45）**：手势交互重构——三面板手势规则统一（左抽屉：控件展开 + 开态右→左关闭；浏览器：双击右缘开/关；右汉堡面板：控件展开 + 左→右关闭）；修复左抽屉跟手滞后——DrawerDragController 在拦截判定通过瞬间即按当前 dx 定位面板/遮罩（Android 手势拦截会吞掉触发拦截的 MOVE 事件，此前面板要滑到 dx=-200 才跟手）；BrowserSlideController 重构（-96 行）。
- **v2.5.1（2026-10-07，versionCode 44）**：修复黑屏下浏览器 scan 恒 0 挂死——waitStable 入口由 requestAnimationFrame 双连启动改为 setTimeout（后台 WebView 的 rAF 不触发，扫描永不回填）；DebugServer 补挂 /v1/browser/text 端点（fetchTextSync 早已实现但暲注册路由，此前返回 404）；新增 WAKE_LOCK 权限支撑黑屏保活。
- **v2.5.0（2026-10-07，versionCode 43）**：新增新手引导向导（模式亮点、模型提供商选择、API Key 配置流程）；修复引导配置模型不持久化；新增引导相关英文翻译。
- **v2.4.0（2026-10-06，versionCode 42）**：minSdk 升至 29（Android 10 及以上）；浏览器自动化闭环修复——交互元素扫描阈值放宽至 16px 且无文字图标/下拉菜单兜底（窄屏桌面式后台）、contenteditable 富文本输入改 execCommand insertText（TipTap/ProseMirror 等编辑器）、视口外元素 scrollIntoView/程序化点击兜底；修复 token 遮罩残留吞全屏触摸死锁。
- **v2.3.5（2026-10-04，versionCode 41）**：修复第三轮安全复评剩余条目——R3-2 通知确认 PendingIntent 改用全局自增 requestCode（杜绝并发 hashCode 碰撞串台，旧通知不再批准新操作）；R3-3 SSH 主机信任确认气泡直接展示待确认主机密钥指纹供核对后批准；R3-4 危险命令规范化增加去除短横线（nc -e / nc -l -e 等反向 Shell 构造面命中黑名单）；R3-6 DebugServer /v1/browser/eval 任意 JS 求值同挂三档门禁；新增 R3-4/R3-6 防回归单测。
- **v2.3.4（2026-10-04，versionCode 40）**：修复门禁自动档复合危险动作漏确认——browser:click/type/upload、app:click/text/tap/launch、file:write/upload、workdir:write 等统一按 name:action 复合键判定（needsConfirm/riskOf/票据三处同步同 key），自动档恢复弹确认；新增门禁防回归单测（高危名单全条目风险评级断言 + 裸名保持低危语义）。
- **v2.3.3（2026-10-04，versionCode 39）**：安全中心三档门禁（严格/自动/放行）UI 落地，AI 不再自切档位；欢迎卡片内嵌门禁快捷切档；新增审计页（AuditActivity）；放行二次确认弹窗主题化，与设置页视觉一致；修复安全中心取消二次确认时的重入弹窗。
- **v2.3.2（2026-10-03，versionCode 38）**：安全审查修复版：高危操作（命令执行、脚本执行、动态工具调用）增加二次确认保护；DebugServer 局域网模式与非本机连接打醒目告警；危险命令黑名单补强（eval/$(/xargs/busybox/base64/printf/进程替换等）；移除 SSH 私钥前缀日志；release 开启 R8 混淆+资源收缩，新增 proguard-rules.pro；依赖升级（jsch 0.2.26 / bcprov 1.82 / commons-compress 1.28.0 / xz 1.10 / onnxruntime 1.26.0 / media3 1.5.1）。
- **v2.3.1（2026-10-03，versionCode 37）**：安全加固版：SSRF 防护重写（host 字面量正则改为 InetAddress 解析后逐项校验，覆盖 DNS 重绑定、IPv6、IP 编码、0.0.0.0 变体四类绕过，HTTP 连接锁定已校验 IP 并保留原 Host 头）；日志脱敏补齐（SSE 流与 SSH 命令日志仅输出长度）；file/read 路径穿越修复（canonicalPath 白名单校验）；CI 签名 job 仅 push 触发；trustHost 增加连接名校验；危险操作确认名单补 file:upload / browser:save_cookies；workdir 白名单尾斜杠误拒修复。
- **v2.3（2026-10-03，versionCode 36）**：修复 SSH 主机密钥空指针 NPE；SSRF 风险文案修正；M1/M2/M4/M5/M6 五项安全加固；CI 新增 build-release 签名 job（Secrets 管理签名）。
- **v2.2（2026-10-02，versionCode 35）**：6 项安全审计修复（JS 桥全局注入收紧至本地资产页面、Cookie 与内容访问收紧、API Key 改 AndroidKeyStore AES/GCM 加密并兼容旧明文迁移、site_auth.json 加密存储+旧数据迁移、WebTools fetch/重定向复用 SSRF 黑名单检查、DebugServer 移除 query token 仅 header 鉴权）；CI 升级（push/PR 自动 assembleDebug 编译门、debug APK 产物上传、Gradle 依赖缓存）。
- **v2.1.1（2026-10-02，versionCode 34）**：表格单元格垂直居中修复（MdTableView 行容器垂直居中，聊天/Agent 双模式一致）；慢放迁移调试弹窗；浏览器面板按钮；聊天模式气泡宽度恢复对称到头像内侧。
- **v2.1（2026-10-02，versionCode 33）**：消息流 Markdown 表格渲染方案 C 落地（MdTableView 重写：气泡内独立 TableView 块化、表格块 WRAP_CONTENT 自适应）；修复含行内代码单元格整格空白；表格右半段消失修复（列宽压缩保底 + 表格内部横滑）；文字竖排根因修复（列宽按文字需求压缩，放不下走内部横滑绝不竖排）+ 连续表格间距修复；三项 UI 修复（AI 正文全屏气泡、AI 侧长按复制恢复、浏览器双击开/关）；清理方案 C 废弃的旧表格类。
- **v2.0（2026-09-29 维护，versionCode 32）**：targetSdk/compileSdk 升至 36（AGP 8.13.0 + Gradle 8.13，为 Android 16 Live Updates API 接入准备）；D 路线实时 Markdown 渲染（MdSpans/MdBlocks/MdStreamRenderer）+ 引用块竖线/分割线渲染（QuoteBarSpan/HrSpan）+ rendered 落库基建（mdCache→rendered→现场渲染三级读取，ADR-015）；状态行覆盖式下拉面板（窗帘式挂 chatArea，ScrollView + 动画代际 token 防连点竞态）；思考气泡空气泡根治（协议前缀三处兜底）+ 时间线圆点对齐/图标化；首启闪退修复（markwon 并发锁）+ 消息列表滑动丝滑优化（RecyclerView 形态池化 + AiRich 容器池化 + flush 分批 + 漂移补偿 + watcher 去重）；表格横滑公共版（TableScrollWrap）+ 整表统一列宽（colMaxChars）；行动轨道原型 + 慢放体系；工具自热度排序（ToolHotStore）+ root 自动补齐自身权限（versionCode 31）；开源前安全加固与清理。
- **v2.0（2026-09-13）**：正式签名发布（自建 keystore 经 keystore.properties 读取，release 挂 signingConfig，密钥已异地备份）；版本号动态化 + 启动自动检查更新修复；settings.gradle 镜像注释补全（versionCode 30）
- **v1.3（2026-09-11）**：MainActivity 系列拆分（MediaPreviews/AiBubbleHolder/AttachmentSender/TerminalGate 等）+ 协程统一铺开 + UI 文案外置 i18n + 代码体检优化（Bitmap 采样解码、明文流量白名单）+ 首启授权/引导页 + 开发者文档与 ADR（versionCode 23）
- **v1.1.1（2026-09-04，versionCode 21）**：视频气泡取帧失败到顶由永久放弃改为 20s 冷却后自动重试自愈（下次渲染/滚动/回前台即恢复），修复视频气泡退化回文件卡片问题。
- **v1.1（2026-09-04）**：修复 SSE 流式连接/流句柄泄漏（统一移入 finally 释放，取消/异常不泄漏）；makeCopyable 非空断言防御加固；versionCode 19→20 / versionName 1.1；SSE 消息与 streamOnce 全文日志由 Log.i 降为 Log.v 防刷屏。
- **v1.0**：基线特性版本（versionCode 19）
</details>


## 📄 开源许可

本项目采用 [MIT License](LICENSE)。

### 第三方依赖许可证

本项目运行时依赖以下第三方组件，均在各自许可证条款下使用（许可证全文见各组件官方仓库）：

| 依赖 | 版本 | 许可证 |
|---|---|---|
| kotlin-stdlib | 1.9.22 | Apache-2.0 |
| kotlinx-coroutines-android | 1.8.1 | Apache-2.0 |
| androidx.media3（exoplayer/ui 等） | 1.5.1 | Apache-2.0 |
| androidx.*（core/recyclerview 等） | - | Apache-2.0 |
| org.apache.commons:commons-compress | 1.28.0 | Apache-2.0 |
| io.noties.markwon（core/ext-strikethrough/ext-tables） | 4.6.2 | Apache-2.0 |
| com.squareup.okhttp3:okhttp | 4.12.0 | Apache-2.0 |
| dev.rikka.shizuku（api/provider） | 13.1.5 | Apache-2.0 |
| org.commonmark（commonmark/ext-gfm-tables/ext-gfm-strikethrough） | 0.21.0 | BSD-2-Clause |
| com.umeng.umsdk（common/asms/apm/push） | 动态最新 | 友盟+ SDK 条款（专有） |
| com.microsoft.onnxruntime:onnxruntime-android | 1.26.0 | MIT |
| org.slf4j:slf4j-api | 1.7.36 | MIT |
| com.android.tools（构建期，不打包进 APK） | - | Apache-2.0 |
| org.bouncycastle:bcprov-jdk18on | 1.87 | Bouncy Castle Licence |
| com.github.mwiede:jsch（含 jzlib/jbcrypt） | 0.2.26 | BSD-3-Clause / BSD / ISC |
| org.tukaani:xz | 1.12 | Public Domain |
| org.mozilla:rhino | 1.7.15 | MPL-2.0 |
| com.github.junrar:junrar | 7.6.0 | UnRAR freeware license |
| junit / org.json / hamcrest-core（测试期，不打包） | 4.13.2 / 20231013 / 1.3 | EPL-2.0 / JSON License / BSD-3-Clause |

MPL-2.0（rhino）与 UnRAR license（junrar）的授权声明随依赖 jar 内嵌保留；junrar 按 UnRAR 授权仅用于解压，不用于构建 RAR 兼容压缩器。


---

## 📊 项目状态

> **持续维护中**：个人项目、非商业维护；功能按真机验证结果持续迭代上线，不设固定路线图与排期。54 天的独立开发历程与总结见 [END.md](./END.md)。

- 最新版本：v2.15.0（2026-12-01，versionCode 164）
- 开发周期：2026-08-24 起，54 天完成主体（详见 [END.md](./END.md)）
- 维护方式：个人项目、非商业维护；欢迎提 issue，但不保证排期
- 协作方式：开发协作与分工见 [COLLABORATION.md](./COLLABORATION.md)

## 👤 作者

由 **atin**（GitHub [@aixtin](https://github.com/aixtin)）独立设计与维护。
`atin` 与 `aixtin` 是同一个人，主页与全部项目见 <https://atin.asia/about/>。

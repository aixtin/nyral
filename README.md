<div align="center">

# Nyral

**住在安卓手机里的个人 AI Agent——有记忆，会写日记，能干活。**

[![Release](https://img.shields.io/github/v/release/aixtin/nyral)](https://github.com/aixtin/nyral/releases)
[![License](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)
![Android](https://img.shields.io/badge/Android-12%2B-green.svg)
[![CI](https://github.com/aixtin/nyral/actions/workflows/android.yml/badge.svg)](https://github.com/aixtin/nyral/actions)

[English](README.en.md) · [官网下载](https://atin.asia/nyral/) · [Releases](https://github.com/aixtin/nyral/releases)

<img src="docs/demo-chat.gif" width="720" alt="Nyral 日记本翻页">

</div>

Nyral 不是又一个聊天框。它记得聊过的话，把每一天归档成一本能翻的日记；能在手机上跑工具、借 Termux 干正经活；碰敏感操作前先问你，拒绝就停。数据存在本机，不注册账号，模型 Key 自己填，任意 OpenAI 兼容接口都能接。

<p align="center">
  <img src="docs/screen-welcome.jpg" width="230" alt="欢迎页">
  &nbsp;&nbsp;
  <img src="docs/screen-chat2.jpg" width="230" alt="聊天模式">
  &nbsp;&nbsp;
  <img src="docs/screen-agent.jpg" width="230" alt="Agent 模式">
</p>

## 和普通聊天 AI 有什么不一样

| | 普通聊天 AI | Nyral |
|---|---|---|
| 记忆 | 关掉就忘，或云端黑箱 | 本机长期记忆，按意思回忆 |
| 日记 | 没有 | 史官每日归档成一本书 |
| 干活 | 只会说话 | 工具、浏览器、SSH、Termux、定时任务 |
| 权限 | 要么全给要么全不给 | 干活时才问，拒绝即停 |
| 数据 | 在厂商服务器 | 在你的手机里，Key 自己填 |

## 为什么是 Nyral

- **记忆长久**：会话、长期记忆、知识库存在本机 SQLite，按意思回忆，不只靠关键词。
- **她有日记本**：后台「史官」模型把每一天写进一本书——封面、书签带、一天一页，翻着看。不是列表，是一本书。
- **有手，但有门禁**：25+ 内置工具，网页、浏览器、文件、SSH、shell、MCP、定时任务。权限干活时才要，不在首启一股脑索取；拒绝即停，不绕路。
- **Termux 原样借用**：不内置 Linux，不背许可证债。有 root 走 root 桥并降回 Termux 自身身份；没 root 走官方 RUN_COMMAND 通道。
- **本地优先**：不注册账号。出网范围逐条列在 [PRIVACY.md](PRIVACY.md)。

## 快速开始

1. 从[官网](https://atin.asia/nyral/)或 [Releases](https://github.com/aixtin/nyral/releases) 下载 APK。最低 Android 12，仅 `arm64-v8a`。
2. 选服务商（内置 DeepSeek / 智谱 GLM / 小米 MiMo，或任意 OpenAI 兼容接口），填 Key。
3. 开口说话。权限只在任务需要时才弹。

- 包名：`io.github.aixtin.nyral`
- 版本：2.22.3（versionCode 180）
- 许可：Nyral 自身代码 MIT；APK 含闭源与非自由成分，边界见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)

---

以下为技术文档。

## 边界

- 不含端侧 LLM。本地 GGUF 入口是占位，切过去会提示“本地 GGUF 推理引擎待接入”。
- 会话、记忆、知识库、附件、定时任务存本机 SQLite 与私有目录。
- 不注册账号。出网仅限：模型接口、联网搜索 / 抓取、AI 生图与官方语音、MCP、嵌入模型下载、更新检查、崩溃 / 定时对账 / 意见反馈、友盟（同意隐私政策后初始化），以及你同意之后的 Termux 下载与下载源探速。地址逐条列在 [PRIVACY.md](PRIVACY.md)。
- 不内置 Linux 环境。`sh_run` 可以借手机上的 Termux 跑正经工具链，没装时经你同意现装官方 Termux；Nyral 不分发它，许可边界见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。

## 首次启动

三步引导：欢迎与协议合订本（滑到底解锁）、选服务商、填 Key。权限不在首启索取，干活时按任务需要逐项弹抽屉授权；拒绝即停，不再打扰，直到使用者自己重新授权。隐私政策与免责声明共用协议版本号（当前 v4）。

## 对话与模型

| 项 | 实现 |
|---|---|
| 厂商 | DeepSeek（`deepseek-v4-pro`）、智谱 GLM（`glm-5.3`）、小米 MiMo（`mimo-v2.6-pro`），可加任意 OpenAI 兼容服务 |
| 子模型 | 每厂商可存多个，在供应商编辑页增删 / 选中；可从 `{base}/models` 拉取 |
| 能力标注 | 按模型勾选文本 / 图片 / 视频 / 音频 / 工具调用；思考强度 auto / 开关 / 低中高 |
| 保存校验 | 向 `{base}/chat/completions` 发 `max_tokens=1` 请求：任何 HTTP 错误都阻止保存；402 余额不足与网络异常放行但提示 |
| 鉴权 | Bearer、`x-api-key` 或自定义 Header；Key 经 AndroidKeyStore 加密落盘 |

流式（`LocalEngine`）：SSE 逐行解析，思考段与正文分流，`tool_calls` 按 index 拼接。

- 超时：首内容 90s、无进展 120s、单轮总时长 600s；命中后保留已输出内容收口。
- 请求级最多重试 3 次，指数退避；有输出后断线携带已输出内容续写。
- 单次输出上限 60,000 字符；单轮工具调用上限 40 次。
- `ToolCallPairer` 保证 `tool_calls` 与 `role=tool` 严格配对。
- `StreamSanitizer` 剥离正文中泄漏的工具标签。
- 主对话与定时任务共用单例，全局单飞锁串行。

界面：Markdown 分段流式渲染，普通段落用 Markwon，表格用自绘可横滑容器。思考与工具调用折叠为状态行，点开为底部时间线抽屉；另有“行动轨道”无框时间轴模式。

会话：普通 / 定时任务两组，各取 20 条互不挤占。支持置顶、重命名、删除、全文搜索（正文 + 思考，Java 侧打分）；token 分主 AI 与辅助 AI，各自累计 + 今日，可清空。

个性化：AI 名字 / 人设进 system 提示词，使用者名字 / 爱好注入使用者档案；头像 1:1 裁剪；聊天背景支持渐变或自定义图（模糊 1–48、气泡透明度 0–100、顶栏三态、整体提亮）；主页 / 侧栏 / 便签标题可改。

主题 8 套：Discord（默认）、默认、纯白、图标、扁平、卡哇伊、Kiwi 暗色、OLED。只换语义色与圆角 / 间距。文案内置中英（`values` / `values-en`）。

语音输入：按住录音，松手发送、上滑取消、不足 1 秒不发送、60 秒自动发送；气泡带声波播放。音频作为多模态附件发送，无内置语音识别。

朗读：回复可自动朗读，也可点消息下方的声柱图标重听（走本地缓存，不重复计费）。声音三选一——系统语音、官方语音·女声、官方语音·男声；官方语音复用模型配置里的同源 Key，未配置时自动回退系统语音。顶栏与气泡的声柱随播放态同步跳动，播完回落。本地语音缓存上限 150 MB，超出按时间清旧。

输入：底栏三态（单行 / 多行 / 附件预览）。拍照走 `ACTION_IMAGE_CAPTURE`，优先写 MediaStore `Pictures/Nyral`，失败回退 `cache/camera`；相册 Android 13+ 用 `ACTION_PICK_IMAGES`（最多 6 个，图片视频均可），低版本退系统图库，再退混合文件选择器；文件走 `ACTION_OPEN_DOCUMENT`。拍照 / 相册入口按当前模型能力置灰。消息长按进“原文本模式”，等宽弹窗内可选中复制。超长会话只渲染最近窗口并在顶部提示；搜索命中窗口外消息时临时全量加载，定位后恢复窗口。

系统提示词：注入记忆索引（标题 / 状态 / 触发词 / 锚点）与当前时间；细节由 `memory_search` 回捞。

## 工具调用

以 OpenAI function calling 注册（JSON Schema），结果按 `role=tool` 回填。不支持 `tools` 的模型降级为文本协议（`TOOL:` / `<tool_call>`）；旧工具名有映射表。共 26 个：

| 工具 | 作用 |
|---|---|
| `web` | search / fetch / download |
| `browser` | 页面浏览器：open / scan / text / scroll / click / type / upload / clear_cache / save_cookies |
| `app` | 无障碍控制第三方 App：scan / click / text / tap / screenshot / back / home / launch / installed |
| `workdir` | 工作目录 `Download/Nyral_work`：list / read / write / grep / head / stats |
| `file` | SSH 远端文件：list / read / info / write / upload / download / ls |
| `ssh_run` | 远端执行命令；`add_config` 新增连接（密码 / 私钥 / 跳板机） |
| `sh_run` | 本机 shell（有 root 走带全局视野的 `su -M`），或 `env=termux` 借手机上的 Termux；危险命令连脚本文件内容一起拦截，确认框亮出脚本 |
| `mcp_config` | MCP 服务自助接入：add / list / test / del，add 与 del 弹确认，静默任务不可调 |
| `js_run` | Rhino 执行 JS，断网可用 |
| `site_auth` | 管理站点 Cookie，抓取时自动注入 |
| `memory_search` | 向量 + 关键词混合检索记忆 |
| `get_time` / `calc` | 时间、计算 |
| `ask_user` | 原生选择框澄清（可在外观设置关闭） |
| `tool_detail` | 查询并临时激活未挂载工具 |
| `attach_read` | 分块读附件文本：docx / xlsx / pptx / zip / tar / gz / 7z / rar |
| `read_file_audit` | 只读附件删除审计（时间、落库名、大小、MIME、是否 AI 产物、删除来源） |
| `pdf_page` | 按页读 PDF（图片或文字） |
| `image_view` / `audio_read` | 按需注入历史附件中的图片 / 音频 |
| `file_export` | 私有附件导出到公共工作目录 |
| `artifact` | 产物登记：text / binary / file |
| `write_clipboard` | 写系统剪贴板 |
| `timer_task_create` | 创建每日定时任务或一次性提醒，危险工具逐项批准 |
| `gen_image` | 多厂商生图，按月限额，调用需确认 |
| `security_set` | 仅允许 `ssh_trust`；门禁参数模型不可改 |

- `ToolHotStore`：按调用频率与最近使用排序；计数每 7 天乘 0.6 衰减。
- `PatternStore`（`pattern.db`）：任务指纹前 12 字符 → 成功工具序列；`okCount ≥ 2` 且大于 `failCount` 时注入为提示。
- `CapabilityScope`：只读域只下发查询类工具；写域常规；`security_set` 等特权工具不下发给模型。

AI 生图：厂商用契约描述（sync / async、prompt / chat 模板、鉴权头、取图路径）。设置页可粘贴官方示例自动解析端点 / 模型 / Key；测试连接通过才保存。自然月限额默认 100 张，先查后扣，调用前需确认。

## Termux 与后台进程

Nyral 不打包 Linux 环境，工具链借手机上的 Termux。这一块没有引导界面，`sh_run(env=termux)` 没配好时返回值会把缺哪一步说清，由模型在聊天里教使用者配；可选的高级能力不该占用所有人的首启流程。

| 情形 | 走哪条路 |
|---|---|
| 有 root，装了 Termux | root 桥：进 Termux 的环境后降回它自己的身份跑，降不回去就拒绝，不退成 root 身份硬跑。不需要它先开着 |
| 没 root，装了 Termux | Termux 官方 RUN_COMMAND 通道，要使用者授权并打开外部调用开关；冷启动、被冻结、被强制停止各有各的说法，不把「没接单」报成「没配好」 |
| 没装 Termux | 先只递提议，把下载量、占地和中间要动几次手说清。使用者明确同意、确认框再批准，才探速选源下载官方包，校验钉住的版本 / 大小 / SHA-256 / 签名证书；有 root 静默安装，没 root 递给系统安装器由使用者亲手点 |
| 默认后端 | Nyral 自己的 shell，普通活儿不折腾终端 |

已有的 Termux 环境原样借用，不重新配置。下载源按实测速度选，不写死地域：官方快就走官方，镜像快就走镜像。装包前发现当前源明显慢，工具会弹窗说清实测数字，使用者点头才备份切换，验证不过自动回滚；配置形态看不懂就一个字都不动。下载和长命令都有看门狗——进度与速度显示在工具行上，联网类命令没动静或慢到离谱会停下来把数字和出路摆出来，纯计算不会因为安静被杀。

后台进程三层防护：命令正常返回时清掉它自己进程组的残留；真要留后台就正式登记，带日志和租约（默认两小时、上限十二小时）；有登记时巡逻每十分钟采样，持续烧满一颗核又没有产出就先停掉再通知。巡逻看不见清掉环境标记再脱钩的进程，也管不住在 Termux 里升到 root 的进程，这个边界写在 [SECURITY.zh-CN.md](SECURITY.zh-CN.md) 里，不含糊。

真机验到哪儿也说实话：没 root 的整条链（现装、配置清单、装 Python、跑命令）和有 root 时的 Termux 桥都跑通过，巡逻在官方通道上真杀过死循环。**root 全自动现装的完整链路还没有在真机上跑过一遍**，现装中断后接着走、直接 root shell 的清场与巡逻同样只到单测和局部验证，要等有一台能随便折腾的 root 测试机再验。

## 浏览器与 App 自动化

浏览器是主界面内的整页覆盖层（非独立 Activity）：从右侧滑入，占标题栏下、输入栏上的中间区域，聊天区进入悬浮收缩态。

- 打开 / 关闭：双击屏幕右缘 32dp 内（关闭态滑入，打开态滑出）。左右滑手势禁用。AI 侧由 `browser open` 呼出，状态带“面板”按钮也可开。
- 汉堡面板由控件开关；展开后全屏右滑可收起。内含引擎管理、登录数据、URL、思考页签。
- 页面只叠加高亮圈（圆角描边 + 遮罩，随滚动平移）。步骤播报与思考摘要在汉堡面板的「思考」页签；“接管 / 交还 AI”在输入框上方控制条。
- 扫描器收集可见可交互元素（视口坐标）；同视觉块只保留面积最小的一份，去掉容器 / 叶子重复。
- 点击流程：滚动进视口 → 等 DOM 稳定 → 实时重定位 + 身份校验 + `elementFromPoint` 遮挡检测 → 物理触摸注入。点击后按 URL / 标题 / 正文长度轮询确认，无变化如实回报。
- 支持 `browser_eval` 执行 JS 表达式。
- 验证码 / 登录墙：提示使用者接管，完成后交还 AI；Cookie 变化自动写入登录态。
- 搜索预设：百度、必应、谷歌、搜狗、神马、知乎；可增删改、设默认、自定义 `{q}` 模板。网站数据可单站清除或全部清除，可复制当前 URL，支持页内后退。

`app`：无障碍读取前台窗口节点树，提供扫描、按索引点击、输入、坐标点击、截图、返回、回桌面、按包名启动、已安装列表。需手动开启无障碍。

## 联网与 SSH

搜索降级顺序：搜狗移动端 → 必应 RSS → 必应网页 → 百度；空结果或被反爬自动切换。抓取做 SSRF 防护，连接钉在已校验 IP 上。站点 Cookie 存 `site_auth.json`，按域名注入。

SSH（JSch）：

- 密码或私钥；Ed25519 依赖 BouncyCastle Provider（Android JCE 无此算法）。支持跳板机。
- 主机密钥白名单：未知主机拒绝连接，使用者确认指纹后写入 `ssh_known_hosts`。
- SFTP 单文件上限 200MB；`WorkDir.isSensitiveName` 拦截私钥、`.pem` 等敏感文件，AI 不可读、不可传。
- 仅当命令尚未开始执行时自动重试一次；已开始执行的断线不重跑。断线后新开连接按任务标记 `pkill` 清理远端残留。

## 长期记忆

- 嵌入模型 bge-small-zh-v1.5 量化 ONNX（约 24MB），不打包。首次启动按 ECDSA P-256 签名清单从 Gitee / GitHub 下载，4MB 分片、断点续传、MD5 校验，下载后热加载。
- 会话按 800 字符分块写入 `memory.db`；累计 40 条或静默 30 分钟触发归档，pending 表落盘。
- 每轮对话前由辅助模型判断是否检索；新会话前 3 轮强制检索。索引摘要随提示注入。
- 检索为向量 + 关键词混合，主模型也可主动调 `memory_search`。
- 管理页支持查看、编辑、删除、多选清空；另有“整理记忆索引”页。
- 辅助模型可单独配置，未配置时回退主对话 API。

## 知识库

独立 `knowledge.db`，结构为书 → 章 → 条目，条目含 Markdown 正文、来源会话、版本号。

- 默认关闭，开启时提示实验性且耗 token。
- 每轮回复结束后由后台游标沉淀，每轮取游标之后最近 8 条；辅助模型过滤、提炼、归类。失败不推进游标，下轮重试。
- 游标只前进。
- 支持跨书检索、编辑、软删进回收区、恢复、彻底删除、变更审计；与记忆库无交集。

## 附件、文档与产物

- 只拒 0 字节文件。先用魔数嗅探真实格式，按真实类型分流，未知格式落库交给 AI。
- 图片压到最长边 2048 的 JPEG；HEIC 实况图有 motion 视频则按视频落库；GIF（≤20MB）转 MP4，产物超 37MB 回退静态图。
- 视频先落库；仅当模型支持视频、编码 H.264，且强制直发或 ≤30MB / ≤120s 时内联 `video_url`，否则发索引卡。
- 音频先流式落库；仅当 ≤10MB、≤120s 且模型支持音频时内联，否则发索引卡由 `audio_read` 读取；服务端拒绝时同样降级。
- 预览条内可补文字再发；一次最多 5 个（PDF 页图不占名额）。
- 视频 / 音频直发被 4xx 拒绝时，按 `provider|model` 记忆该组合，改发索引卡后重跑。视频只在首轮直发，后续工具轮剥离 `video_url`。
- 上传上限默认 20MB，可在设置调整；外观设置可强制视频直发，忽略大小 / 时长阈值。

读取：`attach_read` 分块读文本与 Office / 压缩包，单次解析上限 32MB。PDF 落库，模型支持识图时首轮附前 3 页 JPEG，其余用 `pdf_page`。图片 / 音频按需注入。

预览：全屏图片与视频（ExoPlayer，同一时刻仅一个播放器，离页释放）；PDF 一页一屏（后台渲染，关闭上一页 bitmap）；文本预览；音频进度条。

产物：文本 / 二进制 / 本地文件登记为卡片，同名覆盖升版本。HTML / SVG 用沙箱 WebView（JS 可开，拦截全部子请求）；代码 / Markdown / JSON 用等宽文本；底部可保存到相册、分享、复制。

## 定时任务

- 创建前由 `timer_task_create` 分析目标，列出所需危险工具与用途，使用者批准后才创建；拒绝则零残留。授权随任务生命周期回收，而且它是独立硬闸：静默任务只认创建时逐项勾过的工具，门禁放行档和聊天里的确认票据都替不了它，能证明只读的 SSH 查询是唯一例外。
- 两种触发：每日重复（`cron="每天 09:00"`）和一次性提醒（`at="2027-01-01 11:00"`）。过去的时间和不存在的日期会报错回去请模型跟使用者确认，不猜。一次性提醒到点先响通知、再跑模型轮次并原地更新，错过的补响并标明迟到，终态自动删除。
- 调度用 `AlarmManager.setAlarmClock`；前台服务类型 `specialUse` 常驻；`TimerBootJobService` 15 分钟周期 Job 兜底。
- 开机、应用更新、改时间 / 时区、装卸应用触发重排；`TimerReconciler` 处理宽限，`TimerRecovery` 补跑。
- 投递用 slot 归属 + 单行 UPDATE 原子占位去重；台账落 `timer.db`。
- 列表页三行卡片；长按立即执行。详情页为状态 / 目标 / 授权 / 台账。健康报告给近 7 天成功 / 失败 / 补跑与岗位圆点。删除任务级联清理会话、闹钟、保活，台账保留。
- 执行期间用 Live Updates 胶囊通知展示进度，可取消；前台通知带取消 / 重试。定时任务、调试服务、任务执行三个前台通知折叠进同一通知组。
- 保活引导卡可一键申请忽略电池优化，失败时给手动入口。

## 安全模型

- 三档门禁管的是使用者在场时要不要问：`strict` 每次确认；`auto`（默认）高危确认，同参数 5 分钟内复用，能证明只读的 SSH 查询免确认；`off` 放行。静默定时任务不看档位，只认它自己的预授权。
- 确认框要说清批的是什么：借谁的手跑的（本机 root / Termux / 现装）、root 能看全系统、命令要运行的脚本文件内容、装包默认值、后台登记的实际租约、Termux 里升权。这一屏的中英文都进 strings，英文界面下不剩中文。
- 危险工具（`ssh_run`、`sh_run`、`js_run`、`browser_eval`、`web:download`、`file:write` / `upload`、`workdir:write`、`browser:click` / `type` / `upload` / `clear_cache` / `save_cookies`、`app:click` / `text` / `tap` / `launch`、`gen_image` 等）命中即确认；MCP 外部工具一律按高危。指纹为 `sha256(工具名+参数)` 前 12 位。
- 确认通道：底部确认面板（FIFO 队列）与后台通知（允许 / 拒绝，`PendingIntent` 防伪造）；2 分钟无响应按拒绝。
- 模型不能改门禁：`security_set` 的 `danger_mode` / `danger_confirm` / `root_auto_grant` 硬拒；档位仅在设置 → 安全中心由使用者修改，改档写审计。
- 审计：安全决策、文件删除、知识库变更分别留痕；删除日志使用者不可删，AI 可读。
- 凭据（API Key、SSH 密码 / 私钥、站点 Cookie）用 AndroidKeyStore AES/GCM 加密；加密失败抛错，不降级明文。
- 抓取做 SSRF 防护与 IP 锁定；MCP 输出清洗控制字符、截断 3,000 字符并标记不可信。

## 数据与运维

| 功能 | 说明 |
|---|---|
| 备份 / 还原 | 数据库 + 附件 + 设置为 ZIP，可选 AES-GCM 加密（PBKDF2）；还原覆盖写回后重启进程 |
| 文件管理 | 管理存量附件：按类型分组、查看、导出、单条或批量删除，删除前留快照 |
| 工作目录 | 写 `Download/Nyral_work` 走 MediaStore；MediaStore 查不到时 `MANAGE_EXTERNAL_STORAGE` 直读兜底 |
| 运行日志 | 主对话与辅助 AI 双视图，1s 刷新，可清空当前视图或导出 |
| 崩溃兜底 | 崩溃写 `files/crash`；主线程 5s 心跳检测 ANR / 卡帧；冷启动先上传（成功删源），未成功的导出到 `Download/nyral_crash/`；开关关闭时不上传也不导出 |
| 意见反馈 | 设置-关于页入口，复用崩溃通道，`[FEEDBACK]` 前缀；上报版本、设备型号、系统版本、时间戳、安装 ID，正文仅提交时上传（≤500 字） |
| 更新检查 | GitHub / Gitee Release 并行竞速，显示来源与耗时；更新日志本地渲染；下载渠道手动选（官方直链 / GitHub / Gitee） |
| 关于页 | 版本、官网 / 仓库 / 社区、隐私与免责声明、意见反馈 |
| 友盟 | 统计 / APM / 推送，外观设置可整体关闭；关闭后不初始化、不采集 |
| 慢放球 | 可拖动悬浮球，把 `animator_duration_scale` 切到 10x；需 root |
| 调试服务 | 仅 debug，默认关闭；可改端口、重置 Token、开局域网（非本机连接记告警日志，仍强制鉴权）；41 个 `/v1/*` 端点；release 拒绝启动 |

## 构建

JDK 17，Android SDK 36。

```bash
./gradlew :app:compileDebugKotlin --console=plain
./gradlew :app:testDebugUnitTest --console=plain
./gradlew :app:assembleDebug
./gradlew :app:assembleRelease   # 需 keystore.properties，R8 压缩 + 混淆 + 资源收缩
```

参数：

- `-PnyralAbi=arm64-v8a`：ABI，默认 arm64-v8a。
- `-PdbgSuffix`：debug 包名加 `.dbg`。
- `-PsignDebugRelease`：用正式签名打 debug 包，保留数据与 root 授权。
- `-Dnyral.fuzz.iters=200000`：fuzz 轮数（默认 20000）。
- `-Probolectric.localM2=true`：Robolectric 用本机 `~/.m2` 离线解析。

发版流程（版本号、tag、Release、必改清单）见 `docs/RELEASE_PROCESS.md`。完整编译说明（工具链、四关验证、参数、常见问题）见 `docs/BUILD.md`。

`local.properties` 的 `crashToken` 控制崩溃上报：留空关闭上报；保留占位符 `local-dev-placeholder` 会被服务端 401。

## 测试与 CI

- 49 个测试文件、388 个用例：工具注册表、参数配对、SSE 解析、流式清洗与 fuzz、Markdown、MCP 客户端、安全门禁与危险分级、静默预授权、Termux 状态判定与探速、脚本文件识别、后台巡逻门槛、一次性提醒、扫描去重、登录态判定、大文件流式、Robolectric 冷启动冒烟。
- `android.yml` 六个 Job：单元测试、Lint、Detekt、Debug APK、Release APK、许可证白名单检查（`license-check.py`）。
- `nightly.yml`：长时间 fuzz。

## 代码结构

```
app/src/main/java/
├── io/github/aixtin/nyral/   # 入口与主界面拆分（MainActivity 扩展）
│   └── render/               # Markdown 分段渲染：切段、表格、流式应用
└── all/                      # 功能域文件，312 个
    ├── LocalEngine*.kt       # 请求、路由、工具循环、SSE、超时探测
    ├── Stream*.kt            # 增量累积、清洗、行解析
    ├── Tool*.kt              # 执行、白名单、配对、热度、确认
    ├── Api*.kt / Secrets.kt  # 厂商配置、鉴权、密钥加密
    ├── Memory*.kt            # 记忆库、嵌入、归档、检索门控
    ├── Knowledge*.kt         # 知识库存储、沉淀、页面
    ├── BrowserPage*.kt       # 浏览器页、JS 桥、点击闭环、搜索引擎
    ├── Web*.kt / Ssh*.kt     # 搜索抓取、SSRF、SSH / SFTP
    ├── Timer*.kt / Task*.kt  # 定时任务、一次性提醒、保活、台账、Live Updates
    ├── Termux*.kt / RootSu.kt # Termux 通道、root 桥与全局视野、现装、下载源探速、长命令看门狗
    ├── BgProcs.kt / ScriptRefs.kt / DownloadWatch.kt  # 后台登记与巡逻、脚本文件识别、下载速度看门狗
    ├── Mcp*.kt               # MCP 客户端与手机端 Server
    ├── Security*.kt          # 门禁、确认、审计
    ├── Attachment*.kt / Doc*.kt
    ├── AiBubble*.kt / Md*.kt
    ├── Theme*.kt / Ui*.kt
    └── ...
```

380 个 Kotlin 文件、69,106 行（非空非注释 54,836 行）、35 个注册 Activity；最大单文件是 `DiaryActivity.kt`（1,762 行，记忆日记整本书都在里面），`LocalEngine.kt` 998 行，`MainActivity.kt` 976 行。

## 数据文件

| 路径 | 内容 |
|---|---|
| `databases/memory.db` | 会话、消息、记忆向量、待归档队列、体检档案 |
| `databases/timer.db` | 定时任务、运行台账 |
| `databases/knowledge.db` | 书 / 章 / 条目、游标、审计 |
| `databases/pattern.db` | 任务指纹与工具序列 |
| `shared_prefs/*` | 厂商配置、门禁档位、外观、人设 |
| `files/attachments/` | 附件与产物实体 |
| `files/audit/` | 文件删除快照 |
| `Download/Nyral_work/` | 工作目录 |

## 已知限制

- 仅 arm64-v8a；x86 需自行改 `abiFilters`。
- 本地 GGUF 未接入，必须配 API Key。
- 无障碍操作依赖各 ROM 实现；厂商后台限制影响定时任务存活，一次性提醒同样可能迟到。
- root 全自动现装 Termux 的完整链路、现装中断续走、直接 root shell 的清场与巡逻，还没有真机全验；Play 商店版 Termux 也没试过。巡逻管不住清掉标记或升到 root 的进程。
- 首次启动需联网下载嵌入模型，失败可在设置重试。
- 知识库默认关闭，开启后持续消耗辅助模型 token。
- 内置友盟 SDK，同意隐私政策后初始化，可关闭。
- 未上架 Google Play，APK 通过 GitHub / Gitee Releases 分发。

## 协作

协作声明统一维护在 [aixtin/collaboration-statement](https://github.com/aixtin/collaboration-statement)。

## 许可

Nyral 自身的代码是 MIT，见 [LICENSE](LICENSE)。但分发的 APK 不是纯 MIT 的：里面有闭源的友盟 SDK、非自由许可的 junrar、静态编译的 OpenSSH 客户端，嵌入模型则是首次启动才下载的。边界和再分发时要注意的事都写在 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。

主要依赖：OkHttp、JSch、commons-compress、XZ、junrar、BouncyCastle、Rhino、ONNX Runtime、Markwon、commonmark、AndroidX（Media3、core-ktx、RecyclerView）、kotlinx-coroutines、Guava 等传递依赖、友盟 SDK；内置 OpenSSH/OpenSSL/zlib/musl 静态二进制；嵌入模型是 BAAI bge-small-zh-v1.5 的量化版（MIT）。

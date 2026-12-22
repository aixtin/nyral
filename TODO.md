# Nyral 待办

> 版本基线：v2.21.0 / versionCode 176。代码现状：380 个 Kotlin 文件 / 69106 行，49 个测试文件 / 388 个用例，MainActivity 976 行，DiaryActivity 1762 行。

## 待办

- [ ] 一次性提醒在日常使用的真机上没响：有线测试机上准点与迟到都验过，日常机夜里设、次日早上的那条却没有返回结果，多半是省电策略、精确闹钟权限或后台被掐，下个版本拿日志查实了再修，别靠猜。2.21.0 的更新日志已按这个口径写，没保证错过必补响
- [ ] MainActivity 继续瘦身：现 976 行（`io/github/aixtin/nyral/MainActivity.kt`），UI 构建已外提到 25 个 `MainActivity*.kt` 扩展文件与 `render/` 分段渲染，剩余为生命周期与分发逻辑
- [ ] UI 打磨：聊天界面视觉细节、SSH 配置页交互
- [ ] 真机待验：`workdir` 各子动作、`site_auth` Cookie 回灌、中文搜索弹窗、`file_export` 落盘、开源许可证扫描
- [ ] Termux 还没全验的几条腿：root 全自动现装的完整链路（要一台能随便折腾的 root 测试机，别拿日常机卸掉现成环境去试）、现装中断后接着走、直接 root shell 的清场与巡逻、Termux 本身有 root 时的巡逻账目、Play 商店版 Termux、慢网络下下载看门狗的真实手感。没 root 的整条链和 root 桥已经跑通过
- [ ] 确认框之外的使用者可见中文还有尾巴：巡逻通知正文（同一段话也当工具返回值给模型，得先把两边拆开）、定时任务列表和编辑页里落库的时间描述（「每天 08:00」「一次 2026-…」是存储格式，要在显示层重新说一遍）、日记本界面本身那批硬编码、调试服务通知。安全决策那一屏和定时任务通知标题这一轮补全了
- [ ] `docs/RELEASE_PROCESS.md` 和仓库外规则目录里那份已经分叉（README 口径、系统要求、附录清单各说各的），等维护者定哪份准，别自己合并
- [ ] 发版自动化：`scripts/` 现只有 `sensitive_scan.sh` 与 `ui-regression/`，`release.sh`（校验 versionCode 递增 + 全仓 grep 旧版本号）尚未落地，见 [docs/RELEASE_PROCESS.md](./docs/RELEASE_PROCESS.md) §7
- [ ] 工具精简收尾已停止推进：registry 26 个工具（后来加了 `mcp_config`）（`web`/`browser`/`app`/`workdir`/`file`/`site_auth`/`get_time`/`calc`/`read_file_audit`/`memory_search`/`ssh_run`/`js_run`/`sh_run`/`ask_user`/`tool_detail`/`attach_read`/`pdf_page`/`image_view`/`audio_read`/`file_export`/`security_set`/`write_clipboard`/`artifact`/`timer_task_create`/`gen_image`），原计划的 `device_*` 合并无对应工具，作废

## 版本记录（倒序）

- [x] v2.21.0 发版（2026-12-22，versionCode 176）：Termux 工具链——`sh_run(env=termux)` 借手机上的 Termux，root 桥降回它的身份、没 root 走官方 RUN_COMMAND、没装时经使用者同意现装官方包（探速选源、钉住校验、系统安装器），下载源慢时弹窗问换不换，冷启动说实话，脚本文件连内容一起过黑名单并在确认框亮出；长命令与下载看门狗，后台进程清场 / 登记租约 / 巡逻三层；一次性提醒；root 命令带全局视野。收尾这一轮把静默预授权改成独立硬闸（放行档和票据替不了任务自己的授权，静默任务不能现装），隐私政策与免责声明升到协议 v4 并合订成一次同意，对账事件不再发任务名和具体日期时刻，安全决策屏补全英文。root 全自动现装的完整链路还没真机全验，见上方待办

- [x] v2.20.0 发版（2026-12-20，versionCode 175）：默认人设与提示词整版重写——薰衣草猫是底色不是表演，记忆与日记进身份，分段呼吸感优先，常开语言块跟随使用者当前语言（自定义人设也动不了），工具状态用使用者语言且不露内部名；她自己的日记本固定在 `Download/Nyral_work/diary/`（常开块单开，不规定格式频率，只禁止写钥匙和敏感信息，workdir 工具白名单放行 diary 子目录）；自定义人设上限 200→2000 字；长按复制挂到整棵段视图树，流式收尾、表格单元格和链接段都不再时好时坏，长按链接抬手不再跳浏览器
- [x] v2.19.2 发版（2026-12-20，versionCode 174）：日记日期错位修复——归档入库保留消息原始时间（不再填归档时刻），数据库迁移 v18 保守解析正文时间前缀一次性修回历史记忆时间（省年分按消息不晚于入库定年，同源块整组跟随，解析不了不动），受影响日记页作废后走限量补写重写，定稿页不动；编辑记忆不再挪时间
- [x] v2.19.1 发版（2026-12-20，versionCode 173）：补丁版——配置快照同源（主对话一轮一份快照、后台每条现拿，辅助配置缺字段整套回退主模型，不再拼出新地址+旧钥匙），401/403 一次就停本轮后台任务（SHA-256 指纹黑名单，改配置自动放行），本地模型/空钥匙跳过后台；辅助模型页补鉴权（Bearer / x-api-key / 自定义 Header，跟随主模型）；老使用者升级首启日记限量补写（最近优先、今天不写、每轮最多 10 天，与记忆索引共用 30 次预算且索引至少留 20，60 秒合并窗口，欠账超 10 天时日记页脚注提示并可暂停）；摘 [recallsrc] 日志，记忆库 upgradeAll 按版本号调序并补 v13 回归测试
- [x] v2.19.0 发版（2026-12-19，versionCode 172）：记忆日记翻页定版为覆盖平移，封面与内页同一套滑动语言，仿真卷页整套删除；发版收尾一轮——lint 8 个 error 归零、detekt 关掉两条与工程约定冲突的规则并重生成基线、敏感扫描脚本重写（具体值移到仓库外配置，缺配置直接报错）、junrar/Rhino/OkHttp 安全补丁、补 `THIRD_PARTY_NOTICES.md` 并让 APK 保留 LICENSE/NOTICE、撤 AVFIX 日志与带聊天正文的日志、靶场地址移出仓库
- [x] v2.18.4 发版（2026-12-13，versionCode 171）：新增 Diag 全量诊断日志框架（logcat 与自有文件双写 `/sdcard/Nyral/logs/app/diag.log`、按 tag 限流、崩溃前 flushSync 保证现场落盘、崩溃报告带上最近日志，全量替换 `android.util.Log`）；修复打字机触摸卡死与孤儿 holder 自旋死锁（`userTakeover` 被可点击子 View 消费 DOWN/UP 后永久 stuck → 改在 `dispatchTouchEvent` 跟踪 `fingerDown` + 2s 看门狗驱动，新增 `forceFinishTypewriter` 把未追平段推到全文并注销帧循环清理孤儿 holder）；修复旋转后不再自动滚动（`scrollUserScrolled` 一旦置位 `alignTurnToViewport` 提前返回致 `onScrolled` 永不回调 → `resolveUserScrolled` 从真实几何推导解除钉住，新增 `RotationFollow` 旋转后 900ms 过渡窗逐帧补底），手机锁竖屏（`smallestScreenWidthDp<600` 锁竖屏，平板/折叠展开放开旋转，首帧布局前设定不触发重建）；MCP「模型拿不到工具」根因修复（中文服务名生成非 ASCII function name 导致整个请求 400 + `loaded` 加载失败也置 true 永不重试 → `sanitizeName` 强制 ASCII + 全失败 30s 退避重试），新增 `mcp_config` 自助接入工具（add/list/test/del，add/del 弹原生对话框展示真实 URL 与声明工具列表二次确认，静默定时任务不可调 add/del）；新增 DeepSeek 流式 TTS（边生成边读，默认关闭，仅自动朗读开 + DeepSeek 音色 + 有 key 时生效，含流式文本切句/超时看门狗/PCM 实时写轨道/代际计数器作废过期回调/早结束自动续播）；思考行改用与工具行一致的卡片样式（抽出 `applyInlineCardStyle` 共用圆角 + AI 气泡底色外壳，思考行此前为扁平无底色）
- [x] v2.18.3 发版（2026-12-11，versionCode 170）：模型选择弹窗点击区域修复（供应商行与子模型块改整行/整卡可点，不再要求精确点中文字；仅当前供应商/当前模型带卡片底色，与抽屉会话卡片同款，其余保持无底色，文字高亮与绿点不变）；流式正文不输出修复（按下不再立即冻结打字机，位移超触摸阈值才冻结，收尾清接管标记并按内容块状态补注册，解决"只有思考没有正文、重启后才出现"）；输入区与键盘逐帧同步修复（insets 恢复去掉抽屉态限制；抽屉内搜索框与聊天输入栏共用 insets 时不再互相顶起），并清理键盘诊断日志（ime_diag.log）与 400ms 巡检看守；抽屉关闭自动收回搜索框、搜索后放大镜不再跳位、搜索框展开/收起动效统一到 UiMotion；主题色微调（Discord 底 #FCFCFC、卡片 #F7F7F7），会话列表当前会话改主题色文字 + 浅卡片底（撤描边）；预测性返回开启 enableOnBackInvokedCallback，Android 15+ 返回键恢复生效；浏览器后退不再落入欢迎页/about:blank（新增 BrowserBackHistory 与单测）；ANR 修复（悬浮球偏好后台预热、补授权等待移出主线程）；果冻弹窗统一走 UiMotion 时长与插值器
- [x] v2.18.2 发版（2026-12-10，versionCode 169）：思考行/工具行点击统一为底部「查看过程」面板（流式中不再原地展开抽屉，改弹面板展示当时快照；摘要行点击改读数据侧时间线，与行点击同源同格式；流式/收尾/历史三态共用同一正文构建，思考全文超 12000 字截断标注、落库仍存全文）；流式跟随修复（移除残留的接管标记，输出中点思考/工具/摘要行不再冻结自动追底、正文不再流到屏外；空输出兜底扩展到无工具轮次，只输出思考不出正文时引导重试一次，重试仍空则显式占位提示，不再静默落库空消息）；修复思考行抽屉误插水平动作槽导致的大段空白（抽屉改插所在竖直容器，行归档进历史时顺手收掉孤儿抽屉）；清理退役状态行/片段轮播/原地展开机制及 500 余行死代码与配套字符串；分屏适配（模型选择弹窗改为内容区滚动+按钮钉底，模型下拉弹层按锚点上方空间限高、按窗格内宽限宽；浏览器字幕条改为恒锚定输入栏上缘，矮窗格下不再叠压输入区）；外观页标题设置分组置顶，避免展开键盘时输入框被遮挡；抽屉与搜索框重做（推挤式抽屉：主界面右移并缩为 0.96 圆角卡片、抽屉内容 0.14W 视差、220ms 临界阻尼弹簧吸附，面板沉底常驻、开启后垫在主界面之下；拖拽与动画收敛到 DrawerMotion/DrawerDragController 的同一进度量，替换旧 animateDrawer；标题行搜索框点击放大镜向左展开，动画结束后聚焦并弹出键盘，收起时清空输入并收起键盘）；代码审查清理（删除 17 个零引用内部声明、重复文件、无用扩展与资源，清理 1792 处未使用 import 与全部已确认的无效参数并同步调用点；修复 SSH 私钥字段状态分裂；detekt baseline 随签名变化同步）
- [x] v2.18.1 发版（2026-12-09，versionCode 168）：横屏/分屏滚动适配（模型配置页与安全中心内容包 ScrollView，与设置页同款；横屏下页面内容不再被斩断——手机分屏时不能滚动很多事做不了、变相适配平板、顺带适配小屏手机，一举几得）；状态行三态恒高（思考行/打点行/摘要行切换不再跳变：淡入去位移、打点行与思考行 minimumHeight 26dp、流式摘要让位）；冷启动闪动根治（会话恢复挂锚底标记、布局锚定末行、欢迎卡幂等对齐）；键盘抖动修复（短回复揭示判据修正 + jumpToBottom preDraw 补偿）；打字机速度连续化（追墨上限台阶改 smoothstep 连续曲线、收尾从实时速度起步不整段糊出、表格尾限速撤销）；表格流式抖动治理（列宽冻结 minWidth、流式显示文本剥未闭合星号与孤立代理项）；清理 SCROLLDBG/TYPEDBG/TABLECOL 打点与取证死代码
- [x] v2.18.0 发版（2026-12-08，versionCode 167）：联网搜索接入 Tavily 优先引擎（新增 设置 → 搜索设置 页填 key，配置后 web 搜索优先走 Tavily；key 经 Android Keystore AES-GCM 加密存储，旧明文自动迁移；输入框掩码显示；key 无效/额度用完等异常随搜索结果透出给 AI，读后即清）；流式消息滚动与键盘逐帧跟随、表格填充去逐行渐隐修闪烁、打字机 32ms 节流与慢模型跟墨、聊天流内联安全确认卡移除（底部面板为唯一入口）、浏览器根卡片旋转白屏修复；安全加固：备份恢复预校验 zip 条目拒绝路径穿越、定时任务夏令时安全解析、附件/文档/产物存储原子写入（含回归测试）、流管线工具调用与内容增量显式路由、Manifest 修 SecurityConfirmReceiver 类引用（后台确认此前失效）；清理 minSdk 31 以下死分支与未用资源
- [x] v2.17.0 发版（2026-12-07，versionCode 166）：滚动逻辑抄底重做（删钉顶/翻页占位等旧机制，收敛为唯一对齐不变量，一键到底按钮 1.5s 自动消失、滑动重现）；门禁确认与 AI 提问（ask_user）合并为底部滑出面板共用底座，决策留痕退出聊天流且历史留痕随升级清理；「查看过程」改同一底部面板；浮层键盘避让统一收口进全局入口；聊天/Agent 两态与流式/历史间距统一（历史渲染多叠 8dp 上边距根因修复，摘要行三态统一 26dp）；思考行槽位高度贴合内容；慢模型打字机跟墨（降至模型速度 85% 消顿挫）；浏览器修复：驾驶舱二次打开白屏、字幕条展开面板跟随键盘、圆点残留、状态文案闪变、双击展开与弹层冲突让位；语音按钮滚动复用丢失修复；GPL 组件（proot/talloc/rootfs）自代码与历史剥离，Linux 工位仅自用不进分发；界面英文文案三批；lint 修 WrongConstant/StringFormatMatches 两处
- [x] v2.14.1 发版（2026-11-30，versionCode 162）：修头像与消息首行对齐（流式/静态行布局覆盖 topMargin 致对齐量无效，改挂 paddingTop 统一收口；产物卡胶囊 att-link 判不中改 contains）；修头像裁剪框最大尺寸拖动越界（钳制浮点容差防误判）；README 布局美化与真机截图换新
- [x] v2.14.0 发版（2026-11-30，versionCode 161）：Discord 视觉语言全站改版（36 页，浅色主题/行式布局/扁平标题栏/阶段态标题）、minSdk 29→31、HttpURLConnection 全量迁移 OkHttp、删除无引用旧首启设置页、默认值调整（行动轨道默认关、聊天背景顶/底栏默认普通透明）、修定时任务空回复误落成功、清除脚本注释中泄露的设备序列号并补强敏感扫描规则
- [x] v2.13.0 发版（2026-11-22，versionCode 157）：输入栏三槽位与门禁按钮、附件常驻行、键盘满高基准采样时机与双向自愈、背景层只增不减、分级玻璃按钮；Android 10 相册改 ACTION_PICK、MediaStore 拍照、CAMERA 运行时权限、无摄像头门禁。注：v2.12.1–v2.12.6（151–156）仅内部装机验证，未打 tag 未发布，已并入本版
- [x] v2.11.1 发版（2026-11-20，versionCode 149）：Android 10 冷启动首点附件面板弹出即收回修复（高度差反推只认两档 + preDraw 让位加键盘高>0 前置）；README 版本记录改为只展开最新两条
- [x] v2.11.0 发版（2026-11-20，versionCode 148）：表情抽屉与 AI 表情标记链路整体切除（输入栏只剩功能键+发送键）；产物查看器三类渲染与通道扩容（kind=file 直挂本地文件、二进制上限跟随上传配置默认 20MB、音视频打开即播、AspectVideoView 按真实分辨率等比缩放、md 改富文本与块级渲染修表格、singleTop+onNewIntent 修栈顶不刷新）；大附件改流式解析修 OOM；工具壳净化唯一出口（StreamSanitizer/ToolWhitelist，上屏+落库+提示词三侧收口，存量气泡去壳）；TaskService 改 specialUse 修 Android 15+ dataSync 配额超时闪退；华为 Android 10 冷启动 ANR 修标题栏图标同步 inflate。注：v2.10.1（147）仅内部装机验证，未打 tag 未发布，已并入本版
- [x] v2.10.0 发版（2026-11-18，versionCode 146）：记忆索引层 v14（索引页/#id 回填/检索取真 user 消息/NaN 清洗与前3轮强制检索）、冷启动 ANR 三修（媒体扫描异步/WebView 懒创建/ONNX 延迟加载）、定时任务收尾对账上报、Android 10 键盘遮挡修复、帧统计导出、异常退出只认主进程
- [x] v2.9.32 发版（2026-11-16，versionCode 145）：检查更新页独立化（版本详情 + 更新内容 + 历史版本 + 三渠道下载，GitHub/Gitee 双源竞速 + 响应耗时 + 一小时缓存）、流式卡死三闸收口（首内容 90s / 无进展 120s / 单轮 600s，保留半截正文，取消原因三型分型）、键盘与表情抽屉同帧让位消抖、Agent 模式思考与工具展现回归聊天模式形态（折叠开关置 false，代码留存可回退）
- [x] v2.9.31 发版（2026-11-15，versionCode 144）：合并 v2.9.24 之后全部未发布改动一次性发版（v2.9.25–v2.9.30 为内部迭代，不单独打 tag）——任务投递闸门与执行台账、岗位四页拆分与体检、认领 slot 后进程被杀漏跑的补跑链路、30 分钟看门狗、会话悬空自动重建回绑；TimerKeepAlive 改 specialUse + 三个 dataSync 服务 onTimeout 兜底；工作目录重复后缀纠正与 Markdown MIME 修复、残留副本清理与删除审计、真机文本注入改 manual 前台服务；ColorOS 16 实况通知上岛与失败独立告警渠道；引导页/权限页重构、首页整屏空态、知识库统一列表样式与长列表滚动修复；输入栏记忆召回状态点骨架落地
- [x] 工具精简第一批（2026-11-11，未发版）：registry 32→27、白名单 25→12 生效；删 hotOrder 死代码（893B，零调用，排序/压缩已由 buildToolsArray 内联）；SecurityConfig 增 normalizeAllowKey 且 riskOf 改为先归一后分级（堵死模型沿用旧工具名把 HIGH 降为 MEDIUM 绕过确认门禁）；定时任务 allow_tools 读取/回显/创建入参三处归一。后续 registry 收敛到 25，见上方待办
- [x] v2.9.24 发版（2026-11-10，versionCode 137）：大附件 OOM 根因修复（读取按声明长度先分配后校验→改为先校验再分配、闸门前移到扩容前、内联上限按堆 1/12 动态、表情抽屉/工作目录缓存封顶）；异常退出判定改 ApplicationExitInfo 裁决（压掉 22 份误报）+ recentLogs 读文件历史；状态带模型名瘦身为「厂商 · 尾部规格」且上下文用量独立成段恒可见；浏览器模式面板/接管合并分段胶囊、贴右缘与底色等高同圆角、接管文案改「交还」
- [x] v2.9.23 发版（2026-11-10，versionCode 136）：开机自启三层重排真机补测（红米 MIUI 14 四条通道全通 + 幂等去重）；修强停后 hasAlarm() 误判齐全导致漏重排（启动改走 force 无条件重排 + 期望触发时刻锚点 10min 宽限）；修改时间/改时区因判据探不到绝对时刻变化而漏重排（两广播强制重排）；ColorOS 仍被 OplusAppStartupManager 拦开机广播与兜底 Job
- [x] v2.9.22 发版（2026-11-09，versionCode 135）：定时唤醒 P0（pendingStop 跨实例残留吞掉真实闹钟，新增 startTimerTask 专用入口 + 5s 补停时限）；流式首字吞字 P0（reasoning_content 与 content 同帧时 continue 丢正文）；工具调用 XML 泄漏三路径拦截 + 历史污染清理；关于页链接三段重排 + GitHub/Gitee/腾讯频道；移除升级后活人弹窗、反馈入口迁至关于页；sh_run 别名 / 描述互指 / js_console / web_streak 四项修复
- [x] 移除升级后「检测活人」弹窗（2026-11-09）：MainActivity 不再调用 AliveCheck.maybePrompt，`AliveCheck.kt` → `Feedback.kt` 只保留建议提交；「意见反馈」入口加入设置-关于页（中英双语 about_28/29），复用 /crash 通道 `type: FEEDBACK`；PRIVACY / README / 本待办同步更新
- [x] v2.9.21 发版（2026-11-08，versionCode 134）：聊天模式产物卡恢复可点（纯文本路径保活 att:// 链接、仅在有链接时挂 LinkMovementMethod）；产物名预算改为按当前模式气泡实际宽度换算（聊天模式扣除 120dp 头像列）；聊天模式「显示 Markdown」开关下线、正文恒渲染 Markdown，格位替换为「视频直发」开关并移除设置页临时行；含前台服务超时闪退与 Android 10 inset 崩溃修复、反馈回执 device 字段
- [x] v2.9.20 发版（2026-11-08，versionCode 133）：活人弹窗可靠性修复（焦点重试耗尽强制弹、检测间隔 60s→1s、last_version 缺失不再误判首装、标记改为展示后写入）；取消与点卡片外部均上报 `answer: cancel`（确认仍为 `answer: yes`），取消入口改为无底色无边框 12sp 灰字按钮；合并发布 v2.9.11 起未单独发布的活人弹窗功能
- [x] v2.9.11 发版（2026-11-08，versionCode 124）：升级后首次进入弹「检测活人」（确认→发 type: PULSE 匿名回执；取消→完全静默且本版不再问），随后可选「提个建议」输入框（type: FEEDBACK，≤500 字，仅点提交才上传）；复用 /crash 通道（服务端需 type: 首行），崩溃开关关闭时整体跳过
- [x] v2.9.10 发版（2026-11-08，versionCode 123）：detekt 7 项清零后重发（错误卡构建拆分、错误文案规则表化）；v2.9.9 置为 pre-release，latest 指向本版
- [x] v2.9.9 发版（2026-11-08，versionCode 122）：断流无换行残余不再被丢（半截回复保留、零输出才留错误卡）；错误文案两层化（人话原因 + 原始报文折叠）；放弃 F-Droid 渠道，移除 IS_FDROID 标志与商店跳过分支
- [x] 渠道决策（2026-11-08）：放弃 F-Droid 分发（平台未接受本项目），仅保留 GitHub / Gitee 双端 Release；已移除 DebugServer 无关的 IS_FDROID 构建标志与 UpdateChecker 商店渠道跳过分支，历史 CHANGELOG 条目保留
- [x] v2.9.8 发版（2026-11-07，versionCode 121）：流式断流半截工具参数不再被执行；工具降级按 provider|model 冷却重探；工具参数阶段进度与中断补偿；Markdown 块缓存 LRU；真机 UI 回归套件入库
- [x] CI 门禁收尾（2026-11-07，未发版）：Detekt 30 → 0（StreamPipeline/MemoryTools/DebugServer/LocalEngine 实修 + streamOnce 结构性规则显式声明）；Nightly 模拟器段搬入 .github/scripts/nightly_emu.sh，修复多行块被逐行拆成 sh -c 执行导致的持续红
- [x] 流式工具参数阶段反馈 + 中断补偿（2026-11-07，v2.9.8）：P2-1 工具参数流式生成期间在等待行显示"正在生成 xxx · N KB"（512 字节/800ms 节流，正文流式中不打扰）；P2-2 使用者停止/取消时，对"参数已完整 + 语义幂等"的产物写入调用补偿执行，取消态提示改为"已停止；中断前生成的产物已保存"；真机 always_finish_activities 关回 0
- [x] v2.9.2 发版（2026-11-05，versionCode 115）：生图通道扩展（智谱 GLM-Image/CogView、火山方舟 Seedream，方舟不下发 size）；生图产物上限 512KB→4MB + JPEG 降质兜底；Key 纯手填（移除 sk- 自动提取）；测试按钮 1024；双端 Release 附正式签名 APK
- [x] v2.9.1 发版（2026-11-05，versionCode 114）：双通道下载与 F-Droid 通道支持；版本号补发
- [x] v2.9.0 发版（2026-11-04，versionCode 113）：文件管理页重构（AI 产物角标/分组/批量删除）/删除审计闭环/read_file_audit 只读工具/AI 生图配置（GenConfig）/产物查看通道分离+大文件 OOM 修复；双端 Release 附正式签名 APK
- [x] v2.8.30 发版（2026-11-03，versionCode 112）：备份/还原（密码加密+版本自适应保险）/抽屉拍照/AI 产物通道；修复聊天气泡越界、头部表情正文重复、设备面板读数不全、头像裁剪 ANR；双端 Release 附正式签名 APK
- [x] v2.8.29 发版（2026-11-01，versionCode 111）：资料页/聊天背景/默认主题/汉堡页/思考自适应/流式块级安全/SSH直连与 ssh_config_add/三层终止/泄漏拦截增强，双端 Release 附正式签名 APK
- [x] v2.8.27 发版（2026-10-31，versionCode 109）：安全加固批次（调试端口注入修复/未授权请求防护/令牌加强/进程回收身份核验/远端重试收紧/确认与等待体验修复），真机回归通过；GitHub/Gitee 双端 Release 附正式签名 APK
- [x] v2.8.16 发版（2026-10-29，versionCode 99）：ANR 看门狗只记录真卡死（剔除整机冻结造成的假 ANR）+ 弹窗背景模糊；GitHub Release 附正式签名 APK
- [x] v2.8.14 发版（2026-10-27，versionCode 97）：弱机长文收尾防 ANR（文本块段落级切碎 + 成品文本 SpannedString/StaticLayout 化 + finishContent 分帧显现），根治「一调用工具就无响应」类卡顿，GitHub/Gitee 双端 Release 附正式签名 APK
- [x] v2.8.13 发版（2026-10-26，versionCode 96）：全 UI 主题化收口（自绘 SwitchView 主题开关 + Markdown 语义色随主题 + 状态色收敛 Ui.OK/DANGER）+ 视频抽帧 SurfaceTexture+PixelCopy 修复 MTK 原生崩溃 + 附件链路优化（识图/音频内联直发、Office 文档可读、表情动图不再误判视频），GitHub/Gitee 双端 Release 附正式签名 APK
- [x] v2.8.7 发版（2026-10-26，versionCode 70）：修复 Agent 模式使用者视频/图片气泡左右越界与圆角被裁直角（v2.8.0 回归）、思考/工具胶囊塌缩成半个图标、流式淡出被取消导致气泡空白；补齐 98 个英文资源；双端 Release 发布
- [x] v2.8.4 发版（2026-10-24，versionCode 67）：近期日志毫秒时间戳（HH:mm:ss.SSS，兼容旧格式）+ ANR 存活探测抓现场（captured_while_blocked 标记）；双端 Release 发布
- [x] v2.8.2 发版（2026-10-20，versionCode 65）：欢迎卡片门禁按钮 auto 档未选中改不透明实底（与 strict 一致），不再深色背景显黑；双端 Release 发布
- [x] v2.8.1 发版（2026-10-20，versionCode 64）：记忆库 v12 迁移 + onOpen 幂等补列（src_session_id/src_msg_no）修复老库必崩；全 App 主题化 Theme.Nyral；返回按钮 Lucide 化；全局弹窗动画统一 fadeScaleShow；页面切换动画；双端 Release 发布
- [x] v2.8.0 发版（2026-10-20，versionCode 63）：知识库自动沉淀（默认关闭）；video_frame 未传 timeMs 默认多帧采样 + 单帧超限报错回传真实时长；LocalEngine 多帧强制逐帧描述；空参熔断；思考面板宽度解耦；ANR Watchdog；文档占位幻觉警示；双端 Release 发布
- [x] v2.6.0 发版（2026-10-15，versionCode 47）：任务 MVP（AI 创建定时任务 timer_task_create + 任务级能力预授权 + X-Nyral-Task-ID 请求头 + 执行完成系统通知 + 闹钟续期/重排修复）+ 审计页状态栏遮挡修复，GitHub/Gitee 双端 Release 附正式签名 APK
- [x] v2.5.3 发版（2026-10-10，versionCode 46）：聊天背景顶栏/输入框栏透明化（不透明/普通透明/静态毛玻璃）+ 全圆角与分隔线避弧 + 表情抽屉图标主题化，GitHub/Gitee 双端 Release 附正式签名 APK
- [x] v2.5.2 发版（2026-10-08，versionCode 45）：手势交互重构收尾（三面板规则统一 + 左抽屉跟手滞后修复 + BrowserSlideController 重构），GitHub/Gitee 双端 Release 附正式签名 APK
- [x] v2.5.1 发版（2026-10-07，versionCode 44）：黑屏浏览器 scan 挂死修复（waitStable rAF→setTimeout）+ DebugServer /v1/browser/text 端点补挂 + WAKE_LOCK 保活权限，GitHub Release v2.5.1 附正式签名 APK
- [x] v2.4.0 发版（2026-10-06，versionCode 42，minSdk 24→29）：浏览器自动化闭环修复（交互元素 16px 阈值、无文字图标/菜单兜底、contenteditable 富文本输入、视口外元素处置）+ token 遮罩死锁修复
- [x] v2.1.1 发版（2026-10-02，versionCode 34）：表格单元格垂直居中修复（聊天/Agent 双模式一致）+ 慢放迁移调试弹窗 + 浏览器面板按钮 + 聊天模式气泡宽度恢复对称
- [x] v2.1 发版（2026-10-02，versionCode 33）：表格渲染方案 C 落地，MdTableView 重写为气泡内独立 TableView 块化、WRAP_CONTENT 自适应、修复含行内代码单元格整格空白、清理旧表格类（ADR-014）
- [x] v2.0 发版（2026-09-13，versionCode 30）：正式签名发布（自建 keystore 接入 release signingConfig，密钥异地备份）+ 版本号动态化修复更新检测
- [x] v1.3 发版（2026-09-11，versionCode 23）：开源准备收口（浏览器模块与 Markdown 渲染源码入库、脱敏内网 IP、清理备份/补丁脚本）+ 开发者文档（docs/README + ADR）

## 里程碑（非发版）

- 2026-11-07：Nightly 模拟器段定位收敛——GitHub Hosted Runner 无 KVM（`-accel off` 全软件模拟）导致 system_server ANR + WebView renderer 崩溃，range T1-T6 不可归因；改为「装/起/DebugServer 就绪/无 FATAL」冒烟门禁 + 性能观测，渲染级回归改由真机 `scripts/ui-regression/run_all.sh` 承担
- 2026-10-02：引用块竖线/分割线渲染（QuoteBarSpan/HrSpan，commit 4b175bd 阶段6）+ 表格首列整格空白修复（collectCellText 递归，669dea9）+ 表格横滑 v3 公共版（TableScrollWrap）+ 整表统一列宽（colMaxChars v7）
- 2026-09-29：开源收口（安全加固与清理 9150c73）+ targetSdk/compileSdk 升 36（AGP 8.13.0 + Gradle 8.13，为 Android 16 Live Updates 接入准备）
- 2026-09-30~10-01：表格样式系列（框线 PRIMARY/最低宽对齐/顶边封顶/单元格内边距）+ 表格方案 B 边框修复（availW/列竖线/行线调浅）+ DebugServer 直发验证链路
- 2026-09-28：rendered 落库基建阶段1（MemoryDb rendered 列 + RenderedCodec Spanned↔JSON + mdCache→rendered→现场渲染三级读取 + 全链路 writeback，ADR-015）
- 2026-09-27/28：D 路线实时 Markdown 渲染落地（第1-5步，见 [落地记录](./docs/D路线落地记录_20260922.md)）+ 消息列表滑动丝滑优化（RecyclerView 形态池化/AiRich 容器池化/flush 分批/漂移补偿）+ 行动轨道原型 + 慢放体系 + 键盘/表情/输入框三层联动修复
- 2026-09-27：首启闪退修复（markwon 并发 CME 加锁串行化）+ 上滑跳闪治理（watcher 去重 + 注册时机修正）+ 停止按钮 Lucide 化 + 全局死代码清理
- 2026-09-25：状态行覆盖式下拉面板（窗帘式挂 chatArea + ScrollView + 动画代际 token 防连点竞态）+ 思考气泡空气泡根治（协议前缀三处兜底）+ 时间线竖线圆点对齐/图标替换 + 思考计数竖排修复
- 2026-09-13：三处并发/时序 bug 修复并真机验证闭环（DebugServer chat 互斥、browser_scan 同步回填、browser open 就绪等待）+ DebugServer keep-alive 吞吐优化 + UpdateChecker NPE 修复（af7135a）
- 2026-08-31：LICENSE（MIT）与 README 补齐；基础单元测试起步（现 25 个测试文件 / 175 个 `@Test`）
- 2026-08-28：模型能力表（ApiConfig.modelCapabilities）：预设=内置表(多模态/纯文本+工具)+名称兜底；自定义模型编辑页新增能力勾选；新增 web 搜索工具（现为 `web` 工具的 `action=search`）；删除 memory_save（MemoryKeeper 全量自动归档取代）+ "记住"语义即时归档
- 2026-08-27/28：关于页改造（品牌区/博客链接/数据项文案）+ UpdateChecker 改跳 GitHub Releases + 仓库描述统一"记忆自托管·模型按需选·开源·免Root"
- v0.3 → v0.6：SSH 双认证 + ED25519 修复；本地记忆（bge 语义检索 + 关键词双路召回）；远程文件系统工具（list/read/write/info）；工具调用格式容错 + ~ 展开 + 连接名模糊匹配；多工具调用循环

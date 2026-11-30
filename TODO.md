# Nyral 待办
- [x] v2.14.1 发版（2026-11-30，versionCode 162）：修头像与消息首行对齐（流式/静态行布局覆盖 topMargin 致对齐量无效，改挂 paddingTop 统一收口；产物卡胶囊 att-link 判不中改 contains）；修头像裁剪框最大尺寸拖动越界（钳制浮点容差防误判）；README 布局美化与真机截图换新
- [x] v2.14.0 发版（2026-11-30，versionCode 161）：Discord 视觉语言全站改版（36 页，浅色主题/行式布局/扁平标题栏/阶段态标题）、minSdk 29→31、HttpURLConnection 全量迁移 OkHttp、删除无引用旧首启设置页、默认值调整（行动轨道默认关、聊天背景顶/底栏默认普通透明）、修定时任务空回复误落成功、清除脚本注释中泄露的设备序列号并补强敏感扫描规则
- [x] v2.13.0 发版（2026-11-22，versionCode 157）：输入栏三槽位与门禁按钮、附件常驻行、键盘满高基准采样时机与双向自愈、背景层只增不减、分级玻璃按钮；Android 10 相册改 ACTION_PICK、MediaStore 拍照、CAMERA 运行时权限、无摄像头门禁。注：v2.12.1–v2.12.6（151–156）仅内部装机验证，未打 tag 未发布，已并入本版
- [x] v2.11.1 发版（2026-11-20，versionCode 149）：Android 10 冷启动首点附件面板弹出即收回修复（高度差反推只认两档 + preDraw 让位加键盘高>0 前置）；README 版本记录改为只展开最新两条
- [x] v2.11.0 发版（2026-11-20，versionCode 148）：表情抽屉与 AI 表情标记链路整体切除（输入栏只剩功能键+发送键）；产物查看器三类渲染与通道扩容（kind=file 直挂本地文件、二进制上限跟随上传配置默认 20MB、音视频打开即播、AspectVideoView 按真实分辨率等比缩放、md 改富文本与块级渲染修表格、singleTop+onNewIntent 修栈顶不刷新）；大附件改流式解析修 OOM；工具壳净化唯一出口（StreamSanitizer/ToolWhitelist，上屏+落库+提示词三侧收口，存量气泡去壳）；TaskService 改 specialUse 修 Android 15+ dataSync 配额超时闪退；华为 Android 10 冷启动 ANR 修标题栏图标同步 inflate。注：v2.10.1（147）仅内部装机验证，未打 tag 未发布，已并入本版
- [x] v2.10.0 发版（2026-11-18，versionCode 146）：记忆索引层 v14（索引页/#id 回填/检索取真 user 消息/NaN 清洗与前3轮强制检索）、冷启动 ANR 三修（媒体扫描异步/WebView 懒创建/ONNX 延迟加载）、定时任务收尾对账上报、Android 10 键盘遮挡修复、帧统计导出、异常退出只认主进程
- [x] v2.9.32 发版（2026-11-16，versionCode 145）：检查更新页独立化（版本详情 + 更新内容 + 历史版本 + 三渠道下载，GitHub/Gitee 双源竞速 + 响应耗时 + 一小时缓存）、流式卡死三闸收口（首内容 90s / 无进展 120s / 单轮 600s，保留半截正文，取消原因三型分型）、键盘与表情抽屉同帧让位消抖、Agent 模式思考与工具展现回归聊天模式形态（折叠开关置 false，代码留存可回退）
- [x] v2.9.31 发版（2026-11-15，versionCode 144）：合并 v2.9.24 之后全部未发布改动一次性发版（v2.9.25–v2.9.30 为内部迭代，不单独打 tag）——定时岗位投递闸门与执行台账、岗位四页拆分与体检、认领 slot 后进程被杀漏跑的补跑链路、30 分钟看门狗、会话悬空自动重建回绑；TimerKeepAlive 改 specialUse + 三个 dataSync 服务 onTimeout 兜底；工作目录重复后缀纠正与 Markdown MIME 修复（不再被追加 .txt）、残留副本清理与删除审计、真机文本注入改 manual 前台服务；ColorOS 16 实况通知上岛与失败独立告警渠道；引导页/权限页重构、首页整屏空态、知识库统一列表样式与长列表滚动修复；工具精简第一批收尾（32→27）；输入栏记忆召回状态点骨架落地

- [x] 工具精简第一批落地（2026-11-11，未发版）：registry 32→27（web_search/web_fetch/web_download→web(action=search|fetch|download)、artifact_save/artifact_save_bin→artifact(kind=text|binary)、ssh_config_add→ssh_run(action=add_config)），六处同步点落地、白名单 25→12 生效（BUILTIN_TOP_N 16 全量常驻 + 其余靠 tool_detail 按需激活）；删 hotOrder 死代码（893B，零调用，排序/压缩已由 buildToolsArray 内联）；SecurityConfig 增 normalizeAllowKey 且 riskOf 改为先归一后分级（堵死模型沿用旧工具名把 HIGH 降为 MEDIUM 绕过确认门禁）；定时任务 allow_tools 读取/回显/创建入参三处归一，旧 key 任务不再静默失效（真机 8 条任务现网 allow_tools 全空，无遗留风险）；工具返回文本与描述中的旧工具名统一改复合调用形式，避免诱导模型调用已合并工具；130 单测全绿、assembleRelease(R8) 通过、真机覆盖安装启动无崩溃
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

- [x] CI 门禁收尾（2026-11-07，未发版）：Detekt 30 → 0（StreamPipeline/MemoryTools/DebugServer/LocalEngine 实修 + streamOnce 结构性规则显式声明，129 单测与真机 7 场景回归通过）；Nightly 模拟器段搬入 .github/scripts/nightly_emu.sh，修复多行块被逐行拆成 sh -c 执行导致的持续红

- [x] 流式工具参数阶段反馈 + 中断补偿（2026-11-07，v2.9.8）：P2-1 工具参数流式生成期间在等待行显示"正在生成 xxx · N KB"（512 字节/800ms 节流，正文流式中不打扰）；P2-2 用户停止/取消时，对"参数已完整 + 语义幂等"的产物写入调用（artifact_save / artifact_save_bin / workdir write）补偿执行，取消态提示改为"已停止；中断前生成的产物已保存"；真机 always_finish_activities 关回 0

- [x] v2.9.2 发版（2026-11-05，versionCode 115）：生图通道扩展（智谱 GLM-Image/CogView、火山方舟 Seedream，方舟不下发 size）；生图产物上限 512KB→4MB + JPEG 降质兜底；Key 纯手填（移除 sk- 自动提取）；测试按钮 1024；双端 Release 附正式签名 APK

- [x] v2.9.1 发版（2026-11-05，versionCode 114）：双通道下载与 F-Droid 通道支持；版本号补发

- [x] v2.9.0 发版（2026-11-04，versionCode 113）：文件管理页重构（AI 产物角标/分组/批量删除）/删除审计闭环/read_file_audit 只读工具/AI 生图配置（GenConfig）/产物查看通道分离+大文件 OOM 修复；双端 Release 附正式签名 APK

- [x] v2.8.30 发版（2026-11-03，versionCode 112）：备份/还原（密码加密+版本自适应保险）/抽屉拍照/AI 产物通道；修复聊天气泡越界、头部表情正文重复、设备面板读数不全、头像裁剪 ANR；双端 Release 附正式签名 APK

- [x] v2.8.29 发版（2026-11-01，versionCode 111）：资料页/聊天背景/默认主题/汉堡页/思考自适应/流式块级安全/SSH直连与ssh_config_add/三层终止/泄漏拦截增强，双端 Release 附正式签名 APK
- [x] v2.8.27 发版（2026-10-31，versionCode 109）：安全加固批次（调试端口注入修复/未授权请求防护/令牌加强/进程回收身份核验/远端重试收紧/确认与等待体验修复），真机回归通过；GitHub/Gitee 双端 Release 附正式签名 APK
- [x] v2.8.16 发版（2026-10-29，versionCode 99）：ANR 看门狗只记录真卡死（剔除整机冻结造成的假 ANR）+ 弹窗背景模糊；GitHub Release 附正式签名 APK
- [x] v2.8.7 发版（2026-10-26，versionCode 70）：修复 Agent 模式用户视频/图片气泡左右越界与圆角被裁直角（v2.8.0 回归：用户气泡最大宽误用全屏宽）、思考/工具胶囊塌缩成半个图标、流式淡出被取消导致气泡空白；补齐 98 个英文资源；双端 Release 发布
- [x] v2.8.4 发版（2026-10-24，versionCode 67）：近期日志毫秒时间戳（HH:mm:ss.SSS，兼容旧格式）+ ANR 存活探测抓现场（captured_while_blocked 标记）；双端 Release 发布
- [x] v2.8.2 发版（2026-10-20，versionCode 65）：欢迎卡片门禁按钮 auto 档未选中改不透明实底（与 strict 一致），不再深色背景显黑；双端 Release 发布
- [x] v2.8.1 发版（2026-10-20，versionCode 64）：记忆库 v12 迁移 + onOpen 幂等补列（src_session_id/src_msg_no）修复老库必崩；全 App 主题化 Theme.Nyral；返回按钮 Lucide 化；全局弹窗动画统一 fadeScaleShow；页面切换动画；双端 Release 发布
- [x] v2.8.0 发版（2026-10-20，versionCode 63）：知识库自动沉淀（默认关闭）；video_frame 未传 timeMs 默认多帧采样 + 单帧超限报错回传真实时长；LocalEngine 多帧强制逐帧描述；空参熔断；思考面板宽度解耦；ANR Watchdog；文档占位幻觉警示；双端 Release 发布
## 待办
- [ ] 工具精简第二批（待观察）：device_snapshot/device_probe → device(action=snapshot|probe)；gen_image 插件化出内置表；先让第一批跑满一周（重点看 tool_detail 激活成功率与模型误用旧名次数）再动
- [x] 文件/图片/视频发送功能（多模态）：选附件 → 本地压缩 → 复制 cacheDir → Base64 内联发送 → AI 生成描述占位进历史/记忆
      - 处理路径分类定案(2026-08-28)：文本/PDF 本地处理不走模型；图片/视频/音频 必须走模型（多模态）
      - PDF 本地解析提取文本(接解析库)：发 PDF 不用喂视觉模型，省 token
- [x] LICENSE（MIT）与 README 已补齐（2026-08-31）
- [x] GitHub Release 发布（v1.3/v2.0 已发布，附正式签名 APK，更新弹窗已生效；2026-09-13）
- [ ] UI 优化（聊天界面、SSH 配置界面视觉与交互）
- [x] 整理上下文：对话上下文分级管理（短期滚动 / 中期摘要 / 长期按需检索），解决 token 无限累积（ADR-009 已落地）
- [x] 补充基础单元测试（当前 10 个测试文件 49 用例全绿；2026-08-31 列入，已完成）
- [ ] MainActivity 再拆分（已从 4241 行拆到 2552 行，仍偏大；进一步抽 UI/逻辑到独立文件，2026-08-31 列入）
- [x] P0 消息列表 RecyclerView 改造（长会话卡顿根因：ScrollView 气泡渲染不回收，消息多时全量 Measure/布局；2026-09-27 以形态池化 + AiRich 容器池化 + flush 分批 + 漂移补偿落地，随 v2.0 发布）
- [x] DebugServer chat 并发竞态修复（2026-09-13 压测发现并修复：chatLock CAS 互斥，多客户端同时 /v1/chat 不再串话，并发压测验证通过）
- [x] 压测遗留：DebugServer 吞吐上限（2026-09-13 压测结论：50 并发约 278 RPS 封顶；已通过 keep-alive 复用连接优化）
- [x] browser_scan 异步回填竞态修复（2026-09-13 压测发现并修复：scan 端点改同步等待 JS 回填（scanSync 复用 CountDownLatch），同页连续 20 次 scan 元素数稳定 24 无 0 回退）
- [x] browser open 页面就绪等待（2026-09-13 压测发现并修复：open 增加 waitLoaded+loadDoneLatch 等待 onPageFinished，连续 open 各页元素数正常无串页）
- [x] UpdateChecker NPE 修复（2026-09-13，commit af7135a：更新检查空指针防护）
- [x] 发视频 OOM 修复（2026-09-13：MediaFileUtils.readAll 改 8KB 分块流式 + MAX_VIDEO_BYTES 大小上限 + VideoCompressor 转码降内存）
- [ ] 真机验证待确认（2026-09-13 记录）：workdir_grep/head/stats 真机行为、site_auth Cookie 回灌、中文搜索弹窗、ssh_upload/download、开源许可证扫描
- 2026-09-14: 工具自热度排序落地（拍板先做自热度/手动以后再说；新增 ToolHotStore 本地热度统计+衰减、buildToolsArray/hotToolIndex 按热度排序、冷门工具描述压缩不真删；versionCode 31 装机真机验证通过）
- 2026-09-14: root 自动补齐自身权限（RootCheck.grantSelf：pm grant 运行时权限 + appops set 特殊权限；探测到 root 授权后首次进入权限页自动补齐通知/麦克风/悬浮窗/所有文件访问/安装未知应用，尽力而为失败保持手动入口；双页真机验证 6 项全绿）
## 已完成里程碑
- 2026-11-16: v2.9.32 发布（versionCode 145）：检查更新页独立化与双源竞速、流式三闸收口与取消原因分型、键盘抽屉同帧让位、Agent 模式思考工具回归聊天形态
- 2026-11-10: v2.9.24 发布（versionCode 137）：附件发送 OOM 根因修复（先分配后校验）+ 异常退出误报收敛 + 状态带模型名瘦身/上下文恒显 + 浏览器入口胶囊化
- 2026-11-10: v2.9.23 发布（versionCode 136）：自启恢复四通道补测收口 + 强停漏重排、时区漏重排两处判据修复
- 2026-11-05: v2.9.7 发布（versionCode 120）：移除内置语义模型（assets 24MB onnx+voca，APK 58MB→41MB），filesDir 热更单源；下载器弱网韧性改造（分级退避 60s/5min/30min/2h/24h、离线不惩罚、网络恢复自动续传、切源保留断点、读超时 60s、ACCESS_NETWORK_STATE 权限）；新增 4MB 分片下载通道（Gitee 附件 CDN 忽略 Range，分片独立落盘可跨强杀续跑，拼接+MD5+原子替换）；真机清数据冷启动自动落地 24010842B / MD5 acdcad4b，下载中强杀进程重启后从第 4 片续跑成功，双端 Release 附正式签名 APK
- 2026-11-05: v2.9.6 发布（versionCode 119）：冷启动自动下载热更语义模型（失败 24h 退避 + 成功清标记），修复断点续传未校验 Content-Range 起点导致文件膨胀（24MB→44MB）与写入长度无上限，改为 .part 临时文件 + 严格截断 + MD5 通过后原子替换；真机清数据冷启动实测自动落地 24010842B / MD5 acdcad4b，二次启动不重复下载
- 2026-11-05: v2.9.5 发布（versionCode 118）：设置页模型状态修复（ModelUpdater 启动即初始化 + 入口副标题 1s 轮询、补回被 onResume 抹掉的模型状态），真机实测“未下载→下载中 0-93%→已就绪”全链路通过，双端 Release 附正式签名 APK
- 2026-11-05: v2.9.4 发布（versionCode 117）：语义模型热更下载修复批次（manifest.sig 签名地址修正、落盘名 bge_ 前缀对齐、字节级进度实时上报、状态卡 500ms 轮询、Range 200 续传纠正），真机 PJX110 装机实测四项修复全通过，GitHub/Gitee 双端 Release 附正式签名 APK
- 2026-11-05: v2.9.3 发布（versionCode 116）：UI 统一批次（诊断页全局规范接入 + 产物查看页状态栏重叠修复）+ 发布前敏感扫描脚本（合作声明豁免登记），GitHub/Gitee 双端 Release 附正式签名 APK
- 2026-11-01: v2.8.29 发布（versionCode 111）：资料页 + 默认主题 + 汉堡页等用户可见批次与 SSH 直连/三层终止/泄漏拦截增强，GitHub/Gitee 双端 Release 附正式签名 APK
- 2026-10-31: v2.8.27 发布（versionCode 109）：安全加固批次，四项高危（调试端口注入/未授权大请求/进程误杀/远端双执行）全部修复并真机验证
- 2026-10-29: v2.8.16 发布（versionCode 99）：ANR 看门狗只记录真卡死（剔除整机冻结假 ANR，息屏/SIGSTOP 压测 0 假报）+ 弹窗背景模糊，GitHub Release 附正式签名 APK
- 2026-10-27: v2.8.14 发布（versionCode 97）：弱机长文收尾防 ANR（文本块段落级切碎 + 成品文本 SpannedString/StaticLayout 化 + finishContent 分帧显现），根治「一调用工具就无响应」类卡顿，GitHub/Gitee 双端 Release 附正式签名 APK
- 2026-10-26: v2.8.13 发布（versionCode 96）：全 UI 主题化收口（自绘 SwitchView 主题开关 + Markdown 语义色随主题 + 状态色收敛 Ui.OK/DANGER）+ 视频抽帧 SurfaceTexture+PixelCopy 修复 MTK 原生崩溃 + 附件链路优化（识图/音频内联直发、Office 文档可读、表情动图不再误判视频），GitHub/Gitee 双端 Release 附正式签名 APK
- 2026-10-26: v2.8.7 发布（versionCode 70）：Agent 模式媒体气泡越界/圆角裁切、思考胶囊塌缩、流式淡出取消致空白三项修复 + 英文资源补齐，GitHub/Gitee 双端 Release 附正式签名 APK
- 2026-10-24: v2.8.4 发布（versionCode 67）：近期日志毫秒时间戳 + ANR 存活探测抓现场（captured_while_blocked），GitHub/Gitee 双端 Release 附正式签名 APK
- 2026-10-15: v2.6.0 发布（versionCode 47）：定时岗位 MVP（AI 创建定时任务 timer_task_create + 任务级能力预授权 + X-Nyral-Task-ID 请求头 + 执行完成系统通知 + 闹钟续期/重排修复）+ 审计页状态栏遮挡修复，GitHub/Gitee 双端 Release 附正式签名 APK
- 2026-10-10: v2.5.3 发布（versionCode 46）：聊天背景顶栏/输入框栏透明化（不透明/普通透明/静态毛玻璃）+ 全圆角与分隔线避弧 + 表情抽屉图标主题化，GitHub/Gitee 双端 Release 附正式签名 APK
- 2026-10-08: v2.5.2 发布（versionCode 45）：手势交互重构收尾（三面板规则统一 + 左抽屉跟手滞后修复 + BrowserSlideController 重构），GitHub/Gitee 双端 Release 附正式签名 APK
- 2026-10-07: v2.5.1 发布（versionCode 44）：黑屏浏览器 scan 挂死修复（waitStable rAF→setTimeout）+ DebugServer /v1/browser/text 端点补挂 + WAKE_LOCK 保活权限，GitHub Release v2.5.1 附正式签名 APK
- 2026-10-06: v2.4.0 发布（versionCode 42，minSdk 24→29）：浏览器自动化闭环修复（交互元素 16px 阈值、无文字图标/菜单兜底、contenteditable 富文本输入、视口外元素处置）+ token 遮罩死锁修复

- 2026-11-07: Nightly 模拟器段定位收敛——GitHub Hosted Runner 无 KVM（`-accel off` 全软件模拟）导致 system_server ANR + WebView renderer 崩溃，range T1-T6 不可归因；改为「装/起/DebugServer 就绪/无 FATAL」冒烟门禁 + 性能观测，渲染级回归改由真机 scripts/ui-regression/run_all.sh 承担（见该目录 README「CI 与真机的分工」）
- 2026-10-02: v2.1.1 发布（versionCode 34，GitHub Release v2.1.1 附正式签名 APK）：表格单元格垂直居中修复（聊天/Agent 双模式一致）+ 慢放迁移调试弹窗 + 浏览器面板按钮 + 聊天模式气泡宽度恢复对称
- 2026-10-02: v2.1 表格渲染方案 C 落地（versionCode 33）：MdTableView 重写为气泡内独立 TableView 块化、WRAP_CONTENT 自适应、修复含行内代码单元格整格空白、清理旧表格类（ADR-014）
- 2026-09-29: 引用块竖线/分割线渲染（QuoteBarSpan/HrSpan，commit 4b175bd 阶段6）+ 表格首列整格空白修复（collectCellText 递归，669dea9）+ 表格横滑 v3 公共版（TableScrollWrap）+ 整表统一列宽（colMaxChars v7）
- 2026-09-29: 开源收口（chore 安全加固与清理 9150c73）+ targetSdk/compileSdk 升 36（AGP 8.13.0 + Gradle 8.13，为 Android 16 Live Updates 接入准备，versionCode 32）
- 2026-09-30~10-01: 表格样式系列（框线 PRIMARY/最低宽对齐/顶边封顶/单元格内边距）+ 表格方案 B 边框修复（availW/列竖线/行线调浅）+ DebugServer 直发验证链路（无线直连手机）
- 2026-09-28: rendered 落库基建阶段1（MemoryDb rendered 列 + RenderedCodec Spanned↔JSON + mdCache→rendered→现场渲染三级读取 + 全链路 writeback，ADR-015）
- 2026-09-27: 首启闪退修复（markwon 并发 CME 加锁串行化）+ 上滑跳闪治理（watcher 去重 + 注册时机修正）+ 停止按钮 Lucide 化 + 全局死代码清理
- 2026-09-27/28: D 路线实时 Markdown 渲染落地（MdSpans/MdBlocks/MdStreamRenderer 第1-5步）+ 消息列表滑动丝滑优化（RecyclerView 形态池化/AiRich 容器池化/flush 分批/漂移补偿，池化回归修复多轮）+ 行动轨道原型 + 慢放体系 + 键盘/表情/输入框三层联动修复
- 2026-09-25: 状态行覆盖式下拉面板（窗帘式挂 chatArea + ScrollView + 动画代际 token 防连点竞态）+ 思考气泡空气泡根治（协议前缀三处兜底）+ 时间线竖线圆点对齐/💭🔧 图标替换 + 思考计数竖排修复
- 2026-09-13: 三处并发/时序 bug 修复并真机验证闭环（DebugServer chat 互斥、browser_scan 同步回填、browser open 就绪等待）+ DebugServer keep-alive 吞吐优化 + UpdateChecker NPE 修复（af7135a）+ 发视频 OOM 修复（流式读取+大小上限+VideoCompressor）
- 2026-09-13: v2.0 正式签名发布（versionCode 30，自建 keystore 接入 release signingConfig，密钥异地备份）+ 版本号动态化修复更新检测
- 2026-09-11: v1.3（versionCode 23）+ 开源准备收口（浏览器模块与 Markdown 渲染源码入库、脱敏内网 IP、清理备份/补丁脚本）+ 开发者文档（docs/README + ADR 13 条）
- 2026-08-28: 模型能力表（ApiConfig.modelCapabilities）：预设=内置表(多模态/纯文本+工具)+名称兜底；自定义模型编辑页新增能力勾选(图片/视频/音频/工具调用，默认文本+工具)
- 2026-08-28: 新增 web_search 工具（Bing cn.bing.com 桌面UA 解析 b_algo，无 key），清单首位 web_search→web_fetch→get_time→calc→memory_search→ssh/file
- 2026-08-28: 工具清单调整（web_fetch 前置、冷门 ssh/file 后置）+ 删除 memory_save（MemoryKeeper 全量自动归档取代）+ "记住"语义即时归档（MemoryKeeper.push force）
- 2026-08-27/28: 关于页改造（品牌区/博客链接/数据项文案）+ UpdateChecker 改跳 GitHub Releases + 仓库描述统一"记忆自托管·模型按需选·开源·免Root"
- v0.3: SSH 双认证 + ED25519 修复
- v0.4: 本地记忆（bge 语义检索 + 关键词双路召回）
- v0.5: 远程文件系统工具（list/read/write/info）
- v0.5.1: 工具调用格式容错 + ~ 展开 + 连接名模糊匹配
- v0.6: 多工具调用循环（上限 5 轮）

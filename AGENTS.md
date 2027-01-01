# AGENTS.md — Nyral 工程协作说明书

> 面向接手的开发者：在 Nyral 仓库里安全干活的第一份文档。
> 核心原则：**改源码前先备份，拆文件按套路走，验证流程必须全过。**

## 维护者

Nyral 由 **atin**（GitHub [@aixtin](https://github.com/aixtin)，Gitee 同名同号）独立设计与维护。
`atin` 与 `aixtin` 是同一个人：`aixtin` 是各平台账号 ID（GitHub、Gitee、包名 `io.github.aixtin.*` 均用这一层），`atin` 是对外署名。
主页与全部项目见 <https://atin.asia/about/>。

## 1. 工程概览

- 项目：Nyral 安卓 App（包名 `io.github.aixtin.nyral`），Kotlin 单模块，构建 gradle 8.13
- 源码：`app/src/main/java/io/github/aixtin/nyral/`，入口/会话在主包，业务模块按功能域分子包（2027-01-02 由平铺 `all/` 分包搬家，纯搬家未改逻辑）

### 包结构（找文件先看这里）

主包 `io.github.aixtin.nyral`：MainActivity 及 MainActivity* 会话/气泡、Diary* 日记界面、ChatFlowController、Diag、StreamUiBridge 等入口与会话文件。
子包（目录与包名一致，均在主包下）：

| 子包 | 内容 | 文件数 |
|---|---|---|
| `chat` | 气泡、聊天列表、流式清洗、Markdown span、聊天背景 | 35 |
| `tools` | 工具执行、终端、Termux、MCP、SSH、技能、脚本、root | 46 |
| `memory` | 记忆库、嵌入、史官日记写入、记忆工具 | 22 |
| `browser` | 内置浏览器、胶囊、扫描点击、登录态探测 | 23 |
| `settings` | 设置页、外观主题、头像、人设、引导、关于 | 30 |
| `model` | 模型接口/配置/能力表、LocalEngine 对话引擎、提示词、生图配置 | 32 |
| `voice` | 语音输入输出、TTS | 7 |
| `files` | 附件、文件列表、文档/PDF 提取、媒体预览、工作目录、备份 | 30 |
| `tasks` | 定时任务、提醒、后台任务服务、通知 | 26 |
| `gate` | 权限门禁、安全中心、审计 | 10 |
| `app` | 应用入口 NyralApp、主界面骨架、Ui 控件库、加密存储 | 33 |
| `web` | 网页抓取、搜索、下载 | 5 |
| `works` | 作品架、暗号卡查看 | 5 |
| `debug` | 调试服务、日志、崩溃上报、帧统计 | 16 |
| `update` | 检查更新、更新页 | 4 |
| `render` | Markdown/卡片渲染（原有子包，未动） | 21 |

跨包引用靠 import；同包扩展函数与宿主类放同一子包，跨包用扩展函数要 import 扩展本身。
- 规模：380 个 Kotlin 文件、69,106 行（非空非注释 54,836 行）
- 数据：`ApiConfig.kt` 的密钥存在 `MODE_PRIVATE` 的 SharedPreferences 里（应用私有目录，代码没显式设 Unix 权限位，旧文档写的 600 不准确），严禁改动或外发
- 硬门禁：`SecurityConfig.kt` 阻塞式确认（弹窗即暂停，拒绝即停，允许才继续）；同参数别老弹窗

## 2. 构建与验证命令（四关）

在工程根 `<PROJECT_ROOT>` 执行：

```bash
# 关1 编译（最快，改完先跑这个）
./gradlew :app:compileDebugKotlin --console=plain -q

# 关2 单测（49 个测试文件、388 个用例）
./gradlew :app:testDebugUnitTest --console=plain

# 关3 APK
./gradlew :app:assembleDebug --console=plain

# 关4 真机装机（有线优先）
adb -s <DEVICE_SERIAL> install -r app/build/outputs/apk/debug/app-debug.apk
```

链路：开发机 → ssh VPS <VPS_PUBLIC_IP> → 跳板 → 设备（<DEVICE_SERIAL>）。无线调试走 WireGuard `<WG_PHONE_IP>:5555`。

## 3. 上帝文件拆分规范（本工程核心工作流）

目标：把几百上千行的“上帝文件”按功能域拆成同子包下的小文件。模式固定为 **同包扩展函数 + 放宽 internal**，纯重排、不改变行为。

### 3.1 拆前必须备份

```bash
mkdir -p backups_split_<刀名>_$(date +%s)
cp app/src/main/java/io/github/aixtin/nyral/<子包>/Xxx.kt backups_split_<刀名>_$(date +%s)/
```

**备份目录必须放工程根**（`backups_split_*`），严禁放 `app/src/main/java` 内——否则 Kotlin 认为类重复声明，编译报 Redeclaration（反复踩过的坑）。

### 3.2 拆分套路（逐刀执行）

1. 选内聚、低耦的域：内部状态自洽、外部调用少的函数块优先
2. 新文件放宿主类所在子包 `XxxDomain.kt`，package 与宿主类同包
3. 函数签名改写：
   - `private fun zzz()` → `internal fun BrowserPage.zzz()`
   - `internal fun zzz()` → `internal fun BrowserPage.zzz()`（原本 internal 的类成员也**必须**补接收者前缀，漏加会 Unresolved）
4. 域引用的宿主类 private 字段 / 方法放宽为 `internal`；`private val act` 构造参数放宽 `internal val act`
5. 嵌套 `data class` 移为同包顶层 `internal`（顶层 private 等同文件私有，跨文件不可见）
6. `::lateinitVar.isInitialized` 类外访问不到 backing field：在原类加兼容 getter
   ```kotlin
   internal val xxxInitialized get() = ::xxx.isInitialized
   ```
   新文件改用该 getter
7. 域内字段声明（如 latch / 回调 / 缓存）**不提取**，留在类内放宽 internal 即可（顶层 var 会变全局变量，语义错误）
8. 提取块逐行去 4 空格缩进；Python 锚点 + 花括号配平定位域块，避免行号偏移

### 3.3 验证顺序（每刀必过四关）

编译 → 单测 → APK → 真机装机。任何一关失败：先查改动清单（备份 diff），严禁反复盲试。

### 3.4 进度参考

BrowserPage 已按此模式拆 8 刀（1796 → 169 行），产物 14 个域文件（含 init 域、扫描域、点击域、JS 桥独立类），每刀四关全绿。备份目录按 §3.1 约定保留在工程根。

## 4. 装机链路速查

| 场景 | 命令 |
|---|---|
| <DEV_MACHINE> 经 VPS 回连 | `ssh -i <SSH_KEY_188> -p <TUNNEL_PORT> <USER>@127.0.0.1` |
| 有线真机 | `adb -s <DEVICE_SERIAL> install -r <apk>` |
| 无线（局域网） | `~/adb-hotspot.sh` 自动探测后 `adb install` |
| 无线（WireGuard） | VPS 上 `adb connect <WG_PHONE_IP>:5555` 后 install |
| 调试日志 | `adb logcat -d | tail -200`（统一走 VPS WireGuard） |

## 5. 约定红线

- 系统路径、密钥文件、`.git` 等敏感内容不碰
- 删除/覆盖前先备份；批量破坏性操作必须逐项确认
- 敏感配置与凭据管理见仓库外文档，不在此重复

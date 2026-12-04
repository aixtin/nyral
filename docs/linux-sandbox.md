# 本机 Linux 沙盒（linux_exec）

给 AI 的一块本地地板：proot + Alpine，不需要 root，不需要 SSH，每次调用起一个进程，
毫秒级启动，用完即退。定位是"工位"——AI 要装包、写脚本、抓数据，自己上手，不用等外部
再给它造一个工具。

不是常驻服务，也不是安全沙箱。真正的边界是 Android 的 app uid 加 SELinux 域：它能碰到
的是 rootfs 和 `/workspace`，再远也出不去，所以不需要审计，只需要"砸了能重建"。

---

## 四处不要动

每一个都是踩过坑之后的结论，改回去会原地复发。

**1. rootfs 停在 Alpine 3.20.3。**
3.25 用的是 apk 3.x 的二进制数据库，在 proot 下回写会报
`failed to write database: Permission denied`——包能装、命令能跑，但安装记录写不进去，
下次还会重装，越积越乱。3.20 是 apk 2.x 的文本库，同样的操作一个错都不带。
升级前请先在真机上跑一遍 `apk add curl` 看有没有回写错误。

**2. proot 四件套不要换版本。**
`libproot.so` / `libproot-loader.so` / `libtalloc.so` / `libandroid-shmem.so` 是一套，
来自同一个构建（proot 5.1.107.102，termux 版，NDK r30）。单独替换任何一个都可能
`Segmentation fault`。`libproot-loader.so` 不能独立执行，它是被 proot 在 rootfs 内部
exec 的辅助程序，单独跑必崩。

**3. tar 必须带 `-P`。**
`/system/bin/tar -xPzf`。系统 toybox 默认拒收指向 rootfs 外的绝对符号链接，而 Alpine 的
`/usr/bin/*` 几乎全链到 `/bin/busybox`，不带 `-P` 直接报
`tar: './usr/bin/yes' /system/bin/busybox not under '...rootfs'`。

**4. 就绪判定认 `/bin/busybox`，不是 `/bin/sh`。**
`/bin/sh` 本身是绝对符号链接 `/bin/busybox`，`File(root, "bin/sh").exists()` 会在宿主上
去解析那个绝对路径并失败，于是解压明明成功也会被判成"缺 /bin/sh"。这类误判排查起来很费时间。

---

## 出问题怎么恢复

环境被弄坏（装包装崩、删了系统文件、数据库锁死）：

- 工具调用 `linux_env`，`action=reset`。删掉整块 rootfs 重解压，约 1–2 秒。
- 会丢的东西：所有 `apk add` 装过的包。不会丢的：`/workspace` 里的文件（reset 时保留）。

数据库被占（报 `Resource temporarily unavailable`）：

- 正常路径下不该再出现，`exec` 退出时会扫 `/proc/*/cmdline`，把 rootfs 路径、
  `libproot.so`、`apk add` 匹配到的残留进程清掉。
- 如果还是撞上，手工清：
  `adb shell "run-as io.github.aixtin.nyral rm -f files/linux/rootfs/lib/apk/db/lock"`

---

## 已知边界

- **只有 arm64-v8a**。`abiFilters` 只留了这一个，32 位设备装不上。
- **不挂 `/dev`**。app 域读不了宿主 `/dev`（SELinux 拒），容器里 `/dev` 是空目录。
  需要 `/dev/null` 的程序可能行为异常。
- **`/proc` 是宿主的**。容器能读到同 uid 的进程信息，读不到别人的。
- **调试时不要用 `run-as` 验网络**。`run-as` 拉起的进程在 `runas_app` 域，网络能力跟正常
  App 进程（`untrusted_app`）不一致，会出现 UDP 53 通、TCP 443 全挂、`wget` 报 `bad address`
  的现象。这是调试旁路的差异，不是 App 的问题——同一时段走 `/v1/chat` 让 App 自己跑，
  装包和出网都正常。验证联网能力一律看 App 自己的调用路径。
- **`du -sh /` 会卡死**。ptrace 逐条翻译，大范围遍历极慢。要看占用就 `du -sh /usr`。
- **工作区**在 `filesDir/linux/workspace`，挂成容器里的 `/workspace`，跨调用持久。

---

## 验证基线

换机器、升级之后拿这几个数对照，偏差太大就是哪一步不对了。

| 场景 | 期望 |
|---|---|
| 首次调用（含解压 + 初始化，Alpine 3.20.3） | 300–400ms |
| 二次调用（环境已在） | 100–450ms |
| `apk add --no-cache curl jq`（12 个包，16 MiB） | 约 6 秒 |
| 退出后 `ps` 里的 proot / apk 残留 | 0 |

真机：一加 PJX110 / Android 16 / targetSdk 36 / `extractNativeLibs=true`。
从 `lib/arm64` 直接 exec 系统二进制与私有 `.so` 都没被拒。

---

## 真要分发 APK 时

`libproot.so` 是 proot，GPLv2。自用无义务，一旦分发（发给别人、上架）就触发：整个
分发物需要以 GPL 提供源码或书面承诺。

实际只有两条路，因为 **Android 10 以后禁止从可写目录 exec**：proot 必须待在 `lib/`
（安装时由 PackageManager 解出来的只读位置），运行时往里塞东西塞不进去。"首次使用时下载
proot"这个思路在 targetSdk 36 上基本走不通，`lib/` 是只读的，私有目录又不允许执行。

**1. 开源。**
把包含 proot 的部分（或整个项目）以 GPLv2 兼容方式发布，附上修改说明。代码量不大，
`LinuxExec.kt` 二百多行，代价主要是心理上的。

**2. 不分发。**
自己编译自己装，GPL 对你不生效，一行义务都不用履行。分界线是"有没有第二个人的手机
装上它"——给朋友装一个也算分发。

如果哪天既想发又不想开源，那就只剩重构掉 proot 这一条，工程量远大于前两条。

跳过了 GPL 条款就发版，是这套设计里唯一的法务雷。

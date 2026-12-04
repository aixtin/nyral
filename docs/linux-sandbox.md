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
- **`am force-stop` 杀不掉 proot 孤儿。** 真机上见过一个 `apk add` 从下午活到晚上，中间 App
  重启过好几次都没带走它，一直占着 `/lib/apk/db/lock`，下次调用只能干等到超时。`killStrays`
  只在 `exec()` 之前扫一遍，进程一旦脱离 App 生命周期就没人管了。要根治得在
  `Application.onCreate` 里也扫一次，代价是每次冷启都遍历 `/proc`，还没做。
  顺带验过扫描本身没有问题: 容器里 `ls /proc` 只列出 6 个 pid、其中 3 个 cmdline 可读 ——
  同 uid 的能读, 别人的根本不在列表里 (hidepid / SELinux 过滤), 所以 `killStrays` 那套
  `/proc/*/cmdline` 扫描够用。之前在 `run-as` 下满屏 `Permission denied` 是 `runas_app` 域
  的问题, 不是 App 进程的。
- **旧环境不会自动换源。** `repositories` 是 minirootfs 自带的（文件时间戳还是 2024 年的），
  `install()` 只在解压完那一次写镜像。已经装好的环境，`exec()` 看到 `bin/busybox` 就跳过
  install，源还停在 `dl-cdn`。要换就 sed 或者 reset。

---

## 网络

容器里的 DNS 和 apk 源由 `install()` 写好，不用手动管：`etc/resolv.conf` 指向 223.5.5.5，
`etc/apk/repositories` 指向 `mirrors.aliyun.com`。如果进去看到的是 `dl-cdn.alpinelinux.org`，
那是新代码之前装的环境，`sed -i 's|dl-cdn.alpinelinux.org|mirrors.aliyun.com|g'
/etc/apk/repositories` 一条就行，或者 reset 重装。

**官方源在国内会挂死。** `dl-cdn.alpinelinux.org` 的 DNS 正常、443 能连上，但传几百 KB
就停住，表现是 `apk add` 一路超时，报错只有 timeout，完全看不出跟源有关。别在这种地方
熬时间，先换镜像。

**手机开着全量 VPN 时容器网络会退化。** WireGuard 这类（`Uids 0-99999` 全包）靠 `ip rule`
按 fwmark 分流：App 主进程的 socket 被 `ConnectivityManager` 绑到 VPN 网络，数据走得动；
`proot` 子进程自己建 socket，拿不到那个绑定，落到另一条规则上，于是 DNS 能查、443 能建连、
大文件传不动。判据是拿 App 自己的 `web(action=fetch)` 抓同一个 URL——秒回就说明网络没问题、
是容器这层的事。关掉 VPN 立即恢复。

---

## 验证基线

换机器、升级之后拿这几个数对照，偏差太大就是哪一步不对了。

| 场景 | 期望 |
|---|---|
| 首次调用（含解压 + 初始化，Alpine 3.20.3） | 300–400ms |
| 二次调用（环境已在） | 100–450ms |
| `apk add --no-cache curl jq`（26 个包，16 MiB，阿里云源） | 6–12 秒 |
| 退出后 `ps` 里的 proot / apk 残留 | 0 |

真机：一加 PJX110，Android 16（sdk 36）与 Android 12（sdk 31，PJX110/PECM30）都验过，
`extractNativeLibs=true`。从 `lib/arm64` 直接 exec 系统二进制与私有 `.so` 都没被拒。

Android 12 上的数：`tar -xPzf` 正常、`linux_exec` 387ms、DNS/TCP 正常、装 26 个包 10–12 秒。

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

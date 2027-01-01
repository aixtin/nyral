# Nyral 编译指南（Build Guide）

> 面向：第一次在本机构建、或换了开发机需要重新搭环境的人。
> 只讲「怎么把源码变成能装的 APK」。版本号规则、发版清单见 [RELEASE_PROCESS.md](./RELEASE_PROCESS.md)；日常协作门禁见 [AGENTS.md](../AGENTS.md)。

---

## 1. 工具链

| 项 | 版本 | 说明 |
|---|---|---|
| JDK | **17** | AGP 8.13 要求 17+；`jvmTarget = 17`。用 21 编译可能因字节码版本报错，别用 |
| Gradle | **8.13** | 由 `gradlew` 自动下载，不要用系统 gradle |
| Android Gradle Plugin | 8.13.0 | `build.gradle.kts` 固定 |
| Kotlin | 1.9.22 | 固定；coroutines 停留在 1.8.1 就是因为它 |
| compileSdk / targetSdk | 36 | |
| minSdk | 31 | Android 12 及以上 |
| ABI | arm64-v8a | 默认只打这一个，可用参数改 |
| Detekt | 1.23.7 | 静态门禁，配置在 `config/detekt/detekt.yml` |

一次性准备：

```bash
# 1) Android SDK：装 Platform 36 + Build-Tools，并让工程知道路径
echo "sdk.dir=/home/atin/android-sdk" > local.properties   # 换成你自己的路径

# 2) 确认 JDK
java -version        # 需要 17.x

# 3) 确认脚本可执行
chmod +x gradlew
```

`local.properties` 与 `keystore.properties` 都**不入库**，换机器必须自己重建。

---

## 2. 日常构建（最常用）

```bash
cd /home/atin/Nyral

# 出 debug 包
./gradlew :app:assembleDebug --console=plain

# 产物
app/build/outputs/apk/debug/app-debug.apk

# 装机（有线优先，序列号用 adb devices 查）
adb -s <设备序列号> install -r app/build/outputs/apk/debug/app-debug.apk
```

只想验证「代码改完能不能编过」时，不必打整包，编译 Kotlin 就够（快得多）：

```bash
./gradlew :app:compileDebugKotlin --console=plain -q
```

---

## 3. 四关验证（改完代码按顺序跑）

工程约定：提交前全过，缺一关不算完成。

```bash
# 关1 编译
./gradlew :app:compileDebugKotlin --console=plain -q

# 关2 单元测试（含 Robolectric 冷启动冒烟）
./gradlew :app:testDebugUnitTest --console=plain

# 关3 静态检查（CI 同款，两个都跑）
./gradlew :app:detekt --console=plain
./gradlew :app:lintDebug --console=plain

# 关4 打 APK 并装机
./gradlew :app:assembleDebug --console=plain
adb -s <设备序列号> install -r app/build/outputs/apk/debug/app-debug.apk
```

基线策略（很重要）：

- **lint** 的存量问题冻结在 `app/lint-baseline.xml`，**detekt** 在 `config/detekt/detekt-baseline.xml`。
- 只允许「减少」，不允许往 baseline 里塞新忽略项。改名导致 baseline 条目失效时同步删除旧条目，不要新增豁免。

覆盖率报告（可选）：

```bash
./gradlew :app:jacocoTestReport
# 打开 app/build/reports/jacoco/jacocoTestReport/html/index.html
```

---

## 4. 构建参数

| 参数 | 作用 | 典型场景 |
|---|---|---|
| `-PnyralAbi=arm64-v8a` | 指定 ABI，默认就是 arm64-v8a | 需要 x86_64 模拟器包时改这里 |
| `-PdbgSuffix` | debug 包名加 `.dbg`、版本名加 `-dbg` | 手机上已装正式版，想再装一个 debug 并行调试 |
| `-PsignDebugRelease` | **用正式签名打 debug 包** | 覆盖安装到正式包上，保留数据、uid 与 root 授权（最常用） |
| `-Dnyral.fuzz.iters=200000` | fuzz 轮数，默认 20000 | 深度扫解析/清洗逻辑 |
| `-Probolectric.localM2=true` | Robolectric 走本机 `~/.m2` 离线解析 | 国内网络拉 `android-all-instrumented`（约 145MB）被 TLS 中断时 |
| `-Probolectric.depDir=/path` | 指定离线 jar 目录（扁平文件名，非 maven 目录树） | 配合上一条 |

组合示例（最常见的调试装机命令）：

```bash
./gradlew :app:assembleDebug -PsignDebugRelease --console=plain
adb -s <设备序列号> install -r app/build/outputs/apk/debug/app-debug.apk
```

`-PsignDebugRelease` 需要仓库根目录存在 `keystore.properties`，否则参数静默不生效（仍是 debug 签名，覆盖安装会签名冲突）。判断方法：`apksigner verify --print-certs` 看证书指纹是否与正式包一致。

---

## 5. Release 包（发版用）

签名材料 `keystore.properties` 放在**仓库根目录**，内容四项：

```properties
storeFile=/绝对路径/nyral-release.jks
storePassword=******
keyAlias=******
keyPassword=******
```

```bash
./gradlew clean --console=plain
./gradlew :app:assembleRelease --console=plain

# 产物
app/build/outputs/apk/release/app-release.apk
```

Release 构建默认开启 R8（`isMinifyEnabled` + `isShrinkResources`），规则见 `app/proguard-rules.pro`。发版时还要改名 `nyral-vX.Y.Z.apk`、算 SHA256、核对证书指纹，完整清单在 [RELEASE_PROCESS.md](./RELEASE_PROCESS.md)。

---

## 6. 构建期注入的两个凭据

| 项 | 来源 | 缺失后果 |
|---|---|---|
| `CRASH_TOKEN` | `local.properties` 的 `crashToken` | 留空 = 关闭崩溃上报；写成占位符 `local-dev-placeholder` 会**全部 401**，构建日志里会有显式警告 |
| `UMENG_PUSH_MESSAGE_SECRET` | 环境变量 | 友盟推送厂商通道不生效，其余功能正常 |

```bash
export UMENG_PUSH_MESSAGE_SECRET="..."
```

---

## 7. 依赖来源

`settings.gradle.kts` 里阿里云镜像优先、官方仓库兜底（Google Maven / Maven Central / Gradle Plugin Portal）。海外网络可直接删掉镜像行只留官方仓库。

依赖全部走 Maven，**没有本地 aar 或子模块**。首次构建要下载 AGP、Kotlin 编译器、ONNX Runtime 等，之后走缓存。

---

## 8. 常见问题

**Gradle 每次都很慢**
`gradle.properties` 里 `org.gradle.daemon=false`（避免常驻进程占内存）。想复用守护进程，命令行加 `--daemon`。

**`Unsupported class file major version` / Kotlin 编译报 JDK 版本**
JDK 不是 17。`java -version` 确认，必要时 `export JAVA_HOME=/path/to/jdk17`。

**单测卡在 Robolectric 下载、报 `SSLHandshakeException`**
加 `-Probolectric.localM2=true`；本机 `~/.m2/repository` 没有对应 jar 时，用 `-Probolectric.depDir=` 指向已摊平的目录。

**lint / detekt 因为「改名」失败**
baseline 里的旧条目指向已不存在的函数或文件。删掉对应旧条目即可，不要新增豁免。

**`install` 报 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`**
签名不一致：正式版在机、debug 包没加 `-PsignDebugRelease`。要么加参数重打，要么先卸载（会丢数据）。

**`adb` 连不上**
`adb devices` 确认序列号；无线调试先 `adb connect <ip>:5555`，掉线后 `adb disconnect` 再连。多设备时所有命令都要 `-s <序列号>`。

**改完 `build.gradle.kts` 后行为没变**
配置缓存/增量可能残留，`./gradlew clean` 再构建。

---

## 9. 目录与产物速查

```
app/src/main/java/io/github/aixtin/nyral/   入口、会话、渲染
app/src/main/java/io/github/aixtin/nyral/<功能包>/  功能域子包（见 AGENTS.md 包结构表）
app/src/test/java/                          单元测试（JVM + Robolectric）
config/detekt/detekt.yml                    detekt 规则
config/detekt/detekt-baseline.xml           detekt 存量冻结
app/lint-baseline.xml                       lint 存量冻结
app/build/outputs/apk/debug/app-debug.apk   debug 产物
app/build/outputs/apk/release/app-release.apk  release 产物
```

CI（`.github/workflows/android.yml`）跑的就是第 3 节那几条命令，外加许可证白名单检查；本地全绿再推，避免来回修 CI。

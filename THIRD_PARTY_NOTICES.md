# 第三方声明 / Third-Party Notices

Nyral 自身的代码以 MIT 发布，见 [LICENSE](LICENSE)。但分发的 APK 不是纯 MIT 的：里面有闭源 SDK、一个非自由许可的库、静态编译的独立可执行文件，以及首次启动才下载的模型。这份文件把边界写清，免得「整个 APK 开源」这句话误导人。

## 需要先知道的三样

### 友盟+ SDK（闭源专有，不在 MIT 之内）

- 成分：`com.umeng.umsdk:common 10.0.2`、`asms 1.8.7.2`、`apm 2.1.0`、`push 7.0.4`，外加构建期插件 `com.efs.sdk.plugin`（会对 Nyral 包名下的类做字节码注入，做页面追踪；跑单元测试时关闭）。
- 这是友盟同欣（北京）科技有限公司的闭源 SDK：AAR 里是混淆类和原生库，没有源码，也没有许可证文件。它的 Maven POM 把许可误标成 Apache-2.0，那个标注不作数，实际条款以友盟平台协议为准（有限、可终止的使用许可，并要求取得终端用户同意）。隐私政策：<https://www.umeng.com/page/policy>。
- 对使用者的影响：SDK 在同意隐私政策后才初始化，可在设置里关闭，采集内容见 [PRIVACY.md](PRIVACY.md)。
- 对再分发者的影响：MIT 只覆盖 Nyral 自己的代码，不覆盖这个 SDK。Fork 后要继续带它，得用自己的友盟 AppKey 并自行遵守友盟协议；不想带就把这几个依赖和插件一起去掉。也因为它，这个 APK 进不了 F-Droid 这类要求全自由软件的渠道。

### junrar（UnRAR 许可，非自由）

- `com.github.junrar:junrar 7.6.1`，上游 <https://github.com/junrar/junrar>。
- UnRAR 许可允许使用和分发，但禁止拿它去做 RAR 压缩工具、禁止重建 RAR 压缩算法。它过不了 OSI 的开源定义，也和 GPL 不兼容。Nyral 只用它解压附件。
- 再分发时这条用途限制要跟着走；如果你的项目是 GPL 的，不能把 junrar 混进去。

### Rhino（MPL-2.0）

- `org.mozilla:rhino 1.7.15.1`，Mozilla Public License 2.0 为主。
- Nyral 没改它的源码。源码在 <https://github.com/mozilla/rhino>，对应版本 tag 即可取到。MPL 要求保留声明并告诉用户源码在哪儿，这一段就是干这个的。

## 内置的静态二进制

`app/src/main/jniLibs/arm64-v8a/` 下三个 `.so` 其实是静态编译的独立可执行文件（借 jniLibs 的打包通道放进来），属聚合分发，不是链接进 Nyral 的库。

| 文件 | 实际成分 | 许可证 |
|---|---|---|
| `libnyral_ssh.so` | OpenSSH 10.6p2、OpenSSL 3.5.4、zlib 1.3.1、musl libc | BSD 系 / Apache-2.0 / zlib / MIT |
| `libnyral_scp.so` | 同上（scp） | 同上 |
| `libnyral_sftp.so` | 同上（sftp） | 同上 |

上游：OpenSSH <https://www.openssh.com>（BSD 系许可，含多份版权声明）、OpenSSL <https://www.openssl.org>（Apache-2.0）、zlib <https://zlib.net>（zlib 许可）、musl <https://musl.libc.org>（MIT）。

实话说清一个欠账：仓库里还没有这三个文件的构建脚本、补丁记录和校验和，别人没法自己复现或验证它们确实编自上游。静态二进制也不会自己跟上 OpenSSL 的安全更新。构建脚本入库列在后续事项里，在此之前介意的人可以删掉这三个文件，本机 SSH 客户端功能会少一块，其余功能不受影响。

## 嵌入模型（不进 APK，首次启动下载）

- BAAI `bge-small-zh-v1.5` 的量化版，MIT，版权归北京智源人工智能研究院（BAAI）。上游：<https://huggingface.co/BAAI/bge-small-zh-v1.5>。
- Nyral 对它做了量化并分片再分发，首次启动从 Gitee Release 下载，清单带 ECDSA 签名校验。模型本身不打进 APK。

## 仓库里带上游文件头的源码

- `TtsTextNormalizer.kt` 是 Google 的文件，Apache-2.0，文件头原样保留。

## 其余运行时依赖

下面这些都是宽松许可，APK 里保留了它们自带的 `META-INF/LICENSE` / `NOTICE`。

| 依赖 | 版本 | 许可证 |
|---|---|---|
| OkHttp | 4.12.1 | Apache-2.0（内含 publicsuffix 列表，MPL-2.0） |
| JSch (mwiede) | 0.2.26 | BSD-3 风格 |
| commons-compress / XZ for Java | 1.28.0 / 1.12 | Apache-2.0 / 0BSD |
| BouncyCastle bcprov-jdk18on | 1.87 | MIT（Bouncy Castle Licence） |
| ONNX Runtime (Android) | 1.26.0 | MIT |
| Markwon | 4.6.2 | Apache-2.0（上游已停更，最后发版 2021） |
| commonmark-java | 0.21.0 | BSD-2-Clause |
| AndroidX Media3 / core-ktx / RecyclerView | 1.5.1 / 1.17.0 / 1.4.0 | Apache-2.0 |
| kotlinx-coroutines | 1.8.1 | Apache-2.0 |
| Guava 等传递依赖 | 随上游解析 | Apache-2.0 为主 |

运行时没有 GPL / AGPL / LGPL 代码。构建工具（AGP、Kotlin、detekt、JaCoCo）和测试依赖（JUnit、Robolectric、Hamcrest 等）不随包分发，不在这份声明里逐个列。

## 声明的边界

- 这份文件是 2026-12-19 发版扫描后补的，依赖版本以 `app/build.gradle.kts` 为准；升依赖时顺手改这里。
- App 内还没有许可页，目前声明靠这份文件加 APK 里的 LICENSE/NOTICE。许可页是后续事项。
- CI 的 `.github/ci/license-check.py` 只看 Maven POM，友盟和 junrar 在里面是显式登记的已知例外，不是靠 POM 标注放行的。它看不到 `.so`、模型和源码文件头，那几样靠这份文件人工维护。

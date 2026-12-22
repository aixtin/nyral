# 免责声明 / Disclaimer

Last updated: 2026-12-21

> 本文档与应用内「设置 → 关于 → 免责声明」同口径。英文版见下方的 English section。
> 免责声明没有自己的版本号，它和隐私政策共用应用里的协议版本（当前 v4）。这一版两份一起改了，老使用者升级时会看到拼成一份的合订本，一次读完、一次同意，不弹两次。

---

本应用为个人开发者提供的安卓智能体工具，仅用于学习、研究、技术交流，不构成任何正式产品承诺。

一、无担保声明

本应用按"现状"提供，作者不作任何明示或默示担保，包括但不限于适销性、特定用途适用性、不侵犯第三方权利、运行稳定、数据完整无损。因使用本应用产生的任何直接或间接损失，作者不承担责任。

二、数据与 API 披露（重要）

1. 本应用不内置任何本地大语言模型，对话均由你自行配置的第三方 AI 服务商 API（如 OpenAI 兼容接口）完成。应用另有一个仅用于记忆检索的小型嵌入模型（bge-small-zh，ONNX），首次启动时从作者的 Gitee 发布页下载（GitHub 为备用源）并校验签名，向量化全程在本机运行，文本不会因生成向量而外发。

2. 你在对话中提交的内容、附带的上下文（如记忆检索结果、工具调用参数、文件内容片段）将通过网络请求发送至你所配置的模型服务商服务器处理，数据并不只停留在本地设备。

3. 上述数据的处理、存储与合规遵循该服务商自身的服务条款与隐私政策，与作者无关；请在配置 API 前阅读并确认服务商相关协议。

4. 涉及文件内容、SSH 远程信息、个人隐私、账号凭据等敏感数据，请在发送前充分知悉其必然经过你指定的模型通道，谨慎选择模型与配置。

三、远程与系统操作风险

本应用可能包含 SSH 远程连接、文件读写、系统调试（root/adb）等能力，此类操作可能对设备、远程服务器或其上数据造成不可预期的后果（包括但不限于数据丢失、服务中断、设备异常）。所有远程与系统级操作后果由操作者自行承担，请自行评估风险并做好备份。

下面几样是这个版本新长出来的能力，单独说清，免得笼统一句糊过去：

1. **root 命令带全局视野。** 手机给了本应用 root 时，root 命令能在全系统的视图里运行，看得见其他应用的数据目录和共享存储，不再只是本应用自己那一间屋子。确认框会在最前面写明这一条能看全系统。

2. **经你同意现装 Termux。** 本应用不内置 Linux 环境；你明确同意并在确认框批准后，它可以下载官方 Termux（校验哈希和签名）、安装或递给系统安装器，再在里面装 Python 等软件包、运行模型写的脚本。Termux 和它里面的包是第三方软件，装什么、跑什么仍要过本应用的确认框，但它们本身的缺陷、安全更新和许可不归本应用管。许可边界见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。

3. **后台进程和巡逻清理。** 登记过的后台任务会在你关掉聊天后继续跑，到租约或持续烧满 CPU 又没有产出时，巡逻会停掉它并通知你；命令正常返回时，它自己带出来的残留进程也会被清掉。巡逻只管本应用带出来的进程，你自己在 Termux 里跑的东西它不碰；但它也不是万能的——清掉环境标记再脱钩的进程、以及在 Termux 里升到 root 的进程，本应用没 root 时可能看不见，更停不掉。

4. **一次性提醒和定时任务预授权。** 定时任务到点时没人值守，所以危险工具只能用你创建任务时逐项勾过的那些，门禁档位和聊天里的确认票据都替不了这份授权；能证明只读的 SSH 查询是唯一例外。一次性提醒响完自动删除，错过的会补响并标明迟到，但系统省电策略、关机和权限被收回都可能让它迟到甚至不响，别拿它当唯一的闹钟。

这几样共用同一条规矩：**门禁弹出来、风险在确认框里说清，你点了确认，这条命令的后果就由你负责。** 模型生成的命令可能出错、可能理解错你的意思，危险命令拦截和脚本文件扫描能挡住日常形态，但挡不全；确认框是最后一道关，看不懂或者拿不准时，拒绝永远是安全的选项。

四、责任边界

作者不对第三方服务商和第三方软件（包括 Termux 及其软件包、镜像站、模型与搜索服务）的可用性、安全性、合规性作任何担保，不对网络、模型输出内容、第三方服务故障引发的损失负责；使用者违反法律法规、服务商条款或他人权利导致的后果，由使用者自行承担。

五、变更

作者保留随时修改本声明的权利，修改后自更新之日起适用；继续使用本应用即视为接受最新版本。

---

## English

This app is a personal Android agent tool provided by an individual developer, for learning, research and technical exchange only, and does not constitute any formal product commitment.

I. No-Warranty Statement

This app is provided "as is" without any express or implied warranty of any kind, including but not limited to merchantability, fitness for a particular purpose, non-infringement of third-party rights, stable operation, or integrity of data. The developer shall not be liable for any direct or indirect loss arising from the use of this app.

II. Data and API Disclosure (Important)

1. This app bundles no local large language model; all conversations are served through third-party AI provider APIs (e.g. OpenAI-compatible endpoints) that you configure yourself. It also downloads one small embedding model (bge-small-zh, ONNX) used solely for memory retrieval from the developer's Gitee release page (GitHub raw as fallback), verifies its signature on first launch, and runs vectorization entirely on your device; your text is never sent out to produce vectors.

2. Content you submit in conversations, along with attached context (such as memory retrieval results, tool call parameters, file content snippets), will be sent over the network to the model provider you configured for processing; data is not stored only on your local device.

3. The processing, storage and compliance of the above data follow the provider\x27s own terms of service and privacy policy and are unrelated to the developer. Please read and confirm the provider\x27s agreements before configuring the API.

4. For sensitive data such as file contents, SSH remote information, personal privacy and account credentials, be fully aware before sending that they will necessarily pass through the model channel you specified; choose models and configurations carefully.

III. Remote and System Operation Risks

This app may include capabilities such as SSH remote connection, file read/write, and system debugging (root/adb). Such operations may cause unpredictable consequences to the device, remote servers or data on them (including but not limited to data loss, service interruption, or device malfunction). You are solely responsible for all remote and system-level operations; please assess the risks yourself and keep backups.

A few capabilities are new enough to deserve their own lines rather than one blanket sentence:

1. **Root commands run with a global view.** When you have granted this app root, a root command can see the whole system, including other apps' data directories and shared storage, not just this app's own room. The confirmation box says so at the very top.

2. **Installing Termux with your consent.** The app bundles no Linux environment; after you agree explicitly and approve it in the confirmation box, it can download the official Termux, verify its hash and signature, install it or hand it to the system installer, then install Python and other packages inside it and run scripts the model wrote. Termux and its packages are third-party software. What gets installed and what runs still passes through this app's confirmation box, but their own defects, security updates and licenses are not this app's to answer for. See [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) for where the licensing line falls.

3. **Background processes and the patrol that cleans them up.** A registered background task keeps running after you close the chat; when its lease runs out, or it pins a CPU core while producing nothing, the patrol stops it and tells you. Leftovers from a command that returns normally get cleaned up too. The patrol only touches processes this app started, never things you run in Termux yourself, but it is not all-seeing: a process that clears its environment marker before detaching, or one that escalates to root inside Termux, may be invisible to this app when it has no root of its own, let alone stoppable.

4. **One-time reminders and pre-authorized scheduled tasks.** Nobody is watching when a scheduled task fires, so it may use only the dangerous tools you ticked one by one when you created it; neither the confirmation setting nor a ticket from the chat can stand in for that grant, and a provably read-only SSH query is the one exception. A one-time reminder deletes itself after it fires, and a missed one fires late and says so, but battery policies, a powered-off phone and revoked permissions can all make it late or silent. Do not make it your only alarm clock.

One rule covers all of it: **the gate appears, the confirmation box spells the risk out, and once you confirm, the consequences of that command are yours.** Commands a model writes can be wrong, and can misunderstand what you meant. The dangerous-command block and the script-file scan catch the everyday shapes, not every shape. The confirmation box is the last gate, and when you do not understand a command or are not sure about it, rejecting it is always the safe choice.

IV. Liability Boundary

The developer makes no warranty regarding the availability, security or compliance of third-party providers or third-party software (Termux and its packages, mirror sites, and model and search services included), and is not liable for losses caused by network, model output content, or third-party service failures. Consequences arising from your violation of laws, provider terms, or the rights of others are borne by you.

V. Changes

The developer reserves the right to modify this statement at any time. Changes take effect from the date of update; continued use of this app means acceptance of the latest version.

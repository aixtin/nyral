# 免责声明 / Disclaimer

Last updated: 2026-12-02

> 本文档与应用内「设置 → 关于 → 免责声明」同口径。英文版见下方的 English section。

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

四、责任边界

作者不对第三方服务商的可用性、安全性、合规性作任何担保，不对网络、模型输出内容、第三方服务故障引发的损失负责；用户违反法律法规、服务商条款或他人权利导致的后果，由用户自行承担。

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

IV. Liability Boundary

The developer makes no warranty regarding the availability, security or compliance of third-party providers, and is not liable for losses caused by network, model output content, or third-party service failures. Consequences arising from your violation of laws, provider terms, or the rights of others are borne by you.

V. Changes

The developer reserves the right to modify this statement at any time. Changes take effect from the date of update; continued use of this app means acceptance of the latest version.

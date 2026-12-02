# Privacy Policy

Last updated: 2026-12-02

Nyral ("the App") is developed by aixtin. This document describes what data the App stores, what it sends over the network, and how you can control your data.

## 1. Data Stored Locally

All personal data stays on your device by default. The App uses local SQLite databases (`memory.db`, `timer.db`, `knowledge.db`, `pattern.db`) to store:

- Your conversation history and session metadata.
- Local memory entries used to improve continuity across sessions.
- Timer tasks and their run records.
- Local logs used for troubleshooting.

Other local data includes:

- Attachments and files you manage through the App (stored under app-managed storage).
- App preferences and settings (provider configuration, UI options, etc.).

The App also uses an on-device text embedding model (bge-small, quantized ONNX). It is not bundled in the APK: on first launch the App downloads it in 4 MB shards from the developer's Gitee release (GitHub raw as fallback), verifies an ECDSA P-256 signed manifest and MD5 sums, then loads it locally. Text vectorization happens entirely on your device; no text is sent to a remote service for embedding.

## 2. Data Sent Over the Network

The App does not operate its own cloud service. It only connects to the destinations described below:

### 2.1 Model Service Provider

To generate responses, the App sends your conversation content (the messages you send, plus relevant recent context) to the model service provider you choose. By default this is **DeepSeek** (`api.deepseek.com`). You can switch to other built-in providers (e.g. Zhipu GLM, Xiaomi MiMo) or configure a custom endpoint in Settings.

- What is transmitted: the text of your messages, the immediate conversation context, and any attachment content the selected model accepts inline (image / video / audio / extracted document text).
- What is not transmitted: logs, preferences, and files you did not attach stay on your device.
- Please review the provider's own privacy policy for how it handles your data. DeepSeek's policy is available at <https://platform.deepseek.com/>.

### 2.2 Update Check

The App periodically checks the official GitHub / Gitee repository (`github.com/aixtin/nyral`, `gitee.com/aixtin/Nyral`) for new releases. This request only sends basic HTTP metadata and does not include personal data.

### 2.2.1 Embedding Model Download

On first launch (and when the model version changes) the App requests a manifest and 4 MB model shards from `gitee.com/aixtin/nyral-models` (falling back to `raw.githubusercontent.com/aixtin/nyral`). No personal data is included in these requests.

### 2.3 Umeng+ SDK (initialized only after consent)

Since v2.15 the App integrates the Umeng+ SDK (operator: Umeng U-Xin (Beijing) Technology Co., Ltd.) for usage analytics, crash and performance monitoring, and message push. The SDK is initialized **only after you accept this policy** in-app (the upgrade dialog or first-run guide); before that it performs no data collection.

- What is transmitted: device information (IMEI/MAC/Android ID/OAID/OpenUDID/GUID/SIM IMSI/ICCID), location information, and network information, as disclosed in the in-app privacy policy.
- Umeng SDK data processing rules: <https://www.umeng.com/page/policy>

### 2.4 Features You Explicitly Use

- **Browser component**: when you use the built-in browser, it loads the pages you open, and requests follow the same network rules as a normal browser (including cookies for the sites you visit).
- **MCP servers**: if you enable MCP servers, the App connects to the addresses you configured. No data is sent to an MCP server unless you actively use it.
- **Image generation (AI image tools)**: when you use the image generation feature, the prompt text and generation settings you provide are sent to the image provider you configured (built-in: Zhipu GLM-Image/CogView at open.bigmodel.cn, Volcano Ark Seedream at ark.cn-beijing.volces.com; or any custom OpenAI-compatible endpoint). Only the data needed to generate the image is transmitted; other local data stays on your device.
- **Remote debug (Developer mode)**: the DebugServer is disabled by default; when enabled on your local network, it exposes debugging interfaces only on your LAN.

## 3. Permissions

| Permission | Purpose |
|---|---|
| Internet | Model service requests, search & fetch, update checks, model download, browser and MCP access |
| Microphone | Voice input for messages |
| Camera | Taking a photo you explicitly request from the attachment row; the system camera app captures it and only the resulting image is passed back to the app |
| Storage / Media | Managing files and attachments you choose to open or save |
| Overlay | Floating window feature (e.g. browser overlay) |
| Install packages | Installing APK files you explicitly select |
| Notifications | Showing message, timer and download notifications |

Permissions are only used for the features described above.

## 4. Analytics, Advertising and Diagnostics

The App includes no advertising or behavioral-tracking SDKs, and has no account system. It integrates one third-party SDK: Umeng+ (usage analytics, crash and performance monitoring, push — see Section 2.3), which is initialized only after you accept the in-app privacy policy. Other outbound diagnostics are the anonymous crash reporting, the update check, and the optional feedback you choose to send from the About page.

### Crash Reporting (on by default, user can disable)

To help locate and fix crashes, the App writes a local log when a crash / ANR / unexplained exit occurs, and anonymously uploads it over HTTPS on the next cold start to the developer's own server (atin.asia/crash). The payload contains only device model, Android version, crash stack, and the latest 30 runtime log lines — never chat content, account info, or any personally identifiable data. Runtime log lines are sanitized at the source: memory-retrieval keywords are recorded as a length-plus-hash (never raw text), and model reasoning content is never logged. This is the only data the App sends to the developer's own server beyond what you explicitly configure (model endpoint, MCP servers, browser) and the Umeng SDK described in Section 2.3. It is **enabled by default and can be turned off anytime**: Appearance Settings → Quick Switches → Crash Reporting. Reports are stored on the developer's server for up to 30 days and are automatically purged afterwards; the server also enforces per-day and total storage quotas to prevent abuse. Crash data is never sold, shared, or used for profiling.

### Feedback (same switch)

There is no automatic prompt after an upgrade. To send feedback, open Settings → About → Send Feedback, type your message (at most 500 characters) and tap Submit. Only then is the text uploaded to the same atin.asia/crash endpoint as `type: FEEDBACK`, together with the app version name/code, Android version, timestamp, and the per-install random ID also sent in the `X-Install-Id` header. Closing the dialog without submitting sends nothing. This feature is disabled together with Crash Reporting.

## 5. Data Control and Deletion

- You can delete individual conversations, clear logs, or clear all local data from within the App.
- Uninstalling the App removes all local data it created.
- Data already transmitted to a model provider is governed by that provider's own policy and cannot be withdrawn by uninstalling the App.

## 6. Contact

For questions about this policy, contact: aixtin <https://atin.asia>

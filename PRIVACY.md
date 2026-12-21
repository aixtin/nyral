# Privacy Policy

Last updated: 2026-12-21 (policy version 4 in the app; existing users are asked to agree again, to this policy and the disclaimer together, in one dialog)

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

- What is transmitted: device identifiers (OAID, Android ID, etc., depending on OS version and authorization), device and app version information, and network status, as disclosed in the in-app privacy policy. The app requests no phone or SMS permission, so IMEI, IMSI and ICCID are never collected.
- Umeng SDK data processing rules: <https://www.umeng.com/page/policy>

### 2.4 Features You Explicitly Use

- **Web search and page fetching**: when the model calls the search tool, your keywords are submitted directly to the search engine in use (built-in engines: Baidu, Bing, Google, Sogou, Shenma, Zhihu) as a normal query URL; fetched pages are requested directly from the target site. The engine sees the query exactly as it would from a browser. If you entered a Tavily API key yourself in Settings, search goes to `api.tavily.com` first instead, with your keywords and that key.
- **Read-aloud**: the system voice synthesizes on the device. The two official voices send the text being read to the model provider you configured for them, using that provider's key, and cache the audio locally.
- **Browser component**: when you use the built-in browser, it loads the pages you open, and requests follow the same network rules as a normal browser (including cookies for the sites you visit).
- **MCP servers**: if you enable MCP servers, the App connects to the addresses you configured. No data is sent to an MCP server unless you actively use it.
- **Image generation (AI image tools)**: no image provider is bundled or preselected. You add providers yourself under Settings → AI Generation, and the prompt text plus generation settings are sent only to the provider you added and enabled. When you paste an endpoint URL the App auto-detects the request contract for known platforms (Zhipu at open.bigmodel.cn, Volcano Ark at ark.cn-beijing.volces.com, Tencent Hunyuan at tokenhub.tencentmaas.com, DashScope at dashscope.aliyuncs.com) or falls back to an OpenAI-compatible contract. Only the data needed to generate the image is transmitted; other local data stays on your device.
- **Remote debug (Developer mode)**: the DebugServer is disabled by default; when enabled on your local network, it exposes debugging interfaces only on your LAN.

### 2.5 Termux (only after you agree to it)

The App bundles no Linux environment and does not distribute Termux. It also never contacts a Termux server on its own: with Termux absent and no agreement from you, the tool returns an explanation and downloads nothing. Three kinds of request become possible once you say yes, and they are all listed here.

**Installing Termux itself.** After you agree in the chat and approve the confirmation box, the App measures three sources that all carry the same official, F-Droid-signed package, then downloads from whichever is fastest on your network:

| Source | Address |
|---|---|
| F-Droid | `https://f-droid.org/repo/com.termux_1002.apk` |
| Tsinghua TUNA mirror | `https://mirrors.tuna.tsinghua.edu.cn/fdroid/repo/com.termux_1002.apk` |
| Nanjing University mirror | `https://mirror.nju.edu.cn/fdroid/repo/com.termux_1002.apk` |

The version, size, SHA-256 and signing-certificate fingerprint are pinned inside the App, and a download that does not match them is deleted rather than installed. Without root, the verified package goes to the system installer and the install itself is yours to confirm.

**Measuring package sources.** A probe is an ordinary HTTPS request for the first 512KB of a file — the installer itself, or a repository's `Packages` index — with the user agent `Nyral-Termux mirror-checker` (downloads say `Nyral-Termux installer`). It carries no account, no chat content and no device identifier, although as with any download the server can see your IP address, the time, and which file you asked for. Probes happen at three moments only: choosing a source during an install you approved, checking the current source right before a package-install command (a source that is fast enough ends the check there, and the others are not contacted at all), and when you ask for a source check explicitly. The candidates are:

| Source | Address |
|---|---|
| Official | `https://packages.termux.dev/apt/termux-main` |
| Official (Cloudflare) | `https://packages-cf.termux.dev/apt/termux-main` |
| Tsinghua TUNA | `https://mirrors.tuna.tsinghua.edu.cn/termux/apt/termux-main` |
| Nanjing University | `https://mirrors.nju.edu.cn/termux/apt/termux-main` |
| USTC | `https://mirrors.ustc.edu.cn/termux/termux-main` |
| BFSU | `https://mirrors.bfsu.edu.cn/termux/apt/termux-main` |

Your current source is probed at whatever address your Termux already has configured, which may be somewhere else entirely if you set it up yourself. Switching sources needs your confirmation every time, the old config is backed up first and put back if the new source does not update cleanly, and saying no silences the question for six hours.

**Installing packages afterwards.** That is Termux's own package manager going online, not the App. It requests specific packages from whichever source Termux is configured for, so that source knows what you installed, exactly as it would if you typed the command yourself. Commands you approve inside Termux can of course reach the network too — `curl`, `pip` and `git clone` do what they always do — which is why the confirmation box shows you the command, and the contents of any script file it runs, before anything happens.

An unattended scheduled task can do none of this: it cannot install Termux, it cannot switch download sources, and it cannot grant itself tools you did not tick when you created it.

## 3. Permissions

| Permission | Purpose |
|---|---|
| Internet | Model service requests, search & fetch, update checks, model download, browser and MCP access |
| Microphone | Voice input for messages |
| Camera | Taking a photo you explicitly request from the attachment row; the system camera app captures it and only the resulting image is passed back to the app |
| Storage / Media | Managing files and attachments you choose to open or save |
| Overlay | Floating window feature (e.g. browser overlay) |
| Install packages | Installing APK files you explicitly select, and handing the verified Termux package to the system installer after you agree to it |
| Termux RUN_COMMAND (`com.termux.permission.RUN_COMMAND`) | Passing commands you approved to the Termux on your phone. It does nothing unless Termux is installed, you granted this permission yourself, and you turned on Termux's external-apps switch; the App also declares package visibility for Termux and its official plugins, so it can tell whether Termux is there and whether a leftover plugin would clash with an install |
| Notifications | Showing message, timer and download notifications |

Permissions are only used for the features described above. The App requests no phone, SMS, contacts, location or advertising-ID permission.

## 4. Analytics, Advertising and Diagnostics

The App includes no advertising or behavioral-tracking SDKs, and has no account system. It integrates one third-party SDK: Umeng+ (usage analytics, crash and performance monitoring, push — see Section 2.3), which is initialized only after you accept the in-app privacy policy. Other outbound diagnostics are the anonymous crash reporting, the update check, and the optional feedback you choose to send from the About page.

### Crash & diagnostics reporting (on by default, user can disable)

Everything the App sends to the developer's own server (atin.asia/crash) is listed here in full: crash reports, timer reconciliation events, and feedback. There is no other telemetry, and no behavioral analytics on the developer's side.

**Crash reports.** When a crash / ANR / unexplained exit occurs the App writes a local log and anonymously uploads it over HTTPS on the next cold start. The payload contains only device model, Android version, crash stack, the latest 40 runtime log lines, and the per-install random ID (sent as the `X-Install-Id` header) — never chat content, account info, or any personally identifiable data. Log lines are sanitized before upload: email addresses, `user@host` strings, URL parameter values and absolute paths are masked; memory-retrieval keywords are recorded as a length-plus-hash (never raw text), and model reasoning content is never logged.

**Timer reconciliation events.** So that scheduled tasks which silently fail to fire can be found, the App sends batch events (up to 50 events, or every 5 minutes) with: an event kind, a fixed failure-reason enum, a timestamp, app version name/code, device model, Android SDK level, the per-install random ID in the `X-Install-Id` header, and a small field map of coarse conclusions — the local task number, whether the task repeats daily or runs once or its schedule could not be parsed, which order of magnitude the delay and any run duration fell into (under 15 minutes, under an hour, under six hours, under a day, under a week, or longer), which link in the chain failed, and whether the exact-alarm and notification permissions were present.

The task name, the actual date and time it was set for, its goal, its result, prompts, chat messages and tool outputs are never included. That matters more than it used to, because a one-time reminder's schedule *is* a specific date and moment, and an exact delay in seconds would have given it away to anyone who subtracted it from the event time. The buckets are wide enough that the original moment cannot be reconstructed. Events an older version queued but had not sent yet get those fields stripped at the sending door, so upgrading does not quietly flush the old shape out.

**Single switch.** Crash reports and timer reconciliation events are controlled by one switch, **enabled by default and can be turned off anytime**: Appearance Settings → Quick Switches → Crash & diagnostics. Once off, nothing is queued or uploaded, and logs stay in the app's private directory.

Reports and events are stored on the developer's server for up to 30 days and are automatically purged afterwards; the server also enforces per-day and total storage quotas to prevent abuse. This data is never sold, shared, or used for profiling.

### Feedback (user-initiated only)

There is no automatic prompt after an upgrade. To send feedback, open Settings → About → Send Feedback, type your message (at most 500 characters) and tap Submit. Only then is the text uploaded to the same atin.asia/crash endpoint as `type: FEEDBACK`, together with the app version name/code, Android version, timestamp, and the per-install random ID also sent in the `X-Install-Id` header. Closing the dialog without submitting sends nothing. Feedback is only ever sent when you press Submit; the Crash & diagnostics switch described above does not suppress a submission you make deliberately.

## 5. Data Control and Deletion

- You can delete individual conversations, clear logs, or clear all local data from within the App.
- Uninstalling the App removes all local data it created. Termux is a separate app, so it stays, along with its packages and files and anything commands wrote into shared storage such as `Download/Nyral_work`; remove those yourself if you want them gone.
- Data already transmitted to a model provider is governed by that provider's own policy and cannot be withdrawn by uninstalling the App.

## 6. Contact

For questions about this policy, contact: aixtin <https://atin.asia>

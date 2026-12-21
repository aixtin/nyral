<div align="center">

[English](SECURITY.md) | [中文](SECURITY.zh-CN.md)

</div>

---

# Security & Permissions

Nyral bundles device-control capabilities (SSH, shell, WebView automation, accessibility control) with local memory in one app, so security design is a core concern. This document describes the actual security mechanisms, the permission list, and the data boundaries, so you can assess the trust cost yourself.

## Security Design

### Local Debug Server (DebugServer)
DebugServer provides debugging capabilities: screenshots, simulated taps/input, WebView JS execution, and agent-pipeline calls. Protections:

- **Not started in release builds**: runtime check of `ApplicationInfo.FLAG_DEBUGGABLE`; returns immediately when not debuggable
- **Disabled by default**: requires tapping the version number 7 times to unlock the settings entry
- **Binds to 127.0.0.1 by default**: only the device itself / `adb forward` can reach it; "LAN access" must be enabled manually and logs a prominent warning when on
- **Authentication**: `X-Auth-Token` request header, with `Authorization: Bearer <token>` accepted as an equivalent (the query-parameter form was removed to prevent leaks via proxies/logs)
- **Non-local connections** log warnings

### Dangerous-Operation Gate
- Default `auto` tier: `ssh_run` / `sh_run` / `js_run` / `browser_eval` / `web:download` / file writes / browser click-input / third-party app control / image generation / MCP tools are rated **HIGH** and require confirmation before execution, with a five-minute ticket for the identical call. A provably read-only SSH query — every segment starting with a whitelisted word, no redirection or command substitution, `sed` carrying `-n`, `find` carrying no write action — runs without confirmation in this tier
- `security_set` is **CRITICAL** (configuration-change class), and so is escalating inside Termux (`su`/`tsu`/`sudo`, including inside a script file); the confirmation box says at the top that whatever runs after the escalation is outside Nyral's guards
- `strict` tier: confirm every time while you are present, no ticket reuse, and read-only SSH queries are no exception. The `off` tier lets things through and asks twice before you switch to it
- Only you can change the tier, in Settings → Security Center. The model calling `security_set` to change it gets a hard refusal, with no confirmation box to be talked into
- Root auto-granting of permissions is off by default

### A scheduled task's grant is its own hard gate

Nobody is watching when a silent task fires, so it does not look at the confirmation tier at all. It honors only the `allowTools` you ticked one by one when you created it. The `off` tier means "stop asking me in the chat"; it does not also approve the dangerous tools you left unticked for a particular task, and a five-minute ticket you just granted in conversation cannot authorize something running at 3am either. This check sits in front of the tier logic, so ticked tools simply run — strict will not raise a confirmation box nobody can see and waste two minutes on it — and everything else is refused outright. The one exception is still the provably read-only SSH query, which is not dangerous in itself and should not work or stop working depending on a tier. A silent task also cannot install Termux, switch download sources, create another scheduled task, or add and remove MCP servers.

### Root, Termux, and script files

- **Root runs with a global view.** Android gives every app its own room (a mount namespace), and plain `su` hands over the privilege while keeping Nyral's eyes. Nyral runs root commands through `su -M` in the global view, so they can see other apps' data directories and shared storage. The first line of the confirmation box says exactly that. An old `su` that does not understand `-M` falls back to plain `su`, and anything invisible from there must not be reported as absent
- **Borrowing Termux is not borrowing its root.** With root and Termux both present, Nyral enters Termux's environment and drops back to Termux's own identity before running anything; if the drop fails it refuses rather than running as root anyway. Without root it uses Termux's official RUN_COMMAND channel, which needs your grant and Termux's external-apps switch. Root you granted Termux itself is a different thing, and Nyral never uses it as an automatic channel; a `su` the model writes inside Termux gets called out and confirmed at the highest risk tier
- **Installing Termux goes through one formal flow.** With Termux absent the tool only makes an offer. After you agree explicitly and approve the confirmation box, it measures the sources and downloads. Every candidate carries the same F-Droid-signed package, and the version, size, SHA-256 and signing-certificate fingerprint are pinned inside Nyral, so a mismatch gets deleted and the next source tried rather than installed anyway. Without root the verified package goes to the system installer, and the install itself is yours to confirm
- **Script files go through the same sieve as the command.** The dangerous-command block recognizes `sh x.sh`, `python3 x.py`, `./x`, `. x`, `sh < x`, relative paths after a `cd`, and simple variable assignments, following scripts that run other scripts two levels deep, and the contents go through the blacklist too. The confirmation box shows you those contents, because showing you only a filename asks you to approve with your eyes closed. A file it cannot read — a private directory, something written and run in the same command, a binary — is not hard-blocked, but the box says plainly that the contents were not read. This layer closes the everyday shapes; a shell is Turing-complete, so download-and-run and paths assembled from variables will not all be caught, and the real gate remains whether you confirm
- **Switching download sources needs your nod.** When the current source is clearly slow before an install, the tool shows you the measured speeds and, only if you agree, backs the config up, switches, verifies immediately, and rolls back if verification fails. A config it does not understand — several main sources, deb822, a local path — stays untouched, and a command that edits `sources.list` directly gets called out at the top of the confirmation box

### Background processes: cleanup, a registry, and a patrol

Three layers, aimed at the careless runaway loop. A command that returns normally has its own process group cleaned up, so a `nohup &` child does not outlive it, while things you run in Termux yourself are never touched. Work that really should stay in the background registers properly, with a pid, a log and a lease (two hours by default, twelve at most, and the confirmation box shows the lease that will actually apply), and it gets stopped when the lease runs out. While registrations or suspects exist, a patrol samples CPU and log growth every ten minutes and stops anything pinning a core while producing nothing, telling you afterwards; long computations get much more room. Processes that detached through `setsid` without registering are recognized by the environment marker the command carried, including background work started from inside a script file.

The boundary deserves plain words: **the patrol cannot see a process that cleared its environment marker before detaching, and it cannot control one that escalated to root inside Termux** — without root of its own, Nyral may not even be able to see that one. The direct root shell cures the careless case too; a determined highest privilege is not something software on the same phone can technically stop. So the design is a gate in front (the confirmation box, the blacklist including scripts) and an account behind it (report what is visible, never pretend something died when it could not be confirmed), not a claim of one hundred percent. Long commands get a watchdog as well: network-ish commands that go silent or crawl get stopped with the measured numbers and your options, while quiet computation is never killed for being quiet.

### Other
- SSH host-key verification: unknown hosts are rejected until you check the fingerprint and trust it
- Dangerous-command interception (`sh_run`, both backends) + sandboxed execution (`js_run` ClassShutter). The Termux backend relaxes `$(...)`, `printf`, `xargs` and the other everyday shapes of a real toolchain, because blocking them only pushes the model into hiding commands in script files
- Credentials (API keys, SSH passwords and private keys, site cookies) are encrypted with AndroidKeyStore AES/GCM, and a failure to encrypt throws rather than falling back to plaintext; fetching has SSRF protection and pins the connection to the validated IP

## Permission List

### Manifest static declarations

| Permission | Purpose |
|---|---|
| INTERNET | Networking (model API / search & fetch / SSH / update check) |
| ACCESS_NETWORK_STATE | Network connectivity changes (model download resume) |
| RECORD_AUDIO | Voice input |
| CAMERA | Photo capture (system camera app, only the resulting image returns) |
| REQUEST_INSTALL_PACKAGES | Self-update APK install; handing the verified Termux package to the system installer after you agree to it |
| FOREGROUND_SERVICE | Foreground services |
| FOREGROUND_SERVICE_DATA_SYNC | Data-sync foreground service |
| FOREGROUND_SERVICE_SPECIAL_USE | Timer task / long-running task foreground service |
| POST_NOTIFICATIONS | Notifications |
| WAKE_LOCK | Keep-alive when screen off |
| POST_PROMOTED_NOTIFICATIONS | Android 16+ promoted notifications (Live Updates) |
| SYSTEM_ALERT_WINDOW | Overlay window |
| SCHEDULE_EXACT_ALARM / USE_EXACT_ALARM | Exact-alarm wakeup for timer tasks (setAlarmClock path) |
| REQUEST_IGNORE_BATTERY_OPTIMIZATIONS | One-tap battery-optimization exemption card |
| RECEIVE_BOOT_COMPLETED | Re-schedule timers after reboot |
| MANAGE_EXTERNAL_STORAGE | All-files access (workdir fallback) |
| ACCESS_WIFI_STATE | Wi-Fi state (LAN debug address) |
| `com.termux.permission.RUN_COMMAND` | Passing commands you approved to the Termux on your phone; it does nothing without Termux, your grant, and Termux's external-apps switch. Package visibility also declares Termux and its official plugins, so the app can tell whether Termux is there and whether a leftover plugin would clash with an install |

### Runtime dynamic requests (5 kinds)
Notifications, microphone, overlay window, all-files access, install unknown apps. The last three are special authorizations; when root auto-elevation is enabled they are granted automatically via `pm grant` + `appops set` — off by default.

## Data Boundaries

- **On-device only**: conversation history, long-term memory, token stats, SSH config (encrypted storage)
- **Leaves the device**: chat messages, attachments, and parsed text are sent to **the model endpoint you configure** (OpenAI-compatible). Self-host an endpoint for full privacy
- **No ad SDKs or behavioral tracking**; the only third-party SDK is Umeng+ (analytics / crash & performance monitoring / push), initialized only after the user accepts the in-app privacy policy; outbound diagnostics are anonymous crash reporting (device model, Android version, crash stack, the latest 40 scrubbed runtime log lines — never chat content or PII), timer reconciliation events that carry only the task category, the order of magnitude of a delay and a failure reason, and feedback you choose to submit. The first two are on by default and one switch in Appearance Settings → Quick Switches turns them off; the developer's server keeps them for up to 30 days, then purges them, with per-day and total upload quotas
- **Termux only reaches the network after you agree to it**: three installer sources measured during an install, six package sources when configuring one or when the current source is clearly slow, every address listed in [PRIVACY.md](PRIVACY.md). Installing packages afterwards is Termux's own package manager, so that source knows what you installed. The patrol is entirely local; it uses no network and none of your API key

## Recommendations

1. Install on a spare device first, using the **Release-signed build** (avoid debug builds — debug builds can enable DebugServer)
2. Set the gate to `strict`; keep root auto-elevation off
3. SSH: use dedicated low-privilege accounts, never point at production machines; use API keys with spending caps
4. Grant capabilities gradually: start with read-only abilities (`web` search / document parsing / local memory), then consider sh_run and app control once stable
5. Think before granting Nyral root: a root command can see the whole system, and the confirmation box is your last chance to stop it. Keep keys you would not want a model touching out of Termux, or simply do not grant Termux itself root

## Vulnerability Reporting

Report security issues via [GitHub Issues](https://github.com/aixtin/nyral/issues) (prefix the title with `SECURITY`); for sensitive details, prefer reaching out privately through the contact info on the repository homepage.

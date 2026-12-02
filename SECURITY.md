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
- Default `auto` tier: `ssh_run` / `sh_run` / `js_run` / `browser_eval` / `web:download` / file writes / browser click-input / third-party app control are rated **HIGH** and require confirmation before execution
- `security_set` is **CRITICAL** (configuration-change class)
- `strict` tier available: confirm every time, disables the 5-minute ticket reuse
- Root auto-elevation is off by default

### Other
- SSH host-key verification: unknown hosts are rejected
- Dangerous-command interception (sh_run) + sandboxed execution (js_run ClassShutter)

## Permission List

### Manifest static declarations

| Permission | Purpose |
|---|---|
| INTERNET | Networking (model API / search & fetch / SSH / update check) |
| ACCESS_NETWORK_STATE | Network connectivity changes (model download resume) |
| RECORD_AUDIO | Voice input |
| CAMERA | Photo capture (system camera app, only the resulting image returns) |
| REQUEST_INSTALL_PACKAGES | Self-update APK install |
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

### Runtime dynamic requests (5 kinds)
Notifications, microphone, overlay window, all-files access, install unknown apps. The last three are special authorizations; when root auto-elevation is enabled they are granted automatically via `pm grant` + `appops set` — off by default.

## Data Boundaries

- **On-device only**: conversation history, long-term memory, token stats, SSH config (encrypted storage)
- **Leaves the device**: chat messages, attachments, and parsed text are sent to **the model endpoint you configure** (OpenAI-compatible). Self-host an endpoint for full privacy
- **No ad SDKs or behavioral tracking**; the only third-party SDK is Umeng+ (analytics / crash & performance monitoring / push), initialized only after the user accepts the in-app privacy policy; the only outbound diagnostic is anonymous crash reporting (device model, Android version, crash stack, last 30 runtime log lines — never chat content or PII), on by default and one-tap disable in Appearance Settings → Quick Switches; crash reports are stored on the developer's server for up to 30 days and then automatically purged, with per-day and total upload quotas; the only other startup external request is the GitHub Release update check (404 ignorable)

## Recommendations

1. Install on a spare device first, using the **Release-signed build** (avoid debug builds — debug builds can enable DebugServer)
2. Set the gate to `strict`; keep root auto-elevation off
3. SSH: use dedicated low-privilege accounts, never point at production machines; use API keys with spending caps
4. Grant capabilities gradually: start with read-only abilities (`web` search / document parsing / local memory), then consider sh_run and app control once stable

## Vulnerability Reporting

Report security issues via [GitHub Issues](https://github.com/aixtin/nyral/issues) (prefix the title with `SECURITY`); for sensitive details, prefer reaching out privately through the contact info on the repository homepage.

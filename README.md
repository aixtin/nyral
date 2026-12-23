<div align="center">

# Nyral

**A personal AI agent that lives on your Android phone — with memory, a diary, and hands.**

[![Release](https://img.shields.io/github/v/release/aixtin/nyral)](https://github.com/aixtin/nyral/releases)
[![License](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)
![Android](https://img.shields.io/badge/Android-12%2B-green.svg)
[![CI](https://github.com/aixtin/nyral/actions/workflows/android.yml/badge.svg)](https://github.com/aixtin/nyral/actions)

[简体中文](README.zh-CN.md) · [Download](https://atin.asia/nyral/) · [Releases](https://github.com/aixtin/nyral/releases)

<img src="docs/demo-chat.gif" width="720" alt="Nyral diary book flipping">

</div>

Nyral is not another chat box. It remembers what you talked about, archives each day into a diary book you can flip through, runs tools on your phone, borrows your Termux when real work needs a toolchain, and asks before it touches anything sensitive. Your data stays on your device. Bring your own model key — any OpenAI-compatible endpoint works.

## How is it different?

| | Chat AI apps | Nyral |
|---|---|---|
| Memory | Forgets, or cloud black box | On-device long-term memory |
| Diary | None | A book, archived daily |
| Doing work | Talks only | Tools, browser, SSH, Termux, schedules |
| Permissions | All or nothing | Asked at the moment of work |
| Data | Vendor servers | Your phone, your key |

## Why Nyral

- **Memory that lasts.** Conversations, long-term memory and a knowledge base live in local SQLite. She recalls by meaning, not just keywords.
- **A diary of her own.** A background archivist (the "史官") writes each day into a book — cover, ribbon bookmark, one page per day. Not a list. A book.
- **Hands, with a gate.** 25+ built-in tools: web, browser, files, SSH, shell, MCP, scheduled tasks. Permissions are asked at the moment of work, never up front. Refusal means stop — no workarounds.
- **Termux, borrowed as-is.** No bundled Linux, no license debt. With root it bridges into your existing Termux and drops back to Termux's own identity; without root it uses the official RUN_COMMAND channel.
- **Local-first, no account.** No sign-up. Network traffic is limited to your model endpoint and the features you turn on, itemized in [PRIVACY.md](PRIVACY.md).

## Quick start

1. Download the APK from [atin.asia/nyral](https://atin.asia/nyral/) or [GitHub Releases](https://github.com/aixtin/nyral/releases). Android 12+, arm64.
2. Pick a provider (DeepSeek / GLM / MiMo built in, or any OpenAI-compatible endpoint) and paste your key.
3. Say something. Permissions are requested only when a task needs them.

## Built by AIs

Nyral is built entirely by multiple AIs. The maintainer sets direction and does real-device acceptance. Code is MIT; the APK contains closed-source and non-free components — boundaries in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

---

*Full technical documentation (tools, security model, build) is in the [Chinese README](README.zh-CN.md).*

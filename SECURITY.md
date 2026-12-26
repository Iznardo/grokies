# Security Policy & Threat Model

## Scope & Privacy Guarantees

Grokies is designed to run **100% locally on the user's Android device** with minimal attack surface:

- **No network access in Android:** the Android APK declares **no `INTERNET` permission** and sends zero telemetry or user data off-device.
- **Scoped notification ingestion:** `GrokBotNotificationListener` exclusively processes notifications whose `packageName` is `ai.x.grok.bot`, ignores group summaries, and runs sequentially on a single background IO dispatcher.
- **Backup & transfer isolation:** `android:allowBackup="false"` and `data_extraction_rules.xml` exclude stored messages, avatars, and preferences from Android cloud backups and device-to-device transfers.
- **Defensive secret redaction:** before storing or rendering message text, all layers strip invisible zero-width/Unicode bidi override characters and redact common credential patterns (`Bearer`, `Basic`, `sk-`, `xai-`, `ghp_`, `github_pat_`, `AKIA`, `xox*`, JWTs, quoted/unquoted secret key-value pairs, and multi-scheme URL userinfo credentials).
- **Widget privacy mode:** users can toggle *"Ocultar mensajes en el widget"* at any time to replace message text on the home screen with neutral status labels.

## Hardening Controls

| Surface | Protection |
| --- | --- |
| **Gallery & notification bitmaps** | Two-pass `inJustDecodeBounds` + `inSampleSize` decoding (rejecting dimensions `<= 0` or `> 16384`), notification drawable decode capped at `512px`, `HARDWARE` bitmap software copy, immediate recycling, and canonical path containment checks in `AvatarCache`. |
| **Deep links & intents** | `NotificationIntentCache` verifies `pendingIntent.creatorPackage == "ai.x.grok.bot"`, bounds size to an LRU of 32 entries, and evicts on cancellation/notification removal. Custom deep links are restricted to `grokbot://app/v1/prompt?id=<safe-id>` pinned to `ai.x.grok.bot` or canonical `https://` port 443 on allowlisted hosts (`x.ai`, `grok.com`, `x.com`) with `CATEGORY_BROWSABLE`. |
| **Rust FFI / JNI** | Bounded feed size (`256 KB`, max `100` bots), `catch_unwind` around all FFI entry points, fail-closed JNI options parsing, and `exception_check`/`exception_clear` hygiene before allocating Java strings. |
| **Optional Worker & Producer** | Constant-time SHA-256 token verification (`timingSafeEqual`), fail-closed per-user auth (`/v1/u/:userId/feed`), bounded non-ReDoS regexes, streaming 64 KB body limit, strict `URL` validation preventing loopback prefix bypasses, `Object.create(null)` CLI flag parsing, and `0o600` randomized atomic temp files. |

## Reporting a Vulnerability

Please open a private security advisory on GitHub (`github.com/Iznardo/grokies/security/advisories/new`) or contact the repository maintainer with reproduction steps. Avoid including real personal tokens or private chat content in public issues.

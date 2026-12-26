# Grokies Architecture

## Overview

Grokies is structured as a modular monorepo with a shared Rust processing core (`core/`) and a lightweight Android app + Jetpack Glance widget (`android/`), alongside optional standalone feed tooling (`worker/` and `producer/`).

```text
┌─────────────────────────────┐
│  Grok Bot (ai.x.grok.bot)   │
│  Posts Android notification │
└──────────────┬──────────────┘
               │ (on-device, no internet)
               ▼
┌─────────────────────────────────────────────┐
│  GrokBotNotificationListener (:widget)      │
│  • Filters pkg == ai.x.grok.bot             │
│  • Extracts title, text, largeIcon, intent  │
│  • Sequential IO, bounded bitmap decode     │
└──────┬──────────────────────────┬───────────┘
       │                          │
       ▼                          ▼
┌────────────────┐     ┌──────────────────────┐
│  AvatarCache   │     │   FeedRepository     │
│  official &    │     │   Atomic JSON store  │
│  custom PNGs   │     │   (up to 12 Grokies) │
└──────┬─────────┘     └──────────┬───────────┘
       │                          │
       │                          ▼
       │               ┌──────────────────────┐
       │               │  grok_widget_core    │
       │               │  (Rust JNI / debug)  │
       │               │  sanitize, redact,   │
       │               │  rank, format times  │
       │               └──────────┬───────────┘
       │                          │
       └────────────┬─────────────┘
                    ▼
       ┌──────────────────────────┐
       │  GrokiesGlanceWidget     │
       │  • SizeMode.Exact        │
       │  • Adaptive 1/2/3 cols   │
       │  • Day/Night glass theme │
       │  • BotRouterActivity tap │
       └──────────────────────────┘
```

## Key Design Decisions

### 1. On-Device Real-Time Sync Without a Backend
Android apps cannot read another app's private storage, and Grok Bot does not expose a third-party widget SDK or OAuth API. By using Android's standard `NotificationListenerService` scoped strictly to `ai.x.grok.bot`, Grokies captures new messages, official bot avatars, and direct conversation intents locally with zero backend setup. `WorkManager` runs a lightweight periodic redraw (every 15 minutes) to keep relative timestamps accurate.

### 2. Binder-Safe Jetpack Glance Rendering
Android imposes a strict 1 MB Binder IPC transaction limit on `RemoteViews`. `GrokiesGlanceWidget` uses `SizeMode.Exact` (rendering only the active widget dimensions rather than bundling multiple responsive layouts in one parcel) and renders circular avatars at `144×144` (`~80 KB` per bot), keeping total IPC payloads comfortably under ~300 KB.

### 3. Foreground Activity Trampoline for Deep Links
Launching third-party activities directly from widget `ActionCallback` broadcasts can be blocked by Android 14+ background activity launch (BAL) restrictions. Widget tiles therefore launch a transparent, `noHistory`, non-exported `BotRouterActivity` via `actionStartActivity` with a unique `grokies://route/<id>` data URI, which routes via `DeepLinkRouter`:
1. Verified `PendingIntent` captured from `ai.x.grok.bot`'s notification (with API 34+ BAL opt-in).
2. Strict `grokbot://app/v1/prompt?id=<safe-id>` pinned to `ai.x.grok.bot` or canonical `https://` on allowlisted hosts.
3. Direct app launch for `ai.x.grok.bot` / `ai.x.grok`.
4. Fallback to `BotDetailActivity`.

### 4. Shared Rust Core (`core/`)
`grok_widget_core` encapsulates feed validation, Unicode/bidi cleanup, regex secret redaction, deterministic ranking, relative Spanish timestamps, and atomic file persistence. Release Android builds require `libgrok_widget_core.so` (built with 16 KB page alignment via `scripts/build-rust-android.sh`); debug builds provide an equivalent Kotlin fallback for rapid iteration in Android Studio.

### 5. Optional Standalone Feed Service (`worker/` + `producer/`)
Although the Android app runs completely offline via local notifications, the repository retains a hardened multi-user Cloudflare Worker (`GET`/`PUT /v1/u/:userId/feed` with SHA-256 KV auth, weak/multi `ETag` handling, and `avatar_url` validation) and a zero-dependency Node CLI producer (`producer/`) for external automations or future remote-feed integrations.

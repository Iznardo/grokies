pub mod cache;
pub mod format;
pub mod model;
pub mod rank;

use std::ffi::{CStr, CString};
use std::os::raw::c_char;
use std::panic::{self, AssertUnwindSafe};
use std::path::Path;

use crate::format::{default_emoji, format_relative_time, resolve_deep_link, truncate_text};
use crate::model::{
    AvatarColor, AvatarShape, CoreError, Feed, RenderOptions, WidgetBotItem, WidgetSnapshot,
    MAX_FUTURE_SKEW_SECS,
};
use crate::rank::{count_statuses, rank_bots};

/// Builds a `WidgetSnapshot` from raw feed JSON using the provided `now_secs` timestamp and `RenderOptions`.
pub fn build_snapshot_from_json(
    feed_json: &str,
    now_secs: i64,
    options: &RenderOptions,
) -> Result<WidgetSnapshot, CoreError> {
    let feed = Feed::parse_and_validate(feed_json)?;
    Ok(build_snapshot(&feed, now_secs, options))
}

/// Builds a `WidgetSnapshot` from a validated `Feed`.
pub fn build_snapshot(feed: &Feed, now_secs: i64, options: &RenderOptions) -> WidgetSnapshot {
    let ranked = rank_bots(&feed.bots);
    let counts = count_statuses(&ranked);
    let total_bots = ranked.len();
    let visible_count = options.max_items.min(total_bots);
    let hidden_bots = total_bots.saturating_sub(visible_count);

    let items = ranked
        .into_iter()
        .take(visible_count)
        .map(|bot| {
            let emoji = bot
                .emoji
                .as_deref()
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .unwrap_or_else(|| default_emoji(bot.status))
                .to_string();

            let summary = if options.privacy_mode {
                bot.status.label_es().to_string()
            } else if bot.summary.trim().is_empty() {
                bot.status.label_es().to_string()
            } else {
                truncate_text(
                    &bot.summary,
                    options.max_summary_chars,
                    options.max_summary_lines,
                )
            };

            let avatar_shape = bot
                .avatar_shape
                .unwrap_or_else(|| AvatarShape::from_id(&bot.id));
            let avatar_color = bot
                .avatar_color
                .unwrap_or_else(|| AvatarColor::from_id(&bot.id));

            WidgetBotItem {
                name: truncate_text(&bot.name, options.max_name_chars, 1),
                emoji,
                avatar_shape,
                avatar_color,
                status: bot.status,
                status_label: bot.status.label_es().to_string(),
                summary,
                updated_at: bot.updated_at,
                relative_time: format_relative_time(bot.updated_at, now_secs),
                progress: bot.progress,
                deep_link: resolve_deep_link(&bot),
                id: bot.id,
            }
        })
        .collect();

    let is_future_skewed = feed.generated_at > now_secs.saturating_add(MAX_FUTURE_SKEW_SECS);
    let age = now_secs.saturating_sub(feed.generated_at);
    let is_stale = is_future_skewed || age > options.stale_after_secs;

    WidgetSnapshot {
        schema_version: feed.schema_version,
        generated_at: feed.generated_at,
        rendered_at: now_secs,
        updated_relative: format_relative_time(feed.generated_at, now_secs),
        is_stale,
        total_bots,
        hidden_bots,
        counts,
        items,
    }
}

/// Convenience helper: parses feed JSON, renders snapshot, and persists it atomically to `cache_path`.
pub fn sync_feed_to_cache(
    feed_json: &str,
    cache_path: &Path,
    now_secs: i64,
    options: &RenderOptions,
) -> Result<WidgetSnapshot, CoreError> {
    let snapshot = build_snapshot_from_json(feed_json, now_secs, options)?;
    cache::write_snapshot(cache_path, &snapshot)?;
    Ok(snapshot)
}

#[derive(serde::Serialize)]
struct FfiEnvelope {
    ok: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    snapshot: Option<WidgetSnapshot>,
    #[serde(skip_serializing_if = "Option::is_none")]
    error: Option<String>,
}

fn error_envelope_json(message: &str) -> String {
    serde_json::to_string(&FfiEnvelope {
        ok: false,
        snapshot: None,
        error: Some(message.to_string()),
    })
    .unwrap_or_else(|_| "{\"ok\":false,\"error\":\"serialization failure\"}".to_string())
}

fn render_json_envelope(feed_json: &str, now_secs: i64, options_json: Option<&str>) -> String {
    let options = match options_json {
        Some(raw) if !raw.trim().is_empty() => match serde_json::from_str::<RenderOptions>(raw) {
            Ok(opts) => opts,
            Err(err) => return error_envelope_json(&format!("invalid options JSON: {err}")),
        },
        _ => RenderOptions::default(),
    };

    let envelope = match build_snapshot_from_json(feed_json, now_secs, &options) {
        Ok(snapshot) => FfiEnvelope {
            ok: true,
            snapshot: Some(snapshot),
            error: None,
        },
        Err(err) => FfiEnvelope {
            ok: false,
            snapshot: None,
            error: Some(err.to_string()),
        },
    };

    serde_json::to_string(&envelope)
        .unwrap_or_else(|_| "{\"ok\":false,\"error\":\"serialization failure\"}".to_string())
}

// ---------------------------------------------------------------------------
// C ABI FFI (usable from C, Swift, JNI wrappers, or UniFFI bridge)
// ---------------------------------------------------------------------------

/// Parses a feed JSON string and returns a newly allocated UTF-8 JSON `FfiEnvelope`.
/// The caller must release the returned pointer with `grok_widget_free_string`.
///
/// # Safety
/// `feed_json` must be a valid NUL-terminated UTF-8 C string. `options_json` may be null.
#[no_mangle]
pub unsafe extern "C" fn grok_widget_build_snapshot(
    feed_json: *const c_char,
    now_secs: i64,
    options_json: *const c_char,
) -> *mut c_char {
    let result = panic::catch_unwind(AssertUnwindSafe(|| {
        if feed_json.is_null() {
            return error_envelope_json("feed_json pointer is null");
        }

        let feed_str = match unsafe { CStr::from_ptr(feed_json) }.to_str() {
            Ok(s) => s,
            Err(_) => return error_envelope_json("feed_json is not valid UTF-8"),
        };

        let opts_str = if options_json.is_null() {
            None
        } else {
            match unsafe { CStr::from_ptr(options_json) }.to_str() {
                Ok(s) => Some(s),
                Err(_) => return error_envelope_json("options_json is not valid UTF-8"),
            }
        };

        render_json_envelope(feed_str, now_secs, opts_str)
    }));

    let json = result.unwrap_or_else(|_| error_envelope_json("internal panic in grok_widget_core"));
    CString::new(json)
        .unwrap_or_else(|_| CString::new("{\"ok\":false,\"error\":\"nul byte in output\"}").unwrap())
        .into_raw()
}

/// Frees a string previously returned by `grok_widget_build_snapshot`.
///
/// # Safety
/// `ptr` must either be null or a pointer returned by `grok_widget_build_snapshot`.
#[no_mangle]
pub unsafe extern "C" fn grok_widget_free_string(ptr: *mut c_char) {
    if !ptr.is_null() {
        let _ = panic::catch_unwind(AssertUnwindSafe(|| {
            let _ = unsafe { CString::from_raw(ptr) };
        }));
    }
}

// ---------------------------------------------------------------------------
// Android JNI bindings (compiled with `--features android-jni`)
// ---------------------------------------------------------------------------

#[cfg(feature = "android-jni")]
pub mod android_jni {
    use std::panic::{self, AssertUnwindSafe};

    use jni::objects::{JClass, JString};
    use jni::sys::{jlong, jstring};
    use jni::JNIEnv;

    use crate::{error_envelope_json, render_json_envelope};

    fn return_jstring(env: &mut JNIEnv, value: &str) -> jstring {
        if env.exception_check().unwrap_or(false) {
            let _ = env.exception_clear();
        }
        match env.new_string(value) {
            Ok(s) => s.into_raw(),
            Err(_) => {
                let _ = env.exception_clear();
                std::ptr::null_mut()
            }
        }
    }

    #[no_mangle]
    pub extern "system" fn Java_com_grokies_widget_bridge_NativeGrokWidgetCore_nativeBuildSnapshot(
        mut env: JNIEnv,
        _class: JClass,
        feed_json: JString,
        now_secs: jlong,
        options_json: JString,
    ) -> jstring {
        let output = panic::catch_unwind(AssertUnwindSafe(|| {
            if feed_json.is_null() {
                return error_envelope_json("feedJson is null");
            }

            let feed: String = match env.get_string(&feed_json) {
                Ok(s) => s.into(),
                Err(_) => return error_envelope_json("failed to read feedJson"),
            };

            let opts: Option<String> = if options_json.is_null() {
                None
            } else {
                match env.get_string(&options_json) {
                    Ok(s) => Some(s.into()),
                    // Fail closed instead of silently resetting privacy_mode=false.
                    Err(_) => return error_envelope_json("failed to read optionsJson"),
                }
            };

            render_json_envelope(&feed, now_secs, opts.as_deref())
        }));

        match output {
            Ok(text) => return_jstring(&mut env, &text),
            Err(_) => {
                return_jstring(&mut env, &error_envelope_json("internal panic in native core"))
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::format::{format_relative_time, redact_sensitive_tokens};
    use crate::model::BotStatus;
    use tempfile::tempdir;

    const SAMPLE_FEED: &str = include_str!("../../fixtures/sample_feed.json");

    #[test]
    fn parses_sample_fixture_and_ranks_statuses_correctly() {
        let now = 1_766_663_160;
        let opts = RenderOptions {
            max_items: 6,
            ..RenderOptions::default()
        };

        let snapshot = build_snapshot_from_json(SAMPLE_FEED, now, &opts).unwrap();
        assert_eq!(snapshot.total_bots, 6);
        assert_eq!(snapshot.hidden_bots, 0);
        assert!(!snapshot.is_stale);
        assert_eq!(snapshot.updated_relative, "hace 1m");

        let statuses: Vec<BotStatus> = snapshot.items.iter().map(|b| b.status).collect();
        assert_eq!(
            statuses,
            vec![
                BotStatus::Working,
                BotStatus::AwaitingUser,
                BotStatus::Error,
                BotStatus::Idle,
                BotStatus::Idle,
                BotStatus::Done,
            ]
        );
        assert_eq!(snapshot.items[0].avatar_shape, AvatarShape::Triangle);
        assert_eq!(snapshot.items[0].avatar_color, AvatarColor::Orange);
    }

    #[test]
    fn partial_render_options_json_uses_defaults() {
        let opts: RenderOptions = serde_json::from_str(r#"{"privacy_mode": true}"#).unwrap();
        assert!(opts.privacy_mode);
        assert_eq!(opts.max_items, RenderOptions::default().max_items);
    }

    #[test]
    fn redacts_extended_secret_vectors_including_quoted_basic_zero_width_and_urls() {
        let samples = [
            "`sk-1234567890abcdef`",
            "key:sk-1234567890abcdef",
            "Authorization:Bearer supersecrettoken99",
            "Authorization: Basic dXNlcjpwYXNz",
            "Bearer \"supersecrettoken99\"",
            "Bearer\nsupersecrettoken99",
            "token: mysecretvalue99",
            r#"{"api_key": "mysecretvalue99"}"#,
            "password=\"hunter22\"",
            "token='abcd1234'",
            "s\u{200B}k-1234567890abcdef",
            "github_pat_11ABCDEF1234567890",
            "AKIAIOSFODNN7EXAMPLE",
            "xoxb-1234567890-abcdef",
            "https://api.example.com/hook?a=b&token=mysecretvalue99",
            "https://alice:hunter2@internal.host/path",
            "postgres://admin:hunter2@db.internal:5432/prod",
        ];

        for sample in samples {
            let redacted = redact_sensitive_tokens(sample);
            assert!(
                !redacted.contains("1234567890")
                    && !redacted.contains("supersecrettoken99")
                    && !redacted.contains("mysecretvalue99")
                    && !redacted.contains("hunter2")
                    && !redacted.contains("abcd1234")
                    && !redacted.contains("dXNlcjpwYXNz")
                    && !redacted.contains("AKIAIOSFODNN7EXAMPLE")
                    && !redacted.contains("11ABCDEF"),
                "failed to redact: {sample} -> {redacted}"
            );
        }
    }

    #[test]
    fn rejects_dot_ids_non_443_ports_backslashes_and_arbitrary_grokbot_routes() {
        let json = r#"{
            "schema_version": 1,
            "generated_at": 1766663100,
            "bots": [
                {
                    "id": "..",
                    "name": "Traversal",
                    "status": "idle",
                    "updated_at": 1766663000
                },
                {
                    "id": "safe1",
                    "name": "Safe1",
                    "status": "idle",
                    "updated_at": 1766663000,
                    "deep_link": "https://grok.com:443\\evil.com/"
                },
                {
                    "id": "safe2",
                    "name": "Safe2",
                    "status": "idle",
                    "updated_at": 1766663000,
                    "deep_link": "grokbot://admin/reset?all=1"
                }
            ]
        }"#;

        let snapshot =
            build_snapshot_from_json(json, 1_766_663_160, &RenderOptions::default()).unwrap();
        assert_eq!(snapshot.total_bots, 2);
        assert_eq!(snapshot.items[0].deep_link, "grokbot://app/v1/prompt?id=safe1");
        assert_eq!(snapshot.items[1].deep_link, "grokbot://app/v1/prompt?id=safe2");
    }

    #[test]
    fn lenient_parsing_keeps_valid_bots_and_handles_unknown_status_and_float_progress() {
        let json = r#"{
            "schema_version": 1,
            "generated_at": 1766663100,
            "bots": [
                {
                    "id": "good-bot",
                    "name": "Good",
                    "status": "working",
                    "summary": "Running",
                    "updated_at": 1766663040,
                    "progress": 300
                },
                {
                    "id": "float-bot",
                    "name": "Float",
                    "status": "future_state",
                    "summary": "New status",
                    "updated_at": 1766663000,
                    "progress": 50.6
                },
                {
                    "id": "bad id with spaces",
                    "name": "Bad",
                    "status": "idle",
                    "updated_at": 1766663000
                }
            ]
        }"#;

        let snapshot =
            build_snapshot_from_json(json, 1_766_663_160, &RenderOptions::default()).unwrap();
        assert_eq!(snapshot.total_bots, 2);
        assert_eq!(snapshot.items[0].id, "good-bot");
        assert_eq!(snapshot.items[0].progress, Some(100));
        assert_eq!(snapshot.items[1].id, "float-bot");
        assert_eq!(snapshot.items[1].status, BotStatus::Unknown);
        assert_eq!(snapshot.items[1].progress, Some(51));
    }

    #[test]
    fn format_relative_time_handles_extreme_timestamps_without_overflow() {
        assert_eq!(format_relative_time(i64::MIN, 1000), "hace 3558399705576mes");
        assert_eq!(format_relative_time(2000, 1000), "reloj desfasado");
    }

    #[test]
    fn rejects_untrusted_https_deep_link_and_allows_grok_host() {
        let json = r#"{
            "schema_version": 1,
            "generated_at": 1766663100,
            "bots": [
                {
                    "id": "phish",
                    "name": "Phish",
                    "status": "idle",
                    "updated_at": 1766663000,
                    "deep_link": "https://evil.example.com/login"
                },
                {
                    "id": "trusted",
                    "name": "Trusted",
                    "status": "idle",
                    "updated_at": 1766663000,
                    "deep_link": "https://grok.com/c/123"
                }
            ]
        }"#;

        let snapshot =
            build_snapshot_from_json(json, 1_766_663_160, &RenderOptions::default()).unwrap();
        let phish = snapshot.items.iter().find(|b| b.id == "phish").unwrap();
        let trusted = snapshot.items.iter().find(|b| b.id == "trusted").unwrap();
        assert_eq!(phish.deep_link, "grokbot://app/v1/prompt?id=phish");
        assert_eq!(trusted.deep_link, "https://grok.com/c/123");
    }

    #[test]
    fn writes_sibling_snapshot_files_without_temp_collisions() {
        let dir = tempdir().unwrap();
        let file_a = dir.path().join("latest.json");
        let file_b = dir.path().join("latest.bak");

        let snap = build_snapshot_from_json(SAMPLE_FEED, 1_766_663_160, &RenderOptions::default())
            .unwrap();
        cache::write_snapshot(&file_a, &snap).unwrap();
        cache::write_snapshot(&file_b, &snap).unwrap();

        assert_eq!(cache::read_snapshot(&file_a).unwrap().unwrap(), snap);
        assert_eq!(cache::read_snapshot(&file_b).unwrap().unwrap(), snap);
    }

    #[test]
    fn c_abi_builds_and_frees_snapshot_json() {
        let feed_c = CString::new(SAMPLE_FEED).unwrap();
        let ptr = unsafe {
            grok_widget_build_snapshot(feed_c.as_ptr(), 1_766_663_160, std::ptr::null())
        };
        assert!(!ptr.is_null());
        let output = unsafe { CStr::from_ptr(ptr) }.to_str().unwrap().to_string();
        unsafe { grok_widget_free_string(ptr) };

        let parsed: serde_json::Value = serde_json::from_str(&output).unwrap();
        assert_eq!(parsed["ok"], true);
        assert_eq!(parsed["snapshot"]["total_bots"], 6);
    }

    #[test]
    fn rejects_unsupported_schema_version_and_ms_timestamp() {
        let bad_schema = r#"{"schema_version": 99, "generated_at": 1766663100, "bots": []}"#;
        let err = build_snapshot_from_json(bad_schema, 1_766_663_160, &RenderOptions::default())
            .unwrap_err();
        assert!(matches!(err, CoreError::UnsupportedSchemaVersion(99)));

        let ms_ts = r#"{"schema_version": 1, "generated_at": 1766663100000, "bots": []}"#;
        let err2 =
            build_snapshot_from_json(ms_ts, 1_766_663_160, &RenderOptions::default()).unwrap_err();
        assert!(matches!(err2, CoreError::InvalidTimestamp(_)));
    }
}

use std::sync::LazyLock;

use regex::Regex;

use crate::model::{is_safe_deep_link, Bot, BotStatus, MAX_FUTURE_SKEW_SECS};

static RE_URL_CREDS: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"(?i)([a-z][a-z0-9+.-]*://)([^/\s@]+)@").expect("valid regex"));

static RE_AUTH_SCHEME: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r#"(?i)\b(Bearer|Basic)[\s:=]+["'`]?[^\s`'"\\,;()]+["'`]?"#).expect("valid regex")
});

static RE_PREFIX_SECRET: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(
        r"(?x)
        \b(?:
            sk-[A-Za-z0-9_-]{8,}
          | xai-[A-Za-z0-9_-]{8,}
          | ghp_[A-Za-z0-9]{12,}
          | gho_[A-Za-z0-9]{12,}
          | github_pat_[A-Za-z0-9_]{12,}
          | glpat-[A-Za-z0-9_-]{12,}
          | AIza[0-9A-Za-z_-]{12,}
          | AKIA[0-9A-Z]{16}
          | xox[baprs]-[A-Za-z0-9-]{10,}
          | eyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{6,}(?:\.[A-Za-z0-9_-]*)?
        )
        ",
    )
    .expect("valid regex")
});

static RE_KV_SECRET: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(
        r#"(?i)\b([A-Za-z0-9_.-]{0,32}(?:token|api[_-]?key|secret|password|passwd|pwd|auth)[A-Za-z0-9_.-]{0,32})["']?\s*([=:])\s*(?:"([^"\r\n]{4,})"|'([^'\r\n]{4,})'|([^\s&`'",;()]{4,}))"#,
    )
    .expect("valid regex")
});

/// Strips invisible zero-width characters, Unicode bidi overrides/isolates,
/// and non-newline control characters to prevent UI spoofing and redaction evasion.
pub fn strip_invisible_and_bidi(input: &str) -> String {
    input
        .chars()
        .filter(|&c| {
            let is_ctrl = c.is_control() && c != '\n' && c != '\r' && c != '\t';
            let is_invisible = matches!(
                c,
                '\u{200B}'..='\u{200F}'
                    | '\u{202A}'..='\u{202E}'
                    | '\u{2066}'..='\u{2069}'
                    | '\u{061C}'
                    | '\u{FEFF}'
            );
            !is_ctrl && !is_invisible
        })
        .collect()
}

/// Formats an epoch timestamp (seconds) into a concise Spanish relative string.
pub fn format_relative_time(timestamp_secs: i64, now_secs: i64) -> String {
    if timestamp_secs > now_secs.saturating_add(MAX_FUTURE_SKEW_SECS) {
        return "reloj desfasado".to_string();
    }

    let delta = now_secs.saturating_sub(timestamp_secs);
    if delta < 45 {
        return "ahora".to_string();
    }
    if delta < 3600 {
        let mins = delta / 60;
        return format!("hace {}m", mins.max(1));
    }
    if delta < 86_400 {
        let hours = delta / 3600;
        return format!("hace {}h", hours);
    }
    let days = delta / 86_400;
    if days < 30 {
        return format!("hace {}d", days);
    }
    let months = days / 30;
    format!("hace {}mes", months)
}

/// Redacts common secret-looking patterns across the full text (including quoted JSON/KV pairs,
/// multiline Bearer/Basic auth, backticks, query strings, and multi-scheme URL userinfo creds).
pub fn redact_sensitive_tokens(input: &str) -> String {
    let cleaned = strip_invisible_and_bidi(input);
    let step1 = RE_URL_CREDS.replace_all(&cleaned, "${1}[oculto]@");
    let step2 = RE_AUTH_SCHEME.replace_all(&step1, "${1} [oculto]");
    let step3 = RE_PREFIX_SECRET.replace_all(&step2, "[oculto]");
    let step4 = RE_KV_SECRET.replace_all(&step3, "${1}${2}[oculto]");
    step4.into_owned()
}

/// Sanitizes secrets across the whole input first, then truncates cleanly to at most
/// `max_lines` and `max_chars` Unicode scalar values, appending `…` when truncated.
pub fn truncate_text(input: &str, max_chars: usize, max_lines: usize) -> String {
    if max_chars == 0 || max_lines == 0 {
        return String::new();
    }

    let sanitized_all = redact_sensitive_tokens(input);

    let normalized_lines: Vec<String> = sanitized_all
        .lines()
        .map(|line| line.split_whitespace().collect::<Vec<_>>().join(" "))
        .filter(|line| !line.is_empty())
        .collect();

    if normalized_lines.is_empty() {
        return String::new();
    }

    let line_truncated = normalized_lines.len() > max_lines;
    let joined = normalized_lines
        .into_iter()
        .take(max_lines)
        .collect::<Vec<_>>()
        .join("\n");

    let char_count = joined.chars().count();
    if char_count <= max_chars && !line_truncated {
        return joined;
    }

    let budget = max_chars.saturating_sub(1);
    let mut out: String = joined.chars().take(budget).collect();
    if char_count > max_chars {
        if let Some(last_space) = out.rfind(|c: char| c == ' ' || c == '\n') {
            if last_space >= out.len() / 2 {
                out.truncate(last_space);
            }
        }
    }
    let out = out.trim_end().to_string();
    format!("{out}…")
}

pub fn default_emoji(status: BotStatus) -> &'static str {
    match status {
        BotStatus::Working => "⚡",
        BotStatus::AwaitingUser => "💬",
        BotStatus::Error => "⚠️",
        BotStatus::Idle => "💤",
        BotStatus::Done => "✅",
        BotStatus::Unknown => "🤖",
    }
}

pub fn resolve_deep_link(bot: &Bot) -> String {
    if let Some(ref link) = bot.deep_link {
        if is_safe_deep_link(link) {
            return link.trim().to_string();
        }
    }
    format!("grokbot://app/v1/prompt?id={}", bot.id)
}

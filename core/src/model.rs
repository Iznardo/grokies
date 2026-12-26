use serde::{Deserialize, Serialize};
use thiserror::Error;

pub const SUPPORTED_SCHEMA_VERSION: u32 = 1;
pub const DEFAULT_STALE_AFTER_SECS: i64 = 20 * 60;
pub const MAX_FUTURE_SKEW_SECS: i64 = 5 * 60;
pub const MAX_FEED_BYTES: usize = 256 * 1024;
pub const MAX_BOTS: usize = 100;

const ALLOWED_HTTPS_HOSTS: &[&str] = &[
    "x.ai",
    "www.x.ai",
    "grok.com",
    "www.grok.com",
    "x.com",
    "www.x.com",
];

#[derive(Debug, Error)]
pub enum CoreError {
    #[error("feed payload exceeds maximum allowed size ({MAX_FEED_BYTES} bytes)")]
    PayloadTooLarge,

    #[error("invalid feed JSON: {0}")]
    InvalidJson(#[from] serde_json::Error),

    #[error("unsupported schema_version: {0} (expected {SUPPORTED_SCHEMA_VERSION})")]
    UnsupportedSchemaVersion(u32),

    #[error("invalid feed timestamp: {0}")]
    InvalidTimestamp(i64),

    #[error("cache I/O error: {0}")]
    Io(#[from] std::io::Error),
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum BotStatus {
    Working,
    AwaitingUser,
    Error,
    Idle,
    Done,
    #[serde(other)]
    Unknown,
}

impl BotStatus {
    pub const fn priority(self) -> u8 {
        match self {
            BotStatus::Working => 0,
            BotStatus::AwaitingUser => 1,
            BotStatus::Error => 2,
            BotStatus::Idle => 3,
            BotStatus::Done => 4,
            BotStatus::Unknown => 5,
        }
    }

    pub const fn label_es(self) -> &'static str {
        match self {
            BotStatus::Working => "Trabajando",
            BotStatus::AwaitingUser => "Requiere acción",
            BotStatus::Error => "Error",
            BotStatus::Idle => "En espera",
            BotStatus::Done => "Completado",
            BotStatus::Unknown => "Desconocido",
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum AvatarShape {
    Triangle,
    Hexagon,
    Droplet,
    Diamond,
    Blob,
    Pill,
}

impl AvatarShape {
    pub const ALL: [AvatarShape; 6] = [
        AvatarShape::Triangle,
        AvatarShape::Hexagon,
        AvatarShape::Droplet,
        AvatarShape::Diamond,
        AvatarShape::Blob,
        AvatarShape::Pill,
    ];

    pub fn from_id(id: &str) -> Self {
        let hash = fnv1a(id.as_bytes());
        Self::ALL[(hash as usize) % Self::ALL.len()]
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum AvatarColor {
    Orange,
    Coral,
    Brown,
    Sky,
    Mint,
    Violet,
}

impl AvatarColor {
    pub const ALL: [AvatarColor; 6] = [
        AvatarColor::Orange,
        AvatarColor::Coral,
        AvatarColor::Brown,
        AvatarColor::Sky,
        AvatarColor::Mint,
        AvatarColor::Violet,
    ];

    pub fn from_id(id: &str) -> Self {
        let hash = fnv1a(id.as_bytes()).rotate_left(7);
        Self::ALL[(hash as usize) % Self::ALL.len()]
    }
}

fn fnv1a(bytes: &[u8]) -> u64 {
    let mut hash: u64 = 0xcbf29ce484222325;
    for &b in bytes {
        hash ^= u64::from(b);
        hash = hash.wrapping_mul(0x100000001b3);
    }
    hash
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Feed {
    pub schema_version: u32,
    pub generated_at: i64,
    #[serde(default)]
    pub source: Option<String>,
    #[serde(default)]
    pub bots: Vec<Bot>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Bot {
    pub id: String,
    pub name: String,
    #[serde(default)]
    pub emoji: Option<String>,
    #[serde(default)]
    pub avatar_shape: Option<AvatarShape>,
    #[serde(default)]
    pub avatar_color: Option<AvatarColor>,
    pub status: BotStatus,
    #[serde(default)]
    pub summary: String,
    pub updated_at: i64,
    #[serde(default)]
    pub progress: Option<u8>,
    #[serde(default)]
    pub deep_link: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default)]
pub struct RenderOptions {
    pub max_items: usize,
    pub max_name_chars: usize,
    pub max_summary_chars: usize,
    pub max_summary_lines: usize,
    pub stale_after_secs: i64,
    pub privacy_mode: bool,
}

impl Default for RenderOptions {
    fn default() -> Self {
        Self {
            max_items: 12,
            max_name_chars: 18,
            max_summary_chars: 140,
            max_summary_lines: 3,
            stale_after_secs: DEFAULT_STALE_AFTER_SECS,
            privacy_mode: false,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct StatusCounts {
    pub working: usize,
    pub awaiting_user: usize,
    pub error: usize,
    pub idle: usize,
    pub done: usize,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct WidgetBotItem {
    pub id: String,
    pub name: String,
    pub emoji: String,
    pub avatar_shape: AvatarShape,
    pub avatar_color: AvatarColor,
    pub status: BotStatus,
    pub status_label: String,
    pub summary: String,
    pub updated_at: i64,
    pub relative_time: String,
    pub progress: Option<u8>,
    pub deep_link: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct WidgetSnapshot {
    pub schema_version: u32,
    pub generated_at: i64,
    pub rendered_at: i64,
    pub updated_relative: String,
    pub is_stale: bool,
    pub total_bots: usize,
    pub hidden_bots: usize,
    pub counts: StatusCounts,
    pub items: Vec<WidgetBotItem>,
}

#[derive(Deserialize)]
struct RawFeed {
    schema_version: u32,
    generated_at: i64,
    #[serde(default)]
    source: Option<String>,
    #[serde(default)]
    bots: Vec<serde_json::Value>,
}

#[derive(Deserialize)]
struct LenientBot {
    id: String,
    name: String,
    #[serde(default)]
    emoji: Option<String>,
    #[serde(default)]
    avatar_shape: Option<serde_json::Value>,
    #[serde(default)]
    avatar_color: Option<serde_json::Value>,
    #[serde(default = "default_unknown_status")]
    status: BotStatus,
    #[serde(default)]
    summary: String,
    updated_at: i64,
    #[serde(default)]
    progress: Option<f64>,
    #[serde(default)]
    deep_link: Option<String>,
}

fn default_unknown_status() -> BotStatus {
    BotStatus::Unknown
}

pub fn is_valid_bot_id(id: &str) -> bool {
    let bytes = id.as_bytes();
    if bytes.is_empty() || bytes.len() > 64 {
        return false;
    }
    // First character must be ASCII alphanumeric (prevents "." and ".." path segments).
    if !bytes[0].is_ascii_alphanumeric() {
        return false;
    }
    bytes
        .iter()
        .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_' | b'.'))
}

impl Feed {
    /// Parses a feed JSON document leniently per bot with bounded memory usage.
    pub fn parse_and_validate(json: &str) -> Result<Self, CoreError> {
        if json.len() > MAX_FEED_BYTES {
            return Err(CoreError::PayloadTooLarge);
        }
        let raw: RawFeed = serde_json::from_str(json)?;
        if raw.schema_version != SUPPORTED_SCHEMA_VERSION {
            return Err(CoreError::UnsupportedSchemaVersion(raw.schema_version));
        }
        if raw.generated_at <= 0 || raw.generated_at > 4_102_444_800 {
            return Err(CoreError::InvalidTimestamp(raw.generated_at));
        }

        let cap = raw.bots.len().min(MAX_BOTS);
        let mut bots = Vec::with_capacity(cap);
        for value in raw.bots.into_iter().take(MAX_BOTS) {
            let Ok(candidate) = serde_json::from_value::<LenientBot>(value) else {
                continue;
            };
            if let Some(bot) = normalize_candidate_bot(candidate) {
                bots.push(bot);
            }
        }

        Ok(Feed {
            schema_version: raw.schema_version,
            generated_at: raw.generated_at,
            source: raw.source,
            bots,
        })
    }
}

fn normalize_candidate_bot(candidate: LenientBot) -> Option<Bot> {
    let id = candidate.id.trim().to_string();
    let name = candidate.name.trim().to_string();

    if !is_valid_bot_id(&id) || name.is_empty() {
        return None;
    }
    if candidate.updated_at <= 0 || candidate.updated_at > 4_102_444_800 {
        return None;
    }

    let progress = candidate.progress.and_then(|p| {
        if p.is_finite() {
            Some(p.round().clamp(0.0, 100.0) as u8)
        } else {
            None
        }
    });

    let deep_link = candidate
        .deep_link
        .and_then(|link| is_safe_deep_link(&link).then(|| link.trim().to_string()));

    let avatar_shape = candidate
        .avatar_shape
        .and_then(|v| serde_json::from_value::<AvatarShape>(v).ok());
    let avatar_color = candidate
        .avatar_color
        .and_then(|v| serde_json::from_value::<AvatarColor>(v).ok());

    Some(Bot {
        id,
        name,
        emoji: candidate.emoji,
        avatar_shape,
        avatar_color,
        status: candidate.status,
        summary: candidate.summary,
        updated_at: candidate.updated_at,
        progress,
        deep_link,
    })
}

pub fn is_unsafe_uri_char(c: char) -> bool {
    c.is_control()
        || c.is_whitespace()
        || c == '\\'
        || matches!(
            c,
            '\u{200B}'..='\u{200F}'
                | '\u{202A}'..='\u{202E}'
                | '\u{2066}'..='\u{2069}'
                | '\u{061C}'
                | '\u{FEFF}'
        )
}

pub fn is_safe_deep_link(link: &str) -> bool {
    let trimmed = link.trim();
    if trimmed.is_empty() || trimmed.len() > 256 || trimmed.chars().any(is_unsafe_uri_char) {
        return false;
    }
    if let Some(id) = trimmed.strip_prefix("grokbot://app/v1/prompt?id=") {
        return is_valid_bot_id(id);
    }
    if let Some(rest) = trimmed.strip_prefix("https://") {
        let authority = rest.split(['/', '?', '#']).next().unwrap_or("");
        if authority.is_empty() || authority.contains('@') {
            return false;
        }
        let host = match authority.split_once(':') {
            Some((h, port)) => {
                if port != "443" {
                    return false;
                }
                h
            }
            None => authority,
        };
        return ALLOWED_HTTPS_HOSTS.contains(&host.to_ascii_lowercase().as_str());
    }
    false
}

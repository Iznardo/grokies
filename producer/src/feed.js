const VALID_STATUSES = new Set(["working", "awaiting_user", "error", "idle", "done"]);
const VALID_AVATAR_SHAPES = new Set(["triangle", "hexagon", "droplet", "diamond", "blob", "pill"]);
const VALID_AVATAR_COLORS = new Set(["orange", "coral", "brown", "sky", "mint", "violet"]);
const SAFE_ID_RE = /^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$/;
const GROKBOT_DEEP_LINK_RE = /^grokbot:\/\/app\/v1\/prompt\?id=[A-Za-z0-9][A-Za-z0-9._-]{0,63}$/;
const ALLOWED_HTTPS_HOSTS = new Set(["x.ai", "www.x.ai", "grok.com", "www.grok.com", "x.com", "www.x.com"]);
const USER_ID_RE = /^[A-Za-z0-9][A-Za-z0-9._-]{2,47}$/;
const MAX_AVATAR_URL_LENGTH = 512;
const ALLOWED_AVATAR_HOSTS = new Set([
  "pbs.twimg.com",
  "x.ai",
  "grok.com",
  "x.com",
  "avatars.githubusercontent.com",
]);
const LOOPBACK_HOSTS = new Set(["127.0.0.1", "localhost", "[::1]"]);
const INVISIBLE_AND_CTRL_RE = /[\u0000-\u0008\u000B\u000C\u000E-\u001F\u007F-\u009F\u061C\u200B-\u200F\u202A-\u202E\u2066-\u2069\uFEFF]/g;
const UNSAFE_URI_CHARS_RE = /[\s\\\u0000-\u001F\u007F-\u009F\u061C\u200B-\u200F\u202A-\u202E\u2066-\u2069\uFEFF]/;

const graphemeSegmenter =
  typeof Intl !== "undefined" && Intl.Segmenter
    ? new Intl.Segmenter("und", { granularity: "grapheme" })
    : null;

function toWellFormedString(value) {
  if (typeof value !== "string") return "";
  return typeof value.toWellFormed === "function" ? value.toWellFormed() : value;
}

function stripInvisibleAndControls(str) {
  return toWellFormedString(str).replace(INVISIBLE_AND_CTRL_RE, "");
}

function truncateCodePoints(str, max) {
  return Array.from(toWellFormedString(str)).slice(0, max).join("");
}

function truncateEmoji(str, maxGraphemes = 2) {
  // Preserve U+200D (ZWJ) so composite emoji sequences stay intact.
  const clean = toWellFormedString(str)
    .replace(/[\u0000-\u001F\u007F-\u009F\u061C\u200B\u200C\u200E\u200F\u202A-\u202E\u2066-\u2069\uFEFF]/g, "")
    .trim();
  if (!clean) return "";
  if (graphemeSegmenter) {
    return Array.from(graphemeSegmenter.segment(clean), (s) => s.segment)
      .slice(0, maxGraphemes)
      .join("");
  }
  return Array.from(clean).slice(0, maxGraphemes).join("");
}

export function redactText(text) {
  let out = truncateCodePoints(stripInvisibleAndControls(text), 2048);
  out = out.replace(/([a-z][a-z0-9+.-]*:\/\/)([^/\s@]+)@/gi, "$1[oculto]@");
  out = out.replace(/\b(Bearer|Basic)[\s:=]+["'`]?[^\s`'"\\,;()]+["'`]?/gi, "$1 [oculto]");
  out = out.replace(
    /\b(?:sk-[A-Za-z0-9_-]{8,}|xai-[A-Za-z0-9_-]{8,}|ghp_[A-Za-z0-9]{12,}|gho_[A-Za-z0-9]{12,}|github_pat_[A-Za-z0-9_]{12,}|glpat-[A-Za-z0-9_-]{12,}|AIza[0-9A-Za-z_-]{12,}|AKIA[0-9A-Z]{16}|xox[baprs]-[A-Za-z0-9-]{10,}|eyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{6,}(?:\.[A-Za-z0-9_-]*)?)/g,
    "[oculto]",
  );
  out = out.replace(
    /\b([A-Za-z0-9_.-]{0,32}(?:token|api[_-]?key|secret|password|passwd|pwd|auth)[A-Za-z0-9_.-]{0,32})["']?\s*([=:])\s*(?:"([^"\r\n]{4,})"|'([^'\r\n]{4,})'|([^\s&`'",;()]{4,}))/gi,
    "$1$2[oculto]",
  );
  return truncateCodePoints(out.replace(/\s+/g, " ").trim(), 240);
}

export function sanitizeDeepLink(link) {
  if (typeof link !== "string") return null;
  const trimmed = toWellFormedString(link).trim();
  if (!trimmed || trimmed.length > 256 || UNSAFE_URI_CHARS_RE.test(trimmed)) return null;
  if (GROKBOT_DEEP_LINK_RE.test(trimmed)) return trimmed;
  if (/^https:\/\//i.test(trimmed)) {
    try {
      const parsed = new URL(trimmed);
      if (
        parsed.protocol === "https:" &&
        !parsed.username &&
        !parsed.password &&
        ALLOWED_HTTPS_HOSTS.has(parsed.host.toLowerCase()) &&
        parsed.href.length <= 256
      ) {
        return parsed.href;
      }
    } catch {
      return null;
    }
  }
  return null;
}

export function isSafeDeepLink(link) {
  return sanitizeDeepLink(link) !== null;
}

export function sanitizeAvatarUrl(value, selfOrigin = null) {
  if (typeof value !== "string") return null;
  const candidate = toWellFormedString(value).trim();
  if (candidate.length > MAX_AVATAR_URL_LENGTH || !/^https:\/\//i.test(candidate)) return null;
  if (UNSAFE_URI_CHARS_RE.test(candidate)) return null;
  let parsed;
  try {
    parsed = new URL(candidate);
  } catch {
    return null;
  }
  if (parsed.protocol !== "https:" || parsed.username || parsed.password) return null;
  if (!ALLOWED_AVATAR_HOSTS.has(parsed.host.toLowerCase()) && parsed.origin !== selfOrigin) return null;
  return parsed.href.length <= MAX_AVATAR_URL_LENGTH ? parsed.href : null;
}

export function resolveFeedUrl(baseUrl, userId) {
  if (userId === undefined) return baseUrl;
  if (typeof userId !== "string" || !USER_ID_RE.test(userId)) {
    throw new Error("Invalid --user (3..48 chars; starts with alphanumeric; allowed: A-Z, a-z, 0-9, ., _, -)");
  }
  if (!baseUrl) return baseUrl;

  let url;
  try {
    url = new URL(baseUrl);
  } catch {
    throw new Error("Invalid feed URL (expected https://<worker-host>)");
  }
  const existingUser = /\/v1\/u\/([^/]+)\/feed\/?$/.exec(url.pathname);
  if (existingUser) {
    if (existingUser[1] !== userId) {
      throw new Error(`Feed URL already targets user "${existingUser[1]}", not "${userId}"`);
    }
    return baseUrl;
  }
  const basePath = url.pathname.replace(/\/+$/, "").replace(/\/v1\/feed$/, "");
  url.pathname = `${basePath}/v1/u/${userId}/feed`;
  url.search = "";
  url.hash = "";
  return url.href;
}

export function normalizeBot(raw, nowSecs = Math.floor(Date.now() / 1000), selfOrigin = null) {
  if (!raw || typeof raw !== "object") {
    throw new Error("Bot entry must be an object");
  }

  const id = typeof raw.id === "string" ? raw.id.trim() : "";
  const name = truncateCodePoints(redactText(typeof raw.name === "string" ? raw.name.trim() : ""), 64);
  const status = raw.status;

  if (!SAFE_ID_RE.test(id)) {
    throw new Error(`Invalid bot id "${id}" (starts with alphanumeric; allowed: A-Z, a-z, 0-9, ., _, -)`);
  }
  if (!name) {
    throw new Error(`Invalid bot name for "${id}" (must be 1..64 chars)`);
  }
  if (!VALID_STATUSES.has(status)) {
    throw new Error(`Invalid status "${status}" for "${id}"`);
  }

  const updatedAt =
    Number.isSafeInteger(raw.updated_at) && raw.updated_at > 0 && raw.updated_at <= nowSecs + 300
      ? raw.updated_at
      : nowSecs;

  const bot = {
    id,
    name,
    status,
    summary: redactText(raw.summary ?? ""),
    updated_at: updatedAt,
  };

  const emoji = truncateEmoji(raw.emoji ?? "", 2);
  if (emoji) {
    bot.emoji = emoji;
  }
  if (typeof raw.avatar_shape === "string" && VALID_AVATAR_SHAPES.has(raw.avatar_shape)) {
    bot.avatar_shape = raw.avatar_shape;
  }
  if (typeof raw.avatar_color === "string" && VALID_AVATAR_COLORS.has(raw.avatar_color)) {
    bot.avatar_color = raw.avatar_color;
  }
  const avatarUrl = sanitizeAvatarUrl(raw.avatar_url, selfOrigin);
  if (avatarUrl) {
    bot.avatar_url = avatarUrl;
  }
  if (raw.progress !== undefined && raw.progress !== null && raw.progress !== "") {
    const num = Number(raw.progress);
    if (Number.isFinite(num)) {
      bot.progress = Math.max(0, Math.min(100, Math.round(num)));
    }
  }
  const safeDeepLink = sanitizeDeepLink(raw.deep_link);
  bot.deep_link = safeDeepLink || `grokbot://app/v1/prompt?id=${id}`;

  return bot;
}

export function buildFeedPayload({
  bots,
  source = "grokies-producer",
  nowSecs = Math.floor(Date.now() / 1000),
  selfOrigin = null,
}) {
  if (!Array.isArray(bots)) {
    throw new Error("bots must be an array");
  }
  if (bots.length > 50) {
    throw new Error("At most 50 bots are allowed per feed");
  }

  const deduped = new Map();
  for (const rawBot of bots) {
    const normalized = normalizeBot(rawBot, nowSecs, selfOrigin);
    deduped.set(normalized.id, normalized);
  }

  return {
    schema_version: 1,
    generated_at: nowSecs,
    source: truncateCodePoints(stripInvisibleAndControls(String(source)), 64),
    bots: Array.from(deduped.values()),
  };
}

export function upsertBotInState(state, botInput, nowSecs = Math.floor(Date.now() / 1000), selfOrigin = null) {
  const existing = Array.isArray(state?.bots) ? state.bots : [];
  const nextBot = normalizeBot(botInput, nowSecs, selfOrigin);
  const filtered = existing.filter((b) => b.id !== nextBot.id);
  return buildFeedPayload({
    bots: [...filtered, nextBot],
    source: state?.source || "grokies-producer",
    nowSecs,
    selfOrigin,
  });
}

export function removeBotFromState(state, botId, nowSecs = Math.floor(Date.now() / 1000), selfOrigin = null) {
  const existing = Array.isArray(state?.bots) ? state.bots : [];
  return buildFeedPayload({
    bots: existing.filter((b) => b.id !== botId),
    source: state?.source || "grokies-producer",
    nowSecs,
    selfOrigin,
  });
}

export function validateEndpointUrl(endpointUrl) {
  if (typeof endpointUrl !== "string" || !endpointUrl.trim()) {
    throw new Error("endpointUrl must use https:// (or http://localhost for local dev)");
  }
  let parsed;
  try {
    parsed = new URL(endpointUrl.trim());
  } catch {
    throw new Error("endpointUrl is not a valid URL");
  }
  if (parsed.username || parsed.password) {
    throw new Error("endpointUrl must not contain embedded credentials");
  }
  const isHttps = parsed.protocol === "https:";
  const isLoopbackHttp = parsed.protocol === "http:" && LOOPBACK_HOSTS.has(parsed.hostname.toLowerCase());
  if (!isHttps && !isLoopbackHttp) {
    throw new Error("endpointUrl must use https:// (or http://localhost for local dev)");
  }
  return parsed.href;
}

export async function publishFeed({
  endpointUrl,
  writeToken,
  payload,
  fetchImpl = fetch,
}) {
  const safeEndpoint = validateEndpointUrl(endpointUrl);
  if (!writeToken) {
    throw new Error("writeToken is required (set GROKIES_WRITE_TOKEN)");
  }

  const res = await fetchImpl(safeEndpoint, {
    method: "PUT",
    headers: {
      Authorization: `Bearer ${writeToken}`,
      "Content-Type": "application/json; charset=utf-8",
    },
    body: JSON.stringify(payload),
  });

  const text = await res.text();
  let body;
  try {
    body = JSON.parse(text);
  } catch {
    body = { raw: text };
  }

  if (!res.ok) {
    throw new Error(`Feed publish failed (${res.status}): ${body?.error || text}`);
  }

  return {
    status: res.status,
    etag: res.headers.get("etag"),
    body,
  };
}

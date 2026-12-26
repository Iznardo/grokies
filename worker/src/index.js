const FEED_KV_KEY = "feed:latest";
const USER_ID_RE = /^[A-Za-z0-9][A-Za-z0-9._-]{2,47}$/;
const USER_FEED_PATH_RE = /^\/v1\/u\/([^/]+)\/feed$/;
const SHA256_HEX_RE = /^[0-9a-f]{64}$/i;
const MAX_BODY_BYTES = 64 * 1024;
const MAX_FUTURE_SKEW_SECS = 5 * 60;
const VALID_STATUSES = new Set(["working", "awaiting_user", "error", "idle", "done"]);
const VALID_AVATAR_SHAPES = new Set(["triangle", "hexagon", "droplet", "diamond", "blob", "pill"]);
const VALID_AVATAR_COLORS = new Set(["orange", "coral", "brown", "sky", "mint", "violet"]);
const SAFE_ID_RE = /^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$/;
const GROKBOT_DEEP_LINK_RE = /^grokbot:\/\/app\/v1\/prompt\?id=[A-Za-z0-9][A-Za-z0-9._-]{0,63}$/;
const ALLOWED_HTTPS_HOSTS = new Set(["x.ai", "www.x.ai", "grok.com", "www.grok.com", "x.com", "www.x.com"]);
const MAX_AVATAR_URL_LENGTH = 512;
const ALLOWED_AVATAR_HOSTS = new Set([
  "pbs.twimg.com",
  "x.ai",
  "grok.com",
  "x.com",
  "avatars.githubusercontent.com",
]);

const INVISIBLE_AND_CTRL_RE = /[\u0000-\u0008\u000B\u000C\u000E-\u001F\u007F-\u009F\u061C\u200B-\u200F\u202A-\u202E\u2066-\u2069\uFEFF]/g;
const UNSAFE_URI_CHARS_RE = /[\s\\\u0000-\u001F\u007F-\u009F\u061C\u200B-\u200F\u202A-\u202E\u2066-\u2069\uFEFF]/;

const SECURITY_HEADERS = {
  "X-Content-Type-Options": "nosniff",
  "Referrer-Policy": "no-referrer",
};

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
  // Preserve U+200D (ZWJ) so composite emoji sequences (e.g. family emoji) stay intact.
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

export function redactSensitiveText(input) {
  // Cap before regex execution to avoid CPU amplification on large payloads.
  let out = truncateCodePoints(stripInvisibleAndControls(input), 2048);
  out = out.replace(/([a-z][a-z0-9+.-]*:\/\/)([^/\s@]+)@/gi, "$1[oculto]@");
  out = out.replace(/\b(Bearer|Basic)[\s:=]+["'`]?[^\s`'"\\,;()]+["'`]?/gi, "$1 [oculto]");
  out = out.replace(
    /\b(?:sk-[A-Za-z0-9_-]{8,}|xai-[A-Za-z0-9_-]{8,}|ghp_[A-Za-z0-9]{12,}|gho_[A-Za-z0-9]{12,}|github_pat_[A-Za-z0-9_]{12,}|glpat-[A-Za-z0-9_-]{12,}|AIza[0-9A-Za-z_-]{12,}|AKIA[0-9A-Z]{16}|xox[baprs]-[A-Za-z0-9-]{10,}|eyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{6,}(?:\.[A-Za-z0-9_-]*)?)/g,
    "[oculto]",
  );
  // Bounded quantifiers ({0,32}) prevent polynomial ReDoS in V8.
  out = out.replace(
    /\b([A-Za-z0-9_.-]{0,32}(?:token|api[_-]?key|secret|password|passwd|pwd|auth)[A-Za-z0-9_.-]{0,32})["']?\s*([=:])\s*(?:"([^"\r\n]{4,})"|'([^'\r\n]{4,})'|([^\s&`'",;()]{4,}))/gi,
    "$1$2[oculto]",
  );
  return out;
}

function jsonResponse(data, status = 200, extraHeaders = {}) {
  const noStore = status >= 400 ? { "Cache-Control": "no-store" } : {};
  return new Response(JSON.stringify(data), {
    status,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      ...SECURITY_HEADERS,
      ...noStore,
      ...extraHeaders,
    },
  });
}

async function sha256Bytes(value) {
  const bytes = new TextEncoder().encode(value);
  return new Uint8Array(await crypto.subtle.digest("SHA-256", bytes));
}

function constantTimeEqualBytes(a, b) {
  if (a.length !== b.length) return false;
  if (typeof crypto?.subtle?.timingSafeEqual === "function") {
    return crypto.subtle.timingSafeEqual(a, b);
  }
  let diff = 0;
  for (let i = 0; i < a.length; i += 1) {
    diff |= a[i] ^ b[i];
  }
  return diff === 0;
}

function hexToBytes(hex) {
  return Uint8Array.from(hex.match(/../g), (pair) => parseInt(pair, 16));
}

function getBearerToken(request) {
  const header = request.headers.get("Authorization") || "";
  const match = /^Bearer\s+(.+)$/i.exec(header.trim());
  return match ? match[1].trim() : "";
}

async function verifyToken(provided, expectedToken) {
  if (!provided || typeof expectedToken !== "string" || !expectedToken) return false;
  const [a, b] = await Promise.all([sha256Bytes(provided), sha256Bytes(expectedToken)]);
  return constantTimeEqualBytes(a, b);
}

async function verifyTokenHash(provided, expectedHashHex) {
  if (!provided || typeof expectedHashHex !== "string" || !SHA256_HEX_RE.test(expectedHashHex)) {
    return false;
  }
  return constantTimeEqualBytes(await sha256Bytes(provided), hexToBytes(expectedHashHex));
}

/**
 * Authorizes a request for "read" or "write". `userId` is null for the shared feed.
 * Per-user endpoints fail closed when `auth:u:<userId>` is missing unless
 * `env.ALLOW_GLOBAL_MULTIUSER_FALLBACK === "true"` is explicitly enabled.
 */
async function isAuthorized(request, env, userId, scope) {
  const provided = getBearerToken(request);
  if (!provided) return false;

  if (userId !== null) {
    const record = await env.GROK_FEED_KV.get(`auth:u:${userId}`);
    if (record !== null) {
      let hashes;
      try {
        hashes = JSON.parse(record);
      } catch {
        return false;
      }
      return verifyTokenHash(provided, scope === "read" ? hashes?.readHash : hashes?.writeHash);
    }
    if (env.ALLOW_GLOBAL_MULTIUSER_FALLBACK !== "true") {
      return false;
    }
  }

  return verifyToken(provided, scope === "read" ? env.READ_TOKEN : env.WRITE_TOKEN);
}

async function computeEtag(payload) {
  const digest = await sha256Bytes(payload);
  const hex = Array.from(digest)
    .slice(0, 12)
    .map((b) => b.toString(16).padStart(2, "0"))
    .join("");
  return `"${hex}"`;
}

function normalizeTag(tag) {
  return tag.trim().replace(/^W\//, "");
}

export function etagMatches(ifNoneMatchHeader, currentEtag) {
  if (!ifNoneMatchHeader) return false;
  const target = normalizeTag(currentEtag);
  return ifNoneMatchHeader
    .split(",")
    .map((part) => part.trim())
    .some((part) => part === "*" || normalizeTag(part) === target);
}

export function sanitizeDeepLink(link) {
  if (typeof link !== "string") return null;
  const trimmed = toWellFormedString(link).trim();
  if (!trimmed || trimmed.length > 256 || UNSAFE_URI_CHARS_RE.test(trimmed)) return null;
  if (GROKBOT_DEEP_LINK_RE.test(trimmed)) return trimmed;
  if (/^https:\/\//i.test(trimmed)) {
    try {
      const parsed = new URL(trimmed);
      // `parsed.host` omits :443 and retains non-default ports, rejecting non-443 ports.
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

function isValidEpochSecs(ts, nowSecs) {
  return Number.isSafeInteger(ts) && ts > 0 && ts <= nowSecs + MAX_FUTURE_SKEW_SECS;
}

async function readBodyLimited(request, maxBytes) {
  const clHeader = request.headers.get("Content-Length");
  if (clHeader !== null) {
    const parsedLength = Number(clHeader);
    if (Number.isFinite(parsedLength) && parsedLength > maxBytes) {
      return { tooLarge: true };
    }
  }

  if (!request.body) {
    const text = await request.text();
    if (new TextEncoder().encode(text).length > maxBytes) return { tooLarge: true };
    return { text };
  }

  const reader = request.body.getReader();
  const chunks = [];
  let total = 0;
  try {
    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      total += value.byteLength;
      if (total > maxBytes) {
        await reader.cancel();
        return { tooLarge: true };
      }
      chunks.push(value);
    }
  } finally {
    reader.releaseLock();
  }

  const merged = new Uint8Array(total);
  let offset = 0;
  for (const chunk of chunks) {
    merged.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return { text: new TextDecoder("utf-8").decode(merged) };
}

export function sanitizeFeed(raw, nowSecs = Math.floor(Date.now() / 1000), selfOrigin = null) {
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) {
    return { error: "Feed must be a JSON object" };
  }
  if (raw.schema_version !== 1) {
    return { error: "schema_version must be 1" };
  }
  if (!isValidEpochSecs(raw.generated_at, nowSecs)) {
    return { error: "generated_at must be a valid unix timestamp in seconds" };
  }
  if (!Array.isArray(raw.bots) || raw.bots.length > 50) {
    return { error: "bots must be an array of at most 50 entries" };
  }

  const deduped = new Map();
  for (let i = 0; i < raw.bots.length; i += 1) {
    const b = raw.bots[i];
    if (!b || typeof b !== "object") {
      return { error: `bots[${i}] must be an object` };
    }
    const id = typeof b.id === "string" ? b.id.trim() : "";
    const name = truncateCodePoints(redactSensitiveText(typeof b.name === "string" ? b.name.trim() : ""), 64);
    if (!SAFE_ID_RE.test(id)) {
      return { error: `bots[${i}].id is invalid` };
    }
    if (!name) {
      return { error: `bots[${i}].name must be 1..64 chars` };
    }
    if (!VALID_STATUSES.has(b.status)) {
      return { error: `bots[${i}].status is unsupported` };
    }
    if (!isValidEpochSecs(b.updated_at, nowSecs)) {
      return { error: `bots[${i}].updated_at must be a valid unix timestamp in seconds` };
    }

    const sanitizedBot = {
      id,
      name,
      status: b.status,
      summary: truncateCodePoints(redactSensitiveText(b.summary ?? ""), 240),
      updated_at: b.updated_at,
    };

    const emoji = truncateEmoji(b.emoji ?? "", 2);
    if (emoji) {
      sanitizedBot.emoji = emoji;
    }
    if (typeof b.avatar_shape === "string" && VALID_AVATAR_SHAPES.has(b.avatar_shape)) {
      sanitizedBot.avatar_shape = b.avatar_shape;
    }
    if (typeof b.avatar_color === "string" && VALID_AVATAR_COLORS.has(b.avatar_color)) {
      sanitizedBot.avatar_color = b.avatar_color;
    }
    const avatarUrl = sanitizeAvatarUrl(b.avatar_url, selfOrigin);
    if (avatarUrl) {
      sanitizedBot.avatar_url = avatarUrl;
    }
    if (typeof b.progress === "number" && Number.isFinite(b.progress)) {
      sanitizedBot.progress = Math.max(0, Math.min(100, Math.round(b.progress)));
    }
    const safeDeepLink = sanitizeDeepLink(b.deep_link);
    if (safeDeepLink) {
      sanitizedBot.deep_link = safeDeepLink;
    }

    deduped.set(id, sanitizedBot);
  }

  return {
    value: {
      schema_version: 1,
      generated_at: raw.generated_at,
      source:
        typeof raw.source === "string" && raw.source.trim()
          ? truncateCodePoints(stripInvisibleAndControls(raw.source.trim()), 64)
          : "grokies-worker",
      bots: Array.from(deduped.values()),
    },
  };
}

function storageUnavailable() {
  return jsonResponse({ error: "storage_unavailable" }, 503, { "Retry-After": "5" });
}

async function readFeed(request, env, kvKey) {
  let stored;
  try {
    stored = await env.GROK_FEED_KV.get(kvKey);
  } catch {
    return storageUnavailable();
  }

  if (!stored) {
    return jsonResponse({ error: "feed_not_initialized" }, 404);
  }

  const etag = await computeEtag(stored);
  if (etagMatches(request.headers.get("If-None-Match"), etag)) {
    return new Response(null, {
      status: 304,
      headers: {
        ETag: etag,
        "Cache-Control": "private, max-age=30",
        ...SECURITY_HEADERS,
      },
    });
  }

  return new Response(stored, {
    status: 200,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      ETag: etag,
      "Cache-Control": "private, max-age=30",
      ...SECURITY_HEADERS,
    },
  });
}

async function writeFeed(request, env, kvKey) {
  const bodyResult = await readBodyLimited(request, MAX_BODY_BYTES);
  if (bodyResult.tooLarge) {
    return jsonResponse({ error: "payload_too_large" }, 413);
  }

  let parsed;
  try {
    parsed = JSON.parse(bodyResult.text);
  } catch {
    return jsonResponse({ error: "invalid_json" }, 400);
  }

  const result = sanitizeFeed(parsed, undefined, new URL(request.url).origin);
  if (result.error) {
    return jsonResponse({ error: result.error }, 400);
  }

  const serialized = JSON.stringify(result.value);
  const etag = await computeEtag(serialized);

  try {
    const existing = await env.GROK_FEED_KV.get(kvKey);
    if (existing === serialized) {
      return jsonResponse(
        { ok: true, bots: result.value.bots.length, etag, unchanged: true },
        200,
        { ETag: etag },
      );
    }
    if (existing) {
      try {
        const prev = JSON.parse(existing);
        if (
          Number.isSafeInteger(prev?.generated_at) &&
          result.value.generated_at < prev.generated_at
        ) {
          return jsonResponse(
            { error: "stale_generated_at", current_generated_at: prev.generated_at },
            409,
          );
        }
      } catch {
        // Ignore malformed legacy entry and overwrite.
      }
    }
    await env.GROK_FEED_KV.put(kvKey, serialized);
  } catch {
    return storageUnavailable();
  }

  return jsonResponse(
    { ok: true, bots: result.value.bots.length, etag },
    200,
    { ETag: etag },
  );
}

async function handleFeed(request, env, userId) {
  const isRead = request.method === "GET";
  if (!isRead && request.method !== "PUT") {
    return jsonResponse({ error: "method_not_allowed" }, 405);
  }

  let authorized;
  try {
    authorized = await isAuthorized(request, env, userId, isRead ? "read" : "write");
  } catch {
    return storageUnavailable();
  }
  if (!authorized) {
    return jsonResponse({ error: "unauthorized" }, 401);
  }

  const kvKey = userId === null ? FEED_KV_KEY : `feed:u:${userId}`;
  return isRead ? readFeed(request, env, kvKey) : writeFeed(request, env, kvKey);
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);

    if (url.pathname === "/health" && request.method === "GET") {
      return jsonResponse({ ok: true, service: "grokies-feed-worker" });
    }

    if (url.pathname === "/v1/feed") {
      return handleFeed(request, env, null);
    }

    const userMatch = USER_FEED_PATH_RE.exec(url.pathname);
    if (userMatch) {
      if (!USER_ID_RE.test(userMatch[1])) {
        return jsonResponse({ error: "invalid_user_id" }, 400);
      }
      return handleFeed(request, env, userMatch[1]);
    }

    return jsonResponse({ error: "not_found" }, 404);
  },
};

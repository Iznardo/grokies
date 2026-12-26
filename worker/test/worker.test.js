import test from "node:test";
import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import worker, { sanitizeFeed } from "../src/index.js";

function createMemoryEnv({ failPut = false } = {}) {
  const store = new Map();
  let putCount = 0;
  return {
    READ_TOKEN: "read-secret-token",
    WRITE_TOKEN: "write-secret-token",
    getPutCount: () => putCount,
    GROK_FEED_KV: {
      async get(key) {
        return store.get(key) ?? null;
      },
      async put(key, value) {
        if (failPut) throw new Error("KV rate limit");
        putCount += 1;
        store.set(key, value);
      },
    },
  };
}

function validPayload(nowSecs = Math.floor(Date.now() / 1000)) {
  return {
    schema_version: 1,
    generated_at: nowSecs,
    source: "test-producer",
    bots: [
      {
        id: "grokie-1",
        name: "Market Pulse",
        emoji: "📈",
        status: "working",
        summary: "Resumiendo cierre europeo con Bearer secretvalue99",
        updated_at: nowSecs - 30,
        progress: 50,
        raw_prompt: "TOP SECRET PROMPT SHOULD BE STRIPPED",
        deep_link: "grokbot://app/v1/prompt?id=grokie-1",
      },
    ],
  };
}

test("GET /health returns ok", async () => {
  const env = createMemoryEnv();
  const res = await worker.fetch(new Request("https://feed.example.com/health"), env);
  assert.equal(res.status, 200);
  const body = await res.json();
  assert.equal(body.ok, true);
});

test("GET /v1/feed rejects missing or wrong token", async () => {
  const env = createMemoryEnv();
  const res = await worker.fetch(new Request("https://feed.example.com/v1/feed"), env);
  assert.equal(res.status, 401);
});

test("PUT strips raw_prompt, redacts secrets, skips duplicate PUTs, and supports weak/multiple ETags", async () => {
  const env = createMemoryEnv();
  const payload = validPayload();

  const putRes = await worker.fetch(
    new Request("https://feed.example.com/v1/feed", {
      method: "PUT",
      headers: {
        Authorization: "Bearer write-secret-token",
        "Content-Type": "application/json",
      },
      body: JSON.stringify(payload),
    }),
    env,
  );
  assert.equal(putRes.status, 200);
  const etag = putRes.headers.get("ETag");
  assert.ok(etag);
  assert.equal(env.getPutCount(), 1);

  // Duplicate unchanged PUT skips KV.put
  const dupRes = await worker.fetch(
    new Request("https://feed.example.com/v1/feed", {
      method: "PUT",
      headers: {
        Authorization: "Bearer write-secret-token",
        "Content-Type": "application/json",
      },
      body: JSON.stringify(payload),
    }),
    env,
  );
  assert.equal(dupRes.status, 200);
  assert.equal(env.getPutCount(), 1);

  const getRes = await worker.fetch(
    new Request("https://feed.example.com/v1/feed", {
      headers: { Authorization: "Bearer read-secret-token" },
    }),
    env,
  );
  assert.equal(getRes.status, 200);
  const body = await getRes.json();
  assert.equal(body.bots[0].raw_prompt, undefined);
  assert.ok(!body.bots[0].summary.includes("secretvalue99"));

  // Weak ETag & multi-ETag header should return 304
  const notModified = await worker.fetch(
    new Request("https://feed.example.com/v1/feed", {
      headers: {
        Authorization: "Bearer read-secret-token",
        "If-None-Match": `"other", W/${etag}`,
      },
    }),
    env,
  );
  assert.equal(notModified.status, 304);
});

test("PUT safely truncates surrogate-pair emoji at 240 chars and ZWJ emoji without lone surrogates", async () => {
  const env = createMemoryEnv();
  const payload = validPayload();
  payload.bots[0].summary = `${"a".repeat(239)}🚀🔥`;
  payload.bots[0].emoji = "a👨‍👩‍👧‍👦";

  const putRes = await worker.fetch(
    new Request("https://feed.example.com/v1/feed", {
      method: "PUT",
      headers: {
        Authorization: "Bearer write-secret-token",
        "Content-Type": "application/json",
      },
      body: JSON.stringify(payload),
    }),
    env,
  );
  assert.equal(putRes.status, 200);

  const getRes = await worker.fetch(
    new Request("https://feed.example.com/v1/feed", {
      headers: { Authorization: "Bearer read-secret-token" },
    }),
    env,
  );
  const text = await getRes.text();
  assert.ok(!/\\ud[89a-f][0-9a-f]{2}/i.test(text), "must not contain escaped lone surrogates");
  const parsed = JSON.parse(text);
  assert.equal(Array.from(parsed.bots[0].summary).length, 240);
  assert.equal(parsed.bots[0].emoji, "a👨‍👩‍👧‍👦");
});

test("PUT rejects millisecond timestamps, 1e300, older generated_at, oversized bodies, and handles KV 503", async () => {
  const env = createMemoryEnv();
  const now = Math.floor(Date.now() / 1000);

  // Millisecond timestamp rejected
  const msPayload = validPayload(now);
  msPayload.generated_at = now * 1000;
  const msRes = await worker.fetch(
    new Request("https://feed.example.com/v1/feed", {
      method: "PUT",
      headers: { Authorization: "Bearer write-secret-token" },
      body: JSON.stringify(msPayload),
    }),
    env,
  );
  assert.equal(msRes.status, 400);

  // Store newer feed then reject older generated_at with 409
  await worker.fetch(
    new Request("https://feed.example.com/v1/feed", {
      method: "PUT",
      headers: { Authorization: "Bearer write-secret-token" },
      body: JSON.stringify(validPayload(now)),
    }),
    env,
  );
  const olderRes = await worker.fetch(
    new Request("https://feed.example.com/v1/feed", {
      method: "PUT",
      headers: { Authorization: "Bearer write-secret-token" },
      body: JSON.stringify(validPayload(now - 60)),
    }),
    env,
  );
  assert.equal(olderRes.status, 409);

  // Oversized Content-Length rejected with 413
  const bigRes = await worker.fetch(
    new Request("https://feed.example.com/v1/feed", {
      method: "PUT",
      headers: {
        Authorization: "Bearer write-secret-token",
        "Content-Length": String(100 * 1024),
      },
      body: "x".repeat(70 * 1024),
    }),
    env,
  );
  assert.equal(bigRes.status, 413);

  // KV failure returns 503 with Retry-After
  const failingEnv = createMemoryEnv({ failPut: true });
  const kvErrRes = await worker.fetch(
    new Request("https://feed.example.com/v1/feed", {
      method: "PUT",
      headers: { Authorization: "Bearer write-secret-token" },
      body: JSON.stringify(validPayload(now)),
    }),
    failingEnv,
  );
  assert.equal(kvErrRes.status, 503);
  assert.ok(kvErrRes.headers.get("Retry-After"));
});

const ORIGIN = "https://feed.example.com";

function send(env, method, path, token, payload) {
  return worker.fetch(
    new Request(`${ORIGIN}${path}`, {
      method,
      headers: token ? { Authorization: `Bearer ${token}` } : {},
      body: payload ? JSON.stringify(payload) : undefined,
    }),
    env,
  );
}

function sha256Hex(value) {
  return createHash("sha256").update(value).digest("hex");
}

function setAuth(env, userId, record) {
  const value = typeof record === "string" ? record : JSON.stringify(record);
  return env.GROK_FEED_KV.put(`auth:u:${userId}`, value);
}

test("per-user feeds fail closed by default when auth record is absent, and isolate users when opted in", async () => {
  const closedEnv = createMemoryEnv();
  const alice = validPayload();
  alice.bots[0].name = "Alice bot";

  // Fail closed when auth:u:alice does not exist and ALLOW_GLOBAL_MULTIUSER_FALLBACK is not "true".
  assert.equal((await send(closedEnv, "PUT", "/v1/u/alice/feed", "write-secret-token", alice)).status, 401);
  assert.equal((await send(closedEnv, "GET", "/v1/u/alice/feed", "read-secret-token")).status, 401);

  const env = { ...createMemoryEnv(), ALLOW_GLOBAL_MULTIUSER_FALLBACK: "true" };
  assert.equal((await send(env, "PUT", "/v1/u/alice/feed", "write-secret-token", alice)).status, 200);
  assert.ok(await env.GROK_FEED_KV.get("feed:u:alice"));

  const res = await send(env, "GET", "/v1/u/alice/feed", "read-secret-token");
  assert.equal(res.status, 200);
  assert.ok(res.headers.get("ETag"));
  assert.equal((await res.json()).bots[0].name, "Alice bot");

  assert.equal((await send(env, "GET", "/v1/u/bob/feed", "read-secret-token")).status, 404);
  assert.equal((await send(env, "GET", "/v1/feed", "read-secret-token")).status, 404);
  assert.equal((await send(env, "GET", "/v1/u/alice/feed")).status, 401);
  assert.equal((await send(env, "PUT", "/v1/u/alice/feed", "read-secret-token", alice)).status, 401);
  assert.equal((await send(env, "DELETE", "/v1/u/alice/feed", "write-secret-token")).status, 405);
});

test("per-user token hashes override global tokens and are scoped by user and operation", async () => {
  const env = createMemoryEnv();
  await setAuth(env, "alice", { readHash: sha256Hex("alice-read"), writeHash: sha256Hex("alice-write").toUpperCase() });
  await setAuth(env, "bob", { readHash: sha256Hex("bob-read"), writeHash: sha256Hex("bob-write") });
  const path = "/v1/u/alice/feed";

  assert.equal((await send(env, "PUT", path, "alice-write", validPayload())).status, 200);
  assert.equal((await send(env, "GET", path, "alice-read")).status, 200);
  for (const token of ["alice-write", "bob-read", "read-secret-token", sha256Hex("alice-read")]) {
    assert.equal((await send(env, "GET", path, token)).status, 401, token);
  }
  for (const token of ["alice-read", "bob-write", "write-secret-token"]) {
    assert.equal((await send(env, "PUT", path, token, validPayload())).status, 401, token);
  }
  assert.equal((await send(env, "GET", "/v1/feed", "alice-read")).status, 401);
});

test("incomplete or malformed auth records deny access, and auth KV failures return 503", async () => {
  const env = createMemoryEnv();
  for (const record of ["", "{not json", "null", {}, { readHash: "" }, { readHash: "abc" }, { readHash: 1 }]) {
    await setAuth(env, "alice", record);
    assert.equal(
      (await send(env, "GET", "/v1/u/alice/feed", "read-secret-token")).status,
      401,
      JSON.stringify(record),
    );
  }

  env.GROK_FEED_KV.get = async () => {
    throw new Error("KV down");
  };
  const res = await send(env, "GET", "/v1/u/alice/feed", "read-secret-token");
  assert.equal(res.status, 503);
  assert.ok(res.headers.get("Retry-After"));
});

test("per-user endpoints validate userId", async () => {
  const env = { ...createMemoryEnv(), ALLOW_GLOBAL_MULTIUSER_FALLBACK: "true" };
  for (const id of ["ab", "..a", "a".repeat(49), "a%20b", "al%2Fice", "se%C3%B1or", "a:b:c"]) {
    assert.equal((await send(env, "GET", `/v1/u/${id}/feed`, "read-secret-token")).status, 400, id);
  }
  for (const id of ["abc", "a".repeat(48), "A.b_c-9"]) {
    assert.equal((await send(env, "GET", `/v1/u/${id}/feed`, "read-secret-token")).status, 404, id);
  }
  const nested = await send(env, "GET", "/v1/u/alice/extra/feed", "read-secret-token");
  assert.deepEqual(await nested.json(), { error: "not_found" });
});

test("sanitizeFeed keeps only allowed avatar_url values", () => {
  const clean = (avatarUrl, origin = ORIGIN) => {
    const payload = validPayload();
    payload.bots[0].avatar_url = avatarUrl;
    return sanitizeFeed(payload, undefined, origin).value.bots[0].avatar_url;
  };

  for (const host of ["pbs.twimg.com", "x.ai", "grok.com", "x.com", "avatars.githubusercontent.com", "feed.example.com"]) {
    assert.equal(clean(`https://${host}/a.png?s=64`), `https://${host}/a.png?s=64`);
  }
  assert.equal(clean("https://feed.example.com/a.png", null), undefined);

  const prefix = "https://x.ai/";
  assert.ok(clean(prefix + "a".repeat(512 - prefix.length)));
  for (const bad of [
    prefix + "a".repeat(513 - prefix.length),
    prefix + "é".repeat(200), // exceeds the limit once percent-encoded
    "http://x.ai/a.png",
    "https://evil.example/a.png",
    "https://x.ai.evil.example/a.png",
    "https://evil.example\\@x.ai/a.png",
    "https://user:pass@x.ai/a.png",
    "https://x.ai:8443/a.png",
    "https://x.ai/a\n.png",
    "https://x.ai/a\u0000.png",
    "https://",
    "data:image/png;base64,AAAA",
    "",
    42,
    null,
    undefined,
  ]) {
    assert.equal(clean(bad), undefined, String(bad));
  }
});

test("PUT accepts same-origin avatar_url and returns it on GET", async () => {
  const env = { ...createMemoryEnv(), ALLOW_GLOBAL_MULTIUSER_FALLBACK: "true" };
  const payload = validPayload();
  payload.bots[0].avatar_url = `${ORIGIN}/avatars/1.png`;
  assert.equal((await send(env, "PUT", "/v1/u/alice/feed", "write-secret-token", payload)).status, 200);
  const body = await (await send(env, "GET", "/v1/u/alice/feed", "read-secret-token")).json();
  assert.equal(body.bots[0].avatar_url, `${ORIGIN}/avatars/1.png`);
});

test("sanitizeFeed blocks quoted/Basic/bidi secret leaks, non-443 deep links, and deduplicates IDs", () => {
  const payload = validPayload();
  payload.bots[0].summary = 'Auth Basic dXNlcjpwYXNz {"api_key":"secret1234"} s\u200Bk-1234567890abcdef';
  payload.bots[0].deep_link = "https://grok.com:8443/phish";
  payload.bots.push({
    ...payload.bots[0],
    summary: "latest summary",
    deep_link: "grokbot://admin/reset",
  });

  const out = sanitizeFeed(payload, undefined, ORIGIN);
  assert.equal(out.value.bots.length, 1);
  assert.equal(out.value.bots[0].summary, "latest summary");
  assert.equal(out.value.bots[0].deep_link, undefined);

  const payload2 = validPayload();
  payload2.bots[0].summary = 'Auth Basic dXNlcjpwYXNz {"api_key":"secret1234"} s\u200Bk-1234567890abcdef';
  const out2 = sanitizeFeed(payload2, undefined, ORIGIN);
  const s = out2.value.bots[0].summary;
  assert.ok(!s.includes("dXNlcjpwYXNz") && !s.includes("secret1234") && !s.includes("1234567890"));
});

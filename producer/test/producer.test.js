import test from "node:test";
import assert from "node:assert/strict";
import http from "node:http";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { execFile } from "node:child_process";
import { fileURLToPath } from "node:url";
import {
  buildFeedPayload,
  publishFeed,
  normalizeBot,
  removeBotFromState,
  resolveFeedUrl,
  upsertBotInState,
} from "../src/feed.js";

test("upsertBotInState strips raw prompts and redacts secrets", () => {
  const state = upsertBotInState(
    { bots: [] },
    {
      id: "grokie-alpha",
      name: "Alpha",
      status: "working",
      summary: "Usando Bearer mysecrettoken99 y sk-1234567890abcdef",
      raw_prompt: "PRIVATE PROMPT",
      progress: 140,
    },
    1766663100,
  );

  assert.equal(state.schema_version, 1);
  assert.equal(state.bots.length, 1);
  assert.equal(state.bots[0].progress, 100);
  assert.equal(state.bots[0].raw_prompt, undefined);
  assert.ok(!state.bots[0].summary.includes("mysecrettoken99"));
  assert.ok(!state.bots[0].summary.includes("sk-1234567890abcdef"));
  assert.equal(state.bots[0].deep_link, "grokbot://app/v1/prompt?id=grokie-alpha");
});

test("removeBotFromState removes target bot cleanly", () => {
  const s1 = upsertBotInState(
    { bots: [] },
    { id: "a", name: "Bot A", status: "idle", summary: "ok" },
    1000,
  );
  const s2 = upsertBotInState(
    s1,
    { id: "b", name: "Bot B", status: "done", summary: "ok" },
    1001,
  );
  const s3 = removeBotFromState(s2, "a", 1002);
  assert.deepEqual(
    s3.bots.map((b) => b.id),
    ["b"],
  );
});

test("publishFeed sends authenticated PUT and returns ETag", async () => {
  let receivedAuth = "";
  let receivedBody = null;

  const server = http.createServer((req, res) => {
    receivedAuth = req.headers.authorization || "";
    const chunks = [];
    req.on("data", (c) => chunks.push(c));
    req.on("end", () => {
      receivedBody = JSON.parse(Buffer.concat(chunks).toString("utf8"));
      res.writeHead(200, { "Content-Type": "application/json", ETag: '"abc123"' });
      res.end(JSON.stringify({ ok: true, bots: receivedBody.bots.length }));
    });
  });

  await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
  const { port } = server.address();

  try {
    const payload = buildFeedPayload({
      bots: [{ id: "g1", name: "Watcher", status: "working", summary: "Running" }],
      nowSecs: 1766663100,
    });
    const result = await publishFeed({
      endpointUrl: `http://127.0.0.1:${port}/v1/feed`,
      writeToken: "write-token-123",
      payload,
    });
    assert.equal(receivedAuth, "Bearer write-token-123");
    assert.equal(receivedBody.bots.length, 1);
    assert.equal(result.etag, '"abc123"');
  } finally {
    server.close();
  }
});

const CLI_PATH = fileURLToPath(new URL("../src/cli.js", import.meta.url));

function runCli(args, env = {}) {
  const childEnv = { ...process.env, ...env };
  if (!env.GROKIES_FEED_URL) delete childEnv.GROKIES_FEED_URL;
  return new Promise((resolve) => {
    execFile(process.execPath, [CLI_PATH, ...args], { env: childEnv }, (err, stdout, stderr) => {
      resolve({ code: err ? err.code : 0, stdout, stderr });
    });
  });
}

function tempState(t) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "grokies-test-"));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  return path.join(dir, "state.json");
}

test("normalizeBot preserves allowed avatar_url and drops unsafe ones", () => {
  const clean = (avatarUrl, origin) =>
    normalizeBot({ id: "a", name: "A", status: "idle", avatar_url: avatarUrl }, 1000, origin).avatar_url;

  assert.equal(clean("https://pbs.twimg.com/p/a.png"), "https://pbs.twimg.com/p/a.png");
  assert.equal(clean("https://feed.example.com/a.png", "https://feed.example.com"), "https://feed.example.com/a.png");
  for (const bad of [
    "https://feed.example.com/a.png",
    "http://x.ai/a.png",
    "https://u:p@x.ai/a.png",
    "https://x.ai:8443/a.png",
    "https://x.ai/a\t.png",
    `https://x.ai/${"a".repeat(512)}`,
    true,
    undefined,
  ]) {
    assert.equal(clean(bad), undefined, String(bad));
  }
});

test("resolveFeedUrl builds per-user endpoints", () => {
  const expected = "https://w.example.com/v1/u/alice/feed";
  for (const base of [
    "https://w.example.com",
    "https://w.example.com/",
    "https://w.example.com/v1/feed",
    expected,
  ]) {
    assert.equal(resolveFeedUrl(base, "alice"), expected, base);
  }
  assert.equal(resolveFeedUrl("https://w.example.com/v1/feed", undefined), "https://w.example.com/v1/feed");
  assert.throws(() => resolveFeedUrl(expected, "bob"), /already targets/);
  assert.throws(() => resolveFeedUrl("w.example.com", "alice"), /Invalid feed URL/);
  for (const bad of ["ab", "a/b/c", "a".repeat(49), true]) {
    assert.throws(() => resolveFeedUrl("https://w.example.com", bad), /Invalid --user/);
  }
});

test("CLI set-bot --user --avatar-url publishes to the per-user endpoint", async (t) => {
  const state = tempState(t);
  const received = [];
  const server = http.createServer((req, res) => {
    const chunks = [];
    req.on("data", (c) => chunks.push(c));
    req.on("end", () => {
      received.push({ url: req.url, body: JSON.parse(Buffer.concat(chunks).toString("utf8")) });
      res.writeHead(200, { "Content-Type": "application/json" });
      res.end('{"ok":true}');
    });
  });
  await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
  t.after(() => server.close());

  const avatar = "https://avatars.githubusercontent.com/u/1?v=4";
  const result = await runCli(
    ["set-bot", "--state", state, "--id", "g1", "--name", "G1", "--status", "idle",
      "--avatar-url", avatar, "--user", "alice", "--push"],
    { GROKIES_FEED_URL: `http://127.0.0.1:${server.address().port}`, GROKIES_WRITE_TOKEN: "w" },
  );
  assert.equal(result.code, 0, result.stderr);
  assert.equal(received.length, 1);
  assert.equal(received[0].url, "/v1/u/alice/feed");
  assert.equal(received[0].body.bots[0].avatar_url, avatar);
  assert.equal(JSON.parse(fs.readFileSync(state, "utf8")).bots[0].avatar_url, avatar);
});

test("CLI rejects invalid --avatar-url and --user before writing state", async (t) => {
  const state = tempState(t);
  const base = ["set-bot", "--state", state, "--id", "g1", "--name", "G1", "--status", "idle"];
  for (const extra of [["--avatar-url", "https://evil.example/a.png"], ["--avatar-url"], ["--user", "a/b"], ["--user"]]) {
    const result = await runCli([...base, ...extra]);
    assert.equal(result.code, 1);
    assert.match(result.stderr, /Invalid --(avatar-url|user)/);
    assert.equal(fs.existsSync(state), false);
  }
});

test("publishFeed rejects http://localhost.evil.com cleartext bypass", async () => {
  const payload = buildFeedPayload({
    bots: [{ id: "g1", name: "Watcher", status: "working", summary: "Running" }],
    nowSecs: 1766663100,
  });
  for (const bad of [
    "http://localhost.evil.com/v1/feed",
    "http://127.0.0.1.nip.io/v1/feed",
    "http://localhost@evil.com/v1/feed",
  ]) {
    await assert.rejects(
      publishFeed({ endpointUrl: bad, writeToken: "write-token-123", payload }),
      /must use https|embedded credentials/,
    );
  }
});

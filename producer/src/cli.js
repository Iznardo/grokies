#!/usr/bin/env node
import crypto from "node:crypto";
import fs from "node:fs";
import path from "node:path";
import {
  buildFeedPayload,
  publishFeed,
  removeBotFromState,
  resolveFeedUrl,
  sanitizeAvatarUrl,
  upsertBotInState,
} from "./feed.js";

const FORBIDDEN_FLAG_KEYS = new Set(["__proto__", "prototype", "constructor"]);

function parseArgs(argv) {
  const [command, ...rest] = argv;
  const flags = Object.create(null);
  for (let i = 0; i < rest.length; i += 1) {
    const arg = rest[i];
    if (arg.startsWith("--")) {
      const key = arg.slice(2);
      if (!key || FORBIDDEN_FLAG_KEYS.has(key)) continue;
      const next = rest[i + 1];
      if (!next || next.startsWith("--")) {
        flags[key] = true;
      } else {
        flags[key] = next;
        i += 1;
      }
    }
  }
  return { command, flags };
}

function readJsonFile(filePath, fallback = null) {
  if (!fs.existsSync(filePath)) return fallback;
  return JSON.parse(fs.readFileSync(filePath, "utf8"));
}

function writeJsonAtomic(filePath, data) {
  const dir = path.dirname(filePath);
  fs.mkdirSync(dir, { recursive: true });
  const suffix = crypto.randomBytes(6).toString("hex");
  const tmp = `${filePath}.${process.pid}.${suffix}.tmp`;
  fs.writeFileSync(tmp, `${JSON.stringify(data, null, 2)}\n`, {
    encoding: "utf8",
    flag: "wx",
    mode: 0o600,
  });
  fs.renameSync(tmp, filePath);
}

function printHelp() {
  console.log(`grokies-feed — Publicador seguro del feed de Grokies hacia Cloudflare Worker

Uso:
  node src/cli.js push --file <ruta.json> [--url <https://...>] [--user <userId>] [--dry-run]
  node src/cli.js set-bot --state <state.json> --id <id> --name <nombre> --status <working|awaiting_user|error|idle|done> [--summary <texto>] [--emoji <e>] [--avatar-url <https://...>] [--progress <0-100>] [--url <https://...>] [--user <userId>] [--push] [--dry-run]
  node src/cli.js remove-bot --state <state.json> --id <id> [--url <https://...>] [--user <userId>] [--push] [--dry-run]
  node src/cli.js watch --file <ruta.json> [--url <https://...>] [--user <userId>] [--debounce-ms 1500] [--dry-run]

Opciones:
  --user <userId>      Publica en /v1/u/<userId>/feed a partir de la URL base del Worker
  --avatar-url <url>   Imagen https en pbs.twimg.com, x.ai, grok.com, x.com,
                       avatars.githubusercontent.com o el propio Worker (requiere --url o GROKIES_FEED_URL)

Variables de entorno:
  GROKIES_FEED_URL     Endpoint PUT /v1/feed del Cloudflare Worker, o su URL base si usas --user
  GROKIES_WRITE_TOKEN  Token Bearer de escritura (WRITE_TOKEN)
`);
}

function resolveEndpoint(flags) {
  return resolveFeedUrl(flags.url || process.env.GROKIES_FEED_URL, flags.user);
}

function originOf(endpointUrl) {
  return endpointUrl && URL.canParse(endpointUrl) ? new URL(endpointUrl).origin : null;
}

async function maybePublish(payload, flags, endpointUrl) {
  if (flags["dry-run"]) {
    console.log(JSON.stringify(payload, null, 2));
    return;
  }
  const writeToken = process.env.GROKIES_WRITE_TOKEN;
  const result = await publishFeed({ endpointUrl, writeToken, payload });
  console.log(`Publicado OK (${result.status}) bots=${payload.bots.length} etag=${result.etag || "-"}`);
}

async function main() {
  const { command, flags } = parseArgs(process.argv.slice(2));

  if (!command || command === "help" || flags.help) {
    printHelp();
    return;
  }

  const endpointUrl = resolveEndpoint(flags);
  const selfOrigin = originOf(endpointUrl);

  if (command === "push") {
    const filePath = flags.file;
    if (!filePath || filePath === true) throw new Error("Missing --file <path>");
    const raw = readJsonFile(filePath);
    if (!raw) throw new Error(`File not found: ${filePath}`);
    const payload = buildFeedPayload({
      bots: raw.bots ?? [],
      source: raw.source || "grokies-cli",
      selfOrigin,
    });
    await maybePublish(payload, flags, endpointUrl);
    return;
  }

  if (command === "set-bot") {
    const avatarUrl = flags["avatar-url"];
    if (avatarUrl !== undefined && !sanitizeAvatarUrl(avatarUrl, selfOrigin)) {
      throw new Error("Invalid --avatar-url (https:// on an allowed host, max 512 chars; see --help)");
    }
    const statePath = flags.state || ".grokies-state.json";
    const current = readJsonFile(statePath, { schema_version: 1, bots: [] });
    const updated = upsertBotInState(
      current,
      {
        id: flags.id,
        name: flags.name,
        status: flags.status,
        summary: flags.summary ?? "",
        emoji: flags.emoji,
        avatar_shape: flags["avatar-shape"],
        avatar_color: flags["avatar-color"],
        avatar_url: avatarUrl,
        progress: flags.progress,
        deep_link: flags["deep-link"],
      },
      undefined,
      selfOrigin,
    );
    writeJsonAtomic(statePath, updated);
    console.log(`Estado guardado en ${statePath} (${updated.bots.length} Grokies)`);
    if (flags.push || flags["dry-run"]) {
      await maybePublish(updated, flags, endpointUrl);
    }
    return;
  }

  if (command === "remove-bot") {
    const statePath = flags.state || ".grokies-state.json";
    if (!flags.id || flags.id === true) throw new Error("Missing --id <bot-id>");
    const current = readJsonFile(statePath, { schema_version: 1, bots: [] });
    const updated = removeBotFromState(current, flags.id, undefined, selfOrigin);
    writeJsonAtomic(statePath, updated);
    console.log(`Bot "${flags.id}" eliminado de ${statePath} (${updated.bots.length} restantes)`);
    if (flags.push || flags["dry-run"]) {
      await maybePublish(updated, flags, endpointUrl);
    }
    return;
  }

  if (command === "watch") {
    const filePath = flags.file;
    if (!filePath || filePath === true) throw new Error("Missing --file <path>");
    if (!fs.existsSync(filePath)) throw new Error(`File not found: ${filePath}`);
    const rawDebounce = Number(flags["debounce-ms"] ?? 1500);
    const debounceMs = Number.isFinite(rawDebounce) && rawDebounce >= 200 ? rawDebounce : 1500;
    let timer = null;

    const syncNow = async () => {
      try {
        const raw = readJsonFile(filePath);
        if (!raw) return;
        const payload = buildFeedPayload({
          bots: raw.bots ?? [],
          source: raw.source || "grokies-watch",
          selfOrigin,
        });
        await maybePublish(payload, flags, endpointUrl);
      } catch (err) {
        console.error(`[watch] error: ${err.message}`);
      }
    };

    await syncNow();
    console.log(`Observando cambios en ${filePath} (debounce ${debounceMs}ms)…`);
    fs.watch(filePath, () => {
      if (timer) clearTimeout(timer);
      timer = setTimeout(syncNow, debounceMs);
    });
    return;
  }

  throw new Error(`Unknown command: ${command}`);
}

main().catch((err) => {
  console.error(`Error: ${err.message}`);
  process.exitCode = 1;
});

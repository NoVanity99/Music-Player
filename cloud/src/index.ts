/**
 * Vanity Player account server: sign-in, likes, playlists, friends, messages, listen-together,
 * profile pictures and the owner's settings. The music itself is not here: it streams from the
 * owner's Mac (the Vanity Player app's music server), whose address is `musicServer` in config.json.
 *
 *   GET /config       owner settings (config.json): advanced transitions, admins, musicServer
 *   POST /music-server/announce   the owner's Mac saying where the music is (signed, see below)
 *   GET /avatar/:id   a profile picture, without the key
 *   /auth/*, /me/*, /users/*   accounts (see accounts.ts)
 *
 * Every other request must carry the access key in the `X-App-Key` header. The key is the Worker
 * secret APP_KEY (`wrangler secret put APP_KEY`). The R2 bucket only holds config.json and
 * profile pictures.
 */

import { accounts } from "./accounts";

export interface Env {
  MUSIC: R2Bucket;
  APP_KEY: string;
  /** Neon Postgres connection string for accounts (`wrangler secret put DATABASE_URL`). */
  DATABASE_URL?: string;
}

const KEY_HEADER = "X-App-Key";

const CORS: Record<string, string> = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, HEAD, POST, PUT, DELETE, OPTIONS",
  "Access-Control-Allow-Headers": `${KEY_HEADER}, Authorization, Content-Type`,
  "Access-Control-Max-Age": "86400",
};

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    if (request.method === "OPTIONS") return new Response(null, { status: 204, headers: CORS });

    // Profile pictures, without the key (the id is a random account id).
    const avatar = new URL(request.url).pathname.match(/^\/avatar\/([0-9a-f-]{36})$/);
    if (avatar && (request.method === "GET" || request.method === "HEAD")) {
      const object = await env.MUSIC.get(`avatars/${avatar[1]}`);
      if (!object) return json({ error: "not_found" }, 404);
      return new Response(request.method === "HEAD" ? null : object.body, {
        headers: { "Content-Type": object.httpMetadata?.contentType ?? "image/jpeg", "Cache-Control": "public, max-age=31536000, immutable", ...CORS },
      });
    }

    if (!env.APP_KEY) return json({ error: "server_not_configured", message: "APP_KEY secret is not set" }, 500);
    const given = request.headers.get(KEY_HEADER) ?? "";
    if (!(await sameKey(given, env.APP_KEY))) {
      return json({ error: "unauthorized", message: "Missing or wrong access key" }, 401);
    }

    const path = new URL(request.url).pathname.replace(/\/+$/, "") || "/";

    // Accounts (sign-in, likes, history, playlists) take POST/PUT/DELETE; the rest is read-only.
    try {
      const account = await accounts(request, env, path, (body, status) => json(body, status));
      if (account) return account;
    } catch (e) {
      console.error("accounts", e);
      return json({ error: "server_error", message: "The account service had a problem. Try again." }, 500);
    }
    if (path === "/music-server/announce" && request.method === "POST") return announce(request, env);
    if (request.method !== "GET" && request.method !== "HEAD") {
      return json({ error: "method_not_allowed" }, 405, { Allow: "GET, HEAD, OPTIONS" });
    }
    if (path === "/config") return config(env);

    return json({ error: "not_found" }, 404);
  },
} satisfies ExportedHandler<Env>;

/** Compares the keys' SHA-256 digests in constant time, so timing doesn't leak the key. */
async function sameKey(given: string, expected: string): Promise<boolean> {
  const enc = new TextEncoder();
  const [a, b] = await Promise.all([
    crypto.subtle.digest("SHA-256", enc.encode(given)),
    crypto.subtle.digest("SHA-256", enc.encode(expected)),
  ]);
  const x = new Uint8Array(a);
  const y = new Uint8Array(b);
  let diff = 0;
  for (let i = 0; i < x.length; i++) diff |= x[i] ^ y[i];
  return diff === 0;
}

function json(body: unknown, status = 200, extra: Record<string, string> = {}): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json; charset=utf-8", "Cache-Control": "no-store", ...CORS, ...extra },
  });
}

/**
 * Settings the owner changes without an app update (config.json in the bucket), such as which
 * albums play with advanced transitions.
 */
async function config(env: Env): Promise<Response> {
  const object = await env.MUSIC.get("config.json");
  if (!object) return json({});
  return new Response(object.body, { headers: { "Content-Type": "application/json; charset=utf-8", "Cache-Control": "private, no-cache", ...CORS } });
}

/**
 * Vanity Music Server on the owner's Mac reports where it can be reached: its internet address
 * (`url`, or this request's own address with `port`) and its home-network address (`lan`), every
 * few minutes. Each report is signed with the server's Ed25519 key. The first server to report
 * claims the place (its key is kept as `musicServerKey`); after that only reports signed with that
 * key are accepted. To move the music to another computer, delete `musicServerKey` from config.json.
 */
async function announce(request: Request, env: Env): Promise<Response> {
  let body: any;
  try {
    body = await request.json();
  } catch {
    return json({ error: "bad_request" }, 400);
  }
  const ts = Number(body?.ts);
  const port = Number.isInteger(body?.port) && body.port >= 1 && body.port <= 65535 ? body.port : null;
  const given = typeof body?.url === "string" ? body.url : "";
  const lan = typeof body?.lan === "string" ? body.lan : "";
  const key = typeof body?.key === "string" ? body.key : "";
  const sig = typeof body?.sig === "string" ? body.sig : "";
  if (!Number.isFinite(ts) || Math.abs(Date.now() - ts) > 10 * 60_000) return json({ error: "bad_request", message: "The computer's clock is off." }, 400);
  if (!key || !sig || port === null) return json({ error: "bad_request" }, 400);

  const message = new TextEncoder().encode(`${given}|${port}|${lan}|${Math.trunc(ts)}`);
  let valid = false;
  try {
    const raw = Uint8Array.from(atob(key), (c) => c.charCodeAt(0));
    const signature = Uint8Array.from(atob(sig), (c) => c.charCodeAt(0));
    const publicKey = await crypto.subtle.importKey("raw", raw, { name: "Ed25519" }, false, ["verify"]);
    valid = await crypto.subtle.verify({ name: "Ed25519" }, publicKey, signature, message);
  } catch {
    valid = false;
  }
  if (!valid) return json({ error: "unauthorized", message: "Bad signature." }, 401);

  const object = await env.MUSIC.get("config.json");
  let settings: Record<string, unknown> = {};
  try {
    settings = object ? await object.json() : {};
  } catch {
    return json({ error: "server_error", message: "config.json couldn't be read." }, 500);
  }
  if (settings.musicServerKey && settings.musicServerKey !== key) {
    return json({ error: "forbidden", message: "Another computer is the music server. Remove musicServerKey from config.json to move it here." }, 403);
  }

  const httpUrl = /^http:\/\/(\d{1,3}(\.\d{1,3}){3}|\[[0-9a-f:]+\]):\d{1,5}$/i;
  let url = given;
  if (!url) {
    const ip = request.headers.get("CF-Connecting-IP") ?? "";
    url = ip ? `http://${ip.includes(":") ? `[${ip}]` : ip}:${port}` : "";
  }
  if (!httpUrl.test(url)) return json({ error: "bad_request", message: "That isn't an address." }, 400);
  const home = httpUrl.test(lan) && /^http:\/\/(10\.|192\.168\.|172\.(1[6-9]|2\d|3[01])\.)/.test(lan) ? lan : "";

  const changed = settings.musicServer !== url || (settings.musicServerLan ?? "") !== home || settings.musicServerKey !== key;
  if (changed) {
    settings.musicServer = url;
    if (home) settings.musicServerLan = home;
    else delete settings.musicServerLan;
    settings.musicServerKey = key;
    await env.MUSIC.put("config.json", JSON.stringify(settings, null, 2), { httpMetadata: { contentType: "application/json" } });
  }
  return json({ ok: true, musicServer: url, musicServerLan: home });
}


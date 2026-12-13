/**
 * Vanity Player account server: sign-in, likes, playlists, friends, messages, listen-together,
 * profile pictures and the owner's settings. The music itself is not here: it streams from the
 * owner's Mac (the Vanity Player app's music server), whose address is `musicServer` in config.json.
 *
 *   GET /config       owner settings (config.json): advanced transitions, admins, musicServer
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

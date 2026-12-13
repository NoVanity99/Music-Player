#!/usr/bin/env node
/**
 * Checks a running account Worker: `BASE=https://... KEY=... npm test` (defaults to `npm run dev`
 * on localhost with the key from .dev.vars).
 */
const BASE = (process.env.BASE ?? "http://127.0.0.1:8787").replace(/\/+$/, "");
const KEY = process.env.KEY ?? "dev-key";
const auth = { "X-App-Key": KEY };
let failures = 0;

function check(name, ok, detail = "") {
  console.log(`${ok ? "PASS" : "FAIL"}  ${name}${detail ? `  (${detail})` : ""}`);
  if (!ok) failures++;
}
const get = (p, headers = {}, method = "GET") => fetch(BASE + p, { method, headers });

let r = await get("/config");
check("no key -> 401", r.status === 401, `status ${r.status}`);
r = await get("/config", { "X-App-Key": "wrong" });
check("wrong key -> 401", r.status === 401 && (await r.json()).error === "unauthorized");
r = await fetch(BASE + "/config", { method: "OPTIONS", headers: { Origin: "https://example.com", "Access-Control-Request-Headers": "x-app-key" } });
check("CORS preflight", r.status === 204 && r.headers.get("access-control-allow-origin") === "*" && /x-app-key/i.test(r.headers.get("access-control-allow-headers") ?? ""));
r = await get("/config", auth);
const config = await r.json();
check("/config -> 200 JSON", r.status === 200 && typeof config === "object", `musicServer: ${config.musicServer ?? "(not set)"}`);
for (const gone of ["/library", "/library/version", "/stream/0123456789abcdef0123456789abcdef", "/cover/0123456789abcdef0123456789abcdef"]) {
  r = await get(gone, auth);
  check(`${gone} is gone -> 404`, r.status === 404, `status ${r.status}`);
}
r = await fetch(BASE + "/config", { method: "POST", headers: auth });
check("POST /config -> 405", r.status === 405);
r = await fetch(BASE + "/music-server/announce", { method: "POST", headers: { ...auth, "Content-Type": "application/json" }, body: JSON.stringify({ port: 8787, ts: Date.now(), key: "eSmOYXK9Z8+wkaz8zgrFWE9P+O/GAqxK+/1p/f5Rxok=", sig: "AAAA" }) });
check("unsigned music server report -> 401", r.status === 401, `status ${r.status}`);

console.log(failures ? `\n${failures} check(s) failed` : "\nAll checks passed");
process.exit(failures ? 1 : 0);

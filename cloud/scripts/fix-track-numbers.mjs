#!/usr/bin/env node
/**
 * Gives every song on the same disc of an album its own track number in the cloud library
 * (library.json), without uploading anything. upload.mjs does the same on every run; this is for
 * fixing the library as it is.
 *
 *   node scripts/fix-track-numbers.mjs [--dry-run] [--local]
 *
 * Needs `npx wrangler login` (or CLOUDFLARE_API_TOKEN), like upload.mjs.
 */
import { spawn } from "node:child_process";
import { mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { uniqueTrackNumbers } from "./tracks.mjs";

const BUCKET = "vanity-music";
const CLOUD_DIR = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..");
const DRY = process.argv.includes("--dry-run");
const LOCAL = process.argv.includes("--local");
/** Same grouping as upload.mjs (and the app): album artist, else folder, else artist; then album. */
const albumKey = (s) =>
  `${((s.albumArtist || "").trim() || (s.path || "").split("/").slice(0, -1).join("/") || s.artist || "").toLowerCase()}|${(s.album || "").toLowerCase()}`;

function wrangler(args) {
  return new Promise((resolve) => {
    const bin = path.join(CLOUD_DIR, "node_modules", "wrangler", "bin", "wrangler.js");
    const child = spawn(process.execPath, [bin, ...args, LOCAL ? "--local" : "--remote"], { cwd: CLOUD_DIR, env: { ...process.env, WRANGLER_SEND_METRICS: "false" } });
    let out = "";
    child.stdout.on("data", (d) => (out += d));
    child.stderr.on("data", (d) => (out += d));
    child.on("close", (code) => resolve({ code, out }));
  });
}

const tmp = await mkdtemp(path.join(tmpdir(), "vanity-tracks-"));
try {
  const file = path.join(tmp, "library.json");
  const got = await wrangler(["r2", "object", "get", `${BUCKET}/library.json`, "--file", file]);
  if (got.code !== 0) throw new Error(`Couldn't read library.json:\n${got.out.trim().split("\n").slice(-6).join("\n")}`);
  const library = JSON.parse(await readFile(file, "utf8"));
  const changes = uniqueTrackNumbers(library.songs, albumKey);
  for (const c of changes) console.log(`  Track ${c.from} -> ${c.to}: ${c.song.artist} | ${c.song.album} | ${c.song.title}`);
  console.log(`${changes.length} song${changes.length === 1 ? "" : "s"} renumbered, of ${library.songs.length}.`);
  if (changes.length && !DRY) {
    library.updatedAt = new Date().toISOString();
    await writeFile(file, JSON.stringify(library));
    const put = await wrangler(["r2", "object", "put", `${BUCKET}/library.json`, "--file", file, "--content-type", "application/json"]);
    if (put.code !== 0) throw new Error(`Couldn't save library.json:\n${put.out.trim().split("\n").slice(-6).join("\n")}`);
    console.log("Saved. The apps show the new numbers the next time they refresh the cloud library.");
  } else if (DRY) console.log("Dry run: nothing saved.");
} finally {
  await rm(tmp, { recursive: true, force: true });
}

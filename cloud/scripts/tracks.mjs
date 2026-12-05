/**
 * No two songs on the same disc of an album share a track number. When they do, the first of them
 * by title keeps the number and each of the others gets the next number after it that nobody on
 * that disc uses. Songs on different discs may share numbers; songs with no number (0) are left
 * alone. The app applies the same rule (shared/.../data/TrackNumbers.kt), so both agree.
 *
 * `albumOf(song)` says which album a song belongs to (upload.mjs groups albums the way the app
 * does). Changes the songs in place and returns what it changed, for the log.
 */
export function uniqueTrackNumbers(songs, albumOf) {
  const byTitle = (a, b) => (a.title ?? "").localeCompare(b.title ?? "", undefined, { sensitivity: "base" }) || String(a.id).localeCompare(String(b.id));
  const groups = new Map();
  for (const s of songs) {
    if (!(s.track > 0)) continue;
    const key = `${albumOf(s)}|${s.disc || 1}`;
    groups.set(key, [...(groups.get(key) ?? []), s]);
  }
  const changes = [];
  for (const group of groups.values()) {
    if (group.length < 2) continue;
    const taken = new Set();
    const clashes = [];
    const byNumber = new Map();
    for (const s of group) byNumber.set(s.track, [...(byNumber.get(s.track) ?? []), s]);
    for (const number of [...byNumber.keys()].sort((a, b) => a - b)) {
      const [first, ...rest] = byNumber.get(number).sort(byTitle);
      taken.add(first.track);
      clashes.push(...rest);
    }
    clashes.sort((a, b) => a.track - b.track || byTitle(a, b));
    for (const s of clashes) {
      let next = s.track + 1;
      while (taken.has(next)) next++;
      taken.add(next);
      changes.push({ song: s, from: s.track, to: next });
      s.track = next;
    }
  }
  return changes;
}

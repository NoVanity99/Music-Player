# Vanity Player

A music player for your own music library, for **Android**, **Windows** and **macOS**, built from one Kotlin Multiplatform codebase:
Compose Multiplatform (Material 3) UI, Room database, Media3 playback on Android, FFmpeg (via
JavaCV) playback on desktop. No ads and no analytics. The only network access is checking GitHub
for updates and, with Discord Rich Presence on, uploading the playing song's own cover art (from the
file's tags or folder) to Litterbox, a temporary image host that deletes it after 72 hours, because
Discord can only show images from the web. Artist pages look up a short bio on English Wikipedia by artist name
(cached, and can be turned off in Settings).

## Install

- Windows: [VanityPlayer-Installer.exe](https://github.com/NoVanity99/Music-Player/releases/latest/download/VanityPlayer-Installer.exe)
- Android: [VanityPlayer-Installer.apk](https://github.com/NoVanity99/Music-Player/releases/latest/download/VanityPlayer-Installer.apk)

Both download and install the newest release; after that the player updates itself.

## Features

- Streaming-app style UI: Home, Search and Library, with pages tinted by the album art. Phones get
  bottom tabs and a mini player; wide windows (840 dp and up) get a sidebar, a player bar and a
  queue/lyrics side panel (1180 dp and up)
- Plays your own library only: songs are streamed from your music server (a Mac sharing a folder) and can be downloaded
  for offline play. The app doesn't scan the device for music and needs no storage permission
- Playlists, Liked Songs, Most Played, history, and sorting by title, artist, album, date added,
  duration or play count, plus a "Liked only" filter
- Collaborations: credits like "Drake & Future" or "A feat. B" link to each artist separately (or
  say the artist isn't in your library); band names like "Mumford & Sons" stay whole. Artist pages
  show a short Wikipedia bio and their albums, newest at the top, laid out as a discography (each
  album with its tracks), big cards, a grid or slim rows, plus "Popular with you", "Appears on" and
  an "In your library" stats card. Album pages end with "About this album" and "More by", and every
  song has a Song info page (details, your plays, the rest of its album)
- Your stats: time listened, plays, streak, a listening personality with an hour-of-day chart, and
  top artists, songs and albums for 7 days, 30 days or all time
- Made for you: daily mixes (Forgotten favorites, Deep cuts, Time machine, Never played)
- Desktop: a spectrum visualizer in the full-screen player and an always-on-top mini player (Ctrl+M)
- Shuffle, repeat, an Up Next queue with drag-to-reorder, a sleep timer that fades out, playback
  speed, crossfade between songs, and synced lyrics from `.lrc` files next to each song
- Equalizer on Android (system effect with presets)
- Android Auto: Home (mixes, Jump back in, top artists, Recently added), A–Z Albums and Artists,
  artist and album pages with Shuffle, Playlists, voice and typed search, a Like button, and picking
  a song plays the rest of its album or playlist after it
- Desktop: keyboard shortcuts (press `?` or F1 to list them), media keys that work even when the window
  isn't focused, right-click menus, hover states and scroll wheel support
- Discord Rich Presence on desktop ("Listening to" with song, artist, the file's own cover art and time left),
  with a toggle in Settings
- Self-updating from GitHub Releases, with signed and checksummed downloads (see [RELEASING.md](RELEASING.md))

## Music server

The music streams from a folder on the owner's Mac through **Vanity Music Server**, a small
background program that is separate from the player (`musicserver/`). Install
`VanityMusicServer-<version>-macOS-<AppleSilicon|Intel>.pkg` from the release once; there is
nothing to set up. It starts at login (a launchd agent), and:

- shares `~/Music` (or the folder named in `~/Library/Application Support/Vanity Music Server/folder.txt`)
  on port 8787, rescanning it every minute, with the same endpoints the cloud had (`/library`,
  `/library/version`, `/stream/:id`, `/cover/:id`, `/art/:id.jpg`);
- asks the home router to open the port (UPnP), with no tunnel, and keeps the Mac awake;
- reports its internet and home-network addresses to the account server every 5 minutes, signed
  with a key it makes on first run (the first server to report claims the place; delete
  `musicServerKey` from config.json to move it to another computer).

Every Vanity Player picks the address up from the account server by itself and uses the closest
way in: the same computer, then the home network, then the internet. If the router won't open the
port, forward TCP 8787 to the Mac once in the router's settings. Behind CGNAT the Mac can't be
reached from outside the home. The log is `~/Library/Logs/Vanity Music Server.log`.

Songs are identified by the SHA-256 of their file, exactly as before, so likes, playlists and
downloads keep working. Every release is an album. The first time an album turns up, its songs
keep the order of their tags; after that, a song added to it becomes track 1 and the rest move down
one, with no track number used twice. Each album's year is looked up on the web (MusicBrainz, then
Deezer) by artist and album name; when nothing is found, the oldest year in its songs' tags is used. A `vanity-library.json` (the old
cloud library.json) in the folder keeps the old dates, hand-fixed names and removed songs.

The Mac must be on and online for others to listen. Downloads keep playing
offline.

The account server's URL and access key are built into the apps from `cloud.serverUrl` and
`cloud.appKey` in `gradle.properties`; Vanity Music Server is built with the same key and checks it. That key is public
(it's in this repository and in every copy of the app). To change it:
`npx wrangler secret put APP_KEY`, update `gradle.properties`, and publish a release.

## Accounts

The app is used signed in. Each account has its own liked songs, playlists and play history (which
the stats and mixes are built from), stored in Neon Postgres and mirrored on the device; the song
library is shared. Accounts live on a small Cloudflare Worker (`cloud/`, `/auth/*`, `/me/*`), which alone holds the
database connection string (`npx wrangler secret put DATABASE_URL`). Passwords are stored as
salted PBKDF2 hashes and sessions as hashed tokens.

## Project layout

```
shared/       Common code: data layer, Room, ViewModels, the whole Compose UI, updater logic
app/          Android app: Media3 playback service, streaming, background downloads, equalizer, APK updates
desktopApp/   Windows/macOS app: FFmpeg audio engine, media keys, Discord, updates
musicserver/  Vanity Music Server: the background program on the owner's Mac that streams the music
cloud/        Account server: Cloudflare Worker (TypeScript) for sign-in, friends, messages and settings
updatecore/   Small JVM library for the downloads and Ed25519 signature checks (used by both apps)
branding/     App icon sources (SVG) and exports (PNG, ICO)
```

The version (`app.versionName`, `app.versionCode`) lives only in `gradle.properties`.

## Building

You need JDK 17 or newer. For Android you also need the Android SDK (platform 37): point
`local.properties` at it (`sdk.dir=/path/to/Android/sdk`) or set `ANDROID_HOME`.

| Target | Command | Output |
|---|---|---|
| Android APK | `./gradlew :app:assembleRelease` | `app/build/outputs/apk/release/app-release.apk` |
| Windows installers (run on Windows) | `gradlew.bat :desktopApp:packageReleaseExe :desktopApp:packageReleaseMsi` | `desktopApp/build/compose/binaries/main-release/{exe,msi}/` |
| Run the desktop app (any OS) | `./gradlew :desktopApp:run` | |
| Tests | `./gradlew :app:testDebugUnitTest :desktopApp:test :updatecore:test` | screenshots in `app/screenshots/`, `desktopApp/screenshots/` |

The Windows installers have to be built on Windows because jpackage can't cross-compile. The
`Build` workflow builds them on a Windows runner for every push, and the `Release` workflow publishes
them. See [RELEASING.md](RELEASING.md).

### Release signing (Android)

The release APK is signed when `keystore.properties` exists in the project root:

```
storeFile=keystore/musicplayer-release.jks
storePassword=...
keyAlias=musicplayer
keyPassword=...
```

`keystore.properties` and `keystore/` are gitignored. **Back them up.** Android only installs an
update over an existing install if it's signed with the same key. Without `keystore.properties`,
`assembleRelease` produces an unsigned APK, which Android won't install.

### Discord

The Discord application ID is set by `discord.clientId` in `gradle.properties` and passed to the
desktop app at build time. For the logo to show, upload an image named **`logo`** under the
application's *Rich Presence → Art Assets* in the Discord Developer Portal.

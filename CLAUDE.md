# Notes for Claude

## Always publish a release after a change

The owner wants every finished change shipped without being asked. After committing and pushing a
user-facing change (and running the tests):

1. Bump the patch version in `gradle.properties`: `app.versionName` (e.g. 1.3.1 → 1.3.2) and
   `app.versionCode` (+1).
2. Add `release-notes/<versionName>.md` with a short, user-facing "What's new" list.
3. Commit and push, then run the **Release** workflow (`release.yml`, `workflow_dispatch`) on the
   current branch. Pushing tags isn't possible from cloud sessions; the workflow creates the tag.
4. Check the run succeeded and the release has the APK, Setup.exe, MSI, the two macOS
   DMGs (Apple Silicon and Intel), the two Vanity Music Server pkgs, `latest.json` and `latest.json.sig`,
   then give the owner the release link.

See RELEASING.md for the details.

## Where the music lives

The music streams from a folder on the owner's Mac through Vanity Music Server (`musicserver/`), a
background program separate from the player, not from Cloudflare. The Cloudflare Worker in `cloud/` is only the account server (sign-in, friends,
messages, settings); its R2 bucket holds only `config.json` and profile pictures. Don't add music
storage or streaming back to Cloudflare.

## This project is separate from the Vanity launcher

Vanity Player (this repository) and the Vanity launcher (`NoVanity99/Vanity`) are separate
projects. Work here must never change anything in the launcher's repository, even when both are
attached to the session and a request sounds like it could be for either. Requests about
"the launcher", scanning launchers, Trending or Most hyped belong to the launcher's own sessions:
say so instead of acting on them.

## Albums only, newest songs on top

Everything in the library is an album: there are no EPs or Singles anywhere in the player, and
they must not come back (nor the old Custom albums and Unreleased songs rows). An artist page has one
"Albums" list, newest album at the top and oldest at the bottom.

Track numbers are set by Vanity Music Server (`musicserver/.../FolderLibrary.kt`, `number`) on
every scan. The first time an album turns up, its songs keep the order of their tags. After that, a
song added to the album becomes track 1 and every song already there moves down one. An album is
always numbered 1, 2, 3... with no number used twice. The order is saved in the server's index.

Album years come from the web: Vanity Music Server (`musicserver/.../AlbumYears.kt`) looks every album
up by artist and album name (MusicBrainz, then Deezer) and uses the year it finds for the whole
album. When nothing is found, the album gets the oldest year among its songs' tags.

Artist pages offer several album layouts (Discography, List, Grid, Compact). The default is
Discography: each album as a header with its numbered tracks under it, newest first. Every album
always shows on the artist page; there's no "Show all" button or separate albums page.
Albums can be sorted by year (newest first by default), alphabetically or by number of songs, and
the songs in an album by track number (default), alphabetically or by time; picking the chosen
option again flips its direction (`data/AlbumSorting.kt`).

## Android Auto

The Android app is an Android Auto media app: `PlaybackService` is a `MediaLibraryService` and
`playback/CarBrowser.kt` builds what the car shows: Home (Start listening, Made for you mixes, Jump
back in, Your top artists, Recently added), Albums and Artists in A–Z groups, artist pages (Shuffle,
Popular, Albums), album pages (Shuffle, numbered songs), Playlists, and search. The player screen has a
Like button (a custom session command in `PlaybackService`).
Artwork for Auto, the lock screen and Bluetooth goes through `CoverProvider` (content:// covers),
because other processes can't read the app's files or fetch covers with the access key.


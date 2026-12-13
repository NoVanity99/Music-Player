# Vanity Player account server

A Cloudflare Worker for everything except the music: sign-in, likes, plays, playlists, friends,
messages, listen-together, bug reports, profile pictures and the owner's settings. The music
streams from the owner's Mac (Settings → Music server in the Mac app), not from here.

| Endpoint | Does |
|---|---|
| `GET /config` | The owner's settings (`config.json` in R2): `advancedTransitions`, `admins`, `musicServer` |
| `GET /avatar/:id` | A profile picture (no key needed) |
| `/auth/*`, `/me/*`, `/users/*` | Accounts (see `src/accounts.ts`) |
| `POST /music-server/announce` | Vanity Music Server reporting its addresses (signed; the first server claims the place) |

Every request except `/avatar` needs the access key in the `X-App-Key` header (the Worker secret
`APP_KEY`). The R2 bucket `vanity-music` holds only `config.json` and `avatars/`.

## Setup

```sh
cd cloud
npm install
npx wrangler login
npx wrangler deploy
npx wrangler secret put APP_KEY         # the key built into the apps (cloud.appKey)
npx wrangler secret put DATABASE_URL    # Neon Postgres connection string; tables are made on first use
```

## Owner settings

`config.json` in the bucket is re-read every minute. Edit it with
`npx wrangler r2 object get/put vanity-music/config.json --file config.json --remote`:

```json
{
  "advancedTransitions": [{ "artist": "slayr", "album": "Gaia" }],
  "admins": ["JoedanMilluh"],
  "musicServer": "http://203.0.113.7:8787"
}
```

`musicServer`, `musicServerLan` and `musicServerKey` are written by Vanity Music Server on the owner's Mac. To move the music to another computer, delete `musicServerKey`.

## Developing and testing locally

```sh
echo "APP_KEY=dev-key" > .dev.vars
npm run dev                             # http://127.0.0.1:8787
npm test                                # endpoint checks; BASE=... KEY=... for a deployed Worker
```

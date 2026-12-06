# Schnitt community worker

One free Cloudflare Worker powers both halves of Schnitt's community:

- the preset shelf (`/api/index`, `/api/submit`, `/api/file/<id>`, `/api/admin/*`)
- the social community (`/api/auth/*`, `/api/community/*`, `/aviso`)

Data lives in the single `COMMUNITY_KV` namespace (`schnitt-community`).
Media larger than the KV blob limit (~20 MiB) needs the optional R2
binding below; with KV only, photos (8 MB) and small videos work today and
bigger video uploads return `file_too_large`.

## Deploy (free)

```sh
cd worker
npx wrangler login            # once, with the account that owns the worker
npx wrangler deploy
```

Live at `https://schnitt-community.darkest.workers.dev` — the app already
points there (`SchnittServices.WORKER`).

## Secrets & variables

```sh
npx wrangler secret put ADMIN_TOKEN     # preset moderation + aviso broadcasts (already set)
npx wrangler secret put GOOGLE_WEB_CLIENT_ID   # optional, see below
npx wrangler vars set ADMIN_EMAILS "you@example.com"   # staff accounts
```

- `ADMIN_TOKEN` — Bearer token for `/api/admin/*` (preset approve/reject)
  and `POST /api/community/admin/aviso` (announcements).
- `ADMIN_EMAILS` — comma-separated emails (the ones used to sign up in the
  app) that may post Official announcements and set verification badges.
- `GOOGLE_WEB_CLIENT_ID` — optional. Without it, "Continue with Google"
  answers `google_not_configured` and email accounts still work fully.
- `RESET_WEBHOOK` — optional URL that receives `{email, code}` for
  password resets (wire it to any mail service).

## Optional: bigger videos (R2, free 10 GB)

```toml
[[r2_buckets]]
binding = "MEDIA_R2"
bucket_name = "schnitt-community-media"
```

Create the bucket (`npx wrangler r2 bucket create schnitt-community-media`),
uncomment the block in `wrangler.toml`, redeploy. Media is then served
through `/api/community/media/<id>` → redirect to the same-host file route.

## Google sign-in setup (free, ~5 minutes)

1. Google Cloud console → APIs & Credentials → Create OAuth client ID:
   - **Web application** → copy the client ID into
     `SchnittServices.GOOGLE_WEB_CLIENT_ID` (app code) and the
     `GOOGLE_WEB_CLIENT_ID` worker secret above.
   - **Android** → package name = Schnitt's applicationId, SHA-1/SHA-256 =
     your release signing certificate fingerprints.
2. Rebuild the app. The worker verifies Google ID tokens itself
   (RS256 against Google's public certs; audience must match).

## Sending an announcement

Broadcast banner/popup shown on the Community tab (and Official posts in
the feed come from staff accounts, see `ADMIN_EMAILS`):

```sh
curl -X POST https://schnitt-community.darkest.workers.dev/api/community/admin/aviso \
  -H "Authorization: Bearer YOUR_ADMIN_TOKEN" -H "Content-Type: application/json" \
  -d '{"avisos":[{"id":"welcome-5262","texto":"Schnitt 5.26.2 is here!","nivel":"info","popup":true}]}'
```

Fields: `id`, `texto`/`text`, `nivel`/`level` (`info`|`atencao`|`problema`),
`popup` (bool), `link` (optional https URL), `traducoes` (optional
locale→text map). Max 3 items; users dismiss them in-app.

## Local test

```sh
npx wrangler dev --port 8787 --compatibility-date=2026-10-13 \
  --var ADMIN_TOKEN:testtoken --var ADMIN_EMAILS:boss@schnitt.test
```

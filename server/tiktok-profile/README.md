# Schnitt TikTok pipeline profile worker

Standalone Cloudflare Worker (separate from the Community worker) that keeps
the TikTok upload optimizer current as TikTok's constantly-changing
compression pipeline evolves.

## How it works

1. The app reads back what TikTok actually served after an upload (or via
   Check-a-video): lane (`original` vs `ladder`), gear, codec, dimensions,
   fps, **actual** bitrate derived from DataSize, duration, container traits
   (ftyp, moov position, fragmented, encoder tag), hash verification.
2. The app POSTs that anonymized readback to `/report` (no URLs, accounts,
   tokens, or device IDs — whitelisted fields only).
3. The worker aggregates the last 300 reports into a consensus profile:
   most-common Lavf encoder tag / ftyp brands, majority moov-first, top
   ladder rung, median ladder audio bitrate, original-lane sample count.
4. The app fetches `/profile` in the background and applies it in the
   optimizer (muxer encoder tag, ftyp major/compat brands), so when TikTok
   patches a lane, fresh reports shift the consensus for every install —
   no app update required. A built-in seed profile (measured from real
   delivered files) is served until real reports accumulate.
5. Emergency override: `POST /admin/profile` with header `x-admin-token`
   (secret `ADMIN_TOKEN`) forces profile fields instantly.

## Deploy

```bash
npm test                 # patcher + worker endpoint tests
npx wrangler kv namespace create TIKTOK_KV   # paste the id into wrangler.toml
npx wrangler secret put ADMIN_TOKEN          # optional, enables admin override
npx wrangler deploy
```

`POST /patch` defaults to the layout/flags stored in the profile (`moov-first`
with ftyp normalization and metadata stripping in the seed profile) and can be
overridden per request with `?layout=moov-last`. A failed patch returns `422`,
oversized bodies `413`, and the admin endpoint needs `x-admin-token`.

## Adaptive passthrough signal

Every `/report` is a readback of what TikTok actually served. `lane: "original"`
with `hashVerified: true` means TikTok served the uploaded bitstream back
byte-for-byte; `lane: "ladder"` means it re-encoded. The worker aggregates the
last 300 reports into:

- `passthrough.samples` / `verified` / `confidence` — share of readbacks that
  were hash-verified originals (0..1).
- `passthrough.survived` / `advice.survived` / `advice.survivesRate` — count
  and rate of readbacks that came back byte-identical originals
  (`lane: "original"` AND `hashVerified: true`). `survivesRate` is the share of
  all reports, so it doubles as the observable outcome rate of the whole
  pipeline.
- `advice` — `method`, `layout`, ftyp/metadata flags, `passthroughConfidence`,
  `preferPassthrough` (on at ≥ 0.5), `maxFps` 120, `maxLongEdge` 2160,
  `safeAspects` (observed passthrough shapes), `riskyAspects` (ladder-only
  shapes), and `ladder540p30` when the top ladder is 540p/30.

The seed profile carries a 0.75 baseline until real reports arrive. Clients
should treat `advice` as the current pipeline recommendation: patch and attempt
passthrough while confidence holds, and prefer a high-bitrate source transcode
plus post-upload verification when it falls. The patch itself is container-only
(video/audio samples are copied, never re-encoded), so a verified passthrough
means the uploaded file is intact; a ladder result is TikTok recompressing it.

## What this does and does not guarantee

TikTok re-encodes almost every upload and serves renditions often far below
the export (measured 2026-12-13: 14/16 ordinary web posts at 540p, 0.3–1.8
Mbps). Passthrough is empirical: it depends on uploading the patched file
through TikTok Web/desktop or an official API posting path (the app uses
Zernio), without trimming/cropping or adding a TikTok sound/edit inside
TikTok, and on TikTok's current ingest quirks. The Upload HD toggle raises the
served ceiling but does not by itself prevent re-encoding. Nothing here can
guarantee pass-through forever; the check/report loop exists so a change in
TikTok's pipeline shows up as falling confidence and can be handled.

Then set `TIKTOK_PROFILE_BASE` in
`shared/kotlin/app/absentmotion/ui/home/TikTokUploadScreen.kt` to the
printed `https://schnitt-tiktok-profile.<subdomain>.workers.dev` URL.

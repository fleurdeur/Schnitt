// Schnitt TikTok pipeline profile worker (standalone, separate from the
// Community worker so profile traffic never touches community storage).
//
// TikTok constantly changes its encode ladder and container traits. Instead
// of hard-coding one vintage of traits into the app, clients report
// anonymized readbacks of what TikTok actually served (lane, gear, codec,
// actual bitrate from DataSize, container traits, encoder tag), this worker
// aggregates a consensus profile, and the app's optimizer applies it
// (muxer encoder tag, ftyp brands, ladder info). When TikTok patches a
// lane, fresh reports shift the consensus automatically — no app release
// needed. An admin override endpoint can also force a profile instantly.
//
// Endpoints:
//   GET  /health          -> { ok, samples }
//   GET  /profile         -> aggregated profile JSON (cached 5 min)
//   POST /report          -> submit one anonymized readback (JSON, <=8 KB)
//   POST /admin/profile   -> set manual override (x-admin-token header)
//   DELETE /admin/profile -> clear override
//
// Report fields (all optional except lane/gear/codec evidence):
//   lane ("original"|"ladder"), definition, codec, gear, width, height,
//   fps, kbps (actual average), durationSec, gopSeconds, moovFirst,
//   fragmented, hasFree, hasBtrt, ftypMajor, ftypCompatStr, encoderTag,
//   hashVerified, audioKbps, urlKey, vqScore, volumeLoudness, source.
// No URLs, accounts, tokens, or device identifiers are accepted or stored.

const SEED_PROFILE = {
  version: 1,
  source: "seed",
  samples: 4,
  updatedAt: 0,
  encoderTag: "Lavf58.76.100",
  ftypMajor: "isom",
  ftypCompat: ["isom", "iso2", "avc1", "mp41"],
  moovFirst: true,
  hasFree: true,
  noBtrt: true,
  originalLane: { observed: true, samples: 3 },
  ladderTop: { gear: "adapt_lower_720_1", codec: "hevc", width: 1280, height: 720, actualKbps: 461 },
  audioKbps: 65,
  notes: [
    "Measured from delivered TikTok files: transcoded items carry Lavf58.76.100; short uploads may pass through untouched (original lane).",
    "Declared Bitrate on HEVC rungs is an encoder cap, not the average; use DataSize-derived actuals.",
  ],
};

const REPORTS_KEY = "reports:v1";
const PROFILE_KEY = "profile:current:v1";
const OVERRIDE_KEY = "profile:override:v1";
const MAX_REPORTS = 300;
const MAX_BODY = 8192;

function jsonResponse(obj, status = 200, extraHeaders = {}) {
  return new Response(JSON.stringify(obj), {
    status,
    headers: { "content-type": "application/json", "cache-control": "no-store", ...extraHeaders },
  });
}

function clampNum(v, min, max, fallback = 0) {
  const n = typeof v === "number" && Number.isFinite(v) ? v : fallback;
  return Math.min(max, Math.max(min, n));
}

function cleanStr(v, maxLen) {
  return typeof v === "string" ? v.trim().slice(0, maxLen) : "";
}

function sanitizeReport(r) {
  if (!r || typeof r !== "object") return null;
  const lane = r.lane === "original" || r.lane === "ladder" ? r.lane : "";
  const gear = cleanStr(r.gear, 48);
  const codec = cleanStr(r.codec, 16);
  if (!lane && !gear && !codec) return null;
  return {
    lane: lane || (gear ? "ladder" : "original"),
    definition: cleanStr(r.definition, 16),
    codec,
    gear,
    width: Math.round(clampNum(r.width, 0, 16384)),
    height: Math.round(clampNum(r.height, 0, 16384)),
    fps: clampNum(r.fps, 0, 240),
    kbps: Math.round(clampNum(r.kbps, 0, 200000)),
    durationSec: clampNum(r.durationSec, 0, 86400),
    gopSeconds: clampNum(r.gopSeconds, 0, 60),
    moovFirst: r.moovFirst === true,
    fragmented: r.fragmented === true,
    hasFree: r.hasFree === true,
    hasBtrt: r.hasBtrt === true,
    ftypMajor: cleanStr(r.ftypMajor, 8),
    ftypCompatStr: cleanStr(r.ftypCompatStr, 64),
    encoderTag: cleanStr(r.encoderTag, 64),
    hashVerified: r.hashVerified === true,
    audioKbps: Math.round(clampNum(r.audioKbps, 0, 512)),
    urlKey: cleanStr(r.urlKey, 160),
    vqScore: cleanStr(r.vqScore, 16),
    volumeLoudness: clampNum(r.volumeLoudness, -70, 10),
    source: cleanStr(r.source, 16) || "check",
    at: Date.now(),
  };
}

function modeOf(values) {
  const counts = new Map();
  for (const v of values) {
    if (v === "" || v == null) continue;
    counts.set(v, (counts.get(v) || 0) + 1);
  }
  let best = null;
  let bestCount = 0;
  for (const [v, c] of counts) {
    if (c > bestCount) { best = v; bestCount = c; }
  }
  return best;
}

function median(nums) {
  const sorted = nums.filter((n) => n > 0).sort((a, b) => a - b);
  if (!sorted.length) return 0;
  return sorted[Math.floor(sorted.length / 2)];
}

function aggregate(reports) {
  const originals = reports.filter((r) => r.lane === "original");
  const ladder = reports.filter((r) => r.lane === "ladder");
  const lavfTags = reports.map((r) => r.encoderTag).filter((t) => t.startsWith("Lavf"));
  const ftypMajors = reports.map((r) => r.ftypMajor);
  const compatStr = modeOf(reports.map((r) => r.ftypCompatStr));
  const moovCount = reports.filter((r) => r.moovFirst).length;
  const freeCount = reports.filter((r) => r.hasFree).length;
  const btrtCount = reports.filter((r) => r.hasBtrt).length;
  const topGear = modeOf(ladder.map((r) => r.gear));
  const topRows = topGear ? ladder.filter((r) => r.gear === topGear) : [];
  const topRow = topRows[0] || null;
  const profile = {
    version: 1,
    source: "community",
    samples: reports.length,
    updatedAt: Date.now(),
    encoderTag: modeOf(lavfTags) || SEED_PROFILE.encoderTag,
    ftypMajor: modeOf(ftypMajors) || SEED_PROFILE.ftypMajor,
    ftypCompat: compatStr ? compatStr.split(/\s+/).filter(Boolean).slice(0, 6) : SEED_PROFILE.ftypCompat,
    moovFirst: reports.length ? moovCount * 2 >= reports.length : SEED_PROFILE.moovFirst,
    hasFree: reports.length ? freeCount * 2 >= reports.length : SEED_PROFILE.hasFree,
    noBtrt: reports.length ? btrtCount * 2 < reports.length : SEED_PROFILE.noBtrt,
    originalLane: { observed: originals.length > 0, samples: originals.length },
    ladderTop: topRow
      ? {
          gear: topRow.gear,
          codec: topRow.codec,
          width: topRow.width,
          height: topRow.height,
          actualKbps: median(topRows.map((r) => r.kbps)) || topRow.kbps,
        }
      : SEED_PROFILE.ladderTop,
    audioKbps: median(ladder.map((r) => r.audioKbps)) || SEED_PROFILE.audioKbps,
    notes: SEED_PROFILE.notes,
  };
  return profile;
}

async function getJson(env, key, fallback) {
  try {
    const raw = await env.TIKTOK_KV.get(key);
    return raw ? JSON.parse(raw) : fallback;
  } catch {
    return fallback;
  }
}

async function currentProfile(env) {
  const override = await getJson(env, OVERRIDE_KEY, null);
  const current = await getJson(env, PROFILE_KEY, null);
  const base = current || SEED_PROFILE;
  if (override) return { ...base, ...override, source: "override" };
  return base;
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    const path = url.pathname.replace(/\/+$/, "") || "/";

    if (path === "/health" && request.method === "GET") {
      const reports = await getJson(env, REPORTS_KEY, []);
      return jsonResponse({ ok: true, samples: Array.isArray(reports) ? reports.length : 0 });
    }

    if (path === "/profile" && request.method === "GET") {
      const profile = await currentProfile(env);
      return jsonResponse(profile, 200, { "cache-control": "public, max-age=300" });
    }

    if (path === "/report" && request.method === "POST") {
      const length = Number(request.headers.get("content-length") || 0);
      if (length > MAX_BODY) return jsonResponse({ error: "too_large" }, 413);
      let body;
      try {
        body = JSON.parse(await request.text());
      } catch {
        return jsonResponse({ error: "invalid_json" }, 400);
      }
      const report = sanitizeReport(body);
      if (!report) return jsonResponse({ error: "invalid_report" }, 400);
      const stored = await getJson(env, REPORTS_KEY, []);
      const reports = (Array.isArray(stored) ? stored : []).concat(report).slice(-MAX_REPORTS);
      await env.TIKTOK_KV.put(REPORTS_KEY, JSON.stringify(reports));
      await env.TIKTOK_KV.put(PROFILE_KEY, JSON.stringify(aggregate(reports)));
      return jsonResponse({ ok: true, samples: reports.length });
    }

    if (path === "/admin/profile" && (request.method === "POST" || request.method === "DELETE")) {
      if (!env.ADMIN_TOKEN) return jsonResponse({ error: "admin_not_configured" }, 501);
      if (request.headers.get("x-admin-token") !== env.ADMIN_TOKEN) {
        return jsonResponse({ error: "unauthorized" }, 401);
      }
      if (request.method === "DELETE") {
        await env.TIKTOK_KV.delete(OVERRIDE_KEY);
        return jsonResponse({ ok: true, cleared: true });
      }
      let body;
      try {
        body = JSON.parse(await request.text());
      } catch {
        return jsonResponse({ error: "invalid_json" }, 400);
      }
      if (!body || typeof body !== "object") return jsonResponse({ error: "invalid_profile" }, 400);
      const override = {};
      if (typeof body.encoderTag === "string") override.encoderTag = body.encoderTag.slice(0, 64);
      if (typeof body.ftypMajor === "string") override.ftypMajor = body.ftypMajor.slice(0, 8);
      if (Array.isArray(body.ftypCompat)) override.ftypCompat = body.ftypCompat.map((s) => String(s).slice(0, 4)).slice(0, 6);
      if (typeof body.moovFirst === "boolean") override.moovFirst = body.moovFirst;
      if (typeof body.hasFree === "boolean") override.hasFree = body.hasFree;
      if (typeof body.noBtrt === "boolean") override.noBtrt = body.noBtrt;
      if (body.ladderTop && typeof body.ladderTop === "object") override.ladderTop = body.ladderTop;
      if (typeof body.audioKbps === "number") override.audioKbps = clampNum(body.audioKbps, 0, 512);
      if (Array.isArray(body.notes)) override.notes = body.notes.map((s) => String(s).slice(0, 200)).slice(0, 8);
      override.updatedAt = Date.now();
      await env.TIKTOK_KV.put(OVERRIDE_KEY, JSON.stringify(override));
      return jsonResponse({ ok: true, override });
    }

    return jsonResponse({ error: "not_found" }, 404);
  },
};

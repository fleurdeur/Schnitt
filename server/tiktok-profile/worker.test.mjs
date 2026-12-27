// Endpoint tests for the TikTok profile worker. Run with: node --test
import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import worker from "./worker.js";

const clip = readFileSync(new URL("./test/clip.mp4", import.meta.url));

function fakeEnv(initial = {}, adminToken = "test-token") {
  const store = new Map(Object.entries(initial));
  return {
    TIKTOK_KV: {
      async get(key) { return store.has(key) ? store.get(key) : null; },
      async put(key, value) { store.set(key, value); },
      async delete(key) { store.delete(key); },
    },
    ADMIN_TOKEN: adminToken,
    store,
  };
}

function call(env, path, { method = "GET", body, headers = {} } = {}) {
  return worker.fetch(new Request(`http://localhost${path}`, { method, body, headers }), env);
}

function topLevelNames(buf) {
  const out = [];
  let pos = 0;
  while (pos + 8 <= buf.length) {
    const size = buf.readUInt32BE(pos);
    out.push(buf.toString("latin1", pos + 4, pos + 8));
    if (size === 0) break;
    pos += size;
  }
  return out;
}

function majorBrand(buf) {
  // ftyp is the first box: major brand follows the 8-byte header.
  return buf.toString("latin1", 8, 12);
}

function json(res) {
  return res.json();
}

test("health reports the sample count", async () => {
  const env = fakeEnv();
  const res = await call(env, "/health");
  assert.equal(res.status, 200);
  assert.deepEqual(await json(res), { ok: true, samples: 0 });
});

test("profile serves the seed recipe until reports arrive", async () => {
  const env = fakeEnv();
  const profile = await json(await call(env, "/profile"));
  assert.equal(profile.source, "seed");
  assert.equal(profile.patcher.method, "obx");
  assert.equal(profile.patcher.layout, "moov-first");
  assert.equal(profile.patcher.normalizeFtyp, true);
  assert.equal(profile.patcher.stripMetadata, true);
});

test("reports are validated and aggregated into the profile", async () => {
  const env = fakeEnv();
  const bad = await call(env, "/report", { method: "POST", body: "{}" });
  assert.equal(bad.status, 400);
  assert.equal((await json(bad)).error, "invalid_report");

  const malformed = await call(env, "/report", { method: "POST", body: "not json" });
  assert.equal(malformed.status, 400);

  const ok = await call(env, "/report", {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify({
      lane: "original",
      codec: "avc1",
      ftypMajor: "isom",
      ftypCompatStr: "isom iso2 avc1 mp41",
      moovFirst: true,
      hasFree: true,
      hasBtrt: false,
      encoderTag: "Lavf60.16.100",
    }),
  });
  assert.equal(ok.status, 200);
  assert.equal((await json(ok)).samples, 1);

  const profile = await json(await call(env, "/profile"));
  assert.equal(profile.source, "community");
  assert.equal(profile.samples, 1);
  assert.equal(profile.encoderTag, "Lavf60.16.100");
  assert.equal(profile.moovFirst, true);
  assert.equal(profile.hasFree, true);
  assert.equal(profile.noBtrt, true);
});

test("patch defaults to the profile layout and normalizes ftyp", async () => {
  const env = fakeEnv();
  const res = await call(env, "/patch", { method: "POST", body: clip });
  assert.equal(res.status, 200);
  assert.equal(res.headers.get("content-type"), "video/mp4");
  const out = Buffer.from(await res.arrayBuffer());
  const boxes = topLevelNames(out);
  assert.equal(boxes[0], "ftyp");
  assert.equal(boxes[1], "moov");
  assert.ok(boxes.includes("mdat"));
  assert.equal(majorBrand(out), "mp42");
  assert.ok(out.includes(Buffer.from("Patched by Schnitt")));
});

test("patch accepts an explicit layout override", async () => {
  const env = fakeEnv();
  const res = await call(env, "/patch?layout=moov-last", { method: "POST", body: clip });
  assert.equal(res.status, 200);
  const boxes = topLevelNames(Buffer.from(await res.arrayBuffer()));
  assert.equal(boxes[0], "ftyp");
  assert.ok(boxes.indexOf("mdat") < boxes.indexOf("moov"));
});

test("patch response carries the patch/survives/bitrate tag headers", async () => {
  const env = fakeEnv();
  const res = await call(env, "/patch", { method: "POST", body: clip });
  assert.equal(res.status, 200);
  assert.equal(res.headers.get("x-tiktok-patch"), "obx");
  assert.equal(res.headers.get("x-tiktok-survives"), "expected");
  assert.equal(res.headers.get("x-tiktok-bitrate"), "preserved");
  assert.equal(res.headers.get("x-tiktok-layout"), "moov-first");
});

test("patch rejects fragmented input with 422", async () => {
  const env = fakeEnv();
  const broken = Buffer.from(clip);
  broken.write("moof", 4, "latin1");
  const res = await call(env, "/patch", { method: "POST", body: broken });
  assert.equal(res.status, 422);
  assert.equal((await json(res)).error, "patch_failed");
});

test("patch rejects oversized bodies with 413", async () => {
  const env = fakeEnv();
  const huge = new Uint8Array(33 * 1024 * 1024);
  const res = await call(env, "/patch", { method: "POST", body: huge });
  assert.equal(res.status, 413);
});

test("trait-less reports do not vote container layout", async () => {
  const env = fakeEnv();
  await call(env, "/report", {
    method: "POST",
    body: JSON.stringify({ lane: "ladder", gear: "adapt_lower_720_1", codec: "hevc" }),
  });
  await call(env, "/report", {
    method: "POST",
    body: JSON.stringify({
      lane: "ladder",
      gear: "adapt_lower_1080_1",
      codec: "hevc",
      ftypMajor: "isom",
      moovFirst: false,
      hasFree: false,
      hasBtrt: true,
    }),
  });
  const profile = await json(await call(env, "/profile"));
  assert.equal(profile.samples, 2);
  assert.equal(profile.moovFirst, false);
  assert.equal(profile.hasFree, false);
  assert.equal(profile.noBtrt, false);
});

test("seed profile exposes passthrough confidence and upload advice", async () => {
  const env = fakeEnv();
  const profile = await json(await call(env, "/profile"));
  assert.equal(profile.passthrough.confidence, 0.75);
  assert.equal(profile.advice.method, "obx");
  assert.equal(profile.advice.layout, "moov-first");
  assert.equal(profile.advice.preferPassthrough, true);
  assert.ok(profile.advice.safeAspects.includes("9:16"));
  assert.ok(profile.advice.riskyAspects.includes("16:9"));
});

test("passthrough confidence tracks hash-verified originals and flags 540p30 laddering", async () => {
  const env = fakeEnv();
  const post = (report) => call(env, "/report", { method: "POST", body: JSON.stringify(report) });

  await post({ lane: "original", codec: "avc1", ftypMajor: "isom", width: 1080, height: 1920, fps: 60, kbps: 8000, hashVerified: true });
  await post({ lane: "original", codec: "avc1", ftypMajor: "isom", width: 1080, height: 1920, fps: 60, kbps: 8000, hashVerified: true });
  await post({ lane: "ladder", codec: "hevc", ftypMajor: "isom", width: 960, height: 540, fps: 30, kbps: 1200, hashVerified: false });
  await post({ lane: "ladder", codec: "hevc", ftypMajor: "isom", width: 960, height: 540, fps: 30, kbps: 1200, hashVerified: false });

  const profile = await json(await call(env, "/profile"));
  assert.equal(profile.samples, 4);
  assert.equal(profile.passthrough.samples, 2);
  assert.equal(profile.passthrough.verified, 2);
  assert.equal(profile.passthrough.survived, 2);
  assert.equal(profile.passthrough.confidence, 0.5);
  assert.equal(profile.advice.passthroughConfidence, 0.5);
  assert.equal(profile.advice.survived, 2);
  assert.equal(profile.advice.survivesRate, 0.5);
  assert.equal(profile.advice.passthroughConfidence, 0.5);
  assert.equal(profile.advice.preferPassthrough, true);
  assert.equal(profile.advice.ladder540p30, true);
  assert.ok(profile.advice.safeAspects.includes("9:16"));
  assert.ok(profile.advice.riskyAspects.includes("16:9"));
});

test("passthrough advice turns off below half verified originals", async () => {
  const env = fakeEnv();
  const post = (report) => call(env, "/report", { method: "POST", body: JSON.stringify(report) });
  await post({ lane: "original", codec: "avc1", ftypMajor: "isom", width: 1080, height: 1920, fps: 60, kbps: 8000, hashVerified: true });
  await post({ lane: "original", codec: "avc1", ftypMajor: "isom", width: 1080, height: 1920, fps: 60, kbps: 8000, hashVerified: false });
  await post({ lane: "ladder", codec: "hevc", ftypMajor: "isom", width: 960, height: 540, fps: 30, kbps: 1200, hashVerified: false });
  await post({ lane: "ladder", codec: "hevc", ftypMajor: "isom", width: 960, height: 540, fps: 30, kbps: 1200, hashVerified: false });

  const profile = await json(await call(env, "/profile"));
  assert.equal(profile.passthrough.confidence, 0.25);
  assert.equal(profile.passthrough.survived, 1);
  assert.equal(profile.advice.passthroughConfidence, 0.25);
  assert.equal(profile.advice.survived, 1);
  assert.equal(profile.advice.survivesRate, 0.25);
  assert.equal(profile.advice.preferPassthrough, false);
});

test("migrates a cached profile that predates the adaptive advice", async () => {
  const env = fakeEnv({
    "profile:current:v1": JSON.stringify({
      version: 1, source: "community", samples: 2, encoderTag: "Lavf1",
      ftypMajor: "isom", moovFirst: true, hasFree: true, noBtrt: true,
      originalLane: { observed: true, samples: 1 }, notes: [],
    }),
    "reports:v1": JSON.stringify([
      { lane: "original", codec: "avc1", ftypMajor: "isom", moovFirst: true, hasFree: true, hasBtrt: false, encoderTag: "Lavf1", hashVerified: true, width: 1080, height: 1920, fps: 60, kbps: 8000, audioKbps: 64 },
      { lane: "ladder", codec: "hevc", ftypMajor: "isom", moovFirst: false, hasFree: false, hasBtrt: true, encoderTag: "Lavf1", hashVerified: false, width: 960, height: 540, fps: 30, kbps: 1200, audioKbps: 64 },
    ]),
  });
  const profile = await json(await call(env, "/profile"));
  assert.ok(profile.advice, "advice present");
  assert.equal(profile.passthrough.confidence, 0.5);
  assert.equal(profile.advice.ladder540p30, true);
});

test("migrates a cached profile that has advice but lacks newer fields", async () => {
  const env = fakeEnv({
    "profile:current:v1": JSON.stringify({
      version: 1, source: "community", samples: 4, encoderTag: "Lavf1",
      ftypMajor: "isom", moovFirst: true, hasFree: true, noBtrt: true,
      originalLane: { observed: true, samples: 2 },
      passthrough: { samples: 2, verified: 0, confidence: 0 },
      advice: {
        method: "obx", layout: "moov-first", passthroughConfidence: 0,
        preferPassthrough: false, maxFps: 120, maxLongEdge: 2160,
        safeAspects: ["9:16"], riskyAspects: ["16:9"], ladder540p30: false,
      },
      notes: [],
    }),
    "reports:v1": JSON.stringify([
      { lane: "original", codec: "avc1", ftypMajor: "isom", moovFirst: true, hasFree: true, hasBtrt: false, encoderTag: "Lavf1", hashVerified: true, width: 1080, height: 1920, fps: 60, kbps: 8000, audioKbps: 64 },
      { lane: "original", codec: "avc1", ftypMajor: "isom", moovFirst: true, hasFree: true, hasBtrt: false, encoderTag: "Lavf1", hashVerified: true, width: 1080, height: 1920, fps: 60, kbps: 8000, audioKbps: 64 },
      { lane: "ladder", codec: "hevc", ftypMajor: "isom", moovFirst: false, hasFree: false, hasBtrt: true, encoderTag: "Lavf1", hashVerified: false, width: 960, height: 540, fps: 30, kbps: 1200, audioKbps: 64 },
      { lane: "ladder", codec: "hevc", ftypMajor: "isom", moovFirst: false, hasFree: false, hasBtrt: true, encoderTag: "Lavf1", hashVerified: false, width: 960, height: 540, fps: 30, kbps: 1200, audioKbps: 64 },
    ]),
  });
  const profile = await json(await call(env, "/profile"));
  assert.equal(profile.passthrough.survived, 2);
  assert.equal(profile.advice.survived, 2);
  assert.equal(profile.advice.survivesRate, 0.5);
});

test("admin override sets and clears the profile", async () => {
  const env = fakeEnv();
  const denied = await call(env, "/admin/profile", { method: "POST", body: "{}" });
  assert.equal(denied.status, 401);

  const set = await call(env, "/admin/profile", {
    method: "POST",
    headers: { "x-admin-token": "test-token", "content-type": "application/json" },
    body: JSON.stringify({ encoderTag: "Lavf99.9.9", moovFirst: false }),
  });
  assert.equal(set.status, 200);
  const profile = await json(await call(env, "/profile"));
  assert.equal(profile.source, "override");
  assert.equal(profile.encoderTag, "Lavf99.9.9");
  assert.equal(profile.moovFirst, false);

  const cleared = await call(env, "/admin/profile", {
    method: "DELETE",
    headers: { "x-admin-token": "test-token" },
  });
  assert.equal(cleared.status, 200);
  const after = await json(await call(env, "/profile"));
  assert.equal(after.source, "seed");
});

test("inspect reports source traits of an uploaded clip", async () => {
  const env = fakeEnv();
  const res = await call(env, "/inspect", { method: "POST", body: clip });
  assert.equal(res.status, 200);
  const info = await json(res);
  assert.equal(info.ok, true);
  assert.equal(info.ftypMajor, "isom");
  assert.deepEqual(info.ftypCompat, ["isom", "iso2", "avc1", "mp41"]);
  assert.equal(info.moovFirst, true);
  assert.equal(info.fragmented, false);
  assert.equal(info.hasFree, true);
  assert.equal(info.hasColr, false);
  assert.equal(info.hasBtrt, true);
  assert.equal(info.hasMetadata, true);
  assert.equal(info.durationSec, 2);
  assert.equal(info.video.codec, "avc1");
  assert.equal(info.video.width, 320);
  assert.equal(info.video.height, 240);
  assert.equal(info.video.fps, 30);
  assert.equal(info.audio.codec, "mp4a");
  assert.equal(info.audio.fps, 0);
  assert.ok(info.bitrateBps > 0);
  assert.ok(info.fileBitrateBps > 0);
});

test("inspect rejects a non-MP4 body with 422", async () => {
  const env = fakeEnv();
  const res = await call(env, "/inspect", { method: "POST", body: new Uint8Array([1, 2, 3]) });
  assert.equal(res.status, 422);
  assert.equal((await json(res)).error, "inspect_failed");
});

test("inspect rejects oversized bodies with 413", async () => {
  const env = fakeEnv();
  const huge = new Uint8Array(33 * 1024 * 1024);
  const res = await call(env, "/inspect", { method: "POST", body: huge });
  assert.equal(res.status, 413);
});
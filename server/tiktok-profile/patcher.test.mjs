// Regression test for the OBX patcher port: the committed clip is patched and
// compared byte for byte with the output of the reference implementation
// (tiktok-lossless-upload, MIT). Run with: node --test patcher.test.mjs
import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { patchMp4 } from "./patcher.js";

const REFERENCE_COMMENT = "Patched by https://git.buwryy.net/buwryy/tiktok-lossless-upload";
const clip = readFileSync(new URL("./test/clip.mp4", import.meta.url));
const expected = readFileSync(new URL("./test/clip.patched.mp4", import.meta.url));

test("OBX output matches the reference implementation byte for byte", () => {
  const out = patchMp4(new Uint8Array(clip), REFERENCE_COMMENT);
  assert.deepEqual(Buffer.from(out), expected);
});

test("a comment is written into the movie metadata", () => {
  const out = Buffer.from(patchMp4(new Uint8Array(clip), "hello"));
  assert.ok(out.includes(Buffer.from("hello")));
});

test("fragmented input is refused instead of corrupted", () => {
  const broken = Buffer.from(clip);
  broken.write("moof", 4, "latin1");
  assert.throws(() => patchMp4(new Uint8Array(broken)));
});

function children(buf, start, end) {
  const out = [];
  let pos = start;
  while (pos + 8 <= end) {
    const size = buf.readUInt32BE(pos);
    if (size === 1) { pos += 16; continue; }
    if (size === 0 || size > end - pos) break;
    out.push({ name: buf.toString("latin1", pos + 4, pos + 8), start: pos, end: pos + size });
    pos += size;
  }
  return out;
}

function find(buf, path, start, end) {
  for (const b of children(buf, start, end)) {
    if (b.name === path[0]) {
      if (path.length === 1) return b;
      const found = find(buf, path.slice(1), b.start + 8, b.end);
      if (found) return found;
    }
  }
  return null;
}

test("moov-first keeps chunk offsets inside the relocated mdat", () => {
  const out = Buffer.from(patchMp4(new Uint8Array(clip), "layout-test", {
    layout: "moov-first",
    normalizeFtyp: true,
    stripMetadata: true,
  }));
  assertChunkOffsetsInsideMdat(out, "moov-first");
  const tops1 = children(out, 0, out.length);
  const moov1 = tops1.find((b) => b.name === "moov");
  const mdat1 = tops1.find((b) => b.name === "mdat");
  assert.ok(moov1, "moov present");
  assert.ok(mdat1, "mdat present");
  assert.ok(tops1.indexOf(moov1) < tops1.indexOf(mdat1), "moov precedes mdat");
  assert.equal(out.toString("latin1", 8, 12), "mp42", "ftyp normalized");
});

test("moov-last keeps chunk offsets inside an mdat", () => {
  const out = Buffer.from(patchMp4(new Uint8Array(clip), "layout-test", {
    layout: "moov-last",
    normalizeFtyp: true,
    stripMetadata: true,
  }));
  assertChunkOffsetsInsideMdat(out, "moov-last");
  const tops = children(out, 0, out.length);
  const moov = tops.find((b) => b.name === "moov");
  assert.ok(moov, "moov present");
  assert.ok(tops.indexOf(moov) > tops.findIndex((b) => b.name === "mdat"), "moov follows mdat");
});

function assertChunkOffsetsInsideMdat(out, label) {
  const tops = children(out, 0, out.length);
  const moov = tops.find((b) => b.name === "moov");
  const mdats = tops.filter((b) => b.name === "mdat");
  assert.ok(moov, `${label}: moov present`);
  assert.ok(mdats.length >= 1, `${label}: at least one mdat`);
  const mdatRanges = mdats.map((m) => ({ start: m.start + (out.readUInt32BE(m.start) === 1 ? 16 : 8), end: m.end }));
  const tracks = children(out, moov.start + 8, moov.end).filter((b) => b.name === "trak");
  assert.ok(tracks.length >= 2, `${label}: video and audio tracks`);
  let checked = 0;
  for (const track of tracks) {
    const stbl = find(out, ["mdia", "minf", "stbl"], track.start + 8, track.end);
    assert.ok(stbl, `${label}: stbl`);
    const offsets = find(out, ["stco"], stbl.start + 8, stbl.end) || find(out, ["co64"], stbl.start + 8, stbl.end);
    assert.ok(offsets, `${label}: chunk offsets`);
    const wide = offsets.name === "co64";
    const count = out.readUInt32BE(offsets.start + 12);
    for (let i = 0; i < count; i++) {
      checked++;
      const offset = wide ? Number(out.readBigUInt64BE(offsets.start + 16 + i * 8)) : out.readUInt32BE(offsets.start + 16 + i * 4);
      assert.ok(mdatRanges.some((r) => offset >= r.start && offset < r.end), `${label}: chunk ${i} inside an mdat`);
    }
  }
  assert.ok(checked > 0, `${label}: at least one offset checked`);
}

// Lossless MP4 patcher for TikTok uploads - the "obx" method, ported from
// tiktok-lossless-upload (MIT, https://github.com/buwryme/tiktok-lossless-upload).
//
// The media samples are never re-encoded: the four-sample AAC tail is rewritten
// (or a tiny extra mdat is appended), the original moov is renamed to free and a
// rebuilt moov with clean metadata is appended. The output is byte-checked
// against the reference implementation by patcher.test.mjs.
//
// Layout options:
//   "moov-last" (default): ftyp, free?, mdat, moov — the historical Zilem shape.
//   "moov-first" (FastStart): ftyp, moov, free?, mdat — hazemethod shape, moves
//     the index ahead of the media data so TikTok Web Studio ingests cleanly
//     without re-encoding. Chunk offsets are shifted by the layout delta.
//
// When normalizeFtyp is true, the ftyp brand is rewritten to mp42 with a clean
// compat list (mp41 + the video sample-entry brand), matching hazemethod output.
// When stripMetadata is true, udta/meta boxes are removed from moov before the
// comment box is re-added.

const CONTAINERS = new Set(["moov", "trak", "mdia", "minf", "stbl", "edts", "dinf"]);
const FORBIDDEN = new Set(["mvex", "pssh", "senc", "saio", "saiz", "iloc", "encv", "enca", "tenc", "sinf"]);
const AAC_RATES = [96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350];
const MAX_MOOV = 256 * 1024 * 1024;
const MAX_BOXES = 10000;

export const DEFAULT_COMMENT = "Patched by Schnitt";

function u32(data, at) {
  return ((data[at] << 24) | (data[at + 1] << 16) | (data[at + 2] << 8) | data[at + 3]) >>> 0;
}

function u64(data, at) {
  return u32(data, at) * 0x100000000 + u32(data, at + 4);
}

function p32(value) {
  const out = new Uint8Array(4);
  const view = new DataView(out.buffer);
  view.setUint32(0, value >>> 0);
  return out;
}

function p64(value) {
  const out = new Uint8Array(8);
  const view = new DataView(out.buffer);
  view.setUint32(0, Math.floor(value / 0x100000000) >>> 0);
  view.setUint32(4, value >>> 0);
  return out;
}

function p32s(...values) {
  return concat(values.map(p32));
}

function concat(parts) {
  let size = 0;
  for (const part of parts) size += part.length;
  const out = new Uint8Array(size);
  let at = 0;
  for (const part of parts) {
    out.set(part, at);
    at += part.length;
  }
  return out;
}

function ascii(text) {
  const out = new Uint8Array(text.length);
  for (let i = 0; i < text.length; i++) out[i] = text.charCodeAt(i) & 0xFF;
  return out;
}

function utf8(text) {
  return new TextEncoder().encode(text);
}

function box(name, payload) {
  return concat([p32(payload.length + 8), ascii(name).subarray(0, 4), payload]);
}

function readHeader(data, available) {
  if (data.length < 8) throw new Error("truncated MP4 box");
  const size = u32(data, 0);
  const header = size === 1 ? 16 : 8;
  if (data.length < header) throw new Error("truncated MP4 box");
  const total = size === 1 ? u64(data, 8) : (size || available);
  if (!(total >= header && total <= available)) throw new Error("invalid MP4 box size");
  return { name: String.fromCharCode(data[4], data[5], data[6], data[7]), header, size: total, zero: size === 0 };
}

function parseBoxes(data, depth = 0) {
  if (depth >= 16) throw new Error("MP4 boxes nested too deeply");
  const result = [];
  let pos = 0;
  while (pos < data.length) {
    const head = readHeader(data.subarray(pos), data.length - pos);
    const raw = data.subarray(pos, pos + head.size);
    const payload = raw.subarray(head.header);
    result.push({
      name: head.name,
      data: payload,
      raw,
      children: CONTAINERS.has(head.name) ? parseBoxes(payload, depth + 1) : null,
    });
    pos += head.size;
  }
  return result;
}

function serialize(item) {
  if (item.children !== null) return box(item.name, concat(item.children.map(serialize)));
  if (item.raw !== null) return item.raw;
  return box(item.name, item.data);
}

function child(item, name) {
  const found = (item.children || []).find((c) => c.name === name);
  if (!found) throw new Error(`missing MP4 box: ${name}`);
  return found;
}

function findChild(item, name) {
  return (item.children || []).find((c) => c.name === name) || null;
}

function setData(item, data) {
  item.data = data;
  item.raw = null;
}

function writeInt(item, offset, width, value) {
  if (!(value >= 0) || (width === 4 && value >= 0xFFFFFFFF)) throw new Error("MP4 value out of range");
  const data = Uint8Array.from(item.data);
  data.set(width === 8 ? p64(value) : p32(value), offset);
  setData(item, data);
}

function readInt(data, offset, width) {
  return width === 8 ? u64(data, offset) : u32(data, offset);
}

function descriptor(data, start) {
  const tag = data[start];
  let pos = start + 1;
  let length = 0;
  for (let i = 0; i < 4; i++) {
    const value = data[pos++];
    length = length * 128 + (value & 0x7F);
    if (!(value & 0x80)) {
      if (pos + length > data.length) throw new Error("invalid MP4 descriptor");
      return { tag, body: pos, end: pos + length };
    }
  }
  throw new Error("invalid MP4 descriptor");
}

function descriptorBytes(tag, payload) {
  const length = payload.length;
  return concat([
    new Uint8Array([tag, 0x80 | (length >> 21), 0x80 | ((length >> 14) & 0x7F), 0x80 | ((length >> 7) & 0x7F), length & 0x7F]),
    payload,
  ]);
}

function tableCount(item, stride) {
  if (item.data.length < 8 || u32(item.data, 0) !== 0) throw new Error("bad MP4 table");
  const count = u32(item.data, 4);
  if (item.data.length !== 8 + count * stride || count > 5000000) throw new Error("bad MP4 table size");
  return count;
}

function headerFields(item) {
  const version1 = item.data[0] === 1;
  const isTkhd = item.name === "tkhd";
  const offset = isTkhd ? (version1 ? 28 : 20) : (version1 ? 24 : 16);
  const width = version1 ? 8 : 4;
  return { offset, width, duration: readInt(item.data, offset, width), scale: isTkhd ? 0 : u32(item.data, offset - 4) };
}

function obxCt(rateIndex) {
  const bits = [];
  const add = (value, width) => bits.push(value.toString(2).padStart(width, "0"));
  for (const [value, width] of [
    [5, 3], [0, 4], [1, 2], [rateIndex, 4], [0, 4], [0, 4], [0, 4],
    [2, 2], [0, 3], [0, 4], [0, 1], [0, 1], [0, 1], [2, 4], [5, 4],
  ]) add(value, width);
  let text = bits.join("").padEnd(Math.ceil(bits.join("").length / 8) * 8, "0") + "00000000";
  for (const a of [2, 5]) for (const [value, width] of [[3, 3], [a, 4], [0, 8], [0, 11], [0, 3]]) text += value.toString(2).padStart(width, "0");
  text += (7).toString(2).padStart(3, "0");
  text = text.padEnd(Math.ceil(text.length / 8) * 8, "0");
  const out = new Uint8Array(text.length / 8);
  for (let i = 0; i < out.length; i++) out[i] = parseInt(text.slice(i * 8, i * 8 + 8), 2);
  return out;
}

function obxDt(track) {
  const stsd = child(track, "stsd").data;
  if (!(stsd.length >= 44) || u32(stsd, 0) !== 0 || u32(stsd, 4) !== 1) throw new Error("bad audio stsd");
  const entry = stsd.subarray(8);
  if (u32(entry, 0) !== entry.length || String.fromCharCode(entry[4], entry[5], entry[6], entry[7]) !== "mp4a") throw new Error("not an mp4a track");
  if (entry[16] !== 0 || entry[17] !== 0 || entry[24] !== 0 || !(entry[25] === 1 || entry[25] === 2)) throw new Error("bad mp4a entry");
  const boxes = parseBoxes(entry.subarray(36));
  if (boxes.some((b) => b.name === "wave" || b.name === "sinf")) throw new Error("unsupported mp4a wrapper");
  const esds = boxes.filter((b) => b.name === "esds");
  if (esds.length !== 1 || u32(esds[0].data, 0) !== 0) throw new Error("bad esds");
  const es = esds[0].data;
  const decoder = descriptor(es, 4);
  if (decoder.tag !== 3 || es[decoder.body + 2] !== 0) throw new Error("bad es descriptor");
  const found = [];
  let pos = decoder.body + 3;
  while (pos < decoder.end) {
    const d = descriptor(es.subarray(0, decoder.end), pos);
    if (d.tag === 4) {
      if (d.end - d.body < 13 || es[d.body] !== 64) throw new Error("bad decoder config");
      let inner = d.body + 13;
      while (inner < d.end) {
        const g = descriptor(es.subarray(0, d.end), inner);
        if (g.tag === 5) found.push(es.subarray(g.body, g.end));
        inner = g.end;
      }
    }
    pos = d.end;
  }
  if (found.length !== 1) throw new Error("no audio specific config");
  const config = found[0];
  if (config.length < 2) throw new Error("bad audio specific config");
  const rateIndex = ((config[0] & 7) << 1) | (config[1] >> 7);
  if (config[0] >> 3 !== 2 || rateIndex >= AAC_RATES.length) throw new Error("bad audio object type");
  if (!(((config[1] >> 3) & 15) === 1 || ((config[1] >> 3) & 15) === 2) || (config[1] & 7) !== 0) throw new Error("bad audio sample rate");
  const bits = Array.from(config.subarray(2), (b) => b.toString(2).padStart(8, "0")).join("");
  if (bits.includes("1") && !/^01010110111001010*$/.test(bits)) throw new Error("unexpected audio config");
  return rateIndex;
}

function obxAt(track) {
  const isStsz = findChild(track, "stsz");
  const isStz2 = findChild(track, "stz2");
  const entry = isStsz || isStz2;
  if (!entry || (isStsz && isStz2)) throw new Error("bad sample size table");
  const data = entry.data;
  if (data.length < 12 || data[0] !== 0) throw new Error("bad sample size table");
  const count = u32(data, 8);
  if (!(count > 4 && count <= 5000000)) throw new Error("bad sample count");
  let values;
  if (entry.name === "stsz") {
    const uniform = u32(data, 4);
    if (data.length !== 12 + (uniform ? 0 : count * 4)) throw new Error("bad stsz size");
    values = Array.from({ length: count }, (_, i) => uniform || u32(data, 12 + 4 * i));
  } else {
    const width = data[7];
    if (!(width === 4 || width === 8 || width === 16) || data.length !== 12 + Math.ceil((count * width) / 8)) throw new Error("bad stz2 size");
    values = [];
    for (let i = 0; i < count; i++) {
      if (width === 4) values.push((data[12 + (i >> 1)] >> (i % 2 ? 0 : 4)) & 15);
      else if (width === 8) values.push(data[12 + i]);
      else values.push(u32(data, 12 + i * 2) & 0xFFFF);
    }
  }
  if (values.some((v) => !v)) throw new Error("empty sample");
  return { entry, values };
}

function obxRt(track, sizes, mdats) {
  const offsets = findChild(track, "stco") || findChild(track, "co64");
  if (!offsets || (findChild(track, "stco") && findChild(track, "co64"))) throw new Error("bad chunk offsets");
  const width = offsets.name === "stco" ? 4 : 8;
  const chunks = tableCount(offsets, width);
  const sc = child(track, "stsc");
  const runs = [];
  for (let i = 0; i < tableCount(sc, 12); i++) {
    runs.push([u32(sc.data, 8 + 12 * i), u32(sc.data, 12 + 12 * i), u32(sc.data, 16 + 12 * i)]);
  }
  if (!chunks || !runs.length || runs[0][0] !== 1 || runs[runs.length - 1][0] > chunks) throw new Error("bad stsc");
  runs.forEach(([first, per, desc], i) => {
    if (!(per > 0 && desc === 1 && (i === 0 || first > runs[i - 1][0]))) throw new Error("bad stsc entry");
  });
  let run = 0;
  let sampled = 0;
  const list = [];
  for (let index = 0; index < chunks; index++) {
    if (run + 1 < runs.length && runs[run + 1][0] <= index + 1) run++;
    const per = runs[run][1];
    const offset = readInt(offsets.data, 8 + index * width, width);
    if (sampled + per > sizes.length) throw new Error("chunk past sample table");
    let length = 0;
    for (let i = sampled; i < sampled + per; i++) length += sizes[i];
    if (!mdats.some((m) => offset >= m.at + m.width && offset + length <= m.at + m.size)) throw new Error("chunk outside mdat");
    list.push({ offset, first: sampled, count: per, length });
    sampled += per;
  }
  if (sampled !== sizes.length) throw new Error("sample count mismatch");
  return { offsets, sc, list };
}

function shiftChunkOffsets(offsetsBox, delta) {
  const data = Uint8Array.from(offsetsBox.data);
  const wide = offsetsBox.name === "co64";
  const count = u32(data, 4);
  const width = wide ? 8 : 4;
  for (let i = 0; i < count; i++) {
    const oldOff = wide ? u64(data, 8 + i * width) : u32(data, 8 + i * width);
    const newOff = oldOff + delta;
    if (wide) data.set(p64(newOff), 8 + i * width);
    else data.set(p32(newOff >>> 0), 8 + i * width);
  }
  setData(offsetsBox, data);
}

function buildFtyp(majorBrand, compatBrands, minorVersion = 512) {
  const brands = [majorBrand, ...compatBrands];
  const payload = concat([
    ascii(majorBrand.padEnd(4, " ").slice(0, 4)),
    p32(minorVersion),
    ...brands.slice(1).map((b) => ascii(b.padEnd(4, " ").slice(0, 4))),
  ]);
  return box("ftyp", payload);
}

function mp4TrailingPad() {
  return new Uint8Array(0);
}

/**
 * Patches one MP4 for a lossless TikTok upload. Returns a new Uint8Array.
 * `comment` lands in the movie metadata.
 * `options.layout`: "moov-last" (default) or "moov-first" (FastStart).
 * `options.normalizeFtyp`: rewrite ftyp to mp42 with clean compat brands.
 * `options.stripMetadata`: remove udta/meta boxes before re-adding comment.
 */
export function patchMp4(input, comment = DEFAULT_COMMENT, options = {}) {
  const { layout = "moov-last", normalizeFtyp = false, stripMetadata = false } = options;
  const data = input instanceof Uint8Array ? input : new Uint8Array(input);
  const tops = [];
  let pos = 0;
  while (pos < data.length) {
    const head = readHeader(data.subarray(pos, pos + 16), data.length - pos);
    if (tops.length >= MAX_BOXES || ["moof", "mfra", "sidx", "ssix"].includes(head.name)) throw new Error("fragmented or unsupported MP4");
    tops.push({ name: head.name, at: pos, size: head.size, width: head.header, zero: head.zero });
    pos += head.size;
  }
  const moovs = tops.filter((b) => b.name === "moov");
  const mdats = tops.filter((b) => b.name === "mdat");
  if (moovs.length !== 1 || !mdats.length || moovs[0].size > MAX_MOOV) throw new Error("unsupported MP4 layout");
  const moov = moovs[0];
  const root = parseBoxes(data.subarray(moov.at, moov.at + moov.size))[0];
  const check = (item) => {
    if (FORBIDDEN.has(item.name)) throw new Error(`unsupported MP4 box: ${item.name}`);
    for (const c of item.children || []) check(c);
  };
  check(root);
  const tracks = root.children.filter((x) => x.name === "trak");
  const handler = (track) => {
    const hdlr = child(child(track, "mdia"), "hdlr").data;
    return String.fromCharCode(hdlr[8], hdlr[9], hdlr[10], hdlr[11]);
  };
  const audio = tracks.filter((x) => handler(x) === "soun");
  if (!audio.length || !tracks.some((x) => handler(x) === "vide")) throw new Error("needs a video and an audio track");
  const ids = tracks.map((track) => {
    const t = child(track, "tkhd").data;
    return u32(t, t[0] === 1 ? 20 : 12);
  });
  if (ids.some((id) => !id) || new Set(ids).size !== ids.length) throw new Error("duplicate track ids");
  const g = audio[0];
  const minf = child(child(g, "mdia"), "minf");
  const dref = child(child(minf, "dinf"), "dref").data;
  const refs = parseBoxes(dref.subarray(8));
  if (u32(dref, 0) !== 0 || u32(dref, 4) !== refs.length || !refs.length) throw new Error("bad data reference");
  if (refs.some((r) => r.name !== "url " || u32(r.data, 0) !== 1)) throw new Error("unsupported data reference");

  const stbl = child(minf, "stbl");
  const sizeTable = obxAt(stbl);
  const sizesBox = sizeTable.entry;
  const sizes = sizeTable.values;
  const runs = obxRt(stbl, sizes, mdats);
  const tail = obxCt(obxDt(stbl));
  const last = sizes.length - 4;
  const existing = [];
  for (const chunk of runs.list) {
    let offset = chunk.offset;
    for (let index = chunk.first; index < chunk.first + chunk.count; index++) {
      if (index >= last) existing.push([offset, sizes[index]]);
      offset += sizes[index];
    }
  }
  if (existing.length !== 4) throw new Error("needs four audio tail samples");
  let inPlace = existing.every(([, length]) => length >= tail.length);
  if (inPlace) {
    for (const track of tracks) {
      if (track === g) continue;
      try {
        const otherStbl = child(child(child(track, "mdia"), "minf"), "stbl");
        const other = obxAt(otherStbl).values;
        const otherRuns = obxRt(otherStbl, other, mdats).list;
        if (existing.some(([a, length]) => otherRuns.some((b) => a < b.offset + b.length && b.offset < a + length))) inPlace = false;
      } catch {
        inPlace = false;
      }
    }
  }
  const edits = [];
  let extraMdat = null;
  if (inPlace) {
    for (const [offset, length] of existing) edits.push([offset, offset + length, concat([tail, new Uint8Array(length - tail.length)])]);
  } else if (layout === "moov-last") {
    // FastStart keeps the original mdat in place (the four tail samples stay
    // inside it) and only relocates the index, so the sample-table rewrite
    // that appends a second mdat is moov-last only. Applying it here would
    // point chunks at a box that the moov-first output never writes.
    const kept = [];
    for (const chunk of runs.list) {
      const count = Math.min(chunk.count, Math.max(0, last - chunk.first));
      if (count) kept.push({ offset: chunk.offset, count });
    }
    kept.push({ offset: data.length + 8, count: 4 });
    const wide = runs.offsets.name === "co64" || kept.some((x) => x.offset > 0xFFFFFFFF);
    runs.offsets.name = wide ? "co64" : "stco";
    setData(runs.offsets, concat([
      p32s(0, kept.length),
      ...kept.map((x) => (wide ? p64 : p32)(x.offset)),
    ]));
    const groups = [];
    kept.forEach((item, index) => {
      if (!groups.length || groups[groups.length - 1][1] !== item.count) groups.push([index + 1, item.count, 1]);
    });
    setData(runs.sc, concat([p32s(0, groups.length), ...groups.map((gr) => p32s(...gr))]));
    sizesBox.name = "stsz";
    const newSizes = new Uint8Array(12 + 4 * sizes.length);
    newSizes.set(p32(sizes.length), 8);
    sizes.forEach((value, index) => newSizes.set(p32(value), 12 + 4 * index));
    for (let index = last; index < sizes.length; index++) newSizes.set(p32(tail.length), 12 + 4 * index);
    setData(sizesBox, newSizes);
    extraMdat = box("mdat", concat([tail, tail, tail, tail]));
  }

  let udta = findChild(root, "udta");
  if (!udta) {
    udta = { name: "udta", data: new Uint8Array(0), raw: null, children: null };
    root.children.push(udta);
  } else if (stripMetadata) {
    udta.data = new Uint8Array(0);
    udta.raw = null;
    udta.children = null;
  }
  const hdlr = box("hdlr", concat([p32s(0, 0), ascii("mdir"), new Uint8Array(12), new Uint8Array(1)]));
  const commentBox = box("\u00a9cmt", box("data", concat([p32s(1, 0), utf8(comment)])));
  setData(udta, concat([udta.data, box("meta", concat([p32(0), hdlr, box("ilst", commentBox)]))]));

  edits.push([moov.at + 4, moov.at + 8, ascii("free")]);
  for (const item of tops) {
    if (item.zero) edits.push([item.at, item.at + 4, p32(item.size)]);
  }
  edits.sort((a, b) => a[0] - b[0]);

  if (layout === "moov-first") {
    // FastStart layout: ftyp, moov, free?, mdat_header, mdat_payload, pad
    const mdat = mdats[0];
    const mdatPayloadOffset = mdat.at + mdat.width;
    const mdatHeaderSize = mdat.width;
    const mdatLength = mdat.size - mdat.width;

    // Normalize ftyp if requested
    let newFtyp = null;
    if (normalizeFtyp) {
      const ftypInfo = tops.find((b) => b.name === "ftyp");
      if (ftypInfo) {
        const ftypData = data.subarray(ftypInfo.at + 8, ftypInfo.at + ftypInfo.size);
        const majorBrand = String.fromCharCode(ftypData[0], ftypData[1], ftypData[2], ftypData[3]);
        const compatBrands = [];
        for (let i = 4; i + 3 < ftypData.length; i += 4) {
          compatBrands.push(String.fromCharCode(ftypData[i], ftypData[i + 1], ftypData[i + 2], ftypData[i + 3]));
        }
        // Dedupe, keep video brand + mp41 at the end
        const seen = new Set();
        const clean = [];
        for (const b of [...compatBrands, "mp41"]) {
          const bb = b.trim();
          if (bb && !seen.has(bb)) { seen.add(bb); clean.push(bb); }
        }
        newFtyp = buildFtyp("mp42", clean, 512);
      }
    }

    const freeBox = new Uint8Array([0, 0, 0, 8, 102, 114, 101, 101]); // "free", size 8

    // First pass: serialize moov to get its length
    const newMoov1 = serialize(root);
    const newMoovLen1 = newMoov1.length;

    const ftypSize = newFtyp ? newFtyp.length : tops.find((b) => b.name === "ftyp")?.size || 0;
    const freeSize = freeBox.length;
    const moovFirstPayloadStart = ftypSize + newMoovLen1 + freeSize + mdatHeaderSize;
    const delta = moovFirstPayloadStart - mdatPayloadOffset;

    if (delta !== 0) {
      // Shift chunk offsets in both video and audio tracks
      for (const track of tracks) {
        try {
          const trackStbl = child(child(child(track, "mdia"), "minf"), "stbl");
          const trackOffsets = findChild(trackStbl, "stco") || findChild(trackStbl, "co64");
          if (trackOffsets) shiftChunkOffsets(trackOffsets, delta);
        } catch {
          // best effort
        }
      }
    }

    const newMoov = serialize(root);
    const newMoovLen = newMoov.length;

    // Recompute delta if moov length changed after shifting
    const finalDelta = delta + (newMoovLen - newMoovLen1);
    if (finalDelta !== delta && finalDelta !== 0) {
      for (const track of tracks) {
        try {
          const trackStbl = child(child(child(track, "mdia"), "minf"), "stbl");
          const trackOffsets = findChild(trackStbl, "stco") || findChild(trackStbl, "co64");
          if (trackOffsets) shiftChunkOffsets(trackOffsets, finalDelta - delta);
        } catch {
          // best effort
        }
      }
    }

    const output = [];
    if (newFtyp) output.push(newFtyp);
    else {
      const ftypInfo = tops.find((b) => b.name === "ftyp");
      output.push(data.subarray(ftypInfo.at, ftypInfo.at + ftypInfo.size));
    }
    output.push(newMoov);
    output.push(freeBox);
    // mdat header
    const hdr = new Uint8Array(mdatHeaderSize);
    const view = new DataView(hdr.buffer);
    if (mdatHeaderSize === 16) {
      view.setUint32(0, 1);
      hdr.set(ascii("mdat"), 4);
      view.setUint32(8, (mdatLength + 16) >>> 0);
      view.setUint32(12, 0);
    } else {
      view.setUint32(0, (mdatLength + 8) >>> 0);
      hdr.set(ascii("mdat"), 4);
    }
    output.push(hdr);
    // mdat payload
    output.push(data.subarray(mdatPayloadOffset, mdatPayloadOffset + mdatLength));
    output.push(mp4TrailingPad());
    return concat(output);
  }

  // moov-last layout (default, backward compatible)
  const output = [];
  let cursor = 0;
  for (const [start, end, replacement] of edits) {
    if (start < cursor) throw new Error("overlapping MP4 edits");
    output.push(data.subarray(cursor, start), replacement);
    cursor = end;
  }
  output.push(data.subarray(cursor));
  if (extraMdat) output.push(extraMdat);
  output.push(serialize(root));
  return concat(output);
}

function indexOfBytes(haystack, needle) {
  const n = [];
  for (let i = 0; i < needle.length; i++) n.push(needle.charCodeAt(i));
  for (let i = 0; i <= haystack.length - n.length; i++) {
    let match = true;
    for (let j = 0; j < n.length; j++) {
      if (haystack[i + j] !== n[j]) { match = false; break; }
    }
    if (match) return i;
  }
  return -1;
}

function findBoxByPath(root, path) {
  let cur = root;
  for (const name of path) {
    const found = findChild(cur, name);
    if (!found) return null;
    cur = found;
  }
  return cur;
}

function trackKind(hdlrData) {
  const h = String.fromCharCode(hdlrData[8], hdlrData[9], hdlrData[10], hdlrData[11]);
  if (h === "vide") return "video";
  if (h === "soun") return "audio";
  return h;
}

function sampleSizes(stbl) {
  const stsz = findBoxByPath(stbl, ["stsz"]);
  const stz2 = findBoxByPath(stbl, ["stz2"]);
  const entry = stsz || stz2;
  if (!entry) return [];
  const d = entry.data;
  if (d.length < 12 || d[0] !== 0) return [];
  const count = u32(d, 8);
  if (!(count > 0)) return [];
  if (entry.name === "stsz") {
    const uniform = u32(d, 4);
    if (uniform) return Array(count).fill(uniform);
    if (d.length < 12 + 4 * count) return [];
    const out = [];
    for (let i = 0; i < count; i++) out.push(u32(d, 12 + 4 * i));
    return out;
  }
  const width = d[7];
  const out = [];
  for (let i = 0; i < count; i++) {
    if (width === 4) out.push((d[12 + (i >> 1)] >> ((i % 2) ? 0 : 4)) & 15);
    else if (width === 8) out.push(d[12 + i]);
    else out.push(u32(d, 12 + i * 2) & 0xFFFF);
  }
  return out;
}

/**
 * Inspects an MP4 and reports source-file traits before any patching:
 * resolution, frame rate, bitrate, codec FourCC, HDR colr flag, ftyp brand,
 * moov-first/FastStart status, fragmentation, free boxes, metadata, duration.
 * Returns a new object; does not modify the input.
 */
export function inspectMp4(input) {
  const data = input instanceof Uint8Array ? input : new Uint8Array(input);
  const tops = [];
  let pos = 0;
  while (pos < data.length) {
    const head = readHeader(data.subarray(pos, pos + 16), data.length - pos);
    tops.push({ name: head.name, at: pos, size: head.size, header: head.header });
    pos += head.size;
  }
  const ftypBox = tops.find((b) => b.name === "ftyp");
  const moovBox = tops.find((b) => b.name === "moov");
  const firstMdatBox = tops.find((b) => b.name === "mdat");
  const moofBox = tops.find((b) => b.name === "moof");
  const freeBox = tops.find((b) => b.name === "free");

  let ftypMajor = "";
  let ftypMinor = 0;
  const ftypCompat = [];
  if (ftypBox) {
    const f = data.subarray(ftypBox.at + 8, ftypBox.at + ftypBox.size);
    ftypMajor = String.fromCharCode(f[0], f[1], f[2], f[3]);
    ftypMinor = u32(f, 4);
    for (let i = 8; i + 3 < f.length; i += 4) {
      ftypCompat.push(String.fromCharCode(f[i], f[i + 1], f[i + 2], f[i + 3]));
    }
  }

  const moovFirst = moovBox && firstMdatBox ? moovBox.at < firstMdatBox.at : !!moovBox;
  const fragmented = !!moofBox;
  const hasFree = !!freeBox;
  const hasColr = indexOfBytes(data, "colr") !== -1;
  const hasBtrt = indexOfBytes(data, "btrt") !== -1;
  const hasMetadata = indexOfBytes(data, "udta") !== -1 || indexOfBytes(data, "meta") !== -1;

  let timescale = 1000;
  let durationSec = 0;
  const tracks = [];
  if (moovBox) {
    const root = parseBoxes(data.subarray(moovBox.at, moovBox.at + moovBox.size))[0];
    const mvhd = findBoxByPath(root, ["mvhd"]);
    if (mvhd) {
      const v1 = mvhd.data[0] === 1;
      const off = v1 ? 24 : 12;
      timescale = u32(mvhd.data, off);
      const dur = v1 ? Number(u64(mvhd.data, off + 4)) : u32(mvhd.data, off + 4);
      durationSec = timescale > 0 ? Number(dur) / timescale : 0;
    }
    const traks = (root.children || []).filter((x) => x.name === "trak");
    for (const trak of traks) {
      const hdlr = findBoxByPath(trak, ["mdia", "hdlr"]);
      const tkhd = findBoxByPath(trak, ["tkhd"]);
      const mdhd = findBoxByPath(trak, ["mdia", "mdhd"]);
      const stbl = findBoxByPath(trak, ["mdia", "minf", "stbl"]);
      const kind = hdlr ? trackKind(hdlr.data) : "unknown";
      let width = 0;
      let height = 0;
      if (tkhd && tkhd.data.length >= 8) {
        width = Math.round((u32(tkhd.data, tkhd.data.length - 8) >>> 0) / 65536);
        height = Math.round((u32(tkhd.data, tkhd.data.length - 4) >>> 0) / 65536);
      }
      let trackTimescale = timescale;
      let trackDuration = 0;
      if (mdhd) {
        const v1 = mdhd.data[0] === 1;
        const off = v1 ? 20 : 12;
        trackTimescale = u32(mdhd.data, off);
        trackDuration = v1 ? Number(u64(mdhd.data, off + 4)) : u32(mdhd.data, off + 4);
      }
      let codec = "";
      let fps = 0;
      let sampleCount = 0;
      let sampleBits = 0;
      if (stbl) {
        const stsd = findBoxByPath(stbl, ["stsd"]);
        if (stsd && stsd.data.length >= 12) {
          const entry = stsd.data.subarray(8);
          codec = String.fromCharCode(entry[4], entry[5], entry[6], entry[7]);
        }
        const stts = findBoxByPath(stbl, ["stts"]);
        if (kind === "video" && stts && stts.data.length >= 12) {
          const count = u32(stts.data, 4);
          if (count > 0) {
            const firstDelta = u32(stts.data, 12);
            if (trackTimescale > 0 && firstDelta > 0) fps = trackTimescale / firstDelta;
          }
        }
        const sizes = sampleSizes(stbl);
        sampleCount = sizes.length;
        sampleBits = sizes.reduce((a, b) => a + b, 0) * 8;
      }
      tracks.push({
        kind,
        codec,
        width,
        height,
        timescale: trackTimescale,
        duration: trackTimescale > 0 ? trackDuration / trackTimescale : 0,
        fps,
        sampleCount,
        sampleBits,
      });
    }
  }

  const video = tracks.find((t) => t.kind === "video") || {};
  const audio = tracks.find((t) => t.kind === "audio") || {};
  const trackBits = tracks.reduce((a, t) => a + t.sampleBits, 0);
  const bitrateBps = durationSec > 0 ? Math.round(trackBits / durationSec) : 0;
  const fileBitrateBps = durationSec > 0 ? Math.round((data.length * 8) / durationSec) : 0;

  return {
    ftypMajor,
    ftypMinor,
    ftypCompat,
    moovFirst,
    fragmented,
    hasFree,
    hasColr,
    hasBtrt,
    hasMetadata,
    durationSec,
    timescale,
    bitrateBps,
    fileBitrateBps,
    tracks,
    video,
    audio,
  };
}

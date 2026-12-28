"use strict";
/**
 * Codec CFGZ/CFG1 for `dat/config.bin` (Rain Frontier Launcher / client.exe 1.2.9).
 * Mirrors the 48-byte launcher settings buffer to BOTH section id=1 and section id=3
 * (preserving GAME_OPTION_ID=2 untouched) so Christmas 1.2.9 client.exe honors all
 * Launcher display mode, resolution, font, and audio settings.
 */
const fs = require("fs");
const path = require("path");

const LAUNCHER_SETTING_ID = 1;
const GAME_OPTION_ID = 2;
const CHRISTMAS_SETTING_ID = 3;
const LAUNCHER_SETTING_SIZE = 48; // 12 x uint32 LE

const SETTING_FIELDS = [
  "screenMode",
  "fullscreenMode",
  "resolutionWidth",
  "resolutionHeight",
  "graphicsVer",
  "muteGame",
  "mainVolume",
  "inactiveVolume",
  "minimizeVolume",
  "sampleRate",
  "sndBufferSize",
  "latinFont",
];

function fnv1a32(buf) {
  let h = 0x811c9dc5;
  for (let i = 0; i < buf.length; i++) {
    h ^= buf[i];
    h = Math.imul(h, 0x01000193) >>> 0;
  }
  return h >>> 0;
}

const KEY_SEED = fnv1a32(Buffer.from("mhf-config-v1", "ascii"));

function xorStream(buf) {
  let st = KEY_SEED;
  const out = Buffer.from(buf);
  for (let i = 0; i < out.length; i++) {
    st = (st ^ ((st << 13) >>> 0)) >>> 0;
    st = (st ^ (st >>> 17)) >>> 0;
    st = (st ^ ((st << 5) >>> 0)) >>> 0;
    out[i] ^= st & 0xff;
  }
  return out;
}

function lznt1Store(raw) {
  const chunks = [];
  for (let off = 0; off < raw.length; off += 4096) {
    const slice = raw.subarray(off, Math.min(off + 4096, raw.length));
    const hdr = Buffer.alloc(2);
    hdr.writeUInt16LE(0x3000 | (slice.length - 1), 0);
    chunks.push(hdr, slice);
  }
  return Buffer.concat(chunks);
}

function xpressDecompress(data, expectedLen) {
  const out = [];
  let sp = 0, ind = 0, indBit = 0, nibIdx = -1;
  while (sp < data.length && (!expectedLen || out.length < expectedLen)) {
    if (indBit === 0) {
      if (sp + 4 > data.length) break;
      ind = data.readUInt32LE(sp);
      sp += 4;
      indBit = 32;
    }
    indBit--;
    if (((ind >>> indBit) & 1) === 0) {
      out.push(data[sp++]);
    } else {
      if (sp + 2 > data.length) return null;
      const tok = data.readUInt16LE(sp);
      sp += 2;
      const off = (tok >>> 3) + 1;
      let len = tok & 7;
      if (len === 7) {
        if (nibIdx < 0) {
          if (sp >= data.length) return null;
          nibIdx = sp;
          len = data[sp++] & 0x0f;
        } else {
          len = data[nibIdx] >>> 4;
          nibIdx = -1;
        }
        if (len === 15) {
          if (sp >= data.length) return null;
          len = data[sp++];
          if (len === 255) {
            if (sp + 2 > data.length) return null;
            len = data.readUInt16LE(sp);
            sp += 2;
            if (len === 0) {
              if (sp + 4 > data.length) return null;
              len = data.readUInt32LE(sp);
              sp += 4;
            }
            if (len < 7) return null;
            len -= 7;
          } else {
            len += 15;
          }
        }
        len += 7;
      }
      len += 3;
      if (off <= 0 || off > out.length) return null;
      if (expectedLen && out.length + len > expectedLen) return null;
      for (let j = 0; j < len; j++) out.push(out[out.length - off]);
    }
  }
  return Buffer.from(out);
}

function lznt1Decompress(data, expectedLen) {
  const out = [];
  let pos = 0;
  while (pos + 2 <= data.length) {
    const hdr = data.readUInt16LE(pos);
    pos += 2;
    if (hdr === 0) break;
    const clen = (hdr & 0x0fff) + 1;
    const end = Math.min(pos + clen, data.length);
    if ((hdr & 0x8000) === 0) {
      for (; pos < end; pos++) {
        out.push(data[pos]);
        if (expectedLen && out.length > expectedLen) return null;
      }
      continue;
    }
    const chunkStart = out.length;
    while (pos < end) {
      const flags = data[pos++];
      for (let bit = 0; bit < 8 && pos < end; bit++) {
        if ((flags & (1 << bit)) === 0) {
          out.push(data[pos++]);
          if (expectedLen && out.length > expectedLen) return null;
        } else {
          if (pos + 2 > end) return null;
          const tok = data.readUInt16LE(pos);
          pos += 2;
          let dispBits = 4;
          let k = out.length - chunkStart - 1;
          while (k >= 0x10) {
            dispBits++;
            k >>= 1;
          }
          const lenMask = (1 << (16 - dispBits)) - 1;
          const length = (tok & lenMask) + 3;
          const dist = (tok >>> (16 - dispBits)) + 1;
          if (dist <= 0 || dist > out.length - chunkStart) return null;
          if (expectedLen && out.length + length > expectedLen) return null;
          for (let j = 0; j < length; j++) out.push(out[out.length - dist]);
        }
      }
    }
    if (expectedLen && out.length > expectedLen) return null;
  }
  return Buffer.from(out);
}

function parseConfigBin(buf) {
  if (!Buffer.isBuffer(buf) || buf.length < 24) return null;
  if (buf.subarray(0, 4).toString("ascii") !== "CFGZ") return null;
  const ver = buf.readUInt32LE(4);
  const codec = buf.readUInt32LE(8);
  const rawSize = buf.readUInt32LE(12);
  const cmpSize = buf.readUInt32LE(16);
  const expectedHash = buf.readUInt32LE(20);
  if (ver !== 1 || (codec !== 1 && codec !== 2) || rawSize > 8 * 1024 * 1024) return null;
  if (24 + cmpSize > buf.length) return null;
  const dec = xorStream(buf.subarray(24, 24 + cmpSize));
  const raw = codec === 1 ? xpressDecompress(dec, rawSize) : lznt1Decompress(dec, rawSize);
  if (!raw || raw.length !== rawSize) return null;
  if (fnv1a32(raw) !== expectedHash) return null;
  if (raw.length < 16 || raw.subarray(0, 4).toString("ascii") !== "CFG1") return null;
  if (raw.readUInt32LE(4) !== 1) return null;
  const count = raw.readUInt32LE(8);
  if (count > 64 || 16 + count * 16 > raw.length) return null;
  const sections = new Map();
  for (let i = 0; i < count; i++) {
    const o = 16 + i * 16;
    const id = raw.readUInt32LE(o);
    const off = raw.readUInt32LE(o + 4);
    const sz = raw.readUInt32LE(o + 8);
    const h = raw.readUInt32LE(o + 12);
    if (sections.has(id) || off < 16 + count * 16 || off + sz > raw.length) return null;
    const sec = raw.subarray(off, off + sz);
    if (fnv1a32(sec) !== h) return null;
    sections.set(id, Buffer.from(sec));
  }
  return sections;
}

function encodeConfigBin(sections) {
  const ids = [...sections.keys()].sort((a, b) => a - b);
  const dirSize = 16 + ids.length * 16;
  let totalSize = dirSize;
  for (const id of ids) totalSize += sections.get(id).length;
  const raw = Buffer.alloc(totalSize);
  raw.write("CFG1", 0, "ascii");
  raw.writeUInt32LE(1, 4);
  raw.writeUInt32LE(ids.length, 8);
  raw.writeUInt32LE(0, 12);
  let cursor = dirSize;
  ids.forEach((id, i) => {
    const data = sections.get(id);
    const o = 16 + i * 16;
    raw.writeUInt32LE(id, o);
    raw.writeUInt32LE(cursor, o + 4);
    raw.writeUInt32LE(data.length, o + 8);
    raw.writeUInt32LE(fnv1a32(data), o + 12);
    data.copy(raw, cursor);
    cursor += data.length;
  });
  const stored = lznt1Store(raw);
  const enc = xorStream(stored);
  const hdr = Buffer.alloc(24);
  hdr.write("CFGZ", 0, "ascii");
  hdr.writeUInt32LE(1, 4);
  hdr.writeUInt32LE(2, 8);
  hdr.writeUInt32LE(raw.length, 12);
  hdr.writeUInt32LE(enc.length, 16);
  hdr.writeUInt32LE(fnv1a32(raw), 20);
  return Buffer.concat([hdr, enc]);
}

function defaultGameSet() {
  return {
    screenMode: 2,
    fullscreenMode: 2,
    resolutionWidth: 1280,
    resolutionHeight: 720,
    graphicsVer: 0,
    muteGame: 0,
    mainVolume: 100,
    inactiveVolume: 100,
    minimizeVolume: 100,
    sampleRate: 48000,
    sndBufferSize: 2048,
    latinFont: 1,
  };
}

function decodeLauncherSetting(buf) {
  const out = defaultGameSet();
  if (!Buffer.isBuffer(buf) || buf.length < LAUNCHER_SETTING_SIZE) return out;
  SETTING_FIELDS.forEach((k, i) => {
    out[k] = buf.readUInt32LE(i * 4);
  });
  return out;
}

function encodeLauncherSetting(obj) {
  const src = { ...defaultGameSet(), ...(obj || {}) };
  const buf = Buffer.alloc(LAUNCHER_SETTING_SIZE);
  SETTING_FIELDS.forEach((k, i) => {
    const v = Number(src[k]);
    buf.writeUInt32LE((Number.isFinite(v) && v > 0 ? Math.trunc(v) : 0) >>> 0, i * 4);
  });
  return buf;
}

function readLauncherSettingsFromFile(gameFolder) {
  if (!gameFolder) return null;
  try {
    const p = path.join(gameFolder, "dat", "config.bin");
    if (!fs.existsSync(p)) return null;
    const sections = parseConfigBin(fs.readFileSync(p));
    if (!sections) return null;
    const buf = sections.get(LAUNCHER_SETTING_ID) || sections.get(CHRISTMAS_SETTING_ID);
    if (!buf) return null;
    return decodeLauncherSetting(buf);
  } catch (_) {
    return null;
  }
}

function writeLauncherSettingsToFile(gameFolder, gameSet) {
  if (!gameFolder) return false;
  const datDir = path.join(gameFolder, "dat");
  const p = path.join(datDir, "config.bin");
  const tmp = p + "." + process.pid + ".part";
  try {
    fs.mkdirSync(datDir, { recursive: true });
    let sections = null;
    if (fs.existsSync(p)) {
      const existing = fs.readFileSync(p);
      try { sections = parseConfigBin(existing); } catch (_) {}
      if (!sections && existing.length) return false;
    }
    if (!sections) sections = new Map();
    const old1 = sections.get(LAUNCHER_SETTING_ID);
    if (old1 && old1.length !== LAUNCHER_SETTING_SIZE) return false;
    const encoded = encodeLauncherSetting(gameSet);
    sections.set(LAUNCHER_SETTING_ID, encoded);
    // Keep Christmas 1.2.9 client.exe section id=3 synchronized with Launcher settings!
    const old3 = sections.get(CHRISTMAS_SETTING_ID);
    if (!old3 || old3.length === LAUNCHER_SETTING_SIZE) {
      sections.set(CHRISTMAS_SETTING_ID, Buffer.from(encoded));
    }
    const out = encodeConfigBin(sections);
    fs.writeFileSync(tmp, out);
    fs.renameSync(tmp, p);
    return true;
  } catch (_) {
    try { fs.unlinkSync(tmp); } catch (__) {}
    return false;
  }
}

module.exports = {
  LAUNCHER_SETTING_ID,
  GAME_OPTION_ID,
  CHRISTMAS_SETTING_ID,
  LAUNCHER_SETTING_SIZE,
  SETTING_FIELDS,
  fnv1a32,
  defaultGameSet,
  parseConfigBin,
  encodeConfigBin,
  decodeLauncherSetting,
  encodeLauncherSetting,
  readLauncherSettingsFromFile,
  writeLauncherSettingsToFile,
};

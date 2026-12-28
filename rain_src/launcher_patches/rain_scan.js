"use strict";
const fs = require("fs");
const path = require("path");
const { personal } = require("./rain_catalog");

const CACHE_FILE = path.join(process.env.HOME || ".", ".rain_verify_cache.json");
const CACHE_VERSION = 1;

// Fast table-driven CRC32 (matches standard IEEE 802.3 CRC32)
const CRC_TABLE = new Uint32Array(256);
for (let i = 0; i < 256; i++) {
  let c = i;
  for (let j = 0; j < 8; j++) c = (c & 1) ? (0xEDB88320 ^ (c >>> 1)) : (c >>> 1);
  CRC_TABLE[i] = c >>> 0;
}

function crc32Stream(filePath) {
  return new Promise((resolve, reject) => {
    let crc = 0xFFFFFFFF;
    const s = fs.createReadStream(filePath, { highWaterMark: 1024 * 1024 });
    s.on("data", (buf) => {
      for (let i = 0; i < buf.length; i++) {
        crc = CRC_TABLE[(crc ^ buf[i]) & 0xFF] ^ (crc >>> 8);
      }
    });
    s.on("end", () => resolve((crc ^ 0xFFFFFFFF) >>> 0));
    s.on("error", reject);
  });
}

let diskCache = null;
function loadCache(root) {
  if (diskCache && diskCache.root === root) return diskCache.map;
  const map = new Map();
  try {
    if (fs.existsSync(CACHE_FILE)) {
      const raw = JSON.parse(fs.readFileSync(CACHE_FILE, "utf8"));
      if (raw && raw.version === CACHE_VERSION && raw.root === root && raw.files && typeof raw.files === "object") {
        for (const [k, v] of Object.entries(raw.files)) {
          if (typeof v === "string") map.set(k, v);
        }
      }
    }
  } catch (_) {}
  diskCache = { root, map, dirty: false };
  return map;
}

function saveCache(root, map) {
  if (!diskCache || diskCache.root !== root || !diskCache.dirty) return;
  const tmp = CACHE_FILE + "." + process.pid + ".tmp";
  try {
    const files = {};
    for (const [k, v] of map.entries()) files[k] = v;
    fs.writeFileSync(tmp, JSON.stringify({ version: CACHE_VERSION, root, updatedAt: Date.now(), files }));
    fs.renameSync(tmp, CACHE_FILE);
    diskCache.dirty = false;
  } catch (_) {
    try { fs.unlinkSync(tmp); } catch (__) {}
  }
}

async function current(file) {
  const s = await fs.promises.lstat(file, { bigint: true });
  if (!s.isFile() || s.size > BigInt(Number.MAX_SAFE_INTEGER)) return { error: "not-file" };
  return { size: Number(s.size), stamp: [s.dev, s.ino, s.size, s.mtimeNs, s.ctimeNs].join("/") };
}

/**
 * Persistent stat-fingerprint cache for Rain Frontier Start Game verification.
 * - Unchanged files (exact dev/ino/size/mtimeNs/ctimeNs match) skip re-reading bytes
 *   on Start Game (~1-2s instead of minutes over Android /sdcard FUSE).
 * - Any new, missing, resized, or modified file is hashed immediately with CRC32.
 * - Explicit Repair passes useCache=false to always re-hash every file from disk.
 */
function begin(root, entries, read = null, useCache = true) {
  const files = entries
    .filter((e) => e.crc32 !== undefined && e.size && !personal.has(e.path))
    .sort((a, b) => b.size - a.size);
  const cache = loadCache(root);
  const job = {
    root,
    started: Date.now(),
    results: new Map(),
    done: 0,
    total: files.length,
    bytes: 0,
    totalBytes: files.reduce((n, e) => n + e.size, 0),
    stopped: false,
    notify: null,
    read,
    useCache,
  };

  let next = 0;
  async function worker() {
    while (!job.stopped && next < files.length) {
      const entry = files[next++];
      const rel = entry.path;
      const full = path.join(root, rel);
      try {
        const info = await current(full);
        if (!info.error && info.size === entry.size) {
          const cached = useCache ? cache.get(rel) : null;
          const expectedSuffix = ":" + info.stamp;
          if (cached && cached.endsWith(expectedSuffix)) {
            const cachedCrc = Number(cached.split(":")[0]);
            if (cachedCrc === entry.crc32) {
              job.results.set(rel, cached);
              job.done++;
              job.bytes += entry.size;
              if (job.notify) job.notify(job.done, job.total);
              continue;
            }
          }
          const actual = typeof read === "function"
            ? Number(String(await read(full) || "").split(":")[0])
            : await crc32Stream(full);
          const after = await current(full);
          if (!after.error && after.stamp === info.stamp && Number.isFinite(actual)) {
            const val = actual + ":" + after.stamp;
            job.results.set(rel, val);
            if (actual === entry.crc32) {
              cache.set(rel, val);
              diskCache.dirty = true;
            } else {
              cache.delete(rel);
              diskCache.dirty = true;
            }
          }
        } else {
          cache.delete(rel);
          diskCache.dirty = true;
        }
      } catch (_) {
        cache.delete(rel);
        diskCache.dirty = true;
      }
      job.done++;
      job.bytes += entry.size;
      if (job.notify) job.notify(job.done, job.total);
    }
  }

  const workers = process.env.M4_LOW_RAM === "1" ? 2 : 6;
  job.ready = Promise.all(Array.from({ length: workers }, worker))
    .then(() => { saveCache(root, cache); })
    .catch(() => {
      job.stopped = true;
      job.results.clear();
    });
  return job;
}

async function digest(job, name, info, fallback) {
  const file = path.join(job.root, name);
  const previous = job.results.get(name);
  if (previous && info.stamp && previous.endsWith(":" + info.stamp)) {
    return Number(previous.split(":")[0]);
  }
  const actual = await fallback(file, info.size);
  const after = await current(file);
  if (after.error || after.size !== info.size) {
    throw Error("File changed during verification: " + name);
  }
  const cache = loadCache(job.root);
  cache.set(name, actual + ":" + after.stamp);
  diskCache.dirty = true;
  saveCache(job.root, cache);
  return actual;
}

module.exports = { begin, current, digest, available: true };

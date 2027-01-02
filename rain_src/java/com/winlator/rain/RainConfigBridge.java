package com.winlator.rain;

import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileReader;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Reads Rain Frontier Launcher settings from <gameFolder>/dat/config.bin (CFGZ v1)
 * — preferring section id=3 (Christmas 1.2.9) and falling back to section id=1 and mhf.ini.
 * Ensures the native Launcher's Display Mode, Resolution, and Font settings directly drive Client.
 */
public final class RainConfigBridge {
    private static final String TAG = "RainConfigBridge";

    public final int screenMode;      // 0=Windowed, 1=Exclusive Fullscreen, 2=Borderless
    public final int fullscreenMode;  // 1=Exclusive Fullscreen, 2=Borderless
    public final int width;
    public final int height;
    public final int graphicsVer;
    public final int muteGame;
    public final int mainVolume;
    public final int sampleRate;
    public final int sndBufferSize;
    public final int latinFont;       // 0=MS Gothic, 1=Consolas
    public final boolean useMonitorRes;
    public final String source;

    private RainConfigBridge(int screenMode, int fullscreenMode, int width, int height,
                             int graphicsVer, int muteGame, int mainVolume,
                             int sampleRate, int sndBufferSize, int latinFont,
                             boolean useMonitorRes, String source) {
        this.screenMode = screenMode;
        this.fullscreenMode = fullscreenMode;
        this.width = width;
        this.height = height;
        this.graphicsVer = graphicsVer;
        this.muteGame = muteGame;
        this.mainVolume = mainVolume;
        this.sampleRate = sampleRate;
        this.sndBufferSize = sndBufferSize;
        this.latinFont = latinFont;
        this.useMonitorRes = useMonitorRes;
        this.source = source;
    }

    public boolean isFullscreenOrBorderless() {
        return screenMode == 1 || screenMode == 2;
    }

    public static RainConfigBridge read(String gameFolder) {
        int[] vals = null;
        String src = "default";

        if (gameFolder != null && !gameFolder.isEmpty()) {
            File cfg = new File(gameFolder, "dat/config.bin");
            if (cfg.isFile() && cfg.length() >= 24 && cfg.length() <= 65536) {
                try {
                    vals = readConfigBin(cfg);
                    if (vals != null) src = "config.bin";
                } catch (Throwable t) {
                    Log.w(TAG, "config.bin parse skipped: " + t.getMessage());
                }
            }
            if (vals == null) {
                vals = readMhfIni(new File(gameFolder, "mhf.ini"));
                if (vals != null) src = "mhf.ini";
            }
        }

        if (vals == null) {
            vals = new int[]{2, 2, 1280, 720, 0, 0, 100, 100, 100, 48000, 2048, 1};
        }

        int w = vals[2] >= 640 && vals[2] <= 4096 ? vals[2] : 1280;
        int h = vals[3] >= 480 && vals[3] <= 4096 ? vals[3] : 720;
        int sm = (vals[0] >= 0 && vals[0] <= 2) ? vals[0] : 2;
        int fm = (vals[1] == 1 || vals[1] == 2) ? vals[1] : 2;
        int font = (vals[11] == 0 || vals[11] == 1) ? vals[11] : 1;
        boolean useMonitorRes = gameFolder != null && readUseMonitorRes(new File(gameFolder, "mhf.ini"));

        RainConfigBridge out = new RainConfigBridge(
                sm, fm, w, h, vals[4], vals[5], vals[6], vals[9], vals[10], font, useMonitorRes, src);
        Log.i(TAG, "Loaded (" + src + "): mode=" + sm + " fsType=" + fm
                + " res=" + w + "x" + h + " useMonitorRes=" + useMonitorRes
                + " latinFont=" + (font == 1 ? "Consolas" : "MS Gothic"));
        return out;
    }

    private static int fnv1a32(byte[] data, int off, int len) {
        int h = 0x811c9dc5;
        for (int i = off; i < off + len; i++) {
            h ^= (data[i] & 0xFF);
            h *= 0x01000193;
        }
        return h;
    }

    private static byte[] readAll(File f) throws IOException {
        byte[] buf = new byte[(int) f.length()];
        try (FileInputStream in = new FileInputStream(f)) {
            int pos = 0;
            while (pos < buf.length) {
                int r = in.read(buf, pos, buf.length - pos);
                if (r < 0) break;
                pos += r;
            }
        }
        return buf;
    }

    private static void xorStream(byte[] data) {
        int state = fnv1a32("mhf-config-v1".getBytes(), 0, 13);
        if (state == 0) state = 0x9E3779B9;
        for (int i = 0; i < data.length; i++) {
            state ^= (state << 13);
            state ^= (state >>> 17);
            state ^= (state << 5);
            data[i] ^= (byte) (state & 0xFF);
        }
    }

    /** Minimal XPRESS (codec=1) decoder matching config_bin.js. */
    private static byte[] xpressDecompress(byte[] data, int rawSize) {
        byte[] out = new byte[rawSize];
        int sp = 0, dp = 0, ind = 0, indBit = 0, nibIdx = -1;
        while (sp < data.length && dp < rawSize) {
            if (indBit == 0) {
                if (sp + 4 > data.length) break;
                ind = (data[sp] & 0xFF) | ((data[sp + 1] & 0xFF) << 8)
                        | ((data[sp + 2] & 0xFF) << 16) | ((data[sp + 3] & 0xFF) << 24);
                sp += 4;
                indBit = 32;
            }
            indBit--;
            if (((ind >>> indBit) & 1) == 0) {
                out[dp++] = data[sp++];
            } else {
                if (sp + 2 > data.length) return null;
                int tok = (data[sp] & 0xFF) | ((data[sp + 1] & 0xFF) << 8);
                sp += 2;
                int off = (tok >>> 3) + 1;
                int len = tok & 7;
                if (len == 7) {
                    if (nibIdx < 0) {
                        if (sp >= data.length) return null;
                        nibIdx = sp;
                        len = data[sp++] & 0x0F;
                    } else {
                        len = (data[nibIdx] & 0xFF) >>> 4;
                        nibIdx = -1;
                    }
                    if (len == 15) {
                        if (sp >= data.length) return null;
                        len = data[sp++] & 0xFF;
                        if (len == 255) {
                            if (sp + 2 > data.length) return null;
                            len = (data[sp] & 0xFF) | ((data[sp + 1] & 0xFF) << 8);
                            sp += 2;
                            if (len == 0) {
                                if (sp + 4 > data.length) return null;
                                len = (data[sp] & 0xFF) | ((data[sp + 1] & 0xFF) << 8)
                                        | ((data[sp + 2] & 0xFF) << 16) | ((data[sp + 3] & 0xFF) << 24);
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
                if (off <= 0 || off > dp || dp + len > rawSize) return null;
                for (int k = 0; k < len; k++) out[dp] = out[dp++ - off];
            }
        }
        return out;
    }

    /** Minimal LZNT1 decoder matching config_bin.js (handles stored + compressed chunks). */
    private static byte[] lznt1Decompress(byte[] src, int rawSize) {
        byte[] out = new byte[rawSize];
        int sp = 0, dp = 0;
        while (sp + 2 <= src.length && dp < rawSize) {
            int header = (src[sp] & 0xFF) | ((src[sp + 1] & 0xFF) << 8);
            sp += 2;
            if (header == 0) break;
            int chunkLen = (header & 0x0FFF) + 1;
            boolean compressed = (header & 0x8000) != 0;
            int end = Math.min(src.length, sp + chunkLen);
            if (!compressed) {
                int copy = Math.min(end - sp, rawSize - dp);
                System.arraycopy(src, sp, out, dp, copy);
                sp = end;
                dp += copy;
            } else {
                int chunkStart = dp;
                while (sp < end && dp < rawSize) {
                    int flags = src[sp++] & 0xFF;
                    for (int bit = 0; bit < 8 && sp < end && dp < rawSize; bit++) {
                        if ((flags & (1 << bit)) == 0) {
                            out[dp++] = src[sp++];
                        } else {
                            if (sp + 2 > end) return null;
                            int token = (src[sp] & 0xFF) | ((src[sp + 1] & 0xFF) << 8);
                            sp += 2;
                            int pos = dp - chunkStart;
                            int lShift = 4;
                            int mask = 0x10;
                            while (pos > mask && lShift < 12) {
                                lShift++;
                                mask <<= 1;
                            }
                            int dispBits = lShift;
                            int lenBits = 16 - dispBits;
                            int lenMask = (1 << lenBits) - 1;
                            int length = (token & lenMask) + 3;
                            int offset = (token >>> lenBits) + 1;
                            for (int k = 0; k < length && dp < rawSize; k++) {
                                int srcIdx = dp - offset;
                                out[dp++] = (srcIdx >= 0 && srcIdx < dp) ? out[srcIdx] : 0;
                            }
                        }
                    }
                }
                sp = end;
            }
        }
        return out;
    }

    private static int[] readConfigBin(File file) throws IOException {
        byte[] rawFile = readAll(file);
        if (rawFile.length < 24) return null;
        if (rawFile[0] != 'C' || rawFile[1] != 'F' || rawFile[2] != 'G' || rawFile[3] != 'Z') {
            return null;
        }
        ByteBuffer hdr = ByteBuffer.wrap(rawFile).order(ByteOrder.LITTLE_ENDIAN);
        int codec = hdr.getInt(8);
        int rawSize = hdr.getInt(12);
        int cmpSize = hdr.getInt(16);
        if (rawSize < 16 || rawSize > 65536 || cmpSize <= 0 || 24 + cmpSize > rawFile.length) {
            return null;
        }
        byte[] payload = new byte[cmpSize];
        System.arraycopy(rawFile, 24, payload, 0, cmpSize);
        xorStream(payload);

        byte[] inner;
        if (codec == 1) {
            inner = xpressDecompress(payload, rawSize);
        } else if (codec == 2) {
            inner = lznt1Decompress(payload, rawSize);
        } else if (codec == 0) {
            inner = payload;
        } else {
            return null;
        }
        if (inner == null || inner.length < 16) return null;
        if (inner[0] != 'C' || inner[1] != 'F' || inner[2] != 'G' || inner[3] != '1') return null;

        ByteBuffer bb = ByteBuffer.wrap(inner).order(ByteOrder.LITTLE_ENDIAN);
        int count = bb.getInt(8);
        byte[] sec1 = null;
        byte[] sec3 = null;
        for (int i = 0; i < count; i++) {
            int entryOff = 16 + i * 16;
            if (entryOff + 16 > inner.length) break;
            int id = bb.getInt(entryOff);
            int off = bb.getInt(entryOff + 4);
            int sz = bb.getInt(entryOff + 8);
            if (off < 0 || sz < 48 || off + sz > inner.length) continue;
            byte[] data = new byte[sz];
            System.arraycopy(inner, off, data, 0, sz);
            if (id == 1) sec1 = data;
            else if (id == 3) sec3 = data;
        }
        // Prefer section 1 (written by Launcher) when present and kept in sync with section 3.
        byte[] chosen = sec1 != null ? sec1 : sec3;
        if (chosen == null) return null;
        ByteBuffer s = ByteBuffer.wrap(chosen).order(ByteOrder.LITTLE_ENDIAN);
        int[] out = new int[12];
        for (int i = 0; i < 12; i++) out[i] = s.getInt(i * 4);
        return out;
    }

    private static int[] readMhfIni(File ini) {
        if (!ini.isFile()) return null;
        int[] out = new int[]{2, 2, 1280, 720, 0, 0, 100, 100, 100, 48000, 2048, 1};
        String section = "";
        boolean any = false;
        try (BufferedReader br = new BufferedReader(new FileReader(ini))) {
            String line;
            while ((line = br.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith(";") || line.startsWith("#")) continue;
                if (line.startsWith("[") && line.endsWith("]")) {
                    section = line.substring(1, line.length() - 1).trim().toUpperCase();
                    continue;
                }
                int eq = line.indexOf('=');
                if (eq <= 0) continue;
                String k = line.substring(0, eq).trim().toUpperCase();
                String v = line.substring(eq + 1).trim();
                try {
                    int n = Integer.parseInt(v);
                    if ("SCREEN".equals(section)) {
                        if ("SCREEN_MODE".equals(k)) { out[0] = n; any = true; }
                        else if ("RESOLUTION_W".equals(k)) { out[2] = n; any = true; }
                        else if ("RESOLUTION_H".equals(k)) { out[3] = n; any = true; }
                    } else if ("VIDEO".equals(section)) {
                        if ("GRAPHICS_VER".equals(k)) { out[4] = n; any = true; }
                    } else if ("SOUND".equals(section)) {
                        if ("MUTE_GAME".equals(k)) { out[5] = n; any = true; }
                        else if ("MAIN_VOLUME".equals(k)) { out[6] = n; any = true; }
                    }
                } catch (NumberFormatException ignored) {}
            }
        } catch (IOException e) {
            return null;
        }
        return any ? out : null;
    }

    private static boolean readUseMonitorRes(File ini) {
        if (!ini.isFile()) return false;
        String section = "";
        try (BufferedReader br = new BufferedReader(new FileReader(ini))) {
            String line;
            while ((line = br.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith(";") || line.startsWith("#")) continue;
                if (line.startsWith("[") && line.endsWith("]")) {
                    section = line.substring(1, line.length() - 1).trim().toUpperCase();
                    continue;
                }
                if (!"SCREEN".equals(section)) continue;
                int eq = line.indexOf('=');
                if (eq <= 0) continue;
                String k = line.substring(0, eq).trim().toUpperCase();
                if ("USE_MONITOR_RES".equals(k)) {
                    String v = line.substring(eq + 1).trim();
                    return "1".equals(v) || "true".equalsIgnoreCase(v);
                }
            }
        } catch (IOException ignored) {}
        return false;
    }
}

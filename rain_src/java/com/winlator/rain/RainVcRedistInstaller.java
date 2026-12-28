package com.winlator.rain;

import android.content.Context;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.zip.Inflater;

/**
 * License-clean Microsoft Visual C++ 2015-2022 x86 runtime installer.
 * Downloads official https://aka.ms/vs/17/release/vc_redist.x86.exe directly from Microsoft
 * on first run and extracts the 11 x86 DLLs from the WiX Burn MSZIP CABs (cab1.cab -> a10)
 * in pure Java (zero bundled Microsoft DLLs in the APK!).
 */
public final class RainVcRedistInstaller {
    private static final String TAG = "RainVcRedist";
    public static final String OFFICIAL_URL = "https://aka.ms/vs/17/release/vc_redist.x86.exe";
    private static final String[] REQUIRED_DLLS = {
            "concrt140.dll", "msvcp140.dll", "msvcp140_1.dll", "msvcp140_2.dll",
            "msvcp140_atomic_wait.dll", "msvcp140_codecvt_ids.dll",
            "vcamp140.dll", "vccorlib140.dll", "vcomp140.dll",
            "vcruntime140.dll", "vcruntime140_threads.dll"
    };

    private static final class CabEntry {
        final String name;
        final int size;
        final int offset;
        CabEntry(String name, int size, int offset) {
            this.name = name;
            this.size = size;
            this.offset = offset;
        }
    }

    private RainVcRedistInstaller() {}

    /** Ensures all 11 VC++ 14.44+ x86 DLLs exist in targetDir (using local cache or official download). */
    public static boolean ensureInstalled(Context context, File targetDir) {
        if (!targetDir.isDirectory() && !targetDir.mkdirs()) return false;

        // 1. Check if targetDir already has valid 14.44+ DLLs
        File check = new File(targetDir, "msvcp140.dll");
        if (check.isFile() && check.length() >= 400_000L && new File(targetDir, "vcruntime140_threads.dll").isFile()) {
            return true;
        }

        // 2. Check app-private cache (<filesDir>/vc1444/) first
        File cacheDir = new File(context.getFilesDir(), "vc1444");
        if (copyFromCache(cacheDir, targetDir) >= 10) {
            Log.i(TAG, "Installed VC++ x86 DLLs from local cache");
            return true;
        }

        // 3. Download official Microsoft vc_redist.x86.exe & extract in pure Java
        File tmpExe = new File(context.getCacheDir(), "vc_redist.x86.exe");
        try {
            showToast(context, "Downloading Microsoft Visual C++ runtime (one-time)...");
            Log.i(TAG, "Downloading official Microsoft vc_redist.x86.exe...");
            if (!downloadOfficial(tmpExe)) {
                Log.e(TAG, "Download failed from " + OFFICIAL_URL);
                showToast(context, "VC++ download failed — check internet and retry Start Game");
                return false;
            }
            if (!cacheDir.isDirectory()) cacheDir.mkdirs();
            int extracted = extractFromExe(tmpExe, cacheDir);
            Log.i(TAG, "Extracted " + extracted + " official VC++ x86 DLLs into cache");
            if (extracted >= 10) {
                return copyFromCache(cacheDir, targetDir) >= 10;
            }
            return false;
        } catch (Throwable t) {
            Log.e(TAG, "VC++ auto-install failed: " + t.getMessage(), t);
            showToast(context, "VC++ setup failed: " + t.getMessage());
            return false;
        } finally {
            //noinspection ResultOfMethodCallIgnored
            tmpExe.delete();
        }
    }

    private static void showToast(final Context ctx, final String msg) {
        try {
            new android.os.Handler(android.os.Looper.getMainLooper()).post(
                    () -> android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_LONG).show());
        } catch (Throwable ignored) {}
    }

    /** Public helper for unit/host verification against a local vc_redist.x86.exe file. */
    public static int extractFromExe(File exeFile, File outDir) throws IOException {
        byte[] exeBytes = readAll(exeFile);
        List<int[]> cabs = findMscfCabs(exeBytes);
        byte[] a10 = null;
        for (int[] c : cabs) {
            int start = c[0];
            int len = c[1];
            byte[] cab = slice(exeBytes, start, len);
            List<CabEntry> entries = parseCabEntries(cab);
            if (containsEntry(entries, "a10")) {
                a10 = extractMszipEntry(cab, "a10");
                break;
            }
        }
        if (a10 == null) throw new IOException("a10 CAB payload not found in vc_redist.x86.exe");

        if (!outDir.isDirectory() && !outDir.mkdirs()) {
            throw new IOException("Cannot create output dir: " + outDir);
        }
        byte[] allPayload = decompressAllMszip(a10);
        List<CabEntry> innerEntries = parseCabEntries(a10);
        int count = 0;
        for (CabEntry e : innerEntries) {
            String lower = e.name.toLowerCase(Locale.US);
            String dllName = lower.endsWith("_x86") ? lower.substring(0, lower.length() - 4) : lower;
            if (!isRequiredDll(dllName)) continue;
            if (e.offset < 0 || e.size <= 0 || e.offset + e.size > allPayload.length) continue;
            File dst = new File(outDir, dllName);
            try (FileOutputStream fos = new FileOutputStream(dst)) {
                fos.write(allPayload, e.offset, e.size);
            }
            count++;
        }
        return count;
    }

    private static boolean isRequiredDll(String name) {
        for (String req : REQUIRED_DLLS) if (req.equals(name)) return true;
        return false;
    }

    private static int copyFromCache(File cacheDir, File targetDir) {
        if (!cacheDir.isDirectory()) return 0;
        int copied = 0;
        for (String name : REQUIRED_DLLS) {
            File src = new File(cacheDir, name);
            if (!src.isFile() || src.length() == 0) continue;
            File dst = new File(targetDir, name);
            try (InputStream in = new FileInputStream(src);
                 OutputStream out = new FileOutputStream(dst)) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                copied++;
            } catch (IOException ignored) {}
        }
        return copied;
    }

    private static boolean downloadOfficial(File dst) throws IOException {
        String urlStr = OFFICIAL_URL;
        for (int hops = 0; hops < 6; hops++) {
            HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(10_000);
            conn.setReadTimeout(30_000);
            conn.setRequestProperty("User-Agent", "RainFrontier-Android");
            int code = conn.getResponseCode();
            if (code == HttpURLConnection.HTTP_MOVED_PERM || code == HttpURLConnection.HTTP_MOVED_TEMP
                    || code == HttpURLConnection.HTTP_SEE_OTHER || code == 307 || code == 308) {
                urlStr = conn.getHeaderField("Location");
                conn.disconnect();
                if (urlStr == null || urlStr.isEmpty()) return false;
                continue;
            }
            if (code != HttpURLConnection.HTTP_OK) {
                conn.disconnect();
                return false;
            }
            try (InputStream in = conn.getInputStream();
                 OutputStream out = new FileOutputStream(dst)) {
                byte[] buf = new byte[32768];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            } finally {
                conn.disconnect();
            }
            return dst.isFile() && dst.length() > 5_000_000L;
        }
        return false;
    }

    private static List<int[]> findMscfCabs(byte[] data) {
        List<int[]> res = new ArrayList<>();
        ByteBuffer bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i <= data.length - 36; i++) {
            if (data[i] == 'M' && data[i + 1] == 'S' && data[i + 2] == 'C' && data[i + 3] == 'F') {
                int cbCab = bb.getInt(i + 8);
                byte vMin = data[i + 24];
                byte vMaj = data[i + 25];
                int cFld = bb.getShort(i + 26) & 0xFFFF;
                int cFil = bb.getShort(i + 28) & 0xFFFF;
                if (cbCab > 0 && cbCab <= data.length - i && vMaj == 1 && vMin == 3
                        && cFld > 0 && cFld < 50 && cFil > 0 && cFil < 500) {
                    res.add(new int[]{i, cbCab});
                    i += 3;
                }
            }
        }
        return res;
    }

    private static List<CabEntry> parseCabEntries(byte[] cab) {
        ByteBuffer bb = ByteBuffer.wrap(cab).order(ByteOrder.LITTLE_ENDIAN);
        int coffFiles = bb.getInt(16);
        int cFil = bb.getShort(28) & 0xFFFF;
        List<CabEntry> list = new ArrayList<>(cFil);
        int fo = coffFiles;
        for (int i = 0; i < cFil && fo + 16 < cab.length; i++) {
            int cbFile = bb.getInt(fo);
            int uoff = bb.getInt(fo + 4);
            fo += 16;
            int end = fo;
            while (end < cab.length && cab[end] != 0) end++;
            String name = new String(cab, fo, end - fo);
            fo = end + 1;
            list.add(new CabEntry(name, cbFile, uoff));
        }
        return list;
    }

    private static boolean containsEntry(List<CabEntry> entries, String name) {
        for (CabEntry e : entries) if (e.name.equalsIgnoreCase(name)) return true;
        return false;
    }

    private static byte[] extractMszipEntry(byte[] cab, String target) throws IOException {
        List<CabEntry> entries = parseCabEntries(cab);
        CabEntry found = null;
        for (CabEntry e : entries) {
            if (e.name.equalsIgnoreCase(target)) { found = e; break; }
        }
        if (found == null) throw new IOException("CAB entry not found: " + target);
        byte[] all = decompressMszipUpTo(cab, found.offset + found.size);
        return slice(all, found.offset, found.size);
    }

    private static byte[] decompressAllMszip(byte[] cab) throws IOException {
        return decompressMszipUpTo(cab, Integer.MAX_VALUE);
    }

    private static byte[] decompressMszipUpTo(byte[] cab, int maxBytes) throws IOException {
        ByteBuffer bb = ByteBuffer.wrap(cab).order(ByteOrder.LITTLE_ENDIAN);
        int flags = bb.getShort(30) & 0xFFFF;
        int off = 36;
        if ((flags & 4) != 0) {
            int cbHdr = bb.getShort(off) & 0xFFFF;
            off += 4 + cbHdr;
        }
        int coff = bb.getInt(off);
        int cCF = bb.getShort(off + 4) & 0xFFFF;
        int typeC = bb.getShort(off + 6) & 0xFFFF;
        if (typeC != 1) throw new IOException("Unsupported CAB compression type: " + typeC);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] dict = new byte[0];
        byte[] buf = new byte[32768];
        int pos = coff;
        for (int i = 0; i < cCF && pos + 8 <= cab.length; i++) {
            int cbData = bb.getShort(pos + 4) & 0xFFFF;
            int cbUncomp = bb.getShort(pos + 6) & 0xFFFF;
            pos += 8;
            if (pos + cbData > cab.length) break;
            if (cbData < 2 || cab[pos] != 'C' || cab[pos + 1] != 'K') {
                throw new IOException("Invalid MSZIP block signature at block " + i);
            }
            Inflater inf = new Inflater(true);
            try {
                if (dict.length > 0) inf.setDictionary(dict);
                inf.setInput(cab, pos + 2, cbData - 2);
                ByteArrayOutputStream chunk = new ByteArrayOutputStream(cbUncomp);
                while (!inf.finished()) {
                    int r = inf.inflate(buf);
                    if (r > 0) {
                        chunk.write(buf, 0, r);
                    } else if (inf.needsDictionary() && dict.length > 0) {
                        inf.setDictionary(dict);
                    } else if (inf.needsInput()) {
                        break;
                    }
                }
                byte[] cb = chunk.toByteArray();
                out.write(cb);
                byte[] full = out.toByteArray();
                int dlen = Math.min(32768, full.length);
                dict = new byte[dlen];
                System.arraycopy(full, full.length - dlen, dict, 0, dlen);
                if (out.size() >= maxBytes) break;
            } catch (Exception e) {
                throw new IOException("MSZIP inflate error at block " + i + ": " + e.getMessage(), e);
            } finally {
                inf.end();
            }
            pos += cbData;
        }
        return out.toByteArray();
    }

    private static byte[] readAll(File f) throws IOException {
        byte[] b = new byte[(int) f.length()];
        try (FileInputStream in = new FileInputStream(f)) {
            int pos = 0;
            while (pos < b.length) {
                int r = in.read(b, pos, b.length - pos);
                if (r < 0) break;
                pos += r;
            }
        }
        return b;
    }

    private static byte[] slice(byte[] src, int off, int len) {
        byte[] dst = new byte[len];
        System.arraycopy(src, off, dst, 0, len);
        return dst;
    }
}

package com.winlator.rain;

import android.content.Context;
import android.content.res.AssetManager;
import android.util.Log;

import com.winlator.cmod.container.Container;
import com.winlator.cmod.core.FileUtils;
import com.winlator.cmod.core.WineRegistryEditor;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Automatic per-container Proton/Wine runtime setup for Rain Frontier (Ludashi Bionic + ARM64EC).
 */
public final class RainRuntimeSetup {
    private static final String TAG = "RainRuntimeSetup";
    private static final String SETUP_VERSION = "rain-ludashi-rt-v2";

    private static final String[] VC1444_OVERRIDES = {
            "msvcp140", "msvcp140_1", "msvcp140_2",
            "msvcp140_atomic_wait", "msvcp140_codecvt_ids",
            "vcruntime140", "vcruntime140_threads",
            "concrt140", "vcamp140", "vccorlib140", "vcomp140"
    };

    private RainRuntimeSetup() {}

    public static void ensureReady(Context context, Container container, String rainRootDir) {
        if (container == null) return;
        String stamp = container.getExtra("rainSetupVersion");
        File wineDir = new File(container.getRootDir(), ".wine");
        File driveC = new File(wineDir, "drive_c");
        File syswow64 = new File(driveC, "windows/syswow64");
        File system32 = new File(driveC, "windows/system32");
        File fontsDir = new File(driveC, "windows/Fonts");
        File msvcpCheck = new File(syswow64.isDirectory() ? syswow64 : system32, "msvcp140.dll");
        File ipaCheck = new File(fontsDir, "ipag.ttf");
        boolean needSetup = !SETUP_VERSION.equals(stamp)
                || msvcpCheck.length() < 400000L
                || ipaCheck.length() < 1000000L;

        if (!needSetup) {
            ensureBorderlessWindow(wineDir);
            return;
        }

        Log.i(TAG, "Running Rain Ludashi runtime setup (" + SETUP_VERSION + ") for container " + container.id);
        boolean vcOk = RainVcRedistInstaller.ensureInstalled(context, syswow64.isDirectory() ? syswow64 : system32);
        boolean fontOk = installFonts(context, fontsDir, rainRootDir);
        applyRegistryOverrides(wineDir, fontOk);
        ensureXidiPriorityInMhfIni(rainRootDir != null ? new File(rainRootDir, "Client").getAbsolutePath() : null);

        if (vcOk) {
            container.putExtra("rainSetupVersion", SETUP_VERSION);
            container.saveData();
        }
    }

    public static void ensureGamepadFixInstalled(Context context, String gameDir) {
        if (gameDir == null || gameDir.isEmpty()) return;
        File dir = new File(gameDir);
        if (!dir.isDirectory()) return;
        String[] files = {"dinput.dll", "dinput8.dll", "xidi.ini", "keyconfig.cfg"};
        AssetManager am = context.getAssets();
        int copied = 0;
        for (String name : files) {
            File dst = new File(dir, name);
            boolean needCopy = !dst.isFile() || dst.length() == 0;
            if (!needCopy && "keyconfig.cfg".equals(name)) {
                try {
                    String head = FileUtils.readString(dst);
                    if (head != null && !head.contains("0001FFFF-0000-0000-5849-444956430000")) {
                        needCopy = true;
                        Log.i(TAG, "Installing Xidi keyconfig.cfg (replaced default/non-Xidi layout)");
                    }
                } catch (Throwable ignored) {}
            }
            if (!needCopy) continue;
            try (InputStream in = am.open("gamepad_fix/" + name);
                 OutputStream out = new FileOutputStream(dst)) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                copied++;
            } catch (IOException e) {
                Log.w(TAG, "gamepad_fix copy skipped for " + name + ": " + e.getMessage());
            }
        }
        if (copied > 0) {
            Log.i(TAG, "Auto-installed " + copied + " Gamepad Fix (Xidi) file(s) into " + gameDir);
        }
        ensureXidiPriorityInMhfIni(gameDir);
    }

    public static void ensureXidiPriorityInMhfIni(String gameDir) {
        if (gameDir == null || gameDir.isEmpty()) return;
        File ini = new File(gameDir, "mhf.ini");
        if (!ini.isFile()) return;
        try {
            String raw = FileUtils.readString(ini);
            if (raw == null || !raw.contains("[GAMEPAD_PRIORITY]")) return;
            String xidi1 = "00=0001FFFF-0000-0000-5849-444956430000 1 Xidi Virtual Controller";
            if (raw.contains(xidi1)) return;
            String[] lines = raw.split("\n");
            StringBuilder sb = new StringBuilder();
            boolean inPrio = false;
            for (String line : lines) {
                String clean = line.replace("\r", "");
                if (clean.trim().equalsIgnoreCase("[GAMEPAD_PRIORITY]")) {
                    inPrio = true;
                    sb.append(clean).append("\r\n");
                    sb.append("00=0001FFFF-0000-0000-5849-444956430000 1 Xidi Virtual Controller\r\n");
                    sb.append("01=0002FFFF-0000-0000-5849-444956430000 2 Xidi Virtual Controller\r\n");
                    sb.append("02=0003FFFF-0000-0000-5849-444956430000 3 Xidi Virtual Controller\r\n");
                    sb.append("03=0004FFFF-0000-0000-5849-444956430000 4 Xidi Virtual Controller\r\n");
                    continue;
                }
                if (inPrio) {
                    if (clean.trim().startsWith("[")) inPrio = false;
                    else continue;
                }
                sb.append(clean).append("\r\n");
            }
            FileUtils.writeString(ini, sb.toString());
            Log.i(TAG, "Set mhf.ini [GAMEPAD_PRIORITY] slot 00 = 1 Xidi Virtual Controller");
        } catch (Throwable t) {
            Log.w(TAG, "ensureXidiPriorityInMhfIni failed: " + t.getMessage());
        }
    }

    public static void killOrphanWineProcesses() {
        int myUid = android.os.Process.myUid();
        int myPid = android.os.Process.myPid();
        File procDir = new File("/proc");
        File[] entries = procDir.listFiles();
        if (entries == null) return;
        String[] targets = {
                "wineserver", "winhandler.exe", "client.exe", "explorer.exe",
                "services.exe", "winedevice.exe", "plugplay.exe", "rpcss.exe",
                "svchost.exe", "start.exe"
        };
        int killed = 0;
        for (File entry : entries) {
            String name = entry.getName();
            if (name.isEmpty() || !Character.isDigit(name.charAt(0))) continue;
            int pid;
            try { pid = Integer.parseInt(name); } catch (NumberFormatException e) { continue; }
            if (pid <= 1 || pid == myPid) continue;
            try {
                String status = FileUtils.readString(new File(entry, "status"));
                if (status == null || !status.contains("\nUid:\t" + myUid + "\t")) continue;
                File cmdFile = new File(entry, "cmdline");
                byte[] buf = new byte[512];
                int n;
                try (FileInputStream in = new FileInputStream(cmdFile)) {
                    n = in.read(buf);
                }
                if (n <= 0) continue;
                StringBuilder sb = new StringBuilder(n);
                for (int i = 0; i < n; i++) {
                    sb.append(buf[i] == 0 ? ' ' : (char) (buf[i] & 0xFF));
                }
                String cmd = sb.toString().toLowerCase();
                boolean match = false;
                for (String t : targets) {
                    if (cmd.contains(t)) { match = true; break; }
                }
                if (match) {
                    android.os.Process.killProcess(pid);
                    killed++;
                }
            } catch (Throwable ignored) {}
        }
        if (killed > 0) {
            Log.i(TAG, "Killed " + killed + " orphaned Wine/client process(es)");
        }
    }

    /** Returns true ONLY when an actual client.exe process owned by this UID is running.
     *  Checks /proc/<pid>/comm and argv[0] (NOT full cmdline!) so start.exe, explorer.exe,
     *  and winhandler.exe — which carry "client.exe" in their arguments — never match. */
    public static boolean isClientExeRunning() {
        int myUid = android.os.Process.myUid();
        File procDir = new File("/proc");
        File[] entries = procDir.listFiles();
        if (entries == null) return false;
        byte[] buf = new byte[512];
        for (File entry : entries) {
            String name = entry.getName();
            if (name.isEmpty() || !Character.isDigit(name.charAt(0))) continue;
            try {
                String status = FileUtils.readString(new File(entry, "status"));
                if (status == null || !status.contains("\nUid:\t" + myUid + "\t")) continue;

                // 1) Check /proc/<pid>/comm (exact executable name, e.g. "client.exe")
                String comm = FileUtils.readString(new File(entry, "comm"));
                if (comm != null && comm.trim().equalsIgnoreCase("client.exe")) {
                    return true;
                }

                // 2) Fallback: check ONLY argv[0] (bytes before the first NUL in cmdline)
                int n;
                try (FileInputStream in = new FileInputStream(new File(entry, "cmdline"))) {
                    n = in.read(buf);
                }
                if (n <= 0) continue;
                int end = n;
                for (int i = 0; i < n; i++) {
                    if (buf[i] == 0) { end = i; break; }
                }
                String argv0 = new String(buf, 0, end, java.nio.charset.StandardCharsets.UTF_8)
                        .trim().toLowerCase(java.util.Locale.ENGLISH);
                if (argv0.equals("client.exe")
                        || argv0.endsWith("\\client.exe")
                        || argv0.endsWith("/client.exe")) {
                    return true;
                }
            } catch (Throwable ignored) {}
        }
        return false;
    }

    private static boolean installFonts(Context context, File fontsDir, String rainRootDir) {
        if (!fontsDir.isDirectory() && !fontsDir.mkdirs()) return false;
        boolean ok = false;

        // Clean up tall fallback fonts from v1 (DroidSansMono 1.164 & NotoSansCJK 1.448 clipped E->F, Q->C!)
        File oldConsolas = new File(fontsDir, "rain_consolas.ttf");
        if (oldConsolas.exists()) oldConsolas.delete();
        File oldGothic = new File(fontsDir, "rain_msgothic.ttc");
        if (oldGothic.exists()) oldGothic.delete();

        // 1. Optional user-supplied real Windows Consolas / MS Gothic from Rain Frontier/Fonts/
        File monoSrc = firstExisting(
                rainRootDir != null ? new File(rainRootDir, "Fonts/consolas.ttf") : null,
                rainRootDir != null ? new File(rainRootDir, "Fonts/Consolas.ttf") : null
        );
        if (monoSrc != null) {
            File dst = new File(fontsDir, "consolas.ttf");
            if (copyIfNeeded(monoSrc, dst)) {
                dst.setReadable(true, false);
                ok = true;
            }
        }

        File cjkSrc = firstExisting(
                rainRootDir != null ? new File(rainRootDir, "Fonts/msgothic.ttc") : null,
                rainRootDir != null ? new File(rainRootDir, "Fonts/MS Gothic.ttc") : null
        );
        if (cjkSrc != null) {
            File dst = new File(fontsDir, "msgothic.ttc");
            if (copyIfNeeded(cjkSrc, dst)) {
                dst.setReadable(true, false);
                ok = true;
            }
        }

        // 2. Always install bundled IPA Gothic (ipag.ttf, IPA Font License v1.0):
        //    exact 1.000 line-height ratio + exact 0.500em ASCII / 1.000em Japanese cell widths
        //    matching MS Gothic (zero bottom/descender clipping, zero uneven spacing!).
        File ipaDst = new File(fontsDir, "ipag.ttf");
        if (!ipaDst.isFile() || ipaDst.length() < 1000000L) {
            File tmp = new File(fontsDir, "ipag.ttf.tmp");
            try (InputStream in = context.getAssets().open("fonts/ipag.ttf");
                 OutputStream out = new FileOutputStream(tmp)) {
                byte[] buf = new byte[32768];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                tmp.setReadable(true, false);
                if (ipaDst.exists()) ipaDst.delete();
                if (tmp.renameTo(ipaDst)) {
                    ok = true;
                    Log.i(TAG, "Installed bundled IPA Gothic (ipag.ttf, " + ipaDst.length() + " bytes)");
                }
            } catch (IOException e) {
                FileUtils.delete(tmp);
                Log.w(TAG, "ipag.ttf extract failed: " + e.getMessage());
            }
        } else {
            ok = true;
        }
        return ok;
    }

    private static void applyRegistryOverrides(File wineDir, boolean fontsReady) {
        File userReg = new File(wineDir, "user.reg");
        boolean hasCustomConsolas = new File(wineDir, "drive_c/windows/Fonts/consolas.ttf").exists();
        boolean hasCustomGothic = new File(wineDir, "drive_c/windows/Fonts/msgothic.ttc").exists();
        boolean hasIpa = new File(wineDir, "drive_c/windows/Fonts/ipag.ttf").exists();
        String cjkFile = hasCustomGothic ? "msgothic.ttc" : (hasIpa ? "ipag.ttf" : "rain_msgothic.ttc");
        String monoFile = hasCustomConsolas ? "consolas.ttf" : cjkFile;
        String cjkTarget = hasCustomGothic ? "MS Gothic" : "IPAGothic";
        String monoTarget = hasCustomConsolas ? "Consolas" : cjkTarget;

        try (WineRegistryEditor reg = new WineRegistryEditor(userReg)) {
            for (String dll : VC1444_OVERRIDES) {
                reg.setStringValue("Software\\Wine\\DllOverrides", dll, "native,builtin");
            }
            // Xidi DirectInput wrapper overrides
            reg.setStringValue("Software\\Wine\\DllOverrides", "dinput", "native,builtin");
            reg.setStringValue("Software\\Wine\\DllOverrides", "dinput8", "native,builtin");

            reg.setStringValue("Software\\Wine\\X11 Driver", "Decorated", "N");
            reg.setStringValue("Software\\Wine\\X11 Driver", "Managed", "N");
            reg.setStringValue("Control Panel\\Desktop", "FontSmoothing", "2");
            reg.setDwordValue("Control Panel\\Desktop", "FontSmoothingType", 1);

            if (fontsReady) {
                reg.setStringValue("Software\\Wine\\Fonts\\Replacements", "Consolas", monoTarget);
                reg.setStringValue("Software\\Wine\\Fonts\\Replacements", "MS Gothic", cjkTarget);
                reg.setStringValue("Software\\Wine\\Fonts\\Replacements", "MS PGothic", cjkTarget);
                reg.setStringValue("Software\\Wine\\Fonts\\Replacements", "MS UI Gothic", cjkTarget);
                reg.setStringValue("Software\\Wine\\Fonts\\Replacements", "\uff2d\uff33 \u30b4\u30b7\u30c3\u30af", cjkTarget);
                reg.setStringValue("Software\\Wine\\Fonts\\Replacements", "\uff2d\uff33 \uff30\u30b4\u30b7\u30c3\u30af", cjkTarget);
            }
        } catch (Throwable t) {
            Log.e(TAG, "user.reg update failed: " + t.getMessage(), t);
        }

        if (fontsReady) {
            File sysReg = new File(wineDir, "system.reg");
            try (WineRegistryEditor reg = new WineRegistryEditor(sysReg)) {
                String subKey = "Software\\Microsoft\\Windows NT\\CurrentVersion\\FontSubstitutes";
                reg.setStringValue(subKey, "Consolas", monoTarget);
                reg.setStringValue(subKey, "MS Gothic", cjkTarget);
                reg.setStringValue(subKey, "MS PGothic", cjkTarget);
                reg.setStringValue(subKey, "MS UI Gothic", cjkTarget);
                reg.setStringValue(subKey, "\uff2d\uff33 \u30b4\u30b7\u30c3\u30af", cjkTarget);
                reg.setStringValue(subKey, "\uff2d\uff33 \uff30\u30b4\u30b7\u30c3\u30af", cjkTarget);

                String[] fontKeys = {
                        "Software\\Microsoft\\Windows NT\\CurrentVersion\\Fonts",
                        "Software\\Wow6432Node\\Microsoft\\Windows NT\\CurrentVersion\\Fonts"
                };
                for (String fontsKey : fontKeys) {
                    reg.setStringValue(fontsKey, "IPAGothic (TrueType)", cjkFile);
                    reg.setStringValue(fontsKey, "Consolas (TrueType)", monoFile);
                    reg.setStringValue(fontsKey, "MS Gothic (TrueType)", cjkFile);
                    reg.setStringValue(fontsKey, "MS PGothic (TrueType)", cjkFile);
                    reg.setStringValue(fontsKey, "MS UI Gothic (TrueType)", cjkFile);
                    if (hasIpa) reg.setStringValue(fontsKey, "IPA\u30b4\u30b7\u30c3\u30af (TrueType)", "ipag.ttf");
                }
            } catch (Throwable t) {
                Log.e(TAG, "system.reg font update failed: " + t.getMessage(), t);
            }
        }
    }

    private static void ensureBorderlessWindow(File wineDir) {
        File userReg = new File(wineDir, "user.reg");
        if (!userReg.isFile()) return;
        try (WineRegistryEditor reg = new WineRegistryEditor(userReg)) {
            reg.setStringValue("Software\\Wine\\X11 Driver", "Decorated", "N");
            reg.setStringValue("Software\\Wine\\X11 Driver", "Managed", "N");
        } catch (Throwable t) {
            Log.w(TAG, "ensureBorderlessWindow skipped: " + t.getMessage());
        }
    }

    private static File firstExisting(File... files) {
        for (File f : files) {
            if (f != null && f.isFile() && f.length() > 0) return f;
        }
        return null;
    }

    private static boolean copyIfNeeded(File src, File dst) {
        if (dst.isFile() && dst.length() == src.length()) return true;
        File tmp = new File(dst.getParentFile(), dst.getName() + ".tmp");
        try (InputStream in = new FileInputStream(src);
             OutputStream out = new FileOutputStream(tmp)) {
            byte[] buf = new byte[32768];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } catch (IOException e) {
            FileUtils.delete(tmp);
            return false;
        }
        if (dst.exists()) dst.delete();
        return tmp.renameTo(dst);
    }
}

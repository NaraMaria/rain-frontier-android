package com.winlator.rain;

import android.app.ActivityManager;
import android.content.Context;
import android.os.Build;
import android.util.DisplayMetrics;
import android.util.Log;

import com.winlator.cmod.box64.Box64Preset;
import com.winlator.cmod.container.Container;
import com.winlator.cmod.contents.AdrenotoolsManager;
import com.winlator.cmod.core.DefaultVersion;
import com.winlator.cmod.core.GPUInformation;
import com.winlator.cmod.fexcore.FEXCorePreset;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Universal GPU / Chipset / RAM / CPU auto-detection for Rain Frontier (Bionic + ARM64EC).
 * Supports:
 *   - Adreno 6xx/7xx/8xx: Turnip 27.0.0 + DXVK 2.4.1 (native D3D8)
 *   - ARM Mali / Immortalis (MediaTek Helio/Dimensity, etc.):
 *       Android 12+ (API 31+): JimVulkan PanVK 27.0.0 (MIT, Vulkan 1.3.370) + DXVK 2.4.1
 *       Android 11- (API <31): System Vulkan + DXVK 1.10.3 / WineD3D
 *   - Adreno 5xx/legacy, Samsung Xclipse (RDNA), PowerVR, Generic: optimal safe fallbacks
 *   - Custom AdrenoTools driver (.zip) override selectable from Dashboard
 *   - Full safe performance tuning (FEXCore PERFORMANCE, big.LITTLE WoW64 pinning,
 *     STAGING_SHARED_MEMORY, DXVK_ASYNC, DXVK_GPLASYNCCACHE, mailbox WSI, ADPF boost)
 */
public final class RainDeviceProfile {
    private static final String TAG = "RainDeviceProfile";
    public static final String PANVK_DRIVER_ID = "mali-panvk27";

    public final String gpuRenderer;
    public final String gpuVendor;
    public final int totalRamMb;
    public final int cpuCores;
    public final int fastCores;
    public final String family;
    public final String graphicsDriver;
    public final String graphicsDriverConfig;
    public final String defaultWrapperId;
    public final String driverLabelName;
    public final String dxWrapper;
    public final String dxWrapperConfig;
    public final String dxLabelName;
    public final String screenSize;
    public final int width;
    public final int height;
    public final String fexPreset;
    public final String box64Preset;
    public final String envVars;
    public final String cpuList;
    public final String cpuListWoW64;

    private RainDeviceProfile(
            String gpuRenderer, String gpuVendor,
            int totalRamMb, int cpuCores, int fastCores, String family,
            String graphicsDriver, String graphicsDriverConfig,
            String defaultWrapperId, String driverLabelName,
            String dxWrapper, String dxWrapperConfig, String dxLabelName,
            String screenSize, int width, int height,
            String fexPreset, String box64Preset,
            String envVars, String cpuList, String cpuListWoW64) {
        this.gpuRenderer = gpuRenderer;
        this.gpuVendor = gpuVendor;
        this.totalRamMb = totalRamMb;
        this.cpuCores = cpuCores;
        this.fastCores = fastCores;
        this.family = family;
        this.graphicsDriver = graphicsDriver;
        this.graphicsDriverConfig = graphicsDriverConfig;
        this.defaultWrapperId = defaultWrapperId;
        this.driverLabelName = driverLabelName;
        this.dxWrapper = dxWrapper;
        this.dxWrapperConfig = dxWrapperConfig;
        this.dxLabelName = dxLabelName;
        this.screenSize = screenSize;
        this.width = width;
        this.height = height;
        this.fexPreset = fexPreset;
        this.box64Preset = box64Preset;
        this.envVars = envVars;
        this.cpuList = cpuList;
        this.cpuListWoW64 = cpuListWoW64;
    }

    public static RainDeviceProfile detect(Context context) {
        String renderer = safe(GPUInformation.getRenderer(null, context));
        String lower = renderer.toLowerCase(Locale.ENGLISH);
        String vkVer = safe(GPUInformation.getVulkanVersion(null, context));
        int[] vkParts = parseVkVer(vkVer);
        boolean hasVk11 = (vkParts[0] > 1) || (vkParts[0] == 1 && vkParts[1] >= 1);
        boolean hasVk13 = (vkParts[0] > 1) || (vkParts[0] == 1 && vkParts[1] >= 3);
        boolean hasPanvk = false;
        try {
            AdrenotoolsManager atm = new AdrenotoolsManager(context);
            hasPanvk = Build.VERSION.SDK_INT >= 31 && atm.isFromResources(PANVK_DRIVER_ID);
        } catch (Throwable ignored) {}

        int totalRamMb = 4096;
        ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        if (am != null) {
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            if (mi.totalMem > 0) totalRamMb = (int) (mi.totalMem / (1024L * 1024L));
        }
        int cores = Math.max(2, Runtime.getRuntime().availableProcessors());
        String allCpuList = buildAllCpuList(cores);
        String fastCpuList = buildPerformanceCpuList(cores);
        int fastCount = Math.max(1, fastCpuList.split(",").length);
        int compilerThreads = Math.max(2, Math.min(4, fastCount / 2 + 1));

        DisplayMetrics dm = context.getResources().getDisplayMetrics();
        int dispW = Math.max(dm.widthPixels, dm.heightPixels);
        int dispH = Math.min(dm.widthPixels, dm.heightPixels);
        float aspect = dispH > 0 ? ((float) dispW / (float) dispH) : (16f / 9f);

        String family;
        String gfxDriver = "wrapper";
        String wrapperVer;
        String driverLabel;
        String dxWrap;
        String dxCfg;
        String dxLabel;
        String fexPreset;
        String boxPreset;
        StringBuilder env = new StringBuilder(
                "WRAPPER_MAX_IMAGE_COUNT=0 ZINK_DESCRIPTORS=lazy ZINK_DEBUG=compact "
                + "MESA_SHADER_CACHE_DISABLE=false MESA_SHADER_CACHE_MAX_SIZE=512MB mesa_glthread=true "
                + "DXVK_STATE_CACHE=1 DXVK_ASYNC=1 DXVK_GPLASYNCCACHE=1 "
                + "MESA_VK_WSI_PRESENT_MODE=mailbox MESA_VK_WSI_NATIVE_MEM_IMPORTED=1 "
                + "WINEESYNC=1 WINE_FAST_YIELD=0 WINE_LARGE_ADDRESS_AWARE=1 "
                + "STAGING_SHARED_MEMORY=1 WINE_OFFSCREEN_CHECK_MS=100 "
                + "PROTON_AUDIO_CONVERT=0 PROTON_VIDEO_CONVERT=0 PROTON_DEMUX=0 "
                + "LANG=ja_JP.UTF-8 LC_ALL=ja_JP.UTF-8");

        int adrenoNum = parseAdrenoModel(lower);
        if (adrenoNum >= 700) {
            family = "Qualcomm Adreno " + adrenoNum + " (Modern)";
            wrapperVer = DefaultVersion.WRAPPER_ADRENO;
            driverLabel = "Turnip 27.0.0";
            dxWrap = "dxvk+vkd3d";
            dxCfg = makeDxvkConfig("2.4.1", compilerThreads);
            dxLabel = "DXVK";
            fexPreset = FEXCorePreset.PERFORMANCE;
            boxPreset = Box64Preset.PERFORMANCE;
            env.append(" FD_MESA_DEBUG=hiprio,sysmem TU_DEBUG=noconform,sysmem");
        } else if (adrenoNum >= 600) {
            family = "Qualcomm Adreno " + adrenoNum;
            wrapperVer = DefaultVersion.WRAPPER_ADRENO;
            driverLabel = "Turnip 27.0.0";
            dxWrap = "dxvk+vkd3d";
            // DXVK 2.4.1 includes native D3D8 support.
            dxCfg = makeDxvkConfig("2.4.1", compilerThreads);
            dxLabel = "DXVK";
            fexPreset = FEXCorePreset.PERFORMANCE;
            boxPreset = Box64Preset.PERFORMANCE;
            env.append(" FD_MESA_DEBUG=hiprio,sysmem TU_DEBUG=noconform,sysmem");
        } else if (adrenoNum > 0) {
            family = "Qualcomm Adreno " + adrenoNum + " (Legacy)";
            wrapperVer = "System";
            driverLabel = "System Vulkan";
            dxWrap = hasVk11 ? "dxvk+vkd3d" : "wined3d";
            dxCfg = hasVk11 ? makeDxvkConfig("1.10.3", compilerThreads) : "";
            dxLabel = hasVk11 ? "DXVK" : "WineD3D";
            fexPreset = FEXCorePreset.COMPATIBILITY;
            boxPreset = Box64Preset.COMPATIBILITY;
        } else if (lower.contains("mali") || lower.contains("immortalis")) {
            family = lower.contains("immortalis") ? "ARM Immortalis" : "ARM Mali";
            if (hasPanvk) {
                // JimVulkan/mali-panvk v1.7.0 (MIT, Mesa 27.0.0-devel, Vulkan 1.3.370, API 31+)
                // Supports Bifrost JM (Helio G80/G85/G88/P65), Valhall JM (Helio G99), and CSF (Dimensity 8300/9300+/9400+).
                wrapperVer = PANVK_DRIVER_ID;
                driverLabel = "PanVK 27.0.0";
                dxWrap = "dxvk+vkd3d";
                dxCfg = makeDxvkConfig("2.4.1", compilerThreads);
                dxLabel = "DXVK";
                fexPreset = FEXCorePreset.PERFORMANCE;
                boxPreset = Box64Preset.PERFORMANCE;
            } else {
                wrapperVer = "System";
                driverLabel = "System Vulkan";
                if (hasVk13) {
                    dxWrap = "dxvk+vkd3d";
                    dxCfg = makeDxvkConfig("2.4.1", compilerThreads);
                    dxLabel = "DXVK";
                    fexPreset = FEXCorePreset.PERFORMANCE;
                    boxPreset = Box64Preset.PERFORMANCE;
                } else if (hasVk11) {
                    dxWrap = "dxvk+vkd3d";
                    dxCfg = makeDxvkConfig("1.10.3", compilerThreads);
                    dxLabel = "DXVK";
                    fexPreset = FEXCorePreset.INTERMEDIATE;
                    boxPreset = Box64Preset.INTERMEDIATE;
                } else {
                    dxWrap = "wined3d";
                    dxCfg = "";
                    dxLabel = "WineD3D";
                    fexPreset = FEXCorePreset.COMPATIBILITY;
                    boxPreset = Box64Preset.COMPATIBILITY;
                }
            }
        } else if (lower.contains("xclipse")) {
            family = "Samsung Xclipse (RDNA)";
            wrapperVer = "System";
            driverLabel = "System Vulkan";
            dxWrap = hasVk11 ? "dxvk+vkd3d" : "wined3d";
            dxCfg = hasVk13 ? makeDxvkConfig("2.4.1", compilerThreads)
                    : (hasVk11 ? makeDxvkConfig("1.10.3", compilerThreads) : "");
            dxLabel = hasVk11 ? "DXVK" : "WineD3D";
            fexPreset = FEXCorePreset.PERFORMANCE;
            boxPreset = Box64Preset.PERFORMANCE;
        } else if (lower.contains("powervr") || lower.contains("imagination") || lower.contains("rogue")) {
            family = "PowerVR / Imagination";
            wrapperVer = "System";
            driverLabel = "System Vulkan";
            dxWrap = "wined3d";
            dxCfg = "";
            dxLabel = "WineD3D";
            fexPreset = FEXCorePreset.STABILITY;
            boxPreset = Box64Preset.STABILITY;
        } else {
            family = "Generic (" + (renderer.isEmpty() ? Build.HARDWARE : renderer) + ")";
            wrapperVer = "System";
            driverLabel = "System Vulkan";
            dxWrap = hasVk11 ? "dxvk+vkd3d" : "wined3d";
            dxCfg = hasVk13 ? makeDxvkConfig("2.4.1", compilerThreads)
                    : (hasVk11 ? makeDxvkConfig("1.10.3", compilerThreads) : "");
            dxLabel = hasVk11 ? "DXVK" : "WineD3D";
            fexPreset = FEXCorePreset.COMPATIBILITY;
            boxPreset = Box64Preset.COMPATIBILITY;
        }

        String gfxCfg = buildGfxConfig(wrapperVer);

        int outW;
        int outH;
        if (totalRamMb <= 4400) {
            outH = 544;
            outW = aspect >= 1.95f ? 1200 : 960;
        } else {
            outH = 720;
            outW = 1280;
        }
        String screenSize = outW + "x" + outH;

        RainDeviceProfile p = new RainDeviceProfile(
                renderer, "", totalRamMb, cores, fastCount, family,
                gfxDriver, gfxCfg, wrapperVer, driverLabel,
                dxWrap, dxCfg, dxLabel,
                screenSize, outW, outH,
                fexPreset, boxPreset,
                env.toString(), allCpuList, fastCpuList);
        Log.i(TAG, "Auto-detected (Bionic): " + p.describe());
        return p;
    }

    public static String buildGfxConfig(String wrapperVer) {
        return "vulkanVersion=1.3"
                + ";version=" + (wrapperVer != null && !wrapperVer.isEmpty() ? wrapperVer : "System")
                + ";blacklistedExtensions="
                + ";maxDeviceMemory=0"
                + ";presentMode=mailbox"
                + ";syncFrame=0"
                + ";disablePresentWait=0"
                + ";resourceType=auto"
                + ";bcnEmulation=auto"
                + ";bcnEmulationType=compute"
                + ";bcnEmulationCache=0"
                + ";gpuName=Device";
    }

    public static String makeDxvkConfig(String dxvkVer, int compilerThreads) {
        return "version=" + dxvkVer
                + ",framerate=0,async=1,asyncCache=1"
                + ",vkd3dVersion=None,vkd3dLevel=12_1"
                + ",ddrawrapper=none,csmt=3"
                + ",gpuName=NVIDIA GeForce GTX 480"
                + ",videoMemorySize=2048"
                + ",strict_shader_math=1"
                + ",OffscreenRenderingMode=fbo"
                + ",renderer=gl"
                + ",maxFrameLatency=1"
                + ",compilerThreads=" + Math.max(2, Math.min(4, compilerThreads));
    }

    public String getRendererLabel(String drvPref, boolean safeMode) {
        if ("system".equals(drvPref) || "vortek".equals(drvPref)) {
            return "System Vulkan + " + dxLabelName;
        }
        if (drvPref != null && drvPref.startsWith("custom:")) {
            return "Custom (" + drvPref.substring(7) + ") + " + dxLabelName;
        }
        if ("custom".equals(drvPref)) {
            return "Custom (not set) + " + dxLabelName;
        }
        return driverLabelName + " + " + dxLabelName;
    }

    public void applyTo(Container container) {
        container.setGraphicsDriver(graphicsDriver);
        container.setGraphicsDriverConfig(graphicsDriverConfig);
        container.setDXWrapper(dxWrapper);
        container.setDXWrapperConfig(dxWrapperConfig);
        container.setAudioDriver("alsa-oboe");
        container.setScreenSize(screenSize);
        container.setEmulator("FEXCore");
        container.setFEXCoreVersion(DefaultVersion.FEXCORE);
        container.setFEXCorePreset(fexPreset);
        container.setBox64Version(DefaultVersion.WOWBOX64);
        container.setBox64Preset(box64Preset);
        container.setDesktopTheme("DARK,COLOR,#000000");
        container.setShowFPS(false);
        container.setEnvVars(envVars);
        container.setCPUList(cpuList);
        container.setCPUListWoW64(cpuListWoW64);
        container.setUseDisplayX(true);
        container.setDisplayXPerformanceMode(true);
        container.setDisplayXPresentMode("mailbox");
        container.setPerformanceBoost(true);
        container.setRendererPresentMode("mailbox");
        container.setStartupSelection(Container.STARTUP_SELECTION_ESSENTIAL);
    }

    public String describe() {
        return family + " | " + totalRamMb + " MB RAM | " + cpuCores + " cores"
                + " -> " + getRendererLabel("auto", false)
                + " | " + screenSize + " | FEXCore=" + fexPreset
                + " | WoW64=" + cpuListWoW64;
    }

    private static int[] parseVkVer(String ver) {
        Matcher m = Pattern.compile("(\\d+)\\.(\\d+)").matcher(ver);
        if (m.find()) {
            try {
                return new int[]{Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2))};
            } catch (NumberFormatException ignored) {}
        }
        return new int[]{1, 1};
    }

    private static int parseAdrenoModel(String lower) {
        Matcher m = Pattern.compile("adreno[^0-9]*([0-9]{3,4})").matcher(lower);
        if (!m.find()) return 0;
        try {
            return Integer.parseInt(m.group(1));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static String buildAllCpuList(int cores) {
        int n = Math.min(cores, 16);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) {
            if (i > 0) sb.append(',');
            sb.append(i);
        }
        return sb.toString();
    }

    private static String buildPerformanceCpuList(int cores) {
        int n = Math.min(cores, 16);
        long[] maxFreq = new long[n];
        long peak = 0;
        for (int i = 0; i < n; i++) {
            maxFreq[i] = readCpuMaxFreq(i);
            if (maxFreq[i] > peak) peak = maxFreq[i];
        }
        if (peak > 0) {
            StringBuilder fast = new StringBuilder();
            int count = 0;
            long threshold = (peak * 75L) / 100L;
            for (int i = 0; i < n; i++) {
                if (maxFreq[i] >= threshold) {
                    if (count > 0) fast.append(',');
                    fast.append(i);
                    count++;
                }
            }
            if (count >= 4) {
                Log.i(TAG, "CPU big.LITTLE affinity pinned to performance cores: " + fast);
                return fast.toString();
            }
        }
        return buildAllCpuList(cores);
    }

    private static long readCpuMaxFreq(int cpuIdx) {
        java.io.File f = new java.io.File("/sys/devices/system/cpu/cpu" + cpuIdx + "/cpufreq/cpuinfo_max_freq");
        if (!f.isFile()) return 0;
        try (java.io.BufferedReader br = new java.io.BufferedReader(new java.io.FileReader(f))) {
            String line = br.readLine();
            return line != null ? Long.parseLong(line.trim()) : 0;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static String safe(String s) {
        return s != null ? s.trim() : "";
    }
}

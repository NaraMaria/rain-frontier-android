#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
UP="$ROOT/upstream/winlator-ludashi"
APP="$UP/app"
MAIN="$APP/src/main"
RECOMP="${RAIN_ASSETS_ROOT:-${MHFZ_RECOMP_ROOT:-}}"
if [ -n "$RECOMP" ] && [ -d "$RECOMP/build" ]; then
  RECOMP_BUILD="$(ls -dt "$RECOMP"/build/android_apk.* 2>/dev/null | head -n 1 || true)"
else
  RECOMP_BUILD="${RECOMP:-}"
fi
# Dual-variant build target: "standard" (com.rainfrontier.android), "ludashi" (com.ludashi.benchmark), or "both" (default).
BUILD_TARGET="${1:-both}"
case "$BUILD_TARGET" in
  standard|ludashi|both) ;;
  *)
    echo "Usage: $0 [standard|ludashi|both]" >&2
    exit 1
    ;;
esac
PANVK_TZST="$ROOT/downloads/adrenotools-mali-panvk27.tzst"
PANVK_URL="https://github.com/JimVulkan/mali-panvk/releases/download/v1.7.0/mali-panvk-27.0.0-devel-r11.zip"
PANVK_SHA256="fb2ddaa2456988e458fc39ece5ede507729c22f138477f481e185d38596b8dc3"

if [ ! -d "$UP/.git" ]; then
  echo "ERROR: $UP missing. Clone StevenMXZ/Winlator-Ludashi first." >&2
  exit 1
fi
if [ -z "$RECOMP_BUILD" ] || [ ! -d "$RECOMP_BUILD/assets/launcher" ]; then
  echo "ERROR: Launcher assets directory not found. Set RAIN_ASSETS_ROOT to a prepared assets directory." >&2
  exit 1
fi

# Ensure MIT-licensed JimVulkan mali-panvk v1.7.0 driver (.tzst) is cached for Mali/Helio/Dimensity fallback
if [ ! -f "$PANVK_TZST" ]; then
  echo "[0/4] Fetching JimVulkan/mali-panvk v1.7.0 (MIT, Vulkan 1.3.370)..."
  mkdir -p "$ROOT/downloads"
  ZIP_TMP="$ROOT/downloads/mali-panvk-27.0.0-devel-r11.zip"
  curl -sL "$PANVK_URL" -o "$ZIP_TMP"
  echo "$PANVK_SHA256  $ZIP_TMP" | sha256sum -c -
  STAGE="$(mktemp -d)"
  unzip -q "$ZIP_TMP" -d "$STAGE"
  tar -C "$STAGE" -cf - . | zstd -19 -f -o "$PANVK_TZST"
  rm -rf "$STAGE"
fi

echo "[1/4] Syncing rain_src_ludashi/ + shared rain_src/ into upstream/winlator-ludashi (target=$BUILD_TARGET)..."
if [ ! -f "$MAIN/cpp/adrenotools/CMakeLists.txt" ]; then
  git -C "$UP" submodule update --init --recursive --depth 1
fi
git -C "$UP" checkout -- . 2>/dev/null || true
mkdir -p "$MAIN/java/com/winlator/rain" "$MAIN/cpp/rainlauncher" "$MAIN/jniLibs/arm64-v8a" "$MAIN/assets/launcher" "$MAIN/res/xml"

# Copy Bionic-adapted Java classes
cp -f "$ROOT/rain_src_ludashi/java/com/winlator/rain/"*.java "$MAIN/java/com/winlator/rain/"
# Copy pure-Java shared classes
cp -f "$ROOT/rain_src/java/com/winlator/rain/RainConfigBridge.java" "$MAIN/java/com/winlator/rain/"
cp -f "$ROOT/rain_src/java/com/winlator/rain/RainVcRedistInstaller.java" "$MAIN/java/com/winlator/rain/"

# Adapt RainDashboardDrawer.java for Bionic build (Auto/System/Custom drivers + GPL-3.0 credits)
python3 - "$ROOT/rain_src/java/com/winlator/rain/RainDashboardDrawer.java" "$MAIN/java/com/winlator/rain/RainDashboardDrawer.java" <<'PY'
import sys
src, dst = sys.argv[1], sys.argv[2]
s = open(src, "r", encoding="utf-8").read()
s = s.replace("import com.winlator.ControlsEditorActivity;", "import com.winlator.cmod.ControlsEditorActivity;")
s = s.replace("import com.winlator.ExternalControllerBindingsActivity;", "import com.winlator.cmod.ExternalControllerBindingsActivity;")
s = s.replace("import com.winlator.container.GraphicsDrivers;", "")
s = s.replace("GraphicsDrivers.TURNIP", '"turnip"')
s = s.replace("GraphicsDrivers.VORTEK", '"vortek"')
s = s.replace("Vortek (Vulkan)", "System Vulkan")
s = s.replace("new int[]{0xF7211E1C, 0xF7161413, 0xF7110F0E}", "new int[]{0xFF211E1C, 0xFF161413, 0xFF110F0E}")
s = s.replace("prefs.getBoolean(KEY_HUD_ENABLED, true)", "prefs.getBoolean(KEY_HUD_ENABLED, false)")
s = s.replace("prefs.getBoolean(KEY_HUD_FPS, true)", "prefs.getBoolean(KEY_HUD_FPS, false)")
s = s.replace("prefs.getBoolean(KEY_AUTO_HIDE_PAD, true)", "prefs.getBoolean(KEY_AUTO_HIDE_PAD, false)")
s = s.replace("Vortek + WineD3D", "System Vulkan + WineD3D")
s = s.replace(
    '    public static final String KEY_SAFE_MODE = "ov_safe_mode";',
    '    public static final String KEY_SAFE_MODE = "ov_safe_mode";\n    public static final String KEY_PAD_PROFILE_ID = "ov_pad_profile_id";'
)
s = s.replace(
    "void openImportLauncherExe();",
    "void openImportLauncherExe();\n        void openImportCustomDriver();\n        void toggleKeyboard();\n        void openImportLayout();\n        void onPadProfileChanged(int profileId);"
)
s = s.replace(
    "import com.winlator.cmod.ExternalControllerBindingsActivity;",
    "import com.winlator.cmod.ExternalControllerBindingsActivity;\nimport com.winlator.cmod.inputcontrols.ControlsProfile;\nimport com.winlator.cmod.inputcontrols.ExternalController;\nimport com.winlator.cmod.inputcontrols.InputControlsManager;"
)

old_map_btn = """            btnMap.setOnClickListener(v -> {
                close();
                activity.startActivity(new Intent(activity, ExternalControllerBindingsActivity.class));
            });"""
new_map_btn = """            btnMap.setOnClickListener(v -> {
                java.util.ArrayList<ExternalController> pads = ExternalController.getControllers();
                if (pads == null || pads.isEmpty()) {
                    Toast.makeText(activity, "Connect a Bluetooth or USB gamepad first to configure mapping.", Toast.LENGTH_SHORT).show();
                    return;
                }
                InputControlsManager icm = new InputControlsManager(activity);
                int activePadId = prefs.getInt(KEY_PAD_PROFILE_ID, 3);
                ControlsProfile prof = icm.getProfile(activePadId);
                if (prof == null) prof = icm.getProfile(3);
                if (prof == null) {
                    java.util.ArrayList<ControlsProfile> list = icm.getProfiles(true);
                    if (!list.isEmpty()) prof = list.get(0);
                }
                if (prof == null) {
                    Toast.makeText(activity, "No control profile available yet.", Toast.LENGTH_SHORT).show();
                    return;
                }
                close();
                Intent mi = new Intent(activity, ExternalControllerBindingsActivity.class);
                mi.putExtra("profile_id", prof.id);
                mi.putExtra("controller_id", pads.get(0).getId());
                activity.startActivity(mi);
            });"""
assert old_map_btn in s, "btnMap click block not found in RainDashboardDrawer.java"
s = s.replace(old_map_btn, new_map_btn, 1)

old_edit_btn = """            bEdit.setOnClickListener(v -> {
                close();
                host.openControlsEditor();
            });
            tabBody.addView(bEdit, rowLp);"""
new_edit_btn = """            InputControlsManager layoutIcm = new InputControlsManager(activity);
            final java.util.ArrayList<ControlsProfile> allProfiles = layoutIcm.getProfiles(true);
            int curProfId = prefs.getInt(KEY_PAD_PROFILE_ID, 3);
            ControlsProfile curProfTmp = layoutIcm.getProfile(curProfId);
            if (curProfTmp == null) curProfTmp = layoutIcm.getProfile(3);
            if (curProfTmp == null && !allProfiles.isEmpty()) curProfTmp = allProfiles.get(0);
            final ControlsProfile[] activeProfRef = {curProfTmp};

            LinearLayout rProf = makeGuildCard(d, true);
            rProf.addView(makeCardTitle("Layout Profile"));
            final TextView tProfName = makeCardDesc(d,
                    "Active: " + (activeProfRef[0] != null ? activeProfRef[0].getName() : "None"));
            rProf.addView(tProfName);

            LinearLayout pRow1 = new LinearLayout(activity);
            pRow1.setOrientation(LinearLayout.HORIZONTAL);
            pRow1.setPadding(0, Math.round(8 * d), 0, 0);

            Button bSwitch = makeRainPillBtn(d, "Switch", false);
            bSwitch.setTextSize(12f);
            bSwitch.setPadding(Math.round(10 * d), Math.round(8 * d), Math.round(10 * d), Math.round(8 * d));
            bSwitch.setOnClickListener(v -> {
                layoutIcm.loadProfiles(true);
                java.util.ArrayList<ControlsProfile> list = layoutIcm.getProfiles(true);
                if (list.isEmpty()) {
                    Toast.makeText(activity, "No layout profiles found.", Toast.LENGTH_SHORT).show();
                    return;
                }
                int selId = activeProfRef[0] != null ? activeProfRef[0].id : -1;
                CharSequence[] names = new CharSequence[list.size()];
                for (int i = 0; i < list.size(); i++) {
                    ControlsProfile cp = list.get(i);
                    names[i] = cp.getName() + (cp.id == selId ? " (Active)" : "");
                }
                new android.app.AlertDialog.Builder(activity)
                        .setTitle("Select Layout Profile")
                        .setItems(names, (dlg, which) -> {
                            ControlsProfile chosen = list.get(which);
                            activeProfRef[0] = chosen;
                            prefs.edit().putInt(KEY_PAD_PROFILE_ID, chosen.id).apply();
                            tProfName.setText("Active: " + chosen.getName());
                            host.onPadProfileChanged(chosen.id);
                            Toast.makeText(activity, "Layout: " + chosen.getName(), Toast.LENGTH_SHORT).show();
                        })
                        .show();
            });
            LinearLayout.LayoutParams pLp1 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            pLp1.rightMargin = Math.round(6 * d);
            pRow1.addView(bSwitch, pLp1);

            Button bDup = makeRainPillBtn(d, "Duplicate", false);
            bDup.setTextSize(12f);
            bDup.setPadding(Math.round(10 * d), Math.round(8 * d), Math.round(10 * d), Math.round(8 * d));
            bDup.setOnClickListener(v -> {
                ControlsProfile src = activeProfRef[0];
                if (src == null) {
                    Toast.makeText(activity, "No active profile to duplicate.", Toast.LENGTH_SHORT).show();
                    return;
                }
                layoutIcm.loadProfiles(true);
                ControlsProfile created = layoutIcm.duplicateProfile(src);
                if (created != null) {
                    activeProfRef[0] = created;
                    prefs.edit().putInt(KEY_PAD_PROFILE_ID, created.id).apply();
                    tProfName.setText("Active: " + created.getName());
                    host.onPadProfileChanged(created.id);
                    Toast.makeText(activity, "Created: " + created.getName(), Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(activity, "Could not duplicate profile.", Toast.LENGTH_SHORT).show();
                }
            });
            pRow1.addView(bDup, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            rProf.addView(pRow1);

            LinearLayout pRow2 = new LinearLayout(activity);
            pRow2.setOrientation(LinearLayout.HORIZONTAL);
            pRow2.setPadding(0, Math.round(6 * d), 0, 0);

            Button bImp = makeRainPillBtn(d, "Import (.icp)", false);
            bImp.setTextSize(12f);
            bImp.setPadding(Math.round(10 * d), Math.round(8 * d), Math.round(10 * d), Math.round(8 * d));
            bImp.setOnClickListener(v -> {
                close();
                host.openImportLayout();
            });
            LinearLayout.LayoutParams pLp2 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            pLp2.rightMargin = Math.round(6 * d);
            pRow2.addView(bImp, pLp2);

            Button bExp = makeRainPillBtn(d, "Export (.icp)", false);
            bExp.setTextSize(12f);
            bExp.setPadding(Math.round(10 * d), Math.round(8 * d), Math.round(10 * d), Math.round(8 * d));
            bExp.setOnClickListener(v -> {
                ControlsProfile src = activeProfRef[0];
                if (src == null) {
                    Toast.makeText(activity, "No active profile to export.", Toast.LENGTH_SHORT).show();
                    return;
                }
                File exported = layoutIcm.exportProfile(src);
                if (exported != null && exported.isFile()) {
                    Toast.makeText(activity, "Exported: " + exported.getAbsolutePath(), Toast.LENGTH_LONG).show();
                } else {
                    Toast.makeText(activity, "Export failed.", Toast.LENGTH_SHORT).show();
                }
            });
            pRow2.addView(bExp, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            rProf.addView(pRow2);
            tabBody.addView(rProf, rowLp);

            bEdit.setOnClickListener(v -> {
                close();
                host.openControlsEditor();
            });
            tabBody.addView(bEdit, rowLp);

            if (inGame) {
                Button bKbd = makeRainPillBtn(d, "Show Keyboard", false);
                bKbd.setTextSize(12.5f);
                bKbd.setPadding(Math.round(12 * d), Math.round(10 * d), Math.round(12 * d), Math.round(10 * d));
                bKbd.setOnClickListener(v -> {
                    close();
                    host.toggleKeyboard();
                });
                tabBody.addView(bKbd, rowLp);
            }"""
assert old_edit_btn in s, "bEdit block not found in RainDashboardDrawer.java"
s = s.replace(old_edit_btn, new_edit_btn, 1)

old_drv_block = """            String curDrv = prefs.getString(KEY_DRIVER, "auto");
            int drvIdx = "turnip".equals(curDrv) ? 1
                    : "vortek".equals(curDrv) ? 2
                    : "system".equals(curDrv) ? 3 : 0;
            String[] drvKeys = {"auto", "turnip", "vortek", "system"};
            LinearLayout drvCard = makeGuildCard(d, true);
            drvCard.addView(makeCardTitle("Graphics Backend & Driver"));
            drvCard.addView(makeCardDesc(d,
                    "Auto selects the optimal Vulkan driver for your GPU. Driver changes apply after restart."));
            View seg = makeSegmentedControlScroll(d,
                    new String[]{"Auto", "Turnip", "Vortek", "System Safe"},
                    drvIdx,
                    idx -> {
                        prefs.edit().putString(KEY_DRIVER, drvKeys[idx])
                                .putBoolean(KEY_SAFE_MODE, idx == 3).apply();
                        Toast.makeText(activity,
                                "Driver updated — applies on next Start Game",
                                Toast.LENGTH_SHORT).show();
                    });
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            slp.setMargins(0, Math.round(9 * d), 0, Math.round(2 * d));
            drvCard.addView(seg, slp);
            tabBody.addView(drvCard, rowLp);"""
new_drv_block = """            String curDrv = prefs.getString(KEY_DRIVER, "auto");
            boolean isCustomDrv = "custom".equals(curDrv) || (curDrv != null && curDrv.startsWith("custom:"));
            int drvIdx = ("system".equals(curDrv) || "vortek".equals(curDrv)) ? 1
                    : isCustomDrv ? 2 : 0;
            final LinearLayout cDrvCard = makeGuildCard(d, false);
            LinearLayout drvCard = makeGuildCard(d, true);
            drvCard.addView(makeCardTitle("Graphics Backend & Driver"));
            drvCard.addView(makeCardDesc(d,
                    "Auto picks Turnip (Adreno 6xx+), PanVK (Mali/Helio/Dimensity Android 12+), or System Vulkan automatically."));
            View seg = makeSegmentedControl(d,
                    new String[]{"Auto", "System", "Custom"},
                    drvIdx,
                    idx -> {
                        String nextVal;
                        if (idx == 1) {
                            nextVal = "system";
                        } else if (idx == 2) {
                            String prev = prefs.getString(KEY_DRIVER, "auto");
                            nextVal = (prev != null && prev.startsWith("custom:")) ? prev : "custom";
                        } else {
                            nextVal = "auto";
                        }
                        prefs.edit().putString(KEY_DRIVER, nextVal)
                                .putBoolean(KEY_SAFE_MODE, false).apply();
                        cDrvCard.setVisibility(idx == 2 ? View.VISIBLE : View.GONE);
                        Toast.makeText(activity,
                                "Driver updated — applies on next Start Game",
                                Toast.LENGTH_SHORT).show();
                    });
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            slp.setMargins(0, Math.round(9 * d), 0, Math.round(2 * d));
            drvCard.addView(seg, slp);
            tabBody.addView(drvCard, rowLp);

            LinearLayout cDrvTxt = new LinearLayout(activity);
            cDrvTxt.setOrientation(LinearLayout.VERTICAL);
            cDrvTxt.setPadding(0, 0, Math.round(10 * d), 0);
            cDrvTxt.addView(makeCardTitle("Custom GPU Driver (.zip)"));
            String activeCustom = curDrv != null && curDrv.startsWith("custom:") ? curDrv.substring(7) : null;
            cDrvTxt.addView(makeCardDesc(d, activeCustom != null
                    ? ("Active: " + activeCustom + " (tap Import to replace).")
                    : "Import an AdrenoTools Vulkan driver ZIP (Turnip, PanVK, etc.)."));
            cDrvCard.addView(cDrvTxt, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            Button bCDrv = makeRainPillBtn(d, "Import Driver (.zip)", true);
            bCDrv.setTextSize(12f);
            bCDrv.setPadding(Math.round(12 * d), Math.round(9 * d), Math.round(12 * d), Math.round(9 * d));
            bCDrv.setOnClickListener(v -> {
                close();
                host.openImportCustomDriver();
            });
            cDrvCard.addView(bCDrv);
            cDrvCard.setVisibility(drvIdx == 2 ? View.VISIBLE : View.GONE);
            tabBody.addView(cDrvCard, rowLp);"""
assert old_drv_block in s, "driver block not found in RainDashboardDrawer.java"
s = s.replace(old_drv_block, new_drv_block, 1)

old_safe_card = """            advBox.addView(makeSegmentCard(d,
                    inGame ? "Safe Mode (Next Session)" : "Safe Mode (Fallback)",
                    "Use only if a device crashes on launch. Switches to universal System Vulkan + WineD3D.",
                    new String[]{"Off", "On"},
                    prefs.getBoolean(KEY_SAFE_MODE, false) ? 1 : 0,
                    idx -> prefs.edit().putBoolean(KEY_SAFE_MODE, idx == 1).apply()), rowLp);"""
assert old_safe_card in s, "safe mode card not found in RainDashboardDrawer.java"
s = s.replace(old_safe_card, "", 1)

old_find_pad = """    public static InputDevice findConnectedGamepad() {
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice dev = InputDevice.getDevice(id);
            if (dev == null) continue;
            int src = dev.getSources();
            if ((src & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
                    || (src & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK) {
                return dev;
            }
        }
        return null;
    }"""
new_find_pad = """    public static InputDevice findConnectedGamepad() {
        try {
            java.util.ArrayList<ExternalController> list = ExternalController.getControllers();
            if (list == null || list.isEmpty()) return null;
            for (ExternalController ec : list) {
                InputDevice dev = InputDevice.getDevice(ec.getDeviceId());
                if (dev != null && !dev.isVirtual() && ExternalController.isGameController(dev)) {
                    String lower = dev.getName() != null ? dev.getName().toLowerCase(Locale.ENGLISH) : "";
                    if (lower.contains("fpc") || lower.contains("goodix") || lower.contains("fingerprint")
                            || lower.contains("uinput") || lower.contains("gpio-keys")) {
                        continue;
                    }
                    return dev;
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }"""
assert old_find_pad in s, "findConnectedGamepad block not found in RainDashboardDrawer.java"
s = s.replace(old_find_pad, new_find_pad, 1)

s = s.replace("LGPL-2.1, MIT, Apache-2.0", "GPL-3.0, LGPL-2.1, MIT, Apache-2.0")
s = s.replace(
    '{"Winlator (brunodev85/winlator-app)", "LGPL-2.1", "Windows compatibility runtime used to execute client.exe."}',
    '{"Winlator-Ludashi (StevenMXZ/Winlator-Ludashi)", "GPL-3.0", "Bionic Proton ARM64EC compatibility runtime used to execute client.exe."}'
)
s = s.replace(
    '{"Box64", "MIT License", "x86_64 dynamic recompiler for ARM64."}',
    '{"FEXCore / Box64", "MIT License", "x86/x86-64 emulation layers for ARM64EC / ARM64."}'
)
s = s.replace(
    '{"Mesa Turnip / Vortek / Gladio", "MIT / Apache-2.0", "Vulkan & OpenGL graphics drivers."}',
    '{"Mesa Turnip / JimVulkan mali-panvk / Freedreno", "MIT License", "Vulkan & OpenGL drivers (Turnip for Adreno, PanVK v1.7.0 for Mali/Helio/Dimensity)."}'
)
s = s.replace(
    '{"Android System Fonts", "Apache-2.0 / SIL OFL", "DroidSansMono & NotoSansCJK used as Consolas / MS Gothic substitutes."}',
    '{"IPA Gothic Font (ipag.ttf)", "IPA Font License v1.0", "Unmodified Japanese & monospace glyph font (exact MS Gothic cell metrics)."},\n                {"libadrenotools & linkernsbypass", "BSD-2-Clause", "Custom Vulkan driver loader for Android."}'
)
s = s.replace(
    "licensed under LGPL-2.1, MIT, Apache-2.0, zlib, BSD, MPL-2.0, and Public Domain.",
    "licensed under GPL-3.0, LGPL-2.1+, MIT, Apache-2.0, zlib, BSD, MPL-2.0, IPA v1.0, and Public Domain."
)
open(dst, "w", encoding="utf-8").write(s)
PY

# Adapt RainLauncherActivity.java to Bionic ImageFs / Proton 11 ARM64EC / Custom Driver (.zip) / PanVK
python3 - "$ROOT/rain_src/java/com/winlator/rain/RainLauncherActivity.java" "$MAIN/java/com/winlator/rain/RainLauncherActivity.java" <<'PY'
import sys
src, dst = sys.argv[1], sys.argv[2]
s = open(src, "r", encoding="utf-8").read()
s = s.replace("import com.winlator.ControlsEditorActivity;", "import com.winlator.cmod.ControlsEditorActivity;")
s = s.replace("import com.winlator.XServerDisplayActivity;", "import com.winlator.cmod.XServerDisplayActivity;")
s = s.replace("import com.winlator.box64.Box64Preset;", "import com.winlator.cmod.box64.Box64Preset;\nimport com.winlator.cmod.fexcore.FEXCorePreset;")
s = s.replace("import com.winlator.container.Container;", "import com.winlator.cmod.container.Container;")
s = s.replace("import com.winlator.container.ContainerManager;", "import com.winlator.cmod.container.ContainerManager;")
s = s.replace("import com.winlator.container.DXWrappers;", "import com.winlator.cmod.contents.AdrenotoolsManager;\nimport com.winlator.cmod.contents.ContentsManager;")
s = s.replace("import com.winlator.container.GraphicsDrivers;", "import com.winlator.cmod.contents.OpenGLDriverManager;")
s = s.replace("import com.winlator.core.AppUtils;", "import com.winlator.cmod.core.DefaultVersion;")
s = s.replace("import com.winlator.core.TarCompressorUtils;", "import com.winlator.cmod.core.TarCompressorUtils;")
s = s.replace("import com.winlator.inputcontrols.ControlsProfile;", "import com.winlator.cmod.inputcontrols.ControlsProfile;")
s = s.replace("import com.winlator.inputcontrols.InputControlsManager;", "import com.winlator.cmod.inputcontrols.InputControlsManager;")
s = s.replace("import com.winlator.widget.FrameRating;", "import com.winlator.cmod.core.FileUtils;")
s = s.replace("import com.winlator.xenvironment.RootFS;", "import com.winlator.cmod.xenvironment.ImageFs;")
s = s.replace("import com.winlator.xenvironment.RootFSInstaller;", "import com.winlator.cmod.xenvironment.ImageFsInstaller;")

s = s.replace("private static final int REQ_IMPORT_EXE = 103;",
              "private static final int REQ_IMPORT_EXE = 103;\n    private static final int REQ_IMPORT_DRIVER = 104;\n    private static final int REQ_IMPORT_LAYOUT = 105;")

old_boot = """                RootFS rootFS = RootFS.find(this);
                if (!rootFS.isValid() || rootFS.getVersion() < RootFSInstaller.LATEST_VERSION) {
                    updateLoadingProgress(0);
                    extractRootFS(rootFS);
                }
                rootfsReady = rootFS.isValid();"""
new_boot = """                ImageFs imageFs = ImageFs.find(this);
                if (!imageFs.isValid() || imageFs.getVersion() < ImageFsInstaller.LATEST_VERSION) {
                    updateLoadingProgress(0);
                    extractImageFsSync(imageFs);
                }
                rootfsReady = imageFs.isValid();"""
assert old_boot in s, "RootFS bootstrap block not found"
s = s.replace(old_boot, new_boot, 1)

old_extract = """    private void extractRootFS(RootFS rootFS) {
        File rootDir = rootFS.getRootDir();
        if (!rootDir.exists()) rootDir.mkdirs();
        long contentLength = com.winlator.core.FileUtils.getSize(this, RootFSInstaller.FILENAME);
        AtomicLong total = new AtomicLong();
        boolean ok = TarCompressorUtils.extract(
                TarCompressorUtils.Type.ZSTD, this, RootFSInstaller.FILENAME, rootDir, (file, size) -> {
                    if (size > 0 && contentLength > 0) {
                        int pct = (int) (((float) total.addAndGet(size) / contentLength) * 100f);
                        updateLoadingProgress(pct);
                    }
                    return file;
                });
        if (ok) {
            rootFS.createRFSVersionFile(RootFSInstaller.LATEST_VERSION);
            Log.i(TAG, "Runtime extraction completed (v" + RootFSInstaller.LATEST_VERSION + ")");
        } else {
            Log.e(TAG, "Runtime extraction failed");
        }
    }"""
new_extract = """    private void extractImageFsSync(ImageFs imageFs) {
        final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        handler.post(() -> ImageFsInstaller.installFromAssetsSilently(this,
                new ImageFsInstaller.InstallationProgressListener() {
                    @Override public void onProgress(int progress) { updateLoadingProgress(progress); }
                    @Override public void onFinished(boolean success) {
                        Log.i(TAG, "Bionic ImageFS+Proton extraction finished ok=" + success);
                        latch.countDown();
                    }
                }));
        try { latch.await(); } catch (InterruptedException ignored) {}
    }"""
assert old_extract in s, "extractRootFS block not found"
s = s.replace(old_extract, new_extract, 1)

# Add openImportCustomDriver() implementation & REQ_IMPORT_DRIVER handler
old_res = """        } else if (requestCode == REQ_IMPORT_EXE && resultCode == RESULT_OK && data != null && data.getData() != null) {
            importLauncherExe(data.getData());
        }"""
new_res = """        } else if (requestCode == REQ_IMPORT_EXE && resultCode == RESULT_OK && data != null && data.getData() != null) {
            importLauncherExe(data.getData());
        } else if (requestCode == REQ_IMPORT_DRIVER && resultCode == RESULT_OK && data != null && data.getData() != null) {
            importCustomDriverZip(data.getData());
        } else if (requestCode == REQ_IMPORT_LAYOUT && resultCode == RESULT_OK && data != null && data.getData() != null) {
            importLayoutIcp(data.getData());
        }"""
assert old_res in s, "onActivityResult REQ_IMPORT_EXE not found"
s = s.replace(old_res, new_res, 1)

old_oncreate = """        prefs = getSharedPreferences(RainDashboardDrawer.PREFS_NAME, MODE_PRIVATE);
        gameFolderPath = resolveInitialGameFolder();

        buildLoadingView();"""
new_oncreate = """        prefs = getSharedPreferences(RainDashboardDrawer.PREFS_NAME, MODE_PRIVATE);
        gameFolderPath = resolveInitialGameFolder();
        if (!RainGameOverlay.isSessionActive()) {
            clearRunningNotificationAndOrphans();
        }

        buildLoadingView();"""
assert old_oncreate in s, "onCreate block not found"
s = s.replace(old_oncreate, new_oncreate, 1)

old_resume = """    @Override
    protected void onResume() {
        super.onResume();
        applyFullscreen();
        launchingGame = false;"""
new_resume = """    @Override
    protected void onResume() {
        super.onResume();
        applyFullscreen();
        boolean wasLaunching = launchingGame;
        launchingGame = false;
        if (!wasLaunching && RainGameOverlay.isSessionActive()) {
            Intent resumeGame = new Intent(this, XServerDisplayActivity.class);
            resumeGame.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(resumeGame);
            overridePendingTransition(0, 0);
            return;
        }
        if (!wasLaunching) {
            cancelRunningNotifications();
        }"""
assert old_resume in s, "onResume block not found"
s = s.replace(old_resume, new_resume, 1)

old_ed = """            ControlsProfile p = mgr.getProfile(3);
            Intent i = new Intent(this, ControlsEditorActivity.class);
            if (p != null) i.putExtra("profile_id", p.id);
            startActivity(i);"""
new_ed = """            int activePadId = prefs.getInt(RainDashboardDrawer.KEY_PAD_PROFILE_ID, 3);
            ControlsProfile p = mgr.getProfile(activePadId);
            if (p == null) p = mgr.getProfile(3);
            if (p == null) {
                ArrayList<ControlsProfile> plist = mgr.getProfiles(true);
                if (!plist.isEmpty()) p = plist.get(0);
            }
            if (p == null) {
                Toast.makeText(this, "No control profile available yet.", Toast.LENGTH_SHORT).show();
                return;
            }
            Intent i = new Intent(this, ControlsEditorActivity.class);
            i.putExtra("profile_id", p.id);
            startActivity(i);"""
assert old_ed in s, "openControlsEditor block not found"
s = s.replace(old_ed, new_ed, 1)

old_host_end = "    @Override public void requestReturnToLauncher(boolean force) {}"
new_host_end = """    @Override public void requestReturnToLauncher(boolean force) {}
    @Override public void toggleKeyboard() {}

    private void cancelRunningNotifications() {
        try {
            androidx.core.app.NotificationManagerCompat nm = androidx.core.app.NotificationManagerCompat.from(this);
            nm.cancel(XServerDisplayActivity.NOTIFICATION_ID);
            nm.cancel(com.winlator.cmod.MainActivity.NOTIFICATION_ID);
        } catch (Throwable ignored) {}
        try {
            stopService(new Intent(this, com.winlator.cmod.services.NotificationService.class));
        } catch (Throwable ignored) {}
    }

    private void clearRunningNotificationAndOrphans() {
        cancelRunningNotifications();
        Executors.newSingleThreadExecutor().execute(RainRuntimeSetup::killOrphanWineProcesses);
    }

    private void clearRunningNotificationAndOrphansSync() {
        RainGameOverlay.clearSessionActive();
        cancelRunningNotifications();
        RainRuntimeSetup.killOrphanWineProcesses();
    }

    @Override
    public void openImportCustomDriver() {"""
assert old_host_end in s, "requestReturnToLauncher stub not found"
s = s.replace(old_host_end, """    @Override public void requestReturnToLauncher(boolean force) {}
    @Override public void toggleKeyboard() {}
    @Override public void onPadProfileChanged(int profileId) {}

    @Override
    public void openImportLayout() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/json", "application/octet-stream", "*/*"});
        startActivityForResult(intent, REQ_IMPORT_LAYOUT);
    }

    private void importLayoutIcp(Uri uri) {
        try (java.io.InputStream is = getContentResolver().openInputStream(uri)) {
            if (is == null) throw new java.io.IOException("Cannot open file");
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) != -1) bos.write(buf, 0, n);
            org.json.JSONObject json = new org.json.JSONObject(bos.toString("UTF-8"));
            InputControlsManager icm = new InputControlsManager(this);
            icm.loadProfiles(true);
            ControlsProfile imported = icm.importProfile(json);
            if (imported != null) {
                prefs.edit().putInt(RainDashboardDrawer.KEY_PAD_PROFILE_ID, imported.id).apply();
                Toast.makeText(this, "Layout imported: " + imported.getName(), Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this, "Invalid .icp layout file", Toast.LENGTH_SHORT).show();
            }
        } catch (Throwable t) {
            Toast.makeText(this, "Layout import failed: " + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void cancelRunningNotifications() {
        try {
            androidx.core.app.NotificationManagerCompat nm = androidx.core.app.NotificationManagerCompat.from(this);
            nm.cancel(XServerDisplayActivity.NOTIFICATION_ID);
            nm.cancel(com.winlator.cmod.MainActivity.NOTIFICATION_ID);
        } catch (Throwable ignored) {}
        try {
            stopService(new Intent(this, com.winlator.cmod.services.NotificationService.class));
        } catch (Throwable ignored) {}
    }

    private void clearRunningNotificationAndOrphans() {
        cancelRunningNotifications();
        Executors.newSingleThreadExecutor().execute(RainRuntimeSetup::killOrphanWineProcesses);
    }

    private void clearRunningNotificationAndOrphansSync() {
        RainGameOverlay.clearSessionActive();
        cancelRunningNotifications();
        RainRuntimeSetup.killOrphanWineProcesses();
    }

    @Override
    public void openImportCustomDriver() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/zip");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/zip", "application/octet-stream", "*/*"});
        startActivityForResult(intent, REQ_IMPORT_DRIVER);
    }

    private void importCustomDriverZip(Uri uri) {
        Toast.makeText(this, "Importing custom GPU driver...", Toast.LENGTH_SHORT).show();
        Executors.newSingleThreadExecutor().execute(() -> {
            String installedId = null;
            String err = null;
            try {
                AdrenotoolsManager mgr = new AdrenotoolsManager(this);
                installedId = mgr.installDriver(uri);
            } catch (Throwable t) {
                err = t.getMessage();
            }
            final String fid = installedId;
            final String ferr = err;
            handler.post(() -> {
                if (fid != null && !fid.isEmpty()) {
                    prefs.edit()
                            .putString(RainDashboardDrawer.KEY_DRIVER, "custom:" + fid)
                            .putBoolean(RainDashboardDrawer.KEY_SAFE_MODE, false)
                            .apply();
                    Toast.makeText(this, "Custom driver active: " + fid, Toast.LENGTH_LONG).show();
                } else {
                    Toast.makeText(this, "Driver import failed: " + (ferr != null ? ferr : "invalid AdrenoTools ZIP"), Toast.LENGTH_LONG).show();
                }
            });
        });
    }""", 1)

old_cb = """    private void ensureContainerReady(String gameDir, RainConfigBridge cfg, boolean lowRam,
                                      com.winlator.core.Callback<Container> cb) {
        ContainerManager mgr = new ContainerManager(this);
        if (autoProfile == null) autoProfile = RainDeviceProfile.detect(this);
        ArrayList<Container> list = mgr.getContainers();
        if (!list.isEmpty()) {
            Container c = list.get(0);
            applyContainerConfig(c, gameDir, cfg, lowRam);
            c.saveData();
            cb.call(c);
            return;
        }
        try {
            JSONObject data = new JSONObject();
            data.put("name", "RainFrontier");
            mgr.createContainerAsync(data, c -> {
                if (c != null) {
                    applyContainerConfig(c, gameDir, cfg, lowRam);
                    c.saveData();
                }
                cb.call(c);
            });"""
new_cb = """    private void ensureContainerReady(String gameDir, RainConfigBridge cfg, boolean lowRam,
                                      com.winlator.cmod.core.Callback<Container> cb) {
        ContainerManager mgr = new ContainerManager(this);
        if (autoProfile == null) autoProfile = RainDeviceProfile.detect(this);
        ArrayList<Container> list = mgr.getContainers();
        if (!list.isEmpty()) {
            Container c = list.get(0);
            applyContainerConfig(c, gameDir, cfg, lowRam);
            c.saveData();
            cb.call(c);
            return;
        }
        try {
            JSONObject data = new JSONObject();
            data.put("name", "RainFrontier");
            data.put("wineVersion", com.winlator.cmod.core.WineInfo.MAIN_WINE_VERSION.identifier());
            mgr.createContainerAsync(data, new ContentsManager(this), c -> {
                if (c != null) {
                    applyContainerConfig(c, gameDir, cfg, lowRam);
                    c.saveData();
                }
                cb.call(c);
            });"""
assert old_cb in s, "ensureContainerReady block not found"
s = s.replace(old_cb, new_cb, 1)

old_apply = """        boolean safe = prefs.getBoolean(RainDashboardDrawer.KEY_SAFE_MODE, false);
        String drv = prefs.getString(RainDashboardDrawer.KEY_DRIVER, "auto");
        if (safe || "system".equals(drv)) {
            c.setGraphicsDriver(GraphicsDrivers.VORTEK + "," + GraphicsDrivers.GLADIO);
            c.setDXWrapper(DXWrappers.WINED3D);
            c.setDXWrapperConfig("");
            c.setBox64Preset(Box64Preset.STABILITY);
        } else if (GraphicsDrivers.TURNIP.equals(drv) || GraphicsDrivers.VORTEK.equals(drv)) {
            c.setGraphicsDriver(drv + "," + GraphicsDrivers.GLADIO);
        }"""
new_apply = """        String drv = prefs.getString(RainDashboardDrawer.KEY_DRIVER, "auto");
        if ("system".equals(drv) || "vortek".equals(drv) || "custom".equals(drv)) {
            c.setGraphicsDriver("wrapper");
            c.setGraphicsDriverConfig(RainDeviceProfile.buildGfxConfig("System"));
        } else if (drv != null && drv.startsWith("custom:")) {
            String customId = drv.substring(7);
            AdrenotoolsManager atm = new AdrenotoolsManager(this);
            String resolved = !atm.ensureDriverLibrary(customId).isEmpty() ? customId : "System";
            c.setGraphicsDriver("wrapper");
            c.setGraphicsDriverConfig(RainDeviceProfile.buildGfxConfig(resolved));
        }"""
assert old_apply in s, "applyContainerConfig driver block not found"
s = s.replace(old_apply, new_apply, 1)

old_hud = """        int hudMode = !hudOn ? FrameRating.Mode.DISABLED.ordinal()
                : hudExtra ? FrameRating.Mode.FULL.ordinal()
                : FrameRating.Mode.SIMPLE.ordinal();
        c.setHUDMode((byte) hudMode);

        c.setDrives("D:" + AppUtils.DIRECTORY_DOWNLOADS
                + "E:" + AppUtils.INTERNAL_STORAGE
                + "F:" + gameDir);"""
new_hud = """        c.putExtra("hudMode", "0");
        c.setShowFPS(false);

        c.setDrives("D:" + Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).getAbsolutePath()
                + "E:" + Environment.getExternalStorageDirectory().getAbsolutePath()
                + "F:" + gameDir);"""
assert old_hud in s, "hudMode/drives block not found"
s = s.replace(old_hud, new_hud, 1)
s = s.replace("prefs.getBoolean(RainDashboardDrawer.KEY_HUD_ENABLED, true)", "prefs.getBoolean(RainDashboardDrawer.KEY_HUD_ENABLED, false)")
s = s.replace(
    "            RainRuntimeSetup.killOrphanWineProcesses();",
    "            clearRunningNotificationAndOrphansSync();",
    1
)

open(dst, "w", encoding="utf-8").write(s)
PY

# Silence one-time VC++ download toast in Bionic copy (still logs & toasts on error)
python3 - "$MAIN/java/com/winlator/rain/RainVcRedistInstaller.java" <<'PY'
import sys
p = sys.argv[1]
s = open(p, "r", encoding="utf-8").read()
s = s.replace('            showToast(context, "Downloading Microsoft Visual C++ runtime (one-time)...");\n', '')
open(p, "w", encoding="utf-8").write(s)
PY

# Reuse C/JNI launcher bridge unchanged (package com.winlator.rain matches!)
rm -rf "$MAIN/cpp/rainlauncher"
mkdir -p "$MAIN/cpp/rainlauncher"
cp -a "$ROOT/rain_src/cpp/rainlauncher/." "$MAIN/cpp/rainlauncher/"
cp -f "$RECOMP/android/res/xml/network_security_config.xml" "$MAIN/res/xml/network_security_config.xml"

rm -rf "$MAIN/res/mipmap-anydpi-v26"
for dens in mdpi hdpi xhdpi xxhdpi xxxhdpi; do
  if [ -f "$RECOMP/android/res/mipmap-$dens/ic_launcher.png" ]; then
    mkdir -p "$MAIN/res/mipmap-$dens"
    cp -f "$RECOMP/android/res/mipmap-$dens/ic_launcher.png" "$MAIN/res/mipmap-$dens/ic_launcher.png"
    cp -f "$RECOMP/android/res/mipmap-$dens/ic_launcher.png" "$MAIN/res/mipmap-$dens/ic_launcher_round.png"
    cp -f "$RECOMP/android/res/mipmap-$dens/ic_launcher.png" "$MAIN/res/mipmap-$dens/ic_launcher_foreground.png"
  fi
done

echo "[2/4] Staging native launcher libs, WebView assets, DXVK 2.4.1, PanVK 27.0.0 (MIT), licenses, and gamepad_fix..."
rm -f "$MAIN/jniLibs/arm64-v8a/libc++_shared.so"
# Keep Bionic runtime's newer NDK r29 libc++_shared.so from component-tools
for so in libnode.so libzmq.so libzmq_addon.so; do
  cp -f "$RECOMP_BUILD/lib/arm64-v8a/$so" "$MAIN/jniLibs/arm64-v8a/$so"
done
rm -rf "$MAIN/assets/launcher"
cp -a "$RECOMP_BUILD/assets/launcher" "$MAIN/assets/launcher"
cp -f "$ROOT/rain_src/launcher_patches/rain_scan.js" "$MAIN/assets/launcher/rain_scan.js"
cp -f "$ROOT/rain_src/launcher_patches/config_bin.js" "$MAIN/assets/launcher/config_bin.js"

# Bundle DXVK 2.4.1 (native d3d8.dll support)
DXVK_TZST="${DXVK_241_TZST:-$ROOT/upstream/winlator-app/app/src/main/assets/dxwrapper/dxvk-2.4.1.tzst}"
if [ -f "$DXVK_TZST" ]; then
  cp -f "$DXVK_TZST" "$MAIN/assets/dxwrapper/dxvk-2.4.1.tzst"
fi

# Bundle MIT-licensed JimVulkan mali-panvk v1.7.0 (for Mali/Helio/Dimensity Android 12+!)
if [ -f "$PANVK_TZST" ]; then
  cp -f "$PANVK_TZST" "$MAIN/assets/graphics_driver/adrenotools-mali-panvk27.tzst"
fi

# Bundle unmodified IPA Gothic font (ipag.ttf, IPA Font License v1.0, exact MS Gothic 1.000 metrics!)
if [ -f "$RECOMP_BUILD/assets/fonts/ipag.ttf" ]; then
  mkdir -p "$MAIN/assets/fonts"
  cp -f "$RECOMP_BUILD/assets/fonts/ipag.ttf" "$MAIN/assets/fonts/ipag.ttf"
fi

# License-clean: DO NOT bundle Microsoft vc1444/*.dll (RainVcRedistInstaller downloads on device!)
rm -rf "$MAIN/assets/gamepad_fix"
if [ -d "$ROOT/rain_src/gamepad_fix" ]; then
  mkdir -p "$MAIN/assets/gamepad_fix"
  cp -f "$ROOT/rain_src/gamepad_fix/"* "$MAIN/assets/gamepad_fix/"
fi

cp -f "$RECOMP_BUILD/assets/THIRD_PARTY_LICENSES.txt" "$MAIN/assets/THIRD_PARTY_LICENSES.txt"
if ! grep -q "Rain Frontier Client Runtime Components" "$MAIN/assets/THIRD_PARTY_LICENSES.txt"; then
  cat >> "$MAIN/assets/THIRD_PARTY_LICENSES.txt" <<'LIC'

================================================================================
Rain Frontier Client Runtime Components (Bionic Variant)
================================================================================
- Winlator-Ludashi (StevenMXZ/Winlator-Ludashi): GNU General Public License v3.0 (GPL-3.0)
  https://github.com/StevenMXZ/Winlator-Ludashi
- Wine / Proton: GNU Lesser General Public License v2.1 or later (LGPL-2.1+)
- FEXCore / Box64: MIT License
- DXVK / D8VK / VKD3D: zlib / LGPL-2.1
- Mesa Turnip / Freedreno: MIT License
- JimVulkan mali-panvk v1.7.0 (Mesa 27.0.0-devel): MIT License
  https://github.com/JimVulkan/mali-panvk
- Xidi (samuelgr/Xidi): BSD 3-Clause License
  https://github.com/samuelgr/Xidi
LIC
fi

echo "[3/4] Applying minimal patches to build files, branding, TouchpadView, FrameRating, NotificationService, Repair progress & XServerDisplayActivity..."
python3 - "$UP" <<'PY'
import sys, os, glob
up = sys.argv[1]

# 0. Patch launcher main_process.js (idempotent):
#    (a) Bypass legacy CRC compatibility check (runs native Windows client directly)
#    (b) Content-addressed ?v=<crc32|md5> query on CDN downloads to avoid stale edge cache
#    (c) Repair bypasses persistent verify cache while Start Game uses it
#    (d) Live per-chunk download progress during Repair
#    (e) Clean orphaned *.part temp files safely at start of INSTALL / Repair
#    (f) Return friendly error message on login connection failure
#    (g) Keep Android launcher build in standard user mode
mp = os.path.join(up, "app/src/main/assets/launcher/main_process.js")
ms = open(mp, "r", encoding="utf-8").read()
old_fetch_cdn = """  async _fetchClientCdn(relPath, opts, source="common") {
    const encoded=relPath.split("/").map(encodeURIComponent).join("/");
    return this.fetchImpl(CDN_BASE+"/client/"+source+"/"+encoded,opts);
  }"""
new_fetch_cdn = """  async _fetchClientCdn(relPath, opts, source="common", expected=null) {
    const encoded=relPath.split("/").map(encodeURIComponent).join("/");
    const tag = expected ? (expected.crc32 !== undefined ? (expected.crc32 >>> 0).toString(16) : (expected.md5 || "")) : "";
    const qs = tag ? ("?v=" + encodeURIComponent(tag)) : "";
    return this.fetchImpl(CDN_BASE+"/client/"+source+"/"+encoded+qs,opts);
  }"""
if old_fetch_cdn in ms:
    ms = ms.replace(old_fetch_cdn, new_fetch_cdn, 1)
else:
    assert 'async _fetchClientCdn(relPath, opts, source="common", expected=null)' in ms, "_fetchClientCdn not found in main_process.js"

old_fetch_call = """const r = await this._fetchClientCdn(f.file, ctrl ? { signal: ctrl.signal } : undefined, expected?.source);"""
new_fetch_call = """const r = await this._fetchClientCdn(f.file, ctrl ? { signal: ctrl.signal } : undefined, expected?.source, expected);"""
if old_fetch_call in ms:
    ms = ms.replace(old_fetch_call, new_fetch_call, 1)
else:
    assert new_fetch_call in ms, "_fetchClientCdn call site not found in main_process.js"

old_compat = """  _checkManifestCompat(entries) {
    const supported = Array.isArray(CLIENT_COMPAT?.supportedClients) ? CLIENT_COMPAT.supportedClients : [];"""
new_compat = """  _checkManifestCompat(entries) {
    return { ok: true };
    const supported = Array.isArray(CLIENT_COMPAT?.supportedClients) ? CLIENT_COMPAT.supportedClients : [];"""
if old_compat in ms:
    ms = ms.replace(old_compat, new_compat, 1)
else:
    assert new_compat in ms, "_checkManifestCompat not found in main_process.js"

# Persist & expose Match Monitor Resolution (useMonitorRes) via mhf.ini [SCREEN] USE_MONITOR_RES
# without changing the 48-byte config.bin format expected by client.exe
old_gs_ret = "    return { ...base, ...fromIni, ...(this.settings.gameSet || {}), ...fromCfg };"
new_gs_ret = """    const useMonitorRes = sc.USE_MONITOR_RES !== undefined
      ? (Number(sc.USE_MONITOR_RES) ? 1 : 0)
      : (this.settings.useMonitorRes ? 1 : 0);
    return { ...base, ...fromIni, ...(this.settings.gameSet || {}), ...fromCfg, useMonitorRes };"""
if old_gs_ret in ms:
    ms = ms.replace(old_gs_ret, new_gs_ret, 1)
else:
    assert "const useMonitorRes = sc.USE_MONITOR_RES !== undefined" in ms, "_getGameSet return not found in main_process.js"

old_upd_res = """          if (src.screenMode !== undefined && !this._writeMhfIniKeys("SCREEN", { SCREEN_MODE: next.screenMode })) writeOk = false;"""
new_upd_res = """          if (src.useMonitorRes !== undefined) {
            next.useMonitorRes = Number(src.useMonitorRes) ? 1 : 0;
            this.settings.useMonitorRes = next.useMonitorRes;
            this.settings.ini.SCREEN.USE_MONITOR_RES = next.useMonitorRes;
            if (!this._writeMhfIniKeys("SCREEN", { USE_MONITOR_RES: next.useMonitorRes })) writeOk = false;
            try { this._saveAndroidSettings(); } catch (_) {}
          }
          if (src.screenMode !== undefined && !this._writeMhfIniKeys("SCREEN", { SCREEN_MODE: next.screenMode })) writeOk = false;"""
if "if (src.useMonitorRes !== undefined)" not in ms:
    assert old_upd_res in ms, "update-game-settings screenMode mirror not found in main_process.js"
    ms = ms.replace(old_upd_res, new_upd_res, 1)

# Update hardcoded launcherVer displayed in Settings -> About (prefer server init value when present)
ms = ms.replace(
    'launcherVer: "1.1.4",',
    'launcherVer: String(init.launcherVer || init.launcher_ver || "1.1.5"),',
    1
)

old_scan = """      if (warm && warm.root===root) job=await warm.ready;
      else if (warm) {warm.cancelled=true;if(warm.job)warm.job.stopped=true;}
      if (!job) job=rainScan.begin(root,synced);"""
new_scan = """      if (!repair && warm && warm.root===root) job=await warm.ready;
      else if (warm) {warm.cancelled=true;if(warm.job)warm.job.stopped=true;}
      if (!job) job=rainScan.begin(root,synced,null,!repair);"""
if old_scan in ms:
    ms = ms.replace(old_scan, new_scan, 1)
else:
    assert new_scan in ms, "rainScan.begin call not found"

old_chunk = """                        if (value && value.length) {
                          const chunk = Buffer.from(value.buffer, value.byteOffset, value.byteLength);
                          gotLen += chunk.length;
                          hash?.update(chunk);
                          if (useCrc) crcVal = crc32Buf(chunk, crcVal);
                          if (!ws.write(chunk)) await new Promise((res) => ws.once("drain", res));
                        }"""
new_chunk = """                        if (value && value.length) {
                          const chunk = Buffer.from(value.buffer, value.byteOffset, value.byteLength);
                          gotLen += chunk.length;
                          downloadedBytes += chunk.length;
                          emitRepairProg(false);
                          hash?.update(chunk);
                          if (useCrc) crcVal = crc32Buf(chunk, crcVal);
                          if (!ws.write(chunk)) await new Promise((res) => ws.once("drain", res));
                        }"""
if old_chunk in ms:
    ms = ms.replace(old_chunk, new_chunk, 1)
else:
    assert "downloadedBytes += chunk.length;" in ms, "repair chunk loop not found"

old_rename_done = """              fs.renameSync(tmp, dst);
              repaired.push(f.file);
              downloadedBytes += gotLen;
              repairedOk = true;"""
new_rename_done = """              fs.renameSync(tmp, dst);
              repaired.push(f.file);
              if (!(r.body && typeof r.body.getReader === "function")) downloadedBytes += gotLen;
              repairedOk = true;"""
if old_rename_done in ms:
    ms = ms.replace(old_rename_done, new_rename_done, 1)
else:
    assert 'if (!(r.body && typeof r.body.getReader === "function")) downloadedBytes += gotLen;' in ms, "repair downloadedBytes line not found"

old_retry_err = """            } catch (err) {
              try { fs.unlinkSync(tmp); } catch (_) {}"""
new_retry_err = """            } catch (err) {
              if (r_stream_added) downloadedBytes = Math.max(0, downloadedBytes - gotLen);
              try { fs.unlinkSync(tmp); } catch (_) {}"""
if "if (r_stream_added) downloadedBytes = Math.max(0, downloadedBytes - gotLen);" not in ms:
    ms = ms.replace(
        "              let gotLen = 0;\n              if (r.body && typeof r.body.getReader === \"function\") {",
        "              let gotLen = 0;\n              let r_stream_added = false;\n              if (r.body && typeof r.body.getReader === \"function\") {\n                r_stream_added = true;",
        1
    )
    ms = ms.replace(
        "              if (wanted !== undefined && gotLen !== wanted) {\n                try { fs.unlinkSync(tmp); } catch (_) {}",
        "              if (wanted !== undefined && gotLen !== wanted) {\n                if (r_stream_added) downloadedBytes = Math.max(0, downloadedBytes - gotLen);\n                try { fs.unlinkSync(tmp); } catch (_) {}",
        1
    )
    ms = ms.replace(
        "              if (expected && expected.md5 && gotMd5 !== expected.md5) {\n                try { fs.unlinkSync(tmp); } catch (_) {}",
        "              if (expected && expected.md5 && gotMd5 !== expected.md5) {\n                if (r_stream_added) downloadedBytes = Math.max(0, downloadedBytes - gotLen);\n                try { fs.unlinkSync(tmp); } catch (_) {}",
        1
    )
    ms = ms.replace(
        "              if (useCrc && gotCrc !== (expected.crc32 >>> 0)) {\n                try { fs.unlinkSync(tmp); } catch (_) {}",
        "              if (useCrc && gotCrc !== (expected.crc32 >>> 0)) {\n                if (r_stream_added) downloadedBytes = Math.max(0, downloadedBytes - gotLen);\n                try { fs.unlinkSync(tmp); } catch (_) {}",
        1
    )
    ms = ms.replace(
        "            try {\n              bumpIdle();\n              const r = await this._fetchClientCdn",
        "            let gotLen = 0, r_stream_added = false;\n            try {\n              bumpIdle();\n              const r = await this._fetchClientCdn",
        1
    )
    ms = ms.replace(
        "              let gotLen = 0;\n              let r_stream_added = false;\n              if (r.body && typeof r.body.getReader === \"function\") {",
        "              if (r.body && typeof r.body.getReader === \"function\") {",
        1
    )
    assert old_retry_err in ms, "retry err block not found"
    ms = ms.replace(old_retry_err, new_retry_err, 1)

# Safe orphaned *.part cleanup helper called only when no download/update is active
part_helper = """function cleanPartFiles(dir) {
  if (!dir || !fs.existsSync(dir)) return;
  let items;
  try { items = fs.readdirSync(dir, { withFileTypes: true }); } catch (_) { return; }
  for (const e of items) {
    const full = path.join(dir, e.name);
    if (e.isDirectory()) cleanPartFiles(full);
    else if (/\\.part$/i.test(e.name)) { try { fs.unlinkSync(full); } catch (_) {} }
  }
}
"""
if "function cleanPartFiles(" not in ms:
    ms = part_helper + ms

dl_anchor = """        this._dropClientPackage();
        const idxPath = path.join(__dirname, "client_files.json.gz");"""
if "cleanPartFiles(this.gameFolder);" not in ms:
    assert dl_anchor in ms, "start-download anchor not found"
    ms = ms.replace(dl_anchor, """        this._dropClientPackage();
        cleanPartFiles(this.gameFolder);
        const idxPath = path.join(__dirname, "client_files.json.gz");""", 1)

upd_anchor = """        this._dropClientPackage();
        const state = {
          running: true,
          isRepair: Boolean(isRepair),"""
upd_patched = """        this._dropClientPackage();
        cleanPartFiles(this.gameFolder);
        const state = {
          running: true,
          isRepair: Boolean(isRepair),"""
if upd_patched not in ms:
    assert upd_anchor in ms, "update-client anchor not found"
    ms = ms.replace(upd_anchor, upd_patched, 1)

# Friendly connection error on login instead of raw IPC rejection
old_login_call = """        const res = await call("POST", "/v2/launcher/auth", body);"""
new_login_call = """        let res;
        try {
          res = await call("POST", "/v2/launcher/auth", body);
        } catch (err) {
          return { success: false, msg: "Connection failed. Please check your internet connection and try again." };
        }"""
if new_login_call not in ms:
    assert old_login_call in ms, "launcher-login call not found"
    ms = ms.replace(old_login_call, new_login_call, 1)

old_unrec = '"Press Repair to quarantine extra files outside Client and restore missing or damaged files from Rain CDN.\\n"'
new_unrec = '"Press Repair/Install to remove extra files and restore missing or damaged files from Rain CDN.\\n"'
if old_unrec in ms:
    ms = ms.replace(old_unrec, new_unrec, 1)

old_staff_fn = "  _isRainStaff(initArg) {"
new_staff_fn = "  _isRainStaff(initArg) {\n    return false;"
if new_staff_fn not in ms:
    assert old_staff_fn in ms, "_isRainStaff not found in main_process.js"
    ms = ms.replace(old_staff_fn, new_staff_fn, 1)

import re as _re
ms = _re.sub(
    r"const RAIN_STAFF_ROLE_IDS = new Set\(\[[\s\S]*?\]\);",
    "const RAIN_STAFF_ROLE_IDS = new Set();",
    ms,
    count=1,
)
open(mp, "w", encoding="utf-8").write(ms)

# 0a. Patch client_listing.js: ignore leftover *.part temp files without deleting mid-scan
clp = os.path.join(up, "app/src/main/assets/launcher/client_listing.js")
cls = open(clp, "r", encoding="utf-8").read()
old_tmp = '    if (/^mhf\\.ini\\.tmp\\.[A-Za-z0-9]{6}$/.test(file)) { temp.push(file); return; }'
new_tmp = '    if (/\\.part$/i.test(file)) return;\n    if (/^mhf\\.ini\\.tmp\\.[A-Za-z0-9]{6}$/.test(file)) { temp.push(file); return; }'
if 'if (/\\.part$/i.test(file)) return;' not in cls:
    assert old_tmp in cls, "temp check not found in client_listing.js"
    cls = cls.replace(old_tmp, new_tmp, 1)
    open(clp, "w", encoding="utf-8").write(cls)

# 0a2. Patch webview_bridge.js: replace history on login/logout so Back never returns to Login
wbp = os.path.join(up, "app/src/main/assets/launcher/webview_bridge.js")
wbs = open(wbp, "r", encoding="utf-8").read()
wbs = wbs.replace('window.location.href = "/?screen=3"', 'window.location.replace("/?screen=3")')
wbs = wbs.replace('window.location.href = "/?screen=0"', 'window.location.replace("/?screen=0")')
open(wbp, "w", encoding="utf-8").write(wbs)

# 0b. Scrub user-visible "Winlator" / "Ludashi" strings across all res/values* XML files
#     (Mandatory GPL-3.0 credits stay in Open-Source Credits dialog & THIRD_PARTY_LICENSES.txt!)
for xml_path in glob.glob(os.path.join(up, "app/src/main/res/values*/*.xml")):
    if os.path.basename(xml_path) == "arrays.xml":
        continue
    xs0 = open(xml_path, "r", encoding="utf-8").read()
    xs1 = xs0
    for old_t, new_t in [
        ("Winlator:X11", "Rain Frontier"),
        ("Winlator HUD", "Performance HUD"),
        ("Winlator/Saves", "Rain Frontier/Saves"),
        ("Winlator/logs", "Rain Frontier/Logs"),
        ("LudashiSteam", "RainStore"),
        ("Winlator", "Rain Frontier"),
        ("Ludashi", "Rain Frontier"),
    ]:
        xs1 = xs1.replace(old_t, new_t)
    if xs1 != xs0:
        open(xml_path, "w", encoding="utf-8").write(xs1)

# 1. app/build.gradle — use installed buildToolsVersion 36.0.0, ndkVersion 27.2.12479018, dynamic rainAppLabel
bp = os.path.join(up, "app/build.gradle")
bs = open(bp, "r", encoding="utf-8").read()
bs = bs.replace('buildToolsVersion "35.0.0"', 'buildToolsVersion "36.0.0"')
bs = bs.replace("ndkVersion '29.0.14206865'", "ndkVersion '27.2.12479018'")
bs = bs.replace('versionCode 68', 'versionCode 74')
bs = bs.replace('versionName "5.1"', 'versionName "1.1.5-2"')
bs = bs.replace('signingConfig signingConfigs.upstream', 'signingConfig null')
old_ph = 'manifestPlaceholders["ludashiActionsBuild"] = officialCi ? "v1:${ciBranch}:${ciSha}:${ciRun}:${ciAttempt}" : "local"'
new_ph = old_ph + '\n        manifestPlaceholders["rainAppLabel"] = (project.hasProperty("appLabel") && project.property("appLabel").toString().trim()) ? project.property("appLabel").toString().trim() : "Rain Frontier"'
assert old_ph in bs, "manifestPlaceholders line not found in app/build.gradle"
bs = bs.replace(old_ph, new_ph, 1)
open(bp, "w", encoding="utf-8").write(bs)

# 2. cpp/CMakeLists.txt — add rainlauncher, drop unused Rust ludashi-steam-client build
cp = os.path.join(up, "app/src/main/cpp/CMakeLists.txt")
cs = open(cp, "r", encoding="utf-8").read()
cs = cs.replace("add_subdirectory(ludashi-steam-client)", "# rain: skip unused Rust Steam client")
cs = cs.replace("add_dependencies(winlator ludashisteam_rust_build)", "# rain: skip Rust dep")
cs = cs.replace("target_link_libraries(steam_optional ludashisteam)", "# rain: steam_optional stub only")
cs = cs.replace("add_dependencies(steam_optional ludashisteam_rust_build)", "# rain: skip Rust dep")
if "add_subdirectory(rainlauncher)" not in cs:
    cs = cs.rstrip() + "\nadd_subdirectory(rainlauncher)\n"
open(cp, "w", encoding="utf-8").write(cs)

# 3. arrays.xml — register DXVK 2.4.1 & JimVulkan mali-panvk27
ap = os.path.join(up, "app/src/main/res/values/arrays.xml")
as_ = open(ap, "r", encoding="utf-8").read()
if "<item>2.4.1</item>" not in as_:
    as_ = as_.replace("<item>2.3.1</item>", "<item>2.3.1</item>\n        <item>2.4.1</item>", 1)
if "<item>mali-panvk27</item>" not in as_:
    as_ = as_.replace("<item>turnip27.0.0</item>", "<item>turnip27.0.0</item>\n        <item>mali-panvk27</item>", 1)
open(ap, "w", encoding="utf-8").write(as_)

# 4. AndroidManifest.xml — launch RainLauncherActivity, clean app label
mp = os.path.join(up, "app/src/main/AndroidManifest.xml")
ms = open(mp, "r", encoding="utf-8").read()
ms = ms.replace('android:label="Winlator Ludashi"',
                'android:networkSecurityConfig="@xml/network_security_config"\n        android:usesCleartextTraffic="true"\n        android:label="${rainAppLabel}"')
old_main = """        <activity
            android:name="com.winlator.cmod.MainActivity"
            android:theme="@style/AppTheme.Dark"
            android:screenOrientation="sensor"
            android:exported="true"
            android:configChanges="keyboard|keyboardHidden|orientation|screenSize|screenLayout|smallestScreenSize|density|navigation">
            <intent-filter>
                <action android:name="android.intent.action.MAIN"/>
                <category android:name="android.intent.category.LAUNCHER"/>
            </intent-filter>
        </activity>"""
new_main = """        <activity
            android:name="com.winlator.rain.RainLauncherActivity"
            android:theme="@style/AppThemeFullscreen.Dark"
            android:screenOrientation="sensorLandscape"
            android:launchMode="singleTask"
            android:exported="true"
            android:configChanges="keyboard|keyboardHidden|orientation|screenSize|screenLayout|smallestScreenSize|density|navigation|uiMode|fontScale">
            <intent-filter>
                <action android:name="android.intent.action.MAIN"/>
                <category android:name="android.intent.category.LAUNCHER"/>
            </intent-filter>
        </activity>

        <activity
            android:name="com.winlator.cmod.MainActivity"
            android:theme="@style/AppTheme.Dark"
            android:screenOrientation="sensor"
            android:exported="false"
            android:configChanges="keyboard|keyboardHidden|orientation|screenSize|screenLayout|smallestScreenSize|density|navigation" />"""
assert old_main in ms, "MainActivity block not found in AndroidManifest.xml"
ms = ms.replace(old_main, new_main, 1)
open(mp, "w", encoding="utf-8").write(ms)

# 5. TouchpadView.java — fix NPE crash + cancel delayed simTouchScreen click on UP/CANCEL
tp = os.path.join(up, "app/src/main/java/com/winlator/cmod/widget/TouchpadView.java")
ts = open(tp, "r", encoding="utf-8").read()
old_tf = "    private boolean continueClick = true;"
new_tf = "    private boolean continueClick = true;\n    private Runnable pendingClickDelay;"
assert old_tf in ts, "TouchpadView continueClick field not found"
ts = ts.replace(old_tf, new_tf, 1)
ts = ts.replace(
    "if (pointerId >= MAX_FINGERS) return true;",
    "if (pointerId < 0 || pointerId >= MAX_FINGERS) return true;"
)
old_cd = """                if (simTouchScreen) {
                    final Runnable clickDelay = () -> {
                        if (continueClick) {
                            xServer.injectPointerWarp(lastTouchedPosX, lastTouchedPosY);
                            xServer.injectPointerButtonPress(Pointer.Button.BUTTON_LEFT);
                        }
                    };
                    if (pointerId == 0) {
                        continueClick = true;
                        if (Math.hypot(fingers[0].x - lastTouchedPosX, fingers[0].y - lastTouchedPosY) * resolutionScale > EFFECTIVE_TOUCH_DISTANCE) {
                            lastTouchedPosX = fingers[0].x;
                            lastTouchedPosY = fingers[0].y;
                        }
                        postDelayed(clickDelay, CLICK_DELAYED_TIME);
                    } else if (pointerId == 1) {
                        // When put a finger on InputControl, such as a button.
                        // The pointerId that TouchPadView got won't increase from 1, so map 1 as 0 here.
                        if (numFingers < 2) {
                            continueClick = true;
                            if (Math.hypot(fingers[1].x - lastTouchedPosX, fingers[1].y - lastTouchedPosY) * resolutionScale > EFFECTIVE_TOUCH_DISTANCE) {
                                lastTouchedPosX = fingers[1].x;
                                lastTouchedPosY = fingers[1].y;
                            }
                            postDelayed(clickDelay, CLICK_DELAYED_TIME);
                        } else
                            continueClick = System.currentTimeMillis() - fingers[0].touchTime > CLICK_DELAYED_TIME;
                    }
                }"""
new_cd = """                if (simTouchScreen) {
                    if (pendingClickDelay != null) removeCallbacks(pendingClickDelay);
                    pendingClickDelay = () -> {
                        if (continueClick) {
                            xServer.injectPointerWarp(lastTouchedPosX, lastTouchedPosY);
                            xServer.injectPointerButtonPress(Pointer.Button.BUTTON_LEFT);
                        }
                    };
                    if (pointerId == 0) {
                        continueClick = true;
                        if (Math.hypot(fingers[0].x - lastTouchedPosX, fingers[0].y - lastTouchedPosY) * resolutionScale > EFFECTIVE_TOUCH_DISTANCE) {
                            lastTouchedPosX = fingers[0].x;
                            lastTouchedPosY = fingers[0].y;
                        }
                        postDelayed(pendingClickDelay, CLICK_DELAYED_TIME);
                    } else if (pointerId == 1) {
                        // When put a finger on InputControl, such as a button.
                        // The pointerId that TouchPadView got won't increase from 1, so map 1 as 0 here.
                        if (numFingers < 2) {
                            continueClick = true;
                            if (Math.hypot(fingers[1].x - lastTouchedPosX, fingers[1].y - lastTouchedPosY) * resolutionScale > EFFECTIVE_TOUCH_DISTANCE) {
                                lastTouchedPosX = fingers[1].x;
                                lastTouchedPosY = fingers[1].y;
                            }
                            postDelayed(pendingClickDelay, CLICK_DELAYED_TIME);
                        } else
                            continueClick = fingers[0] == null || System.currentTimeMillis() - fingers[0].touchTime > CLICK_DELAYED_TIME;
                    }
                }"""
assert old_cd in ts, "TouchpadView clickDelay block not found"
ts = ts.replace(old_cd, new_cd, 1)

old_cancel = """            case MotionEvent.ACTION_CANCEL:
                for (byte i = 0; i < MAX_FINGERS; i++) fingers[i] = null;
                numFingers = 0;
                break;"""
new_cancel = """            case MotionEvent.ACTION_CANCEL:
                continueClick = false;
                if (pendingClickDelay != null) {
                    removeCallbacks(pendingClickDelay);
                    pendingClickDelay = null;
                }
                if (xServer.pointer.isButtonPressed(Pointer.Button.BUTTON_LEFT)) {
                    xServer.injectPointerButtonRelease(Pointer.Button.BUTTON_LEFT);
                }
                if (xServer.pointer.isButtonPressed(Pointer.Button.BUTTON_RIGHT)) {
                    xServer.injectPointerButtonRelease(Pointer.Button.BUTTON_RIGHT);
                }
                fingerPointerButtonLeft = null;
                fingerPointerButtonRight = null;
                for (byte i = 0; i < MAX_FINGERS; i++) fingers[i] = null;
                numFingers = 0;
                break;"""
assert old_cancel in ts, "TouchpadView ACTION_CANCEL block not found"
ts = ts.replace(old_cancel, new_cancel, 1)
open(tp, "w", encoding="utf-8").write(ts)

# 6. FrameRating.java — fix enableByUser() race + per-metric HUD (FPS/CPU/RAM/Battery, hide Renderer/GPU)
fp = os.path.join(up, "app/src/main/java/com/winlator/cmod/widget/FrameRating.java")
fs_ = open(fp, "r", encoding="utf-8").read()
old_en = "        post(() -> setVisibility(View.VISIBLE));"
new_en = "        post(() -> { if (userEnabled) setVisibility(View.VISIBLE); });"
assert old_en in fs_, "FrameRating.enableByUser post() not found"
fs_ = fs_.replace(old_en, new_en, 1)

old_fr_fields = """    private final TextView tvRAM;"""
new_fr_fields = """    private final TextView tvRAM;
    private TextView tvCPU;
    private TextView tvBAT;
    private View rowFps, rowRenderer, rowGpu, rowRam, rowCpu, rowBat;
    private boolean showFps = true, showCpu = false, showRam = false, showBat = false;
    private long prevCpuTotal = -1, prevCpuIdle = -1;"""
assert old_fr_fields in fs_, "FrameRating tvRAM field not found"
fs_ = fs_.replace(old_fr_fields, new_fr_fields, 1)

old_fr_init = """        this.graphicsDriverConfig = graphicsDriverConfig;
        addView(view);
    }"""
new_fr_init = """        this.graphicsDriverConfig = graphicsDriverConfig;
        rowFps = (View) tvFPS.getParent();
        rowRenderer = (View) tvRenderer.getParent();
        rowGpu = (View) tvGPU.getParent();
        rowRam = (View) tvRAM.getParent();
        if (rowRenderer != null) rowRenderer.setVisibility(View.GONE);
        if (rowGpu != null) rowGpu.setVisibility(View.GONE);
        if (view instanceof android.widget.LinearLayout) {
            android.widget.LinearLayout container = (android.widget.LinearLayout) view;
            tvCPU = appendMetricRow(container, "CPU:", 0xFFFFB74D);
            rowCpu = (View) tvCPU.getParent();
            rowCpu.setVisibility(View.GONE);
            tvBAT = appendMetricRow(container, "BAT:", 0xFF81C784);
            rowBat = (View) tvBAT.getParent();
            rowBat.setVisibility(View.GONE);
        }
        applyRowVisibility();
        addView(view);
    }

    private TextView appendMetricRow(android.widget.LinearLayout parent, String labelText, int labelColor) {
        float d = context.getResources().getDisplayMetrics().density;
        android.widget.LinearLayout row = new android.widget.LinearLayout(context);
        row.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        row.setBackgroundColor(0x33000000);
        int p = Math.round(2 * d);
        row.setPadding(p, p, p, p);
        android.widget.LinearLayout.LayoutParams rlp = new android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = Math.round(2 * d);
        rlp.leftMargin = Math.round(10 * d);

        TextView lbl = new TextView(context);
        lbl.setText(labelText);
        lbl.setTextColor(labelColor);
        lbl.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 12f);
        lbl.setTypeface(null, android.graphics.Typeface.BOLD);
        lbl.setIncludeFontPadding(false);
        lbl.setMaxLines(1);
        android.widget.LinearLayout.LayoutParams llp = new android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT);
        llp.rightMargin = Math.round(5 * d);
        row.addView(lbl, llp);

        TextView val = new TextView(context);
        val.setText("--");
        val.setTextColor(Color.WHITE);
        val.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 12f);
        val.setTypeface(null, android.graphics.Typeface.BOLD);
        val.setIncludeFontPadding(false);
        val.setMaxLines(1);
        row.addView(val);

        parent.addView(row, rlp);
        return val;
    }

    private void applyRowVisibility() {
        if (rowFps != null) rowFps.setVisibility(showFps ? View.VISIBLE : View.GONE);
        if (rowRenderer != null) rowRenderer.setVisibility(View.GONE);
        if (rowGpu != null) rowGpu.setVisibility(View.GONE);
        if (rowRam != null) rowRam.setVisibility(showRam ? View.VISIBLE : View.GONE);
        if (rowCpu != null) rowCpu.setVisibility(showCpu ? View.VISIBLE : View.GONE);
        if (rowBat != null) rowBat.setVisibility(showBat ? View.VISIBLE : View.GONE);
    }

    public void setMetrics(boolean fps, boolean cpu, boolean ram, boolean bat) {
        this.showFps = fps;
        this.showCpu = cpu;
        this.showRam = ram;
        this.showBat = bat;
        post(this::applyRowVisibility);
    }

    private String readCpuUsageText() {
        try (BufferedReader r = new BufferedReader(new FileReader("/proc/stat"))) {
            String line = r.readLine();
            if (line != null && line.startsWith("cpu ")) {
                String[] parts = line.trim().split("\\\\s+");
                if (parts.length >= 5) {
                    long user = Long.parseLong(parts[1]);
                    long nice = Long.parseLong(parts[2]);
                    long sys = Long.parseLong(parts[3]);
                    long idle = Long.parseLong(parts[4]);
                    long iowait = parts.length > 5 ? Long.parseLong(parts[5]) : 0;
                    long irq = parts.length > 6 ? Long.parseLong(parts[6]) : 0;
                    long soft = parts.length > 7 ? Long.parseLong(parts[7]) : 0;
                    long total = user + nice + sys + idle + iowait + irq + soft;
                    long idleAll = idle + iowait;
                    if (prevCpuTotal >= 0 && total > prevCpuTotal) {
                        long dTotal = total - prevCpuTotal;
                        long dIdle = Math.max(0L, idleAll - prevCpuIdle);
                        int pct = (int) Math.max(0L, Math.min(100L, ((dTotal - dIdle) * 100L) / dTotal));
                        prevCpuTotal = total;
                        prevCpuIdle = idleAll;
                        return pct + "%";
                    }
                    prevCpuTotal = total;
                    prevCpuIdle = idleAll;
                    return "--";
                }
            }
        } catch (Throwable ignored) {}
        // Fallback for non-rooted Android 8+ where /proc/stat is SELinux-restricted: freq utilization ratio
        try {
            int cores = Math.max(1, Runtime.getRuntime().availableProcessors());
            double ratioSum = 0;
            int counted = 0;
            for (int i = 0; i < cores; i++) {
                java.io.File curF = new java.io.File("/sys/devices/system/cpu/cpu" + i + "/cpufreq/scaling_cur_freq");
                java.io.File maxF = new java.io.File("/sys/devices/system/cpu/cpu" + i + "/cpufreq/cpuinfo_max_freq");
                if (!curF.isFile() || !maxF.isFile()) continue;
                try (BufferedReader rc = new BufferedReader(new FileReader(curF));
                     BufferedReader rm = new BufferedReader(new FileReader(maxF))) {
                    long cur = Long.parseLong(rc.readLine().trim());
                    long max = Long.parseLong(rm.readLine().trim());
                    if (max > 0) {
                        ratioSum += Math.min(1.0, (double) cur / (double) max);
                        counted++;
                    }
                } catch (Throwable ignored2) {}
            }
            if (counted > 0) return Math.round((ratioSum / counted) * 100.0) + "%";
        } catch (Throwable ignored) {}
        return "N/A";
    }

    private String readBatteryText() {
        try {
            android.os.BatteryManager bm = (android.os.BatteryManager) context.getSystemService(Context.BATTERY_SERVICE);
            if (bm != null) {
                int cap = bm.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY);
                if (cap >= 0 && cap <= 100) return cap + "%";
            }
        } catch (Throwable ignored) {}
        return "N/A";
    }"""
assert old_fr_init in fs_, "FrameRating constructor tail not found"
fs_ = fs_.replace(old_fr_init, new_fr_init, 1)

old_fr_run = """        tvFPS.setText(text);
        tvRAM.setText(getAvailableRAM() + " GB Used / " + totalRAM + " Total");"""
new_fr_run = """        if (showFps) tvFPS.setText(text);
        if (showRam) tvRAM.setText(getAvailableRAM() + " / " + totalRAM);
        if (showCpu && tvCPU != null) tvCPU.setText(readCpuUsageText());
        if (showBat && tvBAT != null) tvBAT.setText(readBatteryText());"""
assert old_fr_run in fs_, "FrameRating run() body not found"
fs_ = fs_.replace(old_fr_run, new_fr_run, 1)
open(fp, "w", encoding="utf-8").write(fs_)

# 6b. NotificationService.java — Rain Frontier branding & clean exit
np = os.path.join(up, "app/src/main/java/com/winlator/cmod/services/NotificationService.java")
ns = open(np, "r", encoding="utf-8").read()
ns = ns.replace('.setContentTitle("Winlator")', '.setContentTitle("Rain Frontier")')
ns = ns.replace('.setContentText("Winlator is running")', '.setContentText("Rain Frontier is running")')
ns = ns.replace('"Winlator::KeepAlive"', '"RainFrontier::KeepAlive"')
ns = ns.replace('"WinlatorNotificationExit"', '"RainExit"')
open(np, "w", encoding="utf-8").write(ns)

# 7. InputControlsView.java — add RainFreeCamListener
icp = os.path.join(up, "app/src/main/java/com/winlator/cmod/widget/InputControlsView.java")
ics = open(icp, "r", encoding="utf-8").read()
old_f = "    private boolean showTouchscreenControls = true;"
new_f = """    private boolean showTouchscreenControls = true;
    public interface RainFreeCamListener { boolean onUnhandledTouch(MotionEvent event); }
    private RainFreeCamListener rainFreeCamListener;
    public void setRainFreeCamListener(RainFreeCamListener l) { this.rainFreeCamListener = l; }"""
assert old_f in ics, "showTouchscreenControls not found"
ics = ics.replace(old_f, new_f, 1)
ics = ics.replace(
    "if (!handled) touchpadView.onTouchEvent(event);",
    "if (!handled && (rainFreeCamListener == null || !rainFreeCamListener.onUnhandledTouch(event))) touchpadView.onTouchEvent(event);"
)
ics = ics.replace(
    "if (!handled && !forwardedToTouchpad) {\n                            forwardedToTouchpad = true;\n                            touchpadView.onTouchEvent(event);",
    "if (!handled && !forwardedToTouchpad) {\n                            forwardedToTouchpad = true;\n                            if (rainFreeCamListener == null || !rainFreeCamListener.onUnhandledTouch(event)) touchpadView.onTouchEvent(event);"
)
open(icp, "w", encoding="utf-8").write(ics)

# 8. DXVKConfigDialog.java — always enable DXVK_ASYNC, DXVK_GPLASYNCCACHE & dynamic compilerThreads
dxp = os.path.join(up, "app/src/main/java/com/winlator/cmod/contentdialog/DXVKConfigDialog.java")
dxs = open(dxp, "r", encoding="utf-8").read()
dxs = dxs.replace(
    '        String async = config.get("async");\n        if (!async.isEmpty() && !async.equals("0"))\n            envVars.put("DXVK_ASYNC", "1");',
    '        envVars.put("DXVK_ASYNC", "1");'
)
dxs = dxs.replace(
    '        String asyncCache = config.get("asyncCache");\n        if (!asyncCache.isEmpty() && !asyncCache.equals("0"))\n            envVars.put("DXVK_GPLASYNCCACHE", "1");',
    '        envVars.put("DXVK_GPLASYNCCACHE", "1");'
)
dxs = dxs.replace(
    'content += "dxgi.maxFrameLatency = 1";',
    'String ct = config.get("compilerThreads");\n            int nct = 2; try { if (!ct.isEmpty()) nct = Math.max(2, Math.min(4, Integer.parseInt(ct))); } catch (Exception ignored) {}\n            content += "dxgi.maxFrameLatency = 1; d3d9.maxFrameLatency = 1; d3d9.samplerAnisotropy = 0; dxvk.allowMemoryOvercommit = True; dxvk.numCompilerThreads = " + nct;'
)
open(dxp, "w", encoding="utf-8").write(dxs)

# 9. XServerDisplayActivity.java — mount RainGameOverlay, skip Winlator HUD/sidebar/dialogs, exec_path/exec_args, clean exit
xp = os.path.join(up, "app/src/main/java/com/winlator/cmod/XServerDisplayActivity.java")
xs = open(xp, "r", encoding="utf-8").read()

old_field = "    private FrameRating classicHud = null;"
new_field = "    private FrameRating classicHud = null;\n    private com.winlator.rain.RainGameOverlay rainGameOverlay;"
assert old_field in xs, "classicHud field not found"
xs = xs.replace(old_field, new_field, 1)

old_pre = "        if (!removeLoadingBarWhenBootingGames) preloaderDialog.show(R.string.starting_up);"
new_pre = '        if (!removeLoadingBarWhenBootingGames && !getIntent().getBooleanExtra("rain_return_to_launcher", false)) preloaderDialog.show(R.string.starting_up);'
assert old_pre in xs, "preloaderDialog.show not found"
xs = xs.replace(old_pre, new_pre, 1)

old_back = """    @Override
    public void onBackPressed() {
        if (environment != null) {
            if (!drawerLayout.isDrawerOpen(GravityCompat.START)) {
                drawerLayout.openDrawer(GravityCompat.START);
            } else
                drawerLayout.closeDrawers();
        }
    }"""
new_back = """    @Override
    public void onBackPressed() {
        if (rainGameOverlay != null && rainGameOverlay.onBackPressed()) return;
        if (environment != null) {
            if (!drawerLayout.isDrawerOpen(GravityCompat.START)) {
                drawerLayout.openDrawer(GravityCompat.START);
            } else
                drawerLayout.closeDrawers();
        }
    }"""
assert old_back in xs, "onBackPressed not found"
xs = xs.replace(old_back, new_back, 1)

old_4f = """        touchpadView.setFourFingersTapCallback(() -> {
            if (!drawerLayout.isDrawerOpen(GravityCompat.START))
                drawerLayout.openDrawer(GravityCompat.START);
        });"""
new_4f = """        touchpadView.setFourFingersTapCallback(() -> {
            if (getIntent().getBooleanExtra("rain_return_to_launcher", false)) return;
            if (!drawerLayout.isDrawerOpen(GravityCompat.START))
                drawerLayout.openDrawer(GravityCompat.START);
        });"""
assert old_4f in xs, "fourFingersTapCallback not found"
xs = xs.replace(old_4f, new_4f, 1)

# Disable upstream WinlatorHUD / duplicate FrameRating in Rain mode (RainGameOverlay owns the single HUD)
old_uhud = """        if (container != null) {
            int hudMode = getHudMode();"""
new_uhud = """        if (container != null && !getIntent().getBooleanExtra("rain_return_to_launcher", false)) {
            int hudMode = getHudMode();"""
assert old_uhud in xs, "upstream hudMode block not found"
xs = xs.replace(old_uhud, new_uhud, 1)

# Only bind renderer.setFrameRating(classicHud) in Rain mode when hudMode > 0
old_obs = "        AppUtils.observeSoftKeyboardVisibility(drawerLayout, renderer::setScreenOffsetYRelativeToCursor);"
new_obs = """        AppUtils.observeSoftKeyboardVisibility(drawerLayout, renderer::setScreenOffsetYRelativeToCursor);
        if (getIntent().getBooleanExtra("rain_return_to_launcher", false)) {
            if (classicHud == null) {
                classicHud = new FrameRating(this, graphicsDriverConfig);
                classicHud.setVisibility(View.GONE);
                rootView.addView(classicHud);
                renderer.setFrameRating(classicHud);
            }
            if (getHudMode() == 0) {
                classicHud.disableByUser(false);
                classicHud.setVisibility(View.GONE);
            }
            winHandler.setInputType(WinHandler.FLAG_INPUT_TYPE_XINPUT);
            rainGameOverlay = new com.winlator.rain.RainGameOverlay(
                    this, rootView, renderer, touchpadView, inputControlsView, classicHud,
                    inputControlsManager, getIntent(),
                    new com.winlator.rain.RainGameOverlay.Actions() {
                        @Override public void showVirtualGamepad(ControlsProfile profile) {
                            showInputControls(profile);
                        }
                        @Override public void hideVirtualGamepad() {
                            hideInputControls();
                        }
                        @Override public void returnToLauncher() {
                            exit();
                        }
                    });
            inputControlsView.setRainFreeCamListener(rainGameOverlay::handleUnhandledTouch);
        }"""
assert old_obs in xs, "observeSoftKeyboardVisibility hook not found"
xs = xs.replace(old_obs, new_obs, 1)

old_res = "    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {\n        super.onActivityResult(requestCode, resultCode, data);"
new_res = "    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {\n        super.onActivityResult(requestCode, resultCode, data);\n        if (requestCode == 9912 && rainGameOverlay != null) rainGameOverlay.onControlsEdited();\n        if (requestCode == com.winlator.rain.RainGameOverlay.REQ_IMPORT_LAYOUT && resultCode == RESULT_OK && rainGameOverlay != null) rainGameOverlay.onLayoutFilePicked(data);"
assert old_res in xs, "onActivityResult not found"
xs = xs.replace(old_res, new_res, 1)

# Keep Wine processes alive while editing layout or briefly backgrounding Rain (prevents server DC!)
old_onres = "            if (shouldSuspendGuestOnPause(shortcut)) {"
new_onres = '            if (!getIntent().getBooleanExtra("rain_return_to_launcher", false) && shouldSuspendGuestOnPause(shortcut)) {'
assert old_onres in xs, "onResume shouldSuspendGuestOnPause not found"
xs = xs.replace(old_onres, new_onres, 1)

old_onpause = "            boolean suspendGuest = shouldSuspendGuestOnPause(shortcut);"
new_onpause = '            boolean suspendGuest = !getIntent().getBooleanExtra("rain_return_to_launcher", false) && shouldSuspendGuestOnPause(shortcut);'
assert old_onpause in xs, "onPause shouldSuspendGuestOnPause not found"
xs = xs.replace(old_onpause, new_onpause, 1)

old_exit = """    private void exit() {
        if (!exiting.compareAndSet(false, true)) return;
        saveSidebarGraphicsState();"""
new_exit = """    private void exit() {
        if (!exiting.compareAndSet(false, true)) return;
        if (getIntent().getBooleanExtra("rain_return_to_launcher", false)) {
            com.winlator.rain.RainGameOverlay.clearSessionActive();
        }
        saveSidebarGraphicsState();"""
assert old_exit in xs, "exit() not found in XServerDisplayActivity"
xs = xs.replace(old_exit, new_exit, 1)

old_dest = "    protected void onDestroy() {\n        NotificationManagerCompat.from(this).cancel(NOTIFICATION_ID);"
new_dest = """    protected void onDestroy() {
        com.winlator.rain.RainGameOverlay.clearSessionActive();
        if (rainGameOverlay != null) rainGameOverlay.destroy();
        NotificationManagerCompat.from(this).cancel(NOTIFICATION_ID);
        NotificationManagerCompat.from(this).cancel(MainActivity.NOTIFICATION_ID);
        stopService(new Intent(this, com.winlator.cmod.services.NotificationService.class));
        if (getIntent().getBooleanExtra("rain_return_to_launcher", false)) {
            com.winlator.rain.RainRuntimeSetup.killOrphanWineProcesses();
        }"""
assert old_dest in xs, "onDestroy not found"
xs = xs.replace(old_dest, new_dest, 1)

old_finish = """    private void finishGameActivity() {
        Uri referrer = getReferrer();"""
new_finish = """    private void finishGameActivity() {
        if (getIntent().getBooleanExtra("rain_return_to_launcher", false)) {
            com.winlator.rain.RainGameOverlay.clearSessionActive();
            NotificationManagerCompat.from(this).cancel(NOTIFICATION_ID);
            NotificationManagerCompat.from(this).cancel(MainActivity.NOTIFICATION_ID);
            stopService(new Intent(this, com.winlator.cmod.services.NotificationService.class));
            com.winlator.rain.RainRuntimeSetup.killOrphanWineProcesses();
            finish();
            return;
        }
        Uri referrer = getReferrer();"""
assert old_finish in xs, "finishGameActivity not found"
xs = xs.replace(old_finish, new_finish, 1)

old_setup = """        if (!dxwrapper.equals(container.getExtra("dxwrapper"))) {
            extractDXWrapperFiles(dxwrapper);
            container.putExtra("dxwrapper", dxwrapper);
            containerDataChanged = true;
        }"""
new_setup = """        if (!dxwrapper.equals(container.getExtra("dxwrapper"))) {
            extractDXWrapperFiles(dxwrapper);
            container.putExtra("dxwrapper", dxwrapper);
            containerDataChanged = true;
        }
        if (getIntent().getBooleanExtra("rain_return_to_launcher", false)) {
            com.winlator.rain.RainRuntimeSetup.ensureReady(this, container, getIntent().getStringExtra("rain_root_dir"));
        }"""
assert old_setup in xs, "setupWineSystemFiles hook not found"
xs = xs.replace(old_setup, new_setup, 1)

old_sim = """            if (controlsProfile.isEmpty()) {

                simulateConfirmInputControlsDialog();
            }"""
new_sim = """            if (controlsProfile.isEmpty() && !getIntent().getBooleanExtra("rain_return_to_launcher", false)) {

                simulateConfirmInputControlsDialog();
            }"""
assert old_sim in xs, "simulateConfirmInputControlsDialog hook not found"
xs = xs.replace(old_sim, new_sim, 1)

old_sb_hide = "        setupSidebarInputControls();"
new_sb_hide = """        if (getIntent().getBooleanExtra("rain_return_to_launcher", false)) {
            View sbv = findViewById(R.id.SidebarScrollView);
            if (sbv != null) sbv.setVisibility(View.GONE);
        }
        setupSidebarInputControls();"""
assert old_sb_hide in xs, "setupSidebarInputControls hook not found"
xs = xs.replace(old_sb_hide, new_sb_hide, 1)

# Clean all notification branding from Winlator -> Rain Frontier
xs = xs.replace('String name = "Winlator";', 'String name = "Rain Frontier";')
xs = xs.replace('.setContentTitle("Winlator")', '.setContentTitle("Rain Frontier")')
xs = xs.replace('.setContentText("Winlator is running, do not kill or swipe this notification")', '.setContentText("Rain Frontier is running")')
xs = xs.replace(
    'Intent notificationIntent = new Intent(this, XServerDisplayActivity.class);',
    'Intent notificationIntent = new Intent(this, XServerDisplayActivity.class)\n                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);'
)

old_exec = """        } else {

            if (envVars.has("EXTRA_EXEC_ARGS")) {"""
new_exec = """        } else if (getIntent().hasExtra("exec_path")) {
            String unixPath = getIntent().getStringExtra("exec_path");
            String extraArgs = getIntent().getStringExtra("exec_args");
            String dirPath = FileUtils.getDirname(unixPath);
            String filename = FileUtils.getName(unixPath);
            String dosDir = dirPath;
            for (String[] drive : container.drivesIterator()) {
                if (dirPath.equals(drive[1])) {
                    dosDir = drive[0] + ":\\\\";
                    break;
                } else if (dirPath.startsWith(drive[1] + "/")) {
                    dosDir = drive[0] + ":\\\\" + dirPath.substring(drive[1].length() + 1).replace("/", "\\\\");
                    break;
                }
            }
            args += "/dir " + StringUtils.escapeDOSPath(dosDir) + " \\"" + filename + "\\""
                    + (extraArgs != null && !extraArgs.isEmpty() ? " " + extraArgs : "");
        } else {

            if (envVars.has("EXTRA_EXEC_ARGS")) {"""
assert old_exec in xs, "getWineStartCommand exec_path hook not found"
xs = xs.replace(old_exec, new_exec, 1)

open(xp, "w", encoding="utf-8").write(xs)

# 10. ControlsEditorActivity.java — wire Done (Save & Exit) checkmark button in toolbar
cep = os.path.join(up, "app/src/main/java/com/winlator/cmod/ControlsEditorActivity.java")
ces = open(cep, "r", encoding="utf-8").read()
old_ce = """                    startActivityForResult(intent, PICK_ICON_REQUEST);
                });"""
new_ce = """                    startActivityForResult(intent, PICK_ICON_REQUEST);
                }, () -> {
                    if (profile != null) profile.save();
                    finish();
                });"""
assert old_ce in ces, "ControlsEditorComposeHost.create call not found in ControlsEditorActivity.java"
ces = ces.replace(old_ce, new_ce, 1)
open(cep, "w", encoding="utf-8").write(ces)

# 11. ControlsEditorComposeHost.kt — (a) create(..., onDone) overload, (b) fix BindingField recomposition & family reset
chp = os.path.join(up, "app/src/main/java/com/winlator/cmod/ui/inputcontrols/ControlsEditorComposeHost.kt")
chs = open(chp, "r", encoding="utf-8").read()
old_create = """    @JvmStatic
    fun create(context: Context, profile: ControlsProfile, canvas: InputControlsView, callbacks: Callbacks): ComposeView {
        val revision = mutableIntStateOf(0)
        return ComposeView(context).apply {
            tag = revision
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent { WinZTheme { Editor(profile, canvas, callbacks, revision.intValue, embedCanvas = true, onDone = null) } }
        }
    }"""
new_create = """    @JvmStatic
    fun create(context: Context, profile: ControlsProfile, canvas: InputControlsView, callbacks: Callbacks): ComposeView {
        return create(context, profile, canvas, callbacks, null)
    }

    @JvmStatic
    fun create(context: Context, profile: ControlsProfile, canvas: InputControlsView, callbacks: Callbacks, onDone: Runnable?): ComposeView {
        val revision = mutableIntStateOf(0)
        return ComposeView(context).apply {
            tag = revision
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent { WinZTheme { Editor(profile, canvas, callbacks, revision.intValue, embedCanvas = true, onDone = onDone?.let { { it.run() } }) } }
        }
    }"""
assert old_create in chs, "create() not found in ControlsEditorComposeHost.kt"
chs = chs.replace(old_create, new_create, 1)

old_bf_call = """    bindingLabels.forEachIndexed { index, label ->
        key(type, index) { BindingField(stringResource(label), element, index, save) }
    }"""
new_bf_call = """    bindingLabels.forEachIndexed { index, label ->
        key(type, index) { BindingField(stringResource(label), element, index, revision, save) }
    }"""
assert old_bf_call in chs, "BindingField call not found in ControlsEditorComposeHost.kt"
chs = chs.replace(old_bf_call, new_bf_call, 1)

old_bf = """@Composable
private fun BindingField(label: String, element: ControlElement, index: Int, save: () -> Unit) {
    val current = element.getBindingAt(index)
    var family by remember(element, index, current) {
        mutableIntStateOf(if (current.isMouse) 1 else if (current.isGamepad) 2 else 0)
    }
    val options = when (family) {
        1 -> Binding.mouseBindingValues().toList()
        2 -> Binding.gamepadBindingValues().toList()
        else -> Binding.keyboardBindingValues().toList()
    }
    Text(label, style = MaterialTheme.typography.labelMedium)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.weight(1f)) {
            Choice(uiStr(R.string.ui_input), family, listOf(0, 1, 2), { listOf("Keyboard", "Mouse", "Gamepad")[it] }) { family = it }
        }
        Box(Modifier.weight(1f)) {
            Choice(uiStr(R.string.binding), current, options, { it.toString() }) {
                if (it != element.getBindingAt(index)) { element.setBindingAt(index, it); save() }
            }
        }
    }
}"""
new_bf = """@Composable
private fun BindingField(label: String, element: ControlElement, index: Int, revision: Int, save: () -> Unit) {
    var current by remember(element, index, revision) { mutableStateOf(element.getBindingAt(index)) }
    var family by remember(element, index) {
        mutableIntStateOf(if (current.isMouse) 1 else if (current.isGamepad) 2 else 0)
    }
    val options = when (family) {
        1 -> listOf(Binding.NONE) + Binding.mouseBindingValues().toList()
        2 -> listOf(Binding.NONE) + Binding.gamepadBindingValues().toList()
        else -> listOf(Binding.NONE) + Binding.keyboardBindingValues().toList()
    }
    val currentMatchesFamily = current == Binding.NONE || when (family) {
        1 -> current.isMouse
        2 -> current.isGamepad
        else -> !current.isMouse && !current.isGamepad
    }
    val shownBinding = if (currentMatchesFamily) current else Binding.NONE
    Text(label, style = MaterialTheme.typography.labelMedium)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.weight(1f)) {
            Choice(uiStr(R.string.ui_input), family, listOf(0, 1, 2), { listOf("Keyboard", "Mouse", "Gamepad")[it] }) { family = it }
        }
        Box(Modifier.weight(1f)) {
            Choice(uiStr(R.string.binding), shownBinding, options, { if (it == Binding.NONE) "Select..." else it.toString() }) {
                current = it
                if (it != element.getBindingAt(index)) { element.setBindingAt(index, it); save() }
            }
        }
    }
}"""
assert old_bf in chs, "BindingField function not found in ControlsEditorComposeHost.kt"
chs = chs.replace(old_bf, new_bf, 1)
open(chp, "w", encoding="utf-8").write(chs)

print("All Bionic patches applied cleanly.")
PY

echo "[4/4] Building Rain Frontier Bionic APK(s) (target=$BUILD_TARGET)..."
printf "sdk.dir=%s\n" "${ANDROID_HOME:-$HOME/Android/Sdk}" > "$UP/local.properties"
if ! grep -q "com.winlator.rain" "$APP/proguard-rules.pro" 2>/dev/null; then
  cat >> "$APP/proguard-rules.pro" <<'PG'

# Keep Rain Frontier WebView JS bridge and JNI callbacks
-keep class com.winlator.rain.** { *; }
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
PG
fi

mkdir -p "$ROOT/build"
chmod +x "$UP/gradlew"

build_variant() {
  local pkg="$1"
  local label="$2"
  local out_name="$3"
  echo "  -> Building $out_name ($pkg / '$label')..."
  (cd "$UP" && ./gradlew :app:assembleRelease -PappId="$pkg" -PappLabel="$label" --no-daemon)
  cp -f "$APP/build/outputs/apk/release/app-release-unsigned.apk" "$ROOT/build/$out_name"
  ls -lh "$ROOT/build/$out_name"
}

if [ "$BUILD_TARGET" = "standard" ] || [ "$BUILD_TARGET" = "both" ]; then
  build_variant "com.rainfrontier.android" "Rain Frontier" "RainFrontier-Standard.apk"
fi
if [ "$BUILD_TARGET" = "ludashi" ] || [ "$BUILD_TARGET" = "both" ]; then
  build_variant "com.ludashi.benchmark" "Rain Frontier" "RainFrontier-Ludashi.apk"
fi

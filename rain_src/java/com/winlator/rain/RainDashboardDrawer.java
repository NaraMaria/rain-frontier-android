package com.winlator.rain;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.os.Debug;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import com.winlator.ControlsEditorActivity;
import com.winlator.ExternalControllerBindingsActivity;
import com.winlator.container.GraphicsDrivers;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Guild-Stone slide-in Dashboard drawer shared across Launcher and Client views.
 *
 * Emulation internals (DXVK, Box64/FEXCore, sync, audio, and font mapping) are
 * configured automatically in the background.
 */
public final class RainDashboardDrawer {
    public static final String PREFS_NAME = "rain_frontier_prefs";

    public static final String KEY_DRIVER = "ov_driver";          // auto|turnip|vortek|system
    public static final String KEY_FULLSCREEN = "ov_fullscreen";  // boolean (16:9 Fit vs Fullscreen)
    public static final String KEY_HUD_ENABLED = "ov_hud_on";
    public static final String KEY_HUD_FPS = "ov_hud_fps";
    public static final String KEY_HUD_CPU = "ov_hud_cpu";
    public static final String KEY_HUD_RAM = "ov_hud_ram";
    public static final String KEY_HUD_BAT = "ov_hud_bat";
    public static final String KEY_LOW_RAM = "ov_low_ram";
    public static final String KEY_PAD_VISIBLE = "ov_pad_vis";
    public static final String KEY_AUTO_HIDE_PAD = "ov_auto_hide_pad";
    public static final String KEY_PAD_HAPTICS = "ov_pad_haptics";
    public static final String KEY_PAD_OPACITY = "ov_pad_opacity"; // 20..90 (default 45)
    public static final String KEY_PAD_SCALE = "ov_pad_scale";     // 70..130 (default 100 -> 1.0x)
    public static final String KEY_TOUCH_DRAG_CAM = "ov_touch_drag_cam"; // boolean (default true)
    public static final String KEY_CAM_SENS = "ov_cam_sens";       // 3..30 (0.3x..3.0x, default 10)
    public static final String KEY_INVERT_Y = "ov_invert_y";       // boolean (default false)
    public static final String KEY_MASTER_MUTED = "ov_master_muted";
    public static final String KEY_MASTER_VOL = "ov_master_vol";   // 0..100
    public static final String KEY_SAFE_MODE = "ov_safe_mode";

    private interface IntConsumer { void accept(int v); }
    private interface BoolConsumer { void accept(boolean v); }

    public interface Host {
        boolean isInGame();
        RainDeviceProfile getAutoProfile();
        String getRainRootDir();
        String getGameFolder();
        String getGameResolutionLabel();
        String getRendererLabel();
        void onFullscreenChanged(boolean fullscreen);
        void onHudSettingsChanged(boolean enabled, boolean fps, boolean cpu, boolean ram, boolean bat);
        void onVirtualPadSettingsChanged(boolean visible, boolean autoHideBt, int opacityPct, int scalePct);
        void onCameraSettingsChanged(boolean dragCam, int sensTenths, boolean invertY);
        void openImportLauncherExe();
        void openRestartApp();
        void requestReturnToLauncher(boolean force);
        void openControlsEditor();
    }

    private final Activity activity;
    private final FrameLayout root;
    private final SharedPreferences prefs;
    private final Host host;

    private FrameLayout scrim;
    private LinearLayout panel;
    private Integer savedVolBeforeMute;

    public RainDashboardDrawer(Activity activity, FrameLayout root, SharedPreferences prefs, Host host) {
        this.activity = activity;
        this.root = root;
        this.prefs = prefs;
        this.host = host;
    }

    public boolean isOpen() {
        return scrim != null;
    }

    public void toggle() {
        if (isOpen()) close();
        else open();
    }

    public void close() {
        if (scrim == null || panel == null) return;
        final FrameLayout s = scrim;
        final LinearLayout p = panel;
        scrim = null;
        panel = null;
        p.animate().translationX(-Math.max(p.getWidth(), 400)).setDuration(180).withEndAction(() -> {
            try { root.removeView(s); } catch (Throwable ignored) {}
        }).start();
    }

    public void open() {
        if (root == null || scrim != null) return;
        final float d = activity.getResources().getDisplayMetrics().density;
        final int pad = Math.round(16 * d);
        final int gap = Math.round(10 * d);
        final int rootW = root.getWidth() > 0 ? root.getWidth() : activity.getResources().getDisplayMetrics().widthPixels;
        final int drawerW = Math.max(Math.round(330 * d),
                Math.min(Math.round(420 * d), Math.round(rootW * 0.46f)));
        final boolean inGame = host.isInGame();

        scrim = new FrameLayout(activity);
        scrim.setBackgroundColor(0x73000000);
        scrim.setElevation(16f * d);
        scrim.setOnClickListener(v -> close());

        panel = new LinearLayout(activity);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setElevation(18f * d);
        GradientDrawable drawerBg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xF7211E1C, 0xF7161413, 0xF7110F0E});
        panel.setBackground(drawerBg);
        panel.setOnClickListener(v -> {});

        View topTrim = new View(activity);
        topTrim.setBackground(makeRainStoneTrimDrawable(d));
        panel.addView(topTrim, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Math.round(10 * d)));

        LinearLayout inner = new LinearLayout(activity);
        inner.setOrientation(LinearLayout.VERTICAL);
        inner.setPadding(pad, Math.round(12 * d), pad, Math.round(10 * d));

        // Header
        LinearLayout hdr = new LinearLayout(activity);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(activity);
        title.setText("Dashboard");
        title.setTextColor(0xFFF3F3F3);
        title.setTextSize(17.5f);
        title.setTypeface(null, Typeface.BOLD);
        hdr.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Button closeBtn = makeRainPillBtn(d, "Close", false);
        closeBtn.setTextSize(12f);
        closeBtn.setPadding(Math.round(14 * d), Math.round(7 * d), Math.round(14 * d), Math.round(7 * d));
        closeBtn.setOnClickListener(v -> close());
        hdr.addView(closeBtn);
        inner.addView(hdr);

        final LinearLayout tabBody = new LinearLayout(activity);
        tabBody.setOrientation(LinearLayout.VERTICAL);
        tabBody.setPadding(0, Math.round(4 * d), 0, Math.round(16 * d));

        final LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rowLp.setMargins(0, 0, 0, gap);

        final ScrollView scroll = new ScrollView(activity);
        scroll.setVerticalScrollBarEnabled(false);

        final Runnable[] renderTab = new Runnable[3];

        // TAB 0: Display
        renderTab[0] = () -> {
            tabBody.removeAllViews();
            tabBody.addView(makeSectionHeader(d, "Display & Resolution"));

            boolean fs = prefs.getBoolean(KEY_FULLSCREEN, false);
            tabBody.addView(makeSegmentCard(d,
                    "Aspect Ratio",
                    "16:9 preserves the original aspect ratio without stretching. Fullscreen stretches the image across the entire screen.",
                    new String[]{"16:9 (Fit)", "Fullscreen"},
                    fs ? 1 : 0,
                    idx -> {
                        boolean on = (idx == 1);
                        prefs.edit().putBoolean(KEY_FULLSCREEN, on).apply();
                        host.onFullscreenChanged(on);
                    }), rowLp);

            tabBody.addView(makeSectionHeader(d, "Graphics Driver & Performance"));

            String curDrv = prefs.getString(KEY_DRIVER, "auto");
            int drvIdx = "turnip".equals(curDrv) ? 1
                    : "vortek".equals(curDrv) ? 2
                    : "system".equals(curDrv) ? 3 : 0;
            String[] drvKeys = {"auto", GraphicsDrivers.TURNIP, GraphicsDrivers.VORTEK, "system"};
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
            tabBody.addView(drvCard, rowLp);

            tabBody.addView(makeSectionHeader(d, "Monitoring"));
            LinearLayout rHud = makeGuildCard(d, true);
            LinearLayout rHudTop = new LinearLayout(activity);
            rHudTop.setOrientation(LinearLayout.HORIZONTAL);
            rHudTop.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout hudTxt = new LinearLayout(activity);
            hudTxt.setOrientation(LinearLayout.VERTICAL);
            hudTxt.setPadding(0, 0, Math.round(10 * d), 0);
            hudTxt.addView(makeCardTitle("Performance HUD"));
            hudTxt.addView(makeCardDesc(d, "Shows live stats during gameplay."));
            rHudTop.addView(hudTxt, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            final boolean[] hudFlags = {
                    prefs.getBoolean(KEY_HUD_ENABLED, true),
                    prefs.getBoolean(KEY_HUD_FPS, true),
                    prefs.getBoolean(KEY_HUD_CPU, false),
                    prefs.getBoolean(KEY_HUD_RAM, false),
                    prefs.getBoolean(KEY_HUD_BAT, false),
            };
            rHudTop.addView(makeModernSwitch(d, hudFlags[0], on -> {
                hudFlags[0] = on;
                prefs.edit().putBoolean(KEY_HUD_ENABLED, on).apply();
                host.onHudSettingsChanged(hudFlags[0], hudFlags[1], hudFlags[2], hudFlags[3], hudFlags[4]);
            }));
            rHud.addView(rHudTop);

            LinearLayout chips = new LinearLayout(activity);
            chips.setOrientation(LinearLayout.HORIZONTAL);
            chips.setPadding(0, Math.round(10 * d), 0, 0);
            String[] chipKeys = {KEY_HUD_FPS, KEY_HUD_CPU, KEY_HUD_RAM, KEY_HUD_BAT};
            String[] chipLabels = {"FPS", "CPU", "RAM", "Battery"};
            for (int i = 0; i < 4; i++) {
                final int fi = i;
                Button b = makePillToggle(d, chipLabels[i], hudFlags[fi + 1]);
                b.setSingleLine(true);
                b.setOnClickListener(v -> {
                    hudFlags[fi + 1] = !hudFlags[fi + 1];
                    stylePill(d, b, hudFlags[fi + 1]);
                    prefs.edit().putBoolean(chipKeys[fi], hudFlags[fi + 1]).apply();
                    host.onHudSettingsChanged(hudFlags[0], hudFlags[1], hudFlags[2], hudFlags[3], hudFlags[4]);
                });
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                if (i < 3) clp.setMargins(0, 0, Math.round(5 * d), 0);
                chips.addView(b, clp);
            }
            rHud.addView(chips);
            tabBody.addView(rHud, rowLp);
        };

        // TAB 1: Controls
        renderTab[1] = () -> {
            tabBody.removeAllViews();
            tabBody.addView(makeSectionHeader(d, "Virtual Pad & Gamepad"));

            final boolean[] padVis = {prefs.getBoolean(KEY_PAD_VISIBLE, true)};
            final boolean[] autoHide = {prefs.getBoolean(KEY_AUTO_HIDE_PAD, true)};
            final int[] padOp = {prefs.getInt(KEY_PAD_OPACITY, 45)};
            final int[] padScale = {prefs.getInt(KEY_PAD_SCALE, 100)};

            Runnable pushPad = () -> host.onVirtualPadSettingsChanged(
                    padVis[0], autoHide[0], padOp[0], padScale[0]);

            tabBody.addView(makeSwitchRow(d,
                    "Show Virtual Pad",
                    "Displays on-screen touch buttons and analog sticks in game.",
                    padVis[0],
                    on -> {
                        padVis[0] = on;
                        prefs.edit().putBoolean(KEY_PAD_VISIBLE, on).apply();
                        pushPad.run();
                    }), rowLp);

            tabBody.addView(makeSwitchRow(d,
                    "Auto-Hide with BT Gamepad",
                    "Hides touch controls automatically when a Bluetooth/USB controller connects.",
                    autoHide[0],
                    on -> {
                        autoHide[0] = on;
                        prefs.edit().putBoolean(KEY_AUTO_HIDE_PAD, on).apply();
                        pushPad.run();
                    }), rowLp);

            boolean padHaptics = prefs.getBoolean(KEY_PAD_HAPTICS, true);
            tabBody.addView(makeSwitchRow(d,
                    "Button Vibration",
                    "Vibrates when pressing on-screen virtual gamepad buttons.",
                    padHaptics,
                    on -> {
                        prefs.edit().putBoolean(KEY_PAD_HAPTICS, on).apply();
                        androidx.preference.PreferenceManager.getDefaultSharedPreferences(activity)
                                .edit().putBoolean("touchscreen_haptics_enabled", on).apply();
                    }), rowLp);

            LinearLayout rHw = makeGuildCard(d, true);
            rHw.addView(makeCardTitle("Physical Gamepad (Bluetooth / USB)"));
            InputDevice padDev = findConnectedGamepad();
            rHw.addView(makeCardDesc(d, padDev != null
                    ? ("Connected: " + padDev.getName())
                    : "No physical gamepad detected. Connect via Bluetooth or USB."));
            Button btnMap = makeRainPillBtn(d, "Configure Gamepad Mapping", true);
            btnMap.setTextSize(12.5f);
            btnMap.setPadding(Math.round(14 * d), Math.round(10 * d), Math.round(14 * d), Math.round(10 * d));
            btnMap.setOnClickListener(v -> {
                close();
                activity.startActivity(new Intent(activity, ExternalControllerBindingsActivity.class));
            });
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            mlp.topMargin = Math.round(8 * d);
            rHw.addView(btnMap, mlp);
            tabBody.addView(rHw, rowLp);

            tabBody.addView(makeSectionHeader(d, "Size & Opacity"));
            LinearLayout rSz = makeGuildCard(d, true);
            final TextView tOp = makeCardTitle("Button Opacity: " + padOp[0] + "%");
            rSz.addView(tOp);
            SeekBar sbOp = new SeekBar(activity);
            sbOp.setMax(70); // 20..90
            sbOp.setProgress(Math.max(0, Math.min(70, padOp[0] - 20)));
            sbOp.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                    padOp[0] = 20 + p;
                    tOp.setText("Button Opacity: " + padOp[0] + "%");
                    if (fromUser) {
                        prefs.edit().putInt(KEY_PAD_OPACITY, padOp[0]).apply();
                        pushPad.run();
                    }
                }
                @Override public void onStartTrackingTouch(SeekBar s) {}
                @Override public void onStopTrackingTouch(SeekBar s) {}
            });
            rSz.addView(sbOp);

            final TextView tSc = makeCardTitle(String.format(Locale.US, "Global Button Scale: %.1fx", padScale[0] / 100f));
            LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            scLp.topMargin = Math.round(8 * d);
            rSz.addView(tSc, scLp);
            SeekBar sbSc = new SeekBar(activity);
            sbSc.setMax(60); // 70..130 (0.7x..1.3x)
            sbSc.setProgress(Math.max(0, Math.min(60, padScale[0] - 70)));
            sbSc.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                    padScale[0] = 70 + p;
                    tSc.setText(String.format(Locale.US, "Global Button Scale: %.1fx", padScale[0] / 100f));
                    if (fromUser) {
                        prefs.edit().putInt(KEY_PAD_SCALE, padScale[0]).apply();
                        pushPad.run();
                    }
                }
                @Override public void onStartTrackingTouch(SeekBar s) {}
                @Override public void onStopTrackingTouch(SeekBar s) {}
            });
            rSz.addView(sbSc);
            tabBody.addView(rSz, rowLp);

            // Free Camera (swipe anywhere outside buttons -> right analog stick)
            tabBody.addView(makeSectionHeader(d, "Camera"));
            final boolean[] camFlags = {
                    prefs.getBoolean(KEY_TOUCH_DRAG_CAM, true),
                    prefs.getBoolean(KEY_INVERT_Y, false),
            };
            final int[] camSens = {prefs.getInt(KEY_CAM_SENS, 10)};
            Runnable pushCam = () -> host.onCameraSettingsChanged(camFlags[0], camSens[0], camFlags[1]);

            LinearLayout rCam = makeGuildCard(d, true);
            final TextView tSens = makeCardTitle(String.format(Locale.US, "Camera Sensitivity: %.1fx", camSens[0] / 10f));
            rCam.addView(tSens);
            rCam.addView(makeCardDesc(d, "Drag on empty screen space to rotate the camera smoothly (pure controller input)."));
            SeekBar sbSens = new SeekBar(activity);
            sbSens.setMax(27); // 3..30 (0.3x..3.0x)
            sbSens.setProgress(Math.max(0, Math.min(27, camSens[0] - 3)));
            sbSens.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                    camSens[0] = 3 + p;
                    tSens.setText(String.format(Locale.US, "Camera Sensitivity: %.1fx", camSens[0] / 10f));
                    if (fromUser) {
                        prefs.edit().putInt(KEY_CAM_SENS, camSens[0]).apply();
                        pushCam.run();
                    }
                }
                @Override public void onStartTrackingTouch(SeekBar s) {}
                @Override public void onStopTrackingTouch(SeekBar s) {}
            });
            rCam.addView(sbSens);
            tabBody.addView(rCam, rowLp);

            tabBody.addView(makeSwitchRow(d,
                    "Swipe Screen for Camera",
                    "Swipe empty screen areas for free camera control (taps still click UI).",
                    camFlags[0],
                    on -> {
                        camFlags[0] = on;
                        prefs.edit().putBoolean(KEY_TOUCH_DRAG_CAM, on).apply();
                        pushCam.run();
                    }), rowLp);

            tabBody.addView(makeSwitchRow(d,
                    "Invert Camera Y-Axis",
                    "Reverses vertical camera swipe direction.",
                    camFlags[1],
                    on -> {
                        camFlags[1] = on;
                        prefs.edit().putBoolean(KEY_INVERT_Y, on).apply();
                        pushCam.run();
                    }), rowLp);

            tabBody.addView(makeSectionHeader(d, "Presets & Layout"));
            Button bEdit = makeRainPillBtn(d, "Edit Free Layout", true);
            bEdit.setTextSize(12.5f);
            bEdit.setPadding(Math.round(12 * d), Math.round(10 * d), Math.round(12 * d), Math.round(10 * d));
            bEdit.setOnClickListener(v -> {
                close();
                host.openControlsEditor();
            });
            tabBody.addView(bEdit, rowLp);
        };

        // TAB 2: System
        renderTab[2] = () -> {
            tabBody.removeAllViews();
            tabBody.addView(makeSectionHeader(d, "Audio"));
            AudioManager am = (AudioManager) activity.getSystemService(Context.AUDIO_SERVICE);
            int maxVol = am != null ? Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)) : 15;
            int curVol = am != null ? am.getStreamVolume(AudioManager.STREAM_MUSIC) : maxVol;
            int pct = Math.round((curVol * 100f) / maxVol);
            boolean muted = prefs.getBoolean(KEY_MASTER_MUTED, false) || curVol == 0;

            LinearLayout rVol = makeGuildCard(d, true);
            LinearLayout rVolTop = new LinearLayout(activity);
            rVolTop.setOrientation(LinearLayout.HORIZONTAL);
            rVolTop.setGravity(Gravity.CENTER_VERTICAL);
            final TextView tVol = makeCardTitle("Master Volume: " + (muted ? "Muted" : (pct + "%")));
            rVolTop.addView(tVol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            final SeekBar sb = new SeekBar(activity);
            rVolTop.addView(makeModernSwitch(d, !muted, unmuted -> {
                prefs.edit().putBoolean(KEY_MASTER_MUTED, !unmuted).apply();
                if (am != null) {
                    if (!unmuted) {
                        savedVolBeforeMute = Math.max(1, am.getStreamVolume(AudioManager.STREAM_MUSIC));
                        am.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0);
                        sb.setProgress(0);
                        tVol.setText("Master Volume: Muted");
                    } else {
                        int restore = savedVolBeforeMute != null ? savedVolBeforeMute : Math.max(1, maxVol / 2);
                        am.setStreamVolume(AudioManager.STREAM_MUSIC, restore, 0);
                        sb.setProgress(restore);
                        tVol.setText("Master Volume: " + Math.round((restore * 100f) / maxVol) + "%");
                    }
                }
            }));
            rVol.addView(rVolTop);
            rVol.addView(makeCardDesc(d, "Controls media BGM & sound effects volume. Audio backend is configured automatically."));
            sb.setMax(maxVol);
            sb.setProgress(curVol);
            sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                    int vp = Math.round((p * 100f) / maxVol);
                    tVol.setText("Master Volume: " + (p == 0 ? "Muted" : (vp + "%")));
                    if (fromUser && am != null) {
                        prefs.edit().putBoolean(KEY_MASTER_MUTED, p == 0).putInt(KEY_MASTER_VOL, vp).apply();
                        am.setStreamVolume(AudioManager.STREAM_MUSIC, p, 0);
                    }
                }
                @Override public void onStartTrackingTouch(SeekBar s) {}
                @Override public void onStopTrackingTouch(SeekBar s) {}
            });
            rVol.addView(sb);
            tabBody.addView(rVol, rowLp);

            tabBody.addView(makeSectionHeader(d, "System & Component Info"));
            RainDeviceProfile prof = host.getAutoProfile();
            LinearLayout rInfo = makeGuildCard(d, true);
            rInfo.addView(makeCardTitle("Runtime Status"));
            TextView tInfo = makeCardDesc(d,
                    "Renderer : " + host.getRendererLabel() + "\n"
                    + "Hardware : " + (prof != null ? prof.family : "Auto-detected") + "\n"
                    + "Game Resolution : " + host.getGameResolutionLabel());
            tInfo.setTextColor(0xFFD1D5DB);
            rInfo.addView(tInfo);
            tabBody.addView(rInfo, rowLp);

            tabBody.addView(makeSectionHeader(d, "Cache & Diagnostics"));
            final File cacheDir = activity.getCacheDir();
            long cacheBytes = dirSizeBytes(cacheDir);
            String cacheStr = cacheBytes < 1024L * 1024L
                    ? String.format(Locale.US, "%.0f KB", cacheBytes / 1024f)
                    : String.format(Locale.US, "%.1f MB", cacheBytes / (1024f * 1024f));

            LinearLayout rCache = makeGuildCard(d, false);
            LinearLayout cacheTxt = new LinearLayout(activity);
            cacheTxt.setOrientation(LinearLayout.VERTICAL);
            cacheTxt.setPadding(0, 0, Math.round(10 * d), 0);
            final TextView tCache = makeCardTitle("Shader Cache: " + cacheStr);
            cacheTxt.addView(tCache);
            cacheTxt.addView(makeCardDesc(d, inGame
                    ? "Return to Launcher before clearing shader cache."
                    : "Stores compiled shaders. Clears cache only, not game data."));
            rCache.addView(cacheTxt, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            Button bClr = makeRainPillBtn(d, "Clear", true);
            bClr.setTextSize(12f);
            bClr.setPadding(Math.round(14 * d), Math.round(9 * d), Math.round(14 * d), Math.round(9 * d));
            bClr.setEnabled(!inGame);
            bClr.setAlpha(inGame ? 0.5f : 1f);
            bClr.setOnClickListener(v -> showConfirmClearCacheDialog(d, cacheDir, tCache));
            rCache.addView(bClr);
            tabBody.addView(rCache, rowLp);

            LinearLayout rLog = makeGuildCard(d, false);
            LinearLayout logTxt = new LinearLayout(activity);
            logTxt.setOrientation(LinearLayout.VERTICAL);
            logTxt.setPadding(0, 0, Math.round(10 * d), 0);
            logTxt.addView(makeCardTitle("Diagnostic Logs"));
            logTxt.addView(makeCardDesc(d, "Export system info, shader cache status & session logs to Rain Frontier/Logs."));
            rLog.addView(logTxt, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            Button bLog = makeRainPillBtn(d, "Export Log", true);
            bLog.setTextSize(12f);
            bLog.setPadding(Math.round(14 * d), Math.round(9 * d), Math.round(14 * d), Math.round(9 * d));
            bLog.setOnClickListener(v -> exportDiagnosticLog());
            rLog.addView(bLog);
            tabBody.addView(rLog, rowLp);

            // Collapsible Advanced / Troubleshooting section
            final LinearLayout advBox = new LinearLayout(activity);
            advBox.setOrientation(LinearLayout.VERTICAL);
            advBox.setVisibility(View.GONE);
            final Button bAdv = makeRainPillBtn(d, "Show Advanced / Troubleshooting", false);
            bAdv.setTextSize(12.5f);
            bAdv.setPadding(Math.round(14 * d), Math.round(10 * d), Math.round(14 * d), Math.round(10 * d));
            bAdv.setOnClickListener(v -> {
                boolean show = advBox.getVisibility() != View.VISIBLE;
                advBox.setVisibility(show ? View.VISIBLE : View.GONE);
                bAdv.setText(show ? "Hide Advanced / Troubleshooting" : "Show Advanced / Troubleshooting");
            });
            tabBody.addView(bAdv, rowLp);

            advBox.addView(makeSegmentCard(d,
                    inGame ? "RAM Profile (Next Session)" : "RAM Profile",
                    "Auto adapts to device RAM. Low RAM lowers target resolution to 544p.",
                    new String[]{"Auto", "Low RAM"},
                    prefs.getBoolean(KEY_LOW_RAM, false) ? 1 : 0,
                    idx -> prefs.edit().putBoolean(KEY_LOW_RAM, idx == 1).apply()), rowLp);

            advBox.addView(makeSegmentCard(d,
                    inGame ? "Safe Mode (Next Session)" : "Safe Mode (Fallback)",
                    "Use only if a device crashes on launch. Switches to universal Vortek + WineD3D.",
                    new String[]{"Off", "On"},
                    prefs.getBoolean(KEY_SAFE_MODE, false) ? 1 : 0,
                    idx -> prefs.edit().putBoolean(KEY_SAFE_MODE, idx == 1).apply()), rowLp);
            tabBody.addView(advBox);

            // Launcher installer (.exe) card (shown only in Launcher mode)
            if (!inGame) {
                LinearLayout rExe = makeGuildCard(d, false);
                LinearLayout exeTxt = new LinearLayout(activity);
                exeTxt.setOrientation(LinearLayout.VERTICAL);
                exeTxt.setPadding(0, 0, Math.round(10 * d), 0);
                exeTxt.addView(makeCardTitle("Rain Launcher (.exe)"));
                exeTxt.addView(makeCardDesc(d, "Download or import the official Rain Launcher installer (.exe) to update .pak and UI assets."));
                rExe.addView(exeTxt, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                Button bExe = makeRainPillBtn(d, "Import / Update", true);
                bExe.setTextSize(12f);
                bExe.setPadding(Math.round(14 * d), Math.round(9 * d), Math.round(14 * d), Math.round(9 * d));
                bExe.setOnClickListener(v -> {
                    close();
                    host.openImportLauncherExe();
                });
                rExe.addView(bExe);
                tabBody.addView(rExe, rowLp);
            }

            // Open-Source Credits (mandatory LGPL-2.1 attribution + Full License Texts!)
            LinearLayout rCred = makeGuildCard(d, false);
            LinearLayout credTxt = new LinearLayout(activity);
            credTxt.setOrientation(LinearLayout.VERTICAL);
            credTxt.setPadding(0, 0, Math.round(10 * d), 0);
            credTxt.addView(makeCardTitle("Open-Source Credits"));
            credTxt.addView(makeCardDesc(d, "Third-party libraries, drivers, fonts, and runtime components used in this app."));
            rCred.addView(credTxt, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            Button bCred = makeRainPillBtn(d, "View Credits", true);
            bCred.setTextSize(12f);
            bCred.setPadding(Math.round(14 * d), Math.round(9 * d), Math.round(14 * d), Math.round(9 * d));
            bCred.setOnClickListener(v -> showOpenSourceCreditsDialog(d));
            rCred.addView(bCred);
            tabBody.addView(rCred, rowLp);

            // Bottom action
            if (inGame) {
                Button bExit = makeRainDangerBtn(d, "Return to Launcher");
                bExit.setOnClickListener(v -> showConfirmExitDialog(d));
                tabBody.addView(bExit, rowLp);
            } else {
                Button bRestart = makeRainPillBtn(d, "Restart App (Apply Driver Changes)", false);
                bRestart.setTextSize(13f);
                bRestart.setPadding(Math.round(16 * d), Math.round(11 * d), Math.round(16 * d), Math.round(11 * d));
                bRestart.setOnClickListener(v -> {
                    close();
                    host.openRestartApp();
                });
                tabBody.addView(bRestart, rowLp);
            }
        };

        LinearLayout tabStrip = makeSegmentedControl(d, new String[]{"Display", "Controls", "System"}, 0, idx -> {
            renderTab[idx].run();
            scroll.scrollTo(0, 0);
        });
        LinearLayout.LayoutParams tsLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tsLp.setMargins(0, Math.round(10 * d), 0, Math.round(10 * d));
        inner.addView(tabStrip, tsLp);

        scroll.addView(tabBody);
        inner.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        renderTab[0].run();

        panel.addView(inner, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        View botTrim = new View(activity);
        botTrim.setBackground(makeRainStoneTrimDrawable(d));
        panel.addView(botTrim, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Math.round(10 * d)));

        FrameLayout.LayoutParams dpLp = new FrameLayout.LayoutParams(
                drawerW, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.START | Gravity.TOP);
        scrim.addView(panel, dpLp);
        root.addView(scrim, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        panel.setTranslationX(-drawerW);
        panel.animate().translationX(0).setDuration(210)
                .setInterpolator(new DecelerateInterpolator()).start();
    }

    private void showConfirmClearCacheDialog(float d, File cacheDir, TextView tCache) {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(Math.round(28 * d), Math.round(24 * d), Math.round(28 * d), Math.round(22 * d));

        TextView ttl = new TextView(activity);
        ttl.setText("Clear shader cache?");
        ttl.setTextColor(0xFFF3F3F3);
        ttl.setTextSize(15.5f);
        ttl.setTypeface(null, Typeface.BOLD);
        ttl.setGravity(Gravity.CENTER);
        card.addView(ttl);

        TextView msg = new TextView(activity);
        msg.setText("Clears compiled shader cache only. Game data and saved settings are kept.");
        msg.setTextColor(0xFFE5E5E5);
        msg.setTextSize(13f);
        msg.setGravity(Gravity.CENTER);
        msg.setPadding(0, Math.round(10 * d), 0, Math.round(20 * d));
        card.addView(msg);

        Dialog dlg = buildRainStoneDialog(activity, card, true, false);
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                Math.round(132 * d), LinearLayout.LayoutParams.WRAP_CONTENT);
        blp.setMargins(Math.round(8 * d), 0, Math.round(8 * d), 0);

        Button bCancel = makeRainPillBtn(d, "Cancel", false);
        bCancel.setOnClickListener(v -> dlg.dismiss());
        row.addView(bCancel, blp);

        Button bYes = makeRainPillBtn(d, "Clear", true);
        bYes.setOnClickListener(v -> {
            deleteDirContents(cacheDir);
            tCache.setText("Shader Cache: 0 KB");
            Toast.makeText(activity, "Shader cache cleared", Toast.LENGTH_SHORT).show();
            dlg.dismiss();
        });
        row.addView(bYes, blp);
        card.addView(row);
        dlg.show();
    }

    private void showConfirmExitDialog(float d) {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(Math.round(28 * d), Math.round(24 * d), Math.round(28 * d), Math.round(22 * d));

        TextView ttl = new TextView(activity);
        ttl.setText("Return to launcher?");
        ttl.setTextColor(0xFFF3F3F3);
        ttl.setTextSize(15.5f);
        ttl.setTypeface(null, Typeface.BOLD);
        ttl.setGravity(Gravity.CENTER);
        card.addView(ttl);

        TextView msg = new TextView(activity);
        msg.setText("The launcher will reopen after the game closes. Unsaved in-game changes may be lost.");
        msg.setTextColor(0xFFE5E5E5);
        msg.setTextSize(13f);
        msg.setGravity(Gravity.CENTER);
        msg.setPadding(0, Math.round(12 * d), 0, Math.round(22 * d));
        card.addView(msg);

        Dialog dlg = buildRainStoneDialog(activity, card, true, false);
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                Math.round(140 * d), LinearLayout.LayoutParams.WRAP_CONTENT);
        blp.setMargins(Math.round(10 * d), 0, Math.round(10 * d), 0);

        Button bNo = makeRainPillBtn(d, "Close", false);
        bNo.setOnClickListener(v -> dlg.dismiss());
        row.addView(bNo, blp);

        Button bYes = makeRainPillBtn(d, "Launcher", true);
        bYes.setOnClickListener(v -> {
            dlg.dismiss();
            close();
            host.requestReturnToLauncher(false);
        });
        row.addView(bYes, blp);
        card.addView(row);
        dlg.show();
    }

    private void exportDiagnosticLog() {
        try {
            String rainRoot = host.getRainRootDir();
            if (rainRoot == null || rainRoot.isEmpty()) {
                Toast.makeText(activity, "Rain Frontier folder not ready", Toast.LENGTH_SHORT).show();
                return;
            }
            File logDir = new File(rainRoot, "Logs");
            if (!logDir.isDirectory() && !logDir.mkdirs()) {
                Toast.makeText(activity, "Cannot create Logs folder", Toast.LENGTH_SHORT).show();
                return;
            }
            String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
            File out = new File(logDir, "rain_diag_" + ts + ".txt");
            RainDeviceProfile prof = host.getAutoProfile();
            StringBuilder sb = new StringBuilder();
            sb.append("Rain Frontier Diagnostic\n");
            sb.append("Timestamp: ").append(ts).append("\n");
            sb.append("Hardware : ").append(prof != null ? prof.describe() : "unknown").append("\n");
            sb.append("Renderer : ").append(host.getRendererLabel()).append("\n");
            sb.append("GameRes  : ").append(host.getGameResolutionLabel()).append("\n");
            sb.append("DriverPref: ").append(prefs.getString(KEY_DRIVER, "auto")).append("\n");
            sb.append("Fullscreen: ").append(prefs.getBoolean(KEY_FULLSCREEN, false)).append("\n");
            sb.append("LowRam   : ").append(prefs.getBoolean(KEY_LOW_RAM, false)).append("\n");
            sb.append("SafeMode : ").append(prefs.getBoolean(KEY_SAFE_MODE, false)).append("\n");
            sb.append("RAM PSS  : ").append(Debug.getPss() / 1024L).append(" MB\n");
            try (FileOutputStream fos = new FileOutputStream(out)) {
                fos.write(sb.toString().getBytes("UTF-8"));
            }
            Toast.makeText(activity, "Saved: Logs/" + out.getName(), Toast.LENGTH_LONG).show();
        } catch (Throwable t) {
            Toast.makeText(activity, "Export failed: " + t.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void showOpenSourceCreditsDialog(float d) {
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(Math.round(20 * d), Math.round(18 * d), Math.round(20 * d), Math.round(16 * d));

        TextView ttl = new TextView(activity);
        ttl.setText("Open-Source Credits");
        ttl.setTextColor(0xFFF3F3F3);
        ttl.setTextSize(16.5f);
        ttl.setTypeface(null, Typeface.BOLD);
        ttl.setGravity(Gravity.CENTER);
        body.addView(ttl);

        TextView sub = new TextView(activity);
        sub.setText("Rain Frontier for Android includes open-source software licensed under LGPL-2.1, MIT, Apache-2.0, zlib, BSD, MPL-2.0, and Public Domain.");
        sub.setTextColor(0xFFA8A29E);
        sub.setTextSize(12f);
        sub.setGravity(Gravity.CENTER);
        sub.setPadding(0, Math.round(6 * d), 0, Math.round(12 * d));
        body.addView(sub);

        String[][] items = {
                {"Winlator (brunodev85/winlator-app)", "LGPL-2.1", "Windows compatibility runtime used to execute client.exe."},
                {"Wine", "LGPL-2.1+", "Windows API compatibility layer."},
                {"Box64", "MIT License", "x86_64 dynamic recompiler for ARM64."},
                {"DXVK / D8VK / VKD3D", "zlib / LGPL-2.1", "Direct3D 8/9/11/12-to-Vulkan translation layers."},
                {"Mesa Turnip / Vortek / Gladio", "MIT / Apache-2.0", "Vulkan & OpenGL graphics drivers."},
                {"Node.js & ZeroMQ (libzmq)", "MIT / MPL-2.0", "Native Android launcher runtime and IPC bridge."},
                {"LZMA SDK (7-Zip)", "Public Domain", "Installer archive extraction for Rain Launcher (.exe)."},
                {"Xidi (samuelgr/Xidi)", "BSD-3-Clause", "XInput-to-DirectInput compatibility wrapper for gamepad support."},
                {"Android System Fonts", "Apache-2.0 / SIL OFL", "DroidSansMono & NotoSansCJK used as Consolas / MS Gothic substitutes."},
        };

        LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        for (String[] it : items) {
            LinearLayout card = makeGuildCard(d, true);
            TextView n = new TextView(activity);
            n.setText(it[0] + "  •  " + it[1]);
            n.setTextColor(0xFF27C7E8);
            n.setTextSize(12.5f);
            n.setTypeface(null, Typeface.BOLD);
            card.addView(n);
            TextView desc = new TextView(activity);
            desc.setText(it[2]);
            desc.setTextColor(0xFFD1D5DB);
            desc.setTextSize(11.5f);
            desc.setPadding(0, Math.round(3 * d), 0, 0);
            card.addView(desc);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            clp.bottomMargin = Math.round(7 * d);
            list.addView(card, clp);
        }
        ScrollView sv = new ScrollView(activity);
        sv.addView(list);
        body.addView(sv, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Math.round(250 * d)));

        Dialog dlg = buildRainStoneDialog(activity, body, true, false);
        LinearLayout btnRow = new LinearLayout(activity);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rp.topMargin = Math.round(12 * d);

        Button bFull = makeRainPillBtn(d, "Full License Texts", false);
        bFull.setTextSize(12.5f);
        bFull.setOnClickListener(v -> showFullLicenseTextsDialog(d));
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        flp.rightMargin = Math.round(8 * d);
        btnRow.addView(bFull, flp);

        Button bClose = makeRainPillBtn(d, "Close", true);
        bClose.setTextSize(12.5f);
        bClose.setOnClickListener(v -> dlg.dismiss());
        btnRow.addView(bClose, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        body.addView(btnRow, rp);
        dlg.show();
    }

    private void showFullLicenseTextsDialog(float d) {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(activity.getAssets().open("THIRD_PARTY_LICENSES.txt"), "UTF-8"))) {
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append('\n');
                if (sb.length() > 180_000) {
                    sb.append("\n... (truncated for preview; full file bundled in APK assets/THIRD_PARTY_LICENSES.txt)\n");
                    break;
                }
            }
        } catch (Throwable t) {
            sb.append("Could not load THIRD_PARTY_LICENSES.txt: ").append(t.getMessage());
        }

        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(Math.round(18 * d), Math.round(16 * d), Math.round(18 * d), Math.round(14 * d));

        TextView ttl = new TextView(activity);
        ttl.setText("Third-Party License Texts");
        ttl.setTextColor(0xFFF3F3F3);
        ttl.setTextSize(15.5f);
        ttl.setTypeface(null, Typeface.BOLD);
        ttl.setGravity(Gravity.CENTER);
        body.addView(ttl);

        TextView tv = new TextView(activity);
        tv.setText(sb.toString());
        tv.setTextColor(0xFFD1D5DB);
        tv.setTextSize(10f);
        tv.setTypeface(Typeface.MONOSPACE);
        ScrollView sv = new ScrollView(activity);
        sv.addView(tv);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Math.round(280 * d));
        slp.topMargin = Math.round(10 * d);
        slp.bottomMargin = Math.round(12 * d);
        body.addView(sv, slp);

        Dialog dlg = buildRainStoneDialog(activity, body, true, false);
        Button bClose = makeRainPillBtn(d, "Close", true);
        bClose.setOnClickListener(v -> dlg.dismiss());
        body.addView(bClose, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        dlg.show();
    }

    // Shared UI helpers

    public static Dialog buildRainStoneDialog(Activity activity, LinearLayout bodyContent,
                                              boolean cancelable, boolean wrapScroll) {
        float d = activity.getResources().getDisplayMetrics().density;
        LinearLayout outer = new LinearLayout(activity);
        outer.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable cardBg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xFF211E1C, 0xFF171514, 0xFF12100F});
        cardBg.setCornerRadius(2 * d);
        outer.setBackground(cardBg);

        View topTrim = new View(activity);
        topTrim.setBackground(makeRainStoneTrimDrawable(d));
        outer.addView(topTrim, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Math.round(12 * d)));

        outer.addView(bodyContent, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        View botTrim = new View(activity);
        botTrim.setBackground(makeRainStoneTrimDrawable(d));
        outer.addView(botTrim, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Math.round(12 * d)));

        Dialog dlg = new Dialog(activity);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dlg.setCancelable(cancelable);
        if (wrapScroll) {
            ScrollView sv = new ScrollView(activity);
            sv.addView(outer);
            dlg.setContentView(sv);
        } else {
            dlg.setContentView(outer);
        }
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
            WindowManager.LayoutParams lp = dlg.getWindow().getAttributes();
            lp.dimAmount = 0.45f;
            dlg.getWindow().setAttributes(lp);
            int maxW = Math.min(Math.round(480 * d),
                    Math.round(activity.getResources().getDisplayMetrics().widthPixels * 0.84f));
            dlg.getWindow().setLayout(maxW, WindowManager.LayoutParams.WRAP_CONTENT);
        }
        return dlg;
    }

    public static Drawable makeRainStoneTrimDrawable(final float d) {
        return new Drawable() {
            private final Paint bgP = new Paint();
            private final Paint hiP = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Paint midP = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Paint lineP = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Path path = new Path();
            {
                bgP.setColor(0xFF242220);
                hiP.setColor(0xFF68645E);
                midP.setColor(0xFF3E3B38);
                lineP.setColor(0xFF121110);
                lineP.setStyle(Paint.Style.STROKE);
                lineP.setStrokeWidth(Math.max(1f, 1.2f * d));
            }
            @Override
            public void draw(Canvas canvas) {
                Rect b = getBounds();
                canvas.drawRect(b, bgP);
                float h = b.height();
                float w = b.width();
                float tile = Math.max(14f * d, h * 1.55f);
                float cy = b.top + h * 0.5f;
                for (float x = b.left; x < b.left + w + tile; x += tile) {
                    float cx = x + tile * 0.5f;
                    path.reset();
                    path.moveTo(cx, b.top + d);
                    path.lineTo(x + tile - d, cy);
                    path.lineTo(cx, b.bottom - d);
                    path.lineTo(x + d, cy);
                    path.close();
                    canvas.drawPath(path, hiP);
                    canvas.drawPath(path, lineP);

                    path.reset();
                    path.moveTo(cx, b.top + h * 0.28f);
                    path.lineTo(x + tile * 0.72f, cy);
                    path.lineTo(cx, b.bottom - h * 0.28f);
                    path.lineTo(x + tile * 0.28f, cy);
                    path.close();
                    canvas.drawPath(path, midP);
                }
            }
            @Override public void setAlpha(int alpha) {}
            @Override public void setColorFilter(ColorFilter cf) {}
            @Override public int getOpacity() { return PixelFormat.OPAQUE; }
        };
    }

    public Button makeRainPillBtn(float d, String text, boolean primary) {
        return makeStaticRainPillBtn(activity, d, text, primary);
    }

    public static Button makeStaticRainPillBtn(Context ctx, float d, String text, boolean primary) {
        Button b = new Button(ctx);
        b.setText(text);
        b.setAllCaps(false);
        b.setSingleLine(true);
        b.setTextSize(14f);
        b.setTypeface(null, Typeface.BOLD);
        b.setTextColor(primary ? 0xFF27C7E8 : 0xFFD4D0CA);
        b.setShadowLayer(primary ? 6f : 3f, 0f, 0f, primary ? 0xFF003B3B : 0xFF000000);
        GradientDrawable gd = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                primary ? new int[]{0xFF5A6476, 0xFF2D3546, 0xFF141923}
                        : new int[]{0xFF3E3B39, 0xFF262321, 0xFF151312});
        gd.setCornerRadius(999f * d);
        b.setBackground(gd);
        b.setMinimumWidth(0); b.setMinWidth(0);
        b.setMinimumHeight(0); b.setMinHeight(0);
        b.setPadding(Math.round(18 * d), Math.round(11 * d), Math.round(18 * d), Math.round(11 * d));
        return b;
    }

    public Button makeRainDangerBtn(float d, String text) {
        Button b = new Button(activity);
        b.setText(text);
        b.setAllCaps(false);
        b.setSingleLine(true);
        b.setTextSize(13.5f);
        b.setTypeface(null, Typeface.BOLD);
        b.setTextColor(0xFFFCA5A5);
        b.setShadowLayer(4f, 0f, 0f, 0xFF3B0000);
        GradientDrawable gd = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xFF592B31, 0xFF34161A, 0xFF1C0B0D});
        gd.setCornerRadius(999f * d);
        b.setBackground(gd);
        b.setMinimumWidth(0); b.setMinWidth(0);
        b.setMinimumHeight(0); b.setMinHeight(0);
        b.setPadding(Math.round(18 * d), Math.round(11 * d), Math.round(18 * d), Math.round(11 * d));
        return b;
    }

    private LinearLayout makeGuildCard(float d, boolean vertical) {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(vertical ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        if (!vertical) card.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(0xFF1B1816);
        gd.setCornerRadius(10 * d);
        card.setBackground(gd);
        card.setPadding(Math.round(14 * d), Math.round(12 * d), Math.round(14 * d), Math.round(12 * d));
        return card;
    }

    private TextView makeSectionHeader(float d, String text) {
        TextView tv = new TextView(activity);
        tv.setText(text.toUpperCase(Locale.US));
        tv.setTextColor(0xFF27C7E8);
        tv.setShadowLayer(4f, 0f, 0f, 0xFF003B3B);
        tv.setTextSize(10.5f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setLetterSpacing(0.09f);
        tv.setPadding(Math.round(4 * d), Math.round(12 * d), 0, Math.round(6 * d));
        return tv;
    }

    private TextView makeCardTitle(String text) {
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTextColor(0xFFF3F3F3);
        tv.setTextSize(13.5f);
        tv.setTypeface(null, Typeface.BOLD);
        return tv;
    }

    private TextView makeCardDesc(float d, String text) {
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTextColor(0xFFA8A29E);
        tv.setTextSize(11.5f);
        tv.setPadding(0, Math.round(3 * d), 0, 0);
        return tv;
    }

    private Switch makeModernSwitch(float d, boolean checked, BoolConsumer cb) {
        Switch sw = new Switch(activity);
        sw.setChecked(checked);
        sw.setOnCheckedChangeListener((b, isChecked) -> cb.accept(isChecked));
        return sw;
    }

    private LinearLayout makeSwitchRow(float d, String title, String desc, boolean init, BoolConsumer cb) {
        LinearLayout card = makeGuildCard(d, false);
        LinearLayout txt = new LinearLayout(activity);
        txt.setOrientation(LinearLayout.VERTICAL);
        txt.setPadding(0, 0, Math.round(10 * d), 0);
        txt.addView(makeCardTitle(title));
        txt.addView(makeCardDesc(d, desc));
        card.addView(txt, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(makeModernSwitch(d, init, cb));
        return card;
    }

    private LinearLayout makeSegmentCard(float d, String title, String desc,
                                         String[] labels, int activeIdx, IntConsumer onSelect) {
        LinearLayout card = makeGuildCard(d, true);
        card.addView(makeCardTitle(title));
        card.addView(makeCardDesc(d, desc));
        LinearLayout seg = makeSegmentedControl(d, labels, activeIdx, onSelect);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        slp.topMargin = Math.round(9 * d);
        card.addView(seg, slp);
        return card;
    }

    private LinearLayout makeSegmentedControl(float d, String[] labels, int activeIdx, IntConsumer onSelect) {
        LinearLayout rail = new LinearLayout(activity);
        rail.setOrientation(LinearLayout.HORIZONTAL);
        GradientDrawable rbg = new GradientDrawable();
        rbg.setColor(0xFF100E0D);
        rbg.setCornerRadius(999f * d);
        rail.setBackground(rbg);
        int rp = Math.round(3 * d);
        rail.setPadding(rp, rp, rp, rp);

        final Button[] btns = new Button[labels.length];
        for (int i = 0; i < labels.length; i++) {
            final int fi = i;
            Button b = new Button(activity);
            b.setText(labels[i]);
            b.setAllCaps(false);
            b.setSingleLine(true);
            b.setTextSize(12f);
            b.setMinimumWidth(0); b.setMinWidth(0);
            b.setMinimumHeight(0); b.setMinHeight(0);
            b.setPadding(Math.round(8 * d), Math.round(7 * d), Math.round(8 * d), Math.round(7 * d));
            styleSegment(d, b, i == activeIdx);
            b.setOnClickListener(v -> {
                for (int j = 0; j < btns.length; j++) styleSegment(d, btns[j], j == fi);
                onSelect.accept(fi);
            });
            btns[i] = b;
            rail.addView(b, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        }
        return rail;
    }

    private HorizontalScrollView makeSegmentedControlScroll(float d, String[] labels, int activeIdx, IntConsumer onSelect) {
        HorizontalScrollView hsv = new HorizontalScrollView(activity);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout rail = new LinearLayout(activity);
        rail.setOrientation(LinearLayout.HORIZONTAL);
        GradientDrawable rbg = new GradientDrawable();
        rbg.setColor(0xFF100E0D);
        rbg.setCornerRadius(999f * d);
        rail.setBackground(rbg);
        int rp = Math.round(3 * d);
        rail.setPadding(rp, rp, rp, rp);

        final Button[] btns = new Button[labels.length];
        for (int i = 0; i < labels.length; i++) {
            final int fi = i;
            Button b = new Button(activity);
            b.setText(labels[i]);
            b.setAllCaps(false);
            b.setSingleLine(true);
            b.setTextSize(12f);
            b.setMinimumWidth(0); b.setMinWidth(0);
            b.setMinimumHeight(0); b.setMinHeight(0);
            b.setPadding(Math.round(14 * d), Math.round(7 * d), Math.round(14 * d), Math.round(7 * d));
            styleSegment(d, b, i == activeIdx);
            b.setOnClickListener(v -> {
                for (int j = 0; j < btns.length; j++) styleSegment(d, btns[j], j == fi);
                onSelect.accept(fi);
            });
            btns[i] = b;
            rail.addView(b, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        }
        hsv.addView(rail);
        return hsv;
    }

    private void styleSegment(float d, Button b, boolean active) {
        if (active) {
            b.setTypeface(null, Typeface.BOLD);
            b.setTextColor(0xFF27C7E8);
            GradientDrawable gd = new GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{0xFF566072, 0xFF2D3546, 0xFF141923});
            gd.setCornerRadius(999f * d);
            b.setBackground(gd);
        } else {
            b.setTypeface(null, Typeface.NORMAL);
            b.setTextColor(0xFFA8A29E);
            b.setBackgroundColor(Color.TRANSPARENT);
        }
    }

    private Button makePillToggle(float d, String text, boolean active) {
        Button b = new Button(activity);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(11.5f);
        b.setMinimumWidth(0); b.setMinWidth(0);
        b.setMinimumHeight(0); b.setMinHeight(0);
        b.setPadding(Math.round(6 * d), Math.round(7 * d), Math.round(6 * d), Math.round(7 * d));
        stylePill(d, b, active);
        return b;
    }

    private void stylePill(float d, Button b, boolean active) {
        GradientDrawable gd = new GradientDrawable();
        gd.setCornerRadius(999f * d);
        if (active) {
            gd.setColor(0xFF233042);
            gd.setStroke(Math.round(1 * d), 0xFF27C7E8);
            b.setTextColor(0xFF27C7E8);
            b.setTypeface(null, Typeface.BOLD);
        } else {
            gd.setColor(0xFF141211);
            gd.setStroke(Math.round(1 * d), 0xFF3E3B38);
            b.setTextColor(0xFFA8A29E);
            b.setTypeface(null, Typeface.NORMAL);
        }
        b.setBackground(gd);
    }

    public static InputDevice findConnectedGamepad() {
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
    }

    private static long dirSizeBytes(File dir) {
        if (dir == null || !dir.exists()) return 0L;
        if (dir.isFile()) return dir.length();
        long sum = 0L;
        File[] list = dir.listFiles();
        if (list != null) {
            for (File f : list) sum += dirSizeBytes(f);
        }
        return sum;
    }

    private static void deleteDirContents(File dir) {
        if (dir == null || !dir.isDirectory()) return;
        File[] list = dir.listFiles();
        if (list == null) return;
        for (File f : list) {
            if (f.isDirectory()) deleteDirContents(f);
            try { f.delete(); } catch (Throwable ignored) {}
        }
    }
}
